package com.example.ui.screens.layouts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Playlist
import com.example.data.model.SmartPlaylist
import com.example.data.model.Song
import com.example.ui.components.PlaylistCover
import com.example.ui.components.SmartPlaylistCover
import com.example.ui.components.playlistGridReorderItem
import com.example.ui.components.rememberLazyGridPlaylistReorderState
import com.example.ui.components.toCoverPlaylist
import com.example.ui.theme.*
import com.example.util.HapticUtils

@Composable
fun PlaylistsScreenGlowCards(
    playlists: List<Playlist>,
    smartPlaylists: List<SmartPlaylist>,
    allSongs: List<Song> = emptyList(),
    onCreatePlaylist: () -> Unit,
    onCreateSmartPlaylist: () -> Unit,
    onPlaylistClick: (Playlist) -> Unit,
    onSmartPlaylistClick: (SmartPlaylist) -> Unit,
    onPlayNow: (Playlist) -> Unit,
    onPlayNext: (Playlist) -> Unit,
    onAddToQueue: (Playlist) -> Unit,
    onPlaySmartPlaylist: (SmartPlaylist) -> Unit = {},
    onPlaySmartPlaylistNext: (SmartPlaylist) -> Unit = {},
    onAddSmartPlaylistToQueue: (SmartPlaylist) -> Unit = {},
    onRenamePlaylist: (Playlist) -> Unit,
    onRenameSmartPlaylist: (SmartPlaylist) -> Unit = {},
    onEditSmartPlaylistRules: (SmartPlaylist) -> Unit = {},
    onDeletePlaylist: (Playlist) -> Unit,
    onDeleteSmartPlaylist: (SmartPlaylist) -> Unit,
    onUpdatePlaylistArtwork: (Playlist) -> Unit,
    onRemovePlaylistArtwork: (Playlist) -> Unit = {},
    onUpdateSmartPlaylistArtwork: (SmartPlaylist) -> Unit = {},
    onRemoveSmartPlaylistArtwork: (SmartPlaylist) -> Unit = {},
    onExportPlaylist: (Playlist) -> Unit = {},
    onExportSmartPlaylist: (SmartPlaylist) -> Unit = {},
    onImportM3u: (() -> Unit)? = null,
    onReorderPlaylists: (List<Playlist>) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val gridState = rememberLazyGridState()
    val gridReorderState = rememberLazyGridPlaylistReorderState(
        context = context,
        playlists = playlists,
        gridState = gridState,
        onReorderPlaylists = onReorderPlaylists
    )

    val adaptiveMetrics = LocalAdaptiveMetrics.current
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(adaptiveMetrics.gridColumns),
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = adaptiveMetrics.listContentMaxWidth)
            .padding(horizontal = adaptiveMetrics.horizontalPadding),
        contentPadding = PaddingValues(top = 16.dp, bottom = adaptiveMetrics.bottomBarClearance),
        horizontalArrangement = Arrangement.spacedBy(if (adaptiveMetrics.isCompactNarrow) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (adaptiveMetrics.isCompactNarrow) 10.dp else 14.dp)
    ) {
        // Full-width Header
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("NEON GLOW CARDS", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = BentoPrimary, letterSpacing = 1.sp)
                    Text("Playlists (${playlists.size + smartPlaylists.size})", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = BentoTextPrimary)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onImportM3u != null) {
                        Surface(
                            onClick = onImportM3u,
                            shape = CircleShape,
                            color = BentoCardSurface,
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.FileUpload, contentDescription = "Import M3U Playlist", tint = BentoTextPrimary, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                    Surface(
                        onClick = onCreateSmartPlaylist,
                        shape = CircleShape,
                        color = BentoCardSurface,
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.32f)),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = "Smart", tint = BentoPrimary, modifier = Modifier.size(17.dp))
                        }
                    }
                    Surface(
                        onClick = onCreatePlaylist,
                        shape = CircleShape,
                        color = BentoPrimary.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.32f)),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Add, contentDescription = "New", tint = BentoPrimary, modifier = Modifier.size(17.dp))
                        }
                    }
                }
            }
        }

        // Smart Playlists (Normal Glow Cards with SmartPlaylistCover, SMART badge & full action sheet)
        items(smartPlaylists, key = { "glow_smart_${it.id}_${it.createdAt}" }) { smart ->
            val matchedSongs = remember(smart, allSongs) { smart.filterSongs(allSongs) }
            val coverPlaylist = remember(smart, matchedSongs) { smart.toCoverPlaylist(matchedSongs) }
            var menuExpanded by remember { mutableStateOf(false) }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = BentoCardSurface,
                border = androidx.compose.foundation.BorderStroke(
                    1.5.dp,
                    Brush.linearGradient(
                        listOf(
                            BentoPrimary.copy(alpha = 0.9f),
                            BentoBorder,
                            BentoPrimary.copy(alpha = 0.45f)
                        )
                    )
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSmartPlaylistClick(smart) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        SmartPlaylistCover(
                            smartPlaylist = smart,
                            matchedSongs = matchedSongs,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp)),
                            cornerRadius = 14
                        )

                        // Subtle SMART Pill Badge at Top-Start
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.Black.copy(alpha = 0.62f),
                            border = BorderStroke(0.5.dp, BentoPrimary.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = "SMART",
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                            }
                        }

                        // Floating Play Button on Cover
                        IconButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onPlaySmartPlaylist(smart)
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = BentoOnPrimary, modifier = Modifier.size(20.dp))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = smart.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${coverPlaylist.songCount} ${if (coverPlaylist.songCount == 1) "song" else "songs"}",
                                fontSize = 11.5.sp,
                                color = BentoTextSecondary
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("glow_smart_playlist_options_${smart.id}")
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = BentoTextSecondary, modifier = Modifier.size(16.dp))
                            }
                            if (menuExpanded) {
                                com.example.ui.screens.PlaylistActionSheet(
                                    playlist = coverPlaylist,
                                    coverSongs = matchedSongs,
                                    isSmartPlaylist = true,
                                    onDismiss = { menuExpanded = false },
                                    onOpenPlaylist = { onSmartPlaylistClick(smart) },
                                    onPlayNow = { onPlaySmartPlaylist(smart) },
                                    onPlayNext = { onPlaySmartPlaylistNext(smart) },
                                    onAddToQueue = { onAddSmartPlaylistToQueue(smart) },
                                    onRename = { onRenameSmartPlaylist(smart) },
                                    onEditRules = { onEditSmartPlaylistRules(smart) },
                                    onChangeCover = { onUpdateSmartPlaylistArtwork(smart) },
                                    onRemoveCover = if (smart.artworkUri != null) {
                                        { onRemoveSmartPlaylistArtwork(smart) }
                                    } else null,
                                    onExportPlaylist = { onExportSmartPlaylist(smart) },
                                    onDelete = { onDeleteSmartPlaylist(smart) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Regular Playlists Glowing Cards (Hold & Drag Reorderable)
        items(gridReorderState.orderedPlaylists, key = { it.id }) { playlist ->
            var menuExpanded by remember { mutableStateOf(false) }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = BentoCardSurface,
                border = androidx.compose.foundation.BorderStroke(
                    1.5.dp,
                    Brush.linearGradient(
                        listOf(
                            BentoPrimary.copy(alpha = 0.8f),
                            BentoBorder,
                            BentoPrimary.copy(alpha = 0.3f)
                        )
                    )
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .playlistGridReorderItem(gridReorderState, playlist.id)
                    .clickable { onPlaylistClick(playlist) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        PlaylistCover(
                            playlist = playlist,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp))
                        )

                        // Floating Play Button on Cover
                        IconButton(
                            onClick = {
                                HapticUtils.performClickHaptic(context)
                                onPlayNow(playlist)
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = BentoOnPrimary, modifier = Modifier.size(20.dp))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = playlist.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${playlist.songCount} songs",
                                fontSize = 11.5.sp,
                                color = BentoTextSecondary
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("glow_playlist_options_${playlist.id}")
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = BentoTextSecondary, modifier = Modifier.size(16.dp))
                            }
                            if (menuExpanded) {
                                com.example.ui.screens.PlaylistActionSheet(
                                    playlist = playlist,
                                    onDismiss = { menuExpanded = false },
                                    onOpenPlaylist = { onPlaylistClick(playlist) },
                                    onPlayNow = { onPlayNow(playlist) },
                                    onPlayNext = { onPlayNext(playlist) },
                                    onAddToQueue = { onAddToQueue(playlist) },
                                    onRename = { onRenamePlaylist(playlist) },
                                    onChangeCover = { onUpdatePlaylistArtwork(playlist) },
                                    onRemoveCover = if (playlist.artworkUri != null) {
                                        { onRemovePlaylistArtwork(playlist) }
                                    } else null,
                                    onExportPlaylist = { onExportPlaylist(playlist) },
                                    onDelete = { onDeletePlaylist(playlist) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
