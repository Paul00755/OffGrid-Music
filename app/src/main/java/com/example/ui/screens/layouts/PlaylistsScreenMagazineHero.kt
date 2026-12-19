package com.example.ui.screens.layouts

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Playlist
import com.example.data.model.SmartPlaylist
import com.example.data.model.Song
import com.example.ui.components.FastScrollbar
import com.example.ui.components.PlaylistCover
import com.example.ui.components.SmartPlaylistCover
import com.example.ui.components.toCoverPlaylist
import com.example.ui.theme.*
import com.example.util.HapticUtils
import java.util.Locale

@Composable
fun PlaylistsScreenMagazineHero(
    playlists: List<Playlist>,
    mostPlayedPlaylists: List<Playlist> = emptyList(),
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
    onBackClick: (() -> Unit)? = null,
    onOpenSearch: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    // Order all playlists in Magazine Hero strictly by Most Played rank first;
    // for playlists not played even once, arrange by track count descending then playlist name ascending.
    val rankedPlaylists = remember(mostPlayedPlaylists, playlists) {
        if (playlists.isEmpty()) {
            emptyList()
        } else {
            val playRankMap = mostPlayedPlaylists.withIndex().associate { (idx, pl) -> pl.id to idx }
            val played = playlists.filter { playRankMap.containsKey(it.id) }
                .sortedBy { playRankMap[it.id] ?: Int.MAX_VALUE }
            val unplayed = playlists.filterNot { playRankMap.containsKey(it.id) }
                .sortedWith(compareByDescending<Playlist> { it.songCount }.thenBy { it.name.lowercase() })
            played + unplayed
        }
    }

    val featuredPlaylist = remember(rankedPlaylists) {
        rankedPlaylists.firstOrNull()
    }
    val isMostPlayedSpotlight = remember(mostPlayedPlaylists, featuredPlaylist) {
        featuredPlaylist != null && mostPlayedPlaylists.any { it.id == featuredPlaylist.id }
    }
    val otherPlaylists = remember(rankedPlaylists) {
        if (rankedPlaylists.size <= 1) emptyList()
        else rankedPlaylists.drop(1)
    }

    fun formatDuration(ms: Long): String {
        val mins = (ms / (1000 * 60)).coerceAtLeast(0L)
        return if (mins >= 60) "${String.format(Locale.US, "%.1f", mins / 60.0)} hrs" else "$mins mins"
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .testTag("magazine_hero_list"),
            contentPadding = PaddingValues(top = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. Editorial Masthead Header
            item(key = "magazine_hero_header", contentType = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (onBackClick != null) {
                                Surface(
                                    onClick = onBackClick,
                                    shape = CircleShape,
                                    color = BentoCardSurface.copy(alpha = 0.7f),
                                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Back",
                                            tint = BentoTextPrimary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }

                            Column {
                                Text(
                                    text = "EDITORIAL ISSUE • CURATED ANTHOLOGY",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = BentoPrimary,
                                    letterSpacing = 1.6.sp
                                )
                                Text(
                                    text = "The Record",
                                    fontSize = 26.sp,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Black,
                                    color = BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (onOpenSearch != null) {
                                Surface(
                                    onClick = onOpenSearch,
                                    shape = CircleShape,
                                    color = BentoCardSurface.copy(alpha = 0.75f),
                                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Search, contentDescription = "Search", tint = BentoTextPrimary, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                            if (onImportM3u != null) {
                                Surface(
                                    onClick = onImportM3u,
                                    shape = CircleShape,
                                    color = BentoCardSurface.copy(alpha = 0.75f),
                                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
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
                                color = BentoCardSurface.copy(alpha = 0.75f),
                                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = "Smart Playlist", tint = BentoPrimary, modifier = Modifier.size(17.dp))
                                }
                            }
                            Surface(
                                onClick = onCreatePlaylist,
                                shape = CircleShape,
                                color = BentoPrimary,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Add, contentDescription = "New Playlist", tint = BentoOnPrimary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = BentoBorder.copy(alpha = 0.45f)
                    )
                }
            }

            // 2. Full-Bleed Magazine Cover Story (Most Played Playlist Spotlight on Top)
            if (featuredPlaylist != null) {
                item(key = "magazine_hero_featured_${featuredPlaylist.id}", contentType = "hero") {
                    var heroMenuExpanded by remember { mutableStateOf(false) }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(356.dp)
                            .clip(RoundedCornerShape(34.dp))
                            .border(
                                1.dp,
                                Brush.linearGradient(
                                    listOf(
                                        BentoPrimary.copy(alpha = 0.55f),
                                        Color.White.copy(alpha = 0.14f)
                                    )
                                ),
                                RoundedCornerShape(34.dp)
                            )
                            .clickable { onPlaylistClick(featuredPlaylist) }
                    ) {
                        // Blurred atmospheric cover backdrop
                        PlaylistCover(
                            playlist = featuredPlaylist,
                            modifier = Modifier
                                .fillMaxSize()
                                .blur(26.dp),
                            cornerRadius = 34
                        )

                        // Deep magazine gradient overlay
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0.0f to Color.Black.copy(alpha = 0.42f),
                                            0.45f to BentoCardDarkPurple.copy(alpha = 0.72f),
                                            1.0f to Color.Black.copy(alpha = 0.94f)
                                        )
                                    )
                                )
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(22.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            // Top Row: Spotlight Badge + Options Menu
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = BentoPrimary.copy(alpha = 0.24f),
                                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.6f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.LocalFireDepartment,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = if (isMostPlayedSpotlight) "MOST PLAYED • COVER STORY" else "COVER STORY • SPOTLIGHT",
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            letterSpacing = 1.1.sp
                                        )
                                    }
                                }

                                Box {
                                    Surface(
                                        onClick = { heroMenuExpanded = true },
                                        shape = CircleShape,
                                        color = Color.White.copy(alpha = 0.14f),
                                        modifier = Modifier
                                            .size(34.dp)
                                            .testTag("magazine_hero_featured_options")
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.MoreHoriz,
                                                contentDescription = "Playlist Options",
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    if (heroMenuExpanded) {
                                        com.example.ui.screens.PlaylistActionSheet(
                                            playlist = featuredPlaylist,
                                            onDismiss = { heroMenuExpanded = false },
                                            onOpenPlaylist = { onPlaylistClick(featuredPlaylist) },
                                            onPlayNow = { onPlayNow(featuredPlaylist) },
                                            onPlayNext = { onPlayNext(featuredPlaylist) },
                                            onAddToQueue = { onAddToQueue(featuredPlaylist) },
                                            onRename = { onRenamePlaylist(featuredPlaylist) },
                                            onChangeCover = { onUpdatePlaylistArtwork(featuredPlaylist) },
                                            onRemoveCover = if (featuredPlaylist.artworkUri != null) {
                                                { onRemovePlaylistArtwork(featuredPlaylist) }
                                            } else null,
                                            onExportPlaylist = { onExportPlaylist(featuredPlaylist) },
                                            onDelete = { onDeletePlaylist(featuredPlaylist) }
                                        )
                                    }
                                }
                            }

                            // Center Hero Feature: Circular Vinyl/Cover Medallion + Editorial Headline
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    // Outer glowing halo ring
                                    Box(
                                        modifier = Modifier
                                            .size(116.dp)
                                            .clip(RoundedCornerShape(30.dp))
                                            .background(
                                                Brush.sweepGradient(
                                                    listOf(
                                                        BentoPrimary.copy(alpha = 0.65f),
                                                        Color.White.copy(alpha = 0.15f),
                                                        BentoPrimary.copy(alpha = 0.65f)
                                                    )
                                                )
                                            )
                                    )
                                    PlaylistCover(
                                        playlist = featuredPlaylist,
                                        modifier = Modifier
                                            .size(110.dp)
                                            .clip(RoundedCornerShape(28.dp)),
                                        cornerRadius = 28
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "VOL. 01 • TOP ROTATION",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoPrimary,
                                        letterSpacing = 1.4.sp
                                    )
                                    Text(
                                        text = featuredPlaylist.name,
                                        fontSize = 24.sp,
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Black,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = 28.sp
                                    )
                                    Text(
                                        text = "${featuredPlaylist.songCount} Tracks  •  ${formatDuration(featuredPlaylist.totalDurationMs)}",
                                        fontSize = 12.sp,
                                        fontStyle = FontStyle.Italic,
                                        color = Color.White.copy(alpha = 0.78f)
                                    )
                                }
                            }

                            // Bottom Capsule Actions: Play Cover Story + Play Next + Add to Queue
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        if (featuredPlaylist.songCount <= 0) {
                                            Toast.makeText(context, "Playlist is empty", Toast.LENGTH_SHORT).show()
                                        }
                                        onPlayNow(featuredPlaylist)
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = BentoPrimary,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .testTag("magazine_hero_play_now")
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = BentoOnPrimary, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Play Cover Story",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = BentoOnPrimary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            if (featuredPlaylist.songCount <= 0) {
                                                Toast.makeText(context, "Playlist is empty", Toast.LENGTH_SHORT).show()
                                            }
                                            onPlayNext(featuredPlaylist)
                                        },
                                        shape = RoundedCornerShape(50),
                                        color = Color.White.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp)
                                            .testTag("magazine_hero_play_next")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 10.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "Play Next",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            if (featuredPlaylist.songCount <= 0) {
                                                Toast.makeText(context, "Playlist is empty", Toast.LENGTH_SHORT).show()
                                            }
                                            onAddToQueue(featuredPlaylist)
                                        },
                                        shape = RoundedCornerShape(50),
                                        color = Color.White.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp)
                                            .testTag("magazine_hero_add_to_queue")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 10.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "Add to Queue",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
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
                }
            } else {
                // Empty state when no playlists exist yet
                item(key = "magazine_empty_state") {
                    Surface(
                        shape = RoundedCornerShape(30.dp),
                        color = BentoCardSurface.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCreatePlaylist() }
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(44.dp))
                            Text("Publish Your First Editorial Issue", fontSize = 17.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = BentoTextPrimary)
                            Text("Tap + to curate a playlist or import an .M3U collection.", fontSize = 12.5.sp, color = BentoTextSecondary)
                        }
                    }
                }
            }

            // 3. Editorial Smart Playlists (Normal Editorial Playlist Cards with Cover Art & SMART badge)
            if (smartPlaylists.isNotEmpty()) {
                item(key = "magazine_smart_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "SMART EDITIONS • ${smartPlaylists.size}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = BentoTextPrimary,
                                    letterSpacing = 1.2.sp
                                )
                            }
                            Text(
                                text = "+ New Smart",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoPrimary,
                                modifier = Modifier.clickable { onCreateSmartPlaylist() }
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = BentoBorder.copy(alpha = 0.45f))
                    }
                }
                itemsIndexed(smartPlaylists, key = { idx, sm -> "mag_smart_${sm.id}_$idx" }, contentType = { _, _ -> "magazine_smart_playlist_row" }) { idx, smart ->
                    val matchedSongs = remember(smart, allSongs) { smart.filterSongs(allSongs) }
                    val coverPlaylist = remember(smart, matchedSongs) { smart.toCoverPlaylist(matchedSongs) }
                    var smartMenuExpanded by remember { mutableStateOf(false) }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSmartPlaylistClick(smart) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d", idx + 1),
                                fontSize = 18.sp,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Light,
                                color = BentoPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.width(28.dp)
                            )

                            SmartPlaylistCover(
                                smartPlaylist = smart,
                                matchedSongs = matchedSongs,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(20.dp)),
                                cornerRadius = 20
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Text(
                                        text = "SMART EDITION",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = BentoPrimary,
                                        letterSpacing = 1.1.sp
                                    )
                                }
                                Text(
                                    text = smart.name,
                                    fontSize = 16.5.sp,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${coverPlaylist.songCount} tracks  •  ${formatDuration(coverPlaylist.totalDurationMs)}",
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary
                                )
                            }

                            Surface(
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    onPlaySmartPlaylist(smart)
                                },
                                shape = CircleShape,
                                color = BentoPrimary.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.45f)),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = BentoPrimary, modifier = Modifier.size(20.dp))
                                }
                            }

                            Box {
                                IconButton(
                                    onClick = { smartMenuExpanded = true },
                                    modifier = Modifier
                                        .size(32.dp)
                                        .testTag("magazine_smart_playlist_options_${smart.id}")
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = BentoTextSecondary, modifier = Modifier.size(18.dp))
                                }
                                if (smartMenuExpanded) {
                                    com.example.ui.screens.PlaylistActionSheet(
                                        playlist = coverPlaylist,
                                        coverSongs = matchedSongs,
                                        isSmartPlaylist = true,
                                        onDismiss = { smartMenuExpanded = false },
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

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = BentoBorder.copy(alpha = 0.28f),
                            modifier = Modifier.padding(start = 42.dp)
                        )
                    }
                }
            }

            // 4. Unboxed Editorial Archive Stream (Frameless Magazine Index with Hairline Rules)
            if (otherPlaylists.isNotEmpty()) {
                item(key = "magazine_all_collections_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "BACK ISSUES • ARCHIVE INDEX",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = BentoTextSecondary,
                                letterSpacing = 1.4.sp
                            )
                            Text(
                                text = "${otherPlaylists.size} Volumes",
                                fontSize = 11.5.sp,
                                fontStyle = FontStyle.Italic,
                                color = BentoTextSecondary
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = BentoBorder.copy(alpha = 0.45f))
                    }
                }
                itemsIndexed(otherPlaylists, key = { _, it -> it.id }, contentType = { _, _ -> "magazine_playlist_card" }) { index, playlist ->
                    var menuExpanded by remember { mutableStateOf(false) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPlaylistClick(playlist) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text(
                                text = "%02d".format(index + 2),
                                fontSize = 18.sp,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Light,
                                color = BentoPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.width(28.dp)
                            )

                            PlaylistCover(
                                playlist = playlist,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(20.dp)),
                                cornerRadius = 20
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "VOLUME %02d".format(index + 2),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = BentoPrimary,
                                    letterSpacing = 1.2.sp
                                )
                                Text(
                                    text = playlist.name,
                                    fontSize = 16.5.sp,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${playlist.songCount} tracks  •  ${formatDuration(playlist.totalDurationMs)}",
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary
                                )
                            }

                            Surface(
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    onPlayNow(playlist)
                                },
                                shape = CircleShape,
                                color = BentoPrimary.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.45f)),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = BentoPrimary, modifier = Modifier.size(20.dp))
                                }
                            }

                            Box {
                                IconButton(
                                    onClick = { menuExpanded = true },
                                    modifier = Modifier
                                        .size(32.dp)
                                        .testTag("magazine_playlist_options_${playlist.id}")
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = BentoTextSecondary, modifier = Modifier.size(18.dp))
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

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = BentoBorder.copy(alpha = 0.28f),
                            modifier = Modifier.padding(start = 42.dp)
                        )
                    }
                }
            }
        }
    }
}
