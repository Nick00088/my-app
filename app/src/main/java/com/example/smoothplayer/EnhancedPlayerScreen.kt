package com.example.smoothplayer

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.delay
import java.util.Locale

private enum class EnhancerPreset(
    val label: String,
    val sharpness: Float,
    val contrast: Float,
    val brightness: Float
) {
    NATURAL("Natural", 0.15f, 1.05f, 0.00f),
    CRISP_DETAIL("Crisp Detail", 0.55f, 1.18f, 0.03f),
    CINEMA("Cinema", 0.25f, 1.24f, -0.03f)
}

private enum class SubtitleStylePreset(val label: String) {
    DEFAULT("Default"),
    HIGH_CONTRAST_YELLOW("High Contrast Yellow"),
    SOFT_DIM("Soft Dim");

    fun toCaptionStyleCompat(): CaptionStyleCompat {
        return when (this) {
            DEFAULT -> CaptionStyleCompat(
                AndroidColor.WHITE,
                AndroidColor.argb(153, 0, 0, 0),
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                AndroidColor.argb(204, 0, 0, 0),
                Typeface.SANS_SERIF
            )
            HIGH_CONTRAST_YELLOW -> CaptionStyleCompat(
                AndroidColor.parseColor("#FFEB3B"),
                AndroidColor.argb(230, 0, 0, 0),
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                AndroidColor.BLACK,
                Typeface.DEFAULT_BOLD
            )
            SOFT_DIM -> CaptionStyleCompat(
                AndroidColor.parseColor("#E4E4E7"),
                AndroidColor.argb(102, 9, 9, 11),
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                AndroidColor.argb(128, 0, 0, 0),
                Typeface.SANS_SERIF
            )
        }
    }
}

private enum class SeekSide {
    LEFT,
    RIGHT
}

private data class TrackOption(
    val label: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val isSelected: Boolean
)

private val PLAYBACK_SPEEDS = listOf(0.5f, 1.0f, 1.5f, 2.0f)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatSpeedLabel(speed: Float): String {
    return if (speed % 1f == 0f) {
        "${speed.toInt()}x"
    } else {
        "${speed}x"
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format("%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%02d:%02d", minutes, seconds)
    }
}

private fun formatOffsetSec(offsetMs: Long): String {
    val sign = if (offsetMs >= 0L) "+" else "-"
    val absSec = kotlin.math.abs(offsetMs) / 1000.0
    return "$sign${String.format("%.1f", absSec)}s"
}

private fun buildMediaItem(videoUri: Uri, subtitleUri: Uri?): MediaItem {
    val builder = MediaItem.Builder().setUri(videoUri)
    if (subtitleUri != null) {
        val subConfig = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        builder.setSubtitleConfigurations(listOf(subConfig))
    }
    return builder.build()
}

private fun buildTrackOptions(
    tracks: Tracks,
    @C.TrackType trackType: Int,
    includeOffOption: Boolean,
    fallbackPrefix: String
): List<TrackOption> {
    val options = mutableListOf<TrackOption>()
    var anyTrackSelected = false
    var counter = 1

    for (group in tracks.groups) {
        if (group.type == trackType) {
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val lang = format.language?.takeIf { it.isNotBlank() }?.let { code ->
                    val locale = Locale.forLanguageTag(code)
                    locale.getDisplayLanguage(locale).takeIf { it.isNotBlank() } ?: code
                }
                val title = format.label?.takeIf { it.isNotBlank() }
                val baseLabel = when {
                    title != null && lang != null && !title.contains(lang, ignoreCase = true) ->
                        "$title ($lang)"
                    title != null -> title
                    lang != null -> lang
                    else -> "$fallbackPrefix #$counter"
                }
                val channelInfo = if (trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
                    " • ${format.channelCount}ch"
                } else {
                    ""
                }
                val selected = group.isTrackSelected(i)
                if (selected) {
                    anyTrackSelected = true
                }
                options.add(
                    TrackOption(
                        label = "$baseLabel$channelInfo",
                        group = group,
                        trackIndex = i,
                        isSelected = selected
                    )
                )
                counter++
            }
        }
    }

    if (includeOffOption) {
        options.add(
            0,
            TrackOption(
                label = "Off",
                group = null,
                trackIndex = -1,
                isSelected = !anyTrackSelected
            )
        )
    }

    return options
}

