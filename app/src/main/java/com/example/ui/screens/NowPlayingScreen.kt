package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.Player
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import com.example.data.model.Song
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Lyrics
import com.example.service.PlaybackState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.AudioOutputSwitcherSheet
import com.example.ui.theme.*
import com.example.util.AudioRouteDevice
import com.example.util.AudioRouteInfo
import com.example.util.HapticUtils
import com.example.service.transcription.AudioTranscribeMode
import com.example.service.transcription.TranscribeLanguage
import com.example.service.transcription.TranscribeLyricsPreview
import com.example.ui.components.GeminiApiKeyGuideDialog
import com.example.ui.components.TranscribeLanguageDialog
import com.example.ui.components.TranscribePreviewDialog
import com.example.ui.components.LyricsOffsetDialog
import java.io.File

@Composable
fun NowPlayingScreen(
    playbackState: PlaybackState,
    currentLyrics: Lyrics?,
    audioRouteInfo: AudioRouteInfo,
    availableAudioDevices: List<AudioRouteDevice> = emptyList(),
    onSelectAudioDevice: (AudioRouteDevice) -> Unit = {},
    onLaunchSystemOutputSwitcher: () -> Unit = {},
    isCastingToTv: Boolean = false,
    castDeviceName: String? = null,
    sleepTimerState: com.example.service.SleepTimerState = com.example.service.SleepTimerState(),
    dynamicArtworkColor: Color? = null,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onFavoriteToggle: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onSetSongRepeatCount: (Song, Int) -> Unit = { _, _ -> },
    onStartSleepTimer: (Int, Boolean) -> Unit = { _, _ -> },
    onStartSongCountTimer: (Int) -> Unit = {},
    onAddSleepTimerMinutes: (Int) -> Unit = {},
    onAddSleepTimerSongs: (Int) -> Unit = {},
    onCancelSleepTimer: () -> Unit = {},
    onCustomLrcSelected: (String) -> Unit,
    onReorderQueue: (Int, Int) -> Unit = { _, _ -> },
    onUpdateQueue: (List<Song>) -> Unit = {},
    onRemoveFromQueue: (Int) -> Unit = {},
    onRemoveDuplicatesFromQueue: (() -> Unit)? = null,
    onJumpToQueueItem: (Int) -> Unit = {},
    onPlayNext: (Song) -> Unit = {},
    onAddToPlaylist: (Song) -> Unit = {},
    onGetPlaylistsContainingSong: (suspend (Long) -> List<com.example.data.model.Playlist>)? = null,
    onRemoveFromPlaylist: ((Long, Long) -> Unit)? = null,
    onDeleteSong: (Song) -> Unit = {},
    onEditTags: ((Song) -> Unit)? = null,
    onForceFetchLyrics: (Song) -> Unit = {},
    onSearchLyricsCandidates: (String, Boolean) -> Unit = { _, _ -> },
    lyricsSearchResults: List<com.example.service.LyricsCandidate> = emptyList(),
    isSearchingLyrics: Boolean = false,
    onApplyLyricsCandidate: (com.example.service.LyricsCandidate) -> Unit = {},
    waveformStyle: String = "SNAKE",
    nowPlayingLayout: String = "MODERN_BENTO",
    lyricsLayout: String = "CLASSIC_DEFAULT",
    showVolumeBar: Boolean = false,
    showAdvancedSongInfo: Boolean = false,
    showRemainingTime: Boolean = false,
    onToggleShowRemainingTime: () -> Unit = {},
    showSeekButtons: Boolean = false,
    backwardSeconds: Int = 10,
    forwardSeconds: Int = 10,
    onSeekBackward: () -> Unit = {},
    onSeekForward: () -> Unit = {},
    playbackPositionFlow: StateFlow<Long>? = null,
    keepScreenAwake: Boolean = false,
    gesturePlaybackEnabled: Boolean = true,
    lyricsAutoScroll: Boolean = true,
    onSaveLyricsOffset: ((Long, Long) -> Unit)? = null,
    onGetLyricsOffset: ((Long) -> Long)? = null,
    lyricsSyncOffsetMs: Long? = null,
    onFlushLyricsOffset: ((Long) -> Unit)? = null,
    isTranscribeTranslateEnabled: Boolean = false,
    audioTranscribeMode: String = "OFF",
    audioTranscribeTargetLang: String = "ta",
    isTranscribingLyrics: Boolean = false,
    transcribeStatusMessage: String? = null,
    transcribeErrorMessage: String? = null,
    canUndoLyrics: Boolean = false,
    transcribeLyricsPreview: TranscribeLyricsPreview? = null,
    onSaveTranscribedLyrics: (TranscribeLyricsPreview) -> Unit = {},
    onDiscardTranscribedLyrics: () -> Unit = {},
    onRetranscribedLyrics: (TranscribeLyricsPreview) -> Unit = {},
    onTranslateLyrics: (Song, TranscribeLanguage) -> Unit = { _, _ -> },
    onTranscribeAudio: (Song, TranscribeLanguage) -> Unit = { _, _ -> },
    onUndoLyricsChanges: (Long) -> Unit = {},
    onClearTranscribeError: () -> Unit = {},
    onCancelTranscribeTranslate: () -> Unit = {},
    showCurrentLyricLineInNowPlaying: Boolean = false,
    onGoToAlbum: ((Song) -> Unit)? = null,
    onGoToArtist: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val song = playbackState.currentSong
    val songDuration = if (playbackState.durationMs > 0L) playbackState.durationMs else (song?.durationMs ?: 0L)
    // Position is collected by the active layout and lyrics leaves so the whole screen shell
    // does not recompose on every playback tick.
    val livePositionMs: Long = if (songDuration > 0L) playbackState.positionMs.coerceIn(0L, songDuration)
        else playbackState.positionMs.coerceAtLeast(0L)
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    if (song == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(BentoBackground)
                .systemBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.padding(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MusicOff,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.size(64.dp)
                )
                Text(
                    text = "No track playing",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Select a track from your library or a playlist to start listening.",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        try {
                            onDismiss()
                        } catch (e: Exception) {
                            // Safe fallback
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary)
                ) {
                    Text("Return to Library", color = BentoOnPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }
    var showLyricsView by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showRepeatSongDialog by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    var showRemoveFromPlaylistDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showSearchLyricsDialog by remember { mutableStateOf(false) }
    var showAudioOutputSheet by remember { mutableStateOf(false) }
    var showSonicStudioSheet by remember { mutableStateOf(false) }
    var userIsScrollingLyrics by rememberSaveable { mutableStateOf(false) }

    val adaptiveMetrics = LocalAdaptiveMetrics.current
    val isLandscape = adaptiveMetrics.isLandscape

    // Keep screen awake when lyrics are displayed on screen (in portrait overlay or landscape split view)
    val lyricsVisibleOnScreen = showLyricsView || isLandscape
    DisposableEffect(keepScreenAwake, lyricsVisibleOnScreen) {
        if (keepScreenAwake && lyricsVisibleOnScreen && activity != null) {
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else if (activity != null) {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Search Lyrics Dialog
    if (showSearchLyricsDialog) {
        val initialQuery = "${song.displayTitle} ${song.artist.takeIf { it != "<unknown>" && it != "Unknown Artist" } ?: ""}".trim()
        var searchQueryInput by remember(song.id) { 
            mutableStateOf(initialQuery) 
        }
        
        LaunchedEffect(song.id, showSearchLyricsDialog) {
            // Automatically searches if no candidates exist yet for this song
            if (lyricsSearchResults.isEmpty() && !isSearchingLyrics) {
                onSearchLyricsCandidates(searchQueryInput, false)
            }
        }

        val searchDialogDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val dialogBg = if (searchDialogDark) BentoCardSurface else Color.White
        val titleColor = if (searchDialogDark) Color.White else Color(0xFF0F172A)
        val secondaryColor = if (searchDialogDark) BentoTextSecondary else Color(0xFF64748B)
        val fieldBg = if (searchDialogDark) BentoCardDarkPurple.copy(alpha = 0.85f) else Color(0xFFF8FAFC)
        val subtleBorder = if (searchDialogDark) BentoBorder.copy(alpha = 0.45f) else Color(0xFFE2E8F0)

        AdaptiveDialogWindow(
            onDismissRequest = { showSearchLyricsDialog = false },
            size = AdaptiveDialogSize.WIDE
        ) { dialogMetrics, maxDialogWidth, maxDialogHeight ->
            Surface(
                shape = RoundedCornerShape(dialogMetrics.dialogCornerRadius),
                color = dialogBg,
                border = BorderStroke(1.dp, subtleBorder),
                tonalElevation = 8.dp,
                shadowElevation = 18.dp,
                modifier = Modifier
                    .widthIn(max = maxDialogWidth)
                    .fillMaxWidth()
                    .heightIn(min = minOf(240.dp, maxDialogHeight), max = maxDialogHeight)
                    .testTag("lyrics_online_search_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = dialogMetrics.dialogContentPadding,
                            vertical = if (dialogMetrics.isShortScreen) 12.dp else 16.dp
                        )
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(BentoPrimary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lyrics,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Find Lyrics Online",
                                color = titleColor,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    isSearchingLyrics -> "Searching lyrics databases…"
                                    lyricsSearchResults.isNotEmpty() -> "${lyricsSearchResults.size} ${if (lyricsSearchResults.size == 1) "match" else "matches"} found · Tap to apply"
                                    else -> "Search by song title or artist"
                                },
                                color = secondaryColor,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { showSearchLyricsDialog = false },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("lyrics_search_close_icon")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close lyrics search",
                                tint = secondaryColor
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Spacious Search Row (input + dedicated filled search trigger)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQueryInput,
                            onValueChange = { searchQueryInput = it },
                            placeholder = {
                                Text(
                                    text = "Song title or artist",
                                    color = secondaryColor.copy(alpha = 0.75f),
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                imeAction = androidx.compose.ui.text.input.ImeAction.Search
                            ),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                onSearch = { onSearchLyricsCandidates(searchQueryInput, true) }
                            ),
                            trailingIcon = {
                                if (searchQueryInput.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQueryInput = "" },
                                        modifier = Modifier.testTag("lyrics_search_clear_button")
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Clear search query",
                                            tint = secondaryColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = titleColor,
                                unfocusedTextColor = titleColor,
                                focusedBorderColor = BentoPrimary,
                                unfocusedBorderColor = subtleBorder,
                                focusedContainerColor = fieldBg,
                                unfocusedContainerColor = fieldBg,
                                cursorColor = BentoPrimary
                            ),
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = titleColor,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("lyrics_search_input")
                        )

                        FilledIconButton(
                            onClick = { onSearchLyricsCandidates(searchQueryInput, true) },
                            enabled = searchQueryInput.isNotBlank() && !isSearchingLyrics,
                            shape = RoundedCornerShape(14.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = BentoPrimary,
                                contentColor = BentoOnPrimary,
                                disabledContainerColor = BentoPrimary.copy(alpha = 0.35f),
                                disabledContentColor = BentoOnPrimary.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier
                                .size(52.dp)
                                .testTag("lyrics_search_submit_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search lyrics",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    HorizontalDivider(
                        color = subtleBorder.copy(alpha = 0.5f),
                        thickness = 0.75.dp
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Body Content
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(min = 180.dp, max = 440.dp)
                    ) {
                        when {
                            isSearchingLyrics -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(200.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = BentoPrimary,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "Searching online lyrics…",
                                        color = secondaryColor,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            lyricsSearchResults.isEmpty() -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(180.dp)
                                        .padding(horizontal = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(BentoPrimary.copy(alpha = 0.12f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SearchOff,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "No lyrics candidates found",
                                        color = titleColor,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Try searching with just the main song title or primary artist name.",
                                        color = secondaryColor,
                                        fontSize = 12.5.sp,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                            else -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    items(lyricsSearchResults) { candidate ->
                                        val candidateCardBg = if (searchDialogDark) BentoCardDarkPurple.copy(alpha = 0.72f) else Color(0xFFF8FAFC)
                                        val candidateCardBorder = if (searchDialogDark) BentoBorder.copy(alpha = 0.42f) else Color(0xFFE2E8F0)
                                        val previewBoxBg = if (searchDialogDark) Color.Black.copy(alpha = 0.22f) else Color(0xFFEEF2F6)
                                        val langBadgeColor = when {
                                            candidate.languageLabel.equals("Tamil", ignoreCase = true) ||
                                                candidate.languageLabel.equals("Malayalam", ignoreCase = true) ||
                                                candidate.languageLabel.equals("Hindi", ignoreCase = true) ||
                                                candidate.languageLabel.equals("Telugu", ignoreCase = true) ||
                                                candidate.languageLabel.equals("Kannada", ignoreCase = true) -> {
                                                if (searchDialogDark) Color(0xFF34D399) else Color(0xFF059669)
                                            }
                                            candidate.languageLabel.contains("Tanglish", ignoreCase = true) ||
                                                candidate.languageLabel.contains("(Eng)", ignoreCase = true) -> {
                                                if (searchDialogDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
                                            }
                                            else -> {
                                                if (searchDialogDark) Color(0xFFC084FC) else Color(0xFF7C3AED)
                                            }
                                        }
                                        val durationLabel = if (candidate.durationSec > 0) {
                                            val mins = candidate.durationSec / 60
                                            val secs = candidate.durationSec % 60
                                            "%d:%02d".format(mins, secs)
                                        } else null

                                        Surface(
                                            onClick = {
                                                onApplyLyricsCandidate(candidate)
                                                showSearchLyricsDialog = false
                                            },
                                            color = candidateCardBg,
                                            border = BorderStroke(1.dp, candidateCardBorder),
                                            shape = RoundedCornerShape(16.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                // Top Row: Full-width Title + Duration Pill + Chevron
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        text = candidate.trackName,
                                                        fontWeight = FontWeight.Bold,
                                                        color = titleColor,
                                                        fontSize = 15.sp,
                                                        modifier = Modifier.weight(1f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    if (durationLabel != null) {
                                                        Surface(
                                                            color = if (searchDialogDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE2E8F0),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Text(
                                                                text = durationLabel,
                                                                color = secondaryColor,
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp)
                                                            )
                                                        }
                                                    }
                                                    Icon(
                                                        imageVector = Icons.Default.ChevronRight,
                                                        contentDescription = null,
                                                        tint = secondaryColor.copy(alpha = 0.7f),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }

                                                // Artist & Album Line
                                                Text(
                                                    text = buildString {
                                                        append(candidate.artistName)
                                                        if (candidate.albumName.isNotBlank()) {
                                                            append(" • ")
                                                            append(candidate.albumName)
                                                        }
                                                    },
                                                    color = secondaryColor,
                                                    fontSize = 12.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )

                                                // Dedicated Badges Row (Language + Synced/Plain)
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Surface(
                                                        color = langBadgeColor.copy(alpha = if (searchDialogDark) 0.16f else 0.12f),
                                                        border = BorderStroke(0.8.dp, langBadgeColor.copy(alpha = 0.42f)),
                                                        shape = RoundedCornerShape(8.dp)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.5.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.Translate,
                                                                contentDescription = null,
                                                                tint = langBadgeColor,
                                                                modifier = Modifier.size(12.dp)
                                                            )
                                                            Text(
                                                                text = candidate.languageLabel,
                                                                fontSize = 11.sp,
                                                                color = langBadgeColor,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                        }
                                                    }

                                                    if (candidate.isSynced) {
                                                        Surface(
                                                            color = BentoPrimary.copy(alpha = 0.16f),
                                                            border = BorderStroke(0.8.dp, BentoPrimary.copy(alpha = 0.35f)),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.5.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Default.Sync,
                                                                    contentDescription = null,
                                                                    tint = BentoPrimary,
                                                                    modifier = Modifier.size(12.dp)
                                                                )
                                                                Text(
                                                                    text = "Synced",
                                                                    fontSize = 11.sp,
                                                                    color = BentoPrimary,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                            }
                                                        }
                                                    } else {
                                                        Surface(
                                                            color = if (searchDialogDark) Color.White.copy(alpha = 0.1f) else Color(0xFFE2E8F0),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.5.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Default.TextFields,
                                                                    contentDescription = null,
                                                                    tint = secondaryColor,
                                                                    modifier = Modifier.size(12.dp)
                                                                )
                                                                Text(
                                                                    text = "Plain Text",
                                                                    fontSize = 11.sp,
                                                                    color = if (searchDialogDark) Color.White.copy(alpha = 0.85f) else Color(0xFF334155),
                                                                    fontWeight = FontWeight.Medium
                                                                )
                                                            }
                                                        }
                                                    }
                                                }

                                                // Inset Lyrics Preview Quote Box
                                                if (candidate.previewSnippet.isNotBlank()) {
                                                    Surface(
                                                        color = previewBoxBg,
                                                        shape = RoundedCornerShape(10.dp),
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(top = 2.dp)
                                                    ) {
                                                        Text(
                                                            text = "\"${candidate.previewSnippet}\"",
                                                            color = if (searchDialogDark) Color.White.copy(alpha = 0.7f) else Color(0xFF475569),
                                                            fontSize = 11.5.sp,
                                                            lineHeight = 16.sp,
                                                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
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

                    Spacer(modifier = Modifier.height(10.dp))

                    // Footer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { showSearchLyricsDialog = false },
                            modifier = Modifier.testTag("lyrics_search_close_button")
                        ) {
                            Text(
                                text = "Close",
                                color = BentoPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }

    // Intercept back button when Now Playing is open: close any active sub-sheet/dialog first, otherwise dismiss Now Playing
    androidx.activity.compose.BackHandler(enabled = true) {
        when {
            showRemoveFromPlaylistDialog -> showRemoveFromPlaylistDialog = false
            showSearchLyricsDialog -> showSearchLyricsDialog = false
            showLyricsView -> showLyricsView = false
            showQueueSheet -> showQueueSheet = false
            showTimerDialog -> showTimerDialog = false
            showOptionsMenu -> showOptionsMenu = false
            else -> onDismiss()
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    val lrcPickerLauncher = rememberLauncherForActivityResult(
        contract = remember {
            object : androidx.activity.result.contract.ActivityResultContract<Unit, Uri?>() {
                override fun createIntent(context: android.content.Context, input: Unit): android.content.Intent {
                    return android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(
                            android.content.Intent.EXTRA_MIME_TYPES,
                            arrayOf(
                                "text/plain",
                                "application/x-lrc",
                                "text/x-lrc",
                                "application/lrc",
                                "text/lrc"
                            )
                        )
                    }
                }

                override fun parseResult(resultCode: Int, intent: android.content.Intent?): Uri? {
                    return if (intent == null || resultCode != android.app.Activity.RESULT_OK) null else intent.data
                }
            }
        }
    ) { uri: Uri? ->
        if (uri != null) {
            var fileName = ""
            try {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) fileName = cursor.getString(idx) ?: ""
                    }
                }
            } catch (_: Exception) {}
            if (fileName.isBlank()) {
                fileName = uri.lastPathSegment?.substringAfterLast('/') ?: ""
            }
            val cleanName = try { android.net.Uri.decode(fileName) } catch (_: Exception) { fileName }
            val mimeType = try { context.contentResolver.getType(uri) ?: "" } catch (_: Exception) { "" }
            if (mimeType.startsWith("audio/") || cleanName.lowercase().endsWith(".mp3") || cleanName.lowercase().endsWith(".m4a") || cleanName.lowercase().endsWith(".flac") || cleanName.lowercase().endsWith(".wav") || cleanName.lowercase().endsWith(".ogg")) {
                android.widget.Toast.makeText(context, "Audio files cannot be selected for lyrics. Only .lrc files are supported.", android.widget.Toast.LENGTH_LONG).show()
                return@rememberLauncherForActivityResult
            }
            if (!cleanName.lowercase().endsWith(".lrc")) {
                android.widget.Toast.makeText(context, "Invalid format. Only .lrc lyrics files are supported.", android.widget.Toast.LENGTH_LONG).show()
                return@rememberLauncherForActivityResult
            }
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val text = stream.bufferedReader(Charsets.UTF_8).readText()
                    if (text.isNotBlank()) {
                        onCustomLrcSelected(text)
                        android.widget.Toast.makeText(context, "Lyrics loaded successfully", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        android.widget.Toast.makeText(context, "Selected file is empty", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                android.widget.Toast.makeText(context, "Failed to read lyrics file", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    val effectiveDurationMs = if (playbackState.durationMs > 0L) playbackState.durationMs else (playbackState.currentSong?.durationMs ?: 0L)
    val formattedDuration = remember(effectiveDurationMs) {
        val totalSec = effectiveDurationMs / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        String.format("%d:%02d", min, sec)
    }

    val glassConfig = LocalGlassThemeConfig.current
    val currentLayout = com.example.ui.theme.NowPlayingLayout.fromId(nowPlayingLayout)
    val currentLyricsLayout = com.example.ui.theme.LyricsLayout.fromId(lyricsLayout)

    val initialCachedDual = remember(song.id, song.artworkUri, song.path) {
        com.example.util.ArtworkColorExtractor.getCachedDualGradientForSongSync(context, song)
    }
    val dualArtworkPalette by produceState<Pair<Color, Color>?>(
        initialValue = initialCachedDual,
        keys = arrayOf<Any?>(song.id, song.artworkUri, song.path, glassConfig.isDynamicArtworkEnabled)
    ) {
        if (glassConfig.isDynamicArtworkEnabled) {
            val extracted = com.example.util.ArtworkColorExtractor.extractDualGradientColorsForSong(context, song)
            if (extracted != null) value = extracted
        } else {
            value = null
        }
    }

    val parentColorScheme = MaterialTheme.colorScheme
    val isDarkNowPlaying = parentColorScheme.background.luminance() < 0.5f
    val useRichDarkPalette = glassConfig.useDarkColors || glassConfig.isCustomDarkAccent
    val rawTopTarget = if (glassConfig.isDynamicArtworkEnabled) {
        val rawTopArtwork = dualArtworkPalette?.first ?: dynamicArtworkColor ?: glassConfig.tintColor
        androidx.compose.ui.graphics.lerp(rawTopArtwork, parentColorScheme.primary, 0.30f)
            .toAdaptiveThemeAccent(useDarkColors = useRichDarkPalette)
    } else {
        parentColorScheme.primary
    }
    val rawBottomTarget = if (glassConfig.isDynamicArtworkEnabled) {
        val rawBottomArtwork = dualArtworkPalette?.second ?: dynamicArtworkColor ?: glassConfig.secondaryTintColor
        if (dualArtworkPalette != null) {
            rawBottomArtwork.toAdaptiveThemeAccent(useDarkColors = useRichDarkPalette)
        } else {
            androidx.compose.ui.graphics.lerp(rawBottomArtwork, glassConfig.secondaryTintColor, 0.28f)
                .toAdaptiveCompanionHue(useDarkColors = useRichDarkPalette)
        }
    } else {
        glassConfig.secondaryTintColor
    }
    val ambientThemeColor by animateColorAsState(
        targetValue = rawTopTarget,
        animationSpec = tween(durationMillis = 400),
        label = "np_ambient_primary"
    )
    val topArtworkColor = ambientThemeColor
    val bottomArtworkColor by animateColorAsState(
        targetValue = rawBottomTarget,
        animationSpec = tween(durationMillis = 400),
        label = "np_ambient_secondary"
    )

    val nowPlayingColorScheme = remember(
        parentColorScheme,
        ambientThemeColor,
        bottomArtworkColor,
        isDarkNowPlaying,
        useRichDarkPalette
    ) {
        if (isDarkNowPlaying) {
            val highContrastOnAccent = if (ambientThemeColor.luminance() > 0.40f) Color(0xFF10121A) else Color.White
            val harmonizedSurface = androidx.compose.ui.graphics.lerp(
                parentColorScheme.surface,
                ambientThemeColor,
                if (useRichDarkPalette) 0.14f else 0.10f
            )
            val harmonizedSurfaceVariant = androidx.compose.ui.graphics.lerp(
                parentColorScheme.surfaceVariant,
                bottomArtworkColor,
                if (useRichDarkPalette) 0.20f else 0.16f
            )
            val harmonizedOutline = androidx.compose.ui.graphics.lerp(
                parentColorScheme.outline,
                ambientThemeColor,
                if (useRichDarkPalette) 0.44f else 0.32f
            )
            parentColorScheme.copy(
                primary = ambientThemeColor,
                onPrimary = highContrastOnAccent,
                primaryContainer = ambientThemeColor.copy(alpha = if (useRichDarkPalette) 0.34f else 0.24f),
                onPrimaryContainer = if (useRichDarkPalette) Color(0xFFF8FAFC) else ambientThemeColor,
                secondary = bottomArtworkColor,
                surface = harmonizedSurface,
                surfaceVariant = harmonizedSurfaceVariant,
                outline = harmonizedOutline,
                onBackground = Color(0xFFF8FAFC),
                onSurface = Color(0xFFF8FAFC),
                onSurfaceVariant = Color(0xFFD0D5E6)
            )
        } else if (useRichDarkPalette) {
            val primaryInk = Color(0xFF141622)
            val secondaryInk = Color(0xFF42465A)
            val harmonizedBg = androidx.compose.ui.graphics.lerp(Color(0xFFF5F4F8), ambientThemeColor, 0.08f)
            val harmonizedSurface = androidx.compose.ui.graphics.lerp(Color(0xFFFFFFFF), ambientThemeColor, 0.03f)
            val harmonizedSurfaceVariant = androidx.compose.ui.graphics.lerp(Color(0xFFECEAF2), bottomArtworkColor, 0.12f)
            val harmonizedOutline = androidx.compose.ui.graphics.lerp(Color(0xFFD5D2DF), ambientThemeColor, 0.28f)
            parentColorScheme.copy(
                primary = ambientThemeColor,
                onPrimary = Color.White,
                primaryContainer = ambientThemeColor.copy(alpha = 0.22f),
                onPrimaryContainer = primaryInk,
                secondary = bottomArtworkColor,
                onSecondary = Color.White,
                background = harmonizedBg,
                onBackground = primaryInk,
                surface = harmonizedSurface,
                onSurface = primaryInk,
                surfaceVariant = harmonizedSurfaceVariant,
                onSurfaceVariant = secondaryInk,
                outline = harmonizedOutline
            )
        } else {
            val primaryInk = Color(0xFF141622)
            val secondaryInk = Color(0xFF42465A)
            val readableAccent = ambientThemeColor.toReadableLightAccent()
            val harmonizedBg = ambientThemeColor.toPastelBackground(saturationTarget = 0.16f, valueTarget = 0.965f)
            val harmonizedSurface = ambientThemeColor.toPastelSurface()
            val harmonizedSurfaceVariant = bottomArtworkColor.toPastelSurfaceVariant()
            val harmonizedOutline = ambientThemeColor.toPastelBackground(saturationTarget = 0.24f, valueTarget = 0.85f)
            parentColorScheme.copy(
                primary = readableAccent,
                onPrimary = Color.White,
                primaryContainer = ambientThemeColor.copy(alpha = 0.28f),
                onPrimaryContainer = primaryInk,
                secondary = bottomArtworkColor.toReadableLightAccent(),
                onSecondary = Color.White,
                background = harmonizedBg,
                onBackground = primaryInk,
                surface = harmonizedSurface,
                onSurface = primaryInk,
                surfaceVariant = harmonizedSurfaceVariant,
                onSurfaceVariant = secondaryInk,
                outline = harmonizedOutline
            )
        }
    }
    val nowPlayingGlassConfig = remember(glassConfig, ambientThemeColor, bottomArtworkColor, nowPlayingColorScheme, isDarkNowPlaying) {
        glassConfig.copy(
            tintColor = ambientThemeColor,
            secondaryTintColor = bottomArtworkColor,
            isDark = isDarkNowPlaying,
            solidBackground = nowPlayingColorScheme.background,
            solidSurface = nowPlayingColorScheme.surface,
            solidSurfaceVariant = nowPlayingColorScheme.surfaceVariant
        )
    }

    val currentBg = nowPlayingColorScheme.background
    val audioTechnicalInfo by produceState<com.example.util.AudioTechnicalInfo?>(
        initialValue = null,
        key1 = song.id,
        key2 = song.path,
        key3 = showAdvancedSongInfo
    ) {
        value = if (showAdvancedSongInfo) {
            com.example.util.AudioTechnicalMetadataReader.readForSong(context, song)
        } else {
            null
        }
    }
    val bgBrush = remember(ambientThemeColor, bottomArtworkColor, currentBg, isDarkNowPlaying) {
        if (isDarkNowPlaying) {
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0.0f to ambientThemeColor.copy(alpha = 0.28f),
                0.44f to bottomArtworkColor.copy(alpha = 0.18f),
                0.78f to Color.Transparent,
                1.0f to ambientThemeColor.copy(alpha = 0.12f)
            )
        } else {
            val topGlow = ambientThemeColor.toPastelBackground(saturationTarget = 0.24f, valueTarget = 0.94f)
            val midGlow = bottomArtworkColor.toPastelBackground(saturationTarget = 0.18f, valueTarget = 0.96f)
            val lowGlow = ambientThemeColor.toPastelBackground(saturationTarget = 0.12f, valueTarget = 0.975f)
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0.0f to topGlow,
                0.44f to midGlow,
                0.78f to currentBg,
                1.0f to lowGlow
            )
        }
    }

    CompositionLocalProvider(LocalGlassThemeConfig provides nowPlayingGlassConfig) {
    MaterialTheme(
        colorScheme = nowPlayingColorScheme,
        typography = MaterialTheme.typography
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(currentBg)
            .background(bgBrush)
            .clickable(
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            ) { /* Consume clicks */ }
            .pointerInput(Unit) {
                detectVerticalDragGestures { _, dragAmount ->
                    if (dragAmount < -30f && !showLyricsView && !isLandscape) {
                        showLyricsView = true
                    } else if (dragAmount > 30f && !showLyricsView) {
                        onDismiss()
                    }
                }
            }
    ) {

        if (isLandscape) {
            // Horizontal Landscape Split View: Exact 50/50 equal halves
            // Left Half: Song image, title, seekbar, and full playback controls
            // Right Half: High-visibility synced/plain lyrics with search & LRC tools
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // LEFT HALF (50%): Song Image & Complete Controls
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(BentoCardSurface.copy(alpha = 0.95f))
                        .border(1.dp, BentoBorder.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Header: Dismiss, Title & Artist, Favorite, and Options Menu
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(BentoCardPurple)
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Collapse",
                                tint = BentoTextPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = song.displayTitle,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${song.displayArtist} • ${song.displayAlbum}",
                                fontSize = 12.sp,
                                color = BentoTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST) {
                                Spacer(modifier = Modifier.height(3.dp))
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = BentoPrimary.copy(alpha = 0.16f),
                                    modifier = Modifier.testTag("now_playing_casting_tv_status")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Tv,
                                            contentDescription = "Playing in TV",
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Text(
                                            text = if (!castDeviceName.isNullOrBlank()) "Playing in TV · $castDeviceName" else "Playing in TV",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = BentoPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (showAdvancedSongInfo && audioTechnicalInfo != null) {
                                com.example.ui.components.AdvancedSongInfoRow(
                                    info = audioTechnicalInfo,
                                    inkColor = BentoTextPrimary,
                                    centered = false,
                                    usePillSurface = false
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onFavoriteToggle() },
                                modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(BentoCardPurple)
                            ) {
                                com.example.ui.components.AnimatedFavoriteIcon(
                                    isFavorite = song.isFavorite,
                                    activeTint = BentoAccentPinkText,
                                    inactiveTint = BentoTextPrimary,
                                    size = 18.dp,
                                    contentDescription = "Favorite",
                                    animationKey = song.id
                                )
                            }

                            IconButton(
                                onClick = { showOptionsMenu = true },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(BentoCardPurple)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Options",
                                    tint = BentoTextPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Centered Album Artwork (scales cleanly when seek buttons, volume bar, and advanced info are all enabled)
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val artSize = minOf(maxHeight * 0.94f, maxWidth * 0.65f, 135.dp).coerceAtLeast(64.dp)
                        com.example.ui.components.AlbumArtGestureBox(
                            enabled = gesturePlaybackEnabled,
                            isPlaying = playbackState.isPlaying,
                            onTogglePlayPause = onTogglePlayPause,
                            onSkipPrevious = onSkipPrevious,
                            onSkipNext = onSkipNext
                        ) {
                            AlbumArtView(
                                song = song,
                                modifier = Modifier
                                    .size(artSize)
                                    .clip(RoundedCornerShape(16.dp))
                                    .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(16.dp)),
                                cornerRadius = 16,
                                forceHighResOnline = true
                            )
                        }
                    }

                    // Seekbar & Waveform Progress
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        com.example.ui.components.NowPlayingWaveformVisualizer(
                            trackId = song.id,
                            progressMs = livePositionMs,
                            durationMs = playbackState.durationMs,
                            isPlaying = playbackState.isPlaying,
                            style = waveformStyle,
                            accentColor = BentoPrimary,
                            onSeekTo = onSeekTo,
                            playbackPositionFlow = playbackPositionFlow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            com.example.ui.components.PlaybackPositionText(playbackPositionFlow, livePositionMs, effectiveDurationMs, fontSize = 11.sp, color = BentoTextSecondary)
                            com.example.ui.components.PlaybackDurationToggleText(
                                playbackPositionFlow = playbackPositionFlow,
                                positionMs = livePositionMs,
                                durationMs = effectiveDurationMs,
                                showRemainingTime = showRemainingTime,
                                onToggleShowRemainingTime = onToggleShowRemainingTime,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoTextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Playback Controls Row (Shuffle, Prev, Play/Pause, Next, Repeat, Queue)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val isShuffleActive = playbackState.isShuffleEnabled
                        IconButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onToggleShuffle()
                            },
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = if (isShuffleActive) Icons.Default.Shuffle else Icons.Outlined.Shuffle,
                                contentDescription = if (isShuffleActive) "Shuffle on" else "Shuffle off",
                                tint = BentoTextPrimary,
                                modifier = Modifier.size(if (isShuffleActive) 24.dp else 20.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onSkipPrevious()
                            },
                            modifier = Modifier.size(42.dp)
                        ) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = BentoTextPrimary, modifier = Modifier.size(30.dp))
                        }

                        Box(
                            modifier = Modifier
                                .width(64.dp)
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(BentoPrimary)
                                .clickable {
                                    com.example.util.HapticUtils.performClickHaptic(context)
                                    onTogglePlayPause()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = BentoOnPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onSkipNext()
                            },
                            modifier = Modifier.size(42.dp)
                        ) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = BentoTextPrimary, modifier = Modifier.size(30.dp))
                        }

                        IconButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onToggleRepeat()
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = if (playbackState.repeatMode == 1) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                contentDescription = "Repeat",
                                tint = if (playbackState.repeatMode != 0) BentoPrimary else BentoTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(onClick = { showQueueSheet = true }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Queue", tint = BentoTextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }

                    if (showSeekButtons) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            com.example.ui.components.SeekIntervalButton(
                                seconds = backwardSeconds,
                                isForward = false,
                                onClick = onSeekBackward,
                                tint = BentoTextPrimary,
                                iconSize = 24.dp,
                                touchSize = 48.dp
                            )
                            com.example.ui.components.SeekIntervalButton(
                                seconds = forwardSeconds,
                                isForward = true,
                                onClick = onSeekForward,
                                tint = BentoTextPrimary,
                                iconSize = 24.dp,
                                touchSize = 48.dp
                            )
                        }
                    }

                    if (showVolumeBar) {
                        com.example.ui.components.NowPlayingVolumeBar(
                            inkColor = BentoTextPrimary,
                            accentColor = BentoPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }

                // RIGHT HALF (50%): High-Visibility Lyrics Container
                val isLandscapeDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val landscapeLyricsBaseBg = if (isLandscapeDark) MaterialTheme.colorScheme.background else Color.White
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(landscapeLyricsBaseBg)
                        .then(
                            if (glassConfig.enabled) {
                                Modifier.background(
                                    Brush.verticalGradient(
                                        0.0f to ambientThemeColor.copy(alpha = if (isLandscapeDark) 0.28f else 0.16f),
                                        0.50f to glassConfig.secondaryTintColor.copy(alpha = if (isLandscapeDark) 0.16f else 0.10f),
                                        1.0f to ambientThemeColor.copy(alpha = if (isLandscapeDark) 0.22f else 0.12f)
                                    )
                                )
                            } else Modifier
                        )
                        .border(
                            1.dp,
                            if (glassConfig.enabled) ambientThemeColor.copy(alpha = 0.45f)
                            else if (isLandscapeDark) BentoBorder.copy(alpha = 0.35f)
                            else Color(0xFFE2E8F0),
                            RoundedCornerShape(20.dp)
                        )
                        .padding(12.dp)
                ) {
                    if (currentLyricsLayout == com.example.ui.theme.LyricsLayout.CLASSIC_DEFAULT) {
                        LyricsPanelContent(
                            song = song,
                            currentLyrics = currentLyrics,
                            playbackState = playbackState,
                            positionMs = livePositionMs,
                            showLyricsView = true,
                            isLandscape = true,
                            userIsScrollingLyrics = userIsScrollingLyrics,
                            lyricsAutoScroll = lyricsAutoScroll,
                            onSaveLyricsOffset = onSaveLyricsOffset,
                            onGetLyricsOffset = onGetLyricsOffset,
                            lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                            onFlushLyricsOffset = onFlushLyricsOffset,
                            ambientThemeColor = ambientThemeColor,
                            onUserIsScrollingChange = { userIsScrollingLyrics = it },
                            onSeekTo = onSeekTo,
                            onForceFetchLyrics = { onForceFetchLyrics(song) },
                            onOpenSearchLyrics = { showSearchLyricsDialog = true },
                            onPickLrcFile = { lrcPickerLauncher.launch(Unit) },
                            onCloseLyrics = { showLyricsView = false },
                            coroutineScope = coroutineScope,
                            isTranscribeTranslateEnabled = isTranscribeTranslateEnabled,
                            audioTranscribeMode = audioTranscribeMode,
                            audioTranscribeTargetLang = audioTranscribeTargetLang,
                            isTranscribingLyrics = isTranscribingLyrics,
                            transcribeStatusMessage = transcribeStatusMessage,
                            transcribeErrorMessage = transcribeErrorMessage,
                            canUndoLyrics = canUndoLyrics,
                            transcribeLyricsPreview = transcribeLyricsPreview,
                            onSaveTranscribedLyrics = onSaveTranscribedLyrics,
                            onDiscardTranscribedLyrics = onDiscardTranscribedLyrics,
                            onRetranscribedLyrics = onRetranscribedLyrics,
                            onTranslateLyrics = onTranslateLyrics,
                            onTranscribeAudio = onTranscribeAudio,
                            onUndoLyricsChanges = onUndoLyricsChanges,
                            onClearTranscribeError = onClearTranscribeError,
                            onCancelTranscribeTranslate = onCancelTranscribeTranslate,
                            playbackPositionFlow = playbackPositionFlow
                        )
                    } else {
                        com.example.ui.screens.layouts.AlternateLyricsPanel(
                            lyricsLayout = currentLyricsLayout,
                            song = song,
                            currentLyrics = currentLyrics,
                            playbackState = playbackState,
                            positionMs = livePositionMs,
                            showLyricsView = true,
                            isLandscape = true,
                            userIsScrollingLyrics = userIsScrollingLyrics,
                            lyricsAutoScroll = lyricsAutoScroll,
                            onSaveLyricsOffset = onSaveLyricsOffset,
                            onGetLyricsOffset = onGetLyricsOffset,
                            lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                            onFlushLyricsOffset = onFlushLyricsOffset,
                            ambientThemeColor = ambientThemeColor,
                            onUserIsScrollingChange = { userIsScrollingLyrics = it },
                            onSeekTo = onSeekTo,
                            onTogglePlayPause = onTogglePlayPause,
                            onForceFetchLyrics = { onForceFetchLyrics(song) },
                            onOpenSearchLyrics = { showSearchLyricsDialog = true },
                            onPickLrcFile = { lrcPickerLauncher.launch(Unit) },
                            onCloseLyrics = { showLyricsView = false },
                            coroutineScope = coroutineScope,
                            isTranscribeTranslateEnabled = isTranscribeTranslateEnabled,
                            audioTranscribeMode = audioTranscribeMode,
                            audioTranscribeTargetLang = audioTranscribeTargetLang,
                            isTranscribingLyrics = isTranscribingLyrics,
                            transcribeStatusMessage = transcribeStatusMessage,
                            transcribeErrorMessage = transcribeErrorMessage,
                            canUndoLyrics = canUndoLyrics,
                            transcribeLyricsPreview = transcribeLyricsPreview,
                            onSaveTranscribedLyrics = onSaveTranscribedLyrics,
                            onDiscardTranscribedLyrics = onDiscardTranscribedLyrics,
                            onRetranscribedLyrics = onRetranscribedLyrics,
                            onTranslateLyrics = onTranslateLyrics,
                            onTranscribeAudio = onTranscribeAudio,
                            onUndoLyricsChanges = onUndoLyricsChanges,
                            onClearTranscribeError = onClearTranscribeError,
                            onCancelTranscribeTranslate = onCancelTranscribeTranslate,
                            playbackPositionFlow = playbackPositionFlow
                        )
                    }
                }
            }
        } else {
            val activeLyricsSyncOffsetMs = remember(song.id, lyricsSyncOffsetMs, currentLyrics) {
                lyricsSyncOffsetMs ?: onGetLyricsOffset?.invoke(song.id) ?: 0L
            }
            when (currentLayout) {
                com.example.ui.theme.NowPlayingLayout.VINYL_TURNTABLE -> {
                    com.example.ui.screens.layouts.NowPlayingVinylTurntable(
                        playbackState = playbackState,
                        positionMs = livePositionMs,
                        currentLyrics = currentLyrics,
                        audioRouteInfo = audioRouteInfo,
                        isCastingToTv = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST,
                        castDeviceName = castDeviceName,
                        onDismiss = onDismiss,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onSeekTo = onSeekTo,
                        onFavoriteToggle = onFavoriteToggle,
                        onToggleShuffle = onToggleShuffle,
                        onToggleRepeat = onToggleRepeat,
                        onOpenAudioOutputSwitcher = { showAudioOutputSheet = true },
                        onOpenQueueSheet = { showQueueSheet = true },
                        onOpenLyricsSheet = { showLyricsView = true },
                        onOpenSleepTimer = { showTimerDialog = true },
                        onOpenOptionsMenu = { showOptionsMenu = true },
                        waveformStyle = waveformStyle,
                        gesturePlaybackEnabled = gesturePlaybackEnabled,
                        playbackPositionFlow = playbackPositionFlow,
                        showVolumeBar = showVolumeBar,
                        showAdvancedSongInfo = showAdvancedSongInfo,
                        audioTechnicalInfo = audioTechnicalInfo,
                        showRemainingTime = showRemainingTime,
                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                        showSeekButtons = showSeekButtons,
                        backwardSeconds = backwardSeconds,
                        forwardSeconds = forwardSeconds,
                        onSeekBackward = onSeekBackward,
                        onSeekForward = onSeekForward,
                        showCurrentLyricLineInNowPlaying = showCurrentLyricLineInNowPlaying,
                        lyricsSyncOffsetMs = activeLyricsSyncOffsetMs,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                com.example.ui.theme.NowPlayingLayout.MINIMAL_GLASS -> {
                    com.example.ui.screens.layouts.NowPlayingMinimalGlass(
                        playbackState = playbackState,
                        positionMs = livePositionMs,
                        currentLyrics = currentLyrics,
                        audioRouteInfo = audioRouteInfo,
                        isCastingToTv = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST,
                        castDeviceName = castDeviceName,
                        onDismiss = onDismiss,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onSeekTo = onSeekTo,
                        onFavoriteToggle = onFavoriteToggle,
                        onToggleShuffle = onToggleShuffle,
                        onToggleRepeat = onToggleRepeat,
                        onOpenAudioOutputSwitcher = { showAudioOutputSheet = true },
                        onOpenQueueSheet = { showQueueSheet = true },
                        onOpenLyricsSheet = { showLyricsView = true },
                        onOpenSleepTimer = { showTimerDialog = true },
                        onOpenOptionsMenu = { showOptionsMenu = true },
                        waveformStyle = waveformStyle,
                        gesturePlaybackEnabled = gesturePlaybackEnabled,
                        playbackPositionFlow = playbackPositionFlow,
                        showVolumeBar = showVolumeBar,
                        showAdvancedSongInfo = showAdvancedSongInfo,
                        audioTechnicalInfo = audioTechnicalInfo,
                        showRemainingTime = showRemainingTime,
                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                        showSeekButtons = showSeekButtons,
                        backwardSeconds = backwardSeconds,
                        forwardSeconds = forwardSeconds,
                        onSeekBackward = onSeekBackward,
                        onSeekForward = onSeekForward,
                        showCurrentLyricLineInNowPlaying = showCurrentLyricLineInNowPlaying,
                        lyricsSyncOffsetMs = activeLyricsSyncOffsetMs,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                com.example.ui.theme.NowPlayingLayout.NEON_WAVEFORM -> {
                    com.example.ui.screens.layouts.NowPlayingNeonWaveform(
                        playbackState = playbackState,
                        positionMs = livePositionMs,
                        currentLyrics = currentLyrics,
                        audioRouteInfo = audioRouteInfo,
                        isCastingToTv = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST,
                        castDeviceName = castDeviceName,
                        onDismiss = onDismiss,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onSeekTo = onSeekTo,
                        onFavoriteToggle = onFavoriteToggle,
                        onToggleShuffle = onToggleShuffle,
                        onToggleRepeat = onToggleRepeat,
                        onOpenAudioOutputSwitcher = { showAudioOutputSheet = true },
                        onOpenQueueSheet = { showQueueSheet = true },
                        onOpenLyricsSheet = { showLyricsView = true },
                        onOpenSleepTimer = { showTimerDialog = true },
                        onOpenOptionsMenu = { showOptionsMenu = true },
                        waveformStyle = waveformStyle,
                        gesturePlaybackEnabled = gesturePlaybackEnabled,
                        playbackPositionFlow = playbackPositionFlow,
                        showVolumeBar = showVolumeBar,
                        showAdvancedSongInfo = showAdvancedSongInfo,
                        audioTechnicalInfo = audioTechnicalInfo,
                        showRemainingTime = showRemainingTime,
                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                        showSeekButtons = showSeekButtons,
                        backwardSeconds = backwardSeconds,
                        forwardSeconds = forwardSeconds,
                        onSeekBackward = onSeekBackward,
                        onSeekForward = onSeekForward,
                        showCurrentLyricLineInNowPlaying = showCurrentLyricLineInNowPlaying,
                        lyricsSyncOffsetMs = activeLyricsSyncOffsetMs,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                com.example.ui.theme.NowPlayingLayout.MODERN_BENTO -> {
                    // Full-Bleed Immersive Modern Bento View:
                    // Samples the authentic lower edge of the album cover so full-bleed artwork dissolves
                    // seamlessly into a velvety atmospheric stage with zero cutoff seam or muddy hue shift.
                    val cachedBottomStage = remember(song.id, song.artworkUri, song.path) {
                        com.example.util.ArtworkColorExtractor.getCachedBottomStageColorSync(context, song)
                    }
                    val extractedBottomStage by produceState<Color?>(
                        initialValue = cachedBottomStage,
                        keys = arrayOf<Any?>(song.id, song.artworkUri, song.path)
                    ) {
                        val extracted = com.example.util.ArtworkColorExtractor.extractBottomStageColorForSong(context, song)
                        if (extracted != null) value = extracted
                    }

                    fun Color.toVelvetStageTone(targetValue: Float, minSat: Float, maxSat: Float): Color {
                        val hsv = FloatArray(3)
                        android.graphics.Color.colorToHSV(this.toArgb(), hsv)
                        // Preserve neutral black & white / monochrome artworks as sleek dark charcoal
                        if (hsv[1] < 0.06f) {
                            hsv[1] = 0f
                            hsv[2] = (targetValue * 0.78f).coerceIn(0.13f, 0.22f)
                            return Color(android.graphics.Color.HSVToColor(hsv))
                        }
                        if (hsv[1] < 0.14f) {
                            hsv[1] = hsv[1].coerceAtMost(0.12f)
                        } else {
                            hsv[1] = hsv[1].coerceIn(minSat, maxSat)
                        }
                        hsv[2] = targetValue
                        return Color(android.graphics.Color.HSVToColor(hsv))
                    }

                    val rawBottomStageBase = remember(extractedBottomStage, ambientThemeColor) {
                        val stageSeed = extractedBottomStage ?: ambientThemeColor
                        stageSeed.toVelvetStageTone(
                            targetValue = 0.25f,
                            minSat = 0.28f,
                            maxSat = 0.44f
                        )
                    }
                    val rawBottomStageEnd = remember(rawBottomStageBase) {
                        rawBottomStageBase.toVelvetStageTone(
                            targetValue = 0.21f,
                            minSat = 0.28f,
                            maxSat = 0.44f
                        )
                    }
                    val bottomScrimColor by animateColorAsState(
                        targetValue = rawBottomStageBase,
                        animationSpec = tween(durationMillis = 420),
                        label = "bento_stage_top"
                    )
                    val bottomGradientEnd by animateColorAsState(
                        targetValue = rawBottomStageEnd,
                        animationSpec = tween(durationMillis = 420),
                        label = "bento_stage_bottom"
                    )
                    val bentoInk = Color.White
                    val bentoSubInk = Color.White.copy(alpha = 0.74f)
                    val pillBgColor = Color.White.copy(alpha = 0.13f)
                    val topOverlayPillBg = Color(0xFF222634).copy(alpha = 0.42f)

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                // Hold exact bottomScrimColor past the artwork box boundary (0.72f)
                                // so there is NEVER a horizontal color step or seam below the cover art
                                Brush.verticalGradient(
                                    0.00f to bottomScrimColor,
                                    0.72f to bottomScrimColor,
                                    1.00f to bottomGradientEnd
                                )
                            )
                    ) {
                        val bentoContainerMaxHeight = maxHeight
                        // 1. Upper Full-Bleed Edge-to-Edge Artwork with Gesture Support
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.67f)
                                .align(Alignment.TopCenter)
                        ) {
                            com.example.ui.components.AlbumArtGestureBox(
                                enabled = gesturePlaybackEnabled,
                                isPlaying = playbackState.isPlaying,
                                onTogglePlayPause = onTogglePlayPause,
                                onSkipPrevious = onSkipPrevious,
                                onSkipNext = onSkipNext,
                                modifier = Modifier.fillMaxSize()
                            ) {
                                AlbumArtView(
                                    song = song,
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 0,
                                    forceHighResOnline = true
                                )
                            }

                            // Smooth cubic ease-in atmospheric dissolve reaching 100% solid bottomScrimColor
                            // before the artwork box terminates so the lower image edge is completely invisible
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0.00f to Color.Transparent,
                                            0.36f to Color.Transparent,
                                            0.50f to bottomScrimColor.copy(alpha = 0.12f),
                                            0.62f to bottomScrimColor.copy(alpha = 0.34f),
                                            0.74f to bottomScrimColor.copy(alpha = 0.64f),
                                            0.84f to bottomScrimColor.copy(alpha = 0.90f),
                                            0.92f to bottomScrimColor,
                                            1.00f to bottomScrimColor
                                        )
                                    )
                            )
                        }

                        // Subtle Frosted Top Collapse Button Over Full-Bleed Artwork (legible on light & dark covers)
                        Row(
                            modifier = Modifier
                                .widthIn(max = adaptiveMetrics.playerContentMaxWidth)
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = if (adaptiveMetrics.isCompactNarrow) 12.dp else 18.dp, vertical = if (adaptiveMetrics.isShortScreen) 6.dp else 10.dp)
                                .align(Alignment.TopCenter),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = onDismiss,
                                shape = CircleShape,
                                color = topOverlayPillBg,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = "Collapse",
                                        tint = bentoInk,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }

                            val activeSongRepeatCount = if (playbackState.songRepeatTargetSongId == song.id) {
                                playbackState.songRepeatRemainingCount
                            } else 0

                            val effectiveCasting = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (effectiveCasting) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = Color(0xFF151822).copy(alpha = 0.72f),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                                        modifier = Modifier.testTag("now_playing_casting_tv_status")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Tv,
                                                contentDescription = "Playing in TV",
                                                tint = bentoInk,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = if (!castDeviceName.isNullOrBlank()) "Playing in TV · $castDeviceName" else "Playing in TV",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = bentoInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (activeSongRepeatCount > 0) {
                                    Surface(
                                        onClick = { showRepeatSongDialog = true },
                                        shape = RoundedCornerShape(50),
                                        color = topOverlayPillBg
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.RepeatOne,
                                                contentDescription = null,
                                                tint = bentoInk,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = "Repeat ${activeSongRepeatCount}×",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = bentoInk
                                            )
                                        }
                                    }
                                }
                                if (sleepTimerState.isActive) {
                                    Surface(
                                        onClick = { showTimerDialog = true },
                                        shape = RoundedCornerShape(50),
                                        color = topOverlayPillBg
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Timer,
                                                contentDescription = null,
                                                tint = bentoInk,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = "Timer Active",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = bentoInk
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 2. Lower Seamless Controls Overlay harmonized with the atmospheric velvet stage
                        val isDenseClassicOverlay = (showVolumeBar && (showAdvancedSongInfo || showSeekButtons)) || adaptiveMetrics.isShortScreen
                        Column(
                            modifier = Modifier
                                .widthIn(max = adaptiveMetrics.playerContentMaxWidth)
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(
                                    horizontal = if (adaptiveMetrics.isCompactNarrow) 16.dp else 24.dp,
                                    vertical = if (isDenseClassicOverlay) 8.dp else 14.dp
                                ),
                            verticalArrangement = Arrangement.spacedBy(
                                when {
                                    isDenseClassicOverlay -> 7.dp
                                    showVolumeBar -> 10.dp
                                    else -> 14.dp
                                }
                            )
                        ) {
                            // Title + Artist on Left, Circular Options (⋮) + Favorite (♡) on Right
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                ) {
                                    Text(
                                        text = song.displayTitle,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = bentoInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = song.displayArtist,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = bentoSubInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (showAdvancedSongInfo && audioTechnicalInfo != null) {
                                        Spacer(modifier = Modifier.height(3.dp))
                                        com.example.ui.components.AdvancedSongInfoRow(
                                            info = audioTechnicalInfo,
                                            inkColor = bentoInk,
                                            centered = false,
                                            usePillSurface = false
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Frosted Circular Options Button (⋮)
                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            showOptionsMenu = true
                                        },
                                        shape = CircleShape,
                                        color = pillBgColor,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.MoreVert,
                                                contentDescription = "Options",
                                                tint = bentoInk,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }

                                    // Frosted Circular Favorite Button (♡)
                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            onFavoriteToggle()
                                        },
                                        shape = CircleShape,
                                        color = if (song.isFavorite) BentoAccentPinkText.copy(alpha = 0.24f) else pillBgColor,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            com.example.ui.components.AnimatedFavoriteIcon(
                                                isFavorite = song.isFavorite,
                                                activeTint = BentoAccentPinkText,
                                                inactiveTint = bentoInk,
                                                size = 19.dp,
                                                contentDescription = "Favorite",
                                                animationKey = song.id
                                            )
                                        }
                                    }
                                }
                            }

                            com.example.ui.components.NowPlayingCurrentLyricBanner(
                                enabled = showCurrentLyricLineInNowPlaying,
                                hasSufficientSpace = !adaptiveMetrics.isShortScreen &&
                                    !isDenseClassicOverlay &&
                                    bentoContainerMaxHeight >= 590.dp,
                                currentLyrics = currentLyrics,
                                positionMs = livePositionMs,
                                playbackPositionFlow = playbackPositionFlow,
                                lyricsSyncOffsetMs = activeLyricsSyncOffsetMs,
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    showLyricsView = true
                                },
                                inkColor = bentoInk,
                                accentColor = Color.White,
                                containerColor = pillBgColor,
                                modifier = Modifier.fillMaxWidth()
                            )

                            // Seekbar / Waveform + Timestamps
                            Column(modifier = Modifier.fillMaxWidth()) {
                                com.example.ui.components.NowPlayingWaveformVisualizer(
                                    trackId = song.id,
                                    progressMs = livePositionMs,
                                    durationMs = playbackState.durationMs,
                                    isPlaying = playbackState.isPlaying,
                                    style = waveformStyle,
                                    accentColor = Color.White,
                                    onSeekTo = onSeekTo,
                                    playbackPositionFlow = playbackPositionFlow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(34.dp)
                                )

                                Spacer(modifier = Modifier.height(4.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    com.example.ui.components.PlaybackPositionText(
                                        playbackPositionFlow,
                                        livePositionMs,
                                        effectiveDurationMs,
                                        fontSize = 11.5.sp,
                                        color = bentoSubInk
                                    )
                                    com.example.ui.components.PlaybackDurationToggleText(
                                        playbackPositionFlow = playbackPositionFlow,
                                        positionMs = livePositionMs,
                                        durationMs = effectiveDurationMs,
                                        showRemainingTime = showRemainingTime,
                                        onToggleShowRemainingTime = onToggleShowRemainingTime,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = bentoSubInk
                                    )
                                }
                            }

                            // Refined, Sleeker Borderless Transport Controls matching reference proportions
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = if (isDenseClassicOverlay) 3.dp else 6.dp),
                                horizontalArrangement = if (showSeekButtons) Arrangement.SpaceBetween else Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (showSeekButtons) {
                                    com.example.ui.components.SeekIntervalButton(
                                        seconds = backwardSeconds,
                                        isForward = false,
                                        onClick = onSeekBackward,
                                        tint = bentoInk,
                                        iconSize = 27.dp,
                                        touchSize = 48.dp
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        onSkipPrevious()
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FastRewind,
                                        contentDescription = "Previous",
                                        tint = bentoInk,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        onTogglePlayPause()
                                    },
                                    modifier = Modifier.size(58.dp)
                                ) {
                                    Icon(
                                        imageVector = if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = bentoInk,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        HapticUtils.performClickHaptic(context)
                                        onSkipNext()
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FastForward,
                                        contentDescription = "Next",
                                        tint = bentoInk,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }

                                if (showSeekButtons) {
                                    com.example.ui.components.SeekIntervalButton(
                                        seconds = forwardSeconds,
                                        isForward = true,
                                        onClick = onSeekForward,
                                        tint = bentoInk,
                                        iconSize = 27.dp,
                                        touchSize = 48.dp
                                    )
                                }
                            }

                            if (showVolumeBar) {
                                com.example.ui.components.NowPlayingVolumeBar(
                                    inkColor = bentoInk,
                                    accentColor = Color.White,
                                    modifier = Modifier.padding(horizontal = 2.dp)
                                )
                            }

                            // Centered Audio Output Device Label (shows locked "Playing in TV" when casting)
                            val bentoCasting = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable(enabled = !bentoCasting) {
                                            HapticUtils.performClickHaptic(context)
                                            showAudioOutputSheet = true
                                        }
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                        .testTag("audio_output_route_button"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (bentoCasting) Icons.Default.Tv else audioRouteInfo.icon,
                                        contentDescription = if (bentoCasting) "Playing in TV" else "Audio Output Device",
                                        tint = if (bentoCasting) bentoInk else bentoSubInk,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = if (bentoCasting) "Playing in TV" else audioRouteInfo.name,
                                        fontSize = 12.sp,
                                        fontWeight = if (bentoCasting) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (bentoCasting) bentoInk else bentoSubInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (bentoCasting) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = "Output locked while casting",
                                            tint = bentoSubInk,
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            }

                            // Bottom Bar: Queue & Shuffle on Left, Split Frosted Pill (Output | Timer) in Center, Repeat & Lyrics on Right
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Left: Queue + Shuffle (Shuffle stays small when off, larger only when turned on)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    IconButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            showQueueSheet = true
                                        },
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                            contentDescription = "Up Next Queue",
                                            tint = bentoInk.copy(alpha = 0.88f),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    val isShuffleActive = playbackState.isShuffleEnabled
                                    IconButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            onToggleShuffle()
                                        },
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isShuffleActive) Icons.Default.Shuffle else Icons.Outlined.Shuffle,
                                            contentDescription = if (isShuffleActive) "Shuffle on" else "Shuffle off",
                                            tint = if (isShuffleActive) bentoInk else bentoInk.copy(alpha = 0.56f),
                                            modifier = Modifier.size(if (isShuffleActive) 23.dp else 18.dp)
                                        )
                                    }
                                }

                                // Center: Signature Split Frosted Pill [Audio Output | Sleep Timer]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            showAudioOutputSheet = true
                                        },
                                        enabled = !bentoCasting,
                                        shape = RoundedCornerShape(
                                            topStart = 22.dp,
                                            bottomStart = 22.dp,
                                            topEnd = 5.dp,
                                            bottomEnd = 5.dp
                                        ),
                                        color = if (bentoCasting) pillBgColor.copy(alpha = 0.08f) else pillBgColor,
                                        modifier = Modifier
                                            .width(54.dp)
                                            .height(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = if (bentoCasting) Icons.Default.Tv else Icons.Default.SpeakerGroup,
                                                contentDescription = if (bentoCasting) "Playing in TV (Output locked)" else "Switch Audio Output",
                                                tint = bentoInk.copy(alpha = if (bentoCasting) 0.58f else 0.92f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }

                                    Surface(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            showTimerDialog = true
                                        },
                                        shape = RoundedCornerShape(
                                            topStart = 5.dp,
                                            bottomStart = 5.dp,
                                            topEnd = 22.dp,
                                            bottomEnd = 22.dp
                                        ),
                                        color = if (sleepTimerState.isActive) Color.White.copy(alpha = 0.24f) else pillBgColor,
                                        modifier = Modifier
                                            .width(54.dp)
                                            .height(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.Timer,
                                                contentDescription = "Sleep Timer",
                                                tint = bentoInk.copy(alpha = if (sleepTimerState.isActive) 1.0f else 0.92f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                // Right: Repeat + Lyrics Badge
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    val isRepeatActive = playbackState.repeatMode != Player.REPEAT_MODE_OFF
                                    IconButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            onToggleRepeat()
                                        },
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (playbackState.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                            contentDescription = "Repeat",
                                            tint = if (isRepeatActive) bentoInk else bentoInk.copy(alpha = 0.58f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            HapticUtils.performClickHaptic(context)
                                            showLyricsView = !showLyricsView
                                        },
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ChatBubbleOutline,
                                            contentDescription = "Lyrics",
                                            tint = if (showLyricsView) bentoInk else bentoInk.copy(alpha = 0.88f),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showOptionsMenu) {
            val activeSongRepeatCount = if (playbackState.songRepeatTargetSongId == song.id) {
                playbackState.songRepeatRemainingCount
            } else 0
            com.example.ui.components.NowPlayingActionMenu(
                expanded = true,
                song = song,
                onDismissRequest = { showOptionsMenu = false },
                onOpenSleepTimer = {
                    showOptionsMenu = false
                    showTimerDialog = true
                },
                onAddToPlaylist = {
                    showOptionsMenu = false
                    onAddToPlaylist(song)
                },
                onRemoveFromPlaylist = {
                    showOptionsMenu = false
                    showRemoveFromPlaylistDialog = true
                },
                onPlayNext = {
                    showOptionsMenu = false
                    onPlayNext(song)
                },
                onOpenQueueSheet = {
                    showOptionsMenu = false
                    showQueueSheet = true
                },
                onChooseLrc = {
                    showOptionsMenu = false
                    lrcPickerLauncher.launch(Unit)
                },
                onSearchOnlineLyrics = {
                    showOptionsMenu = false
                    showSearchLyricsDialog = true
                },
                onEditTags = if (onEditTags != null) {
                    {
                        showOptionsMenu = false
                        onEditTags(song)
                    }
                } else null,
                onGoToAlbum = if (onGoToAlbum != null) {
                    {
                        showOptionsMenu = false
                        onGoToAlbum(song)
                    }
                } else null,
                onGoToArtist = if (onGoToArtist != null) {
                    {
                        showOptionsMenu = false
                        onGoToArtist(song)
                    }
                } else null,
                onOpenSonicStudio = {
                    showOptionsMenu = false
                    showSonicStudioSheet = true
                },
                activeRepeatCount = activeSongRepeatCount,
                onRepeatSong = {
                    showOptionsMenu = false
                    showRepeatSongDialog = true
                },
                onDeleteSong = {
                    showOptionsMenu = false
                    showDeleteConfirmDialog = true
                },
                isSleepTimerActive = sleepTimerState.isActive,
                onFavoriteToggle = onFavoriteToggle
            )
        }

        if (showSonicStudioSheet) {
            com.example.ui.components.SonicStudioBottomSheet(
                song = song,
                durationMs = effectiveDurationMs,
                fallbackPositionMs = livePositionMs,
                playbackPositionFlow = playbackPositionFlow,
                candidateSongs = playbackState.queue,
                onSeekTo = onSeekTo,
                onLaunchSonicDnaRadio = { radioQueue ->
                    if (radioQueue.isNotEmpty()) {
                        onUpdateQueue(radioQueue)
                    }
                },
                onDismiss = { showSonicStudioSheet = false }
            )
        }

        if (showRemoveFromPlaylistDialog && onGetPlaylistsContainingSong != null && onRemoveFromPlaylist != null) {
            com.example.ui.components.RemoveFromPlaylistDialog(
                song = song,
                onGetPlaylistsContainingSong = onGetPlaylistsContainingSong,
                onRemoveFromPlaylist = onRemoveFromPlaylist,
                onDismiss = { showRemoveFromPlaylistDialog = false }
            )
        }

    // Spotify-style Swipe-up Full Overlay Lyrics Panel (Works across all UI Themes & Layouts)
    AnimatedVisibility(
        visible = showLyricsView,
        enter = slideInVertically { it },
        exit = slideOutVertically { it }
    ) {
        val isCurrentDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val baseLyricsColor = if (isCurrentDark) MaterialTheme.colorScheme.background else Color.White
        val lyricsBg = if (nowPlayingGlassConfig.glassEnabled) {
            baseLyricsColor.copy(alpha = if (isCurrentDark) 0.80f else 0.86f)
        } else {
            baseLyricsColor
        }
        val lyricsGlassBrush = remember(
            nowPlayingGlassConfig.gradientEnabled,
            nowPlayingGlassConfig.glassEnabled,
            currentLayout,
            topArtworkColor,
            bottomArtworkColor,
            ambientThemeColor,
            isCurrentDark,
            baseLyricsColor
        ) {
            val useRichArtworkWash = currentLayout == com.example.ui.theme.NowPlayingLayout.NEON_WAVEFORM || nowPlayingGlassConfig.gradientEnabled
            if (useRichArtworkWash) {
                val topAlpha = if (nowPlayingGlassConfig.glassEnabled) 0.44f else 1f
                val midAlpha = if (nowPlayingGlassConfig.glassEnabled) 0.34f else 1f
                val botAlpha = if (nowPlayingGlassConfig.glassEnabled) 0.40f else 1f
                Brush.verticalGradient(
                    0.0f to androidx.compose.ui.graphics.lerp(baseLyricsColor, topArtworkColor, if (isCurrentDark) 0.30f else 0.24f).copy(alpha = topAlpha),
                    0.48f to androidx.compose.ui.graphics.lerp(baseLyricsColor, bottomArtworkColor, if (isCurrentDark) 0.16f else 0.18f).copy(alpha = midAlpha),
                    1.0f to androidx.compose.ui.graphics.lerp(baseLyricsColor, bottomArtworkColor, if (isCurrentDark) 0.24f else 0.22f).copy(alpha = botAlpha)
                )
            } else {
                Brush.verticalGradient(
                    0.0f to androidx.compose.ui.graphics.lerp(baseLyricsColor, ambientThemeColor, if (isCurrentDark) 0.22f else 0.14f),
                    0.45f to baseLyricsColor,
                    1.0f to androidx.compose.ui.graphics.lerp(baseLyricsColor, bottomArtworkColor, if (isCurrentDark) 0.16f else 0.10f)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(lyricsBg)
                .background(lyricsGlassBrush)
                .statusBarsPadding()
                .navigationBarsPadding()
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount > 40f) {
                            showLyricsView = false
                        }
                    }
                }
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (currentLyricsLayout == com.example.ui.theme.LyricsLayout.CLASSIC_DEFAULT) {
                LyricsPanelContent(
                    song = song,
                    currentLyrics = currentLyrics,
                    playbackState = playbackState,
                    positionMs = livePositionMs,
                    showLyricsView = showLyricsView,
                    userIsScrollingLyrics = userIsScrollingLyrics,
                    lyricsAutoScroll = lyricsAutoScroll,
                    onSaveLyricsOffset = onSaveLyricsOffset,
                    onGetLyricsOffset = onGetLyricsOffset,
                    lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                    onFlushLyricsOffset = onFlushLyricsOffset,
                    ambientThemeColor = ambientThemeColor,
                    onUserIsScrollingChange = { userIsScrollingLyrics = it },
                    onSeekTo = onSeekTo,
                    onForceFetchLyrics = { onForceFetchLyrics(song) },
                    onOpenSearchLyrics = { showSearchLyricsDialog = true },
                    onPickLrcFile = { lrcPickerLauncher.launch(Unit) },
                    onCloseLyrics = { showLyricsView = false },
                    coroutineScope = coroutineScope,
                    isTranscribeTranslateEnabled = isTranscribeTranslateEnabled,
                    audioTranscribeMode = audioTranscribeMode,
                    audioTranscribeTargetLang = audioTranscribeTargetLang,
                    isTranscribingLyrics = isTranscribingLyrics,
                    transcribeStatusMessage = transcribeStatusMessage,
                    transcribeErrorMessage = transcribeErrorMessage,
                    canUndoLyrics = canUndoLyrics,
                    transcribeLyricsPreview = transcribeLyricsPreview,
                    onSaveTranscribedLyrics = onSaveTranscribedLyrics,
                    onDiscardTranscribedLyrics = onDiscardTranscribedLyrics,
                    onRetranscribedLyrics = onRetranscribedLyrics,
                    onTranslateLyrics = onTranslateLyrics,
                    onTranscribeAudio = onTranscribeAudio,
                    onUndoLyricsChanges = onUndoLyricsChanges,
                    onClearTranscribeError = onClearTranscribeError,
                    onCancelTranscribeTranslate = onCancelTranscribeTranslate,
                    playbackPositionFlow = playbackPositionFlow
                )
            } else {
                com.example.ui.screens.layouts.AlternateLyricsPanel(
                    lyricsLayout = currentLyricsLayout,
                    song = song,
                    currentLyrics = currentLyrics,
                    playbackState = playbackState,
                    positionMs = livePositionMs,
                    showLyricsView = showLyricsView,
                    userIsScrollingLyrics = userIsScrollingLyrics,
                    lyricsAutoScroll = lyricsAutoScroll,
                    onSaveLyricsOffset = onSaveLyricsOffset,
                    onGetLyricsOffset = onGetLyricsOffset,
                    lyricsSyncOffsetMs = lyricsSyncOffsetMs,
                    onFlushLyricsOffset = onFlushLyricsOffset,
                    ambientThemeColor = ambientThemeColor,
                    onUserIsScrollingChange = { userIsScrollingLyrics = it },
                    onSeekTo = onSeekTo,
                    onTogglePlayPause = onTogglePlayPause,
                    onForceFetchLyrics = { onForceFetchLyrics(song) },
                    onOpenSearchLyrics = { showSearchLyricsDialog = true },
                    onPickLrcFile = { lrcPickerLauncher.launch(Unit) },
                    onCloseLyrics = { showLyricsView = false },
                    coroutineScope = coroutineScope,
                    isTranscribeTranslateEnabled = isTranscribeTranslateEnabled,
                    audioTranscribeMode = audioTranscribeMode,
                    audioTranscribeTargetLang = audioTranscribeTargetLang,
                    isTranscribingLyrics = isTranscribingLyrics,
                    transcribeStatusMessage = transcribeStatusMessage,
                    transcribeErrorMessage = transcribeErrorMessage,
                    canUndoLyrics = canUndoLyrics,
                    transcribeLyricsPreview = transcribeLyricsPreview,
                    onSaveTranscribedLyrics = onSaveTranscribedLyrics,
                    onDiscardTranscribedLyrics = onDiscardTranscribedLyrics,
                    onRetranscribedLyrics = onRetranscribedLyrics,
                    onTranslateLyrics = onTranslateLyrics,
                    onTranscribeAudio = onTranscribeAudio,
                    onUndoLyricsChanges = onUndoLyricsChanges,
                    onClearTranscribeError = onClearTranscribeError,
                    onCancelTranscribeTranslate = onCancelTranscribeTranslate,
                    playbackPositionFlow = playbackPositionFlow
                )
            }
        }
    }

        // Up Next Queue Bottom Sheet
        if (showQueueSheet) {
            com.example.ui.components.UpNextQueueSheet(
                playbackState = playbackState,
                onDismiss = { showQueueSheet = false },
                onSongClick = { index ->
                    onJumpToQueueItem(index)
                },
                onReorder = onReorderQueue,
                onUpdateQueue = onUpdateQueue,
                onRemoveFromQueue = onRemoveFromQueue,
                onToggleRepeat = onToggleRepeat,
                onToggleShuffle = onToggleShuffle,
                onRemoveDuplicates = onRemoveDuplicatesFromQueue,
                onPlayNext = onPlayNext,
                onAddToPlaylist = onAddToPlaylist,
                onEditTags = onEditTags,
                onGoToAlbum = onGoToAlbum,
                onGoToArtist = onGoToArtist,
                onSetSongRepeatCount = onSetSongRepeatCount,
                isTrackSleepTimerActive = sleepTimerState.isActive && sleepTimerState.mode == "SONGS"
            )
        }

        // Repeat This Song Count Dialog
        if (showRepeatSongDialog) {
            val activeSongRepeatCount = if (playbackState.songRepeatTargetSongId == song.id) {
                playbackState.songRepeatRemainingCount
            } else 0
            com.example.ui.components.RepeatSongDialog(
                song = song,
                currentRepeatCount = activeSongRepeatCount,
                isTrackSleepTimerActive = sleepTimerState.isActive && sleepTimerState.mode == "SONGS",
                onSetRepeatCount = { count ->
                    onSetSongRepeatCount(song, count)
                },
                onClearRepeat = {
                    onSetSongRepeatCount(song, 0)
                },
                onDismiss = { showRepeatSongDialog = false }
            )
        }

        // Sleep Timer Selection Dialog
        if (showTimerDialog) {
            com.example.ui.components.SleepTimerDialog(
                timerState = sleepTimerState,
                onStartTimerMinutes = { mins, finishLastSong ->
                    onStartSleepTimer(mins, finishLastSong)
                    showTimerDialog = false
                },
                onStartSongCount = { songs ->
                    onStartSongCountTimer(songs)
                    showTimerDialog = false
                },
                onAddMinutes = { extraMins ->
                    onAddSleepTimerMinutes(extraMins)
                },
                onAddSongs = { extraSongs ->
                    onAddSleepTimerSongs(extraSongs)
                },
                onCancelTimer = {
                    onCancelSleepTimer()
                    showTimerDialog = false
                },
                onDismiss = { showTimerDialog = false }
            )
        }

        // Audio Output Switcher Bottom Sheet
        if (showAudioOutputSheet) {
            AudioOutputSwitcherSheet(
                audioRouteInfo = audioRouteInfo,
                availableDevices = availableAudioDevices,
                isCastingToTv = isCastingToTv || audioRouteInfo.type == com.example.util.AudioDeviceType.TV_CAST,
                castDeviceName = castDeviceName,
                onSelectDevice = { device ->
                    onSelectAudioDevice(device)
                },
                onLaunchSystemSwitcher = {
                    onLaunchSystemOutputSwitcher()
                },
                onDismiss = { showAudioOutputSheet = false }
            )
        }

        // Delete Song Confirmation Dialog
        if (showDeleteConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirmDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                modifier = rememberAdaptiveAlertDialogModifier(AdaptiveDialogSize.COMPACT),
                title = { Text("Delete ${song.displayTitle}?", color = BentoTextPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "This will permanently delete the audio file from your device storage and remove it from your library, playlists, and queue.",
                        color = BentoTextSecondary,
                        fontSize = 14.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showDeleteConfirmDialog = false
                            onDeleteSong(song)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BentoAccentPinkText)
                    ) {
                        Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteConfirmDialog = false }) {
                        Text("Cancel", color = BentoTextSecondary)
                    }
                },
                containerColor = BentoCardSurface,
                shape = RoundedCornerShape(16.dp)
            )
        }

        // Preview Transcribed / Translated Lyrics Dialog
        if (transcribeLyricsPreview != null) {
            TranscribePreviewDialog(
                preview = transcribeLyricsPreview,
                onSave = { editedPreview -> onSaveTranscribedLyrics(editedPreview) },
                onDiscard = onDiscardTranscribedLyrics,
                onRetranscribe = { currentPreview -> onRetranscribedLyrics(currentPreview) }
            )
        }
    }
    }
    }
}

fun cleanLyricDisplayText(text: String): String {
    var cleaned = text
    // Remove bracketed, parenthesized or angled timestamps like [01:23.45], (01:23.45), <01:23.45>, [01:23], (01:23)
    cleaned = cleaned.replace(Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]"""), "")
    cleaned = cleaned.replace(Regex("""\(\d{1,3}:\d{2}(?:[.:]\d{1,3})?\)"""), "")
    cleaned = cleaned.replace(Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>"""), "")
    // Remove standalone leading or trailing timestamp like "01:23" or "01:23.45"
    cleaned = cleaned.replace(Regex("""^\s*\d{1,3}:\d{2}(?:[.:]\d{1,3})?\s*[-–—:]?\s*"""), "")
    cleaned = cleaned.replace(Regex("""\s*[-–—:]?\s*\d{1,3}:\d{2}(?:[.:]\d{1,3})?\s*$"""), "")
    // Remove any offset indicators like [offset: ...], (offset: ...), offset: +0.5s, +0.5s, +500ms
    cleaned = cleaned.replace(Regex("""\[offset:\s*[-+]?\d+(?:\.\d+)?(?:s|ms)?\]""", RegexOption.IGNORE_CASE), "")
    cleaned = cleaned.replace(Regex("""\(offset:\s*[-+]?\d+(?:\.\d+)?(?:s|ms)?\)""", RegexOption.IGNORE_CASE), "")
    cleaned = cleaned.replace(Regex("""\boffset:\s*[-+]?\d+(?:\.\d+)?(?:s|ms)?\b""", RegexOption.IGNORE_CASE), "")
    cleaned = cleaned.replace(Regex("""\[[-+]\d+(?:\.\d+)?(?:s|ms)\]""", RegexOption.IGNORE_CASE), "")
    cleaned = cleaned.replace(Regex("""\([-+]\d+(?:\.\d+)?(?:s|ms)\)""", RegexOption.IGNORE_CASE), "")
    // Remove any metadata tags like [by: ...], [ti: ...], etc.
    cleaned = cleaned.replace(Regex("""\[(?:ti|ar|al|by|length|re|ve):[^\]]*\]""", RegexOption.IGNORE_CASE), "")
    // Replace any musical score/note emojis with the bold musical note character ♪
    cleaned = cleaned
        .replace("🎼", "♪")
        .replace("🎵", "♪")
        .replace("🎶", "♪")
        .replace(Regex("""^\[?\(?(?:music|instrumental|bgm)\)?\]?$""", RegexOption.IGNORE_CASE), "♪")
        .trim()
    return if (cleaned.isEmpty() || cleaned.all { it == '♪' || it.isWhitespace() }) "♪" else cleaned
}

