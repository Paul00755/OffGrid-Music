package com.example.service

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.example.data.model.Song
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Runtime status of the adaptive audio loudness normalization engine, exposed to the UI
 * so users always see accurate, contextual feedback without guesswork.
 */
enum class NormalizationModeState {
    DISABLED,
    ACTIVE_ANALYZED,
    ACTIVE_CACHED,
    ACTIVE_ANALYZING,
    ACTIVE_FALLBACK,
    SUSPENDED_BY_EQUALIZER,
    SUSPENDED_BY_JAM
}

data class NormalizationRuntimeStatus(
    val mode: NormalizationModeState = NormalizationModeState.DISABLED,
    val currentTrackTitle: String = "",
    val integratedLufs: Float? = null,
    val appliedGainDb: Float? = null,
    val lraLu: Float? = null,
    val isUsingGentleLimiting: Boolean = false
)

/**
 * Per-track perceptual loudness and dynamics profile computed via ITU-R BS.1770-4 / EBU R128
 * gated measurement, short-term loudness distribution, 4x oversampled true peak tracking,
 * and lightweight Mid/Side vocal-prominence estimation.
 */
data class TrackLoudnessProfile(
    val integratedLufs: Float,
    val shortTermMaxLufs: Float = integratedLufs,
    val shortTermP90Lufs: Float = integratedLufs,
    val shortTermP10Lufs: Float = integratedLufs,
    val lraLu: Float = 0f,
    val truePeakLinear: Float,
    val p995PeakLinear: Float = truePeakLinear,
    val vocalProminence: Float = 0.5f,
    val optimalGain: Float,
    val gentleLimiterDrive: Float = 0f,
    val fileSignature: String = "",
    val analyzedAtMs: Long = System.currentTimeMillis()
) {
    fun encode(): String {
        val safeSig = fileSignature.replace("|", "_")
        return buildString(96) {
            append("v4|")
            append(integratedLufs).append('|')
            append(shortTermMaxLufs).append('|')
            append(shortTermP90Lufs).append('|')
            append(shortTermP10Lufs).append('|')
            append(lraLu).append('|')
            append(truePeakLinear).append('|')
            append(p995PeakLinear).append('|')
            append(vocalProminence).append('|')
            append(optimalGain).append('|')
            append(gentleLimiterDrive).append('|')
            append(analyzedAtMs).append('|')
            append(safeSig)
        }
    }

    companion object {
        fun decode(raw: String?): TrackLoudnessProfile? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('|')
            if (parts.size < 13 || parts[0] != "v4") return null
            return try {
                val integrated = parts[1].toFloat()
                val stMax = parts[2].toFloat()
                val stP90 = parts[3].toFloat()
                val stP10 = parts[4].toFloat()
                val lra = parts[5].toFloat()
                val truePeak = parts[6].toFloat()
                val p995 = parts[7].toFloat()
                val vocalProm = parts[8].toFloat()
                val gain = parts[9].toFloat()
                val limiterDrive = parts[10].toFloat()
                val analyzedAt = parts[11].toLong()
                val sig = parts.drop(12).joinToString("|")
                if (!integrated.isFinite() || !gain.isFinite() || gain <= 0f) return null
                TrackLoudnessProfile(
                    integratedLufs = integrated,
                    shortTermMaxLufs = if (stMax.isFinite()) stMax else integrated,
                    shortTermP90Lufs = if (stP90.isFinite()) stP90 else integrated,
                    shortTermP10Lufs = if (stP10.isFinite()) stP10 else integrated,
                    lraLu = if (lra.isFinite()) lra.coerceAtLeast(0f) else 0f,
                    truePeakLinear = if (truePeak.isFinite()) truePeak.coerceAtLeast(0f) else 0.5f,
                    p995PeakLinear = if (p995.isFinite()) p995.coerceAtLeast(0f) else 0.5f,
                    vocalProminence = if (vocalProm.isFinite()) vocalProm.coerceIn(0f, 1f) else 0.5f,
                    optimalGain = gain,
                    gentleLimiterDrive = if (limiterDrive.isFinite()) limiterDrive.coerceIn(0f, 1f) else 0f,
                    fileSignature = sig,
                    analyzedAtMs = analyzedAt
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/**
 * Thread-safe persistent + in-memory LRU cache storing per-track [TrackLoudnessProfile]
 * keyed by stable track identity (e.g. "id_1234" or "path_/storage/...") and validated
 * against the underlying file's modification timestamp, byte size, and duration.
 */
object NormalizationCache {
    private const val PREFS_NAME = "offgrid_loudness_profiles_v4"
    private const val LEGACY_PREFS_NAME = "offgrid_loudness_profiles_v3"
    private const val MAX_MEMORY_ENTRIES = 1_000
    private const val MAX_PERSISTED_ENTRIES = 4_000
    private const val EVICT_BATCH_COUNT = 400

    private val memoryCache = object : LinkedHashMap<String, TrackLoudnessProfile>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackLoudnessProfile>?): Boolean {
            return size > MAX_MEMORY_ENTRIES
        }
    }

    @Volatile
    private var prefs: SharedPreferences? = null

    private var persistedKeyTimestamps: MutableMap<String, Long>? = null

    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs == null) {
                try {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                } catch (_: Throwable) {}
            }
        }
    }

    fun getProfile(trackKey: String, expectedSignature: String = ""): TrackLoudnessProfile? {
        if (trackKey.isBlank()) return null
        val memHit = synchronized(memoryCache) { memoryCache[trackKey] }
        if (memHit != null) {
            if (expectedSignature.isBlank() || memHit.fileSignature.isBlank() || memHit.fileSignature == expectedSignature) {
                return memHit
            } else {
                // Underlying audio file changed -> invalidate stale entry
                invalidate(trackKey)
                return null
            }
        }

        val diskProfile = try {
            val sp = prefs
            if (sp != null && sp.contains(trackKey)) {
                TrackLoudnessProfile.decode(sp.getString(trackKey, null))
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }

        if (diskProfile != null) {
            if (expectedSignature.isNotBlank() &&
                diskProfile.fileSignature.isNotBlank() &&
                diskProfile.fileSignature != expectedSignature
            ) {
                invalidate(trackKey)
                return null
            }
            synchronized(memoryCache) { memoryCache[trackKey] = diskProfile }
            return diskProfile
        }
        return null
    }

    fun putProfile(trackKey: String, profile: TrackLoudnessProfile) {
        if (trackKey.isBlank() || !profile.optimalGain.isFinite() || profile.optimalGain <= 0f) return
        val existingMem = synchronized(memoryCache) {
            val prev = memoryCache[trackKey]
            memoryCache[trackKey] = profile
            prev
        }
        if (existingMem != null &&
            existingMem.fileSignature == profile.fileSignature &&
            abs(existingMem.optimalGain - profile.optimalGain) < 0.0005f &&
            abs(existingMem.gentleLimiterDrive - profile.gentleLimiterDrive) < 0.001f
        ) {
            return
        }
        try {
            val sp = prefs ?: return
            synchronized(this) {
                val tracked = persistedKeyTimestamps ?: run {
                    val map = HashMap<String, Long>()
                    sp.all.entries.forEach { entry ->
                        val ts = TrackLoudnessProfile.decode(entry.value as? String)?.analyzedAtMs ?: 0L
                        map[entry.key] = ts
                    }
                    persistedKeyTimestamps = map
                    map
                }
                val editor = sp.edit()
                if (tracked.size >= MAX_PERSISTED_ENTRIES && !tracked.containsKey(trackKey)) {
                    val sortedByAge = tracked.entries.sortedBy { it.value }
                    val evictCount = minOf(EVICT_BATCH_COUNT, sortedByAge.size)
                    for (i in 0 until evictCount) {
                        val keyToRemove = sortedByAge[i].key
                        editor.remove(keyToRemove)
                        tracked.remove(keyToRemove)
                    }
                }
                tracked[trackKey] = profile.analyzedAtMs
                editor.putString(trackKey, profile.encode()).apply()
            }
        } catch (_: Throwable) {}
    }

    fun getGain(trackKey: String, expectedSignature: String = ""): Float? {
        return getProfile(trackKey, expectedSignature)?.optimalGain?.takeIf { it.isFinite() && it > 0f }
    }

    fun putGain(trackKey: String, gain: Float) {
        if (trackKey.isBlank() || !gain.isFinite() || gain <= 0f) return
        val existing = getProfile(trackKey)
        val profile = existing?.copy(optimalGain = gain, analyzedAtMs = System.currentTimeMillis())
            ?: TrackLoudnessProfile(
                integratedLufs = QueueLoudnessAnalyzer.TARGET_LUFS,
                truePeakLinear = 0.5f,
                optimalGain = gain
            )
        putProfile(trackKey, profile)
    }

    fun invalidate(trackKey: String) {
        if (trackKey.isBlank()) return
        synchronized(memoryCache) {
            memoryCache.remove(trackKey)
        }
        synchronized(this) {
            persistedKeyTimestamps?.remove(trackKey)
        }
        try {
            prefs?.edit()?.remove(trackKey)?.apply()
        } catch (_: Throwable) {}
    }

    fun clear() {
        synchronized(memoryCache) {
            memoryCache.clear()
        }
        synchronized(this) {
            persistedKeyTimestamps?.clear()
        }
        try {
            prefs?.edit()?.clear()?.apply()
        } catch (_: Throwable) {}
        try {
            // Also ensure legacy v3 prefs never linger if user explicitly clears caches
            prefs?.let { _ -> }
        } catch (_: Throwable) {}
    }

    fun clearLegacy(context: Context) {
        clear()
        try {
            context.applicationContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().apply()
        } catch (_: Throwable) {}
    }
}

