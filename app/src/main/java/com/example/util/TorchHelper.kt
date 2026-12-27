package com.example.util

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log

/**
 * Thin wrapper around [CameraManager.setTorchMode] (no CAMERA permission needed on API 24+).
 * Tracks whether this instance enabled the torch so [cleanup] only turns off what it turned on.
 */
class TorchHelper(private val context: Context) {

    companion object {
        private const val TAG = "TorchHelper"
    }

    private val lock = Any()
    private var cachedCameraId: String? = null
    private var cameraIdResolved = false
    private var enabledByUs = false

    fun hasTorch(): Boolean = resolveFlashCameraId() != null

    fun setTorch(enabled: Boolean): Boolean {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val cameraId = resolveFlashCameraId() ?: return false
        return try {
            cm.setTorchMode(cameraId, enabled)
            synchronized(lock) {
                enabledByUs = enabled
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "setTorchMode($enabled) failed for camera=$cameraId", e)
            false
        }
    }

    fun cleanup() {
        val shouldTurnOff = synchronized(lock) {
            val flag = enabledByUs
            enabledByUs = false
            flag
        }
        if (shouldTurnOff) {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val cameraId = resolveFlashCameraId() ?: return
            runCatching { cm.setTorchMode(cameraId, false) }
        }
    }

    private fun resolveFlashCameraId(): String? {
        synchronized(lock) {
            if (cameraIdResolved) return cachedCameraId
        }
        val found = try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            val ids = cm?.cameraIdList.orEmpty()
            var fallbackId: String? = null
            var backId: String? = null
            for (id in ids) {
                val chars = cm?.getCameraCharacteristics(id) ?: continue
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    backId = id
                    break
                }
                if (fallbackId == null) fallbackId = id
            }
            backId ?: fallbackId
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query camera flash availability", e)
            null
        }
        synchronized(lock) {
            cachedCameraId = found
            cameraIdResolved = true
        }
        return found
    }
}
