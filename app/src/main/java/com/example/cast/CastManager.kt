package com.example.cast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Lyrics
import com.example.data.model.Song
import com.example.util.LrcParser
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Process-wide casting coordinator supporting:
 * 1. Google Cast (Chromecast, Google TV, Android TV, Nest speakers, Cast-enabled Smart TVs)
 *    with synced WebVTT lyrics, seamless next-track queue pre-loading, and hardware volume control.
 * 2. DLNA / UPnP Smart TVs & Wi-Fi Speakers (Samsung, LG, Sony, Roku, Sonos, Xbox, Kodi).
 * 3. Local LAN HTTP streaming of offline tracks, album art, and WebVTT lyrics via [LocalCastMediaServer].
 *
 * Reliability & Efficiency:
 * - Zero startup overhead: SDK, MediaRouter, locks, and HTTP server start only on user action.
 * - Stops MediaRouter active scanning as soon as the sheet closes or a device connects (prevents phone lag).
 * - Holds lightweight Wi-Fi + partial wake locks strictly while casting so playback never stops after 2–3 songs.
 * - Single shared instance wired directly into PlaybackManager so in-app UI, notifications, widgets,
 *   and headphone controls stay 100% synchronized with the TV.
 */
data class CastUpcomingTrack(
    val song: Song,
    val queueIndex: Int,
    val isRepeatOfCurrent: Boolean = false
)

