package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.RemoteInput
import com.example.WebAppActivity
import com.example.bridge.HeadlessMiniAppRunner
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppActionPayload
import com.example.bridge.ShizukuBridge
import com.example.bridge.TermuxBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles Notification Action Buttons & Inline Quick Reply (`RemoteInput`) submissions
 * without flashing UI when `mode == "headless"` or `"silent"`.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "NotificationActionRcv"
        const val ACTION_NOTIFICATION_BUTTON = "com.omer.miniapprunner.NOTIFICATION_ACTION_BUTTON"
        const val KEY_TEXT_REPLY = "key_miniapp_quick_reply"

        const val EXTRA_NOTIFICATION_ID = "extra_notif_id"
        const val EXTRA_NOTIFICATION_TAG = "extra_notif_tag"
        const val EXTRA_ACTION_ID = "extra_action_id"
        const val EXTRA_ACTION_MODE = "extra_action_mode"
        const val EXTRA_TERMUX_CMD = "extra_termux_cmd"
        const val EXTRA_SHIZUKU_CMD = "extra_shizuku_cmd"
        const val EXTRA_DISMISS_ON_ACTION = "extra_dismiss_on_action"
        const val EXTRA_AUTO_CANCEL = "extra_auto_cancel"
        const val EXTRA_DATA_JSON = "extra_data_json"
        const val EXTRA_APP_PATH = "extra_app_path"
        const val EXTRA_APP_TITLE = "extra_app_title"
        const val EXTRA_HAS_REPLY = "extra_has_reply"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_NOTIFICATION_BUTTON) return

        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val notificationTag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG).orEmpty()
        val actionId = intent.getStringExtra(EXTRA_ACTION_ID).orEmpty()
        val mode = intent.getStringExtra(EXTRA_ACTION_MODE).orEmpty().ifBlank { "headless" }
        val termuxCmd = intent.getStringExtra(EXTRA_TERMUX_CMD).orEmpty()
        val shizukuCmd = intent.getStringExtra(EXTRA_SHIZUKU_CMD).orEmpty()
        val dismissOnAction = intent.getBooleanExtra(EXTRA_DISMISS_ON_ACTION, false)
        val autoCancel = intent.getBooleanExtra(EXTRA_AUTO_CANCEL, false)
        val dataJson = intent.getStringExtra(EXTRA_DATA_JSON).orEmpty()
        val appPath = intent.getStringExtra(EXTRA_APP_PATH).orEmpty()
        val appTitle = intent.getStringExtra(EXTRA_APP_TITLE).orEmpty().ifBlank { "MiniApp" }
        val hasReply = intent.getBooleanExtra(EXTRA_HAS_REPLY, false)

        val remoteInputBundle = RemoteInput.getResultsFromIntent(intent)
        val replyText = remoteInputBundle?.getCharSequence(KEY_TEXT_REPLY)?.toString().orEmpty()

        Log.d(TAG, "Action received: id=$actionId mode=$mode notifId=$notificationId hasReply=${replyText.isNotEmpty()}")

        if (dismissOnAction && notificationId >= 0) {
            NotificationEngine.dismissNotification(context, notificationTag, notificationId)
        }

        // Execute optional Termux command if provided
        if (termuxCmd.isNotBlank()) {
            val interpolated = termuxCmd.replace("{reply}", replyText)
            TermuxBridge.executeSilent(
                context = context,
                executable = "/data/data/com.termux/files/usr/bin/bash",
                arguments = arrayOf("-c", interpolated)
            )
        }

        // Handle Shizuku-only mode
        if (mode == "shizuku" || (shizukuCmd.isNotBlank() && mode != "headless" && mode != "open")) {
            val interpolated = shizukuCmd.replace("{reply}", replyText)
            if (interpolated.isNotBlank()) {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        ShizukuBridge.initListeners(context)
                        ShizukuBridge.executeCommand(interpolated)
                    } catch (e: Exception) {
                        Log.e(TAG, "Notification Shizuku action failed", e)
                    } finally {
                        if (hasReply && notificationId >= 0) {
                            NotificationEngine.dismissNotification(context, notificationTag, notificationId)
                        }
                        try { pendingResult.finish() } catch (_: Exception) {}
                    }
                }
                return
            }
        }

        // Pure Termux mode (no WebView boot)
        if (mode == "termux") {
            if ((hasReply || autoCancel) && notificationId >= 0) {
                NotificationEngine.dismissNotification(context, notificationTag, notificationId)
            }
            return
        }

        val resolvedAppPath = if (appPath.isNotBlank()) {
            ShortcutHelper.resolveLaunchUrl(context, appPath)
        } else {
            ""
        }

        // If `mode == "open"` with Quick Reply text, launch WebAppActivity with the action payload
        if (mode == "open") {
            if (notificationId >= 0) {
                NotificationEngine.dismissNotification(context, notificationTag, notificationId)
            }
            if (resolvedAppPath.isNotBlank()) {
                val payload = MiniAppActionPayload(
                    actionId = actionId,
                    replyText = replyText,
                    notificationId = notificationId,
                    notificationTag = notificationTag,
                    widgetId = -1,
                    source = "notification",
                    dataJson = dataJson,
                    appPath = resolvedAppPath,
                    appTitle = appTitle
                )
                try {
                    val launchIntent = WebAppActivity.createLaunchIntent(
                        context = context,
                        path = resolvedAppPath,
                        title = appTitle
                    ).apply {
                        putExtra(WebAppActivity.EXTRA_NOTIFICATION_ID, notificationId)
                        putExtra(WebAppActivity.EXTRA_NOTIFICATION_TAG, notificationTag)
                        putExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON, payload.toEventJsonString())
                    }
                    context.startActivity(launchIntent)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to open Activity from reply broadcast; falling back to headless", e)
                    dispatchHeadless(context, payload, hasReply, autoCancel)
                }
            }
            return
        }

        // `mode == "silent"` and `mode == "headless"`:
        // Never launch the Activity (`startActivity`). If the target MiniApp's WebView is already alive,
        // dispatch directly on the main thread via `evaluateJavascript` (calling `window.onMiniAppAction`
        // and dispatching `CustomEvent("miniapp_action", { detail })`) without spawning a headless WebView.
        val payload = MiniAppActionPayload(
            actionId = actionId,
            replyText = replyText,
            notificationId = notificationId,
            notificationTag = notificationTag,
            widgetId = -1,
            source = "notification",
            dataJson = dataJson,
            appPath = resolvedAppPath.ifBlank { appPath },
            appTitle = appTitle
        )

        val beforeMutationTs = NotificationEngine.getLastMutationTime(notificationTag, notificationId)
        val deliveredToLive = LiveMiniAppHostRegistry.dispatchActionToLiveWebView(
            targetAppPath = payload.appPath,
            actionEventJson = payload.toEventJsonString()
        )
        if (deliveredToLive) {
            Log.d(TAG, "Dispatched mode=$mode action=$actionId directly to live WebView")
            if (hasReply && notificationId >= 0) {
                val pendingResult = goAsync()
                Handler(Looper.getMainLooper()).postDelayed({
                    val afterMutationTs = NotificationEngine.getLastMutationTime(notificationTag, notificationId)
                    if (afterMutationTs <= beforeMutationTs) {
                        NotificationEngine.dismissNotification(context, notificationTag, notificationId)
                    }
                    try { pendingResult.finish() } catch (_: Exception) {}
                }, 900L)
            }
            return
        }

        // Target MiniApp WebView is not alive -> fall back to headless WebView execution
        dispatchHeadless(context, payload, hasReply, autoCancel)
    }

    private fun dispatchHeadless(
        context: Context,
        payload: MiniAppActionPayload,
        hasReply: Boolean,
        autoCancel: Boolean
    ) {
        val pendingResult = goAsync()
        val beforeMutationTs = NotificationEngine.getLastMutationTime(payload.notificationTag, payload.notificationId)

        HeadlessMiniAppRunner.runAction(
            context = context,
            payload = payload,
            timeoutMs = HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS,
            onComplete = {
                // If user submitted Quick Reply and JS did not update or dismiss the notification,
                // dismiss it so Android's inline reply spinner doesn't stay stuck forever.
                if (hasReply && payload.notificationId >= 0) {
                    val afterMutationTs = NotificationEngine.getLastMutationTime(
                        payload.notificationTag,
                        payload.notificationId
                    )
                    if (afterMutationTs <= beforeMutationTs) {
                        NotificationEngine.dismissNotification(context, payload.notificationTag, payload.notificationId)
                    }
                }
                try {
                    pendingResult.finish()
                } catch (_: Exception) {}
            }
        )
    }
}

