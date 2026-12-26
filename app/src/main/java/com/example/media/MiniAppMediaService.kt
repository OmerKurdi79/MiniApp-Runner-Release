package com.example.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.example.MainActivity
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.util.NotificationEngine
import com.example.util.ShortcutHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

data class MediaSessionState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artwork: String = "",
    val playbackState: String = "none",
    val positionMs: Long = 0L,
    val durationMs: Long = -1L,
    val playbackRate: Float = 1.0f,
    val actions: Set<String> = DEFAULT_ACTIONS,
    val appPath: String = "",
    val appTitle: String = "MiniApp"
) {
    val isPlaying: Boolean
        get() = playbackState == "playing"

    val isActiveSession: Boolean
        get() = playbackState == "playing" || playbackState == "paused" || playbackState == "buffering"

    companion object {
        val DEFAULT_ACTIONS = setOf("play", "pause", "nexttrack", "previoustrack", "seekto", "stop")

        fun fromJson(
            rawJson: String,
            defaultAppPath: String = "",
            defaultAppTitle: String = "MiniApp"
        ): MediaSessionState? {
            if (rawJson.isBlank()) return null
            return try {
                val obj = JSONObject(rawJson.trim())
                val rawState = obj.optString(
                    "playbackState",
                    obj.optString("state", "")
                ).trim().lowercase(Locale.ROOT)
                val resolvedState = when (rawState) {
                    "playing", "play" -> "playing"
                    "paused", "pause" -> "paused"
                    "buffering", "loading" -> "buffering"
                    "none", "stopped", "stop", "ended", "idle" -> "none"
                    else -> {
                        if (obj.has("isPlaying")) {
                            if (obj.optBoolean("isPlaying", false)) "playing" else "paused"
                        } else {
                            "none"
                        }
                    }
                }

                val positionMs = when {
                    obj.has("positionMs") && !obj.isNull("positionMs") ->
                        obj.optDouble("positionMs", 0.0).coerceAtLeast(0.0).roundToLong()
                    obj.has("position") && !obj.isNull("position") -> {
                        val posSec = obj.optDouble("position", 0.0)
                        if (posSec.isFinite() && posSec >= 0.0) (posSec * 1000.0).roundToLong() else 0L
                    }
                    else -> 0L
                }

                val durationMs = when {
                    obj.has("durationMs") && !obj.isNull("durationMs") ->
                        obj.optDouble("durationMs", -1.0).roundToLong()
                    obj.has("duration") && !obj.isNull("duration") -> {
                        val durSec = obj.optDouble("duration", -1.0)
                        if (durSec.isFinite() && durSec > 0.0) (durSec * 1000.0).roundToLong() else -1L
                    }
                    else -> -1L
                }

                val playbackRate = obj.optDouble("playbackRate", 1.0)
                    .let { if (it.isFinite() && it > 0.0) it.toFloat() else 1.0f }

                val artwork = extractArtwork(obj)
                val parsedActions = extractActions(obj.optJSONArray("actions"))

                val appPath = obj.optString("appPath", "").ifBlank { defaultAppPath }
                val appTitle = obj.optString("appTitle", "").ifBlank { defaultAppTitle }.ifBlank { "MiniApp" }

                MediaSessionState(
                    title = obj.optString("title", "").trim(),
                    artist = obj.optString("artist", "").trim(),
                    album = obj.optString("album", "").trim(),
                    artwork = artwork,
                    playbackState = resolvedState,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    playbackRate = playbackRate,
                    actions = parsedActions,
                    appPath = appPath,
                    appTitle = appTitle
                )
            } catch (e: Exception) {
                Log.w("MediaSessionState", "Failed parsing media session JSON", e)
                null
            }
        }

        private fun extractArtwork(obj: JSONObject): String {
            val raw = obj.opt("artwork") ?: obj.opt("artworkUrl") ?: obj.opt("cover") ?: return ""
            if (raw is String) return raw.trim()
            if (raw is JSONArray && raw.length() > 0) {
                var bestSrc = ""
                var bestArea = -1
                for (i in 0 until raw.length()) {
                    val entry = raw.opt(i)
                    when (entry) {
                        is String -> if (bestSrc.isBlank()) bestSrc = entry.trim()
                        is JSONObject -> {
                            val src = entry.optString("src", "").trim()
                            if (src.isNotBlank()) {
                                val sizes = entry.optString("sizes", "")
                                val area = parseSizeArea(sizes)
                                if (bestSrc.isBlank() || area > bestArea) {
                                    bestSrc = src
                                    bestArea = area
                                }
                            }
                        }
                    }
                }
                return bestSrc
            }
            return ""
        }

        private val SIZE_AREA_REGEX = Regex("(\\d+)x(\\d+)", RegexOption.IGNORE_CASE)

        private fun parseSizeArea(sizes: String): Int {
            val match = SIZE_AREA_REGEX.find(sizes) ?: return 0
            val w = match.groupValues[1].toIntOrNull() ?: 0
            val h = match.groupValues[2].toIntOrNull() ?: 0
            return w * h
        }

        private fun extractActions(arr: JSONArray?): Set<String> {
            if (arr == null || arr.length() == 0) return DEFAULT_ACTIONS
            val normalized = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                when (arr.optString(i, "").trim().lowercase(Locale.ROOT)) {
                    "play" -> normalized.add("play")
                    "pause" -> normalized.add("pause")
                    "next", "nexttrack", "skiptonext" -> normalized.add("nexttrack")
                    "prev", "previous", "previoustrack", "skiptoprevious" -> normalized.add("previoustrack")
                    "seek", "seekto" -> normalized.add("seekto")
                    "seekforward", "fastforward" -> normalized.add("seekforward")
                    "seekbackward", "rewind" -> normalized.add("seekbackward")
                    "stop" -> normalized.add("stop")
                }
            }
            return if (normalized.isEmpty()) DEFAULT_ACTIONS else normalized
        }
    }

    fun toJsonString(): String {
        return JSONObject().apply {
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("artwork", artwork)
            put("playbackState", playbackState)
            put("positionMs", positionMs)
            put("durationMs", durationMs)
            put("playbackRate", playbackRate.toDouble())
            put("actions", JSONArray(actions.toList()))
            put("appPath", appPath)
            put("appTitle", appTitle)
        }.toString()
    }
}

