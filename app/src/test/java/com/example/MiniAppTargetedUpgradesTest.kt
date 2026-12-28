package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.NativeJsBridge
import com.example.bridge.TermuxBridge
import com.example.bridge.TermuxResultReceiver
import com.example.model.MiniAppItem
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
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
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniAppTargetedUpgradesTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        tempRoot = File(context.cacheDir, "targeted_upgrades_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_dir", tempRoot.absolutePath)
            .commit()
        TermuxResultReceiver.unregisterActiveListener()
    }

    @After
    fun tearDown() {
        TermuxResultReceiver.unregisterActiveListener()
        scope.cancel()
        tempRoot.deleteRecursively()
    }

    // =========================================================================
    // 1. Per-commandId Termux Result Routing
    // =========================================================================

    @Test
    fun `Termux results route strictly by commandId without cross-card collisions`() {
        val ownerA = Any()
        val ownerB = Any()
        val receivedA = mutableListOf<Pair<String?, String>>()
        val receivedB = mutableListOf<Pair<String?, String>>()
        val fallbackReceived = mutableListOf<Pair<String?, String>>()

        TermuxResultReceiver.registerActiveListener { cb, json ->
            fallbackReceived.add(cb to json)
        }
        TermuxResultReceiver.registerCommandListener("cmd-card-a", { cb, json ->
            receivedA.add(cb to json)
        }, ownerA)
        TermuxResultReceiver.registerCommandListener("cmd-card-b", { cb, json ->
            receivedB.add(cb to json)
        }, ownerB)

        val receiver = TermuxResultReceiver()
        val intentB = Intent(TermuxBridge.ACTION_TERMUX_RESULT).apply {
            putExtra(TermuxBridge.EXTRA_COMMAND_ID, "cmd-card-b")
            putExtra(TermuxBridge.EXTRA_CALLBACK_NAME, "cbB")
            putExtra("result", Bundle().apply {
                putString("stdout", "from-B")
                putInt("exitCode", 0)
            })
        }
        val intentA = Intent(TermuxBridge.ACTION_TERMUX_RESULT).apply {
            putExtra(TermuxBridge.EXTRA_COMMAND_ID, "cmd-card-a")
            putExtra(TermuxBridge.EXTRA_CALLBACK_NAME, "cbA")
            putExtra("result", Bundle().apply {
                putString("stdout", "from-A")
                putInt("exitCode", 0)
            })
        }

        receiver.onReceive(context, intentB)
        receiver.onReceive(context, intentA)

        assertEquals(1, receivedA.size)
        assertEquals("cbA", receivedA[0].first)
        assertEquals("from-A", JSONObject(receivedA[0].second).getString("stdout"))

        assertEquals(1, receivedB.size)
        assertEquals("cbB", receivedB[0].first)
        assertEquals("from-B", JSONObject(receivedB[0].second).getString("stdout"))

        // Matched commandIds must NOT leak to global fallback listener
        assertTrue(fallbackReceived.isEmpty())

        // Legacy result without a registered commandId falls back cleanly
        val legacyIntent = Intent(TermuxBridge.ACTION_TERMUX_RESULT).apply {
            putExtra(TermuxBridge.EXTRA_COMMAND_ID, "unknown-legacy-id")
            putExtra(TermuxBridge.EXTRA_CALLBACK_NAME, "cbLegacy")
            putExtra("stdout", "legacy-ok")
            putExtra("exitCode", 0)
        }
        receiver.onReceive(context, legacyIntent)
        assertEquals(1, fallbackReceived.size)
        assertEquals("cbLegacy", fallbackReceived[0].first)
        assertEquals("legacy-ok", JSONObject(fallbackReceived[0].second).getString("stdout"))
    }

    @Test
    fun `unregisterOwnerListeners removes pending commands on Activity destroy`() {
        val owner = Any()
        var called = false
        TermuxResultReceiver.registerCommandListener("cmd-pending", { _, _ -> called = true }, owner)
        TermuxResultReceiver.unregisterOwnerListeners(owner)

        TermuxResultReceiver.dispatchResult("cmd-pending", "cb", """{"success":true}""")
        assertFalse(called)
    }

    // =========================================================================
    // 2. Relative Path Support in File Bridge
    // =========================================================================

    @Test
    fun `file bridge resolves relative paths against current MiniApp folder and keeps absolute paths working`() {
        val appDir = File(tempRoot, "weather_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val absoluteOutside = File(tempRoot, "shared_abs.txt")

        val appUrl = "file://${indexFile.absolutePath}?tab=1#top"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "Weather")
        BridgePermissionManager.setDecision(
            context,
            identity.storageId,
            BridgePermissionGroup.FILES,
            BridgePermissionDecision.ALLOW
        )
        val bridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = scope,
            currentAppPathProvider = { appUrl },
            currentAppTitleProvider = { "Weather" },
            currentWebViewUrlProvider = { appUrl }
        )

        // Relative write / exists / read
        assertTrue(bridge.writeFile("response.json", """{"temp":24}"""))
        assertTrue(bridge.fileExists("response.json"))
        assertTrue(bridge.fileExists("./response.json"))
        assertEquals("""{"temp":24}""", bridge.readFile("response.json"))
        assertTrue(File(appDir, "response.json").exists())

        // Nested relative path
        assertTrue(bridge.writeFile("cache/nested.txt", "hello-nested"))
        assertEquals("hello-nested", bridge.readFile("cache/nested.txt"))

        // Relative listFiles on MiniApp root and subfolder
        val rootListing = JSONArray(bridge.listFiles("."))
        val rootNames = (0 until rootListing.length()).map { rootListing.getJSONObject(it).getString("name") }
        assertTrue(rootNames.contains("response.json"))
        assertTrue(rootNames.contains("cache"))

        val subListing = JSONArray(bridge.listFiles("cache"))
        assertEquals(1, subListing.length())
        assertEquals("nested.txt", subListing.getJSONObject(0).getString("name"))

        // Absolute path behavior unchanged
        assertTrue(bridge.writeFile(absoluteOutside.absolutePath, "abs-content"))
        assertTrue(bridge.fileExists(absoluteOutside.absolutePath))
        assertEquals("abs-content", bridge.readFile(absoluteOutside.absolutePath))
    }

    // =========================================================================
    // 3. Exclude Transient Runtime/Cache Files from Backups & Size Stats
    // =========================================================================

    @Test
    fun `computeFolderStats and backup ZIP exclude pycache, git, pyc, pyo, log, and pid`() {
        val appDir = File(tempRoot, "py_daemon_app").apply { mkdirs() }
        val indexHtml = File(appDir, "index.html").apply { writeText("<html><body>Py</body></html>") }
        val scriptPy = File(appDir, "server.py").apply { writeText("print('ok')") }

        // Transient dirs & files that must be excluded
        val pycacheDir = File(appDir, "__pycache__").apply { mkdirs() }
        File(pycacheDir, "server.cpython-311.pyc").writeText("binary-bytecode-1234567890")
        File(pycacheDir, "extra.txt").writeText("inside-pycache")

        val gitDir = File(appDir, ".git/objects/aa").apply { mkdirs() }
        File(gitDir, "packfile").writeText("huge-git-object-data-0000000000000000")
        File(File(appDir, ".git"), "HEAD").writeText("ref: refs/heads/main")

        File(appDir, "module.pyc").writeText("pyc-junk")
        File(appDir, "module.pyo").writeText("pyo-junk")
        File(appDir, "daemon.log").writeText("log-line-1\nlog-line-2\n")
        File(appDir, "daemon.pid").writeText("4242")

        // 1) Folder stats
        val (bytes, count) = MiniAppStorageManager.computeFolderStats(appDir)
        assertEquals(2, count)
        assertEquals(indexHtml.length() + scriptPy.length(), bytes)

        // 2) Backup ZIP
        val identity = MiniAppStorageManager.resolveIdentity(
            context = context,
            appPathOrUrl = "file://${indexHtml.absolutePath}",
            displayTitle = "Py Daemon",
            rootDirOverride = tempRoot.absolutePath
        )
        val item = MiniAppItem(
            id = indexHtml.absolutePath,
            title = "Py Daemon",
            path = "file://${indexHtml.absolutePath}",
            folderName = appDir.name,
            isSample = false,
            storageId = identity.storageId,
            isFolderApp = true,
            appRootPath = appDir.absolutePath
        )
        val zipOut = File(tempRoot, "backup_py_daemon.zip")
        val result = zipOut.outputStream().use { fos ->
            MiniAppBackupManager.exportSingleAppBackup(
                context = context,
                item = item,
                rootDirPath = tempRoot.absolutePath,
                includeAppFiles = true,
                outputStream = fos
            )
        }
        assertTrue(result.success)

        ZipFile(zipOut).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertTrue(names.any { it.endsWith("/index.html") })
            assertTrue(names.any { it.endsWith("/server.py") })
            assertFalse(names.any { it.contains("__pycache__") })
            assertFalse(names.any { it.contains("/.git/") || it.endsWith("/.git") })
            assertFalse(names.any { it.endsWith(".pyc") || it.endsWith(".pyo") })
            assertFalse(names.any { it.endsWith(".log") || it.endsWith(".pid") })
        }
    }

    // =========================================================================
    // 4. ES Module Virtual Origin, MIME Types, Storage Identity, & miniapp.json
    // =========================================================================

    @Test
    fun `virtual origin maps local ES module apps, blocks traversal, resolves MIME types, and preserves storageId`() {
        val appDir = File(tempRoot, "es_module_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply {
            writeText("""<!doctype html><script type="module" src="./src/main.mjs"></script>""")
        }
        val srcDir = File(appDir, "src").apply { mkdirs() }
        val modFile = File(srcDir, "main.mjs").apply { writeText("export const ok = true;") }
        val secretOutside = File(tempRoot, "secret.txt").apply { writeText("do-not-read") }

        val realUrl = "file://${indexFile.absolutePath}?mode=dev#home"
        val mapping = WebAppActivity.buildVirtualOriginMapping(context, realUrl, "ES App")
        assertNotNull(mapping)
        mapping!!
        assertEquals("https://miniapp.local/es_module_app/index.html?mode=dev#home", mapping.virtualUrl)
        assertEquals(appDir.canonicalFile, mapping.rootDir.canonicalFile)

        // Resolve entry and ES module sub-files
        val resolvedIndex = WebAppActivity.resolveVirtualUriToLocalFile(
            Uri.parse("https://miniapp.local/es_module_app/index.html"),
            mapping.rootDir,
            mapping.folderName
        )
        assertEquals(indexFile.canonicalFile, resolvedIndex?.canonicalFile)

        val resolvedMod = WebAppActivity.resolveVirtualUriToLocalFile(
            Uri.parse("https://miniapp.local/es_module_app/src/main.mjs"),
            mapping.rootDir,
            mapping.folderName
        )
        assertEquals(modFile.canonicalFile, resolvedMod?.canonicalFile)

        // Root-relative Vite-style import also resolves inside app folder
        val resolvedRootRel = WebAppActivity.resolveVirtualUriToLocalFile(
            Uri.parse("https://miniapp.local/src/main.mjs"),
            mapping.rootDir,
            mapping.folderName
        )
        assertEquals(modFile.canonicalFile, resolvedRootRel?.canonicalFile)

        // Path traversal must be rejected
        assertNull(
            WebAppActivity.resolveVirtualUriToLocalFile(
                Uri.parse("https://miniapp.local/es_module_app/../secret.txt"),
                mapping.rootDir,
                mapping.folderName
            )
        )
        assertNull(
            WebAppActivity.resolveVirtualUriToLocalFile(
                Uri.parse("https://miniapp.local/es_module_app/%2e%2e/secret.txt"),
                mapping.rootDir,
                mapping.folderName
            )
        )
        assertTrue(secretOutside.exists())

        // MIME types for ES module assets
        assertEquals("application/javascript", WebAppActivity.resolveMimeTypeForFile("app.js"))
        assertEquals("application/javascript", WebAppActivity.resolveMimeTypeForFile("mod.mjs"))
        assertEquals("text/css", WebAppActivity.resolveMimeTypeForFile("styles.css"))
        assertEquals("application/json", WebAppActivity.resolveMimeTypeForFile("data.json"))
        assertEquals("application/wasm", WebAppActivity.resolveMimeTypeForFile("engine.wasm"))
        assertEquals("image/svg+xml", WebAppActivity.resolveMimeTypeForFile("icon.svg"))

        // Storage identity stays anchored to real local file path (not https://miniapp.local)
        val originalId = MiniAppStorageManager.resolveIdentity(context, realUrl, "ES App").storageId
        val mappedBackRealUrl = "file://${resolvedIndex!!.absolutePath}"
        val mappedId = MiniAppStorageManager.resolveIdentity(context, mappedBackRealUrl, "ES App").storageId
        assertEquals(originalId, mappedId)

        // ES module app auto-enables virtual origin; classic file:// media apps stay on file://
        assertTrue(WebAppActivity.shouldUseVirtualOrigin(context, realUrl, null))

        val classicDir = File(tempRoot, "classic_media_app").apply { mkdirs() }
        val classicIndex = File(classicDir, "index.html").apply {
            writeText("""<!doctype html><video src="file:///sdcard/Music/test.mp3"></video><script>console.log("hi")</script>""")
        }
        val classicUrl = "file://${classicIndex.absolutePath}"
        assertFalse(WebAppActivity.shouldUseVirtualOrigin(context, classicUrl, null))

        val optInManifest = com.example.manifest.MiniAppManifestConfig(virtualOrigin = true)
        assertTrue(WebAppActivity.shouldUseVirtualOrigin(context, classicUrl, optInManifest))
    }

    @Test
    fun `optional miniapp json parses keepAlive and fullscreen flags cleanly`() {
        val appDir = File(tempRoot, "manifest_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val appUrl = "file://${indexFile.absolutePath}"

        // Absent miniapp.json -> null
        assertNull(WebAppActivity.parseOptionalManifestForApp(context, appUrl))

        // Valid miniapp.json (disableToolbar omitted -> null)
        File(appDir, "miniapp.json").writeText(
            """{"keepAlive": true, "fullscreen": true, "landscape": false}"""
        )
        val parsed = WebAppActivity.parseOptionalManifestForApp(context, appUrl)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.keepAlive)
        assertEquals(true, parsed.fullscreen)
        assertEquals(false, parsed.landscape)
        assertNull(parsed.autoPip)
        assertNull(parsed.disableToolbar)

        // Explicit disableToolbar true / false
        File(appDir, "miniapp.json").writeText("""{"disableToolbar": true}""")
        assertEquals(true, WebAppActivity.parseOptionalManifestForApp(context, appUrl)?.disableToolbar)

        File(appDir, "miniapp.json").writeText("""{"disableToolbar": false}""")
        assertEquals(false, WebAppActivity.parseOptionalManifestForApp(context, appUrl)?.disableToolbar)

        // Malformed JSON -> safely returns null without throwing
        File(appDir, "miniapp.json").writeText("{not valid json")
        assertNull(WebAppActivity.parseOptionalManifestForApp(context, appUrl))
    }

    @Test
    fun `miniapp json strips UTF-8 BOM and falls back to sibling manifest outside selected_dir`() {
        val appDir = File(tempRoot, "bom_manifest_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        File(appDir, "miniapp.json").writeText("\uFEFF{\"disableToolbar\": true, \"fullscreen\": true}")
        val bomParsed = WebAppActivity.parseOptionalManifestForApp(context, "file://${indexFile.absolutePath}")
        assertNotNull(bomParsed)
        assertEquals(true, bomParsed!!.disableToolbar)
        assertEquals(true, bomParsed.fullscreen)

        // Non-index.html launched outside selected_dir still picks up sibling miniapp.json
        val externalDir = File(context.cacheDir, "external_tv_app_${System.nanoTime()}").apply { mkdirs() }
        try {
            val customHtml = File(externalDir, "tv_launcher.html").apply { writeText("<html></html>") }
            File(externalDir, "miniapp.json").writeText("""{"disableToolbar": true}""")
            val extParsed = WebAppActivity.parseOptionalManifestForApp(context, "file://${customHtml.absolutePath}")
            assertNotNull(extParsed)
            assertEquals(true, extParsed!!.disableToolbar)
        } finally {
            externalDir.deleteRecursively()
        }
    }

    @Test
    fun `disableToolbar blocks toolbar reveal on back and forces hidden toolbar state`() {
        // With disableToolbar = true, Back must never reveal toolbar even if hideRunnerToolbar = true
        assertFalse(
            WebAppActivity.shouldRevealToolbarOnBack(
                inPipMode = false,
                isToolbarDisabledByManifest = true,
                hideRunnerToolbar = true,
                isToolbarTemporarilyRevealed = false
            )
        )
        // With disableToolbar = false and hideRunnerToolbar = true, Back still reveals toolbar once
        assertTrue(
            WebAppActivity.shouldRevealToolbarOnBack(
                inPipMode = false,
                isToolbarDisabledByManifest = false,
                hideRunnerToolbar = true,
                isToolbarTemporarilyRevealed = false
            )
        )
        assertFalse(
            WebAppActivity.shouldRevealToolbarOnBack(
                inPipMode = false,
                isToolbarDisabledByManifest = false,
                hideRunnerToolbar = true,
                isToolbarTemporarilyRevealed = true
            )
        )

        // Toolbar stays strictly hidden whenever disableToolbar = true, even if revealed flag were set
        assertTrue(
            WebAppActivity.shouldHideToolbar(
                isTrueImmersive = false,
                isToolbarDisabledByManifest = true,
                hideRunnerToolbar = false,
                isToolbarTemporarilyRevealed = true
            )
        )
        assertFalse(
            WebAppActivity.shouldHideToolbar(
                isTrueImmersive = false,
                isToolbarDisabledByManifest = false,
                hideRunnerToolbar = false,
                isToolbarTemporarilyRevealed = false
            )
        )
    }
}
