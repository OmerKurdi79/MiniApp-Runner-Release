package com.example

import android.app.Activity
import android.content.Context
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.NativeJsBridge
import com.example.manifest.MiniAppManifestLoader
import com.example.runner.RunnerChromeHelper
import com.example.util.DeviceAuthHelper
import com.example.util.NativeTtsHelper
import com.example.util.TorchHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceCapabilitiesTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        tempRoot = File(context.cacheDir, "device_caps_test_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_dir", tempRoot.absolutePath)
            .commit()
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempRoot.deleteRecursively()
    }

    @Test
    fun `miniapp json parses requireAuth and keepScreenOn flags`() {
        val appDir = File(tempRoot, "secure_reader").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val appUrl = "file://${indexFile.absolutePath}"

        // Omitted -> null
        File(appDir, "miniapp.json").writeText("""{"fullscreen": false}""")
        val omitted = MiniAppManifestLoader.parseOptionalManifestForApp(context, appUrl)
        assertNotNull(omitted)
        assertNull(omitted!!.requireAuth)
        assertNull(omitted.keepScreenOn)

        // Explicit true
        File(appDir, "miniapp.json").writeText("""{"requireAuth": true, "keepScreenOn": true}""")
        val enabled = MiniAppManifestLoader.parseOptionalManifestForApp(context, appUrl)
        assertEquals(true, enabled?.requireAuth)
        assertEquals(true, enabled?.keepScreenOn)

        // Explicit false
        File(appDir, "miniapp.json").writeText("""{"requireAuth": false, "keepScreenOn": false}""")
        val disabled = MiniAppManifestLoader.parseOptionalManifestForApp(context, appUrl)
        assertEquals(false, disabled?.requireAuth)
        assertEquals(false, disabled?.keepScreenOn)
    }

    @Test
    fun `DeviceAuthHelper builds accurate result JSON`() {
        val okJson = JSONObject(DeviceAuthHelper.buildAuthResultJson(true, "biometric"))
        assertTrue(okJson.getBoolean("ok"))
        assertTrue(okJson.getBoolean("authenticated"))
        assertEquals("biometric", okJson.getString("method"))
        assertFalse(okJson.has("error"))

        val failJson = JSONObject(DeviceAuthHelper.buildAuthResultJson(false, "cancelled", "Cancelled"))
        assertFalse(failJson.getBoolean("ok"))
        assertFalse(failJson.getBoolean("authenticated"))
        assertEquals("cancelled", failJson.getString("method"))
        assertEquals("Cancelled", failJson.getString("error"))
    }

    @Test
    fun `NativeTtsHelper clamps rate, parses locales, rejects blank text, and cleans up safely`() {
        assertEquals(1.0f, NativeTtsHelper.clampSpeechRate(0f), 0.001f)
        assertEquals(1.0f, NativeTtsHelper.clampSpeechRate(Float.NaN), 0.001f)
        assertEquals(0.25f, NativeTtsHelper.clampSpeechRate(0.1f), 0.001f)
        assertEquals(3.0f, NativeTtsHelper.clampSpeechRate(9.0f), 0.001f)
        assertEquals(1.25f, NativeTtsHelper.clampSpeechRate(1.25f), 0.001f)

        assertNull(NativeTtsHelper.parseLocale(null))
        assertNull(NativeTtsHelper.parseLocale("  "))
        assertEquals("en", NativeTtsHelper.parseLocale("en_US")?.language)
        assertEquals("US", NativeTtsHelper.parseLocale("en_US")?.country)
        assertEquals("ckb", NativeTtsHelper.parseLocale("ckb")?.language)

        val tts = NativeTtsHelper(context)
        assertFalse(tts.speak("   "))
        assertTrue(tts.stopSpeaking())
        tts.cleanup()
        assertFalse(tts.speak("After cleanup"))
    }

    @Test
    fun `TorchHelper handles missing flash safely`() {
        val torch = TorchHelper(context)
        assertFalse(torch.hasTorch())
        assertFalse(torch.setTorch(true))
        torch.cleanup()
    }

    @Test
    fun `RunnerChromeHelper toggles FLAG_KEEP_SCREEN_ON cleanly`() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val window = activity.window

        RunnerChromeHelper.setKeepScreenOn(window, true)
        assertTrue((window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)

        RunnerChromeHelper.setKeepScreenOn(window, false)
        assertTrue((window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) == 0)
    }

    @Test
    fun `NativeJsBridge enforces headless guards for keepScreenOn and device auth`() {
        val headlessBridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = scope,
            isHeadlessMode = true,
            isDeviceAuthAvailableProvider = { true }
        )
        try {
            assertFalse(headlessBridge.setKeepScreenOn(true))
            assertFalse(headlessBridge.isDeviceAuthAvailable())
        } finally {
            headlessBridge.cleanup()
        }
    }
}
