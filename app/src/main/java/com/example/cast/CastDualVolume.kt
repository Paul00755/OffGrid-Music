package com.example.cast

import android.media.AudioAttributes
import android.media.AudioPlaybackConfiguration
import android.os.Build
import kotlin.math.roundToInt

/**
 * User-selectable routing mode for hardware volume buttons while casting to TV.
 */
enum class CastVolumeTargetMode(val label: String) {
    AUTO("Auto"),
    TV("TV"),
    PHONE("Phone"),
    BOTH("Both")
}

/**
 * Effective target that hardware volume buttons act on right now.
 */
enum class ResolvedCastVolumeTarget(val label: String) {
    TV("TV"),
    PHONE("Phone"),
    BOTH("TV + Phone")
}

/**
 * Live dual-volume snapshot exposed by [CastManager] so UI surfaces and hardware key
 * handlers always stay synchronized across TV Cast volume and phone STREAM_MUSIC volume.
 */
data class CastDualVolumeState(
    val targetMode: CastVolumeTargetMode = CastVolumeTargetMode.AUTO,
    val resolvedTarget: ResolvedCastVolumeTarget = ResolvedCastVolumeTarget.TV,
    val tvVolume: Float = 0.7f,
    val isTvMuted: Boolean = false,
    val phoneVolume: Float = 0.5f,
    val phoneVolumeStep: Int = 7,
    val phoneMaxVolumeStep: Int = 15,
    val isPhoneMuted: Boolean = false,
    val isExternalPhoneAudioActive: Boolean = false,
    val hudVisible: Boolean = false,
    val hudEventId: Long = 0L,
    val activeDeviceName: String? = null
)

/**
 * Pure decision and math helpers for dual Cast TV + phone STREAM_MUSIC volume control.
 */
object CastDualVolumeMath {

    const val PLAYER_STATE_STARTED = 2
    const val LOCAL_SILENCE_GRACE_MS = 1_200L

    fun resolveTarget(
        mode: CastVolumeTargetMode,
        isExternalPhoneAudioActive: Boolean
    ): ResolvedCastVolumeTarget = when (mode) {
        CastVolumeTargetMode.TV -> ResolvedCastVolumeTarget.TV
        CastVolumeTargetMode.PHONE -> ResolvedCastVolumeTarget.PHONE
        CastVolumeTargetMode.BOTH -> ResolvedCastVolumeTarget.BOTH
        CastVolumeTargetMode.AUTO -> if (isExternalPhoneAudioActive) {
            ResolvedCastVolumeTarget.PHONE
        } else {
            ResolvedCastVolumeTarget.TV
        }
    }

    /**
     * Preserves the 20-step (5%) Chromecast / DLNA volume quantization cleanly so
     * single taps and hold-repeats never stall on fractional intermediate values.
     */
    fun stepRemoteVolume(currentVolume01: Float, delta01: Float): Float {
        val current = currentVolume01.coerceIn(0f, 1f)
        return ((current + delta01) * 20f).roundToInt().coerceIn(0, 20) / 20f
    }

    fun phoneFractionFromStep(step: Int, maxStep: Int): Float {
        val safeMax = maxStep.coerceAtLeast(1)
        return (step.coerceIn(0, safeMax).toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)
    }

    fun phoneStepFromFraction(fraction: Float, maxStep: Int): Int {
        val safeMax = maxStep.coerceAtLeast(1)
        return (fraction.coerceIn(0f, 1f) * safeMax).roundToInt().coerceIn(0, safeMax)
    }

    fun extractPlaybackConfigPlayerState(config: AudioPlaybackConfiguration): Int {
        return try {
            val method = AudioPlaybackConfiguration::class.java.getMethod("getPlayerState")
            method.invoke(config) as? Int ?: -1
        } catch (_: Throwable) {
            try {
                val field = AudioPlaybackConfiguration::class.java.getDeclaredField("mPlayerState")
                field.isAccessible = true
                field.getInt(config)
            } catch (_: Throwable) {
                -1
            }
        }
    }

    /**
     * Classifies an active [AudioPlaybackConfiguration] attribute pair as a non-cast
     * local/external media, video, speech, or game stream.
     * Ignores notification, ringtone, alarm, call, and sonification streams as well as
     * idle/paused players (e.g., background browser tabs).
     */
    fun isStartedExternalAudioConfig(
        usage: Int,
        contentType: Int,
        playerState: Int
    ): Boolean {
        if (playerState != PLAYER_STATE_STARTED) return false
        if (contentType == AudioAttributes.CONTENT_TYPE_SONIFICATION) return false
        when (usage) {
            AudioAttributes.USAGE_NOTIFICATION,
            AudioAttributes.USAGE_NOTIFICATION_EVENT,
            AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT,
            AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_DELAYED,
            AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.USAGE_ALARM,
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING -> return false
        }
        return contentType == AudioAttributes.CONTENT_TYPE_MOVIE ||
            contentType == AudioAttributes.CONTENT_TYPE_SPEECH ||
            usage == AudioAttributes.USAGE_GAME ||
            usage == AudioAttributes.USAGE_MEDIA
    }

    fun hasStartedExternalPlaybackConfiguration(
        configs: List<AudioPlaybackConfiguration>,
        isOwnLocalPlaybackPlaying: Boolean,
        playerStateExtractor: (AudioPlaybackConfiguration) -> Int = ::extractPlaybackConfigPlayerState
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || configs.isEmpty()) return false
        var startedMediaPlayers = 0
        for (config in configs) {
            val attrs = try {
                config.audioAttributes
            } catch (_: Throwable) {
                null
            } ?: continue
            val state = playerStateExtractor(config)
            if (!isStartedExternalAudioConfig(attrs.usage, attrs.contentType, state)) continue

            // OffGrid's own local player only uses USAGE_MEDIA + CONTENT_TYPE_MUSIC;
            // movie, speech, and game streams are always external.
            if (attrs.contentType == AudioAttributes.CONTENT_TYPE_MOVIE ||
                attrs.contentType == AudioAttributes.CONTENT_TYPE_SPEECH ||
                attrs.usage == AudioAttributes.USAGE_GAME
            ) {
                return true
            }
            if (attrs.usage == AudioAttributes.USAGE_MEDIA) {
                startedMediaPlayers++
            }
        }
        val ownMediaCount = if (isOwnLocalPlaybackPlaying) 1 else 0
        return startedMediaPlayers > ownMediaCount
    }

    fun evaluateExternalPhoneAudioActive(
        isExternalAudioServicePlaying: Boolean,
        hasStartedExternalConfig: Boolean,
        isAudioManagerMusicActive: Boolean,
        isOwnLocalPlaybackPlaying: Boolean,
        withinLocalSilenceGraceWindow: Boolean
    ): Boolean {
        if (isExternalAudioServicePlaying) return true
        if (hasStartedExternalConfig) return true
        return isAudioManagerMusicActive && !isOwnLocalPlaybackPlaying && !withinLocalSilenceGraceWindow
    }
}
