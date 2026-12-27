package com.example.download

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.util.NotificationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Headless foreground `dataSync` service performing resumable HTTP `Range` downloads
 * via OkHttp with notification Pause/Resume/Cancel controls and Android 15+ `onTimeout()` handling.
 * Stops foreground immediately when paused/idle so it never burns Android 15's 6-hour daily quota.
 */
class ResumableDownloadService : Service() {

    companion object {
        private const val TAG = "ResumableDownloadSvc"
        private const val MAX_CONCURRENT = 2
        private const val NOTIF_UPDATE_INTERVAL_MS = 500L
        private const val COPY_BUFFER_BYTES = 32 * 1024

        const val ACTION_START_OR_RESUME = "com.omer.miniapprunner.RDL_START_OR_RESUME"
        const val ACTION_PAUSE = "com.omer.miniapprunner.RDL_PAUSE"
        const val ACTION_CANCEL = "com.omer.miniapprunner.RDL_CANCEL"
        const val EXTRA_DOWNLOAD_ID = "extra_rdl_id"

        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }

    private class ActiveTask(
        val id: String,
        val pauseFlag: AtomicBoolean = AtomicBoolean(false),
        val cancelFlag: AtomicBoolean = AtomicBoolean(false),
        @Volatile var call: Call? = null,
        @Volatile var job: Job? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeTasks = ConcurrentHashMap<String, ActiveTask>()
    private var foregroundNotifId: Int = -1

    private fun notificationIdFor(id: String): Int = 820_000 + (abs(id.hashCode()) % 50_000)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val id = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty().trim()
        if (id.isEmpty()) {
            stopIfIdle()
            return START_NOT_STICKY
        }

        NotificationEngine.ensureChannels(this)
        when (action) {
            ACTION_START_OR_RESUME -> handleStartOrResume(id)
            ACTION_PAUSE -> handlePause(id)
            ACTION_CANCEL -> handleCancel(id)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "dataSync FGS timeout reached; pausing active downloads cleanly")
        for (task in activeTasks.values) {
            task.pauseFlag.set(true)
            runCatching { task.call?.cancel() }
            val record = ResumableDownloadManager.loadRecord(this, task.id)
            if (record != null) {
                val paused = record.copy(
                    status = ResumableDownloadRecord.STATUS_PAUSED,
                    updatedAtMs = System.currentTimeMillis()
                )
                ResumableDownloadManager.saveRecord(this, paused)
                postPausedNotification(paused)
            }
        }
        activeTasks.clear()
        stopForegroundOnly()
        stopSelf(startId)
    }

    private fun handleStartOrResume(id: String) {
        val record = ResumableDownloadManager.loadRecord(this, id) ?: run {
            stopIfIdle()
            return
        }
        if (activeTasks.containsKey(id)) return

        if (activeTasks.size >= MAX_CONCURRENT) {
            val paused = record.copy(
                status = ResumableDownloadRecord.STATUS_PAUSED,
                error = "Too many concurrent downloads (max $MAX_CONCURRENT)",
                updatedAtMs = System.currentTimeMillis()
            )
            ResumableDownloadManager.saveRecord(this, paused)
            postPausedNotification(paused)
            stopIfIdle()
            return
        }

        val downloadingRecord = record.copy(
            status = ResumableDownloadRecord.STATUS_DOWNLOADING,
            error = "",
            updatedAtMs = System.currentTimeMillis()
        )
        ResumableDownloadManager.saveRecord(this, downloadingRecord)

        val notifId = notificationIdFor(id)
        val notif = buildProgressNotification(downloadingRecord)
        ensureForeground(notifId, notif)

        val task = ActiveTask(id)
        activeTasks[id] = task
        task.job = scope.launch {
            runTransfer(task, downloadingRecord)
        }
    }