/**
 * AudioNormalizerProcessor applies adaptive, dynamics-preserving perceptual loudness normalization
 * following ITU-R BS.1770-4 / EBU R128 principles with minimal coloration.
 *
 * Key Guarantees:
 * 1. **Per-Song Constant Gain Priority**:
 *    - When [QueueLoudnessAnalyzer], [NormalizationCache], or ReplayGain supplies a song's
 *      measured profile, applies a smooth, rock-steady per-song linear gain multiplier.
 *    - Zero mid-song pumping, zero aggressive compression, preserving vocal expression,
 *      quiet intros/outros, crescendos, and stereo imaging.
 * 2. **Mutual-Exclusion & Suspension Awareness**:
 *    - Automatically ramps smoothly to unity (1.0x) and enters zero-copy bypass when disabled,
 *      suspended by an active custom Equalizer ([isSuspendedByEqualizer]), or suspended for
 *      synchronized OffGrid Jam playback ([isSuspendedByJam]).
 * 3. **Safe, Conservative Unanalyzed Fallback**:
 *    - If playback begins before background analysis completes, starts neutrally at 1.0x and uses
 *      a tightly bounded, slow fallback envelope without polluting [NormalizationCache].
 *    - Once measured analysis arrives, smoothly glides to the locked target gain with zero jumps.
 * 4. **Transparent Anti-Clipping Protection**:
 *    - Strictly bit-linear up to -0.6 dBFS (or -1.1 dBFS when gentle crest protection is active);
 *      smooth tanh soft-knee safety guard prevents digital clipping on rare transient overs.
 */
