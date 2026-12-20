package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Song
import com.example.ui.theme.*
import com.example.util.AbLoopState
import com.example.util.HapticUtils
import com.example.util.SonicDnaMatch
import com.example.util.SonicStudioEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val BOOKMARK_PRESETS = listOf(
    "Intro",
    "Beat Drop",
    "Chorus",
    "Guitar Solo",
    "Bridge",
    "Outro"
)

private const val SONIC_SHEET_HALF_FRACTION = 0.56f
private const val SONIC_SHEET_FULL_FRACTION = 0.92f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SonicStudioBottomSheet(
    song: Song,
    durationMs: Long,
    fallbackPositionMs: Long,
    playbackPositionFlow: StateFlow<Long>?,
    candidateSongs: List<Song>,
    onSeekTo: (Long) -> Unit,
    onLaunchSonicDnaRadio: (List<Song>) -> Unit,
    onPlaySong: ((Song) -> Unit)? = null,
    onPlayNext: ((Song) -> Unit)? = null,
    onAddToQueue: ((Song) -> Unit)? = null,
    onToggleFavorite: ((Song) -> Unit)? = null,
    onAddToPlaylist: ((Song) -> Unit)? = null,
    onEditTags: ((Song) -> Unit)? = null,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val posState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = fallbackPositionMs)
    val currentPosMs by remember(posState, fallbackPositionMs, durationMs) {
        derivedStateOf {
            val raw = posState?.value ?: fallbackPositionMs
            if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
        }
    }
    val currentSecond = currentPosMs / 1000L
    val formattedCurrentTime = remember(currentSecond) {
        String.format(Locale.US, "%d:%02d", currentSecond / 60L, currentSecond % 60L)
    }

    val abLoopState by SonicStudioEngine.abLoopState.collectAsStateWithLifecycle()
    val bookmarkVersion = SonicStudioEngine.bookmarksUpdateSignal.longValue
    val songBookmarks = remember(song.id, bookmarkVersion) {
        SonicStudioEngine.getBookmarks(context, song.id)
    }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = A-B Loop & Pins, 1 = Sonic DNA Radio
    var customBookmarkLabel by remember { mutableStateOf("") }

    var lyricsBySongId by remember(song.id) { mutableStateOf(SonicStudioEngine.getCachedLyricsMap()) }
    var audioSignaturesBySongId by remember(song.id) { mutableStateOf<Map<Long, com.example.util.SonicAudioSignature>>(emptyMap()) }
    var isAnalyzingFeel by remember(song.id) { mutableStateOf(false) }

    // Defer Room lyrics scan & MediaCodec vocal fingerprinting until user actually opens the Sonic DNA tab
    // so opening A-B Loop & Pins is instant and zero-jank.
    LaunchedEffect(song.id, candidateSongs.size, selectedTab) {
        if (selectedTab != 1) return@LaunchedEffect
        isAnalyzingFeel = true
        try {
            val (loadedLyrics, loadedSigs) = withContext(Dispatchers.IO) {
                val lyricsMap = if (SonicStudioEngine.isLyricsCacheFresh()) {
                    SonicStudioEngine.getCachedLyricsMap()
                } else {
                    val fresh = HashMap<Long, String>()
                    try {
                        val entities = com.example.data.local.AppDatabase.getInstance(context)
                            .lyricsDao()
                            .getAllLyricsOnce()
                        for (e in entities) {
                            val combined = buildString {
                                if (!e.plainLyrics.isNullOrBlank()) append(e.plainLyrics).append(' ')
                                if (!e.syncedLyricsJson.isNullOrBlank()) append(e.syncedLyricsJson)
                            }.trim()
                            if (combined.isNotEmpty()) {
                                fresh[e.songId] = combined
                            }
                        }
                        SonicStudioEngine.updateCachedLyricsMap(fresh)
                    } catch (_: Throwable) {}
                    fresh
                }

                val sigMap = HashMap<Long, com.example.util.SonicAudioSignature>()
                try {
                    SonicStudioEngine.extractOrGetAudioSignature(context, song)?.let {
                        sigMap[song.id] = it
                    }
                    // Diverse candidate pool: top metadata/mood matches + evenly sampled library picks
                    val moodTop = SonicStudioEngine.buildSonicDnaRadioQueue(
                        seedSong = song,
                        candidateSongs = candidateSongs,
                        maxTracks = 30,
                        lyricsBySongId = lyricsMap
                    ).map { it.song }
                    val pool = LinkedHashSet<Song>(moodTop)
                    if (candidateSongs.size > 30) {
                        val step = (candidateSongs.size / 20).coerceAtLeast(1)
                        var idx = 0
                        while (idx < candidateSongs.size && pool.size < 50) {
                            val s = candidateSongs[idx]
                            if (s.id != song.id) pool.add(s)
                            idx += step
                        }
                    }
                    for (cand in pool) {
                        if (cand.id == song.id) continue
                        SonicStudioEngine.extractOrGetAudioSignature(context, cand)?.let {
                            sigMap[cand.id] = it
                        }
                    }
                } catch (_: Throwable) {}

                lyricsMap to sigMap
            }
            lyricsBySongId = loadedLyrics
            audioSignaturesBySongId = loadedSigs
        } finally {
            isAnalyzingFeel = false
        }
    }

    val detectedSeedFeel = remember(song, lyricsBySongId, audioSignaturesBySongId, selectedTab) {
        if (selectedTab != 1) null else SonicStudioEngine.describeSeedFeel(
            seedSong = song,
            lyricText = lyricsBySongId[song.id],
            audioSignature = audioSignaturesBySongId[song.id]
        )
    }

    val dnaMatches = remember(song.id, candidateSongs, lyricsBySongId, audioSignaturesBySongId, selectedTab) {
        if (selectedTab != 1) emptyList() else SonicStudioEngine.buildSonicDnaRadioQueue(
            seedSong = song,
            candidateSongs = candidateSongs,
            maxTracks = 25,
            lyricsBySongId = lyricsBySongId,
            audioSignaturesBySongId = audioSignaturesBySongId
        )
    }

    val metrics = LocalAdaptiveMetrics.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenHeightDp = configuration.screenHeightDp.coerceAtLeast(520).dp
    val screenHeightPx = with(density) { screenHeightDp.toPx() }.coerceAtLeast(1f)
    val sheetScope = rememberCoroutineScope()

    // Smooth draggable sheet fraction: holds smoothly between half-screen (56%) and expanded full-screen (92%)
    var isDraggingSheet by remember { mutableStateOf(false) }
    var targetSheetFraction by remember { mutableFloatStateOf(SONIC_SHEET_HALF_FRACTION) }
    val animatedSheetFraction by animateFloatAsState(
        targetValue = targetSheetFraction,
        animationSpec = spring(dampingRatio = 0.88f, stiffness = 480f),
        label = "sonicSheetFraction"
    )
    val effectiveSheetFraction = if (isDraggingSheet) targetSheetFraction else animatedSheetFraction
    val sheetHeightDp = (screenHeightDp * effectiveSheetFraction).coerceIn(320.dp, screenHeightDp * 0.94f)
    val isExpandedSheet = targetSheetFraction >= 0.78f

    // Adaptive light/dark palette for crisp readability on both themes
    val isLightSurface = BentoCardSurface.luminance() > 0.5f
    val studioAccent = if (isLightSurface) Color(0xFF007A8A) else Color(0xFF00E5FF)
    val studioAccentContainer = if (isLightSurface) {
        Color(0xFF007A8A).copy(alpha = 0.13f)
    } else {
        Color(0xFF00E5FF).copy(alpha = 0.16f)
    }
    val onStudioAccent = if (isLightSurface) Color.White else Color(0xFF06151F)
    val goldAccent = if (isLightSurface) Color(0xFFB45309) else Color(0xFFFFD54F)
    val goldContainer = if (isLightSurface) {
        Color(0xFFB45309).copy(alpha = 0.12f)
    } else {
        Color(0xFFFFD54F).copy(alpha = 0.16f)
    }
    val innerSurfaceColor = if (isLightSurface) {
        Color.White.copy(alpha = 0.76f)
    } else {
        BentoCardDarkPurple
    }
    val innerBorderColor = if (isLightSurface) {
        BentoBorder.copy(alpha = 0.65f)
    } else {
        Color.White.copy(alpha = 0.10f)
    }
    val neutralButtonBg = if (isLightSurface) {
        BentoCardDarkPurple.copy(alpha = 0.90f)
    } else {
        Color.White.copy(alpha = 0.09f)
    }
    val handleColor = if (isLightSurface) {
        BentoTextSecondary.copy(alpha = 0.58f)
    } else {
        Color.White.copy(alpha = 0.36f)
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismissSmoothly: () -> Unit = {
        sheetScope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
        }
    }
    val sheetDragModifier = Modifier.pointerInput(screenHeightPx) {
        var cumulativeDragPx = 0f
        detectVerticalDragGestures(
            onDragStart = {
                isDraggingSheet = true
                cumulativeDragPx = 0f
            },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                cumulativeDragPx += dragAmount
                val nextFraction = (targetSheetFraction - (dragAmount / screenHeightPx))
                    .coerceIn(0.28f, SONIC_SHEET_FULL_FRACTION)
                targetSheetFraction = nextFraction
            },
            onDragEnd = {
                isDraggingSheet = false
                when {
                    targetSheetFraction < 0.40f || (targetSheetFraction < 0.47f && cumulativeDragPx > 80f) -> {
                        dismissSmoothly()
                    }
                    cumulativeDragPx < -45f -> targetSheetFraction = SONIC_SHEET_FULL_FRACTION
                    cumulativeDragPx > 45f -> targetSheetFraction = SONIC_SHEET_HALF_FRACTION
                    targetSheetFraction >= 0.74f -> targetSheetFraction = SONIC_SHEET_FULL_FRACTION
                    else -> targetSheetFraction = SONIC_SHEET_HALF_FRACTION
                }
            },
            onDragCancel = {
                isDraggingSheet = false
                targetSheetFraction = if (targetSheetFraction >= 0.74f) {
                    SONIC_SHEET_FULL_FRACTION
                } else {
                    SONIC_SHEET_HALF_FRACTION
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = metrics.sheetContentMaxWidth,
        containerColor = BentoCardSurface,
        scrimColor = Color.Black.copy(alpha = 0.64f),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = metrics.sheetContentMaxWidth)
                .height(sheetHeightDp)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = metrics.horizontalPadding)
                .padding(bottom = if (metrics.isShortScreen) 10.dp else 14.dp)
                .testTag("sonic_studio_sheet_root")
        ) {
            // Sleek interactive drag handle AND header area both support dragging UP to expand
            // smoothly to full screen, or DOWN to snap to half / dismiss.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .testTag("sonic_studio_drag_handle")
                    .then(sheetDragModifier)
                    .pointerInput(Unit) {
                        detectTapGestures {
                            HapticUtils.performClickHaptic(context)
                            targetSheetFraction = if (targetSheetFraction >= 0.74f) {
                                SONIC_SHEET_HALF_FRACTION
                            } else {
                                SONIC_SHEET_FULL_FRACTION
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(if (isDraggingSheet) 54.dp else 42.dp)
                        .height(4.5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (isDraggingSheet) studioAccent else handleColor)
                )
            }

            // Header (dragging up/down anywhere on the title/subtitle area also resizes smoothly)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(sheetDragModifier)
                    .testTag("sonic_studio_header_drag_area"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(studioAccentContainer)
                            .border(1.dp, studioAccent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Sonic Studio",
                            tint = studioAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sonic Studio & DNA",
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${song.displayTitle} • $formattedCurrentTime",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = BentoPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            targetSheetFraction = if (isExpandedSheet) SONIC_SHEET_HALF_FRACTION else SONIC_SHEET_FULL_FRACTION
                        },
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(neutralButtonBg)
                            .testTag("sonic_studio_expand_toggle")
                    ) {
                        Icon(
                            imageVector = if (isExpandedSheet) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                            contentDescription = if (isExpandedSheet) "Half screen" else "Expand sheet",
                            tint = BentoTextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    IconButton(
                        onClick = dismissSmoothly,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(neutralButtonBg)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Sonic Studio",
                            tint = BentoTextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Mode Selector Pill Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(BentoCardDarkPurple)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val tabs = listOf(
                    "A–B Loop & Pins" to Icons.Default.Repeat,
                    "Sonic DNA Radio" to Icons.Default.Radar
                )
                tabs.forEachIndexed { idx, (title, icon) ->
                    val isSelected = selectedTab == idx
                    Surface(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            selectedTab = idx
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) BentoPrimary else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .testTag(if (idx == 0) "sonic_tab_loop_pins" else "sonic_tab_dna_radio")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isSelected) BentoOnPrimary else BentoTextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = title,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) BentoOnPrimary else BentoTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (selectedTab == 0) {
                // TAB 0: Upgraded A–B Loop & Bookmarks (scrollable to fit smoothly in half OR expanded sheet)
                val effectiveDurationMs = remember(durationMs, song.durationMs) {
                    if (durationMs > 0L) durationMs else song.durationMs.coerceAtLeast(0L)
                }
                val formattedMaxDuration = remember(effectiveDurationMs) {
                    if (effectiveDurationMs > 0L) SonicStudioEngine.formatDurationMs(effectiveDurationMs) else "--:--"
                }
                val isLoopForThisSong = abLoopState.songId == song.id
                val pointAText = if (isLoopForThisSong) abLoopState.formatPoint(abLoopState.startMs) else "--:--"
                val pointBText = if (isLoopForThisSong) abLoopState.formatPoint(abLoopState.endMs) else "--:--"
                val currentLoopCount = abLoopState.maxLoopCount.coerceIn(
                    AbLoopState.MIN_LOOP_COUNT,
                    AbLoopState.MAX_LOOP_COUNT
                )

                var manualPointAInput by remember(song.id, abLoopState.startMs, isLoopForThisSong) {
                    mutableStateOf(
                        if (isLoopForThisSong && abLoopState.startMs != null) {
                            abLoopState.formatPoint(abLoopState.startMs)
                        } else ""
                    )
                }
                var manualPointBInput by remember(song.id, abLoopState.endMs, isLoopForThisSong) {
                    mutableStateOf(
                        if (isLoopForThisSong && abLoopState.endMs != null) {
                            abLoopState.formatPoint(abLoopState.endMs)
                        } else ""
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = innerSurfaceColor,
                        border = BorderStroke(
                            1.dp,
                            if (isLoopForThisSong && abLoopState.isActive) studioAccent.copy(alpha = 0.65f)
                            else innerBorderColor
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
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
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(studioAccentContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Loop,
                                            contentDescription = null,
                                            tint = studioAccent,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Precision A–B Section Looper",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = BentoTextPrimary
                                        )
                                        val statusText = when {
                                            isLoopForThisSong && abLoopState.isActive ->
                                                "Looping ${abLoopState.completedLoops}/${currentLoopCount} • Max $formattedMaxDuration"
                                            isLoopForThisSong && abLoopState.isLoopCountExhausted ->
                                                "Finished ${currentLoopCount}x loops • Playing normally"
                                            else ->
                                                "Track length: $formattedMaxDuration • Default 3x (Max 15x)"
                                        }
                                        Text(
                                            text = statusText,
                                            fontSize = 11.sp,
                                            fontWeight = if (isLoopForThisSong && abLoopState.isActive) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isLoopForThisSong && abLoopState.isActive) studioAccent else BentoTextSecondary
                                        )
                                    }
                                }
                                if (isLoopForThisSong && (abLoopState.startMs != null || abLoopState.endMs != null)) {
                                    TextButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            SonicStudioEngine.clearAbLoop()
                                            manualPointAInput = ""
                                            manualPointBInput = ""
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text("Clear", fontSize = 11.5.sp, color = BentoAccentPinkText, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            // Visual A–B Loop Range Timeline
                            if (effectiveDurationMs > 0L) {
                                val safeDur = effectiveDurationMs.toFloat().coerceAtLeast(1f)
                                val startFrac = if (isLoopForThisSong) abLoopState.startMs?.let { (it / safeDur).coerceIn(0f, 1f) } else null
                                val endFrac = if (isLoopForThisSong) abLoopState.endMs?.let { (it / safeDur).coerceIn(0f, 1f) } else null
                                val playFrac = (currentPosMs / safeDur).coerceIn(0f, 1f)
                                val railColor = if (isLightSurface) Color(0xFF0F172A).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.14f)
                                val endMarkerColor = BentoPrimary

                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(14.dp)
                                        .clip(RoundedCornerShape(50))
                                ) {
                                    val midY = size.height / 2f
                                    drawRoundRect(
                                        color = railColor,
                                        topLeft = Offset(0f, midY - 3f),
                                        size = Size(size.width, 6f),
                                        cornerRadius = CornerRadius(3f, 3f)
                                    )
                                    if (startFrac != null && endFrac != null && endFrac > startFrac) {
                                        drawRoundRect(
                                            color = studioAccent.copy(alpha = 0.72f),
                                            topLeft = Offset(startFrac * size.width, midY - 4f),
                                            size = Size((endFrac - startFrac) * size.width, 8f),
                                            cornerRadius = CornerRadius(4f, 4f)
                                        )
                                    }
                                    startFrac?.let {
                                        drawCircle(color = studioAccent, radius = 5.5f, center = Offset(it * size.width, midY))
                                    }
                                    endFrac?.let {
                                        drawCircle(color = endMarkerColor, radius = 5.5f, center = Offset(it * size.width, midY))
                                    }
                                    drawCircle(
                                        color = if (isLightSurface) Color(0xFF0F172A) else Color.White,
                                        radius = 4f,
                                        center = Offset(playFrac * size.width, midY)
                                    )
                                }
                            }

                            // Live Capture Buttons (high contrast in both light & dark modes)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val hasA = isLoopForThisSong && abLoopState.startMs != null
                                val hasB = isLoopForThisSong && abLoopState.endMs != null
                                Button(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        val nowPos = posState?.value ?: fallbackPositionMs
                                        SonicStudioEngine.setLoopPointA(song.id, nowPos, effectiveDurationMs)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (hasA) studioAccentContainer else neutralButtonBg,
                                        contentColor = if (hasA) studioAccent else BentoTextPrimary
                                    ),
                                    border = BorderStroke(1.dp, if (hasA) studioAccent.copy(alpha = 0.7f) else innerBorderColor),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("set_loop_point_a_button")
                                ) {
                                    Text(
                                        text = "Set A ($pointAText)",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }

                                Button(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        val nowPos = posState?.value ?: fallbackPositionMs
                                        val ok = SonicStudioEngine.setLoopPointB(song.id, nowPos, effectiveDurationMs)
                                        if (!ok) {
                                            Toast.makeText(context, "Point B must be after Point A", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (hasB) studioAccentContainer else neutralButtonBg,
                                        contentColor = if (hasB) studioAccent else BentoTextPrimary
                                    ),
                                    border = BorderStroke(1.dp, if (hasB) studioAccent.copy(alpha = 0.7f) else innerBorderColor),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("set_loop_point_b_button")
                                ) {
                                    Text(
                                        text = "Set B ($pointBText)",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }

                            // Manual Point A & Point B Entry Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = manualPointAInput,
                                    onValueChange = { if (it.length <= 9) manualPointAInput = it },
                                    singleLine = true,
                                    placeholder = { Text("0:00", fontSize = 11.5.sp, color = BentoTextSecondary) },
                                    label = { Text("Point A", fontSize = 10.5.sp) },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = studioAccent,
                                        unfocusedBorderColor = innerBorderColor,
                                        focusedTextColor = BentoTextPrimary,
                                        unfocusedTextColor = BentoTextPrimary,
                                        focusedLabelColor = studioAccent,
                                        unfocusedLabelColor = BentoTextSecondary
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("manual_point_a_input")
                                )

                                OutlinedTextField(
                                    value = manualPointBInput,
                                    onValueChange = { if (it.length <= 9) manualPointBInput = it },
                                    singleLine = true,
                                    placeholder = { Text(formattedMaxDuration, fontSize = 11.5.sp, color = BentoTextSecondary) },
                                    label = { Text("Point B", fontSize = 10.5.sp) },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = studioAccent,
                                        unfocusedBorderColor = innerBorderColor,
                                        focusedTextColor = BentoTextPrimary,
                                        unfocusedTextColor = BentoTextPrimary,
                                        focusedLabelColor = studioAccent,
                                        unfocusedLabelColor = BentoTextSecondary
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("manual_point_b_input")
                                )

                                Button(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        val parsedA = if (manualPointAInput.isNotBlank()) {
                                            SonicStudioEngine.parseTimestampToMs(manualPointAInput)
                                        } else {
                                            if (isLoopForThisSong) abLoopState.startMs else 0L
                                        }
                                        val parsedB = if (manualPointBInput.isNotBlank()) {
                                            SonicStudioEngine.parseTimestampToMs(manualPointBInput)
                                        } else {
                                            if (isLoopForThisSong) abLoopState.endMs else null
                                        }

                                        if (manualPointAInput.isNotBlank() && parsedA == null) {
                                            Toast.makeText(context, "Enter Point A as m:ss (e.g. 0:30)", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if (manualPointBInput.isNotBlank() && parsedB == null) {
                                            Toast.makeText(context, "Enter Point B as m:ss (e.g. 1:15)", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if (effectiveDurationMs > 0L) {
                                            if ((parsedA != null && parsedA > effectiveDurationMs) ||
                                                (parsedB != null && parsedB > effectiveDurationMs)
                                            ) {
                                                Toast.makeText(
                                                    context,
                                                    "Clamped to track duration ($formattedMaxDuration)",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }

                                        val result = SonicStudioEngine.setManualLoopPoints(
                                            songId = song.id,
                                            rawStartMs = parsedA,
                                            rawEndMs = parsedB,
                                            durationMs = effectiveDurationMs,
                                            loopCount = currentLoopCount
                                        )
                                        if (!result.success) {
                                            Toast.makeText(
                                                context,
                                                result.errorMessage ?: "Point B must be after Point A",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            manualPointAInput = result.state.formatPoint(result.state.startMs)
                                            manualPointBInput = if (result.state.endMs != null) {
                                                result.state.formatPoint(result.state.endMs)
                                            } else ""
                                            result.state.startMs?.let { startTarget ->
                                                val curPos = posState?.value ?: fallbackPositionMs
                                                val endTarget = result.state.endMs
                                                if (curPos < startTarget || (endTarget != null && curPos >= endTarget)) {
                                                    onSeekTo(startTarget)
                                                }
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = studioAccent,
                                        contentColor = onStudioAccent
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .height(50.dp)
                                        .testTag("apply_manual_loop_points_button")
                                ) {
                                    Text(
                                        text = "Set",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                            }

                            // Non-overlapping Loop Repeat Count Header + Full-Width Controls Row
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Loop Repeat Count: ${currentLoopCount}x",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BentoTextPrimary
                                    )
                                    Text(
                                        text = "Resumes normal after ${currentLoopCount}x",
                                        fontSize = 10.5.sp,
                                        color = BentoTextSecondary
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            onClick = {
                                                if (currentLoopCount > AbLoopState.MIN_LOOP_COUNT) {
                                                    HapticUtils.performClickHaptic(context)
                                                    SonicStudioEngine.setLoopCount(currentLoopCount - 1)
                                                }
                                            },
                                            shape = RoundedCornerShape(9.dp),
                                            color = neutralButtonBg,
                                            border = BorderStroke(1.dp, innerBorderColor),
                                            modifier = Modifier
                                                .size(34.dp)
                                                .testTag("loop_count_decrease_button")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Default.Remove,
                                                    contentDescription = "Decrease loop count",
                                                    tint = if (currentLoopCount > AbLoopState.MIN_LOOP_COUNT) BentoTextPrimary else BentoTextSubtle,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                        }

                                        Text(
                                            text = "$currentLoopCount",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = studioAccent,
                                            modifier = Modifier
                                                .widthIn(min = 24.dp)
                                                .testTag("loop_count_value_text"),
                                            textAlign = TextAlign.Center
                                        )

                                        Surface(
                                            onClick = {
                                                if (currentLoopCount < AbLoopState.MAX_LOOP_COUNT) {
                                                    HapticUtils.performClickHaptic(context)
                                                    SonicStudioEngine.setLoopCount(currentLoopCount + 1)
                                                }
                                            },
                                            shape = RoundedCornerShape(9.dp),
                                            color = neutralButtonBg,
                                            border = BorderStroke(1.dp, innerBorderColor),
                                            modifier = Modifier
                                                .size(34.dp)
                                                .testTag("loop_count_increase_button")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Default.Add,
                                                    contentDescription = "Increase loop count",
                                                    tint = if (currentLoopCount < AbLoopState.MAX_LOOP_COUNT) BentoTextPrimary else BentoTextSubtle,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                        }
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf(3, 5, 10, 15).forEach { presetCount ->
                                            val isPresetSelected = currentLoopCount == presetCount
                                            Surface(
                                                onClick = {
                                                    HapticUtils.performClickHaptic(context)
                                                    SonicStudioEngine.setLoopCount(presetCount)
                                                },
                                                shape = RoundedCornerShape(9.dp),
                                                color = if (isPresetSelected) studioAccentContainer else neutralButtonBg,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isPresetSelected) studioAccent.copy(alpha = 0.72f) else innerBorderColor
                                                ),
                                                modifier = Modifier
                                                    .height(30.dp)
                                                    .testTag("loop_count_preset_$presetCount")
                                            ) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier.padding(horizontal = 9.dp)
                                                ) {
                                                    Text(
                                                        text = "${presetCount}x",
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (isPresetSelected) studioAccent else BentoTextPrimary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Timestamped Audio Bookmarks Section
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Timestamped Audio Bookmarks",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BOOKMARK_PRESETS.forEach { preset ->
                                Surface(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        val nowPos = posState?.value ?: fallbackPositionMs
                                        SonicStudioEngine.addBookmark(context, song.id, nowPos, preset)
                                        Toast.makeText(context, "Pinned '$preset' at $formattedCurrentTime", Toast.LENGTH_SHORT).show()
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = innerSurfaceColor,
                                    border = BorderStroke(1.dp, goldAccent.copy(alpha = 0.50f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.BookmarkAdd,
                                            contentDescription = null,
                                            tint = goldAccent,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "+ $preset",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = BentoTextPrimary
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = customBookmarkLabel,
                                onValueChange = {
                                    customBookmarkLabel = com.example.util.InputLimits.clampSingleLine(
                                        it,
                                        com.example.util.InputLimits.MAX_BOOKMARK_NOTE_LENGTH
                                    )
                                },
                                placeholder = {
                                    Text("Custom note at $formattedCurrentTime...", fontSize = 12.5.sp, color = BentoTextSecondary)
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = BentoTextPrimary,
                                    unfocusedTextColor = BentoTextPrimary,
                                    focusedBorderColor = BentoPrimary,
                                    unfocusedBorderColor = innerBorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                            )

                            Button(
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    val nowPos = posState?.value ?: fallbackPositionMs
                                    val label = customBookmarkLabel.trim().ifEmpty { "Pin $formattedCurrentTime" }
                                    SonicStudioEngine.addBookmark(context, song.id, nowPos, label)
                                    customBookmarkLabel = ""
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .height(50.dp)
                                    .testTag("pin_custom_bookmark_button")
                            ) {
                                Icon(Icons.Default.PushPin, contentDescription = "Pin", tint = BentoOnPrimary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Pin", color = BentoOnPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }

                        if (songBookmarks.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(74.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(innerSurfaceColor)
                                    .border(1.dp, innerBorderColor, RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No bookmarks pinned for this track yet.\nTap a preset above to mark solos, drops, or verses.",
                                    fontSize = 12.sp,
                                    color = BentoTextSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            songBookmarks.forEach { bookmark ->
                                Surface(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        onSeekTo(bookmark.timestampMs)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = innerSurfaceColor,
                                    border = BorderStroke(1.dp, innerBorderColor),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = goldContainer
                                            ) {
                                                Text(
                                                    text = bookmark.formattedTime,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = goldAccent,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            Text(
                                                text = bookmark.label,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = BentoTextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        IconButton(
                                            onClick = {
                                                HapticUtils.performClickHaptic(context)
                                                SonicStudioEngine.removeBookmark(context, song.id, bookmark.id)
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DeleteOutline,
                                                contentDescription = "Delete bookmark",
                                                tint = BentoTextSecondary,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                }
            } else {
                // TAB 1: Upgraded Sonic DNA Instant Track Radio (precise matching + Add to Queue / Play Next + individual song actions)
                val matchedWithoutSeed = remember(dnaMatches, song.id) {
                    dnaMatches.filter { it.song.id != song.id }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Matched ${dnaMatches.size} tracks locally by mood feel, vocal texture, tempo, artist & era — no API key needed.",
                        fontSize = 12.sp,
                        color = BentoTextSecondary,
                        lineHeight = 16.sp
                    )
                    if (!detectedSeedFeel.isNullOrBlank() || isAnalyzingFeel) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = studioAccentContainer,
                            border = BorderStroke(1.dp, studioAccent.copy(alpha = 0.28f)),
                            modifier = Modifier.testTag("sonic_dna_seed_feel_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = studioAccent,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = when {
                                        isAnalyzingFeel && detectedSeedFeel.isNullOrBlank() -> "Analyzing local mood & vocal feel…"
                                        isAnalyzingFeel -> "Feel: $detectedSeedFeel · refining…"
                                        else -> "Detected feel: $detectedSeedFeel"
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = studioAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            HapticUtils.performClickHaptic(context)
                            val radioSongs = dnaMatches.map { it.song }
                            onLaunchSonicDnaRadio(radioSongs)
                            Toast.makeText(
                                context,
                                "Sonic DNA Radio started (${radioSongs.size} tracks)",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("launch_sonic_dna_radio_button")
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, tint = BentoOnPrimary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Start Sonic DNA Radio (${dnaMatches.size} Tracks)",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoOnPrimary
                        )
                    }

                    if ((onPlayNext != null || onAddToQueue != null) && matchedWithoutSeed.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (onPlayNext != null) {
                                OutlinedButton(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        // Reverse insert so highest-ranked match plays immediately next
                                        matchedWithoutSeed.take(10).asReversed().forEach { onPlayNext(it.song) }
                                        Toast.makeText(
                                            context,
                                            "Added ${minOf(10, matchedWithoutSeed.size)} DNA tracks to Play Next",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, studioAccent.copy(alpha = 0.50f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("sonic_dna_play_matches_next_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = studioAccent, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text("Play Matches Next", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = studioAccent, maxLines = 1)
                                }
                            }
                            if (onAddToQueue != null) {
                                OutlinedButton(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        matchedWithoutSeed.forEach { onAddToQueue(it.song) }
                                        Toast.makeText(
                                            context,
                                            "Queued ${matchedWithoutSeed.size} DNA tracks",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.72f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("sonic_dna_queue_matches_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = BentoTextPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text("Queue All", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = BentoTextPrimary, maxLines = 1)
                                }
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("sonic_dna_matches_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 8.dp)
                    ) {
                        items(dnaMatches, key = { "${it.song.id}_${it.song.path}" }) { match ->
                            SonicDnaTrackRow(
                                match = match,
                                isSeed = match.song.id == song.id,
                                surfaceColor = innerSurfaceColor,
                                borderColor = innerBorderColor,
                                accentColor = studioAccent,
                                accentContainer = studioAccentContainer,
                                onPlaySong = onPlaySong,
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onToggleFavorite = onToggleFavorite,
                                onAddToPlaylist = onAddToPlaylist,
                                onEditTags = onEditTags,
                                onGoToAlbum = onGoToAlbum,
                                onGoToArtist = onGoToArtist
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SonicDnaTrackRow(
    match: SonicDnaMatch,
    isSeed: Boolean,
    surfaceColor: Color,
    borderColor: Color,
    accentColor: Color,
    accentContainer: Color,
    onPlaySong: ((Song) -> Unit)?,
    onPlayNext: ((Song) -> Unit)?,
    onAddToQueue: ((Song) -> Unit)?,
    onToggleFavorite: ((Song) -> Unit)?,
    onAddToPlaylist: ((Song) -> Unit)?,
    onEditTags: ((Song) -> Unit)?,
    onGoToAlbum: ((Song) -> Unit)?,
    onGoToArtist: ((Song) -> Unit)?
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = surfaceColor,
        border = BorderStroke(1.dp, if (isSeed) accentColor.copy(alpha = 0.50f) else borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = onPlaySong != null) {
                HapticUtils.performClickHaptic(context)
                onPlaySong?.invoke(match.song)
            }
            .testTag("sonic_dna_row_${match.song.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AlbumArtView(
                song = match.song,
                modifier = Modifier.size(44.dp),
                cornerRadius = 9
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = match.song.displayTitle,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BentoTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isSeed) BentoPrimary.copy(alpha = 0.16f) else accentContainer
                    ) {
                        Text(
                            text = "${match.score}%",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (isSeed) BentoPrimary else accentColor,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = match.song.displayArtist,
                    fontSize = 11.5.sp,
                    color = BentoTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = match.matchReason,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isSeed) BentoPrimary else accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!isSeed && onPlayNext != null) {
                Surface(
                    onClick = {
                        HapticUtils.performClickHaptic(context)
                        onPlayNext(match.song)
                        Toast.makeText(context, "Playing next: ${match.song.displayTitle}", Toast.LENGTH_SHORT).show()
                    },
                    shape = CircleShape,
                    color = accentContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("sonic_dna_play_next_${match.song.id}")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                            contentDescription = "Play Next",
                            tint = accentColor,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            Box {
                Surface(
                    onClick = { showMenu = true },
                    shape = CircleShape,
                    color = Color.Transparent,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("sonic_dna_more_${match.song.id}")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More song actions",
                            tint = BentoTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    if (onPlaySong != null) {
                        DropdownMenuItem(
                            text = { Text("Play Now") },
                            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                            onClick = {
                                showMenu = false
                                onPlaySong(match.song)
                            }
                        )
                    }
                    if (onPlayNext != null) {
                        DropdownMenuItem(
                            text = { Text("Play Next") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) },
                            onClick = {
                                showMenu = false
                                onPlayNext(match.song)
                                Toast.makeText(context, "Playing next: ${match.song.displayTitle}", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    if (onAddToQueue != null) {
                        DropdownMenuItem(
                            text = { Text("Add to Queue") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                            onClick = {
                                showMenu = false
                                onAddToQueue(match.song)
                                Toast.makeText(context, "Added to queue: ${match.song.displayTitle}", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    if (onToggleFavorite != null) {
                        DropdownMenuItem(
                            text = { Text(if (match.song.isFavorite) "Remove from Favorites" else "Add to Favorites") },
                            leadingIcon = {
                                Icon(
                                    if (match.song.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    null
                                )
                            },
                            onClick = {
                                showMenu = false
                                onToggleFavorite(match.song)
                            }
                        )
                    }
                    if (onAddToPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text("Add to Playlist") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                            onClick = {
                                showMenu = false
                                onAddToPlaylist(match.song)
                            }
                        )
                    }
                    if (onEditTags != null) {
                        DropdownMenuItem(
                            text = { Text("Edit Tags & Artwork") },
                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                            onClick = {
                                showMenu = false
                                onEditTags(match.song)
                            }
                        )
                    }
                    if (onGoToAlbum != null) {
                        DropdownMenuItem(
                            text = { Text("Go to Album") },
                            leadingIcon = { Icon(Icons.Default.Album, null) },
                            onClick = {
                                showMenu = false
                                onGoToAlbum(match.song)
                            }
                        )
                    }
                    if (onGoToArtist != null) {
                        DropdownMenuItem(
                            text = { Text("Go to Artist") },
                            leadingIcon = { Icon(Icons.Default.Person, null) },
                            onClick = {
                                showMenu = false
                                onGoToArtist(match.song)
                            }
                        )
                    }
                }
            }
        }
    }
}
