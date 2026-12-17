package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Song
import com.example.service.PlaybackState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.BentoCard
import com.example.ui.components.FastScrollbar
import com.example.ui.components.SongActionMenu
import com.example.ui.components.SongItem
import com.example.ui.theme.*
import com.example.util.ArtistUtils

@Composable
fun AlbumDetailScreen(
    albumName: String,
    artistName: String,
    albumSongs: List<Song>,
    playbackState: PlaybackState,
    onBackClick: () -> Unit,
    onSongClick: (Song, List<Song>) -> Unit,
    onPlayAll: (List<Song>) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onArtistClick: (Song) -> Unit,
    onFavoriteToggle: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    onDeleteSong: (Song) -> Unit,
    onEditTags: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BackHandler { onBackClick() }

    val listState = rememberLazyListState()
    var selectedSongForMenu by remember { mutableStateOf<Song?>(null) }
    var showAlbumOptionsMenu by remember { mutableStateOf(false) }

    val representativeSong = remember(albumSongs) {
        albumSongs.firstOrNull { !it.artworkUri.isNullOrBlank() } ?: albumSongs.firstOrNull()
    }
    val totalDurationMs = remember(albumSongs) { albumSongs.sumOf { it.durationMs } }
    val durationText = remember(totalDurationMs) {
        val totalMins = (totalDurationMs / 1000L / 60L).coerceAtLeast(0L)
        val hours = totalMins / 60L
        if (hours > 0) "${hours}h ${totalMins % 60L}m" else "$totalMins mins"
    }
    val currentPlayingSongId = playbackState.currentSong?.id
    val adaptiveMetrics = LocalAdaptiveMetrics.current

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("album_detail_screen"),
        color = BentoBackground
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            GlassGradientBackdrop()

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = adaptiveMetrics.listContentMaxWidth)
                    .fillMaxSize()
            ) {
                // Top Navigation Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = adaptiveMetrics.horizontalPadding, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            onClick = onBackClick,
                            shape = CircleShape,
                            color = BentoCardSurface,
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("album_detail_back_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = BentoTextPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ALBUM",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = BentoPrimary,
                                letterSpacing = 1.2.sp
                            )
                            Text(
                                text = albumName,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box {
                        Surface(
                            onClick = { showAlbumOptionsMenu = true },
                            shape = CircleShape,
                            color = BentoCardSurface,
                            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("album_detail_options_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Album Options",
                                    tint = BentoTextPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showAlbumOptionsMenu,
                            onDismissRequest = { showAlbumOptionsMenu = false },
                            modifier = Modifier.background(BentoCardSurface)
                        ) {
                            DropdownMenuItem(
                                text = { Text("Play Album Next", color = BentoTextPrimary) },
                                onClick = {
                                    showAlbumOptionsMenu = false
                                    albumSongs.reversed().forEach { onPlayNext(it) }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Add Album to Queue", color = BentoTextPrimary) },
                                onClick = {
                                    showAlbumOptionsMenu = false
                                    albumSongs.forEach { onAddToQueue(it) }
                                }
                            )
                            if (representativeSong != null) {
                                DropdownMenuItem(
                                    text = { Text("Add to Playlist", color = BentoTextPrimary) },
                                    onClick = {
                                        showAlbumOptionsMenu = false
                                        onAddToPlaylist(representativeSong)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("View Artist", color = BentoTextPrimary) },
                                    onClick = {
                                        showAlbumOptionsMenu = false
                                        onArtistClick(representativeSong)
                                    }
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("album_detail_tracks_list"),
                        contentPadding = PaddingValues(
                            start = adaptiveMetrics.horizontalPadding,
                            end = adaptiveMetrics.horizontalPadding + 10.dp,
                            top = 4.dp,
                            bottom = 128.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Hero Card
                        item(key = "album_hero", contentType = "album_hero") {
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = BentoCardSurface
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (representativeSong != null) {
                                            AlbumArtView(
                                                song = representativeSong,
                                                modifier = Modifier.size(96.dp),
                                                cornerRadius = 18
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(96.dp)
                                                    .clip(RoundedCornerShape(18.dp))
                                                    .background(BentoCardDarkPurple),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Album,
                                                    contentDescription = albumName,
                                                    tint = BentoPrimary,
                                                    modifier = Modifier.size(40.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(16.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = albumName,
                                                fontSize = 20.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = BentoTextPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))

                                            val artistLabel = artistName.ifBlank {
                                                representativeSong?.displayArtist ?: "Unknown Artist"
                                            }
                                            if (!ArtistUtils.isUnknownArtist(artistLabel) && representativeSong != null) {
                                                Surface(
                                                    onClick = { onArtistClick(representativeSong) },
                                                    shape = RoundedCornerShape(50),
                                                    color = BentoPrimary.copy(alpha = 0.14f),
                                                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.30f)),
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .testTag("album_detail_artist_chip")
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Person,
                                                            contentDescription = null,
                                                            tint = BentoPrimary,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                        Text(
                                                            text = artistLabel,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = BentoPrimary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            } else {
                                                Text(
                                                    text = artistLabel,
                                                    fontSize = 14.sp,
                                                    color = BentoTextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }

                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = "${albumSongs.size} track${if (albumSongs.size == 1) "" else "s"} • $durationText",
                                                fontSize = 12.sp,
                                                color = BentoTextSubtle
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                if (albumSongs.isNotEmpty()) onPlayAll(albumSongs)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("album_detail_play_all"),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = BentoPrimary,
                                                contentColor = BentoOnPrimary
                                            ),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Play All", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }

                                        Button(
                                            onClick = {
                                                if (albumSongs.isNotEmpty()) onShufflePlay(albumSongs)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("album_detail_shuffle"),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = BentoCardDarkPurple,
                                                contentColor = BentoPrimary
                                            ),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Shuffle", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }
                                    }
                                }
                            }
                        }

                        if (albumSongs.isEmpty()) {
                            item(key = "album_empty", contentType = "empty_state") {
                                BentoCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    backgroundColor = BentoCardSurface
                                ) {
                                    Text(
                                        text = "No tracks found for this album.",
                                        fontSize = 14.sp,
                                        color = BentoTextSecondary,
                                        modifier = Modifier.padding(vertical = 12.dp)
                                    )
                                }
                            }
                        } else {
                            item(key = "album_tracks_header", contentType = "section_header") {
                                Text(
                                    text = "Tracks (${albumSongs.size})",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextSecondary,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                                )
                            }

                            itemsIndexed(
                                items = albumSongs,
                                key = { idx, song -> "alb_song_${song.id}_$idx" },
                                contentType = { _, _ -> "song_item" }
                            ) { _, song ->
                                SongItem(
                                    song = song,
                                    isPlaying = currentPlayingSongId == song.id,
                                    onClick = { onSongClick(song, albumSongs) },
                                    onFavoriteToggle = { onFavoriteToggle(song) },
                                    onMoreClick = { selectedSongForMenu = song }
                                )
                            }
                        }
                    }

                    if (albumSongs.size > 8) {
                        FastScrollbar(
                            listState = listState,
                            totalItems = albumSongs.size + 2,
                            headerItemsCount = 2,
                            bottomPadding = 120.dp,
                            modifier = Modifier.align(Alignment.CenterEnd)
                        )
                    }
                }
            }
        }

        selectedSongForMenu?.let { menuSong ->
            SongActionMenu(
                expanded = true,
                song = menuSong,
                onDismissRequest = { selectedSongForMenu = null },
                onPlayNow = { onSongClick(menuSong, albumSongs) },
                onPlayNext = { onPlayNext(menuSong) },
                onAddToQueue = { onAddToQueue(menuSong) },
                onAddToPlaylist = { onAddToPlaylist(menuSong) },
                onGoToAlbum = onGoToAlbum?.let { cb -> { cb(menuSong) } },
                onGoToArtist = (onGoToArtist ?: onArtistClick).let { cb -> { cb(menuSong) } },
                onFavoriteToggle = { onFavoriteToggle(menuSong) },
                onEditTags = onEditTags?.let { cb -> { cb(menuSong) } },
                onDeleteSong = { onDeleteSong(menuSong) }
            )
        }
    }
}
