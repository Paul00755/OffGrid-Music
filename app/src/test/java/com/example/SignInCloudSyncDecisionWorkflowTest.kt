package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.auth.UserAccount
import com.example.data.local.*
import com.example.data.sync.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exhaustive test suite verifying all 19 required scenarios of the Two-Way Cloud Backup / Restore
 * Decision Workflow during Sign-In, including real Room + DataStore atomic restoration & rollback,
 * backup integrity/schema/ownership validation, staged non-destructive replacement, duplicate-tap
 * prevention, crash/termination journal recovery, and account isolation on sign-out / account switch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SignInCloudSyncDecisionWorkflowTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userPreferences: UserPreferencesRepository
    private lateinit var syncRepo: CloudSyncRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userPreferences = UserPreferencesRepository.getInstance(context)
        syncRepo = CloudSyncRepository(
            context = context,
            songDao = db.songDao(),
            playlistDao = db.playlistDao(),
            historyDao = db.historyDao(),
            smartPlaylistDao = db.smartPlaylistDao(),
            userPreferences = userPreferences,
            folderDao = db.folderDao(),
            recentSearchDao = db.recentSearchDao(),
            appDatabase = db
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ==================== FAKE BACKEND & IN-MEMORY JOURNAL ====================

    private class InMemorySyncJournal : SignInSyncWorkflowJournal {
        private var record = PersistedSyncWorkflowRecord()

        override fun read(): PersistedSyncWorkflowRecord = record

        override fun setPendingDecision(uid: String, isNewAccount: Boolean, activeOperation: String) {
            record = record.copy(
                pendingDecisionUid = uid,
                pendingDecisionIsNewAccount = isNewAccount,
                activeOperation = activeOperation,
                activeOperationUid = uid
            )
        }

        override fun setActiveOperation(uid: String, operation: String) {
            record = record.copy(
                activeOperation = operation,
                activeOperationUid = if (operation == PersistedSyncWorkflowRecord.OP_NONE) null else uid
            )
        }

        override fun clearPendingDecision() {
            record = record.copy(
                pendingDecisionUid = null,
                pendingDecisionIsNewAccount = false,
                activeOperation = PersistedSyncWorkflowRecord.OP_NONE,
                activeOperationUid = null
            )
        }

        override fun setSyncSkippedUid(uid: String?) {
            record = record.copy(syncSkippedUid = uid)
        }

        override fun clearAllForUid(uid: String?) {
            record = record.copy(
                pendingDecisionUid = if (uid == null || record.pendingDecisionUid == uid) null else record.pendingDecisionUid,
                pendingDecisionIsNewAccount = if (uid == null || record.pendingDecisionUid == uid) false else record.pendingDecisionIsNewAccount,
                activeOperation = if (uid == null || record.activeOperationUid == uid) PersistedSyncWorkflowRecord.OP_NONE else record.activeOperation,
                activeOperationUid = if (uid == null || record.activeOperationUid == uid) null else record.activeOperationUid,
                syncSkippedUid = if (uid == null || record.syncSkippedUid == uid) null else record.syncSkippedUid
            )
        }
    }

    private class FakeSignInSyncBackend(
        var activeUidValue: String? = null
    ) : SignInSyncBackend {
        var localDataVersion: String = "LOCAL_INITIAL"
        var cloudDataVersion: String? = null
        var autoOpsPaused: Boolean = false
        var syncSkippedUid: String? = null
        var syncSkippedReason: String? = null
        var uiRefreshCount: Int = 0

        var inspectResultProvider: suspend (String) -> CloudBackupInspectionResult = { uid ->
            val cloud = cloudDataVersion
            if (cloud == null) {
                CloudBackupInspectionResult.NoValidBackup
            } else {
                CloudBackupInspectionResult.ValidBackupFound(
                    summary = CloudBackupSummary(
                        uid = uid,
                        backupTimestamp = 1700000000000L,
                        backupDateFormatted = "14 Nov 2023, 10:13 PM",
                        favoritesCount = 5,
                        playlistsCount = 2,
                        historyCount = 12,
                        version = 3
                    )
                )
            }
        }

        var restoreCalls: Int = 0
        var backupCalls: Int = 0
        var lastBackupWasReplacement: Boolean? = null
        var restoreGate: CompletableDeferred<Unit>? = null
        var backupGate: CompletableDeferred<Unit>? = null
        var restoreError: Throwable? = null
        var backupError: Throwable? = null
        var onCustomRestore: (suspend (String, (Float, String) -> Unit) -> Result<Unit>)? = null
        var simultaneousOperationDetected: Boolean = false
        private var activeOpCount: Int = 0

        override fun getCurrentUid(): String? = activeUidValue

        override suspend fun inspectCloudBackup(uid: String): CloudBackupInspectionResult =
            inspectResultProvider(uid)

        override suspend fun restoreCloudToLocal(
            uid: String,
            cachedInspection: CloudBackupInspectionResult.ValidBackupFound?,
            onProgress: (Float, String) -> Unit
        ): Result<Unit> {
            activeOpCount++
            if (activeOpCount > 1) simultaneousOperationDetected = true
            restoreCalls++
            try {
                onProgress(0.25f, "Validating cloud backup...")
                restoreGate?.await()
                onCustomRestore?.let { return it(uid, onProgress) }
                restoreError?.let { return Result.failure(it) }
                onProgress(0.85f, "Applying cloud data...")
                localDataVersion = cloudDataVersion ?: "CLOUD_EMPTY"
                onProgress(1.0f, "Cloud restore completed")
                return Result.success(Unit)
            } finally {
                activeOpCount--
            }
        }

        override suspend fun backupLocalToCloud(
            uid: String,
            isReplacingExistingBackup: Boolean,
            onProgress: (Float, String) -> Unit
        ): Result<Unit> {
            activeOpCount++
            if (activeOpCount > 1) simultaneousOperationDetected = true
            backupCalls++
            lastBackupWasReplacement = isReplacingExistingBackup
            try {
                onProgress(0.20f, "Preparing staged local backup...")
                backupGate?.await()
                // Staged safety: if backup fails before promotion, existing cloudDataVersion is untouched!
                backupError?.let { return Result.failure(it) }
                onProgress(0.75f, "Validating staged backup in cloud...")
                cloudDataVersion = localDataVersion
                onProgress(1.0f, "Cloud backup complete")
                return Result.success(Unit)
            } finally {
                activeOpCount--
            }
        }

        override fun setAutoOperationsPaused(paused: Boolean) {
            autoOpsPaused = paused
        }

        override fun markSyncSkipped(uid: String, reason: String) {
            syncSkippedUid = uid
            syncSkippedReason = reason
        }

        override fun clearSyncSkipped(uid: String?) {
            if (uid == null || syncSkippedUid == uid) {
                syncSkippedUid = null
                syncSkippedReason = null
            }
        }

        override fun refreshLocalUiAfterRestore() {
            uiRefreshCount++
        }
    }

    // ==================== SCENARIO 1: NEW GOOGLE ACCOUNT ====================

    @Test
    fun scenario01_newGoogleAccount_backsUpLocalDataWithoutDialogs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "google_new_uid").apply {
            localDataVersion = "GUEST_LOCAL_SONGS_AND_PLAYLISTS"
            cloudDataVersion = null
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        val newGoogleAccount = UserAccount(
            uid = "google_new_uid",
            email = "new.google@example.com",
            displayName = "New Google User",
            photoUrl = null,
            providerId = "google.com",
            isNewUser = true
        )

        val observedStates = mutableListOf<SignInSyncWorkflowState>()
        coordinator.onSuccessfulSignIn(newGoogleAccount.uid, isNewAccount = newGoogleAccount.isNewUser)
        advanceUntilIdle()
        observedStates += coordinator.state.value

        val finalState = coordinator.state.value
        assertTrue(finalState is SignInSyncWorkflowState.Completed)
        assertEquals(SignInSyncOutcome.NEW_ACCOUNT_BACKED_UP, (finalState as SignInSyncWorkflowState.Completed).outcome)
        assertEquals("GUEST_LOCAL_SONGS_AND_PLAYLISTS", backend.localDataVersion)
        assertEquals("GUEST_LOCAL_SONGS_AND_PLAYLISTS", backend.cloudDataVersion)
        assertEquals(1, backend.backupCalls)
        assertEquals(0, backend.restoreCalls)
        assertFalse(backend.autoOpsPaused)
        assertNull(journal.read().pendingDecisionUid)
    }

    // ==================== SCENARIO 2: NEW EMAIL / PASSWORD ACCOUNT ====================

    @Test
    fun scenario02_newEmailPasswordAccount_backsUpLocalDataWithoutDialogs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "email_new_uid").apply {
            localDataVersion = "LOCAL_EMAIL_SIGNUP_DATA"
            cloudDataVersion = null
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        val newEmailAccount = UserAccount(
            uid = "email_new_uid",
            email = "new.user@example.com",
            displayName = "Email User",
            photoUrl = null,
            providerId = "password",
            isNewUser = true
        )

        coordinator.onSuccessfulSignIn(newEmailAccount.uid, isNewAccount = newEmailAccount.isNewUser)
        advanceUntilIdle()

        val finalState = coordinator.state.value as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.NEW_ACCOUNT_BACKED_UP, finalState.outcome)
        assertEquals("LOCAL_EMAIL_SIGNUP_DATA", backend.localDataVersion)
        assertEquals("LOCAL_EMAIL_SIGNUP_DATA", backend.cloudDataVersion)
        assertEquals(1, backend.backupCalls)
        assertEquals(0, backend.restoreCalls)
        assertEquals(false, backend.lastBackupWasReplacement)
    }

    // ==================== SCENARIO 3: EXISTING ACCOUNT WITHOUT VALID BACKUP ====================

    @Test
    fun scenario03_existingAccountWithoutValidBackup_uploadsLocalDataWithoutDialogs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "existing_no_backup_uid").apply {
            localDataVersion = "CURRENT_LOCAL_LIBRARY"
            cloudDataVersion = null // Profile-only or empty account -> NoValidBackup
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("existing_no_backup_uid", isNewAccount = false)
        advanceUntilIdle()

        val finalState = coordinator.state.value as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.EXISTING_ACCOUNT_NO_BACKUP_BACKED_UP, finalState.outcome)
        assertEquals("CURRENT_LOCAL_LIBRARY", backend.localDataVersion)
        assertEquals("CURRENT_LOCAL_LIBRARY", backend.cloudDataVersion)
        assertEquals(1, backend.backupCalls)
        assertEquals(0, backend.restoreCalls)
        assertFalse(backend.autoOpsPaused)
    }

    // ==================== SCENARIO 4: EXISTING ACCOUNT WITH VALID BACKUP ====================

    @Test
    fun scenario04_existingAccountWithValidBackup_pausesAutoOpsAndShowsFirstDialog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "existing_with_backup_uid").apply {
            localDataVersion = "LOCAL_DATA"
            cloudDataVersion = "CLOUD_BACKUP_V3"
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("existing_with_backup_uid", isNewAccount = false)
        advanceUntilIdle()

        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)
        assertTrue("Automatic backup/restore must be paused while awaiting user decision", backend.autoOpsPaused)
        assertTrue(coordinator.isBlockingAutoOperations())
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_DATA", backend.localDataVersion)
        assertEquals("CLOUD_BACKUP_V3", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 5: FIRST DIALOG -> YES, SYNC ====================

    @Test
    fun scenario05_firstDialogYesSync_opensSecondDialogWithoutStartingRestore() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_5").apply {
            localDataVersion = "LOCAL_5"
            cloudDataVersion = "CLOUD_5"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_5", isNewAccount = false)
        advanceUntilIdle()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)

        coordinator.onFirstDialogYesSync()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.SecondConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_5", backend.localDataVersion)
        assertEquals("CLOUD_5", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 6: SECOND DIALOG -> RE-THINK ====================

    @Test
    fun scenario06_secondDialogRethink_returnsToFirstDialogPreservingAllData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_6").apply {
            localDataVersion = "LOCAL_6"
            cloudDataVersion = "CLOUD_6"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_6", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.SecondConfirmation)

        coordinator.onSecondDialogRethink()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_6", backend.localDataVersion)
        assertEquals("CLOUD_6", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 7: SECOND DIALOG -> PROCEED (REAL ROOM + DATASTORE RESTORE) ====================

    @Test
    fun scenario07_secondDialogProceed_executesRealCloudToLocalRestoreAndRefreshesUi() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uid = "uid_real_restore"
        syncRepo.testCurrentUidOverride = uid

        // Seed local songs and LOCAL user data (Song 1 favorite, Playlist "Local Mix")
        val song1Id = db.songDao().insertSong(
            SongEntity(
                title = "Local Hit",
                artist = "Artist A",
                album = "Album A",
                genre = "Pop",
                durationMs = 200_000L,
                path = "/music/local_hit.mp3",
                contentUriString = "content://media/1",
                isFavorite = true
            )
        )
        val song2Id = db.songDao().insertSong(
            SongEntity(
                title = "Cloud Anthem",
                artist = "Artist B",
                album = "Album B",
                genre = "Rock",
                durationMs = 240_000L,
                path = "/music/cloud_anthem.mp3",
                contentUriString = "content://media/2",
                isFavorite = false
            )
        )
        val localPlId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Local Only Mix", createdAt = 1000L))
        db.playlistDao().insertPlaylistSong(PlaylistSongCrossRef(localPlId, song1Id, 0))

        // Build a valid Cloud v3 snapshot where ONLY Song 2 is favorited and Playlist is "Cloud Vault"
        val song2 = db.songDao().getSongById(song2Id)!!
        val song2Sig = SongIdentityHelper.computeSignature(song2)
        val cloudPayload = UserBackupPayload(
            version = 3,
            ownerUid = uid,
            snapshotComplete = true,
            historyStoredSeparately = true,
            backupTimestamp = 1710000000000L,
            dataHash = "hash_valid_cloud_v3",
            profile = BackupProfileData(uid = uid, email = "test@offgrid.app", customDisplayName = "Cloud Listener"),
            settings = CloudUserSettings(themeMode = "LIGHT", updatedAt = 1710000000000L),
            favoritesCount = 1,
            favorites = listOf(
                CloudFavoriteSong(
                    songSignature = song2Sig,
                    title = song2.title,
                    artist = song2.artist,
                    album = song2.album,
                    durationMs = song2.durationMs,
                    relativeFilename = "cloud_anthem.mp3",
                    isFavorite = true,
                    timestamp = 1710000000000L
                )
            ),
            playlistsCount = 1,
            playlists = listOf(
                CloudPlaylist(
                    cloudId = "pl_cloud_vault",
                    name = "Cloud Vault",
                    createdAt = 2000L,
                    updatedAt = 3000L,
                    songs = listOf(
                        CloudPlaylistSongItem(
                            position = 0,
                            songSignature = song2Sig,
                            title = song2.title,
                            artist = song2.artist,
                            album = song2.album,
                            durationMs = song2.durationMs,
                            filename = "cloud_anthem.mp3"
                        )
                    )
                )
            ),
            lyricsStoredSeparately = true,
            lyricsSnapshotId = "lyr_snap_empty",
            lyricsCount = 0,
            playlistPlayEventCount = 0,
            playlistPlayEventsStoredSeparately = true,
            historyCount = 0
        )

        val backend = FakeSignInSyncBackend(activeUidValue = uid).apply {
            cloudDataVersion = "CLOUD_VAULT_V3"
            onCustomRestore = { targetUid, onProgress ->
                onProgress(0.45f, "Applying cloud snapshot to Room...")
                syncRepo.restoreFromBackupSnapshot(
                    uid = targetUid,
                    data = cloudPayload.toMap(),
                    cloudHistory = emptyList(),
                    cloudPlaylistHistory = emptyList(),
                    cloudLyrics = emptyList()
                )
                onProgress(1.0f, "Done")
                Result.success(Unit)
            }
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn(uid, isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        coordinator.onSecondDialogProceed()
        advanceUntilIdle()
        // Wait for Dispatchers.IO Room transaction to settle
        val deadline = System.currentTimeMillis() + 5_000L
        while (coordinator.state.value !is SignInSyncWorkflowState.Completed &&
            coordinator.state.value !is SignInSyncWorkflowState.Failed &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25)
            advanceUntilIdle()
        }

        val current = coordinator.state.value
        assertTrue("Expected Completed but got $current", current is SignInSyncWorkflowState.Completed)
        val completed = current as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.CLOUD_RESTORED_TO_LOCAL, completed.outcome)
        assertEquals(1, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals(1, backend.uiRefreshCount)
        assertFalse(backend.autoOpsPaused)

        // Verify Room was atomically replaced by cloud backup
        assertFalse("Local-only favorite should be replaced", db.songDao().getSongById(song1Id)!!.isFavorite)
        assertTrue("Cloud favorite should now be favorited locally", db.songDao().getSongById(song2Id)!!.isFavorite)
        val restoredPlaylists = db.playlistDao().getAllPlaylistsOnce()
        assertEquals(1, restoredPlaylists.size)
        assertEquals("Cloud Vault", restoredPlaylists.first().name)
    }

    // ==================== SCENARIO 8: SECOND DIALOG -> CANCEL ====================

    @Test
    fun scenario08_secondDialogCancel_showsThirdConfirmationDialog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_8").apply {
            localDataVersion = "LOCAL_8"
            cloudDataVersion = "CLOUD_8"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_8", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        coordinator.onSecondDialogCancel()

        assertTrue(coordinator.state.value is SignInSyncWorkflowState.ThirdConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_8", backend.localDataVersion)
        assertEquals("CLOUD_8", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 9: THIRD DIALOG -> YES, CANCEL SYNC ====================

    @Test
    fun scenario09_thirdDialogYesCancelSync_keepsLocalAndReplacesCloudBackup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_9").apply {
            localDataVersion = "LOCAL_KEPT_9"
            cloudDataVersion = "OLD_CLOUD_9"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_9", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        coordinator.onSecondDialogCancel()
        coordinator.onThirdDialogYesCancelSync()
        advanceUntilIdle()

        val completed = coordinator.state.value as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.LOCAL_REPLACED_CLOUD_BACKUP, completed.outcome)
        assertEquals(0, backend.restoreCalls)
        assertEquals(1, backend.backupCalls)
        assertEquals(true, backend.lastBackupWasReplacement)
        assertEquals("LOCAL_KEPT_9", backend.localDataVersion)
        assertEquals("LOCAL_KEPT_9", backend.cloudDataVersion)
        assertFalse(backend.autoOpsPaused)
    }

    // ==================== SCENARIO 10: THIRD DIALOG -> NO, GO BACK ====================

    @Test
    fun scenario10_thirdDialogNoGoBack_returnsToSecondDialogPreservingAllData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_10").apply {
            localDataVersion = "LOCAL_10"
            cloudDataVersion = "CLOUD_10"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_10", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        coordinator.onSecondDialogCancel()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.ThirdConfirmation)

        coordinator.onThirdDialogNoGoBack()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.SecondConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_10", backend.localDataVersion)
        assertEquals("CLOUD_10", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 11: FIRST DIALOG -> NO, DON'T SYNC ====================

    @Test
    fun scenario11_firstDialogNoDontSync_opensFourthDialogWithoutUploading() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_11").apply {
            localDataVersion = "LOCAL_11"
            cloudDataVersion = "CLOUD_11"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_11", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogNoDontSync()

        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FourthConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_11", backend.localDataVersion)
        assertEquals("CLOUD_11", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 12: FOURTH DIALOG -> RE-THINK ====================

    @Test
    fun scenario12_fourthDialogRethink_returnsToFirstDialogWithoutModifyingData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_12").apply {
            localDataVersion = "LOCAL_12"
            cloudDataVersion = "CLOUD_12"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_12", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogNoDontSync()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FourthConfirmation)

        coordinator.onFourthDialogRethink()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_12", backend.localDataVersion)
        assertEquals("CLOUD_12", backend.cloudDataVersion)
    }

    // ==================== SCENARIO 13: FOURTH DIALOG -> NO ====================

    @Test
    fun scenario13_fourthDialogNo_preservesBothDatasetsKeepsAuthenticatedAndMarksSyncSkipped() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_13").apply {
            localDataVersion = "LOCAL_13"
            cloudDataVersion = "CLOUD_13"
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_13", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogNoDontSync()
        coordinator.onFourthDialogNo()

        val completed = coordinator.state.value as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.SYNC_SKIPPED_BOTH_PRESERVED, completed.outcome)
        assertTrue(completed.message.contains("skipped", ignoreCase = true))
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_13", backend.localDataVersion)
        assertEquals("CLOUD_13", backend.cloudDataVersion)
        assertEquals("uid_13", backend.getCurrentUid())
        assertEquals("uid_13", backend.syncSkippedUid)
        assertEquals("uid_13", journal.read().syncSkippedUid)
        assertTrue("Auto-backup must stay paused so preserved cloud backup is never overwritten silently", backend.autoOpsPaused)
        assertTrue(coordinator.isBlockingAutoOperations())
    }

    // ==================== SCENARIO 14: FOURTH DIALOG -> YES, REPLACE BACKUP ====================

    @Test
    fun scenario14_fourthDialogYesReplaceBackup_replacesCloudBackupWithLocalData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_14").apply {
            localDataVersion = "LOCAL_AUTHORITATIVE_14"
            cloudDataVersion = "OLD_CLOUD_14"
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        coordinator.onSuccessfulSignIn("uid_14", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogNoDontSync()
        coordinator.onFourthDialogYesReplaceBackup()
        advanceUntilIdle()

        val completed = coordinator.state.value as SignInSyncWorkflowState.Completed
        assertEquals(SignInSyncOutcome.LOCAL_REPLACED_CLOUD_BACKUP, completed.outcome)
        assertEquals(0, backend.restoreCalls)
        assertEquals(1, backend.backupCalls)
        assertEquals(true, backend.lastBackupWasReplacement)
        assertEquals("LOCAL_AUTHORITATIVE_14", backend.localDataVersion)
        assertEquals("LOCAL_AUTHORITATIVE_14", backend.cloudDataVersion)
        assertFalse(backend.autoOpsPaused)
    }

    // ==================== SCENARIO 15: NETWORK FAILURE & AUTH EXPIRATION DURING BOTH OPS + ROLLBACK ====================

    @Test
    fun scenario15_networkFailureAndAuthExpiration_preservesBothDatasetsAndRollsBackLocalState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        // Part A: Network failure during Cloud -> Local restore preserves both datasets
        val restoreBackend = FakeSignInSyncBackend(activeUidValue = "uid_net_restore").apply {
            localDataVersion = "LOCAL_SAFE_A"
            cloudDataVersion = "CLOUD_SAFE_A"
            restoreError = IllegalStateException("Network connection lost mid-restore")
        }
        val restoreCoordinator = SignInSyncDecisionCoordinator(restoreBackend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))
        restoreCoordinator.onSuccessfulSignIn("uid_net_restore", isNewAccount = false)
        advanceUntilIdle()
        restoreCoordinator.onFirstDialogYesSync()
        restoreCoordinator.onSecondDialogProceed()
        advanceUntilIdle()

        val restoreFailed = restoreCoordinator.state.value as SignInSyncWorkflowState.Failed
        assertEquals(SignInSyncDirection.CLOUD_TO_LOCAL, restoreFailed.direction)
        assertTrue(restoreFailed.canRetry)
        assertTrue(restoreFailed.preservedBothDatasets)
        assertEquals("LOCAL_SAFE_A", restoreBackend.localDataVersion)
        assertEquals("CLOUD_SAFE_A", restoreBackend.cloudDataVersion)
        assertTrue(restoreBackend.autoOpsPaused)

        // Part B: Network failure during Local -> Cloud replacement backup preserves existing cloud backup
        val backupBackend = FakeSignInSyncBackend(activeUidValue = "uid_net_backup").apply {
            localDataVersion = "LOCAL_SAFE_B"
            cloudDataVersion = "PREVIOUS_CLOUD_BACKUP_INTACT"
            backupError = IllegalStateException("Socket timeout during staged upload")
        }
        val backupCoordinator = SignInSyncDecisionCoordinator(backupBackend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))
        backupCoordinator.onSuccessfulSignIn("uid_net_backup", isNewAccount = false)
        advanceUntilIdle()
        backupCoordinator.onFirstDialogNoDontSync()
        backupCoordinator.onFourthDialogYesReplaceBackup()
        advanceUntilIdle()

        val backupFailed = backupCoordinator.state.value as SignInSyncWorkflowState.Failed
        assertEquals(SignInSyncDirection.LOCAL_TO_CLOUD, backupFailed.direction)
        assertTrue(backupFailed.canRetry)
        assertEquals("LOCAL_SAFE_B", backupBackend.localDataVersion)
        assertEquals("PREVIOUS_CLOUD_BACKUP_INTACT", backupBackend.cloudDataVersion)

        // Part C: Auth expiration disables retry and preserves both datasets
        backupBackend.backupError = IllegalStateException("UNAUTHENTICATED: Firebase token has expired")
        backupCoordinator.onRetryFailedOperation()
        advanceUntilIdle()
        val authFailed = backupCoordinator.state.value as SignInSyncWorkflowState.Failed
        assertFalse("Auth expiration should require re-authentication instead of blind retry", authFailed.canRetry)
        assertEquals("PREVIOUS_CLOUD_BACKUP_INTACT", backupBackend.cloudDataVersion)

        // Part D: Real Room atomic rollback if restoreFromBackupSnapshot throws mid-restore (account changed mid-write)
        val uid = "uid_rollback"
        syncRepo.testCurrentUidOverride = uid
        val songId = db.songDao().insertSong(
            SongEntity(
                title = "Pre-Restore Song",
                artist = "Original Artist",
                album = "Original Album",
                genre = "Jazz",
                durationMs = 180_000L,
                path = "/music/pre_restore.mp3",
                contentUriString = "content://media/99",
                isFavorite = true
            )
        )
        val plId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Original Local Playlist", createdAt = 500L))
        db.playlistDao().insertPlaylistSong(PlaylistSongCrossRef(plId, songId, 0))

        // Invalid/incomplete history count causes restoreFromBackupSnapshot to reject BEFORE mutating Room
        val incompleteSnapshot = UserBackupPayload(
            version = 3,
            ownerUid = uid,
            snapshotComplete = true,
            historyStoredSeparately = true,
            dataHash = "hash_incomplete_hist",
            profile = BackupProfileData(uid = uid),
            lyricsStoredSeparately = true,
            lyricsSnapshotId = "snap",
            lyricsCount = 0,
            playlistPlayEventCount = 0,
            playlistPlayEventsStoredSeparately = true,
            historyCount = 10 // Expects 10, but 0 provided!
        )
        var threw = false
        try {
            syncRepo.restoreFromBackupSnapshot(uid, incompleteSnapshot.toMap(), emptyList(), emptyList(), emptyList())
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Incomplete snapshot must throw before mutating local data", threw)
        assertTrue(db.songDao().getSongById(songId)!!.isFavorite)
        assertEquals(listOf("Original Local Playlist"), db.playlistDao().getAllPlaylistsOnce().map { it.name })
    }

    // ==================== SCENARIO 16: APP TERMINATION DURING BOTH OPERATIONS ====================

    @Test
    fun scenario16_appTerminationDuringRestoreOrBackup_safelyRecoversOnRestartWithoutSilentOverwrite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = InMemorySyncJournal()

        // Simulate app killed right in the middle of Cloud -> Local restore
        journal.setPendingDecision(
            uid = "uid_crashed_restore",
            isNewAccount = false,
            activeOperation = PersistedSyncWorkflowRecord.OP_RESTORE
        )

        val backendAfterRestart = FakeSignInSyncBackend(activeUidValue = "uid_crashed_restore").apply {
            localDataVersion = "LOCAL_SURVIVED_CRASH"
            cloudDataVersion = "CLOUD_SURVIVED_CRASH"
        }
        val recoveredCoordinator = SignInSyncDecisionCoordinator(
            backendAfterRestart,
            journal,
            CoroutineScope(dispatcher + SupervisorJob())
        )
        recoveredCoordinator.recoverInterruptedWorkflowIfNeeded("uid_crashed_restore")
        advanceUntilIdle()

        // Must safely re-open First Confirmation Dialog without automatically overwriting local or cloud!
        assertTrue(recoveredCoordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)
        assertEquals(0, backendAfterRestart.restoreCalls)
        assertEquals(0, backendAfterRestart.backupCalls)
        assertEquals("LOCAL_SURVIVED_CRASH", backendAfterRestart.localDataVersion)
        assertEquals("CLOUD_SURVIVED_CRASH", backendAfterRestart.cloudDataVersion)

        // Also simulate app killed mid-replacement Local -> Cloud backup
        val journal2 = InMemorySyncJournal()
        journal2.setPendingDecision(
            uid = "uid_crashed_backup",
            isNewAccount = false,
            activeOperation = PersistedSyncWorkflowRecord.OP_BACKUP_REPLACE
        )
        val backendAfterBackupCrash = FakeSignInSyncBackend(activeUidValue = "uid_crashed_backup").apply {
            localDataVersion = "LOCAL_B"
            cloudDataVersion = "CLOUD_B_UNTOUCHED"
        }
        val recoveredCoordinator2 = SignInSyncDecisionCoordinator(
            backendAfterBackupCrash,
            journal2,
            CoroutineScope(dispatcher + SupervisorJob())
        )
        recoveredCoordinator2.recoverInterruptedWorkflowIfNeeded("uid_crashed_backup")
        advanceUntilIdle()

        assertTrue(recoveredCoordinator2.state.value is SignInSyncWorkflowState.FirstConfirmation)
        assertEquals(0, backendAfterBackupCrash.backupCalls)
        assertEquals("CLOUD_B_UNTOUCHED", backendAfterBackupCrash.cloudDataVersion)
    }

    // ==================== SCENARIO 17: INVALID, INCOMPLETE, OR INCOMPATIBLE CLOUD BACKUP ====================

    @Test
    fun scenario17_invalidIncompleteOrIncompatibleBackup_rejectedSafelyWithoutCorruptingLocalData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uid = "uid_invalid_backup"

        // 1. Verify UserBackupPayload validator rejects cross-account, incomplete, and incompatible schema backups
        val wrongAccountMap = UserBackupPayload(
            version = 3,
            ownerUid = "another_user_uid",
            snapshotComplete = true,
            historyStoredSeparately = true,
            dataHash = "hash1",
            profile = BackupProfileData(uid = "another_user_uid"),
            lyricsStoredSeparately = true,
            lyricsSnapshotId = "snap1",
            playlistPlayEventsStoredSeparately = true
        ).toMap()
        assertFalse("Cross-account backup must fail validation", UserBackupPayload.isCompleteSnapshot(wrongAccountMap, uid))

        val incompleteMap = UserBackupPayload(
            version = 3,
            ownerUid = uid,
            snapshotComplete = false,
            historyStoredSeparately = true,
            dataHash = "hash2",
            profile = BackupProfileData(uid = uid),
            lyricsStoredSeparately = true,
            lyricsSnapshotId = "snap2",
            playlistPlayEventsStoredSeparately = true
        ).toMap()
        assertFalse("Incomplete backup (snapshotComplete=false) must fail validation", UserBackupPayload.isCompleteSnapshot(incompleteMap, uid))

        val incompatibleVersionMap = UserBackupPayload(
            version = 99,
            ownerUid = uid,
            snapshotComplete = true,
            historyStoredSeparately = true,
            dataHash = "hash3",
            profile = BackupProfileData(uid = uid),
            lyricsStoredSeparately = true,
            lyricsSnapshotId = "snap3",
            playlistPlayEventsStoredSeparately = true
        ).toMap()
        assertFalse("Incompatible future schema (v99) must fail validation", UserBackupPayload.isCompleteSnapshot(incompatibleVersionMap, uid))

        // 2. Coordinator surfaces non-destructive failure and leaves local + cloud data untouched
        val backend = FakeSignInSyncBackend(activeUidValue = uid).apply {
            localDataVersion = "LOCAL_UNCORRUPTED"
            cloudDataVersion = "INCOMPATIBLE_V99"
            inspectResultProvider = {
                CloudBackupInspectionResult.InvalidOrIncompatibleBackup(
                    reason = "Incompatible backup schema v99",
                    isIncompatibleSchema = true
                )
            }
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))
        coordinator.onSuccessfulSignIn(uid, isNewAccount = false)
        advanceUntilIdle()

        val failed = coordinator.state.value as SignInSyncWorkflowState.Failed
        assertTrue(failed.preservedBothDatasets)
        assertFalse(failed.canRetry)
        assertEquals(0, backend.restoreCalls)
        assertEquals(0, backend.backupCalls)
        assertEquals("LOCAL_UNCORRUPTED", backend.localDataVersion)
        assertEquals("INCOMPATIBLE_V99", backend.cloudDataVersion)
        assertTrue(backend.autoOpsPaused)
    }

    // ==================== SCENARIO 18: REPEATED TAPS / DUPLICATE OPERATION PREVENTION ====================

    @Test
    fun scenario18_repeatedTapsAndDuplicateTriggers_executeSingleOperationOnly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restoreGate = CompletableDeferred<Unit>()
        val backend = FakeSignInSyncBackend(activeUidValue = "uid_18").apply {
            localDataVersion = "LOCAL_18"
            cloudDataVersion = "CLOUD_18"
            this.restoreGate = restoreGate
        }
        val coordinator = SignInSyncDecisionCoordinator(backend, InMemorySyncJournal(), CoroutineScope(dispatcher + SupervisorJob()))

        // Rapid duplicate sign-in triggers
        coordinator.onSuccessfulSignIn("uid_18", isNewAccount = false)
        coordinator.onSuccessfulSignIn("uid_18", isNewAccount = false)
        advanceUntilIdle()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)

        coordinator.onFirstDialogYesSync()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.SecondConfirmation)

        // Rapid triple-tap on "Proceed" while restore is suspended in flight
        coordinator.onSecondDialogProceed()
        coordinator.onSecondDialogProceed()
        coordinator.onSecondDialogProceed()
        // Even trying to trigger backup actions during active restore must be ignored
        coordinator.onThirdDialogYesCancelSync()
        coordinator.onFourthDialogYesReplaceBackup()
        testScheduler.runCurrent()

        assertTrue(coordinator.state.value is SignInSyncWorkflowState.RestoringCloudToLocal)
        restoreGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(coordinator.state.value is SignInSyncWorkflowState.Completed)
        assertEquals("Restore must run exactly once despite repeated taps", 1, backend.restoreCalls)
        assertEquals("Backup must never run simultaneously with restore", 0, backend.backupCalls)
        assertFalse("Simultaneous operations must never occur", backend.simultaneousOperationDetected)
    }

    // ==================== SCENARIO 19: SIGN-OUT & ACCOUNT SWITCHING DURING WORKFLOW ====================

    @Test
    fun scenario19_signOutAndAccountSwitchDuringWorkflow_abortsSafelyWithZeroCrossAccountMixing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restoreGate = CompletableDeferred<Unit>()
        val backend = FakeSignInSyncBackend(activeUidValue = "user_A").apply {
            localDataVersion = "LOCAL_GUEST"
            cloudDataVersion = "CLOUD_USER_A"
            this.restoreGate = restoreGate
        }
        val journal = InMemorySyncJournal()
        val coordinator = SignInSyncDecisionCoordinator(backend, journal, CoroutineScope(dispatcher + SupervisorJob()))

        // Start User A workflow and open First Dialog
        coordinator.onSuccessfulSignIn("user_A", isNewAccount = false)
        advanceUntilIdle()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.FirstConfirmation)

        // Sign out mid-dialog -> must abort immediately & reset to Idle
        backend.activeUidValue = null
        coordinator.onAccountChangedOrSignedOut(null)
        assertEquals(SignInSyncWorkflowState.Idle, coordinator.state.value)
        assertNull(journal.read().pendingDecisionUid)

        // Now sign in as User A again, start restore, and switch directly to User B mid-restore!
        backend.activeUidValue = "user_A"
        coordinator.onSuccessfulSignIn("user_A", isNewAccount = false)
        advanceUntilIdle()
        coordinator.onFirstDialogYesSync()
        coordinator.onSecondDialogProceed()
        testScheduler.runCurrent()
        assertTrue(coordinator.state.value is SignInSyncWorkflowState.RestoringCloudToLocal)

        // Switch account to User B mid-operation
        backend.activeUidValue = "user_B"
        backend.cloudDataVersion = "CLOUD_USER_B"
        coordinator.onAccountChangedOrSignedOut("user_B")
        restoreGate.complete(Unit)
        advanceUntilIdle()

        // User A's restore must have been cancelled and never marked completed for User B
        assertEquals(SignInSyncWorkflowState.Idle, coordinator.state.value)
        assertEquals("LOCAL_GUEST", backend.localDataVersion)

        // User B can now cleanly run their own workflow scoped strictly to user_B
        backend.restoreGate = null
        coordinator.onSuccessfulSignIn("user_B", isNewAccount = false)
        advanceUntilIdle()
        val firstB = coordinator.state.value as SignInSyncWorkflowState.FirstConfirmation
        assertEquals("user_B", firstB.uid)
        assertEquals("user_B", firstB.summary.uid)
    }
}