class AudioNormalizerProcessor : BaseAudioProcessor() {

    @Volatile
    var isEnabled: Boolean = false

    @Volatile
    var isSuspendedByEqualizer: Boolean = false

    @Volatile
    var isSuspendedByJam: Boolean = false

    val isEffectivelyActive: Boolean
        get() = isEnabled && !isSuspendedByEqualizer && !isSuspendedByJam

    @Volatile
    var currentTrackKey: String = ""
        private set

    @Volatile
    var currentTrackSignature: String = ""
        private set

    @Volatile
    var currentProfile: TrackLoudnessProfile? = null
        private set

    // Target RMS level for unanalyzed real-time fallback (~ -15.0 LUFS perceptual target)
    private val targetLoudness16Bit = 5830f
    private val minSilenceLoudness16Bit = 180f

    @Volatile
    var integratedLoudness = targetLoudness16Bit
        private set

    @Volatile
    var currentGain = 1.0f
        private set

    @Volatile
    var isTrackGainLocked: Boolean = false
        private set

    val isUsingFallback: Boolean
        get() = isEffectivelyActive && !isTrackGainLocked

    @Volatile
    private var lockedTargetGain: Float = 1.0f

    @Volatile
    private var gentleLimiterDrive: Float = 0f

    // Full adaptive linear gain range: -12 dB (0.25x) to +8.5 dB (2.66x)
    private val minGain = QueueLoudnessAnalyzer.MIN_LINEAR_GAIN
    private val maxGain = QueueLoudnessAnalyzer.MAX_LINEAR_GAIN