/**
 * Native `foregroundServiceType="mediaPlayback"` service that hosts an active [MediaSessionCompat]
 * and [MediaStyle] notification for lockscreen controls, Honor Magic Capsule, and Bluetooth buttons,
 * routing all transport callbacks directly into the live MiniApp WebView.
 */
class MiniAppMediaService : Service() {

    companion object {
        private const val TAG = "MiniAppMediaService"
        const val CHANNEL_MEDIA_ID = "miniapp_media_playback_v1"
        const val NOTIFICATION_ID = 49102

        const val ACTION_UPDATE_STATE = "com.omer.miniapprunner.MEDIA_UPDATE_STATE"
        const val ACTION_STOP_SESSION = "com.omer.miniapprunner.MEDIA_STOP_SESSION"
        const val ACTION_TRANSPORT_PLAY = "com.omer.miniapprunner.MEDIA_TRANSPORT_PLAY"
        const val ACTION_TRANSPORT_PAUSE = "com.omer.miniapprunner.MEDIA_TRANSPORT_PAUSE"
        const val ACTION_TRANSPORT_NEXT = "com.omer.miniapprunner.MEDIA_TRANSPORT_NEXT"
        const val ACTION_TRANSPORT_PREV = "com.omer.miniapprunner.MEDIA_TRANSPORT_PREV"

        const val EXTRA_MEDIA_STATE_JSON = "extra_media_state_json"

        @Volatile private var hasPendingForegroundStart = false
        private val mediaActivelyPlaying = AtomicBoolean(false)
        @Volatile private var activeMediaAppPath: String = ""
        @Volatile private var activeInstance: MiniAppMediaService? = null
        private val playbackListeners = CopyOnWriteArraySet<(String, Boolean) -> Unit>()

        fun addPlaybackStateListener(listener: (String, Boolean) -> Unit) {
            playbackListeners.add(listener)
        }

        fun removePlaybackStateListener(listener: (String, Boolean) -> Unit) {
            playbackListeners.remove(listener)
        }

        private fun notifyPlaybackListeners(appPath: String, isPlaying: Boolean) {
            for (listener in playbackListeners) {
                try {
                    listener(appPath, isPlaying)
                } catch (_: Exception) {}
            }
        }

        fun isMediaActivelyPlaying(): Boolean = mediaActivelyPlaying.get()

        fun isMediaActivelyPlayingFor(appPath: String?): Boolean {
            if (!mediaActivelyPlaying.get()) return false
            val owner = activeMediaAppPath
            if (owner.isBlank() || appPath.isNullOrBlank()) return true
            return LiveMiniAppHostRegistry.matchesAppPath(owner, appPath)
        }

        fun stopSessionIfOwnedBy(context: Context, appPath: String?): Boolean {
            val owner = activeMediaAppPath
            if (owner.isNotBlank() && !appPath.isNullOrBlank() &&
                !LiveMiniAppHostRegistry.matchesAppPath(owner, appPath)
            ) {
                return false
            }
            return stopSession(context)
        }

        fun updateFromBridge(
            context: Context,
            configJson: String,
            defaultAppPath: String = "",
            defaultAppTitle: String = "MiniApp"
        ): Boolean {
            val state = MediaSessionState.fromJson(configJson, defaultAppPath, defaultAppTitle)
                ?: return false

            if (!state.isActiveSession) {
                return stopSessionIfOwnedBy(context, state.appPath.ifBlank { defaultAppPath })
            }

            val prevPlaying = mediaActivelyPlaying.get()
            val prevOwner = activeMediaAppPath
            mediaActivelyPlaying.set(state.isPlaying)
            if (state.appPath.isNotBlank()) {
                activeMediaAppPath = state.appPath
            }
            notifyPlaybackListeners(activeMediaAppPath, state.isPlaying)
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, MiniAppMediaService::class.java).apply {
                action = ACTION_UPDATE_STATE
                putExtra(EXTRA_MEDIA_STATE_JSON, state.toJsonString())
            }
            return try {
                if (state.isPlaying) {
                    hasPendingForegroundStart = true
                    ContextCompat.startForegroundService(appCtx, intent)
                } else {
                    appCtx.startService(intent)
                }
                true
            } catch (e: Exception) {
                if (state.isPlaying) {
                    hasPendingForegroundStart = false
                }
                // Roll back playing state if starting the FGS was rejected so background keep-alive isn't stuck true.
                mediaActivelyPlaying.set(prevPlaying)
                activeMediaAppPath = prevOwner
                notifyPlaybackListeners(prevOwner, prevPlaying)
                Log.w(TAG, "Unable to start/update MiniAppMediaService", e)
                false
            }
        }

