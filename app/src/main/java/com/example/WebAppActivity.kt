package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.Rational
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppWebScripts
import com.example.bridge.NativeJsBridge
import com.example.bridge.NativeMediaStoreBridge
import com.example.bridge.ShizukuBridge
import com.example.keepalive.MiniAppKeepAliveService
import com.example.media.MiniAppMediaService
import com.example.overlay.FloatingOverlayManager
import com.example.player.InlineExoPlayerController
import com.example.sniffer.SnifferBrowserController
import com.example.storage.MiniAppStorageManager
import com.example.util.LaunchDisplayConfig
import com.example.util.NotificationEngine
import com.example.util.ShortcutHelper
import com.example.util.isAndroidTv
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale

class WebAppActivity : ComponentActivity() {

    companion object {
        private const val TAG = "WebAppActivity"
        const val EXTRA_APP_PATH = "extra_app_path"
        const val EXTRA_APP_TITLE = "extra_app_title"
        const val EXTRA_SHARED_TEXT = "extra_shared_text"
        const val EXTRA_SHARED_SUBJECT = "extra_shared_subject"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_NOTIFICATION_TAG = "extra_notification_tag"
        const val EXTRA_PENDING_ACTION_JSON = "extra_pending_action_json"
        const val EXTRA_DISMISS_NOTIFICATION_ON_LAUNCH = "extra_dismiss_notification_on_launch"
        const val EXTRA_RESTORE_FROM_OVERLAY = "extra_restore_from_overlay"

        fun createLaunchIntent(
            context: Context,
            path: String,
            title: String,
            sharedText: String? = null,
            sharedSubject: String? = null
        ): Intent {
            val resolvedBase = ShortcutHelper.resolveLaunchUrl(context, path, path)
            val canonicalBase = resolvedBase.substringBefore("?").substringBefore("#")
            val finalUrl = if (!sharedText.isNullOrEmpty() && !resolvedBase.contains("sharedText=")) {
                var withText = ShortcutHelper.appendQueryParam(resolvedBase, "sharedText", sharedText)
                if (!sharedSubject.isNullOrEmpty()) {
                    withText = ShortcutHelper.appendQueryParam(withText, "sharedSubject", sharedSubject)
                }
                withText
            } else {
                resolvedBase
            }

            return Intent(context, WebAppActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                // Canonical URI keeps documentLaunchMode="intoExisting" mapped to one Recents card per MiniApp
                data = Uri.parse(canonicalBase.ifBlank { finalUrl })
                putExtra(EXTRA_APP_PATH, finalUrl)
                putExtra(EXTRA_APP_TITLE, title)
                if (!sharedText.isNullOrEmpty()) {
                    putExtra(EXTRA_SHARED_TEXT, sharedText)
                }
                if (!sharedSubject.isNullOrEmpty()) {
                    putExtra(EXTRA_SHARED_SUBJECT, sharedSubject)
                }
                flags = Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }

        const val VIRTUAL_HOST = "miniapp.local"
        const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
        const val YOUTUBE_EMBED_HOST = "appassets.androidplatform.net"
        const val YOUTUBE_EMBED_ORIGIN = "https://$YOUTUBE_EMBED_HOST"
        const val YOUTUBE_EMBED_PATH = "/__embed__/youtube"
        private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        private val ES_MODULE_SCRIPT_PATTERN = Regex(
            "<script\\b[^>]*\\btype\\s*=\\s*[\"']?module[\"']?",
            setOf(RegexOption.IGNORE_CASE)
        )

        data class MiniAppManifestConfig(
            val keepAlive: Boolean? = null,
            val fullscreen: Boolean? = null,
            val landscape: Boolean? = null,
            val autoPip: Boolean? = null,
            val virtualOrigin: Boolean? = null,
            val torrServer: Boolean? = null,
            val torrServerOptionsJson: String? = null
        )

        data class VirtualOriginMapping(
            val rootDir: File,
            val folderName: String,
            val virtualUrl: String
        )

        internal fun resolveMimeTypeForFile(fileName: String): String {
            val dotIdx = fileName.lastIndexOf('.')
            if (dotIdx < 0 || dotIdx == fileName.length - 1) return "application/octet-stream"
            return when (val ext = fileName.substring(dotIdx + 1).lowercase(Locale.US)) {
                "html", "htm" -> "text/html"
                "js", "mjs", "cjs" -> "application/javascript"
                "css" -> "text/css"
                "json", "map", "webmanifest" -> "application/json"
                "wasm" -> "application/wasm"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "ico" -> "image/x-icon"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ogg" -> "audio/ogg"
                "m4a" -> "audio/mp4"
                "mp4" -> "video/mp4"
                "webm" -> "video/webm"
                "txt", "md" -> "text/plain"
                "xml" -> "application/xml"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
        }

        internal fun resolveCharsetForMime(mimeType: String): String? {
            return when {
                mimeType.startsWith("text/") -> "UTF-8"
                mimeType == "application/javascript" -> "UTF-8"
                mimeType == "application/json" -> "UTF-8"
                mimeType == "application/xml" -> "UTF-8"
                mimeType == "image/svg+xml" -> "UTF-8"
                else -> null
            }
        }

        internal fun buildVirtualOriginMapping(
            context: Context,
            realAppUrl: String,
            displayTitle: String? = null
        ): VirtualOriginMapping? {
            val trimmed = realAppUrl.trim()
            if (!trimmed.startsWith("file://", ignoreCase = true)) return null

            val beforeHash = trimmed.substringBefore("#")
            val fragment = if (trimmed.contains("#")) "#" + trimmed.substringAfter("#") else ""
            val beforeQuery = beforeHash.substringBefore("?")
            val query = if (beforeHash.contains("?")) "?" + beforeHash.substringAfter("?") else ""

            val decodedPath = Uri.decode(beforeQuery.removePrefix("file://")).trim()
            if (decodedPath.isBlank()) return null

            val entryFile = try {
                File(decodedPath).canonicalFile
            } catch (_: Exception) {
                File(decodedPath).absoluteFile
            }
            if (!entryFile.exists() || !entryFile.isFile || !entryFile.canRead()) return null

            val identity = MiniAppStorageManager.resolveIdentity(context, trimmed, displayTitle)
            val candidateRoot = if (identity.isFolderApp && identity.appRootPath.isNotBlank()) {
                try {
                    File(identity.appRootPath).canonicalFile
                } catch (_: Exception) {
                    File(identity.appRootPath).absoluteFile
                }
            } else {
                entryFile.parentFile ?: return null
            }

            val rootDir = if (candidateRoot.exists() && candidateRoot.isDirectory) {
                candidateRoot
            } else {
                entryFile.parentFile ?: return null
            }

            val rootPrefix = rootDir.path.trimEnd(File.separatorChar) + File.separator
            val relPath = if (entryFile.path.startsWith(rootPrefix)) {
                entryFile.path.removePrefix(rootPrefix).replace(File.separatorChar, '/')
            } else {
                entryFile.name
            }

            val folderName = rootDir.name.ifBlank { "app" }
            val encodedSegments = (listOf(folderName) + relPath.split('/').filter { it.isNotEmpty() })
                .joinToString("/") { Uri.encode(it) }
            val virtualUrl = "$VIRTUAL_ORIGIN/$encodedSegments$query$fragment"
            return VirtualOriginMapping(rootDir = rootDir, folderName = folderName, virtualUrl = virtualUrl)
        }

        internal fun resolveVirtualUriToLocalFile(
            uri: Uri,
            rootDir: File?,
            folderName: String
        ): File? {
            if (rootDir == null) return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (!uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) return null

            val encodedPath = uri.encodedPath ?: return null
            val rawSegments = encodedPath.split('/').filter { it.isNotEmpty() }
            if (rawSegments.isEmpty()) return null

            val decodedSegments = rawSegments.map { Uri.decode(it) }
            if (decodedSegments.any { it == ".." || it.contains('\u0000') || it.contains('/') || it.contains('\\') }) {
                return null
            }

            val rootCanonical = try {
                rootDir.canonicalFile
            } catch (_: Exception) {
                rootDir.absoluteFile
            }
            val rootPrefix = rootCanonical.path.trimEnd(File.separatorChar) + File.separator

            fun resolveInsideRoot(segments: List<String>): File? {
                if (segments.isEmpty()) return null
                val rel = segments.joinToString(File.separator)
                val candidate = try {
                    File(rootCanonical, rel).canonicalFile
                } catch (_: Exception) {
                    return null
                }
                if (candidate.path != rootCanonical.path && !candidate.path.startsWith(rootPrefix)) {
                    return null
                }
                if (candidate.isDirectory) {
                    val indexCandidate = File(candidate, "index.html")
                    if (indexCandidate.exists() && indexCandidate.isFile) return indexCandidate
                }
                return candidate
            }

            // Primary mapping: https://miniapp.local/<folderName>/<relativePath>
            if (decodedSegments.first() == folderName) {
                val relSegments = decodedSegments.drop(1)
                if (relSegments.isEmpty()) {
                    val indexFile = File(rootCanonical, "index.html")
                    if (indexFile.exists() && indexFile.isFile) return indexFile
                } else {
                    val primary = resolveInsideRoot(relSegments)
                    if (primary != null && primary.exists() && primary.isFile) {
                        return primary
                    }
                }
            }

            // Secondary mapping for root-relative module imports (e.g. "/assets/main.js") inside the MiniApp folder
            val direct = resolveInsideRoot(decodedSegments)
            if (direct != null && direct.exists() && direct.isFile) {
                return direct
            }
            return null
        }

        internal fun parseOptionalManifestForApp(
            context: Context,
            appPathOrUrl: String
        ): MiniAppManifestConfig? {
            val trimmed = appPathOrUrl.trim()
            if (trimmed.isBlank() ||
                trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            val identity = MiniAppStorageManager.resolveIdentity(context, trimmed)
            if (!identity.isFolderApp || identity.appRootPath.isBlank()) return null

            val appDir = try {
                File(identity.appRootPath).canonicalFile
            } catch (_: Exception) {
                File(identity.appRootPath).absoluteFile
            }
            if (!appDir.exists() || !appDir.isDirectory) return null

            val manifestFile = File(appDir, "miniapp.json")
            if (!manifestFile.exists() || !manifestFile.isFile || !manifestFile.canRead()) return null
            if (manifestFile.length() > 256L * 1024L) return null

            return try {
                val json = JSONObject(manifestFile.readText(Charsets.UTF_8))
                val torrObj = json.optJSONObject("torrServer")
                val torrEnabled = when {
                    torrObj != null -> torrObj.optBoolean("enabled", true)
                    json.has("torrServer") -> json.optBoolean("torrServer", false)
                    else -> null
                }
                MiniAppManifestConfig(
                    keepAlive = if (json.has("keepAlive")) json.optBoolean("keepAlive", false) else null,
                    fullscreen = if (json.has("fullscreen")) json.optBoolean("fullscreen", false) else null,
                    landscape = if (json.has("landscape")) json.optBoolean("landscape", false) else null,
                    autoPip = when {
                        json.has("autoPip") -> json.optBoolean("autoPip", false)
                        json.has("autoPiP") -> json.optBoolean("autoPiP", false)
                        else -> null
                    },
                    virtualOrigin = when {
                        json.has("virtualOrigin") -> json.optBoolean("virtualOrigin", false)
                        json.has("esModules") -> json.optBoolean("esModules", false)
                        else -> null
                    },
                    torrServer = torrEnabled,
                    torrServerOptionsJson = torrObj?.toString()
                )
            } catch (e: Exception) {
                Log.w(TAG, "Ignoring invalid miniapp.json in ${appDir.path}", e)
                null
            }
        }

        internal fun shouldUseVirtualOrigin(
            context: Context,
            realAppUrl: String,
            manifest: MiniAppManifestConfig?
        ): Boolean {
            if (manifest?.virtualOrigin != null) {
                return manifest.virtualOrigin
            }
            val trimmed = realAppUrl.trim()
            if (!trimmed.startsWith("file://", ignoreCase = true)) return false
            val decodedPath = Uri.decode(
                trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
            ).trim()
            if (decodedPath.isBlank()) return false
            val entryFile = File(decodedPath)
            if (!entryFile.exists() || !entryFile.isFile || !entryFile.canRead() || entryFile.length() > 15L * 1024L * 1024L) {
                return false
            }
            return try {
                // Stream-scan in 16 KB chunks with 256-char overlap to avoid allocating huge HTML strings on launch
                entryFile.bufferedReader(Charsets.UTF_8).use { reader ->
                    val chunk = CharArray(16 * 1024)
                    var tail = ""
                    while (true) {
                        val n = reader.read(chunk)
                        if (n <= 0) break
                        val window = if (tail.isEmpty()) String(chunk, 0, n) else tail + String(chunk, 0, n)
                        if (ES_MODULE_SCRIPT_PATTERN.containsMatchIn(window)) {
                            return true
                        }
                        tail = if (window.length > 256) window.substring(window.length - 256) else window
                    }
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        fun launch(
            context: Context,
            path: String,
            title: String,
            sharedText: String? = null,
            sharedSubject: String? = null
        ) {
            context.startActivity(createLaunchIntent(context, path, title, sharedText, sharedSubject))
        }
    }

    private var appPath: String = ""
    private var initialTitle: String = ""
    @Volatile private var currentUrlSnapshot: String = ""
    @Volatile private var currentTitleSnapshot: String = ""
    @Volatile private var virtualAppRootDir: File? = null
    @Volatile private var virtualFolderName: String = ""
    private var sharedText: String = ""
    private var sharedSubject: String = ""
    @Volatile private var pendingActionJson: String = ""
    private var hasUndeliveredAction: Boolean = false
    private lateinit var nativeBridge: NativeJsBridge
    private lateinit var snifferBrowserController: SnifferBrowserController
    private lateinit var inlineExoPlayerController: InlineExoPlayerController

    private lateinit var rootContainer: FrameLayout
    private lateinit var contentLinearLayout: LinearLayout
    private lateinit var inlinePlayerContainer: FrameLayout
    private lateinit var browserSlotContainer: FrameLayout
    private lateinit var customViewContainer: FrameLayout
    private lateinit var statusBarSpacer: View
    private lateinit var navigationBarSpacer: View
    private lateinit var topBarCard: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var webViewContainer: FrameLayout
    private lateinit var orientationButton: ImageButton
    private lateinit var titleTextView: TextView
    private lateinit var subtitleTextView: TextView
    private lateinit var backButton: ImageButton
    private lateinit var forwardButton: ImageButton

    private var webView: WebView? = null
    private var webViewContextWrapper: MutableContextWrapper? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var isFullscreen = false
    private var isLandscapeLocked = false
    private var autoPipEnabled = false
    private var inPipMode = false
    private var keepAliveEnabled = false
    private var brightnessOverriddenDuringInlinePlayer = false
    private val torrClientKey: String by lazy { "webapp_${System.identityHashCode(this)}" }
    @Volatile private var isActivityResumed = false
    @Volatile private var pendingReloadOnResume = false
    private var isWebViewPaused = false
    private var lastRendererPriorityImportant: Boolean? = null
    private var lastTaskDescriptionKey: Pair<String, String>? = null
    private data class ChromeApplyState(
        val isImmersive: Boolean,
        val hideStatus: Boolean,
        val hideNav: Boolean
    )

    private var launchDisplayConfig = LaunchDisplayConfig()
    private var isToolbarTemporarilyRevealed = false
    private var appliedChromeState: ChromeApplyState? = null
    private var lastConfigOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var lastScreenWidthDp: Int = 0
    private var lastScreenHeightDp: Int = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private var needsResumeVisualSync = false
    private var resumeVisualSyncToken = 0L
    private var resumePreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var resumeVisualSyncTimeoutRunnable: Runnable? = null
    private var resumeVisualCallbackArmed = false
    private var osKillRecoveryCount = 0
    private var keepAliveListener: ((String, Boolean) -> Unit)? = null
    private var mediaPlaybackListener: ((String, Boolean) -> Unit)? = null
    private var cachedSafeTopPx = 0
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
                ?: data?.clipData?.let { clip ->
                    Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                }
            callback.onReceiveValue(uris)
        } else {
            callback.onReceiveValue(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setTranslucent(false)
        }
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        lastConfigOrientation = resources.configuration.orientation
        lastScreenWidthDp = resources.configuration.screenWidthDp
        lastScreenHeightDp = resources.configuration.screenHeightDp

        extractIntentTarget(intent)

        ShizukuBridge.initListeners(this)
        snifferBrowserController = SnifferBrowserController(
            context = this,
            coroutineScope = lifecycleScope,
            hostWebViewProvider = { webView },
            slotContainerProvider = {
                if (::browserSlotContainer.isInitialized) browserSlotContainer else null
            },
            onViewportVisibilityChanged = { visible ->
                if (visible) {
                    updateWebViewRendererPriority(webView, forceImportant = true)
                }
            },
            onEnterCustomFullscreen = { view, callback ->
                enterCustomViewFullscreen(view, callback)
            },
            onExitCustomFullscreen = {
                exitCustomViewFullscreen()
            },
            shouldKeepAliveInBackgroundProvider = {
                shouldKeepAliveInBackground()
            }
        )
        inlineExoPlayerController = InlineExoPlayerController(
            activity = this,
            underlayContainerProvider = {
                if (::inlinePlayerContainer.isInitialized) inlinePlayerContainer else null
            },
            hostWebViewProvider = { webView },
            onActiveStateChanged = { active ->
                applyInlinePlayerWebViewTransparency(active)
            },
            ownerStorageIdProvider = {
                MiniAppStorageManager.resolveIdentity(
                    context = this,
                    appPathOrUrl = currentUrlSnapshot.ifBlank { appPath },
                    displayTitle = currentTitleSnapshot.ifBlank { initialTitle }
                ).storageId
            },
            ownerTitleProvider = {
                currentTitleSnapshot.ifBlank { initialTitle }
            },
            ownerAppPathProvider = {
                currentUrlSnapshot.ifBlank { appPath }
            }
        )
        // Pre-warm embedded TorrServer in parallel if miniapp.json declares "torrServer": true
        lifecycleScope.launch(Dispatchers.IO) {
            val manifest = getOrLoadManifest(appPath)
            if (manifest?.torrServer == true && com.example.torrent.TorrServerManager.isBinaryAvailable(this@WebAppActivity)) {
                com.example.torrent.TorrServerManager.start(
                    context = this@WebAppActivity,
                    optionsJson = manifest.torrServerOptionsJson,
                    clientKey = torrClientKey
                )
            }
        }
        nativeBridge = NativeJsBridge(
            context = this,
            webViewProvider = { webView },
            coroutineScope = lifecycleScope,
            currentAppPathProvider = { currentUrlSnapshot.ifBlank { appPath } },
            currentAppTitleProvider = { currentTitleSnapshot.ifBlank { initialTitle } },
            sharedTextProvider = { sharedText },
            sharedSubjectProvider = { sharedSubject },
            onClearSharedText = {
                sharedText = ""
                sharedSubject = ""
            },
            isHeadlessMode = false,
            pendingActionProvider = { pendingActionJson },
            onClearPendingAction = {
                pendingActionJson = ""
                hasUndeliveredAction = false
            },
            onEnterPip = { w, h -> enterPictureInPictureCompat(w, h) },
            onSetAutoPip = { enabled -> autoPipEnabled = enabled },
            isInPipProvider = { inPipMode },
            onCloseApp = {
                if (!isFinishing && !isDestroyed) {
                    finishAndRemoveTask()
                }
            },
            browserControllerProvider = {
                if (::snifferBrowserController.isInitialized) snifferBrowserController else null
            },
            inlinePlayerControllerProvider = {
                if (::inlineExoPlayerController.isInitialized) inlineExoPlayerController else null
            },
            onSetFullscreen = { enabled ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        toggleFullscreen(enabled)
                    }
                }
            },
            isFullscreenProvider = { isFullscreen },
            onSetOrientation = { mode ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        setOrientationMode(mode)
                    }
                }
            },
            onSetScreenBrightness = { level ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        if (::inlineExoPlayerController.isInitialized && inlineExoPlayerController.isActive()) {
                            brightnessOverriddenDuringInlinePlayer = level >= 0f
                        } else if (level < 0f) {
                            brightnessOverriddenDuringInlinePlayer = false
                        }
                        val lp = window.attributes
                        lp.screenBrightness = level
                        window.attributes = lp
                    }
                }
            },
            screenBrightnessProvider = { window.attributes.screenBrightness },
            onShowOverlay = { configJson -> enterOverlayMode(configJson) },
            onRestoreFromOverlay = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        restoreFromOverlayMode(bringToFront = true)
                    }
                }
                true
            },
            onHideOverlay = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        hideOverlayMode()
                    }
                }
                true
            },
            isOverlayActiveProvider = { FloatingOverlayManager.isOwnedBy(this) }
        )

        keepAliveEnabled = MiniAppKeepAliveService.registerIfEnabled(this, appPath, initialTitle)
        val kaListener: (String, Boolean) -> Unit = { changedKey, enabled ->
            val currentKey = MiniAppKeepAliveService.canonicalKey(currentUrlSnapshot.ifBlank { appPath })
            if (changedKey == currentKey) {
                runOnUiThread {
                    keepAliveEnabled = enabled
                    updateKeepAliveSubtitle()
                }
            }
        }
        keepAliveListener = kaListener
        MiniAppKeepAliveService.addStateListener(kaListener)

        val mpListener: (String, Boolean) -> Unit = { mediaAppPath, isPlaying ->
            val currentApp = currentUrlSnapshot.ifBlank { appPath }
            if (mediaAppPath.isBlank() || LiveMiniAppHostRegistry.matchesAppPath(currentApp, mediaAppPath)) {
                runOnUiThread {
                    val wv = webView
                    if (wv != null && !isFinishing && !isDestroyed) {
                        updateWebViewRendererPriority(wv, forceImportant = isPlaying || keepAliveEnabled)
                        if (isPlaying) {
                            (wv as? MiniAppWebView)?.ensureBackgroundMediaVisible()
                            isWebViewPaused = false
                            if (::snifferBrowserController.isInitialized) {
                                snifferBrowserController.wakeActiveTabForBackgroundPlayback()
                            }
                        }
                    }
                }
            }
        }
        mediaPlaybackListener = mpListener
        MiniAppMediaService.addPlaybackStateListener(mpListener)

        setupViews()
        applyLaunchFullscreenPref()
        updateTaskDescription(initialTitle, appPath)
        setupBackNavigation()
        setupWebView()
        loadApp()
    }

    private fun shouldKeepAliveInBackground(): Boolean {
        if (FloatingOverlayManager.isOwnedBy(this)) return true
        val currentApp = currentUrlSnapshot.ifBlank { appPath }
        return keepAliveEnabled || MiniAppMediaService.isMediaActivelyPlayingFor(currentApp)
    }

    private fun buildOverlayRestoreIntent(): Intent {
        val currentApp = currentUrlSnapshot.ifBlank { appPath }
        val currentTitle = currentTitleSnapshot.ifBlank { initialTitle }
        return createLaunchIntent(this, appPath.ifBlank { currentApp }, currentTitle).apply {
            putExtra(EXTRA_RESTORE_FROM_OVERLAY, true)
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
    }

    private fun enterOverlayMode(configJson: String?): Boolean {
        if (isFinishing || isDestroyed) return false
        val wv = webView ?: return false
        if (!FloatingOverlayManager.hasOverlayPermission(this)) return false
        if (customView != null) {
            exitCustomViewFullscreen()
        }
        val config = FloatingOverlayManager.parseConfig(configJson)
        val currentApp = currentUrlSnapshot.ifBlank { appPath }
        val currentTitle = currentTitleSnapshot.ifBlank { initialTitle }
        val started = FloatingOverlayManager.show(
            activity = this,
            webView = wv,
            contextWrapper = webViewContextWrapper,
            appPath = currentApp,
            appTitle = currentTitle,
            restoreIntent = buildOverlayRestoreIntent(),
            config = config,
            onRestore = {
                runOnUiThread { reattachWebViewFromOverlay() }
            },
            onHide = {
                runOnUiThread { reattachWebViewFromOverlay() }
            }
        )
        if (started) {
            updateWebViewRendererPriority(wv, forceImportant = true)
            (wv as? MiniAppWebView)?.ensureBackgroundMediaVisible()
            isWebViewPaused = false
            // Gently drop re-creatable RAM-only launcher/gallery caches while floating (disk caches stay untouched).
            com.example.ui.invalidateMiniAppIconCache()
            NativeMediaStoreBridge.trimMemoryCache()
            dispatchOverlayModeEvent(true)
            // Keep Activity alive in memory (never finish()) so single WebView & bridge stay healthy.
            runCatching { moveTaskToBack(true) }
        }
        return started
    }

    private fun restoreFromOverlayMode(bringToFront: Boolean): Boolean {
        if (!FloatingOverlayManager.isOwnedBy(this)) return false
        return if (bringToFront) {
            FloatingOverlayManager.restore()
        } else {
            FloatingOverlayManager.hide(notifyOwner = true)
        }
    }

    private fun hideOverlayMode(): Boolean {
        if (!FloatingOverlayManager.isOwnedBy(this)) return false
        return FloatingOverlayManager.hide(notifyOwner = true)
    }

    private fun reattachWebViewFromOverlay() {
        val wv = webView ?: return
        webViewContextWrapper?.baseContext = this
        if (::webViewContainer.isInitialized && wv.parent !== webViewContainer) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            webViewContainer.removeAllViews()
            webViewContainer.addView(wv)
        }
        val inlineActive = ::inlineExoPlayerController.isInitialized && inlineExoPlayerController.isActive()
        val bg = if (inlineActive) Color.TRANSPARENT else Color.BLACK
        wv.setBackgroundColor(bg)
        if (::webViewContainer.isInitialized) {
            webViewContainer.setBackgroundColor(bg)
        }
        if (!isFinishing && !isDestroyed) {
            applyCurrentChromeState(force = false)
            dispatchOverlayModeEvent(false)
        }
    }

    private fun dispatchOverlayModeEvent(active: Boolean) {
        val wv = webView ?: return
        val script = MiniAppWebScripts.buildOverlayModeDispatchScript(active)
        runCatching { wv.evaluateJavascript(script, null) }
    }

    private fun updateWebViewRendererPriority(wv: WebView? = webView, forceImportant: Boolean = false) {
        if (wv == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val wantImportant = forceImportant || shouldKeepAliveInBackground()
        if (lastRendererPriorityImportant == wantImportant) return
        try {
            if (wantImportant) {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } else {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
            }
            lastRendererPriorityImportant = wantImportant
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update WebView renderer priority", e)
        }
    }

    private fun updateKeepAliveSubtitle() {
        if (!::subtitleTextView.isInitialized) return
        if (keepAliveEnabled) {
            subtitleTextView.text = if (sharedText.isNotEmpty()) "Keep Alive • Shared Ready" else "Keep Alive ON"
            subtitleTextView.setTextColor(Color.parseColor("#6FCF97"))
        } else {
            subtitleTextView.text = if (sharedText.isNotEmpty()) "Shared Payload Ready" else "Native Runner"
            subtitleTextView.setTextColor(Color.parseColor("#8C97AA"))
        }
    }

    private fun toggleKeepAlive() {
        val currentApp = currentUrlSnapshot.ifBlank { appPath }
        val currentTitle = currentTitleSnapshot.ifBlank { initialTitle }
        val next = !keepAliveEnabled
        keepAliveEnabled = next
        MiniAppKeepAliveService.setAppKeepAliveEnabled(this, currentApp, currentTitle, next)
        updateKeepAliveSubtitle()
        Toast.makeText(
            this,
            if (next) "Keep Alive ON — stays active in background" else "Keep Alive OFF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private var cachedManifestPath: String = ""
    private var cachedManifestConfig: MiniAppManifestConfig? = null

    private fun getOrLoadManifest(path: String): MiniAppManifestConfig? {
        if (path != cachedManifestPath) {
            cachedManifestPath = path
            cachedManifestConfig = parseOptionalManifestForApp(this, path)
        }
        return cachedManifestConfig
    }

    private fun applyLaunchFullscreenPref() {
        val manifest = getOrLoadManifest(appPath)
        if (manifest?.keepAlive == true && !keepAliveEnabled) {
            keepAliveEnabled = true
            MiniAppKeepAliveService.setAppKeepAliveEnabled(this, appPath, initialTitle, true)
            updateKeepAliveSubtitle()
            updateWebViewRendererPriority(webView, forceImportant = true)
        }
        if (manifest?.autoPip == true) {
            autoPipEnabled = true
        }
        if (manifest?.landscape == true && !inPipMode && !isLandscapeLocked) {
            isLandscapeLocked = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            updateOrientationButton()
        }
        val latestConfig = LaunchDisplayConfig.load(this)
        launchDisplayConfig = latestConfig
        isToolbarTemporarilyRevealed = false
        if (!inPipMode && !isFullscreen && customView == null) {
            applyCurrentChromeState(force = true)
        }
        if (manifest?.fullscreen == true && !inPipMode && !isFullscreen) {
            toggleFullscreen(true)
        }
    }

    private fun toRealAppUrl(url: String?): String {
        if (url.isNullOrBlank()) return appPath
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return url
        }
        if (uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
            val localFile = resolveVirtualUriToLocalFile(uri, virtualAppRootDir, virtualFolderName)
            if (localFile != null) {
                val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
                val fragment = uri.encodedFragment?.let { "#$it" }.orEmpty()
                return "file://${localFile.absolutePath}$query$fragment"
            }
            return appPath
        }
        return url
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val previousBaseUrl = appPath.substringBefore("?").substringBefore("#")
        val incomingSharedText = intent.getStringExtra(EXTRA_SHARED_TEXT)
            ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: ""
        val incomingSharedSubject = intent.getStringExtra(EXTRA_SHARED_SUBJECT)
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""
        extractIntentTarget(intent)
        val newBaseUrl = appPath.substringBefore("?").substringBefore("#")

        if (::titleTextView.isInitialized) {
            titleTextView.text = initialTitle
        }
        keepAliveEnabled = MiniAppKeepAliveService.registerIfEnabled(this, appPath, initialTitle)
        updateKeepAliveSubtitle()
        updateTaskDescription(initialTitle, appPath)
        webView?.let { LiveMiniAppHostRegistry.updateMetadata(it, currentUrlSnapshot.ifBlank { appPath }, currentTitleSnapshot.ifBlank { initialTitle }) }

        val restoreFromOverlay = intent.getBooleanExtra(EXTRA_RESTORE_FROM_OVERLAY, false)
        if (restoreFromOverlay) {
            intent.removeExtra(EXTRA_RESTORE_FROM_OVERLAY)
            if (FloatingOverlayManager.isOwnedBy(this)) {
                restoreFromOverlayMode(bringToFront = false)
            }
        }

        val sameAppAlreadyLoaded = webView != null && previousBaseUrl.isNotBlank() && previousBaseUrl == newBaseUrl
        if (sameAppAlreadyLoaded) {
            // Deliver notification/widget action or incoming shared text live without reloading the open card
            if (hasUndeliveredAction && pendingActionJson.isNotBlank()) {
                val actionToDeliver = pendingActionJson
                hasUndeliveredAction = false
                webView?.evaluateJavascript(MiniAppWebScripts.buildActionDispatchScript(actionToDeliver), null)
            }
            if (incomingSharedText.isNotEmpty()) {
                webView?.evaluateJavascript(
                    MiniAppWebScripts.buildSharedTextDispatchScript(incomingSharedText, incomingSharedSubject),
                    null
                )
            }
            if (intent.action == Intent.ACTION_VIEW && !restoreFromOverlay) {
                applyLaunchFullscreenPref()
            }
        } else {
            loadApp()
            applyLaunchFullscreenPref()
        }
    }

    override fun onStart() {
        super.onStart()
        // If this MiniApp returns to the foreground (via notification or Recents), re-attach its floating WebView.
        if (FloatingOverlayManager.isOwnedBy(this)) {
            intent?.removeExtra(EXTRA_RESTORE_FROM_OVERLAY)
            restoreFromOverlayMode(bringToFront = false)
        }
        // Resume WebView in onStart() (ahead of onResume & first draw) so Chromium wakes up
        // and begins rasterizing tiles as soon as the Activity returns from Recents.
        updateWebViewRendererPriority(webView, forceImportant = true)
        if (isWebViewPaused) {
            isWebViewPaused = false
            webView?.onResume()
            webView?.resumeTimers()
        }
        if (needsResumeVisualSync) {
            needsResumeVisualSync = false
            armResumeVisualSync()
        }
        if (::inlineExoPlayerController.isInitialized) {
            inlineExoPlayerController.setHostVisible(true)
        }
    }

    override fun onPause() {
        isActivityResumed = false
        MiniAppStorageManager.flushAllPendingAsync()
        super.onPause()
        webView?.let { LiveMiniAppHostRegistry.markForeground(it, false) }
        // Do NOT call webView.onPause() here: during Recents gestures, notification shade, or dialogs
        // the window is still visible, and pausing here tears down Chromium compositor tiles prematurely.
        // Background pausing for non-keepAlive MiniApps happens in onStop() once truly hidden.
    }

    override fun onStop() {
        MiniAppStorageManager.flushAllPendingAsync()
        super.onStop()
        releaseResumeVisualSync(forceInvalidate = false)
        // Android destroys the Activity's BLAST surface once STOPPED; arm visual-state sync on next start
        // so SnapshotStartingWindow stays up until WebView commits its rendered tiles to the new surface.
        needsResumeVisualSync = true
        // Keep active media or opted-in Keep Alive WebViews running; pause others once truly backgrounded.
        if (shouldKeepAliveInBackground()) {
            updateWebViewRendererPriority(webView, forceImportant = true)
            if (isWebViewPaused) {
                isWebViewPaused = false
                webView?.onResume()
                webView?.resumeTimers()
            }
            if (::snifferBrowserController.isInitialized) {
                snifferBrowserController.wakeActiveTabForBackgroundPlayback()
            }
        } else {
            updateWebViewRendererPriority(webView, forceImportant = false)
            if (!isWebViewPaused) {
                isWebViewPaused = true
                webView?.onPause()
            }
        }
        if (::inlineExoPlayerController.isInitialized) {
            inlineExoPlayerController.onHostStop(
                keepPlaying = inPipMode || shouldKeepAliveInBackground()
            )
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (pendingReloadOnResume && !isFinishing && !isDestroyed) {
            pendingReloadOnResume = false
            releaseResumeVisualSync(forceInvalidate = false)
            setupWebView()
            loadApp()
        }
        webView?.let { LiveMiniAppHostRegistry.markForeground(it, true) }
        updateWebViewRendererPriority(webView, forceImportant = true)
        if (isWebViewPaused) {
            isWebViewPaused = false
            webView?.onResume()
            webView?.resumeTimers()
        }
        if (!inPipMode && !isFullscreen && customView == null) {
            val latestConfig = LaunchDisplayConfig.load(this)
            if (latestConfig != launchDisplayConfig) {
                launchDisplayConfig = latestConfig
                isToolbarTemporarilyRevealed = false
                applyCurrentChromeState(force = false)
            }
        }
    }

    private fun armResumeVisualSync() {
        releaseResumeVisualSync(forceInvalidate = false)
        if (isFinishing || isDestroyed || inPipMode || customView != null || FloatingOverlayManager.isOwnedBy(this)) return
        val targetWebView = (if (::snifferBrowserController.isInitialized) {
            snifferBrowserController.getActiveVisibleWebView()
        } else null) ?: webView ?: return
        if (targetWebView === webView && ::webViewContainer.isInitialized && targetWebView.parent !== webViewContainer) return
        if (targetWebView.url.isNullOrBlank()) return

        val decor = window?.decorView ?: return
        val token = ++resumeVisualSyncToken
        resumeVisualCallbackArmed = false

        val timeoutRunnable = Runnable {
            if (resumeVisualSyncToken == token) {
                releaseResumeVisualSync(forceInvalidate = true)
            }
        }
        resumeVisualSyncTimeoutRunnable = timeoutRunnable

        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (resumeVisualSyncToken != token || isFinishing || isDestroyed) {
                    releaseResumeVisualSync(forceInvalidate = false)
                    return true
                }
                if (!resumeVisualCallbackArmed) {
                    resumeVisualCallbackArmed = true
                    // First pre-draw after BLAST surface recreation: hold SnapshotStartingWindow
                    // until Chromium commits a rendered frame (or short 120ms safety ceiling).
                    try {
                        targetWebView.postInvalidateOnAnimation()
                        targetWebView.postVisualStateCallback(token, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                val finishSync = {
                                    if (requestId == token && resumeVisualSyncToken == token) {
                                        releaseResumeVisualSync(forceInvalidate = true)
                                    }
                                }
                                if (Looper.myLooper() == Looper.getMainLooper()) {
                                    finishSync()
                                } else {
                                    mainHandler.post(finishSync)
                                }
                            }
                        })
                    } catch (_: Throwable) {
                        releaseResumeVisualSync(forceInvalidate = false)
                        return true
                    }
                    mainHandler.removeCallbacks(timeoutRunnable)
                    mainHandler.postDelayed(timeoutRunnable, 120L)
                }
                return false
            }
        }
        resumePreDrawListener = listener
        decor.viewTreeObserver.addOnPreDrawListener(listener)
        // Outer fallback ceiling in case onPreDraw is not triggered
        mainHandler.postDelayed(timeoutRunnable, 180L)
    }

    private fun releaseResumeVisualSync(forceInvalidate: Boolean) {
        resumeVisualSyncToken++
        resumeVisualSyncTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        resumeVisualSyncTimeoutRunnable = null
        resumeVisualCallbackArmed = false
        val listener = resumePreDrawListener
        resumePreDrawListener = null
        val decor = window?.decorView
        if (listener != null && decor != null && decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.removeOnPreDrawListener(listener)
        }
        if (forceInvalidate && decor != null && !isFinishing && !isDestroyed) {
            decor.invalidate()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (autoPipEnabled && !inPipMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureCompat(16, 9)
        }
    }

    @Suppress("DEPRECATION")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            releaseResumeVisualSync(forceInvalidate = false)
        }
        if (::progressBar.isInitialized && isInPictureInPictureMode) {
            progressBar.visibility = View.GONE
        }
        applyCurrentChromeState(force = false)
        webView?.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('miniapp_pip_changed', { detail: { isInPictureInPictureMode: $isInPictureInPictureMode } }));",
            null
        )
    }

    private fun enterPictureInPictureCompat(aspectW: Int = 16, aspectH: Int = 9): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val safeW = if (aspectW > 0) aspectW else 16
            val safeH = if (aspectH > 0) aspectH else 9
            val ratioVal = safeW.toFloat() / safeH.toFloat()
            val clampedRatio = when {
                ratioVal < 0.42f -> Rational(42, 100)
                ratioVal > 2.38f -> Rational(238, 100)
                else -> Rational(safeW, safeH)
            }
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(clampedRatio)
                .build()
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            Log.w(TAG, "enterPictureInPictureMode failed", e)
            false
        }
    }

    private fun extractIntentTarget(intent: Intent?) {
        val rawPath = intent?.getStringExtra(EXTRA_APP_PATH)
            ?: intent?.dataString
            ?: ""

        if (intent?.getBooleanExtra(EXTRA_DISMISS_NOTIFICATION_ON_LAUNCH, false) == true) {
            val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
            val notifTag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG).orEmpty()
            if (notifId >= 0) {
                NotificationEngine.dismissNotification(this, notifTag, notifId)
            }
        }

        val incomingActionJson = intent?.getStringExtra(EXTRA_PENDING_ACTION_JSON).orEmpty()
        if (incomingActionJson.isNotBlank()) {
            pendingActionJson = incomingActionJson
            hasUndeliveredAction = true
        }

        val incomingSharedText = intent?.getStringExtra(EXTRA_SHARED_TEXT)
            ?: intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: ""
        val incomingSharedSubject = intent?.getStringExtra(EXTRA_SHARED_SUBJECT)
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""

        if (incomingSharedText.isNotEmpty()) {
            sharedText = incomingSharedText
        }
        if (incomingSharedSubject.isNotEmpty()) {
            sharedSubject = incomingSharedSubject
        }

        if (sharedText.isEmpty() && rawPath.contains("sharedText=")) {
            try {
                val parsedUri = Uri.parse(rawPath)
                parsedUri.getQueryParameter("sharedText")?.let {
                    if (it.isNotEmpty()) sharedText = it
                }
                parsedUri.getQueryParameter("sharedSubject")?.let {
                    if (it.isNotEmpty()) sharedSubject = it
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error parsing sharedText from URI", e)
            }
        }

        var resolved = ShortcutHelper.resolveLaunchUrl(this, rawPath)
        if (sharedText.isNotEmpty() && !resolved.contains("sharedText=")) {
            resolved = ShortcutHelper.appendQueryParam(resolved, "sharedText", sharedText)
            if (sharedSubject.isNotEmpty() && !resolved.contains("sharedSubject=")) {
                resolved = ShortcutHelper.appendQueryParam(resolved, "sharedSubject", sharedSubject)
            }
        }

        appPath = resolved
        currentUrlSnapshot = resolved
        val cleanFilePath = appPath.removePrefix("file://").substringBefore("?").substringBefore("#")
        initialTitle = intent?.getStringExtra(EXTRA_APP_TITLE)
            ?: File(cleanFilePath).parentFile?.name
            ?: "MiniApp"
        currentTitleSnapshot = initialTitle
    }

    private fun setupViews() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#000000"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        contentLinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootContainer.addView(contentLinearLayout)

        // 1. Status bar spacer (prevents topBar from under-running the camera notch)
        statusBarSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
            setBackgroundColor(Color.parseColor("#000000"))
        }
        contentLinearLayout.addView(statusBarSpacer)

        // 2. Horizontal Progress Bar (Matte Muted Sage, zero neon glow)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(2)
            )
            isIndeterminate = false
            max = 100
            progressTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
            visibility = View.GONE
        }
        contentLinearLayout.addView(progressBar)

        // 3. Compact Top Control Bar
        topBarCard = createTopBar()
        contentLinearLayout.addView(topBarCard)

        // 4. Shared stage for inline ExoPlayer underlay + host MiniApp WebView + frameless Browser Slot
        val webViewStage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1.0f
            )
            setBackgroundColor(Color.parseColor("#000000"))
        }

        inlinePlayerContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        webViewStage.addView(inlinePlayerContainer)

        webViewContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#000000"))
        }
        webViewStage.addView(webViewContainer)

        browserSlotContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        webViewStage.addView(browserSlotContainer)
        contentLinearLayout.addView(webViewStage)

        // 5. Navigation bar spacer (prevents web content bottom from being covered)
        navigationBarSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
            setBackgroundColor(Color.parseColor("#000000"))
        }
        contentLinearLayout.addView(navigationBarSpacer)

        // 6. Root fullscreen FrameLayout for HTML5 WebChromeClient customView (immersive video fullscreen)
        customViewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#000000"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        rootContainer.addView(customViewContainer)

        launchDisplayConfig = LaunchDisplayConfig.load(this)

        // WindowInsets handling:
        // - In explicit immersive/video fullscreen or PiP: remove ALL spacers and side cutout paddings
        //   so video playback extends 100% edge-to-edge underneath the selfie camera cutout.
        // - In normal mode: respect the user's granular LaunchDisplayConfig toggles independently
        //   while keeping portrait display cutouts safe so content never collides with the punch-hole.
        // Diff-guard all mutations so Recents resume inset re-dispatches never trigger spurious WebView re-layouts.
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val statusBarsIgnoringVis = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            val measuredTop = maxOf(statusBars.top, statusBarsIgnoringVis.top, cutout.top)
            if (measuredTop > 0) {
                cachedSafeTopPx = measuredTop
            }
            val safeTop = if (measuredTop > 0) measuredTop else cachedSafeTopPx

            val trueImmersive = isTrueImmersiveMode()
            val hideStatus = effectiveHideStatusBar()
            val hideNav = effectiveHideNavigationBar()

            val targetTopHeight = when {
                trueImmersive -> 0
                hideStatus -> cutout.top
                else -> safeTop
            }
            val desiredTopVis = if (targetTopHeight > 0 && !trueImmersive) View.VISIBLE else View.GONE
            if (statusBarSpacer.visibility != desiredTopVis) {
                statusBarSpacer.visibility = desiredTopVis
            }
            if (!trueImmersive && statusBarSpacer.layoutParams.height != targetTopHeight) {
                statusBarSpacer.layoutParams = statusBarSpacer.layoutParams.apply {
                    height = targetTopHeight
                }
            }

            // In explicit immersive/video fullscreen or PiP, zero out horizontal cutout & nav-bar padding
            // so PlayerView and WebView occupy 100% of the physical display width (no black pillar bars).
            val sideLeft = if (trueImmersive) 0 else maxOf(cutout.left, if (!hideNav) navBars.left else 0)
            val sideRight = if (trueImmersive) 0 else maxOf(cutout.right, if (!hideNav) navBars.right else 0)
            if (contentLinearLayout.paddingLeft != sideLeft || contentLinearLayout.paddingRight != sideRight) {
                contentLinearLayout.setPadding(sideLeft, 0, sideRight, 0)
            }

            val bottomHeight = if (!hideNav && !trueImmersive) {
                maxOf(navBars.bottom, ime.bottom)
            } else {
                ime.bottom
            }
            val desiredBottomVis = if (bottomHeight > 0) View.VISIBLE else View.GONE
            if (navigationBarSpacer.visibility != desiredBottomVis) {
                navigationBarSpacer.visibility = desiredBottomVis
            }
            if (navigationBarSpacer.layoutParams.height != bottomHeight) {
                navigationBarSpacer.layoutParams = navigationBarSpacer.layoutParams.apply {
                    height = bottomHeight
                }
            }
            WindowInsetsCompat.CONSUMED
        }

        setContentView(rootContainer)
        applyCurrentChromeState(force = true)
    }

    private fun createTopBar(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val heightPx = dpToPx(48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            ).apply {
                leftMargin = dpToPx(8)
                rightMargin = dpToPx(8)
                topMargin = dpToPx(2)
                bottomMargin = dpToPx(4)
            }
            setPadding(dpToPx(6), 0, dpToPx(6), 0)

            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#10131C"), Color.parseColor("#04050A"))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(16).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#30FFFFFF"))
            }
            elevation = 0f

            // Back button
            backButton = createNavButton(R.drawable.ic_nav_back, "Back") {
                if (webView?.canGoBack() == true) {
                    webView?.goBack()
                } else {
                    finish()
                }
            }
            addView(backButton)

            // Forward button
            forwardButton = createNavButton(R.drawable.ic_nav_forward, "Forward") {
                webView?.goForward()
            }
            addView(forwardButton)

            // Reload button
            val refreshButton = createNavButton(R.drawable.ic_nav_refresh, "Reload") {
                webView?.reload()
            }
            addView(refreshButton)

            // Title and Subtitle Container (tap to toggle Keep Alive)
            val textLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dpToPx(6)
                    rightMargin = dpToPx(6)
                }
                setOnClickListener { toggleKeepAlive() }
            }

            titleTextView = TextView(context).apply {
                text = initialTitle
                setTextColor(Color.parseColor("#F5F7FA"))
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            textLayout.addView(titleTextView)

            subtitleTextView = TextView(context).apply {
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            updateKeepAliveSubtitle()
            textLayout.addView(subtitleTextView)
            addView(textLayout)

            // Add to Home Screen / Quick Settings Tile button
            val pinHomeButton = createNavButton(R.drawable.ic_add_to_home, "Add to Home screen or Quick Settings") {
                showRenameAndPinDialog()
            }.apply {
                imageTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
            }
            addView(pinHomeButton)

            // Landscape / Portrait orientation toggle button
            orientationButton = createNavButton(R.drawable.ic_nav_landscape, getString(R.string.switch_to_landscape)) {
                toggleLandscapeOrientation()
            }
            updateOrientationButton()
            addView(orientationButton)

            // Fullscreen toggle button
            val fullscreenButton = createNavButton(R.drawable.ic_nav_fullscreen, "Fullscreen") {
                toggleFullscreen(true)
            }
            addView(fullscreenButton)

            // Close button
            val closeButton = createNavButton(R.drawable.ic_nav_close, "Close") {
                finish()
            }
            addView(closeButton)
        }
    }

    /**
     * Shows a dialog allowing the user to customize/rename the shortcut label before pinning to the Home screen,
     * OR add/bind this MiniApp directly to the Android Quick Settings Tile!
     */
    private fun showRenameAndPinDialog() {
        val currentTitle = titleTextView.text?.toString()?.takeIf { it.isNotBlank() } ?: initialTitle
        val currentUrl = toRealAppUrl(webView?.url?.takeIf { it.isNotBlank() } ?: appPath)
            .substringBefore("?sharedText=")
            .substringBefore("&sharedText=")
        val defaultIconFile = ShortcutHelper.findDefaultIconFile(currentUrl)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(20), dpToPx(12), dpToPx(20), dpToPx(4))
        }

        val nameInput = EditText(this).apply {
            setText(currentTitle)
            setSelection(text.length)
            hint = "Shortcut / Tile Name"
            setSingleLine(true)
        }
        container.addView(nameInput)

        val iconNote = TextView(this).apply {
            text = if (defaultIconFile != null) {
                "Custom icon detected: ${defaultIconFile.name}"
            } else {
                "Auto-generated icon (or place icon.png in folder)"
            }
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dpToPx(4), dpToPx(6), 0, 0)
        }
        container.addView(iconNote)

        AlertDialog.Builder(this)
            .setTitle("Pin MiniApp")
            .setMessage("Choose how to add this MiniApp to your Home screen:")
            .setView(container)
            .setPositiveButton("Home Shortcut") { _, _ ->
                val customName = nameInput.text?.toString()?.trim().orEmpty().ifBlank { currentTitle }
                val success = ShortcutHelper.pinShortcut(
                    context = this,
                    name = customName,
                    appPath = currentUrl,
                    iconPath = defaultIconFile?.absolutePath,
                    currentAppUrl = currentUrl
                )
                if (success) {
                    Toast.makeText(
                        this,
                        "Added '$customName' to Home screen",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        this,
                        getString(R.string.shortcut_unsupported),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNeutralButton("Live Widget") { _, _ ->
                val pinned = com.example.widget.MiniAppWidgetProvider.pinAppWidget(this, currentUrl)
                if (pinned) {
                    Toast.makeText(this, "Live Widget pin requested!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Widget pinning not supported by your launcher", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createNavButton(drawableRes: Int, desc: String, onClick: () -> Unit): ImageButton {
        val widthPx = dpToPx(32)
        val heightPx = dpToPx(44)
        return ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx).apply {
                setMargins(dpToPx(1), 0, dpToPx(1), 0)
            }
            setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4))
            setImageResource(drawableRes)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
            val rippleMask = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            val rippleBg = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(Color.argb(48, 255, 255, 255)),
                null,
                rippleMask
            )
            background = if (isAndroidTv(this@WebAppActivity)) {
                val focusedRing = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(10).toFloat()
                    setColor(Color.argb(42, 111, 207, 151))
                    setStroke(dpToPx(2), Color.parseColor("#6FCF97"))
                }
                StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), focusedRing)
                    addState(intArrayOf(), rippleBg)
                }
            } else {
                rippleBg
            }
            isFocusable = true
            contentDescription = desc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { onClick() }
        }
    }

    private fun focusFirstToolbarButton(): Boolean {
        if (!::topBarCard.isInitialized || topBarCard.visibility != View.VISIBLE) return false
        for (i in 0 until topBarCard.childCount) {
            val child = topBarCard.getChildAt(i)
            if (child is ImageButton && child.isShown && child.isFocusable) {
                return child.requestFocus()
            }
        }
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            isAndroidTv(this) &&
            !isFinishing &&
            !isDestroyed &&
            !FloatingOverlayManager.isOwnedBy(this) &&
            customView == null &&
            !inPipMode &&
            !isFullscreen &&
            ::topBarCard.isInitialized
        ) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    if (topBarCard.visibility != View.VISIBLE) {
                        isToolbarTemporarilyRevealed = true
                        applyCurrentChromeState(force = false)
                        topBarCard.post { focusFirstToolbarButton() }
                        return true
                    }
                    if (focusFirstToolbarButton()) return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    val activeWeb = webView
                    val focused = currentFocus
                    val focusInsideWeb = activeWeb != null &&
                        (focused === activeWeb || (focused != null && isDescendantOf(focused, activeWeb)))
                    if (topBarCard.visibility == View.VISIBLE &&
                        focusInsideWeb &&
                        activeWeb != null &&
                        !activeWeb.canScrollVertically(-1)
                    ) {
                        if (focusFirstToolbarButton()) return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(view: View, ancestor: ViewGroup): Boolean {
        var current = view.parent
        while (current is ViewGroup) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun toggleLandscapeOrientation() {
        val currentlyLandscape = isLandscapeLocked ||
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!currentlyLandscape) {
            isLandscapeLocked = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            isLandscapeLocked = false
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        updateOrientationButton()
    }

    private fun updateOrientationButton() {
        if (!::orientationButton.isInitialized) return
        val inLandscape = isLandscapeLocked ||
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (inLandscape) {
            orientationButton.setImageResource(R.drawable.ic_nav_portrait)
            orientationButton.imageTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
            orientationButton.contentDescription = getString(R.string.leave_landscape)
        } else {
            orientationButton.setImageResource(R.drawable.ic_nav_landscape)
            orientationButton.imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
            orientationButton.contentDescription = getString(R.string.switch_to_landscape)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val geometryChanged = newConfig.orientation != lastConfigOrientation ||
            newConfig.screenWidthDp != lastScreenWidthDp ||
            newConfig.screenHeightDp != lastScreenHeightDp
        lastConfigOrientation = newConfig.orientation
        lastScreenWidthDp = newConfig.screenWidthDp
        lastScreenHeightDp = newConfig.screenHeightDp

        isLandscapeLocked = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        updateOrientationButton()
        if (geometryChanged) {
            cachedSafeTopPx = 0
            if (::rootContainer.isInitialized) {
                ViewCompat.requestApplyInsets(rootContainer)
            }
        }
    }

    private fun isTrueImmersiveMode(): Boolean = isFullscreen || inPipMode || customView != null

    private fun effectiveHideToolbar(): Boolean =
        isTrueImmersiveMode() || (launchDisplayConfig.hideRunnerToolbar && !isToolbarTemporarilyRevealed)

    private fun effectiveHideStatusBar(): Boolean = isTrueImmersiveMode() || launchDisplayConfig.hideStatusBar

    private fun effectiveHideNavigationBar(): Boolean = isTrueImmersiveMode() || launchDisplayConfig.hideNavigationBar

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isFinishing && !isDestroyed && !FloatingOverlayManager.isOwnedBy(this)) {
            val hideStatus = effectiveHideStatusBar()
            val hideNav = effectiveHideNavigationBar()
            if (hideStatus || hideNav) {
                val desired = ChromeApplyState(
                    isImmersive = isTrueImmersiveMode(),
                    hideStatus = hideStatus,
                    hideNav = hideNav
                )
                appliedChromeState = desired
                applyWindowChromeState(desired, previousState = null)
            }
        }
    }

    private fun applyWindowChromeState(state: ChromeApplyState, previousState: ChromeApplyState?) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val targetCutoutMode = if (state.isImmersive) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
            val attrs = window.attributes
            if (attrs.layoutInDisplayCutoutMode != targetCutoutMode) {
                attrs.layoutInDisplayCutoutMode = targetCutoutMode
                window.attributes = attrs
            }
        }

        val anchorView = if (::rootContainer.isInitialized && rootContainer.isAttachedToWindow) {
            rootContainer
        } else {
            window.decorView
        }
        val insetsController = WindowCompat.getInsetsController(window, anchorView)
        val hideMask = (if (state.hideStatus) WindowInsetsCompat.Type.statusBars() else 0) or
            (if (state.hideNav) WindowInsetsCompat.Type.navigationBars() else 0)
        // Only explicitly show bars that were previously hidden (or when showing everything).
        // Always invoke show() BEFORE hide() so OEM InsetsControllers / pre-R compat flags
        // do not cancel hide(navigationBars()) when statusBars remains visible.
        val showMask = when {
            hideMask == 0 -> WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
            else -> (if (!state.hideStatus && previousState?.hideStatus == true) WindowInsetsCompat.Type.statusBars() else 0) or
                (if (!state.hideNav && previousState?.hideNav == true) WindowInsetsCompat.Type.navigationBars() else 0)
        }

        if (showMask != 0) {
            insetsController.show(showMask)
        }
        if (hideMask != 0) {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(hideMask)
        } else {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
    }

    private fun applyCurrentChromeState(force: Boolean) {
        val desired = ChromeApplyState(
            isImmersive = isTrueImmersiveMode(),
            hideStatus = effectiveHideStatusBar(),
            hideNav = effectiveHideNavigationBar()
        )
        val previous = appliedChromeState
        if (force || previous != desired) {
            appliedChromeState = desired
            applyWindowChromeState(desired, previous)
        }

        if (::topBarCard.isInitialized) {
            val targetTopBarVis = if (effectiveHideToolbar()) View.GONE else View.VISIBLE
            if (topBarCard.visibility != targetTopBarVis) {
                topBarCard.visibility = targetTopBarVis
            }
        }
        if (desired.isImmersive) {
            if (::statusBarSpacer.isInitialized && statusBarSpacer.visibility != View.GONE) {
                statusBarSpacer.visibility = View.GONE
            }
            if (::navigationBarSpacer.isInitialized && navigationBarSpacer.visibility != View.GONE) {
                navigationBarSpacer.visibility = View.GONE
            }
            if (::contentLinearLayout.isInitialized &&
                (contentLinearLayout.paddingLeft != 0 || contentLinearLayout.paddingRight != 0)
            ) {
                contentLinearLayout.setPadding(0, 0, 0, 0)
            }
        }
        if (::rootContainer.isInitialized && rootContainer.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(rootContainer)
        }
    }

    private fun toggleFullscreen(enabled: Boolean) {
        val desiredState = if (enabled) {
            ChromeApplyState(isImmersive = true, hideStatus = true, hideNav = true)
        } else {
            ChromeApplyState(
                isImmersive = inPipMode || customView != null,
                hideStatus = inPipMode || customView != null || launchDisplayConfig.hideStatusBar,
                hideNav = inPipMode || customView != null || launchDisplayConfig.hideNavigationBar
            )
        }
        val nextRevealed = if (enabled) false else isToolbarTemporarilyRevealed
        val targetTopBarVis = if (
            enabled || inPipMode || customView != null || (launchDisplayConfig.hideRunnerToolbar && !nextRevealed)
        ) {
            View.GONE
        } else {
            View.VISIBLE
        }
        if (isFullscreen == enabled &&
            isToolbarTemporarilyRevealed == nextRevealed &&
            appliedChromeState == desiredState &&
            ::topBarCard.isInitialized &&
            topBarCard.visibility == targetTopBarVis
        ) {
            return
        }
        isToolbarTemporarilyRevealed = nextRevealed
        isFullscreen = enabled
        applyCurrentChromeState(force = false)
    }

    private fun setOrientationMode(rawMode: String) {
        when (rawMode.trim().lowercase()) {
            "landscape" -> {
                isLandscapeLocked = true
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            "reverse_landscape" -> {
                isLandscapeLocked = true
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            }
            "portrait" -> {
                isLandscapeLocked = false
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
            "sensor", "auto", "unspecified", "" -> {
                isLandscapeLocked = false
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        updateOrientationButton()
    }

    private fun enterCustomViewFullscreen(view: View, callback: WebChromeClient.CustomViewCallback?) {
        // Prevent WebView HTML requestFullscreen() from placing opaque customViewContainer over
        // an active inline ExoPlayer underlay (which previously caused black-screen-with-sound).
        if (::inlineExoPlayerController.isInitialized && inlineExoPlayerController.isActive()) {
            try {
                callback?.onCustomViewHidden()
            } catch (_: Exception) {}
            toggleFullscreen(true)
            setOrientationMode("landscape")
            return
        }
        if (customView != null) {
            try {
                callback?.onCustomViewHidden()
            } catch (_: Exception) {}
            return
        }
        releaseResumeVisualSync(forceInvalidate = false)

        customView = view
        customViewCallback = callback
        (view.parent as? ViewGroup)?.removeView(view)

        customViewContainer.removeAllViews()
        customViewContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        customViewContainer.visibility = View.VISIBLE
        contentLinearLayout.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        applyCurrentChromeState(force = true)

        isLandscapeLocked = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        updateOrientationButton()
    }

    private fun exitCustomViewFullscreen() {
        val activeCustomView = customView
        val activeCallback = customViewCallback
        if (activeCustomView == null && activeCallback == null) return

        customView = null
        customViewCallback = null

        try {
            customViewContainer.removeView(activeCustomView)
            customViewContainer.removeAllViews()
            customViewContainer.visibility = View.GONE
            contentLinearLayout.visibility = View.VISIBLE
        } catch (e: Exception) {
            Log.w(TAG, "Error removing custom fullscreen view", e)
        }

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        try {
            activeCallback?.onCustomViewHidden()
        } catch (e: Exception) {
            Log.w(TAG, "Error invoking CustomViewCallback.onCustomViewHidden", e)
        }

        isLandscapeLocked = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        updateOrientationButton()

        applyCurrentChromeState(force = true)
    }

    private var useSoftwareFallback = false

    private class MiniAppWebView(
        context: Context,
        private val keepAliveCheck: () -> Boolean
    ) : WebView(context) {
        private var lastDispatchedVisibility: Int = View.VISIBLE

        fun ensureBackgroundMediaVisible() {
            if (lastDispatchedVisibility != View.VISIBLE) {
                lastDispatchedVisibility = View.VISIBLE
                super.onWindowVisibilityChanged(View.VISIBLE)
                onResume()
                resumeTimers()
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            // While this MiniApp's media is playing, Keep Alive is ON, or floating in overlay mode,
            // keep WebView timers & JS active in background.
            val effectiveVisibility = if (visibility != View.VISIBLE && keepAliveCheck()) {
                View.VISIBLE
            } else {
                visibility
            }
            lastDispatchedVisibility = effectiveVisibility
            super.onWindowVisibilityChanged(effectiveVisibility)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        destroyWebView()

        isWebViewPaused = false
        lastRendererPriorityImportant = null

        val wrapper = MutableContextWrapper(this)
        webViewContextWrapper = wrapper
        val wv = MiniAppWebView(wrapper) { shouldKeepAliveInBackground() }.apply {
            if (useSoftwareFallback) {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            } else {
                // Keep LAYER_TYPE_NONE so Chromium renders directly via window hardware acceleration
                // without an extra offscreen FBO texture that Android evicts in Recents (causing a 1-frame blink).
                setLayerType(View.LAYER_TYPE_NONE, null)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                lastRendererPriorityImportant = true
            }

            val inlineActive = ::inlineExoPlayerController.isInitialized && inlineExoPlayerController.isActive()
            setBackgroundColor(if (inlineActive) Color.TRANSPARENT else Color.BLACK)

            // Smooth scrolling optimizations
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isNestedScrollingEnabled = false

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true

                // Unrestricted local file fetch/XHR access
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = true

                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                loadWithOverviewMode = true
                useWideViewPort = true
                setGeolocationEnabled(true)
                javaScriptCanOpenWindowsAutomatically = true

                // Touch & scrolling responsiveness
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false

                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                defaultTextEncodingName = "UTF-8"
            }

            // Expose native JavaScript interface for Termux, Shizuku, Shortcuts, Widgets, Notifications, Tile, Share, Clipboard, Files
            addJavascriptInterface(nativeBridge, "Android")
            addJavascriptInterface(nativeBridge, "MiniApp")

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    super.onReceivedTitle(view, title)
                    if (!title.isNullOrBlank()) {
                        titleTextView.text = title
                        currentTitleSnapshot = title
                        view?.let {
                            LiveMiniAppHostRegistry.updateMetadata(
                                it,
                                currentUrlSnapshot.ifBlank { appPath },
                                title
                            )
                        }
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    enterCustomViewFullscreen(view, callback)
                }

                override fun onHideCustomView() {
                    exitCustomViewFullscreen()
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.let {
                        try {
                            it.grant(it.resources)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed granting WebView PermissionRequest", e)
                        }
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, false)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (FloatingOverlayManager.isOwnedBy(this@WebAppActivity)) {
                        filePathCallback?.onReceiveValue(null)
                        return false
                    }
                    this@WebAppActivity.filePathCallback?.onReceiveValue(null)
                    this@WebAppActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (e: Exception) {
                        this@WebAppActivity.filePathCallback = null
                        false
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    Log.d("MiniAppConsole", "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} (${consoleMessage?.lineNumber()})")
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (!isFinishing && !isDestroyed) {
                        finishAndRemoveTask()
                    }
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (isFinishing || isDestroyed || FloatingOverlayManager.isOwnedBy(this@WebAppActivity)) {
                        result?.cancel()
                        return true
                    }
                    AlertDialog.Builder(this@WebAppActivity)
                        .setTitle("MiniApp")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (isFinishing || isDestroyed || FloatingOverlayManager.isOwnedBy(this@WebAppActivity)) {
                        result?.cancel()
                        return true
                    }
                    AlertDialog.Builder(this@WebAppActivity)
                        .setTitle("MiniApp Confirm")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setNegativeButton("Cancel") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                    if (isFinishing || isDestroyed || FloatingOverlayManager.isOwnedBy(this@WebAppActivity)) {
                        result?.cancel()
                        return true
                    }
                    val input = EditText(this@WebAppActivity).apply { setText(defaultValue) }
                    AlertDialog.Builder(this@WebAppActivity)
                        .setTitle("MiniApp Prompt")
                        .setMessage(message)
                        .setView(input)
                        .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                        .setNegativeButton("Cancel") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return super.shouldInterceptRequest(view, request)
                    val urlStr = uri.toString()

                    // Built-in YouTube IFrame embed wrapper on AndroidX's recognized HTTPS domain
                    // Eliminates Error 153 / null-origin blocks for file:// MiniApps with zero IndexedDB migration!
                    if (uri.scheme.equals("https", ignoreCase = true) &&
                        uri.host.equals(YOUTUBE_EMBED_HOST, ignoreCase = true) &&
                        uri.path == YOUTUBE_EMBED_PATH
                    ) {
                        return buildYouTubeEmbedResponse(uri)
                    }

                    // Virtual HTTPS origin for local MiniApps & instant native thumbnails (works on both file:// and https://miniapp.local/)
                    if (uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
                        if (request.method.equals("OPTIONS", ignoreCase = true)) {
                            return WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                204,
                                "No Content",
                                mapOf(
                                    "Access-Control-Allow-Origin" to "*",
                                    "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                                    "Access-Control-Allow-Headers" to "*",
                                    "Cache-Control" to "no-store"
                                ),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }

                        if (uri.path == NativeMediaStoreBridge.THUMBNAIL_PATH) {
                            return NativeMediaStoreBridge.handleThumbnailRequest(this@WebAppActivity, uri)
                        }

                        if (uri.path == "/__media__") {
                            val rawMediaPath = uri.getQueryParameter("path").orEmpty().trim()
                            val rawMediaUri = uri.getQueryParameter("uri").orEmpty().trim()
                            val rangeHeader = request.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                                ?.value
                            if (rawMediaPath.isNotBlank()) {
                                val mediaFile = File(Uri.decode(rawMediaPath.removePrefix("file://")))
                                if (mediaFile.exists() && mediaFile.isFile && mediaFile.canRead()) {
                                    return buildLocalFileResponse(
                                        file = mediaFile,
                                        realFileUrl = "file://${mediaFile.absolutePath}",
                                        rangeHeader = rangeHeader
                                    )
                                }
                            }
                            if (rawMediaUri.startsWith("content://", ignoreCase = true)) {
                                try {
                                    val cUri = Uri.parse(rawMediaUri)
                                    val mime = contentResolver.getType(cUri) ?: "application/octet-stream"
                                    val stream = contentResolver.openInputStream(cUri)
                                    if (stream != null) {
                                        return WebResourceResponse(
                                            mime,
                                            null,
                                            200,
                                            "OK",
                                            mapOf(
                                                "Access-Control-Allow-Origin" to "*",
                                                "Cache-Control" to "no-store"
                                            ),
                                            stream
                                        )
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Failed streaming content URI $rawMediaUri", e)
                                }
                            }
                            return WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                404,
                                "Not Found",
                                mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"),
                                ByteArrayInputStream("Not Found".toByteArray(Charsets.UTF_8))
                            )
                        }

                        val localFile = resolveVirtualUriToLocalFile(uri, virtualAppRootDir, virtualFolderName)
                        if (localFile == null || !localFile.exists() || !localFile.isFile || !localFile.canRead()) {
                            return WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                404,
                                "Not Found",
                                mapOf(
                                    "Access-Control-Allow-Origin" to "*",
                                    "Cache-Control" to "no-store"
                                ),
                                ByteArrayInputStream("Not Found".toByteArray(Charsets.UTF_8))
                            )
                        }

                        val realFileUrl = toRealAppUrl(urlStr)
                        return buildLocalFileResponse(
                            file = localFile,
                            realFileUrl = realFileUrl,
                            rangeHeader = request.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                                ?.value
                        )
                    }

                    if (urlStr.startsWith("file://", ignoreCase = true)) {
                        val decodedPath = Uri.decode(
                            urlStr.removePrefix("file://").substringBefore("?").substringBefore("#")
                        )
                        val lower = decodedPath.lowercase(Locale.US)
                        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                            val file = File(decodedPath)
                            if (file.exists() && file.isFile && file.canRead() && file.length() <= 15L * 1024L * 1024L) {
                                return buildLocalFileResponse(file = file, realFileUrl = urlStr, rangeHeader = null)
                            }
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) {
                        val realUrl = toRealAppUrl(url)
                        currentUrlSnapshot = realUrl
                        view?.let {
                            LiveMiniAppHostRegistry.updateMetadata(it, realUrl, currentTitleSnapshot.ifBlank { initialTitle })
                        }
                    }
                    progressBar.visibility = View.VISIBLE
                    updateNavButtons()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        val realUrl = toRealAppUrl(url)
                        currentUrlSnapshot = realUrl
                        view?.let {
                            LiveMiniAppHostRegistry.updateMetadata(it, realUrl, currentTitleSnapshot.ifBlank { initialTitle })
                        }
                    }
                    progressBar.visibility = View.GONE
                    updateNavButtons()

                    val actionToDeliver = if (hasUndeliveredAction) {
                        hasUndeliveredAction = false
                        pendingActionJson
                    } else {
                        ""
                    }

                    val helperScript = MiniAppWebScripts.buildInjectionScript(
                        sharedText = sharedText,
                        sharedSubject = sharedSubject,
                        pendingActionJson = actionToDeliver,
                        isHeadless = false
                    )
                    view?.evaluateJavascript(helperScript, null)
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
                    if (scheme in setOf("http", "https", "file", "about", "data", "blob", "javascript")) {
                        return false
                    }
                    return try {
                        val intent = if (scheme == "intent") {
                            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                                component = null
                                selector = null
                            }
                        } else {
                            Intent(Intent.ACTION_VIEW, uri)
                        }
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                        true
                    } catch (e: Exception) {
                        Log.w(TAG, "No handler for external URI scheme: $scheme", e)
                        Toast.makeText(this@WebAppActivity, "No app found to open $scheme link", Toast.LENGTH_SHORT).show()
                        true
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "Could not load MiniApp."
                        Log.w(TAG, "Main frame load error: $desc (${request.url})")
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                showCrashRecoveryUi(
                                    title = "Unable to Load",
                                    subtitle = desc
                                )
                            }
                        }
                    }
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        detail?.didCrash() == true
                    } else {
                        false
                    }
                    Log.w(TAG, "onRenderProcessGone detected (didCrash=$didCrash, resumed=$isActivityResumed).")
                    LiveMiniAppHostRegistry.unregister(view)
                    try {
                        (view?.parent as? ViewGroup)?.removeView(view)
                        view?.destroy()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error disposing crashed webview", e)
                    }
                    webView = null

                    if (isFinishing || isDestroyed) return true

                    if (!isActivityResumed) {
                        // Renderer was killed (e.g. another card swiped from Recents) while backgrounded:
                        // defer recreation until the user actually switches back to this card.
                        if (didCrash) useSoftwareFallback = true
                        pendingReloadOnResume = true
                        return true
                    }

                    if (didCrash && !useSoftwareFallback) {
                        useSoftwareFallback = true
                        runOnUiThread {
                            setupWebView()
                            loadApp()
                        }
                    } else if (!didCrash && osKillRecoveryCount < 2) {
                        osKillRecoveryCount++
                        runOnUiThread {
                            setupWebView()
                            loadApp()
                        }
                    } else {
                        runOnUiThread {
                            showCrashRecoveryUi()
                        }
                    }
                    return true
                }
            }
        }

        webView = wv
        LiveMiniAppHostRegistry.register(
            webView = wv,
            appPath = currentUrlSnapshot.ifBlank { appPath },
            appTitle = currentTitleSnapshot.ifBlank { initialTitle },
            onWakeForMediaPlay = {
                if (!isFinishing && !isDestroyed) {
                    updateWebViewRendererPriority(webView, forceImportant = true)
                    (webView as? MiniAppWebView)?.ensureBackgroundMediaVisible()
                    isWebViewPaused = false
                    if (::snifferBrowserController.isInitialized) {
                        snifferBrowserController.wakeActiveTabForBackgroundPlayback()
                    }
                }
            }
        )
        webViewContainer.removeAllViews()
        webViewContainer.addView(wv)
    }

    private fun showCrashRecoveryUi(
        title: String = "MiniApp Suspended",
        subtitle: String = "Tap below to reload."
    ) {
        webViewContainer.removeAllViews()
        val errorLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(24), dpToPx(24), dpToPx(24), dpToPx(24))
            setBackgroundColor(Color.parseColor("#000000"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val iconView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dpToPx(48), dpToPx(48))
            setImageResource(R.drawable.ic_nav_refresh)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
        }
        errorLayout.addView(iconView)

        val msg = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#F5F7FA"))
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dpToPx(12), 0, dpToPx(4))
        }
        errorLayout.addView(msg)

        val sub = TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#BEC6D4"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dpToPx(16))
        }
        errorLayout.addView(sub)

        val reloadBtn = android.widget.Button(this).apply {
            text = "Reload"
            setTextColor(Color.parseColor("#6FCF97"))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#214034"), Color.parseColor("#10211A"))
            ).apply {
                cornerRadius = dpToPx(12).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#7A6FCF97"))
            }
            setOnClickListener {
                setupWebView()
                loadApp()
            }
        }
        errorLayout.addView(reloadBtn)
        webViewContainer.addView(errorLayout)
    }

    private fun buildLocalFileResponse(
        file: File,
        realFileUrl: String,
        rangeHeader: String?
    ): WebResourceResponse? {
        val mimeType = resolveMimeTypeForFile(file.name)
        val charset = resolveCharsetForMime(mimeType)
        val lowerName = file.name.lowercase(Locale.US)

        if ((lowerName.endsWith(".html") || lowerName.endsWith(".htm")) && file.length() <= 15L * 1024L * 1024L) {
            return try {
                val html = file.readText(Charsets.UTF_8)
                val identity = MiniAppStorageManager.resolveIdentity(
                    context = this,
                    appPathOrUrl = realFileUrl,
                    displayTitle = initialTitle
                )
                val shimScript = MiniAppStorageManager.buildStorageShimScript(
                    context = this,
                    identity = identity
                )
                val combinedEarlyShim = shimScript + "\n" + MiniAppWebScripts.buildMediaSessionEarlyShimScript()
                val injectedHtml = MiniAppStorageManager.injectStorageShimIntoHtml(html, combinedEarlyShim)
                val bytes = injectedHtml.toByteArray(Charsets.UTF_8)
                val headers = mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                    "Access-Control-Allow-Headers" to "*",
                    "Referrer-Policy" to "strict-origin-when-cross-origin",
                    "Cache-Control" to "no-store",
                    "Content-Length" to bytes.size.toString()
                )
                WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    200,
                    "OK",
                    headers,
                    ByteArrayInputStream(bytes)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Storage shim injection fallback for ${file.path}", e)
                null
            }
        }

        return try {
            val totalLength = file.length()
            if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalLength > 0L) {
                val spec = rangeHeader.substringAfter("=").substringBefore(",").trim()
                val parts = spec.split("-")
                val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val end = parts.getOrNull(1)?.toLongOrNull()?.coerceAtMost(totalLength - 1L) ?: (totalLength - 1L)
                if (start in 0L..end && end < totalLength) {
                    val rangeLen = end - start + 1L
                    val raf = RandomAccessFile(file, "r")
                    try {
                        raf.seek(start)
                    } catch (seekErr: Exception) {
                        try { raf.close() } catch (_: Exception) {}
                        throw seekErr
                    }
                    val boundedStream = object : InputStream() {
                        private var remaining = rangeLen
                        override fun read(): Int {
                            if (remaining <= 0L) return -1
                            val b = raf.read()
                            if (b != -1) remaining--
                            return b
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (remaining <= 0L) return -1
                            val toRead = minOf(len.toLong(), remaining).toInt()
                            val n = raf.read(b, off, toRead)
                            if (n > 0) remaining -= n
                            return n
                        }
                        override fun close() {
                            raf.close()
                        }
                    }
                    val headers = mapOf(
                        "Access-Control-Allow-Origin" to "*",
                        "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                        "Access-Control-Allow-Headers" to "*",
                        "Accept-Ranges" to "bytes",
                        "Content-Range" to "bytes $start-$end/$totalLength",
                        "Content-Length" to rangeLen.toString(),
                        "Cache-Control" to "no-store"
                    )
                    return WebResourceResponse(
                        mimeType,
                        charset,
                        206,
                        "Partial Content",
                        headers,
                        boundedStream
                    )
                }
            }

            val headers = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                "Access-Control-Allow-Headers" to "*",
                "Accept-Ranges" to "bytes",
                "Content-Length" to totalLength.toString(),
                "Cache-Control" to "no-store"
            )
            WebResourceResponse(
                mimeType,
                charset,
                200,
                "OK",
                headers,
                java.io.BufferedInputStream(FileInputStream(file), 64 * 1024)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed building local response for ${file.path}", e)
            null
        }
    }

    private fun loadApp() {
        if (appPath.isNotBlank()) {
            updateKeepAliveSubtitle()
            val manifest = getOrLoadManifest(appPath)
            val virtualMapping = if (shouldUseVirtualOrigin(this, appPath, manifest)) {
                buildVirtualOriginMapping(this, appPath, initialTitle)
            } else {
                null
            }
            if (virtualMapping != null) {
                virtualAppRootDir = virtualMapping.rootDir
                virtualFolderName = virtualMapping.folderName
                webView?.loadUrl(virtualMapping.virtualUrl)
            } else {
                virtualAppRootDir = null
                virtualFolderName = ""
                webView?.loadUrl(appPath)
            }
        }
    }

    private fun updateNavButtons() {
        val canBack = webView?.canGoBack() == true
        val canForward = webView?.canGoForward() == true

        backButton.imageTintList = ColorStateList.valueOf(
            if (canBack) Color.parseColor("#6FCF97") else Color.parseColor("#F5F7FA")
        )
        forwardButton.imageTintList = ColorStateList.valueOf(
            if (canForward) Color.parseColor("#6FCF97") else Color.parseColor("#8C97AA")
        )
        forwardButton.isEnabled = canForward
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    exitCustomViewFullscreen()
                } else if (::snifferBrowserController.isInitialized && snifferBrowserController.handleBackPress()) {
                    return
                } else if (isFullscreen) {
                    if (::inlineExoPlayerController.isInitialized && inlineExoPlayerController.isActive()) {
                        webView?.evaluateJavascript(
                            "try{if(window.Android&&typeof window.Android.inlinePlayerSetFullscreen==='function'){window.Android.inlinePlayerSetFullscreen(false);}}catch(e){}",
                            null
                        )
                    }
                    toggleFullscreen(false)
                } else if (webView?.canGoBack() == true) {
                    webView?.goBack()
                } else if (!inPipMode && launchDisplayConfig.hideRunnerToolbar && !isToolbarTemporarilyRevealed) {
                    isToolbarTemporarilyRevealed = true
                    applyCurrentChromeState(force = false)
                } else {
                    finish()
                }
            }
        })
    }

    private fun destroyWebView() {
        if (FloatingOverlayManager.isOwnedBy(this)) {
            FloatingOverlayManager.hide(notifyOwner = false)
        }
        webView?.let { wv ->
            LiveMiniAppHostRegistry.unregister(wv)
            try {
                wv.stopLoading()
                wv.onPause()
                wv.removeJavascriptInterface("Android")
                wv.removeJavascriptInterface("MiniApp")
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = WebViewClient()
                wv.loadUrl("about:blank")
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Error cleaning up webview", e)
            }
        }
        webViewContextWrapper?.baseContext = applicationContext
        webViewContextWrapper = null
        webView = null
    }

    private fun updateTaskDescription(title: String, appUrl: String) {
        val safeTitle = title.trim().ifBlank { "MiniApp" }
        val key = safeTitle to appUrl
        if (lastTaskDescriptionKey == key) return
        lastTaskDescriptionKey = key
        lifecycleScope.launch(Dispatchers.IO) {
            val iconBitmap = try {
                ShortcutHelper.loadCustomIconBitmap(null, appUrl)
                    ?: ShortcutHelper.generateUniqueFallbackIconBitmap(safeTitle, appUrl)
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                try {
                    @Suppress("DEPRECATION")
                    setTaskDescription(ActivityManager.TaskDescription(safeTitle, iconBitmap, Color.BLACK))
                } catch (e: Exception) {
                    Log.w(TAG, "setTaskDescription failed", e)
                }
            }
        }
    }

    override fun onDestroy() {
        releaseResumeVisualSync(forceInvalidate = false)
        exitCustomViewFullscreen()
        keepAliveListener?.let { MiniAppKeepAliveService.removeStateListener(it) }
        keepAliveListener = null
        mediaPlaybackListener?.let { MiniAppMediaService.removePlaybackStateListener(it) }
        mediaPlaybackListener = null
        if (isFinishing) {
            val currentApp = currentUrlSnapshot.ifBlank { appPath }
            MiniAppMediaService.stopSessionIfOwnedBy(this, currentApp)
            MiniAppKeepAliveService.unregisterActive(this, currentApp)
        }
        if (::inlineExoPlayerController.isInitialized) {
            inlineExoPlayerController.destroy()
        }
        com.example.torrent.TorrServerManager.unregisterClient(
            clientKey = torrClientKey,
            keepAlive = keepAliveEnabled && !isFinishing
        )
        resetWindowBrightnessIfOverridden(force = true)
        if (::snifferBrowserController.isInitialized) {
            snifferBrowserController.destroy()
        }
        if (::nativeBridge.isInitialized) {
            nativeBridge.cleanup()
        }
        MiniAppStorageManager.flushAllPending()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        destroyWebView()
        super.onDestroy()
    }

    private fun resetWindowBrightnessIfOverridden(force: Boolean = false) {
        if (!force && !brightnessOverriddenDuringInlinePlayer) return
        brightnessOverriddenDuringInlinePlayer = false
        if (!isFinishing && !isDestroyed) {
            runCatching {
                val lp = window.attributes
                if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                }
            }
        }
    }

    private fun buildYouTubeEmbedResponse(uri: Uri): WebResourceResponse {
        val vid = uri.getQueryParameter("v")?.trim().orEmpty()
        if (!YOUTUBE_ID_REGEX.matches(vid)) {
            val err = "Invalid YouTube video ID".toByteArray(Charsets.UTF_8)
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                400,
                "Bad Request",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(err)
            )
        }
        val autoplay = if (uri.getQueryParameter("autoplay") == "1") "1" else "0"
        val mute = if (uri.getQueryParameter("mute") == "1") "1" else "0"
        val controls = if (uri.getQueryParameter("controls") == "0") "0" else "1"
        val rel = if (uri.getQueryParameter("rel") == "1") "1" else "0"
        val startSec = uri.getQueryParameter("start")?.toIntOrNull()?.coerceAtLeast(0)
        val useNoCookie = uri.getQueryParameter("nocookie") != "0"
        val ytHost = if (useNoCookie) "www.youtube-nocookie.com" else "www.youtube.com"
        val params = buildString {
            append("autoplay=").append(autoplay)
            append("&mute=").append(mute)
            append("&controls=").append(controls)
            append("&rel=").append(rel)
            append("&playsinline=1&modestbranding=1&enablejsapi=1")
            append("&origin=").append(Uri.encode(YOUTUBE_EMBED_ORIGIN))
            if (startSec != null && startSec > 0) {
                append("&start=").append(startSec)
            }
        }
        val embedSrc = "https://$ytHost/embed/$vid?$params"
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
              <meta name="referrer" content="strict-origin-when-cross-origin">
              <style>
                html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;}
                iframe{position:fixed;inset:0;width:100%;height:100%;border:0;}
              </style>
            </head>
            <body>
              <iframe src="$embedSrc"
                referrerpolicy="strict-origin-when-cross-origin"
                allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share; fullscreen"
                allowfullscreen></iframe>
            </body>
            </html>
        """.trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        return WebResourceResponse(
            "text/html",
            "UTF-8",
            200,
            "OK",
            mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Referrer-Policy" to "strict-origin-when-cross-origin",
                "Cache-Control" to "no-store",
                "Content-Length" to bytes.size.toString()
            ),
            ByteArrayInputStream(bytes)
        )
    }

    private fun applyInlinePlayerWebViewTransparency(active: Boolean) {
        if (!active) {
            resetWindowBrightnessIfOverridden(force = false)
        }
        val bg = if (active) Color.TRANSPARENT else Color.BLACK
        if (::webViewContainer.isInitialized) {
            webViewContainer.setBackgroundColor(bg)
            webViewContainer.invalidate()
        }
        webView?.let { wv ->
            wv.setBackgroundColor(bg)
            wv.invalidate()
        }
        if (::rootContainer.isInitialized && rootContainer.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(rootContainer)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
