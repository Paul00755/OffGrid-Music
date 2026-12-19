package com.example

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistSongCrossRef
import com.example.data.local.PreviousQueueRestoreResult
import com.example.data.local.PreviousQueueSlot
import com.example.data.local.PreviousQueueSnapshot
import com.example.data.local.PreviousQueueTrack
import com.example.data.local.SongEntity
import com.example.data.model.Playlist
import com.example.data.model.Song
import com.example.data.repository.MusicRepository
import com.example.scanner.LibraryScanner
import com.example.scanner.M3uParser
import com.example.scanner.ScanProgress
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.service.SleepTimerManager
import com.example.service.SleepTimerState
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.PreviousQueuesScreen
import com.example.ui.screens.buildPreviousQueueM3uContent
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.ui.viewmodel.MusicViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class PreviousQueuesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var testDir: File
    private var activeDb: AppDatabase? = null
    private var activePm: PlaybackManager? = null
    private var activeScope: CoroutineScope? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testDir = File(context.cacheDir, "prev_queues_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        try { activePm?.release() } catch (_: Exception) {}
        try { activeScope?.cancel() } catch (_: Exception) {}
        try { activeDb?.close() } catch (_: Exception) {}
        testDir.deleteRecursively()
    }

    private fun makeTestSong(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist $id",
        album: String = "Album $id",
        durationMs: Long = 200_000L,
        file: File? = null,
        isFavorite: Boolean = false
    ): Song {
        val actualPath = file?.absolutePath ?: "/storage/emulated/0/Music/track_$id.mp3"
        val actualUri = if (file != null) Uri.fromFile(file).toString() else "content://media/external/audio/media/$id"
        return Song(
            id = id,
            title = title,
            artist = artist,
            album = album,
            genre = "Electronic",
            durationMs = durationMs,
            path = actualPath,
            contentUriString = actualUri,
            isFavorite = isFavorite
        )
    }

    private fun createRepository(db: AppDatabase): MusicRepository {
        val scanner = LibraryScanner(context, db.songDao(), db.folderDao())
        return MusicRepository(
            songDao = db.songDao(),
            folderDao = db.folderDao(),
            playlistDao = db.playlistDao(),
            historyDao = db.historyDao(),
            lyricsDao = db.lyricsDao(),
            recentSearchDao = db.recentSearchDao(),
            smartPlaylistDao = db.smartPlaylistDao(),
            libraryScanner = scanner,
            previousQueueDao = db.previousQueueDao()
        )
    }

    private fun createPlaybackManager(db: AppDatabase): PlaybackManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        activeScope = scope
        val timer = SleepTimerManager(scope) {}
        return PlaybackManager(
            context = context,
            externalScope = scope,
            sleepTimerManager = timer,
            databaseOverride = db
        ).also {
            it.alwaysShuffleMode = false
            it.fadeInMs = 0
            it.fadeOutMs = 0
            activePm = it
        }
    }

    @Test
    fun rollingFourQueueHistoryPersistsAcrossDatabaseReopen() = runBlocking {
        val dbName = "pq_restart_${System.nanoTime()}.db"
        var db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        activeDb = db1

        val songs = (1L..12L).map { makeTestSong(it) }
        db1.songDao().insertSongs(songs.map { SongEntity.fromDomainModel(it) })

        val pm1 = createPlaybackManager(db1)
        val q1 = listOf(songs[0], songs[1])
        val q2 = listOf(songs[2], songs[3])
        val q3 = listOf(songs[4], songs[5])
        val q4 = listOf(songs[6], songs[7])
        val q5 = listOf(songs[8], songs[9])

        // Replace queues sequentially: Q1 -> Q2 -> Q3 -> Q4 -> Q5
        pm1.playQueue(q1, startIndex = 0, sourceContext = "LIBRARY")
        pm1.seekTo(12_000L)
        pm1.playQueue(q2, startIndex = 1, sourceContext = "PLAYLIST")
        pm1.seekTo(22_000L)
        pm1.playQueue(q3, startIndex = 0, sourceContext = "ALBUM")
        pm1.seekTo(33_000L)
        pm1.playQueue(q4, startIndex = 1, sourceContext = "FAVORITES")
        pm1.seekTo(44_000L)
        pm1.playQueue(q5, startIndex = 0, sourceContext = "SEARCH")
        pm1.seekTo(55_000L)

        // Clearing active queue Q5 should also capture Q5 as Queue A and evict Q1
        pm1.stopAndClearQueue()
        pm1.awaitPreviousQueuePersistenceForTest()

        val immediate = pm1.previousQueues.value
        assertEquals(4, immediate.size)
        assertEquals(PreviousQueueSlot.A, immediate[0].slot)
        assertEquals(PreviousQueueSlot.B, immediate[1].slot)
        assertEquals(PreviousQueueSlot.C, immediate[2].slot)
        assertEquals(PreviousQueueSlot.D, immediate[3].slot)

        assertEquals(q5.map { it.id }, immediate[0].allSongs.map { it.id })
        assertEquals(55_000L, immediate[0].lastPositionMs)
        assertEquals(0, immediate[0].lastQueueIndex)

        assertEquals(q4.map { it.id }, immediate[1].allSongs.map { it.id })
        assertEquals(44_000L, immediate[1].lastPositionMs)
        assertEquals(1, immediate[1].lastQueueIndex)

        assertEquals(q3.map { it.id }, immediate[2].allSongs.map { it.id })
        assertEquals(q2.map { it.id }, immediate[3].allSongs.map { it.id })

        // Close PlaybackManager & DB to simulate cold app restart
        pm1.release()
        activePm = null
        activeScope?.cancel()
        activeScope = null
        db1.close()

        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        activeDb = db2
        val repo2 = createRepository(db2)
        val pm2 = createPlaybackManager(db2)
        pm2.awaitPreviousQueuePersistenceForTest()

        val persisted = repo2.getPreviousQueuesOnce()
        assertEquals(4, persisted.size)
        assertEquals(listOf(q5, q4, q3, q2).map { list -> list.map { it.id } }, persisted.map { snap -> snap.allSongs.map { it.id } })
        assertEquals(listOf(55_000L, 44_000L, 33_000L, 22_000L), persisted.map { it.lastPositionMs })
        assertEquals(listOf(0, 1, 0, 1), persisted.map { it.lastQueueIndex })
        assertEquals(persisted.map { it.allSongs.map { s -> s.id } }, pm2.previousQueues.value.map { it.allSongs.map { s -> s.id } })
    }

    @Test
    fun duplicatesAndExactOrderAndLastListenedIndexArePreservedAcrossCaptureAndResume() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        activeDb = db
        val repo = createRepository(db)
        val pm = createPlaybackManager(db)

        val s1 = makeTestSong(101L, "Alpha")
        val s2 = makeTestSong(102L, "Beta")
        val s3 = makeTestSong(103L, "Gamma")
        db.songDao().insertSongs(listOf(s1, s2, s3).map { SongEntity.fromDomainModel(it) })

        // Queue with duplicates: [Alpha, Beta, Alpha, Gamma, Beta]
        val dupQueue = listOf(s1, s2, s1, s3, s2)
        pm.playQueue(dupQueue, startIndex = 2, sourceContext = "PLAYLIST")
        pm.seekTo(67_500L)

        // Replace with another queue to capture dupQueue as Queue A
        pm.playQueue(listOf(s3), startIndex = 0, sourceContext = "LIBRARY")
        pm.awaitPreviousQueuePersistenceForTest()

        val snapshots = repo.getPreviousQueuesOnce()
        assertEquals(1, snapshots.size)
        val snapA = snapshots.first()
        assertEquals(listOf(101L, 102L, 101L, 103L, 102L), snapA.allSongs.map { it.id })
        assertEquals(2, snapA.lastQueueIndex)
        assertEquals(67_500L, snapA.lastPositionMs)

        // Enable alwaysShuffleMode to prove Restore Queue preserves exact order & duplicates anyway
        pm.alwaysShuffleMode = true

        val resumeResult = pm.restorePreviousQueue(snapA, resumeFromLastPosition = true, startPlayback = false)
        assertTrue(resumeResult.success)
        assertEquals(5, resumeResult.restoredQueueSize)
        assertEquals(2, resumeResult.restoredIndex)
        assertEquals(67_500L, resumeResult.restoredPositionMs)

        val state = pm.playbackState.value
        assertEquals(listOf(101L, 102L, 101L, 103L, 102L), state.queue.map { it.id })
        assertEquals(2, state.queueIndex)
        assertEquals(101L, state.currentSong?.id)
        assertEquals(67_500L, state.positionMs)
        assertFalse(state.isShuffleEnabled)
    }

    @Test
    fun resumeVsStartFromBeginningRetainsEntireQueueIncludingEarlierSongs() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        activeDb = db
        val pm = createPlaybackManager(db)

        val songs = (1L..5L).map { makeTestSong(it, durationMs = 240_000L) }
        db.songDao().insertSongs(songs.map { SongEntity.fromDomainModel(it) })

        pm.playQueue(songs, startIndex = 3, sourceContext = "ALBUM")
        pm.seekTo(118_000L)
        pm.stopAndClearQueue()
        pm.awaitPreviousQueuePersistenceForTest()

        val snapA = pm.previousQueues.value.first()
        assertEquals(3, snapA.lastQueueIndex)
        assertEquals(118_000L, snapA.lastPositionMs)

        // 1. Resume: starts at index 3 (Track 4) @ 118s, retains tracks 0,1,2,3,4
        val resumeResult = pm.restorePreviousQueue(snapA, resumeFromLastPosition = true, startPlayback = false)
        assertTrue(resumeResult.success)
        assertEquals(songs.map { it.id }, pm.playbackState.value.queue.map { it.id })
        assertEquals(3, pm.playbackState.value.queueIndex)
        assertEquals(4L, pm.playbackState.value.currentSong?.id)
        assertEquals(118_000L, pm.playbackState.value.positionMs)

        // 2. Start from Beginning: starts at index 0 (Track 1) @ 0ms, retains tracks 0,1,2,3,4
        val beginResult = pm.restorePreviousQueue(snapA, resumeFromLastPosition = false, startPlayback = false)
        assertTrue(beginResult.success)
        assertEquals(songs.map { it.id }, pm.playbackState.value.queue.map { it.id })
        assertEquals(0, pm.playbackState.value.queueIndex)
        assertEquals(1L, pm.playbackState.value.currentSong?.id)
        assertEquals(0L, pm.playbackState.value.positionMs)
    }

    @Test
    fun deletedAndUnavailableFilesAreSkippedGracefullyWithoutCrashing() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        activeDb = db
        val repo = createRepository(db)
        val pm = createPlaybackManager(db)

        val f0 = File(testDir, "track0.mp3").apply { writeText("audio0") }
        val f1 = File(testDir, "track1.mp3").apply { writeText("audio1") }
        val f2 = File(testDir, "track2.mp3").apply { writeText("audio2") }
        val f3 = File(testDir, "track3.mp3").apply { writeText("audio3") }

        val s0 = makeTestSong(10L, "Song Zero", file = f0)
        val s1 = makeTestSong(11L, "Song One", file = f1)
        val s2 = makeTestSong(12L, "Song Two", file = f2)
        val s3 = makeTestSong(13L, "Song Three", file = f3)
        db.songDao().insertSongs(listOf(s0, s1, s2, s3).map { SongEntity.fromDomainModel(it) })

        pm.playQueue(listOf(s0, s1, s2, s3), startIndex = 2, sourceContext = "LIBRARY")
        pm.seekTo(45_000L)
        pm.stopAndClearQueue()
        pm.awaitPreviousQueuePersistenceForTest()

        // Delete f1 from disk AND delete s1 from songs table
        assertTrue(f1.delete())
        db.songDao().deleteSong(s1.id)

        val snapshots = repo.getPreviousQueuesOnce()
        assertEquals(1, snapshots.size)
        val snap = snapshots.first()
        assertEquals(4, snap.totalCount)
        assertEquals(3, snap.availableCount)
        assertEquals(1, snap.unavailableCount)
        assertFalse(snap.tracks[1].isAvailable)

        // Restore with Resume: s1 is skipped, s0 retained at index 0, s2 remapped from 2 -> 1 at 45s
        val restoreResult = pm.restorePreviousQueueFromDb(snap, resumeFromLastPosition = true, startPlayback = false)
        assertTrue(restoreResult.success)
        assertEquals(1, restoreResult.skippedUnavailableCount)
        assertEquals(listOf(10L, 12L, 13L), pm.playbackState.value.queue.map { it.id })
        assertEquals(1, pm.playbackState.value.queueIndex)
        assertEquals(12L, pm.playbackState.value.currentSong?.id)
        assertEquals(45_000L, pm.playbackState.value.positionMs)

        // Now also delete the last-listened track f2 itself from disk
        assertTrue(f2.delete())
        db.songDao().markMissing(s2.path)
        val snapAfterLastDeleted = repo.getPreviousQueuesOnce().first()
        val fallbackResume = pm.restorePreviousQueueFromDb(snapAfterLastDeleted, resumeFromLastPosition = true, startPlayback = false)
        assertTrue(fallbackResume.success)
        assertEquals(2, fallbackResume.skippedUnavailableCount)
        assertEquals(listOf(10L, 13L), pm.playbackState.value.queue.map { it.id })
        // Advances cleanly to next available track s3 (index 1) at 0ms
        assertEquals(1, pm.playbackState.value.queueIndex)
        assertEquals(13L, pm.playbackState.value.currentSong?.id)
        assertEquals(0L, pm.playbackState.value.positionMs)

        // Delete remaining files f0 & f3: must fail gracefully without wiping active queue or crashing
        f0.delete()
        f3.delete()
        db.songDao().deleteSong(s0.id)
        db.songDao().deleteSong(s3.id)
        val failResult = pm.restorePreviousQueueFromDb(snap, resumeFromLastPosition = true, startPlayback = false)
        assertFalse(failResult.success)
        assertEquals(0, failResult.restoredQueueSize)
        assertEquals(4, failResult.skippedUnavailableCount)
        assertEquals(listOf(10L, 13L), pm.playbackState.value.queue.map { it.id })
    }

    @Test
    fun makePlaylistAndM3uExportPreserveOrderAndSkipUnavailable() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        activeDb = db
        val repo = createRepository(db)

        val f1 = File(testDir, "first.mp3").apply { writeText("a") }
        val f2 = File(testDir, "missing.mp3") // does not exist
        val f3 = File(testDir, "third.mp3").apply { writeText("c") }

        val s1 = makeTestSong(201L, "First Song", "Artist A", durationMs = 180_000L, file = f1)
        val s2 = makeTestSong(202L, "Missing Song", "Artist B", durationMs = 190_000L, file = f2)
        val s3 = makeTestSong(203L, "Third Song", "Artist C", durationMs = 210_000L, file = f3)

        db.songDao().insertSongs(listOf(s1, s3).map { SongEntity.fromDomainModel(it) })

        val snapshot = PreviousQueueSnapshot(
            id = 1L,
            slotIndex = 0,
            capturedAtMs = System.currentTimeMillis(),
            sourceContext = "LIBRARY",
            lastQueueIndex = 0,
            lastPositionMs = 15_000L,
            tracks = listOf(
                PreviousQueueTrack(0, s1, isAvailable = true),
                PreviousQueueTrack(1, s2, isAvailable = false),
                PreviousQueueTrack(2, s3, isAvailable = true),
                PreviousQueueTrack(3, s1, isAvailable = true) // duplicate in queue
            )
        )

        // 1. Make Playlist: creates playlist with available songs in order (unique per Room playlist_songs PK)
        val (playlistId, addedCount) = repo.createPlaylistFromPreviousQueue("Evening Mix", snapshot)
        assertTrue(playlistId > 0L)
        assertEquals(2, addedCount)
        val savedPlaylist = db.playlistDao().getPlaylistById(playlistId)
        assertNotNull(savedPlaylist)
        assertEquals("Evening Mix", savedPlaylist?.name)
        val playlistSongs = db.playlistDao().getPlaylistSongsOnce(playlistId)
        assertEquals(listOf(201L, 203L), playlistSongs.map { it.id })

        // 2. Export Queue M3U: preserves exact order & duplicates of available tracks and excludes missing
        val m3u = buildPreviousQueueM3uContent(snapshot, "Queue A")
        assertTrue(m3u.contains("#EXTM3U"))
        assertTrue(m3u.contains("#PLAYLIST:Queue A"))
        assertFalse(m3u.contains("Missing Song"))
        val parsed = M3uParser.parseM3uContent("Queue A", m3u, listOf(s1, s3))
        assertEquals(3, parsed.matchedSongs.size)
        assertEquals(listOf(201L, 203L, 201L), parsed.matchedSongs.map { it.id })
    }

    @Test
    fun roomMigration12To13PreservesExistingDataAndEnablesPreviousQueues() = runBlocking {
        val dbName = "pq_migration_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        File(dbFile.parentFile, "$dbName-wal").delete()
        File(dbFile.parentFile, "$dbName-shm").delete()

        // Create a real v12 SQLite DB with legacy songs and playlists
        val legacyDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        legacyDb.execSQL(
            "CREATE TABLE IF NOT EXISTS `songs` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, " +
                "`album` TEXT NOT NULL, `genre` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `path` TEXT NOT NULL, " +
                "`contentUriString` TEXT NOT NULL, `artworkUri` TEXT, `albumId` INTEGER NOT NULL, `artistId` INTEGER NOT NULL, " +
                "`trackNumber` INTEGER NOT NULL, `year` INTEGER NOT NULL, `dateAdded` INTEGER NOT NULL, `lastPlayed` INTEGER NOT NULL, " +
                "`playCount` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, `bitrate` INTEGER NOT NULL, `format` TEXT NOT NULL, " +
                "`isMissing` INTEGER NOT NULL, `isCorrupted` INTEGER NOT NULL, `isManuallyEdited` INTEGER NOT NULL)"
        )
        legacyDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_songs_path` ON `songs` (`path`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_artist` ON `songs` (`artist`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_album` ON `songs` (`album`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_genre` ON `songs` (`genre`)")
        legacyDb.execSQL(
            "INSERT INTO `songs` (`id`,`title`,`artist`,`album`,`genre`,`durationMs`,`path`,`contentUriString`,`artworkUri`,`albumId`,`artistId`,`trackNumber`,`year`,`dateAdded`,`lastPlayed`,`playCount`,`isFavorite`,`bitrate`,`format`,`isMissing`,`isCorrupted`,`isManuallyEdited`) " +
                "VALUES (77, 'Legacy Track', 'Legacy Artist', 'Legacy Album', 'Rock', 210000, '/storage/legacy.mp3', 'content://legacy/77', NULL, 1, 1, 1, 2020, 1000, 0, 2, 1, 320, 'MP3', 0, 0, 0)"
        )
        legacyDb.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, `artworkUri` TEXT, `cloudId` TEXT NOT NULL DEFAULT '')"
        )
        legacyDb.execSQL("INSERT INTO `playlists` (`id`,`name`,`createdAt`,`isPinned`,`artworkUri`,`cloudId`) VALUES (5, 'Legacy Playlist', 1000, 1, NULL, 'pl_legacy')")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `folders` (`path` TEXT NOT NULL, `name` TEXT NOT NULL, `uriString` TEXT NOT NULL, `isExcluded` INTEGER NOT NULL, `songCount` INTEGER NOT NULL, `lastScanTime` INTEGER NOT NULL, `isAccessible` INTEGER NOT NULL, PRIMARY KEY(`path`))")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `playlist_songs` (`playlistId` INTEGER NOT NULL, `songId` INTEGER NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `songId`))")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `play_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `songId` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `durationPlayedMs` INTEGER NOT NULL, `completed` INTEGER NOT NULL)")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `playback_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `listenedDurationMs` INTEGER NOT NULL, `sourceContext` TEXT NOT NULL, `completionPercentage` REAL NOT NULL, `sessionId` TEXT NOT NULL, `isQualified` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_history_trackId` ON `playback_history` (`trackId`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_history_startedAt` ON `playback_history` (`startedAt`)")
        legacyDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_playback_history_sessionId` ON `playback_history` (`sessionId`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_history_isQualified_startedAt` ON `playback_history` (`isQualified`, `startedAt`)")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `lyrics` (`songId` INTEGER NOT NULL, `plainLyrics` TEXT, `syncedLyricsJson` TEXT, `isCached` INTEGER NOT NULL, `source` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`songId`))")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `recent_searches` (`query` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`query`))")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `smart_playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `genreFilter` TEXT NOT NULL, `minPlayCount` INTEGER NOT NULL, `timeframeDays` INTEGER NOT NULL, `maxTrackLimit` INTEGER NOT NULL, `sortCriteria` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `playlist_play_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_play_events_playlistId` ON `playlist_play_events` (`playlistId`)")
        legacyDb.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_play_events_timestamp` ON `playlist_play_events` (`timestamp`)")
        legacyDb.execSQL("CREATE TABLE IF NOT EXISTS `room_master_table` (`id` INTEGER PRIMARY KEY, `identity_hash` TEXT)")
        legacyDb.execSQL("INSERT OR REPLACE INTO `room_master_table` (`id`, `identity_hash`) VALUES(42, '849000c812092e7ab39e852cbaef982b')")
        legacyDb.version = 12
        legacyDb.close()

        // Test explicit MIGRATION_12_13 via Room builder (bypassing pre-open healer)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()
        activeDb = migratedDb

        val song = migratedDb.songDao().getSongById(77L)
        assertNotNull("Legacy song must survive migration 12 -> 13", song)
        assertEquals("Legacy Track", song?.title)

        val playlist = migratedDb.playlistDao().getPlaylistById(5L)
        assertNotNull("Legacy playlist must survive migration 12 -> 13", playlist)
        assertEquals("Legacy Playlist", playlist?.name)

        // Verify previous_queues works immediately post-migration
        val repo = createRepository(migratedDb)
        val domainSong = song!!.toDomainModel()
        repo.savePreviousQueueSnapshot(listOf(domainSong), lastQueueIndex = 0, lastPositionMs = 99_000L, sourceContext = "LIBRARY")
        val loaded = repo.getPreviousQueuesOnce()
        assertEquals(1, loaded.size)
        assertEquals(77L, loaded.first().allSongs.first().id)
        assertEquals(99_000L, loaded.first().lastPositionMs)
    }

    @Test
    fun previousQueuesScreenRendersQueuesADAndTriggersRestoreMakePlaylistExportAndSongActions() {
        val s1 = makeTestSong(1L, "Dawn Chorus", "Artist One", isFavorite = true)
        val s2 = makeTestSong(2L, "Night Pulse", "Artist Two")
        val s3 = makeTestSong(3L, "Starlight", "Artist Three")

        val snapA = PreviousQueueSnapshot(
            id = 10L,
            slotIndex = 0,
            capturedAtMs = System.currentTimeMillis() - 120_000L,
            sourceContext = "LIBRARY",
            lastQueueIndex = 1,
            lastPositionMs = 75_000L,
            tracks = listOf(
                PreviousQueueTrack(0, s1, isAvailable = true),
                PreviousQueueTrack(1, s2, isAvailable = true),
                PreviousQueueTrack(2, s1, isAvailable = true) // duplicate
            )
        )
        val snapB = PreviousQueueSnapshot(
            id = 11L,
            slotIndex = 1,
            capturedAtMs = System.currentTimeMillis() - 300_000L,
            sourceContext = "PLAYLIST",
            lastQueueIndex = 0,
            lastPositionMs = 20_000L,
            tracks = listOf(
                PreviousQueueTrack(0, s3, isAvailable = true)
            )
        )

        val restoredCalls = mutableListOf<Pair<Long, Boolean>>()
        val createdPlaylists = mutableListOf<Pair<String, Long>>()
        val exportedQueues = mutableListOf<Pair<Long, String>>()
        val playNextSongs = mutableListOf<Long>()
        val addToQueueSongs = mutableListOf<Long>()
        val favoriteToggles = mutableListOf<Long>()
        val editTagSongs = mutableListOf<Long>()
        val addedToPlaylist = mutableListOf<Pair<Long, Long>>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PreviousQueuesScreen(
                    previousQueues = listOf(snapA, snapB),
                    allSongs = listOf(s1, s2, s3),
                    allPlaylists = listOf(Playlist(id = 50L, name = "Favorites Mix", songCount = 2)),
                    playbackState = PlaybackState(),
                    onBackClick = {},
                    onRestoreQueue = { snap, resume -> restoredCalls.add(snap.id to resume) },
                    onMakePlaylist = { name, snap -> createdPlaylists.add(name to snap.id) },
                    onPlayNext = { playNextSongs.add(it.id) },
                    onAddToQueue = { addToQueueSongs.add(it.id) },
                    onFavoriteToggle = { favoriteToggles.add(it.id) },
                    onAddSongToPlaylist = { pId, sId -> addedToPlaylist.add(pId to sId) },
                    onEditTags = { editTagSongs.add(it.id) },
                    onExportQueueOverride = { snap, m3u -> exportedQueues.add(snap.id to m3u) }
                )
            }
        }

        // Queue A..D work as separate filter sheets (choosing B/C/D displays ONLY that queue)
        composeTestRule.onNodeWithTag("previous_queue_card_A").assertIsDisplayed()
        composeTestRule.onNodeWithTag("previous_queue_card_B").assertDoesNotExist()
        composeTestRule.onNodeWithTag("slot_jump_chip_B").performClick()
        composeTestRule.onNodeWithTag("previous_queue_card_B").assertIsDisplayed()
        composeTestRule.onNodeWithTag("previous_queue_card_A").assertDoesNotExist()
        composeTestRule.onNodeWithTag("slot_jump_chip_C").performClick()
        composeTestRule.onNodeWithTag("previous_queue_empty_card_C").assertIsDisplayed()
        composeTestRule.onNodeWithTag("slot_jump_chip_D").performClick()
        composeTestRule.onNodeWithTag("previous_queue_empty_card_D").assertIsDisplayed()
        composeTestRule.onNodeWithTag("slot_jump_chip_A").performClick()
        composeTestRule.onNodeWithTag("previous_queue_card_A").assertIsDisplayed()

        // Duplicate song row inside Queue A renders without LazyColumn key crash
        composeTestRule.onNodeWithTag("previous_queue_track_row_0_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("previous_queue_track_row_1_2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("previous_queue_track_row_2_1").assertIsDisplayed()

        // Restore Queue -> Resume
        composeTestRule.onNodeWithTag("restore_queue_btn_A").performClick()
        composeTestRule.onNodeWithText("Resume").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start from Beginning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("restore_queue_resume_btn").performClick()
        assertEquals(listOf(10L to true), restoredCalls)

        // Restore Queue -> Start from Beginning (switch to Queue B sheet)
        composeTestRule.onNodeWithTag("slot_jump_chip_B").performClick()
        composeTestRule.onNodeWithTag("restore_queue_btn_B").performClick()
        composeTestRule.onNodeWithTag("restore_queue_beginning_btn").performClick()
        assertEquals(listOf(10L to true, 11L to false), restoredCalls)
        // Switch back to Queue A sheet for Make Playlist / Export / Song Actions
        composeTestRule.onNodeWithTag("slot_jump_chip_A").performClick()

        // Make Playlist
        composeTestRule.onNodeWithTag("make_playlist_btn_A").performClick()
        composeTestRule.onNodeWithTag("make_playlist_name_input").performTextReplacement("Saved Queue A")
        composeTestRule.onNodeWithTag("make_playlist_confirm_btn").performClick()
        assertEquals(listOf("Saved Queue A" to 10L), createdPlaylists)

        // Export Queue (M3U)
        composeTestRule.onNodeWithTag("export_queue_btn_A").performClick()
        assertEquals(1, exportedQueues.size)
        assertTrue(exportedQueues.first().second.contains("#EXTM3U"))
        assertTrue(exportedQueues.first().second.contains("Night Pulse"))

        // Song row actions (Play Next + Edit Tags & Artwork)
        composeTestRule.onNodeWithTag("song_more_2").performClick()
        composeTestRule.onNodeWithText("Play Next").performClick()
        assertEquals(listOf(2L), playNextSongs)

        composeTestRule.onNodeWithTag("song_more_2").performClick()
        composeTestRule.onNodeWithText("Edit Tags & Artwork").performClick()
        assertEquals(listOf(2L), editTagSongs)
    }

    @Test
    fun cloudBackupModelsDoNotIncludePreviousQueues() {
        val syncFiles = listOf(
            File("app/src/main/java/com/example/data/sync/BackupModels.kt"),
            File("app/src/main/java/com/example/data/sync/SyncModels.kt"),
            File("app/src/main/java/com/example/data/sync/CloudSyncRepository.kt")
        )
        syncFiles.forEach { f ->
            if (f.exists()) {
                val content = f.readText()
                assertFalse("Cloud sync must not back up previous_queues (${f.name})", content.contains("previous_queues"))
                assertFalse("Cloud sync must not reference PreviousQueueDao (${f.name})", content.contains("previousQueueDao"))
            }
        }
    }

    @Test
    fun homeLayoutsAndSidebarTriggerPreviousQueuesAcrossAllFourLayouts() {
        val layoutState = mutableStateOf("HERO_SPOTLIGHT")
        var openedCount = 0

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    HomeScreen(
                        allSongs = emptyList(),
                        favoriteSongs = emptyList(),
                        recentlyPlayed = emptyList(),
                        recentlyAdded = emptyList(),
                        allPlaylists = emptyList(),
                        playbackState = PlaybackState(),
                        scanProgress = ScanProgress(),
                        sleepTimerState = SleepTimerState(),
                        onSongClick = {},
                        onPlaySongQueue = { _, _ -> },
                        onTogglePlayPause = {},
                        onQuickShuffle = {},
                        onScanClick = {},
                        onFavoriteToggle = {},
                        onOpenNowPlaying = {},
                        getDurationPlayedBetween = { _, _ -> flowOf(0L) },
                        getTrackCountBetween = { _, _ -> flowOf(0) },
                        getUniqueTrackCountBetween = { _, _ -> flowOf(0) },
                        getMostPlayedSongsSince = { _, _ -> flowOf(emptyList()) },
                        getTopArtistsSince = { _, _ -> flowOf(emptyList()) },
                        getTopAlbumsSince = { _, _ -> flowOf(emptyList()) },
                        homeScreenLayout = layoutState.value,
                        homeSections = listOf("quick_actions", "recently_played"),
                        onOpenPreviousQueues = { openedCount++ },
                        previousQueuesCount = 3
                    )
                }
            }
        }

        val layoutToTag = listOf(
            "HERO_SPOTLIGHT" to "home_hero_previous_queues_btn",
            "MINIMAL_FEED" to "home_minimal_previous_queues_btn",
            "STUDIO_DASHBOARD" to "home_studio_previous_queues_btn",
            "BENTO_DYNAMIC" to "home_bento_previous_queues_btn"
        )

        layoutToTag.forEachIndexed { idx, (layoutId, tag) ->
            layoutState.value = layoutId
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()
            assertEquals("Layout $layoutId should invoke onOpenPreviousQueues", idx + 1, openedCount)
        }

        // Open sidebar drawer in Bento layout and verify Previous Queues item works too
        composeTestRule.onNodeWithContentDescription("Open Sidebar Menu").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("btn_sidebar_previous_queues")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(5, openedCount)
    }

    @Test
    fun musicViewModelWiresPreviousQueuesNavigationRestorePlaylistAndM3uExport() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = AppDatabase.getInstance(app)
        val createdSongIds = listOf(8101L, 8102L, 8103L, 8104L)
        var createdPlaylistId = -1L
        val vm = MusicViewModel(app)
        val previousAlwaysShuffle = vm.playbackManager.alwaysShuffleMode
        val previousSmartQueue = vm.playbackManager.smartQueueEnabled

        fun pumpMain(timeoutMs: Long = 3000L, predicate: () -> Boolean): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (predicate()) return true
                Thread.sleep(15L)
            }
            shadowOf(Looper.getMainLooper()).idle()
            return predicate()
        }

        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var collectorJob: kotlinx.coroutines.Job? = null

        try {
            vm.playbackManager.alwaysShuffleMode = false
            vm.playbackManager.smartQueueEnabled = false
            vm.playbackManager.stopAndClearQueue()
            pumpMain(1000L) { vm.playbackManager.playbackState.value.queue.isEmpty() }
            Thread.sleep(80L)
            runBlocking { singletonDb.previousQueueDao().clearAllPreviousQueues() }

            collectorJob = collectorScope.launch { vm.previousQueues.collect { } }

            // Navigation state toggles
            assertFalse(vm.showPreviousQueues.value)
            vm.openPreviousQueues()
            assertTrue(vm.showPreviousQueues.value)
            vm.closePreviousQueues()
            assertFalse(vm.showPreviousQueues.value)

            val f1 = File(testDir, "vm_q1.mp3").apply { writeText("audio1") }
            val f2 = File(testDir, "vm_q2.mp3").apply { writeText("audio2") }
            val f3 = File(testDir, "vm_q3.mp3").apply { writeText("audio3") }
            val f4 = File(testDir, "vm_q4.mp3").apply { writeText("audio4") }
            val s1 = makeTestSong(8101L, title = "VM One", file = f1)
            val s2 = makeTestSong(8102L, title = "VM Two", file = f2)
            val s3 = makeTestSong(8103L, title = "VM Three", file = f3)
            val s4 = makeTestSong(8104L, title = "VM Next", file = f4)
            runBlocking {
                singletonDb.songDao().insertSongs(listOf(s1, s2, s3, s4).map { SongEntity.fromDomainModel(it) })
            }

            // Play queue with duplicate s1 at index 2, then replace -> captures Queue A
            val activeQueue = listOf(s1, s2, s3, s1)
            vm.playQueueAtIndex(activeQueue, startIndex = 2, sourceContext = "TEST_VM")
            vm.playQueueAtIndex(listOf(s4), startIndex = 0, sourceContext = "TEST_VM_NEXT")

            val loaded = pumpMain(4000L) {
                vm.previousQueues.value.firstOrNull()?.tracks?.size == 4
            }
            assertTrue("Expected MusicViewModel.previousQueues to observe Queue A from Room", loaded)
            val snapshotA = vm.previousQueues.value.first()
            assertEquals(PreviousQueueSlot.A, snapshotA.slot)
            assertEquals(2, snapshotA.lastQueueIndex)
            assertEquals(listOf(8101L, 8102L, 8103L, 8101L), snapshotA.tracks.map { it.song.id })

            // Restore (Resume) via ViewModel keeps full queue with duplicates and index 2
            var restoreResult: PreviousQueueRestoreResult? = null
            vm.restorePreviousQueue(snapshotA, resumeFromLastPosition = true, startPlayback = false) {
                restoreResult = it
            }
            assertTrue("Expected ViewModel restorePreviousQueue callback", pumpMain(3000L) { restoreResult != null })
            assertTrue(restoreResult!!.success)
            assertEquals(4, restoreResult!!.restoredQueueSize)
            assertEquals(2, restoreResult!!.restoredIndex)
            assertEquals(
                listOf(8101L, 8102L, 8103L, 8101L),
                vm.playbackManager.playbackState.value.queue.map { it.id }
            )

            // Make playlist via ViewModel (unique per Room playlist_songs PK)
            var playlistCallback: Pair<Long, Int>? = null
            vm.makePlaylistFromPreviousQueue("VM Queue Mix", snapshotA) { pId, count ->
                playlistCallback = pId to count
            }
            assertTrue("Expected makePlaylistFromPreviousQueue callback", pumpMain(3000L) { playlistCallback != null })
            createdPlaylistId = playlistCallback!!.first
            assertTrue(createdPlaylistId > 0L)
            assertEquals(3, playlistCallback!!.second)
            val playlistSongs = runBlocking { singletonDb.playlistDao().getPlaylistSongsOnce(createdPlaylistId) }
            assertEquals(listOf(8101L, 8102L, 8103L), playlistSongs.map { it.id })

            // Export M3U via ViewModel preserves exact tracks & duplicates
            var exportOk = false
            var exportBody = ""
            val returnedM3u = vm.exportPreviousQueueToM3u(snapshotA, playlistName = "VM Queue Mix") { ok, body ->
                exportOk = ok
                exportBody = body
            }
            assertTrue(exportOk)
            assertEquals(returnedM3u, exportBody)
            assertTrue(returnedM3u.contains("#EXTM3U"))
            assertTrue(returnedM3u.contains("#PLAYLIST:VM Queue Mix"))
            val parsed = M3uParser.parseM3uContent("VM Queue Mix", returnedM3u, listOf(s1, s2, s3, s4))
            assertEquals(
                listOf(8101L, 8102L, 8103L, 8101L),
                parsed.matchedSongs.map { it.id }
            )
        } finally {
            collectorJob?.cancel()
            collectorScope.cancel()
            vm.playbackManager.alwaysShuffleMode = previousAlwaysShuffle
            vm.playbackManager.smartQueueEnabled = previousSmartQueue
            vm.playbackManager.stopAndClearQueue()
            Thread.sleep(100L)
            runBlocking {
                singletonDb.previousQueueDao().clearAllPreviousQueues()
                if (createdPlaylistId > 0L) {
                    singletonDb.playlistDao().deletePlaylist(createdPlaylistId)
                }
                singletonDb.songDao().deleteSongsByIds(createdSongIds)
            }
        }
    }
}
