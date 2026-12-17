package com.example

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Lyrics
import com.example.data.model.Song
import com.example.service.ExternalAudioPlaybackService
import com.example.service.transcription.GeminiLyricsService
import com.example.ui.components.resolveCurrentLyricDisplayLine
import com.example.util.ArtistUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserRequestedFeaturesVerificationTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun fakeSong(id: Long, title: String, artist: String, album: String = "Test Album"): Song {
        return Song(
            id = id,
            title = title,
            artist = artist,
            album = album,
            albumId = id * 10L,
            durationMs = 210_000L,
            path = "/storage/emulated/0/Music/$title.mp3",
            contentUriString = "content://media/external/audio/media/$id",
            artworkUri = null
        )
    }

    @Test
    fun testCommaSeparatedArtistSplittingAndGrouping() {
        val raw = "Anirudh Ravichander, Jonita Gandhi, feat. Yogi B"
        val parsed = ArtistUtils.splitArtists(raw)
        assertEquals(listOf("Anirudh Ravichander", "Jonita Gandhi", "Yogi B"), parsed)
        assertEquals(
            listOf("A.R. Rahman", "Chinmayi", "Shashaa Tirupati"),
            ArtistUtils.splitArtists("A.R. Rahman, Chinmayi (feat. Shashaa Tirupati)")
        )
        assertTrue(ArtistUtils.isMultiArtist(raw))
        assertEquals("Anirudh Ravichander", ArtistUtils.primaryArtist(raw))

        val s1 = fakeSong(1L, "Arabic Kuthu", "Anirudh Ravichander, Jonita Gandhi")
        val s2 = fakeSong(2L, "Vaathi Coming", "Anirudh Ravichander")
        val s3 = fakeSong(3L, "Chellamma", "Anirudh Ravichander, Jonita Gandhi")

        val grouped = ArtistUtils.groupSongsByIndividualArtist(listOf(s1, s2, s3))
        assertEquals(3, grouped["Anirudh Ravichander"]?.size)
        assertEquals(2, grouped["Jonita Gandhi"]?.size)
        assertTrue(ArtistUtils.songMatchesArtist(s1.displayArtist, "jonita gandhi"))

        val collaborators = ArtistUtils.extractCollaborators(listOf(s1, s2, s3), "Anirudh Ravichander")
        assertEquals(listOf("Jonita Gandhi"), collaborators)
    }

    @Test
    fun testResolveCurrentLyricDisplayLineAdaptsToOffsetsAndEdits() {
        val lyrics = Lyrics(
            songId = 42L,
            plainLyrics = "First line\nSecond line\nThird line",
            syncedLyricsJson = """[{"timeMs":5000,"text":"[00:05.00] First line"},{"timeMs":12000,"text":"Second line"},{"timeMs":20000,"text":"Third line"}]"""
        )

        // Before first line
        assertNull(resolveCurrentLyricDisplayLine(lyrics, rawPositionMs = 2500L, offsetMs = 0L))

        // At 6000ms with 0 offset -> strips inline timestamp & shows First line
        assertEquals("First line", resolveCurrentLyricDisplayLine(lyrics, rawPositionMs = 6000L, offsetMs = 0L))

        // At 11500ms with +1000ms offset -> advances to Second line
        assertEquals("Second line", resolveCurrentLyricDisplayLine(lyrics, rawPositionMs = 11500L, offsetMs = 1000L))

        // At 12500ms with -1000ms offset -> reverts back to First line
        assertEquals("First line", resolveCurrentLyricDisplayLine(lyrics, rawPositionMs = 12500L, offsetMs = -1000L))

        // Edited lyrics object updates displayed line immediately
        val editedLyrics = lyrics.copy(
            syncedLyricsJson = """[{"timeMs":5000,"text":"Updated First Line"},{"timeMs":12000,"text":"Second line"}]"""
        )
        assertEquals("Updated First Line", resolveCurrentLyricDisplayLine(editedLyrics, rawPositionMs = 6000L, offsetMs = 0L))
    }

    @Test
    fun testShowCurrentLyricLineInNowPlayingPreferenceRoundTrip() = runBlocking {
        val prefs = UserPreferencesRepository(context)
        prefs.setShowCurrentLyricLineInNowPlaying(true)
        assertTrue(prefs.showCurrentLyricLineInNowPlaying.first())
        prefs.setShowCurrentLyricLineInNowPlaying(false)
        assertFalse(prefs.showCurrentLyricLineInNowPlaying.first())
    }

    @Test
    fun testGeminiLyricsServiceCancelSafeWhenIdle() {
        val service = GeminiLyricsService(context = context)
        service.cancelActiveOperations()
    }

    @Test
    fun testExternalAudioDisplayNameResolution() {
        val uri = "file:///storage/emulated/0/Download/Sample_Track_Master.flac".toUri()
        val resolved = ExternalAudioPlaybackService.resolveFileDisplayName(context, uri)
        assertEquals("Sample_Track_Master", resolved)
    }
}
