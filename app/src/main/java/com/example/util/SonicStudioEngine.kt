package com.example.util

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableLongStateOf
import com.example.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
data class TrackBookmark(
    val id: String = UUID.randomUUID().toString(),
    val songId: Long,
    val timestampMs: Long,
    val label: String,
    val createdAt: Long = System.currentTimeMillis()
) {
    val formattedTime: String
        get() {
            val totalSec = (timestampMs.coerceAtLeast(0L)) / 1000L
            return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
        }
}

@Immutable
data class AbLoopState(
    val songId: Long = 0L,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val isActive: Boolean = false,
    val maxLoopCount: Int = DEFAULT_LOOP_COUNT,
    val completedLoops: Int = 0,
    val songDurationMs: Long = 0L
) {
    companion object {
        const val DEFAULT_LOOP_COUNT = 3
        const val MIN_LOOP_COUNT = 1
        const val MAX_LOOP_COUNT = 15
        const val MIN_LOOP_SPAN_MS = 500L
    }

    val remainingLoops: Int
        get() = (maxLoopCount - completedLoops).coerceAtLeast(0)

    val isLoopCountExhausted: Boolean
        get() = startMs != null && endMs != null && completedLoops >= maxLoopCount

    fun isConfiguredForSong(targetSongId: Long): Boolean =
        songId == targetSongId && startMs != null

    fun shouldLoopBack(targetSongId: Long, currentPositionMs: Long): Boolean {
        if (!isActive || songId != targetSongId) return false
        if (completedLoops >= maxLoopCount) return false
        val a = startMs ?: return false
        val b = endMs ?: return false
        return b > a + MIN_LOOP_SPAN_MS && currentPositionMs >= b
    }

    fun formatPoint(ms: Long?): String {
        if (ms == null || ms < 0L) return "--:--"
        val totalSec = ms / 1000L
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }
}

@Immutable
data class ManualLoopUpdateResult(
    val success: Boolean,
    val state: AbLoopState,
    val wasClampedToDuration: Boolean = false,
    val errorMessage: String? = null
)

@Immutable
data class SonicDnaMatch(
    val song: Song,
    val score: Int,
    val matchReason: String
)

enum class SonicMoodAxis(val displayLabel: String, val shortLabel: String) {
    ROMANCE("Romantic Feel", "Romantic"),
    MELANCHOLY("Sad / Soulful", "Sad"),
    ENERGY("High-Energy", "Energetic"),
    CALM("Calm & Dreamy", "Calm"),
    DEVOTIONAL("Devotional", "Devotional"),
    NOSTALGIA("Nostalgic Vibe", "Nostalgic")
}

@Immutable
data class SonicMoodProfile(
    val weights: FloatArray,
    val dominantMood: SonicMoodAxis?,
    val confidence: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SonicMoodProfile) return false
        return weights.contentEquals(other.weights) && dominantMood == other.dominantMood && confidence == other.confidence
    }

    override fun hashCode(): Int =
        31 * (31 * weights.contentHashCode() + (dominantMood?.hashCode() ?: 0)) + confidence.hashCode()
}

/**
 * Compact 100% offline acoustic & vocal-band fingerprint decoded via Android MediaExtractor/MediaCodec
 * from three short windows across the track (no internet, no API key required).
 */
@Immutable
data class SonicAudioSignature(
    val rmsEnergy: Float,        // 0..1 overall perceived loudness
    val dynamicRange: Float,     // 0..1 acoustic openness vs compressed loudness
    val zeroCrossingRate: Float, // 0..1 brightness / percussiveness
    val vocalBandRatio: Float,   // 0..1 energy concentration in ~300Hz-3.4kHz human vocal range
    val bassRatio: Float,        // 0..1 energy concentration below ~250Hz
    val onsetRate: Float         // 0..1 transient density approximating rhythmic tempo feel
) {
    val feelLabel: String
        get() = when {
            vocalBandRatio >= 0.56f && rmsEnergy < 0.42f -> "Soft Vocal"
            vocalBandRatio >= 0.54f && bassRatio < 0.34f -> "Vocal-Led"
            bassRatio >= 0.46f && onsetRate >= 0.45f -> "Deep Beat"
            rmsEnergy >= 0.58f && onsetRate >= 0.52f -> "Upbeat Drive"
            rmsEnergy < 0.36f && dynamicRange >= 0.45f -> "Gentle Acoustic"
            else -> "Balanced Groove"
        }

    fun toCompactString(): String =
        String.format(
            Locale.US,
            "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
            rmsEnergy, dynamicRange, zeroCrossingRate, vocalBandRatio, bassRatio, onsetRate
        )

    companion object {
        fun fromCompactString(raw: String): SonicAudioSignature? {
            val parts = raw.split(",")
            if (parts.size != 6) return null
            val vals = parts.map { it.toFloatOrNull() ?: return null }
            return SonicAudioSignature(
                rmsEnergy = vals[0].coerceIn(0f, 1f),
                dynamicRange = vals[1].coerceIn(0f, 1f),
                zeroCrossingRate = vals[2].coerceIn(0f, 1f),
                vocalBandRatio = vals[3].coerceIn(0f, 1f),
                bassRatio = vals[4].coerceIn(0f, 1f),
                onsetRate = vals[5].coerceIn(0f, 1f)
            )
        }
    }
}

/**
 * Studio-grade audiophile & discovery engine for OffGrid Music:
 * 1. Precision A-B Loop controller with manual timestamp entry, duration bounds validation,
 *    configurable loop count (default 3, max 15), and automatic continuation after completion.
 * 2. Timestamped Audio Bookmarks persisted per track.
 * 3. "Sonic DNA" Instant Track Radio matcher (multi-factor local library vibe matching).
 * 4. Cached 52-bar Acoustic Waveform Envelope generator.
 */
object SonicStudioEngine {
    private const val BOOKMARKS_PREFS = "offgrid_sonic_bookmarks_v1"
    private const val AUDIO_SIG_PREFS = "offgrid_sonic_dna_sig_v1"
    private val bookmarksCache = ConcurrentHashMap<Long, List<TrackBookmark>>()
    private val audioSignatureCache = ConcurrentHashMap<String, SonicAudioSignature>()
    @Volatile
    private var cachedLyricsMap: Map<Long, String> = emptyMap()
    @Volatile
    private var cachedLyricsLoadedAtMs: Long = 0L
    @Volatile
    private var isBookmarksLoaded = false
    @Volatile
    private var isAudioSigLoaded = false

    fun getCachedLyricsMap(): Map<Long, String> = cachedLyricsMap

    fun isLyricsCacheFresh(maxAgeMs: Long = 120_000L): Boolean =
        cachedLyricsMap.isNotEmpty() && (System.currentTimeMillis() - cachedLyricsLoadedAtMs) < maxAgeMs

    fun updateCachedLyricsMap(lyrics: Map<Long, String>) {
        cachedLyricsMap = lyrics
        cachedLyricsLoadedAtMs = System.currentTimeMillis()
    }

    val bookmarksUpdateSignal = mutableLongStateOf(0L)

    private val _abLoopState = MutableStateFlow(AbLoopState())
    val abLoopState: StateFlow<AbLoopState> = _abLoopState.asStateFlow()

    private val waveformCache = object : android.util.LruCache<Long, FloatArray>(256) {}

    // --- A-B Looper ---

    private fun resolveMaxDuration(durationMs: Long, fallbackDurationMs: Long = 0L): Long {
        return when {
            durationMs > 0L && durationMs != Long.MAX_VALUE -> durationMs
            fallbackDurationMs > 0L && fallbackDurationMs != Long.MAX_VALUE -> fallbackDurationMs
            else -> Long.MAX_VALUE
        }
    }

