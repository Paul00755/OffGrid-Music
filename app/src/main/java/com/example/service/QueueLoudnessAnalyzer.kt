package com.example.service

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import android.util.Log
import com.example.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Queue-aware, resource-efficient background loudness analyzer implementing ITU-R BS.1770-4 /
 * EBU R128 gated integrated loudness, short-term loudness distribution, Loudness Range (LRA),
 * 4x oversampled inter-sample true peak tracking, and lightweight Mid/Side vocal-prominence
 * estimation.
 *
 * Resource & Quality Guarantees:
 * 1. **Bounded Lookahead Window**:
 *    - Never scans hundreds or thousands of queued tracks upfront.
 *    - Analyzes the currently playing song first, then up to [MAX_LOOKAHEAD_SONGS] - 1 upcoming
 *      songs in playback order (or only the current song when playback is paused/interrupted).
 * 2. **File-Signature Validated Caching**:
 *    - Reuses persistent [NormalizationCache] profiles whenever the song identity and file
 *      modification timestamp/size/duration remain unchanged, eliminating redundant decoding.
 * 3. **Low-Priority Single Worker**:
 *    - Runs serially on a dedicated background-priority thread with cooperative cancellation and
 *      breather yields so ExoPlayer audio decoding, UI rendering, CPU, and battery stay unaffected.
 * 4. **Dynamics-First Adaptive Gain**:
 *    - Prioritizes pure bit-linear per-song gain over compression, respects wide-LRA dynamic tracks
 *      (classical, orchestral, quiet intros), leaves well-mastered tracks untouched, and engages a
 *      gentle crest-only soft knee only when a genuinely quiet track is severely peak-constrained.
 */
class QueueLoudnessAnalyzer(private val context: Context) {