        fun stopSession(context: Context): Boolean {
            val prevOwner = activeMediaAppPath
            mediaActivelyPlaying.set(false)
            activeMediaAppPath = ""
            notifyPlaybackListeners(prevOwner, false)
            val appCtx = context.applicationContext
            return try {
                if (!hasPendingForegroundStart) {
                    val stopIntent = Intent(appCtx, MiniAppMediaService::class.java).apply {
                        action = ACTION_STOP_SESSION
                    }
                    appCtx.stopService(stopIntent)
                    NotificationManagerCompat.from(appCtx).cancel(NOTIFICATION_ID)
                } else {
                    val stopIntent = Intent(appCtx, MiniAppMediaService::class.java).apply {
                        action = ACTION_STOP_SESSION
                    }
                    ContextCompat.startForegroundService(appCtx, stopIntent)
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Unable to stop MiniAppMediaService", e)
                false
            }
        }

        /**
         * Lightweight in-process fast-path allowing [com.example.player.InlineExoPlayerController]
         * to keep lockscreen / Magic Capsule PlaybackStateCompat timing and duration accurate
         * without spawning Intents, polling JS, or rebuilding Notification/Bitmap objects.
         */
        fun syncNativePlayerPlayback(
            appPath: String,
            isPlaying: Boolean,
            isBuffering: Boolean,
            positionMs: Long,
            durationMs: Long,
            playbackRate: Float
        ) {
            val instance = activeInstance ?: return
            val owner = activeMediaAppPath
            if (owner.isBlank() || appPath.isBlank()) return
            if (!LiveMiniAppHostRegistry.matchesAppPath(owner, appPath)) return
            val safeRate = if (playbackRate.isFinite() && playbackRate > 0f) playbackRate else 1.0f
            val nextPbString = when {
                isPlaying -> "playing"
                isBuffering -> "buffering"
                else -> "paused"
            }
            instance.serviceScope.launch {
                instance.applyNativePlayerSync(
                    nextPlaybackState = nextPbString,
                    positionMs = positionMs.coerceAtLeast(0L),
                    durationMs = durationMs,
                    playbackRate = safeRate
                )
            }
        }

        internal fun buildPlaybackActionsMask(actions: Set<String>): Long {
            var mask = PlaybackStateCompat.ACTION_PLAY_PAUSE
            if ("play" in actions) mask = mask or PlaybackStateCompat.ACTION_PLAY
            if ("pause" in actions) mask = mask or PlaybackStateCompat.ACTION_PAUSE
            if ("nexttrack" in actions) mask = mask or PlaybackStateCompat.ACTION_SKIP_TO_NEXT
            if ("previoustrack" in actions) mask = mask or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            if ("seekto" in actions) mask = mask or PlaybackStateCompat.ACTION_SEEK_TO
            if ("seekforward" in actions) mask = mask or PlaybackStateCompat.ACTION_FAST_FORWARD
            if ("seekbackward" in actions) mask = mask or PlaybackStateCompat.ACTION_REWIND
            if ("stop" in actions) mask = mask or PlaybackStateCompat.ACTION_STOP
            return mask
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSessionCompat? = null
    private var currentState: MediaSessionState? = null
    private var isInForeground = false
    private var noisyReceiverRegistered = false

    private var cachedArtworkSource: String = ""
    private var cachedArtworkBitmap: Bitmap? = null
    private var artworkFetchJob: Job? = null
    private var mediaWakeLock: PowerManager.WakeLock? = null

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && mediaActivelyPlaying.get()) {
                dispatchToLiveWebView("pause")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureMediaChannel()
        initMediaSession()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Satisfy Android O+ startForegroundService() contract immediately before any teardown or disk work.
        if (hasPendingForegroundStart && !isInForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ensureMediaChannel()
            val placeholder = NotificationCompat.Builder(this, CHANNEL_MEDIA_ID)
                .setSmallIcon(R.drawable.ic_status_dot)
                .setContentTitle("MiniApp Media")
                .setSilent(true)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            startMediaForeground(placeholder)
        }

        if (intent != null && Intent.ACTION_MEDIA_BUTTON == intent.action) {
            MediaButtonReceiver.handleIntent(mediaSession, intent)
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_UPDATE_STATE -> {
                val raw = intent.getStringExtra(EXTRA_MEDIA_STATE_JSON).orEmpty()
                val parsed = MediaSessionState.fromJson(raw)
                if (parsed == null || !parsed.isActiveSession) {
                    teardownAndStop()
                } else {
                    applyMediaState(parsed)
                }
            }
            ACTION_TRANSPORT_PLAY -> dispatchToLiveWebView("play")
            ACTION_TRANSPORT_PAUSE -> dispatchToLiveWebView("pause")
            ACTION_TRANSPORT_NEXT -> dispatchToLiveWebView("nexttrack")
            ACTION_TRANSPORT_PREV -> dispatchToLiveWebView("previoustrack")
            ACTION_STOP_SESSION -> {
                dispatchToLiveWebView("stop")
                teardownAndStop()
            }
        }

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        teardownAndStop()
    }

    override fun onDestroy() {
        val prevOwner = activeMediaAppPath
        val wasPlaying = mediaActivelyPlaying.getAndSet(false)
        if (activeInstance === this) {
            activeInstance = null
        }
        activeMediaAppPath = ""
        if (wasPlaying) {
            notifyPlaybackListeners(prevOwner, false)
        }
        releaseWakeLock()
        unregisterNoisyReceiver()
        artworkFetchJob?.cancel()
        serviceScope.cancel()
        mediaSession?.let { session ->
            try {
                session.isActive = false
                session.setCallback(null)
                session.release()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing MediaSessionCompat", e)
            }
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun initMediaSession() {
        val session = MediaSessionCompat(this, "MiniAppRunnerMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    dispatchToLiveWebView("play")
                    optimisticallyUpdatePlayback(playing = true)
                }

                override fun onPause() {
                    dispatchToLiveWebView("pause")
                    optimisticallyUpdatePlayback(playing = false)
                }

                override fun onSkipToNext() {
                    dispatchToLiveWebView("nexttrack")
                }

                override fun onSkipToPrevious() {
                    dispatchToLiveWebView("previoustrack")
                }

                override fun onSeekTo(pos: Long) {
                    val safePos = pos.coerceAtLeast(0L)
                    dispatchToLiveWebView("seekto", seekTimeMs = safePos)
                    currentState?.let { st ->
                        applyMediaState(st.copy(positionMs = safePos))
                    }
                }

                override fun onFastForward() {
                    dispatchToLiveWebView("seekforward")
                }

                override fun onRewind() {
                    dispatchToLiveWebView("seekbackward")
                }

                override fun onStop() {
                    dispatchToLiveWebView("stop")
                    teardownAndStop()
                }
            })
        }
        mediaSession = session
    }

