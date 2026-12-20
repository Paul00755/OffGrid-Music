package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import com.example.ExternalAudioPlayerActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ExternalAudioUiState(
    val uriString: String? = null,
    val title: String = "External Audio",
    val subtitle: String = "Audio Preview",
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val artworkBitmap: Bitmap? = null,
    val errorMessage: String? = null
)

/**
 * Isolated background playback service dedicated strictly to external audio files opened via
 * Android Files / system chooser. Never touches [PlaybackManager], the main app queue,
 * library database, or [MusicPlaybackService].
 */
class ExternalAudioPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private var mediaSession: MediaSession? = null
    private var positionJob: Job? = null
    private var metadataJob: Job? = null
    @Volatile
    private var isShuttingDown: Boolean = false
    private var lastNotifiedSecond: Long = -1L
    private var lastNotifiedDurationSec: Long = -1L

    private val audioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var externalAudioFocusRequest: AudioFocusRequest? = null
    @Volatile
    private var hasTransientAudioFocus: Boolean = false
    @Volatile
    private var resumeExternalAfterTransientLoss: Boolean = false

    private val externalFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            val exo = player ?: return@post
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    val wasPlaying = exo.isPlaying || exo.playWhenReady
                    resumeExternalAfterTransientLoss = wasPlaying
                    if (wasPlaying) {
                        exo.pause()
                        updateStateFromPlayer()
                        updateForegroundNotification()
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasTransientAudioFocus = true
                    if (resumeExternalAfterTransientLoss && exo.playbackState != Player.STATE_ENDED) {
                        resumeExternalAfterTransientLoss = false
                        exo.play()
                        updateStateFromPlayer()
                        updateForegroundNotification()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    resumeExternalAfterTransientLoss = false
                    hasTransientAudioFocus = false
                    exo.pause()
                    updateStateFromPlayer()
                    updateForegroundNotification()
                }
            }
        }
    }

    private fun requestTransientAudioFocus(): Boolean {
        val mgr = audioManager ?: return true
        if (hasTransientAudioFocus) return true
        return try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (externalAudioFocusRequest == null) {
                    val attrs = android.media.AudioAttributes.Builder()
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .build()
                    externalAudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(externalFocusListener, mainHandler)
                        .build()
                }
                mgr.requestAudioFocus(externalAudioFocusRequest!!)
            } else {
                @Suppress("DEPRECATION")
                mgr.requestAudioFocus(
                    externalFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
            hasTransientAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            hasTransientAudioFocus
        } catch (_: Throwable) {
            hasTransientAudioFocus = false
            false
        }
    }

    private fun abandonTransientAudioFocus() {
        resumeExternalAfterTransientLoss = false
        if (!hasTransientAudioFocus) return
        val mgr = audioManager
        try {
            if (mgr != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    externalAudioFocusRequest?.let { mgr.abandonAudioFocusRequest(it) }
                } else {
                    @Suppress("DEPRECATION")
                    mgr.abandonAudioFocus(externalFocusListener)
                }
            }
        } catch (_: Throwable) {
        } finally {
            hasTransientAudioFocus = false
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // Manage transient audio focus explicitly instead of ExoPlayer's permanent AUDIOFOCUS_GAIN,
        // so OffGrid Music (or other background music) pauses during external playback and resumes
        // automatically the moment this audio file finishes, pauses, errors, or closes.
        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, false)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isShuttingDown) return
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    handlePlaybackStateChanged(Player.STATE_ENDED)
                    return
                }
                updateStateFromPlayer()
                if (!isPlaying &&
                    !exoPlayer.playWhenReady &&
                    exoPlayer.playbackState == Player.STATE_READY &&
                    !resumeExternalAfterTransientLoss
                ) {
                    abandonTransientAudioFocus()
                }
                updateForegroundNotification()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                handlePlaybackStateChanged(playbackState)
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (isShuttingDown) return
                abandonTransientAudioFocus()
                _uiState.value = _uiState.value.copy(
                    isPlaying = false,
                    errorMessage = error.localizedMessage ?: "Unable to play this audio file"
                )
                updateForegroundNotification()
            }
        }
        playerListener = listener
        exoPlayer.addListener(listener)

        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setId(MEDIA_SESSION_ID)
            .build()

        startPositionPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_URI -> {
                val uriStr = intent.getStringExtra(EXTRA_URI_STRING)
                    ?: intent.data?.toString()
                if (!uriStr.isNullOrBlank()) {
                    loadAndPlayUri(uriStr)
                }
            }
            ACTION_TOGGLE_PLAY_PAUSE -> {
                val exo = player
                if (exo == null || isShuttingDown || exo.mediaItemCount == 0 || exo.playbackState == Player.STATE_ENDED) {
                    stopAndShutdown()
                    return START_NOT_STICKY
                }
                if (exo.isPlaying) {
                    exo.pause()
                    abandonTransientAudioFocus()
                } else {
                    requestTransientAudioFocus()
                    exo.play()
                }
                updateStateFromPlayer()
                updateForegroundNotification()
            }
            ACTION_SEEK_TO -> {
                val targetMs = intent.getLongExtra(EXTRA_SEEK_POSITION_MS, 0L).coerceAtLeast(0L)
                player?.let { exo ->
                    val clamped = if (exo.duration > 0L) targetMs.coerceIn(0L, exo.duration) else targetMs
                    exo.seekTo(clamped)
                    _uiState.value = _uiState.value.copy(currentPositionMs = clamped)
                    updateForegroundNotification()
                }
            }
            ACTION_SEEK_BY -> {
                val deltaMs = intent.getLongExtra(EXTRA_SEEK_DELTA_MS, 0L)
                player?.let { exo ->
                    val dur = exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                    val target = (exo.currentPosition + deltaMs).coerceIn(0L, dur)
                    exo.seekTo(target)
                    _uiState.value = _uiState.value.copy(currentPositionMs = target)
                    updateForegroundNotification()
                }
            }
            ACTION_STOP -> {
                stopAndShutdown()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun loadAndPlayUri(uriStr: String) {
        val exo = player ?: return
        val parsedUri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return

        isShuttingDown = false
        lastNotifiedSecond = -1L
        lastNotifiedDurationSec = -1L
        playerListener?.let { listener ->
            exo.removeListener(listener)
            exo.addListener(listener)
        }
        if (mediaSession == null) {
            mediaSession = MediaSession.Builder(this, exo)
                .setId(MEDIA_SESSION_ID)
                .build()
        }
        if (positionJob?.isActive != true) {
            startPositionPolling()
        }

        val fallbackName = resolveFileDisplayName(this, parsedUri)
        _uiState.value = ExternalAudioUiState(
            uriString = uriStr,
            title = fallbackName,
            subtitle = "External Audio",
            isPlaying = true,
            isPrepared = false,
            currentPositionMs = 0L,
            durationMs = 0L,
            artworkBitmap = null,
            errorMessage = null
        )

        val mediaItem = MediaItem.Builder()
            .setUri(parsedUri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(fallbackName)
                    .setArtist("External Audio")
                    .build()
            )
            .build()

        requestTransientAudioFocus()
        exo.setMediaItem(mediaItem)
        exo.prepare()
        exo.play()
        promoteForegroundNotification()

        metadataJob?.cancel()
        metadataJob = serviceScope.launch {
            val extracted = extractExternalMetadata(this@ExternalAudioPlaybackService, parsedUri, fallbackName)
            if (isShuttingDown || !isActive) return@launch
            _uiState.value = _uiState.value.copy(
                title = extracted.title,
                subtitle = extracted.subtitle,
                durationMs = extracted.durationMs.takeIf { it > 0L } ?: _uiState.value.durationMs,
                artworkBitmap = extracted.artwork
            )
            updateForegroundNotification()
        }
    }

    private fun startPositionPolling() {
        positionJob?.cancel()
        positionJob = serviceScope.launch {
            while (isActive && !isShuttingDown) {
                val exo = player
                if (exo != null) {
                    if (exo.playbackState == Player.STATE_ENDED) {
                        handlePlaybackStateChanged(Player.STATE_ENDED)
                        break
                    }
                    if (exo.isPlaying || exo.playbackState == Player.STATE_READY) {
                        val pos = exo.currentPosition.coerceAtLeast(0L)
                        val dur = exo.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
                        if (_uiState.value.currentPositionMs != pos || _uiState.value.durationMs != dur) {
                            _uiState.value = _uiState.value.copy(
                                currentPositionMs = pos,
                                durationMs = dur,
                                isPlaying = exo.isPlaying,
                                isPrepared = true
                            )
                        }
                        val posSec = pos / 1000L
                        val durSec = dur.coerceAtLeast(0L) / 1000L
                        if ((exo.isPlaying && posSec != lastNotifiedSecond) ||
                            lastNotifiedSecond < 0L ||
                            durSec != lastNotifiedDurationSec
                        ) {
                            updateForegroundNotification()
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    private fun updateStateFromPlayer() {
        val exo = player ?: return
        val dur = exo.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
        _uiState.value = _uiState.value.copy(
            isPlaying = exo.isPlaying,
            isPrepared = exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING,
            currentPositionMs = exo.currentPosition.coerceAtLeast(0L),
            durationMs = dur
        )
    }

    private fun promoteForegroundNotification() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateForegroundNotification() {
        if (isShuttingDown) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val state = _uiState.value
        val timeLabel = formatExternalAudioTimeLabel(state.currentPositionMs, state.durationMs)
        lastNotifiedSecond = state.currentPositionMs.coerceAtLeast(0L) / 1000L
        lastNotifiedDurationSec = state.durationMs.coerceAtLeast(0L) / 1000L

        val openOverlayIntent = Intent(this, ExternalAudioPlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            state.uriString?.let { putExtra(EXTRA_URI_STRING, it) }
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            2001,
            openOverlayIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIntent = Intent(this, ExternalAudioPlaybackService::class.java).apply {
            action = ACTION_TOGGLE_PLAY_PAUSE
        }
        val playPausePendingIntent = PendingIntent.getService(
            this,
            2002,
            playPauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ExternalAudioPlaybackService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            2003,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.title)
            .setContentText(state.subtitle)
            .setSubText(timeLabel)
            .setLargeIcon(state.artworkBitmap)
            .setContentIntent(contentPendingIntent)
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(
                if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.isPlaying) "Pause" else "Play",
                playPausePendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                stopPendingIntent
            )
            .build()
    }

    internal fun handlePlaybackStateChanged(playbackState: Int) {
        if (isShuttingDown) return
        if (playbackState == Player.STATE_ENDED) {
            stopAndShutdown()
            return
        }
        updateStateFromPlayer()
        updateForegroundNotification()
    }

    private fun stopAndShutdown() {
        if (isShuttingDown) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            runCatching {
                (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
            }
            stopSelf()
            return
        }
        isShuttingDown = true
        lastNotifiedSecond = -1L
        lastNotifiedDurationSec = -1L
        metadataJob?.cancel()
        metadataJob = null
        positionJob?.cancel()
        positionJob = null
        // Detach listener before stop()/clearMediaItems() so ExoPlayer's STATE_IDLE / isPlaying=false
        // callbacks cannot race in and re-post a zombie notification with a dead Play button.
        val exo = player
        playerListener?.let { listener -> exo?.removeListener(listener) }
        exo?.playWhenReady = false
        exo?.stop()
        exo?.clearMediaItems()
        mediaSession?.release()
        mediaSession = null
        abandonTransientAudioFocus()
        _uiState.value = ExternalAudioUiState()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {}
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (player?.isPlaying != true) {
            stopAndShutdown()
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "External Audio Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Background playback controls for audio opened from external file managers"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        isShuttingDown = true
        lastNotifiedSecond = -1L
        lastNotifiedDurationSec = -1L
        positionJob?.cancel()
        metadataJob?.cancel()
        abandonTransientAudioFocus()
        playerListener?.let { listener -> player?.removeListener(listener) }
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        _uiState.value = ExternalAudioUiState()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private data class ExtractedExternalMeta(
        val title: String,
        val subtitle: String,
        val durationMs: Long,
        val artwork: Bitmap?
    )

    companion object {
        const val CHANNEL_ID = "offgrid_external_audio_channel"
        const val NOTIFICATION_ID = 49210
        private const val MEDIA_SESSION_ID = "offgrid_external_audio_session"

        const val ACTION_PLAY_URI = "com.example.externalaudio.PLAY_URI"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.example.externalaudio.TOGGLE_PLAY_PAUSE"
        const val ACTION_SEEK_TO = "com.example.externalaudio.SEEK_TO"
        const val ACTION_SEEK_BY = "com.example.externalaudio.SEEK_BY"
        const val ACTION_STOP = "com.example.externalaudio.STOP"

        const val EXTRA_URI_STRING = "extra_uri_string"
        const val EXTRA_SEEK_POSITION_MS = "extra_seek_position_ms"
        const val EXTRA_SEEK_DELTA_MS = "extra_seek_delta_ms"

        private val _uiState = MutableStateFlow(ExternalAudioUiState())
        val uiState: StateFlow<ExternalAudioUiState> = _uiState.asStateFlow()

        fun startPlayUri(context: Context, uri: Uri) {
            val intent = Intent(context, ExternalAudioPlaybackService::class.java).apply {
                action = ACTION_PLAY_URI
                putExtra(EXTRA_URI_STRING, uri.toString())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun togglePlayPause(context: Context) {
            context.startService(
                Intent(context, ExternalAudioPlaybackService::class.java).apply {
                    action = ACTION_TOGGLE_PLAY_PAUSE
                }
            )
        }

        fun seekTo(context: Context, positionMs: Long) {
            context.startService(
                Intent(context, ExternalAudioPlaybackService::class.java).apply {
                    action = ACTION_SEEK_TO
                    putExtra(EXTRA_SEEK_POSITION_MS, positionMs)
                }
            )
        }

        fun seekBy(context: Context, deltaMs: Long) {
            context.startService(
                Intent(context, ExternalAudioPlaybackService::class.java).apply {
                    action = ACTION_SEEK_BY
                    putExtra(EXTRA_SEEK_DELTA_MS, deltaMs)
                }
            )
        }

        fun stopPlayback(context: Context) {
            context.startService(
                Intent(context, ExternalAudioPlaybackService::class.java).apply {
                    action = ACTION_STOP
                }
            )
        }

        internal fun formatExternalAudioTimeLabel(posMs: Long, durMs: Long): String {
            val safePosSec = posMs.coerceAtLeast(0L) / 1000L
            val posStr = formatSecondsClock(safePosSec)
            return if (durMs > 0L) {
                val safeDurSec = (durMs / 1000L).coerceAtLeast(safePosSec)
                "$posStr / ${formatSecondsClock(safeDurSec)}"
            } else {
                posStr
            }
        }

        private fun formatSecondsClock(totalSeconds: Long): String {
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
            }
        }

        internal fun resolveFileDisplayName(context: Context, uri: Uri): String {
            try {
                if (uri.scheme == "content") {
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val name = cursor.getString(0)
                            if (!name.isNullOrBlank()) {
                                return name.substringBeforeLast('.').ifBlank { name }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            val segment = uri.lastPathSegment?.substringAfterLast('/') ?: "External Audio"
            return segment.substringBeforeLast('.').ifBlank { segment }
        }

        private suspend fun extractExternalMetadata(
            context: Context,
            uri: Uri,
            fallbackName: String
        ): ExtractedExternalMeta = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()?.takeIf { it.isNotBlank() } ?: fallbackName
                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()?.takeIf { it.isNotBlank() }
                val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.trim()?.takeIf { it.isNotBlank() }
                val subtitle = listOfNotNull(artist, album).joinToString(" · ")
                    .ifBlank { "External Audio" }
                val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val artBytes = retriever.embeddedPicture
                val bmp = if (artBytes != null && artBytes.isNotEmpty()) {
                    BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size)
                } else null
                ExtractedExternalMeta(
                    title = title,
                    subtitle = subtitle,
                    durationMs = dur,
                    artwork = bmp
                )
            } catch (_: Exception) {
                ExtractedExternalMeta(
                    title = fallbackName,
                    subtitle = "External Audio",
                    durationMs = 0L,
                    artwork = null
                )
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {}
            }
        }
    }
}
