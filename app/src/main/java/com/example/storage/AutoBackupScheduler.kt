package com.example.storage

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.scanner.DirectoryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Schedules and executes silent automatic MiniApp backups (State + App Files)
 * using AlarmManager and a startup overdue check—no extra dependencies required.
 */
object AutoBackupScheduler {
    private const val TAG = "AutoBackupScheduler"
    private const val REQUEST_CODE = 40921

    fun schedule(context: Context) {
        val cfg = MiniAppBackupManager.getAutoBackupConfig(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context)
        am.cancel(pi)

        if (cfg.mode == MiniAppBackupManager.ScheduleMode.OFF) return

        val intervalHours = when (cfg.mode) {
            MiniAppBackupManager.ScheduleMode.DAILY -> 24L
            MiniAppBackupManager.ScheduleMode.WEEKLY -> 24L * 7L
            MiniAppBackupManager.ScheduleMode.MONTHLY -> 24L * 30L
            MiniAppBackupManager.ScheduleMode.CUSTOM -> cfg.customHours.toLong().coerceAtLeast(1L)
            MiniAppBackupManager.ScheduleMode.OFF -> return
        }
        val intervalMs = intervalHours * 3_600_000L
        val triggerAt = System.currentTimeMillis() + intervalMs
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, triggerAt, intervalMs, pi)
    }

    fun runIfDueAsync(context: Context, rootDirPath: String) {
        val cfg = MiniAppBackupManager.getAutoBackupConfig(context)
        if (cfg.mode == MiniAppBackupManager.ScheduleMode.OFF) return
        val intervalHours = when (cfg.mode) {
            MiniAppBackupManager.ScheduleMode.DAILY -> 24L
            MiniAppBackupManager.ScheduleMode.WEEKLY -> 24L * 7L
            MiniAppBackupManager.ScheduleMode.MONTHLY -> 24L * 30L
            MiniAppBackupManager.ScheduleMode.CUSTOM -> cfg.customHours.toLong().coerceAtLeast(1L)
            MiniAppBackupManager.ScheduleMode.OFF -> return
        }
        val intervalMs = intervalHours * 3_600_000L
        if (System.currentTimeMillis() - cfg.lastAutoBackupAt < intervalMs) return

        CoroutineScope(Dispatchers.IO).launch {
            runAutoBackupNow(context.applicationContext, rootDirPath)
        }
    }

    suspend fun runAutoBackupNow(context: Context, rootDirPath: String? = null): BackupResult {
        val resolvedRoot = rootDirPath?.takeIf { it.isNotBlank() }
            ?: context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
                .getString("selected_dir", null)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath

        val apps = DirectoryScanner.scanLocalDirectory(java.io.File(resolvedRoot))
        if (apps.isEmpty()) return BackupResult(false, "No apps found for auto-backup")

        return MiniAppBackupManager.exportSelectedBackupToDir(
            context = context,
            apps = apps,
            rootDirPath = resolvedRoot,
            includeState = true,
            includeAppFiles = true,
            includeHeavyData = false,
            skipIfUnchanged = true,
            filenamePrefix = "auto"
        )
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, AutoBackupReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class AutoBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AutoBackupScheduler.runAutoBackupNow(context.applicationContext)
            } catch (e: Exception) {
                Log.e("AutoBackupReceiver", "Auto-backup receiver failed", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
