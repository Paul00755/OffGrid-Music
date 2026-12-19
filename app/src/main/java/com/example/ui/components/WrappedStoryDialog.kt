package com.example.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.Song
import com.example.data.model.WrappedData
import com.example.ui.theme.*
import com.example.util.StatsCardImageGenerator
import com.example.util.StorySlideImageGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private data class WrappedStoryPalette(
    val isDark: Boolean,
    val canvasBase: Color,
    val canvasDeep: Color,
    val ink: Color,
    val subInk: Color,
    val mutedInk: Color,
    val cardBg: Color,
    val cardElevatedBg: Color,
    val hairline: Color,
    val iconBtnBg: Color,
    val progressIndicator: Color,
    val progressTrack: Color,
    val streakAccent: Color
)

@Composable
private fun rememberWrappedStoryPalette(): WrappedStoryPalette {
    val isDark = BentoBackground.luminance() < 0.5f
    return if (isDark) {
        WrappedStoryPalette(
            isDark = true,
            canvasBase = Color(0xFF101216),
            canvasDeep = Color(0xFF0A0B0E),
            ink = Color(0xFFF5F6F8),
            subInk = Color(0xFFA0A6B4),
            mutedInk = Color(0xFF6B7280),
            cardBg = Color(0xFF171A21),
            cardElevatedBg = Color(0xFF1E222B),
            hairline = Color.White.copy(alpha = 0.11f),
            iconBtnBg = Color.White.copy(alpha = 0.08f),
            progressIndicator = Color.White,
            progressTrack = Color.White.copy(alpha = 0.18f),
            streakAccent = Color(0xFFE8B05C)
        )
    } else {
        WrappedStoryPalette(
            isDark = false,
            canvasBase = Color(0xFFF6F5F2),
            canvasDeep = Color(0xFFECEAE4),
            ink = Color(0xFF15171C),
            subInk = Color(0xFF565C68),
            mutedInk = Color(0xFF7D8390),
            cardBg = Color.White.copy(alpha = 0.92f),
            cardElevatedBg = Color.White,
            hairline = Color(0xFF15171C).copy(alpha = 0.09f),
            iconBtnBg = Color(0xFF15171C).copy(alpha = 0.06f),
            progressIndicator = BentoPrimary,
            progressTrack = Color(0xFF15171C).copy(alpha = 0.14f),
            streakAccent = Color(0xFFB4690E)
        )
    }
}

internal const val STORY_SLIDE_DURATION_MS = 6500
internal const val STORY_HOLD_PAUSE_THRESHOLD_MS = 200L
internal const val STORY_PREVIOUS_ZONE_FRACTION = 0.30f

internal enum class StoryPointerReleaseAction {
    RESUME_ONLY,
    PREVIOUS_SLIDE,
    NEXT_OR_DISMISS
}

internal fun classifyStoryPointerRelease(
    pressDurationMs: Long,
    movedBeyondTouchSlop: Boolean,
    wasConsumedByChild: Boolean,
    releaseX: Float,
    containerWidthPx: Float
): StoryPointerReleaseAction {
    if (wasConsumedByChild || movedBeyondTouchSlop || pressDurationMs >= STORY_HOLD_PAUSE_THRESHOLD_MS) {
        return StoryPointerReleaseAction.RESUME_ONLY
    }
    val safeWidth = containerWidthPx.coerceAtLeast(1f)
    return if (releaseX < safeWidth * STORY_PREVIOUS_ZONE_FRACTION) {
        StoryPointerReleaseAction.PREVIOUS_SLIDE
    } else {
        StoryPointerReleaseAction.NEXT_OR_DISMISS
    }
}

internal fun computeRemainingStoryDurationMs(
    currentProgress: Float,
    totalDurationMs: Int = STORY_SLIDE_DURATION_MS
): Int {
    val clamped = currentProgress.coerceIn(0f, 1f)
    return ((1f - clamped) * totalDurationMs).toInt().coerceAtLeast(1)
}