@Composable
private fun LyricsPanelContent(
    song: Song,
    currentLyrics: Lyrics?,
    playbackState: PlaybackState,
    positionMs: Long = playbackState.positionMs,
    playbackPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>? = null,
    showLyricsView: Boolean,
    userIsScrollingLyrics: Boolean,
    isLandscape: Boolean = false,
    lyricsAutoScroll: Boolean = true,
    onSaveLyricsOffset: ((Long, Long) -> Unit)? = null,
    onGetLyricsOffset: ((Long) -> Long)? = null,
    lyricsSyncOffsetMs: Long? = null,
    onFlushLyricsOffset: ((Long) -> Unit)? = null,
    ambientThemeColor: Color = BentoPrimary,
    onUserIsScrollingChange: (Boolean) -> Unit,
    onSeekTo: (Long) -> Unit,
    onForceFetchLyrics: () -> Unit,
    onOpenSearchLyrics: () -> Unit = {},
    onPickLrcFile: () -> Unit,
    onCloseLyrics: () -> Unit,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    isTranscribeTranslateEnabled: Boolean = false,
    audioTranscribeMode: String = "OFF",
    audioTranscribeTargetLang: String = "ta",
    isTranscribingLyrics: Boolean = false,
    transcribeStatusMessage: String? = null,
    transcribeErrorMessage: String? = null,
    canUndoLyrics: Boolean = false,
    transcribeLyricsPreview: TranscribeLyricsPreview? = null,
    onSaveTranscribedLyrics: (TranscribeLyricsPreview) -> Unit = {},
    onDiscardTranscribedLyrics: () -> Unit = {},
    onRetranscribedLyrics: (TranscribeLyricsPreview) -> Unit = {},
    onTranslateLyrics: (Song, TranscribeLanguage) -> Unit = { _, _ -> },
    onTranscribeAudio: (Song, TranscribeLanguage) -> Unit = { _, _ -> },
    onUndoLyricsChanges: (Long) -> Unit = {},
    onClearTranscribeError: () -> Unit = {},
    onCancelTranscribeTranslate: () -> Unit = {}
) {
    val livePositionState = playbackPositionFlow?.collectAsStateWithLifecycle(initialValue = positionMs)
    val context = LocalContext.current
    var syncOffsetMs by remember(song.id) {
        mutableLongStateOf(lyricsSyncOffsetMs ?: onGetLyricsOffset?.invoke(song.id) ?: 0L)
    }
    LaunchedEffect(song.id, lyricsSyncOffsetMs, currentLyrics) {
        syncOffsetMs = lyricsSyncOffsetMs ?: onGetLyricsOffset?.invoke(song.id) ?: 0L
    }
    var showOffsetDialog by remember { mutableStateOf(false) }
    var showTranscribeDialog by remember { mutableStateOf(false) }
    var showApiKeyGuideDialog by remember { mutableStateOf(false) }
    var transcribeDialogInitialMode by remember { mutableStateOf(AudioTranscribeMode.TRANSLATE) }

    val syncedLines = remember(currentLyrics) {
        try {
            currentLyrics?.parseSyncedLines() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    val glassConfig = LocalGlassThemeConfig.current
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val classicSurfaceBg = if (isDarkTheme) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f) else Color(0xFFF1F5F9)
    val classicBorderColor = if (isDarkTheme) Color.White.copy(alpha = 0.14f) else Color(0xFFE2E8F0)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .testTag("lyrics_panel_classic_default")
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Header Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Lyrics",
                            fontSize = if (isLandscape) 18.sp else 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDarkTheme) Color.White else Color(0xFF0F172A)
                        )
                        if (syncedLines.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .background(if (isDarkTheme) BentoPrimary.copy(alpha = 0.2f) else BentoPrimary.copy(alpha = 0.12f), CircleShape)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("SYNCED", fontSize = 10.sp, color = BentoPrimary, fontWeight = FontWeight.Bold)
                            }
                        } else if (!currentLyrics?.plainLyrics.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .background(if (isDarkTheme) BentoCardPurple else Color(0xFFF1F5F9), CircleShape)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("PLAIN TEXT", fontSize = 10.sp, color = if (isDarkTheme) BentoTextSecondary else Color(0xFF475569), fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    Text(
                        text = song.displayTitle,
                        fontSize = 12.sp,
                        color = BentoPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val hasLyrics = syncedLines.isNotEmpty() || !currentLyrics?.plainLyrics.isNullOrBlank()

                    // Top Bar Search Lyrics Icon Button
                    Surface(
                        onClick = {
                            com.example.util.HapticUtils.performClickHaptic(context)
                            onOpenSearchLyrics()
                        },
                        shape = CircleShape,
                        color = classicSurfaceBg,
                        border = androidx.compose.foundation.BorderStroke(1.dp, classicBorderColor),
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("lyrics_top_bar_search_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search lyrics",
                                tint = if (isDarkTheme) Color.White else Color(0xFF1E293B),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Offset button (on tab bar - text represent)
                    if (syncedLines.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                showOffsetDialog = true
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = if (syncOffsetMs != 0L) BentoPrimary else (if (isDarkTheme) Color.White else Color(0xFF1E293B))
                            ),
                            modifier = Modifier.testTag("lyrics_offset_tab_button")
                        ) {
                            val offsetText = if (syncOffsetMs == 0L) {
                                "Offset"
                            } else {
                                val sec = syncOffsetMs / 1000.0
                                if (syncOffsetMs > 0) "Offset +${"%.1f".format(sec)}s" else "Offset ${"%.1f".format(sec)}s"
                            }
                            Text(offsetText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (isTranscribeTranslateEnabled) {
                        Surface(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                transcribeDialogInitialMode = if (hasLyrics) AudioTranscribeMode.TRANSLATE else AudioTranscribeMode.TRANSCRIBE
                                showTranscribeDialog = true
                            },
                            shape = CircleShape,
                            color = BentoPrimary.copy(alpha = 0.16f),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.4f)),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (hasLyrics) Icons.Default.Translate else Icons.Default.GraphicEq,
                                    contentDescription = if (hasLyrics) "Translate lyrics (💬)" else "Transcribe song audio (♪)",
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    TextButton(
                        onClick = onPickLrcFile,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = BentoPrimary)
                    ) {
                        Text(".LRC File", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    if (!isLandscape) {
                        Surface(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onCloseLyrics()
                            },
                            shape = CircleShape,
                            color = classicSurfaceBg,
                            border = androidx.compose.foundation.BorderStroke(1.dp, classicBorderColor),
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("lyrics_close_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Close Lyrics",
                                    tint = if (isDarkTheme) Color.White else Color(0xFF1E293B),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // AI Transcription / Translation Progress State
            AnimatedVisibility(
                visible = isTranscribingLyrics,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    color = BentoPrimary.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = BentoPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = transcribeStatusMessage ?: "Processing lyrics...",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = BentoTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onCancelTranscribeTranslate()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("lyrics_transcribe_cancel_button")
                        ) {
                            Text(
                                text = "Cancel",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = BentoPrimary
                            )
                        }
                    }
                }
            }

            // AI Transcription / Translation Error Banner
            AnimatedVisibility(
                visible = transcribeErrorMessage != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                val hasLyrics = syncedLines.isNotEmpty() || !currentLyrics?.plainLyrics.isNullOrBlank()
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    color = Color(0xFFFF5252).copy(alpha = 0.15f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(16.dp))
                        Text(
                            text = transcribeErrorMessage ?: "An error occurred",
                            fontSize = 11.5.sp,
                            color = BentoTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                onClearTranscribeError()
                                transcribeDialogInitialMode = if (hasLyrics) AudioTranscribeMode.TRANSLATE else AudioTranscribeMode.TRANSCRIBE
                                showTranscribeDialog = true
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("Retry", fontSize = 11.sp, color = BentoPrimary, fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = onClearTranscribeError,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = BentoTextSecondary, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }

            if (syncedLines.isNotEmpty()) {
                val lyricsContentKey = remember(syncedLines) { syncedLines.hashCode() to syncedLines.size }
                val listState = rememberLazyListState()
                var userHasManuallyScrolled by remember(song.id, lyricsContentKey) { mutableStateOf(false) }
                var lastAppliedOffsetMs by remember(song.id) { mutableLongStateOf(syncOffsetMs) }
                val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
                val highlightedIndex by remember(syncedLines, syncOffsetMs, positionMs, livePositionState) {
                    derivedStateOf {
                        if (syncedLines.isEmpty()) return@derivedStateOf -1
                        val liveVal = livePositionState?.value
                        val rawPos = if (liveVal != null && (liveVal > 0L || positionMs == 0L)) liveVal else positionMs
                        val effectivePos = rawPos + syncOffsetMs
                        if (effectivePos < syncedLines[0].first) -1
                        else Lyrics.findActiveLineIndex(syncedLines, effectivePos)
                    }
                }
                val scrollIndex = if (syncedLines.isEmpty()) 0 else highlightedIndex.coerceAtLeast(0)

                // Track manually viewed lyric index (closest to vertical center of list)
                val manuallyViewedIndex by remember(listState, scrollIndex) {
                    derivedStateOf {
                        val layoutInfo = listState.layoutInfo
                        val visible = layoutInfo.visibleItemsInfo
                        if (visible.isEmpty()) scrollIndex
                        else {
                            val center = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
                            visible.minByOrNull { item ->
                                val itemCenter = item.offset + item.size / 2
                                kotlin.math.abs(itemCenter - center)
                            }?.index ?: scrollIndex
                        }
                    }
                }

                val latestSyncOffsetMs by rememberUpdatedState(syncOffsetMs)
                val latestSyncedLines by rememberUpdatedState(syncedLines)
                val latestAutoScroll by rememberUpdatedState(lyricsAutoScroll)
                val latestPositionMs by rememberUpdatedState(positionMs)

                // Detect when user manually drags/scrolls the list
                LaunchedEffect(isUserDragging) {
                    if (isUserDragging) {
                        userHasManuallyScrolled = true
                        onUserIsScrollingChange(true)
                    }
                }

                // Initial auto-scroll when opening lyrics, song changes, or new lyrics load (search/translate/transcribe)
                LaunchedEffect(song.id, lyricsContentKey, showLyricsView) {
                    if (showLyricsView) {
                        userHasManuallyScrolled = false
                        onUserIsScrollingChange(false)
                        if (latestAutoScroll && latestSyncedLines.isNotEmpty()) {
                            val liveVal = livePositionState?.value
                            val rawPos = if (liveVal != null && (liveVal > 0L || latestPositionMs == 0L)) liveVal else latestPositionMs
                            val effPos = rawPos + latestSyncOffsetMs
                            val targetIdx = if (effPos < latestSyncedLines[0].first) 0
                            else Lyrics.findActiveLineIndex(latestSyncedLines, effPos).coerceAtLeast(0)
                            if (targetIdx in latestSyncedLines.indices) {
                                withFrameNanos { }
                                listState.scrollToItem(targetIdx, 0)
                            }
                        }
                    }
                }

                // Immediately re-lock whenever the user adjusts syncOffsetMs
                LaunchedEffect(syncOffsetMs) {
                    if (syncOffsetMs != lastAppliedOffsetMs) {
                        lastAppliedOffsetMs = syncOffsetMs
                        userHasManuallyScrolled = false
                        onUserIsScrollingChange(false)
                        if (!lyricsAutoScroll && scrollIndex in syncedLines.indices) {
                            listState.animateScrollToItem(scrollIndex, 0)
                        }
                    }
                }

                // Auto-scroll to current line when setting is enabled AND user has not manually scrolled away
                LaunchedEffect(lyricsContentKey, scrollIndex, userHasManuallyScrolled, lyricsAutoScroll) {
                    if (lyricsAutoScroll && !userHasManuallyScrolled && scrollIndex in syncedLines.indices) {
                        listState.animateScrollToItem(scrollIndex, 0)
                    }
                }

                // Re-sync to currently playing line when seeking (>2.5s jump) occurs, without restarting on offset drags
                LaunchedEffect(song.id, playbackPositionFlow) {
                    var lastRawPos = playbackPositionFlow?.value ?: positionMs
                    if (playbackPositionFlow != null) {
                        playbackPositionFlow.collect { rawPos ->
                            if (kotlin.math.abs(rawPos - lastRawPos) > 2500L) {
                                userHasManuallyScrolled = false
                                onUserIsScrollingChange(false)
                                val effPos = rawPos + latestSyncOffsetMs
                                val idx = Lyrics.findActiveLineIndex(latestSyncedLines, effPos).coerceAtLeast(0)
                                if (latestAutoScroll && idx in latestSyncedLines.indices) {
                                    listState.animateScrollToItem(idx, 0)
                                }
                            }
                            lastRawPos = rawPos
                        }
                    }
                }

                // Sync button visibility logic:
                // Auto-scroll ON: show when user has manually scrolled away
                // Auto-scroll OFF: show ONLY when user's manually viewed position differs from active playing line
                val shouldShowSyncButton = if (lyricsAutoScroll) {
                    userHasManuallyScrolled
                } else {
                    manuallyViewedIndex != scrollIndex
                }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val halfHeight = maxHeight / 2
                    val lyricVerticalPadding = (halfHeight - (if (isLandscape) 24.dp else 32.dp)).coerceAtLeast(40.dp)

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = {
                                        userHasManuallyScrolled = true
                                        onUserIsScrollingChange(true)
                                    },
                                    onDrag = { _, _ ->
                                        userHasManuallyScrolled = true
                                        onUserIsScrollingChange(true)
                                    }
                                )
                            },
                        contentPadding = PaddingValues(top = lyricVerticalPadding, bottom = lyricVerticalPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(
                            items = syncedLines,
                            key = { index, pair -> "${index}_${pair.first}" }
                        ) { index, (timeMs, lineText) ->
                            val isCurrentLine = index == highlightedIndex
                            val lineScale by androidx.compose.animation.core.animateFloatAsState(
                                targetValue = if (isCurrentLine) 1.05f else 0.95f,
                                animationSpec = androidx.compose.animation.core.spring(
                                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy,
                                    stiffness = androidx.compose.animation.core.Spring.StiffnessLow
                                ),
                                label = "lyricScale"
                            )

                            val activeLineBg = if (isDarkTheme) {
                                ambientThemeColor.copy(alpha = if (glassConfig.enabled) 0.36f else 0.32f)
                            } else {
                                ambientThemeColor.copy(alpha = if (glassConfig.enabled) 0.20f else 0.15f)
                            }
                            val activeLineBorder = if (isDarkTheme) ambientThemeColor.copy(alpha = 0.72f) else ambientThemeColor.copy(alpha = 0.78f)
                            val currentLineTextColor = if (isDarkTheme) Color.White else Color(0xFF0F172A)
                            val inactiveLineTextColor = if (isDarkTheme) Color.White.copy(alpha = 0.78f) else Color(0xFF1E293B).copy(alpha = 0.75f)
                            val cleanDisplayText = remember(lineText) { cleanLyricDisplayText(lineText) }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (isCurrentLine) activeLineBg else Color.Transparent
                                    )
                                    .border(
                                        width = if (isCurrentLine) 1.5.dp else 0.dp,
                                        color = if (isCurrentLine) activeLineBorder else Color.Transparent,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable {
                                        val targetSeekMs = (timeMs - syncOffsetMs).coerceAtLeast(0L)
                                        userHasManuallyScrolled = false
                                        onUserIsScrollingChange(false)
                                        onSeekTo(targetSeekMs)
                                    }
                                    .padding(vertical = if (isLandscape) 10.dp else 12.dp, horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = cleanDisplayText,
                                        fontSize = if (isCurrentLine) (if (isLandscape) 19.sp else 22.sp) else (if (isLandscape) 14.sp else 16.sp),
                                        fontWeight = if (isCurrentLine) FontWeight.Bold else FontWeight.SemiBold,
                                        color = if (isCurrentLine) currentLineTextColor else inactiveLineTextColor,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                scaleX = lineScale
                                                scaleY = lineScale
                                                alpha = if (isCurrentLine) 1.0f else (if (isDarkTheme) 0.70f else 0.65f)
                                            }
                                    )
                                }
                            }
                        }
                    }

                    // Floating Sync, Offset, and Search buttons at bottom-left:
                    // All appear and disappear together following the exact same auto-reveal and auto-hide logic!
                    androidx.compose.animation.AnimatedVisibility(
                        visible = shouldShowSyncButton,
                        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(),
                        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = 16.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    com.example.util.HapticUtils.performClickHaptic(context)
                                    userHasManuallyScrolled = false
                                    onUserIsScrollingChange(false)
                                    coroutineScope.launch {
                                        if (scrollIndex in syncedLines.indices) {
                                            listState.animateScrollToItem(scrollIndex)
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary),
                                shape = RoundedCornerShape(20.dp),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = "Sync to current line", tint = BentoOnPrimary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sync", color = BentoOnPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }

                            // Offset option with icon represent alone
                            Surface(
                                onClick = {
                                    com.example.util.HapticUtils.performClickHaptic(context)
                                    showOffsetDialog = true
                                },
                                shape = CircleShape,
                                color = if (syncOffsetMs != 0L) BentoPrimary else classicSurfaceBg,
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = if (syncOffsetMs != 0L) BentoPrimary else classicBorderColor
                                ),
                                shadowElevation = 6.dp,
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("lyrics_offset_sync_icon_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = "Adjust lyrics offset",
                                        tint = if (syncOffsetMs != 0L) BentoOnPrimary else (if (isDarkTheme) Color.White else Color(0xFF1E293B)),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            // Search lyrics option (with icon and search lyrics label, auto-hides and auto-reveals alongside sync and offset)
                            Button(
                                onClick = {
                                    com.example.util.HapticUtils.performClickHaptic(context)
                                    onOpenSearchLyrics()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = classicSurfaceBg,
                                    contentColor = if (isDarkTheme) Color.White else Color(0xFF1E293B)
                                ),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = classicBorderColor
                                ),
                                shape = RoundedCornerShape(20.dp),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("lyrics_search_bottom_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Search lyrics",
                                    tint = if (isDarkTheme) Color.White else Color(0xFF1E293B),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Search Lyrics",
                                    color = if (isDarkTheme) Color.White else Color(0xFF1E293B),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            } else {
                // Unsynced or Plain Lyrics View with Scroll Support
                val plainLyricsText = currentLyrics?.plainLyrics
                if (!plainLyricsText.isNullOrBlank()) {
                    val plainLines = remember(plainLyricsText) { plainLyricsText.lines().filter { it.isNotBlank() } }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(plainLines) { _, lineText ->
                            val cleanLine = remember(lineText) { cleanLyricDisplayText(lineText) }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = cleanLine,
                                    fontSize = if (isLandscape) 15.sp else 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isDarkTheme) Color.White.copy(alpha = 0.92f) else Color(0xFF0F172A),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onPickLrcFile,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.6f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoPrimary)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = BentoPrimary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Change or Pick .LRC", fontSize = 12.sp, color = BentoPrimary)
                                }
                                OutlinedButton(
                                    onClick = onOpenSearchLyrics,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.6f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoPrimary)
                                ) {
                                    Icon(Icons.Default.Search, contentDescription = null, tint = BentoPrimary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Search Online", fontSize = 12.sp, color = BentoPrimary)
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (currentLyrics?.source == "loading") {
                            androidx.compose.material3.CircularProgressIndicator(
                                color = BentoPrimary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Fetching Lyrics...",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BentoTextSecondary,
                                textAlign = TextAlign.Center
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = BentoPrimary,
                                modifier = Modifier.size(38.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "No lyrics found for this track",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDarkTheme) BentoTextPrimary else Color(0xFF0F172A),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Try searching manually with the exact song name spelling, or add your Gemini API key in Settings → Audio & Sound to transcribe the audio and get lyrics in your desired language.",
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Normal,
                                color = if (isDarkTheme) BentoTextSecondary else Color(0xFF475569),
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .widthIn(max = 360.dp)
                                    .padding(horizontal = 10.dp)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onForceFetchLyrics,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isDarkTheme) BentoCardDarkPurple else Color(0xFFF1F5F9)
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (isDarkTheme) Color.Transparent else Color(0xFFCBD5E1))
                                ) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null, tint = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B), modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Auto Fetch", fontSize = 12.sp, color = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B))
                                }
                                Button(
                                    onClick = onPickLrcFile,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isDarkTheme) BentoCardDarkPurple else Color(0xFFF1F5F9)
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (isDarkTheme) Color.Transparent else Color(0xFFCBD5E1))
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B), modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Local .LRC", fontSize = 12.sp, color = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B))
                                }
                                Button(
                                    onClick = onOpenSearchLyrics,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isDarkTheme) BentoCardDarkPurple else Color(0xFFF1F5F9)
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (isDarkTheme) Color.Transparent else Color(0xFFCBD5E1))
                                ) {
                                    Icon(Icons.Default.Search, contentDescription = null, tint = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B), modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Search", fontSize = 12.sp, color = if (isDarkTheme) BentoTextPrimary else Color(0xFF1E293B))
                                }
                            }
                            if (isTranscribeTranslateEnabled) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Button(
                                    onClick = {
                                        transcribeDialogInitialMode = AudioTranscribeMode.TRANSCRIBE
                                        showTranscribeDialog = true
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BentoPrimary.copy(alpha = 0.18f)),
                                    border = BorderStroke(1.dp, BentoPrimary)
                                ) {
                                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = BentoPrimary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Transcribe Audio (♪)", fontSize = 12.sp, color = BentoPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Surface(
                                onClick = {
                                    HapticUtils.performClickHaptic(context)
                                    showApiKeyGuideDialog = true
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = BentoPrimary.copy(alpha = if (isDarkTheme) 0.14f else 0.09f),
                                border = BorderStroke(1.dp, BentoPrimary.copy(alpha = 0.34f)),
                                modifier = Modifier
                                    .widthIn(max = 340.dp)
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("lyrics_how_to_find_api_key_button")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                            contentDescription = null,
                                            tint = BentoPrimary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Text(
                                            text = "How do I add / find my Gemini API key?",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = BentoPrimary
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "Open API key instructions",
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } // Close else
        } // Close main Column

        if (showApiKeyGuideDialog) {
            GeminiApiKeyGuideDialog(
                onDismiss = { showApiKeyGuideDialog = false }
            )
        }

        // Language & Operation Selection Dialog
        if (showTranscribeDialog) {
            val configuredLang = TranscribeLanguage.fromCode(audioTranscribeTargetLang)
            val configuredMode = AudioTranscribeMode.fromId(audioTranscribeMode)
            val hasExistingLyrics = syncedLines.isNotEmpty() || !currentLyrics?.plainLyrics.isNullOrBlank()

            TranscribeLanguageDialog(
                song = song,
                initialMode = if (configuredMode != AudioTranscribeMode.OFF) configuredMode else transcribeDialogInitialMode,
                initialLanguage = configuredLang,
                hasExistingLyrics = hasExistingLyrics,
                onDismiss = { showTranscribeDialog = false },
                onStartOperation = { mode, language ->
                    showTranscribeDialog = false
                    if (mode == AudioTranscribeMode.TRANSCRIBE) {
                        onTranscribeAudio(song, language)
                    } else if (mode == AudioTranscribeMode.TRANSLATE) {
                        onTranslateLyrics(song, language)
                    }
                }
            )
        }

        // Preview Transcribed / Translated Lyrics Dialog
        if (transcribeLyricsPreview != null) {
            TranscribePreviewDialog(
                preview = transcribeLyricsPreview,
                onSave = { editedPreview -> onSaveTranscribedLyrics(editedPreview) },
                onDiscard = onDiscardTranscribedLyrics,
                onRetranscribe = { currentPreview -> onRetranscribedLyrics(currentPreview) }
            )
        }

        // Lyrics Offset Adjustment Dialog
        if (showOffsetDialog) {
            LyricsOffsetDialog(
                song = song,
                currentOffsetMs = syncOffsetMs,
                onOffsetChanged = { newOffset ->
                    syncOffsetMs = newOffset
                    onSaveLyricsOffset?.invoke(song.id, newOffset)
                },
                onDismiss = {
                    showOffsetDialog = false
                    onFlushLyricsOffset?.invoke(song.id)
                },
                syncedLines = syncedLines,
                positionMs = livePositionState?.value ?: positionMs,
                playbackPositionFlow = playbackPositionFlow
            )
        }
    }
}