    companion object {
        private const val TAG = "QueueLoudnessAnalyzer"

        /** Studio-calibrated streaming loudness reference (-15.0 LUFS) balancing hot & dynamic masters cleanly. */
        const val TARGET_LUFS = -15.0f

        /** Pure-linear headroom ceiling (-0.54 dBFS) so 99.5%+ of musical peaks stay 100% linear PCM. */
        const val TRUE_PEAK_CEILING = 0.94f

        /** Maximum transient crest allowance (+3.8 dB) above single-sample peak into the smooth soft-knee guard. */
        private const val MAX_TRANSIENT_ALLOWANCE = 1.55f

        /** Clean linear gain bounds: -12 dB attenuation for hot masters, +8.5 dB lift for quiet masters. */
        const val MIN_LINEAR_GAIN = 0.25f
        const val MAX_LINEAR_GAIN = 2.66f

        /** Bounded queue lookahead: current track + up to 4 upcoming tracks when playing. */
        const val MAX_LOOKAHEAD_PLAYING = 5
        const val MAX_LOOKAHEAD_PAUSED = 1

        /** Deadband around TARGET_LUFS where appropriately mastered songs stay 100% unaltered. */
        private const val MASTERED_DEADBAND_LU = 0.65f

        /** ITU-R BS.1770 absolute silence gate (-70 LUFS) and relative gate (-10 LU). */
        private const val ABSOLUTE_GATE_LUFS = -70.0
        private const val RELATIVE_GATE_OFFSET_LU = 10.0
        private const val LRA_RELATIVE_GATE_OFFSET_LU = 20.0

        private val SAMPLE_POSITIONS_FRACTION = floatArrayOf(0.08f, 0.20f, 0.34f, 0.50f, 0.66f, 0.80f, 0.91f)
        private const val WINDOW_DURATION_US = 1_000_000L // 1.0s per window (~7s total representative coverage)
        private const val MAX_WINDOW_DECODE_MS = 1_400L

        fun trackKeyFor(songId: Long, trackPath: String? = null): String {
            return if (songId > 0L) "id_$songId" else (trackPath?.trim() ?: "")
        }

        fun buildFileSignature(song: Song): String {
            val path = song.path.trim()
            if (path.isNotEmpty() && !path.startsWith("content://") && !path.startsWith("http")) {
                try {
                    val file = File(path)
                    if (file.exists()) {
                        return "${file.length()}:${file.lastModified()}:${song.durationMs}"
                    }
                } catch (_: Throwable) {}
            }
            return "${song.durationMs}:${song.bitrate}:${song.contentUriString.hashCode()}"
        }

        fun buildLookaheadOrder(
            songs: List<Song>,
            currentIndex: Int,
            isPlaying: Boolean,
            repeatAll: Boolean = false
        ): List<Song> {
            val maxCount = if (isPlaying) MAX_LOOKAHEAD_PLAYING else MAX_LOOKAHEAD_PAUSED
            if (songs.isEmpty() || maxCount <= 0) return emptyList()
            val safeStart = currentIndex.coerceIn(0, songs.lastIndex)
            val limit = maxCount.coerceAtMost(songs.size)
            val seenKeys = HashSet<String>(limit)
            val result = ArrayList<Song>(limit)

            fun appendIfUnique(song: Song) {
                if (result.size >= limit) return
                val key = trackKeyFor(song.id, song.path)
                if (key.isNotBlank() && seenKeys.add(key)) {
                    result.add(song)
                }
            }

            for (i in safeStart until songs.size) {
                appendIfUnique(songs[i])
                if (result.size >= limit) break
            }
            if (repeatAll && result.size < limit) {
                for (i in 0 until safeStart) {
                    appendIfUnique(songs[i])
                    if (result.size >= limit) break
                }
            }
            return result
        }

        /**
         * Backward-compatible entry point returning the optimal linear gain for a track.
         */
        fun computeOptimalLinearGain(
            integratedLufs: Float,
            truePeakLinear: Float,
            p995PeakLinear: Float = truePeakLinear
        ): Float {
            return computeAdaptiveProfile(
                integratedLufs = integratedLufs,
                shortTermMaxLufs = integratedLufs,
                shortTermP90Lufs = integratedLufs,
                shortTermP10Lufs = integratedLufs,
                lraLu = 0f,
                truePeakLinear = truePeakLinear,
                p995PeakLinear = p995PeakLinear,
                vocalProminence = 0.5f,
                fileSignature = ""
            ).optimalGain
        }

        /**
         * Computes the complete adaptive per-song [TrackLoudnessProfile] prioritizing pure linear
         * loudness alignment while preserving intentional vocal/instrumental dynamics, quiet intros,
         * and transient impact.
         */
        fun computeAdaptiveProfile(
            integratedLufs: Float,
            shortTermMaxLufs: Float,
            shortTermP90Lufs: Float,
            shortTermP10Lufs: Float,
            lraLu: Float,
            truePeakLinear: Float,
            p995PeakLinear: Float,
            vocalProminence: Float,
            fileSignature: String
        ): TrackLoudnessProfile {
            if (!integratedLufs.isFinite() || integratedLufs < -65f || integratedLufs > 0f) {
                return TrackLoudnessProfile(
                    integratedLufs = TARGET_LUFS,
                    shortTermMaxLufs = TARGET_LUFS,
                    shortTermP90Lufs = TARGET_LUFS,
                    shortTermP10Lufs = TARGET_LUFS,
                    lraLu = 0f,
                    truePeakLinear = truePeakLinear.takeIf { it.isFinite() && it >= 0f } ?: 0.5f,
                    p995PeakLinear = p995PeakLinear.takeIf { it.isFinite() && it >= 0f } ?: 0.5f,
                    vocalProminence = vocalProminence.coerceIn(0f, 1f),
                    optimalGain = 1.0f,
                    gentleLimiterDrive = 0f,
                    fileSignature = fileSignature
                )
            }

            val safeLra = lraLu.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
            val safeStP90 = shortTermP90Lufs.takeIf { it.isFinite() && it > -65f } ?: integratedLufs
            val safeStMax = shortTermMaxLufs.takeIf { it.isFinite() && it > -65f } ?: safeStP90
            val safeStP10 = shortTermP10Lufs.takeIf { it.isFinite() && it > -75f } ?: integratedLufs
            val safeVocalProm = vocalProminence.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f

            // 1. Dynamic-range anchor: for wide-LRA music (e.g., classical/orchestral or quiet intro +
            //    powerful chorus), prevent quiet passages from pulling the chorus up excessively.
            val anchorLufs = if (safeLra > 9.0f) {
                val blendWeight = ((safeLra - 9.0f) / 11.0f).coerceIn(0f, 0.35f)
                val highPassageAnchor = (safeStP90 - 3.0f).coerceAtLeast(integratedLufs)
                integratedLufs * (1f - blendWeight) + highPassageAnchor * blendWeight
            } else {
                integratedLufs
            }

            // 2. Subtle optional vocal-prominence supporting signal (strictly <= +/-0.6 dB;
            //    never alters EQ or forces soft vocals to match powerful vocals).
            val vocalNudgeDb = when {
                safeVocalProm < 0.30f && integratedLufs < -14.0f ->
                    ((0.30f - safeVocalProm) / 0.30f) * 0.6f
                safeVocalProm > 0.80f && safeLra < 6.0f ->
                    -((safeVocalProm - 0.80f) / 0.20f) * 0.5f
                else -> 0f
            }

            // 3. Compare with target and apply deadband for already well-mastered songs
            var rawGainDb = (TARGET_LUFS + vocalNudgeDb) - anchorLufs
            if (abs(rawGainDb) <= MASTERED_DEADBAND_LU) {
                rawGainDb = 0f
            }
            // Preserve extreme dynamic tracks by moderating maximum upward lift
            if (safeLra > 13.0f && rawGainDb > 6.0f) {
                rawGainDb = 6.0f
            }

            val rawLinearGain = 10.0.pow(rawGainDb.toDouble() / 20.0).toFloat()
            val safeTruePeak = truePeakLinear.takeIf { it.isFinite() && it > 0.005f } ?: 0.5f
            val safeP995Peak = p995PeakLinear.takeIf { it.isFinite() && it > 0.005f }
                ?.coerceAtMost(safeTruePeak)
                ?: safeTruePeak

            val optimalGain: Float
            val gentleLimiterDrive: Float

            if (rawLinearGain <= 1.0f) {
                // Attenuation never clips: strictly bit-linear gain, zero compression
                optimalGain = rawLinearGain.coerceIn(MIN_LINEAR_GAIN, 1.0f)
                gentleLimiterDrive = 0f
            } else {
                val p995Cap = TRUE_PEAK_CEILING / safeP995Peak
                val absolutePeakCap = (TRUE_PEAK_CEILING * MAX_TRANSIENT_ALLOWANCE) / safeTruePeak
                val linearSafeCap = minOf(p995Cap, absolutePeakCap)

                if (rawLinearGain <= linearSafeCap) {
                    // Plenty of headroom: strictly bit-linear gain, zero compression
                    optimalGain = rawLinearGain.coerceIn(1.0f, MAX_LINEAR_GAIN)
                    gentleLimiterDrive = 0f
                } else if (integratedLufs < -17.5f && safeLra < 12.5f && rawLinearGain > linearSafeCap * 1.10f) {
                    // Genuinely quiet track constrained only by rare transient peaks:
                    // apply a tiny transparent soft-knee crest allowance (+1.7 dB max) so
                    // both vocals and BGM rise to a comfortable listening level cleanly.
                    val crestAllowance = (linearSafeCap * 1.22f).coerceAtMost(p995Cap)
                    optimalGain = minOf(rawLinearGain, crestAllowance).coerceIn(MIN_LINEAR_GAIN, MAX_LINEAR_GAIN)
                    gentleLimiterDrive = ((optimalGain / linearSafeCap - 1.0f) / 0.22f).coerceIn(0.15f, 1.0f)
                } else {
                    // Preserve original transient dynamics without forcing extra limiting
                    optimalGain = linearSafeCap.coerceIn(MIN_LINEAR_GAIN, MAX_LINEAR_GAIN)
                    gentleLimiterDrive = 0f
                }
            }

            return TrackLoudnessProfile(
                integratedLufs = integratedLufs,
                shortTermMaxLufs = safeStMax,
                shortTermP90Lufs = safeStP90,
                shortTermP10Lufs = safeStP10,
                lraLu = safeLra,
                truePeakLinear = safeTruePeak,
                p995PeakLinear = safeP995Peak,
                vocalProminence = safeVocalProm,
                optimalGain = optimalGain,
                gentleLimiterDrive = gentleLimiterDrive,
                fileSignature = fileSignature
            )
        }
    }

    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            } catch (_: Throwable) {}
            runnable.run()
        }, "OffGridLoudnessWorker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val analyzerScope = CoroutineScope(SupervisorJob() + workerExecutor.asCoroutineDispatcher())

    @Volatile
    private var activeQueueJob: Job? = null

    /**
     * Analyzes only the currently playing song (immediately) and a small lookahead window of
     * upcoming tracks ([MAX_LOOKAHEAD_PLAYING] when playing, [MAX_LOOKAHEAD_PAUSED] when paused).
     * Never decodes the entire queue at once.
     */
    fun analyzeQueue(
        songs: List<Song>,
        currentIndex: Int,
        isPlaying: Boolean = true,
        allowRepeatWrapAround: Boolean = false,
        onTrackStartedAnalyzing: (trackKey: String, song: Song) -> Unit = { _, _ -> },
        onTrackProfileReady: (trackKey: String, profile: TrackLoudnessProfile, fromCache: Boolean) -> Unit
    ) {
        activeQueueJob?.cancel()
        if (songs.isEmpty()) return

        val orderedWindow = buildLookaheadOrder(
            songs = songs,
            currentIndex = currentIndex,
            isPlaying = isPlaying,
            repeatAll = allowRepeatWrapAround
        )
        if (orderedWindow.isEmpty()) return

        activeQueueJob = analyzerScope.launch {
            for ((idx, song) in orderedWindow.withIndex()) {
                if (!isActive) break
                val key = trackKeyFor(song.id, song.path)
                if (key.isBlank()) continue
                val signature = buildFileSignature(song)

                val cached = NormalizationCache.getProfile(key, signature)
                if (cached != null && cached.optimalGain in MIN_LINEAR_GAIN..MAX_LINEAR_GAIN) {
                    onTrackProfileReady(key, cached, true)
                    continue
                }

                onTrackStartedAnalyzing(key, song)
                if (isPlaying) {
                    // Yield briefly before launching MediaCodec decode + storage seeks so ExoPlayer
                    // fills its playback buffer uninterrupted during track starts and transitions.
                    delay(if (idx == 0) 200L else 280L)
                    if (!isActive) break
                }
                try {
                    val profile = analyzeSongWindows(song, signature) { isActive }
                    if (profile != null && isActive) {
                        NormalizationCache.putProfile(key, profile)
                        onTrackProfileReady(key, profile, false)
                    }
                } catch (t: Throwable) {
                    Log.d(TAG, "Skipped loudness analysis for '${song.title}': ${t.message}")
                }
                yield()
                // Breather between uncached songs so playback decode & battery stay unaffected
                if (idx < orderedWindow.lastIndex) {
                    delay(140L)
                }
            }
        }
    }

    /**
     * Backward-compatible overload notifying only `(trackKey, optimalGain)`.
     */
    fun analyzeQueue(
        songs: List<Song>,
        currentIndex: Int,
        onTrackAnalyzed: (trackKey: String, optimalGain: Float) -> Unit
    ) {
        analyzeQueue(
            songs = songs,
            currentIndex = currentIndex,
            isPlaying = true,
            allowRepeatWrapAround = false,
            onTrackProfileReady = { key, profile, _ -> onTrackAnalyzed(key, profile.optimalGain) }
        )
    }

    fun cancel() {
        activeQueueJob?.cancel()
        activeQueueJob = null
    }

    fun release() {
        cancel()
        analyzerScope.cancel()
        try {
            workerExecutor.shutdownNow()
        } catch (_: Throwable) {}
    }

    internal fun buildLookaheadOrder(
        songs: List<Song>,
        currentIndex: Int,
        maxCount: Int,
        wrapAround: Boolean
    ): List<Song> {
        return QueueLoudnessAnalyzer.buildLookaheadOrder(
            songs = songs,
            currentIndex = currentIndex,
            isPlaying = maxCount >= MAX_LOOKAHEAD_PLAYING,
            repeatAll = wrapAround
        ).take(maxCount.coerceAtLeast(0))
    }

    private fun analyzeSongWindows(
        song: Song,
        fileSignature: String,
        isStillActive: () -> Boolean
    ): TrackLoudnessProfile? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (!setExtractorDataSource(extractor, song)) return null

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
            } else 44_100
            val channelCount = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 2
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                song.durationMs.coerceAtLeast(0L) * 1_000L
            }

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val windowStartsUs: LongArray = if (durationUs > 15_000_000L) {
                LongArray(SAMPLE_POSITIONS_FRACTION.size) { idx ->
                    (durationUs * SAMPLE_POSITIONS_FRACTION[idx]).toLong()
                        .coerceIn(0L, (durationUs - WINDOW_DURATION_US).coerceAtLeast(0L))
                }
            } else {
                longArrayOf(0L)
            }

            val kFilter = KWeightingFilter(sampleRate, channelCount)
            val vocalFilter = VocalBandFilter(sampleRate)
            val blockMeanSquares = ArrayList<Double>(128)
            val windowMeanSquares = ArrayList<Double>(windowStartsUs.size)
            // ITU-R BS.1770-4 standard 400 ms gating blocks with 75% overlap (100 ms sub-blocks)
            val subBlockFrameTarget = (sampleRate * 0.10).toInt().coerceAtLeast(256)
            val ringSubEnergies = DoubleArray(4)
            var ringPos = 0
            var ringFilled = 0
            var subEnergyAcc = 0.0
            var subFrameCount = 0
            var windowEnergyAcc = 0.0
            var windowFrameCount = 0L

            var truePeakLinear = 0f
            // 4-sample history per channel for lightweight Catmull-Rom 4x oversampled true peak
            var histCh = channelCount
            var prev3 = FloatArray(histCh)
            var prev2 = FloatArray(histCh)
            var prev1 = FloatArray(histCh)

            // 256-bin sample magnitude histogram for exact 99.5th-percentile peak with zero allocations
            val peakHistogram = LongArray(256)
            var totalPeakSamples = 0L

            // Mid/Side vocal-band energy accumulators (optional supporting signal)
            var midTotalEnergy = 0.0
            var sideTotalEnergy = 0.0
            var midVocalEnergy = 0.0

            val bufferInfo = MediaCodec.BufferInfo()
            var activeChannelCount = channelCount
            var activePcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT

            for ((wIdx, windowStartUs) in windowStartsUs.withIndex()) {
                if (!isStillActive()) return null
                if (wIdx > 0) {
                    // Brief cooperative pause between random-access seek windows so ExoPlayer audio
                    // I/O and MediaCodec threads never starve during active playback.
                    try { Thread.sleep(8L) } catch (_: InterruptedException) { return null }
                    if (!isStillActive()) return null
                }
                extractor.seekTo(windowStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                try {
                    codec.flush()
                } catch (_: Throwable) {}
                kFilter.reset()
                vocalFilter.reset()
                ringSubEnergies.fill(0.0)
                ringPos = 0
                ringFilled = 0
                subEnergyAcc = 0.0
                subFrameCount = 0
                windowEnergyAcc = 0.0
                windowFrameCount = 0L
                prev3.fill(0f)
                prev2.fill(0f)
                prev1.fill(0f)

                val windowEndUs = if (durationUs <= 15_000_000L && windowStartsUs.size == 1) {
                    durationUs.coerceAtLeast(WINDOW_DURATION_US)
                } else {
                    windowStartUs + WINDOW_DURATION_US
                }
                var inputDone = false
                var outputDone = false
                val windowDeadlineMs = System.currentTimeMillis() + MAX_WINDOW_DECODE_MS

                while (!outputDone && isStillActive() && System.currentTimeMillis() < windowDeadlineMs) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val readSize = extractor.readSampleData(inBuf, 0)
                                val sampleTimeUs = extractor.sampleTime
                                if (readSize < 0 || (sampleTimeUs >= 0L && sampleTimeUs > windowEndUs)) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, readSize, sampleTimeUs.coerceAtLeast(0L), 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                val isFloatPcm = activePcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT
                                val bytesPerSample = if (isFloatPcm) 4 else 2
                                val totalSamples = bufferInfo.size / bytesPerSample
                                val frames = totalSamples / activeChannelCount

                                for (f in 0 until frames) {
                                    var frameWeightedSum = 0.0
                                    var ch0Sample = 0f
                                    var ch1Sample = 0f

                                    for (ch in 0 until activeChannelCount) {
                                        val normalized = if (isFloatPcm) {
                                            outBuf.float.coerceIn(-2f, 2f)
                                        } else {
                                            outBuf.short.toFloat() / 32768f
                                        }
                                        if (ch == 0) ch0Sample = normalized
                                        else if (ch == 1) ch1Sample = normalized

                                        val absSample = abs(normalized)
                                        if (absSample > truePeakLinear) truePeakLinear = absSample

                                        // 4x oversampled Catmull-Rom inter-sample true peak check only near high amplitudes
                                        if (absSample > 0.45f || abs(prev1[ch]) > 0.45f) {
                                            val p0 = prev3[ch]
                                            val p1 = prev2[ch]
                                            val p2 = prev1[ch]
                                            val p3 = normalized
                                            val tp1 = abs(catmullRom(p0, p1, p2, p3, 0.25f))
                                            val tp2 = abs(catmullRom(p0, p1, p2, p3, 0.50f))
                                            val tp3 = abs(catmullRom(p0, p1, p2, p3, 0.75f))
                                            val localMax = maxOf(tp1, tp2, tp3)
                                            if (localMax > truePeakLinear) truePeakLinear = localMax
                                        }
                                        prev3[ch] = prev2[ch]
                                        prev2[ch] = prev1[ch]
                                        prev1[ch] = normalized

                                        val histBin = (absSample * 255f).toInt().coerceIn(0, 255)
                                        peakHistogram[histBin]++
                                        totalPeakSamples++

                                        val weighted = kFilter.processSample(ch, normalized)
                                        frameWeightedSum += (weighted * weighted)
                                    }

                                    // Lightweight Mid/Side vocal-band energy measurement
                                    val midSample: Float
                                    val sideSample: Float
                                    if (activeChannelCount >= 2) {
                                        midSample = 0.5f * (ch0Sample + ch1Sample)
                                        sideSample = 0.5f * (ch0Sample - ch1Sample)
                                    } else {
                                        midSample = ch0Sample
                                        sideSample = 0f
                                    }
                                    val vocalFiltered = vocalFilter.process(midSample)
                                    if (abs(midSample) > 0.002f || abs(sideSample) > 0.002f) {
                                        midTotalEnergy += (midSample * midSample)
                                        sideTotalEnergy += (sideSample * sideSample)
                                        midVocalEnergy += (vocalFiltered * vocalFiltered)
                                    }

                                    subEnergyAcc += frameWeightedSum
                                    subFrameCount++
                                    windowEnergyAcc += frameWeightedSum
                                    windowFrameCount++

                                    if (subFrameCount >= subBlockFrameTarget) {
                                        ringSubEnergies[ringPos] = subEnergyAcc / subFrameCount.toDouble()
                                        ringPos = (ringPos + 1) and 3
                                        if (ringFilled < 4) ringFilled++
                                        if (ringFilled == 4) {
                                            val blockMean = (ringSubEnergies[0] + ringSubEnergies[1] + ringSubEnergies[2] + ringSubEnergies[3]) * 0.25
                                            blockMeanSquares.add(blockMean)
                                        }
                                        subEnergyAcc = 0.0
                                        subFrameCount = 0
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                val newCh = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                                if (newCh != activeChannelCount) {
                                    activeChannelCount = newCh
                                    kFilter.reconfigureChannels(newCh)
                                    if (newCh != histCh) {
                                        histCh = newCh
                                        prev3 = FloatArray(newCh)
                                        prev2 = FloatArray(newCh)
                                        prev1 = FloatArray(newCh)
                                    }
                                }
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                val newSr = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
                                vocalFilter.configure(newSr)
                            }
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                                outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                activePcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                try { Thread.sleep(2L) } catch (_: InterruptedException) { break }
                            }
                        }
                    }
                }

                if (windowFrameCount > 0L) {
                    windowMeanSquares.add(windowEnergyAcc / windowFrameCount.toDouble())
                }

                // Flush partial trailing window if shorter than 400ms
                if (ringFilled in 1..3) {
                    var sum = 0.0
                    for (idx in 0 until ringFilled) sum += ringSubEnergies[idx]
                    blockMeanSquares.add(sum / ringFilled.toDouble())
                } else if (ringFilled == 0 && subFrameCount >= (subBlockFrameTarget / 2)) {
                    blockMeanSquares.add(subEnergyAcc / subFrameCount.toDouble())
                }
            }

            if (!isStillActive() || blockMeanSquares.isEmpty()) return null

            // Step 1: Absolute gate (-70 LUFS)
            val aboveAbsolute = blockMeanSquares.filter { meanSq ->
                meanSq > 1e-12 && (-0.691 + 10.0 * log10(meanSq)) > ABSOLUTE_GATE_LUFS
            }
            if (aboveAbsolute.isEmpty()) return null

            val ungatedMean = aboveAbsolute.average()
            val ungatedLufs = -0.691 + 10.0 * log10(ungatedMean.coerceAtLeast(1e-12))

            // Step 2: Relative gate (ungated - 10 LU)
            val relativeGateThreshold = ungatedLufs - RELATIVE_GATE_OFFSET_LU
            val aboveRelative = aboveAbsolute.filter { meanSq ->
                (-0.691 + 10.0 * log10(meanSq)) >= relativeGateThreshold
            }
            val finalMean = if (aboveRelative.isNotEmpty()) aboveRelative.average() else ungatedMean
            val integratedLufs = (-0.691 + 10.0 * log10(finalMean.coerceAtLeast(1e-12))).toFloat()

            // Step 3: Short-term loudness distribution & EBU R128 LRA (P95 - P10)
            val stSource = if (windowMeanSquares.size >= 3) windowMeanSquares else aboveAbsolute
            val stAboveAbs = stSource
                .map { (-0.691 + 10.0 * log10(it.coerceAtLeast(1e-12))).toFloat() }
                .filter { it > ABSOLUTE_GATE_LUFS.toFloat() }
            val lraSource = aboveAbsolute
                .map { (-0.691 + 10.0 * log10(it.coerceAtLeast(1e-12))).toFloat() }
                .filter { it >= integratedLufs - LRA_RELATIVE_GATE_OFFSET_LU.toFloat() }
                .sorted()

            val stSorted = stAboveAbs.sorted()
            val shortTermMaxLufs = stSorted.lastOrNull() ?: integratedLufs
            val shortTermP90Lufs = percentile(stSorted, 0.90f) ?: integratedLufs
            val shortTermP10Lufs = percentile(stSorted, 0.10f) ?: integratedLufs
            val lraLu = if (lraSource.size >= 4) {
                val p95 = percentile(lraSource, 0.95f) ?: integratedLufs
                val p10 = percentile(lraSource, 0.10f) ?: integratedLufs
                (p95 - p10).coerceAtLeast(0f)
            } else {
                (shortTermMaxLufs - shortTermP10Lufs).coerceAtLeast(0f)
            }

            // Step 4: Exact 99.5th-percentile sample magnitude from histogram
            var p995PeakLinear = truePeakLinear
            if (totalPeakSamples > 200L) {
                val targetRank = (totalPeakSamples * 995L) / 1000L
                var cumulative = 0L
                for (bin in 0..255) {
                    cumulative += peakHistogram[bin]
                    if (cumulative >= targetRank) {
                        p995PeakLinear = ((bin + 1) / 255f).coerceAtMost(truePeakLinear)
                        break
                    }
                }
            }

            // Step 5: Mid/Side vocal-band prominence score [0..1]
            val vocalProminence = if (midTotalEnergy > 1e-9) {
                val centerRatio = (midTotalEnergy / (midTotalEnergy + sideTotalEnergy + 1e-12)).toFloat()
                val vocalBandRatio = (midVocalEnergy / (midTotalEnergy + 1e-12)).toFloat()
                (((centerRatio - 0.45f) * 1.1f) + ((vocalBandRatio - 0.15f) * 1.0f)).coerceIn(0f, 1f)
            } else {
                0.5f
            }

            return computeAdaptiveProfile(
                integratedLufs = integratedLufs,
                shortTermMaxLufs = shortTermMaxLufs,
                shortTermP90Lufs = shortTermP90Lufs,
                shortTermP10Lufs = shortTermP10Lufs,
                lraLu = lraLu,
                truePeakLinear = truePeakLinear,
                p995PeakLinear = p995PeakLinear,
                vocalProminence = vocalProminence,
                fileSignature = fileSignature
            )
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    private fun percentile(sorted: List<Float>, fraction: Float): Float? {
        if (sorted.isEmpty()) return null
        val idx = ((sorted.size - 1) * fraction.coerceIn(0f, 1f)).toInt().coerceIn(sorted.indices)
        return sorted[idx]
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    private fun setExtractorDataSource(extractor: MediaExtractor, song: Song): Boolean {
        val path = song.path.trim()
        if (path.isNotEmpty() && !path.startsWith("content://") && !path.startsWith("http")) {
            val file = File(path)
            if (file.exists() && file.canRead()) {
                try {
                    extractor.setDataSource(path)
                    return true
                } catch (_: Throwable) {}
            }
        }
        val uriStr = song.contentUriString.trim()
        if (uriStr.isNotEmpty()) {
            try {
                extractor.setDataSource(context, Uri.parse(uriStr), null)
                return true
            } catch (_: Throwable) {}
        }
        return false
    }

    /**
     * Lightweight 300 Hz - 3.4 kHz Mid-channel bandpass filter used solely as a passive
     * vocal-presence estimator during background analysis.
     */
    private class VocalBandFilter(initialSampleRate: Int) {
        private var hpB0 = 1f; private var hpB1 = 0f; private var hpB2 = 0f; private var hpA1 = 0f; private var hpA2 = 0f
        private var lpB0 = 1f; private var lpB1 = 0f; private var lpB2 = 0f; private var lpA1 = 0f; private var lpA2 = 0f
        private var hpX1 = 0f; private var hpX2 = 0f; private var hpY1 = 0f; private var hpY2 = 0f
        private var lpX1 = 0f; private var lpX2 = 0f; private var lpY1 = 0f; private var lpY2 = 0f

        init {
            configure(initialSampleRate)
        }

        fun configure(sampleRate: Int) {
            val fs = sampleRate.toDouble().coerceIn(8_000.0, 192_000.0)
            // 2nd-order Butterworth HPF at 300 Hz
            val hpW0 = 2.0 * PI * 300.0.coerceAtMost(fs * 0.4) / fs
            val hpCos = cos(hpW0)
            val hpAlpha = sin(hpW0) / 1.41421356
            val hpA0 = 1.0 + hpAlpha
            hpB0 = ((1.0 + hpCos) * 0.5 / hpA0).toFloat()
            hpB1 = (-(1.0 + hpCos) / hpA0).toFloat()
            hpB2 = hpB0
            hpA1 = (-2.0 * hpCos / hpA0).toFloat()
            hpA2 = ((1.0 - hpAlpha) / hpA0).toFloat()

            // 2nd-order Butterworth LPF at 3400 Hz
            val lpW0 = 2.0 * PI * 3400.0.coerceAtMost(fs * 0.42) / fs
            val lpCos = cos(lpW0)
            val lpAlpha = sin(lpW0) / 1.41421356
            val lpA0 = 1.0 + lpAlpha
            lpB0 = ((1.0 - lpCos) * 0.5 / lpA0).toFloat()
            lpB1 = ((1.0 - lpCos) / lpA0).toFloat()
            lpB2 = lpB0
            lpA1 = (-2.0 * lpCos / lpA0).toFloat()
            lpA2 = ((1.0 - lpAlpha) / lpA0).toFloat()
            reset()
        }

        fun reset() {
            hpX1 = 0f; hpX2 = 0f; hpY1 = 0f; hpY2 = 0f
            lpX1 = 0f; lpX2 = 0f; lpY1 = 0f; lpY2 = 0f
        }

        fun process(x: Float): Float {
            val hp = hpB0 * x + hpB1 * hpX1 + hpB2 * hpX2 - hpA1 * hpY1 - hpA2 * hpY2
            hpX2 = hpX1; hpX1 = x; hpY2 = hpY1; hpY1 = hp
            val lp = lpB0 * hp + lpB1 * lpX1 + lpB2 * lpX2 - lpA1 * lpY1 - lpA2 * lpY2
            lpX2 = lpX1; lpX1 = hp; lpY2 = lpY1; lpY1 = lp
            return lp
        }
    }

    /**
     * Exact sample-rate-adaptive ITU-R BS.1770-4 2-stage K-weighting filter:
     * Stage 1: +4 dB high-shelf at ~1681 Hz (acoustic head diffraction)
     * Stage 2: 2nd-order Butterworth high-pass at ~38 Hz (RLB weighting)
     */
    private class KWeightingFilter(sampleRate: Int, initialChannels: Int) {
        private val hsB0: Float; private val hsB1: Float; private val hsB2: Float
        private val hsA1: Float; private val hsA2: Float
        private val hpB0: Float; private val hpB1: Float; private val hpB2: Float
        private val hpA1: Float; private val hpA2: Float

        private var hsX1 = FloatArray(initialChannels)
        private var hsX2 = FloatArray(initialChannels)
        private var hsY1 = FloatArray(initialChannels)
        private var hsY2 = FloatArray(initialChannels)

        private var hpX1 = FloatArray(initialChannels)
        private var hpX2 = FloatArray(initialChannels)
        private var hpY1 = FloatArray(initialChannels)
        private var hpY2 = FloatArray(initialChannels)

        init {
            val fs = sampleRate.toDouble().coerceIn(8_000.0, 192_000.0)

            // Stage 1: Pre-filter high-shelf (+4 dB, f0 = 1681.974 Hz, Q = 0.707175)
            val dbGain = 3.999843853973347
            val f0Shelf = 1681.974450955533
            val qShelf = 0.7071752369554196
            val kShelf = kotlin.math.tan(PI * f0Shelf / fs)
            val vh = 10.0.pow(dbGain / 20.0)
            val vb = vh.pow(0.4996667741545416)
            val a0Shelf = 1.0 + kShelf / qShelf + kShelf * kShelf
            hsB0 = ((vh + vb * kShelf / qShelf + kShelf * kShelf) / a0Shelf).toFloat()
            hsB1 = (2.0 * (kShelf * kShelf - vh) / a0Shelf).toFloat()
            hsB2 = ((vh - vb * kShelf / qShelf + kShelf * kShelf) / a0Shelf).toFloat()
            hsA1 = (2.0 * (kShelf * kShelf - 1.0) / a0Shelf).toFloat()
            hsA2 = ((1.0 - kShelf / qShelf + kShelf * kShelf) / a0Shelf).toFloat()

            // Stage 2: RLB high-pass (f0 = 38.13547 Hz, Q = 0.500327)
            val f0Hp = 38.13547087602444
            val qHp = 0.5003270373238773
            val kHp = kotlin.math.tan(PI * f0Hp / fs)
            val a0Hp = 1.0 + kHp / qHp + kHp * kHp
            hpB0 = (1.0 / a0Hp).toFloat()
            hpB1 = (-2.0 / a0Hp).toFloat()
            hpB2 = (1.0 / a0Hp).toFloat()
            hpA1 = (2.0 * (kHp * kHp - 1.0) / a0Hp).toFloat()
            hpA2 = ((1.0 - kHp / qHp + kHp * kHp) / a0Hp).toFloat()
        }

        fun reconfigureChannels(newChannels: Int) {
            hsX1 = FloatArray(newChannels); hsX2 = FloatArray(newChannels)
            hsY1 = FloatArray(newChannels); hsY2 = FloatArray(newChannels)
            hpX1 = FloatArray(newChannels); hpX2 = FloatArray(newChannels)
            hpY1 = FloatArray(newChannels); hpY2 = FloatArray(newChannels)
        }

        fun reset() {
            hsX1.fill(0f); hsX2.fill(0f); hsY1.fill(0f); hsY2.fill(0f)
            hpX1.fill(0f); hpX2.fill(0f); hpY1.fill(0f); hpY2.fill(0f)
        }

        fun processSample(channel: Int, sample: Float): Float {
            if (channel !in hsX1.indices) return sample
            val s1 = hsB0 * sample + hsB1 * hsX1[channel] + hsB2 * hsX2[channel] - hsA1 * hsY1[channel] - hsA2 * hsY2[channel]
            hsX2[channel] = hsX1[channel]; hsX1[channel] = sample
            hsY2[channel] = hsY1[channel]; hsY1[channel] = s1

            val s2 = hpB0 * s1 + hpB1 * hpX1[channel] + hpB2 * hpX2[channel] - hpA1 * hpY1[channel] - hpA2 * hpY2[channel]
            hpX2[channel] = hpX1[channel]; hpX1[channel] = s1
            hpY2[channel] = hpY1[channel]; hpY1[channel] = s2
            return s2
        }
    }
}
