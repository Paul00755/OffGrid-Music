package com.example.jam

import android.content.Context
import android.media.MediaExtractor
import android.net.Uri
import com.example.data.model.Song
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Builds a small, tag-independent signature from encoded audio frames. Only the digest is
 * shared with Jam peers; filenames and the full local library are never uploaded.
 */
object JamLibraryFingerprint {
    private const val PREFS_NAME = "jam_audio_fingerprints_v1"
    private const val NO_FINGERPRINT = "!"
    private const val MAX_SAMPLE_BYTES = 192 * 1024
    private const val SAMPLES_PER_WINDOW = 8

    suspend fun forSong(context: Context, song: Song): String? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cacheKey = cacheKey(song)
        prefs.getString(cacheKey, null)?.let { return@withContext it.takeUnless { value -> value == NO_FINGERPRINT } }
        val fingerprint = runCatching { extract(context, song) }.getOrNull()
        prefs.edit().putString(cacheKey, fingerprint ?: NO_FINGERPRINT).apply()
        fingerprint
    }

    fun cached(context: Context, song: Song): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(cacheKey(song), null)
            ?.takeUnless { it == NO_FINGERPRINT }

    private fun cacheKey(song: Song): String {
        val path = song.path.takeIf(String::isNotBlank)
        val file = path?.let(::File)?.takeIf(File::isFile)
        val source = path ?: song.contentUriString.ifBlank { song.id.toString() }
        val identity = "$source|${song.durationMs}|${file?.length() ?: -1L}|${file?.lastModified() ?: 0L}"
        return "song_${sha256(identity)}"
    }

    private fun extract(context: Context, song: Song): String? {
        if (song.durationMs <= 0L) return null
        val extractor = MediaExtractor()
        try {
            val file = song.path.takeIf(String::isNotBlank)?.let(::File)?.takeIf(File::isFile)
            if (file != null) extractor.setDataSource(file.absolutePath)
            else {
                val uri: Uri = song.contentUri
                if (uri == Uri.EMPTY) return null
                extractor.setDataSource(context, uri, null)
            }

            val audioTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME)
                    ?.startsWith("audio/", ignoreCase = true) == true
            } ?: return null
            extractor.selectTrack(audioTrack)

            val durationMs = song.durationMs.coerceAtLeast(1L)
            val windowsMs = listOf(800L, durationMs / 3L, (durationMs * 2L) / 3L).distinct()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteBuffer.allocate(MAX_SAMPLE_BYTES)
            var totalBytes = 0
            windowsMs.forEachIndexed { windowIndex, targetMs ->
                extractor.seekTo(targetMs.coerceAtLeast(0L) * 1_000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                digest.update("window:$windowIndex".toByteArray(Charsets.UTF_8))
                var framesRead = 0
                while (framesRead < SAMPLES_PER_WINDOW) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size <= 0) break
                    digest.update(buffer.array(), 0, size)
                    totalBytes += size
                    framesRead++
                    if (!extractor.advance()) break
                }
            }
            if (totalBytes < 4_096) return null
            return "af1:${digest.digest().joinToString("") { "%02x".format(it) }}"
        } finally {
            runCatching { extractor.release() }
        }
    }
}

/**
 * Computes two half-step overlapping bucket labels for [durationMs] with width [windowMs].
 * Any two durations within ±(windowMs / 2) ALWAYS share at least one bucket label, using
 * only 2 keys instead of 3 (saving 33% of Firestore index budget while widening tolerance).
 */
internal fun dualDurationBuckets(durationMs: Long, windowMs: Long): List<String> {
    val safeDur = durationMs.coerceAtLeast(0L)
    val safeWin = windowMs.coerceAtLeast(1_000L)
    val half = safeWin / 2L
    val b0 = safeDur / safeWin
    val b1 = (safeDur + half) / safeWin
    return listOf("a:$b0", "b:$b1")
}

