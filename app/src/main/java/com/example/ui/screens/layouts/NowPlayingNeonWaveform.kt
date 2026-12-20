package com.example.ui.screens.layouts

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Lyrics
import com.example.service.PlaybackState
import com.example.ui.components.AdvancedSongInfoRow
import com.example.ui.components.AlbumArtView
import com.example.ui.components.NowPlayingVolumeBar
import com.example.ui.theme.*
import com.example.util.ArtworkColorExtractor
import com.example.util.AudioRouteInfo
import com.example.util.AudioTechnicalInfo
import com.example.util.HapticUtils
import kotlinx.coroutines.flow.StateFlow

/**
 * Redesigned Neon Studio layout inspired by the clean Apple-style full-art dual-tone gradient stage:
 * - Full-screen smooth vertical gradient extracted from the song's artwork colors
 * - Large centered rounded-square album cover without cluttered borders
 * - Sleek thin seekbar directly underneath with elapsed & negative remaining timestamps
 * - Centered bold track title & artist (+ optional advanced audio specs)
 * - Clean borderless 5-icon transport bar: Shuffle, Rewind, Play/Pause, Fast-Forward, Favorite
 * - Optional sleek volume seek bar
 * - Minimal bottom utility strip: More (•••), compact Lyrics/Queue/Timer/Repeat shortcuts, Audio Output
 */
