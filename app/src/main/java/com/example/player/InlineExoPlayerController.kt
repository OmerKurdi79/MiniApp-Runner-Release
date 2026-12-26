package com.example.player

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.media.MiniAppMediaService
import com.example.torrent.TorrServerManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated controller for the inline/underlay Media3 ExoPlayer hosted directly behind
 * the MiniApp WebView in [com.example.WebAppActivity].
 *
 * Features:
 * - TextureView underlay with translation-based embedded slot sync & negative-edge clipping.
 * - NextLib FFmpeg software audio fallback (EAC3/AC3/DTS/TrueHD).
 * - Universal Media3 PCM [InlineAudioDspProcessor] (EQ, compressor, soft limiter) unaffected by
 *   Android audio offload or OEM audio HAL quirks.
 * - Persistent Media3 SimpleCache ([VideoOfflineCacheManager]) + targeted minute/MB range
 *   pre-buffering for true offline playback with Wi-Fi completely OFF.
 */
@OptIn(UnstableApi::class)
class InlineExoPlayerController(
    private val activity: Activity,
    private val underlayContainerProvider: () -> FrameLayout?,
    private val hostWebViewProvider: () -> WebView?,
    private val onActiveStateChanged: (active: Boolean) -> Unit,
    private val ownerStorageIdProvider: () -> String = { "" },
    private val ownerTitleProvider: () -> String = { "" },
    private val ownerAppPathProvider: () -> String = { "" }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prebufferExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "InlineExoPrebuffer").apply { isDaemon = true }
    }
    private val cacheStatsExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "InlineExoCacheStats").apply { isDaemon = true }
    }
    private val activePrebufferCancelRef = AtomicReference<AtomicBoolean?>(null)
    private val commandSeq = AtomicLong(0L)
    @Volatile private var isDestroyedFlag: Boolean = false
    private val audioDspProcessor = InlineAudioDspProcessor()

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var lastAppliedBoundsW: Int = -1
    private var lastAppliedBoundsH: Int = -1
    private var lastAppliedFullscreenBounds: Boolean = true
    private var pendingStartSeekMs: Long = 0L
    private var recoveryAttempts: Int = 0
    private var recoveryBypassCache: Boolean = false
    private var pendingRecoveryRunnable: Runnable? = null

    @Volatile private var activeSessionId: Long = 0L
    @Volatile private var isHostVisible: Boolean = true
    @Volatile private var currentAudioPreset: String = "off"
    @Volatile private var currentAudioDspJson: String? = null
    @Volatile private var isActiveFlag: Boolean = false
    @Volatile private var currentUrl: String = ""
    @Volatile private var currentTitle: String = ""
    @Volatile private var currentCacheKey: String = ""
    @Volatile private var currentOfflineMode: Boolean = false
    @Volatile private var currentCacheEnabled: Boolean = true
    @Volatile private var currentLoop: Boolean = false
    @Volatile private var currentAutoPlay: Boolean = true
    @Volatile private var currentHeaders: Map<String, String> = emptyMap()
    @Volatile private var currentSubtitleUrl: String? = null
    @Volatile private var currentSubtitleLang: String = "und"
    private var appliedSubtitleUrl: String? = null
    private var appliedSubtitleLang: String = "und"
    @Volatile private var currentResizeModeName: String = "fit"
    @Volatile private var currentSpeed: Float = 1.0f
    @Volatile private var currentVolume: Float = 1.0f
    @Volatile private var isMuted: Boolean = false
    @Volatile private var savedVolumeBeforeMute: Float = 1.0f
    @Volatile private var lastVideoWidth: Int = 0
    @Volatile private var lastVideoHeight: Int = 0
    @Volatile private var lastPositionMs: Long = 0L
    @Volatile private var lastDurationMs: Long = 0L
    @Volatile private var lastBufferedMs: Long = 0L
    @Volatile private var lastCachedBytes: Long = 0L
    @Volatile private var lastCacheBytesRefreshMs: Long = 0L
    @Volatile private var lastIsPlaying: Boolean = false
    @Volatile private var lastStateName: String = "idle"
    @Volatile private var lastTracksJson: String = """{"audio":[],"subtitles":[]}"""

    private val timeUpdateRunnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!isActiveFlag || !isHostVisible) return
            syncSnapshotFromPlayer(p)
            // Stop periodic IPC polling when playback is paused/ended/idle; event listeners report transitions.
            if (!lastIsPlaying && lastStateName != "buffering") return
            maybeRefreshCachedBytesAsync()
            emitEvent("timeupdate")
            mainHandler.postDelayed(this, TIME_UPDATE_INTERVAL_MS)
        }
    }

    fun isActive(): Boolean = isActiveFlag

    fun isPlayingNow(): Boolean = isActiveFlag && lastIsPlaying

    fun start(rawUrl: String, optionsJson: String?): Boolean {
        val opts = parseOptions(optionsJson)
        val explicitCacheKey = opts?.optString("cacheKey", "")?.trim().orEmpty()
        var cleanUrl = rawUrl.trim()

        // Allow starting directly from an offline cacheKey even if url is blank!
        if (cleanUrl.isEmpty() && explicitCacheKey.isNotEmpty()) {
            val info = runCatching {
                JSONObject(VideoOfflineCacheManager.getCacheInfoJson(activity, explicitCacheKey))
            }.getOrNull()
            cleanUrl = info?.optString("url", "").orEmpty().ifBlank { "https://offline.local/$explicitCacheKey" }
        }
        if (cleanUrl.isEmpty()) return false

        val cacheKey = VideoOfflineCacheManager.resolveCacheKey(explicitCacheKey, cleanUrl)
        val cacheEnabled = opts?.optBoolean("cacheEnabled", true) ?: true
        val requestedOfflineOnly = opts?.optBoolean("offlineOnly", false) ?: false

        val isHttp = cleanUrl.startsWith("http://", ignoreCase = true) ||
            cleanUrl.startsWith("https://", ignoreCase = true)
        val isLocalhost = cleanUrl.startsWith("http://127.0.0.1", ignoreCase = true) ||
            cleanUrl.startsWith("http://localhost", ignoreCase = true)

        val hasOfflineCache = VideoOfflineCacheManager.hasCachedData(activity, cacheKey)
        // Automatically switch to pure disk cache playback when Wi-Fi is OFF and cached bytes exist,
        // avoiding TorrServer peer-wait stalls or socket timeouts completely!
        val effectiveOfflineOnly = when {
            requestedOfflineOnly -> true
            !isHttp -> false
            hasOfflineCache && !VideoOfflineCacheManager.isNetworkConnected(activity) -> true
            hasOfflineCache && isLocalhost && !TorrServerManager.isServerRespondingFast() -> true
            else -> false
        }

        val headers = parseHeaders(opts?.optJSONObject("headers")).toMutableMap()
        if (isHttp && headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(cleanUrl) }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                headers["Cookie"] = cookie
            }
        }

        val title = opts?.optString("title", "")?.trim().orEmpty()
        val subtitleUrl = opts?.optString("subtitleUrl", "")
            ?.ifBlank { opts.optString("subtitle", "") }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val subtitleLang = opts?.optString("subtitleLanguage", "und")?.ifBlank { "und" } ?: "und"
        val startPosMs = when {
            opts == null -> 0L
            opts.has("startPositionMs") -> opts.optLong("startPositionMs", 0L)
            opts.has("startPositionSec") -> (opts.optDouble("startPositionSec", 0.0) * 1000.0).toLong()
            opts.has("positionMs") -> opts.optLong("positionMs", 0L)
            else -> 0L
        }.coerceAtLeast(0L)

        val autoPlay = opts?.optBoolean("autoPlay", true) ?: true
        val loop = opts?.optBoolean("loop", opts.optBoolean("repeat", false)) ?: false
        val speed = (opts?.optDouble("speed", 1.0)?.toFloat() ?: 1.0f).coerceIn(0.25f, 4.0f)
        val volume = (opts?.optDouble("volume", 1.0)?.toFloat() ?: 1.0f).coerceIn(0.0f, 1.0f)
        val muted = opts?.optBoolean("muted", false) ?: false
        val resizeMode = opts?.optString("resizeMode", "fit")?.lowercase(Locale.US)?.ifBlank { "fit" } ?: "fit"
        val subtitleBottomPad = opts?.optDouble("subtitleBottomPadding", -1.0)?.toFloat() ?: -1f

        val forceFullscreenBounds = opts?.optBoolean("fullscreen", false) ?: false
        val hasBounds = !forceFullscreenBounds && opts != null &&
            (opts.has("width") || opts.has("height") || opts.has("x") || opts.has("y")) &&
            opts.optDouble("width", 0.0) > 0.0 &&
            opts.optDouble("height", 0.0) > 0.0
        val xDp = opts?.optDouble("x", 0.0) ?: 0.0
        val yDp = opts?.optDouble("y", 0.0) ?: 0.0
        val wDp = opts?.optDouble("width", 0.0) ?: 0.0
        val hDp = opts?.optDouble("height", 0.0) ?: 0.0

        val seq = commandSeq.incrementAndGet()
        mainHandler.post {
            if (seq != commandSeq.get()) return@post
            if (activity.isFinishing || activity.isDestroyed) return@post
            val container = underlayContainerProvider() ?: return@post

            releasePlayerInternal(resetUi = false)
            activeSessionId = seq

            currentUrl = cleanUrl
            currentTitle = title
            currentCacheKey = cacheKey
            currentOfflineMode = effectiveOfflineOnly
            currentCacheEnabled = (cacheEnabled || effectiveOfflineOnly) && isHttp
            currentLoop = loop
            currentAutoPlay = autoPlay
            currentHeaders = headers
            currentSubtitleUrl = subtitleUrl
            currentSubtitleLang = subtitleLang
            appliedSubtitleUrl = subtitleUrl
            appliedSubtitleLang = subtitleLang
            currentResizeModeName = resizeMode
            currentSpeed = speed
            currentVolume = volume
            savedVolumeBeforeMute = if (volume > 0f) volume else 1f
            isMuted = muted
            pendingStartSeekMs = startPosMs
            recoveryAttempts = 0
            recoveryBypassCache = false
            lastPositionMs = startPosMs
            lastDurationMs = 0L
            lastBufferedMs = 0L
            lastVideoWidth = 0
            lastVideoHeight = 0
            lastStateName = "buffering"

            val pv = ensurePlayerView(container)
            applyResizeModeInternal(pv, resizeMode)
            applyBoundsInternal(
                pv,
                if (hasBounds) xDp else 0.0,
                if (hasBounds) yDp else 0.0,
                if (hasBounds) wDp else 0.0,
                if (hasBounds) hDp else 0.0
            )
            if (subtitleBottomPad in 0.0f..0.5f) {
                pv.subtitleView?.setBottomPaddingFraction(subtitleBottomPad)
            }

            val useCache = currentCacheEnabled
            val exo = buildExoPlayer(headers, cacheEnabled = useCache, offlineOnly = effectiveOfflineOnly)
            exo.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            exo.playbackParameters = PlaybackParameters(speed)
            exo.volume = if (muted) 0f else volume

            val mediaItem = buildMediaItem(cleanUrl, subtitleUrl, subtitleLang, if (useCache) cacheKey else null)
            exo.setMediaItem(mediaItem)
            // Ready-Then-Seek: prepare at 0 first so progressive MKV/TorrServer headers & cues parse cleanly;
            // pendingStartSeekMs is applied automatically once playbackState reaches STATE_READY.
            exo.playWhenReady = autoPlay
            exo.addListener(playerListener)
            exo.prepare()

            if (useCache) {
                VideoOfflineCacheManager.touchManifest(
                    context = activity,
                    cacheKey = cacheKey,
                    url = cleanUrl,
                    title = title,
                    ownerStorageId = ownerStorageIdProvider(),
                    ownerTitle = ownerTitleProvider()
                )
            }
            lastCachedBytes = 0L
            lastCacheBytesRefreshMs = 0L
            maybeRefreshCachedBytesAsync(force = true)

            player = exo
            pv.player = exo
            container.visibility = View.VISIBLE

            isActiveFlag = true
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onActiveStateChanged(true)

            startTimeUpdates()
            emitEvent("started")
            syncMediaSessionState(exo)
        }
        return true
    }

    /**
     * Buffers an exact minute/second or MB window starting from [startMs] (defaults to current playback position,
     * e.g., minute 30 -> minute 35 or minute 50) directly into persistent Media3 SimpleCache on disk,
     * and stops automatically once the requested range is cached.
     */
    fun bufferRange(optionsJson: String?, onComplete: (String) -> Unit) {
        val opts = parseOptions(optionsJson)
        val url = opts?.optString("url", "")?.trim()?.takeIf { it.isNotEmpty() } ?: currentUrl
        val explicitKey = opts?.optString("cacheKey", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: currentCacheKey.takeIf { it.isNotEmpty() }
        val cacheKey = VideoOfflineCacheManager.resolveCacheKey(explicitKey, url)

        val headers = if (opts?.has("headers") == true) {
            parseHeaders(opts.optJSONObject("headers"))
        } else {
            currentHeaders
        }

        val startMs = when {
            opts == null -> lastPositionMs
            opts.has("startMs") -> opts.optLong("startMs", lastPositionMs)
            opts.has("startSec") -> (opts.optDouble("startSec", lastPositionMs / 1000.0) * 1000.0).toLong()
            opts.has("startMinute") -> (opts.optDouble("startMinute", lastPositionMs / 60_000.0) * 60_000.0).toLong()
            else -> lastPositionMs
        }.coerceAtLeast(0L)

        val durationMsToBuffer = when {
            opts == null -> 5L * 60_000L
            opts.has("durationMinutes") -> (opts.optDouble("durationMinutes", 5.0) * 60_000.0).toLong()
            opts.has("minutes") -> (opts.optDouble("minutes", 5.0) * 60_000.0).toLong()
            opts.has("durationSec") -> (opts.optDouble("durationSec", 300.0) * 1000.0).toLong()
            opts.has("durationMs") -> opts.optLong("durationMs", 300_000L)
            else -> 0L
        }.coerceAtLeast(0L)

        val sizeMb = opts?.optDouble("sizeMb", 0.0) ?: 0.0
        val totalDurationMs = opts?.optLong("totalDurationMs", lastDurationMs)?.takeIf { it > 0L } ?: lastDurationMs
        val totalBytesHint = opts?.optLong("totalBytes", 0L) ?: 0L
        val title = opts?.optString("title", "")?.trim()?.ifBlank { currentTitle } ?: currentTitle

        // Cancel any previous running pre-buffer job cleanly using a per-job flag (no shared reset race)
        val jobCancel = AtomicBoolean(false)
        activePrebufferCancelRef.getAndSet(jobCancel)?.set(true)

        val req = VideoOfflineCacheManager.PrebufferRequest(
            url = url,
            cacheKey = cacheKey,
            headers = headers,
            startMs = startMs,
            durationMsToBuffer = if (durationMsToBuffer > 0L || sizeMb > 0.0) durationMsToBuffer else 5L * 60_000L,
            sizeMb = sizeMb,
            totalDurationMs = totalDurationMs,
            totalBytesHint = totalBytesHint,
            title = title,
            ownerStorageId = ownerStorageIdProvider(),
            ownerTitle = ownerTitleProvider()
        )

        val appCtx = activity.applicationContext
        val scheduled = runCatching {
            prebufferExecutor.execute {
                if (jobCancel.get() || isDestroyedFlag) return@execute
                val result = VideoOfflineCacheManager.prebufferRange(
                    context = appCtx,
                    req = req,
                    cancelFlag = jobCancel,
                    onProgress = { progressObj ->
                        val tot = progressObj.optLong("totalCachedBytes", -1L)
                        if (tot >= 0L && req.cacheKey == currentCacheKey) {
                            lastCachedBytes = tot
                            lastCacheBytesRefreshMs = System.currentTimeMillis()
                        }
                        emitEvent(
                            type = "prebuffer",
                            extra = { put("prebuffer", progressObj) }
                        )
                    }
                )
                if (!isDestroyedFlag) {
                    onComplete(result.toString())
                }
            }
        }
        if (scheduled.isFailure) {
            onComplete(JSONObject().apply {
                put("ok", false)
                put("error", "Player controller destroyed")
            }.toString())
        }
    }

    fun cancelBuffer(): Boolean {
        activePrebufferCancelRef.getAndSet(null)?.set(true)
        return true
    }

    fun play(): Boolean {
        if (!isActiveFlag) return false
        mainHandler.post {
            val p = player ?: return@post
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0L)
            }
            p.play()
        }
        return true
    }

    fun pause(): Boolean {
        if (!isActiveFlag) return false
        mainHandler.post {
            player?.pause()
        }
        return true
    }

    fun seekTo(positionMs: Long): Boolean {
        if (!isActiveFlag) return false
        val target = positionMs.coerceAtLeast(0L)
        mainHandler.post {
            val p = player ?: return@post
            if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_ENDED) {
                pendingStartSeekMs = 0L
                p.seekTo(target)
            } else {
                // Defer seek until STATE_READY so progressive HTTP/MKV streams don't abort header probing
                pendingStartSeekMs = target
            }
            lastPositionMs = target
            emitEvent("timeupdate")
            syncMediaSessionState(p)
        }
        return true
    }

    fun setSpeed(speed: Float): Boolean {
        if (!isActiveFlag) return false
        val clamped = speed.coerceIn(0.25f, 4.0f)
        currentSpeed = clamped
        mainHandler.post {
            val p = player ?: return@post
            p.playbackParameters = PlaybackParameters(clamped)
            emitEvent("speed")
            syncMediaSessionState(p)
        }
        return true
    }

    fun setVolume(volume: Float): Boolean {
        if (!isActiveFlag) return false
        val clamped = volume.coerceIn(0.0f, 1.0f)
        currentVolume = clamped
        if (clamped > 0f) {
            savedVolumeBeforeMute = clamped
            isMuted = false
        } else {
            isMuted = true
        }
        mainHandler.post {
            player?.volume = clamped
            emitEvent("volume")
        }
        return true
    }

    fun setMuted(muted: Boolean): Boolean {
        if (!isActiveFlag) return false
        isMuted = muted
        mainHandler.post {
            val p = player ?: return@post
            if (muted) {
                if (p.volume > 0f) savedVolumeBeforeMute = p.volume
                p.volume = 0f
                currentVolume = 0f
            } else {
                val restored = savedVolumeBeforeMute.coerceIn(0.1f, 1.0f)
                p.volume = restored
                currentVolume = restored
            }
            emitEvent("volume")
        }
        return true
    }

    fun setResizeMode(mode: String?): Boolean {
        if (!isActiveFlag) return false
        val normalized = mode?.trim()?.lowercase(Locale.US)?.ifBlank { "fit" } ?: "fit"
        currentResizeModeName = normalized
        mainHandler.post {
            playerView?.let { applyResizeModeInternal(it, normalized) }
            emitEvent("resize")
        }
        return true
    }

    fun setBounds(xDp: Double, yDp: Double, widthDp: Double, heightDp: Double): Boolean {
        if (!isActiveFlag) return false
        mainHandler.post {
            playerView?.let { applyBoundsInternal(it, xDp, yDp, widthDp, heightDp) }
        }
        return true
    }

    fun setSubtitle(subtitleUrl: String?, language: String? = null): Boolean {
        if (!isActiveFlag) return false
        val cleanSub = subtitleUrl?.trim()?.takeIf { it.isNotEmpty() }
        val requestedLang = language?.trim()?.takeIf { it.isNotEmpty() }

        mainHandler.post {
            val p = player ?: return@post
            if (currentUrl.isBlank()) return@post
            val effectiveLang = requestedLang ?: currentSubtitleLang

            // Case 1: Clearing subtitles (empty/null) — never re-prepare the MediaItem!
            // Simply disable C.TRACK_TYPE_TEXT if not already disabled.
            if (cleanSub == null) {
                currentSubtitleUrl = null
                if (!p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
                return@post
            }

            // Case 2: Same external subtitle URL & language is already attached to the MediaItem —
            // just make sure text tracks are enabled without stalling playback or re-preparing.
            if (cleanSub == appliedSubtitleUrl && effectiveLang == appliedSubtitleLang) {
                currentSubtitleUrl = cleanSub
                currentSubtitleLang = effectiveLang
                if (p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                }
                return@post
            }

            // Case 3: Genuinely new external subtitle URL or language — hot-swap MediaItem.
            currentSubtitleUrl = cleanSub
            currentSubtitleLang = effectiveLang
            appliedSubtitleUrl = cleanSub
            appliedSubtitleLang = effectiveLang
            if (p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()
            }
            val resumePos = (p.currentPosition.takeIf { it > 0L } ?: lastPositionMs).coerceAtLeast(0L)
            val wasPlaying = p.playWhenReady
            val useCacheNow = currentCacheEnabled && !recoveryBypassCache
            val key = currentCacheKey.takeIf { useCacheNow && it.isNotBlank() }
            val mediaItem = buildMediaItem(currentUrl, cleanSub, effectiveLang, key)
            pendingStartSeekMs = resumePos
            p.setMediaItem(mediaItem)
            p.playWhenReady = wasPlaying
            p.prepare()
        }
        return true
    }

    fun getTracksJson(): String = lastTracksJson

    fun selectTrack(trackType: String, groupIndex: Int, trackIndex: Int): Boolean {
        if (!isActiveFlag) return false
        val exoType = when (trackType.trim().lowercase(Locale.US)) {
            "audio" -> C.TRACK_TYPE_AUDIO
            "subtitle", "subtitles", "text", "caption", "captions" -> C.TRACK_TYPE_TEXT
            else -> return false
        }
        mainHandler.post {
            val p = player ?: return@post
            val builder = p.trackSelectionParameters.buildUpon()
            if (groupIndex < 0 || trackIndex < 0) {
                if (exoType == C.TRACK_TYPE_TEXT) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                } else {
                    builder.clearOverridesOfType(exoType)
                    builder.setTrackTypeDisabled(exoType, false)
                }
            } else {
                val matchingGroup = p.currentTracks.groups
                    .filter { it.type == exoType }
                    .getOrNull(groupIndex)
                if (matchingGroup != null && trackIndex < matchingGroup.length) {
                    builder.setTrackTypeDisabled(exoType, false)
                    builder.setOverrideForType(
                        TrackSelectionOverride(matchingGroup.mediaTrackGroup, listOf(trackIndex))
                    )
                }
            }
            p.trackSelectionParameters = builder.build()
        }
        return true
    }

    fun getStateJson(): String {
        return buildStateJsonObject("state").toString()
    }

    fun setAudioPreset(preset: String?): Boolean {
        val clean = preset?.trim()?.lowercase(Locale.US)?.ifBlank { "off" } ?: "off"
        currentAudioPreset = clean
        currentAudioDspJson = null
        audioDspProcessor.setPreset(clean)
        return true
    }

    fun setAudioDsp(configJson: String?): Boolean {
        val clean = configJson?.trim()?.takeIf { it.isNotEmpty() }
        currentAudioDspJson = clean
        currentAudioPreset = if (clean == null) "off" else "custom"
        return audioDspProcessor.setCustomDspJson(clean)
    }

    fun stop(): Boolean {
        activePrebufferCancelRef.getAndSet(null)?.set(true)
        val seq = commandSeq.incrementAndGet()
        mainHandler.post {
            // If start() (or another stop()) was already called after this stop(),
            // do not reset UI or emit a stale "stopped" event over the newer session.
            if (seq != commandSeq.get()) return@post
            val wasActive = isActiveFlag
            val stoppedSessionId = activeSessionId
            releasePlayerInternal(resetUi = true)
            if (wasActive) {
                emitEvent("stopped", sessionIdOverride = stoppedSessionId)
            }
        }
        return true
    }

    /**
     * Pauses/resumes periodic JS `timeupdate` IPC polling based on host Activity visibility
     * (screen off / background audio) without interrupting playback or native MediaSession updates.
     */
    fun setHostVisible(visible: Boolean) {
        if (isHostVisible == visible) return
        isHostVisible = visible
        mainHandler.post {
            if (!visible) {
                mainHandler.removeCallbacks(timeUpdateRunnable)
            } else if (isActiveFlag) {
                val p = player ?: return@post
                syncSnapshotFromPlayer(p)
                emitEvent("timeupdate")
                if (lastIsPlaying || lastStateName == "buffering") {
                    startTimeUpdates()
                }
            }
        }
    }

    fun onHostStop(keepPlaying: Boolean) {
        setHostVisible(false)
        if (!isActiveFlag) return
        if (!keepPlaying) {
            cancelPendingRecovery()
            player?.pause()
        }
    }

    fun destroy() {
        isDestroyedFlag = true
        commandSeq.incrementAndGet()
        activePrebufferCancelRef.getAndSet(null)?.set(true)
        mainHandler.removeCallbacks(timeUpdateRunnable)
        releasePlayerInternal(resetUi = true)
        runCatching { prebufferExecutor.shutdownNow() }
        runCatching { cacheStatsExecutor.shutdownNow() }
    }

    private fun releasePlayerInternal(resetUi: Boolean) {
        mainHandler.removeCallbacks(timeUpdateRunnable)
        cancelPendingRecovery()
        pendingStartSeekMs = 0L
        recoveryAttempts = 0
        recoveryBypassCache = false
        val existing = player
        player = null
        if (existing != null) {
            try {
                existing.removeListener(playerListener)
                existing.stop()
                existing.release()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing inline ExoPlayer", e)
            }
        }
        playerView?.player = null
        lastIsPlaying = false
        lastStateName = "idle"
        lastTracksJson = """{"audio":[],"subtitles":[]}"""

        if (resetUi) {
            val wasActive = isActiveFlag
            isActiveFlag = false
            underlayContainerProvider()?.visibility = View.GONE
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (wasActive) {
                onActiveStateChanged(false)
            }
        }
    }

    private fun ensurePlayerView(container: FrameLayout): PlayerView {
        val existing = playerView
        if (existing != null && existing.parent === container) {
            return existing
        }
        container.removeAllViews()
        val inflated = LayoutInflater.from(activity)
            .inflate(R.layout.inline_exo_player_view, container, false) as PlayerView
        inflated.useController = false
        inflated.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        lastAppliedBoundsW = -1
        lastAppliedBoundsH = -1
        lastAppliedFullscreenBounds = true
        container.addView(inflated)
        playerView = inflated
        return inflated
    }

    private fun applyResizeModeInternal(pv: PlayerView, mode: String) {
        pv.resizeMode = when (mode) {
            "zoom", "cover" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            "fill", "stretch" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            "fixed_width" -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
            "fixed_height" -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    private fun applyBoundsInternal(pv: PlayerView, xDp: Double, yDp: Double, wDp: Double, hDp: Double) {
        if (wDp > 0.0 && hDp > 0.0) {
            val xPx = dpToPx(xDp)
            val yPx = dpToPx(yDp)
            val wPx = dpToPx(wDp).coerceAtLeast(1)
            val hPx = dpToPx(hDp).coerceAtLeast(1)

            // Only requestLayout when width/height actually change or exiting fullscreen;
            // scroll updates move via translationX/Y for tear-free GPU compositing.
            if (lastAppliedFullscreenBounds || lastAppliedBoundsW != wPx || lastAppliedBoundsH != hPx) {
                pv.layoutParams = FrameLayout.LayoutParams(wPx, hPx, Gravity.TOP or Gravity.START)
                lastAppliedBoundsW = wPx
                lastAppliedBoundsH = hPx
                lastAppliedFullscreenBounds = false
            }
            pv.translationX = xPx.toFloat()
            pv.translationY = yPx.toFloat()

            // Clip any portion scrolled past the top/left/bottom/right edge of the stage
            val container = underlayContainerProvider()
            val stageW = container?.width?.takeIf { it > 0 } ?: Int.MAX_VALUE
            val stageH = container?.height?.takeIf { it > 0 } ?: Int.MAX_VALUE
            val clipLeft = (-xPx).coerceIn(0, wPx)
            val clipTop = (-yPx).coerceIn(0, hPx)
            val clipRight = (stageW - xPx).coerceIn(clipLeft, wPx)
            val clipBottom = (stageH - yPx).coerceIn(clipTop, hPx)
            pv.clipBounds = Rect(clipLeft, clipTop, clipRight, clipBottom)
        } else {
            pv.translationX = 0f
            pv.translationY = 0f
            pv.clipBounds = null
            if (!lastAppliedFullscreenBounds) {
                pv.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                lastAppliedBoundsW = -1
                lastAppliedBoundsH = -1
                lastAppliedFullscreenBounds = true
            }
        }
    }

    private fun buildExoPlayer(
        headers: Map<String, String>,
        cacheEnabled: Boolean,
        offlineOnly: Boolean
    ): ExoPlayer {
        val dataSourceFactory = VideoOfflineCacheManager.createDataSourceFactory(
            context = activity,
            headers = headers,
            cacheEnabled = cacheEnabled,
            offlineOnly = offlineOnly
        )
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(ResilientLoadErrorHandlingPolicy())

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 90_000,
                /* bufferForPlaybackMs = */ 2_500,
                /* bufferForPlaybackAfterRebufferMs = */ 5_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = object : NextRenderersFactory(activity) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(audioDspProcessor))
                    .build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val exo = ExoPlayer.Builder(activity)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        // Ensure hardware audio offload never bypasses InlineAudioDspProcessor
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                    .build()
            )
            .build()
        return exo
    }

    private fun cancelPendingRecovery() {
        pendingRecoveryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRecoveryRunnable = null
    }

    private fun isCacheRelatedError(error: PlaybackException): Boolean {
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is Cache.CacheException) return true
            val name = cur.javaClass.name
            val msg = cur.message.orEmpty()
            if (name.contains("Cache", ignoreCase = true) || msg.contains("Cache", ignoreCase = true)) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun scheduleNativeRecovery(
        resumePositionMs: Long,
        wasPlaying: Boolean,
        fallbackToDirectHttp: Boolean
    ) {
        cancelPendingRecovery()
        val attempt = recoveryAttempts
        val backoffMs = (1200L * attempt).coerceAtMost(3500L)
        if (fallbackToDirectHttp) {
            recoveryBypassCache = true
        }
        lastStateName = "buffering"
        lastIsPlaying = false
        emitEvent("buffering")

        val runnable = Runnable {
            pendingRecoveryRunnable = null
            if (!isActiveFlag || activity.isFinishing || activity.isDestroyed) return@Runnable
            if (currentUrl.isBlank()) return@Runnable

            Log.w(
                TAG,
                "Attempting native inline playback recovery #$attempt at ${resumePositionMs}ms (bypassCache=$recoveryBypassCache)"
            )

            val shouldUseCache = currentCacheEnabled && !recoveryBypassCache && !currentOfflineMode
            if (fallbackToDirectHttp) {
                // Rebuild ExoPlayer with non-cached HttpDataSource to bypass corrupt/locked cache spans
                val existing = player
                player = null
                if (existing != null) {
                    runCatching {
                        existing.removeListener(playerListener)
                        existing.stop()
                        existing.release()
                    }
                }
                val pv = playerView ?: underlayContainerProvider()?.let { ensurePlayerView(it) }
                val fresh = buildExoPlayer(
                    headers = currentHeaders,
                    cacheEnabled = false,
                    offlineOnly = false
                )
                fresh.repeatMode = if (currentLoop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                fresh.playbackParameters = PlaybackParameters(currentSpeed)
                fresh.volume = if (isMuted) 0f else currentVolume
                pendingStartSeekMs = resumePositionMs
                appliedSubtitleUrl = currentSubtitleUrl
                appliedSubtitleLang = currentSubtitleLang
                fresh.setMediaItem(buildMediaItem(currentUrl, currentSubtitleUrl, currentSubtitleLang, null))
                fresh.playWhenReady = wasPlaying
                fresh.addListener(playerListener)
                fresh.prepare()
                player = fresh
                pv?.player = fresh
            } else {
                val p = player ?: return@Runnable
                val key = if (shouldUseCache) currentCacheKey.takeIf { it.isNotBlank() } else null
                pendingStartSeekMs = resumePositionMs
                appliedSubtitleUrl = currentSubtitleUrl
                appliedSubtitleLang = currentSubtitleLang
                p.setMediaItem(buildMediaItem(currentUrl, currentSubtitleUrl, currentSubtitleLang, key))
                p.playWhenReady = wasPlaying
                p.prepare()
            }
        }
        pendingRecoveryRunnable = runnable
        mainHandler.postDelayed(runnable, backoffMs)
    }

    private class ResilientLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getMinimumLoadableRetryCount(dataType: Int): Int = 8

        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val ex = loadErrorInfo.exception
            if (ex is ParserException || ex is FileNotFoundException) {
                return C.TIME_UNSET
            }
            val delay = 1500L + (loadErrorInfo.errorCount - 1).coerceAtLeast(0) * 500L
            return delay.coerceAtMost(4000L)
        }
    }

    private fun buildMediaItem(
        url: String,
        subtitleUrl: String?,
        subtitleLang: String,
        cacheKey: String?
    ): MediaItem {
        val builder = MediaItem.Builder().setUri(normalizeMediaUri(url))
        if (!cacheKey.isNullOrBlank()) {
            builder.setCustomCacheKey(cacheKey)
        }
        inferMediaMimeType(url)?.let { builder.setMimeType(it) }

        if (!subtitleUrl.isNullOrBlank()) {
            val subConfig = MediaItem.SubtitleConfiguration.Builder(normalizeMediaUri(subtitleUrl))
                .setMimeType(inferSubtitleMimeType(subtitleUrl))
                .setLanguage(subtitleLang)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            builder.setSubtitleConfigurations(listOf(subConfig))
        }
        return builder.build()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = player ?: return
            syncSnapshotFromPlayer(p)
            if (isPlaying && isHostVisible) {
                startTimeUpdates()
            } else if (!isPlaying && lastStateName != "buffering") {
                mainHandler.removeCallbacks(timeUpdateRunnable)
            }
            emitEvent(if (isPlaying) "playing" else "paused")
            syncMediaSessionState(p)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            if (playbackState == Player.STATE_READY) {
                val targetSeek = pendingStartSeekMs
                if (targetSeek > 0L) {
                    pendingStartSeekMs = 0L
                    val dur = p.duration
                    val clamped = if (dur > 0L && dur != C.TIME_UNSET) {
                        targetSeek.coerceAtMost((dur - 1_000L).coerceAtLeast(0L))
                    } else {
                        targetSeek
                    }
                    p.seekTo(clamped)
                    lastPositionMs = clamped
                    syncSnapshotFromPlayer(p)
                    syncMediaSessionState(p)
                    return
                }
                recoveryAttempts = 0
                syncSnapshotFromPlayer(p)
                if (isHostVisible && (lastIsPlaying || lastStateName == "buffering")) {
                    startTimeUpdates()
                }
                if (currentCacheKey.isNotBlank() && lastDurationMs > 0L) {
                    VideoOfflineCacheManager.touchManifest(
                        context = activity,
                        cacheKey = currentCacheKey,
                        url = currentUrl,
                        title = currentTitle,
                        durationMs = lastDurationMs,
                        ownerStorageId = ownerStorageIdProvider(),
                        ownerTitle = ownerTitleProvider()
                    )
                }
                maybeRefreshCachedBytesAsync(force = true)
                emitEvent("ready")
                syncMediaSessionState(p)
                return
            }

            syncSnapshotFromPlayer(p)
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (isHostVisible) startTimeUpdates()
                    emitEvent("buffering")
                    syncMediaSessionState(p)
                }
                Player.STATE_ENDED -> {
                    mainHandler.removeCallbacks(timeUpdateRunnable)
                    emitEvent("ended")
                    syncMediaSessionState(p)
                }
                else -> {}
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            lastVideoWidth = videoSize.width
            lastVideoHeight = videoSize.height
            emitEvent("videoSize")
        }

        override fun onTracksChanged(tracks: Tracks) {
            val tracksObj = serializeTracks(tracks)
            lastTracksJson = tracksObj.toString()
            emitEvent("tracks", extra = { put("tracks", tracksObj) })
        }

        override fun onPlayerError(error: PlaybackException) {
            val isOfflineBoundary = currentOfflineMode &&
                (error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
                    isCacheRelatedError(error))

            if (isOfflineBoundary) {
                lastStateName = "error"
                lastIsPlaying = false
                emitEvent(
                    type = "offline_buffer_end",
                    extra = {
                        put("error", "Reached end of offline cached portion")
                        put("errorCode", error.errorCodeName)
                    }
                )
                return
            }

            // Attempt up to 3 automatic native recoveries before surfacing an error to JS
            if (isActiveFlag && !currentOfflineMode && currentUrl.isNotBlank() && recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
                recoveryAttempts++
                val p = player
                val resumePos = when {
                    pendingStartSeekMs > 0L -> pendingStartSeekMs
                    p != null && p.currentPosition > 0L -> p.currentPosition
                    else -> lastPositionMs
                }.coerceAtLeast(0L)
                val wasPlaying = p?.playWhenReady ?: currentAutoPlay
                val cacheError = isCacheRelatedError(error)
                val shouldBypassCache = currentCacheEnabled && !recoveryBypassCache &&
                    (cacheError || recoveryAttempts >= MAX_RECOVERY_ATTEMPTS)

                Log.w(
                    TAG,
                    "Inline ExoPlayer error (${error.errorCodeName}: ${error.message}); scheduling recovery $recoveryAttempts/$MAX_RECOVERY_ATTEMPTS (bypassCache=$shouldBypassCache)"
                )
                scheduleNativeRecovery(
                    resumePositionMs = resumePos,
                    wasPlaying = wasPlaying,
                    fallbackToDirectHttp = shouldBypassCache
                )
                return
            }

            lastStateName = "error"
            lastIsPlaying = false
            emitEvent(
                type = "error",
                extra = {
                    put("error", error.localizedMessage ?: error.errorCodeName)
                    put("errorCode", error.errorCodeName)
                }
            )
        }
    }

    private fun syncSnapshotFromPlayer(p: ExoPlayer) {
        lastIsPlaying = p.isPlaying
        lastPositionMs = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration
        if (dur > 0L && dur != C.TIME_UNSET) {
            lastDurationMs = dur
        }
        val buf = p.bufferedPosition
        if (buf >= 0L && buf != C.TIME_UNSET) {
            lastBufferedMs = buf
        }
        lastStateName = when (p.playbackState) {
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> if (p.isPlaying) "playing" else "paused"
            Player.STATE_ENDED -> "ended"
            else -> "idle"
        }
    }

    private fun startTimeUpdates() {
        mainHandler.removeCallbacks(timeUpdateRunnable)
        if (!isActiveFlag || !isHostVisible) return
        mainHandler.postDelayed(timeUpdateRunnable, TIME_UPDATE_INTERVAL_MS)
    }

    private fun syncMediaSessionState(p: ExoPlayer) {
        val appPath = ownerAppPathProvider()
        if (appPath.isBlank()) return
        MiniAppMediaService.syncNativePlayerPlayback(
            appPath = appPath,
            isPlaying = p.isPlaying,
            isBuffering = p.playbackState == Player.STATE_BUFFERING,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = if (p.duration > 0L && p.duration != C.TIME_UNSET) p.duration else lastDurationMs,
            playbackRate = currentSpeed
        )
    }

    private fun maybeRefreshCachedBytesAsync(force: Boolean = false) {
        val key = currentCacheKey
        if (key.isBlank()) {
            lastCachedBytes = 0L
            return
        }
        val now = System.currentTimeMillis()
        if (!force && (now - lastCacheBytesRefreshMs) < CACHE_STATS_REFRESH_MS) return
        lastCacheBytesRefreshMs = now
        runCatching {
            cacheStatsExecutor.execute {
                if (key == currentCacheKey) {
                    lastCachedBytes = VideoOfflineCacheManager.getCachedBytes(activity, key)
                }
            }
        }
    }

    private fun buildStateJsonObject(type: String, sessionIdOverride: Long? = null): JSONObject {
        val cachedBytes = if (currentCacheKey.isNotBlank()) lastCachedBytes else 0L
        return JSONObject().apply {
            put("type", type)
            put("sessionId", sessionIdOverride ?: activeSessionId)
            put("active", isActiveFlag)
            put("isPlaying", lastIsPlaying)
            put("state", lastStateName)
            put("positionMs", lastPositionMs)
            put("durationMs", lastDurationMs)
            put("bufferedPositionMs", lastBufferedMs)
            put("speed", currentSpeed.toDouble())
            put("volume", currentVolume.toDouble())
            put("muted", isMuted)
            put("videoWidth", lastVideoWidth)
            put("videoHeight", lastVideoHeight)
            put("resizeMode", currentResizeModeName)
            put("cacheKey", currentCacheKey)
            put("offlineMode", currentOfflineMode)
            put("cachedBytes", cachedBytes)
            put("audioPreset", currentAudioPreset)
        }
    }

    private fun emitEvent(
        type: String,
        sessionIdOverride: Long? = null,
        extra: (JSONObject.() -> Unit)? = null
    ) {
        if (isDestroyedFlag || activity.isFinishing || activity.isDestroyed) return
        val payload = buildStateJsonObject(type, sessionIdOverride).apply {
            extra?.invoke(this)
        }.toString()
        val escaped = JSONObject.quote(payload)
        val script = INLINE_EVENT_PREFIX + escaped + INLINE_EVENT_SUFFIX
        mainHandler.post {
            if (isDestroyedFlag || activity.isFinishing || activity.isDestroyed) return@post
            val wv = hostWebViewProvider() ?: return@post
            try {
                wv.evaluateJavascript(script, null)
            } catch (_: Exception) {
            }
        }
    }

    private fun serializeTracks(tracks: Tracks): JSONObject {
        val audioArr = JSONArray()
        val subArr = JSONArray()

        var audioGroupIdx = 0
        var subGroupIdx = 0

        for (group in tracks.groups) {
            val isAudio = group.type == C.TRACK_TYPE_AUDIO
            val isText = group.type == C.TRACK_TYPE_TEXT
            if (!isAudio && !isText) continue

            val gIdx = if (isAudio) audioGroupIdx++ else subGroupIdx++
            val targetArr = if (isAudio) audioArr else subArr

            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val langCode = fmt.language?.takeIf { it.isNotBlank() && it != "und" } ?: ""
                val langDisplay = if (langCode.isNotEmpty()) {
                    Locale.forLanguageTag(langCode).displayLanguage.ifBlank { langCode }
                } else ""
                val label = listOfNotNull(
                    fmt.label?.takeIf { it.isNotBlank() },
                    langDisplay.takeIf { it.isNotBlank() }
                ).distinct().joinToString(" • ").ifBlank {
                    if (isAudio) "Audio ${targetArr.length() + 1}" else "Subtitle ${targetArr.length() + 1}"
                }

                targetArr.put(
                    JSONObject().apply {
                        put("id", "${if (isAudio) "audio" else "sub"}_${gIdx}_$tIdx")
                        put("groupIndex", gIdx)
                        put("trackIndex", tIdx)
                        put("label", label)
                        put("language", langCode)
                        put("selected", group.isTrackSelected(tIdx))
                    }
                )
            }
        }

        return JSONObject().apply {
            put("audio", audioArr)
            put("subtitles", subArr)
        }
    }

    private fun dpToPx(dp: Double): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            activity.resources.displayMetrics
        ).toInt()
    }

    private fun parseOptions(raw: String?): JSONObject? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return try { JSONObject(text) } catch (_: Exception) { null }
    }

    private fun parseHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()?.trim().orEmpty()
            if (k.isNotEmpty()) {
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun normalizeMediaUri(raw: String): Uri {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("content://", ignoreCase = true) ||
                trimmed.startsWith("file://", ignoreCase = true) ||
                trimmed.startsWith("rtsp://", ignoreCase = true) ||
                trimmed.startsWith("rtmp://", ignoreCase = true) -> Uri.parse(trimmed)
            trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
            else -> Uri.parse(trimmed)
        }
    }

    private fun inferMediaMimeType(url: String): String? {
        val clean = url.substringBefore("?").substringBefore("#").lowercase(Locale.US)
        return when {
            clean.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            clean.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    private fun inferSubtitleMimeType(url: String): String {
        val clean = url.substringBefore("?").substringBefore("#").lowercase(Locale.US)
        return when {
            clean.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            clean.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            clean.endsWith(".ass") || clean.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            clean.endsWith(".ttml") || clean.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    companion object {
        private const val TAG = "InlineExoPlayerCtrl"
        private const val TIME_UPDATE_INTERVAL_MS = 300L
        private const val CACHE_STATS_REFRESH_MS = 2500L
        private const val MAX_RECOVERY_ATTEMPTS = 3
        private const val INLINE_EVENT_PREFIX = "(function(){try{var detail=JSON.parse("
        private const val INLINE_EVENT_SUFFIX = ");window.INLINE_PLAYER_STATE=detail;if(typeof window.onInlinePlayerEvent==='function'){try{window.onInlinePlayerEvent(detail);}catch(cbErr){}}window.dispatchEvent(new CustomEvent('miniapp_inline_player',{detail:detail}));}catch(e){}})();"
    }
}
