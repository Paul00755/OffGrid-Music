package com.example.util

import com.example.data.model.Song
import java.text.Normalizer
import java.util.Locale

/**
 * Helpers for parsing, matching, and presenting single and comma-separated multiple artists.
 */
object ArtistUtils {

    internal data class ArtistAliasIndex(
        val aliasToCanonical: Map<String, String>,
        val canonicalDisplayByKey: Map<String, String>
    ) {
        companion object {
            val EMPTY = ArtistAliasIndex(emptyMap(), emptyMap())
        }
    }

    data class ArtistGroupingResult(
        val groupedSongs: Map<String, List<Song>>,
        val aliasToCanonical: Map<String, String>,
        val canonicalDisplayByKey: Map<String, String>
    )

    private val UNKNOWN_ARTIST_NAMES = setOf(
        "<unknown>",
        "unknown",
        "unknown artist",
        "various",
        "various artists",
        "n/a",
        "none"
    )

    // Generic mononym / title prefixes that must never collapse into a multi-word artist name
    // (e.g. "Prince" must never merge into "Prince Royce", "DJ" into "DJ Snake", etc.).
    private val NON_MERGEABLE_SINGLE_TOKENS = setOf(
        "dj", "mc", "dr", "mr", "ms", "mrs", "sir", "lil", "big", "kid",
        "young", "old", "the", "los", "las", "el", "la", "st", "saint",
        "king", "queen", "lady", "lord", "baby", "prince", "princess",
        "miss", "chief", "real", "just", "new", "black", "white", "red", "blue"
    )

    private val SPLIT_REGEX = Regex(
        """\s*(?:,|;|\bfeaturing\b|\b(?:feat|ft)(?:\.|\b))\s*""",
        RegexOption.IGNORE_CASE
    )

