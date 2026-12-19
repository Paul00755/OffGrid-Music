package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Lyrics
import kotlinx.coroutines.flow.StateFlow

private val TIMESTAMP_STRIP_REGEX = Regex("""\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?\]""")
private val LRC_METADATA_REGEX = Regex("""^\[[a-zA-Z]{2,}:.*\]$""")

enum class NowPlayingLyricBannerStyle {
    CARD_BOX,
    CAST_ACCENT_BAR,
    BORDERLESS_BOLD
}

internal data class LyricBannerDisplayState(
    val primaryText: String,
    val secondaryCaption: String? = null,
    val isMutedCue: Boolean = false
)

private fun isPurelySymbolicLyric(text: String): Boolean {
    val stripped = text.trim()
    if (stripped.isEmpty()) return true
    return stripped.all { ch ->
        ch == '♪' || ch == '♫' || ch == '♬' || ch == '♭' || ch == '♮' ||
            ch == '.' || ch == '-' || ch == '—' || ch == '~' || ch == '*' || ch.isWhitespace()
    }
}

private fun cleanLyricFragment(raw: String): String {
    return raw
        .replace(TIMESTAMP_STRIP_REGEX, "")
        .replace("🎼", "♪")
        .replace("🎵", "♪")
        .replace("🎶", "♪")
        .trim()
}

internal fun resolveCurrentLyricDisplayLine(
    lyrics: Lyrics?,
    rawPositionMs: Long,
    offsetMs: Long
): String? {
    if (lyrics == null) return null
    val lines = try {
        lyrics.parseSyncedLines()
    } catch (_: Exception) {
        emptyList()
    }
    if (lines.isEmpty()) return null
    val effectivePos = rawPositionMs + offsetMs
    if (effectivePos < lines.first().first) return null
    val activeIdx = Lyrics.findActiveLineIndex(lines, effectivePos)
    if (activeIdx !in lines.indices) return null
    val cleaned = cleanLyricFragment(lines[activeIdx].second)
    return cleaned.takeIf { it.isNotBlank() }
}

internal fun resolveCurrentLyricBannerState(
    lyrics: Lyrics?,
    rawPositionMs: Long,
    offsetMs: Long
): LyricBannerDisplayState {
    if (lyrics == null) {
        return LyricBannerDisplayState(
            primaryText = "No lyrics · Tap to search",
            isMutedCue = true
        )
    }

    val syncedLines = try {
        lyrics.parseSyncedLines()
    } catch (_: Exception) {
        emptyList()
    }

    if (syncedLines.isNotEmpty()) {
        val active = resolveCurrentLyricDisplayLine(
            lyrics = lyrics,
            rawPositionMs = rawPositionMs,
            offsetMs = offsetMs
        )
        return when {
            active != null && !isPurelySymbolicLyric(active) -> {
                LyricBannerDisplayState(primaryText = active, isMutedCue = false)
            }
            (rawPositionMs + offsetMs) < syncedLines.first().first -> {
                LyricBannerDisplayState(
                    primaryText = "♪ Intro · Tap for lyrics",
                    isMutedCue = true
                )
            }
            else -> {
                LyricBannerDisplayState(
                    primaryText = "♪ Instrumental…",
                    isMutedCue = true
                )
            }
        }
    }

    val plainRaw = lyrics.plainLyrics?.trim().orEmpty()
    if (plainRaw.isNotEmpty()) {
        val firstMeaningful = plainRaw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !LRC_METADATA_REGEX.matches(it) }
            .map { cleanLyricFragment(it) }
            .firstOrNull { it.isNotBlank() && !isPurelySymbolicLyric(it) }
        return if (firstMeaningful != null) {
            LyricBannerDisplayState(
                primaryText = firstMeaningful,
                secondaryCaption = "Plain lyrics · Tap to view",
                isMutedCue = false
            )
        } else {
            LyricBannerDisplayState(
                primaryText = "Plain lyrics · Tap to view",
                isMutedCue = true
            )
        }
    }

    return LyricBannerDisplayState(
        primaryText = "No lyrics · Tap to search",
        isMutedCue = true
    )
}

/**
 * Displays the active synchronized lyric line, plain lyrics preview, or search prompt
 * directly on Now Playing layouts when enabled, adapting dynamically to style,
 * lyric changes, timeline seeking, and [lyricsSyncOffsetMs] adjustments while
 * strictly respecting [hasSufficientSpace].
 */
