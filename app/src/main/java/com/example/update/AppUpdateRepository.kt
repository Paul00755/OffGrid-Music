package com.example.update

import android.content.Context
import com.example.BuildConfig
import com.example.data.local.UserPreferencesRepository
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Repository responsible for checking, caching, and handling GitHub releases and FCM updates.
 */
class AppUpdateRepository(
    private val context: Context,
    private val preferences: UserPreferencesRepository,
    private var httpClient: OkHttpClient = defaultHttpClient()
) {

    private val checkMutex = Mutex()

    @Volatile
    private var hasAutoCheckedThisOpen: Boolean = false

    private val _updateState = MutableStateFlow<UpdateCheckResult>(UpdateCheckResult.Idle)
    val updateState: StateFlow<UpdateCheckResult> = _updateState.asStateFlow()

    /**
     * Parses the installed app version directly from [BuildConfig.VERSION_NAME].
     * Does not pass [BuildConfig.VERSION_CODE] as fallbackBuildNumber because VERSION_CODE is a static
     * manifest integer (e.g. 5) rather than a GitHub CI run number (-build.X).
     */
    var installedVersionOverrideForTest: AppVersion? = null

    val installedVersion: AppVersion
        get() = installedVersionOverrideForTest ?: AppVersion.parse(BuildConfig.VERSION_NAME)

    init {
        // Ensure FCM topic subscription is synchronized on app startup without requiring user login
        syncTopicSubscription(preferences.getUpdateNotificationsEnabledSync())
    }

    internal fun setHttpClientForTesting(client: OkHttpClient) {
        this.httpClient = client
    }

    /**
     * Marks that the app is returning to the foreground on a fresh open so the next automatic
     * update check queries GitHub even if a release was published while the user was using the app earlier.
     */
    fun onAppEnteredForegroundFromBackground() {
        hasAutoCheckedThisOpen = false
    }

    /**
     * Checks GitHub for the latest stable (successful build) release.
     * Always queries GitHub once on each fresh app open (cold launch or background-to-foreground return)
     * so newly published releases are surfaced on next open, while enforcing [COOLDOWN_MS] for repeated
     * automatic checks within the same active foreground session.
     */
    suspend fun checkForUpdates(isManual: Boolean = false): UpdateCheckResult = withContext(Dispatchers.IO) {
        checkMutex.withLock {
            val now = System.currentTimeMillis()
            val lastCheck = preferences.lastUpdateCheckTimestamp.first()
            val dismissedTag = preferences.dismissedUpdateTag.first()
            val currentInstalled = installedVersion

            // 1. Cooldown check for duplicate automatic checks within the same foreground open session
            if (!isManual && hasAutoCheckedThisOpen && lastCheck > 0L && (now - lastCheck) < COOLDOWN_MS) {
                val cachedJson = preferences.cachedLatestReleaseJson.first()
                if (cachedJson.isNotBlank()) {
                    val cachedRelease = ReleaseInfo.fromJsonString(cachedJson)
                    if (cachedRelease != null && cachedRelease.version.isNewerThan(currentInstalled)) {
                        val isDismissed = cachedRelease.tagName.equals(dismissedTag, ignoreCase = true)
                        val result = UpdateCheckResult.UpdateAvailable(cachedRelease, isDismissed = isDismissed)
                        _updateState.value = result
                        return@withLock result
                    } else if (cachedRelease != null) {
                        val result = UpdateCheckResult.UpToDate(currentInstalled.displayString)
                        _updateState.value = result
                        return@withLock result
                    }
                }
            }

            _updateState.value = UpdateCheckResult.Checking

            val request = Request.Builder()
                .url(GITHUB_RELEASES_API_URL)
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "OffGrid-Music-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    when (response.code) {
                        200 -> {
                            val bodyString = response.body?.string().orEmpty()
                            val trimmedBody = bodyString.trim()

                            val resolvedRelease: ReleaseInfo?
                            val cachePayload: String

                            if (trimmedBody.startsWith("[")) {
                                val releases = ReleaseInfo.parseReleaseListJson(trimmedBody)
                                if (releases.isEmpty()) {
                                    hasAutoCheckedThisOpen = true
                                    val upToDate = UpdateCheckResult.UpToDate(currentInstalled.displayString)
                                    _updateState.value = upToDate
                                    return@withLock upToDate
                                }
                                preferences.setCachedRecentReleasesJson(
                                    ReleaseInfo.serializeReleaseListJson(releases.take(10))
                                )
                                val latest = releases.first()
                                val newerReleases = releases.filter { it.version.isNewerThan(currentInstalled) }
                                resolvedRelease = if (newerReleases.size > 1) {
                                    latest.copy(body = ReleaseInfo.aggregateChangelogBodies(newerReleases))
                                } else {
                                    latest
                                }
                                cachePayload = resolvedRelease.toCacheJsonString()
                            } else {
                                resolvedRelease = ReleaseInfo.fromJsonString(bodyString)
                                cachePayload = bodyString
                            }

                            val release = resolvedRelease
                            if (release == null) {
                                // Note: Do NOT update lastUpdateCheckTimestamp on invalid/draft/prerelease data
                                val err = UpdateCheckResult.Error("No valid stable release found")
                                _updateState.value = err
                                return@withLock err
                            }

                            // Persist verified stable release cache (with aggregated notes if multi-release) and check timestamp
                            preferences.setCachedLatestReleaseJson(cachePayload)
                            preferences.setLastUpdateCheckTimestamp(now)
                            hasAutoCheckedThisOpen = true

                            val isNewer = release.version.isNewerThan(currentInstalled)
                            // Manual checks explicitly requested by the user always show the dialog even if previously dismissed
                            val isDismissed = if (isManual) {
                                false
                            } else {
                                release.tagName.equals(dismissedTag, ignoreCase = true)
                            }

                            val result = if (isNewer) {
                                UpdateCheckResult.UpdateAvailable(release, isDismissed = isDismissed)
                            } else {
                                UpdateCheckResult.UpToDate(currentInstalled.displayString)
                            }
                            _updateState.value = result
                            result
                        }
                        304 -> {
                            preferences.setLastUpdateCheckTimestamp(now)
                            hasAutoCheckedThisOpen = true
                            val cachedJson = preferences.cachedLatestReleaseJson.first()
                            val cachedRelease = ReleaseInfo.fromJsonString(cachedJson)
                            val result = if (cachedRelease != null && cachedRelease.version.isNewerThan(currentInstalled)) {
                                val isDismissed = if (isManual) false else cachedRelease.tagName.equals(dismissedTag, ignoreCase = true)
                                UpdateCheckResult.UpdateAvailable(cachedRelease, isDismissed = isDismissed)
                            } else {
                                UpdateCheckResult.UpToDate(currentInstalled.displayString)
                            }
                            _updateState.value = result
                            result
                        }
                        404 -> {
                            // Repository has no published stable releases yet
                            hasAutoCheckedThisOpen = true
                            val upToDate = UpdateCheckResult.UpToDate(currentInstalled.displayString)
                            _updateState.value = upToDate
                            upToDate
                        }
                        403, 429 -> {
                            // Rate limit exceeded - do NOT overwrite lastUpdateCheckTimestamp
                            val rateLimited = UpdateCheckResult.RateLimited("API rate limit exceeded. Please try again later.")
                            _updateState.value = rateLimited
                            rateLimited
                        }
                        else -> {
                            val err = UpdateCheckResult.Error("GitHub response: ${response.code}")
                            _updateState.value = err
                            err
                        }
                    }
                }
            } catch (_: IOException) {
                val offline = UpdateCheckResult.Offline("No network connection")
                _updateState.value = offline
                offline
            } catch (e: Exception) {
                val err = UpdateCheckResult.Error(e.message ?: "Check failed")
                _updateState.value = err
                err
            }
        }
    }

    /**
     * Re-opens the update dialog if an update is already known to be available, or runs a manual check.
     */
    suspend fun reopenOrCheckForUpdates(): UpdateCheckResult {
        val current = _updateState.value
        if (current is UpdateCheckResult.UpdateAvailable) {
            val undismissed = current.copy(isDismissed = false)
            _updateState.value = undismissed
            return undismissed
        }
        return checkForUpdates(isManual = true)
    }

    /**
     * Fetches and returns update notes for the currently installed version plus the last
     * [maxCount - 1] previous versions (default: 6 versions total — current + 5 previous),
     * using GitHub releases with local caching and bundled fallback when offline.
     */
    suspend fun getRecentUpdateNotes(
        maxCount: Int = 6,
        forceRefresh: Boolean = false
    ): List<ReleaseInfo> = withContext(Dispatchers.IO) {
        val targetCount = maxCount.coerceIn(1, 10)
        val currentInstalled = installedVersion
        var parsedReleases = runCatching {
            ReleaseInfo.parseReleaseListJson(preferences.cachedRecentReleasesJson.first())
        }.getOrDefault(emptyList())

        val needNetworkFetch = forceRefresh ||
            parsedReleases.size < targetCount ||
            parsedReleases.none { sameMajorMinorPatch(it.version, currentInstalled) }

        if (needNetworkFetch) {
            val fetched = runCatching {
                val request = Request.Builder()
                    .url(GITHUB_RELEASES_API_URL)
                    .header("Accept", "application/vnd.github.v3+json")
                    .header("User-Agent", "OffGrid-Music-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (response.code == 200) {
                        val raw = response.body?.string().orEmpty().trim()
                        if (raw.startsWith("[")) {
                            val list = ReleaseInfo.parseReleaseListJson(raw)
                            if (list.isNotEmpty()) {
                                preferences.setCachedRecentReleasesJson(
                                    ReleaseInfo.serializeReleaseListJson(list.take(15))
                                )
                            }
                            list
                        } else emptyList()
                    } else emptyList()
                }
            }.getOrDefault(emptyList())
            if (fetched.isNotEmpty()) {
                parsedReleases = fetched
            }
        }

        // Also incorporate cached single latest release if it matches current or older
        if (parsedReleases.isEmpty()) {
            val singleCached = runCatching {
                ReleaseInfo.fromJsonString(preferences.cachedLatestReleaseJson.first())
            }.getOrNull()
            if (singleCached != null) {
                parsedReleases = listOf(singleCached)
            }
        }

        selectRecentUpdateNotes(
            releases = parsedReleases,
            installedVersion = currentInstalled,
            maxCount = targetCount
        )
    }

    /**
     * Records a peer's observed OffGrid version from a Jam session or invitation.
     * If the peer is running a newer version than installed locally, updates [_updateState] immediately
     * so both the Jam version gate and in-app update dialog know an update is required.
     */
    fun recordObservedPeerVersion(rawVersion: String?) {
        val trimmed = rawVersion?.trim().orEmpty()
        if (trimmed.isBlank()) return
        val peerVer = AppVersion.parse(trimmed)
        if (!peerVer.isValid || peerVer.isPreRelease) return
        if (!peerVer.isNewerThan(installedVersion)) return

        val normalizedTag = if (peerVer.buildNumber > 0L) {
            "v${peerVer.major}.${peerVer.minor}.${peerVer.patch}-build.${peerVer.buildNumber}"
        } else {
            "v${peerVer.major}.${peerVer.minor}.${peerVer.patch}"
        }
        onRemoteReleaseNotification(
            tagName = normalizedTag,
            title = "OffGrid Music ${peerVer.displayString}",
            notes = "• Latest OffGrid Music release required to create or join Jam sessions.",
            releaseUrl = GITHUB_RELEASES_URL,
            forceShowDialog = false
        )
    }

    /**
     * Fast pre-flight verification before creating or joining a Jam session to ensure the user has
     * the latest stable version of OffGrid Music installed.
     */
    suspend fun verifyLatestVersionForJam(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val current = _updateState.value
        if (current is UpdateCheckResult.UpdateAvailable) {
            return@withContext current
        }
        val currentInstalled = installedVersion
        val cachedJson = runCatching { preferences.cachedLatestReleaseJson.first() }.getOrDefault("")
        if (cachedJson.isNotBlank()) {
            val cachedRelease = ReleaseInfo.fromJsonString(cachedJson)
            if (cachedRelease != null && cachedRelease.version.isNewerThan(currentInstalled)) {
                val avail = UpdateCheckResult.UpdateAvailable(cachedRelease, isDismissed = false)
                _updateState.value = avail
                return@withContext avail
            }
        }
        val lastCheck = runCatching { preferences.lastUpdateCheckTimestamp.first() }.getOrDefault(0L)
        val now = System.currentTimeMillis()
        if (lastCheck > 0L && (now - lastCheck) < 10 * 60_000L && current is UpdateCheckResult.UpToDate) {
            return@withContext current
        }
        val freshResult = kotlinx.coroutines.withTimeoutOrNull(3_500L) {
            checkForUpdates(isManual = true)
        }
        freshResult ?: _updateState.value
    }

    /**
     * Ingests release metadata received from an FCM push notification or notification tap intent,
     * ensuring consistent state between FCM notifications and the in-app update dialog without duplicates.
     */
    fun onRemoteReleaseNotification(
        tagName: String,
        title: String,
        notes: String,
        releaseUrl: String,
        apkUrl: String? = null,
        forceShowDialog: Boolean = false
    ): Boolean {
        val resolvedVersion = ReleaseInfo.resolveVersion(tagName, title, null, notes)
        if (!resolvedVersion.isValid || resolvedVersion.isPreRelease) return false
        if (!resolvedVersion.isNewerThan(installedVersion)) return false

        val normalizedTag = if (tagName.isBlank() || tagName.equals("latest", ignoreCase = true)) {
            if (resolvedVersion.buildNumber > 0L) {
                "v${resolvedVersion.major}.${resolvedVersion.minor}.${resolvedVersion.patch}-build.${resolvedVersion.buildNumber}"
            } else {
                "v${resolvedVersion.major}.${resolvedVersion.minor}.${resolvedVersion.patch}"
            }
        } else {
            tagName.trim()
        }

        val dismissedTag = preferences.getDismissedUpdateTagSync()
        val isDismissed = if (forceShowDialog) {
            false
        } else {
            normalizedTag.equals(dismissedTag, ignoreCase = true)
        }

        val current = _updateState.value
        if (current is UpdateCheckResult.UpdateAvailable &&
            current.release.tagName.equals(normalizedTag, ignoreCase = true)
        ) {
            if (forceShowDialog && current.isDismissed) {
                _updateState.value = current.copy(isDismissed = false)
            }
            return true
        }

        val safeUrl = releaseUrl.takeIf { it.startsWith("https://github.com/") }
            ?: "$GITHUB_REPO_URL/releases/tag/$normalizedTag"

        val releaseInfo = ReleaseInfo(
            tagName = normalizedTag,
            name = title.ifBlank { "OffGrid Music $normalizedTag" },
            body = notes.ifBlank { "• Stability improvements and new features." },
            publishedAt = "",
            htmlUrl = safeUrl,
            apkDownloadUrl = LATEST_APK_DOWNLOAD_URL,
            version = resolvedVersion
        )

        _updateState.value = UpdateCheckResult.UpdateAvailable(
            release = releaseInfo,
            isDismissed = isDismissed
        )
        return true
    }

    /**
     * Marks the given release tag as dismissed so it won't auto-popup on the Home screen.
     * Newer release tags will not match [tagName] and will still be shown automatically.
     */
    suspend fun dismissRelease(tagName: String) {
        preferences.setDismissedUpdateTag(tagName)
        val current = _updateState.value
        if (current is UpdateCheckResult.UpdateAvailable &&
            current.release.tagName.equals(tagName, ignoreCase = true)
        ) {
            _updateState.value = current.copy(isDismissed = true)
        }
    }

    /**
     * Synchronizes FCM topic subscription for app updates with user preferences.
     * Does not require user authentication.
     */
    fun syncTopicSubscription(enabled: Boolean) {
        try {
            val messaging = FirebaseMessaging.getInstance()
            if (enabled) {
                messaging.subscribeToTopic(UPDATE_TOPIC)
            } else {
                messaging.unsubscribeFromTopic(UPDATE_TOPIC)
            }
        } catch (_: Throwable) {
            // Gracefully ignore if Firebase is uninitialized or Google Play Services is unavailable
        }
    }

    companion object {
        const val GITHUB_REPO_URL = "https://github.com/Paul00755/OffGrid-Music"
        const val GITHUB_RELEASES_URL = "https://github.com/Paul00755/OffGrid-Music/releases"
        const val LATEST_APK_DOWNLOAD_URL = "https://github.com/Paul00755/OffGrid-Music/releases/latest/download/OffGrid-Music.apk"
        const val GITHUB_LATEST_RELEASE_URL = "https://api.github.com/repos/Paul00755/OffGrid-Music/releases/latest"
        const val GITHUB_RELEASES_API_URL = "https://api.github.com/repos/Paul00755/OffGrid-Music/releases?per_page=15"
        const val UPDATE_TOPIC = "offgrid_updates"
        const val COOLDOWN_MS = 4 * 3600 * 1000L // 4 hours

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()

        @Volatile
        private var INSTANCE: AppUpdateRepository? = null

        fun getInstance(context: Context): AppUpdateRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppUpdateRepository(
                    context.applicationContext,
                    UserPreferencesRepository.getInstance(context)
                ).also { INSTANCE = it }
            }
        }

        internal fun sameMajorMinorPatch(a: AppVersion, b: AppVersion): Boolean =
            a.isValid && b.isValid && a.major == b.major && a.minor == b.minor && a.patch == b.patch

        /**
         * Selects the currently installed version plus the last [maxCount - 1] previous versions
         * (sorted newest-first, deduplicated by major.minor.patch). If fewer than [maxCount]
         * releases are available from GitHub/cache (for example while offline), fills missing
         * version slots with clean bundled highlights without overwriting real GitHub notes.
         */
        internal fun selectRecentUpdateNotes(
            releases: List<ReleaseInfo>,
            installedVersion: AppVersion,
            maxCount: Int = 6
        ): List<ReleaseInfo> {
            val limit = maxCount.coerceIn(1, 10)
            val dedupedBySemver = LinkedHashMap<String, ReleaseInfo>()

            val eligible = releases
                .filter { rel ->
                    if (!installedVersion.isValid || !rel.version.isValid) true
                    else !rel.version.isNewerThan(installedVersion) || sameMajorMinorPatch(rel.version, installedVersion)
                }
                .sortedWith { a, b ->
                    when {
                        b.version.isNewerThan(a.version) -> 1
                        a.version.isNewerThan(b.version) -> -1
                        else -> 0
                    }
                }

            for (rel in eligible) {
                val key = if (rel.version.isValid) {
                    "${rel.version.major}.${rel.version.minor}.${rel.version.patch}"
                } else {
                    rel.tagName.trim().lowercase()
                }
                val existing = dedupedBySemver[key]
                if (existing == null || rel.body.length > existing.body.length) {
                    dedupedBySemver[key] = rel
                }
            }

            if (installedVersion.isValid) {
                val expectedVersions = (0 until limit).mapNotNull { offset ->
                    val targetPatch = installedVersion.patch - offset
                    if (targetPatch >= 0) {
                        AppVersion.parse("${installedVersion.major}.${installedVersion.minor}.$targetPatch")
                            .takeIf { it.isValid }
                            ?.let { it to offset }
                    } else null
                }

                // Prefer real GitHub notes when present; only synthesize fallback for missing slots
                for ((ver, offset) in expectedVersions) {
                    val key = "${ver.major}.${ver.minor}.${ver.patch}"
                    if (!dedupedBySemver.containsKey(key) && dedupedBySemver.size < limit) {
                        dedupedBySemver[key] = buildBundledFallbackRelease(ver, offset)
                    }
                }
            }

            return dedupedBySemver.values
                .sortedWith { a, b ->
                    when {
                        b.version.isNewerThan(a.version) -> 1
                        a.version.isNewerThan(b.version) -> -1
                        else -> 0
                    }
                }
                .take(limit)
        }

        private fun buildBundledFallbackRelease(version: AppVersion, offsetFromCurrent: Int): ReleaseInfo {
            val label = "v${version.major}.${version.minor}.${version.patch}"
            val body = when (offsetFromCurrent) {
                0 -> """
                ### Highlights
                - Polished Light Mode Hero Spotlight card, richer Dark & AMOLED Double Tone Gradients, and smoother Crossfade audio transitions
                - Upgraded Onboarding experience with Neon Studio set as the default Now Playing screen across all themes
                - Improved responsive layout scaling across small phones, foldables, and tablets
                - Expanded Update Notes in Settings to display the current release plus the last 5 previous versions

                ### Fixes
                - Eliminated Crossfade audio transition stutters and added quick toggle guidance in Audio settings
                """.trimIndent()
                1 -> """
                ### Highlights
                - Refined OffGrid Jam synchronization to stay locked without audio pauses, speed jitter, or echo
                - Upgraded cross-device Jam song matching using audio fingerprints, phonetic titles, filenames, and album duration matching
                - Added automatic 2-day cloud cleanup for expired Jam sessions and invitations
                - Added Update Notes in Settings to review release highlights

                ### Fixes
                - Fixed playback speed processor crashes and stale media URI file-not-found recovery
                """.trimIndent()
                2 -> """
                ### Highlights
                - Compact Sleep Timer redesign with interactive clock dial and dedicated track queue selector
                - Added Double Tone Gradient Look toggle under UI Gradient Effect settings
                - Improved full-queue audio normalization consistency and smoother phone-call resume transitions

                ### Improvements
                - Sharper casting notification artwork, smoother Home sidebar navigation, and refined artwork color extraction
                """.trimIndent()
                3 -> """
                ### Highlights
                - Faster TV & Cast connection handshake with live Playing in TV indicators across all Now Playing styles
                - Added breaking-heart undo favorite animation across the app and widgets
                - Fixed Play All ordering when Shuffle mode is enabled and monochrome artwork color extraction

                ### Improvements
                - Higher-resolution Suggestions feed artwork and crisp monochrome notification icons
                """.trimIndent()
                4 -> """
                ### Highlights
                - Introduced OffGrid Jam multi-device listening rooms with QR invites and shared song queues
                - Added real-time synced launcher widgets and improved Home Screen layout customization
                - Enhanced Smart Playlists and M3U import/export reliability
                """.trimIndent()
                else -> """
                ### Highlights
                - Upgraded Neon Studio, Minimalist Glass, Vinyl Turntable, and Modern Bento Now Playing stages
                - Added Sonic Studio DSP controls, synced lyrics customization, and cloud preferences backup
                - Improved offline library scanning speed and artwork caching performance
                """.trimIndent()
            }
            return ReleaseInfo(
                tagName = label,
                name = "OffGrid Music $label",
                body = body,
                publishedAt = "",
                htmlUrl = "$GITHUB_REPO_URL/releases/tag/$label",
                apkDownloadUrl = LATEST_APK_DOWNLOAD_URL,
                version = version
            )
        }

        internal fun resetInstanceForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }
}