    fun clampToSongDuration(positionMs: Long, durationMs: Long): Long {
        val maxDur = resolveMaxDuration(durationMs)
        return positionMs.coerceIn(0L, maxDur.coerceAtLeast(0L))
    }

    /**
     * Parses a user-entered timestamp string into milliseconds.
     * Supports formats: "m:ss", "mm:ss", "hh:mm:ss", "mm:ss.d", or raw seconds like "75" / "75.5".
     */
    fun parseTimestampToMs(rawInput: String): Long? {
        val cleaned = rawInput.trim()
        if (cleaned.isEmpty() || cleaned == "--:--") return null
        if (cleaned.startsWith("-")) return null

        val parts = cleaned.split(":")
        return try {
            when (parts.size) {
                1 -> {
                    val seconds = parts[0].toDoubleOrNull() ?: return null
                    if (seconds < 0.0 || seconds.isNaN() || seconds.isInfinite()) return null
                    (seconds * 1000.0).toLong()
                }
                2 -> {
                    val minutes = parts[0].trim().toLongOrNull() ?: return null
                    val seconds = parts[1].trim().toDoubleOrNull() ?: return null
                    if (minutes < 0L || seconds < 0.0 || seconds >= 60.0 || seconds.isNaN()) return null
                    (minutes * 60_000L) + (seconds * 1000.0).toLong()
                }
                3 -> {
                    val hours = parts[0].trim().toLongOrNull() ?: return null
                    val minutes = parts[1].trim().toLongOrNull() ?: return null
                    val seconds = parts[2].trim().toDoubleOrNull() ?: return null
                    if (hours < 0L || minutes !in 0L..59L || seconds < 0.0 || seconds >= 60.0 || seconds.isNaN()) return null
                    (hours * 3_600_000L) + (minutes * 60_000L) + (seconds * 1000.0).toLong()
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun formatDurationMs(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L)) / 1000L
        return String.format(Locale.US, "%d:%02d", safeSec / 60L, safeSec % 60L)
    }

    fun setLoopCount(count: Int) {
        val safeCount = count.coerceIn(AbLoopState.MIN_LOOP_COUNT, AbLoopState.MAX_LOOP_COUNT)
        val current = _abLoopState.value
        val hasBothPoints = current.startMs != null && current.endMs != null &&
            current.endMs > current.startMs + AbLoopState.MIN_LOOP_SPAN_MS
        _abLoopState.value = current.copy(
            maxLoopCount = safeCount,
            completedLoops = 0,
            isActive = if (hasBothPoints) true else current.isActive
        )
    }

    fun setLoopPointA(songId: Long, positionMs: Long, durationMs: Long = Long.MAX_VALUE) {
        if (songId <= 0L) return
        val current = _abLoopState.value
        val maxDur = resolveMaxDuration(durationMs, if (current.songId == songId) current.songDurationMs else 0L)
        val safeA = positionMs.coerceIn(0L, maxDur.coerceAtLeast(0L))
        val existingEnd = if (current.songId == songId) current.endMs?.coerceIn(0L, maxDur.coerceAtLeast(0L)) else null
        val validEnd = if (existingEnd != null && existingEnd > safeA + AbLoopState.MIN_LOOP_SPAN_MS) existingEnd else null
        val preservedLoopCount = current.maxLoopCount.coerceIn(AbLoopState.MIN_LOOP_COUNT, AbLoopState.MAX_LOOP_COUNT)
        _abLoopState.value = AbLoopState(
            songId = songId,
            startMs = safeA,
            endMs = validEnd,
            isActive = validEnd != null,
            maxLoopCount = preservedLoopCount,
            completedLoops = 0,
            songDurationMs = if (maxDur != Long.MAX_VALUE) maxDur else 0L
        )
    }

    fun setLoopPointB(songId: Long, positionMs: Long, durationMs: Long = Long.MAX_VALUE): Boolean {
        if (songId <= 0L) return false
        val current = _abLoopState.value
        val maxDur = resolveMaxDuration(durationMs, if (current.songId == songId) current.songDurationMs else 0L)
        val start = if (current.songId == songId && current.startMs != null) {
            current.startMs.coerceIn(0L, maxDur.coerceAtLeast(0L))
        } else 0L
        val safeB = positionMs.coerceIn(0L, maxDur.coerceAtLeast(0L))
        if (safeB <= start + AbLoopState.MIN_LOOP_SPAN_MS) return false
        val preservedLoopCount = current.maxLoopCount.coerceIn(AbLoopState.MIN_LOOP_COUNT, AbLoopState.MAX_LOOP_COUNT)
        _abLoopState.value = AbLoopState(
            songId = songId,
            startMs = start,
            endMs = safeB,
            isActive = true,
            maxLoopCount = preservedLoopCount,
            completedLoops = 0,
            songDurationMs = if (maxDur != Long.MAX_VALUE) maxDur else 0L
        )
        return true
    }

    fun setManualLoopPoints(
        songId: Long,
        rawStartMs: Long?,
        rawEndMs: Long?,
        durationMs: Long,
        loopCount: Int = _abLoopState.value.maxLoopCount
    ): ManualLoopUpdateResult {
        val current = _abLoopState.value
        if (songId <= 0L) {
            return ManualLoopUpdateResult(false, current, errorMessage = "Invalid track")
        }
        val maxDur = resolveMaxDuration(durationMs, if (current.songId == songId) current.songDurationMs else 0L)
        val hasKnownDuration = maxDur > 0L && maxDur != Long.MAX_VALUE
        val safeLoopCount = loopCount.coerceIn(AbLoopState.MIN_LOOP_COUNT, AbLoopState.MAX_LOOP_COUNT)

        val candidateStart = rawStartMs ?: (if (current.songId == songId) current.startMs else null) ?: 0L
        val candidateEnd = rawEndMs ?: (if (current.songId == songId) current.endMs else null)

        val clampedStart = if (hasKnownDuration) candidateStart.coerceIn(0L, maxDur) else candidateStart.coerceAtLeast(0L)
        val clampedEnd = candidateEnd?.let {
            if (hasKnownDuration) it.coerceIn(0L, maxDur) else it.coerceAtLeast(0L)
        }
        val wasClamped = hasKnownDuration && (
            (rawStartMs != null && (rawStartMs > maxDur || rawStartMs < 0L)) ||
            (rawEndMs != null && (rawEndMs > maxDur || rawEndMs < 0L))
        )

        if (clampedEnd != null && clampedEnd <= clampedStart + AbLoopState.MIN_LOOP_SPAN_MS) {
            return ManualLoopUpdateResult(
                success = false,
                state = current,
                wasClampedToDuration = wasClamped,
                errorMessage = if (wasClamped) {
                    "Timestamps cannot exceed track duration (${formatDurationMs(maxDur)}) and Point B must be after Point A"
                } else {
                    "Point B must be after Point A"
                }
            )
        }

        val updated = AbLoopState(
            songId = songId,
            startMs = clampedStart,
            endMs = clampedEnd,
            isActive = clampedEnd != null,
            maxLoopCount = safeLoopCount,
            completedLoops = 0,
            songDurationMs = if (hasKnownDuration) maxDur else 0L
        )
        _abLoopState.value = updated
        return ManualLoopUpdateResult(
            success = true,
            state = updated,
            wasClampedToDuration = wasClamped
        )
    }

    /**
     * Atomically evaluates whether playback at [currentPositionMs] should loop back to Point A.
     * - While completedLoops < maxLoopCount, increments completedLoops and returns Point A (in ms).
     * - Once the user-set loop count finishes, sets isActive = false and returns null so the
     *   song continues playing normally past Point B.
     */
    @Synchronized
    fun checkAndConsumeLoopTrigger(targetSongId: Long, currentPositionMs: Long): Long? {
        val current = _abLoopState.value
        if (!current.isActive || current.songId != targetSongId) return null
        val a = current.startMs ?: return null
        val b = current.endMs ?: return null
        if (b <= a + AbLoopState.MIN_LOOP_SPAN_MS || currentPositionMs < b) return null

        val maxLoops = current.maxLoopCount.coerceIn(AbLoopState.MIN_LOOP_COUNT, AbLoopState.MAX_LOOP_COUNT)
        return if (current.completedLoops < maxLoops) {
            val nextCompleted = current.completedLoops + 1
            _abLoopState.value = current.copy(
                completedLoops = nextCompleted,
                maxLoopCount = maxLoops
            )
            a.coerceAtLeast(0L)
        } else {
            _abLoopState.value = current.copy(
                isActive = false,
                completedLoops = maxLoops,
                maxLoopCount = maxLoops
            )
            null
        }
    }

    fun toggleAbLoopActive(songId: Long) {
        val current = _abLoopState.value
        if (current.songId == songId && current.startMs != null && current.endMs != null) {
            val activating = !current.isActive
            _abLoopState.value = current.copy(
                isActive = activating,
                completedLoops = if (activating && current.completedLoops >= current.maxLoopCount) 0 else current.completedLoops
            )
        }
    }

    fun clearAbLoop() {
        val preservedCount = _abLoopState.value.maxLoopCount.coerceIn(
            AbLoopState.MIN_LOOP_COUNT,
            AbLoopState.MAX_LOOP_COUNT
        )
        val cleared = AbLoopState(maxLoopCount = preservedCount)
        if (_abLoopState.value != cleared) {
            _abLoopState.value = cleared
        }
    }

    // --- Timestamped Audio Bookmarks ---

    private fun ensureBookmarksLoaded(context: Context) {
        if (isBookmarksLoaded) return
        synchronized(this) {
            if (isBookmarksLoaded) return
            isBookmarksLoaded = true
            try {
                val prefs = context.applicationContext.getSharedPreferences(BOOKMARKS_PREFS, Context.MODE_PRIVATE)
                for ((key, rawVal) in prefs.all) {
                    val songId = key.removePrefix("song_").toLongOrNull() ?: continue
                    val jsonStr = rawVal as? String ?: continue
                    val parsed = parseBookmarksJson(songId, jsonStr)
                    if (parsed.isNotEmpty()) {
                        bookmarksCache[songId] = parsed
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    fun getBookmarks(context: Context, songId: Long): List<TrackBookmark> {
        if (songId <= 0L) return emptyList()
        ensureBookmarksLoaded(context)
        return bookmarksCache[songId].orEmpty()
    }

    fun addBookmark(
        context: Context,
        songId: Long,
        timestampMs: Long,
        label: String
    ): TrackBookmark {
        ensureBookmarksLoaded(context)
        val cleanLabel = label.trim().ifEmpty { "Moment" }
        val newBookmark = TrackBookmark(
            songId = songId,
            timestampMs = timestampMs.coerceAtLeast(0L),
            label = cleanLabel
        )
        val updated = (bookmarksCache[songId].orEmpty() + newBookmark)
            .sortedBy { it.timestampMs }
        bookmarksCache[songId] = updated
        persistBookmarks(context, songId, updated)
        bookmarksUpdateSignal.longValue = System.currentTimeMillis()
        return newBookmark
    }

    fun removeBookmark(context: Context, songId: Long, bookmarkId: String) {
        ensureBookmarksLoaded(context)
        val current = bookmarksCache[songId].orEmpty()
        val updated = current.filterNot { it.id == bookmarkId }
        if (updated.isEmpty()) {
            bookmarksCache.remove(songId)
        } else {
            bookmarksCache[songId] = updated
        }
        persistBookmarks(context, songId, updated)
        bookmarksUpdateSignal.longValue = System.currentTimeMillis()
    }

    private fun persistBookmarks(context: Context, songId: Long, bookmarks: List<TrackBookmark>) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(BOOKMARKS_PREFS, Context.MODE_PRIVATE)
            if (bookmarks.isEmpty()) {
                prefs.edit().remove("song_$songId").apply()
            } else {
                val arr = JSONArray()
                for (b in bookmarks) {
                    val obj = JSONObject()
                    obj.put("id", b.id)
                    obj.put("timestampMs", b.timestampMs)
                    obj.put("label", b.label)
                    obj.put("createdAt", b.createdAt)
                    arr.put(obj)
                }
                prefs.edit().putString("song_$songId", arr.toString()).apply()
            }
        } catch (_: Throwable) {}
    }

    private fun parseBookmarksJson(songId: Long, jsonStr: String): List<TrackBookmark> {
        return try {
            val arr = JSONArray(jsonStr)
            val list = ArrayList<TrackBookmark>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifEmpty { UUID.randomUUID().toString() }
                val ts = obj.optLong("timestampMs", 0L).coerceAtLeast(0L)
                val label = obj.optString("label", "Bookmark").ifBlank { "Bookmark" }
                val createdAt = obj.optLong("createdAt", 0L)
                list.add(TrackBookmark(id = id, songId = songId, timestampMs = ts, label = label, createdAt = createdAt))
            }
            list.sortedBy { it.timestampMs }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // --- Sonic DNA Instant Track Radio (100% Offline Mood + Vocal Texture + Metadata) ---

    private val ARTIST_SPLIT_REGEX = Regex("""[,&/]|(?:\b(?:feat\.?|ft\.?|with|vs\.?)\b)""", RegexOption.IGNORE_CASE)
    private val WORD_TOKEN_REGEX = Regex("""[a-z0-9]{3,}""")
    private val LYRIC_TIMESTAMP_STRIP_REGEX = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]""")
    private val GENERIC_GENRE_TOKENS = setOf(
        "music", "song", "songs", "audio", "track", "tracks", "album", "mp3", "m4a",
        "flac", "wav", "unknown", "other", "misc", "soundtrack", "ost", "general", "various"
    )
    private val LYRIC_STOPWORDS = setOf(
        "the", "and", "for", "that", "this", "with", "you", "your", "from", "are", "was",
        "were", "have", "has", "had", "not", "but", "all", "can", "will", "just", "now",
        "out", "one", "too", "let", "got", "get", "yeah", "ooh", "ohh", "laa", "nan", "naa"
    )

    private enum class TrackLanguageFamily {
        TAMIL, HINDI, MALAYALAM, TELUGU, KANNADA, ENGLISH, OTHER
    }

    private fun detectTrackLanguageFamily(song: Song, lyricText: String?): TrackLanguageFamily {
        val sample = (lyricText?.take(1200).orEmpty() + " " + song.displayTitle + " " + song.displayAlbum)
        var tamil = 0
        var devanagari = 0
        var malayalam = 0
        var telugu = 0
        var kannada = 0
        for (ch in sample) {
            when (ch.code) {
                in 0x0B80..0x0BFF -> tamil++
                in 0x0900..0x097F -> devanagari++
                in 0x0D00..0x0D7F -> malayalam++
                in 0x0C00..0x0C7F -> telugu++
                in 0x0C80..0x0CFF -> kannada++
            }
        }
        val scriptMax = maxOf(tamil, devanagari, malayalam, telugu, kannada)
        if (scriptMax >= 3) {
            return when (scriptMax) {
                tamil -> TrackLanguageFamily.TAMIL
                devanagari -> TrackLanguageFamily.HINDI
                malayalam -> TrackLanguageFamily.MALAYALAM
                telugu -> TrackLanguageFamily.TELUGU
                else -> TrackLanguageFamily.KANNADA
            }
        }
        val pathLower = song.path.lowercase(Locale.ROOT)
        val metaLower = sample.lowercase(Locale.ROOT)
        return when {
            pathLower.contains("tamil") || metaLower.contains("kadhal") || metaLower.contains("kaadhal") || metaLower.contains("kaathal") || metaLower.contains("uyire") || metaLower.contains("nenj") -> TrackLanguageFamily.TAMIL
            pathLower.contains("hindi") || pathLower.contains("bollywood") || metaLower.contains("pyaar") || metaLower.contains("ishq") || metaLower.contains("mohabbat") -> TrackLanguageFamily.HINDI
            pathLower.contains("malayalam") || metaLower.contains("pranayam") || metaLower.contains("malare") -> TrackLanguageFamily.MALAYALAM
            pathLower.contains("telugu") || metaLower.contains("prema") || metaLower.contains("cheliya") -> TrackLanguageFamily.TELUGU
            pathLower.contains("kannada") || metaLower.contains("preethi") -> TrackLanguageFamily.KANNADA
            lyricText != null && lyricText.length >= 24 && lyricText.count { it in 'a'..'z' || it in 'A'..'Z' } > lyricText.length / 2 -> TrackLanguageFamily.ENGLISH
            else -> TrackLanguageFamily.OTHER
        }
    }

    private fun extractDistinctLyricTokens(lyricText: String?): Set<String> {
        if (lyricText.isNullOrBlank()) return emptySet()
        return lyricText
            .replace(LYRIC_TIMESTAMP_STRIP_REGEX, " ")
            .lowercase(Locale.ROOT)
            .take(3000)
            .split(Regex("""[\s,.;:!?()\[\]"'/\-]+"""))
            .asSequence()
            .filter { it.length >= 4 && it !in LYRIC_STOPWORDS }
            .take(120)
            .toSet()
    }

    private val MOOD_KEYWORDS: Array<List<String>> = arrayOf(
        // ROMANCE
        listOf(
            "love", "lovely", "lover", "heart", "heartbeat", "kiss", "forever", "darling", "baby",
            "honey", "sweetheart", "romance", "romantic", "soulmate", "crush", "hold me", "with you",
            "fall in love", "belong", "adore", "marry", "embrace", "tender", "valentine",
            "kadhal", "kaadhal", "kaathal", "kadhale", "kaadhale", "kaathalae", "anbe", "anbu",
            "uyire", "uyirae", "uyir", "kannamma", "kanmani", "azhage", "azhagi", "mutham",
            "idhayam", "ithayam", "nenjam", "nenjil", "nenje", "priyam", "aasai", "asai", "ennai",
            "காதல்", "காதலடி", "காதலே", "அன்பே", "உயிரே", "இதயம்", "நெஞ்சம்", "முத்தம்", "அழகே", "கண்மணி", "ஆசை",
            "pyaar", "pyar", "ishq", "mohabbat", "dil", "sanam", "jaanam", "jaan", "chahat",
            "deewana", "mahiya", "dhadkan", "saanson", "saathiya", "humdum", "प्यार", "इश्क", "मोहब्बत", "दिल",
            "pranayam", "sneham", "hridayam", "prema", "preethi", "cheliya", "olave", "muddu"
        ),
        // MELANCHOLY / SAD / HEARTBREAK
        listOf(
            "sad", "tear", "tears", "cry", "crying", "cried", "alone", "lonely", "loneliness",
            "broken", "heartbreak", "heartbroken", "miss you", "missing", "goodbye", "farewell",
            "pain", "hurt", "sorry", "forgive", "regret", "fade", "empty", "hollow", "lost",
            "without you", "leaving", "left me", "apart", "silence", "ghost", "shadow", "darkness",
            "bleed", "ache", "pathos", "breakup", "sorrow", "grief", "unplugged sad", "melancholy",
            "kanneer", "kaneer", "vali", "valigal", "pirinthu", "pirindhu", "pirivu", "maranthu",
            "marandhu", "mounam", "mouname", "thanimai", "thanima", "sogam", "soham", "mannipaaya",
            "marakka", "kaayam", "azha", "azhudhu", "தனிமை", "கண்ணீர்", "வலி", "பிரிவு", "மௌனம்", "மன்னிப்பாயா", "காயம்",
            "dard", "tanhai", "judai", "aansu", "alvida", "bewafa", "dhoka", "gham", "rona",
            "khona", "toot", "bichhad", "yaad aa", "viraham", "dukham", "dukkham", "painful", "दर्द", "तन्हाई", "जुदाई", "आंसू"
        ),
        // ENERGY / PARTY / MASS / DANCE
        listOf(
            "party", "dance", "dancing", "club", "fire", "burn", "wild", "crazy", "beast", "mass",
            "kuthu", "vibe", "jump", "power", "thunder", "roar", "remix", "dj", "drop", "bass",
            "fighter", "rowdy", "energy", "electric", "boom", "bang", "hype", "fast", "speed",
            "rush", "action", "hero", "king", "anthem", "rock", "metal", "rage", "riot", "trap",
            "edm", "techno", "house", "hip hop", "hip-hop", "rap", "workout", "gym", "vaathi",
            "rakita", "aattam", "attam", "veri", "theri", "massu", "local", "dappankuthu",
            "ஆட்டம்", "வெறி", "தெறி", "மாஸ்", "நடனம்", "nach", "nachle", "bhangra", "dhamaka",
            "josh", "pataka", "jhoom", "beat drop", "disco", "groove"
        ),
        // CALM / MELODY / ACOUSTIC / DREAMY
        listOf(
            "calm", "peace", "peaceful", "dream", "dreamy", "breeze", "rain", "moon", "moonlight",
            "night", "midnight", "sleep", "lullaby", "soft", "gentle", "quiet", "still", "serene",
            "acoustic", "unplugged", "lofi", "lo-fi", "ambient", "chill", "relax", "piano", "flute",
            "violin", "melody", "soothing", "sunset", "ocean", "waves", "clouds", "float", "star",
            "mazhai", "thendral", "nilavu", "nila", "vennila", "kanavu", "kanave", "kaatru",
            "katru", "iravu", "megam", "vaanam", "thaalattu", "poove", "poongatre", "மழை", "நிலவு",
            "தென்றல்", "கனவு", "இரவு", "காற்று", "தாலாட்டு", "baarish", "chaand", "sukoon",
            "khamoshi", "raat", "hawa", "neend", "saavan", "sawan", "barsaat", "mazha", "kaattu"
        ),
        // DEVOTIONAL / SPIRITUAL
        listOf(
            "god", "lord", "prayer", "pray", "grace", "heaven", "bless", "blessed", "holy",
            "temple", "church", "worship", "faith", "divine", "sacred", "spirit", "spiritual",
            "devotional", "hymn", "gospel", "bhajan", "mantra", "sloka", "stotra", "aarti",
            "shiva", "murugan", "muruga", "krishna", "rama", "ganesha", "vinayagar", "amman",
            "allah", "jesus", "christ", "amen", "hallelujah", "om", "namah", "siva", "kadavul",
            "iraiva", "bhakti", "இறைவா", "கடவுள்", "முருகா", "சிவன்", "அம்மன்", "வழிபாடு",
            "khuda", "rabba", "maula", "dua", "ibadat", "ishwar", "bhagwan", "prabhu", "aashirwad"
        ),
        // NOSTALGIA / FRIENDSHIP / RETRO
        listOf(
            "friend", "friends", "friendship", "buddy", "squad", "school", "college", "campus",
            "memory", "memories", "remember", "childhood", "yesterday", "golden", "classic",
            "retro", "vintage", "old days", "good days", "growing up", "youth", "journey", "road",
            "natpu", "nanba", "nanban", "thozha", "thozhi", "palli", "kadhai", "ninaivu",
            "ninaivugal", "நட்பு", "நண்பா", "தோழா", "தோழி", "பள்ளி", "நினைவு", "நினைவுகள்",
            "dosti", "dost", "yaar", "yaari", "yaadein", "bachpan", "purani", "safar"
        )
    )

    private fun extractArtistTokens(artist: String): Set<String> {
        if (artist.isBlank() || ArtistUtils.isUnknownArtist(artist)) {
            return emptySet()
        }
        val tokens = LinkedHashSet<String>()
        for (part in ArtistUtils.splitArtists(artist)) {
            val norm = ArtistUtils.normalizeArtistKey(part)
            if (norm.length >= 2) tokens.add(norm)
        }
        if (tokens.isEmpty()) {
            for (part in artist.split(ARTIST_SPLIT_REGEX)) {
                val norm = ArtistUtils.normalizeArtistKey(part)
                if (norm.length >= 2) tokens.add(norm)
            }
        }
        return tokens
    }

    private fun extractGenreTokens(genre: String?): Set<String> {
        if (genre.isNullOrBlank()) return emptySet()
        val trimmed = genre.trim().lowercase(Locale.ROOT)
        if (trimmed in GENERIC_GENRE_TOKENS) return emptySet()
        return WORD_TOKEN_REGEX.findAll(trimmed)
            .map { it.value }
            .filter { it !in GENERIC_GENRE_TOKENS }
            .toSet()
    }

    private fun cleanGenreDisplay(genre: String?): String? {
        val trimmed = genre?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in GENERIC_GENRE_TOKENS) return null
        if (extractGenreTokens(trimmed).isEmpty()) return null
        return trimmed
    }

    private fun parentFolderKey(path: String): String {
        val normalized = path.replace('\\', '/').trim()
        val lastSlash = normalized.lastIndexOf('/')
        return if (lastSlash > 0) normalized.substring(0, lastSlash).lowercase(Locale.ROOT) else ""
    }

    private fun buildMoodProfile(
        song: Song,
        lyricText: String?,
        audioSignature: SonicAudioSignature?
    ): SonicMoodProfile {
        val count = SonicMoodAxis.entries.size
        val scores = FloatArray(count)

        val metaText = buildString {
            append(song.displayTitle).append(' ')
            append(song.displayAlbum).append(' ')
            append(cleanGenreDisplay(song.genre).orEmpty())
        }.lowercase(Locale.ROOT)

        val cleanLyrics = lyricText
            ?.replace(LYRIC_TIMESTAMP_STRIP_REGEX, " ")
            ?.lowercase(Locale.ROOT)
            ?.take(8000)
            .orEmpty()

        for (axisIdx in 0 until count) {
            val keywords = MOOD_KEYWORDS[axisIdx]
            var axisScore = 0f
            for (kw in keywords) {
                if (metaText.contains(kw)) {
                    axisScore += 2.6f
                }
                if (cleanLyrics.isNotEmpty()) {
                    var occurrences = 0
                    var searchFrom = 0
                    while (occurrences < 4) {
                        val hit = cleanLyrics.indexOf(kw, searchFrom)
                        if (hit < 0) break
                        // Check rough word boundary for short ASCII tokens so "sad" doesn't match "sadly" isn't hurt / "om" doesn't match "from"
                        val isShortAscii = kw.length <= 3 && kw.all { it.code < 128 }
                        val validBoundary = if (!isShortAscii) true else {
                            val beforeOk = hit == 0 || !cleanLyrics[hit - 1].isLetterOrDigit()
                            val afterIdx = hit + kw.length
                            val afterOk = afterIdx >= cleanLyrics.length || !cleanLyrics[afterIdx].isLetterOrDigit()
                            beforeOk && afterOk
                        }
                        if (validBoundary) occurrences++
                        searchFrom = hit + kw.length
                    }
                    if (occurrences > 0) {
                        axisScore += 1.0f + (occurrences - 1) * 0.55f
                    }
                }
            }
            scores[axisIdx] = axisScore
        }

        // Fuse real offline acoustic/vocal texture priors into mood axes when audio fingerprint exists
        if (audioSignature != null) {
            // Energetic / dance feel: high loudness + strong bass + brisk onsets
            val energyPrior = (audioSignature.rmsEnergy * 0.42f + audioSignature.onsetRate * 0.34f + audioSignature.bassRatio * 0.24f)
            scores[SonicMoodAxis.ENERGY.ordinal] += (energyPrior - 0.38f).coerceAtLeast(0f) * 3.8f

            // Calm / dreamy feel: softer RMS + lower bass + gentler transients
            val calmPrior = ((1f - audioSignature.rmsEnergy) * 0.45f + (1f - audioSignature.onsetRate) * 0.35f + audioSignature.dynamicRange * 0.20f)
            scores[SonicMoodAxis.CALM.ordinal] += (calmPrior - 0.46f).coerceAtLeast(0f) * 3.2f

            // Vocal-forward songs boost emotional axes gently without overriding explicit sad vs love lyrics
            if (audioSignature.vocalBandRatio >= 0.54f && energyPrior < 0.52f) {
                scores[SonicMoodAxis.ROMANCE.ordinal] += 0.35f
                scores[SonicMoodAxis.MELANCHOLY.ordinal] += 0.35f
            }
        }

        var sum = 0f
        var maxVal = 0f
        var maxIdx = -1
        for (i in 0 until count) {
            sum += scores[i]
            if (scores[i] > maxVal) {
                maxVal = scores[i]
                maxIdx = i
            }
        }

        if (sum <= 0.05f || maxIdx < 0) {
            return SonicMoodProfile(FloatArray(count), null, 0f)
        }

        val norm = FloatArray(count)
        var sqSum = 0f
        for (i in 0 until count) {
            sqSum += scores[i] * scores[i]
        }
        val mag = sqrt(sqSum).coerceAtLeast(1e-4f)
        for (i in 0 until count) {
            norm[i] = scores[i] / mag
        }

        val dominant = if (maxVal >= 0.9f) SonicMoodAxis.entries[maxIdx] else null
        val confidence = (maxVal / 5.0f).coerceIn(0f, 1f)
        return SonicMoodProfile(norm, dominant, confidence)
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        val len = minOf(a.size, b.size)
        for (i in 0 until len) dot += a[i] * b[i]
        return dot.coerceIn(0f, 1f)
    }

    private fun acousticSimilarity(a: SonicAudioSignature, b: SonicAudioSignature): Float {
        val weightedSq =
            2.4f * sq(a.vocalBandRatio - b.vocalBandRatio) +
            2.0f * sq(a.rmsEnergy - b.rmsEnergy) +
            1.8f * sq(a.onsetRate - b.onsetRate) +
            1.4f * sq(a.bassRatio - b.bassRatio) +
            1.0f * sq(a.zeroCrossingRate - b.zeroCrossingRate) +
            0.9f * sq(a.dynamicRange - b.dynamicRange)
        val normalizedDist = sqrt(weightedSq / 9.5f).coerceIn(0f, 1f)
        return (1f - normalizedDist * 1.45f).coerceIn(0f, 1f)
    }

    private fun sq(x: Float): Float = x * x

    /**
     * Exposes the detected offline emotional feel + vocal texture summary for UI display.
     */
    fun describeSeedFeel(
        seedSong: Song,
        lyricText: String? = null,
        audioSignature: SonicAudioSignature? = null
    ): String? {
        val mood = buildMoodProfile(seedSong, lyricText, audioSignature).dominantMood?.displayLabel
        val audioFeel = audioSignature?.feelLabel
        return when {
            mood != null && audioFeel != null -> "$mood • $audioFeel"
            mood != null -> mood
            audioFeel != null -> audioFeel
            else -> null
        }
    }

    private fun ensureAudioSigCacheLoaded(context: Context) {
        if (isAudioSigLoaded) return
        synchronized(audioSignatureCache) {
            if (isAudioSigLoaded) return
            isAudioSigLoaded = true
            try {
                val prefs = context.applicationContext.getSharedPreferences(AUDIO_SIG_PREFS, Context.MODE_PRIVATE)
                for ((k, v) in prefs.all) {
                    val str = v as? String ?: continue
                    SonicAudioSignature.fromCompactString(str)?.let { audioSignatureCache[k] = it }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun audioSigCacheKey(song: Song): String = "${song.id}|${song.durationMs}|${song.path.hashCode()}"

    /**
     * Extracts a lightweight, 100% offline vocal-band & acoustic texture fingerprint using
     * Android's built-in MediaExtractor + MediaCodec across 3 short mid-song windows.
     * Results are cached in memory and SharedPreferences so repeat opens take ~0ms.
     */
    fun extractOrGetAudioSignature(context: Context, song: Song): SonicAudioSignature? {
        if (song.path.isBlank() && song.contentUriString.isBlank()) return null
        ensureAudioSigCacheLoaded(context)
        val cacheKey = audioSigCacheKey(song)
        audioSignatureCache[cacheKey]?.let { return it }

        val computed = computeOfflineAudioSignature(context, song) ?: return null
        audioSignatureCache[cacheKey] = computed
        try {
            val prefs = context.applicationContext.getSharedPreferences(AUDIO_SIG_PREFS, Context.MODE_PRIVATE)
            prefs.edit().putString(cacheKey, computed.toCompactString()).apply()
        } catch (_: Throwable) {}
        return computed
    }

    private fun computeOfflineAudioSignature(context: Context, song: Song): SonicAudioSignature? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            val localFile = song.path.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.canRead() }
            if (localFile != null) {
                extractor.setDataSource(localFile.absolutePath)
            } else if (song.contentUriString.isNotBlank()) {
                extractor.setDataSource(context.applicationContext, Uri.parse(song.contentUriString), null)
            } else {
                return null
            }

            var audioTrackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFmt = extractor.getTrackFormat(i)
                val mime = trackFmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    format = trackFmt
                    break
                }
            }
            if (audioTrackIdx < 0 || format == null) return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = (if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44_100).coerceIn(8_000, 192_000)
            val channels = (if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2).coerceIn(1, 8)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                song.durationMs.coerceAtLeast(10_000L) * 1000L
            }

            extractor.selectTrack(audioTrackIdx)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // Single-pole IIR coefficients separating bass (<250Hz) and core vocal band (300Hz..3.4kHz)
            val dt = 1.0 / sampleRate.toDouble()
            val alphaLow250 = (dt / (1.0 / (2.0 * Math.PI * 250.0) + dt)).toFloat()
            val alphaLow3400 = (dt / (1.0 / (2.0 * Math.PI * 3400.0) + dt)).toFloat()

            var low250 = 0f
            var low3400 = 0f
            var prevSample = 0f

            var totalSamples = 0L
            var sumSq = 0.0
            var sumSqBass = 0.0
            var sumSqVocal = 0.0
            var peakAbs = 0f
            var zeroCrossings = 0L
            var prevBlockRms = 0f
            var onsetSum = 0.0
            var blockCount = 0L

            val bufferInfo = MediaCodec.BufferInfo()
            val windowFractions = floatArrayOf(0.22f, 0.50f, 0.76f)
            val maxSamplesPerWindow = (sampleRate * 1.2f).toInt().coerceAtMost(56_000)

            for (frac in windowFractions) {
                val seekUs = (durationUs * frac).toLong().coerceAtLeast(0L)
                extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                codec.flush()

                var windowSamples = 0
                var sawEos = false
                var attempts = 0
                while (windowSamples < maxSamplesPerWindow && !sawEos && attempts < 70) {
                    attempts++
                    val inIdx = codec.dequeueInputBuffer(4_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 4_000L)
                    if (outIdx >= 0) {
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            sawEos = true
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size >= channels * 2) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val frames = shortBuf.remaining() / channels

                            var blockSq = 0.0
                            var blockN = 0
                            // Stride by 2 samples on high-SR audio to keep decode analysis ultra-fast
                            val step = if (sampleRate >= 44_100) 2 else 1
                            var f = 0
                            while (f < frames && windowSamples < maxSamplesPerWindow) {
                                val mono = shortBuf.get(f * channels) / 32768f
                                low250 += alphaLow250 * (mono - low250)
                                low3400 += alphaLow3400 * (mono - low3400)
                                val vocalBand = low3400 - low250

                                val absM = abs(mono)
                                if (absM > peakAbs) peakAbs = absM
                                sumSq += mono * mono
                                sumSqBass += low250 * low250
                                sumSqVocal += vocalBand * vocalBand
                                blockSq += mono * mono
                                blockN++

                                if ((mono >= 0f && prevSample < 0f) || (mono < 0f && prevSample >= 0f)) {
                                    zeroCrossings++
                                }
                                prevSample = mono
                                totalSamples++
                                windowSamples++
                                f += step
                            }

                            if (blockN > 0) {
                                val blockRms = sqrt(blockSq / blockN).toFloat()
                                val diff = (blockRms - prevBlockRms).coerceAtLeast(0f)
                                if (blockCount > 0 && diff > 0.025f) {
                                    onsetSum += (diff / 0.25f).coerceAtMost(1f)
                                }
                                prevBlockRms = blockRms
                                blockCount++
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        continue
                    }
                }
            }

            if (totalSamples < 512L) return null
            val rms = sqrt(sumSq / totalSamples).toFloat().coerceIn(0f, 1f)
            val normEnergy = (rms / 0.36f).coerceIn(0f, 1f)
            val crest = if (rms > 1e-4f) (peakAbs / rms) else 1f
            val dynamicRange = ((crest - 1.5f) / 6.5f).coerceIn(0f, 1f)
            val zcr = ((zeroCrossings.toFloat() / totalSamples.toFloat()) / 0.24f).coerceIn(0f, 1f)
            val bassRatio = (sqrt(sumSqBass / (sumSq + 1e-9)).toFloat()).coerceIn(0f, 1f)
            val vocalRatio = (sqrt(sumSqVocal / (sumSq + 1e-9)).toFloat()).coerceIn(0f, 1f)
            val onsetRate = if (blockCount > 1L) ((onsetSum / blockCount).toFloat() * 4.5f).coerceIn(0f, 1f) else 0f

            SonicAudioSignature(
                rmsEnergy = normEnergy,
                dynamicRange = dynamicRange,
                zeroCrossingRate = zcr,
                vocalBandRatio = vocalRatio,
                bassRatio = bassRatio,
                onsetRate = onsetRate
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Generates a curated "Sonic DNA" radio queue from [candidateSongs] seeded by [seedSong].
     * Combines 100% offline mood/emotion similarity (from local/cached lyrics + title/genre cues),
     * offline vocal-band & acoustic texture fingerprints (via MediaCodec when provided),
     * canonical Artist/Collaborator alias affinity, meaningful Genre, Era, and Pacing —
     * requiring zero API keys and zero internet access.
     */
    fun buildSonicDnaRadioQueue(
        seedSong: Song,
        candidateSongs: List<Song>,
        maxTracks: Int = 25,
        lyricsBySongId: Map<Long, String> = emptyMap(),
        audioSignaturesBySongId: Map<Long, SonicAudioSignature> = emptyMap()
    ): List<SonicDnaMatch> {
        if (candidateSongs.isEmpty() || maxTracks <= 0) {
            return listOf(SonicDnaMatch(seedSong, 100, "Seed Track"))
        }

        val seedArtists = extractArtistTokens(seedSong.displayArtist)
        val seedPrimaryArtistKey = ArtistUtils.normalizeArtistKey(ArtistUtils.primaryArtist(seedSong.displayArtist))
        val seedFullArtistKey = ArtistUtils.normalizeArtistKey(seedSong.displayArtist)
        val seedGenres = extractGenreTokens(seedSong.genre)
        val seedGenreClean = cleanGenreDisplay(seedSong.genre)?.lowercase(Locale.ROOT).orEmpty()
        val seedYear = seedSong.year?.takeIf { it in 1900..2100 }
        val seedAlbum = seedSong.displayAlbum.trim().lowercase(Locale.ROOT)
            .takeIf { it.isNotBlank() && it != "unknown album" && it != "<unknown>" }
        val seedFolder = parentFolderKey(seedSong.path)
        val seedDuration = seedSong.durationMs.coerceAtLeast(1L)

        val seedAudio = audioSignaturesBySongId[seedSong.id]
        val seedLyricText = lyricsBySongId[seedSong.id]
        val seedMood = buildMoodProfile(seedSong, seedLyricText, seedAudio)
        val seedLang = detectTrackLanguageFamily(seedSong, seedLyricText)
        val seedLyricTokens = extractDistinctLyricTokens(seedLyricText)

        val scoredCandidates = ArrayList<SonicDnaMatch>(candidateSongs.size)
        val seenKeys = HashSet<String>(candidateSongs.size)
        seenKeys.add("${seedSong.id}|${seedSong.path}")

        for (candidate in candidateSongs) {
            val candKey = "${candidate.id}|${candidate.path}"
            if (candidate.id == seedSong.id || (candidate.path.isNotBlank() && candidate.path == seedSong.path) || !seenKeys.add(candKey)) {
                continue
            }

            var rawScore = 6
            val reasons = ArrayList<String>(4)
            var matchedArtistCount = 0

            val candAudio = audioSignaturesBySongId[candidate.id]
            val candLyricText = lyricsBySongId[candidate.id]
            val candMood = buildMoodProfile(candidate, candLyricText, candAudio)
            val candLang = detectTrackLanguageFamily(candidate, candLyricText)

            // 1. Emotional / Lyric Mood Feel (up to 36 pts — matches Love ↔ Love, Sad ↔ Sad across artists!)
            if (seedMood.dominantMood != null && candMood.dominantMood != null) {
                val sim = cosineSimilarity(seedMood.weights, candMood.weights)
                if (seedMood.dominantMood == candMood.dominantMood) {
                    val moodPts = (24f + sim * 12f).toInt()
                    rawScore += moodPts
                    reasons.add(candMood.dominantMood.displayLabel)
                } else if (sim >= 0.45f) {
                    rawScore += (sim * 20f).toInt()
                    reasons.add("${candMood.dominantMood.shortLabel} Blend")
                } else {
                    // Explicit mood clash (e.g. Sad ballad vs High-Energy party anthem) gently penalized
                    rawScore -= 6
                }
            } else if (seedMood.dominantMood != null && candMood.confidence > 0.1f) {
                val sim = cosineSimilarity(seedMood.weights, candMood.weights)
                if (sim >= 0.50f) {
                    rawScore += (sim * 18f).toInt()
                    reasons.add(seedMood.dominantMood.displayLabel)
                }
            }

            // 1b. Language / Script Family & Poetic Lyric Theme Affinity (up to +14 pts)
            if (seedLang != TrackLanguageFamily.OTHER && candLang != TrackLanguageFamily.OTHER) {
                if (seedLang == candLang) {
                    rawScore += 8
                } else {
                    rawScore -= 3
                }
            }
            if (seedLyricTokens.isNotEmpty() && !candLyricText.isNullOrBlank()) {
                val candTokens = extractDistinctLyricTokens(candLyricText)
                if (candTokens.isNotEmpty()) {
                    val overlap = seedLyricTokens.count { it in candTokens }
                    if (overlap >= 3) {
                        val unionSize = (seedLyricTokens.size + candTokens.size - overlap).coerceAtLeast(1)
                        val bonus = ((overlap.toFloat() / unionSize.toFloat()) * 28f).toInt().coerceIn(2, 8)
                        rawScore += bonus
                        if (reasons.size < 2 && overlap >= 5) reasons.add("Shared Theme")
                    }
                }
            }

            // 2. Offline Acoustic & Vocal Texture Similarity (up to 32 pts)
            if (seedAudio != null && candAudio != null) {
                val audioSim = acousticSimilarity(seedAudio, candAudio)
                rawScore += (audioSim * 32f).toInt()
                if (audioSim >= 0.72f) {
                    reasons.add(
                        if (abs(seedAudio.vocalBandRatio - candAudio.vocalBandRatio) <= 0.10f) {
                            "Similar Vocal"
                        } else {
                            "Similar Sound"
                        }
                    )
                }
            }

            // 3. Canonical Artist & Collaborator Affinity (up to 28 pts when mood/audio aren't available, balanced so feel wins!)
            val hasRichMoodOrAudio = (seedMood.dominantMood != null && candMood.dominantMood != null) ||
                (seedAudio != null && candAudio != null)
            val candFullArtistKey = ArtistUtils.normalizeArtistKey(candidate.displayArtist)
            val candPrimaryArtistKey = ArtistUtils.normalizeArtistKey(ArtistUtils.primaryArtist(candidate.displayArtist))
            val candArtists = extractArtistTokens(candidate.displayArtist)
            val exactSameArtist = seedFullArtistKey.isNotEmpty() && seedFullArtistKey == candFullArtistKey && !ArtistUtils.isUnknownArtist(candidate.displayArtist)
            val primaryAliasMatch = !exactSameArtist && seedPrimaryArtistKey.isNotEmpty() &&
                seedPrimaryArtistKey == candPrimaryArtistKey && !ArtistUtils.isUnknownArtist(candidate.displayArtist)
            val sharedTokenCount = if (seedArtists.isNotEmpty() && candArtists.isNotEmpty()) {
                candArtists.count { candTok ->
                    seedArtists.any { seedTok ->
                        candTok == seedTok || ArtistUtils.areArtistsEquivalent(candTok, seedTok)
                    }
                }
            } else 0
            matchedArtistCount = sharedTokenCount

            val artistScale = if (hasRichMoodOrAudio) 0.58f else 1.0f
            when {
                exactSameArtist -> {
                    rawScore += (34f * artistScale).toInt()
                    reasons.add("Same Artist")
                }
                primaryAliasMatch -> {
                    rawScore += (30f * artistScale).toInt()
                    reasons.add("Same Artist")
                }
                sharedTokenCount >= 2 -> {
                    rawScore += (26f * artistScale).toInt()
                    reasons.add("$sharedTokenCount Shared Artists")
                }
                sharedTokenCount == 1 -> {
                    rawScore += (22f * artistScale).toInt()
                    reasons.add("Shared Artist")
                }
            }

            // 4. Meaningful Genre & Style Affinity (up to 16 pts, ignoring generic "Music" tags)
            val candGenreDisplay = cleanGenreDisplay(candidate.genre)
            val candGenreClean = candGenreDisplay?.lowercase(Locale.ROOT).orEmpty()
            val candGenres = extractGenreTokens(candidate.genre)
            if (seedGenreClean.isNotEmpty() && seedGenreClean == candGenreClean) {
                rawScore += 16
                reasons.add(candGenreDisplay ?: "Same Genre")
            } else if (seedGenres.isNotEmpty() && candGenres.any { it in seedGenres }) {
                rawScore += 10
                reasons.add(candGenreDisplay ?: "Genre Vibe")
            }

            // 5. Album & Folder Context (gentle tiebreaker so matching feel across albums shines)
            val candAlbum = candidate.displayAlbum.trim().lowercase(Locale.ROOT)
                .takeIf { it.isNotBlank() && it != "unknown album" && it != "<unknown>" }
            if (seedAlbum != null && seedAlbum == candAlbum) {
                rawScore += if (hasRichMoodOrAudio) 6 else 10
                if ("Same Album" !in reasons && reasons.size < 2) reasons.add("Same Album")
            } else if (seedFolder.isNotEmpty() && seedFolder == parentFolderKey(candidate.path)) {
                rawScore += 4
                if (reasons.isEmpty()) reasons.add("Same Collection")
            }

            // 6. Era / Release Year Proximity (up to 8 pts)
            val candYear = candidate.year?.takeIf { it in 1900..2100 }
            if (seedYear != null && candYear != null) {
                val yearDiff = abs(seedYear - candYear)
                when {
                    yearDiff <= 2 -> {
                        rawScore += 8
                        if (reasons.size < 2) reasons.add("$candYear Era")
                    }
                    yearDiff <= 5 -> {
                        rawScore += 5
                        if (reasons.isEmpty()) reasons.add("$candYear Era")
                    }
                    (seedYear / 10) == (candYear / 10) -> rawScore += 3
                }
            }

            // 7. Duration & Structural Pacing Profile (up to 6 pts)
            val durDiffSec = abs(seedDuration - candidate.durationMs) / 1000L
            when {
                durDiffSec <= 20L -> rawScore += 6
                durDiffSec <= 45L -> rawScore += 4
                durDiffSec <= 90L -> rawScore += 2
            }

            // 8. Listener Affinity Bonus (up to 4 pts)
            if (candidate.isFavorite) rawScore += 2
            if (candidate.playCount > 0) rawScore += 2

            val normalizedScore = rawScore.coerceIn(10, 99)
            val summaryReason = when {
                reasons.isNotEmpty() -> reasons.take(2).joinToString(" • ")
                matchedArtistCount > 0 -> "Shared Artist"
                durDiffSec <= 30L -> "Similar Pacing"
                else -> "Library Discovery"
            }

            scoredCandidates.add(
                SonicDnaMatch(
                    song = candidate,
                    score = normalizedScore,
                    matchReason = summaryReason
                )
            )
        }

        // Sort highest score first, breaking ties by favorites, play count, and title
        scoredCandidates.sortWith(
            compareByDescending<SonicDnaMatch> { it.score }
                .thenByDescending { it.song.isFavorite }
                .thenByDescending { it.song.playCount }
                .thenBy { it.song.displayTitle }
        )

        // Assemble final radio queue starting with seedSong, keeping variety across artists
        val result = ArrayList<SonicDnaMatch>(maxTracks.coerceAtMost(scoredCandidates.size + 1))
        result.add(SonicDnaMatch(seedSong, 100, "Radio Seed"))

        val remaining = scoredCandidates.toMutableList()
        var lastArtist = seedPrimaryArtistKey
        var consecutiveSameArtist = 1
        var lastAlbum = seedAlbum.orEmpty()
        var consecutiveSameAlbum = if (lastAlbum.isNotEmpty()) 1 else 0

        while (result.size < maxTracks && remaining.isNotEmpty()) {
            val nextIdx = remaining.indexOfFirst { match ->
                val art = ArtistUtils.normalizeArtistKey(ArtistUtils.primaryArtist(match.song.displayArtist))
                val alb = match.song.displayAlbum.trim().lowercase(Locale.ROOT)
                val artistOk = !(art.isNotEmpty() && art == lastArtist && consecutiveSameArtist >= 2)
                val albumOk = !(alb.isNotEmpty() && alb != "unknown album" && alb == lastAlbum && consecutiveSameAlbum >= 2)
                artistOk && albumOk
            }.let { strictIdx ->
                if (strictIdx >= 0) strictIdx else remaining.indexOfFirst { match ->
                    val art = ArtistUtils.normalizeArtistKey(ArtistUtils.primaryArtist(match.song.displayArtist))
                    !(art.isNotEmpty() && art == lastArtist && consecutiveSameArtist >= 2)
                }.let { if (it >= 0) it else 0 }
            }

            val chosen = remaining.removeAt(nextIdx)
            val chosenArtist = ArtistUtils.normalizeArtistKey(ArtistUtils.primaryArtist(chosen.song.displayArtist))
            val chosenAlbum = chosen.song.displayAlbum.trim().lowercase(Locale.ROOT)
            if (chosenArtist.isNotEmpty() && chosenArtist == lastArtist) {
                consecutiveSameArtist++
            } else {
                lastArtist = chosenArtist
                consecutiveSameArtist = 1
            }
            if (chosenAlbum.isNotEmpty() && chosenAlbum != "unknown album" && chosenAlbum == lastAlbum) {
                consecutiveSameAlbum++
            } else {
                lastAlbum = chosenAlbum
                consecutiveSameAlbum = if (chosenAlbum.isNotEmpty() && chosenAlbum != "unknown album") 1 else 0
            }
            result.add(chosen)
        }

        return result
    }

    // --- True Acoustic Waveform Envelope Generator ---

    fun getWaveformEnvelope(song: Song?, barCount: Int = 52): FloatArray {
        if (song == null || barCount <= 0) return FloatArray(0)
        synchronized(waveformCache) {
            waveformCache.get(song.id)?.let { cached ->
                if (cached.size == barCount) return cached
            }
        }

        val generated = computeAcousticEnvelope(song, barCount)
        if (song.id > 0L) {
            synchronized(waveformCache) {
                waveformCache.put(song.id, generated)
            }
        }
        return generated
    }

    private fun computeAcousticEnvelope(song: Song, barCount: Int): FloatArray {
        val result = FloatArray(barCount)
        var sampledFromBytes = false

        // Attempt ultra-fast sparse byte-energy sampling from the audio file middle payload (skipping ID3 headers)
        if (song.path.isNotBlank()) {
            try {
                val file = File(song.path)
                if (file.exists() && file.length() > 65536L) {
                    RandomAccessFile(file, "r").use { raf ->
                        val len = file.length()
                        val startOffset = (len * 0.08).toLong()
                        val usableSpan = (len * 0.84).toLong().coerceAtLeast(barCount * 256L)
                        val step = usableSpan / barCount
                        val sampleBuf = ByteArray(128)

                        for (i in 0 until barCount) {
                            val seekPos = (startOffset + i * step).coerceAtMost(len - sampleBuf.size)
                            raf.seek(seekPos)
                            val read = raf.read(sampleBuf)
                            if (read > 0) {
                                var energySum = 0L
                                for (bIdx in 0 until read) {
                                    val centered = abs((sampleBuf[bIdx].toInt() and 0xFF) - 128)
                                    energySum += centered
                                }
                                val avgEnergy = (energySum.toFloat() / (read * 64f)).coerceIn(0f, 1f)
                                val arch = sin((i.toFloat() / (barCount - 1).coerceAtLeast(1)) * Math.PI).toFloat()
                                result[i] = (0.18f + avgEnergy * 0.56f + arch * 0.24f).coerceIn(0.16f, 0.96f)
                            }
                        }
                        sampledFromBytes = true
                    }
                }
            } catch (_: Throwable) {
                sampledFromBytes = false
            }
        }

        if (!sampledFromBytes) {
            val seed = (song.id xor song.displayTitle.hashCode().toLong() xor song.durationMs).toInt()
            for (i in 0 until barCount) {
                val norm = i.toFloat() / (barCount - 1).coerceAtLeast(1).toFloat()
                val macroArch = sin(norm * Math.PI).toFloat()
                val harmonic1 = abs(sin((i * 0.63 + (seed and 0xFF) * 0.11)))
                val harmonic2 = abs(sin((i * 1.37 + ((seed ushr 8) and 0xFF) * 0.07)))
                val combined = (0.16f + 0.34f * macroArch + 0.30f * harmonic1.toFloat() + 0.20f * harmonic2.toFloat())
                result[i] = combined.coerceIn(0.16f, 0.96f)
            }
        }

        return result
    }
}
