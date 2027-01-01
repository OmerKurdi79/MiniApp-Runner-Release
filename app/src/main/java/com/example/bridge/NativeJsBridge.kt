package com.example.bridge

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import com.example.alarm.AlarmRingService
import com.example.download.NativeDownloadHelper
import com.example.download.ResumableDownloadManager
import com.example.keepalive.MiniAppKeepAliveService
import com.example.media.MiniAppMediaService
import com.example.player.ExoPlayerActivity
import com.example.player.InlineExoPlayerController
import com.example.player.VideoOfflineCacheManager
import com.example.player.VideoPlayerRequest
import com.example.scanner.DirectoryScanner
import com.example.sniffer.MediaSnifferEngine
import com.example.sniffer.SnifferBrowserController
import com.example.storage.AppStorageIdentity
import com.example.storage.MiniAppStorageManager
import com.example.torrent.TorrServerManager
import com.example.util.DeviceAuthHelper
import com.example.util.DeviceSensorHelper
import com.example.util.NativeTtsHelper
import com.example.util.NotificationEngine
import com.example.overlay.FloatingOverlayManager
import com.example.util.ShortcutHelper
import com.example.util.TorchHelper
import com.example.util.WallpaperHelper
import com.example.widget.MiniAppWidgetProvider
import com.example.widget.WidgetCanvasEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class NativeJsBridge(
    private val context: Context,
    private val webViewProvider: () -> WebView?,
    private val coroutineScope: CoroutineScope,
    private val currentAppPathProvider: () -> String = { "" },
    private val currentAppTitleProvider: () -> String = { "MiniApp" },
    private val sharedTextProvider: () -> String = { "" },
    private val sharedSubjectProvider: () -> String = { "" },
    private val onClearSharedText: () -> Unit = {},
    private val isHeadlessMode: Boolean = false,
    private val pendingActionProvider: () -> String = { "" },
    private val onClearPendingAction: () -> Unit = {},
    private val onFinishHeadlessAction: () -> Unit = {},
    private val onEnterPip: (Int, Int) -> Boolean = { _, _ -> false },
    private val onSetAutoPip: (Boolean) -> Unit = {},
    private val isInPipProvider: () -> Boolean = { false },
    private val onCloseApp: () -> Unit = {},
    private val browserControllerProvider: () -> SnifferBrowserController? = { null },
    private val inlinePlayerControllerProvider: () -> InlineExoPlayerController? = { null },
    private val onSetFullscreen: (Boolean) -> Unit = {},
    private val isFullscreenProvider: () -> Boolean = { false },
    private val onSetOrientation: (String) -> Unit = {},
    private val onSetScreenBrightness: (Float) -> Unit = {},
    private val screenBrightnessProvider: () -> Float = { -1f },
    private val onShowOverlay: (String?) -> Boolean = { false },
    private val onRestoreFromOverlay: () -> Boolean = { false },
    private val onHideOverlay: () -> Boolean = { false },
    private val isOverlayActiveProvider: () -> Boolean = { false },
    private val onSetKeepScreenOn: (Boolean) -> Unit = {},
    private val isDeviceAuthAvailableProvider: () -> Boolean = { false },
    private val onAuthenticateDevice: (String, String, (Boolean, String, String) -> Unit) -> Unit = { _, _, cb ->
        cb(false, "none", "Activity unavailable")
    },
    private val hasActiveVirtualOriginMappingProvider: () -> Boolean = { false },
    private val currentWebViewUrlProvider: (() -> String?)? = null,
    private val onRequestBridgePermission: ((storageId: String, appTitle: String, group: BridgePermissionGroup, onResult: (Boolean) -> Unit) -> Unit)? = null
) {
    companion object {
        private const val TAG = "NativeJsBridge"
        private const val MAX_TEXT_READ_BYTES = 16L * 1024L * 1024L
        private const val MAX_BASE64_WRITE_CHARS = 44 * 1024 * 1024 // ~32 MB decoded
        private val YT_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
        private val YT_URL_PATTERNS = listOf(
            Regex("[?&]v=([A-Za-z0-9_-]{11})"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("youtube(?:-nocookie)?\\.com/(?:embed|shorts|live)/([A-Za-z0-9_-]{11})")
        )
        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ttsHelper = NativeTtsHelper(context)
    private val torchHelper = TorchHelper(context)
    private val sensorHelper = DeviceSensorHelper(context) { cb, json ->
        dispatchToJs(cb, json)
    }
    private val daemonEventListener: (String) -> Unit = { rawLine ->
        dispatchTermuxDaemonEvent(rawLine)
    }

    init {
        if (!isHeadlessMode) {
            TermuxDaemonBridge.addEventListener(daemonEventListener)
        }
    }

    private class InFlightPermissionPrompt {
        val latch = CountDownLatch(1)
        @Volatile var granted: Boolean = false
        val waiters = mutableListOf<(Boolean) -> Unit>()
        var settled: Boolean = false
    }

    private val permissionPromptLock = Any()
    private val inFlightPrompts = mutableMapOf<String, InFlightPermissionPrompt>()

    fun cleanup() {
        TermuxDaemonBridge.removeEventListener(daemonEventListener)
        TermuxResultReceiver.unregisterOwnerListeners(this)
        ttsHelper.cleanup()
        torchHelper.cleanup()
        sensorHelper.stopAllSensors()
        releasePendingPermissionPrompts()
    }

    private fun releasePendingPermissionPrompts() {
        val toRelease = synchronized(permissionPromptLock) {
            val copy = inFlightPrompts.values.toList()
            inFlightPrompts.clear()
            copy
        }
        for (prompt in toRelease) {
            val callbacks = synchronized(prompt) {
                if (prompt.settled) emptyList() else {
                    prompt.settled = true
                    prompt.granted = false
                    val cbs = prompt.waiters.toList()
                    prompt.waiters.clear()
                    cbs
                }
            }
            prompt.latch.countDown()
            callbacks.forEach { cb -> runCatching { cb(false) } }
        }
    }

    private fun readCurrentWebViewUrlSafe(): String? {
        currentWebViewUrlProvider?.let { return it() }
        val wv = webViewProvider() ?: return null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                wv.url
            } catch (_: Exception) {
                null
            }
        }
        var resolved: String? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            resolved = try {
                wv.url
            } catch (_: Exception) {
                null
            }
            latch.countDown()
        }
        return try {
            if (latch.await(1500, TimeUnit.MILLISECONDS)) resolved else null
        } catch (_: Exception) {
            null
        }
    }

    private fun isLocalBridgeOrigin(rawUrl: String? = readCurrentWebViewUrlSafe()): Boolean {
        return BridgeSecurityPolicy.isLocalBridgeOrigin(
            rawWebViewUrl = rawUrl,
            hasActiveVirtualOriginMapping = hasActiveVirtualOriginMappingProvider()
        )
    }

    private fun resolvePermissionIdentity(actualUrl: String?): AppStorageIdentity {
        val trimmedActual = actualUrl?.trim().orEmpty()
        val effectivePath = if (trimmedActual.startsWith("file://", ignoreCase = true)) {
            trimmedActual
        } else {
            currentAppPathProvider().ifBlank { trimmedActual }
        }
        return MiniAppStorageManager.resolveIdentity(
            context = context,
            appPathOrUrl = effectivePath,
            displayTitle = currentAppTitleProvider()
        )
    }

    private fun settlePrompt(key: String, prompt: InFlightPermissionPrompt, allowed: Boolean) {
        synchronized(permissionPromptLock) {
            if (inFlightPrompts[key] === prompt) {
                inFlightPrompts.remove(key)
            }
        }
        val callbacks = synchronized(prompt) {
            if (prompt.settled) emptyList() else {
                prompt.settled = true
                prompt.granted = allowed
                val cbs = prompt.waiters.toList()
                prompt.waiters.clear()
                cbs
            }
        }
        prompt.latch.countDown()
        callbacks.forEach { cb -> runCatching { cb(allowed) } }
    }

    private fun getOrStartPrompt(
        key: String,
        storageId: String,
        appTitle: String,
        group: BridgePermissionGroup,
        asyncWaiter: ((Boolean) -> Unit)? = null
    ): InFlightPermissionPrompt {
        var shouldLaunch = false
        val prompt = synchronized(permissionPromptLock) {
            val existing = inFlightPrompts[key]
            if (existing != null) {
                if (asyncWaiter != null) {
                    synchronized(existing) {
                        if (existing.settled) {
                            asyncWaiter(existing.granted)
                        } else {
                            existing.waiters.add(asyncWaiter)
                        }
                    }
                }
                existing
            } else {
                InFlightPermissionPrompt().also { created ->
                    if (asyncWaiter != null) {
                        created.waiters.add(asyncWaiter)
                    }
                    inFlightPrompts[key] = created
                    shouldLaunch = true
                }
            }
        }
        if (shouldLaunch) {
            val requester = onRequestBridgePermission
            if (requester == null) {
                settlePrompt(key, prompt, false)
            } else {
                mainHandler.post {
                    try {
                        requester(storageId, appTitle, group) { allowed ->
                            settlePrompt(key, prompt, allowed)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed showing bridge permission dialog for $group", e)
                        settlePrompt(key, prompt, false)
                    }
                }
            }
        }
        return prompt
    }

    private fun checkBridgePermissionSync(group: BridgePermissionGroup): Boolean {
        val actualUrl = readCurrentWebViewUrlSafe()
        if (!isLocalBridgeOrigin(actualUrl)) {
            Log.w(TAG, "Blocked remote origin call to ${group.displayName} bridge: $actualUrl")
            return false
        }
        val identity = resolvePermissionIdentity(actualUrl)
        val decision = BridgePermissionManager.getDecision(context, identity.storageId, group)
        val trustDefault = BridgePermissionManager.isTrustLocalByDefault(context)
        return when (BridgeSecurityPolicy.evaluatePermission(true, decision, trustDefault)) {
            BridgeAccessResult.ALLOW -> true
            BridgeAccessResult.DENY_REMOTE_ORIGIN,
            BridgeAccessResult.DENY_EXPLICIT -> false
            BridgeAccessResult.PROMPT_REQUIRED -> {
                if (isHeadlessMode || onRequestBridgePermission == null) return false
                val key = "${identity.storageId}:${group.prefSuffix}"
                val prompt = getOrStartPrompt(key, identity.storageId, identity.displayName, group)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    return false
                }
                return try {
                    if (prompt.latch.await(60, TimeUnit.SECONDS)) prompt.granted else false
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    private fun checkBridgePermissionAsync(
        group: BridgePermissionGroup,
        onResult: (allowed: Boolean, denyReason: String?) -> Unit
    ) {
        val actualUrl = readCurrentWebViewUrlSafe()
        if (!isLocalBridgeOrigin(actualUrl)) {
            Log.w(TAG, "Blocked remote origin call to ${group.displayName} bridge: $actualUrl")
            onResult(false, "Blocked: ${group.displayName} bridge is unavailable on non-local pages.")
            return
        }
        val identity = resolvePermissionIdentity(actualUrl)
        val decision = BridgePermissionManager.getDecision(context, identity.storageId, group)
        val trustDefault = BridgePermissionManager.isTrustLocalByDefault(context)
        when (BridgeSecurityPolicy.evaluatePermission(true, decision, trustDefault)) {
            BridgeAccessResult.ALLOW -> onResult(true, null)
            BridgeAccessResult.DENY_REMOTE_ORIGIN -> {
                onResult(false, "Blocked: ${group.displayName} bridge is unavailable on non-local pages.")
            }
            BridgeAccessResult.DENY_EXPLICIT -> {
                onResult(false, "Permission denied for ${group.displayName}.")
            }
            BridgeAccessResult.PROMPT_REQUIRED -> {
                if (isHeadlessMode || onRequestBridgePermission == null) {
                    onResult(false, "Permission required for ${group.displayName}. Allow it in MiniApp settings.")
                    return
                }
                val key = "${identity.storageId}:${group.prefSuffix}"
                getOrStartPrompt(
                    key = key,
                    storageId = identity.storageId,
                    appTitle = identity.displayName,
                    group = group
                ) { allowed ->
                    if (allowed) onResult(true, null)
                    else onResult(false, "Permission denied for ${group.displayName}.")
                }
            }
        }
    }

    private fun deniedJson(message: String): String {
        return JSONObject().apply {
            put("ok", false)
            put("success", false)
            put("permissionDenied", true)
            put("error", message)
        }.toString()
    }

    internal fun resolveCurrentAppDir(): File? {
        val rawAppPath = currentAppPathProvider().trim()
        if (rawAppPath.isBlank()) return null
        if (rawAppPath.startsWith("http://", ignoreCase = true) || rawAppPath.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val cleanApp = Uri.decode(
            rawAppPath.removePrefix("file://").substringBefore("?").substringBefore("#")
        ).trim()
        if (cleanApp.isBlank()) return null
        val targetFile = try {
            File(cleanApp).canonicalFile
        } catch (_: Exception) {
            File(cleanApp).absoluteFile
        }
        return when {
            targetFile.isDirectory -> targetFile
            targetFile.isFile -> targetFile.parentFile
            targetFile.name.endsWith(".html", ignoreCase = true) ||
                targetFile.name.endsWith(".htm", ignoreCase = true) -> targetFile.parentFile
            else -> targetFile
        }
    }

    internal fun resolveBridgeFile(filePath: String): File {
        val trimmed = filePath.trim()
        val normalizedInput = if (trimmed.startsWith("file://", ignoreCase = true)) {
            Uri.decode(trimmed.removePrefix("file://").substringBefore("?").substringBefore("#"))
        } else {
            trimmed
        }

        val resolved = if (normalizedInput.startsWith("/")) {
            File(normalizedInput)
        } else {
            val baseDir = resolveCurrentAppDir()
            if (baseDir != null) {
                if (normalizedInput.isEmpty() || normalizedInput == ".") {
                    baseDir
                } else {
                    File(baseDir, normalizedInput)
                }
            } else {
                File(normalizedInput)
            }
        }

        return try {
            resolved.canonicalFile
        } catch (_: Exception) {
            resolved.absoluteFile
        }
    }

    private fun resolveCurrentAppFolder(): String {
        val appPath = currentAppPathProvider()
        val cleanApp = Uri.decode(appPath.removePrefix("file://").substringBefore("?").substringBefore("#"))
        if (cleanApp.isBlank()) return ""
        val targetFile = File(cleanApp)
        val rootPath = resolveWidgetRootDir().absolutePath
        return if (targetFile.isFile) {
            if (targetFile.name.equals("index.html", ignoreCase = true)) {
                targetFile.parentFile?.name ?: ""
            } else {
                targetFile.parentFile?.takeIf {
                    !it.absolutePath.equals(rootPath, ignoreCase = true)
                }?.name ?: targetFile.nameWithoutExtension
            }
        } else {
            targetFile.name
        }
    }

    @JavascriptInterface
    fun getAppDir(): String {
        if (!isLocalBridgeOrigin()) return ""
        return resolveCurrentAppDir()?.absolutePath ?: ""
    }

    @JavascriptInterface
    fun getDataDir(): String {
        if (!isLocalBridgeOrigin()) return ""
        val folder = resolveCurrentAppFolder().ifBlank { return "" }
        val appDir = resolveCurrentAppDir()
        val dataRoot = if (appDir != null) {
            DirectoryScanner.resolveDataRootDir(appDir.parentFile ?: DirectoryScanner.DEFAULT_DIR)
        } else {
            DirectoryScanner.resolveDataRootDir(DirectoryScanner.DEFAULT_DIR)
        }
        val target = File(dataRoot, folder)
        if (!target.exists()) {
            try { target.mkdirs() } catch (_: Exception) {}
        }
        return target.absolutePath
    }

    // =========================================================================
    // 1. TERMUX INTEGRATION
    // =========================================================================

    @JavascriptInterface
    fun isTermuxInstalled(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        return TermuxBridge.isTermuxInstalled(context)
    }

    @JavascriptInterface
    fun runTermux(command: String): String {
        return runTermuxInternal(command, null, null)
    }

    @JavascriptInterface
    fun runTermux(command: String, secondArg: String?): String {
        if (secondArg.isNullOrBlank()) {
            return runTermuxInternal(command, null, null)
        }

        val trimmed = secondArg.trim()
        val isLikelyArgs = trimmed.startsWith("[") ||
            trimmed.startsWith("-") ||
            trimmed.contains(" ") ||
            trimmed.contains("/") ||
            trimmed.contains("=")

        return if (isLikelyArgs) {
            runTermuxInternal(command, secondArg, null)
        } else {
            runTermuxInternal(command, null, secondArg)
        }
    }

    @JavascriptInterface
    fun runTermux(command: String, argsJsonOrString: String?, callbackName: String?): String {
        return runTermuxInternal(command, argsJsonOrString, callbackName)
    }

    private fun runTermuxInternal(command: String, args: String?, callbackName: String?): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            val err = deniedJson("Termux access denied or unavailable on non-local pages.")
            if (!callbackName.isNullOrBlank()) dispatchToJs(callbackName, err)
            return err
        }
        val fullBashCommand: String = if (!args.isNullOrBlank()) {
            val parsedArgs = parseArgs(args)
            if (parsedArgs.isNotEmpty()) {
                "$command ${parsedArgs.joinToString(" ")}"
            } else {
                command
            }
        } else {
            command
        }

        val executable = "/data/data/com.termux/files/usr/bin/bash"
        val arguments = arrayOf("-c", fullBashCommand)

        return TermuxBridge.executeSilent(
            context = context,
            executable = executable,
            arguments = arguments,
            callbackName = callbackName,
            onResult = { cb, resultJson -> dispatchToJs(cb, resultJson) },
            ownerToken = this
        )
    }

    @JavascriptInterface
    fun runTermuxAdvanced(
        executable: String,
        argsJson: String?,
        workDir: String?,
        background: Boolean,
        callbackName: String?
    ): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            val err = deniedJson("Termux access denied or unavailable on non-local pages.")
            if (!callbackName.isNullOrBlank()) dispatchToJs(callbackName, err)
            return err
        }
        val argsList = parseArgs(argsJson)
        return TermuxBridge.executeSilent(
            context = context,
            executable = executable,
            arguments = argsList.toTypedArray(),
            workDir = workDir,
            callbackName = callbackName,
            onResult = { cb, resultJson -> dispatchToJs(cb, resultJson) },
            ownerToken = this
        )
    }

    @JavascriptInterface
    fun termuxDaemonStatus(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            return daemonStatusDeniedJson()
        }
        return TermuxDaemonBridge.statusJson()
    }

    @JavascriptInterface
    fun termuxDaemonStart(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            return daemonStatusDeniedJson()
        }
        return TermuxDaemonBridge.launchDaemon(context).toString()
    }

    @JavascriptInterface
    fun termuxDaemonStop(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            return daemonStatusDeniedJson()
        }
        return TermuxDaemonBridge.stop().toString()
    }

    @JavascriptInterface
    fun termuxDaemonSend(jsonString: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.TERMUX)) {
            return JSONObject().apply {
                put("ok", false)
                put("permissionDenied", true)
                put("error", "Termux access denied or unavailable on non-local pages.")
            }.toString()
        }
        val (ok, error) = TermuxDaemonBridge.sendJsonWithResult(jsonString)
        return JSONObject().apply {
            put("ok", ok)
            if (!error.isNullOrBlank()) {
                put("error", error)
            }
        }.toString()
    }

    private fun daemonStatusDeniedJson(): String {
        return JSONObject().apply {
            put("ok", false)
            put("permissionDenied", true)
            put("running", false)
            put("connected", false)
            put("port", 0)
            put("lastError", "Termux access denied or unavailable on non-local pages.")
        }.toString()
    }

    private fun parseArgs(argsInput: String?): List<String> {
        if (argsInput.isNullOrBlank()) return emptyList()
        val trimmed = argsInput.trim()
        val list = mutableListOf<String>()

        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            try {
                val jsonArray = JSONArray(trimmed)
                for (i in 0 until jsonArray.length()) {
                    list.add(jsonArray.getString(i))
                }
                return list
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing args JSON array: $trimmed", e)
            }
        }

        list.add(trimmed)
        return list
    }

    // =========================================================================
    // 2. SHIZUKU INTEGRATION
    // =========================================================================

    @JavascriptInterface
    fun isShizukuAvailable(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        ShizukuBridge.initListeners(context)
        return ShizukuBridge.isShizukuAvailable()
    }

    @JavascriptInterface
    fun isShizukuPermissionGranted(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        ShizukuBridge.initListeners(context)
        return ShizukuBridge.isPermissionGranted()
    }

    @JavascriptInterface
    fun requestShizukuPermission(callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.SHIZUKU) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(
                        callbackName,
                        JSONObject().apply {
                            put("granted", false)
                            put("permissionDenied", true)
                            put("error", denyReason ?: "Shizuku permission denied")
                        }.toString()
                    )
                }
                return@checkBridgePermissionAsync
            }
            mainHandler.post {
                ShizukuBridge.initListeners(context)
                ShizukuBridge.requestPermission { requestCode, grantResult ->
                    val granted = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
                    val res = JSONObject().apply {
                        put("granted", granted)
                        put("requestCode", requestCode)
                    }.toString()

                    if (!callbackName.isNullOrBlank()) {
                        dispatchToJs(callbackName, res)
                    }
                }
            }
        }
    }

    @JavascriptInterface
    fun runShizuku(command: String, callbackName: String? = null) {
        checkBridgePermissionAsync(BridgePermissionGroup.SHIZUKU) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Shizuku permission denied"))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch {
                ShizukuBridge.initListeners(context)
                val resultJson = ShizukuBridge.executeCommand(command)
                if (!callbackName.isNullOrBlank()) {
                    mainHandler.post {
                        dispatchToJs(callbackName, resultJson)
                    }
                }
            }
        }
    }

    @JavascriptInterface
    fun runShizuku(command: String, timeoutMs: Int, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.SHIZUKU) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Shizuku permission denied"))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch {
                ShizukuBridge.initListeners(context)
                val resultJson = ShizukuBridge.executeCommand(
                    command = command,
                    timeoutMs = timeoutMs.takeIf { it > 0 }?.toLong()
                )
                if (!callbackName.isNullOrBlank()) {
                    mainHandler.post {
                        dispatchToJs(callbackName, resultJson)
                    }
                }
            }
        }
    }

    @JavascriptInterface
    fun runShizukuFiltered(
        command: String,
        regex: String?,
        tailLines: Int,
        timeoutMs: Int,
        callbackName: String?
    ) {
        checkBridgePermissionAsync(BridgePermissionGroup.SHIZUKU) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Shizuku permission denied"))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch {
                ShizukuBridge.initListeners(context)
                val resultJson = ShizukuBridge.executeCommandFiltered(
                    command = command,
                    regex = regex,
                    tailLines = tailLines,
                    timeoutMs = timeoutMs.takeIf { it > 0 }?.toLong()
                )
                if (!callbackName.isNullOrBlank()) {
                    mainHandler.post {
                        dispatchToJs(callbackName, resultJson)
                    }
                }
            }
        }
    }

    // =========================================================================
    // 3. HOME SCREEN SHORTCUTS (Custom Icons + Renaming + Deep Linking)
    // =========================================================================

    @JavascriptInterface
    fun createShortcut(): Boolean {
        return createShortcut(currentAppTitleProvider(), currentAppPathProvider(), null)
    }

    @JavascriptInterface
    fun createShortcut(name: String?): Boolean {
        return createShortcut(
            name?.ifBlank { currentAppTitleProvider() } ?: currentAppTitleProvider(),
            currentAppPathProvider(),
            null
        )
    }

    @JavascriptInterface
    fun createShortcut(name: String?, appPath: String?): Boolean {
        return createShortcut(name, appPath, null)
    }

    @JavascriptInterface
    fun createShortcut(name: String?, appPath: String?, iconPath: String?): Boolean {
        val currentUrl = currentAppPathProvider()
        val resolvedName = if (!name.isNullOrBlank()) name.trim() else currentAppTitleProvider()
        val resolvedPath = if (!appPath.isNullOrBlank()) appPath.trim() else currentUrl

        var result = false
        val pinTask = Runnable {
            result = ShortcutHelper.pinShortcut(
                context = context,
                name = resolvedName,
                appPath = resolvedPath,
                iconPath = iconPath,
                currentAppUrl = currentUrl
            )
            if (result) {
                Toast.makeText(context, "Added '$resolvedName' to Home screen", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not pin shortcut", Toast.LENGTH_SHORT).show()
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            pinTask.run()
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                pinTask.run()
                latch.countDown()
            }
            try {
                latch.await(2000, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                Log.w(TAG, "Timeout pinning shortcut", e)
            }
        }
        return result
    }

    // =========================================================================
    // 4. OPEN CANVAS WIDGET ENGINE & DYNAMIC MULTI-APP DOCK BRIDGE
    // =========================================================================

    private fun resolveWidgetRootDir(): File {
        val prefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
        val rootPath = prefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath
        return File(rootPath)
    }

    @JavascriptInterface
    fun updateWidget(jsonOrText: String): Boolean {
        return try {
            val trimmed = jsonOrText.trim()
            val appFolder = resolveCurrentAppFolder()

            // Support direct HTML5 <canvas>.toDataURL("image/png") passed into updateWidget()
            if (trimmed.startsWith("data:image")) {
                return renderWidgetCanvas(trimmed)
            }

            // Support declarative JSON array of draw elements `[...]`
            if (trimmed.startsWith("[")) {
                return drawWidget(trimmed)
            }

            var payloadForIntent = trimmed
            var targetWidgetId = -1
            if (trimmed.startsWith("{") && appFolder.isNotBlank()) {
                val parsed = try { JSONObject(trimmed) } catch (_: Exception) { null }
                if (parsed != null) {
                    val slotRaw = parsed.optString("slot", "").trim().lowercase(java.util.Locale.ROOT)
                    val explicitWidgetId = parsed.optInt("widgetId", -1)
                    if (explicitWidgetId >= 0) targetWidgetId = explicitWidgetId

                    val rawCanvasData = parsed.optString("canvasData", parsed.optString("canvas", ""))
                    if (rawCanvasData.startsWith("data:image") || rawCanvasData.length > 300) {
                        val canvasFileName = when {
                            explicitWidgetId >= 0 -> "canvas_widget_$explicitWidgetId.png"
                            slotRaw == "compact" -> "canvas_compact.png"
                            slotRaw == "strip" -> "canvas_strip.png"
                            else -> "canvas.png"
                        }
                        val saved = WidgetCanvasEngine.saveBase64CanvasToApp(context, appFolder, rawCanvasData, canvasFileName)
                        if (saved != null) {
                            parsed.remove("canvasData")
                            parsed.remove("canvas")
                            when {
                                slotRaw == "compact" -> parsed.put("compactCanvasPath", saved.absolutePath)
                                slotRaw == "strip" -> parsed.put("stripCanvasPath", saved.absolutePath)
                                explicitWidgetId < 0 -> parsed.put("canvasPath", saved.absolutePath)
                            }
                            parsed.put("fullBleed", parsed.optBoolean("fullBleed", true))
                        }
                    }

                    val rawStripData = parsed.optString("stripCanvasData", parsed.optString("canvasStripData", ""))
                    if (rawStripData.startsWith("data:image") || rawStripData.length > 300) {
                        val savedStrip = WidgetCanvasEngine.saveBase64CanvasToApp(context, appFolder, rawStripData, "canvas_strip.png")
                        if (savedStrip != null) {
                            parsed.remove("stripCanvasData")
                            parsed.remove("canvasStripData")
                            parsed.put("stripCanvasPath", savedStrip.absolutePath)
                            parsed.put("fullBleed", parsed.optBoolean("fullBleed", true))
                        }
                    }

                    val rawCompactData = parsed.optString("compactCanvasData", parsed.optString("canvasCompactData", ""))
                    if (rawCompactData.startsWith("data:image") || rawCompactData.length > 300) {
                        val savedCompact = WidgetCanvasEngine.saveBase64CanvasToApp(context, appFolder, rawCompactData, "canvas_compact.png")
                        if (savedCompact != null) {
                            parsed.remove("compactCanvasData")
                            parsed.remove("canvasCompactData")
                            parsed.put("compactCanvasPath", savedCompact.absolutePath)
                            parsed.put("fullBleed", parsed.optBoolean("fullBleed", true))
                        }
                    }

                    if (!parsed.has("targetApp") || parsed.optString("targetApp").isBlank()) {
                        val currentPath = currentAppPathProvider()
                        if (currentPath.isNotBlank()) parsed.put("targetApp", currentPath)
                    }

                    if (parsed.has("refreshIntervalMs")) {
                        val reqInterval = parsed.optLong("refreshIntervalMs", 0L)
                        MiniAppWidgetProvider.syncAutoRefreshSchedule(context, appFolder, reqInterval)
                    }

                    payloadForIntent = parsed.toString()
                }
                val widgetFile = File(resolveWidgetRootDir(), "$appFolder/widget.json")
                if (explicitWriteAllowed(widgetFile) && targetWidgetId < 0) {
                    widgetFile.parentFile?.mkdirs()
                    widgetFile.writeText(payloadForIntent, Charsets.UTF_8)
                }
                WidgetCanvasEngine.invalidateCachesForApp(appFolder)
            }

            val updateIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = MiniAppWidgetProvider.ACTION_UPDATE_WIDGET
                if (targetWidgetId < 0) {
                    if (payloadForIntent.startsWith("{")) {
                        putExtra("json", payloadForIntent)
                    } else {
                        putExtra("line1", payloadForIntent)
                    }
                }
                if (appFolder.isNotBlank()) {
                    putExtra("targetApp", appFolder)
                }
            }
            MiniAppWidgetProvider.updateAllWidgets(
                context = context,
                intent = updateIntent,
                onlyAppFolder = appFolder.ifBlank { null },
                onlyWidgetId = targetWidgetId
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "updateWidget failed", e)
            false
        }
    }

    private fun explicitWriteAllowed(widgetFile: File): Boolean {
        val rootCanon = resolveWidgetRootDir().canonicalPath.trimEnd(File.separatorChar) + File.separator
        return widgetFile.canonicalPath.startsWith(rootCanon)
    }

    @JavascriptInterface
    fun updateWidget(
        title: String?,
        line1: String?,
        line2: String?,
        imagePath: String?,
        targetApp: String?
    ): Boolean {
        return try {
            val resolvedTarget = targetApp?.takeIf { it.isNotBlank() } ?: resolveCurrentAppFolder()
            val updateIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = MiniAppWidgetProvider.ACTION_UPDATE_WIDGET
                if (!title.isNullOrBlank()) putExtra("title", title)
                if (line1 != null) putExtra("line1", line1)
                if (line2 != null) putExtra("line2", line2)
                if (imagePath != null) putExtra("imagePath", imagePath)
                if (resolvedTarget.isNotBlank()) putExtra("targetApp", resolvedTarget)
            }
            WidgetCanvasEngine.invalidateCachesForApp(resolvedTarget)
            MiniAppWidgetProvider.updateAllWidgets(context, updateIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "updateWidget 5-arg failed", e)
            false
        }
    }

    /**
     * Open Canvas Rendering API: Accepts an HTML5 `<canvas>.toDataURL()` base64 string,
     * a local PNG/WebP file path, or a JSON canvas specification, saves it to `<app_folder>/canvas.png`,
     * and immediately repaints the Home Screen widget canvas.
     */
    @JavascriptInterface
    fun renderWidgetCanvas(base64OrPathOrJson: String): Boolean {
        return updateWidgetCanvas(base64OrPathOrJson, null)
    }

    @JavascriptInterface
    fun updateWidgetCanvas(base64OrPathOrJson: String, targetApp: String? = null): Boolean {
        return try {
            val trimmed = base64OrPathOrJson.trim()
            val rawAppFolder = targetApp?.takeIf { it.isNotBlank() } ?: resolveCurrentAppFolder()
            val appFolder = rawAppFolder.trim()
            if (appFolder.contains('/') || appFolder.contains('\\') || appFolder == "." || appFolder == ".." || appFolder.contains("..")) {
                return false
            }

            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                return if (trimmed.startsWith("[")) drawWidget(trimmed) else updateWidget(trimmed)
            }

            val savedFile = if (trimmed.startsWith("data:image") || trimmed.length > 300) {
                WidgetCanvasEngine.saveBase64CanvasToApp(context, appFolder, trimmed)
            } else {
                resolveBridgeFile(trimmed)
            }

            if (savedFile != null && appFolder.isNotBlank()) {
                val widgetRoot = resolveWidgetRootDir()
                val widgetFile = File(widgetRoot, "$appFolder/widget.json")
                val rootCanon = widgetRoot.canonicalPath.trimEnd(File.separatorChar) + File.separator
                if (!widgetFile.canonicalPath.startsWith(rootCanon)) {
                    return false
                }
                val existingJson = if (widgetFile.exists() && widgetFile.canRead()) {
                    try { JSONObject(widgetFile.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
                } else {
                    JSONObject().apply {
                        put("title", currentAppTitleProvider())
                        put("targetApp", currentAppPathProvider())
                    }
                }
                existingJson.put("canvasPath", savedFile.absolutePath)
                existingJson.put("fullBleed", true)
                widgetFile.parentFile?.mkdirs()
                widgetFile.writeText(existingJson.toString(2), Charsets.UTF_8)
            }

            WidgetCanvasEngine.invalidateCachesForApp(appFolder)
            val updateIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = MiniAppWidgetProvider.ACTION_UPDATE_WIDGET
                if (savedFile != null) {
                    putExtra("canvasPath", savedFile.absolutePath)
                    putExtra("fullBleed", true)
                }
                if (appFolder.isNotBlank()) {
                    putExtra("targetApp", appFolder)
                }
            }
            MiniAppWidgetProvider.updateAllWidgets(context, updateIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "updateWidgetCanvas failed", e)
            false
        }
    }

    /**
     * Declarative KWGT-style JSON Canvas Painter:
     * Accepts a JSON array of drawing layers (`rect`, `dial`, `chart`, `progressBar`, `text`, `badge`, `image`, `line`)
     * and paints them directly onto the widget canvas.
     */
    @JavascriptInterface
    fun drawWidget(elementsJsonArray: String): Boolean {
        return try {
            val appFolder = resolveCurrentAppFolder()
            val arr = JSONArray(elementsJsonArray.trim())
            if (appFolder.isNotBlank()) {
                val widgetFile = File(resolveWidgetRootDir(), "$appFolder/widget.json")
                val existingJson = if (widgetFile.exists() && widgetFile.canRead()) {
                    try { JSONObject(widgetFile.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
                } else {
                    JSONObject().apply {
                        put("title", currentAppTitleProvider())
                        put("targetApp", currentAppPathProvider())
                    }
                }
                existingJson.put("elements", arr)
                widgetFile.parentFile?.mkdirs()
                widgetFile.writeText(existingJson.toString(2), Charsets.UTF_8)
            }
            WidgetCanvasEngine.invalidateCachesForApp(appFolder)
            val updateIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = MiniAppWidgetProvider.ACTION_UPDATE_WIDGET
                putExtra("elements", arr.toString())
                if (appFolder.isNotBlank()) {
                    putExtra("targetApp", appFolder)
                }
            }
            MiniAppWidgetProvider.updateAllWidgets(context, updateIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "drawWidget failed", e)
            false
        }
    }


    @JavascriptInterface
    fun updateWidgetCanvasForSlot(base64OrPath: String, targetApp: String? = null, slot: String = "default"): Boolean {
        return try {
            val trimmed = base64OrPath.trim()
            val rawAppFolder = targetApp?.takeIf { it.isNotBlank() } ?: resolveCurrentAppFolder()
            val appFolder = rawAppFolder.trim()
            if (appFolder.contains('/') || appFolder.contains('\\') || appFolder == "." || appFolder == ".." || appFolder.contains("..")) {
                return false
            }
            val cleanSlot = slot.trim().lowercase(java.util.Locale.ROOT)
            val fileName = WidgetCanvasEngine.sanitizeCanvasFileName(
                when {
                    cleanSlot == "compact" -> "canvas_compact.png"
                    cleanSlot == "strip" -> "canvas_strip.png"
                    cleanSlot.startsWith("widget_") -> "canvas_${cleanSlot}.png"
                    else -> "canvas.png"
                }
            )
            val savedFile = if (trimmed.startsWith("data:image") || trimmed.length > 300) {
                WidgetCanvasEngine.saveBase64CanvasToApp(context, appFolder, trimmed, fileName)
            } else {
                resolveBridgeFile(trimmed)
            }
            if (savedFile != null && appFolder.isNotBlank() && !fileName.startsWith("canvas_widget_")) {
                val widgetRoot = resolveWidgetRootDir()
                val widgetFile = File(widgetRoot, "$appFolder/widget.json")
                if (!explicitWriteAllowed(widgetFile)) return false
                val existingJson = if (widgetFile.exists() && widgetFile.canRead()) {
                    try { JSONObject(widgetFile.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
                } else {
                    JSONObject().apply {
                        put("title", currentAppTitleProvider())
                        put("targetApp", currentAppPathProvider())
                    }
                }
                when (fileName) {
                    "canvas_compact.png" -> existingJson.put("compactCanvasPath", savedFile.absolutePath)
                    "canvas_strip.png" -> existingJson.put("stripCanvasPath", savedFile.absolutePath)
                    else -> existingJson.put("canvasPath", savedFile.absolutePath)
                }
                existingJson.put("fullBleed", true)
                widgetFile.parentFile?.mkdirs()
                widgetFile.writeText(existingJson.toString(2), Charsets.UTF_8)
            }
            WidgetCanvasEngine.invalidateCachesForApp(appFolder)
            val onlyWidgetId = if (fileName.startsWith("canvas_widget_")) {
                fileName.removePrefix("canvas_widget_").removeSuffix(".png").toIntOrNull() ?: -1
            } else -1
            MiniAppWidgetProvider.updateAllWidgets(
                context = context,
                intent = null,
                onlyAppFolder = appFolder.ifBlank { null },
                onlyWidgetId = onlyWidgetId
            )
            savedFile != null
        } catch (e: Exception) {
            Log.e(TAG, "updateWidgetCanvasForSlot failed", e)
            false
        }
    }

    @JavascriptInterface
    fun getPinnedWidgets(): String {
        return try {
            val folder = resolveCurrentAppFolder()
            MiniAppWidgetProvider.getPinnedWidgetsJson(context, folder.ifBlank { null })
        } catch (e: Exception) {
            "[]"
        }
    }

    @JavascriptInterface
    fun setWidgetAutoRefresh(intervalMs: Long): Boolean {
        return try {
            val appFolder = resolveCurrentAppFolder()
            if (appFolder.isBlank()) return false
            val widgetFile = File(resolveWidgetRootDir(), "$appFolder/widget.json")
            if (!explicitWriteAllowed(widgetFile)) return false
            val existing = if (widgetFile.exists() && widgetFile.canRead()) {
                try { JSONObject(widgetFile.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
            } else {
                JSONObject().apply {
                    put("title", currentAppTitleProvider())
                    put("targetApp", currentAppPathProvider())
                }
            }
            val safe = if (intervalMs > 0L) intervalMs.coerceAtLeast(MiniAppWidgetProvider.MIN_AUTO_REFRESH_MS) else 0L
            existing.put("refreshIntervalMs", safe)
            widgetFile.parentFile?.mkdirs()
            widgetFile.writeText(existing.toString(2), Charsets.UTF_8)
            MiniAppWidgetProvider.syncAutoRefreshSchedule(context, appFolder, safe)
            true
        } catch (e: Exception) {
            Log.e(TAG, "setWidgetAutoRefresh failed", e)
            false
        }
    }

    @JavascriptInterface
    fun getWidgetConfig(): String {
        return try {
            val folder = resolveCurrentAppFolder()
            if (folder.isNotBlank()) {
                MiniAppWidgetProvider.getConfigForAppFolder(context, folder, null).toJson().toString()
            } else {
                MiniAppWidgetProvider.loadMergedConfig(context, null).toJson().toString()
            }
        } catch (e: Exception) {
            "{}"
        }
    }

    @JavascriptInterface
    fun hasWidget(): Boolean {
        return try {
            val appFolder = resolveCurrentAppFolder()
            val widgetFile = File(resolveWidgetRootDir(), "$appFolder/widget.json")
            widgetFile.exists() && widgetFile.canRead()
        } catch (e: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun pinWidget(configJsonOrAppName: String? = null, isCompact: Boolean = false): Boolean {
        val appPath = currentAppPathProvider()
        val targetApp = if (!configJsonOrAppName.isNullOrBlank() && !configJsonOrAppName.startsWith("{")) {
            configJsonOrAppName
        } else {
            appPath
        }
        val configJson = if (!configJsonOrAppName.isNullOrBlank() && configJsonOrAppName.startsWith("{")) {
            configJsonOrAppName
        } else null
        return MiniAppWidgetProvider.pinAppWidget(context, targetApp, isCompact, configJson)
    }

    @JavascriptInterface
    fun pinWidgetSlot(configJsonOrAppName: String? = null, slot: String = "wide"): Boolean {
        val appPath = currentAppPathProvider()
        val targetApp = if (!configJsonOrAppName.isNullOrBlank() && !configJsonOrAppName.startsWith("{")) {
            configJsonOrAppName
        } else {
            appPath
        }
        val configJson = if (!configJsonOrAppName.isNullOrBlank() && configJsonOrAppName.startsWith("{")) {
            configJsonOrAppName
        } else null
        val cleanSlot = slot.trim().lowercase(java.util.Locale.ROOT)
        return MiniAppWidgetProvider.pinAppWidget(
            context = context,
            appNameOrPath = targetApp,
            isCompact = cleanSlot == "compact",
            initialConfigJson = configJson,
            slot = cleanSlot
        )
    }

    // =========================================================================
    // 5. ANDROID SHARE SHEET RECEIVER & PAYLOAD ACCESS (ACTION_SEND)
    // =========================================================================

    @JavascriptInterface
    fun getSharedText(): String {
        return sharedTextProvider()
    }

    @JavascriptInterface
    fun getSharedSubject(): String {
        return sharedSubjectProvider()
    }

    @JavascriptInterface
    fun getSharedPayload(): String {
        val text = sharedTextProvider()
        val subject = sharedSubjectProvider()
        return JSONObject().apply {
            put("text", text)
            put("subject", subject)
            put("hasSharedText", text.isNotEmpty())
        }.toString()
    }

    @JavascriptInterface
    fun clearSharedText() {
        onClearSharedText()
    }

    // =========================================================================
    // 6. UNIVERSAL NOTIFICATION ENGINE BRIDGE
    // =========================================================================

    @JavascriptInterface
    fun showNotification(title: String, message: String): Boolean {
        val id = (System.currentTimeMillis() % 100000).toInt()
        return showNotification(id, title, message)
    }

    @JavascriptInterface
    fun showNotification(id: Int, title: String, message: String): Boolean {
        return NotificationEngine.showNotification(
            context = context,
            id = id,
            title = title,
            message = message,
            appPath = currentAppPathProvider(),
            appTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun showProgressNotification(
        id: Int,
        title: String,
        message: String,
        currentProgress: Int,
        maxProgress: Int
    ): Boolean {
        return NotificationEngine.showProgressNotification(
            context = context,
            id = id,
            title = title,
            message = message,
            currentProgress = currentProgress,
            maxProgress = maxProgress,
            indeterminate = false,
            appPath = currentAppPathProvider(),
            appTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun showRichNotification(configJson: String): Boolean {
        return NotificationEngine.showRichNotification(
            context = context,
            configJson = configJson,
            defaultAppPath = currentAppPathProvider(),
            defaultAppTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun scheduleNotification(configJson: String): Boolean {
        return NotificationEngine.scheduleNotification(
            context = context,
            configJson = configJson,
            defaultAppPath = currentAppPathProvider(),
            defaultAppTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun cancelScheduledNotification(id: Int): Boolean {
        return NotificationEngine.cancelScheduledNotification(context, id)
    }

    @JavascriptInterface
    fun getScheduledNotifications(): String {
        return NotificationEngine.getScheduledNotificationsJson(context)
    }

    @JavascriptInterface
    fun scheduleAlarm(configJson: String): Boolean {
        return NotificationEngine.scheduleAlarm(
            context = context,
            configJson = configJson,
            defaultAppPath = currentAppPathProvider(),
            defaultAppTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun cancelAlarm(id: Int): Boolean {
        return NotificationEngine.cancelAlarm(context, id)
    }

    @JavascriptInterface
    fun stopActiveAlarm(): Boolean {
        return AlarmRingService.stop(context)
    }

    @JavascriptInterface
    fun isAlarmRinging(): Boolean {
        return AlarmRingService.isRinging
    }

    @JavascriptInterface
    fun canUseFullScreenIntent(): Boolean {
        return NotificationEngine.canUseFullScreenIntent(context)
    }

    @JavascriptInterface
    fun openFullScreenIntentSettings(): Boolean {
        return NotificationEngine.openFullScreenIntentSettings(context)
    }

    @JavascriptInterface
    fun canScheduleExactAlarms(): Boolean {
        return NotificationEngine.canScheduleExactAlarms(context)
    }

    @JavascriptInterface
    fun openExactAlarmSettings(): Boolean {
        return NotificationEngine.openExactAlarmSettings(context)
    }

    @JavascriptInterface
    fun dismissNotification(id: Int): Boolean {
        return NotificationEngine.dismissNotification(context, id)
    }

    @JavascriptInterface
    fun dismissNotification(tag: String, id: Int): Boolean {
        return NotificationEngine.dismissNotification(context, tag, id)
    }

    @JavascriptInterface
    fun dismissAllNotifications(): Boolean {
        return NotificationEngine.dismissAllNotifications(context)
    }

    // =========================================================================
    // 6B. HEADLESS ACTION RUNNER & PENDING ACTION BRIDGE
    // =========================================================================

    @JavascriptInterface
    fun finishHeadlessAction() {
        onFinishHeadlessAction()
    }

    @JavascriptInterface
    fun isHeadless(): Boolean {
        return isHeadlessMode
    }

    @JavascriptInterface
    fun getPendingAction(): String {
        return pendingActionProvider()
    }

    @JavascriptInterface
    fun clearPendingAction() {
        onClearPendingAction()
    }

    // =========================================================================
    // 6C. NATIVE MEDIASESSIONCOMPAT + MEDIASTYLE BRIDGE (LOCKSCREEN / MAGIC CAPSULE)
    // =========================================================================

    @JavascriptInterface
    fun updateMediaSession(configJson: String): Boolean {
        return MiniAppMediaService.updateFromBridge(
            context = context,
            configJson = configJson,
            defaultAppPath = currentAppPathProvider(),
            defaultAppTitle = currentAppTitleProvider()
        )
    }

    @JavascriptInterface
    fun clearMediaSession(): Boolean {
        return MiniAppMediaService.stopSession(context)
    }

    // =========================================================================
    // 6D. OPT-IN BACKGROUND KEEP ALIVE
    // =========================================================================

    @JavascriptInterface
    fun setKeepAlive(enabled: Boolean): Boolean {
        return MiniAppKeepAliveService.setAppKeepAliveEnabled(
            context = context,
            appPath = currentAppPathProvider(),
            appTitle = currentAppTitleProvider(),
            enabled = enabled
        )
    }

    @JavascriptInterface
    fun isKeepAliveEnabled(): Boolean {
        return MiniAppKeepAliveService.isAppKeepAliveEnabled(context, currentAppPathProvider())
    }

    // =========================================================================
    // 6E. FLOATING OVERLAY WINDOW (Single-WebView Pill / Card)
    // =========================================================================

    private fun runOnMainSync(defaultValue: Boolean, block: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try { block() } catch (_: Exception) { defaultValue }
        }
        var result = defaultValue
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                result = block()
            } catch (_: Exception) {
                result = defaultValue
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(2L, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        return result
    }

    @JavascriptInterface
    fun hasOverlayPermission(): Boolean {
        return FloatingOverlayManager.hasOverlayPermission(context)
    }

    @JavascriptInterface
    fun requestOverlayPermission(): Boolean {
        return FloatingOverlayManager.requestOverlayPermission(context)
    }

    @JavascriptInterface
    fun showOverlay(): Boolean {
        return showOverlay(null)
    }

    @JavascriptInterface
    fun showOverlay(configJson: String?): Boolean {
        if (isHeadlessMode) return false
        return runOnMainSync(false) { onShowOverlay(configJson) }
    }

    @JavascriptInterface
    fun resizeOverlay(widthDp: Int, heightDp: Int): Boolean {
        if (isHeadlessMode || !isOverlayActiveProvider()) return false
        return runOnMainSync(false) { FloatingOverlayManager.resize(widthDp, heightDp) }
    }

    @JavascriptInterface
    fun setOverlayPosition(x: Int, y: Int): Boolean {
        if (isHeadlessMode || !isOverlayActiveProvider()) return false
        return runOnMainSync(false) { FloatingOverlayManager.setPosition(x, y) }
    }

    @JavascriptInterface
    fun setOverlayDraggable(enabled: Boolean): Boolean {
        if (isHeadlessMode || !isOverlayActiveProvider()) return false
        return runOnMainSync(false) { FloatingOverlayManager.setDraggable(enabled) }
    }

    @JavascriptInterface
    fun setOverlayFocusable(focusable: Boolean): Boolean {
        if (isHeadlessMode || !isOverlayActiveProvider()) return false
        return runOnMainSync(false) { FloatingOverlayManager.setFocusable(focusable) }
    }

    @JavascriptInterface
    fun restoreFromOverlay(): Boolean {
        if (isHeadlessMode) return false
        return runOnMainSync(false) { onRestoreFromOverlay() }
    }

    @JavascriptInterface
    fun hideOverlay(): Boolean {
        if (isHeadlessMode) return false
        return runOnMainSync(false) { onHideOverlay() }
    }

    @JavascriptInterface
    fun isOverlayActive(): Boolean {
        if (isHeadlessMode) return false
        return isOverlayActiveProvider()
    }

    // =========================================================================
    // 7. CLIPBOARD ACCESS (Read & Write)
    // =========================================================================

    @JavascriptInterface
    fun copyToClipboard(text: String): Boolean {
        return writeClipboard(text)
    }

    @JavascriptInterface
    fun writeClipboard(text: String): Boolean {
        return try {
            val writeTask = Runnable {
                try {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = ClipData.newPlainText("MiniApp", text)
                    clipboard?.setPrimaryClip(clip)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed writing to clipboard", e)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                writeTask.run()
            } else {
                val latch = CountDownLatch(1)
                mainHandler.post {
                    writeTask.run()
                    latch.countDown()
                }
                latch.await(1500, TimeUnit.MILLISECONDS)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error in writeClipboard", e)
            false
        }
    }

    @JavascriptInterface
    fun getClipboardText(): String {
        return readClipboard()
    }

    @JavascriptInterface
    fun readClipboard(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.CLIPBOARD)) return ""
        var result = ""
        val readTask = Runnable {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = clipboard?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    result = clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed reading clipboard", e)
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            readTask.run()
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                readTask.run()
                latch.countDown()
            }
            try {
                latch.await(1500, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                Log.w(TAG, "Timeout reading clipboard", e)
            }
        }
        return result
    }

    // =========================================================================
    // 8. DIRECT LOCAL FILE SYSTEM ACCESS
    // =========================================================================

    @JavascriptInterface
    fun readFile(filePath: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return ""
        return try {
            val file = resolveBridgeFile(filePath)
            if (file.exists() && file.canRead()) {
                if (file.length() > MAX_TEXT_READ_BYTES) {
                    Log.w(TAG, "readFile rejected file > 16MB: $filePath (${file.length()} bytes)")
                    return ""
                }
                file.readText(Charsets.UTF_8)
            } else {
                ""
            }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "readFile OOM: $filePath", e)
            ""
        } catch (e: Exception) {
            Log.e(TAG, "readFile error: $filePath", e)
            ""
        }
    }

    @JavascriptInterface
    fun writeFile(filePath: String, content: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return try {
            val file = resolveBridgeFile(filePath)
            file.parentFile?.mkdirs()
            file.writeText(content, Charsets.UTF_8)
            if (NativeFileManagerBridge.isMediaFile(file)) {
                NativeFileManagerBridge.scanMediaPaths(context, listOf(file.absolutePath))
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "writeFile error: $filePath", e)
            false
        }
    }

    @JavascriptInterface
    fun readFileBase64(filePath: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return ""
        return try {
            val file = resolveBridgeFile(filePath)
            if (!file.exists() || !file.isFile || !file.canRead()) {
                return ""
            }
            val maxBytes = 32L * 1024L * 1024L // Guard WebView/IPC memory
            if (file.length() > maxBytes) {
                Log.w(TAG, "readFileBase64 rejected file > 32MB: $filePath (${file.length()} bytes)")
                return ""
            }
            Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "readFileBase64 error: $filePath", e)
            ""
        }
    }

    @JavascriptInterface
    fun writeFileBase64(filePath: String, base64Data: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return try {
            val trimmed = base64Data.trim()
            if (trimmed.isEmpty()) return false
            val payload = if (trimmed.startsWith("data:", ignoreCase = true)) {
                val commaIdx = trimmed.indexOf(',')
                if (commaIdx < 0 || !trimmed.substring(0, commaIdx).contains(";base64", ignoreCase = true)) {
                    return false
                }
                trimmed.substring(commaIdx + 1)
            } else {
                trimmed
            }
            if (payload.isBlank() || payload.length > MAX_BASE64_WRITE_CHARS) return false
            val bytes = Base64.decode(payload, Base64.DEFAULT)
            val file = resolveBridgeFile(filePath)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            if (NativeFileManagerBridge.isMediaFile(file)) {
                NativeFileManagerBridge.scanMediaPaths(context, listOf(file.absolutePath))
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "writeFileBase64 error: $filePath", e)
            false
        }
    }

    @JavascriptInterface
    fun fileExists(filePath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return try {
            resolveBridgeFile(filePath).exists()
        } catch (e: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun listFiles(dirPath: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return "[]"
        return try {
            val dir = resolveBridgeFile(dirPath)
            val arr = JSONArray()
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { f ->
                    arr.put(NativeFileManagerBridge.toEntryJson(f))
                }
            }
            arr.toString()
        } catch (e: Exception) {
            "[]"
        }
    }

    @JavascriptInterface
    fun listDirectory(dirPath: String): String {
        return listDirectory(dirPath, null)
    }

    @JavascriptInterface
    fun listDirectory(dirPath: String, optionsJson: String?): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) {
            return deniedJson("Files access denied or unavailable on non-local pages.")
        }
        return NativeFileManagerBridge.listDirectory(resolveBridgeFile(dirPath), optionsJson).toString()
    }

    @JavascriptInterface
    fun getFileInfo(filePath: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) {
            return deniedJson("Files access denied or unavailable on non-local pages.")
        }
        return NativeFileManagerBridge.getFileInfo(resolveBridgeFile(filePath)).toString()
    }

    @JavascriptInterface
    fun getStorageStats(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) {
            return deniedJson("Files access denied or unavailable on non-local pages.")
        }
        return NativeFileManagerBridge.getStorageStats(null).toString()
    }

    @JavascriptInterface
    fun getStorageStats(path: String?): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) {
            return deniedJson("Files access denied or unavailable on non-local pages.")
        }
        val target = path?.trim()?.takeIf { it.isNotEmpty() }?.let { resolveBridgeFile(it) }
        return NativeFileManagerBridge.getStorageStats(target).toString()
    }

    @JavascriptInterface
    fun mkdir(dirPath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return NativeFileManagerBridge.mkdir(resolveBridgeFile(dirPath)).optBoolean("ok", false)
    }

    @JavascriptInterface
    fun deleteFile(filePath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return NativeFileManagerBridge.deleteFile(context, resolveBridgeFile(filePath), recursive = false)
            .optBoolean("ok", false)
    }

    @JavascriptInterface
    fun deleteRecursive(filePath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return NativeFileManagerBridge.deleteFile(context, resolveBridgeFile(filePath), recursive = true)
            .optBoolean("ok", false)
    }

    @JavascriptInterface
    fun renameFile(srcPath: String, destPathOrNewName: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        val src = resolveBridgeFile(srcPath)
        val dest = resolveRenameDestination(src, destPathOrNewName)
        return NativeFileManagerBridge.renameOrMoveFile(context, src, dest).optBoolean("ok", false)
    }

    @JavascriptInterface
    fun moveFile(srcPath: String, destPath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        val src = resolveBridgeFile(srcPath)
        val dest = resolveBridgeFile(destPath)
        return NativeFileManagerBridge.renameOrMoveFile(context, src, dest).optBoolean("ok", false)
    }

    @JavascriptInterface
    fun copyFile(srcPath: String, destPath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        val src = resolveBridgeFile(srcPath)
        val dest = resolveBridgeFile(destPath)
        return NativeFileManagerBridge.copyFile(context, src, dest).optBoolean("ok", false)
    }

    @JavascriptInterface
    fun scanMediaFile(filePath: String): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.FILES)) return false
        return try {
            val f = resolveBridgeFile(filePath)
            NativeFileManagerBridge.scanMediaPaths(context, listOf(f.absolutePath))
            true
        } catch (e: Exception) {
            Log.w(TAG, "scanMediaFile failed: $filePath", e)
            false
        }
    }

    @JavascriptInterface
    fun fileOpNative(opName: String, argsJson: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.FILES) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Files permission denied"))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val result = try {
                    val args = if (!argsJson.isNullOrBlank() && argsJson.trim().startsWith("{")) {
                        JSONObject(argsJson)
                    } else {
                        JSONObject()
                    }
                    when (opName.trim()) {
                        "listDirectory" -> {
                            val dirPath = args.optString("path", ".")
                            val optionsStr = args.optJSONObject("options")?.toString()
                                ?: args.optString("optionsJson", "").takeIf { it.isNotBlank() }
                            NativeFileManagerBridge.listDirectory(resolveBridgeFile(dirPath), optionsStr)
                        }
                        "getStorageStats" -> {
                            val p = args.optString("path", "").trim()
                            val target = if (p.isNotEmpty()) resolveBridgeFile(p) else null
                            NativeFileManagerBridge.getStorageStats(target)
                        }
                        "getFileInfo" -> {
                            NativeFileManagerBridge.getFileInfo(resolveBridgeFile(args.optString("path", "")))
                        }
                        "mkdir" -> {
                            NativeFileManagerBridge.mkdir(resolveBridgeFile(args.optString("path", "")))
                        }
                        "deleteFile" -> {
                            NativeFileManagerBridge.deleteFile(
                                context = context,
                                target = resolveBridgeFile(args.optString("path", "")),
                                recursive = args.optBoolean("recursive", false)
                            )
                        }
                        "deleteRecursive" -> {
                            NativeFileManagerBridge.deleteFile(
                                context = context,
                                target = resolveBridgeFile(args.optString("path", "")),
                                recursive = true
                            )
                        }
                        "renameFile" -> {
                            val src = resolveBridgeFile(args.optString("srcPath", ""))
                            val dest = resolveRenameDestination(src, args.optString("destPath", ""))
                            NativeFileManagerBridge.renameOrMoveFile(context, src, dest)
                        }
                        "moveFile" -> {
                            val src = resolveBridgeFile(args.optString("srcPath", ""))
                            val dest = resolveBridgeFile(args.optString("destPath", ""))
                            NativeFileManagerBridge.renameOrMoveFile(context, src, dest)
                        }
                        "copyFile" -> {
                            val src = resolveBridgeFile(args.optString("srcPath", ""))
                            val dest = resolveBridgeFile(args.optString("destPath", ""))
                            NativeFileManagerBridge.copyFile(context, src, dest)
                        }
                        else -> JSONObject().put("ok", false).put("error", "Unknown fileOp: $opName")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "fileOpNative error ($opName)", e)
                    JSONObject().put("ok", false).put("error", e.message ?: "File operation failed")
                }

                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, result.toString())
                }
            }
        }
    }

    private fun resolveRenameDestination(src: File, destPathOrNewName: String): File {
        val trimmed = destPathOrNewName.trim()
        return if (!trimmed.contains('/') && !trimmed.startsWith("file://", ignoreCase = true) && src.parentFile != null) {
            File(src.parentFile, trimmed)
        } else {
            resolveBridgeFile(trimmed)
        }
    }

    // =========================================================================
    // 8B. NATIVE FILE OPEN & SHARE VIA FILEPROVIDER (content:// URIs)
    // =========================================================================

    @JavascriptInterface
    fun openFile(filePath: String): Boolean {
        return openFile(filePath, null)
    }

    @JavascriptInterface
    fun openFile(filePath: String, mimeType: String?): Boolean {
        return openFile(filePath, mimeType, null)
    }

    @JavascriptInterface
    fun openFile(filePath: String, mimeType: String?, optionsJson: String?): Boolean {
        if (!isLocalBridgeOrigin()) return false
        val opts = parseIntentOptions(optionsJson)
        val intent = try {
            NativeFileManagerBridge.buildOpenFileIntent(
                context = context,
                fileOrUriPath = filePath,
                mimeTypeOverride = mimeType,
                packageName = opts.packageName,
                fileResolver = { resolveBridgeFile(it) }
            )
        } catch (e: Exception) {
            Log.e(TAG, "openFile URI resolution failed: $filePath", e)
            null
        } ?: return false

        mainHandler.post {
            launchViewIntent(
                intent = intent,
                showChooser = opts.showChooser,
                chooserTitle = opts.chooserTitle ?: "Open with",
                grantReadUriPermission = true,
                emptyFallbackToast = "No app found to open this file",
                logLabel = "openFile($filePath)"
            )
        }
        return true
    }

    private data class ExternalIntentOptions(
        val packageName: String? = null,
        val showChooser: Boolean = false,
        val chooserTitle: String? = null
    )

    private fun parseIntentOptions(optionsJson: String?): ExternalIntentOptions {
        val raw = optionsJson?.trim().orEmpty()
        if (raw.isEmpty() || !raw.startsWith("{")) return ExternalIntentOptions()
        return try {
            val obj = JSONObject(raw)
            ExternalIntentOptions(
                packageName = obj.optString("packageName", "").trim().takeIf { it.isNotEmpty() },
                showChooser = obj.optBoolean("showChooser", false),
                chooserTitle = obj.optString("chooserTitle", "").trim().takeIf { it.isNotEmpty() }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring invalid intent optionsJson", e)
            ExternalIntentOptions()
        }
    }

    private fun launchViewIntent(
        intent: Intent,
        showChooser: Boolean,
        chooserTitle: String,
        grantReadUriPermission: Boolean,
        emptyFallbackToast: String?,
        logLabel: String
    ) {
        if (showChooser) {
            try {
                val chooser = Intent.createChooser(intent, chooserTitle).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (grantReadUriPermission) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
                return
            } catch (e: Exception) {
                Log.w(TAG, "$logLabel chooser failed", e)
                if (!intent.`package`.isNullOrBlank()) {
                    intent.setPackage(null)
                    try {
                        val fallbackChooser = Intent.createChooser(intent, chooserTitle).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            if (grantReadUriPermission) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(fallbackChooser)
                        return
                    } catch (fe: Exception) {
                        Log.e(TAG, "$logLabel fallback chooser failed", fe)
                    }
                }
                if (emptyFallbackToast != null) {
                    Toast.makeText(context, emptyFallbackToast, Toast.LENGTH_SHORT).show()
                }
                return
            }
        }

        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "$logLabel direct launch failed, trying chooser", e)
            if (!intent.`package`.isNullOrBlank()) {
                intent.setPackage(null)
            }
            try {
                val chooser = Intent.createChooser(intent, chooserTitle).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (grantReadUriPermission) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
            } catch (ce: Exception) {
                Log.e(TAG, "$logLabel failed", ce)
                if (emptyFallbackToast != null) {
                    Toast.makeText(context, emptyFallbackToast, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @JavascriptInterface
    fun shareFile(filePath: String): Boolean {
        return shareFile(filePath, null, null)
    }

    @JavascriptInterface
    fun shareFile(filePath: String, mimeType: String?): Boolean {
        return shareFile(filePath, mimeType, null)
    }

    @JavascriptInterface
    fun shareFile(filePath: String, mimeType: String?, title: String?): Boolean {
        if (!isLocalBridgeOrigin()) return false
        val chooser = try {
            NativeFileManagerBridge.buildShareFileIntent(
                context = context,
                fileOrUriPath = filePath,
                mimeTypeOverride = mimeType,
                chooserTitle = title,
                fileResolver = { resolveBridgeFile(it) }
            )
        } catch (e: Exception) {
            Log.e(TAG, "shareFile URI resolution failed: $filePath", e)
            null
        } ?: return false

        mainHandler.post {
            try {
                context.startActivity(chooser)
            } catch (e: Exception) {
                Log.e(TAG, "shareFile failed: $filePath", e)
            }
        }
        return true
    }

    @JavascriptInterface
    fun shareFiles(pathsJson: String): Boolean {
        return shareFiles(pathsJson, null, null)
    }

    @JavascriptInterface
    fun shareFiles(pathsJson: String, mimeType: String?, title: String?): Boolean {
        if (!isLocalBridgeOrigin()) return false
        val paths = try {
            val arr = JSONArray(pathsJson)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").takeIf { it.isNotBlank() } }
        } catch (e: Exception) {
            Log.w(TAG, "shareFiles invalid JSON array", e)
            emptyList()
        }
        if (paths.isEmpty()) return false

        val chooser = try {
            NativeFileManagerBridge.buildShareMultipleFilesIntent(
                context = context,
                paths = paths,
                mimeTypeOverride = mimeType,
                chooserTitle = title,
                fileResolver = { resolveBridgeFile(it) }
            )
        } catch (e: Exception) {
            Log.e(TAG, "shareFiles failed", e)
            null
        } ?: return false

        mainHandler.post {
            try {
                context.startActivity(chooser)
            } catch (e: Exception) {
                Log.e(TAG, "shareFiles startActivity failed", e)
            }
        }
        return true
    }

    // =========================================================================
    // 8C. NATIVE MEDIASTORE QUERY, VERSION CHECK & INSTANT THUMBNAILS
    // =========================================================================

    private fun deniedMediaQueryJson(message: String): String = JSONObject()
        .put("ok", false)
        .put("items", org.json.JSONArray())
        .put("totalCount", 0)
        .put("hasMore", false)
        .put("error", message)
        .toString()

    private fun deniedMediaFoldersJson(type: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("type", type)
        .put("folders", org.json.JSONArray())
        .put("count", 0)
        .put("error", message)
        .toString()

    private fun deniedMediaVersionJson(type: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("type", type)
        .put("version", "$type:denied")
        .put("error", message)
        .toString()

    @JavascriptInterface
    fun queryMedia(optionsJson: String?): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) {
            return deniedMediaQueryJson("Permission denied for Media Library.")
        }
        val opts = NativeMediaStoreBridge.parseQueryOptions(optionsJson)
        return NativeMediaStoreBridge.queryMedia(context, opts).toString()
    }

    @JavascriptInterface
    fun queryMedia(type: String, limit: Int, offset: Int): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) {
            return deniedMediaQueryJson("Permission denied for Media Library.")
        }
        val opts = NativeMediaStoreBridge.MediaQueryOptions(
            type = NativeMediaStoreBridge.normalizeMediaType(type),
            limit = limit.coerceIn(1, 2000),
            offset = offset.coerceAtLeast(0)
        )
        return NativeMediaStoreBridge.queryMedia(context, opts).toString()
    }

    @JavascriptInterface
    fun queryMediaNative(optionsJson: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.MEDIA) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(
                        callbackName,
                        deniedMediaQueryJson(denyReason ?: "Permission denied for Media Library.")
                    )
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val opts = NativeMediaStoreBridge.parseQueryOptions(optionsJson)
                val result = NativeMediaStoreBridge.queryMedia(context, opts)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, result.toString())
                }
            }
        }
    }

    @JavascriptInterface
    fun getMediaFolders(): String {
        return getMediaFolders("all")
    }

    @JavascriptInterface
    fun getMediaFolders(type: String?): String {
        val normType = NativeMediaStoreBridge.normalizeMediaType(type)
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) {
            return deniedMediaFoldersJson(normType, "Permission denied for Media Library.")
        }
        return NativeMediaStoreBridge.queryMediaFolders(context, normType).toString()
    }

    @JavascriptInterface
    fun getMediaFoldersNative(type: String?, callbackName: String?) {
        val normType = NativeMediaStoreBridge.normalizeMediaType(type)
        checkBridgePermissionAsync(BridgePermissionGroup.MEDIA) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(
                        callbackName,
                        deniedMediaFoldersJson(normType, denyReason ?: "Permission denied for Media Library.")
                    )
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val result = NativeMediaStoreBridge.queryMediaFolders(context, normType)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, result.toString())
                }
            }
        }
    }

    @JavascriptInterface
    fun getMediaStoreVersion(): String {
        return getMediaStoreVersion("all")
    }

    @JavascriptInterface
    fun getMediaStoreVersion(type: String?): String {
        val normType = NativeMediaStoreBridge.normalizeMediaType(type)
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) {
            return deniedMediaVersionJson(normType, "Permission denied for Media Library.")
        }
        return NativeMediaStoreBridge.getMediaStoreVersion(context, normType).toString()
    }

    @JavascriptInterface
    fun getMediaStoreVersionNative(type: String?, callbackName: String?) {
        val normType = NativeMediaStoreBridge.normalizeMediaType(type)
        checkBridgePermissionAsync(BridgePermissionGroup.MEDIA) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(
                        callbackName,
                        deniedMediaVersionJson(normType, denyReason ?: "Permission denied for Media Library.")
                    )
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val result = NativeMediaStoreBridge.getMediaStoreVersion(context, normType)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, result.toString())
                }
            }
        }
    }

    @JavascriptInterface
    fun getThumbnailUrl(pathOrUri: String): String {
        return getThumbnailUrl(pathOrUri, 320, "", 0L)
    }

    @JavascriptInterface
    fun getThumbnailUrl(pathOrUri: String, size: Int): String {
        return getThumbnailUrl(pathOrUri, size, "", 0L)
    }

    @JavascriptInterface
    fun getThumbnailUrl(pathOrUri: String, size: Int, mediaType: String?, dateModifiedMs: Long): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) return ""
        val trimmed = pathOrUri.trim()
        if (trimmed.isBlank()) return ""
        val resolvedArg = if (trimmed.startsWith("content://", ignoreCase = true)) {
            trimmed
        } else {
            resolveBridgeFile(trimmed).absolutePath
        }
        return NativeMediaStoreBridge.buildThumbnailUrl(
            contentUriOrPath = resolvedArg,
            size = size,
            mediaType = mediaType.orEmpty(),
            dateModifiedMs = dateModifiedMs
        )
    }

    @JavascriptInterface
    fun getMediaStreamUrl(pathOrUri: String): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) return ""
        val trimmed = pathOrUri.trim()
        if (trimmed.isBlank()) return ""
        val builder = Uri.parse("${com.example.WebAppActivity.VIRTUAL_ORIGIN}/__media__").buildUpon()
        if (trimmed.startsWith("content://", ignoreCase = true)) {
            builder.appendQueryParameter("uri", trimmed)
        } else {
            builder.appendQueryParameter("path", resolveBridgeFile(trimmed).absolutePath)
        }
        return builder.build().toString()
    }

    @JavascriptInterface
    fun getThumbnailBase64(pathOrUri: String): String {
        return getThumbnailBase64(pathOrUri, 320)
    }

    @JavascriptInterface
    fun getThumbnailBase64(pathOrUri: String, size: Int): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.MEDIA)) return ""
        val trimmed = pathOrUri.trim()
        if (trimmed.isBlank()) return ""
        val resolvedArg = if (trimmed.startsWith("content://", ignoreCase = true)) {
            trimmed
        } else {
            resolveBridgeFile(trimmed).absolutePath
        }
        return NativeMediaStoreBridge.getThumbnailDataUrl(context, resolvedArg, size)
    }

    @JavascriptInterface
    fun getThumbnailNative(pathOrUri: String, size: Int, mediaType: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.MEDIA) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    val denied = JSONObject()
                        .put("ok", false)
                        .put("dataUrl", "")
                        .put("thumbnailUrl", "")
                        .put("error", denyReason ?: "Permission denied for Media Library.")
                    dispatchToJs(callbackName, denied.toString())
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = pathOrUri.trim()
                    val resolvedArg = if (trimmed.startsWith("content://", ignoreCase = true)) {
                        trimmed
                    } else {
                        resolveBridgeFile(trimmed).absolutePath
                    }
                    val dataUrl = NativeMediaStoreBridge.getThumbnailDataUrl(
                        context = context,
                        pathOrUri = resolvedArg,
                        size = size,
                        mediaTypeHint = mediaType.orEmpty()
                    )
                    val thumbUrl = NativeMediaStoreBridge.buildThumbnailUrl(
                        contentUriOrPath = resolvedArg,
                        size = size,
                        mediaType = mediaType.orEmpty()
                    )
                    out.put("ok", dataUrl.isNotEmpty())
                    out.put("dataUrl", dataUrl)
                    out.put("thumbnailUrl", thumbUrl)
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("dataUrl", "")
                    out.put("error", e.message ?: "Thumbnail generation failed")
                }
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, out.toString())
                }
            }
        }
    }

    @JavascriptInterface
    fun clearThumbnailCache(): Boolean {
        return NativeMediaStoreBridge.clearThumbnailCache(context)
    }

    // =========================================================================
    // 9. COMMON DEVICE UTILITIES (Toast, Vibrate, Share, External URL, Info)
    // =========================================================================

    @JavascriptInterface
    fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    @JavascriptInterface
    fun vibrate(durationMs: Long) {
        try {
            val ms = durationMs.coerceIn(10L, 5000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(
                    VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v?.vibrate(ms)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vibrate failed", e)
        }
    }

    @JavascriptInterface
    fun shareText(text: String, title: String? = "Share") {
        mainHandler.post {
            try {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    putExtra(Intent.EXTRA_TEXT, text)
                    type = "text/plain"
                }
                val chooser = Intent.createChooser(sendIntent, title ?: "Share").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            } catch (e: Exception) {
                Log.e(TAG, "shareText failed", e)
            }
        }
    }

    @JavascriptInterface
    fun openExternalUrl(url: String): Boolean {
        return openExternalUrl(url, null)
    }

    @JavascriptInterface
    fun openExternalUrl(url: String, optionsJson: String?): Boolean {
        val opts = parseIntentOptions(optionsJson)
        val intent = com.example.util.ExternalIntentHelper.buildExternalIntent(
            rawUrl = url,
            explicitPackage = opts.packageName
        ) ?: return false
        mainHandler.post {
            launchViewIntent(
                intent = intent,
                showChooser = opts.showChooser,
                chooserTitle = opts.chooserTitle ?: "Open with",
                grantReadUriPermission = false,
                emptyFallbackToast = "No app found to open this link",
                logLabel = "openExternalUrl($url)"
            )
        }
        return true
    }

    @JavascriptInterface
    fun isTermuxReady(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        return TermuxBridge.isReady(context)
    }

    @JavascriptInterface
    fun isTermuxPermissionGranted(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        return TermuxBridge.isPermissionGranted(context)
    }

    @JavascriptInterface
    fun getDeviceInfo(): String {
        val isLocal = isLocalBridgeOrigin()
        return JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("androidVersion", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("termuxInstalled", if (isLocal) isTermuxInstalled() else false)
            put("termuxPermissionGranted", if (isLocal) isTermuxPermissionGranted() else false)
            put("termuxReady", if (isLocal) isTermuxReady() else false)
            put("shizukuAvailable", if (isLocal) isShizukuAvailable() else false)
            put("shizukuPermissionGranted", if (isLocal) isShizukuPermissionGranted() else false)
            put("hasWidget", hasWidget())
            put("widgetConfigPath", if (isLocal) MiniAppWidgetProvider.DEFAULT_CONFIG_FILE.absolutePath else "")
            put("widgetBroadcastAction", MiniAppWidgetProvider.ACTION_UPDATE_WIDGET)
            put("browserSlotSupported", !isHeadlessMode)
        }.toString()
    }

    @JavascriptInterface
    fun getMemoryInfo(): String {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val total = mi.totalMem.coerceAtLeast(0L)
            val avail = mi.availMem.coerceIn(0L, total)
            val used = (total - avail).coerceAtLeast(0L)
            val pct = if (total > 0L) {
                ((used.toDouble() * 1000.0) / total.toDouble()).roundToInt() / 10.0
            } else {
                0.0
            }
            JSONObject().apply {
                put("totalBytes", total)
                put("availBytes", avail)
                put("usedBytes", used)
                put("pct", pct)
                put("lowMemory", mi.lowMemory)
            }.toString()
        } catch (e: Exception) {
            Log.w(TAG, "getMemoryInfo failed", e)
            JSONObject().apply {
                put("totalBytes", 0L)
                put("availBytes", 0L)
                put("usedBytes", 0L)
                put("pct", 0.0)
                put("lowMemory", false)
            }.toString()
        }
    }

    @JavascriptInterface
    fun getBatteryInfo(): String {
        return try {
            val intent = context.applicationContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            val rawLevel = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val level = if (rawLevel >= 0 && scale > 0) (rawLevel * 100) / scale else -1
            val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            val tempC = if (rawTemp != Int.MIN_VALUE) rawTemp / 10.0 else 0.0
            val voltageMv = (intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0).coerceAtLeast(0)
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                ?: BatteryManager.BATTERY_STATUS_UNKNOWN
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val plug = when (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
                BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                BatteryManager.BATTERY_PLUGGED_DOCK -> "dock"
                else -> "none"
            }
            JSONObject().apply {
                put("level", level)
                put("tempC", tempC)
                put("voltageMv", voltageMv)
                put("charging", charging)
                put("plug", plug)
            }.toString()
        } catch (e: Exception) {
            Log.w(TAG, "getBatteryInfo failed", e)
            JSONObject().apply {
                put("level", -1)
                put("tempC", 0.0)
                put("voltageMv", 0)
                put("charging", false)
                put("plug", "none")
            }.toString()
        }
    }

    // =========================================================================
    // 10. PER-MINIAPP ISOLATED STORAGE BRIDGE (localStorage + IndexedDB + KV)
    // =========================================================================

    private fun resolveStorageIdentity(overrideAppId: String? = null): AppStorageIdentity {
        val currentPath = currentAppPathProvider()
        val currentTitle = currentAppTitleProvider()
        val base = MiniAppStorageManager.resolveIdentity(context, currentPath, currentTitle)
        return if (!overrideAppId.isNullOrBlank()) {
            base.copy(storageId = MiniAppStorageManager.sanitizeStorageId(overrideAppId))
        } else {
            base
        }
    }

    @JavascriptInterface
    fun __storageLoadAll(appId: String): String {
        return try {
            MiniAppStorageManager.loadLocalStorageJson(context, MiniAppStorageManager.sanitizeStorageId(appId))
        } catch (e: Exception) {
            Log.w(TAG, "__storageLoadAll error", e)
            "{}"
        }
    }

    @JavascriptInterface
    fun __storageSet(appId: String, key: String, value: String): Boolean {
        return try {
            val identity = resolveStorageIdentity(appId)
            MiniAppStorageManager.setItem(context, identity, key, value)
            true
        } catch (e: Exception) {
            Log.w(TAG, "__storageSet error", e)
            false
        }
    }

    @JavascriptInterface
    fun __storageRemove(appId: String, key: String): Boolean {
        return try {
            MiniAppStorageManager.removeItem(context, MiniAppStorageManager.sanitizeStorageId(appId), key)
        } catch (e: Exception) {
            Log.w(TAG, "__storageRemove error", e)
            false
        }
    }

    @JavascriptInterface
    fun __storageClear(appId: String): Boolean {
        return try {
            val identity = resolveStorageIdentity(appId)
            MiniAppStorageManager.clearAppData(context, identity.storageId, identity.displayName, identity.folderName)
        } catch (e: Exception) {
            Log.w(TAG, "__storageClear error", e)
            false
        }
    }

    @JavascriptInterface
    fun __idbRegister(appId: String, rawName: String, scopedName: String) {
        try {
            val identity = resolveStorageIdentity(appId)
            MiniAppStorageManager.registerIdb(context, identity, rawName, scopedName)
        } catch (e: Exception) {
            Log.w(TAG, "__idbRegister error", e)
        }
    }

    @JavascriptInterface
    fun __idbUnregister(appId: String, rawName: String) {
        try {
            MiniAppStorageManager.unregisterIdb(context, MiniAppStorageManager.sanitizeStorageId(appId), rawName)
        } catch (e: Exception) {
            Log.w(TAG, "__idbUnregister error", e)
        }
    }

    @JavascriptInterface
    fun __idbReportSize(appId: String, rawName: String, sizeBytes: Long) {
        try {
            val identity = resolveStorageIdentity(appId)
            MiniAppStorageManager.reportIdbSize(context, identity, rawName, sizeBytes)
        } catch (e: Exception) {
            Log.w(TAG, "__idbReportSize error", e)
        }
    }

    @JavascriptInterface
    fun __idbAckDeletes(appId: String) {
        try {
            MiniAppStorageManager.ackPendingIdbDeletes(context, MiniAppStorageManager.sanitizeStorageId(appId))
        } catch (e: Exception) {
            Log.w(TAG, "__idbAckDeletes error", e)
        }
    }

    // Public Native Storage API for MiniApps (window.Android.storageGet / storageSet / etc.)
    @JavascriptInterface
    fun storageGet(key: String): String {
        val identity = resolveStorageIdentity()
        return MiniAppStorageManager.getItem(context, identity.storageId, key) ?: ""
    }

    @JavascriptInterface
    fun storageSet(key: String, value: String): Boolean {
        return try {
            val identity = resolveStorageIdentity()
            MiniAppStorageManager.setItem(context, identity, key, value)
            true
        } catch (e: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun storageRemove(key: String): Boolean {
        val identity = resolveStorageIdentity()
        return MiniAppStorageManager.removeItem(context, identity.storageId, key)
    }

    @JavascriptInterface
    fun storageClear(): Boolean {
        val identity = resolveStorageIdentity()
        return MiniAppStorageManager.clearAppData(context, identity.storageId, identity.displayName, identity.folderName)
    }

    @JavascriptInterface
    fun storageGetAll(): String {
        val identity = resolveStorageIdentity()
        return MiniAppStorageManager.loadLocalStorageJson(context, identity.storageId)
    }

    @JavascriptInterface
    fun getAppStorageInfo(): String {
        return try {
            val identity = resolveStorageIdentity()
            val keys = MiniAppStorageManager.getStorageKeys(context, identity.storageId)
            val totalLsBytes = keys.sumOf { it.sizeBytes }
            JSONObject().apply {
                put("storageId", identity.storageId)
                put("folderName", identity.folderName)
                put("localStorageKeyCount", keys.size)
                put("localStorageBytes", totalLsBytes)
            }.toString()
        } catch (e: Exception) {
            "{}"
        }
    }

    // =========================================================================
    // 11. NATIVE CORS-FREE FETCH & PICTURE-IN-PICTURE
    // =========================================================================

    @JavascriptInterface
    fun fetchNative(url: String, optionsJson: String?, callbackName: String?) {
        coroutineScope.launch(Dispatchers.IO) {
            val out = JSONObject()
            try {
                val opts = if (!optionsJson.isNullOrBlank()) {
                    try { JSONObject(optionsJson) } catch (_: Exception) { JSONObject() }
                } else {
                    JSONObject()
                }
                val method = opts.optString("method", "GET").uppercase(java.util.Locale.US).ifBlank { "GET" }
                val rawTimeoutMs = opts.optLong("timeoutMs", 0L)
                val timeoutMs = if (rawTimeoutMs > 0L) rawTimeoutMs.coerceIn(500L, 120_000L) else 0L
                val bodyStr = if (opts.has("body") && !opts.isNull("body")) opts.optString("body", "") else null
                val headersObj = opts.optJSONObject("headers")
                val contentType = headersObj?.optString("Content-Type")?.takeIf { it.isNotBlank() }
                    ?: headersObj?.optString("content-type")?.takeIf { it.isNotBlank() }
                    ?: "application/json; charset=utf-8"

                val reqBuilder = Request.Builder().url(url)
                if (headersObj != null) {
                    val keys = headersObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        reqBuilder.header(k, headersObj.optString(k, ""))
                    }
                }

                val reqBody = when (method) {
                    "GET", "HEAD" -> null
                    else -> (bodyStr ?: "").toRequestBody(contentType.toMediaTypeOrNull())
                }
                reqBuilder.method(method, reqBody)

                val client = if (timeoutMs > 0L) {
                    sharedHttpClient.newBuilder()
                        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .build()
                } else {
                    sharedHttpClient
                }

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val respHeaders = JSONObject()
                    for (i in 0 until resp.headers.size) {
                        respHeaders.put(resp.headers.name(i).lowercase(java.util.Locale.US), resp.headers.value(i))
                    }
                    val maxBodyBytes = 16L * 1024L * 1024L // 16 MB safety guard
                    val respText = resp.body?.let { body ->
                        val src = body.source()
                        src.request(maxBodyBytes + 1L)
                        val buf = src.buffer
                        val capped = buf.size > maxBodyBytes
                        val readLen = minOf(buf.size, maxBodyBytes)
                        val text = buf.clone().readString(readLen, Charsets.UTF_8)
                        if (capped) out.put("truncated", true)
                        text
                    } ?: ""
                    out.put("ok", resp.isSuccessful)
                    out.put("status", resp.code)
                    out.put("statusText", resp.message)
                    out.put("url", resp.request.url.toString())
                    out.put("headers", respHeaders)
                    out.put("text", respText)
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchNative failed for $url", e)
                out.put("ok", false)
                out.put("status", 0)
                out.put("statusText", "")
                out.put("text", "")
                out.put("error", e.message ?: "Request failed")
            }

            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, out.toString())
            }
        }
    }

    @JavascriptInterface
    fun enterPiP(): Boolean {
        return enterPiP(16, 9)
    }

    @JavascriptInterface
    fun enterPiP(aspectW: Int, aspectH: Int): Boolean {
        var entered = false
        val task = Runnable { entered = onEnterPip(aspectW, aspectH) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                task.run()
                latch.countDown()
            }
            try { latch.await(1500, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        }
        return entered
    }

    @JavascriptInterface
    fun setAutoPiP(enabled: Boolean) {
        mainHandler.post { onSetAutoPip(enabled) }
    }

    @JavascriptInterface
    fun isInPiP(): Boolean {
        return isInPipProvider()
    }

    @JavascriptInterface
    fun closeApp() {
        mainHandler.post { onCloseApp() }
    }

    // =========================================================================
    // 12. ZERO-UI WEBVIEW SLOT, MULTI-TAB, USERSCRIPT & MEDIA SNIFFER BRIDGE
    // =========================================================================

    private fun browserCtrl(): SnifferBrowserController? {
        if (isHeadlessMode) return null
        return browserControllerProvider()
    }

    @JavascriptInterface
    fun browserSetViewport(topDp: Double, bottomDp: Double, visible: Boolean): Boolean {
        return browserCtrl()?.setViewport(topDp, bottomDp, visible) ?: false
    }

    @JavascriptInterface
    fun browserCreateTab(): String {
        return browserCtrl()?.createTab(null, null) ?: ""
    }

    @JavascriptInterface
    fun browserCreateTab(url: String?): String {
        return browserCtrl()?.createTab(url, null) ?: ""
    }

    @JavascriptInterface
    fun browserCreateTab(url: String?, optionsJson: String?): String {
        return browserCtrl()?.createTab(url, optionsJson) ?: ""
    }

    @JavascriptInterface
    fun browserSwitchTab(tabId: String): Boolean {
        return browserCtrl()?.switchTab(tabId) ?: false
    }

    @JavascriptInterface
    fun browserCloseTab(tabId: String): Boolean {
        return browserCtrl()?.closeTab(tabId) ?: false
    }

    @JavascriptInterface
    fun browserCloseAllTabs(): Boolean {
        return browserCtrl()?.closeAllTabs() ?: false
    }

    @JavascriptInterface
    fun browserGetTabs(): String {
        return browserCtrl()?.getTabsJson() ?: "[]"
    }

    @JavascriptInterface
    fun browserNavigate(url: String): Boolean {
        return browserCtrl()?.navigate(url, null, null) ?: false
    }

    @JavascriptInterface
    fun browserNavigate(url: String, headersJson: String?): Boolean {
        return browserCtrl()?.navigate(url, headersJson, null) ?: false
    }

    @JavascriptInterface
    fun browserNavigate(url: String, headersJson: String?, tabId: String?): Boolean {
        return browserCtrl()?.navigate(url, headersJson, tabId) ?: false
    }

    @JavascriptInterface
    fun browserGoBack(): Boolean {
        return browserCtrl()?.goBack(null) ?: false
    }

    @JavascriptInterface
    fun browserGoBack(tabId: String?): Boolean {
        return browserCtrl()?.goBack(tabId) ?: false
    }

    @JavascriptInterface
    fun browserGoForward(): Boolean {
        return browserCtrl()?.goForward(null) ?: false
    }

    @JavascriptInterface
    fun browserGoForward(tabId: String?): Boolean {
        return browserCtrl()?.goForward(tabId) ?: false
    }

    @JavascriptInterface
    fun browserReloadOrStop(): Boolean {
        return browserCtrl()?.reloadOrStop(null) ?: false
    }

    @JavascriptInterface
    fun browserReloadOrStop(tabId: String?): Boolean {
        return browserCtrl()?.reloadOrStop(tabId) ?: false
    }

    @JavascriptInterface
    fun browserSetUserAgent(): Boolean {
        return browserCtrl()?.setUserAgent(null, null) ?: false
    }

    @JavascriptInterface
    fun browserSetUserAgent(uaString: String?): Boolean {
        return browserCtrl()?.setUserAgent(uaString, null) ?: false
    }

    @JavascriptInterface
    fun browserSetUserAgent(uaString: String?, tabId: String?): Boolean {
        return browserCtrl()?.setUserAgent(uaString, tabId) ?: false
    }

    @JavascriptInterface
    fun browserSetTextZoom(percent: Int): Boolean {
        return browserCtrl()?.setTextZoom(percent) ?: false
    }

    @JavascriptInterface
    fun browserFindInPage(query: String): Boolean {
        return browserCtrl()?.findInPage(query) ?: false
    }

    @JavascriptInterface
    fun browserFindNext(forward: Boolean): Boolean {
        return browserCtrl()?.findNext(forward) ?: false
    }

    @JavascriptInterface
    fun browserClearFind(): Boolean {
        return browserCtrl()?.clearFind() ?: false
    }

    @JavascriptInterface
    fun browserClearSiteData(): Boolean {
        return browserCtrl()?.clearSiteData() ?: false
    }

    @JavascriptInterface
    fun browserClearCache(): Boolean {
        return browserCtrl()?.clearCache() ?: false
    }

    @JavascriptInterface
    fun browserClearCookies(): Boolean {
        return browserCtrl()?.clearCookies() ?: false
    }

    @JavascriptInterface
    fun browserSetSnifferEnabled(enabled: Boolean): Boolean {
        return browserCtrl()?.setSnifferEnabled(enabled) ?: false
    }

    @JavascriptInterface
    fun browserSetAdBlockEnabled(enabled: Boolean): Boolean {
        return browserCtrl()?.setAdBlockEnabled(enabled) ?: false
    }

    @JavascriptInterface
    fun browserSetPopupBlockEnabled(enabled: Boolean): Boolean {
        return browserCtrl()?.setPopupBlockEnabled(enabled) ?: false
    }

    @JavascriptInterface
    fun browserSetAdBlockConfig(configJson: String?): Boolean {
        return browserCtrl()?.setAdBlockConfig(configJson) ?: false
    }

    @JavascriptInterface
    fun browserSetAdBlockFilterFiles(pathsJson: String?): Boolean {
        return browserCtrl()?.setAdBlockFilterFiles(pathsJson) ?: false
    }

    @JavascriptInterface
    fun browserUpdateAdBlockLists(urlsJson: String?, callbackName: String?) {
        val ctrl = browserCtrl()
        if (ctrl == null) {
            if (!callbackName.isNullOrBlank()) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("hostCount", 0)
                    put("filesUpdated", 0)
                    put("error", "Browser slot unavailable")
                }.toString()
                dispatchToJs(callbackName, err)
            }
            return
        }
        ctrl.updateAdBlockLists(urlsJson) { resultJson ->
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun browserUpdateAdBlockListsAsync(urlsJson: String?, callbackName: String?) {
        browserUpdateAdBlockLists(urlsJson, callbackName)
    }

    @JavascriptInterface
    fun browserSetUserscripts(scriptsJson: String?): Boolean {
        return browserCtrl()?.setUserscripts(scriptsJson) ?: false
    }

    @JavascriptInterface
    fun browserEvalJs(code: String) {
        browserEvalJs(code, null, null)
    }

    @JavascriptInterface
    fun browserEvalJs(code: String, tabId: String?) {
        browserEvalJs(code, tabId, null)
    }

    @JavascriptInterface
    fun browserEvalJs(code: String, tabId: String?, callbackName: String?) {
        val ctrl = browserCtrl()
        if (ctrl == null) {
            if (!callbackName.isNullOrBlank()) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("tabId", tabId.orEmpty())
                    put("result", JSONObject.NULL)
                    put("error", "Browser slot unavailable")
                }.toString()
                dispatchToJs(callbackName, err)
            }
            return
        }
        ctrl.evalJs(code, tabId) { resultJson ->
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun getSniffedMedia(): String {
        return browserCtrl()?.getSniffedMediaJson() ?: "[]"
    }

    @JavascriptInterface
    fun clearSniffedMedia(): Boolean {
        return browserCtrl()?.clearSniffedMedia() ?: false
    }

    @JavascriptInterface
    fun getCookies(url: String): String {
        if (!isLocalBridgeOrigin()) return ""
        return MediaSnifferEngine.getCookieForUrl(url)
    }

    // --- Isolated Native Video Player (Media3 ExoPlayer) Plugin Delegators ---

    @JavascriptInterface
    fun playVideo(url: String): Boolean = playVideo(url, null, null, null)

    @JavascriptInterface
    fun playVideo(url: String, titleOrOptionsJson: String?): Boolean {
        val request = VideoPlayerRequest.fromOptionsJson(url, titleOrOptionsJson) ?: return false
        return ExoPlayerActivity.launch(context, request)
    }

    @JavascriptInterface
    fun playVideo(url: String, title: String?, subtitleUrl: String?): Boolean {
        return playVideo(url, title, subtitleUrl, null)
    }

    @JavascriptInterface
    fun playVideo(url: String, title: String?, subtitleUrl: String?, headersJson: String?): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return false
        val request = VideoPlayerRequest(
            url = cleanUrl,
            title = title?.trim().orEmpty(),
            subtitleUrl = subtitleUrl?.trim()?.takeIf { it.isNotEmpty() },
            headers = VideoPlayerRequest.parseHeadersJson(headersJson)
        )
        return ExoPlayerActivity.launch(context, request)
    }

    // --- Isolated Inline / Underlay Media3 ExoPlayer Delegators ---

    private fun inlinePlayer(): InlineExoPlayerController? = inlinePlayerControllerProvider()

    @JavascriptInterface
    fun inlinePlayerStart(url: String): Boolean {
        return inlinePlayer()?.start(url, null) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerStart(url: String, optionsJson: String?): Boolean {
        return inlinePlayer()?.start(url, optionsJson) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerPlay(): Boolean {
        return inlinePlayer()?.play() ?: false
    }

    @JavascriptInterface
    fun inlinePlayerPause(): Boolean {
        return inlinePlayer()?.pause() ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSeek(ms: Long): Boolean {
        return inlinePlayer()?.seekTo(ms) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetSpeed(speed: Float): Boolean {
        return inlinePlayer()?.setSpeed(speed) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetVolume(volume: Float): Boolean {
        return inlinePlayer()?.setVolume(volume) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetMuted(muted: Boolean): Boolean {
        return inlinePlayer()?.setMuted(muted) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetResizeMode(mode: String?): Boolean {
        return inlinePlayer()?.setResizeMode(mode) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetBounds(x: Double, y: Double, width: Double, height: Double): Boolean {
        return inlinePlayer()?.setBounds(x, y, width, height) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetSubtitle(subtitleUrl: String?): Boolean {
        return inlinePlayer()?.setSubtitle(subtitleUrl, null) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetSubtitle(subtitleUrl: String?, language: String?): Boolean {
        return inlinePlayer()?.setSubtitle(subtitleUrl, language) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerGetTracks(): String {
        return inlinePlayer()?.getTracksJson() ?: """{"audio":[],"subtitles":[]}"""
    }

    @JavascriptInterface
    fun inlinePlayerSelectTrack(trackType: String, groupIndex: Int, trackIndex: Int): Boolean {
        return inlinePlayer()?.selectTrack(trackType, groupIndex, trackIndex) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerGetState(): String {
        return inlinePlayer()?.getStateJson() ?: """{"active":false}"""
    }

    @JavascriptInterface
    fun inlinePlayerStop(): Boolean {
        return inlinePlayer()?.stop() ?: false
    }

    @JavascriptInterface
    fun inlinePlayerBufferRange(optionsJson: String?) {
        inlinePlayerBufferRange(optionsJson, null)
    }

    @JavascriptInterface
    fun inlinePlayerBufferRange(optionsJson: String?, callbackName: String?) {
        val ctrl = inlinePlayer()
        if (ctrl == null) {
            if (!callbackName.isNullOrBlank()) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("error", "Inline player controller unavailable")
                }.toString()
                dispatchToJs(callbackName, err)
            }
            return
        }
        ctrl.bufferRange(optionsJson) { resultJson ->
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun inlinePlayerCancelBuffer(): Boolean {
        return inlinePlayer()?.cancelBuffer() ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetAudioPreset(preset: String?): Boolean {
        return inlinePlayer()?.setAudioPreset(preset) ?: false
    }

    @JavascriptInterface
    fun inlinePlayerSetAudioDsp(configJson: String?): Boolean {
        return inlinePlayer()?.setAudioDsp(configJson) ?: false
    }

    // --- Native Fullscreen & Screen Orientation Controls ---

    @JavascriptInterface
    fun isFullscreen(): Boolean {
        return isFullscreenProvider()
    }

    @JavascriptInterface
    fun setFullscreen(enabled: Boolean): Boolean {
        mainHandler.post { onSetFullscreen(enabled) }
        return true
    }

    @JavascriptInterface
    fun setOrientation(mode: String): Boolean {
        mainHandler.post { onSetOrientation(mode) }
        return true
    }

    // --- Native System Volume & Window Brightness ---

    @JavascriptInterface
    fun getSystemVolume(): Double {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 1.0
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            cur.toDouble() / max.toDouble()
        } catch (_: Exception) {
            1.0
        }
    }

    @JavascriptInterface
    fun setSystemVolume(level: Double): Boolean {
        if (!level.isFinite()) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val clamped = level.coerceIn(0.0, 1.0)
            val idx = Math.round(clamped * max).toInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun getScreenBrightness(): Double {
        val winBri = screenBrightnessProvider()
        if (winBri >= 0f) return winBri.toDouble().coerceIn(0.0, 1.0)
        return try {
            val sys = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            (sys / 255.0).coerceIn(0.0, 1.0)
        } catch (_: Exception) {
            0.5
        }
    }

    @JavascriptInterface
    fun setScreenBrightness(level: Double): Boolean {
        if (!level.isFinite()) return false
        val target = if (level < 0.0) -1f else level.coerceIn(0.01, 1.0).toFloat()
        mainHandler.post { onSetScreenBrightness(target) }
        return true
    }

    // --- Keep Screen On, Biometric/Device Lock, TTS & Torch ---

    @JavascriptInterface
    fun setKeepScreenOn(enabled: Boolean): Boolean {
        if (isHeadlessMode) return false
        mainHandler.post { onSetKeepScreenOn(enabled) }
        return true
    }

    @JavascriptInterface
    fun isDeviceAuthAvailable(): Boolean {
        if (isHeadlessMode) return false
        return isDeviceAuthAvailableProvider()
    }

    @JavascriptInterface
    fun authenticateDevice(callbackName: String?) {
        authenticateDevice("", "", callbackName)
    }

    @JavascriptInterface
    fun authenticateDevice(title: String?, subtitle: String?, callbackName: String?) {
        val emitResult: (Boolean, String, String) -> Unit = { ok, method, err ->
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, DeviceAuthHelper.buildAuthResultJson(ok, method, err))
            }
        }
        if (isHeadlessMode) {
            emitResult(false, "none", "Unavailable in headless mode")
            return
        }
        mainHandler.post {
            onAuthenticateDevice(title.orEmpty(), subtitle.orEmpty(), emitResult)
        }
    }

    @JavascriptInterface
    fun isTtsAvailable(): Boolean = ttsHelper.isTtsAvailable()

    @JavascriptInterface
    fun speak(text: String): Boolean = ttsHelper.speak(text, null, 1.0f)

    @JavascriptInterface
    fun speak(text: String, lang: String?): Boolean = ttsHelper.speak(text, lang, 1.0f)

    @JavascriptInterface
    fun speak(text: String, lang: String?, rate: Double): Boolean {
        val safeRate = if (rate.isFinite()) rate.toFloat() else 1.0f
        return ttsHelper.speak(text, lang, safeRate)
    }

    @JavascriptInterface
    fun stopSpeaking(): Boolean = ttsHelper.stopSpeaking()

    @JavascriptInterface
    fun hasTorch(): Boolean = torchHelper.hasTorch()

    @JavascriptInterface
    fun setTorch(enabled: Boolean): Boolean = torchHelper.setTorch(enabled)

    // --- Set Wallpaper & Lightweight Device Sensors ---

    @JavascriptInterface
    fun setWallpaper(filePath: String): Boolean = setWallpaper(filePath, "both")

    @JavascriptInterface
    fun setWallpaper(filePath: String, target: String?): Boolean {
        return WallpaperHelper.setWallpaper(
            context = context,
            rawPath = filePath,
            target = target,
            appDir = resolveCurrentAppDir()
        )
    }

    @JavascriptInterface
    fun startSensor(type: String, callbackName: String?): Boolean {
        if (isHeadlessMode) return false
        return sensorHelper.startSensor(type, callbackName)
    }

    @JavascriptInterface
    fun stopSensor(type: String): Boolean {
        return sensorHelper.stopSensor(type)
    }

    @JavascriptInterface
    fun stopAllSensors(): Boolean {
        return sensorHelper.stopAllSensors()
    }

    // --- Persistent Offline Video Cache (Media3 SimpleCache) Delegators ---

    @JavascriptInterface
    fun videoCacheResolveKey(url: String): String {
        return VideoOfflineCacheManager.resolveCacheKey(null, url)
    }

    @JavascriptInterface
    fun videoCacheList(callbackName: String?) {
        coroutineScope.launch(Dispatchers.IO) {
            val resultJson = VideoOfflineCacheManager.listCachedVideosJson(context)
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun videoCacheInfo(cacheKey: String, callbackName: String?) {
        coroutineScope.launch(Dispatchers.IO) {
            val resultJson = VideoOfflineCacheManager.getCacheInfoJson(context, cacheKey)
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun videoCacheDelete(cacheKey: String, callbackName: String?) {
        coroutineScope.launch(Dispatchers.IO) {
            val resultJson = VideoOfflineCacheManager.deleteCache(context, cacheKey)
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun videoCacheClearAll(callbackName: String?) {
        coroutineScope.launch(Dispatchers.IO) {
            val resultJson = VideoOfflineCacheManager.clearAllCache(context)
            if (!callbackName.isNullOrBlank()) {
                dispatchToJs(callbackName, resultJson)
            }
        }
    }

    // --- Isolated Native Android DownloadManager Plugin Delegators ---

    @JavascriptInterface
    fun downloadFile(url: String): String {
        return NativeDownloadHelper.enqueueDownload(context, url, null, null)
    }

    @JavascriptInterface
    fun downloadFile(url: String, fileName: String?): String {
        return NativeDownloadHelper.enqueueDownload(context, url, fileName, null)
    }

    @JavascriptInterface
    fun downloadFile(url: String, fileName: String?, headersJson: String?): String {
        return NativeDownloadHelper.enqueueDownload(context, url, fileName, headersJson)
    }

    @JavascriptInterface
    fun getDownloadStatus(downloadId: Long): String {
        return NativeDownloadHelper.getDownloadStatusJson(context, downloadId)
    }

    @JavascriptInterface
    fun cancelDownload(downloadId: Long): Boolean {
        return NativeDownloadHelper.cancelDownload(context, downloadId)
    }

    // --- Opt-in Headless Resumable HTTP Range Download Delegators ---

    @JavascriptInterface
    fun startResumableDownload(url: String): String {
        return ResumableDownloadManager.startDownload(context, url, null, null)
    }

    @JavascriptInterface
    fun startResumableDownload(url: String, fileName: String?): String {
        return ResumableDownloadManager.startDownload(context, url, fileName, null)
    }

    @JavascriptInterface
    fun startResumableDownload(url: String, fileName: String?, headersJson: String?): String {
        return ResumableDownloadManager.startDownload(context, url, fileName, headersJson)
    }

    @JavascriptInterface
    fun pauseDownload(id: String): Boolean {
        return ResumableDownloadManager.pauseDownload(context, id)
    }

    @JavascriptInterface
    fun resumeDownload(id: String): Boolean {
        return ResumableDownloadManager.resumeDownload(context, id)
    }

    @JavascriptInterface
    fun cancelResumableDownload(id: String): Boolean {
        return ResumableDownloadManager.cancelDownload(context, id)
    }

    @JavascriptInterface
    fun getResumableDownloadStatus(id: String): String {
        return ResumableDownloadManager.getStatusJson(context, id)
    }

    @JavascriptInterface
    fun listResumableDownloads(): String {
        return ResumableDownloadManager.listDownloadsJson(context)
    }

    // --- Isolated Embedded TorrServer (libtorrserver.so) Plugin Delegators ---

    @JavascriptInterface
    fun isTorrServerAvailable(): Boolean {
        if (!isLocalBridgeOrigin()) return false
        return TorrServerManager.isBinaryAvailable(context)
    }

    @JavascriptInterface
    fun torrServerGetBaseUrl(): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.PLUGINS)) return ""
        return TorrServerManager.getBaseUrl()
    }

    @JavascriptInterface
    fun torrServerGetStreamUrl(magnetOrHash: String, fileIndex: Int, fileName: String?): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.PLUGINS)) return ""
        val ownerId = resolveStorageIdentity().storageId
        return TorrServerManager.buildStreamUrl(
            magnetOrHash = magnetOrHash,
            fileIndex = fileIndex,
            fileName = fileName,
            context = context,
            ownerStorageId = ownerId
        )
    }

    @JavascriptInterface
    fun torrServerStart(optionsJson: String?, callbackName: String?) {
        val clientKey = "webapp_${System.identityHashCode(context)}"
        checkBridgePermissionAsync(BridgePermissionGroup.PLUGINS) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Plugins permission denied."))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val resultJson = TorrServerManager.start(context, optionsJson, clientKey = clientKey)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, resultJson)
                }
            }
        }
    }

    @JavascriptInterface
    fun torrServerConfigure(settingsJson: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.PLUGINS) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Plugins permission denied."))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val resultJson = TorrServerManager.configure(context, settingsJson)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, resultJson)
                }
            }
        }
    }

    @JavascriptInterface
    fun torrServerStatus(callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.PLUGINS) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Plugins permission denied."))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val resultJson = TorrServerManager.getStatusJson(context)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, resultJson)
                }
            }
        }
    }

    @JavascriptInterface
    fun torrServerClearCache(hashOrNull: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.PLUGINS) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Plugins permission denied."))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val resultJson = TorrServerManager.clearCache(context, hashOrNull)
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, resultJson)
                }
            }
        }
    }

    @JavascriptInterface
    fun torrServerStop(): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.PLUGINS)) return false
        return TorrServerManager.stop()
    }

    // --- Installed Apps Metadata, Cached Icons & Launch Helpers (APPS Permission Group) ---

    @JavascriptInterface
    fun getInstalledApps(optionsJson: String?, callbackName: String?) {
        checkBridgePermissionAsync(BridgePermissionGroup.APPS) { allowed, denyReason ->
            if (!allowed) {
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, deniedJson(denyReason ?: "Installed Apps permission denied."))
                }
                return@checkBridgePermissionAsync
            }
            coroutineScope.launch(Dispatchers.IO) {
                val resultJson = try {
                    NativeAppsBridge.getInstalledAppsJson(context, optionsJson)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed listing installed apps", e)
                    "[]"
                }
                if (!callbackName.isNullOrBlank()) {
                    dispatchToJs(callbackName, resultJson)
                }
            }
        }
    }

    @JavascriptInterface
    fun getAppIconUrl(packageName: String?): String {
        return getAppIconUrl(packageName, NativeAppsBridge.DEFAULT_ICON_SIZE)
    }

    @JavascriptInterface
    fun getAppIconUrl(packageName: String?, sizePx: Int): String {
        if (!checkBridgePermissionSync(BridgePermissionGroup.APPS)) return ""
        return NativeAppsBridge.buildIconUrl(packageName, sizePx)
    }

    @JavascriptInterface
    fun openApp(packageName: String?): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.APPS)) return false
        return NativeAppsBridge.openApp(context, packageName)
    }

    @JavascriptInterface
    fun openAppSettings(packageName: String?): Boolean {
        if (!checkBridgePermissionSync(BridgePermissionGroup.APPS)) return false
        return NativeAppsBridge.openAppSettings(context, packageName)
    }

    // --- Built-in YouTube IFrame Embed Helper (avoids Error 153 on file:// MiniApps) ---

    @JavascriptInterface
    fun getYouTubeEmbedUrl(videoIdOrUrl: String): String {
        return getYouTubeEmbedUrl(videoIdOrUrl, null)
    }

    @JavascriptInterface
    fun getYouTubeEmbedUrl(videoIdOrUrl: String, optionsJson: String?): String {
        val vid = extractYouTubeVideoId(videoIdOrUrl) ?: return ""
        val opts = try {
            val clean = optionsJson?.trim().orEmpty()
            if (clean.isNotEmpty()) JSONObject(clean) else null
        } catch (_: Exception) {
            null
        }
        val sb = StringBuilder("https://appassets.androidplatform.net/__embed__/youtube?v=").append(vid)
        if (opts != null) {
            if (opts.optBoolean("autoplay", false)) sb.append("&autoplay=1")
            if (opts.optBoolean("mute", false)) sb.append("&mute=1")
            if (opts.has("controls") && !opts.optBoolean("controls", true)) sb.append("&controls=0")
            if (opts.optBoolean("rel", false)) sb.append("&rel=1")
            if (opts.has("nocookie") && !opts.optBoolean("nocookie", true)) sb.append("&nocookie=0")
            val start = opts.optInt("start", 0)
            if (start > 0) sb.append("&start=").append(start)
        }
        return sb.toString()
    }

    private fun extractYouTubeVideoId(raw: String): String? {
        val trimmed = raw.trim()
        if (YT_ID_REGEX.matches(trimmed)) return trimmed
        for (p in YT_URL_PATTERNS) {
            val match = p.find(trimmed)
            if (match != null) return match.groupValues.getOrNull(1)
        }
        return null
    }

    fun dispatchToJs(callbackName: String?, resultJson: String) {
        val wv = webViewProvider() ?: return
        val escapedJson = JSONObject.quote(resultJson)
        val escapedCb = JSONObject.quote(callbackName.orEmpty())

        val script = """
            (function() {
                var rawResult = $escapedJson;
                var cbName = $escapedCb;
                var parsed = null;
                try { parsed = JSON.parse(rawResult); } catch(e) { parsed = rawResult; }
                if (cbName) {
                    var target = window[cbName];
                    if (typeof target === 'function') {
                        target(parsed);
                    } else if (typeof target === 'object' && target !== null && typeof target.resolve === 'function') {
                        target.resolve(parsed);
                    }
                }
                window.dispatchEvent(new CustomEvent('miniapp_output', {
                    detail: { callback: cbName, result: parsed }
                }));
            })();
        """.trimIndent()

        mainHandler.post {
            if (webViewProvider() !== wv) return@post
            try {
                wv.evaluateJavascript(script, null)
            } catch (e: Exception) {
                Log.w(TAG, "Skipped evaluateJavascript on detached WebView", e)
            }
        }
    }

    private fun dispatchTermuxDaemonEvent(rawLine: String) {
        if (isHeadlessMode) return
        val wv = webViewProvider() ?: return
        if (LiveMiniAppHostRegistry.getAnyLiveWebView() !== wv) return
        val escapedJson = JSONObject.quote(rawLine)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        val script = """
            (function() {
                var raw = $escapedJson;
                var detail = raw;
                try { detail = JSON.parse(raw); } catch (e) {}
                window.dispatchEvent(new CustomEvent('termux_daemon_event', {
                    detail: detail
                }));
            })();
        """.trimIndent()

        mainHandler.post {
            if (webViewProvider() !== wv) return@post
            if (LiveMiniAppHostRegistry.getAnyLiveWebView() !== wv) return@post
            val actualUrl = try {
                wv.url
            } catch (_: Exception) {
                null
            }
            if (!isLocalBridgeOrigin(actualUrl)) return@post
            val identity = resolvePermissionIdentity(actualUrl)
            val decision = BridgePermissionManager.getDecision(context, identity.storageId, BridgePermissionGroup.TERMUX)
            val trustDefault = BridgePermissionManager.isTrustLocalByDefault(context)
            if (BridgeSecurityPolicy.evaluatePermission(true, decision, trustDefault) != BridgeAccessResult.ALLOW) {
                return@post
            }
            try {
                wv.evaluateJavascript(script, null)
            } catch (e: Exception) {
                Log.w(TAG, "Skipped termux_daemon_event on detached WebView", e)
            }
        }
    }
}
