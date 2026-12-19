package com.example.util

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class ArtworkCandidate(
    val imageUrl: String,
    val title: String,
    val artist: String,
    val album: String,
    val source: String
)

object OnlineArtistImageFetcher {

    private val artistCache = ConcurrentHashMap<String, String>()
    private val negativeArtistCache = ConcurrentHashMap.newKeySet<String>()
    private val albumCache = ConcurrentHashMap<String, String>()
    private val negativeAlbumCache = ConcurrentHashMap.newKeySet<String>()

    private val songCache = ConcurrentHashMap<String, String>()
    private val negativeSongCache = ConcurrentHashMap.newKeySet<String>()

    private val GENERIC_ALBUM_OR_FOLDER_NAMES = setOf(
        "<unknown>", "unknown", "unknown album", "unknown artist",
        "download", "downloads", "music", "audio", "songs", "tracks", "single", "singles",
        "whatsapp audio", "telegram", "telegram audio", "ringtones", "recordings",
        "notifications", "alarms", "podcasts", "folder", "sdcard", "internal storage"
    )

    private fun isGenericAlbumOrFolder(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower.isBlank() || lower in GENERIC_ALBUM_OR_FOLDER_NAMES || lower.startsWith("track ") || lower.startsWith("audio_")
    }

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "feat", "ft", "official", "audio", "video", "lyrics", "song", "remix", "version"
    )

    private fun normalizeForMatch(raw: String): String {
        return raw.lowercase()
            .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun significantTokens(normalized: String): Set<String> {
        if (normalized.isBlank()) return emptySet()
        return normalized.split(' ')
            .map { it.trim() }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    /**
     * Validates that an online artwork candidate genuinely matches the requested song's metadata.
     * Rejects weak or unrelated results so a song is never assigned another track's artwork.
     */
    fun isValidArtworkMatch(
        requestedTitle: String,
        requestedArtist: String,
        requestedAlbum: String = "",
        candidateTitle: String,
        candidateArtist: String,
        candidateAlbum: String = ""
    ): Boolean {
        val reqTitle = normalizeForMatch(TagCleaner.cleanTitle(requestedTitle, ""))
        val candTitle = normalizeForMatch(candidateTitle)
        if (reqTitle.isBlank() || candTitle.isBlank()) return false

        val reqTitleTokens = significantTokens(reqTitle)
        val candTitleTokens = significantTokens(candTitle)

        val exactOrSubstringTitle = reqTitle == candTitle ||
            (reqTitle.length >= 4 && candTitle.contains(reqTitle)) ||
            (candTitle.length >= 4 && reqTitle.contains(candTitle))

        val sharedTitleTokens = reqTitleTokens.intersect(candTitleTokens)
        val titleTokenScore = if (reqTitleTokens.isNotEmpty() && candTitleTokens.isNotEmpty()) {
            sharedTitleTokens.size.toFloat() / minOf(reqTitleTokens.size, candTitleTokens.size).toFloat()
        } else 0f

        val titleMatches = exactOrSubstringTitle || (sharedTitleTokens.isNotEmpty() && titleTokenScore >= 0.6f)
        if (!titleMatches) return false

        val cleanArtistRaw = TagCleaner.cleanArtist(requestedArtist).let { if (isGenericAlbumOrFolder(it)) "" else it }
        val reqArtist = normalizeForMatch(cleanArtistRaw)
        val candArtist = normalizeForMatch(candidateArtist)

        if (reqArtist.isNotBlank() && candArtist.isNotBlank()) {
            val reqArtistTokens = significantTokens(reqArtist)
            val candArtistTokens = significantTokens(candArtist)
            val artistSubstring = reqArtist == candArtist ||
                (reqArtist.length >= 3 && candArtist.contains(reqArtist)) ||
                (candArtist.length >= 3 && reqArtist.contains(candArtist)) ||
                (candArtist.length >= 3 && reqTitle.contains(candArtist))
            val artistTokenOverlap = reqArtistTokens.isNotEmpty() && reqArtistTokens.intersect(candArtistTokens).isNotEmpty()

            if (!artistSubstring && !artistTokenOverlap) {
                val cleanAlbumRaw = TagCleaner.cleanAlbum(requestedAlbum).let { if (isGenericAlbumOrFolder(it)) "" else it }
                val reqAlbum = normalizeForMatch(cleanAlbumRaw)
                val candAlbum = normalizeForMatch(candidateAlbum)
                val albumMatches = reqAlbum.length >= 4 && candAlbum.length >= 4 &&
                    (reqAlbum == candAlbum || candAlbum.contains(reqAlbum) || reqAlbum.contains(candAlbum))
                if (!albumMatches) return false
            }
        }

        return true
    }

    suspend fun getSongArtworkUrl(
        context: Context,
        title: String,
        artist: String = "",
        album: String = "",
        preferUltraHd: Boolean = true,
        cacheEnabled: Boolean = true,
        songId: Long = 0L,
        filePath: String? = null
    ): String? {
        // 0. If this song has a manually edited cover, never override it with online artwork
        if (songId > 0L && ManualTagStore.isArtworkManuallyEdited(context, songId, filePath.orEmpty())) {
            val manualCover = ManualTagStore.getManualMetadata(context, songId, filePath.orEmpty())?.artworkUri
                ?: com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, songId, filePath)
            if (!manualCover.isNullOrBlank()) {
                return manualCover
            }
        }

        val identityKey = if (songId > 0L && !filePath.isNullOrBlank()) {
            com.example.ui.components.ArtworkResolutionCache.trackIdentity(songId, filePath)
        } else songId.toString()

        val needsHighResUpgrade = preferUltraHd && songId > 0L &&
            !com.example.ui.components.ArtworkResolutionCache.hasHighResArtwork(context, songId, filePath)

        // 1. Check the track-specific cache first (unless upgrading to high-res from a lower-res entry)
        if (songId > 0L && cacheEnabled && !needsHighResUpgrade) {
            val idPrefs = context.getSharedPreferences("song_artworks_online_cache_by_id", Context.MODE_PRIVATE)
            val savedById = idPrefs.getString(identityKey, null)
            if (!savedById.isNullOrBlank()) {
                return savedById
            }
        }

        val cleanTitle = TagCleaner.cleanTitle(title, "")
        val cleanArtist = TagCleaner.cleanArtist(artist).let { if (isGenericAlbumOrFolder(it)) "" else it }
        val cleanAlbum = TagCleaner.cleanAlbum(album).let { if (isGenericAlbumOrFolder(it)) "" else it }

        // Require a meaningful song title so unrelated tracks in the same folder never share a generic album cover
        if (cleanTitle.isBlank() || isGenericAlbumOrFolder(cleanTitle)) {
            return null
        }

        val resSuffix = if (preferUltraHd) "hd" else "std"
        val cacheKey = if (songId > 0L) {
            "${identityKey}_${cleanTitle}_${cleanArtist}_$resSuffix".lowercase().trim()
        } else {
            "${cleanTitle}_${cleanArtist}_${cleanAlbum}_$resSuffix".lowercase().trim()
        }
        val legacyCacheKey = if (songId > 0L) {
            "${identityKey}_${cleanTitle}_${cleanArtist}".lowercase().trim()
        } else {
            "${cleanTitle}_${cleanArtist}_$cleanAlbum".lowercase().trim()
        }

        if (cacheEnabled) {
            if (negativeSongCache.contains(cacheKey) || (songId > 0L && negativeSongCache.contains("song_$songId"))) return null
            songCache[cacheKey]?.let { return it }

            val prefs = context.getSharedPreferences("song_artworks_online_cache", Context.MODE_PRIVATE)
            val savedUrl = prefs.getString(cacheKey, null)
                ?: if (!preferUltraHd) prefs.getString(legacyCacheKey, null) else prefs.getString(legacyCacheKey, null)?.let { url ->
                    if (url.contains("500x500bb") || url.contains("600x600bb") || url.contains("100x100bb")) {
                        url.replace("500x500bb", "1000x1000bb")
                            .replace("600x600bb", "1000x1000bb")
                            .replace("100x100bb", "1000x1000bb")
                    } else if (url.startsWith("http")) url else null
                }
            if (!savedUrl.isNullOrBlank()) {
                songCache[cacheKey] = savedUrl
                if (songId > 0L) {
                    context.getSharedPreferences("song_artworks_online_cache_by_id", Context.MODE_PRIVATE)
                        .edit().putString(identityKey, savedUrl).apply()
                }
                return savedUrl
            }
        }

        return withContext(Dispatchers.IO) {
            try {
                // 1. Search Query optimization (strictly anchored on the song's own title)
                val queryTerm = when {
                    cleanTitle.isNotBlank() && cleanArtist.isNotBlank() -> "$cleanArtist $cleanTitle"
                    else -> cleanTitle
                }

                fun fetchItunes(term: String): String? {
                    var itunesConn: HttpURLConnection? = null
                    try {
                        val enc = URLEncoder.encode(term, "UTF-8")
                        val itunesTrackUrl = URL("https://itunes.apple.com/search?term=$enc&entity=song&limit=5")
                        itunesConn = itunesTrackUrl.openConnection() as HttpURLConnection
                        itunesConn.connectTimeout = 3500
                        itunesConn.readTimeout = 3500
                        if (itunesConn.responseCode == 200) {
                            val jsonStr = itunesConn.inputStream.bufferedReader().use { it.readText() }
                            val json = JSONObject(jsonStr)
                            val results = json.optJSONArray("results")
                            if (results != null && results.length() > 0) {
                                for (i in 0 until results.length()) {
                                    val item = results.getJSONObject(i)
                                    val candTitle = item.optString("trackName", "")
                                    val candArtist = item.optString("artistName", "")
                                    val candAlbum = item.optString("collectionName", "")
                                    if (!isValidArtworkMatch(cleanTitle, cleanArtist, cleanAlbum, candTitle, candArtist, candAlbum)) {
                                        continue
                                    }
                                    val pic = item.optString("artworkUrl100")
                                    if (pic.isNotBlank() && pic.startsWith("http")) {
                                        return pic.replace("100x100bb", "1000x1000bb")
                                    }
                                }
                            }
                        } else {
                            itunesConn.errorStream?.close()
                        }
                    } catch (_: Exception) {
                    } finally {
                        itunesConn?.disconnect()
                    }
                    return null
                }

                fun fetchDeezer(term: String): String? {
                    var deezerConn: HttpURLConnection? = null
                    try {
                        val enc = URLEncoder.encode(term, "UTF-8")
                        val deezerTrackUrl = URL("https://api.deezer.com/search/track?q=$enc")
                        deezerConn = deezerTrackUrl.openConnection() as HttpURLConnection
                        deezerConn.connectTimeout = 3500
                        deezerConn.readTimeout = 3500
                        deezerConn.requestMethod = "GET"
                        if (deezerConn.responseCode == 200) {
                            val jsonStr = deezerConn.inputStream.bufferedReader().use { it.readText() }
                            val json = JSONObject(jsonStr)
                            val data = json.optJSONArray("data")
                            if (data != null && data.length() > 0) {
                                for (i in 0 until minOf(data.length(), 5)) {
                                    val item = data.getJSONObject(i)
                                    val candTitle = item.optString("title", "")
                                    val candArtist = item.optJSONObject("artist")?.optString("name", "").orEmpty()
                                    val albumObj = item.optJSONObject("album")
                                    val candAlbum = albumObj?.optString("title", "").orEmpty()
                                    if (!isValidArtworkMatch(cleanTitle, cleanArtist, cleanAlbum, candTitle, candArtist, candAlbum)) {
                                        continue
                                    }
                                    if (albumObj != null) {
                                        val pic = albumObj.optString("cover_xl")
                                            .ifBlank { albumObj.optString("cover_big") }
                                            .ifBlank { albumObj.optString("cover_medium") }
                                        if (pic.isNotBlank() && pic.startsWith("http")) {
                                            return pic
                                        }
                                    }
                                }
                            }
                        } else {
                            deezerConn.errorStream?.close()
                        }
                    } catch (_: Exception) {
                    } finally {
                        deezerConn?.disconnect()
                    }
                    return null
                }

                // Step A: Search iTunes with primary term (Artist + Title or Title)
                var resolvedOnline = fetchItunes(queryTerm)

                // Step B: Search Deezer with primary term (Artist + Title or Title)
                if (resolvedOnline == null) {
                    resolvedOnline = fetchDeezer(queryTerm)
                }

                // Step C: Only if Artist + Title failed, try distinctive multi-word Title alone
                if (resolvedOnline == null && cleanArtist.isNotBlank() && cleanTitle.length > 8 && cleanTitle.contains(" ")) {
                    resolvedOnline = fetchItunes(cleanTitle) ?: fetchDeezer(cleanTitle)
                }

                if (!resolvedOnline.isNullOrBlank()) {
                    if (cacheEnabled) {
                        songCache[cacheKey] = resolvedOnline
                        context.getSharedPreferences("song_artworks_online_cache", Context.MODE_PRIVATE)
                            .edit().putString(cacheKey, resolvedOnline).apply()
                        if (songId > 0L) {
                            context.getSharedPreferences("song_artworks_online_cache_by_id", Context.MODE_PRIVATE)
                                .edit().putString(identityKey, resolvedOnline).apply()
                        }
                    }
                    return@withContext resolvedOnline
                }
            } catch (_: Exception) {}

            if (cacheEnabled) {
                negativeSongCache.add(cacheKey)
            }
            null
        }
    }

    fun updateSongMetadataCacheKeys(
        context: Context,
        songId: Long,
        newTitle: String,
        newArtist: String,
        newAlbum: String
    ) {
        if (songId <= 0L) return
        try {
            val idPrefs = context.getSharedPreferences("song_artworks_online_cache_by_id", Context.MODE_PRIVATE)
            val cachedUrl = idPrefs.getString(songId.toString(), null)
            if (!cachedUrl.isNullOrBlank()) {
                val cleanTitle = TagCleaner.cleanTitle(newTitle, "")
                val cleanArtist = TagCleaner.cleanArtist(newArtist).let { if (it.equals("Unknown Artist", ignoreCase = true)) "" else it }
                val cleanAlbum = TagCleaner.cleanAlbum(newAlbum).let { if (it.equals("Unknown Album", ignoreCase = true)) "" else it }
                val newKey = "${cleanTitle}_${cleanArtist}_$cleanAlbum".lowercase().trim()
                songCache[newKey] = cachedUrl
                context.getSharedPreferences("song_artworks_online_cache", Context.MODE_PRIVATE)
                    .edit().putString(newKey, cachedUrl).apply()
            }
        } catch (_: Exception) {}
    }

    data class ArtistAboutInfo(
        val artistName: String,
        val summary: String,
        val subtitle: String = "",
        val genres: List<String> = emptyList(),
        val imageUrl: String? = null,
        val sourceUrl: String? = null,
        val fanCount: Long = 0L,
        val albumCount: Int = 0,
        val isFallbackSummary: Boolean = false
    )

    internal data class AboutApiEndpoints(
        val wikipediaRestBaseUrl: String = "https://en.wikipedia.org/api/rest_v1/page/summary/",
        val wikipediaSearchApiUrl: String = "https://en.wikipedia.org/w/api.php",
        val deezerArtistSearchUrl: String = "https://api.deezer.com/search/artist",
        val itunesSearchUrl: String = "https://itunes.apple.com/search",
        val connectTimeoutMs: Int = DEFAULT_ABOUT_TIMEOUT_MS,
        val readTimeoutMs: Int = DEFAULT_ABOUT_TIMEOUT_MS
    )

    private data class DeezerArtistMatch(
        val canonicalName: String,
        val imageUrl: String?,
        val fanCount: Long,
        val albumCount: Int
    )

    private const val DEFAULT_ABOUT_TIMEOUT_MS = 2800
    private const val FALLBACK_BIO_MARKER = "is a featured artist in your music library"
    private const val USER_AGENT = "OffGridMusic/1.0 (Android Music Player)"

    private val artistAboutCache = ConcurrentHashMap<String, ArtistAboutInfo>()
    private val negativeArtistLookupTimestamp = ConcurrentHashMap<String, Long>()
    private val inFlightAboutRequests = ConcurrentHashMap<String, CompletableDeferred<ArtistAboutInfo?>>()
    private val inFlightForceAboutRequests = ConcurrentHashMap<String, CompletableDeferred<ArtistAboutInfo?>>()
    private const val NEGATIVE_RETRY_COOLDOWN_MS = 10 * 60 * 1000L

    @Volatile
    internal var aboutEndpointsOverride: AboutApiEndpoints? = null

    internal fun resetArtistCachesForTesting() {
        artistAboutCache.clear()
        artistCache.clear()
        negativeArtistLookupTimestamp.clear()
        inFlightAboutRequests.clear()
        inFlightForceAboutRequests.clear()
        aboutEndpointsOverride = null
    }

    private val HTML_TAG_REGEX = Regex("<[^>]*>")
    private val TRAILING_PARENS_REGEX = Regex("""\s*\([^)]*\)$""")
    private val MUSICAL_TITLE_DISAMBIGUATOR_REGEX = Regex(
        """\((?:musician|singer|composer|band|rapper|music director|songwriter|dj|record producer|vocalist|record label|musical group|duo)\)""",
        RegexOption.IGNORE_CASE
    )
    private val MUSICAL_KEYWORDS_REGEX = Regex(
        """\b(?:singers?|playback singers?|musicians?|composers?|music directors?|film scores?|soundtracks?|bands?|rappers?|songwriters?|record producers?|producers?|djs?|disc jockeys?|vocalists?|lyricists?|instrumentalists?|pianists?|guitarists?|violinists?|drummers?|conductors?|orchestras?|music|musical|albums?|recording artists?|discograph(?:y|ies))\b""",
        RegexOption.IGNORE_CASE
    )

    private fun looksMusical(text: String): Boolean {
        if (text.isBlank()) return false
        return MUSICAL_KEYWORDS_REGEX.containsMatchIn(text) ||
            MUSICAL_TITLE_DISAMBIGUATOR_REGEX.containsMatchIn(text)
    }

    private fun httpGetString(
        url: String,
        connectTimeoutMs: Int = DEFAULT_ABOUT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_ABOUT_TIMEOUT_MS,
        headers: Map<String, String> = emptyMap()
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                conn.errorStream?.close()
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun resolveArtistSearchCandidates(artistName: String): List<String> {
        val split = ArtistUtils.splitArtists(artistName)
        return buildList {
            val cleanedFull = TagCleaner.cleanArtist(artistName).trim()
            if (cleanedFull.isNotBlank() && !ArtistUtils.isUnknownArtist(cleanedFull)) {
                add(cleanedFull)
            }
            for (part in split) {
                val cleanPart = TagCleaner.cleanArtist(part).trim()
                if (cleanPart.isNotBlank() && none { it.equals(cleanPart, ignoreCase = true) }) {
                    add(cleanPart)
                }
            }
        }
    }

    internal fun scoreArtistNameMatch(query: String, candidate: String): Int {
        val qTokens = ArtistUtils.normalizeArtistTokens(query)
        val cTokens = ArtistUtils.normalizeArtistTokens(candidate)
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0

        val qNorm = qTokens.joinToString(" ")
        val cNorm = cTokens.joinToString(" ")
        if (qNorm == cNorm) return 100

        val qCompact = qTokens.joinToString("")
        val cCompact = cTokens.joinToString("")
        if (qCompact.length >= 6 && qCompact == cCompact) return 95

        if (ArtistUtils.areMultiTokenFuzzyMatch(qTokens, cTokens)) return 88

        if (qNorm.length >= 3 && cNorm.contains(qNorm)) {
            return if (cTokens.firstOrNull() == qTokens.firstOrNull()) 80 else 75
        }
        if (cNorm.length >= 3 && qNorm.contains(cNorm)) return 65

        var matchedWeight = 0.0
        for (qt in qTokens) {
            var bestForToken = 0.0
            for (ct in cTokens) {
                if (qt == ct) {
                    bestForToken = 1.0
                    break
                } else if (ArtistUtils.areTokensFuzzyMatch(qt, ct)) {
                    bestForToken = maxOf(bestForToken, 0.85)
                }
            }
            matchedWeight += bestForToken
        }
        return if (matchedWeight > 0.0) {
            ((matchedWeight / maxOf(qTokens.size, cTokens.size)) * 65.0).toInt()
        } else {
            0
        }
    }

    private fun fetchDeezerBestArtistMatch(
        query: String,
        endpoints: AboutApiEndpoints = aboutEndpointsOverride ?: AboutApiEndpoints()
    ): DeezerArtistMatch? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "${endpoints.deezerArtistSearchUrl}?q=$encoded&limit=6"
            val jsonStr = httpGetString(
                url = url,
                connectTimeoutMs = endpoints.connectTimeoutMs,
                readTimeoutMs = endpoints.readTimeoutMs
            ) ?: return null

            val data = JSONObject(jsonStr).optJSONArray("data") ?: return null
            if (data.length() == 0) return null

            var bestScore = -1
            var bestName = ""
            var bestPic: String? = null
            var bestFans = 0L
            var bestAlbums = 0

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val name = item.optString("name", "").trim()
                val nameScore = scoreArtistNameMatch(query, name)
                if (nameScore < 45) continue
                val fans = item.optLong("nb_fan", 0L)
                val albums = item.optInt("nb_album", 0)
                val pic = item.optString("picture_xl")
                    .ifBlank { item.optString("picture_big") }
                    .ifBlank { item.optString("picture_medium") }
                val combinedScore = nameScore * 10 +
                    (if (pic.startsWith("http")) 5 else 0) +
                    minOf(20, (fans / 10_000L).toInt())
                if (combinedScore > bestScore) {
                    bestScore = combinedScore
                    bestName = name
                    bestPic = pic.takeIf { it.isNotBlank() && it.startsWith("http") }
                    bestFans = fans
                    bestAlbums = albums
                }
            }
            if (bestScore >= 0) {
                DeezerArtistMatch(
                    canonicalName = bestName,
                    imageUrl = bestPic,
                    fanCount = bestFans,
                    albumCount = bestAlbums
                )
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWikipediaRestSummaryByExactTitle(
        title: String,
        endpoints: AboutApiEndpoints,
        requireMusical: Boolean
    ): ArtistAboutInfo? {
        return try {
            val formatted = title.trim().replace(" ", "_")
            if (formatted.isBlank()) return null
            val encodedTitle = URLEncoder.encode(formatted, "UTF-8").replace("+", "%20")
            val url = "${endpoints.wikipediaRestBaseUrl.trimEnd('/')}/$encodedTitle"
            val jsonStr = httpGetString(
                url = url,
                connectTimeoutMs = endpoints.connectTimeoutMs,
                readTimeoutMs = endpoints.readTimeoutMs,
                headers = mapOf("Accept" to "application/json")
            ) ?: return null

            val json = JSONObject(jsonStr)
            val type = json.optString("type", "")
            if (type.equals("disambiguation", ignoreCase = true)) return null

            val extract = json.optString("extract", "").trim()
            if (extract.isBlank()) return null
            val desc = json.optString("description", "").trim()
            if (requireMusical && !looksMusical("$desc $extract")) return null

            val thumb = json.optJSONObject("originalimage")?.optString("source").orEmpty()
                .ifBlank { json.optJSONObject("thumbnail")?.optString("source").orEmpty() }
                .takeIf { it.startsWith("http") }
            val pageUrl = json.optJSONObject("content_urls")
                ?.optJSONObject("mobile")
                ?.optString("page")
                ?.takeIf { it.startsWith("http") }
                ?: json.optJSONObject("content_urls")
                    ?.optJSONObject("desktop")
                    ?.optString("page")
                    ?.takeIf { it.startsWith("http") }
            val resolvedTitle = json.optString("title", title).ifBlank { title }
            ArtistAboutInfo(
                artistName = resolvedTitle,
                summary = extract,
                subtitle = desc,
                imageUrl = thumb,
                sourceUrl = pageUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun searchWikipediaMusicalTitle(
        searchQuery: String,
        artistTarget: String,
        endpoints: AboutApiEndpoints
    ): Pair<String?, Int> {
        return try {
            val encoded = URLEncoder.encode(searchQuery.trim(), "UTF-8")
            val url = "${endpoints.wikipediaSearchApiUrl}?action=query&list=search&srsearch=$encoded&srlimit=5&utf8=1&format=json"
            val jsonStr = httpGetString(
                url = url,
                connectTimeoutMs = endpoints.connectTimeoutMs,
                readTimeoutMs = endpoints.readTimeoutMs,
                headers = mapOf("Accept" to "application/json")
            ) ?: return null to 0

            val results = JSONObject(jsonStr)
                .optJSONObject("query")
                ?.optJSONArray("search")
                ?: return null to 0
            val count = results.length()
            if (count == 0) return null to 0

            var bestTitle: String? = null
            var bestScore = -1
            for (i in 0 until count) {
                val item = results.optJSONObject(i) ?: continue
                val title = item.optString("title", "").trim()
                if (title.isBlank() || title.contains("(disambiguation)", ignoreCase = true)) continue

                val snippet = item.optString("snippet", "").replace(HTML_TAG_REGEX, " ").trim()
                val baseTitle = title.replace(TRAILING_PARENS_REGEX, "").trim()
                val nameScore = scoreArtistNameMatch(artistTarget, baseTitle)
                if (nameScore < 40) continue

                val hasMusicalHint = MUSICAL_TITLE_DISAMBIGUATOR_REGEX.containsMatchIn(title)
                val isMusical = hasMusicalHint || looksMusical("$title $snippet")
                if (!isMusical) continue

                val combined = nameScore * 10 +
                    (if (hasMusicalHint) 25 else 0) +
                    (if (looksMusical(snippet)) 15 else 0)
                if (combined > bestScore) {
                    bestScore = combined
                    bestTitle = title
                }
            }
            bestTitle to count
        } catch (_: Exception) {
            null to 0
        }
    }

    internal fun fetchWikipediaArtistSummary(
        artistName: String,
        endpoints: AboutApiEndpoints = aboutEndpointsOverride ?: AboutApiEndpoints()
    ): ArtistAboutInfo? {
        val cleanName = artistName.trim()
        if (cleanName.isBlank()) return null

        // 1. Fast direct REST lookup (single HTTP request for canonical artist titles)
        fetchWikipediaRestSummaryByExactTitle(
            title = cleanName,
            endpoints = endpoints,
            requireMusical = true
        )?.let { return it }

        // 2. Fast Wikipedia Search API fallback for spelling variants, punctuation, or mononyms
        val (matchedTitle, resultCount) = searchWikipediaMusicalTitle(
            searchQuery = cleanName,
            artistTarget = cleanName,
            endpoints = endpoints
        )
        if (matchedTitle != null) {
            fetchWikipediaRestSummaryByExactTitle(
                title = matchedTitle,
                endpoints = endpoints,
                requireMusical = !MUSICAL_TITLE_DISAMBIGUATOR_REGEX.containsMatchIn(matchedTitle)
            )?.let { return it }
        }

        // 3. If single-token query returned non-musical results (ambiguous first name), try one scoped query
        if (matchedTitle == null && resultCount > 0 && !cleanName.contains(' ')) {
            val (scopedTitle, _) = searchWikipediaMusicalTitle(
                searchQuery = "$cleanName music",
                artistTarget = cleanName,
                endpoints = endpoints
            )
            if (scopedTitle != null) {
                fetchWikipediaRestSummaryByExactTitle(
                    title = scopedTitle,
                    endpoints = endpoints,
                    requireMusical = !MUSICAL_TITLE_DISAMBIGUATOR_REGEX.containsMatchIn(scopedTitle)
                )?.let { return it }
            }
        }

        return null
    }

    private fun fetchItunesArtistGenres(
        query: String,
        endpoints: AboutApiEndpoints
    ): List<String> {
        val genres = mutableListOf<String>()
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "${endpoints.itunesSearchUrl}?term=$encoded&entity=musicArtist&limit=3"
            val jsonStr = httpGetString(
                url = url,
                connectTimeoutMs = endpoints.connectTimeoutMs,
                readTimeoutMs = endpoints.readTimeoutMs
            ) ?: return genres
            val results = JSONObject(jsonStr).optJSONArray("results") ?: return genres
            for (i in 0 until results.length()) {
                val obj = results.getJSONObject(i)
                if (scoreArtistNameMatch(query, obj.optString("artistName", "")) >= 60) {
                    val g = obj.optString("primaryGenreName", "").trim()
                    if (g.isNotBlank() && g !in genres) genres.add(g)
                    break
                }
            }
            genres
        } catch (_: Exception) {
            genres
        }
    }

    fun getCachedArtistImageUrl(context: Context, artistName: String): String? {
        if (ArtistUtils.isUnknownArtist(artistName)) return null
        val candidates = resolveArtistSearchCandidates(artistName)
        for (candidate in candidates) {
            val cacheKey = candidate.lowercase()
            artistCache[cacheKey]?.let { return it }
            val normKey = ArtistUtils.normalizeArtistKey(candidate)
            if (normKey.isNotBlank()) {
                artistCache[normKey]?.let { return it }
            }
            val prefs = try {
                context.applicationContext.getSharedPreferences("artist_images_cache", Context.MODE_PRIVATE)
            } catch (_: Throwable) {
                null
            }
            val savedUrl = prefs?.getString(cacheKey, null)
                ?: normKey.takeIf { it.isNotBlank() }?.let { prefs?.getString(it, null) }
            if (!savedUrl.isNullOrBlank()) {
                artistCache[cacheKey] = savedUrl
                if (normKey.isNotBlank()) artistCache[normKey] = savedUrl
                return savedUrl
            }
        }
        return null
    }

    fun isArtistLookupCachedOrNegative(artistName: String): Boolean {
        if (ArtistUtils.isUnknownArtist(artistName)) return true
        val cacheKey = ArtistUtils.primaryArtist(artistName).lowercase()
        val normKey = ArtistUtils.normalizeArtistKey(artistName)
        if (artistCache.containsKey(cacheKey) || (normKey.isNotBlank() && artistCache.containsKey(normKey))) return true
        val negAt = negativeArtistLookupTimestamp[cacheKey] ?: return false
        return (System.currentTimeMillis() - negAt) < NEGATIVE_RETRY_COOLDOWN_MS
    }

    suspend fun getArtistImageUrl(context: Context, artistName: String): String? {
        if (ArtistUtils.isUnknownArtist(artistName)) return null

        val primaryKey = ArtistUtils.primaryArtist(artistName).lowercase()
        val cachedDirect = getCachedArtistImageUrl(context, artistName)
        if (!cachedDirect.isNullOrBlank()) return cachedDirect

        val lastFailedAt = negativeArtistLookupTimestamp[primaryKey]
        if (lastFailedAt != null && (System.currentTimeMillis() - lastFailedAt) < NEGATIVE_RETRY_COOLDOWN_MS) {
            return null
        }

        val prefs = context.getSharedPreferences("artist_images_cache", Context.MODE_PRIVATE)
        val searchCandidates = resolveArtistSearchCandidates(artistName)
        val endpoints = aboutEndpointsOverride ?: AboutApiEndpoints()

        return withContext(Dispatchers.IO) {
            try {
                for (candidate in searchCandidates) {
                    // 1. Deezer high-res scored artist portrait
                    val deezer = fetchDeezerBestArtistMatch(candidate, endpoints)
                    val deezerPic = deezer?.imageUrl
                    if (!deezerPic.isNullOrBlank()) {
                        val key = candidate.lowercase()
                        val normKey = ArtistUtils.normalizeArtistKey(candidate)
                        artistCache[key] = deezerPic
                        artistCache[primaryKey] = deezerPic
                        if (normKey.isNotBlank()) artistCache[normKey] = deezerPic
                        prefs.edit().apply {
                            putString(key, deezerPic)
                            putString(primaryKey, deezerPic)
                            if (normKey.isNotBlank()) putString(normKey, deezerPic)
                        }.apply()
                        negativeArtistLookupTimestamp.remove(primaryKey)
                        return@withContext deezerPic
                    }

                    // 2. Wikipedia musician summary image
                    val wiki = fetchWikipediaArtistSummary(candidate, endpoints)
                    val wikiPic = wiki?.imageUrl
                    if (!wikiPic.isNullOrBlank()) {
                        val key = candidate.lowercase()
                        val normKey = ArtistUtils.normalizeArtistKey(candidate)
                        artistCache[key] = wikiPic
                        artistCache[primaryKey] = wikiPic
                        if (normKey.isNotBlank()) artistCache[normKey] = wikiPic
                        prefs.edit().apply {
                            putString(key, wikiPic)
                            putString(primaryKey, wikiPic)
                            if (normKey.isNotBlank()) putString(normKey, wikiPic)
                        }.apply()
                        negativeArtistLookupTimestamp.remove(primaryKey)
                        return@withContext wikiPic
                    }

                    // 3. Fallback to iTunes Search API (song/artist validated artwork)
                    val encoded = URLEncoder.encode(candidate, "UTF-8")
                    val itunesJson = httpGetString(
                        url = "${endpoints.itunesSearchUrl}?term=$encoded&entity=album&limit=5",
                        connectTimeoutMs = 3500,
                        readTimeoutMs = 3500
                    )
                    if (!itunesJson.isNullOrBlank()) {
                        val results = JSONObject(itunesJson).optJSONArray("results")
                        if (results != null && results.length() > 0) {
                            for (i in 0 until results.length()) {
                                val item = results.getJSONObject(i)
                                val candArtist = item.optString("artistName", "")
                                if (scoreArtistNameMatch(candidate, candArtist) < 45) continue
                                var pic = item.optString("artworkUrl100")
                                if (pic.isNotBlank() && pic.startsWith("http")) {
                                    pic = pic.replace("100x100bb", "600x600bb")
                                    val key = candidate.lowercase()
                                    val normKey = ArtistUtils.normalizeArtistKey(candidate)
                                    artistCache[key] = pic
                                    artistCache[primaryKey] = pic
                                    if (normKey.isNotBlank()) artistCache[normKey] = pic
                                    prefs.edit().apply {
                                        putString(key, pic)
                                        putString(primaryKey, pic)
                                        if (normKey.isNotBlank()) putString(normKey, pic)
                                    }.apply()
                                    negativeArtistLookupTimestamp.remove(primaryKey)
                                    return@withContext pic
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Network unavailable or timeout
            }
            negativeArtistLookupTimestamp[primaryKey] = System.currentTimeMillis()
            null
        }
    }

    private fun buildFallbackSummary(artistName: String, genres: List<String>): String {
        return buildString {
            append("$artistName $FALLBACK_BIO_MARKER")
            if (genres.isNotEmpty()) {
                append(" known for ${genres.joinToString(", ")}")
            }
            append(".")
        }
    }

    private fun parseCachedAboutJson(jsonStr: String, fallbackName: String): ArtistAboutInfo? {
        return try {
            val obj = JSONObject(jsonStr)
            val summary = obj.optString("summary", "").trim()
            val isFallback = obj.optBoolean("isFallback", false) ||
                summary.contains(FALLBACK_BIO_MARKER, ignoreCase = true)
            if (isFallback || summary.isBlank()) return null

            val genresArray = obj.optJSONArray("genres")
            val genres = buildList {
                if (genresArray != null) {
                    for (i in 0 until genresArray.length()) {
                        val g = genresArray.optString(i).trim()
                        if (g.isNotBlank()) add(g)
                    }
                }
            }
            ArtistAboutInfo(
                artistName = obj.optString("artistName", fallbackName).ifBlank { fallbackName },
                summary = summary,
                subtitle = obj.optString("subtitle", ""),
                genres = genres,
                imageUrl = obj.optString("imageUrl", "").takeIf { it.isNotBlank() },
                sourceUrl = obj.optString("sourceUrl", "").takeIf { it.isNotBlank() },
                fanCount = obj.optLong("fanCount", 0L),
                albumCount = obj.optInt("albumCount", 0),
                isFallbackSummary = false
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getArtistAboutInfo(
        context: Context,
        artistName: String,
        forceRefresh: Boolean = false
    ): ArtistAboutInfo? = getArtistAboutInfoInternal(
        context = context,
        artistName = artistName,
        forceRefresh = forceRefresh,
        endpoints = aboutEndpointsOverride ?: AboutApiEndpoints()
    )

    internal suspend fun getArtistAboutInfoInternal(
        context: Context,
        artistName: String,
        forceRefresh: Boolean = false,
        endpoints: AboutApiEndpoints = AboutApiEndpoints()
    ): ArtistAboutInfo? {
        if (ArtistUtils.isUnknownArtist(artistName)) return null
        val targetArtist = ArtistUtils.primaryArtist(artistName)
        if (ArtistUtils.isUnknownArtist(targetArtist)) return null

        val normCacheKey = ArtistUtils.normalizeArtistKey(targetArtist).ifBlank { targetArtist.lowercase() }
        val rawCacheKey = targetArtist.lowercase()
        val prefs = context.getSharedPreferences("artist_about_cache", Context.MODE_PRIVATE)

        if (!forceRefresh) {
            (artistAboutCache[normCacheKey] ?: artistAboutCache[rawCacheKey])
                ?.takeIf { !it.isFallbackSummary && it.summary.isNotBlank() }
                ?.let { return it }

            val diskStr = prefs.getString(normCacheKey, null) ?: prefs.getString(rawCacheKey, null)
            if (!diskStr.isNullOrBlank()) {
                val parsed = parseCachedAboutJson(diskStr, targetArtist)
                if (parsed != null) {
                    artistAboutCache[normCacheKey] = parsed
                    artistAboutCache[rawCacheKey] = parsed
                    return parsed
                } else {
                    // Clean up legacy or fallback-poisoned disk entries so online fetch retries automatically
                    prefs.edit().remove(normCacheKey).remove(rawCacheKey).apply()
                }
            }
        }

        val inFlightMap = if (forceRefresh) inFlightForceAboutRequests else inFlightAboutRequests
        while (true) {
            val mine = CompletableDeferred<ArtistAboutInfo?>()
            val existing = inFlightMap.putIfAbsent(normCacheKey, mine)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            try {
                val result = fetchAndCacheArtistAboutInfo(
                    context = context,
                    prefs = prefs,
                    targetArtist = targetArtist,
                    normCacheKey = normCacheKey,
                    rawCacheKey = rawCacheKey,
                    endpoints = endpoints
                )
                mine.complete(result)
                return result
            } catch (ce: CancellationException) {
                inFlightMap.remove(normCacheKey, mine)
                mine.cancel(ce)
                throw ce
            } catch (_: Throwable) {
                mine.complete(null)
                return null
            } finally {
                inFlightMap.remove(normCacheKey, mine)
                if (!mine.isCompleted) {
                    mine.complete(null)
                }
            }
        }
    }

    private suspend fun fetchAndCacheArtistAboutInfo(
        context: Context,
        prefs: android.content.SharedPreferences,
        targetArtist: String,
        normCacheKey: String,
        rawCacheKey: String,
        endpoints: AboutApiEndpoints
    ): ArtistAboutInfo? = withContext(Dispatchers.IO) {
        try {
            coroutineScope {
                val wikiDeferred = async { fetchWikipediaArtistSummary(targetArtist, endpoints) }
                val deezerDeferred = async { fetchDeezerBestArtistMatch(targetArtist, endpoints) }
                val genresDeferred = async { fetchItunesArtistGenres(targetArtist, endpoints) }

                var wikiInfo = wikiDeferred.await()
                var deezerMatch = deezerDeferred.await()
                var genres = genresDeferred.await()

                // Leverage Deezer's canonical artist name if Wikipedia missed the raw query
                val deezerCanonical = deezerMatch?.canonicalName?.trim().orEmpty()
                if (wikiInfo == null &&
                    deezerCanonical.isNotBlank() &&
                    ArtistUtils.normalizeArtistKey(deezerCanonical) != normCacheKey
                ) {
                    wikiInfo = fetchWikipediaArtistSummary(deezerCanonical, endpoints)
                }

                // Symmetrically enrich Deezer / iTunes if Wikipedia resolved a materially different canonical spelling
                val wikiCanonical = wikiInfo?.artistName?.trim().orEmpty()
                if (wikiCanonical.isNotBlank() && ArtistUtils.normalizeArtistKey(wikiCanonical) != normCacheKey) {
                    val missingDeezer = if (deezerMatch == null) {
                        async { fetchDeezerBestArtistMatch(wikiCanonical, endpoints) }
                    } else null
                    val missingGenres = if (genres.isEmpty()) {
                        async { fetchItunesArtistGenres(wikiCanonical, endpoints) }
                    } else null

                    missingDeezer?.await()?.let { deezerMatch = it }
                    missingGenres?.await()?.let { if (it.isNotEmpty()) genres = it }
                }

                val hasRealBio = !wikiInfo?.summary.isNullOrBlank()
                val resolvedArtistName = wikiInfo?.artistName?.takeIf { it.isNotBlank() }
                    ?: deezerMatch?.canonicalName?.takeIf { it.isNotBlank() }
                    ?: targetArtist
                val resolvedImage = deezerMatch?.imageUrl
                    ?: wikiInfo?.imageUrl
                    ?: getCachedArtistImageUrl(context, resolvedArtistName)
                    ?: getCachedArtistImageUrl(context, targetArtist)
                val summary = wikiInfo?.summary?.takeIf { it.isNotBlank() }
                    ?: buildFallbackSummary(resolvedArtistName, genres)

                val info = ArtistAboutInfo(
                    artistName = resolvedArtistName,
                    summary = summary,
                    subtitle = wikiInfo?.subtitle.orEmpty().ifBlank { genres.joinToString(" • ") },
                    genres = genres,
                    imageUrl = resolvedImage,
                    sourceUrl = wikiInfo?.sourceUrl,
                    fanCount = deezerMatch?.fanCount ?: 0L,
                    albumCount = deezerMatch?.albumCount ?: 0,
                    isFallbackSummary = !hasRealBio
                )

                if (!resolvedImage.isNullOrBlank()) {
                    artistCache[normCacheKey] = resolvedImage
                    artistCache[rawCacheKey] = resolvedImage
                    context.getSharedPreferences("artist_images_cache", Context.MODE_PRIVATE)
                        .edit()
                        .putString(normCacheKey, resolvedImage)
                        .putString(rawCacheKey, resolvedImage)
                        .apply()
                }

                // Never permanently persist offline/fallback placeholder bios into artist_about_cache
                if (hasRealBio) {
                    val resolvedNormKey = ArtistUtils.normalizeArtistKey(resolvedArtistName)
                        .ifBlank { resolvedArtistName.lowercase() }
                    artistAboutCache[normCacheKey] = info
                    artistAboutCache[rawCacheKey] = info
                    artistAboutCache[resolvedNormKey] = info

                    val jsonObj = JSONObject().apply {
                        put("artistName", info.artistName)
                        put("summary", info.summary)
                        put("subtitle", info.subtitle)
                        put("imageUrl", info.imageUrl ?: "")
                        put("sourceUrl", info.sourceUrl ?: "")
                        put("fanCount", info.fanCount)
                        put("albumCount", info.albumCount)
                        put("genres", JSONArray(info.genres))
                        put("isFallback", false)
                    }
                    val serialized = jsonObj.toString()
                    prefs.edit().apply {
                        putString(normCacheKey, serialized)
                        putString(rawCacheKey, serialized)
                        if (resolvedNormKey != normCacheKey) {
                            putString(resolvedNormKey, serialized)
                        }
                    }.apply()
                }

                info
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getAlbumImageUrl(
        context: Context,
        albumName: String,
        artistName: String = "",
        preferUltraHd: Boolean = true,
        cacheEnabled: Boolean = true
    ): String? {
        val trimmedAlbum = albumName.trim()
        val trimmedArtist = artistName.trim()

        if (trimmedAlbum.isBlank() || trimmedAlbum.equals("<unknown>", ignoreCase = true) || trimmedAlbum.equals("Unknown Album", ignoreCase = true)) {
            return null
        }

        val cacheKey = "$trimmedArtist-$trimmedAlbum".lowercase()
        if (cacheEnabled) {
            if (negativeAlbumCache.contains(cacheKey)) return null
            albumCache[cacheKey]?.let { return it }

            // Check persistent disk cache
            val prefs = context.getSharedPreferences("album_images_cache", Context.MODE_PRIVATE)
            val savedUrl = prefs.getString(cacheKey, null)
            if (!savedUrl.isNullOrBlank()) {
                albumCache[cacheKey] = savedUrl
                return savedUrl
            }
        }

        return withContext(Dispatchers.IO) {
            try {
                val searchQuery = if (trimmedArtist.isNotBlank() && !trimmedArtist.contains("unknown", ignoreCase = true)) {
                    "$trimmedArtist $trimmedAlbum"
                } else {
                    trimmedAlbum
                }
                val encoded = URLEncoder.encode(searchQuery, "UTF-8")

                // 1. Try iTunes Search API (Best cover quality, up to 1920x1080)
                val itunesJson = httpGetString(
                    url = "https://itunes.apple.com/search?term=$encoded&entity=album&limit=1",
                    connectTimeoutMs = 3000,
                    readTimeoutMs = 3000
                )
                if (!itunesJson.isNullOrBlank()) {
                    val json = JSONObject(itunesJson)
                    val results = json.optJSONArray("results")
                    if (results != null && results.length() > 0) {
                        var pic = results.getJSONObject(0).optString("artworkUrl100")
                        if (pic.isNotBlank() && pic.startsWith("http")) {
                            pic = pic.replace("100x100bb", "1000x1000bb")
                            if (cacheEnabled) {
                                albumCache[cacheKey] = pic
                                context.getSharedPreferences("album_images_cache", Context.MODE_PRIVATE)
                                    .edit().putString(cacheKey, pic).apply()
                            }
                            return@withContext pic
                        }
                    }
                }

                // 2. Fallback to Deezer API (cover_xl / cover_big)
                val deezerJson = httpGetString(
                    url = "https://api.deezer.com/search?q=$encoded",
                    connectTimeoutMs = 3000,
                    readTimeoutMs = 3000
                )
                if (!deezerJson.isNullOrBlank()) {
                    val json = JSONObject(deezerJson)
                    val data = json.optJSONArray("data")
                    if (data != null && data.length() > 0) {
                        val first = data.getJSONObject(0)
                        val albumObj = first.optJSONObject("album")
                        if (albumObj != null) {
                            val pic = albumObj.optString("cover_xl")
                                .ifBlank { albumObj.optString("cover_big") }
                                .ifBlank { albumObj.optString("cover_medium") }
                            if (pic.isNotBlank() && pic.startsWith("http")) {
                                if (cacheEnabled) {
                                    albumCache[cacheKey] = pic
                                    context.getSharedPreferences("album_images_cache", Context.MODE_PRIVATE)
                                        .edit().putString(cacheKey, pic).apply()
                                }
                                return@withContext pic
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // Network error or timeout
            }
            if (cacheEnabled) {
                negativeAlbumCache.add(cacheKey)
            }
            null
        }
    }

    suspend fun searchArtworkCandidates(query: String): List<ArtworkCandidate> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<ArtworkCandidate>()
        val seenUrls = mutableSetOf<String>()
        val trimmedQuery = query.trim()
        if (trimmedQuery.isBlank()) return@withContext emptyList()

        val encoded = try {
            URLEncoder.encode(trimmedQuery, "UTF-8")
        } catch (_: Exception) {
            trimmedQuery
        }

        // 1. Query iTunes Store Search API (Up to 15 candidates with 1000x1000 artwork)
        try {
            val itunesJson = httpGetString(
                url = "https://itunes.apple.com/search?term=$encoded&entity=song&limit=15",
                connectTimeoutMs = 4000,
                readTimeoutMs = 4000
            )
            if (!itunesJson.isNullOrBlank()) {
                val json = JSONObject(itunesJson)
                val results = json.optJSONArray("results")
                if (results != null) {
                    for (i in 0 until results.length()) {
                        val item = results.getJSONObject(i)
                        var pic = item.optString("artworkUrl100")
                        if (pic.isNotBlank() && pic.startsWith("http")) {
                            pic = pic.replace("100x100bb", "1000x1000bb")
                            if (seenUrls.add(pic)) {
                                candidates.add(
                                    ArtworkCandidate(
                                        imageUrl = pic,
                                        title = item.optString("trackName", item.optString("collectionName", "Unknown Track")),
                                        artist = item.optString("artistName", "Unknown Artist"),
                                        album = item.optString("collectionName", "Unknown Album"),
                                        source = "iTunes Ultra-HD"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // 2. Query Deezer Search API
        try {
            val deezerJson = httpGetString(
                url = "https://api.deezer.com/search/track?q=$encoded&limit=15",
                connectTimeoutMs = 4000,
                readTimeoutMs = 4000
            )
            if (!deezerJson.isNullOrBlank()) {
                val json = JSONObject(deezerJson)
                val data = json.optJSONArray("data")
                if (data != null) {
                    for (i in 0 until data.length()) {
                        val item = data.getJSONObject(i)
                        val albumObj = item.optJSONObject("album")
                        val artistObj = item.optJSONObject("artist")
                        if (albumObj != null) {
                            val pic = albumObj.optString("cover_xl")
                                .ifBlank { albumObj.optString("cover_big") }
                                .ifBlank { albumObj.optString("cover_medium") }
                            if (pic.isNotBlank() && pic.startsWith("http")) {
                                if (seenUrls.add(pic)) {
                                    candidates.add(
                                        ArtworkCandidate(
                                            imageUrl = pic,
                                            title = item.optString("title", "Unknown Track"),
                                            artist = artistObj?.optString("name", "Unknown Artist") ?: "Unknown Artist",
                                            album = albumObj.optString("title", "Unknown Album"),
                                            source = "Deezer HD"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        candidates
    }
}
