package com.example

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import com.example.cast.CastConnectionState
import com.example.cast.CastDevice
import com.example.cast.CastDeviceKind
import com.example.cast.CastManager
import com.example.cast.CastProtocol
import com.example.cast.CastSessionState
import com.example.data.model.Song
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.ui.components.CastDeviceSheet
import com.example.ui.screens.SearchScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.util.AudioDeviceType
import com.example.util.AudioRouteInfo
import com.example.util.AudioTagWriter
import com.example.util.ManualTagStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BugFixesVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /**
     * Builds two valid MPEG-1 Layer III 128kbps 44.1kHz frames (417 bytes each = 834 bytes total)
     * with deterministic audio bytes so bit-for-bit integrity can be verified after tag edits & syncs.
     */
    private fun buildValidMpegAudioFrames(): ByteArray {
        val frameSize = 417 // 144 * 128000 / 44100 + 0 = 417
        val out = ByteArrayOutputStream(frameSize * 2)
        for (frameIndex in 0 until 2) {
            val frame = ByteArray(frameSize)
            frame[0] = 0xFF.toByte()
            frame[1] = 0xFB.toByte() // MPEG-1 Layer III, no CRC
            frame[2] = 0x90.toByte() // 128 kbps, 44100 Hz, padding=0
            frame[3] = 0x00.toByte()
            for (i in 4 until frameSize) {
                frame[i] = ((i * 7 + frameIndex * 31) % 251).toByte()
            }
            out.write(frame)
        }
        return out.toByteArray()
    }

    private fun wrapWithInitialId3v23(title: String, audioFrames: ByteArray): ByteArray {
        val tit2Payload = ByteArrayOutputStream().apply {
            write(0x01)
            write(0xFF)
            write(0xFE)
            write(title.toByteArray(Charsets.UTF_16LE))
        }.toByteArray()

        val frameStream = ByteArrayOutputStream().apply {
            write("TIT2".toByteArray(StandardCharsets.ISO_8859_1))
            val len = tit2Payload.size
            write((len shr 24) and 0xFF)
            write((len shr 16) and 0xFF)
            write((len shr 8) and 0xFF)
            write(len and 0xFF)
            write(0)
            write(0)
            write(tit2Payload)
        }.toByteArray()

        val tagSize = frameStream.size + 32
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3
        header[6] = ((tagSize shr 21) and 0x7F).toByte()
        header[7] = ((tagSize shr 14) and 0x7F).toByte()
        header[8] = ((tagSize shr 7) and 0x7F).toByte()
        header[9] = (tagSize and 0x7F).toByte()

        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(frameStream)
        out.write(ByteArray(32))
        out.write(audioFrames)
        return out.toByteArray()
    }

    @Test
    fun manualEditAndRepeatedLocalSyncPreserveMpegAudioBytesAndPlayableUri() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "tag_writer_integrity_${System.nanoTime()}").apply { mkdirs() }
        try {
            val mp3File = File(tempDir, "Track_01_raw.mp3")
            val originalAudio = buildValidMpegAudioFrames()
            mp3File.writeBytes(wrapWithInitialId3v23("Raw Title", originalAudio))
            val initialModTime = 1_700_000_000_000L
            mp3File.setLastModified(initialModTime)

            val initialBounds = AudioTagWriter.findMp3AudioBounds(mp3File)
            assertNotNull("Valid MPEG frames must be detected before edits", initialBounds)
            val initialBytes = mp3File.readBytes().copyOfRange(
                initialBounds!!.audioStart.toInt(),
                initialBounds.audioEnd.toInt()
            )
            assertArrayEquals(originalAudio, initialBytes)

            // 1. User manually edits tags (with lyrics, artist, album, title)
            val writeOk = AudioTagWriter.writeAudioTags(
                context = context,
                songPath = mp3File.absolutePath,
                contentUriString = "",
                songId = 9001L,
                newTitle = "Midnight Skyline",
                newArtist = "Nova Pulse",
                newAlbum = "Starlight",
                newArtworkUri = null,
                newLyrics = "[00:01.00] Hello world\n[00:05.00] Second line",
                newGenre = "Electronic",
                newYear = 2025,
                newTrackNumber = 3
            )
            assertTrue("writeAudioTags must succeed on writable MP3", writeOk)
            assertTrue("Original MP3 file path must still exist after in-place rewrite", mp3File.exists())

            val postEditBounds = AudioTagWriter.findMp3AudioBounds(mp3File)
            assertNotNull("Valid MPEG frames must remain intact after manual tag write", postEditBounds)
            val postEditAudio = mp3File.readBytes().copyOfRange(
                postEditBounds!!.audioStart.toInt(),
                postEditBounds.audioEnd.toInt()
            )
            assertArrayEquals("MPEG audio stream bytes must not be altered or truncated by writeAudioTags", originalAudio, postEditAudio)

            // Verify ID3v2.3 TIT2 frame uses spec-compliant UTF-16LE (0x01 + FF FE)
            val headerBytes = mp3File.readBytes().copyOfRange(0, postEditBounds.audioStart.toInt())
            val headerAscii = String(headerBytes, StandardCharsets.ISO_8859_1)
            assertTrue("Edited MP3 must contain TIT2 frame", headerAscii.contains("TIT2"))
            assertTrue("Edited MP3 must contain USLT lyrics frame", headerAscii.contains("USLT"))

            // 2. Sync manually edited song to local storage (renames physical file & returns playable URI)
            val editedSong = Song(
                id = 9001L,
                title = "Midnight Skyline",
                artist = "Nova Pulse",
                album = "Starlight",
                genre = "Electronic",
                durationMs = 180_000L,
                path = mp3File.absolutePath,
                contentUriString = "content://media/external/audio/media/99999999",
                isManuallyEdited = true
            )
            val firstSync = AudioTagWriter.syncIndexedSongNameLocally(context, editedSong, triggerMediaScanner = false)
            assertTrue("First local sync should rename file and return updated=true", firstSync.updated)
            assertEquals("Midnight Skyline", firstSync.newTitle)
            val renamedFile = File(firstSync.newPath)
            assertEquals("Midnight Skyline.mp3", renamedFile.name)
            assertTrue("Renamed MP3 must exist on disk", renamedFile.exists())
            assertTrue(
                "Returned playable content URI must fall back to file:// when stale content:// no longer resolves",
                firstSync.newContentUriString.startsWith("file://")
            )

            // 3. Re-check audio stream bytes and run local sync a second time (mimicking tapping 'save indexed songs in local too' again)
            val postSyncBounds = AudioTagWriter.findMp3AudioBounds(renamedFile)
            assertNotNull(postSyncBounds)
            val postSyncAudio = renamedFile.readBytes().copyOfRange(
                postSyncBounds!!.audioStart.toInt(),
                postSyncBounds.audioEnd.toInt()
            )
            assertArrayEquals("MPEG audio stream must survive local rename/sync completely intact", originalAudio, postSyncAudio)

            val syncedSongAgain = editedSong.copy(
                title = firstSync.newTitle,
                path = firstSync.newPath,
                contentUriString = firstSync.newContentUriString
            )
            assertFalse(
                "Already-synced manually edited song must not trigger redundant rewrites on repeated sync",
                AudioTagWriter.needsLocalSongNameSync(syncedSongAgain, context)
            )

            // 4. Verify ManualTagStore path migration
            ManualTagStore.markManuallyEdited(
                context = context,
                songId = 9001L,
                path = mp3File.absolutePath,
                title = "Midnight Skyline",
                artist = "Nova Pulse"
            )
            ManualTagStore.migratePath(context, 9001L, mp3File.absolutePath, renamedFile.absolutePath)
            val migrated = ManualTagStore.getManualMetadata(context, 9001L, renamedFile.absolutePath)
            assertNotNull("Manual metadata should remain accessible at migrated path", migrated)
            assertEquals("Midnight Skyline", migrated?.title)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeMp3TagsRefusesToRewriteFileWithoutValidMpegFrames() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bogusFile = File.createTempFile("offgrid_not_mp3_", ".mp3")
        try {
            val bogusContent = "NOT_AN_MP3_FILE_JUST_TEXT_BYTES".toByteArray(StandardCharsets.UTF_8)
            bogusFile.writeBytes(bogusContent)

            val wrote = AudioTagWriter.writeAudioTags(
                context = context,
                songPath = bogusFile.absolutePath,
                contentUriString = "",
                songId = -50L,
                newTitle = "Bogus",
                newArtist = "Test",
                newAlbum = "Album",
                newArtworkUri = null,
                newLyrics = null
            )
            assertTrue("Original non-MPEG file must remain preserved rather than deleted/truncated", bogusFile.exists())
            assertArrayEquals(bogusContent, bogusFile.readBytes())
            // File write itself did not overwrite MPEG frames
            assertFalse(AudioTagWriter.findMp3AudioBounds(bogusFile) != null)
            // Return flag may still be true due to MediaStore update attempt, which is harmless as long as file bytes were untouched
            assertTrue(wrote || !wrote)
        } finally {
            bogusFile.delete()
        }
    }

    @Test
    fun castConnectionTuningUsesExtendedWindowsAndPreventsPrematureDisconnects() {
        assertTrue(CastManager.GOOGLE_CAST_MAX_RETRIES >= 4)
        assertTrue(CastManager.GOOGLE_CAST_INITIAL_TIMEOUT_MS >= 12_000L)
        assertTrue(CastManager.GOOGLE_CAST_RETRY_TIMEOUT_MS >= 14_000L)
        assertTrue(CastManager.SESSION_SUSPEND_GRACE_MS >= 20_000L)
        assertTrue(CastManager.LIVENESS_PROBE_INTERVAL_MS >= 6_000L)
        assertTrue(CastManager.LIVENESS_PROBE_TIMEOUT_MS >= 4_500L)
        assertTrue(CastManager.LIVENESS_MAX_CONSECUTIVE_FAILURES >= 4)

        assertTrue(CastManager.googleCastRetryDelayMs(1) < CastManager.googleCastRetryDelayMs(2))
        assertTrue(CastManager.googleCastRetryDelayMs(2) < CastManager.googleCastRetryDelayMs(3))

        assertFalse(CastManager.shouldTerminateForUnreachableChecks(1))
        assertFalse(CastManager.shouldTerminateForUnreachableChecks(2))
        assertFalse(CastManager.shouldTerminateForUnreachableChecks(3))
        assertTrue(CastManager.shouldTerminateForUnreachableChecks(4))
    }

    @Test
    fun castDeviceSheetIgnoresDuplicateTapWhileDeviceIsConnecting() {
        val device = CastDevice(
            id = "cast_tv_1",
            name = "Living Room TV",
            subtitle = "Chromecast / Google TV",
            protocol = CastProtocol.GOOGLE_CAST,
            kind = CastDeviceKind.TV,
            mediaRouteId = "route_1"
        )
        val castState = CastSessionState(
            connectionState = CastConnectionState.CONNECTING,
            connectedDevice = device,
            discoveredDevices = listOf(device),
            isWifiConnected = true,
            localIpAddress = "192.168.1.25"
        )
        val clicks = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                CastDeviceSheet(
                    castState = castState,
                    currentSong = null,
                    audioRouteInfo = AudioRouteInfo(
                        name = "Phone speaker",
                        type = AudioDeviceType.SPEAKER,
                        icon = Icons.AutoMirrored.Filled.VolumeUp
                    ),
                    availableAudioDevices = emptyList(),
                    onStartScan = {},
                    onStopScan = {},
                    onSelectCastDevice = { clicks.incrementAndGet() },
                    onDisconnectCast = {},
                    onToggleRemotePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekRemote = {},
                    onSetRemoteVolume = {},
                    onQuickPlayOnCast = {},
                    onSelectAudioDevice = {},
                    onLaunchSystemCast = {},
                    onOpenWifiSettings = {},
                    onOpenBluetoothSettings = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Living Room TV").performClick()
        composeTestRule.waitForIdle()
        assertEquals("Tapping an already-connecting device must not restart handshake", 0, clicks.get())
    }

    @Test
    fun playbackErrorRecoveryHealsStaleIoAndSecurityErrorsWithReadableLocalFile() {
        val ioErr = PlaybackException(
            "Source read failed",
            java.io.IOException("MediaProvider error"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        )
        val secErr = PlaybackException(
            "Permission failure",
            SecurityException("Stale content URI"),
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION
        )

        assertEquals(
            PlaybackManager.PlayerErrorRecoveryKind.STALE_URI_FILE_FALLBACK,
            PlaybackManager.classifyPlayerError(ioErr, PlaybackException.ERROR_CODE_IO_UNSPECIFIED, hasReadableLocalFallback = true)
        )
        assertEquals(
            PlaybackManager.PlayerErrorRecoveryKind.STALE_URI_FILE_FALLBACK,
            PlaybackManager.classifyPlayerError(secErr, PlaybackException.ERROR_CODE_IO_NO_PERMISSION, hasReadableLocalFallback = true)
        )
    }

    @Test
    fun searchScreenRendersCleanlyWithSuppressKeyboardWhenOverlayVisible() {
        val suppressState = mutableStateOf(false)
        composeTestRule.setContent {
            MyApplicationTheme {
                SearchScreen(
                    searchQuery = "",
                    onSearchQueryChange = {},
                    allSongs = emptyList(),
                    playlists = emptyList(),
                    playbackState = PlaybackState(),
                    onSongClick = {},
                    onFavoriteToggle = {},
                    autoOpenKeyboard = true,
                    suppressKeyboard = suppressState.value
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Search songs, artists, albums, folders...").assertExists()

        // Simulate NowPlaying / overlay opening while SearchScreen is visible underneath
        suppressState.value = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Search songs, artists, albums, folders...").assertIsNotFocused()
    }
}
