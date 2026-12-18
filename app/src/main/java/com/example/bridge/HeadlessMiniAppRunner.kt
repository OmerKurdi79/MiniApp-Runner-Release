package com.example.bridge

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.storage.MiniAppStorageManager
import com.example.util.ShortcutHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.ArrayDeque

/**
 * Unified action payload passed to MiniApps via `window.PENDING_ACTION` and
 * `CustomEvent('miniapp_action', { detail })` from Notifications, Quick Replies, and Widget Hotspots.
 */
data class MiniAppActionPayload(
    val actionId: String = "",
    val replyText: String = "",
    val notificationId: Int = -1,
    val notificationTag: String = "",
    val widgetId: Int = -1,
    val source: String = "action",
    val dataJson: String = "",
    val appPath: String = "",
    val appTitle: String = "MiniApp"
) {
    fun toEventJsonString(): String {
        return JSONObject().apply {
            put("actionId", actionId)
            put("replyText", replyText)
            put("notificationId", notificationId)
            if (notificationTag.isNotBlank()) put("notificationTag", notificationTag)
            put("widgetId", widgetId)
            put("source", source)
            if (dataJson.isNotBlank()) {
                val trimmed = dataJson.trim()
                if (trimmed.startsWith("{")) {
                    try {
                        put("data", JSONObject(trimmed))
                    } catch (_: Exception) {
                        put("data", dataJson)
                    }
                } else {
                    put("data", dataJson)
                }
            } else {
                put("data", JSONObject.NULL)
            }
        }.toString()
    }

    fun toTransportJsonString(): String {
        return JSONObject().apply {
            put("actionId", actionId)
            put("replyText", replyText)
            put("notificationId", notificationId)
            put("notificationTag", notificationTag)
            put("widgetId", widgetId)
            put("source", source)
            put("data", dataJson)
            put("appPath", appPath)
            put("appTitle", appTitle)
        }.toString()
    }

    companion object {
        fun fromJson(raw: String?): MiniAppActionPayload? {
            if (raw.isNullOrBlank()) return null
            return try {
                val obj = JSONObject(raw)
                val rawData = obj.opt("data")
                val dataStr = when {
                    rawData == null || rawData == JSONObject.NULL -> ""
                    rawData is JSONObject -> rawData.toString()
                    else -> rawData.toString()
                }
                MiniAppActionPayload(
                    actionId = obj.optString("actionId", ""),
                    replyText = obj.optString("replyText", ""),
                    notificationId = obj.optInt("notificationId", -1),
                    notificationTag = obj.optString("notificationTag", ""),
                    widgetId = obj.optInt("widgetId", -1),
                    source = obj.optString("source", "action"),
                    dataJson = dataStr,
                    appPath = obj.optString("appPath", ""),
                    appTitle = obj.optString("appTitle", "MiniApp").ifBlank { "MiniApp" }
                )
            } catch (e: Exception) {
                Log.w("MiniAppActionPayload", "Failed parsing payload JSON", e)
                null
            }
        }
    }
}

/**
 * Silent Headless JS Action Runner ("Invisible Background Brain"):
 * Boots the target MiniApp in an off-screen WebView on the main thread with the exact same
 * isolated [MiniAppStorageManager] proxy and [NativeJsBridge] as [com.example.WebAppActivity],
 * dispatches `miniapp_action`, and tears down cleanly on `finishHeadlessAction()` or safety timeout.
 */
object HeadlessMiniAppRunner {
    private const val TAG = "HeadlessMiniAppRunner"
    const val DEFAULT_TIMEOUT_MS = 8500L
    const val MAX_TIMEOUT_MS = 9500L
    const val ACTION_RUN_HEADLESS = "com.omer.miniapprunner.RUN_HEADLESS_ACTION"
    const val EXTRA_PAYLOAD_JSON = "extra_headless_payload_json"
    const val EXTRA_TIMEOUT_MS = "extra_headless_timeout_ms"

