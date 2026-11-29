package com.example

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Song
import com.example.scanner.ScanProgress
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.service.SleepTimerState
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.layouts.HomeScreenHeroSpotlight
import com.example.ui.theme.AdaptiveLayoutMetrics
import com.example.ui.theme.AdaptiveWidthClass
import com.example.ui.theme.LocalGlassThemeConfig
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.NowPlayingLayout
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.ui.theme.computeDarkDoubleToneStops
import com.example.ui.viewmodel.MusicViewModel
import com.example.update.AppUpdateRepository
import com.example.update.AppVersion
import com.example.update.ReleaseInfo
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LightHeroDualToneCrossfadeAdaptiveOnboardingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun darkAndAmoledDoubleToneStopsDeliverRichDualTonesAndTruePitchBlackAmoledCenter() {
        val topBlue = Color(0xFF2864B4)
        val bottomBrown = Color(0xFF784E2C)

        val darkStops = computeDarkDoubleToneStops(
            baseBg = Color(0xFF0E111A),
            rawTop = topBlue,
            rawBottom = bottomBrown,
            isAmoled = false,
            useRichDark = false,
            preserveExactDark = false
        )
        assertNotEquals("Top and bottom dual-tone colors must stay distinct", darkStops.topStart, darkStops.bottomEnd)
        assertTrue(
            "Dark mode top stop should carry strong blue tint over base background (topStart=${darkStops.topStart})",
            darkStops.topStart.blue > 0.35f && darkStops.topStart.blue > darkStops.topStart.red + 0.12f
        )
        assertTrue(
            "Dark mode bottom stop should carry warm brown tint over base background (bottomEnd=${darkStops.bottomEnd})",
            darkStops.bottomEnd.red > 0.25f && darkStops.bottomEnd.red > darkStops.bottomEnd.blue + 0.08f
        )
        assertTrue("Dark mode mid-zone must preserve dark theme feel", darkStops.centerAnchor.luminance() < 0.16f)

        val amoledStops = computeDarkDoubleToneStops(
            baseBg = Color.Black,
            rawTop = topBlue,
            rawBottom = bottomBrown,
            isAmoled = true,
            useRichDark = false,
            preserveExactDark = false
        )
        assertEquals("AMOLED mode center band must remain true pitch black", Color.Black, amoledStops.centerAnchor)
        assertTrue(
            "AMOLED top bloom should visibly lift blue channel (topStart=${amoledStops.topStart})",
            amoledStops.topStart.blue > 0.22f && amoledStops.topStart.blue > amoledStops.topStart.red + 0.08f
        )
        assertTrue(
            "AMOLED bottom bloom should visibly lift warm brown red channel (bottomEnd=${amoledStops.bottomEnd})",
            amoledStops.bottomEnd.red > 0.16f && amoledStops.bottomEnd.red > amoledStops.bottomEnd.blue + 0.08f
        )

        // Monochrome artwork must stay strictly grayscale (zero phantom color tint)
        val monoStops = computeDarkDoubleToneStops(
            baseBg = Color(0xFF0E111A),
            rawTop = Color(0xFF888888),
            rawBottom = Color(0xFF555555),
            isAmoled = false,
            useRichDark = false,
            preserveExactDark = false
        )
        val topChroma = maxOf(monoStops.topBloomTint.red, monoStops.topBloomTint.green, monoStops.topBloomTint.blue) -
            minOf(monoStops.topBloomTint.red, monoStops.topBloomTint.green, monoStops.topBloomTint.blue)
        val bottomChroma = maxOf(monoStops.bottomBloomTint.red, monoStops.bottomBloomTint.green, monoStops.bottomBloomTint.blue) -
            minOf(monoStops.bottomBloomTint.red, monoStops.bottomBloomTint.green, monoStops.bottomBloomTint.blue)
        assertTrue("Monochrome top bloom must remain neutral grayscale (chroma=$topChroma)", topChroma < 0.03f)
        assertTrue("Monochrome bottom bloom must remain neutral grayscale (chroma=$bottomChroma)", bottomChroma < 0.03f)
    }

    @Test
    fun myApplicationThemePropagatesAmoledFlagToGlassConfig() {
        var isAmoledInAmoledMode = false
        var isAmoledInDarkMode = true

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "AMOLED", isGradientEffect = true, isDoubleToneGradient = true) {
                isAmoledInAmoledMode = LocalGlassThemeConfig.current.isAmoled
            }
            MyApplicationTheme(themeMode = "DARK", isGradientEffect = true, isDoubleToneGradient = true) {
                isAmoledInDarkMode = LocalGlassThemeConfig.current.isAmoled
            }
        }
        composeTestRule.waitForIdle()

        assertTrue("AMOLED theme mode should set isAmoled=true", isAmoledInAmoledMode)
        assertFalse("DARK theme mode should set isAmoled=false", isAmoledInDarkMode)
    }

    @Test
    fun updateNotesReturnsCurrentPlusFivePreviousReleases() {
        val githubReleases = (13..20).map { patch ->
            ReleaseInfo(
                tagName = "v1.0.$patch",
                name = "OffGrid Music 1.0.$patch",
                body = "### Highlights\n- Highlights for 1.0.$patch",
                publishedAt = "2026-11-${patch}T10:00:00Z",
                htmlUrl = "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.$patch"
            )
        }

        val selected = AppUpdateRepository.selectRecentUpdateNotes(
            releases = githubReleases,
            installedVersion = AppVersion.parse("1.0.19"),
            maxCount = 6
        )

        assertEquals("Should return current + 5 previous versions (6 total)", 6, selected.size)
        assertEquals(
            listOf("v1.0.19", "v1.0.18", "v1.0.17", "v1.0.16", "v1.0.15", "v1.0.14"),
            selected.map { it.tagName }
        )
    }

    @Test
    fun crossfadePipelineUsesLowLatencyStartupBufferAndSmoothEqualPowerCurve() {
        assertTrue(
            "Primary bufferForPlaybackMs should be <= 150ms to eliminate 1s crossfade hold",
            PlaybackManager.PRIMARY_BUFFER_FOR_PLAYBACK_MS <= 150
        )
        assertTrue(PlaybackManager.shouldUsePhaseLockedHandoff(18L))
        assertTrue(PlaybackManager.shouldUsePhaseLockedHandoff(65L))
        assertFalse(PlaybackManager.shouldUsePhaseLockedHandoff(90L))

        val (startOut, startIn) = PlaybackManager.computeCrossfadeGainPair(0L, 4000L, 1.0f)
        val (midOut, midIn) = PlaybackManager.computeCrossfadeGainPair(2000L, 4000L, 1.0f)
        val (endOut, endIn) = PlaybackManager.computeCrossfadeGainPair(4000L, 4000L, 1.0f)

        assertEquals(1.0f, startOut, 0.001f)
        assertEquals(0.0f, startIn, 0.001f)
        // Equal-power midpoint: cos(pi/4) ~= sin(pi/4) ~= 0.707 -> constant perceived loudness
        assertTrue("Midpoint gain sum-of-squares should remain ~1.0 (equal power)", abs((midOut * midOut + midIn * midIn) - 1f) < 0.05f)
        assertEquals(0.0f, endOut, 0.001f)
        assertEquals(1.0f, endIn, 0.001f)
    }

    @Test
    fun adaptiveLayoutMetricsScalesCleanlyAcrossPhoneFoldableAndTabletSizes() {
        val narrowPhone = AdaptiveLayoutMetrics.fromConstraints(320.dp, 640.dp)
        assertEquals(AdaptiveWidthClass.COMPACT_NARROW, narrowPhone.widthClass)
        assertTrue(narrowPhone.isCompactNarrow)
        assertTrue(narrowPhone.isShortScreen)
        assertEquals(12.dp, narrowPhone.horizontalPadding)
        assertEquals(2, narrowPhone.gridColumns)

        val standardPhone = AdaptiveLayoutMetrics.fromConstraints(412.dp, 915.dp)
        assertEquals(AdaptiveWidthClass.COMPACT, standardPhone.widthClass)
        assertFalse(standardPhone.isCompactNarrow)
        assertFalse(standardPhone.isShortScreen)
        assertEquals(16.dp, standardPhone.horizontalPadding)
        assertEquals(2, standardPhone.gridColumns)

        val foldable = AdaptiveLayoutMetrics.fromConstraints(680.dp, 820.dp)
        assertEquals(AdaptiveWidthClass.MEDIUM, foldable.widthClass)
        assertEquals(3, foldable.gridColumns)
        assertEquals(24.dp, foldable.horizontalPadding)

        val tabletLandscape = AdaptiveLayoutMetrics.fromConstraints(960.dp, 600.dp)
        assertEquals(AdaptiveWidthClass.EXPANDED, tabletLandscape.widthClass)
        assertTrue(tabletLandscape.isLandscape)
        assertEquals(4, tabletLandscape.gridColumns)
    }

    @Test
    fun neonStudioRemainsDefaultNowPlayingAcrossAllOnboardingThemeModes() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = MusicViewModel(app)

        assertEquals(NowPlayingLayout.NEON_WAVEFORM.id, vm.defaultNowPlayingLayoutForTheme("DARK", isSystemDark = true))
        assertEquals(NowPlayingLayout.NEON_WAVEFORM.id, vm.defaultNowPlayingLayoutForTheme("LIGHT", isSystemDark = false))
        assertEquals(NowPlayingLayout.NEON_WAVEFORM.id, vm.defaultNowPlayingLayoutForTheme("AMOLED", isSystemDark = true))
        assertEquals(NowPlayingLayout.NEON_WAVEFORM.id, vm.defaultNowPlayingLayoutForTheme("SYSTEM", isSystemDark = true))
        assertEquals(NowPlayingLayout.NEON_WAVEFORM.id, vm.defaultNowPlayingLayoutForTheme("SYSTEM", isSystemDark = false))
    }

    @Test
    fun heroSpotlightContinueCardRendersCleanlyInLightMode() {
        val song = Song(
            id = 42L,
            title = "Varlaam Varlaam Vaa",
            artist = "Arunraja Kamaraj",
            album = "Bairavaa",
            durationMs = 210_000L,
            path = "/storage/emulated/0/Music/varlaam.mp3",
            contentUriString = "content://media/external/audio/media/42"
        )

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                ProvideAdaptiveLayoutMetrics {
                    HomeScreenHeroSpotlight(
                        allSongs = listOf(song),
                        favoriteSongs = emptyList(),
                        recentlyPlayed = listOf(song),
                        allPlaylists = emptyList(),
                        playbackState = PlaybackState(
                            currentSong = song,
                            isPlaying = true,
                            durationMs = 210_000L
                        ),
                        scanProgress = ScanProgress(),
                        greeting = "Welcome, Paul",
                        onSongClick = {},
                        onPlaySongQueue = { _, _ -> },
                        onTogglePlayPause = {},
                        onQuickShuffle = {},
                        onFavoriteToggle = {},
                        onOpenNowPlaying = {},
                        onOpenDrawer = {},
                        onOpenSearch = {},
                        onScanClick = {},
                        onOpenSettings = {},
                        onOpenFavorites = {},
                        onOpenRecentlyPlayed = {},
                        onOpenStatsDetail = {},
                        onOpenLibrary = {},
                        onOpenPlaylists = {},
                        onSelectPlaylist = {},
                        onPlayNext = {},
                        onAddToQueue = {},
                        onAddToPlaylist = {},
                        onDeleteSong = {},
                        onEditTags = null,
                        topArtists = emptyList(),
                        topAlbums = emptyList(),
                        homeSections = listOf("continue_listening")
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hero_continue_playing_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Varlaam Varlaam Vaa").assertIsDisplayed()
        composeTestRule.onNodeWithText("Shuffle Mix").assertIsDisplayed()
    }

    @Test
    fun upgradedOnboardingScreenShowsFeatureHighlightsAndNeonStudioDefaultAcrossThemes() {
        var pickedTheme = ""
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                ProvideAdaptiveLayoutMetrics {
                    OnboardingScreen(
                        scanProgress = ScanProgress(),
                        selectedThemeMode = "LIGHT",
                        onSelectThemeMode = { pickedTheme = it },
                        onComplete = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Welcome to OffGrid Music").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lossless Local Playback").assertIsDisplayed()
        composeTestRule.onNodeWithTag("onboarding_next_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Choose Your Look").assertIsDisplayed()
        composeTestRule.onNodeWithText("Neon Studio is set as your default", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Neon Studio • Hero Spotlight").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("onboarding_theme_amoled").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("AMOLED", pickedTheme)
    }

    @Test
    fun settingsCrossfadeDescriptionIncludesAudioIssueDisclaimer() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    SettingsScreen(
                        folders = emptyList(),
                        sleepTimerState = SleepTimerState(),
                        waveformStyle = "SNAKE",
                        themeMode = "DARK",
                        uiTheme = "MIDNIGHT_OBSIDIAN",
                        homeScreenLayout = "HERO_SPOTLIGHT",
                        nowPlayingLayout = "NEON_WAVEFORM",
                        playlistsLayout = "BENTO_GRID",
                        isDynamicArtworkTheme = true,
                        fetchOnlineArtworkHighRes = false,
                        cacheLyricsEnabled = true,
                        cacheAlbumArtEnabled = true,
                        cacheSongArtWorkEnabled = true,
                        lyricsCacheSize = "0 B",
                        albumArtCacheSize = "0 B",
                        songArtCacheSize = "0 B",
                        totalCacheSize = "0 B",
                        customEqBands = listOf(0f, 0f, 0f, 0f, 0f),
                        customBassBoost = 0,
                        customVirtualizer = 0,
                        customAccentColor = 0xFF8B5CF6.toInt(),
                        accentColorPreset = "CUSTOM",
                        miniPlayerShowPrevious = true,
                        miniPlayerShowNext = true,
                        miniPlayerShowFavorite = true,
                        gaplessPlayback = true,
                        pauseOnZeroVolume = false,
                        fadeInOutMs = 1000,
                        crossfadeDurationSec = 4,
                        ignoreAudioDuration = 30,
                        fadeInMs = 1000,
                        fadeOutMs = 1000,
                        shakeToSkip = true,
                        keepScreenAwake = true,
                        audioBalance = 0f,
                        equalizerPreset = "FLAT",
                        lyricsAutoScroll = true,
                        reduceVolumeOnNotification = true,
                        scrobbleThresholdType = "PERCENTAGE",
                        scrobbleThresholdValue = 50,
                        recentSearches = emptyList(),
                        highRefreshRate = false,
                        alwaysShuffleMode = false,
                        homeSections = listOf("continue_listening", "quick_actions"),
                        initialTargetSection = "AUDIO"
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasText("If you face any audio issues, please turn it off.", substring = true))
        composeTestRule.onNodeWithText("If you face any audio issues, please turn it off.", substring = true)
            .assertIsDisplayed()
    }
}
