package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.alarm.AlarmRingService
import com.example.download.ResumableDownloadManager
import com.example.download.ResumableDownloadRecord
import com.example.util.NotificationEngine
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmAndResumableDownloadTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "alarm_dl_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        context.getSharedPreferences(NotificationEngine.SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(ResumableDownloadManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        context.getSharedPreferences(NotificationEngine.SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(ResumableDownloadManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    // =========================================================================
    // 1. AlarmRingService Audio URI Resolution & NotificationEngine Alarm Config
    // =========================================================================

    @Test
    fun `resolveAlarmAudioUri handles absolute, file URL, relative, content, and missing files`() {
        val appDir = File(tempDir, "prayer_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val audioFile = File(appDir, "adhan.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        // Absolute path
        val absUri = AlarmRingService.resolveAlarmAudioUri(audioFile.absolutePath)
        assertNotNull(absUri)
        assertEquals(audioFile.canonicalFile.path, absUri!!.path)

        // file:// URL
        val fileUrlUri = AlarmRingService.resolveAlarmAudioUri("file://${audioFile.absolutePath}?v=1")
        assertNotNull(fileUrlUri)
        assertEquals(audioFile.canonicalFile.path, fileUrlUri!!.path)

        // Relative path resolved against MiniApp folder
        val relUri = AlarmRingService.resolveAlarmAudioUri("adhan.mp3", "file://${indexFile.absolutePath}")
        assertNotNull(relUri)
        assertEquals(audioFile.canonicalFile.path, relUri!!.path)

        // content:// URI passed through directly
        val contentUri = AlarmRingService.resolveAlarmAudioUri("content://media/external/audio/media/42")
        assertNotNull(contentUri)
        assertEquals("content", contentUri!!.scheme)

        // Missing or blank paths return null
        assertNull(AlarmRingService.resolveAlarmAudioUri(""))
        assertNull(AlarmRingService.resolveAlarmAudioUri(File(appDir, "missing.mp3").absolutePath))
    }

    @Test
    fun `isAlarmRecordConfig detects alarm flags and ignores regular notifications`() {
        assertFalse(NotificationEngine.isAlarmRecordConfig(null))
        assertFalse(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"title":"Hi","body":"Note"}""")))
        assertFalse(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"mode":"headless"}""")))

        assertTrue(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"mode":"alarm"}""")))
        assertTrue(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"mode":"ALARM"}""")))
        assertTrue(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"fullScreen":true}""")))
        assertTrue(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"wakeScreen":true}""")))
        assertTrue(NotificationEngine.isAlarmRecordConfig(JSONObject("""{"useAlarmClock":true}""")))
    }

    @Test
    fun `scheduleAlarm persists default wake flags and cancelAlarm removes record`() {
        val futureMs = System.currentTimeMillis() + 3_600_000L
        val config = JSONObject().apply {
            put("id", 777)
            put("title", "Fajr")
            put("body", "Time for prayer")
            put("triggerAtMs", futureMs)
            put("audioPath", "adhan.mp3")
        }.toString()

        assertTrue(
            NotificationEngine.scheduleAlarm(
                context = context,
                configJson = config,
                defaultAppPath = "file://${tempDir.absolutePath}/index.html",
                defaultAppTitle = "Prayer App"
            )
        )

        val scheduled = NotificationEngine.getScheduledNotifications(context)
        assertEquals(1, scheduled.size)
        val rec = scheduled.first()
        assertEquals(777, rec.id)
        val savedCfg = JSONObject(rec.configJson)
        assertEquals("alarm", savedCfg.getString("mode"))
        assertTrue(savedCfg.getBoolean("fullScreen"))
        assertTrue(savedCfg.getBoolean("wakeScreen"))
        assertTrue(savedCfg.getBoolean("useAlarmClock"))
        assertTrue(NotificationEngine.isAlarmRecordConfig(savedCfg))

        assertTrue(NotificationEngine.cancelAlarm(context, 777))
        assertTrue(NotificationEngine.getScheduledNotifications(context).isEmpty())
    }

    // =========================================================================
    // 2. ResumableDownloadManager Pure Helpers & Record Persistence
    // =========================================================================

    @Test
    fun `parseContentRangeTotal handles complete, unknown, unsatisfied, and invalid headers`() {
        assertEquals(100L, ResumableDownloadManager.parseContentRangeTotal("bytes 10-19/100"))
        assertEquals(1024L, ResumableDownloadManager.parseContentRangeTotal("BYTES 0-511/1024"))
        assertEquals(-1L, ResumableDownloadManager.parseContentRangeTotal("bytes 10-19/*"))
        assertEquals(50L, ResumableDownloadManager.parseContentRangeTotal("bytes */50"))
        assertEquals(-1L, ResumableDownloadManager.parseContentRangeTotal(""))
        assertEquals(-1L, ResumableDownloadManager.parseContentRangeTotal(null))
        assertEquals(-1L, ResumableDownloadManager.parseContentRangeTotal("invalid"))
    }

    @Test
    fun `buildResumeHeaders emits Range and If-Range validator accurately`() {
        assertTrue(ResumableDownloadManager.buildResumeHeaders(0L, "\"abc\"", "Mon, 01 Jan 2024 00:00:00 GMT").isEmpty())

        val withEtag = ResumableDownloadManager.buildResumeHeaders(
            downloadedBytes = 2048L,
            etag = "\"v2-etag\"",
            lastModified = "Mon, 01 Jan 2024 00:00:00 GMT"
        )
        assertEquals("bytes=2048-", withEtag["Range"])
        assertEquals("\"v2-etag\"", withEtag["If-Range"])

        val withLastMod = ResumableDownloadManager.buildResumeHeaders(
            downloadedBytes = 512L,
            etag = "  ",
            lastModified = "Tue, 02 Jan 2024 12:00:00 GMT"
        )
        assertEquals("bytes=512-", withLastMod["Range"])
        assertEquals("Tue, 02 Jan 2024 12:00:00 GMT", withLastMod["If-Range"])

        val noValidator = ResumableDownloadManager.buildResumeHeaders(128L, "", "")
        assertEquals("bytes=128-", noValidator["Range"])
        assertFalse(noValidator.containsKey("If-Range"))
    }

    @Test
    fun `shouldTruncateBeforeWrite, sanitizeFileName, and computeProgressPercent behave properly`() {
        assertTrue(ResumableDownloadManager.shouldTruncateBeforeWrite(200, 1024L))
        assertFalse(ResumableDownloadManager.shouldTruncateBeforeWrite(206, 1024L))
        assertFalse(ResumableDownloadManager.shouldTruncateBeforeWrite(200, 0L))

        val cleanName = ResumableDownloadManager.sanitizeFileName(
            "https://example.com/file.zip",
            "..my/bad:file*name?.zip"
        )
        assertFalse(cleanName.contains("/"))
        assertFalse(cleanName.contains(":"))
        assertFalse(cleanName.contains("*"))
        assertFalse(cleanName.contains("?"))
        assertFalse(cleanName.startsWith("."))
        assertTrue(cleanName.endsWith(".zip"))

        assertEquals(100, ResumableDownloadManager.computeProgressPercent(10, 100, ResumableDownloadRecord.STATUS_COMPLETED))
        assertEquals(-1, ResumableDownloadManager.computeProgressPercent(50, -1, ResumableDownloadRecord.STATUS_DOWNLOADING))
        assertEquals(50, ResumableDownloadManager.computeProgressPercent(50, 100, ResumableDownloadRecord.STATUS_DOWNLOADING))
    }

    @Test
    fun `saveRecord, loadRecord, listRecords, and getStatusJson round-trip cleanly`() {
        val rec = ResumableDownloadRecord(
            id = "rdl_test_1",
            url = "https://example.com/video.mp4",
            fileName = "video.mp4",
            mimeType = "video/mp4",
            partPath = File(tempDir, "rdl_test_1.part").absolutePath,
            downloadedBytes = 250L,
            totalBytes = 1000L,
            etag = "\"etag-1\"",
            status = ResumableDownloadRecord.STATUS_PAUSED,
            updatedAtMs = 1_700_000_000_000L
        )
        ResumableDownloadManager.saveRecord(context, rec)

        val loaded = ResumableDownloadManager.loadRecord(context, "rdl_test_1")
        assertNotNull(loaded)
        assertEquals(rec.url, loaded!!.url)
        assertEquals(250L, loaded.downloadedBytes)
        assertEquals(1000L, loaded.totalBytes)
        assertEquals("\"etag-1\"", loaded.etag)
        assertEquals(ResumableDownloadRecord.STATUS_PAUSED, loaded.status)

        val list = ResumableDownloadManager.listRecords(context)
        assertEquals(1, list.size)

        val statusJson = JSONObject(ResumableDownloadManager.getStatusJson(context, "rdl_test_1"))
        assertTrue(statusJson.getBoolean("ok"))
        assertEquals(25, statusJson.getInt("progress"))
        assertEquals("paused", statusJson.getString("status"))

        val missingJson = JSONObject(ResumableDownloadManager.getStatusJson(context, "does_not_exist"))
        assertFalse(missingJson.getBoolean("ok"))
        assertEquals("not_found", missingJson.getString("status"))
    }
}