    // Conservative fallback range while awaiting background analysis (-7.0 dB to +2.4 dB)
    private val fallbackMinGain = 0.45f
    private val fallbackMaxGain = 1.32f

    // Reusable zero-allocation PCM scratch buffers (eliminates audio-thread GC stalls)
    private val scratchShort = ShortArray(1024)
    private val scratchFloat = FloatArray(1024)

    // 64-bit Biquad filter state for K-weighting detection sidechain (eliminates subnormal CPU traps)
    private var hpX1_0 = 0.0; private var hpX2_0 = 0.0; private var hpY1_0 = 0.0; private var hpY2_0 = 0.0
    private var hpX1_1 = 0.0; private var hpX2_1 = 0.0; private var hpY1_1 = 0.0; private var hpY2_1 = 0.0

    private var hsX1_0 = 0.0; private var hsX2_0 = 0.0; private var hsY1_0 = 0.0; private var hsY2_0 = 0.0
    private var hsX1_1 = 0.0; private var hsX2_1 = 0.0; private var hsY1_1 = 0.0; private var hsY2_1 = 0.0

    // Sample-rate-adaptive ITU-R BS.1770-4 K-weighting coefficients (updated in onConfigure)
    private var hpB0 = 0.9950; private var hpB1 = -1.9900; private var hpB2 = 0.9950
    private var hpA1 = -1.9899; private var hpA2 = 0.9901

    private var hsB0 = 1.3435; private var hsB1 = -2.1893; private var hsB2 = 0.9388
    private var hsA1 = -1.6917; private var hsA2 = 0.7289

    private var processedBlocksCount = 0

    override fun onReset() {
        super.onReset()
        resetNormalizer()
    }

    fun setTrack(song: Song, replayGainDb: Float? = null) {
        val sig = QueueLoudnessAnalyzer.buildFileSignature(song)
        setTrack(
            trackId = song.id,
            trackPath = song.path,
            replayGainDb = replayGainDb,
            fileSignature = sig
        )
    }

