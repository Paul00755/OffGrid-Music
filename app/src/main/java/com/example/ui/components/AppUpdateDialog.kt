package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.*
import com.example.update.AppUpdateRepository
import com.example.update.ReleaseInfo

private fun formatCleanReleaseVersion(release: ReleaseInfo): String {
    return if (release.version.isValid) {
        "v${release.version.major}.${release.version.minor}.${release.version.patch}"
    } else {
        val cleaned = release.tagName.trim()
            .substringBefore('-')
            .removePrefix("v")
            .removePrefix("V")
        if (cleaned.isNotBlank()) "v$cleaned" else "latest"
    }
}

@Composable
private fun ChangelogDocumentContent(
    changelog: ReleaseInfo.ChangelogDocument,
    showChangelogHeader: Boolean = true
) {
    if (showChangelogHeader) {
        Text(
            text = "Changelog",
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            color = BentoPrimary
        )
    }

    if (!changelog.intro.isNullOrBlank()) {
        Text(
            text = changelog.intro,
            fontSize = 13.5.sp,
            color = BentoTextSecondary,
            lineHeight = 20.sp
        )
    }

    changelog.sections.forEachIndexed { sectionIndex, section ->
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!section.heading.isNullOrBlank()) {
                if (sectionIndex > 0 || !changelog.intro.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Text(
                    text = section.heading,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoPrimary
                )
            }

            section.items.forEach { bullet ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .size(4.5.dp)
                            .clip(CircleShape)
                            .background(BentoTextPrimary.copy(alpha = 0.8f))
                    )
                    Text(
                        text = bullet,
                        fontSize = 13.5.sp,
                        color = BentoTextPrimary.copy(alpha = 0.90f),
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/**
 * Clean, focused in-app update dialog presenting only the version title and a structured,
 * human-readable Changelog (highlights, improvements, fixes) without GitHub tag/release clutter.
 */
@Composable
fun AppUpdateDialog(
    release: ReleaseInfo,
    onDismiss: () -> Unit,
    onUpdateNow: (String) -> Unit = {},
    onOpenRepoUrl: ((String) -> Unit)? = null
) {
    val changelog = remember(release.body) { release.getStructuredChangelog() }
    val cleanVersion = remember(release.tagName, release.version) {
        formatCleanReleaseVersion(release)
    }
    val isDarkSurface = BentoCardSurface.luminance() < 0.5f
    val headerCardColor = if (isDarkSurface) {
        BentoBackground.copy(alpha = 0.55f)
    } else {
        BentoCardPurple.copy(alpha = 0.45f)
    }
    val changelogCardColor = if (isDarkSurface) {
        BentoBackground.copy(alpha = 0.62f)
    } else {
        BentoCardPurple.copy(alpha = 0.35f)
    }

    AdaptiveDialogWindow(
        onDismissRequest = onDismiss,
        size = AdaptiveDialogSize.STANDARD,
        dismissOnBackPress = true,
        dismissOnClickOutside = false
    ) { metrics, _, _ ->
        val changelogMaxHeight = metrics.proportionalDialogBodyMaxHeight(
            fraction = 0.50f,
            reservedChromeDp = 210.dp,
            minHeight = 96.dp,
            maxHeight = 460.dp
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .testTag("app_update_dialog"),
            shape = RoundedCornerShape(metrics.dialogCornerRadius),
            color = BentoCardSurface,
            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = metrics.dialogContentPadding, vertical = if (metrics.isShortScreen) 14.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(if (metrics.isShortScreen) 10.dp else 14.dp)
            ) {
                // Top Header Card: pill badge + "Version vX.Y.Z is available"
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = headerCardColor,
                    border = BorderStroke(0.75.dp, BentoBorder.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = BentoPrimary.copy(alpha = 0.18f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    tint = BentoPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Update available",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BentoTextPrimary
                                )
                            }
                        }

                        Text(
                            text = "Version $cleanVersion is available",
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            letterSpacing = (-0.25).sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Scrollable Changelog Container
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = changelogCardColor,
                    border = BorderStroke(0.75.dp, BentoBorder.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = changelogMaxHeight)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ChangelogDocumentContent(changelog = changelog, showChangelogHeader = true)
                    }
                }

                // Action Row: "Next time" + "Update"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        shape = CircleShape,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("update_later_button")
                    ) {
                        Text(
                            text = "Next time",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BentoPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }

                    Button(
                        onClick = {
                            onUpdateNow(AppUpdateRepository.LATEST_APK_DOWNLOAD_URL)
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BentoPrimary,
                            contentColor = BentoOnPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("update_now_button")
                    ) {
                        Text(
                            text = "Update",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Displays structured release highlights for the currently installed version and the last 5
 * previous versions (6 total) using the same Changelog design shown when entering the app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateNotesDialog(
    releases: List<ReleaseInfo>,
    currentVersion: String,
    isLoading: Boolean,
    errorMessage: String? = null,
    onRefresh: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val cleanCurrentVersion = remember(currentVersion) {
        val cleaned = currentVersion.trim()
            .substringBefore('-')
            .removePrefix("v")
            .removePrefix("V")
        if (cleaned.isNotBlank()) "v$cleaned" else "v1.0"
    }
    var selectedVersionKey by remember(releases) { mutableStateOf<String?>(null) }
    val visibleReleases = remember(releases, selectedVersionKey) {
        if (selectedVersionKey == null) releases
        else releases.filter { formatCleanReleaseVersion(it) == selectedVersionKey }
    }

    val isDarkSurface = BentoCardSurface.luminance() < 0.5f
    val headerCardColor = if (isDarkSurface) {
        BentoBackground.copy(alpha = 0.55f)
    } else {
        BentoCardPurple.copy(alpha = 0.45f)
    }
    val changelogCardColor = if (isDarkSurface) {
        BentoBackground.copy(alpha = 0.62f)
    } else {
        BentoCardPurple.copy(alpha = 0.35f)
    }

    AdaptiveDialogWindow(
        onDismissRequest = onDismiss,
        size = AdaptiveDialogSize.STANDARD,
        dismissOnBackPress = true,
        dismissOnClickOutside = true
    ) { metrics, _, _ ->
        val notesScrollMaxHeight = metrics.proportionalDialogBodyMaxHeight(
            fraction = 0.54f,
            reservedChromeDp = if (releases.size > 1) 232.dp else 188.dp,
            minHeight = 96.dp,
            maxHeight = 480.dp
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .testTag("update_notes_dialog"),
            shape = RoundedCornerShape(metrics.dialogCornerRadius),
            color = BentoCardSurface,
            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.45f)),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = metrics.dialogContentPadding, vertical = if (metrics.isShortScreen) 14.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(if (metrics.isShortScreen) 10.dp else 12.dp)
            ) {
                // Header card matching AppUpdateDialog
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = headerCardColor,
                    border = BorderStroke(0.75.dp, BentoBorder.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = BentoPrimary.copy(alpha = 0.18f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = null,
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Update Notes",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = BentoTextPrimary
                                    )
                                }
                            }

                            IconButton(
                                onClick = onRefresh,
                                enabled = !isLoading,
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("update_notes_refresh_button")
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = BentoPrimary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Refresh update notes",
                                        tint = BentoPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Version $cleanCurrentVersion & Past Releases",
                            fontSize = if (metrics.isCompactNarrow) 17.sp else 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = BentoTextPrimary,
                            letterSpacing = (-0.2).sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Horizontally scrollable version filter strip (All + Current + Previous 5) so 6 versions stay compact on any screen
                if (releases.size > 1) {
                    androidx.compose.foundation.lazy.LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item(key = "chip_all") {
                            FilterChip(
                                selected = selectedVersionKey == null,
                                onClick = { selectedVersionKey = null },
                                label = {
                                    Text(
                                        text = "All (${releases.size})",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                },
                                shape = CircleShape,
                                modifier = Modifier.testTag("update_notes_chip_all")
                            )
                        }
                        items(releases.size, key = { idx -> "${releases[idx].tagName}_$idx" }) { idx ->
                            val rel = releases[idx]
                            val vLabel = formatCleanReleaseVersion(rel)
                            val isCurrent = vLabel.equals(cleanCurrentVersion, ignoreCase = true)
                            FilterChip(
                                selected = selectedVersionKey == vLabel,
                                onClick = { selectedVersionKey = if (selectedVersionKey == vLabel) null else vLabel },
                                label = {
                                    Text(
                                        text = if (isCurrent) "$vLabel (Current)" else vLabel,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                shape = CircleShape,
                                modifier = Modifier.testTag("update_notes_chip_$vLabel")
                            )
                        }
                    }
                }

                // Scrollable structured changelog cards for current + previous 5 versions
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = minOf(96.dp, notesScrollMaxHeight), max = notesScrollMaxHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isLoading && releases.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    color = BentoPrimary,
                                    strokeWidth = 2.5.dp
                                )
                                Text(
                                    text = "Loading release highlights...",
                                    fontSize = 13.sp,
                                    color = BentoTextSecondary
                                )
                            }
                        }
                    } else if (visibleReleases.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = changelogCardColor,
                            border = BorderStroke(0.75.dp, BentoBorder.copy(alpha = 0.25f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage ?: "No update notes available right now.",
                                fontSize = 13.5.sp,
                                color = BentoTextSecondary,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        visibleReleases.forEach { release ->
                            val versionLabel = remember(release.tagName, release.version) {
                                formatCleanReleaseVersion(release)
                            }
                            val isCurrent = versionLabel.equals(cleanCurrentVersion, ignoreCase = true)
                            val publishDate = remember(release.publishedAt) {
                                release.getFormattedPublishDate()
                            }
                            val changelog = remember(release.body) {
                                release.getStructuredChangelog()
                            }

                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = changelogCardColor,
                                border = BorderStroke(
                                    width = if (isCurrent) 1.dp else 0.75.dp,
                                    color = if (isCurrent) BentoPrimary.copy(alpha = 0.45f) else BentoBorder.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("update_notes_card_$versionLabel")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = "Version $versionLabel",
                                                fontSize = 15.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = BentoTextPrimary
                                            )
                                            if (isCurrent) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = BentoPrimary.copy(alpha = 0.18f)
                                                ) {
                                                    Text(
                                                        text = "Current",
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = BentoPrimary,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            }
                                        }
                                        if (publishDate.isNotBlank()) {
                                            Text(
                                                text = publishDate,
                                                fontSize = 11.5.sp,
                                                color = BentoTextSecondary
                                            )
                                        }
                                    }

                                    ChangelogDocumentContent(
                                        changelog = changelog,
                                        showChangelogHeader = false
                                    )
                                }
                            }
                        }
                    }
                }

                // Action Row: Close
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BentoPrimary,
                            contentColor = BentoOnPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("update_notes_close_button")
                    ) {
                        Text(
                            text = "Close",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
