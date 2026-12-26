package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Rational
import androidx.test.core.app.ApplicationProvider
import com.example.runner.LocalWebResponseBuilder
import com.example.runner.RunnerLaunchHelper
import com.example.runner.VirtualOriginHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RunnerHelpersTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("runner_helpers_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `local file response serves full 200 and accurate 206 byte ranges and 416 errors`() {
        val dataFile = File(tempDir, "sample.bin").apply {
            writeBytes("0123456789".toByteArray(Charsets.UTF_8))
        }
        val url = "file://${dataFile.absolutePath}"

        // Full 200 response
        val full = LocalWebResponseBuilder.buildLocalFileResponse(context, dataFile, url, "Test", null)
        assertNotNull(full)
        assertEquals(200, full!!.statusCode)
        assertEquals("bytes", full.responseHeaders["Accept-Ranges"])
        assertEquals("10", full.responseHeaders["Content-Length"])
        assertEquals("0123456789", full.data.use { it.readBytes().toString(Charsets.UTF_8) })

        // Explicit slice 2..5
        val slice = LocalWebResponseBuilder.buildLocalFileResponse(context, dataFile, url, "Test", "bytes=2-5")
        assertNotNull(slice)
        assertEquals(206, slice!!.statusCode)
        assertEquals("bytes 2-5/10", slice.responseHeaders["Content-Range"])
        assertEquals("4", slice.responseHeaders["Content-Length"])
        assertEquals("2345", slice.data.use { it.readBytes().toString(Charsets.UTF_8) })

        // Suffix range -4
        val suffix = LocalWebResponseBuilder.buildLocalFileResponse(context, dataFile, url, "Test", "bytes=-4")
        assertNotNull(suffix)
        assertEquals(206, suffix!!.statusCode)
        assertEquals("bytes 6-9/10", suffix.responseHeaders["Content-Range"])
        assertEquals("6789", suffix.data.use { it.readBytes().toString(Charsets.UTF_8) })

        // Open-ended range 7-
        val openEnd = LocalWebResponseBuilder.buildLocalFileResponse(context, dataFile, url, "Test", "bytes=7-")
        assertNotNull(openEnd)
        assertEquals(206, openEnd!!.statusCode)
        assertEquals("789", openEnd.data.use { it.readBytes().toString(Charsets.UTF_8) })

        // Out-of-bounds range -> 416
        val invalid = LocalWebResponseBuilder.buildLocalFileResponse(context, dataFile, url, "Test", "bytes=99-120")
        assertNotNull(invalid)
        assertEquals(416, invalid!!.statusCode)
        assertEquals("bytes */10", invalid.responseHeaders["Content-Range"])
    }

    @Test
    fun `youtube embed response validates video id and builds nocookie iframe`() {
        val validUri = Uri.parse("https://appassets.androidplatform.net/__embed__/youtube?v=dQw4w9WgXcQ&autoplay=1&start=15")
        val okResp = LocalWebResponseBuilder.buildYouTubeEmbedResponse(validUri)
        assertEquals(200, okResp.statusCode)
        val html = okResp.data.use { it.readBytes().toString(Charsets.UTF_8) }
        assertTrue(html.contains("www.youtube-nocookie.com/embed/dQw4w9WgXcQ"))
        assertTrue(html.contains("autoplay=1"))
        assertTrue(html.contains("start=15"))

        val badUri = Uri.parse("https://appassets.androidplatform.net/__embed__/youtube?v=bad")
        val badResp = LocalWebResponseBuilder.buildYouTubeEmbedResponse(badUri)
        assertEquals(400, badResp.statusCode)
    }

    @Test
    fun `pip aspect ratio clamping handles extreme and invalid dimensions`() {
        assertEquals(Rational(42, 100), RunnerLaunchHelper.clampPipAspectRatio(1, 5))
        assertEquals(Rational(238, 100), RunnerLaunchHelper.clampPipAspectRatio(5, 1))
        assertEquals(Rational(16, 9), RunnerLaunchHelper.clampPipAspectRatio(16, 9))
        assertEquals(Rational(16, 9), RunnerLaunchHelper.clampPipAspectRatio(0, -4))
    }

    @Test
    fun `extractLaunchTarget reads extras and preserves query parameters cleanly`() {
        val appDir = File(tempDir, "my_app").apply { mkdirs() }
        val index = File(appDir, "index.html").apply { writeText("<html></html>") }
        val intent = Intent().apply {
            putExtra(WebAppActivity.EXTRA_APP_PATH, index.absolutePath)
            putExtra(WebAppActivity.EXTRA_APP_TITLE, "My App")
            putExtra(WebAppActivity.EXTRA_SHARED_TEXT, "hello world")
            putExtra(WebAppActivity.EXTRA_SHARED_SUBJECT, "greeting")
            putExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON, """{"actionId":"open"}""")
        }

        val target = RunnerLaunchHelper.extractLaunchTarget(
            context = context,
            intent = intent,
            existingSharedText = "",
            existingSharedSubject = "",
            existingPendingActionJson = "",
            existingHasPendingAction = false
        )
        assertEquals("My App", target.title)
        assertEquals("hello world", target.sharedText)
        assertEquals("greeting", target.sharedSubject)
        assertTrue(target.hasPendingAction)
        assertEquals("""{"actionId":"open"}""", target.pendingActionJson)
        assertTrue(target.appPath.contains("sharedText="))
    }

    @Test
    fun `toRealAppUrl maps virtual origin URLs back to disk and blocks traversal`() {
        val appDir = File(tempDir, "demo_app").apply { mkdirs() }
        val sub = File(appDir, "js").apply { mkdirs() }
        val modFile = File(sub, "entry.js").apply { writeText("export {};") }
        val fallback = "file://${File(appDir, "index.html").absolutePath}"
        val mapping = VirtualOriginHelper.VirtualOriginMapping(
            rootDir = appDir,
            folderName = "demo_app",
            virtualUrl = "https://miniapp.local/demo_app/index.html"
        )

        val mapped = VirtualOriginHelper.toRealAppUrl(
            "https://miniapp.local/demo_app/js/entry.js?v=2#init",
            fallback,
            mapping
        )
        assertEquals("file://${modFile.canonicalFile.absolutePath}?v=2#init", mapped)

        val blocked = VirtualOriginHelper.toRealAppUrl(
            "https://miniapp.local/demo_app/../outside.js",
            fallback,
            mapping
        )
        assertEquals(fallback, blocked)
    }
}
