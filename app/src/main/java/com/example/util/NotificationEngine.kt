package com.example.util

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.HeadlessMiniAppRunner
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppActionPayload
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RichNotificationAction(
    val id: String,
    val label: String,
    val replyPlaceholder: String = "",
    val mode: String = "headless",
    val termuxCommand: String = "",
    val shizukuCommand: String = "",
    val dismissOnAction: Boolean = false,
    val dataJson: String = ""
)

data class RichNotificationConfig(
    val id: Int,
    val tag: String = "",
    val title: String = "MiniApp",
    val body: String = "",
    val subText: String = "",
    val silent: Boolean = false,
    val ongoing: Boolean = false,
    val autoCancel: Boolean = true,
    val onlyAlertOnce: Boolean = false,
    val accentColor: String = "",
    val canvasData: String = "",
    val expandedCanvasData: String = "",
    val imagePath: String = "",
    val largeIcon: String = "",
    val style: String = "",
    val appPath: String = "",
    val appTitle: String = "",
    val dataJson: String = "",
    val actions: List<RichNotificationAction> = emptyList(),
    val decorated: Boolean = true,
    val chronometerTargetMs: Long = 0L,
    val chronometerCountDown: Boolean = false,
    val progress: Int = -1,
    val progressMax: Int = 100,
    val progressIndeterminate: Boolean = false,
    val groupKey: String = "",
    val timeoutMs: Long = 0L,
    val lowPriority: Boolean = false,
    val hideAutoLargeIcon: Boolean = false
)

