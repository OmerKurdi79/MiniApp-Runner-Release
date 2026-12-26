package com.example.runner

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Rational
import com.example.WebAppActivity
import com.example.util.NotificationEngine
import com.example.util.ShortcutHelper
import java.io.File

/**
 * Parses MiniApp launch intents and builds clamped PiP parameters, extracted from [WebAppActivity].
 */
object RunnerLaunchHelper {
    private const val TAG = "RunnerLaunchHelper"

    data class LaunchTarget(
        val appPath: String,
        val title: String,
        val sharedText: String,
        val sharedSubject: String,
        val pendingActionJson: String,
        val hasPendingAction: Boolean
    )

    fun extractLaunchTarget(
        context: Context,
        intent: Intent?,
        existingSharedText: String,
        existingSharedSubject: String,
        existingPendingActionJson: String,
        existingHasPendingAction: Boolean
    ): LaunchTarget {
        val rawPath = intent?.getStringExtra(WebAppActivity.EXTRA_APP_PATH)
            ?: intent?.dataString
            ?: ""

        if (intent?.getBooleanExtra(WebAppActivity.EXTRA_DISMISS_NOTIFICATION_ON_LAUNCH, false) == true) {
            val notifId = intent.getIntExtra(WebAppActivity.EXTRA_NOTIFICATION_ID, -1)
            val notifTag = intent.getStringExtra(WebAppActivity.EXTRA_NOTIFICATION_TAG).orEmpty()
            if (notifId >= 0) {
                NotificationEngine.dismissNotification(context, notifTag, notifId)
            }
        }

        val incomingActionJson = intent?.getStringExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON).orEmpty()
        val pendingActionJson = if (incomingActionJson.isNotBlank()) incomingActionJson else existingPendingActionJson
        val hasPendingAction = incomingActionJson.isNotBlank() || existingHasPendingAction

        val incomingSharedText = intent?.getStringExtra(WebAppActivity.EXTRA_SHARED_TEXT)
            ?: intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: ""
        val incomingSharedSubject = intent?.getStringExtra(WebAppActivity.EXTRA_SHARED_SUBJECT)
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""

        var sharedText = if (incomingSharedText.isNotEmpty()) incomingSharedText else existingSharedText
        var sharedSubject = if (incomingSharedSubject.isNotEmpty()) incomingSharedSubject else existingSharedSubject

        if (sharedText.isEmpty() && rawPath.contains("sharedText=")) {
            try {
                val parsedUri = Uri.parse(rawPath)
                parsedUri.getQueryParameter("sharedText")?.let {
                    if (it.isNotEmpty()) sharedText = it
                }
                parsedUri.getQueryParameter("sharedSubject")?.let {
                    if (it.isNotEmpty()) sharedSubject = it
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error parsing sharedText from URI", e)
            }
        }

        var resolved = ShortcutHelper.resolveLaunchUrl(context, rawPath)
        if (sharedText.isNotEmpty() && !resolved.contains("sharedText=")) {
            resolved = ShortcutHelper.appendQueryParam(resolved, "sharedText", sharedText)
            if (sharedSubject.isNotEmpty() && !resolved.contains("sharedSubject=")) {
                resolved = ShortcutHelper.appendQueryParam(resolved, "sharedSubject", sharedSubject)
            }
        }

        val cleanFilePath = resolved.removePrefix("file://").substringBefore("?").substringBefore("#")
        val title = intent?.getStringExtra(WebAppActivity.EXTRA_APP_TITLE)
            ?: File(cleanFilePath).parentFile?.name
            ?: "MiniApp"

        return LaunchTarget(
            appPath = resolved,
            title = title,
            sharedText = sharedText,
            sharedSubject = sharedSubject,
            pendingActionJson = pendingActionJson,
            hasPendingAction = hasPendingAction
        )
    }

    fun clampPipAspectRatio(aspectW: Int, aspectH: Int): Rational {
        val safeW = if (aspectW > 0) aspectW else 16
        val safeH = if (aspectH > 0) aspectH else 9
        val ratioVal = safeW.toFloat() / safeH.toFloat()
        return when {
            ratioVal < 0.42f -> Rational(42, 100)
            ratioVal > 2.38f -> Rational(238, 100)
            else -> Rational(safeW, safeH)
        }
    }

    fun buildPipParams(aspectW: Int, aspectH: Int): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return PictureInPictureParams.Builder()
            .setAspectRatio(clampPipAspectRatio(aspectW, aspectH))
            .build()
    }
}
