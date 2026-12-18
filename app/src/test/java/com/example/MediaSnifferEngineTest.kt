package com.example

import com.example.bridge.MiniAppWebScripts
import com.example.sniffer.MediaSnifferEngine
import com.example.sniffer.SniffedMediaCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaSnifferEngineTest {

    @Test
    fun detectsDirectMediaStreamsAndFilesWithFullPayload() {
        val cases = listOf(
            "https://cdn.example.com/videos/movie_1080p.mp4?token=abc" to Pair(SniffedMediaCategory.VIDEO, "video/mp4"),
            "https://stream.example.com/hls/master.m3u8?hd=1" to Pair(SniffedMediaCategory.STREAM, "application/vnd.apple.mpegurl"),
            "https://dash.example.com/live/manifest.mpd" to Pair(SniffedMediaCategory.STREAM, "application/dash+xml"),
            "https://audio.example.com/tracks/song.mp3" to Pair(SniffedMediaCategory.AUDIO, "audio/mpeg"),
            "https://files.example.com/builds/app-release.apk" to Pair(SniffedMediaCategory.FILE, "application/vnd.android.package-archive"),
            "https://files.example.com/archive/bundle.zip" to Pair(SniffedMediaCategory.FILE, "application/zip"),
            "https://cdn.example.com/clip/sample.mkv" to Pair(SniffedMediaCategory.VIDEO, "video/x-matroska")
        )

        for ((url, expected) in cases) {
            val res = MediaSnifferEngine.inspectRequest(
                url = url,
                method = "GET",
                requestHeaders = mapOf("Referer" to "https://site.example.com/watch"),
                isForMainFrame = false,
                pageUrl = "https://site.example.com/watch",
                pageTitle = "Awesome Clip",
                fallbackUserAgent = "TestUA/1.0",
                cookie = "sid=xyz123"
            )
            assertTrue("Expected Detected for $url, got $res", res is MediaSnifferEngine.InspectionResult.Detected)
            val item = (res as MediaSnifferEngine.InspectionResult.Detected).item
            assertEquals(expected.first, item.category)
            assertEquals(expected.second, item.mimeType)

            val json = item.toJson()
            assertEquals(url, json.getString("url"))
            assertEquals(expected.second, json.getString("mimeType"))
            assertEquals("https://site.example.com/watch", json.getString("referer"))
            assertEquals("TestUA/1.0", json.getString("userAgent"))
            assertEquals("sid=xyz123", json.getString("cookie"))
            assertTrue(json.getString("fileName").isNotBlank())
        }
    }

    @Test
    fun filtersStaticAssetsAndHlsSegmentSpam() {
        val ignoredUrls = listOf(
            "https://cdn.example.com/app.js",
            "https://cdn.example.com/style.css",
            "https://cdn.example.com/thumb.webp",
            "https://stream.example.com/hls/seg-0042.ts",
            "https://stream.example.com/dash/chunk_12.m4s"
        )
        for (url in ignoredUrls) {
            val res = MediaSnifferEngine.inspectRequest(
                url = url,
                method = "GET",
                requestHeaders = emptyMap(),
                isForMainFrame = false,
                pageUrl = "https://example.com",
                pageTitle = "Test",
                fallbackUserAgent = "UA",
                cookie = ""
            )
            assertEquals("Expected Ignored for $url", MediaSnifferEngine.InspectionResult.Ignored, res)
        }
    }

    @Test
    fun detectsExtensionlessVideoViaRangeAndResponseHeaders() {
        val rangeRes = MediaSnifferEngine.inspectRequest(
            url = "https://cdn.example.com/stream/981234",
            method = "GET",
            requestHeaders = mapOf("Range" to "bytes=0-"),
            isForMainFrame = false,
            pageUrl = "https://example.com/watch",
            pageTitle = "My Video Title",
            fallbackUserAgent = "UA",
            cookie = "auth=1"
        )
        assertTrue(rangeRes is MediaSnifferEngine.InspectionResult.ProbeCandidate)

        val classified = MediaSnifferEngine.classifyResponseHeaders(
            url = "https://cdn.example.com/stream/981234",
            contentType = "video/mp4; charset=binary",
            contentDisposition = "attachment; filename*=UTF-8''My%20Cool%20Video.mp4",
            contentLength = 15_000_000L,
            referer = "https://example.com/watch",
            userAgent = "UA",
            cookie = "auth=1",
            pageUrl = "https://example.com/watch",
            pageTitle = "My Video Title"
        )
        assertNotNull(classified)
        assertEquals(SniffedMediaCategory.VIDEO, classified!!.category)
        assertEquals("My Cool Video.mp4", classified.fileName)
        assertEquals(15_000_000L, classified.sizeBytes)

        val htmlIgnored = MediaSnifferEngine.classifyResponseHeaders(
            url = "https://cdn.example.com/page",
            contentType = "text/html; charset=utf-8",
            contentDisposition = null,
            contentLength = 4096L,
            referer = "https://example.com",
            userAgent = "UA",
            cookie = "",
            pageUrl = "https://example.com",
            pageTitle = "Home"
        )
        assertNull(htmlIgnored)
    }

    @Test
    fun usesPageTitleForGenericPlaylistNamesAndParsesDownloadListener() {
        val name = MediaSnifferEngine.extractFileName(
            url = "https://stream.example.com/hls/master.m3u8",
            contentDisposition = null,
            mimeType = "application/vnd.apple.mpegurl",
            pageTitle = "Big Buck Bunny 4K"
        )
        assertEquals("Big Buck Bunny 4K.m3u8", name)

        val dl = MediaSnifferEngine.fromDownloadListener(
            url = "https://dl.example.com/get?id=55",
            userAgent = "CustomUA",
            contentDisposition = "attachment; filename=\"installer_v2.apk\"",
            mimeType = "application/vnd.android.package-archive",
            contentLength = 42_000_000L,
            referer = "https://dl.example.com/releases",
            cookie = "token=999",
            pageUrl = "https://dl.example.com/releases",
            pageTitle = "Releases"
        )
        assertEquals("installer_v2.apk", dl.fileName)
        assertEquals(SniffedMediaCategory.FILE, dl.category)
        assertEquals("download_listener", dl.source)

        val sniffScript = MiniAppWebScripts.buildSniffedMediaDispatchScript(dl.toJson().toString())
        val dlScript = MiniAppWebScripts.buildDownloadRequestedDispatchScript(dl.toJson().toString())
        val stateScript = MiniAppWebScripts.buildBrowserStateDispatchScript("{\"visible\":true,\"tabCount\":2}")
        val initScript = MiniAppWebScripts.buildInjectionScript()
        assertTrue(sniffScript.contains("miniapp_sniffed_media"))
        assertTrue(dlScript.contains("miniapp_download_requested"))
        assertTrue(stateScript.contains("miniapp_browser_state"))
        assertTrue(initScript.contains("browserEvalJsAsync"))
    }

    @Test
    fun parsesUserscriptsAndMatchesUrlPatternsAccurately() {
        val scriptsJson = """
            [
                {"id":"adblock","code":"window.__adblock=1;","runAt":"document_start","urlPattern":"*"},
                {"id":"yt_fix","code":"window.__yt=1;","runAt":"document_end","urlPattern":"https://*.youtube.com/watch*"}
            ]
        """.trimIndent()
        val scripts = com.example.sniffer.BrowserUserscript.parseListJson(scriptsJson)
        assertEquals(2, scripts.size)
        assertTrue(scripts[0].isDocumentStart)
        assertTrue(scripts[0].matchesUrl("https://example.com/page"))
        assertTrue(scripts[0].buildGuardedJs().contains("window.__adblock=1;"))

        assertEquals(false, scripts[1].isDocumentStart)
        assertTrue(scripts[1].matchesUrl("https://m.youtube.com/watch?v=123"))
        assertEquals(false, scripts[1].matchesUrl("https://example.com/watch?v=123"))
        assertTrue(scripts[1].buildGuardedJs().contains("window.location.href"))

        val tabOpts = com.example.sniffer.BrowserTabOptions.fromJson(
            """{"activate":false,"userAgent":"CustomBrowser/2.0","textZoom":135,"headers":{"X-Test":"1"}}"""
        )
        assertEquals(false, tabOpts.activate)
        assertEquals("CustomBrowser/2.0", tabOpts.userAgent)
        assertEquals(135, tabOpts.textZoom)
        assertEquals("1", tabOpts.headers["X-Test"])
    }
}