class CastManager(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mediaServer = LocalCastMediaServer(appContext)
    private val dlnaEngine = DlnaCastEngine(appContext)
    private val castExecutor = Executors.newSingleThreadExecutor()

    private val _sessionState = MutableStateFlow(CastSessionState())
    val sessionState: StateFlow<CastSessionState> = _sessionState.asStateFlow()

    private val _dualVolumeState = MutableStateFlow(CastDualVolumeState())
    val dualVolumeState: StateFlow<CastDualVolumeState> = _dualVolumeState.asStateFlow()

    val isCastingRemote: Boolean
        get() = _sessionState.value.isConnected

    val isCastingOrConnecting: Boolean
        get() = _sessionState.value.isActiveSession

    var onRemoteTrackFinished: (() -> Unit)? = null
    var onRemoteAutoAdvancedToSong: ((songId: Long) -> Unit)? = null
    var onRemoteAutoAdvancedToTrack: ((songId: Long, targetQueueIndex: Int?) -> Unit)? = null
    var onRemotePlaybackTick: ((positionMs: Long, isPlaying: Boolean) -> Unit)? = null
    var onRemoteVolumeChanged: ((volume01: Float) -> Unit)? = null
    var onCastConnectionChanged: ((active: Boolean, deviceName: String?) -> Unit)? = null
    var onCastDisconnected: ((lastPositionMs: Long) -> Unit)? = null
    var onEnsureLocalPlaybackSilenced: (() -> Unit)? = null
    var nextSongProvider: (() -> Song?)? = null
    var upcomingTrackProvider: (() -> CastUpcomingTrack?)? = null
    var currentLyricsProvider: ((songId: Long) -> Pair<Lyrics?, Long>?)? = null

    internal var isOwnLocalPlaybackPlayingProvider: () -> Boolean = {
        try {
            com.example.service.PlaybackManager.activeInstance?.player?.isPlaying == true
        } catch (_: Throwable) {
            false
        }
    }
    internal var isExternalAudioServicePlayingProvider: () -> Boolean = {
        try {
            com.example.service.ExternalAudioPlaybackService.uiState.value.isPlaying
        } catch (_: Throwable) {
            false
        }
    }
    internal var externalPhoneAudioActiveOverride: (() -> Boolean)? = null
    internal var systemVolumePanelLauncher: ((Context) -> Unit)? = null

    private var castContext: CastContext? = null
    private var castContextDeferred: CompletableDeferred<CastContext?> = CompletableDeferred()
    private var mediaRouter: MediaRouter? = null
    private var routeSelector: MediaRouteSelector? = null
    private var isMediaRouterCallbackRegistered = false
    private var isCastContextInitialized = false

    private val googleCastDevices = LinkedHashMap<String, CastDevice>()
    private val dlnaDevices = LinkedHashMap<String, CastDevice>()

    private var pendingGoogleCastSong: Song? = null
    private var pendingGoogleCastStartPosMs: Long = 0L
    private var pendingGoogleCastDevice: CastDevice? = null
    private var googleCastRetryCount: Int = 0
    private var googleCastConnectTimeoutJob: Job? = null

    private var dlnaScanJob: Job? = null
    private var connectAttemptJob: Job? = null
    private var connectAttemptGeneration: Long = 0L
    private var progressPollJob: Job? = null
    private var castLoadJob: Job? = null
    private var preQueueJob: Job? = null
    private var loadStallWatchdogJob: Job? = null
    private var suspendTimeoutJob: Job? = null
    private var prewarmConnectJob: Job? = null
    private var currentCastLoadGeneration: Long = 0L
    private var lastFinishedLoadGeneration: Long = -1L
    private var maxConfirmedPosForCurrentLoadMs: Long = 0L
    private var queueSyncGeneration: Long = 0L
    private var lastAutoAdvancedItemId: Int? = null
    private var dlnaWasPlayingSinceLoad: Boolean = false
    private var googleCastWasPlayingSinceLoad: Boolean = false
    private var lastPreQueuedNextSongId: Long? = null
    private var lastPreQueuedNextQueueIndex: Int? = null
    private val trackedTrailingRemoteItemIds: MutableSet<Int> =
        Collections.synchronizedSet(LinkedHashSet())
    private var lastKeepAliveAtMs: Long = 0L
    @Volatile
    private var lastTvActivityAtMs: Long = 0L
    private var consecutiveUnreachableChecks: Int = 0
    private var registeredCallbackClient: RemoteMediaClient? = null
    private var currentSongUsingHlsVideo: Boolean = false
    private val hlsFallbackSongIds = HashSet<Long>()
    private var currentTrackStallRetrySongId: Long? = null
    private var currentTrackStallRetryCount: Int = 0
    private var prematureFinishRetrySongId: Long? = null
    private var prematureFinishRetryCount: Int = 0

    private data class PrewarmedMediaEntry(
        val songId: Long,
        val localIp: String,
        val lyricsEnabled: Boolean,
        val useTvVideoHls: Boolean,
        val urls: CastMediaUrls,
        val hasLyrics: Boolean,
        val createdAtMs: Long
    )

    @Volatile
    private var prewarmedMediaCache: PrewarmedMediaEntry? = null

    // Sync-guard state: prevents stale Cast status callbacks during a track switch or seek from reverting the app
    private var expectedLoadSongId: Long? = null
    private var lastLoadDispatchedAtMs: Long = 0L
    private var lastSeekDispatchedAtMs: Long = 0L
    private var lastSeekTargetPosMs: Long = -1L
    private var lastPlayPauseDispatchedAtMs: Long = 0L
    private var lastDispatchedPlayState: Boolean? = null

    private var castWakeLock: PowerManager.WakeLock? = null
    private var castWifiLock: WifiManager.WifiLock? = null
    private var dlnaVolumeJob: Job? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isHostActivityForeground: Boolean = false
    private var lastLocalPhoneVolumeCommandAtMs: Long = -1L
    private var lastLocalSilencedAtMs: Long = -1L
    private var lastPreMuteTvVolume: Float = 0.7f
    private var lastPreMutePhoneStep: Int = 7
    private var isAudioPlaybackCallbackRegistered: Boolean = false

    private val audioPlaybackCallback: AudioManager.AudioPlaybackCallback? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    if (_sessionState.value.isConnected) {
                        refreshDualVolumeState()
                    }
                }
            }
        } else {
            null
        }

    init {
        mediaServer.onClientHttpActivity = {
            lastTvActivityAtMs = SystemClock.elapsedRealtime()
        }
    }

    // Syncs live phone STREAM_MUSIC changes into dual-volume state without hijacking TV Cast volume
    private var isSystemVolumeReceiverRegistered = false
    private var lastRemoteVolumeSyncedAtMs = 0L
    private val systemVolumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "android.media.VOLUME_CHANGED_ACTION") return
            if (!_sessionState.value.isConnected) return
            val streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (streamType != AudioManager.STREAM_MUSIC) return
            val newVol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val prevVol = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (newVol < 0 || newVol == prevVol) return
            refreshDualVolumeState(overridePhoneStep = newVol)
        }
    }

    private val mediaRouterCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
            refreshGoogleCastRoutes(router)
        }

        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
            refreshGoogleCastRoutes(router)
        }

        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
            refreshGoogleCastRoutes(router)
        }
    }

    private val remoteMediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val session = currentGoogleCastSession() ?: return
            val client = session.remoteMediaClient ?: return
            processGoogleCastStatus(session, client)
        }
    }

    private fun ensureRemoteMediaCallbackRegistered(session: CastSession?) {
        val client = session?.remoteMediaClient ?: return
        if (registeredCallbackClient === client) return
        try {
            registeredCallbackClient?.unregisterCallback(remoteMediaCallback)
        } catch (_: Throwable) {}
        try {
            client.registerCallback(remoteMediaCallback)
            registeredCallbackClient = client
        } catch (_: Throwable) {}
    }

    private fun extractRemoteSongId(status: MediaStatus?): Long? {
        if (status == null) return null
        status.mediaInfo?.customData?.optLong("songId", -1L)?.takeIf { it > 0L }?.let { return it }
        try {
            val curItem = status.getQueueItemById(status.currentItemId)
            curItem?.customData?.optLong("songId", -1L)?.takeIf { it > 0L }?.let { return it }
            curItem?.media?.customData?.optLong("songId", -1L)?.takeIf { it > 0L }?.let { return it }
        } catch (_: Throwable) {}
        val contentId = status.mediaInfo?.contentId.orEmpty()
        if (contentId.isNotBlank()) {
            // Matches /hls/{token}/{songId}/playlist.m3u8 or /stream/{token}/{songId}.ext
            val hlsMatch = Regex("/hls/[^/]+/(\\d+)/").find(contentId)
            hlsMatch?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            val streamMatch = Regex("/stream/[^/]+/(\\d+)\\.").find(contentId)
            streamMatch?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
        }
        return null
    }

    private fun extractRemoteQueueIndex(status: MediaStatus?): Int? {
        if (status == null) return null
        try {
            val curItem = status.getQueueItemById(status.currentItemId)
            val fromItem = curItem?.customData?.optInt("queueIndex", -1) ?: -1
            if (fromItem >= 0) return fromItem
            val fromItemMedia = curItem?.media?.customData?.optInt("queueIndex", -1) ?: -1
            if (fromItemMedia >= 0) return fromItemMedia
        } catch (_: Throwable) {}
        val fromMedia = status.mediaInfo?.customData?.optInt("queueIndex", -1) ?: -1
        return fromMedia.takeIf { it >= 0 }
    }

    private fun extractRemoteLoadGen(status: MediaStatus?): Long? {
        if (status == null) return null
        status.mediaInfo?.customData?.optLong("loadGen", -1L)?.takeIf { it > 0L }?.let { return it }
        try {
            val curItem = status.getQueueItemById(status.currentItemId)
            curItem?.customData?.optLong("loadGen", -1L)?.takeIf { it > 0L }?.let { return it }
            curItem?.media?.customData?.optLong("loadGen", -1L)?.takeIf { it > 0L }?.let { return it }
        } catch (_: Throwable) {}
        return null
    }

    private fun resolveUpcomingTrack(): CastUpcomingTrack? {
        val provided = try { upcomingTrackProvider?.invoke() } catch (_: Throwable) { null }
        if (provided != null) return provided
        val legacy = try { nextSongProvider?.invoke() } catch (_: Throwable) { null } ?: return null
        val currentId = _sessionState.value.castingSong?.id
        return CastUpcomingTrack(
            song = legacy,
            queueIndex = -1,
            isRepeatOfCurrent = (currentId != null && legacy.id == currentId)
        )
    }

    private fun processGoogleCastStatus(session: CastSession, client: RemoteMediaClient) {
        try {
            val status = client.mediaStatus
            val nowElapsed = SystemClock.elapsedRealtime()
            if (status != null) {
                lastTvActivityAtMs = nowElapsed
                consecutiveUnreachableChecks = 0
            }
            val remoteLoadGen = extractRemoteLoadGen(status)
            val isStaleLoadGen = remoteLoadGen != null &&
                (remoteLoadGen != currentCastLoadGeneration || remoteLoadGen == lastFinishedLoadGeneration)

            // Strictly ignore leftover MEDIA_STATUS frames belonging to a previous/finished load
            // unconditionally — prevents stale status or IDLE_REASON_FINISHED from ever skipping the active song!
            if (isStaleLoadGen) {
                return
            }

            val inLoadGraceWindow = expectedLoadSongId != null && (nowElapsed - lastLoadDispatchedAtMs) < 10_000L
            val inSeekGraceWindow = (nowElapsed - lastSeekDispatchedAtMs) < 2_500L
            val inPlayPauseGraceWindow = (nowElapsed - lastPlayPauseDispatchedAtMs) < 1_500L

            val playerState = status?.playerState ?: MediaStatus.PLAYER_STATE_UNKNOWN
            val remoteSongId = extractRemoteSongId(status)
            val remoteQueueIndex = extractRemoteQueueIndex(status)
            val remoteItemId = status?.currentItemId ?: MediaQueueItem.INVALID_ITEM_ID
            val stateBefore = _sessionState.value
            val currentCastingId = stateBefore.castingSong?.id

            // While loading a newly dispatched song, ignore stale status from the previous song OR
            // transient IDLE status (where mediaInfo is null) so remotePositionMs is never polluted.
            if (inLoadGraceWindow) {
                if (remoteSongId != null && remoteSongId != expectedLoadSongId) {
                    return
                }
                if (playerState == MediaStatus.PLAYER_STATE_IDLE) {
                    return
                }
            }

            val rawIsPlaying = client.isPlaying || playerState == MediaStatus.PLAYER_STATE_PLAYING
            val matchesCurrentLoadGen = remoteLoadGen == null || remoteLoadGen == currentCastLoadGeneration
            if (remoteSongId != null && remoteSongId == expectedLoadSongId && rawIsPlaying && matchesCurrentLoadGen) {
                expectedLoadSongId = null
            }
            val isBufferingOrLoading = playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING
            val effectiveIsPlaying = when {
                inPlayPauseGraceWindow && lastDispatchedPlayState != null -> lastDispatchedPlayState!!
                inLoadGraceWindow && isBufferingOrLoading -> true
                else -> rawIsPlaying
            }
            if (rawIsPlaying && (!inLoadGraceWindow || (remoteSongId == expectedLoadSongId && matchesCurrentLoadGen))) {
                googleCastWasPlayingSinceLoad = true
                loadStallWatchdogJob?.cancel()
                loadStallWatchdogJob = null
                currentTrackStallRetryCount = 0
                currentTrackStallRetrySongId = null
            }

            val rawPos = client.approximateStreamPosition.coerceAtLeast(0L)
            // Clear seek grace window early as soon as TV catches up near the requested seek position
            if (inSeekGraceWindow &&
                lastSeekTargetPosMs >= 0L &&
                rawPos > 0L &&
                kotlin.math.abs(rawPos - lastSeekTargetPosMs) <= 3_500L
            ) {
                lastSeekDispatchedAtMs = 0L
                lastSeekTargetPosMs = -1L
            }
            val activeSeekGrace = (nowElapsed - lastSeekDispatchedAtMs) < 2_500L
            val pos = when {
                activeSeekGrace -> stateBefore.remotePositionMs
                inLoadGraceWindow && rawPos == 0L && stateBefore.remotePositionMs > 0L -> stateBefore.remotePositionMs
                playerState == MediaStatus.PLAYER_STATE_IDLE -> stateBefore.remotePositionMs
                else -> rawPos
            }
            val dur = resolveAuthoritativeDurationMs(
                songDurationMs = stateBefore.castingSong?.durationMs ?: 0L,
                clientDurationMs = client.streamDuration,
                fallbackDurationMs = stateBefore.remoteDurationMs
            )

            // Record confirmed playback progress ONLY for the active track while actively playing/paused
            if (!inLoadGraceWindow &&
                !activeSeekGrace &&
                !isBufferingOrLoading &&
                playerState != MediaStatus.PLAYER_STATE_IDLE &&
                matchesCurrentLoadGen &&
                (remoteSongId == null || remoteSongId == currentCastingId)
            ) {
                if (pos > maxConfirmedPosForCurrentLoadMs) {
                    maxConfirmedPosForCurrentLoadMs = pos
                }
            }

            // Sync remote volume if changed on TV remote or Google Home
            try {
                val tvVol = session.volume.toFloat().coerceIn(0f, 1f)
                if (nowElapsed - lastRemoteVolumeSyncedAtMs > 800L &&
                    kotlin.math.abs(tvVol - stateBefore.remoteVolume) >= 0.02f
                ) {
                    _sessionState.update { it.copy(remoteVolume = tvVol) }
                    refreshDualVolumeState(overrideTvVolume = tvVol)
                    onRemoteVolumeChanged?.invoke(tvVol)
                }
            } catch (_: Throwable) {}

            // Detect seamless TV-side queue auto-advance ONLY when we actually pre-queued a next item
            // (audio-only speakers). Single-item TV HLS loads never pre-queue on the receiver, so a
            // mismatched remoteSongId there is ALWAYS stale receiver state and must NEVER skip the track!
            val isNewRemoteItem = remoteItemId == MediaQueueItem.INVALID_ITEM_ID || remoteItemId != lastAutoAdvancedItemId
            val isExpectedPreQueuedAdvance = !currentSongUsingHlsVideo &&
                lastPreQueuedNextSongId != null &&
                remoteSongId == lastPreQueuedNextSongId
            if (!inLoadGraceWindow &&
                isExpectedPreQueuedAdvance &&
                remoteSongId != null &&
                currentCastingId != null &&
                remoteSongId != currentCastingId &&
                playerState != MediaStatus.PLAYER_STATE_IDLE &&
                isNewRemoteItem
            ) {
                lastAutoAdvancedItemId = remoteItemId
                currentCastLoadGeneration++
                lastFinishedLoadGeneration = -1L
                maxConfirmedPosForCurrentLoadMs = 0L
                lastPreQueuedNextSongId = null
                lastPreQueuedNextQueueIndex = null
                trackedTrailingRemoteItemIds.clear()
                // Only mark as having played if the new item is actually PLAYING (not LOADING/BUFFERING)
                googleCastWasPlayingSinceLoad = rawIsPlaying
                if (!rawIsPlaying) {
                    expectedLoadSongId = remoteSongId
                    lastLoadDispatchedAtMs = nowElapsed
                }
                if (onRemoteAutoAdvancedToTrack != null) {
                    onRemoteAutoAdvancedToTrack?.invoke(remoteSongId, remoteQueueIndex)
                } else {
                    onRemoteAutoAdvancedToSong?.invoke(remoteSongId)
                }
                // Always return immediately after auto-advance so stale `pos`/`dur` from the outgoing
                // song never overwrite the newly reset 0:00 state or trigger a false track-end skip!
                return
            }

            if (stateBefore.isRemotePlaying != effectiveIsPlaying ||
                kotlin.math.abs(stateBefore.remotePositionMs - pos) >= 400L ||
                stateBefore.remoteDurationMs != dur
            ) {
                _sessionState.update { s ->
                    s.copy(
                        isRemotePlaying = effectiveIsPlaying,
                        remotePositionMs = pos,
                        remoteDurationMs = dur
                    )
                }
            }
            onRemotePlaybackTick?.invoke(pos, effectiveIsPlaying)

            val activeSong = _sessionState.value.castingSong
            val songId = activeSong?.id
            if (status != null && playerState == MediaStatus.PLAYER_STATE_IDLE && songId != null) {
                val idleReason = status.idleReason
                val confirmedPosMs = maxOf(maxConfirmedPosForCurrentLoadMs, pos, stateBefore.remotePositionMs)
                val authoritativeDur = resolveAuthoritativeDurationMs(
                    songDurationMs = activeSong.durationMs,
                    clientDurationMs = dur,
                    fallbackDurationMs = stateBefore.remoteDurationMs
                )
                val decision = evaluateTrackFinishDecision(
                    activeSongId = songId,
                    remoteSongId = remoteSongId,
                    idleReason = idleReason,
                    inLoadGraceWindow = inLoadGraceWindow,
                    isStaleMediaSession = isStaleLoadGen,
                    wasPlayingSinceLoad = googleCastWasPlayingSinceLoad,
                    confirmedPosMs = confirmedPosMs,
                    durationMs = authoritativeDur,
                    usingHlsVideo = currentSongUsingHlsVideo,
                    alreadyFellBackFromHls = songId in hlsFallbackSongIds
                )
                when (decision) {
                    TrackFinishDecision.IGNORE -> return
                    TrackFinishDecision.RECOVER_ERROR_FALLBACK -> {
                        hlsFallbackSongIds.add(songId)
                        currentSongUsingHlsVideo = false
                        castSong(activeSong, confirmedPosMs.coerceAtLeast(0L))
                        return
                    }
                    TrackFinishDecision.RECOVER_PREMATURE_FINISH -> {
                        // Track dropped prematurely (e.g. right after rendering frame 0 on TV):
                        // NEVER skip the user's queued track — retry cleanly, then fall back to direct audio!
                        if (prematureFinishRetrySongId != songId) {
                            prematureFinishRetrySongId = songId
                            prematureFinishRetryCount = 0
                        }
                        if (prematureFinishRetryCount == 0) {
                            prematureFinishRetryCount = 1
                            castSong(activeSong, confirmedPosMs.coerceAtLeast(0L))
                        } else if (currentSongUsingHlsVideo && songId !in hlsFallbackSongIds) {
                            prematureFinishRetryCount = 2
                            hlsFallbackSongIds.add(songId)
                            currentSongUsingHlsVideo = false
                            castSong(activeSong, confirmedPosMs.coerceAtLeast(0L))
                        }
                        return
                    }
                    TrackFinishDecision.ADVANCE_TO_NEXT -> {
                        if (lastFinishedLoadGeneration != currentCastLoadGeneration) {
                            lastFinishedLoadGeneration = currentCastLoadGeneration
                            googleCastWasPlayingSinceLoad = false
                            prematureFinishRetryCount = 0
                            prematureFinishRetrySongId = null
                            onRemoteTrackFinished?.invoke()
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Defensive guard against transient Play Services / Cast IPC errors
        }
    }

    private val castSessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            silenceLocalPlaybackIfNeeded()
            val device = pendingGoogleCastDevice ?: buildDeviceFromCastSession(session)
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTING,
                    connectedDevice = device,
                    statusMessage = "Connecting to ${device.name}…",
                    errorMessage = null
                )
            }
            onCastConnectionChanged?.invoke(true, device.name)
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            googleCastConnectTimeoutJob?.cancel()
            googleCastConnectTimeoutJob = null
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = null
            googleCastRetryCount = 0
            consecutiveUnreachableChecks = 0
            lastTvActivityAtMs = SystemClock.elapsedRealtime()
            silenceLocalPlaybackIfNeeded()
            // Immediately stop active MediaRouter scanning once connected to eliminate phone lag
            unregisterMediaRouterDiscovery()
            acquireCastLocks()
            registerSystemVolumeReceiver()
            registerAudioPlaybackCallback()

            val device = buildDeviceFromCastSession(session)
            pendingGoogleCastDevice = null
            ensureRemoteMediaCallbackRegistered(session)

            val currentVol = try {
                session.volume.toFloat().coerceIn(0f, 1f)
            } catch (_: Throwable) {
                0.7f
            }

            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTED,
                    connectedDevice = device,
                    remoteVolume = currentVol,
                    statusMessage = "Connected to ${device.name}",
                    errorMessage = null
                )
            }
            refreshDualVolumeState(overrideTvVolume = currentVol)
            onCastConnectionChanged?.invoke(true, device.name)
            onRemoteVolumeChanged?.invoke(currentVol)

            val songToLoad = pendingGoogleCastSong
            val startPos = pendingGoogleCastStartPosMs
            pendingGoogleCastSong = null
            pendingGoogleCastStartPosMs = 0L
            if (songToLoad != null) {
                castSong(songToLoad, startPos)
            }
            startProgressPolling()
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            googleCastConnectTimeoutJob?.cancel()
            googleCastConnectTimeoutJob = null
            val retryDevice = pendingGoogleCastDevice
            val retrySong = pendingGoogleCastSong
            val retryPos = pendingGoogleCastStartPosMs

            // Auto-retry seamlessly on transient Cast handshake errors before surfacing failure
            if (retryDevice != null && googleCastRetryCount < GOOGLE_CAST_MAX_RETRIES) {
                googleCastRetryCount++
                val attemptGen = connectAttemptGeneration
                val backoffDelay = googleCastRetryDelayMs(googleCastRetryCount)
                _sessionState.update {
                    it.copy(
                        connectionState = CastConnectionState.CONNECTING,
                        connectedDevice = retryDevice,
                        statusMessage = "Connecting to ${retryDevice.name} (attempt ${googleCastRetryCount + 1})…",
                        errorMessage = null
                    )
                }
                connectAttemptJob?.cancel()
                connectAttemptJob = scope.launch {
                    try {
                        mediaRouter?.let { r -> r.selectRoute(r.defaultRoute) }
                    } catch (_: Throwable) {}
                    delay(backoffDelay)
                    if (attemptGen == connectAttemptGeneration &&
                        _sessionState.value.connectionState == CastConnectionState.CONNECTING &&
                        pendingGoogleCastDevice?.id == retryDevice.id
                    ) {
                        connectGoogleCast(retryDevice, retrySong, retryPos, isRetry = true, attemptGeneration = attemptGen)
                    }
                }
                return
            }

            googleCastRetryCount = 0
            pendingGoogleCastDevice = null
            pendingGoogleCastSong = null
            prewarmConnectJob?.cancel()
            prewarmedMediaCache = null
            unregisterSystemVolumeReceiver()
            unregisterAudioPlaybackCallback()
            releaseCastLocks()
            mediaServer.stop()
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.ERROR,
                    connectedDevice = null,
                    isRemotePlaying = false,
                    hasSyncedLyricsOnTv = false,
                    statusMessage = null,
                    errorMessage = "Could not connect to Google Cast device (code $error). Check that both devices share the same Wi-Fi."
                )
            }
            onCastConnectionChanged?.invoke(false, null)
        }

        override fun onSessionEnding(session: CastSession) {
            try {
                session.remoteMediaClient?.unregisterCallback(remoteMediaCallback)
            } catch (_: Throwable) {}
            registeredCallbackClient = null
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            googleCastConnectTimeoutJob?.cancel()
            googleCastConnectTimeoutJob = null
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = null
            prewarmConnectJob?.cancel()
            prewarmedMediaCache = null
            silenceLocalPlaybackIfNeeded()
            val lastPos = _sessionState.value.remotePositionMs
            stopProgressPolling()
            castLoadJob?.cancel()
            preQueueJob?.cancel()
            loadStallWatchdogJob?.cancel()
            loadStallWatchdogJob = null
            currentTrackStallRetryCount = 0
            currentTrackStallRetrySongId = null
            prematureFinishRetryCount = 0
            prematureFinishRetrySongId = null
            consecutiveUnreachableChecks = 0
            unregisterSystemVolumeReceiver()
            unregisterAudioPlaybackCallback()
            releaseCastLocks()
            mediaServer.stop()
            lastPreQueuedNextSongId = null
            lastPreQueuedNextQueueIndex = null
            lastAutoAdvancedItemId = null
            currentCastLoadGeneration++
            lastFinishedLoadGeneration = -1L
            maxConfirmedPosForCurrentLoadMs = 0L
            expectedLoadSongId = null
            lastSeekTargetPosMs = -1L
            googleCastWasPlayingSinceLoad = false
            currentSongUsingHlsVideo = false
            hlsFallbackSongIds.clear()
            registeredCallbackClient = null
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.IDLE,
                    connectedDevice = null,
                    isRemotePlaying = false,
                    castingSong = null,
                    hasSyncedLyricsOnTv = false,
                    statusMessage = "Disconnected from Cast device",
                    errorMessage = null
                )
            }
            resetDualVolumeStateOnDisconnect()
            onCastConnectionChanged?.invoke(false, null)
            onCastDisconnected?.invoke(lastPos)
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = null
            silenceLocalPlaybackIfNeeded()
            val device = buildDeviceFromCastSession(session)
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTING,
                    connectedDevice = device,
                    isRemotePlaying = false,
                    statusMessage = "Reconnecting to ${device.name}…"
                )
            }
            onCastConnectionChanged?.invoke(true, device.name)
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            googleCastConnectTimeoutJob?.cancel()
            googleCastConnectTimeoutJob = null
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = null
            consecutiveUnreachableChecks = 0
            lastTvActivityAtMs = SystemClock.elapsedRealtime()
            silenceLocalPlaybackIfNeeded()
            unregisterMediaRouterDiscovery()
            acquireCastLocks()
            registerSystemVolumeReceiver()
            registerAudioPlaybackCallback()
            val device = buildDeviceFromCastSession(session)
            ensureRemoteMediaCallbackRegistered(session)
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTED,
                    connectedDevice = device,
                    statusMessage = "Connected to ${device.name}",
                    errorMessage = null
                )
            }
            refreshDualVolumeState()
            onCastConnectionChanged?.invoke(true, device.name)
            startProgressPolling()
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = null
            silenceLocalPlaybackIfNeeded()
            val lastPos = _sessionState.value.remotePositionMs
            unregisterSystemVolumeReceiver()
            unregisterAudioPlaybackCallback()
            releaseCastLocks()
            mediaServer.stop()
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.IDLE,
                    connectedDevice = null,
                    isRemotePlaying = false,
                    castingSong = null,
                    hasSyncedLyricsOnTv = false
                )
            }
            resetDualVolumeStateOnDisconnect()
            onCastConnectionChanged?.invoke(false, null)
            onCastDisconnected?.invoke(lastPos)
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            val lastPos = _sessionState.value.remotePositionMs
            _sessionState.update {
                it.copy(
                    isRemotePlaying = false,
                    statusMessage = "Reconnecting to TV…"
                )
            }
            onRemotePlaybackTick?.invoke(lastPos, false)
            suspendTimeoutJob?.cancel()
            suspendTimeoutJob = scope.launch {
                delay(SESSION_SUSPEND_GRACE_MS)
                val activeSession = currentGoogleCastSession()
                if (activeSession != null && activeSession.isConnected) {
                    return@launch
                }
                val stillOnLan = if (activeSession != null) isTvReachableOnLan(activeSession) else false
                if (stillOnLan) {
                    // TV still responds on LAN; allow one additional resume window for Wi-Fi roaming
                    delay(10_000L)
                    val postGraceSession = currentGoogleCastSession()
                    if (postGraceSession != null && postGraceSession.isConnected) {
                        return@launch
                    }
                }
                if (_sessionState.value.isActiveSession) {
                    handleUnexpectedTvDisconnect("TV turned off or disconnected")
                }
            }
        }
    }

    fun refreshNetworkState() {
        scope.launch {
            val (wifiOk, ip) = withContext(Dispatchers.IO) {
                val wifi = LocalCastMediaServer.isWifiConnected(appContext)
                val lanIp = LocalCastMediaServer.resolveLocalLanIpv4(appContext)
                wifi to lanIp
            }
            _sessionState.update {
                it.copy(
                    isWifiConnected = wifiOk || !ip.isNullOrBlank(),
                    localIpAddress = ip
                )
            }
        }
    }

    private suspend fun resolveLocalIpOnIo(): String? {
        val cached = _sessionState.value.localIpAddress
        if (!cached.isNullOrBlank() && LocalCastMediaServer.isWifiConnected(appContext)) {
            return cached
        }
        val (wifiOk, ip) = withContext(Dispatchers.IO) {
            val wifi = LocalCastMediaServer.isWifiConnected(appContext)
            val lanIp = LocalCastMediaServer.resolveLocalLanIpv4(appContext)
            wifi to lanIp
        }
        _sessionState.update {
            it.copy(
                isWifiConnected = wifiOk || !ip.isNullOrBlank(),
                localIpAddress = ip
            )
        }
        return ip
    }

    fun startDiscovery() {
        refreshNetworkState()
        ensureCastSdkInitialized()
        registerMediaRouterDiscovery()

        dlnaScanJob?.cancel()
        _sessionState.update { it.copy(isScanning = true, errorMessage = null) }

        dlnaScanJob = scope.launch {
            try {
                val foundDlna = dlnaEngine.discoverRenderers(timeoutMs = 3_000L)
                dlnaDevices.clear()
                foundDlna.forEach { dlnaDevices[it.id] = it }
                publishCombinedDevices()
            } catch (_: Throwable) {
                // Keep any Google Cast devices intact
            } finally {
                _sessionState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun stopDiscovery() {
        dlnaScanJob?.cancel()
        dlnaScanJob = null
        // Keep MediaRouter discovery alive while CONNECTING so closing the sheet right after tapping a TV never breaks the Cast handshake!
        if (_sessionState.value.connectionState != CastConnectionState.CONNECTING) {
            unregisterMediaRouterDiscovery()
        }
        _sessionState.update { it.copy(isScanning = false) }
    }

    fun connectAndCast(
        device: CastDevice,
        song: Song?,
        startPositionMs: Long = 0L
    ) {
        // Immediately silence local playback BEFORE async network checks so phone & TV never split-play!
        silenceLocalPlaybackIfNeeded()

        val activeGen = ++connectAttemptGeneration
        connectAttemptJob?.cancel()
        googleCastConnectTimeoutJob?.cancel()
        googleCastConnectTimeoutJob = null

        connectAttemptJob = scope.launch {
            val localIp = resolveLocalIpOnIo()
            if (activeGen != connectAttemptGeneration) return@launch
            if (localIp.isNullOrBlank()) {
                _sessionState.update {
                    it.copy(
                        connectionState = CastConnectionState.ERROR,
                        errorMessage = "Connect your phone to the same Wi-Fi network as your TV before casting."
                    )
                }
                return@launch
            }

            // If switching from another active device, stop the previous session cleanly first
            val prevDevice = _sessionState.value.connectedDevice
            if (prevDevice != null && prevDevice.id != device.id) {
                disconnectInternal(notifyCallback = false)
                if (prevDevice.protocol == CastProtocol.GOOGLE_CAST) {
                    delay(280L)
                }
            }
            if (activeGen != connectAttemptGeneration) return@launch

            // Pipeline HTTP server startup + artwork/lyrics + initial HLS segment encoding IN PARALLEL
            // with the TV's Cast receiver launch handshake so playback starts almost instantly!
            prewarmConnectJob?.cancel()
            prewarmedMediaCache = null
            if (song != null && device.protocol == CastProtocol.GOOGLE_CAST) {
                val lyricsEnabled = _sessionState.value.tvLyricsEnabled
                val useTvVideoHls = device.kind != CastDeviceKind.SPEAKER && song.id !in hlsFallbackSongIds
                val safeStartPos = startPositionMs.coerceAtLeast(0L)
                prewarmConnectJob = scope.launch(Dispatchers.IO) {
                    try {
                        mediaServer.setProtectedSongId(song.id)
                        val resolvedLyrics = resolveSyncedLyricsForSong(song)
                        val preparedUrls = mediaServer.prepareMediaForSong(
                            song = song,
                            localIp = localIp,
                            syncedLyricsLines = resolvedLyrics.lines,
                            syncOffsetMs = resolvedLyrics.offsetMs,
                            tvLyricsEnabled = lyricsEnabled,
                            enableTvVideoHls = useTvVideoHls,
                            resetHlsSession = true
                        )
                        if (preparedUrls != null) {
                            prewarmedMediaCache = PrewarmedMediaEntry(
                                songId = song.id,
                                localIp = localIp,
                                lyricsEnabled = lyricsEnabled,
                                useTvVideoHls = useTvVideoHls,
                                urls = preparedUrls,
                                hasLyrics = resolvedLyrics.lines.isNotEmpty(),
                                createdAtMs = SystemClock.elapsedRealtime()
                            )
                            if (useTvVideoHls && !preparedUrls.hlsVideoUrl.isNullOrBlank()) {
                                mediaServer.prewarmHlsSegment(song.id, safeStartPos)
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }

            when (device.protocol) {
                CastProtocol.GOOGLE_CAST -> {
                    googleCastRetryCount = 0
                    connectGoogleCast(device, song, startPositionMs, isRetry = false, attemptGeneration = activeGen)
                }
                CastProtocol.DLNA_UPNP -> connectDlna(device, song, startPositionMs)
            }
        }
    }

    private suspend fun connectGoogleCast(
        device: CastDevice,
        song: Song?,
        startPositionMs: Long,
        isRetry: Boolean = false,
        attemptGeneration: Long = connectAttemptGeneration
    ) {
        if (attemptGeneration != connectAttemptGeneration) return
        ensureCastSdkInitialized()
        acquireCastLocks()
        // Wait for async CastContext + SessionManagerListener registration BEFORE selecting route!
        withTimeoutOrNull(5_000L) { castContextDeferred.await() }
        if (attemptGeneration != connectAttemptGeneration) return
        registerMediaRouterDiscovery()

        val router = mediaRouter
        fun findTargetRoute(): MediaRouter.RouteInfo? = router?.routes?.firstOrNull {
            it.id == device.mediaRouteId ||
                (!it.isDefault && it.isEnabled && it.name.equals(device.name, ignoreCase = true))
        }

        var targetRoute = findTargetRoute()
        var lookupAttempt = 0
        while (router != null && targetRoute == null && lookupAttempt < 8) {
            delay(220L)
            if (attemptGeneration != connectAttemptGeneration) return
            refreshGoogleCastRoutes(router)
            targetRoute = findTargetRoute()
            lookupAttempt++
        }
        if (router == null || targetRoute == null) {
            releaseCastLocks()
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.ERROR,
                    connectedDevice = null,
                    errorMessage = "${device.name} is no longer reachable. Tap Refresh and make sure your TV is on."
                )
            }
            onCastConnectionChanged?.invoke(false, null)
            return
        }

        pendingGoogleCastDevice = device
        pendingGoogleCastSong = song
        pendingGoogleCastStartPosMs = startPositionMs.coerceAtLeast(0L)

        _sessionState.update {
            it.copy(
                connectionState = CastConnectionState.CONNECTING,
                connectedDevice = device,
                statusMessage = if (isRetry) "Connecting to ${device.name} (attempt ${googleCastRetryCount + 1})…" else "Connecting to ${device.name}…",
                errorMessage = null
            )
        }
        onCastConnectionChanged?.invoke(true, device.name)

        val existingSession = currentGoogleCastSession()
        if (existingSession != null && existingSession.isConnected && targetRoute.isSelected) {
            googleCastConnectTimeoutJob?.cancel()
            consecutiveUnreachableChecks = 0
            lastTvActivityAtMs = SystemClock.elapsedRealtime()
            unregisterMediaRouterDiscovery()
            acquireCastLocks()
            registerSystemVolumeReceiver()
            registerAudioPlaybackCallback()
            ensureRemoteMediaCallbackRegistered(existingSession)
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTED,
                    connectedDevice = device,
                    statusMessage = "Connected to ${device.name}",
                    errorMessage = null
                )
            }
            refreshDualVolumeState()
            onCastConnectionChanged?.invoke(true, device.name)
            if (song != null) {
                castSong(song, startPositionMs)
            }
            startProgressPolling()
            return
        }

        // Wait cleanly for any zombie/disconnected session or stale selected route to finish tearing down
        if (existingSession != null && !existingSession.isConnected) {
            try {
                castContext?.sessionManager?.endCurrentSession(true)
            } catch (_: Throwable) {}
            var waitCount = 0
            while (waitCount < 6 && currentGoogleCastSession() != null) {
                delay(100L)
                if (attemptGeneration != connectAttemptGeneration) return
                waitCount++
            }
        } else if (targetRoute.isSelected && existingSession == null) {
            try {
                router.selectRoute(router.defaultRoute)
            } catch (_: Throwable) {}
            var waitCount = 0
            while (waitCount < 6 && (findTargetRoute()?.isSelected == true)) {
                delay(100L)
                if (attemptGeneration != connectAttemptGeneration) return
                waitCount++
            }
        }

        // Re-resolve route right before selecting in case MediaRouter refreshed route objects during teardown wait
        targetRoute = findTargetRoute() ?: targetRoute

        // Generous connection timeout guard with automatic clean retries so first tap connects reliably
        googleCastConnectTimeoutJob?.cancel()
        googleCastConnectTimeoutJob = scope.launch {
            delay(if (isRetry) GOOGLE_CAST_RETRY_TIMEOUT_MS else GOOGLE_CAST_INITIAL_TIMEOUT_MS)
            if (attemptGeneration != connectAttemptGeneration) return@launch
            if (_sessionState.value.connectionState == CastConnectionState.CONNECTING &&
                pendingGoogleCastDevice?.id == device.id
            ) {
                if (googleCastRetryCount < GOOGLE_CAST_MAX_RETRIES) {
                    googleCastRetryCount++
                    try {
                        currentGoogleCastSession()?.let { s ->
                            if (!s.isConnected) castContext?.sessionManager?.endCurrentSession(true)
                        }
                    } catch (_: Throwable) {}
                    try { router.selectRoute(router.defaultRoute) } catch (_: Throwable) {}
                    delay(googleCastRetryDelayMs(googleCastRetryCount))
                    if (attemptGeneration == connectAttemptGeneration &&
                        _sessionState.value.connectionState == CastConnectionState.CONNECTING &&
                        pendingGoogleCastDevice?.id == device.id
                    ) {
                        connectGoogleCast(device, pendingGoogleCastSong, pendingGoogleCastStartPosMs, isRetry = true, attemptGeneration = attemptGeneration)
                    }
                } else {
                    pendingGoogleCastDevice = null
                    pendingGoogleCastSong = null
                    prewarmConnectJob?.cancel()
                    prewarmedMediaCache = null
                    unregisterMediaRouterDiscovery()
                    releaseCastLocks()
                    _sessionState.update {
                        it.copy(
                            connectionState = CastConnectionState.ERROR,
                            connectedDevice = null,
                            statusMessage = null,
                            errorMessage = "Timed out connecting to ${device.name}. Make sure your TV is awake on the same Wi-Fi and try again."
                        )
                    }
                    onCastConnectionChanged?.invoke(false, null)
                }
            }
        }

        try {
            router.selectRoute(targetRoute)
        } catch (e: Throwable) {
            googleCastConnectTimeoutJob?.cancel()
            releaseCastLocks()
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.ERROR,
                    connectedDevice = null,
                    errorMessage = "Unable to connect to ${device.name}: ${e.message ?: "Route selection failed"}"
                )
            }
            onCastConnectionChanged?.invoke(false, null)
        }
    }

    private fun connectDlna(device: CastDevice, song: Song?, startPositionMs: Long) {
        unregisterMediaRouterDiscovery()
        acquireCastLocks()
        _sessionState.update {
            it.copy(
                connectionState = CastConnectionState.CONNECTING,
                connectedDevice = device,
                statusMessage = "Connecting to ${device.name}…",
                errorMessage = null
            )
        }
        onCastConnectionChanged?.invoke(true, device.name)

        castLoadJob?.cancel()
        castLoadJob = scope.launch {
            try {
                if (song != null) {
                    var result = pushSongToDlna(device, song, startPositionMs)
                    if (result.isFailure) {
                        delay(450L)
                        result = pushSongToDlna(device, song, startPositionMs)
                    }
                    if (result.isSuccess) {
                        registerSystemVolumeReceiver()
                        registerAudioPlaybackCallback()
                        _sessionState.update {
                            it.copy(
                                connectionState = CastConnectionState.CONNECTED,
                                connectedDevice = device,
                                castingSong = song,
                                isRemotePlaying = true,
                                hasSyncedLyricsOnTv = false,
                                remotePositionMs = startPositionMs.coerceAtLeast(0L),
                                remoteDurationMs = song.durationMs,
                                statusMessage = "Casting to ${device.name}",
                                errorMessage = null
                            )
                        }
                        refreshDualVolumeState()
                        onCastConnectionChanged?.invoke(true, device.name)
                        onRemotePlaybackTick?.invoke(startPositionMs.coerceAtLeast(0L), true)
                        startProgressPolling()
                    } else {
                        unregisterSystemVolumeReceiver()
                        unregisterAudioPlaybackCallback()
                        releaseCastLocks()
                        mediaServer.stop()
                        _sessionState.update {
                            it.copy(
                                connectionState = CastConnectionState.ERROR,
                                connectedDevice = null,
                                isRemotePlaying = false,
                                errorMessage = result.exceptionOrNull()?.message
                                    ?: "Could not start playback on ${device.name}. Accept any prompt on your TV and try again."
                            )
                        }
                        onCastConnectionChanged?.invoke(false, null)
                    }
                } else {
                    registerSystemVolumeReceiver()
                    registerAudioPlaybackCallback()
                    _sessionState.update {
                        it.copy(
                            connectionState = CastConnectionState.CONNECTED,
                            connectedDevice = device,
                            castingSong = null,
                            isRemotePlaying = false,
                            hasSyncedLyricsOnTv = false,
                            statusMessage = "Connected to ${device.name} • Pick any song",
                            errorMessage = null
                        )
                    }
                    refreshDualVolumeState()
                    onCastConnectionChanged?.invoke(true, device.name)
                }
            } catch (e: Throwable) {
                releaseCastLocks()
                mediaServer.stop()
                _sessionState.update {
                    it.copy(
                        connectionState = CastConnectionState.ERROR,
                        connectedDevice = null,
                        errorMessage = e.message ?: "Failed to connect to ${device.name}"
                    )
                }
                onCastConnectionChanged?.invoke(false, null)
            }
        }
    }

    fun castSong(song: Song, startPositionMs: Long = 0L, queueIndex: Int = -1) {
        val stateSnapshot = _sessionState.value
        val device = stateSnapshot.connectedDevice
        if (device == null) {
            if (stateSnapshot.isConnecting) {
                pendingGoogleCastSong = song
                pendingGoogleCastStartPosMs = startPositionMs.coerceAtLeast(0L)
            }
            return
        }
        silenceLocalPlaybackIfNeeded()

        if (stateSnapshot.isConnecting && device.protocol == CastProtocol.GOOGLE_CAST) {
            pendingGoogleCastSong = song
            pendingGoogleCastStartPosMs = startPositionMs.coerceAtLeast(0L)
            return
        }

        val safeStartPos = startPositionMs.coerceAtLeast(0L)
        currentCastLoadGeneration++
        lastFinishedLoadGeneration = -1L
        lastAutoAdvancedItemId = null
        dlnaWasPlayingSinceLoad = false
        googleCastWasPlayingSinceLoad = false
        maxConfirmedPosForCurrentLoadMs = safeStartPos
        lastPreQueuedNextSongId = null
        lastPreQueuedNextQueueIndex = null
        trackedTrailingRemoteItemIds.clear()
        mediaServer.setProtectedSongId(song.id)
        expectedLoadSongId = song.id
        lastLoadDispatchedAtMs = SystemClock.elapsedRealtime()
        lastSeekTargetPosMs = -1L
        lastDispatchedPlayState = true
        lastPlayPauseDispatchedAtMs = lastLoadDispatchedAtMs

        // Synchronously reset castingSong & remotePositionMs BEFORE async IO prep so no
        // status callback or poll tick can ever read the outgoing track's end-of-song position!
        _sessionState.update {
            it.copy(
                castingSong = song,
                isRemotePlaying = true,
                remotePositionMs = safeStartPos,
                remoteDurationMs = song.durationMs,
                statusMessage = "Casting to ${device.name}",
                errorMessage = null
            )
        }
        onRemotePlaybackTick?.invoke(safeStartPos, true)

        castLoadJob?.cancel()
        preQueueJob?.cancel()
        loadStallWatchdogJob?.cancel()
        loadStallWatchdogJob = null
        if (currentTrackStallRetrySongId != song.id) {
            currentTrackStallRetrySongId = song.id
            currentTrackStallRetryCount = 0
        }
        if (prematureFinishRetrySongId != song.id) {
            prematureFinishRetrySongId = song.id
            prematureFinishRetryCount = 0
        }
        val activeLoadGen = currentCastLoadGeneration
        castLoadJob = scope.launch {
            val localIp = resolveLocalIpOnIo()
            if (localIp.isNullOrBlank()) {
                _sessionState.update {
                    it.copy(errorMessage = "Wi-Fi disconnected. Reconnect to Wi-Fi to continue casting.")
                }
                return@launch
            }

            when (device.protocol) {
                CastProtocol.GOOGLE_CAST -> {
                    val lyricsEnabled = _sessionState.value.tvLyricsEnabled
                    val useTvVideoHls = device.kind != CastDeviceKind.SPEAKER && song.id !in hlsFallbackSongIds

                    // If connectAndCast prewarm is still finishing, wait briefly so we reuse it cleanly
                    // instead of double-preparing and preempting segment 0 mid-encode!
                    val activePrewarmJob = prewarmConnectJob
                    if (activePrewarmJob != null && activePrewarmJob.isActive) {
                        withTimeoutOrNull(1_200L) { activePrewarmJob.join() }
                    }
                    if (activeLoadGen != currentCastLoadGeneration) return@launch

                    // Reuse pre-warmed media prepared during the Cast handshake if fresh (<15s) for 0ms startup!
                    val cachedPrewarm = prewarmedMediaCache?.takeIf {
                        it.songId == song.id &&
                            it.localIp == localIp &&
                            it.lyricsEnabled == lyricsEnabled &&
                            it.useTvVideoHls == useTvVideoHls &&
                            (SystemClock.elapsedRealtime() - it.createdAtMs) < 15_000L &&
                            mediaServer.isRunning
                    }
                    prewarmedMediaCache = null

                    val (urls, hasLyrics) = if (cachedPrewarm != null) {
                        cachedPrewarm.urls to cachedPrewarm.hasLyrics
                    } else {
                        withContext(Dispatchers.IO) {
                            val resolvedLyrics = resolveSyncedLyricsForSong(song)
                            val preparedUrls = mediaServer.prepareMediaForSong(
                                song = song,
                                localIp = localIp,
                                syncedLyricsLines = resolvedLyrics.lines,
                                syncOffsetMs = resolvedLyrics.offsetMs,
                                tvLyricsEnabled = lyricsEnabled,
                                enableTvVideoHls = useTvVideoHls,
                                resetHlsSession = true
                            )
                            preparedUrls to resolvedLyrics.lines.isNotEmpty()
                        }
                    }

                    if (activeLoadGen != currentCastLoadGeneration) return@launch
                    if (urls == null) {
                        _sessionState.update { it.copy(errorMessage = "Could not prepare local stream for ${song.displayTitle}") }
                        return@launch
                    }
                    val session = currentGoogleCastSession()
                    val client = session?.remoteMediaClient
                    if (session == null || client == null) {
                        _sessionState.update { it.copy(errorMessage = "Cast session is not active. Tap your TV to reconnect.") }
                        return@launch
                    }
                    ensureRemoteMediaCallbackRegistered(session)

                    val usingHls = useTvVideoHls && !urls.hlsVideoUrl.isNullOrBlank()
                    currentSongUsingHlsVideo = usingHls
                    val style = buildTvLyricsTrackStyle()

                    try {
                        val currentMediaInfo = buildGoogleCastMediaInfo(
                            song = song,
                            urls = urls,
                            style = style,
                            preferHlsVideo = usingHls,
                            queueIndex = queueIndex,
                            loadGeneration = activeLoadGen
                        )
                        val activeTrackIds = if (!usingHls && lyricsEnabled && urls.hasSyncedLyrics) {
                            longArrayOf(LYRICS_TRACK_ID)
                        } else {
                            longArrayOf()
                        }

                        expectedLoadSongId = song.id
                        lastLoadDispatchedAtMs = SystemClock.elapsedRealtime()

                        if (usingHls) {
                            // Pre-encode the starting 2s segment in parallel with the LOAD IPC round-trip!
                            mediaServer.prewarmHlsSegment(song.id, safeStartPos)
                            // Direct LOAD resets CAF's HLS/MSE player cleanly, avoiding CAF
                            // queueLoad stale-item transition skips after natural EOF!
                            val loadRequest = MediaLoadRequestData.Builder()
                                .setMediaInfo(currentMediaInfo)
                                .setAutoplay(true)
                                .setCurrentTime(safeStartPos)
                                .build()
                            client.load(loadRequest)
                        } else {
                            val customData = JSONObject().put("songId", song.id)
                                .put("loadGen", activeLoadGen)
                                .apply {
                                    if (queueIndex >= 0) put("queueIndex", queueIndex)
                                }
                            val currentItem = MediaQueueItem.Builder(currentMediaInfo)
                                .setAutoplay(true)
                                .setCustomData(customData)
                                .apply {
                                    if (activeTrackIds.isNotEmpty()) setActiveTrackIds(activeTrackIds)
                                }
                                .build()
                            client.queueLoad(
                                arrayOf(currentItem),
                                0,
                                MediaStatus.REPEAT_MODE_REPEAT_OFF,
                                safeStartPos,
                                null
                            )
                            try {
                                client.setTextTrackStyle(style)
                                if (activeTrackIds.isNotEmpty()) {
                                    client.setActiveMediaTracks(activeTrackIds)
                                }
                            } catch (_: Throwable) {}
                        }

                        _sessionState.update {
                            it.copy(
                                castingSong = song,
                                isRemotePlaying = true,
                                hasSyncedLyricsOnTv = hasLyrics,
                                remotePositionMs = safeStartPos,
                                remoteDurationMs = song.durationMs,
                                statusMessage = "Casting to ${device.name}",
                                errorMessage = null
                            )
                        }
                        onRemotePlaybackTick?.invoke(safeStartPos, true)
                        startProgressPolling()
                        scheduleLoadStallWatchdog(
                            expectedGen = activeLoadGen,
                            song = song,
                            startPositionMs = safeStartPos,
                            queueIndex = queueIndex
                        )

                        // Pre-cache upcoming track metadata/artwork (and pre-queue audio-only speaker items)
                        syncUpcomingQueue(initialDelayMs = 850L)
                    } catch (e: Throwable) {
                        _sessionState.update {
                            it.copy(errorMessage = "Failed to load track on ${device.name}: ${e.message ?: "Unknown error"}")
                        }
                    }
                }

                CastProtocol.DLNA_UPNP -> {
                    val result = pushSongToDlna(device, song, safeStartPos)
                    if (result.isSuccess) {
                        _sessionState.update {
                            it.copy(
                                castingSong = song,
                                isRemotePlaying = true,
                                hasSyncedLyricsOnTv = false,
                                remotePositionMs = safeStartPos,
                                remoteDurationMs = song.durationMs,
                                statusMessage = "Casting to ${device.name}",
                                errorMessage = null
                            )
                        }
                        onRemotePlaybackTick?.invoke(safeStartPos, true)
                        startProgressPolling()
                    } else {
                        _sessionState.update {
                            it.copy(
                                errorMessage = result.exceptionOrNull()?.message
                                    ?: "TV could not play ${song.displayTitle}."
                            )
                        }
                    }
                }
            }
        }
    }

    private fun scheduleLoadStallWatchdog(
        expectedGen: Long,
        song: Song,
        startPositionMs: Long,
        queueIndex: Int
    ) {
        loadStallWatchdogJob?.cancel()
        loadStallWatchdogJob = scope.launch {
            delay(6_500L)
            if (currentCastLoadGeneration != expectedGen) return@launch
            val st = _sessionState.value
            if (!st.isConnected || st.connectedDevice?.protocol != CastProtocol.GOOGLE_CAST) return@launch
            if (st.castingSong?.id != song.id) return@launch
            if (googleCastWasPlayingSinceLoad) return@launch

            val client = currentGoogleCastSession()?.remoteMediaClient
            val status = client?.mediaStatus
            val pState = status?.playerState ?: MediaStatus.PLAYER_STATE_UNKNOWN
            val remotePos = client?.approximateStreamPosition ?: 0L
            if (pState == MediaStatus.PLAYER_STATE_PLAYING || remotePos > 1_000L) {
                googleCastWasPlayingSinceLoad = true
                return@launch
            }

            // Receiver is stuck in LOADING/BUFFERING at 0ms — recover automatically!
            if (currentTrackStallRetryCount == 0) {
                currentTrackStallRetrySongId = song.id
                currentTrackStallRetryCount = 1
                castSong(song, startPositionMs, queueIndex)
            } else if (currentSongUsingHlsVideo && song.id !in hlsFallbackSongIds) {
                hlsFallbackSongIds.add(song.id)
                currentSongUsingHlsVideo = false
                currentTrackStallRetrySongId = song.id
                currentTrackStallRetryCount = 2
                castSong(song, startPositionMs, queueIndex)
            }
        }
    }

    /**
     * Immediately pauses a stale remote track on the receiver (used if CAF auto-advanced
     * to a preloaded item right before a last-second queue edit finished syncing).
     */
    fun pauseStaleRemoteItemImmediately() {
        try {
            currentGoogleCastSession()?.remoteMediaClient?.pause()
        } catch (_: Throwable) {}
    }

    private suspend fun awaitCastPendingResult(
        pendingResult: PendingResult<RemoteMediaClient.MediaChannelResult>?,
        timeoutMs: Long = 1500L
    ): RemoteMediaClient.MediaChannelResult? {
        if (pendingResult == null) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                try {
                    pendingResult.setResultCallback { result ->
                        if (cont.isActive) {
                            cont.resume(result)
                        }
                    }
                } catch (_: Throwable) {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    private fun collectNonCurrentRemoteItemIds(
        client: RemoteMediaClient,
        currentItemId: Int
    ): IntArray {
        val ids = LinkedHashSet<Int>()
        try {
            client.mediaQueue.itemIds?.forEach { id ->
                if (id != MediaQueueItem.INVALID_ITEM_ID && id != currentItemId) {
                    ids.add(id)
                }
            }
        } catch (_: Throwable) {}
        try {
            val status = client.mediaStatus
            status?.queueItems?.forEach { item ->
                if (item.itemId != MediaQueueItem.INVALID_ITEM_ID && item.itemId != currentItemId) {
                    ids.add(item.itemId)
                }
            }
            val preloadedId = status?.preloadedItemId ?: MediaQueueItem.INVALID_ITEM_ID
            if (preloadedId != MediaQueueItem.INVALID_ITEM_ID && preloadedId != currentItemId) {
                ids.add(preloadedId)
            }
        } catch (_: Throwable) {}
        synchronized(trackedTrailingRemoteItemIds) {
            trackedTrailingRemoteItemIds.forEach { id ->
                if (id != MediaQueueItem.INVALID_ITEM_ID && id != currentItemId) {
                    ids.add(id)
                }
            }
        }
        return ids.toIntArray()
    }

    private fun recordTrackedTrailingIds(client: RemoteMediaClient, currentItemId: Int) {
        val observed = LinkedHashSet<Int>()
        try {
            client.mediaQueue.itemIds?.forEach { id ->
                if (id != MediaQueueItem.INVALID_ITEM_ID && id != currentItemId) {
                    observed.add(id)
                }
            }
        } catch (_: Throwable) {}
        try {
            val status = client.mediaStatus
            status?.queueItems?.forEach { item ->
                if (item.itemId != MediaQueueItem.INVALID_ITEM_ID && item.itemId != currentItemId) {
                    observed.add(item.itemId)
                }
            }
            val preloadedId = status?.preloadedItemId ?: MediaQueueItem.INVALID_ITEM_ID
            if (preloadedId != MediaQueueItem.INVALID_ITEM_ID && preloadedId != currentItemId) {
                observed.add(preloadedId)
            }
        } catch (_: Throwable) {}
        synchronized(trackedTrailingRemoteItemIds) {
            trackedTrailingRemoteItemIds.clear()
            trackedTrailingRemoteItemIds.addAll(observed)
        }
    }

    /**
     * Immediately synchronizes the Chromecast receiver's upcoming pre-queued item with the
     * user's latest queue order, shuffle state, duplicate removals, and repeat settings.
     * Awaits removal of all stale remote item IDs (from mediaQueue.itemIds, mediaStatus,
     * preloadedItemId, and tracked IDs) before inserting the authoritative next track.
     */
    fun syncUpcomingQueue(initialDelayMs: Long = 0L) {
        val stateSnapshot = _sessionState.value
        val device = stateSnapshot.connectedDevice ?: return
        if (!stateSnapshot.isConnected || device.protocol != CastProtocol.GOOGLE_CAST) return
        val currentSong = stateSnapshot.castingSong ?: return

        val syncGen = ++queueSyncGeneration
        preQueueJob?.cancel()
        preQueueJob = scope.launch {
            if (initialDelayMs > 0L) {
                delay(initialDelayMs)
            }
            if (syncGen != queueSyncGeneration) return@launch
            val liveState = _sessionState.value
            if (!liveState.isConnected || liveState.castingSong?.id != currentSong.id) return@launch

            val upcoming = resolveUpcomingTrack()
            val session = currentGoogleCastSession() ?: return@launch
            val activeClient = session.remoteMediaClient ?: return@launch
            ensureRemoteMediaCallbackRegistered(session)

            // Wait briefly if the receiver has not yet reported currentItemId right after queueLoad.
            var currentItemId = activeClient.mediaStatus?.currentItemId ?: MediaQueueItem.INVALID_ITEM_ID
            var waitAttempts = 0
            while (currentItemId == MediaQueueItem.INVALID_ITEM_ID && waitAttempts < 3) {
                delay(300L)
                if (syncGen != queueSyncGeneration) return@launch
                currentItemId = activeClient.mediaStatus?.currentItemId ?: MediaQueueItem.INVALID_ITEM_ID
                waitAttempts++
            }

            // When at end of queue OR when current song is explicitly repeating (REPEAT_MODE_ONE / repeat count),
            // strip every stale trailing remote item so onRemoteTrackFinished deterministically handles repeat/stop.
            if (upcoming == null || upcoming.isRepeatOfCurrent) {
                if (currentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                    val staleIds = collectNonCurrentRemoteItemIds(activeClient, currentItemId)
                    if (staleIds.isNotEmpty()) {
                        try {
                            awaitCastPendingResult(activeClient.queueRemoveItems(staleIds, null))
                        } catch (_: Throwable) {}
                    }
                    trackedTrailingRemoteItemIds.clear()
                }
                lastPreQueuedNextSongId = null
                lastPreQueuedNextQueueIndex = null
                return@launch
            }

            // Short-circuit ONLY when the receiver has exactly ONE non-current item AND it matches our upcoming track.
            if (currentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                val allNonCurrentIds = collectNonCurrentRemoteItemIds(activeClient, currentItemId)
                if (allNonCurrentIds.size == 1 &&
                    lastPreQueuedNextSongId == upcoming.song.id &&
                    (upcoming.queueIndex < 0 || lastPreQueuedNextQueueIndex == upcoming.queueIndex)
                ) {
                    val soleItem = activeClient.mediaStatus?.queueItems?.firstOrNull { it.itemId == allNonCurrentIds[0] }
                    val soleSongId = soleItem?.customData?.optLong("songId", -1L)
                        ?: soleItem?.media?.customData?.optLong("songId", -1L)
                        ?: lastPreQueuedNextSongId
                        ?: -1L
                    val soleQueueIdx = soleItem?.customData?.optInt("queueIndex", -1)
                        ?: lastPreQueuedNextQueueIndex
                        ?: -1
                    if (soleSongId == upcoming.song.id &&
                        (upcoming.queueIndex < 0 || soleQueueIdx == upcoming.queueIndex)
                    ) {
                        recordTrackedTrailingIds(activeClient, currentItemId)
                        return@launch
                    }
                }
            }

            // Keep the actively playing song pinned so preparing multiple edited next-tracks never evicts it!
            mediaServer.setProtectedSongId(currentSong.id)

            val nextUseHls = device.kind != CastDeviceKind.SPEAKER && upcoming.song.id !in hlsFallbackSongIds
            if (nextUseHls) {
                // CRITICAL FOR GOOGLE TV / ANDROID TV HLS VIDEO RELIABILITY:
                // CAF Default Media Receiver frequently stalls on a black loading screen when
                // auto-advancing between two local HLS VOD `.m3u8` streams via `queueInsertItems`.
                // Instead, keep the receiver queue strictly single-item (stripping any stale trailing
                // items), pre-warm artwork/lyrics on IO without touching hardware video encoders, and
                // let `onRemoteTrackFinished` issue a clean fresh `queueLoad` (`castSong`) that always
                // respects the user's exact latest queue order and starts playing immediately!
                if (currentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                    val staleIds = collectNonCurrentRemoteItemIds(activeClient, currentItemId)
                    if (staleIds.isNotEmpty()) {
                        try {
                            awaitCastPendingResult(activeClient.queueRemoveItems(staleIds, null))
                        } catch (_: Throwable) {}
                    }
                    trackedTrailingRemoteItemIds.clear()
                }
                lastPreQueuedNextSongId = null
                lastPreQueuedNextQueueIndex = null

                val localIp = resolveLocalIpOnIo() ?: return@launch
                withContext(Dispatchers.IO) {
                    val nextLyrics = resolveSyncedLyricsForSong(upcoming.song)
                    mediaServer.prepareMediaForSong(
                        song = upcoming.song,
                        localIp = localIp,
                        syncedLyricsLines = nextLyrics.lines,
                        syncOffsetMs = nextLyrics.offsetMs,
                        tvLyricsEnabled = _sessionState.value.tvLyricsEnabled,
                        enableTvVideoHls = false
                    )
                }
                return@launch
            }

            val localIp = resolveLocalIpOnIo() ?: return@launch
            val nextPrepared = withContext(Dispatchers.IO) {
                val nextLyrics = resolveSyncedLyricsForSong(upcoming.song)
                mediaServer.prepareMediaForSong(
                    song = upcoming.song,
                    localIp = localIp,
                    syncedLyricsLines = nextLyrics.lines,
                    syncOffsetMs = nextLyrics.offsetMs,
                    tvLyricsEnabled = _sessionState.value.tvLyricsEnabled,
                    enableTvVideoHls = false
                )
            } ?: return@launch

            if (syncGen != queueSyncGeneration) return@launch
            val postState = _sessionState.value
            if (!postState.isConnected || postState.castingSong?.id != currentSong.id) return@launch

            val postClient = currentGoogleCastSession()?.remoteMediaClient ?: return@launch
            val postCurrentItemId = postClient.mediaStatus?.currentItemId ?: MediaQueueItem.INVALID_ITEM_ID

            val style = buildTvLyricsTrackStyle()
            val nextUsingHls = device.kind != CastDeviceKind.SPEAKER &&
                upcoming.song.id !in hlsFallbackSongIds &&
                !nextPrepared.hlsVideoUrl.isNullOrBlank()
            val nextMediaInfo = buildGoogleCastMediaInfo(
                song = upcoming.song,
                urls = nextPrepared,
                style = style,
                preferHlsVideo = nextUsingHls
            )
            val nextActiveTracks = if (!nextUsingHls && postState.tvLyricsEnabled && nextPrepared.hasSyncedLyrics) {
                longArrayOf(LYRICS_TRACK_ID)
            } else {
                longArrayOf()
            }
            val nextCustomData = JSONObject().put("songId", upcoming.song.id).apply {
                if (upcoming.queueIndex >= 0) put("queueIndex", upcoming.queueIndex)
            }
            val nextItem = MediaQueueItem.Builder(nextMediaInfo)
                .setAutoplay(true)
                .setPreloadTime(2.5)
                .setCustomData(nextCustomData)
                .apply {
                    if (nextActiveTracks.isNotEmpty()) setActiveTrackIds(nextActiveTracks)
                }
                .build()

            try {
                // Step 1: Strip EVERY stale non-current item on the receiver and AWAIT completion first!
                if (postCurrentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                    val staleIds = collectNonCurrentRemoteItemIds(postClient, postCurrentItemId)
                    if (staleIds.isNotEmpty()) {
                        awaitCastPendingResult(postClient.queueRemoveItems(staleIds, null))
                    }
                    if (syncGen != queueSyncGeneration) return@launch
                    if (_sessionState.value.castingSong?.id != currentSong.id) return@launch

                    // Step 2: Double-check if any straggler ID remains in mediaQueue.itemIds and strip it too.
                    val remainingIds = collectNonCurrentRemoteItemIds(postClient, postCurrentItemId)
                    if (remainingIds.isNotEmpty()) {
                        awaitCastPendingResult(postClient.queueRemoveItems(remainingIds, null))
                    }
                    if (syncGen != queueSyncGeneration) return@launch
                    if (_sessionState.value.castingSong?.id != currentSong.id) return@launch
                }

                // Step 3: Insert the authoritative next track immediately ahead of any surviving trailing item
                // (or at the tail when empty, which is immediately after the current item).
                val insertBeforeId = if (postCurrentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                    val currentQueueIds = try {
                        postClient.mediaQueue.itemIds
                    } catch (_: Throwable) {
                        null
                    }
                    val curIdx = currentQueueIds?.indexOf(postCurrentItemId) ?: -1
                    if (currentQueueIds != null && curIdx >= 0 && curIdx + 1 < currentQueueIds.size) {
                        currentQueueIds[curIdx + 1]
                    } else {
                        MediaQueueItem.INVALID_ITEM_ID
                    }
                } else {
                    MediaQueueItem.INVALID_ITEM_ID
                }

                lastPreQueuedNextSongId = upcoming.song.id
                lastPreQueuedNextQueueIndex = upcoming.queueIndex
                awaitCastPendingResult(
                    postClient.queueInsertItems(arrayOf(nextItem), insertBeforeId, null)
                )
                val finalCurrentItemId = postClient.mediaStatus?.currentItemId ?: postCurrentItemId
                if (finalCurrentItemId != MediaQueueItem.INVALID_ITEM_ID) {
                    recordTrackedTrailingIds(postClient, finalCurrentItemId)
                }
            } catch (_: Throwable) {}
        }
    }

    /**
     * Called when Chromecast seamlessly advances to the pre-queued next track on its own,
     * SYNCHRONOUSLY updating [CastSessionState.castingSong] to prevent duplicate auto-advance triggers,
     * then refreshing lyrics and pre-queuing the following track.
     */
    fun onSyncedAutoAdvance(activeSong: Song, upcomingNextSong: Song? = null) {
        val device = _sessionState.value.connectedDevice ?: return
        val activeUsingHls = device.protocol == CastProtocol.GOOGLE_CAST &&
            device.kind != CastDeviceKind.SPEAKER &&
            activeSong.id !in hlsFallbackSongIds
        currentSongUsingHlsVideo = activeUsingHls
        mediaServer.setProtectedSongId(activeSong.id)
        trackedTrailingRemoteItemIds.clear()

        // Update castingSong SYNCHRONOUSLY before launching any IO work so back-to-back
        // onStatusUpdated callbacks never mistake the new track for a second auto-advance!
        _sessionState.update {
            it.copy(
                castingSong = activeSong,
                isRemotePlaying = true,
                remotePositionMs = 0L,
                remoteDurationMs = activeSong.durationMs,
                statusMessage = "Casting to ${device.name}",
                errorMessage = null
            )
        }
        onRemotePlaybackTick?.invoke(0L, true)

        scope.launch {
            val lyricsEnabled = _sessionState.value.tvLyricsEnabled
            val resolvedCurrent = withContext(Dispatchers.IO) {
                resolveSyncedLyricsForSong(activeSong).also { res ->
                    mediaServer.updateLiveLyricsForSong(
                        songId = activeSong.id,
                        durationMs = activeSong.durationMs,
                        syncedLyricsLines = res.lines,
                        syncOffsetMs = res.offsetMs,
                        tvLyricsEnabled = lyricsEnabled
                    )
                }
            }
            if (_sessionState.value.castingSong?.id == activeSong.id) {
                _sessionState.update {
                    it.copy(hasSyncedLyricsOnTv = resolvedCurrent.lines.isNotEmpty())
                }
            }
            // Give the active track's initial HLS segment priority before preparing the next item
            syncUpcomingQueue(initialDelayMs = 800L)
        }
    }

    /**
     * Pushes newly loaded, fetched, edited, or offset-adjusted lyrics from the app directly
     * into the live TV HLS stream and updates the Cast sheet status immediately.
     */
    fun updateLyricsForSong(songId: Long, lyrics: Lyrics?, offsetMs: Long) {
        val state = _sessionState.value
        if (!state.isActiveSession) return
        val castingSong = state.castingSong
        val syncedLines = extractSyncedLinesFromModel(lyrics)
        val hasLyricsNow = syncedLines.isNotEmpty()
        val isCurrentSong = castingSong?.id == songId
        val hadLyricsBefore = state.hasSyncedLyricsOnTv
        val lyricsEnabled = state.tvLyricsEnabled

        scope.launch {
            withContext(Dispatchers.IO) {
                mediaServer.updateLiveLyricsForSong(
                    songId = songId,
                    durationMs = castingSong?.takeIf { it.id == songId }?.durationMs ?: 0L,
                    syncedLyricsLines = syncedLines,
                    syncOffsetMs = offsetMs,
                    tvLyricsEnabled = lyricsEnabled
                )
            }
            if (isCurrentSong) {
                if (hadLyricsBefore != hasLyricsNow) {
                    _sessionState.update { it.copy(hasSyncedLyricsOnTv = hasLyricsNow) }
                }
                // Flush the Chromecast HLS buffer once when lyrics first become available mid-song
                if (!hadLyricsBefore && hasLyricsNow && lyricsEnabled && currentSongUsingHlsVideo && state.isConnected) {
                    seekRemote(_sessionState.value.remotePositionMs)
                }
            }
        }
    }

    fun setTvLyricsEnabled(enabled: Boolean) {
        _sessionState.update { it.copy(tvLyricsEnabled = enabled) }
        val state = _sessionState.value
        val device = state.connectedDevice ?: return
        if (device.protocol != CastProtocol.GOOGLE_CAST) return
        val song = state.castingSong
        if (song != null) {
            scope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    resolveSyncedLyricsForSong(song).also { res ->
                        mediaServer.updateLiveLyricsForSong(
                            songId = song.id,
                            durationMs = song.durationMs,
                            syncedLyricsLines = res.lines,
                            syncOffsetMs = res.offsetMs,
                            tvLyricsEnabled = enabled
                        )
                    }
                }
                if (resolved.lines.isNotEmpty() && !state.hasSyncedLyricsOnTv) {
                    _sessionState.update { it.copy(hasSyncedLyricsOnTv = true) }
                }
                if (currentSongUsingHlsVideo) {
                    // Refresh TV buffer at current position so toggling lyrics on/off takes effect immediately
                    seekRemote(_sessionState.value.remotePositionMs)
                } else {
                    val client = currentGoogleCastSession()?.remoteMediaClient ?: return@launch
                    try {
                        if (enabled && resolved.lines.isNotEmpty()) {
                            client.setTextTrackStyle(buildTvLyricsTrackStyle())
                            client.setActiveMediaTracks(longArrayOf(LYRICS_TRACK_ID))
                        } else {
                            client.setActiveMediaTracks(longArrayOf())
                        }
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun buildGoogleCastMediaInfo(
        song: Song,
        urls: CastMediaUrls,
        style: TextTrackStyle,
        preferHlsVideo: Boolean,
        queueIndex: Int = -1,
        loadGeneration: Long = -1L
    ): MediaInfo {
        val mediaCustomData = JSONObject().put("songId", song.id).apply {
            if (queueIndex >= 0) put("queueIndex", queueIndex)
            if (loadGeneration > 0L) put("loadGen", loadGeneration)
        }
        if (preferHlsVideo && !urls.hlsVideoUrl.isNullOrBlank()) {
            val videoMetadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC).apply {
                putString(MediaMetadata.KEY_TITLE, song.displayTitle)
                putString(MediaMetadata.KEY_SUBTITLE, song.displayArtist)
                urls.artworkUrl?.let { art ->
                    addImage(WebImage(Uri.parse(art)))
                }
            }
            return MediaInfo.Builder(urls.hlsVideoUrl)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType("application/x-mpegurl")
                .setHlsSegmentFormat(HlsSegmentFormat.TS)
                .setHlsVideoSegmentFormat(HlsVideoSegmentFormat.MPEG2_TS)
                .setMetadata(videoMetadata)
                .setCustomData(mediaCustomData)
                .apply {
                    if (song.durationMs > 0L) setStreamDuration(song.durationMs)
                }
                .build()
        }

        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, song.displayTitle)
            putString(MediaMetadata.KEY_ARTIST, song.displayArtist)
            putString(MediaMetadata.KEY_ALBUM_TITLE, song.displayAlbum)
            urls.artworkUrl?.let { art ->
                addImage(WebImage(Uri.parse(art)))
            }
        }
        val tracks = if (urls.hasSyncedLyrics && !urls.lyricsVttUrl.isNullOrBlank()) {
            listOf(
                MediaTrack.Builder(LYRICS_TRACK_ID, MediaTrack.TYPE_TEXT)
                    .setName("Lyrics")
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(urls.lyricsVttUrl)
                    .setContentType("text/vtt")
                    .setLanguage("en-US")
                    .build()
            )
        } else {
            emptyList()
        }
        return MediaInfo.Builder(urls.streamUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(urls.mimeType)
            .setMetadata(metadata)
            .setCustomData(mediaCustomData)
            .apply {
                if (song.durationMs > 0L) setStreamDuration(song.durationMs)
                if (tracks.isNotEmpty()) {
                    setMediaTracks(tracks)
                    setTextTrackStyle(style)
                }
            }
            .build()
    }

    private fun buildTvLyricsTrackStyle(): TextTrackStyle {
        return TextTrackStyle().apply {
            foregroundColor = Color.argb(255, 255, 255, 255)
            backgroundColor = Color.argb(150, 12, 16, 24)
            edgeType = TextTrackStyle.EDGE_TYPE_DROP_SHADOW
            edgeColor = Color.argb(215, 0, 0, 0)
            windowType = TextTrackStyle.WINDOW_TYPE_ROUNDED
            windowColor = Color.argb(110, 10, 14, 22)
            windowCornerRadius = 10
            fontGenericFamily = TextTrackStyle.FONT_FAMILY_SANS_SERIF
            fontStyle = TextTrackStyle.FONT_STYLE_BOLD
            fontScale = 1.0f
        }
    }

    private data class ResolvedLyrics(
        val lines: List<Pair<Long, String>>,
        val offsetMs: Long
    )

    private fun extractSyncedLinesFromModel(lyrics: Lyrics?): List<Pair<Long, String>> {
        if (lyrics == null || lyrics.source == "loading") return emptyList()
        val parsed = try {
            lyrics.parseSyncedLines()
        } catch (_: Throwable) {
            emptyList()
        }
        if (parsed.isNotEmpty()) return parsed
        val raw = lyrics.syncedLyricsJson?.takeIf { it.isNotBlank() } ?: lyrics.plainLyrics.orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            LrcParser.parseLrcToLines(raw).map { it.timeMs to it.text }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun readLrcFileLines(file: File): List<Pair<Long, String>> {
        if (!file.exists() || !file.canRead() || file.length() !in 1L..1_048_576L) return emptyList()
        val rawUtf8 = try {
            file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        } catch (_: Throwable) {
            ""
        }
        val utf8Lines = try {
            LrcParser.parseLrcToLines(rawUtf8).map { it.timeMs to it.text }
        } catch (_: Throwable) {
            emptyList()
        }
        if (utf8Lines.isNotEmpty()) return utf8Lines

        // Fallback for non-UTF8 encoded .lrc files
        return try {
            val rawAlt = file.readText(Charsets.ISO_8859_1)
            LrcParser.parseLrcToLines(rawAlt).map { it.timeMs to it.text }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private suspend fun resolveSyncedLyricsForSong(song: Song): ResolvedLyrics {
        return try {
            var offsetMs = try {
                UserPreferencesRepository.getInstance(appContext).getLyricsSyncOffsetMs(song.id)
            } catch (_: Throwable) {
                0L
            }

            // 1. Live in-memory lyrics already displayed in MusicViewModel (covers embedded tags, online fetches, edits)
            val liveEntry = try {
                currentLyricsProvider?.invoke(song.id)
            } catch (_: Throwable) {
                null
            }
            if (liveEntry != null) {
                offsetMs = liveEntry.second
                val liveLines = extractSyncedLinesFromModel(liveEntry.first)
                if (liveLines.isNotEmpty()) {
                    return ResolvedLyrics(liveLines, offsetMs)
                }
            }

            // 2. Room DB cached lyrics
            val dbLyrics = try {
                AppDatabase.getInstance(appContext).lyricsDao().getLyricsForSong(song.id)?.toDomainModel()
            } catch (_: Throwable) {
                null
            }
            val dbLines = extractSyncedLinesFromModel(dbLyrics)
            if (dbLines.isNotEmpty()) {
                return ResolvedLyrics(dbLines, offsetMs)
            }

            // 3. Internal app cacheDir/lyrics/<songId>.lrc
            val cachedLrcFile = File(File(appContext.cacheDir, "lyrics"), "${song.id}.lrc")
            val cachedLines = readLrcFileLines(cachedLrcFile)
            if (cachedLines.isNotEmpty()) {
                return ResolvedLyrics(cachedLines, offsetMs)
            }

            // 4. Sidecar .lrc file alongside the audio file
            if (song.path.isNotBlank()) {
                val lrcFile = LrcParser.findLocalLrcFile(song.path)
                    ?: File("${song.path.substringBeforeLast('.', song.path)}.lrc")
                val sidecarLines = readLrcFileLines(lrcFile)
                if (sidecarLines.isNotEmpty()) {
                    return ResolvedLyrics(sidecarLines, offsetMs)
                }
            }

            ResolvedLyrics(emptyList(), offsetMs)
        } catch (_: Throwable) {
            ResolvedLyrics(emptyList(), 0L)
        }
    }

    private suspend fun pushSongToDlna(
        device: CastDevice,
        song: Song,
        startPositionMs: Long
    ): Result<Unit> {
        val localIp = resolveLocalIpOnIo()
            ?: return Result.failure(IllegalStateException("Wi-Fi network unavailable"))
        val urls = withContext(Dispatchers.IO) {
            mediaServer.prepareMediaForSong(song, localIp, null)
        } ?: return Result.failure(IllegalStateException("Could not start local stream server"))

        val loadRes = dlnaEngine.loadAndPlay(device, song, urls)
        if (loadRes.isSuccess && startPositionMs > 2000L) {
            delay(450)
            dlnaEngine.seek(device, startPositionMs)
        }
        return loadRes
    }

    fun setRemotePlayState(play: Boolean) {
        val state = _sessionState.value
        val device = state.connectedDevice ?: return
        silenceLocalPlaybackIfNeeded()
        lastDispatchedPlayState = play
        lastPlayPauseDispatchedAtMs = SystemClock.elapsedRealtime()

        when (device.protocol) {
            CastProtocol.GOOGLE_CAST -> {
                val client = currentGoogleCastSession()?.remoteMediaClient ?: return
                try {
                    if (play) client.play() else client.pause()
                    _sessionState.update { it.copy(isRemotePlaying = play) }
                    onRemotePlaybackTick?.invoke(state.remotePositionMs, play)
                } catch (_: Throwable) {}
            }
            CastProtocol.DLNA_UPNP -> {
                scope.launch {
                    val res = if (play) dlnaEngine.play(device) else dlnaEngine.pause(device)
                    if (res.isSuccess) {
                        _sessionState.update { it.copy(isRemotePlaying = play) }
                        onRemotePlaybackTick?.invoke(state.remotePositionMs, play)
                    }
                }
            }
        }
    }

    fun toggleRemotePlayPause() {
        setRemotePlayState(!_sessionState.value.isRemotePlaying)
    }

    fun seekRemote(positionMs: Long) {
        val state = _sessionState.value
        val device = state.connectedDevice ?: return
        val safePos = positionMs.coerceAtLeast(0L)
        lastSeekDispatchedAtMs = SystemClock.elapsedRealtime()
        lastSeekTargetPosMs = safePos
        if (safePos < maxConfirmedPosForCurrentLoadMs) {
            // Seeking backward lowers confirmed position so a subsequent premature drop can't look like EOF
            maxConfirmedPosForCurrentLoadMs = safePos
        }

        // Immediately preempt stale HLS prefetch and start encoding the seek target segment
        // in parallel with Chromecast's Wi-Fi seek IPC round-trip!
        state.castingSong?.id?.let { songId ->
            if (currentSongUsingHlsVideo) {
                mediaServer.onSeekHint(songId, safePos)
            }
        }

        _sessionState.update { it.copy(remotePositionMs = safePos) }
        onRemotePlaybackTick?.invoke(safePos, state.isRemotePlaying)

        when (device.protocol) {
            CastProtocol.GOOGLE_CAST -> {
                val client = currentGoogleCastSession()?.remoteMediaClient ?: return
                try {
                    val opts = MediaSeekOptions.Builder().setPosition(safePos).build()
                    client.seek(opts)
                } catch (_: Throwable) {}
            }
            CastProtocol.DLNA_UPNP -> {
                scope.launch {
                    dlnaEngine.seek(device, safePos)
                }
            }
        }
    }

    private fun silenceLocalPlaybackIfNeeded() {
        val wasPlayingLocally = try {
            isOwnLocalPlaybackPlayingProvider()
        } catch (_: Throwable) {
            false
        }
        if (wasPlayingLocally) {
            lastLocalSilencedAtMs = SystemClock.elapsedRealtime()
        }
        onEnsureLocalPlaybackSilenced?.invoke()
    }

    fun setHostActivityForeground(isForeground: Boolean) {
        isHostActivityForeground = isForeground
        if (isForeground && _sessionState.value.isConnected) {
            refreshDualVolumeState()
        }
    }

    fun setVolumeTargetMode(mode: CastVolumeTargetMode, showHud: Boolean = true) {
        refreshDualVolumeState(
            overrideTargetMode = mode,
            showHud = showHud,
            bumpHudEvent = showHud
        )
    }

    fun cycleVolumeTargetMode(showHud: Boolean = true): CastVolumeTargetMode {
        val next = when (_dualVolumeState.value.targetMode) {
            CastVolumeTargetMode.AUTO -> CastVolumeTargetMode.TV
            CastVolumeTargetMode.TV -> CastVolumeTargetMode.PHONE
            CastVolumeTargetMode.PHONE -> CastVolumeTargetMode.BOTH
            CastVolumeTargetMode.BOTH -> CastVolumeTargetMode.AUTO
        }
        setVolumeTargetMode(next, showHud = showHud)
        return next
    }

    fun showDualVolumeHud() {
        refreshDualVolumeState(showHud = true, bumpHudEvent = true)
    }

    fun dismissDualVolumeHud() {
        _dualVolumeState.update { it.copy(hudVisible = false) }
    }

    fun isExternalPhoneAudioActiveNow(): Boolean {
        externalPhoneAudioActiveOverride?.let { override ->
            return try {
                override()
            } catch (_: Throwable) {
                false
            }
        }
        val isExternalServicePlaying = try {
            isExternalAudioServicePlayingProvider()
        } catch (_: Throwable) {
            false
        }
        val isOwnPlaying = try {
            isOwnLocalPlaybackPlayingProvider()
        } catch (_: Throwable) {
            false
        }
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val startedExternalConfig = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
            val configs = try {
                am.activePlaybackConfigurations.orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
            CastDualVolumeMath.hasStartedExternalPlaybackConfiguration(
                configs = configs,
                isOwnLocalPlaybackPlaying = isOwnPlaying
            )
        } else {
            false
        }
        val musicActive = try {
            am?.isMusicActive == true
        } catch (_: Throwable) {
            false
        }
        val now = SystemClock.elapsedRealtime()
        val withinSilenceGrace = lastLocalSilencedAtMs > 0L &&
            (now - lastLocalSilencedAtMs) in 0L until CastDualVolumeMath.LOCAL_SILENCE_GRACE_MS
        return CastDualVolumeMath.evaluateExternalPhoneAudioActive(
            isExternalAudioServicePlaying = isExternalServicePlaying,
            hasStartedExternalConfig = startedExternalConfig,
            isAudioManagerMusicActive = musicActive,
            isOwnLocalPlaybackPlaying = isOwnPlaying,
            withinLocalSilenceGraceWindow = withinSilenceGrace
        )
    }

    fun resolveCurrentVolumeTarget(): ResolvedCastVolumeTarget {
        val externalActive = isExternalPhoneAudioActiveNow()
        return CastDualVolumeMath.resolveTarget(_dualVolumeState.value.targetMode, externalActive)
    }

    fun refreshDualVolumeState(
        overrideTargetMode: CastVolumeTargetMode? = null,
        overrideTvVolume: Float? = null,
        overridePhoneStep: Int? = null,
        showHud: Boolean? = null,
        bumpHudEvent: Boolean = false
    ) {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val maxStep = try {
            (am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
        } catch (_: Throwable) {
            15
        }
        val curStep = (overridePhoneStep ?: try {
            am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: _dualVolumeState.value.phoneVolumeStep
        } catch (_: Throwable) {
            _dualVolumeState.value.phoneVolumeStep
        }).coerceIn(0, maxStep)
        val systemMuted = isPhoneStreamMuted(am)
        val phoneMuted = systemMuted || curStep == 0
        val phoneFraction = CastDualVolumeMath.phoneFractionFromStep(curStep, maxStep)
        val tvVol = (overrideTvVolume ?: _sessionState.value.remoteVolume).coerceIn(0f, 1f)
        val externalActive = isExternalPhoneAudioActiveNow()

        _dualVolumeState.update { prev ->
            val mode = overrideTargetMode ?: prev.targetMode
            val resolved = CastDualVolumeMath.resolveTarget(mode, externalActive)
            prev.copy(
                targetMode = mode,
                resolvedTarget = resolved,
                tvVolume = tvVol,
                isTvMuted = tvVol <= 0.001f,
                phoneVolume = phoneFraction,
                phoneVolumeStep = curStep,
                phoneMaxVolumeStep = maxStep,
                isPhoneMuted = phoneMuted,
                isExternalPhoneAudioActive = externalActive,
                hudVisible = showHud ?: prev.hudVisible,
                hudEventId = if (bumpHudEvent) prev.hudEventId + 1L else prev.hudEventId,
                activeDeviceName = _sessionState.value.connectedDevice?.name
            )
        }
    }

    fun adjustTvVolume(delta01: Float) {
        val stepped = CastDualVolumeMath.stepRemoteVolume(_sessionState.value.remoteVolume, delta01)
        setRemoteVolume(stepped)
    }

    fun setPhoneVolume(volume01: Float) {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxStep = try {
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        } catch (_: Throwable) {
            15
        }
        val targetStep = CastDualVolumeMath.phoneStepFromFraction(volume01, maxStep)
        val currentStep = try {
            am.getStreamVolume(AudioManager.STREAM_MUSIC)
        } catch (_: Throwable) {
            targetStep
        }
        lastLocalPhoneVolumeCommandAtMs = SystemClock.elapsedRealtime()
        if (targetStep > 0) {
            lastPreMutePhoneStep = targetStep
            if (isPhoneStreamMuted(am)) {
                try {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                } catch (_: Throwable) {}
            }
        }
        if (targetStep != currentStep) {
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
            } catch (_: Throwable) {}
        }
        refreshDualVolumeState(overridePhoneStep = targetStep)
    }

    fun adjustPhoneStreamVolume(direction: Int, showSystemUi: Boolean = false) {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxStep = try {
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        } catch (_: Throwable) {
            15
        }
        val beforeStep = try {
            am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxStep)
        } catch (_: Throwable) {
            _dualVolumeState.value.phoneVolumeStep.coerceIn(0, maxStep)
        }
        if (beforeStep > 0) {
            lastPreMutePhoneStep = beforeStep
        }
        lastLocalPhoneVolumeCommandAtMs = SystemClock.elapsedRealtime()
        val adjustDir = if (direction >= 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        val flags = if (showSystemUi) AudioManager.FLAG_SHOW_UI else 0
        try {
            if (direction >= 0 && isPhoneStreamMuted(am)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, adjustDir, flags)
        } catch (_: Throwable) {}
        var afterStep = try {
            am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxStep)
        } catch (_: Throwable) {
            (beforeStep + if (direction >= 0) 1 else -1).coerceIn(0, maxStep)
        }
        val expectedStep = (beforeStep + if (direction >= 0) 1 else -1).coerceIn(0, maxStep)
        if (direction != 0 && afterStep == beforeStep && expectedStep != beforeStep) {
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, expectedStep, flags)
                afterStep = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxStep)
            } catch (_: Throwable) {
                afterStep = expectedStep
            }
        }
        if (afterStep > 0) {
            lastPreMutePhoneStep = afterStep
        }
        refreshDualVolumeState(overridePhoneStep = afterStep)
    }

    fun toggleTvMute(showHud: Boolean = true) {
        if (_sessionState.value.connectedDevice == null) return
        val cur = _sessionState.value.remoteVolume
        if (cur > 0.01f) {
            lastPreMuteTvVolume = cur
            setRemoteVolume(0f)
        } else {
            setRemoteVolume(lastPreMuteTvVolume.coerceIn(0.15f, 1f))
        }
        if (showHud) {
            refreshDualVolumeState(showHud = true, bumpHudEvent = true)
        }
    }

    fun togglePhoneMute(showHud: Boolean = true) {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxStep = try {
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        } catch (_: Throwable) {
            15
        }
        val curStep = try {
            am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxStep)
        } catch (_: Throwable) {
            _dualVolumeState.value.phoneVolumeStep.coerceIn(0, maxStep)
        }
        val muted = isPhoneStreamMuted(am) || curStep == 0
        lastLocalPhoneVolumeCommandAtMs = SystemClock.elapsedRealtime()
        val nextStep: Int
        if (!muted) {
            lastPreMutePhoneStep = curStep.coerceAtLeast(1)
            nextStep = 0
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            } catch (_: Throwable) {}
        } else {
            nextStep = lastPreMutePhoneStep.coerceIn(1, maxStep)
            try {
                if (isPhoneStreamMuted(am)) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextStep, 0)
            } catch (_: Throwable) {}
        }
        refreshDualVolumeState(
            overridePhoneStep = nextStep,
            showHud = if (showHud) true else null,
            bumpHudEvent = showHud
        )
    }

    fun toggleHardwareMute() {
        val target = resolveCurrentVolumeTarget()
        when (target) {
            ResolvedCastVolumeTarget.TV -> toggleTvMute(showHud = true)
            ResolvedCastVolumeTarget.PHONE -> togglePhoneMute(showHud = true)
            ResolvedCastVolumeTarget.BOTH -> {
                val tvAudible = _sessionState.value.remoteVolume > 0.01f
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val curStep = try {
                    am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: _dualVolumeState.value.phoneVolumeStep
                } catch (_: Throwable) {
                    _dualVolumeState.value.phoneVolumeStep
                }
                val phoneAudible = !isPhoneStreamMuted(am) && curStep > 0
                val shouldMuteBoth = tvAudible || phoneAudible
                if (shouldMuteBoth) {
                    if (tvAudible) {
                        lastPreMuteTvVolume = _sessionState.value.remoteVolume
                        setRemoteVolume(0f)
                    }
                    if (phoneAudible) {
                        togglePhoneMute(showHud = false)
                    }
                } else {
                    setRemoteVolume(lastPreMuteTvVolume.coerceIn(0.15f, 1f))
                    togglePhoneMute(showHud = false)
                }
                refreshDualVolumeState(showHud = true, bumpHudEvent = true)
            }
        }
    }

    /**
     * Handles hardware VOLUME_UP / VOLUME_DOWN presses while casting.
     * Routes cleanly to TV Cast, Phone STREAM_MUSIC, or Both simultaneously based on
     * [CastDualVolumeState.targetMode] and live non-cast phone playback state,
     * preserving press-and-hold repeat steps and surfacing the Dual-Volume HUD.
     */
    fun handleHardwareVolumeKey(
        direction: Int,
        isRepeat: Boolean = false,
        showSystemUiForPhone: Boolean = false
    ): ResolvedCastVolumeTarget {
        val delta = if (direction >= 0) 0.05f else -0.05f
        val target = resolveCurrentVolumeTarget()
        if (_sessionState.value.connectedDevice != null || _sessionState.value.isConnected) {
            when (target) {
                ResolvedCastVolumeTarget.TV -> adjustTvVolume(delta)
                ResolvedCastVolumeTarget.PHONE -> adjustPhoneStreamVolume(direction, showSystemUi = showSystemUiForPhone)
                ResolvedCastVolumeTarget.BOTH -> {
                    adjustTvVolume(delta)
                    adjustPhoneStreamVolume(direction, showSystemUi = showSystemUiForPhone)
                }
            }
        } else {
            adjustPhoneStreamVolume(direction, showSystemUi = showSystemUiForPhone)
        }
        refreshDualVolumeState(showHud = true, bumpHudEvent = true)
        return target
    }

    fun openSystemVolumePanel(activityContext: Context) {
        systemVolumePanelLauncher?.let { custom ->
            custom(activityContext)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val intent = Intent(Settings.Panel.ACTION_VOLUME).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activityContext.startActivity(intent)
                return
            } catch (_: Throwable) {}
        }
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
        } catch (_: Throwable) {}
    }

    private fun isPhoneStreamMuted(am: AudioManager?): Boolean {
        if (am == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return try {
            am.isStreamMute(AudioManager.STREAM_MUSIC)
        } catch (_: Throwable) {
            false
        }
    }

    private fun resetDualVolumeStateOnDisconnect() {
        _dualVolumeState.update { prev ->
            prev.copy(
                targetMode = CastVolumeTargetMode.AUTO,
                resolvedTarget = ResolvedCastVolumeTarget.TV,
                hudVisible = false,
                activeDeviceName = null
            )
        }
    }

    fun adjustRemoteVolume(delta01: Float) {
        if (_sessionState.value.connectedDevice == null) return
        val dir = if (delta01 >= 0f) 1 else -1
        when (resolveCurrentVolumeTarget()) {
            ResolvedCastVolumeTarget.TV -> adjustTvVolume(delta01)
            ResolvedCastVolumeTarget.PHONE -> adjustPhoneStreamVolume(dir, showSystemUi = !isHostActivityForeground)
            ResolvedCastVolumeTarget.BOTH -> {
                adjustTvVolume(delta01)
                adjustPhoneStreamVolume(dir, showSystemUi = !isHostActivityForeground)
            }
        }
        if (isHostActivityForeground) {
            refreshDualVolumeState(showHud = true, bumpHudEvent = true)
        }
    }

    fun setRemoteVolume(volume01: Float) {
        val clamped = volume01.coerceIn(0f, 1f)
        val device = _sessionState.value.connectedDevice ?: return
        lastRemoteVolumeSyncedAtMs = SystemClock.elapsedRealtime()
        if (clamped > 0.01f) {
            lastPreMuteTvVolume = clamped
        }
        _sessionState.update { it.copy(remoteVolume = clamped) }
        refreshDualVolumeState(overrideTvVolume = clamped)
        onRemoteVolumeChanged?.invoke(clamped)

        when (device.protocol) {
            CastProtocol.GOOGLE_CAST -> {
                try {
                    currentGoogleCastSession()?.setVolume(clamped.toDouble())
                } catch (_: Throwable) {}
            }
            CastProtocol.DLNA_UPNP -> {
                dlnaVolumeJob?.cancel()
                dlnaVolumeJob = scope.launch {
                    dlnaEngine.setVolume(device, clamped)
                }
            }
        }
    }

    internal fun setConnectedSessionForTesting(
        device: CastDevice?,
        remoteVolume: Float = 0.7f
    ) {
        if (device == null) {
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.IDLE,
                    connectedDevice = null
                )
            }
            resetDualVolumeStateOnDisconnect()
        } else {
            val safeVol = remoteVolume.coerceIn(0f, 1f)
            _sessionState.update {
                it.copy(
                    connectionState = CastConnectionState.CONNECTED,
                    connectedDevice = device,
                    remoteVolume = safeVol
                )
            }
            refreshDualVolumeState(overrideTvVolume = safeVol)
        }
    }

    fun disconnect() {
        disconnectInternal(notifyCallback = true)
    }

    private fun handleUnexpectedTvDisconnect(reasonMessage: String) {
        if (!_sessionState.value.isActiveSession) return
        silenceLocalPlaybackIfNeeded()
        disconnectInternal(notifyCallback = true, statusHint = reasonMessage)
    }

    private fun disconnectInternal(notifyCallback: Boolean, statusHint: String? = null) {
        val lastPos = _sessionState.value.remotePositionMs
        val device = _sessionState.value.connectedDevice
        googleCastConnectTimeoutJob?.cancel()
        googleCastConnectTimeoutJob = null
        suspendTimeoutJob?.cancel()
        suspendTimeoutJob = null
        prewarmConnectJob?.cancel()
        prewarmedMediaCache = null
        googleCastRetryCount = 0
        consecutiveUnreachableChecks = 0
        stopProgressPolling()
        castLoadJob?.cancel()
        preQueueJob?.cancel()
        loadStallWatchdogJob?.cancel()
        loadStallWatchdogJob = null
        currentTrackStallRetryCount = 0
        currentTrackStallRetrySongId = null
        prematureFinishRetryCount = 0
        prematureFinishRetrySongId = null
        unregisterSystemVolumeReceiver()
        unregisterAudioPlaybackCallback()
        unregisterMediaRouterDiscovery()
        releaseCastLocks()

        if (device?.protocol == CastProtocol.GOOGLE_CAST) {
            try {
                castContext?.sessionManager?.endCurrentSession(true)
            } catch (_: Throwable) {}
            try {
                mediaRouter?.let { router ->
                    router.selectRoute(router.defaultRoute)
                }
            } catch (_: Throwable) {}
        } else if (device?.protocol == CastProtocol.DLNA_UPNP) {
            scope.launch {
                try { dlnaEngine.stop(device) } catch (_: Throwable) {}
            }
        }

        pendingGoogleCastDevice = null
        pendingGoogleCastSong = null
        currentCastLoadGeneration++
        lastFinishedLoadGeneration = -1L
        maxConfirmedPosForCurrentLoadMs = 0L
        lastAutoAdvancedItemId = null
        expectedLoadSongId = null
        lastSeekTargetPosMs = -1L
        lastDispatchedPlayState = null
        dlnaWasPlayingSinceLoad = false
        googleCastWasPlayingSinceLoad = false
        currentSongUsingHlsVideo = false
        hlsFallbackSongIds.clear()
        registeredCallbackClient = null
        lastPreQueuedNextSongId = null
        lastPreQueuedNextQueueIndex = null
        mediaServer.stop()

        _sessionState.update {
            it.copy(
                connectionState = CastConnectionState.IDLE,
                connectedDevice = null,
                isRemotePlaying = false,
                castingSong = null,
                hasSyncedLyricsOnTv = false,
                statusMessage = statusHint,
                errorMessage = null
            )
        }
        resetDualVolumeStateOnDisconnect()
        onCastConnectionChanged?.invoke(false, null)
        if (notifyCallback) {
            onCastDisconnected?.invoke(lastPos)
        }
    }

    fun clearError() {
        _sessionState.update { it.copy(errorMessage = null) }
    }

    fun launchSystemCastSettings(activityContext: Context) {
        val intents = listOf(
            Intent(Settings.ACTION_CAST_SETTINGS),
            Intent("android.settings.WIFI_DISPLAY_SETTINGS"),
            Intent("com.android.settings.panel.action.MEDIA_OUTPUT").apply {
                putExtra("com.android.settings.panel.extra.PACKAGE_NAME", activityContext.packageName)
            },
            Intent(Settings.ACTION_WIFI_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activityContext.startActivity(intent)
                return
            } catch (_: Throwable) {}
        }
    }

    fun launchWifiSettings(activityContext: Context) {
        try {
            val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
        } catch (_: Throwable) {}
    }

    fun launchBluetoothSettings(activityContext: Context) {
        try {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
        } catch (_: Throwable) {}
    }

    private fun acquireCastLocks() {
        try {
            if (castWakeLock == null) {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                castWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OffGridMusic:CastStreamWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (castWakeLock?.isHeld == false) {
                // 4-hour safety cap; always released immediately on disconnect
                castWakeLock?.acquire(4L * 3_600_000L)
            }
        } catch (_: Throwable) {}

        try {
            if (castWifiLock == null) {
                val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                castWifiLock = wm?.createWifiLock(mode, "OffGridMusic:CastWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (castWifiLock?.isHeld == false) {
                castWifiLock?.acquire()
            }
        } catch (_: Throwable) {}
    }

    private fun releaseCastLocks() {
        try {
            if (castWakeLock?.isHeld == true) {
                castWakeLock?.release()
            }
        } catch (_: Throwable) {}
        try {
            if (castWifiLock?.isHeld == true) {
                castWifiLock?.release()
            }
        } catch (_: Throwable) {}
    }

    private suspend fun isTvReachableOnLan(session: CastSession): Boolean {
        val castDev = session.castDevice ?: return true
        val hostAddress = try {
            @Suppress("DEPRECATION")
            castDev.inetAddress?.hostAddress
        } catch (_: Throwable) {
            null
        } ?: return true
        val port = try {
            castDev.servicePort.takeIf { it > 0 } ?: 8009
        } catch (_: Throwable) {
            8009
        }
        return withContext(Dispatchers.IO) {
            try {
                java.net.Socket().use { sock ->
                    sock.connect(java.net.InetSocketAddress(hostAddress, port), 2_500)
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun startProgressPolling() {
        progressPollJob?.cancel()
        lastKeepAliveAtMs = SystemClock.elapsedRealtime()
        lastTvActivityAtMs = lastKeepAliveAtMs
        consecutiveUnreachableChecks = 0
        progressPollJob = scope.launch {
            while (isActive) {
                val state = _sessionState.value
                val device = state.connectedDevice ?: break
                if (state.connectionState != CastConnectionState.CONNECTED) break
                delay(if (device.protocol == CastProtocol.GOOGLE_CAST) 1000L else 1500L)

                when (device.protocol) {
                    CastProtocol.GOOGLE_CAST -> {
                        try {
                            val session = currentGoogleCastSession()
                            val client = session?.remoteMediaClient
                            if (session == null || !session.isConnected || client == null) {
                                if (_sessionState.value.connectionState != CastConnectionState.CONNECTED) {
                                    break
                                }
                                consecutiveUnreachableChecks++
                                if (shouldTerminateForUnreachableChecks(consecutiveUnreachableChecks)) {
                                    handleUnexpectedTvDisconnect("TV turned off or disconnected")
                                    break
                                }
                                continue
                            }

                            ensureRemoteMediaCallbackRegistered(session)
                            processGoogleCastStatus(session, client)

                            val nowMs = SystemClock.elapsedRealtime()
                            val sinceLastHealth = nowMs - lastKeepAliveAtMs
                            val sinceLastActivity = nowMs - lastTvActivityAtMs
                            // Skip redundant requestStatus probes if TV pulled media/status within the last 5s
                            val needsHealthProbe = sinceLastHealth >= LIVENESS_PROBE_INTERVAL_MS &&
                                sinceLastActivity >= 5_000L

                            if (needsHealthProbe) {
                                lastKeepAliveAtMs = nowMs
                                val res = try {
                                    awaitCastPendingResult(client.requestStatus(), timeoutMs = LIVENESS_PROBE_TIMEOUT_MS)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (res != null && res.status.isSuccess) {
                                    consecutiveUnreachableChecks = 0
                                    lastTvActivityAtMs = SystemClock.elapsedRealtime()
                                } else {
                                    consecutiveUnreachableChecks++
                                    val lanAlive = isTvReachableOnLan(session)
                                    val sustainedDead = (!lanAlive && consecutiveUnreachableChecks >= 2) ||
                                        shouldTerminateForUnreachableChecks(consecutiveUnreachableChecks)
                                    if (sustainedDead) {
                                        handleUnexpectedTvDisconnect("TV turned off or disconnected")
                                        break
                                    }
                                }
                            } else if (sinceLastActivity < 5_000L) {
                                consecutiveUnreachableChecks = 0
                            }
                        } catch (_: Throwable) {
                            consecutiveUnreachableChecks++
                            if (shouldTerminateForUnreachableChecks(consecutiveUnreachableChecks)) {
                                handleUnexpectedTvDisconnect("TV turned off or disconnected")
                                break
                            }
                        }
                    }
                    CastProtocol.DLNA_UPNP -> {
                        val status = dlnaEngine.queryPlaybackStatus(device)
                        if (status != null) {
                            consecutiveUnreachableChecks = 0
                            val playing = status.transportState == "PLAYING" || status.transportState == "TRANSITIONING"
                            if (status.transportState == "PLAYING") {
                                dlnaWasPlayingSinceLoad = true
                            }
                            val effectiveDur = status.durationMs.takeIf { it > 0L }
                                ?: state.castingSong?.durationMs
                                ?: state.remoteDurationMs
                            val effectivePos = if (status.positionMs > 0L) status.positionMs else state.remotePositionMs
                            _sessionState.update {
                                it.copy(
                                    isRemotePlaying = playing,
                                    remotePositionMs = effectivePos,
                                    remoteDurationMs = effectiveDur
                                )
                            }
                            onRemotePlaybackTick?.invoke(effectivePos, playing)

                            val songId = state.castingSong?.id
                            val reachedEnd = dlnaWasPlayingSinceLoad &&
                                status.transportState == "STOPPED" &&
                                songId != null &&
                                lastFinishedLoadGeneration != currentCastLoadGeneration
                            if (reachedEnd) {
                                lastFinishedLoadGeneration = currentCastLoadGeneration
                                dlnaWasPlayingSinceLoad = false
                                onRemoteTrackFinished?.invoke()
                            }
                        } else {
                            consecutiveUnreachableChecks++
                            if (consecutiveUnreachableChecks >= 6) {
                                handleUnexpectedTvDisconnect("TV turned off or disconnected")
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    private fun stopProgressPolling() {
        progressPollJob?.cancel()
        progressPollJob = null
    }

    private fun registerSystemVolumeReceiver() {
        if (isSystemVolumeReceiverRegistered) return
        try {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            ContextCompat.registerReceiver(
                appContext,
                systemVolumeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isSystemVolumeReceiverRegistered = true
        } catch (_: Throwable) {}
    }

    private fun unregisterSystemVolumeReceiver() {
        if (!isSystemVolumeReceiverRegistered) return
        try {
            appContext.unregisterReceiver(systemVolumeReceiver)
        } catch (_: Throwable) {}
        isSystemVolumeReceiverRegistered = false
    }

    private fun registerAudioPlaybackCallback() {
        if (isAudioPlaybackCallbackRegistered) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val cb = audioPlaybackCallback ?: return
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.registerAudioPlaybackCallback(cb, mainHandler)
            isAudioPlaybackCallbackRegistered = true
        } catch (_: Throwable) {}
    }

    private fun unregisterAudioPlaybackCallback() {
        if (!isAudioPlaybackCallbackRegistered) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val cb = audioPlaybackCallback ?: return
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.unregisterAudioPlaybackCallback(cb)
        } catch (_: Throwable) {
        } finally {
            isAudioPlaybackCallbackRegistered = false
        }
    }

    private fun ensureCastSdkInitialized() {
        if (isCastContextInitialized) return
        isCastContextInitialized = true
        try {
            mediaRouter = MediaRouter.getInstance(appContext)
            routeSelector = MediaRouteSelector.Builder()
                .addControlCategory(
                    CastMediaControlIntent.categoryForCast(
                        CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                    )
                )
                .build()
        } catch (_: Throwable) {}

        try {
            CastContext.getSharedInstance(appContext, castExecutor)
                .addOnSuccessListener { ctx ->
                    castContext = ctx
                    try {
                        ctx.sessionManager.addSessionManagerListener(castSessionListener, CastSession::class.java)
                        val active = ctx.sessionManager.currentCastSession
                        if (active != null && active.isConnected) {
                            silenceLocalPlaybackIfNeeded()
                            acquireCastLocks()
                            registerSystemVolumeReceiver()
                            registerAudioPlaybackCallback()
                            ensureRemoteMediaCallbackRegistered(active)
                            val dev = buildDeviceFromCastSession(active)
                            _sessionState.update {
                                it.copy(
                                    connectionState = CastConnectionState.CONNECTED,
                                    connectedDevice = dev,
                                    statusMessage = "Connected to ${dev.name}"
                                )
                            }
                            refreshDualVolumeState()
                            onCastConnectionChanged?.invoke(true, dev.name)
                            startProgressPolling()
                        }
                    } catch (_: Throwable) {}
                    if (!castContextDeferred.isCompleted) {
                        castContextDeferred.complete(ctx)
                    }
                }
                .addOnFailureListener {
                    if (!castContextDeferred.isCompleted) {
                        castContextDeferred.complete(null)
                    }
                }
        } catch (_: Throwable) {
            if (!castContextDeferred.isCompleted) {
                castContextDeferred.complete(null)
            }
        }
    }

    private fun registerMediaRouterDiscovery() {
        val router = mediaRouter ?: return
        val selector = routeSelector ?: return
        if (!isMediaRouterCallbackRegistered) {
            try {
                router.addCallback(
                    selector,
                    mediaRouterCallback,
                    MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
                )
                isMediaRouterCallbackRegistered = true
            } catch (_: Throwable) {}
        }
        refreshGoogleCastRoutes(router)
    }

    private fun unregisterMediaRouterDiscovery() {
        if (!isMediaRouterCallbackRegistered) return
        try {
            mediaRouter?.removeCallback(mediaRouterCallback)
        } catch (_: Throwable) {}
        isMediaRouterCallbackRegistered = false
    }

    private fun refreshGoogleCastRoutes(router: MediaRouter) {
        val selector = routeSelector ?: return
        googleCastDevices.clear()
        try {
            for (route in router.routes) {
                if (!route.isDefault && route.isEnabled && route.matchesSelector(selector)) {
                    val lower = "${route.name} ${route.description.orEmpty()}".lowercase(Locale.US)
                    @Suppress("DEPRECATION")
                    val isSpeakerRoute = route.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER
                    val kind = when {
                        isSpeakerRoute ||
                            lower.contains("speaker") || lower.contains("nest audio") || lower.contains("mini") || lower.contains("home") -> CastDeviceKind.SPEAKER
                        lower.contains("hub") || lower.contains("display") -> CastDeviceKind.DISPLAY
                        else -> CastDeviceKind.TV
                    }
                    val device = CastDevice(
                        id = "gcast_${route.id}",
                        name = route.name.ifBlank { "Google Cast Device" },
                        subtitle = route.description?.takeIf { it.isNotBlank() } ?: "Chromecast / Google TV",
                        protocol = CastProtocol.GOOGLE_CAST,
                        kind = kind,
                        mediaRouteId = route.id
                    )
                    googleCastDevices[device.id] = device
                }
            }
        } catch (_: Throwable) {}
        publishCombinedDevices()
    }

    private fun publishCombinedDevices() {
        val combined = buildList {
            addAll(googleCastDevices.values)
            val castNames = googleCastDevices.values.map { it.name.trim().lowercase(Locale.US) }.toSet()
            for (dlna in dlnaDevices.values) {
                if (dlna.name.trim().lowercase(Locale.US) !in castNames) {
                    add(dlna)
                }
            }
        }
        _sessionState.update { it.copy(discoveredDevices = combined) }
    }

    private fun currentGoogleCastSession(): CastSession? {
        return try {
            castContext?.sessionManager?.currentCastSession
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildDeviceFromCastSession(session: CastSession): CastDevice {
        val castDev = session.castDevice
        val name = castDev?.friendlyName?.takeIf { it.isNotBlank() } ?: "Google Cast TV"
        val model = castDev?.modelName?.takeIf { it.isNotBlank() } ?: "Chromecast / Google TV"
        val routeId = mediaRouter?.selectedRoute?.id
        return CastDevice(
            id = "gcast_${routeId ?: castDev?.deviceId ?: name.hashCode()}",
            name = name,
            subtitle = model,
            protocol = CastProtocol.GOOGLE_CAST,
            kind = CastDeviceKind.TV,
            mediaRouteId = routeId
        )
    }

    fun release() {
        connectAttemptJob?.cancel()
        googleCastConnectTimeoutJob?.cancel()
        suspendTimeoutJob?.cancel()
        prewarmConnectJob?.cancel()
        prewarmedMediaCache = null
        stopDiscovery()
        stopProgressPolling()
        castLoadJob?.cancel()
        preQueueJob?.cancel()
        loadStallWatchdogJob?.cancel()
        loadStallWatchdogJob = null
        dlnaVolumeJob?.cancel()
        unregisterSystemVolumeReceiver()
        unregisterAudioPlaybackCallback()
        unregisterMediaRouterDiscovery()
        releaseCastLocks()
        try {
            castContext?.sessionManager?.removeSessionManagerListener(castSessionListener, CastSession::class.java)
        } catch (_: Throwable) {}
        mediaServer.stop()
        try {
            castExecutor.shutdownNow()
        } catch (_: Throwable) {}
        scope.cancel()
    }

    internal enum class TrackFinishDecision {
        IGNORE,
        ADVANCE_TO_NEXT,
        RECOVER_ERROR_FALLBACK,
        RECOVER_PREMATURE_FINISH
    }

    companion object {
        const val LYRICS_TRACK_ID = 1L
        internal const val GOOGLE_CAST_MAX_RETRIES = 4
        internal const val GOOGLE_CAST_INITIAL_TIMEOUT_MS = 12_000L
        internal const val GOOGLE_CAST_RETRY_TIMEOUT_MS = 14_000L
        internal const val SESSION_SUSPEND_GRACE_MS = 20_000L
        internal const val LIVENESS_PROBE_INTERVAL_MS = 6_000L
        internal const val LIVENESS_PROBE_TIMEOUT_MS = 4_500L
        internal const val LIVENESS_MAX_CONSECUTIVE_FAILURES = 4

        internal fun googleCastRetryDelayMs(retryAttempt: Int): Long = when (retryAttempt) {
            1 -> 450L
            2 -> 750L
            3 -> 1_000L
            else -> 1_300L
        }

        internal fun shouldTerminateForUnreachableChecks(
            consecutiveFailures: Int,
            maxFailures: Int = LIVENESS_MAX_CONSECUTIVE_FAILURES
        ): Boolean = consecutiveFailures >= maxFailures

        /**
         * Resolves authoritative track duration so a short/partial HLS `client.streamDuration`
         * reported by Chromecast Shaka Player during initial buffering can NEVER shrink a full
         * track into the short-track finish window and skip it after 5-12 seconds.
         */
        internal fun resolveAuthoritativeDurationMs(
            songDurationMs: Long,
            clientDurationMs: Long,
            fallbackDurationMs: Long
        ): Long {
            val safeSong = songDurationMs.takeIf { it > 0L } ?: 0L
            val safeClient = clientDurationMs.takeIf { it > 0L } ?: 0L
            return when {
                safeSong > 0L && safeClient > 0L -> maxOf(safeSong, safeClient)
                safeSong > 0L -> safeSong
                safeClient > 0L -> safeClient
                else -> fallbackDurationMs.coerceAtLeast(0L)
            }
        }

        /**
         * Pure decision logic for Chromecast `PLAYER_STATE_IDLE` transitions.
         * Guarantees:
         * 1. Stale outgoing track statuses (mismatched songId, stale loadGen, or inside load grace window)
         *    NEVER skip the newly queued track.
         * 2. Premature `IDLE_REASON_FINISHED` (e.g. at 0:00 or 5-12s into a full song, or before
         *    actual playback was confirmed) triggers in-place recovery/retry instead of skipping!
         * 3. Genuine natural track endings near EOF deterministically advance to the latest queue next track.
         */
        internal fun evaluateTrackFinishDecision(
            activeSongId: Long,
            remoteSongId: Long?,
            idleReason: Int,
            inLoadGraceWindow: Boolean,
            isStaleMediaSession: Boolean,
            wasPlayingSinceLoad: Boolean,
            confirmedPosMs: Long,
            durationMs: Long,
            usingHlsVideo: Boolean,
            alreadyFellBackFromHls: Boolean
        ): TrackFinishDecision {
            if (isStaleMediaSession) return TrackFinishDecision.IGNORE
            if (remoteSongId != null && remoteSongId != activeSongId) return TrackFinishDecision.IGNORE

            val isShortTrack = durationMs in 1L..15_000L
            val nearEndThresholdMs = when {
                durationMs <= 0L -> Long.MAX_VALUE
                isShortTrack -> (durationMs - 3_500L).coerceAtLeast(0L)
                else -> (durationMs - 12_000L).coerceAtLeast((durationMs * 75L) / 100L)
            }
            val reachedNearEnd = when {
                durationMs <= 0L -> false
                !wasPlayingSinceLoad -> false
                isShortTrack -> confirmedPosMs >= nearEndThresholdMs || durationMs <= 8_000L
                else -> confirmedPosMs >= nearEndThresholdMs
            }

            if (idleReason == MediaStatus.IDLE_REASON_ERROR &&
                usingHlsVideo &&
                !alreadyFellBackFromHls &&
                !reachedNearEnd
            ) {
                return TrackFinishDecision.RECOVER_ERROR_FALLBACK
            }

            if (inLoadGraceWindow) return TrackFinishDecision.IGNORE

            if (idleReason == MediaStatus.IDLE_REASON_CANCELED ||
                idleReason == MediaStatus.IDLE_REASON_INTERRUPTED
            ) {
                return TrackFinishDecision.IGNORE
            }

            if (idleReason == MediaStatus.IDLE_REASON_FINISHED) {
                return if (reachedNearEnd) {
                    TrackFinishDecision.ADVANCE_TO_NEXT
                } else {
                    TrackFinishDecision.RECOVER_PREMATURE_FINISH
                }
            }

            if (wasPlayingSinceLoad && reachedNearEnd) {
                return TrackFinishDecision.ADVANCE_TO_NEXT
            }

            return TrackFinishDecision.IGNORE
        }

        @Volatile
        var activeInstance: CastManager? = null
            private set

        fun getInstance(context: Context): CastManager {
            val appCtx = context.applicationContext
            val current = activeInstance
            if (current != null && current.appContext === appCtx) {
                return current
            }
            return synchronized(this) {
                val locked = activeInstance
                if (locked != null && locked.appContext === appCtx) {
                    locked
                } else {
                    try {
                        locked?.release()
                    } catch (_: Throwable) {}
                    CastManager(appCtx).also {
                        activeInstance = it
                    }
                }
            }
        }

        internal fun resetInstanceForTesting() {
            synchronized(this) {
                try {
                    activeInstance?.release()
                } catch (_: Throwable) {}
                activeInstance = null
            }
        }
    }
}
