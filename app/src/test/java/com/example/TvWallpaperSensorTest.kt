package com.example

import android.app.WallpaperManager
import android.content.Context
import android.hardware.Sensor
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.NativeJsBridge
import com.example.util.DeviceSensorHelper
import com.example.util.WallpaperHelper
import com.example.util.tvGridColumnCount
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvWallpaperSensorTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        tempDir = File(context.cacheDir, "tv_wall_sensor_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `tvGridColumnCount selects TV-friendly columns by width`() {
        assertEquals(1, tvGridColumnCount(412f))
        assertEquals(1, tvGridColumnCount(599f))
        assertEquals(2, tvGridColumnCount(600f))
        assertEquals(2, tvGridColumnCount(959f))
        assertEquals(3, tvGridColumnCount(960f))
        assertEquals(3, tvGridColumnCount(1280f))
    }

    @Test
    fun `WallpaperHelper resolves target flags and local or content URIs`() {
        assertEquals(WallpaperManager.FLAG_SYSTEM, WallpaperHelper.resolveWallpaperFlags("home"))
        assertEquals(WallpaperManager.FLAG_SYSTEM, WallpaperHelper.resolveWallpaperFlags("SYSTEM"))
        assertEquals(WallpaperManager.FLAG_LOCK, WallpaperHelper.resolveWallpaperFlags("lock"))
        assertEquals(WallpaperManager.FLAG_LOCK, WallpaperHelper.resolveWallpaperFlags("lockscreen"))
        val both = WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        assertEquals(both, WallpaperHelper.resolveWallpaperFlags("both"))
        assertEquals(both, WallpaperHelper.resolveWallpaperFlags(""))
        assertEquals(both, WallpaperHelper.resolveWallpaperFlags(null))

        val img = File(tempDir, "wall.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(img.canonicalFile.path, WallpaperHelper.resolveWallpaperUri(img.absolutePath)?.path)
        assertEquals(img.canonicalFile.path, WallpaperHelper.resolveWallpaperUri("file://${img.absolutePath}?v=1")?.path)
        assertEquals(img.canonicalFile.path, WallpaperHelper.resolveWallpaperUri("wall.jpg", tempDir)?.path)
        assertEquals("content", WallpaperHelper.resolveWallpaperUri("content://media/external/images/media/9")?.scheme)
        assertNull(WallpaperHelper.resolveWallpaperUri(File(tempDir, "missing.jpg").absolutePath))
        assertNull(WallpaperHelper.resolveWallpaperUri("   "))
    }

    @Test
    fun `DeviceSensorHelper normalizes names, maps hardware types, and formats payloads`() {
        assertEquals("accelerometer", DeviceSensorHelper.normalizeSensorName("ACCEL"))
        assertEquals("gyroscope", DeviceSensorHelper.normalizeSensorName("gyroscope"))
        assertEquals("light", DeviceSensorHelper.normalizeSensorName("light"))
        assertEquals("proximity", DeviceSensorHelper.normalizeSensorName("prox"))
        assertEquals("magnetometer", DeviceSensorHelper.normalizeSensorName("mag"))
        assertEquals("orientation", DeviceSensorHelper.normalizeSensorName("compass"))
        assertNull(DeviceSensorHelper.normalizeSensorName("barometer"))

        assertEquals(Sensor.TYPE_ACCELEROMETER, DeviceSensorHelper.resolveHardwareSensorType("accelerometer"))
        assertEquals(Sensor.TYPE_GYROSCOPE, DeviceSensorHelper.resolveHardwareSensorType("gyroscope"))
        assertEquals(Sensor.TYPE_LIGHT, DeviceSensorHelper.resolveHardwareSensorType("light"))
        assertEquals(Sensor.TYPE_PROXIMITY, DeviceSensorHelper.resolveHardwareSensorType("proximity"))
        assertEquals(Sensor.TYPE_MAGNETIC_FIELD, DeviceSensorHelper.resolveHardwareSensorType("magnetometer"))
        assertNull(DeviceSensorHelper.resolveHardwareSensorType("orientation"))

        val accelJson = JSONObject(
            DeviceSensorHelper.formatSensorPayloadJson("accelerometer", floatArrayOf(0.5f, 9.8f, -0.2f), 3, 1234L)
        )
        assertEquals("accelerometer", accelJson.getString("type"))
        assertEquals(0.5, accelJson.getDouble("x"), 0.001)
        assertEquals(9.8, accelJson.getDouble("y"), 0.001)
        assertEquals(-0.2, accelJson.getDouble("z"), 0.001)
        assertEquals(3, accelJson.getJSONArray("values").length())

        val lightJson = JSONObject(
            DeviceSensorHelper.formatSensorPayloadJson("light", floatArrayOf(250f), 2, 5678L)
        )
        assertEquals(250.0, lightJson.getDouble("value"), 0.001)

        val oriJson = JSONObject(
            DeviceSensorHelper.formatSensorPayloadJson("orientation", floatArrayOf(180f, -15f, 2f), 3, 9999L)
        )
        assertEquals(180.0, oriJson.getDouble("azimuth"), 0.001)
        assertEquals(-15.0, oriJson.getDouble("pitch"), 0.001)
        assertEquals(2.0, oriJson.getDouble("roll"), 0.001)

        val deg = DeviceSensorHelper.computeOrientationDegrees(
            accel = floatArrayOf(0f, 0f, 9.81f),
            mag = floatArrayOf(0f, 40f, 0f),
            displayRotation = Surface.ROTATION_0
        )
        assertNotNull(deg)
        assertEquals(3, deg!!.size)
        assertTrue(deg[0] in 0f..360f)
    }

    @Test
    fun `NativeJsBridge enforces headless guard for sensors and stops cleanly`() {
        val bridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = scope,
            isHeadlessMode = true
        )
        try {
            assertFalse(bridge.startSensor("accelerometer", "onSensor"))
            assertFalse(bridge.stopSensor("accelerometer"))
            assertTrue(bridge.stopAllSensors())
        } finally {
            bridge.cleanup()
        }
    }
}
