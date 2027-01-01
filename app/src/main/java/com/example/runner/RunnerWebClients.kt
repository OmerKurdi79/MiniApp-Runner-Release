package com.example.runner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgeSecurityPolicy
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppWebScripts
import com.example.bridge.NativeAppsBridge
import com.example.bridge.NativeMediaStoreBridge
import com.example.overlay.FloatingOverlayManager
import com.example.util.ExternalIntentHelper
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

/**
 * Factory for the MiniApp Runner's [WebChromeClient] and [WebViewClient],
 * extracted from [com.example.WebAppActivity] to keep lifecycle code focused and readable.
 */
object RunnerWebClients {
    private const val TAG = "RunnerWebClients"

    interface ChromeClientHost {
        val activity: Activity
        fun isInPipMode(): Boolean
        fun onProgressUpdate(progress: Int, visible: Boolean)
        fun onTitleUpdated(view: WebView?, title: String)
        fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback?)
        fun onHideCustomView()
        fun onShowFileChooser(
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: WebChromeClient.FileChooserParams?
        ): Boolean
        fun trackAndShowDialog(dialog: AlertDialog): AlertDialog
        fun onConsoleLog(
            level: ConsoleMessage.MessageLevel?,
            message: String?,
            sourceId: String?,
            lineNumber: Int
        ) {}
        fun checkOrRequestBridgePermission(
            view: WebView?,
            group: BridgePermissionGroup,
            onResult: (Boolean) -> Unit
        ) {
            onResult(false)
        }
    }

    interface ViewClientHost {
        val activity: Activity
        fun isInPipMode(): Boolean
        fun isActivityResumed(): Boolean
        fun getActiveVirtualMapping(): VirtualOriginHelper.VirtualOriginMapping?
        fun toRealAppUrl(url: String?): String
        fun updateMetadata(view: WebView?, realUrl: String)
        fun setLoadingVisible(visible: Boolean)
        fun updateNavButtons()
        fun consumePendingActionJson(): String
        fun getSharedText(): String
        fun getSharedSubject(): String
        fun buildLocalFileResponse(file: File, realFileUrl: String, rangeHeader: String?): WebResourceResponse?
        fun buildYouTubeEmbedResponse(uri: Uri): WebResourceResponse
        fun showCrashRecoveryUi(title: String = "MiniApp Suspended", subtitle: String = "Tap below to reload.")
        fun onWebViewProcessGone(view: WebView?, didCrash: Boolean)
        fun isBridgePermissionAllowedNoPrompt(group: BridgePermissionGroup): Boolean = false
        fun getNetworkPermissionDecision(): BridgePermissionDecision = BridgePermissionDecision.UNSET
    }

    fun createChromeClient(host: ChromeClientHost): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            host.onProgressUpdate(newProgress, !host.isInPipMode() && newProgress < 100)
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            super.onReceivedTitle(view, title)
            if (!title.isNullOrBlank()) {
                host.onTitleUpdated(view, title)
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) {
                callback?.onCustomViewHidden()
                return
            }
            host.onShowCustomView(view, callback)
        }

        override fun onHideCustomView() {
            host.onHideCustomView()
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            val req = request ?: return
            val act = host.activity
            if (act.isFinishing || act.isDestroyed || FloatingOverlayManager.isOwnedBy(act)) {
                runCatching { req.deny() }
                return
            }
            val requested = req.resources ?: emptyArray()
            if (requested.isEmpty()) {
                runCatching { req.deny() }
                return
            }
            val allowed = mutableListOf<String>()

            fun checkNext(index: Int) {
                if (index >= requested.size) {
                    try {
                        if (allowed.isNotEmpty()) req.grant(allowed.toTypedArray()) else req.deny()
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed settling WebView PermissionRequest", e)
                    }
                    return
                }
                val res = requested[index]
                val group = BridgeSecurityPolicy.mapWebPermissionResource(res)
                if (group == null) {
                    checkNext(index + 1)
                    return
                }
                host.checkOrRequestBridgePermission(null, group) { granted ->
                    if (granted) allowed.add(res)
                    checkNext(index + 1)
                }
            }
            checkNext(0)
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            val cb = callback ?: return
            val act = host.activity
            if (act.isFinishing || act.isDestroyed || FloatingOverlayManager.isOwnedBy(act)) {
                cb.invoke(origin, false, false)
                return
            }
            host.checkOrRequestBridgePermission(null, BridgePermissionGroup.LOCATION) { granted ->
                cb.invoke(origin, granted, false)
            }
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean = host.onShowFileChooser(filePathCallback, fileChooserParams)

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            Log.d(
                "MiniAppConsole",
                "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} (${consoleMessage?.lineNumber()})"
            )
            if (consoleMessage != null) {
                host.onConsoleLog(
                    level = consoleMessage.messageLevel(),
                    message = consoleMessage.message(),
                    sourceId = consoleMessage.sourceId(),
                    lineNumber = consoleMessage.lineNumber()
                )
            }
            return true
        }

        override fun onCloseWindow(window: WebView?) {
            val act = host.activity
            if (!act.isFinishing && !act.isDestroyed) {
                act.finishAndRemoveTask()
            }
        }

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            val act = host.activity
            if (act.isFinishing || act.isDestroyed || FloatingOverlayManager.isOwnedBy(act)) {
                result?.cancel()
                return true
            }
            val dialog = AlertDialog.Builder(act)
                .setTitle("MiniApp")
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result?.confirm() }
                .setOnCancelListener { result?.cancel() }
                .create()
            host.trackAndShowDialog(dialog)
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            val act = host.activity
            if (act.isFinishing || act.isDestroyed || FloatingOverlayManager.isOwnedBy(act)) {
                result?.cancel()
                return true
            }
            val dialog = AlertDialog.Builder(act)
                .setTitle("MiniApp Confirm")
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result?.confirm() }
                .setNegativeButton("Cancel") { _, _ -> result?.cancel() }
                .setOnCancelListener { result?.cancel() }
                .create()
            host.trackAndShowDialog(dialog)
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            val act = host.activity
            if (act.isFinishing || act.isDestroyed || FloatingOverlayManager.isOwnedBy(act)) {
                result?.cancel()
                return true
            }
            val input = EditText(act).apply { setText(defaultValue) }
            val dialog = AlertDialog.Builder(act)
                .setTitle("MiniApp Prompt")
                .setMessage(message)
                .setView(input)
                .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                .setNegativeButton("Cancel") { _, _ -> result?.cancel() }
                .setOnCancelListener { result?.cancel() }
                .create()
            host.trackAndShowDialog(dialog)
            return true
        }
    }

    fun createViewClient(host: ViewClientHost): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            val uri = request?.url ?: return super.shouldInterceptRequest(view, request)
            val urlStr = uri.toString()

            val networkDecision = host.getNetworkPermissionDecision()
            if (BridgeSecurityPolicy.shouldBlockExternalNetworkRequest(
                    scheme = uri.scheme,
                    host = uri.host,
                    networkDecision = networkDecision,
                    localVirtualHost = VirtualOriginHelper.VIRTUAL_HOST
                )
            ) {
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    403,
                    "Offline Mode",
                    mapOf("Cache-Control" to "no-store"),
                    ByteArrayInputStream("Blocked by MiniApp offline mode".toByteArray(Charsets.UTF_8))
                )
            }

            // Built-in YouTube IFrame embed wrapper on AndroidX's recognized HTTPS domain
            // Eliminates Error 153 / null-origin blocks for file:// MiniApps with zero IndexedDB migration!
            if (uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals(VirtualOriginHelper.YOUTUBE_EMBED_HOST, ignoreCase = true) &&
                uri.path == VirtualOriginHelper.YOUTUBE_EMBED_PATH
            ) {
                return host.buildYouTubeEmbedResponse(uri)
            }

            // Virtual HTTPS origin for local MiniApps & instant native thumbnails
            if (uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals(VirtualOriginHelper.VIRTUAL_HOST, ignoreCase = true)
            ) {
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
                    if (!host.isBridgePermissionAllowedNoPrompt(BridgePermissionGroup.MEDIA)) {
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Forbidden",
                            mapOf("Cache-Control" to "no-store"),
                            ByteArrayInputStream("Media Library permission required".toByteArray(Charsets.UTF_8))
                        )
                    }
                    return NativeMediaStoreBridge.handleThumbnailRequest(host.activity, uri)
                }

                if (uri.path == NativeAppsBridge.ICON_PATH) {
                    if (!host.isBridgePermissionAllowedNoPrompt(BridgePermissionGroup.APPS)) {
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Forbidden",
                            mapOf("Cache-Control" to "no-store"),
                            ByteArrayInputStream("Installed Apps permission required".toByteArray(Charsets.UTF_8))
                        )
                    }
                    return NativeAppsBridge.handleIconRequest(host.activity, uri)
                }

                if (uri.path == "/__media__") {
                    if (!host.isBridgePermissionAllowedNoPrompt(BridgePermissionGroup.MEDIA)) {
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Forbidden",
                            mapOf("Cache-Control" to "no-store"),
                            ByteArrayInputStream("Media Library permission required".toByteArray(Charsets.UTF_8))
                        )
                    }
                    val rawMediaPath = uri.getQueryParameter("path").orEmpty().trim()
                    val rawMediaUri = uri.getQueryParameter("uri").orEmpty().trim()
                    val rangeHeader = request.requestHeaders?.entries
                        ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                        ?.value
                    if (rawMediaPath.isNotBlank()) {
                        val mediaFile = File(Uri.decode(rawMediaPath.removePrefix("file://")))
                        if (mediaFile.exists() && mediaFile.isFile && mediaFile.canRead()) {
                            return host.buildLocalFileResponse(
                                file = mediaFile,
                                realFileUrl = "file://${mediaFile.absolutePath}",
                                rangeHeader = rangeHeader
                            )
                        }
                    }
                    if (rawMediaUri.startsWith("content://", ignoreCase = true)) {
                        try {
                            val cUri = Uri.parse(rawMediaUri)
                            val cr = host.activity.contentResolver
                            val mime = cr.getType(cUri) ?: "application/octet-stream"
                            val stream = cr.openInputStream(cUri)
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

                val mapping = host.getActiveVirtualMapping()
                val localFile = VirtualOriginHelper.resolveVirtualUriToLocalFile(
                    uri,
                    mapping?.rootDir,
                    mapping?.folderName.orEmpty()
                )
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

                // Reuse already-resolved localFile instead of calling toRealAppUrl() (avoids 2x redundant canonicalFile())
                val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
                val fragment = uri.encodedFragment?.let { "#$it" }.orEmpty()
                val realFileUrl = "file://${localFile.absolutePath}$query$fragment"
                return host.buildLocalFileResponse(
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
                        return host.buildLocalFileResponse(file = file, realFileUrl = urlStr, rangeHeader = null)
                    }
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (!url.isNullOrBlank()) {
                host.updateMetadata(view, host.toRealAppUrl(url))
            }
            host.setLoadingVisible(!host.isInPipMode())
            host.updateNavButtons()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (!url.isNullOrBlank()) {
                host.updateMetadata(view, host.toRealAppUrl(url))
            }
            host.setLoadingVisible(false)
            host.updateNavButtons()

            val helperScript = MiniAppWebScripts.buildInjectionScript(
                sharedText = host.getSharedText(),
                sharedSubject = host.getSharedSubject(),
                pendingActionJson = host.consumePendingActionJson(),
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
            val intent = ExternalIntentHelper.buildExternalIntent(uri.toString())
            if (intent == null) {
                Toast.makeText(host.activity, "Blocked unsafe $scheme link", Toast.LENGTH_SHORT).show()
                return true
            }
            return try {
                host.activity.startActivity(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "No handler for external URI scheme: $scheme", e)
                Toast.makeText(host.activity, "No app found to open $scheme link", Toast.LENGTH_SHORT).show()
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
                val act = host.activity
                act.runOnUiThread {
                    if (!act.isFinishing && !act.isDestroyed) {
                        host.showCrashRecoveryUi(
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
            Log.w(TAG, "onRenderProcessGone detected (didCrash=$didCrash, resumed=${host.isActivityResumed()}).")
            LiveMiniAppHostRegistry.unregister(view)
            val act = host.activity
            if (FloatingOverlayManager.isOwnedBy(act)) {
                act.runOnUiThread {
                    if (!act.isFinishing && !act.isDestroyed) {
                        FloatingOverlayManager.hide(notifyOwner = false)
                    }
                }
            }
            try {
                (view?.parent as? ViewGroup)?.removeView(view)
                view?.destroy()
            } catch (e: Exception) {
                Log.e(TAG, "Error disposing crashed webview", e)
            }
            host.onWebViewProcessGone(view, didCrash)
            return true
        }
    }
}
