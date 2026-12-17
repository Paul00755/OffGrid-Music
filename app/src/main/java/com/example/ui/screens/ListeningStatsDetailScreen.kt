package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.*
import com.example.service.PlaybackState
import com.example.ui.components.*
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Calendar

enum class DetailedStatsPeriod(val title: String, val days: Int) {
    SEVEN_DAYS("Last 7 Days", 7),
    THIRTY_DAYS("Last 30 Days", 30),
    NINETY_DAYS("Last 3 Months", 90),
    ALL_TIME("All Time", 0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListeningStatsDetailScreen(
    playbackState: PlaybackState,
    getDailyStats: (Int) -> Flow<List<DailyListeningStat>>,
    getTimeOfDayStats: (Long) -> Flow<TimeOfDayDistribution>,
    getDurationPlayedBetween: (Long, Long) -> Flow<Long>,
    getTrackCountBetween: (Long, Long) -> Flow<Int>,
    getUniqueTrackCountBetween: (Long, Long) -> Flow<Int>,
    getMostPlayedSongsSince: (Long, Int) -> Flow<List<Song>>,
    getTopArtistsSince: (Long, Int) -> Flow<List<ArtistStat>>,
    getTopAlbumsSince: (Long, Int) -> Flow<List<AlbumStat>>,
    onSongClick: (Song) -> Unit,
    onPlayQueue: (Song, List<Song>) -> Unit,
    onBackClick: () -> Unit,
    onOpenRecentlyPlayed: () -> Unit,
    loadWrappedData: (suspend (Long, Long) -> WrappedData)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedPeriod by remember { mutableStateOf(DetailedStatsPeriod.SEVEN_DAYS) }
    var currentStoryRange by remember { mutableStateOf(StoryTimeRange.LAST_7_DAYS) }
    var showWrappedDialog by remember { mutableStateOf(false) }
    var showStoryPeriodDialog by remember { mutableStateOf(false) }
    var showSharePeriodDialog by remember { mutableStateOf(false) }
    var showShareStatsCardDialog by remember { mutableStateOf(false) }
    var screenEntered by remember { mutableStateOf(true) }

    // Calculate start timestamp for selected filter using strict midnight boundaries
    val filterStartTimeMs = remember(selectedPeriod) {
        if (selectedPeriod == DetailedStatsPeriod.ALL_TIME) {
            0L
        } else {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, -(selectedPeriod.days - 1))
            }
            cal.timeInMillis
        }
    }

    // Lifetime Flows
    val lifetimeDurationFlow = remember { getDurationPlayedBetween(0L, Long.MAX_VALUE) }
    val lifetimeDurationMs by lifetimeDurationFlow.collectAsState(initial = 0L)

    val lifetimeTrackCountFlow = remember { getTrackCountBetween(0L, Long.MAX_VALUE) }
    val lifetimeTrackCount by lifetimeTrackCountFlow.collectAsState(initial = 0)

    val lifetimeUniqueCountFlow = remember { getUniqueTrackCountBetween(0L, Long.MAX_VALUE) }
    val lifetimeUniqueCount by lifetimeUniqueCountFlow.collectAsState(initial = 0)

    val lifetimeTopSongsFlow = remember { getMostPlayedSongsSince(0L, 5) }
    val lifetimeTopSongs by lifetimeTopSongsFlow.collectAsState(initial = emptyList())

    val daysForPeriod = remember(selectedPeriod) {
        when (selectedPeriod) {
            DetailedStatsPeriod.SEVEN_DAYS -> 7
            DetailedStatsPeriod.THIRTY_DAYS -> 30
            DetailedStatsPeriod.NINETY_DAYS -> 90
            DetailedStatsPeriod.ALL_TIME -> 365
        }
    }
    // Filtered period Flows
    val dailyStatsFlow = remember(daysForPeriod) { getDailyStats(daysForPeriod) }
    val dailyStats by dailyStatsFlow.collectAsState(initial = emptyList())

    // 365-day Flow for the Listening Activity Heatmap
    val heatmapStatsFlow = remember { getDailyStats(365) }
    val heatmapStats by heatmapStatsFlow.collectAsState(initial = emptyList())

    val timeOfDayFlow = remember(filterStartTimeMs) { getTimeOfDayStats(filterStartTimeMs) }
    val timeOfDay by timeOfDayFlow.collectAsState(initial = TimeOfDayDistribution())

    val totalDurationFlow = remember(filterStartTimeMs) { getDurationPlayedBetween(filterStartTimeMs, Long.MAX_VALUE) }
    val totalDurationMs by totalDurationFlow.collectAsState(initial = 0L)

    val trackCountFlow = remember(filterStartTimeMs) { getTrackCountBetween(filterStartTimeMs, Long.MAX_VALUE) }
    val trackCount by trackCountFlow.collectAsState(initial = 0)

    val uniqueTrackCountFlow = remember(filterStartTimeMs) { getUniqueTrackCountBetween(filterStartTimeMs, Long.MAX_VALUE) }
    val uniqueTrackCount by uniqueTrackCountFlow.collectAsState(initial = 0)

    val topSongsFlow = remember(filterStartTimeMs) { getMostPlayedSongsSince(filterStartTimeMs, 20) }
    val topSongs by topSongsFlow.collectAsState(initial = emptyList())

    LaunchedEffect(topSongs) {
        if (topSongs.isNotEmpty()) {
            com.example.ui.components.ArtworkResolutionCache.preloadWindow(
                context = context,
                songs = topSongs,
                firstVisibleIndex = 0,
                windowAhead = 20,
                windowBehind = 0
            )
        }
    }

    val mostPlayedLifetimeSong = lifetimeTopSongs.firstOrNull() ?: topSongs.firstOrNull()

