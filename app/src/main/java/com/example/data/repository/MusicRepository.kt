package com.example.data.repository

import com.example.data.local.*
import com.example.data.model.*
import com.example.scanner.LibraryScanner
import com.example.scanner.ScanProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

data class LocalSongSyncProgress(
    val isSyncing: Boolean = false,
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val updatedCount: Int = 0,
    val isCompleted: Boolean = false
)

class MusicRepository(
    private val songDao: SongDao,
    private val folderDao: FolderDao,
    private val playlistDao: PlaylistDao,
    private val historyDao: HistoryDao,
    private val lyricsDao: LyricsDao,
    private val recentSearchDao: RecentSearchDao,
    private val smartPlaylistDao: SmartPlaylistDao,
    private val libraryScanner: LibraryScanner,
    private val smartPlaylistMetadataStore: SmartPlaylistMetadataStore? = null,
    private val previousQueueDao: PreviousQueueDao? = null
) {

    private val _localSongSyncProgress = MutableStateFlow(LocalSongSyncProgress())
    val localSongSyncProgress: StateFlow<LocalSongSyncProgress> = _localSongSyncProgress.asStateFlow()
    private val sessionRecordMutex = kotlinx.coroutines.sync.Mutex()

    fun resetLocalSongSyncProgress() {
        _localSongSyncProgress.value = LocalSongSyncProgress()
    }

    val allSongs: Flow<List<Song>> = songDao.getAllSongs()
        .distinctUntilChanged()
        .map { list -> list.map { it.toDomainModel() } }
        .flowOn(Dispatchers.Default)
    val favoriteSongs: Flow<List<Song>> = songDao.getFavoriteSongs()
        .distinctUntilChanged()
        .map { list -> list.map { it.toDomainModel() } }
        .flowOn(Dispatchers.Default)
    val recentlyAddedSongs: Flow<List<Song>> = songDao.getRecentlyAddedSongs()
        .distinctUntilChanged()
        .map { list -> list.map { it.toDomainModel() } }
        .flowOn(Dispatchers.Default)
    val recentlyPlayedSongs: Flow<List<Song>> = combine(
        historyDao.getRecentlyPlayedHistory(200).distinctUntilChanged(),
        songDao.getRecentlyPlayedSongs().distinctUntilChanged()
    ) { historyList, legacySongs ->
        if (historyList.isNotEmpty()) {
            val seenKeys = mutableSetOf<String>()
            val uniqueList = mutableListOf<Song>()
            for (item in historyList) {
                val key = if (item.song.id > 0) "id_${item.song.id}" else "path_${item.song.path}"
                if (seenKeys.add(key)) {
                    val playCount = item.song.playCount.coerceAtLeast(1)
                    uniqueList.add(
                        item.song.toDomainModel().copy(
                            lastPlayed = item.historyStartedAt,
                            playCount = playCount
                        )
                    )
                }
                if (uniqueList.size >= 100) break
            }
            uniqueList
        } else {
            legacySongs.take(100).map { it.toDomainModel() }
        }
    }.flowOn(Dispatchers.Default)
    val mostPlayedSongs: Flow<List<Song>> = songDao.getMostPlayedSongs()
        .distinctUntilChanged()
        .map { list -> list.map { it.toDomainModel() } }
        .flowOn(Dispatchers.Default)
    val scanProgress: Flow<ScanProgress> = libraryScanner.scanProgress
    val allFolders: Flow<List<FolderInfo>> = folderDao.getAllFolders()
        .distinctUntilChanged()
        .map { list -> list.map { it.toDomainModel() } }
        .flowOn(Dispatchers.Default)
    val recentSearches: Flow<List<String>> = recentSearchDao.getRecentSearches().distinctUntilChanged()
    val smartPlaylists: Flow<List<SmartPlaylist>> = if (smartPlaylistMetadataStore != null) {
        combine(
            smartPlaylistDao.getAllSmartPlaylists().distinctUntilChanged(),
            smartPlaylistMetadataStore.metadataMap
        ) { entities, metaMap ->
            entities.map { entity ->
                smartPlaylistMetadataStore.applyMetadata(entity, metaMap)
            }.sortedWith(
                compareBy<SmartPlaylist> { it.displayOrder }
                    .thenByDescending { it.createdAt }
            )
        }.flowOn(Dispatchers.Default)
    } else {
        smartPlaylistDao.getAllSmartPlaylists()
            .distinctUntilChanged()
            .map { list -> list.map { it.toDomainModel() } }
            .flowOn(Dispatchers.Default)
    }

    val previousQueues: Flow<List<PreviousQueueSnapshot>> = if (previousQueueDao == null) {
        kotlinx.coroutines.flow.flowOf(emptyList())
    } else {
        combine(
            previousQueueDao.getAllPreviousQueuesWithItems().distinctUntilChanged(),
            songDao.getAllSongs().distinctUntilChanged()
        ) { queueRows, validSongEntities ->
            val validSongs = validSongEntities.map { it.toDomainModel() }
            val totalSongCount = try { songDao.getSongCountOnce() } catch (_: Exception) { validSongs.size }
            resolvePreviousQueueSnapshots(
                rows = queueRows,
                validSongs = validSongs,
                hasLibraryCatalog = totalSongCount > 0
            )
        }.flowOn(Dispatchers.IO)
    }

    suspend fun getPreviousQueuesOnce(): List<PreviousQueueSnapshot> = withContext(Dispatchers.IO) {
        val dao = previousQueueDao ?: return@withContext emptyList()
        val rows = dao.getAllPreviousQueuesWithItemsOnce()
        val validSongs = songDao.getValidSongsOnce().map { it.toDomainModel() }
        val totalSongCount = try { songDao.getSongCountOnce() } catch (_: Exception) { validSongs.size }
        resolvePreviousQueueSnapshots(
            rows = rows,
            validSongs = validSongs,
            hasLibraryCatalog = totalSongCount > 0
        )
    }

    suspend fun savePreviousQueueSnapshot(
        songs: List<Song>,
        lastQueueIndex: Int,
        lastPositionMs: Long,
        sourceContext: String = "UNKNOWN",
        capturedAtMs: Long = System.currentTimeMillis()
    ): Long = withContext(Dispatchers.IO) {
        val dao = previousQueueDao ?: return@withContext -1L
        if (songs.isEmpty()) return@withContext -1L
        val safeIndex = lastQueueIndex.coerceIn(songs.indices)
        val safePos = lastPositionMs.coerceAtLeast(0L)
        val queueEntity = PreviousQueueEntity(
            slotIndex = 0,
            capturedAtMs = capturedAtMs,
            sourceContext = sourceContext.ifBlank { "UNKNOWN" },
            lastQueueIndex = safeIndex,
            lastPositionMs = safePos
        )
        val itemEntities = songs.mapIndexed { pos, song ->
            PreviousQueueItemEntity.fromSong(queueId = 0L, position = pos, song = song)
        }
        dao.pushSnapshotAndTrimToFour(queueEntity, itemEntities)
    }

    suspend fun deletePreviousQueue(queueId: Long) = withContext(Dispatchers.IO) {
        previousQueueDao?.deletePreviousQueueAndReindex(queueId)
    }

    suspend fun clearAllPreviousQueues() = withContext(Dispatchers.IO) {
        previousQueueDao?.clearAllPreviousQueues()
    }

    suspend fun createPlaylistFromPreviousQueue(
        playlistName: String,
        snapshot: PreviousQueueSnapshot
    ): Pair<Long, Int> = withContext(Dispatchers.IO) {
        val cleanName = com.example.util.InputLimits.clampSingleLine(
            playlistName.trim(),
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        ).ifBlank { snapshot.slotLabel }

        val validSongs = songDao.getValidSongsOnce().map { it.toDomainModel() }
        val totalSongCount = try { songDao.getSongCountOnce() } catch (_: Exception) { validSongs.size }
        val validById = validSongs.associateBy { it.id }
        val validByNormPath = validSongs
            .filter { it.path.isNotBlank() }
            .associateBy { normalizeTrackPath(it.path) }
        val hasLibraryCatalog = totalSongCount > 0

        val resolvedSongIds = snapshot.tracks.mapNotNull { track ->
            val resolved = resolveTrack(
                fallbackSong = track.song,
                initiallyAvailable = track.isAvailable,
                validById = validById,
                validByNormPath = validByNormPath,
                hasLibraryCatalog = hasLibraryCatalog
            )
            if (resolved.second) resolved.first.id.takeIf { it > 0L } else null
        }.distinct()

        if (resolvedSongIds.isEmpty()) {
            return@withContext Pair(-1L, 0)
        }

        val playlistId = playlistDao.insertPlaylist(
            PlaylistEntity(
                name = cleanName,
                createdAt = System.currentTimeMillis()
            )
        )
        val crossRefs = resolvedSongIds.mapIndexed { idx, sId ->
            PlaylistSongCrossRef(playlistId = playlistId, songId = sId, position = idx)
        }
        playlistDao.updatePlaylistOrder(playlistId, crossRefs)
        Pair(playlistId, resolvedSongIds.size)
    }

    companion object {
        internal fun normalizeTrackPath(path: String): String =
            path.replace('\\', '/').trim().lowercase()

        internal fun isSongFileAvailableOnDisk(song: Song): Boolean {
            if (song.isMissing || song.isCorrupted) return false
            val uriStr = song.contentUriString.trim()
            if (uriStr.startsWith("file://", ignoreCase = true)) {
                val uriPath = try { android.net.Uri.parse(uriStr).path } catch (_: Exception) { null }
                val targetPath = uriPath?.takeIf { it.isNotBlank() } ?: song.path
                if (targetPath.isBlank()) return false
                val file = java.io.File(targetPath)
                return file.exists() && file.isFile
            }
            if (song.path.isNotBlank()) {
                val file = java.io.File(song.path)
                if (uriStr.isBlank()) {
                    return file.exists() && file.isFile
                }
                // If the parent directory actually exists on this filesystem (real device or test temp dir),
                // verify the target file has not been deleted from disk.
                val parentExists = try { file.parentFile?.exists() == true } catch (_: Exception) { false }
                if (parentExists) {
                    return file.exists() && file.isFile
                }
            }
            return uriStr.isNotBlank() || song.path.isNotBlank()
        }

        internal fun resolveTrack(
            fallbackSong: Song,
            initiallyAvailable: Boolean,
            validById: Map<Long, Song>,
            validByNormPath: Map<String, Song>,
            hasLibraryCatalog: Boolean
        ): Pair<Song, Boolean> {
            if (!initiallyAvailable) {
                return fallbackSong to false
            }
            val liveById = if (fallbackSong.id > 0L) validById[fallbackSong.id] else null
            val liveByPath = if (liveById == null && fallbackSong.path.isNotBlank()) {
                validByNormPath[normalizeTrackPath(fallbackSong.path)]
            } else null
            val matched = liveById ?: liveByPath

            if (matched != null) {
                val available = isSongFileAvailableOnDisk(matched)
                return matched to available
            }
            if (hasLibraryCatalog) {
                return fallbackSong to false
            }
            val available = isSongFileAvailableOnDisk(fallbackSong)
            return fallbackSong to available
        }

        internal fun resolvePreviousQueueSnapshots(
            rows: List<PreviousQueueWithItems>,
            validSongs: List<Song>,
            hasLibraryCatalog: Boolean
        ): List<PreviousQueueSnapshot> {
            val validById = validSongs.associateBy { it.id }
            val validByNormPath = validSongs
                .filter { it.path.isNotBlank() }
                .associateBy { normalizeTrackPath(it.path) }

            return rows.take(4).mapIndexed { idx, row ->
                val sortedItems = row.items.sortedBy { it.position }
                val tracks = sortedItems.mapIndexed { pos, item ->
                    val fallback = item.toFallbackSong()
                    val (resolvedSong, isAvailable) = resolveTrack(
                        fallbackSong = fallback,
                        initiallyAvailable = true,
                        validById = validById,
                        validByNormPath = validByNormPath,
                        hasLibraryCatalog = hasLibraryCatalog
                    )
                    PreviousQueueTrack(
                        position = pos,
                        song = resolvedSong,
                        isAvailable = isAvailable
                    )
                }
                val safeLastIdx = if (tracks.isEmpty()) 0 else row.queue.lastQueueIndex.coerceIn(tracks.indices)
                PreviousQueueSnapshot(
                    id = row.queue.id,
                    slotIndex = idx,
                    capturedAtMs = row.queue.capturedAtMs,
                    sourceContext = row.queue.sourceContext,
                    lastQueueIndex = safeLastIdx,
                    lastPositionMs = row.queue.lastPositionMs.coerceAtLeast(0L),
                    tracks = tracks
                )
            }
        }
    }

    suspend fun createSmartPlaylist(smartPlaylist: SmartPlaylist): Long {
        val currentCount = smartPlaylistDao.getSmartPlaylistCountOnce()
        val safeName = com.example.util.InputLimits.clampSingleLine(
            smartPlaylist.name.trim(),
            com.example.util.InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH
        )
        val withOrder = smartPlaylist.copy(
            name = safeName,
            displayOrder = if (smartPlaylist.displayOrder == Int.MAX_VALUE) currentCount else smartPlaylist.displayOrder
        )
        smartPlaylistMetadataStore?.saveFromSmartPlaylist(withOrder)
        return smartPlaylistDao.insertSmartPlaylist(SmartPlaylistEntity.fromDomainModel(withOrder))
    }

    suspend fun updateSmartPlaylist(previous: SmartPlaylist, updated: SmartPlaylist): SmartPlaylist {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            updated.name.trim(),
            com.example.util.InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH
        )
        val normalized = updated.copy(
            id = previous.id,
            name = safeName,
            createdAt = previous.createdAt,
            displayOrder = if (updated.displayOrder == Int.MAX_VALUE) previous.displayOrder else updated.displayOrder,
            artworkUri = updated.artworkUri ?: previous.artworkUri
        )
        smartPlaylistMetadataStore?.renameKeyIfNeeded(previous.name, previous.createdAt, normalized)
        smartPlaylistDao.insertSmartPlaylist(SmartPlaylistEntity.fromDomainModel(normalized))
        return normalized
    }

    suspend fun updateSmartPlaylistArtwork(smartPlaylist: SmartPlaylist, artworkUri: String?): SmartPlaylist {
        val cleaned = artworkUri?.takeIf { it.isNotBlank() }
        smartPlaylistMetadataStore?.updateArtworkUri(smartPlaylist.name, smartPlaylist.createdAt, cleaned)
        return smartPlaylist.copy(artworkUri = cleaned)
    }

    suspend fun renameSmartPlaylist(smartPlaylist: SmartPlaylist, newName: String): SmartPlaylist {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            newName.trim(),
            com.example.util.InputLimits.MAX_SMART_PLAYLIST_NAME_LENGTH
        )
        if (safeName.isBlank()) return smartPlaylist
        val updated = smartPlaylist.copy(name = safeName)
        return updateSmartPlaylist(smartPlaylist, updated)
    }

    suspend fun saveSmartPlaylistTrackOrder(smartPlaylist: SmartPlaylist, orderedSongs: List<Song>): SmartPlaylist {
        val signatures = orderedSongs.map { com.example.data.sync.SongIdentityHelper.computeSignature(it) }
            .filter { it.isNotBlank() }
        smartPlaylistMetadataStore?.saveCustomTrackOrder(smartPlaylist.name, smartPlaylist.createdAt, signatures)
        return smartPlaylist.copy(customTrackOrder = signatures)
    }

    suspend fun resetSmartPlaylistTrackOrder(smartPlaylist: SmartPlaylist): SmartPlaylist {
        smartPlaylistMetadataStore?.clearCustomTrackOrder(smartPlaylist.name, smartPlaylist.createdAt)
        return smartPlaylist.copy(customTrackOrder = emptyList())
    }

    suspend fun reorderSmartPlaylists(orderedPlaylists: List<SmartPlaylist>) {
        smartPlaylistMetadataStore?.saveDisplayOrders(orderedPlaylists)
    }

    suspend fun deleteSmartPlaylist(id: Long) {
        val existing = smartPlaylistDao.getAllSmartPlaylistsOnce().firstOrNull { it.id == id }
        smartPlaylistDao.deleteSmartPlaylist(id)
        if (existing != null) {
            smartPlaylistMetadataStore?.removeMetadata(existing.name, existing.createdAt)
        }
    }

    val allPlaylists: Flow<List<Playlist>> = playlistDao.getAllPlaylistsWithDetails()
        .distinctUntilChanged()
        .map { list ->
            list.map { item ->
                Playlist(
                    id = item.id,
                    name = item.name,
                    songCount = item.songCount,
                    totalDurationMs = item.totalDurationMs,
                    createdAt = item.createdAt,
                    isPinned = item.isPinned,
                    artworkUri = item.artworkUri
                )
            }
        }
        .flowOn(Dispatchers.Default)

    suspend fun scanLibrary(
        ignoreAudioDurationMs: Long = 0L,
        maxAudioDurationMs: Long = Long.MAX_VALUE,
        forceFullScan: Boolean = false,
        showProgress: Boolean = true
    ) {
        val included = if (forceFullScan) emptyList() else folderDao.getIncludedFoldersList()
        val excluded = folderDao.getExcludedFoldersList()
        libraryScanner.refreshDirectoryObservers()
        libraryScanner.scanLibrary(included, excluded, ignoreAudioDurationMs, maxAudioDurationMs, showProgress = showProgress)
    }

    suspend fun quickScanAndCleanLibrary(
        ignoreAudioDurationMs: Long = 0L,
        maxAudioDurationMs: Long = Long.MAX_VALUE,
        forceFullScan: Boolean = false,
        skipIfAlreadyScanning: Boolean = false,
        showProgress: Boolean = false
    ) {
        val included = if (forceFullScan) emptyList() else folderDao.getIncludedFoldersList()
        val excluded = folderDao.getExcludedFoldersList()
        libraryScanner.refreshDirectoryObservers()
        libraryScanner.quickScanAndCleanLibrary(
            includedFolders = included,
            excludedFolders = excluded,
            ignoreAudioDurationMs = ignoreAudioDurationMs,
            maxAudioDurationMs = maxAudioDurationMs,
            skipIfAlreadyScanning = skipIfAlreadyScanning,
            showProgress = showProgress
        )
    }

    fun isScanActive(): Boolean = libraryScanner.isScanActive()

    suspend fun detectAndImportNewSongs(): Int {
        return libraryScanner.detectAndImportNewSongs()
    }

    val mostPlayedPlaylists: Flow<List<Playlist>> = playlistDao.getMostPlayedPlaylistsWithDetails(1000).map { list ->
        list.map { item ->
            Playlist(
                id = item.id,
                name = item.name,
                songCount = item.songCount,
                totalDurationMs = item.totalDurationMs,
                createdAt = item.createdAt,
                isPinned = item.isPinned,
                artworkUri = item.artworkUri
            )
        }
    }

    suspend fun recordPlaylistPlay(playlistId: Long) {
        if (playlistId <= 0) return
        try {
            playlistDao.recordPlaylistPlay(
                PlaylistPlayEventEntity(
                    playlistId = playlistId,
                    timestamp = System.currentTimeMillis()
                )
            )
        } catch (_: Exception) {}
    }

    suspend fun checkAndSeedInitialData() {
        try {
            songDao.deleteSampleSongs()
        } catch (_: Exception) {}
    }

    suspend fun setFavorite(songId: Long, isFavorite: Boolean, path: String = "") {
        if (path.isNotBlank()) {
            songDao.setFavoriteBySong(songId, path, isFavorite)
        } else {
            songDao.setFavorite(songId, isFavorite)
        }
        try {
            val song = if (songId > 0) songDao.getSongById(songId)?.toDomainModel() else if (path.isNotBlank()) songDao.getSongByPath(path)?.toDomainModel() else null
            if (song != null) {
            }
        } catch (_: Exception) {}
    }

    suspend fun clearAllFavorites() {
        songDao.clearAllFavorites()
    }

    suspend fun recordPlaybackSession(
        sessionId: String,
        trackId: Long,
        startedAt: Long,
        endedAt: Long,
        listenedDurationMs: Long,
        sourceContext: String,
        totalTrackDurationMs: Long,
        scrobbleThresholdType: String = "SECONDS",
        scrobbleThresholdValue: Int = 30
    ) {
        if (listenedDurationMs < 1000L || trackId <= 0L) return
        val completionPercentage = if (totalTrackDurationMs > 0) {
            (listenedDurationMs.toFloat() / totalTrackDurationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        sessionRecordMutex.lock()
        try {
            val existing = historyDao.getHistoryBySessionId(sessionId)
            val wasAlreadyQualified = existing?.isQualified == true

            val qualifies = if (scrobbleThresholdType == "PERCENTAGE") {
                val ratio = (scrobbleThresholdValue.coerceIn(1, 100) / 100f)
                completionPercentage >= ratio || (totalTrackDurationMs <= 0L && listenedDurationMs >= 15000L)
            } else {
                val thresholdMs = (scrobbleThresholdValue.coerceAtLeast(1) * 1000L)
                listenedDurationMs >= thresholdMs
            }

            val isNowQualified = wasAlreadyQualified || qualifies

            val entity = PlaybackHistoryEntity(
                id = existing?.id ?: 0L,
                trackId = trackId,
                startedAt = startedAt,
                endedAt = endedAt,
                listenedDurationMs = listenedDurationMs,
                sourceContext = sourceContext,
                completionPercentage = completionPercentage,
                sessionId = sessionId,
                isQualified = isNowQualified,
                createdAt = existing?.createdAt ?: startedAt
            )
            historyDao.insertPlaybackHistory(entity)

            if (isNowQualified && !wasAlreadyQualified) {
                songDao.recordPlay(trackId, startedAt)
            }
        } finally {
            sessionRecordMutex.unlock()
        }
    }

    suspend fun clearRecentlyPlayedHistory() {
        historyDao.clearHistory()
        songDao.clearRecentlyPlayedHistory()
    }

    suspend fun deleteSong(song: Song, context: android.content.Context): Pair<Boolean, String?> {
        var fileDeleted = false
        var errorMsg: String? = null

        try {
            val file = java.io.File(song.path)
            if (file.exists()) {
                fileDeleted = file.delete()
                val lrcFile = java.io.File(file.parentFile, "${file.nameWithoutExtension}.lrc")
                if (lrcFile.exists()) {
                    lrcFile.delete()
                }
            }
            if (!fileDeleted && song.contentUriString.isNotEmpty()) {
                val uri = android.net.Uri.parse(song.contentUriString)
                val rows = context.contentResolver.delete(uri, null, null)
                fileDeleted = rows > 0
            }
            if (!fileDeleted && song.id > 0) {
                val mediaStoreUri = android.content.ContentUris.withAppendedId(
                    android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    song.id
                )
                val rows = context.contentResolver.delete(mediaStoreUri, null, null)
                fileDeleted = rows > 0
            }

            try {
                android.media.MediaScannerConnection.scanFile(
                    context,
                    arrayOf(song.path),
                    null
                ) { _, _ -> }
            } catch (_: Exception) {}
        } catch (e: SecurityException) {
            errorMsg = "Storage permission denied for ${song.displayTitle}"
            e.printStackTrace()
        } catch (e: Exception) {
            errorMsg = e.localizedMessage ?: "Deletion failed"
            e.printStackTrace()
        }

        val fileNoLongerExists = !java.io.File(song.path).exists()
        if (fileDeleted || fileNoLongerExists) {
            songDao.deleteSong(song.id)
            lyricsDao.deleteLyrics(song.id)
            playlistDao.removeSongFromAllPlaylists(song.id)
            return Pair(true, null)
        }
        return Pair(false, errorMsg ?: "File could not be removed from storage")
    }

    suspend fun updateSongArtwork(songId: Long, artworkUri: String?) {
        songDao.updateSongArtwork(songId, artworkUri)
    }

    suspend fun updatePlaylistArtwork(playlistId: Long, artworkUri: String?) {
        playlistDao.updatePlaylistArtwork(playlistId, artworkUri)
    }

    fun getTotalDurationPlayedBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Long> {
        return historyDao.getTotalDurationPlayedBetween(startTime, endTime)
            .map { it ?: 0L }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    fun getDailyListeningStats(days: Int = 7): Flow<List<DailyListeningStat>> {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, -(days - 1))
        }
        val startTime = cal.timeInMillis

        val dayFormat = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault())
        val fullDateFormat = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())

        return historyDao.getPlaybackHistorySince(startTime).map { historyRecords ->
            val daySlots = mutableListOf<DailyListeningStat>()
            val currentCal = java.util.Calendar.getInstance()
            val todayDayOfYear = currentCal.get(java.util.Calendar.DAY_OF_YEAR)
            val todayYear = currentCal.get(java.util.Calendar.YEAR)

            for (i in 0 until days) {
                val dayCal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                    add(java.util.Calendar.DAY_OF_YEAR, -(days - 1 - i))
                }
                val dayStart = dayCal.timeInMillis
                val dayEnd = dayStart + 24L * 60 * 60 * 1000

                val isToday = (dayCal.get(java.util.Calendar.DAY_OF_YEAR) == todayDayOfYear && dayCal.get(java.util.Calendar.YEAR) == todayYear)
                val label = if (isToday) "Today" else dayFormat.format(dayCal.time)
                val fullDate = fullDateFormat.format(dayCal.time)

                val dayHistory = historyRecords.filter { it.startedAt in dayStart until dayEnd }
                val totalDuration = dayHistory.sumOf { it.listenedDurationMs }
                val count = dayHistory.count { it.isQualified }

                daySlots.add(
                    DailyListeningStat(
                        dayStartMs = dayStart,
                        dayLabel = label,
                        fullDate = fullDate,
                        durationMs = totalDuration,
                        trackCount = count,
                        isToday = isToday
                    )
                )
            }
            daySlots
        }
    }

    fun getTimeOfDayDistribution(startTime: Long): Flow<TimeOfDayDistribution> {
        return historyDao.getPlaybackHistorySince(startTime).map { records ->
            var morning = 0L
            var afternoon = 0L
            var evening = 0L
            var night = 0L

            val cal = java.util.Calendar.getInstance()
            for (rec in records) {
                cal.timeInMillis = rec.startedAt
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                when (hour) {
                    in 5..11 -> morning += rec.listenedDurationMs
                    in 12..16 -> afternoon += rec.listenedDurationMs
                    in 17..21 -> evening += rec.listenedDurationMs
                    else -> night += rec.listenedDurationMs
                }
            }
            TimeOfDayDistribution(
                morningDurationMs = morning,
                afternoonDurationMs = afternoon,
                eveningDurationMs = evening,
                nightDurationMs = night
            )
        }
    }

    fun getTrackCountBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Int> {
        return historyDao.getTrackCountBetween(startTime, endTime)
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    fun getUniqueTrackCountBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Int> {
        return historyDao.getUniqueTrackCountBetween(startTime, endTime)
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    fun getMostPlayedSongsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 20): Flow<List<Song>> {
        return historyDao.getMostPlayedSongsBetween(startTime, endTime, limit).map { list -> list.map { it.toDomainModel() } }
    }

    fun getTopArtistsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<ArtistStat>> {
        return historyDao.getTopArtistsBetween(startTime, endTime, limit).map { list ->
            list.map { ArtistStat(name = it.name, playCount = it.playCount, totalDurationMs = it.totalDurationMs) }
        }
    }

    fun getTopAlbumsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<AlbumStat>> {
        return historyDao.getTopAlbumsBetween(startTime, endTime, limit).map { list ->
            list.map { AlbumStat(name = it.name, artist = it.artist, artworkUri = it.artworkUri, playCount = it.playCount) }
        }
    }

    fun getMostPlayedPlaylistsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<Playlist>> {
        return historyDao.getMostPlayedPlaylistsBetween(startTime, endTime, limit).map { list ->
            list.map { item ->
                Playlist(
                    id = item.id,
                    name = item.name,
                    songCount = item.songCount,
                    totalDurationMs = item.totalDurationMs,
                    createdAt = item.createdAt,
                    isPinned = item.isPinned,
                    artworkUri = item.artworkUri
                )
            }
        }
    }

    fun getPlaybackHistoryBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<List<PlaybackHistoryEntity>> {
        return historyDao.getPlaybackHistoryBetween(startTime, endTime)
    }

    suspend fun getWrappedDataForPeriod(startTime: Long, endTime: Long = 9223372036854775807L): WrappedData = withContext(Dispatchers.IO) {
        val totalDurationMs = historyDao.getTotalDurationPlayedBetween(startTime, endTime).first() ?: 0L
        val trackCount = historyDao.getTrackCountBetween(startTime, endTime).first()
        val uniqueCount = historyDao.getUniqueTrackCountBetween(startTime, endTime).first()
        val topSongs = historyDao.getMostPlayedSongsBetween(startTime, endTime, 20).first().map { it.toDomainModel() }
        val topArtists = historyDao.getTopArtistsBetween(startTime, endTime, 10).first().map {
            ArtistStat(name = it.name, playCount = it.playCount, totalDurationMs = it.totalDurationMs)
        }
        val topAlbums = historyDao.getTopAlbumsBetween(startTime, endTime, 10).first().map {
            AlbumStat(name = it.name, artist = it.artist, artworkUri = it.artworkUri, playCount = it.playCount)
        }
        val history = historyDao.getPlaybackHistoryBetweenOnce(startTime, endTime)
        val allHistoryForStreak = if (startTime == 0L && endTime >= System.currentTimeMillis()) {
            history
        } else {
            historyDao.getPlaybackHistoryBetweenOnce(0L, 9223372036854775807L)
        }

        var morning = 0L
        var afternoon = 0L
        var evening = 0L
        var night = 0L
        val cal = java.util.Calendar.getInstance()
        val distinctDays = mutableSetOf<String>()
        val perTrackDurationMs = HashMap<Long, Long>()

        for (rec in history) {
            if (rec.listenedDurationMs > 0L) {
                perTrackDurationMs[rec.trackId] = (perTrackDurationMs[rec.trackId] ?: 0L) + rec.listenedDurationMs
                cal.timeInMillis = rec.startedAt
                val year = cal.get(java.util.Calendar.YEAR)
                val day = cal.get(java.util.Calendar.DAY_OF_YEAR)
                distinctDays.add("${year}_$day")

                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                when (hour) {
                    in 5..11 -> morning += rec.listenedDurationMs
                    in 12..16 -> afternoon += rec.listenedDurationMs
                    in 17..21 -> evening += rec.listenedDurationMs
                    else -> night += rec.listenedDurationMs
                }
            }
        }

        // Compute Current Streak & Highest Streak across active listening days
        val activeMidnights = java.util.TreeSet<Long>()
        val streakSource = if (allHistoryForStreak.isNotEmpty()) allHistoryForStreak else history
        for (rec in streakSource) {
            if (rec.listenedDurationMs <= 0L) continue
            cal.timeInMillis = rec.startedAt
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
            cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            activeMidnights.add(cal.timeInMillis)
        }

        var longestStreak = 0
        var runningStreak = 0
        var prevDayMs: Long? = null
        for (dayMs in activeMidnights) {
            if (prevDayMs == null) {
                runningStreak = 1
            } else {
                cal.timeInMillis = prevDayMs
                cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                if (cal.timeInMillis == dayMs) {
                    runningStreak += 1
                } else {
                    runningStreak = 1
                }
            }
            if (runningStreak > longestStreak) {
                longestStreak = runningStreak
            }
            prevDayMs = dayMs
        }

        val todayMidnight = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val yesterdayMidnight = java.util.Calendar.getInstance().apply {
            timeInMillis = todayMidnight
            add(java.util.Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis

        var currentStreak = 0
        val startCheckDay = when {
            activeMidnights.contains(todayMidnight) -> todayMidnight
            activeMidnights.contains(yesterdayMidnight) -> yesterdayMidnight
            else -> null
        }
        if (startCheckDay != null) {
            cal.timeInMillis = startCheckDay
            while (activeMidnights.contains(cal.timeInMillis)) {
                currentStreak += 1
                cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            }
        }
        if (currentStreak > longestStreak) {
            longestStreak = currentStreak
        }

        val timeOfDay = TimeOfDayDistribution(
            morningDurationMs = morning,
            afternoonDurationMs = afternoon,
            eveningDurationMs = evening,
            nightDurationMs = night
        )

        val hasRealListening = totalDurationMs > 0L || trackCount > 0
        val dominantVibe = timeOfDay.dominantVibe
        val (archetype, desc) = if (!hasRealListening) {
            Pair(
                "No Listening Yet",
                "No listening sessions were recorded during this selected timeframe."
            )
        } else {
            when (dominantVibe) {
                "Night Owl" -> Pair("Night Owl Explorer", "Your peak hours are late at night with immersive, uninterrupted listening sessions.")
                "Early Bird" -> Pair("Dawn Melodist", "You start your mornings energized with music that sets the rhythm for your day.")
                "Daytime Groover" -> Pair("Midday Flow Master", "Music fuels your daytime focus, keeping your productivity high and spirits upbeat.")
                else -> Pair("Sonic Harmonizer", "You unwind in the evenings with rich soundscapes and eclectic favorites.")
            }
        }

        val topSong = topSongs.firstOrNull()
        val topSongPlays = topSong?.playCount ?: 0
        val topSongDuration = if (topSong != null) perTrackDurationMs[topSong.id] ?: 0L else 0L

        WrappedData(
            totalMinutes = totalDurationMs / (1000L * 60L),
            totalTracks = trackCount,
            uniqueTracks = uniqueCount,
            activeDaysCount = distinctDays.size,
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            topSong = topSong,
            topSongPlayCount = topSongPlays,
            topSongDurationMs = topSongDuration,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            timeOfDay = timeOfDay,
            listenerArchetype = archetype,
            archetypeDescription = desc
        )
    }

    suspend fun addFolder(path: String, name: String, isExcluded: Boolean) {
        folderDao.insertFolder(
            FolderEntity(
                path = path,
                name = name,
                uriString = path,
                isExcluded = isExcluded
            )
        )
        libraryScanner.refreshDirectoryObservers()
    }

    suspend fun removeFolder(path: String) {
        folderDao.deleteFolder(path)
        libraryScanner.refreshDirectoryObservers()
    }

    suspend fun createPlaylist(name: String): Long {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            name.trim(),
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        )
        val id = playlistDao.insertPlaylist(PlaylistEntity(name = safeName))
        return id
    }

    /**
     * Batch creates or merges multiple playlists with their ordered song IDs on Dispatchers.IO.
     * Used by multiple M3U playlist import so importing 10+ playlists at once is instantaneous
     * and never causes N+1 single-song DB queries or UI freezes.
     */
    suspend fun createPlaylistsWithSongsBatch(
        playlistsToImport: List<Pair<String, List<Long>>>
    ): List<Pair<Long, Int>> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Pair<Long, Int>>()
        val existingPlaylists = playlistDao.getAllPlaylistsOnce()
        val existingByName = existingPlaylists.associateBy { it.name.trim().lowercase() }.toMutableMap()

        for ((rawName, songIds) in playlistsToImport) {
            val cleanName = rawName.trim().ifBlank { "Imported Playlist" }
            val existing = existingByName[cleanName.lowercase()]
            val playlistId = if (existing != null) {
                existing.id
            } else {
                val createdAt = System.currentTimeMillis()
                val newId = playlistDao.insertPlaylist(
                    PlaylistEntity(
                        name = cleanName,
                        createdAt = createdAt
                    )
                )
                existingByName[cleanName.lowercase()] = PlaylistEntity(
                    id = newId,
                    name = cleanName,
                    createdAt = createdAt
                )
                newId
            }

            val existingOrderedIds = playlistDao.getPlaylistSongsOnce(playlistId).map { it.id }
            val combinedUniqueIds = (existingOrderedIds + songIds).distinct()
            val crossRefs = combinedUniqueIds.mapIndexed { idx, sId ->
                PlaylistSongCrossRef(
                    playlistId = playlistId,
                    songId = sId,
                    position = idx
                )
            }
            if (crossRefs.isNotEmpty()) {
                playlistDao.updatePlaylistOrder(playlistId, crossRefs)
            }
            results.add(playlistId to combinedUniqueIds.size)
        }
        results
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String) {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            newName.trim(),
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        )
        if (safeName.isNotBlank()) {
            playlistDao.renamePlaylist(playlistId, safeName)
        }
    }

    suspend fun deletePlaylist(playlistId: Long) {
        playlistDao.deletePlaylist(playlistId)
        playlistDao.clearPlaylistSongs(playlistId)
    }

    suspend fun addSongToPlaylist(playlistId: Long, songId: Long, addAtTop: Boolean = false): Boolean {
        if (playlistDao.isSongInPlaylist(playlistId, songId) > 0) {
            return false
        }
        if (addAtTop) {
            val existingSongs = playlistDao.getPlaylistSongsOnce(playlistId)
            val crossRefs = mutableListOf<PlaylistSongCrossRef>()
            crossRefs.add(PlaylistSongCrossRef(playlistId, songId, 0))
            existingSongs.forEachIndexed { index, song ->
                crossRefs.add(PlaylistSongCrossRef(playlistId, song.id, index + 1))
            }
            playlistDao.updatePlaylistOrder(playlistId, crossRefs)
        } else {
            val count = playlistDao.getPlaylistSongCount(playlistId)
            playlistDao.insertPlaylistSong(PlaylistSongCrossRef(playlistId, songId, count))
        }
        return true
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        playlistDao.deletePlaylistSong(playlistId, songId)
    }

    suspend fun getPlaylistsContainingSong(songId: Long): List<Playlist> {
        return playlistDao.getPlaylistsContainingSong(songId).map { entity ->
            val count = playlistDao.getPlaylistSongCount(entity.id)
            val duration = playlistDao.getPlaylistTotalDuration(entity.id) ?: 0L
            entity.toDomainModel(count, duration)
        }
    }

    suspend fun removeDuplicateSongsFromPlaylist(playlistId: Long): Int {
        val songsList = playlistDao.getPlaylistSongsOnce(playlistId)
        if (songsList.size <= 1) return 0

        val seenKeys = mutableSetOf<String>()
        val uniqueSongIds = mutableListOf<Long>()
        var removedCount = 0

        for (song in songsList) {
            val key = "${song.title.lowercase().trim()}___${song.artist.lowercase().trim()}"
            if (seenKeys.add(key)) {
                uniqueSongIds.add(song.id)
            } else {
                removedCount++
            }
        }

        if (removedCount > 0) {
            playlistDao.clearPlaylistSongs(playlistId)
            val crossRefs = uniqueSongIds.mapIndexed { index, songId ->
                PlaylistSongCrossRef(playlistId, songId, index)
            }
            playlistDao.insertPlaylistSongs(crossRefs)
        }

        return removedCount
    }

    fun getPlaylistSongs(playlistId: Long): Flow<List<Song>> {
        return playlistDao.getPlaylistSongs(playlistId).map { list -> list.map { it.toDomainModel() } }
    }

    suspend fun updatePlaylistSongOrder(playlistId: Long, songIds: List<Long>) {
        val seen = mutableSetOf<Long>()
        val crossRefs = mutableListOf<PlaylistSongCrossRef>()
        var pos = 0
        for (songId in songIds) {
            if (seen.add(songId)) {
                crossRefs.add(PlaylistSongCrossRef(playlistId, songId, pos++))
            }
        }
        playlistDao.updatePlaylistOrder(playlistId, crossRefs)
    }

    fun searchSongs(query: String): Flow<List<Song>> {
        return songDao.searchSongs(query).map { list -> list.map { it.toDomainModel() } }
    }

    suspend fun addRecentSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isNotBlank()) {
            recentSearchDao.insertSearch(RecentSearchEntity(query = trimmed, timestamp = System.currentTimeMillis()))
        }
    }

    suspend fun deleteRecentSearch(query: String) {
        recentSearchDao.deleteSearch(query)
    }

    suspend fun clearRecentSearches() {
        recentSearchDao.clearAll()
    }

    suspend fun updateSongTags(
        song: Song,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newArtworkUri: String?,
        newLyrics: String?,
        context: android.content.Context,
        newGenre: String? = null,
        newYear: Int? = null,
        newTrackNumber: Int? = null
    ): Song {
        val existingManual = com.example.util.ManualTagStore.getManualMetadata(context, song.id, song.path)
        val trimmedTitle = newTitle.trim()
        val trimmedArtist = newArtist.trim()
        val trimmedAlbum = newAlbum.trim()
        val trimmedGenre = newGenre?.trim()

        val didEditTitle = (trimmedTitle.isNotBlank() && trimmedTitle != song.title && trimmedTitle != song.displayTitle) ||
            (trimmedTitle.isNotBlank() && trimmedTitle != song.title) ||
            existingManual?.titleEdited == true
        val didEditArtist = (trimmedArtist.isNotBlank() && trimmedArtist != song.artist && trimmedArtist != song.displayArtist) ||
            (trimmedArtist.isNotBlank() && trimmedArtist != song.artist) ||
            existingManual?.artistEdited == true
        val didEditAlbum = (trimmedAlbum.isNotBlank() && trimmedAlbum != song.album && trimmedAlbum != song.displayAlbum) ||
            (trimmedAlbum.isNotBlank() && trimmedAlbum != song.album) ||
            existingManual?.albumEdited == true
        val didEditGenre = (!trimmedGenre.isNullOrBlank() && trimmedGenre != song.genre) ||
            existingManual?.genreEdited == true
        val didEditYear = (newYear != null && newYear > 0 && newYear != song.year) ||
            existingManual?.yearEdited == true
        val didEditTrack = (newTrackNumber != null && newTrackNumber > 0 && newTrackNumber != song.trackNumber) ||
            existingManual?.trackEdited == true

        val didModifyArtworkInCall = !newArtworkUri.isNullOrBlank() && newArtworkUri != song.artworkUri
        val didEditArtwork = didModifyArtworkInCall || existingManual?.artworkEdited == true

        val didModifyTextTagsInCall = (trimmedTitle.isNotBlank() && trimmedTitle != song.title && trimmedTitle != song.displayTitle) ||
            (trimmedArtist.isNotBlank() && trimmedArtist != song.artist && trimmedArtist != song.displayArtist) ||
            (trimmedAlbum.isNotBlank() && trimmedAlbum != song.album && trimmedAlbum != song.displayAlbum)

        var finalArtworkUri = newArtworkUri
        if (didModifyArtworkInCall && !newArtworkUri.isNullOrBlank()) {
            val persistentUri = com.example.util.ArtworkManager.persistSongCover(context, song.id, newArtworkUri, song.path)
            if (!persistentUri.isNullOrBlank()) {
                finalArtworkUri = persistentUri
            }
        } else if (didEditArtwork && !existingManual?.artworkUri.isNullOrBlank()) {
            finalArtworkUri = existingManual?.artworkUri
        } else if (didModifyTextTagsInCall && !didEditArtwork) {
            // When user edits song title/artist/album without setting manual artwork, clear any stale online-fetched
            // artwork for the old title and re-check embedded artwork (or let online fetcher fetch for the new title)
            com.example.util.ArtworkManager.invalidateSongArtwork(context, song.id, deleteFiles = true)
            finalArtworkUri = com.example.util.ArtworkManager.getOrExtractArtworkUri(context, song.id, song.path, song.albumId, song.album)
        } else if (finalArtworkUri.isNullOrBlank()) {
            // Preserve existing cached/embedded artwork across non-title tag changes without marking it as manual artwork
            finalArtworkUri = song.artworkUri
                ?: com.example.ui.components.ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
                ?: com.example.util.ArtworkManager.getOrExtractArtworkUri(context, song.id, song.path, song.albumId, song.album)
        }

        val hasManualTextTags = didEditTitle || didEditArtist || didEditAlbum || didEditGenre || didEditYear || didEditTrack

        val updatedSong = song.copy(
            title = trimmedTitle.ifBlank { song.title },
            artist = trimmedArtist.ifBlank { song.artist },
            album = trimmedAlbum.ifBlank { song.album },
            genre = trimmedGenre?.ifBlank { song.genre } ?: song.genre,
            year = if (newYear != null && newYear > 0) newYear else song.year,
            trackNumber = if (newTrackNumber != null && newTrackNumber > 0) newTrackNumber else song.trackNumber,
            artworkUri = finalArtworkUri,
            isManuallyEdited = hasManualTextTags
        )

        com.example.util.ManualTagStore.markManuallyEdited(
            context = context,
            songId = song.id,
            path = song.path,
            title = if (didEditTitle) updatedSong.title else null,
            artist = if (didEditArtist) updatedSong.artist else null,
            album = if (didEditAlbum) updatedSong.album else null,
            genre = if (didEditGenre) updatedSong.genre else null,
            year = if (didEditYear) updatedSong.year else null,
            trackNumber = if (didEditTrack) updatedSong.trackNumber else null,
            artworkUri = if (didEditArtwork) finalArtworkUri else null,
            lyrics = newLyrics,
            titleEdited = didEditTitle,
            artistEdited = didEditArtist,
            albumEdited = didEditAlbum,
            genreEdited = didEditGenre,
            yearEdited = didEditYear,
            trackEdited = didEditTrack,
            artworkEdited = didModifyArtworkInCall,
            lyricsEdited = !newLyrics.isNullOrBlank()
        )

        com.example.util.OnlineArtistImageFetcher.updateSongMetadataCacheKeys(
            context = context,
            songId = song.id,
            newTitle = updatedSong.title,
            newArtist = updatedSong.artist,
            newAlbum = updatedSong.album
        )

        if (!finalArtworkUri.isNullOrBlank()) {
            val decoded = com.example.ui.components.ArtworkResolutionCache.decodeAndCacheThumbnail(
                context = context,
                songId = song.id,
                uriStr = finalArtworkUri,
                path = song.path,
                forceReplace = didModifyArtworkInCall || didModifyTextTagsInCall
            )
            com.example.ui.components.ArtworkResolutionCache.decodeAndCacheFullResBitmap(
                context = context,
                songId = song.id,
                uriStr = finalArtworkUri,
                path = song.path,
                forceReplace = didModifyArtworkInCall || didModifyTextTagsInCall
            )
            com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                songId = song.id,
                newArtworkUri = finalArtworkUri,
                path = song.path,
                preserveThumbnailCache = decoded != null
            )
        } else {
            com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                songId = song.id,
                newArtworkUri = null,
                path = song.path,
                preserveThumbnailCache = false
            )
        }

        val entity = SongEntity.fromDomainModel(updatedSong)
        songDao.updateSong(entity)
        if (!finalArtworkUri.isNullOrBlank()) {
            songDao.updateSongArtwork(song.id, finalArtworkUri)
        }

        val existingLyrics = lyricsDao.getLyricsForSong(song.id)

        if (newLyrics != null) {
            val embeddedOffset = com.example.util.LrcParser.extractOffsetFromLrc(newLyrics)
            val prefs = com.example.data.local.UserPreferencesRepository.getInstance(context)
            if (embeddedOffset != null) {
                prefs.setLyricsSyncOffsetMs(song.id, embeddedOffset)
            }
            val currentOffsetMs = prefs.getLyricsSyncOffsetMs(song.id)

            val (parsedPlain, parsedSynced) = com.example.util.LrcParser.parseLrcContent(newLyrics)

            val finalSynced = if (!parsedSynced.isNullOrBlank()) {
                parsedSynced
            } else if (existingLyrics != null && !existingLyrics.syncedLyricsJson.isNullOrBlank()) {
                val existingFormatted = com.example.util.LrcParser.formatSyncedJsonToLrc(existingLyrics.syncedLyricsJson)
                val isUnchanged = newLyrics.isBlank() ||
                    newLyrics.trim() == existingFormatted?.trim() ||
                    newLyrics.trim() == existingLyrics.plainLyrics?.trim()
                if (isUnchanged) {
                    existingLyrics.syncedLyricsJson
                } else {
                    null
                }
            } else {
                null
            }

            val finalPlain = if (!parsedPlain.isNullOrBlank()) {
                parsedPlain
            } else if (newLyrics.isBlank()) {
                null
            } else {
                existingLyrics?.plainLyrics
            }

            if (newLyrics.isBlank()) {
                lyricsDao.deleteLyrics(song.id)
                com.example.util.LrcParser.deleteAllMatchingLocalLrcFiles(
                    context = context,
                    songId = song.id,
                    songPath = song.path,
                    songTitle = updatedSong.displayTitle
                )
            } else if (finalPlain != null || finalSynced != null) {
                val lyricsEntity = LyricsEntity(
                    songId = song.id,
                    plainLyrics = finalPlain,
                    syncedLyricsJson = finalSynced,
                    isCached = false,
                    source = if (finalSynced == existingLyrics?.syncedLyricsJson) (existingLyrics?.source ?: "Tag Editor") else "Tag Editor",
                    updatedAt = System.currentTimeMillis()
                )
                lyricsDao.insertLyrics(lyricsEntity)
                com.example.util.LrcParser.writeCachedLrcFile(
                    context = context,
                    songId = song.id,
                    plainLyrics = finalPlain,
                    syncedLyricsJson = finalSynced,
                    offsetMs = currentOffsetMs
                )
                com.example.util.LrcParser.writeCompanionLrcForSong(
                    context = context,
                    songPath = song.path,
                    songTitle = updatedSong.displayTitle,
                    plainLyrics = finalPlain,
                    syncedLyricsJson = finalSynced,
                    rawLrcContent = newLyrics,
                    offsetMs = currentOffsetMs
                )
            }
        }

        val prefs = com.example.data.local.UserPreferencesRepository.getInstance(context)
        val storeLocally = try { prefs.getStoreIndexedSongsLocallySync() } catch (_: Exception) { false }

        try {
            com.example.util.AudioTagWriter.invalidateVerifiedSyncForPath(context, song.path)
            com.example.util.AudioTagWriter.writeAudioTags(
                context = context,
                songPath = song.path,
                contentUriString = song.contentUriString,
                songId = song.id,
                newTitle = updatedSong.title,
                newArtist = updatedSong.artist,
                newAlbum = updatedSong.album,
                newArtworkUri = finalArtworkUri,
                newLyrics = newLyrics,
                newGenre = updatedSong.genre,
                newYear = updatedSong.year,
                newTrackNumber = updatedSong.trackNumber
            )
        } catch (_: Exception) {
            // Gracefully handle file tag writing if restricted
        }

        var finalPath = updatedSong.path
        var finalTitle = updatedSong.title
        var finalContentUri = updatedSong.contentUriString

        if (storeLocally) {
            try {
                val syncResult = com.example.util.AudioTagWriter.syncIndexedSongNameLocally(
                    context = context,
                    song = updatedSong,
                    triggerMediaScanner = true
                )
                if (syncResult.newTitle.isNotBlank()) {
                    finalTitle = syncResult.newTitle
                }
                if (syncResult.newPath.isNotBlank()) {
                    finalPath = syncResult.newPath
                }
                if (syncResult.newContentUriString.isNotBlank()) {
                    finalContentUri = syncResult.newContentUriString
                }
            } catch (_: Exception) {}
        } else {
            finalContentUri = try {
                com.example.util.AudioTagWriter.resolvePlayableContentUri(
                    context = context,
                    songId = song.id,
                    filePath = finalPath,
                    fallbackContentUriString = finalContentUri
                )
            } catch (_: Exception) {
                finalContentUri
            }
        }

        if (finalPath != song.path) {
            com.example.util.ManualTagStore.migratePath(context, song.id, song.path, finalPath)
            try {
                val oldLrc = com.example.util.LrcParser.findLocalLrcFile(song.path)
                if (oldLrc != null && oldLrc.exists()) {
                    val newAudioFile = java.io.File(finalPath)
                    val newLrcFile = java.io.File(newAudioFile.parentFile, "${newAudioFile.nameWithoutExtension}.lrc")
                    if (oldLrc.absolutePath != newLrcFile.absolutePath) {
                        val content = oldLrc.readText(Charsets.UTF_8)
                        newLrcFile.writeText(content, Charsets.UTF_8)
                        oldLrc.delete()
                    }
                }
            } catch (_: Exception) {}
            if (!finalArtworkUri.isNullOrBlank()) {
                com.example.ui.components.ArtworkResolutionCache.cacheArtwork(updatedSong.id, finalPath, finalArtworkUri)
                com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                    songId = updatedSong.id,
                    newArtworkUri = finalArtworkUri,
                    path = finalPath,
                    preserveThumbnailCache = true
                )
            }
        }

        val finalUpdatedSong = updatedSong.copy(
            title = finalTitle,
            path = finalPath,
            contentUriString = finalContentUri
        )

        if (finalUpdatedSong.path != updatedSong.path ||
            finalUpdatedSong.title != updatedSong.title ||
            finalUpdatedSong.contentUriString != updatedSong.contentUriString
        ) {
            try { songDao.deleteMissingSongAtPath(finalUpdatedSong.path, finalUpdatedSong.id) } catch (_: Exception) {}
            try { songDao.deleteConflictingSongAtPath(finalUpdatedSong.path, finalUpdatedSong.id) } catch (_: Exception) {}
            songDao.updateSong(SongEntity.fromDomainModel(finalUpdatedSong))
            com.example.data.sync.SongIdentityHelper.invalidate(finalUpdatedSong.id)
        }

        return finalUpdatedSong
    }

    /**
     * Sequentially syncs indexed/cleaned song names (`displayTitle`) to local device storage
     * (embedded tags, MediaStore, and physical filenames) in chronological `dateAdded ASC` order
     * while preserving file modification and MediaStore timestamps so "Recently Added / Modified"
     * order remains identical across both the device and the app.
     */
    suspend fun syncIndexedSongsToLocalStorage(
        context: android.content.Context,
        skipPlayingSongId: Long? = null,
        onSongUpdated: ((Song) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        libraryScanner.isLocalSongSyncActive = true
        try {
            val sequentialEntities = songDao.getValidSongsSequentialAsc()
            val allOrderedSongs = sequentialEntities.map { it.toDomainModel() }
            val totalCount = allOrderedSongs.size

            if (totalCount == 0) {
                _localSongSyncProgress.value = LocalSongSyncProgress(
                    isSyncing = false,
                    processedCount = 0,
                    totalCount = 0,
                    updatedCount = 0,
                    isCompleted = true
                )
                return@withContext
            }

            // Build canonical artist alias index ONCE across the library so normalized/canonical
            // artist names (e.g. "Anirudh Ravichander -Masstamilan" -> "Anirudh Ravichander",
            // "SPB" -> "S.P. Balasubrahmanyam", "AR Rahman" -> "A.R. Rahman") sync alongside titles.
            val artistGrouping = com.example.util.ArtistUtils.groupSongsWithAliases(allOrderedSongs)
            fun resolveSyncArtist(song: Song): String? {
                if (song.isManuallyEdited) return null
                val candidate = com.example.util.ArtistUtils.resolveCanonicalArtistTag(
                    rawArtist = song.artist,
                    aliasMap = artistGrouping.aliasToCanonical,
                    canonicalDisplayMap = artistGrouping.canonicalDisplayByKey
                )
                return candidate.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
            }

            // Fast pre-check: if no song in the library actually needs local syncing, complete immediately
            // without emitting intermediate states or touching SQLite/MediaScanner.
            val anyNeedsSync = allOrderedSongs.any { song ->
                val targetArtist = resolveSyncArtist(song)
                if (skipPlayingSongId != null && song.id == skipPlayingSongId) {
                    val targetTitle = song.displayTitle.trim()
                    val titleChanged = targetTitle.isNotBlank() && !targetTitle.equals("Unknown Title", ignoreCase = true) && song.title != targetTitle
                    val artistChanged = targetArtist != null && song.artist.trim() != targetArtist
                    titleChanged || artistChanged
                } else {
                    com.example.util.AudioTagWriter.needsLocalSongNameSync(
                        song = song,
                        context = context,
                        targetArtistOverride = targetArtist
                    )
                }
            }
            if (!anyNeedsSync) {
                _localSongSyncProgress.value = LocalSongSyncProgress(
                    isSyncing = false,
                    processedCount = totalCount,
                    totalCount = totalCount,
                    updatedCount = 0,
                    isCompleted = true
                )
                return@withContext
            }

            _localSongSyncProgress.value = LocalSongSyncProgress(
                isSyncing = true,
                processedCount = 0,
                totalCount = totalCount,
                updatedCount = 0,
                isCompleted = false
            )

            var updatedCount = 0
            var lastEmitMs = android.os.SystemClock.elapsedRealtime()
            val pendingScanPaths = mutableListOf<String>()
            val pendingDbUpdates = mutableListOf<com.example.data.local.SongLocalSyncUpdate>()

            suspend fun flushPendingDbUpdates() {
                if (pendingDbUpdates.isEmpty()) return
                val snapshot = pendingDbUpdates.toList()
                pendingDbUpdates.clear()
                try {
                    songDao.updateSongsLocalSyncBatch(snapshot)
                } catch (_: Exception) {}
            }

            for ((index, song) in allOrderedSongs.withIndex()) {
                kotlin.coroutines.coroutineContext.ensureActive()

                if (index > 0 && index % 25 == 0) {
                    yield()
                }

                val targetArtist = resolveSyncArtist(song)
                if (skipPlayingSongId != null && song.id == skipPlayingSongId) {
                    // If currently playing, only update title/artist/URI in DB if needed without renaming the active file descriptor
                    val targetTitle = song.displayTitle.trim()
                    val validTargetTitle = targetTitle.takeIf { it.isNotBlank() && !it.equals("Unknown Title", ignoreCase = true) } ?: song.title
                    val titleChanged = validTargetTitle != song.title
                    val artistChanged = targetArtist != null && song.artist.trim() != targetArtist
                    if (titleChanged || artistChanged) {
                        val resolvedArtist = if (artistChanged) targetArtist!! else song.artist
                        val playableUri = com.example.util.AudioTagWriter.resolvePlayableContentUri(
                            context = context,
                            songId = song.id,
                            filePath = song.path,
                            fallbackContentUriString = song.contentUriString
                        )
                        pendingDbUpdates.add(
                            com.example.data.local.SongLocalSyncUpdate(
                                songId = song.id,
                                newTitle = validTargetTitle,
                                newPath = song.path,
                                newContentUriString = playableUri,
                                newArtist = if (artistChanged) resolvedArtist else null
                            )
                        )
                        com.example.data.sync.SongIdentityHelper.invalidate(song.id)
                        onSongUpdated?.invoke(song.copy(title = validTargetTitle, artist = resolvedArtist, contentUriString = playableUri))
                        updatedCount++
                    }
                } else if (com.example.util.AudioTagWriter.needsLocalSongNameSync(song, context, targetArtistOverride = targetArtist)) {
                    val syncResult = com.example.util.AudioTagWriter.syncIndexedSongNameLocally(
                        context = context,
                        song = song,
                        triggerMediaScanner = false,
                        targetArtistOverride = targetArtist
                    )
                    if (syncResult.updated) {
                        val resolvedUri = syncResult.newContentUriString.ifBlank { song.contentUriString }
                        val resolvedArtist = syncResult.newArtist.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) } ?: song.artist
                        pendingDbUpdates.add(
                            com.example.data.local.SongLocalSyncUpdate(
                                songId = song.id,
                                newTitle = syncResult.newTitle,
                                newPath = syncResult.newPath,
                                newContentUriString = resolvedUri,
                                newArtist = resolvedArtist.takeIf { it != song.artist }
                            )
                        )
                        com.example.data.sync.SongIdentityHelper.invalidate(song.id)
                        updatedCount++
                        if (syncResult.newPath != song.path) {
                            com.example.util.ManualTagStore.migratePath(context, song.id, song.path, syncResult.newPath)
                            val artUri = song.artworkUri
                            if (!artUri.isNullOrBlank()) {
                                com.example.ui.components.ArtworkResolutionCache.cacheArtwork(song.id, syncResult.newPath, artUri)
                            }
                            try {
                                val oldLrc = com.example.util.LrcParser.findLocalLrcFile(song.path)
                                if (oldLrc != null && oldLrc.exists()) {
                                    val newAudioFile = java.io.File(syncResult.newPath)
                                    val newLrcFile = java.io.File(newAudioFile.parentFile, "${newAudioFile.nameWithoutExtension}.lrc")
                                    if (oldLrc.absolutePath != newLrcFile.absolutePath) {
                                        val content = oldLrc.readText(Charsets.UTF_8)
                                        newLrcFile.writeText(content, Charsets.UTF_8)
                                        oldLrc.delete()
                                    }
                                }
                            } catch (_: Exception) {}
                            pendingScanPaths.add(song.path)
                        }
                        if (syncResult.newPath.isNotBlank()) {
                            pendingScanPaths.add(syncResult.newPath)
                        }
                        onSongUpdated?.invoke(
                            song.copy(
                                title = syncResult.newTitle,
                                artist = resolvedArtist,
                                path = syncResult.newPath,
                                contentUriString = resolvedUri
                            )
                        )
                    }
                }

                if (pendingDbUpdates.size >= 100) {
                    flushPendingDbUpdates()
                }

                if (pendingScanPaths.size >= 80) {
                    try {
                        android.media.MediaScannerConnection.scanFile(
                            context,
                            pendingScanPaths.distinct().toTypedArray(),
                            null,
                            null
                        )
                    } catch (_: Exception) {}
                    pendingScanPaths.clear()
                }

                val processed = index + 1
                val now = android.os.SystemClock.elapsedRealtime()
                if (processed == totalCount || (now - lastEmitMs) >= 180L) {
                    lastEmitMs = now
                    _localSongSyncProgress.value = LocalSongSyncProgress(
                        isSyncing = processed < totalCount,
                        processedCount = processed,
                        totalCount = totalCount,
                        updatedCount = updatedCount,
                        isCompleted = processed == totalCount
                    )
                }
            }

            flushPendingDbUpdates()

            if (pendingScanPaths.isNotEmpty()) {
                try {
                    android.media.MediaScannerConnection.scanFile(
                        context,
                        pendingScanPaths.distinct().toTypedArray(),
                        null,
                        null
                    )
                } catch (_: Exception) {}
                pendingScanPaths.clear()
            }

            _localSongSyncProgress.value = LocalSongSyncProgress(
                isSyncing = false,
                processedCount = totalCount,
                totalCount = totalCount,
                updatedCount = updatedCount,
                isCompleted = true
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            _localSongSyncProgress.value = _localSongSyncProgress.value.copy(
                isSyncing = false,
                isCompleted = false
            )
            throw e
        } catch (_: Exception) {
            _localSongSyncProgress.value = _localSongSyncProgress.value.copy(
                isSyncing = false,
                isCompleted = true
            )
        } finally {
            libraryScanner.isLocalSongSyncActive = false
        }
    }
}
