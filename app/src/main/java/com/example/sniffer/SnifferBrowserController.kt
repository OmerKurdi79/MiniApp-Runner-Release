package com.example.sniffer

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.bridge.MiniAppWebScripts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Zero-UI Frameless WebView Slot + Persistent Multi-Tab + Userscript + Media Sniffer Engine.
 * All UI chrome lives in the host MiniApp; this controller manages positioned tab WebViews,
 * document_start/document_end userscripts, and passive media/download sniffing while keeping
 * the host MiniApp WebView completely alive underneath.
 */
class SnifferBrowserController(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val hostWebViewProvider: () -> WebView?,
    private val slotContainerProvider: () -> FrameLayout?,
    private val onViewportVisibilityChanged: (Boolean) -> Unit = {},
    private val onEnterCustomFullscreen: (View, WebChromeClient.CustomViewCallback?) -> Unit = { _, cb ->
        cb?.onCustomViewHidden()
    },
    private val onExitCustomFullscreen: () -> Unit = {},
    private val onShowFileChooser: (
        ValueCallback<Array<Uri>>?,
        WebChromeClient.FileChooserParams?
    ) -> Boolean = { callback, _ ->
        callback?.onReceiveValue(null)
        true
    },
    private val shouldKeepAliveInBackgroundProvider: () -> Boolean = { false }
) {
    companion object {
        private const val TAG = "SnifferBrowserCtrl"
        private const val MAX_SNIFFED_ITEMS = 150
        private const val MAX_PROBED_URLS = 2000
        private const val PROGRESS_DISPATCH_INTERVAL_MS = 120L
        private const val BLOCK_DISPATCH_INTERVAL_MS = 250L
        private const val NEW_TAB_BOUNCE_GUARD_MS = 4000L
        private const val MIN_TEXT_ZOOM = 70
        private const val MAX_TEXT_ZOOM = 200
        private const val MAIN_SYNC_TIMEOUT_MS = 2500L
    }

    private class BrowserTab(
        val id: String,
        val webView: WebView,
        @Volatile var url: String = "",
        @Volatile var title: String = "",
        @Volatile var isLoading: Boolean = false,
        @Volatile var progress: Int = 0,
        @Volatile var canGoBack: Boolean = false,
        @Volatile var canGoForward: Boolean = false,
        @Volatile var userAgent: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        @Volatile var openedFromTabId: String? = null,
        @Volatile var findActiveMatchOrdinal: Int = 0,
        @Volatile var findNumberOfMatches: Int = 0,
        val blockedAdsCount: AtomicInteger = AtomicInteger(0),
        val blockedPopupsCount: AtomicInteger = AtomicInteger(0),
        val scriptHandlers: MutableList<ScriptHandler> = mutableListOf()
    ) {
        fun toJson(isActive: Boolean): JSONObject {
            return JSONObject().apply {
                put("id", id)
                put("url", url)
                put("title", title)
                put("isActive", isActive)
                put("isLoading", isLoading)
                put("progress", progress)
                put("canGoBack", canGoBack)
                put("canGoForward", canGoForward)
                put("userAgent", userAgent)
                put("createdAt", createdAt)
                put("findActiveMatch", findActiveMatchOrdinal)
                put("findMatches", findNumberOfMatches)
                put("blockedAdsCount", blockedAdsCount.get())
                put("blockedPopupsCount", blockedPopupsCount.get())
            }
        }
    }

    private inner class BrowserTabWebView(context: Context) : WebView(context) {
        private var lastDispatchedVisibility: Int = View.VISIBLE

        fun wakeForBackgroundPlayback() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                }
                if (lastDispatchedVisibility != View.VISIBLE) {
                    lastDispatchedVisibility = View.VISIBLE
                    super.onWindowVisibilityChanged(View.VISIBLE)
                }
                onResume()
                resumeTimers()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to wake browser tab WebView", e)
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            val effectiveVisibility = if (visibility != View.VISIBLE && shouldKeepAliveInBackgroundProvider()) {
                View.VISIBLE
            } else {
                visibility
            }
            lastDispatchedVisibility = effectiveVisibility
            super.onWindowVisibilityChanged(effectiveVisibility)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabIdCounter = AtomicInteger(0)

    private val tabs = LinkedHashMap<String, BrowserTab>()
    @Volatile private var activeTabId: String? = null
    @Volatile private var viewportTopDp: Double = 0.0
    @Volatile private var viewportBottomDp: Double = 0.0
    @Volatile private var viewportVisible: Boolean = false
    @Volatile private var globalTextZoom: Int = 100
    @Volatile private var cachedCleanMobileUa: String = ""
    @Volatile var snifferEnabled: Boolean = true

    @Volatile private var registeredUserscripts: List<BrowserUserscript> = emptyList()

    private val adBlockEngine = BrowserAdBlockEngine()
    private val totalBlockedAdsCount = AtomicInteger(0)
    private val totalBlockedPopupsCount = AtomicInteger(0)
    private val blockDispatchPending = AtomicBoolean(false)
    @Volatile private var lastBlockDispatchAtMs = 0L

    private val sniffedById = LinkedHashMap<String, SniffedMediaItem>()
    private val probedUrls = ConcurrentHashMap.newKeySet<String>()
    private val itemsLock = Any()
    private var lastProgressDispatchAtMs = 0L

    init {
        // Lazily load bundled adblock_hosts.txt off the main thread once per process
        BrowserAdBlockEngine.ensureBundledHostsLoadedAsync(context, coroutineScope)
    }

    // =========================================================================
    // 1. FRAMELESS POSITIONED VIEWPORT SLOT
    // =========================================================================

    fun getActiveVisibleWebView(): WebView? {
        if (!viewportVisible) return null
        return activeTabId?.let { tabs[it]?.webView }
    }

    fun setViewport(topDp: Double, bottomDp: Double, visible: Boolean): Boolean {
        val safeTop = topDp.coerceAtLeast(0.0)
        val safeBottom = bottomDp.coerceAtLeast(0.0)
        return runOnMainSync(defaultValue = false) {
            viewportTopDp = safeTop
            viewportBottomDp = safeBottom
            viewportVisible = visible

            val container = slotContainerProvider()
            if (container != null) {
                val topPx = dpToPx(safeTop)
                val bottomPx = dpToPx(safeBottom)
                val existing = container.layoutParams as? FrameLayout.LayoutParams
                if (existing == null ||
                    existing.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                    existing.height != ViewGroup.LayoutParams.MATCH_PARENT ||
                    existing.topMargin != topPx ||
                    existing.bottomMargin != bottomPx
                ) {
                    val params = existing ?: FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    params.width = ViewGroup.LayoutParams.MATCH_PARENT
                    params.height = ViewGroup.LayoutParams.MATCH_PARENT
                    params.topMargin = topPx
                    params.bottomMargin = bottomPx
                    container.layoutParams = params
                }
                val targetVis = if (visible) View.VISIBLE else View.GONE
                if (container.visibility != targetVis) {
                    container.visibility = targetVis
                }
            }

            syncTabVisibilities()
            onViewportVisibilityChanged(visible)
            dispatchBrowserStateEvent()
            true
        }
    }

    fun isViewportVisible(): Boolean = viewportVisible

    // =========================================================================
    // 2. PERSISTENT MULTI-TAB ENGINE
    // =========================================================================

    fun createTab(url: String? = null, optionsJson: String? = null): String {
        val options = BrowserTabOptions.fromJson(optionsJson)
        return runOnMainSync(defaultValue = "") {
            val tab = createTabOnMain(
                initialUrl = url,
                options = options
            )
            tab?.id.orEmpty()
        }
    }

    fun switchTab(tabId: String): Boolean {
        val key = tabId.trim()
        if (key.isBlank()) return false
        return runOnMainSync(defaultValue = false) {
            val target = tabs[key] ?: return@runOnMainSync false
            activeTabId = target.id
            syncTabVisibilities()
            target.webView.bringToFront()
            dispatchBrowserStateEvent()
            true
        }
    }

    fun closeTab(tabId: String): Boolean {
        val key = tabId.trim()
        if (key.isBlank()) return false
        return runOnMainSync(defaultValue = false) {
            closeTabOnMain(key)
        }
    }

    fun closeAllTabs(): Boolean {
        return runOnMainSync(defaultValue = false) {
            val all = tabs.values.toList()
            tabs.clear()
            activeTabId = null
            for (tab in all) {
                destroyTabWebView(tab)
            }
            viewportVisible = false
            slotContainerProvider()?.visibility = View.GONE
            onViewportVisibilityChanged(false)
            dispatchBrowserStateEvent()
            true
        }
    }

    fun getTabsJson(): String {
        return runOnMainSync(defaultValue = "[]") {
            buildTabsJsonArray().toString()
        }
    }

    // =========================================================================
    // 3. NAVIGATION, TEXT ZOOM & NATIVE POWERS (ZERO UI)
    // =========================================================================

    fun navigate(url: String, headersJson: String? = null, tabId: String? = null): Boolean {
        val normalized = normalizeUserInputUrl(url)
        if (normalized.isBlank()) return false
        val headers = parseHeadersJson(headersJson)
        return runOnMainSync(defaultValue = false) {
            val target = resolveTargetTabOnMain(tabId)
                ?: createTabOnMain(initialUrl = null, options = BrowserTabOptions(activate = true))
                ?: return@runOnMainSync false
            target.url = normalized
            loadUrlOnTab(target, normalized, headers)
            dispatchBrowserStateEvent()
            true
        }
    }

    fun goBack(tabId: String? = null): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(tabId) ?: return@runOnMainSync false
            if (!tab.webView.canGoBack()) return@runOnMainSync false
            tab.webView.goBack()
            updateTabNavFlags(tab)
            dispatchBrowserStateEvent()
            true
        }
    }

    fun goForward(tabId: String? = null): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(tabId) ?: return@runOnMainSync false
            if (!tab.webView.canGoForward()) return@runOnMainSync false
            tab.webView.goForward()
            updateTabNavFlags(tab)
            dispatchBrowserStateEvent()
            true
        }
    }

    fun reloadOrStop(tabId: String? = null): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(tabId) ?: return@runOnMainSync false
            if (tab.isLoading) {
                tab.webView.stopLoading()
                tab.isLoading = false
                tab.progress = 0
            } else {
                tab.webView.reload()
            }
            dispatchBrowserStateEvent()
            true
        }
    }

    fun setUserAgent(uaString: String? = null, tabId: String? = null): Boolean {
        val trimmedUa = uaString?.trim().orEmpty()
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(tabId) ?: return@runOnMainSync false
            val resolved = trimmedUa.ifBlank { resolveCleanMobileUa(tab.webView) }
            applyWebViewViewportAndUaSettings(tab.webView, resolved, tab.webView.settings.textZoom)
            tab.userAgent = resolved
            dispatchBrowserStateEvent()
            true
        }
    }

    fun setTextZoom(percent: Int): Boolean {
        val clamped = percent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        return runOnMainSync(defaultValue = false) {
            globalTextZoom = clamped
            for (tab in tabs.values) {
                try {
                    tab.webView.settings.textZoom = clamped
                } catch (e: Exception) {
                    Log.w(TAG, "Failed applying textZoom to ${tab.id}", e)
                }
            }
            dispatchBrowserStateEvent()
            true
        }
    }

    fun findInPage(query: String): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(null) ?: return@runOnMainSync false
            if (query.isEmpty()) {
                tab.webView.clearMatches()
                tab.findActiveMatchOrdinal = 0
                tab.findNumberOfMatches = 0
                dispatchBrowserStateEvent()
            } else {
                tab.webView.findAllAsync(query)
            }
            true
        }
    }

    fun findNext(forward: Boolean): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(null) ?: return@runOnMainSync false
            tab.webView.findNext(forward)
            true
        }
    }

    fun clearFind(): Boolean {
        return runOnMainSync(defaultValue = false) {
            val tab = resolveTargetTabOnMain(null) ?: return@runOnMainSync false
            tab.webView.clearMatches()
            tab.findActiveMatchOrdinal = 0
            tab.findNumberOfMatches = 0
            dispatchBrowserStateEvent()
            true
        }
    }

    fun clearSiteData(): Boolean {
        return runOnMainSync(defaultValue = false) {
            try {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
            } catch (e: Exception) {
                Log.w(TAG, "clearSiteData cookies error", e)
            }
            try {
                WebStorage.getInstance().deleteAllData()
            } catch (e: Exception) {
                Log.w(TAG, "clearSiteData WebStorage error", e)
            }
            for (tab in tabs.values) {
                try {
                    tab.webView.clearCache(true)
                    tab.webView.clearFormData()
                    tab.webView.clearHistory()
                    updateTabNavFlags(tab)
                } catch (e: Exception) {
                    Log.w(TAG, "clearSiteData tab error (${tab.id})", e)
                }
            }
            dispatchBrowserStateEvent()
            true
        }
    }

    fun clearCache(): Boolean {
        return runOnMainSync(defaultValue = false) {
            for (tab in tabs.values) {
                try {
                    tab.webView.clearCache(true)
                    tab.webView.clearFormData()
                } catch (e: Exception) {
                    Log.w(TAG, "clearCache tab error (${tab.id})", e)
                }
            }
            dispatchBrowserStateEvent()
            true
        }
    }

    fun clearCookies(): Boolean {
        return runOnMainSync(defaultValue = false) {
            try {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
            } catch (e: Exception) {
                Log.w(TAG, "clearCookies error", e)
                return@runOnMainSync false
            }
            dispatchBrowserStateEvent()
            true
        }
    }

    fun setSnifferEnabled(enabled: Boolean): Boolean {
        snifferEnabled = enabled
        mainHandler.post { dispatchBrowserStateEvent() }
        return true
    }

    fun setAdBlockEnabled(enabled: Boolean): Boolean {
        adBlockEngine.adBlockEnabled = enabled
        mainHandler.post { dispatchBrowserStateEvent() }
        return true
    }

    fun setPopupBlockEnabled(enabled: Boolean): Boolean {
        adBlockEngine.popupBlockEnabled = enabled
        mainHandler.post { dispatchBrowserStateEvent() }
        return true
    }

    fun setAdBlockConfig(configJson: String?): Boolean {
        val ok = adBlockEngine.updateConfig(configJson)
        if (ok) {
            mainHandler.post { dispatchBrowserStateEvent() }
        }
        return ok
    }

    fun setAdBlockFilterFiles(pathsJson: String?): Boolean {
        return adBlockEngine.loadFilterFilesAsync(context, coroutineScope, pathsJson) {
            mainHandler.post { dispatchBrowserStateEvent() }
        }
    }

    fun updateAdBlockLists(urlsJson: String?, onComplete: (String) -> Unit) {
        coroutineScope.launch(Dispatchers.IO) {
            val result = BrowserAdBlockEngine.updateRemoteFilterListsSync(context, urlsJson)
            result.put("hostCount", adBlockEngine.getActiveHostCount())
            mainHandler.post { dispatchBrowserStateEvent() }
            onComplete(result.toString())
        }
    }

    fun getAdBlockConfigJson(): String {
        return adBlockEngine.toConfigJson().toString()
    }

    // =========================================================================
    // 4. USERSCRIPT ENGINE & ON-DEMAND JS EVALUATION
    // =========================================================================

    fun setUserscripts(scriptsJson: String?): Boolean {
        val parsed = BrowserUserscript.parseListJson(scriptsJson)
        return runOnMainSync(defaultValue = false) {
            registeredUserscripts = parsed
            for (tab in tabs.values) {
                applyDocumentStartUserscriptsToTab(tab)
            }
            true
        }
    }

    fun evalJs(code: String, tabId: String? = null, onResult: (String) -> Unit) {
        mainHandler.post {
            val tab = resolveTargetTabOnMain(tabId)
            if (tab == null) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("tabId", tabId.orEmpty())
                    put("result", JSONObject.NULL)
                    put("error", "No active browser tab")
                }.toString()
                onResult(err)
                return@post
            }
            try {
                if (tab.webView.windowVisibility != View.VISIBLE || shouldKeepAliveInBackgroundProvider()) {
                    wakeTabWebView(tab)
                }
                tab.webView.evaluateJavascript(code) { raw ->
                    val out = JSONObject().apply {
                        put("ok", true)
                        put("tabId", tab.id)
                        put("result", decodeEvalJsResult(raw))
                    }.toString()
                    onResult(out)
                }
            } catch (e: Exception) {
                val err = JSONObject().apply {
                    put("ok", false)
                    put("tabId", tab.id)
                    put("result", JSONObject.NULL)
                    put("error", e.message ?: "JS evaluation failed")
                }.toString()
                onResult(err)
            }
        }
    }

    // =========================================================================
    // 5. MEDIA SNIFFER DATA ACCESS
    // =========================================================================

    fun getSniffedMediaJson(): String {
        val arr = JSONArray()
        synchronized(itemsLock) {
            sniffedById.values.reversed().forEach { item ->
                arr.put(item.toJson())
            }
        }
        return arr.toString()
    }

    fun clearSniffedMedia(): Boolean {
        synchronized(itemsLock) {
            sniffedById.clear()
        }
        probedUrls.clear()
        mainHandler.post { dispatchBrowserStateEvent() }
        return true
    }

    // =========================================================================
    // 6. ANDROID BACK PRESS & LIFECYCLE
    // =========================================================================

    fun handleBackPress(): Boolean {
        if (!viewportVisible) return false
        val active = activeTabId?.let { tabs[it] }
        if (active != null && active.webView.canGoBack()) {
            active.webView.goBack()
            updateTabNavFlags(active)
            dispatchBrowserStateEvent()
            return true
        }
        setViewport(viewportTopDp, viewportBottomDp, false)
        return true
    }

    fun wakeActiveTabForBackgroundPlayback() {
        val runWake = Runnable {
            val tab = activeTabId?.let { tabs[it] } ?: tabs.values.lastOrNull() ?: return@Runnable
            wakeTabWebView(tab)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runWake.run()
        } else {
            mainHandler.post(runWake)
        }
    }

    private fun wakeTabWebView(tab: BrowserTab) {
        val wv = tab.webView
        if (wv is BrowserTabWebView) {
            wv.wakeForBackgroundPlayback()
        } else {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                }
                wv.onResume()
                wv.resumeTimers()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to wake browser tab WebView (${tab.id})", e)
            }
        }
    }

    fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        val all = tabs.values.toList()
        tabs.clear()
        sniffedById.clear()
        activeTabId = null
        viewportVisible = false
        probedUrls.clear()
        for (tab in all) {
            destroyTabWebView(tab)
        }
    }

    // =========================================================================
    // INTERNAL TAB CREATION, CLIENTS, SNIFFING & DISPATCH
    // =========================================================================

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTabOnMain(
        initialUrl: String?,
        options: BrowserTabOptions,
        openedFromTabId: String? = null
    ): BrowserTab? {
        val container = slotContainerProvider() ?: return null
        val tabId = "tab_${tabIdCounter.incrementAndGet()}"
        lateinit var tab: BrowserTab

        val wv = BrowserTabWebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                mediaPlaybackRequiresUserGesture = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                cacheMode = WebSettings.LOAD_DEFAULT
                defaultTextEncodingName = "UTF-8"
            }

            val cleanMobile = resolveCleanMobileUa(this)
            val resolvedUa = options.userAgent?.takeIf { it.isNotBlank() } ?: cleanMobile
            val resolvedZoom = options.textZoom ?: globalTextZoom
            applyWebViewViewportAndUaSettings(this, resolvedUa, resolvedZoom)

            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to enable WebView cookies", e)
            }

            setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
                if (isDoneCounting) {
                    tab.findActiveMatchOrdinal = activeMatchOrdinal
                    tab.findNumberOfMatches = numberOfMatches
                    dispatchBrowserStateEvent()
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                if (url.isNullOrBlank()) return@setDownloadListener
                val referer = tab.url
                val title = tab.title
                val cookie = MediaSnifferEngine.getCookieForUrl(url)
                val item = MediaSnifferEngine.fromDownloadListener(
                    url = url,
                    userAgent = userAgent?.takeIf { it.isNotBlank() } ?: tab.userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype,
                    contentLength = contentLength,
                    referer = referer,
                    cookie = cookie,
                    pageUrl = referer,
                    pageTitle = title
                ).copy(tabId = tab.id)
                if (snifferEnabled) {
                    recordSniffedItem(item, dispatchSniffEvent = true)
                }
                dispatchDownloadRequestedToHost(item.toJson(sourceOverride = "download_listener").toString())
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    tab.progress = newProgress
                    tab.isLoading = newProgress in 1..99
                    if (tab.id == activeTabId) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (newProgress == 0 || newProgress == 100 || (now - lastProgressDispatchAtMs) >= PROGRESS_DISPATCH_INTERVAL_MS) {
                            lastProgressDispatchAtMs = now
                            dispatchBrowserStateEvent()
                        }
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    super.onReceivedTitle(view, title)
                    val safeTitle = title?.trim().orEmpty()
                    if (safeTitle.isNotBlank()) {
                        tab.title = safeTitle
                        dispatchBrowserStateEvent()
                    }
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val hitResult = try { view?.hitTestResult } catch (_: Exception) { null }
                    val hitType = hitResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE
                    val hitUrl = hitResult?.extra?.trim().orEmpty()

                    if (adBlockEngine.shouldBlockPopup(
                            pageUrl = tab.url,
                            isUserGesture = isUserGesture,
                            hitTestType = hitType,
                            hitUrl = hitUrl
                        )
                    ) {
                        val tabPopups = tab.blockedPopupsCount.incrementAndGet()
                        val tabAds = tab.blockedAdsCount.incrementAndGet()
                        totalBlockedPopupsCount.incrementAndGet()
                        totalBlockedAdsCount.incrementAndGet()
                        val payload = JSONObject().apply {
                            put("tabId", tab.id)
                            put("pageUrl", tab.url)
                            put("targetUrl", hitUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }.orEmpty())
                            put("isUserGesture", isUserGesture)
                            put("reason", "popup")
                            put("blockedPopupsCount", tabPopups)
                            put("blockedAdsCount", tabAds)
                        }.toString()
                        dispatchPopupBlockedToHost(payload)
                        dispatchBrowserStateEventThrottled()
                        return false
                    }
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val newTab = createTabOnMain(
                        initialUrl = null,
                        options = BrowserTabOptions(activate = true, userAgent = tab.userAgent),
                        openedFromTabId = tab.id
                    ) ?: return false
                    transport.webView = newTab.webView
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    closeTabOnMain(tab.id)
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    onEnterCustomFullscreen(view, callback)
                }

                override fun onHideCustomView() {
                    onExitCustomFullscreen()
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (!viewportVisible || tab.id != activeTabId) {
                        filePathCallback?.onReceiveValue(null)
                        return true
                    }
                    return onShowFileChooser(filePathCallback, fileChooserParams)
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (request != null) {
                        val reqUrl = request.url?.toString()
                        if (adBlockEngine.shouldBlock(
                                requestUrl = reqUrl,
                                pageUrl = tab.url,
                                isForMainFrame = request.isForMainFrame
                            )
                        ) {
                            tab.blockedAdsCount.incrementAndGet()
                            totalBlockedAdsCount.incrementAndGet()
                            dispatchBrowserStateEventThrottled()
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                200,
                                "OK",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        if (snifferEnabled) {
                            inspectNetworkRequest(tab, request)
                        }
                    }
                    return null
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) {
                        tab.url = url
                    }
                    tab.isLoading = true
                    tab.progress = 10
                    updateTabNavFlags(tab)
                    if (!isDocumentStartScriptSupported()) {
                        runUserscriptsOnPage(tab, url, documentStartOnly = true)
                    }
                    dispatchBrowserStateEvent()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        tab.url = url
                    }
                    tab.isLoading = false
                    tab.progress = 100
                    updateTabNavFlags(tab)
                    runUserscriptsOnPage(tab, url, documentStartOnly = false)
                    if (snifferEnabled) {
                        view?.let { scanDomMediaElements(tab, it) }
                    }
                    dispatchBrowserStateEvent()
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val urlStr = uri.toString()
                    val scheme = uri.scheme?.lowercase(Locale.US) ?: return false

                    if (scheme == "http" || scheme == "https") {
                        val openerId = tab.openedFromTabId
                        val isRecentSpawnedTab = openerId != null &&
                            (System.currentTimeMillis() - tab.createdAt) <= NEW_TAB_BOUNCE_GUARD_MS
                        val effectivePageUrl = tab.url.ifBlank {
                            openerId?.let { tabs[it]?.url }.orEmpty()
                        }
                        if (adBlockEngine.shouldBlockNavigationRedirect(urlStr, pageUrl = effectivePageUrl)) {
                            val targetCounterTab = if (isRecentSpawnedTab) (openerId?.let { tabs[it] } ?: tab) else tab
                            val tabAds = targetCounterTab.blockedAdsCount.incrementAndGet()
                            val tabPopups = if (isRecentSpawnedTab) {
                                totalBlockedPopupsCount.incrementAndGet()
                                targetCounterTab.blockedPopupsCount.incrementAndGet()
                            } else {
                                targetCounterTab.blockedPopupsCount.get()
                            }
                            totalBlockedAdsCount.incrementAndGet()
                            val payload = JSONObject().apply {
                                put("tabId", targetCounterTab.id)
                                put("pageUrl", effectivePageUrl)
                                put("targetUrl", urlStr)
                                put("isUserGesture", request.hasGesture())
                                put("reason", if (isRecentSpawnedTab) "popup_bounce" else "redirect")
                                put("blockedPopupsCount", tabPopups)
                                put("blockedAdsCount", tabAds)
                            }.toString()
                            dispatchPopupBlockedToHost(payload)
                            if (isRecentSpawnedTab) {
                                mainHandler.post { closePopupTabBackToOpener(tab.id, openerId) }
                            } else {
                                dispatchBrowserStateEventThrottled()
                            }
                            return true
                        }
                        return false
                    }

                    if (scheme == "about") {
                        return false
                    }

                    if (scheme == "magnet") {
                        val dn = try { uri.getQueryParameter("dn") } catch (_: Exception) { null }
                        val name = dn?.takeIf { it.isNotBlank() } ?: "magnet_download.torrent"
                        val referer = tab.url
                        val item = SniffedMediaItem(
                            id = MediaSnifferEngine.normalizeItemKey(urlStr),
                            url = urlStr,
                            mimeType = "application/x-bittorrent",
                            fileName = name,
                            referer = referer,
                            userAgent = tab.userAgent,
                            cookie = "",
                            tabId = tab.id,
                            pageUrl = referer,
                            pageTitle = tab.title,
                            category = SniffedMediaCategory.FILE,
                            source = "magnet_link"
                        )
                        if (snifferEnabled) {
                            recordSniffedItem(item, dispatchSniffEvent = true)
                        }
                        dispatchDownloadRequestedToHost(item.toJson(sourceOverride = "magnet_link").toString())
                        return true
                    }

                    if (scheme == "intent" || scheme == "market") {
                        return true
                    }

                    return try {
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
            }
        }

        tab = BrowserTab(
            id = tabId,
            webView = wv,
            userAgent = wv.settings.userAgentString,
            openedFromTabId = openedFromTabId
        )
        tabs[tab.id] = tab
        container.addView(wv)

        applyDocumentStartUserscriptsToTab(tab)

        if (options.activate || activeTabId == null) {
            activeTabId = tab.id
        }
        syncTabVisibilities()

        val normalizedInitial = normalizeUserInputUrl(initialUrl)
        if (normalizedInitial.isNotBlank()) {
            tab.url = normalizedInitial
            loadUrlOnTab(tab, normalizedInitial, options.headers)
        }

        dispatchBrowserStateEvent()
        return tab
    }

    private fun closePopupTabBackToOpener(popupTabId: String, openerTabId: String?) {
        val removed = tabs.remove(popupTabId) ?: return
        destroyTabWebView(removed)
        if (activeTabId == popupTabId) {
            activeTabId = when {
                !openerTabId.isNullOrBlank() && tabs.containsKey(openerTabId) -> openerTabId
                else -> tabs.keys.lastOrNull()
            }
        }
        syncTabVisibilities()
        activeTabId?.let { tabs[it]?.webView?.bringToFront() }
        dispatchBrowserStateEvent()
    }

    private fun closeTabOnMain(tabId: String): Boolean {
        val removed = tabs.remove(tabId) ?: return false
        destroyTabWebView(removed)
        if (activeTabId == tabId) {
            activeTabId = tabs.keys.lastOrNull()
        }
        syncTabVisibilities()
        dispatchBrowserStateEvent()
        return true
    }

    private fun destroyTabWebView(tab: BrowserTab) {
        removeDocumentStartHandlers(tab)
        val wv = tab.webView
        try {
            wv.stopLoading()
            wv.onPause()
            wv.setFindListener(null)
            wv.setDownloadListener(null)
            wv.webChromeClient = WebChromeClient()
            wv.webViewClient = WebViewClient()
            wv.loadUrl("about:blank")
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying tab WebView (${tab.id})", e)
        }
    }

    private fun syncTabVisibilities() {
        val currentActive = activeTabId
        for (tab in tabs.values) {
            val targetVis = if (viewportVisible && tab.id == currentActive) View.VISIBLE else View.GONE
            if (tab.webView.visibility != targetVis) {
                tab.webView.visibility = targetVis
            }
        }
    }

    private fun resolveTargetTabOnMain(tabId: String?): BrowserTab? {
        val explicit = tabId?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            return tabs[explicit]
        }
        val active = activeTabId?.let { tabs[it] }
        return active ?: tabs.values.lastOrNull()
    }

    private fun applyWebViewViewportAndUaSettings(wv: WebView, ua: String, textZoomPercent: Int) {
        wv.settings.apply {
            userAgentString = ua
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = textZoomPercent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        }
    }

    private fun resolveCleanMobileUa(wv: WebView): String {
        if (cachedCleanMobileUa.isBlank()) {
            val base = try {
                WebSettings.getDefaultUserAgent(context)
            } catch (_: Exception) {
                wv.settings.userAgentString
            }
            cachedCleanMobileUa = base.replace("; wv", "")
        }
        return cachedCleanMobileUa
    }

    private fun loadUrlOnTab(tab: BrowserTab, url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) {
            tab.webView.loadUrl(url)
        } else {
            tab.webView.loadUrl(url, headers)
        }
    }

    private fun updateTabNavFlags(tab: BrowserTab) {
        tab.canGoBack = try { tab.webView.canGoBack() } catch (_: Exception) { false }
        tab.canGoForward = try { tab.webView.canGoForward() } catch (_: Exception) { false }
    }

    private fun isDocumentStartScriptSupported(): Boolean {
        return try {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        } catch (_: Exception) {
            false
        }
    }

    private fun removeDocumentStartHandlers(tab: BrowserTab) {
        for (handler in tab.scriptHandlers) {
            try {
                handler.remove()
            } catch (e: Exception) {
                Log.w(TAG, "Failed removing ScriptHandler on ${tab.id}", e)
            }
        }
        tab.scriptHandlers.clear()
    }

    private fun applyDocumentStartUserscriptsToTab(tab: BrowserTab) {
        removeDocumentStartHandlers(tab)
        if (!isDocumentStartScriptSupported()) return
        val startScripts = registeredUserscripts.filter { it.isDocumentStart }
        for (script in startScripts) {
            try {
                val handler = WebViewCompat.addDocumentStartJavaScript(
                    tab.webView,
                    script.buildGuardedJs(),
                    setOf("*")
                )
                tab.scriptHandlers.add(handler)
            } catch (e: Exception) {
                Log.w(TAG, "addDocumentStartJavaScript failed for ${script.id}", e)
            }
        }
    }

    private fun runUserscriptsOnPage(tab: BrowserTab, url: String?, documentStartOnly: Boolean) {
        val scripts = registeredUserscripts
        if (scripts.isEmpty()) return
        val effectiveUrl = url?.takeIf { it.isNotBlank() } ?: tab.url
        for (script in scripts) {
            val matchesPhase = if (documentStartOnly) script.isDocumentStart else !script.isDocumentStart
            if (!matchesPhase) continue
            if (!script.matchesUrl(effectiveUrl)) continue
            try {
                tab.webView.evaluateJavascript(script.buildGuardedJs(), null)
            } catch (e: Exception) {
                Log.w(TAG, "Failed executing userscript ${script.id} on ${tab.id}", e)
            }
        }
    }

    private fun inspectNetworkRequest(tab: BrowserTab, request: WebResourceRequest) {
        if (!snifferEnabled) return
        val urlStr = request.url?.toString() ?: return
        val pageUrl = tab.url
        val pageTitle = tab.title
        val fallbackUa = tab.userAgent
        val cookie = MediaSnifferEngine.getCookieForUrl(urlStr)

        when (
            val result = MediaSnifferEngine.inspectRequest(
                url = urlStr,
                method = request.method,
                requestHeaders = request.requestHeaders,
                isForMainFrame = request.isForMainFrame,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                fallbackUserAgent = fallbackUa,
                cookie = cookie
            )
        ) {
            is MediaSnifferEngine.InspectionResult.Ignored -> Unit

            is MediaSnifferEngine.InspectionResult.Detected -> {
                val tagged = result.item.copy(tabId = tab.id)
                val isNew = recordSniffedItem(tagged, dispatchSniffEvent = true)
                if (isNew && result.shouldProbeMetadata) {
                    launchMetadataProbe(
                        tabId = tab.id,
                        url = tagged.url,
                        referer = tagged.referer,
                        userAgent = tagged.userAgent,
                        cookie = tagged.cookie,
                        pageUrl = pageUrl,
                        pageTitle = pageTitle,
                        isEnrichmentOnly = true
                    )
                }
            }

            is MediaSnifferEngine.InspectionResult.ProbeCandidate -> {
                launchMetadataProbe(
                    tabId = tab.id,
                    url = result.url,
                    referer = result.referer,
                    userAgent = result.userAgent,
                    cookie = result.cookie,
                    pageUrl = result.pageUrl,
                    pageTitle = result.pageTitle,
                    isEnrichmentOnly = false
                )
            }
        }
    }

    private fun launchMetadataProbe(
        tabId: String,
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        pageUrl: String,
        pageTitle: String,
        isEnrichmentOnly: Boolean
    ) {
        if (!snifferEnabled) return
        val key = MediaSnifferEngine.normalizeItemKey(url)
        if (probedUrls.size >= MAX_PROBED_URLS) {
            probedUrls.clear()
        }
        if (!probedUrls.add(key)) return

        coroutineScope.launch(Dispatchers.IO) {
            if (!snifferEnabled) return@launch
            val probed = MediaSnifferEngine.probeUrlMetadata(
                url = url,
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle
            )?.copy(tabId = tabId) ?: return@launch

            if (!snifferEnabled) return@launch
            if (isEnrichmentOnly) {
                updateExistingSniffedItemMetadata(probed)
            } else {
                recordSniffedItem(probed, dispatchSniffEvent = true)
            }
        }
    }

    private fun scanDomMediaElements(tab: BrowserTab, wv: WebView) {
        if (!snifferEnabled) return
        val js = """
            (function() {
                try {
                    var urls = [];
                    var els = document.querySelectorAll('video, audio, video source, audio source');
                    for (var i = 0; i < els.length; i++) {
                        var src = els[i].currentSrc || els[i].src || els[i].getAttribute('src') || '';
                        if (src && (src.indexOf('http://') === 0 || src.indexOf('https://') === 0)) {
                            urls.push({
                                url: src,
                                type: (els[i].type || els[i].getAttribute('type') || '')
                            });
                        }
                    }
                    return JSON.stringify(urls);
                } catch(e) { return '[]'; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { raw ->
            if (!snifferEnabled || raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            try {
                val unquoted = JSONObject("{\"v\":$raw}").optString("v", "[]")
                val arr = JSONArray(unquoted)
                val pageUrl = tab.url
                val pageTitle = tab.title
                val ua = tab.userAgent
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val mediaUrl = obj.optString("url", "").trim()
                    if (mediaUrl.isBlank()) continue
                    val typeHint = obj.optString("type", "").trim()
                    val cookie = MediaSnifferEngine.getCookieForUrl(mediaUrl)
                    val classified = MediaSnifferEngine.classifyResponseHeaders(
                        url = mediaUrl,
                        contentType = typeHint.ifBlank { null },
                        contentDisposition = null,
                        contentLength = -1L,
                        referer = pageUrl,
                        userAgent = ua,
                        cookie = cookie,
                        pageUrl = pageUrl,
                        pageTitle = pageTitle
                    )?.copy(tabId = tab.id)
                    if (classified != null) {
                        recordSniffedItem(classified, dispatchSniffEvent = true)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "DOM media scan parse skipped: ${e.message}")
            }
        }
    }

    private fun recordSniffedItem(item: SniffedMediaItem, dispatchSniffEvent: Boolean): Boolean {
        val isNew: Boolean
        synchronized(itemsLock) {
            val existing = sniffedById[item.id]
            if (existing != null) {
                isNew = false
                sniffedById[item.id] = existing.copy(
                    sizeBytes = if (item.sizeBytes > 0L) item.sizeBytes else existing.sizeBytes,
                    mimeType = if (existing.mimeType == "application/octet-stream" && item.mimeType.isNotBlank()) item.mimeType else existing.mimeType,
                    cookie = item.cookie.ifBlank { existing.cookie },
                    tabId = item.tabId.ifBlank { existing.tabId }
                )
            } else {
                isNew = true
                if (sniffedById.size >= MAX_SNIFFED_ITEMS) {
                    val oldestKey = sniffedById.keys.firstOrNull()
                    if (oldestKey != null) sniffedById.remove(oldestKey)
                }
                sniffedById[item.id] = item
            }
        }

        if (isNew && dispatchSniffEvent) {
            dispatchSniffedMediaToHost(item.toJson().toString())
            mainHandler.post { dispatchBrowserStateEvent() }
        }
        return isNew
    }

    private fun updateExistingSniffedItemMetadata(probed: SniffedMediaItem) {
        val updatedItem: SniffedMediaItem?
        synchronized(itemsLock) {
            val existing = sniffedById[probed.id] ?: return
            val betterSize = if (probed.sizeBytes > 0L) probed.sizeBytes else existing.sizeBytes
            val betterMime = if (probed.mimeType.isNotBlank() && probed.mimeType != "application/octet-stream") {
                probed.mimeType
            } else {
                existing.mimeType
            }
            val betterName = if (probed.fileName.isNotBlank() && probed.fileName != existing.fileName) {
                probed.fileName
            } else {
                existing.fileName
            }
            val merged = existing.copy(
                sizeBytes = betterSize,
                mimeType = betterMime,
                fileName = betterName,
                category = probed.category
            )
            if (merged == existing) return
            sniffedById[probed.id] = merged
            updatedItem = merged
        }
        updatedItem?.let {
            dispatchSniffedMediaToHost(it.toJson().toString())
        }
    }

    private fun buildTabsJsonArray(): JSONArray {
        val active = activeTabId
        val arr = JSONArray()
        for (tab in tabs.values) {
            arr.put(tab.toJson(isActive = tab.id == active))
        }
        return arr
    }

    private fun dispatchBrowserStateEventThrottled() {
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - lastBlockDispatchAtMs
        if (elapsed >= BLOCK_DISPATCH_INTERVAL_MS) {
            lastBlockDispatchAtMs = now
            blockDispatchPending.set(false)
            mainHandler.post { dispatchBrowserStateEvent() }
        } else if (blockDispatchPending.compareAndSet(false, true)) {
            val delayMs = (BLOCK_DISPATCH_INTERVAL_MS - elapsed).coerceAtLeast(30L)
            mainHandler.postDelayed({
                blockDispatchPending.set(false)
                lastBlockDispatchAtMs = android.os.SystemClock.uptimeMillis()
                dispatchBrowserStateEvent()
            }, delayMs)
        }
    }

    private fun dispatchBrowserStateEvent() {
        val active = activeTabId?.let { tabs[it] }
        val sniffedCount = synchronized(itemsLock) { sniffedById.size }
        val stateJson = JSONObject().apply {
            put("visible", viewportVisible)
            put("topDp", viewportTopDp)
            put("bottomDp", viewportBottomDp)
            put("activeTabId", active?.id ?: "")
            put("tabCount", tabs.size)
            put("url", active?.url ?: "")
            put("title", active?.title ?: "")
            put("isLoading", active?.isLoading ?: false)
            put("progress", active?.progress ?: 0)
            put("canGoBack", active?.canGoBack ?: false)
            put("canGoForward", active?.canGoForward ?: false)
            put("userAgent", active?.userAgent ?: "")
            put("textZoom", globalTextZoom)
            put("snifferEnabled", snifferEnabled)
            put("sniffedCount", sniffedCount)
            put("adBlockEnabled", adBlockEngine.adBlockEnabled)
            put("popupBlockEnabled", adBlockEngine.popupBlockEnabled)
            put("strictAllPopups", adBlockEngine.strictAllPopups)
            put("adBlockHostCount", adBlockEngine.getActiveHostCount())
            put("blockedAdsCount", active?.blockedAdsCount?.get() ?: 0)
            put("blockedPopupsCount", active?.blockedPopupsCount?.get() ?: 0)
            put("totalBlockedAdsCount", totalBlockedAdsCount.get())
            put("totalBlockedPopupsCount", totalBlockedPopupsCount.get())
            put("siteAllowlisted", adBlockEngine.isPageAllowlistedForAds(active?.url))
            put("popupAllowlisted", adBlockEngine.isPageAllowlistedForPopups(active?.url))
            put("findActiveMatch", active?.findActiveMatchOrdinal ?: 0)
            put("findMatches", active?.findNumberOfMatches ?: 0)
            put("tabs", buildTabsJsonArray())
        }.toString()
        evaluateOnHostWebView(MiniAppWebScripts.buildBrowserStateDispatchScript(stateJson))
    }

    private fun dispatchSniffedMediaToHost(itemJson: String) {
        if (!snifferEnabled) return
        evaluateOnHostWebView(MiniAppWebScripts.buildSniffedMediaDispatchScript(itemJson))
    }

    private fun dispatchDownloadRequestedToHost(itemJson: String) {
        evaluateOnHostWebView(MiniAppWebScripts.buildDownloadRequestedDispatchScript(itemJson))
    }

    private fun dispatchPopupBlockedToHost(payloadJson: String) {
        evaluateOnHostWebView(MiniAppWebScripts.buildPopupBlockedDispatchScript(payloadJson))
    }

    private fun evaluateOnHostWebView(script: String) {
        mainHandler.post {
            val host = hostWebViewProvider() ?: return@post
            try {
                host.evaluateJavascript(script, null)
            } catch (e: Exception) {
                Log.w(TAG, "Failed dispatching browser event to host MiniApp", e)
            }
        }
    }

    private fun parseHeadersJson(headersJson: String?): Map<String, String> {
        if (headersJson.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(headersJson.trim())
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) {
                    map[k] = v
                }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun decodeEvalJsResult(raw: String?): Any {
        if (raw.isNullOrBlank() || raw == "null") return JSONObject.NULL
        return try {
            JSONTokener(raw).nextValue() ?: JSONObject.NULL
        } catch (_: Exception) {
            raw
        }
    }

    private fun normalizeUserInputUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return ""
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("about:") ||
            lower.startsWith("javascript:")
        ) {
            return trimmed
        }
        val looksLikeDomain = !trimmed.contains(' ') &&
            (trimmed.contains('.') || lower.startsWith("localhost"))
        return if (looksLikeDomain) {
            "https://$trimmed"
        } else {
            val encoded = try {
                URLEncoder.encode(trimmed, "UTF-8")
            } catch (_: Exception) {
                trimmed.replace(" ", "+")
            }
            "https://www.google.com/search?q=$encoded"
        }
    }

    private fun dpToPx(dp: Double): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    private fun <T> runOnMainSync(defaultValue: T, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "Main thread browser op failed", e)
                defaultValue
            }
        }
        var result: T = defaultValue
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                result = block()
            } catch (e: Exception) {
                Log.e(TAG, "Posted browser op failed", e)
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(MAIN_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Timeout awaiting main browser op", e)
        }
        return result
    }
}