    private fun dispatchToLiveWebView(action: String, seekTimeMs: Long? = null) {
        val targetPath = currentState?.appPath
        LiveMiniAppHostRegistry.dispatchMediaActionToLiveWebView(
            action = action,
            seekTimeMs = seekTimeMs,
            targetAppPath = targetPath
        )
    }

    private fun optimisticallyUpdatePlayback(playing: Boolean) {
        val st = currentState ?: return
        val next = st.copy(playbackState = if (playing) "playing" else "paused")
        applyMediaState(next)
    }

    private fun isPositionOnlyUpdate(prev: MediaSessionState?, next: MediaSessionState): Boolean {
        if (prev == null) return false
        return prev.title == next.title &&
            prev.artist == next.artist &&
            prev.album == next.album &&
            prev.artwork == next.artwork &&
            prev.playbackState == next.playbackState &&
            prev.durationMs == next.durationMs &&
            prev.actions == next.actions &&
            prev.appPath == next.appPath &&
            prev.appTitle == next.appTitle
    }

    private fun updateSessionPlaybackStateOnly(session: MediaSessionCompat, state: MediaSessionState) {
        val pbState = when (state.playbackState) {
            "playing" -> PlaybackStateCompat.STATE_PLAYING
            "paused" -> PlaybackStateCompat.STATE_PAUSED
            "buffering" -> PlaybackStateCompat.STATE_BUFFERING
            else -> PlaybackStateCompat.STATE_STOPPED
        }
        val speed = if (pbState == PlaybackStateCompat.STATE_PLAYING) state.playbackRate else 0f
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(buildPlaybackActionsMask(state.actions))
            .setState(pbState, state.positionMs.coerceAtLeast(0L), speed, SystemClock.elapsedRealtime())
            .build()
        session.setPlaybackState(playbackState)
        if (!session.isActive) {
            session.isActive = true
        }
    }

