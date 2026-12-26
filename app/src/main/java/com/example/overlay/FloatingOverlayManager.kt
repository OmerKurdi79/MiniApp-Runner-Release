package com.example.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import com.example.keepalive.MiniAppKeepAliveService
import com.example.util.openSettingsSafely
import org.json.JSONObject
import java.lang.ref.WeakReference
import kotlin.math.hypot

/**
 * Thin, generic WindowManager shell that lets any MiniApp temporarily float its existing
 * single WebView over other apps as a draggable, resizable pill/card without spawning a
 * second WebView or hardcoding native UI templates.
 */
object FloatingOverlayManager {
    private const val TAG = "FloatingOverlayManager"
    private const val MIN_WIDTH_DP = 32
    private const val MAX_WIDTH_DP = 1200
    private const val MIN_HEIGHT_DP = 24
    private const val MAX_HEIGHT_DP = 1200
    private const val DEFAULT_EDGE_MARGIN_DP = 8
    private const val DEFAULT_RIGHT_OFFSET_DP = 12
    private const val DEFAULT_TOP_OFFSET_DP = 120
    private const val SNAP_DURATION_MS = 180L

    data class OverlayConfig(
        val widthDp: Int = 180,
        val heightDp: Int = 48,
        val x: Int? = null,
        val y: Int? = null,
        val draggable: Boolean = true,
        val snapToEdge: Boolean = true,
        val transparent: Boolean = true,
        val touchable: Boolean = true,
        val focusable: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    @Volatile private var activeAppPath: String = ""
    @Volatile private var activeAppTitle: String = ""
    @Volatile private var activeRestoreIntent: Intent? = null
    private var currentConfig = OverlayConfig()

    private var appContextRef: Context? = null
    private var ownerActivityRef: WeakReference<Activity>? = null
    private var webViewRef: WeakReference<WebView>? = null
    private var contextWrapperRef: WeakReference<MutableContextWrapper>? = null
    private var overlayContainer: DraggableOverlayContainer? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null
    private var onRestoreCallback: (() -> Unit)? = null
    private var onHideCallback: (() -> Unit)? = null

    fun parseConfig(configJson: String?): OverlayConfig {
        if (configJson.isNullOrBlank()) return OverlayConfig()
        return try {
            val obj = JSONObject(configJson)
            OverlayConfig(
                widthDp = obj.optInt("widthDp", 180).coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP),
                heightDp = obj.optInt("heightDp", 48).coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP),
                x = if (obj.has("x") && !obj.isNull("x")) obj.optInt("x") else null,
                y = if (obj.has("y") && !obj.isNull("y")) obj.optInt("y") else null,
                draggable = obj.optBoolean("draggable", true),
                snapToEdge = obj.optBoolean("snapToEdge", true),
                transparent = obj.optBoolean("transparent", true),
                touchable = obj.optBoolean("touchable", true),
                focusable = obj.optBoolean("focusable", false)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Invalid overlay config JSON, using defaults", e)
            OverlayConfig()
        }
    }

