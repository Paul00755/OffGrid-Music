package com.example.cast

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.MainActivity
import com.example.ui.viewmodel.MusicViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CastDualVolumeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        CastManager.resetInstanceForTesting()
    }

    private fun sampleTvDevice() = CastDevice(
        id = "gcast_living_room",
        name = "Living Room TV",
        subtitle = "Google TV",
        protocol = CastProtocol.GOOGLE_CAST,
        kind = CastDeviceKind.TV,
        mediaRouteId = "route_living_room"
    )

    @Test
    fun resolveTargetAndStepMathHandleAllModesAndFractions() {
        // AUTO adapts dynamically to external phone playback
        assertEquals(
            ResolvedCastVolumeTarget.TV,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.AUTO, isExternalPhoneAudioActive = false)
        )
        assertEquals(
            ResolvedCastVolumeTarget.PHONE,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.AUTO, isExternalPhoneAudioActive = true)
        )

        // Sticky TV / PHONE / BOTH modes stay fixed regardless of external audio state
        assertEquals(
            ResolvedCastVolumeTarget.TV,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.TV, isExternalPhoneAudioActive = true)
        )
        assertEquals(
            ResolvedCastVolumeTarget.PHONE,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.PHONE, isExternalPhoneAudioActive = false)
        )
        assertEquals(
            ResolvedCastVolumeTarget.BOTH,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.BOTH, isExternalPhoneAudioActive = false)
        )
        assertEquals(
            ResolvedCastVolumeTarget.BOTH,
            CastDualVolumeMath.resolveTarget(CastVolumeTargetMode.BOTH, isExternalPhoneAudioActive = true)
        )

        // 20-step (5%) Cast TV volume stepping never stalls on arbitrary fractions
        assertEquals(0.75f, CastDualVolumeMath.stepRemoteVolume(0.70f, 0.05f), 0.0001f)
        assertEquals(0.65f, CastDualVolumeMath.stepRemoteVolume(0.70f, -0.05f), 0.0001f)
        assertEquals(0.40f, CastDualVolumeMath.stepRemoteVolume(0.33f, 0.05f), 0.0001f)
        assertEquals(0.35f, CastDualVolumeMath.stepRemoteVolume(0.324f, 0.05f), 0.0001f)
        assertEquals(0.25f, CastDualVolumeMath.stepRemoteVolume(0.324f, -0.05f), 0.0001f)
        assertEquals(1.0f, CastDualVolumeMath.stepRemoteVolume(0.98f, 0.05f), 0.0001f)
        assertEquals(0.0f, CastDualVolumeMath.stepRemoteVolume(0.02f, -0.05f), 0.0001f)
    }

    @Test
    fun externalPlaybackClassifierDetectsVideoGamesMediaAndIgnoresIdleOrNotifications() {
        // Started game / movie / speech / media streams count as external active playback
        assertTrue(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_GAME,
                contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )
        assertTrue(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_MOVIE,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )
        assertTrue(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )

        // Idle (1) or paused (3) players (e.g. background Chrome tabs) must NEVER trigger Phone override
        assertFalse(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
                playerState = 1
            )
        )
        assertFalse(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
                playerState = 3
            )
        )

        // Notifications, alarms, ringtones, calls, and sonification never count as media/game streams
        assertFalse(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_NOTIFICATION,
                contentType = AudioAttributes.CONTENT_TYPE_SONIFICATION,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )
        assertFalse(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_ALARM,
                contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )
        assertFalse(
            CastDualVolumeMath.isStartedExternalAudioConfig(
                usage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                contentType = AudioAttributes.CONTENT_TYPE_SPEECH,
                playerState = CastDualVolumeMath.PLAYER_STATE_STARTED
            )
        )

        // Local silence grace window prevents AudioFlinger drain right after Cast starts from false-triggering
        assertFalse(
            CastDualVolumeMath.evaluateExternalPhoneAudioActive(
                isExternalAudioServicePlaying = false,
                hasStartedExternalConfig = false,
                isAudioManagerMusicActive = true,
                isOwnLocalPlaybackPlaying = false,
                withinLocalSilenceGraceWindow = true
            )
        )
        // Once past grace window, active AudioManager music while local player is silent detects external app
        assertTrue(
            CastDualVolumeMath.evaluateExternalPhoneAudioActive(
                isExternalAudioServicePlaying = false,
                hasStartedExternalConfig = false,
                isAudioManagerMusicActive = true,
                isOwnLocalPlaybackPlaying = false,
                withinLocalSilenceGraceWindow = false
            )
        )
        // ExternalAudioPlaybackService always detects immediately even inside grace window
        assertTrue(
            CastDualVolumeMath.evaluateExternalPhoneAudioActive(
                isExternalAudioServicePlaying = true,
                hasStartedExternalConfig = false,
                isAudioManagerMusicActive = false,
                isOwnLocalPlaybackPlaying = false,
                withinLocalSilenceGraceWindow = true
            )
        )
    }

    @Test
    fun castManagerSupportsAutoStickyAndBothModesWithoutCrossContamination() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val initialPhoneStep = (maxStep / 2).coerceIn(2, maxStep - 2)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, initialPhoneStep, 0)

        var externalPhonePlaying = false
        val manager = CastManager(context)
        manager.externalPhoneAudioActiveOverride = { externalPhonePlaying }

        try {
            manager.setConnectedSessionForTesting(sampleTvDevice(), remoteVolume = 0.70f)

            // 1. AUTO + no external phone audio -> hardware volume rockers adjust TV only
            val target1 = manager.handleHardwareVolumeKey(direction = 1, isRepeat = false)
            assertEquals(ResolvedCastVolumeTarget.TV, target1)
            assertEquals(0.75f, manager.sessionState.value.remoteVolume, 0.0001f)
            assertEquals(initialPhoneStep, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            assertTrue(manager.dualVolumeState.value.hudVisible)

            // Hold-repeat continues stepping TV cleanly
            manager.handleHardwareVolumeKey(direction = 1, isRepeat = true)
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)

            // 2. External audio/video/game starts -> AUTO switches seamlessly to Phone STREAM_MUSIC
            externalPhonePlaying = true
            val target2 = manager.handleHardwareVolumeKey(direction = -1, isRepeat = false)
            assertEquals(ResolvedCastVolumeTarget.PHONE, target2)
            assertEquals(initialPhoneStep - 1, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)

            // Background MediaSession route (adjustRemoteVolume) also respects AUTO -> Phone when external media is active
            manager.adjustRemoteVolume(-0.05f)
            assertEquals(initialPhoneStep - 2, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)

            // 3. Explicit sticky TV mode overrides external audio when user wants TV control
            manager.setVolumeTargetMode(CastVolumeTargetMode.TV)
            val target3 = manager.handleHardwareVolumeKey(direction = -1, isRepeat = false)
            assertEquals(ResolvedCastVolumeTarget.TV, target3)
            assertEquals(0.75f, manager.sessionState.value.remoteVolume, 0.0001f)
            assertEquals(initialPhoneStep - 2, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            // 4. Explicit sticky PHONE mode controls Phone even after external audio stops
            externalPhonePlaying = false
            manager.setVolumeTargetMode(CastVolumeTargetMode.PHONE)
            val target4 = manager.handleHardwareVolumeKey(direction = 1, isRepeat = false)
            assertEquals(ResolvedCastVolumeTarget.PHONE, target4)
            assertEquals(initialPhoneStep - 1, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            assertEquals(0.75f, manager.sessionState.value.remoteVolume, 0.0001f)

            // 5. Synchronized BOTH mode steps TV + Phone simultaneously while preserving relative offset
            manager.setVolumeTargetMode(CastVolumeTargetMode.BOTH)
            val target5 = manager.handleHardwareVolumeKey(direction = 1, isRepeat = false)
            assertEquals(ResolvedCastVolumeTarget.BOTH, target5)
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)
            assertEquals(initialPhoneStep, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            // 6. Direct Phone volume slider & mute work independently of TV volume
            manager.setPhoneVolume(0.20f)
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)
            val expectedStep20 = CastDualVolumeMath.phoneStepFromFraction(0.20f, maxStep)
            assertEquals(expectedStep20, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            // Mute/unmute TV keeps Phone untouched
            manager.toggleTvMute()
            assertEquals(0.0f, manager.sessionState.value.remoteVolume, 0.0001f)
            assertTrue(manager.dualVolumeState.value.isTvMuted)
            assertEquals(expectedStep20, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            manager.toggleTvMute()
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)

            // Mute/unmute Phone keeps TV untouched
            manager.togglePhoneMute()
            assertEquals(0, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
            assertTrue(manager.dualVolumeState.value.isPhoneMuted)
            assertEquals(0.80f, manager.sessionState.value.remoteVolume, 0.0001f)
            manager.togglePhoneMute()
            assertEquals(expectedStep20, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

            // 7. Disconnect resets sticky mode back to AUTO and hides HUD
            manager.disconnect()
            assertEquals(CastVolumeTargetMode.AUTO, manager.dualVolumeState.value.targetMode)
            assertFalse(manager.dualVolumeState.value.hudVisible)
        } finally {
            manager.release()
        }
    }

    @Test
    fun systemVolumeChangedBroadcastUpdatesPhoneStateWithoutOverwritingTvVolume() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val initialStep = (maxStep / 2).coerceIn(2, maxStep)
        val changedStep = 1

        val manager = CastManager(context)
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, initialStep, 0)
            val device = CastDevice(
                id = "dlna_samsung",
                name = "Samsung TV",
                subtitle = "DLNA",
                protocol = CastProtocol.DLNA_UPNP
            )
            // Simulate active session & register broadcast receiver cleanly
            manager.setConnectedSessionForTesting(device, remoteVolume = 0.75f)
            val registerMethod = CastManager::class.java.getDeclaredMethod("registerSystemVolumeReceiver")
            registerMethod.isAccessible = true
            registerMethod.invoke(manager)

            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, changedStep, 0)
            context.sendBroadcast(
                Intent("android.media.VOLUME_CHANGED_ACTION").apply {
                    putExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", AudioManager.STREAM_MUSIC)
                    putExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", changedStep)
                    putExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", initialStep)
                }
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Phone volume synced in dual state, while TV volume remains untouched at 75%
            assertEquals(0.75f, manager.sessionState.value.remoteVolume, 0.0001f)
            assertEquals(changedStep, manager.dualVolumeState.value.phoneVolumeStep)
            assertEquals(
                CastDualVolumeMath.phoneFractionFromStep(changedStep, maxStep),
                manager.dualVolumeState.value.phoneVolume,
                0.0001f
            )
        } finally {
            manager.release()
        }
    }

    @Test
    fun mainActivityDispatchKeyEventControlsTvPhoneAndBothWithHudOverlay() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val startPhoneStep = (maxStep / 2).coerceIn(2, maxStep - 2)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, startPhoneStep, 0)

        var externalPhoneAudio = false
        lateinit var vm: MusicViewModel
        composeTestRule.runOnUiThread {
            val activity = composeTestRule.activity
            vm = ViewModelProvider(activity)[MusicViewModel::class.java]
            vm.completeOnboarding()
            vm.castManager.externalPhoneAudioActiveOverride = { externalPhoneAudio }
            vm.castManager.setConnectedSessionForTesting(sampleTvDevice(), remoteVolume = 0.60f)
        }
        composeTestRule.waitForIdle()

        // 1. Hardware Volume Up in AUTO (idle phone) -> increments TV and opens Dual Volume HUD
        composeTestRule.runOnUiThread {
            val activity = composeTestRule.activity
            val consumedDown = activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
            val consumedUp = activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP))
            assertTrue(consumedDown)
            assertTrue(consumedUp)
        }
        composeTestRule.waitForIdle()

        assertEquals(0.65f, vm.castManager.sessionState.value.remoteVolume, 0.0001f)
        assertEquals(startPhoneStep, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
        composeTestRule.onNodeWithTag("cast_dual_volume_hud").assertIsDisplayed()
        composeTestRule.onNodeWithTag("text_tv_volume_percent").assertIsDisplayed()
        composeTestRule.onNodeWithTag("text_phone_volume_percent").assertIsDisplayed()

        // 2. Tap sticky Phone chip -> hardware Volume Down lowers phone STREAM_MUSIC without changing TV
        composeTestRule.onNodeWithTag("volume_target_chip_phone").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.runOnUiThread {
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN))
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN))
        }
        composeTestRule.waitForIdle()

        assertEquals(0.65f, vm.castManager.sessionState.value.remoteVolume, 0.0001f)
        assertEquals(
            "mode=${vm.castManager.dualVolumeState.value.targetMode} resolved=${vm.castManager.dualVolumeState.value.resolvedTarget} activeSame=${CastManager.activeInstance === vm.castManager} castPhone=${vm.castManager.dualVolumeState.value.phoneVolumeStep}",
            startPhoneStep - 1,
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        )

        // 3. Tap Both chip -> hardware Volume Up steps BOTH TV and Phone together
        composeTestRule.onNodeWithTag("volume_target_chip_both").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.runOnUiThread {
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP))
        }
        composeTestRule.waitForIdle()

        assertEquals(0.70f, vm.castManager.sessionState.value.remoteVolume, 0.0001f)
        assertEquals(startPhoneStep, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

        // 4. Switch back to Auto and activate external phone audio -> Volume Down adjusts Phone only
        composeTestRule.onNodeWithTag("volume_target_chip_auto").performClick()
        externalPhoneAudio = true
        composeTestRule.waitForIdle()

        composeTestRule.runOnUiThread {
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN))
            composeTestRule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN))
        }
        composeTestRule.waitForIdle()

        assertEquals(0.70f, vm.castManager.sessionState.value.remoteVolume, 0.0001f)
        assertEquals(startPhoneStep - 1, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

        // 5. Dismiss HUD button closes HUD cleanly, and disconnecting restores normal non-cast behavior
        composeTestRule.onNodeWithTag("btn_dismiss_cast_volume_hud").performClick()
        composeTestRule.waitForIdle()
        assertFalse(vm.castManager.dualVolumeState.value.hudVisible)

        composeTestRule.runOnUiThread {
            vm.castManager.disconnect()
        }
        composeTestRule.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun castVolumeHudOverlayRendersCompactlyAndTriggersCallbacks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val initialStep = (maxStep / 2).coerceIn(2, maxStep)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, initialStep, 0)

        var systemPanelClicked = false

        lateinit var vm: MusicViewModel
        composeTestRule.runOnUiThread {
            vm = ViewModelProvider(composeTestRule.activity)[MusicViewModel::class.java]
            vm.completeOnboarding()
            vm.castManager.systemVolumePanelLauncher = { systemPanelClicked = true }
            vm.castManager.setConnectedSessionForTesting(sampleTvDevice(), remoteVolume = 0.55f)
            vm.castManager.showDualVolumeHud()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("cast_dual_volume_hud").assertIsDisplayed()
        composeTestRule.onNodeWithText("Auto").assertIsDisplayed()
        composeTestRule.onNodeWithText("TV").assertIsDisplayed()
        composeTestRule.onNodeWithText("Phone").assertIsDisplayed()
        composeTestRule.onNodeWithText("Both").assertIsDisplayed()
        composeTestRule.onNodeWithText("55%").assertIsDisplayed()

        composeTestRule.onNodeWithTag("btn_mute_tv_volume").performClick()
        composeTestRule.waitForIdle()
        assertEquals(0.0f, vm.castManager.sessionState.value.remoteVolume, 0.0001f)
        composeTestRule.onNodeWithTag("text_tv_volume_percent").assertIsDisplayed().assertTextEquals("0%")

        composeTestRule.onNodeWithTag("btn_mute_phone_volume").performClick()
        composeTestRule.waitForIdle()
        assertEquals(0, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
        composeTestRule.onNodeWithTag("btn_mute_phone_volume").performClick()
        composeTestRule.waitForIdle()
        assertEquals(initialStep, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))

        composeTestRule.onNodeWithTag("btn_system_volume_panel").performClick()
        composeTestRule.waitForIdle()
        assertTrue(systemPanelClicked)

        composeTestRule.onNodeWithTag("btn_dismiss_cast_volume_hud").performClick()
        composeTestRule.waitForIdle()
        assertFalse(vm.castManager.dualVolumeState.value.hudVisible)

        composeTestRule.runOnUiThread {
            vm.castManager.disconnect()
        }
    }
}
