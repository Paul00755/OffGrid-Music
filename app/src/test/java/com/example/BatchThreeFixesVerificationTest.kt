package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Song
import com.example.service.LyricsFetcher
import com.example.ui.components.SonicStudioBottomSheet
import com.example.ui.components.computeEdgeAutoScrollSpeedPx
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.util.SonicStudioEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BatchThreeFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SonicStudioEngine.clearAbLoop()
    }

    @Test
    fun dragAutoScrollKeepsFineSpeedGentleAndAcceleratesSteeplyAtExtremeEdge() {
        val edge = 200f
        val gentle = computeEdgeAutoScrollSpeedPx(penetrationPx = 60f, edgeZoneSizePx = edge, overEdgePx = 0f, holdDurationMs = 0L)
        val midFine = computeEdgeAutoScrollSpeedPx(penetrationPx = 140f, edgeZoneSizePx = edge, overEdgePx = 0f, holdDurationMs = 0L)
        val turboEdge = computeEdgeAutoScrollSpeedPx(penetrationPx = 200f, edgeZoneSizePx = edge, overEdgePx = 0f, holdDurationMs = 0L)
        val turboPastEdgeHeld = computeEdgeAutoScrollSpeedPx(penetrationPx = 200f, edgeZoneSizePx = edge, overEdgePx = 120f, holdDurationMs = 800L)

        // Fine zone stays smooth and controlled (ideal for nudging a few tracks)
        assertTrue("Expected gentle speed <= 15, got $gentle", gentle in 7f..15f)
        assertTrue("Expected mid-fine speed <= 22, got $midFine", midFine in 15f..22f)
        // Extreme top/bottom spot jumps sharply upward for bottom-to-top / top-to-bottom drags
        assertTrue("Expected turbo edge speed >= 65, got $turboEdge", turboEdge >= 65f)
        assertTrue("Expected held past-edge turbo speed >= 95 and <= 118, got $turboPastEdgeHeld", turboPastEdgeHeld in 95f..118f)
        assertTrue(turboPastEdgeHeld > turboEdge && turboEdge > midFine && midFine > gentle)
    }

    @Test
    fun sonicDnaMatchesArtistAliasesPreciselyAndStripsGenericMusicGenre() {
        val seed = Song(
            id = 1L,
            title = "Kalloorum",
            artist = "Haricharan, Shweta Mohan",
            album = "Veerasooran",
            durationMs = 212_000L,
            path = "/music/tamil/Kalloorum.mp3",
            contentUriString = "file:///music/tamil/Kalloorum.mp3",
            genre = "Music",
            year = 2025
        )
        val aliasMatch = Song(
            id = 2L,
            title = "Nee Kidaithai",
            artist = "Haricharan",
            album = "Boys",
            durationMs = 205_000L,
            path = "/music/tamil/Nee_Kidaithai.mp3",
            contentUriString = "file:///music/tamil/Nee_Kidaithai.mp3",
            genre = "Music",
            year = 2024
        )
        val unrelated = Song(
            id = 3L,
            title = "Heavy Metal Storm",
            artist = "Iron Echo",
            album = "Steel",
            durationMs = 460_000L,
            path = "/music/metal/Heavy_Metal_Storm.mp3",
            contentUriString = "file:///music/metal/Heavy_Metal_Storm.mp3",
            genre = "Metal",
            year = 1986
        )

        val matches = SonicStudioEngine.buildSonicDnaRadioQueue(
            seedSong = seed,
            candidateSongs = listOf(unrelated, aliasMatch, seed),
            maxTracks = 10
        )

        assertEquals(3, matches.size)
        assertEquals(seed.id, matches[0].song.id)
        assertEquals(aliasMatch.id, matches[1].song.id)
        assertEquals(unrelated.id, matches[2].song.id)
        assertTrue("Artist match score should comfortably beat unrelated", matches[1].score >= matches[2].score + 30)
        assertFalse("Generic 'Music' genre filler must not appear", matches[1].matchReason.contains("Music", ignoreCase = true))
    }

    @Test
    fun sonicStudioSheetExposesDraggableHandleAndDnaQueueAndSongActions() {
        val seed = Song(
            id = 10L,
            title = "Kalloorum",
            artist = "Haricharan, Shweta Mohan",
            album = "Veerasooran",
            durationMs = 212_000L,
            path = "/music/tamil/Kalloorum.mp3",
            contentUriString = "file:///music/tamil/Kalloorum.mp3"
        )
        val match = Song(
            id = 11L,
            title = "Kalaarasiga",
            artist = "Shweta Mohan",
            album = "Raja",
            durationMs = 200_000L,
            path = "/music/tamil/Kalaarasiga.mp3",
            contentUriString = "file:///music/tamil/Kalaarasiga.mp3"
        )

        var playNextSong: Song? = null
        var queuedSongs = mutableListOf<Song>()

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                ProvideAdaptiveLayoutMetrics {
                    SonicStudioBottomSheet(
                        song = seed,
                        durationMs = seed.durationMs,
                        fallbackPositionMs = 45_000L,
                        playbackPositionFlow = null,
                        candidateSongs = listOf(seed, match),
                        onSeekTo = {},
                        onLaunchSonicDnaRadio = {},
                        onPlayNext = { playNextSong = it },
                        onAddToQueue = { queuedSongs.add(it) },
                        onToggleFavorite = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("sonic_studio_drag_handle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sonic_studio_expand_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithText("Loop Repeat Count: 3x").assertIsDisplayed()

        // Switch to Sonic DNA Radio tab, expand sheet, and verify Queue + Play Next actions work
        composeTestRule.onNodeWithTag("sonic_studio_expand_toggle").performClick()
        composeTestRule.onNodeWithTag("sonic_tab_dna_radio").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sonic_dna_play_matches_next_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sonic_dna_queue_matches_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sonic_dna_play_next_11").performClick()
        composeTestRule.waitForIdle()
        assertEquals(11L, playNextSong?.id)
        composeTestRule.onNodeWithTag("sonic_dna_queue_matches_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(11L), queuedSongs.map { it.id })
    }

    @Test
    fun autoFetchLyricsDisabledSkipsOnlineLookupWhenNotForceRefreshed() = runBlocking {
        val prefs = UserPreferencesRepository.getInstance(context)
        assertTrue(prefs.getAutoFetchLyricsEnabledSync())
        prefs.setAutoFetchLyricsEnabled(false)
        try {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val fetcher = LyricsFetcher(db.lyricsDao(), context)
                val song = Song(
                    id = 7777L,
                    title = "Nonexistent Offline Track ZZZ",
                    artist = "Unknown Test Artist",
                    album = "Offline",
                    durationMs = 180_000L,
                    path = "/nonexistent/offline_track_zzz.mp3",
                    contentUriString = "file:///nonexistent/offline_track_zzz.mp3"
                )
                val result = fetcher.getOrFetchLyrics(song, forceRefresh = false)
                assertEquals("auto_fetch_disabled", result.source)
                assertEquals(null, result.plainLyrics)
                assertEquals(null, result.syncedLyricsJson)
            } finally {
                db.close()
            }
        } finally {
            prefs.setAutoFetchLyricsEnabled(true)
        }
    }
}
