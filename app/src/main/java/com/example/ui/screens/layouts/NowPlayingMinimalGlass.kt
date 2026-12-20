package com.example.ui.screens.layouts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Lyrics
import com.example.data.model.Song
import com.example.service.PlaybackState
import com.example.ui.components.AdvancedSongInfoRow
import com.example.ui.components.AlbumArtView
import com.example.ui.components.NowPlayingVolumeBar
import com.example.ui.theme.*
import com.example.util.AudioRouteInfo
import com.example.util.AudioTechnicalInfo
import com.example.util.HapticUtils
import kotlinx.coroutines.flow.StateFlow

@Composable
fun NowPlayingMinimalGlass(
    playbackState: PlaybackState,
    positionMs: Long = playbackState.positionMs,
    currentLyrics: Lyrics?,
    audioRouteInfo: AudioRouteInfo,
    isCastingToTv: Boolean = false,
    castDeviceName: String? = null,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onFavoriteToggle: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onOpenAudioOutputSwitcher: () -> Unit,
    onOpenQueueSheet: () -> Unit,
    onOpenLyricsSheet: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenOptionsMenu: () -> Unit = {},
    waveformStyle: String = "SNAKE",
    gesturePlaybackEnabled: Boolean = true,
    playbackPositionFlow: StateFlow<Long>? = null,
    showVolumeBar: Boolean = false,
    showAdvancedSongInfo: Boolean = false,
    audioTechnicalInfo: AudioTechnicalInfo? = null,
    showRemainingTime: Boolean = false,
    onToggleShowRemainingTime: () -> Unit = {},
    showSeekButtons: Boolean = false,
    backwardSeconds: Int = 10,
    forwardSeconds: Int = 10,
    onSeekBackward: () -> Unit = {},
    onSeekForward: () -> Unit = {},
    showCurrentLyricLineInNowPlaying: Boolean = false,
    lyricsSyncOffsetMs: Long = 0L,
    onArtistClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val song = playbackState.currentSong ?: return
    val context = LocalContext.current

    val duration = (if (playbackState.durationMs > 0L) playbackState.durationMs else song.durationMs).coerceAtLeast(1L)

    fun formatTime(ms: Long): String {
        val totalSecs = (ms / 1000).coerceAtLeast(0)
        val mins = totalSecs / 60
        val secs = totalSecs % 60
        return "%d:%02d".format(mins, secs)
    }

    val glassConfig = LocalGlassThemeConfig.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BentoBackground)
    ) {
        if (glassConfig.gradientEnabled) {
            GlassGradientBackdrop()
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                BentoBackground,
                                BentoCardSurface,
                                BentoBackground
                            )
                        )
                    )
            )
        }
        val adaptiveMetrics = LocalAdaptiveMetrics.current
        val glassHorizontalPad = if (adaptiveMetrics.isCompactNarrow) 16.dp else 24.dp
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val containerMaxHeight = maxHeight
            val spaceBudget = com.example.ui.components.resolveNowPlayingSpaceBudget(
                availableHeightDp = containerMaxHeight.value,
                baseRequiredHeightDp = 505f,
                wantSeekButtons = showSeekButtons,
                wantVolumeBar = showVolumeBar,
                wantAdvancedInfo = showAdvancedSongInfo,
                wantCurrentLyric = showCurrentLyricLineInNowPlaying,
                seekRowHeightDp = 46f,
                volumeBarHeightDp = 34f,
                advancedInfoHeightDp = 22f,
                currentLyricHeightDp = 32f
            )
            val isCompactGlass = containerMaxHeight < 640.dp || adaptiveMetrics.isShortScreen
            val idleScale = com.example.ui.components.resolveNowPlayingIdleScale(
                availableHeightDp = containerMaxHeight.value,
                baseRequiredHeightDp = 505f,
                budget = spaceBudget
            )
            val idleT = if (isCompactGlass) 0f else ((idleScale - 1f) / 0.18f).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = adaptiveMetrics.playerContentMaxWidth)
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = glassHorizontalPad, vertical = if (isCompactGlass) 6.dp else (10f + 4f * idleT).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (isCompactGlass) 5.dp else (8f + 8f * idleT).dp)
            ) {
            val effectiveCasting = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Close", tint = BentoTextPrimary, modifier = Modifier.size(26.dp))
                }
                if (effectiveCasting) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = BentoPrimary.copy(alpha = 0.16f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(horizontal = 6.dp)
                            .testTag("now_playing_casting_tv_status")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = "Playing in TV",
                                tint = BentoPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (!castDeviceName.isNullOrBlank()) "Playing in TV · $castDeviceName" else "Playing in TV",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Output locked while casting",
                                tint = BentoPrimary.copy(alpha = 0.8f),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                } else {
                    Text("MINIMAL GLASS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = BentoPrimary, letterSpacing = 1.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onOpenOptionsMenu, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = BentoTextPrimary, modifier = Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = {
                            if (!effectiveCasting) onOpenAudioOutputSwitcher()
                        },
                        enabled = !effectiveCasting,
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("audio_output_route_button")
                    ) {
                        Icon(
                            imageVector = if (effectiveCasting) Icons.Default.Tv else Icons.Default.SpeakerGroup,
                            contentDescription = if (effectiveCasting) "Playing in TV (Output locked)" else "Audio Output",
                            tint = if (effectiveCasting) BentoPrimary.copy(alpha = 0.55f) else BentoPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Glass Frosted Card Artwork (stays centered and full-size; renders at most one lyric banner)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                val baseCardSize = minOf(maxHeight * 0.96f, maxWidth * 0.90f, 324.dp).coerceAtLeast(116.dp)
                val bottomSlack = ((maxHeight - baseCardSize) * 0.5f).coerceAtLeast(0.dp)
                val centerLyricInSlack = spaceBudget.showCurrentLyric && bottomSlack >= 40.dp
                val showFallbackLyric = !centerLyricInSlack && spaceBudget.showCurrentLyric
                val cardSize = if (showFallbackLyric) {
                    minOf((maxHeight - 28.dp).coerceAtLeast(116.dp) * 0.96f, maxWidth * 0.90f, 324.dp).coerceAtLeast(116.dp)
                } else {
                    baseCardSize
                }

                val artCard: @Composable () -> Unit = {
                    com.example.ui.components.AlbumArtGestureBox(
                        enabled = gesturePlaybackEnabled,
                        isPlaying = playbackState.isPlaying,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipPrevious = onSkipPrevious,
                        onSkipNext = onSkipNext
                    ) {
                        Surface(
                            shape = RoundedCornerShape(28.dp),
                            color = BentoCardSurface.copy(alpha = 0.7f),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .size(cardSize)
                                .padding(if (isCompactGlass) 4.dp else 6.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(if (isCompactGlass) 10.dp else 14.dp)) {
                                AlbumArtView(
                                    song = song,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(20.dp)),
                                    cornerRadius = 20,
                                    forceHighResOnline = true
                                )
                            }
                        }
                    }
                }

                if (centerLyricInSlack) {
                    artCard()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(bottomSlack)
                            .align(Alignment.BottomCenter),
                        contentAlignment = Alignment.Center
                    ) {
                        com.example.ui.components.NowPlayingCurrentLyricBanner(
                            enabled = true,
                            hasSufficientSpace = true,
                            currentLyrics = currentLyrics,
                            positionMs = positionMs,
                            playbackPositionFlow = playbackPositionFlow,
                            lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onOpenLyricsSheet()
                            },
                            inkColor = BentoTextPrimary,
                            accentColor = BentoPrimary,
                            containerColor = Color.Transparent,
                            style = com.example.ui.components.NowPlayingLyricBannerStyle.CAST_ACCENT_BAR,
                            emphasizedSingleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 4.dp)
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            artCard()
                        }
                        if (showFallbackLyric) {
                            com.example.ui.components.NowPlayingCurrentLyricBanner(
                                enabled = showCurrentLyricLineInNowPlaying,
                                hasSufficientSpace = true,
                                currentLyrics = currentLyrics,
                                positionMs = positionMs,
                                playbackPositionFlow = playbackPositionFlow,
                                lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    onOpenLyricsSheet()
                                },
                                inkColor = BentoTextPrimary,
                                accentColor = BentoPrimary,
                                containerColor = Color.Transparent,
                                style = com.example.ui.components.NowPlayingLyricBannerStyle.CAST_ACCENT_BAR,
                                emphasizedSingleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp, bottom = if (isCompactGlass) 0.dp else 2.dp)
                            )
                        }
                    }
                }
            }

            // Title & Artist
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (isCompactGlass) 2.dp else 3.dp)
            ) {
                Text(
                    text = song.displayTitle,
                    fontSize = if (isCompactGlass) 20.sp else (22f + 2f * idleT).sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.displayArtist,
                    fontSize = if (isCompactGlass) 13.sp else (14f + 1f * idleT).sp,
                    color = BentoTextSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = onArtistClick != null) { onArtistClick?.invoke() }
                        .padding(horizontal = 8.dp, vertical = 1.dp)
                        .testTag("now_playing_artist_name")
                )
                if (spaceBudget.showAdvancedInfo && audioTechnicalInfo != null) {
                    AdvancedSongInfoRow(
                        info = audioTechnicalInfo,
                        inkColor = BentoTextPrimary,
                        centered = true,
                        usePillSurface = false
                    )
                }
            }

            // Waveform & Progress Seeker
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                com.example.ui.components.NowPlayingWaveformVisualizer(
                    trackId = song.id,
                    progressMs = positionMs,
                    durationMs = duration,
                    isPlaying = playbackState.isPlaying,
                    style = waveformStyle,
                    accentColor = BentoPrimary,
                    onSeekTo = onSeekTo,
                    playbackPositionFlow = playbackPositionFlow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isCompactGlass) 34.dp else (40f + 6f * idleT).dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    com.example.ui.components.PlaybackPositionText(playbackPositionFlow, positionMs, duration, fontSize = 11.sp, color = BentoTextSecondary)
                    com.example.ui.components.PlaybackDurationToggleText(
                        playbackPositionFlow = playbackPositionFlow,
                        positionMs = positionMs,
                        durationMs = duration,
                        showRemainingTime = showRemainingTime,
                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                        fontSize = 11.sp,
                        color = BentoTextSecondary
                    )
                }
            }

            // Glass Pill Transport Control
            Surface(
                shape = RoundedCornerShape(32.dp),
                color = BentoCardSurface,
                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = (8f + 4f * idleT).dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isShuffleActive = playbackState.isShuffleEnabled
                    IconButton(onClick = onToggleShuffle, modifier = Modifier.size((38f + 6f * idleT).dp)) {
                        Icon(
                            if (isShuffleActive) Icons.Default.Shuffle else Icons.Outlined.Shuffle,
                            contentDescription = if (isShuffleActive) "Shuffle on" else "Shuffle off",
                            tint = BentoTextPrimary,
                            modifier = Modifier.size(((if (isShuffleActive) 25f else 21f) + 4f * idleT).dp)
                        )
                    }
                    IconButton(onClick = onSkipPrevious, modifier = Modifier.size((44f + 6f * idleT).dp)) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Prev", tint = BentoTextPrimary, modifier = Modifier.size((28f + 5f * idleT).dp))
                    }
                    IconButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            onTogglePlayPause()
                        },
                        modifier = Modifier
                            .size((56f + 10f * idleT).dp)
                            .clip(CircleShape)
                            .background(BentoPrimary)
                            .testTag("glass_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = BentoOnPrimary,
                            modifier = Modifier.size((30f + 6f * idleT).dp)
                        )
                    }
                    IconButton(onClick = onSkipNext, modifier = Modifier.size((44f + 6f * idleT).dp)) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = BentoTextPrimary, modifier = Modifier.size((28f + 5f * idleT).dp))
                    }
                    IconButton(onClick = onToggleRepeat, modifier = Modifier.size((36f + 6f * idleT).dp)) {
                        Icon(
                            imageVector = if (playbackState.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                            contentDescription = "Repeat",
                            tint = if (playbackState.repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF) BentoPrimary else BentoTextSecondary,
                            modifier = Modifier.size((20f + 4f * idleT).dp)
                        )
                    }
                }
            }

            if (spaceBudget.showSeekButtons) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    com.example.ui.components.SeekIntervalButton(
                        seconds = backwardSeconds,
                        isForward = false,
                        onClick = onSeekBackward,
                        tint = BentoTextPrimary,
                        iconSize = 25.dp,
                        touchSize = 44.dp
                    )
                    com.example.ui.components.SeekIntervalButton(
                        seconds = forwardSeconds,
                        isForward = true,
                        onClick = onSeekForward,
                        tint = BentoTextPrimary,
                        iconSize = 25.dp,
                        touchSize = 44.dp
                    )
                }
            }

            if (spaceBudget.showVolumeBar) {
                NowPlayingVolumeBar(
                    inkColor = BentoTextPrimary,
                    accentColor = BentoPrimary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // Audio output status line (shows locked Playing in TV when casting)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = !effectiveCasting) {
                        HapticUtils.performClickHaptic(context)
                        onOpenAudioOutputSwitcher()
                    }
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = if (effectiveCasting) Icons.Default.Tv else audioRouteInfo.icon,
                    contentDescription = if (effectiveCasting) "Playing in TV" else "Audio Output",
                    tint = if (effectiveCasting) BentoPrimary else BentoTextSecondary,
                    modifier = Modifier.size((13f + 2f * idleT).dp)
                )
                Text(
                    text = if (effectiveCasting) "Playing in TV" else audioRouteInfo.name,
                    fontSize = (11.5f + 1f * idleT).sp,
                    fontWeight = if (effectiveCasting) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (effectiveCasting) BentoPrimary else BentoTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (effectiveCasting) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Output locked while casting",
                        tint = BentoTextSecondary,
                        modifier = Modifier.size(11.dp)
                    )
                }
            }

            // Bottom Actions (Swap: Sleep Timer in pos 2, Up-Next Queue in pos 3, Lyrics in pos 4)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onFavoriteToggle, modifier = Modifier.size((36f + 8f * idleT).dp)) {
                    com.example.ui.components.AnimatedFavoriteIcon(
                        isFavorite = song.isFavorite,
                        activeTint = BentoAccentPinkText,
                        inactiveTint = BentoTextSecondary,
                        size = (20f + 4f * idleT).dp,
                        contentDescription = "Favorite",
                        animationKey = song.id
                    )
                }
                IconButton(onClick = onOpenSleepTimer, modifier = Modifier.size((36f + 8f * idleT).dp)) {
                    Icon(Icons.Default.Bedtime, contentDescription = "Sleep Timer", tint = BentoTextSecondary, modifier = Modifier.size((20f + 4f * idleT).dp))
                }
                IconButton(onClick = onOpenQueueSheet, modifier = Modifier.size((36f + 8f * idleT).dp)) {
                    Icon(Icons.Default.QueueMusic, contentDescription = "Up-Next Queue", tint = BentoPrimary, modifier = Modifier.size((20f + 4f * idleT).dp))
                }
                IconButton(onClick = onOpenLyricsSheet, modifier = Modifier.size((36f + 8f * idleT).dp)) {
                    Icon(Icons.Default.Lyrics, contentDescription = "Lyrics", tint = BentoTextSecondary, modifier = Modifier.size((20f + 4f * idleT).dp))
                }
            }
        }
        }
    }
}
