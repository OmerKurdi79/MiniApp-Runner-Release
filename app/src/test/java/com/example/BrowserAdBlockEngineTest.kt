package com.example

import android.content.Context
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.MiniAppWebScripts
import com.example.sniffer.BrowserAdBlockEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserAdBlockEngineTest {

    @Test
    fun parsesHostFormatsAndIgnoresCommentsOrCosmeticRules() {
        val rawLines = sequenceOf(
            "",
            "   ",
            "# full line comment",
            "! adblock comment",
            "0.0.0.0   PopAds.NET # inline comment",
            "127.0.0.1\tDoubleClick.net",
            "||adsterra.com^",
            "||propellerads.com^\$third-party",
            "@@||allowed.example.com^",
            "example.com##.ad-banner",
            "example.com/ads/banner.js",
            "highperformanceformat.com"
        )

        val parsed = BrowserAdBlockEngine.parseHostList(rawLines)
        assertEquals(
            setOf(
                "popads.net",
                "doubleclick.net",
                "adsterra.com",
                "propellerads.com",
                "highperformanceformat.com"
            ),
            parsed
        )
        assertNull(BrowserAdBlockEngine.parseHostLine("localhost"))
        assertNull(BrowserAdBlockEngine.parseHostLine("0.0.0.0 0.0.0.0"))
    }

    @Test
    fun matchesExactAndSubdomainsWithoutFalsePositives() {
        val engine = BrowserAdBlockEngine(
            bundledHostsOverride = setOf("doubleclick.net", "popads.net", "adsterra.com")
        )

        assertTrue(engine.shouldBlockHost("popads.net"))
        assertTrue(engine.shouldBlockHost("cdn.popads.net"))
        assertTrue(engine.shouldBlockHost("a.b.c.doubleclick.net"))
        assertTrue(engine.shouldBlock("https://ads.adsterra.com/script.js", "https://movies.example.org/watch", false))

        assertFalse(engine.shouldBlockHost("notpopads.net"))
        assertFalse(engine.shouldBlockHost("mydoubleclick.net"))
        assertFalse(engine.shouldBlockHost("movies.example.org"))
        assertFalse(engine.shouldBlockHost("net"))
    }

    @Test
    fun neverBlocksDirectMediaStreamsOrNormalMainFrameNavigation() {
        val engine = BrowserAdBlockEngine(
            bundledHostsOverride = setOf("popads.net", "doubleclick.net", "adcdn.example.com")
        )

        val mediaUrls = listOf(
            "https://adcdn.example.com/hls/master.m3u8?token=123",
            "https://adcdn.example.com/dash/stream.mpd",
            "https://adcdn.example.com/video/clip.mp4",
            "https://adcdn.example.com/video/movie.mkv",
            "https://adcdn.example.com/video/clip.webm",
            "https://adcdn.example.com/hls/seg01.ts",
            "https://adcdn.example.com/audio/track.aac",
            "https://adcdn.example.com/audio/song.mp3",
            "https://adcdn.example.com/subs/en.srt",
            "https://adcdn.example.com/subs/en.vtt"
        )
        for (url in mediaUrls) {
            assertFalse(
                "Direct media URL must not be blocked: $url",
                engine.shouldBlock(url, pageUrl = "https://site.example.org/watch", isForMainFrame = false)
            )
            assertFalse(
                "Direct media redirect must not be blocked: $url",
                engine.shouldBlockNavigationRedirect(url, pageUrl = "https://site.example.org/watch")
            )
        }

        // Normal main-frame navigation is never blocked
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://7movies.mn/movie/123",
                pageUrl = "https://7movies.fyi/",
                isForMainFrame = true
            )
        )
        // Direct user entry to a bundled host with blank pageUrl is not blocked unless in customBlockHosts
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://popads.net/",
                pageUrl = "",
                isForMainFrame = true
            )
        )
        // Cross-site main-frame popup redirect from an active page IS blocked
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://go.popads.net/click?id=99",
                pageUrl = "https://7movies.mn/watch",
                isForMainFrame = true
            )
        )
        // Explicit customBlockHosts blocks even direct main-frame navigation
        engine.updateConfig("""{"customBlockHosts":["evil-redirect.xyz"]}""")
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://evil-redirect.xyz/landing",
                pageUrl = "",
                isForMainFrame = true
            )
        )
    }

    @Test
    fun respectsPerSiteAllowlistAndCustomAllowBlockOverrides() {
        val engine = BrowserAdBlockEngine(
            bundledHostsOverride = setOf("doubleclick.net", "popads.net")
        )

        assertTrue(
            engine.updateConfig(
                """
                {
                  "adBlockEnabled": true,
                  "allowlistHosts": ["anti-adblock.example.org"],
                  "customBlockHosts": ["sneaky-ad.io"],
                  "customAllowHosts": ["safe.doubleclick.net"]
                }
                """.trimIndent()
            )
        )

        assertTrue(engine.isPageAllowlistedForAds("https://m.anti-adblock.example.org/watch"))
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://ads.popads.net/pop.js",
                pageUrl = "https://m.anti-adblock.example.org/watch",
                isForMainFrame = false
            )
        )
        assertFalse(
            engine.shouldBlockNavigationRedirect(
                targetUrl = "https://popads.net/go",
                pageUrl = "https://anti-adblock.example.org/watch"
            )
        )

        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://js.sneaky-ad.io/loader.js",
                pageUrl = "https://regular-site.example.org/",
                isForMainFrame = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://safe.doubleclick.net/pixel.js",
                pageUrl = "https://regular-site.example.org/",
                isForMainFrame = false
            )
        )
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://other.doubleclick.net/ad.js",
                pageUrl = "https://regular-site.example.org/",
                isForMainFrame = false
            )
        )

        engine.adBlockEnabled = false
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://popads.net/ad.js",
                pageUrl = "https://regular-site.example.org/",
                isForMainFrame = false
            )
        )
    }

    @Test
    fun smartPopupDetectionAllowsCleanUserTappedAnchorsAndBlocksHijacks() {
        val engine = BrowserAdBlockEngine(bundledHostsOverride = setOf("popads.net", "tayraoughted.com"))

        // 1. Legitimate user-tapped <a href="https://7movies.mn/" target="_blank"> MUST be allowed!
        assertFalse(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.fyi/",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "https://7movies.mn/"
            )
        )
        assertFalse(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.fyi/",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                hitUrl = "https://7movies.mn/watch/101"
            )
        )

        // 2. Non-anchor gesture hijack (invisible overlay div / video click / image) MUST be blocked!
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/watch/101",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitUrl = ""
            )
        )
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/watch/101",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.IMAGE_TYPE,
                hitUrl = "https://7movies.mn/poster.jpg"
            )
        )
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/watch/101",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "javascript:void(0)"
            )
        )

        // 3. Non-user-gesture popup MUST always be blocked even with anchor hit
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.fyi/",
                isUserGesture = false,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "https://7movies.mn/"
            )
        )

        // 4. Anchor pointing to an ad host or rotating popunder path MUST be blocked!
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "https://go.popads.net/click?id=1"
            )
        )
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "https://random-rotator.xyz/r0123456789ab/154553"
            )
        )

        // 5. Optional strictAllPopups mode blocks even clean user-tapped anchors unless allowlisted
        engine.updateConfig("""{"strictAllPopups":true}""")
        assertTrue(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.fyi/",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                hitUrl = "https://7movies.mn/"
            )
        )

        // 6. Popup allowlist & general site allowlist override both smart and strict popup blocking
        engine.updateConfig("""{"popupAllowlistHosts":["oauth.example.org"]}""")
        assertFalse(
            engine.shouldBlockPopup(
                pageUrl = "https://login.oauth.example.org/auth",
                isUserGesture = true,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitUrl = null
            )
        )
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://popads.net/a.js",
                pageUrl = "https://oauth.example.org/auth",
                isForMainFrame = false
            )
        )

        engine.popupBlockEnabled = false
        assertFalse(
            engine.shouldBlockPopup(
                pageUrl = "https://7movies.mn/",
                isUserGesture = false,
                hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
                hitUrl = null
            )
        )
    }

    @Test
    fun blocksRotatingPopunderPathPatternsAndCustomPatternsWithoutBreakingMedia() {
        val engine = BrowserAdBlockEngine(bundledHostsOverride = emptySet())

        // ProfitOn / AdMaven rotating hex/zone script loader & redirect
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://unknown-rotating-domain.xyz/r4a9f0c2e81b3/154553",
                pageUrl = "https://7movies.mn/watch",
                isForMainFrame = false
            )
        )
        assertTrue(
            engine.shouldBlockNavigationRedirect(
                targetUrl = "https://unknown-rotating-domain.xyz/r4a9f0c2e81b3/154553?sub=1",
                pageUrl = "https://7movies.mn/watch"
            )
        )

        // /api/rt subresource popunder loader
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://cdn-unknown.xyz/api/rt?z=154553",
                pageUrl = "https://7movies.mn/watch",
                isForMainFrame = false
            )
        )
        // Normal paths must NOT false-positive
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://7movies.mn/api/movies/popular",
                pageUrl = "https://7movies.mn/",
                isForMainFrame = false
            )
        )
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://7movies.mn/r123/45",
                pageUrl = "https://7movies.mn/",
                isForMainFrame = false
            )
        )

        // Custom substring & regex patterns from configJson
        engine.updateConfig("""{"customBlockPatterns":["/popunder_loader","/^https?:\\/\\/[^/]+\\/zone\\d+\\.js/"]}""")
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://cdn.random.org/js/popunder_loader_v2.js",
                pageUrl = "https://7movies.mn/",
                isForMainFrame = false
            )
        )
        assertTrue(
            engine.shouldBlock(
                requestUrl = "https://cdn.random.org/zone991.js",
                pageUrl = "https://7movies.mn/",
                isForMainFrame = false
            )
        )
        // Direct media files remain exempt even if matching custom pattern
        assertFalse(
            engine.shouldBlock(
                requestUrl = "https://cdn.random.org/popunder_loader/video.m3u8",
                pageUrl = "https://7movies.mn/",
                isForMainFrame = false
            )
        )
    }

    @Test
    fun mergesExternalFilterFilesAndPersistedListsIntoO1LookupSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val extraFile = File(context.cacheDir, "test_custom_hosts.txt").apply {
            writeText(
                """
                # Extra filter list
                0.0.0.0 stevenblack-blocked.test
                ||hagezi-popunder.test^
                127.0.0.1 oisd-tracker.test
                """.trimIndent(),
                Charsets.UTF_8
            )
        }

        try {
            val loadedExtra = BrowserAdBlockEngine.loadFilterFilesSync(context, listOf(extraFile.absolutePath))
            assertEquals(3, loadedExtra.size)

            val engine = BrowserAdBlockEngine(bundledHostsOverride = setOf("popads.net"))
            engine.setExtraFilterHosts(loadedExtra)

            assertTrue(engine.shouldBlockHost("popads.net"))
            assertTrue(engine.shouldBlockHost("sub.stevenblack-blocked.test"))
            assertTrue(engine.shouldBlockHost("cdn.hagezi-popunder.test"))
            assertTrue(engine.shouldBlockHost("oisd-tracker.test"))
            assertFalse(engine.shouldBlockHost("clean-site.test"))

            // Also verify persisted filesDir/adblock_lists/ auto-reload merges with bundled hosts
            val persistedDir = BrowserAdBlockEngine.getCachedListsDir(context)
            val persistedFile = File(persistedDir, "list_unit_test.txt").apply {
                writeText("||persisted-remote-ad.test^\n", Charsets.UTF_8)
            }
            try {
                BrowserAdBlockEngine.loadBundledHostsSync(context)
                val persisted = BrowserAdBlockEngine.reloadPersistedFilterListsSync(context)
                assertTrue(persisted.contains("persisted-remote-ad.test"))

                val prodEngine = BrowserAdBlockEngine()
                assertTrue(prodEngine.shouldBlockHost("sub.persisted-remote-ad.test"))
                assertTrue(prodEngine.shouldBlockHost("tayraoughted.com"))
                assertTrue(prodEngine.shouldBlockHost("fayumicvimpa.com"))
            } finally {
                persistedFile.delete()
                BrowserAdBlockEngine.reloadPersistedFilterListsSync(context)
            }
        } finally {
            extraFile.delete()
        }
    }

    @Test
    fun loadsBundledAssetsAndExposesBridgeHelpers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bundled = BrowserAdBlockEngine.loadBundledHostsSync(context)
        assertTrue("Expected bundled adblock_hosts.txt to contain hosts", bundled.size >= 50)
        assertTrue(bundled.contains("doubleclick.net"))
        assertTrue(bundled.contains("popads.net"))
        assertTrue(bundled.contains("adsterra.com"))
        assertTrue(bundled.contains("highperformanceformat.com"))
        assertTrue(bundled.contains("monetag.com"))
        assertTrue(bundled.contains("tayraoughted.com"))
        assertTrue(bundled.contains("fayumicvimpa.com"))

        val popupScript = MiniAppWebScripts.buildPopupBlockedDispatchScript(
            """{"tabId":"tab_1","pageUrl":"https://7movies.mn","blockedPopupsCount":2}"""
        )
        assertTrue(popupScript.contains("miniapp_popup_blocked"))
        assertTrue(popupScript.contains("LAST_POPUP_BLOCKED"))

        val initScript = MiniAppWebScripts.buildInjectionScript()
        assertTrue(initScript.contains("browserSetAdBlockConfigEx"))
        assertTrue(initScript.contains("browserSetAdBlockFilterFilesEx"))
        assertTrue(initScript.contains("browserUpdateAdBlockListsAsync"))
    }
}