@Composable
fun WrappedStoryDialog(
    wrappedData: WrappedData,
    timePeriodTitle: String,
    onDismiss: () -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayTopQueue: (List<Song>) -> Unit,
    loadWrappedData: (suspend (Long, Long) -> WrappedData)? = null,
    initialRange: StoryTimeRange? = null
) {
    var currentSlide by remember { mutableIntStateOf(0) }
    var restartSlideNonce by remember { mutableIntStateOf(0) }
    var progressSlideOwner by remember { mutableIntStateOf(-1) }
    var progressRestartOwner by remember { mutableIntStateOf(-1) }
    val totalSlides = 6
    var isPaused by remember { mutableStateOf(false) }
    var isHoldingPointer by remember { mutableStateOf(false) }
    var isHoldUiHidden by remember { mutableStateOf(false) }
    val slideProgress = remember { Animatable(0f) }
    var showSlideShareDialog by remember { mutableStateOf(false) }
    var showSharePeriodDialog by remember { mutableStateOf(false) }
    var showShareCardDialog by remember { mutableStateOf(false) }

    val defaultRange = remember(initialRange, timePeriodTitle) {
        if (initialRange != null) {
            initialRange
        } else {
            val matching = StoryPeriod.values().find { it.label.equals(timePeriodTitle, ignoreCase = true) }
            if (matching != null) {
                StoryTimeRange.forPeriod(matching)
            } else {
                StoryTimeRange.custom(0L, Long.MAX_VALUE, timePeriodTitle)
            }
        }
    }
    var selectedShareRange by remember { mutableStateOf(defaultRange) }
    var activeWrappedData by remember(defaultRange) {
        mutableStateOf(if (loadWrappedData != null) null else wrappedData)
    }
    var isLoadingPeriodData by remember(defaultRange, loadWrappedData) {
        mutableStateOf(loadWrappedData != null)
    }

    LaunchedEffect(defaultRange, loadWrappedData) {
        if (loadWrappedData != null) {
            isLoadingPeriodData = true
            val (start, end) = defaultRange.getTimeRange()
            try {
                activeWrappedData = loadWrappedData(start, end)
            } catch (_: Exception) {
                activeWrappedData = wrappedData
            } finally {
                isLoadingPeriodData = false
            }
        } else {
            activeWrappedData = wrappedData
            isLoadingPeriodData = false
        }
    }

    val resolvedData = activeWrappedData ?: wrappedData

    val palette = rememberWrappedStoryPalette()
    val accentColorInt = BentoPrimary.toArgb()

    if (showSlideShareDialog) {
        StorySlideShareDialog(
            slideIndex = currentSlide,
            wrappedData = resolvedData,
            timePeriodTitle = timePeriodTitle,
            accentColorInt = accentColorInt,
            isDarkTheme = palette.isDark,
            palette = palette,
            onDismiss = {
                showSlideShareDialog = false
                isPaused = false
            }
        )
    }

    if (showSharePeriodDialog) {
        SharePeriodSelectionDialog(
            selectedRange = selectedShareRange,
            onDismiss = {
                showSharePeriodDialog = false
                isPaused = false
            },
            onRangeSelected = { range ->
                selectedShareRange = range
                showSharePeriodDialog = false
                showShareCardDialog = true
            }
        )
    }

    if (showShareCardDialog) {
        ShareStatsCardDialog(
            wrappedData = resolvedData,
            timePeriodTitle = selectedShareRange.displayLabel,
            initialRange = selectedShareRange,
            initialPeriod = selectedShareRange.period,
            loadWrappedData = loadWrappedData,
            onDismiss = {
                showShareCardDialog = false
                isPaused = false
            }
        )
    }

    // Hide story top/bottom overlays when user presses and holds (Instagram Stories / WhatsApp Status feel)
    LaunchedEffect(isHoldingPointer, showSlideShareDialog, showShareCardDialog, showSharePeriodDialog) {
        if (isHoldingPointer && !showSlideShareDialog && !showShareCardDialog && !showSharePeriodDialog) {
            delay(130L)
            isHoldUiHidden = true
        } else {
            isHoldUiHidden = false
        }
    }

    val storyChromeAlpha by animateFloatAsState(
        targetValue = if (isHoldUiHidden) 0f else 1f,
        animationSpec = tween(durationMillis = if (isHoldUiHidden) 180 else 150),
        label = "story_chrome_alpha"
    )

    // Reset slide progress ONLY when navigating to a different slide or explicitly restarting slide 0
    LaunchedEffect(currentSlide, restartSlideNonce) {
        if (progressSlideOwner != currentSlide || progressRestartOwner != restartSlideNonce) {
            progressSlideOwner = currentSlide
            progressRestartOwner = restartSlideNonce
            slideProgress.snapTo(0f)
        }
    }

    // Auto progress timer for stories: pauses in-place and resumes smoothly from remaining progress
    LaunchedEffect(
        currentSlide,
        restartSlideNonce,
        isPaused,
        isLoadingPeriodData,
        showSlideShareDialog,
        showShareCardDialog,
        showSharePeriodDialog
    ) {
        if (!isPaused && !isLoadingPeriodData && !showSlideShareDialog && !showShareCardDialog && !showSharePeriodDialog) {
            if (progressSlideOwner != currentSlide || progressRestartOwner != restartSlideNonce) {
                progressSlideOwner = currentSlide
                progressRestartOwner = restartSlideNonce
                slideProgress.snapTo(0f)
            }
            val remainingMs = computeRemainingStoryDurationMs(slideProgress.value)
            slideProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing)
            )
            if (currentSlide < totalSlides - 1) {
                currentSlide++
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        val accentTint = BentoPrimary
        val topWashColor = if (palette.isDark) {
            lerp(palette.canvasBase, accentTint, 0.14f)
        } else {
            lerp(palette.canvasBase, accentTint, 0.11f)
        }
        val washCenter = when (currentSlide % 3) {
            0 -> Offset(900f, 180f)
            1 -> Offset(160f, 340f)
            else -> Offset(780f, 520f)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(palette.canvasBase, palette.canvasDeep)
                    )
                )
                .background(
                    Brush.radialGradient(
                        colors = listOf(topWashColor.copy(alpha = 0.65f), Color.Transparent),
                        center = washCenter,
                        radius = 1100f
                    )
                )
                .pointerInput(totalSlides) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        val downTimeMs = down.uptimeMillis
                        val downPos = down.position
                        var lastPos = downPos
                        var releaseTimeMs = downTimeMs
                        var movedBeyondSlop = false
                        var consumedByChild = false
                        var releasedCleanly = false

                        isPaused = true
                        isHoldingPointer = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                if (change == null) {
                                    break
                                }
                                lastPos = change.position
                                releaseTimeMs = change.uptimeMillis
                                if (change.isConsumed) {
                                    consumedByChild = true
                                }
                                if ((lastPos - downPos).getDistance() > touchSlop) {
                                    movedBeyondSlop = true
                                }
                                if (!change.pressed) {
                                    releasedCleanly = true
                                    break
                                }
                            }
                        } finally {
                            isHoldingPointer = false
                            isPaused = false
                        }

                        if (releasedCleanly) {
                            val action = classifyStoryPointerRelease(
                                pressDurationMs = (releaseTimeMs - downTimeMs).coerceAtLeast(0L),
                                movedBeyondTouchSlop = movedBeyondSlop,
                                wasConsumedByChild = consumedByChild,
                                releaseX = lastPos.x,
                                containerWidthPx = size.width.toFloat()
                            )
                            when (action) {
                                StoryPointerReleaseAction.RESUME_ONLY -> Unit
                                StoryPointerReleaseAction.PREVIOUS_SLIDE -> {
                                    if (currentSlide > 0) {
                                        currentSlide--
                                    } else {
                                        restartSlideNonce++
                                    }
                                }
                                StoryPointerReleaseAction.NEXT_OR_DISMISS -> {
                                    if (currentSlide < totalSlides - 1) {
                                        currentSlide++
                                    } else {
                                        onDismiss()
                                    }
                                }
                            }
                        }
                    }
                }
                .systemBarsPadding()
                .testTag("wrapped_story_dialog"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Progress Bar & Editorial Masthead (fades out cleanly while holding for full-screen view)
                Column(
                    modifier = Modifier
                        .graphicsLayer { alpha = storyChromeAlpha }
                        .testTag("story_top_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        for (i in 0 until totalSlides) {
                            val progress = when {
                                i < currentSlide -> 1f
                                i == currentSlide -> slideProgress.value
                                else -> 0f
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(2.5.dp)
                                    .clip(CircleShape),
                                color = palette.progressIndicator,
                                trackColor = palette.progressTrack
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.app_logo),
                                contentDescription = "OffGrid Music logo",
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(5.dp))
                            )
                            Text(
                                text = "OffGrid Music",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.3.sp,
                                color = palette.ink,
                                maxLines = 1
                            )
                            Text(
                                text = "•",
                                fontSize = 11.sp,
                                color = palette.mutedInk
                            )
                            Text(
                                text = timePeriodTitle,
                                fontSize = 11.5.sp,
                                color = palette.subInk,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d / %02d", currentSlide + 1, totalSlides),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.mutedInk,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(end = 4.dp)
                            )
                            IconButton(
                                onClick = {
                                    isPaused = true
                                    showSlideShareDialog = true
                                },
                                enabled = !isHoldUiHidden,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(palette.iconBtnBg)
                                    .testTag("story_share_slide_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Share This Slide",
                                    tint = palette.ink,
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            IconButton(
                                onClick = onDismiss,
                                enabled = !isHoldUiHidden,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(palette.iconBtnBg)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = palette.ink,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Slide Content Area
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isLoadingPeriodData) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = BentoPrimary,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "Preparing your listening recap…",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.subInk
                            )
                        }
                    } else {
                        AnimatedContent(
                            targetState = currentSlide,
                            transitionSpec = {
                                if (targetState > initialState) {
                                    (fadeIn(animationSpec = tween(260)) + slideInHorizontally { it / 3 })
                                        .togetherWith(fadeOut(animationSpec = tween(220)) + slideOutHorizontally { -it / 3 })
                                } else {
                                    (fadeIn(animationSpec = tween(260)) + slideInHorizontally { -it / 3 })
                                        .togetherWith(fadeOut(animationSpec = tween(220)) + slideOutHorizontally { it / 3 })
                                }
                            },
                            label = "slide_transition"
                        ) { slide ->
                            when (slide) {
                                0 -> SlideMinutesAndArchetype(resolvedData, timePeriodTitle, palette)
                                1 -> SlideTopTrack(resolvedData, onPlaySong, palette)
                                2 -> SlideTop5Leaderboard(resolvedData, onPlaySong, palette)
                                3 -> SlideTopArtistsAlbums(resolvedData, palette)
                                4 -> SlideTimeOfDay(resolvedData, palette)
                                5 -> SlideSummaryCard(
                                    data = resolvedData,
                                    timePeriodTitle = timePeriodTitle,
                                    onPlayTopQueue = onPlayTopQueue,
                                    onDismiss = onDismiss,
                                    onShareStatsCard = {
                                        isPaused = true
                                        showSharePeriodDialog = true
                                    },
                                    palette = palette
                                )
                            }
                        }
                    }
                }

                // Minimal Footer Navigation Hint (fades out cleanly alongside top bar while holding)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp)
                        .graphicsLayer { alpha = storyChromeAlpha },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (currentSlide > 0) "Previous" else "",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedInk
                    )
                    Text(
                        text = if (isPaused) "Paused" else "Hold to pause",
                        fontSize = 10.5.sp,
                        color = palette.mutedInk.copy(alpha = 0.7f)
                    )
                    Text(
                        text = if (currentSlide < totalSlides - 1) "Next" else "Done",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.mutedInk
                    )
                }
            }
        }
    }
}

