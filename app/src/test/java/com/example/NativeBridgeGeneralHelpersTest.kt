package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.NativeFileManagerBridge
import com.example.bridge.NativeJsBridge
import com.example.bridge.ShizukuBridge
import com.example.storage.MiniAppStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class NativeBridgeGeneralHelpersTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var bridge: NativeJsBridge

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "bridge_helpers_test_${System.nanoTime()}").apply { mkdirs() }
        val appDir = File(tempDir, "helpers_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val appUrl = "file://${indexFile.absolutePath}"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "Bridge Helpers")
        BridgePermissionManager.setDecision(
            context,
            identity.storageId,
            BridgePermissionGroup.FILES,
            BridgePermissionDecision.ALLOW
        )
        bridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            currentAppPathProvider = { appUrl },
            currentAppTitleProvider = { "Bridge Helpers" },
            currentWebViewUrlProvider = { appUrl }
        )
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `writeFileBase64 and readFileBase64 round-trip raw binary bytes`() {
        val rawBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0xFF.toByte(), 0x7F, 0x10)
        val encoded = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        val target = File(tempDir, "nested/sample.bin")

        assertTrue(bridge.writeFileBase64(target.absolutePath, encoded))
        assertTrue(target.exists())
        assertArrayEquals(rawBytes, target.readBytes())
        assertEquals(encoded, bridge.readFileBase64(target.absolutePath))
    }

    @Test
    fun `writeFileBase64 strips data url base64 prefix`() {
        val rawBytes = byteArrayOf(1, 2, 3, 4, 5)
        val dataUrl = "data:image/png;base64," + Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        val target = File(tempDir, "canvas.bin")

        assertTrue(bridge.writeFileBase64(target.absolutePath, dataUrl))
        assertArrayEquals(rawBytes, target.readBytes())
    }

    @Test
    fun `writeFileBase64 rejects blank, invalid base64, and non-base64 data urls`() {
        val target = File(tempDir, "should_not_exist.bin")
        assertFalse(bridge.writeFileBase64(target.absolutePath, ""))
        assertFalse(bridge.writeFileBase64(target.absolutePath, "data:text/plain,hello"))
        assertFalse(bridge.writeFileBase64(target.absolutePath, "data:image/png;base64,"))
        assertFalse(bridge.writeFileBase64(target.absolutePath, "!!!not_base64!!!"))
        assertFalse(target.exists())
        assertEquals("", bridge.readFileBase64(target.absolutePath))
    }

    @Test
    fun `buildOpenFileIntent applies optional packageName cleanly`() {
        val sample = File(tempDir, "doc.txt").apply { writeText("hello") }

        val defaultIntent = NativeFileManagerBridge.buildOpenFileIntent(
            context = context,
            fileOrUriPath = "content://com.example.provider/doc.txt",
            mimeTypeOverride = "text/plain",
            packageName = "  ",
            fileResolver = { sample }
        )
        assertNull(defaultIntent?.`package`)

        val targetedIntent = NativeFileManagerBridge.buildOpenFileIntent(
            context = context,
            fileOrUriPath = "content://com.example.provider/doc.txt",
            mimeTypeOverride = "text/plain",
            packageName = "com.example.viewer",
            fileResolver = { sample }
        )
        assertEquals("com.example.viewer", targetedIntent?.`package`)
    }

    @Test
    fun `openExternalUrl rejects blank and raw file uris`() {
        assertFalse(bridge.openExternalUrl("", null))
        assertFalse(bridge.openExternalUrl("file:///sdcard/test.pdf", null))
        assertTrue(bridge.openExternalUrl("https://example.com", """{"showChooser":true}"""))
    }

    @Test
    fun `shizuku error payload includes consistent keys`() = runBlocking {
        val raw = ShizukuBridge.executeCommand("echo hi")
        val json = JSONObject(raw)
        assertFalse(json.getBoolean("success"))
        assertTrue(json.has("exitCode"))
        assertTrue(json.has("stdout"))
        assertTrue(json.has("stderr"))
        assertTrue(json.has("error"))
        assertFalse(json.getBoolean("timedOut"))
        assertFalse(json.getBoolean("truncated"))
        assertTrue(json.getLong("durationMs") >= 0L)
    }

    @Test
    fun `shizuku filtered rejects invalid regex with metadata`() = runBlocking {
        val raw = ShizukuBridge.executeCommandFiltered("echo hi", "[unclosed", 100, 5000L)
        val json = JSONObject(raw)
        assertFalse(json.getBoolean("success"))
        assertEquals(-1, json.getInt("exitCode"))
        assertFalse(json.getBoolean("timedOut"))
        assertFalse(json.getBoolean("truncated"))
        assertEquals(0L, json.getLong("matchedLines"))
        assertEquals(0L, json.getLong("totalLines"))
        assertTrue(json.getString("error").contains("Invalid regex"))
    }

    @Test
    fun `TailFilterCollector filters regex and enforces line and char caps keeping newest`() {
        val collector = ShizukuBridge.TailFilterCollector(
            pattern = java.util.regex.Pattern.compile("MATCH"),
            maxLines = 3,
            maxChars = 100
        )
        collector.consumeLine("ignore 1")
        collector.consumeLine("MATCH 1")
        collector.consumeLine("MATCH 2")
        collector.consumeLine("ignore 2")
        collector.consumeLine("MATCH 3")
        collector.consumeLine("MATCH 4")

        assertEquals(6L, collector.totalCount())
        assertEquals(4L, collector.matchedCount())
        assertTrue(collector.isTruncated())
        assertEquals("MATCH 2\nMATCH 3\nMATCH 4", collector.snapshot())

        val charCapped = ShizukuBridge.TailFilterCollector(
            pattern = null,
            maxLines = 10,
            maxChars = 14
        )
        charCapped.consumeLine("aaaaaa")
        charCapped.consumeLine("bbbbbb")
        charCapped.consumeLine("cccccc")
        assertTrue(charCapped.isTruncated())
        assertEquals("bbbbbb\ncccccc", charCapped.snapshot())
    }

    @Test
    fun `runProcessWithCollectors handles streaming filter and timeout cleanly`() = runBlocking {
        val normalProc = ProcessBuilder(
            "sh", "-c", "printf 'skip\\nkeep-1\\nkeep-2\\nskip\\nkeep-3\\n'"
        ).start()
        val normalRaw = ShizukuBridge.runProcessWithCollectors(
            proc = normalProc,
            stdoutCollector = ShizukuBridge.TailFilterCollector(
                pattern = java.util.regex.Pattern.compile("keep-"),
                maxLines = 2,
                maxChars = 1024
            ),
            stderrCollector = ShizukuBridge.BoundedHeadCollector(),
            timeoutMs = 5_000L,
            includeFilterCounts = true
        )
        val normalJson = JSONObject(normalRaw)
        assertTrue(normalJson.getBoolean("success"))
        assertEquals(0, normalJson.getInt("exitCode"))
        assertFalse(normalJson.getBoolean("timedOut"))
        assertTrue(normalJson.getBoolean("truncated"))
        assertEquals(5L, normalJson.getLong("totalLines"))
        assertEquals(3L, normalJson.getLong("matchedLines"))
        assertEquals("keep-2\nkeep-3", normalJson.getString("stdout"))

        val slowProc = ProcessBuilder(
            "sh", "-c", "echo partial-line; sleep 5"
        ).start()
        val timeoutRaw = ShizukuBridge.runProcessWithCollectors(
            proc = slowProc,
            stdoutCollector = ShizukuBridge.BoundedHeadCollector(),
            stderrCollector = ShizukuBridge.BoundedHeadCollector(),
            timeoutMs = 300L,
            includeFilterCounts = false
        )
        val timeoutJson = JSONObject(timeoutRaw)
        assertFalse(timeoutJson.getBoolean("success"))
        assertEquals(-1, timeoutJson.getInt("exitCode"))
        assertTrue(timeoutJson.getBoolean("timedOut"))
        assertTrue(timeoutJson.getString("stdout").contains("partial-line"))
        assertTrue(timeoutJson.getString("error").contains("timed out"))
    }
}
