package com.example

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Lyrics
import com.example.data.model.Song
import com.example.service.PlaybackState
import com.example.ui.screens.NowPlayingScreen
import com.example.ui.screens.layouts.NowPlayingMinimalGlass
import com.example.ui.screens.layouts.NowPlayingNeonWaveform
import com.example.ui.screens.layouts.NowPlayingVinylTurntable
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.util.AudioDeviceType
import com.example.util.AudioRouteInfo
import com.example.util.AudioTechnicalInfo
import com.example.util.SonicAudioSignature
import com.example.util.SonicStudioEngine
import com.example.widget.WidgetBitmapRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchFourFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun sampleSong() = Song(
        id = 901L,
        title = "Kaathalae Kaathalae",
        artist = "Kalyani Menon, Govind Vasantha",
        album = "96",
        durationMs = 193_000L,
        path = "/music/tamil/Kaathalae.mp3",
        contentUriString = "file:///music/tamil/Kaathalae.mp3",
        genre = "Melody",
        year = 2018
    )

    private fun sampleLyrics() = Lyrics(
        songId = 901L,
        plainLyrics = "Kanbathellam kaadhaladi nenjam niraiyuthe",
        syncedLyricsJson = "[00:05.00]Kanbathellam kaadhaladi"
    )

    private fun sampleRoute() = AudioRouteInfo(
        name = "Phone Speaker",
        type = AudioDeviceType.SPEAKER,
        icon = Icons.Default.Headphones
    )

    private fun sampleTechInfo() = AudioTechnicalInfo(
        formatLabel = "MP3",
        sampleRateHz = 44100,
        bitrateKbps = 320,
        bitDepth = 16,
        channelCount = 2
    )

    @Test
    fun minimalGlassShowsAllTogglesAndClickableArtist() {
        var artistClicks = 0
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingMinimalGlass(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L),
                            currentLyrics = sampleLyrics(),
                            audioRouteInfo = sampleRoute(),
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onSeekTo = {},
                            onFavoriteToggle = {},
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onOpenAudioOutputSwitcher = {},
                            onOpenQueueSheet = {},
                            onOpenLyricsSheet = {},
                            onOpenSleepTimer = {},
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            audioTechnicalInfo = sampleTechInfo(),
                            showSeekButtons = true,
                            showCurrentLyricLineInNowPlaying = true,
                            onArtistClick = { artistClicks++ }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("now_playing_current_lyric_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_volume_seekbar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Kanbathellam kaadhaladi", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_artist_name").performClick()
        assertEquals(1, artistClicks)
    }

    @Test
    fun neonStudioShowsAllTogglesAndClickableArtist() {
        var artistClicks = 0
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingNeonWaveform(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L),
                            currentLyrics = sampleLyrics(),
                            audioRouteInfo = sampleRoute(),
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onSeekTo = {},
                            onFavoriteToggle = {},
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onOpenAudioOutputSwitcher = {},
                            onOpenQueueSheet = {},
                            onOpenLyricsSheet = {},
                            onOpenSleepTimer = {},
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            audioTechnicalInfo = sampleTechInfo(),
                            showSeekButtons = true,
                            showCurrentLyricLineInNowPlaying = true,
                            onArtistClick = { artistClicks++ }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("now_playing_current_lyric_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_volume_seekbar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_artist_name").performClick()
        assertEquals(1, artistClicks)
    }

    @Test
    fun vinylTurntableSupportsLightModeWithAllTogglesAndClickableArtist() {
        var artistClicks = 0
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingVinylTurntable(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L),
                            currentLyrics = sampleLyrics(),
                            audioRouteInfo = sampleRoute(),
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onSeekTo = {},
                            onFavoriteToggle = {},
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onOpenAudioOutputSwitcher = {},
                            onOpenQueueSheet = {},
                            onOpenLyricsSheet = {},
                            onOpenSleepTimer = {},
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            audioTechnicalInfo = sampleTechInfo(),
                            showSeekButtons = true,
                            showCurrentLyricLineInNowPlaying = true,
                            onArtistClick = { artistClicks++ }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("now_playing_current_lyric_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_volume_seekbar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vinyl_play_pause_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_artist_name").performClick()
        assertEquals(1, artistClicks)
    }

    @Test
    fun modernBentoKeepsLyricsVisibleWithAllTogglesAndNavigatesToArtist() {
        var navigatedArtistSong: Song? = null
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingScreen(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L, durationMs = 193_000L),
                            currentLyrics = sampleLyrics(),
                            audioRouteInfo = sampleRoute(),
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onSeekTo = {},
                            onFavoriteToggle = {},
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onCustomLrcSelected = {},
                            nowPlayingLayout = "MODERN_BENTO",
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            showSeekButtons = true,
                            showCurrentLyricLineInNowPlaying = true,
                            onGoToArtist = { navigatedArtistSong = it }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("now_playing_current_lyric_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_volume_seekbar", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("now_playing_artist_name").performClick()
        assertEquals(901L, navigatedArtistSong?.id)
    }

    @Test
    fun lyricsWidgetGradientStaysCleanInCenterAndGlowsInCorners() {
        val accent = AndroidColor.parseColor("#00BFA5")
        val darkBmp = WidgetBitmapRenderer.renderLyricsGradientBackground(
            context = context,
            widthPx = 360,
            heightPx = 180,
            cornerRadiusDp = 22f,
            accentColor = accent,
            isLightTheme = false,
            borderColor = AndroidColor.parseColor("#24FFFFFF")
        )
        val lightBmp = WidgetBitmapRenderer.renderLyricsGradientBackground(
            context = context,
            widthPx = 360,
            heightPx = 180,
            cornerRadiusDp = 22f,
            accentColor = accent,
            isLightTheme = true,
            borderColor = AndroidColor.parseColor("#CBD5E1")
        )

        val darkCenter = darkBmp.getPixel(180, 90)
        val darkTopLeft = darkBmp.getPixel(16, 16)
        val darkBottomRight = darkBmp.getPixel(344, 164)
        // Center stays crisp near base obsidian #0C0F16 (12, 15, 22)
        assertTrue("Dark center should stay close to base obsidian", abs(AndroidColor.green(darkCenter) - 15) <= 8)
        assertTrue("Dark top-left corner should have visible accent glow", AndroidColor.green(darkTopLeft) > AndroidColor.green(darkCenter) + 18)
        assertNotEquals(darkTopLeft, darkBottomRight)

        val lightCenter = lightBmp.getPixel(180, 90)
        val lightTopLeft = lightBmp.getPixel(16, 16)
        assertTrue("Light center should stay clean pearl white", AndroidColor.red(lightCenter) >= 245 && AndroidColor.green(lightCenter) >= 246)
        assertTrue("Light corner should show accent tint relative to center", abs(AndroidColor.red(lightCenter) - AndroidColor.red(lightTopLeft)) >= 18)
    }

    @Test
    fun sonicDnaMatchesMoodAndVocalTextureAcrossDifferentArtists() {
        val seed = Song(
            id = 1L,
            title = "Kaathalae Kaathalae",
            artist = "Govind Vasantha",
            album = "96",
            durationMs = 195_000L,
            path = "/music/a/1.mp3",
            contentUriString = "file:///music/a/1.mp3",
            year = 2018
        )
        val sameMoodDiffArtist = Song(
            id = 2L,
            title = "Nenjame",
            artist = "A.R. Rahman",
            album = "Love Classics",
            durationMs = 205_000L,
            path = "/music/b/2.mp3",
            contentUriString = "file:///music/b/2.mp3",
            year = 2015
        )
        val diffMoodSameArtistAlbum = Song(
            id = 3L,
            title = "Mass Party Fire Remix",
            artist = "Govind Vasantha",
            album = "96",
            durationMs = 200_000L,
            path = "/music/a/3.mp3",
            contentUriString = "file:///music/a/3.mp3",
            year = 2018
        )

        val lyricsMap = mapOf(
            1L to "love heart kadhal uyire anbe forever காதல் அன்பே உயிரே",
            2L to "love kiss sweetheart kadhal kannamma azhage heart காதல் நெஞ்சம்",
            3L to "party club dance dj fire beat drop mass kuthu boom wild"
        )
        val softVocalSig = SonicAudioSignature(
            rmsEnergy = 0.28f, dynamicRange = 0.62f, zeroCrossingRate = 0.22f,
            vocalBandRatio = 0.68f, bassRatio = 0.18f, onsetRate = 0.20f
        )
        val similarSoftVocalSig = SonicAudioSignature(
            rmsEnergy = 0.31f, dynamicRange = 0.58f, zeroCrossingRate = 0.24f,
            vocalBandRatio = 0.65f, bassRatio = 0.21f, onsetRate = 0.23f
        )
        val loudPartySig = SonicAudioSignature(
            rmsEnergy = 0.88f, dynamicRange = 0.16f, zeroCrossingRate = 0.66f,
            vocalBandRatio = 0.28f, bassRatio = 0.72f, onsetRate = 0.85f
        )
        val sigMap = mapOf(1L to softVocalSig, 2L to similarSoftVocalSig, 3L to loudPartySig)

        val matches = SonicStudioEngine.buildSonicDnaRadioQueue(
            seedSong = seed,
            candidateSongs = listOf(diffMoodSameArtistAlbum, sameMoodDiffArtist, seed),
            maxTracks = 10,
            lyricsBySongId = lyricsMap,
            audioSignaturesBySongId = sigMap
        )

        assertEquals(seed.id, matches[0].song.id)
        assertEquals(sameMoodDiffArtist.id, matches[1].song.id)
        assertEquals(diffMoodSameArtistAlbum.id, matches[2].song.id)
        assertTrue(
            "Mood + vocal match (${matches[1].score}) should comfortably outrank clashing same-artist/album party track (${matches[2].score})",
            matches[1].score >= matches[2].score + 20
        )
        assertTrue(matches[1].matchReason.contains("Romantic", ignoreCase = true))

        val feel = SonicStudioEngine.describeSeedFeel(seed, lyricsMap[1L], softVocalSig)
        assertEquals("Romantic Feel • Soft Vocal", feel)
    }
}