    internal fun buildLayoutFlags(touchable: Boolean, focusable: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun resolveWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    fun hasOverlayPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context.applicationContext)
        } else {
            true
        }
    }

    fun requestOverlayPermission(context: Context): Boolean {
        if (hasOverlayPermission(context)) return true
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        return openSettingsSafely(context, listOf(intent))
    }

    fun isActive(): Boolean = active

    fun isOwnedBy(activity: Activity): Boolean {
        return active && ownerActivityRef?.get() === activity
    }

    fun isOwnedByApp(appPath: String?): Boolean {
        if (!active || appPath.isNullOrBlank()) return false
        return MiniAppKeepAliveService.canonicalKey(appPath) ==
            MiniAppKeepAliveService.canonicalKey(activeAppPath)
    }

    fun getActiveAppPath(): String = if (active) activeAppPath else ""

    fun getActiveAppTitle(): String = if (active) activeAppTitle else ""

    fun getActiveRestoreIntent(): Intent? = if (active) activeRestoreIntent?.let { Intent(it) } else null

    /**
     * Moves the owner Activity's single WebView into a floating WindowManager container.
     * Must be invoked on the main thread while the Activity is still visible/foreground
     * so the keep-alive foreground service can start safely on Android 12+.
     */
    fun show(
        activity: Activity,
        webView: WebView,
        contextWrapper: MutableContextWrapper?,
        appPath: String,
        appTitle: String,
        restoreIntent: Intent,
        config: OverlayConfig,
        onRestore: () -> Unit,
        onHide: () -> Unit
    ): Boolean {
        val appCtx = activity.applicationContext
        if (!hasOverlayPermission(appCtx)) return false

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false

        // If already floating for this same Activity, just update geometry/flags in place.
        if (active && ownerActivityRef?.get() === activity && webViewRef?.get() === webView) {
            activeAppPath = appPath
            activeAppTitle = appTitle
            activeRestoreIntent = Intent(restoreIntent)
            onRestoreCallback = onRestore
            onHideCallback = onHide
            updateExistingOverlay(appCtx, wm, config)
            return true
        }

        // Cleanly detach any previous MiniApp's overlay before attaching the new one.
        if (active) {
            hide(notifyOwner = true, fromKeepAliveStopAll = false)
        }

        // Start/update the existing keep-alive FGS while Activity is still in the foreground.
        MiniAppKeepAliveService.setOverlayActive(appCtx, appPath, appTitle, true)

        val metrics = appCtx.resources.displayMetrics
        val widthPx = dpToPx(appCtx, config.widthDp)
        val heightPx = dpToPx(appCtx, config.heightDp)
        val defaultX = (metrics.widthPixels - widthPx - dpToPx(appCtx, DEFAULT_RIGHT_OFFSET_DP)).coerceAtLeast(0)
        val defaultY = dpToPx(appCtx, DEFAULT_TOP_OFFSET_DP)
        val clampedX = clampX(config.x ?: defaultX, widthPx, metrics.widthPixels)
        val clampedY = clampY(config.y ?: defaultY, heightPx, metrics.heightPixels)

        val lp = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            resolveWindowType(),
            buildLayoutFlags(touchable = config.touchable, focusable = config.focusable),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
        }

        val container = DraggableOverlayContainer(appCtx, wm, lp).apply {
            draggable = config.draggable
            snapToEdge = config.snapToEdge
            setBackgroundColor(Color.TRANSPARENT)
        }

        var originalParent: ViewGroup? = null
        var originalIndex = -1
        var originalLp: ViewGroup.LayoutParams? = null
        return try {
            // Detach from Activity container and swap MutableContextWrapper to ApplicationContext.
            originalParent = webView.parent as? ViewGroup
            originalIndex = originalParent?.indexOfChild(webView) ?: -1
            originalLp = webView.layoutParams
            originalParent?.removeView(webView)
            contextWrapper?.baseContext = appCtx
            if (config.transparent) {
                webView.setBackgroundColor(Color.TRANSPARENT)
            }
            webView.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            container.addView(webView)
            wm.addView(container, lp)

            appContextRef = appCtx
            ownerActivityRef = WeakReference(activity)
            webViewRef = WeakReference(webView)
            contextWrapperRef = contextWrapper?.let { WeakReference(it) }
            overlayContainer = container
            layoutParams = lp
            currentConfig = config
            activeAppPath = appPath
            activeAppTitle = appTitle
            activeRestoreIntent = Intent(restoreIntent)
            onRestoreCallback = onRestore
            onHideCallback = onHide
            active = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach floating overlay window", e)
            MiniAppKeepAliveService.setOverlayActive(appCtx, appPath, appTitle, false)
            runCatching { container.removeView(webView) }
            runCatching { wm.removeViewImmediate(container) }
            contextWrapper?.baseContext = activity
            if (originalParent != null && webView.parent == null) {
                runCatching {
                    val idx = originalIndex.coerceIn(0, originalParent.childCount)
                    if (originalLp != null) {
                        originalParent.addView(webView, idx, originalLp)
                    } else {
                        originalParent.addView(webView, idx)
                    }
                }
            }
            false
        }
    }

    private fun updateExistingOverlay(appCtx: Context, wm: WindowManager, config: OverlayConfig) {
        val container = overlayContainer ?: return
        val lp = layoutParams ?: return
        val metrics = appCtx.resources.displayMetrics
        cancelSnapAnimator()
        lp.width = dpToPx(appCtx, config.widthDp)
        lp.height = dpToPx(appCtx, config.heightDp)
        if (config.x != null) lp.x = config.x
        if (config.y != null) lp.y = config.y
        lp.x = clampX(lp.x, lp.width, metrics.widthPixels)
        lp.y = clampY(lp.y, lp.height, metrics.heightPixels)
        lp.flags = buildLayoutFlags(touchable = config.touchable, focusable = config.focusable)
        container.draggable = config.draggable
        container.snapToEdge = config.snapToEdge
        webViewRef?.get()?.setBackgroundColor(if (config.transparent) Color.TRANSPARENT else Color.BLACK)
        currentConfig = config
        runCatching { wm.updateViewLayout(container, lp) }
    }

    fun resize(widthDp: Int, heightDp: Int): Boolean {
        if (!active) return false
        val appCtx = appContextRef ?: return false
        val container = overlayContainer ?: return false
        val lp = layoutParams ?: return false
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val safeW = widthDp.coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP)
        val safeH = heightDp.coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP)
        val metrics = appCtx.resources.displayMetrics
        cancelSnapAnimator()
        lp.width = dpToPx(appCtx, safeW)
        lp.height = dpToPx(appCtx, safeH)
        lp.x = clampX(lp.x, lp.width, metrics.widthPixels)
        lp.y = clampY(lp.y, lp.height, metrics.heightPixels)
        currentConfig = currentConfig.copy(widthDp = safeW, heightDp = safeH)
        return runCatching {
            wm.updateViewLayout(container, lp)
            true
        }.getOrDefault(false)
    }

    fun setPosition(x: Int, y: Int): Boolean {
        if (!active) return false
        val appCtx = appContextRef ?: return false
        val container = overlayContainer ?: return false
        val lp = layoutParams ?: return false
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val metrics = appCtx.resources.displayMetrics
        cancelSnapAnimator()
        lp.x = clampX(x, lp.width, metrics.widthPixels)
        lp.y = clampY(y, lp.height, metrics.heightPixels)
        currentConfig = currentConfig.copy(x = lp.x, y = lp.y)
        return runCatching {
            wm.updateViewLayout(container, lp)
            true
        }.getOrDefault(false)
    }

    fun setDraggable(enabled: Boolean): Boolean {
        if (!active) return false
        overlayContainer?.draggable = enabled
        currentConfig = currentConfig.copy(draggable = enabled)
        return true
    }

    fun setFocusable(focusable: Boolean): Boolean {
        if (!active) return false
        val appCtx = appContextRef ?: return false
        val container = overlayContainer ?: return false
        val lp = layoutParams ?: return false
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        lp.flags = buildLayoutFlags(touchable = currentConfig.touchable, focusable = focusable)
        currentConfig = currentConfig.copy(focusable = focusable)
        return runCatching {
            wm.updateViewLayout(container, lp)
            true
        }.getOrDefault(false)
    }

    /**
     * Detaches the floating overlay, reattaches the WebView to its owner Activity,
     * and brings that existing Activity task back to the front without duplicating it.
     */
    fun restore(): Boolean {
        if (!active) return false
        val restoreCb = onRestoreCallback
        val appCtx = appContextRef
        val restoreIntent = activeRestoreIntent?.let { Intent(it) }
        detachInternal(fromKeepAliveStopAll = false)
        restoreCb?.invoke()

        if (appCtx != null && restoreIntent != null) {
            runCatching {
                restoreIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                appCtx.startActivity(restoreIntent)
            }.onFailure { e ->
                Log.w(TAG, "Unable to bring restored WebAppActivity to front", e)
            }
        }
        return true
    }

    /**
     * Detaches the overlay window and notifies its owner Activity (if requested) to
     * re-adopt the WebView so reopening the task from Recents works cleanly.
     */
    fun hide(notifyOwner: Boolean = true, fromKeepAliveStopAll: Boolean = false): Boolean {
        if (!active) return false
        val hideCb = if (notifyOwner) onHideCallback else null
        detachInternal(fromKeepAliveStopAll = fromKeepAliveStopAll)
        hideCb?.invoke()
        return true
    }

    /**
     * Safe entry point invoked by MiniAppKeepAliveService on "Stop All" so the
     * WindowManager view is always detached before the foreground service stops.
     */
    fun hideFromKeepAliveStopAll() {
        val action = Runnable { hide(notifyOwner = true, fromKeepAliveStopAll = true) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    private fun detachInternal(fromKeepAliveStopAll: Boolean) {
        cancelSnapAnimator()
        val appCtx = appContextRef
        val container = overlayContainer
        val wv = webViewRef?.get()
        val ownerActivity = ownerActivityRef?.get()
        val wrapper = contextWrapperRef?.get()
        val prevAppPath = activeAppPath
        val prevAppTitle = activeAppTitle

        active = false
        overlayContainer = null
        layoutParams = null
        ownerActivityRef = null
        webViewRef = null
        contextWrapperRef = null
        activeRestoreIntent = null
        activeAppPath = ""
        activeAppTitle = ""
        onRestoreCallback = null
        onHideCallback = null

        if (container != null) {
            if (wv != null && wv.parent === container) {
                runCatching { container.removeView(wv) }
            }
            val wm = appCtx?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                runCatching { wm.removeViewImmediate(container) }
                    .onFailure { runCatching { wm.removeView(container) } }
            }
        }

        if (ownerActivity != null && wrapper != null && !ownerActivity.isDestroyed) {
            wrapper.baseContext = ownerActivity
        }

        if (!fromKeepAliveStopAll && appCtx != null && prevAppPath.isNotBlank()) {
            MiniAppKeepAliveService.setOverlayActive(appCtx, prevAppPath, prevAppTitle, false)
        }
    }

    private fun cancelSnapAnimator() {
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun clampX(x: Int, widthPx: Int, screenWidthPx: Int): Int {
        val maxX = (screenWidthPx - widthPx).coerceAtLeast(0)
        return x.coerceIn(0, maxX)
    }

    private fun clampY(y: Int, heightPx: Int, screenHeightPx: Int): Int {
        val maxY = (screenHeightPx - heightPx).coerceAtLeast(0)
        return y.coerceIn(0, maxY)
    }

    private fun dpToPx(context: Context, dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private class DraggableOverlayContainer(
        context: Context,
        private val windowManager: WindowManager,
        private val windowParams: WindowManager.LayoutParams
    ) : FrameLayout(context) {
        var draggable: Boolean = true
        var snapToEdge: Boolean = true

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startWinX = 0
        private var startWinY = 0
        private var isDragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!draggable) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSnapAnimator()
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startWinX = windowParams.x
                    startWinY = windowParams.y
                    isDragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        isDragging = true
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!draggable) return super.onTouchEvent(event)
            val metrics = context.resources.displayMetrics
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (isDragging) {
                        val nextX = startWinX + (event.rawX - downRawX).toInt()
                        val nextY = startWinY + (event.rawY - downRawY).toInt()
                        windowParams.x = clampX(nextX, windowParams.width, metrics.widthPixels)
                        windowParams.y = clampY(nextY, windowParams.height, metrics.heightPixels)
                        runCatching { windowManager.updateViewLayout(this, windowParams) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = isDragging
                    isDragging = false
                    if (wasDragging && snapToEdge) {
                        val margin = dpToPx(context, DEFAULT_EDGE_MARGIN_DP)
                        val maxX = (metrics.widthPixels - windowParams.width - margin).coerceAtLeast(0)
                        val minX = margin.coerceAtMost(maxX)
                        val center = windowParams.x + windowParams.width / 2
                        val targetX = if (center < metrics.widthPixels / 2) minX else maxX
                        if (targetX != windowParams.x) {
                            val startX = windowParams.x
                            snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
                                duration = SNAP_DURATION_MS
                                interpolator = DecelerateInterpolator()
                                addUpdateListener { animator ->
                                    if (!isAttachedToWindow) {
                                        animator.cancel()
                                        return@addUpdateListener
                                    }
                                    windowParams.x = animator.animatedValue as Int
                                    runCatching {
                                        windowManager.updateViewLayout(this@DraggableOverlayContainer, windowParams)
                                    }
                                }
                                start()
                            }
                        }
                    }
                    return wasDragging
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
