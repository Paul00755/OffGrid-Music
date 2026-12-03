package com.example.data.sync

import android.content.Context

/**
 * Direction of a destructive cloud synchronization operation.
 * Kept strictly separate so Cloud -> Local restore and Local -> Cloud backup
 * can never be confused in state transitions, progress indicators, or UI copy.
 */
enum class SignInSyncDirection {
    CLOUD_TO_LOCAL,
    LOCAL_TO_CLOUD
}

/**
 * Final outcome of the post-sign-in cloud backup / restore decision workflow.
 */
enum class SignInSyncOutcome {
    NEW_ACCOUNT_BACKED_UP,
    EXISTING_ACCOUNT_NO_BACKUP_BACKED_UP,
    CLOUD_RESTORED_TO_LOCAL,
    LOCAL_REPLACED_CLOUD_BACKUP,
    SYNC_SKIPPED_BOTH_PRESERVED
}

/**
 * Summary metadata for a verified cloud backup found for the signed-in Firebase UID.
 */
data class CloudBackupSummary(
    val uid: String,
    val backupTimestamp: Long = 0L,
    val backupDateFormatted: String = "",
    val favoritesCount: Int = 0,
    val playlistsCount: Int = 0,
    val historyCount: Int = 0,
    val smartPlaylistsCount: Int = 0,
    val version: Int = 3,
    val isLegacyCollectionsBackup: Boolean = false
)

/**
 * Result of inspecting Firestore for a valid, complete, schema-compatible backup
 * owned by the authenticated Firebase UID.
 */
sealed class CloudBackupInspectionResult {
    /**
     * No valid completed cloud backup exists (includes profile-only root document,
     * empty collections, or an unfinalized/staging upload that never completed).
     */
    object NoValidBackup : CloudBackupInspectionResult()

    /**
     * A valid, complete, verified cloud backup belonging to the authenticated UID was found.
     */
    data class ValidBackupFound(
        val summary: CloudBackupSummary,
        val snapshotData: Map<String, Any?>? = null,
        val cloudHistory: List<CloudPlaybackEvent> = emptyList(),
        val cloudPlaylistHistory: List<CloudPlaylistPlayEvent> = emptyList(),
        val cloudLyrics: List<CloudLyricsEntry> = emptyList(),
        val isLegacyCollections: Boolean = false
    ) : CloudBackupInspectionResult()

    /**
     * A cloud backup document exists, but failed integrity, ownership, completeness,
     * or schema compatibility verification. Neither local nor cloud data is modified.
     */
    data class InvalidOrIncompatibleBackup(
        val reason: String,
        val isIncompatibleSchema: Boolean = false
    ) : CloudBackupInspectionResult()

    /**
     * Inspection could not complete due to network error, Firestore unavailability,
     * or expired authentication. Neither local nor cloud data is modified.
     */
    data class InspectionFailed(
        val message: String,
        val isAuthExpired: Boolean = false
    ) : CloudBackupInspectionResult()
}

/**
 * Explicit state machine for the two-way sign-in cloud backup/restore decision workflow.
 */
sealed class SignInSyncWorkflowState {
    object Idle : SignInSyncWorkflowState()

    data class CheckingBackup(
        val uid: String,
        val isNewAccount: Boolean
    ) : SignInSyncWorkflowState()

    /** FIRST CONFIRMATION DIALOG: "Backup Found" */
    data class FirstConfirmation(
        val uid: String,
        val summary: CloudBackupSummary
    ) : SignInSyncWorkflowState()

    /** SECOND CONFIRMATION DIALOG (CLOUD -> LOCAL RESTORE): "Confirm Cloud Restore" */
    data class SecondConfirmation(
        val uid: String,
        val summary: CloudBackupSummary
    ) : SignInSyncWorkflowState()

    /** THIRD CONFIRMATION DIALOG (CANCEL CLOUD RESTORE): "Cancel Cloud Sync?" */
    data class ThirdConfirmation(
        val uid: String,
        val summary: CloudBackupSummary
    ) : SignInSyncWorkflowState()

    /** FOURTH CONFIRMATION DIALOG (LOCAL -> CLOUD BACKUP): "Replace Existing Cloud Backup?" */
    data class FourthConfirmation(
        val uid: String,
        val summary: CloudBackupSummary
    ) : SignInSyncWorkflowState()

    /** Active Cloud -> Local restoration progress */
    data class RestoringCloudToLocal(
        val uid: String,
        val progress: Float,
        val statusMessage: String
    ) : SignInSyncWorkflowState()

    /** Active Local -> Cloud backup progress */
    data class BackingUpLocalToCloud(
        val uid: String,
        val progress: Float,
        val statusMessage: String,
        val isReplacingExistingBackup: Boolean
    ) : SignInSyncWorkflowState()

    /** Terminal completion notification (dismissible / auto-consumed by UI) */
    data class Completed(
        val uid: String,
        val outcome: SignInSyncOutcome,
        val message: String
    ) : SignInSyncWorkflowState()

    /** Non-destructive failure state; local and cloud datasets remain intact */
    data class Failed(
        val uid: String,
        val direction: SignInSyncDirection?,
        val message: String,
        val preservedBothDatasets: Boolean = true,
        val canRetry: Boolean = false,
        val summary: CloudBackupSummary? = null,
        val isReplacingExistingBackup: Boolean = false
    ) : SignInSyncWorkflowState()

    val isBlockingAutoSync: Boolean
        get() = when (this) {
            is Idle, is Completed -> false
            is CheckingBackup,
            is FirstConfirmation,
            is SecondConfirmation,
            is ThirdConfirmation,
            is FourthConfirmation,
            is RestoringCloudToLocal,
            is BackingUpLocalToCloud,
            is Failed -> true
        }
}

