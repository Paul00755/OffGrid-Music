package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Playlist
import com.example.data.model.SmartPlaylist
import com.example.data.model.Song
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.service.SleepTimerManager
import com.example.ui.screens.PlaylistDetailScreen
import com.example.ui.screens.PlaylistsScreen
import com.example.ui.screens.SmartPlaylistDetailScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class PlaylistQueueActionsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    private val playlistSongs = listOf(
        Song(
            id = 101L,
            title = "Midnight Drive",
            artist = "Neon Pulse",
            album = "Nightscapes",
            genre = "Synthwave",
            durationMs = 210_000L,
            path = "/storage/emulated/0/Music/midnight_drive.mp3",
            contentUriString = "content://media/external/audio/media/101"
        ),
        Song(
            id = 102L,
            title = "Solaris Echo",
            artist = "Ambient Collective",
            album = "Orbital",
            genre = "Ambient",
            durationMs = 195_000L,
            path = "/storage/emulated/0/Music/solaris_echo.mp3",
            contentUriString = "content://media/external/audio/media/102"
        ),
        Song(
            id = 103L,
            title = "Velvet Skyline",
            artist = "Neon Pulse",
            album = "Nightscapes",
            genre = "Synthwave",
            durationMs = 225_000L,
            path = "/storage/emulated/0/Music/velvet_skyline.mp3",
            contentUriString = "content://media/external/audio/media/103"
        )
    )

    private val primaryPlaylist = Playlist(
        id = 1L,
        name = "Late Night Synth",
        songCount = playlistSongs.size,
        totalDurationMs = playlistSongs.sumOf { it.durationMs }
    )

    private val secondaryPlaylist = Playlist(
        id = 2L,
        name = "Chill Focus",
        songCount = 2,
        totalDurationMs = 360_000L
    )

    private val sampleSmartPlaylist = SmartPlaylist(
        id = 10L,
        name = "Synthwave Essentials",
        genreFilter = "Synthwave"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        ShadowToast.reset()
    }

    @Test
    fun bentoGridLayoutExposesPlayNextAndAddToQueueForPlaylistsAndSmartPlaylists() {
        val playNextPlaylists = mutableListOf<Long>()
        val queuedPlaylists = mutableListOf<Long>()
        val playNextSmart = mutableListOf<Long>()
        val queuedSmart = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistsScreen(
                    playlists = listOf(primaryPlaylist),
                    smartPlaylists = listOf(sampleSmartPlaylist),
                    allSongs = playlistSongs,
                    playlistViewMode = "GRID",
                    playlistsLayout = "BENTO_GRID",
                    onCreatePlaylist = {},
                    onPlaylistClick = {},
                    onPlayNext = { playNextPlaylists.add(it.id) },
                    onAddToQueue = { queuedPlaylists.add(it.id) },
                    onPlaySmartPlaylistNext = { playNextSmart.add(it.id) },
                    onAddSmartPlaylistToQueue = { queuedSmart.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Standard playlist card -> ActionSheet -> Play Next & Add to Queue
        composeTestRule.onNodeWithTag("playlist_grid_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), playNextPlaylists)

        composeTestRule.onNodeWithTag("playlist_grid_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), queuedPlaylists)

        // Smart playlist card -> ActionSheet -> Play Next & Add to Queue
        composeTestRule.onNodeWithTag("playlist_grid_smart_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), playNextSmart)

        composeTestRule.onNodeWithTag("playlist_grid_smart_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), queuedSmart)
    }

    @Test
    fun bentoListLayoutExposesPlayNextAndAddToQueueForPlaylistsAndSmartPlaylists() {
        val playNextPlaylists = mutableListOf<Long>()
        val queuedPlaylists = mutableListOf<Long>()
        val playNextSmart = mutableListOf<Long>()
        val queuedSmart = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistsScreen(
                    playlists = listOf(primaryPlaylist),
                    smartPlaylists = listOf(sampleSmartPlaylist),
                    allSongs = playlistSongs,
                    playlistViewMode = "LIST",
                    playlistsLayout = "BENTO_GRID",
                    onCreatePlaylist = {},
                    onPlaylistClick = {},
                    onPlayNext = { playNextPlaylists.add(it.id) },
                    onAddToQueue = { queuedPlaylists.add(it.id) },
                    onPlaySmartPlaylistNext = { playNextSmart.add(it.id) },
                    onAddSmartPlaylistToQueue = { queuedSmart.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("playlist_list_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_action_play_next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), playNextPlaylists)

        composeTestRule.onNodeWithTag("playlist_list_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_action_add_to_queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), queuedPlaylists)

        composeTestRule.onNodeWithTag("playlist_list_smart_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), playNextSmart)

        composeTestRule.onNodeWithTag("playlist_list_smart_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), queuedSmart)
    }

    @Test
    fun compactListLayoutExposesPlayNextAndAddToQueueForPlaylistsAndSmartPlaylists() {
        val playNextPlaylists = mutableListOf<Long>()
        val queuedPlaylists = mutableListOf<Long>()
        val playNextSmart = mutableListOf<Long>()
        val queuedSmart = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistsScreen(
                    playlists = listOf(primaryPlaylist),
                    smartPlaylists = listOf(sampleSmartPlaylist),
                    allSongs = playlistSongs,
                    playlistsLayout = "COMPACT_LIST",
                    onCreatePlaylist = {},
                    onPlaylistClick = {},
                    onPlayNext = { playNextPlaylists.add(it.id) },
                    onAddToQueue = { queuedPlaylists.add(it.id) },
                    onPlaySmartPlaylistNext = { playNextSmart.add(it.id) },
                    onAddSmartPlaylistToQueue = { queuedSmart.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("compact_playlist_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), playNextPlaylists)

        composeTestRule.onNodeWithTag("compact_playlist_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), queuedPlaylists)

        composeTestRule.onNodeWithTag("compact_smart_playlist_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), playNextSmart)

        composeTestRule.onNodeWithTag("compact_smart_playlist_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), queuedSmart)
    }

    @Test
    fun glowCardsLayoutExposesPlayNextAndAddToQueueForPlaylistsAndSmartPlaylists() {
        val playNextPlaylists = mutableListOf<Long>()
        val queuedPlaylists = mutableListOf<Long>()
        val playNextSmart = mutableListOf<Long>()
        val queuedSmart = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistsScreen(
                    playlists = listOf(primaryPlaylist),
                    smartPlaylists = listOf(sampleSmartPlaylist),
                    allSongs = playlistSongs,
                    playlistsLayout = "GLOW_CARDS",
                    onCreatePlaylist = {},
                    onPlaylistClick = {},
                    onPlayNext = { playNextPlaylists.add(it.id) },
                    onAddToQueue = { queuedPlaylists.add(it.id) },
                    onPlaySmartPlaylistNext = { playNextSmart.add(it.id) },
                    onAddSmartPlaylistToQueue = { queuedSmart.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("glow_playlist_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), playNextPlaylists)

        composeTestRule.onNodeWithTag("glow_playlist_options_${primaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), queuedPlaylists)

        composeTestRule.onNodeWithTag("glow_smart_playlist_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Play Next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), playNextSmart)

        composeTestRule.onNodeWithTag("glow_smart_playlist_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add to Queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), queuedSmart)
    }

    @Test
    fun magazineHeroLayoutExposesDirectHeroButtonsAndSheetActionsForAllItems() {
        val playNextPlaylists = mutableListOf<Long>()
        val queuedPlaylists = mutableListOf<Long>()
        val playNextSmart = mutableListOf<Long>()
        val queuedSmart = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistsScreen(
                    playlists = listOf(primaryPlaylist, secondaryPlaylist),
                    mostPlayedPlaylists = listOf(primaryPlaylist),
                    smartPlaylists = listOf(sampleSmartPlaylist),
                    allSongs = playlistSongs,
                    playlistsLayout = "MAGAZINE_HERO",
                    onCreatePlaylist = {},
                    onPlaylistClick = {},
                    onPlayNext = { playNextPlaylists.add(it.id) },
                    onAddToQueue = { queuedPlaylists.add(it.id) },
                    onPlaySmartPlaylistNext = { playNextSmart.add(it.id) },
                    onAddSmartPlaylistToQueue = { queuedSmart.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Featured hero direct buttons
        composeTestRule.onNodeWithTag("magazine_hero_play_next").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("magazine_hero_add_to_queue").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id), playNextPlaylists)
        assertEquals(listOf(primaryPlaylist.id), queuedPlaylists)

        // Featured hero 3-dot sheet
        composeTestRule.onNodeWithTag("magazine_hero_featured_options").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_action_play_next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id, primaryPlaylist.id), playNextPlaylists)

        // Smart playlist row 3-dot sheet
        composeTestRule.onNodeWithTag("magazine_hero_list")
            .performScrollToNode(hasTestTag("magazine_smart_playlist_options_${sampleSmartPlaylist.id}"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("magazine_smart_playlist_options_${sampleSmartPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_action_add_to_queue").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(sampleSmartPlaylist.id), queuedSmart)

        // Back-issue playlist row 3-dot sheet
        composeTestRule.onNodeWithTag("magazine_hero_list")
            .performScrollToNode(hasTestTag("magazine_playlist_options_${secondaryPlaylist.id}"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("magazine_playlist_options_${secondaryPlaylist.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_action_play_next").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(primaryPlaylist.id, primaryPlaylist.id, secondaryPlaylist.id), playNextPlaylists)
    }

    @Test
    fun playlistDetailScreenHeaderButtonsAndOptionsMenuTriggerPlayNextAndAddToQueueWithToasts() {
        val playedNextBatches = mutableListOf<List<Long>>()
        val queuedBatches = mutableListOf<List<Long>>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistDetailScreen(
                    playlist = primaryPlaylist,
                    playlistSongs = playlistSongs,
                    allPlaylists = listOf(primaryPlaylist),
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onSongClick = { _, _ -> },
                    onFavoriteToggle = {},
                    onRemoveSongFromPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onAddSongToPlaylist = { _, _ -> },
                    onCreateNewPlaylist = {},
                    onPlayPlaylistNext = { songs -> playedNextBatches.add(songs.map { it.id }) },
                    onAddPlaylistToQueue = { songs -> queuedBatches.add(songs.map { it.id }) }
                )
            }
        }
        composeTestRule.waitForIdle()

        // 1. Header Action Bar buttons (also verify exact user-facing labels)
        composeTestRule.onNodeWithText("Play Next").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add to Queue").assertIsDisplayed()
        composeTestRule.onNodeWithTag("playlist_detail_play_next_button").assertIsDisplayed().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(listOf(101L, 102L, 103L)), playedNextBatches)
        assertEquals("Playing 3 songs next", ShadowToast.getTextOfLatestToast())

        composeTestRule.onNodeWithTag("playlist_detail_add_to_queue_button").assertIsDisplayed().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(listOf(101L, 102L, 103L)), queuedBatches)
        assertEquals("Added 3 songs to queue", ShadowToast.getTextOfLatestToast())

        // 2. Top bar 3-dot options menu
        composeTestRule.onNodeWithTag("playlist_options_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_menu_play_next").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, playedNextBatches.size)

        composeTestRule.onNodeWithTag("playlist_options_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_menu_add_to_queue").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, queuedBatches.size)

        // 3. Inline search filter narrows whole-playlist action to displayed matching tracks
        composeTestRule.onNodeWithTag("playlist_search_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_inline_search_input").performTextInput("Solaris")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_detail_add_to_queue_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(102L), queuedBatches.last())
        assertEquals("Added 1 song to queue", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun playlistDetailScreenFallbackRespectsTopNextAndBottomQueuePreferenceWhenBatchCallbacksOmitted() {
        val prefs = UserPreferencesRepository.getInstance(context)
        val fallbackAddedIds = mutableListOf<Long>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PlaylistDetailScreen(
                    playlist = primaryPlaylist,
                    playlistSongs = playlistSongs,
                    allPlaylists = listOf(primaryPlaylist),
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onSongClick = { _, _ -> },
                    onFavoriteToggle = {},
                    onRemoveSongFromPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onAddSongToPlaylist = { _, _ -> },
                    onCreateNewPlaylist = {},
                    onAddToQueue = { fallbackAddedIds.add(it.id) }
                )
            }
        }
        composeTestRule.waitForIdle()

        // BOTTOM preference preserves forward insertion order
        kotlinx.coroutines.runBlocking { prefs.setAddToQueuePosition("BOTTOM") }
        fallbackAddedIds.clear()
        composeTestRule.onNodeWithTag("playlist_detail_add_to_queue_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(101L, 102L, 103L), fallbackAddedIds)

        // TOP_NEXT preference inserts reversed for single-song fallback so final Up Next order stays [101, 102, 103]
        kotlinx.coroutines.runBlocking { prefs.setAddToQueuePosition("TOP_NEXT") }
        fallbackAddedIds.clear()
        composeTestRule.onNodeWithTag("playlist_detail_add_to_queue_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(103L, 102L, 101L), fallbackAddedIds)
    }

    @Test
    fun smartPlaylistDetailScreenHeroButtonsAndOptionsMenuTriggerPlayNextAndAddToQueue() {
        val playedNextBatches = mutableListOf<List<Long>>()
        val queuedBatches = mutableListOf<List<Long>>()

        composeTestRule.setContent {
            MyApplicationTheme {
                SmartPlaylistDetailScreen(
                    smartPlaylist = sampleSmartPlaylist,
                    allSongs = playlistSongs,
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onSongClick = { _, _ -> },
                    onShufflePlay = {},
                    onDeleteSmartPlaylist = {},
                    onPlayPlaylistNext = { songs -> playedNextBatches.add(songs.map { it.id }) },
                    onAddPlaylistToQueue = { songs -> queuedBatches.add(songs.map { it.id }) }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Sample smart playlist matches only the 2 Synthwave tracks (default RECENTLY_ADDED sorts id descending: 103L, 101L)
        composeTestRule.onNodeWithText("Play Next").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add to Queue").assertIsDisplayed()
        composeTestRule.onNodeWithTag("smart_playlist_play_next_button").assertIsDisplayed().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(listOf(103L, 101L)), playedNextBatches)
        assertEquals("Playing 2 songs next", ShadowToast.getTextOfLatestToast())

        composeTestRule.onNodeWithTag("smart_playlist_add_to_queue_button").assertIsDisplayed().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(listOf(103L, 101L)), queuedBatches)
        assertEquals("Added 2 songs to queue", ShadowToast.getTextOfLatestToast())

        // Options menu also exposes Play Next and Add to Queue
        composeTestRule.onNodeWithTag("smart_playlist_options_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("smart_playlist_menu_play_next").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, playedNextBatches.size)

        composeTestRule.onNodeWithTag("smart_playlist_options_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("smart_playlist_menu_add_to_queue").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, queuedBatches.size)
    }

    @Test
    fun smartPlaylistDetailScreenDisablesQueueButtonsWhenNoTracksMatch() {
        val emptySmart = sampleSmartPlaylist.copy(genreFilter = "Classical")

        composeTestRule.setContent {
            MyApplicationTheme {
                SmartPlaylistDetailScreen(
                    smartPlaylist = emptySmart,
                    allSongs = playlistSongs,
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onSongClick = { _, _ -> },
                    onShufflePlay = {},
                    onDeleteSmartPlaylist = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("smart_playlist_play_next_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("smart_playlist_add_to_queue_button").assertIsNotEnabled()
    }

    @Test
    fun playbackManagerBatchPlaylistPlayNextAndAddToQueueRespectsTopNextAndBottomSettings() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val timer = SleepTimerManager(scope) {}
        val manager = PlaybackManager(context, scope, timer)
        try {
            val baseQueue = (1L..3L).map { id ->
                Song(
                    id = id,
                    title = "Base $id",
                    artist = "Base Artist",
                    album = "Base Album",
                    durationMs = 180_000L,
                    path = "/storage/emulated/0/Music/base_$id.mp3",
                    contentUriString = "content://media/external/audio/media/$id"
                )
            }

            // 1. Add to Queue with BOTTOM setting appends playlist in exact order at end
            manager.addToQueuePosition = "BOTTOM"
            manager.playQueue(baseQueue, startIndex = 0, forceShuffle = false, startPlayback = false)
            manager.addToQueue(playlistSongs)
            assertEquals(
                listOf(1L, 2L, 3L, 101L, 102L, 103L),
                manager.playbackState.value.queue.map { it.id }
            )

            // 2. Add to Queue with TOP_NEXT setting inserts playlist immediately after current track in exact order
            manager.addToQueuePosition = "TOP_NEXT"
            manager.playQueue(baseQueue, startIndex = 0, forceShuffle = false, startPlayback = false)
            manager.addToQueue(playlistSongs)
            assertEquals(
                listOf(1L, 101L, 102L, 103L, 2L, 3L),
                manager.playbackState.value.queue.map { it.id }
            )

            // 3. Play Next always inserts playlist immediately after current track regardless of addToQueuePosition
            manager.addToQueuePosition = "BOTTOM"
            manager.playQueue(baseQueue, startIndex = 0, forceShuffle = false, startPlayback = false)
            manager.playNext(playlistSongs)
            assertEquals(
                listOf(1L, 101L, 102L, 103L, 2L, 3L),
                manager.playbackState.value.queue.map { it.id }
            )
        } finally {
            try { manager.release() } catch (_: Exception) {}
            try { scope.cancel() } catch (_: Exception) {}
        }
    }
}