@Composable
fun NowPlayingNeonWaveform(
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
    val livePosState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    val livePositionMs = (livePosState?.value ?: positionMs).coerceIn(0L, duration)

    val glassConfig = com.example.ui.theme.LocalGlassThemeConfig.current
    val baseBg = BentoBackground
    val primaryThemeColor = BentoPrimary
    val isDarkTheme = baseBg.luminance() < 0.5f
    val useRichDark = glassConfig.useDarkColors || glassConfig.isCustomDarkAccent

    val fallbackTop = primaryThemeColor.toAdaptiveThemeAccent(
        useDarkColors = useRichDark,
        preserveExactDark = glassConfig.isCustomDarkAccent
    )
    val fallbackBottom = glassConfig.secondaryTintColor.toAdaptiveCompanionHue(
        useDarkColors = useRichDark,
        preserveExactDark = glassConfig.isCustomDarkAccent
    )

    val initialCachedPair = remember(song.id, song.artworkUri, glassConfig.isDynamicArtworkEnabled) {
        if (glassConfig.isDynamicArtworkEnabled) {
            ArtworkColorExtractor.getCachedDualGradientForSongSync(context, song)
        } else {
            null
        }
    }
    var extractedPair by remember(song.id, song.artworkUri, glassConfig.isDynamicArtworkEnabled) {
        mutableStateOf(initialCachedPair)
    }
    LaunchedEffect(song.id, song.artworkUri, glassConfig.isDynamicArtworkEnabled) {
        if (glassConfig.isDynamicArtworkEnabled) {
            val extracted = ArtworkColorExtractor.extractDualGradientColorsForSong(context, song)
            if (extracted != null) {
                extractedPair = extracted
            }
        } else {
            extractedPair = null
        }
    }

    val activePair = if (glassConfig.isDynamicArtworkEnabled && extractedPair != null) {
        extractedPair!!
    } else {
        fallbackTop to fallbackBottom
    }

    val targetTopBg = remember(activePair.first, useRichDark) {
        if (useRichDark) {
            activePair.first.ensureNeonDarkStage(isBottom = false)
        } else {
            activePair.first.ensureNeonPastelStage(isBottom = false)
        }
    }
    val targetBottomBg = remember(activePair.second, useRichDark) {
        if (useRichDark) {
            activePair.second.ensureNeonDarkStage(isBottom = true)
        } else {
            activePair.second.ensureNeonPastelStage(isBottom = true)
        }
    }
    val targetMidBg = remember(targetTopBg, targetBottomBg) {
        androidx.compose.ui.graphics.lerp(targetTopBg, targetBottomBg, 0.50f)
    }

    val topBgColor by animateColorAsState(
        targetValue = targetTopBg,
        animationSpec = tween(460),
        label = "neon_top_gradient"
    )
    val midBgColor by animateColorAsState(
        targetValue = targetMidBg,
        animationSpec = tween(460),
        label = "neon_mid_gradient"
    )
    val bottomBgColor by animateColorAsState(
        targetValue = targetBottomBg,
        animationSpec = tween(460),
        label = "neon_bottom_gradient"
    )

    // Always render Neon Studio controls, waveforms, icons, and typography in crisp white
    val primaryInk = Color.White
    val secondaryInk = Color.White.copy(alpha = 0.78f)
    val topBarInk = Color.White
    val harmonizedTopAccent = Color.White

    var isDraggingSeek by remember(song.id) { mutableStateOf(false) }
    var dragFraction by remember(song.id) { mutableFloatStateOf(0f) }

    val activeFraction = if (isDraggingSeek) {
        dragFraction
    } else {
        (livePositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }
    val effectiveSeekMs = if (isDraggingSeek) (dragFraction * duration).toLong() else livePositionMs
    val remainingMs = (duration - effectiveSeekMs).coerceAtLeast(0L)

    fun formatTime(ms: Long): String {
        val totalSecs = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(totalSecs / 60L, totalSecs % 60L)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.00f to topBgColor,
                    0.26f to androidx.compose.ui.graphics.lerp(topBgColor, midBgColor, 0.28f),
                    0.54f to midBgColor,
                    0.80f to androidx.compose.ui.graphics.lerp(midBgColor, bottomBgColor, 0.72f),
                    1.00f to bottomBgColor
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        val adaptiveMetrics = LocalAdaptiveMetrics.current
        val neonHorizontalPad = if (adaptiveMetrics.isCompactNarrow) 16.dp else 24.dp
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val containerMaxHeight = maxHeight
            val spaceBudget = com.example.ui.components.resolveNowPlayingSpaceBudget(
                availableHeightDp = containerMaxHeight.value,
                baseRequiredHeightDp = 520f,
                wantSeekButtons = showSeekButtons,
                wantVolumeBar = showVolumeBar,
                wantAdvancedInfo = showAdvancedSongInfo,
                wantCurrentLyric = showCurrentLyricLineInNowPlaying,
                seekRowHeightDp = 46f,
                volumeBarHeightDp = 34f,
                advancedInfoHeightDp = 22f,
                currentLyricHeightDp = 32f
            )
            val isCompactNeon = containerMaxHeight < 640.dp || adaptiveMetrics.isShortScreen
            val idleScale = com.example.ui.components.resolveNowPlayingIdleScale(
                availableHeightDp = containerMaxHeight.value,
                baseRequiredHeightDp = 520f,
                budget = spaceBudget
            )
            val idleT = if (isCompactNeon) 0f else ((idleScale - 1f) / 0.18f).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = adaptiveMetrics.playerContentMaxWidth)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = neonHorizontalPad, vertical = if (isCompactNeon) 5.dp else (9f + 4f * idleT).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (isCompactNeon) 4.dp else (7f + 8f * idleT).dp)
            ) {
            val effectiveCasting = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST
            // Subtle Top Handle & Collapse Affordance (+ Playing in TV status pill when casting)
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Collapse Now Playing",
                        tint = topBarInk.copy(alpha = 0.85f),
                        modifier = Modifier.size(26.dp)
                    )
                }

                if (effectiveCasting) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.16f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .padding(horizontal = 52.dp)
                            .testTag("now_playing_casting_tv_status")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = "Playing in TV",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (!castDeviceName.isNullOrBlank()) "Playing in TV · $castDeviceName" else "Playing in TV",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Output locked while casting",
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(topBarInk.copy(alpha = 0.35f))
                    )
                }
            }

            // Large Centered Rounded-Square Album Art (stays centered and unreduced; renders at most one lyric banner)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                val baseArtSize = minOf(maxWidth * 0.94f, maxHeight * 0.96f, 340.dp).coerceAtLeast(120.dp)
                val bottomSlack = ((maxHeight - baseArtSize) * 0.5f).coerceAtLeast(0.dp)
                val centerLyricInSlack = spaceBudget.showCurrentLyric && bottomSlack >= 40.dp
                val showFallbackLyric = !centerLyricInSlack && spaceBudget.showCurrentLyric
                val maxArtSize = if (showFallbackLyric) {
                    minOf(maxWidth * 0.94f, (maxHeight - 28.dp).coerceAtLeast(120.dp) * 0.96f, 340.dp).coerceAtLeast(120.dp)
                } else {
                    baseArtSize
                }

                val artView: @Composable () -> Unit = {
                    com.example.ui.components.AlbumArtGestureBox(
                        enabled = gesturePlaybackEnabled,
                        isPlaying = playbackState.isPlaying,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipPrevious = onSkipPrevious,
                        onSkipNext = onSkipNext
                    ) {
                        Box(
                            modifier = Modifier
                                .size(maxArtSize)
                                .shadow(elevation = 24.dp, shape = RoundedCornerShape(16.dp), clip = false)
                                .clip(RoundedCornerShape(16.dp))
                        ) {
                            AlbumArtView(
                                song = song,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 16,
                                forceHighResOnline = true
                            )
                        }
                    }
                }

                if (centerLyricInSlack) {
                    artView()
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
                            positionMs = livePositionMs,
                            playbackPositionFlow = playbackPositionFlow,
                            lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onOpenLyricsSheet()
                            },
                            inkColor = primaryInk,
                            accentColor = harmonizedTopAccent,
                            containerColor = Color.Transparent,
                            style = com.example.ui.components.NowPlayingLyricBannerStyle.CAST_ACCENT_BAR,
                            emphasizedSingleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, end = 4.dp)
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
                            artView()
                        }
                        if (showFallbackLyric) {
                            com.example.ui.components.NowPlayingCurrentLyricBanner(
                                enabled = showCurrentLyricLineInNowPlaying,
                                hasSufficientSpace = true,
                                currentLyrics = currentLyrics,
                                positionMs = livePositionMs,
                                playbackPositionFlow = playbackPositionFlow,
                                lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    onOpenLyricsSheet()
                                },
                                inkColor = primaryInk,
                                accentColor = harmonizedTopAccent,
                                containerColor = Color.Transparent,
                                style = com.example.ui.components.NowPlayingLyricBannerStyle.CAST_ACCENT_BAR,
                                emphasizedSingleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 6.dp, end = 4.dp)
                            )
                        }
                    }
                }
            }

            // Seek / Waveform Visualizer & Elapsed / Remaining Timestamps directly below Album Art/Lyric
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (isCompactNeon) 0.dp else 2.dp),
                verticalArrangement = Arrangement.spacedBy(if (isCompactNeon) 2.dp else 4.dp)
            ) {
                com.example.ui.components.NowPlayingWaveformVisualizer(
                    trackId = song.id,
                    progressMs = livePositionMs,
                    durationMs = duration,
                    isPlaying = playbackState.isPlaying,
                    style = waveformStyle,
                    accentColor = harmonizedTopAccent,
                    onSeekTo = onSeekTo,
                    playbackPositionFlow = playbackPositionFlow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isCompactNeon) 30.dp else (34f + 6f * idleT).dp)
                        .testTag("neon_studio_waveform_visualizer")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    com.example.ui.components.PlaybackPositionText(
                        playbackPositionFlow = playbackPositionFlow,
                        positionMs = livePositionMs,
                        durationMs = duration,
                        fontSize = 12.sp,
                        color = secondaryInk
                    )
                    com.example.ui.components.PlaybackDurationToggleText(
                        playbackPositionFlow = playbackPositionFlow,
                        positionMs = livePositionMs,
                        durationMs = duration,
                        showRemainingTime = showRemainingTime,
                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = secondaryInk
                    )
                }
            }

            // Centered Track Title & Artist (+ Optional Advanced Audio Specs)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = song.displayTitle,
                    fontSize = if (isCompactNeon) 20.sp else (23f + 2f * idleT).sp,
                    fontWeight = FontWeight.Bold,
                    color = primaryInk,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = song.displayArtist,
                    fontSize = if (isCompactNeon) 14.sp else (15f + 1f * idleT).sp,
                    fontWeight = FontWeight.Normal,
                    color = secondaryInk,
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
                        inkColor = secondaryInk,
                        centered = true,
                        usePillSurface = false
                    )
                }
            }

            // Borderless Spacious 5-Icon Transport Row (Shuffle | FastRewind | Play/Pause | FastForward | Favorite)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isShuffleActive = playbackState.isShuffleEnabled
                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onToggleShuffle()
                    },
                    modifier = Modifier.size((48f + 4f * idleT).dp)
                ) {
                    Icon(
                        imageVector = if (isShuffleActive) Icons.Default.Shuffle else Icons.Outlined.Shuffle,
                        contentDescription = if (isShuffleActive) "Shuffle on" else "Shuffle off",
                        tint = if (isShuffleActive) harmonizedTopAccent else primaryInk.copy(alpha = 0.48f),
                        modifier = Modifier.size((22f + 4f * idleT).dp)
                    )
                }

                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onSkipPrevious()
                    },
                    modifier = Modifier.size((54f + 6f * idleT).dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FastRewind,
                        contentDescription = "Previous",
                        tint = primaryInk,
                        modifier = Modifier.size((36f + 7f * idleT).dp)
                    )
                }

                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onTogglePlayPause()
                    },
                    modifier = Modifier
                        .size((68f + 10f * idleT).dp)
                        .testTag("neon_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = primaryInk,
                        modifier = Modifier.size((52f + 10f * idleT).dp)
                    )
                }

                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onSkipNext()
                    },
                    modifier = Modifier.size((54f + 6f * idleT).dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FastForward,
                        contentDescription = "Next",
                        tint = primaryInk,
                        modifier = Modifier.size((36f + 7f * idleT).dp)
                    )
                }

                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onFavoriteToggle()
                    },
                    modifier = Modifier.size((48f + 4f * idleT).dp)
                ) {
                    com.example.ui.components.AnimatedFavoriteIcon(
                        isFavorite = song.isFavorite,
                        activeTint = Color.White,
                        inactiveTint = Color.White.copy(alpha = 0.90f),
                        size = (23f + 4f * idleT).dp,
                        contentDescription = "Favorite",
                        animationKey = song.id
                    )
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
                        tint = primaryInk,
                        iconSize = 25.dp,
                        touchSize = 44.dp
                    )
                    com.example.ui.components.SeekIntervalButton(
                        seconds = forwardSeconds,
                        isForward = true,
                        onClick = onSeekForward,
                        tint = primaryInk,
                        iconSize = 25.dp,
                        touchSize = 44.dp
                    )
                }
            }

            // Optional Sleek Volume Seekbar
            if (spaceBudget.showVolumeBar) {
                NowPlayingVolumeBar(
                    inkColor = primaryInk,
                    accentColor = harmonizedTopAccent,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // Bottom Minimal Bar: ••• Options | Compact Tools Pill | Audio Output ((•))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onOpenOptionsMenu()
                    },
                    modifier = Modifier.size((48f + 4f * idleT).dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreHoriz,
                        contentDescription = "More options",
                        tint = primaryInk,
                        modifier = Modifier.size((24f + 4f * idleT).dp)
                    )
                }

                // Subtle center pill housing Audio Output, Repeat, Sleep Timer, and Up-Next Queue
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.White.copy(alpha = 0.16f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = (6f + 4f * idleT).dp, vertical = (2f + 2f * idleT).dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((2f + 2f * idleT).dp)
                    ) {
                        IconButton(
                            onClick = {
                                if (!effectiveCasting) {
                                    HapticUtils.performClickHaptic(context)
                                    onOpenAudioOutputSwitcher()
                                }
                            },
                            enabled = !effectiveCasting,
                            modifier = Modifier
                                .size((38f + 6f * idleT).dp)
                                .testTag("audio_output_route_button")
                        ) {
                            Icon(
                                imageVector = when {
                                    effectiveCasting -> Icons.Default.Tv
                                    audioRouteInfo.name.contains("Speaker", ignoreCase = true) ||
                                        audioRouteInfo.name.contains("Phone", ignoreCase = true) -> Icons.Default.Podcasts
                                    else -> audioRouteInfo.icon
                                },
                                contentDescription = if (effectiveCasting) "Playing in TV (Output locked)" else "Audio Output Device",
                                tint = primaryInk.copy(alpha = if (effectiveCasting) 0.56f else 0.92f),
                                modifier = Modifier.size((18f + 3f * idleT).dp)
                            )
                        }

                        val isRepeatActive = playbackState.repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF
                        IconButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onToggleRepeat()
                            },
                            modifier = Modifier.size((38f + 6f * idleT).dp)
                        ) {
                            Icon(
                                imageVector = if (playbackState.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                contentDescription = "Repeat",
                                tint = if (isRepeatActive) harmonizedTopAccent else primaryInk.copy(alpha = 0.55f),
                                modifier = Modifier.size((18f + 3f * idleT).dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onOpenSleepTimer()
                            },
                            modifier = Modifier.size((38f + 6f * idleT).dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bedtime,
                                contentDescription = "Sleep Timer",
                                tint = primaryInk.copy(alpha = 0.92f),
                                modifier = Modifier.size((17f + 3f * idleT).dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onOpenQueueSheet()
                            },
                            modifier = Modifier.size((38f + 6f * idleT).dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.QueueMusic,
                                contentDescription = "Up Next Queue",
                                tint = primaryInk.copy(alpha = 0.92f),
                                modifier = Modifier.size((18f + 3f * idleT).dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onOpenLyricsSheet()
                    },
                    modifier = Modifier.size((48f + 4f * idleT).dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lyrics,
                        contentDescription = "Lyrics",
                        tint = primaryInk,
                        modifier = Modifier.size((22f + 4f * idleT).dp)
                    )
                }
            }
        }
        }
    }
}

