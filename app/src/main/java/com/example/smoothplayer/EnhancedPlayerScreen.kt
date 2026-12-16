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
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlin.math.abs

private val YtBackground = Color(0xFF0F0F0F)
private val YtSurface = Color(0xFF1F1F1F)
private val YtChipBg = Color(0xFF272727)
private val YtRed = Color(0xFFFF0033)
private val YtTextPrimary = Color(0xFFF1F1F1)
private val YtTextSecondary = Color(0xFFAAAAAA)

private enum class EnhancerPreset(
    val label: String,
    val sharpness: Float,
    val contrast: Float,
    val brightness: Float
) {
    NATURAL("Natural", 0.15f, 1.05f, 0.00f),
    CRISP_DETAIL("Crisp", 0.55f, 1.18f, 0.03f),
    CINEMA("Cinema", 0.25f, 1.24f, -0.03f)
}

private enum class SubtitleStylePreset(val label: String) {
    DEFAULT("Default"),
    HIGH_CONTRAST_YELLOW("Yellow"),
    SOFT_DIM("Soft");

    fun toCaptionStyleCompat(): CaptionStyleCompat {
        return when (this) {
            DEFAULT -> CaptionStyleCompat(
                AndroidColor.WHITE,
                AndroidColor.argb(170, 0, 0, 0),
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
                AndroidColor.argb(110, 15, 15, 15),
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

private enum class SwipeHudMode {
    BRIGHTNESS,
    VOLUME
}

private data class TrackOption(
    val label: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val isSelected: Boolean
)

private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)
                } else {
                    null
                }
            } ?: uri.lastPathSegment ?: "Local Video"
    } catch (_: Throwable) {
        uri.lastPathSegment ?: "Local Video"
    }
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
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%d:%02d", minutes, seconds)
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
    trackType: Int,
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
private fun YouTubeVideoViewport(
    exoPlayer: ExoPlayer,
    activeCues: List<Cue>,
    subtitleFontScale: Float,
    subtitleStyle: SubtitleStylePreset,
    hasVideo: Boolean,
    isPlaying: Boolean,
    isFullscreen: Boolean,
    controlsVisible: Boolean,
    currentPosMs: Long,
    durationMs: Long,
    enhancerEnabled: Boolean,
    zoomScale: Float,
    onZoomChange: (Float) -> Unit,
    onToggleControls: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekingStateChange: (Boolean) -> Unit,
    onToggleFullscreen: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTracks: () -> Unit,
    onEnterPip: () -> Unit,
    onPickVideo: () -> Unit,
    onSurfaceViewCreated: (GLSurfaceView) -> Unit,
    onRendererCreated: (VideoSharpenRenderer) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var seekFeedbackSide by remember { mutableStateOf<SeekSide?>(null) }
    var seekFeedbackText by remember { mutableStateOf("") }
    var feedbackTrigger by remember { mutableIntStateOf(0) }

    var swipeHudMode by remember { mutableStateOf<SwipeHudMode?>(null) }
    var swipeHudPercent by remember { mutableIntStateOf(50) }
    var swipeHudTrigger by remember { mutableIntStateOf(0) }

    val latestZoom by rememberUpdatedState(zoomScale)
    val latestOnZoomChange by rememberUpdatedState(onZoomChange)
    val latestOnToggleControls by rememberUpdatedState(onToggleControls)
    val latestOnSeekBy by rememberUpdatedState(onSeekBy)
    var lastTapTimeMs by remember { mutableLongStateOf(0L) }

    fun applyScreenBrightness(deltaFraction: Float) {
        val win = activity?.window ?: return
        try {
            val attrs = win.attributes
            val current = if (attrs.screenBrightness < 0f) 0.5f else attrs.screenBrightness
            val next = (current + deltaFraction).coerceIn(0.05f, 1.0f)
            attrs.screenBrightness = next
            win.attributes = attrs
            swipeHudMode = SwipeHudMode.BRIGHTNESS
            swipeHudPercent = (next * 100f).toInt()
            swipeHudTrigger++
        } catch (_: Throwable) {
        }
    }

    fun applyMediaVolume(deltaFraction: Float) {
        val am = audioManager ?: return
        try {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val curFrac = curVol.toFloat() / maxVol.toFloat()
            val nextFrac = (curFrac + deltaFraction).coerceIn(0f, 1f)
            val nextVol = kotlin.math.round(nextFrac * maxVol).toInt().coerceIn(0, maxVol)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
            swipeHudMode = SwipeHudMode.VOLUME
            swipeHudPercent = ((nextVol.toFloat() / maxVol.toFloat()) * 100f).toInt()
            swipeHudTrigger++
        } catch (_: Throwable) {
        }
    }

    LaunchedEffect(feedbackTrigger) {
        if (feedbackTrigger > 0) {
            delay(550L)
            seekFeedbackSide = null
        }
    }

    LaunchedEffect(swipeHudTrigger) {
        if (swipeHudTrigger > 0) {
            delay(800L)
            swipeHudMode = null
        }
    }

    val safeDurationMs = durationMs.coerceAtLeast(1L)

    Box(
        modifier = modifier
            .background(Color.Black)
            .pointerInput(hasVideo) {
                if (!hasVideo) {
                    awaitEachGesture {
                        awaitFirstDown()
                        val up = waitForUpOrCancellation()
                        if (up != null) onPickVideo()
                    }
                    return@pointerInput
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    val startY = down.position.y
                    var totalDy = 0f
                    var isVerticalSwipe = false
                    var isPinching = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break

                        if (pressedCount >= 2) {
                            isPinching = true
                            val zoomFactor = event.calculateZoom()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (abs(zoomFactor - 1f) > 0.005f) {
                                val nextZoom = (latestZoom * zoomFactor).coerceIn(1.0f, 2.5f)
                                latestOnZoomChange(nextZoom)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (centroid.x >= 0f) {
                                // keep multi-touch active
                            }
                        } else if (!isPinching) {
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                            val dy = change.position.y - change.previousPosition.y
                            val dxFromStart = abs(change.position.x - startX)
                            val dyFromStart = abs(change.position.y - startY)

                            if (!isVerticalSwipe && dyFromStart > 18f && dyFromStart > dxFromStart * 1.25f) {
                                isVerticalSwipe = true
                            }

                            if (isVerticalSwipe && abs(dy) > 0.5f) {
                                totalDy += dy
                                val heightPx = size.height.coerceAtLeast(1).toFloat()
                                val deltaFraction = (-dy / (heightPx * 0.7f))
                                if (startX < size.width / 2f) {
                                    applyScreenBrightness(deltaFraction)
                                } else {
                                    applyMediaVolume(deltaFraction)
                                }
                                change.consume()
                            }
                        }
                    }

                    if (!isPinching && !isVerticalSwipe && totalDy == 0f) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTimeMs < 300L) {
                            lastTapTimeMs = 0L
                            val isLeft = startX < size.width / 2f
                            val deltaMs = if (isLeft) -10_000L else 10_000L
                            val side = if (isLeft) SeekSide.LEFT else SeekSide.RIGHT
                            latestOnSeekBy(deltaMs)
                            seekFeedbackSide = side
                            seekFeedbackText = if (isLeft) "« 10s" else "10s »"
                            feedbackTrigger++
                        } else {
                            lastTapTimeMs = now
                            latestOnToggleControls()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                }
        ) {
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        try {
                            setEGLContextClientVersion(2)
                            val r = VideoSharpenRenderer(exoPlayer) { surface ->
                                try {
                                    exoPlayer.setVideoSurface(surface)
                                } catch (_: Throwable) {
                                }
                            }
                            onRendererCreated(r)
                            setRenderer(r)
                            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        } catch (_: Throwable) {
                        }
                        onSurfaceViewCreated(this)
                    }
                },
                update = { glView ->
                    try {
                        glView.onResume()
                    } catch (_: Throwable) {
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (activeCues.isNotEmpty()) {
                AndroidView(
                    factory = { ctx ->
                        SubtitleView(ctx).apply {
                            isClickable = false
                            setApplyEmbeddedStyles(false)
                            setStyle(subtitleStyle.toCaptionStyleCompat())
                            setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleFontScale)
                            setCues(activeCues)
                        }
                    },
                    update = { subtitleView ->
                        subtitleView.isClickable = false
                        subtitleView.setApplyEmbeddedStyles(false)
                        subtitleView.setStyle(subtitleStyle.toCaptionStyleCompat())
                        subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleFontScale)
                        subtitleView.setCues(activeCues)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = if (controlsVisible) 44.dp else 14.dp)
                )
            }
        }

        if (!hasVideo) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(YtRed),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Select video",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Text(
                    text = "Tap to select a video",
                    color = YtTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        if (zoomScale > 1.02f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 48.dp, end = 12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xB3000000))
                    .clickable { onZoomChange(1.0f) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${String.format("%.1f", zoomScale)}x • Reset",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (swipeHudMode != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (swipeHudMode == SwipeHudMode.BRIGHTNESS) {
                            Icons.Rounded.BrightnessMedium
                        } else if (swipeHudPercent == 0) {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = if (swipeHudMode == SwipeHudMode.BRIGHTNESS) {
                            "Brightness $swipeHudPercent%"
                        } else {
                            "Volume $swipeHudPercent%"
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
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
                    .padding(horizontal = 28.dp)
                    .clip(CircleShape)
                    .background(Color(0xB3000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    text = seekFeedbackText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        AnimatedVisibility(
            visible = hasVideo && controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xAA000000),
                                Color(0x33000000),
                                Color(0xCC000000)
                            )
                        )
                    )
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isFullscreen) {
                        IconButton(onClick = onToggleFullscreen) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Exit Fullscreen",
                                tint = Color.White
                            )
                        }
                    }

                    if (enhancerEnabled) {
                        Box(
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0x33FF0033))
                                .border(1.dp, YtRed, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "HD ENHANCED",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    IconButton(onClick = onOpenTracks) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = "Subtitles and Audio",
                            tint = Color.White
                        )
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        IconButton(onClick = onEnterPip) {
                            Icon(
                                imageVector = Icons.Rounded.PictureInPictureAlt,
                                contentDescription = "Picture in Picture",
                                tint = Color.White
                            )
                        }
                    }

                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Player Settings",
                            tint = Color.White
                        )
                    }
                }

                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(32.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0x66000000))
                            .clickable { onSeekBy(-10_000L) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Replay10,
                            contentDescription = "Rewind 10s",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(Color(0x88000000))
                            .clickable { onPlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0x66000000))
                            .clickable { onSeekBy(10_000L) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Forward10,
                            contentDescription = "Forward 10s",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatTimeMs(currentPosMs)} ",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "/ ${formatTimeMs(durationMs)}",
                            color = Color(0xFFBDBDBD),
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = onToggleFullscreen,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (isFullscreen) {
                                    Icons.Rounded.FullscreenExit
                                } else {
                                    Icons.Rounded.Fullscreen
                                },
                                contentDescription = "Toggle Fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Slider(
                        value = currentPosMs.toFloat().coerceIn(0f, safeDurationMs.toFloat()),
                        onValueChange = {
                            onSeekingStateChange(true)
                            onSeekTo(it.toLong())
                        },
                        onValueChangeFinished = {
                            onSeekingStateChange(false)
                        },
                        valueRange = 0f..safeDurationMs.toFloat(),
                        enabled = durationMs > 0L,
                        colors = SliderDefaults.colors(
                            thumbColor = YtRed,
                            activeTrackColor = YtRed,
                            inactiveTrackColor = Color(0x55FFFFFF)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun YtActionPill(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = if (active) Color(0x33FF0033) else YtChipBg
    val borderColor = if (active) YtRed else Color.Transparent

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, borderColor, CircleShape)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) YtRed else YtTextPrimary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            color = YtTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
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
            try {
                ContextCompat.registerReceiver(
                    this,
                    pipControlReceiver,
                    IntentFilter(ACTION_PIP_PLAY_PAUSE),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                isReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = YtRed,
                    background = YtBackground,
                    surface = YtSurface
                )
            ) {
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
            try {
                unregisterReceiver(pipControlReceiver)
            } catch (_: Throwable) {
            }
            isReceiverRegistered = false
        }
        onPipChangedCallback = null
        onPipPlayPauseCallback = null
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnhancedPlayerScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainActivity = remember(context) { context.findActivity() as? MainActivity }

    var videoUri by remember { mutableStateOf<Uri?>(null) }
    var videoTitle by remember { mutableStateOf("No video selected") }
    var externalSubtitleUri by remember { mutableStateOf<Uri?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isLooping by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsAutoHideKey by remember { mutableIntStateOf(0) }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var isInPipMode by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mainActivity?.isInPictureInPictureMode == true
            } else {
                false
            }
        )
    }
    var showTracksSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }
    var videoInfoText by remember { mutableStateOf("Ready • OpenGL Real-Time Enhancer") }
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

    var splitEnabled by remember { mutableStateOf(false) }
    var splitPosition by remember { mutableStateOf(0.5f) }

    var glSurfaceView by remember { mutableStateOf<GLSurfaceView?>(null) }
    var renderer by remember { mutableStateOf<VideoSharpenRenderer?>(null) }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            setPlaybackSpeed(1.0f)
            volume = 1f
        }
    }

    fun bumpControls() {
        controlsVisible = true
        controlsAutoHideKey++
    }

    fun setFullscreenState(fullscreen: Boolean) {
        isFullscreen = fullscreen
        controlsVisible = true
        controlsAutoHideKey++
        try {
            mainActivity?.requestedOrientation = if (fullscreen) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        } catch (_: Throwable) {
        }
    }

    fun togglePlayPause() {
        if (videoUri == null) return
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        bumpControls()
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
                zoomScale = 1.0f
                setFullscreenState(false)
                showTracksSheet = false
                showSettingsSheet = false
            }
        }
        mainActivity?.onPipPlayPauseCallback = {
            togglePlayPause()
        }
        onDispose {
            mainActivity?.onPipChangedCallback = null
            mainActivity?.onPipPlayPauseCallback = null
        }
    }

    LaunchedEffect(isPlaying, isInPipMode, aspectRatio) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPipMode) {
            try {
                buildPipParams(isPlaying, aspectRatio)?.let { params ->
                    mainActivity?.setPictureInPictureParams(params)
                }
            } catch (_: Throwable) {
            }
        }
    }

    LaunchedEffect(videoUri, controlsVisible, isPlaying, isSeeking, controlsAutoHideKey) {
        if (videoUri != null && controlsVisible && isPlaying && !isSeeking) {
            delay(3500L)
            controlsVisible = false
        }
    }

    BackHandler(enabled = isFullscreen && !isInPipMode) {
        setFullscreenState(false)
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
        bumpControls()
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
            try {
                val act = mainActivity ?: return
                val params = buildPipParams(exoPlayer.isPlaying, aspectRatio) ?: return
                act.enterPictureInPictureMode(params)
            } catch (_: Throwable) {
            }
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
        splitEnabled = false
        splitPosition = 0.5f
        zoomScale = 1.0f
        setPlaybackSpeed(1.0f)
        setMuted(false)
        setLooping(false)
        subtitleFontScale = 1.0f
        subtitleOffsetMs = 0L
        subtitleStyle = SubtitleStylePreset.DEFAULT
        setFullscreenState(false)
        showTracksSheet = false
        showSettingsSheet = false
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
            renderer?.attachSurfaceToPlayer()
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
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
                    videoInfoText = "${dispW}×${dispH} • ${rot}° • OpenGL Shader"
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

    LaunchedEffect(videoUri, renderer) {
        val uri = videoUri ?: return@LaunchedEffect
        videoTitle = queryDisplayName(context, uri)
        zoomScale = 1.0f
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
        renderer?.attachSurfaceToPlayer()
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        exoPlayer.play()
        bumpControls()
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
                    renderer?.attachSurfaceToPlayer()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    try {
                        exoPlayer.clearVideoSurface()
                    } catch (_: Throwable) {
                    }
                    renderer?.release()
                    exoPlayer.release()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try {
                exoPlayer.clearVideoSurface()
            } catch (_: Throwable) {
            }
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
            showTracksSheet = false
        }
    }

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
        YouTubeVideoViewport(
            exoPlayer = exoPlayer,
            activeCues = activeCues,
            subtitleFontScale = subtitleFontScale,
            subtitleStyle = subtitleStyle,
            hasVideo = videoUri != null,
            isPlaying = isPlaying,
            isFullscreen = false,
            controlsVisible = false,
            currentPosMs = currentPosMs,
            durationMs = durationMs,
            enhancerEnabled = enhancerEnabled,
            zoomScale = 1.0f,
            onZoomChange = {},
            onToggleControls = {},
            onPlayPause = {},
            onSeekBy = {},
            onSeekTo = {},
            onSeekingStateChange = {},
            onToggleFullscreen = {},
            onOpenSettings = {},
            onOpenTracks = {},
            onEnterPip = {},
            onPickVideo = {},
            onSurfaceViewCreated = { glSurfaceView = it },
            onRendererCreated = { renderer = it },
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = YtSurface,
            contentColor = YtTextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Playback & Video Quality",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = YtTextPrimary
                )

                Text(
                    text = "Playback Speed",
                    fontSize = 13.sp,
                    color = YtTextSecondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PLAYBACK_SPEEDS.forEach { speed ->
                        val selected = playbackSpeed == speed
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) YtRed else YtChipBg)
                                .clickable { setPlaybackSpeed(speed) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = formatSpeedLabel(speed),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                HorizontalDivider(color = Color(0xFF333333))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Real-Time Shader Enhancer", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Switch(
                        checked = enhancerEnabled,
                        onCheckedChange = { enhancerEnabled = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = YtRed)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EnhancerPreset.entries.forEach { preset ->
                        val selected = enhancerEnabled && selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) YtRed else YtChipBg)
                                .clickable { applyPreset(preset) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.label,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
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
                        fontSize = 13.sp,
                        color = YtTextSecondary
                    )
                    Switch(
                        checked = splitEnabled,
                        onCheckedChange = { splitEnabled = it },
                        enabled = enhancerEnabled,
                        colors = SwitchDefaults.colors(checkedTrackColor = YtRed)
                    )
                }
                if (splitEnabled) {
                    Slider(
                        value = splitPosition,
                        onValueChange = { splitPosition = it },
                        valueRange = 0.05f..0.95f,
                        enabled = enhancerEnabled,
                        colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                    )
                }

                Text("Sharpness: ${String.format("%.2f", sharpness)}", fontSize = 13.sp, color = YtTextSecondary)
                Slider(
                    value = sharpness,
                    onValueChange = { sharpness = it; selectedPreset = null },
                    valueRange = 0f..1.2f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Text("Contrast: ${String.format("%.2f", contrast)}", fontSize = 13.sp, color = YtTextSecondary)
                Slider(
                    value = contrast,
                    onValueChange = { contrast = it; selectedPreset = null },
                    valueRange = 0.7f..1.6f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Text("Brightness: ${String.format("%.2f", brightness)}", fontSize = 13.sp, color = YtTextSecondary)
                Slider(
                    value = brightness,
                    onValueChange = { brightness = it; selectedPreset = null },
                    valueRange = -0.25f..0.25f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showTracksSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTracksSheet = false },
            containerColor = YtSurface,
            contentColor = YtTextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Captions & Audio",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(
                        onClick = {
                            subtitlePicker.launch(
                                arrayOf("application/x-subrip", "text/srt", "text/plain", "*/*")
                            )
                        },
                        enabled = videoUri != null
                    ) {
                        Text("Load .SRT", color = YtTextPrimary)
                    }
                }

                if (externalSubtitleUri != null) {
                    Text("External SRT loaded", fontSize = 12.sp, color = Color(0xFF4ADE80))
                }

                Text("Caption Style", fontSize = 13.sp, color = YtTextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SubtitleStylePreset.entries.forEach { stylePreset ->
                        val selected = subtitleStyle == stylePreset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) YtRed else YtChipBg)
                                .clickable { subtitleStyle = stylePreset }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(stylePreset.label, color = Color.White, fontSize = 12.sp)
                        }
                    }
                }

                Text("Font Size: ${String.format("%.2f", subtitleFontScale)}x", fontSize = 13.sp, color = YtTextSecondary)
                Slider(
                    value = subtitleFontScale,
                    onValueChange = { subtitleFontScale = it },
                    valueRange = 0.75f..1.60f,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sync Offset: ${formatOffsetSec(subtitleOffsetMs)}", fontSize = 13.sp, color = YtTextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { adjustSubtitleOffset(-500L) }) { Text("-0.5s") }
                        OutlinedButton(onClick = { adjustSubtitleOffset(500L) }) { Text("+0.5s") }
                        TextButton(onClick = { subtitleOffsetMs = 0L }) { Text("0s") }
                    }
                }

                HorizontalDivider(color = Color(0xFF333333))
                Text("Subtitles", fontSize = 13.sp, color = YtTextSecondary)
                subtitleOptions.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectSubtitleTrack(option)
                                showTracksSheet = false
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = option.isSelected,
                            onClick = {
                                selectSubtitleTrack(option)
                                showTracksSheet = false
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = YtRed)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(option.label, fontSize = 14.sp)
                    }
                }

                HorizontalDivider(color = Color(0xFF333333))
                Text("Audio Tracks", fontSize = 13.sp, color = YtTextSecondary)
                if (audioOptions.isEmpty()) {
                    Text("Default Audio", fontSize = 13.sp, color = YtTextSecondary)
                } else {
                    audioOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectAudioTrack(option)
                                    showTracksSheet = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option.isSelected,
                                onClick = {
                                    selectAudioTrack(option)
                                    showTracksSheet = false
                                },
                                colors = RadioButtonDefaults.colors(selectedColor = YtRed)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(option.label, fontSize = 14.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (isFullscreen) {
        YouTubeVideoViewport(
            exoPlayer = exoPlayer,
            activeCues = activeCues,
            subtitleFontScale = subtitleFontScale,
            subtitleStyle = subtitleStyle,
            hasVideo = videoUri != null,
            isPlaying = isPlaying,
            isFullscreen = true,
            controlsVisible = controlsVisible,
            currentPosMs = currentPosMs,
            durationMs = durationMs,
            enhancerEnabled = enhancerEnabled,
            zoomScale = zoomScale,
            onZoomChange = { zoomScale = it },
            onToggleControls = {
                controlsVisible = !controlsVisible
                if (controlsVisible) controlsAutoHideKey++
            },
            onPlayPause = { togglePlayPause() },
            onSeekBy = { seekByMs(it) },
            onSeekTo = { pos ->
                currentPosMs = pos
                exoPlayer.seekTo(pos)
                bumpControls()
            },
            onSeekingStateChange = { seeking ->
                isSeeking = seeking
                bumpControls()
            },
            onToggleFullscreen = { setFullscreenState(false) },
            onOpenSettings = { showSettingsSheet = true },
            onOpenTracks = { showTracksSheet = true },
            onEnterPip = { enterPipMode() },
            onPickVideo = { videoPicker.launch(arrayOf("video/*")) },
            onSurfaceViewCreated = { glSurfaceView = it },
            onRendererCreated = { renderer = it },
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(YtBackground)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(YtBackground)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(28.dp)
                    .height(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(YtRed),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "SmoothPlayer",
                color = YtTextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.weight(1f))
            IconButton(
                onClick = { videoPicker.launch(arrayOf("video/*")) },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VideoLibrary,
                    contentDescription = "Open Video",
                    tint = YtTextPrimary
                )
            }
        }

        YouTubeVideoViewport(
            exoPlayer = exoPlayer,
            activeCues = activeCues,
            subtitleFontScale = subtitleFontScale,
            subtitleStyle = subtitleStyle,
            hasVideo = videoUri != null,
            isPlaying = isPlaying,
            isFullscreen = false,
            controlsVisible = controlsVisible,
            currentPosMs = currentPosMs,
            durationMs = durationMs,
            enhancerEnabled = enhancerEnabled,
            zoomScale = zoomScale,
            onZoomChange = { zoomScale = it },
            onToggleControls = {
                controlsVisible = !controlsVisible
                if (controlsVisible) controlsAutoHideKey++
            },
            onPlayPause = { togglePlayPause() },
            onSeekBy = { seekByMs(it) },
            onSeekTo = { pos ->
                currentPosMs = pos
                exoPlayer.seekTo(pos)
                bumpControls()
            },
            onSeekingStateChange = { seeking ->
                isSeeking = seeking
                bumpControls()
            },
            onToggleFullscreen = { setFullscreenState(true) },
            onOpenSettings = { showSettingsSheet = true },
            onOpenTracks = { showTracksSheet = true },
            onEnterPip = { enterPipMode() },
            onPickVideo = { videoPicker.launch(arrayOf("video/*")) },
            onSurfaceViewCreated = { glSurfaceView = it },
            onRendererCreated = { renderer = it },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = videoTitle,
                    color = YtTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = videoInfoText,
                    color = YtTextSecondary,
                    fontSize = 12.sp
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                YtActionPill(
                    icon = Icons.Rounded.FolderOpen,
                    label = "Open Video",
                    active = videoUri == null,
                    onClick = { videoPicker.launch(arrayOf("video/*")) }
                )

                YtActionPill(
                    icon = Icons.Rounded.AutoFixHigh,
                    label = if (enhancerEnabled) "Enhancer On" else "Enhancer Off",
                    active = enhancerEnabled,
                    onClick = { enhancerEnabled = !enhancerEnabled }
                )

                YtActionPill(
                    icon = Icons.Rounded.Compare,
                    label = if (splitEnabled) "Split View On" else "Split View",
                    active = splitEnabled && enhancerEnabled,
                    onClick = {
                        if (!enhancerEnabled) enhancerEnabled = true
                        splitEnabled = !splitEnabled
                    }
                )

                YtActionPill(
                    icon = Icons.Rounded.ZoomIn,
                    label = if (zoomScale > 1.02f) "Zoom ${String.format("%.1f", zoomScale)}x" else "Zoom",
                    active = zoomScale > 1.02f,
                    onClick = {
                        zoomScale = if (zoomScale > 1.02f) 1.0f else 1.5f
                    }
                )

                YtActionPill(
                    icon = Icons.Rounded.Speed,
                    label = "Speed ${formatSpeedLabel(playbackSpeed)}",
                    active = playbackSpeed != 1.0f,
                    onClick = { showSettingsSheet = true }
                )

                YtActionPill(
                    icon = Icons.Rounded.Subtitles,
                    label = "Audio & CC",
                    active = externalSubtitleUri != null,
                    onClick = { showTracksSheet = true }
                )

                YtActionPill(
                    icon = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    label = if (isMuted) "Unmute" else "Mute",
                    active = isMuted,
                    onClick = { toggleMute() }
                )

                YtActionPill(
                    icon = Icons.Rounded.RepeatOne,
                    label = if (isLooping) "Loop On" else "Loop",
                    active = isLooping,
                    onClick = { toggleLoop() }
                )

                YtActionPill(
                    icon = Icons.Rounded.RestartAlt,
                    label = "Reset",
                    onClick = { resetAll() }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(YtSurface)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Real-Time Video Enhancer",
                            color = YtTextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Pinch zoom, left/right swipe brightness & volume",
                            color = YtTextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = enhancerEnabled,
                        onCheckedChange = { enhancerEnabled = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = YtRed)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EnhancerPreset.entries.forEach { preset ->
                        val selected = enhancerEnabled && selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) YtRed else YtChipBg)
                                .clickable { applyPreset(preset) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.label,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (splitEnabled && enhancerEnabled) {
                    Text(
                        text = "Split Line: ${(splitPosition * 100).toInt()}%",
                        color = YtTextSecondary,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = splitPosition,
                        onValueChange = { splitPosition = it },
                        valueRange = 0.05f..0.95f,
                        colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Sharpness", color = YtTextSecondary, fontSize = 12.sp)
                    Text(String.format("%.2f", sharpness), color = YtTextPrimary, fontSize = 12.sp)
                }
                Slider(
                    value = sharpness,
                    onValueChange = { sharpness = it; selectedPreset = null },
                    valueRange = 0f..1.2f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Contrast", color = YtTextSecondary, fontSize = 12.sp)
                    Text(String.format("%.2f", contrast), color = YtTextPrimary, fontSize = 12.sp)
                }
                Slider(
                    value = contrast,
                    onValueChange = { contrast = it; selectedPreset = null },
                    valueRange = 0.7f..1.6f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Brightness", color = YtTextSecondary, fontSize = 12.sp)
                    Text(String.format("%.2f", brightness), color = YtTextPrimary, fontSize = 12.sp)
                }
                Slider(
                    value = brightness,
                    onValueChange = { brightness = it; selectedPreset = null },
                    valueRange = -0.25f..0.25f,
                    enabled = enhancerEnabled,
                    colors = SliderDefaults.colors(thumbColor = YtRed, activeTrackColor = YtRed)
                )
            }
        }
    }
}