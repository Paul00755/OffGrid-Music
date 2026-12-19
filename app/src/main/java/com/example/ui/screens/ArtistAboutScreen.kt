package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Song
import com.example.ui.components.ArtistAvatar
import com.example.ui.components.BentoCard
import com.example.ui.theme.*
import com.example.util.ArtistUtils
import com.example.util.OnlineArtistImageFetcher

@Composable
fun ArtistAboutScreen(
    artistName: String,
    artistSongs: List<Song>,
    onBackClick: () -> Unit,
    onOpenAlbum: (String, List<Song>) -> Unit,
    onOpenArtist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onBackClick() }

    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    var aboutInfo by remember(artistName) { mutableStateOf<OnlineArtistImageFetcher.ArtistAboutInfo?>(null) }
    var isLoading by remember(artistName) { mutableStateOf(true) }
    var reloadKey by remember(artistName) { mutableIntStateOf(0) }

    LaunchedEffect(artistName, reloadKey) {
        isLoading = true
        aboutInfo = OnlineArtistImageFetcher.getArtistAboutInfo(
            context = context,
            artistName = artistName,
            forceRefresh = reloadKey > 0
        )
        isLoading = false
    }

    val distinctAlbums = remember(artistSongs) {
        artistSongs.groupBy { it.displayAlbum.ifBlank { "Unknown Album" } }.toList()
    }
    val collaborators = remember(artistSongs, artistName) {
        ArtistUtils.extractCollaborators(artistSongs, artistName)
    }
    val totalDurationMs = remember(artistSongs) { artistSongs.sumOf { it.durationMs } }
    val durationText = remember(totalDurationMs) {
        val totalMins = (totalDurationMs / 1000L / 60L).coerceAtLeast(0L)
        val hours = totalMins / 60L
        if (hours > 0) "${hours}h ${totalMins % 60L}m" else "$totalMins mins"
    }
    val fallbackArt = remember(artistSongs) {
        artistSongs.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
    }
    val adaptiveMetrics = LocalAdaptiveMetrics.current

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("artist_about_screen"),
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
                                .testTag("artist_about_back_button")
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
                                text = "ABOUT ARTIST",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = BentoPrimary,
                                letterSpacing = 1.2.sp
                            )
                            Text(
                                text = aboutInfo?.artistName?.takeIf { it.isNotBlank() } ?: artistName,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Surface(
                        onClick = { reloadKey++ },
                        shape = CircleShape,
                        color = BentoCardSurface,
                        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("artist_about_refresh_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh artist info",
                                tint = BentoPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = adaptiveMetrics.horizontalPadding,
                        end = adaptiveMetrics.horizontalPadding,
                        top = 4.dp,
                        bottom = 128.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. Portrait & Identity Card
                    item(key = "about_hero") {
                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = BentoCardSurface
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ArtistAvatar(
                                    artistName = artistName,
                                    modifier = Modifier.size(120.dp),
                                    fallbackArtworkUri = aboutInfo?.imageUrl ?: fallbackArt
                                )

                                Text(
                                    text = aboutInfo?.artistName?.takeIf { it.isNotBlank() } ?: artistName,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = BentoTextPrimary
                                )

                                val subtitle = aboutInfo?.subtitle.orEmpty()
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        fontSize = 13.sp,
                                        color = BentoPrimary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                val genres = aboutInfo?.genres.orEmpty()
                                if (genres.isNotEmpty()) {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(genres) { genre ->
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = BentoPrimary.copy(alpha = 0.14f)
                                            ) {
                                                Text(
                                                    text = genre,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = BentoPrimary,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2. Library & Catalog Metrics
                    item(key = "about_stats") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AboutStatCard(
                                icon = Icons.Default.MusicNote,
                                label = "Tracks",
                                value = "${artistSongs.size}",
                                modifier = Modifier.weight(1f)
                            )
                            AboutStatCard(
                                icon = Icons.Default.Album,
                                label = "Albums",
                                value = "${distinctAlbums.size}",
                                modifier = Modifier.weight(1f)
                            )
                            AboutStatCard(
                                icon = Icons.Default.Info,
                                label = "Playtime",
                                value = durationText,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // 3. Biography / Summary Card
                    item(key = "about_biography") {
                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = BentoCardSurface
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Biography",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoTextPrimary
                                )

                                when {
                                    isLoading -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.padding(vertical = 8.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = BentoPrimary
                                            )
                                            Text(
                                                text = "Fetching artist details...",
                                                fontSize = 13.5.sp,
                                                color = BentoTextSecondary
                                            )
                                        }
                                    }
                                    !aboutInfo?.summary.isNullOrBlank() -> {
                                        Text(
                                            text = aboutInfo!!.summary,
                                            fontSize = 14.sp,
                                            lineHeight = 22.sp,
                                            color = BentoTextSecondary
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = "$artistName has ${artistSongs.size} track${if (artistSongs.size == 1) "" else "s"} across ${distinctAlbums.size} album${if (distinctAlbums.size == 1) "" else "s"} in your offline library. Connect to the internet and tap refresh to fetch an online biography.",
                                            fontSize = 14.sp,
                                            lineHeight = 21.sp,
                                            color = BentoTextSecondary
                                        )
                                    }
                                }

                                val sourceUrl = aboutInfo?.sourceUrl?.takeIf { it.startsWith("http") }
                                if (sourceUrl != null) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    OutlinedButton(
                                        onClick = {
                                            try {
                                                uriHandler.openUri(sourceUrl)
                                            } catch (_: Exception) {
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.4f)),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("artist_about_open_source")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Read Full Article",
                                            color = BentoPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. Albums in Library
                    if (distinctAlbums.isNotEmpty()) {
                        item(key = "about_albums") {
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = BentoCardSurface
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = "Albums in Your Library",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoTextPrimary
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(distinctAlbums, key = { "about_alb_${it.first}" }) { (albumTitle, songsForAlbum) ->
                                            Surface(
                                                onClick = {
                                                    onBackClick()
                                                    onOpenAlbum(albumTitle, songsForAlbum)
                                                },
                                                shape = RoundedCornerShape(14.dp),
                                                color = BentoCardDarkPurple,
                                                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Album,
                                                        contentDescription = null,
                                                        tint = BentoPrimary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Text(
                                                        text = albumTitle,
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
                    }

                    // 5. Collaborators
                    if (collaborators.isNotEmpty()) {
                        item(key = "about_collaborators") {
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = BentoCardSurface
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.People,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = "Collaborated With",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoTextPrimary
                                        )
                                    }
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(collaborators, key = { "about_collab_$it" }) { collabName ->
                                            Surface(
                                                onClick = {
                                                    onBackClick()
                                                    onOpenArtist(collabName)
                                                },
                                                shape = RoundedCornerShape(50),
                                                color = BentoCardDarkPurple,
                                                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                            ) {
                                                Text(
                                                    text = collabName,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = BentoTextPrimary,
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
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
        }
    }
}

@Composable
private fun AboutStatCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    BentoCard(
        modifier = modifier,
        backgroundColor = BentoCardSurface
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = BentoPrimary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = value,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
                color = BentoTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = label,
                fontSize = 11.sp,
                color = BentoTextSecondary
            )
        }
    }
}