data class ScheduledNotificationRecord(
    val id: Int,
    val triggerAtMs: Long,
    val repeatIntervalMs: Long,
    val configJson: String,
    val appPath: String,
    val appTitle: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("triggerAtMs", triggerAtMs)
        put("repeatIntervalMs", repeatIntervalMs)
        put("configJson", configJson)
        put("appPath", appPath)
        put("appTitle", appTitle)
    }

    companion object {
        fun fromJson(raw: String): ScheduledNotificationRecord? {
            return try {
                val obj = JSONObject(raw)
                ScheduledNotificationRecord(
                    id = obj.getInt("id"),
                    triggerAtMs = obj.getLong("triggerAtMs"),
                    repeatIntervalMs = obj.optLong("repeatIntervalMs", 0L),
                    configJson = obj.optString("configJson", "{}"),
                    appPath = obj.optString("appPath", ""),
                    appTitle = obj.optString("appTitle", "MiniApp")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

object NotificationEngine {
    private const val TAG = "NotificationEngine"
    const val CHANNEL_ALERTS_ID = "miniapp_heads_up_alerts_v2"
    const val CHANNEL_SILENT_ID = "miniapp_silent_cards_v1"
    const val CHANNEL_PROGRESS_ID = "miniapp_live_progress_v2"
    const val CHANNEL_ALARM_ID = "miniapp_alarm_wake_v1"

    const val SCHEDULE_PREFS_NAME = "miniapp_scheduled_notifications"
    private const val SCHEDULE_KEY_PREFIX = "schedule_"
    private const val MAX_NOTIF_BITMAP_W = 1024
    private const val MAX_NOTIF_BITMAP_H = 512
    private const val MAX_NOTIF_BASE64_CHARS = 8 * 1024 * 1024

    // Tracks last notify/dismiss timestamp per notification key so Quick Reply cleanup knows if JS refreshed it
    private val mutationTimestamps = ConcurrentHashMap<String, Long>()

    private fun notifKey(tag: String?, id: Int): String = "${tag.orEmpty()}#$id"

    fun getLastMutationTime(tag: String?, id: Int): Long = mutationTimestamps[notifKey(tag, id)] ?: 0L

    private fun recordMutation(tag: String?, id: Int) {
        if (mutationTimestamps.size > 200) {
            val cutoff = System.currentTimeMillis() - 3_600_000L
            mutationTimestamps.entries.removeIf { it.value < cutoff }
        }
        mutationTimestamps[notifKey(tag, id)] = System.currentTimeMillis()
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS_ID,
                "MiniApp Alerts & Updates",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority heads-up notifications from MiniApps"
                enableVibration(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }

            val silentChannel = NotificationChannel(
                CHANNEL_SILENT_ID,
                "MiniApp Silent Cards & Trackers",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Silent rich notification cards, dashboards, and pinned trackers"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }

            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS_ID,
                "MiniApp Live Progress",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live progress bars for background tasks and downloads"
                setShowBadge(false)
            }

            val alarmChannel = NotificationChannel(
                CHANNEL_ALARM_ID,
                "MiniApp Full-Screen Alarms",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Silent high-priority lockscreen wake alarms (audio handled by alarm service or MiniApp)"
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }

            nm.createNotificationChannel(alertsChannel)
            nm.createNotificationChannel(silentChannel)
            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(alarmChannel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.canUseFullScreenIntent() == true
        } else {
            true
        }
    }

    fun openFullScreenIntentSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val intent = Intent(
            android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            Uri.parse("package:${context.packageName}")
        )
        return openSettingsSafely(context, listOf(intent))
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() == true
        } else {
            true
        }
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val intent = Intent(
            android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:${context.packageName}")
        )
        return openSettingsSafely(context, listOf(intent))
    }

    internal fun isAlarmRecordConfig(cfgObj: JSONObject?): Boolean {
        if (cfgObj == null) return false
        val mode = cfgObj.optString("mode", "").trim().lowercase(Locale.ROOT)
        return mode == "alarm" ||
            cfgObj.optBoolean("fullScreen", false) ||
            cfgObj.optBoolean("wakeScreen", false) ||
            cfgObj.optBoolean("useAlarmClock", false)
    }

    fun buildWakeWebAppPendingIntent(
        context: Context,
        notificationId: Int,
        appPath: String,
        appTitle: String,
        actionEventJson: String,
        requestCode: Int
    ): PendingIntent {
        val intent = WebAppActivity.createLaunchIntent(
            context = context,
            path = appPath,
            title = appTitle
        ).apply {
            putExtra(WebAppActivity.EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON, actionEventJson)
            putExtra(WebAppActivity.EXTRA_WAKE_LOCKSCREEN, true)
            putExtra(WebAppActivity.EXTRA_DISMISS_NOTIFICATION_ON_LAUNCH, false)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // =========================================================================
    // LEGACY / STANDARD NOTIFICATIONS (100% BACKWARD COMPATIBLE)
    // =========================================================================

    fun showNotification(
        context: Context,
        id: Int,
        title: String,
        message: String,
        appPath: String? = null,
        appTitle: String? = null
    ): Boolean {
        return try {
            ensureChannels(context)
            if (!hasNotificationPermission(context)) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted")
                return false
            }

            val contentIntent = createTapPendingIntent(
                context = context,
                notificationId = id,
                notificationTag = "",
                appPath = appPath,
                appTitle = appTitle ?: title,
                actionId = "notification_click",
                dataJson = ""
            )
            val largeIcon = loadAppIconBitmap(appPath)
            val safeSmallIcon = resolveSmallIcon(context)

            val builder = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
                .setSmallIcon(safeSmallIcon)
                .setContentTitle(title.ifBlank { appTitle ?: "MiniApp" })
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(contentIntent)

            if (largeIcon != null) {
                builder.setLargeIcon(largeIcon)
            }

            NotificationManagerCompat.from(context).notify(id, builder.build())
            recordMutation("", id)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException showing notification", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error showing notification", e)
            false
        }
    }

    fun showProgressNotification(
        context: Context,
        id: Int,
        title: String,
        message: String,
        currentProgress: Int,
        maxProgress: Int,
        indeterminate: Boolean = false,
        appPath: String? = null,
        appTitle: String? = null
    ): Boolean {
        return try {
            ensureChannels(context)
            if (!hasNotificationPermission(context)) {
                return false
            }

            val contentIntent = createTapPendingIntent(
                context = context,
                notificationId = id,
                notificationTag = "",
                appPath = appPath,
                appTitle = appTitle ?: title,
                actionId = "notification_click",
                dataJson = ""
            )
            val largeIcon = loadAppIconBitmap(appPath)
            val safeSmallIcon = R.drawable.ic_status_dot

            val isFinished = !indeterminate && maxProgress > 0 && currentProgress >= maxProgress
            val safeMax = maxProgress.coerceAtLeast(1)
            val safeCurrent = currentProgress.coerceIn(0, safeMax)

            val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
                .setSmallIcon(safeSmallIcon)
                .setContentTitle(title.ifBlank { appTitle ?: "MiniApp Task" })
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setOngoing(!isFinished)
                .setAutoCancel(isFinished)
                .setProgress(if (isFinished) 0 else safeMax, if (isFinished) 0 else safeCurrent, indeterminate)
                .setContentIntent(contentIntent)

            if (largeIcon != null) {
                builder.setLargeIcon(largeIcon)
            }

            NotificationManagerCompat.from(context).notify(id, builder.build())
            recordMutation("", id)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException showing progress notification", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error showing progress notification", e)
            false
        }
    }

    // =========================================================================
    // 1. CUSTOM-UI RICH NOTIFICATIONS (CANVAS CARDS + ACTIONS + QUICK REPLY)
    // =========================================================================

    fun parseRichConfig(
        configJson: String,
        defaultAppPath: String? = null,
        defaultAppTitle: String? = null
    ): RichNotificationConfig? {
        return try {
            val obj = JSONObject(configJson.trim())
            val tag = obj.optString("tag", "").trim()
            val id = if (obj.has("id") && !obj.isNull("id")) {
                obj.optInt("id", (System.currentTimeMillis() % 100000).toInt())
            } else if (tag.isNotBlank()) {
                abs(tag.hashCode()) % 900000 + 1000
            } else {
                (System.currentTimeMillis() % 100000).toInt()
            }

            val ongoing = obj.optBoolean("ongoing", false)
            val autoCancel = if (obj.has("autoCancel")) {
                obj.optBoolean("autoCancel", !ongoing)
            } else {
                !ongoing
            }

            val rawData = obj.opt("data")
            val dataJson = when {
                rawData == null || rawData == JSONObject.NULL -> ""
                rawData is JSONObject || rawData is JSONArray -> rawData.toString()
                else -> rawData.toString()
            }

            val actionsList = mutableListOf<RichNotificationAction>()
            val actionsArr = obj.optJSONArray("actions")
            if (actionsArr != null) {
                val limit = min(actionsArr.length(), 3)
                for (i in 0 until limit) {
                    val aObj = actionsArr.optJSONObject(i) ?: continue
                    val actionId = aObj.optString("id", "action_$i").ifBlank { "action_$i" }
                    val label = aObj.optString("label", aObj.optString("title", actionId))
                        .ifBlank { actionId }
                    val replyPlaceholder = aObj.optString("replyPlaceholder", aObj.optString("placeholder", ""))
                    val termuxCmd = aObj.optString("termuxCommand", aObj.optString("termux", ""))
                    val shizukuCmd = aObj.optString("shizukuCommand", aObj.optString("shizuku", ""))
                    val rawMode = aObj.optString("mode", "").trim().lowercase(Locale.ROOT)
                    val resolvedMode = when {
                        rawMode.isNotBlank() -> rawMode
                        termuxCmd.isNotBlank() && replyPlaceholder.isBlank() -> "termux"
                        shizukuCmd.isNotBlank() && replyPlaceholder.isBlank() -> "shizuku"
                        else -> "headless"
                    }
                    val aDataRaw = aObj.opt("data")
                    val aDataStr = when {
                        aDataRaw == null || aDataRaw == JSONObject.NULL -> dataJson
                        aDataRaw is JSONObject || aDataRaw is JSONArray -> aDataRaw.toString()
                        else -> aDataRaw.toString()
                    }
                    actionsList.add(
                        RichNotificationAction(
                            id = actionId,
                            label = label,
                            replyPlaceholder = replyPlaceholder,
                            mode = resolvedMode,
                            termuxCommand = termuxCmd,
                            shizukuCommand = shizukuCmd,
                            dismissOnAction = aObj.optBoolean("dismissOnAction", false),
                            dataJson = aDataStr
                        )
                    )
                }
            }

            val appPath = obj.optString("appPath", obj.optString("targetApp", ""))
                .ifBlank { defaultAppPath.orEmpty() }
            val appTitle = obj.optString("appTitle", "")
                .ifBlank { defaultAppTitle.orEmpty() }
                .ifBlank { "MiniApp" }

            RichNotificationConfig(
                id = id,
                tag = tag,
                title = obj.optString("title", appTitle).ifBlank { appTitle },
                body = obj.optString("body", obj.optString("message", obj.optString("text", ""))),
                subText = obj.optString("subText", ""),
                silent = obj.optBoolean("silent", false),
                ongoing = ongoing,
                autoCancel = autoCancel,
                onlyAlertOnce = obj.optBoolean("onlyAlertOnce", false),
                accentColor = obj.optString("accentColor", ""),
                canvasData = obj.optString("canvasData", ""),
                expandedCanvasData = obj.optString("expandedCanvasData", ""),
                imagePath = obj.optString("imagePath", obj.optString("image", "")),
                largeIcon = obj.optString("largeIcon", ""),
                style = obj.optString("style", "").trim().lowercase(Locale.ROOT),
                appPath = appPath,
                appTitle = appTitle,
                dataJson = dataJson,
                actions = actionsList,
                decorated = obj.optBoolean("decorated", true),
                chronometerTargetMs = obj.optLong("chronometerTargetMs", 0L).coerceAtLeast(0L),
                chronometerCountDown = obj.optBoolean("chronometerCountDown", false),
                progress = if (obj.has("progress") && !obj.isNull("progress")) obj.optInt("progress", -1) else -1,
                progressMax = obj.optInt("progressMax", 100).coerceAtLeast(1),
                progressIndeterminate = obj.optBoolean("progressIndeterminate", false),
                groupKey = obj.optString("groupKey", "").trim(),
                timeoutMs = obj.optLong("timeoutMs", 0L).coerceAtLeast(0L),
                lowPriority = obj.optBoolean("lowPriority", false),
                hideAutoLargeIcon = obj.optBoolean("hideAutoLargeIcon", false)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed parsing RichNotificationConfig JSON", e)
            null
        }
    }

    fun showRichNotification(
        context: Context,
        configJson: String,
        defaultAppPath: String? = null,
        defaultAppTitle: String? = null
    ): Boolean {
        val config = parseRichConfig(configJson, defaultAppPath, defaultAppTitle) ?: return false
        return showRichNotification(context, config)
    }

    fun showRichNotification(context: Context, config: RichNotificationConfig): Boolean {
        return try {
            ensureChannels(context)
            if (!hasNotificationPermission(context)) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted")
                return false
            }

            val channelId = when {
                config.lowPriority -> CHANNEL_PROGRESS_ID
                config.silent -> CHANNEL_SILENT_ID
                else -> CHANNEL_ALERTS_ID
            }
            val contentIntent = createTapPendingIntent(
                context = context,
                notificationId = config.id,
                notificationTag = config.tag,
                appPath = config.appPath,
                appTitle = config.appTitle.ifBlank { config.title },
                actionId = "notification_click",
                dataJson = config.dataJson
            )

            val safeSmallIcon = resolveSmallIcon(context)
            val builder = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(safeSmallIcon)
                .setContentTitle(config.title)
                .setContentText(config.body)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(config.ongoing)
                .setAutoCancel(config.autoCancel)
                .setOnlyAlertOnce(config.onlyAlertOnce)
                .setContentIntent(contentIntent)

            if (config.subText.isNotBlank()) {
                builder.setSubText(config.subText)
            }

            if (config.groupKey.isNotBlank()) {
                builder.setGroup(config.groupKey)
            }

            if (config.timeoutMs > 0L) {
                builder.setTimeoutAfter(config.timeoutMs)
            }

            if (config.chronometerTargetMs > 0L) {
                builder.setShowWhen(true)
                builder.setWhen(config.chronometerTargetMs)
                builder.setUsesChronometer(true)
                builder.setChronometerCountDown(config.chronometerCountDown)
            }

            if (config.progress >= 0 || config.progressIndeterminate) {
                builder.setProgress(
                    if (config.progressIndeterminate) 0 else config.progressMax.coerceAtLeast(1),
                    if (config.progressIndeterminate) 0 else config.progress.coerceIn(0, config.progressMax.coerceAtLeast(1)),
                    config.progressIndeterminate
                )
            }

            if (config.lowPriority) {
                builder.setSilent(true)
                builder.setPriority(NotificationCompat.PRIORITY_LOW)
            } else if (config.silent) {
                builder.setSilent(true)
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
            } else {
                builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                builder.setDefaults(NotificationCompat.DEFAULT_ALL)
            }

            if (config.accentColor.isNotBlank()) {
                parseColorSafe(config.accentColor)?.let { builder.setColor(it) }
            }

            // Custom Canvas / Visual Card rendering via RemoteViews with BigPictureStyle fallback
            val primaryCardBitmap = when {
                config.canvasData.isNotBlank() -> decodeNotificationBitmap(
                    config.canvasData, config.appPath, MAX_NOTIF_BITMAP_W, MAX_NOTIF_BITMAP_H
                )
                config.imagePath.isNotBlank() -> decodeNotificationBitmap(
                    config.imagePath, config.appPath, MAX_NOTIF_BITMAP_W, MAX_NOTIF_BITMAP_H
                )
                else -> null
            }

            val expandedCardBitmap = if (config.expandedCanvasData.isNotBlank()) {
                decodeNotificationBitmap(
                    config.expandedCanvasData, config.appPath, MAX_NOTIF_BITMAP_W, MAX_NOTIF_BITMAP_H
                ) ?: primaryCardBitmap
            } else {
                primaryCardBitmap
            }

            // Large icon: explicit largeIcon, or app icon fallback ONLY when no custom canvas card owns the layout
            val shouldFallbackIcon = primaryCardBitmap == null && !config.hideAutoLargeIcon
            val largeIconBitmap = when {
                config.largeIcon.isNotBlank() -> decodeNotificationBitmap(config.largeIcon, config.appPath, 256, 256)
                shouldFallbackIcon -> loadAppIconBitmap(config.appPath)
                else -> null
            }
            if (largeIconBitmap != null) {
                builder.setLargeIcon(largeIconBitmap)
            }

            if (primaryCardBitmap != null) {
                if (config.style == "bigpicture") {
                    builder.setStyle(
                        NotificationCompat.BigPictureStyle()
                            .bigPicture(expandedCardBitmap ?: primaryCardBitmap)
                            .setBigContentTitle(config.title)
                            .setSummaryText(config.body)
                    )
                } else {
                    try {
                        val collapsedRv = RemoteViews(context.packageName, R.layout.notification_canvas_collapsed).apply {
                            setImageViewBitmap(R.id.notification_canvas_image, primaryCardBitmap)
                        }
                        val expandedRv = RemoteViews(context.packageName, R.layout.notification_canvas_expanded).apply {
                            setImageViewBitmap(
                                R.id.notification_canvas_expanded_image,
                                expandedCardBitmap ?: primaryCardBitmap
                            )
                        }
                        if (config.decorated) {
                            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                        }
                        builder.setCustomContentView(collapsedRv)
                        builder.setCustomBigContentView(expandedRv)
                    } catch (rvErr: Exception) {
                        Log.w(TAG, "Custom RemoteViews card failed; falling back to BigPictureStyle", rvErr)
                        builder.setStyle(
                            NotificationCompat.BigPictureStyle()
                                .bigPicture(expandedCardBitmap ?: primaryCardBitmap)
                                .setBigContentTitle(config.title)
                                .setSummaryText(config.body)
                        )
                    }
                }
            } else if (config.body.isNotBlank()) {
                builder.setStyle(NotificationCompat.BigTextStyle().bigText(config.body))
            }

            // Up to 3 dynamic action buttons & inline Quick Reply (RemoteInput)
            config.actions.take(3).forEachIndexed { index, action ->
                val actionPendingIntent = createNotificationActionPendingIntent(
                    context = context,
                    config = config,
                    action = action,
                    actionIndex = index
                )
                val actionBuilder = NotificationCompat.Action.Builder(
                    0,
                    action.label,
                    actionPendingIntent
                )

                if (action.replyPlaceholder.isNotBlank()) {
                    val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY)
                        .setLabel(action.replyPlaceholder)
                        .build()
                    actionBuilder.addRemoteInput(remoteInput)
                    actionBuilder.setAllowGeneratedReplies(true)
                }

                builder.addAction(actionBuilder.build())
            }

            val nm = NotificationManagerCompat.from(context)
            if (config.tag.isNotBlank()) {
                nm.notify(config.tag, config.id, builder.build())
            } else {
                nm.notify(config.id, builder.build())
            }
            recordMutation(config.tag, config.id)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException showing rich notification", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error showing rich notification", e)
            false
        }
    }

    private fun createNotificationActionPendingIntent(
        context: Context,
        config: RichNotificationConfig,
        action: RichNotificationAction,
        actionIndex: Int
    ): PendingIntent {
        val requestCode = abs((config.id * 31 + config.tag.hashCode() * 7 + actionIndex + 100003)) % 1_000_000
        val hasReply = action.replyPlaceholder.isNotBlank()

        // Android 12+ notification trampoline compliance: direct Activity PendingIntent for `mode == "open"` without RemoteInput
        if (action.mode == "open" && !hasReply) {
            return createTapPendingIntent(
                context = context,
                notificationId = config.id,
                notificationTag = config.tag,
                appPath = config.appPath,
                appTitle = config.appTitle.ifBlank { config.title },
                actionId = action.id,
                dataJson = action.dataJson.ifBlank { config.dataJson },
                requestCodeOverride = requestCode,
                dismissOnLaunch = action.dismissOnAction || config.autoCancel
            )
        }

        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = NotificationActionReceiver.ACTION_NOTIFICATION_BUTTON
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, config.id)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_TAG, config.tag)
            putExtra(NotificationActionReceiver.EXTRA_ACTION_ID, action.id)
            putExtra(NotificationActionReceiver.EXTRA_ACTION_MODE, action.mode)
            putExtra(NotificationActionReceiver.EXTRA_TERMUX_CMD, action.termuxCommand)
            putExtra(NotificationActionReceiver.EXTRA_SHIZUKU_CMD, action.shizukuCommand)
            putExtra(NotificationActionReceiver.EXTRA_DISMISS_ON_ACTION, action.dismissOnAction)
            putExtra(NotificationActionReceiver.EXTRA_AUTO_CANCEL, config.autoCancel)
            putExtra(NotificationActionReceiver.EXTRA_DATA_JSON, action.dataJson.ifBlank { config.dataJson })
            putExtra(NotificationActionReceiver.EXTRA_APP_PATH, config.appPath)
            putExtra(NotificationActionReceiver.EXTRA_APP_TITLE, config.appTitle.ifBlank { config.title })
            putExtra(NotificationActionReceiver.EXTRA_HAS_REPLY, hasReply)
        }

        val flags = if (hasReply) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        }

        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    // =========================================================================
    // 2. SCHEDULED & RECURRING NOTIFICATIONS (SharedPreferences + AlarmManager)
    // =========================================================================

    fun scheduleNotification(
        context: Context,
        configJson: String,
        defaultAppPath: String? = null,
        defaultAppTitle: String? = null
    ): Boolean {
        return try {
            val obj = JSONObject(configJson.trim())
            val tag = obj.optString("tag", "").trim()
            val id = if (obj.has("id") && !obj.isNull("id")) {
                obj.optInt("id", (System.currentTimeMillis() % 100000).toInt())
            } else if (tag.isNotBlank()) {
                abs(tag.hashCode()) % 900000 + 1000
            } else {
                (System.currentTimeMillis() % 100000).toInt()
            }
            obj.put("id", id)

            val now = System.currentTimeMillis()
            val explicitTrigger = obj.optLong("triggerAtMs", -1L)
            val delayMs = obj.optLong("delayMs", -1L)
            val triggerAtMs = when {
                explicitTrigger > 0L -> explicitTrigger
                delayMs >= 0L -> now + delayMs
                else -> return false
            }

            val repeatIntervalMs = obj.optLong("repeatIntervalMs", 0L).coerceAtLeast(0L)
            val appPath = obj.optString("appPath", obj.optString("targetApp", ""))
                .ifBlank { defaultAppPath.orEmpty() }
            val appTitle = obj.optString("appTitle", "")
                .ifBlank { defaultAppTitle.orEmpty() }
                .ifBlank { "MiniApp" }
            if (appPath.isNotBlank()) obj.put("appPath", appPath)
            if (appTitle.isNotBlank()) obj.put("appTitle", appTitle)

            val record = ScheduledNotificationRecord(
                id = id,
                triggerAtMs = triggerAtMs,
                repeatIntervalMs = repeatIntervalMs,
                configJson = obj.toString(),
                appPath = appPath,
                appTitle = appTitle
            )

            saveScheduledRecord(context, record)
            scheduleAlarmForRecord(context, record)
            true
        } catch (e: Exception) {
            Log.e(TAG, "scheduleNotification failed", e)
            false
        }
    }

    fun scheduleAlarm(
        context: Context,
        configJson: String,
        defaultAppPath: String? = null,
        defaultAppTitle: String? = null
    ): Boolean {
        return try {
            val obj = JSONObject(configJson.trim())
            if (!obj.has("fullScreen")) obj.put("fullScreen", true)
            if (!obj.has("wakeScreen")) obj.put("wakeScreen", true)
            if (!obj.has("useAlarmClock")) obj.put("useAlarmClock", true)
            if (obj.optString("mode", "").isBlank()) obj.put("mode", "alarm")
            scheduleNotification(context, obj.toString(), defaultAppPath, defaultAppTitle)
        } catch (e: Exception) {
            Log.e(TAG, "scheduleAlarm failed", e)
            false
        }
    }

    fun cancelScheduledNotification(context: Context, id: Int): Boolean {
        return try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pi = createScheduledAlarmPendingIntent(context, id, createIfMissing = false)
            if (pi != null) {
                alarmManager?.cancel(pi)
                pi.cancel()
            }
            removeScheduledRecord(context, id)
            true
        } catch (e: Exception) {
            Log.e(TAG, "cancelScheduledNotification failed for id=$id", e)
            false
        }
    }

    fun cancelAlarm(context: Context, id: Int): Boolean {
        com.example.alarm.AlarmRingService.stopIfMatching(context, id)
        return cancelScheduledNotification(context, id)
    }

    fun getScheduledNotifications(context: Context): List<ScheduledNotificationRecord> {
        val prefs = context.getSharedPreferences(SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
        val result = mutableListOf<ScheduledNotificationRecord>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(SCHEDULE_KEY_PREFIX) && value is String) {
                ScheduledNotificationRecord.fromJson(value)?.let { result.add(it) }
            }
        }
        return result.sortedBy { it.triggerAtMs }
    }

    fun getScheduledNotificationsJson(context: Context): String {
        val arr = JSONArray()
        for (rec in getScheduledNotifications(context)) {
            arr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("triggerAtMs", rec.triggerAtMs)
                    put("repeatIntervalMs", rec.repeatIntervalMs)
                    put("appPath", rec.appPath)
                    put("appTitle", rec.appTitle)
                }
            )
        }
        return arr.toString()
    }

    fun handleScheduledAlarmFired(
        context: Context,
        scheduleId: Int,
        onAsyncComplete: (() -> Unit)? = null
    ): Boolean {
        val record = loadScheduledRecord(context, scheduleId) ?: return false
        val cfgObj = runCatching { JSONObject(record.configJson) }.getOrNull()
        val schedMode = cfgObj?.optString("mode", "").orEmpty().trim().lowercase(Locale.ROOT)
        val triggerActionId = cfgObj?.optString("triggerActionId", "scheduled_refresh").orEmpty().ifBlank { "scheduled_refresh" }
        var dispatchedAsync = false

        if (schedMode == "headless" && record.appPath.isNotBlank()) {
            val resolvedUrl = ShortcutHelper.resolveLaunchUrl(context, record.appPath, record.appPath)
            if (resolvedUrl.isNotBlank()) {
                val rawData = cfgObj?.opt("data")
                val dataStr = if (rawData == null || rawData == JSONObject.NULL) "" else rawData.toString()
                val payload = MiniAppActionPayload(
                    actionId = triggerActionId,
                    notificationId = record.id,
                    notificationTag = cfgObj?.optString("tag", "").orEmpty(),
                    source = "scheduled_alarm",
                    dataJson = dataStr,
                    appPath = resolvedUrl,
                    appTitle = record.appTitle
                )
                if (!LiveMiniAppHostRegistry.dispatchActionToLiveWebView(resolvedUrl, payload.toEventJsonString())) {
                    dispatchedAsync = true
                    HeadlessMiniAppRunner.runAction(
                        context = context,
                        payload = payload,
                        timeoutMs = HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS,
                        onComplete = { onAsyncComplete?.invoke() }
                    )
                }
            }
        } else if (isAlarmRecordConfig(cfgObj)) {
            val title = cfgObj?.optString("title", record.appTitle).orEmpty().ifBlank { record.appTitle }
            val body = cfgObj?.optString("body", cfgObj.optString("message", "")).orEmpty()
            val audioPath = cfgObj?.optString("audioPath", cfgObj.optString("soundPath", "")).orEmpty()
            val fullScreen = cfgObj?.optBoolean("fullScreen", false) == true ||
                cfgObj?.optBoolean("wakeScreen", false) == true
            val loop = cfgObj?.optBoolean("loop", true) ?: true
            val vibrate = cfgObj?.optBoolean("vibrate", true) ?: true
            val maxDurationMs = cfgObj?.optLong("maxDurationMs", 5L * 60L * 1000L) ?: (5L * 60L * 1000L)
            val actionId = cfgObj?.optString("triggerActionId", "alarm_fired").orEmpty().ifBlank { "alarm_fired" }
            val rawData = cfgObj?.opt("data")
            val dataStr = if (rawData == null || rawData == JSONObject.NULL) "" else rawData.toString()
            val resolvedUrl = if (record.appPath.isNotBlank()) {
                ShortcutHelper.resolveLaunchUrl(context, record.appPath, record.appPath)
            } else {
                ""
            }

            if (resolvedUrl.isNotBlank()) {
                val payload = MiniAppActionPayload(
                    actionId = actionId,
                    notificationId = record.id,
                    notificationTag = cfgObj?.optString("tag", "").orEmpty(),
                    source = "alarm",
                    dataJson = dataStr,
                    appPath = resolvedUrl,
                    appTitle = record.appTitle
                )
                LiveMiniAppHostRegistry.dispatchActionToLiveWebView(resolvedUrl, payload.toEventJsonString())
            }

            if (audioPath.isNotBlank() || schedMode == "alarm") {
                com.example.alarm.AlarmRingService.start(
                    context = context,
                    notificationId = record.id,
                    title = title,
                    body = body,
                    audioPath = audioPath,
                    loop = loop,
                    vibrate = vibrate,
                    maxDurationMs = maxDurationMs,
                    appPath = resolvedUrl.ifBlank { record.appPath },
                    appTitle = record.appTitle,
                    dataJson = dataStr,
                    actionId = actionId,
                    fullScreen = fullScreen
                )
            } else {
                showFullScreenWakeNotification(
                    context = context,
                    notificationId = record.id,
                    title = title,
                    body = body,
                    silent = cfgObj?.optBoolean("silent", false) == true,
                    appPath = resolvedUrl.ifBlank { record.appPath },
                    appTitle = record.appTitle,
                    dataJson = dataStr,
                    actionId = actionId
                )
            }
        } else {
            showRichNotification(
                context = context,
                configJson = record.configJson,
                defaultAppPath = record.appPath,
                defaultAppTitle = record.appTitle
            )
        }

        if (record.repeatIntervalMs > 0L) {
            val now = System.currentTimeMillis()
            val interval = record.repeatIntervalMs
            val nextTrigger = computeNextFutureTrigger(record.triggerAtMs, interval, now)
            val updated = record.copy(triggerAtMs = nextTrigger)
            saveScheduledRecord(context, updated)
            scheduleAlarmForRecord(context, updated)
        } else {
            removeScheduledRecord(context, scheduleId)
        }
        return dispatchedAsync
    }

    private fun showFullScreenWakeNotification(
        context: Context,
        notificationId: Int,
        title: String,
        body: String,
        silent: Boolean,
        appPath: String,
        appTitle: String,
        dataJson: String,
        actionId: String
    ): Boolean {
        return try {
            ensureChannels(context)
            if (!hasNotificationPermission(context)) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted for full-screen alarm")
                return false
            }
            val channelId = if (silent) CHANNEL_ALARM_ID else CHANNEL_ALERTS_ID
            val builder = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(resolveSmallIcon(context))
                .setContentTitle(title.ifBlank { appTitle })
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)

            if (appPath.isNotBlank()) {
                val payload = MiniAppActionPayload(
                    actionId = actionId,
                    notificationId = notificationId,
                    widgetId = -1,
                    source = "alarm",
                    dataJson = dataJson,
                    appPath = appPath,
                    appTitle = appTitle
                )
                val wakePi = buildWakeWebAppPendingIntent(
                    context = context,
                    notificationId = notificationId,
                    appPath = appPath,
                    appTitle = appTitle,
                    actionEventJson = payload.toEventJsonString(),
                    requestCode = 930_000 + (abs(notificationId) % 30_000)
                )
                builder.setContentIntent(wakePi)
                builder.setFullScreenIntent(wakePi, true)
            }
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
            recordMutation("", notificationId)
            true
        } catch (e: Exception) {
            Log.e(TAG, "showFullScreenWakeNotification failed", e)
            false
        }
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val records = getScheduledNotifications(context)
        for (record in records) {
            when {
                record.repeatIntervalMs > 0L -> {
                    val targetTime = if (record.triggerAtMs <= now) {
                        computeNextFutureTrigger(record.triggerAtMs, record.repeatIntervalMs, now)
                    } else {
                        record.triggerAtMs
                    }
                    val updated = record.copy(triggerAtMs = targetTime)
                    saveScheduledRecord(context, updated)
                    scheduleAlarmForRecord(context, updated)
                }
                record.triggerAtMs > now -> {
                    scheduleAlarmForRecord(context, record)
                }
                else -> {
                    val cfgObj = runCatching { JSONObject(record.configJson) }.getOrNull()
                    val schedMode = cfgObj?.optString("mode", "").orEmpty().trim().lowercase(Locale.ROOT)
                    val isAlarm = isAlarmRecordConfig(cfgObj)
                    // Avoid firing stale full-screen alarms hours after reboot; skip headless ghost notifications
                    val maxLateMs = if (isAlarm) 10L * 60L * 1000L else 24L * 60L * 60L * 1000L
                    if (schedMode != "headless" && now - record.triggerAtMs <= maxLateMs) {
                        if (isAlarm) {
                            handleScheduledAlarmFired(context, record.id)
                        } else {
                            showRichNotification(
                                context = context,
                                configJson = record.configJson,
                                defaultAppPath = record.appPath,
                                defaultAppTitle = record.appTitle
                            )
                        }
                    }
                    removeScheduledRecord(context, record.id)
                }
            }
        }
    }

    internal fun computeNextFutureTrigger(baseTriggerMs: Long, intervalMs: Long, nowMs: Long): Long {
        if (intervalMs <= 0L) return baseTriggerMs
        if (baseTriggerMs > nowMs) return baseTriggerMs
        val elapsed = nowMs - baseTriggerMs
        val steps = (elapsed / intervalMs) + 1L
        return baseTriggerMs + steps * intervalMs
    }

    private fun scheduleAlarmForRecord(context: Context, record: ScheduledNotificationRecord) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = createScheduledAlarmPendingIntent(context, record.id, createIfMissing = true) ?: return
        val triggerAt = record.triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 500L)
        val cfgObj = runCatching { JSONObject(record.configJson) }.getOrNull()
        val useAlarmClock = isAlarmRecordConfig(cfgObj)

        try {
            val canExact = canScheduleExactAlarms(context)
            if (useAlarmClock && canExact) {
                val showIntent = if (record.appPath.isNotBlank()) {
                    val resolvedUrl = ShortcutHelper.resolveLaunchUrl(context, record.appPath, record.appPath)
                    buildWakeWebAppPendingIntent(
                        context = context,
                        notificationId = record.id,
                        appPath = resolvedUrl,
                        appTitle = record.appTitle,
                        actionEventJson = "",
                        requestCode = 880_000 + (abs(record.id) % 20_000)
                    )
                } else {
                    pi
                }
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent), pi)
            } else if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "Exact alarm denied; falling back to setAndAllowWhileIdle for id=${record.id}", se)
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (e: Exception) {
                Log.e(TAG, "Fallback inexact alarm failed for id=${record.id}", e)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error scheduling alarm for id=${record.id}", e)
        }
    }

    private fun createScheduledAlarmPendingIntent(
        context: Context,
        scheduleId: Int,
        createIfMissing: Boolean
    ): PendingIntent? {
        val intent = Intent(context, ScheduledNotificationReceiver::class.java).apply {
            action = ScheduledNotificationReceiver.ACTION_FIRE_SCHEDULED_NOTIFICATION
            putExtra(ScheduledNotificationReceiver.EXTRA_SCHEDULE_ID, scheduleId)
        }
        val baseFlag = if (createIfMissing) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        val flags = baseFlag or PendingIntent.FLAG_IMMUTABLE
        val reqCode = 700_000 + (abs(scheduleId) % 200_000)
        return PendingIntent.getBroadcast(context, reqCode, intent, flags)
    }

    private fun saveScheduledRecord(context: Context, record: ScheduledNotificationRecord) {
        val prefs = context.getSharedPreferences(SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("$SCHEDULE_KEY_PREFIX${record.id}", record.toJson().toString()).apply()
    }

    private fun loadScheduledRecord(context: Context, id: Int): ScheduledNotificationRecord? {
        val prefs = context.getSharedPreferences(SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("$SCHEDULE_KEY_PREFIX$id", null) ?: return null
        return ScheduledNotificationRecord.fromJson(raw)
    }

    private fun removeScheduledRecord(context: Context, id: Int) {
        val prefs = context.getSharedPreferences(SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove("$SCHEDULE_KEY_PREFIX$id").apply()
    }

    // =========================================================================
    // DISMISSAL & HELPERS
    // =========================================================================

    fun dismissNotification(context: Context, id: Int): Boolean {
        return try {
            NotificationManagerCompat.from(context).cancel(id)
            recordMutation("", id)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error dismissing notification $id", e)
            false
        }
    }

    fun dismissNotification(context: Context, tag: String?, id: Int): Boolean {
        return try {
            val nm = NotificationManagerCompat.from(context)
            if (!tag.isNullOrBlank()) {
                nm.cancel(tag, id)
            } else {
                nm.cancel(id)
            }
            recordMutation(tag, id)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error dismissing notification tag=$tag id=$id", e)
            false
        }
    }

    fun dismissAllNotifications(context: Context): Boolean {
        return try {
            NotificationManagerCompat.from(context).cancelAll()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error dismissing all notifications", e)
            false
        }
    }

    private fun resolveSmallIcon(context: Context): Int {
        return R.drawable.ic_status_dot
    }

    private fun parseColorSafe(hex: String): Int? {
        return try {
            if (hex.isBlank()) null else Color.parseColor(hex.trim())
        } catch (_: Exception) {
            null
        }
    }

    private fun createTapPendingIntent(
        context: Context,
        notificationId: Int,
        notificationTag: String,
        appPath: String?,
        appTitle: String?,
        actionId: String,
        dataJson: String,
        requestCodeOverride: Int? = null,
        dismissOnLaunch: Boolean = false
    ): PendingIntent {
        val resolvedUrl = if (!appPath.isNullOrBlank()) {
            ShortcutHelper.resolveLaunchUrl(context, appPath, appPath)
        } else {
            ""
        }

        val payload = MiniAppActionPayload(
            actionId = actionId,
            replyText = "",
            notificationId = notificationId,
            notificationTag = notificationTag,
            widgetId = -1,
            source = "notification",
            dataJson = dataJson,
            appPath = resolvedUrl,
            appTitle = appTitle ?: "MiniApp"
        )

        val intent = if (resolvedUrl.isNotBlank()) {
            WebAppActivity.createLaunchIntent(
                context = context,
                path = resolvedUrl,
                title = appTitle ?: "MiniApp"
            ).apply {
                putExtra(WebAppActivity.EXTRA_NOTIFICATION_ID, notificationId)
                if (notificationTag.isNotBlank()) {
                    putExtra(WebAppActivity.EXTRA_NOTIFICATION_TAG, notificationTag)
                }
                putExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON, payload.toEventJsonString())
                if (dismissOnLaunch) {
                    putExtra(WebAppActivity.EXTRA_DISMISS_NOTIFICATION_ON_LAUNCH, true)
                }
            }
        } else {
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }

        val reqCode = requestCodeOverride ?: (((notificationTag.hashCode() * 31 + notificationId) and 0x7fffffff) % 400_000 + 50_000)
        return PendingIntent.getActivity(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun loadAppIconBitmap(appPath: String?): Bitmap? {
        if (appPath.isNullOrBlank()) return null
        return try {
            val iconFile = ShortcutHelper.findDefaultIconFile(appPath) ?: return null
            if (iconFile.exists() && iconFile.canRead()) {
                decodeNotificationBitmap(iconFile.absolutePath, appPath, 256, 256)
            } else null
        } catch (e: Exception) {
            null
        }
    }

    fun decodeNotificationBitmap(
        rawSource: String,
        appPath: String?,
        maxW: Int,
        maxH: Int
    ): Bitmap? {
        val trimmed = rawSource.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val decoded = if (trimmed.startsWith("data:image", ignoreCase = true) || trimmed.length > 512) {
                val base64Part = if (trimmed.contains("base64,")) {
                    trimmed.substringAfter("base64,")
                } else {
                    trimmed
                }
                if (base64Part.length > MAX_NOTIF_BASE64_CHARS) return null
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH)
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } else {
                val clean = trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
                val file = if (clean.startsWith("/")) {
                    File(clean)
                } else {
                    val appClean = appPath.orEmpty().removePrefix("file://").substringBefore("?").substringBefore("#")
                    val appFile = File(appClean)
                    val baseDir = if (appFile.isDirectory) appFile else appFile.parentFile
                    if (baseDir != null) File(baseDir, clean) else File(clean)
                }
                if (!file.exists() || !file.canRead()) return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH)
                BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } ?: return null

            scaleBitmapWithinBounds(decoded, maxW, maxH)
        } catch (_: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "decodeNotificationBitmap failed", e)
            null
        }
    }

    private fun calculateInSampleSize(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Int {
        var sample = 1
        if (srcW <= 0 || srcH <= 0) return 1
        while (srcW / (sample * 2) >= maxW && srcH / (sample * 2) >= maxH) {
            sample *= 2
        }
        return sample
    }

    private fun scaleBitmapWithinBounds(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (src.width <= maxW && src.height <= maxH) return src
        val ratio = min(maxW.toFloat() / max(1, src.width), maxH.toFloat() / max(1, src.height))
        val targetW = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (src.height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        if (scaled !== src) src.recycle()
        return scaled
    }
}
