package com.example.service

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Verifies audio quality, stability, and multi-processor combinations for:
 * - [VoiceBoostAudioProcessor]
 * - [AudioNormalizerProcessor]
 * - [QueueLoudnessAnalyzer.computeOptimalLinearGain]
 * - Full chain: VoiceBoost -> StereoBalance -> AudioNormalizer across all 4 ON/OFF combinations.
 */
class AudioDspProcessorsTest {

    private fun makeStereoPcm16(
        sampleRate: Int,
        frames: Int,
        generator: (frame: Int) -> Pair<Double, Double>
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val (l, r) = generator(i)
            val sl = (l * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val sr = (r * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            buf.putShort(sl)
            buf.putShort(sr)
        }
        buf.flip()
        return buf
    }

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

    private fun drainShorts(buf: ByteBuffer): ShortArray {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        val count = dup.remaining() / 2
        val out = ShortArray(count)
        for (i in 0 until count) out[i] = dup.short
        return out
    }

    private fun drainFloats(buf: ByteBuffer): FloatArray {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        val count = dup.remaining() / 4
        val out = FloatArray(count)
        for (i in 0 until count) out[i] = dup.float
        return out
    }

    private fun rms16(samples: ShortArray, skipFrames: Int = 0): Double {
        val start = (skipFrames * 2).coerceAtMost(samples.size)
        if (start >= samples.size) return 0.0
        var sumSq = 0.0
        for (i in start until samples.size) {
            val v = samples[i].toDouble() / 32768.0
            sumSq += v * v
        }
        return sqrt(sumSq / (samples.size - start))
    }

    private fun rmsFloat(samples: FloatArray, skipFrames: Int = 0): Double {
        val start = (skipFrames * 2).coerceAtMost(samples.size)
        if (start >= samples.size) return 0.0
        var sumSq = 0.0
        for (i in start until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (samples.size - start))
    }

    @Test
    fun voiceBoost_whenDisabled_isBitExactBypass() {
        val processor = VoiceBoostAudioProcessor()
        processor.isEnabled = false
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush()

        val input = makeStereoPcm16(48_000, 1024) { f ->
            val v = 0.4 * sin(2.0 * PI * 1000.0 * f / 48_000.0)
            v to -v * 0.5
        }
        val expected = drainShorts(input)
        processor.queueInput(input)
        val actual = drainShorts(processor.output)

        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("Bypass must be bit-exact at sample $i", expected[i], actual[i])
        }
    }

    @Test
    fun voiceBoost_enhancesCenterVocalsOverStereoBgm_withoutClippingOrNaN() {
        val sampleRate = 48_000
        val frames = 8192
        val processor = VoiceBoostAudioProcessor()
        processor.isEnabled = true
        val format = AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush()

        // Center vocal signal (2.5 kHz panned center: L == R)
        val vocalIn = makeStereoPcm16(sampleRate, frames) { f ->
            val v = 0.30 * sin(2.0 * PI * 2500.0 * f / sampleRate)
            v to v
        }
        val vocalInRms = rms16(drainShorts(vocalIn), skipFrames = 2048)
        processor.queueInput(vocalIn)
        val vocalOut = drainShorts(processor.output)
        val vocalOutRms = rms16(vocalOut, skipFrames = 2048)

        // Stereo BGM signal (80 Hz bass + 1.6 kHz anti-phase wide stereo accompaniment)
        processor.flush()
        val bgmIn = makeStereoPcm16(sampleRate, frames) { f ->
            val bass = 0.25 * sin(2.0 * PI * 80.0 * f / sampleRate)
            val wide = 0.25 * sin(2.0 * PI * 1600.0 * f / sampleRate)
            (bass + wide) to (bass - wide)
        }
        val bgmInRms = rms16(drainShorts(bgmIn), skipFrames = 2048)
        processor.queueInput(bgmIn)
        val bgmOut = drainShorts(processor.output)
        val bgmOutRms = rms16(bgmOut, skipFrames = 2048)

        val vocalGain = vocalOutRms / vocalInRms
        val bgmGain = bgmOutRms / bgmInRms

        assertTrue(
            "Center vocal band should be noticeably boosted relative to stereo BGM (vocalGain=$vocalGain, bgmGain=$bgmGain)",
            vocalGain / bgmGain > 1.8
        )
        assertTrue(
            "Stereo BGM should be attenuated (bgmGain=$bgmGain)",
            bgmGain < 0.72
        )
    }

    @Test
    fun voiceBoost_supportsHiRes96kHzFloatWithoutClippingOrNaN() {
        val sampleRate = 96_000
        val frames = 4096
        val processor = VoiceBoostAudioProcessor()
        processor.isEnabled = true
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        // Hot full-scale vocal + accompaniment signal
        val input = makeStereoPcmFloat(frames) { f ->
            val vocal = 0.75 * sin(2.0 * PI * 2500.0 * f / sampleRate)
            val bgm = 0.20 * sin(2.0 * PI * 120.0 * f / sampleRate)
            (vocal + bgm) to (vocal - bgm)
        }
        processor.queueInput(input)
        val out = drainFloats(processor.output)

        assertEquals(frames * 2, out.size)
        for (sample in out) {
            assertTrue("Output sample must be finite", sample.isFinite())
            assertTrue("Output sample must stay within [-1.0, 1.0], got $sample", abs(sample) <= 1.0f)
        }
    }

