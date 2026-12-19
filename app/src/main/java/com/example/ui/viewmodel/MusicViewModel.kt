package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.FolderInfo
import com.example.data.model.Lyrics
import com.example.data.model.Playlist
import com.example.data.model.Song
import com.example.data.model.WrappedData
import com.example.data.repository.MusicRepository
import com.example.scanner.LibraryScanner
import com.example.scanner.ScanProgress
import com.example.service.LyricsFetcher
import com.example.service.PlaybackManager
import com.example.service.PlaybackState
import com.example.service.SleepTimerManager
import com.example.service.SleepTimerState
import com.example.ui.components.NavTab
import com.example.util.TransliterationUtil
import com.example.auth.AuthManager
import com.example.auth.UserAccount
import com.example.auth.AuthUiState
import com.example.auth.PasswordResetUiState
import com.example.auth.GoogleSignInCancelledException
import com.example.jam.JamFeatureController
import com.example.jam.JamRepository
import android.app.Activity
import android.net.Uri
import androidx.compose.material.icons.filled.Tv
import com.example.service.transcription.AudioTranscribeMode
import com.example.service.transcription.TranscribeLanguage
import com.example.service.transcription.GeminiLyricsService
import com.example.service.transcription.LyricsTranslationCache
import com.example.service.transcription.AudioRecordHelper
import com.example.service.transcription.SecureApiKeyStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MusicViewModel(application: Application) : AndroidViewModel(application) {

    val preferences: UserPreferencesRepository = UserPreferencesRepository.getInstance(application)
    private val db = AppDatabase.getInstance(application)
    private val scanner = LibraryScanner.getInstance(application, db.songDao(), db.folderDao())
    val repository = MusicRepository(
        db.songDao(),
        db.folderDao(),
        db.playlistDao(),
        db.historyDao(),
        db.lyricsDao(),
        db.recentSearchDao(),
        db.smartPlaylistDao(),
        scanner,
        com.example.data.local.SmartPlaylistMetadataStore.getInstance(application),
        previousQueueDao = db.previousQueueDao()
    )
    val authManager: AuthManager = AuthManager.getInstance(application)
    val cloudSyncRepository: com.example.data.sync.CloudSyncRepository = com.example.data.sync.CloudSyncRepository.getInstance(
        context = application,
        songDao = db.songDao(),
        playlistDao = db.playlistDao(),
        historyDao = db.historyDao(),
        smartPlaylistDao = db.smartPlaylistDao(),
        userPreferences = preferences,
        folderDao = db.folderDao(),
        recentSearchDao = db.recentSearchDao(),
        appDatabase = db
    )

    val syncStatus: StateFlow<com.example.data.sync.SyncStatus> = cloudSyncRepository.syncStatus
    val backupStatus: StateFlow<com.example.data.sync.BackupStatus> = cloudSyncRepository.backupStatus
    val lastSyncedTimestamp: StateFlow<Long> = cloudSyncRepository.lastSyncedTimestamp
    val lastBackupTimestamp: StateFlow<Long> = cloudSyncRepository.lastBackupTimestamp
    val signInSyncWorkflowState: StateFlow<com.example.data.sync.SignInSyncWorkflowState> =
        cloudSyncRepository.signInSyncState

    val automaticBackupEnabled: StateFlow<Boolean> = preferences.automaticBackupEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutomaticBackupEnabledSync())

    val backupFrequency: StateFlow<com.example.data.sync.BackupFrequency> = preferences.backupFrequency
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getBackupFrequencySync())

    fun triggerCloudSync() {
        cloudSyncRepository.performSyncNow()
    }

    fun triggerBackupNow() {
        cloudSyncRepository.triggerBackupNow()
    }

    fun onSignInSyncFirstYes() = cloudSyncRepository.signInSyncCoordinator.onFirstDialogYesSync()
    fun onSignInSyncFirstNo() = cloudSyncRepository.signInSyncCoordinator.onFirstDialogNoDontSync()
    fun onSignInSyncSecondRethink() = cloudSyncRepository.signInSyncCoordinator.onSecondDialogRethink()
    fun onSignInSyncSecondProceed() = cloudSyncRepository.signInSyncCoordinator.onSecondDialogProceed()
    fun onSignInSyncSecondCancel() = cloudSyncRepository.signInSyncCoordinator.onSecondDialogCancel()
    fun onSignInSyncThirdYesCancel() = cloudSyncRepository.signInSyncCoordinator.onThirdDialogYesCancelSync()
    fun onSignInSyncThirdNoGoBack() = cloudSyncRepository.signInSyncCoordinator.onThirdDialogNoGoBack()
    fun onSignInSyncFourthRethink() = cloudSyncRepository.signInSyncCoordinator.onFourthDialogRethink()
    fun onSignInSyncFourthNo() = cloudSyncRepository.signInSyncCoordinator.onFourthDialogNo()
    fun onSignInSyncFourthYesReplace() = cloudSyncRepository.signInSyncCoordinator.onFourthDialogYesReplaceBackup()
    fun onSignInSyncRetry() = cloudSyncRepository.signInSyncCoordinator.onRetryFailedOperation()
    fun onSignInSyncReturnToFirst() = cloudSyncRepository.signInSyncCoordinator.onReturnToFirstDialogFromFailure()
    fun onSignInSyncDismissFailure() = cloudSyncRepository.signInSyncCoordinator.onDismissFailureKeepLocal()
    fun onSignInSyncDismissCompleted() = cloudSyncRepository.signInSyncCoordinator.dismissCompletedBanner()

    fun setAutomaticBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setAutomaticBackupEnabled(enabled)
                val freq = preferences.getBackupFrequencySync()
                com.example.data.sync.AutoBackupWorker.scheduleOrUpdate(getApplication(), freq, enabled)
            }
        }
    }

    fun setBackupFrequency(frequency: com.example.data.sync.BackupFrequency) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setBackupFrequency(frequency)
                val isEnabled = preferences.getAutomaticBackupEnabledSync()
                com.example.data.sync.AutoBackupWorker.scheduleOrUpdate(getApplication(), frequency, isEnabled)
            }
        }
    }

    val userAccount: StateFlow<UserAccount?> = authManager.userAccountFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val appUpdateRepository: com.example.update.AppUpdateRepository =
        com.example.update.AppUpdateRepository.getInstance(application)

    val updateCheckResult: StateFlow<com.example.update.UpdateCheckResult> =
        appUpdateRepository.updateState

    val forceShowUpdateDialog = MutableStateFlow(false)

    val updateNotificationsEnabled: StateFlow<Boolean> = preferences.updateNotificationsEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getUpdateNotificationsEnabledSync())

    private val hasPostedAppOpenUpdateReminder = java.util.concurrent.atomic.AtomicBoolean(false)

    fun checkForUpdates(isManual: Boolean = false) {
        if (isManual) {
            forceShowUpdateDialog.value = true
        }
        viewModelScope.launch {
            val result = appUpdateRepository.checkForUpdates(isManual)
            if (!isManual && result is com.example.update.UpdateCheckResult.UpdateAvailable) {
                if (hasPostedAppOpenUpdateReminder.compareAndSet(false, true)) {
                    com.example.service.notification.OffGridFirebaseMessagingService
                        .showAppOpenUpdateReminderNotification(getApplication(), result.release)
                }
            }
        }
    }

    fun onAppReopenedFromBackground() {
        hasPostedAppOpenUpdateReminder.set(false)
        refreshThemeScheduleClock()
        appUpdateRepository.onAppEnteredForegroundFromBackground()
        checkForUpdates(isManual = false)
    }

    fun reopenOrCheckForUpdates() {
        forceShowUpdateDialog.value = true
        viewModelScope.launch {
            appUpdateRepository.reopenOrCheckForUpdates()
        }
    }

    fun onUpdateNotificationTapped(
        releaseTag: String,
        title: String,
        notes: String,
        releaseUrl: String,
        apkUrl: String? = null
    ) {
        forceShowUpdateDialog.value = true
        val populated = appUpdateRepository.onRemoteReleaseNotification(
            tagName = releaseTag,
            title = title,
            notes = notes,
            releaseUrl = releaseUrl,
            apkUrl = apkUrl,
            forceShowDialog = true
        )
        viewModelScope.launch {
            if (!populated || notes.isBlank()) {
                appUpdateRepository.checkForUpdates(isManual = true)
            }
        }
    }

    fun dismissUpdate(tagName: String) {
        forceShowUpdateDialog.value = false
        viewModelScope.launch {
            appUpdateRepository.dismissRelease(tagName)
        }
    }

    fun setUpdateNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setUpdateNotificationsEnabled(enabled)
            appUpdateRepository.syncTopicSubscription(enabled)
        }
    }

    val skipAuthPrompt: StateFlow<Boolean> = preferences.skipAuthPrompt
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val customDisplayName: StateFlow<String?> = preferences.customDisplayName
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val customAvatarUri: StateFlow<String?> = preferences.customAvatarUri
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // User-facing display name with fallback to Firebase displayName or email prefix or Guest.
    val effectiveDisplayName: StateFlow<String> = combine(userAccount, customDisplayName) { account, customName ->
        if (account == null) {
            "Music Lover"
        } else {
            customName?.takeIf { it.isNotBlank() }
                ?: account.displayName?.takeIf { it.isNotBlank() }
                ?: account.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
                ?: "Music Lover"
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "Music Lover")

    val authUiState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val showAuthScreen = MutableStateFlow(false)
    val showAccountScreen = MutableStateFlow(false)
    val showPreviousQueues = MutableStateFlow(false)

    private var passwordResetJob: kotlinx.coroutines.Job? = null
    val passwordResetState = MutableStateFlow<PasswordResetUiState>(PasswordResetUiState.Idle)

    fun resetAuthUiState() {
        authUiState.value = AuthUiState.Idle
    }

    fun resetPasswordResetState() {
        passwordResetJob?.cancel()
        passwordResetJob = null
        passwordResetState.value = PasswordResetUiState.Idle
    }

    fun openAuthScreen() {
        authUiState.value = AuthUiState.Idle
        showAuthScreen.value = true
    }

    fun closeAuthScreen() {
        if (authManager.currentUser == null) jamController?.cancelPendingAction()
        showAuthScreen.value = false
        authUiState.value = AuthUiState.Idle
    }

    fun openAccountScreen() {
        showAccountScreen.value = true
    }

    fun closeAccountScreen() {
        showAccountScreen.value = false
    }

    fun openPreviousQueues() {
        showPreviousQueues.value = true
    }

    fun closePreviousQueues() {
        showPreviousQueues.value = false
    }

    fun continueWithoutSignUp() {
        jamController?.cancelPendingAction()
        viewModelScope.launch {
            preferences.setSkipAuthPrompt(true)
            showAuthScreen.value = false
            authUiState.value = AuthUiState.Idle
        }
    }

    fun signInWithGoogle(activity: Activity) {
        // Keep the existing auth surface visible so cancellation and sign-in errors are shown
        // when Google sign-in is started from the signed-out Cloud & Sync overlay.
        showAuthScreen.value = true
        authUiState.value = AuthUiState.Idle
        viewModelScope.launch {
            authUiState.value = AuthUiState.Loading
            cloudSyncRepository.beginInteractiveSignIn()
            val result = authManager.signInWithGoogle(activity)
            result.fold(
                onSuccess = { account ->
                    if (!account.displayName.isNullOrBlank() && customDisplayName.value.isNullOrBlank()) {
                        preferences.setCustomDisplayName(account.displayName)
                    }
                    if (!account.photoUrl.isNullOrBlank() && customAvatarUri.value.isNullOrBlank()) {
                        preferences.setCustomAvatarUri(account.photoUrl)
                    }
                    preferences.setSkipAuthPrompt(true)
                    authUiState.value = AuthUiState.Success("Signed in successfully with Google")
                    showAuthScreen.value = false
                    cloudSyncRepository.onSuccessfulSignIn(account.uid, isNewAccount = account.isNewUser)
                },
                onFailure = { error ->
                    cloudSyncRepository.endInteractiveSignIn()
                    if (error is GoogleSignInCancelledException ||
                        error.message?.contains("cancelled", ignoreCase = true) == true ||
                        error.message?.contains("canceled", ignoreCase = true) == true) {
                        authUiState.value = AuthUiState.Idle
                    } else {
                        authUiState.value = AuthUiState.Error(error.message ?: "Google sign-in failed")
                    }
                }
            )
        }
    }

    fun signInWithEmail(email: String, pass: String) {
        if (email.isBlank() || pass.isBlank()) {
            authUiState.value = AuthUiState.Error("Please enter both email and password")
            return
        }
        viewModelScope.launch {
            authUiState.value = AuthUiState.Loading
            cloudSyncRepository.beginInteractiveSignIn()
            val result = authManager.signInWithEmail(email, pass)
            result.fold(
                onSuccess = { account ->
                    if (!account.displayName.isNullOrBlank() && customDisplayName.value.isNullOrBlank()) {
                        preferences.setCustomDisplayName(account.displayName)
                    }
                    if (!account.photoUrl.isNullOrBlank() && customAvatarUri.value.isNullOrBlank()) {
                        preferences.setCustomAvatarUri(account.photoUrl)
                    }
                    preferences.setSkipAuthPrompt(true)
                    authUiState.value = AuthUiState.Success("Signed in successfully")
                    showAuthScreen.value = false
                    cloudSyncRepository.onSuccessfulSignIn(account.uid, isNewAccount = account.isNewUser)
                },
                onFailure = { error ->
                    cloudSyncRepository.endInteractiveSignIn()
                    authUiState.value = AuthUiState.Error(error.message ?: "Sign in failed")
                }
            )
        }
    }

    fun signUpWithEmail(email: String, pass: String, displayName: String?) {
        if (email.isBlank() || pass.isBlank()) {
            authUiState.value = AuthUiState.Error("Please enter both email and password")
            return
        }
        if (pass.length < 6) {
            authUiState.value = AuthUiState.Error("Password must be at least 6 characters")
            return
        }
        viewModelScope.launch {
            authUiState.value = AuthUiState.Loading
            cloudSyncRepository.beginInteractiveSignIn()
            val result = authManager.signUpWithEmail(email, pass, displayName)
            result.fold(
                onSuccess = { account ->
                    if (!displayName.isNullOrBlank()) {
                        preferences.setCustomDisplayName(displayName.trim())
                    }
                    preferences.setSkipAuthPrompt(true)
                    authUiState.value = AuthUiState.Success("Account created successfully")
                    showAuthScreen.value = false
                    cloudSyncRepository.onSuccessfulSignIn(account.uid, isNewAccount = true)
                },
                onFailure = { error ->
                    cloudSyncRepository.endInteractiveSignIn()
                    authUiState.value = AuthUiState.Error(error.message ?: "Sign up failed")
                }
            )
        }
    }

    fun sendPasswordReset(email: String, onDone: ((Boolean, String) -> Unit)? = null) {
        val currentState = passwordResetState.value
        if (currentState is PasswordResetUiState.Sending || currentState is PasswordResetUiState.SentCooldown) {
            onDone?.invoke(false, "Please wait for cooldown to finish before requesting another email.")
            return
        }

        val trimmedEmail = email.trim()
        if (trimmedEmail.isBlank() || !android.util.Patterns.EMAIL_ADDRESS.matcher(trimmedEmail).matches()) {
            val errorMsg = "Please enter a valid email address."
            passwordResetState.value = PasswordResetUiState.Error(errorMsg)
            onDone?.invoke(false, errorMsg)
            return
        }

        passwordResetJob?.cancel()
        passwordResetJob = viewModelScope.launch {
            passwordResetState.value = PasswordResetUiState.Sending
            val result = authManager.sendPasswordReset(trimmedEmail)
            result.fold(
                onSuccess = {
                    val successMsg = "Password reset email sent.\nCheck your inbox and spam folder.\nYou can request another email in 60 seconds."
                    onDone?.invoke(true, successMsg)
                    for (remaining in 60 downTo 1) {
                        passwordResetState.value = PasswordResetUiState.SentCooldown(
                            secondsRemaining = remaining,
                            message = successMsg
                        )
                        kotlinx.coroutines.delay(1000L)
                    }
                    passwordResetState.value = PasswordResetUiState.ReadyToResend(
                        message = "Password reset email sent.\nDidn't receive it? You can now request another email."
                    )
                },
                onFailure = { error ->
                    val errorMsg = error.message ?: "Failed to send reset email. Please try again."
                    passwordResetState.value = PasswordResetUiState.Error(errorMsg)
                    onDone?.invoke(false, errorMsg)
                }
            )
        }
    }

    fun updateUserDisplayName(newName: String) {
        viewModelScope.launch {
            preferences.setCustomDisplayName(newName.trim())
            if (userAccount.value != null) {
                authManager.updateDisplayName(newName.trim())
            }
        }
    }

    fun updateProfileAvatar(uri: String?) {
        viewModelScope.launch {
            preferences.setCustomAvatarUri(uri)
            if (userAccount.value != null && uri != null) {
                try {
                    authManager.updatePhotoUrl(Uri.parse(uri))
                } catch (_: Exception) {}
            }
        }
    }

    fun signOut(onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            jamController?.leaveBeforeSignOut()
            com.example.service.notification.OffGridFirebaseMessagingService.cancelJamNotification(getApplication())
            cloudSyncRepository.onAuthStateChanged(null)
            authManager.signOut()
            preferences.resetAccountSpecificData()
            showAccountScreen.value = false
            onComplete()
        }
    }

    val playbackManager: PlaybackManager = PlaybackManager.getInstance(application)
    val sleepTimerManager: SleepTimerManager = playbackManager.sleepTimerManager
    val lyricsFetcher: LyricsFetcher = LyricsFetcher(db.lyricsDao(), application)
    val audioRouteManager: com.example.util.AudioRouteManager = com.example.util.AudioRouteManager(application)
    val availableAudioDevices: StateFlow<List<com.example.util.AudioRouteDevice>> = audioRouteManager.availableDevices

    val castManager: com.example.cast.CastManager = com.example.cast.CastManager.getInstance(application)
    val castSessionState: StateFlow<com.example.cast.CastSessionState> = castManager.sessionState
    val currentAudioRoute: StateFlow<com.example.util.AudioRouteInfo> = combine(
        audioRouteManager.currentRoute,
        castSessionState
    ) { route, cast ->
        if (cast.isActiveSession) {
            com.example.util.AudioRouteInfo(
                name = "Playing in TV",
                type = com.example.util.AudioDeviceType.TV_CAST,
                icon = androidx.compose.material.icons.Icons.Default.Tv,
                deviceId = cast.connectedDevice?.id
            )
        } else {
            route
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, audioRouteManager.currentRoute.value)
    val showCastSheet = MutableStateFlow(false)
    val openCastSheetInHelpMode = MutableStateFlow(false)

    fun openCastSheet(showHelpDirectly: Boolean = false) {
        openCastSheetInHelpMode.value = showHelpDirectly
        showCastSheet.value = true
    }

    fun closeCastSheet() {
        showCastSheet.value = false
        openCastSheetInHelpMode.value = false
    }

    fun startCastDiscovery() = castManager.startDiscovery()
    fun stopCastDiscovery() = castManager.stopDiscovery()

    fun connectCastDevice(device: com.example.cast.CastDevice) {
        val currentState = playbackState.value
        val activeSong = currentState.currentSong
        val startPos = playbackPositionMs.value.takeIf { it > 0L } ?: currentState.positionMs
        // Synchronously silence local speaker/headphone audio before connecting so playback never splits
        playbackManager.pauseLocalSilentlyForCast()
        castManager.connectAndCast(device = device, song = activeSong, startPositionMs = startPos)
    }

    fun disconnectCastDevice() = castManager.disconnect()
    fun setRemoteCastVolume(volume01: Float) = castManager.setRemoteVolume(volume01)
    fun setTvLyricsEnabled(enabled: Boolean) = castManager.setTvLyricsEnabled(enabled)

    fun quickPlayOnCast() {
        val candidate = playbackState.value.currentSong
            ?: recentlyPlayedSongs.value.firstOrNull()
            ?: allSongs.value.firstOrNull()
            ?: return
        playSong(candidate)
    }

    fun launchSystemCastSettings(context: android.content.Context) = castManager.launchSystemCastSettings(context)
    fun launchWifiSettings(context: android.content.Context) = castManager.launchWifiSettings(context)
    fun launchBluetoothSettings(context: android.content.Context) = castManager.launchBluetoothSettings(context)

    fun selectAudioRoute(device: com.example.util.AudioRouteDevice) {
        // Audio output is locked to TV while actively casting
        if (castSessionState.value.isActiveSession) return
        audioRouteManager.selectRoute(device)
    }
    fun launchSystemOutputSwitcher(context: android.content.Context) {
        if (castSessionState.value.isActiveSession) return
        audioRouteManager.launchSystemOutputSwitcher(context)
    }

    // UI Navigation State
    val selectedTab = MutableStateFlow(NavTab.HOME)
    private val tabHistory = java.util.ArrayDeque<NavTab>()

    fun navigateToTab(tab: NavTab) {
        val current = selectedTab.value
        if (current != tab) {
            tabHistory.remove(tab)
            tabHistory.addLast(current)
            selectedTab.value = tab
        }
    }

    fun navigateBackTab(): Boolean {
        while (tabHistory.isNotEmpty()) {
            val prev = tabHistory.removeLast()
            if (prev != selectedTab.value) {
                selectedTab.value = prev
                return true
            }
        }
        if (selectedTab.value != NavTab.HOME) {
            selectedTab.value = NavTab.HOME
            return true
        }
        return false
    }

    val settingsTargetSection = MutableStateFlow<String?>(null)
    val showNowPlaying = MutableStateFlow(false)
    val searchTabQuery = MutableStateFlow("")
    val librarySearchQuery = MutableStateFlow("")
    val searchQuery: MutableStateFlow<String> get() = searchTabQuery
    val selectedPlaylist = MutableStateFlow<Playlist?>(null)
    val selectedSmartPlaylist = MutableStateFlow<com.example.data.model.SmartPlaylist?>(null)
    val showSplash = MutableStateFlow(true)

    fun openSettings(section: String? = null) {
        settingsTargetSection.value = section
        navigateToTab(NavTab.SETTINGS)
    }

    fun dismissSplash() {
        showSplash.value = false
    }

    // Data Flows
    val ignoreAudioDuration: StateFlow<Int> = preferences.ignoreAudioDuration
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getIgnoreAudioDurationSync())

    val maxSongDuration: StateFlow<Int> = preferences.maxSongDuration
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMaxSongDurationSync())

    val fullDeviceScan: StateFlow<Boolean> = preferences.fullDeviceScan
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFullDeviceScanSync())

    val storeIndexedSongsLocally: StateFlow<Boolean> = preferences.storeIndexedSongsLocally
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getStoreIndexedSongsLocallySync())

    val localSongSyncProgress: StateFlow<com.example.data.repository.LocalSongSyncProgress> = repository.localSongSyncProgress
    private var localSongSyncJob: kotlinx.coroutines.Job? = null

    val allSongs: StateFlow<List<Song>> = kotlinx.coroutines.flow.combine(repository.allSongs, ignoreAudioDuration, maxSongDuration) { list, minSec, maxSec ->
        list.filter {
            val durSec = (it.durationMs / 1000L).toInt()
            val minPass = minSec <= 0 || durSec >= minSec
            val maxPass = maxSec >= 300 || durSec <= maxSec
            minPass && maxPass
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val jamController: JamFeatureController? = com.example.util.FirebaseInitializer.getFirestore(application)?.let { firestore ->
        JamFeatureController(
            context = application.applicationContext,
            scope = viewModelScope,
            repository = JamRepository(
                firestore = firestore,
                authManager = authManager,
                inviteHost = com.example.BuildConfig.JAM_INVITE_HOST
            ),
            authManager = authManager,
            playbackManager = playbackManager,
            allSongs = allSongs,
            userAccount = userAccount,
            displayName = effectiveDisplayName
        )
    }

    val favoriteSongs: StateFlow<List<Song>> = kotlinx.coroutines.flow.combine(repository.favoriteSongs, ignoreAudioDuration, maxSongDuration) { list, minSec, maxSec ->
        list.filter {
            val durSec = (it.durationMs / 1000L).toInt()
            val minPass = minSec <= 0 || durSec >= minSec
            val maxPass = maxSec >= 300 || durSec <= maxSec
            minPass && maxPass
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recentlyAddedSongs: StateFlow<List<Song>> = kotlinx.coroutines.flow.combine(repository.recentlyAddedSongs, ignoreAudioDuration, maxSongDuration) { list, minSec, maxSec ->
        list.filter {
            val durSec = (it.durationMs / 1000L).toInt()
            val minPass = minSec <= 0 || durSec >= minSec
            val maxPass = maxSec >= 300 || durSec <= maxSec
            minPass && maxPass
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recentlyPlayedSongs: StateFlow<List<Song>> = kotlinx.coroutines.flow.combine(repository.recentlyPlayedSongs, ignoreAudioDuration, maxSongDuration) { list, minSec, maxSec ->
        list.filter {
            val durSec = (it.durationMs / 1000L).toInt()
            val minPass = minSec <= 0 || durSec >= minSec
            val maxPass = maxSec >= 300 || durSec <= maxSec
            minPass && maxPass
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val mostPlayedSongs: StateFlow<List<Song>> = kotlinx.coroutines.flow.combine(repository.mostPlayedSongs, ignoreAudioDuration, maxSongDuration) { list, minSec, maxSec ->
        list.filter {
            val durSec = (it.durationMs / 1000L).toInt()
            val minPass = minSec <= 0 || durSec >= minSec
            val maxPass = maxSec >= 300 || durSec <= maxSec
            minPass && maxPass
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val allFolders: StateFlow<List<FolderInfo>> = repository.allFolders.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    private val _optimisticPlaylistOrderIds = MutableStateFlow<List<Long>?>(null)

    val allPlaylists: StateFlow<List<Playlist>> = combine(
        repository.allPlaylists,
        preferences.playlistCustomOrder,
        _optimisticPlaylistOrderIds
    ) { playlists, persistedOrderIds, optimisticIds ->
        val orderIds = optimisticIds ?: persistedOrderIds
        if (orderIds.isEmpty() || playlists.size <= 1) {
            playlists
        } else {
            val rankMap = orderIds.withIndex().associate { (index, id) -> id to index }
            val ordered = playlists.filter { rankMap.containsKey(it.id) }
                .sortedBy { rankMap[it.id] ?: Int.MAX_VALUE }
            val remaining = playlists.filterNot { rankMap.containsKey(it.id) }
            ordered + remaining
        }
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun reorderPlaylists(newOrder: List<Playlist>) {
        val ids = newOrder.map { it.id }.distinct()
        _optimisticPlaylistOrderIds.value = ids
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setPlaylistCustomOrder(ids)
            }
        }
    }

    val mostPlayedPlaylists: StateFlow<List<Playlist>> = repository.mostPlayedPlaylists.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val smartPlaylists: StateFlow<List<com.example.data.model.SmartPlaylist>> = repository.smartPlaylists
        .onEach { latestList ->
            val current = selectedSmartPlaylist.value
            if (current != null) {
                val refreshed = latestList.firstOrNull { it.id == current.id }
                    ?: latestList.firstOrNull {
                        it.name.equals(current.name, ignoreCase = true) && it.createdAt == current.createdAt
                    }
                if (refreshed != null && refreshed != current) {
                    selectedSmartPlaylist.value = refreshed
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recentSearches: StateFlow<List<String>> = repository.recentSearches.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val scanProgress: StateFlow<ScanProgress> = repository.scanProgress.stateIn(viewModelScope, SharingStarted.Lazily, ScanProgress())
    val playbackState: StateFlow<PlaybackState> = playbackManager.playbackState
    val playbackPositionMs: StateFlow<Long> = playbackManager.playbackPositionMs
    val sleepTimerState: StateFlow<SleepTimerState> = sleepTimerManager.state
    val previousQueues: StateFlow<List<com.example.data.local.PreviousQueueSnapshot>> =
        repository.previousQueues.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    private val _isOnboardingCompleted = MutableStateFlow(preferences.isOnboardingCompletedSync())
    val isOnboardingCompleted: StateFlow<Boolean> = _isOnboardingCompleted.asStateFlow()
    @Volatile
    private var useInjectedClockForTesting = false
    private val _scheduleClock = MutableStateFlow(com.example.ui.theme.ThemeScheduleHelper.clockFromCalendar())
    private var timeChangeReceiverRegistered = false
    private val themeScheduleTimeChangeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            refreshThemeScheduleClock()
        }
    }

    val manualThemeMode: StateFlow<String> = preferences.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getThemeModeSync())
    val themeScheduleConfig: StateFlow<com.example.ui.theme.ThemeScheduleConfig> = preferences.themeScheduleConfig
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getThemeScheduleConfigSync())
    private val themeScheduleSuppressedWindowKey: StateFlow<String?> = preferences.themeScheduleSuppressedWindowKey
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getThemeScheduleSuppressedWindowKeySync())

    val themeScheduleEvaluation: StateFlow<com.example.ui.theme.ThemeScheduleEvaluation> = combine(
        manualThemeMode,
        themeScheduleConfig,
        _scheduleClock,
        themeScheduleSuppressedWindowKey
    ) { manualMode, config, clock, suppressedKey ->
        com.example.ui.theme.ThemeScheduleHelper.evaluateSchedule(
            manualThemeMode = manualMode,
            config = config,
            clock = clock,
            suppressedWindowKey = suppressedKey
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        com.example.ui.theme.ThemeScheduleHelper.evaluateSchedule(
            manualThemeMode = preferences.getThemeModeSync(),
            config = preferences.getThemeScheduleConfigSync(),
            clock = _scheduleClock.value,
            suppressedWindowKey = preferences.getThemeScheduleSuppressedWindowKeySync()
        )
    )

    val themeMode: StateFlow<String> = themeScheduleEvaluation
        .map { it.effectiveThemeMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, themeScheduleEvaluation.value.effectiveThemeMode)

    private val rawUiTheme: StateFlow<String> = preferences.uiTheme
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getUiThemeSync())

    val uiTheme: StateFlow<String> = combine(
        rawUiTheme,
        themeMode
    ) { savedUiTheme, effectiveMode ->
        com.example.ui.theme.ThemeScheduleHelper.resolveEffectiveUiTheme(
            savedUiThemeId = savedUiTheme,
            effectiveThemeMode = effectiveMode
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        com.example.ui.theme.ThemeScheduleHelper.resolveEffectiveUiTheme(
            savedUiThemeId = preferences.getUiThemeSync(),
            effectiveThemeMode = themeScheduleEvaluation.value.effectiveThemeMode
        )
    )
    val homeScreenLayout: StateFlow<String> = preferences.homeScreenLayout.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getHomeScreenLayoutSync())
    val nowPlayingLayout: StateFlow<String> = preferences.nowPlayingLayout.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getNowPlayingLayoutSync())
    val playlistsLayout: StateFlow<String> = preferences.playlistsLayout.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getPlaylistsLayoutSync())
    val lyricsLayout: StateFlow<String> = preferences.lyricsLayout.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getLyricsLayoutSync())
    val showNowPlayingVolumeBar: StateFlow<Boolean> = preferences.showNowPlayingVolumeBar.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowNowPlayingVolumeBarSync())
    val showAdvancedSongInfo: StateFlow<Boolean> = preferences.showAdvancedSongInfo.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowAdvancedSongInfoSync())
    val showCurrentLyricLineInNowPlaying: StateFlow<Boolean> = preferences.showCurrentLyricLineInNowPlaying.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowCurrentLyricLineInNowPlayingSync())
    val showNowPlayingSeekButtons: StateFlow<Boolean> = preferences.showNowPlayingSeekButtons.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowNowPlayingSeekButtonsSync())
    val nowPlayingBackwardSeconds: StateFlow<Int> = preferences.nowPlayingBackwardSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getNowPlayingBackwardSecondsSync())
    val nowPlayingForwardSeconds: StateFlow<Int> = preferences.nowPlayingForwardSeconds.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getNowPlayingForwardSecondsSync())
    val librarySortOption: StateFlow<String> = preferences.librarySortOption.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getLibrarySortOptionSync())
    val librarySortAscending: StateFlow<Boolean> = preferences.librarySortAscending.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getLibrarySortAscendingSync())
    val playlistViewMode: StateFlow<String> = preferences.playlistViewMode.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getPlaylistViewModeSync())
    val waveformStyle: StateFlow<String> = preferences.waveformStyle.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getWaveformStyleSync())
    val isWaveformUserOverridden: StateFlow<Boolean> = preferences.isWaveformUserOverridden.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        preferences.isWaveformUserOverriddenSync()
    )
    val accentColorPreset: StateFlow<String> = preferences.accentColorPreset.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAccentColorPresetSync())
    val customAccentColor: StateFlow<Int> = preferences.customAccentColor.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCustomAccentColorSync())
    val isDynamicArtworkTheme: StateFlow<Boolean> = preferences.isDynamicArtworkTheme.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getDynamicArtworkThemeSync())
    val useDarkColors: StateFlow<Boolean> = preferences.useDarkColors.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getUseDarkColorsSync())
    val isGradientEffect: StateFlow<Boolean> = preferences.isGradientEffect.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getGradientEffectSync())
    val isDoubleToneGradient: StateFlow<Boolean> = preferences.isDoubleToneGradient.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getDoubleToneGradientSync())
    val isGlassEffect: StateFlow<Boolean> = preferences.isGlassEffect.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getGlassEffectSync())
    val isGradientGlassEffect: StateFlow<Boolean> = preferences.isGradientGlassEffect.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getGradientGlassEffectSync())

    fun setUseDarkColors(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setUseDarkColors(enabled)
        }
    }

    fun setGradientEffect(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setGradientEffect(enabled)
        }
    }

    fun setDoubleToneGradient(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setDoubleToneGradient(enabled)
        }
    }

    fun setGlassEffect(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setGlassEffect(enabled)
        }
    }

    fun setGradientGlassEffect(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setGradientGlassEffect(enabled)
        }
    }

    private val _dynamicArtworkColor = MutableStateFlow<androidx.compose.ui.graphics.Color?>(null)
    val dynamicArtworkColor: StateFlow<androidx.compose.ui.graphics.Color?> = _dynamicArtworkColor.asStateFlow()

    private val _dynamicArtworkDualColors = MutableStateFlow<Pair<androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color>?>(null)
    val dynamicArtworkDualColors: StateFlow<Pair<androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color>?> = _dynamicArtworkDualColors.asStateFlow()

    val cornerRadiusDp: StateFlow<Int> = preferences.cornerRadiusDp.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCornerRadiusDpSync())
    val fontSizeScale: StateFlow<String> = preferences.fontSizeScale.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFontSizeScaleSync())
    val artworkSize: StateFlow<String> = preferences.artworkSize.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getArtworkSizeSync())
    val showArtist: StateFlow<Boolean> = preferences.showArtist.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowArtistSync())
    val showAlbum: StateFlow<Boolean> = preferences.showAlbum.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowAlbumSync())
    val showAudioOutput: StateFlow<Boolean> = preferences.showAudioOutput.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowAudioOutputSync())
    val showRemainingTime: StateFlow<Boolean> = preferences.showRemainingTime.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShowRemainingTimeSync())
    val miniPlayerStyle: StateFlow<String> = preferences.miniPlayerStyle.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerStyleSync())
    val miniPlayerShowPrevious: StateFlow<Boolean> = preferences.miniPlayerShowPrevious.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerShowPreviousSync())
    val miniPlayerShowNext: StateFlow<Boolean> = preferences.miniPlayerShowNext.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerShowNextSync())
    val miniPlayerShowFavorite: StateFlow<Boolean> = preferences.miniPlayerShowFavorite.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerShowFavoriteSync())
    val miniPlayerSwipeToSkip: StateFlow<Boolean> = preferences.miniPlayerSwipeToSkip.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerSwipeToSkipSync())
    val miniPlayerSwipeUpToOpen: StateFlow<Boolean> = preferences.miniPlayerSwipeUpToOpen.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerSwipeUpToOpenSync())
    val miniPlayerSwipeDownToDismiss: StateFlow<Boolean> = preferences.miniPlayerSwipeDownToDismiss.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerSwipeDownToDismissSync())
    val miniPlayerShowProgress: StateFlow<Boolean> = preferences.miniPlayerShowProgress.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerShowProgressSync())
    val miniPlayerCircularArt: StateFlow<Boolean> = preferences.miniPlayerCircularArt.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getMiniPlayerCircularArtSync())
    val gaplessPlayback: StateFlow<Boolean> = preferences.gaplessPlayback.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getGaplessPlaybackSync())
    val normalizeAudio: StateFlow<Boolean> = preferences.normalizeAudio.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getNormalizeAudioSync())
    val voiceBoost: StateFlow<Boolean> = preferences.voiceBoost.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getVoiceBoostSync())
    val normalizationStatus: StateFlow<com.example.service.NormalizationRuntimeStatus> = playbackManager.normalizationStatus
    val isEqualizerActive: StateFlow<Boolean> = playbackManager.isEqualizerActiveForNormalization

    private val _voiceBoostAutoDisabledMessage = MutableStateFlow<String?>(null)
    val voiceBoostAutoDisabledMessage: StateFlow<String?> = _voiceBoostAutoDisabledMessage.asStateFlow()

    fun dismissVoiceBoostAutoDisabledMessage() {
        _voiceBoostAutoDisabledMessage.value = null
    }
    val autoPlayOnHeadphoneConnection: StateFlow<Boolean> = preferences.autoPlayOnHeadphoneConnection.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutoPlayOnHeadphoneConnectionSync())
    val autoPlayOnAppStartup: StateFlow<Boolean> = preferences.autoPlayOnAppStartup.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutoPlayOnAppStartupSync())
    val addToQueuePosition: StateFlow<String> = preferences.addToQueuePosition.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAddToQueuePositionSync())
    val playlistAddSongPosition: StateFlow<String> = preferences.playlistAddSongPosition.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getPlaylistAddSongPositionSync())
    val crossfadeDurationSec: StateFlow<Int> = preferences.crossfadeDurationSec.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCrossfadeDurationSecSync())
    val lyricsAutoScroll: StateFlow<Boolean> = preferences.lyricsAutoScroll.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getLyricsAutoScrollSync())
    val lyricsFontSize: StateFlow<String> = preferences.lyricsFontSize.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getLyricsFontSizeSync())
    val notificationEnabled: StateFlow<Boolean> = preferences.notificationEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getNotificationEnabledSync())
    val pauseOnZeroVolume: StateFlow<Boolean> = preferences.pauseOnZeroVolume.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getPauseOnZeroVolumeSync())
    val autoResumeOnVolumeIncrease: StateFlow<Boolean> = preferences.autoResumeOnVolumeIncrease.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutoResumeOnVolumeIncreaseSync())
    val fadeInOutMs: StateFlow<Int> = preferences.fadeInOutMs.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFadeInMsSync())
    val fadeInMs: StateFlow<Int> = preferences.fadeInMs.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFadeInMsSync())
    val fadeOutMs: StateFlow<Int> = preferences.fadeOutMs.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFadeOutMsSync())
    val shakeToSkip: StateFlow<Boolean> = preferences.shakeToSkip.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getShakeToSkipSync())
    val keepScreenAwake: StateFlow<Boolean> = preferences.keepScreenAwake.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getKeepScreenAwakeSync())
    val audioBalance: StateFlow<Float> = preferences.audioBalance.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAudioBalanceSync())
    val equalizerPreset: StateFlow<String> = preferences.equalizerPreset.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getEqualizerPresetSync())
    val reduceVolumeOnNotification: StateFlow<Boolean> = preferences.reduceVolumeOnNotification.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getReduceVolumeOnNotificationSync())
    val autoPauseSystemAudio: StateFlow<Boolean> = preferences.autoPauseSystemAudio.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutoPauseSystemAudioSync())
    val playDuringCamera: StateFlow<Boolean> = preferences.playDuringCamera.stateIn(viewModelScope, SharingStarted.Eagerly, !preferences.getAutoPauseSystemAudioSync())
    val sleepTimerMode: StateFlow<String> = preferences.sleepTimerMode.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getSleepTimerModeSync())
    val sleepTimerFinishLastSong: StateFlow<Boolean> = preferences.sleepTimerFinishLastSong.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getSleepTimerFinishLastSongSync())
    val scrobbleThresholdType: StateFlow<String> = preferences.scrobbleThresholdType.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getScrobbleThresholdTypeSync())
    val scrobbleThresholdValue: StateFlow<Int> = preferences.scrobbleThresholdValue.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getScrobbleThresholdValueSync())
    val highRefreshRate: StateFlow<Boolean> = preferences.highRefreshRate.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getHighRefreshRateSync())
    val alwaysShuffleMode: StateFlow<Boolean> = preferences.alwaysShuffleMode.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAlwaysShuffleModeSync())
    val smartQueueEnabled: StateFlow<Boolean> = preferences.smartQueueEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getSmartQueueEnabledSync())
    val gesturePlaybackEnabled: StateFlow<Boolean> = preferences.gesturePlaybackEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getGesturePlaybackEnabledSync())
    val fetchOnlineArtworkHighRes: StateFlow<Boolean> = preferences.fetchOnlineArtworkHighRes.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getFetchOnlineArtworkHighResSync())
    val cacheLyricsEnabled: StateFlow<Boolean> = preferences.cacheLyricsEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCacheLyricsEnabledSync())
    val autoFetchLyricsEnabled: StateFlow<Boolean> = preferences.autoFetchLyricsEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAutoFetchLyricsEnabledSync())
    val cacheAlbumArtEnabled: StateFlow<Boolean> = preferences.cacheAlbumArtEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCacheAlbumArtEnabledSync())
    val cacheSongArtWorkEnabled: StateFlow<Boolean> = preferences.cacheSongArtWorkEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCacheSongArtWorkEnabledSync())
    val customEqBands: StateFlow<List<Float>> = preferences.customEqBands.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCustomEqBandsSync())
    val customBassBoost: StateFlow<Int> = preferences.customBassBoost.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCustomBassBoostSync())
    val customVirtualizer: StateFlow<Int> = preferences.customVirtualizer.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getCustomVirtualizerSync())
    val homeSections: StateFlow<List<String>> = preferences.homeSections.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        preferences.getHomeSectionsSync()
    )
    val customHomeFeedPresets: StateFlow<List<com.example.data.local.CustomHomeFeedPreset>> =
        preferences.customHomeFeedPresets.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            preferences.getCustomHomeFeedPresetsSync()
        )
    val displayScale: StateFlow<String> = preferences.displayScale.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getDisplayScaleSync())

    val bottomNavOrder: StateFlow<List<NavTab>> = preferences.bottomNavOrder
        .map { names ->
            val parsed = names.mapNotNull { key ->
                com.example.ui.components.DEFAULT_BOTTOM_NAV_TABS.find { it.name.equals(key, ignoreCase = true) }
            }.distinct().toMutableList()
            for (req in com.example.ui.components.DEFAULT_BOTTOM_NAV_TABS) {
                if (req !in parsed) parsed.add(req)
            }
            parsed.toList()
        }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            preferences.getBottomNavOrderSync().mapNotNull { key ->
                com.example.ui.components.DEFAULT_BOTTOM_NAV_TABS.find { it.name.equals(key, ignoreCase = true) }
            }.ifEmpty { com.example.ui.components.DEFAULT_BOTTOM_NAV_TABS }
        )

    fun setBottomNavOrder(tabs: List<NavTab>) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setBottomNavOrder(tabs.map { it.name })
        }
    }

    fun resetBottomNavOrder() = setBottomNavOrder(com.example.ui.components.DEFAULT_BOTTOM_NAV_TABS)

    val autoOpenSearchKeyboard: StateFlow<Boolean> = preferences.autoOpenSearchKeyboard.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        preferences.getAutoOpenSearchKeyboardSync()
    )

    fun setAutoOpenSearchKeyboard(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setAutoOpenSearchKeyboard(enabled)
        }
    }

    private val _speedDialSongs = MutableStateFlow<List<Song>>(emptyList())
    val speedDialSongs: StateFlow<List<Song>> = _speedDialSongs.asStateFlow()

    fun refreshSpeedDial() {
        val songs = allSongs.value
        if (songs.isEmpty()) return
        val targetCount = 10
        val currentIds = _speedDialSongs.value.mapTo(HashSet()) { it.id }
        val freshPool = songs.filter { it.id !in currentIds }
        val nextMix = when {
            freshPool.size >= targetCount -> freshPool.shuffled().take(targetCount)
            freshPool.isNotEmpty() -> {
                val remainder = songs.filter { it.id in currentIds }.shuffled().take((targetCount - freshPool.size).coerceAtLeast(0))
                (freshPool.shuffled() + remainder).take(targetCount)
            }
            else -> {
                var shuffled = songs.shuffled().take(targetCount)
                if (songs.size > 1 && shuffled.map { it.id } == _speedDialSongs.value.map { it.id }) {
                    shuffled = shuffled.drop(1) + shuffled.first()
                }
                shuffled
            }
        }
        _speedDialSongs.value = nextMix
    }

    fun setHomeSections(sections: List<String>) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setHomeSections(sections)
        }
    }

    fun saveCustomHomeFeedPreset(name: String, sections: List<String>) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.saveCustomHomeFeedPreset(name, sections)
        }
    }

    fun deleteCustomHomeFeedPreset(name: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.deleteCustomHomeFeedPreset(name)
        }
    }

    private val _lyricsCacheSize = MutableStateFlow("0.0 KB")
    val lyricsCacheSize: StateFlow<String> = _lyricsCacheSize.asStateFlow()

    private val _albumArtCacheSize = MutableStateFlow("0.0 KB")
    val albumArtCacheSize: StateFlow<String> = _albumArtCacheSize.asStateFlow()

    private val _songArtCacheSize = MutableStateFlow("0.0 KB")
    val songArtCacheSize: StateFlow<String> = _songArtCacheSize.asStateFlow()

    private val _totalCacheSize = MutableStateFlow("0.0 KB")
    val totalCacheSize: StateFlow<String> = _totalCacheSize.asStateFlow()

    val databaseStorageTier: StateFlow<String> = preferences.databaseStorageTier.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = preferences.getDatabaseStorageTierSync()
    )

    private val _databaseStorageStats = MutableStateFlow<com.example.data.local.DatabaseStorageStats?>(null)
    val databaseStorageStats: StateFlow<com.example.data.local.DatabaseStorageStats?> = _databaseStorageStats.asStateFlow()

    private val _isOptimizingDatabase = MutableStateFlow(false)
    val isOptimizingDatabase: StateFlow<Boolean> = _isOptimizingDatabase.asStateFlow()

    // Lyrics State
    private val _currentLyrics = MutableStateFlow<Lyrics?>(null)
    val currentLyrics: StateFlow<Lyrics?> = _currentLyrics.asStateFlow()

    private val _currentLyricsOffsetMs = MutableStateFlow(0L)
    val currentLyricsOffsetMs: StateFlow<Long> = _currentLyricsOffsetMs.asStateFlow()

    val lyricsSearchResults = MutableStateFlow<List<com.example.service.LyricsCandidate>>(emptyList())
    val isSearchingLyrics = MutableStateFlow(false)
    private var lastLyricsSearchSongId: Long? = null
    private var lastLyricsSearchQuery: String = ""
    private var cachedLyricsCandidates: List<com.example.service.LyricsCandidate> = emptyList()

    // Audio & Lyrics Transcription / Translation State
    val secureApiKeyStore = SecureApiKeyStore(getApplication())
    val isTranscribeTranslateEnabled = preferences.isTranscribeTranslateEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getTranscribeTranslateEnabledSync())
    val audioTranscribeMode = preferences.audioTranscribeMode.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAudioTranscribeModeSync())
    val audioTranscribeTargetLang = preferences.audioTranscribeTargetLang.stateIn(viewModelScope, SharingStarted.Eagerly, preferences.getAudioTranscribeTargetLangSync())

    private val _hasUserApiKey = MutableStateFlow(false)
    val hasUserApiKey: StateFlow<Boolean> = _hasUserApiKey.asStateFlow()

    private val _maskedApiKey = MutableStateFlow<String?>(null)
    val maskedApiKey: StateFlow<String?> = _maskedApiKey.asStateFlow()

    private val _isKeyValidating = MutableStateFlow(false)
    val isKeyValidating: StateFlow<Boolean> = _isKeyValidating.asStateFlow()

    private val _keyValidationErrorMessage = MutableStateFlow<String?>(null)
    val keyValidationErrorMessage: StateFlow<String?> = _keyValidationErrorMessage.asStateFlow()

    private val _isTranscribingLyrics = MutableStateFlow(false)
    val isTranscribingLyrics: StateFlow<Boolean> = _isTranscribingLyrics.asStateFlow()

    private val _transcribeStatusMessage = MutableStateFlow<String?>(null)
    val transcribeStatusMessage: StateFlow<String?> = _transcribeStatusMessage.asStateFlow()

    private val _transcribeErrorMessage = MutableStateFlow<String?>(null)
    val transcribeErrorMessage: StateFlow<String?> = _transcribeErrorMessage.asStateFlow()

    private val _transcribeLyricsPreview = MutableStateFlow<com.example.service.transcription.TranscribeLyricsPreview?>(null)
    val transcribeLyricsPreview: StateFlow<com.example.service.transcription.TranscribeLyricsPreview?> = _transcribeLyricsPreview.asStateFlow()

    private val previousLyricsHistory = ConcurrentHashMap<Long, Lyrics?>()
    private val _canUndoLyricsForCurrentSong = MutableStateFlow(false)
    val canUndoLyricsForCurrentSong: StateFlow<Boolean> = _canUndoLyricsForCurrentSong.asStateFlow()

    val geminiLyricsService = GeminiLyricsService(application)
    val audioRecordHelper = AudioRecordHelper(application)

    data class AlbumPageSelection(
        val albumName: String,
        val artistName: String,
        val songs: List<Song>
    )

    data class ArtistPageSelection(
        val artistName: String,
        val songs: List<Song>
    )

    private val _selectedAlbumPage = MutableStateFlow<AlbumPageSelection?>(null)
    val selectedAlbumPage: StateFlow<AlbumPageSelection?> = _selectedAlbumPage.asStateFlow()

    private val _selectedArtistPage = MutableStateFlow<ArtistPageSelection?>(null)
    val selectedArtistPage: StateFlow<ArtistPageSelection?> = _selectedArtistPage.asStateFlow()

    private val _selectedArtistAboutName = MutableStateFlow<String?>(null)
    val selectedArtistAboutName: StateFlow<String?> = _selectedArtistAboutName.asStateFlow()

    private val _artistChooserForSong = MutableStateFlow<Pair<Song, List<String>>?>(null)
    val artistChooserForSong: StateFlow<Pair<Song, List<String>>?> = _artistChooserForSong.asStateFlow()

    private var ignoreDurationJob: kotlinx.coroutines.Job? = null
    private var scanJob: kotlinx.coroutines.Job? = null
    private var quickScanJob: kotlinx.coroutines.Job? = null
    private var lyricsFetchJob: kotlinx.coroutines.Job? = null
    private var offsetPersistenceJob: kotlinx.coroutines.Job? = null
    private var activeTranscribeJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var pendingOffsetSongId: Long = -1L

    val equalizerManager get() = playbackManager.equalizerManager

    init {
        scanner.onScanCompletedListener = {
            cloudSyncRepository.onLibraryScanCompleted()
            triggerLocalSongSyncIfEnabled()
        }
        viewModelScope.launch {
            authManager.userAccountFlow.collect { account ->
                cloudSyncRepository.onAuthStateChanged(account?.uid)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                cloudSyncRepository.relinkHistoryAndRecomputePlayStats()
            } catch (_: Exception) {}
            val updateEnabled = preferences.getUpdateNotificationsEnabledSync()
            appUpdateRepository.syncTopicSubscription(updateEnabled)
        }
        viewModelScope.launch(Dispatchers.IO) {
            cloudSyncRepository.syncStatus.collect { status ->
                if (status is com.example.data.sync.SyncStatus.Synced) {
                    val activeSong = playbackState.value.currentSong ?: return@collect
                    _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(activeSong.id)
                    val latestDbLyrics = db.lyricsDao().getLyricsForSong(activeSong.id)?.toDomainModel()
                    if (latestDbLyrics != null && latestDbLyrics != _currentLyrics.value) {
                        _currentLyrics.value = latestDbLyrics
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            cloudSyncRepository.uiRefreshTick.collect { tick ->
                if (tick > 0L) {
                    val activeSong = playbackState.value.currentSong ?: return@collect
                    _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(activeSong.id)
                    val latestDbLyrics = db.lyricsDao().getLyricsForSong(activeSong.id)?.toDomainModel()
                    if (latestDbLyrics != _currentLyrics.value) {
                        _currentLyrics.value = latestDbLyrics
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            preferences.isOnboardingCompleted.collect { completed ->
                _isOnboardingCompleted.value = completed
                if (completed) {
                    scanner.startAutoDetection()
                }
            }
        }
        audioRouteManager.onDeviceSelected = { dev ->
            playbackManager.setPreferredAudioDevice(dev)
        }
        playbackManager.bindCastManager(castManager)
        castManager.currentLyricsProvider = { songId ->
            _currentLyrics.value
                ?.takeIf { it.songId == songId && it.source != "loading" }
                ?.let { it to _currentLyricsOffsetMs.value }
        }
        viewModelScope.launch(Dispatchers.Default) {
            combine(_currentLyrics, _currentLyricsOffsetMs) { lyrics, offsetMs ->
                lyrics to offsetMs
            }.collect { (lyrics, offsetMs) ->
                if (lyrics != null && lyrics.songId > 0L && lyrics.source != "loading") {
                    castManager.updateLyricsForSong(lyrics.songId, lyrics, offsetMs)
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            var lastWarmedLibrarySignature = 0L
            allSongs.collectLatest { songs ->
                if (songs.isNotEmpty()) {
                    val selectedSpeedDial = _speedDialSongs.value
                    val selectedIds = selectedSpeedDial.mapTo(HashSet()) { it.id }
                    val refreshedById = HashMap<Long, Song>(selectedIds.size)
                    val sampledSongs = if (selectedSpeedDial.isEmpty()) ArrayList<Song>(10) else null
                    var signature = songs.size.toLong()

                    val activeSong = playbackState.value.currentSong
                    var latestActiveSong: Song? = null

                    songs.forEachIndexed { index, song ->
                        signature = signature * 31L + song.id * 17L + (song.artworkUri?.hashCode()?.toLong() ?: 0L)

                        if (activeSong != null && (song.id == activeSong.id || (song.path.isNotBlank() && song.path == activeSong.path))) {
                            latestActiveSong = song
                        }

                        if (sampledSongs != null) {
                            if (index < 10) {
                                sampledSongs.add(song)
                            } else {
                                val replacementIndex = kotlin.random.Random.Default.nextInt(index + 1)
                                if (replacementIndex < sampledSongs.size) sampledSongs[replacementIndex] = song
                            }
                        } else if (song.id in selectedIds) {
                            refreshedById[song.id] = song
                        }
                    }
                    if (activeSong != null && latestActiveSong != null) {
                        val dbSong = latestActiveSong!!
                        if (dbSong.title != activeSong.title ||
                            dbSong.artist != activeSong.artist ||
                            dbSong.album != activeSong.album ||
                            dbSong.artworkUri != activeSong.artworkUri ||
                            dbSong.path != activeSong.path ||
                            dbSong.isManuallyEdited != activeSong.isManuallyEdited
                        ) {
                            playbackManager.updateSongInQueue(dbSong)
                        }
                    }
                    val updatedSpeedDial = if (sampledSongs != null) {
                        sampledSongs
                    } else {
                        selectedSpeedDial.mapNotNull { refreshedById[it.id] }
                    }
                    if (updatedSpeedDial != selectedSpeedDial) {
                        _speedDialSongs.value = updatedSpeedDial
                    }
                    if (signature != lastWarmedLibrarySignature) {
                        // Scans emit a full-list snapshot for each database batch. Wait for a quiet
                        // interval before warming cached covers so intermediate snapshots do not
                        // repeatedly cancel and restart the same disk work.
                        kotlinx.coroutines.delay(350L)
                        lastWarmedLibrarySignature = signature
                        com.example.ui.components.ArtworkResolutionCache.warmAllSongsArtworkInBackground(getApplication(), songs)
                    }
                }
            }
        }
        playbackManager.onFavoriteToggleFromNotification = {
            playbackState.value.currentSong?.let { toggleFavorite(it) }
        }
        viewModelScope.launch {
            alwaysShuffleMode.collect {
                playbackManager.alwaysShuffleMode = it
            }
        }
        viewModelScope.launch {
            smartQueueEnabled.collect { enabled ->
                playbackManager.smartQueueEnabled = enabled
                if (enabled) {
                    playbackManager.refreshSmartShuffleProfileAsync(force = false)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val targetSongFlow = kotlinx.coroutines.flow.combine(
                playbackState.map { it.currentSong }.distinctUntilChanged(),
                recentlyPlayedSongs.map { it.firstOrNull() }.distinctUntilChanged(),
                allSongs.map { it.firstOrNull() }.distinctUntilChanged()
            ) { currentSong, recentSong, firstLibrarySong ->
                currentSong ?: recentSong ?: firstLibrarySong
            }.distinctUntilChanged()

            val shouldExtractFlow = kotlinx.coroutines.flow.combine(
                isDynamicArtworkTheme,
                isGradientEffect,
                isGlassEffect,
                nowPlayingLayout,
                homeScreenLayout
            ) { isDynamic, isGradient, isGlass, npLayout, homeLayout ->
                isDynamic || isGradient || isGlass ||
                    npLayout.equals("NEON_WAVEFORM", ignoreCase = true) ||
                    homeLayout.equals("STUDIO_DASHBOARD", ignoreCase = true)
            }.distinctUntilChanged()

            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val targetSongWithArtSignalFlow = targetSongFlow.flatMapLatest { song ->
                if (song == null) {
                    kotlinx.coroutines.flow.flowOf(Pair<Song?, Long>(null, 0L))
                } else {
                    kotlinx.coroutines.flow.combine(
                        com.example.ui.components.ArtworkResolutionCache.getThumbnailUpdateFlow(song.id, song.path),
                        com.example.ui.components.ArtworkResolutionCache.getArtworkUpdateFlow(song.id, song.path)
                    ) { thumbVer, artVer ->
                        Pair<Song?, Long>(song, maxOf(thumbVer, artVer))
                    }
                }
            }.distinctUntilChanged()

            kotlinx.coroutines.flow.combine(
                targetSongWithArtSignalFlow,
                shouldExtractFlow
            ) { (targetSong, _), shouldExtract ->
                Pair(targetSong, shouldExtract)
            }.distinctUntilChanged().collect { (song, shouldExtract) ->
                val newColor = if (shouldExtract && song != null) {
                    com.example.util.ArtworkColorExtractor.extractPrimaryColorForSong(getApplication(), song)
                } else {
                    null
                }
                val newDualColors = if (shouldExtract && song != null) {
                    com.example.util.ArtworkColorExtractor.extractDualGradientColorsForSong(getApplication(), song)
                } else {
                    null
                }
                if (_dynamicArtworkDualColors.value != newDualColors) {
                    _dynamicArtworkDualColors.value = newDualColors
                }
                if (_dynamicArtworkColor.value != newColor) {
                    _dynamicArtworkColor.value = newColor
                    com.example.widget.WidgetUpdateManager.updateAllWidgets(getApplication(), playbackState.value)
                }
            }
        }
        viewModelScope.launch {
            autoPlayOnHeadphoneConnection.collect { enabled ->
                playbackManager.autoPlayOnHeadphoneConnection = enabled
            }
        }
        viewModelScope.launch {
            fadeInMs.collect { ms ->
                playbackManager.fadeInMs = ms
            }
        }
        viewModelScope.launch {
            fadeOutMs.collect { ms ->
                playbackManager.fadeOutMs = ms
            }
        }
        viewModelScope.launch {
            crossfadeDurationSec.collect { sec ->
                playbackManager.crossfadeDurationSec = sec
            }
        }
        viewModelScope.launch {
            gaplessPlayback.collect { enabled ->
                playbackManager.gaplessPlayback = enabled
            }
        }
        viewModelScope.launch {
            if (preferences.getNormalizeAudioSync() && preferences.getVoiceBoostSync()) {
                playbackManager.isVoiceBoostEnabled = false
                playbackManager.isNormalizeAudioEnabled = true
                withContext(kotlinx.coroutines.NonCancellable) {
                    preferences.setVoiceBoost(false)
                }
            }
        }
        viewModelScope.launch {
            normalizeAudio.collect { enabled ->
                if (enabled && preferences.getVoiceBoostSync()) {
                    playbackManager.isVoiceBoostEnabled = false
                    withContext(kotlinx.coroutines.NonCancellable) {
                        preferences.setVoiceBoost(false)
                    }
                }
                playbackManager.isNormalizeAudioEnabled = enabled
            }
        }
        viewModelScope.launch {
            voiceBoost.collect { enabled ->
                if (!enabled || !preferences.getNormalizeAudioSync()) {
                    playbackManager.isVoiceBoostEnabled = enabled
                } else {
                    playbackManager.isVoiceBoostEnabled = false
                    withContext(kotlinx.coroutines.NonCancellable) {
                        preferences.setVoiceBoost(false)
                    }
                }
            }
        }
        viewModelScope.launch {
            pauseOnZeroVolume.collect { enabled ->
                playbackManager.pauseOnZeroVolume = enabled
            }
        }
        viewModelScope.launch {
            autoResumeOnVolumeIncrease.collect { enabled ->
                playbackManager.autoResumeOnVolumeIncrease = enabled
            }
        }
        viewModelScope.launch {
            reduceVolumeOnNotification.collect { enabled ->
                playbackManager.reduceVolumeOnNotification = enabled
            }
        }
        viewModelScope.launch {
            autoPauseSystemAudio.collect {
                playbackManager.autoPauseSystemAudio = true
            }
        }
        viewModelScope.launch {
            sleepTimerFinishLastSong.collect { enabled ->
                sleepTimerManager.setFinishLastSong(enabled)
            }
        }
        viewModelScope.launch {
            audioBalance.collect { balance ->
                playbackManager.setAudioBalance(balance)
            }
        }
        viewModelScope.launch {
            combine(
                equalizerPreset,
                customEqBands,
                customBassBoost,
                customVirtualizer
            ) { preset, bands, bass, virt ->
                Triple(preset, bands, bass to virt)
            }.collect { (preset, bands, bassVirt) ->
                val (bass, virt) = bassVirt
                if (preset.equals("CUSTOM", ignoreCase = true)) {
                    playbackManager.equalizerManager.setCustomBands(bands, bass, virt)
                } else {
                    playbackManager.equalizerManager.applyPreset(preset)
                }
                playbackManager.setEqualizerActiveForNormalization(
                    com.example.service.EqualizerManager.computeIsActivelyEnabled(
                        enabled = playbackManager.equalizerManager.isEnabled,
                        preset = preset,
                        bands = bands,
                        bassBoostStrength = bass,
                        virtualizerStrength = virt
                    )
                )
            }
        }
        viewModelScope.launch {
            scrobbleThresholdType.collect {
                playbackManager.scrobbleThresholdType = it
            }
        }
        viewModelScope.launch {
            scrobbleThresholdValue.collect {
                playbackManager.scrobbleThresholdValue = it
            }
        }
        viewModelScope.launch {
            val currentUiTheme = preferences.uiTheme.firstOrNull() ?: preferences.getUiThemeSync()
            val currentTheme = com.example.ui.theme.AppUiTheme.fromId(currentUiTheme)
            val currentMode = (preferences.themeMode.firstOrNull() ?: preferences.getThemeModeSync()).uppercase()
            if (!com.example.ui.theme.AppUiTheme.isThemeCompatibleWith(currentTheme, currentMode)) {
                val fallback = com.example.ui.theme.AppUiTheme.getDefaultThemeForMode(currentMode)
                preferences.setUiTheme(fallback.id)
            }
        }
        viewModelScope.launch {
            combine(preferences.automaticBackupEnabled, preferences.backupFrequency) { enabled, freq ->
                enabled to freq
            }.collect { (enabled, freq) ->
                com.example.data.sync.AutoBackupWorker.scheduleOrUpdate(getApplication(), freq, enabled)
            }
        }
        try {
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_TIME_CHANGED)
                addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                getApplication(),
                themeScheduleTimeChangeReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            timeChangeReceiverRegistered = true
        } catch (_: Throwable) {}
        viewModelScope.launch(Dispatchers.Default) {
            themeScheduleConfig
                .map { it.enabled }
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    if (!enabled) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        val nowCal = java.util.Calendar.getInstance()
                        if (!useInjectedClockForTesting) {
                            val nowClock = com.example.ui.theme.ThemeScheduleHelper.clockFromCalendar(nowCal)
                            if (_scheduleClock.value != nowClock) {
                                _scheduleClock.value = nowClock
                            }
                        }
                        val delayMs = com.example.ui.theme.ThemeScheduleHelper.millisUntilNextMinuteBoundary(nowCal)
                        kotlinx.coroutines.delay(delayMs)
                    }
                }
        }
        viewModelScope.launch {
            themeScheduleEvaluation
                .map { it.effectiveThemeMode }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
                }
        }
        viewModelScope.launch {
            themeScheduleEvaluation.collect { eval ->
                val storedSuppressed = themeScheduleSuppressedWindowKey.value
                if (!storedSuppressed.isNullOrBlank() && eval.activeWindowKey != storedSuppressed) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        preferences.setThemeScheduleSuppressedWindowKey(null)
                    }
                }
            }
        }
    }

    fun refreshThemeScheduleClock() {
        if (useInjectedClockForTesting) return
        val nowClock = com.example.ui.theme.ThemeScheduleHelper.clockFromCalendar()
        if (_scheduleClock.value != nowClock) {
            _scheduleClock.value = nowClock
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun updateScheduleClockForTesting(clock: com.example.ui.theme.ThemeScheduleClock) {
        useInjectedClockForTesting = true
        _scheduleClock.value = clock
    }

    fun setThemeScheduleEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            refreshThemeScheduleClock()
            preferences.setThemeScheduleEnabled(enabled)
        }
    }

    fun setThemeScheduleMode(mode: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            refreshThemeScheduleClock()
            preferences.setThemeScheduleMode(mode)
        }
    }

    fun setThemeScheduleTimes(startMinutes: Int, endMinutes: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            refreshThemeScheduleClock()
            preferences.setThemeScheduleTimes(startMinutes, endMinutes)
        }
    }

    fun setThemeScheduleConfig(config: com.example.ui.theme.ThemeScheduleConfig) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            refreshThemeScheduleClock()
            preferences.setThemeScheduleConfig(config)
        }
    }

    fun resumeThemeScheduleForCurrentWindow() = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            refreshThemeScheduleClock()
            preferences.setThemeScheduleSuppressedWindowKey(null)
        }
    }

    private suspend fun applyManualThemeModeInternal(targetModeRaw: String, explicitFallbackUiThemeId: String? = null) {
        val targetMode = com.example.ui.theme.ThemeScheduleHelper.sanitizeManualThemeMode(targetModeRaw)
        refreshThemeScheduleClock()
        val nowClock = _scheduleClock.value
        val currentConfig = themeScheduleConfig.value
        val activeWindowKey = com.example.ui.theme.ThemeScheduleHelper.computeWindowInstanceKey(currentConfig, nowClock)
        val nextSuppressedKey = if (
            currentConfig.enabled &&
            activeWindowKey != null &&
            targetMode != com.example.ui.theme.ThemeScheduleHelper.sanitizeScheduledMode(currentConfig.scheduledMode)
        ) {
            activeWindowKey
        } else {
            null
        }

        val currentTheme = com.example.ui.theme.AppUiTheme.fromId(rawUiTheme.value)
        val fallbackId = explicitFallbackUiThemeId ?: if (!com.example.ui.theme.AppUiTheme.isThemeCompatibleWith(currentTheme, targetMode)) {
            com.example.ui.theme.AppUiTheme.getDefaultThemeForMode(targetMode).id
        } else {
            null
        }
        preferences.setThemeMode(targetMode, fallbackId)
        preferences.setThemeScheduleSuppressedWindowKey(nextSuppressedKey)
        com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
    }

    fun setThemeMode(mode: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            applyManualThemeModeInternal(mode)
        }
    }

    fun setUiTheme(themeId: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setUiTheme(themeId)
            val selectedTheme = com.example.ui.theme.AppUiTheme.fromId(themeId)
            val currentMode = themeMode.value.uppercase()
            if (!com.example.ui.theme.AppUiTheme.isThemeCompatibleWith(selectedTheme, currentMode)) {
                val newMode = if (selectedTheme.isDark) "DARK" else "LIGHT"
                applyManualThemeModeInternal(newMode, explicitFallbackUiThemeId = themeId)
            } else {
                com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
            }
        }
    }

    fun defaultNowPlayingLayoutForTheme(mode: String, isSystemDark: Boolean): String {
        // Neon Studio is always the default Now Playing layout regardless of Light, Dark, AMOLED, or System mode.
        return com.example.ui.theme.NowPlayingLayout.NEON_WAVEFORM.id
    }

    fun defaultWaveformForNowPlayingLayout(layoutId: String): String {
        return when (com.example.ui.theme.NowPlayingLayout.fromId(layoutId)) {
            com.example.ui.theme.NowPlayingLayout.MODERN_BENTO -> "WAVY"
            com.example.ui.theme.NowPlayingLayout.NEON_WAVEFORM -> "SNAKE"
            com.example.ui.theme.NowPlayingLayout.VINYL_TURNTABLE -> "SNAKE"
            com.example.ui.theme.NowPlayingLayout.MINIMAL_GLASS -> "SNAKE"
        }
    }

    fun setOnboardingThemeMode(mode: String, isSystemDark: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            val targetMode = mode.uppercase()
            val defaultTheme = com.example.ui.theme.AppUiTheme.getDefaultThemeForMode(targetMode, isSystemDark)
            preferences.setThemeMode(targetMode, defaultTheme.id)
            val pairedNowPlaying = defaultNowPlayingLayoutForTheme(targetMode, isSystemDark)
            preferences.setNowPlayingUserOverridden(false)
            preferences.setNowPlayingLayout(pairedNowPlaying, isUserExplicit = false)
            if (!preferences.isWaveformUserOverriddenSync()) {
                preferences.setWaveformStyle(defaultWaveformForNowPlayingLayout(pairedNowPlaying), isUserExplicit = false)
            }
            com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
        }
    }

    fun syncSystemThemeNowPlayingDefault(isSystemDark: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            if (themeMode.value.uppercase() == "SYSTEM" && !preferences.isNowPlayingUserOverriddenSync()) {
                val desiredLayout = defaultNowPlayingLayoutForTheme("SYSTEM", isSystemDark)
                if (nowPlayingLayout.value != desiredLayout) {
                    preferences.setNowPlayingLayout(desiredLayout, isUserExplicit = false)
                }
            }
        }
    }

    fun setHomeScreenLayout(layoutId: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setHomeScreenLayout(layoutId) }
    }
    fun setNowPlayingLayout(layoutId: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setNowPlayingLayout(layoutId, isUserExplicit = true)
            val currentNormalized = com.example.ui.components.normalizeWaveformStyleId(
                preferences.getWaveformStyleSync()
            )
            // Keep the user's explicitly selected waveform style intact across all Now Playing screens;
            // only apply screen-specific defaults if the user hasn't picked a waveform (or is still on Sleek Line).
            if (!preferences.isWaveformUserOverriddenSync() || currentNormalized == "SLEEK_LINE") {
                preferences.setWaveformStyle(
                    defaultWaveformForNowPlayingLayout(layoutId),
                    isUserExplicit = false
                )
            }
        }
    }
    fun setPlaylistsLayout(layoutId: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setPlaylistsLayout(layoutId) }
    }
    fun setLyricsLayout(layoutId: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setLyricsLayout(layoutId) }
    }
    fun setShowNowPlayingVolumeBar(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowNowPlayingVolumeBar(enabled) }
    }
    fun setShowAdvancedSongInfo(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowAdvancedSongInfo(enabled) }
    }

    fun setShowCurrentLyricLineInNowPlaying(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowCurrentLyricLineInNowPlaying(enabled) }
    }

    fun openAlbumForSong(song: Song) {
        val targetAlbum = song.displayAlbum.ifBlank { "Unknown Album" }
        openAlbumPage(albumName = targetAlbum, customSongs = null, fallbackSong = song)
    }

    fun openAlbumPage(
        albumName: String,
        customSongs: List<Song>? = null,
        fallbackSong: Song? = null
    ) {
        val targetAlbum = albumName.trim().ifBlank { "Unknown Album" }
        val resolvedSongs = (customSongs?.takeIf { it.isNotEmpty() } ?: allSongs.value.filter {
            it.displayAlbum.equals(targetAlbum, ignoreCase = true)
        }).ifEmpty {
            listOfNotNull(fallbackSong)
        }
        val artistDisplay = resolvedSongs.firstOrNull()?.displayArtist?.ifBlank { "Unknown Artist" }
            ?: fallbackSong?.displayArtist
            ?: "Unknown Artist"
        _selectedAlbumPage.value = AlbumPageSelection(
            albumName = targetAlbum,
            artistName = artistDisplay,
            songs = resolvedSongs
        )
    }

    fun closeAlbumPage() {
        _selectedAlbumPage.value = null
    }

    fun openArtistForSong(song: Song) {
        val artists = com.example.util.ArtistUtils.splitArtists(song.displayArtist)
        if (artists.size > 1) {
            _artistChooserForSong.value = song to artists
        } else {
            val target = artists.firstOrNull() ?: song.displayArtist.ifBlank { "Unknown Artist" }
            openArtistPage(artistName = target, customSongs = null, fallbackSong = song)
        }
    }

    fun dismissArtistChooser() {
        _artistChooserForSong.value = null
    }

    fun openArtistPage(
        artistName: String,
        customSongs: List<Song>? = null,
        fallbackSong: Song? = null
    ) {
        _artistChooserForSong.value = null
        val targetArtist = artistName.trim().ifBlank { "Unknown Artist" }
        val matchedSongs = allSongs.value.filter {
            com.example.util.ArtistUtils.songMatchesArtist(it.displayArtist, targetArtist)
        }
        val resolvedSongs = when {
            matchedSongs.isNotEmpty() -> matchedSongs
            !customSongs.isNullOrEmpty() -> customSongs
            fallbackSong != null -> listOf(fallbackSong)
            else -> emptyList()
        }
        _selectedArtistPage.value = ArtistPageSelection(
            artistName = targetArtist,
            songs = resolvedSongs
        )
    }

    fun closeArtistPage() {
        _selectedArtistPage.value = null
    }

    fun openArtistAbout(artistName: String) {
        val target = artistName.trim().ifBlank { return }
        _selectedArtistAboutName.value = target
    }

    fun closeArtistAbout() {
        _selectedArtistAboutName.value = null
    }
    fun setShowNowPlayingSeekButtons(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowNowPlayingSeekButtons(enabled) }
    }
    fun setNowPlayingBackwardSeconds(seconds: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setNowPlayingBackwardSeconds(seconds) }
    }
    fun setNowPlayingForwardSeconds(seconds: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setNowPlayingForwardSeconds(seconds) }
    }
    fun setWaveformStyle(style: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setWaveformStyle(style, isUserExplicit = true)
        }
    }
    fun setAccentColorPreset(preset: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setAccentColorPreset(preset)
            com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
        }
    }
    fun setCustomAccentColor(colorInt: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setCustomAccentColor(colorInt)
            com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
        }
    }
    fun setDynamicArtworkTheme(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setDynamicArtworkTheme(enabled)
            com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)
        }
    }
    fun setCornerRadiusDp(radius: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setCornerRadiusDp(radius) }
    }
    fun setFontSizeScale(scale: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setFontSizeScale(scale) }
    }
    fun setArtworkSize(size: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setArtworkSize(size) }
    }
    fun setShowArtist(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowArtist(show) }
    }
    fun setShowAlbum(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowAlbum(show) }
    }
    fun setShowAudioOutput(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowAudioOutput(show) }
    }
    fun toggleShowRemainingTime() {
        val next = !showRemainingTime.value
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowRemainingTime(next) }
        }
    }
    fun setShowRemainingTime(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShowRemainingTime(show) }
    }
    fun setMiniPlayerStyle(style: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerStyle(style) }
    }
    fun setMiniPlayerShowPrevious(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerShowPrevious(show) }
    }
    fun setMiniPlayerShowNext(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerShowNext(show) }
    }
    fun setMiniPlayerShowFavorite(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerShowFavorite(show) }
    }
    fun setMiniPlayerSwipeToSkip(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerSwipeToSkip(enabled) }
    }
    fun setMiniPlayerSwipeUpToOpen(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerSwipeUpToOpen(enabled) }
    }
    fun setMiniPlayerSwipeDownToDismiss(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerSwipeDownToDismiss(enabled) }
    }
    fun stopAndClearQueue() {
        playbackManager.stopAndClearQueue()
    }
    fun setMiniPlayerShowProgress(show: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerShowProgress(show) }
    }
    fun setMiniPlayerCircularArt(circular: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setMiniPlayerCircularArt(circular) }
    }
    fun setAddToQueuePosition(position: String) {
        playbackManager.addToQueuePosition = position
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAddToQueuePosition(position) }
        }
    }
    fun setPlaylistAddSongPosition(position: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setPlaylistAddSongPosition(position) }
    }
    fun setGaplessPlayback(enabled: Boolean) {
        playbackManager.gaplessPlayback = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setGaplessPlayback(enabled) }
        }
    }
    fun setCrossfadeDurationSec(sec: Int) {
        playbackManager.crossfadeDurationSec = sec
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setCrossfadeDurationSec(sec) }
        }
    }
    fun setLyricsAutoScroll(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setLyricsAutoScroll(enabled) }
    }
    fun setGesturePlaybackEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setGesturePlaybackEnabled(enabled) }
    }
    fun getLyricsOffsetMs(songId: Long): Long = preferences.getLyricsSyncOffsetMs(songId)
    fun setLyricsOffsetMs(songId: Long, offsetMs: Long) {
        setLyricsSyncOffset(songId, offsetMs)
    }
    fun setLyricsFontSize(size: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setLyricsFontSize(size) }
    }
    fun setNotificationEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setNotificationEnabled(enabled) }
    }
    fun setAutoPlayOnHeadphoneConnection(enabled: Boolean) {
        playbackManager.autoPlayOnHeadphoneConnection = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAutoPlayOnHeadphoneConnection(enabled) }
        }
    }
    fun setAutoPlayOnAppStartup(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setAutoPlayOnAppStartup(enabled) }
    }
    fun setPauseOnZeroVolume(enabled: Boolean) {
        playbackManager.pauseOnZeroVolume = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setPauseOnZeroVolume(enabled) }
        }
    }
    fun setAutoPauseSystemAudio(enabled: Boolean) {
        playbackManager.autoPauseSystemAudio = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAutoPauseSystemAudio(enabled) }
        }
    }
    fun setPlayDuringCamera(enabled: Boolean) {
        setAutoPauseSystemAudio(!enabled)
    }
    fun setAutoResumeOnVolumeIncrease(enabled: Boolean) {
        playbackManager.autoResumeOnVolumeIncrease = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAutoResumeOnVolumeIncrease(enabled) }
        }
    }
    fun setIgnoreAudioDuration(sec: Int) {
        val safeSec = sec.coerceIn(0, 300)
        ignoreDurationJob?.cancel()
        ignoreDurationJob = viewModelScope.launch(Dispatchers.IO) {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setIgnoreAudioDuration(safeSec)
            }
            if (preferences.isOnboardingCompleted.first()) {
                kotlinx.coroutines.delay(500)
                val isFull = preferences.fullDeviceScan.first()
                val maxMs = if (maxSongDuration.value >= 300) Long.MAX_VALUE else maxSongDuration.value * 1000L
                repository.quickScanAndCleanLibrary(safeSec * 1000L, maxMs, isFull)
            }
        }
    }

    fun setMaxSongDuration(sec: Int) {
        val safeSec = sec.coerceIn(0, 300)
        ignoreDurationJob?.cancel()
        ignoreDurationJob = viewModelScope.launch(Dispatchers.IO) {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setMaxSongDuration(safeSec)
            }
            if (preferences.isOnboardingCompleted.first()) {
                kotlinx.coroutines.delay(500)
                val isFull = preferences.fullDeviceScan.first()
                val maxMs = if (safeSec >= 300) Long.MAX_VALUE else safeSec * 1000L
                repository.quickScanAndCleanLibrary(ignoreAudioDuration.value * 1000L, maxMs, isFull)
            }
        }
    }

    fun setFullDeviceScan(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setFullDeviceScan(enabled)
        }
        if (preferences.isOnboardingCompleted.first()) {
            val maxMs = if (maxSongDuration.value >= 300) Long.MAX_VALUE else maxSongDuration.value * 1000L
            repository.quickScanAndCleanLibrary(ignoreAudioDuration.value * 1000L, maxMs, enabled)
        }
    }

    fun setStoreIndexedSongsLocally(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setStoreIndexedSongsLocally(enabled)
            }
            if (enabled) {
                triggerLocalSongSyncIfEnabled(forceStart = true)
            } else {
                localSongSyncJob?.cancel()
                localSongSyncJob = null
                repository.resetLocalSongSyncProgress()
            }
        }
    }

    fun triggerLocalSongSyncIfEnabled(forceStart: Boolean = false) {
        if (!forceStart && !preferences.getStoreIndexedSongsLocallySync()) return
        if (localSongSyncJob?.isActive == true) return
        localSongSyncJob = viewModelScope.launch(Dispatchers.IO) {
            if (!forceStart && !preferences.storeIndexedSongsLocally.first()) return@launch
            val activePlayingId = playbackManager.playbackState.value.currentSong?.id
            repository.syncIndexedSongsToLocalStorage(
                context = getApplication(),
                skipPlayingSongId = activePlayingId,
                onSongUpdated = { updated ->
                    playbackManager.updateSongInQueue(updated)
                }
            )
        }
    }

    fun setSongDurationRange(minSec: Int, maxSec: Int) {
        val safeMin = minSec.coerceIn(0, 300)
        val safeMax = maxSec.coerceIn(safeMin, 300)
        ignoreDurationJob?.cancel()
        ignoreDurationJob = viewModelScope.launch(Dispatchers.IO) {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setSongDurationRange(safeMin, safeMax)
            }
            if (preferences.isOnboardingCompleted.first()) {
                kotlinx.coroutines.delay(500)
                val isFull = preferences.fullDeviceScan.first()
                val maxMs = if (safeMax >= 300) Long.MAX_VALUE else safeMax * 1000L
                repository.quickScanAndCleanLibrary(safeMin * 1000L, maxMs, isFull)
            }
        }
    }
    fun setFadeInOutMs(ms: Int) {
        playbackManager.fadeInOutMs = ms
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setFadeInOutMs(ms) }
        }
    }
    fun setDisplayScale(scale: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setDisplayScale(scale) }
    }
    fun setNormalizeAudio(enabled: Boolean) {
        val wasVoiceBoostEnabled = enabled && (
            voiceBoost.value ||
                preferences.getVoiceBoostSync() ||
                playbackManager.isVoiceBoostEnabled
            )
        if (wasVoiceBoostEnabled) {
            playbackManager.isVoiceBoostEnabled = false
            _voiceBoostAutoDisabledMessage.value =
                "Voice Boost has been turned off because Normalize Audio is enabled. Both effects cannot be used together."
        } else if (!enabled) {
            _voiceBoostAutoDisabledMessage.value = null
        }
        playbackManager.isNormalizeAudioEnabled = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                if (wasVoiceBoostEnabled) {
                    preferences.setVoiceBoost(false)
                }
                preferences.setNormalizeAudio(enabled)
            }
        }
    }
    fun setVoiceBoost(enabled: Boolean) {
        if (enabled) {
            _voiceBoostAutoDisabledMessage.value = null
        }
        val wasNormalizeEnabled = enabled && (
            normalizeAudio.value ||
                preferences.getNormalizeAudioSync() ||
                playbackManager.isNormalizeAudioEnabled
            )
        if (wasNormalizeEnabled) {
            playbackManager.isNormalizeAudioEnabled = false
        }
        playbackManager.isVoiceBoostEnabled = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                if (wasNormalizeEnabled) {
                    preferences.setNormalizeAudio(false)
                }
                preferences.setVoiceBoost(enabled)
            }
        }
    }
    fun setFadeInMs(ms: Int) {
        playbackManager.fadeInMs = ms
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setFadeInMs(ms) }
        }
    }
    fun setFadeOutMs(ms: Int) {
        playbackManager.fadeOutMs = ms
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setFadeOutMs(ms) }
        }
    }
    fun setShakeToSkip(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setShakeToSkip(enabled) }
    }
    fun setKeepScreenAwake(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setKeepScreenAwake(enabled) }
    }
    fun setAudioBalance(balance: Float) {
        playbackManager.setAudioBalance(balance)
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAudioBalance(balance) }
        }
    }
    fun setEqualizerPreset(preset: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setEqualizerPreset(preset)
            val matchedPreset = com.example.ui.components.EQ_PRESETS.find { it.id.equals(preset, ignoreCase = true) }
            if (matchedPreset != null && !preset.equals("CUSTOM", ignoreCase = true)) {
                preferences.setCustomEqBands(matchedPreset.bands, markAsCustom = false)
                preferences.setCustomBassBoost(matchedPreset.bassBoost, markAsCustom = false)
                preferences.setCustomVirtualizer(matchedPreset.virtualizer, markAsCustom = false)
            }
            playbackManager.equalizerManager.applyPreset(preset)
        }
    }
    fun setReduceVolumeOnNotification(enabled: Boolean) {
        playbackManager.reduceVolumeOnNotification = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setReduceVolumeOnNotification(enabled) }
        }
    }
    fun setScrobbleThresholdType(type: String) {
        playbackManager.scrobbleThresholdType = type
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setScrobbleThresholdType(type) }
        }
    }
    fun setScrobbleThresholdValue(value: Int) {
        playbackManager.scrobbleThresholdValue = value
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setScrobbleThresholdValue(value) }
        }
    }
    fun setHighRefreshRate(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setHighRefreshRate(enabled) }
    }
    fun setAlwaysShuffleMode(enabled: Boolean) {
        playbackManager.alwaysShuffleMode = enabled
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setAlwaysShuffleMode(enabled) }
        }
    }
    fun setSmartQueueEnabled(enabled: Boolean) {
        playbackManager.smartQueueEnabled = enabled
        if (enabled) {
            playbackManager.reorderUpcomingWithSmartShuffleIfActive()
        }
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) { preferences.setSmartQueueEnabled(enabled) }
        }
    }
    fun setFetchOnlineArtworkHighRes(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setFetchOnlineArtworkHighRes(enabled) }
        if (enabled) {
            val songs = allSongs.value
            if (songs.isNotEmpty()) {
                com.example.ui.components.ArtworkResolutionCache.warmAllSongsArtworkInBackground(getApplication(), songs)
            }
        }
    }
    fun setCacheLyricsEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setCacheLyricsEnabled(enabled) }
    }
    fun setAutoFetchLyricsEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setAutoFetchLyricsEnabled(enabled) }
    }
    fun setCacheAlbumArtEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setCacheAlbumArtEnabled(enabled) }
    }
    fun setCacheSongArtWorkEnabled(enabled: Boolean) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) { preferences.setCacheSongArtWorkEnabled(enabled) }
    }

    fun setCustomEqualizerBands(bands: List<Float>) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setCustomEqBands(bands)
            playbackManager.equalizerManager.setCustomBands(bands, customBassBoost.value, customVirtualizer.value)
        }
    }

    fun setCustomEqBands(bands: List<Float>) = setCustomEqualizerBands(bands)

    fun setCustomBassBoost(strength: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setCustomBassBoost(strength)
            playbackManager.equalizerManager.setBassBoostStrength(strength)
        }
    }

    fun setCustomVirtualizer(strength: Int) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setCustomVirtualizer(strength)
            playbackManager.equalizerManager.setVirtualizerStrength(strength)
        }
    }


    fun refreshCacheSizes() = viewModelScope.launch(Dispatchers.IO) {
        val lSize = preferences.getLyricsCacheSizeBytes()
        val aSize = preferences.getAlbumArtCacheSizeBytes()
        val sSize = preferences.getSongArtCacheSizeBytes()
        val tSize = preferences.getTotalCacheSizeBytes()
        withContext(Dispatchers.Main) {
            _lyricsCacheSize.value = com.example.data.local.UserPreferencesRepository.formatFileSize(lSize)
            _albumArtCacheSize.value = com.example.data.local.UserPreferencesRepository.formatFileSize(aSize)
            _songArtCacheSize.value = com.example.data.local.UserPreferencesRepository.formatFileSize(sSize)
            _totalCacheSize.value = com.example.data.local.UserPreferencesRepository.formatFileSize(tSize)
        }
    }

    fun clearLyricsCache(onComplete: () -> Unit = {}) = viewModelScope.launch(Dispatchers.IO) {
        db.lyricsDao().clearLyricsCache()
        preferences.clearLyricsCache()
        refreshCacheSizes()
        withContext(Dispatchers.Main) { onComplete() }
    }

    fun clearAlbumArtCache(onComplete: () -> Unit = {}) = viewModelScope.launch(Dispatchers.IO) {
        preferences.clearAlbumArtCache()
        refreshCacheSizes()
        withContext(Dispatchers.Main) { onComplete() }
    }

    fun clearSongArtCache(onComplete: () -> Unit = {}) = viewModelScope.launch(Dispatchers.IO) {
        preferences.clearSongArtCache()
        refreshCacheSizes()
        withContext(Dispatchers.Main) { onComplete() }
    }

    fun clearAllCaches(onComplete: () -> Unit = {}) = viewModelScope.launch(Dispatchers.IO) {
        db.lyricsDao().clearLyricsCache()
        preferences.clearLyricsCache()
        preferences.clearAlbumArtCache()
        preferences.clearSongArtCache()
        refreshCacheSizes()
        refreshDatabaseStats()
        withContext(Dispatchers.Main) { onComplete() }
    }


    fun setDatabaseStorageTier(tier: String) = viewModelScope.launch {
        withContext(kotlinx.coroutines.NonCancellable) {
            preferences.setDatabaseStorageTier(tier)
        }
        refreshDatabaseStats()
    }

    fun refreshDatabaseStats() = viewModelScope.launch(Dispatchers.IO) {
        val stats = com.example.data.local.DatabaseStorageManager.getStorageStats(getApplication())
        withContext(Dispatchers.Main) {
            _databaseStorageStats.value = stats
        }
    }

    fun optimizeDatabase(onComplete: (reclaimedBytes: Long, message: String) -> Unit = { _, _ -> }) = viewModelScope.launch {
        _isOptimizingDatabase.value = true
        val result = withContext(Dispatchers.IO) {
            com.example.data.local.DatabaseStorageManager.optimizeDatabase(getApplication())
        }
        refreshDatabaseStats()
        refreshCacheSizes()
        _isOptimizingDatabase.value = false
        onComplete(result.bytesReclaimed, result.message)
    }

    fun updatePlaylistViewMode(mode: String) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setPlaylistViewMode(mode)
            }
        }
    }

    fun updateLibrarySort(option: String, ascending: Boolean) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.saveLibrarySortOption(option, ascending)
            }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Upgrade legacy Modern Bento default (Sleek Line) to Wave unless user explicitly chose a waveform
                if (!preferences.isWaveformUserOverriddenSync() &&
                    com.example.ui.theme.NowPlayingLayout.fromId(preferences.getNowPlayingLayoutSync()) ==
                    com.example.ui.theme.NowPlayingLayout.MODERN_BENTO &&
                    com.example.ui.components.normalizeWaveformStyleId(preferences.getWaveformStyleSync()) == "SLEEK_LINE"
                ) {
                    preferences.setWaveformStyle("WAVY", isUserExplicit = false)
                }
            } catch (_: Throwable) {}
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val hasKey = secureApiKeyStore.hasApiKey()
                val masked = if (hasKey) secureApiKeyStore.getMaskedApiKey() else null
                _hasUserApiKey.value = hasKey
                _maskedApiKey.value = masked
            } catch (_: Throwable) {}
        }

        viewModelScope.launch {
            repository.checkAndSeedInitialData()
        }

        viewModelScope.launch {
            scrobbleThresholdType.collect {
                playbackManager.scrobbleThresholdType = it
            }
        }
        viewModelScope.launch {
            scrobbleThresholdValue.collect {
                playbackManager.scrobbleThresholdValue = it
            }
        }

        // Restore playback state once songs are loaded (prepare queue on IO to avoid blocking Main Thread)
        viewModelScope.launch(Dispatchers.IO) {
            val loadedSongs = allSongs.filter { it.isNotEmpty() }.first()
            val rawSavedRepeat = preferences.repeatMode.first()
            val savedRepeat = if (rawSavedRepeat == androidx.media3.common.Player.REPEAT_MODE_ONE) {
                try { preferences.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_OFF) } catch (_: Exception) {}
                androidx.media3.common.Player.REPEAT_MODE_OFF
            } else {
                rawSavedRepeat
            }

            if (loadedSongs.isNotEmpty()) {
                val lastQueueIds = preferences.lastQueueIds.first()
                val lastSongId = preferences.lastSongId.first()
                val lastPos = preferences.lastPosition.first()
                val lastDuration = preferences.lastDuration.first()
                val lastIdx = preferences.lastQueueIndex.first()
                val shouldAutoPlay = preferences.autoPlayOnAppStartup.first()

                val songsMap = loadedSongs.associateBy { it.id }
                val restoredQueue = if (lastQueueIds.isNotEmpty()) {
                    lastQueueIds.mapNotNull { songsMap[it] }
                } else emptyList()

                val finalQueue = if (restoredQueue.isNotEmpty()) restoredQueue else loadedSongs
                val finalIndex = if (lastIdx in finalQueue.indices && lastSongId > 0 && finalQueue[lastIdx].id == lastSongId) {
                    lastIdx
                } else if (lastSongId > 0) {
                    val idx = finalQueue.indexOfFirst { it.id == lastSongId }
                    if (idx >= 0) idx else lastIdx.coerceIn(finalQueue.indices)
                } else {
                    lastIdx.coerceIn(finalQueue.indices)
                }

                val currentSongToRestore = finalQueue.getOrNull(finalIndex)
                val reliableDuration = if (currentSongToRestore != null && currentSongToRestore.durationMs > 0L) currentSongToRestore.durationMs else lastDuration
                val queueWithCorrectDuration = if (currentSongToRestore != null && currentSongToRestore.durationMs <= 0L && reliableDuration > 0L) {
                    finalQueue.toMutableList().apply {
                        this[finalIndex] = currentSongToRestore.copy(durationMs = reliableDuration)
                    }
                } else finalQueue

                withContext(Dispatchers.Main) {
                    if (savedRepeat == androidx.media3.common.Player.REPEAT_MODE_ALL) {
                        playbackManager.setRepeatMode(savedRepeat)
                    } else {
                        playbackManager.clearSessionRepeatOnAppClose()
                    }
                    if (playbackManager.playbackState.value.queue.isEmpty() && !playbackManager.player.isPlaying && !playbackManager.player.playWhenReady) {
                        playbackManager.restorePlaybackState(queueWithCorrectDuration, finalIndex, lastPos.coerceAtLeast(0L), reliableDuration)
                    }
                    val pendingAction = pendingWidgetAction
                    if (pendingAction != null) {
                        pendingWidgetAction = null
                        executeWidgetActionNow(pendingAction)
                    } else if (shouldAutoPlay && queueWithCorrectDuration.isNotEmpty() && !playbackManager.isVolumeZero()) {
                        playbackManager.play()
                    }
                }
            } else {
                withContext(Dispatchers.Main) {
                    if (savedRepeat == androidx.media3.common.Player.REPEAT_MODE_ALL) {
                        playbackManager.setRepeatMode(savedRepeat)
                    } else {
                        playbackManager.clearSessionRepeatOnAppClose()
                    }
                }
            }
        }

        // Automatically fetch lyrics when track changes and persist state
        val persistentSessionScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        playbackManager.onUpdatePlaybackSession = { sessionId, trackId, startedAt, endedAt, listenedDurationMs, sourceContext, totalDurationMs ->
            persistentSessionScope.launch {
                val currentType = scrobbleThresholdType.value
                val currentValue = scrobbleThresholdValue.value
                repository.recordPlaybackSession(
                    sessionId = sessionId,
                    trackId = trackId,
                    startedAt = startedAt,
                    endedAt = endedAt,
                    listenedDurationMs = listenedDurationMs,
                    sourceContext = sourceContext,
                    totalTrackDurationMs = totalDurationMs,
                    scrobbleThresholdType = currentType,
                    scrobbleThresholdValue = currentValue
                )
            }
        }

        var lastFetchedSongId: Long? = null
        var lastSavedSongId: Long = -1L
        var lastSavedPos: Long = -1L
        var lastSaveTime: Long = 0L
        var lastSavedIsPlaying: Boolean? = null
        var lastSavedQueueIndex: Int = -1
        var lastSavedQueueHash: Int = 0

        viewModelScope.launch {
            playbackState.collect { state ->
                val song = state.currentSong
                if (song != null) {
                    if (song.id != lastFetchedSongId) {
                        lastFetchedSongId = song.id
                        lyricsFetchJob?.cancel()
                        lyricsSearchResults.value = emptyList()
                        lastLyricsSearchSongId = null
                        lastLyricsSearchQuery = ""
                        cachedLyricsCandidates = emptyList()
                        _canUndoLyricsForCurrentSong.value = previousLyricsHistory.containsKey(song.id)
                        _transcribeErrorMessage.value = null
                        _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(song.id)
                        _currentLyrics.value = com.example.data.model.Lyrics(
                            songId = song.id,
                            plainLyrics = null,
                            syncedLyricsJson = null,
                            isCached = false,
                            source = "loading"
                        )
                        lyricsFetchJob = viewModelScope.launch(Dispatchers.IO) {
                            val fetched = lyricsFetcher.getOrFetchLyrics(song)
                            if (coroutineContext[kotlinx.coroutines.Job]?.isActive == true && playbackState.value.currentSong?.id == song.id) {
                                _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(song.id)
                                val latestDb = db.lyricsDao().getLyricsForSong(song.id)?.toDomainModel()
                                val effectiveLyrics = if (latestDb != null && (!latestDb.syncedLyricsJson.isNullOrBlank() || !latestDb.plainLyrics.isNullOrBlank())) {
                                    latestDb
                                } else {
                                    fetched
                                }
                                _currentLyrics.value = effectiveLyrics
                                com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), song.id, effectiveLyrics)
                                if (!effectiveLyrics.syncedLyricsJson.isNullOrBlank() || !effectiveLyrics.plainLyrics.isNullOrBlank()) {
                                    cloudSyncRepository.onLyricsUpdatedAsync(song.id)
                                }
                                refreshCacheSizes()
                            }
                            try {
                                if (song.artworkUri.isNullOrBlank()) {
                                    val resolvedUri = com.example.util.ArtworkManager.getOrExtractArtworkUri(getApplication(), song.id, song.path, song.albumId)
                                    if (!resolvedUri.isNullOrBlank()) {
                                        repository.updateSongArtwork(song.id, resolvedUri)
                                        val decoded = com.example.ui.components.ArtworkResolutionCache.decodeAndCacheThumbnail(getApplication(), song.id, resolvedUri, song.path)
                                        com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                                            songId = song.id,
                                            newArtworkUri = resolvedUri,
                                            path = song.path,
                                            preserveThumbnailCache = decoded != null
                                        )
                                        playbackManager.updateCurrentSongArtwork(song.id, resolvedUri, song.path)
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                    }

                    // Do not overwrite the user's saved Up-Next queue with a temporary Jam room queue
                    if (state.sourceContext != "JAM" && state.queue.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        val queueIdsSnapshot = state.queue.map { it.id }
                        val currentQueueHash = queueIdsSnapshot.hashCode()
                        val isTrackChange = song.id != lastSavedSongId
                        val isQueueChange = currentQueueHash != lastSavedQueueHash || state.queueIndex != lastSavedQueueIndex
                        val isPauseTransition = !state.isPlaying && lastSavedIsPlaying == true
                        val isThrottledTime = (now - lastSaveTime > 10000L) && kotlin.math.abs(state.positionMs - lastSavedPos) > 3000L
                        lastSavedIsPlaying = state.isPlaying

                        if (isTrackChange || isQueueChange || isPauseTransition || isThrottledTime) {
                            lastSavedSongId = song.id
                            lastSavedPos = state.positionMs
                            lastSaveTime = now
                            lastSavedQueueIndex = state.queueIndex
                            lastSavedQueueHash = currentQueueHash
                            val posSnapshot = state.positionMs
                            val idxSnapshot = state.queueIndex.coerceIn(queueIdsSnapshot.indices)
                            val durSnapshot = if (song.durationMs > 0L) song.durationMs else state.durationMs
                            preferences.saveLastPlaybackStateSync(
                                songId = song.id,
                                position = posSnapshot,
                                queueIds = queueIdsSnapshot,
                                queueIndex = idxSnapshot,
                                duration = durSnapshot
                            )
                            viewModelScope.launch(Dispatchers.IO) {
                                preferences.saveLastPlaybackState(
                                    songId = song.id,
                                    position = posSnapshot,
                                    queueIds = queueIdsSnapshot,
                                    queueIndex = idxSnapshot,
                                    duration = durSnapshot
                                )
                            }
                        }
                    }
                } else {
                    lyricsFetchJob?.cancel()
                    _currentLyrics.value = null
                    _currentLyricsOffsetMs.value = 0L
                    lastFetchedSongId = null
                    lastSavedIsPlaying = null
                }
            }
        }
    }

    fun scanLibrary(forceFullScan: Boolean? = null, showProgress: Boolean = true) {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val isFull = forceFullScan ?: preferences.fullDeviceScan.first()
            val minSec = preferences.ignoreAudioDuration.first()
            val maxSec = preferences.maxSongDuration.first()
            val maxMs = if (maxSec >= 300) Long.MAX_VALUE else maxSec * 1000L
            repository.scanLibrary(
                ignoreAudioDurationMs = minSec * 1000L,
                maxAudioDurationMs = maxMs,
                forceFullScan = isFull,
                showProgress = showProgress
            )
            if (preferences.storeIndexedSongsLocally.first()) {
                triggerLocalSongSyncIfEnabled(forceStart = true)
            }
        }
    }

    @Volatile
    private var lastAutoQuickScanTimeMs = 0L

    fun quickScanAndCleanLibrary(showProgress: Boolean = true) {
        if (quickScanJob?.isActive == true || scanJob?.isActive == true) return
        lastAutoQuickScanTimeMs = android.os.SystemClock.elapsedRealtime()
        quickScanJob = viewModelScope.launch(Dispatchers.IO) {
            val isFull = preferences.fullDeviceScan.first()
            val minSec = preferences.ignoreAudioDuration.first()
            val maxSec = preferences.maxSongDuration.first()
            val maxMs = if (maxSec >= 300) Long.MAX_VALUE else maxSec * 1000L
            repository.quickScanAndCleanLibrary(
                ignoreAudioDurationMs = minSec * 1000L,
                maxAudioDurationMs = maxMs,
                forceFullScan = isFull,
                skipIfAlreadyScanning = false,
                showProgress = showProgress
            )
            if (preferences.storeIndexedSongsLocally.first()) {
                triggerLocalSongSyncIfEnabled(forceStart = true)
            }
        }
    }

    /**
     * Triggered when the user enters the Home or Library screen.
     * Deduplicates rapid or simultaneous entries, reuses any active scan, respects storage permissions,
     * and runs a lightweight incremental quick scan silently in the background (without showing scan progress UI).
     */
    fun onScreenEnteredForAutoScan(screenName: String, force: Boolean = false): Boolean {
        val isOnboarded = isOnboardingCompleted.value || preferences.isOnboardingCompletedSync()
        if (!isOnboarded) return false

        val appContext = getApplication<android.app.Application>()
        if (!force && !hasReadAudioPermission(appContext)) return false

        if (scanJob?.isActive == true || quickScanJob?.isActive == true || repository.isScanActive()) {
            return false
        }

        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && lastAutoQuickScanTimeMs != 0L && (now - lastAutoQuickScanTimeMs) < 2_500L) {
            return false
        }
        lastAutoQuickScanTimeMs = now

        quickScanJob = viewModelScope.launch(Dispatchers.IO) {
            val isFull = preferences.fullDeviceScan.first()
            val minSec = preferences.ignoreAudioDuration.first()
            val maxSec = preferences.maxSongDuration.first()
            val maxMs = if (maxSec >= 300) Long.MAX_VALUE else maxSec * 1000L
            repository.quickScanAndCleanLibrary(
                ignoreAudioDurationMs = minSec * 1000L,
                maxAudioDurationMs = maxMs,
                forceFullScan = isFull,
                skipIfAlreadyScanning = true,
                showProgress = false
            )
            if (preferences.storeIndexedSongsLocally.first()) {
                triggerLocalSongSyncIfEnabled(forceStart = true)
            }
        }
        return true
    }

    private fun hasReadAudioPermission(context: android.content.Context): Boolean {
        if (com.example.util.StoragePermissionHelper.hasStoragePermission(context)) return true
        val permission = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            permission
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun addRecentSearch(query: String) {
        viewModelScope.launch {
            repository.addRecentSearch(query)
        }
    }

    fun deleteRecentSearch(query: String) {
        viewModelScope.launch {
            repository.deleteRecentSearch(query)
        }
    }

    fun clearRecentSearches() {
        viewModelScope.launch {
            repository.clearRecentSearches()
        }
    }

    fun playSong(song: Song, queue: List<Song> = allSongs.value, sourceContext: String = "UNKNOWN") {
        val index = queue.indexOfFirst { it.id == song.id }.let { if (it >= 0) it else queue.indexOf(song).coerceAtLeast(0) }
        playbackManager.playQueue(queue, index, sourceContext)
    }

    fun playQueueAtIndex(
        queue: List<Song>,
        startIndex: Int,
        sourceContext: String = "PREVIOUS_QUEUE",
        forceShuffle: Boolean? = false
    ) {
        if (queue.isEmpty()) return
        playbackManager.playQueue(
            songs = queue,
            startIndex = startIndex.coerceIn(0, queue.lastIndex),
            sourceContext = sourceContext,
            forceShuffle = forceShuffle
        )
    }

    fun restorePreviousQueue(
        snapshot: com.example.data.local.PreviousQueueSnapshot,
        resumeFromLastPosition: Boolean,
        startPlayback: Boolean = true,
        onResult: (com.example.data.local.PreviousQueueRestoreResult) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = playbackManager.restorePreviousQueueFromDb(
                snapshot = snapshot,
                resumeFromLastPosition = resumeFromLastPosition,
                startPlayback = startPlayback
            )
            onResult(result)
        }
    }

    fun makePlaylistFromPreviousQueue(
        playlistName: String,
        snapshot: com.example.data.local.PreviousQueueSnapshot,
        onResult: (playlistId: Long, addedCount: Int) -> Unit = { _, _ -> }
    ) {
        val cleanName = com.example.util.InputLimits.clampSingleLine(
            playlistName,
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        ).trim()
        if (cleanName.isBlank()) {
            onResult(-1L, 0)
            return
        }
        viewModelScope.launch {
            val (playlistId, addedCount) = repository.createPlaylistFromPreviousQueue(cleanName, snapshot)
            onResult(playlistId, addedCount)
        }
    }

    fun exportPreviousQueueToM3u(
        snapshot: com.example.data.local.PreviousQueueSnapshot,
        playlistName: String = snapshot.slotLabel,
        targetUri: Uri? = null,
        onResult: (success: Boolean, content: String) -> Unit = { _, _ -> }
    ): String {
        val availableSongs = snapshot.tracks.mapNotNull { track ->
            if (track.isAvailable) track.song else null
        }
        val m3uContent = com.example.scanner.M3uParser.exportM3u(
            playlistName = playlistName,
            songs = availableSongs
        )
        if (targetUri != null) {
            viewModelScope.launch {
                val written = withContext(Dispatchers.IO) {
                    runCatching {
                        getApplication<Application>().contentResolver.openOutputStream(targetUri)?.use { out ->
                            out.write(m3uContent.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } != null
                    }.getOrDefault(false)
                }
                onResult(written, m3uContent)
            }
        } else {
            onResult(availableSongs.isNotEmpty(), m3uContent)
        }
        return m3uContent
    }

    fun deletePreviousQueue(queueId: Long) {
        playbackManager.deletePreviousQueue(queueId)
    }

    fun playAll(songs: List<Song>, sourceContext: String = "UNKNOWN") {
        if (songs.isNotEmpty()) {
            // Respect the exact playlist/custom/sorted order even when shuffle mode was previously active
            playbackManager.playQueue(
                songs = songs,
                startIndex = 0,
                sourceContext = sourceContext,
                forceShuffle = false
            )
        }
    }

    fun deleteSong(song: Song, context: android.content.Context, onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            val (success, errorMsg) = repository.deleteSong(song, context)
            if (success) {
                playbackManager.removeSongFromQueueById(song.id)
                android.widget.Toast.makeText(context, "Deleted successfully", android.widget.Toast.LENGTH_SHORT).show()
                onResult?.invoke(true, null)
            } else {
                android.widget.Toast.makeText(context, errorMsg ?: "Failed to delete file from device", android.widget.Toast.LENGTH_LONG).show()
                onResult?.invoke(false, errorMsg)
            }
        }
    }

    fun togglePlayPause() = playbackManager.togglePlayPause()

    fun skipToNext() = playbackManager.skipToNext()

    fun skipToPrevious() = playbackManager.skipToPrevious()

    fun seekTo(positionMs: Long) = playbackManager.seekTo(positionMs)
    fun seekForward(deltaMs: Long) = playbackManager.seekForward(deltaMs)
    fun seekBackward(deltaMs: Long) = playbackManager.seekBackward(deltaMs)
    fun toggleShuffle(): String = playbackManager.toggleShuffle()
    fun shuffleAndPlay(songs: List<Song> = allSongs.value, sourceContext: String = "LIBRARY") {
        if (songs.isNotEmpty()) {
            playbackManager.playQueue(songs, startIndex = 0, sourceContext = sourceContext, forceShuffle = true)
        }
    }
    fun toggleRepeat() = playbackManager.toggleRepeat()
    fun setSongRepeatCount(song: Song, count: Int) = playbackManager.setSongRepeatCount(song, count)

    fun reorderQueue(fromIndex: Int, toIndex: Int) = playbackManager.reorderQueue(fromIndex, toIndex)
    fun updateQueueOrder(newQueue: List<Song>) = playbackManager.updateQueueOrder(newQueue)
    fun removeFromQueue(index: Int) = playbackManager.removeFromQueue(index)
    fun removeDuplicateSongsFromQueue(): Int = playbackManager.removeDuplicatesFromQueue()
    fun jumpToQueueIndex(index: Int) = playbackManager.jumpToQueueIndex(index)
    fun playNext(song: Song) = playbackManager.playNext(song)
    fun addToQueue(song: Song) = playbackManager.addToQueue(song)

    fun clearRecentlyPlayed() {
        viewModelScope.launch {
            repository.clearRecentlyPlayedHistory()
        }
    }

    fun updatePlaylistArtwork(playlistId: Long, artworkUri: String?) {
        viewModelScope.launch {
            val persistentUri = if (artworkUri != null) {
                com.example.util.ArtworkManager.persistPlaylistCover(getApplication(), playlistId, artworkUri)
            } else {
                null
            }
            repository.updatePlaylistArtwork(playlistId, persistentUri)
            if (selectedPlaylist.value?.id == playlistId) {
                val current = selectedPlaylist.value
                if (current != null) {
                    selectedPlaylist.value = current.copy(artworkUri = persistentUri)
                }
            }
        }
    }

    fun getTotalDurationPlayedBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Long> = repository.getTotalDurationPlayedBetween(startTime, endTime)
    fun getDailyListeningStats(days: Int = 7): Flow<List<com.example.data.model.DailyListeningStat>> = repository.getDailyListeningStats(days)
    fun getTimeOfDayDistribution(startTime: Long): Flow<com.example.data.model.TimeOfDayDistribution> = repository.getTimeOfDayDistribution(startTime)
    fun getTrackCountBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Int> = repository.getTrackCountBetween(startTime, endTime)
    fun getUniqueTrackCountBetween(startTime: Long, endTime: Long = 9223372036854775807L): Flow<Int> = repository.getUniqueTrackCountBetween(startTime, endTime)
    fun getMostPlayedSongsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 20): Flow<List<Song>> =
        combine(
            repository.getMostPlayedSongsBetween(startTime, endTime, maxOf(limit * 5, 100)),
            allSongs
        ) { historyTop, librarySongs ->
            val visibleById = librarySongs.associateBy { it.id }
            val filtered = if (visibleById.isNotEmpty()) {
                historyTop.filter { it.id in visibleById }
            } else {
                historyTop
            }
            if (filtered.size < limit && librarySongs.isNotEmpty()) {
                val includedIds = filtered.map { it.id }.toHashSet()
                val backfill = librarySongs
                    .asSequence()
                    .filter {
                        it.playCount > 0 &&
                            it.id !in includedIds &&
                            (startTime <= 0L || it.lastPlayed in startTime until endTime)
                    }
                    .sortedWith(compareByDescending<Song> { it.playCount }.thenByDescending { it.lastPlayed })
                    .take(limit - filtered.size)
                    .toList()
                (filtered + backfill).take(limit)
            } else {
                filtered.take(limit)
            }
        }
    fun getTopArtistsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<com.example.data.model.ArtistStat>> = repository.getTopArtistsBetween(startTime, endTime, limit)
    fun getTopAlbumsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<com.example.data.model.AlbumStat>> = repository.getTopAlbumsBetween(startTime, endTime, limit)
    fun getMostPlayedPlaylistsBetween(startTime: Long, endTime: Long = 9223372036854775807L, limit: Int = 10): Flow<List<Playlist>> = repository.getMostPlayedPlaylistsBetween(startTime, endTime, limit)

    @Volatile
    private var pendingWidgetAction: String? = null

    fun enqueueOrExecuteWidgetAction(action: String) {
        if (playbackManager.playbackState.value.queue.isNotEmpty()) {
            pendingWidgetAction = null
            executeWidgetActionNow(action)
        } else {
            pendingWidgetAction = action
        }
    }

    private fun executeWidgetActionNow(action: String) {
        when (action) {
            com.example.widget.WidgetUpdateManager.ACTION_WIDGET_PLAY_PAUSE -> {
                playbackManager.togglePlayPause()
            }
            com.example.widget.WidgetUpdateManager.ACTION_WIDGET_NEXT -> {
                playbackManager.skipToNext()
                if (!playbackManager.playbackState.value.isPlaying) {
                    playbackManager.play()
                }
            }
            com.example.widget.WidgetUpdateManager.ACTION_WIDGET_PREV -> {
                playbackManager.skipToPrevious()
                if (!playbackManager.playbackState.value.isPlaying) {
                    playbackManager.play()
                }
            }
            com.example.widget.WidgetUpdateManager.ACTION_WIDGET_FAVORITE -> {
                playbackState.value.currentSong?.let { toggleFavorite(it) }
            }
        }
        com.example.widget.WidgetUpdateManager.updateAllWidgets(getApplication(), playbackManager.playbackState.value)
    }

    fun toggleFavorite(song: Song) {
        val newFav = !song.isFavorite
        com.example.widget.WidgetUpdateManager.setFavoriteStateImmediate(getApplication(), song.id, newFav)
        playbackManager.updateSongFavoriteStatus(song.id, newFav)
        viewModelScope.launch(Dispatchers.IO) {
            repository.setFavorite(song.id, newFav, song.path)
        }
    }

    fun clearAllFavorites() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearAllFavorites()
        }
    }

    fun recordPlaylistPlay(playlistId: Long) {
        viewModelScope.launch {
            repository.recordPlaylistPlay(playlistId)
        }
    }

    fun selectPlaylist(playlist: Playlist?) {
        selectedPlaylist.value = playlist
    }

    fun selectSmartPlaylist(smartPlaylist: com.example.data.model.SmartPlaylist?) {
        selectedSmartPlaylist.value = smartPlaylist
    }

    fun createSmartPlaylist(smartPlaylist: com.example.data.model.SmartPlaylist) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                repository.createSmartPlaylist(smartPlaylist)
            }
        }
    }

    fun updateSmartPlaylist(
        previous: com.example.data.model.SmartPlaylist,
        updated: com.example.data.model.SmartPlaylist
    ) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                val saved = repository.updateSmartPlaylist(previous, updated)
                if (selectedSmartPlaylist.value?.id == previous.id) {
                    selectedSmartPlaylist.value = saved
                }
            }
        }
    }

    fun renameSmartPlaylist(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        newName: String
    ) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                val saved = repository.renameSmartPlaylist(smartPlaylist, newName)
                if (selectedSmartPlaylist.value?.id == smartPlaylist.id) {
                    selectedSmartPlaylist.value = saved
                }
            }
        }
    }

    fun updateSmartPlaylistArtwork(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        artworkUri: String?
    ) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                val coverId = -(smartPlaylist.id.coerceAtLeast(1L) + 1_000_000L)
                val persistentUri = if (!artworkUri.isNullOrBlank()) {
                    com.example.util.ArtworkManager.persistPlaylistCover(getApplication(), coverId, artworkUri)
                } else {
                    null
                }
                com.example.ui.components.PlaylistCoverCache.invalidateAutoCollageCache()
                val saved = repository.updateSmartPlaylistArtwork(smartPlaylist, persistentUri)
                if (selectedSmartPlaylist.value?.id == smartPlaylist.id) {
                    selectedSmartPlaylist.value = saved
                }
            }
        }
    }

    fun playSmartPlaylist(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        forceShuffle: Boolean = false
    ) {
        val songs = smartPlaylist.filterSongs(allSongs.value)
        if (songs.isNotEmpty()) {
            playbackManager.playQueue(songs, startIndex = 0, sourceContext = "SMART_PLAYLIST", forceShuffle = forceShuffle)
        }
    }

    fun playSmartPlaylistNext(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        onAdded: ((Int) -> Unit)? = null
    ) {
        val songs = smartPlaylist.filterSongs(allSongs.value)
        if (songs.isNotEmpty()) {
            playbackManager.playNext(songs)
            onAdded?.invoke(songs.size)
        }
    }

    fun addSmartPlaylistToQueue(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        onAdded: ((Int) -> Unit)? = null
    ) {
        val songs = smartPlaylist.filterSongs(allSongs.value)
        if (songs.isNotEmpty()) {
            playbackManager.addToQueue(songs)
            onAdded?.invoke(songs.size)
        }
    }

    fun reorderSmartPlaylistSongs(
        smartPlaylist: com.example.data.model.SmartPlaylist,
        orderedSongs: List<Song>
    ) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                val saved = repository.saveSmartPlaylistTrackOrder(smartPlaylist, orderedSongs)
                if (selectedSmartPlaylist.value?.id == smartPlaylist.id) {
                    selectedSmartPlaylist.value = saved
                }
            }
        }
    }

    fun resetSmartPlaylistTrackOrder(smartPlaylist: com.example.data.model.SmartPlaylist) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                val saved = repository.resetSmartPlaylistTrackOrder(smartPlaylist)
                if (selectedSmartPlaylist.value?.id == smartPlaylist.id) {
                    selectedSmartPlaylist.value = saved
                }
            }
        }
    }

    fun reorderSmartPlaylists(orderedPlaylists: List<com.example.data.model.SmartPlaylist>) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                repository.reorderSmartPlaylists(orderedPlaylists)
            }
        }
    }

    fun deleteSmartPlaylist(id: Long) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                repository.deleteSmartPlaylist(id)
                if (selectedSmartPlaylist.value?.id == id) {
                    selectedSmartPlaylist.value = null
                }
            }
        }
    }


    fun createPlaylist(name: String) {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            name.trim(),
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        )
        if (safeName.isBlank()) return
        viewModelScope.launch {
            repository.createPlaylist(safeName)
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        val safeName = com.example.util.InputLimits.clampSingleLine(
            newName.trim(),
            com.example.util.InputLimits.MAX_PLAYLIST_NAME_LENGTH
        )
        if (safeName.isBlank()) return
        viewModelScope.launch {
            repository.renamePlaylist(playlistId, safeName)
            if (selectedPlaylist.value?.id == playlistId) {
                selectedPlaylist.value = selectedPlaylist.value?.copy(name = safeName)
            }
        }
    }

    fun createPlaylistWithSongs(name: String, songs: List<Song>, onCreated: (Long) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val createdIds = repository.createPlaylistsWithSongsBatch(listOf(name to songs.map { it.id }))
            val playlistId = createdIds.firstOrNull()?.first ?: repository.createPlaylist(name)
            withContext(Dispatchers.Main) {
                onCreated(playlistId)
            }
        }
    }

    /**
     * Issue #6: Batch-imports multiple M3U playlists in a single background transaction.
     */
    fun createPlaylistsWithSongsBatch(
        playlistsBatch: List<Pair<String, List<Song>>>,
        onCompleted: (List<Long>) -> Unit = {}
    ) {
        if (playlistsBatch.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val batchPayload = playlistsBatch.map { (playlistName, songList) ->
                playlistName to songList.map { it.id }
            }
            val createdIds = repository.createPlaylistsWithSongsBatch(batchPayload).map { it.first }
            withContext(Dispatchers.Main) {
                onCompleted(createdIds)
            }
        }
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val addAtTop = preferences.playlistAddSongPosition.first() == "TOP"
            val added = repository.addSongToPlaylist(playlistId, songId, addAtTop)
            onResult(added)
        }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch {
            repository.removeSongFromPlaylist(playlistId, songId)
        }
    }

    suspend fun getPlaylistsContainingSong(songId: Long): List<com.example.data.model.Playlist> {
        return repository.getPlaylistsContainingSong(songId)
    }

    fun removeDuplicateSongsFromPlaylist(playlistId: Long, onResult: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val count = repository.removeDuplicateSongsFromPlaylist(playlistId)
            onResult(count)
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch {
            repository.deletePlaylist(playlistId)
            if (selectedPlaylist.value?.id == playlistId) {
                selectedPlaylist.value = null
            }
        }
    }


    fun playPlaylist(playlistId: Long, forceShuffle: Boolean = false) {
        viewModelScope.launch {
            recordPlaylistPlay(playlistId)
            val songs = repository.getPlaylistSongs(playlistId).first()
            if (songs.isNotEmpty()) {
                playbackManager.playQueue(songs, startIndex = 0, sourceContext = "PLAYLIST", forceShuffle = forceShuffle)
            }
        }
    }

    fun playPlaylistNext(playlistId: Long, onAdded: ((Int) -> Unit)? = null) {
        viewModelScope.launch {
            val songs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                repository.getPlaylistSongs(playlistId).first()
            }
            if (songs.isNotEmpty()) {
                playbackManager.playNext(songs)
                onAdded?.invoke(songs.size)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                recordPlaylistPlay(playlistId)
            }
        }
    }

    fun addPlaylistToQueue(playlistId: Long, onAdded: ((Int) -> Unit)? = null) {
        viewModelScope.launch {
            val songs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                repository.getPlaylistSongs(playlistId).first()
            }
            if (songs.isNotEmpty()) {
                playbackManager.addToQueue(songs)
                onAdded?.invoke(songs.size)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                recordPlaylistPlay(playlistId)
            }
        }
    }

    fun getPlaylistSongs(playlistId: Long): Flow<List<Song>> {
        return repository.getPlaylistSongs(playlistId)
    }

    suspend fun getPlaylistSongsOnce(playlistId: Long): List<Song> = withContext(Dispatchers.IO) {
        repository.getPlaylistSongs(playlistId).first()
    }

    fun reorderPlaylistSongs(playlistId: Long, newSongs: List<Song>) = viewModelScope.launch(Dispatchers.IO) {
        if (newSongs.isEmpty()) return@launch
        repository.updatePlaylistSongOrder(playlistId, newSongs.map { it.id })
    }

    fun addFolder(path: String, name: String, isExcluded: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.addFolder(path, name, isExcluded)
            if (preferences.isOnboardingCompleted.first()) {
                scanLibrary()
            }
        }
    }

    fun removeFolder(path: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.removeFolder(path)
            if (preferences.isOnboardingCompleted.first()) {
                scanLibrary()
            }
        }
    }

    fun completeOnboarding(isSystemDark: Boolean = false) {
        _isOnboardingCompleted.value = true
        showSplash.value = false
        viewModelScope.launch(Dispatchers.IO) {
            if (!preferences.isNowPlayingUserOverriddenSync()) {
                val pairedNowPlaying = defaultNowPlayingLayoutForTheme(themeMode.value, isSystemDark)
                preferences.setNowPlayingLayout(pairedNowPlaying, isUserExplicit = false)
                if (!preferences.isWaveformUserOverriddenSync()) {
                    preferences.setWaveformStyle(defaultWaveformForNowPlayingLayout(pairedNowPlaying), isUserExplicit = false)
                }
            }
            preferences.setOnboardingCompleted(true)
            scanner.startAutoDetection()
        }
    }

    fun setSleepTimerMode(mode: String) {
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setSleepTimerMode(mode)
            }
        }
    }

    fun startSleepTimerMinutes(minutes: Int, finishLastSong: Boolean = sleepTimerFinishLastSong.value) {
        sleepTimerManager.startTimerMinutes(minutes, finishLastSong)
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setSleepTimerMode("TIME")
                preferences.setSleepTimerFinishLastSong(finishLastSong)
            }
        }
    }

    fun startSleepTimerSongs(count: Int) {
        playbackManager.startTrackSleepTimer(count)
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setSleepTimerMode("SONGS")
            }
        }
    }

    fun addSleepTimerMinutes(minutes: Int): Boolean = sleepTimerManager.addMinutes(minutes)

    fun addSleepTimerSongs(count: Int): Boolean = sleepTimerManager.addSongs(count)

    fun setSleepTimerFinishLastSong(enabled: Boolean) {
        sleepTimerManager.setFinishLastSong(enabled)
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                preferences.setSleepTimerFinishLastSong(enabled)
            }
        }
    }

    fun cancelSleepTimer() = sleepTimerManager.cancelTimer()

    fun associateCustomLrc(song: Song, lrcContent: String) {
        if (playbackState.value.currentSong?.id == song.id) {
            lyricsFetchJob?.cancel()
        }
        viewModelScope.launch(Dispatchers.IO) {
            val embeddedOffset = com.example.util.LrcParser.extractOffsetFromLrc(lrcContent)
            if (embeddedOffset != null) {
                preferences.setLyricsSyncOffsetMs(song.id, embeddedOffset)
                com.example.widget.WidgetUpdateManager.updateLyricsOffset(getApplication(), song.id, embeddedOffset)
                cloudSyncRepository.onLyricsOffsetChangedAsync(song.id, embeddedOffset)
            }
            val currentOffsetMs = preferences.getLyricsSyncOffsetMs(song.id)
            val (plain, synced) = com.example.util.LrcParser.parseLrcContent(lrcContent)
            val entity = com.example.data.local.LyricsEntity(
                songId = song.id,
                plainLyrics = plain,
                syncedLyricsJson = synced,
                isCached = false,
                source = "Custom File",
                updatedAt = System.currentTimeMillis()
            )
            db.lyricsDao().insertLyrics(entity)
            com.example.util.LrcParser.writeCachedLrcFile(
                context = getApplication(),
                songId = song.id,
                plainLyrics = plain,
                syncedLyricsJson = synced,
                offsetMs = currentOffsetMs
            )
            com.example.util.LrcParser.writeCompanionLrcForSong(
                context = getApplication(),
                songPath = song.path,
                songTitle = song.displayTitle,
                plainLyrics = plain,
                syncedLyricsJson = synced,
                rawLrcContent = lrcContent,
                offsetMs = currentOffsetMs
            )
            val domainLyrics = entity.toDomainModel()
            withContext(Dispatchers.Main) {
                if (playbackState.value.currentSong?.id == song.id) {
                    _currentLyricsOffsetMs.value = currentOffsetMs
                    _currentLyrics.value = domainLyrics
                }
            }
            com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), song.id, domainLyrics)
            cloudSyncRepository.onLyricsUpdatedAsync(song.id)
            refreshCacheSizes()
        }
    }


    fun searchLyricsCandidates(query: String, forceRefresh: Boolean = false) {
        val targetSongId = playbackState.value.currentSong?.id
        val cleanQuery = query.trim()

        if (!forceRefresh && targetSongId != null && targetSongId == lastLyricsSearchSongId && cleanQuery.equals(lastLyricsSearchQuery, ignoreCase = true) && cachedLyricsCandidates.isNotEmpty()) {
            lyricsSearchResults.value = cachedLyricsCandidates
            return
        }

        viewModelScope.launch {
            isSearchingLyrics.value = true
            if (targetSongId != lastLyricsSearchSongId) {
                lyricsSearchResults.value = emptyList()
            }
            val results = lyricsFetcher.searchAvailableLyrics(cleanQuery)
            lyricsSearchResults.value = results
            lastLyricsSearchSongId = targetSongId
            lastLyricsSearchQuery = cleanQuery
            cachedLyricsCandidates = results
            isSearchingLyrics.value = false
        }
    }

    fun applySelectedLyrics(candidate: com.example.service.LyricsCandidate) {
        val song = playbackState.value.currentSong ?: return
        lyricsFetchJob?.cancel()
        viewModelScope.launch {
            previousLyricsHistory[song.id] = _currentLyrics.value
            _canUndoLyricsForCurrentSong.value = true
            val updatedLyrics = lyricsFetcher.saveSelectedLyrics(
                songId = song.id,
                plainLyrics = candidate.plainLyrics,
                syncedLyricsRaw = candidate.syncedLyricsRaw,
                source = candidate.source,
                songPath = song.path,
                songTitle = song.displayTitle
            )
            if (playbackState.value.currentSong?.id == song.id) {
                _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(song.id)
                _currentLyrics.value = updatedLyrics
            }
            com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), song.id, updatedLyrics)
            cloudSyncRepository.onLyricsUpdatedAsync(song.id)
            refreshCacheSizes()
        }
    }

    fun forceFetchLyrics(song: Song) {
        if (playbackState.value.currentSong?.id == song.id) {
            lyricsFetchJob?.cancel()
        }
        val isCurrentPlaying = playbackState.value.currentSong?.id == song.id
        if (isCurrentPlaying) {
            _currentLyrics.value = com.example.data.model.Lyrics(songId = song.id, plainLyrics = null, syncedLyricsJson = null, isCached = false, source = "loading")
        }
        val job = viewModelScope.launch {
            try {
                val fetched = lyricsFetcher.getOrFetchLyrics(song, forceRefresh = true)
                if (isCurrentPlaying && playbackState.value.currentSong?.id == song.id) {
                    _currentLyrics.value = fetched
                }
                com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), song.id, fetched)
                if (!fetched.syncedLyricsJson.isNullOrBlank() || !fetched.plainLyrics.isNullOrBlank()) {
                    cloudSyncRepository.onLyricsUpdatedAsync(song.id)
                }
            } catch (e: Exception) {
                if (isCurrentPlaying && playbackState.value.currentSong?.id == song.id) {
                    _currentLyrics.value = com.example.data.model.Lyrics(songId = -1)
                }
            }
        }
        if (isCurrentPlaying) {
            lyricsFetchJob = job
        }
    }

    suspend fun getLyricsTextForSong(song: Song): String {
        val l = lyricsFetcher.getOrFetchLyrics(song) ?: return ""
        if (!l.syncedLyricsJson.isNullOrBlank()) {
            val formatted = com.example.util.LrcParser.formatSyncedJsonToLrc(l.syncedLyricsJson)
            if (!formatted.isNullOrBlank()) return formatted
        }
        return l.plainLyrics ?: ""
    }

    fun updateSongTags(
        song: Song,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newGenre: String? = null,
        newYear: Int? = null,
        newTrackNumber: Int? = null,
        newArtworkUri: String?,
        newLyrics: String,
        onSuccess: () -> Unit = {}
    ) {
        val wasCurrentSong = playbackState.value.currentSong?.id == song.id
        if (wasCurrentSong) {
            lyricsFetchJob?.cancel()
        }
        val capturedResumePosMs = if (wasCurrentSong) playbackManager.currentPositionMs.coerceAtLeast(0L) else null
        val capturedWasPlaying = if (wasCurrentSong) playbackManager.playbackState.value.isPlaying else null
        viewModelScope.launch {
            val updatedSong = withContext(Dispatchers.IO) {
                repository.updateSongTags(
                    song = song,
                    newTitle = newTitle,
                    newArtist = newArtist,
                    newAlbum = newAlbum,
                    newArtworkUri = newArtworkUri,
                    newLyrics = newLyrics,
                    context = getApplication(),
                    newGenre = newGenre,
                    newYear = newYear,
                    newTrackNumber = newTrackNumber
                )
            }
            val finalArt = updatedSong.artworkUri ?: com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(getApplication(), updatedSong.id, updatedSong.path)
            com.example.util.ArtworkManager.invalidateNotificationArtwork(updatedSong.id, updatedSong.path)
            if (!finalArt.isNullOrBlank()) {
                val decodedThumb = withContext(Dispatchers.IO) {
                    com.example.ui.components.ArtworkResolutionCache.decodeAndCacheFullResBitmap(
                        context = getApplication(),
                        songId = updatedSong.id,
                        uriStr = finalArt,
                        path = updatedSong.path,
                        forceReplace = true
                    )
                    com.example.ui.components.ArtworkResolutionCache.decodeAndCacheThumbnail(
                        context = getApplication(),
                        songId = updatedSong.id,
                        uriStr = finalArt,
                        path = updatedSong.path,
                        forceReplace = true
                    )
                }
                com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(
                    songId = updatedSong.id,
                    newArtworkUri = finalArt,
                    path = updatedSong.path,
                    preserveThumbnailCache = decodedThumb != null
                )
                try {
                    val bmp = com.example.util.ArtworkManager.decodeBitmapFromUri(getApplication(), finalArt, 512)
                    if (bmp != null) {
                        if (decodedThumb == null) {
                            com.example.ui.components.ArtworkResolutionCache.cacheDecodedBitmapAsThumbnail(updatedSong.id, bmp, updatedSong.path)
                        }
                        com.example.util.ArtworkManager.putCachedNotificationBitmap(updatedSong.id, bmp, updatedSong.path)
                        val stream = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, stream)
                        com.example.util.ArtworkManager.putNotificationArtwork(updatedSong.id, stream.toByteArray(), bmp, updatedSong.path)
                    }
                } catch (_: Throwable) {}
            } else {
                com.example.ui.components.ArtworkResolutionCache.notifyArtworkChanged(updatedSong.id, null, updatedSong.path)
            }
            com.example.widget.WidgetBitmapRenderer.invalidateSong(updatedSong.id)
            val savedEntity = withContext(Dispatchers.IO) {
                db.lyricsDao().getLyricsForSong(updatedSong.id)
            }
            val resolvedLyrics = savedEntity?.toDomainModel()
                ?: if (newLyrics.isBlank()) {
                    com.example.data.model.Lyrics(songId = updatedSong.id, plainLyrics = null, syncedLyricsJson = null, isCached = false, source = "none")
                } else {
                    lyricsFetcher.getOrFetchLyrics(updatedSong)
                }
            if (wasCurrentSong) {
                val sourceChanged = updatedSong.path != song.path ||
                    updatedSong.contentUriString != song.contentUriString
                if (sourceChanged) {
                    playbackManager.reloadSongAfterFileEdit(
                        updatedSong = updatedSong,
                        resumePositionMs = capturedResumePosMs,
                        wasPlaying = capturedWasPlaying,
                        forceMediaItemReload = true
                    )
                } else {
                    // Metadata/artwork edits are persisted in Room/ManualTagStore/internal cache
                    // without modifying the audio file on disk — update live without interrupting playback!
                    playbackManager.updateSongInQueue(updatedSong)
                }
            } else {
                playbackManager.updateSongInQueue(updatedSong)
            }
            if (!finalArt.isNullOrBlank()) {
                playbackManager.updateCurrentSongArtwork(updatedSong.id, finalArt, updatedSong.path)
            } else if (!com.example.util.ManualTagStore.isArtworkManuallyEdited(getApplication(), updatedSong.id, updatedSong.path)) {
                playbackManager.refreshCurrentSongArtworkIfNeeded(updatedSong)
            }
            playbackManager.notifyLiveMetadataChanged()
            com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), updatedSong.id, resolvedLyrics)
            com.example.widget.WidgetUpdateManager.forceRefreshMetadata(getApplication(), playbackState.value)
            com.example.service.MusicPlaybackService.instance?.triggerNotificationUpdate()
            if (playbackState.value.currentSong?.id == updatedSong.id) {
                _currentLyrics.value = resolvedLyrics
                _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(updatedSong.id)
                val artUri = updatedSong.artworkUri
                if (!artUri.isNullOrBlank()) {
                    val extracted = com.example.util.ArtworkColorExtractor.extractPrimaryColor(getApplication(), artUri)
                    _dynamicArtworkColor.value = extracted
                } else {
                    _dynamicArtworkColor.value = null
                }
            }
            if (newLyrics.isNotBlank()) {
                cloudSyncRepository.onLyricsUpdatedAsync(updatedSong.id)
            }
            refreshCacheSizes()
            onSuccess()
        }
    }

    fun getLyricsSyncOffset(songId: Long): Long {
        return preferences.getLyricsSyncOffsetMs(songId)
    }

    fun setLyricsSyncOffset(songId: Long, offsetMs: Long) {
        if (songId <= 0L) return
        preferences.setLyricsSyncOffsetMs(songId, offsetMs)
        if (playbackState.value.currentSong?.id == songId) {
            _currentLyricsOffsetMs.value = offsetMs
        }
        pendingOffsetSongId = songId
        offsetPersistenceJob?.cancel()
        offsetPersistenceJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(350L)
            persistLyricsOffsetToDiskAndCloud(songId, offsetMs)
        }
    }

    fun flushPendingLyricsOffset(songId: Long) {
        if (songId <= 0L) return
        if (offsetPersistenceJob?.isActive == true && pendingOffsetSongId == songId) {
            offsetPersistenceJob?.cancel()
            val offsetMs = preferences.getLyricsSyncOffsetMs(songId)
            offsetPersistenceJob = viewModelScope.launch(Dispatchers.IO) {
                persistLyricsOffsetToDiskAndCloud(songId, offsetMs)
            }
        }
    }

    private suspend fun persistLyricsOffsetToDiskAndCloud(songId: Long, offsetMs: Long) {
        try {
            com.example.widget.WidgetUpdateManager.updateLyricsOffset(getApplication(), songId, offsetMs)
            val lyrics = db.lyricsDao().getLyricsForSong(songId)
            val song = db.songDao().getSongById(songId)
            if (lyrics != null && (!lyrics.plainLyrics.isNullOrBlank() || !lyrics.syncedLyricsJson.isNullOrBlank())) {
                com.example.util.LrcParser.writeCachedLrcFile(
                    context = getApplication(),
                    songId = songId,
                    plainLyrics = lyrics.plainLyrics,
                    syncedLyricsJson = lyrics.syncedLyricsJson,
                    offsetMs = offsetMs
                )
                if (song != null && song.path.isNotBlank()) {
                    com.example.util.LrcParser.writeCompanionLrcForSong(
                        context = getApplication(),
                        songPath = song.path,
                        songTitle = song.toDomainModel().displayTitle,
                        plainLyrics = lyrics.plainLyrics,
                        syncedLyricsJson = lyrics.syncedLyricsJson,
                        offsetMs = offsetMs
                    )
                }
            }
            cloudSyncRepository.onLyricsOffsetChangedAsync(songId, offsetMs)
            cloudSyncRepository.onLyricsUpdatedAsync(songId)
        } catch (_: Exception) {}
    }

    // =========================================================================
    // AUDIO TRANSCRIBE & LYRICS TRANSLATION (GEMINI AI ENGINE)
    // =========================================================================

    fun setTranscribeTranslateEnabled(enabled: Boolean, onNeedsKey: (() -> Unit)? = null) = viewModelScope.launch {
        preferences.setTranscribeTranslateEnabled(enabled)
        if (enabled && !secureApiKeyStore.hasApiKey()) {
            onNeedsKey?.invoke()
        }
    }

    fun saveUserApiKey(rawKey: String, onResult: (Boolean, String?) -> Unit) = viewModelScope.launch {
        _isKeyValidating.value = true
        _keyValidationErrorMessage.value = null
        val validation = geminiLyricsService.validateApiKey(rawKey)
        if (validation.isSuccess) {
            val saved = secureApiKeyStore.saveApiKey(rawKey)
            if (saved) {
                preferences.setTranscribeTranslateEnabled(true)
                _hasUserApiKey.value = true
                _maskedApiKey.value = secureApiKeyStore.getMaskedApiKey()
                _isKeyValidating.value = false
                onResult(true, null)
            } else {
                _isKeyValidating.value = false
                val msg = "Unable to store API key securely on device."
                _keyValidationErrorMessage.value = msg
                onResult(false, msg)
            }
        } else {
            _isKeyValidating.value = false
            val ex = validation.exceptionOrNull()
            val msg = if (ex is java.io.IOException) {
                "Network error connecting to Gemini API. Please check your internet connection."
            } else {
                ex?.message ?: "Invalid Gemini API key. Please check your key and try again."
            }
            _keyValidationErrorMessage.value = msg
            onResult(false, msg)
        }
    }

    fun deleteUserApiKey() = viewModelScope.launch {
        secureApiKeyStore.deleteApiKey()
        _hasUserApiKey.value = false
        _maskedApiKey.value = null
        _keyValidationErrorMessage.value = null
    }

    fun clearKeyValidationError() {
        _keyValidationErrorMessage.value = null
    }

    fun setAudioTranscribeMode(mode: String) = viewModelScope.launch {
        preferences.setAudioTranscribeMode(mode)
    }

    fun setAudioTranscribeTargetLang(langCode: String) = viewModelScope.launch {
        preferences.setAudioTranscribeTargetLang(langCode)
    }

    fun clearTranscribeError() {
        _transcribeErrorMessage.value = null
    }

    fun cancelTranscribeOrTranslate() {
        activeTranscribeJob?.cancel()
        activeTranscribeJob = null
        geminiLyricsService.cancelActiveOperations()
        _isTranscribingLyrics.value = false
        _transcribeStatusMessage.value = null
        _transcribeErrorMessage.value = null
    }

    fun translateLyricsForSong(song: Song, targetLanguage: TranscribeLanguage) {
        if (_isTranscribingLyrics.value) return
        activeTranscribeJob = viewModelScope.launch(Dispatchers.IO) {
            val current = _currentLyrics.value
            if (current == null || (current.plainLyrics.isNullOrBlank() && current.syncedLyricsJson.isNullOrBlank())) {
                withContext(Dispatchers.Main) {
                    _transcribeErrorMessage.value = "Lyrics are required for translation. Please use Transcribe Audio or add lyrics for this track."
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            val sourceHash = LyricsTranslationCache.computeSourceLyricsHash(current.plainLyrics, current.syncedLyricsJson)
            val cached = LyricsTranslationCache.get(
                context = getApplication(),
                songId = song.id,
                mode = AudioTranscribeMode.TRANSLATE,
                targetLang = targetLanguage,
                sourceLyricsHash = sourceHash
            )

            if (cached != null && (!cached.plainLyrics.isBlank() || !cached.syncedLyricsJson.isNullOrBlank())) {
                withContext(Dispatchers.Main) {
                    _transcribeLyricsPreview.value = com.example.service.transcription.TranscribeLyricsPreview(
                        song = song,
                        mode = AudioTranscribeMode.TRANSLATE,
                        targetLanguage = targetLanguage,
                        plainLyrics = cached.plainLyrics,
                        syncedLyricsJson = cached.syncedLyricsJson,
                        source = "Translated (${targetLanguage.englishName})"
                    )
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            val apiKey = secureApiKeyStore.getApiKey()
            if (apiKey.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    _transcribeErrorMessage.value = "API key required. Please add your key in Settings → Audio & Sound."
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                _isTranscribingLyrics.value = true
                _transcribeStatusMessage.value = "Translating lyrics to ${targetLanguage.englishName}..."
                _transcribeErrorMessage.value = null
            }

            try {
                val inputLrc = if (!current.syncedLyricsJson.isNullOrBlank()) {
                    com.example.util.LrcParser.formatSyncedJsonToLrc(current.syncedLyricsJson) ?: (current.plainLyrics ?: "")
                } else {
                    current.plainLyrics ?: ""
                }

                val result = geminiLyricsService.translateLyrics(
                    existingLrc = inputLrc,
                    targetLanguage = targetLanguage,
                    apiKey = apiKey,
                    onStatusUpdate = { status ->
                        _transcribeStatusMessage.value = status
                    }
                )
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    if (ex is kotlinx.coroutines.CancellationException) throw ex
                    val err = if (ex is SecurityException) {
                        ex.message ?: "There was an error validating your API key. Please check Settings → Audio & Sound."
                    } else if (ex is java.io.IOException) {
                        "Network error connecting to translation service. Please check your internet connection."
                    } else {
                        ex?.message ?: "Lyrics translation failed."
                    }
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = err
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                val (plainResult, syncedJsonResult) = result.getOrThrow()
                LyricsTranslationCache.put(
                    context = getApplication(),
                    songId = song.id,
                    mode = AudioTranscribeMode.TRANSLATE,
                    targetLang = targetLanguage,
                    sourceLyricsHash = sourceHash,
                    plainLyrics = plainResult,
                    syncedLyricsJson = syncedJsonResult
                )

                if (plainResult.isBlank() && syncedJsonResult.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = "Translation returned an empty result."
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    _transcribeLyricsPreview.value = com.example.service.transcription.TranscribeLyricsPreview(
                        song = song,
                        mode = AudioTranscribeMode.TRANSLATE,
                        targetLanguage = targetLanguage,
                        plainLyrics = plainResult,
                        syncedLyricsJson = syncedJsonResult,
                        source = "Translated (${targetLanguage.englishName})"
                    )
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (e is SecurityException) {
                        _transcribeErrorMessage.value = e.message ?: "There was an error validating your API key. Please check Settings → Audio & Sound."
                    } else if (e is java.io.IOException) {
                        _transcribeErrorMessage.value = "Network error connecting to translation service. Please check your internet connection."
                    } else {
                        _transcribeErrorMessage.value = e.message ?: "Translation error occurred"
                    }
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            }
        }
    }

    fun transcribeAudioForSong(
        song: Song,
        targetLanguage: TranscribeLanguage
    ) {
        if (_isTranscribingLyrics.value) return
        activeTranscribeJob = viewModelScope.launch(Dispatchers.IO) {
            val cached = LyricsTranslationCache.get(
                context = getApplication(),
                songId = song.id,
                mode = AudioTranscribeMode.TRANSCRIBE,
                targetLang = targetLanguage,
                sourceLyricsHash = null
            )

            if (cached != null && (!cached.plainLyrics.isBlank() || !cached.syncedLyricsJson.isNullOrBlank())) {
                withContext(Dispatchers.Main) {
                    _transcribeLyricsPreview.value = com.example.service.transcription.TranscribeLyricsPreview(
                        song = song,
                        mode = AudioTranscribeMode.TRANSCRIBE,
                        targetLanguage = targetLanguage,
                        plainLyrics = cached.plainLyrics,
                        syncedLyricsJson = cached.syncedLyricsJson,
                        source = "Transcribed (${targetLanguage.englishName})"
                    )
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            val apiKey = secureApiKeyStore.getApiKey()
            if (apiKey.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    _transcribeErrorMessage.value = "API key required. Please add your key in Settings → Audio & Sound."
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                _isTranscribingLyrics.value = true
                _transcribeStatusMessage.value = "Transcribing vocals..."
                _transcribeErrorMessage.value = null
            }

            try {
                val targetFile = File(song.path)
                if (!targetFile.exists() || targetFile.length() == 0L) {
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = "Audio file not accessible: ${song.displayTitle}"
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                val result = geminiLyricsService.transcribeAudio(
                    audioFile = targetFile,
                    song = song,
                    targetLanguage = targetLanguage,
                    apiKey = apiKey,
                    onStatusUpdate = { status ->
                        _transcribeStatusMessage.value = status
                    }
                )
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    if (ex is kotlinx.coroutines.CancellationException) throw ex
                    val err = if (ex is SecurityException) {
                        ex.message ?: "There was an error validating your API key. Please check Settings → Audio & Sound."
                    } else if (ex is java.io.IOException) {
                        "Network error connecting to transcription service. Please check your internet connection."
                    } else {
                        ex?.message ?: "Audio transcription failed."
                    }
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = err
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                val (plainResult, syncedJsonResult) = result.getOrThrow()
                LyricsTranslationCache.put(
                    context = getApplication(),
                    songId = song.id,
                    mode = AudioTranscribeMode.TRANSCRIBE,
                    targetLang = targetLanguage,
                    sourceLyricsHash = null,
                    plainLyrics = plainResult,
                    syncedLyricsJson = syncedJsonResult
                )

                if (plainResult.isBlank() && syncedJsonResult.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = "Transcription returned an empty result."
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    _transcribeLyricsPreview.value = com.example.service.transcription.TranscribeLyricsPreview(
                        song = song,
                        mode = AudioTranscribeMode.TRANSCRIBE,
                        targetLanguage = targetLanguage,
                        plainLyrics = plainResult,
                        syncedLyricsJson = syncedJsonResult,
                        source = "Transcribed (${targetLanguage.englishName})"
                    )
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (e is SecurityException) {
                        _transcribeErrorMessage.value = e.message ?: "There was an error validating your API key. Please check Settings → Audio & Sound."
                    } else if (e is java.io.IOException) {
                        _transcribeErrorMessage.value = "Network error connecting to transcription service. Please check your internet connection."
                    } else {
                        _transcribeErrorMessage.value = e.message ?: "Transcription error occurred"
                    }
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            }
        }
    }

    fun saveTranscribedLyrics(preview: com.example.service.transcription.TranscribeLyricsPreview) {
        if (playbackState.value.currentSong?.id == preview.song.id) {
            lyricsFetchJob?.cancel()
        }
        viewModelScope.launch(Dispatchers.IO) {
        previousLyricsHistory[preview.song.id] = _currentLyrics.value

        val entity = com.example.data.local.LyricsEntity(
            songId = preview.song.id,
            plainLyrics = preview.plainLyrics,
            syncedLyricsJson = preview.syncedLyricsJson,
            isCached = false,
            source = preview.source,
            updatedAt = System.currentTimeMillis()
        )
        db.lyricsDao().insertLyrics(entity)
        cloudSyncRepository.onLyricsUpdatedAsync(preview.song.id)

        val currentOffsetMs = preferences.getLyricsSyncOffsetMs(preview.song.id)
        val lrcContent = com.example.util.LrcParser.formatLyricsToLrcContent(
            plainLyrics = preview.plainLyrics,
            syncedLyricsJson = preview.syncedLyricsJson,
            offsetMs = currentOffsetMs
        ) ?: preview.plainLyrics

        val audioBaseName = preview.song.path.takeIf { it.isNotBlank() }?.let { java.io.File(it).nameWithoutExtension }
        val rawTitle = audioBaseName?.takeIf { it.isNotBlank() } ?: preview.song.title.ifBlank { preview.song.displayTitle }
        val safeFileName = rawTitle.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "song_${preview.song.id}" }
        val lrcFileName = "$safeFileName.lrc"

        try {
            if (preview.song.path.isNotBlank()) {
                com.example.util.LrcParser.writeCompanionLrcForSong(
                    context = getApplication(),
                    songPath = preview.song.path,
                    songTitle = preview.song.displayTitle,
                    plainLyrics = preview.plainLyrics,
                    syncedLyricsJson = preview.syncedLyricsJson,
                    rawLrcContent = lrcContent,
                    offsetMs = currentOffsetMs
                )
            }

            com.example.util.LrcParser.writeCachedLrcFile(
                context = getApplication(),
                songId = preview.song.id,
                plainLyrics = preview.plainLyrics,
                syncedLyricsJson = preview.syncedLyricsJson,
                offsetMs = currentOffsetMs
            )

            try {
                com.example.util.AudioTagWriter.writeAudioTags(
                    context = getApplication(),
                    songPath = preview.song.path,
                    contentUriString = preview.song.contentUriString,
                    songId = preview.song.id,
                    newTitle = preview.song.title,
                    newArtist = preview.song.artist,
                    newAlbum = preview.song.album,
                    newArtworkUri = preview.song.artworkUri,
                    newLyrics = lrcContent
                )
            } catch (_: Exception) {}

        } catch (e: Exception) {
            android.util.Log.w("MusicViewModel", "Could not write local .lrc file: ${e.message}")
        }

        val domainLyrics = entity.toDomainModel()
        withContext(Dispatchers.Main) {
            if (playbackState.value.currentSong?.id == preview.song.id) {
                _currentLyrics.value = domainLyrics
                _canUndoLyricsForCurrentSong.value = true
            }
            com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), preview.song.id, domainLyrics)
            _transcribeLyricsPreview.value = null
            android.widget.Toast.makeText(
                getApplication(),
                "Saved lyrics to song folder as $lrcFileName",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
        }
    }

    fun discardTranscribedLyrics() {
        _transcribeLyricsPreview.value = null
    }

    /**
     * Re-runs the transcription or translation process for the previewed song,
     * invalidating the local cache and passing the previous attempt to Gemini so
     * misheard words, script mistakes, or timing drifts are corrected.
     */
    fun retranscribeLyrics(preview: com.example.service.transcription.TranscribeLyricsPreview) {
        if (_isTranscribingLyrics.value) return
        activeTranscribeJob = viewModelScope.launch(Dispatchers.IO) {
            val previousDraft = if (!preview.syncedLyricsJson.isNullOrBlank()) {
                com.example.util.LrcParser.formatSyncedJsonToLrc(preview.syncedLyricsJson) ?: preview.plainLyrics
            } else {
                preview.plainLyrics
            }

            val current = _currentLyrics.value
            val sourceHash = if (preview.mode == AudioTranscribeMode.TRANSLATE && current != null) {
                LyricsTranslationCache.computeSourceLyricsHash(current.plainLyrics, current.syncedLyricsJson)
            } else null

            LyricsTranslationCache.invalidate(
                context = getApplication(),
                songId = preview.song.id,
                mode = preview.mode,
                targetLang = preview.targetLanguage,
                sourceLyricsHash = sourceHash
            )

            val apiKey = secureApiKeyStore.getApiKey()
            if (apiKey.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    _transcribeErrorMessage.value = "API key required. Please add your key in Settings → Audio & Sound."
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                _transcribeLyricsPreview.value = null
                _isTranscribingLyrics.value = true
                _transcribeStatusMessage.value = if (preview.mode == AudioTranscribeMode.TRANSLATE) {
                    "Refining translated lyrics (${preview.targetLanguage.englishName})..."
                } else {
                    "Refining vocal transcription..."
                }
                _transcribeErrorMessage.value = null
            }

            try {
                val result = if (preview.mode == AudioTranscribeMode.TRANSLATE) {
                    val inputLrc = if (current != null && !current.syncedLyricsJson.isNullOrBlank()) {
                        com.example.util.LrcParser.formatSyncedJsonToLrc(current.syncedLyricsJson) ?: (current.plainLyrics ?: previousDraft)
                    } else {
                        current?.plainLyrics?.takeIf(String::isNotBlank) ?: previousDraft
                    }
                    geminiLyricsService.translateLyrics(
                        existingLrc = inputLrc,
                        targetLanguage = preview.targetLanguage,
                        apiKey = apiKey,
                        previousAttempt = previousDraft,
                        onStatusUpdate = { status ->
                            _transcribeStatusMessage.value = status
                        }
                    )
                } else {
                    val targetFile = File(preview.song.path)
                    if (!targetFile.exists() || targetFile.length() == 0L) {
                        withContext(Dispatchers.Main) {
                            _transcribeErrorMessage.value = "Audio file not accessible: ${preview.song.displayTitle}"
                            _isTranscribingLyrics.value = false
                            _transcribeStatusMessage.value = null
                        }
                        return@launch
                    }
                    geminiLyricsService.transcribeAudio(
                        audioFile = targetFile,
                        song = preview.song,
                        targetLanguage = preview.targetLanguage,
                        apiKey = apiKey,
                        previousAttempt = previousDraft,
                        onStatusUpdate = { status ->
                            _transcribeStatusMessage.value = status
                        }
                    )
                }

                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    if (ex is kotlinx.coroutines.CancellationException) throw ex
                    val err = when (ex) {
                        is SecurityException -> {
                            ex.message ?: "There was an error validating your API key. Please check Settings → Audio & Sound."
                        }
                        is java.io.IOException -> "Network error connecting to transcription service. Please check your internet connection."
                        else -> ex?.message ?: "Re-transcription failed."
                    }
                    withContext(Dispatchers.Main) {
                        _transcribeErrorMessage.value = err
                        _isTranscribingLyrics.value = false
                        _transcribeStatusMessage.value = null
                    }
                    return@launch
                }

                val (plainResult, syncedJsonResult) = result.getOrThrow()
                LyricsTranslationCache.put(
                    context = getApplication(),
                    songId = preview.song.id,
                    mode = preview.mode,
                    targetLang = preview.targetLanguage,
                    sourceLyricsHash = sourceHash,
                    plainLyrics = plainResult,
                    syncedLyricsJson = syncedJsonResult
                )

                withContext(Dispatchers.Main) {
                    _transcribeLyricsPreview.value = com.example.service.transcription.TranscribeLyricsPreview(
                        song = preview.song,
                        mode = preview.mode,
                        targetLanguage = preview.targetLanguage,
                        plainLyrics = plainResult,
                        syncedLyricsJson = syncedJsonResult,
                        source = if (preview.mode == AudioTranscribeMode.TRANSLATE) {
                            "Translated (${preview.targetLanguage.englishName})"
                        } else {
                            "Transcribed (${preview.targetLanguage.englishName})"
                        }
                    )
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _transcribeErrorMessage.value = e.message ?: "Re-transcription error occurred"
                    _isTranscribingLyrics.value = false
                    _transcribeStatusMessage.value = null
                }
            }
        }
    }

    fun undoLyricsChanges(songId: Long) = viewModelScope.launch(Dispatchers.IO) {
        if (playbackState.value.currentSong?.id == songId) {
            lyricsFetchJob?.cancel()
        }
        if (!previousLyricsHistory.containsKey(songId)) return@launch
        val previous = previousLyricsHistory.remove(songId)

        if (previous == null || (previous.plainLyrics.isNullOrBlank() && previous.syncedLyricsJson.isNullOrBlank())) {
            db.lyricsDao().deleteLyrics(songId)
            val song = db.songDao().getSongById(songId)
            com.example.util.LrcParser.deleteAllMatchingLocalLrcFiles(
                context = getApplication(),
                songId = songId,
                songPath = song?.path ?: "",
                songTitle = song?.title
            )
            withContext(Dispatchers.Main) {
                if (playbackState.value.currentSong?.id == songId) {
                    _currentLyrics.value = null
                    _currentLyricsOffsetMs.value = preferences.getLyricsSyncOffsetMs(songId)
                    _canUndoLyricsForCurrentSong.value = false
                }
                com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), songId, null)
            }
        } else {
            val currentOffsetMs = preferences.getLyricsSyncOffsetMs(songId)
            val entity = com.example.data.local.LyricsEntity(
                songId = songId,
                plainLyrics = previous.plainLyrics,
                syncedLyricsJson = previous.syncedLyricsJson,
                isCached = previous.isCached,
                source = previous.source,
                updatedAt = System.currentTimeMillis()
            )
            db.lyricsDao().insertLyrics(entity)
            com.example.util.LrcParser.writeCachedLrcFile(
                context = getApplication(),
                songId = songId,
                plainLyrics = entity.plainLyrics,
                syncedLyricsJson = entity.syncedLyricsJson,
                offsetMs = currentOffsetMs
            )
            val song = db.songDao().getSongById(songId)
            if (song != null && song.path.isNotBlank()) {
                com.example.util.LrcParser.writeCompanionLrcForSong(
                    context = getApplication(),
                    songPath = song.path,
                    songTitle = song.title,
                    plainLyrics = entity.plainLyrics,
                    syncedLyricsJson = entity.syncedLyricsJson,
                    offsetMs = currentOffsetMs
                )
            }
            cloudSyncRepository.onLyricsUpdatedAsync(songId)
            val restoredLyrics = entity.toDomainModel()
            withContext(Dispatchers.Main) {
                if (playbackState.value.currentSong?.id == songId) {
                    _currentLyrics.value = restoredLyrics
                    _currentLyricsOffsetMs.value = currentOffsetMs
                    _canUndoLyricsForCurrentSong.value = false
                }
                com.example.widget.WidgetUpdateManager.syncLyricsFromApp(getApplication(), songId, restoredLyrics)
            }
        }
    }

    suspend fun getWrappedDataForPeriod(startTime: Long, endTime: Long = 9223372036854775807L): WrappedData {
        return repository.getWrappedDataForPeriod(startTime, endTime)
    }

    /**
     * Resets all user-configurable settings across Audio, UI, Home Feed, Playback,
     * Cache, Library, and Privacy to their factory defaults.
     *
     * CRITICAL: Does NOT delete any stored Gemini API key in SecureApiKeyStore;
     * instead, because the default for Transcribe/Translate Lyrics is OFF (false),
     * it simply turns the toggle off while preserving the stored API key.
     * Also preserves account login, library songs, playlists, favorites, and history.
     */
    fun resetToDefaultSettings(onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            preferences.resetToDefaultSettings()

            // Immediately synchronize live PlaybackManager / Equalizer runtime state with defaults
            equalizerManager.applyPreset("NORMAL")
            playbackManager.setAudioBalance(0.0f)
            playbackManager.isVoiceBoostEnabled = false
            playbackManager.isNormalizeAudioEnabled = false
            _voiceBoostAutoDisabledMessage.value = null
            playbackManager.fadeInMs = 1000
            playbackManager.fadeOutMs = 1000
            playbackManager.crossfadeDurationSec = 0
            playbackManager.gaplessPlayback = true
            playbackManager.addToQueuePosition = "BOTTOM"
            cancelSleepTimer()

            // Refresh launcher widget theme to default DARK
            com.example.widget.WidgetUpdateManager.forceRefreshTheme(getApplication(), playbackState.value)

            // Trigger cloud settings sync if signed in
            cloudSyncRepository.onSettingsChangedAsync()

            onComplete()
        }
    }

    override fun onCleared() {
        if (timeChangeReceiverRegistered) {
            try {
                getApplication<Application>().unregisterReceiver(themeScheduleTimeChangeReceiver)
            } catch (_: Throwable) {}
            timeChangeReceiverRegistered = false
        }
        audioRouteManager.unregister()
        castManager.stopDiscovery()
        super.onCleared()
    }
}