/**
 * Multi-signal, budget-efficient cross-device matching keys (typically 6–9 keys/song so
 * 2,500+ song libraries never hit the 20,000-key Firestore cap):
 * 1. Audio-frame hash (`audio:`) — tag-independent byte-level audio identity
 * 2. Phonetic core title + ±3.0s duration (`pt:`) — handles watermarks, subtitles, bitrates,
 *    and transliteration differences (e.g. Aasa Kooda == Asa Kuda, Aadungada == Adungada)
 * 3. Phonetic core title + artist (sorted or primary) + ±5.0s duration (`pa:`) — handles
 *    swapped artists and larger intro/outro duration gaps across MP3/M4A/FLAC encodes
 * 4. Non-title Album + ±2.0s duration (`ad:`) — matches tracks from the same movie/album
 *    even when titles use different scripts (e.g. Tamil Unicode vs English) or generic tags
 * 5. Filename-derived phonetic title + ±3.0s duration (`fn:`) — recovers tracks with blank/corrupt ID3 titles
 */
fun jamLibraryMatchKeys(
    track: JamTrack,
    audioFingerprint: String?,
    sessionSalt: String,
    sourcePath: String? = null
): List<String> {
    val keys = LinkedHashSet<String>()
    audioFingerprint?.takeIf(String::isNotBlank)?.let {
        keys += "audio:${sha256("$sessionSalt\u001f$it")}"
    }
    if (track.durationMs <= 0L) return keys.toList()

    val coreTitle = extractCoreJamTitle(track.title)
    val phoneticTitle = phoneticJamNormalize(coreTitle)
    val compactPhoneticTitle = phoneticTitle.replace(" ", "")

    val artistTokens = extractJamArtistTokens(track.artist)
    val phoneticArtists = artistTokens.map(::phoneticJamNormalize).filter { it.length >= 2 }.distinct()
    val sortedPhoneticArtist = phoneticArtists.sorted().joinToString(" ")
    val primaryPhoneticArtist = phoneticArtists.firstOrNull().orEmpty()

    val cleanAlbum = extractCoreJamTitle(track.album)
    val phoneticAlbum = phoneticJamNormalize(cleanAlbum)
    val albumUsable = phoneticAlbum.length >= 4 && !isGenericJamAlbum(cleanAlbum)

    // Tier 1 (Primary metadata): Phonetic core title + ±3.0s duration (2 keys)
    if (compactPhoneticTitle.length >= 3) {
        for (bucket in dualDurationBuckets(track.durationMs, windowMs = 6_000L)) {
            keys += "meta:${sha256("$sessionSalt\u001fpt:$compactPhoneticTitle\u001f$bucket")}"
        }
    }

    // Tier 2 (Wide ±5.0s duration): Phonetic core title + artist (2–4 keys)
    if (compactPhoneticTitle.length >= 3 && (sortedPhoneticArtist.isNotBlank() || primaryPhoneticArtist.isNotBlank())) {
        val wideBuckets = dualDurationBuckets(track.durationMs, windowMs = 10_000L)
        if (sortedPhoneticArtist.isNotBlank()) {
            for (bucket in wideBuckets) {
                keys += "meta:${sha256("$sessionSalt\u001fpa:$compactPhoneticTitle\u001f$sortedPhoneticArtist\u001f$bucket")}"
            }
        }
        if (primaryPhoneticArtist.isNotBlank() && primaryPhoneticArtist != sortedPhoneticArtist) {
            for (bucket in wideBuckets) {
                keys += "meta:${sha256("$sessionSalt\u001fpp:$compactPhoneticTitle\u001f$primaryPhoneticArtist\u001f$bucket")}"
            }
        }
    }

    // Tier 3 (Non-title signal): Album + tight ±2.0s duration (2 keys)
    // Matches tracks even when title is in Tamil/Hindi script on one phone and English on the other
    if (albumUsable && track.durationMs >= 45_000L) {
        val compactAlbum = phoneticAlbum.replace(" ", "")
        for (bucket in dualDurationBuckets(track.durationMs, windowMs = 4_000L)) {
            keys += "meta:${sha256("$sessionSalt\u001fad:$compactAlbum\u001f$bucket")}"
        }
    }

    // Tier 4 (Filename fallback): If audio filename yields a cleaner/distinct core title
    val filenameTitle = sourcePath?.takeIf(String::isNotBlank)?.let(::extractFilenameFallbackTitle).orEmpty()
    val filenamePhonetic = phoneticJamNormalize(filenameTitle).replace(" ", "")
    if (filenamePhonetic.length >= 4 && filenamePhonetic != compactPhoneticTitle) {
        for (bucket in dualDurationBuckets(track.durationMs, windowMs = 6_000L)) {
            keys += "meta:${sha256("$sessionSalt\u001fpt:$filenamePhonetic\u001f$bucket")}"
        }
    }

    return keys.toList()
}

