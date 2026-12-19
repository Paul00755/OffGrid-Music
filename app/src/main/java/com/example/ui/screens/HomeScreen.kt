package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.AlbumStat
import com.example.data.model.ArtistStat
import com.example.data.model.Playlist
import com.example.data.model.Song
import com.example.scanner.ScanProgress
import com.example.service.PlaybackState
import com.example.service.SleepTimerState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.BentoCard
import com.example.ui.components.SongItem
import com.example.ui.theme.*
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Calendar

enum class StatsPeriod(val label: String, val days: Int) {
    TODAY("Today", 0),
    YESTERDAY("Yesterday", 1),
    WEEK("This Week", 7),
    MONTH("This Month", 30),
    ALL_TIME("All Time", 3650)
}

enum class MostPlayedFilter(val label: String, val days: Int) {
    THREE_DAYS("3 Days", 3),
    SEVEN_DAYS("7 Days", 7),
    THIRTY_DAYS("30 Days", 30),
    THIS_MONTH("This Month", 30),
    ALL_TIME("All Time", 3650)
}

@Composable
fun DottedDivider(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.outline,
    strokeWidth: Float = 3f,
    intervals: FloatArray = floatArrayOf(8f, 8f)
) {
    androidx.compose.foundation.Canvas(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .height(1.dp)
    ) {
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(0f, 0f),
            end = androidx.compose.ui.geometry.Offset(size.width, 0f),
            strokeWidth = strokeWidth,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(intervals, 0f)
        )
    }
}