/**
 * Shapes extracted Neon Studio gradient stops into rich studio tones while preserving
 * each dominant color's authentic hue (e.g. blue top + warm brown bottom stay distinctly
 * blue and warm brown) and preserving neutral charcoal/slate for black & white artworks.
 */
internal fun Color.ensureNeonPastelStage(isBottom: Boolean = false): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(this.toArgb(), hsv)
    if (hsv[1] < 0.05f) {
        hsv[1] = 0f
        hsv[2] = if (isBottom) hsv[2].coerceIn(0.14f, 0.28f) else hsv[2].coerceIn(0.24f, 0.38f)
        return Color(android.graphics.Color.HSVToColor(hsv))
    }
    hsv[1] = hsv[1].coerceIn(0.36f, 0.88f)
    val maxValue = when {
        hsv[0] in 45f..70f -> if (isBottom) 0.46f else 0.52f
        hsv[0] in 70f..140f -> if (isBottom) 0.40f else 0.46f
        hsv[0] in 140f..175f -> if (isBottom) 0.44f else 0.50f
        else -> if (isBottom) 0.52f else 0.62f
    }
    val minValue = if (isBottom) 0.20f else 0.30f
    hsv[2] = hsv[2].coerceIn(minValue, maxValue)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

internal fun Color.ensureNeonDarkStage(isBottom: Boolean = false): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(this.toArgb(), hsv)
    if (hsv[1] < 0.05f) {
        hsv[1] = 0f
        hsv[2] = if (isBottom) hsv[2].coerceIn(0.08f, 0.18f) else hsv[2].coerceIn(0.14f, 0.26f)
        return Color(android.graphics.Color.HSVToColor(hsv))
    }
    hsv[1] = hsv[1].coerceIn(0.40f, 0.88f)
    val maxValue = when {
        hsv[0] in 45f..70f -> if (isBottom) 0.30f else 0.36f
        hsv[0] in 70f..140f -> if (isBottom) 0.26f else 0.32f
        hsv[0] in 140f..175f -> if (isBottom) 0.30f else 0.36f
        else -> if (isBottom) 0.36f else 0.44f
    }
    val minValue = if (isBottom) 0.13f else 0.20f
    hsv[2] = hsv[2].coerceIn(minValue, maxValue)
    return Color(android.graphics.Color.HSVToColor(hsv))
}
