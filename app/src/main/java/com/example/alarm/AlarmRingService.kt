package com.example.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.MiniAppActionPayload
import com.example.util.NotificationEngine
import com.example.util.ShortcutHelper
import java.io.File
import kotlin.math.abs

/**
 * Headless USAGE_ALARM audio playback service.
 * Plays a custom local audio file (or system alarm fallback) bypassing silent/DND
 * with a Stop action button and optional full-screen intent pointing directly to
 * the MiniApp's own [WebAppActivity] (zero hardcoded alarm UI).
 */
class AlarmRingService : Service() {

    companion object {
        private const val TAG = "AlarmRingService"
        private const val DEFAULT_MAX_DURATION_MS = 5L * 60L * 1000L
        private const val MIN_DURATION_MS = 10_000L
        private const val MAX_DURATION_MS = 15L * 60L * 1000L
        private const val DEFAULT_NOTIFICATION_ID = 940_001

        const val ACTION_START = "com.omer.miniapprunner.ALARM_RING_START"
        const val ACTION_STOP = "com.omer.miniapprunner.ALARM_RING_STOP"

        const val EXTRA_NOTIFICATION_ID = "extra_alarm_notif_id"
        const val EXTRA_TITLE = "extra_alarm_title"
        const val EXTRA_BODY = "extra_alarm_body"
        const val EXTRA_AUDIO_PATH = "extra_alarm_audio_path"
        const val EXTRA_LOOP = "extra_alarm_loop"
        const val EXTRA_VIBRATE = "extra_alarm_vibrate"
        const val EXTRA_MAX_DURATION_MS = "extra_alarm_max_duration_ms"
        const val EXTRA_APP_PATH = "extra_alarm_app_path"
        const val EXTRA_APP_TITLE = "extra_alarm_app_title"
        const val EXTRA_DATA_JSON = "extra_alarm_data_json"
        const val EXTRA_ACTION_ID = "extra_alarm_action_id"
        const val EXTRA_FULL_SCREEN = "extra_alarm_full_screen"

        @Volatile
        var isRinging: Boolean = false
            private set

        @Volatile
        var activeAlarmId: Int = -1
            private set

        /**
         * Resolves a custom local audio reference (`content://`, `file://`, absolute path,
         * or path relative to the MiniApp folder) into a readable [Uri], or `null` if unavailable.
         */
        fun resolveAlarmAudioUri(rawAudioPath: String?, appPathOrUrl: String? = null): Uri? {
            val trimmed = rawAudioPath?.trim().orEmpty()
            if (trimmed.isBlank()) return null

            if (trimmed.startsWith("content://", ignoreCase = true)) {
                return runCatching { Uri.parse(trimmed) }.getOrNull()
            }

            val localFile = when {
                trimmed.startsWith("file://", ignoreCase = true) -> {
                    val decoded = Uri.decode(trimmed.removePrefix("file://").substringBefore("?").substringBefore("#"))
                    File(decoded)
                }
                trimmed.startsWith("/") -> File(trimmed)
                else -> {
                    val cleanApp = appPathOrUrl?.trim().orEmpty()
                        .takeIf { it.isNotBlank() && !it.startsWith("http://", true) && !it.startsWith("https://", true) }
                        ?.let { Uri.decode(it.removePrefix("file://").substringBefore("?").substringBefore("#")) }
                    val baseDir = cleanApp?.let {
                        val f = File(it)
                        if (f.isDirectory) f else f.parentFile
                    }
                    if (baseDir != null) File(baseDir, trimmed) else File(trimmed)
                }
            }

            val resolved = try {
                localFile.canonicalFile
            } catch (_: Exception) {
                localFile.absoluteFile
            }
            return if (resolved.exists() && resolved.isFile && resolved.canRead()) {
                Uri.fromFile(resolved)
            } else {
                null
            }
        }

        fun start(
            context: Context,
            notificationId: Int = DEFAULT_NOTIFICATION_ID,
            title: String,
            body: String = "",
            audioPath: String = "",
            loop: Boolean = true,
            vibrate: Boolean = true,
            maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
            appPath: String = "",
            appTitle: String = "MiniApp",
            dataJson: String = "",
            actionId: String = "alarm_fired",
            fullScreen: Boolean = false
        ): Boolean {
            return try {
                val intent = Intent(context, AlarmRingService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_BODY, body)
                    putExtra(EXTRA_AUDIO_PATH, audioPath)
                    putExtra(EXTRA_LOOP, loop)
                    putExtra(EXTRA_VIBRATE, vibrate)
                    putExtra(EXTRA_MAX_DURATION_MS, maxDurationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS))
                    putExtra(EXTRA_APP_PATH, appPath)
                    putExtra(EXTRA_APP_TITLE, appTitle)
                    putExtra(EXTRA_DATA_JSON, dataJson)
                    putExtra(EXTRA_ACTION_ID, actionId)
                    putExtra(EXTRA_FULL_SCREEN, fullScreen)
                }
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start AlarmRingService", e)
                false
            }
        }

        fun stop(context: Context): Boolean {
            return try {
                val intent = Intent(context, AlarmRingService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
                true
            } catch (_: Exception) {
                isRinging = false
                activeAlarmId = -1
                false
            }
        }

        fun stopIfMatching(context: Context, alarmId: Int): Boolean {
            return if (isRinging && activeAlarmId == alarmId) {
                stop(context)
            } else {
                false
            }
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var vibrator: Vibrator? = null
    private var currentNotificationId: Int = DEFAULT_NOTIFICATION_ID
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable {
        Log.i(TAG, "AlarmRingService reached max duration; stopping automatically")
        stopPlaybackAndFinish()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPlaybackAndFinish()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, DEFAULT_NOTIFICATION_ID)
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Alarm" }
                val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
                val audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH).orEmpty()
                val loop = intent.getBooleanExtra(EXTRA_LOOP, true)
                val vibrate = intent.getBooleanExtra(EXTRA_VIBRATE, true)
                val maxDurationMs = intent.getLongExtra(EXTRA_MAX_DURATION_MS, DEFAULT_MAX_DURATION_MS)
                    .coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
                val appPath = intent.getStringExtra(EXTRA_APP_PATH).orEmpty()
                val appTitle = intent.getStringExtra(EXTRA_APP_TITLE).orEmpty().ifBlank { title }
                val dataJson = intent.getStringExtra(EXTRA_DATA_JSON).orEmpty()
                val actionId = intent.getStringExtra(EXTRA_ACTION_ID).orEmpty().ifBlank { "alarm_fired" }
                val fullScreen = intent.getBooleanExtra(EXTRA_FULL_SCREEN, false)

                startAlarm(
                    notifId = notifId,
                    title = title,
                    body = body,
                    audioPath = audioPath,
                    loop = loop,
                    vibrate = vibrate,
                    maxDurationMs = maxDurationMs,
                    appPath = appPath,
                    appTitle = appTitle,
                    dataJson = dataJson,
                    actionId = actionId,
                    fullScreen = fullScreen
                )
                return START_NOT_STICKY
            }
            else -> {
                stopPlaybackAndFinish()
                return START_NOT_STICKY
            }
        }
    }

    private fun startAlarm(
        notifId: Int,
        title: String,
        body: String,
        audioPath: String,
        loop: Boolean,
        vibrate: Boolean,
        maxDurationMs: Long,
        appPath: String,
        appTitle: String,
        dataJson: String,
        actionId: String,
        fullScreen: Boolean
    ) {
        releasePlaybackResources()
        currentNotificationId = notifId
        activeAlarmId = notifId
        isRinging = true

        NotificationEngine.ensureChannels(this)
        val notification = buildAlarmNotification(
            notifId = notifId,
            title = title,
            body = body,
            appPath = appPath,
            appTitle = appTitle,
            dataJson = dataJson,
            actionId = actionId,
            fullScreen = fullScreen
        )
        startForegroundSafe(notifId, notification)

        acquireWakeLock(maxDurationMs + 5_000L)
        if (vibrate) {
            startVibration()
        }
        startAudioPlayback(audioPath, appPath, loop)

        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.postDelayed(timeoutRunnable, maxDurationMs)
    }

    private fun buildAlarmNotification(
        notifId: Int,
        title: String,
        body: String,
        appPath: String,
        appTitle: String,
        dataJson: String,
        actionId: String,
        fullScreen: Boolean
    ): Notification {
        val stopIntent = Intent(this, AlarmRingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            910_000 + (abs(notifId) % 50_000),
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resolvedAppPath = if (appPath.isNotBlank()) {
            ShortcutHelper.resolveLaunchUrl(this, appPath, appPath)
        } else {
            ""
        }
        val wakePi = if (resolvedAppPath.isNotBlank()) {
            val payload = MiniAppActionPayload(
                actionId = actionId,
                notificationId = notifId,
                widgetId = -1,
                source = "alarm",
                dataJson = dataJson,
                appPath = resolvedAppPath,
                appTitle = appTitle
            )
            NotificationEngine.buildWakeWebAppPendingIntent(
                context = this,
                notificationId = notifId,
                appPath = resolvedAppPath,
                appTitle = appTitle,
                actionEventJson = payload.toEventJsonString(),
                requestCode = 960_000 + (abs(notifId) % 30_000)
            )
        } else {
            null
        }

        val builder = NotificationCompat.Builder(this, NotificationEngine.CHANNEL_ALARM_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(title)
            .setContentText(body.ifBlank { "Tap Stop to dismiss" })
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSilent(true) // Audio is played explicitly on USAGE_ALARM by MediaPlayer
            .addAction(0, "Stop", stopPi)

        if (wakePi != null) {
            builder.setContentIntent(wakePi)
            if (fullScreen) {
                builder.setFullScreenIntent(wakePi, true)
            }
        }
        return builder.build()
    }

    private fun startForegroundSafe(notifId: Int, notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    notifId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(notifId, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed for AlarmRingService", e)
        }
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MiniAppRunner:AlarmRing")
            wl.setReferenceCounted(false)
            wl.acquire(timeoutMs)
            wakeLock = wl
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire alarm WakeLock", e)
        }
    }

    private fun startVibration() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vib.hasVibrator()) return
            val pattern = longArrayOf(0L, 600L, 400L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(pattern, 0)
            }
            vibrator = vib
        } catch (e: Exception) {
            Log.w(TAG, "Alarm vibration failed", e)
        }
    }

    private fun startAudioPlayback(audioPath: String, appPath: String, loop: Boolean) {
        val customUri = resolveAlarmAudioUri(audioPath, appPath)
        val fallbackUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val candidates = listOfNotNull(customUri, fallbackUri)
        if (candidates.isEmpty()) {
            Log.w(TAG, "No alarm audio URI available")
            return
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        for (uri in candidates) {
            var player: MediaPlayer? = null
            try {
                player = MediaPlayer().apply {
                    setAudioAttributes(audioAttributes)
                    setDataSource(this@AlarmRingService, uri)
                    isLooping = loop
                    setOnErrorListener { _, what, extra ->
                        Log.w(TAG, "Alarm MediaPlayer error what=$what extra=$extra")
                        stopPlaybackAndFinish()
                        true
                    }
                    if (!loop) {
                        setOnCompletionListener { stopPlaybackAndFinish() }
                    }
                    prepare()
                    start()
                }
                mediaPlayer = player
                return
            } catch (e: Exception) {
                Log.w(TAG, "Failed playing alarm audio uri=$uri; trying fallback", e)
                runCatching { player?.release() }
            }
        }
    }

    private fun releasePlaybackResources() {
        mainHandler.removeCallbacks(timeoutRunnable)
        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        mediaPlayer = null

        runCatching { vibrator?.cancel() }
        vibrator = null

        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        }
        wakeLock = null
    }

    private fun stopPlaybackAndFinish() {
        releasePlaybackResources()
        isRinging = false
        activeAlarmId = -1
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            NotificationManagerCompat.from(this).cancel(currentNotificationId)
        } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        releasePlaybackResources()
        isRinging = false
        activeAlarmId = -1
        super.onDestroy()
    }
}