/**
 * Interleaves match keys round-robin by tier across ALL songs in the library before enforcing
 * [maxKeys], ensuring 100% of songs receive their highest-signal keys even in huge libraries
 * (instead of truncating the tail of the song list when `songs * keysPerSong > maxKeys`).
 */
internal fun interleaveMatchKeysByTier(
    perSongKeys: List<List<String>>,
    maxKeys: Int
): List<String> {
    if (perSongKeys.isEmpty() || maxKeys <= 0) return emptyList()
    val result = LinkedHashSet<String>(minOf(maxKeys, perSongKeys.size * 6))
    val maxTierDepth = perSongKeys.maxOfOrNull { it.size } ?: 0
    for (tier in 0 until maxTierDepth) {
        for (songKeys in perSongKeys) {
            if (tier < songKeys.size) {
                result.add(songKeys[tier])
                if (result.size >= maxKeys) return result.toList()
            }
        }
    }
    return result.toList()
}

private val jamSiteWatermarkRegex = Regex(
    "(?i)\\b(masstamilan|massstamilan|pagalworld|isaimini|starmusiq|kuttyweb|mp3juices|pendujatt|djpunjab|mrjatt|songspk|sensongs|naasongs|jiosaavn|spotify|wynk|gaana|tamildada|tamilprint|wapking|downloadming|djmaza|songsweb|tamilwire|raagtune|pagalnew|highresaudio|starmusiq1|tamilanda|isaitamil)\\b(?:\\.[a-z]{2,5})?"
)

private val jamDomainTldRegex = Regex("(?i)\\b[a-z0-9-]+\\.(fm|dev|com|org|net|in|co|cc|info|me|io|xyz|top|live|so|vip|pro)\\b")
private val jamTrackPrefixRegex = Regex("^\\s*(?:disc\\s*\\d+\\s*[-._)]\\s*)?\\d{1,3}\\s*[-._)]\\s+")
private val jamBracketNoiseRegex = Regex(
    "(?i)[(\\[](?:from\\s+[^)\\]]*|official[^)\\]]*|lyric[^)\\]]*|audio[^)\\]]*|video[^)\\]]*|full\\s+song[^)\\]]*|feat\\.?[^)\\]]*|ft\\.?[^)\\]]*|\\d{2,4}\\s*kbps[^)\\]]*|masstamilan[^)\\]]*|pagalworld[^)\\]]*|isaimini[^)\\]]*|starmusiq[^)\\]]*|original\\s+motion[^)\\]]*|remaster(?:ed)?[^)\\]]*|hd|4k|hq|mp3|flac|tamil|hindi|telugu|malayalam|kannada|ost|bgm|soundtrack)[)\\]]"
)
private val jamAnyBracketRegex = Regex("\\s*[(\\[][^)\\]]{2,60}[)\\]]")

private val removableTitleSuffixes = setOf(
    "audio", "video", "song", "songs", "lyrics", "lyric", "official", "full", "hd", "hq", "4k",
    "tamil", "telugu", "malayalam", "hindi", "english", "kannada", "mp3", "mp4", "aac", "flac",
    "wav", "m4a", "ogg", "remastered", "remaster", "version", "single", "original", "kbps",
    "fm", "dev", "com", "org", "net", "in", "indie", "masstamilan", "pagalworld", "isaimini",
    "starmusiq", "naasongs", "sensongs", "jiosaavn", "wynk", "gaana", "ost", "soundtrack",
    "motion", "picture", "from"
)

private val ignoredArtistTokens = setOf(
    "unknown", "artist", "unknown artist", "various", "various artists", "feat", "ft", "featuring",
    "and", "with", "masstamilan", "pagalworld", "isaimini", "starmusiq", "naasongs", "sensongs",
    "fm", "dev", "com", "org", "net", "in", "320kbps", "128kbps", "kbps", "mp3"
)