/**
 * Persisted crash/termination journal so an interrupted sign-in decision, backup,
 * or restore never silently overwrites local or cloud data on next app launch.
 */
data class PersistedSyncWorkflowRecord(
    val pendingDecisionUid: String? = null,
    val pendingDecisionIsNewAccount: Boolean = false,
    val activeOperation: String = OP_NONE,
    val activeOperationUid: String? = null,
    val syncSkippedUid: String? = null
) {
    companion object {
        const val OP_NONE = "NONE"
        const val OP_CHECKING = "CHECKING"
        const val OP_RESTORE = "RESTORE"
        const val OP_BACKUP_NEW = "BACKUP_NEW"
        const val OP_BACKUP_REPLACE = "BACKUP_REPLACE"
    }
}

interface SignInSyncWorkflowJournal {
    fun read(): PersistedSyncWorkflowRecord
    fun setPendingDecision(uid: String, isNewAccount: Boolean, activeOperation: String = PersistedSyncWorkflowRecord.OP_CHECKING)
    fun setActiveOperation(uid: String, operation: String)
    fun clearPendingDecision()
    fun setSyncSkippedUid(uid: String?)
    fun clearAllForUid(uid: String?)
}

class SharedPreferencesSignInSyncJournal(context: Context) : SignInSyncWorkflowJournal {
    private val prefs = context.applicationContext.getSharedPreferences(
        "offgrid_signin_sync_journal",
        Context.MODE_PRIVATE
    )

    companion object {
        private const val KEY_PENDING_UID = "pending_decision_uid"
        private const val KEY_PENDING_IS_NEW = "pending_decision_is_new"
        private const val KEY_ACTIVE_OP = "active_operation"
        private const val KEY_ACTIVE_OP_UID = "active_operation_uid"
        private const val KEY_SYNC_SKIPPED_UID = "sync_skipped_uid"
    }

    override fun read(): PersistedSyncWorkflowRecord = PersistedSyncWorkflowRecord(
        pendingDecisionUid = prefs.getString(KEY_PENDING_UID, null)?.takeIf { it.isNotBlank() },
        pendingDecisionIsNewAccount = prefs.getBoolean(KEY_PENDING_IS_NEW, false),
        activeOperation = prefs.getString(KEY_ACTIVE_OP, PersistedSyncWorkflowRecord.OP_NONE)
            ?: PersistedSyncWorkflowRecord.OP_NONE,
        activeOperationUid = prefs.getString(KEY_ACTIVE_OP_UID, null)?.takeIf { it.isNotBlank() },
        syncSkippedUid = prefs.getString(KEY_SYNC_SKIPPED_UID, null)?.takeIf { it.isNotBlank() }
    )

    override fun setPendingDecision(uid: String, isNewAccount: Boolean, activeOperation: String) {
        prefs.edit()
            .putString(KEY_PENDING_UID, uid)
            .putBoolean(KEY_PENDING_IS_NEW, isNewAccount)
            .putString(KEY_ACTIVE_OP, activeOperation)
            .putString(KEY_ACTIVE_OP_UID, uid)
            .commit()
    }

    override fun setActiveOperation(uid: String, operation: String) {
        prefs.edit()
            .putString(KEY_ACTIVE_OP, operation)
            .putString(KEY_ACTIVE_OP_UID, if (operation == PersistedSyncWorkflowRecord.OP_NONE) null else uid)
            .commit()
    }

    override fun clearPendingDecision() {
        prefs.edit()
            .remove(KEY_PENDING_UID)
            .remove(KEY_PENDING_IS_NEW)
            .putString(KEY_ACTIVE_OP, PersistedSyncWorkflowRecord.OP_NONE)
            .remove(KEY_ACTIVE_OP_UID)
            .commit()
    }

    override fun setSyncSkippedUid(uid: String?) {
        prefs.edit().apply {
            if (uid.isNullOrBlank()) remove(KEY_SYNC_SKIPPED_UID) else putString(KEY_SYNC_SKIPPED_UID, uid)
        }.commit()
    }

    override fun clearAllForUid(uid: String?) {
        val current = read()
        prefs.edit().apply {
            if (uid == null || current.pendingDecisionUid == uid) {
                remove(KEY_PENDING_UID)
                remove(KEY_PENDING_IS_NEW)
            }
            if (uid == null || current.activeOperationUid == uid) {
                putString(KEY_ACTIVE_OP, PersistedSyncWorkflowRecord.OP_NONE)
                remove(KEY_ACTIVE_OP_UID)
            }
            if (uid == null || current.syncSkippedUid == uid) {
                remove(KEY_SYNC_SKIPPED_UID)
            }
        }.commit()
    }
}

/**
 * Abstraction over CloudSyncRepository used by SignInSyncDecisionCoordinator so every
 * workflow branch and failure scenario can be verified deterministically in JVM/Robolectric tests.
 */
interface SignInSyncBackend {
    fun getCurrentUid(): String?
    suspend fun inspectCloudBackup(uid: String): CloudBackupInspectionResult
    suspend fun restoreCloudToLocal(
        uid: String,
        cachedInspection: CloudBackupInspectionResult.ValidBackupFound?,
        onProgress: (Float, String) -> Unit
    ): Result<Unit>
    suspend fun backupLocalToCloud(
        uid: String,
        isReplacingExistingBackup: Boolean,
        onProgress: (Float, String) -> Unit
    ): Result<Unit>
    fun setAutoOperationsPaused(paused: Boolean)
    fun markSyncSkipped(uid: String, reason: String)
    fun clearSyncSkipped(uid: String?)
    fun refreshLocalUiAfterRestore()
}
