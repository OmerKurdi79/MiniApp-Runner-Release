package com.example.bridge

import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import java.io.File
import java.lang.ref.WeakReference

/**
 * Thread-safe registry tracking all currently alive [com.example.WebAppActivity] WebViews
 * across multi-card Android Recents tasks.
 *
 * Allows silent notification action buttons (`mode: "silent"` / `"headless"`) and
 * `MediaSessionCompat.Callback` transport events (lockscreen, Honor Magic Capsule, Bluetooth)
 * to dispatch directly into the matching running WebView on the main thread via `evaluateJavascript`
 * without relaunching the Activity or spawning duplicate headless WebViews.
 */
object LiveMiniAppHostRegistry {
    private const val TAG = "LiveMiniAppHostRegistry"

    private data class LiveHost(
        val webViewRef: WeakReference<WebView>,
        var appPath: String,
        var appTitle: String,
        var isForeground: Boolean,
        var lastActiveAt: Long,
        var onWakeForMediaPlay: (() -> Unit)? = null
    )

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hosts = mutableListOf<LiveHost>()

    private fun pruneDeadLocked() {
        hosts.removeAll { it.webViewRef.get() == null }
    }

    private fun pickPreferredHostLocked(): LiveHost? {
        pruneDeadLocked()
        return hosts.lastOrNull { it.isForeground } ?: hosts.lastOrNull()
    }

    fun register(
        webView: WebView,
        appPath: String,
        appTitle: String,
        onWakeForMediaPlay: (() -> Unit)? = null
    ) {
        synchronized(lock) {
            pruneDeadLocked()
            val now = System.currentTimeMillis()
            val existing = hosts.firstOrNull { it.webViewRef.get() === webView }
            if (existing != null) {
                hosts.remove(existing)
                existing.appPath = appPath.ifBlank { existing.appPath }
                existing.appTitle = appTitle.ifBlank { existing.appTitle }
                existing.isForeground = true
                existing.lastActiveAt = now
                if (onWakeForMediaPlay != null) {
                    existing.onWakeForMediaPlay = onWakeForMediaPlay
                }
                hosts.add(existing)
            } else {
                hosts.add(
                    LiveHost(
                        webViewRef = WeakReference(webView),
                        appPath = appPath,
                        appTitle = appTitle,
                        isForeground = true,
                        lastActiveAt = now,
                        onWakeForMediaPlay = onWakeForMediaPlay
                    )
                )
            }
        }
    }

    fun markForeground(webView: WebView, isForeground: Boolean) {
        synchronized(lock) {
            pruneDeadLocked()
            val host = hosts.firstOrNull { it.webViewRef.get() === webView } ?: return
            host.isForeground = isForeground
            if (isForeground) {
                host.lastActiveAt = System.currentTimeMillis()
                hosts.remove(host)
                hosts.add(host)
            }
        }
    }