private val genericAlbumNames = setOf(
    "unknown", "unknown album", "single", "singles", "indie", "indie single", "music",
    "downloads", "download", "whatsapp audio", "audio", "songs", "my music", "default",
    "internal storage", "external storage", "mp3", "misc", "various"
)

internal fun isGenericJamAlbum(cleanAlbum: String): Boolean {
    val norm = cleanAlbum.trim().lowercase(Locale.ROOT)
    return norm.isBlank() || norm in genericAlbumNames || norm.contains("unknown")
}

internal fun extractCoreJamTitle(value: String): String {
    if (value.isBlank()) return ""
    val withoutPrefix = value.replace(jamTrackPrefixRegex, "")
    val withoutSites = withoutPrefix
        .replace(jamSiteWatermarkRegex, " ")
        .replace(jamDomainTldRegex, " ")
    // Strip movie/subtitle suffixes after " - ", " | ", " : " when the leading part is a real title
    val primarySegment = withoutSites
        .split(Regex("\\s+[-|:]\\s+"))
        .firstOrNull { seg -> normalizeJamMatchText(seg, stripTrailingTags = true).length >= 3 }
        ?: withoutSites
    val withoutNoiseBrackets = primarySegment.replace(jamBracketNoiseRegex, " ")
    val withoutAllBrackets = withoutNoiseBrackets.replace(jamAnyBracketRegex, " ")
    val preferred = normalizeJamMatchText(withoutAllBrackets, stripTrailingTags = true)
    if (preferred.length >= 3) return preferred
    val fallback = normalizeJamMatchText(withoutNoiseBrackets, stripTrailingTags = true)
    return fallback.ifBlank { normalizeJamMatchText(withoutSites, stripTrailingTags = true) }
}

internal fun extractFilenameFallbackTitle(path: String): String {
    val base = File(path).nameWithoutExtension.trim()
    if (base.isBlank()) return ""
    val cleaned = base
        .replace('_', ' ')
        .replace(jamTrackPrefixRegex, "")
        .replace(jamSiteWatermarkRegex, " ")
        .replace(jamDomainTldRegex, " ")
    // Many files are named "Artist - Song Title"; if there are 2 segments, try the cleaner title segment
    val parts = cleaned.split(Regex("\\s+-\\s+")).map { it.trim() }.filter { it.isNotBlank() }
    val candidate = when {
        parts.size >= 2 && parts[1].length >= 3 && !parts[1].matches(Regex("(?i)(320|128|192|256)?\\s*kbps.*")) -> parts[0]
        else -> cleaned
    }
    return extractCoreJamTitle(candidate)
}

/**
 * Phonetic transliteration normalizer designed for English & Indian-language romanized music tags
 * (Tamil, Hindi, Telugu, Malayalam, Kannada). Collapses common transliteration variations such as:
 * - doubled vowels/consonants: `aa->a`, `ee/ii->i`, `oo/uu->u`, `tt->t`, `nn->n`, `ll->l`, `ss->s`
 * - aspirated/regional digraphs: `th->t`, `dh->d`, `bh->b`, `gh->g`, `kh->k`, `ph->f`, `sh->s`, `zh->l`, `w->v`
 * - leading `ye/yi` -> `e/i` (`Yennai` == `Ennai`)
 */
internal fun phoneticJamNormalize(value: String): String {
    val norm = normalizeJamMatchText(value, stripTrailingTags = false)
    if (norm.isBlank()) return ""
    return norm.split(" ").mapNotNull { rawWord ->
        if (rawWord.isBlank()) return@mapNotNull null
        // Preserve non-Latin scripts (Tamil, Devanagari, etc.) intact
        if (rawWord.any { it.code > 127 }) return@mapNotNull rawWord
        var w = rawWord
            .replace(Regex("^ye"), "e")
            .replace(Regex("^yi"), "i")
            .replace("zh", "l")
            .replace("th", "t")
            .replace("dh", "d")
            .replace("bh", "b")
            .replace("gh", "g")
            .replace("kh", "k")
            .replace("ph", "f")
            .replace("sh", "s")
            .replace("ch", "c")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("ai", "a")
            .replace("ay", "a")
            .replace("ei", "e")
            .replace("w", "v")
            .replace(Regex("([a-z])\\1+"), "$1")
        // Drop trailing silent 'h' on words >= 4 chars (e.g. "kadhaleh" -> "kadale")
        if (w.length >= 4 && w.endsWith("h")) {
            w = w.dropLast(1)
        }
        w.takeIf { it.isNotBlank() }
    }.joinToString(" ")
}