    // Midnight boundary anchors for real Period Comparison (Today vs Yesterday, Period vs Previous Period)
    val todayStartMs = remember {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
    val yesterdayStartMs = remember(todayStartMs) {
        Calendar.getInstance().apply {
            timeInMillis = todayStartMs
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis
    }

    val comparisonWindow = remember(selectedPeriod, todayStartMs) {
        fun midnightOffset(daysDelta: Int): Long = Calendar.getInstance().apply {
            timeInMillis = todayStartMs
            add(Calendar.DAY_OF_YEAR, daysDelta)
        }.timeInMillis

        when (selectedPeriod) {
            DetailedStatsPeriod.SEVEN_DAYS -> PeriodComparisonWindow(
                currentLabel = "Last 7 Days",
                previousLabel = "Last Week",
                vsLabel = "vs. Last Week",
                currentStartMs = midnightOffset(-6),
                previousStartMs = midnightOffset(-13),
                previousEndMs = midnightOffset(-6)
            )
            DetailedStatsPeriod.THIRTY_DAYS -> PeriodComparisonWindow(
                currentLabel = "Last 30 Days",
                previousLabel = "Last Month",
                vsLabel = "vs. Last Month",
                currentStartMs = midnightOffset(-29),
                previousStartMs = midnightOffset(-59),
                previousEndMs = midnightOffset(-29)
            )
            DetailedStatsPeriod.NINETY_DAYS -> PeriodComparisonWindow(
                currentLabel = "Last 3 Months",
                previousLabel = "Prior 3 Months",
                vsLabel = "vs. Prior 3 Months",
                currentStartMs = midnightOffset(-89),
                previousStartMs = midnightOffset(-179),
                previousEndMs = midnightOffset(-89)
            )
            DetailedStatsPeriod.ALL_TIME -> PeriodComparisonWindow(
                currentLabel = "This Month",
                previousLabel = "Last Month",
                vsLabel = "vs. Last Month",
                currentStartMs = midnightOffset(-29),
                previousStartMs = midnightOffset(-59),
                previousEndMs = midnightOffset(-29)
            )
        }
    }

    val todayDurationFlow = remember(todayStartMs) { getDurationPlayedBetween(todayStartMs, Long.MAX_VALUE) }
    val todayDurationMs by todayDurationFlow.collectAsState(initial = 0L)
    val todayPlaysFlow = remember(todayStartMs) { getTrackCountBetween(todayStartMs, Long.MAX_VALUE) }
    val todayPlaysCount by todayPlaysFlow.collectAsState(initial = 0)

    val yesterdayDurationFlow = remember(yesterdayStartMs, todayStartMs) {
        getDurationPlayedBetween(yesterdayStartMs, todayStartMs)
    }
    val yesterdayDurationMs by yesterdayDurationFlow.collectAsState(initial = 0L)
    val yesterdayPlaysFlow = remember(yesterdayStartMs, todayStartMs) {
        getTrackCountBetween(yesterdayStartMs, todayStartMs)
    }
    val yesterdayPlaysCount by yesterdayPlaysFlow.collectAsState(initial = 0)

    val compareCurrentDurFlow = remember(comparisonWindow.currentStartMs) {
        getDurationPlayedBetween(comparisonWindow.currentStartMs, Long.MAX_VALUE)
    }
    val compareCurrentDurMs by compareCurrentDurFlow.collectAsState(initial = 0L)
    val compareCurrentPlaysFlow = remember(comparisonWindow.currentStartMs) {
        getTrackCountBetween(comparisonWindow.currentStartMs, Long.MAX_VALUE)
    }
    val compareCurrentPlaysCount by compareCurrentPlaysFlow.collectAsState(initial = 0)

    val comparePrevDurFlow = remember(comparisonWindow.previousStartMs, comparisonWindow.previousEndMs) {
        getDurationPlayedBetween(comparisonWindow.previousStartMs, comparisonWindow.previousEndMs)
    }
    val comparePrevDurMs by comparePrevDurFlow.collectAsState(initial = 0L)
    val comparePrevPlaysFlow = remember(comparisonWindow.previousStartMs, comparisonWindow.previousEndMs) {
        getTrackCountBetween(comparisonWindow.previousStartMs, comparisonWindow.previousEndMs)
    }
    val comparePrevPlaysCount by comparePrevPlaysFlow.collectAsState(initial = 0)

    val topArtistsFlow = remember(filterStartTimeMs) { getTopArtistsSince(filterStartTimeMs, 10) }
    val topArtists by topArtistsFlow.collectAsState(initial = emptyList())

    val topAlbumsFlow = remember(filterStartTimeMs) { getTopAlbumsSince(filterStartTimeMs, 10) }
    val topAlbums by topAlbumsFlow.collectAsState(initial = emptyList())

    var periodLoadedWrappedData by remember { mutableStateOf<WrappedData?>(null) }
    LaunchedEffect(filterStartTimeMs, loadWrappedData) {
        if (loadWrappedData != null) {
            try {
                periodLoadedWrappedData = loadWrappedData(filterStartTimeMs, Long.MAX_VALUE)
            } catch (_: Exception) {}
        }
    }

    // Compute real-time Streak stats from 365-day heatmapStats + repository WrappedData
    val computedStreaks = remember(heatmapStats, dailyStats, periodLoadedWrappedData, totalDurationMs) {
        val sourceDays = if (heatmapStats.isNotEmpty()) heatmapStats else dailyStats
        var longest = 0
        var run = 0
        for (stat in sourceDays) {
            if (stat.durationMs > 0L) {
                run += 1
                if (run > longest) longest = run
            } else {
                run = 0
            }
        }

        var current = 0
        if (sourceDays.isNotEmpty()) {
            val lastIdx = sourceDays.lastIndex
            val startIdx = when {
                sourceDays[lastIdx].durationMs > 0L -> lastIdx
                lastIdx >= 1 && sourceDays[lastIdx - 1].durationMs > 0L -> lastIdx - 1
                else -> -1
            }
            if (startIdx >= 0) {
                var i = startIdx
                while (i >= 0 && sourceDays[i].durationMs > 0L) {
                    current += 1
                    i -= 1
                }
            }
        }

        val finalCurrent = maxOf(current, periodLoadedWrappedData?.currentStreakDays ?: 0)
        val finalLongest = maxOf(longest, periodLoadedWrappedData?.longestStreakDays ?: 0, finalCurrent)
        Pair(finalCurrent, finalLongest)
    }
    val currentStreakDays = computedStreaks.first
    val longestStreakDays = computedStreaks.second

    // Compute Wrapped Data strictly from real recorded listening data for the active period
    val wrappedData = remember(periodLoadedWrappedData, totalDurationMs, trackCount, uniqueTrackCount, topSongs, topArtists, topAlbums, timeOfDay, dailyStats, currentStreakDays, longestStreakDays) {
        if (periodLoadedWrappedData != null) {
            return@remember periodLoadedWrappedData!!.copy(
                currentStreakDays = maxOf(periodLoadedWrappedData!!.currentStreakDays, currentStreakDays),
                longestStreakDays = maxOf(periodLoadedWrappedData!!.longestStreakDays, longestStreakDays)
            )
        }
        val effectiveTopSong = topSongs.firstOrNull()
        val totalMins = totalDurationMs / (1000L * 60L)
        val activeDays = dailyStats.count { it.durationMs > 0L }

        val (archetype, desc) = if (totalDurationMs == 0L && trackCount == 0) {
            Pair(
                "No Listening Yet",
                "Play your favorite tracks to unlock real listening insights for this period."
            )
        } else {
            when (timeOfDay.dominantVibe) {
                "Night Owl" -> Pair("Night Owl Explorer", "Your peak hours are late at night with immersive, uninterrupted listening sessions.")
                "Early Bird" -> Pair("Dawn Melodist", "You start your mornings energized with music that sets the rhythm for your day.")
                "Daytime Groover" -> Pair("Midday Flow Master", "Music fuels your daytime focus, keeping your productivity high and spirits upbeat.")
                else -> Pair("Sonic Harmonizer", "You unwind in the evenings with rich soundscapes and eclectic favorites.")
            }
        }

        val topSongPlays = effectiveTopSong?.playCount ?: 0
        val topSongDuration = if (effectiveTopSong != null && topSongPlays > 0 && effectiveTopSong.durationMs > 0L) {
            (topSongPlays.toLong() * effectiveTopSong.durationMs).coerceAtMost(totalDurationMs)
        } else {
            0L
        }

        WrappedData(
            totalMinutes = totalMins,
            totalTracks = trackCount,
            uniqueTracks = uniqueTrackCount,
            activeDaysCount = activeDays,
            currentStreakDays = currentStreakDays,
            longestStreakDays = longestStreakDays,
            topSong = effectiveTopSong,
            topSongPlayCount = topSongPlays,
            topSongDurationMs = topSongDuration,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            timeOfDay = timeOfDay,
            listenerArchetype = archetype,
            archetypeDescription = desc
        )
    }

    if (showWrappedDialog) {
        WrappedStoryDialog(
            wrappedData = wrappedData,
            timePeriodTitle = currentStoryRange.displayLabel,
            initialRange = currentStoryRange,
            loadWrappedData = loadWrappedData,
            onDismiss = { showWrappedDialog = false },
            onPlaySong = { onSongClick(it) },
            onPlayTopQueue = { songs ->
                if (songs.isNotEmpty()) {
                    onPlayQueue(songs.first(), songs)
                }
            }
        )
    }

    if (showStoryPeriodDialog) {
        SharePeriodSelectionDialog(
            selectedRange = currentStoryRange,
            title = "Launch Story Recap",
            subtitle = "Choose a date, range, or timeframe for your Story",
            onDismiss = { showStoryPeriodDialog = false },
            onRangeSelected = { range ->
                currentStoryRange = range
                showStoryPeriodDialog = false
                showWrappedDialog = true
            }
        )
    }

    if (showSharePeriodDialog) {
        SharePeriodSelectionDialog(
            selectedRange = currentStoryRange,
            onDismiss = { showSharePeriodDialog = false },
            onRangeSelected = { range ->
                currentStoryRange = range
                showSharePeriodDialog = false
                showShareStatsCardDialog = true
            }
        )
    }

    if (showShareStatsCardDialog) {
        ShareStatsCardDialog(
            wrappedData = wrappedData,
            timePeriodTitle = currentStoryRange.displayLabel,
            initialRange = currentStoryRange,
            initialPeriod = currentStoryRange.period,
            loadWrappedData = loadWrappedData,
            onDismiss = { showShareStatsCardDialog = false }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = BentoScreenBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = "Listening Insights",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.4).sp,
                            color = BentoTextPrimary
                        )
                        Text(
                            text = "Activity & playback analytics",
                            fontSize = 12.sp,
                            color = BentoTextSecondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = BentoTextPrimary
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSharePeriodDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share My Stats Card",
                            tint = BentoTextPrimary
                        )
                    }
                    IconButton(onClick = { showStoryPeriodDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.PlayCircleOutline,
                            contentDescription = "OffGrid Wrapped",
                            tint = BentoPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        LaunchedEffect(topSongs) {
            if (topSongs.isNotEmpty()) {
                com.example.ui.components.ArtworkResolutionCache.preloadWindow(
                    context = context,
                    songs = topSongs,
                    firstVisibleIndex = 0,
                    windowAhead = 25,
                    windowBehind = 0
                )
            }
        }

        val adaptiveMetrics = LocalAdaptiveMetrics.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentAlignment = Alignment.TopCenter
        ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = adaptiveMetrics.listContentMaxWidth)
                .padding(horizontal = adaptiveMetrics.horizontalPadding),
            verticalArrangement = Arrangement.spacedBy(adaptiveMetrics.sectionSpacing),
            contentPadding = PaddingValues(bottom = adaptiveMetrics.bottomBarClearance, top = 8.dp)
        ) {
            // Executive Wrapped & Lifetime Summary Card
            item(key = "stats_wrapped_summary", contentType = "stats_wrapped_summary") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 0) {
                    WrappedSummaryShowcaseCard(
                        lifetimePlaytimeMs = lifetimeDurationMs,
                        lifetimeTracksCount = lifetimeTrackCount,
                        lifetimeUniqueCount = lifetimeUniqueCount,
                        mostPlayedSong = mostPlayedLifetimeSong,
                        listenerArchetype = wrappedData.listenerArchetype,
                        isPlaying = playbackState.isPlaying,
                        currentSongId = playbackState.currentSong?.id,
                        onPlaySong = onSongClick,
                        onLaunchWrapped = { showStoryPeriodDialog = true },
                        onShareStats = { showSharePeriodDialog = true }
                    )
                }
            }

