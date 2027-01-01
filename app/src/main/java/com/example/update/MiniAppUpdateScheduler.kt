package com.example.update

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.scanner.DirectoryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

enum class UpdateCheckSchedule(
    val prefValue: String,
    val label: String,
    val intervalHours: Long
) {
    OFF("off", "Off", 0L),
    EVERY_6_HOURS("6h", "6h", 6L),
    DAILY("daily", "Daily", 24L),
    WEEKLY("weekly", "Weekly", 168L);

    companion object {
        fun fromPref(raw: String?): UpdateCheckSchedule =
            entries.firstOrNull { it.prefValue.equals(raw, ignoreCase = true) } ?: OFF
    }
}

/**
 * Optional, check-only background update scheduler mirroring [com.example.storage.AutoBackupScheduler].
 * - Off by default; never installs updates automatically.
 * - Skips all network calls when no installed MiniApp declares a valid `repo`.
 * - Posts a single quiet, low-priority notification opening the Updates sheet when updates exist.
 */
object MiniAppUpdateScheduler {
    private const val TAG = "MiniAppUpdateScheduler"
    private const val REQUEST_CODE = 40933
    private const val KEY_SCHEDULE_MODE = "schedule_mode"
    private const val KEY_LAST_CHECK_AT = "last_auto_check_at"
    private const val CHANNEL_ID = "miniapp_updates_quiet"
    private const val NOTIFICATION_ID = 40934

    const val EXTRA_OPEN_UPDATES_SHEET = "com.example.EXTRA_OPEN_UPDATES_SHEET"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(MiniAppUpdater.PREFS_NAME, Context.MODE_PRIVATE)

    fun getSchedule(context: Context): UpdateCheckSchedule =
        UpdateCheckSchedule.fromPref(prefs(context).getString(KEY_SCHEDULE_MODE, UpdateCheckSchedule.OFF.prefValue))

    fun setSchedule(context: Context, schedule: UpdateCheckSchedule) {
        prefs(context).edit().putString(KEY_SCHEDULE_MODE, schedule.prefValue).apply()
        this.schedule(context)
    }

    fun getLastCheckAtMs(context: Context): Long =
        prefs(context).getLong(KEY_LAST_CHECK_AT, 0L)

    fun recordCheckTimestamp(context: Context, timestampMs: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_CHECK_AT, timestampMs).apply()
    }

    fun schedule(context: Context) {
        val schedule = getSchedule(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context)
        am.cancel(pi)

        if (schedule == UpdateCheckSchedule.OFF) return

        val intervalMs = schedule.intervalHours * 3_600_000L
        val triggerAt = System.currentTimeMillis() + intervalMs
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, triggerAt, intervalMs, pi)
    }

    fun runIfDueAsync(context: Context, rootDirPath: String) {
        val schedule = getSchedule(context)
        if (schedule == UpdateCheckSchedule.OFF) return
        val intervalMs = schedule.intervalHours * 3_600_000L
        if (System.currentTimeMillis() - getLastCheckAtMs(context) < intervalMs) return

        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            runCheckNow(appContext, rootDirPath)
        }
    }

    suspend fun runCheckNow(context: Context, rootDirPath: String? = null): UpdateCheckSummary {
        val resolvedRoot = rootDirPath?.takeIf { it.isNotBlank() }
            ?: context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
                .getString("selected_dir", null)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath

        val apps = DirectoryScanner.scanLocalDirectory(File(resolvedRoot))
        // Zero network calls when no installed MiniApp declares a valid repo
        if (MiniAppUpdater.countUpdatableApps(apps) == 0) {
            return UpdateCheckSummary()
        }

        val summary = MiniAppUpdater.checkUpdatesForApps(context, apps, forceFresh = false)
        recordCheckTimestamp(context)
        if (summary.updates.isNotEmpty()) {
            postQuietUpdateNotification(context, summary.updates)
        }
        return summary
    }

    private fun postQuietUpdateNotification(context: Context, updates: List<UpdateCandidate>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "MiniApp Updates",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Quiet notifications when optional GitHub MiniApp updates are available"
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                }
                nm.createNotificationChannel(channel)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_UPDATES_SHEET, true)
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = if (updates.size == 1) {
                "Update available for ${updates.first().app.title}"
            } else {
                "${updates.size} MiniApp updates available"
            }
            val body = if (updates.size == 1) {
                val u = updates.first()
                "${u.installedVersion ?: "current"} → ${u.match.version} • Tap to review"
            } else {
                updates.take(3).joinToString(", ") { it.app.title } + " • Tap to review"
            }

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setSilent(true)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            nm.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Could not post quiet update notification", e)
        }
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MiniAppUpdateReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class MiniAppUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                MiniAppUpdateScheduler.runCheckNow(context.applicationContext)
            } catch (e: Exception) {
                Log.w("MiniAppUpdateReceiver", "Update check receiver failed", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
