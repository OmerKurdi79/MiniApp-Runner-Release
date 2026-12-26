package com.example.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.theme.MyApplicationTheme
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Isolated fullscreen Media3 ExoPlayer Activity for MiniApp Runner.
 * Supports MP4, MKV, HLS (.m3u8), DASH (.mpd), local files, localhost Termux streams,
 * custom HTTP headers (Referer, User-Agent, Cookie), external subtitles (.srt/.vtt/.ass),
 * audio/subtitle track switching, speed controls, aspect ratio toggle, rotation, and PiP.
 */
@OptIn(UnstableApi::class)
class ExoPlayerActivity : ComponentActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var exoPlayer: ExoPlayer? = null
    private var currentRequest: VideoPlayerRequest? = null
    private var activeMediaItem: MediaItem? = null
    private var pendingStartSeekMs: Long = 0L
    private var lastKnownPositionMs: Long = 0L
    private var recoveryAttempts: Int = 0
    private var pendingRecoveryRunnable: Runnable? = null
    private val inPipState = mutableStateOf(false)
    private val playbackErrorState = mutableStateOf<String?>(null)
    private val isRecoveringState = mutableStateOf(false)

    private val resilienceListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = exoPlayer ?: return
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
                    lastKnownPositionMs = clamped
                    return
                }
                recoveryAttempts = 0
                isRecoveringState.value = false
                playbackErrorState.value = null
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = exoPlayer ?: return
            val item = activeMediaItem
            if (item != null && recoveryAttempts < MAX_RECOVERY_ATTEMPTS && !isFinishing && !isDestroyed) {
                recoveryAttempts++
                val resumePos = when {
                    pendingStartSeekMs > 0L -> pendingStartSeekMs
                    p.currentPosition > 0L -> p.currentPosition
                    else -> lastKnownPositionMs
                }.coerceAtLeast(0L)
                val wasPlaying = p.playWhenReady
                val backoffMs = (1200L * recoveryAttempts).coerceAtMost(3500L)

                Log.w(
                    TAG,
                    "Fullscreen ExoPlayer error (${error.errorCodeName}: ${error.message}); scheduling recovery $recoveryAttempts/$MAX_RECOVERY_ATTEMPTS at ${resumePos}ms"
                )
                isRecoveringState.value = true
                playbackErrorState.value = null
                cancelPendingRecovery()
                val runnable = Runnable {
                    pendingRecoveryRunnable = null
                    val activePlayer = exoPlayer ?: return@Runnable
                    if (isFinishing || isDestroyed) return@Runnable
                    pendingStartSeekMs = resumePos
                    activePlayer.setMediaItem(item)
                    activePlayer.playWhenReady = wasPlaying
                    activePlayer.prepare()
                }
                pendingRecoveryRunnable = runnable
                mainHandler.postDelayed(runnable, backoffMs)
                return
            }

            isRecoveringState.value = false
            playbackErrorState.value = error.localizedMessage ?: error.errorCodeName
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            window.attributes = attrs
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val request = VideoPlayerRequest.fromIntent(intent)
        if (request == null) {
            finish()
            return
        }
        currentRequest = request
        pendingStartSeekMs = request.startPositionMs.coerceAtLeast(0L)
        lastKnownPositionMs = pendingStartSeekMs

        if (request.startInLandscape) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        val player = buildPlayer(request)
        exoPlayer = player

        setContent {
            MyApplicationTheme {
                ExoPlayerScreen(
                    player = player,
                    request = request,
                    isInPip = inPipState.value,
                    externalError = playbackErrorState.value,
                    isRecovering = isRecoveringState.value,
                    onPositionObserved = { pos ->
                        if (pos > 0L) lastKnownPositionMs = pos
                    },
                    onBack = { finish() },
                    onToggleSystemBars = { showBars -> setSystemBarsVisible(showBars) },
                    onEnterPip = { tryEnterPip() },
                    onToggleOrientation = { toggleOrientation() },
                    onRetry = {
                        cancelPendingRecovery()
                        recoveryAttempts = 0
                        playbackErrorState.value = null
                        isRecoveringState.value = false
                        val item = activeMediaItem
                        val resumePos = (player.currentPosition.takeIf { it > 0L } ?: lastKnownPositionMs).coerceAtLeast(0L)
                        pendingStartSeekMs = resumePos
                        if (item != null) {
                            player.setMediaItem(item)
                        }
                        player.playWhenReady = true
                        player.prepare()
                    }
                )
            }
        }
    }

    private fun buildPlayer(request: VideoPlayerRequest): ExoPlayer {
        val okHttpClient = VideoOfflineCacheManager.mediaHttpClient

        val httpFactory = OkHttpDataSource.Factory(okHttpClient).apply {
            val userAgent = request.headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?: DEFAULT_USER_AGENT
            setUserAgent(userAgent)
            if (request.headers.isNotEmpty()) {
                setDefaultRequestProperties(request.headers)
            }
        }

        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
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

        val renderersFactory = NextRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(this)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                val mediaItemBuilder = MediaItem.Builder()
                    .setUri(request.toUri())

                request.inferMediaMimeType()?.let { mime ->
                    mediaItemBuilder.setMimeType(mime)
                }

                request.subtitleUriOrNull()?.let { subUri ->
                    val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
                        .setMimeType(request.inferSubtitleMimeType())
                        .setLanguage(request.subtitleLanguage)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                    mediaItemBuilder.setSubtitleConfigurations(listOf(subtitleConfig))
                }

                val builtItem = mediaItemBuilder.build()
                activeMediaItem = builtItem
                addListener(resilienceListener)
                setMediaItem(builtItem)
                // Ready-Then-Seek: prepare at 0 first; pendingStartSeekMs seeks once STATE_READY fires.
                playWhenReady = true
                prepare()
            }
    }

    private fun cancelPendingRecovery() {
        pendingRecoveryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRecoveryRunnable = null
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

    private fun setSystemBarsVisible(visible: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun toggleOrientation() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun tryEnterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val videoSize = exoPlayer?.videoSize
            val ratio = if (videoSize != null && videoSize.width > 0 && videoSize.height > 0) {
                val raw = videoSize.width.toFloat() / videoSize.height.toFloat()
                val clamped = raw.coerceIn(0.45f, 2.35f)
                Rational((clamped * 1000).toInt(), 1000)
            } else {
                Rational(16, 9)
            }
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(ratio)
                .build()
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enter PiP mode", e)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (exoPlayer?.isPlaying == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            tryEnterPip()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipState.value = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        val isPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!isPip) {
            cancelPendingRecovery()
            exoPlayer?.pause()
        }
    }

    override fun onDestroy() {
        cancelPendingRecovery()
        exoPlayer?.removeListener(resilienceListener)
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ExoPlayerActivity"
        private const val MAX_RECOVERY_ATTEMPTS = 3
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun launch(context: Context, request: VideoPlayerRequest): Boolean {
            return try {
                val intent = Intent(context, ExoPlayerActivity::class.java).apply {
                    request.writeToIntent(this)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Unable to launch ExoPlayerActivity", e)
                false
            }
        }
    }
}

