package com.example.data.sync

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the strict two-way cloud backup / restore decision workflow during sign-in:
 *
 * - Case A: New account -> preserve local data, back up to new account (no dialogs).
 * - Case B: Existing account without valid cloud backup -> preserve local data, upload backup (no dialogs).
 * - Case C: Existing account with valid cloud backup -> pause all auto backup/restore, display:
 *     1. First Confirmation ("Backup Found") -> "Yes, Sync" -> Second; "No, Don't Sync" -> Fourth
 *     2. Second Confirmation ("Confirm Cloud Restore") -> "Re-think" -> First; "Proceed" -> Cloud->Local restore; "Cancel" -> Third
 *     3. Third Confirmation ("Cancel Cloud Sync?") -> "Yes, Cancel Sync" -> Local->Cloud backup; "No, Go Back" -> Second
 *     4. Fourth Confirmation ("Replace Existing Cloud Backup?") -> "Re-think" -> First; "No" -> Skip sync (keep both); "Yes, Replace Backup" -> Local->Cloud backup
 *
 * Guarantees:
 * - Never starts restore or backup without explicit user confirmation in Case C.
 * - Prevents duplicate operations and simultaneous backup/restore via mutex + atomic guards.
 * - Immediately aborts and resets on sign-out or account switch.
 * - Persists pending/in-progress journal state to safely handle app termination.
 */
