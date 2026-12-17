package com.example.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import android.os.Looper
import com.example.ui.viewmodel.MusicViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies [MusicViewModel] orchestration for Voice Boost mutual exclusivity,
 * exact informational notice emission/dismissal, and Normalize Audio toggle behavior.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicViewModelNormalizationTest {

    @Test
    fun setNormalizeAudio_disablesVoiceBoostAndSurfacesInformationalMessage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MusicViewModel(app)

        fun pumpUntil(predicate: () -> Boolean) {
            repeat(200) {
                shadowOf(Looper.getMainLooper()).idle()
                if (predicate()) return
                Thread.sleep(10L)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        vm.setVoiceBoost(true)
        pumpUntil { vm.playbackManager.isVoiceBoostEnabled && vm.preferences.getVoiceBoostSync() }
        assertTrue(vm.playbackManager.isVoiceBoostEnabled)
        assertNull(vm.voiceBoostAutoDisabledMessage.value)

        vm.setNormalizeAudio(true)
        pumpUntil {
            vm.playbackManager.isNormalizeAudioEnabled &&
                !vm.playbackManager.isVoiceBoostEnabled &&
                !vm.preferences.getVoiceBoostSync() &&
                vm.preferences.getNormalizeAudioSync()
        }
        assertTrue(vm.playbackManager.isNormalizeAudioEnabled)
        assertFalse("Voice Boost must be disabled in PlaybackManager", vm.playbackManager.isVoiceBoostEnabled)
        assertFalse("Voice Boost preference cache must immediately reflect disabled", vm.preferences.getVoiceBoostSync())
        assertTrue("Normalize preference cache must reflect enabled", vm.preferences.getNormalizeAudioSync())
        assertEquals(
            "Voice Boost has been turned off because Normalize Audio is enabled. Both effects cannot be used together.",
            vm.voiceBoostAutoDisabledMessage.value
        )

        // Turning Normalize Audio off must NOT auto-re-enable Voice Boost
        vm.setNormalizeAudio(false)
        pumpUntil { !vm.playbackManager.isNormalizeAudioEnabled && !vm.preferences.getNormalizeAudioSync() && !vm.normalizeAudio.value }
        assertFalse(vm.playbackManager.isNormalizeAudioEnabled)
        assertFalse("Voice Boost must stay off after turning off Normalize Audio", vm.playbackManager.isVoiceBoostEnabled)
        assertFalse(vm.preferences.getVoiceBoostSync())

        // Manually enabling Voice Boost works and clears notice
        vm.setVoiceBoost(true)
        pumpUntil { vm.playbackManager.isVoiceBoostEnabled && vm.preferences.getVoiceBoostSync() && vm.voiceBoost.value }
        assertTrue(vm.playbackManager.isVoiceBoostEnabled)
        assertNull(vm.voiceBoostAutoDisabledMessage.value)
    }
}