@Composable
private fun SlideMinutesAndArchetype(
    data: WrappedData,
    timePeriodTitle: String,
    palette: WrappedStoryPalette
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Editorial Eyebrow + Oversized Duration Display
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "${timePeriodTitle.uppercase()}  •  LISTENING TIME",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BentoPrimary
            )
            Text(
                text = if (data.totalMinutes >= 60L) {
                    formatListeningDuration(data.totalMinutes * 60_000L)
                } else {
                    "${data.totalMinutes} min${if (data.totalMinutes == 1L) "" else "s"}"
                },
                fontSize = 48.sp,
                lineHeight = 52.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.6).sp,
                color = palette.ink,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
            val daysCount = data.activeDaysCount
            val daysText = if (daysCount == 1) "1 active day" else "$daysCount active days"
            Text(
                text = "${data.totalTracks} plays across $daysText",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.subInk
            )
        }

        // Single Unified 3-Column Metric Strip
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StoryStatColumn(
                    value = "${data.uniqueTracks}",
                    label = "Unique Tracks",
                    valueColor = palette.ink,
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(palette.hairline)
                )
                StoryStatColumn(
                    value = "${data.currentStreakDays}d",
                    label = "Current Streak",
                    valueColor = palette.streakAccent,
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(palette.hairline)
                )
                StoryStatColumn(
                    value = "${data.longestStreakDays}d",
                    label = "Best Streak",
                    valueColor = BentoPrimary,
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Listener Profile Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "LISTENER PROFILE",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoPrimary,
                    letterSpacing = 1.5.sp
                )
                Text(
                    text = data.listenerArchetype,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    color = palette.ink
                )
                Text(
                    text = data.archetypeDescription,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = palette.subInk
                )
            }
        }
    }
}