    @Test
    fun normalizeAudio_computeOptimalLinearGain_balancesHotAndQuietDynamicTracks() {
        // Hot modern pop master (-7 LUFS, true peak 0.98)
        val hotGain = QueueLoudnessAnalyzer.computeOptimalLinearGain(
            integratedLufs = -7.0f,
            truePeakLinear = 0.98f,
            p995PeakLinear = 0.95f
        )
        // Quiet acoustic/dynamic master (-20 LUFS, single snare hit at 0.95, 99.5% peaks at 0.45)
        val quietDynamicGain = QueueLoudnessAnalyzer.computeOptimalLinearGain(
            integratedLufs = -20.0f,
            truePeakLinear = 0.95f,
            p995PeakLinear = 0.45f
        )

        // Expected attenuation on hot master (~ -8 dB = 0.398x)
        assertTrue("Hot master should be attenuated around 0.40x, got $hotGain", hotGain in 0.35f..0.45f)
        // Quiet dynamic master should receive meaningful boost (~ +3.5 to +5 dB = 1.5x..1.8x) instead of being choked to 0.98x
        assertTrue(
            "Quiet dynamic master should be lifted meaningfully above 1.4x despite single loud transient, got $quietDynamicGain",
            quietDynamicGain in 1.40f..1.85f
        )
    }

    @Test
    fun fullChain_allFourVoiceBoostAndNormalizeCombinations_preserveQualityAndConsistency() {
        val sampleRate = 48_000
        val frames = 24_000
        val format = AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT)

        // Two tracks: one loud (-7 LUFS), one quiet (-21 LUFS)
        val loudGain = QueueLoudnessAnalyzer.computeOptimalLinearGain(-7.0f, 0.96f, 0.92f)
        val quietGain = QueueLoudnessAnalyzer.computeOptimalLinearGain(-21.0f, 0.40f, 0.32f)

        fun runChain(
            trackId: Long,
            voiceBoostOn: Boolean,
            normalizeOn: Boolean,
            amplitude: Double,
            lockedGain: Float
        ): Pair<Double, Float> {
            val vb = VoiceBoostAudioProcessor().apply { isEnabled = voiceBoostOn }
            val bal = StereoBalanceAudioProcessor().apply { balance = 0f }
            val norm = AudioNormalizerProcessor().apply { isEnabled = normalizeOn }

            vb.configure(format); vb.flush()
            bal.configure(format); bal.flush()
            norm.configure(format); norm.flush()
            if (normalizeOn) {
                norm.setTrack(trackId)
                norm.applyMeasuredGainForTrack(norm.currentTrackKey, lockedGain)
            }

            val input = makeStereoPcmFloat(frames) { f ->
                val vocal = amplitude * 0.65 * sin(2.0 * PI * 2200.0 * f / sampleRate)
                val bgm = amplitude * 0.35 * sin(2.0 * PI * 180.0 * f / sampleRate)
                (vocal + bgm) to (vocal - bgm)
            }

            vb.queueInput(input)
            bal.queueInput(vb.output)
            norm.queueInput(bal.output)
            val out = drainFloats(norm.output)

            var maxPeak = 0f
            for (s in out) {
                assertTrue("Sample must be finite in combo(vb=$voiceBoostOn, norm=$normalizeOn)", s.isFinite())
                val a = abs(s)
                if (a > maxPeak) maxPeak = a
            }
            assertTrue(
                "Zero clipping violation in combo(vb=$voiceBoostOn, norm=$normalizeOn): peak=$maxPeak",
                maxPeak <= 1.0f
            )
            return rmsFloat(out, skipFrames = 14_000) to maxPeak
        }

        // Test all 4 combinations: (OFF,OFF), (ON,OFF), (OFF,ON), (ON,ON)
        val combinations = listOf(
            false to false,
            true to false,
            false to true,
            true to true
        )

        for ((vbOn, normOn) in combinations) {
            val (loudRms, _) = runChain(101L, vbOn, normOn, amplitude = 0.80, lockedGain = loudGain)
            val (quietRms, _) = runChain(102L, vbOn, normOn, amplitude = 0.16, lockedGain = quietGain)

            assertTrue("Audio signal must remain audible for combo($vbOn,$normOn)", loudRms > 0.05 && quietRms > 0.05)

            if (normOn) {
                // Input amplitude ratio is 5.0x (14 dB difference); normalized output should be tightly matched!
                val outputRatio = maxOf(loudRms, quietRms) / minOf(loudRms, quietRms)
                assertTrue(
                    "Normalize Audio must equalize loud & quiet tracks tightly (vb=$vbOn, ratio=$outputRatio)",
                    outputRatio < 1.20
                )
            }
        }
    }
}