            // Dedicated Listening Streak Showcase Card (Current Streak, Highest Streak & Full Scrollable History)
            item(key = "stats_listening_streak", contentType = "stats_listening_streak") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 45) {
                    ListeningStreakShowcaseCard(
                        currentStreakDays = currentStreakDays,
                        longestStreakDays = longestStreakDays,
                        recentDays = if (heatmapStats.isNotEmpty()) heatmapStats else dailyStats
                    )
                }
            }

            // Time Period Filter Strip (horizontally scrollable so compact screens never squeeze)
            item(key = "stats_period_chips", contentType = "stats_period_chips") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 70) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DetailedStatsPeriod.values().forEach { period ->
                            val isSelected = selectedPeriod == period
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (isSelected) BentoPrimary else BentoCardSurface,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) BentoPrimary else BentoCardBorder
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable {
                                        selectedPeriod = period
                                        currentStoryRange = when (period) {
                                            DetailedStatsPeriod.SEVEN_DAYS -> StoryTimeRange.LAST_7_DAYS
                                            DetailedStatsPeriod.THIRTY_DAYS -> StoryTimeRange.THIS_MONTH
                                            DetailedStatsPeriod.NINETY_DAYS -> StoryTimeRange.forPeriod(StoryPeriod.LAST_MONTH)
                                            DetailedStatsPeriod.ALL_TIME -> StoryTimeRange.ALL_TIME
                                        }
                                    }
                            ) {
                                Text(
                                    text = period.title,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) BentoOnPrimary else BentoTextSecondary,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Real Period Comparison Card (Today vs Yesterday & Active Period vs Previous Period)
            item(key = "stats_period_comparison", contentType = "stats_period_comparison") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 105) {
                    ListeningComparisonShowcaseCard(
                        todayDurationMs = todayDurationMs,
                        todayPlays = todayPlaysCount,
                        yesterdayDurationMs = yesterdayDurationMs,
                        yesterdayPlays = yesterdayPlaysCount,
                        periodCurrentLabel = comparisonWindow.currentLabel,
                        periodPreviousLabel = comparisonWindow.previousLabel,
                        periodVsLabel = comparisonWindow.vsLabel,
                        periodCurrentDurationMs = compareCurrentDurMs,
                        periodCurrentPlays = compareCurrentPlaysCount,
                        periodPreviousDurationMs = comparePrevDurMs,
                        periodPreviousPlays = comparePrevPlaysCount
                    )
                }
            }

            // Period Visual Summary Bar Chart
            item(key = "stats_bar_chart", contentType = "stats_bar_chart") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 140) {
                    val chartTitle = remember(selectedPeriod) {
                        when (selectedPeriod) {
                            DetailedStatsPeriod.SEVEN_DAYS -> "7-Day Listening Activity"
                            DetailedStatsPeriod.THIRTY_DAYS -> "30-Day Listening Activity"
                            DetailedStatsPeriod.NINETY_DAYS -> "3-Month Listening Activity"
                            DetailedStatsPeriod.ALL_TIME -> "All-Time Listening Activity"
                        }
                    }
                    val periodTotalMs = remember(dailyStats) { dailyStats.sumOf { it.durationMs } }
                    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")

                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = BentoCardSurface
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = chartTitle,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                    color = BentoTextPrimary
                                )
                                Text(
                                    text = formatListeningDuration(periodTotalMs),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = tnumStyle,
                                    color = BentoPrimary
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            DailyListeningBarChart(
                                dailyStats = dailyStats,
                                chartHeight = 180.dp,
                                showSummaryHeader = true,
                                accentColor = BentoPrimary
                            )
                        }
                    }
                }
            }

            // Listening Activity Heatmap (Contribution grid)
            item(key = "stats_heatmap", contentType = "stats_heatmap") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 175) {
                    ListeningActivityHeatmapCard(
                        dailyStats = heatmapStats,
                        accentColor = BentoPrimary
                    )
                }
            }

            // Key Metrics Matrix (unified 2x2 hairline grid — restrained, editorial)
            item(key = "stats_key_metrics", contentType = "stats_key_metrics") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 210) {
                    val isDarkTheme = BentoBackground.luminance() < 0.5f
                    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    val daysDivider = if (selectedPeriod.days > 0) selectedPeriod.days else 30
                    val dailyAvgMs = if (daysDivider > 0) totalDurationMs / daysDivider else 0L
                    val positiveInk = if (isDarkTheme) Color(0xFF4ADE80) else Color(0xFF15803D)
                    val negativeInk = if (isDarkTheme) Color(0xFFF87171) else Color(0xFFB91C1C)
                    val hairline = BentoCardBorder.copy(alpha = 0.65f)

                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = BentoCardSurface
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Summary Metrics",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                    color = BentoTextPrimary
                                )
                                Text(
                                    text = selectedPeriod.title.uppercase(Locale.getDefault()),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 1.sp,
                                    color = BentoTextSecondary
                                )
                            }

                            HorizontalDivider(color = hairline)

                            // Top Row: Total Listened | Plays
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "TOTAL LISTENED",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.8.sp,
                                            color = BentoTextSecondary
                                        )
                                        if (selectedPeriod != DetailedStatsPeriod.ALL_TIME && (compareCurrentDurMs > 0L || comparePrevDurMs > 0L)) {
                                            val deltaMs = compareCurrentDurMs - comparePrevDurMs
                                            val compactBadgeColor = when {
                                                deltaMs > 0L -> positiveInk
                                                deltaMs < 0L -> negativeInk
                                                else -> BentoTextSecondary
                                            }
                                            val compactBadgeText = when {
                                                comparePrevDurMs == 0L && compareCurrentDurMs > 0L -> "New"
                                                deltaMs == 0L -> "0%"
                                                else -> {
                                                    val pct = ((abs(deltaMs).toDouble() / comparePrevDurMs.toDouble()) * 100.0).roundToInt().coerceAtMost(999)
                                                    if (deltaMs > 0L) "+$pct%" else "-$pct%"
                                                }
                                            }
                                            Text(
                                                text = compactBadgeText,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                style = tnumStyle,
                                                color = compactBadgeColor
                                            )
                                        }
                                    }
                                    Text(
                                        text = formatListeningDuration(totalDurationMs),
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = (-0.5).sp,
                                        style = tnumStyle,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "Active listening",
                                        fontSize = 11.sp,
                                        color = BentoTextSecondary
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .background(hairline)
                                )

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "PLAYS",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = BentoTextSecondary
                                    )
                                    Text(
                                        text = "$trackCount",
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = (-0.5).sp,
                                        style = tnumStyle,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "$uniqueTrackCount unique ${if (uniqueTrackCount == 1) "track" else "tracks"}",
                                        fontSize = 11.sp,
                                        color = BentoTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            HorizontalDivider(color = hairline)

                            // Bottom Row: Daily Average | Listening Rhythm
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "DAILY AVERAGE",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = BentoTextSecondary
                                    )
                                    Text(
                                        text = formatListeningDuration(dailyAvgMs),
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = (-0.5).sp,
                                        style = tnumStyle,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "Per day in range",
                                        fontSize = 11.sp,
                                        color = BentoTextSecondary
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .background(hairline)
                                )

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "PEAK WINDOW",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = BentoTextSecondary
                                    )
                                    Text(
                                        text = timeOfDay.dominantVibe,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = (-0.3).sp,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                    Text(
                                        text = "Dominant rhythm",
                                        fontSize = 11.sp,
                                        color = BentoTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Listening Clock / Time of Day Breakdown (single-accent peak highlight)
            item(key = "stats_time_of_day", contentType = "stats_time_of_day") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 280) {
                    val totalT = timeOfDay.totalMs.coerceAtLeast(1L)
                    val mPct = ((timeOfDay.morningDurationMs.toFloat() / totalT) * 100).toInt()
                    val aPct = ((timeOfDay.afternoonDurationMs.toFloat() / totalT) * 100).toInt()
                    val ePct = ((timeOfDay.eveningDurationMs.toFloat() / totalT) * 100).toInt()
                    val nPct = ((timeOfDay.nightDurationMs.toFloat() / totalT) * 100).toInt()
                    val maxSlotDuration = maxOf(
                        timeOfDay.morningDurationMs,
                        timeOfDay.afternoonDurationMs,
                        timeOfDay.eveningDurationMs,
                        timeOfDay.nightDurationMs
                    )
                    val neutralBarColor = BentoTextSecondary.copy(alpha = 0.42f)

                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = BentoCardSurface
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Time of Day",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                    color = BentoTextPrimary
                                )
                                Text(
                                    text = timeOfDay.dominantVibe,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = BentoTextSecondary
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                val morningPeak = maxSlotDuration > 0L && timeOfDay.morningDurationMs == maxSlotDuration
                                val afternoonPeak = maxSlotDuration > 0L && timeOfDay.afternoonDurationMs == maxSlotDuration && !morningPeak
                                val eveningPeak = maxSlotDuration > 0L && timeOfDay.eveningDurationMs == maxSlotDuration && !morningPeak && !afternoonPeak
                                val nightPeak = maxSlotDuration > 0L && timeOfDay.nightDurationMs == maxSlotDuration && !morningPeak && !afternoonPeak && !eveningPeak

                                DetailedTimeSlotRow(
                                    title = "Morning",
                                    windowLabel = "05:00 – 12:00",
                                    pct = mPct,
                                    durationMs = timeOfDay.morningDurationMs,
                                    color = if (morningPeak) BentoPrimary else neutralBarColor,
                                    isPeak = morningPeak
                                )
                                DetailedTimeSlotRow(
                                    title = "Afternoon",
                                    windowLabel = "12:00 – 17:00",
                                    pct = aPct,
                                    durationMs = timeOfDay.afternoonDurationMs,
                                    color = if (afternoonPeak) BentoPrimary else neutralBarColor,
                                    isPeak = afternoonPeak
                                )
                                DetailedTimeSlotRow(
                                    title = "Evening",
                                    windowLabel = "17:00 – 22:00",
                                    pct = ePct,
                                    durationMs = timeOfDay.eveningDurationMs,
                                    color = if (eveningPeak) BentoPrimary else neutralBarColor,
                                    isPeak = eveningPeak
                                )
                                DetailedTimeSlotRow(
                                    title = "Late Night",
                                    windowLabel = "22:00 – 05:00",
                                    pct = nPct,
                                    durationMs = timeOfDay.nightDurationMs,
                                    color = if (nightPeak) BentoPrimary else neutralBarColor,
                                    isPeak = nightPeak
                                )
                            }
                        }
                    }
                }
            }

            // Top Songs Section
            item(key = "stats_top_songs_header", contentType = "stats_section_header") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 350) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Most Played Tracks",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                            color = BentoTextPrimary
                        )
                        Text(
                            text = "${topSongs.size} tracks",
                            fontSize = 12.sp,
                            color = BentoTextSecondary
                        )
                    }
                }
            }

            if (topSongs.isNotEmpty()) {
                val topSongMaxPlays = topSongs.maxOfOrNull { it.playCount }?.coerceAtLeast(1) ?: 1
                itemsIndexed(
                    items = topSongs,
                    key = { _, s -> "top_${s.id}" },
                    contentType = { _, _ -> "stats_top_song_item" }
                ) { index, song ->
                    val onTopSongClick = remember(song, topSongs, onPlayQueue) {
                        { onPlayQueue(song, topSongs) }
                    }
                    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    val rankText = String.format(Locale.US, "%02d", index + 1)
                    val playShare = (song.playCount.toFloat() / topSongMaxPlays.toFloat()).coerceIn(0f, 1f)

                    BentoCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onTopSongClick),
                        backgroundColor = BentoCardSurface
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = rankText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                style = tnumStyle,
                                color = if (index < 3) BentoPrimary else BentoTextSecondary,
                                modifier = Modifier.width(26.dp)
                            )
                            AlbumArtView(
                                song = song,
                                modifier = Modifier.size(44.dp),
                                cornerRadius = 8
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = song.displayTitle,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${song.displayArtist} · ${song.displayAlbum}",
                                    fontSize = 11.5.sp,
                                    color = BentoTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (song.playCount > 0) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(0.72f)
                                            .height(3.dp)
                                            .clip(CircleShape)
                                            .background(BentoCardBorder.copy(alpha = 0.45f))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(playShare.coerceAtLeast(0.06f))
                                                .clip(CircleShape)
                                                .background(
                                                    if (index == 0) BentoPrimary else BentoPrimary.copy(alpha = 0.52f)
                                                )
                                        )
                                    }
                                }
                            }
                            if (song.playCount > 0) {
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = "${song.playCount}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = tnumStyle,
                                        color = if (index < 3) BentoPrimary else BentoTextPrimary
                                    )
                                    Text(
                                        text = if (song.playCount == 1) "play" else "plays",
                                        fontSize = 10.sp,
                                        color = BentoTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "stats_top_songs_empty", contentType = "stats_empty") {
                    Text(
                        text = "No songs played during this period yet.",
                        fontSize = 13.sp,
                        color = BentoTextSecondary,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }

            // Top Artists
            if (topArtists.isNotEmpty()) {
                item(key = "stats_top_artists", contentType = "stats_top_artists") {
                    AnimatedStatsSection(visible = screenEntered, delayMs = 420) {
                        val visibleArtists = topArtists.take(6)
                        val maxArtistPlays = visibleArtists.maxOfOrNull { it.playCount }?.coerceAtLeast(1) ?: 1
                        val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")

                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = BentoCardSurface
                        ) {
                            Column(modifier = Modifier.padding(18.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Top Artists",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = (-0.2).sp,
                                        color = BentoTextPrimary
                                    )
                                    Text(
                                        text = "Top ${visibleArtists.size}",
                                        fontSize = 11.5.sp,
                                        color = BentoTextSecondary
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                visibleArtists.forEachIndexed { idx, artist ->
                                    val share = (artist.playCount.toFloat() / maxArtistPlays.toFloat()).coerceIn(0.06f, 1f)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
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
                                                    style = tnumStyle,
                                                    color = if (idx == 0) BentoPrimary else BentoTextSecondary,
                                                    modifier = Modifier.width(26.dp)
                                                )
                                                Text(
                                                    text = artist.name,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = BentoTextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "${artist.playCount} plays · ${formatListeningDuration(artist.totalDurationMs)}",
                                                fontSize = 11.5.sp,
                                                style = tnumStyle,
                                                color = BentoTextSecondary
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 26.dp)
                                                .height(3.dp)
                                                .clip(CircleShape)
                                                .background(BentoCardBorder.copy(alpha = 0.45f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(share)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (idx == 0) BentoPrimary else BentoPrimary.copy(alpha = 0.48f)
                                                    )
                                            )
                                        }
                                    }
                                    if (idx < visibleArtists.lastIndex) {
                                        HorizontalDivider(color = BentoCardBorder.copy(alpha = 0.45f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Top Albums
            if (topAlbums.isNotEmpty()) {
                item(key = "stats_top_albums", contentType = "stats_top_albums") {
                    AnimatedStatsSection(visible = screenEntered, delayMs = 460) {
                        val visibleAlbums = topAlbums.take(5)
                        val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")

                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = BentoCardSurface
                        ) {
                            Column(modifier = Modifier.padding(18.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Top Albums",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = (-0.2).sp,
                                        color = BentoTextPrimary
                                    )
                                    Text(
                                        text = "Top ${visibleAlbums.size}",
                                        fontSize = 11.5.sp,
                                        color = BentoTextSecondary
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                visibleAlbums.forEachIndexed { idx, album ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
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
                                                style = tnumStyle,
                                                color = if (idx == 0) BentoPrimary else BentoTextSecondary,
                                                modifier = Modifier.width(26.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = album.name,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = BentoTextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = album.artist,
                                                    fontSize = 11.5.sp,
                                                    color = BentoTextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "${album.playCount} ${if (album.playCount == 1) "play" else "plays"}",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            style = tnumStyle,
                                            color = if (idx == 0) BentoPrimary else BentoTextSecondary
                                        )
                                    }
                                    if (idx < visibleAlbums.lastIndex) {
                                        HorizontalDivider(color = BentoCardBorder.copy(alpha = 0.45f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Jump to Recently Played Button
            item(key = "stats_history_button", contentType = "stats_history_button") {
                AnimatedStatsSection(visible = screenEntered, delayMs = 500) {
                    BentoCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenRecentlyPlayed),
                        backgroundColor = BentoCardSurface
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "View Chronological History",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = BentoTextPrimary
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = BentoTextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun AnimatedStatsSection(
    visible: Boolean,
    delayMs: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (visible) {
        Box(modifier = modifier) {
            content()
        }
    }
}

@Composable
private fun DetailedTimeSlotRow(
    title: String,
    windowLabel: String,
    pct: Int,
    durationMs: Long,
    color: Color,
    isPeak: Boolean
) {
    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val animatedProgress by animateFloatAsState(
        targetValue = (pct / 100f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "time_slot_progress"
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    fontSize = 13.sp,
                    color = BentoTextPrimary,
                    fontWeight = if (isPeak) FontWeight.SemiBold else FontWeight.Medium
                )
                Text(
                    text = windowLabel,
                    fontSize = 11.sp,
                    style = tnumStyle,
                    color = BentoTextSecondary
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
                            letterSpacing = 0.6.sp,
                            color = BentoPrimary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp)
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = formatListeningDuration(durationMs),
                    fontSize = 11.5.sp,
                    style = tnumStyle,
                    color = BentoTextSecondary
                )
                Text(
                    text = "$pct%",
                    fontSize = 12.5.sp,
                    fontWeight = if (isPeak) FontWeight.Bold else FontWeight.SemiBold,
                    style = tnumStyle,
                    color = if (isPeak) BentoPrimary else BentoTextPrimary
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape)
                .background(BentoCardBorder.copy(alpha = 0.45f))
        ) {
            if (animatedProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animatedProgress.coerceAtLeast(0.02f))
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }
    }
}

@Composable
fun WrappedSummaryShowcaseCard(
    lifetimePlaytimeMs: Long,
    lifetimeTracksCount: Int,
    lifetimeUniqueCount: Int,
    mostPlayedSong: Song?,
    listenerArchetype: String,
    isPlaying: Boolean,
    currentSongId: Long?,
    onPlaySong: (Song) -> Unit,
    onLaunchWrapped: () -> Unit,
    onShareStats: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = BentoBackground.luminance() < 0.5f
    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val hairline = BentoCardBorder.copy(alpha = 0.65f)

    BentoCard(
        modifier = modifier.fillMaxWidth(),
        backgroundColor = BentoCardSurface
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            BentoPrimary.copy(alpha = if (isDark) 0.10f else 0.07f),
                            Color.Transparent
                        )
                    )
                )
                .padding(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Editorial Kicker & Archetype Tag
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "LIFETIME OVERVIEW",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                        color = BentoTextSecondary
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = BentoTextPrimary.copy(alpha = if (isDark) 0.07f else 0.05f),
                        border = BorderStroke(0.8.dp, hairline)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(BentoPrimary)
                            )
                            Text(
                                text = listenerArchetype,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Oversized Tabular Lifetime Duration + Inline Totals
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = formatListeningDuration(lifetimePlaytimeMs),
                        fontSize = 36.sp,
                        lineHeight = 40.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1.2).sp,
                        style = tnumStyle,
                        color = BentoTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$lifetimeTracksCount total plays  ·  $lifetimeUniqueCount unique ${if (lifetimeUniqueCount == 1) "track" else "tracks"}",
                        fontSize = 12.5.sp,
                        style = tnumStyle,
                        color = BentoTextSecondary
                    )
                }

                HorizontalDivider(color = hairline)

                // Integrated #1 All-Time Track Section (no nested purple boxes)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MOST PLAYED TRACK",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.2.sp,
                            color = BentoTextSecondary
                        )
                        if (mostPlayedSong != null && mostPlayedSong.playCount > 0) {
                            Text(
                                text = "${mostPlayedSong.playCount} plays",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = tnumStyle,
                                color = BentoPrimary
                            )
                        }
                    }

                    if (mostPlayedSong != null) {
                        val isThisSongPlaying = isPlaying && currentSongId == mostPlayedSong.id
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                AlbumArtView(
                                    song = mostPlayedSong,
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                    cornerRadius = 10
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = mostPlayedSong.displayTitle,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${mostPlayedSong.displayArtist} · ${formatListeningDuration(mostPlayedSong.playCount * mostPlayedSong.durationMs)}",
                                        fontSize = 12.sp,
                                        style = tnumStyle,
                                        color = BentoTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            Surface(
                                shape = CircleShape,
                                color = BentoPrimary,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .clickable { onPlaySong(mostPlayedSong) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isThisSongPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (isThisSongPlaying) "Pause Anthem" else "Play Anthem",
                                        tint = BentoOnPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Play tracks to surface your most-played favorite here.",
                            fontSize = 12.5.sp,
                            color = BentoTextSecondary
                        )
                    }
                }

                // Restrained Editorial Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onLaunchWrapped,
                        modifier = Modifier
                            .weight(1.15f)
                            .height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BentoPrimary,
                            contentColor = BentoOnPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = BentoOnPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Story Recap",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = onShareStats,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BentoCardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = BentoTextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            tint = BentoTextPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Share Card",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningActivityHeatmapCard(
    dailyStats: List<DailyListeningStat>,
    accentColor: Color = BentoPrimary
) {
    // Build a 7-row (Sun..Sat) x N-week matrix aligned by day of week, covering up to 52 weeks
    val weeksData = remember(dailyStats) {
        if (dailyStats.isEmpty()) {
            emptyList<List<DailyListeningStat?>>()
        } else {
            val cal = Calendar.getInstance().apply {
                timeInMillis = dailyStats.first().dayStartMs
            }
            // Shift so Monday = 0, Tuesday = 1, ..., Sunday = 6 (matches Mon/Wed/Fri row labels)
            val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK) // Sun=1..Sat=7
            val leadingNulls = when (dayOfWeek) {
                Calendar.MONDAY -> 0
                Calendar.TUESDAY -> 1
                Calendar.WEDNESDAY -> 2
                Calendar.THURSDAY -> 3
                Calendar.FRIDAY -> 4
                Calendar.SATURDAY -> 5
                else -> 6
            }
            val padded = buildList<DailyListeningStat?> {
                repeat(leadingNulls) { add(null) }
                addAll(dailyStats)
            }
            padded.chunked(7).map { week ->
                if (week.size < 7) week + List(7 - week.size) { null } else week
            }
        }
    }

    var selectedDay by remember(dailyStats) {
        mutableStateOf(dailyStats.lastOrNull { it.isToday } ?: dailyStats.lastOrNull())
    }

    val maxDurationMs = remember(dailyStats) {
        val max = dailyStats.maxOfOrNull { it.durationMs } ?: 0L
        maxOf(max, 30 * 60 * 1000L) // minimum 30 min scale for 4 intensity tiers
    }

    val activeDaysCount = remember(dailyStats) {
        dailyStats.count { it.durationMs > 0L }
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(weeksData) {
        if (weeksData.isNotEmpty()) {
            val targetMax = snapshotFlow { scrollState.maxValue }
                .first { it < Int.MAX_VALUE }
            if (targetMax > 0) {
                scrollState.scrollTo(targetMax)
            }
        }
    }

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = BentoCardSurface
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Listening Consistency",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    color = BentoTextPrimary
                )

                Text(
                    text = "$activeDaysCount active ${if (activeDaysCount == 1) "day" else "days"}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    color = BentoTextSecondary
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val isDarkHeatmap = BentoBackground.luminance() < 0.5f
            val emptyCellColor = BentoTextPrimary.copy(alpha = if (isDarkHeatmap) 0.08f else 0.07f)
            val tier1Color = accentColor.copy(alpha = 0.28f)
            val tier2Color = accentColor.copy(alpha = 0.52f)
            val tier3Color = accentColor.copy(alpha = 0.76f)
            val selectedCellBorderColor = BentoTextPrimary
            val compactLabelStyle = LocalTextStyle.current.copy(
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            )
            val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")

            // Selected Day Info Strip
            selectedDay?.let { day ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = BentoTextPrimary.copy(alpha = if (isDarkHeatmap) 0.05f else 0.04f),
                    border = BorderStroke(0.8.dp, BentoCardBorder.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (day.isToday) "Today · ${day.fullDate}" else "${day.dayLabel} · ${day.fullDate}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoTextPrimary
                        )
                        Text(
                            text = "${formatListeningDuration(day.durationMs)} · ${day.trackCount} ${if (day.trackCount == 1) "play" else "plays"}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = tnumStyle,
                            color = accentColor
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                // Day-of-week labels column (Mon, Wed, Fri) with includeFontPadding=false so text never clips
                Column(
                    modifier = Modifier
                        .width(26.dp)
                        .padding(top = 18.dp, end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    val dayLabels = listOf("Mon", "", "Wed", "", "Fri", "", "")
                    dayLabels.forEach { label ->
                        Box(
                            modifier = Modifier.height(12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (label.isNotEmpty()) {
                                Text(
                                    text = label,
                                    fontSize = 9.sp,
                                    lineHeight = 10.sp,
                                    style = compactLabelStyle,
                                    color = BentoTextSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                // Horizontally scrollable weeks grid with month headers on top and single-Canvas 7x53 cell matrix
                val weekHeaders = remember(weeksData) {
                    var lastShownMonth = ""
                    weeksData.map { week ->
                        val firstStatInWeek = week.firstOrNull { it != null }
                        val monthName = firstStatInWeek?.fullDate?.substringBefore(' ') ?: ""
                        val dayNum = firstStatInWeek?.fullDate?.substringAfter(' ')?.toIntOrNull() ?: 99
                        val showMonthHeader = monthName.isNotEmpty() && monthName != lastShownMonth && dayNum <= 14
                        if (showMonthHeader) {
                            lastShownMonth = monthName
                            monthName
                        } else {
                            ""
                        }
                    }
                }

                val totalGridWidthDp = remember(weeksData.size) {
                    val count = weeksData.size.coerceAtLeast(1)
                    (count * 12 + (count - 1) * 3).dp
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(scrollState)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.height(15.dp)
                    ) {
                        weekHeaders.forEach { monthLabel ->
                            Box(
                                modifier = Modifier
                                    .height(15.dp)
                                    .width(12.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (monthLabel.isNotEmpty()) {
                                    Text(
                                        text = monthLabel,
                                        fontSize = 9.sp,
                                        lineHeight = 10.sp,
                                        style = compactLabelStyle,
                                        color = BentoTextSecondary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Visible
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(3.dp))

                    val selectedDayStartMs = selectedDay?.dayStartMs
                    val density = LocalDensity.current
                    val cellPx = with(density) { 12.dp.toPx() }
                    val gapPx = with(density) { 3.dp.toPx() }
                    val stepPx = cellPx + gapPx

                    androidx.compose.foundation.Canvas(
                        modifier = Modifier
                            .width(totalGridWidthDp)
                            .height(102.dp) // 7 * 12.dp + 6 * 3.dp
                            .pointerInput(weeksData, stepPx) {
                                detectTapGestures { tapOffset ->
                                    val col = (tapOffset.x / stepPx).toInt()
                                    val row = (tapOffset.y / stepPx).toInt()
                                    if (col in weeksData.indices && row in 0..6) {
                                        val tappedStat = weeksData[col].getOrNull(row)
                                        if (tappedStat != null) {
                                            selectedDay = tappedStat
                                        }
                                    }
                                }
                            }
                    ) {
                        val cellPx = 12.dp.toPx()
                        val gapPx = 3.dp.toPx()
                        val stepPx = cellPx + gapPx
                        val corner = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        val cellSize = androidx.compose.ui.geometry.Size(cellPx, cellPx)
                        val borderStroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.4.dp.toPx())

                        for (col in weeksData.indices) {
                            val week = weeksData[col]
                            val x = col * stepPx
                            for (row in 0 until minOf(7, week.size)) {
                                val dayStat = week[row] ?: continue
                                val y = row * stepPx
                                val cellColor = if (dayStat.durationMs <= 0L) {
                                    emptyCellColor
                                } else {
                                    val ratio = (dayStat.durationMs.toFloat() / maxDurationMs.toFloat()).coerceIn(0f, 1f)
                                    when {
                                        ratio < 0.25f -> tier1Color
                                        ratio < 0.50f -> tier2Color
                                        ratio < 0.75f -> tier3Color
                                        else -> accentColor
                                    }
                                }
                                val topLeft = androidx.compose.ui.geometry.Offset(x, y)
                                drawRoundRect(
                                    color = cellColor,
                                    topLeft = topLeft,
                                    size = cellSize,
                                    cornerRadius = corner
                                )
                                if (selectedDayStartMs == dayStat.dayStartMs) {
                                    drawRoundRect(
                                        color = selectedCellBorderColor,
                                        topLeft = topLeft,
                                        size = cellSize,
                                        cornerRadius = corner,
                                        style = borderStroke
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Bottom-right "Less [][][][][] More" legend using theme-aware heatmap ramp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Less",
                    fontSize = 10.sp,
                    color = BentoTextSecondary
                )
                Spacer(modifier = Modifier.width(6.dp))
                val legendColors = listOf(
                    emptyCellColor,
                    tier1Color,
                    tier2Color,
                    tier3Color,
                    accentColor
                )
                legendColors.forEach { color ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 1.5.dp)
                            .size(10.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(color)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "More",
                    fontSize = 10.sp,
                    color = BentoTextSecondary
                )
            }
        }
    }
}

@Immutable
private data class PeriodComparisonWindow(
    val currentLabel: String,
    val previousLabel: String,
    val vsLabel: String,
    val currentStartMs: Long,
    val previousStartMs: Long,
    val previousEndMs: Long
)

@Composable
fun ListeningComparisonShowcaseCard(
    todayDurationMs: Long,
    todayPlays: Int,
    yesterdayDurationMs: Long,
    yesterdayPlays: Int,
    periodCurrentLabel: String,
    periodPreviousLabel: String,
    periodVsLabel: String,
    periodCurrentDurationMs: Long,
    periodCurrentPlays: Int,
    periodPreviousDurationMs: Long,
    periodPreviousPlays: Int,
    modifier: Modifier = Modifier
) {
    val hairline = BentoCardBorder.copy(alpha = 0.65f)
    BentoCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("listening_comparison_card"),
        backgroundColor = BentoCardSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Listening Pace",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    color = BentoTextPrimary
                )
                Text(
                    text = "Period comparison",
                    fontSize = 11.5.sp,
                    color = BentoTextSecondary
                )
            }

            PeriodComparisonBlock(
                title = "Today vs. Yesterday",
                currentLabel = "Today",
                previousLabel = "Yesterday",
                currentDurationMs = todayDurationMs,
                currentPlays = todayPlays,
                previousDurationMs = yesterdayDurationMs,
                previousPlays = yesterdayPlays,
                modifier = Modifier.testTag("comparison_today_vs_yesterday")
            )

            HorizontalDivider(color = hairline)

            PeriodComparisonBlock(
                title = "$periodCurrentLabel $periodVsLabel",
                currentLabel = periodCurrentLabel,
                previousLabel = periodPreviousLabel,
                currentDurationMs = periodCurrentDurationMs,
                currentPlays = periodCurrentPlays,
                previousDurationMs = periodPreviousDurationMs,
                previousPlays = periodPreviousPlays,
                modifier = Modifier.testTag("comparison_period_vs_previous")
            )
        }
    }
}

@Composable
private fun PeriodComparisonBlock(
    title: String,
    currentLabel: String,
    previousLabel: String,
    currentDurationMs: Long,
    currentPlays: Int,
    previousDurationMs: Long,
    previousPlays: Int,
    modifier: Modifier = Modifier
) {
    val isDark = BentoBackground.luminance() < 0.5f
    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val deltaMs = currentDurationMs - previousDurationMs
    val deltaPlays = currentPlays - previousPlays
    val positiveGreen = if (isDark) Color(0xFF4ADE80) else Color(0xFF15803D)
    val negativeCoral = if (isDark) Color(0xFFF87171) else Color(0xFFB91C1C)

    val isMore = deltaMs > 0L
    val isLess = deltaMs < 0L
    val accentColor = when {
        isMore -> positiveGreen
        isLess -> negativeCoral
        else -> BentoTextSecondary
    }

    val trendIcon = when {
        isMore -> Icons.AutoMirrored.Filled.TrendingUp
        isLess -> Icons.AutoMirrored.Filled.TrendingDown
        else -> Icons.AutoMirrored.Filled.TrendingFlat
    }

    val deltaSummary = remember(currentDurationMs, previousDurationMs, deltaMs) {
        when {
            currentDurationMs == 0L && previousDurationMs == 0L -> "No plays yet"
            previousDurationMs == 0L && currentDurationMs > 0L -> "+${formatListeningDuration(currentDurationMs)} · New"
            deltaMs == 0L -> "Same pace"
            else -> {
                val absDur = formatListeningDuration(abs(deltaMs))
                val pct = ((abs(deltaMs).toDouble() / previousDurationMs.toDouble()) * 100.0).roundToInt()
                val pctText = if (pct > 999) ">999%" else "$pct%"
                if (deltaMs > 0L) "+$absDur ($pctText)" else "-$absDur ($pctText)"
            }
        }
    }

    val maxMs = maxOf(currentDurationMs, previousDurationMs, 1L)
    val currentRatio by animateFloatAsState(
        targetValue = if (currentDurationMs == 0L) 0f else (currentDurationMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f),
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "comparison_current_bar"
    )
    val previousRatio by animateFloatAsState(
        targetValue = if (previousDurationMs == 0L) 0f else (previousDurationMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f),
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "comparison_previous_bar"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = BentoTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = accentColor.copy(alpha = if (isDark) 0.14f else 0.10f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = trendIcon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = deltaSummary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = tnumStyle,
                        color = accentColor,
                        maxLines = 1
                    )
                }
            }
        }

        // Current period bar
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentLabel,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = BentoTextPrimary
                )
                Text(
                    text = "${formatListeningDuration(currentDurationMs)} · $currentPlays ${if (currentPlays == 1) "play" else "plays"}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = tnumStyle,
                    color = BentoTextPrimary
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(BentoCardBorder.copy(alpha = 0.45f))
            ) {
                if (currentRatio > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(currentRatio)
                            .clip(CircleShape)
                            .background(BentoPrimary)
                    )
                }
            }
        }

        // Previous period bar
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = previousLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = BentoTextSecondary
                )
                val playsDiffLabel = when {
                    currentPlays == 0 && previousPlays == 0 -> ""
                    deltaPlays > 0 -> " (+$deltaPlays)"
                    deltaPlays < 0 -> " ($deltaPlays)"
                    else -> ""
                }
                Text(
                    text = "${formatListeningDuration(previousDurationMs)} · $previousPlays ${if (previousPlays == 1) "play" else "plays"}$playsDiffLabel",
                    fontSize = 11.sp,
                    style = tnumStyle,
                    color = BentoTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(BentoCardBorder.copy(alpha = 0.45f))
            ) {
                if (previousRatio > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(previousRatio)
                            .clip(CircleShape)
                            .background(BentoTextSecondary.copy(alpha = 0.38f))
                    )
                }
            }
        }
    }
}

internal data class StreakTimelineEntry(
    val stat: DailyListeningStat,
    val isFuture: Boolean
)

internal fun buildStreakTimelineWithFutureWeek(
    displayDays: List<DailyListeningStat>
): List<StreakTimelineEntry> {
    if (displayDays.isEmpty()) return emptyList()
    val historical = displayDays.map { StreakTimelineEntry(stat = it, isFuture = false) }
    val lastDayMs = displayDays.last().dayStartMs
    val cal = Calendar.getInstance().apply {
        timeInMillis = lastDayMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    // Append remaining days in the current Monday–Sunday week (Mon=6 .. Sat=1).
    // If Today is Sunday (end of week), show the next 6 upcoming days so future dates remain visible.
    val remainingInWeek = when (cal.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> 6
        Calendar.TUESDAY -> 5
        Calendar.WEDNESDAY -> 4
        Calendar.THURSDAY -> 3
        Calendar.FRIDAY -> 2
        Calendar.SATURDAY -> 1
        else -> 6
    }
    val weekdayFmt = SimpleDateFormat("EEE", Locale.getDefault())
    val fullDateFmt = SimpleDateFormat("MMM d", Locale.getDefault())
    val future = buildList {
        for (offset in 1..remainingInWeek) {
            val nextCal = (cal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
            }
            val nextMs = nextCal.timeInMillis
            add(
                StreakTimelineEntry(
                    stat = DailyListeningStat(
                        dayLabel = weekdayFmt.format(Date(nextMs)),
                        fullDate = fullDateFmt.format(Date(nextMs)),
                        dayStartMs = nextMs,
                        durationMs = 0L,
                        trackCount = 0,
                        isToday = false
                    ),
                    isFuture = true
                )
            )
        }
    }
    return historical + future
}

@Composable
fun ListeningStreakShowcaseCard(
    currentStreakDays: Int,
    longestStreakDays: Int,
    recentDays: List<DailyListeningStat>,
    modifier: Modifier = Modifier
) {
    val isDark = BentoBackground.luminance() < 0.5f
    val tnumStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val streakAccent = BentoPrimary
    val recordAmber = if (isDark) Color(0xFFE6B46C) else Color(0xFFB4690E)
    val missedMuted = BentoTextSecondary.copy(alpha = 0.48f)
    val futureRingMuted = BentoTextSecondary.copy(alpha = if (isDark) 0.42f else 0.48f)
    val hairline = BentoCardBorder.copy(alpha = 0.65f)

    // Trim empty days prior to user's very first recorded listening day while preserving at least 14 days for scrolling
    val displayDays = remember(recentDays) {
        if (recentDays.isEmpty()) return@remember emptyList()
        val firstActiveIdx = recentDays.indexOfFirst { it.durationMs > 0L }
        if (firstActiveIdx < 0) {
            recentDays.takeLast(14)
        } else {
            val startIdx = minOf(firstActiveIdx, (recentDays.size - 14).coerceAtLeast(0))
            recentDays.subList(startIdx, recentDays.size)
        }
    }

    val timelineEntries = remember(displayDays) {
        buildStreakTimelineWithFutureWeek(displayDays)
    }
    val todayIndex = displayDays.lastIndex
    val futureDaysCount = (timelineEntries.size - displayDays.size).coerceAtLeast(0)

    // Identify the index range of the longest streak run in displayDays (historical only)
    val bestRunRange = remember(displayDays) {
        var bestStart = -1
        var bestEnd = -1
        var bestLen = 0
        var runStart = -1
        for (i in displayDays.indices) {
            if (displayDays[i].durationMs > 0L) {
                if (runStart < 0) runStart = i
                val len = i - runStart + 1
                if (len >= bestLen) {
                    bestLen = len
                    bestStart = runStart
                    bestEnd = i
                }
            } else {
                runStart = -1
            }
        }
        if (bestLen > 0) bestStart..bestEnd else null
    }

    val activeDaysCount = remember(displayDays) { displayDays.count { it.durationMs > 0L } }
    val missedDaysCount = remember(displayDays) { displayDays.count { it.durationMs == 0L } }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var selectedDayStartMs by remember { mutableStateOf<Long?>(null) }

    val todayAnchorScrollIdx = remember(todayIndex, futureDaysCount, timelineEntries.size) {
        if (timelineEntries.isEmpty()) 0
        else if (futureDaysCount <= 3) timelineEntries.lastIndex
        else (todayIndex - 1).coerceAtLeast(0)
    }

    // Default scroll position shows Today alongside upcoming future dates of the week
    LaunchedEffect(timelineEntries.size, todayIndex) {
        if (displayDays.isNotEmpty() && timelineEntries.isNotEmpty()) {
            listState.scrollToItem(todayAnchorScrollIdx)
            if (selectedDayStartMs == null || timelineEntries.none { it.stat.dayStartMs == selectedDayStartMs }) {
                selectedDayStartMs = displayDays[todayIndex].dayStartMs
            }
        }
    }

    val selectedEntry = remember(timelineEntries, selectedDayStartMs, todayIndex) {
        timelineEntries.firstOrNull { it.stat.dayStartMs == selectedDayStartMs }
            ?: timelineEntries.getOrNull(todayIndex)
            ?: timelineEntries.lastOrNull()
    }
    val selectedDayIndex = remember(timelineEntries, selectedEntry) {
        if (selectedEntry == null) -1
        else timelineEntries.indexOfFirst { it.stat.dayStartMs == selectedEntry.stat.dayStartMs }
    }

    BentoCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("listening_streak_card"),
        backgroundColor = BentoCardSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Listening Streak",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        color = BentoTextPrimary
                    )
                    Text(
                        text = if (displayDays.isNotEmpty()) {
                            "$activeDaysCount active · $missedDaysCount missed (${displayDays.size}d)"
                        } else {
                            "Play a track today to start a streak"
                        },
                        fontSize = 11.5.sp,
                        style = tnumStyle,
                        color = BentoTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (currentStreakDays > 0) streakAccent.copy(alpha = 0.14f) else BentoTextPrimary.copy(alpha = 0.06f)
                ) {
                    Text(
                        text = if (currentStreakDays > 0) "ACTIVE" else "READY",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (currentStreakDays > 0) streakAccent else BentoTextSecondary,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Unified Split Metric Strip: Current Streak | Longest Run
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = BentoTextPrimary.copy(alpha = if (isDark) 0.04f else 0.03f),
                border = BorderStroke(0.8.dp, hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "CURRENT STREAK",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                            color = BentoTextSecondary
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "$currentStreakDays",
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                style = tnumStyle,
                                color = if (currentStreakDays > 0) streakAccent else BentoTextPrimary
                            )
                            Text(
                                text = if (currentStreakDays == 1) "day" else "days",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = BentoTextSecondary,
                                modifier = Modifier.padding(bottom = 3.dp)
                            )
                        }
                        Text(
                            text = if (currentStreakDays > 0) "Active run" else "Listen today",
                            fontSize = 10.5.sp,
                            color = BentoTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(hairline)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "LONGEST RUN",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                            color = BentoTextSecondary
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "$longestStreakDays",
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                style = tnumStyle,
                                color = if (longestStreakDays > 0) recordAmber else BentoTextPrimary
                            )
                            Text(
                                text = if (longestStreakDays == 1) "day" else "days",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = BentoTextSecondary,
                                modifier = Modifier.padding(bottom = 3.dp)
                            )
                        }
                        Text(
                            text = if (longestStreakDays > 0 && currentStreakDays >= longestStreakDays) "Personal best" else "All-time best",
                            fontSize = 10.5.sp,
                            color = BentoTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Full Horizontally Scrollable Streak Timeline (History + Upcoming Week)
            if (timelineEntries.isNotEmpty()) {
                val weekdayFmt = remember { SimpleDateFormat("EEE", Locale.getDefault()) }
                val dayNumFmt = remember { SimpleDateFormat("d", Locale.getDefault()) }
                val monthShortFmt = remember { SimpleDateFormat("MMM", Locale.getDefault()) }
                val fullDateFmt = remember { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = BentoTextPrimary.copy(alpha = if (isDark) 0.035f else 0.025f),
                    border = BorderStroke(0.8.dp, hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Selected Day Inspector + Quick Jump Actions
                        if (selectedEntry != null) {
                            val selectedDay = selectedEntry.stat
                            val isSelectedFuture = selectedEntry.isFuture
                            val isSelectedActive = !isSelectedFuture && selectedDay.durationMs > 0L
                            val isSelectedToday = selectedDayIndex == todayIndex
                            val isSelectedYesterday = selectedDayIndex == todayIndex - 1
                            val isSelectedTomorrow = selectedDayIndex == todayIndex + 1
                            val formattedTitle = remember(
                                selectedDay.dayStartMs,
                                isSelectedToday,
                                isSelectedYesterday,
                                isSelectedTomorrow,
                                isSelectedFuture
                            ) {
                                val base = fullDateFmt.format(Date(selectedDay.dayStartMs))
                                when {
                                    isSelectedToday -> "Today · $base"
                                    isSelectedYesterday -> "Yesterday · $base"
                                    isSelectedTomorrow -> "Tomorrow · $base"
                                    isSelectedFuture -> "Upcoming · $base"
                                    else -> base
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = formattedTitle,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = BentoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = when {
                                            isSelectedFuture -> if (currentStreakDays > 0) {
                                                "Waiting · Keep listening daily to keep your streak alive"
                                            } else {
                                                "Waiting · Listen daily to build your streak"
                                            }
                                            isSelectedActive -> "${formatListeningDuration(selectedDay.durationMs)} · ${selectedDay.trackCount} ${if (selectedDay.trackCount == 1) "play" else "plays"}"
                                            else -> "No listening recorded"
                                        },
                                        fontSize = 11.sp,
                                        style = tnumStyle,
                                        color = when {
                                            isSelectedFuture -> streakAccent.copy(alpha = 0.90f)
                                            isSelectedActive -> streakAccent
                                            else -> BentoTextSecondary
                                        },
                                        maxLines = if (isSelectedFuture) 2 else 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (bestRunRange != null && longestStreakDays > 1) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = recordAmber.copy(alpha = 0.14f),
                                            border = BorderStroke(0.8.dp, recordAmber.copy(alpha = 0.32f)),
                                            modifier = Modifier
                                                .testTag("streak_jump_best_button")
                                                .clip(RoundedCornerShape(50))
                                                .clickable {
                                                    val targetIdx = bestRunRange.first
                                                    selectedDayStartMs = displayDays[targetIdx].dayStartMs
                                                    coroutineScope.launch {
                                                        listState.animateScrollToItem(targetIdx)
                                                    }
                                                }
                                        ) {
                                            Text(
                                                text = "Best",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = recordAmber,
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = BentoPrimary.copy(alpha = 0.12f),
                                        border = BorderStroke(0.8.dp, BentoPrimary.copy(alpha = 0.30f)),
                                        modifier = Modifier
                                            .testTag("streak_jump_today_button")
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                if (todayIndex >= 0) {
                                                    selectedDayStartMs = displayDays[todayIndex].dayStartMs
                                                    coroutineScope.launch {
                                                        listState.animateScrollToItem(todayAnchorScrollIdx)
                                                    }
                                                }
                                            }
                                    ) {
                                        Text(
                                            text = "Today",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = BentoPrimary,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Scrollable Horizontal Streak Timeline
                        LazyRow(
                            state = listState,
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("streak_scrollable_timeline")
                        ) {
                            itemsIndexed(
                                items = timelineEntries,
                                key = { _, item -> item.stat.dayStartMs }
                            ) { idx, entry ->
                                val dayStat = entry.stat
                                val isFuture = entry.isFuture
                                val isActive = !isFuture && dayStat.durationMs > 0L
                                val isToday = idx == todayIndex
                                val isSelected = selectedEntry?.stat?.dayStartMs == dayStat.dayStartMs
                                val isInBestRun = !isFuture && bestRunRange != null && idx in bestRunRange
                                val prevEntry = timelineEntries.getOrNull(idx - 1)
                                val nextEntry = timelineEntries.getOrNull(idx + 1)
                                val prevActive = prevEntry != null && !prevEntry.isFuture && prevEntry.stat.durationMs > 0L
                                val nextActive = nextEntry != null && !nextEntry.isFuture && nextEntry.stat.durationMs > 0L

                                val showMonthTag = remember(dayStat.dayStartMs, idx) {
                                    if (idx == 0) true
                                    else {
                                        val currM = monthShortFmt.format(Date(dayStat.dayStartMs))
                                        val prevM = monthShortFmt.format(Date(timelineEntries[idx - 1].stat.dayStartMs))
                                        currM != prevM
                                    }
                                }
                                val monthLabel = remember(dayStat.dayStartMs) {
                                    monthShortFmt.format(Date(dayStat.dayStartMs)).uppercase(Locale.getDefault())
                                }
                                val shortDay = remember(dayStat.dayStartMs) {
                                    weekdayFmt.format(Date(dayStat.dayStartMs)).take(3)
                                }
                                val dayNum = remember(dayStat.dayStartMs) {
                                    dayNumFmt.format(Date(dayStat.dayStartMs))
                                }

                                val nodeColor = if (isInBestRun && isActive) recordAmber else streakAccent

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .width(52.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isSelected) BentoPrimary.copy(alpha = 0.10f) else Color.Transparent
                                        )
                                        .clickable { selectedDayStartMs = dayStat.dayStartMs }
                                        .padding(vertical = 6.dp)
                                        .testTag("streak_day_node_$idx")
                                ) {
                                    Text(
                                        text = if (showMonthTag) monthLabel else "",
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isFuture) BentoTextSecondary.copy(alpha = 0.7f) else BentoTextSecondary,
                                        letterSpacing = 0.6.sp,
                                        maxLines = 1
                                    )

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(30.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (idx > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.CenterStart)
                                                    .fillMaxWidth(0.5f)
                                                    .height(if (isActive && prevActive) 2.5.dp else 1.dp)
                                                    .background(
                                                        when {
                                                            isActive && prevActive -> nodeColor.copy(alpha = 0.65f)
                                                            isFuture -> hairline.copy(alpha = 0.30f)
                                                            else -> hairline.copy(alpha = 0.45f)
                                                        }
                                                    )
                                            )
                                        }
                                        if (idx < timelineEntries.lastIndex) {
                                            val nextIsFuture = nextEntry?.isFuture == true
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.CenterEnd)
                                                    .fillMaxWidth(0.5f)
                                                    .height(if (isActive && nextActive) 2.5.dp else 1.dp)
                                                    .background(
                                                        when {
                                                            isActive && nextActive -> nodeColor.copy(alpha = 0.65f)
                                                            isFuture || nextIsFuture -> hairline.copy(alpha = 0.30f)
                                                            else -> hairline.copy(alpha = 0.45f)
                                                        }
                                                    )
                                            )
                                        }

                                        if (isFuture) {
                                            val ringColor = if (isSelected) BentoPrimary else futureRingMuted
                                            val nodeSize = if (isSelected) 28.dp else 24.dp
                                            Box(
                                                modifier = Modifier
                                                    .size(nodeSize)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isSelected) BentoPrimary.copy(alpha = 0.12f)
                                                        else BentoCardSurface.copy(alpha = 0.65f)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Canvas(modifier = Modifier.fillMaxSize()) {
                                                    val strokePx = (if (isSelected) 1.8.dp else 1.2.dp).toPx()
                                                    drawCircle(
                                                        color = ringColor,
                                                        radius = (size.minDimension - strokePx) / 2f,
                                                        style = Stroke(
                                                            width = strokePx,
                                                            pathEffect = PathEffect.dashPathEffect(
                                                                floatArrayOf(6f, 5f),
                                                                0f
                                                            )
                                                        )
                                                    )
                                                }
                                                Icon(
                                                    imageVector = Icons.Default.Schedule,
                                                    contentDescription = "Upcoming day waiting for daily listen",
                                                    tint = if (isSelected) BentoPrimary else BentoTextSecondary.copy(alpha = 0.68f),
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(if (isSelected) 28.dp else 24.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        when {
                                                            isActive -> nodeColor
                                                            else -> BentoCardSurface
                                                        }
                                                    )
                                                    .border(
                                                        width = if (isSelected) 2.dp else 1.dp,
                                                        color = when {
                                                            isSelected -> BentoTextPrimary
                                                            isActive -> nodeColor
                                                            isToday -> BentoPrimary.copy(alpha = 0.55f)
                                                            else -> hairline
                                                        },
                                                        shape = CircleShape
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isActive) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = "Active streak day",
                                                        tint = if (nodeColor.luminance() > 0.45f) Color.Black else Color.White,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                } else {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(4.dp)
                                                            .clip(CircleShape)
                                                            .background(missedMuted)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Text(
                                        text = if (isToday) "Today" else shortDay,
                                        fontSize = 9.5.sp,
                                        fontWeight = if (isToday || isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = when {
                                            isSelected -> BentoPrimary
                                            isFuture -> BentoTextSecondary.copy(alpha = 0.72f)
                                            isActive -> BentoTextPrimary
                                            else -> BentoTextSecondary
                                        },
                                        maxLines = 1
                                    )

                                    Text(
                                        text = dayNum,
                                        fontSize = 9.sp,
                                        style = tnumStyle,
                                        color = if (isFuture) BentoTextSecondary.copy(alpha = 0.68f) else BentoTextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        // Quiet Legend (Active · Rest · Upcoming · Best)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(streakAccent)
                                    )
                                    Text(text = "Active", fontSize = 10.sp, color = BentoTextSecondary)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .border(1.dp, hairline, CircleShape)
                                    )
                                    Text(text = "Rest", fontSize = 10.sp, color = BentoTextSecondary)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Schedule,
                                        contentDescription = null,
                                        tint = BentoTextSecondary.copy(alpha = 0.78f),
                                        modifier = Modifier.size(10.dp)
                                    )
                                    Text(text = "Upcoming", fontSize = 10.sp, color = BentoTextSecondary)
                                }
                                if (bestRunRange != null && longestStreakDays > 1) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(recordAmber)
                                        )
                                        Text(text = "Best", fontSize = 10.sp, color = BentoTextSecondary)
                                    }
                                }
                            }
                            Text(
                                text = "Scroll",
                                fontSize = 10.sp,
                                color = BentoTextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}