@Composable
private fun VideoViewportWithSubtitles(
    exoPlayer: ExoPlayer,
    activeCues: List<Cue>,
    subtitleFontScale: Float,
    subtitleOffsetMs: Long,
    subtitleStyle: SubtitleStylePreset,
    currentPosMs: Long,
    showEmptyPrompt: Boolean,
    seekEnabled: Boolean,
    onSingleTap: (() -> Unit)? = null,
    onDoubleTapSeek: (SeekSide, Long) -> Unit,
    onSurfaceViewCreated: (GLSurfaceView) -> Unit,
    onRendererCreated: (VideoSharpenRenderer) -> Unit,
    modifier: Modifier = Modifier
) {
    val effectivePosMs = currentPosMs + subtitleOffsetMs
    val visibleCues = remember(activeCues, subtitleOffsetMs, effectivePosMs) {
        if (activeCues.isEmpty()) {
            emptyList()
        } else if (subtitleOffsetMs == 0L) {
            activeCues
        } else {
            activeCues.filter { cue ->
                val startMs = cue.startTimeUs / 1000L
                val endMs = cue.endTimeUs / 1000L
                val hasTiming = startMs > 0L || endMs > 0L
                !hasTiming || (effectivePosMs >= startMs && (endMs <= 0L || effectivePosMs <= endMs))
            }
        }
    }

    var seekFeedbackSide by remember { mutableStateOf<SeekSide?>(null) }
    var seekFeedbackText by remember { mutableStateOf("") }
    var feedbackTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(feedbackTrigger) {
        if (feedbackTrigger > 0) {
            delay(550L)
            seekFeedbackSide = null
        }
    }

    Box(
        modifier = modifier
            .background(Color.Black)
            .pointerInput(seekEnabled, onSingleTap) {
                if (!seekEnabled && onSingleTap == null) return@pointerInput
                detectTapGestures(
                    onTap = {
                        onSingleTap?.invoke()
                    },
                    onDoubleTap = { offset ->
                        if (!seekEnabled) return@detectTapGestures
                        val isLeft = offset.x < size.width / 2f
                        val deltaMs = if (isLeft) -10_000L else 10_000L
                        val side = if (isLeft) SeekSide.LEFT else SeekSide.RIGHT
                        onDoubleTapSeek(side, deltaMs)
                        seekFeedbackSide = side
                        seekFeedbackText = if (isLeft) "-10s" else "+10s"
                        feedbackTrigger++
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(2)
                    val r = VideoSharpenRenderer(exoPlayer) { surface ->
                        exoPlayer.setVideoSurface(surface)
                    }
                    onRendererCreated(r)
                    setRenderer(r)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    onSurfaceViewCreated(this)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (visibleCues.isNotEmpty()) {
            AndroidView(
                factory = { ctx ->
                    SubtitleView(ctx).apply {
                        isClickable = false
                        setApplyEmbeddedStyles(false)
                        setStyle(subtitleStyle.toCaptionStyleCompat())
                        setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleFontScale)
                        setCues(visibleCues)
                    }
                },
                update = { subtitleView ->
                    subtitleView.isClickable = false
                    subtitleView.setApplyEmbeddedStyles(false)
                    subtitleView.setStyle(subtitleStyle.toCaptionStyleCompat())
                    subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleFontScale)
                    subtitleView.setCues(visibleCues)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }

        if (seekFeedbackSide != null) {
            Box(
                modifier = Modifier
                    .align(
                        if (seekFeedbackSide == SeekSide.LEFT) {
                            Alignment.CenterStart
                        } else {
                            Alignment.CenterEnd
                        }
                    )
                    .padding(horizontal = 24.dp)
                    .background(Color(0xAA09090B), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = seekFeedbackText,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White
                )
            }
        }

        if (showEmptyPrompt) {
            Text("Koi video select karein", color = Color.Gray)
        }
    }
}

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_PIP_PLAY_PAUSE = "com.example.smoothplayer.ACTION_PIP_PLAY_PAUSE"
    }

    var onPipChangedCallback: ((Boolean) -> Unit)? = null
    var onPipPlayPauseCallback: (() -> Unit)? = null

    private var isReceiverRegistered = false

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_PLAY_PAUSE) {
                onPipPlayPauseCallback?.invoke()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                pipControlReceiver,
                IntentFilter(ACTION_PIP_PLAY_PAUSE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isReceiverRegistered = true
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EnhancedPlayerScreen()
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        onPipChangedCallback?.invoke(isInPictureInPictureMode)
    }

    override fun onDestroy() {
        if (isReceiverRegistered) {
            unregisterReceiver(pipControlReceiver)
            isReceiverRegistered = false
        }
        onPipChangedCallback = null
        onPipPlayPauseCallback = null
        super.onDestroy()
    }
}

@Composable
fun EnhancedPlayerScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainActivity = remember(context) { context.findActivity() as? MainActivity }

    var videoUri by remember { mutableStateOf<Uri?>(null) }
    var externalSubtitleUri by remember { mutableStateOf<Uri?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isLooping by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var fullscreenControlsVisible by remember { mutableStateOf(true) }
    var fullscreenAutoHideKey by remember { mutableIntStateOf(0) }
    var isInPipMode by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mainActivity?.isInPictureInPictureMode == true
            } else {
                false
            }
        )
    }
    var showTracksDialog by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }
    var videoInfoText by remember { mutableStateOf("") }
    var aspectRatio by remember { mutableStateOf(Rational(16, 9)) }
    var currentTracks by remember { mutableStateOf(Tracks.EMPTY) }
    var activeCues by remember { mutableStateOf<List<Cue>>(emptyList()) }
    var subtitleFontScale by remember { mutableStateOf(1.0f) }
    var subtitleOffsetMs by remember { mutableStateOf(0L) }
    var subtitleStyle by remember { mutableStateOf(SubtitleStylePreset.DEFAULT) }

    var enhancerEnabled by remember { mutableStateOf(true) }
    var selectedPreset by remember { mutableStateOf<EnhancerPreset?>(EnhancerPreset.CRISP_DETAIL) }
    var sharpness by remember { mutableStateOf(EnhancerPreset.CRISP_DETAIL.sharpness) }
    var contrast by remember { mutableStateOf(EnhancerPreset.CRISP_DETAIL.contrast) }
    var brightness by remember { mutableStateOf(EnhancerPreset.CRISP_DETAIL.brightness) }

    var splitEnabled by remember { mutableStateOf(true) }
    var splitPosition by remember { mutableStateOf(0.5f) }

    var glSurfaceView by remember { mutableStateOf<GLSurfaceView?>(null) }
    var renderer by remember { mutableStateOf<VideoSharpenRenderer?>(null) }

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            setPlaybackSpeed(1.0f)
            volume = 1f
        }
    }

    fun bumpFullscreenControls() {
        fullscreenControlsVisible = true
        fullscreenAutoHideKey++
    }

    fun exitFullscreen() {
        isFullscreen = false
        fullscreenControlsVisible = true
    }

    fun togglePlayPause() {
        if (videoUri == null) return
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        bumpFullscreenControls()
    }

    fun buildPipParams(playing: Boolean, ratio: Rational): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val act = mainActivity ?: return null
        val clampedRatio = ratio.toFloat().coerceIn(0.42f, 2.39f)
        val safeRational = Rational(
            (clampedRatio * 1000).toInt().coerceAtLeast(420),
            1000
        )

        val intent = Intent(MainActivity.ACTION_PIP_PLAY_PAUSE).setPackage(act.packageName)
        val pendingIntent = PendingIntent.getBroadcast(
            act,
            if (playing) 101 else 102,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val iconRes = if (playing) {
            android.R.drawable.ic_media_pause
        } else {
            android.R.drawable.ic_media_play
        }
        val title = if (playing) "Pause" else "Play"
        val remoteAction = RemoteAction(
            Icon.createWithResource(act, iconRes),
            title,
            title,
            pendingIntent
        )

        return PictureInPictureParams.Builder()
            .setAspectRatio(safeRational)
            .setActions(listOf(remoteAction))
            .build()
    }

    DisposableEffect(mainActivity) {
        mainActivity?.onPipChangedCallback = { pipActive ->
            isInPipMode = pipActive
            if (pipActive) {
                exitFullscreen()
                showTracksDialog = false
            }
        }
        mainActivity?.onPipPlayPauseCallback = {
            togglePlayPause()
        }
        onDispose {
            if (mainActivity?.onPipChangedCallback != null) {
                mainActivity.onPipChangedCallback = null
            }
            if (mainActivity?.onPipPlayPauseCallback != null) {
                mainActivity.onPipPlayPauseCallback = null
            }
        }
    }

    LaunchedEffect(isPlaying, isInPipMode, aspectRatio) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPipMode) {
            buildPipParams(isPlaying, aspectRatio)?.let { params ->
                mainActivity?.setPictureInPictureParams(params)
            }
        }
    }

    LaunchedEffect(isFullscreen, fullscreenControlsVisible, isPlaying, isSeeking, fullscreenAutoHideKey) {
        if (isFullscreen && fullscreenControlsVisible && isPlaying && !isSeeking) {
            delay(4000L)
            fullscreenControlsVisible = false
        }
    }

    BackHandler(enabled = isFullscreen && !isInPipMode) {
        exitFullscreen()
    }

    fun applyPreset(preset: EnhancerPreset) {
        enhancerEnabled = true
        selectedPreset = preset
        sharpness = preset.sharpness
        contrast = preset.contrast
        brightness = preset.brightness
    }

    fun seekByMs(deltaMs: Long) {
        if (videoUri == null) return
        val maxPos = if (durationMs > 0L) durationMs else exoPlayer.duration.coerceAtLeast(0L)
        val targetPos = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, maxPos)
        currentPosMs = targetPos
        exoPlayer.seekTo(targetPos)
        if (isFullscreen) bumpFullscreenControls()
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed
        exoPlayer.setPlaybackSpeed(speed)
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        exoPlayer.volume = if (muted) 0f else 1f
    }

    fun toggleMute() {
        setMuted(!isMuted)
    }

    fun setLooping(loop: Boolean) {
        isLooping = loop
        exoPlayer.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun toggleLoop() {
        setLooping(!isLooping)
    }

    fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val act = mainActivity ?: return
            val params = buildPipParams(exoPlayer.isPlaying, aspectRatio) ?: return
            act.enterPictureInPictureMode(params)
        }
    }

    fun adjustSubtitleOffset(deltaMs: Long) {
        subtitleOffsetMs = (subtitleOffsetMs + deltaMs).coerceIn(-5000L, 5000L)
    }

    fun selectAudioTrack(option: TrackOption) {
        val group = option.group ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
    }

    fun selectSubtitleTrack(option: TrackOption) {
        val builder = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)

        if (option.group == null || option.trackIndex < 0) {
            activeCues = emptyList()
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .addOverride(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex))
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun applyExternalSubtitle(subUri: Uri) {
        val currentVid = videoUri ?: return
        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val shouldPlay = exoPlayer.playWhenReady
        externalSubtitleUri = subUri
        activeCues = emptyList()
        exoPlayer.setMediaItem(buildMediaItem(currentVid, subUri), resumePos)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        exoPlayer.playWhenReady = shouldPlay
        exoPlayer.prepare()
    }

    fun resetAll() {
        applyPreset(EnhancerPreset.CRISP_DETAIL)
        splitEnabled = true
        splitPosition = 0.5f
        setPlaybackSpeed(1.0f)
        setMuted(false)
        setLooping(false)
        subtitleFontScale = 1.0f
        subtitleOffsetMs = 0L
        subtitleStyle = SubtitleStylePreset.DEFAULT
        exitFullscreen()
        showTracksDialog = false
        isSeeking = false
        currentPosMs = 0L
        externalSubtitleUri = null
        activeCues = emptyList()
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        if (videoUri != null) {
            exoPlayer.setMediaItem(buildMediaItem(videoUri!!, null), 0L)
            exoPlayer.prepare()
            exoPlayer.seekTo(0L)
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && exoPlayer.duration > 0) {
                    durationMs = exoPlayer.duration
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                currentTracks = tracks
            }

            override fun onCues(cueGroup: CueGroup) {
                activeCues = cueGroup.cues
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val rot = videoSize.unappliedRotationDegrees
                    val (dispW, dispH) = if (rot == 90 || rot == 270) {
                        videoSize.height to videoSize.width
                    } else {
                        videoSize.width to videoSize.height
                    }
                    videoInfoText = "${dispW}x${dispH} • rot ${rot}°"
                    aspectRatio = Rational(dispW.coerceAtLeast(1), dispH.coerceAtLeast(1))
                }
            }
        }
        exoPlayer.addListener(listener)
        currentTracks = exoPlayer.currentTracks
        activeCues = exoPlayer.currentCues.cues

        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    LaunchedEffect(exoPlayer, isPlaying, isSeeking) {
        while (isPlaying) {
            if (!isSeeking) {
                currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                if (exoPlayer.duration > 0) {
                    durationMs = exoPlayer.duration
                }
            }
            delay(250L)
        }
    }

    LaunchedEffect(videoUri) {
        videoUri?.let { uri ->
            externalSubtitleUri = null
            activeCues = emptyList()
            subtitleOffsetMs = 0L
            currentPosMs = 0L
            durationMs = 0L
            currentTracks = Tracks.EMPTY
            exoPlayer.setMediaItem(buildMediaItem(uri, null))
            exoPlayer.setPlaybackSpeed(playbackSpeed)
            exoPlayer.volume = if (isMuted) 0f else 1f
            exoPlayer.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }
    }

    LaunchedEffect(
        renderer,
        enhancerEnabled,
        sharpness,
        contrast,
        brightness,
        splitEnabled,
        splitPosition
    ) {
        renderer?.apply {
            this.enhancerEnabled = enhancerEnabled
            this.sharpness = sharpness
            this.contrast = contrast
            this.brightness = brightness
            this.splitEnabled = splitEnabled
            this.splitPosition = splitPosition
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        (mainActivity?.isInPictureInPictureMode == true)
                    glSurfaceView?.onPause()
                    if (!inPip) {
                        exoPlayer.pause()
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    glSurfaceView?.onResume()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    exoPlayer.clearVideoSurface()
                    renderer?.release()
                    exoPlayer.release()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.clearVideoSurface()
            renderer?.release()
            exoPlayer.release()
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            videoUri = it
        }
    }

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            applyExternalSubtitle(it)
            showTracksDialog = false
        }
    }

    val safeDurationMs = durationMs.coerceAtLeast(1L)
    val audioOptions = remember(currentTracks) {
        buildTrackOptions(
            tracks = currentTracks,
            trackType = C.TRACK_TYPE_AUDIO,
            includeOffOption = false,
            fallbackPrefix = "Audio"
        )
    }
    val subtitleOptions = remember(currentTracks) {
        buildTrackOptions(
            tracks = currentTracks,
            trackType = C.TRACK_TYPE_TEXT,
            includeOffOption = true,
            fallbackPrefix = "Subtitle"
        )
    }

    if (isInPipMode) {
        VideoViewportWithSubtitles(
            exoPlayer = exoPlayer,
            activeCues = activeCues,
            subtitleFontScale = subtitleFontScale,
            subtitleOffsetMs = subtitleOffsetMs,
            subtitleStyle = subtitleStyle,
            currentPosMs = currentPosMs,
            showEmptyPrompt = false,
            seekEnabled = false,
            onDoubleTapSeek = { _, _ -> },
            onSurfaceViewCreated = { glSurfaceView = it },
            onRendererCreated = { renderer = it },
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    if (showTracksDialog) {
        AlertDialog(
            onDismissRequest = { showTracksDialog = false },
            title = { Text("Audio & Subtitles") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Audio Tracks",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color(0xFF38BDF8)
                    )
                    if (audioOptions.isEmpty()) {
                        Text(
                            text = "Koi audio track nahi mila",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFA1A1AA)
                        )
                    } else {
                        audioOptions.forEach { option ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectAudioTrack(option)
                                        showTracksDialog = false
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = option.isSelected,
                                    onClick = {
                                        selectAudioTrack(option)
                                        showTracksDialog = false
                                    }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = Color(0xFF27272A))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Subtitles",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFF38BDF8)
                        )
                        OutlinedButton(
                            onClick = {
                                subtitlePicker.launch(
                                    arrayOf("application/x-subrip", "text/srt", "text/plain", "*/*")
                                )
                            },
                            enabled = videoUri != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Load .SRT", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (externalSubtitleUri != null) {
                        Text(
                            text = "External SRT loaded",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF4ADE80)
                        )
                    }

                    Text(
                        text = "Subtitle Style",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SubtitleStylePreset.entries.forEach { stylePreset ->
                            val isSelected = subtitleStyle == stylePreset
                            val shortName = when (stylePreset) {
                                SubtitleStylePreset.DEFAULT -> "Default"
                                SubtitleStylePreset.HIGH_CONTRAST_YELLOW -> "Yellow"
                                SubtitleStylePreset.SOFT_DIM -> "Soft Dim"
                            }
                            if (isSelected) {
                                Button(
                                    onClick = { subtitleStyle = stylePreset },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                                ) {
                                    Text(shortName, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { subtitleStyle = stylePreset },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                                ) {
                                    Text(shortName, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    Text(
                        text = "Font Size: ${String.format("%.2f", subtitleFontScale)}x",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = subtitleFontScale,
                        onValueChange = { subtitleFontScale = it },
                        valueRange = 0.75f..1.60f
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sync Offset: ${formatOffsetSec(subtitleOffsetMs)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { adjustSubtitleOffset(-500L) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("-0.5s", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(
                                onClick = { adjustSubtitleOffset(500L) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("+0.5s", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = { subtitleOffsetMs = 0L },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("0s", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    if (subtitleOptions.size <= 1) {
                        Text(
                            text = "Koi embedded subtitle nahi mila",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFA1A1AA)
                        )
                    }
                    subtitleOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectSubtitleTrack(option)
                                    showTracksDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option.isSelected,
                                onClick = {
                                    selectSubtitleTrack(option)
                                    showTracksDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTracksDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    if (isFullscreen) {
        Box(modifier = Modifier.fillMaxSize()) {
            VideoViewportWithSubtitles(
                exoPlayer = exoPlayer,
                activeCues = activeCues,
                subtitleFontScale = subtitleFontScale,
                subtitleOffsetMs = subtitleOffsetMs,
                subtitleStyle = subtitleStyle,
                currentPosMs = currentPosMs,
                showEmptyPrompt = false,
                seekEnabled = videoUri != null,
                onSingleTap = {
                    fullscreenControlsVisible = !fullscreenControlsVisible
                    if (fullscreenControlsVisible) {
                        fullscreenAutoHideKey++
                    }
                },
                onDoubleTapSeek = { _, delta -> seekByMs(delta) },
                onSurfaceViewCreated = { glSurfaceView = it },
                onRendererCreated = { renderer = it },
                modifier = Modifier.fillMaxSize()
            )

            if (fullscreenControlsVisible) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color(0xCC09090B))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Slider(
                            value = currentPosMs.toFloat().coerceIn(0f, safeDurationMs.toFloat()),
                            onValueChange = {
                                isSeeking = true
                                currentPosMs = it.toLong()
                                bumpFullscreenControls()
                            },
                            onValueChangeFinished = {
                                exoPlayer.seekTo(currentPosMs)
                                isSeeking = false
                                bumpFullscreenControls()
                            },
                            valueRange = 0f..safeDurationMs.toFloat(),
                            enabled = videoUri != null && durationMs > 0L,
                            modifier = Modifier.weight(1f)
                        )

                        Text(
                            text = "${formatTimeMs(currentPosMs)} / ${formatTimeMs(durationMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFE4E4E7),
                            maxLines = 1
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { seekByMs(-10_000L) },
                            enabled = videoUri != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("-10s", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }

                        Button(
                            onClick = { togglePlayPause() },
                            enabled = videoUri != null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(if (isPlaying) "Pause" else "Play", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }

                        OutlinedButton(
                            onClick = { seekByMs(10_000L) },
                            enabled = videoUri != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("+10s", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        OutlinedButton(
                            onClick = { exitFullscreen() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Exit Fullscreen", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF09090B))
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "GL Enhancer Video Player",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1
                )
                if (videoInfoText.isNotEmpty()) {
                    Text(
                        text = videoInfoText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8),
                        maxLines = 1
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { showTracksDialog = true },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Tracks", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { resetAll() },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Reset", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = { videoPicker.launch(arrayOf("video/*")) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Pick Video", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        VideoViewportWithSubtitles(
            exoPlayer = exoPlayer,
            activeCues = activeCues,
            subtitleFontScale = subtitleFontScale,
            subtitleOffsetMs = subtitleOffsetMs,
            subtitleStyle = subtitleStyle,
            currentPosMs = currentPosMs,
            showEmptyPrompt = videoUri == null,
            seekEnabled = videoUri != null,
            onDoubleTapSeek = { _, delta -> seekByMs(delta) },
            onSurfaceViewCreated = { glSurfaceView = it },
            onRendererCreated = { renderer = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
        )

        // Transport Buttons: -10s, Play/Pause, +10s, Loop, Mute/Unmute, PiP, Fullscreen
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { seekByMs(-10_000L) },
                enabled = videoUri != null,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("-10s", maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }

            Button(
                onClick = { togglePlayPause() },
                enabled = videoUri != null,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(if (isPlaying) "Pause" else "Play", maxLines = 1)
            }

            OutlinedButton(
                onClick = { seekByMs(10_000L) },
                enabled = videoUri != null,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("+10s", maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }

            if (isLooping) {
                Button(
                    onClick = { toggleLoop() },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Loop On", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                OutlinedButton(
                    onClick = { toggleLoop() },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Loop", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (isMuted) {
                Button(
                    onClick = { toggleMute() },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Unmute", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                OutlinedButton(
                    onClick = { toggleMute() },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("Mute", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                OutlinedButton(
                    onClick = { enterPipMode() },
                    enabled = videoUri != null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("PiP", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            OutlinedButton(
                onClick = {
                    isFullscreen = true
                    bumpFullscreenControls()
                },
                enabled = videoUri != null,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Full", maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
        }

        // Playback Speed Buttons: 0.5x, 1x, 1.5x, 2x
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PLAYBACK_SPEEDS.forEach { speed ->
                val isSelected = playbackSpeed == speed
                if (isSelected) {
                    Button(
                        onClick = { setPlaybackSpeed(speed) },
                        enabled = videoUri != null,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text(formatSpeedLabel(speed), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    OutlinedButton(
                        onClick = { setPlaybackSpeed(speed) },
                        enabled = videoUri != null,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text(formatSpeedLabel(speed), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Seek Bar + Timestamp
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Slider(
                value = currentPosMs.toFloat().coerceIn(0f, safeDurationMs.toFloat()),
                onValueChange = {
                    isSeeking = true
                    currentPosMs = it.toLong()
                },
                onValueChangeFinished = {
                    exoPlayer.seekTo(currentPosMs)
                    isSeeking = false
                },
                valueRange = 0f..safeDurationMs.toFloat(),
                enabled = videoUri != null && durationMs > 0L,
                modifier = Modifier.weight(1f)
            )

            Text(
                text = "${formatTimeMs(currentPosMs)} / ${formatTimeMs(durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFE4E4E7),
                maxLines = 1
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF18181B)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Real-Time Shader Enhancer", style = MaterialTheme.typography.titleSmall)
                    Switch(
                        checked = enhancerEnabled,
                        onCheckedChange = { enhancerEnabled = it }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EnhancerPreset.entries.forEach { preset ->
                        val isSelected = enhancerEnabled && selectedPreset == preset
                        if (isSelected) {
                            Button(
                                onClick = { applyPreset(preset) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(preset.label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { applyPreset(preset) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(preset.label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Before / After Split (${(splitPosition * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Switch(
                        checked = splitEnabled,
                        onCheckedChange = { splitEnabled = it },
                        enabled = enhancerEnabled
                    )
                }
                Slider(
                    value = splitPosition,
                    onValueChange = { splitPosition = it },
                    valueRange = 0.05f..0.95f,
                    enabled = enhancerEnabled && splitEnabled
                )

                Text(
                    text = "Edge Sharpness: ${String.format("%.2f", sharpness)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = sharpness,
                    onValueChange = {
                        sharpness = it
                        selectedPreset = null
                    },
                    valueRange = 0f..1.2f,
                    enabled = enhancerEnabled
                )

                Text(
                    text = "Contrast: ${String.format("%.2f", contrast)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = contrast,
                    onValueChange = {
                        contrast = it
                        selectedPreset = null
                    },
                    valueRange = 0.7f..1.6f,
                    enabled = enhancerEnabled
                )

                Text(
                    text = "Brightness: ${String.format("%.2f", brightness)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = brightness,
                    onValueChange = {
                        brightness = it
                        selectedPreset = null
                    },
                    valueRange = -0.25f..0.25f,
                    enabled = enhancerEnabled
                )
            }
        }
    }
}