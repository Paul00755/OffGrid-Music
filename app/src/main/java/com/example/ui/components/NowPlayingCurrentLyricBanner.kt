package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Lyrics
import kotlinx.coroutines.flow.StateFlow

private val TIMESTAMP_STRIP_REGEX = Regex("""\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?\]""")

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
    val cleaned = lines[activeIdx].second
        .replace(TIMESTAMP_STRIP_REGEX, "")
        .replace("🎼", "♪")
        .replace("🎵", "♪")
        .replace("🎶", "♪")
        .trim()
    return cleaned.takeIf { it.isNotBlank() }
}

/**
 * Displays the active synchronized lyric line directly on Now Playing layouts when enabled,
 * adapting dynamically to lyric changes, timeline seeking, and [lyricsSyncOffsetMs] adjustments,
 * and strictly respecting [hasSufficientSpace].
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
    modifier: Modifier = Modifier
) {
    if (!enabled || !hasSufficientSpace) return

    val livePosState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    val effectivePosition = remember(livePosState, positionMs) {
        derivedStateOf {
            val live = livePosState?.value
            if (live != null && (live > 0L || positionMs == 0L)) live else positionMs
        }
    }

    val currentLineText by remember(currentLyrics, lyricsSyncOffsetMs, positionMs, livePosState) {
        derivedStateOf {
            resolveCurrentLyricDisplayLine(
                lyrics = currentLyrics,
                rawPositionMs = effectivePosition.value,
                offsetMs = lyricsSyncOffsetMs
            )
        }
    }

    val activeLine = currentLineText ?: return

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
                tint = accentColor,
                modifier = Modifier.size(14.dp)
            )
            AnimatedContent(
                targetState = activeLine,
                transitionSpec = {
                    (fadeIn(animationSpec = tween(180)) + slideInVertically { it / 3 })
                        .togetherWith(fadeOut(animationSpec = tween(140)) + slideOutVertically { -it / 3 })
                },
                modifier = Modifier.weight(1f, fill = false),
                label = "np_live_lyric_line"
            ) { line ->
                Text(
                    text = line,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