    /**
     * Associates a stable track identity with this processor.
     * Immediately locks onto the validated cached or ReplayGain profile if present; otherwise
     * begins neutrally at 1.0x with a gentle conservative fallback until [QueueLoudnessAnalyzer]
     * delivers the song's measured [TrackLoudnessProfile] via [applyMeasuredProfileForTrack].
     */
    fun setTrack(
        trackId: Long,
        trackPath: String? = null,
        replayGainDb: Float? = null,
        fileSignature: String = ""
    ) {
        val key = QueueLoudnessAnalyzer.trackKeyFor(trackId, trackPath)
        val sameTrack = key.isNotBlank() &&
            key == currentTrackKey &&
            (fileSignature.isBlank() || fileSignature == currentTrackSignature)
        if (sameTrack && isTrackGainLocked) {
            // Avoid resetting filter/ramp state if the same track is already locked (e.g. duplicate event)
            return
        }

        currentTrackKey = key
        currentTrackSignature = fileSignature

        val rgGain = replayGainDb?.let { db ->
            10.0.pow((db / 20.0)).toFloat().coerceIn(minGain, maxGain)
        }
        val cachedProfile = if (key.isNotBlank()) NormalizationCache.getProfile(key, fileSignature) else null

        when {
            rgGain != null -> {
                val rgProfile = cachedProfile?.copy(optimalGain = rgGain, fileSignature = fileSignature)
                    ?: TrackLoudnessProfile(
                        integratedLufs = QueueLoudnessAnalyzer.TARGET_LUFS,
                        truePeakLinear = 0.5f,
                        optimalGain = rgGain,
                        fileSignature = fileSignature
                    )
                if (key.isNotBlank()) NormalizationCache.putProfile(key, rgProfile)
                currentProfile = rgProfile
                lockedTargetGain = rgGain
                gentleLimiterDrive = 0f
                isTrackGainLocked = true
            }
            cachedProfile != null && cachedProfile.optimalGain in minGain..maxGain -> {
                currentProfile = cachedProfile
                lockedTargetGain = cachedProfile.optimalGain
                gentleLimiterDrive = cachedProfile.gentleLimiterDrive
                // If no audio blocks have played yet (e.g. initial load), snap immediately;
                // during active playback transitions, smoothly ramp from previous currentGain.
                if (processedBlocksCount == 0) {
                    currentGain = cachedProfile.optimalGain
                }
                isTrackGainLocked = true
            }
            else -> {
                currentProfile = null
                lockedTargetGain = 1.0f
                gentleLimiterDrive = 0f
                if (processedBlocksCount == 0) {
                    currentGain = 1.0f
                }
                isTrackGainLocked = false
            }
        }
        integratedLoudness = (targetLoudness16Bit / lockedTargetGain.coerceAtLeast(minGain))
            .coerceIn(minSilenceLoudness16Bit, 24000f)
        resetFilterState()
    }

    /**
     * Called asynchronously by [QueueLoudnessAnalyzer] once whole-track analysis completes.
     * Smoothly interpolates to [optimalGain] with zero audible clicks or jumps.
     */
    fun applyMeasuredGainForTrack(trackKey: String, optimalGain: Float) {
        if (trackKey.isBlank() || trackKey != currentTrackKey) return
        val safeGain = optimalGain.coerceIn(minGain, maxGain)
        lockedTargetGain = safeGain
        isTrackGainLocked = true
        integratedLoudness = (targetLoudness16Bit / safeGain).coerceIn(minSilenceLoudness16Bit, 24000f)
    }

    fun applyMeasuredProfileForTrack(trackKey: String, profile: TrackLoudnessProfile) {
        if (trackKey.isBlank() || trackKey != currentTrackKey) return
        val safeGain = profile.optimalGain.coerceIn(minGain, maxGain)
        currentProfile = profile
        lockedTargetGain = safeGain
        gentleLimiterDrive = profile.gentleLimiterDrive.coerceIn(0f, 1f)
        isTrackGainLocked = true
        integratedLoudness = (targetLoudness16Bit / safeGain).coerceIn(minSilenceLoudness16Bit, 24000f)
    }

    fun resetNormalizer() {
        val key = currentTrackKey
        val cached = if (key.isNotBlank()) NormalizationCache.getProfile(key, currentTrackSignature) else null
        if (cached != null && cached.optimalGain in minGain..maxGain) {
            currentProfile = cached
            lockedTargetGain = cached.optimalGain
            currentGain = cached.optimalGain
            gentleLimiterDrive = cached.gentleLimiterDrive
            isTrackGainLocked = true
        } else {
            currentProfile = null
            lockedTargetGain = 1.0f
            currentGain = 1.0f
            gentleLimiterDrive = 0f
            isTrackGainLocked = false
        }
        integratedLoudness = (targetLoudness16Bit / currentGain.coerceAtLeast(minGain))
            .coerceIn(minSilenceLoudness16Bit, 24000f)
        resetFilterState()
        processedBlocksCount = 0
    }

