package com.example

import android.content.Context
import android.support.v4.media.session.PlaybackStateCompat
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppActionPayload
import com.example.bridge.MiniAppWebScripts
import com.example.media.MediaSessionState
import com.example.media.MiniAppMediaService
import com.example.util.NotificationEngine
import com.example.widget.MiniAppWidgetProvider
import com.example.widget.WidgetCanvasEngine
import org.json.JSONArray
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniAppSurfaceUpgradeTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(NotificationEngine.SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences(NotificationEngine.SCHEDULE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `rich notification config parses flags, canvasData, data, and caps actions at 3`() {
        val json = JSONObject().apply {
            put("id", 4242)
            put("tag", "workout_card")
            put("title", "Pushup Tracker")
            put("body", "3 sets done")
            put("silent", true)
            put("ongoing", true)
            put("onlyAlertOnce", true)
            put("accentColor", "#00D2B4")
            put("canvasData", "data:image/png;base64,iVBORw0KGgo=")
            put("data", JSONObject().put("exercise", "pushups"))
            put(
                "actions",
                JSONArray().apply {
                    put(JSONObject().put("id", "add_rep").put("label", "+10").put("mode", "headless"))
                    put(JSONObject().put("id", "log_reps").put("label", "Log").put("replyPlaceholder", "12 reps"))
                    put(JSONObject().put("id", "open_app").put("label", "Open").put("mode", "open"))
                    put(JSONObject().put("id", "ignored_fourth").put("label", "Extra"))
                }
            )
        }.toString()

        val cfg = NotificationEngine.parseRichConfig(json, "/sdcard/Download/MiniApps/gym/index.html", "Gym")
        assertNotNull(cfg)
        cfg!!
        assertEquals(4242, cfg.id)
        assertEquals("workout_card", cfg.tag)
        assertTrue(cfg.silent)
        assertTrue(cfg.ongoing)
        assertFalse(cfg.autoCancel) // defaults to !ongoing when omitted
        assertTrue(cfg.onlyAlertOnce)
        assertEquals("#00D2B4", cfg.accentColor)
        assertEquals(3, cfg.actions.size)
        assertEquals("headless", cfg.actions[0].mode)
        assertEquals("12 reps", cfg.actions[1].replyPlaceholder)
        assertEquals("headless", cfg.actions[1].mode)
        assertEquals("open", cfg.actions[2].mode)
    }

    @Test
    fun `scheduled notification persists, reschedules recurring triggers, and cancels cleanly`() {
        val now = System.currentTimeMillis()
        val configJson = JSONObject().apply {
            put("id", 777)
            put("title", "Daily Hydrate")
            put("body", "Drink water!")
            put("delayMs", 60_000L)
            put("repeatIntervalMs", 86_400_000L)
        }.toString()

        assertTrue(NotificationEngine.scheduleNotification(context, configJson, "/tmp/water/index.html", "Water"))
        val scheduled = NotificationEngine.getScheduledNotifications(context)
        assertEquals(1, scheduled.size)
        assertEquals(777, scheduled[0].id)
        assertEquals(86_400_000L, scheduled[0].repeatIntervalMs)
        assertTrue(scheduled[0].triggerAtMs >= now + 59_000L)

        // Verify recurring rollover advances strictly into the future
        val rolled = NotificationEngine.computeNextFutureTrigger(1_000L, 60_000L, 125_000L)
        assertEquals(181_000L, rolled)

        // Cancel removes persistence cleanly
        assertTrue(NotificationEngine.cancelScheduledNotification(context, 777))
        assertTrue(NotificationEngine.getScheduledNotifications(context).isEmpty())
    }

    @Test
    fun `widget hotspots parse percent strings, 0-100 percent, and 0-1000 normalized coordinates`() {
        val normalizedJson = """
            [
              {"id": "minus", "x": 0, "y": 500, "w": 250, "h": 500, "mode": "headless", "data": {"delta": -1}},
              {"id": "plus", "x": 750, "y": 500, "w": 250, "h": 500, "mode": "headless", "data": {"delta": 1}}
            ]
        """.trimIndent()
        val normHotspots = WidgetCanvasEngine.parseHotspots(normalizedJson)
        assertEquals(2, normHotspots.size)
        assertEquals(0.0f, normHotspots[0].xFrac, 0.001f)
        assertEquals(0.5f, normHotspots[0].yFrac, 0.001f)
        assertEquals(0.25f, normHotspots[0].wFrac, 0.001f)
        assertEquals(0.75f, normHotspots[1].xFrac, 0.001f)

        val percentJson = """
            [
              {"id": "done", "x": "10%", "y": "60%", "w": "40%", "h": "30%", "mode": "open"},
              {"id": "sync", "x": 55, "y": 60, "w": 35, "h": 30, "termuxCommand": "echo hi"}
            ]
        """.trimIndent()
        val pctHotspots = WidgetCanvasEngine.parseHotspots(percentJson)
        assertEquals(2, pctHotspots.size)
        assertEquals(0.10f, pctHotspots[0].xFrac, 0.001f)
        assertEquals(0.60f, pctHotspots[0].yFrac, 0.001f)
        assertEquals("open", pctHotspots[0].mode)
        assertEquals(0.55f, pctHotspots[1].xFrac, 0.001f)
        assertEquals("termux", pctHotspots[1].mode)

        // Verify WidgetConfig parses both `hotspots` and `actions` and builds RemoteViews without crashing
        val widgetCfg = MiniAppWidgetProvider.parseWidgetConfig(
            JSONObject().apply {
                put("title", "Counter")
                put("targetApp", "/tmp/counter/index.html")
                put("actions", JSONArray(normalizedJson))
            }
        )
        assertTrue(widgetCfg.hotspotsJson.contains("minus"))
        val rv = MiniAppWidgetProvider.buildWidgetRemoteViews(context, 12, widgetCfg, 280, 140, false)
        assertNotNull(rv)
    }

    @Test
    fun `action payload roundtrips cleanly and web scripts wire rich Notification and miniapp_action`() {
        val payload = MiniAppActionPayload(
            actionId = "log_reps",
            replyText = "12 reps",
            notificationId = 4242,
            widgetId = -1,
            source = "notification",
            dataJson = """{"exercise":"pushups"}""",
            appPath = "file:///tmp/gym/index.html",
            appTitle = "Gym"
        )
        val restored = MiniAppActionPayload.fromJson(payload.toTransportJsonString())
        assertNotNull(restored)
        assertEquals("log_reps", restored!!.actionId)
        assertEquals("12 reps", restored.replyText)
        assertEquals(4242, restored.notificationId)

        val script = MiniAppWebScripts.buildInjectionScript(
            pendingActionJson = payload.toEventJsonString(),
            isHeadless = true
        )
        assertTrue(script.contains("window.IS_HEADLESS = true"))
        assertTrue(script.contains("showRichNotification"))
        assertTrue(script.contains("window.PENDING_ACTION = parsedAction"))
        assertTrue(script.contains("new CustomEvent('miniapp_action'"))
    }

    @Test
    fun `media session state parses metadata, position, duration, and transport actions`() {
        val raw = JSONObject().apply {
            put("title", "Midnight City")
            put("artist", "M83")
            put("album", "Hurry Up, We're Dreaming")
            put("playbackState", "playing")
            put("position", 42.5)
            put("duration", 244.0)
            put("playbackRate", 1.25)
            put("actions", JSONArray(listOf("play", "pause", "next", "previous", "seek")))
        }.toString()

        val state = MediaSessionState.fromJson(raw, "file:///sdcard/Download/MiniApps/player/index.html", "Player")
        assertNotNull(state)
        state!!
        assertEquals("Midnight City", state.title)
        assertEquals("M83", state.artist)
        assertEquals("Hurry Up, We're Dreaming", state.album)
        assertTrue(state.isPlaying)
        assertEquals(42500L, state.positionMs)
        assertEquals(244000L, state.durationMs)
        assertEquals(1.25f, state.playbackRate, 0.001f)

        val mask = MiniAppMediaService.buildPlaybackActionsMask(state.actions)
        assertTrue((mask and PlaybackStateCompat.ACTION_PLAY) != 0L)
        assertTrue((mask and PlaybackStateCompat.ACTION_PAUSE) != 0L)
        assertTrue((mask and PlaybackStateCompat.ACTION_SKIP_TO_NEXT) != 0L)
        assertTrue((mask and PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS) != 0L)
        assertTrue((mask and PlaybackStateCompat.ACTION_SEEK_TO) != 0L)
    }

    @Test
    fun `live host registry path matcher resolves query params, file prefix, and folder shorthand`() {
        val liveUrl = "file:///sdcard/Download/MiniApps/audio_hub/index.html?track=3"
        assertTrue(LiveMiniAppHostRegistry.matchesAppPath(liveUrl, "/sdcard/Download/MiniApps/audio_hub/index.html"))
        assertTrue(LiveMiniAppHostRegistry.matchesAppPath(liveUrl, "file:///sdcard/Download/MiniApps/audio_hub"))
        assertTrue(LiveMiniAppHostRegistry.matchesAppPath(liveUrl, "audio_hub"))
        assertFalse(LiveMiniAppHostRegistry.matchesAppPath(liveUrl, "/sdcard/Download/MiniApps/notes/index.html"))

        val shim = MiniAppWebScripts.buildMediaSessionEarlyShimScript()
        assertTrue(shim.contains("window.__miniAppDispatchMediaAction"))
        assertTrue(shim.contains("updateMediaSession"))
        val seekScript = MiniAppWebScripts.buildMediaSessionActionScript("seekto", 15500L)
        assertTrue(seekScript.contains("\"seekto\""))
        assertTrue(seekScript.contains("15.5"))
    }
}
