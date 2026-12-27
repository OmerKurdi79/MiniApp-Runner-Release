package com.example.util

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Lightweight, throttled [SensorManager] wrapper for MiniApps.
 * Uses [DisplayManager] for axis remapping on orientation readings and stops cleanly
 * via [stopAllSensors] on Activity `onPause` / `onDestroy`.
 */
class DeviceSensorHelper(
    private val context: Context,
    private val onSensorData: (callbackName: String, jsonPayload: String) -> Unit
) {
    companion object {
        private const val TAG = "DeviceSensorHelper"
        private const val MIN_DISPATCH_INTERVAL_MS = 50L // ~20 Hz cap to avoid flooding WebView

        internal fun normalizeSensorName(rawType: String?): String? {
            return when (rawType?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
                "accelerometer", "accel" -> "accelerometer"
                "gyroscope", "gyro" -> "gyroscope"
                "light" -> "light"
                "proximity", "prox" -> "proximity"
                "magnetometer", "mag", "magnetic" -> "magnetometer"
                "orientation", "compass" -> "orientation"
                else -> null
            }
        }

        internal fun resolveHardwareSensorType(canonicalName: String): Int? {
            return when (canonicalName) {
                "accelerometer" -> Sensor.TYPE_ACCELEROMETER
                "gyroscope" -> Sensor.TYPE_GYROSCOPE
                "light" -> Sensor.TYPE_LIGHT
                "proximity" -> Sensor.TYPE_PROXIMITY
                "magnetometer" -> Sensor.TYPE_MAGNETIC_FIELD
                else -> null
            }
        }

        internal fun formatSensorPayloadJson(
            type: String,
            values: FloatArray,
            accuracy: Int,
            timestampNs: Long
        ): String {
            return JSONObject().apply {
                put("type", type)
                put("accuracy", accuracy)
                put("timestamp", timestampNs)
                val arr = JSONArray()
                for (v in values) {
                    arr.put(if (v.isFinite()) v.toDouble() else 0.0)
                }
                put("values", arr)
                when (type) {
                    "accelerometer", "gyroscope", "magnetometer" -> {
                        put("x", values.getOrElse(0) { 0f }.toDouble())
                        put("y", values.getOrElse(1) { 0f }.toDouble())
                        put("z", values.getOrElse(2) { 0f }.toDouble())
                    }
                    "light", "proximity" -> {
                        put("value", values.getOrElse(0) { 0f }.toDouble())
                    }
                    "orientation" -> {
                        put("azimuth", values.getOrElse(0) { 0f }.toDouble())
                        put("pitch", values.getOrElse(1) { 0f }.toDouble())
                        put("roll", values.getOrElse(2) { 0f }.toDouble())
                    }
                }
            }.toString()
        }

        internal fun computeOrientationDegrees(
            accel: FloatArray,
            mag: FloatArray,
            displayRotation: Int
        ): FloatArray? {
            val r = FloatArray(9)
            val i = FloatArray(9)
            if (!SensorManager.getRotationMatrix(r, i, accel, mag)) return null

            val remapped = FloatArray(9)
            val (axisX, axisY) = when (displayRotation) {
                Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            if (!SensorManager.remapCoordinateSystem(r, axisX, axisY, remapped)) return null

            val orientationRad = FloatArray(3)
            SensorManager.getOrientation(remapped, orientationRad)
            val azimuth = ((Math.toDegrees(orientationRad[0].toDouble()) + 360.0) % 360.0).toFloat()
            val pitch = Math.toDegrees(orientationRad[1].toDouble()).toFloat()
            val roll = Math.toDegrees(orientationRad[2].toDouble()).toFloat()
            return floatArrayOf(azimuth, pitch, roll)
        }
    }

    private val lock = Any()
    private val activeListeners = HashMap<String, SensorEventListener>()
    private val lastDispatchMs = HashMap<String, Long>()

    private fun getSensorManager(): SensorManager? =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private fun currentDisplayRotation(): Int {
        return try {
            val dm = context.getSystemService(DisplayManager::class.java)
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
    }

    fun startSensor(rawType: String?, callbackName: String?): Boolean {
        val canonical = normalizeSensorName(rawType) ?: return false
        val cb = callbackName?.trim().orEmpty()
        if (cb.isEmpty()) return false
        val sm = getSensorManager() ?: return false

        stopSensor(canonical)

        return if (canonical == "orientation") {
            startOrientationSensor(sm, cb)
        } else {
            val hwType = resolveHardwareSensorType(canonical) ?: return false
            val sensor = sm.getDefaultSensor(hwType) ?: return false
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    event ?: return
                    if (!shouldDispatch(canonical)) return
                    val payload = formatSensorPayloadJson(
                        type = canonical,
                        values = event.values,
                        accuracy = event.accuracy,
                        timestampNs = event.timestamp
                    )
                    onSensorData(cb, payload)
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            val registered = try {
                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            } catch (e: Exception) {
                Log.w(TAG, "Failed registering sensor $canonical", e)
                false
            }
            if (registered) {
                synchronized(lock) { activeListeners[canonical] = listener }
            }
            registered
        }
    }

    private fun startOrientationSensor(sm: SensorManager, callbackName: String): Boolean {
        val accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        val magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) ?: return false
        val accelValues = FloatArray(3)
        val magValues = FloatArray(3)
        var hasAccel = false
        var hasMag = false

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                event ?: return
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        System.arraycopy(event.values, 0, accelValues, 0, minOf(3, event.values.size))
                        hasAccel = true
                    }
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        System.arraycopy(event.values, 0, magValues, 0, minOf(3, event.values.size))
                        hasMag = true
                    }
                }
                if (!hasAccel || !hasMag) return
                if (!shouldDispatch("orientation")) return
                val degrees = computeOrientationDegrees(
                    accel = accelValues,
                    mag = magValues,
                    displayRotation = currentDisplayRotation()
                ) ?: return
                val payload = formatSensorPayloadJson(
                    type = "orientation",
                    values = degrees,
                    accuracy = event.accuracy,
                    timestampNs = event.timestamp
                )
                onSensorData(callbackName, payload)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        val okAccel = runCatching {
            sm.registerListener(listener, accelSensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
        val okMag = runCatching {
            sm.registerListener(listener, magSensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)

        if (okAccel && okMag) {
            synchronized(lock) { activeListeners["orientation"] = listener }
            return true
        }
        runCatching { sm.unregisterListener(listener) }
        return false
    }

    fun stopSensor(rawType: String?): Boolean {
        val canonical = normalizeSensorName(rawType) ?: return false
        val listener = synchronized(lock) {
            lastDispatchMs.remove(canonical)
            activeListeners.remove(canonical)
        } ?: return false
        val sm = getSensorManager()
        runCatching { sm?.unregisterListener(listener) }
        return true
    }

    fun stopAllSensors(): Boolean {
        val listeners = synchronized(lock) {
            val copy = activeListeners.values.toList()
            activeListeners.clear()
            lastDispatchMs.clear()
            copy
        }
        if (listeners.isEmpty()) return true
        val sm = getSensorManager()
        listeners.forEach { listener ->
            runCatching { sm?.unregisterListener(listener) }
        }
        return true
    }

    private fun shouldDispatch(canonicalName: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val prev = lastDispatchMs[canonicalName] ?: 0L
            if (now - prev < MIN_DISPATCH_INTERVAL_MS) return false
            lastDispatchMs[canonicalName] = now
            return true
        }
    }
}
