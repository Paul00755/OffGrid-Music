package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.data.model.SmartPlaylist
import com.example.data.model.Song
import com.example.scanner.M3uParser
import com.example.service.PlaybackState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.AnimatedFavoriteIcon
import com.example.ui.components.AutoScrollDirection
import com.example.ui.components.BentoCard
import com.example.ui.components.FastScrollbar
import com.example.ui.components.SmartPlaylistCover
import com.example.ui.components.SmartPlaylistCriteriaDialog
import com.example.ui.components.SongActionMenu
import com.example.ui.components.rememberReorderableLazyListState
import com.example.ui.components.reorderableDragHandle
import com.example.ui.theme.*
import com.example.util.HapticUtils
import com.example.util.InputLimits
import java.util.Locale

private data class SmartPlaylistTrackEntry(
    val song: Song,
    val stableKey: String
)

private fun buildSmartTrackEntries(songs: List<Song>, smartPlaylistId: Long): List<SmartPlaylistTrackEntry> {
    val occurrenceMap = HashMap<Long, Int>(songs.size)
    return songs.map { song ->
        val count = occurrenceMap.getOrDefault(song.id, 0)
        occurrenceMap[song.id] = count + 1
        SmartPlaylistTrackEntry(
            song = song,
            stableKey = "sp_${smartPlaylistId}_${song.id}_$count"
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartPlaylistDetailScreen(
    smartPlaylist: SmartPlaylist,
    allSongs: List<Song>,
    playbackState: PlaybackState,
    existingNames: Set<String> = emptySet(),
    onBackClick: () -> Unit,
    onSongClick: (Song, List<Song>) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onPlayAll: ((List<Song>) -> Unit)? = null,
    onDeleteSmartPlaylist: (Long) -> Unit,
    onUpdateSmartPlaylist: ((SmartPlaylist, SmartPlaylist) -> Unit)? = null,
    onRenameSmartPlaylist: ((SmartPlaylist, String) -> Unit)? = null,
    onUpdateSmartPlaylistArtwork: ((SmartPlaylist, String?) -> Unit)? = null,
    onReorderSongs: ((SmartPlaylist, List<Song>) -> Unit)? = null,
    onResetCustomOrder: ((SmartPlaylist) -> Unit)? = null,
    onFavoriteToggle: (Song) -> Unit = {},
    onPlayNext: (Song) -> Unit = {},
    onAddToQueue: (Song) -> Unit = {},
    onAddToPlaylist: (Song) -> Unit = {},
    onDeleteSong: (Song) -> Unit = {},
    onEditTags: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    onPlayPlaylistNext: ((List<Song>) -> Unit)? = null,
    onAddPlaylistToQueue: ((List<Song>) -> Unit)? = null,
    onScreenEntered: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(Unit) {
        onScreenEntered?.invoke()
    }
    val context = LocalContext.current
    val filteredSongs = remember(smartPlaylist, allSongs) {
        smartPlaylist.filterSongs(allSongs)
    }

    var showOptionsMenu by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showEditRulesDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(smartPlaylist.name) { mutableStateOf(smartPlaylist.name) }
    var selectedSongForMenu by remember { mutableStateOf<Song?>(null) }

    // Same dynamic sort controls as normal PlaylistDetailScreen
    var selectedSortOrder by remember(smartPlaylist.id) { mutableStateOf(PlaylistSortOrder.CUSTOM) }
    var isAscending by remember(smartPlaylist.id) { mutableStateOf(true) }
    var isSearchVisible by remember(smartPlaylist.id) { mutableStateOf(false) }
    var searchQuery by remember(smartPlaylist.id) { mutableStateOf("") }
    val isSearchFiltering = searchQuery.isNotBlank()

    var lastCommittedOrderIds by remember(smartPlaylist.id) { mutableStateOf<List<Long>?>(null) }
    var hasDirtyCustomOrder by remember(smartPlaylist.id) { mutableStateOf(false) }

    val localEntries = remember(smartPlaylist.id) {
        mutableStateListOf<SmartPlaylistTrackEntry>().apply {
            addAll(buildSmartTrackEntries(filteredSongs, smartPlaylist.id))
        }
    }

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val itemHeightPx = with(density) { 66.dp.toPx() }
    val currentSmartPlaylist by rememberUpdatedState(smartPlaylist)
    val currentOnReorderSongs by rememberUpdatedState(onReorderSongs)

    // Header items inside LazyColumn: Top bar (1) + Hero card (1) + Sort/Reorder bar (1 when songs non-empty)
    val headerItemCount = if (localEntries.isNotEmpty()) 3 else 2

    val reorderableState = rememberReorderableLazyListState(
        listState = listState,
        itemHeightPx = itemHeightPx,
        headerItemCount = headerItemCount,
        onMove = { from, to ->
            if (selectedSortOrder == PlaylistSortOrder.CUSTOM &&
                from != to && from in localEntries.indices && to in localEntries.indices
            ) {
                try {
                    Snapshot.withMutableSnapshot {
                        if (kotlin.math.abs(from - to) == 1) {
                            val tmp = localEntries[from]
                            localEntries[from] = localEntries[to]
                            localEntries[to] = tmp
                        } else {
                            val moved = localEntries.removeAt(from)
                            val safeTo = to.coerceIn(0, localEntries.size)
                            localEntries.add(safeTo, moved)
                        }
                    }
                    hasDirtyCustomOrder = true
                    HapticUtils.performTickHaptic(context)
                } catch (e: Exception) {
                    android.util.Log.e("SmartPlaylistDetail", "Error swapping track $from -> $to", e)
                }
            }
        },
        onDragEnd = { _, _ ->
            if (selectedSortOrder == PlaylistSortOrder.CUSTOM) {
                try {
                    val orderedSongs = localEntries.map { it.song }
                    lastCommittedOrderIds = orderedSongs.map { it.id }
                    hasDirtyCustomOrder = false
                    currentOnReorderSongs?.invoke(currentSmartPlaylist, orderedSongs)
                } catch (e: Exception) {
                    android.util.Log.e("SmartPlaylistDetail", "Error persisting smart playlist reorder", e)
                }
            }
        }
    )

    // Sync filteredSongs -> localEntries whenever not actively dragging/settling
    LaunchedEffect(filteredSongs, reorderableState.isDragging, reorderableState.isSettling) {
        if (!reorderableState.isDragging && !reorderableState.isSettling) {
            val incomingIds = filteredSongs.map { it.id }
            val currentLocalIds = localEntries.map { it.song.id }
            val committed = lastCommittedOrderIds

            if (committed != null) {
                if (incomingIds == committed) {
                    lastCommittedOrderIds = null
                } else if (incomingIds.size == currentLocalIds.size && incomingIds.toSet() == currentLocalIds.toSet()) {
                    val songById = filteredSongs.associateBy { it.id }
                    for (i in localEntries.indices) {
                        val existing = localEntries[i]
                        val updated = songById[existing.song.id]
                        if (updated != null && updated != existing.song) {
                            localEntries[i] = existing.copy(song = updated)
                        }
                    }
                    return@LaunchedEffect
                } else {
                    lastCommittedOrderIds = null
                }
            }

            if (currentLocalIds != incomingIds) {
                localEntries.clear()
                localEntries.addAll(buildSmartTrackEntries(filteredSongs, smartPlaylist.id))
            } else {
                val songById = filteredSongs.associateBy { it.id }
                for (i in localEntries.indices) {
                    val existing = localEntries[i]
                    val updated = songById[existing.song.id]
                    if (updated != null && updated != existing.song) {
                        localEntries[i] = existing.copy(song = updated)
                    }
                }
            }
        }
    }

    val displayEntries by remember(selectedSortOrder, isAscending, searchQuery) {
        derivedStateOf {
            val snapshot = localEntries.toList()
            val q = searchQuery.trim()
            val queried = if (q.isEmpty()) {
                snapshot
            } else {
                snapshot.filter { entry ->
                    entry.song.displayTitle.contains(q, ignoreCase = true) ||
                        entry.song.displayArtist.contains(q, ignoreCase = true) ||
                        entry.song.displayAlbum.contains(q, ignoreCase = true)
                }
            }
            val sorted = when (selectedSortOrder) {
                PlaylistSortOrder.CUSTOM -> queried
                PlaylistSortOrder.LATEST -> queried.sortedByDescending { SmartPlaylist.normalizeEpochMillis(it.song.dateAdded) }
                PlaylistSortOrder.TITLE -> queried.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.song.displayTitle })
                PlaylistSortOrder.ARTIST -> queried.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.song.displayArtist })
                PlaylistSortOrder.ALBUM -> queried.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.song.displayAlbum })
                PlaylistSortOrder.DURATION -> queried.sortedBy { it.song.durationMs }
            }
            if (!isAscending && selectedSortOrder != PlaylistSortOrder.CUSTOM) {
                sorted.reversed()
            } else {
                sorted
            }
        }
    }

    val displayedSongs by remember {
        derivedStateOf { displayEntries.map { it.song } }
    }

    // Flush any pending reorder on exit
    DisposableEffect(smartPlaylist.id) {
        onDispose {
            if (hasDirtyCustomOrder && localEntries.isNotEmpty()) {
                currentOnReorderSongs?.invoke(currentSmartPlaylist, localEntries.map { it.song })
            }
        }
    }

    BackHandler {
        if (hasDirtyCustomOrder && localEntries.isNotEmpty()) {
            currentOnReorderSongs?.invoke(currentSmartPlaylist, localEntries.map { it.song })
            hasDirtyCustomOrder = false
        }
        onBackClick()
    }

    // Preload artwork window ahead of scroll viewport for fast scrubbing
    LaunchedEffect(smartPlaylist.id, filteredSongs.size, selectedSortOrder) {
        if (filteredSongs.isNotEmpty()) {
            snapshotFlow { (listState.firstVisibleItemIndex - 3).coerceAtLeast(0) }
                .collect { firstIdx ->
                    val currentList = displayedSongs
                    if (currentList.isNotEmpty()) {
                        com.example.ui.components.ArtworkResolutionCache.preloadWindow(
                            context = context,
                            songs = currentList,
                            firstVisibleIndex = firstIdx,
                            windowAhead = 28,
                            windowBehind = 10
                        )
                    }
                }
        }
    }

    val fastScrollAlphabetProvider: ((Int) -> String?)? = remember(selectedSortOrder, displayedSongs) {
        when (selectedSortOrder) {
            PlaylistSortOrder.TITLE -> {
                { idx: Int ->
                    val songIdx = idx - headerItemCount
                    if (songIdx >= 0) displayedSongs.getOrNull(songIdx)?.displayTitle?.trim()?.firstOrNull()?.uppercaseChar()?.toString() else null
                }
            }
            PlaylistSortOrder.ARTIST -> {
                { idx: Int ->
                    val songIdx = idx - headerItemCount
                    if (songIdx >= 0) displayedSongs.getOrNull(songIdx)?.displayArtist?.trim()?.firstOrNull()?.uppercaseChar()?.toString() else null
                }
            }
            PlaylistSortOrder.ALBUM -> {
                { idx: Int ->
                    val songIdx = idx - headerItemCount
                    if (songIdx >= 0) displayedSongs.getOrNull(songIdx)?.displayAlbum?.trim()?.firstOrNull()?.uppercaseChar()?.toString() else null
                }
            }
            else -> null
        }
    }

    val m3uExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val exportSongs = displayedSongs.ifEmpty { localEntries.map { it.song } }
                val m3uContent = M3uParser.exportM3u(smartPlaylist.name, exportSongs)
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(m3uContent.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                Toast.makeText(
                    context,
                    "Exported ${smartPlaylist.name} (${exportSongs.size} tracks)",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Export failed: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val artworkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null && onUpdateSmartPlaylistArtwork != null) {
            onUpdateSmartPlaylistArtwork(smartPlaylist, uri.toString())
            Toast.makeText(context, "Updated smart playlist cover", Toast.LENGTH_SHORT).show()
        }
    }

    if (showEditRulesDialog && onUpdateSmartPlaylist != null) {
        SmartPlaylistCriteriaDialog(
            allSongs = allSongs,
            initialSmartPlaylist = smartPlaylist,
            existingNames = existingNames,
            onDismiss = { showEditRulesDialog = false },
            onCreateSmartPlaylist = { updated ->
                lastCommittedOrderIds = null
                onUpdateSmartPlaylist(smartPlaylist, updated)
                showEditRulesDialog = false
            }
        )
    }

    if (showRenameDialog) {
        val trimmedRename = renameText.trim()
        val isDuplicateRename = trimmedRename.isNotEmpty() &&
            !trimmedRename.equals(smartPlaylist.name.trim(), ignoreCase = true) &&
            existingNames.any { it.trim().equals(trimmedRename, ignoreCase = true) }
        val renameCount = InputLimits.codePointLength(renameText)
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
            containerColor = BentoCardSurface,
            shape = RoundedCornerShape(16.dp),
            title = { Text("Rename Smart Playlist", color = BentoTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = {
                        renameText = InputLimits.clampSingleLine(it, InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH)
                    },
                    label = { Text("Playlist Name", color = BentoTextSecondary) },
                    isError = isDuplicateRename,
                    supportingText = {
                        Text(
                            text = if (isDuplicateRename) {
                                "A playlist with this name already exists"
                            } else {
                                "$renameCount/${InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH}"
                            },
                            fontSize = 11.sp,
                            color = if (isDuplicateRename) BentoAccentPinkText else BentoTextSecondary
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = BentoTextPrimary,
                        unfocusedTextColor = BentoTextPrimary,
                        focusedBorderColor = BentoPrimary,
                        unfocusedBorderColor = BentoCardBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = InputLimits.clampSingleLine(
                            renameText.trim(),
                            InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH
                        )
                        if (trimmed.isNotBlank() && !isDuplicateRename) {
                            if (onRenameSmartPlaylist != null) {
                                onRenameSmartPlaylist(smartPlaylist, trimmed)
                            } else {
                                onUpdateSmartPlaylist?.invoke(smartPlaylist, smartPlaylist.copy(name = trimmed))
                            }
                            showRenameDialog = false
                            Toast.makeText(context, "Renamed to \"$trimmed\"", Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = trimmedRename.isNotBlank() && !isDuplicateRename,
                    colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary)
                ) {
                    Text("Save", color = BentoOnPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = BentoTextSecondary)
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
            containerColor = BentoCardSurface,
            shape = RoundedCornerShape(16.dp),
            title = { Text("Delete smart playlist?", color = BentoTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"${smartPlaylist.name}\"? Your audio files will remain untouched on your device.",
                    color = BentoTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteSmartPlaylist(smartPlaylist.id)
                        onBackClick()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BentoAccentPinkText)
                ) {
                    Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = BentoTextSecondary)
                }
            }
        )
    }

    val totalDurationText = remember(filteredSongs) {
        val totalMs = filteredSongs.sumOf { it.durationMs.coerceAtLeast(0L) }
        val totalMin = (totalMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMin / 60L
        val mins = totalMin % 60L
        when {
            hours > 0 -> String.format(Locale.US, "%dh %dm", hours, mins)
            totalMin > 0 -> "${totalMin}m"
            else -> "<1m"
        }
    }
    val currentPlayingSongId = playbackState.currentSong?.id
    val canDragReorder = onReorderSongs != null &&
        selectedSortOrder == PlaylistSortOrder.CUSTOM &&
        !isSearchFiltering &&
        localEntries.size > 1
    val adaptiveMetrics = LocalAdaptiveMetrics.current
    val criteriaBadges = remember(smartPlaylist) { smartPlaylist.getCriteriaBadges() }

    val triggerPlaySmartPlaylistNext: () -> Unit = {
        HapticUtils.performClickHaptic(context)
        val targetSongs = displayedSongs
        if (targetSongs.isEmpty()) {
            Toast.makeText(context, "No matching tracks to play next", Toast.LENGTH_SHORT).show()
        } else {
            if (onPlayPlaylistNext != null) {
                onPlayPlaylistNext(targetSongs)
            } else {
                targetSongs.asReversed().forEach { onPlayNext(it) }
            }
            Toast.makeText(
                context,
                "Playing ${targetSongs.size} ${if (targetSongs.size == 1) "song" else "songs"} next",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val triggerAddSmartPlaylistToQueue: () -> Unit = {
        HapticUtils.performClickHaptic(context)
        val targetSongs = displayedSongs
        if (targetSongs.isEmpty()) {
            Toast.makeText(context, "No matching tracks to queue", Toast.LENGTH_SHORT).show()
        } else {
            if (onAddPlaylistToQueue != null) {
                onAddPlaylistToQueue(targetSongs)
            } else {
                val insertAtTop = try {
                    com.example.data.local.UserPreferencesRepository.getInstance(context)
                        .getAddToQueuePositionSync()
                        .equals("TOP_NEXT", ignoreCase = true)
                } catch (_: Exception) {
                    false
                }
                if (insertAtTop) {
                    targetSongs.asReversed().forEach { onAddToQueue(it) }
                } else {
                    targetSongs.forEach { onAddToQueue(it) }
                }
            }
            Toast.makeText(
                context,
                "Added ${targetSongs.size} ${if (targetSongs.size == 1) "song" else "songs"} to queue",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = adaptiveMetrics.listContentMaxWidth)
                .testTag("smart_playlist_tracks_list"),
            contentPadding = PaddingValues(
                start = adaptiveMetrics.horizontalPadding,
                end = adaptiveMetrics.horizontalPadding,
                top = 12.dp,
                bottom = adaptiveMetrics.bottomBarClearance
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Top Bar + Expandable Inline Search Box (consistent with PlaylistDetailScreen)
            item(key = "smart_playlist_top_bar") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (hasDirtyCustomOrder && localEntries.isNotEmpty()) {
                                currentOnReorderSongs?.invoke(currentSmartPlaylist, localEntries.map { it.song })
                                hasDirtyCustomOrder = false
                            }
                            onBackClick()
                        },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(BentoCardDarkPurple)
                            .testTag("smart_playlist_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = BentoTextPrimary
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = BentoPrimary.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.42f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "Smart Playlist",
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "SMART",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.8.sp,
                                    color = BentoPrimary
                                )
                            }
                        }
                        Text(
                            text = smartPlaylist.name,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                if (isSearchVisible) {
                                    searchQuery = ""
                                    isSearchVisible = false
                                } else {
                                    isSearchVisible = true
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(if (isSearchVisible || isSearchFiltering) BentoPrimary.copy(alpha = 0.2f) else BentoCardDarkPurple)
                                .testTag("smart_playlist_search_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (isSearchVisible) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = if (isSearchVisible) "Close Search" else "Search Tracks",
                                tint = if (isSearchVisible || isSearchFiltering) BentoPrimary else BentoTextPrimary
                            )
                        }

                        Box {
                        IconButton(
                            onClick = { showOptionsMenu = true },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(BentoCardDarkPurple)
                                .testTag("smart_playlist_options_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Smart Playlist Options",
                                tint = BentoTextPrimary
                            )
                        }

                        DropdownMenu(
                            expanded = showOptionsMenu,
                            onDismissRequest = { showOptionsMenu = false },
                            shape = RoundedCornerShape(18.dp),
                            containerColor = BentoCardSurface,
                            tonalElevation = 6.dp,
                            shadowElevation = 12.dp,
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .widthIn(min = 240.dp)
                                .testTag("smart_playlist_options_menu")
                        ) {
                            Text(
                                text = "SMART PLAYLIST OPTIONS",
                                color = BentoTextSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.9.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )

                            DropdownMenuItem(
                                enabled = displayedSongs.isNotEmpty(),
                                text = {
                                    Text(
                                        text = "Play Next",
                                        color = if (displayedSongs.isNotEmpty()) BentoTextPrimary else BentoTextSecondary,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.SkipNext,
                                        contentDescription = null,
                                        tint = if (displayedSongs.isNotEmpty()) BentoPrimary else BentoTextSecondary
                                    )
                                },
                                modifier = Modifier.testTag("smart_playlist_menu_play_next"),
                                onClick = {
                                    showOptionsMenu = false
                                    triggerPlaySmartPlaylistNext()
                                }
                            )

                            DropdownMenuItem(
                                enabled = displayedSongs.isNotEmpty(),
                                text = {
                                    Text(
                                        text = "Add to Queue",
                                        color = if (displayedSongs.isNotEmpty()) BentoTextPrimary else BentoTextSecondary,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = if (displayedSongs.isNotEmpty()) BentoPrimary else BentoTextSecondary
                                    )
                                },
                                modifier = Modifier.testTag("smart_playlist_menu_add_to_queue"),
                                onClick = {
                                    showOptionsMenu = false
                                    triggerAddSmartPlaylistToQueue()
                                }
                            )

                            HorizontalDivider(
                                color = BentoBorder.copy(alpha = 0.35f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )

                            DropdownMenuItem(
                                text = { Text(if (isSearchVisible) "Hide Search Box" else "Search Tracks", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = BentoPrimary) },
                                modifier = Modifier.testTag("smart_playlist_menu_search"),
                                onClick = {
                                    showOptionsMenu = false
                                    if (isSearchVisible) {
                                        searchQuery = ""
                                        isSearchVisible = false
                                    } else {
                                        isSearchVisible = true
                                    }
                                }
                            )

                            if (onUpdateSmartPlaylist != null) {
                                DropdownMenuItem(
                                    text = { Text("Edit Smart Rules", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                    leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null, tint = BentoPrimary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showEditRulesDialog = true
                                    }
                                )
                            }

                            if (onRenameSmartPlaylist != null || onUpdateSmartPlaylist != null) {
                                DropdownMenuItem(
                                    text = { Text("Rename Playlist", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = BentoPrimary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        renameText = smartPlaylist.name
                                        showRenameDialog = true
                                    }
                                )
                            }

                            if (onUpdateSmartPlaylistArtwork != null) {
                                DropdownMenuItem(
                                    text = { Text("Change Cover Artwork", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                    leadingIcon = { Icon(Icons.Default.Image, contentDescription = null, tint = BentoPrimary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        artworkPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                                )
                                if (smartPlaylist.artworkUri != null) {
                                    DropdownMenuItem(
                                        text = { Text("Remove Custom Cover", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                        leadingIcon = { Icon(Icons.Default.HideImage, contentDescription = null, tint = BentoTextSecondary) },
                                        onClick = {
                                            showOptionsMenu = false
                                            onUpdateSmartPlaylistArtwork(smartPlaylist, null)
                                            Toast.makeText(context, "Reverted to automatic cover", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            }

                            DropdownMenuItem(
                                text = { Text("Export as M3U", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                leadingIcon = { Icon(Icons.Default.FileUpload, contentDescription = null, tint = BentoPrimary) },
                                onClick = {
                                    showOptionsMenu = false
                                    if (filteredSongs.isEmpty()) {
                                        Toast.makeText(context, "No tracks to export", Toast.LENGTH_SHORT).show()
                                    } else {
                                        val safeFile = smartPlaylist.name
                                            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
                                            .trim()
                                            .ifBlank { "SmartPlaylist" }
                                        m3uExportLauncher.launch("$safeFile.m3u")
                                    }
                                }
                            )

                            if (smartPlaylist.hasCustomTrackOrder && onResetCustomOrder != null) {
                                DropdownMenuItem(
                                    text = { Text("Reset Custom Order", color = BentoTextPrimary, fontWeight = FontWeight.Medium) },
                                    leadingIcon = { Icon(Icons.Default.RestartAlt, contentDescription = null, tint = BentoTextSecondary) },
                                    onClick = {
                                        showOptionsMenu = false
                                        lastCommittedOrderIds = null
                                        hasDirtyCustomOrder = false
                                        onResetCustomOrder(smartPlaylist)
                                        Toast.makeText(context, "Custom track order cleared", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }

                            HorizontalDivider(
                                color = BentoBorder.copy(alpha = 0.4f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )

                            DropdownMenuItem(
                                text = { Text("Delete Smart Playlist", color = BentoAccentPinkText, fontWeight = FontWeight.SemiBold) },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = BentoAccentPinkText) },
                                onClick = {
                                    showOptionsMenu = false
                                    showDeleteConfirm = true
                                }
                            )
                        }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = isSearchVisible || isSearchFiltering
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = "Search tracks in ${smartPlaylist.name}...",
                                color = BentoTextSecondary,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty() || isSearchVisible) {
                                IconButton(
                                    onClick = {
                                        if (searchQuery.isNotEmpty()) {
                                            searchQuery = ""
                                        } else {
                                            isSearchVisible = false
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        tint = BentoTextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = BentoTextPrimary,
                            unfocusedTextColor = BentoTextPrimary,
                            focusedContainerColor = BentoCardSurface,
                            unfocusedContainerColor = BentoCardSurface,
                            focusedBorderColor = BentoPrimary,
                            unfocusedBorderColor = BentoBorder.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("smart_playlist_inline_search_input")
                    )
                }
                }
            }

            // 2. Hero Card (consistent with normal PlaylistDetailScreen + custom cover / 4-art mosaic)
            item(key = "smart_playlist_hero") {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = BentoCardDarkPurple
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable(enabled = onUpdateSmartPlaylistArtwork != null) {
                                        artworkPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                            ) {
                                SmartPlaylistCover(
                                    smartPlaylist = smartPlaylist,
                                    matchedSongs = filteredSongs,
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 18
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = smartPlaylist.name,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = BentoTextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "${filteredSongs.size} ${if (filteredSongs.size == 1) "track" else "tracks"} · $totalDurationText",
                                    fontSize = 13.sp,
                                    color = BentoTextSecondary,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        if (criteriaBadges.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                criteriaBadges.forEach { badge ->
                                    val isCustomBadge = badge == "Custom Order"
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (isCustomBadge) BentoPrimary.copy(alpha = 0.16f) else BentoCardSurface.copy(alpha = 0.72f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isCustomBadge) BentoPrimary.copy(alpha = 0.5f) else BentoBorder.copy(alpha = 0.38f)
                                        )
                                    ) {
                                        Text(
                                            text = badge,
                                            fontSize = 11.sp,
                                            fontWeight = if (isCustomBadge) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isCustomBadge) BentoPrimary else BentoTextPrimary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (displayedSongs.isNotEmpty()) {
                                            HapticUtils.performClickHaptic(context)
                                            if (onPlayAll != null) {
                                                onPlayAll(displayedSongs)
                                            } else {
                                                onSongClick(displayedSongs.first(), displayedSongs)
                                            }
                                        }
                                    },
                                    enabled = displayedSongs.isNotEmpty(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = BentoPrimary,
                                        contentColor = BentoOnPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp)
                                        .testTag("smart_playlist_play_all_button")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(19.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Play All", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }

                                FilledTonalButton(
                                    onClick = {
                                        if (displayedSongs.isNotEmpty()) {
                                            HapticUtils.performClickHaptic(context)
                                            onShufflePlay(displayedSongs)
                                        }
                                    },
                                    enabled = displayedSongs.isNotEmpty(),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = BentoCardSurface,
                                        contentColor = BentoTextPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp)
                                        .testTag("smart_playlist_shuffle_button")
                                ) {
                                    Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Shuffle", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = triggerPlaySmartPlaylistNext,
                                    enabled = displayedSongs.isNotEmpty(),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = BentoCardSurface,
                                        contentColor = BentoTextPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .testTag("smart_playlist_play_next_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SkipNext,
                                        contentDescription = null,
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Play Next",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                FilledTonalButton(
                                    onClick = triggerAddSmartPlaylistToQueue,
                                    enabled = displayedSongs.isNotEmpty(),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = BentoCardSurface,
                                        contentColor = BentoTextPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .testTag("smart_playlist_add_to_queue_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Add to Queue",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Normal Playlist Sort Controls Bar (Custom, Latest, Title, Artist, Album, Duration)
            if (localEntries.isNotEmpty()) {
                item(key = "smart_playlist_sort_bar") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(PlaylistSortOrder.entries, key = { it.name }) { order ->
                                val isSelected = selectedSortOrder == order
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        HapticUtils.performTickHaptic(context)
                                        if (selectedSortOrder == order && order != PlaylistSortOrder.CUSTOM) {
                                            isAscending = !isAscending
                                        } else {
                                            selectedSortOrder = order
                                            isAscending = true
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = order.displayName,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = order.icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    },
                                    trailingIcon = if (isSelected && order != PlaylistSortOrder.CUSTOM) {
                                        {
                                            Icon(
                                                imageVector = if (isAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                contentDescription = if (isAscending) "Ascending" else "Descending",
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    } else null,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = BentoPrimary,
                                        selectedLabelColor = BentoOnPrimary,
                                        selectedLeadingIconColor = BentoOnPrimary,
                                        selectedTrailingIconColor = BentoOnPrimary,
                                        containerColor = BentoCardSurface,
                                        labelColor = BentoTextSecondary,
                                        iconColor = BentoTextSecondary
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = isSelected,
                                        borderColor = BentoBorder.copy(alpha = 0.45f),
                                        selectedBorderColor = BentoPrimary
                                    )
                                )
                            }
                        }

                        if (canDragReorder) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = null,
                                        tint = BentoTextSecondary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Drag handle to reorder · saved automatically",
                                        fontSize = 11.5.sp,
                                        color = BentoTextSecondary
                                    )
                                }

                                if (smartPlaylist.hasCustomTrackOrder && onResetCustomOrder != null) {
                                    TextButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            lastCommittedOrderIds = null
                                            hasDirtyCustomOrder = false
                                            onResetCustomOrder(smartPlaylist)
                                            Toast.makeText(context, "Custom track order cleared", Toast.LENGTH_SHORT).show()
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.RestartAlt,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Reset",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Empty State or Track Rows
            if (displayEntries.isEmpty()) {
                item(key = "smart_playlist_empty") {
                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = BentoCardSurface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (isSearchFiltering) Icons.Default.Search else Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = if (isSearchFiltering) "No tracks match \"${searchQuery.trim()}\"" else "No matching tracks yet",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary
                            )
                            Text(
                                text = if (isSearchFiltering) {
                                    "Try another title, artist, or album keyword."
                                } else {
                                    "Tracks matching your smart rules will appear here automatically as your library updates."
                                },
                                fontSize = 12.5.sp,
                                color = BentoTextSecondary,
                                textAlign = TextAlign.Center
                            )
                            if (isSearchFiltering) {
                                OutlinedButton(
                                    onClick = { searchQuery = "" },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.55f))
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Clear Search", color = BentoPrimary, fontWeight = FontWeight.SemiBold)
                                }
                            } else if (onUpdateSmartPlaylist != null) {
                                OutlinedButton(
                                    onClick = { showEditRulesDialog = true },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.55f))
                                ) {
                                    Icon(Icons.Default.Tune, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Adjust Rules", color = BentoPrimary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = displayEntries,
                    key = { _, entry -> entry.stableKey },
                    contentType = { _, _ -> "smart_playlist_track" }
                ) { index, entry ->
                    val song = entry.song
                    val isDragging = canDragReorder && (
                        reorderableState.draggedKey == entry.stableKey ||
                            (reorderableState.draggedKey == null && reorderableState.draggedIndex == index)
                        )
                    val isCurrentSong = song.id == currentPlayingSongId
                    val rowShape = RoundedCornerShape(14.dp)
                    val rowBgColor = when {
                        isDragging -> BentoCardDarkPurple
                        isCurrentSong -> BentoPrimary.copy(alpha = 0.14f)
                        else -> BentoCardSurface.copy(alpha = 0.72f)
                    }

                    val isAutoScrolling = reorderableState.autoScrollDirection != AutoScrollDirection.NONE
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = null,
                                placementSpec = if (!reorderableState.isDragging || isDragging || isAutoScrolling) null else spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMedium
                                )
                            )
                            .zIndex(if (isDragging) 10f else 0f)
                    ) {
                        if (isDragging) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(62.dp),
                                shape = rowShape,
                                color = BentoCardDarkPurple.copy(alpha = 0.25f),
                                border = BorderStroke(1.5.dp, BentoPrimary.copy(alpha = 0.48f))
                            ) {}
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    if (isDragging) {
                                        translationY = reorderableState.dragOffsetY
                                        scaleX = 1.02f
                                        scaleY = 1.02f
                                        shadowElevation = 16.dp.toPx()
                                    }
                                }
                                .clip(rowShape)
                                .background(rowBgColor)
                                .then(
                                    when {
                                        isDragging -> Modifier.border(1.5.dp, BentoPrimary, rowShape)
                                        isCurrentSong -> Modifier.border(1.dp, BentoPrimary.copy(alpha = 0.45f), rowShape)
                                        else -> Modifier
                                    }
                                )
                                .clickable(
                                    enabled = !reorderableState.isDragging && !reorderableState.isSettling
                                ) {
                                    onSongClick(song, displayedSongs)
                                }
                                .padding(horizontal = 6.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (canDragReorder) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .testTag("smart_playlist_drag_handle_${song.id}")
                                        .reorderableDragHandle(
                                            state = reorderableState,
                                            getIndex = {
                                                val found = localEntries.indexOfFirst { it.stableKey == entry.stableKey }
                                                if (found >= 0) found else index
                                            },
                                            getMinIndex = { 0 },
                                            getMaxIndex = { (localEntries.size - 1).coerceAtLeast(0) },
                                            getKey = { entry.stableKey },
                                            onStartFeedback = { HapticUtils.performTickHaptic(context) },
                                            onEndFeedback = { HapticUtils.performClickHaptic(context) }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = "Drag to reorder track",
                                        tint = if (isDragging) BentoPrimary else BentoTextSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else {
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            Box(
                                modifier = Modifier.width(26.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCurrentSong) {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = "Currently Playing",
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                } else {
                                    Text(
                                        text = "${index + 1}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = BentoTextSecondary
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            AlbumArtView(
                                song = song,
                                modifier = Modifier.size(46.dp),
                                cornerRadius = 10
                            )

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.displayTitle,
                                    fontSize = 14.sp,
                                    fontWeight = if (isCurrentSong) FontWeight.Bold else FontWeight.SemiBold,
                                    color = if (isCurrentSong) BentoPrimary else BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${song.displayArtist} · ${formatSmartTrackTime(song.durationMs)}",
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = { onFavoriteToggle(song) },
                                modifier = Modifier.size(38.dp)
                            ) {
                                AnimatedFavoriteIcon(
                                    isFavorite = song.isFavorite,
                                    activeTint = BentoAccentPinkText,
                                    inactiveTint = BentoTextSecondary,
                                    size = 18.dp,
                                    contentDescription = "Toggle Favorite",
                                    animationKey = song.id
                                )
                            }

                            Box {
                                IconButton(
                                    onClick = { selectedSongForMenu = song },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "Song options",
                                        tint = BentoTextSecondary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }

                                if (selectedSongForMenu?.id == song.id) {
                                    SongActionMenu(
                                        expanded = true,
                                        song = song,
                                        isInPlaylist = false,
                                        onDismissRequest = { selectedSongForMenu = null },
                                        onPlayNext = { onPlayNext(song) },
                                        onAddToQueue = { onAddToQueue(song) },
                                        onAddToPlaylist = { onAddToPlaylist(song) },
                                        onEditTags = onEditTags?.let { { it(song) } },
                                        onGoToAlbum = onGoToAlbum?.let { cb -> { cb(song) } },
                                        onGoToArtist = onGoToArtist?.let { cb -> { cb(song) } },
                                        onDeleteSong = { onDeleteSong(song) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (displayedSongs.size > 5 && !reorderableState.isDragging) {
            FastScrollbar(
                listState = listState,
                totalItems = displayedSongs.size + headerItemCount,
                headerItemsCount = headerItemCount,
                itemIndexToLabel = fastScrollAlphabetProvider,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

private fun formatSmartTrackTime(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