    fun updateMetadata(webView: WebView, appPath: String, appTitle: String) {
        synchronized(lock) {
            pruneDeadLocked()
            val existing = hosts.firstOrNull { it.webViewRef.get() === webView }
            if (existing != null) {
                if (appPath.isNotBlank()) existing.appPath = appPath
                if (appTitle.isNotBlank()) existing.appTitle = appTitle
            } else {
                hosts.add(
                    LiveHost(
                        webViewRef = WeakReference(webView),
                        appPath = appPath,
                        appTitle = appTitle,
                        isForeground = true,
                        lastActiveAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun unregister(webView: WebView?) {
        synchronized(lock) {
            if (webView == null) {
                hosts.clear()
                return
            }
            hosts.removeAll {
                val existing = it.webViewRef.get()
                existing == null || existing === webView
            }
        }
    }

    fun isLiveForApp(targetAppPath: String?): Boolean {
        return findLiveWebView(targetAppPath) != null
    }

    fun findLiveWebView(targetAppPath: String?): WebView? {
        synchronized(lock) {
            pruneDeadLocked()
            if (targetAppPath.isNullOrBlank()) {
                return pickPreferredHostLocked()?.webViewRef?.get()
            }
            val matching = hosts.asReversed().filter {
                it.appPath.isBlank() || matchesAppPath(it.appPath, targetAppPath)
            }
            val preferred = matching.firstOrNull { it.isForeground } ?: matching.firstOrNull()
            return preferred?.webViewRef?.get()
        }
    }

    fun getAnyLiveWebView(): WebView? {
        synchronized(lock) {
            return pickPreferredHostLocked()?.webViewRef?.get()
        }
    }

    fun getActiveAppPath(): String {
        synchronized(lock) {
            return pickPreferredHostLocked()?.appPath.orEmpty()
        }
    }

    fun getActiveAppTitle(): String {
        synchronized(lock) {
            return pickPreferredHostLocked()?.appTitle.orEmpty()
        }
    }

    /**
     * Dispatches a `miniapp_action` event directly to the live WebView on the main thread
     * if the target MiniApp is currently alive.
     *
     * @return `true` if a live matching WebView was found and dispatch was scheduled, `false` otherwise.
     */
    fun dispatchActionToLiveWebView(targetAppPath: String?, actionEventJson: String): Boolean {
        val liveWebView = findLiveWebView(targetAppPath) ?: return false
        val script = MiniAppWebScripts.buildActionDispatchScript(actionEventJson)
        val runDispatch = Runnable {
            val currentWv = findLiveWebView(targetAppPath) ?: return@Runnable
            try {
                currentWv.evaluateJavascript(script, null)
            } catch (e: Exception) {
                Log.w(TAG, "Failed dispatching live miniapp_action", e)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runDispatch.run()
        } else {
            mainHandler.post(runDispatch)
        }
        return true
    }

    /**
     * Dispatches a `MediaSessionCompat.Callback` transport event (`play`, `pause`, `nexttrack`,
     * `previoustrack`, `seekto`, `seekforward`, `seekbackward`, `stop`) directly to the live WebView.
     */
    private fun findLiveHost(targetAppPath: String?): LiveHost? {
        synchronized(lock) {
            pruneDeadLocked()
            if (targetAppPath.isNullOrBlank()) {
                return pickPreferredHostLocked()
            }
            val matching = hosts.asReversed().filter {
                it.appPath.isBlank() || matchesAppPath(it.appPath, targetAppPath)
            }
            return matching.firstOrNull { it.isForeground }
                ?: matching.firstOrNull()
                ?: pickPreferredHostLocked()
        }
    }

    fun dispatchMediaActionToLiveWebView(
        action: String,
        seekTimeMs: Long? = null,
        targetAppPath: String? = null
    ): Boolean {
        val initialHost = findLiveHost(targetAppPath) ?: return false
        val liveWebView = initialHost.webViewRef.get() ?: return false
        val script = MiniAppWebScripts.buildMediaSessionActionScript(action, seekTimeMs)
        val runDispatch = Runnable {
            val currentHost = findLiveHost(targetAppPath) ?: return@Runnable
            val currentWv = currentHost.webViewRef.get() ?: return@Runnable
            try {
                if (action == "play") {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        currentWv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                    }
                    currentWv.onResume()
                    currentWv.resumeTimers()
                    try {
                        currentHost.onWakeForMediaPlay?.invoke()
                    } catch (e: Exception) {
                        Log.w(TAG, "Host onWakeForMediaPlay callback failed", e)
                    }
                }
                currentWv.evaluateJavascript(script, null)
            } catch (e: Exception) {
                Log.w(TAG, "Failed dispatching media action=$action to live WebView", e)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runDispatch.run()
        } else {
            mainHandler.post(runDispatch)
        }
        return true
    }

    internal fun matchesAppPath(livePath: String, targetPath: String): Boolean {
        val normLive = normalizePath(livePath)
        val normTarget = normalizePath(targetPath)
        if (normLive.isBlank() || normTarget.isBlank()) return false
        if (normLive.equals(normTarget, ignoreCase = true)) return true

        val liveFile = File(normLive)
        val targetFile = File(normTarget)
        val liveDir = if (liveFile.name.endsWith(".html", ignoreCase = true) || liveFile.name.endsWith(".htm", ignoreCase = true)) {
            liveFile.parentFile?.absolutePath ?: normLive
        } else {
            normLive
        }
        val targetDir = if (targetFile.name.endsWith(".html", ignoreCase = true) || targetFile.name.endsWith(".htm", ignoreCase = true)) {
            targetFile.parentFile?.absolutePath ?: normTarget
        } else {
            normTarget
        }

        if (liveDir.equals(targetDir, ignoreCase = true)) return true

        // Allow folder-name shorthand (e.g. "music_player" matching "/.../MiniApps/music_player/index.html")
        val targetIsBareName = !normTarget.contains("/") && !normTarget.contains("\\")
        if (targetIsBareName) {
            val liveFolderName = File(liveDir).name
            if (liveFolderName.equals(normTarget, ignoreCase = true)) return true
            if (liveFile.nameWithoutExtension.equals(normTarget, ignoreCase = true)) return true
        }
        return false
    }

    private fun normalizePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withoutQuery = trimmed.substringBefore("?").substringBefore("#")
        val decoded = try {
            Uri.decode(withoutQuery)
        } catch (_: Exception) {
            withoutQuery
        }
        return decoded
            .removePrefix("file://")
            .trimEnd('/', '\\')
    }
}
