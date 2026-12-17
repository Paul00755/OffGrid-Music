package com.example.service

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.example.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM DSP & algorithmic verification suite for the adaptive loudness normalization system.
 * Covers all 12 music-archetype scenarios, dynamic range preservation, smooth ramping,
 * Equalizer/Jam suspension, conservative fallback behavior, and bounded queue lookahead.
 */
class AdaptiveNormalizationDspTest {

    private fun makeStereoPcmFloat(
        frames: Int,
        generator: (frame: Int) -> Pair<Double, Double>
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val (l, r) = generator(i)
            buf.putFloat(l.toFloat())
            buf.putFloat(r.toFloat())
        }
        buf.flip()
        return buf
    }

    private fun drainFloats(buf: ByteBuffer): FloatArray {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        val count = dup.remaining() / 4
        val out = FloatArray(count)
        for (i in 0 until count) out[i] = dup.float
        return out
    }

    private fun rmsRange(samples: FloatArray, startFrame: Int, endFrame: Int): Double {
        val start = (startFrame * 2).coerceAtLeast(0)
        val end = (endFrame * 2).coerceAtMost(samples.size)
        if (end <= start) return 0.0
        var sumSq = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (end - start))
    }

    private fun makeDummySong(id: Long): Song = Song(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationMs = 200_000L,
        path = "/music/track_$id.mp3",
        contentUriString = "file:///music/track_$id.mp3",
        albumId = id
    )

    @Test
    fun adaptiveProfiles_handleAllTwelveMusicArchetypesSafelyAndConsistently() {
        // 1. Quietly mastered track (-23 LUFS, plenty of headroom)
        val quietMaster = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -23.0f,
            shortTermMaxLufs = -19.5f,
            shortTermP90Lufs = -21.0f,
            shortTermP10Lufs = -26.0f,
            lraLu = 5.0f,
            truePeakLinear = 0.34f,
            p995PeakLinear = 0.28f,
            vocalProminence = 0.55f,
            fileSignature = "sig_quiet"
        )
        assertTrue("Quiet master should receive positive linear boost, got ${quietMaster.optimalGain}", quietMaster.optimalGain in 2.2f..2.67f)
        assertEquals("Quiet master with generous headroom needs no limiting", 0f, quietMaster.gentleLimiterDrive, 0.001f)

        // 2. Heavily compressed loud track (-6.5 LUFS, narrow LRA = 2.5 LU)
        val loudMaster = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -6.5f,
            shortTermMaxLufs = -5.5f,
            shortTermP90Lufs = -6.0f,
            shortTermP10Lufs = -8.5f,
            lraLu = 2.5f,
            truePeakLinear = 0.99f,
            p995PeakLinear = 0.97f,
            vocalProminence = 0.50f,
            fileSignature = "sig_loud"
        )
        assertTrue("Loud compressed master should attenuate cleanly around 0.37x, got ${loudMaster.optimalGain}", loudMaster.optimalGain in 0.34f..0.41f)
        assertEquals("Attenuated tracks must use pure linear gain", 0f, loudMaster.gentleLimiterDrive, 0.001f)

        // 3. Powerful vocals (-13.5 LUFS, high vocal prominence)
        val powerfulVocals = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -13.5f,
            shortTermMaxLufs = -11.0f,
            shortTermP90Lufs = -12.0f,
            shortTermP10Lufs = -16.5f,
            lraLu = 4.5f,
            truePeakLinear = 0.88f,
            p995PeakLinear = 0.80f,
            vocalProminence = 0.88f,
            fileSignature = "sig_power_vocal"
        )
        assertTrue("Powerful vocals should receive only gentle alignment, got ${powerfulVocals.optimalGain}", powerfulVocals.optimalGain in 0.78f..0.90f)
        assertEquals(0f, powerfulVocals.gentleLimiterDrive, 0.001f)

        // 4. Soft vocals with louder background music (low vocal prominence, integrated -15.5 LUFS)
        val softVocalsLoudBgm = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -15.5f,
            shortTermMaxLufs = -13.5f,
            shortTermP90Lufs = -14.2f,
            shortTermP10Lufs = -18.0f,
            lraLu = 3.8f,
            truePeakLinear = 0.82f,
            p995PeakLinear = 0.74f,
            vocalProminence = 0.12f,
            fileSignature = "sig_soft_vocal"
        )
        // Target is -15.0 + at most +0.6 dB vocal nudge => max +1.1 dB (1.135x), never aggressively boosted
        assertTrue("Soft vocals + loud BGM must only get subtle support, got ${softVocalsLoudBgm.optimalGain}", softVocalsLoudBgm.optimalGain in 1.0f..1.16f)
        assertEquals(0f, softVocalsLoudBgm.gentleLimiterDrive, 0.001f)

        // 5. Both vocals & instruments quiet (-21.5 LUFS, rare transient peak 0.78, p995 0.42)
        val bothQuiet = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -21.5f,
            shortTermMaxLufs = -18.0f,
            shortTermP90Lufs = -19.5f,
            shortTermP10Lufs = -25.0f,
            lraLu = 5.5f,
            truePeakLinear = 0.78f,
            p995PeakLinear = 0.42f,
            vocalProminence = 0.50f,
            fileSignature = "sig_both_quiet"
        )
        assertTrue("Quiet song overall should rise meaningfully, got ${bothQuiet.optimalGain}", bothQuiet.optimalGain in 1.75f..2.25f)

        // 6. Large dynamic changes (LRA 14.5 LU)
        val wideDynamic = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -21.0f,
            shortTermMaxLufs = -11.5f,
            shortTermP90Lufs = -13.0f,
            shortTermP10Lufs = -27.5f,
            lraLu = 14.5f,
            truePeakLinear = 0.60f,
            p995PeakLinear = 0.45f,
            vocalProminence = 0.55f,
            fileSignature = "sig_wide"
        )
        assertTrue("Wide LRA track must moderate boost (<= +6 dB = 2.0x) to protect choruses, got ${wideDynamic.optimalGain}", wideDynamic.optimalGain in 1.15f..2.00f)

        // 7. Classical / orchestral (very wide LRA = 18.0 LU, peak-constrained crests)
        val orchestral = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -22.5f,
            shortTermMaxLufs = -10.5f,
            shortTermP90Lufs = -13.5f,
            shortTermP10Lufs = -31.5f,
            lraLu = 18.0f,
            truePeakLinear = 0.85f,
            p995PeakLinear = 0.52f,
            vocalProminence = 0.25f,
            fileSignature = "sig_orchestral"
        )
        assertEquals("High-LRA classical music must never engage crest limiting", 0f, orchestral.gentleLimiterDrive, 0.001f)
        assertTrue("Orchestral crescendos remain safe from clipping", orchestral.optimalGain * orchestral.p995PeakLinear <= 0.98f)

        // 8. Acoustic / folk (-18.5 LUFS, moderate LRA = 7 LU, clean headroom)
        val acoustic = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -18.5f,
            shortTermMaxLufs = -14.8f,
            shortTermP90Lufs = -16.0f,
            shortTermP10Lufs = -23.0f,
            lraLu = 7.0f,
            truePeakLinear = 0.55f,
            p995PeakLinear = 0.44f,
            vocalProminence = 0.65f,
            fileSignature = "sig_acoustic"
        )
        assertTrue("Acoustic master should boost transparently, got ${acoustic.optimalGain}", acoustic.optimalGain in 1.40f..1.60f)
        assertEquals(0f, acoustic.gentleLimiterDrive, 0.001f)

        // 9. Bass-heavy EDM (-8.0 LUFS, truePeak = 0.99f, LRA = 4 LU)
        val edm = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -8.0f,
            shortTermMaxLufs = -6.8f,
            shortTermP90Lufs = -7.2f,
            shortTermP10Lufs = -11.2f,
            lraLu = 4.0f,
            truePeakLinear = 0.99f,
            p995PeakLinear = 0.94f,
            vocalProminence = 0.35f,
            fileSignature = "sig_edm"
        )
        assertTrue("Bass-heavy EDM should attenuate cleanly around 0.45x, got ${edm.optimalGain}", edm.optimalGain in 0.41f..0.49f)
        assertEquals(0f, edm.gentleLimiterDrive, 0.001f)

        // 10. Quiet intro followed by powerful chorus (high ST-P90 relative to integrated)
        val quietIntroChorus = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -19.0f,
            shortTermMaxLufs = -11.0f,
            shortTermP90Lufs = -12.5f,
            shortTermP10Lufs = -26.0f,
            lraLu = 13.5f,
            truePeakLinear = 0.72f,
            p995PeakLinear = 0.56f,
            vocalProminence = 0.60f,
            fileSignature = "sig_intro_chorus"
        )
        assertTrue("Quiet intro + powerful chorus avoids over-boosting chorus (${quietIntroChorus.optimalGain})", quietIntroChorus.optimalGain in 1.15f..1.55f)

        // 11. Well-mastered track already near -15 LUFS -> untouched inside deadband
        val wellMastered = QueueLoudnessAnalyzer.computeAdaptiveProfile(
            integratedLufs = -15.3f,
            shortTermMaxLufs = -13.0f,
            shortTermP90Lufs = -14.0f,
            shortTermP10Lufs = -18.5f,
            lraLu = 4.5f,
            truePeakLinear = 0.85f,
            p995PeakLinear = 0.75f,
            vocalProminence = 0.55f,
            fileSignature = "sig_well_mastered"
        )
        assertEquals("Already well-mastered song must remain bit-exact 1.0x", 1.0f, wellMastered.optimalGain, 0.0001f)
        assertEquals(0f, wellMastered.gentleLimiterDrive, 0.001f)

        // 12. Perceived loudness match between quiet acoustic and loud EDM
        val quietPerceivedDb = acoustic.integratedLufs + (20.0 * kotlin.math.log10(acoustic.optimalGain.toDouble())).toFloat()
        val edmPerceivedDb = edm.integratedLufs + (20.0 * kotlin.math.log10(edm.optimalGain.toDouble())).toFloat()
        assertTrue(
            "Consecutive tracks should sit near -15 LUFS (quiet=$quietPerceivedDb, edm=$edmPerceivedDb)",
            abs(quietPerceivedDb - edmPerceivedDb) < 1.2f
        )
    }

    @Test
    fun audioProcessor_preservesInternalQuietVsLoudContrastWithoutSquashing() {
        val sampleRate = 48_000
        val totalFrames = 48_000 // 1 second: 0.5s soft intro + 0.5s powerful vocal/chorus
        val processor = AudioNormalizerProcessor().apply { isEnabled = true }
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        val profile = TrackLoudnessProfile(
            integratedLufs = -18.5f,
            lraLu = 10.0f,
            truePeakLinear = 0.52f,
            p995PeakLinear = 0.44f,
            optimalGain = 1.45f,
            gentleLimiterDrive = 0f,
            fileSignature = "dynamic_contrast_sig"
        )
        processor.setTrack(trackId = 500L, trackPath = "/music/contrast.flac", fileSignature = "dynamic_contrast_sig")
        processor.applyMeasuredProfileForTrack(processor.currentTrackKey, profile)

        val input = makeStereoPcmFloat(totalFrames) { f ->
            val amp = if (f < totalFrames / 2) 0.06 else 0.36 // 6x internal dynamic contrast!
            val vocal = amp * 0.70 * sin(2.0 * PI * 2100.0 * f / sampleRate)
            val bass = amp * 0.30 * sin(2.0 * PI * 90.0 * f / sampleRate)
            (vocal + bass) to (vocal - bass * 0.6)
        }
        val inSamples = drainFloats(input)
        val inIntroRms = rmsRange(inSamples, 4_000, 20_000)
        val inChorusRms = rmsRange(inSamples, 28_000, 46_000)
        val inputContrast = inChorusRms / inIntroRms

        processor.queueInput(input)
        val outSamples = drainFloats(processor.output)
        val outIntroRms = rmsRange(outSamples, 4_000, 20_000)
        val outChorusRms = rmsRange(outSamples, 28_000, 46_000)
        val outputContrast = outChorusRms / outIntroRms

        assertTrue(
            "Internal quiet-to-loud dynamic contrast must be preserved (in=$inputContrast, out=$outputContrast)",
            abs(outputContrast - inputContrast) < 0.35
        )
        for (sample in outSamples) {
            assertTrue(sample.isFinite())
            assertTrue("Zero clipping expected, got $sample", abs(sample) <= 1.0f)
        }
    }

    @Test
    fun equalizerAndJamSuspension_smoothlyBypassWithoutLosingEnabledState() {
        val sampleRate = 48_000
        val processor = AudioNormalizerProcessor().apply { isEnabled = true }
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        val hotProfile = TrackLoudnessProfile(
            integratedLufs = -7.0f,
            truePeakLinear = 0.95f,
            optimalGain = 0.40f,
            fileSignature = "eq_suspend_sig"
        )
        processor.setTrack(trackId = 700L, trackPath = "/music/eq_test.mp3", fileSignature = "eq_suspend_sig")
        processor.applyMeasuredProfileForTrack(processor.currentTrackKey, hotProfile)

        // Settle processor to attenuated ~0.40x gain
        repeat(60) {
            val buf = makeStereoPcmFloat(1024) { f ->
                val v = 0.4 * sin(2.0 * PI * 1000.0 * f / sampleRate)
                v to v
            }
            processor.queueInput(buf)
            drainFloats(processor.output)
        }
        assertTrue("Gain should be attenuated near 0.40x before EQ suspends it (was ${processor.currentGain})", processor.currentGain < 0.45f)

        // 1. Equalizer turns ON -> smoothly ramps back to 1.0x bypass
        processor.isSuspendedByEqualizer = true
        assertFalse(processor.isEffectivelyActive)
        repeat(80) {
            val buf = makeStereoPcmFloat(1024) { f ->
                val v = 0.4 * sin(2.0 * PI * 1000.0 * f / sampleRate)
                v to v
            }
            processor.queueInput(buf)
            drainFloats(processor.output)
        }
        assertTrue("When EQ suspends normalization, gain must ramp cleanly back to ~1.0x (was ${processor.currentGain})", abs(processor.currentGain - 1.0f) < 0.02f)

        // 2. Equalizer turns OFF -> resumes track profile automatically
        processor.isSuspendedByEqualizer = false
        assertTrue(processor.isEffectivelyActive)
        repeat(80) {
            val buf = makeStereoPcmFloat(1024) { f ->
                val v = 0.4 * sin(2.0 * PI * 1000.0 * f / sampleRate)
                v to v
            }
            processor.queueInput(buf)
            drainFloats(processor.output)
        }
        assertTrue("Resuming after EQ disable must smoothly return to 0.40x (was ${processor.currentGain})", processor.currentGain < 0.45f)

        // 3. Jam active -> suspends cleanly and resumes when Jam ends
        processor.isSuspendedByJam = true
        assertFalse(processor.isEffectivelyActive)
        repeat(80) {
            val buf = makeStereoPcmFloat(1024) { f ->
                val v = 0.4 * sin(2.0 * PI * 1000.0 * f / sampleRate)
                v to v
            }
            processor.queueInput(buf)
            drainFloats(processor.output)
        }
        assertTrue("Jam suspension must ramp gain back to 1.0x (was ${processor.currentGain})", abs(processor.currentGain - 1.0f) < 0.02f)
    }

    @Test
    fun conservativeFallback_staysBoundedAndNeverPollutesCache() {
        NormalizationCache.clear()
        val sampleRate = 48_000
        val processor = AudioNormalizerProcessor().apply { isEnabled = true }
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        processor.setTrack(trackId = 909L, trackPath = "/music/unanalyzed.mp3", fileSignature = "sig_909")
        assertTrue("Unanalyzed track should report using fallback", processor.isUsingFallback)

        // Process 120 blocks of very quiet audio (way beyond old block-80 lock!)
        repeat(120) {
            val buf = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (f in 0 until 1024) {
                val sample = (0.04 * 32767.0 * sin(2.0 * PI * 440.0 * f / sampleRate)).toInt().toShort()
                buf.putShort(sample)
                buf.putShort(sample)
            }
            buf.flip()
            processor.queueInput(buf)
            processor.output
        }

        assertTrue("Fallback must stay within conservative upper bound <= 1.32f, got ${processor.currentGain}", processor.currentGain <= 1.33f)
        assertEquals("Unverified fallback must NEVER write to NormalizationCache", null, NormalizationCache.getProfile("id_909", "sig_909"))
    }

    @Test
    fun queueLookaheadOrder_limitsAnalysisWindowAndPrioritizesCurrentTrack() {
        val largeQueue = (0L until 1000L).map { makeDummySong(it) }

        val playingOrder = QueueLoudnessAnalyzer.buildLookaheadOrder(
            songs = largeQueue,
            currentIndex = 250,
            isPlaying = true,
            repeatAll = false
        )
        assertEquals(QueueLoudnessAnalyzer.MAX_LOOKAHEAD_PLAYING, playingOrder.size)
        assertEquals(listOf(250L, 251L, 252L, 253L, 254L), playingOrder.map { it.id })

        val pausedOrder = QueueLoudnessAnalyzer.buildLookaheadOrder(
            songs = largeQueue,
            currentIndex = 250,
            isPlaying = false,
            repeatAll = false
        )
        assertEquals(QueueLoudnessAnalyzer.MAX_LOOKAHEAD_PAUSED, pausedOrder.size)
        assertEquals(listOf(250L), pausedOrder.map { it.id })

        val wrappedOrder = QueueLoudnessAnalyzer.buildLookaheadOrder(
            songs = largeQueue,
            currentIndex = 998,
            isPlaying = true,
            repeatAll = true
        )
        assertEquals(listOf(998L, 999L, 0L, 1L, 2L), wrappedOrder.map { it.id })
    }

    @Test
    fun equalizerActiveDetection_identifiesFlatVsActiveConfigurations() {
        assertFalse(EqualizerManager.computeIsActivelyEnabled(true, "NORMAL", listOf(0f, 0f, 0f, 0f, 0f), 0, 0))
        assertFalse(EqualizerManager.computeIsActivelyEnabled(true, "FLAT", listOf(0f, 0f, 0f, 0f, 0f), 0, 0))
        assertFalse(EqualizerManager.computeIsActivelyEnabled(false, "ROCK", listOf(0.5f, 0f, 0f, 0f, 0.5f), 400, 300))
        assertTrue(EqualizerManager.computeIsActivelyEnabled(true, "ROCK", listOf(0f, 0f, 0f, 0f, 0f), 0, 0))
        assertTrue(EqualizerManager.computeIsActivelyEnabled(true, "CUSTOM", listOf(0f, 0.35f, 0f, 0f, 0f), 0, 0))
        assertTrue(EqualizerManager.computeIsActivelyEnabled(true, "CUSTOM", listOf(0f, 0f, 0f, 0f, 0f), 250, 0))
        assertTrue(EqualizerManager.computeIsActivelyEnabled(true, "CUSTOM", listOf(0f, 0f, 0f, 0f, 0f), 0, 300))
    }
}