@Composable
private fun StoryStatColumn(
    value: String,
    label: String,
    valueColor: Color,
    palette: WrappedStoryPalette,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = palette.subInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SlideTopTrack(
    data: WrappedData,
    onPlaySong: (Song) -> Unit,
    palette: WrappedStoryPalette
) {
    val song = data.topSong
    val infiniteTransition = rememberInfiniteTransition(label = "vinyl")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(16000, easing = LinearEasing)
        ),
        label = "rotation"
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = "NO. 01  •  MOST PLAYED TRACK",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BentoPrimary
            )
        }

        if (song != null) {
            // Album Sleeve with Matte Vinyl Disc Peeking Out
            Box(
                modifier = Modifier
                    .width(248.dp)
                    .height(196.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                // Peeking matte vinyl disc on the right
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(168.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF13151B))
                        .border(1.5.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                        .rotate(rotation),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(124.dp)
                            .clip(CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(BentoPrimary.copy(alpha = 0.85f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF13151B))
                        )
                    }
                }

                // Crisp Full-Resolution Square Album Sleeve
                Box(
                    modifier = Modifier
                        .size(192.dp)
                        .shadow(16.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.dp, palette.hairline, RoundedCornerShape(18.dp))
                ) {
                    AlbumArtView(
                        song = song,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 18,
                        forceHighResOnline = true
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = song.displayTitle,
                    fontSize = 26.sp,
                    lineHeight = 31.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.displayArtist,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.subInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.cardBg,
                border = BorderStroke(1.dp, palette.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = null,
                            tint = BentoPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${data.topSongPlayCount} play${if (data.topSongPlayCount == 1) "" else "s"}",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.ink,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    if (data.topSongDurationMs > 0L) {
                        Text(
                            text = formatListeningDuration(data.topSongDurationMs),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoPrimary,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                }
            }

            Button(
                onClick = { onPlaySong(song) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = BentoPrimary,
                    contentColor = BentoOnPrimary
                ),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Play Track",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
        } else {
            Text(
                text = "No track plays recorded in this period",
                fontSize = 14.sp,
                color = palette.subInk
            )
        }
    }
}

@Composable
private fun SlideTop5Leaderboard(
    data: WrappedData,
    onPlaySong: (Song) -> Unit,
    palette: WrappedStoryPalette
) {
    val top5 = data.topSongs.take(5)
    val maxPlays = (top5.firstOrNull()?.playCount ?: 1).coerceAtLeast(1)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = "TOP 5 ROTATION",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BentoPrimary
            )
            Text(
                text = "Tracks you returned to most",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                color = palette.ink
            )
        }

        if (top5.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = palette.cardBg,
                border = BorderStroke(1.dp, palette.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    top5.forEachIndexed { index, song ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 0.6.dp,
                                color = palette.hairline,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlaySong(song) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d", index + 1),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (index == 0) BentoPrimary else palette.mutedInk,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.width(26.dp)
                            )
                            AlbumArtView(
                                song = song,
                                modifier = Modifier.size(42.dp),
                                cornerRadius = 8
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.displayTitle,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = song.displayArtist,
                                    fontSize = 12.sp,
                                    color = palette.subInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (song.playCount > 0) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${song.playCount}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (index == 0) BentoPrimary else palette.ink,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                    val barFraction = (song.playCount.toFloat() / maxPlays.toFloat()).coerceIn(0.14f, 1f)
                                    Box(
                                        modifier = Modifier
                                            .width(42.dp)
                                            .height(3.5.dp)
                                            .clip(CircleShape)
                                            .background(palette.progressTrack)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(barFraction)
                                                .fillMaxHeight()
                                                .align(Alignment.CenterEnd)
                                                .clip(CircleShape)
                                                .background(if (index == 0) BentoPrimary else palette.subInk)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Text(
                text = "Keep listening to unlock your top 5 tracks.",
                fontSize = 14.sp,
                color = palette.subInk,
                modifier = Modifier.padding(top = 24.dp)
            )
        }
    }
}

@Composable
private fun SlideTopArtistsAlbums(
    data: WrappedData,
    palette: WrappedStoryPalette
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = "ARTISTS & ALBUMS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BentoPrimary
            )
            Text(
                text = "Who defined this period",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                color = palette.ink
            )
        }

        // Top Artists Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "TOP ARTISTS",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                    color = palette.subInk
                )
                Spacer(modifier = Modifier.height(10.dp))

                val artists = data.topArtists.take(4)
                val maxArtistPlays = (artists.firstOrNull()?.playCount ?: 1).coerceAtLeast(1)
                if (artists.isNotEmpty()) {
                    artists.forEachIndexed { idx, artist ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = palette.hairline,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%02d", idx + 1),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (idx == 0) BentoPrimary else palette.mutedInk,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        modifier = Modifier.width(24.dp)
                                    )
                                    Text(
                                        text = artist.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = if (artist.totalDurationMs > 0L) {
                                        "${artist.playCount} plays • ${formatListeningDuration(artist.totalDurationMs)}"
                                    } else {
                                        "${artist.playCount} plays"
                                    },
                                    fontSize = 11.sp,
                                    color = palette.subInk,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (artist.playCount.toFloat() / maxArtistPlays.toFloat()).coerceIn(0.08f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = if (idx == 0) BentoPrimary else palette.subInk.copy(alpha = 0.55f),
                                trackColor = palette.progressTrack
                            )
                        }
                    }
                } else {
                    Text(
                        text = "No artist stats yet",
                        fontSize = 12.5.sp,
                        color = palette.mutedInk
                    )
                }
            }
        }

        // Top Albums Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "TOP ALBUMS",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                    color = palette.subInk
                )
                Spacer(modifier = Modifier.height(10.dp))

                val albums = data.topAlbums.take(3)
                if (albums.isNotEmpty()) {
                    albums.forEachIndexed { idx, album ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = palette.hairline,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%02d", idx + 1),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx == 0) BentoPrimary else palette.mutedInk,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.width(24.dp)
                                )
                                Column {
                                    Text(
                                        text = album.name,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = album.artist,
                                        fontSize = 11.5.sp,
                                        color = palette.mutedInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = "${album.playCount} plays",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.subInk,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                } else {
                    Text(
                        text = "No album stats yet",
                        fontSize = 12.5.sp,
                        color = palette.mutedInk
                    )
                }
            }
        }
    }
}

