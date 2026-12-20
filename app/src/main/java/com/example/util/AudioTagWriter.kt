package com.example.util

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

object AudioTagWriter {

    private const val TAG = "AudioTagWriter"

    /**
     * Updates metadata for an audio file on device storage, updating physical tags (ID3v2 for MP3),
     * writing companion .lrc lyrics files, updating MediaStore, and triggering MediaScanner.
     */
    fun writeAudioTags(
        context: Context,
        songPath: String,
        contentUriString: String?,
        songId: Long,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newArtworkUri: String?,
        newLyrics: String?,
        newGenre: String? = null,
        newYear: Int? = null,
        newTrackNumber: Int? = null
    ): Boolean {
        invalidateVerifiedSyncForPath(context, songPath)
        var success = false
        val scanPaths = mutableListOf<String>()
        if (songPath.isNotBlank()) scanPaths.add(songPath)

        try {
            val audioFile = File(songPath)
            if (audioFile.exists()) {
                val originalLastModified = try { audioFile.lastModified() } catch (_: Exception) { 0L }
                val ext = audioFile.extension.lowercase()
                val fileWriteOk = if (ext == "mp3") {
                    writeMp3Tags(
                        file = audioFile,
                        title = newTitle,
                        artist = newArtist,
                        album = newAlbum,
                        genre = newGenre,
                        year = newYear,
                        trackNumber = newTrackNumber,
                        artworkUri = newArtworkUri,
                        lyrics = newLyrics,
                        contentUriString = contentUriString,
                        context = context
                    )
                } else {
                    true
                }

                // Write/update companion .lrc file if lyrics provided (preserving user offset & cleaning old files)
                val lrcPath = updateCompanionLrcFile(context, songId, newTitle, audioFile, newLyrics)
                if (lrcPath != null) scanPaths.add(lrcPath)

                // Save companion artwork image into dedicated .thumbnail directory with unique per-track filename
                updateCompanionArtworkFile(audioFile, songId, newArtworkUri, context)

                if (originalLastModified > 0L && audioFile.exists()) {
                    try { audioFile.setLastModified(originalLastModified) } catch (_: Exception) {}
                }

                if (fileWriteOk) {
                    success = true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error writing physical file tags: ${e.message}", e)
        }

        // Update MediaStore columns
        try {
            updateMediaStoreTags(context, songId, songPath, contentUriString, newTitle, newArtist, newAlbum, newGenre, newYear, newTrackNumber)
            success = true
        } catch (e: Exception) {
            Log.e(TAG, "Error updating MediaStore tags: ${e.message}", e)
        }

        // Trigger MediaScanner to re-index the audio file across Android OS
        try {
            if (scanPaths.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    context,
                    scanPaths.distinct().toTypedArray(),
                    null
                ) { path, uri ->
                    Log.d(TAG, "MediaScanner re-indexed file: $path -> $uri")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "MediaScanner notification failed: ${e.message}", e)
        }

        return success
    }

    private fun updateCompanionArtworkFile(audioFile: File, songId: Long, artworkUri: String?, context: Context): String? {
        try {
            val pathHash = audioFile.absolutePath.trim().lowercase().hashCode().toLong() and 0x7FFFFFFF_FFFFFFFFL
            val uniqueTrackName = if (songId > 0L) "track_${songId}_${pathHash}.jpg" else "track_path_${pathHash}.jpg"

            val parentDir = audioFile.parentFile
            val localThumbDir = if (parentDir != null && parentDir.exists() && parentDir.canWrite()) {
                File(parentDir, ".thumbnail").also { dir ->
                    if (!dir.exists()) dir.mkdirs()
                    try { File(dir, ".nomedia").createNewFile() } catch (_: Exception) {}
                }.takeIf { it.exists() && it.canWrite() }
            } else null

            val appThumbDir = File(context.filesDir, ".thumbnail").also { dir ->
                if (!dir.exists()) dir.mkdirs()
                try { File(dir, ".nomedia").createNewFile() } catch (_: Exception) {}
            }

            val targetDir = localThumbDir ?: appThumbDir
            val companionArtFile = File(targetDir, uniqueTrackName)

            if (artworkUri.isNullOrBlank()) {
                if (companionArtFile.exists() && companionArtFile.canWrite()) {
                    companionArtFile.delete()
                }
                return null
            }

            val imageBytes: ByteArray? = when {
                artworkUri.startsWith("http://") || artworkUri.startsWith("https://") -> {
                    val conn = java.net.URL(artworkUri).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.inputStream.use { it.readBytes() }
                }
                artworkUri.startsWith("file://") -> {
                    val p = Uri.parse(artworkUri).path ?: artworkUri.removePrefix("file://")
                    val f = File(p)
                    if (f.exists()) f.readBytes() else null
                }
                File(artworkUri).exists() -> File(artworkUri).readBytes()
                else -> context.contentResolver.openInputStream(Uri.parse(artworkUri))?.use { it.readBytes() }
            }

            if (imageBytes != null && imageBytes.isNotEmpty()) {
                FileOutputStream(companionArtFile).use { fos ->
                    fos.write(imageBytes)
                    fos.flush()
                }
                if (targetDir != appThumbDir) {
                    try {
                        FileOutputStream(File(appThumbDir, uniqueTrackName)).use { fos ->
                            fos.write(imageBytes)
                            fos.flush()
                        }
                    } catch (_: Exception) {}
                }
                return companionArtFile.absolutePath
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not write companion artwork file: ${e.message}")
        }
        return null
    }

    private fun updateCompanionLrcFile(
        context: Context,
        songId: Long,
        songTitle: String?,
        audioFile: File,
        lyricsText: String?
    ): String? {
        try {
            if (lyricsText.isNullOrBlank()) {
                LrcParser.deleteAllMatchingLocalLrcFiles(
                    context = context,
                    songId = songId,
                    songPath = audioFile.absolutePath,
                    songTitle = songTitle
                )
                return null
            }
            val embeddedOffset = LrcParser.extractOffsetFromLrc(lyricsText)
            val offsetMs = embeddedOffset ?: com.example.data.local.UserPreferencesRepository
                .getInstance(context)
                .getLyricsSyncOffsetMs(songId)
            val (parsedPlain, parsedSynced) = LrcParser.parseLrcContent(lyricsText)
            return LrcParser.writeCompanionLrcForSong(
                context = context,
                songPath = audioFile.absolutePath,
                songTitle = songTitle,
                plainLyrics = parsedPlain ?: lyricsText,
                syncedLyricsJson = parsedSynced,
                rawLrcContent = lyricsText,
                offsetMs = offsetMs
            )?.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "Could not write companion .lrc file: ${e.message}")
        }
        return null
    }

    private fun updateMediaStoreTags(
        context: Context,
        songId: Long,
        songPath: String,
        contentUriString: String?,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newGenre: String? = null,
        newYear: Int? = null,
        newTrackNumber: Int? = null
    ) {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.TITLE, newTitle)
            put(MediaStore.Audio.Media.ARTIST, newArtist)
            put(MediaStore.Audio.Media.ALBUM, newAlbum)
            @Suppress("DEPRECATION")
            if (newYear != null && newYear > 0) put(MediaStore.Audio.Media.YEAR, newYear)
            if (newTrackNumber != null && newTrackNumber > 0) put(MediaStore.Audio.Media.TRACK, newTrackNumber)
            if (!newGenre.isNullOrBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                put(MediaStore.Audio.Media.GENRE, newGenre)
            }
        }

        if (!contentUriString.isNullOrBlank() && contentUriString.startsWith("content://")) {
            try {
                val uri = Uri.parse(contentUriString)
                context.contentResolver.update(uri, values, null, null)
                return
            } catch (_: Exception) {}
        }

        val resolvedByPath = resolveMediaStoreUriByPath(context, songPath)
        if (resolvedByPath != null) {
            try {
                context.contentResolver.update(resolvedByPath, values, null, null)
                return
            } catch (_: Exception) {}
        }

        if (songId in 1 until 1_000_000_000_000L) {
            try {
                val mediaStoreUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    songId
                )
                context.contentResolver.update(mediaStoreUri, values, null, null)
            } catch (_: Exception) {}
        }
    }

    internal data class Mp3AudioBounds(
        val audioStart: Long,
        val audioEnd: Long
    )

    internal fun findMp3AudioBounds(file: File): Mp3AudioBounds? {
        val fileLength = file.length()
        if (fileLength < 10L) return null

        var audioEndOffset = fileLength
        if (fileLength >= 128L) {
            try {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(fileLength - 128L)
                    val id3v1Header = ByteArray(3)
                    raf.readFully(id3v1Header)
                    if (id3v1Header[0] == 'T'.code.toByte() &&
                        id3v1Header[1] == 'A'.code.toByte() &&
                        id3v1Header[2] == 'G'.code.toByte()
                    ) {
                        audioEndOffset = fileLength - 128L
                    }
                }
            } catch (_: Exception) {}
        }
        if (audioEndOffset <= 0L) return null

        var candidateOffset = 0L
        var bigEndianAltOffset: Long? = null
        try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(10)
                if (fis.read(header) == 10 &&
                    header[0] == 'I'.code.toByte() &&
                    header[1] == 'D'.code.toByte() &&
                    header[2] == '3'.code.toByte()
                ) {
                    val versionMajor = header[3].toInt() and 0xFF
                    val flags = header[5].toInt() and 0xFF
                    val syncsafeSize = ((header[6].toInt() and 0x7F) shl 21) or
                        ((header[7].toInt() and 0x7F) shl 14) or
                        ((header[8].toInt() and 0x7F) shl 7) or
                        (header[9].toInt() and 0x7F)
                    val footerSize = if (versionMajor == 4 && (flags and 0x10) != 0) 10L else 0L
                    candidateOffset = 10L + syncsafeSize + footerSize

                    if (versionMajor == 3) {
                        val beSize = ((header[6].toInt() and 0xFF).toLong() shl 24) or
                            ((header[7].toInt() and 0xFF).toLong() shl 16) or
                            ((header[8].toInt() and 0xFF).toLong() shl 8) or
                            (header[9].toInt() and 0xFF).toLong()
                        val alt = 10L + beSize
                        if (alt != candidateOffset && alt in 10L until audioEndOffset) {
                            bigEndianAltOffset = alt
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }

        val resolvedStart = try {
            RandomAccessFile(file, "r").use { raf ->
                val safeCandidate = candidateOffset.coerceIn(0L, audioEndOffset)
                // 1. Scan forward from reported ID3 end (handles padding, v2.4 footers, minor junk bytes)
                scanForMpegAudioStart(raf, safeCandidate, audioEndOffset, maxScanBytes = 256L * 1024L, requireTwoFrames = true)
                    ?: bigEndianAltOffset?.let { alt ->
                        scanForMpegAudioStart(raf, alt, audioEndOffset, maxScanBytes = 64L * 1024L, requireTwoFrames = true)
                    }
                    // 2. If a previous buggy tag write prepended duplicate ID3 headers, scan up to 2MB from start
                    ?: scanForMpegAudioStart(raf, 0L, audioEndOffset, maxScanBytes = 2L * 1024L * 1024L, requireTwoFrames = true)
                    // 3. Fallback for ultra-short clips that only contain a single valid MPEG frame right at candidateOffset
                    ?: scanForMpegAudioStart(raf, safeCandidate, audioEndOffset, maxScanBytes = 4L * 1024L, requireTwoFrames = false)
            }
        } catch (_: Exception) {
            null
        } ?: return null

        if (resolvedStart >= audioEndOffset) return null
        return Mp3AudioBounds(audioStart = resolvedStart, audioEnd = audioEndOffset)
    }

    private fun scanForMpegAudioStart(
        raf: RandomAccessFile,
        startOffset: Long,
        audioEndOffset: Long,
        maxScanBytes: Long,
        requireTwoFrames: Boolean
    ): Long? {
        if (startOffset < 0L || startOffset + 4L > audioEndOffset) return null
        val scanLimit = minOf(audioEndOffset, startOffset + maxScanBytes)
        val totalWindow = (scanLimit - startOffset).toInt()
        if (totalWindow < 4) return null

        val chunkSize = minOf(totalWindow + 5120, 64 * 1024)
        val buffer = ByteArray(chunkSize)
        var cursor = startOffset
        while (cursor < scanLimit) {
            val readLen = minOf(buffer.size.toLong(), audioEndOffset - cursor).toInt()
            if (readLen < 4) break
            raf.seek(cursor)
            raf.readFully(buffer, 0, readLen)
            val usableEnd = minOf(readLen - 4, (scanLimit - cursor).toInt() - 1)
            for (i in 0..usableEnd) {
                val frameLen = parseMpegFrameLength(buffer, i, readLen)
                if (frameLen <= 0) continue
                if (!requireTwoFrames) {
                    return cursor + i
                }
                val nextPos = i + frameLen
                if (nextPos + 4 <= readLen) {
                    if (parseMpegFrameLength(buffer, nextPos, readLen) > 0) {
                        return cursor + i
                    }
                } else {
                    val absNext = cursor + nextPos
                    if (absNext + 4 <= audioEndOffset) {
                        val nextHdr = ByteArray(4)
                        val savedPos = cursor
                        raf.seek(absNext)
                        raf.readFully(nextHdr)
                        if (parseMpegFrameLength(nextHdr, 0, 4) > 0) {
                            return savedPos + i
                        }
                    }
                }
            }
            val step = (readLen - 4612).coerceAtLeast(4096)
            cursor += step
        }
        return null
    }

    private fun parseMpegFrameLength(buf: ByteArray, pos: Int, validLen: Int): Int {
        if (pos < 0 || pos + 4 > validLen) return -1
        val b0 = buf[pos].toInt() and 0xFF
        val b1 = buf[pos + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return -1

        val versionBits = (b1 ushr 3) and 0x03 // 0=2.5, 1=reserved, 2=2, 3=1
        val layerBits = (b1 ushr 1) and 0x03   // 0=reserved, 1=III, 2=II, 3=I
        if (versionBits == 1 || layerBits == 0) return -1

        val b2 = buf[pos + 2].toInt() and 0xFF
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01
        if (bitrateIdx == 0 || bitrateIdx == 15 || sampleRateIdx == 3) return -1

        val bitrateKbps = when {
            versionBits == 3 && layerBits == 3 -> MPEG1_L1_BITRATES[bitrateIdx]
            versionBits == 3 && layerBits == 2 -> MPEG1_L2_BITRATES[bitrateIdx]
            versionBits == 3 && layerBits == 1 -> MPEG1_L3_BITRATES[bitrateIdx]
            versionBits != 3 && layerBits == 3 -> MPEG2_L1_BITRATES[bitrateIdx]
            else -> MPEG2_L23_BITRATES[bitrateIdx]
        }
        val sampleRate = when (versionBits) {
            3 -> MPEG1_SAMPLE_RATES[sampleRateIdx]
            2 -> MPEG2_SAMPLE_RATES[sampleRateIdx]
            0 -> MPEG25_SAMPLE_RATES[sampleRateIdx]
            else -> 0
        }
        if (bitrateKbps <= 0 || sampleRate <= 0) return -1

        val bitrateBps = bitrateKbps * 1000
        val frameLength = when {
            layerBits == 3 -> ((12 * bitrateBps) / sampleRate + padding) * 4
            versionBits == 3 -> (144 * bitrateBps) / sampleRate + padding
            layerBits == 2 -> (144 * bitrateBps) / sampleRate + padding
            else -> (72 * bitrateBps) / sampleRate + padding
        }
        return if (frameLength in 24..4608) frameLength else -1
    }

    private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000, 0)
    private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000, 0)
    private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000, 0)
    private val MPEG1_L1_BITRATES = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0)
    private val MPEG1_L2_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0)
    private val MPEG1_L3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val MPEG2_L1_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0)
    private val MPEG2_L23_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    private fun writeMp3Tags(
        file: File,
        title: String,
        artist: String,
        album: String,
        genre: String?,
        year: Int?,
        trackNumber: Int?,
        artworkUri: String?,
        lyrics: String?,
        contentUriString: String?,
        context: Context
    ): Boolean {
        val bounds = findMp3AudioBounds(file)
        if (bounds == null) {
            Log.w(TAG, "Refusing to rewrite MP3 without valid MPEG audio stream: ${file.absolutePath}")
            return false
        }
        val audioStartOffset = bounds.audioStart
        val audioEndOffset = bounds.audioEnd
        val expectedAudioBytes = audioEndOffset - audioStartOffset
        if (expectedAudioBytes <= 0L) return false

        // 3. Build new ID3v2.3 tag
        val id3v2Bytes = buildId3v23Tag(title, artist, album, genre, year, trackNumber, artworkUri, lyrics, context, file.absolutePath)

        // 4. Build ID3v1 tag
        val id3v1Bytes = buildId3v1Tag(title, artist, album, year, trackNumber)

        // 5. Write to temporary staging file and validate completely before touching original file
        val stagingDir = file.parentFile?.takeIf { it.exists() && it.canWrite() } ?: context.cacheDir
        val tempFile = File(stagingDir, "${file.name}.tmp_${System.nanoTime()}")
        var writeSuccess = false

        try {
            var copiedAudioBytes = 0L
            FileOutputStream(tempFile).use { fos ->
                fos.write(id3v2Bytes)

                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(audioStartOffset)
                    val buffer = ByteArray(64 * 1024)
                    var bytesRemaining = expectedAudioBytes
                    while (bytesRemaining > 0L) {
                        val toRead = minOf(buffer.size.toLong(), bytesRemaining).toInt()
                        val bytesRead = raf.read(buffer, 0, toRead)
                        if (bytesRead <= 0) break
                        fos.write(buffer, 0, bytesRead)
                        copiedAudioBytes += bytesRead
                        bytesRemaining -= bytesRead
                    }
                }

                fos.write(id3v1Bytes)
                fos.flush()
                try { fos.fd.sync() } catch (_: Exception) {}
            }

            val expectedTotalLen = id3v2Bytes.size.toLong() + expectedAudioBytes + id3v1Bytes.size.toLong()
            val stagedValid = tempFile.exists() &&
                copiedAudioBytes == expectedAudioBytes &&
                tempFile.length() == expectedTotalLen

            if (!stagedValid) {
                Log.w(TAG, "Staged MP3 verification failed (copied=$copiedAudioBytes, expected=$expectedAudioBytes)")
                return false
            }

            // CRITICAL: NEVER delete the original file (preserves MediaStore _ID and never loses the track on rename failure).
            // Overwrite in-place via RandomAccessFile whenever file is writable.
            if (file.canWrite()) {
                try {
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(0L)
                        FileInputStream(tempFile).use { src ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = src.read(buf)
                                if (r <= 0) break
                                raf.write(buf, 0, r)
                            }
                        }
                        raf.setLength(expectedTotalLen)
                        try { raf.fd.sync() } catch (_: Exception) {}
                    }
                    writeSuccess = file.exists() && file.length() == expectedTotalLen
                } catch (e: Exception) {
                    Log.w(TAG, "In-place MP3 overwrite failed (${e.message}), trying ContentResolver fallback")
                }
            }

            // Fallback via Scoped Storage ContentResolver if file was not writable directly
            if (!writeSuccess && !contentUriString.isNullOrBlank()) {
                try {
                    val uri = Uri.parse(contentUriString)
                    val outStream = try {
                        context.contentResolver.openOutputStream(uri, "rwt")
                    } catch (_: Exception) {
                        context.contentResolver.openOutputStream(uri, "wt")
                    }
                    outStream?.use { dst ->
                        FileInputStream(tempFile).use { src ->
                            src.copyTo(dst)
                        }
                        dst.flush()
                        writeSuccess = true
                    }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed replacing MP3 with updated tags: ${e.message}", e)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }

        if (!writeSuccess) {
            Log.w(TAG, "Could not rewrite MP3 directly, updated MediaStore metadata.")
        }
        return writeSuccess
    }

    private fun buildId3v23Tag(
        title: String,
        artist: String,
        album: String,
        genre: String? = null,
        year: Int? = null,
        trackNumber: Int? = null,
        artworkUri: String?,
        lyrics: String?,
        context: Context,
        fallbackFilePath: String = ""
    ): ByteArray {
        val framesStream = ByteArrayOutputStream()

        // TIT2 (Title)
        if (title.isNotBlank()) {
            writeTextFrame(framesStream, "TIT2", title)
        }

        // TPE1 (Artist)
        if (artist.isNotBlank()) {
            writeTextFrame(framesStream, "TPE1", artist)
        }

        // TALB (Album)
        if (album.isNotBlank()) {
            writeTextFrame(framesStream, "TALB", album)
        }

        // TCON (Genre)
        if (!genre.isNullOrBlank()) {
            writeTextFrame(framesStream, "TCON", genre)
        }

        // TYER (Year)
        if (year != null && year > 0) {
            writeTextFrame(framesStream, "TYER", year.toString())
        }

        // TRCK (Track Number)
        if (trackNumber != null && trackNumber > 0) {
            writeTextFrame(framesStream, "TRCK", trackNumber.toString())
        }

        // USLT (Lyrics)
        if (!lyrics.isNullOrBlank()) {
            writeLyricsFrame(framesStream, lyrics)
        }

        // APIC (Artwork)
        writeArtworkFrame(framesStream, artworkUri, context, fallbackFilePath)

        // Add 256 bytes of ID3v2 padding so future in-place title updates succeed without full file rewrite
        val framesBytes = framesStream.toByteArray()
        val paddingBytes = 256
        val tagSize = framesBytes.size + paddingBytes

        // Build 10-byte ID3v2.3 header
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3 // ID3v2.3
        header[4] = 0 // Revision 0
        header[5] = 0 // Flags

        // Syncsafe integer for tagSize (excluding 10-byte header)
        header[6] = ((tagSize shr 21) and 0x7F).toByte()
        header[7] = ((tagSize shr 14) and 0x7F).toByte()
        header[8] = ((tagSize shr 7) and 0x7F).toByte()
        header[9] = (tagSize and 0x7F).toByte()

        val fullTagStream = ByteArrayOutputStream(10 + tagSize)
        fullTagStream.write(header)
        fullTagStream.write(framesBytes)
        fullTagStream.write(ByteArray(paddingBytes))
        return fullTagStream.toByteArray()
    }

    private fun writeTextFrame(out: ByteArrayOutputStream, frameId: String, text: String) {
        // ID3v2.3 spec supports 0x00 (ISO-8859-1) and 0x01 (UTF-16 with BOM); 0x03 UTF-8 is ID3v2.4-only
        val textBytes = text.toByteArray(Charsets.UTF_16LE)
        val frameBody = ByteArray(3 + textBytes.size)
        frameBody[0] = 0x01.toByte()
        frameBody[1] = 0xFF.toByte()
        frameBody[2] = 0xFE.toByte()
        System.arraycopy(textBytes, 0, frameBody, 3, textBytes.size)

        writeFrame(out, frameId, frameBody)
    }

    private fun writeLyricsFrame(out: ByteArrayOutputStream, lyrics: String) {
        val lyricsBytes = lyrics.toByteArray(Charsets.UTF_16LE)
        val bodyStream = ByteArrayOutputStream()
        bodyStream.write(0x01) // UTF-16 with BOM (valid in ID3v2.3 & ID3v2.4)
        bodyStream.write("eng".toByteArray(StandardCharsets.ISO_8859_1)) // Language
        bodyStream.write(0x00) // UTF-16 empty content descriptor null terminator (2 bytes)
        bodyStream.write(0x00)
        bodyStream.write(0xFF) // UTF-16LE BOM for lyrics text
        bodyStream.write(0xFE)
        bodyStream.write(lyricsBytes)

        writeFrame(out, "USLT", bodyStream.toByteArray())
    }

    private fun writeArtworkFrame(
        out: ByteArrayOutputStream,
        artworkUri: String?,
        context: Context,
        fallbackFilePath: String = ""
    ) {
        try {
            var imageBytes: ByteArray? = null
            var mimeType = "image/jpeg"

            if (!artworkUri.isNullOrBlank()) {
                imageBytes = when {
                    artworkUri.startsWith("http://") || artworkUri.startsWith("https://") -> {
                        val url = java.net.URL(artworkUri)
                        val conn = url.openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 8000
                        conn.readTimeout = 8000
                        conn.inputStream.use { it.readBytes() }
                    }
                    artworkUri.startsWith("file://") -> {
                        val path = Uri.parse(artworkUri).path ?: artworkUri.removePrefix("file://")
                        val file = File(path)
                        if (file.exists()) file.readBytes() else context.contentResolver.openInputStream(Uri.parse(artworkUri))?.use { it.readBytes() }
                    }
                    File(artworkUri).exists() -> {
                        File(artworkUri).readBytes()
                    }
                    else -> {
                        context.contentResolver.openInputStream(Uri.parse(artworkUri))?.use { it.readBytes() }
                    }
                }
                if (artworkUri.endsWith(".png", ignoreCase = true)) {
                    mimeType = "image/png"
                }
            }

            if ((imageBytes == null || imageBytes.isEmpty()) && fallbackFilePath.isNotBlank() && File(fallbackFilePath).exists()) {
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(fallbackFilePath)
                    imageBytes = mmr.embeddedPicture
                } catch (_: Exception) {
                } finally {
                    try { mmr.release() } catch (_: Throwable) {}
                }
            }

            if (imageBytes == null || imageBytes.isEmpty()) return

            // Bound oversized embedded covers (e.g. > 1.5MB) so ID3v2 stays compact and fast for MediaExtractor
            if (imageBytes.size > 1_500_000) {
                val downscaled = downscaleArtworkBytes(imageBytes, maxDim = 1024)
                if (downscaled != null && downscaled.isNotEmpty()) {
                    imageBytes = downscaled
                    mimeType = "image/jpeg"
                }
            }

            val bodyStream = ByteArrayOutputStream()
            bodyStream.write(0x00) // ISO-8859-1 for MIME
            bodyStream.write(mimeType.toByteArray(StandardCharsets.ISO_8859_1))
            bodyStream.write(0x00) // Null terminator
            bodyStream.write(0x03) // Picture type: Cover (front)
            bodyStream.write(0x00) // Empty description terminator
            bodyStream.write(imageBytes)

            writeFrame(out, "APIC", bodyStream.toByteArray())
        } catch (_: Exception) {}
    }

    private fun downscaleArtworkBytes(rawBytes: ByteArray, maxDim: Int): ByteArray? {
        return try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var inSample = 1
            while (bounds.outWidth / inSample > maxDim * 2 || bounds.outHeight / inSample > maxDim * 2) {
                inSample *= 2
            }
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = inSample }
            val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
            val scale = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height).coerceAtMost(1f)
            val targetBmp = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                ).also {
                    if (it !== bmp) bmp.recycle()
                }
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            targetBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
            targetBmp.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeFrame(out: ByteArrayOutputStream, frameId: String, frameData: ByteArray) {
        val idBytes = frameId.toByteArray(StandardCharsets.ISO_8859_1)
        val frameSize = frameData.size

        // 4 bytes ID
        out.write(idBytes, 0, 4)
        // 4 bytes Size (Standard big-endian 32-bit int in ID3v2.3)
        out.write((frameSize shr 24) and 0xFF)
        out.write((frameSize shr 16) and 0xFF)
        out.write((frameSize shr 8) and 0xFF)
        out.write(frameSize and 0xFF)
        // 2 bytes Flags
        out.write(0x00)
        out.write(0x00)
        // Frame Data
        out.write(frameData)
    }

    private fun buildId3v1Tag(
        title: String,
        artist: String,
        album: String,
        year: Int? = null,
        trackNumber: Int? = null
    ): ByteArray {
        val tag = ByteArray(128)
        // "TAG" (3 bytes)
        tag[0] = 'T'.code.toByte()
        tag[1] = 'A'.code.toByte()
        tag[2] = 'G'.code.toByte()

        // Title (30 bytes)
        writeFixedString(tag, 3, 30, title)
        // Artist (30 bytes)
        writeFixedString(tag, 33, 30, artist)
        // Album (30 bytes)
        writeFixedString(tag, 63, 30, album)
        // Year (4 bytes)
        writeFixedString(tag, 93, 4, if (year != null && year > 0) year.toString() else "")
        // Comment (28 bytes) + Track flag (1 byte = 0) + Track # (1 byte) + Genre (1 byte = 255)
        writeFixedString(tag, 97, 28, "OffGrid Music")
        tag[125] = 0 // Track flag
        tag[126] = (trackNumber ?: 0).coerceIn(0, 255).toByte()
        tag[127] = 255.toByte() // Unknown genre

        return tag
    }

    private fun writeFixedString(target: ByteArray, offset: Int, length: Int, str: String) {
        val bytes = str.toByteArray(StandardCharsets.ISO_8859_1)
        val count = minOf(bytes.size, length)
        System.arraycopy(bytes, 0, target, offset, count)
        for (i in count until length) {
            target[offset + i] = 0
        }
    }

    data class LocalSongSyncResult(
        val updated: Boolean,
        val newTitle: String,
        val newPath: String,
        val newContentUriString: String = "",
        val newArtist: String = ""
    )

    /**
     * Produces a filesystem-safe base filename (without extension) from an indexed/cleaned song title.
     */
    fun sanitizeFileName(rawTitle: String): String {
        val cleaned = rawTitle
            .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.')
            .trim()
        return if (cleaned.isNotEmpty()) cleaned else rawTitle.trim()
    }

    private const val LOCAL_SYNC_PREFS = "offgrid_local_song_sync_cache_v2"
    private const val KEY_VERIFIED_SYNCED_SET = "verified_synced_signatures"
    private val verifiedSyncedSignatures = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sessionUnrenamablePaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var isSyncedCacheLoaded = false

    private fun ensureSyncedCacheLoaded(context: Context?) {
        if (isSyncedCacheLoaded || context == null) return
        synchronized(verifiedSyncedSignatures) {
            if (isSyncedCacheLoaded) return
            try {
                val prefs = context.applicationContext.getSharedPreferences(LOCAL_SYNC_PREFS, Context.MODE_PRIVATE)
                val saved = prefs.getStringSet(KEY_VERIFIED_SYNCED_SET, emptySet()).orEmpty()
                verifiedSyncedSignatures.addAll(saved)
            } catch (_: Exception) {
            } finally {
                isSyncedCacheLoaded = true
            }
        }
    }

    fun invalidateVerifiedSyncForPath(context: Context?, path: String) {
        if (path.isBlank()) return
        ensureSyncedCacheLoaded(context)
        val prefix = "${path.lowercase()}|"
        var removedAny = false
        val iter = verifiedSyncedSignatures.iterator()
        while (iter.hasNext()) {
            if (iter.next().startsWith(prefix)) {
                iter.remove()
                removedAny = true
            }
        }
        val unrenIter = sessionUnrenamablePaths.iterator()
        while (unrenIter.hasNext()) {
            if (unrenIter.next().startsWith(prefix)) {
                unrenIter.remove()
            }
        }
        if (removedAny && context != null) {
            try {
                val prefs = context.applicationContext.getSharedPreferences(LOCAL_SYNC_PREFS, Context.MODE_PRIVATE)
                prefs.edit().putStringSet(KEY_VERIFIED_SYNCED_SET, HashSet(verifiedSyncedSignatures)).apply()
            } catch (_: Exception) {}
        }
    }

    private fun buildVerifiedSyncSignature(
        path: String,
        file: File,
        targetTitle: String,
        targetArtist: String,
        targetAlbum: String
    ): String {
        val lm = try { file.lastModified() } catch (_: Exception) { 0L }
        val len = try { file.length() } catch (_: Exception) { 0L }
        return "${path.lowercase()}|$lm|$len|$targetTitle|$targetArtist|$targetAlbum"
    }

    private fun markSongVerifiedSynced(context: Context?, signature: String) {
        if (!verifiedSyncedSignatures.add(signature) || context == null) return
        try {
            val prefs = context.applicationContext.getSharedPreferences(LOCAL_SYNC_PREFS, Context.MODE_PRIVATE)
            // Keep bounded so SharedPreferences stays lightweight
            val snapshot = if (verifiedSyncedSignatures.size > 15000) {
                HashSet(verifiedSyncedSignatures.take(12000))
            } else {
                HashSet(verifiedSyncedSignatures)
            }
            prefs.edit().putStringSet(KEY_VERIFIED_SYNCED_SET, snapshot).apply()
        } catch (_: Exception) {}
    }

    /**
     * Reads embedded ID3v2 text frame (or ID3v1 tail field) directly from the header of an MP3 file
     * in ~1ms so we can detect dirty embedded tags on disk even when Room DB already holds cleaned tags.
     */
    private fun readMp3EmbeddedTextFrameFast(file: File, targetFrameId: String, id3v1Offset: Int): String? {
        if (!file.exists() || !file.canRead() || !file.extension.equals("mp3", ignoreCase = true)) return null
        val fileLen = file.length()
        if (fileLen < 128) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(10)
                if (raf.read(header) == 10 &&
                    header[0] == 'I'.code.toByte() &&
                    header[1] == 'D'.code.toByte() &&
                    header[2] == '3'.code.toByte()
                ) {
                    val versionMajor = header[3].toInt() and 0xFF
                    val tagSize = ((header[6].toInt() and 0x7F) shl 21) or
                        ((header[7].toInt() and 0x7F) shl 14) or
                        ((header[8].toInt() and 0x7F) shl 7) or
                        (header[9].toInt() and 0x7F)
                    val readLen = minOf(tagSize, 256 * 1024).coerceAtLeast(0)
                    if (versionMajor in 3..4 && readLen >= 10 && 10L + readLen <= fileLen) {
                        val data = ByteArray(readLen)
                        raf.readFully(data)
                        var offset = 0
                        while (offset + 10 <= data.size) {
                            val b0 = data[offset].toInt() and 0xFF
                            val b1 = data[offset + 1].toInt() and 0xFF
                            val b2 = data[offset + 2].toInt() and 0xFF
                            val b3 = data[offset + 3].toInt() and 0xFF
                            if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) break
                            if (!isValidFrameIdChar(b0) || !isValidFrameIdChar(b1) ||
                                !isValidFrameIdChar(b2) || !isValidFrameIdChar(b3)
                            ) break
                            val frameId = String(data, offset, 4, StandardCharsets.ISO_8859_1)
                            val frameSize = if (versionMajor == 4) {
                                ((data[offset + 4].toInt() and 0x7F) shl 21) or
                                    ((data[offset + 5].toInt() and 0x7F) shl 14) or
                                    ((data[offset + 6].toInt() and 0x7F) shl 7) or
                                    (data[offset + 7].toInt() and 0x7F)
                            } else {
                                ((data[offset + 4].toInt() and 0xFF) shl 24) or
                                    ((data[offset + 5].toInt() and 0xFF) shl 16) or
                                    ((data[offset + 6].toInt() and 0xFF) shl 8) or
                                    (data[offset + 7].toInt() and 0xFF)
                            }
                            if (frameSize <= 0 || offset + 10 + frameSize > data.size) break
                            if (frameId == targetFrameId) {
                                return decodeId3TextFrame(data, offset + 10, frameSize)?.trim()
                            }
                            offset += 10 + frameSize
                        }
                    }
                }
                // Fallback to ID3v1 tag at tail
                raf.seek(fileLen - 128)
                val v1 = ByteArray(128)
                raf.readFully(v1)
                if (v1[0] == 'T'.code.toByte() && v1[1] == 'A'.code.toByte() && v1[2] == 'G'.code.toByte()) {
                    String(v1, id3v1Offset, 30, StandardCharsets.ISO_8859_1).trim('\u0000', ' ')
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readMp3EmbeddedTitleFast(file: File): String? =
        readMp3EmbeddedTextFrameFast(file, "TIT2", 3)

    private fun readMp3EmbeddedArtistFast(file: File): String? =
        readMp3EmbeddedTextFrameFast(file, "TPE1", 33)

    private fun decodeId3TextFrame(data: ByteArray, start: Int, length: Int): String? {
        if (length <= 1 || start + length > data.size) return null
        val encoding = data[start].toInt() and 0xFF
        val payloadStart = start + 1
        val payloadLen = length - 1
        return try {
            val raw = when (encoding) {
                0 -> String(data, payloadStart, payloadLen, StandardCharsets.ISO_8859_1)
                1 -> String(data, payloadStart, payloadLen, Charsets.UTF_16)
                2 -> String(data, payloadStart, payloadLen, StandardCharsets.UTF_16BE)
                3 -> String(data, payloadStart, payloadLen, StandardCharsets.UTF_8)
                else -> String(data, payloadStart, payloadLen, StandardCharsets.UTF_8)
            }
            raw.trim('\u0000', '\uFEFF', ' ')
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fast check to determine whether a song needs its indexed displayTitle / cleaned metadata synced
     * to local storage (filename, embedded ID3 tags, or MediaStore entry).
     * Uses a positive verified-synced signature cache so already-synced tracks return false in O(1)
     * without permanently skipping tracks whose files still have raw/uncleaned filenames or ID3 tags.
     */
    fun needsLocalSongNameSync(
        song: com.example.data.model.Song,
        context: Context? = null,
        targetArtistOverride: String? = null
    ): Boolean {
        ensureSyncedCacheLoaded(context)
        if (song.path.isBlank() || song.path.startsWith("sample://") || song.path.startsWith("http")) {
            return false
        }
        val targetTitle = song.displayTitle.trim()
        if (targetTitle.isBlank() || targetTitle.equals("Unknown Title", ignoreCase = true)) {
            return false
        }
        val targetArtist = targetArtistOverride?.trim()?.takeIf { it.isNotBlank() } ?: song.displayArtist.trim()
        val hasRealTargetArtist = targetArtist.isNotBlank() && !targetArtist.equals("Unknown Artist", ignoreCase = true)
        val targetAlbum = song.displayAlbum.trim()
        val titleMatchesDb = song.title.trim() == targetTitle
        val artistMatchesDb = !hasRealTargetArtist || song.artist.trim() == targetArtist
        val desiredFileBase = sanitizeFileName(targetTitle)
        if (desiredFileBase.isBlank()) return !titleMatchesDb || !artistMatchesDb

        val currentFile = File(song.path)
        if (!currentFile.exists()) return !titleMatchesDb || !artistMatchesDb

        val sig = buildVerifiedSyncSignature(song.path, currentFile, targetTitle, targetArtist, targetAlbum)
        if (titleMatchesDb && artistMatchesDb && verifiedSyncedSignatures.contains(sig)) {
            return false
        }

        // Skip repeating failed physical renames within the same app session only
        val sessionKey = "${song.path.lowercase()}|$desiredFileBase"
        if (titleMatchesDb && artistMatchesDb && sessionUnrenamablePaths.contains(sessionKey)) {
            return false
        }

        val currentFileName = currentFile.name
        val currentBaseName = currentFileName.substringBeforeLast('.', currentFileName).trim()
        val fileNameMatches = if (currentBaseName == desiredFileBase) {
            true
        } else {
            val collisionRegex = Regex("^${Regex.escape(desiredFileBase)} \\((\\d+)\\)$", RegexOption.IGNORE_CASE)
            if (collisionRegex.matches(currentBaseName)) {
                val parentDir = currentFile.parentFile
                val ext = currentFile.extension
                val extSuffix = if (ext.isNotBlank()) ".$ext" else ""
                val primaryFile = if (parentDir != null) File(parentDir, "$desiredFileBase$extSuffix") else null
                primaryFile != null && primaryFile.exists() && !primaryFile.absolutePath.equals(currentFile.absolutePath, ignoreCase = true)
            } else {
                false
            }
        }

        if (!fileNameMatches || !titleMatchesDb || !artistMatchesDb) {
            return true
        }

        // Even when filename and Room tags match, verify embedded MP3 TIT2 and TPE1 tags on disk are clean
        if (currentFile.extension.equals("mp3", ignoreCase = true)) {
            val embeddedTitle = readMp3EmbeddedTitleFast(currentFile)
            if (embeddedTitle != null && embeddedTitle != targetTitle) {
                return true
            }
            if (hasRealTargetArtist) {
                val embeddedArtist = readMp3EmbeddedArtistFast(currentFile)
                if (embeddedArtist != null && embeddedArtist != targetArtist) {
                    return true
                }
            }
        }

        // Everything on disk and in DB already matches cleanly — cache verified signature for O(1) future checks
        markSongVerifiedSynced(context, sig)
        return false
    }

    /**
     * Syncs a song's cleaned/indexed displayTitle (and cleaned artist/album metadata) to local storage:
     * 1. Updates embedded MP3 tags (in-place when possible for zero-copy speed, full rewrite up to 40MB)
     *    whenever the physical file's embedded title differs from the cleaned indexed title
     * 2. Renames the audio file (and companion .lrc file if present) to match the cleaned title,
     *    falling back cleanly to MediaStore DISPLAY_NAME rename on Scoped Storage (resolving the
     *    real MediaStore row by _DATA path if needed)
     * 3. Updates MediaStore TITLE / ARTIST / ALBUM / DISPLAY_NAME and restores original file timestamps
     *    so "Recently Added / Modified" ordering stays identical in both the device and the app.
     */
    fun syncIndexedSongNameLocally(
        context: Context,
        song: com.example.data.model.Song,
        triggerMediaScanner: Boolean = false,
        targetArtistOverride: String? = null
    ): LocalSongSyncResult {
        ensureSyncedCacheLoaded(context)
        val targetTitle = song.displayTitle.trim()
        val targetArtist = targetArtistOverride?.trim()?.takeIf { it.isNotBlank() } ?: song.displayArtist.trim()
        val hasRealTargetArtist = targetArtist.isNotBlank() && !targetArtist.equals("Unknown Artist", ignoreCase = true)
        val targetAlbum = song.displayAlbum.trim()
        if (!needsLocalSongNameSync(song, context, targetArtistOverride = targetArtistOverride)) {
            return LocalSongSyncResult(
                updated = false,
                newTitle = song.title,
                newPath = song.path,
                newArtist = song.artist
            )
        }

        var currentFile = File(song.path)
        var finalPath = song.path
        val titleNeededDbUpdate = song.title.trim() != targetTitle
        val artistNeededDbUpdate = hasRealTargetArtist && song.artist.trim() != targetArtist
        var embeddedTagUpdated = false
        var mediaStoreUpdated = false

        val originalLastModified = try {
            if (currentFile.exists()) currentFile.lastModified() else 0L
        } catch (_: Exception) {
            0L
        }

        val parentDir = currentFile.parentFile
        val ext = currentFile.extension
        val sanitizedBase = sanitizeFileName(targetTitle)
        val currentBase = currentFile.nameWithoutExtension
        val desiredTargetFile: File? = if (parentDir != null && sanitizedBase.isNotEmpty() && currentBase != sanitizedBase) {
            resolveCollisionSafeTargetFile(parentDir, sanitizedBase, ext, currentFile)
        } else {
            null
        }
        val oldLrcFile = if (parentDir != null) File(parentDir, "$currentBase.lrc") else null
        val oldLrcLastModified = if (oldLrcFile != null && oldLrcFile.exists()) oldLrcFile.lastModified() else 0L

        val embeddedTitleMismatch = currentFile.exists() &&
            currentFile.extension.equals("mp3", ignoreCase = true) &&
            (readMp3EmbeddedTitleFast(currentFile)?.let { it != targetTitle } ?: true)
        val embeddedArtistMismatch = hasRealTargetArtist &&
            currentFile.exists() &&
            currentFile.extension.equals("mp3", ignoreCase = true) &&
            (readMp3EmbeddedArtistFast(currentFile)?.let { it != targetArtist } ?: true)

        val existingEmbeddedLyrics = if (currentFile.exists() && currentFile.extension.equals("mp3", ignoreCase = true)) {
            readMp3EmbeddedLyricsFast(currentFile)
        } else null

        try {
            if (currentFile.exists() && currentFile.canWrite()) {
                // 1. Update embedded MP3 tags whenever on-disk embedded title or artist differs from normalized indexed metadata
                val needsArtistWrite = artistNeededDbUpdate || embeddedArtistMismatch
                if ((titleNeededDbUpdate || embeddedTitleMismatch || needsArtistWrite) &&
                    currentFile.extension.equals("mp3", ignoreCase = true)
                ) {
                    val patchedInPlace = !needsArtistWrite && tryUpdateMp3TitleInPlace(currentFile, targetTitle)
                    if (patchedInPlace) {
                        embeddedTagUpdated = true
                    } else if (currentFile.length() in 1..(40L * 1024L * 1024L)) {
                        embeddedTagUpdated = writeMp3Tags(
                            file = currentFile,
                            title = targetTitle,
                            artist = targetArtist,
                            album = targetAlbum,
                            genre = song.genre.takeIf { it.isNotBlank() && !it.equals("Unknown Genre", ignoreCase = true) },
                            year = song.year.takeIf { it > 0 },
                            trackNumber = song.trackNumber.takeIf { it > 0 },
                            artworkUri = song.artworkUri,
                            lyrics = existingEmbeddedLyrics,
                            contentUriString = song.contentUriString,
                            context = context
                        )
                    }
                }

                // 2. Rename physical audio file on disk to match sanitized displayTitle
                if (parentDir != null && parentDir.exists() && parentDir.canWrite() && desiredTargetFile != null) {
                    val targetFile = desiredTargetFile
                    val renamed = if (targetFile.absolutePath.equals(currentFile.absolutePath, ignoreCase = true) &&
                        targetFile.name != currentFile.name
                    ) {
                        val tempRename = File(parentDir, "${currentFile.name}.ren_${System.nanoTime()}")
                        if (currentFile.renameTo(tempRename)) {
                            tempRename.renameTo(targetFile)
                        } else false
                    } else if (targetFile.absolutePath != currentFile.absolutePath) {
                        currentFile.renameTo(targetFile)
                    } else {
                        false
                    }

                    if (renamed && targetFile.exists()) {
                        currentFile = targetFile
                        finalPath = targetFile.absolutePath

                        // Rename companion .lrc file if present
                        if (oldLrcFile != null && oldLrcFile.exists() && oldLrcFile.canWrite()) {
                            val newLrcFile = File(parentDir, "${targetFile.nameWithoutExtension}.lrc")
                            if (!newLrcFile.exists() && oldLrcFile.renameTo(newLrcFile) && oldLrcLastModified > 0L) {
                                try { newLrcFile.setLastModified(oldLrcLastModified) } catch (_: Exception) {}
                            }
                        }
                    }
                }

                // 3. Restore original file modification timestamp to preserve chronological ordering
                if (originalLastModified > 0L && currentFile.exists()) {
                    try {
                        currentFile.setLastModified(originalLastModified)
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "File sync warning for ${song.path}: ${e.message}")
        }

        // 4. Always sync MediaStore TITLE / ARTIST / ALBUM and DISPLAY_NAME (handles Scoped Storage renames & OEM providers)
        try {
            val needsMediaStoreRename = desiredTargetFile != null && finalPath == song.path
            val targetFileForMediaStore = if (needsMediaStoreRename) desiredTargetFile else currentFile.takeIf { it.exists() }
            val updatedPathFromMediaStore = updateMediaStoreTitleAndFile(
                context = context,
                songId = song.id,
                originalPath = song.path,
                contentUriString = song.contentUriString,
                newTitle = targetTitle,
                newArtist = targetArtist.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) },
                newAlbum = targetAlbum.takeIf { it.isNotBlank() && !it.equals("Unknown Album", ignoreCase = true) },
                newFile = targetFileForMediaStore,
                originalLastModifiedMs = originalLastModified
            )
            if (!updatedPathFromMediaStore.isNullOrBlank()) {
                mediaStoreUpdated = true
                val msFile = File(updatedPathFromMediaStore)
                if (msFile.exists() && msFile.absolutePath != finalPath) {
                    currentFile = msFile
                    finalPath = msFile.absolutePath
                    if (originalLastModified > 0L) {
                        try { msFile.setLastModified(originalLastModified) } catch (_: Exception) {}
                    }
                    if (parentDir != null && oldLrcFile != null && oldLrcFile.exists() && oldLrcFile.canWrite()) {
                        val newLrcFile = File(parentDir, "${msFile.nameWithoutExtension}.lrc")
                        if (!newLrcFile.exists() && oldLrcFile.renameTo(newLrcFile) && oldLrcLastModified > 0L) {
                            try { newLrcFile.setLastModified(oldLrcLastModified) } catch (_: Exception) {}
                        }
                    }
                }
            } else if (desiredTargetFile != null && desiredTargetFile.exists() && desiredTargetFile.absolutePath != finalPath) {
                currentFile = desiredTargetFile
                finalPath = desiredTargetFile.absolutePath
                mediaStoreUpdated = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore title sync warning for ${song.id}: ${e.message}")
        }

        val renameStillPending = desiredTargetFile != null && finalPath == song.path
        if (renameStillPending && sanitizedBase.isNotEmpty()) {
            // Only skip retries within the current app session — never permanently blacklist across restarts
            sessionUnrenamablePaths.add("${song.path.lowercase()}|$sanitizedBase")
        } else if (currentFile.exists()) {
            invalidateVerifiedSyncForPath(context, song.path)
            val verifiedSig = buildVerifiedSyncSignature(finalPath, currentFile, targetTitle, targetArtist, targetAlbum)
            markSongVerifiedSynced(context, verifiedSig)
        }

        val actuallyUpdated = titleNeededDbUpdate || artistNeededDbUpdate || embeddedTagUpdated || mediaStoreUpdated || finalPath != song.path
        if (triggerMediaScanner && finalPath.isNotBlank() && actuallyUpdated) {
            try {
                val pathsToScan = if (finalPath != song.path) arrayOf(song.path, finalPath) else arrayOf(finalPath)
                MediaScannerConnection.scanFile(context, pathsToScan, null, null)
            } catch (_: Exception) {}
        }

        val finalContentUri = resolvePlayableContentUri(
            context = context,
            songId = song.id,
            filePath = finalPath,
            fallbackContentUriString = song.contentUriString
        )

        return LocalSongSyncResult(
            updated = actuallyUpdated || finalContentUri != song.contentUriString,
            newTitle = targetTitle,
            newPath = finalPath,
            newContentUriString = finalContentUri,
            newArtist = if (hasRealTargetArtist) targetArtist else song.artist
        )
    }

    private fun readMp3EmbeddedLyricsFast(file: File): String? {
        if (!file.exists() || !file.canRead() || !file.extension.equals("mp3", ignoreCase = true)) return null
        val fileLen = file.length()
        if (fileLen < 20L) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(10)
                if (raf.read(header) != 10 ||
                    header[0] != 'I'.code.toByte() ||
                    header[1] != 'D'.code.toByte() ||
                    header[2] != '3'.code.toByte()
                ) {
                    return@use null
                }
                val versionMajor = header[3].toInt() and 0xFF
                val tagSize = ((header[6].toInt() and 0x7F) shl 21) or
                    ((header[7].toInt() and 0x7F) shl 14) or
                    ((header[8].toInt() and 0x7F) shl 7) or
                    (header[9].toInt() and 0x7F)
                val readLen = minOf(tagSize, 512 * 1024).coerceAtLeast(0)
                if (versionMajor !in 3..4 || readLen < 10 || 10L + readLen > fileLen) return@use null
                val data = ByteArray(readLen)
                raf.readFully(data)
                var offset = 0
                while (offset + 10 <= data.size) {
                    val b0 = data[offset].toInt() and 0xFF
                    val b1 = data[offset + 1].toInt() and 0xFF
                    val b2 = data[offset + 2].toInt() and 0xFF
                    val b3 = data[offset + 3].toInt() and 0xFF
                    if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) break
                    if (!isValidFrameIdChar(b0) || !isValidFrameIdChar(b1) ||
                        !isValidFrameIdChar(b2) || !isValidFrameIdChar(b3)
                    ) break
                    val frameId = String(data, offset, 4, StandardCharsets.ISO_8859_1)
                    val frameSize = if (versionMajor == 4) {
                        ((data[offset + 4].toInt() and 0x7F) shl 21) or
                            ((data[offset + 5].toInt() and 0x7F) shl 14) or
                            ((data[offset + 6].toInt() and 0x7F) shl 7) or
                            (data[offset + 7].toInt() and 0x7F)
                    } else {
                        ((data[offset + 4].toInt() and 0xFF) shl 24) or
                            ((data[offset + 5].toInt() and 0xFF) shl 16) or
                            ((data[offset + 6].toInt() and 0xFF) shl 8) or
                            (data[offset + 7].toInt() and 0xFF)
                    }
                    if (frameSize <= 0 || offset + 10 + frameSize > data.size) break
                    if (frameId == "USLT" && frameSize > 5) {
                        val enc = data[offset + 10].toInt() and 0xFF
                        var textStart = offset + 14 // skip 1B encoding + 3B language
                        val frameEnd = offset + 10 + frameSize
                        if (enc == 1 || enc == 2) {
                            while (textStart + 1 < frameEnd && !(data[textStart] == 0.toByte() && data[textStart + 1] == 0.toByte())) {
                                textStart += 2
                            }
                            textStart += 2
                        } else {
                            while (textStart < frameEnd && data[textStart] != 0.toByte()) {
                                textStart++
                            }
                            textStart++
                        }
                        if (textStart < frameEnd) {
                            val len = frameEnd - textStart
                            val decoded = when (enc) {
                                0 -> String(data, textStart, len, StandardCharsets.ISO_8859_1)
                                1 -> String(data, textStart, len, Charsets.UTF_16)
                                2 -> String(data, textStart, len, StandardCharsets.UTF_16BE)
                                else -> String(data, textStart, len, StandardCharsets.UTF_8)
                            }.trim('\u0000', '\uFEFF')
                            if (decoded.isNotBlank()) return@use decoded
                        }
                    }
                    offset += 10 + frameSize
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun resolveCollisionSafeTargetFile(
        parentDir: File,
        sanitizedBase: String,
        extension: String,
        currentFile: File
    ): File {
        val extSuffix = if (extension.isNotBlank()) ".$extension" else ""
        val primaryCandidate = File(parentDir, "$sanitizedBase$extSuffix")
        if (!primaryCandidate.exists() || primaryCandidate.absolutePath.equals(currentFile.absolutePath, ignoreCase = true)) {
            return primaryCandidate
        }
        for (counter in 2..999) {
            val candidate = File(parentDir, "$sanitizedBase ($counter)$extSuffix")
            if (!candidate.exists() || candidate.absolutePath.equals(currentFile.absolutePath, ignoreCase = true)) {
                return candidate
            }
        }
        return primaryCandidate
    }

    /**
     * Attempts a fast, zero-audio-copy in-place update of the MP3 TIT2 (ID3v2) and Title (ID3v1) frames.
     * Preserves all existing frames (artwork, lyrics, artist, album, custom frames) without rewriting
     * the multi-megabyte audio stream whenever the updated TIT2 frame fits within the existing ID3v2 block.
     */
    private fun tryUpdateMp3TitleInPlace(file: File, newTitle: String): Boolean {
        val fileLength = file.length()
        if (fileLength < 128) return false
        val originalLastModified = try { file.lastModified() } catch (_: Exception) { 0L }

        try {
            RandomAccessFile(file, "rw").use { raf ->
                // Check ID3v2 header at start first before modifying ID3v1
                raf.seek(0)
                val header = ByteArray(10)
                if (raf.read(header) != 10) return false
                if (header[0] != 'I'.code.toByte() ||
                    header[1] != 'D'.code.toByte() ||
                    header[2] != '3'.code.toByte()
                ) {
                    return false
                }

                val versionMajor = header[3].toInt() and 0xFF
                val flags = header[5].toInt() and 0xFF
                // Skip in-place if extended header, unsynchronisation, or v2.4 footer flags are set
                if (versionMajor !in 3..4 || (flags and 0xD0) != 0) {
                    return false
                }

                val tagSize = ((header[6].toInt() and 0x7F) shl 21) or
                    ((header[7].toInt() and 0x7F) shl 14) or
                    ((header[8].toInt() and 0x7F) shl 7) or
                    (header[9].toInt() and 0x7F)

                if (tagSize < 16 || tagSize > 16 * 1024 * 1024 || 10L + tagSize >= fileLength) {
                    return false
                }

                val existingTagData = ByteArray(tagSize)
                raf.readFully(existingTagData)

                val rebuiltFrames = ByteArrayOutputStream(tagSize)
                // Write updated TIT2 frame first using version-appropriate encoding
                val tit2Body = if (versionMajor == 4) {
                    val utf8 = newTitle.toByteArray(StandardCharsets.UTF_8)
                    ByteArray(1 + utf8.size).apply {
                        this[0] = 0x03.toByte()
                        System.arraycopy(utf8, 0, this, 1, utf8.size)
                    }
                } else {
                    val utf16 = newTitle.toByteArray(Charsets.UTF_16LE)
                    ByteArray(3 + utf16.size).apply {
                        this[0] = 0x01.toByte()
                        this[1] = 0xFF.toByte()
                        this[2] = 0xFE.toByte()
                        System.arraycopy(utf16, 0, this, 3, utf16.size)
                    }
                }
                writeFrameWithVersion(rebuiltFrames, "TIT2", tit2Body, versionMajor)

                var offset = 0
                while (offset + 10 <= tagSize) {
                    val b0 = existingTagData[offset].toInt() and 0xFF
                    val b1 = existingTagData[offset + 1].toInt() and 0xFF
                    val b2 = existingTagData[offset + 2].toInt() and 0xFF
                    val b3 = existingTagData[offset + 3].toInt() and 0xFF
                    if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) {
                        break // Reached valid padding
                    }
                    val isValidId = isValidFrameIdChar(b0) && isValidFrameIdChar(b1) &&
                        isValidFrameIdChar(b2) && isValidFrameIdChar(b3)
                    if (!isValidId) {
                        // Do NOT silently drop remaining frames on unrecognized structure; fall back to full tag rebuild
                        return false
                    }

                    val frameId = String(existingTagData, offset, 4, StandardCharsets.ISO_8859_1)
                    val frameSize = if (versionMajor == 4) {
                        ((existingTagData[offset + 4].toInt() and 0x7F) shl 21) or
                            ((existingTagData[offset + 5].toInt() and 0x7F) shl 14) or
                            ((existingTagData[offset + 6].toInt() and 0x7F) shl 7) or
                            (existingTagData[offset + 7].toInt() and 0x7F)
                    } else {
                        ((existingTagData[offset + 4].toInt() and 0xFF) shl 24) or
                            ((existingTagData[offset + 5].toInt() and 0xFF) shl 16) or
                            ((existingTagData[offset + 6].toInt() and 0xFF) shl 8) or
                            (existingTagData[offset + 7].toInt() and 0xFF)
                    }

                    if (frameSize < 0 || offset + 10 + frameSize > tagSize) {
                        return false
                    }

                    if (frameId != "TIT2") {
                        rebuiltFrames.write(existingTagData, offset, 10 + frameSize)
                    }
                    offset += 10 + frameSize
                }

                val newFramesBytes = rebuiltFrames.toByteArray()
                if (newFramesBytes.size > tagSize) {
                    return false
                }

                val paddedBlock = ByteArray(tagSize)
                System.arraycopy(newFramesBytes, 0, paddedBlock, 0, newFramesBytes.size)
                raf.seek(10)
                raf.write(paddedBlock)

                // Update ID3v1 title at tail if present
                raf.seek(fileLength - 128)
                val id3v1Sig = ByteArray(3)
                raf.readFully(id3v1Sig)
                if (id3v1Sig[0] == 'T'.code.toByte() &&
                    id3v1Sig[1] == 'A'.code.toByte() &&
                    id3v1Sig[2] == 'G'.code.toByte()
                ) {
                    val titleBytes = ByteArray(30)
                    writeFixedString(titleBytes, 0, 30, newTitle)
                    raf.seek(fileLength - 125)
                    raf.write(titleBytes)
                }

                try { raf.fd.sync() } catch (_: Exception) {}
                if (originalLastModified > 0L) {
                    try { file.setLastModified(originalLastModified) } catch (_: Exception) {}
                }
                return true
            }
        } catch (_: Exception) {
            return false
        }
    }

    private fun isValidFrameIdChar(c: Int): Boolean {
        return (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code)
    }

    private fun writeFrameWithVersion(
        out: ByteArrayOutputStream,
        frameId: String,
        frameData: ByteArray,
        versionMajor: Int
    ) {
        val idBytes = frameId.toByteArray(StandardCharsets.ISO_8859_1)
        val frameSize = frameData.size
        out.write(idBytes, 0, 4)
        if (versionMajor == 4) {
            out.write((frameSize shr 21) and 0x7F)
            out.write((frameSize shr 14) and 0x7F)
            out.write((frameSize shr 7) and 0x7F)
            out.write(frameSize and 0x7F)
        } else {
            out.write((frameSize shr 24) and 0xFF)
            out.write((frameSize shr 16) and 0xFF)
            out.write((frameSize shr 8) and 0xFF)
            out.write(frameSize and 0xFF)
        }
        out.write(0x00)
        out.write(0x00)
        out.write(frameData)
    }

    fun resolvePlayableContentUri(
        context: Context,
        songId: Long,
        filePath: String,
        fallbackContentUriString: String
    ): String {
        if (filePath.isBlank()) return fallbackContentUriString
        val file = File(filePath)
        val mediaUri = resolveMediaStoreUriByPath(context, filePath)
        if (mediaUri != null) {
            return mediaUri.toString()
        }
        if (fallbackContentUriString.startsWith("content://")) {
            val queriedPath = queryMediaStorePathByUri(context, Uri.parse(fallbackContentUriString))
            if (queriedPath != null && queriedPath.equals(filePath, ignoreCase = true)) {
                return fallbackContentUriString
            }
        }
        if (songId in 1 until 1_000_000_000_000L) {
            val candidateUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, songId)
            val queriedPath = queryMediaStorePathByUri(context, candidateUri)
            if (queriedPath != null && queriedPath.equals(filePath, ignoreCase = true)) {
                return candidateUri.toString()
            }
        }
        return if (file.exists() && file.canRead() && file.length() > 0L) {
            Uri.fromFile(file).toString()
        } else {
            fallbackContentUriString
        }
    }

    private fun queryMediaStorePathByUri(context: Context, uri: Uri): String? {
        return try {
            @Suppress("DEPRECATION")
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media.DATA),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    if (col >= 0) cursor.getString(col) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveMediaStoreUriByPath(context: Context, filePath: String): Uri? {
        if (filePath.isBlank()) return null
        return try {
            @Suppress("DEPRECATION")
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DATA} = ?",
                arrayOf(filePath),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    if (id > 0L) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun updateMediaStoreTitleAndFile(
        context: Context,
        songId: Long,
        originalPath: String,
        contentUriString: String?,
        newTitle: String,
        newArtist: String?,
        newAlbum: String?,
        newFile: File?,
        originalLastModifiedMs: Long
    ): String? {
        val targetUri: Uri? = resolveMediaStoreUriByPath(context, originalPath)
            ?: when {
                !contentUriString.isNullOrBlank() && contentUriString.startsWith("content://") -> Uri.parse(contentUriString)
                songId in 1 until 1_000_000_000_000L -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, songId)
                else -> newFile?.let { resolveMediaStoreUriByPath(context, it.absolutePath) }
            }

        if (targetUri != null) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, newTitle)
                if (!newArtist.isNullOrBlank()) {
                    put(MediaStore.Audio.Media.ARTIST, newArtist)
                }
                if (!newAlbum.isNullOrBlank()) {
                    put(MediaStore.Audio.Media.ALBUM, newAlbum)
                }
                if (newFile != null) {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, newFile.name)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        @Suppress("DEPRECATION")
                        put(MediaStore.Audio.Media.DATA, newFile.absolutePath)
                    }
                }
                if (originalLastModifiedMs > 0L && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    put(MediaStore.Audio.Media.DATE_MODIFIED, originalLastModifiedMs / 1000L)
                }
            }
            try {
                var rows = try {
                    context.contentResolver.update(targetUri, values, null, null)
                } catch (_: Exception) {
                    0
                }
                // On some OEM Scoped Storage providers, updating TITLE + DISPLAY_NAME together throws.
                // Retry DISPLAY_NAME first so the file rename succeeds, then update metadata fields.
                if (rows <= 0 && newFile != null) {
                    val renameOnly = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, newFile.name)
                    }
                    rows = try {
                        context.contentResolver.update(targetUri, renameOnly, null, null)
                    } catch (_: Exception) {
                        0
                    }
                    val metaOnly = ContentValues().apply {
                        put(MediaStore.Audio.Media.TITLE, newTitle)
                        if (!newArtist.isNullOrBlank()) put(MediaStore.Audio.Media.ARTIST, newArtist)
                        if (!newAlbum.isNullOrBlank()) put(MediaStore.Audio.Media.ALBUM, newAlbum)
                    }
                    try {
                        rows = maxOf(rows, context.contentResolver.update(targetUri, metaOnly, null, null))
                    } catch (_: Exception) {}
                } else if (rows <= 0) {
                    val titleOnly = ContentValues().apply {
                        put(MediaStore.Audio.Media.TITLE, newTitle)
                    }
                    rows = try {
                        context.contentResolver.update(targetUri, titleOnly, null, null)
                    } catch (_: Exception) {
                        0
                    }
                }
                if (rows > 0) {
                    queryMediaStorePathByUri(context, targetUri)?.let { return it }
                }
            } catch (_: Exception) {}
        }
        return newFile?.takeIf { it.exists() }?.absolutePath
    }
}
