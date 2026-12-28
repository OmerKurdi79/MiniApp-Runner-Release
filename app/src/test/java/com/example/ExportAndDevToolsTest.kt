package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.model.MiniAppItem
import com.example.runner.DevConsoleLevel
import com.example.runner.DevToolsConsoleBuffer
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageManager
import com.example.storage.MiniAppZipImportRules
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportAndDevToolsTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "export_devtools_test_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_dir", tempRoot.absolutePath)
            .commit()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
        File(context.cacheDir, MiniAppBackupManager.SHARE_EXPORT_DIR_NAME).deleteRecursively()
    }

    @Test
    fun `exportMiniAppSharePackage excludes private user data and builds safe importable miniapp`() {
        val appDir = File(tempRoot, "my_notes").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html><body>Notes</body></html>") }
        File(appDir, "app.js").writeText("console.log('hi');")
        File(appDir, "miniapp.json").writeText("""{"name":"My Notes"}""")
        File(appDir, "debug.log").writeText("transient log")

        val appUrl = "file://${indexFile.absolutePath}"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "My Notes", tempRoot.absolutePath)
        // Save private localStorage secret that MUST NOT be included in shared .miniapp
        MiniAppStorageManager.writeLocalStorageMap(
            context,
            identity,
            mapOf("apiToken" to "super-secret-token-123")
        )

        val item = MiniAppItem(
            id = indexFile.absolutePath,
            title = "My Notes",
            path = appUrl,
            folderName = appDir.name,
            isSample = false,
            storageId = identity.storageId,
            isFolderApp = true,
            appRootPath = appDir.absolutePath
        )

        val result = MiniAppBackupManager.exportMiniAppSharePackage(
            context = context,
            item = item,
            rootDirPath = tempRoot.absolutePath
        )
        assertTrue(result.success)
        assertNotNull(result.outputFile)
        assertTrue(result.outputFile!!.name.endsWith(".miniapp"))
        assertNotNull(result.shareIntent)

        // Verify FileProvider ACTION_SEND intent shape
        val chooser = result.shareIntent!!
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val sendIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(sendIntent)
        assertEquals(Intent.ACTION_SEND, sendIntent!!.action)
        assertEquals("application/zip", sendIntent.type)
        assertTrue((sendIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        val streamUri = sendIntent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        assertEquals("content", streamUri?.scheme)

        // Verify archive contents: app files only, zero user data, compatible with importer
        ZipFile(result.outputFile!!).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertTrue(names.any { it.endsWith("/index.html") })
            assertTrue(names.any { it.endsWith("/app.js") })
            assertTrue(names.any { it.endsWith("/miniapp.json") })
            assertFalse(names.any { it.contains("local_storage.json") })
            assertFalse(names.any { it.contains("storage/") })
            assertFalse(names.any { it.contains("backup_manifest.json") })
            assertFalse(names.any { it.endsWith(".log") })

            val topFolder = MiniAppZipImportRules.detectSingleTopLevelFolder(names)
            assertNotNull(topFolder)
            assertTrue(MiniAppZipImportRules.hasRootIndexHtml(names, topFolder))
        }
    }

    @Test
    fun `exportMiniAppSharePackage wraps single HTML file as index html`() {
        val singleFile = File(tempRoot, "calculator.html").apply { writeText("<html><body>Calc</body></html>") }
        val appUrl = "file://${singleFile.absolutePath}"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "Quick Calc", tempRoot.absolutePath)
        val item = MiniAppItem(
            id = singleFile.absolutePath,
            title = "Quick Calc",
            path = appUrl,
            folderName = "",
            isSample = false,
            storageId = identity.storageId,
            isFolderApp = false,
            appRootPath = singleFile.absolutePath
        )

        val result = MiniAppBackupManager.exportMiniAppSharePackage(context, item, tempRoot.absolutePath)
        assertTrue(result.success)
        ZipFile(result.outputFile!!).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertEquals(listOf("Quick Calc/index.html"), names)
            val topFolder = MiniAppZipImportRules.detectSingleTopLevelFolder(names)
            assertTrue(MiniAppZipImportRules.hasRootIndexHtml(names, topFolder))
        }
    }

    @Test
    fun `exportMiniAppSharePackage omits private runtime files by default and honors explicit selection`() {
        val appDir = File(tempRoot, "chat_helper").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html><body>Chat</body></html>") }
        File(appDir, "miniapp.json").writeText("""{"name":"Chat Helper"}""")
        File(appDir, "attachments").apply { mkdirs() }.let { File(it, "pic.png").writeText("img") }
        File(appDir, "responses").apply { mkdirs() }.let { File(it, "out.json").writeText("{}") }
        File(appDir, "my_chats.json").writeText("[]")
        File(appDir, "bot.py").writeText("print('secret')")
        File(appDir, ".env").writeText("API_KEY=123")

        val appUrl = "file://${indexFile.absolutePath}"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "Chat Helper", tempRoot.absolutePath)
        val item = MiniAppItem(
            id = indexFile.absolutePath,
            title = "Chat Helper",
            path = appUrl,
            folderName = appDir.name,
            isSample = false,
            storageId = identity.storageId,
            isFolderApp = true,
            appRootPath = appDir.absolutePath
        )

        val preview = MiniAppBackupManager.buildShareExportPreview(context, item, tempRoot.absolutePath)
        assertTrue(preview.targetExists)
        assertEquals(setOf("index.html", "miniapp.json"), preview.defaultSelectedPaths)
        assertEquals(5, preview.skippedSensitiveCount)

        // Default share excludes all private/runtime files
        val defaultExport = MiniAppBackupManager.exportMiniAppSharePackage(context, item, tempRoot.absolutePath)
        assertTrue(defaultExport.success)
        ZipFile(defaultExport.outputFile!!).use { zf ->
            val names = zf.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("chat helper/index.html", "chat helper/miniapp.json"), names)
        }

        // Explicit opt-in includes chosen file while still excluding the rest
        val optInExport = MiniAppBackupManager.exportMiniAppSharePackage(
            context = context,
            item = item,
            rootDirPath = tempRoot.absolutePath,
            selectedRelativePaths = setOf("index.html", "bot.py")
        )
        assertTrue(optInExport.success)
        ZipFile(optInExport.outputFile!!).use { zf ->
            val names = zf.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("chat helper/index.html", "chat helper/bot.py"), names)
        }
    }

    @Test
    fun `cleanupStaleShareExports removes expired files and enforces cap`() {
        val exportDir = File(context.cacheDir, MiniAppBackupManager.SHARE_EXPORT_DIR_NAME).apply { mkdirs() }
        val now = 10_000_000L
        val stale = File(exportDir, "old.miniapp").apply {
            writeText("x")
            setLastModified(now - 2 * 60 * 60 * 1000L)
        }
        val freshFiles = (1..4).map { i ->
            File(exportDir, "fresh_$i.miniapp").apply {
                writeText("x")
                setLastModified(now - i * 1_000L)
            }
        }

        MiniAppBackupManager.cleanupStaleShareExports(context.cacheDir, nowMs = now, maxKeep = 2)
        assertFalse(stale.exists())
        assertTrue(freshFiles[0].exists())
        assertTrue(freshFiles[1].exists())
        assertFalse(freshFiles[2].exists())
        assertFalse(freshFiles[3].exists())
    }

    @Test
    fun `DevToolsConsoleBuffer bounds size, tracks error count, filters, truncates, and formats copy text`() {
        val buf = DevToolsConsoleBuffer(maxEntries = 3, maxMessageChars = 10)
        buf.add(DevConsoleLevel.ERROR, "first error", "file:///app/index.html", 12, 1000L)
        buf.add(DevConsoleLevel.LOG, "hello world overflowing", "https://miniapp.local/app/main.js?v=2", 42, 2000L)
        buf.add(DevConsoleLevel.WARN, "watch out", "", 0, 3000L)
        assertEquals(3, buf.totalCount())
        assertEquals(1, buf.errorCount())

        // Adding 4th entry evicts oldest (the error)
        buf.add(DevConsoleLevel.ERROR, "boom", "https://miniapp.local/app/app.js", 7, 4000L)
        assertEquals(3, buf.totalCount())
        assertEquals(1, buf.errorCount())

        val errorsOnly = buf.snapshot(errorsOnly = true)
        assertEquals(1, errorsOnly.size)
        assertEquals("boom", errorsOnly[0].message)

        val all = buf.snapshot(errorsOnly = false)
        assertTrue(all[0].message.endsWith("… [truncated]"))
        assertEquals("main.js:42", DevToolsConsoleBuffer.shortSourceLabel(all[0].source, all[0].lineNumber))

        val formatted = DevToolsConsoleBuffer.formatForCopy(errorsOnly)
        assertTrue(formatted.contains("[ERR] boom (app.js:7)"))

        buf.clear()
        assertEquals(0, buf.totalCount())
        assertEquals(0, buf.errorCount())
    }
}