    private val LATIN_COMBINING_MARKS_REGEX = Regex("""[\u0300-\u036f]+""")
    private val ZERO_WIDTH_REGEX = Regex("""[\u200B-\u200D\uFEFF]+""")
    private val APOSTROPHE_REGEX = Regex("""['’\u2018\u2019]+""")
    private val NON_LETTER_DIGIT_REGEX = Regex("""[^\p{L}\p{M}\p{N}\s]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    @Volatile
    private var aliasIndexSnapshot: ArtistAliasIndex = ArtistAliasIndex.EMPTY

    internal fun getCurrentAliasSnapshot(): Map<String, String> = aliasIndexSnapshot.aliasToCanonical

    internal fun clearAliasSnapshot() {
        aliasIndexSnapshot = ArtistAliasIndex.EMPTY
    }

    fun isUnknownArtist(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isBlank() || trimmed.lowercase(Locale.ROOT) in UNKNOWN_ARTIST_NAMES
    }

    /**
     * Splits a track's artist tag into individual artist names when collaborators are separated
     * by commas, semicolons, or featuring markers (e.g. "Artist A, Artist B").
     * Preserves original order and deduplicates case-insensitively.
     */
    fun splitArtists(rawArtist: String): List<String> {
        val trimmed = rawArtist.trim()
        if (isUnknownArtist(trimmed)) return emptyList()

        val seenLower = LinkedHashSet<String>()
        val result = ArrayList<String>()
        for (part in trimmed.split(SPLIT_REGEX)) {
            var cleaned = part.trim().trimEnd(',', ';', '&', '+').trim()
            if (cleaned.endsWith("(") && !cleaned.dropLast(1).contains("(")) {
                cleaned = cleaned.dropLast(1).trim()
            }
            if (cleaned.endsWith(")") && !cleaned.contains("(")) {
                cleaned = cleaned.dropLast(1).trim()
            }
            if (cleaned.startsWith("(") && !cleaned.contains(")")) {
                cleaned = cleaned.drop(1).trim()
            }
            if (isUnknownArtist(cleaned)) continue
            val key = cleaned.lowercase(Locale.ROOT)
            if (seenLower.add(key)) {
                result.add(cleaned)
            }
        }
        return if (result.isEmpty() && !isUnknownArtist(trimmed)) {
            listOf(trimmed)
        } else {
            result
        }
    }

    fun isMultiArtist(rawArtist: String): Boolean = splitArtists(rawArtist).size > 1

    fun primaryArtist(rawArtist: String): String =
        splitArtists(rawArtist).firstOrNull() ?: rawArtist.trim().ifBlank { "Unknown Artist" }

    /**
     * Normalizes an artist name for canonical comparison:
     * removes Latin diacritics while keeping non-Latin script marks intact, strips apostrophes,
     * normalizes punctuation into spaces, and collapses consecutive single-letter initials
     * (so "A.R. Rahman", "A. R. Rahman", "A R Rahman", and "AR Rahman" all become "ar rahman").
     */
    fun normalizeArtistKey(rawArtist: String): String = normalizeArtistTokens(rawArtist).joinToString(" ")

    internal fun normalizeArtistTokens(rawArtist: String): List<String> {
        val cleanedArtist = TagCleaner.cleanArtist(rawArtist)
        val source = if (cleanedArtist.equals("Unknown Artist", ignoreCase = true)) rawArtist else cleanedArtist
        val stripped = source
            .replace('\u00A0', ' ')
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(APOSTROPHE_REGEX, "")
            .trim()
        if (stripped.isBlank()) return emptyList()

        val decomposed = Normalizer.normalize(stripped, Normalizer.Form.NFD)
        val noLatinDiacritics = LATIN_COMBINING_MARKS_REGEX.replace(decomposed, "")
        val folded = buildString(noLatinDiacritics.length) {
            for (ch in noLatinDiacritics) {
                when (ch) {
                    'ß', 'ẞ' -> append("ss")
                    'ø', 'Ø' -> append('o')
                    'ł', 'Ł' -> append('l')
                    'đ', 'Đ' -> append('d')
                    'æ', 'Æ' -> append("ae")
                    'œ', 'Œ' -> append("oe")
                    else -> append(ch)
                }
            }
        }.lowercase(Locale.ROOT)

        val cleaned = NON_LETTER_DIGIT_REGEX.replace(folded, " ").trim()
        if (cleaned.isBlank()) return emptyList()

        val rawTokens = cleaned.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (rawTokens.isEmpty()) return emptyList()

        // Collapse runs of >= 2 consecutive single ASCII letter tokens (e.g. "a" "r" -> "ar").
        val collapsed = ArrayList<String>(rawTokens.size)
        var i = 0
        while (i < rawTokens.size) {
            val tok = rawTokens[i]
            if (isSingleAsciiLetter(tok)) {
                var j = i + 1
                while (j < rawTokens.size && isSingleAsciiLetter(rawTokens[j])) {
                    j++
                }
                if (j - i >= 2) {
                    val sb = StringBuilder(j - i)
                    for (k in i until j) sb.append(rawTokens[k])
                    collapsed.add(sb.toString())
                } else {
                    collapsed.add(tok)
                }
                i = j
            } else {
                collapsed.add(tok)
                i++
            }
        }
        return collapsed
    }

    private fun isSingleAsciiLetter(token: String): Boolean =
        token.length == 1 && token[0] in 'a'..'z'

    /**
     * Derives an initialism acronym for multi-token names that begin with collapsed initials
     * (e.g. ["sp", "balasubrahmanyam"] -> "spb", ["ar", "rahman"] -> "arr").
     * Returns null when the name does not start with an initials prefix so normal artist words
     * cannot accidentally collide with unrelated 3-letter names.
     */
    private fun extractInitialAcronym(tokens: List<String>, rawDisplay: String): String? {
        if (tokens.size < 2) return null
        val first = tokens[0]
        if (first.length !in 2..3 || !first.all { it in 'a'..'z' }) return null
        val trimmedRaw = rawDisplay.trim()
        // Confirm the first token truly originated as initials (either dotted like "S.P."/"A.R."
        // or space-separated single letters or an all-caps short prefix like "SP Balasubrahmanyam").
        val rawFirstPart = trimmedRaw.split(Regex("""\s+""")).firstOrNull().orEmpty()
        val hasDottedInitials = rawFirstPart.contains('.') || Regex("""^(?:[A-Za-z]\s+){1,2}[A-Za-z]\b""").containsMatchIn(trimmedRaw)
        val hasAllCapsPrefix = rawFirstPart.length in 2..3 && rawFirstPart.all { it in 'A'..'Z' }
        if (!hasDottedInitials && !hasAllCapsPrefix) return null
        val sb = StringBuilder(first)
        for (i in 1 until tokens.size) {
            val tok = tokens[i]
            if (tok.isNotEmpty() && tok[0] in 'a'..'z') {
                sb.append(tok[0])
            }
        }
        val acronym = sb.toString()
        return acronym.takeIf { it.length in 3..5 }
    }

    internal fun damerauLevenshteinDistance(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, dp[i - 2][j - 2] + cost)
                }
                dp[i][j] = best
            }
        }
        return dp[n][m]
    }

    internal fun damerauLevenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1.0
        return 1.0 - damerauLevenshteinDistance(a, b).toDouble() / maxLen.toDouble()
    }

    internal fun jaroWinklerSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val len1 = a.length
        val len2 = b.length
        if (len1 == 0 || len2 == 0) return 0.0

        val matchDistance = maxOf(0, (maxOf(len1, len2) / 2) - 1)
        val aMatches = BooleanArray(len1)
        val bMatches = BooleanArray(len2)
        var matches = 0
        for (i in 0 until len1) {
            val start = maxOf(0, i - matchDistance)
            val end = minOf(len2 - 1, i + matchDistance)
            for (j in start..end) {
                if (!bMatches[j] && a[i] == b[j]) {
                    aMatches[i] = true
                    bMatches[j] = true
                    matches++
                    break
                }
            }
        }
        if (matches == 0) return 0.0

        var transpositions = 0
        var k = 0
        for (i in 0 until len1) {
            if (!aMatches[i]) continue
            while (!bMatches[k]) k++
            if (a[i] != b[k]) transpositions++
            k++
        }

        val m = matches.toDouble()
        val jaro = (m / len1 + m / len2 + (m - transpositions / 2.0) / m) / 3.0
        var prefix = 0
        val maxPrefix = minOf(4, minOf(len1, len2))
        while (prefix < maxPrefix && a[prefix] == b[prefix]) {
            prefix++
        }
        return jaro + prefix * 0.1 * (1.0 - jaro)
    }

    internal fun areTokensFuzzyMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val minLen = minOf(a.length, b.length)
        val maxLen = maxOf(a.length, b.length)
        if (minLen < 5) return false

        val dist = damerauLevenshteinDistance(a, b)
        val allowedEdits = maxOf(2, maxLen / 4)
        if (dist > allowedEdits) return false

        val dlSim = 1.0 - dist.toDouble() / maxLen.toDouble()
        if (a[0] != b[0] && !(minLen >= 7 && dlSim >= 0.80)) return false

        val jwSim = jaroWinklerSimilarity(a, b)
        return dlSim >= 0.74 && jwSim >= 0.86
    }

    internal fun areMultiTokenFuzzyMatch(tokensA: List<String>, tokensB: List<String>): Boolean {
        if (tokensA.size < 2 || tokensA.size != tokensB.size) return false
        var exactCount = 0
        var diffCount = 0
        for (i in tokensA.indices) {
            val tA = tokensA[i]
            val tB = tokensB[i]
            if (tA == tB) {
                exactCount++
            } else {
                diffCount++
                if (diffCount > 1) return false
                if (!areTokensFuzzyMatch(tA, tB)) return false
            }
        }
        return exactCount >= 1
    }

    internal fun areArtistsEquivalent(
        first: String,
        second: String,
        aliasMap: Map<String, String> = aliasIndexSnapshot.aliasToCanonical
    ): Boolean {
        val a = first.trim()
        val b = second.trim()
        if (a.isBlank() || b.isBlank()) return false
        if (a.equals(b, ignoreCase = true)) return true
        if (isUnknownArtist(a) || isUnknownArtist(b)) return false

        val tokensA = normalizeArtistTokens(a)
        val tokensB = normalizeArtistTokens(b)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false

        val normA = tokensA.joinToString(" ")
        val normB = tokensB.joinToString(" ")
        if (normA == normB) return true

        val compactA = tokensA.joinToString("")
        val compactB = tokensB.joinToString("")
        if (compactA.length >= 6 && compactA == compactB) return true

        val canonA = aliasMap[normA] ?: normA
        val canonB = aliasMap[normB] ?: normB
        if (canonA == canonB) return true

        if (areMultiTokenFuzzyMatch(tokensA, tokensB)) return true
        if (canonA != normA) {
            val canonATokens = canonA.split(' ')
            if (areMultiTokenFuzzyMatch(canonATokens, tokensB)) return true
        }
        if (canonB != normB) {
            val canonBTokens = canonB.split(' ')
            if (areMultiTokenFuzzyMatch(tokensA, canonBTokens)) return true
        }
        return false
    }

    /**
     * Returns true if [songArtist] belongs to [targetArtist] either directly or as one of its
     * comma/collaborator tokens, respecting normalized initials/diacritics, safe multi-token
     * fuzzy matching, and the latest unambiguous library alias snapshot.
     */
    fun songMatchesArtist(songArtist: String, targetArtist: String): Boolean =
        songMatchesArtist(songArtist, targetArtist, aliasIndexSnapshot.aliasToCanonical)

    /**
     * Pure overload of [songMatchesArtist] accepting an explicit [aliasMap] for deterministic
     * unit testing without relying on global snapshot state.
     */
    fun songMatchesArtist(
        songArtist: String,
        targetArtist: String,
        aliasMap: Map<String, String>
    ): Boolean {
        val target = targetArtist.trim()
        if (target.isBlank()) return false
        if (songArtist.trim().equals(target, ignoreCase = true)) return true
        if (isUnknownArtist(target)) return false

        val tokens = splitArtists(songArtist)
        if (tokens.any { areArtistsEquivalent(it, target, aliasMap) }) return true

        // Fallback when raw string did not split into tokens (or single token failed split check)
        return tokens.isEmpty() && areArtistsEquivalent(songArtist, target, aliasMap)
    }

    private data class RawArtistBucket(
        val rawDisplay: String,
        val tokens: List<String>,
        val normKey: String,
        val compact: String,
        val songs: LinkedHashSet<Song>,
        var occurrenceCount: Int,
        val firstSeenIndex: Int
    )

    private data class ArtistCluster(
        val id: Int,
        val isUnknown: Boolean,
        val representativeTokens: List<String>,
        val buckets: MutableList<RawArtistBucket>,
        val songs: LinkedHashSet<Song>,
        var firstSeenIndex: Int
    )

    private fun capitalizationTier(raw: String): Int {
        val words = raw.split(Regex("""[\s.\-_/]+""")).filter { w -> w.any { it.isLetter() } }
        if (words.isEmpty()) return 0
        var startsUpperCount = 0
        var longAllCapsCount = 0
        var longMixedCaseCount = 0
        for (word in words) {
            val letters = word.filter { it.isLetter() }
            if (letters.isEmpty()) continue
            if (letters[0].isUpperCase()) startsUpperCount++
            if (letters.length >= 4) {
                val allUpper = letters.all { it.isUpperCase() }
                val hasLower = letters.any { it.isLowerCase() }
                if (allUpper) longAllCapsCount++
                if (letters[0].isUpperCase() && hasLower) longMixedCaseCount++
            }
        }
        return when {
            startsUpperCount == words.size && longAllCapsCount == 0 -> 3
            startsUpperCount > 0 && longAllCapsCount < words.size -> 2
            longAllCapsCount > 0 && startsUpperCount == words.size -> 1
            else -> 0
        }
    }

    private fun pickCanonicalDisplay(buckets: List<RawArtistBucket>): RawArtistBucket {
        return buckets.maxWithOrNull(
            Comparator { a, b ->
                val multiCmp = (a.tokens.size >= 2).compareTo(b.tokens.size >= 2)
                if (multiCmp != 0) return@Comparator multiCmp

                val capCmp = capitalizationTier(a.rawDisplay).compareTo(capitalizationTier(b.rawDisplay))
                if (capCmp != 0) return@Comparator capCmp

                val countCmp = a.occurrenceCount.compareTo(b.occurrenceCount)
                if (countCmp != 0) return@Comparator countCmp

                val dotOrAccentA = (if (a.rawDisplay.contains('.')) 1 else 0) +
                    (if (a.rawDisplay.any { it.code > 127 }) 1 else 0)
                val dotOrAccentB = (if (b.rawDisplay.contains('.')) 1 else 0) +
                    (if (b.rawDisplay.any { it.code > 127 }) 1 else 0)
                val polishCmp = dotOrAccentA.compareTo(dotOrAccentB)
                if (polishCmp != 0) return@Comparator polishCmp

                // Earlier seen wins tie
                b.firstSeenIndex.compareTo(a.firstSeenIndex)
            }
        ) ?: buckets.first()
    }

    /**
     * Computes grouped artists alongside canonical alias maps without mutating global state.
     */
    fun groupSongsWithAliases(songs: List<Song>): ArtistGroupingResult {
        if (songs.isEmpty()) {
            return ArtistGroupingResult(emptyMap(), emptyMap(), emptyMap())
        }

        val knownBucketsByNorm = LinkedHashMap<String, RawArtistBucket>()
        val knownBucketsByRawLower = LinkedHashMap<String, RawArtistBucket>()
        val knownBucketsByCompact = LinkedHashMap<String, RawArtistBucket>()
        val unknownBuckets = LinkedHashMap<String, RawArtistBucket>()
        var seenSeq = 0

        fun addToken(rawToken: String, song: Song, isUnknown: Boolean) {
            if (isUnknown) {
                val key = rawToken.lowercase(Locale.ROOT)
                val bucket = unknownBuckets[key]
                if (bucket == null) {
                    unknownBuckets[key] = RawArtistBucket(
                        rawDisplay = rawToken,
                        tokens = emptyList(),
                        normKey = key,
                        compact = key,
                        songs = LinkedHashSet<Song>().apply { add(song) },
                        occurrenceCount = 1,
                        firstSeenIndex = seenSeq++
                    )
                } else {
                    bucket.songs.add(song)
                    bucket.occurrenceCount++
                }
                return
            }

            val rawLower = rawToken.lowercase(Locale.ROOT)
            val existingRaw = knownBucketsByRawLower[rawLower]
            if (existingRaw != null) {
                existingRaw.songs.add(song)
                existingRaw.occurrenceCount++
                return
            }

            val tokens = normalizeArtistTokens(rawToken)
            val normKey = tokens.joinToString(" ").ifBlank { rawLower }
            val compact = tokens.joinToString("").ifBlank { rawLower }
            val bucket = RawArtistBucket(
                rawDisplay = rawToken,
                tokens = tokens,
                normKey = normKey,
                compact = compact,
                songs = LinkedHashSet<Song>().apply { add(song) },
                occurrenceCount = 1,
                firstSeenIndex = seenSeq++
            )
            knownBucketsByRawLower[rawLower] = bucket
            if (!knownBucketsByNorm.containsKey(normKey)) {
                knownBucketsByNorm[normKey] = bucket
            }
            if (compact.length >= 6 && !knownBucketsByCompact.containsKey(compact)) {
                knownBucketsByCompact[compact] = bucket
            }
        }

        for (song in songs) {
            val tokens = splitArtists(song.displayArtist)
            if (tokens.isEmpty()) {
                val fallback = song.displayArtist.trim().ifBlank { "Unknown Artist" }
                addToken(fallback, song, isUnknown = true)
            } else {
                for (artist in tokens) {
                    addToken(artist, song, isUnknown = false)
                }
            }
        }

        // Phase A: Exact normalized (and >=6-char compact) bucket clustering
        val phaseAClustersByKey = LinkedHashMap<String, ArtistCluster>()
        val phaseAClusterByCompact = HashMap<String, ArtistCluster>()
        var nextClusterId = 0

        for (bucket in knownBucketsByRawLower.values) {
            val targetCluster = phaseAClustersByKey[bucket.normKey]
                ?: (if (bucket.compact.length >= 6) phaseAClusterByCompact[bucket.compact] else null)

            if (targetCluster != null) {
                targetCluster.buckets.add(bucket)
                targetCluster.songs.addAll(bucket.songs)
                if (bucket.firstSeenIndex < targetCluster.firstSeenIndex) {
                    targetCluster.firstSeenIndex = bucket.firstSeenIndex
                }
                phaseAClustersByKey.putIfAbsent(bucket.normKey, targetCluster)
            } else {
                val cluster = ArtistCluster(
                    id = nextClusterId++,
                    isUnknown = false,
                    representativeTokens = bucket.tokens,
                    buckets = mutableListOf(bucket),
                    songs = LinkedHashSet(bucket.songs),
                    firstSeenIndex = bucket.firstSeenIndex
                )
                phaseAClustersByKey[bucket.normKey] = cluster
                if (bucket.compact.length >= 6) {
                    phaseAClusterByCompact[bucket.compact] = cluster
                }
            }
        }

        val clusters = phaseAClustersByKey.values.distinctBy { it.id }.toMutableList()
        // If a compact match merged a 1-token fused name with a multi-token name, prefer multi-token list
        for (idx in clusters.indices) {
            val c = clusters[idx]
            val bestTokens = c.buckets.maxByOrNull { it.tokens.size }?.tokens
            if (bestTokens != null && bestTokens.size > c.representativeTokens.size) {
                clusters[idx] = c.copy(representativeTokens = bestTokens)
            }
        }

        // Phase B: Multi-token fuzzy cluster merging using token-bucket indexing (O(K) typical)
        val clusterCount = clusters.size
        val parent = IntArray(clusterCount) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var curr = x
            while (curr != root) {
                val next = parent[curr]
                parent[curr] = root
                curr = next
            }
            return root
        }

        val multiTokenBuckets = HashMap<Pair<Int, String>, MutableList<Int>>()
        for (idx in clusters.indices) {
            val tokens = clusters[idx].representativeTokens
            if (tokens.size >= 2) {
                for (tok in tokens) {
                    multiTokenBuckets.getOrPut(tokens.size to tok) { ArrayList() }.add(idx)
                }
            }
        }

        for (indices in multiTokenBuckets.values) {
            if (indices.size < 2) continue
            for (i in 0 until indices.size) {
                for (j in i + 1 until indices.size) {
                    val rootA = find(indices[i])
                    val rootB = find(indices[j])
                    if (rootA == rootB) continue
                    val repA = clusters[rootA].representativeTokens
                    val repB = clusters[rootB].representativeTokens
                    if (areMultiTokenFuzzyMatch(repA, repB)) {
                        // Prefer keeping the root with stronger canonical display as parent
                        val bestA = pickCanonicalDisplay(clusters[rootA].buckets)
                        val bestB = pickCanonicalDisplay(clusters[rootB].buckets)
                        val keepA = pickCanonicalDisplay(listOf(bestA, bestB)) === bestA
                        val winner = if (keepA) rootA else rootB
                        val loser = if (keepA) rootB else rootA
                        parent[loser] = winner
                        clusters[winner].buckets.addAll(clusters[loser].buckets)
                        clusters[winner].songs.addAll(clusters[loser].songs)
                        clusters[winner].firstSeenIndex =
                            minOf(clusters[winner].firstSeenIndex, clusters[loser].firstSeenIndex)
                    }
                }
            }
        }

        // Phase C: Unambiguous single-token -> fuller multi-token merging (including initialisms like SPB / S.P.B)
        val fullerClustersByFirstToken = HashMap<String, MutableSet<Int>>()
        val fullerClustersByAcronym = HashMap<String, MutableSet<Int>>()
        for (idx in clusters.indices) {
            val root = find(idx)
            if (root != idx) continue
            val cluster = clusters[root]
            if (cluster.representativeTokens.size >= 2) {
                for (bucket in cluster.buckets) {
                    val firstTok = bucket.tokens.firstOrNull() ?: continue
                    fullerClustersByFirstToken.getOrPut(firstTok) { LinkedHashSet() }.add(root)
                    val acronym = extractInitialAcronym(bucket.tokens, bucket.rawDisplay)
                    if (acronym != null) {
                        fullerClustersByAcronym.getOrPut(acronym) { LinkedHashSet() }.add(root)
                    }
                }
            }
        }

        for (idx in clusters.indices) {
            val root = find(idx)
            if (root != idx) continue
            val cluster = clusters[root]
            if (cluster.representativeTokens.size == 1) {
                val singleToken = cluster.representativeTokens[0]
                if (singleToken in NON_MERGEABLE_SINGLE_TOKENS) continue
                val matchingFuller = when {
                    singleToken.length >= 4 -> fullerClustersByFirstToken[singleToken]
                    else -> null
                } ?: if (singleToken.length in 3..5) fullerClustersByAcronym[singleToken] else null
                if (matchingFuller != null && matchingFuller.size == 1) {
                    val targetRoot = matchingFuller.first()
                    if (targetRoot != root) {
                        parent[root] = targetRoot
                        clusters[targetRoot].buckets.addAll(cluster.buckets)
                        clusters[targetRoot].songs.addAll(cluster.songs)
                        clusters[targetRoot].firstSeenIndex =
                            minOf(clusters[targetRoot].firstSeenIndex, cluster.firstSeenIndex)
                    }
                }
            }
        }

        // Phase D: Build sorted output map + canonical alias maps
        val finalClusters = ArrayList<ArtistCluster>(clusters.size + unknownBuckets.size)
        for (idx in clusters.indices) {
            if (find(idx) == idx) {
                finalClusters.add(clusters[idx])
            }
        }
        for (unknownBucket in unknownBuckets.values) {
            finalClusters.add(
                ArtistCluster(
                    id = nextClusterId++,
                    isUnknown = true,
                    representativeTokens = emptyList(),
                    buckets = mutableListOf(unknownBucket),
                    songs = unknownBucket.songs,
                    firstSeenIndex = unknownBucket.firstSeenIndex
                )
            )
        }
        finalClusters.sortBy { it.firstSeenIndex }

        val finalMap = LinkedHashMap<String, List<Song>>(finalClusters.size)
        val aliasToCanonical = HashMap<String, String>()
        val canonicalDisplayByKey = HashMap<String, String>()

        for (cluster in finalClusters) {
            val chosen = pickCanonicalDisplay(cluster.buckets)
            val display = chosen.rawDisplay
            val existingSongs = finalMap[display]
            finalMap[display] = if (existingSongs == null) {
                cluster.songs.toList()
            } else {
                (existingSongs + cluster.songs).distinct()
            }

            if (!cluster.isUnknown) {
                val canonicalNorm = chosen.normKey
                canonicalDisplayByKey[canonicalNorm] = display
                for (bucket in cluster.buckets) {
                    aliasToCanonical[bucket.normKey] = canonicalNorm
                    aliasToCanonical[bucket.rawDisplay.lowercase(Locale.ROOT)] = canonicalNorm
                }
            }
        }

        return ArtistGroupingResult(
            groupedSongs = finalMap,
            aliasToCanonical = aliasToCanonical,
            canonicalDisplayByKey = canonicalDisplayByKey
        )
    }

    fun buildArtistAliasMap(songs: List<Song>): Map<String, String> =
        groupSongsWithAliases(songs).aliasToCanonical

    /**
     * Groups a list of songs by individual artist name so songs with comma-separated artists,
     * punctuation/diacritic variants, multi-token typos, or unambiguous mononym aliases appear
     * under one canonical artist cleanly without duplicate songs.
     * Also atomically refreshes the thread-safe `@Volatile` alias snapshot used by
     * [songMatchesArtist] and [extractCollaborators].
     */
    fun groupSongsByIndividualArtist(songs: List<Song>): Map<String, List<Song>> {
        val result = groupSongsWithAliases(songs)
        aliasIndexSnapshot = ArtistAliasIndex(
            aliasToCanonical = result.aliasToCanonical,
            canonicalDisplayByKey = result.canonicalDisplayByKey
        )
        return result.groupedSongs
    }

    /**
     * Cleans site/watermark noise from [rawArtist] and maps each collaborator through the
     * unambiguous canonical artist alias map so local file sync saves clean, consistent
     * normalized artist names (e.g. "Anirudh Ravichander -Masstamilan" -> "Anirudh Ravichander",
     * "SPB" -> "S.P. Balasubrahmanyam", "AR Rahman" -> "A.R. Rahman").
     */
    fun resolveCanonicalArtistTag(
        rawArtist: String,
        aliasMap: Map<String, String> = aliasIndexSnapshot.aliasToCanonical,
        canonicalDisplayMap: Map<String, String> = aliasIndexSnapshot.canonicalDisplayByKey
    ): String {
        val cleaned = TagCleaner.cleanArtist(rawArtist)
        if (cleaned.isBlank() || cleaned.equals("Unknown Artist", ignoreCase = true)) {
            return "Unknown Artist"
        }
        val parts = splitArtists(cleaned)
        if (parts.isEmpty()) return cleaned

        val seenNorm = LinkedHashSet<String>()
        val resolved = ArrayList<String>(parts.size)
        for (part in parts) {
            val normKey = normalizeArtistKey(part)
            val canonKey = aliasMap[normKey]
                ?: aliasMap[part.lowercase(Locale.ROOT)]
                ?: normKey
            val display = canonicalDisplayMap[canonKey]?.takeIf { it.isNotBlank() } ?: part
            val dedupeKey = canonKey.ifBlank { display.lowercase(Locale.ROOT) }
            if (seenNorm.add(dedupeKey)) {
                resolved.add(display)
            }
        }
        return if (resolved.isEmpty()) cleaned else resolved.joinToString(", ")
    }

    /**
     * Returns other artists that collaborate with [mainArtist] across [songs], excluding
     * canonical/fuzzy variants of [mainArtist] and deduplicating variant collaborator spellings.
     */
    fun extractCollaborators(songs: List<Song>, mainArtist: String): List<String> {
        val snapshot = aliasIndexSnapshot
        return extractCollaborators(
            songs = songs,
            mainArtist = mainArtist,
            aliasMap = snapshot.aliasToCanonical,
            canonicalDisplayMap = snapshot.canonicalDisplayByKey
        )
    }

    /**
     * Pure overload of [extractCollaborators] accepting explicit alias maps for deterministic tests.
     */
    fun extractCollaborators(
        songs: List<Song>,
        mainArtist: String,
        aliasMap: Map<String, String>,
        canonicalDisplayMap: Map<String, String> = emptyMap()
    ): List<String> {
        val seenKeys = ArrayList<String>()
        val seenTokensList = ArrayList<List<String>>()
        val collaborators = ArrayList<String>()

        for (song in songs) {
            for (token in splitArtists(song.displayArtist)) {
                if (areArtistsEquivalent(token, mainArtist, aliasMap)) continue

                val normTokens = normalizeArtistTokens(token)
                val normKey = normTokens.joinToString(" ").ifBlank { token.lowercase(Locale.ROOT) }
                val canonKey = aliasMap[normKey] ?: normKey

                val alreadySeen = seenKeys.any { it == canonKey } ||
                    seenTokensList.any { existingTokens -> areMultiTokenFuzzyMatch(existingTokens, normTokens) }

                if (!alreadySeen) {
                    seenKeys.add(canonKey)
                    seenTokensList.add(normTokens)
                    val display = canonicalDisplayMap[canonKey]?.takeIf { it.isNotBlank() } ?: token
                    collaborators.add(display)
                }
            }
        }
        return collaborators
    }
}