@Composable
private fun SlideTimeOfDay(
    data: WrappedData,
    palette: WrappedStoryPalette
) {
    val total = data.timeOfDay.totalMs.coerceAtLeast(1L)
    val slots = listOf(
        Triple("Morning", "05:00 – 12:00", data.timeOfDay.morningDurationMs),
        Triple("Afternoon", "12:00 – 17:00", data.timeOfDay.afternoonDurationMs),
        Triple("Evening", "17:00 – 22:00", data.timeOfDay.eveningDurationMs),
        Triple("Night", "22:00 – 05:00", data.timeOfDay.nightDurationMs)
    )
    val peakMs = slots.maxOfOrNull { it.third } ?: 0L
    val hasClockData = data.timeOfDay.totalMs > 0L

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "LISTENING RHYTHM",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = BentoPrimary
            )
            Text(
                text = if (hasClockData) data.timeOfDay.dominantVibe else "No listening logged yet",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                color = palette.ink
            )
            Text(
                text = "Distribution across your day",
                fontSize = 13.sp,
                color = palette.subInk
            )
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                slots.forEachIndexed { idx, (label, hours, durationMs) ->
                    val pct = if (hasClockData) ((durationMs.toFloat() / total) * 100f).toInt() else 0
                    val isPeak = hasClockData && durationMs == peakMs && durationMs > 0L
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = palette.hairline,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    TimeSlotBar(
                        title = label,
                        hours = hours,
                        percentage = pct,
                        durationFormatted = formatListeningDuration(durationMs),
                        isPeak = isPeak,
                        palette = palette
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeSlotBar(
    title: String,
    hours: String,
    percentage: Int,
    durationFormatted: String,
    isPeak: Boolean,
    palette: WrappedStoryPalette
) {
    val barColor = if (isPeak) BentoPrimary else palette.subInk.copy(alpha = 0.55f)
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = if (isPeak) FontWeight.Bold else FontWeight.SemiBold,
                    color = palette.ink
                )
                Text(
                    text = hours,
                    fontSize = 11.sp,
                    color = palette.mutedInk,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                if (isPeak) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = BentoPrimary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "PEAK",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            color = BentoPrimary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = durationFormatted,
                    fontSize = 11.5.sp,
                    color = palette.subInk,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "$percentage%",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPeak) BentoPrimary else palette.ink,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
        }

        LinearProgressIndicator(
            progress = { (percentage / 100f).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape),
            color = barColor,
            trackColor = palette.progressTrack
        )
    }
}