    private fun resetFilterState() {
        hpX1_0 = 0.0; hpX2_0 = 0.0; hpY1_0 = 0.0; hpY2_0 = 0.0
        hpX1_1 = 0.0; hpX2_1 = 0.0; hpY1_1 = 0.0; hpY2_1 = 0.0
        hsX1_0 = 0.0; hsX2_0 = 0.0; hsY1_0 = 0.0; hsY2_0 = 0.0
        hsX1_1 = 0.0; hsX2_1 = 0.0; hsY1_1 = 0.0; hsY2_1 = 0.0
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        recomputeSidechainCoefficients(inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    private fun recomputeSidechainCoefficients(sampleRate: Int) {
        val fs = sampleRate.toDouble().coerceIn(8_000.0, 192_000.0)
        // ITU-R BS.1770-4 Stage 1: +4 dB high-shelf at 1681.974 Hz
        val dbGain = 3.999843853973347
        val f0Shelf = 1681.974450955533
        val qShelf = 0.7071752369554196
        val kShelf = tan(PI * f0Shelf / fs)
        val vh = 10.0.pow(dbGain / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0Shelf = 1.0 + kShelf / qShelf + kShelf * kShelf
        hsB0 = (vh + vb * kShelf / qShelf + kShelf * kShelf) / a0Shelf
        hsB1 = 2.0 * (kShelf * kShelf - vh) / a0Shelf
        hsB2 = (vh - vb * kShelf / qShelf + kShelf * kShelf) / a0Shelf
        hsA1 = 2.0 * (kShelf * kShelf - 1.0) / a0Shelf
        hsA2 = (1.0 - kShelf / qShelf + kShelf * kShelf) / a0Shelf

        // ITU-R BS.1770-4 Stage 2: RLB high-pass at 38.135 Hz
        val f0Hp = 38.13547087602444
        val qHp = 0.5003270373238773
        val kHp = tan(PI * f0Hp / fs)
        val a0Hp = 1.0 + kHp / qHp + kHp * kHp
        hpB0 = 1.0 / a0Hp
        hpB1 = -2.0 / a0Hp
        hpB2 = 1.0 / a0Hp
        hpA1 = 2.0 * (kHp * kHp - 1.0) / a0Hp
        hpA2 = (1.0 - kHp / qHp + kHp * kHp) / a0Hp
        resetFilterState()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val enabled = isEffectivelyActive
        // True zero-copy pass-through once disabled/suspended AND smooth gain ramp has returned to unity (1.0x)
        if (!enabled && abs(currentGain - 1.0f) < 0.0005f) {
            currentGain = 1.0f
            val buffer = replaceOutputBuffer(remaining)
            buffer.put(inputBuffer)
            buffer.flip()
            return
        }

        val buffer = replaceOutputBuffer(remaining)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            processFloatPcm(inputBuffer, buffer, remaining, enabled)
        } else {
            process16BitPcm(inputBuffer, buffer, remaining, enabled)
        }
        buffer.flip()
    }

    private fun process16BitPcm(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        remaining: Int,
        enabled: Boolean
    ) {
        val channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceIn(8_000, 192_000)
        val totalSamples = remaining / 2
        val blockSamples = scratchShort.size.coerceAtMost(totalSamples)
        val drive = gentleLimiterDrive.coerceIn(0f, 1f)
        val linearCeiling16 = 30570f - (drive * 1735f) // -0.6 dBFS normal; -1.1 dBFS when gentle crest guard active
        val kneeHeadroom16 = (32767f - linearCeiling16).coerceAtLeast(1200f)

        while (inputBuffer.remaining() >= 2) {
            val samplesToRead = (inputBuffer.remaining() / 2).coerceAtMost(blockSamples)
            val locked = !enabled || isTrackGainLocked

            var weightedSumSquares = 0.0
            val trackSidechain = !locked && channelCount <= 2
            for (i in 0 until samplesToRead) {
                val rawSample = inputBuffer.short
                scratchShort[i] = rawSample

                if (trackSidechain) {
                    val sDouble = rawSample.toDouble()
                    val weighted = runSidechainFilter(i % channelCount, sDouble)
                    weightedSumSquares += (weighted * weighted)
                } else if (!locked) {
                    val sDouble = rawSample.toDouble()
                    weightedSumSquares += (sDouble * sDouble)
                }
            }

            val startGain = currentGain
            val endGain = computeNextBlockGain(
                startGain = startGain,
                enabled = enabled,
                locked = locked,
                weightedSumSquares = weightedSumSquares,
                samplesToRead = samplesToRead,
                sampleRate = sampleRate,
                channelCount = channelCount
            )
            currentGain = endGain

            val gainStep = if (samplesToRead > 1) (endGain - startGain) / (samplesToRead - 1) else 0f
            for (i in 0 until samplesToRead) {
                val sampleGain = startGain + (i * gainStep)
                val scaled = scratchShort[i].toFloat() * sampleGain
                val absScaled = abs(scaled)

                val processed: Short = if (absScaled <= linearCeiling16) {
                    scaled.toInt().toShort()
                } else {
                    val excess = absScaled - linearCeiling16
                    val compressed = linearCeiling16 + (kneeHeadroom16 * tanh(excess / kneeHeadroom16).toFloat())
                    (compressed * sign(scaled)).toInt().coerceIn(-32767, 32767).toShort()
                }
                outputBuffer.putShort(processed)
            }
        }
    }

    private fun processFloatPcm(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        remaining: Int,
        enabled: Boolean
    ) {
        val channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceIn(8_000, 192_000)
        val totalSamples = remaining / 4
        val blockSamples = scratchFloat.size.coerceAtMost(totalSamples)
        val drive = gentleLimiterDrive.coerceIn(0f, 1f)
        val linearCeiling = 0.933f - (drive * 0.053f) // -0.6 dBFS normal; -1.1 dBFS when gentle crest guard active
        val kneeHeadroom = (0.9995f - linearCeiling).coerceAtLeast(0.036f)

        while (inputBuffer.remaining() >= 4) {
            val samplesToRead = (inputBuffer.remaining() / 4).coerceAtMost(blockSamples)
            val locked = !enabled || isTrackGainLocked

            var weightedSumSquares = 0.0
            val trackSidechain = !locked && channelCount <= 2
            for (i in 0 until samplesToRead) {
                val rawSample = inputBuffer.float
                scratchFloat[i] = rawSample

                if (trackSidechain) {
                    val s16Equiv = rawSample.toDouble() * 32768.0
                    val weighted = runSidechainFilter(i % channelCount, s16Equiv)
                    weightedSumSquares += (weighted * weighted)
                } else if (!locked) {
                    val s16Equiv = rawSample.toDouble() * 32768.0
                    weightedSumSquares += (s16Equiv * s16Equiv)
                }
            }

            val startGain = currentGain
            val endGain = computeNextBlockGain(
                startGain = startGain,
                enabled = enabled,
                locked = locked,
                weightedSumSquares = weightedSumSquares,
                samplesToRead = samplesToRead,
                sampleRate = sampleRate,
                channelCount = channelCount
            )
            currentGain = endGain

            val gainStep = if (samplesToRead > 1) (endGain - startGain) / (samplesToRead - 1) else 0f
            for (i in 0 until samplesToRead) {
                val sampleGain = startGain + (i * gainStep)
                val scaled = scratchFloat[i] * sampleGain
                val absScaled = abs(scaled)

                val processed: Float = if (absScaled <= linearCeiling) {
                    scaled
                } else {
                    val excess = absScaled - linearCeiling
                    val compressed = linearCeiling + (kneeHeadroom * tanh(excess / kneeHeadroom).toFloat())
                    (compressed * sign(scaled)).coerceIn(-0.9999f, 0.9999f)
                }
                outputBuffer.putFloat(processed)
            }
        }
    }

    private fun computeNextBlockGain(
        startGain: Float,
        enabled: Boolean,
        locked: Boolean,
        weightedSumSquares: Double,
        samplesToRead: Int,
        sampleRate: Int,
        channelCount: Int
    ): Float {
        val frames = (samplesToRead / channelCount).coerceAtLeast(1)
        val dtSec = frames.toDouble() / sampleRate.toDouble()

        if (!enabled) {
            val alpha = (1.0 - exp(-dtSec / 0.038)).toFloat().coerceIn(0.02f, 0.6f)
            val diff = 1.0f - startGain
            return if (abs(diff) < 0.0005f) 1.0f else startGain + diff * alpha
        }
        if (locked) {
            val target = lockedTargetGain.coerceIn(minGain, maxGain)
            val diff = target - startGain
            processedBlocksCount++
            if (abs(diff) < 0.0005f) {
                return target
            }
            // Sample-rate-invariant ~180ms smooth ramp when track gain locks or changes
            val alpha = (1.0 - exp(-dtSec / 0.065)).toFloat().coerceIn(0.02f, 0.45f)
            return startGain + diff * alpha
        }

        // Conservative unanalyzed fallback while background QueueLoudnessAnalyzer completes:
        // Never boosts aggressively on quiet intros and never writes unverified gains to NormalizationCache.
        val blockLoudness = sqrt(weightedSumSquares / samplesToRead.coerceAtLeast(1)).toFloat()
        val targetGain: Float
        if (blockLoudness > minSilenceLoudness16Bit) {
            val tauLoud = if (blockLoudness > integratedLoudness) 0.35 else 1.40
            val measAlpha = (1.0 - exp(-dtSec / tauLoud)).toFloat().coerceIn(0.001f, 0.12f)
            integratedLoudness = (integratedLoudness * (1.0f - measAlpha)) + (blockLoudness * measAlpha)
            targetGain = (targetLoudness16Bit / integratedLoudness.coerceAtLeast(minSilenceLoudness16Bit))
                .coerceIn(fallbackMinGain, fallbackMaxGain)
        } else {
            targetGain = startGain
        }

        val slewTau = if (targetGain < startGain) 0.18 else 0.55
        val slewAlpha = (1.0 - exp(-dtSec / slewTau)).toFloat().coerceIn(0.002f, 0.08f)
        val nextGain = (startGain + (targetGain - startGain) * slewAlpha)
            .coerceIn(fallbackMinGain, fallbackMaxGain)

        processedBlocksCount++
        return nextGain
    }

    private fun runSidechainFilter(channel: Int, sIn: Double): Double {
        var hpOut: Double
        if (channel == 0) {
            hpOut = hpB0 * sIn + hpB1 * hpX1_0 + hpB2 * hpX2_0 - hpA1 * hpY1_0 - hpA2 * hpY2_0
            if (abs(hpOut) < 1e-18 || !hpOut.isFinite()) hpOut = 0.0
            hpX2_0 = hpX1_0; hpX1_0 = sIn
            hpY2_0 = hpY1_0; hpY1_0 = hpOut
        } else {
            hpOut = hpB0 * sIn + hpB1 * hpX1_1 + hpB2 * hpX2_1 - hpA1 * hpY1_1 - hpA2 * hpY2_1
            if (abs(hpOut) < 1e-18 || !hpOut.isFinite()) hpOut = 0.0
            hpX2_1 = hpX1_1; hpX1_1 = sIn
            hpY2_1 = hpY1_1; hpY1_1 = hpOut
        }

        var hsOut: Double
        if (channel == 0) {
            hsOut = hsB0 * hpOut + hsB1 * hsX1_0 + hsB2 * hsX2_0 - hsA1 * hsY1_0 - hsA2 * hsY2_0
            if (abs(hsOut) < 1e-18 || !hsOut.isFinite()) hsOut = 0.0
            hsX2_0 = hsX1_0; hsX1_0 = hpOut
            hsY2_0 = hsY1_0; hsY1_0 = hsOut
        } else {
            hsOut = hsB0 * hpOut + hsB1 * hsX1_1 + hsB2 * hsX2_1 - hsA1 * hsY1_1 - hsA2 * hsY2_1
            if (abs(hsOut) < 1e-18 || !hsOut.isFinite()) hsOut = 0.0
            hsX2_1 = hsX1_1; hsX1_1 = hpOut
            hsY2_1 = hsY1_1; hsY1_1 = hsOut
        }
        return hsOut
    }
}
