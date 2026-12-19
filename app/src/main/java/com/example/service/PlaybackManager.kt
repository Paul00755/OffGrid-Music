package com.example.service

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.local.AppDatabase
import com.example.data.local.PreviousQueueEntity
import com.example.data.local.PreviousQueueItemEntity
import com.example.data.local.PreviousQueueRestoreResult
import com.example.data.local.PreviousQueueSnapshot
import com.example.data.local.PreviousQueueTrack
import com.example.data.model.Song
import com.example.data.repository.MusicRepository
import com.example.util.ArtworkColorExtractor
import com.example.util.ArtworkManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PlaybackState(
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = -1,
    val repeatMode: Int = Player.REPEAT_MODE_OFF, // 0=OFF, 1=ONE, 2=ALL
    val isShuffleEnabled: Boolean = false,
    val playbackError: String? = null,
    val sourceContext: String = "UNKNOWN",
    val songRepeatTargetSongId: Long? = null,
    val songRepeatRemainingCount: Int = 0,
    val queuedSongRepeatCounts: Map<Long, Int> = emptyMap()
)

enum class JamPlaybackAction { PLAY, PAUSE, SKIP_NEXT, SKIP_PREVIOUS, SEEK }

@OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackManager(
    val context: Context,
    externalScope: CoroutineScope? = null,
    val sleepTimerManager: SleepTimerManager,
    private val databaseOverride: AppDatabase? = null
) {
    // Dedicated application supervisor scope that outlives any Activity or ViewModel,
    // ensuring background audio playback, progress tracking, crossfades, and gapless transitions
    // continue completely uninterrupted when the app is in the background.
    private val scope: CoroutineScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    enum class PlayerErrorRecoveryKind {
        SONIC_AUDIO_PROCESSOR_RESET,
        STALE_URI_FILE_FALLBACK,
        MISSING_FILE_SKIP,
        DEFAULT_ERROR
    }

    companion object {
        private const val TAG = "PlaybackManager"
        var activeInstance: PlaybackManager? = null

        fun getInstance(context: Context): PlaybackManager {
            return activeInstance ?: synchronized(this) {
                activeInstance ?: run {
                    val app = context.applicationContext
                    val sleepTimer = SleepTimerManager()
                    PlaybackManager(app, null, sleepTimer).also { activeInstance = it }
                }
            }
        }

        internal fun classifyPlayerError(
            error: Throwable,
            errorCode: Int,
            hasReadableLocalFallback: Boolean
        ): PlayerErrorRecoveryKind {
            var cur: Throwable? = error
            var depth = 0
            var isSonicCrash = false
            var isFileNotFound = errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
            var isIoOrSecurityError =
                errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
            while (cur != null && depth < 8) {
                val msg = cur.message.orEmpty()
                val stackHit = cur.stackTrace.any { frame ->
                    val cls = frame.className
                    cls.contains("Sonic", ignoreCase = true) || cls.contains("SonicAudioProcessor", ignoreCase = true)
                }
                if (cur is ArrayIndexOutOfBoundsException && (stackHit || msg.contains("dstPos", ignoreCase = true))) {
                    isSonicCrash = true
                } else if (stackHit) {
                    isSonicCrash = true
                }
                if (cur is java.io.FileNotFoundException ||
                    msg.contains("No item at content://", ignoreCase = true) ||
                    msg.contains("ENOENT", ignoreCase = true)
                ) {
                    isFileNotFound = true
                }
                if (cur is SecurityException || cur is java.io.IOException) {
                    isIoOrSecurityError = true
                }
                cur = cur.cause
                depth++
            }
            return when {
                isSonicCrash -> PlayerErrorRecoveryKind.SONIC_AUDIO_PROCESSOR_RESET
                (isFileNotFound || isIoOrSecurityError) && hasReadableLocalFallback -> PlayerErrorRecoveryKind.STALE_URI_FILE_FALLBACK
                isFileNotFound -> PlayerErrorRecoveryKind.MISSING_FILE_SKIP
                else -> PlayerErrorRecoveryKind.DEFAULT_ERROR
            }
        }

        internal const val PRIMARY_BUFFER_FOR_PLAYBACK_MS = 120
        internal const val PRIMARY_BUFFER_AFTER_REBUFFER_MS = 750
        internal const val CROSSFADE_MAX_TIGHT_PHASE_DRIFT_MS = 65L

        internal fun shouldUsePhaseLockedHandoff(driftMs: Long): Boolean =
            kotlin.math.abs(driftMs) <= CROSSFADE_MAX_TIGHT_PHASE_DRIFT_MS

        internal fun computeCrossfadeGainPair(
            elapsedMs: Long,
            totalFadeMs: Long,
            initialOutVolume: Float = 1.0f
        ): Pair<Float, Float> {
            val safeTotal = totalFadeMs.coerceAtLeast(1L).toDouble()
            val t = (elapsedMs.coerceAtLeast(0L).toDouble() / safeTotal).coerceIn(0.0, 1.0)
            // Smoothstep S-curve keeps derivative zero at both endpoints for click-free transitions
            val eased = t * t * (3.0 - 2.0 * t)
            val safeOutBase = initialOutVolume.coerceIn(0f, 1f)
            val outVol = (kotlin.math.cos(eased * (Math.PI / 2.0)) * safeOutBase).toFloat().coerceIn(0f, 1f)
            val inVol = kotlin.math.sin(eased * (Math.PI / 2.0)).toFloat().coerceIn(0f, 1f)
            return outVol to inVol
        }
    }

    private val resolvedFileUriOverrides = java.util.concurrent.ConcurrentHashMap<Long, android.net.Uri>()
    private val fileFallbackAttemptedSongIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    @Volatile
    private var lastSonicRecoveryAtMs: Long = 0L
    @Volatile
    private var lastSonicRecoverySongId: Long = -1L

    // State flows MUST be initialized before audioFocusManager, player, forwardingPlayer, or mediaSession
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private val _playbackPositionMs = MutableStateFlow(0L)
    val playbackPositionMs: StateFlow<Long> = _playbackPositionMs.asStateFlow()

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    val audioFocusManager = AudioFocusManager(
        context = context,
        isPlayingProvider = {
            val isMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            try {
                if (isFadingOutToPause) {
                    false
                } else if (isMain) {
                    player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
                } else {
                    _playbackState.value.isPlaying
                }
            } catch (_: Throwable) {
                !isFadingOutToPause && _playbackState.value.isPlaying
            }
        },
        isSleepTimerStoppedProvider = {
            isSleepTimerFinalStopping || (sleepTimerManager.state.value.phase == TrackSleepTimerPhase.STOPPED)
        },
        ownActiveMediaPlayerCountProvider = {
            val isMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            var count = 0
            try {
                val primaryPlaying = if (isFadingOutToPause) {
                    false
                } else if (isMain) {
                    player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
                } else {
                    _playbackState.value.isPlaying
                }
                if (primaryPlaying) count++
                val cf = _crossfadePlayer
                val crossfadePlaying = if (isCrossfadeTransitioning) {
                    true
                } else if (isMain && cf != null) {
                    cf.isPlaying || (cf.playWhenReady && cf.mediaItemCount > 0 &&
                        cf.playbackState != Player.STATE_IDLE && cf.playbackState != Player.STATE_ENDED)
                } else {
                    false
                }
                if (crossfadePlaying) count++
            } catch (_: Throwable) {
                if (!isFadingOutToPause && _playbackState.value.isPlaying) count = 1
            }
            count
        },
        onPauseRequested = { pauseFromAudioFocus() },
        onResumeRequested = { resumeFromInterruption() },
        onResumeAfterCallRequested = { resumeFromPhoneCall() },
        onDuckRequested = { duckVol ->
            val clampedMultiplier = duckVol.coerceIn(0.05f, 1.0f)
            try {
                if (!isFadingOutToPause) {
                    val isFadeInActive = fadeJob?.isActive == true
                    if (!isAudioFocusDucked) {
                        val currentVol = player.volume
                        preDuckVolume = when {
                            isFadeInActive -> 1.0f
                            currentVol > 0.05f && currentVol <= 1.0f -> currentVol
                            else -> 1.0f
                        }
                    }
                    fadeJob?.cancel()
                    fadeJob = null
                    duckTargetVolume = (preDuckVolume * clampedMultiplier).coerceIn(0.05f, 1.0f)
                    isAudioFocusDucked = true
                    if (!isCrossfadeTransitioning) {
                        player.volume = duckTargetVolume
                    }
                    _crossfadePlayer?.let { cf ->
                        if (cf.isPlaying) cf.volume = minOf(cf.volume, duckTargetVolume)
                    }
                } else {
                    duckTargetVolume = clampedMultiplier
                    isAudioFocusDucked = true
                }
            } catch (_: Throwable) {}
        },
        onRestoreVolumeRequested = {
            val restoreTarget = preDuckVolume.coerceIn(0.05f, 1.0f)
            isAudioFocusDucked = false
            preDuckVolume = 1.0f
            duckTargetVolume = AudioFocusManager.DEFAULT_NOTIFICATION_DUCK_VOLUME
            try {
                if (!isFadingOutToPause && !isCrossfadeTransitioning) {
                    val startVol = player.volume
                    if (startVol in 0.05f..(restoreTarget - 0.03f)) {
                        performVolumeRampUp(durationMs = 140, startVolume = startVol, targetVolume = restoreTarget)
                    } else {
                        player.volume = restoreTarget
                    }
                }
            } catch (_: Throwable) {}
        }
    )

    @Volatile
    var isAudioFocusDucked: Boolean = false
    @Volatile
    private var preDuckVolume: Float = 1.0f
    @Volatile
    private var duckTargetVolume: Float = AudioFocusManager.DEFAULT_NOTIFICATION_DUCK_VOLUME
    val voiceBoostProcessor = VoiceBoostAudioProcessor()
    val stereoBalanceProcessor = StereoBalanceAudioProcessor()
    val audioNormalizerProcessor = AudioNormalizerProcessor()

    val crossfadeVoiceBoostProcessor = VoiceBoostAudioProcessor()
    val crossfadeStereoBalanceProcessor = StereoBalanceAudioProcessor()
    val crossfadeNormalizerProcessor = AudioNormalizerProcessor()

    private val _isEqualizerActiveForNormalization = MutableStateFlow(false)
    val isEqualizerActiveForNormalization: StateFlow<Boolean> = _isEqualizerActiveForNormalization.asStateFlow()

    private val _normalizationStatus = MutableStateFlow(NormalizationRuntimeStatus())
    val normalizationStatus: StateFlow<NormalizationRuntimeStatus> = _normalizationStatus.asStateFlow()

    @Volatile
    private var activeAnalyzingTrackKey: String? = null

    private val queueLoudnessAnalyzer = QueueLoudnessAnalyzer(context).also {
        NormalizationCache.init(context)
    }

    private var postCallResumeJob: Job? = null

    var isVoiceBoostEnabled: Boolean = false
        set(value) {
            if (field == value && voiceBoostProcessor.isEnabled == value) return
            field = value
            voiceBoostProcessor.isEnabled = value
            crossfadeVoiceBoostProcessor.isEnabled = value
            if (value && isNormalizeAudioEnabled) {
                // Mutual exclusivity defense-in-depth
                isNormalizeAudioEnabled = false
            }
        }

    var isNormalizeAudioEnabled: Boolean = false
        set(value) {
            if (value && isVoiceBoostEnabled) {
                // Mutual exclusivity: Voice Boost must not remain active with Normalize Audio
                isVoiceBoostEnabled = false
            }
            field = value
            audioNormalizerProcessor.isEnabled = value
            crossfadeNormalizerProcessor.isEnabled = value
            if (value) {
                val st = _playbackState.value
                st.currentSong?.let { active ->
                    applyTrackToNormalizers(active)
                }
                if (!jamPlaybackActive && !_isEqualizerActiveForNormalization.value) {
                    triggerQueueLoudnessAnalysis(st.queue, st.queueIndex)
                } else {
                    queueLoudnessAnalyzer.cancel()
                    activeAnalyzingTrackKey = null
                }
            } else {
                queueLoudnessAnalyzer.cancel()
                activeAnalyzingTrackKey = null
            }
            updateNormalizationStatus()
        }

    fun setEqualizerActiveForNormalization(active: Boolean) {
        if (_isEqualizerActiveForNormalization.value == active &&
            audioNormalizerProcessor.isSuspendedByEqualizer == active
        ) {
            return
        }
        _isEqualizerActiveForNormalization.value = active
        audioNormalizerProcessor.isSuspendedByEqualizer = active
        crossfadeNormalizerProcessor.isSuspendedByEqualizer = active
        if (active) {
            queueLoudnessAnalyzer.cancel()
            activeAnalyzingTrackKey = null
        } else if (isNormalizeAudioEnabled && !jamPlaybackActive) {
            val st = _playbackState.value
            st.currentSong?.let { activeSong ->
                applyTrackToNormalizers(activeSong)
            }
            triggerQueueLoudnessAnalysis(st.queue, st.queueIndex)
        }
        updateNormalizationStatus()
    }

    private fun applyTrackToNormalizers(
        song: Song,
        updatePrimary: Boolean = true,
        updateCrossfade: Boolean = true
    ) {
        if (updatePrimary) {
            audioNormalizerProcessor.setTrack(song)
        }
        if (updateCrossfade) {
            crossfadeNormalizerProcessor.setTrack(song)
        }
        updateNormalizationStatus(
            fromCache = audioNormalizerProcessor.isTrackGainLocked
        )
    }

    private fun updateNormalizationStatus(fromCache: Boolean? = null) {
        val currentSong = _playbackState.value.currentSong
        val songTitle = currentSong?.displayTitle.orEmpty()
        val profile = audioNormalizerProcessor.currentProfile
        val mode = when {
            !isNormalizeAudioEnabled -> NormalizationModeState.DISABLED
            jamPlaybackActive -> NormalizationModeState.SUSPENDED_BY_JAM
            _isEqualizerActiveForNormalization.value -> NormalizationModeState.SUSPENDED_BY_EQUALIZER
            currentSong == null -> NormalizationModeState.ACTIVE_ANALYZED
            audioNormalizerProcessor.isTrackGainLocked -> {
                if (fromCache == true) NormalizationModeState.ACTIVE_CACHED
                else NormalizationModeState.ACTIVE_ANALYZED
            }
            activeAnalyzingTrackKey != null &&
                activeAnalyzingTrackKey == audioNormalizerProcessor.currentTrackKey ->
                NormalizationModeState.ACTIVE_ANALYZING
            else -> NormalizationModeState.ACTIVE_FALLBACK
        }
        val gainDb = profile?.optimalGain?.let { g ->
            if (g > 0f) (20.0 * kotlin.math.log10(g.toDouble())).toFloat() else null
        }
        _normalizationStatus.value = NormalizationRuntimeStatus(
            mode = mode,
            currentTrackTitle = songTitle,
            integratedLufs = profile?.integratedLufs,
            appliedGainDb = gainDb,
            lraLu = profile?.lraLu,
            isUsingGentleLimiting = (profile?.gentleLimiterDrive ?: 0f) > 0f
        )
    }

    private fun triggerQueueLoudnessAnalysis(songs: List<Song>, currentIndex: Int) {
        if (!isNormalizeAudioEnabled ||
            _isEqualizerActiveForNormalization.value ||
            jamPlaybackActive ||
            songs.isEmpty()
        ) {
            return
        }
        val playingNow = _playbackState.value.isPlaying || player.isPlaying || player.playWhenReady
        val repeatAll = _playbackState.value.repeatMode == Player.REPEAT_MODE_ALL
        queueLoudnessAnalyzer.analyzeQueue(
            songs = songs,
            currentIndex = currentIndex,
            isPlaying = playingNow,
            allowRepeatWrapAround = repeatAll,
            onTrackStartedAnalyzing = { trackKey, _ ->
                if (trackKey == audioNormalizerProcessor.currentTrackKey) {
                    activeAnalyzingTrackKey = trackKey
                    updateNormalizationStatus()
                }
            },
            onTrackProfileReady = { trackKey, profile, fromCache ->
                if (activeAnalyzingTrackKey == trackKey) {
                    activeAnalyzingTrackKey = null
                }
                audioNormalizerProcessor.applyMeasuredProfileForTrack(trackKey, profile)
                crossfadeNormalizerProcessor.applyMeasuredProfileForTrack(trackKey, profile)
                if (trackKey == audioNormalizerProcessor.currentTrackKey) {
                    updateNormalizationStatus(fromCache = fromCache)
                }
            }
        )
    }

    private val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean
        ): androidx.media3.exoplayer.audio.AudioSink {
            // VoiceBoost runs BEFORE StereoBalance (needs untouched center Mid = (L+R)/2)
            // and BEFORE AudioNormalizer (so Normalize Audio acts as final loudness & peak-safe stage)
            return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(voiceBoostProcessor, stereoBalanceProcessor, audioNormalizerProcessor))
                .build()
        }
    }

    private fun createLoadControl(): androidx.media3.exoplayer.LoadControl {
        return androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ PRIMARY_BUFFER_FOR_PLAYBACK_MS,
                /* bufferForPlaybackAfterRebufferMs = */ PRIMARY_BUFFER_AFTER_REBUFFER_MS
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(15_000, /* retainBackBufferFromKeyframe = */ false)
            .build()
    }

    private fun createGaplessMediaSourceFactory(): androidx.media3.exoplayer.source.DefaultMediaSourceFactory {
        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(false)
        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context, extractorsFactory)
    }

    val player: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(createGaplessMediaSourceFactory())
        .setLoadControl(createLoadControl())
        .setUsePlatformDiagnostics(false)
        .build()
        .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                false
            )
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
        }

    private val crossfadeRenderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean
        ): androidx.media3.exoplayer.audio.AudioSink {
            return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(crossfadeVoiceBoostProcessor, crossfadeStereoBalanceProcessor, crossfadeNormalizerProcessor))
                .build()
        }
    }

    private fun createCrossfadeLoadControl(): androidx.media3.exoplayer.LoadControl {
        return androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 12_000,
                /* maxBufferMs = */ 24_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 450
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(0, /* retainBackBufferFromKeyframe = */ false)
            .build()
    }

    private var _crossfadePlayer: ExoPlayer? = null
    val crossfadePlayer: ExoPlayer
        get() {
            return _crossfadePlayer ?: synchronized(this) {
                _crossfadePlayer ?: ExoPlayer.Builder(context, crossfadeRenderersFactory)
                    .setMediaSourceFactory(createGaplessMediaSourceFactory())
                    .setLoadControl(createCrossfadeLoadControl())
                    .setUsePlatformDiagnostics(false)
                    .build()
                    .apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                                .setUsage(C.USAGE_MEDIA)
                                .build(),
                            false
                        )
                        setHandleAudioBecomingNoisy(true)
                        setWakeMode(C.WAKE_MODE_LOCAL)
                        playWhenReady = false
                    }.also { _crossfadePlayer = it }
            }
        }

    private var crossfadeJob: Job? = null
    @Volatile private var prestagedCrossfadeSongId: Long? = null
    private var crossfadeNotificationJob: Job? = null

    fun setAudioBalance(balance: Float) {
        stereoBalanceProcessor.balance = balance
        crossfadeStereoBalanceProcessor.balance = balance
    }

    val equalizerManager: EqualizerManager = EqualizerManager(context).apply {
        onActiveStateChanged = { active ->
            setEqualizerActiveForNormalization(active)
        }
    }

    var onFavoriteToggleFromNotification: (() -> Unit)? = null

    private val forwardingListeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()

    private fun resolveEffectiveDurationMs(song: Song? = _playbackState.value.currentSong): Long {
        val playerDur = try { player.duration } catch (_: Throwable) { C.TIME_UNSET }
        if (playerDur > 0L && playerDur != C.TIME_UNSET) return playerDur
        val songDur = song?.durationMs ?: 0L
        if (songDur > 0L) return songDur
        val stateDur = _playbackState.value.durationMs
        if (stateDur > 0L) return stateDur
        val queueSongDur = _playbackState.value.queue.getOrNull(_playbackState.value.queueIndex)?.durationMs ?: 0L
        return if (queueSongDur > 0L) queueSongDur else 0L
    }

    val isCastPlaybackActive: Boolean
        get() = com.example.cast.CastManager.activeInstance?.isCastingOrConnecting == true

    val activeCastDeviceName: String?
        get() = com.example.cast.CastManager.activeInstance?.sessionState?.value?.connectedDevice?.name

    private fun resolveEffectivePositionMs(): Long {
        val dur = resolveEffectiveDurationMs()
        if (isCastPlaybackActive) {
            val remotePos = currentPositionMs.coerceAtLeast(0L)
            return if (dur > 0L) remotePos.coerceIn(0L, dur) else remotePos
        }
        val statePos = maxOf(currentPositionMs, _playbackPositionMs.value, _playbackState.value.positionMs).coerceAtLeast(0L)
        val pbState = try { player.playbackState } catch (_: Throwable) { Player.STATE_IDLE }
        if (pbState == Player.STATE_IDLE) {
            return if (dur > 0L) statePos.coerceIn(0L, dur) else statePos
        }
        val p = try { player.currentPosition } catch (_: Throwable) { C.TIME_UNSET }
        val raw = if (p >= 0L && p != C.TIME_UNSET) {
            if (p == 0L && statePos > 0L && !player.isPlaying) statePos else p
        } else {
            statePos
        }
        return if (dur > 0L) raw.coerceIn(0L, dur) else raw.coerceAtLeast(0L)
    }

    private fun buildLiveMediaMetadata(
        song: Song,
        base: androidx.media3.common.MediaMetadata? = null
    ): androidx.media3.common.MediaMetadata {
        return try {
            val effectiveDur = resolveEffectiveDurationMs(song)
            val extras = android.os.Bundle().apply {
                base?.extras?.let { putAll(it) }
                if (effectiveDur > 0L) {
                    putLong("android.media.metadata.DURATION", effectiveDur)
                }
            }
            val builder = (base?.buildUpon() ?: androidx.media3.common.MediaMetadata.Builder())
                .setTitle(song.displayTitle)
                .setDisplayTitle(song.displayTitle)
                .setArtist(song.displayArtist)
                .setAlbumTitle(song.displayAlbum)
                .setAlbumArtist(song.displayArtist)
                .setIsPlayable(true)
                .setMediaType(androidx.media3.common.MediaMetadata.MEDIA_TYPE_MUSIC)
                .setExtras(extras)

            if (effectiveDur > 0L) {
                try {
                    builder.setDurationMs(effectiveDur)
                } catch (_: Throwable) {}
            }

            val artBytes = ArtworkManager.getCachedNotificationArtwork(song.id, song.path)
            if (artBytes != null && artBytes.isNotEmpty()) {
                builder.setArtworkData(artBytes, androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            }

            val artUri = song.artworkUri?.takeIf { it.isNotBlank() }
                ?: com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
                ?: song.contentUriString.takeIf { it.startsWith("http") }
            if (!artUri.isNullOrBlank()) {
                try {
                    builder.setArtworkUri(android.net.Uri.parse(artUri))
                } catch (_: Exception) {}
            }
            builder.build()
        } catch (_: Throwable) {
            base ?: androidx.media3.common.MediaMetadata.EMPTY
        }
    }

    fun notifyLiveMetadataChanged() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                notifyLiveMetadataChanged()
            }
            return
        }
        try {
            val liveMeta = forwardingPlayer.mediaMetadata
            val events = Player.Events(
                androidx.media3.common.FlagSet.Builder()
                    .addAll(
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED
                    )
                    .build()
            )
            for (listener in forwardingListeners) {
                try {
                    listener.onMediaMetadataChanged(liveMeta)
                    listener.onEvents(forwardingPlayer, events)
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    fun notifyAvailableCommandsChanged() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                notifyAvailableCommandsChanged()
            }
            return
        }
        try {
            val commands = forwardingPlayer.availableCommands
            val events = Player.Events(
                androidx.media3.common.FlagSet.Builder()
                    .add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
                    .build()
            )
            for (listener in forwardingListeners) {
                try {
                    listener.onAvailableCommandsChanged(commands)
                    listener.onEvents(forwardingPlayer, events)
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    /** Lightweight MediaSession heartbeat so Android Control Center keeps paused controls active longer. */
    fun refreshMediaSessionKeepAlive() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                refreshMediaSessionKeepAlive()
            }
            return
        }
        try {
            val hasSong = _playbackState.value.currentSong != null || player.mediaItemCount > 0
            if (!hasSong) return
            val events = Player.Events(
                androidx.media3.common.FlagSet.Builder()
                    .addAll(
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_MEDIA_METADATA_CHANGED
                    )
                    .build()
            )
            for (listener in forwardingListeners) {
                try {
                    listener.onEvents(forwardingPlayer, events)
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    val forwardingPlayer: androidx.media3.common.ForwardingPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
        override fun addListener(listener: Player.Listener) {
            forwardingListeners.add(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            forwardingListeners.remove(listener)
            super.removeListener(listener)
        }

        override fun isPlaying(): Boolean {
            return if (isCastPlaybackActive) _playbackState.value.isPlaying else super.isPlaying()
        }

        override fun getPlayWhenReady(): Boolean {
            return if (isCastPlaybackActive) _playbackState.value.isPlaying else super.getPlayWhenReady()
        }

        override fun getPlaybackState(): Int {
            return if (isCastPlaybackActive && _playbackState.value.currentSong != null) {
                Player.STATE_READY
            } else {
                super.getPlaybackState()
            }
        }

        override fun getDeviceInfo(): androidx.media3.common.DeviceInfo {
            return if (isCastPlaybackActive) {
                val deviceId = com.example.cast.CastManager.activeInstance
                    ?.sessionState?.value?.connectedDevice?.id
                    ?.takeIf { it.isNotBlank() }
                val routingId = if (deviceId != null) "offgrid_cast_$deviceId" else "offgrid_cast"
                androidx.media3.common.DeviceInfo.Builder(androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE)
                    .setMinVolume(0)
                    .setMaxVolume(20)
                    .setRoutingControllerId(routingId)
                    .build()
            } else {
                super.getDeviceInfo()
            }
        }

        override fun getDeviceVolume(): Int {
            return if (isCastPlaybackActive) {
                val vol = com.example.cast.CastManager.activeInstance?.sessionState?.value?.remoteVolume ?: 0.7f
                kotlin.math.round(vol * 20f).toInt().coerceIn(0, 20)
            } else {
                super.getDeviceVolume()
            }
        }

        override fun isDeviceMuted(): Boolean {
            return if (isCastPlaybackActive) {
                (com.example.cast.CastManager.activeInstance?.sessionState?.value?.remoteVolume ?: 0.7f) <= 0.001f
            } else {
                super.isDeviceMuted()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun setDeviceVolume(volume: Int) {
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.setRemoteVolume((volume / 20f).coerceIn(0f, 1f))
            } else {
                @Suppress("DEPRECATION")
                super.setDeviceVolume(volume)
            }
        }

        override fun setDeviceVolume(volume: Int, flags: Int) {
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.setRemoteVolume((volume / 20f).coerceIn(0f, 1f))
            } else {
                super.setDeviceVolume(volume, flags)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun increaseDeviceVolume() {
            if (isCastPlaybackActive) {
                // Notification / Control Center volume slider must always control the casting device,
                // never the phone media stream (even if hardware dual-volume target is switched to PHONE).
                com.example.cast.CastManager.activeInstance?.adjustTvVolume(0.05f)
            } else {
                @Suppress("DEPRECATION")
                super.increaseDeviceVolume()
            }
        }

        override fun increaseDeviceVolume(flags: Int) {
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.adjustTvVolume(0.05f)
            } else {
                super.increaseDeviceVolume(flags)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun decreaseDeviceVolume() {
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.adjustTvVolume(-0.05f)
            } else {
                @Suppress("DEPRECATION")
                super.decreaseDeviceVolume()
            }
        }

        override fun decreaseDeviceVolume(flags: Int) {
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.adjustTvVolume(-0.05f)
            } else {
                super.decreaseDeviceVolume(flags)
            }
        }

        private var lastPreMuteCastVolume: Float = 0.7f

        @Deprecated("Deprecated in Java")
        override fun setDeviceMuted(muted: Boolean) {
            if (isCastPlaybackActive) {
                val cm = com.example.cast.CastManager.activeInstance ?: return
                if (muted) {
                    val cur = cm.sessionState.value.remoteVolume
                    if (cur > 0.01f) lastPreMuteCastVolume = cur
                    cm.setRemoteVolume(0f)
                } else {
                    cm.setRemoteVolume(lastPreMuteCastVolume.coerceIn(0.15f, 1f))
                }
            } else {
                @Suppress("DEPRECATION")
                super.setDeviceMuted(muted)
            }
        }

        override fun setDeviceMuted(muted: Boolean, flags: Int) {
            if (isCastPlaybackActive) {
                @Suppress("DEPRECATION")
                setDeviceMuted(muted)
            } else {
                super.setDeviceMuted(muted, flags)
            }
        }

        override fun getDuration(): Long {
            if (isCastPlaybackActive) {
                val resolved = resolveEffectiveDurationMs()
                return if (resolved > 0L) resolved else C.TIME_UNSET
            }
            val d = super.getDuration()
            if (d > 0L && d != C.TIME_UNSET) return d
            val resolved = resolveEffectiveDurationMs()
            return if (resolved > 0L) resolved else C.TIME_UNSET
        }

        override fun getContentDuration(): Long = duration

        override fun getCurrentPosition(): Long = resolveEffectivePositionMs()

        override fun getContentPosition(): Long = currentPosition

        override fun getBufferedPosition(): Long {
            val b = super.getBufferedPosition()
            val c = currentPosition
            return if (b >= c && b != C.TIME_UNSET) b else c
        }

        override fun getCurrentTimeline(): androidx.media3.common.Timeline {
            val baseTimeline = super.getCurrentTimeline()
            if (baseTimeline.isEmpty) return baseTimeline
            return object : androidx.media3.exoplayer.source.ForwardingTimeline(baseTimeline) {
                override fun getWindow(
                    windowIndex: Int,
                    window: Window,
                    defaultPositionProjectionUs: Long
                ): Window {
                    super.getWindow(windowIndex, window, defaultPositionProjectionUs)
                    val queueSong = _playbackState.value.queue.getOrNull(windowIndex)
                        ?: if (windowIndex == currentMediaItemIndex) _playbackState.value.currentSong else null
                    val fallbackDurMs = queueSong?.durationMs?.takeIf { it > 0L } ?: resolveEffectiveDurationMs(queueSong)
                    if ((window.durationUs <= 0L || window.durationUs == C.TIME_UNSET) && fallbackDurMs > 0L) {
                        window.durationUs = androidx.media3.common.util.Util.msToUs(fallbackDurMs)
                    }
                    if (fallbackDurMs > 0L) {
                        window.isSeekable = true
                    }
                    return window
                }

                override fun getPeriod(
                    periodIndex: Int,
                    period: Period,
                    setIds: Boolean
                ): Period {
                    super.getPeriod(periodIndex, period, setIds)
                    val windowSong = _playbackState.value.queue.getOrNull(period.windowIndex)
                        ?: _playbackState.value.currentSong
                    val fallbackDurMs = windowSong?.durationMs?.takeIf { it > 0L } ?: resolveEffectiveDurationMs(windowSong)
                    if ((period.durationUs <= 0L || period.durationUs == C.TIME_UNSET) && fallbackDurMs > 0L) {
                        period.durationUs = androidx.media3.common.util.Util.msToUs(fallbackDurMs)
                    }
                    return period
                }
            }
        }

        override fun getAvailableCommands(): Player.Commands {
            val base = super.getAvailableCommands()
            val hasLoadedSong = _playbackState.value.currentSong != null || super.getMediaItemCount() > 0
            if (!hasLoadedSong) {
                if (isCastPlaybackActive) {
                    @Suppress("DEPRECATION")
                    return base.buildUpon()
                        .addAll(
                            Player.COMMAND_GET_DEVICE_VOLUME,
                            Player.COMMAND_SET_DEVICE_VOLUME,
                            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                            Player.COMMAND_ADJUST_DEVICE_VOLUME,
                            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
                        )
                        .build()
                }
                return base
            }
            val builder = base.buildUpon()
                .addAll(
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_METADATA
                )
            if (jamPlaybackActive) {
                if (jamCanPlayPause) {
                    builder.add(Player.COMMAND_PLAY_PAUSE)
                } else {
                    builder.remove(Player.COMMAND_PLAY_PAUSE)
                    builder.remove(Player.COMMAND_STOP)
                }
                if (jamCanSeek) {
                    builder.addAll(
                        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_FORWARD,
                        Player.COMMAND_SEEK_BACK
                    )
                } else {
                    builder.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    builder.remove(Player.COMMAND_SEEK_FORWARD)
                    builder.remove(Player.COMMAND_SEEK_BACK)
                }
                if (jamCanSkip) {
                    builder.addAll(
                        Player.COMMAND_SEEK_TO_NEXT,
                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_PREVIOUS,
                        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                    )
                } else {
                    builder.remove(Player.COMMAND_SEEK_TO_NEXT)
                    builder.remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                    builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
                builder.remove(Player.COMMAND_SET_REPEAT_MODE)
                builder.remove(Player.COMMAND_SET_SHUFFLE_MODE)
                builder.remove(Player.COMMAND_SET_MEDIA_ITEM)
                builder.remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                return builder.build()
            }
            if (isCastPlaybackActive) {
                @Suppress("DEPRECATION")
                builder.addAll(
                    Player.COMMAND_GET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
                )
            }
            return builder
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                )
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            @Suppress("DEPRECATION")
            if (isCastPlaybackActive && command in setOf(
                    Player.COMMAND_GET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
                )
            ) {
                return true
            }
            if (jamPlaybackActive) {
                when (command) {
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_STOP -> return jamCanPlayPause && (_playbackState.value.currentSong != null || super.getMediaItemCount() > 0)
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> return jamCanSkip && (_playbackState.value.currentSong != null || super.getMediaItemCount() > 0)
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_FORWARD,
                    Player.COMMAND_SEEK_BACK -> return jamCanSeek && (_playbackState.value.currentSong != null || super.getMediaItemCount() > 0)
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SHUFFLE_MODE,
                    Player.COMMAND_SET_MEDIA_ITEM,
                    Player.COMMAND_CHANGE_MEDIA_ITEMS -> return false
                }
            }
            val hasLoadedSong = _playbackState.value.currentSong != null || super.getMediaItemCount() > 0
            if (hasLoadedSong && command in setOf(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_METADATA
                )
            ) {
                return true
            }
            return super.isCommandAvailable(command)
        }

        override fun getMediaMetadata(): androidx.media3.common.MediaMetadata {
            val base = super.getMediaMetadata()
            val currentSong = _playbackState.value.currentSong ?: return base
            return buildLiveMediaMetadata(currentSong, base)
        }

        override fun getCurrentMediaItem(): MediaItem? {
            val baseItem = super.getCurrentMediaItem() ?: return null
            val currentSong = _playbackState.value.currentSong ?: return baseItem
            val liveMeta = buildLiveMediaMetadata(currentSong, baseItem.mediaMetadata)
            return baseItem.buildUpon()
                .setMediaMetadata(liveMeta)
                .build()
        }

        override fun getMediaItemAt(index: Int): MediaItem {
            val baseItem = super.getMediaItemAt(index)
            val currentSong = _playbackState.value.currentSong
            if (currentSong != null && index == currentMediaItemIndex) {
                val liveMeta = buildLiveMediaMetadata(currentSong, baseItem.mediaMetadata)
                return baseItem.buildUpon().setMediaMetadata(liveMeta).build()
            }
            return baseItem
        }

        override fun play() {
            if (jamPlaybackActive && !jamCanPlayPause) return
            if (isCastPlaybackActive) {
                this@PlaybackManager.play()
                return
            }
            if (!jamPlaybackActive && fadeInMs > 0) {
                playWithFade()
            } else {
                this@PlaybackManager.play()
            }
        }

        override fun pause() {
            if (jamPlaybackActive && !jamCanPlayPause) return
            if (isCastPlaybackActive) {
                this@PlaybackManager.pause()
                return
            }
            if (!jamPlaybackActive && fadeOutMs > 0) {
                pauseWithFade()
            } else {
                this@PlaybackManager.pause()
            }
        }

        override fun seekToNext() {
            if (jamPlaybackActive && !jamCanSkip) return
            this@PlaybackManager.skipToNext()
        }

        override fun seekToNextMediaItem() {
            if (jamPlaybackActive && !jamCanSkip) return
            this@PlaybackManager.skipToNext()
        }

        override fun seekToPrevious() {
            if (jamPlaybackActive && !jamCanSkip) return
            this@PlaybackManager.skipToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            if (jamPlaybackActive && !jamCanSkip) return
            this@PlaybackManager.skipToPrevious()
        }

        override fun seekTo(positionMs: Long) {
            if (jamPlaybackActive && !jamCanSeek) return
            this@PlaybackManager.seekTo(positionMs)
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (isCastPlaybackActive) {
                if (mediaItemIndex != _playbackState.value.queueIndex && mediaItemIndex in _playbackState.value.queue.indices) {
                    this@PlaybackManager.jumpToQueueIndex(mediaItemIndex)
                } else {
                    this@PlaybackManager.seekTo(positionMs)
                }
            } else if (jamPlaybackActive) {
                if (!jamCanSeek) return
                this@PlaybackManager.seekTo(positionMs)
            } else if (mediaItemIndex == currentMediaItemIndex) {
                this@PlaybackManager.seekTo(positionMs)
            } else {
                super.seekTo(mediaItemIndex, positionMs)
            }
        }

        override fun seekForward() {
            if (jamPlaybackActive && !jamCanSeek) return
            val target = (resolveEffectivePositionMs() + 10_000L).coerceAtMost(resolveEffectiveDurationMs().coerceAtLeast(0L))
            this@PlaybackManager.seekTo(target)
        }

        override fun seekBack() {
            if (jamPlaybackActive && !jamCanSeek) return
            val target = (resolveEffectivePositionMs() - 10_000L).coerceAtLeast(0L)
            this@PlaybackManager.seekTo(target)
        }

        override fun setRepeatMode(repeatMode: Int) {
            if (!jamPlaybackActive) this@PlaybackManager.setRepeatMode(repeatMode)
        }

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            if (!jamPlaybackActive && shuffleModeEnabled != _playbackState.value.isShuffleEnabled) {
                this@PlaybackManager.toggleShuffle()
            }
        }

        override fun stop() {
            if (jamPlaybackActive) {
                if (jamCanPlayPause) this@PlaybackManager.pause()
            } else {
                super.stop()
            }
        }
    }

    val mediaSession: androidx.media3.session.MediaSession = androidx.media3.session.MediaSession.Builder(context, forwardingPlayer)
        .setId(java.util.UUID.randomUUID().toString())
        .setSessionActivity(
            android.app.PendingIntent.getActivity(
                context,
                0,
                android.content.Intent(context, com.example.MainActivity::class.java).apply {
                    flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .setCallback(object : androidx.media3.session.MediaSession.Callback {
            override fun onConnect(
                session: androidx.media3.session.MediaSession,
                controller: androidx.media3.session.MediaSession.ControllerInfo
            ): androidx.media3.session.MediaSession.ConnectionResult {
                val connectionResult = super.onConnect(session, controller)
                val sessionCommands = connectionResult.availableSessionCommands.buildUpon()
                    .add(androidx.media3.session.SessionCommand("ACTION_TOGGLE_FAVORITE", android.os.Bundle.EMPTY))
                    .add(androidx.media3.session.SessionCommand("ACTION_TOGGLE_SHUFFLE", android.os.Bundle.EMPTY))
                    .build()
                val playerCommands = connectionResult.availablePlayerCommands.buildUpon()
                @Suppress("DEPRECATION")
                playerCommands.addAll(
                    Player.COMMAND_GET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
                )
                if (jamPlaybackActive) {
                    playerCommands
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .remove(Player.COMMAND_SET_REPEAT_MODE)
                        .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                    if (!jamCanPlayPause) {
                        playerCommands.remove(Player.COMMAND_PLAY_PAUSE)
                        playerCommands.remove(Player.COMMAND_STOP)
                    }
                    if (!jamCanSkip) {
                        playerCommands.remove(Player.COMMAND_SEEK_TO_NEXT)
                        playerCommands.remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                        playerCommands.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                        playerCommands.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    }
                    if (!jamCanSeek) {
                        playerCommands.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                        playerCommands.remove(Player.COMMAND_SEEK_FORWARD)
                        playerCommands.remove(Player.COMMAND_SEEK_BACK)
                    }
                }
                return androidx.media3.session.MediaSession.ConnectionResult.accept(
                    sessionCommands,
                    playerCommands.build()
                )
            }

            override fun onMediaButtonEvent(
                session: androidx.media3.session.MediaSession,
                controllerInfo: androidx.media3.session.MediaSession.ControllerInfo,
                intent: android.content.Intent
            ): Boolean {
                if (jamPlaybackActive) {
                    val keyEvent: android.view.KeyEvent? = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent != null) {
                        val blocked = when (keyEvent.keyCode) {
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            android.view.KeyEvent.KEYCODE_HEADSETHOOK,
                            android.view.KeyEvent.KEYCODE_MEDIA_STOP -> !jamCanPlayPause
                            android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
                            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> !jamCanSkip
                            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                            android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                            android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                            android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                            android.view.KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
                            android.view.KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> !jamCanSeek
                            else -> false
                        }
                        if (blocked) {
                            // Consume unauthorized Bluetooth/wired headphone media button events so listeners
                            // without Jam control permissions cannot pause, resume, skip, or seek playback.
                            return true
                        }
                    }
                }
                return super.onMediaButtonEvent(session, controllerInfo, intent)
            }

            override fun onPlayerCommandRequest(
                session: androidx.media3.session.MediaSession,
                controller: androidx.media3.session.MediaSession.ControllerInfo,
                playerCommand: Int
            ): Int {
                if (jamPlaybackActive) {
                    val blocked = when (playerCommand) {
                        Player.COMMAND_CHANGE_MEDIA_ITEMS,
                        Player.COMMAND_SET_MEDIA_ITEM,
                        Player.COMMAND_SET_REPEAT_MODE,
                        Player.COMMAND_SET_SHUFFLE_MODE -> true
                        Player.COMMAND_PLAY_PAUSE,
                        Player.COMMAND_STOP -> !jamCanPlayPause
                        Player.COMMAND_SEEK_TO_NEXT,
                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_PREVIOUS,
                        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> !jamCanSkip
                        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_FORWARD,
                        Player.COMMAND_SEEK_BACK -> !jamCanSeek
                        else -> false
                    }
                    if (blocked) {
                        return androidx.media3.session.SessionResult.RESULT_ERROR_NOT_SUPPORTED
                    }
                }
                if (!jamPlaybackActive && playerCommand == Player.COMMAND_PLAY_PAUSE) {
                    if (player.playbackState == Player.STATE_IDLE) {
                        if (player.mediaItemCount == 0 && _playbackState.value.queue.isNotEmpty()) {
                            val mediaItems = _playbackState.value.queue.map { buildMediaItem(it) }
                            val idx = _playbackState.value.queueIndex.coerceIn(_playbackState.value.queue.indices)
                            player.setMediaItems(mediaItems, idx, _playbackState.value.positionMs)
                        }
                        player.prepare()
                    } else if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0, 0L)
                        player.prepare()
                    }
                }
                @Suppress("DEPRECATION")
                return super.onPlayerCommandRequest(session, controller, playerCommand)
            }

            override fun onCustomCommand(
                session: androidx.media3.session.MediaSession,
                controller: androidx.media3.session.MediaSession.ControllerInfo,
                customCommand: androidx.media3.session.SessionCommand,
                args: android.os.Bundle
            ): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
                when (customCommand.customAction) {
                    "ACTION_TOGGLE_FAVORITE" -> {
                        val wasFav = _playbackState.value.currentSong?.isFavorite == true
                        onFavoriteToggleFromNotification?.invoke()
                        val targetFav = !wasFav
                        flashNotificationFavoriteAnimation(targetFav)
                    }
                    "ACTION_TOGGLE_SHUFFLE" -> {
                        toggleShuffle()
                        updateNotificationLayout()
                    }
                }
                return com.google.common.util.concurrent.Futures.immediateFuture(
                    androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
                )
            }
        })
        .build()

    private var lastCustomLayoutFav: Boolean? = null
    private var notificationFavAnimJob: kotlinx.coroutines.Job? = null

    private fun buildNotificationCustomLayout(favIconRes: Int, isFavLabel: Boolean): List<androidx.media3.session.CommandButton> {
        val favoriteButton = androidx.media3.session.CommandButton.Builder()
            .setDisplayName(if (isFavLabel) "Unfavorite" else "Favorite")
            .setIconResId(favIconRes)
            .setSessionCommand(androidx.media3.session.SessionCommand("ACTION_TOGGLE_FAVORITE", android.os.Bundle.EMPTY))
            .build()

        val shuffleButton = androidx.media3.session.CommandButton.Builder()
            .setDisplayName("Shuffle")
            .setIconResId(com.example.R.drawable.ic_shuffle)
            .setSessionCommand(androidx.media3.session.SessionCommand("ACTION_TOGGLE_SHUFFLE", android.os.Bundle.EMPTY))
            .build()

        return listOf(favoriteButton, shuffleButton)
    }

    private fun flashNotificationFavoriteAnimation(targetFav: Boolean) {
        try {
            notificationFavAnimJob?.cancel()
            val transientIcon = if (targetFav) {
                com.example.R.drawable.ic_favorite_burst
            } else {
                com.example.R.drawable.ic_favorite_broken
            }
            lastCustomLayoutFav = null
            mediaSession.setCustomLayout(buildNotificationCustomLayout(transientIcon, targetFav))
            notificationFavAnimJob = scope.launch {
                kotlinx.coroutines.delay(260L)
                updateNotificationLayout()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            updateNotificationLayout()
        }
    }

    fun updateNotificationLayout() {
        try {
            val currentSong = _playbackState.value.currentSong
            val isFav = currentSong?.isFavorite == true
            if (lastCustomLayoutFav != isFav) {
                lastCustomLayoutFav = isFav
                val iconRes = if (isFav) com.example.R.drawable.ic_favorite else com.example.R.drawable.ic_favorite_border
                mediaSession.setCustomLayout(buildNotificationCustomLayout(iconRes, isFav))
            }
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun updateCurrentSongArtwork(songId: Long, artworkUri: String?, rawBytes: ByteArray? = null) {
        if (songId <= 0L) return
        val effectiveUri = artworkUri ?: _playbackState.value.currentSong?.takeIf { it.id == songId }?.artworkUri
        if (effectiveUri != null) {
            updateCurrentSongArtwork(songId, effectiveUri)
            return
        }
        val current = _playbackState.value.currentSong
        if (current?.id != songId) return

        scope.launch(Dispatchers.IO) {
            val bytes = rawBytes ?: ArtworkManager.getNotificationArtworkBytes(
                context = context,
                songId = songId,
                filePath = current.path,
                albumId = current.albumId,
                artworkUriStr = current.artworkUri
            )
            if (bytes != null && bytes.isNotEmpty()) {
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    ArtworkManager.putCachedNotificationBitmap(songId, bmp, current.path)
                }
            }
            withContext(Dispatchers.Main) {
                updateNotificationLayout()
                MusicPlaybackService.instance?.triggerNotificationUpdate()
                com.example.widget.WidgetBitmapRenderer.invalidateSong(songId)
                com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            }
        }
    }

    @Volatile var currentPositionMs: Long = 0L
        private set

    @Volatile var isCrossfadeTransitioning: Boolean = false
        private set

    fun cancelCrossfade(resetVolume: Boolean = true) {
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeNotificationJob?.cancel()
        crossfadeNotificationJob = null
        isCrossfadeTransitioning = false
        hasTriggeredCrossfadeTransition = false
        prestagedCrossfadeSongId = null
        try {
            _crossfadePlayer?.volume = 0f
            _crossfadePlayer?.playWhenReady = false
            _crossfadePlayer?.stop()
            _crossfadePlayer?.clearMediaItems()
        } catch (_: Exception) {}
        if (resetVolume) {
            player.volume = transitionTargetVolume()
        }
    }

    private var originalQueue: List<Song> = emptyList()
    private var progressUpdateJob: Job? = null
    private var notificationArtworkJob: Job? = null
    private var gaplessPauseJob: Job? = null
    @Volatile private var isSleepTimerFinalStopping: Boolean = false
    private var lastPrewarmedSongId: Long? = null
    private var prewarmJob: Job? = null

    var addToQueuePosition: String = "BOTTOM"
    private var isRestoringPlayback: Boolean = false

    var currentSourceContext: String = "UNKNOWN"
    var scrobbleThresholdType: String = "SECONDS"
    var scrobbleThresholdValue: Int = 30

    fun isSongQualified(listenedMs: Long, totalDurationMs: Long): Boolean {
        return if (scrobbleThresholdType == "PERCENTAGE") {
            if (totalDurationMs <= 0L) listenedMs >= (scrobbleThresholdValue * 1000L)
            else (listenedMs.toFloat() / totalDurationMs.toFloat()) >= (scrobbleThresholdValue / 100f)
        } else {
            listenedMs >= (scrobbleThresholdValue * 1000L)
        }
    }

    private val userPreferences by lazy { com.example.data.local.UserPreferencesRepository.getInstance(context) }

    private val _previousQueues = MutableStateFlow<List<PreviousQueueSnapshot>>(emptyList())
    val previousQueues: StateFlow<List<PreviousQueueSnapshot>> = _previousQueues.asStateFlow()

    private val previousQueueDbMutex = Mutex()
    private var localPreviousQueueSeqCounter: Long = 0L

    private sealed interface PreviousQueueOp {
        data object ReloadFromDb : PreviousQueueOp
        data class PushSnapshot(
            val songs: List<Song>,
            val lastQueueIndex: Int,
            val lastPositionMs: Long,
            val sourceContext: String,
            val capturedAtMs: Long
        ) : PreviousQueueOp
        data class DeleteById(val queueId: Long) : PreviousQueueOp
        data object ClearAll : PreviousQueueOp
        data class FlushBarrier(val signal: CompletableDeferred<Unit>) : PreviousQueueOp
    }

    private val previousQueueOpChannel = Channel<PreviousQueueOp>(Channel.UNLIMITED)

    private fun getAppDb(): AppDatabase = databaseOverride ?: AppDatabase.getInstance(context)

    private fun startPreviousQueuePersistenceActor() {
        scope.launch(Dispatchers.IO) {
            for (op in previousQueueOpChannel) {
                try {
                    previousQueueDbMutex.withLock {
                        val db = getAppDb()
                        val pqDao = db.previousQueueDao()
                        when (op) {
                            is PreviousQueueOp.ReloadFromDb -> {
                                val resolved = loadSnapshotsFromDbLocked(db)
                                if (previousQueueOpChannel.isEmpty) {
                                    _previousQueues.value = resolved
                                }
                            }
                            is PreviousQueueOp.PushSnapshot -> {
                                val safeIndex = op.lastQueueIndex.coerceIn(op.songs.indices)
                                val safePos = op.lastPositionMs.coerceAtLeast(0L)
                                val entity = PreviousQueueEntity(
                                    slotIndex = 0,
                                    capturedAtMs = op.capturedAtMs,
                                    sourceContext = op.sourceContext.ifBlank { "UNKNOWN" },
                                    lastQueueIndex = safeIndex,
                                    lastPositionMs = safePos
                                )
                                val items = op.songs.mapIndexed { pos, song ->
                                    PreviousQueueItemEntity.fromSong(queueId = 0L, position = pos, song = song)
                                }
                                pqDao.pushSnapshotAndTrimToFour(entity, items)
                                if (previousQueueOpChannel.isEmpty) {
                                    _previousQueues.value = loadSnapshotsFromDbLocked(db)
                                }
                            }
                            is PreviousQueueOp.DeleteById -> {
                                pqDao.deletePreviousQueueAndReindex(op.queueId)
                                if (previousQueueOpChannel.isEmpty) {
                                    _previousQueues.value = loadSnapshotsFromDbLocked(db)
                                }
                            }
                            is PreviousQueueOp.ClearAll -> {
                                pqDao.clearAllPreviousQueues()
                                if (previousQueueOpChannel.isEmpty) {
                                    _previousQueues.value = emptyList()
                                }
                            }
                            is PreviousQueueOp.FlushBarrier -> {
                                val resolved = loadSnapshotsFromDbLocked(db)
                                _previousQueues.value = resolved
                                op.signal.complete(Unit)
                            }
                        }
                    }
                } catch (e: Throwable) {
                    if (op is PreviousQueueOp.FlushBarrier && !op.signal.isCompleted) {
                        op.signal.completeExceptionally(e)
                    }
                    Log.w(TAG, "Previous queue persistence operation skipped: ${e.message}")
                }
            }
        }
    }

    private suspend fun loadSnapshotsFromDbLocked(db: AppDatabase): List<PreviousQueueSnapshot> {
        val rows = db.previousQueueDao().getAllPreviousQueuesWithItemsOnce()
        if (rows.isEmpty()) return emptyList()
        val validSongs = db.songDao().getValidSongsOnce().map { it.toDomainModel() }
        val totalSongCount = try { db.songDao().getSongCountOnce() } catch (_: Exception) { validSongs.size }
        return MusicRepository.resolvePreviousQueueSnapshots(
            rows = rows,
            validSongs = validSongs,
            hasLibraryCatalog = totalSongCount > 0
        )
    }

    internal suspend fun awaitPreviousQueuePersistenceForTest() {
        val signal = CompletableDeferred<Unit>()
        val result = previousQueueOpChannel.trySend(PreviousQueueOp.FlushBarrier(signal))
        if (result.isSuccess) {
            signal.await()
        }
    }

    fun refreshPreviousQueuesFromDbAsync() {
        previousQueueOpChannel.trySend(PreviousQueueOp.ReloadFromDb)
    }

    fun deletePreviousQueue(queueId: Long) {
        _previousQueues.value = _previousQueues.value
            .filterNot { it.id == queueId }
            .mapIndexed { idx, snap -> snap.copy(slotIndex = idx) }
        if (queueId > 0L) {
            previousQueueOpChannel.trySend(PreviousQueueOp.DeleteById(queueId))
        }
    }

    fun clearPreviousQueues() {
        _previousQueues.value = emptyList()
        previousQueueOpChannel.trySend(PreviousQueueOp.ClearAll)
    }

    private fun hasSameOrderedTrackSequence(first: List<Song>, second: List<Song>): Boolean {
        if (first.size != second.size) return false
        for (i in first.indices) {
            if (first[i].id != second[i].id || first[i].path != second[i].path) {
                return false
            }
        }
        return true
    }

    private fun captureActiveQueueSnapshotIfNeeded(
        incomingSongs: List<Song> = emptyList(),
        incomingWillShuffle: Boolean = false,
        incomingSourceContext: String = ""
    ) {
        if (isRestoringPlayback) return
        val state = _playbackState.value
        val outgoingQueue = state.queue
        if (outgoingQueue.isEmpty()) return
        if (jamPlaybackActive || state.sourceContext == "JAM" || incomingSourceContext == "JAM") return

        if (incomingSongs.isNotEmpty()) {
            val sameSequence = hasSameOrderedTrackSequence(outgoingQueue, incomingSongs)
            if (sameSequence && (!incomingWillShuffle || incomingSongs.size <= 1)) {
                return
            }
        }

        val isOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val castingNow = isCastPlaybackActive
        val safeIndex = if (!castingNow && isOnMain &&
            player.mediaItemCount == outgoingQueue.size &&
            player.currentMediaItemIndex in outgoingQueue.indices
        ) {
            player.currentMediaItemIndex
        } else {
            state.queueIndex.coerceIn(outgoingQueue.indices)
        }

        val statePos = maxOf(currentPositionMs, _playbackPositionMs.value, state.positionMs).coerceAtLeast(0L)
        val playerPos = if (!castingNow && isOnMain) {
            try { player.currentPosition } catch (_: Throwable) { C.TIME_UNSET }
        } else C.TIME_UNSET
        val rawPos = if (playerPos > 0L && playerPos != C.TIME_UNSET) playerPos else statePos
        val curDur = outgoingQueue.getOrNull(safeIndex)?.durationMs?.takeIf { it > 0L } ?: state.durationMs
        val safePos = if (curDur > 0L) rawPos.coerceIn(0L, curDur) else rawPos.coerceAtLeast(0L)

        val capturedAtMs = System.currentTimeMillis()
        val outgoingSource = state.sourceContext.ifBlank { currentSourceContext }.ifBlank { "UNKNOWN" }
        val tracksCopy = outgoingQueue.mapIndexed { idx, song ->
            PreviousQueueTrack(
                position = idx,
                song = song,
                isAvailable = !song.isMissing && !song.isCorrupted
            )
        }
        val localTempId = -(++localPreviousQueueSeqCounter)
        val newSnapshot = PreviousQueueSnapshot(
            id = localTempId,
            slotIndex = 0,
            capturedAtMs = capturedAtMs,
            sourceContext = outgoingSource,
            lastQueueIndex = safeIndex,
            lastPositionMs = safePos,
            tracks = tracksCopy
        )
        _previousQueues.value = (listOf(newSnapshot) + _previousQueues.value)
            .take(4)
            .mapIndexed { slotIdx, snap -> snap.copy(slotIndex = slotIdx) }

        previousQueueOpChannel.trySend(
            PreviousQueueOp.PushSnapshot(
                songs = outgoingQueue.toList(),
                lastQueueIndex = safeIndex,
                lastPositionMs = safePos,
                sourceContext = outgoingSource,
                capturedAtMs = capturedAtMs
            )
        )
    }

    /**
     * Restores a saved [PreviousQueueSnapshot] back into active playback.
     *
     * @param snapshot The saved Queue A-D snapshot to restore.
     * @param resumeFromLastPosition When true ("Resume"), starts from the last-listened track index
     * and playback position while retaining the entire original queue (including tracks before the
     * resume index). When false ("Start from Beginning"), starts from index 0 at 0ms.
     * @param startPlayback Whether playback should start immediately upon restoration.
     */
    fun restorePreviousQueue(
        snapshot: PreviousQueueSnapshot,
        resumeFromLastPosition: Boolean,
        startPlayback: Boolean = true
    ): PreviousQueueRestoreResult {
        if (jamPlaybackActive) {
            return PreviousQueueRestoreResult(
                success = false,
                resumedFromLastPosition = resumeFromLastPosition,
                message = "Cannot restore previous queue during Jam playback"
            )
        }
        if (snapshot.tracks.isEmpty()) {
            return PreviousQueueRestoreResult(
                success = false,
                resumedFromLastPosition = resumeFromLastPosition,
                message = "${snapshot.slotLabel} is empty"
            )
        }

        val availableEntries = mutableListOf<Pair<Int, Song>>()
        snapshot.tracks.forEachIndexed { origIdx, track ->
            val available = track.isAvailable && MusicRepository.isSongFileAvailableOnDisk(track.song)
            if (available) {
                availableEntries.add(origIdx to track.song)
            }
        }
        val skippedCount = snapshot.tracks.size - availableEntries.size
        if (availableEntries.isEmpty()) {
            return PreviousQueueRestoreResult(
                success = false,
                restoredQueueSize = 0,
                skippedUnavailableCount = skippedCount,
                resumedFromLastPosition = resumeFromLastPosition,
                message = "All tracks in ${snapshot.slotLabel} are unavailable"
            )
        }

        val restoredSongs = availableEntries.map { it.second }
        val targetIndex: Int
        val targetPositionMs: Long

        if (!resumeFromLastPosition) {
            targetIndex = 0
            targetPositionMs = 0L
        } else {
            val savedOrigIdx = snapshot.lastQueueIndex
            val exactMappedIdx = availableEntries.indexOfFirst { it.first == savedOrigIdx }
            if (exactMappedIdx >= 0) {
                targetIndex = exactMappedIdx
                val targetSong = restoredSongs[exactMappedIdx]
                val rawPos = snapshot.lastPositionMs.coerceAtLeast(0L)
                targetPositionMs = if (targetSong.durationMs > 0L) rawPos.coerceIn(0L, targetSong.durationMs) else rawPos
            } else {
                // Last-listened track was deleted/unavailable: advance cleanly to the next available track at 0:00
                val nextAvailableIdx = availableEntries.indexOfFirst { it.first > savedOrigIdx }
                targetIndex = if (nextAvailableIdx >= 0) nextAvailableIdx else availableEntries.lastIndex
                targetPositionMs = 0L
            }
        }

        val resolvedSource = snapshot.sourceContext
            .takeIf { it.isNotBlank() && it != "JAM" }
            ?: "PREVIOUS_QUEUE"

        playQueue(
            songs = restoredSongs,
            startIndex = targetIndex,
            sourceContext = resolvedSource,
            forceShuffle = false,
            startPlayback = startPlayback,
            initialPositionMs = targetPositionMs
        )

        val skippedNotice = if (skippedCount > 0) " ($skippedCount unavailable skipped)" else ""
        return PreviousQueueRestoreResult(
            success = true,
            restoredQueueSize = restoredSongs.size,
            skippedUnavailableCount = skippedCount,
            restoredIndex = targetIndex,
            restoredPositionMs = targetPositionMs,
            resumedFromLastPosition = resumeFromLastPosition,
            message = "Restored ${snapshot.slotLabel} (${restoredSongs.size} tracks)$skippedNotice"
        )
    }

    /**
     * Refreshes track availability directly against the local Room library & disk on Dispatchers.IO
     * before calling [restorePreviousQueue] on Main.
     */
    suspend fun restorePreviousQueueFromDb(
        snapshot: PreviousQueueSnapshot,
        resumeFromLastPosition: Boolean,
        startPlayback: Boolean = true
    ): PreviousQueueRestoreResult {
        val refreshedSnapshot = withContext(Dispatchers.IO) {
            try {
                val db = getAppDb()
                val validSongs = db.songDao().getValidSongsOnce().map { it.toDomainModel() }
                val totalSongCount = try { db.songDao().getSongCountOnce() } catch (_: Exception) { validSongs.size }
                val hasLibraryCatalog = totalSongCount > 0
                val validById = validSongs.associateBy { it.id }
                val validByNormPath = validSongs
                    .filter { it.path.isNotBlank() }
                    .associateBy { MusicRepository.normalizeTrackPath(it.path) }

                val refreshedTracks = snapshot.tracks.mapIndexed { idx, track ->
                    val (resolvedSong, isAvailable) = MusicRepository.resolveTrack(
                        fallbackSong = track.song,
                        initiallyAvailable = track.isAvailable,
                        validById = validById,
                        validByNormPath = validByNormPath,
                        hasLibraryCatalog = hasLibraryCatalog
                    )
                    track.copy(position = idx, song = resolvedSong, isAvailable = isAvailable)
                }
                snapshot.copy(tracks = refreshedTracks)
            } catch (_: Exception) {
                snapshot
            }
        }
        return withContext(Dispatchers.Main) {
            restorePreviousQueue(
                snapshot = refreshedSnapshot,
                resumeFromLastPosition = resumeFromLastPosition,
                startPlayback = startPlayback
            )
        }
    }

    private data class ActiveSession(
        val sessionId: String,
        val trackId: Long,
        val startedAt: Long,
        var accumulatedListenedMs: Long = 0L,
        var segmentStartTimeMs: Long = 0L,
        val sourceContext: String,
        val totalDurationMs: Long,
        var sleepTimerDecremented: Boolean = false,
        var scrobbleRecorded: Boolean = false
    )

    private var activeSession: ActiveSession? = null
    private var repeatOneTargetSongId: Long? = null
    private var repeatOneRemainingPlays: Int = 0
    private var preSongRepeatMode: Int? = null
    private var mainPlayerListener: Player.Listener? = null
    @Volatile
    private var isRebindingAudioRoute: Boolean = false
    private var audioRouteRebindResetRunnable: Runnable? = null

    internal fun dispatchMediaItemTransitionForTest(mediaItem: MediaItem?, reason: Int) {
        mainPlayerListener?.onMediaItemTransition(mediaItem, reason)
    }

    var onUpdatePlaybackSession: ((sessionId: String, trackId: Long, startedAt: Long, endedAt: Long, listenedDurationMs: Long, sourceContext: String, totalTrackDurationMs: Long) -> Unit)? = null

    private fun flushSession(isFinal: Boolean = false, pauseSegment: Boolean = false) {
        val session = activeSession ?: return
        if (session.segmentStartTimeMs > 0L) {
            val now = System.currentTimeMillis()
            val delta = (now - session.segmentStartTimeMs).coerceAtLeast(0L)
            session.accumulatedListenedMs += delta
            session.segmentStartTimeMs = if (isFinal || pauseSegment || !player.isPlaying) 0L else now
        } else if (isFinal || pauseSegment || !player.isPlaying) {
            session.segmentStartTimeMs = 0L
        }
        if (session.accumulatedListenedMs >= 1000L) {
            onUpdatePlaybackSession?.invoke(
                session.sessionId,
                session.trackId,
                session.startedAt,
                System.currentTimeMillis(),
                session.accumulatedListenedMs,
                session.sourceContext,
                session.totalDurationMs
            )
        }
        if (isFinal) {
            activeSession = null
        }
    }

    private fun buildMediaItem(song: Song, loadArtworkBytes: Boolean = false): MediaItem {
        val effectiveDur = song.durationMs.takeIf { it > 0L } ?: _playbackState.value.durationMs.takeIf { it > 0L } ?: 0L
        val extras = android.os.Bundle().apply {
            if (effectiveDur > 0L) {
                putLong("android.media.metadata.DURATION", effectiveDur)
            }
        }
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setTitle(song.displayTitle)
            .setDisplayTitle(song.displayTitle)
            .setArtist(song.displayArtist)
            .setAlbumTitle(song.displayAlbum)
            .setAlbumArtist(song.displayArtist)
            .setIsPlayable(true)
            .setMediaType(androidx.media3.common.MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .apply {
                if (effectiveDur > 0L) {
                    try {
                        setDurationMs(effectiveDur)
                    } catch (_: Throwable) {}
                }
                val art = song.artworkUri?.takeIf { it.isNotBlank() }
                    ?: com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
                    ?: song.contentUriString.takeIf { it.startsWith("http") }
                if (!art.isNullOrBlank()) {
                    try {
                        setArtworkUri(android.net.Uri.parse(art))
                    } catch (_: Exception) {}
                }
            }
            .build()

        val effectiveUri = resolvedFileUriOverrides[song.id] ?: song.contentUri
        return MediaItem.Builder()
            .setUri(effectiveUri)
            .setMediaId(song.id.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    fun setAudioDevice(device: android.media.AudioDeviceInfo?) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            try {
                player.setPreferredAudioDevice(device)
            } catch (_: Exception) {}
        }
    }

    fun startMusicPlaybackService(action: String? = null) {
        try {
            val intent = android.content.Intent(context, MusicPlaybackService::class.java).apply {
                if (action != null) this.action = action
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                    (player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying)
                ) {
                    try {
                        context.startForegroundService(intent)
                    } catch (_: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error starting MusicPlaybackService", e)
        }
    }

    @Volatile
    var isUiInForeground: Boolean = true
        private set

    @Volatile
    var lastBackgroundTransitionAtMs: Long = 0L
        private set

    fun onAppForegroundStateChanged(inForeground: Boolean) {
        val wasForeground = isUiInForeground
        isUiInForeground = inForeground
        if (!inForeground && wasForeground) {
            lastBackgroundTransitionAtMs = android.os.SystemClock.elapsedRealtime()
        }
        if (inForeground) {
            val syncBlock: () -> Unit = {
                try {
                    val queue = _playbackState.value.queue
                    val mediaIdx = player.currentMediaItemIndex
                    val resolvedIdx = if (mediaIdx in queue.indices) mediaIdx else _playbackState.value.queueIndex
                    val resolvedSong = queue.getOrNull(resolvedIdx) ?: _playbackState.value.currentSong
                    val rawPos = player.currentPosition
                    val livePos = if (rawPos >= 0L && rawPos != C.TIME_UNSET) {
                        rawPos
                    } else {
                        maxOf(currentPositionMs, _playbackPositionMs.value, _playbackState.value.positionMs)
                    }
                    val rawDur = player.duration
                    val liveDur = when {
                        rawDur > 0L && rawDur != C.TIME_UNSET -> rawDur
                        _playbackState.value.durationMs > 0L -> _playbackState.value.durationMs
                        resolvedSong != null && resolvedSong.durationMs > 0L -> resolvedSong.durationMs
                        else -> 0L
                    }
                    val effectivelyPlaying = if (isFadingOutToPause) {
                        false
                    } else {
                        player.isPlaying || (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE)
                    }
                    currentPositionMs = livePos
                    _playbackPositionMs.value = livePos
                    _playbackState.value = _playbackState.value.copy(
                        currentSong = resolvedSong,
                        queueIndex = if (resolvedIdx >= 0) resolvedIdx else _playbackState.value.queueIndex,
                        positionMs = livePos,
                        durationMs = liveDur,
                        isPlaying = effectivelyPlaying
                    )
                    if (effectivelyPlaying && progressUpdateJob?.isActive != true) {
                        startProgressTracker()
                    }
                } catch (_: Throwable) {}
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                syncBlock()
            } else {
                scope.launch(Dispatchers.Main.immediate) { syncBlock() }
            }
        } else {
            ensureBackgroundNotification()
        }
    }

    fun ensureBackgroundNotification() {
        try {
            val hasSong = _playbackState.value.currentSong != null || player.mediaItemCount > 0
            if (!hasSong) return
            startMusicPlaybackService(MusicPlaybackService.ACTION_ENSURE_BACKGROUND_NOTIFICATION)
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
        } catch (_: Throwable) {}
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        val currentQueue = _playbackState.value.queue.toMutableList()
        if (fromIndex !in currentQueue.indices || toIndex !in currentQueue.indices || fromIndex == toIndex) return
        val castingNow = isCastPlaybackActive
        val prevIndex = _playbackState.value.queueIndex
        val movedItem = currentQueue.removeAt(fromIndex)
        currentQueue.add(toIndex, movedItem)
        originalQueue = currentQueue

        try {
            if (fromIndex < player.mediaItemCount && toIndex < player.mediaItemCount) {
                player.moveMediaItem(fromIndex, toIndex)
            }
            if (castingNow) {
                player.playWhenReady = false
                player.pause()
            }
        } catch (_: Exception) {}

        val newQueueIndex = if (castingNow) {
            when {
                prevIndex == fromIndex -> toIndex
                fromIndex < prevIndex && toIndex >= prevIndex -> (prevIndex - 1).coerceIn(currentQueue.indices)
                fromIndex > prevIndex && toIndex <= prevIndex -> (prevIndex + 1).coerceIn(currentQueue.indices)
                else -> prevIndex.coerceIn(currentQueue.indices)
            }
        } else {
            player.currentMediaItemIndex
        }
        _playbackState.value = _playbackState.value.copy(
            queue = currentQueue,
            queueIndex = newQueueIndex,
            currentSong = currentQueue.getOrNull(newQueueIndex) ?: _playbackState.value.currentSong
        )
        if (castingNow) {
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
    }

    fun persistPlaybackStateNow() {
        try {
            if (jamPlaybackActive || _playbackState.value.sourceContext == "JAM") return
            val state = _playbackState.value
            val queue = state.queue
            if (queue.isEmpty()) return
            val isOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            val castingNow = isCastPlaybackActive
            val safeQueueIndex = if (!castingNow && isOnMain && player.currentMediaItemIndex in queue.indices) {
                player.currentMediaItemIndex
            } else {
                state.queueIndex.coerceIn(queue.indices)
            }
            val curSong = queue.getOrNull(safeQueueIndex) ?: state.currentSong ?: queue.first()
            val posMs = if (castingNow) {
                currentPositionMs.coerceAtLeast(0L)
            } else if (isOnMain) {
                val p = player.currentPosition
                if (p >= 0L && p != C.TIME_UNSET) p else state.positionMs.coerceAtLeast(0L)
            } else {
                _playbackPositionMs.value.coerceAtLeast(state.positionMs.coerceAtLeast(0L))
            }
            val songDur = when {
                curSong.durationMs > 0L -> curSong.durationMs
                isOnMain && player.duration > 0L && player.duration != C.TIME_UNSET -> player.duration
                else -> state.durationMs.coerceAtLeast(0L)
            }
            val queueIds = queue.map { it.id }
            userPreferences.saveLastPlaybackStateSync(
                songId = curSong.id,
                position = posMs,
                queueIds = queueIds,
                queueIndex = safeQueueIndex,
                duration = songDur
            )
            scope.launch(Dispatchers.IO) {
                try {
                    userPreferences.saveLastPlaybackState(
                        songId = curSong.id,
                        position = posMs,
                        queueIds = queueIds,
                        queueIndex = safeQueueIndex,
                        duration = songDur
                    )
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun updateQueueOrder(newQueue: List<Song>) {
        if (newQueue.isEmpty()) return
        val castingNow = isCastPlaybackActive
        originalQueue = newQueue

        val currentSong = _playbackState.value.currentSong
        val currentQueue = _playbackState.value.queue
        val isCurrentlyPlaying = if (castingNow) {
            _playbackState.value.isPlaying
        } else {
            player.isPlaying || _playbackState.value.isPlaying
        }

        val playerMediaIndex = if (castingNow) {
            _playbackState.value.queueIndex
        } else {
            player.currentMediaItemIndex
        }

        fun tagQueue(q: List<Song>): List<Pair<Long, Int>> {
            val map = mutableMapOf<Long, Int>()
            return q.map { s ->
                val count = map.getOrDefault(s.id, 0)
                map[s.id] = count + 1
                Pair(s.id, count)
            }
        }

        val currentTagged = tagQueue(currentQueue)
        val newTagged = tagQueue(newQueue)

        val currentToken = if (playerMediaIndex in currentTagged.indices) currentTagged[playerMediaIndex] else null
        val tokenNewIndex = if (currentToken != null) newTagged.indexOf(currentToken) else -1

        val newIndex = if (tokenNewIndex >= 0) {
            tokenNewIndex
        } else if (playerMediaIndex in newQueue.indices && currentSong != null && newQueue[playerMediaIndex].id == currentSong.id) {
            playerMediaIndex
        } else if (currentSong != null) {
            val idx = newQueue.indexOfFirst { it.id == currentSong.id }
            if (idx >= 0) idx else 0
        } else 0

        _playbackState.value = _playbackState.value.copy(
            queue = newQueue,
            queueIndex = newIndex,
            currentSong = newQueue.getOrNull(newIndex) ?: currentSong,
            isPlaying = isCurrentlyPlaying
        )

        try {
            val currentCounts = currentQueue.groupingBy { it.id }.eachCount()
            val newCounts = newQueue.groupingBy { it.id }.eachCount()
            val isSameMultiset = (player.mediaItemCount == currentQueue.size &&
                    currentQueue.size == newQueue.size &&
                    currentCounts == newCounts)

            if (isSameMultiset) {
                val firstDiff = currentTagged.indices.firstOrNull { currentTagged[it] != newTagged[it] }
                val lastDiff = currentTagged.indices.lastOrNull { currentTagged[it] != newTagged[it] }

                if (firstDiff != null && lastDiff != null && firstDiff < lastDiff) {
                    val isSingleMoveDown = currentTagged[firstDiff] == newTagged[lastDiff] &&
                        (firstDiff until lastDiff).all { i -> currentTagged[i + 1] == newTagged[i] }
                    val isSingleMoveUp = currentTagged[lastDiff] == newTagged[firstDiff] &&
                        (firstDiff until lastDiff).all { i -> currentTagged[i] == newTagged[i + 1] }

                    when {
                        isSingleMoveDown -> {
                            player.moveMediaItem(firstDiff, lastDiff)
                        }
                        isSingleMoveUp -> {
                            player.moveMediaItem(lastDiff, firstDiff)
                        }
                        else -> {
                            val currentTaggedMutable = currentTagged.toMutableList()
                            for (targetIdx in newTagged.indices) {
                                val targetToken = newTagged[targetIdx]
                                val currIdx = currentTaggedMutable.indexOf(targetToken)
                                if (currIdx != -1 && currIdx != targetIdx) {
                                    currentTaggedMutable.removeAt(currIdx)
                                    currentTaggedMutable.add(targetIdx, targetToken)
                                    player.moveMediaItem(currIdx, targetIdx)
                                }
                            }
                        }
                    }
                }
                if (castingNow) {
                    player.playWhenReady = false
                    player.pause()
                }
            } else {
                val currentPos = if (castingNow) {
                    currentPositionMs
                } else if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) {
                    player.currentPosition
                } else {
                    _playbackState.value.positionMs
                }
                val mediaItems = newQueue.map { buildMediaItem(it) }
                val safeIndex = newIndex.coerceIn(mediaItems.indices)
                player.setMediaItems(mediaItems, safeIndex, currentPos)
                player.prepare()
                if (castingNow) {
                    player.playWhenReady = false
                    player.pause()
                } else if (isCurrentlyPlaying) {
                    player.playWhenReady = true
                    player.play()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating player media items during queue reorder", e)
        }

        val finalQueueIndex = if (castingNow) newIndex else player.currentMediaItemIndex
        if (finalQueueIndex in newQueue.indices) {
            _playbackState.value = _playbackState.value.copy(
                queueIndex = finalQueueIndex,
                currentSong = newQueue[finalQueueIndex],
                isPlaying = isCurrentlyPlaying
            )
        }

        if (castingNow) {
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
        if (finalQueueIndex in newQueue.indices) {
            triggerQueueLoudnessAnalysis(newQueue, finalQueueIndex)
        }
    }

    fun removeFromQueue(index: Int) {
        val currentQueue = _playbackState.value.queue.toMutableList()
        if (index !in currentQueue.indices) return
        if (currentQueue.size == 1) {
            captureActiveQueueSnapshotIfNeeded(
                incomingSongs = emptyList(),
                incomingWillShuffle = false,
                incomingSourceContext = ""
            )
        }
        val castingNow = isCastPlaybackActive
        val wasPlaying = _playbackState.value.isPlaying
        val oldIndex = _playbackState.value.queueIndex

        currentQueue.removeAt(index)
        try {
            if (index in 0 until player.mediaItemCount) {
                player.removeMediaItem(index)
            }
            if (castingNow) {
                player.playWhenReady = false
                player.pause()
            }
        } catch (_: Exception) {}

        if (castingNow) {
            if (currentQueue.isEmpty()) {
                _playbackState.value = _playbackState.value.copy(
                    queue = emptyList(),
                    queueIndex = -1,
                    currentSong = null,
                    isPlaying = false
                )
                com.example.cast.CastManager.activeInstance?.setRemotePlayState(false)
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            } else if (index == oldIndex) {
                val targetIdx = index.coerceAtMost(currentQueue.lastIndex)
                _playbackState.value = _playbackState.value.copy(
                    queue = currentQueue,
                    queueIndex = targetIdx,
                    currentSong = currentQueue.getOrNull(targetIdx),
                    isPlaying = wasPlaying
                )
                if (wasPlaying) {
                    val nextSong = selectQueueIndexForRemoteCast(targetIdx)
                    if (nextSong != null) {
                        com.example.cast.CastManager.activeInstance?.castSong(nextSong, 0L, queueIndex = targetIdx)
                    }
                } else {
                    com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
                }
            } else {
                val newIdx = if (index < oldIndex) {
                    (oldIndex - 1).coerceIn(currentQueue.indices)
                } else {
                    oldIndex.coerceIn(currentQueue.indices)
                }
                _playbackState.value = _playbackState.value.copy(
                    queue = currentQueue,
                    queueIndex = newIdx,
                    currentSong = currentQueue.getOrNull(newIdx),
                    isPlaying = wasPlaying
                )
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            persistPlaybackStateNow()
            return
        }

        val newQueueIndex = player.currentMediaItemIndex
        val newCurrentSong = if (currentQueue.isNotEmpty()) currentQueue.getOrNull(newQueueIndex) else null

        _playbackState.value = _playbackState.value.copy(
            queue = currentQueue,
            queueIndex = if (currentQueue.isNotEmpty()) newQueueIndex else -1,
            currentSong = newCurrentSong,
            isPlaying = if (currentQueue.isEmpty()) false else player.isPlaying
        )
        if (newCurrentSong != null && newQueueIndex in currentQueue.indices) {
            applyTrackToNormalizers(newCurrentSong)
            triggerQueueLoudnessAnalysis(currentQueue, newQueueIndex)
        } else {
            queueLoudnessAnalyzer.cancel()
            updateNormalizationStatus()
        }
        persistPlaybackStateNow()
    }

    /**
     * Stops active audio playback, clears the Up-Next queue, dismisses the mini-player,
     * and synchronizes media notifications and launcher widgets cleanly.
     */
    fun stopAndClearQueue() {
        captureActiveQueueSnapshotIfNeeded(
            incomingSongs = emptyList(),
            incomingWillShuffle = false,
            incomingSourceContext = ""
        )
        cancelZeroVolumeTimers()
        audioFocusManager.cancelPendingResume()
        isFadingOutToPause = false
        isAudioFocusDucked = false
        wasPausedByZeroVolume = false
        cancelCrossfade(resetVolume = true)
        fadeJob?.cancel()
        fadeJob = null
        try {
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
            player.volume = transitionTargetVolume()
        } catch (_: Exception) {}
        currentPositionMs = 0L
        _playbackPositionMs.value = 0L
        _playbackState.value = _playbackState.value.copy(
            currentSong = null,
            queue = emptyList(),
            queueIndex = -1,
            isPlaying = false,
            positionMs = 0L,
            durationMs = 0L
        )
        if (isCastPlaybackActive) {
            com.example.cast.CastManager.activeInstance?.setRemotePlayState(false)
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, false)
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
    }

    fun removeDuplicatesFromQueue(): Int {
        val currentQueue = _playbackState.value.queue
        if (currentQueue.size <= 1) return 0

        val currentIndex = _playbackState.value.queueIndex.coerceIn(0, currentQueue.lastIndex)
        val activeSong = currentQueue.getOrNull(currentIndex) ?: _playbackState.value.currentSong

        val seenIds = mutableSetOf<Long>()
        val seenPaths = mutableSetOf<String>()
        val seenMeta = mutableSetOf<String>()

        fun isDuplicate(s: Song): Boolean {
            val hasSeenId = s.id > 0 && seenIds.contains(s.id)
            val hasSeenPath = s.path.isNotBlank() && seenPaths.contains(s.path)
            val metaKey = "${s.displayTitle.lowercase().trim()}___${s.displayArtist.lowercase().trim()}"
            val hasSeenMeta = metaKey.isNotBlank() && seenMeta.contains(metaKey)
            return hasSeenId || hasSeenPath || hasSeenMeta
        }

        fun registerSong(s: Song) {
            if (s.id > 0) seenIds.add(s.id)
            if (s.path.isNotBlank()) seenPaths.add(s.path)
            val metaKey = "${s.displayTitle.lowercase().trim()}___${s.displayArtist.lowercase().trim()}"
            if (metaKey.isNotBlank()) seenMeta.add(metaKey)
        }

        val newQueue = mutableListOf<Song>()
        var removedCount = 0
        var newCurrentIndex = 0

        val activeMetaKey = activeSong?.let { "${it.displayTitle.lowercase().trim()}___${it.displayArtist.lowercase().trim()}" }

        for (i in currentQueue.indices) {
            val song = currentQueue[i]
            if (i == currentIndex) {
                newCurrentIndex = newQueue.size
                newQueue.add(song)
                registerSong(song)
            } else {
                val isDupOfActive = activeSong != null && (
                    (song.id > 0 && song.id == activeSong.id) ||
                    (song.path.isNotBlank() && song.path == activeSong.path) ||
                    ("${song.displayTitle.lowercase().trim()}___${song.displayArtist.lowercase().trim()}" == activeMetaKey)
                )
                if (isDupOfActive || isDuplicate(song)) {
                    removedCount++
                } else {
                    newQueue.add(song)
                    registerSong(song)
                }
            }
        }

        if (removedCount > 0) {
            val castingNow = isCastPlaybackActive
            val currentPosition = if (castingNow) currentPositionMs else player.currentPosition
            val isCurrentlyPlaying = if (castingNow) {
                _playbackState.value.isPlaying
            } else {
                player.isPlaying || _playbackState.value.isPlaying
            }

            val mediaItems = newQueue.map { buildMediaItem(it) }
            try {
                player.setMediaItems(mediaItems, newCurrentIndex, currentPosition)
                player.prepare()
                if (castingNow) {
                    // Never start local phone audio when cleaning queue duplicates during active casting
                    player.playWhenReady = false
                    player.pause()
                } else if (isCurrentlyPlaying) {
                    player.play()
                }
            } catch (_: Exception) {}

            originalQueue = newQueue
            _playbackState.value = _playbackState.value.copy(
                queue = newQueue,
                queueIndex = newCurrentIndex,
                currentSong = newQueue.getOrNull(newCurrentIndex),
                isPlaying = isCurrentlyPlaying
            )
            if (castingNow) {
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            persistPlaybackStateNow()
        }

        return removedCount
    }

    fun playNext(song: Song) {
        playNext(listOf(song))
    }

    fun playNext(songs: List<Song>) {
        if (jamPlaybackActive) return
        if (songs.isEmpty()) return
        val castingNow = isCastPlaybackActive
        val currentQueue = _playbackState.value.queue.toMutableList()
        val currentIndex = if (castingNow && _playbackState.value.queueIndex in currentQueue.indices) {
            _playbackState.value.queueIndex
        } else if (player.currentMediaItemIndex in currentQueue.indices) {
            player.currentMediaItemIndex
        } else if (_playbackState.value.queueIndex in currentQueue.indices) {
            _playbackState.value.queueIndex
        } else {
            -1
        }
        val insertIndex = if (currentQueue.isEmpty()) {
            0
        } else if (currentIndex >= 0) {
            (currentIndex + 1).coerceAtMost(currentQueue.size)
        } else {
            currentQueue.size
        }

        currentQueue.addAll(insertIndex, songs)
        val mediaItems = songs.map { buildMediaItem(it) }
        if (insertIndex in 0..player.mediaItemCount) {
            player.addMediaItems(insertIndex, mediaItems)
        } else {
            player.addMediaItems(mediaItems)
        }

        if (originalQueue.isNotEmpty()) {
            val newOriginal = originalQueue.toMutableList()
            val origIndex = if (currentIndex in originalQueue.indices && _playbackState.value.currentSong != null && originalQueue[currentIndex].id == _playbackState.value.currentSong?.id) {
                currentIndex
            } else if (_playbackState.value.currentSong != null) {
                val found = newOriginal.indexOfFirst { it.id == _playbackState.value.currentSong?.id }
                if (found >= 0) found else newOriginal.size
            } else {
                newOriginal.size
            }
            val origInsert = (origIndex + 1).coerceIn(0, newOriginal.size)
            newOriginal.addAll(origInsert, songs)
            originalQueue = newOriginal
        } else {
            originalQueue = currentQueue
        }

        val activeIndex = if (castingNow) {
            currentIndex.coerceAtLeast(0).coerceIn(currentQueue.indices)
        } else {
            player.currentMediaItemIndex.takeIf { it in currentQueue.indices } ?: currentIndex.coerceAtLeast(0)
        }
        _playbackState.value = _playbackState.value.copy(
            queue = currentQueue,
            queueIndex = activeIndex,
            currentSong = currentQueue.getOrNull(activeIndex) ?: _playbackState.value.currentSong
        )
        if (castingNow) {
            player.playWhenReady = false
            player.pause()
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        persistPlaybackStateNow()
        triggerQueueLoudnessAnalysis(currentQueue, activeIndex)
        if (!castingNow) {
            if (currentQueue.size == songs.size && player.isPlaying) {
                player.prepare()
                player.play()
            } else if (currentQueue.size == songs.size) {
                player.prepare()
            }
        }
    }

    fun addToQueue(song: Song) {
        addToQueue(listOf(song))
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val castingNow = isCastPlaybackActive
        val currentQueue = _playbackState.value.queue.toMutableList()
        val insertAtTop = addToQueuePosition.equals("TOP_NEXT", ignoreCase = true)
        val currentIndex = if (castingNow && _playbackState.value.queueIndex in currentQueue.indices) {
            _playbackState.value.queueIndex
        } else if (player.currentMediaItemIndex in currentQueue.indices) {
            player.currentMediaItemIndex
        } else if (_playbackState.value.queueIndex in currentQueue.indices) {
            _playbackState.value.queueIndex
        } else {
            -1
        }

        val insertIndex = if (insertAtTop && currentIndex >= 0 && _playbackState.value.currentSong != null) {
            (currentIndex + 1).coerceAtMost(currentQueue.size)
        } else {
            currentQueue.size
        }

        if (insertIndex in 0..currentQueue.size) {
            currentQueue.addAll(insertIndex, songs)
        } else {
            currentQueue.addAll(songs)
        }

        val mediaItems = songs.map { buildMediaItem(it) }
        if (insertIndex in 0 until player.mediaItemCount) {
            player.addMediaItems(insertIndex, mediaItems)
        } else {
            player.addMediaItems(mediaItems)
        }

        if (originalQueue.isNotEmpty()) {
            val newOriginal = originalQueue.toMutableList()
            val origIndex = if (currentIndex in originalQueue.indices && _playbackState.value.currentSong != null && originalQueue[currentIndex].id == _playbackState.value.currentSong?.id) {
                currentIndex
            } else if (_playbackState.value.currentSong != null) {
                val found = newOriginal.indexOfFirst { it.id == _playbackState.value.currentSong?.id }
                if (found >= 0) found else newOriginal.size
            } else {
                newOriginal.size
            }
            if (insertAtTop && origIndex in newOriginal.indices) {
                newOriginal.addAll((origIndex + 1).coerceIn(0, newOriginal.size), songs)
            } else {
                newOriginal.addAll(songs)
            }
            originalQueue = newOriginal
        } else {
            originalQueue = currentQueue
        }

        val activeIndex = if (castingNow) {
            currentIndex.coerceAtLeast(0).coerceIn(currentQueue.indices)
        } else {
            player.currentMediaItemIndex.takeIf { it in currentQueue.indices } ?: currentIndex.coerceAtLeast(0)
        }
        _playbackState.value = _playbackState.value.copy(
            queue = currentQueue,
            queueIndex = activeIndex,
            currentSong = currentQueue.getOrNull(activeIndex) ?: _playbackState.value.currentSong
        )
        if (castingNow) {
            player.playWhenReady = false
            player.pause()
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        persistPlaybackStateNow()
        triggerQueueLoudnessAnalysis(currentQueue, activeIndex)
        if (!castingNow) {
            if (currentQueue.size == songs.size && player.isPlaying) {
                player.prepare()
                player.play()
            } else if (currentQueue.size == songs.size) {
                player.prepare()
            }
        }
    }

    fun restorePlaybackState(songs: List<Song>, startIndex: Int = 0, startPositionMs: Long = 0L, fallbackDurationMs: Long = 0L) {
        if (songs.isEmpty()) return
        if (_playbackState.value.queue.isNotEmpty() && !isRestoringPlayback) {
            captureActiveQueueSnapshotIfNeeded(
                incomingSongs = songs,
                incomingWillShuffle = false,
                incomingSourceContext = _playbackState.value.sourceContext
            )
        }
        originalQueue = songs
        val actualIndex = startIndex.coerceIn(songs.indices)
        val safePos = startPositionMs.coerceAtLeast(0L)
        val rawSong = songs[actualIndex]
        val reliableDur = if (rawSong.durationMs > 0L) rawSong.durationMs else (if (fallbackDurationMs > 0L) fallbackDurationMs else _playbackState.value.durationMs)
        val song = if (rawSong.durationMs <= 0L && reliableDur > 0L) rawSong.copy(durationMs = reliableDur) else rawSong

        isRestoringPlayback = true
        currentPositionMs = safePos
        _playbackPositionMs.value = safePos
        originalQueue = songs

        val useShuffle = alwaysShuffleMode || _playbackState.value.isShuffleEnabled
        _playbackState.value = _playbackState.value.copy(
            isShuffleEnabled = useShuffle,
            queue = songs,
            queueIndex = actualIndex,
            currentSong = song,
            positionMs = safePos,
            durationMs = reliableDur,
            isPlaying = false,
            playbackError = null,
            songRepeatTargetSongId = null,
            songRepeatRemainingCount = 0,
            queuedSongRepeatCounts = emptyMap()
        )

        player.playWhenReady = false
        val mediaItems = songs.map { buildMediaItem(it) }
        player.setMediaItems(mediaItems, actualIndex, safePos)
        player.prepare()
        player.pause()
        player.playWhenReady = false
        player.volume = 1.0f
        applyTrackToNormalizers(song)
        triggerQueueLoudnessAnalysis(songs, actualIndex)
        isRestoringPlayback = false
        notifyLiveMetadataChanged()
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
    }

    fun setRepeatMode(mode: Int) {
        if (jamPlaybackActive && !applyingJamSnapshot) return
        val safeMode = when (mode) {
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }

        preSongRepeatMode = null
        when (safeMode) {
            Player.REPEAT_MODE_ONE -> {
                if (!isCrossfadeTransitioning && crossfadeJob?.isActive == true) {
                    cancelCrossfade(resetVolume = true)
                } else {
                    hasTriggeredCrossfadeTransition = false
                }
                val currentSong = _playbackState.value.currentSong
                repeatOneTargetSongId = currentSong?.id
                repeatOneRemainingPlays = 1
                player.repeatMode = Player.REPEAT_MODE_ONE
            }
            Player.REPEAT_MODE_ALL -> {
                repeatOneTargetSongId = null
                repeatOneRemainingPlays = 0
                player.repeatMode = Player.REPEAT_MODE_ALL
            }
            else -> {
                repeatOneTargetSongId = null
                repeatOneRemainingPlays = 0
                player.repeatMode = Player.REPEAT_MODE_OFF
            }
        }

        _playbackState.value = _playbackState.value.copy(
            repeatMode = safeMode,
            songRepeatTargetSongId = if (safeMode == Player.REPEAT_MODE_ONE) repeatOneTargetSongId else null,
            songRepeatRemainingCount = if (safeMode == Player.REPEAT_MODE_ONE) repeatOneRemainingPlays else 0
        )
        // Session-only single-song repeat (REPEAT_MODE_ONE) must not persist across app close/reopen.
        val persistedRepeatMode = if (safeMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else safeMode
        scope.launch {
            try {
                userPreferences.setRepeatMode(persistedRepeatMode)
            } catch (_: Exception) {}
        }
        if (isCastPlaybackActive) {
            com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
    }

    fun setSongRepeatCount(song: Song, repeatCount: Int) {
        if (jamPlaybackActive && !applyingJamSnapshot) return
        val clampedCount = repeatCount.coerceIn(0, 10)
        val currentState = _playbackState.value
        val currentSong = currentState.currentSong

        if (currentSong != null && song.id == currentSong.id) {
            val updatedQueued = currentState.queuedSongRepeatCounts - song.id
            if (clampedCount <= 0) {
                val restoreMode = (preSongRepeatMode ?: Player.REPEAT_MODE_OFF).let {
                    if (it == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else it
                }
                preSongRepeatMode = null
                repeatOneTargetSongId = null
                repeatOneRemainingPlays = 0
                player.repeatMode = restoreMode
                _playbackState.value = currentState.copy(
                    repeatMode = restoreMode,
                    songRepeatTargetSongId = null,
                    songRepeatRemainingCount = 0,
                    queuedSongRepeatCounts = updatedQueued
                )
            } else {
                if (!isCrossfadeTransitioning && crossfadeJob?.isActive == true) {
                    cancelCrossfade(resetVolume = true)
                } else {
                    hasTriggeredCrossfadeTransition = false
                }
                if (currentState.repeatMode != Player.REPEAT_MODE_ONE) {
                    preSongRepeatMode = currentState.repeatMode
                }
                repeatOneTargetSongId = song.id
                repeatOneRemainingPlays = clampedCount
                player.repeatMode = Player.REPEAT_MODE_ONE
                _playbackState.value = currentState.copy(
                    repeatMode = Player.REPEAT_MODE_ONE,
                    songRepeatTargetSongId = song.id,
                    songRepeatRemainingCount = clampedCount,
                    queuedSongRepeatCounts = updatedQueued
                )
            }
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        } else {
            val updatedQueued = if (clampedCount <= 0) {
                currentState.queuedSongRepeatCounts - song.id
            } else {
                currentState.queuedSongRepeatCounts + (song.id to clampedCount)
            }
            _playbackState.value = currentState.copy(queuedSongRepeatCounts = updatedQueued)
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            }
        }
    }

    fun getSongRepeatCountFor(songId: Long): Int {
        val state = _playbackState.value
        return when {
            state.currentSong?.id == songId && repeatOneRemainingPlays > 0 -> repeatOneRemainingPlays
            else -> state.queuedSongRepeatCounts[songId] ?: 0
        }
    }

    fun turnRepeatOneOff() {
        val restoreMode = preSongRepeatMode ?: Player.REPEAT_MODE_OFF
        val finalMode = if (restoreMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else restoreMode
        preSongRepeatMode = null
        hasTriggeredCrossfadeTransition = false
        if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE ||
            player.repeatMode == Player.REPEAT_MODE_ONE ||
            repeatOneRemainingPlays > 0 ||
            repeatOneTargetSongId != null
        ) {
            repeatOneTargetSongId = null
            repeatOneRemainingPlays = 0
            player.repeatMode = finalMode
            _playbackState.value = _playbackState.value.copy(
                repeatMode = finalMode,
                songRepeatTargetSongId = null,
                songRepeatRemainingCount = 0
            )
            if (isCastPlaybackActive) {
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        }
    }

    fun clearSessionRepeatOnAppClose() {
        preSongRepeatMode = null
        repeatOneTargetSongId = null
        repeatOneRemainingPlays = 0
        hasTriggeredCrossfadeTransition = false
        val state = _playbackState.value
        val needsReset = state.repeatMode == Player.REPEAT_MODE_ONE ||
            player.repeatMode == Player.REPEAT_MODE_ONE ||
            state.songRepeatTargetSongId != null ||
            state.songRepeatRemainingCount > 0 ||
            state.queuedSongRepeatCounts.isNotEmpty()
        if (needsReset) {
            val nextMode = if (state.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else state.repeatMode
            if (player.repeatMode == Player.REPEAT_MODE_ONE) {
                try { player.repeatMode = nextMode } catch (_: Exception) {}
            }
            _playbackState.value = state.copy(
                repeatMode = nextMode,
                songRepeatTargetSongId = null,
                songRepeatRemainingCount = 0,
                queuedSongRepeatCounts = emptyMap()
            )
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        }
        scope.launch {
            try {
                if (userPreferences.getRepeatModeSync() == Player.REPEAT_MODE_ONE) {
                    userPreferences.setRepeatMode(Player.REPEAT_MODE_OFF)
                }
            } catch (_: Exception) {}
        }
    }

    fun removeSongFromQueueById(songId: Long) {
        val currentQueue = _playbackState.value.queue
        val indicesToRemove = currentQueue.mapIndexedNotNull { index, song ->
            if (song.id == songId) index else null
        }.reversed()

        indicesToRemove.forEach { index ->
            removeFromQueue(index)
        }
    }

    var alwaysShuffleMode: Boolean = false
        set(value) {
            val changed = field != value
            field = value
            if (changed && _playbackState.value.queue.isEmpty() && _playbackState.value.isShuffleEnabled != value) {
                _playbackState.value = _playbackState.value.copy(isShuffleEnabled = value)
                try {
                    updateNotificationLayout()
                    com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                } catch (_: Throwable) {}
            }
        }

    @Volatile
    var smartQueueEnabled: Boolean = false

    @Volatile
    private var cachedListeningProfile: SmartShuffleEngine.ListeningProfile = SmartShuffleEngine.ListeningProfile.EMPTY

    @Volatile
    private var lastListeningProfileRefreshMs: Long = 0L

    private var smartProfileRefreshJob: Job? = null

    fun refreshSmartShuffleProfileAsync(force: Boolean = false) {
        if (!smartQueueEnabled && !force) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastListeningProfileRefreshMs) < 120_000L && cachedListeningProfile.totalHistoryEvents > 0) {
            return
        }
        if (smartProfileRefreshJob?.isActive == true && !force) return
        smartProfileRefreshJob = scope.launch(Dispatchers.IO) {
            try {
                val db = com.example.data.local.AppDatabase.getInstance(context)
                val history = db.historyDao().getHistoryBatchOnce(600)
                val songs = db.songDao().getAllSongs().firstOrNull()?.map { it.toDomainModel() } ?: emptyList()
                cachedListeningProfile = SmartShuffleEngine.buildListeningProfile(
                    songs = songs,
                    history = history,
                    nowMs = System.currentTimeMillis()
                )
                lastListeningProfileRefreshMs = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.w(TAG, "SmartShuffle profile refresh skipped: ${e.message}")
            }
        }
    }

    private fun buildShuffledQueue(songs: List<Song>, anchorSong: Song?): List<Song> {
        if (songs.size <= 1) return songs
        return if (smartQueueEnabled) {
            refreshSmartShuffleProfileAsync(force = false)
            SmartShuffleEngine.reorderQueue(
                songs = songs,
                anchorSong = anchorSong,
                profile = cachedListeningProfile
            )
        } else {
            if (anchorSong != null) {
                val anchorIdx = songs.indexOfFirst { it.id == anchorSong.id }
                if (anchorIdx >= 0) {
                    val locked = songs[anchorIdx]
                    val pool = songs.filterIndexed { index, _ -> index != anchorIdx }.shuffled()
                    listOf(locked) + pool
                } else {
                    songs.shuffled()
                }
            } else {
                songs.shuffled()
            }
        }
    }

    /**
     * When Smart Queue is enabled while a non-Jam queue is already shuffled, dynamically reorders
     * only the upcoming tracks without interrupting or restarting the currently playing song.
     */
    fun reorderUpcomingWithSmartShuffleIfActive() {
        if (!smartQueueEnabled || jamPlaybackActive) return
        scope.launch(Dispatchers.IO) {
            try {
                val db = com.example.data.local.AppDatabase.getInstance(context)
                val history = db.historyDao().getHistoryBatchOnce(600)
                val songs = db.songDao().getAllSongs().firstOrNull()?.map { it.toDomainModel() } ?: emptyList()
                val freshProfile = SmartShuffleEngine.buildListeningProfile(
                    songs = songs,
                    history = history,
                    nowMs = System.currentTimeMillis()
                )
                cachedListeningProfile = freshProfile
                lastListeningProfileRefreshMs = System.currentTimeMillis()

                withContext(Dispatchers.Main) {
                    val state = _playbackState.value
                    if (!smartQueueEnabled || jamPlaybackActive || !state.isShuffleEnabled) return@withContext
                    val queue = state.queue
                    val curIdx = state.queueIndex
                    if (curIdx !in queue.indices || curIdx >= queue.size - 2) return@withContext

                    val currentSong = queue[curIdx]
                    val playedPrefix = queue.subList(0, curIdx + 1)
                    val upcoming = queue.subList(curIdx + 1, queue.size)
                    val reorderedWithAnchor = SmartShuffleEngine.reorderQueue(
                        songs = listOf(currentSong) + upcoming,
                        anchorSong = currentSong,
                        profile = freshProfile
                    )
                    val reorderedUpcoming = if (reorderedWithAnchor.isNotEmpty() && reorderedWithAnchor.first().id == currentSong.id) {
                        reorderedWithAnchor.drop(1)
                    } else {
                        reorderedWithAnchor
                    }
                    if (reorderedUpcoming.size != upcoming.size) return@withContext

                    val updatedQueue = playedPrefix + reorderedUpcoming
                    _playbackState.value = _playbackState.value.copy(queue = updatedQueue)

                    val playerItemCount = player.mediaItemCount
                    val removeStart = (curIdx + 1).coerceAtMost(playerItemCount)
                    if (removeStart < playerItemCount) {
                        player.removeMediaItems(removeStart, playerItemCount)
                    }
                    val upcomingItems = reorderedUpcoming.map { buildMediaItem(it, loadArtworkBytes = false) }
                    if (upcomingItems.isNotEmpty()) {
                        player.addMediaItems(removeStart, upcomingItems)
                    }
                    persistPlaybackStateNow()
                    triggerQueueLoudnessAnalysis(updatedQueue, curIdx)
                }
            } catch (e: Exception) {
                Log.w(TAG, "SmartShuffle upcoming reorder skipped: ${e.message}")
            }
        }
    }

    fun jumpToQueueIndex(index: Int) {
        if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
            turnRepeatOneOff()
        }
        val queue = _playbackState.value.queue
        if (index in queue.indices) {
            if (isCastPlaybackActive) {
                val targetSong = selectQueueIndexForRemoteCast(index)
                if (targetSong != null) {
                    com.example.cast.CastManager.activeInstance?.castSong(targetSong, 0L, queueIndex = index)
                }
                persistPlaybackStateNow()
                return
            }
            val targetSong = queue[index]
            cancelCrossfade(resetVolume = true)
            currentPositionMs = 0L
            _playbackPositionMs.value = 0L
            _playbackState.value = _playbackState.value.copy(
                queueIndex = index,
                currentSong = targetSong,
                positionMs = 0L,
                durationMs = if (targetSong.durationMs > 0) targetSong.durationMs else _playbackState.value.durationMs,
                isPlaying = true,
                playbackError = null
            )
            fadeJob?.cancel()
            fadeJob = null
            player.volume = 1.0f
            if (player.mediaItemCount != queue.size) {
                val mediaItems = queue.map { buildMediaItem(it) }
                player.setMediaItems(mediaItems, index, 0L)
            } else {
                player.seekTo(index, 0L)
            }
            player.prepare()
            if (fadeInMs > 0) {
                playWithFade(fadeInMs)
            } else {
                play()
            }
            launchSongArtworkRefresh(targetSong)
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            persistPlaybackStateNow()
        }
    }

    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: String = "UNKNOWN",
        forceShuffle: Boolean? = null,
        startPlayback: Boolean = true,
        initialPositionMs: Long = 0L
    ) {
        if (jamPlaybackActive && sourceContext != "JAM") return
        if (songs.isEmpty()) return
        val willShuffle = if (sourceContext == "JAM") false else forceShuffle ?: (alwaysShuffleMode || _playbackState.value.isShuffleEnabled)
        if (sourceContext != "JAM") {
            captureActiveQueueSnapshotIfNeeded(
                incomingSongs = songs,
                incomingWillShuffle = willShuffle,
                incomingSourceContext = sourceContext
            )
        }
        cancelCrossfade(resetVolume = true)
        startMusicPlaybackService()
        fadeJob?.cancel()
        fadeJob = null
        player.volume = 1.0f

        currentSourceContext = sourceContext
        originalQueue = songs
        val targetIndex = startIndex.coerceIn(songs.indices)

        val useShuffle = if (sourceContext == "JAM") false else forceShuffle ?: (alwaysShuffleMode || _playbackState.value.isShuffleEnabled)

        val currentQueue = if (useShuffle) {
            if (forceShuffle == true && startIndex == 0) {
                buildShuffledQueue(songs, anchorSong = null)
            } else {
                buildShuffledQueue(songs, anchorSong = songs[targetIndex])
            }
        } else {
            songs
        }

        val actualIndex = if (useShuffle) 0 else targetIndex.coerceIn(currentQueue.indices)
        val selectedSongFromQueue = currentQueue.getOrNull(actualIndex) ?: songs[targetIndex]
        val safeInitialPos = initialPositionMs.coerceAtLeast(0L)

        currentPositionMs = safeInitialPos
        _playbackPositionMs.value = safeInitialPos
        _playbackState.value = _playbackState.value.copy(
            isShuffleEnabled = useShuffle,
            queue = currentQueue,
            queueIndex = actualIndex,
            currentSong = selectedSongFromQueue,
            positionMs = safeInitialPos,
            durationMs = selectedSongFromQueue.durationMs,
            isPlaying = startPlayback,
            playbackError = null,
            sourceContext = sourceContext,
            queuedSongRepeatCounts = emptyMap()
        )

        applyTrackToNormalizers(selectedSongFromQueue)
        triggerQueueLoudnessAnalysis(currentQueue, actualIndex)

        val mediaItems = currentQueue.map { s ->
            buildMediaItem(s, loadArtworkBytes = false)
        }
        if (mediaItems.isNotEmpty()) {
            player.setMediaItems(mediaItems, actualIndex, safeInitialPos)
            if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL) {
                player.repeatMode = Player.REPEAT_MODE_ALL
            } else if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
                turnRepeatOneOff()
            } else {
                player.repeatMode = Player.REPEAT_MODE_OFF
            }
            player.prepare()
            if (isCastPlaybackActive && sourceContext != "JAM") {
                // Keep local ExoPlayer strictly silenced while casting; route selected song to TV
                player.playWhenReady = false
                player.pause()
                stopProgressTracker()
                if (startPlayback) {
                    com.example.cast.CastManager.activeInstance?.castSong(selectedSongFromQueue, safeInitialPos, queueIndex = actualIndex)
                } else {
                    com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
                }
            } else if (startPlayback && effectiveFadeInMs > 0) {
                playWithFade(effectiveFadeInMs)
            } else if (startPlayback) {
                play()
            } else {
                player.playWhenReady = false
                player.pause()
            }
        }
        launchSongArtworkRefresh(selectedSongFromQueue)
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        if (sourceContext != "JAM") {
            persistPlaybackStateNow()
        }
    }

    var fadeInMs: Int = 1000
    var fadeOutMs: Int = 1000
    var fadeInOutMs: Int = 1000
        set(value) {
            field = value
            fadeInMs = value
            fadeOutMs = value
        }
    var crossfadeDurationSec: Int = 0
    @Volatile private var jamPlaybackActive: Boolean = false
    @Volatile private var jamCanPlayPause: Boolean = true
    @Volatile private var jamCanSkip: Boolean = true
    @Volatile private var jamCanSeek: Boolean = true
    @Volatile private var applyingJamSnapshot: Boolean = false
    @Volatile private var jamCommandHandler: ((JamPlaybackAction, Long) -> Unit)? = null
    private var jamRestoreGeneration = 0L
    private val effectiveCrossfadeDurationSec: Int
        get() = if (jamPlaybackActive) 0 else crossfadeDurationSec
    private val effectiveFadeInMs: Int
        get() = if (jamPlaybackActive) 0 else fadeInMs
    private val effectiveFadeOutMs: Int
        get() = if (jamPlaybackActive) 0 else fadeOutMs
    private val effectiveGaplessPlayback: Boolean
        get() = !jamPlaybackActive && gaplessPlayback

    /** Keeps local crossfade preferences intact while Jam playback uses server-led track changes. */
    fun setJamPlaybackActive(active: Boolean) {
        if (!active) {
            jamCommandHandler = null
            jamCanPlayPause = true
            jamCanSkip = true
            jamCanSeek = true
        }
        if (jamPlaybackActive == active) return
        jamPlaybackActive = active
        audioNormalizerProcessor.isSuspendedByJam = active
        crossfadeNormalizerProcessor.isSuspendedByJam = active
        runCatching {
            player.setSeekParameters(
                if (active) androidx.media3.exoplayer.SeekParameters.EXACT
                else androidx.media3.exoplayer.SeekParameters.DEFAULT
            )
        }
        if (active) {
            jamRestoreGeneration++
            fadeJob?.cancel()
            fadeJob = null
            cancelCrossfade(resetVolume = true)
            player.volume = transitionTargetVolume()
            queueLoudnessAnalyzer.cancel()
            activeAnalyzingTrackKey = null
        } else if (isNormalizeAudioEnabled && !_isEqualizerActiveForNormalization.value) {
            val st = _playbackState.value
            st.currentSong?.let { applyTrackToNormalizers(it) }
            triggerQueueLoudnessAnalysis(st.queue, st.queueIndex)
        }
        updateNormalizationStatus()
        notifyAvailableCommandsChanged()
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
    }

    /** Updates media-button, Bluetooth, and lockscreen permissions dynamically for the active Jam listener. */
    fun updateJamControlPermissions(canPlayPause: Boolean, canSkip: Boolean, canSeek: Boolean) {
        val changed = jamCanPlayPause != canPlayPause || jamCanSkip != canSkip || jamCanSeek != canSeek
        jamCanPlayPause = canPlayPause
        jamCanSkip = canSkip
        jamCanSeek = canSeek
        if (changed && jamPlaybackActive) {
            notifyAvailableCommandsChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
        }
    }

    fun setJamCommandHandler(handler: ((JamPlaybackAction, Long) -> Unit)?) {
        jamCommandHandler = handler
    }

    private fun dispatchJamCommand(action: JamPlaybackAction, value: Long = 0L): Boolean {
        if (!jamPlaybackActive || applyingJamSnapshot) return false
        jamCommandHandler?.invoke(action, value)
        return true
    }

    /** Applies authoritative Jam state locally without echoing it back as a user command. */
    fun applyJamPlaybackSnapshot(song: Song, positionMs: Long, isPlaying: Boolean, seekPosition: Boolean) {
        if (!jamPlaybackActive) return
        val wasApplying = applyingJamSnapshot
        applyingJamSnapshot = true
        try {
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.shuffleModeEnabled = false
            val safePos = positionMs.coerceAtLeast(0L)
            val songChanged = _playbackState.value.currentSong?.id != song.id || player.mediaItemCount == 0
            if (songChanged) {
                // Ultra-low-latency fast path for Jam track switches: load & start ExoPlayer immediately
                // before secondary artwork/notification/widget work to minimize inter-device audio lag.
                cancelCrossfade(resetVolume = true)
                fadeJob?.cancel()
                fadeJob = null
                player.volume = transitionTargetVolume()
                currentSourceContext = "JAM"
                originalQueue = listOf(song)
                applyTrackToNormalizers(song)
                val targetStartPos = if (seekPosition) safePos else 0L
                val mediaItem = buildMediaItem(song, loadArtworkBytes = false)
                runCatching {
                    player.setPlaybackParameters(androidx.media3.common.PlaybackParameters(1f, 1f))
                }
                player.setMediaItems(listOf(mediaItem), 0, targetStartPos)
                player.prepare()
                if (isPlaying) {
                    if (!audioFocusManager.hasAudioFocus) {
                        audioFocusManager.requestAudioFocus()
                    }
                    player.playWhenReady = true
                    player.play()
                    startProgressTracker()
                } else {
                    player.playWhenReady = false
                    player.pause()
                }
                currentPositionMs = targetStartPos
                _playbackPositionMs.value = targetStartPos
                _playbackState.value = _playbackState.value.copy(
                    isShuffleEnabled = false,
                    repeatMode = Player.REPEAT_MODE_OFF,
                    queue = listOf(song),
                    queueIndex = 0,
                    currentSong = song,
                    positionMs = targetStartPos,
                    durationMs = song.durationMs,
                    isPlaying = isPlaying,
                    playbackError = null,
                    sourceContext = "JAM",
                    queuedSongRepeatCounts = emptyMap()
                )
                startMusicPlaybackService()
                launchSongArtworkRefresh(song)
                updateNotificationLayout()
                MusicPlaybackService.instance?.triggerNotificationUpdate()
                com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            } else {
                _playbackState.value = _playbackState.value.copy(repeatMode = Player.REPEAT_MODE_OFF, isShuffleEnabled = false)
                runCatching {
                    if (player.playbackParameters.speed != 1f || player.playbackParameters.pitch != 1f) {
                        player.setPlaybackParameters(androidx.media3.common.PlaybackParameters(1f, 1f))
                    }
                }
                if (seekPosition) {
                    currentPositionMs = safePos
                    _playbackPositionMs.value = safePos
                    player.seekTo(safePos)
                }
                if (isPlaying) {
                    if (player.playbackState == Player.STATE_ENDED) {
                        currentPositionMs = safePos
                        _playbackPositionMs.value = safePos
                        player.seekTo(safePos)
                        player.prepare()
                    } else if (player.playbackState == Player.STATE_IDLE) {
                        player.prepare()
                    }
                    if (!player.isPlaying || !player.playWhenReady || !_playbackState.value.isPlaying) {
                        play()
                    }
                } else if (player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying) {
                    pause()
                }
            }
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    /**
     * Corrects local clock drift from server state without sending a seek command, writing to disk,
     * or triggering heavy widget/notification redraws that would stall audio sync.
     */
    fun seekJamPlayback(positionMs: Long) {
        if (!jamPlaybackActive) return
        val wasApplying = applyingJamSnapshot
        applyingJamSnapshot = true
        try {
            val safePos = positionMs.coerceAtLeast(0L)
            currentPositionMs = safePos
            _playbackPositionMs.value = safePos
            player.seekTo(safePos)
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    fun pauseJamPlayback() {
        if (!jamPlaybackActive) return
        val wasApplying = applyingJamSnapshot
        applyingJamSnapshot = true
        try {
            pause()
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    /** Rebuilds the pre-Jam local queue without persisting temporary Jam playback state. */
    fun restorePlaybackAfterJam(snapshot: PlaybackState?) {
        setJamPlaybackActive(false)
        cancelCrossfade(resetVolume = false)
        fadeJob?.cancel()
        fadeJob = null
        val saved = snapshot ?: PlaybackState()
        val generation = ++jamRestoreGeneration
        val restore = {
            if (generation == jamRestoreGeneration) restorePlaybackSnapshot(saved)
        }
        if ((player.isPlaying || player.playWhenReady) && fadeOutMs > 0) {
            performVolumeRampDown(fadeOutMs.coerceIn(0, 10000)) {
                player.playWhenReady = false
                player.pause()
                restore()
            }
        } else {
            player.playWhenReady = false
            player.pause()
            restore()
        }
    }

    private fun restorePlaybackSnapshot(saved: PlaybackState) {
        currentSourceContext = saved.sourceContext
        if (saved.queue.isEmpty()) {
            player.stop()
            player.clearMediaItems()
            currentPositionMs = 0L
            _playbackPositionMs.value = 0L
            _playbackState.value = saved.copy(currentSong = null, isPlaying = false, positionMs = 0L, durationMs = 0L, queue = emptyList(), queueIndex = -1)
            stopProgressTracker()
        } else {
            val index = saved.queueIndex.coerceIn(saved.queue.indices)
            val song = saved.queue[index]
            originalQueue = saved.queue
            player.setMediaItems(saved.queue.map { buildMediaItem(it, loadArtworkBytes = false) }, index, saved.positionMs.coerceAtLeast(0L))
            player.repeatMode = saved.repeatMode
            player.shuffleModeEnabled = false
            player.volume = if (saved.isPlaying && fadeInMs > 0) 0f else transitionTargetVolume()
            applyTrackToNormalizers(song)
            triggerQueueLoudnessAnalysis(saved.queue, index)
            _playbackState.value = saved.copy(currentSong = song, queueIndex = index, isPlaying = false)
            player.prepare()
            if (saved.isPlaying) {
                player.playWhenReady = true
                player.play()
                if (fadeInMs > 0) performVolumeRampUp(fadeInMs.coerceIn(0, 10000), startVolume = 0f)
                _playbackState.value = _playbackState.value.copy(isPlaying = true)
                startProgressTracker()
            } else {
                player.playWhenReady = false
                player.pause()
                _playbackState.value = _playbackState.value.copy(isPlaying = false)
                stopProgressTracker()
            }
            currentPositionMs = saved.positionMs.coerceAtLeast(0L)
            _playbackPositionMs.value = currentPositionMs
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
    }
    private var hasTriggeredCrossfadeTransition = false
    var gaplessPlayback: Boolean = true
    @Volatile
    var pauseOnZeroVolume: Boolean = true
    @Volatile
    var autoResumeOnVolumeIncrease: Boolean = true
    @Volatile
    var wasPausedByZeroVolume: Boolean = false

    private var lastObservedStreamVolume: Int = -1
    private var lastObservedStreamMuted: Boolean = false
    private var lastBroadcastMutedState: Boolean? = null
    private var mutedAtStreamVolume: Int = -1
    private var lastVolumeChangeTime: Long = 0L
    private var lastExplicitUserPlayAtMs: Long = -10_000L
    private var suppressAutoPauseUntilNonZeroVolume: Boolean = false
    private var zeroVolumeVerifyJob: Job? = null
    private var zeroVolumeResumeMonitorJob: Job? = null

    private fun currentMusicStreamVolume(): Int = try {
        audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: -1
    } catch (_: Throwable) {
        -1
    }

    private fun isMusicStreamMuted(): Boolean = try {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            audioManager?.isStreamMute(android.media.AudioManager.STREAM_MUSIC) == true
        } else {
            false
        }
    } catch (_: Throwable) {
        false
    }

    private fun syncLastObservedVolumeState() {
        val streamVol = currentMusicStreamVolume()
        if (streamVol >= 0) {
            lastObservedStreamVolume = streamVol
        }
        lastObservedStreamMuted = isMusicStreamMuted()
    }

    private fun cancelZeroVolumeTimers() {
        zeroVolumeVerifyJob?.cancel()
        zeroVolumeVerifyJob = null
        zeroVolumeResumeMonitorJob?.cancel()
        zeroVolumeResumeMonitorJob = null
    }

    private fun startZeroVolumeResumeMonitor() {
        if (!wasPausedByZeroVolume || !autoResumeOnVolumeIncrease || isCastPlaybackActive) {
            zeroVolumeResumeMonitorJob?.cancel()
            zeroVolumeResumeMonitorJob = null
            return
        }
        if (zeroVolumeResumeMonitorJob?.isActive == true) return
        zeroVolumeResumeMonitorJob = scope.launch(Dispatchers.Main) {
            try {
                while (wasPausedByZeroVolume && autoResumeOnVolumeIncrease && !isCastPlaybackActive) {
                    delay(400L)
                    if (!wasPausedByZeroVolume || !autoResumeOnVolumeIncrease || isCastPlaybackActive) break
                    val curVol = currentMusicStreamVolume()
                    val muted = isMusicStreamMuted() ||
                        (lastBroadcastMutedState == true && curVol == mutedAtStreamVolume)
                    if (curVol > 0 && !muted) {
                        if (lastBroadcastMutedState == true && curVol != mutedAtStreamVolume) {
                            lastBroadcastMutedState = false
                            mutedAtStreamVolume = -1
                        }
                        checkVolume(explicitVolume = curVol, fromBroadcast = false)
                        break
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (_: Throwable) {
            } finally {
                if (!wasPausedByZeroVolume || !autoResumeOnVolumeIncrease) {
                    zeroVolumeResumeMonitorJob = null
                }
            }
        }
    }

    fun checkVolume(
        explicitVolume: Int? = null,
        fromBroadcast: Boolean = false,
        explicitMuted: Boolean? = null
    ) {
        val runBlock = {
            try {
                evaluateZeroVolumeStateOnMain(
                    explicitVolume = explicitVolume,
                    fromBroadcast = fromBroadcast,
                    explicitMuted = explicitMuted
                )
            } catch (_: Exception) {}
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runBlock()
        } else {
            scope.launch(Dispatchers.Main) { runBlock() }
        }
    }

    private fun evaluateZeroVolumeStateOnMain(
        explicitVolume: Int?,
        fromBroadcast: Boolean,
        explicitMuted: Boolean?
    ) {
        if (isCastPlaybackActive) {
            cancelZeroVolumeTimers()
            wasPausedByZeroVolume = false
            return
        }

        val streamVol = currentMusicStreamVolume()
        val systemMuted = isMusicStreamMuted()
        if (explicitMuted != null) {
            lastBroadcastMutedState = explicitMuted
            mutedAtStreamVolume = if (explicitMuted) streamVol else -1
        } else if (systemMuted) {
            lastBroadcastMutedState = true
            mutedAtStreamVolume = streamVol
        } else if ((fromBroadcast && explicitVolume != null && explicitVolume > 0) ||
            (lastBroadcastMutedState == true && streamVol > 0 && mutedAtStreamVolume >= 0 && streamVol != mutedAtStreamVolume)
        ) {
            lastBroadcastMutedState = false
            mutedAtStreamVolume = -1
        }
        val effectiveMuted = when {
            explicitMuted != null -> explicitMuted || systemMuted || streamVol == 0
            else -> systemMuted || (lastBroadcastMutedState == true)
        }
        val effectiveVol = when {
            streamVol >= 0 -> {
                // If AudioManager reports non-zero STREAM_MUSIC and unmuted, never trust a transient 0 broadcast extra
                if (explicitVolume == 0 && streamVol > 0 && !effectiveMuted) streamVol else (explicitVolume ?: streamVol)
            }
            else -> explicitVolume ?: streamVol
        }

        val prevVol = lastObservedStreamVolume
        val prevMuted = lastObservedStreamMuted
        val isNowZero = effectiveMuted || effectiveVol == 0
        val isExplicitZeroAction = fromBroadcast && (explicitVolume == 0 || explicitMuted == true)
        val droppedFromNonZero = isNowZero && ((prevVol > 0 && !prevMuted) || isExplicitZeroAction)

        if (streamVol >= 0) {
            lastObservedStreamVolume = if (effectiveMuted) 0 else effectiveVol
        }
        lastObservedStreamMuted = effectiveMuted

        if (!isNowZero && effectiveVol > 0) {
            suppressAutoPauseUntilNonZeroVolume = false
        } else if (isExplicitZeroAction) {
            suppressAutoPauseUntilNonZeroVolume = false
        }

        if (isNowZero && (explicitVolume != null || streamVol == 0 || effectiveMuted)) {
            val isPlayingNow = !isFadingOutToPause && (player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying)
            if (!isPlayingNow || !pauseOnZeroVolume || audioFocusManager.hasActiveInterruption()) {
                return
            }

            // If user explicitly pressed Play while volume was already 0% (no drop happened), don't immediately fight
            // their manual Play tap unless volume rises above 0 and drops again or they press Vol-Down/Mute.
            if (suppressAutoPauseUntilNonZeroVolume && !droppedFromNonZero) {
                return
            }
            val withinManualPlayGrace = !droppedFromNonZero &&
                (android.os.SystemClock.elapsedRealtime() - lastExplicitUserPlayAtMs) in 0L..1200L
            if (withinManualPlayGrace) {
                return
            }

            val executeZeroPause = {
                val stillVol = currentMusicStreamVolume()
                val stillMuted = isMusicStreamMuted() || (explicitMuted == true && lastBroadcastMutedState != false)
                val stillZero = stillMuted || stillVol == 0 || (stillVol < 0 && effectiveVol == 0)
                val stillPlaying = !isFadingOutToPause && (player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying)
                if (stillZero && stillPlaying && pauseOnZeroVolume && !audioFocusManager.hasActiveInterruption() && !isCastPlaybackActive) {
                    // Pause immediately without leaving a 1s silent fade-out limbo so track position stops cleanly
                    // and quick volume increases immediately trigger auto-resume.
                    pauseInternal(fromZeroVolume = true)
                }
            }

            if (fromBroadcast && audioManager != null) {
                if (zeroVolumeVerifyJob?.isActive != true) {
                    zeroVolumeVerifyJob = scope.launch(Dispatchers.Main) {
                        delay(140L)
                        zeroVolumeVerifyJob = null
                        executeZeroPause()
                    }
                }
            } else {
                zeroVolumeVerifyJob?.cancel()
                zeroVolumeVerifyJob = null
                executeZeroPause()
            }
        } else if (!isNowZero && effectiveVol > 0) {
            zeroVolumeVerifyJob?.cancel()
            zeroVolumeVerifyJob = null
            if (wasPausedByZeroVolume) {
                val eligibleToResume = autoResumeOnVolumeIncrease &&
                    !audioFocusManager.userManuallyPausedOrStopped &&
                    !audioFocusManager.hasActiveInterruption() &&
                    !isSleepTimerFinalStopping
                val notPlaying = isFadingOutToPause || (!_playbackState.value.isPlaying && !player.isPlaying)
                if (eligibleToResume && notPlaying && _playbackState.value.queue.isNotEmpty()) {
                    wasPausedByZeroVolume = false
                    zeroVolumeResumeMonitorJob?.cancel()
                    zeroVolumeResumeMonitorJob = null
                    if (fadeInMs > 0) {
                        playWithFade(fromAutoResume = true)
                    } else {
                        play(fromAutoResume = true)
                    }
                } else if (!autoResumeOnVolumeIncrease || audioFocusManager.userManuallyPausedOrStopped || isSleepTimerFinalStopping) {
                    wasPausedByZeroVolume = false
                    zeroVolumeResumeMonitorJob?.cancel()
                    zeroVolumeResumeMonitorJob = null
                }
            }
        }
    }

    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
            val action = intent?.action.orEmpty()
            val streamType = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
            if (streamType != -1 && streamType != android.media.AudioManager.STREAM_MUSIC) return

            val explicitMuted: Boolean? = if (action == "android.media.STREAM_MUTE_CHANGED_ACTION" ||
                intent?.hasExtra("android.media.EXTRA_STREAM_VOLUME_MUTED") == true
            ) {
                intent?.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false)
            } else {
                null
            }
            val streamValue = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1) ?: -1
            val liveVol = currentMusicStreamVolume()
            val observedVol = if (streamValue >= 0) streamValue else liveVol
            if (observedVol >= 0) {
                audioFocusManager.onMusicStreamVolumeObserved(observedVol)
            }

            if (audioFocusManager.hasActiveInterruption()) return

            val isCriticalTransition = observedVol == 0 ||
                explicitMuted == true ||
                wasPausedByZeroVolume ||
                isFadingOutToPause
            val now = android.os.SystemClock.elapsedRealtime()
            if (!isCriticalTransition && (now - lastVolumeChangeTime) < 60L) return
            lastVolumeChangeTime = now

            if (streamValue >= 0 || explicitMuted != null || liveVol >= 0) {
                checkVolume(
                    explicitVolume = if (streamValue >= 0) streamValue else null,
                    fromBroadcast = true,
                    explicitMuted = explicitMuted
                )
            }
        }
    }

    private val volumeObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            onChange(selfChange, null)
        }

        override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
            val uriText = uri?.toString().orEmpty()
            val isRelevantUri = uri == null ||
                uriText.contains("volume", ignoreCase = true) ||
                uriText.contains("mute", ignoreCase = true) ||
                uriText.contains("audio", ignoreCase = true)
            val curVol = currentMusicStreamVolume()
            val curMuted = isMusicStreamMuted()
            val volumeStateChanged = (curVol >= 0 && curVol != lastObservedStreamVolume) ||
                (curMuted != lastObservedStreamMuted)
            if (!isRelevantUri && !volumeStateChanged && !wasPausedByZeroVolume) return
            if (curVol >= 0) {
                audioFocusManager.onMusicStreamVolumeObserved(curVol)
            }
            if (volumeStateChanged || (wasPausedByZeroVolume && curVol > 0 && !curMuted)) {
                checkVolume(explicitVolume = null, fromBroadcast = false)
            }
        }
    }

    @Volatile
    var autoPlayOnHeadphoneConnection: Boolean = false

    private var isHeadphoneDetectionInitialized = false
    private val knownConnectedDevices = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var lastAutoPlayedDeviceKey: String? = null
    private var pendingAutoPlayJob: Job? = null

    private fun getDeviceSignature(device: android.media.AudioDeviceInfo): String {
        val address = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            try { device.address } catch (_: Throwable) { "" }
        } else ""
        val name = device.productName?.toString() ?: ""
        val id = device.id
        val type = device.type
        return "dev_${type}_${id}_${name}_$address"
    }

    private fun isSupportedHeadphoneType(type: Int): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val isBle = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                type == android.media.AudioDeviceInfo.TYPE_BLE_BROADCAST
            } else false

            return type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                    type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
                    type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    type == android.media.AudioDeviceInfo.TYPE_HEARING_AID ||
                    isBle
        }
        return false
    }

    private fun isDeviceStillPresent(key: String, type: Int): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            try {
                val devices = audioManager?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS) ?: return false
                return devices.any { dev ->
                    isSupportedHeadphoneType(dev.type) && (getDeviceSignature(dev) == key || dev.type == type)
                }
            } catch (_: Exception) {
                return false
            }
        } else {
            @Suppress("DEPRECATION")
            return (audioManager?.isWiredHeadsetOn == true || audioManager?.isBluetoothA2dpOn == true)
        }
    }

    private fun onHeadphoneConnected(key: String, type: Int, deviceName: String?) {
        if (jamPlaybackActive) return
        if (!isHeadphoneDetectionInitialized) return
        if (!autoPlayOnHeadphoneConnection) return
        if (knownConnectedDevices.contains(key)) return
        knownConnectedDevices.add(key)

        if (key == lastAutoPlayedDeviceKey) return

        pendingAutoPlayJob?.cancel()
        pendingAutoPlayJob = scope.launch(Dispatchers.Main) {
            delay(450)

            if (jamPlaybackActive) return@launch
            if (!autoPlayOnHeadphoneConnection) return@launch
            if (player.isPlaying || _playbackState.value.isPlaying) return@launch

            if (isVolumeZero()) {
                android.util.Log.d(TAG, "Volume is set to zero; skipping auto-play on headphone connection")
                return@launch
            }

            if (!isDeviceStillPresent(key, type)) {
                android.util.Log.d(TAG, "Device $deviceName disconnected immediately; aborting auto-play")
                return@launch
            }

            lastAutoPlayedDeviceKey = key
            android.util.Log.d(TAG, "Auto-playing music upon headphone connection: $deviceName ($key)")
            resumePlaybackOnHeadphoneConnect()
        }
    }

    fun handleHeadphoneConnectedFromBroadcast() {
        if (jamPlaybackActive || isCastPlaybackActive) return
        scope.launch(Dispatchers.Main) {
            if (jamPlaybackActive || isCastPlaybackActive) return@launch
            if (!autoPlayOnHeadphoneConnection) return@launch
            if (player.isPlaying || _playbackState.value.isPlaying) return@launch

            pendingAutoPlayJob?.cancel()
            pendingAutoPlayJob = scope.launch(Dispatchers.Main) {
                delay(450)
                if (jamPlaybackActive || isCastPlaybackActive) return@launch
                if (!autoPlayOnHeadphoneConnection) return@launch
                if (player.isPlaying || _playbackState.value.isPlaying) return@launch

                if (isVolumeZero()) {
                    android.util.Log.d(TAG, "Volume is set to zero; skipping auto-play from broadcast")
                    return@launch
                }

                resumePlaybackOnHeadphoneConnect()
            }
        }
    }

    private fun onHeadphoneDisconnected(key: String) {
        knownConnectedDevices.remove(key)
        if (lastAutoPlayedDeviceKey == key) {
            lastAutoPlayedDeviceKey = null
        }
        pendingAutoPlayJob?.cancel()
        pendingAutoPlayJob = null
    }

    private fun resumePlaybackOnHeadphoneConnect() {
        if (jamPlaybackActive || isCastPlaybackActive) return
        try {
            if (player.isPlaying || _playbackState.value.isPlaying) return
            if (isVolumeZero()) {
                android.util.Log.d(TAG, "Volume is set to zero; skipping resumePlaybackOnHeadphoneConnect")
                return
            }

            if (player.mediaItemCount > 0) {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                if (fadeInMs > 0) {
                    playWithFade(fadeInMs)
                } else {
                    play()
                }
            } else if (_playbackState.value.queue.isNotEmpty()) {
                val queue = _playbackState.value.queue
                val idx = _playbackState.value.queueIndex.coerceIn(queue.indices)
                val pos = _playbackState.value.positionMs
                restorePlaybackState(queue, idx, pos)
                if (fadeInMs > 0) {
                    playWithFade(fadeInMs)
                } else {
                    play()
                }
            } else {
                scope.launch(Dispatchers.IO) {
                    try {
                        val qIds = userPreferences.lastQueueIds.firstOrNull() ?: emptyList()
                        val qIdx = userPreferences.lastQueueIndex.firstOrNull() ?: 0
                        val pos = userPreferences.lastPosition.firstOrNull() ?: 0L
                        val db = com.example.data.local.AppDatabase.getInstance(context)
                        val songs = mutableListOf<Song>()
                        if (qIds.isNotEmpty()) {
                            for (id in qIds) {
                                db.songDao().getSongById(id)?.toDomainModel()?.let { songs.add(it) }
                            }
                        }
                        if (songs.isEmpty()) {
                            val allLibrarySongs = db.songDao().getAllSongs().firstOrNull()?.map { it.toDomainModel() } ?: emptyList()
                            songs.addAll(allLibrarySongs)
                        }
                        if (songs.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                if (!player.isPlaying && !_playbackState.value.isPlaying && autoPlayOnHeadphoneConnection) {
                                    restorePlaybackState(songs, qIdx.coerceIn(songs.indices), pos.coerceAtLeast(0L))
                                    if (fadeInMs > 0) {
                                        playWithFade(fadeInMs)
                                    } else {
                                        play()
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resuming playback on headphone connect", e)
        }
    }

    private val audioDeviceCallback = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
        object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) {
                if (!isHeadphoneDetectionInitialized || addedDevices == null) return
                for (dev in addedDevices) {
                    if (isSupportedHeadphoneType(dev.type)) {
                        val key = getDeviceSignature(dev)
                        onHeadphoneConnected(key, dev.type, dev.productName?.toString())
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) {
                if (removedDevices == null) return
                for (dev in removedDevices) {
                    if (isSupportedHeadphoneType(dev.type)) {
                        val key = getDeviceSignature(dev)
                        onHeadphoneDisconnected(key)
                    }
                }
            }
        }
    } else null

    private val headphoneReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isHeadphoneDetectionInitialized || intent == null) return
            when (intent.action) {
                android.media.AudioManager.ACTION_HEADSET_PLUG -> {
                    val state = intent.getIntExtra("state", -1)
                    val name = intent.getStringExtra("name") ?: "Wired Headset"
                    val key = "wired_$name"
                    if (state == 1) {
                        val type = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        } else 0
                        onHeadphoneConnected(key, type, name)
                    } else if (state == 0) {
                        onHeadphoneDisconnected(key)
                    }
                }
                android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1)
                    @Suppress("DEPRECATION")
                    val dev = intent.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    val key = "bt_${dev?.address ?: "a2dp"}"
                    val devName = try { dev?.name } catch (_: SecurityException) { null } ?: "Bluetooth Audio"
                    val type = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    } else 0
                    if (state == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                        onHeadphoneConnected(key, type, devName)
                    } else if (state == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                        onHeadphoneDisconnected(key)
                    }
                }
                android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1)
                    @Suppress("DEPRECATION")
                    val dev = intent.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    val key = "bt_h_${dev?.address ?: "headset"}"
                    val devName = try { dev?.name } catch (_: SecurityException) { null } ?: "Bluetooth Headset"
                    val type = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    } else 0
                    if (state == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                        onHeadphoneConnected(key, type, devName)
                    } else if (state == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                        onHeadphoneDisconnected(key)
                    }
                }
                android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    @Suppress("DEPRECATION")
                    val dev = intent.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    val key = "bt_${dev?.address ?: "acl"}"
                    val devName = try { dev?.name } catch (_: SecurityException) { null } ?: "Bluetooth Audio"
                    val type = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    } else 0
                    onHeadphoneConnected(key, type, devName)
                }
                android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    @Suppress("DEPRECATION")
                    val dev = intent.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    val key = "bt_${dev?.address ?: "acl"}"
                    onHeadphoneDisconnected(key)
                }
            }
        }
    }

    var reduceVolumeOnNotification: Boolean
        get() = audioFocusManager.reduceVolumeOnNotification
        set(value) {
            audioFocusManager.reduceVolumeOnNotification = value
        }

    var autoPauseSystemAudio: Boolean
        get() = audioFocusManager.autoPauseSystemAudio
        set(value) {
            audioFocusManager.autoPauseSystemAudio = value
        }

    var ignoreTransientFocusLoss: Boolean
        get() = audioFocusManager.ignoreTransientFocusLoss
        set(value) {
            audioFocusManager.ignoreTransientFocusLoss = value
        }
    private var fadeJob: Job? = null
    @Volatile
    private var isFadingOutToPause: Boolean = false

    val currentVolumePercent: Int
        get() {
            val mgr = audioManager ?: return 100
            val max = mgr.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = mgr.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            return ((cur.toFloat() / max.toFloat()) * 100).toInt().coerceIn(0, 100)
        }

    var currentPreferredDevice: android.media.AudioDeviceInfo? = null

    init {
        MusicPlaybackService.activeMediaSession = mediaSession

        // Synchronously restore persisted audio engine settings before any playback or ViewModel collection
        try {
            addToQueuePosition = userPreferences.getAddToQueuePositionSync()
            autoPauseSystemAudio = true
            reduceVolumeOnNotification = userPreferences.getReduceVolumeOnNotificationSync()
            pauseOnZeroVolume = userPreferences.getPauseOnZeroVolumeSync()
            autoResumeOnVolumeIncrease = userPreferences.getAutoResumeOnVolumeIncreaseSync()
            autoPlayOnHeadphoneConnection = userPreferences.getAutoPlayOnHeadphoneConnectionSync()
            fadeInMs = userPreferences.getFadeInMsSync()
            fadeOutMs = userPreferences.getFadeOutMsSync()
            crossfadeDurationSec = userPreferences.getCrossfadeDurationSecSync()
            gaplessPlayback = userPreferences.getGaplessPlaybackSync()
            val savedNormalize = userPreferences.getNormalizeAudioSync()
            val savedVoiceBoost = userPreferences.getVoiceBoostSync()
            if (savedNormalize && savedVoiceBoost) {
                isVoiceBoostEnabled = false
                isNormalizeAudioEnabled = true
                scope.launch {
                    try { userPreferences.setVoiceBoost(false) } catch (_: Throwable) {}
                }
            } else {
                isVoiceBoostEnabled = savedVoiceBoost
                isNormalizeAudioEnabled = savedNormalize
            }
            val savedEqPreset = userPreferences.getEqualizerPresetSync()
            val savedEqBands = userPreferences.getCustomEqBandsSync()
            val savedBass = userPreferences.getCustomBassBoostSync()
            val savedVirt = userPreferences.getCustomVirtualizerSync()
            if (savedEqPreset.equals("CUSTOM", ignoreCase = true)) {
                equalizerManager.setCustomBands(savedEqBands, savedBass, savedVirt)
            } else {
                equalizerManager.applyPreset(savedEqPreset)
            }
            setEqualizerActiveForNormalization(
                EqualizerManager.computeIsActivelyEnabled(
                    enabled = equalizerManager.isEnabled,
                    preset = savedEqPreset,
                    bands = savedEqBands,
                    bassBoostStrength = savedBass,
                    virtualizerStrength = savedVirt
                )
            )
            setAudioBalance(userPreferences.getAudioBalanceSync())
            alwaysShuffleMode = userPreferences.getAlwaysShuffleModeSync()
            smartQueueEnabled = userPreferences.getSmartQueueEnabledSync()
            if (smartQueueEnabled) {
                refreshSmartShuffleProfileAsync(force = true)
            }
            if (alwaysShuffleMode && !_playbackState.value.isShuffleEnabled) {
                _playbackState.value = _playbackState.value.copy(isShuffleEnabled = true)
            }
            scrobbleThresholdType = userPreferences.getScrobbleThresholdTypeSync()
            scrobbleThresholdValue = userPreferences.getScrobbleThresholdValueSync()
            sleepTimerManager.setFinishLastSong(userPreferences.getSleepTimerFinishLastSongSync())
        } catch (_: Throwable) {}

        scope.launch {
            userPreferences.addToQueuePosition.collect { pos ->
                addToQueuePosition = pos
            }
        }
        scope.launch {
            userPreferences.autoPauseSystemAudio.collect {
                autoPauseSystemAudio = true
            }
        }
        scope.launch {
            userPreferences.reduceVolumeOnNotification.collect { enabled ->
                reduceVolumeOnNotification = enabled
            }
        }
        scope.launch {
            userPreferences.pauseOnZeroVolume.collect { enabled ->
                pauseOnZeroVolume = enabled
                if (!enabled) {
                    zeroVolumeVerifyJob?.cancel()
                    zeroVolumeVerifyJob = null
                }
            }
        }
        scope.launch {
            userPreferences.autoResumeOnVolumeIncrease.collect { enabled ->
                autoResumeOnVolumeIncrease = enabled
                if (!enabled) {
                    zeroVolumeResumeMonitorJob?.cancel()
                    zeroVolumeResumeMonitorJob = null
                } else if (wasPausedByZeroVolume) {
                    startZeroVolumeResumeMonitor()
                }
            }
        }
        scope.launch {
            userPreferences.autoPlayOnHeadphoneConnection.collect { enabled ->
                autoPlayOnHeadphoneConnection = enabled
            }
        }
        scope.launch {
            userPreferences.fadeInMs.collect { ms ->
                fadeInMs = ms
            }
        }
        scope.launch {
            userPreferences.fadeOutMs.collect { ms ->
                fadeOutMs = ms
            }
        }
        scope.launch {
            userPreferences.crossfadeDurationSec.collect { sec ->
                crossfadeDurationSec = sec
                if (sec == 0 && isCrossfadeTransitioning) {
                    cancelCrossfade(resetVolume = true)
                }
            }
        }
        scope.launch {
            userPreferences.gaplessPlayback.collect { enabled ->
                gaplessPlayback = enabled
            }
        }
        scope.launch {
            userPreferences.normalizeAudio.collect { enabled ->
                isNormalizeAudioEnabled = enabled
            }
        }
        scope.launch {
            userPreferences.voiceBoost.collect { enabled ->
                if (!enabled || !isNormalizeAudioEnabled) {
                    isVoiceBoostEnabled = enabled
                }
            }
        }
        scope.launch {
            userPreferences.audioBalance.collect { bal ->
                setAudioBalance(bal)
            }
        }
        scope.launch {
            userPreferences.sleepTimerFinishLastSong.collect { enabled ->
                sleepTimerManager.setFinishLastSong(enabled)
            }
        }
        scope.launch {
            userPreferences.alwaysShuffleMode.collect { enabled ->
                alwaysShuffleMode = enabled
            }
        }
        scope.launch {
            userPreferences.smartQueueEnabled.collect { enabled ->
                smartQueueEnabled = enabled
                if (enabled) {
                    refreshSmartShuffleProfileAsync(force = true)
                }
            }
        }

        val listener = object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                equalizerManager.initAudioSession(audioSessionId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Prevent transient UI/notification/widget pause flicker during instant audio output re-bind
                if (isRebindingAudioRoute && !isPlaying) {
                    return
                }
                // While casting remotely, remote playback state is owned by syncRemoteCastPlaybackState
                if (isCastPlaybackActive && !isPlaying) {
                    return
                }
                // Issue #8 Fix: During an overlapping crossfade, seeking `player` to the incoming track
                // briefly puts `player` into STATE_BUFFERING (so `isPlaying` is transiently false while
                // `playWhenReady` is still true and `crossfadePlayer` is actively playing).
                // Never cancel the crossfade or flip UI state to paused during crossfade buffering!
                if (!isPlaying && isCrossfadeTransitioning && player.playWhenReady) {
                    _playbackState.value = _playbackState.value.copy(isPlaying = true)
                    return
                }
                if (isFadingOutToPause && isPlaying) {
                    _playbackState.value = _playbackState.value.copy(isPlaying = false)
                    return
                }

                _playbackState.value = _playbackState.value.copy(isPlaying = isPlaying)
                val currentSong = _playbackState.value.currentSong
                if (isPlaying && currentSong != null) {
                    val sessionId = player.audioSessionId
                    if (sessionId > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET) {
                        equalizerManager.initAudioSession(sessionId)
                    }
                    val existing = activeSession
                    if (existing == null || existing.trackId != currentSong.id) {
                        flushSession(isFinal = true)
                        val newSession = ActiveSession(
                            sessionId = java.util.UUID.randomUUID().toString(),
                            trackId = currentSong.id,
                            startedAt = System.currentTimeMillis(),
                            segmentStartTimeMs = System.currentTimeMillis(),
                            accumulatedListenedMs = 0L,
                            sourceContext = currentSourceContext,
                            totalDurationMs = currentSong.durationMs
                        )
                        activeSession = newSession
                        val sleepState = sleepTimerManager.state.value
                        if (sleepState.isTrackTimerActive && sleepState.baselineTrackIdentity?.startsWith("baseline_${player.currentMediaItemIndex}_${currentSong.id}") == true) {
                            sleepTimerManager.setBaselineIdentity(newSession.sessionId)
                        }
                    } else {
                        existing.segmentStartTimeMs = System.currentTimeMillis()
                    }
                    startProgressTracker()
                    triggerQueueLoudnessAnalysis(_playbackState.value.queue, _playbackState.value.queueIndex)
                } else {
                    if (isCrossfadeTransitioning && !player.playWhenReady) {
                        cancelCrossfade(resetVolume = true)
                    }
                    val curPos = if (player.currentPosition >= 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) player.currentPosition else currentPositionMs
                    currentPositionMs = curPos
                    _playbackPositionMs.value = curPos
                    flushSession(isFinal = false, pauseSegment = true)
                    stopProgressTracker()
                    // Cancel lookahead beyond current song when playback pauses/stops to preserve battery
                    if (audioNormalizerProcessor.isTrackGainLocked) {
                        queueLoudnessAnalyzer.cancel()
                    }
                }
                updateNormalizationStatus()
                updateNotificationLayout()
                com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem == null) return
                if (isSleepTimerFinalStopping) return
                if (isCastPlaybackActive) return
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                    currentPreferredDevice != null &&
                    !isCastPlaybackActive &&
                    player.playbackState == Player.STATE_IDLE
                ) {
                    try {
                        player.setPreferredAudioDevice(currentPreferredDevice)
                    } catch (_: Exception) {}
                }
                val targetMediaId = mediaItem.mediaId?.toLongOrNull()
                val currentSongId = _playbackState.value.currentSong?.id

                // Prevent initial play interruption: If this transition was caused by a playlist modification
                // (e.g. artwork or tag update) for the SAME song that is already actively playing,
                // do NOT flush the session, reset normalizer, or perform a volume ramp-down/up!
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && targetMediaId != null && targetMediaId == currentSongId) {
                    return
                }

                consecutiveErrorCount = 0
                val wasCrossfading = isCrossfadeTransitioning
                hasTriggeredCrossfadeTransition = false
                lastPrewarmedSongId = targetMediaId ?: currentSongId

                val queue = _playbackState.value.queue
                val playerIdx = player.currentMediaItemIndex
                val index = if (playerIdx in queue.indices) {
                    playerIdx
                } else if (targetMediaId != null) {
                    val foundIndex = queue.indexOfFirst { it.id == targetMediaId }
                    if (foundIndex != -1) foundIndex else playerIdx
                } else {
                    playerIdx
                }

                val targetSongFromQueue = queue.getOrNull(index)
                if (targetSongFromQueue != null) {
                    applyTrackToNormalizers(
                        song = targetSongFromQueue,
                        updatePrimary = true,
                        updateCrossfade = !wasCrossfading
                    )
                    triggerQueueLoudnessAnalysis(queue, index)
                } else if (targetMediaId != null) {
                    audioNormalizerProcessor.setTrack(targetMediaId)
                    if (!wasCrossfading) {
                        crossfadeNormalizerProcessor.setTrack(targetMediaId)
                    }
                } else {
                    audioNormalizerProcessor.resetNormalizer()
                    if (!wasCrossfading) {
                        crossfadeNormalizerProcessor.resetNormalizer()
                    }
                }
                // Capture oldSession before flushing so sleep timer can identify the finishing track
                val oldSession = activeSession
                val oldTrackId = oldSession?.trackId ?: currentSongId
                val oldSessionId = oldSession?.sessionId ?: currentSongId?.let { "song_$it" }
                val isNaturalEnd = wasCrossfading || (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
                val isOldQualified = oldSession != null && (oldSession.scrobbleRecorded || oldSession.sleepTimerDecremented || isSongQualified(oldSession.accumulatedListenedMs, oldSession.totalDurationMs))
                flushSession(isFinal = true)

                val newSongId = targetMediaId ?: queue.getOrNull(index)?.id

                val sleepState = sleepTimerManager.state.value
                val isTrackSleepFinalStop = if (sleepState.isActive && sleepState.mode == "SONGS") {
                    sleepTimerManager.onTrackTransition(
                        oldTrackId = oldTrackId,
                        isOldQualified = isOldQualified,
                        oldNaturalEnd = isNaturalEnd,
                        newTrackId = newSongId,
                        oldSessionId = oldSessionId
                    )
                } else false

                val isTimeSleepFinalStop = if (sleepState.isActive && sleepState.mode == "TIME" && sleepState.finishLastSong) {
                    sleepState.isWaitingForCurrentTrackToEnd || sleepState.remainingSeconds <= 0L
                } else false

                if (isTrackSleepFinalStop || isTimeSleepFinalStop) {
                    isSleepTimerFinalStopping = true
                    try {
                        // Immediately mute & pause player before any audio from the next song can be rendered
                        try {
                            player.volume = 0f
                            player.playWhenReady = false
                            player.pause()
                        } catch (_: Exception) {}

                        gaplessPauseJob?.cancel()
                        gaplessPauseJob = null
                        fadeJob?.cancel()
                        fadeJob = null
                        cancelCrossfade(resetVolume = false)

                        if (isTimeSleepFinalStop) {
                            android.util.Log.d("SleepTimer", "TIME mode finishLastTrack: current track completed → transitioning to next track ($newSongId) at 0:00 and stopping")
                            sleepTimerManager.cancelTimer()
                        } else {
                            android.util.Log.d("SleepTimer", "Track sleep timer completed → next track ($newSongId) becomes current at 0:00 and stops")
                        }

                        // Update state to the new song (Song E or Song G) so the screen transitions to it and stops at 0:00
                        val targetSong = queue.getOrNull(index)
                        repeatOneTargetSongId = null
                        repeatOneRemainingPlays = 0
                        preSongRepeatMode = null
                        try { player.repeatMode = Player.REPEAT_MODE_OFF } catch (_: Exception) {}
                        if (targetSong != null) {
                            currentPositionMs = 0L
                            _playbackPositionMs.value = 0L
                            _playbackState.value = _playbackState.value.copy(
                                currentSong = targetSong,
                                queueIndex = index,
                                positionMs = 0L,
                                durationMs = if (targetSong.durationMs > 0L) targetSong.durationMs else _playbackState.value.durationMs,
                                isPlaying = false,
                                playbackError = null,
                                repeatMode = Player.REPEAT_MODE_OFF,
                                songRepeatTargetSongId = null,
                                songRepeatRemainingCount = 0
                            )
                            scope.launch(Dispatchers.IO) {
                                try {
                                    userPreferences.saveLastPlaybackState(
                                        songId = targetSong.id,
                                        position = 0L,
                                        queueIds = queue.map { it.id },
                                        queueIndex = index,
                                        duration = targetSong.durationMs
                                    )
                                } catch (_: Exception) {}
                            }
                        }

                        try {
                            player.pause()
                            player.playWhenReady = false
                            player.seekTo(index, 0L)
                            player.volume = 1.0f
                        } catch (_: Exception) {}

                        stopProgressTracker()
                        flushSession(isFinal = true)
                        activeSession = null
                        updateNotificationLayout()
                        MusicPlaybackService.instance?.triggerNotificationUpdate()
                        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                    } finally {
                        isSleepTimerFinalStopping = false
                    }
                    return
                }

                val isNaturalTransition = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT

                if (!wasCrossfading && crossfadeJob?.isActive != true) {
                    val willBePlaying = isNaturalTransition || player.isPlaying || player.playWhenReady
                    val targetVolume = transitionTargetVolume()
                    val isSameTrackRepeatBoundary = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                    if ((isSameTrackRepeatBoundary && isNaturalTransition) ||
                        (isNaturalTransition && effectiveGaplessPlayback && effectiveCrossfadeDurationSec <= 0)
                    ) {
                        // True gapless or same-track repeat boundary: maintain unity volume with zero dip
                        // (fade-in/fade-out still apply to play/pause, manual track skips, or when gapless is disabled)
                        fadeJob?.cancel()
                        fadeJob = null
                        player.volume = targetVolume
                    } else if (effectiveFadeInMs > 0 && willBePlaying) {
                        val safeStartVol = if (isNaturalTransition && effectiveFadeOutMs > 0) {
                            // Continue smoothly from the configured outgoing fade level.
                            player.volume.coerceIn(0.0f, 1.0f)
                        } else {
                            0.0f
                        }
                        performVolumeRampUp(effectiveFadeInMs.coerceIn(0, 10000), startVolume = safeStartVol, targetVolume = targetVolume)
                    } else {
                        fadeJob?.cancel()
                        fadeJob = null
                        player.volume = targetVolume
                    }
                }

                // Repeat Mode & Per-Song Repeat Count Logic:
                var resolvedRepeatMode = _playbackState.value.repeatMode
                var resolvedTargetSongId = repeatOneTargetSongId
                var resolvedRemainingPlays = repeatOneRemainingPlays
                var resolvedQueuedRepeats = _playbackState.value.queuedSongRepeatCounts

                val isSameTrackRepeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
                    (newSongId != null && newSongId == repeatOneTargetSongId && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

                if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE) {
                    if (isSameTrackRepeat) {
                        if (repeatOneRemainingPlays > 0) {
                            repeatOneRemainingPlays--
                            if (repeatOneRemainingPlays > 0) {
                                // Keep REPEAT_MODE_ONE active until the final scheduled repeat begins playing
                                player.repeatMode = Player.REPEAT_MODE_ONE
                                resolvedRepeatMode = Player.REPEAT_MODE_ONE
                                resolvedTargetSongId = repeatOneTargetSongId
                                resolvedRemainingPlays = repeatOneRemainingPlays
                            } else {
                                // Final scheduled repeat is now playing -> restore prior repeat mode so playback advances after this pass
                                val restoreMode = (preSongRepeatMode ?: Player.REPEAT_MODE_OFF).let {
                                    if (it == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else it
                                }
                                preSongRepeatMode = null
                                repeatOneTargetSongId = null
                                player.repeatMode = restoreMode
                                resolvedRepeatMode = restoreMode
                                resolvedTargetSongId = null
                                resolvedRemainingPlays = 0
                            }
                        } else {
                            turnRepeatOneOff()
                            resolvedRepeatMode = _playbackState.value.repeatMode
                            resolvedTargetSongId = null
                            resolvedRemainingPlays = 0
                        }
                    } else {
                        turnRepeatOneOff()
                        resolvedRepeatMode = _playbackState.value.repeatMode
                        resolvedTargetSongId = null
                        resolvedRemainingPlays = 0
                    }
                }

                // Check if transitioning onto a queued song that has a scheduled "Repeat this song" count
                if (!isSameTrackRepeat && newSongId != null && resolvedQueuedRepeats.containsKey(newSongId)) {
                    val queuedCount = (resolvedQueuedRepeats[newSongId] ?: 0).coerceIn(1, 10)
                    resolvedQueuedRepeats = resolvedQueuedRepeats - newSongId
                    if (resolvedRepeatMode != Player.REPEAT_MODE_ONE) {
                        preSongRepeatMode = resolvedRepeatMode
                    }
                    repeatOneTargetSongId = newSongId
                    repeatOneRemainingPlays = queuedCount
                    player.repeatMode = Player.REPEAT_MODE_ONE
                    resolvedRepeatMode = Player.REPEAT_MODE_ONE
                    resolvedTargetSongId = newSongId
                    resolvedRemainingPlays = queuedCount
                }

                if (index in queue.indices) {
                    val song = queue[index]
                    if (isRestoringPlayback) {
                        return
                    }

                    val isTrackChange = (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) ||
                            (targetMediaId != null && targetMediaId != currentSongId) ||
                            (song.id != currentSongId) ||
                            (index != _playbackState.value.queueIndex)

                    val authoritativePos = if (isTrackChange) {
                        0L
                    } else {
                        val currentPos = player.currentPosition
                        if (currentPos >= 0L && currentPos != C.TIME_UNSET) currentPos else 0L
                    }
                    currentPositionMs = authoritativePos
                    _playbackPositionMs.value = authoritativePos
                    val dur = if (song.durationMs > 0L) song.durationMs else {
                        val d = player.duration
                        if (d > 0 && d != C.TIME_UNSET) d else _playbackState.value.durationMs
                    }
                    val updatedSong = if (song.durationMs <= 0L && dur > 0L) song.copy(durationMs = dur) else song

                    val isPlayingNow = if (isNaturalTransition || wasCrossfading) {
                        true
                    } else {
                        player.isPlaying || player.playWhenReady
                    }

                    _playbackState.value = _playbackState.value.copy(
                        currentSong = updatedSong,
                        queueIndex = index,
                        positionMs = authoritativePos,
                        durationMs = dur,
                        isPlaying = isPlayingNow,
                        playbackError = null,
                        repeatMode = resolvedRepeatMode,
                        songRepeatTargetSongId = resolvedTargetSongId,
                        songRepeatRemainingCount = resolvedRemainingPlays,
                        queuedSongRepeatCounts = resolvedQueuedRepeats
                    )
                    if (isPlayingNow) {
                        activeSession = ActiveSession(
                            sessionId = java.util.UUID.randomUUID().toString(),
                            trackId = song.id,
                            startedAt = System.currentTimeMillis(),
                            segmentStartTimeMs = System.currentTimeMillis(),
                            accumulatedListenedMs = 0L,
                            sourceContext = currentSourceContext,
                            totalDurationMs = song.durationMs
                        )
                        startProgressTracker()
                    } else {
                        stopProgressTracker()
                    }

                    if (isNaturalTransition && !isSleepTimerFinalStopping) {
                        try {
                            player.playWhenReady = true
                            player.play()
                        } catch (_: Exception) {}
                    }

                    if (!wasCrossfading) {
                        launchSongArtworkRefresh(song)
                    }
                }
                if (wasCrossfading) {
                    // Defer artwork decoding and binder/widget/disk updates briefly so the crossfade handoff keeps Main thread 100% stutter-free
                    val transitionedSong = queue.getOrNull(index)
                    crossfadeNotificationJob?.cancel()
                    crossfadeNotificationJob = scope.launch(Dispatchers.Main) {
                        delay(200L)
                        transitionedSong?.let { launchSongArtworkRefresh(it) }
                        updateNotificationLayout()
                        MusicPlaybackService.instance?.triggerNotificationUpdate()
                        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                        persistPlaybackStateNow()
                    }
                } else {
                    updateNotificationLayout()
                    MusicPlaybackService.instance?.triggerNotificationUpdate()
                    com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                    persistPlaybackStateNow()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_ENDED -> {
                        _playbackState.value = _playbackState.value.copy(isPlaying = false, positionMs = 0L)
                        stopProgressTracker()
                        val session = activeSession
                        val finishedSongId = session?.trackId ?: _playbackState.value.currentSong?.id
                        val isQualified = session != null && (session.scrobbleRecorded || session.sleepTimerDecremented || isSongQualified(session.accumulatedListenedMs, session.totalDurationMs))

                        var sleepTimerStopped = false
                        val sleepState = sleepTimerManager.state.value
                        val queue = _playbackState.value.queue
                        if (sleepState.isActive && sleepState.mode == "SONGS") {
                            val currSong = _playbackState.value.currentSong
                            if (session != null && isQualified) {
                                sleepTimerManager.onTrackOccurrenceEligible(session.sessionId, currSong?.title)
                            }
                            val stopped = sleepTimerManager.onPlaybackEnded(finishedSongId, isQualified = true, sessionId = session?.sessionId)
                            if (stopped) {
                                sleepTimerStopped = true
                                val nextIndex = if (queue.size > 1) {
                                    (_playbackState.value.queueIndex + 1) % queue.size
                                } else {
                                    player.currentMediaItemIndex.coerceAtLeast(0)
                                }
                                val nextSong = queue.getOrNull(nextIndex) ?: _playbackState.value.currentSong
                                currentPositionMs = 0L
                                _playbackPositionMs.value = 0L
                                if (nextSong != null) {
                                    _playbackState.value = _playbackState.value.copy(
                                        currentSong = nextSong,
                                        queueIndex = nextIndex,
                                        positionMs = 0L,
                                        durationMs = if (nextSong.durationMs > 0L) nextSong.durationMs else _playbackState.value.durationMs,
                                        isPlaying = false
                                    )
                                }
                                try {
                                    player.pause()
                                    player.playWhenReady = false
                                    player.seekTo(nextIndex, 0L)
                                    player.volume = 1.0f
                                } catch (_: Exception) {}
                            }
                        } else if (sleepState.isActive && sleepState.mode == "TIME") {
                            sleepTimerManager.cancelTimer()
                            sleepTimerStopped = true
                            val nextIndex = if (sleepState.finishLastSong && queue.size > 1) {
                                (_playbackState.value.queueIndex + 1) % queue.size
                            } else {
                                player.currentMediaItemIndex.coerceAtLeast(0)
                            }
                            val nextSong = queue.getOrNull(nextIndex) ?: _playbackState.value.currentSong
                            currentPositionMs = 0L
                            _playbackPositionMs.value = 0L
                            if (nextSong != null) {
                                _playbackState.value = _playbackState.value.copy(
                                    currentSong = nextSong,
                                    queueIndex = nextIndex,
                                    positionMs = 0L,
                                    durationMs = if (nextSong.durationMs > 0L) nextSong.durationMs else _playbackState.value.durationMs,
                                    isPlaying = false
                                )
                            }
                            try {
                                player.pause()
                                player.playWhenReady = false
                                player.seekTo(nextIndex, 0L)
                                player.volume = 1.0f
                            } catch (_: Exception) {}
                        }
                        flushSession(isFinal = true)

                        if (!sleepTimerStopped) {
                            val repeatMode = _playbackState.value.repeatMode
                            if (repeatMode == Player.REPEAT_MODE_ONE) {
                                if (repeatOneRemainingPlays > 0) {
                                    val trackTimerStopped = if (sleepState.isActive && sleepState.mode == "SONGS") {
                                        sleepTimerManager.onTrackTransition(
                                            oldTrackId = finishedSongId,
                                            isOldQualified = true,
                                            oldNaturalEnd = true,
                                            newTrackId = finishedSongId,
                                            oldSessionId = session?.sessionId
                                        )
                                    } else false

                                    if (trackTimerStopped) {
                                        repeatOneRemainingPlays = 0
                                        repeatOneTargetSongId = null
                                        preSongRepeatMode = null
                                        player.repeatMode = Player.REPEAT_MODE_OFF
                                        currentPositionMs = 0L
                                        _playbackPositionMs.value = 0L
                                        _playbackState.value = _playbackState.value.copy(
                                            positionMs = 0L,
                                            isPlaying = false,
                                            repeatMode = Player.REPEAT_MODE_OFF,
                                            songRepeatTargetSongId = null,
                                            songRepeatRemainingCount = 0
                                        )
                                        player.pause()
                                        player.playWhenReady = false
                                        player.seekTo(player.currentMediaItemIndex, 0L)
                                        player.volume = 1.0f
                                    } else {
                                        repeatOneRemainingPlays--
                                        val nextMode = if (repeatOneRemainingPlays > 0) {
                                            Player.REPEAT_MODE_ONE
                                        } else {
                                            (preSongRepeatMode ?: Player.REPEAT_MODE_OFF).let {
                                                if (it == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else it
                                            }
                                        }
                                        if (repeatOneRemainingPlays <= 0) {
                                            preSongRepeatMode = null
                                            repeatOneTargetSongId = null
                                        }
                                        player.repeatMode = nextMode
                                        _playbackState.value = _playbackState.value.copy(
                                            repeatMode = nextMode,
                                            songRepeatTargetSongId = if (repeatOneRemainingPlays > 0) repeatOneTargetSongId else null,
                                            songRepeatRemainingCount = repeatOneRemainingPlays
                                        )
                                        player.seekTo(player.currentMediaItemIndex, 0L)
                                        player.prepare()
                                        player.play()
                                    }
                                } else {
                                    turnRepeatOneOff()
                                }
                            } else if (repeatMode == Player.REPEAT_MODE_ALL && queue.isNotEmpty()) {
                                player.seekTo(0, 0L)
                                player.prepare()
                                player.play()
                            }
                        }
                    }
                    Player.STATE_READY -> {
                        val dur = player.duration
                        val currentSong = _playbackState.value.currentSong
                        val fallbackDur = if (currentSong != null && currentSong.durationMs > 0L) currentSong.durationMs else _playbackState.value.durationMs
                        val resolvedDur = if (dur > 0 && dur != C.TIME_UNSET) dur else fallbackDur

                        val playerPos = player.currentPosition
                        val reliablePos = if (playerPos >= 0L && playerPos != C.TIME_UNSET) playerPos else currentPositionMs
                        currentPositionMs = reliablePos
                        _playbackPositionMs.value = reliablePos

                        val updatedSong = if (currentSong != null && resolvedDur > 0L && currentSong.durationMs != resolvedDur) {
                            currentSong.copy(durationMs = resolvedDur)
                        } else currentSong

                        val isPlayingNow = if (isFadingOutToPause) false else (player.isPlaying || player.playWhenReady)
                        _playbackState.value = _playbackState.value.copy(
                            currentSong = updatedSong,
                            positionMs = reliablePos,
                            durationMs = resolvedDur,
                            isPlaying = isPlayingNow,
                            playbackError = null
                        )
                        if (resolvedDur > 0L && currentSong != null) {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    userPreferences.saveLastPlaybackState(
                                        songId = currentSong.id,
                                        position = reliablePos,
                                        queueIds = _playbackState.value.queue.map { it.id },
                                        queueIndex = _playbackState.value.queueIndex,
                                        duration = resolvedDur
                                    )
                                } catch (_: Exception) {}
                            }
                        }
                        if (player.isPlaying || player.playWhenReady) {
                            startProgressTracker()
                        }
                        notifyLiveMetadataChanged()
                        MusicPlaybackService.instance?.triggerNotificationUpdate()
                    }
                    Player.STATE_IDLE -> {
                        // Keep state consistent
                    }
                    Player.STATE_BUFFERING -> {
                        // Buffering
                    }
                }
                updateNotificationLayout()
            }

            private var consecutiveErrorCount = 0

            override fun onRepeatModeChanged(repeatMode: Int) {
                _playbackState.value = _playbackState.value.copy(repeatMode = repeatMode)
                updateNotificationLayout()
                com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            }

            override fun onPlayerError(error: PlaybackException) {
                val activeSong = _playbackState.value.currentSong
                val localFallbackFile = activeSong?.path?.takeIf(String::isNotBlank)
                    ?.let { java.io.File(it) }
                    ?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
                val canTryFileFallback = activeSong != null &&
                    localFallbackFile != null &&
                    !fileFallbackAttemptedSongIds.contains(activeSong.id) &&
                    !activeSong.contentUriString.startsWith("file://", ignoreCase = true)

                val recoveryKind = classifyPlayerError(
                    error = error,
                    errorCode = error.errorCode,
                    hasReadableLocalFallback = canTryFileFallback
                )

                // 1. Auto-recover from Media3 SonicAudioProcessor pitch/speed buffer errors by locking 1.0x speed
                if (recoveryKind == PlayerErrorRecoveryKind.SONIC_AUDIO_PROCESSOR_RESET) {
                    val nowRealtime = android.os.SystemClock.elapsedRealtime()
                    val songId = activeSong?.id ?: -1L
                    val canRetrySonic = (songId != lastSonicRecoverySongId) || (nowRealtime - lastSonicRecoveryAtMs > 2_500L)
                    lastSonicRecoveryAtMs = nowRealtime
                    lastSonicRecoverySongId = songId
                    runCatching {
                        player.setPlaybackParameters(androidx.media3.common.PlaybackParameters(1f, 1f))
                    }
                    if (canRetrySonic && player.mediaItemCount > 0) {
                        val resumePos = currentPositionMs.coerceAtLeast(0L)
                        val resumeIdx = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
                        val shouldResume = _playbackState.value.isPlaying || player.playWhenReady
                        player.seekTo(resumeIdx, resumePos)
                        player.prepare()
                        if (shouldResume) {
                            player.playWhenReady = true
                            player.play()
                            startProgressTracker()
                        }
                        _playbackState.value = _playbackState.value.copy(playbackError = null)
                        return
                    }
                }

                // 2. Auto-heal stale MediaStore content:// URIs when the audio file still exists on disk
                if (recoveryKind == PlayerErrorRecoveryKind.STALE_URI_FILE_FALLBACK &&
                    activeSong != null &&
                    localFallbackFile != null
                ) {
                    fileFallbackAttemptedSongIds.add(activeSong.id)
                    val fileUri = android.net.Uri.fromFile(localFallbackFile)
                    resolvedFileUriOverrides[activeSong.id] = fileUri
                    val idx = player.currentMediaItemIndex
                    if (idx in 0 until player.mediaItemCount) {
                        val resumePos = currentPositionMs.coerceAtLeast(0L)
                        val shouldResume = _playbackState.value.isPlaying || player.playWhenReady
                        val healedItem = buildMediaItem(activeSong, loadArtworkBytes = false)
                        player.replaceMediaItem(idx, healedItem)
                        player.seekTo(idx, resumePos)
                        player.prepare()
                        if (shouldResume) {
                            player.playWhenReady = true
                            player.play()
                            startProgressTracker()
                        }
                        _playbackState.value = _playbackState.value.copy(playbackError = null)
                        return
                    }
                }

                consecutiveErrorCount++
                if (activeSong != null && recoveryKind == PlayerErrorRecoveryKind.MISSING_FILE_SKIP) {
                    resolvedFileUriOverrides.remove(activeSong.id)
                }
                com.example.util.CrashReporter.logNonFatal(
                    context,
                    "PlayerError",
                    error,
                    mapOf(
                        "errorCode" to error.errorCodeName,
                        "recoveryKind" to recoveryKind.name,
                        "currentSong" to (activeSong?.displayTitle ?: "None")
                    )
                )
                val friendlyError = when (recoveryKind) {
                    PlayerErrorRecoveryKind.MISSING_FILE_SKIP ->
                        "Track file is missing or was removed from storage"
                    PlayerErrorRecoveryKind.SONIC_AUDIO_PROCESSOR_RESET ->
                        "Audio speed processor reset; playback stabilized"
                    else ->
                        "Playback error: ${error.localizedMessage ?: "File inaccessible"}"
                }
                _playbackState.value = _playbackState.value.copy(
                    playbackError = friendlyError,
                    isPlaying = false
                )
                stopProgressTracker()
                flushSession(isFinal = false, pauseSegment = true)
                val queueSize = _playbackState.value.queue.size
                if (consecutiveErrorCount < queueSize && player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                } else {
                    consecutiveErrorCount = 0
                    if (recoveryKind != PlayerErrorRecoveryKind.MISSING_FILE_SKIP) {
                        player.prepare()
                    }
                }
            }
        }
        mainPlayerListener = listener
        player.addListener(listener)

        try {
            val filter = android.content.IntentFilter().apply {
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(volumeReceiver, filter)
            }
            context.contentResolver.registerContentObserver(
                android.provider.Settings.System.CONTENT_URI,
                true,
                volumeObserver
            )
            syncLastObservedVolumeState()
        } catch (_: Exception) {}

        // Register Audio Device Callback and Broadcast Receiver for Headphone auto-play
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && audioDeviceCallback != null) {
                audioManager?.registerAudioDeviceCallback(audioDeviceCallback, null)
            }
            val hpFilter = android.content.IntentFilter().apply {
                addAction(android.media.AudioManager.ACTION_HEADSET_PLUG)
                addAction(android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(headphoneReceiver, hpFilter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(headphoneReceiver, hpFilter)
            }

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                val existingDevs = audioManager?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                if (existingDevs != null) {
                    for (dev in existingDevs) {
                        if (isSupportedHeadphoneType(dev.type)) {
                            val key = getDeviceSignature(dev)
                            knownConnectedDevices.add(key)
                            lastAutoPlayedDeviceKey = key
                        }
                    }
                }
            }
            isHeadphoneDetectionInitialized = true
        } catch (_: Exception) {}

        sleepTimerManager.isPlaybackActive = {
            try {
                player.isPlaying || player.playWhenReady
            } catch (_: Throwable) {
                false
            }
        }
        sleepTimerManager.onTimerExpired = { handleSleepTimerExpired() }
        startPreviousQueuePersistenceActor()
        previousQueueOpChannel.trySend(PreviousQueueOp.ReloadFromDb)
        activeInstance = this
    }


    fun setDeviceVolumePercent(percent: Int) {
        try {
            val mgr = audioManager ?: return
            val max = mgr.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = ((percent.coerceIn(0, 100) / 100f) * max).toInt().coerceIn(0, max)
            mgr.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: Exception) {}
    }

    private fun transitionTargetVolume(requestedVolume: Float = 1.0f): Float =
        if (isAudioFocusDucked) minOf(requestedVolume, duckTargetVolume).coerceIn(0f, 1f)
        else requestedVolume.coerceIn(0f, 1f)

    fun performVolumeRampUp(durationMs: Int, startVolume: Float = player.volume, targetVolume: Float = 1.0f) {
        fadeJob?.cancel()
        if (durationMs <= 0) {
            player.volume = transitionTargetVolume(targetVolume)
            return
        }
        fadeJob = scope.launch(Dispatchers.Main) {
            try {
                val initial = startVolume.coerceIn(0f, 1f)
                player.volume = transitionTargetVolume(initial)
                val startTime = android.os.SystemClock.elapsedRealtime()
                while (true) {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startTime
                    if (elapsed >= durationMs) break
                    val fraction = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val currentTarget = transitionTargetVolume(targetVolume)
                    val current = initial + fraction * (currentTarget - initial)
                    player.volume = transitionTargetVolume(current)
                    delay(16L)
                }
                player.volume = transitionTargetVolume(targetVolume)
            } catch (_: Exception) {
            } finally {
                if (coroutineContext[Job]?.isCancelled != true) {
                    player.volume = transitionTargetVolume(targetVolume)
                }
            }
        }
    }

    /**
     * Proactively initializes and pre-buffers the outgoing track on [crossfadePlayer] a few seconds
     * before the crossfade trigger window so the handoff has zero ExoPlayer construction stall or
     * decoder startup lag. Only called when crossfade is enabled.
     */
    private fun prestageOutgoingTrackForCrossfade(song: Song, triggerPosMs: Long) {
        if (prestagedCrossfadeSongId == song.id || isCrossfadeTransitioning || crossfadeJob?.isActive == true) return
        prestagedCrossfadeSongId = song.id
        try {
            val cf = crossfadePlayer
            cf.playWhenReady = false
            cf.volume = 0f
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                currentPreferredDevice?.let { cf.setPreferredAudioDevice(it) }
            }
            cf.playbackParameters = player.playbackParameters
            crossfadeNormalizerProcessor.setTrack(song)
            cf.setMediaItem(buildMediaItem(song), triggerPosMs.coerceAtLeast(0L))
            cf.prepare()
        } catch (_: Exception) {
            prestagedCrossfadeSongId = null
        }
    }

    fun triggerOverlappingCrossfade(targetIndex: Int, durationMs: Long) {
        val queue = _playbackState.value.queue
        if (targetIndex !in queue.indices) return
        val currentSong = _playbackState.value.currentSong ?: return
        val targetSong = queue[targetIndex]
        val outgoingIndex = player.currentMediaItemIndex

        if (currentSong.durationMs in 1L..2000L || targetSong.durationMs in 1L..2000L) return

        val maxFade = if (currentSong.durationMs > 0L && targetSong.durationMs > 0L) {
            minOf(currentSong.durationMs / 2, targetSong.durationMs / 2, 12000L)
        } else 12000L
        val fadeDuration = durationMs.coerceIn(800L, maxOf(800L, maxFade))

        crossfadeJob?.cancel()
        hasTriggeredCrossfadeTransition = true

        crossfadeJob = scope.launch(Dispatchers.Main) {
            var transitionStarted = false
            try {
                // 1. Reuse pre-staged crossfadePlayer when ready, otherwise fast-prepare outgoing track A
                val cf = crossfadePlayer
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    currentPreferredDevice?.let { cf.setPreferredAudioDevice(it) }
                }
                cf.playbackParameters = player.playbackParameters
                crossfadeNormalizerProcessor.setTrack(currentSong)

                val isPrestagedReady = prestagedCrossfadeSongId == currentSong.id &&
                    cf.mediaItemCount > 0 &&
                    cf.playbackState != Player.STATE_IDLE &&
                    cf.playbackState != Player.STATE_ENDED

                if (!isPrestagedReady) {
                    cf.playWhenReady = false
                    cf.stop()
                    cf.clearMediaItems()
                    val currentPos = player.currentPosition.coerceAtLeast(0L)
                    cf.volume = 0f
                    cf.setMediaItem(buildMediaItem(currentSong), currentPos)
                    cf.prepare()
                } else {
                    cf.volume = 0f
                    val livePos = player.currentPosition.coerceAtLeast(0L)
                    val drift = kotlin.math.abs(cf.currentPosition - livePos)
                    if (drift > 65L) {
                        cf.seekTo(livePos + 20L)
                    }
                }

                // Wait briefly for crossfadePlayer to reach STATE_READY (fast LoadControl typically finishes in <50ms)
                var waitElapsed = 0L
                while (cf.playbackState != Player.STATE_READY && waitElapsed < 360L && coroutineContext[Job]?.isActive == true) {
                    delay(8L)
                    waitElapsed += 8L
                }
                if (cf.playbackState != Player.STATE_READY) {
                    prestagedCrossfadeSongId = null
                    hasTriggeredCrossfadeTransition = true
                    return@launch
                }
                if (player.currentMediaItemIndex != outgoingIndex ||
                    _playbackState.value.currentSong?.id != currentSong.id ||
                    !player.playWhenReady
                ) {
                    prestagedCrossfadeSongId = null
                    return@launch
                }

                // 2. Silent AudioTrack lockstep pre-roll: start crossfadePlayer at 0.0 volume and wait for actual
                // PCM clock advancement BEFORE touching primary player volume (eliminates cold AudioTrack dropouts)
                fadeJob?.cancel()
                fadeJob = null
                val initialPlayerVol = player.volume.coerceIn(0f, 1f)
                val liveStartPos = player.currentPosition.coerceAtLeast(0L)
                if (kotlin.math.abs(cf.currentPosition - liveStartPos) > 55L) {
                    cf.seekTo(liveStartPos + 36L)
                    var seekWait = 0L
                    while (cf.playbackState != Player.STATE_READY && seekWait < 110L && coroutineContext[Job]?.isActive == true) {
                        delay(8L)
                        seekWait += 8L
                    }
                }

                cf.volume = 0f
                cf.playWhenReady = true
                cf.play()

                val cfAnchorPos = cf.currentPosition.coerceAtLeast(0L)
                var cfWarmupWait = 0L
                while (cfWarmupWait < 160L && coroutineContext[Job]?.isActive == true) {
                    if (cf.isPlaying && (cf.currentPosition - cfAnchorPos) >= 12L) break
                    delay(8L)
                    cfWarmupWait += 8L
                }

                if (player.currentMediaItemIndex != outgoingIndex ||
                    _playbackState.value.currentSong?.id != currentSong.id ||
                    !player.playWhenReady
                ) {
                    prestagedCrossfadeSongId = null
                    return@launch
                }

                // Measure live streaming phase alignment once cf's AudioTrack is actually advancing
                var liveDrift = kotlin.math.abs(cf.currentPosition - player.currentPosition.coerceAtLeast(0L))
                if (liveDrift > 55L) {
                    val targetSyncPos = player.currentPosition.coerceAtLeast(0L) + 42L
                    cf.seekTo(targetSyncPos)
                    var resyncWait = 0L
                    while (resyncWait < 120L && coroutineContext[Job]?.isActive == true) {
                        if (cf.playbackState == Player.STATE_READY && cf.isPlaying && (cf.currentPosition - targetSyncPos) >= 8L) break
                        delay(8L)
                        resyncWait += 8L
                    }
                    liveDrift = kotlin.math.abs(cf.currentPosition - player.currentPosition.coerceAtLeast(0L))
                }

                // Phase-locked silky handoff when aligned; ultra-short zero-comb-filter micro-dip if an exotic VBR file drifts
                if (shouldUsePhaseLockedHandoff(liveDrift)) {
                    val handoffSteps = 6
                    for (step in 1..handoffSteps) {
                        if (coroutineContext[Job]?.isActive != true) return@launch
                        val t = step.toDouble() / handoffSteps.toDouble()
                        val primaryFactor = kotlin.math.cos(t * (Math.PI / 2.0)).toFloat()
                        val cfFactor = kotlin.math.sin(t * (Math.PI / 2.0)).toFloat()
                        player.volume = transitionTargetVolume((initialPlayerVol * primaryFactor).coerceIn(0f, 1f))
                        cf.volume = transitionTargetVolume((initialPlayerVol * cfFactor).coerceIn(0f, 1f))
                        delay(10L)
                    }
                } else {
                    // Prevent audible echo/comb-filtering by cleanly ducking primary then lifting crossfadePlayer
                    for (step in 1..3) {
                        if (coroutineContext[Job]?.isActive != true) return@launch
                        val frac = 1f - (step / 3f)
                        player.volume = transitionTargetVolume(initialPlayerVol * frac)
                        delay(8L)
                    }
                    player.volume = 0f
                    for (step in 1..3) {
                        if (coroutineContext[Job]?.isActive != true) return@launch
                        val frac = step / 3f
                        cf.volume = transitionTargetVolume(initialPlayerVol * frac)
                        delay(8L)
                    }
                }

                // 3. Primary player is now silent -> switch cleanly to incoming track B from 0:00
                prestagedCrossfadeSongId = null
                applyTrackToNormalizers(targetSong, updatePrimary = true, updateCrossfade = false)
                isCrossfadeTransitioning = true
                transitionStarted = true
                player.volume = 0.0f
                player.seekTo(targetIndex, 0L)
                player.playWhenReady = true
                player.play()

                // Fast-start LoadControl (120ms) brings Track B up quickly; wait briefly until PCM starts advancing (no ~1s hold)
                val maxIncomingWaitMs = minOf(fadeDuration / 4L, 380L)
                var incomingWait = 0L
                while (player.playWhenReady &&
                    player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED &&
                    incomingWait < maxIncomingWaitMs &&
                    coroutineContext[Job]?.isActive == true
                ) {
                    if (player.isPlaying && (player.currentPosition > 0L || incomingWait >= 120L)) break
                    delay(8L)
                    incomingWait += 8L
                }
                if (!player.playWhenReady || player.playbackState == Player.STATE_IDLE) return@launch

                // 4. High-resolution 10ms smoothstep equal-power crossfade curve (zero corner clicks, constant perceived loudness)
                val effectiveFadeMs = (fadeDuration - incomingWait.coerceAtMost(fadeDuration / 4L)).coerceAtLeast(500L)
                val startTime = android.os.SystemClock.elapsedRealtime()
                while (coroutineContext[Job]?.isActive == true) {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startTime
                    if (elapsed >= effectiveFadeMs) break

                    // If outgoing track A reaches natural EOF early, smoothly finish bringing Track B up to unity
                    if (cf.playbackState == Player.STATE_ENDED || cf.playbackState == Player.STATE_IDLE) {
                        val currentIn = player.volume.coerceIn(0f, 1f)
                        val finishMs = minOf(220L, (effectiveFadeMs - elapsed).coerceAtLeast(80L))
                        val finishStart = android.os.SystemClock.elapsedRealtime()
                        while (coroutineContext[Job]?.isActive == true) {
                            val fElapsed = android.os.SystemClock.elapsedRealtime() - finishStart
                            if (fElapsed >= finishMs) break
                            val fFrac = (fElapsed.toFloat() / finishMs.toFloat()).coerceIn(0f, 1f)
                            val blended = currentIn + (1f - currentIn) * fFrac
                            player.volume = transitionTargetVolume(blended)
                            delay(10L)
                        }
                        break
                    }

                    val (outVol, inVol) = computeCrossfadeGainPair(
                        elapsedMs = elapsed,
                        totalFadeMs = effectiveFadeMs,
                        initialOutVolume = initialPlayerVol
                    )

                    cf.volume = transitionTargetVolume(outVol)
                    player.volume = transitionTargetVolume(inVol)
                    delay(10L)
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Deliberately cancelled
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Error during crossfadeJob execution", e)
            } finally {
                val wasCancelled = coroutineContext[Job]?.isCancelled == true
                prestagedCrossfadeSongId = null
                try {
                    _crossfadePlayer?.volume = 0f
                    _crossfadePlayer?.playWhenReady = false
                    _crossfadePlayer?.stop()
                    _crossfadePlayer?.clearMediaItems()
                } catch (_: Exception) {}
                if (transitionStarted && !wasCancelled && player.playWhenReady && !isFadingOutToPause) {
                    player.volume = transitionTargetVolume()
                }
                isCrossfadeTransitioning = false
            }
        }
    }

    fun performVolumeRampDown(durationMs: Int, onComplete: () -> Unit) {
        fadeJob?.cancel()
        if (durationMs <= 0) {
            onComplete()
            return
        }
        fadeJob = scope.launch(Dispatchers.Main) {
            try {
                val initial = player.volume.coerceIn(0f, 1f)
                val startTime = android.os.SystemClock.elapsedRealtime()
                while (true) {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startTime
                    if (elapsed >= durationMs) break
                    val fraction = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val current = initial * (1f - fraction)
                    player.volume = current.coerceIn(0f, 1f)
                    delay(16L)
                }
                player.volume = 0f
                onComplete()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                onComplete()
            }
        }
    }

    private fun pauseFromAudioFocus() {
        val wasApplying = applyingJamSnapshot
        if (jamPlaybackActive) applyingJamSnapshot = true
        try {
            pauseInternal()
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    private fun resumeFromInterruption() {
        if (isSleepTimerFinalStopping || isCastPlaybackActive) return
        val alreadyPlaying = !isFadingOutToPause && (player.isPlaying || _playbackState.value.isPlaying)
        if (alreadyPlaying) return
        val wasApplying = applyingJamSnapshot
        if (jamPlaybackActive) applyingJamSnapshot = true
        try {
            if (fadeInMs > 0) {
                playWithFade(fadeInMs, fromAutoResume = true)
            } else {
                play(fromAutoResume = true)
            }
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    /**
     * Smooth, flicker-free post-call auto-resume:
     * Pre-mutes ExoPlayer before unpausing so the newly restored media audio sink/Bluetooth A2DP
     * route can lock cleanly (~80ms), then glides volume up with a cubic ease-in curve over
     * at least 650ms (or the user's configured fadeInMs if longer).
     */
    private fun resumeFromPhoneCall() {
        if (isSleepTimerFinalStopping || isCastPlaybackActive) return
        if (audioFocusManager.hasActiveInterruption() || audioFocusManager.userManuallyPausedOrStopped) return
        val alreadyPlaying = !isFadingOutToPause && (player.isPlaying || _playbackState.value.isPlaying)
        if (alreadyPlaying) return

        val queue = _playbackState.value.queue
        if (player.mediaItemCount == 0 && queue.isEmpty()) return

        postCallResumeJob?.cancel()
        postCallResumeJob = null
        fadeJob?.cancel()
        fadeJob = null
        cancelCrossfade(resetVolume = false)
        cancelZeroVolumeTimers()
        wasPausedByZeroVolume = false
        syncLastObservedVolumeState()
        suppressAutoPauseUntilNonZeroVolume = false
        isFadingOutToPause = false
        isAudioFocusDucked = false

        val wasApplying = applyingJamSnapshot
        if (jamPlaybackActive) applyingJamSnapshot = true
        try {
            if (!audioFocusManager.hasAudioFocus) {
                audioFocusManager.requestAudioFocus()
            }
            if (player.mediaItemCount == 0 && queue.isNotEmpty()) {
                val mediaItems = queue.map { buildMediaItem(it) }
                val idx = _playbackState.value.queueIndex.coerceIn(queue.indices)
                val safePos = _playbackState.value.positionMs.coerceAtLeast(0L)
                player.setMediaItems(mediaItems, idx, safePos)
                player.prepare()
            } else if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            } else if (player.playbackState == Player.STATE_ENDED) {
                val idx = _playbackState.value.queueIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
                player.seekTo(idx, 0L)
                player.prepare()
            }

            // Mute BEFORE starting playback so the HAL/A2DP sink stabilizes with zero stutter or pop
            player.volume = 0.0f
            _playbackState.value = _playbackState.value.copy(isPlaying = true, playbackError = null)
            com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, true)
            player.playWhenReady = true
            player.play()
            startProgressTracker()
            startMusicPlaybackService()
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)

            val rampDurationMs = maxOf(effectiveFadeInMs, 650).coerceIn(650, 10_000)
            postCallResumeJob = scope.launch(Dispatchers.Main) {
                try {
                    // Brief silent sink-lock window so stale SCO/HAL buffers drain silently
                    delay(80L)
                    if (!player.playWhenReady || isFadingOutToPause || audioFocusManager.hasActiveInterruption()) {
                        return@launch
                    }
                    val startTime = android.os.SystemClock.elapsedRealtime()
                    while (true) {
                        if (!player.playWhenReady || isFadingOutToPause || audioFocusManager.hasActiveInterruption()) {
                            return@launch
                        }
                        val elapsed = android.os.SystemClock.elapsedRealtime() - startTime
                        if (elapsed >= rampDurationMs) break
                        val t = (elapsed.toFloat() / rampDurationMs.toFloat()).coerceIn(0f, 1f)
                        // Cubic smoothstep ease-in eliminates abrupt audible edge on post-call resume
                        val eased = t * t * (3f - 2f * t)
                        val target = transitionTargetVolume(1.0f)
                        player.volume = (eased * target).coerceIn(0f, 1f)
                        delay(16L)
                    }
                    if (player.playWhenReady && !isFadingOutToPause && !audioFocusManager.hasActiveInterruption()) {
                        player.volume = transitionTargetVolume(1.0f)
                    }
                } catch (_: Exception) {
                }
            }
        } finally {
            applyingJamSnapshot = wasApplying
        }
    }

    fun pause() {
        if (dispatchJamCommand(JamPlaybackAction.PAUSE)) return
        if (isCastPlaybackActive) {
            audioFocusManager.cancelPendingResume()
            pauseLocalSilentlyForCast()
            com.example.cast.CastManager.activeInstance?.setRemotePlayState(false)
            _playbackState.value = _playbackState.value.copy(isPlaying = false)
            com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, false)
            notifyCastMediaSessionStateChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            return
        }
        audioFocusManager.cancelPendingResume()
        pauseInternal()
    }

    private fun pauseInternal(fromZeroVolume: Boolean = false) {
        isFadingOutToPause = false
        isAudioFocusDucked = false
        zeroVolumeVerifyJob?.cancel()
        zeroVolumeVerifyJob = null
        wasPausedByZeroVolume = fromZeroVolume
        if (fromZeroVolume) {
            startZeroVolumeResumeMonitor()
        } else {
            zeroVolumeResumeMonitorJob?.cancel()
            zeroVolumeResumeMonitorJob = null
        }
        cancelCrossfade(resetVolume = true)
        postCallResumeJob?.cancel()
        postCallResumeJob = null
        fadeJob?.cancel()
        fadeJob = null
        player.playWhenReady = false
        player.pause()
        player.volume = transitionTargetVolume()
        val curPos = if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) player.currentPosition else currentPositionMs
        currentPositionMs = curPos
        _playbackPositionMs.value = curPos
        _playbackState.value = _playbackState.value.copy(isPlaying = false, positionMs = curPos)
        com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, false)
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
    }

    fun pauseWithFade(customFadeOutMs: Int? = null, fromZeroVolume: Boolean = false) {
        if (!fromZeroVolume && dispatchJamCommand(JamPlaybackAction.PAUSE)) return
        if (isCastPlaybackActive) {
            if (!fromZeroVolume) pause()
            return
        }
        if (!fromZeroVolume) {
            audioFocusManager.cancelPendingResume()
        }
        zeroVolumeVerifyJob?.cancel()
        zeroVolumeVerifyJob = null
        wasPausedByZeroVolume = fromZeroVolume
        if (fromZeroVolume) {
            startZeroVolumeResumeMonitor()
        } else {
            zeroVolumeResumeMonitorJob?.cancel()
            zeroVolumeResumeMonitorJob = null
        }
        val duration = (customFadeOutMs ?: fadeOutMs).coerceIn(0, 10000)
        val curPos = if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) player.currentPosition else currentPositionMs
        currentPositionMs = curPos
        _playbackPositionMs.value = curPos
        // Immediately flip UI, notification, and widget state to paused (0ms latency)
        // while keeping audio fading out smoothly in the background!
        isFadingOutToPause = true
        _playbackState.value = _playbackState.value.copy(isPlaying = false, positionMs = curPos)
        com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, false)
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()

        if (duration > 0 && (player.isPlaying || player.playWhenReady)) {
            performVolumeRampDown(duration) {
                isFadingOutToPause = false
                player.playWhenReady = false
                player.pause()
                player.volume = 1.0f
                val finalPos = if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) player.currentPosition else currentPositionMs
                currentPositionMs = finalPos
                _playbackPositionMs.value = finalPos
                _playbackState.value = _playbackState.value.copy(isPlaying = false, positionMs = finalPos)
                updateNotificationLayout()
                com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                persistPlaybackStateNow()
            }
        } else {
            isFadingOutToPause = false
            pauseInternal(fromZeroVolume = fromZeroVolume)
        }
    }

    fun play(fromAutoResume: Boolean = false) {
        if (dispatchJamCommand(JamPlaybackAction.PLAY)) return
        if (isCastPlaybackActive) {
            pauseLocalSilentlyForCast()
            val cm = com.example.cast.CastManager.activeInstance
            val curSong = _playbackState.value.currentSong
            if (cm != null && cm.sessionState.value.castingSong == null && curSong != null) {
                cm.castSong(curSong, currentPositionMs.coerceAtLeast(0L))
            } else {
                cm?.setRemotePlayState(true)
            }
            _playbackState.value = _playbackState.value.copy(isPlaying = true, playbackError = null)
            com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, true)
            startMusicPlaybackService()
            notifyCastMediaSessionStateChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
            return
        }
        cancelZeroVolumeTimers()
        wasPausedByZeroVolume = false
        syncLastObservedVolumeState()
        if (!fromAutoResume) {
            lastExplicitUserPlayAtMs = android.os.SystemClock.elapsedRealtime()
            val curVol = currentMusicStreamVolume()
            suppressAutoPauseUntilNonZeroVolume = (curVol == 0 || isMusicStreamMuted())
            audioFocusManager.onUserPlayRequested()
        } else {
            suppressAutoPauseUntilNonZeroVolume = false
        }
        val wasFadingOut = isFadingOutToPause
        isFadingOutToPause = false
        isAudioFocusDucked = false
        if (!fromAutoResume || !audioFocusManager.hasAudioFocus) {
            audioFocusManager.requestAudioFocus()
        }
        postCallResumeJob?.cancel()
        postCallResumeJob = null
        fadeJob?.cancel()
        fadeJob = null
        player.volume = transitionTargetVolume()

        val queue = _playbackState.value.queue
        if (player.mediaItemCount == 0 && queue.isEmpty()) {
            return
        }
        if (player.mediaItemCount == 0 && queue.isNotEmpty()) {
            val mediaItems = queue.map { buildMediaItem(it) }
            val idx = _playbackState.value.queueIndex.coerceIn(queue.indices)
            val safePos = _playbackState.value.positionMs.coerceAtLeast(0L)
            player.setMediaItems(mediaItems, idx, safePos)
            player.prepare()
        } else if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        } else if (player.playbackState == Player.STATE_ENDED) {
            val idx = _playbackState.value.queueIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
            player.seekTo(idx, 0L)
            player.prepare()
        }

        // Immediately update UI, notification, and widgets to playing state (0ms latency)
        _playbackState.value = _playbackState.value.copy(isPlaying = true, playbackError = null)
        com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, true)
        player.playWhenReady = true
        if (!wasFadingOut || !player.isPlaying) {
            player.play()
        }
        startProgressTracker()
        startMusicPlaybackService()
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
    }

    fun playWithFade(customFadeInMs: Int? = null, fromAutoResume: Boolean = false) {
        if (dispatchJamCommand(JamPlaybackAction.PLAY)) return
        if (isCastPlaybackActive) {
            play(fromAutoResume = fromAutoResume)
            return
        }
        cancelZeroVolumeTimers()
        wasPausedByZeroVolume = false
        syncLastObservedVolumeState()
        if (!fromAutoResume) {
            lastExplicitUserPlayAtMs = android.os.SystemClock.elapsedRealtime()
            val curVol = currentMusicStreamVolume()
            suppressAutoPauseUntilNonZeroVolume = (curVol == 0 || isMusicStreamMuted())
            audioFocusManager.onUserPlayRequested()
        } else {
            suppressAutoPauseUntilNonZeroVolume = false
        }
        val wasFadingOut = isFadingOutToPause
        val currentVolBeforeResume = player.volume.coerceIn(0f, 1f)
        isFadingOutToPause = false
        isAudioFocusDucked = false
        if (!fromAutoResume || !audioFocusManager.hasAudioFocus) {
            audioFocusManager.requestAudioFocus()
        }
        postCallResumeJob?.cancel()
        postCallResumeJob = null
        fadeJob?.cancel()
        fadeJob = null
        val duration = (customFadeInMs ?: fadeInMs).coerceIn(0, 10000)

        val queue = _playbackState.value.queue
        if (player.mediaItemCount == 0 && queue.isEmpty()) {
            return
        }
        if (player.mediaItemCount == 0 && queue.isNotEmpty()) {
            val mediaItems = queue.map { buildMediaItem(it) }
            val idx = _playbackState.value.queueIndex.coerceIn(queue.indices)
            val safePos = _playbackState.value.positionMs.coerceAtLeast(0L)
            player.setMediaItems(mediaItems, idx, safePos)
            player.prepare()
        } else if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        } else if (player.playbackState == Player.STATE_ENDED) {
            val idx = _playbackState.value.queueIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
            player.seekTo(idx, 0L)
            player.prepare()
        }

        // Immediately update UI, notification, and widgets to playing state (0ms latency)
        // before starting the volume ramp-up so the Play/Pause button responds instantaneously!
        _playbackState.value = _playbackState.value.copy(isPlaying = true, playbackError = null)
        com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, true)

        if (duration > 0) {
            val startVol = if (wasFadingOut && player.isPlaying) currentVolBeforeResume else 0.0f
            player.volume = startVol
            player.playWhenReady = true
            if (!player.isPlaying) {
                player.play()
            }
            startProgressTracker()
            performVolumeRampUp(duration, startVolume = startVol, targetVolume = 1.0f)
        } else {
            player.volume = 1.0f
            player.playWhenReady = true
            if (!player.isPlaying) {
                player.play()
            }
            startProgressTracker()
        }
        startMusicPlaybackService()
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
    }

    fun togglePlayPause() {
        if (isCastPlaybackActive) {
            if (_playbackState.value.isPlaying) pause() else play()
            return
        }
        val currentlyPlaying = if (isFadingOutToPause) false else (_playbackState.value.isPlaying || player.isPlaying)
        if (currentlyPlaying) {
            if (effectiveFadeOutMs > 0) {
                pauseWithFade()
            } else {
                pause()
            }
        } else {
            if (effectiveFadeInMs > 0) {
                playWithFade()
            } else {
                play()
            }
        }
    }

    fun skipToNext() {
        if (dispatchJamCommand(JamPlaybackAction.SKIP_NEXT)) return
        if (isCastPlaybackActive) {
            if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
                turnRepeatOneOff()
            }
            val queue = _playbackState.value.queue
            if (queue.isEmpty()) return
            val curIdx = _playbackState.value.queueIndex
            val targetIdx = when {
                curIdx + 1 < queue.size -> curIdx + 1
                _playbackState.value.repeatMode == Player.REPEAT_MODE_ALL -> 0
                else -> -1
            }
            if (targetIdx >= 0) {
                val nextSong = selectQueueIndexForRemoteCast(targetIdx)
                if (nextSong != null) {
                    com.example.cast.CastManager.activeInstance?.castSong(nextSong, 0L, queueIndex = targetIdx)
                }
            }
            return
        }
        if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
            turnRepeatOneOff()
        }
        val targetIdx = if (player.hasNextMediaItem()) {
            player.currentMediaItemIndex + 1
        } else if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL && _playbackState.value.queue.isNotEmpty()) {
            0
        } else -1

        if (targetIdx == -1) return

        cancelCrossfade(resetVolume = true)
        fadeJob?.cancel()
        fadeJob = null
        player.volume = transitionTargetVolume()

        val wasPlaying = player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
        val targetSong = _playbackState.value.queue.getOrNull(targetIdx)

        currentPositionMs = 0L
        _playbackPositionMs.value = 0L
        if (targetSong != null) {
            _playbackState.value = _playbackState.value.copy(
                currentSong = targetSong,
                queueIndex = targetIdx,
                positionMs = 0L,
                durationMs = if (targetSong.durationMs > 0L) targetSong.durationMs else _playbackState.value.durationMs,
                isPlaying = wasPlaying,
                playbackError = null
            )
        }

        player.seekTo(targetIdx, 0L)
        player.prepare()
        if (wasPlaying && !isSleepTimerFinalStopping) {
            player.playWhenReady = true
            player.play()
            startProgressTracker()
        } else {
            player.playWhenReady = false
            player.pause()
            stopProgressTracker()
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
    }

    fun skipToPrevious() {
        if (dispatchJamCommand(JamPlaybackAction.SKIP_PREVIOUS)) return
        if (isCastPlaybackActive) {
            val remotePos = maxOf(
                currentPositionMs,
                com.example.cast.CastManager.activeInstance?.sessionState?.value?.remotePositionMs ?: 0L
            )
            if (remotePos > 3000L) {
                seekTo(0L)
                return
            }
            if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
                turnRepeatOneOff()
            }
            val queue = _playbackState.value.queue
            if (queue.isEmpty()) return
            val curIdx = _playbackState.value.queueIndex
            val targetIdx = when {
                curIdx - 1 >= 0 -> curIdx - 1
                _playbackState.value.repeatMode == Player.REPEAT_MODE_ALL -> queue.lastIndex
                else -> -1
            }
            if (targetIdx >= 0) {
                val prevSong = selectQueueIndexForRemoteCast(targetIdx)
                if (prevSong != null) {
                    com.example.cast.CastManager.activeInstance?.castSong(prevSong, 0L, queueIndex = targetIdx)
                }
            }
            return
        }
        val effectivePos = maxOf(
            if (player.currentPosition >= 0L && player.currentPosition != C.TIME_UNSET) player.currentPosition else 0L,
            currentPositionMs,
            _playbackState.value.positionMs
        )
        if (effectivePos > 3000L) {
            cancelCrossfade(resetVolume = true)
            fadeJob?.cancel()
            fadeJob = null
            player.volume = transitionTargetVolume()
            val wasPlaying = player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
            currentPositionMs = 0L
            _playbackPositionMs.value = 0L
            _playbackState.value = _playbackState.value.copy(positionMs = 0L, isPlaying = wasPlaying)
            player.seekTo(0L)
            player.prepare()
            if (wasPlaying) {
                player.playWhenReady = true
                player.play()
                if (fadeInMs > 0) {
                    performVolumeRampUp(fadeInMs.coerceIn(0, 10000), startVolume = 0.0f, targetVolume = 1.0f)
                } else {
                    player.volume = transitionTargetVolume()
                }
                startProgressTracker()
            } else {
                player.playWhenReady = false
                player.pause()
                stopProgressTracker()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        } else {
            if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
                turnRepeatOneOff()
            }
            val targetIdx = if (player.hasPreviousMediaItem()) {
                player.currentMediaItemIndex - 1
            } else if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL && _playbackState.value.queue.isNotEmpty()) {
                (_playbackState.value.queue.size - 1).coerceAtLeast(0)
            } else -1

            if (targetIdx == -1) return

            cancelCrossfade(resetVolume = true)
            fadeJob?.cancel()
            fadeJob = null
            player.volume = transitionTargetVolume()

            val wasPlaying = player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
            val targetSong = _playbackState.value.queue.getOrNull(targetIdx)

            currentPositionMs = 0L
            _playbackPositionMs.value = 0L
            if (targetSong != null) {
                _playbackState.value = _playbackState.value.copy(
                    currentSong = targetSong,
                    queueIndex = targetIdx,
                    positionMs = 0L,
                    durationMs = if (targetSong.durationMs > 0L) targetSong.durationMs else _playbackState.value.durationMs,
                    isPlaying = wasPlaying,
                    playbackError = null
                )
            }

            player.seekTo(targetIdx, 0L)
            player.prepare()
            if (wasPlaying) {
                player.playWhenReady = true
                player.play()
                startProgressTracker()
            } else {
                player.playWhenReady = false
                player.pause()
                stopProgressTracker()
            }
            updateNotificationLayout()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        }
    }

    fun seekTo(positionMs: Long) {
        if (dispatchJamCommand(JamPlaybackAction.SEEK, positionMs.coerceAtLeast(0L))) return
        val safePos = positionMs.coerceAtLeast(0L)
        if (isCastPlaybackActive) {
            currentPositionMs = safePos
            _playbackPositionMs.value = safePos
            com.example.cast.CastManager.activeInstance?.seekRemote(safePos)
            val dur = resolveEffectiveDurationMs()
            com.example.widget.WidgetUpdateManager.updateWidgetsProgress(context, safePos, dur)
            notifyLiveMetadataChanged()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            return
        }
        cancelCrossfade(resetVolume = true)
        currentPositionMs = safePos
        _playbackPositionMs.value = safePos
        _playbackState.value = _playbackState.value.copy(positionMs = safePos)
        player.seekTo(safePos)
        notifyLiveMetadataChanged()
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
    }

    fun seekForward(deltaMs: Long = 10000L) {
        val cur = if (isCastPlaybackActive) {
            currentPositionMs.coerceAtLeast(0L)
        } else if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) {
            player.currentPosition
        } else {
            _playbackState.value.positionMs
        }
        val dur = resolveEffectiveDurationMs()
        val target = if (dur > 0) (cur + deltaMs).coerceAtMost(dur) else cur + deltaMs
        seekTo(target)
    }

    fun seekBackward(deltaMs: Long = 10000L) {
        val cur = if (isCastPlaybackActive) {
            currentPositionMs.coerceAtLeast(0L)
        } else if (player.currentPosition > 0L && player.currentPosition != androidx.media3.common.C.TIME_UNSET) {
            player.currentPosition
        } else {
            _playbackState.value.positionMs
        }
        val target = (cur - deltaMs).coerceAtLeast(0L)
        seekTo(target)
    }

    fun toggleShuffle(): String {
        if (jamPlaybackActive) return "Shuffle is unavailable during Jam playback"
        val currentShuffle = _playbackState.value.isShuffleEnabled
        val newShuffle = !currentShuffle
        val message = when {
            newShuffle && smartQueueEnabled -> "Smart Shuffle: On"
            newShuffle -> "Shuffle: On"
            else -> "Shuffle: Off"
        }

        if (originalQueue.isEmpty() && _playbackState.value.queue.isNotEmpty()) {
            originalQueue = _playbackState.value.queue
        }

        if (originalQueue.isEmpty()) {
            _playbackState.value = _playbackState.value.copy(isShuffleEnabled = newShuffle)
            return message
        }

        fadeJob?.cancel()
        fadeJob = null
        player.volume = 1.0f

        val castingNow = isCastPlaybackActive
        val wasPlaying = if (castingNow) {
            _playbackState.value.isPlaying
        } else {
            player.isPlaying || player.playWhenReady || _playbackState.value.isPlaying
        }
        val currentSong = _playbackState.value.currentSong
        val currentPos = if (castingNow) currentPositionMs else player.currentPosition
        val safePos = if (currentPos > 0L && currentPos != C.TIME_UNSET) currentPos else _playbackState.value.positionMs.coerceAtLeast(0L)

        val newQueue = if (newShuffle) {
            buildShuffledQueue(originalQueue, anchorSong = currentSong)
        } else {
            originalQueue
        }
        val newIndex = if (currentSong != null) {
            val idx = newQueue.indexOfFirst { it.id == currentSong.id }
            if (idx >= 0) idx else 0
        } else 0

        val targetSong = newQueue.getOrNull(newIndex) ?: currentSong

        _playbackState.value = _playbackState.value.copy(
            isShuffleEnabled = newShuffle,
            queue = newQueue,
            queueIndex = newIndex,
            currentSong = targetSong,
            positionMs = safePos,
            isPlaying = wasPlaying,
            playbackError = null
        )

        val mediaItems = newQueue.map { buildMediaItem(it) }
        if (mediaItems.isNotEmpty()) {
            val safeIndex = newIndex.coerceIn(mediaItems.indices)
            player.setMediaItems(mediaItems, safeIndex, safePos)
            player.prepare()
            if (castingNow) {
                player.playWhenReady = false
                player.pause()
                com.example.cast.CastManager.activeInstance?.syncUpcomingQueue()
            } else if (wasPlaying) {
                play()
            } else {
                player.pause()
                player.playWhenReady = false
            }
        }
        updateNotificationLayout()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        persistPlaybackStateNow()
        triggerQueueLoudnessAnalysis(newQueue, newIndex)
        return message
    }

    fun toggleRepeat(): String {
        if (jamPlaybackActive) return "Repeat is unavailable during Jam playback"
        val nextMode = when (_playbackState.value.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        setRepeatMode(nextMode)
        return when (nextMode) {
            Player.REPEAT_MODE_ALL -> "Repeat All"
            Player.REPEAT_MODE_ONE -> "Repeat Current Track"
            else -> "Repeat Off"
        }
    }

    internal fun shouldTriggerCrossfadeAt(currentPos: Long, totalDur: Long): Boolean {
        val configuredCrossfadeMs = (effectiveCrossfadeDurationSec * 1000L).coerceIn(0L, 12000L)
        val crossfadeMs = if (configuredCrossfadeMs > 0L) {
            maxOf(configuredCrossfadeMs, effectiveFadeInMs.coerceIn(0, 10000).toLong(), effectiveFadeOutMs.coerceIn(0, 10000).toLong())
                .coerceAtMost(12000L)
        } else 0L
        val sleepState = sleepTimerManager.state.value
        val isFinalSleepTrack = sleepState.isActive && (
            (sleepState.mode == "SONGS" && (sleepState.isFinalTrack || sleepState.isFinalSleepTrack)) ||
            (sleepState.mode == "TIME" && (sleepState.isWaitingForCurrentTrackToEnd || sleepState.remainingSeconds <= 0L))
        )
        val isRepeatOne = _playbackState.value.repeatMode == Player.REPEAT_MODE_ONE ||
            player.repeatMode == Player.REPEAT_MODE_ONE ||
            repeatOneRemainingPlays > 0
        val reliableDur = if (totalDur > 2000L) totalDur else (_playbackState.value.currentSong?.durationMs ?: 0L)
        val canCrossfade = !isFinalSleepTrack && !isRepeatOne && crossfadeMs > 0L && reliableDur > (crossfadeMs + 2000L) && currentPos >= 1500L
        return canCrossfade && (reliableDur - currentPos) in 150L..crossfadeMs
    }

    private fun startProgressTracker() {
        stopProgressTracker()
        progressUpdateJob = scope.launch(Dispatchers.Main) {
            try {
                var lastWidgetSec = -1L
                var lastFocusPollAtMs = 0L
                var inCrossfadeZone = false
                var approachingCrossfade = false
                var inTrackEndFadeOut = false
                while (player.isPlaying || (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE)) {
                    inCrossfadeZone = false
                    approachingCrossfade = false
                    inTrackEndFadeOut = false
                    if (player.isPlaying) {
                        val nowElapsedMs = android.os.SystemClock.elapsedRealtime()
                        if (lastFocusPollAtMs == 0L || (nowElapsedMs - lastFocusPollAtMs) >= 1_800L) {
                            lastFocusPollAtMs = nowElapsedMs
                            audioFocusManager.pollActiveCallStateWhilePlaying()
                            if (!isFadingOutToPause && !isCastPlaybackActive && pauseOnZeroVolume) {
                                val curVol = currentMusicStreamVolume()
                                val curMuted = isMusicStreamMuted()
                                if (curMuted || curVol == 0) {
                                    evaluateZeroVolumeStateOnMain(
                                        explicitVolume = null,
                                        fromBroadcast = false,
                                        explicitMuted = curMuted
                                    )
                                } else if (curVol > 0) {
                                    syncLastObservedVolumeState()
                                    suppressAutoPauseUntilNonZeroVolume = false
                                }
                            }
                        }
                        if (!player.isPlaying) break
                        var currentPos = player.currentPosition.coerceAtLeast(0L)
                        val activeSongId = _playbackState.value.currentSong?.id ?: 0L
                        val loopTargetStart = com.example.util.SonicStudioEngine.checkAndConsumeLoopTrigger(activeSongId, currentPos)
                        if (loopTargetStart != null) {
                            player.seekTo(loopTargetStart)
                            currentPos = loopTargetStart
                        }
                        val rawDur = player.duration
                        val totalDur = if (rawDur > 0L && rawDur != androidx.media3.common.C.TIME_UNSET) rawDur else 0L

                        // Seamless Audio Crossfade Transition
                        val configuredCrossfadeMs = (effectiveCrossfadeDurationSec * 1000L).coerceIn(0L, 12000L)
                        val crossfadeMs = if (configuredCrossfadeMs > 0L) {
                            maxOf(configuredCrossfadeMs, effectiveFadeInMs.coerceIn(0, 10000).toLong(), effectiveFadeOutMs.coerceIn(0, 10000).toLong())
                                .coerceAtMost(12000L)
                        } else 0L
                        val sleepState = sleepTimerManager.state.value
                        val isFinalSleepTrack = sleepState.isActive && (
                            (sleepState.mode == "SONGS" && (sleepState.isFinalTrack || sleepState.isFinalSleepTrack)) ||
                            (sleepState.mode == "TIME" && (sleepState.isWaitingForCurrentTrackToEnd || sleepState.remainingSeconds <= 0L))
                        )
                        val isRepeatOne = _playbackState.value.repeatMode == Player.REPEAT_MODE_ONE ||
                            player.repeatMode == Player.REPEAT_MODE_ONE ||
                            repeatOneRemainingPlays > 0
                        val reliableDur = if (totalDur > 2000L) totalDur else (_playbackState.value.currentSong?.durationMs ?: 0L)
                        inCrossfadeZone = shouldTriggerCrossfadeAt(currentPos, totalDur)
                        val trackEndFadeOutMs = effectiveFadeOutMs.coerceIn(0, 10000).toLong()
                        val effectiveEndFadeWindowMs = trackEndFadeOutMs
                        // Never attenuate the outgoing tail when true gapless playback is active and crossfade is off
                        inTrackEndFadeOut = !effectiveGaplessPlayback && crossfadeMs <= 0L && !isRepeatOne &&
                            effectiveEndFadeWindowMs > 0L &&
                            reliableDur > (effectiveEndFadeWindowMs + 2000L) && currentPos >= 1500L &&
                            (reliableDur - currentPos) <= effectiveEndFadeWindowMs

                        if (inCrossfadeZone && !hasTriggeredCrossfadeTransition && !isCrossfadeTransitioning) {
                            val nextIdx = if (player.hasNextMediaItem()) {
                                val nextCandidate = player.nextMediaItemIndex
                                if (nextCandidate != androidx.media3.common.C.INDEX_UNSET) nextCandidate else player.currentMediaItemIndex + 1
                            } else if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL && _playbackState.value.queue.isNotEmpty()) {
                                0
                            } else -1

                            if (nextIdx in _playbackState.value.queue.indices) {
                                hasTriggeredCrossfadeTransition = true
                                val crossfadeDur = crossfadeMs.coerceIn(800L, 12000L)
                                triggerOverlappingCrossfade(nextIdx, crossfadeDur)
                            }
                        } else if (crossfadeMs > 0L && reliableDur > (crossfadeMs + 1000L) && (reliableDur - currentPos) > crossfadeMs) {
                            hasTriggeredCrossfadeTransition = false
                            val remBeforeCrossfade = reliableDur - currentPos
                            if (!isFinalSleepTrack && !isRepeatOne && !isCrossfadeTransitioning) {
                                // Proactively pre-stage outgoing track on crossfadePlayer 1..5.5s before trigger window
                                if (remBeforeCrossfade in (crossfadeMs + 600L)..(crossfadeMs + 5500L)) {
                                    val currSongObj = _playbackState.value.currentSong
                                    val hasUpcoming = player.hasNextMediaItem() ||
                                        (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL && _playbackState.value.queue.size > 1)
                                    if (currSongObj != null && hasUpcoming) {
                                        prestageOutgoingTrackForCrossfade(
                                            song = currSongObj,
                                            triggerPosMs = (reliableDur - crossfadeMs).coerceAtLeast(0L)
                                        )
                                    }
                                }
                                if (remBeforeCrossfade <= (crossfadeMs + 1500L)) {
                                    approachingCrossfade = true
                                }
                            }
                            if (!isCrossfadeTransitioning && crossfadeJob?.isActive != true && !isAudioFocusDucked && player.volume < 1.0f && (fadeJob == null || !fadeJob!!.isActive)) {
                                player.volume = 1.0f
                            }
                        } else if (crossfadeMs <= 0L) {
                            hasTriggeredCrossfadeTransition = false
                            if (inTrackEndFadeOut && (fadeJob == null || !fadeJob!!.isActive)) {
                                val rem = (reliableDur - currentPos).coerceAtLeast(0L)
                                val targetVol = (rem.toFloat() / effectiveEndFadeWindowMs.toFloat()).coerceIn(0.0f, 1.0f)
                                player.volume = if (isAudioFocusDucked) minOf(targetVol, duckTargetVolume) else targetVol
                            } else if (!inTrackEndFadeOut && !isCrossfadeTransitioning && crossfadeJob?.isActive != true && !isAudioFocusDucked && player.volume < 1.0f && (fadeJob == null || !fadeJob!!.isActive)) {
                                player.volume = 1.0f
                            }
                        }

                        // Proactive Pre-Warming of Upcoming Track
                        val remainingMs = reliableDur - currentPos
                        if (remainingMs in 500L..15000L && !isFinalSleepTrack && !isRepeatOne) {
                            val nextCandidateIdx = if (player.hasNextMediaItem()) {
                                val nextCand = player.nextMediaItemIndex
                                if (nextCand != androidx.media3.common.C.INDEX_UNSET) nextCand else player.currentMediaItemIndex + 1
                            } else if (_playbackState.value.repeatMode == Player.REPEAT_MODE_ALL && _playbackState.value.queue.isNotEmpty()) {
                                0
                            } else -1

                            val nextSong = _playbackState.value.queue.getOrNull(nextCandidateIdx)
                            if (nextSong != null && nextSong.id != lastPrewarmedSongId && (prewarmJob == null || !prewarmJob!!.isActive)) {
                                lastPrewarmedSongId = nextSong.id
                                prewarmJob = scope.launch(Dispatchers.IO) {
                                    try {
                                        val authUri = resolveAndUpgradeTrackArtworkIfNeeded(nextSong)
                                        if (!authUri.isNullOrBlank()) {
                                            com.example.ui.components.ArtworkResolutionCache.cacheArtwork(nextSong.id, nextSong.path, authUri)
                                        }
                                        val cached = ArtworkManager.getCachedNotificationBitmap(nextSong.id, nextSong.path)
                                        if (cached == null || cached.isRecycled) {
                                            val artBytes = ArtworkManager.getNotificationArtworkBytes(
                                                context = context,
                                                songId = nextSong.id,
                                                filePath = nextSong.path,
                                                albumId = nextSong.albumId,
                                                artworkUriStr = authUri ?: nextSong.artworkUri
                                            )
                                            if (artBytes != null && artBytes.isNotEmpty()) {
                                                val bmp = android.graphics.BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size)
                                                if (bmp != null) {
                                                    ArtworkManager.putCachedNotificationBitmap(nextSong.id, bmp, nextSong.path)
                                                }
                                            }
                                        }
                                        ArtworkColorExtractor.extractPrimaryColorForSong(context, nextSong)
                                    } catch (_: Throwable) {}
                                }
                            }
                        }

                        // Prevent stale progress emission during track transitions
                        val currentMediaIdx = player.currentMediaItemIndex
                        val currentSong = _playbackState.value.currentSong
                        val currentQueue = _playbackState.value.queue
                        val mediaTrackId = currentQueue.getOrNull(currentMediaIdx)?.id
                        val isMatchingTrack = currentSong != null && (mediaTrackId == null || mediaTrackId == currentSong.id)

                        if (isMatchingTrack) {
                            currentPositionMs = currentPos
                            if (isUiInForeground) {
                                _playbackPositionMs.value = currentPos
                            }

                            val curSec = currentPos / 1000
                            if (curSec != lastWidgetSec) {
                                lastWidgetSec = curSec
                                if (!isUiInForeground) {
                                    _playbackPositionMs.value = currentPos
                                }
                                com.example.widget.WidgetUpdateManager.updateWidgetsProgress(context, currentPos, totalDur)
                            }

                            if (totalDur > 0L && _playbackState.value.durationMs != totalDur) {
                                _playbackState.value = _playbackState.value.copy(durationMs = totalDur)
                                notifyLiveMetadataChanged()
                                MusicPlaybackService.instance?.triggerNotificationUpdate()
                            }
                        }

                        val session = activeSession
                        if (session != null && session.segmentStartTimeMs > 0L) {
                            val currentMs = session.accumulatedListenedMs + (System.currentTimeMillis() - session.segmentStartTimeMs)
                            if (isSongQualified(currentMs, session.totalDurationMs)) {
                                if (!session.scrobbleRecorded) {
                                    session.scrobbleRecorded = true
                                    flushSession(isFinal = false)
                                }
                            }
                        }
                    }

                    val inCrossfadeWindow = effectiveCrossfadeDurationSec > 0 && (inCrossfadeZone || approachingCrossfade)
                    val loopDelay = when {
                        inCrossfadeWindow -> 40L
                        inTrackEndFadeOut -> 60L
                        !isUiInForeground -> 500L
                        else -> 220L
                    }
                    delay(loopDelay)
                }
            } catch (_: Exception) {}
        }
    }

    fun handleSleepTimerExpired() {
        try {
            audioFocusManager.cancelPendingResume()
            stopProgressTracker()
            flushSession(isFinal = true)

            // Stop playback immediately (Scenario 1: normal time sleep timer without finish last track)
            pause()

            val currentSong = _playbackState.value.currentSong
            val currentIdx = _playbackState.value.queueIndex
            val currentQueue = _playbackState.value.queue

            if (currentSong != null) {
                val currentPos = try { player.currentPosition.coerceAtLeast(0L) } catch (_: Exception) { 0L }
                val currentDur = if (currentSong.durationMs > 0L) currentSong.durationMs else (if (player.duration > 0L && player.duration != C.TIME_UNSET) player.duration else _playbackState.value.durationMs)
                scope.launch(Dispatchers.IO) {
                    try {
                        userPreferences.saveLastPlaybackState(
                            songId = currentSong.id,
                            position = currentPos,
                            queueIds = currentQueue.map { it.id },
                            queueIndex = currentIdx,
                            duration = currentDur
                        )
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    fun startTrackSleepTimer(count: Int) {
        val session = activeSession
        val currentSong = _playbackState.value.currentSong
        val currentSongId = currentSong?.id
        val baselineIdentity = if (session != null) {
            session.sessionId
        } else if (currentSongId != null) {
            "baseline_${player.currentMediaItemIndex}_$currentSongId"
        } else null

        sleepTimerManager.startSongCount(count, baselineIdentity, currentSongId)
    }

    private fun stopProgressTracker() {
        progressUpdateJob?.cancel()
        progressUpdateJob = null
    }

    fun release() {
        try { previousQueueOpChannel.close() } catch (_: Exception) {}
        cancelZeroVolumeTimers()
        wasPausedByZeroVolume = false
        try { context.unregisterReceiver(volumeReceiver) } catch (e: Exception) {}
        try { context.contentResolver.unregisterContentObserver(volumeObserver) } catch (e: Exception) {}
        try { context.unregisterReceiver(headphoneReceiver) } catch (e: Exception) {}
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && audioDeviceCallback != null) {
            try { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) } catch (e: Exception) {}
        }
        pendingAutoPlayJob?.cancel()
        pendingAutoPlayJob = null
        notificationArtworkJob?.cancel()
        notificationArtworkJob = null
        stopProgressTracker()
        postCallResumeJob?.cancel()
        postCallResumeJob = null
        queueLoudnessAnalyzer.release()
        cancelCrossfade(resetVolume = true)
        audioFocusManager.unregisterCameraCallback()
        audioFocusManager.abandonAudioFocus()
        equalizerManager.release()
        try { _crossfadePlayer?.release(); _crossfadePlayer = null } catch (e: Exception) {}
        try { mediaSession.release() } catch (e: Exception) {}
        player.release()
    }

    fun updateSongInQueue(updatedSong: Song) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                updateSongInQueue(updatedSong)
            }
            return
        }
        resolvedFileUriOverrides.remove(updatedSong.id)
        fileFallbackAttemptedSongIds.remove(updatedSong.id)
        val currentQueue = _playbackState.value.queue.toMutableList()
        for (i in currentQueue.indices) {
            if (currentQueue[i].id == updatedSong.id) {
                currentQueue[i] = updatedSong
            }
        }
        if (originalQueue.isNotEmpty()) {
            originalQueue = originalQueue.map { if (it.id == updatedSong.id) updatedSong else it }
        }
        val isCurrent = _playbackState.value.currentSong?.id == updatedSong.id
        val newCurrentSong = if (isCurrent) updatedSong else _playbackState.value.currentSong
        _playbackState.value = _playbackState.value.copy(
            queue = currentQueue,
            currentSong = newCurrentSong
        )
        try {
            val activeMediaIdx = player.currentMediaItemIndex
            for (i in currentQueue.indices) {
                // Never call replaceMediaItem on the actively playing item when only metadata/artwork changed,
                // as ExoPlayer re-prepares the current period and causes a mid-playback pause!
                if (currentQueue[i].id == updatedSong.id && i < player.mediaItemCount && i != activeMediaIdx) {
                    val newMediaItem = buildMediaItem(updatedSong, loadArtworkBytes = false)
                    player.replaceMediaItem(i, newMediaItem)
                }
            }
        } catch (_: Exception) {}

        if (isCurrent) {
            // Immediately push updated title, artist, album, and any already-decoded artwork bytes to MediaSession & Notification
            notifyLiveMetadataChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.forceRefreshMetadata(context, _playbackState.value)

            scope.launch(Dispatchers.IO) {
                val resolvedArtUri = updatedSong.artworkUri?.takeIf { it.isNotBlank() }
                    ?: com.example.ui.components.ArtworkResolutionCache.getAuthoritativeArtwork(context, updatedSong, false)
                if (!resolvedArtUri.isNullOrBlank()) {
                    val bmp = ArtworkManager.decodeBitmapFromUri(context, resolvedArtUri)
                    if (bmp != null) {
                        ArtworkManager.putCachedNotificationBitmap(updatedSong.id, bmp, updatedSong.path)
                        try {
                            val stream = java.io.ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, stream)
                            val bytes = stream.toByteArray()
                            ArtworkManager.putNotificationArtwork(updatedSong.id, bytes, bmp, updatedSong.path)
                        } catch (_: Throwable) {}
                    }
                } else {
                    ArtworkManager.invalidateNotificationArtwork(updatedSong.id, updatedSong.path)
                }
                withContext(Dispatchers.Main) {
                    notifyLiveMetadataChanged()
                    updateNotificationLayout()
                    MusicPlaybackService.instance?.triggerNotificationUpdate()
                    com.example.widget.WidgetBitmapRenderer.invalidateSong(updatedSong.id)
                    com.example.widget.WidgetUpdateManager.forceRefreshMetadata(context, _playbackState.value)
                }
            }
        } else {
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetBitmapRenderer.invalidateSong(updatedSong.id)
            com.example.widget.WidgetUpdateManager.forceRefreshMetadata(context, _playbackState.value)
        }
    }

    fun reloadSongAfterFileEdit(
        updatedSong: Song,
        resumePositionMs: Long? = null,
        wasPlaying: Boolean? = null,
        forceMediaItemReload: Boolean = false
    ) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                reloadSongAfterFileEdit(updatedSong, resumePositionMs, wasPlaying, forceMediaItemReload)
            }
            return
        }
        val previousSong = _playbackState.value.currentSong?.takeIf { it.id == updatedSong.id }
            ?: _playbackState.value.queue.firstOrNull { it.id == updatedSong.id }
        val sourceChanged = previousSong == null ||
            previousSong.path != updatedSong.path ||
            previousSong.contentUriString != updatedSong.contentUriString

        updateSongInQueue(updatedSong)

        val isCurrent = _playbackState.value.currentSong?.id == updatedSong.id
        if (isCastPlaybackActive || !isCurrent || (!forceMediaItemReload && !sourceChanged)) {
            return
        }

        try {
            val activeIdx = player.currentMediaItemIndex
            if (activeIdx in 0 until player.mediaItemCount &&
                _playbackState.value.queue.getOrNull(activeIdx)?.id == updatedSong.id
            ) {
                val targetPos = (resumePositionMs ?: player.currentPosition).coerceAtLeast(0L)
                val shouldPlay = wasPlaying ?: (_playbackState.value.isPlaying || player.playWhenReady)
                cancelCrossfade(resetVolume = true)
                val newItem = buildMediaItem(updatedSong, loadArtworkBytes = false)
                player.replaceMediaItem(activeIdx, newItem)
                player.seekTo(activeIdx, targetPos)
                player.prepare()
                if (shouldPlay) {
                    player.playWhenReady = true
                    player.play()
                    startProgressTracker()
                }
                _playbackState.value = _playbackState.value.copy(
                    playbackError = null,
                    positionMs = targetPos
                )
            }
        } catch (_: Exception) {}
    }

    fun updateCurrentSongArtwork(songId: Long, artworkUri: String, filePath: String? = null) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                updateCurrentSongArtwork(songId, artworkUri, filePath)
            }
            return
        }
        val currentSong = _playbackState.value.currentSong
        val matchesSong: (Song) -> Boolean = { candidate ->
            candidate.id == songId && (filePath.isNullOrBlank() || candidate.path == filePath)
        }
        val newCurrentSong = if (currentSong != null && matchesSong(currentSong)) currentSong.copy(artworkUri = artworkUri) else currentSong
        val newQueue = _playbackState.value.queue.map {
            if (matchesSong(it)) it.copy(artworkUri = artworkUri) else it
        }
        if (originalQueue.isNotEmpty()) {
            originalQueue = originalQueue.map {
                if (matchesSong(it)) it.copy(artworkUri = artworkUri) else it
            }
        }
        _playbackState.value = _playbackState.value.copy(
            currentSong = newCurrentSong,
            queue = newQueue
        )
        val targetIdx = newQueue.indexOfFirst(matchesSong)
        val targetSong = newQueue.getOrNull(targetIdx) ?: newCurrentSong?.takeIf(matchesSong)
        // Only update non-active MediaItems on ExoPlayer; replacing the currently playing MediaItem
        // when only artworkUri changed causes ExoPlayer to rebuffer and pause playback!
        if (targetIdx >= 0 && targetIdx < player.mediaItemCount && targetIdx != player.currentMediaItemIndex) {
            try {
                player.replaceMediaItem(targetIdx, buildMediaItem(newQueue[targetIdx], loadArtworkBytes = false))
            } catch (_: Exception) {}
        }

        val resolvedPath = filePath ?: targetSong?.path
        com.example.ui.components.ArtworkResolutionCache.cacheArtwork(songId, resolvedPath, artworkUri)

        scope.launch(Dispatchers.IO) {
            com.example.ui.components.ArtworkResolutionCache.decodeAndCacheFullResBitmap(
                context = context,
                songId = songId,
                uriStr = artworkUri,
                path = resolvedPath,
                forceReplace = true
            )
            val decodedThumb = com.example.ui.components.ArtworkResolutionCache.decodeAndCacheThumbnail(
                context = context,
                songId = songId,
                uriStr = artworkUri,
                path = resolvedPath,
                forceReplace = true
            )
            com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                songId = songId,
                newArtworkUri = artworkUri,
                path = resolvedPath,
                preserveThumbnailCache = decodedThumb != null
            )
            val bmp = ArtworkManager.decodeBitmapFromUri(context, artworkUri)
                ?: ArtworkManager.getOrExtractArtworkUri(context, songId, resolvedPath.orEmpty(), targetSong?.albumId ?: 0L)?.let {
                    ArtworkManager.decodeBitmapFromUri(context, it)
                }
            if (bmp != null) {
                if (decodedThumb == null) {
                    com.example.ui.components.ArtworkResolutionCache.cacheDecodedBitmapAsThumbnail(songId, bmp, resolvedPath)
                }
                ArtworkManager.putCachedNotificationBitmap(songId, bmp, resolvedPath)
                try {
                    val stream = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, stream)
                    val bytes = stream.toByteArray()
                    ArtworkManager.putNotificationArtwork(songId, bytes, bmp, resolvedPath)
                } catch (_: Throwable) {}
            }
            withContext(Dispatchers.Main) {
                notifyLiveMetadataChanged()
                updateNotificationLayout()
                MusicPlaybackService.instance?.triggerNotificationUpdate()
                com.example.widget.WidgetBitmapRenderer.invalidateSong(songId)
                com.example.widget.WidgetUpdateManager.forceRefreshMetadata(context, _playbackState.value)
            }
        }
    }

    private suspend fun resolveAndUpgradeTrackArtworkIfNeeded(song: Song): String? {
        var authUri = try {
            com.example.ui.components.ArtworkResolutionCache.getAuthoritativeArtwork(context, song, false)?.also {
                if (it.isNotBlank()) {
                    com.example.ui.components.ArtworkResolutionCache.cacheArtwork(song.id, song.path, it)
                }
            }
        } catch (_: Throwable) { null }

        val isManualArt = com.example.util.ManualTagStore.isArtworkManuallyEdited(context, song.id, song.path)
        if (isManualArt) return authUri

        val preferHighRes = try { userPreferences.getFetchOnlineArtworkHighResSync() } catch (_: Throwable) { userPreferences.cachedFetchOnlineArtworkHighRes }
        val cacheEnabled = userPreferences.cachedCacheAlbumArtEnabled && userPreferences.cachedCacheSongArtWorkEnabled
        val isMissingArtwork = authUri.isNullOrBlank()
        val isEligibleForHighResUpgrade = preferHighRes && !com.example.ui.components.ArtworkResolutionCache.hasHighResArtwork(context, song.id, song.path)

        if ((isMissingArtwork || isEligibleForHighResUpgrade) &&
            com.example.ui.components.ArtworkResolutionCache.shouldAttemptArtworkLookup(song.id, song.path)
        ) {
            val onlinePair = com.example.ui.components.ArtworkResolutionCache.fetchOrAwaitOnlineArtwork(
                context = context,
                song = song,
                upgradeToHighRes = preferHighRes,
                isCacheEnabled = cacheEnabled
            )
            if (onlinePair != null && onlinePair.first.isNotBlank()) {
                authUri = onlinePair.first
            } else if (onlinePair == null && isMissingArtwork) {
                com.example.ui.components.ArtworkResolutionCache.markArtworkLookupFailed(song.id, song.path)
            }
        }
        return authUri
    }

    fun refreshCurrentSongArtworkIfNeeded(song: Song) {
        launchSongArtworkRefresh(song)
    }

    private fun launchSongArtworkRefresh(song: Song) {
        notificationArtworkJob?.cancel()
        notificationArtworkJob = scope.launch(Dispatchers.IO) {
            val initialLocalUri = try {
                com.example.ui.components.ArtworkResolutionCache.getAuthoritativeArtwork(context, song, false)?.also {
                    if (it.isNotBlank()) {
                        com.example.ui.components.ArtworkResolutionCache.cacheArtwork(song.id, song.path, it)
                        if (com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path) == null) {
                            com.example.ui.components.ArtworkResolutionCache.decodeAndCacheThumbnail(context, song.id, it, song.path)
                        }
                    }
                }
            } catch (_: Throwable) { null }

            // First immediately populate notification/widget with existing cached/embedded artwork (0ms wait)
            val initialBytes = com.example.util.ArtworkManager.getNotificationArtworkBytes(
                context = context,
                songId = song.id,
                filePath = song.path,
                albumId = song.albumId,
                artworkUriStr = initialLocalUri ?: song.artworkUri
            )
            if (initialBytes != null && initialBytes.isNotEmpty()) {
                val cached = com.example.util.ArtworkManager.getCachedNotificationBitmap(song.id, song.path)
                if (cached == null || cached.isRecycled) {
                    try {
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(initialBytes, 0, initialBytes.size)
                        if (bmp != null) {
                            com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                            if (com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path) == null) {
                                com.example.ui.components.ArtworkResolutionCache.cacheDecodedBitmapAsThumbnail(song.id, bmp, song.path)
                            }
                        }
                    } catch (_: Throwable) {}
                }
                withContext(Dispatchers.Main) {
                    if (_playbackState.value.currentSong?.let { it.id == song.id && it.path == song.path } == true) {
                        if (!initialLocalUri.isNullOrBlank() && _playbackState.value.currentSong?.artworkUri.isNullOrBlank()) {
                            updateCurrentSongArtwork(song.id, initialLocalUri, song.path)
                        } else {
                            notifyLiveMetadataChanged()
                            updateNotificationLayout()
                            MusicPlaybackService.instance?.triggerNotificationUpdate()
                            com.example.widget.WidgetBitmapRenderer.invalidateSong(song.id)
                            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
                        }
                    }
                }
            }

            // Next, if artwork is missing (Case A) or eligible for High-Res upgrade when High-Res is ON (Case B),
            // retrieve and upgrade in the background without blocking playback startup!
            val versionBeforeUpgrade = com.example.ui.components.ArtworkResolutionCache.getSongArtworkVersion(song.id, song.path)
            val upgradedUri = resolveAndUpgradeTrackArtworkIfNeeded(song)
            val versionAfterUpgrade = com.example.ui.components.ArtworkResolutionCache.getSongArtworkVersion(song.id, song.path)
            if (!upgradedUri.isNullOrBlank() && (upgradedUri != initialLocalUri || versionAfterUpgrade != versionBeforeUpgrade)) {
                val upgradedBytes = com.example.util.ArtworkManager.getNotificationArtworkBytes(
                    context = context,
                    songId = song.id,
                    filePath = song.path,
                    albumId = song.albumId,
                    artworkUriStr = upgradedUri
                )
                if (upgradedBytes != null && upgradedBytes.isNotEmpty()) {
                    try {
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(upgradedBytes, 0, upgradedBytes.size)
                        if (bmp != null) {
                            com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                        }
                    } catch (_: Throwable) {}
                }
                withContext(Dispatchers.Main) {
                    if (_playbackState.value.currentSong?.let { it.id == song.id && it.path == song.path } == true) {
                        updateCurrentSongArtwork(song.id, upgradedUri, song.path)
                    }
                }
            }
        }
    }

    fun syncFavoriteStateInMemory(
        songId: Long,
        isFavorite: Boolean,
        preserveWidgetFavAnim: Boolean = false
    ) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                syncFavoriteStateInMemory(songId, isFavorite, preserveWidgetFavAnim)
            }
            return
        }
        val currentSong = _playbackState.value.currentSong
        val newCurrentSong = if (currentSong?.id == songId) currentSong.copy(isFavorite = isFavorite) else currentSong
        val newQueue = _playbackState.value.queue.map {
            if (it.id == songId) it.copy(isFavorite = isFavorite) else it
        }
        if (originalQueue.isNotEmpty()) {
            originalQueue = originalQueue.map {
                if (it.id == songId) it.copy(isFavorite = isFavorite) else it
            }
        }
        val livePos = try {
            val p = player.currentPosition
            if (p > 0L && p != C.TIME_UNSET) p else maxOf(currentPositionMs, _playbackPositionMs.value, _playbackState.value.positionMs)
        } catch (_: Exception) {
            maxOf(currentPositionMs, _playbackPositionMs.value, _playbackState.value.positionMs)
        }
        val liveDur = try {
            val d = player.duration
            if (d > 0L && d != C.TIME_UNSET) d else maxOf(_playbackState.value.durationMs, newCurrentSong?.durationMs ?: 0L)
        } catch (_: Exception) {
            maxOf(_playbackState.value.durationMs, newCurrentSong?.durationMs ?: 0L)
        }
        currentPositionMs = livePos
        _playbackPositionMs.value = livePos
        _playbackState.value = _playbackState.value.copy(
            currentSong = newCurrentSong,
            queue = newQueue,
            positionMs = livePos,
            durationMs = liveDur
        )
        if (!preserveWidgetFavAnim) {
            com.example.widget.WidgetUpdateManager.setFavoriteStateImmediate(context, songId, isFavorite)
        }
        updateNotificationLayout()
    }

    fun updateSongFavoriteStatus(songId: Long, isFavorite: Boolean) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(Dispatchers.Main) {
                updateSongFavoriteStatus(songId, isFavorite)
            }
            return
        }
        val isCurrentTrack = _playbackState.value.currentSong?.id == songId
        if (isCurrentTrack) {
            com.example.widget.WidgetUpdateManager.playFavoriteTransitionAnimation(context, songId, isFavorite)
            syncFavoriteStateInMemory(songId, isFavorite, preserveWidgetFavAnim = true)
        } else {
            syncFavoriteStateInMemory(songId, isFavorite, preserveWidgetFavAnim = false)
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        }
    }

    fun toggleCurrentSongFavorite() {
        val currentSong = _playbackState.value.currentSong ?: return
        val newFav = !currentSong.isFavorite
        updateSongFavoriteStatus(currentSong.id, newFav)
        scope.launch(Dispatchers.IO) {
            try {
                com.example.data.local.AppDatabase.getInstance(context).songDao().setFavoriteBySong(currentSong.id, currentSong.path, newFav)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun isVolumeZero(): Boolean {
        val curVol = currentMusicStreamVolume()
        return curVol == 0 || isMusicStreamMuted()
    }

    fun setPreferredAudioDevice(deviceInfo: android.media.AudioDeviceInfo?) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val looper = player.applicationLooper
            val handler = android.os.Handler(looper)
            val applyRoute = route@{
                try {
                    val previousDevice = currentPreferredDevice
                    val sameDeviceSelected = (previousDevice == null && deviceInfo == null) ||
                        (previousDevice != null && deviceInfo != null && previousDevice.id == deviceInfo.id)
                    if (sameDeviceSelected && player.playbackState != Player.STATE_IDLE) {
                        return@route
                    }
                    currentPreferredDevice = deviceInfo
                    val needsNullReset = deviceInfo != null && previousDevice?.id == deviceInfo.id
                    val shouldFlushActiveAudioTrack = !isCastPlaybackActive &&
                        !sameDeviceSelected &&
                        player.playbackState != Player.STATE_IDLE &&
                        (player.isPlaying || player.playWhenReady)

                    if (needsNullReset) {
                        player.setPreferredAudioDevice(null)
                        _crossfadePlayer?.setPreferredAudioDevice(null)
                    }
                    player.setPreferredAudioDevice(deviceInfo)
                    _crossfadePlayer?.setPreferredAudioDevice(deviceInfo)

                    if (shouldFlushActiveAudioTrack) {
                        // Flush buffered AudioSink frames directly in-place (without pause/play audio-focus
                        // churn or play-state flicker) so hardware output switches instantaneously!
                        isRebindingAudioRoute = true
                        audioRouteRebindResetRunnable?.let { handler.removeCallbacks(it) }
                        val resumePos = if (player.currentPosition >= 0L && player.currentPosition != C.TIME_UNSET) {
                            player.currentPosition
                        } else {
                            currentPositionMs.coerceAtLeast(0L)
                        }
                        player.seekTo(resumePos)
                        val resetTask = Runnable { isRebindingAudioRoute = false }
                        audioRouteRebindResetRunnable = resetTask
                        handler.postDelayed(resetTask, 120L)
                    }
                } catch (e: Exception) {
                    isRebindingAudioRoute = false
                    e.printStackTrace()
                }
            }
            if (android.os.Looper.myLooper() == looper) {
                applyRoute()
            } else {
                handler.post { applyRoute() }
            }
        }
    }

    private var lastRemoteWidgetSec: Long = -1L

    /**
     * Immediately silences local ExoPlayer, fades, crossfades, and pending auto-resume timers
     * so audio can never split between phone/headphones and the TV receiver.
     */
    fun pauseLocalSilentlyForCast() {
        try {
            pendingAutoPlayJob?.cancel()
            pendingAutoPlayJob = null
            cancelZeroVolumeTimers()
            audioFocusManager.cancelPendingResume()
            isFadingOutToPause = false
            isAudioFocusDucked = false
            wasPausedByZeroVolume = false
            cancelCrossfade(resetVolume = true)
            fadeJob?.cancel()
            fadeJob = null
            stopProgressTracker()
            player.playWhenReady = false
            player.pause()
            player.volume = transitionTargetVolume()
        } catch (_: Throwable) {}
    }

    /**
     * Authoritatively computes the next track to play while casting, honoring active repeat-one
     * remaining counts, sequential queue order, and Repeat All wrapping.
     */
    fun peekUpcomingTrackForCast(): com.example.cast.CastUpcomingTrack? {
        val state = _playbackState.value
        val queue = state.queue
        if (queue.isEmpty()) return null
        val curIdx = state.queueIndex.coerceIn(queue.indices)
        if (state.repeatMode == Player.REPEAT_MODE_ONE && repeatOneRemainingPlays > 0) {
            return com.example.cast.CastUpcomingTrack(
                song = queue[curIdx],
                queueIndex = curIdx,
                isRepeatOfCurrent = true
            )
        }
        val nextIdx = when {
            curIdx + 1 < queue.size -> curIdx + 1
            state.repeatMode == Player.REPEAT_MODE_ALL -> 0
            else -> -1
        }
        return if (nextIdx in queue.indices) {
            com.example.cast.CastUpcomingTrack(
                song = queue[nextIdx],
                queueIndex = nextIdx,
                isRepeatOfCurrent = false
            )
        } else {
            null
        }
    }

    /**
     * Computes the upcoming song in the active queue for seamless Google Cast pre-queuing.
     */
    fun peekUpcomingSongForCast(): Song? = peekUpcomingTrackForCast()?.song

    /**
     * Consumes per-song repeat state (decrementing repeatOneRemainingPlays or activating any
     * queuedSongRepeatCounts for the entered song) and advances remote Cast playback state cleanly.
     */
    private fun consumeCastRepeatAndAdvance(expected: com.example.cast.CastUpcomingTrack): Song? {
        val state = _playbackState.value
        if (expected.isRepeatOfCurrent) {
            val remainingAfterThisPlay = (repeatOneRemainingPlays - 1).coerceAtLeast(0)
            if (remainingAfterThisPlay > 0) {
                repeatOneRemainingPlays = remainingAfterThisPlay
                _playbackState.value = _playbackState.value.copy(
                    repeatMode = Player.REPEAT_MODE_ONE,
                    songRepeatTargetSongId = expected.song.id,
                    songRepeatRemainingCount = remainingAfterThisPlay
                )
            } else {
                val restoreMode = (preSongRepeatMode ?: Player.REPEAT_MODE_OFF).let {
                    if (it == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else it
                }
                preSongRepeatMode = null
                repeatOneTargetSongId = null
                repeatOneRemainingPlays = 0
                try { player.repeatMode = restoreMode } catch (_: Exception) {}
                _playbackState.value = _playbackState.value.copy(
                    repeatMode = restoreMode,
                    songRepeatTargetSongId = null,
                    songRepeatRemainingCount = 0
                )
            }
            return selectQueueIndexForRemoteCast(expected.queueIndex)
        }

        // Advancing to a subsequent queue item: activate any queued per-song repeat count if configured
        val queuedRepeat = state.queuedSongRepeatCounts[expected.song.id] ?: 0
        if (queuedRepeat > 0) {
            if (state.repeatMode != Player.REPEAT_MODE_ONE) {
                preSongRepeatMode = state.repeatMode
            }
            repeatOneTargetSongId = expected.song.id
            repeatOneRemainingPlays = queuedRepeat
            try { player.repeatMode = Player.REPEAT_MODE_ONE } catch (_: Exception) {}
            _playbackState.value = _playbackState.value.copy(
                repeatMode = Player.REPEAT_MODE_ONE,
                songRepeatTargetSongId = expected.song.id,
                songRepeatRemainingCount = queuedRepeat,
                queuedSongRepeatCounts = state.queuedSongRepeatCounts - expected.song.id
            )
        } else if (state.repeatMode == Player.REPEAT_MODE_ONE || repeatOneRemainingPlays > 0) {
            turnRepeatOneOff()
        }
        return selectQueueIndexForRemoteCast(expected.queueIndex)
    }

    /**
     * Wires the shared [CastManager] singleton directly into [PlaybackManager] so every UI surface
     * (in-app, mini-player, Now Playing, queue, notification, lock screen, headphones, and all 5 widgets)
     * operates on one unified playback state.
     */
    fun bindCastManager(castManager: com.example.cast.CastManager) {
        castManager.onEnsureLocalPlaybackSilenced = {
            pauseLocalSilentlyForCast()
        }
        castManager.nextSongProvider = {
            peekUpcomingSongForCast()
        }
        castManager.upcomingTrackProvider = {
            peekUpcomingTrackForCast()
        }
        castManager.onRemotePlaybackTick = { posMs, isPlaying ->
            syncRemoteCastPlaybackState(posMs, isPlaying)
        }
        castManager.onRemoteVolumeChanged = { vol01 ->
            notifyCastDeviceVolumeChanged(vol01)
        }
        castManager.onCastConnectionChanged = { active, _ ->
            if (active) {
                pauseLocalSilentlyForCast()
                startMusicPlaybackService()
            }
            notifyCastMediaSessionStateChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
        }
        val handleRemoteAutoAdvance: (Long, Int?) -> Unit = { newSongId, targetQueueIndex ->
            val expected = peekUpcomingTrackForCast()
            if (expected == null) {
                // Queue ended (e.g., user removed trailing items while casting)
                castManager.setRemotePlayState(false)
                syncRemoteCastPlaybackState(0L, false)
            } else if (!expected.isRepeatOfCurrent &&
                expected.song.id == newSongId &&
                (targetQueueIndex == null || targetQueueIndex == expected.queueIndex)
            ) {
                val activeSong = consumeCastRepeatAndAdvance(expected)
                if (activeSong != null) {
                    castManager.onSyncedAutoAdvance(activeSong, peekUpcomingSongForCast())
                }
            } else {
                // Remote receiver moved to a stale pre-queued item; silence it immediately and enforce the user's queue!
                castManager.pauseStaleRemoteItemImmediately()
                val activeSong = consumeCastRepeatAndAdvance(expected)
                if (activeSong != null) {
                    castManager.castSong(activeSong, 0L, queueIndex = expected.queueIndex)
                }
            }
        }
        castManager.onRemoteAutoAdvancedToTrack = handleRemoteAutoAdvance
        castManager.onRemoteAutoAdvancedToSong = { newSongId ->
            handleRemoteAutoAdvance(newSongId, null)
        }
        castManager.onRemoteTrackFinished = {
            if (castManager.isCastingRemote) {
                val expected = peekUpcomingTrackForCast()
                if (expected != null) {
                    val nextSong = consumeCastRepeatAndAdvance(expected)
                    if (nextSong != null) {
                        castManager.castSong(nextSong, 0L, queueIndex = expected.queueIndex)
                    }
                } else {
                    syncRemoteCastPlaybackState(0L, false)
                }
            }
        }
        castManager.onCastDisconnected = { lastPosMs ->
            pauseLocalSilentlyForCast()
            val safePos = lastPosMs.coerceAtLeast(0L)
            currentPositionMs = safePos
            _playbackPositionMs.value = safePos
            _playbackState.value = _playbackState.value.copy(
                positionMs = safePos,
                isPlaying = false
            )
            try {
                if (player.mediaItemCount > 0 && safePos > 0L) {
                    player.seekTo(safePos)
                }
            } catch (_: Throwable) {}
            com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, false)
            notifyCastMediaSessionStateChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        }
    }

    private fun notifyCastDeviceVolumeChanged(vol01: Float) {
        val dispatch = {
            val discrete = kotlin.math.round(vol01 * 20f).toInt().coerceIn(0, 20)
            val muted = vol01 <= 0.001f
            val events = Player.Events(
                androidx.media3.common.FlagSet.Builder()
                    .add(Player.EVENT_DEVICE_VOLUME_CHANGED)
                    .build()
            )
            for (listener in forwardingListeners) {
                try {
                    listener.onDeviceVolumeChanged(discrete, muted)
                    listener.onEvents(forwardingPlayer, events)
                } catch (_: Throwable) {}
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            dispatch()
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post(dispatch)
        }
    }

    private fun notifyCastMediaSessionStateChanged() {
        val dispatch = {
            try {
                val devInfo = forwardingPlayer.deviceInfo
                val devVol = forwardingPlayer.deviceVolume
                val devMuted = forwardingPlayer.isDeviceMuted
                val playing = forwardingPlayer.isPlaying
                val pbState = forwardingPlayer.playbackState
                val availCmds = forwardingPlayer.availableCommands
                val events = Player.Events(
                    androidx.media3.common.FlagSet.Builder()
                        .addAll(
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED,
                            Player.EVENT_DEVICE_INFO_CHANGED,
                            Player.EVENT_DEVICE_VOLUME_CHANGED,
                            Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                            Player.EVENT_MEDIA_METADATA_CHANGED
                        )
                        .build()
                )
                val liveMeta = forwardingPlayer.mediaMetadata
                for (listener in forwardingListeners) {
                    try {
                        // Emit availableCommands before deviceInfo so Media3 creates VolumeProviderCompat
                        // with VOLUME_CONTROL_ABSOLUTE immediately on the first Cast transition.
                        listener.onAvailableCommandsChanged(availCmds)
                        listener.onDeviceInfoChanged(devInfo)
                        listener.onDeviceVolumeChanged(devVol, devMuted)
                        listener.onMediaMetadataChanged(liveMeta)
                        listener.onPlayWhenReadyChanged(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                        listener.onPlaybackStateChanged(pbState)
                        listener.onIsPlayingChanged(playing)
                        listener.onEvents(forwardingPlayer, events)
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            dispatch()
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post(dispatch)
        }
    }

    /**
     * Updates the active queue index and metadata while keeping local ExoPlayer paused,
     * used when playback is routed to a remote TV / Cast receiver.
     */
    fun selectQueueIndexForRemoteCast(index: Int): Song? {
        val state = _playbackState.value
        val targetSong = state.queue.getOrNull(index) ?: return null
        pauseLocalSilentlyForCast()
        currentPositionMs = 0L
        lastRemoteWidgetSec = -1L
        _playbackPositionMs.value = 0L
        _playbackState.value = state.copy(
            currentSong = targetSong,
            queueIndex = index,
            positionMs = 0L,
            durationMs = targetSong.durationMs.takeIf { it > 0L } ?: state.durationMs,
            isPlaying = true,
            playbackError = null
        )
        try {
            if (index in 0 until player.mediaItemCount) {
                player.seekTo(index, 0L)
            }
        } catch (_: Throwable) {}
        launchSongArtworkRefresh(targetSong)
        notifyCastMediaSessionStateChanged()
        updateNotificationLayout()
        MusicPlaybackService.instance?.triggerNotificationUpdate()
        com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        return targetSong
    }

    /**
     * Reflects live remote TV playback position and play/pause state in the app UI
     * with ZERO unnecessary `_playbackState` recompositions (eliminating UI lag).
     */
    fun syncRemoteCastPlaybackState(positionMs: Long, isPlaying: Boolean) {
        val safePos = positionMs.coerceAtLeast(0L)
        currentPositionMs = safePos
        _playbackPositionMs.value = safePos
        val cur = _playbackState.value
        if (cur.isPlaying != isPlaying) {
            _playbackState.value = cur.copy(
                positionMs = safePos,
                isPlaying = isPlaying
            )
            com.example.widget.WidgetUpdateManager.setPlayStateImmediate(context, isPlaying)
            notifyCastMediaSessionStateChanged()
            updateNotificationLayout()
            MusicPlaybackService.instance?.triggerNotificationUpdate()
            com.example.widget.WidgetUpdateManager.updateAllWidgets(context, _playbackState.value)
        } else if (isPlaying) {
            val sec = safePos / 1000L
            if (sec != lastRemoteWidgetSec) {
                lastRemoteWidgetSec = sec
                val dur = resolveEffectiveDurationMs()
                com.example.widget.WidgetUpdateManager.updateWidgetsProgress(context, safePos, dur)
            }
        }
    }
}
