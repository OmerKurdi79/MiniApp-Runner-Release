package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.NativeFileManagerBridge
import com.example.bridge.NativeMediaStoreBridge
import com.example.scanner.DirectoryScanner
import com.example.sniffer.MediaSnifferEngine
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OptimizationRegressionTest {

    private lateinit var context: Context
    private lateinit var tempRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRootDir = File(context.cacheDir, "opt_reg_${System.nanoTime()}").apply { mkdirs() }
        MiniAppStorageManager.getDataRootDir(context).deleteRecursively()
        NativeMediaStoreBridge.clearThumbnailCache(context)
    }

    @After
    fun tearDown() {
        tempRootDir.deleteRecursively()
        MiniAppStorageManager.getDataRootDir(context).deleteRecursively()
        NativeMediaStoreBridge.clearThumbnailCache(context)
    }

    @Test
    fun `storage localStorage cache stays coherent across writes, external edits, deletions, and clears`() {
        val appDir = File(tempRootDir, "notes_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply {
            writeText("<html><head><title>Notes</title></head></html>")
        }
        val identity = MiniAppStorageManager.resolveIdentity(
            context,
            "file://${indexFile.absolutePath}",
            "Notes",
            tempRootDir.absolutePath
        )

        // Write & repeated reads (hits in-memory cache immediately)
        MiniAppStorageManager.setItem(context, identity, "draft", "hello")
        assertEquals("hello", MiniAppStorageManager.getItem(context, identity.storageId, "draft"))
        assertEquals("hello", MiniAppStorageManager.getItem(context, identity.storageId, "draft"))
        MiniAppStorageManager.flushStorage(identity.storageId)

        // External file overwrite with different length must bypass stale cache immediately
        val lsFile = File(MiniAppStorageManager.getAppDataDir(context, identity.storageId), "local_storage.json")
        assertTrue(lsFile.exists())
        lsFile.writeText("""{"draft":"externally_updated_value"}""")
        assertEquals("externally_updated_value", MiniAppStorageManager.getItem(context, identity.storageId, "draft"))

        // External file deletion must return null/empty immediately
        assertTrue(lsFile.delete())
        assertNull(MiniAppStorageManager.getItem(context, identity.storageId, "draft"))

        // Re-populate and verify clearAppData invalidates cache cleanly
        MiniAppStorageManager.setItem(context, identity, "k1", "v1")
        assertEquals("v1", MiniAppStorageManager.getItem(context, identity.storageId, "k1"))
        MiniAppStorageManager.clearAppData(context, identity.storageId, "Notes", "notes_app")
        assertNull(MiniAppStorageManager.getItem(context, identity.storageId, "k1"))
    }

    @Test
    fun `streaming restoreFromFile restores all-apps backup and rejects Zip-Slip entries`() = runBlocking {
        val appADir = File(tempRootDir, "alpha").apply { mkdirs() }
        File(appADir, "index.html").writeText("<html><head><title>Alpha</title></head><body>A</body></html>")
        val appBDir = File(tempRootDir, "beta").apply { mkdirs() }
        File(appBDir, "index.html").writeText("<html><head><title>Beta</title></head><body>B</body></html>")

        val apps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertEquals(2, apps.size)
        for (app in apps) {
            val id = MiniAppStorageManager.resolveIdentity(context, app.path, app.title, tempRootDir.absolutePath)
            MiniAppStorageManager.setItem(context, id, "saved_by", app.folderName)
        }

        // Export all-apps backup directly to file
        val backupFile = File(context.cacheDir, "all_apps_test_${System.nanoTime()}.zip")
        try {
            FileOutputStream(backupFile).use { fos ->
                val exportRes = MiniAppBackupManager.exportAllAppsBackup(
                    context = context,
                    apps = apps,
                    rootDirPath = tempRootDir.absolutePath,
                    includeAppFiles = true,
                    outputStream = fos
                )
                assertTrue(exportRes.success)
            }
            assertTrue(backupFile.length() > 0L)

            // Wipe both apps and their data
            appADir.deleteRecursively()
            appBDir.deleteRecursively()
            MiniAppStorageManager.getDataRootDir(context).deleteRecursively()

            // Restore via streaming ZipFile path
            val restoreRes = MiniAppBackupManager.restoreFromFile(
                context = context,
                file = backupFile,
                rootDirPath = tempRootDir.absolutePath,
                targetApp = null
            )
            assertTrue(restoreRes.success)
            assertEquals(2, restoreRes.appsRestored)
            assertEquals(2, restoreRes.keysRestored)
            assertTrue(File(appADir, "index.html").exists())
            assertTrue(File(appBDir, "index.html").exists())

            val rescanned = DirectoryScanner.scanLocalDirectory(tempRootDir)
            assertEquals(2, rescanned.size)
            for (app in rescanned) {
                assertEquals(app.folderName, MiniAppStorageManager.getItem(context, app.storageId, "saved_by"))
            }
        } finally {
            backupFile.delete()
        }

        // Verify Zip-Slip traversal entry inside an archive is safely ignored
        val maliciousZip = File(context.cacheDir, "malicious_${System.nanoTime()}.zip")
        val escapedFile = File(tempRootDir.parentFile, "escaped_pwn.txt")
        try {
            ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(
                    """{"version":1,"backupType":"single_app","storageId":"evil_id","folderName":"evil","title":"Evil","isFolderApp":true,"entryFileName":"index.html","includesAppFiles":true,"includesHeavyData":false}"""
                        .toByteArray()
                )
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("app_files/../../escaped_pwn.txt"))
                zos.write("should_not_escape".toByteArray())
                zos.closeEntry()
            }
            MiniAppBackupManager.restoreFromFile(context, maliciousZip, tempRootDir.absolutePath, null)
            assertFalse("Zip-Slip file must never be created outside root", escapedFile.exists())
        } finally {
            maliciousZip.delete()
            escapedFile.delete()
        }
    }

    @Test
    fun `single-pass FileManagerBridge listDirectory sorts by name, size, date, type and paginates accurately`() {
        val dir = File(tempRootDir, "sort_test").apply { mkdirs() }
        val sub = File(dir, "z_folder").apply { mkdirs() }
        val fSmall = File(dir, "b_note.txt").apply {
            writeText("12")
            setLastModified(1_000_000L)
        }
        val fLarge = File(dir, "a_image.png").apply {
            writeText("12345678901234567890")
            setLastModified(3_000_000L)
        }
        val fMid = File(dir, "c_data.json").apply {
            writeText("123456")
            setLastModified(2_000_000L)
        }

        // Sort by date desc, foldersFirst = true
        val byDate = NativeFileManagerBridge.listDirectory(
            dir,
            """{"foldersFirst":true,"sortBy":"date","sortOrder":"desc"}"""
        )
        assertTrue(byDate.getBoolean("ok"))
        val dateEntries = byDate.getJSONArray("entries")
        assertEquals(4, dateEntries.length())
        assertEquals(sub.name, dateEntries.getJSONObject(0).getString("name"))
        assertEquals(fLarge.name, dateEntries.getJSONObject(1).getString("name"))
        assertEquals(fMid.name, dateEntries.getJSONObject(2).getString("name"))
        assertEquals(fSmall.name, dateEntries.getJSONObject(3).getString("name"))

        // Paginate with offset=1, limit=2, foldersFirst=false, sortBy=name asc
        val paged = NativeFileManagerBridge.listDirectory(
            dir,
            """{"foldersFirst":false,"sortBy":"name","sortOrder":"asc","offset":1,"limit":2}"""
        )
        assertEquals(4, paged.getInt("totalCount"))
        assertTrue(paged.getBoolean("hasMore"))
        val pageEntries = paged.getJSONArray("entries")
        assertEquals(2, pageEntries.length())
        assertEquals(fSmall.name, pageEntries.getJSONObject(0).getString("name"))
        assertEquals(fMid.name, pageEntries.getJSONObject(1).getString("name"))

        // Single-pass deleteFile removes nested tree cleanly
        File(sub, "nested.txt").writeText("hi")
        val delRes = NativeFileManagerBridge.deleteFile(context, sub, recursive = true)
        assertTrue(delRes.getBoolean("ok"))
        assertFalse(sub.exists())
    }

    @Test
    fun `concurrent thumbnail requests for the same image deduplicate safely without file corruption`() = runBlocking {
        val imgFile = File(tempRootDir, "concurrent_photo.png")
        val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(180, 90, 220))
        FileOutputStream(imgFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val thumbUrl = NativeMediaStoreBridge.buildThumbnailUrl(
            contentUriOrPath = imgFile.absolutePath,
            size = 160,
            mediaType = "image",
            dateModifiedMs = imgFile.lastModified()
        )
        val uri = Uri.parse(thumbUrl)

        val responses = (1..6).map {
            async {
                val res = NativeMediaStoreBridge.handleThumbnailRequest(context, uri)
                assertEquals(200, res.statusCode)
                res.data.readBytes()
            }
        }.awaitAll()

        for (bytes in responses) {
            assertTrue("Decoded JPEG bytes should be non-empty", bytes.size > 100)
            // JPEG SOI marker 0xFF 0xD8
            assertEquals(0xFF.toByte(), bytes[0])
            assertEquals(0xD8.toByte(), bytes[1])
        }
    }

    @Test
    fun `MediaSnifferEngine precompiled regexes extract clean filenames and media categories`() {
        val classified = MediaSnifferEngine.classifyResponseHeaders(
            url = "https://cdn.example.com/videos/holiday_clip_1080p.mp4?token=abc",
            contentType = "video/mp4; charset=binary",
            contentDisposition = "attachment; filename=\"Summer_Clip_1080p.mp4\"",
            contentLength = 12_500_000L,
            referer = "https://example.com/watch",
            userAgent = "TestUA/1.0",
            cookie = "",
            pageUrl = "https://example.com/watch",
            pageTitle = "Holiday Video"
        )
        assertNotNull(classified)
        assertEquals("Summer_Clip_1080p.mp4", classified!!.fileName)
        assertEquals("video/mp4", classified.mimeType)
    }
}
