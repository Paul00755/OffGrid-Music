package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Lyrics
import com.example.data.model.Song
import com.example.data.sync.CloudUserSettings
import com.example.service.PlaybackState
import com.example.service.SleepTimerState
import com.example.service.transcription.SecureApiKeyStore
import com.example.ui.screens.NowPlayingScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.layouts.AlternateLyricsPanel
import com.example.ui.screens.layouts.isValidGeminiApiKeyFormat
import com.example.ui.theme.LyricsLayout
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.NowPlayingLayout
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.util.AudioDeviceType
import com.example.util.AudioRouteInfo
import com.example.util.AudioTechnicalInfo
import com.example.util.AudioTechnicalMetadataReader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NowPlayingAndLyricsLayoutsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    @After
    fun tearDown() {
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    private fun sampleSong(
        bitrate: Int = 192000,
        path: String = "/storage/emulated/0/Music/GardenSong.mp3",
        format: String = "MP3"
    ) = Song(
        id = 101L,
        title = "Garden Song",
        artist = "Phoebe Bridgers",
        album = "Punisher",
        durationMs = 219000L,
        path = path,
        contentUriString = "file://$path",
        bitrate = bitrate,
        format = format
    )

    private fun sampleSyncedLyrics(): Lyrics = Lyrics(
        songId = 101L,
        plainLyrics = "[00:02.00]Someday I'm gonna live in your house up on the hill\n" +
            "[00:07.00]And when your skinhead neighbor goes missing\n" +
            "[00:12.00]I'll plant a garden in the yard then"
    )

    @Test
    fun testLyricsLayoutEnumHasThreeOptionsAndFluidGlowDefaultFallback() {
        assertEquals(3, LyricsLayout.entries.size)
        assertEquals(LyricsLayout.FLUID_GLOW, LyricsLayout.fromId(null))
        assertEquals(LyricsLayout.FLUID_GLOW, LyricsLayout.fromId("UNKNOWN_STYLE"))
        assertEquals(LyricsLayout.FLUID_GLOW, LyricsLayout.fromId("KARAOKE_SPOTLIGHT"))
        assertEquals(LyricsLayout.CLASSIC_DEFAULT, LyricsLayout.fromId("classic_default"))
        assertEquals(LyricsLayout.FLUID_GLOW, LyricsLayout.fromId("fluid_glow"))
        assertEquals(LyricsLayout.EDITORIAL_TIMELINE, LyricsLayout.fromId("EDITORIAL_TIMELINE"))
        assertEquals(NowPlayingLayout.NEON_WAVEFORM, NowPlayingLayout.fromId(null))
    }

    @Test
    fun testAudioTechnicalInfoFormattingAndBitrateNormalization() {
        assertEquals(128, AudioTechnicalMetadataReader.normalizeBitrateToKbps(128000))
        assertEquals(192, AudioTechnicalMetadataReader.normalizeBitrateToKbps(192000))
        assertEquals(320, AudioTechnicalMetadataReader.normalizeBitrateToKbps(320))
        assertEquals(0, AudioTechnicalMetadataReader.normalizeBitrateToKbps(-1))

        assertEquals("FLAC", AudioTechnicalMetadataReader.resolveFormatLabel("audio/flac", "/music/a.flac", null))
        assertEquals("MP3", AudioTechnicalMetadataReader.resolveFormatLabel("audio/mpeg", "/music/a.mp3", null))
        assertEquals("AAC", AudioTechnicalMetadataReader.resolveFormatLabel("audio/mp4a-latm", "/music/a.m4a", null))

        val hires = AudioTechnicalInfo(
            formatLabel = "FLAC",
            sampleRateHz = 96000,
            bitrateKbps = 1411,
            bitDepth = 24,
            channelCount = 2
        )
        assertEquals("FLAC • 24-bit • 96 kHz • 1411 kbps", hires.formatSummary())

        val mp3 = AudioTechnicalInfo(
            formatLabel = "MP3",
            sampleRateHz = 44100,
            bitrateKbps = 192,
            bitDepth = 0,
            channelCount = 2
        )
        assertEquals("MP3 • 44.1 kHz • 192 kbps", mp3.formatSummary())

        val wavMono = AudioTechnicalInfo(
            formatLabel = "WAV",
            sampleRateHz = 48000,
            bitrateKbps = 1536,
            bitDepth = 16,
            channelCount = 1
        )
        assertEquals("WAV • 16-bit • 48 kHz • 1536 kbps • Mono", wavMono.formatSummary())
    }

    @Test
    fun testAudioTechnicalMetadataReaderHandlesMissingFileGracefully() = runBlocking {
        AudioTechnicalMetadataReader.clearCache()
        val info = AudioTechnicalMetadataReader.readForSong(context, sampleSong(bitrate = 128000))
        assertEquals("MP3", info.formatLabel)
        assertEquals(128, info.bitrateKbps)
    }

    @Test
    fun testPreferencesAndCloudSyncPersistLyricsLayoutVolumeBarAndAdvancedInfo() = runBlocking {
        val repo = UserPreferencesRepository.getInstance(context)
        assertEquals("FLUID_GLOW", repo.lyricsLayout.first())
        assertEquals("NEON_WAVEFORM", repo.nowPlayingLayout.first())
        assertEquals("SNAKE", repo.waveformStyle.first())
        assertFalse(repo.showNowPlayingVolumeBar.first())
        assertFalse(repo.showAdvancedSongInfo.first())

        repo.setLyricsLayout(LyricsLayout.CLASSIC_DEFAULT.id)
        repo.setShowNowPlayingVolumeBar(true)
        repo.setShowAdvancedSongInfo(true)

        UserPreferencesRepository.resetInstanceForTesting()
        val reloaded = UserPreferencesRepository.getInstance(context)
        assertEquals("CLASSIC_DEFAULT", reloaded.lyricsLayout.first())
        assertTrue(reloaded.showNowPlayingVolumeBar.first())
        assertTrue(reloaded.showAdvancedSongInfo.first())

        val cloud = CloudUserSettings(
            lyricsLayout = LyricsLayout.EDITORIAL_TIMELINE.id,
            showNowPlayingVolumeBar = true,
            showAdvancedSongInfo = true
        )
        val roundTripped = CloudUserSettings.fromMap(cloud.toMap())
        assertEquals("EDITORIAL_TIMELINE", roundTripped.lyricsLayout)
        assertTrue(roundTripped.showNowPlayingVolumeBar)
        assertTrue(roundTripped.showAdvancedSongInfo)
    }

    @Test
    fun testSettingsScreenShowsFourthLyricsUiBoxAndBothNewToggles() {
        val selectedLyrics = AtomicReference("CLASSIC_DEFAULT")
        val selectedWaveform = AtomicReference("SNAKE")
        val volumeBarToggled = AtomicBoolean(false)
        val advancedInfoToggled = AtomicBoolean(false)

        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    folders = emptyList(),
                    sleepTimerState = SleepTimerState(),
                    waveformStyle = selectedWaveform.get(),
                    onSetWaveformStyle = { selectedWaveform.set(it) },
                    lyricsLayout = selectedLyrics.get(),
                    onSetLyricsLayout = { selectedLyrics.set(it) },
                    showNowPlayingVolumeBar = false,
                    onSetShowNowPlayingVolumeBar = { volumeBarToggled.set(it) },
                    showAdvancedSongInfo = false,
                    onSetShowAdvancedSongInfo = { advancedInfoToggled.set(it) },
                    initialTargetSection = "UI"
                )
            }
        }
        composeTestRule.waitForIdle()

        // Verify dedicated Layout Studio entry tile for "Lyrics UI" opens full-screen swipeable Studio
        composeTestRule.onNodeWithTag("layout_entry_lyrics").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ui_layout_studio_screen").assertIsDisplayed()
        // Verify Classic Bento plus Fluid Glow and Studio Timeline exist, and Karaoke Stage is removed
        composeTestRule.onAllNodesWithText("Classic Bento").onFirst().assertExists()
        composeTestRule.onNodeWithText("Fluid Glow").assertExists()
        composeTestRule.onNodeWithText("Karaoke Stage").assertDoesNotExist()
        composeTestRule.onNodeWithText("Studio Timeline").assertExists().performClick()
        composeTestRule.waitForIdle()

        // Confirm via "Set" button and verify callback committed + returned to UI & Theme
        composeTestRule.onNodeWithTag("layout_studio_confirm_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(LyricsLayout.EDITORIAL_TIMELINE.id, selectedLyrics.get())

        // Open visual Waveform Style Picker Dialog and verify all 7 styles including Squiggly, Wave, Bar
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("settings_waveform_picker_trigger"))
        composeTestRule.onNodeWithTag("settings_waveform_picker_trigger").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("waveform_style_picker_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("waveform_option_sleek_line").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_snake").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_bars").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_dots").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_wavy").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_bar").assertExists()
        composeTestRule.onNodeWithTag("waveform_option_squiggly").assertExists().performClick()
        composeTestRule.waitForIdle()
        assertEquals("SQUIGGLY", selectedWaveform.get())

        // Scroll directly to the two UI toggles in Now Playing & Waveform group
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(androidx.compose.ui.test.hasText("Include Volume Seek bar in Now-Playing screen"))
        composeTestRule.onNodeWithText("Include Volume Seek bar in Now-Playing screen")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(volumeBarToggled.get())

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(androidx.compose.ui.test.hasText("Display advanced song information in the Now-Playing screen"))
        composeTestRule.onNodeWithText("Display advanced song information in the Now-Playing screen")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(advancedInfoToggled.get())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun testVolumeBarAndSelectedWaveformApplyAcrossAllFourNowPlayingLayoutsIncludingNeonStudio() {
        val layouts = listOf(
            NowPlayingLayout.MODERN_BENTO.id,
            NowPlayingLayout.VINYL_TURNTABLE.id,
            NowPlayingLayout.MINIMAL_GLASS.id,
            NowPlayingLayout.NEON_WAVEFORM.id
        )

        val currentLayout = androidx.compose.runtime.mutableStateOf(layouts.first())
        val currentWaveform = androidx.compose.runtime.mutableStateOf("BARS")
        val showVol = androidx.compose.runtime.mutableStateOf(true)
        val song = sampleSong()

        composeTestRule.setContent {
            MyApplicationTheme {
                NowPlayingScreen(
                    playbackState = PlaybackState(
                        currentSong = song,
                        isPlaying = false,
                        positionMs = 2000L,
                        durationMs = 219000L,
                        queue = listOf(song)
                    ),
                    currentLyrics = sampleSyncedLyrics(),
                    audioRouteInfo = AudioRouteInfo(
                        name = "Phone Speaker",
                        type = AudioDeviceType.SPEAKER,
                        icon = Icons.Default.Speaker
                    ),
                    sleepTimerState = SleepTimerState(),
                    waveformStyle = currentWaveform.value,
                    nowPlayingLayout = currentLayout.value,
                    lyricsLayout = LyricsLayout.CLASSIC_DEFAULT.id,
                    showVolumeBar = showVol.value,
                    showAdvancedSongInfo = true,
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onFavoriteToggle = {},
                    onToggleShuffle = {},
                    onToggleRepeat = {},
                    onCustomLrcSelected = {}
                )
            }
        }

        for (layoutId in layouts) {
            currentLayout.value = layoutId
            showVol.value = true
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("now_playing_volume_seekbar", useUnmergedTree = true).assertExists()

            if (layoutId == NowPlayingLayout.NEON_WAVEFORM.id) {
                for (wf in listOf("SLEEK_LINE", "SNAKE", "BARS", "DOTS", "SQUIGGLY", "WAVY", "BAR")) {
                    currentWaveform.value = wf
                    composeTestRule.waitForIdle()
                    composeTestRule.onNodeWithTag("neon_studio_waveform_visualizer", useUnmergedTree = true).assertExists()
                }
            }

            showVol.value = false
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("now_playing_volume_seekbar", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun testAlternateLyricsLayoutsAllExposeSearchOffsetAndTranscribeControls() {
        val layouts = listOf(
            LyricsLayout.FLUID_GLOW,
            LyricsLayout.EDITORIAL_TIMELINE
        )
        val currentStyle = androidx.compose.runtime.mutableStateOf(LyricsLayout.FLUID_GLOW)
        val song = sampleSong()

        composeTestRule.setContent {
            MyApplicationTheme {
                AlternateLyricsPanel(
                    lyricsLayout = currentStyle.value,
                    song = song,
                    currentLyrics = sampleSyncedLyrics(),
                    playbackState = PlaybackState(
                        currentSong = song,
                        isPlaying = true,
                        positionMs = 4000L,
                        durationMs = 219000L
                    ),
                    positionMs = 4000L,
                    showLyricsView = true,
                    isLandscape = false,
                    userIsScrollingLyrics = false,
                    lyricsAutoScroll = true,
                    onUserIsScrollingChange = {},
                    onSeekTo = {},
                    onTogglePlayPause = {},
                    onForceFetchLyrics = {},
                    onOpenSearchLyrics = {},
                    onPickLrcFile = {},
                    onCloseLyrics = {},
                    coroutineScope = androidx.compose.runtime.rememberCoroutineScope(),
                    isTranscribeTranslateEnabled = true,
                    hasValidatedApiKey = true
                )
            }
        }

        for (style in layouts) {
            currentStyle.value = style
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("lyrics_top_bar_search_button").assertExists()
            composeTestRule.onNodeWithTag("lyrics_offset_tab_button").assertExists()
            composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertExists()
            composeTestRule.onNodeWithTag("lyrics_close_button").assertExists()
        }
    }

    private fun assertSingleLineWithoutOverflow(
        node: SemanticsNodeInteraction,
        label: String
    ) {
        val textLayoutResults = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(textLayoutResults)
        }
        assertTrue("Expected TextLayoutResult for '$label'", textLayoutResults.isNotEmpty())
        val layout = textLayoutResults.first()
        assertEquals("Expected '$label' to fit on 1 line", 1, layout.lineCount)
        assertFalse(
            "Expected '$label' not to wrap/truncate or exceed width (w=${layout.size.width} maxW=${layout.layoutInput.constraints.maxWidth} lineW=${layout.getLineRight(0)} end=${layout.getLineEnd(0)} len=${layout.layoutInput.text.length})",
            layout.size.width > layout.layoutInput.constraints.maxWidth ||
                layout.getLineRight(0) > layout.layoutInput.constraints.maxWidth.toFloat() ||
                layout.getLineEnd(0) < layout.layoutInput.text.length
        )
    }

    @Test
    fun testLyricsTranslateTranscribeGatedOnEnabledAndValidatedApiKey() {
        val song = sampleSong()
        val enabledState = androidx.compose.runtime.mutableStateOf(true)
        val validatedKeyState = androidx.compose.runtime.mutableStateOf<Boolean?>(false)
        val lyricsState = androidx.compose.runtime.mutableStateOf<Lyrics?>(sampleSyncedLyrics())
        val styleState = androidx.compose.runtime.mutableStateOf(LyricsLayout.FLUID_GLOW)

        composeTestRule.setContent {
            MyApplicationTheme {
                AlternateLyricsPanel(
                    lyricsLayout = styleState.value,
                    song = song,
                    currentLyrics = lyricsState.value,
                    playbackState = PlaybackState(
                        currentSong = song,
                        isPlaying = true,
                        positionMs = 4000L,
                        durationMs = 219000L
                    ),
                    positionMs = 4000L,
                    showLyricsView = true,
                    isLandscape = false,
                    userIsScrollingLyrics = false,
                    lyricsAutoScroll = true,
                    onUserIsScrollingChange = {},
                    onSeekTo = {},
                    onTogglePlayPause = {},
                    onForceFetchLyrics = {},
                    onOpenSearchLyrics = {},
                    onPickLrcFile = {},
                    onCloseLyrics = {},
                    coroutineScope = androidx.compose.runtime.rememberCoroutineScope(),
                    isTranscribeTranslateEnabled = enabledState.value,
                    hasValidatedApiKey = validatedKeyState.value
                )
            }
        }

        // 1. Toggle ON, but API key missing / unvalidated -> Translate & Transcribe must stay hidden
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()
        lyricsState.value = null
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("lyrics_empty_transcribe_button").assertDoesNotExist()

        // 2. Toggle OFF even with validated API key -> Translate & Transcribe must stay hidden
        enabledState.value = false
        validatedKeyState.value = true
        lyricsState.value = sampleSyncedLyrics()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()

        // 3. Toggle ON AND validated API key -> Translate/Transcribe appears cleanly in both layouts
        enabledState.value = true
        validatedKeyState.value = true
        for (style in listOf(LyricsLayout.FLUID_GLOW, LyricsLayout.EDITORIAL_TIMELINE)) {
            styleState.value = style
            lyricsState.value = sampleSyncedLyrics()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertExists()
            composeTestRule.onNodeWithText("Translate", useUnmergedTree = true).assertIsDisplayed()

            lyricsState.value = null
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertExists()
            composeTestRule.onNodeWithText("Transcribe", useUnmergedTree = true).assertIsDisplayed()
            composeTestRule.onNodeWithTag("lyrics_empty_transcribe_button").assertIsDisplayed()
        }

        // 4. SecureApiKeyStore fallback when hasValidatedApiKey is null
        assertFalse(isValidGeminiApiKeyFormat(null))
        assertFalse(isValidGeminiApiKeyFormat("sk-not-a-gemini-key"))
        assertFalse(isValidGeminiApiKeyFormat("short"))
        assertTrue(isValidGeminiApiKeyFormat("AIzaSyValidTestKey123456789012345"))

        val keyStore = SecureApiKeyStore(context)
        keyStore.deleteApiKey()
        keyStore.saveApiKey("sk-invalid-provider-key")
        validatedKeyState.value = null
        lyricsState.value = sampleSyncedLyrics()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()

        keyStore.saveApiKey("AIzaSyValidTestKey123456789012345")
        // Toggle song/view to re-trigger key resolution when store changes outside lifecycle
        styleState.value = LyricsLayout.FLUID_GLOW
        enabledState.value = false
        composeTestRule.waitForIdle()
        enabledState.value = true
        composeTestRule.waitUntil(timeoutMillis = 3000) {
            composeTestRule.onAllNodesWithTag("lyrics_transcribe_translate_button").fetchSemanticsNodes().isNotEmpty()
        }
        keyStore.deleteApiKey()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp")
    fun testLyricsEmptyStateShowsSetupPromptAndApiKeyGuideOnlyWhenNotConfigured() {
        val song = sampleSong()
        val enabledState = androidx.compose.runtime.mutableStateOf(false)
        val validatedKeyState = androidx.compose.runtime.mutableStateOf(false)

        composeTestRule.setContent {
            MyApplicationTheme {
                ProvideAdaptiveLayoutMetrics {
                    NowPlayingScreen(
                        playbackState = PlaybackState(
                            currentSong = song,
                            isPlaying = false,
                            positionMs = 0L,
                            durationMs = 219000L,
                            queue = listOf(song)
                        ),
                        currentLyrics = null,
                        audioRouteInfo = AudioRouteInfo(
                            name = "Phone Speaker",
                            type = AudioDeviceType.SPEAKER,
                            icon = Icons.Default.Speaker
                        ),
                        sleepTimerState = SleepTimerState(),
                        nowPlayingLayout = NowPlayingLayout.MODERN_BENTO.id,
                        lyricsLayout = LyricsLayout.CLASSIC_DEFAULT.id,
                        isTranscribeTranslateEnabled = enabledState.value,
                        hasValidatedApiKey = validatedKeyState.value,
                        onDismiss = {},
                        onTogglePlayPause = {},
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onSeekTo = {},
                        onFavoriteToggle = {},
                        onToggleShuffle = {},
                        onToggleRepeat = {},
                        onCustomLrcSelected = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // Open Lyrics overlay on Classic Default layout
        composeTestRule.onNodeWithContentDescription("Lyrics").performClick()
        composeTestRule.waitForIdle()

        // A. Not enabled & no key: shows helpful Settings prompt, API key guide button, NO Transcribe actions
        composeTestRule.onNodeWithText("No lyrics found for this track").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lyrics_empty_enable_gemini_hint", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Not able to find lyrics? Turn on Transcribe / Translate in Settings to generate lyrics for any song", substring = true)
        composeTestRule.onNodeWithTag("lyrics_how_to_find_api_key_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("lyrics_empty_transcribe_button").assertDoesNotExist()

        // B. Toggle ON in Settings without validated key: STILL shows Settings/verify prompt + help guide, NO Transcribe
        enabledState.value = true
        validatedKeyState.value = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_empty_enable_gemini_hint", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("lyrics_how_to_find_api_key_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("lyrics_empty_transcribe_button").assertDoesNotExist()

        // Clicking Help card opens GeminiApiKeyGuideDialog
        composeTestRule.onNodeWithTag("lyrics_how_to_find_api_key_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("gemini_api_key_guide_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("api_key_guide_close_button").performClick()
        composeTestRule.waitForIdle()

        // C. Enabled AND validated key: hides setup prompt & API key guide, shows active Transcribe cleanly
        enabledState.value = true
        validatedKeyState.value = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_empty_enable_gemini_hint").assertDoesNotExist()
        composeTestRule.onNodeWithTag("lyrics_how_to_find_api_key_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("lyrics_empty_transcribe_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lyrics_transcribe_translate_button").assertExists()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h640dp")
    fun testLyricsEmptyAndToolbarSearchButtonsStaySingleLineOnCompactPhone() {
        val song = sampleSong()
        val lyricsState = androidx.compose.runtime.mutableStateOf<Lyrics?>(null)
        val layoutState = androidx.compose.runtime.mutableStateOf(LyricsLayout.FLUID_GLOW)

        composeTestRule.setContent {
            MyApplicationTheme {
                Box(modifier = Modifier.size(320.dp, 640.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        if (layoutState.value == LyricsLayout.CLASSIC_DEFAULT) {
                            NowPlayingScreen(
                                playbackState = PlaybackState(
                                    currentSong = song,
                                    isPlaying = false,
                                    positionMs = 0L,
                                    durationMs = 219000L,
                                    queue = listOf(song)
                                ),
                                currentLyrics = lyricsState.value,
                                audioRouteInfo = AudioRouteInfo(
                                    name = "Phone Speaker",
                                    type = AudioDeviceType.SPEAKER,
                                    icon = Icons.Default.Speaker
                                ),
                                sleepTimerState = SleepTimerState(),
                                nowPlayingLayout = NowPlayingLayout.MODERN_BENTO.id,
                                lyricsLayout = LyricsLayout.CLASSIC_DEFAULT.id,
                                isTranscribeTranslateEnabled = true,
                                hasValidatedApiKey = true,
                                onDismiss = {},
                                onTogglePlayPause = {},
                                onSkipNext = {},
                                onSkipPrevious = {},
                                onSeekTo = {},
                                onFavoriteToggle = {},
                                onToggleShuffle = {},
                                onToggleRepeat = {},
                                onCustomLrcSelected = {}
                            )
                        } else {
                            AlternateLyricsPanel(
                                lyricsLayout = layoutState.value,
                                song = song,
                                currentLyrics = lyricsState.value,
                                playbackState = PlaybackState(
                                    currentSong = song,
                                    isPlaying = true,
                                    positionMs = 4000L,
                                    durationMs = 219000L
                                ),
                                positionMs = 4000L,
                                showLyricsView = true,
                                isLandscape = false,
                                userIsScrollingLyrics = false,
                                lyricsAutoScroll = true,
                                onUserIsScrollingChange = {},
                                onSeekTo = {},
                                onTogglePlayPause = {},
                                onForceFetchLyrics = {},
                                onOpenSearchLyrics = {},
                                onPickLrcFile = {},
                                onCloseLyrics = {},
                                coroutineScope = androidx.compose.runtime.rememberCoroutineScope(),
                                isTranscribeTranslateEnabled = true,
                                hasValidatedApiKey = true
                            )
                        }
                    }
                }
            }
        }

        // Empty state buttons must all stay single-line without wrapping ("Sear\nch") on 320dp compact width
        for (style in listOf(LyricsLayout.FLUID_GLOW, LyricsLayout.EDITORIAL_TIMELINE)) {
            layoutState.value = style
            lyricsState.value = null
            composeTestRule.waitForIdle()
            assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText("Auto Fetch", useUnmergedTree = true), "Auto Fetch ($style)")
            assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText("Local .LRC", useUnmergedTree = true), "Local .LRC ($style)")
            assertSingleLineWithoutOverflow(
                composeTestRule.onNode(
                    androidx.compose.ui.test.hasText("Search") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("lyrics_empty_search_button")),
                    useUnmergedTree = true
                ),
                "Search ($style)"
            )

            // Toolbar pills with synced lyrics + Translate + .LRC must also stay single-line
            lyricsState.value = sampleSyncedLyrics()
            composeTestRule.waitForIdle()
            assertSingleLineWithoutOverflow(
                composeTestRule.onNode(
                    androidx.compose.ui.test.hasText("Search") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("lyrics_top_bar_search_button")),
                    useUnmergedTree = true
                ),
                "Toolbar Search ($style)"
            )
            assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText("Translate", useUnmergedTree = true), "Toolbar Translate ($style)")
            assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText(".LRC", useUnmergedTree = true), "Toolbar .LRC ($style)")
        }

        // Classic Default empty state on 320dp compact width
        layoutState.value = LyricsLayout.CLASSIC_DEFAULT
        lyricsState.value = null
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Lyrics").performClick()
        composeTestRule.waitForIdle()
        assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText("Auto Fetch", useUnmergedTree = true), "Auto Fetch (CLASSIC)")
        assertSingleLineWithoutOverflow(composeTestRule.onNodeWithText("Local .LRC", useUnmergedTree = true), "Local .LRC (CLASSIC)")
        assertSingleLineWithoutOverflow(
            composeTestRule.onNode(
                androidx.compose.ui.test.hasText("Search") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("lyrics_empty_search_button")),
                useUnmergedTree = true
            ),
            "Search (CLASSIC)"
        )
    }

    @Test
    fun testSleepTimerDialogEnforcesPendingTimeAndTrackExtensionLimits() {
        val timerState = androidx.compose.runtime.mutableStateOf(
            SleepTimerState(
                isActive = true,
                mode = "TIME",
                remainingSeconds = 175L * 60L,
                initialMinutes = 175
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "AMOLED") {
                com.example.ui.components.SleepTimerDialog(
                    timerState = timerState.value,
                    onStartTimerMinutes = { _, _ -> },
                    onStartSongCount = {},
                    onAddMinutes = {},
                    onAddSongs = {},
                    onCancelTimer = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // At 175m pending: +5m enabled, +10m/+15m/+30m disabled
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertIsEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_15").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_30").assertIsNotEnabled()

        // At 180m pending: all time extension buttons disabled
        timerState.value = SleepTimerState(
            isActive = true,
            mode = "TIME",
            remainingSeconds = 180L * 60L,
            initialMinutes = 180
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertIsNotEnabled()

        // At 49 pending tracks (even with totalSongs = 60!): +1 enabled, +2/+5 disabled
        timerState.value = SleepTimerState(
            isActive = true,
            isTrackTimerActive = true,
            mode = "SONGS",
            totalSongs = 60,
            targetTrackCount = 60,
            elapsedSongs = 12,
            remainingSongs = 49
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_1").assertIsEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_2").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_5").assertIsNotEnabled()

        // At 50 pending tracks: all track extension buttons disabled
        timerState.value = timerState.value.copy(remainingSongs = 50)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_1").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_2").assertIsNotEnabled()
    }

    @Test
    fun testNewUiDefaultsMiniPlayerArtworkGlassAndClassicEightHomeOrder() = runBlocking {
        val repo = UserPreferencesRepository.getInstance(context)

        // Default mini-player must be ARTWORK_GLASS and default home feed must be the 8-section Classic order
        assertEquals("ARTWORK_GLASS", repo.miniPlayerStyle.first())
        assertEquals("ARTWORK_GLASS", repo.getMiniPlayerStyleSync())
        assertEquals(
            listOf(
                "continue_listening",
                "quick_actions",
                "suggestions_mix",
                "listening_stats",
                "recently_played",
                "most_played_playlists",
                "most_played",
                "top_artists"
            ),
            repo.homeSections.first()
        )
        assertEquals(
            repo.homeSections.first(),
            repo.getHomeSectionsSync()
        )

        val cloudDefaults = CloudUserSettings()
        assertEquals("ARTWORK_GLASS", cloudDefaults.miniPlayerStyle)
        assertEquals(
            "continue_listening,quick_actions,suggestions_mix,listening_stats,recently_played,most_played_playlists,most_played,top_artists",
            cloudDefaults.homeSections
        )
        val roundTripped = CloudUserSettings.fromMap(emptyMap())
        assertEquals("ARTWORK_GLASS", roundTripped.miniPlayerStyle)
        assertEquals(cloudDefaults.homeSections, roundTripped.homeSections)

        // Verify resetToDefaultSettings restores ARTWORK_GLASS, Classic 8 order, and un-overrides waveform
        repo.setMiniPlayerStyle("FLOATING")
        repo.setHomeSections(listOf("recently_played"))
        repo.setWaveformStyle("BARS", isUserExplicit = true)
        assertTrue(repo.isWaveformUserOverriddenSync())

        repo.resetToDefaultSettings()
        assertEquals("ARTWORK_GLASS", repo.miniPlayerStyle.first())
        assertEquals(
            listOf(
                "continue_listening",
                "quick_actions",
                "suggestions_mix",
                "listening_stats",
                "recently_played",
                "most_played_playlists",
                "most_played",
                "top_artists"
            ),
            repo.homeSections.first()
        )
        assertFalse(repo.isWaveformUserOverriddenSync())
        assertEquals("SNAKE", repo.waveformStyle.first())
    }
}