@Composable
fun NowPlayingCurrentLyricBanner(
    enabled: Boolean,
    hasSufficientSpace: Boolean,
    currentLyrics: Lyrics?,
    positionMs: Long,
    playbackPositionFlow: StateFlow<Long>?,
    lyricsSyncOffsetMs: Long,
    onClick: () -> Unit,
    inkColor: Color,
    accentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
    style: NowPlayingLyricBannerStyle = NowPlayingLyricBannerStyle.CARD_BOX,
    emphasizedSingleLine: Boolean = false
) {
    if (!enabled || !hasSufficientSpace) return

    val livePosState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    val effectivePosition = remember(livePosState, positionMs) {
        derivedStateOf {
            val live = livePosState?.value
            if (live != null && (live > 0L || positionMs == 0L)) live else positionMs
        }
    }

    val displayState by remember(currentLyrics, lyricsSyncOffsetMs, positionMs, livePosState) {
        derivedStateOf {
            resolveCurrentLyricBannerState(
                lyrics = currentLyrics,
                rawPositionMs = effectivePosition.value,
                offsetMs = lyricsSyncOffsetMs
            )
        }
    }

    val textColor = if (displayState.isMutedCue) inkColor.copy(alpha = 0.72f) else inkColor

    when (style) {
        NowPlayingLyricBannerStyle.CAST_ACCENT_BAR -> {
            val textMeasurer = if (emphasizedSingleLine) rememberTextMeasurer() else null
            Row(
                modifier = modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClick)
                    .padding(
                        horizontal = 4.dp,
                        vertical = if (emphasizedSingleLine) 0.dp else 2.dp
                    )
                    .testTag("now_playing_current_lyric_banner"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedContent(
                    targetState = displayState,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(180)) + slideInVertically { it / 3 })
                            .togetherWith(fadeOut(animationSpec = tween(140)) + slideOutVertically { -it / 3 })
                    },
                    modifier = Modifier.weight(1f),
                    label = "np_live_lyric_line"
                ) { state ->
                    val barColor = accentColor.copy(alpha = if (state.isMutedCue) 0.55f else 0.92f)
                    val primaryColor = if (state.isMutedCue) inkColor.copy(alpha = 0.72f) else inkColor
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val barW = 3.5.dp.toPx()
                                val vInset = 2.dp.toPx()
                                val barH = (size.height - vInset * 2f).coerceAtLeast(barW * 2f)
                                drawRoundRect(
                                    color = barColor,
                                    topLeft = Offset(0f, ((size.height - barH) * 0.5f).coerceAtLeast(0f)),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
                                )
                            }
                            .padding(start = 13.5.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        if (emphasizedSingleLine && textMeasurer != null) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val maxWpx = constraints.maxWidth.coerceAtLeast(1)
                                val resolvedFontSize = remember(state.primaryText, maxWpx) {
                                    val candidates = listOf(15.5f, 14.5f, 13.5f, 12.5f, 11.5f)
                                    candidates.firstOrNull { sp ->
                                        val measured = textMeasurer.measure(
                                            text = state.primaryText,
                                            style = TextStyle(
                                                fontSize = sp.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            maxLines = 1,
                                            softWrap = false,
                                            constraints = Constraints(maxWidth = maxWpx)
                                        )
                                        !measured.hasVisualOverflow && measured.lineCount == 1
                                    }?.sp ?: 11.sp
                                }
                                Text(
                                    text = state.primaryText,
                                    fontSize = resolvedFontSize,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = (resolvedFontSize.value + 4f).sp,
                                    color = primaryColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Text(
                                text = state.primaryText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 18.sp,
                                color = primaryColor,
                                maxLines = if (state.secondaryCaption != null) 1 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (state.secondaryCaption != null) {
                            Text(
                                text = state.secondaryCaption,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = inkColor.copy(alpha = 0.58f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        NowPlayingLyricBannerStyle.BORDERLESS_BOLD -> {
            Row(
                modifier = modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClick)
                    .padding(horizontal = 2.dp, vertical = 2.dp)
                    .testTag("now_playing_current_lyric_banner"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lyrics,
                    contentDescription = "Current Lyric Line",
                    tint = accentColor.copy(alpha = if (displayState.isMutedCue) 0.62f else 0.92f),
                    modifier = Modifier.size(14.dp)
                )
                AnimatedContent(
                    targetState = displayState,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(180)) + slideInVertically { it / 3 })
                            .togetherWith(fadeOut(animationSpec = tween(140)) + slideOutVertically { -it / 3 })
                    },
                    modifier = Modifier.weight(1f, fill = false),
                    label = "np_live_lyric_line"
                ) { state ->
                    val compactText = if (state.secondaryCaption != null) {
                        "${state.primaryText} · Plain"
                    } else {
                        state.primaryText
                    }
                    Text(
                        text = compactText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        NowPlayingLyricBannerStyle.CARD_BOX -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = containerColor,
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.28f)),
                modifier = modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onClick)
                    .testTag("now_playing_current_lyric_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lyrics,
                        contentDescription = "Current Lyric Line",
                        tint = accentColor.copy(alpha = if (displayState.isMutedCue) 0.65f else 1f),
                        modifier = Modifier.size(14.dp)
                    )
                    AnimatedContent(
                        targetState = displayState,
                        transitionSpec = {
                            (fadeIn(animationSpec = tween(180)) + slideInVertically { it / 3 })
                                .togetherWith(fadeOut(animationSpec = tween(140)) + slideOutVertically { -it / 3 })
                        },
                        modifier = Modifier.weight(1f, fill = false),
                        label = "np_live_lyric_line"
                    ) { state ->
                        val compactText = if (state.secondaryCaption != null) {
                            "${state.primaryText} · Plain"
                        } else {
                            state.primaryText
                        }
                        Text(
                            text = compactText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (state.isMutedCue) inkColor.copy(alpha = 0.72f) else inkColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
