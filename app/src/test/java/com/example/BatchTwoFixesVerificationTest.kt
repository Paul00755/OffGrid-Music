package com.example

import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.media.AudioManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.robolectric.annotation.GraphicsMode
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cast.CastDevice
import com.example.cast.CastManager
import com.example.cast.CastProtocol
import com.example.cast.CastVolumeTargetMode
import com.example.data.local.AppDatabase
import com.example.service.ExternalAudioPlaybackService
import com.example.service.PlaybackManager
import com.example.service.SleepTimerManager
import com.example.ui.components.EqualizerVisualizer
import com.example.ui.screens.SettingsSection
import com.example.ui.screens.resolveSettingsTarget
import com.example.ui.theme.MyApplicationTheme
import com.example.widget.WidgetBitmapRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchTwoFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        CastManager.activeInstance?.setConnectedSessionForTesting(null)
    }

    @Test
    fun castNotificationVolumeRoutesToTvOnlyEvenWhenDualVolumeTargetIsPhone() {
        val castManager = CastManager.getInstance(context)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val timer = SleepTimerManager(scope) {}
        val pm = PlaybackManager(
            context = context,
            externalScope = scope,
            sleepTimerManager = timer,
            databaseOverride = db
        )
        try {
            val device = CastDevice(
                id = "tv-living",
                name = "Living Room TV",
                subtitle = "Smart TV",
                protocol = CastProtocol.DLNA_UPNP
            )
            castManager.setConnectedSessionForTesting(device, remoteVolume = 0.50f)
            castManager.setVolumeTargetMode(CastVolumeTargetMode.PHONE, showHud = false)

            val devInfo = pm.forwardingPlayer.deviceInfo
            assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, devInfo.playbackType)
            assertEquals(20, devInfo.maxVolume)
            assertEquals("offgrid_cast_tv-living", devInfo.routingControllerId)
            assertEquals(10, pm.forwardingPlayer.deviceVolume)

            // Notification / MediaSession volume API must ALWAYS control the casting TV, never phone stream
            pm.forwardingPlayer.increaseDeviceVolume(0)
            assertEquals(0.55f, castManager.sessionState.value.remoteVolume, 0.01f)
            assertEquals(6, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            pm.forwardingPlayer.setDeviceVolume(14, 0)
            assertEquals(0.70f, castManager.sessionState.value.remoteVolume, 0.01f)
            assertEquals(6, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            pm.forwardingPlayer.decreaseDeviceVolume(0)
            assertEquals(0.65f, castManager.sessionState.value.remoteVolume, 0.01f)
            assertEquals(6, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally {
            pm.release()
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun liveLyricsWidgetGradientRendersSmoothVariationInLightAndDarkModes() {
        val accent = Color.parseColor("#D4A373")
        val lightBmp = WidgetBitmapRenderer.renderLyricsGradientBackground(
            context = context,
            widthPx = 320,
            heightPx = 160,
            cornerRadiusDp = 22f,
            accentColor = accent,
            isLightTheme = true,
            borderColor = Color.parseColor("#CBD5E1")
        )
        val darkBmp = WidgetBitmapRenderer.renderLyricsGradientBackground(
            context = context,
            widthPx = 320,
            heightPx = 160,
            cornerRadiusDp = 22f,
            accentColor = accent,
            isLightTheme = false,
            borderColor = Color.parseColor("#24FFFFFF")
        )

        assertEquals(320, lightBmp.width)
        assertEquals(160, lightBmp.height)
        assertNotEquals(lightBmp.getPixel(30, 30), lightBmp.getPixel(290, 130))
        assertNotEquals(darkBmp.getPixel(30, 30), darkBmp.getPixel(290, 130))
        assertNotEquals(lightBmp.getPixel(160, 80), darkBmp.getPixel(160, 80))
    }

    @Test
    fun equalizerRendersCleanlyInBothLightAndDarkThemes() {
        val themeMode = mutableStateOf("DARK")
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = themeMode.value) {
                EqualizerVisualizer(
                    currentPreset = "NORMAL",
                    customBands = listOf(0f, 0.25f, -0.2f, 0.1f, 0.35f),
                    bassBoostStrength = 150,
                    virtualizerStrength = 200,
                    onPresetChange = {},
                    onBandsChange = {},
                    onBassBoostChange = {},
                    onVirtualizerChange = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("equalizer_visualizer_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("equalizer_graph_canvas").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("0dB").fetchSemanticsNodes().size >= 2)
        composeTestRule.onNodeWithText("+10").assertIsDisplayed()
        composeTestRule.onNodeWithText("-10").assertIsDisplayed()

        composeTestRule.runOnIdle { themeMode.value = "LIGHT" }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("equalizer_visualizer_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("equalizer_graph_canvas").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("0dB").fetchSemanticsNodes().size >= 2)
    }

    @Test
    fun sidebarSettingsDeepLinksResolveToExactSectionAndCardIndex() {
        val eq = resolveSettingsTarget("EQUALIZER")
        assertEquals(SettingsSection.AUDIO, eq.section)
        assertEquals(4, eq.itemIndex)
        assertEquals("EQUALIZER", eq.highlightKey)

        val timer = resolveSettingsTarget("SLEEP_TIMER")
        assertEquals(SettingsSection.PLAYBACK, timer.section)
        assertEquals(1, timer.itemIndex)
        assertEquals("SLEEP_TIMER", timer.highlightKey)

        val cache = resolveSettingsTarget("CACHE")
        assertEquals(SettingsSection.CACHE, cache.section)
        assertEquals(2, cache.itemIndex)

        val refresh = resolveSettingsTarget("REFRESH_RATE")
        assertEquals(SettingsSection.UI, refresh.section)
        assertEquals(4, refresh.itemIndex)
    }

    @Test
    fun externalAudioServiceRemovesNotificationAndStopsOnPlaybackEnded() {
        val controller = Robolectric.buildService(ExternalAudioPlaybackService::class.java).create()
        val service = controller.get()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)

        val promoteMethod = ExternalAudioPlaybackService::class.java.getDeclaredMethod("promoteForegroundNotification")
        promoteMethod.isAccessible = true
        promoteMethod.invoke(service)
        assertNotNull(shadowNm.getNotification(ExternalAudioPlaybackService.NOTIFICATION_ID))

        service.handlePlaybackStateChanged(Player.STATE_ENDED)

        // Ensure follow-up callbacks (STATE_IDLE / late metadata notification update) cannot re-post the notification
        service.handlePlaybackStateChanged(Player.STATE_IDLE)
        val updateMethod = ExternalAudioPlaybackService::class.java.getDeclaredMethod("updateForegroundNotification")
        updateMethod.isAccessible = true
        updateMethod.invoke(service)

        assertFalse(ExternalAudioPlaybackService.uiState.value.isPlaying)
        assertNull(shadowNm.getNotification(ExternalAudioPlaybackService.NOTIFICATION_ID))
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun externalAudioPlayActionOnEmptyOrEndedPlayerDismissesImmediately() {
        val controller = Robolectric.buildService(ExternalAudioPlaybackService::class.java).create()
        val service = controller.get()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)

        val promoteMethod = ExternalAudioPlaybackService::class.java.getDeclaredMethod("promoteForegroundNotification")
        promoteMethod.isAccessible = true
        promoteMethod.invoke(service)
        assertNotNull(shadowNm.getNotification(ExternalAudioPlaybackService.NOTIFICATION_ID))

        service.onStartCommand(
            android.content.Intent(ExternalAudioPlaybackService.ACTION_TOGGLE_PLAY_PAUSE),
            0,
            1
        )

        assertNull(shadowNm.getNotification(ExternalAudioPlaybackService.NOTIFICATION_ID))
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }
}
