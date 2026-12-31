package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppWebScripts
import com.example.bridge.NativeJsBridge
import com.example.bridge.NativeMediaStoreBridge
import com.example.bridge.ShizukuBridge
import com.example.keepalive.MiniAppKeepAliveService
import com.example.manifest.MiniAppManifestConfig
import com.example.manifest.MiniAppManifestLoader
import com.example.media.MiniAppMediaService
import com.example.overlay.FloatingOverlayManager
import com.example.player.InlineExoPlayerController
import com.example.runner.LocalWebResponseBuilder
import com.example.runner.RunnerChromeHelper
import com.example.runner.RunnerChromeHelper.ChromeApplyState
import com.example.runner.RunnerLaunchHelper
import com.example.runner.RunnerUiHelpers
import com.example.runner.DevToolsConsoleBuffer
import com.example.runner.DevToolsConsoleOverlay
import com.example.runner.RunnerWebClients
import com.example.runner.VirtualOriginHelper
import com.example.runner.VirtualOriginHelper.VirtualOriginMapping
import com.example.sniffer.SnifferBrowserController
import com.example.storage.MiniAppStorageManager
import com.example.util.DeviceAuthHelper
import com.example.util.LaunchDisplayConfig
import com.example.util.ShortcutHelper
import com.example.util.isAndroidTv
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
        const val EXTRA_WAKE_LOCKSCREEN = "extra_wake_lockscreen"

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

        const val VIRTUAL_HOST = VirtualOriginHelper.VIRTUAL_HOST
        const val VIRTUAL_ORIGIN = VirtualOriginHelper.VIRTUAL_ORIGIN
        const val YOUTUBE_EMBED_HOST = VirtualOriginHelper.YOUTUBE_EMBED_HOST
        const val YOUTUBE_EMBED_ORIGIN = VirtualOriginHelper.YOUTUBE_EMBED_ORIGIN
        const val YOUTUBE_EMBED_PATH = VirtualOriginHelper.YOUTUBE_EMBED_PATH

        internal fun resolveMimeTypeForFile(fileName: String): String =
            VirtualOriginHelper.resolveMimeTypeForFile(fileName)

        internal fun resolveCharsetForMime(mimeType: String): String? =
            VirtualOriginHelper.resolveCharsetForMime(mimeType)

        internal fun buildVirtualOriginMapping(
            context: Context,
            realAppUrl: String,
            displayTitle: String? = null
        ): VirtualOriginMapping? =
            VirtualOriginHelper.buildVirtualOriginMapping(context, realAppUrl, displayTitle)

        internal fun resolveVirtualUriToLocalFile(
            uri: Uri,
            rootDir: File?,
            folderName: String
        ): File? =
            VirtualOriginHelper.resolveVirtualUriToLocalFile(uri, rootDir, folderName)

        internal fun parseOptionalManifestForApp(
            context: Context,
            appPathOrUrl: String
        ): MiniAppManifestConfig? = MiniAppManifestLoader.parseOptionalManifestForApp(context, appPathOrUrl)

        internal fun shouldUseVirtualOrigin(
            context: Context,
            realAppUrl: String,
            manifest: MiniAppManifestConfig?
        ): Boolean =
            VirtualOriginHelper.shouldUseVirtualOrigin(realAppUrl, manifest)

        internal fun shouldRevealToolbarOnBack(
            inPipMode: Boolean,
            isToolbarDisabledByManifest: Boolean,
            hideRunnerToolbar: Boolean,
            isToolbarTemporarilyRevealed: Boolean
        ): Boolean =
            !inPipMode &&
                !isToolbarDisabledByManifest &&
                hideRunnerToolbar &&
                !isToolbarTemporarilyRevealed

        internal fun shouldHideToolbar(
            isTrueImmersive: Boolean,
            isToolbarDisabledByManifest: Boolean,
            hideRunnerToolbar: Boolean,
            isToolbarTemporarilyRevealed: Boolean
        ): Boolean =
            isTrueImmersive ||
                isToolbarDisabledByManifest ||
                (hideRunnerToolbar && !isToolbarTemporarilyRevealed)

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
    @Volatile private var activeVirtualMapping: VirtualOriginMapping? = null
    @Volatile private var sharedText: String = ""
    @Volatile private var sharedSubject: String = ""
    @Volatile private var pendingActionJson: String = ""
    @Volatile private var hasUndeliveredAction: Boolean = false
    private val isTvDevice: Boolean by lazy { isAndroidTv(this) }
    private val activeDialogs = mutableSetOf<AlertDialog>()
    private val activeBridgePermissionDialogs = mutableMapOf<String, AlertDialog>()
    private lateinit var nativeBridge: NativeJsBridge
    private lateinit var snifferBrowserController: SnifferBrowserController
    private lateinit var inlineExoPlayerController: InlineExoPlayerController

    private lateinit var rootContainer: FrameLayout
    private lateinit var contentLinearLayout: LinearLayout
    private lateinit var inlinePlayerContainer: FrameLayout
    private lateinit var browserSlotContainer: FrameLayout
    private lateinit var webViewStageContainer: FrameLayout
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
    @Volatile private var isFullscreen = false
    private var isLandscapeLocked = false
    private var autoPipEnabled = false
    @Volatile private var inPipMode = false
    private var keepAliveEnabled = false
    private var brightnessOverriddenDuringInlinePlayer = false
    private val torrClientKey: String by lazy { "webapp_${System.identityHashCode(this)}" }
    @Volatile private var isActivityResumed = false
    @Volatile private var pendingReloadOnResume = false
    private var isWebViewPaused = false
    private var lastRendererPriorityImportant: Boolean? = null
    private var lastTaskDescriptionKey: Pair<String, String>? = null
    private var launchDisplayConfig = LaunchDisplayConfig()
    private var isToolbarDisabledByManifest = false
    private var isToolbarTemporarilyRevealed = false
    private var appliedChromeState: ChromeApplyState? = null
    private var developerConsoleEnabled = false
    private var devToolsConsoleOverlay: DevToolsConsoleOverlay? = null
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
    private var isAuthPassedForApp = false
    private var isAuthPromptInFlight = false
    private var authGateCancellation: CancellationSignal? = null
    private var pendingDeviceAuthCallback: ((Boolean, String, String) -> Unit)? = null
    private val deviceCredentialLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingDeviceAuthCallback
        pendingDeviceAuthCallback = null
        if (callback != null) {
            if (result.resultCode == Activity.RESULT_OK) {
                callback(true, "device_credential", "")
            } else {
                callback(false, "cancelled", "Authentication cancelled")
            }
        }
    }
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
                    (0 until clip.itemCount)
                        .mapNotNull { i -> clip.getItemAt(i)?.uri }
                        .toTypedArray()
                        .takeIf { it.isNotEmpty() }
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

        applyLockscreenWakeFlags(intent)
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
            onShowFileChooser = { callback, params ->
                launchWebFileChooser(callback, params)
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
        // and the MiniApp is already permitted to use Plugins (never silently bypassing PLUGINS).
        lifecycleScope.launch(Dispatchers.IO) {
            val manifest = getOrLoadManifest(appPath)
            if (manifest?.torrServer == true && com.example.torrent.TorrServerManager.isBinaryAvailable(this@WebAppActivity)) {
                val identity = com.example.storage.MiniAppStorageManager.resolveIdentity(
                    context = this@WebAppActivity,
                    appPathOrUrl = appPath,
                    displayTitle = initialTitle
                )
                val decision = BridgePermissionManager.getDecision(
                    this@WebAppActivity,
                    identity.storageId,
                    BridgePermissionGroup.PLUGINS
                )
                val trustDefault = BridgePermissionManager.isTrustLocalByDefault(this@WebAppActivity)
                if (com.example.bridge.BridgeSecurityPolicy.evaluatePermission(
                        isLocalOrigin = true,
                        storedDecision = decision,
                        trustLocalByDefault = trustDefault,
                        defaultAllowWhenUnset = BridgePermissionGroup.PLUGINS.defaultAllowWhenUnset
                    ) == com.example.bridge.BridgeAccessResult.ALLOW
                ) {
                    com.example.torrent.TorrServerManager.start(
                        context = this@WebAppActivity,
                        optionsJson = manifest.torrServerOptionsJson,
                        clientKey = torrClientKey
                    )
                }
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
            isOverlayActiveProvider = { FloatingOverlayManager.isOwnedBy(this) },
            onSetKeepScreenOn = { enabled ->
                if (!isFinishing && !isDestroyed) {
                    RunnerChromeHelper.setKeepScreenOn(window, enabled)
                }
            },
            isDeviceAuthAvailableProvider = { DeviceAuthHelper.isDeviceAuthAvailable(this) },
            onAuthenticateDevice = { title, subtitle, callback ->
                launchDeviceAuthPrompt(title, subtitle, callback)
            },
            hasActiveVirtualOriginMappingProvider = { activeVirtualMapping != null },
            onRequestBridgePermission = { storageId, appTitle, group, onResult ->
                showBridgePermissionDialog(storageId, appTitle, group, onResult)
            }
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
        if (!maybeGateLaunchWithDeviceAuth()) {
            loadApp()
        }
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

    private val manifestLock = Any()
    private var cachedManifestPath: String = ""
    private var cachedManifestConfig: MiniAppManifestConfig? = null

    private fun getOrLoadManifest(path: String): MiniAppManifestConfig? {
        val realPath = toRealAppUrl(path).ifBlank { path }
        synchronized(manifestLock) {
            if (realPath == cachedManifestPath && cachedManifestConfig != null) {
                return cachedManifestConfig
            }
            val loaded = parseOptionalManifestForApp(this, realPath)
            if (loaded != null) {
                cachedManifestConfig = loaded
                cachedManifestPath = realPath
            } else if (realPath != cachedManifestPath) {
                cachedManifestConfig = null
                cachedManifestPath = ""
            }
            return loaded
        }
    }

    private fun trackAndShowDialog(dialog: AlertDialog): AlertDialog {
        activeDialogs.add(dialog)
        dialog.setOnDismissListener { activeDialogs.remove(dialog) }
        dialog.show()
        return dialog
    }

    private fun showBridgePermissionDialog(
        storageId: String,
        appTitle: String,
        group: BridgePermissionGroup,
        onResult: (Boolean) -> Unit
    ) {
        if (isFinishing || isDestroyed) {
            onResult(false)
            return
        }
        val key = "$storageId:${group.prefSuffix}"
        if (activeBridgePermissionDialogs.containsKey(key)) {
            return
        }
        var responded = false
        fun finishChoice(allowed: Boolean, persist: Boolean) {
            if (responded) return
            responded = true
            activeBridgePermissionDialogs.remove(key)
            if (persist) {
                BridgePermissionManager.setDecision(
                    context = this,
                    storageId = storageId,
                    group = group,
                    decision = if (allowed) BridgePermissionDecision.ALLOW else BridgePermissionDecision.DENY
                )
            }
            onResult(allowed)
        }

        val label = appTitle.trim().ifBlank { initialTitle.ifBlank { "This MiniApp" } }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Allow ${group.displayName} access?")
            .setMessage("Allow \"$label\" to use ${group.displayName}?\n\n${group.shortDescription}.\n\nYour choice will be remembered. You can change it anytime in Manage Data & Folder.")
            .setPositiveButton("Allow") { _, _ -> finishChoice(allowed = true, persist = true) }
            .setNegativeButton("Deny") { _, _ -> finishChoice(allowed = false, persist = true) }
            .setOnCancelListener { finishChoice(allowed = false, persist = false) }
            .create()

        activeBridgePermissionDialogs[key] = dialog
        activeDialogs.add(dialog)
        dialog.setOnDismissListener {
            activeDialogs.remove(dialog)
            activeBridgePermissionDialogs.remove(key)
            if (!responded) {
                responded = true
                onResult(false)
            }
        }
        dialog.show()
    }

    private fun syncDevToolsConsoleState() {
        val enabled = DevToolsConsoleBuffer.isEnabled(this)
        developerConsoleEnabled = enabled
        if (!::webViewStageContainer.isInitialized) return
        if (enabled) {
            if (devToolsConsoleOverlay == null) {
                devToolsConsoleOverlay = DevToolsConsoleOverlay(
                    activity = this,
                    parentContainer = webViewStageContainer,
                    onReloadRequested = { webView?.reload() }
                ).also { it.attach() }
            }
            devToolsConsoleOverlay?.setChromeHidden(inPipMode || customView != null)
        } else {
            devToolsConsoleOverlay?.destroy()
            devToolsConsoleOverlay = null
        }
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
        isToolbarDisabledByManifest = manifest?.disableToolbar == true
        isToolbarTemporarilyRevealed = false
        if (isToolbarDisabledByManifest && ::topBarCard.isInitialized && topBarCard.visibility != View.GONE) {
            topBarCard.visibility = View.GONE
        }
        if (!inPipMode && !isFullscreen && customView == null) {
            applyCurrentChromeState(force = true)
        }
        if (manifest?.keepScreenOn == true) {
            RunnerChromeHelper.setKeepScreenOn(window, true)
        }
        if (manifest?.fullscreen == true && !inPipMode && !isFullscreen) {
            toggleFullscreen(true)
        }
    }

    private fun toRealAppUrl(url: String?): String =
        VirtualOriginHelper.toRealAppUrl(url, appPath, activeVirtualMapping)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockscreenWakeFlags(intent)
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
            } else if (isToolbarDisabledByManifest && ::topBarCard.isInitialized) {
                isToolbarTemporarilyRevealed = false
                if (topBarCard.visibility != View.GONE) {
                    topBarCard.visibility = View.GONE
                }
            }
        } else {
            // Reset per-app transient state when switching to a different MiniApp in the same Activity.
            sharedText = incomingSharedText
            sharedSubject = incomingSharedSubject
            if (intent.getStringExtra(EXTRA_PENDING_ACTION_JSON).isNullOrBlank()) {
                pendingActionJson = ""
                hasUndeliveredAction = false
            }
            autoPipEnabled = false
            isFullscreen = false
            isAuthPassedForApp = false
            RunnerChromeHelper.setKeepScreenOn(window, false)
            applyLaunchFullscreenPref()
            if (!maybeGateLaunchWithDeviceAuth()) {
                loadApp()
            }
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
        if (::nativeBridge.isInitialized) {
            nativeBridge.stopAllSensors()
        }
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
        syncDevToolsConsoleState()
        com.example.widget.MiniAppWidgetProvider.runCatchUpAutoRefreshesIfDueAsync(this)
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
        if (autoPipEnabled &&
            !inPipMode &&
            !isFinishing &&
            !isDestroyed &&
            !FloatingOverlayManager.isOwnedBy(this) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        ) {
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
        val params = RunnerLaunchHelper.buildPipParams(aspectW, aspectH) ?: return false
        return try {
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            Log.w(TAG, "enterPictureInPictureMode failed", e)
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLockscreenWakeFlags(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_WAKE_LOCKSCREEN, false) != true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    private fun extractIntentTarget(intent: Intent?) {
        val target = RunnerLaunchHelper.extractLaunchTarget(
            context = this,
            intent = intent,
            existingSharedText = sharedText,
            existingSharedSubject = sharedSubject,
            existingPendingActionJson = pendingActionJson,
            existingHasPendingAction = hasUndeliveredAction
        )
        sharedText = target.sharedText
        sharedSubject = target.sharedSubject
        pendingActionJson = target.pendingActionJson
        hasUndeliveredAction = target.hasPendingAction
        appPath = target.appPath
        currentUrlSnapshot = target.appPath
        initialTitle = target.title
        currentTitleSnapshot = target.title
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
        webViewStageContainer = webViewStage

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
        syncDevToolsConsoleState()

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
        val views = RunnerUiHelpers.buildTopBar(
            context = this,
            initialTitle = initialTitle,
            isTvDevice = isTvDevice,
            onBack = {
                if (::snifferBrowserController.isInitialized && snifferBrowserController.handleBackPress()) {
                    return@buildTopBar
                }
                if (webView?.canGoBack() == true) {
                    webView?.goBack()
                } else {
                    finish()
                }
            },
            onForward = { webView?.goForward() },
            onReload = { webView?.reload() },
            onToggleKeepAlive = { toggleKeepAlive() },
            onPin = { showRenameAndPinDialog() },
            onToggleOrientation = { toggleLandscapeOrientation() },
            onFullscreen = { toggleFullscreen(true) },
            onClose = { finish() }
        )
        backButton = views.backButton
        forwardButton = views.forwardButton
        orientationButton = views.orientationButton
        titleTextView = views.titleTextView
        subtitleTextView = views.subtitleTextView
        updateKeepAliveSubtitle()
        updateOrientationButton()
        return views.card
    }

    private fun showRenameAndPinDialog() {
        val currentTitle = titleTextView.text?.toString()?.takeIf { it.isNotBlank() } ?: initialTitle
        val currentUrl = toRealAppUrl(webView?.url?.takeIf { it.isNotBlank() } ?: appPath)
            .substringBefore("?sharedText=")
            .substringBefore("&sharedText=")
        RunnerUiHelpers.showRenameAndPinDialog(
            context = this,
            currentTitle = currentTitle,
            currentUrl = currentUrl,
            trackAndShowDialog = ::trackAndShowDialog
        )
    }

    private fun createNavButton(drawableRes: Int, desc: String, onClick: () -> Unit): ImageButton =
        RunnerUiHelpers.createNavButton(
            context = this,
            drawableRes = drawableRes,
            desc = desc,
            isTvDevice = isTvDevice,
            onClick = onClick
        )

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
            !isFinishing &&
            !isDestroyed &&
            !FloatingOverlayManager.isOwnedBy(this) &&
            customView == null &&
            !inPipMode &&
            !isFullscreen &&
            ::topBarCard.isInitialized
        ) {
            if (isToolbarDisabledByManifest) {
                isToolbarTemporarilyRevealed = false
                if (topBarCard.visibility != View.GONE) {
                    topBarCard.visibility = View.GONE
                }
                return super.dispatchKeyEvent(event)
            }
            if (isTvDevice) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MENU -> {
                        if (topBarCard.visibility != View.VISIBLE) {
                            isToolbarTemporarilyRevealed = true
                            applyCurrentChromeState(force = false)
                            topBarCard.post { if (!isFinishing && !isDestroyed) focusFirstToolbarButton() }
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
                            !activeWeb.canScrollVertically(-1)
                        ) {
                            if (focusFirstToolbarButton()) return true
                        }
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
        shouldHideToolbar(
            isTrueImmersive = isTrueImmersiveMode(),
            isToolbarDisabledByManifest = isToolbarDisabledByManifest,
            hideRunnerToolbar = launchDisplayConfig.hideRunnerToolbar,
            isToolbarTemporarilyRevealed = isToolbarTemporarilyRevealed
        )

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
        val anchorView = if (::rootContainer.isInitialized && rootContainer.isAttachedToWindow) {
            rootContainer
        } else {
            window.decorView
        }
        RunnerChromeHelper.applyWindowChromeState(window, anchorView, state, previousState)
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

        if (isToolbarDisabledByManifest) {
            isToolbarTemporarilyRevealed = false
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
        devToolsConsoleOverlay?.setChromeHidden(inPipMode || customView != null)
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
        val nextRevealed = if (enabled || isToolbarDisabledByManifest) false else isToolbarTemporarilyRevealed
        val targetTopBarVis = if (
            shouldHideToolbar(
                isTrueImmersive = enabled || inPipMode || customView != null,
                isToolbarDisabledByManifest = isToolbarDisabledByManifest,
                hideRunnerToolbar = launchDisplayConfig.hideRunnerToolbar,
                isToolbarTemporarilyRevealed = nextRevealed
            )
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

    private fun exitCustomViewFullscreen(forDestroy: Boolean = false) {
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

        if (!forDestroy && !isFinishing && !isDestroyed) {
            val manifestLandscape = getOrLoadManifest(appPath)?.landscape == true
            if (!manifestLandscape) {
                isLandscapeLocked = false
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else {
                isLandscapeLocked = true
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            updateOrientationButton()
            applyCurrentChromeState(force = true)
        }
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

            webChromeClient = RunnerWebClients.createChromeClient(object : RunnerWebClients.ChromeClientHost {
                override val activity = this@WebAppActivity
                override fun isInPipMode(): Boolean = inPipMode
                override fun onProgressUpdate(progress: Int, visible: Boolean) {
                    progressBar.progress = progress
                    progressBar.visibility = if (visible) View.VISIBLE else View.GONE
                }
                override fun onTitleUpdated(view: WebView?, title: String) {
                    titleTextView.text = title
                    currentTitleSnapshot = title
                    view?.let {
                        LiveMiniAppHostRegistry.updateMetadata(it, currentUrlSnapshot.ifBlank { appPath }, title)
                    }
                }
                override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback?) {
                    enterCustomViewFullscreen(view, callback)
                }
                override fun onHideCustomView() {
                    exitCustomViewFullscreen()
                }
                override fun onShowFileChooser(
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: WebChromeClient.FileChooserParams?
                ): Boolean = launchWebFileChooser(filePathCallback, fileChooserParams)
                override fun trackAndShowDialog(dialog: AlertDialog): AlertDialog =
                    this@WebAppActivity.trackAndShowDialog(dialog)
                override fun onConsoleLog(
                    level: ConsoleMessage.MessageLevel?,
                    message: String?,
                    sourceId: String?,
                    lineNumber: Int
                ) {
                    if (developerConsoleEnabled) {
                        devToolsConsoleOverlay?.record(level, message, sourceId, lineNumber)
                    }
                }
                override fun checkOrRequestBridgePermission(
                    view: WebView?,
                    group: BridgePermissionGroup,
                    onResult: (Boolean) -> Unit
                ) {
                    val actualUrl = (view ?: webView)?.url ?: currentUrlSnapshot
                    val isLocal = com.example.bridge.BridgeSecurityPolicy.isLocalBridgeOrigin(
                        rawWebViewUrl = actualUrl,
                        hasActiveVirtualOriginMapping = activeVirtualMapping != null
                    )
                    if (!isLocal) {
                        onResult(false)
                        return
                    }
                    val identity = MiniAppStorageManager.resolveIdentity(
                        context = this@WebAppActivity,
                        appPathOrUrl = currentUrlSnapshot.ifBlank { appPath },
                        displayTitle = currentTitleSnapshot.ifBlank { initialTitle }
                    )
                    val decision = BridgePermissionManager.getDecision(this@WebAppActivity, identity.storageId, group)
                    val trustDefault = BridgePermissionManager.isTrustLocalByDefault(this@WebAppActivity)
                    when (com.example.bridge.BridgeSecurityPolicy.evaluatePermission(
                        isLocalOrigin = true,
                        storedDecision = decision,
                        trustLocalByDefault = trustDefault,
                        defaultAllowWhenUnset = group.defaultAllowWhenUnset
                    )) {
                        com.example.bridge.BridgeAccessResult.ALLOW -> onResult(true)
                        com.example.bridge.BridgeAccessResult.DENY_REMOTE_ORIGIN,
                        com.example.bridge.BridgeAccessResult.DENY_EXPLICIT -> onResult(false)
                        com.example.bridge.BridgeAccessResult.PROMPT_REQUIRED -> {
                            showBridgePermissionDialog(identity.storageId, identity.displayName, group, onResult)
                        }
                    }
                }
            })

            webViewClient = RunnerWebClients.createViewClient(object : RunnerWebClients.ViewClientHost {
                override val activity = this@WebAppActivity
                override fun isInPipMode(): Boolean = inPipMode
                override fun isActivityResumed(): Boolean = isActivityResumed
                override fun getActiveVirtualMapping(): VirtualOriginMapping? = activeVirtualMapping
                override fun toRealAppUrl(url: String?): String = this@WebAppActivity.toRealAppUrl(url)
                override fun updateMetadata(view: WebView?, realUrl: String) {
                    currentUrlSnapshot = realUrl
                    view?.let {
                        LiveMiniAppHostRegistry.updateMetadata(it, realUrl, currentTitleSnapshot.ifBlank { initialTitle })
                    }
                }
                override fun setLoadingVisible(visible: Boolean) {
                    progressBar.visibility = if (visible) View.VISIBLE else View.GONE
                }
                override fun updateNavButtons() {
                    this@WebAppActivity.updateNavButtons()
                }
                override fun consumePendingActionJson(): String {
                    return if (hasUndeliveredAction) {
                        hasUndeliveredAction = false
                        pendingActionJson
                    } else {
                        ""
                    }
                }
                override fun getSharedText(): String = sharedText
                override fun getSharedSubject(): String = sharedSubject
                override fun buildLocalFileResponse(
                    file: File,
                    realFileUrl: String,
                    rangeHeader: String?
                ): WebResourceResponse? = this@WebAppActivity.buildLocalFileResponse(file, realFileUrl, rangeHeader)
                override fun buildYouTubeEmbedResponse(uri: Uri): WebResourceResponse =
                    this@WebAppActivity.buildYouTubeEmbedResponse(uri)
                override fun showCrashRecoveryUi(title: String, subtitle: String) {
                    this@WebAppActivity.showCrashRecoveryUi(title, subtitle)
                }
                override fun isBridgePermissionAllowedNoPrompt(group: BridgePermissionGroup): Boolean {
                    val realUrl = currentUrlSnapshot.ifBlank { appPath }
                    val isLocal = com.example.bridge.BridgeSecurityPolicy.isLocalBridgeOrigin(
                        rawWebViewUrl = realUrl,
                        hasActiveVirtualOriginMapping = activeVirtualMapping != null
                    )
                    if (!isLocal) return false
                    val identity = MiniAppStorageManager.resolveIdentity(
                        context = this@WebAppActivity,
                        appPathOrUrl = realUrl,
                        displayTitle = currentTitleSnapshot.ifBlank { initialTitle }
                    )
                    val decision = BridgePermissionManager.getDecision(this@WebAppActivity, identity.storageId, group)
                    val trustDefault = BridgePermissionManager.isTrustLocalByDefault(this@WebAppActivity)
                    return com.example.bridge.BridgeSecurityPolicy.isEffectivelyAllowed(decision, trustDefault, group)
                }
                override fun getNetworkPermissionDecision(): BridgePermissionDecision {
                    val identity = MiniAppStorageManager.resolveIdentity(
                        context = this@WebAppActivity,
                        appPathOrUrl = currentUrlSnapshot.ifBlank { appPath },
                        displayTitle = currentTitleSnapshot.ifBlank { initialTitle }
                    )
                    return BridgePermissionManager.getDecision(
                        this@WebAppActivity,
                        identity.storageId,
                        BridgePermissionGroup.NETWORK
                    )
                }
                override fun onWebViewProcessGone(view: WebView?, didCrash: Boolean) {
                    if (view === webView) {
                        webView = null
                        webViewContextWrapper?.baseContext = applicationContext
                    }
                    if (isFinishing || isDestroyed) return
                    if (!isActivityResumed) {
                        if (didCrash) useSoftwareFallback = true
                        pendingReloadOnResume = true
                        return
                    }
                    if (didCrash && !useSoftwareFallback) {
                        useSoftwareFallback = true
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                setupWebView()
                                loadApp()
                            }
                        }
                    } else if (!didCrash && osKillRecoveryCount < 2) {
                        osKillRecoveryCount++
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                setupWebView()
                                loadApp()
                            }
                        }
                    } else {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                this@WebAppActivity.showCrashRecoveryUi()
                            }
                        }
                    }
                }
            })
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
        // Properly tear down any previous WebView so timers/audio do not keep running behind the error screen
        destroyWebView()
        webViewContainer.removeAllViews()
        val errorLayout = RunnerUiHelpers.buildCrashRecoveryView(
            context = this,
            title = title,
            subtitle = subtitle,
            onReload = {
                osKillRecoveryCount = 0
                setupWebView()
                loadApp()
            }
        )
        webViewContainer.addView(errorLayout)
    }

    private fun buildLocalFileResponse(
        file: File,
        realFileUrl: String,
        rangeHeader: String?
    ): WebResourceResponse? =
        LocalWebResponseBuilder.buildLocalFileResponse(
            context = this,
            file = file,
            realFileUrl = realFileUrl,
            displayTitle = initialTitle,
            rangeHeader = rangeHeader
        )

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
                activeVirtualMapping = virtualMapping
                webView?.loadUrl(virtualMapping.virtualUrl)
            } else {
                activeVirtualMapping = null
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
                } else if (
                    shouldRevealToolbarOnBack(
                        inPipMode = inPipMode,
                        isToolbarDisabledByManifest = isToolbarDisabledByManifest,
                        hideRunnerToolbar = launchDisplayConfig.hideRunnerToolbar,
                        isToolbarTemporarilyRevealed = isToolbarTemporarilyRevealed
                    )
                ) {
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
        mainHandler.removeCallbacksAndMessages(null)
        activeDialogs.toList().forEach { dlg ->
            runCatching { if (dlg.isShowing) dlg.dismiss() }
        }
        activeDialogs.clear()
        activeBridgePermissionDialogs.clear()
        devToolsConsoleOverlay?.destroy()
        devToolsConsoleOverlay = null
        exitCustomViewFullscreen(forDestroy = true)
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
        authGateCancellation?.cancel()
        authGateCancellation = null
        pendingDeviceAuthCallback = null
        if (::nativeBridge.isInitialized) {
            nativeBridge.cleanup()
        }
        MiniAppStorageManager.flushAllPending()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        destroyWebView()
        super.onDestroy()
    }

    private fun launchWebFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ): Boolean {
        if (isFinishing || isDestroyed || FloatingOverlayManager.isOwnedBy(this)) {
            filePathCallback?.onReceiveValue(null)
            return true
        }
        if (filePathCallback == null) {
            return false
        }
        if (this.filePathCallback !== filePathCallback) {
            this.filePathCallback?.onReceiveValue(null)
        }
        this.filePathCallback = filePathCallback

        val allowMultiple = fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val primaryIntent = try {
            fileChooserParams?.createIntent()?.apply {
                val rawType = type
                if (rawType.isNullOrBlank() || rawType.contains(',') || !rawType.contains('/')) {
                    type = "*/*"
                }
                if (action == Intent.ACTION_GET_CONTENT || action == Intent.ACTION_OPEN_DOCUMENT) {
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                if (allowMultiple) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
        } catch (_: Exception) {
            null
        } ?: buildFallbackFileChooserIntent(allowMultiple)

        return try {
            fileChooserLauncher.launch(primaryIntent)
            true
        } catch (_: Exception) {
            try {
                fileChooserLauncher.launch(buildFallbackFileChooserIntent(allowMultiple))
                true
            } catch (_: Exception) {
                val pending = this.filePathCallback
                this.filePathCallback = null
                pending?.onReceiveValue(null)
                true
            }
        }
    }

    private fun buildFallbackFileChooserIntent(allowMultiple: Boolean): Intent =
        Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            if (allowMultiple) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }

    private fun launchDeviceAuthPrompt(
        title: String,
        subtitle: String,
        onResult: (Boolean, String, String) -> Unit
    ) {
        authGateCancellation?.cancel()
        authGateCancellation = null
        pendingDeviceAuthCallback = null
        authGateCancellation = DeviceAuthHelper.authenticate(
            activity = this,
            title = title,
            subtitle = subtitle,
            onLaunchCredentialIntent = { intent ->
                try {
                    pendingDeviceAuthCallback = onResult
                    deviceCredentialLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    pendingDeviceAuthCallback = null
                    Log.w(TAG, "Failed launching device credential prompt", e)
                    false
                }
            },
            onResult = onResult
        )
    }

    private fun maybeGateLaunchWithDeviceAuth(): Boolean {
        val manifest = getOrLoadManifest(appPath)
        if (manifest?.requireAuth != true || isAuthPassedForApp) return false
        if (!DeviceAuthHelper.isDeviceAuthAvailable(this)) {
            Log.w(TAG, "requireAuth enabled but no device lock/biometric is configured; proceeding")
            return false
        }
        if (isAuthPromptInFlight) return true
        isAuthPromptInFlight = true
        if (::webViewContainer.isInitialized) {
            webViewContainer.visibility = View.INVISIBLE
        }
        launchDeviceAuthPrompt(
            title = initialTitle.ifBlank { "Unlock MiniApp" },
            subtitle = "Confirm device lock or biometric to open"
        ) { authenticated, _, _ ->
            isAuthPromptInFlight = false
            if (isFinishing || isDestroyed) return@launchDeviceAuthPrompt
            if (authenticated) {
                isAuthPassedForApp = true
                if (::webViewContainer.isInitialized) {
                    webViewContainer.visibility = View.VISIBLE
                }
                loadApp()
            } else {
                finish()
            }
        }
        return true
    }

    private fun resetWindowBrightnessIfOverridden(force: Boolean = false) {
        if (!force && !brightnessOverriddenDuringInlinePlayer) return
        brightnessOverriddenDuringInlinePlayer = false
        if (!isFinishing && !isDestroyed) {
            RunnerChromeHelper.resetWindowBrightness(window)
        }
    }

    private fun buildYouTubeEmbedResponse(uri: Uri): WebResourceResponse =
        LocalWebResponseBuilder.buildYouTubeEmbedResponse(uri)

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

    private fun dpToPx(dp: Int): Int = RunnerUiHelpers.dpToPx(this, dp)
}
