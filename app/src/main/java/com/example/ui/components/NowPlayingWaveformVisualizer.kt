package com.example.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.BentoPrimary
import com.example.util.SonicStudioEngine
import kotlinx.coroutines.flow.StateFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.sin

@Composable
fun NowPlayingWaveformVisualizer(
    trackId: Long? = null,
    progressMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    style: String = "SNAKE",
    accentColor: Color = BentoPrimary,
    onSeekTo: (Long) -> Unit,
    playbackPositionFlow: StateFlow<Long>? = null,
    loopStartMs: Long? = null,
    loopEndMs: Long? = null,
    bookmarksMs: List<Long> = emptyList(),
    waveformAmplitudes: FloatArray? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val defaultInk = if (isDarkTheme) Color.White else Color(0xFF141622)
    val isWhiteOnLight = accentColor == Color.White && !isDarkTheme
    val waveformColor = if (accentColor == Color.White || accentColor != BentoPrimary) accentColor else defaultInk
    val inactiveTrackColor = if (isWhiteOnLight) {
        Color(0xFF141622).copy(alpha = 0.22f)
    } else {
        waveformColor.copy(alpha = 0.26f)
    }

    val abLoopState by SonicStudioEngine.abLoopState.collectAsStateWithLifecycle()
    val effectiveLoopStartMs = loopStartMs ?: if (trackId != null && abLoopState.songId == trackId) abLoopState.startMs else null
    val effectiveLoopEndMs = loopEndMs ?: if (trackId != null && abLoopState.songId == trackId) abLoopState.endMs else null

    val bookmarkSignal = SonicStudioEngine.bookmarksUpdateSignal.longValue
    val effectiveBookmarksMs = remember(trackId, bookmarksMs, bookmarkSignal) {
        if (bookmarksMs.isNotEmpty()) {
            bookmarksMs
        } else if (trackId != null && trackId > 0L) {
            SonicStudioEngine.getBookmarks(context, trackId).map { it.timestampMs }
        } else {
            emptyList()
        }
    }

    val livePositionState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = progressMs)
    var isDragging by remember(trackId) { mutableStateOf(false) }
    var dragProgress by remember(trackId) { mutableFloatStateOf(0f) }

    // Reusable Path instance to avoid 60-120fps heap allocations inside Canvas onDraw
    val reusablePath = remember { Path() }

    val activePhase = if (isPlaying && !isDragging) {
        val infiniteTransition = rememberInfiniteTransition(label = "waveform")
        val phase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * Math.PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "phase"
        )
        phase
    } else {
        0f
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .pointerInput(trackId, durationMs) {
                detectTapGestures { offset ->
                    if (size.width > 0 && durationMs > 0) {
                        val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeekTo((fraction * durationMs).toLong())
                    }
                }
            }
            .pointerInput(trackId, durationMs) {
                detectDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        if (size.width > 0) {
                            dragProgress = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        if (size.width > 0) {
                            val newProgress = dragProgress + (dragAmount.x / size.width.toFloat())
                            dragProgress = newProgress.coerceIn(0f, 1f)
                        }
                    },
                    onDragEnd = {
                        isDragging = false
                        if (durationMs > 0) {
                            onSeekTo((dragProgress * durationMs).toLong())
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                    }
                )
            }
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f

        // Read high-frequency playback position inside DrawScope to avoid parent recompositions
        val currentPositionMs = livePositionState?.value ?: progressMs
        val actualProgress = if (durationMs > 0) {
            (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val displayProgress = if (isDragging) dragProgress else actualProgress
        val activeWidth = (width * displayProgress).coerceIn(0f, width)

        val trackStroke = 4.dp.toPx()
        val waveAmplitude = 6.dp.toPx()
        val thumbWidth = 6.dp.toPx()
        val thumbHeight = 24.dp.toPx()

        // Optional A-B Loop Highlight Region
        if (durationMs > 0L && effectiveLoopStartMs != null && effectiveLoopStartMs >= 0L) {
            val startX = ((effectiveLoopStartMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * width
            val endX = if (effectiveLoopEndMs != null && effectiveLoopEndMs > effectiveLoopStartMs) {
                ((effectiveLoopEndMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * width
            } else {
                activeWidth.coerceAtLeast(startX)
            }
            if (endX > startX) {
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.16f),
                    topLeft = Offset(startX, centerY - 16.dp.toPx()),
                    size = Size((endX - startX).coerceAtLeast(2.dp.toPx()), 32.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                )
            }
            drawLine(
                color = Color(0xFF00E5FF),
                start = Offset(startX, centerY - 15.dp.toPx()),
                end = Offset(startX, centerY + 15.dp.toPx()),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            if (effectiveLoopEndMs != null && effectiveLoopEndMs > effectiveLoopStartMs) {
                drawLine(
                    color = Color(0xFF00E5FF),
                    start = Offset(endX, centerY - 15.dp.toPx()),
                    end = Offset(endX, centerY + 15.dp.toPx()),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        when (style.uppercase()) {
            "SLEEK_LINE", "SLEEK", "LINE", "MINIMAL" -> {
                drawLine(
                    color = inactiveTrackColor,
                    start = Offset(0f, centerY),
                    end = Offset(width, centerY),
                    strokeWidth = 3.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
                if (activeWidth > 0f) {
                    drawLine(
                        color = accentColor,
                        start = Offset(0f, centerY),
                        end = Offset(activeWidth, centerY),
                        strokeWidth = 4.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(
                    color = accentColor.copy(alpha = 0.35f),
                    radius = 10.dp.toPx(),
                    center = Offset(activeWidth, centerY)
                )
                drawCircle(
                    color = waveformColor,
                    radius = 6.dp.toPx(),
                    center = Offset(activeWidth, centerY)
                )
            }

            "SNAKE", "CURVED" -> {
                if (activeWidth < width) {
                    val inactiveStart = activeWidth.coerceAtLeast(0f)
                    drawLine(
                        color = inactiveTrackColor,
                        start = Offset(inactiveStart, centerY),
                        end = Offset(width, centerY),
                        strokeWidth = trackStroke,
                        cap = StrokeCap.Round
                    )
                }

                if (activeWidth > 0f) {
                    reusablePath.rewind()
                    val steps = (activeWidth / 2f).toInt().coerceIn(40, 200)
                    val dx = activeWidth / steps.toFloat()
                    val cycleFreq = (8.0 * Math.PI) / activeWidth.toDouble()

                    reusablePath.moveTo(0f, centerY)

                    for (i in 0..steps) {
                        val x = (i * dx).coerceAtMost(activeWidth)
                        val progressRatio = (x / activeWidth).coerceIn(0f, 1f)
                        val envelope = kotlin.math.sin(progressRatio * Math.PI).toFloat()

                        val waveVal = sin(x.toDouble() * cycleFreq + activePhase.toDouble()).toFloat()
                        val y = centerY + (waveVal * waveAmplitude * envelope)

                        if (i == 0) {
                            reusablePath.moveTo(x, y)
                        } else {
                            reusablePath.lineTo(x, y)
                        }
                    }

                    if (isWhiteOnLight) {
                        drawPath(
                            path = reusablePath,
                            color = Color(0xFF141622).copy(alpha = 0.20f),
                            style = Stroke(
                                width = trackStroke + 2.6.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                    drawPath(
                        path = reusablePath,
                        color = waveformColor,
                        style = Stroke(
                            width = if (isWhiteOnLight) trackStroke + 0.8.dp.toPx() else trackStroke,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                if (isWhiteOnLight) {
                    drawRoundRect(
                        color = Color(0xFF141622).copy(alpha = 0.22f),
                        topLeft = Offset(activeWidth - (thumbWidth / 2f) - 1.dp.toPx(), centerY - (thumbHeight / 2f) - 1.dp.toPx()),
                        size = Size(thumbWidth + 2.dp.toPx(), thumbHeight + 2.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }
                drawRoundRect(
                    color = waveformColor,
                    topLeft = Offset(activeWidth - (thumbWidth / 2f), centerY - (thumbHeight / 2f)),
                    size = Size(thumbWidth, thumbHeight),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )
            }

            "SYMMETRIC_CAPSULES", "CAPSULE", "BARS", "SMOOTH_WAVE" -> {
                val barCount = 52
                val barWidth = (width / (barCount * 1.4f)).coerceIn(2.5.dp.toPx(), 6.dp.toPx())
                val stepX = width / barCount.toFloat()
                val amps = waveformAmplitudes

                for (i in 0 until barCount) {
                    val x = i * stepX + (stepX / 2f)
                    val isActive = x <= activeWidth

                    val baseFactor = if (amps != null && amps.isNotEmpty()) {
                        val ampIdx = ((i.toFloat() / barCount.toFloat()) * amps.size).toInt().coerceIn(0, amps.lastIndex)
                        amps[ampIdx].coerceIn(0.15f, 0.96f)
                    } else {
                        val normPos = i.toFloat() / (barCount - 1).toFloat()
                        val envelope = kotlin.math.sin(normPos * Math.PI).toFloat()
                        0.15f + 0.85f * envelope
                    }
                    val microvibe = if (isPlaying) (sin(i * 0.45f + activePhase).toFloat() * 0.14f) else 0f
                    val factor = (baseFactor + microvibe).coerceIn(0.12f, 1.0f)
                    val barH = (height * 0.88f) * factor

                    val top = centerY - (barH / 2f)
                    val bottom = centerY + (barH / 2f)

                    drawLine(
                        color = if (isActive) accentColor else inactiveTrackColor,
                        start = Offset(x, top),
                        end = Offset(x, bottom),
                        strokeWidth = barWidth,
                        cap = StrokeCap.Round
                    )
                }
            }

            "CLASSIC", "EQUALIZER", "BARS_CLASSIC" -> {
                val barCount = 42
                val barWidth = (width / (barCount * 1.5f)).coerceIn(2.5.dp.toPx(), 5.dp.toPx())
                val stepX = width / barCount.toFloat()
                val maxBarH = height * 0.85f

                for (i in 0 until barCount) {
                    val x = i * stepX + (stepX / 2f)
                    val isActive = x <= activeWidth

                    val freq1 = sin(i * 0.65f + activePhase * 1.4f).toFloat()
                    val freq2 = sin(i * 1.2f - activePhase * 0.8f).toFloat()
                    val bounce = if (isPlaying) ((freq1 * 0.4f + freq2 * 0.3f) + 0.3f).coerceIn(0.15f, 0.95f) else 0.25f

                    val barH = maxBarH * bounce
                    val bottomY = height - 4.dp.toPx()
                    val topY = bottomY - barH

                    drawLine(
                        color = if (isActive) accentColor else inactiveTrackColor,
                        start = Offset(x, bottomY),
                        end = Offset(x, topY),
                        strokeWidth = barWidth,
                        cap = StrokeCap.Round
                    )
                }
            }

            "DOTS", "DOTTED_CURVES", "CIRCLE", "CIRCULAR" -> {
                val dotCount = 36
                val dx = width / dotCount
                val maxWaveAmp = height * 0.38f

                for (i in 0 until dotCount) {
                    val x = i * dx + dx / 2f
                    val isActive = x <= activeWidth
                    val progressRatio = (x / width).coerceIn(0f, 1f)
                    val envelope = kotlin.math.sin(progressRatio * Math.PI).toFloat()

                    val waveOffset = sin(i * 0.45f + activePhase.toDouble()).toFloat() * maxWaveAmp * (0.35f + 0.65f * envelope)
                    val y = centerY + (if (isPlaying) waveOffset else (sin(i * 0.35f).toFloat() * maxWaveAmp * 0.4f * envelope))

                    val baseRadius = if (isActive) 4.5.dp.toPx() else 2.8.dp.toPx()
                    val pulseFactor = if (isActive && isPlaying) (1f + 0.25f * sin(i * 0.8f + activePhase * 2f).toFloat()) else 1f
                    val r = baseRadius * pulseFactor

                    if (isActive) {
                        drawCircle(
                            color = accentColor.copy(alpha = 0.25f),
                            radius = r * 1.8f,
                            center = Offset(x, y)
                        )
                        drawCircle(
                            color = accentColor,
                            radius = r,
                            center = Offset(x, y)
                        )
                        drawCircle(
                            color = waveformColor,
                            radius = r * 0.4f,
                            center = Offset(x, y)
                        )
                    } else {
                        drawCircle(
                            color = inactiveTrackColor,
                            radius = r,
                            center = Offset(x, y)
                        )
                    }
                }

                val seekerProgressRatio = (activeWidth / width).coerceIn(0f, 1f)
                val seekerEnvelope = kotlin.math.sin(seekerProgressRatio * Math.PI).toFloat()
                val seekerWaveOffset = sin((activeWidth / dx) * 0.45f + activePhase.toDouble()).toFloat() * maxWaveAmp * (0.35f + 0.65f * seekerEnvelope)
                val seekerY = centerY + (if (isPlaying) seekerWaveOffset else 0f)

                drawCircle(
                    color = accentColor.copy(alpha = 0.35f),
                    radius = 9.dp.toPx(),
                    center = Offset(activeWidth, seekerY)
                )
                drawCircle(
                    color = waveformColor,
                    radius = 6.dp.toPx(),
                    center = Offset(activeWidth, seekerY)
                )
            }

            "SQUIGGLY" -> {
                // Screenshot 6 & 7: Smooth rounded animated sine wave on played portion + crisp vertical pill thumb + flat muted track
                val squiggleStroke = 4.2.dp.toPx()
                val squiggleAmp = 5.4.dp.toPx()
                val squiggleThumbW = 4.5.dp.toPx()
                val squiggleThumbH = 22.dp.toPx()

                if (activeWidth < width) {
                    val inactiveStart = (activeWidth + squiggleThumbW * 0.5f).coerceAtMost(width)
                    drawLine(
                        color = inactiveTrackColor,
                        start = Offset(inactiveStart, centerY),
                        end = Offset(width, centerY),
                        strokeWidth = squiggleStroke * 0.88f,
                        cap = StrokeCap.Round
                    )
                }

                if (activeWidth > 2f) {
                    reusablePath.rewind()
                    val waveEndX = (activeWidth - squiggleThumbW * 0.45f).coerceAtLeast(1f)
                    val wavelengthPx = 28.dp.toPx().coerceAtLeast(16f)
                    val steps = (waveEndX / 2f).toInt().coerceIn(28, 220)
                    val dx = waveEndX / steps.toFloat()

                    for (i in 0..steps) {
                        val x = (i * dx).coerceAtMost(waveEndX)
                        // Subtle edge taper only in the first/last 6dp so wave stays full-bodied like Material 3 squiggly seeker
                        val startFade = (x / 6.dp.toPx()).coerceIn(0f, 1f)
                        val endFade = ((waveEndX - x) / 6.dp.toPx()).coerceIn(0f, 1f)
                        val edgeEnv = minOf(startFade, endFade)
                        val angle = (x / wavelengthPx) * (2.0 * Math.PI) - activePhase.toDouble()
                        val y = centerY + (sin(angle).toFloat() * squiggleAmp * (0.25f + 0.75f * edgeEnv))
                        if (i == 0) reusablePath.moveTo(x, y) else reusablePath.lineTo(x, y)
                    }

                    if (isWhiteOnLight) {
                        drawPath(
                            path = reusablePath,
                            color = Color(0xFF141622).copy(alpha = 0.20f),
                            style = Stroke(
                                width = squiggleStroke + 2.6.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                    drawPath(
                        path = reusablePath,
                        color = waveformColor,
                        style = Stroke(
                            width = if (isWhiteOnLight) squiggleStroke + 0.6.dp.toPx() else squiggleStroke,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                drawRoundRect(
                    color = waveformColor,
                    topLeft = Offset(
                        (activeWidth - squiggleThumbW / 2f).coerceIn(0f, width - squiggleThumbW),
                        centerY - squiggleThumbH / 2f
                    ),
                    size = Size(squiggleThumbW, squiggleThumbH),
                    cornerRadius = CornerRadius(squiggleThumbW / 2f, squiggleThumbW / 2f)
                )
            }

            "WAVY", "WAVE" -> {
                // Screenshot 7 ("Wavy"): Smooth flowing played wave ending in a circular dot thumb + straight unplayed track with end dot
                val waveStroke = 4.dp.toPx()
                val waveAmp = 5.2.dp.toPx()
                val knobRadius = 7.5.dp.toPx()
                val gapPx = 4.dp.toPx()

                val inactiveStart = (activeWidth + knobRadius + gapPx).coerceAtMost(width)
                if (inactiveStart < width - 2.dp.toPx()) {
                    drawLine(
                        color = inactiveTrackColor,
                        start = Offset(inactiveStart, centerY),
                        end = Offset(width - 2.dp.toPx(), centerY),
                        strokeWidth = 3.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    // Subtle end cap dot matching Screenshot 7
                    drawCircle(
                        color = waveformColor.copy(alpha = 0.85f),
                        radius = 2.dp.toPx(),
                        center = Offset(width - 2.dp.toPx(), centerY)
                    )
                }

                val waveEndX = (activeWidth - knobRadius * 0.6f).coerceAtLeast(0f)
                if (waveEndX > 2f) {
                    reusablePath.rewind()
                    val wavelengthPx = 36.dp.toPx().coerceAtLeast(20f)
                    val steps = (waveEndX / 2f).toInt().coerceIn(24, 180)
                    val dx = waveEndX / steps.toFloat()

                    for (i in 0..steps) {
                        val x = (i * dx).coerceAtMost(waveEndX)
                        val endFade = ((waveEndX - x) / 10.dp.toPx()).coerceIn(0f, 1f)
                        val angle = (x / wavelengthPx) * (2.0 * Math.PI) - activePhase.toDouble()
                        val y = centerY + (sin(angle).toFloat() * waveAmp * (0.2f + 0.8f * endFade))
                        if (i == 0) reusablePath.moveTo(x, y) else reusablePath.lineTo(x, y)
                    }

                    if (isWhiteOnLight) {
                        drawPath(
                            path = reusablePath,
                            color = Color(0xFF141622).copy(alpha = 0.20f),
                            style = Stroke(
                                width = waveStroke + 2.6.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                    drawPath(
                        path = reusablePath,
                        color = waveformColor,
                        style = Stroke(
                            width = if (isWhiteOnLight) waveStroke + 0.8.dp.toPx() else waveStroke,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }

                if (isWhiteOnLight) {
                    drawCircle(
                        color = Color(0xFF141622).copy(alpha = 0.22f),
                        radius = knobRadius + 1.4.dp.toPx(),
                        center = Offset(activeWidth, centerY)
                    )
                }
                drawCircle(
                    color = waveformColor,
                    radius = knobRadius,
                    center = Offset(activeWidth.coerceIn(knobRadius, (width - knobRadius).coerceAtLeast(knobRadius)), centerY)
                )
            }

            "BAR", "PILL_BAR" -> {
                // Screenshot 7 ("Bar"): Bold thick rounded pill played bar + tall vertical pill divider + soft pill unplayed bar with end dot
                val barHeight = 13.dp.toPx()
                val barRadius = barHeight / 2f
                val dividerW = 4.2.dp.toPx()
                val dividerH = 26.dp.toPx()
                val gapPx = 5.dp.toPx()
                val clampedX = activeWidth.coerceIn(dividerW / 2f, (width - dividerW / 2f).coerceAtLeast(dividerW / 2f))

                // Played thick rounded capsule bar
                val playedEnd = (clampedX - dividerW / 2f - gapPx).coerceAtLeast(0f)
                if (playedEnd > 2f) {
                    drawRoundRect(
                        color = waveformColor,
                        topLeft = Offset(0f, centerY - barRadius),
                        size = Size(playedEnd, barHeight),
                        cornerRadius = CornerRadius(barRadius, barRadius)
                    )
                }

                // Unplayed soft rounded capsule bar
                val unplayedStart = (clampedX + dividerW / 2f + gapPx).coerceAtMost(width)
                val unplayedWidth = (width - unplayedStart).coerceAtLeast(0f)
                if (unplayedWidth > 2f) {
                    drawRoundRect(
                        color = inactiveTrackColor,
                        topLeft = Offset(unplayedStart, centerY - barRadius),
                        size = Size(unplayedWidth, barHeight),
                        cornerRadius = CornerRadius(barRadius, barRadius)
                    )
                    if (unplayedWidth > 14.dp.toPx()) {
                        drawCircle(
                            color = waveformColor.copy(alpha = 0.85f),
                            radius = 2.2.dp.toPx(),
                            center = Offset(width - barRadius, centerY)
                        )
                    }
                }

                // Tall vertical pill thumb
                drawRoundRect(
                    color = waveformColor,
                    topLeft = Offset(clampedX - dividerW / 2f, centerY - dividerH / 2f),
                    size = Size(dividerW, dividerH),
                    cornerRadius = CornerRadius(dividerW / 2f, dividerW / 2f)
                )
            }

            else -> { // MINIMAL
                drawLine(
                    color = inactiveTrackColor,
                    start = Offset(0f, centerY),
                    end = Offset(width, centerY),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = accentColor,
                    start = Offset(0f, centerY),
                    end = Offset(activeWidth, centerY),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = waveformColor,
                    radius = 6.dp.toPx(),
                    center = Offset(activeWidth, centerY)
                )
            }
        }

        // Draw Bookmark Marker Dots along the seekbar
        if (durationMs > 0L && effectiveBookmarksMs.isNotEmpty()) {
            val markerRadius = 3.5.dp.toPx()
            for (bookmarkMs in effectiveBookmarksMs) {
                val bx = ((bookmarkMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * width
                drawCircle(
                    color = Color(0xFFFFD54F),
                    radius = markerRadius,
                    center = Offset(bx, height - 4.dp.toPx())
                )
            }
        }
    }
}

@Composable
fun PlaybackPositionText(
    playbackPositionFlow: StateFlow<Long>?,
    positionMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    color: Color
) {
    val livePositionState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    val totalSeconds by remember(livePositionState, positionMs, durationMs) {
        derivedStateOf {
            val rawPos = livePositionState?.value ?: positionMs
            val safePosition = rawPos.coerceIn(0L, durationMs.coerceAtLeast(0L))
            safePosition / 1000L
        }
    }
    val formattedText = remember(totalSeconds) {
        String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
    }
    Text(
        text = formattedText,
        modifier = modifier,
        fontSize = fontSize,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Clip
    )
}

@Composable
fun PlaybackDurationToggleText(
    playbackPositionFlow: StateFlow<Long>?,
    positionMs: Long,
    durationMs: Long,
    showRemainingTime: Boolean,
    onToggleShowRemainingTime: () -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    fontWeight: androidx.compose.ui.text.font.FontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
    color: Color
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val livePositionState = if (showRemainingTime) {
        playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    } else null

    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val displaySeconds by remember(showRemainingTime, livePositionState, positionMs, safeDurationMs) {
        derivedStateOf {
            if (showRemainingTime) {
                val rawPos = (livePositionState?.value ?: positionMs).coerceIn(0L, safeDurationMs)
                ((safeDurationMs - rawPos).coerceAtLeast(0L)) / 1000L
            } else {
                safeDurationMs / 1000L
            }
        }
    }
    val formattedText = remember(displaySeconds, showRemainingTime) {
        val core = String.format(Locale.US, "%d:%02d", displaySeconds / 60L, displaySeconds % 60L)
        if (showRemainingTime) "-$core" else core
    }

    Text(
        text = formattedText,
        fontSize = fontSize,
        fontWeight = fontWeight,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
            .clickable {
                com.example.util.HapticUtils.performClickHaptic(context)
                onToggleShowRemainingTime()
            }
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .testTag("now_playing_duration_toggle")
    )
}