@Composable
fun SidebarMenuItem(
    icon: ImageVector,
    label: String,
    badge: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(BentoPrimary.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = BentoPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = BentoTextPrimary
            )
        }
        if (badge != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = BentoPrimary.copy(alpha = 0.10f),
                border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.22f))
            ) {
                Text(
                    text = badge,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = BentoPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SidebarQuickTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String? = null,
    isHighlighted: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (isHighlighted) BentoPrimary.copy(alpha = 0.16f) else BentoCardDarkPurple.copy(alpha = 0.62f),
        border = BorderStroke(
            1.dp,
            if (isHighlighted) BentoPrimary.copy(alpha = 0.55f) else BentoBorder.copy(alpha = 0.45f)
        ),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(BentoPrimary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = BentoPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }

                if (!badge.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = BentoPrimary.copy(alpha = if (isHighlighted) 0.28f else 0.14f)
                    ) {
                        Text(
                            text = badge,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = BentoPrimary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 9.5.sp,
                    color = BentoTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    allSongs: List<Song>,
    favoriteSongs: List<Song>,
    recentlyPlayed: List<Song>,
    recentlyAdded: List<Song>,
    allPlaylists: List<Playlist>,
    mostPlayedPlaylists: List<Playlist> = emptyList(),
    playbackState: PlaybackState,
    scanProgress: ScanProgress,
    sleepTimerState: SleepTimerState,
    onSongClick: (Song) -> Unit,
    onPlaySongQueue: (Song, List<Song>) -> Unit,
    onTogglePlayPause: () -> Unit,
    onQuickShuffle: () -> Unit,
    onScanClick: () -> Unit,
    onFavoriteToggle: (Song) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onOpenSettings: (String?) -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    onOpenRecentlyPlayed: () -> Unit = {},
    onOpenStatsDetail: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onOpenPlaylists: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onSelectPlaylist: (Playlist) -> Unit = {},
    onPlayNext: (Song) -> Unit = {},
    onAddToQueue: (Song) -> Unit = {},
    onAddToPlaylist: (Song) -> Unit = {},
    onDeleteSong: (Song) -> Unit = {},
    onEditTags: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    onOpenAlbum: ((String) -> Unit)? = null,
    onOpenArtist: ((String) -> Unit)? = null,
    // Stats provider callbacks
    getDurationPlayedBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Long>,
    getTrackCountBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Int>,
    getUniqueTrackCountBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Int>,
    getMostPlayedSongsSince: (Long, Int) -> kotlinx.coroutines.flow.Flow<List<Song>>,
    getTopArtistsSince: (Long, Int) -> kotlinx.coroutines.flow.Flow<List<ArtistStat>>,
    getTopAlbumsSince: (Long, Int) -> kotlinx.coroutines.flow.Flow<List<AlbumStat>>,
    homeScreenLayout: String = "HERO_SPOTLIGHT",
    speedDialSongs: List<Song> = emptyList(),
    onRefreshSpeedDial: () -> Unit = {},
    homeSections: List<String> = listOf("continue_listening", "quick_actions", "listening_stats", "most_played", "most_played_playlists", "recently_played", "recently_added", "top_artists", "top_albums"),
    playbackPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>? = null,
    userAccount: com.example.auth.UserAccount? = null,
    effectiveDisplayName: String = "Music Lover",
    customAvatarUri: String? = null,
    onOpenAccount: () -> Unit = {},
    onOpenAuth: () -> Unit = {},
    onSignOut: () -> Unit = {},
    onScreenEntered: () -> Unit = {},
    waveformStyle: String = "SNAKE",
    onSeekTo: (Long) -> Unit = {},
    castSessionState: com.example.cast.CastSessionState = com.example.cast.CastSessionState(),
    onOpenCastSheet: (Boolean) -> Unit = {},
    onOpenPreviousQueues: () -> Unit = {},
    previousQueuesCount: Int = 0,
    modifier: Modifier = Modifier
) {
    var selectedMostPlayedFilter by remember { mutableStateOf(MostPlayedFilter.SEVEN_DAYS) }

    // Calculate start timestamp for selected filter using strict midnight boundaries
    val filterStartTimeMs = remember(selectedMostPlayedFilter) {
        when (selectedMostPlayedFilter) {
            MostPlayedFilter.ALL_TIME -> 0L
            MostPlayedFilter.THIS_MONTH -> Calendar.getInstance().apply {
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            else -> Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, -(selectedMostPlayedFilter.days - 1))
            }.timeInMillis
        }
    }

    val mostPlayedFlow = remember(filterStartTimeMs) { getMostPlayedSongsSince(filterStartTimeMs, 10) }
    val topArtistsFlow = remember(filterStartTimeMs) { getTopArtistsSince(filterStartTimeMs, 8) }
    val topAlbumsFlow = remember(filterStartTimeMs) { getTopAlbumsSince(filterStartTimeMs, 8) }

    val rawMostPlayedFilteredSongs by mostPlayedFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val rawTopArtists by topArtistsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val rawTopAlbums by topAlbumsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val mostPlayedFilteredSongs = remember(rawMostPlayedFilteredSongs, allSongs, selectedMostPlayedFilter) {
        if (rawMostPlayedFilteredSongs.size >= 10) {
            rawMostPlayedFilteredSongs.take(10)
        } else if (selectedMostPlayedFilter == MostPlayedFilter.ALL_TIME) {
            val existingIds = rawMostPlayedFilteredSongs.map { it.id }.toHashSet()
            val backfill = allSongs
                .filter { it.playCount > 0 && it.id !in existingIds }
                .sortedByDescending { it.playCount }
                .take(10 - rawMostPlayedFilteredSongs.size)
            (rawMostPlayedFilteredSongs + backfill).take(10)
        } else {
            rawMostPlayedFilteredSongs.take(10)
        }
    }

    val topArtists = remember(rawTopArtists, allSongs) {
        if (rawTopArtists.isNotEmpty()) {
            rawTopArtists
        } else {
            com.example.util.ArtistUtils.groupSongsByIndividualArtist(allSongs)
                .filter { (artistName, _) -> !com.example.util.ArtistUtils.isUnknownArtist(artistName) }
                .map { (artistName, songs) ->
                    ArtistStat(
                        name = artistName,
                        playCount = songs.sumOf { it.playCount },
                        totalDurationMs = songs.sumOf { it.durationMs }
                    )
                }
                .sortedWith(compareByDescending<ArtistStat> { it.playCount }.thenByDescending { it.totalDurationMs })
                .take(8)
        }
    }

    val topAlbums = remember(rawTopAlbums, allSongs) {
        if (rawTopAlbums.isNotEmpty()) {
            rawTopAlbums
        } else {
            allSongs
                .filter { it.displayAlbum.isNotBlank() && !it.displayAlbum.equals("Unknown Album", ignoreCase = true) }
                .groupBy { it.displayAlbum.trim() }
                .map { (albumName, songs) ->
                    AlbumStat(
                        name = albumName,
                        artist = songs.first().displayArtist,
                        playCount = songs.sumOf { it.playCount },
                        artworkUri = songs.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
                    )
                }
                .sortedWith(compareByDescending<AlbumStat> { it.playCount }.thenBy { it.name })
                .take(8)
        }
    }

    // Current/Last Song for "Continue Listening"
    val continueSong = playbackState.currentSong ?: recentlyPlayed.firstOrNull() ?: allSongs.firstOrNull()

    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()

    androidx.activity.compose.BackHandler(enabled = drawerState.isOpen) {
        coroutineScope.launch { drawerState.close() }
    }

    val openSidebar: () -> Unit = remember(drawerState, coroutineScope, context) {
        {
            com.example.util.HapticUtils.performClickHaptic(context)
            coroutineScope.launch { drawerState.open() }
        }
    }
    val closeSidebarAndRun: (() -> Unit) -> Unit = remember(drawerState, coroutineScope, context) {
        { action ->
            com.example.util.HapticUtils.performClickHaptic(context)
            coroutineScope.launch { drawerState.snapTo(DrawerValue.Closed) }
            action()
        }
    }

    LaunchedEffect(Unit) {
        onScreenEntered()
    }

    // Pre-decode thumbnails and sharp card covers for visible Home feed songs and albums so scrolling has zero frame drops
    LaunchedEffect(speedDialSongs, recentlyPlayed, recentlyAdded, mostPlayedFilteredSongs, topAlbums) {
        val topAlbumSongs = topAlbums.take(8).mapNotNull { album ->
            val matchingSong = allSongs.firstOrNull { it.displayAlbum.equals(album.name, ignoreCase = true) }
            if (matchingSong != null) {
                if (!album.artworkUri.isNullOrBlank() && matchingSong.artworkUri.isNullOrBlank()) {
                    matchingSong.copy(artworkUri = album.artworkUri)
                } else {
                    matchingSong
                }
            } else if (!album.artworkUri.isNullOrBlank()) {
                val syntheticAlbumSongId = (album.name.hashCode().toLong() and 0x7FFFFFFFL) + 10_000_000_000L
                Song(
                    id = syntheticAlbumSongId,
                    title = album.name,
                    artist = album.artist,
                    album = album.name,
                    durationMs = 0L,
                    path = "album_art_${album.name}",
                    contentUriString = "",
                    artworkUri = album.artworkUri
                )
            } else {
                null
            }
        }
        val homeCardSongs = buildList {
            addAll(recentlyPlayed.take(12))
            addAll(recentlyAdded.take(10))
            addAll(topAlbumSongs)
            addAll(speedDialSongs.take(10))
        }.distinctBy { it.id }
        val homeVisibleSongs = buildList {
            continueSong?.let { add(it) }
            addAll(mostPlayedFilteredSongs.take(10))
            addAll(homeCardSongs)
        }.distinctBy { it.id }
        if (homeVisibleSongs.isNotEmpty()) {
            com.example.ui.components.ArtworkResolutionCache.preloadWindow(
                context = context,
                songs = homeVisibleSongs,
                firstVisibleIndex = 0,
                windowAhead = homeVisibleSongs.size,
                windowBehind = 0
            )
        }
        if (homeCardSongs.isNotEmpty()) {
            com.example.ui.components.ArtworkResolutionCache.preloadCardArtwork(
                context = context,
                songs = homeCardSongs
            )
        }
    }

    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when (hour) {
            in 4..11 -> "Good Morning"
            in 12..16 -> "Good Afternoon"
            in 17..22 -> "Good Evening"
            else -> "Late Night Vibes"
        }
    }

    // Smooth, zero-flicker navigation drawer:
    // NEVER read drawerState.currentOffset during composition (doing so recomposes the entire
    // HomeScreen feed at 60-120fps on every drag/animation frame). Only guard the unmeasured
    // initial NaN frame inside the draw-phase graphicsLayer block with GPU layer caching.
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        scrimColor = DrawerDefaults.scrimColor,
        drawerContent = {
            ModalDrawerSheet(
                drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                drawerContainerColor = BentoCardSurface,
                drawerContentColor = BentoTextPrimary,
                windowInsets = WindowInsets(0, 0, 0, 0),
                modifier = Modifier
                    .widthIn(min = 256.dp, max = 312.dp)
                    .fillMaxWidth(0.78f)
                    .fillMaxHeight()
                    .graphicsLayer {
                        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                        // Hide solely before the first anchor measurement completes; never toggle during drags/animations
                        alpha = if (drawerState.currentOffset.isNaN()) 0f else 1f
                    }
            ) {
                val sleepBadgeText = if (sleepTimerState.isActive) {
                    if (sleepTimerState.mode == "SONGS") {
                        if (sleepTimerState.isFinalSleepTrack) "Final track"
                        else if (sleepTimerState.elapsedSongs > 0) "${sleepTimerState.elapsedSongs}/${sleepTimerState.totalSongs}"
                        else "${sleepTimerState.remainingSongs} songs"
                    } else "${(sleepTimerState.remainingSeconds / 60).coerceAtLeast(1)}m"
                } else "Off"

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BentoCardSurface)
                ) {
                    // 1. Compact Pinned Brand Bar
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    colors = listOf(
                                        BentoPrimary.copy(alpha = 0.14f),
                                        BentoPrimary.copy(alpha = 0.04f)
                                    )
                                )
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.35f)),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.app_logo),
                                    contentDescription = "OffGrid Music Logo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(modifier = Modifier.width(9.dp))
                            Text(
                                text = "OFFGRID MUSIC",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = BentoTextPrimary,
                                letterSpacing = 0.8.sp
                            )
                        }

                        Surface(
                            onClick = { coroutineScope.launch { drawerState.close() } },
                            shape = CircleShape,
                            color = BentoCardDarkPurple.copy(alpha = 0.65f),
                            modifier = Modifier.size(32.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close Menu",
                                    tint = BentoTextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = BentoBorder.copy(alpha = 0.4f))

                    // 2. Scrollable Drawer Body (Account + Quick Access + Shortcuts adapt smoothly to any height)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {

                        // Compact Account Card
                        val isLoggedIn = userAccount != null && (!userAccount.email.isNullOrBlank() || !userAccount.displayName.isNullOrBlank()) && !userAccount.isAnonymous
                        val avatarUrl = customAvatarUri ?: (if (isLoggedIn) userAccount?.photoUrl else null)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = BentoCardDarkPurple.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    closeSidebarAndRun {
                                        if (isLoggedIn) onOpenAccount() else onOpenAuth()
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(
                                        shape = CircleShape,
                                        color = BentoPrimary.copy(alpha = 0.18f),
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        if (!avatarUrl.isNullOrBlank()) {
                                            coil.compose.AsyncImage(
                                                model = avatarUrl,
                                                contentDescription = "Profile Photo",
                                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize().clip(CircleShape)
                                            )
                                        } else if (isLoggedIn && !userAccount?.displayName.isNullOrBlank()) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = userAccount!!.displayName!!.trim().first().uppercase(),
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 15.sp,
                                                    color = BentoPrimary
                                                )
                                            }
                                        } else if (isLoggedIn && !userAccount?.email.isNullOrBlank()) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = userAccount!!.email!!.trim().first().uppercase(),
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 15.sp,
                                                    color = BentoPrimary
                                                )
                                            }
                                        } else {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Default.AccountCircle,
                                                    contentDescription = "Profile Photo",
                                                    tint = BentoPrimary,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isLoggedIn) effectiveDisplayName else "Welcome to OffGrid",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (isLoggedIn) (userAccount?.email ?: "Account connected") else "Offline mode active",
                                            fontSize = 10.5.sp,
                                            color = BentoTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (isLoggedIn) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = BentoPrimary.copy(alpha = 0.14f),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable {
                                                    closeSidebarAndRun { onOpenAccount() }
                                                }
                                        ) {
                                            Text(
                                                text = "Manage Account",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = BentoPrimary,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.padding(vertical = 5.dp)
                                            )
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFFFF5252).copy(alpha = 0.12f),
                                            modifier = Modifier
                                                .clickable {
                                                    closeSidebarAndRun { onSignOut() }
                                                }
                                        ) {
                                            Text(
                                                text = "Sign Out",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color(0xFFFF5252),
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    } else {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = BentoPrimary,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    closeSidebarAndRun { onOpenAuth() }
                                                }
                                        ) {
                                            Text(
                                                text = "Sign In / Sync Account",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = BentoOnPrimary,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.padding(vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Library Summary + Quick Rescan Action Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${allSongs.size} Songs • ${allPlaylists.size} Playlists",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = BentoTextSecondary
                            )

                            Surface(
                                onClick = { closeSidebarAndRun { onScanClick() } },
                                shape = RoundedCornerShape(50),
                                color = BentoPrimary.copy(alpha = 0.14f),
                                border = BorderStroke(0.8.dp, BentoPrimary.copy(alpha = 0.35f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Rescan Library",
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = if (scanProgress.shouldShowProgressUi) "Scanning..." else "Rescan",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoPrimary
                                    )
                                }
                            }
                        }

                        Text(
                            text = "QUICK ACCESS",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = BentoTextSubtle,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )

                        // 2x2 Essential Quick Tiles
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SidebarQuickTile(
                                icon = Icons.Default.BarChart,
                                title = "Listening Stats",
                                subtitle = "Insights & Streak",
                                badge = "Stats",
                                onClick = { closeSidebarAndRun { onOpenStatsDetail() } },
                                modifier = Modifier.weight(1f)
                            )
                            SidebarQuickTile(
                                icon = Icons.Default.Equalizer,
                                title = "Equalizer",
                                subtitle = "Audio & Bass FX",
                                badge = "EQ",
                                onClick = { closeSidebarAndRun { onOpenSettings("EQUALIZER") } },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SidebarQuickTile(
                                icon = Icons.Default.Timer,
                                title = "Sleep Timer",
                                subtitle = if (sleepTimerState.isActive) "Active timer" else "Auto-stop playback",
                                badge = sleepBadgeText,
                                isHighlighted = sleepTimerState.isActive,
                                onClick = { closeSidebarAndRun { onOpenSettings("SLEEP_TIMER") } },
                                modifier = Modifier.weight(1f)
                            )
                            SidebarQuickTile(
                                icon = Icons.Default.Favorite,
                                title = "Favorites",
                                subtitle = "Liked collection",
                                badge = "${favoriteSongs.size}",
                                onClick = { closeSidebarAndRun { onOpenFavorites() } },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Featured Cast to TV & Nearby Devices Button with Direct "How to Connect?" Help
                        val isCastingActive = castSessionState.isConnected
                        val castDeviceName = castSessionState.connectedDevice?.name
                        Surface(
                            onClick = { closeSidebarAndRun { onOpenCastSheet(false) } },
                            shape = RoundedCornerShape(15.dp),
                            color = if (isCastingActive) BentoPrimary.copy(alpha = 0.18f) else BentoCardDarkPurple.copy(alpha = 0.72f),
                            border = BorderStroke(
                                1.dp,
                                if (isCastingActive) BentoPrimary.copy(alpha = 0.62f) else BentoPrimary.copy(alpha = 0.30f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .testTag("btn_sidebar_cast")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isCastingActive) BentoPrimary else BentoPrimary.copy(alpha = 0.16f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isCastingActive) Icons.Default.CastConnected else Icons.Default.Cast,
                                        contentDescription = "Cast to TV and nearby devices",
                                        tint = if (isCastingActive) BentoOnPrimary else BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = if (isCastingActive && !castDeviceName.isNullOrBlank()) {
                                                "Casting: $castDeviceName"
                                            } else {
                                                "Cast to TV & Devices"
                                            },
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (isCastingActive) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = BentoPrimary
                                            ) {
                                                Text(
                                                    text = "LIVE",
                                                    fontSize = 8.5.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = BentoOnPrimary,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = if (isCastingActive) {
                                            "Tap to control TV or disconnect"
                                        } else {
                                            "Stream to TV, speaker or nearby device"
                                        },
                                        fontSize = 10.sp,
                                        color = if (isCastingActive) BentoPrimary else BentoTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Surface(
                                    onClick = { closeSidebarAndRun { onOpenCastSheet(true) } },
                                    shape = CircleShape,
                                    color = BentoPrimary.copy(alpha = 0.14f),
                                    border = BorderStroke(0.8.dp, BentoPrimary.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .size(34.dp)
                                        .testTag("btn_sidebar_cast_help")
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                            contentDescription = "How should I connect help",
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))

                        Text(
                            text = "SHORTCUTS & CUSTOMIZATION",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = BentoTextSubtle,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = BentoCardDarkPurple.copy(alpha = 0.52f),
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                SidebarMenuItem(
                                    icon = Icons.Default.History,
                                    label = "Recently Played",
                                    badge = if (recentlyPlayed.isNotEmpty()) "${recentlyPlayed.size}" else null,
                                    onClick = {
                                        closeSidebarAndRun { onOpenRecentlyPlayed() }
                                    }
                                )
                                DottedDivider()
                                SidebarMenuItem(
                                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                                    label = "Previous Queues",
                                    badge = if (previousQueuesCount > 0) "$previousQueuesCount/4" else null,
                                    modifier = Modifier.testTag("btn_sidebar_previous_queues"),
                                    onClick = {
                                        closeSidebarAndRun { onOpenPreviousQueues() }
                                    }
                                )
                                DottedDivider()

                                SidebarMenuItem(
                                    icon = Icons.Default.Palette,
                                    label = "UI & Visual Appearance",
                                    badge = null,
                                    onClick = {
                                        closeSidebarAndRun { onOpenSettings("UI") }
                                    }
                                )
                                DottedDivider()

                                SidebarMenuItem(
                                    icon = Icons.Default.Storage,
                                    label = "Offline Cache & Storage",
                                    badge = null,
                                    onClick = {
                                        closeSidebarAndRun { onOpenSettings("CACHE") }
                                    }
                                )
                            }
                        }
                    }

                    // 3. Pinned Bottom Footer ("All Settings & Preferences" flush at bottom edge of sidebar)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(BentoCardSurface)
                    ) {
                        HorizontalDivider(
                            color = BentoBorder.copy(alpha = 0.55f),
                            thickness = 1.dp
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Surface(
                                onClick = { closeSidebarAndRun { onOpenSettings("ALL") } },
                                shape = RoundedCornerShape(14.dp),
                                color = BentoPrimary.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.38f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = "All Settings & Preferences",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoTextPrimary
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
        val currentLayout = com.example.ui.theme.HomeScreenLayout.fromId(homeScreenLayout)
        when (currentLayout) {
            com.example.ui.theme.HomeScreenLayout.HERO_SPOTLIGHT -> {
                com.example.ui.screens.layouts.HomeScreenHeroSpotlight(
                    allSongs = allSongs,
                    favoriteSongs = favoriteSongs,
                    recentlyPlayed = recentlyPlayed,
                    allPlaylists = allPlaylists,
                    playbackState = playbackState,
                    scanProgress = scanProgress,
                    greeting = greeting,
                    onSongClick = onSongClick,
                    onPlaySongQueue = onPlaySongQueue,
                    onTogglePlayPause = onTogglePlayPause,
                    onQuickShuffle = onQuickShuffle,
                    onFavoriteToggle = onFavoriteToggle,
                    onOpenNowPlaying = onOpenNowPlaying,
                    onOpenDrawer = openSidebar,
                    onOpenSearch = onOpenSearch,
                    onScanClick = onScanClick,
                    onOpenSettings = onOpenSettings,
                    onOpenFavorites = onOpenFavorites,
                    onOpenRecentlyPlayed = onOpenRecentlyPlayed,
                    onOpenStatsDetail = onOpenStatsDetail,
                    onOpenLibrary = onOpenLibrary,
                    onOpenPlaylists = onOpenPlaylists,
                    onSelectPlaylist = onSelectPlaylist,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = onAddToPlaylist,
                    onDeleteSong = onDeleteSong,
                    onEditTags = onEditTags,
                    topArtists = topArtists,
                    topAlbums = topAlbums,
                    speedDialSongs = speedDialSongs,
                    onRefreshSpeedDial = onRefreshSpeedDial,
                    homeSections = homeSections,
                    playbackPositionFlow = playbackPositionFlow,
                    recentlyAdded = recentlyAdded,
                    mostPlayedPlaylists = mostPlayedPlaylists,
                    mostPlayedFilteredSongs = mostPlayedFilteredSongs,
                    selectedMostPlayedFilter = selectedMostPlayedFilter,
                    onSelectMostPlayedFilter = { selectedMostPlayedFilter = it },
                    getDurationPlayedBetween = getDurationPlayedBetween,
                    getTrackCountBetween = getTrackCountBetween,
                    getUniqueTrackCountBetween = getUniqueTrackCountBetween,
                    userAccount = userAccount,
                    effectiveDisplayName = effectiveDisplayName,
                    customAvatarUri = customAvatarUri,
                    onOpenAccount = onOpenAccount,
                    onOpenAuth = onOpenAuth,
                    waveformStyle = waveformStyle,
                    onSeekTo = onSeekTo,
                    onGoToAlbum = onGoToAlbum,
                    onGoToArtist = onGoToArtist,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onOpenPreviousQueues = onOpenPreviousQueues,
                    previousQueuesCount = previousQueuesCount,
                    modifier = modifier
                )
            }
            com.example.ui.theme.HomeScreenLayout.MINIMAL_FEED -> {
                com.example.ui.screens.layouts.HomeScreenMinimalFeed(
                    allSongs = allSongs,
                    favoriteSongs = favoriteSongs,
                    recentlyPlayed = recentlyPlayed,
                    allPlaylists = allPlaylists,
                    playbackState = playbackState,
                    greeting = greeting,
                    onSongClick = onSongClick,
                    onPlaySongQueue = onPlaySongQueue,
                    onTogglePlayPause = onTogglePlayPause,
                    onQuickShuffle = onQuickShuffle,
                    onOpenNowPlaying = onOpenNowPlaying,
                    onOpenDrawer = openSidebar,
                    onOpenSearch = onOpenSearch,
                    onOpenSettings = onOpenSettings,
                    onOpenLibrary = onOpenLibrary,
                    onOpenFavorites = onOpenFavorites,
                    onOpenPlaylists = onOpenPlaylists,
                    onFavoriteToggle = onFavoriteToggle,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = onAddToPlaylist,
                    onDeleteSong = onDeleteSong,
                    onEditTags = onEditTags,
                    speedDialSongs = speedDialSongs,
                    onRefreshSpeedDial = onRefreshSpeedDial,
                    homeSections = homeSections,
                    playbackPositionFlow = playbackPositionFlow,
                    onOpenRecentlyPlayed = onOpenRecentlyPlayed,
                    onOpenStatsDetail = onOpenStatsDetail,
                    onSelectPlaylist = onSelectPlaylist,
                    topArtists = topArtists,
                    topAlbums = topAlbums,
                    recentlyAdded = recentlyAdded,
                    mostPlayedPlaylists = mostPlayedPlaylists,
                    mostPlayedFilteredSongs = mostPlayedFilteredSongs,
                    selectedMostPlayedFilter = selectedMostPlayedFilter,
                    onSelectMostPlayedFilter = { selectedMostPlayedFilter = it },
                    getDurationPlayedBetween = getDurationPlayedBetween,
                    getTrackCountBetween = getTrackCountBetween,
                    getUniqueTrackCountBetween = getUniqueTrackCountBetween,
                    userAccount = userAccount,
                    effectiveDisplayName = effectiveDisplayName,
                    customAvatarUri = customAvatarUri,
                    onOpenAccount = onOpenAccount,
                    onOpenAuth = onOpenAuth,
                    onGoToAlbum = onGoToAlbum,
                    onGoToArtist = onGoToArtist,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onOpenPreviousQueues = onOpenPreviousQueues,
                    previousQueuesCount = previousQueuesCount,
                    modifier = modifier
                )
            }
            com.example.ui.theme.HomeScreenLayout.STUDIO_DASHBOARD -> {
                com.example.ui.screens.layouts.HomeScreenStudioDashboard(
                    allSongs = allSongs,
                    favoriteSongs = favoriteSongs,
                    recentlyPlayed = recentlyPlayed,
                    allPlaylists = allPlaylists,
                    playbackState = playbackState,
                    greeting = greeting,
                    onSongClick = onSongClick,
                    onPlaySongQueue = onPlaySongQueue,
                    onTogglePlayPause = onTogglePlayPause,
                    onQuickShuffle = onQuickShuffle,
                    onOpenNowPlaying = onOpenNowPlaying,
                    onOpenDrawer = openSidebar,
                    onOpenSearch = onOpenSearch,
                    onScanClick = onScanClick,
                    onOpenSettings = onOpenSettings,
                    onOpenLibrary = onOpenLibrary,
                    onOpenFavorites = onOpenFavorites,
                    onOpenPlaylists = onOpenPlaylists,
                    onFavoriteToggle = onFavoriteToggle,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = onAddToPlaylist,
                    onDeleteSong = onDeleteSong,
                    onEditTags = onEditTags,
                    speedDialSongs = speedDialSongs,
                    onRefreshSpeedDial = onRefreshSpeedDial,
                    homeSections = homeSections,
                    playbackPositionFlow = playbackPositionFlow,
                    onOpenRecentlyPlayed = onOpenRecentlyPlayed,
                    onOpenStatsDetail = onOpenStatsDetail,
                    onSelectPlaylist = onSelectPlaylist,
                    topArtists = topArtists,
                    topAlbums = topAlbums,
                    recentlyAdded = recentlyAdded,
                    mostPlayedPlaylists = mostPlayedPlaylists,
                    mostPlayedFilteredSongs = mostPlayedFilteredSongs,
                    selectedMostPlayedFilter = selectedMostPlayedFilter,
                    onSelectMostPlayedFilter = { selectedMostPlayedFilter = it },
                    getDurationPlayedBetween = getDurationPlayedBetween,
                    getTrackCountBetween = getTrackCountBetween,
                    getUniqueTrackCountBetween = getUniqueTrackCountBetween,
                    userAccount = userAccount,
                    effectiveDisplayName = effectiveDisplayName,
                    customAvatarUri = customAvatarUri,
                    onOpenAccount = onOpenAccount,
                    onOpenAuth = onOpenAuth,
                    onGoToAlbum = onGoToAlbum,
                    onGoToArtist = onGoToArtist,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onOpenPreviousQueues = onOpenPreviousQueues,
                    previousQueuesCount = previousQueuesCount,
                    modifier = modifier
                )
            }
            com.example.ui.theme.HomeScreenLayout.BENTO_DYNAMIC -> {
                val adaptiveMetrics = LocalAdaptiveMetrics.current
                val bentoListState = androidx.compose.foundation.lazy.rememberLazyListState()
                Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    state = bentoListState,
                    modifier = Modifier
                        .widthIn(max = adaptiveMetrics.listContentMaxWidth)
                        .fillMaxSize()
                        .padding(horizontal = adaptiveMetrics.horizontalPadding),
                    contentPadding = PaddingValues(top = 16.dp, bottom = adaptiveMetrics.bottomBarClearance),
                    verticalArrangement = Arrangement.spacedBy(adaptiveMetrics.sectionSpacing + 4.dp)
                ) {
                // Header Row with Time-Based Greeting, Sidebar Drawer Toggle, and Top Nav Search Option
                item(key = "home_bento_header", contentType = "home_bento_header") {
                    val isTopLoggedIn = userAccount != null && (!userAccount.email.isNullOrBlank() || !userAccount.displayName.isNullOrBlank()) && !userAccount.isAnonymous
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = openSidebar,
                                shape = CircleShape,
                                color = BentoCardSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Menu,
                                        contentDescription = "Open Sidebar Menu",
                                        tint = BentoTextPrimary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column {
                                Text(
                                    text = if (isTopLoggedIn) "Welcome, $effectiveDisplayName" else greeting,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isTopLoggedIn) (userAccount?.email ?: "OffGrid Music") else "OffGrid Music",
                                    fontSize = 11.5.sp,
                                    color = BentoTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // User Account Avatar Button
                            val topAvatar = customAvatarUri ?: (if (isTopLoggedIn) userAccount?.photoUrl else null)
                            Surface(
                                onClick = {
                                    if (isTopLoggedIn) onOpenAccount() else onOpenAuth()
                                },
                                shape = CircleShape,
                                color = BentoCardSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                if (!topAvatar.isNullOrBlank()) {
                                    coil.compose.AsyncImage(
                                        model = topAvatar,
                                        contentDescription = "User Account",
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                                    )
                                } else {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isTopLoggedIn) Icons.Default.Person else Icons.Default.AccountCircle,
                                            contentDescription = "User Account",
                                            tint = if (isTopLoggedIn) BentoPrimary else BentoTextPrimary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }

                            Surface(
                                onClick = onOpenSearch,
                                shape = CircleShape,
                                color = BentoCardSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search",
                                        tint = BentoTextPrimary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }

                            Surface(
                                onClick = onOpenFavorites,
                                shape = CircleShape,
                                color = BentoCardSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Favorite,
                                        contentDescription = "Favorites",
                                        tint = BentoAccentPinkText,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }

                            Surface(
                                onClick = onScanClick,
                                shape = CircleShape,
                                color = BentoCardSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Rescan Library",
                                        tint = BentoTextPrimary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }

                            Surface(
                                onClick = { onOpenSettings(null) },
                                shape = CircleShape,
                                color = BentoPrimary.copy(alpha = 0.12f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.32f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Settings",
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }
                    }
                }

        item(key = "home_bento_previous_queues_action", contentType = "home_previous_queues_action") {
            BentoCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_bento_previous_queues_btn"),
                borderColor = BentoPrimary.copy(alpha = 0.28f),
                padding = 12.dp,
                onClick = onOpenPreviousQueues
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(BentoPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Previous Queues",
                            tint = BentoPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Previous Queues",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (previousQueuesCount > 0) {
                                "$previousQueuesCount saved queue${if (previousQueuesCount == 1) "" else "s"} • Queues A–D"
                            } else {
                                "Restore, make playlists or export Queues A–D"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = BentoTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (previousQueuesCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = BentoPrimary.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = "$previousQueuesCount/4",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = BentoPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = BentoTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Scanning Banner if active (only shown when user manually triggers scan)
        if (scanProgress.shouldShowProgressUi) {
            item(key = "home_scanning_banner", contentType = "scanning_banner") {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = BentoCardSurface
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = BentoPrimary
                                )
                                Text(
                                    text = "Scanning Music Library...",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BentoPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (scanProgress.isScanning || scanProgress.status == com.example.scanner.ScanStatus.SCANNING) "${scanProgress.validTracksFound} tracks indexed" else "${scanProgress.validTracksFound} tracks found",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = BentoTextSecondary
                            )
                        }
                        Text(
                            text = if (scanProgress.currentFolder.isNotBlank()) "Scanning (${scanProgress.currentFolder})..." else "Scanning...",
                            fontSize = 11.5.sp,
                            color = BentoTextSecondary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = BentoPrimary,
                            trackColor = BentoBorder.copy(alpha = 0.30f)
                        )
                    }
                }
            }
        }

        // Authoritative Dynamic Home Sections
        renderHomeFeedSections(
            homeSections = homeSections,
            speedDialSongs = speedDialSongs,
            continueSong = continueSong,
            playbackState = playbackState,
            playbackPositionFlow = playbackPositionFlow,
            allSongs = allSongs,
            favoriteSongs = favoriteSongs,
            recentlyPlayed = recentlyPlayed,
            recentlyAdded = recentlyAdded,
            topArtists = topArtists,
            topAlbums = topAlbums,
            allPlaylists = allPlaylists,
            mostPlayedPlaylists = mostPlayedPlaylists,
            mostPlayedFilteredSongs = mostPlayedFilteredSongs,
            selectedMostPlayedFilter = selectedMostPlayedFilter,
            onSelectMostPlayedFilter = { selectedMostPlayedFilter = it },
            onPlaySongQueue = onPlaySongQueue,
            onRefreshSpeedDial = onRefreshSpeedDial,
            onSongClick = onSongClick,
            onFavoriteToggle = onFavoriteToggle,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylist = onAddToPlaylist,
            onDeleteSong = onDeleteSong,
            onEditTags = onEditTags,
            onOpenNowPlaying = onOpenNowPlaying,
            onTogglePlayPause = onTogglePlayPause,
            onOpenRecentlyPlayed = onOpenRecentlyPlayed,
            onOpenStatsDetail = onOpenStatsDetail,
            onSelectPlaylist = onSelectPlaylist,
            onOpenFavorites = onOpenFavorites,
            onOpenLibrary = onOpenLibrary,
            onOpenPlaylists = onOpenPlaylists,
            onQuickShuffle = onQuickShuffle,
            getDurationPlayedBetween = getDurationPlayedBetween,
            getTrackCountBetween = getTrackCountBetween,
            getUniqueTrackCountBetween = getUniqueTrackCountBetween,
            onGoToAlbum = onGoToAlbum,
            onGoToArtist = onGoToArtist,
            onOpenAlbum = onOpenAlbum,
            onOpenArtist = onOpenArtist
        )

        // Empty state call to action when no music history is present
        if (allSongs.isEmpty() && !scanProgress.shouldShowProgressUi) {
            item(key = "home_empty_library_cta", contentType = "empty_state") {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = BentoCardSurface
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        Icon(imageVector = Icons.Default.LibraryMusic, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(44.dp))
                        Text("No Music Found", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = BentoTextPrimary)
                        Text(
                            "Scan your device storage or grant audio permissions to import your tracks and albums into the player.",
                            fontSize = 13.sp,
                            color = BentoTextSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = onScanClick,
                            colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan Media Files", color = BentoOnPrimary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else if (recentlyPlayed.isEmpty()) {
            item(key = "home_start_listening_cta", contentType = "empty_state") {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = BentoCardSurface
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Icon(imageVector = Icons.Default.MusicNote, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(36.dp))
                        Text("Start Listening", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = BentoTextPrimary)
                        Text(
                            "Your listening statistics and personalized recommendations will appear here as you play songs.",
                            fontSize = 12.sp,
                            color = BentoTextSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = onOpenLibrary, colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary)) {
                                Text("Open Library", color = BentoOnPrimary)
                            }
                            OutlinedButton(onClick = onQuickShuffle) {
                                Text("Shuffle Library", color = BentoTextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
}
}
}
}

@Composable
private fun StatsPeriodCard(
    period: StatsPeriod,
    getDurationPlayedBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Long>,
    getTrackCountBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Int>,
    getUniqueTrackCountBetween: (Long, Long) -> kotlinx.coroutines.flow.Flow<Int>,
    onClick: () -> Unit = {}
) {
    val pair = remember(period) {
        val todayMidnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        when (period) {
            StatsPeriod.TODAY -> Pair(todayMidnight, Long.MAX_VALUE)
            StatsPeriod.YESTERDAY -> {
                val yestMidnight = Calendar.getInstance().apply {
                    timeInMillis = todayMidnight
                    add(Calendar.DAY_OF_YEAR, -1)
                }.timeInMillis
                Pair(yestMidnight, todayMidnight)
            }
            StatsPeriod.WEEK -> {
                val sevenDaysAgo = Calendar.getInstance().apply {
                    timeInMillis = todayMidnight
                    add(Calendar.DAY_OF_YEAR, -6)
                }.timeInMillis
                Pair(sevenDaysAgo, Long.MAX_VALUE)
            }
            StatsPeriod.MONTH -> {
                val thirtyDaysAgo = Calendar.getInstance().apply {
                    timeInMillis = todayMidnight
                    add(Calendar.DAY_OF_YEAR, -29)
                }.timeInMillis
                Pair(thirtyDaysAgo, Long.MAX_VALUE)
            }
            StatsPeriod.ALL_TIME -> Pair(0L, Long.MAX_VALUE)
        }
    }
    val periodStartMs = pair.first
    val periodEndMs = pair.second

    val durationFlow = remember(periodStartMs, periodEndMs) { getDurationPlayedBetween(periodStartMs, periodEndMs) }
    val trackCountFlow = remember(periodStartMs, periodEndMs) { getTrackCountBetween(periodStartMs, periodEndMs) }
    val uniqueCountFlow = remember(periodStartMs, periodEndMs) { getUniqueTrackCountBetween(periodStartMs, periodEndMs) }

    val durationMs by durationFlow.collectAsStateWithLifecycle(initialValue = -1L)
    val trackCount by trackCountFlow.collectAsStateWithLifecycle(initialValue = -1)
    val uniqueCount by uniqueCountFlow.collectAsStateWithLifecycle(initialValue = -1)

    val formattedTime = remember(durationMs) {
        if (durationMs < 0L) return@remember "…"
        val totalMins = durationMs / 1000 / 60
        val hrs = totalMins / 60
        val mins = totalMins % 60
        if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
    }

    BentoCard(
        modifier = Modifier
            .widthIn(min = 156.dp, max = 204.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() },
        backgroundColor = BentoCardSurface
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = period.label.uppercase(), fontSize = 10.5.sp, color = BentoPrimary, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, maxLines = 1, softWrap = false)
            Text(text = formattedTime, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = BentoTextPrimary, maxLines = 1, softWrap = false)
            Text(
                text = if (trackCount < 0 || uniqueCount < 0) "Loading stats" else "$trackCount plays • $uniqueCount tracks",
                fontSize = 11.sp,
                color = BentoTextSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