    private data class QueuedTask(
        val appContext: Context,
        val payload: MiniAppActionPayload,
        val timeoutMs: Long,
        val onComplete: () -> Unit
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<QueuedTask>()
    private var isRunning = false

    fun runAction(
        context: Context,
        payload: MiniAppActionPayload,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onComplete: () -> Unit = {}
    ) {
        val safeTimeout = timeoutMs.coerceIn(1500L, MAX_TIMEOUT_MS)
        val task = QueuedTask(
            appContext = context.applicationContext,
            payload = payload,
            timeoutMs = safeTimeout,
            onComplete = onComplete
        )
        mainHandler.post {
            queue.addLast(task)
            if (!isRunning) {
                drainNextLocked()
            }
        }
    }

    private fun drainNextLocked() {
        val next = queue.pollFirst()
        if (next == null) {
            isRunning = false
            return
        }
        isRunning = true
        executeOnMainThread(next)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun executeOnMainThread(task: QueuedTask) {
        val context = task.appContext
        val resolvedUrl = ShortcutHelper.resolveLaunchUrl(context, task.payload.appPath)
        if (resolvedUrl.isBlank()) {
            Log.w(TAG, "Skipping headless run: empty appPath for action=${task.payload.actionId}")
            finishTask(task, null, null, null, null, null, "empty_path")
            return
        }

        val wakeLock = acquireShortWakeLock(context, task.timeoutMs + 1000L)
        val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var finished = false
        var webView: WebView? = null
        var timeoutRunnable: Runnable? = null
        var activeBridge: NativeJsBridge? = null

        fun complete(reason: String) {
            mainHandler.post {
                if (finished) return@post
                finished = true
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                finishTask(task, webView, taskScope, wakeLock, activeBridge, resolvedUrl, reason)
                webView = null
                activeBridge = null
            }
        }

        try {
            ShizukuBridge.initListeners(context)
            val eventJson = task.payload.toEventJsonString()
            var pendingActionSnapshot = eventJson

            val bridge = NativeJsBridge(
                context = context,
                webViewProvider = { webView },
                coroutineScope = taskScope,
                currentAppPathProvider = { resolvedUrl },
                currentAppTitleProvider = { task.payload.appTitle.ifBlank { "MiniApp" } },
                isHeadlessMode = true,
                pendingActionProvider = { pendingActionSnapshot },
                onClearPendingAction = { pendingActionSnapshot = "" },
                onFinishHeadlessAction = {
                    // Brief tick so any preceding synchronous bridge calls settle cleanly
                    mainHandler.postDelayed({ complete("js_finish") }, 80L)
                }
            )
            activeBridge = bridge

            val wv = WebView(context).apply {
                // Software layer guarantees off-screen HTML5 <canvas>.toDataURL() renders without an attached Window
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
                )
                layout(0, 0, 1080, 1920)

                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    allowFileAccess = true
                    allowContentAccess = true
                    allowFileAccessFromFileURLs = true
                    allowUniversalAccessFromFileURLs = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    cacheMode = WebSettings.LOAD_DEFAULT
                    mediaPlaybackRequiresUserGesture = true
                    defaultTextEncodingName = "UTF-8"
                }

                addJavascriptInterface(bridge, "Android")
                addJavascriptInterface(bridge, "MiniApp")

                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        Log.d(
                            "MiniAppHeadless",
                            "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} (${consoleMessage?.lineNumber()})"
                        )
                        return true
                    }
                }

                var actionDispatched = false

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val uri = request?.url ?: return super.shouldInterceptRequest(view, request)
                        val urlStr = uri.toString()
                        if (urlStr.startsWith("file://", ignoreCase = true)) {
                            val decodedPath = Uri.decode(
                                urlStr.removePrefix("file://").substringBefore("?").substringBefore("#")
                            )
                            val lower = decodedPath.lowercase()
                            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                                try {
                                    val file = File(decodedPath)
                                    if (file.exists() && file.isFile && file.canRead() && file.length() <= 15L * 1024L * 1024L) {
                                        val html = file.readText(Charsets.UTF_8)
                                        val identity = MiniAppStorageManager.resolveIdentity(
                                            context = context,
                                            appPathOrUrl = urlStr,
                                            displayTitle = task.payload.appTitle
                                        )
                                        val shimScript = MiniAppStorageManager.buildStorageShimScript(
                                            context = context,
                                            identity = identity
                                        )
                                        val injectedHtml = MiniAppStorageManager.injectStorageShimIntoHtml(html, shimScript)
                                        return WebResourceResponse(
                                            "text/html",
                                            "UTF-8",
                                            200,
                                            "OK",
                                            mapOf("Cache-Control" to "no-store"),
                                            ByteArrayInputStream(injectedHtml.toByteArray(Charsets.UTF_8))
                                        )
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Headless storage shim fallback for $decodedPath", e)
                                }
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (finished || actionDispatched) return
                        if (url.isNullOrBlank() || url == "about:blank") return
                        actionDispatched = true

                        val script = MiniAppWebScripts.buildInjectionScript(
                            pendingActionJson = eventJson,
                            isHeadless = true
                        )
                        view?.evaluateJavascript(script, null)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        super.onReceivedError(view, request, error)
                        if (request?.isForMainFrame == true) {
                            Log.w(TAG, "Headless main frame load error: ${error?.description}")
                            complete("load_error")
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        Log.w(TAG, "Headless WebView render process gone (didCrash=${detail?.didCrash()})")
                        complete("render_gone")
                        return true
                    }
                }
            }

            webView = wv
            timeoutRunnable = Runnable { complete("timeout") }
            mainHandler.postDelayed(timeoutRunnable!!, task.timeoutMs)

            Log.d(TAG, "Booting headless MiniApp: url=$resolvedUrl action=${task.payload.actionId}")
            wv.loadUrl(resolvedUrl)
        } catch (e: Exception) {
            Log.e(TAG, "Headless runner initialization failed", e)
            complete("init_error")
        }
    }

    private fun finishTask(
        task: QueuedTask,
        webView: WebView?,
        scope: CoroutineScope?,
        wakeLock: PowerManager.WakeLock?,
        bridge: NativeJsBridge?,
        resolvedUrl: String?,
        reason: String
    ) {
        Log.d(TAG, "Finishing headless action=${task.payload.actionId} url=$resolvedUrl reason=$reason")
        bridge?.cleanup()
        try {
            scope?.cancel()
        } catch (_: Exception) {}

        if (webView != null) {
            try {
                webView.stopLoading()
                webView.removeJavascriptInterface("Android")
                webView.removeJavascriptInterface("MiniApp")
                webView.webChromeClient = WebChromeClient()
                webView.webViewClient = WebViewClient()
                webView.loadUrl("about:blank")
                webView.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Error destroying headless WebView", e)
            }
        }

        try {
            if (wakeLock != null && wakeLock.isHeld) {
                wakeLock.release()
            }
        } catch (_: Exception) {}

        try {
            task.onComplete()
        } catch (e: Exception) {
            Log.w(TAG, "Error invoking headless completion callback", e)
        }

        drainNextLocked()
    }

    private fun acquireShortWakeLock(context: Context, timeoutMs: Long): PowerManager.WakeLock? {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MiniAppRunner:HeadlessAction").apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Skipping WakeLock acquisition: ${e.message}")
            null
        }
    }
}

/**
 * BroadcastReceiver entry point for launching a silent headless MiniApp action via Intent.
 */
class HeadlessActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != HeadlessMiniAppRunner.ACTION_RUN_HEADLESS) return
        val rawPayload = intent.getStringExtra(HeadlessMiniAppRunner.EXTRA_PAYLOAD_JSON) ?: return
        val payload = MiniAppActionPayload.fromJson(rawPayload) ?: return
        val timeoutMs = intent.getLongExtra(
            HeadlessMiniAppRunner.EXTRA_TIMEOUT_MS,
            HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS
        )

        val pendingResult = goAsync()
        HeadlessMiniAppRunner.runAction(
            context = context,
            payload = payload,
            timeoutMs = timeoutMs,
            onComplete = {
                try {
                    pendingResult.finish()
                } catch (_: Exception) {}
            }
        )
    }
}
