package com.example.ui.screens

import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.PreviousQueueSlot
import com.example.data.local.PreviousQueueSnapshot
import com.example.data.local.PreviousQueueTrack
import com.example.data.model.Playlist
import com.example.data.model.Song
import com.example.scanner.M3uParser
import com.example.service.PlaybackState
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.AlbumArtView
import com.example.ui.components.AlbumDetailSheet
import com.example.ui.components.ArtistDetailSheet
import com.example.ui.components.BentoCard
import com.example.ui.components.FastScrollbar
import com.example.ui.components.RemoveFromPlaylistDialog
import com.example.ui.components.SongActionMenu
import com.example.ui.components.SongItem
import com.example.ui.theme.*
import com.example.util.HapticUtils
import com.example.util.InputLimits
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun buildPreviousQueueM3uContent(
    snapshot: PreviousQueueSnapshot,
    playlistName: String = snapshot.slotLabel
): String {
    val songsToExport = snapshot.availableSongs.ifEmpty { snapshot.allSongs }
    return M3uParser.exportM3u(playlistName, songsToExport)
}

fun formatPreviousQueueDuration(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else -> String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

fun formatPreviousQueueTimestamp(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (capturedAtMs <= 0L) return "Saved recently"
    val diff = (nowMs - capturedAtMs).coerceAtLeast(0L)
    return if (diff < 60_000L) {
        "Just now"
    } else {
        DateUtils.getRelativeTimeSpanString(
            capturedAtMs,
            nowMs,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }
}

fun formatSourceContextLabel(sourceContext: String): String {
    return when (sourceContext.trim().uppercase(Locale.US)) {
        "LIBRARY" -> "Library"
        "PLAYLIST" -> "Playlist"
        "SMART_PLAYLIST" -> "Smart Playlist"
        "FAVORITES" -> "Favorites"
        "RECENTLY_PLAYED" -> "Recently Played"
        "SEARCH" -> "Search"
        "ALBUM" -> "Album"
        "ARTIST" -> "Artist"
        "STATS_DETAIL" -> "Listening Stats"
        "PREVIOUS_QUEUE" -> "Previous Queue"
        else -> "Queue"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviousQueuesScreen(
    previousQueues: List<PreviousQueueSnapshot>,
    allSongs: List<Song> = emptyList(),
    allPlaylists: List<Playlist> = emptyList(),
    playbackState: PlaybackState = PlaybackState(),
    onBackClick: () -> Unit,
    onRestoreQueue: (PreviousQueueSnapshot, Boolean) -> Unit,
    onMakePlaylist: (String, PreviousQueueSnapshot) -> Unit,
    onPlaySongInQueue: (List<Song>, Int) -> Unit = { _, _ -> },
    onPlayNext: (Song) -> Unit = {},
    onAddToQueue: (Song) -> Unit = {},
    onFavoriteToggle: (Song) -> Unit = {},
    onAddSongToPlaylist: (Long, Long) -> Unit = { _, _ -> },
    onCreateNewPlaylist: (String) -> Unit = {},
    onGetPlaylistsContainingSong: suspend (Long) -> List<Playlist> = { emptyList() },
    onRemoveFromPlaylist: (Long, Long) -> Unit = { _, _ -> },
    onEditTags: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    onDeleteSong: (Song) -> Unit = {},
    onDeletePreviousQueue: ((Long) -> Unit)? = null,
    onExportQueueOverride: ((PreviousQueueSnapshot, String) -> Unit)? = null,
    initialExpandedSlots: Set<Int> = setOf(0),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val slotsMap = remember(previousQueues) {
        previousQueues.take(4).mapIndexed { idx, snap ->
            idx to snap.copy(slotIndex = idx)
        }.toMap()
    }

    var expandedSlots by remember { mutableStateOf(initialExpandedSlots) }
    var restorePromptSnapshot by remember { mutableStateOf<PreviousQueueSnapshot?>(null) }
    var makePlaylistSnapshot by remember { mutableStateOf<PreviousQueueSnapshot?>(null) }
    var makePlaylistName by remember { mutableStateOf("") }
    var pendingExportSnapshot by remember { mutableStateOf<PreviousQueueSnapshot?>(null) }
    var selectedSongForMenu by remember { mutableStateOf<Pair<Song, Pair<List<Song>, Int>>?>(null) }
    var songForAddToPlaylist by remember { mutableStateOf<Song?>(null) }
    var songForRemoveFromPlaylist by remember { mutableStateOf<Song?>(null) }
    var selectedAlbumForSheet by remember { mutableStateOf<Pair<String, List<Song>>?>(null) }
    var selectedArtistForSheet by remember { mutableStateOf<Pair<String, List<Song>>?>(null) }

    val currentPlayingSongId = remember(playbackState.currentSong?.id) { playbackState.currentSong?.id }

    val m3uExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri: Uri? ->
        val targetSnapshot = pendingExportSnapshot
        pendingExportSnapshot = null
        if (uri != null && targetSnapshot != null) {
            try {
                val m3uContent = buildPreviousQueueM3uContent(targetSnapshot, targetSnapshot.slotLabel)
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(m3uContent.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                val exportedCount = targetSnapshot.availableCount.takeIf { it > 0 } ?: targetSnapshot.totalCount
                Toast.makeText(
                    context,
                    "Exported ${targetSnapshot.slotLabel} ($exportedCount tracks) as M3U",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Export failed: ${e.localizedMessage ?: "Unknown error"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun launchExportForSnapshot(snapshot: PreviousQueueSnapshot) {
        HapticUtils.performClickHaptic(context)
        if (snapshot.tracks.isEmpty()) {
            Toast.makeText(context, "${snapshot.slotLabel} has no tracks to export", Toast.LENGTH_SHORT).show()
            return
        }
        val m3uContent = buildPreviousQueueM3uContent(snapshot, snapshot.slotLabel)
        if (onExportQueueOverride != null) {
            onExportQueueOverride(snapshot, m3uContent)
            return
        }
        pendingExportSnapshot = snapshot
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        m3uExportLauncher.launch("PreviousQueue_${snapshot.slot.letter}_$timestamp.m3u")
    }

    // Build flat LazyColumn index map so FastScrollbar & quick-jump chips scroll accurately
    val slotLazyStartIndices = remember(slotsMap, expandedSlots) {
        val map = mutableMapOf<Int, Int>()
        var cursor = 0
        if (previousQueues.isNotEmpty()) {
            cursor += 1 // quick jump header
        }
        PreviousQueueSlot.entries.forEach { slot ->
            map[slot.slotIndex] = cursor
            cursor += 1 // slot card header
            val snap = slotsMap[slot.slotIndex]
            if (snap != null && slot.slotIndex in expandedSlots) {
                cursor += snap.tracks.size
            }
        }
        map
    }

    val totalListItems = remember(slotsMap, expandedSlots, previousQueues.isNotEmpty()) {
        var count = if (previousQueues.isNotEmpty()) 1 else 0
        PreviousQueueSlot.entries.forEach { slot ->
            count += 1
            val snap = slotsMap[slot.slotIndex]
            if (snap != null && slot.slotIndex in expandedSlots) {
                count += snap.tracks.size
            }
        }
        count
    }

    val scrollbarLabelProvider: ((Int) -> String?)? = remember(slotLazyStartIndices, previousQueues) {
        if (previousQueues.isEmpty()) null
        else {
            { index: Int ->
                val activeSlot = PreviousQueueSlot.entries.lastOrNull { slot ->
                    val startIdx = slotLazyStartIndices[slot.slotIndex] ?: Int.MAX_VALUE
                    index >= startIdx
                }
                activeSlot?.let { "Queue ${it.letter}" }
            }
        }
    }

    BackHandler {
        onBackClick()
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(BentoScreenBackground)
            .testTag("previous_queues_screen"),
        containerColor = BentoScreenBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Previous Queues",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary
                            )
                            if (previousQueues.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = BentoPrimary.copy(alpha = 0.18f)
                                ) {
                                    Text(
                                        text = "${previousQueues.size}/4",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoPrimary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = "Queue A (newest) to Queue D (oldest) • Local only",
                            fontSize = 12.sp,
                            color = BentoTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            onBackClick()
                        },
                        modifier = Modifier.testTag("previous_queues_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = BentoTextPrimary
                        )
                    }
                },
                actions = {
                    if (previousQueues.isNotEmpty()) {
                        val allPopulatedExpanded = slotsMap.keys.all { it in expandedSlots }
                        TextButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                expandedSlots = if (allPopulatedExpanded) {
                                    emptySet()
                                } else {
                                    slotsMap.keys
                                }
                            },
                            modifier = Modifier.testTag("previous_queues_expand_all_btn")
                        ) {
                            Text(
                                text = if (allPopulatedExpanded) "Collapse All" else "Expand All",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoPrimary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                    titleContentColor = BentoTextPrimary
                )
            )
        }
    ) { paddingValues ->
        val adaptiveMetrics = LocalAdaptiveMetrics.current

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentAlignment = Alignment.TopCenter
        ) {
            if (previousQueues.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp)
                        .testTag("previous_queues_empty_state"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Surface(
                        shape = CircleShape,
                        color = BentoCardDarkPurple,
                        modifier = Modifier.size(92.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = "No Previous Queues Yet",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = BentoTextPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Whenever your active queue is replaced, shuffled, or cleared, up to 4 recent queues (A–D) are saved locally so you can resume anytime.",
                        fontSize = 14.sp,
                        color = BentoTextSecondary,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = adaptiveMetrics.listContentMaxWidth)
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("previous_queues_list"),
                        contentPadding = PaddingValues(
                            start = adaptiveMetrics.horizontalPadding,
                            end = adaptiveMetrics.horizontalPadding + 12.dp,
                            top = 8.dp,
                            bottom = adaptiveMetrics.bottomBarClearance
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item(key = "pq_slot_jump_row", contentType = "slot_jump_row") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp)
                            ) {
                                items(PreviousQueueSlot.entries, key = { it.name }) { slot ->
                                    val snap = slotsMap[slot.slotIndex]
                                    val isPopulated = snap != null
                                    val isExpanded = slot.slotIndex in expandedSlots
                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            if (isPopulated) {
                                                expandedSlots = expandedSlots + slot.slotIndex
                                                val targetIdx = slotLazyStartIndices[slot.slotIndex] ?: 0
                                                coroutineScope.launch {
                                                    listState.animateScrollToItem(targetIdx)
                                                }
                                            }
                                        },
                                        enabled = isPopulated,
                                        shape = RoundedCornerShape(14.dp),
                                        color = when {
                                            !isPopulated -> BentoCardSurface.copy(alpha = 0.5f)
                                            isExpanded -> BentoPrimary
                                            else -> BentoCardSurface
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (isPopulated) BentoPrimary.copy(alpha = 0.45f) else BentoBorder.copy(alpha = 0.25f)
                                        ),
                                        modifier = Modifier.testTag("slot_jump_chip_${slot.letter}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = slot.displayName,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = when {
                                                    !isPopulated -> BentoTextSubtle
                                                    isExpanded -> BentoOnPrimary
                                                    else -> BentoTextPrimary
                                                }
                                            )
                                            if (snap != null) {
                                                Text(
                                                    text = "${snap.totalCount}",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isExpanded) BentoOnPrimary.copy(alpha = 0.85f) else BentoPrimary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        PreviousQueueSlot.entries.forEach { slot ->
                            val snapshot = slotsMap[slot.slotIndex]
                            if (snapshot == null) {
                                item(key = "pq_empty_slot_${slot.letter}", contentType = "empty_slot") {
                                    EmptyPreviousQueueSlotCard(slot = slot)
                                }
                            } else {
                                val isExpanded = slot.slotIndex in expandedSlots
                                item(key = "pq_header_${snapshot.id}_${slot.letter}", contentType = "queue_header") {
                                    PreviousQueueSlotHeaderCard(
                                        snapshot = snapshot,
                                        isExpanded = isExpanded,
                                        onToggleExpand = {
                                            HapticUtils.performClickHaptic(context)
                                            expandedSlots = if (isExpanded) {
                                                expandedSlots - slot.slotIndex
                                            } else {
                                                expandedSlots + slot.slotIndex
                                            }
                                        },
                                        onRestoreClick = {
                                            HapticUtils.performClickHaptic(context)
                                            restorePromptSnapshot = snapshot
                                        },
                                        onMakePlaylistClick = {
                                            HapticUtils.performClickHaptic(context)
                                            val shortStamp = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(snapshot.capturedAtMs))
                                            makePlaylistName = InputLimits.clampSingleLine(
                                                "${snapshot.slotLabel} • $shortStamp",
                                                InputLimits.MAX_PLAYLIST_NAME_LENGTH
                                            )
                                            makePlaylistSnapshot = snapshot
                                        },
                                        onExportClick = {
                                            launchExportForSnapshot(snapshot)
                                        },
                                        onDeleteClick = if (onDeletePreviousQueue != null) {
                                            {
                                                HapticUtils.performClickHaptic(context)
                                                onDeletePreviousQueue(snapshot.id)
                                            }
                                        } else null
                                    )
                                }

                                if (isExpanded) {
                                    val availableSongs = snapshot.availableSongs
                                    // Precompute original-position -> index-in-availableSongs so clicking a duplicate plays the exact occurrence
                                    val origPosToAvailableIndex = HashMap<Int, Int>(snapshot.tracks.size)
                                    var availCursor = 0
                                    snapshot.tracks.forEachIndexed { pos, tr ->
                                        if (tr.isAvailable) {
                                            origPosToAvailableIndex[pos] = availCursor++
                                        }
                                    }

                                    itemsIndexed(
                                        items = snapshot.tracks,
                                        key = { pos, track -> "pq_${snapshot.id}_pos_${pos}_${track.song.id}" },
                                        contentType = { _, _ -> "previous_queue_song" }
                                    ) { pos, track ->
                                        val isLastListened = pos == snapshot.lastQueueIndex
                                        val availIndex = origPosToAvailableIndex[pos] ?: 0
                                        PreviousQueueSongRow(
                                            track = track,
                                            positionIndex = pos,
                                            isLastListened = isLastListened,
                                            lastPositionMs = snapshot.lastPositionMs,
                                            isCurrentlyPlaying = track.isAvailable && currentPlayingSongId == track.song.id,
                                            onClick = {
                                                if (!track.isAvailable) {
                                                    Toast.makeText(
                                                        context,
                                                        "This audio file is no longer available on your device",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                } else if (availableSongs.isNotEmpty()) {
                                                    onPlaySongInQueue(availableSongs, availIndex.coerceIn(availableSongs.indices))
                                                }
                                            },
                                            onFavoriteToggle = {
                                                if (track.isAvailable) {
                                                    onFavoriteToggle(track.song)
                                                } else {
                                                    Toast.makeText(context, "Track unavailable", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onMoreClick = {
                                                if (track.isAvailable) {
                                                    selectedSongForMenu = track.song to (availableSongs to availIndex.coerceIn(0, (availableSongs.size - 1).coerceAtLeast(0)))
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        "File unavailable — cannot open playback actions",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    FastScrollbar(
                        listState = listState,
                        totalItems = totalListItems,
                        itemIndexToLabel = scrollbarLabelProvider,
                        minItemsToShow = 4,
                        bottomPadding = adaptiveMetrics.bottomBarClearance,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }
        }
    }

    // Restore Queue Dialog ('Resume' vs 'Start from Beginning')
    restorePromptSnapshot?.let { targetSnapshot ->
        val availableCount = targetSnapshot.availableCount
        val unavailableCount = targetSnapshot.unavailableCount
        val lastTrack = targetSnapshot.lastListenedTrack
        val firstAvailable = targetSnapshot.availableTracks.firstOrNull()

        AlertDialog(
            onDismissRequest = { restorePromptSnapshot = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.STANDARD),
            containerColor = BentoCardSurface,
            shape = RoundedCornerShape(LocalAdaptiveMetrics.current.dialogCornerRadius),
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(BentoPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Restore,
                            contentDescription = null,
                            tint = BentoPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Restore ${targetSnapshot.slotLabel}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary
                        )
                        Text(
                            text = "$availableCount available track${if (availableCount == 1) "" else "s"}" +
                                if (unavailableCount > 0) " • $unavailableCount unavailable skipped" else "",
                            fontSize = 12.sp,
                            color = BentoTextSecondary
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Choose how to restore this queue:",
                        fontSize = 13.5.sp,
                        color = BentoTextSecondary
                    )

                    // Option 1: Resume from last-listened track + position (retaining full queue)
                    Surface(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            restorePromptSnapshot = null
                            onRestoreQueue(targetSnapshot, true)
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = BentoPrimary.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("restore_queue_resume_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Resume",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary
                                )
                                val resumeDesc = if (lastTrack != null && lastTrack.isAvailable) {
                                    "Continue #${targetSnapshot.lastQueueIndex + 1} ${lastTrack.song.displayTitle} at ${formatPreviousQueueDuration(targetSnapshot.lastPositionMs)} (keeps full queue)"
                                } else {
                                    "Continue from next available track while keeping the full queue"
                                }
                                Text(
                                    text = resumeDesc,
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Option 2: Start from Beginning (index 0)
                    Surface(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            restorePromptSnapshot = null
                            onRestoreQueue(targetSnapshot, false)
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = BentoCardDarkPurple.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("restore_queue_beginning_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Replay,
                                contentDescription = null,
                                tint = BentoTextPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Start from Beginning",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary
                                )
                                val startDesc = if (firstAvailable != null) {
                                    "Play from track #1 (${firstAvailable.song.displayTitle}) at 0:00"
                                } else {
                                    "Play from the first track at 0:00"
                                }
                                Text(
                                    text = startDesc,
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { restorePromptSnapshot = null },
                    modifier = Modifier.testTag("restore_queue_cancel_btn")
                ) {
                    Text("Cancel", color = BentoTextSecondary)
                }
            }
        )
    }

    // Make Playlist Dialog
    makePlaylistSnapshot?.let { targetSnapshot ->
        val trimmed = makePlaylistName.trim()
        val isDuplicate = trimmed.isNotEmpty() && allPlaylists.any { it.name.trim().equals(trimmed, ignoreCase = true) }
        val charCount = InputLimits.codePointLength(makePlaylistName)

        AlertDialog(
            onDismissRequest = { makePlaylistSnapshot = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
            containerColor = BentoCardSurface,
            shape = RoundedCornerShape(LocalAdaptiveMetrics.current.dialogCornerRadius),
            title = {
                Text(
                    text = "Make Playlist from ${targetSnapshot.slotLabel}",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Save ${targetSnapshot.availableCount} available track${if (targetSnapshot.availableCount == 1) "" else "s"} in queue order as a new playlist.",
                        fontSize = 13.sp,
                        color = BentoTextSecondary
                    )
                    OutlinedTextField(
                        value = makePlaylistName,
                        onValueChange = {
                            makePlaylistName = InputLimits.clampSingleLine(it, InputLimits.MAX_PLAYLIST_NAME_LENGTH)
                        },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        isError = isDuplicate,
                        supportingText = {
                            Text(
                                text = if (isDuplicate) "Playlist name already exists"
                                else "$charCount/${InputLimits.MAX_PLAYLIST_NAME_LENGTH}",
                                fontSize = 11.sp,
                                color = if (isDuplicate) BentoAccentPinkText else BentoTextSecondary
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = BentoTextPrimary,
                            unfocusedTextColor = BentoTextPrimary,
                            focusedBorderColor = BentoPrimary,
                            unfocusedBorderColor = BentoBorder,
                            focusedLabelColor = BentoPrimary,
                            unfocusedLabelColor = BentoTextSecondary
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("make_playlist_name_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val finalName = InputLimits.clampSingleLine(
                            makePlaylistName.trim(),
                            InputLimits.MAX_PLAYLIST_NAME_LENGTH
                        )
                        if (finalName.isNotBlank() && !isDuplicate) {
                            HapticUtils.performClickHaptic(context)
                            makePlaylistSnapshot = null
                            onMakePlaylist(finalName, targetSnapshot)
                        }
                    },
                    enabled = trimmed.isNotBlank() && !isDuplicate && targetSnapshot.availableCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BentoPrimary,
                        contentColor = BentoOnPrimary
                    ),
                    modifier = Modifier.testTag("make_playlist_confirm_btn")
                ) {
                    Text("Create Playlist", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { makePlaylistSnapshot = null }) {
                    Text("Cancel", color = BentoTextSecondary)
                }
            }
        )
    }

    // Library-style Song Action Menu
    selectedSongForMenu?.let { (menuSong, queueContext) ->
        val (queueSongs, queueIdx) = queueContext
        SongActionMenu(
            expanded = true,
            song = menuSong,
            isInPlaylist = false,
            onDismissRequest = { selectedSongForMenu = null },
            onPlayNow = {
                if (queueSongs.isNotEmpty()) {
                    onPlaySongInQueue(queueSongs, queueIdx.coerceIn(queueSongs.indices))
                }
            },
            onPlayNext = { onPlayNext(menuSong) },
            onAddToQueue = { onAddToQueue(menuSong) },
            onAddToPlaylist = { songForAddToPlaylist = menuSong },
            onOpenRemoveFromPlaylist = { songForRemoveFromPlaylist = menuSong },
            onFavoriteToggle = { onFavoriteToggle(menuSong) },
            onEditTags = if (onEditTags != null) {
                { onEditTags(menuSong) }
            } else null,
            onGoToAlbum = {
                if (onGoToAlbum != null) {
                    onGoToAlbum(menuSong)
                } else {
                    val alb = menuSong.displayAlbum.ifBlank { "Unknown Album" }
                    val albSongs = allSongs.filter { it.displayAlbum.equals(alb, ignoreCase = true) }.ifEmpty { listOf(menuSong) }
                    selectedAlbumForSheet = alb to albSongs
                }
            },
            onGoToArtist = {
                if (onGoToArtist != null) {
                    onGoToArtist(menuSong)
                } else {
                    val art = com.example.util.ArtistUtils.primaryArtist(menuSong.displayArtist)
                    val artSongs = allSongs.filter { com.example.util.ArtistUtils.songMatchesArtist(it.displayArtist, art) }.ifEmpty { listOf(menuSong) }
                    selectedArtistForSheet = art to artSongs
                }
            },
            onDeleteSong = { onDeleteSong(menuSong) }
        )
    }

    songForAddToPlaylist?.let { targetSong ->
        AddToPlaylistDialog(
            song = targetSong,
            playlists = allPlaylists,
            onSelectPlaylist = { targetPlaylist ->
                onAddSongToPlaylist(targetPlaylist.id, targetSong.id)
            },
            onCreateNewPlaylist = { newName ->
                onCreateNewPlaylist(newName)
            },
            onDismiss = { songForAddToPlaylist = null }
        )
    }

    songForRemoveFromPlaylist?.let { targetSong ->
        RemoveFromPlaylistDialog(
            song = targetSong,
            onGetPlaylistsContainingSong = onGetPlaylistsContainingSong,
            onRemoveFromPlaylist = onRemoveFromPlaylist,
            onDismiss = { songForRemoveFromPlaylist = null }
        )
    }

    selectedAlbumForSheet?.let { (albumName, songs) ->
        AlbumDetailSheet(
            albumName = albumName,
            artistName = songs.firstOrNull()?.displayArtist ?: "Unknown Artist",
            albumSongs = songs,
            playbackState = playbackState,
            onDismiss = { selectedAlbumForSheet = null },
            onPlayAll = { song, queue ->
                onPlaySongInQueue(queue, queue.indexOf(song).coerceAtLeast(0))
                selectedAlbumForSheet = null
            },
            onPlayOrdered = { queue ->
                onPlaySongInQueue(queue, 0)
                selectedAlbumForSheet = null
            },
            onShufflePlay = { queue ->
                onPlaySongInQueue(queue.shuffled(), 0)
                selectedAlbumForSheet = null
            },
            onFavoriteToggle = onFavoriteToggle,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylist = { songForAddToPlaylist = it },
            onOpenRemoveFromPlaylist = { songForRemoveFromPlaylist = it },
            onDeleteSong = onDeleteSong,
            onEditTags = onEditTags
        )
    }

    selectedArtistForSheet?.let { (artistName, songs) ->
        ArtistDetailSheet(
            artistName = artistName,
            artistSongs = songs,
            playbackState = playbackState,
            onDismiss = { selectedArtistForSheet = null },
            onPlayAll = { song, queue ->
                onPlaySongInQueue(queue, queue.indexOf(song).coerceAtLeast(0))
                selectedArtistForSheet = null
            },
            onPlayOrdered = { queue ->
                onPlaySongInQueue(queue, 0)
                selectedArtistForSheet = null
            },
            onShufflePlay = { queue ->
                onPlaySongInQueue(queue.shuffled(), 0)
                selectedArtistForSheet = null
            },
            onFavoriteToggle = onFavoriteToggle,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylist = { songForAddToPlaylist = it },
            onOpenRemoveFromPlaylist = { songForRemoveFromPlaylist = it },
            onDeleteSong = onDeleteSong,
            onEditTags = onEditTags
        )
    }
}

@Composable
private fun EmptyPreviousQueueSlotCard(slot: PreviousQueueSlot) {
    BentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("previous_queue_empty_card_${slot.letter}"),
        backgroundColor = BentoCardSurface.copy(alpha = 0.55f),
        borderColor = BentoBorder.copy(alpha = 0.22f),
        padding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = BentoCardDarkPurple.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = slot.displayName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = BentoTextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = "Empty slot",
                    fontSize = 13.sp,
                    color = BentoTextSubtle
                )
            }
            Text(
                text = "Auto-saved on queue change",
                fontSize = 11.sp,
                color = BentoTextSubtle
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviousQueueSlotHeaderCard(
    snapshot: PreviousQueueSnapshot,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onRestoreClick: () -> Unit,
    onMakePlaylistClick: () -> Unit,
    onExportClick: () -> Unit,
    onDeleteClick: (() -> Unit)? = null
) {
    val slot = snapshot.slot
    val lastTrack = snapshot.lastListenedTrack
    val relativeTime = remember(snapshot.capturedAtMs) {
        formatPreviousQueueTimestamp(snapshot.capturedAtMs)
    }
    val totalDurationFormatted = remember(snapshot.totalDurationMs) {
        formatPreviousQueueDuration(snapshot.totalDurationMs)
    }

    BentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag("previous_queue_card_${slot.letter}"),
        backgroundColor = BentoCardSurface,
        borderColor = if (slot == PreviousQueueSlot.A) {
            BentoPrimary.copy(alpha = 0.55f)
        } else {
            BentoCardBorder.copy(alpha = 0.36f)
        },
        padding = 14.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Header Row: Slot badge + timing/source info + optional delete + expand toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (slot == PreviousQueueSlot.A) BentoPrimary else BentoPrimary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = slot.displayName,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (slot == PreviousQueueSlot.A) BentoOnPrimary else BentoPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }

                    if (slot == PreviousQueueSlot.A) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = BentoPrimary.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "Newest",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoPrimary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    } else if (slot == PreviousQueueSlot.D) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = BentoCardDarkPurple
                        ) {
                            Text(
                                text = "Oldest",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoTextSecondary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Text(
                        text = "${formatSourceContextLabel(snapshot.sourceContext)} • $relativeTime",
                        fontSize = 11.5.sp,
                        color = BentoTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onDeleteClick != null) {
                        IconButton(
                            onClick = onDeleteClick,
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("delete_queue_btn_${slot.letter}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Remove ${slot.displayName}",
                                tint = BentoTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier
                            .size(32.dp)
                            .testTag("toggle_queue_tracks_${slot.letter}")
                    ) {
                        Icon(
                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (isExpanded) "Collapse ${slot.displayName}" else "Expand ${slot.displayName}",
                            tint = BentoTextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Track count + total duration + unavailable pill
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "${snapshot.totalCount} ${if (snapshot.totalCount == 1) "track" else "tracks"} • $totalDurationFormatted",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = BentoTextPrimary
                )
                if (snapshot.unavailableCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = BentoAccentPinkText.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "${snapshot.unavailableCount} unavailable",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoAccentPinkText,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Last-listened track + position preview
            if (lastTrack != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BentoCardDarkPurple.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.3f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpand() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(8.dp))
                        ) {
                            AlbumArtView(
                                song = lastTrack.song,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 8
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Last listened • #${snapshot.lastQueueIndex + 1} at ${formatPreviousQueueDuration(snapshot.lastPositionMs)}",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (lastTrack.isAvailable) BentoPrimary else BentoAccentPinkText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${lastTrack.song.displayTitle} — ${lastTrack.song.displayArtist}",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (isExpanded) "Hide" else "View tracks",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoPrimary
                        )
                    }
                }
            }

            // Queue-level Actions Row: Restore Queue, Make Playlist, Export Queue
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onRestoreClick,
                    enabled = snapshot.availableCount > 0,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BentoPrimary,
                        contentColor = BentoOnPrimary
                    ),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("restore_queue_btn_${slot.letter}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Restore Queue",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                OutlinedButton(
                    onClick = onMakePlaylistClick,
                    enabled = snapshot.availableCount > 0,
                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = BentoTextPrimary
                    ),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("make_playlist_btn_${slot.letter}")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = null,
                        tint = BentoPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Make Playlist",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                OutlinedButton(
                    onClick = onExportClick,
                    enabled = snapshot.tracks.isNotEmpty(),
                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = BentoTextPrimary
                    ),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("export_queue_btn_${slot.letter}")
                ) {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = null,
                        tint = BentoTextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Export Queue",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviousQueueSongRow(
    track: PreviousQueueTrack,
    positionIndex: Int,
    isLastListened: Boolean,
    lastPositionMs: Long,
    isCurrentlyPlaying: Boolean,
    onClick: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onMoreClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (track.isAvailable) 1f else 0.55f)
            .testTag("previous_queue_track_row_${positionIndex}_${track.song.id}")
    ) {
        if (isLastListened || !track.isAvailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "#${positionIndex + 1}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoTextSubtle
                )
                if (isLastListened) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = BentoPrimary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Last listened • ${formatPreviousQueueDuration(lastPositionMs)}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoPrimary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
                if (!track.isAvailable) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = BentoAccentPinkText.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "File unavailable",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoAccentPinkText,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }
        SongItem(
            song = track.song,
            isPlaying = isCurrentlyPlaying,
            onClick = onClick,
            onFavoriteToggle = onFavoriteToggle,
            onMoreClick = onMoreClick
        )
    }
}