/**
 * Fires persisted scheduled & recurring notifications triggered by [android.app.AlarmManager].
 */
class ScheduledNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_FIRE_SCHEDULED_NOTIFICATION = "com.omer.miniapprunner.FIRE_SCHEDULED_NOTIFICATION"
        const val EXTRA_SCHEDULE_ID = "extra_schedule_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE_SCHEDULED_NOTIFICATION) return
        val scheduleId = intent.getIntExtra(EXTRA_SCHEDULE_ID, -1)
        if (scheduleId == -1) return
        val pendingResult = goAsync()
        var isAsync = false
        try {
            isAsync = NotificationEngine.handleScheduledAlarmFired(context, scheduleId) {
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            android.util.Log.e("ScheduledNotifRcv", "Scheduled alarm failed id=$scheduleId", e)
        } finally {
            if (!isAsync) {
                try { pendingResult.finish() } catch (_: Exception) {}
            }
        }
    }
}

/**
 * Restores all persisted scheduled & recurring notifications after device reboot,
 * package update, or system clock/timezone change.
 */
class BootRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                NotificationEngine.rescheduleAll(context)
                try {
                    com.example.widget.MiniAppWidgetProvider.rescheduleAllAutoRefreshes(context)
                } catch (_: Exception) {}
                try {
                    com.example.storage.AutoBackupScheduler.schedule(context)
                } catch (_: Exception) {}
                try {
                    com.example.update.MiniAppUpdateScheduler.schedule(context)
                } catch (_: Exception) {}
            }
        }
    }
}
