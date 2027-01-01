package com.example.keepalive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.TermuxDaemonBridge
import com.example.overlay.FloatingOverlayManager
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Lightweight opt-in Foreground Service that keeps selected MiniApp WebViews alive
 * while backgrounded in Android Recents so timers, fetches, and notifications continue reliably.
 */
class MiniAppKeepAliveService : Service() {

    companion object {
        private const val TAG = "MiniAppKeepAliveService"
        private const val PREFS_NAME = "miniapp_runner_prefs"
        private const val PREF_KEEP_ALIVE_KEYS = "keep_alive_app_keys"
        const val CHANNEL_ID = "miniapp_keep_alive_v1"
        const val NOTIFICATION_ID = 49105
        const val ACTION_SYNC = "com.omer.miniapprunner.KEEP_ALIVE_SYNC"
        const val ACTION_STOP_ALL = "com.omer.miniapprunner.KEEP_ALIVE_STOP_ALL"

        private val activeApps = ConcurrentHashMap<String, String>()
        private val activeOverlayApps = ConcurrentHashMap<String, String>()
        private val listeners = CopyOnWriteArraySet<(String, Boolean) -> Unit>()
        @Volatile
        private var daemonKeepAliveActive = false
        @Volatile
        private var daemonActiveJobs = 0
        @Volatile
        private var hasPendingForegroundStart = false

        fun canonicalKey(appPath: String?): String {
            val raw = appPath.orEmpty().trim()
            if (raw.isEmpty()) return ""
            val clean = raw.removePrefix("file://").substringBefore("?").substringBefore("#").trimEnd('/', '\\')
            if (clean.isEmpty()) return ""
            val file = File(clean)
            val dirOrFile = if (file.name.endsWith(".html", ignoreCase = true) || file.name.endsWith(".htm", ignoreCase = true)) {
                file.parentFile?.absolutePath ?: clean
            } else {
                clean
            }
            return dirOrFile.lowercase(Locale.US)
        }

        fun isAppKeepAliveEnabled(context: Context, appPath: String?): Boolean {
            val key = canonicalKey(appPath)
            if (key.isEmpty()) return false
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val set = prefs.getStringSet(PREF_KEEP_ALIVE_KEYS, emptySet()) ?: emptySet()
            return key in set
        }

        fun setAppKeepAliveEnabled(
            context: Context,
            appPath: String?,
            appTitle: String?,
            enabled: Boolean
        ): Boolean {
            val key = canonicalKey(appPath)
            if (key.isEmpty()) return false
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getStringSet(PREF_KEEP_ALIVE_KEYS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (enabled) {
                current.add(key)
            } else {
                current.remove(key)
            }
            prefs.edit().putStringSet(PREF_KEEP_ALIVE_KEYS, current).apply()

            syncForApp(appCtx, appPath, appTitle, enabled)
            notifyListeners(key, enabled)
            return true
        }

        fun syncForApp(context: Context, appPath: String?, appTitle: String?, enabled: Boolean) {
            val key = canonicalKey(appPath)
            if (key.isEmpty()) return
            if (enabled) {
                activeApps[key] = appTitle?.takeIf { it.isNotBlank() } ?: File(key).name.ifBlank { "MiniApp" }
            } else {
                activeApps.remove(key)
            }
            syncServiceState(context.applicationContext)
        }

        fun registerIfEnabled(context: Context, appPath: String?, appTitle: String?): Boolean {
            val enabled = isAppKeepAliveEnabled(context, appPath)
            syncForApp(context, appPath, appTitle, enabled)
            return enabled
        }

        fun setOverlayActive(context: Context, appPath: String?, appTitle: String?, active: Boolean) {
            val key = canonicalKey(appPath)
            if (key.isEmpty()) return
            if (active) {
                activeOverlayApps[key] = appTitle?.takeIf { it.isNotBlank() } ?: File(key).name.ifBlank { "MiniApp" }
            } else {
                activeOverlayApps.remove(key)
            }
            syncServiceState(context.applicationContext)
        }

        fun setDaemonActive(context: Context, active: Boolean, activeJobs: Int = 0) {
            val safeJobs = activeJobs.coerceAtLeast(0)
            if (!active && !daemonKeepAliveActive) {
                daemonActiveJobs = 0
                return
            }
            val changed = (daemonKeepAliveActive != active) || (active && daemonActiveJobs != safeJobs)
            daemonKeepAliveActive = active
            daemonActiveJobs = if (active) safeJobs else 0
            if (changed) {
                syncServiceState(context.applicationContext)
            }
        }

        fun unregisterActive(context: Context, appPath: String?) {
            val key = canonicalKey(appPath)
            if (key.isEmpty()) return
            val removedKeepAlive = activeApps.remove(key) != null
            val removedOverlay = activeOverlayApps.remove(key) != null
            if (removedKeepAlive || removedOverlay) {
                syncServiceState(context.applicationContext)
            }
        }

        fun isActivelyKeptAlive(appPath: String?): Boolean {
            val key = canonicalKey(appPath)
            return key.isNotEmpty() && (activeApps.containsKey(key) || activeOverlayApps.containsKey(key))
        }

        fun addStateListener(listener: (String, Boolean) -> Unit) {
            listeners.add(listener)
        }

        fun removeStateListener(listener: (String, Boolean) -> Unit) {
            listeners.remove(listener)
        }

        private fun notifyListeners(canonicalKey: String, enabled: Boolean) {
            for (listener in listeners) {
                try {
                    listener(canonicalKey, enabled)
                } catch (_: Exception) {}
            }
        }

        private fun syncServiceState(appCtx: Context) {
            try {
                if (activeApps.isNotEmpty() || activeOverlayApps.isNotEmpty() || daemonKeepAliveActive) {
                    val intent = Intent(appCtx, MiniAppKeepAliveService::class.java).apply {
                        action = ACTION_SYNC
                    }
                    hasPendingForegroundStart = true
                    ContextCompat.startForegroundService(appCtx, intent)
                } else if (!hasPendingForegroundStart) {
                    appCtx.stopService(Intent(appCtx, MiniAppKeepAliveService::class.java))
                    NotificationManagerCompat.from(appCtx).cancel(NOTIFICATION_ID)
                }
            } catch (e: Exception) {
                hasPendingForegroundStart = false
                Log.w(TAG, "Unable to sync MiniAppKeepAliveService", e)
            }
        }
    }

    private var isInForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy the Android O+ startForegroundService() contract first to prevent
        // ForegroundServiceDidNotStartInTimeException when intents race with stopping.
        var postedForegroundNotification = false
        if (!isInForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundSafe(buildNotification())
            postedForegroundNotification = true
        }

        if (intent?.action == ACTION_STOP_ALL) {
            // Clear daemon hold first so TermuxDaemonBridge.stop() won't re-enter syncServiceState,
            // then cleanly stop the daemon alongside active overlays and keep-alive apps.
            daemonKeepAliveActive = false
            daemonActiveJobs = 0
            TermuxDaemonBridge.stop()
            FloatingOverlayManager.hideFromKeepAliveStopAll()
            activeOverlayApps.clear()
            val keys = activeApps.keys.toList()
            activeApps.clear()
            val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val persisted = prefs.getStringSet(PREF_KEEP_ALIVE_KEYS, emptySet())?.toMutableSet() ?: mutableSetOf()
            persisted.removeAll(keys.toSet())
            prefs.edit().putStringSet(PREF_KEEP_ALIVE_KEYS, persisted).apply()
            keys.forEach { notifyListeners(it, false) }
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        if (activeApps.isEmpty() && activeOverlayApps.isEmpty() && !daemonKeepAliveActive) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!postedForegroundNotification) {
            startForegroundSafe(buildNotification())
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startForegroundSafe(notification: Notification) {
        ensureChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isInForeground = true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        } finally {
            hasPendingForegroundStart = false
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
        isInForeground = false
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "MiniApp Background Keep Alive",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Silent notification keeping opted-in MiniApps awake in Recents"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val combined = LinkedHashMap<String, String>()
        activeApps.forEach { (k, v) -> combined[k] = v }
        activeOverlayApps.forEach { (k, v) -> combined[k] = v }
        val titles = combined.values.toList()
        val overlayTitle = FloatingOverlayManager.getActiveAppTitle().takeIf { FloatingOverlayManager.isActive() }
        val titleText = when {
            overlayTitle != null && titles.size <= 1 -> "Floating: $overlayTitle"
            titles.isEmpty() && daemonKeepAliveActive -> "Termux daemon active"
            titles.isEmpty() -> "MiniApp Keep Alive"
            titles.size == 1 -> "Keep Alive: ${titles.first()}"
            else -> "Active: ${titles.size} MiniApps"
        }
        val bodyText = when {
            overlayTitle != null -> "Tap to return to fullscreen"
            titles.isEmpty() && daemonKeepAliveActive -> when {
                daemonActiveJobs > 1 -> "$daemonActiveJobs active background jobs"
                daemonActiveJobs == 1 -> "1 active background job"
                else -> "Maintaining background session"
            }
            titles.size > 1 && daemonKeepAliveActive -> "${titles.joinToString(", ")} • Daemon active"
            titles.size > 1 -> titles.joinToString(", ")
            daemonKeepAliveActive -> "Keeping background task active"
            else -> "Staying active in background for timers & alerts"
        }

        val overlayRestoreIntent = FloatingOverlayManager.getActiveRestoreIntent()
        val tapIntent = if (overlayRestoreIntent != null) {
            overlayRestoreIntent.apply {
                putExtra(WebAppActivity.EXTRA_RESTORE_FROM_OVERLAY, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        } else {
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }
        val tapPi = PendingIntent.getActivity(
            this,
            9105,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MiniAppKeepAliveService::class.java).apply {
            action = ACTION_STOP_ALL
        }
        val stopPi = PendingIntent.getService(
            this,
            9106,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(titleText)
            .setContentText(bodyText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(tapPi)
            .addAction(0, "Stop All", stopPi)
            .build()
    }
}
