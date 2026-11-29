package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.PlaybackException
import com.example.jam.JamFeatureController
import com.example.jam.JamRepository
import com.example.jam.JamTrack
import com.example.jam.dualDurationBuckets
import com.example.jam.interleaveMatchKeysByTier
import com.example.jam.jamLibraryMatchKeys
import com.example.jam.phoneticJamNormalize
import com.example.service.PlaybackManager
import com.example.ui.components.UpdateNotesDialog
import com.example.update.AppUpdateRepository
import com.example.update.AppVersion
import com.example.update.ReleaseInfo
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class JamSyncMatchCleanupAndUpdateNotesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun diagnosticsErrorClassifierCatchesSonicCrashAndStaleMediaUri() {
        val sonicCause = ArrayIndexOutOfBoundsException("src.length=15648 srcPos=0 dst.length=6780 dstPos=-168 length=220").apply {
            stackTrace = arrayOf(
                StackTraceElement("androidx.media3.common.audio.Sonic", "insertPitchPeriod", "Sonic.java", 369),
                StackTraceElement("androidx.media3.common.audio.SonicAudioProcessor", "queueEndOfStream", "SonicAudioProcessor.java", 232)
            )
        }
        val wrappedSonic = RuntimeException("Unexpected runtime error", sonicCause)
        assertEquals(
            PlaybackManager.PlayerErrorRecoveryKind.SONIC_AUDIO_PROCESSOR_RESET,
            PlaybackManager.classifyPlayerError(
                error = wrappedSonic,
                errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
                hasReadableLocalFallback = false
            )
        )

        val staleMediaStoreErr = FileNotFoundException("No item at content://media/external/audio/media/146605")
        assertEquals(
            PlaybackManager.PlayerErrorRecoveryKind.STALE_URI_FILE_FALLBACK,
            PlaybackManager.classifyPlayerError(
                error = staleMediaStoreErr,
                errorCode = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                hasReadableLocalFallback = true
            )
        )
        assertEquals(
            PlaybackManager.PlayerErrorRecoveryKind.MISSING_FILE_SKIP,
            PlaybackManager.classifyPlayerError(
                error = staleMediaStoreErr,
                errorCode = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                hasReadableLocalFallback = false
            )
        )
    }

    @Test
    fun jamMatchingCoversPhoneticTransliterationAlbumDurationFilenameAndZeroTruncationForLargeLibraries() {
        val salt = "jam_salt_test"

        // 1. Phonetic transliteration match (Aadungada Yennai Suththi vs Adungada Ennai Suthi)
        assertEquals(
            phoneticJamNormalize("Aadungada Yennai Suththi"),
            phoneticJamNormalize("Adungada Ennai Suthi")
        )
        val t1a = JamTrack("a", "Aadungada Yennai Suththi - MassTamilan.fm", "Yuvan Shankar Raja", "Pokkiri", 268_000L)
        val t1b = JamTrack("b", "Adungada Ennai Suthi (From Pokkiri)", "Yuvan", "Pokkiri", 270_500L)
        assertTrue(
            "Phonetic transliteration variants should match",
            jamLibraryMatchKeys(t1a, null, salt).toSet()
                .intersect(jamLibraryMatchKeys(t1b, null, salt).toSet())
                .isNotEmpty()
        )

        // 2. Non-title signal: Tamil Unicode title vs English title on same movie album + tight duration
        val t2a = JamTrack("c", "அலைகடல்", "A.R. Rahman, Antara Nandy", "Ponniyin Selvan Part 1", 232_000L)
        val t2b = JamTrack("d", "Alaikadal", "Antara Nandy", "Ponniyin Selvan Part 1 (Tamil)", 233_200L)
        assertTrue(
            "Non-title album+duration signal should match across different title scripts",
            jamLibraryMatchKeys(t2a, null, salt).toSet()
                .intersect(jamLibraryMatchKeys(t2b, null, salt).toSet())
                .isNotEmpty()
        )

        // 3. Filename fallback when ID3 title is blank/generic
        val t3a = JamTrack("e", "Track 04", "Unknown Artist", "Unknown Album", 215_000L)
        val t3b = JamTrack("f", "Aasa Kooda", "Sai Abhyankkar", "Indie", 216_500L)
        assertTrue(
            "Filename fallback should recover generic ID3 title",
            jamLibraryMatchKeys(t3a, null, salt, sourcePath = "/storage/emulated/0/Music/04 - Aasa Kooda (320kbps).mp3").toSet()
                .intersect(jamLibraryMatchKeys(t3b, null, salt).toSet())
                .isNotEmpty()
        )

        // 4. Dual-bucket half-step overlap guarantees full ±3s tolerance with only 2 keys
        for (base in listOf(179_800L, 180_000L, 182_900L, 185_500L)) {
            val b1 = dualDurationBuckets(base, windowMs = 6_000L).toSet()
            val b2 = dualDurationBuckets(base + 2_900L, windowMs = 6_000L).toSet()
            assertEquals(2, b1.size)
            assertTrue("±2.9s must overlap in 6s dual buckets", b1.intersect(b2).isNotEmpty())
        }

        // 5. Large 1,500-song library fits under 20,000 key budget & tail song is NEVER truncated
        val perSongKeys = (1..1_500).map { i ->
            val track = JamTrack("id_$i", "Song Title $i", "Artist $i", "Album $i", 180_000L + (i * 137L))
            jamLibraryMatchKeys(track, "af1:fp_$i", salt)
        }
        val published = interleaveMatchKeysByTier(perSongKeys, JamRepository.MAX_LIBRARY_MATCH_KEYS).toSet()
        assertTrue("Published keys should stay <= 20,000", published.size <= JamRepository.MAX_LIBRARY_MATCH_KEYS)
        val lastSongPrimaryKeys = perSongKeys.last().take(3)
        assertTrue(
            "Tail song #1500 must have its primary keys published without truncation",
            lastSongPrimaryKeys.all { it in published }
        )
    }

    @Test
    fun cloudCleanupRetentionThresholdIsExactlyTwoDays() {
        val nowMs = 1_800_000_000_000L
        val twoDaysMs = 2L * 24L * 60L * 60L * 1000L

        assertFalse("Session 1 minute old must NOT be deleted", JamRepository.isExpiredForCloudCleanup(nowMs - 60_000L, nowMs))
        assertFalse("Session 47h59m old must NOT be deleted", JamRepository.isExpiredForCloudCleanup(nowMs - twoDaysMs + 60_000L, nowMs))
        assertTrue("Session exactly 48h old MUST be deleted", JamRepository.isExpiredForCloudCleanup(nowMs - twoDaysMs, nowMs))
        assertTrue("Session 5 days old MUST be deleted", JamRepository.isExpiredForCloudCleanup(nowMs - (5L * 24L * 3600L * 1000L), nowMs))
        assertFalse("Invalid 0 timestamp must NOT be deleted", JamRepository.isExpiredForCloudCleanup(0L, nowMs))
    }

    @Test
    fun updateNotesSelectsCurrentAndLastTwoPreviousVersionsAndRendersDialog() {
        val installed = AppVersion.parse("1.0.18")
        val githubReleases = listOf(
            ReleaseInfo("v1.0.19", "OffGrid Music v1.0.19", "### Highlights\n- Future version", "2026-12-01T00:00:00Z", "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.19"),
            ReleaseInfo("v1.0.18", "OffGrid Music v1.0.18", "### Highlights\n- Fixed Jam sync stutter\n- Added Update Notes", "2026-11-29T00:00:00Z", "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.18"),
            ReleaseInfo("v1.0.17", "OffGrid Music v1.0.17", "### Highlights\n- Compact Sleep Timer redesign", "2026-11-28T00:00:00Z", "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.17"),
            ReleaseInfo("v1.0.16", "OffGrid Music v1.0.16", "### Highlights\n- Cast sync & Neon Studio dual tone", "2026-11-27T00:00:00Z", "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.16"),
            ReleaseInfo("v1.0.15", "OffGrid Music v1.0.15", "### Highlights\n- Older version", "2026-11-20T00:00:00Z", "https://github.com/Paul00755/OffGrid-Music/releases/tag/v1.0.15")
        )

        val selected = AppUpdateRepository.selectRecentUpdateNotes(githubReleases, installed, maxCount = 3)
        assertEquals(3, selected.size)
        assertEquals("v1.0.18", selected[0].tagName)
        assertEquals("v1.0.17", selected[1].tagName)
        assertEquals("v1.0.16", selected[2].tagName)

        composeRule.setContent {
            UpdateNotesDialog(
                releases = selected,
                currentVersion = "1.0.18",
                isLoading = false,
                onDismiss = {}
            )
        }
        composeRule.onNodeWithTag("update_notes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Version v1.0.18").assertIsDisplayed()
        composeRule.onNodeWithText("Current").assertIsDisplayed()
        composeRule.onNodeWithText("Fixed Jam sync stutter").assertIsDisplayed()
        composeRule.onNodeWithTag("update_notes_card_v1.0.17").assertExists()
        composeRule.onNodeWithTag("update_notes_card_v1.0.16").assertExists()
    }
}
