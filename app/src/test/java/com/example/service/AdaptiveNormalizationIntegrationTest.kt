package com.example.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric integration tests verifying:
 * - [NormalizationCache] persistence & file signature invalidation
 * - Voice Boost & Normalize Audio mutual exclusivity & persistence across restart
 * - [EqualizerManager] active detection suspending Normalize Audio without destroying preferences
 * - OffGrid Jam playback isolation
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveNormalizationIntegrationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        NormalizationCache.clear()
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    @After
    fun tearDown() {
        NormalizationCache.clear()
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    @Test
    fun normalizationCache_persistsProfileAndInvalidatesOnFileSignatureChange() {
        NormalizationCache.init(context)
        val profile = TrackLoudnessProfile(
            integratedLufs = -19.2f,
            shortTermMaxLufs = -15.5f,
            shortTermP90Lufs = -17.0f,
            shortTermP10Lufs = -23.0f,
            lraLu = 6.0f,
            truePeakLinear = 0.58f,
            p995PeakLinear = 0.44f,
            vocalProminence = 0.62f,
            optimalGain = 1.62f,
            gentleLimiterDrive = 0f,
            fileSignature = "102400:1700000000:180000"
        )
        NormalizationCache.putProfile("id_42", profile)

        val validRead = NormalizationCache.getProfile("id_42", "102400:1700000000:180000")
        assertNotNull("Matching file signature must return cached profile", validRead)
        assertEquals(-19.2f, validRead!!.integratedLufs, 0.01f)
        assertEquals(6.0f, validRead.lraLu, 0.01f)
        assertEquals(1.62f, validRead.optimalGain, 0.01f)

        val staleRead = NormalizationCache.getProfile("id_42", "204800:1700005555:180000")
        assertNull("Changed file signature must invalidate stale profile", staleRead)
        assertNull("Invalidated entry should be evicted from cache", NormalizationCache.getProfile("id_42", "102400:1700000000:180000"))
    }

    @Test
    fun playbackManager_startupAndMutualExclusivityAndEqualizerAndJamWorkAcrossRestart() {
        runBlocking {
            val repo = UserPreferencesRepository.getInstance(context)
            // Simulate persisted Voice Boost = true + Normalize Audio = true across restart
            repo.setNormalizeAudio(true)
            repo.setVoiceBoost(true)
        }

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val sleepTimer1 = SleepTimerManager(scope1) {}
        val pm1 = PlaybackManager(context, scope1, sleepTimer1)
        try {
            assertTrue("Startup must keep Normalize Audio enabled", pm1.isNormalizeAudioEnabled)
            assertFalse("Startup must automatically disable Voice Boost when both were saved", pm1.isVoiceBoostEnabled)

            // EqualizerManager active preset suspends normalization without erasing normalize preference
            pm1.equalizerManager.applyPreset("ROCK")
            assertTrue("Equalizer must be active for ROCK preset", pm1.isEqualizerActiveForNormalization.value)
            assertTrue("Normalizer must be suspended by active EQ", pm1.audioNormalizerProcessor.isSuspendedByEqualizer)
            assertEquals(NormalizationModeState.SUSPENDED_BY_EQUALIZER, pm1.normalizationStatus.value.mode)
            assertTrue("Normalize Audio preference remains true", pm1.isNormalizeAudioEnabled)

            // Disabling Equalizer (NORMAL) automatically resumes normalization
            pm1.equalizerManager.applyPreset("NORMAL")
            assertFalse("Equalizer must be inactive for NORMAL preset", pm1.isEqualizerActiveForNormalization.value)
            assertFalse("Normalizer must resume automatically", pm1.audioNormalizerProcessor.isSuspendedByEqualizer)
            assertTrue(pm1.audioNormalizerProcessor.isEffectivelyActive)

            // OffGrid Jam isolation
            pm1.setJamPlaybackActive(true)
            assertTrue(pm1.audioNormalizerProcessor.isSuspendedByJam)
            assertEquals(NormalizationModeState.SUSPENDED_BY_JAM, pm1.normalizationStatus.value.mode)

            pm1.setJamPlaybackActive(false)
            assertFalse(pm1.audioNormalizerProcessor.isSuspendedByJam)
            assertTrue(pm1.audioNormalizerProcessor.isEffectivelyActive)

            // Turning off Normalize Audio must NOT re-enable Voice Boost
            pm1.isNormalizeAudioEnabled = false
            assertFalse(pm1.isNormalizeAudioEnabled)
            assertFalse(pm1.isVoiceBoostEnabled)

            // Re-enabling Voice Boost manually succeeds and keeps Normalize Audio off
            pm1.isVoiceBoostEnabled = true
            assertTrue(pm1.isVoiceBoostEnabled)
            assertFalse(pm1.isNormalizeAudioEnabled)

            // Re-enabling Normalize Audio disables Voice Boost automatically
            pm1.isNormalizeAudioEnabled = true
            assertTrue(pm1.isNormalizeAudioEnabled)
            assertFalse(pm1.isVoiceBoostEnabled)
        } finally {
            pm1.release()
            scope1.cancel()
        }

        // Simulate app restart after persisting Normalize = true, Voice Boost = false
        runBlocking {
            val repo = UserPreferencesRepository.getInstance(context)
            repo.setNormalizeAudio(true)
            repo.setVoiceBoost(false)
        }
        UserPreferencesRepository.resetInstanceForTesting()

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val sleepTimer2 = SleepTimerManager(scope2) {}
        val pm2 = PlaybackManager(context, scope2, sleepTimer2)
        try {
            assertTrue("Normalize Audio remains enabled after restart", pm2.isNormalizeAudioEnabled)
            assertFalse("Voice Boost remains disabled after restart", pm2.isVoiceBoostEnabled)
        } finally {
            pm2.release()
            scope2.cancel()
        }
    }
}