    private fun handlePause(id: String) {
        val task = activeTasks[id]
        if (task != null) {
            task.pauseFlag.set(true)
            runCatching { task.call?.cancel() }
            // runTransfer will finalize state and notification cleanly
            return
        }
        val record = ResumableDownloadManager.loadRecord(this, id) ?: return
        if (record.status == ResumableDownloadRecord.STATUS_DOWNLOADING ||
            record.status == ResumableDownloadRecord.STATUS_PENDING
        ) {
            val paused = record.copy(
                status = ResumableDownloadRecord.STATUS_PAUSED,
                updatedAtMs = System.currentTimeMillis()
            )
            ResumableDownloadManager.saveRecord(this, paused)
            postPausedNotification(paused)
        }
        stopIfIdle()
    }

    private fun handleCancel(id: String) {
        val task = activeTasks[id]
        if (task != null) {
            task.cancelFlag.set(true)
            runCatching { task.call?.cancel() }
            return
        }
        val record = ResumableDownloadManager.loadRecord(this, id)
        if (record != null) {
            runCatching { ResumableDownloadManager.getPartFile(this, record.id, record.partPath).delete() }
            ResumableDownloadManager.saveRecord(
                this,
                record.copy(
                    status = ResumableDownloadRecord.STATUS_CANCELLED,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        NotificationManagerCompat.from(this).cancel(notificationIdFor(id))
        stopIfIdle()
    }

    private fun runTransfer(task: ActiveTask, initial: ResumableDownloadRecord, allowRetryAfter416: Boolean = true) {
        val partFile = ResumableDownloadManager.getPartFile(this, initial.id, initial.partPath)
        var current = initial
        var existingBytes = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
        var lastNotifMs = 0L

        try {
            val requestBuilder = Request.Builder().url(current.url)
            val customHeaders = ResumableDownloadManager.parseHeaders(current.headersJson)
            customHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

            val resumeHeaders = ResumableDownloadManager.buildResumeHeaders(
                downloadedBytes = existingBytes,
                etag = current.etag,
                lastModified = current.lastModified
            )
            resumeHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

            val call = httpClient.newCall(requestBuilder.build())
            task.call = call

            call.execute().use { response ->
                val code = response.code

                if (code == 416) {
                    val totalFromRange = ResumableDownloadManager.parseContentRangeTotal(response.header("Content-Range"))
                    if (totalFromRange > 0L && existingBytes >= totalFromRange) {
                        finalizeCompleted(current.copy(downloadedBytes = existingBytes, totalBytes = totalFromRange), partFile)
                        return
                    }
                    if (allowRetryAfter416) {
                        runCatching { partFile.delete() }
                        val reset = current.copy(downloadedBytes = 0L, totalBytes = -1L, etag = "", lastModified = "")
                        ResumableDownloadManager.saveRecord(this, reset)
                        runTransfer(task, reset, allowRetryAfter416 = false)
                        return
                    }
                    throw IllegalStateException("Server returned HTTP 416")
                }

                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP $code ${response.message}")
                }

                val shouldTruncate = ResumableDownloadManager.shouldTruncateBeforeWrite(code, existingBytes)
                val appendMode = code == 206 && existingBytes > 0L && !shouldTruncate
                if (shouldTruncate) {
                    existingBytes = 0L
                }

                val contentLength = response.body?.contentLength() ?: -1L
                val totalBytes = when {
                    code == 206 -> {
                        val rangeTotal = ResumableDownloadManager.parseContentRangeTotal(response.header("Content-Range"))
                        when {
                            rangeTotal > 0L -> rangeTotal
                            contentLength > 0L -> existingBytes + contentLength
                            else -> current.totalBytes
                        }
                    }
                    contentLength > 0L -> contentLength
                    else -> -1L
                }

                val etag = response.header("ETag").orEmpty().ifBlank { if (appendMode) current.etag else "" }
                val lastMod = response.header("Last-Modified").orEmpty().ifBlank { if (appendMode) current.lastModified else "" }
                val mimeType = ResumableDownloadManager.resolveMimeType(current.fileName, response.header("Content-Type"))

                current = current.copy(
                    mimeType = mimeType,
                    downloadedBytes = existingBytes,
                    totalBytes = totalBytes,
                    etag = etag,
                    lastModified = lastMod,
                    status = ResumableDownloadRecord.STATUS_DOWNLOADING,
                    updatedAtMs = System.currentTimeMillis()
                )
                ResumableDownloadManager.saveRecord(this, current)

                val bodyStream = response.body?.byteStream() ?: throw IllegalStateException("Empty response body")
                var bytesWritten = existingBytes
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                partFile.parentFile?.mkdirs()

                FileOutputStream(partFile, appendMode).use { fos ->
                    while (true) {
                        if (task.cancelFlag.get() || task.pauseFlag.get()) break
                        val read = bodyStream.read(buffer)
                        if (read == -1) break
                        fos.write(buffer, 0, read)
                        bytesWritten += read

                        val now = System.currentTimeMillis()
                        if (now - lastNotifMs >= NOTIF_UPDATE_INTERVAL_MS) {
                            lastNotifMs = now
                            current = current.copy(downloadedBytes = bytesWritten, updatedAtMs = now)
                            ResumableDownloadManager.saveRecord(this, current)
                            updateNotification(notificationIdFor(current.id), buildProgressNotification(current))
                        }
                    }
                    fos.flush()
                }

                current = current.copy(downloadedBytes = bytesWritten, updatedAtMs = System.currentTimeMillis())

                when {
                    task.cancelFlag.get() -> {
                        runCatching { partFile.delete() }
                        ResumableDownloadManager.saveRecord(
                            this,
                            current.copy(status = ResumableDownloadRecord.STATUS_CANCELLED)
                        )
                        NotificationManagerCompat.from(this).cancel(notificationIdFor(current.id))
                    }
                    task.pauseFlag.get() -> {
                        val paused = current.copy(status = ResumableDownloadRecord.STATUS_PAUSED)
                        ResumableDownloadManager.saveRecord(this, paused)
                        postPausedNotification(paused)
                    }
                    else -> {
                        finalizeCompleted(current, partFile)
                    }
                }
            }
        } catch (e: Exception) {
            val savedBytes = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else current.downloadedBytes
            when {
                task.cancelFlag.get() -> {
                    runCatching { partFile.delete() }
                    ResumableDownloadManager.saveRecord(
                        this,
                        current.copy(
                            downloadedBytes = savedBytes,
                            status = ResumableDownloadRecord.STATUS_CANCELLED,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    NotificationManagerCompat.from(this).cancel(notificationIdFor(current.id))
                }
                task.pauseFlag.get() -> {
                    val paused = current.copy(
                        downloadedBytes = savedBytes,
                        status = ResumableDownloadRecord.STATUS_PAUSED,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    ResumableDownloadManager.saveRecord(this, paused)
                    postPausedNotification(paused)
                }
                else -> {
                    Log.w(TAG, "Resumable download failed id=${current.id}", e)
                    val failed = current.copy(
                        downloadedBytes = savedBytes,
                        status = ResumableDownloadRecord.STATUS_FAILED,
                        error = e.localizedMessage ?: "Download failed",
                        updatedAtMs = System.currentTimeMillis()
                    )
                    ResumableDownloadManager.saveRecord(this, failed)
                    postFailedNotification(failed)
                }
            }
        } finally {
            activeTasks.remove(task.id)
            stopIfIdle()
        }
    }

    private fun finalizeCompleted(record: ResumableDownloadRecord, partFile: java.io.File) {
        val localUri = ResumableDownloadManager.publishPartToDownloads(
            context = this,
            partFile = partFile,
            fileName = record.fileName,
            mimeType = record.mimeType
        )
        val completed = record.copy(
            downloadedBytes = if (record.totalBytes > 0L) record.totalBytes else record.downloadedBytes,
            status = ResumableDownloadRecord.STATUS_COMPLETED,
            localUri = localUri,
            error = "",
            updatedAtMs = System.currentTimeMillis()
        )
        ResumableDownloadManager.saveRecord(this, completed)
        postCompletedNotification(completed)
    }

    private fun ensureForeground(notifId: Int, notification: Notification) {
        if (foregroundNotifId == -1) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        notifId,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(notifId, notification)
                }
                foregroundNotifId = notifId
            } catch (e: Exception) {
                Log.e(TAG, "startForeground failed for ResumableDownloadService", e)
            }
        } else {
            updateNotification(notifId, notification)
        }
    }

    private fun stopForegroundOnly() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(false)
            }
        } catch (_: Exception) {}
        foregroundNotifId = -1
    }

    private fun stopIfIdle() {
        if (activeTasks.isNotEmpty()) return
        stopForegroundOnly()
        stopSelf()
    }

    private fun actionPendingIntent(action: String, id: String, salt: Int): PendingIntent {
        val intent = Intent(this, ResumableDownloadService::class.java).apply {
            this.action = action
            putExtra(EXTRA_DOWNLOAD_ID, id)
        }
        val reqCode = 840_000 + salt + (abs(id.hashCode()) % 10_000)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun formatProgressText(record: ResumableDownloadRecord): String {
        val doneMb = record.downloadedBytes / (1024.0 * 1024.0)
        return if (record.totalBytes > 0L) {
            val totalMb = record.totalBytes / (1024.0 * 1024.0)
            String.format("%.1f / %.1f MB", doneMb, totalMb)
        } else {
            String.format("%.1f MB", doneMb)
        }
    }

    private fun buildProgressNotification(record: ResumableDownloadRecord): Notification {
        val pct = ResumableDownloadManager.computeProgressPercent(
            record.downloadedBytes,
            record.totalBytes,
            record.status
        )
        return NotificationCompat.Builder(this, NotificationEngine.CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(record.fileName)
            .setContentText("Downloading • ${formatProgressText(record)}")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .addAction(0, "Pause", actionPendingIntent(ACTION_PAUSE, record.id, 10_000))
            .addAction(0, "Cancel", actionPendingIntent(ACTION_CANCEL, record.id, 20_000))
            .build()
    }

    private fun postPausedNotification(record: ResumableDownloadRecord) {
        val pct = ResumableDownloadManager.computeProgressPercent(
            record.downloadedBytes,
            record.totalBytes,
            record.status
        )
        val notif = NotificationCompat.Builder(this, NotificationEngine.CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(record.fileName)
            .setContentText("Paused • ${formatProgressText(record)}")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .setAutoCancel(false)
            .setProgress(100, pct.coerceAtLeast(0), false)
            .addAction(0, "Resume", actionPendingIntent(ACTION_START_OR_RESUME, record.id, 30_000))
            .addAction(0, "Cancel", actionPendingIntent(ACTION_CANCEL, record.id, 20_000))
            .build()
        updateNotification(notificationIdFor(record.id), notif)
    }

    private fun postFailedNotification(record: ResumableDownloadRecord) {
        val notif = NotificationCompat.Builder(this, NotificationEngine.CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(record.fileName)
            .setContentText("Failed • ${record.error.ifBlank { "Tap Resume to retry" }}")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(false)
            .setAutoCancel(true)
            .addAction(0, "Resume", actionPendingIntent(ACTION_START_OR_RESUME, record.id, 30_000))
            .addAction(0, "Cancel", actionPendingIntent(ACTION_CANCEL, record.id, 20_000))
            .build()
        updateNotification(notificationIdFor(record.id), notif)
    }

    private fun postCompletedNotification(record: ResumableDownloadRecord) {
        val notif = NotificationCompat.Builder(this, NotificationEngine.CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle(record.fileName)
            .setContentText("Saved to Downloads")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(false)
            .setAutoCancel(true)
            .setProgress(0, 0, false)
            .build()
        updateNotification(notificationIdFor(record.id), notif)
    }

    private fun updateNotification(notifId: Int, notification: Notification) {
        if (!NotificationEngine.hasNotificationPermission(this)) return
        try {
            NotificationManagerCompat.from(this).notify(notifId, notification)
        } catch (_: SecurityException) {}
    }

    override fun onDestroy() {
        for (task in activeTasks.values) {
            task.pauseFlag.set(true)
            runCatching { task.call?.cancel() }
        }
        activeTasks.clear()
        scope.cancel()
        stopForegroundOnly()
        super.onDestroy()
    }
}