@Composable
private fun SlideSummaryCard(
    data: WrappedData,
    timePeriodTitle: String,
    onPlayTopQueue: (List<Song>) -> Unit,
    onDismiss: () -> Unit,
    onShareStatsCard: () -> Unit,
    palette: WrappedStoryPalette
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Editorial Summary Poster Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.cardElevatedBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.app_logo),
                            contentDescription = "OffGrid Music logo",
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Text(
                            text = "OffGrid Music",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.4.sp,
                            color = palette.ink
                        )
                    }
                    Text(
                        text = timePeriodTitle.uppercase(),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = BentoPrimary
                    )
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.hairline)

                // Key Metrics Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (data.totalMinutes >= 60L) formatListeningDuration(data.totalMinutes * 60_000L) else "${data.totalMinutes}m",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.ink,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1
                        )
                        Text("Listened", fontSize = 10.5.sp, color = palette.subInk)
                    }
                    Column(modifier = Modifier.weight(0.8f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${data.totalTracks}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.ink,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text("Plays", fontSize = 10.5.sp, color = palette.subInk)
                    }
                    Column(modifier = Modifier.weight(1.1f), horizontalAlignment = Alignment.End) {
                        Text(
                            text = if (data.timeOfDay.totalMs > 0L) data.timeOfDay.dominantVibe else "—",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("Peak Window", fontSize = 10.5.sp, color = palette.subInk)
                    }
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.hairline)

                // Top Tracks Compact Table
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "TOP TRACKS",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = palette.subInk
                    )

                    if (data.topSongs.isEmpty()) {
                        Text(
                            text = "No tracks played in this timeframe yet.",
                            fontSize = 12.sp,
                            color = palette.mutedInk
                        )
                    } else {
                        data.topSongs.take(4).forEachIndexed { idx, song ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%02d", idx + 1),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx == 0) BentoPrimary else palette.mutedInk,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.width(22.dp)
                                )
                                Text(
                                    text = song.displayTitle,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = song.displayArtist,
                                    fontSize = 11.5.sp,
                                    color = palette.mutedInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }
                    }
                }

                if (data.topArtists.isNotEmpty()) {
                    HorizontalDivider(thickness = 0.6.dp, color = palette.hairline)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "TOP ARTIST",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = palette.subInk
                        )
                        Text(
                            text = data.topArtists.first().name,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Action Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (data.topSongs.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        onPlayTopQueue(data.topSongs)
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, palette.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.ink)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Play Top Queue", fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                }
            }

            Button(
                onClick = onShareStatsCard,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BentoPrimary,
                    contentColor = BentoOnPrimary
                )
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    tint = BentoOnPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text("Share Recap", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun StorySlideShareDialog(
    slideIndex: Int,
    wrappedData: WrappedData,
    timePeriodTitle: String,
    accentColorInt: Int,
    isDarkTheme: Boolean,
    palette: WrappedStoryPalette,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var slideBitmap by remember(slideIndex, wrappedData, timePeriodTitle, isDarkTheme) {
        mutableStateOf<Bitmap?>(null)
    }
    var isGenerating by remember(slideIndex, wrappedData, timePeriodTitle, isDarkTheme) {
        mutableStateOf(true)
    }
    var isSaving by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }
    val slideLabel = remember(slideIndex) { StorySlideImageGenerator.slideTitleFor(slideIndex) }

    LaunchedEffect(slideIndex, wrappedData, timePeriodTitle, accentColorInt, isDarkTheme) {
        isGenerating = true
        try {
            slideBitmap = StorySlideImageGenerator.generateStorySlideBitmap(
                context = context,
                slideIndex = slideIndex,
                wrappedData = wrappedData,
                timePeriodTitle = timePeriodTitle,
                accentColorInt = accentColorInt,
                isDarkTheme = isDarkTheme
            )
        } catch (_: Exception) {
            slideBitmap = null
        } finally {
            isGenerating = false
        }
    }

    AdaptiveDialogWindow(
        onDismissRequest = onDismiss,
        size = AdaptiveDialogSize.STANDARD,
        dismissOnBackPress = true,
        dismissOnClickOutside = true
    ) { metrics, _, _ ->
        val previewMaxHeight = metrics.proportionalDialogBodyMaxHeight(
            fraction = 0.56f,
            reservedChromeDp = 176.dp,
            minHeight = 160.dp,
            maxHeight = 440.dp
        )
        Surface(
            shape = RoundedCornerShape(metrics.dialogCornerRadius),
            color = palette.cardElevatedBg,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("story_slide_share_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(metrics.dialogContentPadding),
                verticalArrangement = Arrangement.spacedBy(if (metrics.isShortScreen) 10.dp else 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Share This Slide",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.ink
                        )
                        Text(
                            text = "$slideLabel • $timePeriodTitle",
                            fontSize = 12.sp,
                            color = palette.subInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(palette.iconBtnBg)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close share preview",
                            tint = palette.ink,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // 9:16 Slide Preview (bounded cleanly for compact & landscape viewports)
                Box(
                    modifier = Modifier
                        .heightIn(max = previewMaxHeight)
                        .fillMaxWidth(0.76f)
                        .aspectRatio(9f / 16f, matchHeightConstraintsFirst = true)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.canvasDeep)
                        .border(1.dp, palette.hairline, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = slideBitmap
                    if (isGenerating || bmp == null) {
                        CircularProgressIndicator(
                            color = BentoPrimary,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp)
                        )
                    } else {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Preview of $slideLabel slide",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Save & Share Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val bmp = slideBitmap ?: return@OutlinedButton
                            if (isSaving) return@OutlinedButton
                            scope.launch {
                                isSaving = true
                                val saved = StatsCardImageGenerator.saveImageToGallery(context, bmp)
                                isSaving = false
                                Toast.makeText(
                                    context,
                                    if (saved) "Saved slide to Gallery" else "Failed to save slide",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = slideBitmap != null && !isSaving,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, palette.hairline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.ink),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("story_slide_save_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isSaving) "Saving…" else "Save",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp
                        )
                    }

                    Button(
                        onClick = {
                            val bmp = slideBitmap ?: return@Button
                            if (isSharing) return@Button
                            scope.launch {
                                isSharing = true
                                val uri = StatsCardImageGenerator.saveBitmapToCache(context, bmp)
                                isSharing = false
                                if (uri != null) {
                                    StatsCardImageGenerator.shareImageCard(
                                        context = context,
                                        imageUri = uri,
                                        captionText = "My $timePeriodTitle $slideLabel on OffGrid Music"
                                    )
                                } else {
                                    Toast.makeText(context, "Could not prepare slide image", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = slideBitmap != null && !isSharing,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BentoPrimary,
                            contentColor = BentoOnPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("story_slide_share_confirm_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            tint = BentoOnPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isSharing) "Sharing…" else "Share",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp
                        )
                    }
                }
            }
        }
    }
}