internal fun jamTokenJaccard(a: String, b: String): Double {
    val setA = a.split(" ").filter { it.length >= 2 }.toSet()
    val setB = b.split(" ").filter { it.length >= 2 }.toSet()
    if (setA.isEmpty() || setB.isEmpty()) return 0.0
    val inter = setA.intersect(setB).size.toDouble()
    val union = setA.union(setB).size.toDouble()
    return if (union > 0.0) inter / union else 0.0
}

internal fun jamLevenshteinDistance(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    val prev = IntArray(b.length + 1) { it }
    val curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
        curr[0] = i
        val ca = a[i - 1]
        for (j in 1..b.length) {
            val cost = if (ca == b[j - 1]) 0 else 1
            curr[j] = minOf(
                curr[j - 1] + 1,
                prev[j] + 1,
                prev[j - 1] + cost
            )
        }
        System.arraycopy(curr, 0, prev, 0, prev.size)
    }
    return prev[b.length]
}

internal fun normalizeJamMatchTitle(value: String): String {
    val withoutPrefix = value.replace(jamTrackPrefixRegex, "")
    val withoutSites = withoutPrefix
        .replace(jamSiteWatermarkRegex, " ")
        .replace(jamDomainTldRegex, " ")
    val strippedBrackets = withoutSites.replace(jamBracketNoiseRegex, " ")
    val preferred = normalizeJamMatchText(strippedBrackets, stripTrailingTags = true)
    return preferred.ifBlank { normalizeJamMatchText(withoutSites, stripTrailingTags = true) }
}

internal fun normalizeJamMatchArtist(value: String): String {
    val cleaned = value
        .replace(jamSiteWatermarkRegex, " ")
        .replace(jamDomainTldRegex, " ")
    val normalized = normalizeJamMatchText(cleaned, stripTrailingTags = true)
    return if (normalized in ignoredArtistTokens) "" else normalized
}

internal fun extractJamArtistTokens(value: String): List<String> {
    val cleaned = value
        .replace(jamSiteWatermarkRegex, " ")
        .replace(jamDomainTldRegex, " ")
        .replace(Regex("(?i)\\b(feat\\.?|ft\\.?|featuring|with)\\b"), ",")
    val rawParts = cleaned.split(Regex("[,&;/+|]+"))
    val tokens = LinkedHashSet<String>()
    for (part in rawParts) {
        val norm = normalizeJamMatchText(part, stripTrailingTags = true)
        if (norm.isNotBlank() && norm !in ignoredArtistTokens && norm.length >= 2) {
            tokens += norm
        }
    }
    if (tokens.isEmpty()) {
        val whole = normalizeJamMatchArtist(value)
        if (whole.isNotBlank()) tokens += whole
    }
    return tokens.toList()
}

internal fun normalizeJamMatchText(value: String, stripTrailingTags: Boolean): String {
    val decomposed = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace(Regex("\\.(mp3|m4a|mp4|aac|flac|ogg|wav)$"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
    if (!stripTrailingTags || decomposed.isBlank()) return decomposed
    val tokens = decomposed.split(Regex("\\s+")).toMutableList()
    while (tokens.size > 1 && (tokens.last() in removableTitleSuffixes || tokens.last().matches(Regex("\\d{2,4}kbps")))) {
        tokens.removeAt(tokens.lastIndex)
    }
    return tokens.joinToString(" ")
}

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

data class JamSharedLibraryMatch(
    val song: Song,
    val track: JamTrack,
    val matchKey: String
)

data class JamLibraryIndexStatus(
    val localIndexedTracks: Int = 0,
    val localTotalTracks: Int = 0,
    val indexedParticipants: Int = 0,
    val participantCount: Int = 0,
    val isReady: Boolean = false,
    val error: String? = null
)

data class JamLibraryIndexSnapshot(
    val keysByUid: Map<String, Set<String>> = emptyMap(),
    val readyUids: Set<String> = emptySet()
)
