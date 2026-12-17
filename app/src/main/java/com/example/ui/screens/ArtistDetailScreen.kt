package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Song
import com.example.service.PlaybackState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.ArtistAvatar
import com.example.ui.components.BentoCard
import com.example.ui.components.FastScrollbar
import com.example.ui.components.SongActionMenu
import com.example.ui.components.SongItem
import com.example.ui.theme.*
import com.example.util.ArtistUtils
import com.example.util.OnlineArtistImageFetcher

@Composable
fun ArtistDetailScreen(
    artistName: String,
    artistSongs: List<Song>,
    playbackState: PlaybackState,
    onBackClick: () -> Unit,
    onOpenAbout: (String) -> Unit,
    onOpenAlbum: (String, List<Song>) -> Unit,
    onOpenArtist: (String) -> Unit,
    onSongClick: (Song, List<Song>) -> Unit,
    onPlayAll: (List<Song>) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onFavoriteToggle: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    onDeleteSong: (Song) -> Unit,
    onEditTags: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BackHandler { onBackClick() }

    val context = LocalContext.current
    val listState = rememberLazyListState()
    var selectedSongForMenu by remember { mutableStateOf<Song?>(null) }

    val distinctAlbums = remember(artistSongs) {
        artistSongs.groupBy { it.displayAlbum.ifBlank { "Unknown Album" } }.toList()
    }
    val collaborators = remember(artistSongs, artistName) {
        ArtistUtils.extractCollaborators(artistSongs, artistName)
    }
    val totalDurationMs = remember(artistSongs) { artistSongs.sumOf { it.durationMs } }
    val durationFormatted = remember(totalDurationMs) {
        val totalMinutes = (totalDurationMs / 1000L / 60L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        if (hours > 0) "${hours}h ${totalMinutes % 60L}m" else "$totalMinutes mins"
    }
    val fallbackArt = remember(artistSongs) {
        artistSongs.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
    }

    var artistAbout by remember(artistName) { mutableStateOf<OnlineArtistImageFetcher.ArtistAboutInfo?>(null) }
    var isLoadingAbout by remember(artistName) { mutableStateOf(true) }

    LaunchedEffect(artistName) {
        isLoadingAbout = true
        artistAbout = OnlineArtistImageFetcher.getArtistAboutInfo(context, artistName)
        isLoadingAbout = false
    }

    val currentPlayingSongId = playbackState.currentSong?.id
    val adaptiveMetrics = LocalAdaptiveMetrics.current

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("artist_detail_screen"),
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
                // Top Bar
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
                                .testTag("artist_detail_back_button")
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
                                text = "ARTIST",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = BentoPrimary,
                                letterSpacing = 1.2.sp
                            )
                            Text(
                                text = artistName,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Surface(
                        onClick = { onOpenAbout(artistName) },
                        shape = CircleShape,
                        color = BentoCardSurface,
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("artist_detail_top_about_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "About $artistName",
                                tint = BentoPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    var headerCount = 2 // Hero + About card
                    if (collaborators.isNotEmpty()) headerCount++
                    if (distinctAlbums.isNotEmpty()) headerCount++
                    if (artistSongs.isNotEmpty()) headerCount++

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("artist_detail_content_list"),
                        contentPadding = PaddingValues(
                            start = adaptiveMetrics.horizontalPadding,
                            end = adaptiveMetrics.horizontalPadding + 10.dp,
                            top = 4.dp,
                            bottom = 128.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // 1. Artist Hero Card
                        item(key = "artist_hero", contentType = "artist_hero") {
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = BentoCardSurface
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        ArtistAvatar(
                                            artistName = artistName,
                                            modifier = Modifier.size(92.dp),
                                            fallbackArtworkUri = fallbackArt
                                        )

                                        Spacer(modifier = Modifier.width(16.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = artistName,
                                                fontSize = 21.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = BentoTextPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val subtitle = artistAbout?.subtitle?.takeIf { it.isNotBlank() }
                                            if (subtitle != null) {
                                                Spacer(modifier = Modifier.height(3.dp))
                                                Text(
                                                    text = subtitle,
                                                    fontSize = 12.5.sp,
                                                    color = BentoPrimary,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = "${artistSongs.size} track${if (artistSongs.size == 1) "" else "s"} • ${distinctAlbums.size} album${if (distinctAlbums.size == 1) "" else "s"} • $durationFormatted",
                                                fontSize = 12.sp,
                                                color = BentoTextSecondary
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Button(
                                            onClick = { if (artistSongs.isNotEmpty()) onPlayAll(artistSongs) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("artist_detail_play_all"),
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
                                            onClick = { if (artistSongs.isNotEmpty()) onShufflePlay(artistSongs) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("artist_detail_shuffle"),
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

                        // 2. Tappable About Card -> Opens Separate ArtistAboutScreen
                        item(key = "artist_about_preview", contentType = "artist_about_preview") {
                            BentoCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenAbout(artistName) }
                                    .testTag("artist_about_preview_card"),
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
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Info,
                                                contentDescription = null,
                                                tint = BentoPrimary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "About $artistName",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = BentoTextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = "Open full biography",
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    val bioPreview = when {
                                        !artistAbout?.summary.isNullOrBlank() -> artistAbout!!.summary
                                        isLoadingAbout -> "Loading artist profile & biography..."
                                        else -> "Tap to view full biography, library discography, and info for $artistName."
                                    }
                                    Text(
                                        text = bioPreview,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = BentoTextSecondary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    val genres = artistAbout?.genres.orEmpty()
                                    if (genres.isNotEmpty()) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            items(genres.take(4)) { genre ->
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = BentoPrimary.copy(alpha = 0.14f)
                                                ) {
                                                    Text(
                                                        text = genre,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = BentoPrimary,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Text(
                                        text = "Tap to read bio & info",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = BentoPrimary
                                    )
                                }
                            }
                        }

                        // 3. Collaborators Strip (from comma-separated credits)
                        if (collaborators.isNotEmpty()) {
                            item(key = "artist_collaborators", contentType = "artist_collaborators") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Featured & Collaborators (${collaborators.size})",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoTextSecondary
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(collaborators, key = { "collab_$it" }) { collabName ->
                                            Surface(
                                                onClick = { onOpenArtist(collabName) },
                                                shape = RoundedCornerShape(50),
                                                color = BentoCardSurface,
                                                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("artist_collab_chip_$collabName")
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    ArtistAvatar(
                                                        artistName = collabName,
                                                        modifier = Modifier.size(28.dp)
                                                    )
                                                    Text(
                                                        text = collabName,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = BentoTextPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 4. Albums Carousel
                        if (distinctAlbums.isNotEmpty()) {
                            item(key = "artist_albums", contentType = "artist_albums") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Albums (${distinctAlbums.size})",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoTextSecondary
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(distinctAlbums, key = { "artist_alb_${it.first}" }) { (albumTitle, songsForAlbum) ->
                                            val rep = songsForAlbum.firstOrNull { !it.artworkUri.isNullOrBlank() } ?: songsForAlbum.firstOrNull()
                                            BentoCard(
                                                modifier = Modifier
                                                    .width(140.dp)
                                                    .clickable { onOpenAlbum(albumTitle, songsForAlbum) }
                                                    .testTag("artist_album_card_$albumTitle"),
                                                backgroundColor = BentoCardSurface
                                            ) {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    if (rep != null) {
                                                        AlbumArtView(
                                                            song = rep,
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .height(104.dp),
                                                            cornerRadius = 12
                                                        )
                                                    }
                                                    Text(
                                                        text = albumTitle,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = BentoTextPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${songsForAlbum.size} track${if (songsForAlbum.size == 1) "" else "s"}",
                                                        fontSize = 11.5.sp,
                                                        color = BentoTextSecondary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 5. All Tracks Section
                        if (artistSongs.isEmpty()) {
                            item(key = "artist_empty", contentType = "empty_state") {
                                BentoCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    backgroundColor = BentoCardSurface
                                ) {
                                    Row(
                                        modifier = Modifier.padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Default.Person, contentDescription = null, tint = BentoPrimary)
                                        Text(
                                            text = "No songs found in your library for $artistName.",
                                            fontSize = 14.sp,
                                            color = BentoTextSecondary
                                        )
                                    }
                                }
                            }
                        } else {
                            item(key = "artist_songs_header", contentType = "section_header") {
                                Text(
                                    text = "Songs (${artistSongs.size})",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextSecondary,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            itemsIndexed(
                                items = artistSongs,
                                key = { idx, song -> "art_song_${song.id}_$idx" },
                                contentType = { _, _ -> "song_item" }
                            ) { _, song ->
                                SongItem(
                                    song = song,
                                    isPlaying = currentPlayingSongId == song.id,
                                    onClick = { onSongClick(song, artistSongs) },
                                    onFavoriteToggle = { onFavoriteToggle(song) },
                                    onMoreClick = { selectedSongForMenu = song }
                                )
                            }
                        }
                    }

                    if (artistSongs.size > 8) {
                        FastScrollbar(
                            listState = listState,
                            totalItems = artistSongs.size + headerCount,
                            headerItemsCount = headerCount,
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
                onPlayNow = { onSongClick(menuSong, artistSongs) },
                onPlayNext = { onPlayNext(menuSong) },
                onAddToQueue = { onAddToQueue(menuSong) },
                onAddToPlaylist = { onAddToPlaylist(menuSong) },
                onGoToAlbum = (onGoToAlbum ?: { s ->
                    val alb = s.displayAlbum.ifBlank { "Unknown Album" }
                    val albSongs = artistSongs.filter { it.displayAlbum.equals(alb, ignoreCase = true) }
                    onOpenAlbum(alb, albSongs.ifEmpty { listOf(s) })
                }).let { cb -> { cb(menuSong) } },
                onGoToArtist = onGoToArtist?.let { cb -> { cb(menuSong) } },
                onFavoriteToggle = { onFavoriteToggle(menuSong) },
                onEditTags = onEditTags?.let { cb -> { cb(menuSong) } },
                onDeleteSong = { onDeleteSong(menuSong) }
            )
        }
    }
}