    private fun applyNativePlayerSync(
        nextPlaybackState: String,
        positionMs: Long,
        durationMs: Long,
        playbackRate: Float
    ) {
        val prev = currentState ?: return
        val session = mediaSession ?: return
        val resolvedDuration = if (durationMs > 0L) durationMs else prev.durationMs
        val next = prev.copy(
            playbackState = nextPlaybackState,
            positionMs = positionMs,
            durationMs = resolvedDuration,
            playbackRate = playbackRate
        )
        if (prev.playbackState != next.playbackState) {
            applyMediaState(next)
            return
        }
        currentState = next
        if (resolvedDuration != prev.durationMs && resolvedDuration > 0L) {
            val displayTitle = next.title.ifBlank { next.appTitle.ifBlank { "MiniApp" } }
            val displayArtist = next.artist.ifBlank { next.appTitle.ifBlank { "MiniApp Runner" } }
            val metadataBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, displayTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, displayTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, displayArtist)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, displayArtist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, next.album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, resolvedDuration)
            cachedArtworkBitmap?.let { bmp ->
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bmp)
            }
            session.setMetadata(metadataBuilder.build())
        }
        updateSessionPlaybackStateOnly(session, next)
    }

    private fun applyMediaState(state: MediaSessionState, forceRefresh: Boolean = false) {
        val prev = currentState
        currentState = state
        mediaActivelyPlaying.set(state.isPlaying)
        if (state.appPath.isNotBlank()) {
            activeMediaAppPath = state.appPath
        }
        if (prev?.isPlaying != state.isPlaying) {
            notifyPlaybackListeners(activeMediaAppPath, state.isPlaying)
        }
        syncWakeLock(state.isPlaying)

        val session = mediaSession ?: run {
            initMediaSession()
            mediaSession
        } ?: return

        // Fast-path: when only position or playbackRate changed (e.g. from setPositionState()),
        // avoid re-uploading the 512x512 artwork Bitmap and rebuilding the MediaStyle notification.
        if (!forceRefresh && isPositionOnlyUpdate(prev, state)) {
            updateSessionPlaybackStateOnly(session, state)
            return
        }

        val contentIntent = createReturnToMiniAppPendingIntent(state)
        session.setSessionActivity(contentIntent)

        // Resolve artwork (cached or async for remote URLs)
        val artworkBitmap = resolveOrFetchArtwork(state)

        // Populate MediaMetadataCompat (Title, Artist, Album, Duration, Artwork)
        val displayTitle = state.title.ifBlank { state.appTitle.ifBlank { "MiniApp" } }
        val displayArtist = state.artist.ifBlank { state.appTitle.ifBlank { "MiniApp Runner" } }
        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, displayTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, displayTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, displayArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, displayArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, state.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs)

        if (artworkBitmap != null) {
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artworkBitmap)
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, artworkBitmap)
        }
        session.setMetadata(metadataBuilder.build())

        // Populate PlaybackStateCompat (Playing/Paused, Position, Rate, Supported Actions)
        updateSessionPlaybackStateOnly(session, state)

        val notification = buildMediaNotification(state, session, contentIntent, artworkBitmap)
        if (state.isPlaying) {
            registerNoisyReceiver()
            startMediaForeground(notification)
        } else {
            unregisterNoisyReceiver()
            if (isInForeground) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                isInForeground = false
            }
            try {
                if (NotificationEngine.hasNotificationPermission(this)) {
                    NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
                }
            } catch (se: SecurityException) {
                Log.w(TAG, "Notification permission unavailable while paused", se)
            }
        }
    }

    private fun startMediaForeground(notification: Notification) {
        try {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            isInForeground = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting foreground mediaPlayback service", e)
            isInForeground = false
            mediaActivelyPlaying.set(false)
            activeMediaAppPath = ""
            releaseWakeLock()
            stopSelf()
        } finally {
            hasPendingForegroundStart = false
        }
    }

    private fun buildMediaNotification(
        state: MediaSessionState,
        session: MediaSessionCompat,
        contentIntent: PendingIntent,
        artworkBitmap: Bitmap?
    ): Notification {
        val displayTitle = state.title.ifBlank { state.appTitle.ifBlank { "MiniApp" } }
        val displayArtist = state.artist.ifBlank { state.appTitle.ifBlank { "MiniApp Runner" } }
        val smallIcon = R.drawable.ic_status_dot

        val stopIntent = createTransportPendingIntent(ACTION_STOP_SESSION, 9004)
        val prevIntent = createTransportPendingIntent(ACTION_TRANSPORT_PREV, 9001)
        val playPauseIntent = createTransportPendingIntent(
            if (state.isPlaying) ACTION_TRANSPORT_PAUSE else ACTION_TRANSPORT_PLAY,
            9002
        )
        val nextIntent = createTransportPendingIntent(ACTION_TRANSPORT_NEXT, 9003)

        val builder = NotificationCompat.Builder(this, CHANNEL_MEDIA_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(displayTitle)
            .setContentText(displayArtist)
            .setContentIntent(contentIntent)
            .setDeleteIntent(stopIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(state.isPlaying)
            .setShowWhen(false)

        if (state.album.isNotBlank()) {
            builder.setSubText(state.album)
        }
        if (artworkBitmap != null) {
            builder.setLargeIcon(artworkBitmap)
        }

        val compactIndices = mutableListOf<Int>()
        var idx = 0

        if ("previoustrack" in state.actions) {
            builder.addAction(
                NotificationCompat.Action(
                    android.R.drawable.ic_media_previous,
                    "Previous",
                    prevIntent
                )
            )
            compactIndices.add(idx++)
        }

        builder.addAction(
            NotificationCompat.Action(
                if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.isPlaying) "Pause" else "Play",
                playPauseIntent
            )
        )
        compactIndices.add(idx++)

        if ("nexttrack" in state.actions) {
            builder.addAction(
                NotificationCompat.Action(
                    android.R.drawable.ic_media_next,
                    "Next",
                    nextIntent
                )
            )
            compactIndices.add(idx)
        }

        val mediaStyle = MediaStyle()
            .setMediaSession(session.sessionToken)
            .setShowCancelButton(true)
            .setCancelButtonIntent(stopIntent)

        if (compactIndices.isNotEmpty()) {
            mediaStyle.setShowActionsInCompactView(*compactIndices.take(3).toIntArray())
        }

        builder.setStyle(mediaStyle)
        return builder.build()
    }

    private fun createTransportPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MiniAppMediaService::class.java).apply {
            this.action = action
        }
        return if (action == ACTION_TRANSPORT_PLAY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun createReturnToMiniAppPendingIntent(state: MediaSessionState): PendingIntent {
        val resolvedUrl = state.appPath.ifBlank { LiveMiniAppHostRegistry.getActiveAppPath() }
        val intent = if (resolvedUrl.isNotBlank()) {
            WebAppActivity.createLaunchIntent(
                context = this,
                path = resolvedUrl,
                title = state.appTitle.ifBlank { state.title }
            )
        } else {
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        return PendingIntent.getActivity(
            this,
            9000,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun resolveOrFetchArtwork(state: MediaSessionState): Bitmap? {
        val source = state.artwork.trim()
        if (source.isEmpty()) {
            val fallbackKey = "fallback:${state.appPath}"
            if (fallbackKey == cachedArtworkSource && cachedArtworkBitmap != null) {
                return cachedArtworkBitmap
            }
            val fallbackIcon = state.appPath.takeIf { it.isNotBlank() }?.let { path ->
                ShortcutHelper.findDefaultIconFile(path)?.takeIf { it.exists() && it.canRead() }
            }
            val bmp = fallbackIcon?.let {
                NotificationEngine.decodeNotificationBitmap(it.absolutePath, state.appPath, 512, 512)
            }
            if (bmp != null) {
                cachedArtworkSource = fallbackKey
                cachedArtworkBitmap = bmp
            }
            return bmp
        }

        if (source == cachedArtworkSource && cachedArtworkBitmap != null) {
            return cachedArtworkBitmap
        }

        if (source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true)) {
            if (artworkFetchJob?.isActive != true || cachedArtworkSource != source) {
                cachedArtworkSource = source
                artworkFetchJob?.cancel()
                artworkFetchJob = serviceScope.launch {
                    val bmp = withContext(Dispatchers.IO) { downloadArtworkBitmap(source) }
                    if (bmp != null && cachedArtworkSource == source) {
                        cachedArtworkBitmap = bmp
                        currentState?.let { latest ->
                            if (latest.artwork.trim() == source) {
                                applyMediaState(latest, forceRefresh = true)
                            }
                        }
                    }
                }
            }
            return cachedArtworkBitmap
        }

        val localBitmap = NotificationEngine.decodeNotificationBitmap(source, state.appPath, 512, 512)
        if (localBitmap != null) {
            cachedArtworkSource = source
            cachedArtworkBitmap = localBitmap
        }
        return localBitmap
    }

    private fun downloadArtworkBitmap(urlStr: String): Bitmap? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                requestMethod = "GET"
            }
            try {
                if (conn.responseCode in 200..299) {
                    val maxBytes = 4 * 1024 * 1024 // 4 MB safety cap
                    if (conn.contentLengthLong > maxBytes) {
                        Log.w(TAG, "Artwork too large (${conn.contentLengthLong} bytes), skipping")
                        return null
                    }
                    val bytes = conn.inputStream.use { stream ->
                        val baos = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = stream.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) return null
                            baos.write(buf, 0, read)
                        }
                        baos.toByteArray()
                    }
                    if (bytes.isEmpty()) return null
                    val maxDim = 512
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) {
                        sample *= 2
                    }
                    val decoded = BitmapFactory.decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    ) ?: return null
                    if (decoded.width > maxDim || decoded.height > maxDim) {
                        val ratio = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height)
                        val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                        val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                        if (scaled !== decoded) decoded.recycle()
                        scaled
                    } else {
                        decoded
                    }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.d(TAG, "Artwork download skipped for $urlStr: ${e.message}")
            null
        }
    }

    private fun ensureMediaChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_MEDIA_ID,
                "MiniApp Media Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active media playback controls for lockscreen and Magic Capsule"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register becoming noisy receiver", e)
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        try {
            unregisterReceiver(becomingNoisyReceiver)
        } catch (_: Exception) {}
        noisyReceiverRegistered = false
    }

    private fun syncWakeLock(playing: Boolean) {
        try {
            if (playing) {
                val wl = mediaWakeLock ?: run {
                    val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MiniAppRunner:MediaPlayback")?.apply {
                        setReferenceCounted(false)
                    }.also { mediaWakeLock = it }
                }
                if (wl != null && !wl.isHeld) {
                    wl.acquire(6 * 60 * 60 * 1000L)
                }
            } else {
                releaseWakeLock()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to sync media WakeLock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            mediaWakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        } catch (_: Exception) {}
    }

    private fun teardownAndStop() {
        val prevOwner = activeMediaAppPath
        mediaActivelyPlaying.set(false)
        activeMediaAppPath = ""
        notifyPlaybackListeners(prevOwner, false)
        releaseWakeLock()
        unregisterNoisyReceiver()
        artworkFetchJob?.cancel()
        currentState = null
        mediaSession?.let { session ->
            try {
                session.setPlaybackState(
                    PlaybackStateCompat.Builder()
                        .setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f)
                        .build()
                )
                session.isActive = false
            } catch (_: Exception) {}
        }
        if (isInForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isInForeground = false
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
        hasPendingForegroundStart = false
        stopSelf()
    }
}
