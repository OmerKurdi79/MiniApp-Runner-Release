package com.example.util

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Headless helper using Android's built-in BiometricPrompt and KeyguardManager
 * device-credential prompt (zero androidx.biometric dependency, zero custom UI).
 */
object DeviceAuthHelper {

    internal fun buildAuthResultJson(
        authenticated: Boolean,
        method: String,
        error: String = ""
    ): String {
        return JSONObject().apply {
            put("ok", authenticated)
            put("authenticated", authenticated)
            put("method", method)
            if (error.isNotEmpty()) put("error", error)
        }.toString()
    }

    internal fun isBiometricManagerSuccess(code: Int): Boolean {
        return code == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun isDeviceAuthAvailable(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isDeviceSecure == true) return true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = context.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            if (bm != null && isBiometricManagerSuccess(bm.canAuthenticate(authenticators))) {
                return true
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bm = context.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
            if (bm != null && isBiometricManagerSuccess(bm.canAuthenticate())) {
                return true
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (hasLegacyBiometricHardware(context)) return true
        }
        return false
    }

    private fun hasLegacyBiometricHardware(context: Context): Boolean {
        val pm = context.packageManager
        return pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                (pm.hasSystemFeature(PackageManager.FEATURE_FACE) ||
                    pm.hasSystemFeature(PackageManager.FEATURE_IRIS)))
    }

    /**
     * Launches the platform biometric / device lock prompt on [activity].
     * Returns a [CancellationSignal] if a [BiometricPrompt] session was started, or `null`.
     */
    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onLaunchCredentialIntent: (Intent) -> Boolean,
        onResult: (authenticated: Boolean, method: String, error: String) -> Unit
    ): CancellationSignal? {
        if (activity.isFinishing || activity.isDestroyed) {
            onResult(false, "none", "Activity unavailable")
            return null
        }

        val resolvedTitle = title.trim().ifBlank { "Authentication required" }
        val resolvedSubtitle = subtitle.trim()
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isDeviceSecure = km?.isDeviceSecure == true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = activity.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            if (bm == null || !isBiometricManagerSuccess(bm.canAuthenticate(authenticators))) {
                onResult(false, "none", "Device lock or biometric not configured")
                return null
            }
            return try {
                val builder = BiometricPrompt.Builder(activity)
                    .setTitle(resolvedTitle)
                    .setAllowedAuthenticators(authenticators)
                if (resolvedSubtitle.isNotEmpty()) {
                    builder.setSubtitle(resolvedSubtitle)
                }
                val signal = CancellationSignal()
                builder.build().authenticate(
                    signal,
                    ContextCompat.getMainExecutor(activity),
                    buildAuthCallback("biometric_or_credential", onResult)
                )
                signal
            } catch (e: Exception) {
                onResult(false, "error", e.localizedMessage ?: "Authentication failed")
                null
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!isDeviceSecure) {
                val bm = activity.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
                if (bm == null || !isBiometricManagerSuccess(bm.canAuthenticate())) {
                    onResult(false, "none", "Device lock or biometric not configured")
                    return null
                }
            }
            return try {
                val builder = BiometricPrompt.Builder(activity)
                    .setTitle(resolvedTitle)
                if (resolvedSubtitle.isNotEmpty()) {
                    builder.setSubtitle(resolvedSubtitle)
                }
                if (isDeviceSecure) {
                    @Suppress("DEPRECATION")
                    builder.setDeviceCredentialAllowed(true)
                } else {
                    builder.setNegativeButton(
                        activity.getString(android.R.string.cancel),
                        ContextCompat.getMainExecutor(activity)
                    ) { _, _ -> onResult(false, "cancelled", "Cancelled by user") }
                }
                val signal = CancellationSignal()
                builder.build().authenticate(
                    signal,
                    ContextCompat.getMainExecutor(activity),
                    buildAuthCallback("biometric_or_credential", onResult)
                )
                signal
            } catch (e: Exception) {
                launchCredentialFallback(km, resolvedTitle, resolvedSubtitle, onLaunchCredentialIntent, onResult)
                null
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasLegacyBiometricHardware(activity)) {
            return try {
                val builder = BiometricPrompt.Builder(activity)
                    .setTitle(resolvedTitle)
                if (resolvedSubtitle.isNotEmpty()) {
                    builder.setSubtitle(resolvedSubtitle)
                }
                val negativeLabel = if (isDeviceSecure) "Use device lock" else activity.getString(android.R.string.cancel)
                builder.setNegativeButton(
                    negativeLabel,
                    ContextCompat.getMainExecutor(activity)
                ) { _, _ ->
                    if (isDeviceSecure) {
                        launchCredentialFallback(km, resolvedTitle, resolvedSubtitle, onLaunchCredentialIntent, onResult)
                    } else {
                        onResult(false, "cancelled", "Cancelled by user")
                    }
                }
                val signal = CancellationSignal()
                builder.build().authenticate(
                    signal,
                    ContextCompat.getMainExecutor(activity),
                    buildAuthCallback("biometric", onResult)
                )
                signal
            } catch (_: Exception) {
                launchCredentialFallback(km, resolvedTitle, resolvedSubtitle, onLaunchCredentialIntent, onResult)
                null
            }
        }

        launchCredentialFallback(km, resolvedTitle, resolvedSubtitle, onLaunchCredentialIntent, onResult)
        return null
    }

    private fun launchCredentialFallback(
        km: KeyguardManager?,
        title: String,
        subtitle: String,
        onLaunchCredentialIntent: (Intent) -> Boolean,
        onResult: (authenticated: Boolean, method: String, error: String) -> Unit
    ) {
        if (km?.isDeviceSecure != true) {
            onResult(false, "none", "Device lock or biometric not configured")
            return
        }
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent(title, subtitle.ifEmpty { null })
        if (intent == null) {
            onResult(false, "none", "Device credential prompt unavailable")
            return
        }
        if (!onLaunchCredentialIntent(intent)) {
            onResult(false, "error", "Failed to launch device lock prompt")
        }
    }

    private fun buildAuthCallback(
        method: String,
        onResult: (authenticated: Boolean, method: String, error: String) -> Unit
    ): BiometricPrompt.AuthenticationCallback {
        return object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                val resolvedMethod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    when (result?.authenticationType) {
                        BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC -> "biometric"
                        BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL -> "device_credential"
                        else -> method
                    }
                } else {
                    method
                }
                onResult(true, resolvedMethod, "")
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onResult(false, "error", errString?.toString().orEmpty().ifBlank { "Authentication error ($errorCode)" })
            }

            override fun onAuthenticationFailed() {
                // System prompt stays open and allows retry; do not terminate early.
            }
        }
    }
}
