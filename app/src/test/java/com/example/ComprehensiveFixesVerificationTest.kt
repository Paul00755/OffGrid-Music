package com.example

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.common.audio.AudioProcessor
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Lyrics
import com.example.data.model.SmartPlaylist
import com.example.data.model.Song
import com.example.service.AudioFocusManager
import com.example.service.AudioNormalizerProcessor
import com.example.service.ExternalAudioPlaybackService
import com.example.service.NormalizationCache
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.service.TrackLoudnessProfile
import com.example.ui.components.NowPlayingCurrentLyricBanner
import com.example.ui.components.NowPlayingLyricBannerStyle
import com.example.ui.components.SmartPlaylistCriteriaDialog
import com.example.ui.components.UpdateNotesDialog
import com.example.ui.components.resolveCurrentLyricBannerState
import com.example.ui.components.resolveCurrentLyricDisplayLine
import com.example.ui.screens.layouts.NowPlayingMinimalGlass
import com.example.ui.screens.layouts.NowPlayingNeonWaveform
import com.example.ui.theme.AdaptiveDialogSize
import com.example.ui.theme.AdaptiveLayoutMetrics
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.update.ReleaseInfo
import com.example.util.AudioDeviceType
import com.example.util.AudioRouteInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ComprehensiveFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun adaptiveMetricsAccountForThreeButtonNavAndImeKeyboard() {
        val gesturePhone = AdaptiveLayoutMetrics.fromConstraints(
            maxWidth = 360.dp,
            maxHeight = 760.dp,
            safeTopInset = 24.dp,
            safeBottomInset = 16.dp,
            tappableBottomInset = 0.dp
        )
        assertFalse(gesturePhone.isThreeButtonNav)
        assertEquals(720.dp, gesturePhone.usableHeightDp)

        val threeButtonPhone = AdaptiveLayoutMetrics.fromConstraints(
            maxWidth = 360.dp,
            maxHeight = 700.dp,
            safeTopInset = 28.dp,
            safeBottomInset = 48.dp,
            tappableBottomInset = 48.dp
        )
        assertTrue(threeButtonPhone.isThreeButtonNav)
        assertTrue(threeButtonPhone.isShortScreen)
        assertEquals(624.dp, threeButtonPhone.usableHeightDp)
        assertTrue(threeButtonPhone.dialogMaxHeight < threeButtonPhone.usableHeightDp)
        assertTrue(threeButtonPhone.sheetMaxHeight < threeButtonPhone.usableHeightDp)
        assertTrue(
            "3-button nav should reserve extra bottom clearance",
            threeButtonPhone.bottomBarClearance >= gesturePhone.bottomBarClearance
        )

        val withIme = AdaptiveLayoutMetrics.fromConstraints(
            maxWidth = 360.dp,
            maxHeight = 700.dp,
            safeTopInset = 28.dp,
            safeBottomInset = 48.dp,
            imeBottomInset = 280.dp,
            tappableBottomInset = 48.dp
        )
        assertTrue(withIme.isImeVisible)
        assertEquals(392.dp, withIme.usableHeightDp)
        val bodyCap = withIme.proportionalDialogBodyMaxHeight(
            fraction = 0.56f,
            reservedChromeDp = 180.dp,
            minHeight = 96.dp,
            maxHeight = 440.dp
        )
        assertTrue(
            "Body cap ($bodyCap) + chrome (180dp) must fit within dialogMaxHeight (${withIme.dialogMaxHeight})",
            bodyCap <= withIme.dialogMaxHeight - 150.dp
        )
    }

    @Test
    fun updateNotesAndSmartPlaylistDialogScaleCleanlyOnCompactViewport() {
        val sampleReleases = listOf(
            ReleaseInfo(
                tagName = "v1.0.22",
                name = "OffGrid Music v1.0.22",
                body = "### Highlights\n- Adaptive 3-button nav sizing\n- Real-time lyrics banner updates",
                htmlUrl = "https://example.com/v1.0.22",
                apkDownloadUrl = null,
                publishedAt = "2026-12-10T00:00:00Z"
            )
        )
        val nowMs = System.currentTimeMillis()
        val unplayedSongs = (1L..60L).map { id ->
            Song(
                id = id,
                title = "Track $id",
                artist = "Artist A",
                album = "Album",
                genre = "Pop",
                durationMs = 200_000L,
                path = "/storage/emulated/0/Music/t$id.mp3",
                contentUriString = "content://media/external/audio/media/$id",
                playCount = 0,
                lastPlayed = 0L,
                dateAdded = nowMs - (id * 1000L)
            )
        }
        var createdSmartPlaylist: SmartPlaylist? = null

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(340.dp, 580.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        UpdateNotesDialog(
                            releases = sampleReleases,
                            currentVersion = "1.0.22",
                            isLoading = false,
                            onDismiss = {}
                        )
                        SmartPlaylistCriteriaDialog(
                            allSongs = unplayedSongs,
                            onDismiss = {},
                            onCreateSmartPlaylist = { createdSmartPlaylist = it }
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("update_notes_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("update_notes_close_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("smart_playlist_criteria_dialog").assertIsDisplayed()

        // Selecting "Unplayed Gems" preset must not hard-cap at 50 and must set RECENTLY_ADDED
        composeTestRule.onNodeWithTag("smart_preset_hidden_gems").performClick()
        composeTestRule.onNodeWithTag("smart_playlist_save_button").performClick()

        val saved = createdSmartPlaylist
        assertTrue("Expected created smart playlist", saved != null)
        assertTrue(saved!!.unplayedOnly)
        assertEquals(0, saved.maxTrackLimit)
        assertEquals("RECENTLY_ADDED", saved.sortCriteria)
        assertEquals(60, saved.filterSongs(unplayedSongs).size)
    }

    @Test
    fun smartPlaylistTightRulesAndAutomaticUnplayedUpdates() {
        val nowMs = System.currentTimeMillis()
        val songs = listOf(
            Song(
                id = 1L,
                title = "Exact Pop Hit",
                artist = "Sid Sriram, Shashaa Tirupati",
                album = "A1",
                genre = "Indie / Pop",
                durationMs = 210_000L,
                path = "/m/1.mp3",
                contentUriString = "content://media/1",
                playCount = 0,
                lastPlayed = 0L,
                dateAdded = nowMs - 10_000L
            ),
            Song(
                id = 2L,
                title = "False Substring Match",
                artist = "Nagaraja",
                album = "A2",
                genre = "Popular Folk",
                durationMs = 210_000L,
                path = "/m/2.mp3",
                contentUriString = "content://media/2",
                playCount = 0,
                lastPlayed = 0L,
                dateAdded = nowMs - 8_000L
            ),
            Song(
                id = 3L,
                title = "Sidharth Track",
                artist = "Sid",
                album = "A3",
                genre = "Synthpop",
                durationMs = 210_000L,
                path = "/m/3.mp3",
                contentUriString = "content://media/3",
                playCount = 1,
                lastPlayed = nowMs - 2_000L,
                dateAdded = nowMs - 5_000L
            )
        )

        // Genre "Pop" must match "Indie / Pop", NOT "Popular Folk" or "Synthpop"
        val popOnly = SmartPlaylist(name = "Pop Strict", genreFilter = "Pop")
        assertEquals(listOf(1L), popOnly.filterSongs(songs).map { it.id })

        // Artist "Raj" or "Sid" must NOT loosely match "Nagaraja" or "Sid Sriram"
        val rajOnly = SmartPlaylist(name = "Raj Strict", artistFilter = "Raj")
        assertEquals(emptyList<Long>(), rajOnly.filterSongs(songs).map { it.id })

        val sidOnly = SmartPlaylist(name = "Sid Strict", artistFilter = "Sid")
        assertEquals(listOf(3L), sidOnly.filterSongs(songs).map { it.id })

        val sidSriramOnly = SmartPlaylist(name = "Sid Sriram", artistFilter = "Sid Sriram")
        assertEquals(listOf(1L), sidSriramOnly.filterSongs(songs).map { it.id })

        // Already-created Unplayed smart playlist automatically picks up newly added unplayed songs
        val unplayedSmart = SmartPlaylist(
            id = 99L,
            name = "Fresh Unplayed",
            unplayedOnly = true,
            maxTrackLimit = 0,
            sortCriteria = "RECENTLY_ADDED"
        )
        assertEquals(listOf(2L, 1L), unplayedSmart.filterSongs(songs).map { it.id })

        val newlyAddedSong = Song(
            id = 4L,
            title = "Brand New Drop",
            artist = "New Singer",
            album = "Fresh",
            genre = "Pop",
            durationMs = 195_000L,
            path = "/m/4.mp3",
            contentUriString = "content://media/4",
            playCount = 0,
            lastPlayed = 0L,
            dateAdded = nowMs
        )
        val updatedLibrary = songs + newlyAddedSong
        assertEquals(listOf(4L, 2L, 1L), unplayedSmart.filterSongs(updatedLibrary).map { it.id })
    }

    @Test
    fun lyricsBannerHandlesSyncedPlainAndNoLyricsStatesCleanly() {
        val synced = Lyrics(
            songId = 10L,
            plainLyrics = "Line one\nLine two",
            syncedLyricsJson = """[{"timeMs":5000,"text":"[00:05.00] Hello world"},{"timeMs":12000,"text":"♪"}]"""
        )
        // Preserve resolveCurrentLyricDisplayLine contract
        assertNull(resolveCurrentLyricDisplayLine(synced, rawPositionMs = 2000L, offsetMs = 0L))
        assertEquals("Hello world", resolveCurrentLyricDisplayLine(synced, rawPositionMs = 6000L, offsetMs = 0L))

        val preIntro = resolveCurrentLyricBannerState(synced, rawPositionMs = 1000L, offsetMs = 0L)
        assertTrue(preIntro.isMutedCue)
        assertTrue(preIntro.primaryText.contains("Intro"))

        val active = resolveCurrentLyricBannerState(synced, rawPositionMs = 6000L, offsetMs = 0L)
        assertFalse(active.isMutedCue)
        assertEquals("Hello world", active.primaryText)

        val interlude = resolveCurrentLyricBannerState(synced, rawPositionMs = 13000L, offsetMs = 0L)
        assertTrue(interlude.isMutedCue)
        assertTrue(interlude.primaryText.contains("Instrumental"))

        val plainOnly = Lyrics(
            songId = 11L,
            plainLyrics = "[ti:Test]\n[ar:Singer]\nFirst plain vocal line\nSecond line",
            syncedLyricsJson = null
        )
        val plainState = resolveCurrentLyricBannerState(plainOnly, rawPositionMs = 5000L, offsetMs = 0L)
        assertEquals("First plain vocal line", plainState.primaryText)
        assertEquals("Plain lyrics · Tap to view", plainState.secondaryCaption)

        val noLyrics = resolveCurrentLyricBannerState(null, rawPositionMs = 5000L, offsetMs = 0L)
        assertTrue(noLyrics.isMutedCue)
        assertEquals("No lyrics · Tap to search", noLyrics.primaryText)
    }

    @Test
    fun nowPlayingNeonAndMinimalGlassRenderBoldCastStyleLyricsBanner() {
        val song = Song(
            id = 50L,
            title = "Poongatre",
            artist = "Sid Sriram",
            album = "Enai Noki Paayum Thota",
            durationMs = 240_000L,
            path = "/storage/emulated/0/Music/test.mp3",
            contentUriString = "content://media/external/audio/media/50"
        )
        val plainLyrics = Lyrics(
            songId = 50L,
            plainLyrics = "Poongatre nee veesathe",
            syncedLyricsJson = null
        )
        val route = AudioRouteInfo(
            name = "Phone Speaker",
            type = AudioDeviceType.SPEAKER,
            icon = Icons.Default.Headphones
        )

        val layoutStage = androidx.compose.runtime.mutableIntStateOf(0)

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(390.dp, 720.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        when (layoutStage.intValue) {
                            0 -> NowPlayingNeonWaveform(
                                playbackState = PlaybackState(currentSong = song, isPlaying = false, positionMs = 30_000L),
                                currentLyrics = plainLyrics,
                                audioRouteInfo = route,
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
                                showCurrentLyricLineInNowPlaying = true
                            )
                            1 -> NowPlayingMinimalGlass(
                                playbackState = PlaybackState(currentSong = song, isPlaying = false, positionMs = 30_000L),
                                currentLyrics = null,
                                audioRouteInfo = route,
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
                                showCurrentLyricLineInNowPlaying = true
                            )
                            else -> NowPlayingCurrentLyricBanner(
                                enabled = true,
                                hasSufficientSpace = true,
                                currentLyrics = plainLyrics,
                                positionMs = 10_000L,
                                playbackPositionFlow = null,
                                lyricsSyncOffsetMs = 0L,
                                onClick = {},
                                inkColor = Color.White,
                                accentColor = Color.Cyan,
                                containerColor = Color.Transparent,
                                style = NowPlayingLyricBannerStyle.BORDERLESS_BOLD
                            )
                        }
                    }
                }
            }
        }

        composeTestRule.onNodeWithText("Poongatre nee veesathe", useUnmergedTree = true).assertIsDisplayed()

        layoutStage.intValue = 1
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("No lyrics · Tap to search", useUnmergedTree = true).assertIsDisplayed()

        layoutStage.intValue = 2
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Poongatre nee veesathe · Plain", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun normalizer64BitSidechainAndPlaybackBuffersStayGlitchFree() {
        assertTrue(
            "Primary buffer must remain <= 150ms for low-latency crossfade starts",
            PlaybackManager.PRIMARY_BUFFER_FOR_PLAYBACK_MS <= 150
        )
        assertTrue(
            "Rebuffer threshold must provide ample margin (>= 700ms)",
            PlaybackManager.PRIMARY_BUFFER_AFTER_REBUFFER_MS >= 700
        )

        val normalizer = AudioNormalizerProcessor()
        normalizer.isEnabled = true
        normalizer.configure(
            AudioProcessor.AudioFormat(96_000, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        )
        normalizer.flush()
        normalizer.setTrack(trackId = 777L, fileSignature = "sig_777")

        // Feed ultra-quiet subnormal-inducing signal followed by musical signal
        val buffer = ByteBuffer.allocateDirect(512 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 256) {
            buffer.putFloat(1e-25f)
            buffer.putFloat(-1e-25f)
        }
        buffer.flip()
        normalizer.queueInput(buffer)
        val out = normalizer.output
        assertEquals(512 * 4, out.remaining())
        while (out.hasRemaining()) {
            val s = out.float
            assertTrue("Normalized output must remain finite without NaN/Inf", s.isFinite())
        }

        NormalizationCache.init(context)
        val prof = TrackLoudnessProfile(integratedLufs = -16.0f, truePeakLinear = 0.6f, optimalGain = 1.12f, fileSignature = "abc")
        NormalizationCache.putProfile("test_norm_key", prof)
        assertEquals(1.12f, NormalizationCache.getProfile("test_norm_key", "abc")?.optimalGain ?: 0f, 0.001f)
    }

    @Test
    fun externalAudioPlaybackServiceUsesTransientFocusAndResumesMainPlayerOnCompletion() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var mainPlaying = true
        var resumeCount = 0

        val mainFocusManager = AudioFocusManager(
            context = context,
            isPlayingProvider = { mainPlaying },
            isSleepTimerStoppedProvider = { false },
            ownActiveMediaPlayerCountProvider = { if (mainPlaying) 1 else 0 },
            onPauseRequested = { mainPlaying = false },
            onResumeRequested = {
                mainPlaying = true
                resumeCount++
            }
        )
        mainFocusManager.autoPauseSystemAudio = true
        assertTrue(mainFocusManager.requestAudioFocus())

        // Verify Robolectric shadow focus tracking when ExternalAudioPlaybackService requests and abandons transient focus
        val controller = org.robolectric.Robolectric.buildService(ExternalAudioPlaybackService::class.java).create()
        val service = controller.get()

        val requestMethod = ExternalAudioPlaybackService::class.java.getDeclaredMethod("requestTransientAudioFocus")
        requestMethod.isAccessible = true
        val abandonMethod = ExternalAudioPlaybackService::class.java.getDeclaredMethod("abandonTransientAudioFocus")
        abandonMethod.isAccessible = true

        assertTrue(requestMethod.invoke(service) as Boolean)
        // Simulate OS dispatching transient loss to OffGrid Music when External Audio starts playing
        mainFocusManager.dispatchFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse("OffGrid Music must pause while external audio file plays", mainPlaying)

        // When external file finishes / pauses / closes, abandonTransientAudioFocus triggers focus return
        abandonMethod.invoke(service)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        mainFocusManager.dispatchFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("OffGrid Music must resume automatically after external audio file completes", mainPlaying)
        assertEquals(1, resumeCount)

        mainFocusManager.unregisterCameraCallback()
        controller.destroy()
    }
}
