package com.example.ui.components

import android.text.format.DateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.service.SleepTimerManager
import com.example.service.SleepTimerState
import com.example.ui.theme.*
import com.example.util.HapticUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun roundRemainingSecondsUpToFiveMinutes(remainingSeconds: Long): Int {
    if (remainingSeconds <= 0L) return 5
    val ceilMinutes = ((remainingSeconds + 59L) / 60L).toInt()
    return (((ceilMinutes + 4) / 5) * 5).coerceIn(5, SleepTimerManager.MAX_TIME_MINUTES)
}

@Composable
fun SleepTimerDialog(
    timerState: SleepTimerState,
    onStartTimerMinutes: (Int, Boolean) -> Unit,
    onStartSongCount: (Int) -> Unit,
    onAddMinutes: (Int) -> Unit = {},
    onAddSongs: (Int) -> Unit = {},
    onSetFinishLastSong: (Boolean) -> Unit = {},
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(if (timerState.isActive && timerState.mode == "SONGS") 1 else 0) }
    var customHours by remember { mutableStateOf("") }
    var customMinutes by remember { mutableStateOf("") }
    var customSongs by remember { mutableStateOf("") }
    var finishLastSongTime by remember(timerState.finishLastSong) { mutableStateOf(timerState.finishLastSong) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Interactive selections (sync with active timer unless the user manually edits)
    var userEditedTimeDial by remember { mutableStateOf(false) }
    var selectedDialMinutes by remember {
        mutableIntStateOf(
            if (timerState.isActive && timerState.mode == "TIME") {
                roundRemainingSecondsUpToFiveMinutes(timerState.remainingSeconds)
            } else {
                30
            }
        )
    }
    var userEditedTracks by remember { mutableStateOf(false) }
    var selectedTrackCount by remember {
        mutableIntStateOf(
            if (timerState.isActive && timerState.mode == "SONGS" && timerState.remainingSongs > 0) {
                timerState.remainingSongs.coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
            } else {
                5
            }
        )
    }

    LaunchedEffect(timerState.isActive) {
        if (!timerState.isActive) {
            userEditedTimeDial = false
            userEditedTracks = false
        }
    }
    LaunchedEffect(timerState.isActive, timerState.mode, timerState.remainingSeconds, userEditedTimeDial) {
        if (!userEditedTimeDial && timerState.isActive && timerState.mode == "TIME") {
            selectedDialMinutes = roundRemainingSecondsUpToFiveMinutes(timerState.remainingSeconds)
        }
    }
    LaunchedEffect(timerState.isActive, timerState.mode, timerState.remainingSongs, userEditedTracks) {
        if (!userEditedTracks && timerState.isActive && timerState.mode == "SONGS" && timerState.remainingSongs > 0) {
            selectedTrackCount = timerState.remainingSongs.coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
        }
    }

    val is24Hour = remember(context) {
        try {
            DateFormat.is24HourFormat(context)
        } catch (_: Throwable) {
            true
        }
    }
    val timeFormatter = remember(is24Hour) {
        SimpleDateFormat(if (is24Hour) "HH:mm" else "h:mm a", Locale.getDefault())
    }

    val predefinedMinutes = remember { listOf(5, 10, 15, 30, 45, 60, 90, 120, 180) }
    val predefinedSongCounts = remember { listOf(1, 2, 5, 10, 25, 50) }

    AdaptiveDialogWindow(
        onDismissRequest = onDismiss,
        size = AdaptiveDialogSize.COMPACT
    ) { dialogMetrics, _, _ ->
        val dialSize = when {
            dialogMetrics.isShortScreen || dialogMetrics.isCompactNarrow -> if (timerState.isActive) 134.dp else 148.dp
            dialogMetrics.isMediumOrWider -> if (timerState.isActive) 174.dp else 192.dp
            else -> if (timerState.isActive) 150.dp else 172.dp
        }
        val contentPadH = if (dialogMetrics.isCompactNarrow) 12.dp else 15.dp
        val contentPadV = if (dialogMetrics.isShortScreen) 9.dp else 12.dp
        val sectionGap = if (dialogMetrics.isShortScreen) 6.dp else 7.dp
        Surface(
            shape = RoundedCornerShape(dialogMetrics.dialogCornerRadius),
            color = BentoCardSurface,
            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.55f)),
            shadowElevation = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("sleep_timer_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = contentPadH, vertical = contentPadV),
                verticalArrangement = Arrangement.spacedBy(sectionGap)
            ) {
                // Compact Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (selectedTab == 0) Icons.Default.Timer else Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sleep Timer",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary
                            )
                            Text(
                                text = if (timerState.isActive) "Timer currently running" else "Auto-pause after time or tracks",
                                fontSize = 10.5.sp,
                                color = if (timerState.isActive) BentoPrimary else BentoTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            onDismiss()
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close sleep timer dialog",
                            tint = BentoTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Compact Pill Mode Selector (By Time vs By Tracks)
                Surface(
                    shape = CircleShape,
                    color = BentoCardPurple.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        listOf(
                            Triple(0, "By Time", Icons.Default.Timer),
                            Triple(1, "By Tracks", Icons.AutoMirrored.Filled.QueueMusic)
                        ).forEach { (idx, label, icon) ->
                            val selected = selectedTab == idx
                            Surface(
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    selectedTab = idx
                                    errorMessage = null
                                },
                                shape = CircleShape,
                                color = if (selected) BentoPrimary else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 36.dp)
                                    .testTag(if (idx == 0) "sleep_timer_tab_time" else "sleep_timer_tab_tracks")
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (selected) BentoOnPrimary else BentoTextSecondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) BentoOnPrimary else BentoTextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }

                // Active Status Banner + Compact Dynamic Extend Controls
                if (timerState.isActive) {
                    ActiveSleepTimerExtensionCard(
                        timerState = timerState,
                        onAddMinutes = { extraMins ->
                            if (SleepTimerManager.canAddMinutes(timerState, extraMins)) {
                                HapticUtils.performClickHaptic(context)
                                errorMessage = null
                                userEditedTimeDial = false
                                onAddMinutes(extraMins)
                            }
                        },
                        onAddSongs = { extraSongs ->
                            if (SleepTimerManager.canAddSongs(timerState, extraSongs)) {
                                HapticUtils.performClickHaptic(context)
                                errorMessage = null
                                userEditedTracks = false
                                onAddSongs(extraSongs)
                            }
                        }
                    )
                }

                if (selectedTab == 0) {
                    // --- BY TIME: Compact Circular Radial Clock Dial (up to 3 hours / 180 min) ---
                    val showingLiveTime = timerState.isActive && timerState.mode == "TIME" && !userEditedTimeDial
                    val effectiveSeconds = if (showingLiveTime) {
                        timerState.remainingSeconds.coerceAtLeast(0L)
                    } else {
                        selectedDialMinutes * 60L
                    }
                    val dialFraction = (effectiveSeconds.toFloat() / SleepTimerManager.MAX_TIME_SECONDS.toFloat())
                        .coerceIn(0f, 1f)

                    val (centerPrimaryText, centerSubText) = if (showingLiveTime) {
                        if (timerState.isWaitingForCurrentTrackToEnd || timerState.remainingSeconds <= 0L) {
                            "Final" to "finishing track"
                        } else {
                            formatCountdownClock(timerState.remainingSeconds) to "remaining"
                        }
                    } else {
                        formatDialMinutesDisplay(selectedDialMinutes)
                    }

                    val stopsAtFormatted = remember(effectiveSeconds, timeFormatter) {
                        val targetEpoch = System.currentTimeMillis() + effectiveSeconds * 1000L
                        timeFormatter.format(Date(targetEpoch))
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        RadialSleepDial(
                            fraction = dialFraction,
                            centerValue = centerPrimaryText,
                            centerUnit = centerSubText,
                            totalTicks = 36,
                            majorTickEvery = 3,
                            scaleLabels = remember {
                                listOf(
                                    0f to "3h",
                                    30f to "15",
                                    60f to "30",
                                    90f to "45",
                                    120f to "1h",
                                    180f to "1h30",
                                    240f to "2h",
                                    300f to "2h30"
                                )
                            },
                            onFractionChange = { newFraction ->
                                val mins = (newFraction * SleepTimerManager.MAX_TIME_MINUTES)
                                    .roundToInt()
                                    .coerceIn(1, SleepTimerManager.MAX_TIME_MINUTES)
                                if (mins != selectedDialMinutes) {
                                    HapticUtils.performTickHaptic(context)
                                }
                                userEditedTimeDial = true
                                selectedDialMinutes = mins
                                errorMessage = null
                            },
                            modifier = Modifier
                                .size(dialSize)
                                .testTag("sleep_timer_time_dial")
                        )

                        // "STOPS AT HH:mm" indicator
                        Text(
                            text = buildAnnotatedString {
                                withStyle(
                                    SpanStyle(
                                        color = BentoTextSecondary,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 1.0.sp
                                    )
                                ) {
                                    append("STOPS AT  ")
                                }
                                withStyle(
                                    SpanStyle(
                                        color = BentoPrimary,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.4.sp
                                    )
                                ) {
                                    append(
                                        if (showingLiveTime && (timerState.isWaitingForCurrentTrackToEnd || timerState.remainingSeconds <= 0L)) {
                                            "TRACK END"
                                        } else {
                                            stopsAtFormatted
                                        }
                                    )
                                }
                            },
                            fontSize = 10.5.sp,
                            modifier = Modifier.testTag("sleep_timer_stops_at_text")
                        )

                        // Primary CTA to commit dial value
                        Button(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                errorMessage = null
                                onStartTimerMinutes(selectedDialMinutes, finishLastSongTime)
                                onDismiss()
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BentoPrimary,
                                contentColor = BentoOnPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 7.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 38.dp)
                                .height(38.dp)
                                .testTag("sleep_timer_dial_start_button")
                        ) {
                            val labelDur = formatShortMinuteChip(selectedDialMinutes)
                            Text(
                                text = if (timerState.isActive && timerState.mode == "TIME") {
                                    "Update to $labelDur"
                                } else {
                                    "Start $labelDur Timer"
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    // Quick Duration Pill Presets
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = "Quick Presets",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoTextSecondary
                        )
                        // Row 1: 5m, 10m, 15m, 30m, 45m
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            predefinedMinutes.take(5).forEach { mins ->
                                val isSelected = selectedDialMinutes == mins
                                SleepPresetChip(
                                    label = formatShortMinuteChip(mins),
                                    selected = isSelected,
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        selectedDialMinutes = mins
                                        userEditedTimeDial = true
                                        onStartTimerMinutes(mins, finishLastSongTime)
                                        onDismiss()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("sleep_timer_preset_min_$mins")
                                )
                            }
                        }
                        // Row 2: 1h, 1h 30m, 2h, 3h
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            predefinedMinutes.drop(5).forEach { mins ->
                                val isSelected = selectedDialMinutes == mins
                                SleepPresetChip(
                                    label = formatShortMinuteChip(mins),
                                    selected = isSelected,
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        selectedDialMinutes = mins
                                        userEditedTimeDial = true
                                        onStartTimerMinutes(mins, finishLastSongTime)
                                        onDismiss()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("sleep_timer_preset_min_$mins")
                                )
                            }
                        }
                    }

                    // Custom Time Input Row (up to 3h / 180 min)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Custom Duration (up to 3h)",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoTextSecondary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CompactNumericInput(
                                value = customHours,
                                onValueChange = { raw ->
                                    customHours = raw.filter { it.isDigit() }.take(2)
                                    errorMessage = null
                                },
                                label = "Hrs",
                                placeholder = "0",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sleep_timer_custom_hours_input")
                            )
                            CompactNumericInput(
                                value = customMinutes,
                                onValueChange = { raw ->
                                    customMinutes = raw.filter { it.isDigit() }.take(3)
                                    errorMessage = null
                                },
                                label = "Min",
                                placeholder = "20",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sleep_timer_custom_minutes_input")
                            )
                            Button(
                                onClick = {
                                    val hrs = customHours.toIntOrNull() ?: 0
                                    val mins = customMinutes.toIntOrNull() ?: 0
                                    val totalMins = hrs * 60 + mins
                                    when {
                                        totalMins <= 0 -> {
                                            errorMessage = "Enter at least 1 minute."
                                        }
                                        totalMins > SleepTimerManager.MAX_TIME_MINUTES -> {
                                            errorMessage = "Maximum sleep timer duration is 3 hours (180 minutes)."
                                        }
                                        else -> {
                                            HapticUtils.performClickHaptic(context)
                                            errorMessage = null
                                            selectedDialMinutes = totalMins
                                            onStartTimerMinutes(totalMins, finishLastSongTime)
                                            onDismiss()
                                        }
                                    }
                                },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BentoPrimary,
                                    contentColor = BentoOnPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(38.dp)
                                    .defaultMinSize(minHeight = 38.dp)
                                    .testTag("sleep_timer_custom_time_set_button")
                            ) {
                                Text("Set", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Compact "Finish last track" — "Don't cut off mid-track" card
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = BentoCardPurple.copy(alpha = 0.52f),
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(BentoCardSurface.copy(alpha = 0.9f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Finish last track",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary
                                )
                                Text(
                                    text = "Don't cut off mid-track",
                                    fontSize = 10.sp,
                                    color = BentoTextSecondary
                                )
                            }
                            Switch(
                                checked = finishLastSongTime,
                                onCheckedChange = {
                                    HapticUtils.performClickHaptic(context)
                                    finishLastSongTime = it
                                    onSetFinishLastSong(it)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = BentoOnPrimary,
                                    checkedTrackColor = BentoPrimary,
                                    uncheckedThumbColor = BentoPrimary.copy(alpha = 0.85f),
                                    uncheckedTrackColor = BentoCardSurface,
                                    uncheckedBorderColor = BentoBorder.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier
                                    .scale(0.84f)
                                    .testTag("sleep_timer_finish_last_track_switch")
                            )
                        }
                    }
                } else {
                    // --- BY TRACKS: Tactile Track Queue Stepper + Interactive Queue-Slot Rail (1–50 tracks) ---
                    val showingLiveTracks = timerState.isActive && timerState.mode == "SONGS" && !userEditedTracks
                    val effectiveTracks = if (showingLiveTracks) {
                        timerState.remainingSongs.coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
                    } else {
                        selectedTrackCount
                    }

                    TrackCountQueueSelector(
                        selectedTracks = effectiveTracks,
                        isLiveActive = showingLiveTracks,
                        isFinalSleepTrack = showingLiveTracks && timerState.isFinalSleepTrack,
                        elapsedSongs = timerState.elapsedSongs,
                        totalSongs = timerState.totalSongs,
                        isUpdatingExisting = timerState.isActive && timerState.mode == "SONGS",
                        onTracksChange = { nextTracks ->
                            val clamped = nextTracks.coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
                            if (clamped != selectedTrackCount) {
                                HapticUtils.performTickHaptic(context)
                            }
                            userEditedTracks = true
                            selectedTrackCount = clamped
                            errorMessage = null
                        },
                        onCommitTracks = {
                            HapticUtils.performClickHaptic(context)
                            errorMessage = null
                            onStartSongCount(selectedTrackCount)
                            onDismiss()
                        }
                    )

                    // Track Count Presets (2 balanced rows of 3 chips)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Quick Presets",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoTextSecondary
                        )
                        predefinedSongCounts.chunked(3).forEach { rowSongs ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowSongs.forEach { count ->
                                    SleepPresetChip(
                                        label = "$count ${if (count == 1) "track" else "tracks"}",
                                        selected = selectedTrackCount == count,
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            selectedTrackCount = count
                                            userEditedTracks = true
                                            onStartSongCount(count)
                                            onDismiss()
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("sleep_timer_preset_track_$count")
                                    )
                                }
                            }
                        }
                    }

                    // Custom Track Count Input Row (1–50)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Custom Track Count (1–50)",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoTextSecondary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CompactNumericInput(
                                value = customSongs,
                                onValueChange = { raw ->
                                    customSongs = raw.filter { it.isDigit() }.take(3)
                                    errorMessage = null
                                },
                                label = "Tracks",
                                placeholder = "5",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sleep_timer_custom_tracks_input")
                            )
                            Button(
                                onClick = {
                                    val count = customSongs.toIntOrNull() ?: 0
                                    when {
                                        count <= 0 -> {
                                            errorMessage = "Enter at least 1 track."
                                        }
                                        count > SleepTimerManager.MAX_TRACK_COUNT -> {
                                            errorMessage = "Maximum track sleep timer limit is 50 tracks."
                                        }
                                        else -> {
                                            HapticUtils.performClickHaptic(context)
                                            errorMessage = null
                                            selectedTrackCount = count
                                            onStartSongCount(count)
                                            onDismiss()
                                        }
                                    }
                                },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BentoPrimary,
                                    contentColor = BentoOnPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(38.dp)
                                    .defaultMinSize(minHeight = 38.dp)
                                    .testTag("sleep_timer_custom_track_set_button")
                            ) {
                                Text("Set", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                errorMessage?.let { err ->
                    Text(
                        text = err,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = BentoAccentPinkText,
                        modifier = Modifier.testTag("sleep_timer_error_text")
                    )
                }

                // Footer Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (timerState.isActive) {
                        OutlinedButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onCancelTimer()
                                onDismiss()
                            },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, BentoAccentPinkText.copy(alpha = 0.55f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .defaultMinSize(minHeight = 40.dp)
                        ) {
                            Text(
                                text = "Stop Timer",
                                fontSize = 13.sp,
                                color = BentoAccentPinkText,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            onDismiss()
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.65f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .defaultMinSize(minHeight = 40.dp)
                    ) {
                        Text(
                            text = "Close",
                            fontSize = 13.sp,
                            color = BentoTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * Track-centric sleep timer selector tailored specifically for counting songs in a queue:
 * - Precision tactile `-` / `+` stepper with bold tabular track count readout.
 * - Interactive draggable & tappable 25-bar visual Queue-Slot Rail representing 1..50 tracks.
 * - Respects the app's dynamic / custom theme colors seamlessly.
 */
@Composable
private fun TrackCountQueueSelector(
    selectedTracks: Int,
    isLiveActive: Boolean,
    isFinalSleepTrack: Boolean,
    elapsedSongs: Int,
    totalSongs: Int,
    isUpdatingExisting: Boolean,
    onTracksChange: (Int) -> Unit,
    onCommitTracks: () -> Unit
) {
    val accentColor = BentoPrimary
    val trackInactiveColor = BentoTextSecondary.copy(alpha = 0.22f)
    val latestOnChange by rememberUpdatedState(onTracksChange)

    val fraction = (selectedTracks.toFloat() / SleepTimerManager.MAX_TRACK_COUNT.toFloat()).coerceIn(0.02f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 120),
        label = "track_queue_rail_fraction"
    )

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = BentoCardPurple.copy(alpha = 0.48f),
        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.42f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sleep_timer_track_selector")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Top caption pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(
                            SpanStyle(
                                color = BentoTextSecondary,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.9.sp
                            )
                        ) {
                            append("STOPS AFTER  ")
                        }
                        withStyle(
                            SpanStyle(
                                color = BentoPrimary,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp
                            )
                        ) {
                            if (isLiveActive && elapsedSongs > 0) {
                                append("TRACK $elapsedSongs OF $totalSongs")
                            } else {
                                append("$selectedTracks ${if (selectedTracks == 1) "TRACK" else "TRACKS"}")
                            }
                        }
                    },
                    fontSize = 11.sp,
                    modifier = Modifier.testTag("sleep_timer_tracks_caption")
                )
                Surface(
                    shape = CircleShape,
                    color = BentoPrimary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "MAX 50",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = BentoPrimary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            // Tactile Stepper Row: (-)   [ 5 tracks ]   (+)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canDec = selectedTracks > 1
                Surface(
                    onClick = { onTracksChange(selectedTracks - 1) },
                    enabled = canDec,
                    shape = CircleShape,
                    color = if (canDec) BentoCardSurface else BentoCardSurface.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        if (canDec) BentoPrimary.copy(alpha = 0.45f) else BentoBorder.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("sleep_timer_track_decrement")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = "Decrease tracks",
                            tint = if (canDec) BentoPrimary else BentoTextSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = if (isFinalSleepTrack) "Final" else "$selectedTracks",
                        fontSize = if (isFinalSleepTrack) 30.sp else 36.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = BentoTextPrimary,
                        letterSpacing = (-0.8).sp,
                        maxLines = 1
                    )
                    Text(
                        text = when {
                            isFinalSleepTrack -> "pausing after current"
                            isLiveActive -> if (selectedTracks == 1) "track remaining" else "tracks remaining"
                            else -> if (selectedTracks == 1) "track in queue" else "tracks in queue"
                        },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoPrimary,
                        maxLines = 1
                    )
                }

                val canInc = selectedTracks < SleepTimerManager.MAX_TRACK_COUNT
                Surface(
                    onClick = { onTracksChange(selectedTracks + 1) },
                    enabled = canInc,
                    shape = CircleShape,
                    color = if (canInc) BentoCardSurface else BentoCardSurface.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        if (canInc) BentoPrimary.copy(alpha = 0.45f) else BentoBorder.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("sleep_timer_track_increment")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Increase tracks",
                            tint = if (canInc) BentoPrimary else BentoTextSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Interactive Visual Queue-Slot Rail (tap or drag horizontally across 1..50 tracks)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val count = (1 + (ratio * (SleepTimerManager.MAX_TRACK_COUNT - 1)).roundToInt())
                                    .coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
                                latestOnChange(count)
                            }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                val ratio = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val count = (1 + (ratio * (SleepTimerManager.MAX_TRACK_COUNT - 1)).roundToInt())
                                    .coerceIn(1, SleepTimerManager.MAX_TRACK_COUNT)
                                latestOnChange(count)
                            }
                        }
                        .testTag("sleep_timer_track_queue_rail")
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val barCount = 25
                        val gapPx = 4.dp.toPx()
                        val totalGap = gapPx * (barCount - 1)
                        val barWidth = ((size.width - totalGap) / barCount).coerceAtLeast(2.dp.toPx())
                        val activeBars = (animatedFraction * barCount).roundToInt().coerceIn(1, barCount)
                        val centerY = size.height / 2f

                        for (i in 0 until barCount) {
                            val isFilled = i < activeBars
                            val isStopMarker = i == activeBars - 1
                            // Subtle rhythmic waveform height profile for musical queue character
                            val waveFactor = when (i % 5) {
                                0 -> 0.54f
                                1 -> 0.72f
                                2 -> 0.62f
                                3 -> 0.80f
                                else -> 0.58f
                            }
                            val barHeight = when {
                                isStopMarker -> size.height * 0.96f
                                isFilled -> size.height * waveFactor
                                else -> size.height * 0.36f
                            }
                            val left = i * (barWidth + gapPx)
                            val top = centerY - barHeight / 2f
                            drawRoundRect(
                                color = when {
                                    isStopMarker -> accentColor
                                    isFilled -> accentColor.copy(alpha = 0.76f)
                                    else -> trackInactiveColor
                                },
                                topLeft = Offset(left, top),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf("1", "10", "25", "50").forEach { marker ->
                        Text(
                            text = marker,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = BentoTextSecondary.copy(alpha = 0.75f)
                        )
                    }
                }
            }

            // Primary CTA to commit track count
            Button(
                onClick = onCommitTracks,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BentoPrimary,
                    contentColor = BentoOnPrimary
                ),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 9.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .testTag("sleep_timer_track_dial_start_button")
            ) {
                val noun = if (selectedTracks == 1) "Track" else "Tracks"
                Text(
                    text = if (isUpdatingExisting) {
                        "Update to $selectedTracks $noun"
                    } else {
                        "Stop After $selectedTracks $noun"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun CompactNumericInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = BentoCardPurple.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
        modifier = modifier.height(38.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = BentoTextSecondary,
                maxLines = 1
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 12.5.sp,
                        color = BentoTextSecondary.copy(alpha = 0.5f),
                        maxLines = 1
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = BentoTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    cursorBrush = SolidColor(BentoPrimary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun ActiveSleepTimerExtensionCard(
    timerState: SleepTimerState,
    onAddMinutes: (Int) -> Unit,
    onAddSongs: (Int) -> Unit
) {
    val statusText = if (timerState.mode == "TIME") {
        if (timerState.isWaitingForCurrentTrackToEnd || timerState.remainingSeconds <= 0L) {
            "Finishing last track"
        } else {
            val formattedTime = formatCountdownClock(timerState.remainingSeconds)
            "$formattedTime left${if (timerState.finishLastSong) " • finish track" else ""}"
        }
    } else {
        if (timerState.isFinalSleepTrack) {
            "Final track (${timerState.elapsedSongs}/${timerState.totalSongs})"
        } else if (timerState.elapsedSongs > 0) {
            "Track ${timerState.elapsedSongs}/${timerState.totalSongs} (${timerState.remainingSongs} left)"
        } else {
            "${timerState.remainingSongs} ${if (timerState.remainingSongs == 1) "track" else "tracks"} queued"
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = BentoPrimary.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (timerState.mode == "TIME") {
                val atMaxPendingTime = timerState.remainingSeconds >= SleepTimerManager.MAX_TIME_SECONDS
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = statusText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (atMaxPendingTime) "Max 3h" else "Adjust • 3h max",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (atMaxPendingTime) BentoAccentPinkText else BentoTextSecondary,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(-10, -5, 5, 10).forEach { deltaMins ->
                        val enabled = SleepTimerManager.canAddMinutes(timerState, deltaMins)
                        val chipTag = if (deltaMins < 0) {
                            "sleep_timer_sub_min_${abs(deltaMins)}"
                        } else {
                            "sleep_timer_add_min_$deltaMins"
                        }
                        DynamicAdjustChip(
                            label = if (deltaMins > 0) "+${deltaMins}m" else "${deltaMins}m",
                            enabled = enabled,
                            isNegative = deltaMins < 0,
                            onClick = { onAddMinutes(deltaMins) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag(chipTag)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(15, 30).forEach { extraMins ->
                        val enabled = SleepTimerManager.canAddMinutes(timerState, extraMins)
                        DynamicAdjustChip(
                            label = "+${extraMins}m",
                            enabled = enabled,
                            isNegative = false,
                            onClick = { onAddMinutes(extraMins) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sleep_timer_add_min_$extraMins")
                        )
                    }
                }
            } else {
                val atMaxPendingSongs = timerState.remainingSongs >= SleepTimerManager.MAX_TRACK_COUNT
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = statusText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (atMaxPendingSongs) "Max 50" else "Add • 50 max",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (atMaxPendingSongs) BentoAccentPinkText else BentoTextSecondary,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1, 2, 5, 10).forEach { extraSongs ->
                        val enabled = SleepTimerManager.canAddSongs(timerState, extraSongs)
                        DynamicAdjustChip(
                            label = "+$extraSongs",
                            enabled = enabled,
                            isNegative = false,
                            onClick = { onAddSongs(extraSongs) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sleep_timer_add_song_$extraSongs")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DynamicAdjustChip(
    label: String,
    enabled: Boolean,
    isNegative: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTextColor = if (isNegative) BentoTextPrimary else BentoPrimary
    val activeBorderColor = if (isNegative) BentoBorder.copy(alpha = 0.65f) else BentoPrimary.copy(alpha = 0.45f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) BentoCardSurface else BentoCardSurface.copy(alpha = 0.45f),
        border = BorderStroke(
            1.dp,
            if (enabled) activeBorderColor else BentoBorder.copy(alpha = 0.28f)
        ),
        modifier = modifier.height(32.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (enabled) activeTextColor else BentoTextSecondary.copy(alpha = 0.4f),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun SleepPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) BentoPrimary.copy(alpha = 0.22f) else BentoCardPurple.copy(alpha = 0.55f),
        border = BorderStroke(
            1.dp,
            if (selected) BentoPrimary else BentoBorder.copy(alpha = 0.4f)
        ),
        modifier = modifier.height(32.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (selected) BentoPrimary else BentoTextPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal data class RadialDialPointerSample(
    val angleDeg: Double,
    val fraction: Float
)

/**
 * Maps an initial touch-down position on the radial dial into a starting angle and fraction.
 * Returns null if the touch lands inside the small center dead zone so tapping center text
 * never causes erratic angle jumps.
 */
internal fun computeRadialDialTouchDown(
    position: Offset,
    size: Size,
    currentFraction: Float,
    minFraction: Float = 1f / SleepTimerManager.MAX_TIME_MINUTES.toFloat()
): RadialDialPointerSample? {
    val minDim = minOf(size.width, size.height)
    if (minDim <= 0f) return null
    val dx = position.x - size.width / 2f
    val dy = position.y - size.height / 2f
    val dist = hypot(dx.toDouble(), dy.toDouble())
    if (dist < minDim * 0.12) return null

    val angleDeg = ((atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI) + 90.0 + 360.0) % 360.0
    val rawFraction = (angleDeg / 360.0).toFloat()
    val mappedFraction = when {
        angleDeg <= 3.0 -> if (currentFraction >= 0.5f) 1.0f else minFraction
        angleDeg >= 357.0 -> 1.0f
        else -> rawFraction.coerceIn(minFraction, 1.0f)
    }
    return RadialDialPointerSample(angleDeg = angleDeg, fraction = mappedFraction)
}

/**
 * Computes the next continuous fraction during an active drag by integrating the shortest signed
 * angular delta from [lastAngleDeg] and clamping strictly to [minFraction, 1.0f].
 * This ensures accurate finger-tracking all around the dial and prevents 12-o'clock wrap jumps
 * between 1 minute and 3 hours.
 */
internal fun computeNextRadialDialStep(
    position: Offset,
    size: Size,
    lastAngleDeg: Double,
    currentFraction: Float,
    minFraction: Float = 1f / SleepTimerManager.MAX_TIME_MINUTES.toFloat()
): RadialDialPointerSample? {
    val minDim = minOf(size.width, size.height)
    if (minDim <= 0f) return null
    val dx = position.x - size.width / 2f
    val dy = position.y - size.height / 2f
    val dist = hypot(dx.toDouble(), dy.toDouble())
    if (dist < minDim * 0.09) return null

    val angleDeg = ((atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI) + 90.0 + 360.0) % 360.0
    val deltaDeg = ((angleDeg - lastAngleDeg + 540.0) % 360.0) - 180.0
    if (abs(deltaDeg) < 0.05) {
        return RadialDialPointerSample(angleDeg = angleDeg, fraction = currentFraction)
    }
    val nextFraction = (currentFraction + (deltaDeg / 360.0).toFloat()).coerceIn(minFraction, 1.0f)
    return RadialDialPointerSample(angleDeg = angleDeg, fraction = nextFraction)
}

/**
 * Interactive radial sleep timer clock dial with continuous, zero-latency finger tracking:
 * - Unified `awaitEachPointerEventScope` consumes down & move events so the parent scroll view
 *   never hijacks vertical drags along the left/right edges of the clock.
 * - Shortest signed angular delta tracking keeps the knob glued directly under the user's finger
 *   with hard stops at 1 min and 3 hours (no 12-o'clock wrap-around jumps).
 */
@Composable
private fun RadialSleepDial(
    fraction: Float,
    centerValue: String,
    centerUnit: String,
    totalTicks: Int,
    majorTickEvery: Int,
    scaleLabels: List<Pair<Float, String>>,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val accentColor = BentoPrimary
    val surfaceColor = BentoCardSurface
    val trackBgColor = BentoCardPurple.copy(alpha = 0.52f)
    val tickInactiveColor = BentoTextSecondary.copy(alpha = 0.34f)
    val majorTickColor = BentoTextSecondary.copy(alpha = 0.65f)
    val labelTextColor = BentoTextSecondary.copy(alpha = 0.78f)
    val density = LocalDensity.current
    val labelTextSizePx = with(density) { 8.5.sp.toPx() }
    val minFraction = 1f / SleepTimerManager.MAX_TIME_MINUTES.toFloat()

    var isDragging by remember { mutableStateOf(false) }
    var liveDragFraction by remember { mutableFloatStateOf(fraction.coerceIn(minFraction, 1f)) }

    val animatedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 110),
        label = "radial_sleep_dial_fraction"
    )
    val displayedFraction = if (isDragging) liveDragFraction else animatedFraction

    val labelPaint = remember(labelTextColor, labelTextSizePx) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = labelTextColor.toArgb()
            textSize = labelTextSizePx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }

    val latestOnChange by rememberUpdatedState(onFractionChange)
    val latestFraction by rememberUpdatedState(fraction.coerceIn(minFraction, 1f))

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val sz = Size(size.width.toFloat(), size.height.toFloat())
                    val startSample = computeRadialDialTouchDown(
                        position = down.position,
                        size = sz,
                        currentFraction = latestFraction,
                        minFraction = minFraction
                    ) ?: return@awaitEachGesture

                    down.consume()
                    var lastAngleDeg = startSample.angleDeg
                    var activeFraction = startSample.fraction
                    isDragging = true
                    liveDragFraction = activeFraction
                    latestOnChange(activeFraction)

                    val pointerId = down.id
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            val step = computeNextRadialDialStep(
                                position = change.position,
                                size = sz,
                                lastAngleDeg = lastAngleDeg,
                                currentFraction = activeFraction,
                                minFraction = minFraction
                            )
                            if (step != null) {
                                lastAngleDeg = step.angleDeg
                                activeFraction = step.fraction
                                liveDragFraction = activeFraction
                                latestOnChange(activeFraction)
                            }
                        }
                    } finally {
                        isDragging = false
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = size.minDimension
            val center = Offset(size.width / 2f, size.height / 2f)
            val strokeWidth = minDim * 0.062f
            val outerRingRadius = (minDim / 2f) - strokeWidth * 1.48f

            drawCircle(
                color = trackBgColor.copy(alpha = 0.28f),
                radius = outerRingRadius + strokeWidth * 0.52f,
                center = center
            )

            drawCircle(
                color = trackBgColor,
                radius = outerRingRadius,
                center = center,
                style = Stroke(width = strokeWidth)
            )

            val tickOuter = outerRingRadius + strokeWidth * 0.14f
            for (i in 0 until totalTicks) {
                val deg = (i.toFloat() / totalTicks.toFloat()) * 360f - 90f
                val rad = deg * PI.toFloat() / 180f
                val isMajor = (i % majorTickEvery == 0)
                val tickLen = if (isMajor) strokeWidth * 0.90f else strokeWidth * 0.50f
                val tickInner = tickOuter - tickLen
                val start = Offset(center.x + tickInner * cos(rad), center.y + tickInner * sin(rad))
                val end = Offset(center.x + tickOuter * cos(rad), center.y + tickOuter * sin(rad))
                drawLine(
                    color = if (isMajor) majorTickColor else tickInactiveColor,
                    start = start,
                    end = end,
                    strokeWidth = if (isMajor) 1.8.dp.toPx() else 1.1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val labelRadius = outerRingRadius - strokeWidth * 1.65f
            val fontMetrics = labelPaint.fontMetrics
            val baselineAdjust = -(fontMetrics.ascent + fontMetrics.descent) / 2f
            drawContext.canvas.nativeCanvas.let { native ->
                scaleLabels.forEach { (angleFromTopDeg, text) ->
                    val rad = (angleFromTopDeg - 90f) * PI.toFloat() / 180f
                    val lx = center.x + labelRadius * cos(rad)
                    val ly = center.y + labelRadius * sin(rad) + baselineAdjust
                    native.drawText(text, lx, ly, labelPaint)
                }
            }

            val sweepAngle = (displayedFraction * 360f).coerceIn(2f, 359.8f)
            val arcTopLeft = Offset(center.x - outerRingRadius, center.y - outerRingRadius)
            val arcSize = Size(outerRingRadius * 2f, outerRingRadius * 2f)

            drawArc(
                color = accentColor.copy(alpha = if (isDragging) 0.28f else 0.18f),
                startAngle = -90f,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth * 1.42f, cap = StrokeCap.Round)
            )
            drawArc(
                color = accentColor,
                startAngle = -90f,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            val handleRad = (sweepAngle - 90f) * PI.toFloat() / 180f
            val handleCenter = Offset(
                center.x + outerRingRadius * cos(handleRad),
                center.y + outerRingRadius * sin(handleRad)
            )
            val handleRadius = strokeWidth * if (isDragging) 1.24f else 1.08f

            if (isDragging) {
                drawCircle(
                    color = accentColor.copy(alpha = 0.22f),
                    radius = handleRadius + 5.dp.toPx(),
                    center = handleCenter
                )
            }
            drawCircle(
                color = surfaceColor,
                radius = handleRadius + 2.dp.toPx(),
                center = handleCenter
            )
            drawCircle(
                color = accentColor,
                radius = handleRadius,
                center = handleCenter
            )
            drawCircle(
                color = surfaceColor,
                radius = handleRadius * 0.28f,
                center = handleCenter
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = centerValue,
                fontSize = if (centerValue.length <= 3) 28.sp else if (centerValue.length <= 5) 23.sp else 19.sp,
                fontWeight = FontWeight.ExtraBold,
                color = BentoTextPrimary,
                letterSpacing = (-0.6).sp,
                maxLines = 1
            )
            Text(
                text = centerUnit,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = BentoPrimary,
                maxLines = 1
            )
        }
    }
}

private fun formatDialMinutesDisplay(totalMinutes: Int): Pair<String, String> {
    val safe = totalMinutes.coerceIn(1, SleepTimerManager.MAX_TIME_MINUTES)
    return if (safe < 60) {
        "$safe" to "min"
    } else {
        val h = safe / 60
        val m = safe % 60
        if (m == 0) {
            "$h" to if (h == 1) "hour" else "hours"
        } else {
            "${h}h ${m}m" to "duration"
        }
    }
}

private fun formatShortMinuteChip(mins: Int): String = when {
    mins >= 60 && mins % 60 == 0 -> "${mins / 60}h"
    mins > 60 -> "${mins / 60}h ${mins % 60}m"
    else -> "${mins}m"
}

private fun formatCountdownClock(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val hrs = safe / 3600L
    val mins = (safe % 3600L) / 60L
    val secs = safe % 60L
    return if (hrs > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}