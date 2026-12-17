package com.example.util

import com.example.data.model.Song

/**
 * Helpers for parsing, matching, and presenting single and comma-separated multiple artists.
 */
object ArtistUtils {

    private val UNKNOWN_ARTIST_NAMES = setOf(
        "<unknown>",
        "unknown",
        "unknown artist",
        "various",
        "various artists",
        "n/a",
        "none"
    )

    private val SPLIT_REGEX = Regex(
        """\s*(?:,|;|\bfeaturing\b|\b(?:feat|ft)(?:\.|\b))\s*""",
        RegexOption.IGNORE_CASE
    )

    fun isUnknownArtist(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isBlank() || trimmed.lowercase() in UNKNOWN_ARTIST_NAMES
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
            val key = cleaned.lowercase()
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
     * Returns true if [songArtist] belongs to [targetArtist] either directly or as one of its
     * comma/collaborator tokens.
     */
    fun songMatchesArtist(songArtist: String, targetArtist: String): Boolean {
        val target = targetArtist.trim()
        if (target.isBlank()) return false
        if (songArtist.trim().equals(target, ignoreCase = true)) return true
        return splitArtists(songArtist).any { it.equals(target, ignoreCase = true) }
    }

    /**
     * Groups a list of songs by individual artist name so songs with comma-separated artists
     * (e.g. "Anirudh Ravichander, Jonita Gandhi") appear under each artist cleanly without duplicate songs.
     */
    fun groupSongsByIndividualArtist(songs: List<Song>): Map<String, List<Song>> {
        val canonicalNameByLower = LinkedHashMap<String, String>()
        val grouped = LinkedHashMap<String, LinkedHashSet<Song>>()

        for (song in songs) {
            val tokens = splitArtists(song.displayArtist)
            if (tokens.isEmpty()) {
                val fallback = song.displayArtist.trim().ifBlank { "Unknown Artist" }
                val key = fallback.lowercase()
                canonicalNameByLower.putIfAbsent(key, fallback)
                grouped.getOrPut(key) { LinkedHashSet() }.add(song)
            } else {
                for (artist in tokens) {
                    val key = artist.lowercase()
                    canonicalNameByLower.putIfAbsent(key, artist)
                    grouped.getOrPut(key) { LinkedHashSet() }.add(song)
                }
            }
        }

        val finalMap = LinkedHashMap<String, List<Song>>(grouped.size)
        for ((key, songSet) in grouped) {
            val display = canonicalNameByLower[key] ?: key
            finalMap[display] = songSet.toList()
        }
        return finalMap
    }

    /**
     * Returns other artists that collaborate with [mainArtist] across [songs].
     */
    fun extractCollaborators(songs: List<Song>, mainArtist: String): List<String> {
        val mainLower = mainArtist.trim().lowercase()
        val seen = LinkedHashSet<String>()
        val collaborators = ArrayList<String>()
        for (song in songs) {
            for (token in splitArtists(song.displayArtist)) {
                val lower = token.lowercase()
                if (lower != mainLower && seen.add(lower)) {
                    collaborators.add(token)
                }
            }
        }
        return collaborators
    }
}