private data class SelectableTrackOption(
    val id: String,
    val label: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val isSelected: Boolean,
    val isOffOption: Boolean = false
)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExoPlayerScreen(
    player: ExoPlayer,
    request: VideoPlayerRequest,
    isInPip: Boolean,
    externalError: String?,
    isRecovering: Boolean,
    onPositionObserved: (Long) -> Unit,
    onBack: () -> Unit,
    onToggleSystemBars: (Boolean) -> Unit,
    onEnterPip: () -> Unit,
    onToggleOrientation: () -> Unit,
    onRetry: () -> Unit
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var isBuffering by remember { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
    var durationMs by remember { mutableLongStateOf(player.duration.coerceAtLeast(0L)) }
    var positionMs by remember { mutableLongStateOf(player.currentPosition.coerceAtLeast(0L)) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTracksSheet by remember { mutableStateOf(false) }
    var seekFeedbackText by remember { mutableStateOf<String?>(null) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var currentTracks by remember { mutableStateOf(player.currentTracks) }

    val playbackError = externalError
    val effectiveBuffering = isBuffering || isRecovering
    val effectiveControlsVisible = controlsVisible && !isInPip && playbackError == null

    LaunchedEffect(effectiveControlsVisible) {
        onToggleSystemBars(effectiveControlsVisible)
    }

    LaunchedEffect(effectiveControlsVisible, isPlaying, interactionNonce, showSpeedSheet, showTracksSheet) {
        if (effectiveControlsVisible && isPlaying && !showSpeedSheet && !showTracksSheet) {
            delay(4000L)
            controlsVisible = false
        }
    }

    LaunchedEffect(seekFeedbackText) {
        if (seekFeedbackText != null) {
            delay(750L)
            seekFeedbackText = null
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = player.duration.coerceAtLeast(0L)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                currentTracks = tracks
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(player, isPlaying, effectiveControlsVisible, isScrubbing) {
        if (!isScrubbing) {
            val curPos = player.currentPosition.coerceAtLeast(0L)
            positionMs = curPos
            onPositionObserved(curPos)
            val dur = player.duration
            if (dur > 0L) durationMs = dur
        }
        while (isPlaying && effectiveControlsVisible && !isScrubbing) {
            delay(350L)
            val curPos = player.currentPosition.coerceAtLeast(0L)
            positionMs = curPos
            onPositionObserved(curPos)
            val dur = player.duration
            if (dur > 0L) durationMs = dur
        }
    }

    val resizeLabel = when (resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> stringResource(R.string.player_resize_fill)
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> stringResource(R.string.player_resize_zoom)
        else -> stringResource(R.string.player_resize_fit)
    }

    val displayTitle = request.title.ifBlank { stringResource(R.string.video_player_title) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            interactionNonce++
                        },
                        onDoubleTap = { offset ->
                            val width = size.width.coerceAtLeast(1)
                            if (offset.x < width / 2f) {
                                val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                player.seekTo(target)
                                positionMs = target
                                seekFeedbackText = "-10s"
                            } else {
                                val maxDur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                val target = (player.currentPosition + 10_000L).coerceAtMost(maxDur)
                                player.seekTo(target)
                                positionMs = target
                                seekFeedbackText = "+10s"
                            }
                            interactionNonce++
                        }
                    )
                },
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    this.player = player
                    this.resizeMode = resizeMode
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
            }
        )

        // Center buffering spinner
        if (effectiveBuffering && playbackError == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp
            )
        }

        // Double-tap seek feedback pill
        AnimatedVisibility(
            visible = seekFeedbackText != null && !isInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.Black.copy(alpha = 0.72f)
            ) {
                Text(
                    text = seekFeedbackText.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
        }

        // Player Controls Overlay
        AnimatedVisibility(
            visible = effectiveControlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top gradient bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.82f), Color.Transparent)
                            )
                        )
                        .windowInsetsPadding(
                            WindowInsets.systemBars
                                .union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        )
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("player_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.player_back),
                            tint = Color.White
                        )
                    }

                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp)
                    )

                    IconButton(
                        onClick = {
                            showTracksSheet = true
                            interactionNonce++
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("player_tracks_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ClosedCaption,
                            contentDescription = stringResource(R.string.player_tracks),
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            showSpeedSheet = true
                            interactionNonce++
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("player_speed_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = stringResource(R.string.player_speed),
                            tint = if (playbackSpeed != 1.0f) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            resizeMode = when (resizeMode) {
                                AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                            interactionNonce++
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("player_resize_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AspectRatio,
                            contentDescription = "${stringResource(R.string.player_resize)}: $resizeLabel",
                            tint = Color.White
                        )
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        IconButton(
                            onClick = {
                                onEnterPip()
                                interactionNonce++
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("player_pip_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PictureInPictureAlt,
                                contentDescription = stringResource(R.string.player_pip),
                                tint = Color.White
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            onToggleOrientation()
                            interactionNonce++
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("player_rotate_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ScreenRotation,
                            contentDescription = stringResource(R.string.player_rotate),
                            tint = Color.White
                        )
                    }
                }

                // Center Transport Controls
                if (!effectiveBuffering) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                player.seekTo(target)
                                positionMs = target
                                interactionNonce++
                            },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .testTag("player_rewind_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Replay10,
                                contentDescription = stringResource(R.string.player_rewind),
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    if (player.playbackState == Player.STATE_ENDED) {
                                        player.seekTo(0L)
                                    }
                                    player.play()
                                }
                                interactionNonce++
                            },
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f))
                                .testTag("player_play_pause_button")
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = stringResource(
                                    if (isPlaying) R.string.player_pause else R.string.player_play
                                ),
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(36.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                val maxDur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                val target = (player.currentPosition + 10_000L).coerceAtMost(maxDur)
                                player.seekTo(target)
                                positionMs = target
                                interactionNonce++
                            },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .testTag("player_forward_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Forward10,
                                contentDescription = stringResource(R.string.player_forward),
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                }

                // Bottom Timeline Bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                            )
                        )
                        .windowInsetsPadding(
                            WindowInsets.systemBars
                                .union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    val displayedPos = if (isScrubbing) scrubPositionMs else positionMs
                    val maxSlider = durationMs.coerceAtLeast(1L).toFloat()
                    val sliderVal = displayedPos.coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatTimeMs(displayedPos),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                        Text(
                            text = "$resizeLabel  •  ${formatSpeed(playbackSpeed)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                        Text(
                            text = if (durationMs > 0L) formatTimeMs(durationMs) else "--:--",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }

                    Slider(
                        value = sliderVal,
                        onValueChange = { value ->
                            isScrubbing = true
                            scrubPositionMs = value.toLong()
                            interactionNonce++
                        },
                        onValueChangeFinished = {
                            player.seekTo(scrubPositionMs)
                            positionMs = scrubPositionMs
                            isScrubbing = false
                            interactionNonce++
                        },
                        valueRange = 0f..maxSlider,
                        enabled = durationMs > 0L,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("player_seek_slider")
                    )
                }
            }
        }

        // Error overlay
        if (playbackError != null && !isInPip) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.88f))
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = stringResource(R.string.player_error_title),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = stringResource(R.string.player_error_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = playbackError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = {
                                onRetry()
                            },
                            modifier = Modifier.testTag("player_retry_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.player_retry))
                        }
                        Button(
                            onClick = onBack,
                            modifier = Modifier.testTag("player_error_close_button")
                        ) {
                            Text(text = stringResource(R.string.player_close))
                        }
                    }
                }
            }
        }

        // Speed Picker Bottom Sheet
        if (showSpeedSheet) {
            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
            ModalBottomSheet(
                onDismissRequest = { showSpeedSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.player_speed),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    speeds.forEach { spd ->
                        val selected = spd == playbackSpeed
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    playbackSpeed = spd
                                    player.playbackParameters = PlaybackParameters(spd)
                                    showSpeedSheet = false
                                }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = formatSpeed(spd),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }

        // Audio & Subtitle Track Picker Bottom Sheet
        if (showTracksSheet) {
            val offLabel = stringResource(R.string.player_track_off)
            val audioOptions = remember(currentTracks) {
                collectTrackOptions(currentTracks, C.TRACK_TYPE_AUDIO, includeOff = false, offLabel = offLabel)
            }
            val textOptions = remember(currentTracks) {
                collectTrackOptions(currentTracks, C.TRACK_TYPE_TEXT, includeOff = true, offLabel = offLabel)
            }

            ModalBottomSheet(
                onDismissRequest = { showTracksSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    item {
                        Text(
                            text = stringResource(R.string.player_subtitles),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    if (textOptions.size <= 1) {
                        item {
                            Text(
                                text = stringResource(R.string.player_no_tracks),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    } else {
                        items(textOptions, key = { it.id }) { option ->
                            TrackOptionRow(
                                option = option,
                                onClick = {
                                    applyTrackOption(player, C.TRACK_TYPE_TEXT, option)
                                    showTracksSheet = false
                                }
                            )
                        }
                    }

                    item {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        Text(
                            text = stringResource(R.string.player_audio_tracks),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    if (audioOptions.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.player_no_tracks),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    } else {
                        items(audioOptions, key = { it.id }) { option ->
                            TrackOptionRow(
                                option = option,
                                onClick = {
                                    applyTrackOption(player, C.TRACK_TYPE_AUDIO, option)
                                    showTracksSheet = false
                                }
                            )
                        }
                    }
                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun TrackOptionRow(
    option: SelectableTrackOption,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (option.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
        if (option.isSelected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun collectTrackOptions(
    tracks: Tracks,
    trackType: Int,
    includeOff: Boolean,
    offLabel: String
): List<SelectableTrackOption> {
    val result = mutableListOf<SelectableTrackOption>()
    var anySelected = false
    var counter = 1

    for ((groupIdx, group) in tracks.groups.withIndex()) {
        if (group.type != trackType) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val selected = group.isTrackSelected(i)
            if (selected) anySelected = true
            val lang = format.language?.takeIf { it.isNotBlank() && it != "und" }
                ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
            val labelParts = listOfNotNull(
                format.label?.takeIf { it.isNotBlank() },
                lang
            ).distinct()
            val label = labelParts.joinToString(" • ").ifBlank { "Track $counter" }
            result.add(
                SelectableTrackOption(
                    id = "${trackType}_${groupIdx}_$i",
                    label = label,
                    group = group,
                    trackIndex = i,
                    isSelected = selected
                )
            )
            counter++
        }
    }

    if (includeOff) {
        result.add(
            0,
            SelectableTrackOption(
                id = "${trackType}_off",
                label = offLabel,
                group = null,
                trackIndex = -1,
                isSelected = !anySelected,
                isOffOption = true
            )
        )
    }
    return result
}

@OptIn(UnstableApi::class)
private fun applyTrackOption(
    player: ExoPlayer,
    trackType: Int,
    option: SelectableTrackOption
) {
    val builder = player.trackSelectionParameters.buildUpon()
    if (option.isOffOption || option.group == null) {
        builder.setTrackTypeDisabled(trackType, true)
    } else {
        builder.setTrackTypeDisabled(trackType, false)
        builder.setOverrideForType(
            TrackSelectionOverride(option.group.mediaTrackGroup, listOf(option.trackIndex))
        )
    }
    player.trackSelectionParameters = builder.build()
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private fun formatSpeed(speed: Float): String {
    return if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}.0x"
    } else {
        "${speed}x"
    }
}
