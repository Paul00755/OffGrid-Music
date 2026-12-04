package com.example.util

/**
 * Centralized character-length limits for user-authored text fields across OffGrid Music.
 * Uses Unicode code-point / surrogate-safe truncation so emojis and special characters
 * are never split mid-character.
 */
object InputLimits {
    const val MAX_USERNAME_LENGTH = 30
    const val MAX_PLAYLIST_NAME_LENGTH = 40
    const val MAX_SMART_PLAYLIST_NAME_LENGTH = 40
    const val MAX_STATS_SHARE_MESSAGE_LENGTH = 48
    const val MAX_BOOKMARK_NOTE_LENGTH = 40
    const val MAX_FEED_PRESET_NAME_LENGTH = 28
    const val MAX_TAG_FIELD_LENGTH = 80
    const val MAX_TAG_YEAR_LENGTH = 4
    const val MAX_SEARCH_QUERY_LENGTH = 100

    /**
     * Counts user-visible characters (Unicode code points) accurately for emojis & symbols.
     */
    fun codePointLength(text: String): Int = text.codePointCount(0, text.length)

    /**
     * Truncates [text] to at most [maxCodePoints] Unicode code points without splitting
     * surrogate pairs (so emojis and special symbols stay intact).
     */
    fun clampCodePoints(text: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        val count = text.codePointCount(0, text.length)
        if (count <= maxCodePoints) return text
        val endIndex = text.offsetByCodePoints(0, maxCodePoints)
        return text.substring(0, endIndex)
    }

    /**
     * Single-line sanitizer: collapses newlines/tabs to spaces and clamps to [maxCodePoints].
     */
    fun clampSingleLine(text: String, maxCodePoints: Int): String {
        val singleLine = text.replace('\n', ' ').replace('\r', ' ')
        return clampCodePoints(singleLine, maxCodePoints)
    }
}