class SignInSyncDecisionCoordinator(
    private val backend: SignInSyncBackend,
    private val journal: SignInSyncWorkflowJournal,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "SignInSyncCoordinator"
    }

    private val _state = MutableStateFlow<SignInSyncWorkflowState>(SignInSyncWorkflowState.Idle)
    val state: StateFlow<SignInSyncWorkflowState> = _state.asStateFlow()

    private val transitionMutex = Mutex()
    private val operationInFlight = AtomicBoolean(false)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeWorkflowUid: String? = null

    @Volatile
    private var cachedValidInspection: CloudBackupInspectionResult.ValidBackupFound? = null

    /**
     * Entry point called immediately after successful Google or Email/Password sign-in.
     * Idempotent if already checking/running for the same UID.
     */
    fun onSuccessfulSignIn(uid: String, isNewAccount: Boolean) {
        if (uid.isBlank()) return
        scope.launch {
            startWorkflowInternal(uid = uid, isNewAccount = isNewAccount, forceRestart = false)
        }
    }

    /**
     * Recovers an interrupted decision workflow or interrupted backup/restore after app restart.
     * Never silently overwrites local or cloud data; re-checks account state safely.
     */
    fun recoverInterruptedWorkflowIfNeeded(currentUid: String?) {
        val record = journal.read()
        if (currentUid.isNullOrBlank()) {
            if (record.pendingDecisionUid != null || record.activeOperation != PersistedSyncWorkflowRecord.OP_NONE) {
                journal.clearAllForUid(null)
            }
            return
        }

        // Restore skipped flag if the same user previously selected Fourth Dialog -> No
        if (record.syncSkippedUid == currentUid) {
            backend.setAutoOperationsPaused(true)
            backend.markSyncSkipped(
                currentUid,
                "Cloud sync was skipped during sign-in. Both local data and existing cloud backup were preserved."
            )
            return
        }

        if (record.pendingDecisionUid == currentUid) {
            Log.w(TAG, "Recovering interrupted sign-in sync workflow for $currentUid (last op=${record.activeOperation})")
            backend.setAutoOperationsPaused(true)
            scope.launch {
                // If an existing-account operation was interrupted before completing, always re-inspect
                // cloud backup rather than silently overwriting anything.
                val treatAsNew = record.pendingDecisionIsNewAccount &&
                    record.activeOperation != PersistedSyncWorkflowRecord.OP_BACKUP_REPLACE &&
                    record.activeOperation != PersistedSyncWorkflowRecord.OP_RESTORE
                startWorkflowInternal(uid = currentUid, isNewAccount = treatAsNew, forceRestart = true)
            }
        } else if (record.pendingDecisionUid != null && record.pendingDecisionUid != currentUid) {
            // Different user now signed in; discard stale journal from previous account.
            journal.clearAllForUid(record.pendingDecisionUid)
        }
    }

    /**
     * Immediately cancels any in-flight check, backup, restore, or open confirmation dialog
     * when the user signs out or switches to a different Firebase account.
     */
    fun onAccountChangedOrSignedOut(newUid: String?) {
        val previousUid = activeWorkflowUid
        if (newUid == null || (previousUid != null && previousUid != newUid)) {
            Log.d(TAG, "Account changed/signed out ($previousUid -> $newUid). Aborting active sign-in sync workflow.")
            activeJob?.cancel()
            activeJob = null
            operationInFlight.set(false)
            activeWorkflowUid = null
            cachedValidInspection = null
            journal.clearAllForUid(previousUid)
            if (newUid == null) {
                journal.clearAllForUid(null)
                backend.clearSyncSkipped(null)
                backend.setAutoOperationsPaused(false)
            }
            _state.value = SignInSyncWorkflowState.Idle
        }
    }

    fun isSyncSkippedFor(uid: String?): Boolean {
        if (uid.isNullOrBlank()) return false
        return journal.read().syncSkippedUid == uid
    }

    fun isBlockingAutoOperations(): Boolean {
        val current = _state.value
        if (current.isBlockingAutoSync) return true
        val uid = backend.getCurrentUid() ?: return false
        val record = journal.read()
        return record.pendingDecisionUid == uid || record.syncSkippedUid == uid
    }

    /**
     * Called when user completes an explicit manual Sync Now or Backup Now in Settings/Account,
     * clearing any prior "sync skipped" pause for the current user.
     */
    fun onManualOperationSucceeded(uid: String) {
        if (journal.read().syncSkippedUid == uid) {
            journal.setSyncSkippedUid(null)
            backend.clearSyncSkipped(uid)
            backend.setAutoOperationsPaused(false)
        }
    }

    // ==================== DIALOG 1: BACKUP FOUND ====================

    /** First Dialog -> "Yes, Sync" -> Navigate to Second Confirmation Dialog (do NOT restore yet). */
    fun onFirstDialogYesSync() {
        val current = _state.value as? SignInSyncWorkflowState.FirstConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.SecondConfirmation(current.uid, current.summary)
    }

    /** First Dialog -> "No, Don't Sync" -> Navigate to Fourth Confirmation Dialog (do NOT backup yet). */
    fun onFirstDialogNoDontSync() {
        val current = _state.value as? SignInSyncWorkflowState.FirstConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.FourthConfirmation(current.uid, current.summary)
    }

    // ==================== DIALOG 2: CONFIRM CLOUD RESTORE (CLOUD -> LOCAL) ====================

    /** Second Dialog -> "Re-think" -> Return to First Confirmation Dialog. */
    fun onSecondDialogRethink() {
        val current = _state.value as? SignInSyncWorkflowState.SecondConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.FirstConfirmation(current.uid, current.summary)
    }

    /** Second Dialog -> "Proceed" -> Start Cloud -> Local restore with duplicate-tap protection. */
    fun onSecondDialogProceed() {
        val current = _state.value as? SignInSyncWorkflowState.SecondConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        launchCloudToLocalRestore(uid = current.uid, summary = current.summary)
    }

    /** Second Dialog -> "Cancel" -> Display Third Confirmation Dialog (do NOT cancel entire workflow yet). */
    fun onSecondDialogCancel() {
        val current = _state.value as? SignInSyncWorkflowState.SecondConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.ThirdConfirmation(current.uid, current.summary)
    }

    // ==================== DIALOG 3: CANCEL CLOUD SYNC? ====================

    /** Third Dialog -> "Yes, Cancel Sync" -> Keep local data & back it up to cloud (replacing cloud backup safely). */
    fun onThirdDialogYesCancelSync() {
        val current = _state.value as? SignInSyncWorkflowState.ThirdConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        launchLocalToCloudBackup(
            uid = current.uid,
            isReplacingExistingBackup = true,
            outcomeOnSuccess = SignInSyncOutcome.LOCAL_REPLACED_CLOUD_BACKUP,
            successMessage = "Cloud restore cancelled. Your current local data has been backed up to your account.",
            summary = current.summary
        )
    }

    /** Third Dialog -> "No, Go Back" -> Return to Second Confirmation Dialog. */
    fun onThirdDialogNoGoBack() {
        val current = _state.value as? SignInSyncWorkflowState.ThirdConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.SecondConfirmation(current.uid, current.summary)
    }

    // ==================== DIALOG 4: REPLACE EXISTING CLOUD BACKUP? (LOCAL -> CLOUD) ====================

    /** Fourth Dialog -> "Re-think" -> Return to First Confirmation Dialog. */
    fun onFourthDialogRethink() {
        val current = _state.value as? SignInSyncWorkflowState.FourthConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.FirstConfirmation(current.uid, current.summary)
    }

    /**
     * Fourth Dialog -> "No" -> Cancel entire sign-in sync workflow, preserve BOTH local and cloud datasets,
     * keep account authenticated, and clearly indicate that cloud synchronization was skipped.
     */
    fun onFourthDialogNo() {
        val current = _state.value as? SignInSyncWorkflowState.FourthConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        activeJob?.cancel()
        activeJob = null
        operationInFlight.set(false)
        cachedValidInspection = null
        journal.clearPendingDecision()
        journal.setSyncSkippedUid(current.uid)
        // Keep automatic cloud backup/writes paused so preserved cloud backup is never overwritten silently
        backend.setAutoOperationsPaused(true)
        val skippedMsg = "Cloud synchronization was skipped. Your current local data and existing cloud backup were both preserved."
        backend.markSyncSkipped(current.uid, skippedMsg)
        _state.value = SignInSyncWorkflowState.Completed(
            uid = current.uid,
            outcome = SignInSyncOutcome.SYNC_SKIPPED_BOTH_PRESERVED,
            message = skippedMsg
        )
    }

    /** Fourth Dialog -> "Yes, Replace Backup" -> Replace existing cloud backup with staged & validated local data. */
    fun onFourthDialogYesReplaceBackup() {
        val current = _state.value as? SignInSyncWorkflowState.FourthConfirmation ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        launchLocalToCloudBackup(
            uid = current.uid,
            isReplacingExistingBackup = true,
            outcomeOnSuccess = SignInSyncOutcome.LOCAL_REPLACED_CLOUD_BACKUP,
            successMessage = "Existing cloud backup replaced with your current local data.",
            summary = current.summary
        )
    }

    // ==================== FAILURE RECOVERY & COMPLETION DISMISSAL ====================

    /** Retry from a retryable failure state without mixing operation directions. */
    fun onRetryFailedOperation() {
        val current = _state.value as? SignInSyncWorkflowState.Failed ?: return
        if (!current.canRetry) return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        when (current.direction) {
            SignInSyncDirection.CLOUD_TO_LOCAL -> {
                val summary = current.summary ?: return
                launchCloudToLocalRestore(uid = current.uid, summary = summary)
            }
            SignInSyncDirection.LOCAL_TO_CLOUD -> {
                val outcome = if (current.isReplacingExistingBackup) {
                    SignInSyncOutcome.LOCAL_REPLACED_CLOUD_BACKUP
                } else {
                    SignInSyncOutcome.EXISTING_ACCOUNT_NO_BACKUP_BACKED_UP
                }
                val msg = if (current.isReplacingExistingBackup) {
                    "Existing cloud backup replaced with your current local data."
                } else {
                    "Your current local data has been backed up to your account."
                }
                launchLocalToCloudBackup(
                    uid = current.uid,
                    isReplacingExistingBackup = current.isReplacingExistingBackup,
                    outcomeOnSuccess = outcome,
                    successMessage = msg,
                    summary = current.summary
                )
            }
            null -> {
                scope.launch {
                    val isNew = journal.read().pendingDecisionIsNewAccount
                    startWorkflowInternal(uid = current.uid, isNewAccount = isNew, forceRestart = true)
                }
            }
        }
    }

    /** Return from failure screen back to First Confirmation Dialog if a valid backup summary is available. */
    fun onReturnToFirstDialogFromFailure() {
        val current = _state.value as? SignInSyncWorkflowState.Failed ?: return
        val summary = current.summary ?: return
        if (!verifyActiveAccountOrAbort(current.uid)) return
        _state.value = SignInSyncWorkflowState.FirstConfirmation(current.uid, summary)
    }

    /** Dismiss failure while keeping both local and cloud datasets preserved (marks sync skipped). */
    fun onDismissFailureKeepLocal() {
        val current = _state.value as? SignInSyncWorkflowState.Failed ?: return
        activeJob?.cancel()
        activeJob = null
        operationInFlight.set(false)
        journal.clearPendingDecision()
        if (backend.getCurrentUid() == current.uid) {
            journal.setSyncSkippedUid(current.uid)
            backend.setAutoOperationsPaused(true)
            backend.markSyncSkipped(
                current.uid,
                "Cloud sync did not complete. Your local data and cloud backup were left unchanged."
            )
        }
        _state.value = SignInSyncWorkflowState.Idle
    }

    fun dismissCompletedBanner() {
        if (_state.value is SignInSyncWorkflowState.Completed) {
            _state.value = SignInSyncWorkflowState.Idle
        }
    }

    // ==================== INTERNAL ORCHESTRATION ====================

    private suspend fun startWorkflowInternal(uid: String, isNewAccount: Boolean, forceRestart: Boolean) {
        transitionMutex.withLock {
            val currentState = _state.value
            if (!forceRestart && activeWorkflowUid == uid && currentState !is SignInSyncWorkflowState.Idle && currentState !is SignInSyncWorkflowState.Completed) {
                Log.d(TAG, "Sign-in sync workflow already active for $uid ($currentState); ignoring duplicate trigger.")
                return
            }
            if (backend.getCurrentUid() != uid) {
                Log.w(TAG, "Authenticated UID mismatch before starting workflow ($uid vs ${backend.getCurrentUid()})")
                return
            }

            activeJob?.cancel()
            activeJob = null
            operationInFlight.set(false)
            activeWorkflowUid = uid
            cachedValidInspection = null

            // Clear any prior skipped status on a fresh sign-in attempt for this account
            journal.setSyncSkippedUid(null)
            backend.clearSyncSkipped(uid)
            // Pause ALL automatic backup and restore operations until decision completes!
            backend.setAutoOperationsPaused(true)
            journal.setPendingDecision(
                uid = uid,
                isNewAccount = isNewAccount,
                activeOperation = PersistedSyncWorkflowRecord.OP_CHECKING
            )
            _state.value = SignInSyncWorkflowState.CheckingBackup(uid = uid, isNewAccount = isNewAccount)
        }

        if (isNewAccount) {
            // CASE A: NEW ACCOUNT -> Preserve current local data, back up immediately, NO restore dialogs.
            launchLocalToCloudBackup(
                uid = uid,
                isReplacingExistingBackup = false,
                outcomeOnSuccess = SignInSyncOutcome.NEW_ACCOUNT_BACKED_UP,
                successMessage = "Welcome! Your current local data has been backed up to your new account.",
                summary = null
            )
            return
        }

        // EXISTING ACCOUNT: Inspect Firestore for a valid, complete, schema-compatible backup.
        activeJob = scope.launch {
            try {
                if (!verifyActiveAccountOrAbort(uid)) return@launch
                when (val inspection = backend.inspectCloudBackup(uid)) {
                    is CloudBackupInspectionResult.NoValidBackup -> {
                        if (!verifyActiveAccountOrAbort(uid)) return@launch
                        // CASE B: EXISTING ACCOUNT WITHOUT A VALID CLOUD BACKUP -> Backup local data, NO restore dialogs.
                        launchLocalToCloudBackup(
                            uid = uid,
                            isReplacingExistingBackup = false,
                            outcomeOnSuccess = SignInSyncOutcome.EXISTING_ACCOUNT_NO_BACKUP_BACKED_UP,
                            successMessage = "No cloud backup was found. Your current local data has been backed up to your account.",
                            summary = null
                        )
                    }
                    is CloudBackupInspectionResult.ValidBackupFound -> {
                        if (!verifyActiveAccountOrAbort(uid)) return@launch
                        // CASE C: EXISTING ACCOUNT WITH A VALID CLOUD BACKUP -> Pause auto ops & display First Confirmation Dialog.
                        cachedValidInspection = inspection
                        backend.setAutoOperationsPaused(true)
                        journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                        _state.value = SignInSyncWorkflowState.FirstConfirmation(uid = uid, summary = inspection.summary)
                    }
                    is CloudBackupInspectionResult.InvalidOrIncompatibleBackup -> {
                        if (!verifyActiveAccountOrAbort(uid)) return@launch
                        // Reject invalid/incompatible backup safely: preserve both local & cloud data.
                        backend.setAutoOperationsPaused(true)
                        journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                        _state.value = SignInSyncWorkflowState.Failed(
                            uid = uid,
                            direction = null,
                            message = inspection.reason,
                            preservedBothDatasets = true,
                            canRetry = false,
                            summary = null
                        )
                    }
                    is CloudBackupInspectionResult.InspectionFailed -> {
                        if (!verifyActiveAccountOrAbort(uid)) return@launch
                        backend.setAutoOperationsPaused(true)
                        journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                        _state.value = SignInSyncWorkflowState.Failed(
                            uid = uid,
                            direction = null,
                            message = inspection.message,
                            preservedBothDatasets = true,
                            canRetry = !inspection.isAuthExpired,
                            summary = null
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (verifyActiveAccountOrAbort(uid)) {
                    backend.setAutoOperationsPaused(true)
                    journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                    _state.value = SignInSyncWorkflowState.Failed(
                        uid = uid,
                        direction = null,
                        message = e.localizedMessage ?: "Unable to verify cloud backup. Local and cloud data remain untouched.",
                        preservedBothDatasets = true,
                        canRetry = !isAuthExpirationError(e),
                        summary = null
                    )
                }
            }
        }
    }

    private fun launchCloudToLocalRestore(uid: String, summary: CloudBackupSummary) {
        if (!operationInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Ignoring duplicate Cloud -> Local restore tap while an operation is already running.")
            return
        }
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                if (!verifyActiveAccountOrAbort(uid)) return@launch
                backend.setAutoOperationsPaused(true)
                journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_RESTORE)
                _state.value = SignInSyncWorkflowState.RestoringCloudToLocal(
                    uid = uid,
                    progress = 0.08f,
                    statusMessage = "Validating cloud backup integrity..."
                )

                val cached = cachedValidInspection?.takeIf { it.summary.uid == uid }
                val result = backend.restoreCloudToLocal(
                    uid = uid,
                    cachedInspection = cached
                ) { progress, status ->
                    if (backend.getCurrentUid() == uid) {
                        _state.value = SignInSyncWorkflowState.RestoringCloudToLocal(
                            uid = uid,
                            progress = progress.coerceIn(0f, 1f),
                            statusMessage = status
                        )
                    }
                }

                if (!verifyActiveAccountOrAbort(uid)) return@launch
                result.fold(
                    onSuccess = {
                        backend.refreshLocalUiAfterRestore()
                        cachedValidInspection = null
                        journal.clearPendingDecision()
                        journal.setSyncSkippedUid(null)
                        backend.clearSyncSkipped(uid)
                        backend.setAutoOperationsPaused(false)
                        _state.value = SignInSyncWorkflowState.Completed(
                            uid = uid,
                            outcome = SignInSyncOutcome.CLOUD_RESTORED_TO_LOCAL,
                            message = "Cloud backup restored to this device successfully."
                        )
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                        backend.setAutoOperationsPaused(true)
                        val authExpired = isAuthExpirationError(error)
                        _state.value = SignInSyncWorkflowState.Failed(
                            uid = uid,
                            direction = SignInSyncDirection.CLOUD_TO_LOCAL,
                            message = formatFriendlyFailureMessage(error, SignInSyncDirection.CLOUD_TO_LOCAL, authExpired),
                            preservedBothDatasets = true,
                            canRetry = !authExpired,
                            summary = summary
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (verifyActiveAccountOrAbort(uid)) {
                    journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                    backend.setAutoOperationsPaused(true)
                    val authExpired = isAuthExpirationError(e)
                    _state.value = SignInSyncWorkflowState.Failed(
                        uid = uid,
                        direction = SignInSyncDirection.CLOUD_TO_LOCAL,
                        message = formatFriendlyFailureMessage(e, SignInSyncDirection.CLOUD_TO_LOCAL, authExpired),
                        preservedBothDatasets = true,
                        canRetry = !authExpired,
                        summary = summary
                    )
                }
            } finally {
                operationInFlight.set(false)
            }
        }
    }

    private fun launchLocalToCloudBackup(
        uid: String,
        isReplacingExistingBackup: Boolean,
        outcomeOnSuccess: SignInSyncOutcome,
        successMessage: String,
        summary: CloudBackupSummary?
    ) {
        if (!operationInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Ignoring duplicate Local -> Cloud backup tap while an operation is already running.")
            return
        }
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                if (!verifyActiveAccountOrAbort(uid)) return@launch
                backend.setAutoOperationsPaused(true)
                journal.setActiveOperation(
                    uid,
                    if (isReplacingExistingBackup) {
                        PersistedSyncWorkflowRecord.OP_BACKUP_REPLACE
                    } else {
                        PersistedSyncWorkflowRecord.OP_BACKUP_NEW
                    }
                )
                _state.value = SignInSyncWorkflowState.BackingUpLocalToCloud(
                    uid = uid,
                    progress = 0.08f,
                    statusMessage = if (isReplacingExistingBackup) {
                        "Preparing and validating local backup before replacing cloud data..."
                    } else {
                        "Preparing your local library data for cloud backup..."
                    },
                    isReplacingExistingBackup = isReplacingExistingBackup
                )

                val result = backend.backupLocalToCloud(
                    uid = uid,
                    isReplacingExistingBackup = isReplacingExistingBackup
                ) { progress, status ->
                    if (backend.getCurrentUid() == uid) {
                        _state.value = SignInSyncWorkflowState.BackingUpLocalToCloud(
                            uid = uid,
                            progress = progress.coerceIn(0f, 1f),
                            statusMessage = status,
                            isReplacingExistingBackup = isReplacingExistingBackup
                        )
                    }
                }

                if (!verifyActiveAccountOrAbort(uid)) return@launch
                result.fold(
                    onSuccess = {
                        cachedValidInspection = null
                        journal.clearPendingDecision()
                        journal.setSyncSkippedUid(null)
                        backend.clearSyncSkipped(uid)
                        backend.setAutoOperationsPaused(false)
                        _state.value = SignInSyncWorkflowState.Completed(
                            uid = uid,
                            outcome = outcomeOnSuccess,
                            message = successMessage
                        )
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                        backend.setAutoOperationsPaused(true)
                        val authExpired = isAuthExpirationError(error)
                        _state.value = SignInSyncWorkflowState.Failed(
                            uid = uid,
                            direction = SignInSyncDirection.LOCAL_TO_CLOUD,
                            message = formatFriendlyFailureMessage(error, SignInSyncDirection.LOCAL_TO_CLOUD, authExpired),
                            preservedBothDatasets = true,
                            canRetry = !authExpired,
                            summary = summary,
                            isReplacingExistingBackup = isReplacingExistingBackup
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (verifyActiveAccountOrAbort(uid)) {
                    journal.setActiveOperation(uid, PersistedSyncWorkflowRecord.OP_NONE)
                    backend.setAutoOperationsPaused(true)
                    val authExpired = isAuthExpirationError(e)
                    _state.value = SignInSyncWorkflowState.Failed(
                        uid = uid,
                        direction = SignInSyncDirection.LOCAL_TO_CLOUD,
                        message = formatFriendlyFailureMessage(e, SignInSyncDirection.LOCAL_TO_CLOUD, authExpired),
                        preservedBothDatasets = true,
                        canRetry = !authExpired,
                        summary = summary,
                        isReplacingExistingBackup = isReplacingExistingBackup
                    )
                }
            } finally {
                operationInFlight.set(false)
            }
        }
    }

    private fun verifyActiveAccountOrAbort(expectedUid: String): Boolean {
        val currentUid = backend.getCurrentUid()
        if (currentUid.isNullOrBlank() || currentUid != expectedUid) {
            Log.w(TAG, "Account changed or signed out during workflow (expected=$expectedUid, current=$currentUid). Aborting safely.")
            operationInFlight.set(false)
            activeWorkflowUid = null
            cachedValidInspection = null
            journal.clearAllForUid(expectedUid)
            _state.value = SignInSyncWorkflowState.Idle
            return false
        }
        return true
    }

    private fun isAuthExpirationError(error: Throwable): Boolean {
        val msg = error.message.orEmpty()
        return msg.contains("UNAUTHENTICATED", ignoreCase = true) ||
            msg.contains("PERMISSION_DENIED", ignoreCase = true) ||
            msg.contains("token has expired", ignoreCase = true) ||
            msg.contains("session expired", ignoreCase = true) ||
            msg.contains("user-token-expired", ignoreCase = true) ||
            msg.contains("auth expired", ignoreCase = true)
    }

    private fun formatFriendlyFailureMessage(
        error: Throwable,
        direction: SignInSyncDirection,
        isAuthExpired: Boolean
    ): String {
        if (isAuthExpired) {
            return "Your authentication session expired. Please sign in again. Both your local data and existing cloud backup were preserved."
        }
        val raw = error.localizedMessage?.takeIf { it.isNotBlank() }
        return when (direction) {
            SignInSyncDirection.CLOUD_TO_LOCAL ->
                raw ?: "Cloud restore failed due to a connection or validation issue. Your current local data was left unchanged."
            SignInSyncDirection.LOCAL_TO_CLOUD ->
                raw ?: "Cloud backup failed before completion. Your current local data and any previous cloud backup remain intact."
        }
    }
}
