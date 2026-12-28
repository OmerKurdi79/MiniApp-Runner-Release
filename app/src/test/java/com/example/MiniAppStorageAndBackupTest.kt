package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.scanner.DirectoryScanner
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniAppStorageAndBackupTest {

    private lateinit var context: Context
    private lateinit var tempRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRootDir = File(context.cacheDir, "test_miniapps_${System.nanoTime()}").apply { mkdirs() }
        MiniAppStorageManager.getDataRootDir(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        tempRootDir.deleteRecursively()
        MiniAppStorageManager.getDataRootDir(context).deleteRecursively()
    }

    @Test
    fun `per-app storage is isolated and clearing one app does not affect another`() = runBlocking {
        val appADir = File(tempRootDir, "habit_tracker").apply { mkdirs() }
        File(appADir, "index.html").writeText("<html><head><title>Habits</title></head><body>Hi</body></html>")
        val appBDir = File(tempRootDir, "budget_app").apply { mkdirs() }
        File(appBDir, "index.html").writeText("<html><head><title>Budget</title></head><body>Hi</body></html>")

        val apps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertEquals(2, apps.size)

        val appA = apps.first { it.folderName == "habit_tracker" }
        val appB = apps.first { it.folderName == "budget_app" }
        assertNotEquals(appA.storageId, appB.storageId)

        val idA = MiniAppStorageManager.resolveIdentity(context, appA.path, appA.title, tempRootDir.absolutePath)
        val idB = MiniAppStorageManager.resolveIdentity(context, appB.path, appB.title, tempRootDir.absolutePath)

        MiniAppStorageManager.setItem(context, idA, "streak", "42")
        MiniAppStorageManager.setItem(context, idA, "theme", "dark")
        MiniAppStorageManager.setItem(context, idB, "balance", "999.50")

        val overviewBefore = MiniAppStorageManager.computeStorageOverview(context, apps, tempRootDir.absolutePath)
        assertTrue(overviewBefore.perAppUsage[appA.storageId]!!.totalSavedDataBytes > 0)
        assertEquals(2, overviewBefore.perAppUsage[appA.storageId]!!.localStorageKeyCount)
        assertEquals(1, overviewBefore.perAppUsage[appB.storageId]!!.localStorageKeyCount)

        // Clear ONLY App A
        MiniAppStorageManager.clearAppData(context, appA.storageId, appA.title, appA.folderName)

        assertNull(MiniAppStorageManager.getItem(context, appA.storageId, "streak"))
        assertFalse(MiniAppStorageManager.isLegacyAdoptionAllowed(context, appA.storageId))
        // App B remains untouched!
        assertEquals("999.50", MiniAppStorageManager.getItem(context, appB.storageId, "balance"))
    }

    @Test
    fun `multi-page mini-app subpages resolve to the same storage identity`() {
        val appDir = File(tempRootDir, "journal").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val subDir = File(appDir, "pages").apply { mkdirs() }
        val subPage = File(subDir, "entry.html").apply { writeText("<html></html>") }

        val idMain = MiniAppStorageManager.resolveIdentity(context, "file://${indexFile.absolutePath}", "Journal", tempRootDir.absolutePath)
        val idSub = MiniAppStorageManager.resolveIdentity(context, "file://${subPage.absolutePath}", "Journal", tempRootDir.absolutePath)

        assertEquals(idMain.storageId, idSub.storageId)
        assertTrue(idMain.isFolderApp)
    }

    @Test
    fun `html shim injects synchronously right after head tag before page scripts`() {
        val html = "<!DOCTYPE html><html><head><title>App</title><script>localStorage.getItem('x');</script></head><body></body></html>"
        val injected = MiniAppStorageManager.injectStorageShimIntoHtml(html, "window.__TEST__=1;")
        val shimIndex = injected.indexOf("data-miniapp-storage=\"1\"")
        val pageScriptIndex = injected.indexOf("localStorage.getItem('x')")
        assertTrue(shimIndex > 0)
        assertTrue(shimIndex < pageScriptIndex)
    }

    @Test
    fun `deleteMiniApp removes folder app or standalone file safely without touching root`() = runBlocking {
        val folderAppDir = File(tempRootDir, "timer_app").apply { mkdirs() }
        File(folderAppDir, "index.html").writeText("<title>Timer</title>")
        File(folderAppDir, "style.css").writeText("body{}")
        val standaloneFile = File(tempRootDir, "quick_note.html").apply { writeText("<title>Quick Note</title>") }

        val apps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertEquals(2, apps.size)

        val folderApp = apps.first { it.isFolderApp }
        val fileApp = apps.first { !it.isFolderApp }

        // Save data in both
        val idFolder = MiniAppStorageManager.resolveIdentity(context, folderApp.path, folderApp.title, tempRootDir.absolutePath)
        MiniAppStorageManager.setItem(context, idFolder, "preset", "25m")

        // Delete standalone file -> root dir MUST survive!
        val (deletedFile, _) = MiniAppStorageManager.deleteMiniAppFromDisk(context, fileApp, tempRootDir.absolutePath, true)
        assertTrue(deletedFile)
        assertFalse(standaloneFile.exists())
        assertTrue(tempRootDir.exists())
        assertTrue(folderAppDir.exists())

        // Delete folder app and keep saved data -> folder gone, saved data detected as orphaned!
        val (deletedFolder, _) = MiniAppStorageManager.deleteMiniAppFromDisk(context, folderApp, tempRootDir.absolutePath, false)
        assertTrue(deletedFolder)
        assertFalse(folderAppDir.exists())
        assertTrue(tempRootDir.exists())

        val remainingApps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertTrue(remainingApps.isEmpty())
        val overview = MiniAppStorageManager.computeStorageOverview(context, remainingApps, tempRootDir.absolutePath)
        assertEquals(1, overview.orphanedApps.size)
        assertEquals("Timer", overview.orphanedApps.first().lastKnownTitle)
    }

    @Test
    fun `full single-app backup restores both deleted folder and saved keys`() = runBlocking {
        val appDir = File(tempRootDir, "todo_pro").apply { mkdirs() }
        File(appDir, "index.html").writeText("<html><head><title>Todo Pro</title></head><body>v1</body></html>")
        File(appDir, "app.js").writeText("console.log('ok');")

        val app = DirectoryScanner.scanLocalDirectory(tempRootDir).single()
        val identity = MiniAppStorageManager.resolveIdentity(context, app.path, app.title, tempRootDir.absolutePath)
        MiniAppStorageManager.setItem(context, identity, "tasks", "[{\"id\":1,\"text\":\"Ship it\"}]")

        // Export Full Backup (code + data) to byte array
        val baos = ByteArrayOutputStream()
        val backupRes = MiniAppBackupManager.exportSingleAppBackup(context, app, tempRootDir.absolutePath, true, baos)
        assertTrue(backupRes.success)
        val zipBytes = baos.toByteArray()
        assertTrue(zipBytes.isNotEmpty())

        // Completely delete the app folder AND its saved data
        val (deleted, _) = MiniAppStorageManager.deleteMiniAppFromDisk(context, app, tempRootDir.absolutePath, true)
        assertTrue(deleted)
        assertFalse(appDir.exists())
        assertNull(MiniAppStorageManager.getItem(context, app.storageId, "tasks"))

        // Restore from backup!
        val restoreRes = MiniAppBackupManager.restoreFromBytes(context, zipBytes, tempRootDir.absolutePath, null)
        assertTrue(restoreRes.success)
        assertEquals(1, restoreRes.keysRestored)
        assertEquals(2, restoreRes.filesRestored)
        assertTrue(File(appDir, "index.html").exists())
        assertTrue(File(appDir, "app.js").exists())

        val restoredApps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertEquals(1, restoredApps.size)
        val restoredVal = MiniAppStorageManager.getItem(context, restoredApps.first().storageId, "tasks")
        assertEquals("[{\"id\":1,\"text\":\"Ship it\"}]", restoredVal)
    }

    @Test
    fun `renameMiniAppOnDisk updates HTML title, manifest, disk folder, and migrates isolated storage`() = runBlocking {
        val oldDir = File(tempRootDir, "habit_old").apply { mkdirs() }
        File(oldDir, "index.html").writeText("<!doctype html><html><head><title>Old Habits</title></head><body>ok</body></html>")
        File(oldDir, "manifest.json").writeText("""{"name":"Old Habits","short_name":"Old"}""")

        val app = DirectoryScanner.scanLocalDirectory(tempRootDir).single()
        val oldIdentity = MiniAppStorageManager.resolveIdentity(context, app.path, app.title, tempRootDir.absolutePath)
        MiniAppStorageManager.setItem(context, oldIdentity, "streak", "99")

        val renameRes = MiniAppStorageManager.renameMiniAppOnDisk(
            context = context,
            item = app,
            rootDirPath = tempRootDir.absolutePath,
            newTitleRaw = "Daily Focus",
            newSourceNameRaw = "daily_focus"
        )

        assertTrue(renameRes.success)
        assertFalse(oldDir.exists())
        val newDir = File(tempRootDir, "daily_focus")
        assertTrue(newDir.exists())

        val updatedHtml = File(newDir, "index.html").readText()
        assertTrue(updatedHtml.contains("<title>Daily Focus</title>"))
        val updatedManifest = File(newDir, "manifest.json").readText()
        assertTrue(updatedManifest.contains("\"Daily Focus\""))

        val rescanned = DirectoryScanner.scanLocalDirectory(tempRootDir)
        assertEquals(1, rescanned.size)
        assertEquals("Daily Focus", rescanned.first().title)
        assertEquals("daily_focus", rescanned.first().folderName)

        // Isolated localStorage migrated seamlessly with zero orphans
        assertEquals("99", MiniAppStorageManager.getItem(context, rescanned.first().storageId, "streak"))
        val overview = MiniAppStorageManager.computeStorageOverview(context, rescanned, tempRootDir.absolutePath)
        assertTrue(overview.orphanedApps.isEmpty())
    }

    @Test
    fun `renameMiniAppOnDisk renames standalone html file preserving extension and rejects collisions`() = runBlocking {
        val fileA = File(tempRootDir, "scratch.html").apply {
            writeText("<html><head></head><body>hi</body></html>")
        }
        File(tempRootDir, "taken.html").writeText("<html><head><title>Taken</title></head></html>")

        val apps = DirectoryScanner.scanLocalDirectory(tempRootDir)
        val scratchApp = apps.first { it.id == fileA.canonicalPath }

        // Collision fails safely without altering original file
        val collision = MiniAppStorageManager.renameMiniAppOnDisk(
            context = context,
            item = scratchApp,
            rootDirPath = tempRootDir.absolutePath,
            newTitleRaw = "Taken",
            newSourceNameRaw = "taken"
        )
        assertFalse(collision.success)
        assertTrue(fileA.exists())

        // Valid rename appends .html automatically and inserts <title> inside <head>
        val ok = MiniAppStorageManager.renameMiniAppOnDisk(
            context = context,
            item = scratchApp,
            rootDirPath = tempRootDir.absolutePath,
            newTitleRaw = "Quick Pad",
            newSourceNameRaw = "quick_pad"
        )
        assertTrue(ok.success)
        assertFalse(fileA.exists())
        val renamedFile = File(tempRootDir, "quick_pad.html")
        assertTrue(renamedFile.exists())
        assertTrue(renamedFile.readText().contains("<title>Quick Pad</title>"))
    }

    @Test
    fun `renameMiniAppOnDisk renames in place inside MiniApps APPs subfolder with spaces and case-only names`() = runBlocking {
        val miniAppsRoot = File(tempRootDir, "MiniApps").apply { mkdirs() }
        val appsSub = File(miniAppsRoot, "APPs").apply { mkdirs() }
        val onyxDir = File(appsSub, "onyx").apply { mkdirs() }
        File(onyxDir, "index.html").writeText("<!doctype html><html><head><title>Onyx</title></head><body>ok</body></html>")
        File(onyxDir, "miniapp.json").writeText("""{"fullscreen": true}""")

        val app = DirectoryScanner.scanLocalDirectory(miniAppsRoot).single()
        assertEquals("onyx", app.folderName)
        val oldIdentity = MiniAppStorageManager.resolveIdentity(context, app.path, app.title, miniAppsRoot.absolutePath)
        MiniAppStorageManager.setItem(context, oldIdentity, "mode", "pro")

        // Rename passing MiniApps parent root and a destination name containing spaces
        val renameRes = MiniAppStorageManager.renameMiniAppOnDisk(
            context = context,
            item = app,
            rootDirPath = miniAppsRoot.absolutePath,
            newTitleRaw = "Web Manager",
            newSourceNameRaw = "Web Manager"
        )
        assertTrue(renameRes.message, renameRes.success)
        assertFalse(onyxDir.exists())
        val movedDir = File(appsSub, "Web Manager")
        assertTrue("Expected renamed app inside APPs/ subfolder", movedDir.exists())
        assertFalse("Must not move app out into MiniApps/ root", File(miniAppsRoot, "Web Manager").exists())

        val rescanned = DirectoryScanner.scanLocalDirectory(miniAppsRoot).single()
        assertEquals("Web Manager", rescanned.title)
        assertEquals("Web Manager", rescanned.folderName)
        assertEquals("pro", MiniAppStorageManager.getItem(context, rescanned.storageId, "mode"))

        // Case-only rename stays inside APPs/
        val caseRes = MiniAppStorageManager.renameMiniAppOnDisk(
            context = context,
            item = rescanned,
            rootDirPath = miniAppsRoot.absolutePath,
            newTitleRaw = "Web Manager",
            newSourceNameRaw = "web manager"
        )
        assertTrue(caseRes.message, caseRes.success)
        assertTrue(File(appsSub, "web manager").exists())

        // Verify optional manifest resolves inside APPs/<app> when saved root is MiniApps/
        context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_dir", miniAppsRoot.absolutePath)
            .commit()
        val manifest = com.example.manifest.MiniAppManifestLoader.parseOptionalManifestForApp(
            context,
            "file://${File(appsSub, "web manager/index.html").absolutePath}"
        )
        assertEquals(true, manifest?.fullscreen)
    }
}
