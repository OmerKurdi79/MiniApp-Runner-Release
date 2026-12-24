package com.example

import android.content.Context
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.MiniAppWebScripts
import com.example.bridge.NativeJsBridge
import com.example.keepalive.MiniAppKeepAliveService
import com.example.overlay.FloatingOverlayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatingOverlayTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FloatingOverlayManager.hide(notifyOwner = false)
    }

    @Test
    fun `parseConfig applies defaults, custom values, clamping, and invalid json fallback`() {
        val defaults = FloatingOverlayManager.parseConfig(null)
        assertEquals(180, defaults.widthDp)
        assertEquals(48, defaults.heightDp)
        assertNull(defaults.x)
        assertNull(defaults.y)
        assertTrue(defaults.draggable)
        assertTrue(defaults.snapToEdge)
        assertTrue(defaults.transparent)
        assertTrue(defaults.touchable)
        assertFalse(defaults.focusable)

        val custom = FloatingOverlayManager.parseConfig(
            """{"widthDp":10,"heightDp":5000,"x":40,"y":90,"draggable":false,"snapToEdge":false,"transparent":false,"touchable":false,"focusable":true}"""
        )
        assertEquals(32, custom.widthDp)
        assertEquals(1200, custom.heightDp)
        assertEquals(40, custom.x)
        assertEquals(90, custom.y)
        assertFalse(custom.draggable)
        assertFalse(custom.snapToEdge)
        assertFalse(custom.transparent)
        assertFalse(custom.touchable)
        assertTrue(custom.focusable)

        val invalid = FloatingOverlayManager.parseConfig("{not-json")
        assertEquals(180, invalid.widthDp)
        assertEquals(48, invalid.heightDp)
    }

    @Test
    fun `buildLayoutFlags sets expected touch and focus flags`() {
        val collapsedFlags = FloatingOverlayManager.buildLayoutFlags(touchable = true, focusable = false)
        assertTrue(collapsedFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue(collapsedFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
        assertEquals(0, collapsedFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        val interactiveFlags = FloatingOverlayManager.buildLayoutFlags(touchable = true, focusable = true)
        assertEquals(0, interactiveFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        assertEquals(0, interactiveFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        val passthroughFlags = FloatingOverlayManager.buildLayoutFlags(touchable = false, focusable = false)
        assertTrue(passthroughFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(passthroughFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
    }

    @Test
    fun `keepAliveService tracks ephemeral overlay state without persisting preference`() {
        val appPath = "/storage/emulated/0/Download/MiniApps/APPs/test_pill/index.html"
        assertFalse(MiniAppKeepAliveService.isAppKeepAliveEnabled(context, appPath))

        MiniAppKeepAliveService.setOverlayActive(context, appPath, "Test Pill", true)
        assertTrue(MiniAppKeepAliveService.isActivelyKeptAlive(appPath))
        assertFalse(MiniAppKeepAliveService.isAppKeepAliveEnabled(context, appPath))

        MiniAppKeepAliveService.setOverlayActive(context, appPath, "Test Pill", false)
        assertFalse(MiniAppKeepAliveService.isActivelyKeptAlive(appPath))
    }

    @Test
    fun `headless NativeJsBridge rejects overlay actions cleanly`() {
        val headlessBridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            isHeadlessMode = true,
            onShowOverlay = { true },
            onRestoreFromOverlay = { true },
            onHideOverlay = { true },
            isOverlayActiveProvider = { true }
        )
        assertFalse(headlessBridge.showOverlay())
        assertFalse(headlessBridge.resizeOverlay(120, 48))
        assertFalse(headlessBridge.setOverlayPosition(10, 20))
        assertFalse(headlessBridge.setOverlayDraggable(false))
        assertFalse(headlessBridge.setOverlayFocusable(true))
        assertFalse(headlessBridge.restoreFromOverlay())
        assertFalse(headlessBridge.hideOverlay())
        assertFalse(headlessBridge.isOverlayActive())
    }

    @Test
    fun `overlay mode script dispatches miniapp-overlay-mode event`() {
        val scriptOn = MiniAppWebScripts.buildOverlayModeDispatchScript(true)
        assertTrue(scriptOn.contains("miniapp-overlay-mode"))
        assertTrue(scriptOn.contains("active: true"))
        assertTrue(scriptOn.contains("onOverlayModeChange"))

        val scriptOff = MiniAppWebScripts.buildOverlayModeDispatchScript(false)
        assertTrue(scriptOff.contains("active: false"))
    }

    @Test
    fun `getMemoryInfo and getBatteryInfo return expected JSON keys`() {
        val bridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        val memJson = org.json.JSONObject(bridge.getMemoryInfo())
        assertTrue(memJson.has("totalBytes"))
        assertTrue(memJson.has("availBytes"))
        assertTrue(memJson.has("usedBytes"))
        assertTrue(memJson.has("pct"))
        assertTrue(memJson.has("lowMemory"))
        assertTrue(memJson.getDouble("pct") in 0.0..100.0)

        val batJson = org.json.JSONObject(bridge.getBatteryInfo())
        assertTrue(batJson.has("level"))
        assertTrue(batJson.has("tempC"))
        assertTrue(batJson.has("voltageMv"))
        assertTrue(batJson.has("charging"))
        assertTrue(batJson.has("plug"))

        com.example.bridge.NativeMediaStoreBridge.trimMemoryCache()
    }
}
