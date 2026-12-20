package com.example

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Lyrics
import com.example.data.model.Playlist
import com.example.data.model.Song
import com.example.scanner.ScanProgress
import com.example.service.ExternalAudioPlaybackService
import com.example.service.NormalizationModeState
import com.example.service.NormalizationRuntimeStatus
import com.example.service.PlaybackState
import com.example.ui.components.NormalizeAudioSettingsBlock
import com.example.ui.components.OnboardingLaunchIntro
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.resolveLightHeroWaveformAccent
import com.example.ui.components.resolveNowPlayingIdleScale
import com.example.ui.components.resolveNowPlayingSpaceBudget
import com.example.ui.screens.NowPlayingScreen
import com.example.ui.screens.PlaylistDetailScreen
import com.example.ui.screens.layouts.NowPlayingMinimalGlass
import com.example.ui.screens.layouts.NowPlayingNeonWaveform
import com.example.ui.screens.layouts.NowPlayingVinylTurntable
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.ui.theme.ThemeScheduleHelper
import com.example.ui.theme.resolveAdaptiveDialogEffectiveHeight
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

    @Test
    fun nowPlayingSpaceBudgetAdaptsCleanlyAcrossFullScreenSplitAndFloatingWindows() {
        val fullScreen = resolveNowPlayingSpaceBudget(
            availableHeightDp = 820f,
            baseRequiredHeightDp = 505f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true
        )
        assertTrue(fullScreen.showSeekButtons && fullScreen.showVolumeBar && fullScreen.showAdvancedInfo && fullScreen.showCurrentLyric)

        val compactVolumeOnly = resolveNowPlayingSpaceBudget(
            availableHeightDp = 545f,
            baseRequiredHeightDp = 505f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true
        )
        assertTrue(compactVolumeOnly.showVolumeBar)
        assertTrue(!compactVolumeOnly.showSeekButtons)
        assertTrue(!compactVolumeOnly.showCurrentLyric)
        assertTrue(!compactVolumeOnly.showAdvancedInfo)

        val compactVolumeAndSeek = resolveNowPlayingSpaceBudget(
            availableHeightDp = 595f,
            baseRequiredHeightDp = 505f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true
        )
        assertTrue(compactVolumeAndSeek.showVolumeBar)
        assertTrue(compactVolumeAndSeek.showSeekButtons)
        assertTrue(!compactVolumeAndSeek.showCurrentLyric)
        assertTrue(!compactVolumeAndSeek.showAdvancedInfo)

        val splitScreen = resolveNowPlayingSpaceBudget(
            availableHeightDp = 460f,
            baseRequiredHeightDp = 505f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true
        )
        assertTrue(!splitScreen.showSeekButtons && !splitScreen.showVolumeBar && !splitScreen.showAdvancedInfo && !splitScreen.showCurrentLyric)

        val bentoFull = resolveNowPlayingSpaceBudget(
            availableHeightDp = 860f,
            baseRequiredHeightDp = 500f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true,
            seekRowHeightDp = 0f
        )
        assertTrue(bentoFull.showSeekButtons && bentoFull.showVolumeBar && bentoFull.showAdvancedInfo && bentoFull.showCurrentLyric)

        val bentoFloating = resolveNowPlayingSpaceBudget(
            availableHeightDp = 420f,
            baseRequiredHeightDp = 500f,
            wantSeekButtons = true,
            wantVolumeBar = true,
            wantAdvancedInfo = true,
            wantCurrentLyric = true,
            seekRowHeightDp = 0f
        )
        assertTrue(!bentoFloating.showSeekButtons && !bentoFloating.showVolumeBar && !bentoFloating.showAdvancedInfo && !bentoFloating.showCurrentLyric)
    }

    @Test
    fun minimalGlassGracefullyHidesOptionalExtrasInSplitScreenHeight() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 460.dp)) {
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
                            showCurrentLyricLineInNowPlaying = true
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Kaathalae Kaathalae").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("now_playing_current_lyric_banner").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("now_playing_volume_seekbar").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("now_playing_advanced_song_info").fetchSemanticsNodes().size)
    }

    @Test
    fun themeScheduleParseTimeInputHandles12h24hAndEdgeCases() {
        // 70 minutes clamps cleanly to 59 with warning (24h)
        val overMin = ThemeScheduleHelper.parseTimeInput("14", "70", is24Hour = true, currentIsPm = true, fallbackMinutes = 14 * 60 + 45)
        assertEquals(14, overMin.hour24)
        assertEquals(59, overMin.minute)
        assertTrue(overMin.warningMessage?.contains("00–59") == true)

        // 25 hours clamps cleanly to 23 (24h)
        val overHour24 = ThemeScheduleHelper.parseTimeInput("25", "15", is24Hour = true, currentIsPm = false, fallbackMinutes = 0)
        assertEquals(23, overHour24.hour24)
        assertEquals(15, overHour24.minute)
        assertTrue(overHour24.warningMessage?.contains("00–23") == true)

        // 12h mode: 0 maps to 12 AM (hour24 = 0)
        val zero12h = ThemeScheduleHelper.parseTimeInput("0", "30", is24Hour = false, currentIsPm = true, fallbackMinutes = 12 * 60)
        assertEquals(0, zero12h.hour24)
        assertEquals(30, zero12h.minute)
        assertTrue(!zero12h.isPm)

        // 12h mode: 14 smartly maps to 2 PM
        val h14In12h = ThemeScheduleHelper.parseTimeInput("14", "45", is24Hour = false, currentIsPm = false, fallbackMinutes = 2 * 60)
        assertEquals(14, h14In12h.hour24)
        assertEquals(45, h14In12h.minute)
        assertTrue(h14In12h.isPm)

        // 12h mode: 12 AM = 0, 12 PM = 12
        val noon = ThemeScheduleHelper.parseTimeInput("12", "00", is24Hour = false, currentIsPm = true, fallbackMinutes = 0)
        val midnight = ThemeScheduleHelper.parseTimeInput("12", "00", is24Hour = false, currentIsPm = false, fallbackMinutes = 0)
        assertEquals(12, noon.hour24)
        assertEquals(0, midnight.hour24)

        // Empty fields preserve fallback & non-digits are stripped
        val fallback = ThemeScheduleHelper.parseTimeInput("", "a2b5", is24Hour = true, currentIsPm = false, fallbackMinutes = 9 * 60 + 10)
        assertEquals(9, fallback.hour24)
        assertEquals(25, fallback.minute)
    }

    @Test
    fun nestedAdaptiveDialogDoesNotDoubleSubtractImeHeight() {
        // Outer dialog (already shrunk by status 40dp + IME 340dp from 891dp -> 511dp)
        val outerHeight = resolveAdaptiveDialogEffectiveHeight(
            isNestedDialog = false,
            rawWindowHeightDp = 511.dp,
            parentHeightDp = 891.dp,
            statusTopDp = 40.dp,
            bottomInsetDp = 340.dp
        )
        assertEquals(511.dp, outerHeight)

        // Nested Search Online Covers dialog must preserve full 511dp window height instead of collapsing to 180dp
        val nestedHeight = resolveAdaptiveDialogEffectiveHeight(
            isNestedDialog = true,
            rawWindowHeightDp = 511.dp,
            parentHeightDp = outerHeight,
            statusTopDp = 40.dp,
            bottomInsetDp = 340.dp
        )
        assertEquals(511.dp, nestedHeight)
    }

    @Test
    fun onboardingFinishesIntoLaunchIntroAndAllowsTapToEnterHome() {
        var completedCount = 0
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    OnboardingScreen(
                        scanProgress = ScanProgress(),
                        onComplete = { completedCount++ }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        // Step 1 -> Step 2 -> Step 3 -> Step 4
        repeat(3) {
            composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithText("Library Setup").assertIsDisplayed()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()

        // Launch intro displays immediately after tapping Get Started (and finishes on tap-to-skip)
        composeTestRule.onNodeWithTag("onboarding_launch_intro").assertIsDisplayed()
        composeTestRule.onNodeWithTag("onboarding_launch_intro_quote", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, completedCount)
        composeTestRule.onNodeWithTag("onboarding_launch_intro").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, completedCount)
    }

    @Test
    fun neonWaveformRendersSingleLyricBannerOnFullScreen() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingNeonWaveform(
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
                            onOpenAudioOutputSwitcher = {},
                            onOpenQueueSheet = {},
                            onOpenLyricsSheet = {},
                            onOpenSleepTimer = {},
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            audioTechnicalInfo = sampleTechInfo(),
                            showSeekButtons = false,
                            showCurrentLyricLineInNowPlaying = true
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(1, composeTestRule.onAllNodesWithTag("now_playing_current_lyric_banner").fetchSemanticsNodes().size)
    }

    @Test
    fun minimalGlassRendersSingleLyricBannerOnFullScreen() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingMinimalGlass(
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
                            onOpenAudioOutputSwitcher = {},
                            onOpenQueueSheet = {},
                            onOpenLyricsSheet = {},
                            onOpenSleepTimer = {},
                            showVolumeBar = true,
                            showAdvancedSongInfo = true,
                            audioTechnicalInfo = sampleTechInfo(),
                            showSeekButtons = false,
                            showCurrentLyricLineInNowPlaying = true
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(1, composeTestRule.onAllNodesWithTag("now_playing_current_lyric_banner").fetchSemanticsNodes().size)
    }

    @Test
    fun heroSpotlightLightWaveformUsesLightThemeTintNotWhiteOrBlack() {
        val accents = listOf(
            Color(0xFF9C575F), // Dusty rose
            Color(0xFF00BFA5), // Teal
            Color(0xFF101828), // Deep navy
            Color(0xFFF2E49B)  // Pastel yellow
        )
        accents.forEach { accent ->
            val tinted = resolveLightHeroWaveformAccent(accent)
            assertNotEquals("Must not fall back to pure white for $accent", Color.White, tinted)
            assertNotEquals("Must differ from BentoPrimary so visualizer uses tint for $accent", accent, tinted)
            val lum = tinted.luminance()
            assertTrue("Luminance $lum should stay light/visible for $accent", lum in 0.08f..0.75f)
        }
    }

    @Test
    fun normalizeAudioConflictShowsInlineBannerAndInAppAlertDialog() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                NormalizeAudioSettingsBlock(
                    normalizeAudio = true,
                    onSetNormalizeAudio = {},
                    normalizationStatus = NormalizationRuntimeStatus(mode = NormalizationModeState.SUSPENDED_BY_EQUALIZER),
                    isEqualizerActive = true,
                    voiceBoostAutoDisabledMessage = null,
                    onDismissVoiceBoostAutoDisabledMessage = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("normalize_eq_suspended_notice").assertIsDisplayed()
        composeTestRule.onNodeWithTag("normalize_eq_suspended_alert_dialog").assertIsDisplayed()

        // Dismissing the in-app alert dialog leaves the inline banner visible
        composeTestRule.onNodeWithText("Got it").performClick()
        composeTestRule.waitForIdle()
        assertEquals(0, composeTestRule.onAllNodesWithTag("normalize_eq_suspended_alert_dialog").fetchSemanticsNodes().size)
        composeTestRule.onNodeWithTag("normalize_eq_suspended_notice").assertIsDisplayed()
    }

    @Test
    fun externalAudioNotificationTimeLabelFormatsCleanly() {
        assertEquals("0:21 / 0:32", ExternalAudioPlaybackService.formatExternalAudioTimeLabel(21_000L, 32_000L))
        assertEquals("0:21", ExternalAudioPlaybackService.formatExternalAudioTimeLabel(21_000L, 0L))
        assertEquals("1:01:05 / 1:02:00", ExternalAudioPlaybackService.formatExternalAudioTimeLabel(3_665_000L, 3_720_000L))
        assertEquals("0:00 / 0:10", ExternalAudioPlaybackService.formatExternalAudioTimeLabel(-500L, 10_000L))
    }

    @Test
    fun updatedDefaultSettingsMatchRequestedValues() {
        val prefs = UserPreferencesRepository.getInstance(context)
        assertTrue(prefs.getKeepScreenAwakeSync())
        assertEquals("TOP", prefs.getPlaylistAddSongPositionSync())
        assertEquals("MAXIMUM", prefs.getDatabaseStorageTierSync())
        assertEquals(30, prefs.getIgnoreAudioDurationSync())
        assertEquals(360, prefs.getMaxSongDurationSync())
    }

    @Test
    fun playlistDetailScreenExposesAndTogglesAddSongPosition() {
        var selectedPosition: String? = null
        val playlist = Playlist(id = 42L, name = "Road Trip", songCount = 1)
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                PlaylistDetailScreen(
                    playlist = playlist,
                    playlistSongs = listOf(sampleSong()),
                    allPlaylists = listOf(playlist),
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onSongClick = { _, _ -> },
                    onFavoriteToggle = {},
                    onRemoveSongFromPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onAddSongToPlaylist = { _, _ -> },
                    onCreateNewPlaylist = {},
                    playlistAddSongPosition = "TOP",
                    onSetPlaylistAddSongPosition = { selectedPosition = it }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Playlist Options").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("playlist_menu_add_song_position").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add New Songs: Top").assertIsDisplayed()
        composeTestRule.onNodeWithTag("playlist_menu_add_song_position").performClick()
        composeTestRule.waitForIdle()
        assertEquals("BOTTOM", selectedPosition)
    }

    @Test
    fun nowPlayingIdleScaleExpandsOnlyWhenZeroExtrasAndSpareSpaceAvailable() {
        val noneBudget = resolveNowPlayingSpaceBudget(
            availableHeightDp = 860f,
            baseRequiredHeightDp = 520f,
            wantSeekButtons = false,
            wantVolumeBar = false,
            wantAdvancedInfo = false,
            wantCurrentLyric = false
        )
        assertEquals(1.18f, resolveNowPlayingIdleScale(860f, 520f, noneBudget), 0.001f)

        // Turning on even 1 extra (e.g. volume bar) returns scale to 1.0f
        val oneExtraBudget = resolveNowPlayingSpaceBudget(
            availableHeightDp = 860f,
            baseRequiredHeightDp = 520f,
            wantSeekButtons = false,
            wantVolumeBar = true,
            wantAdvancedInfo = false,
            wantCurrentLyric = false
        )
        assertEquals(1.0f, resolveNowPlayingIdleScale(860f, 520f, oneExtraBudget), 0.001f)

        // Compact/split-screen window stays at 1.0f even with zero extras
        val splitBudget = resolveNowPlayingSpaceBudget(
            availableHeightDp = 560f,
            baseRequiredHeightDp = 520f,
            wantSeekButtons = false,
            wantVolumeBar = false,
            wantAdvancedInfo = false,
            wantCurrentLyric = false
        )
        assertEquals(1.0f, resolveNowPlayingIdleScale(560f, 520f, splitBudget), 0.001f)

        // Intermediate spare height (190dp spare = midpoint between 120dp and 260dp) ramps smoothly
        val midBudget = resolveNowPlayingSpaceBudget(
            availableHeightDp = 710f,
            baseRequiredHeightDp = 520f,
            wantSeekButtons = false,
            wantVolumeBar = false,
            wantAdvancedInfo = false,
            wantCurrentLyric = false
        )
        assertEquals(1.09f, resolveNowPlayingIdleScale(710f, 520f, midBudget), 0.005f)
    }

    @Test
    fun neonWaveformPlayButtonExpandsWhenExtrasOffAndShrinksBackWithOneExtra() {
        val showVol = androidx.compose.runtime.mutableStateOf(false)
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingNeonWaveform(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L, durationMs = 193_000L),
                            currentLyrics = null,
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
                            showVolumeBar = showVol.value,
                            showAdvancedSongInfo = false,
                            showSeekButtons = false,
                            showCurrentLyricLineInNowPlaying = false
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val idleBounds = composeTestRule.onNodeWithTag("neon_play_pause_button").getUnclippedBoundsInRoot()
        assertEquals(78f, (idleBounds.bottom - idleBounds.top).value, 1.5f)

        composeTestRule.runOnIdle { showVol.value = true }
        composeTestRule.waitForIdle()
        val withExtraBounds = composeTestRule.onNodeWithTag("neon_play_pause_button").getUnclippedBoundsInRoot()
        assertEquals(68f, (withExtraBounds.bottom - withExtraBounds.top).value, 1.5f)
    }

    @Test
    fun minimalGlassPlayButtonExpandsWhenExtrasOffAndShrinksBackWithOneExtra() {
        val showVol = androidx.compose.runtime.mutableStateOf(false)
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(411.dp, 860.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        NowPlayingMinimalGlass(
                            playbackState = PlaybackState(currentSong = sampleSong(), isPlaying = false, positionMs = 12_000L, durationMs = 193_000L),
                            currentLyrics = null,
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
                            showVolumeBar = showVol.value,
                            showAdvancedSongInfo = false,
                            showSeekButtons = false,
                            showCurrentLyricLineInNowPlaying = false
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val idleBounds = composeTestRule.onNodeWithTag("glass_play_pause_button").getUnclippedBoundsInRoot()
        assertEquals(66f, (idleBounds.bottom - idleBounds.top).value, 1.5f)

        composeTestRule.runOnIdle { showVol.value = true }
        composeTestRule.waitForIdle()
        val withExtraBounds = composeTestRule.onNodeWithTag("glass_play_pause_button").getUnclippedBoundsInRoot()
        assertEquals(56f, (withExtraBounds.bottom - withExtraBounds.top).value, 1.5f)
    }
}
