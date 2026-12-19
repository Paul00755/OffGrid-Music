package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.sync.CloudBackupSummary
import com.example.data.sync.SignInSyncDirection
import com.example.data.sync.SignInSyncWorkflowState
import com.example.ui.theme.*
import kotlin.math.roundToInt

private val RestoreAccentColor = Color(0xFF38BDF8)
private val DestructiveAmberColor = Color(0xFFFFA726)
private val DestructiveRedColor = Color(0xFFEF5350)

/**
 * Root-level host for the Two-Way Cloud Backup / Restore Decision Workflow during sign-in.
 * Renders the exact four confirmation dialogs, checking/progress overlays, and non-destructive
 * failure recovery dialog using OffGrid Music's Material 3 Bento design language.
 */
@Composable
fun SignInSyncDecisionDialogHost(
    state: SignInSyncWorkflowState,
    onFirstYesSync: () -> Unit,
    onFirstNoDontSync: () -> Unit,
    onSecondRethink: () -> Unit,
    onSecondProceed: () -> Unit,
    onSecondCancel: () -> Unit,
    onThirdYesCancelSync: () -> Unit,
    onThirdNoGoBack: () -> Unit,
    onFourthRethink: () -> Unit,
    onFourthNo: () -> Unit,
    onFourthYesReplaceBackup: () -> Unit,
    onRetryFailed: () -> Unit,
    onReturnToFirstFromFailure: () -> Unit,
    onDismissFailureKeepLocal: () -> Unit
) {
    when (state) {
        is SignInSyncWorkflowState.Idle,
        is SignInSyncWorkflowState.Completed -> Unit

        is SignInSyncWorkflowState.CheckingBackup -> {
            SignInSyncCheckingDialog(isNewAccount = state.isNewAccount)
        }

        is SignInSyncWorkflowState.FirstConfirmation -> {
            FirstBackupFoundDialog(
                summary = state.summary,
                onYesSync = onFirstYesSync,
                onNoDontSync = onFirstNoDontSync
            )
        }

        is SignInSyncWorkflowState.SecondConfirmation -> {
            SecondConfirmCloudRestoreDialog(
                summary = state.summary,
                onRethink = onSecondRethink,
                onProceed = onSecondProceed,
                onCancel = onSecondCancel
            )
        }

        is SignInSyncWorkflowState.ThirdConfirmation -> {
            ThirdCancelCloudSyncDialog(
                onYesCancelSync = onThirdYesCancelSync,
                onNoGoBack = onThirdNoGoBack
            )
        }

        is SignInSyncWorkflowState.FourthConfirmation -> {
            FourthReplaceExistingBackupDialog(
                summary = state.summary,
                onRethink = onFourthRethink,
                onNo = onFourthNo,
                onYesReplaceBackup = onFourthYesReplaceBackup
            )
        }

        is SignInSyncWorkflowState.RestoringCloudToLocal -> {
            SignInSyncProgressDialog(
                direction = SignInSyncDirection.CLOUD_TO_LOCAL,
                title = "Restoring Cloud Backup",
                progress = state.progress,
                statusMessage = state.statusMessage
            )
        }

        is SignInSyncWorkflowState.BackingUpLocalToCloud -> {
            SignInSyncProgressDialog(
                direction = SignInSyncDirection.LOCAL_TO_CLOUD,
                title = if (state.isReplacingExistingBackup) {
                    "Replacing Cloud Backup"
                } else {
                    "Backing Up Local Data"
                },
                progress = state.progress,
                statusMessage = state.statusMessage
            )
        }

        is SignInSyncWorkflowState.Failed -> {
            SignInSyncFailureDialog(
                state = state,
                onRetry = onRetryFailed,
                onReturnToFirst = onReturnToFirstFromFailure,
                onKeepLocal = onDismissFailureKeepLocal
            )
        }
    }
}

@Composable
private fun SignInSyncDialogShell(
    testTag: String,
    content: @Composable ColumnScope.() -> Unit
) {
    AdaptiveDialogWindow(
        onDismissRequest = { /* Explicit user decision or completion required */ },
        size = AdaptiveDialogSize.COMPACT,
        dismissOnBackPress = false,
        dismissOnClickOutside = false
    ) { metrics, _, maxDialogHeight ->
        Surface(
            shape = RoundedCornerShape(metrics.dialogCornerRadius),
            color = BentoCardSurface,
            border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.65f)),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxDialogHeight)
                .testTag(testTag)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(metrics.dialogContentPadding),
                verticalArrangement = Arrangement.spacedBy(if (metrics.isShortScreen) 10.dp else 14.dp),
                content = content
            )
        }
    }
}

@Composable
private fun DirectionHeaderBadge(
    icon: ImageVector,
    label: String,
    accentColor: Color,
    showTransferPair: SignInSyncDirection? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accentColor.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accentColor,
                modifier = Modifier.size(22.dp)
            )
        }
        Surface(
            shape = CircleShape,
            color = accentColor.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                if (showTransferPair == SignInSyncDirection.CLOUD_TO_LOCAL) {
                    Icon(
                        imageVector = Icons.Default.Cloud,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Icon(
                        imageVector = Icons.Default.Smartphone,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                } else if (showTransferPair == SignInSyncDirection.LOCAL_TO_CLOUD) {
                    Icon(
                        imageVector = Icons.Default.Smartphone,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Icon(
                        imageVector = Icons.Default.Cloud,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BackupSummaryCard(summary: CloudBackupSummary) {
    val details = buildList {
        if (summary.playlistsCount > 0) add("${summary.playlistsCount} playlists")
        if (summary.favoritesCount > 0) add("${summary.favoritesCount} favorites")
        if (summary.historyCount > 0) add("${summary.historyCount} plays")
    }
    if (summary.backupDateFormatted.isBlank() && details.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = BentoCardPurple.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (summary.backupDateFormatted.isNotBlank()) {
                Text(
                    text = "Cloud Backup • ${summary.backupDateFormatted}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = BentoTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (details.isNotEmpty()) {
                Text(
                    text = details.joinToString("  •  "),
                    fontSize = 11.sp,
                    color = BentoTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun WarningCalloutBox(
    text: String,
    accentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accentColor.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = "Warning",
                tint = accentColor,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
            )
            Text(
                text = text,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = BentoTextPrimary
            )
        }
    }
}

/**
 * FIRST CONFIRMATION DIALOG
 * Title: "Backup Found"
 * Message: "There's a backup found on the account you are trying to log in with. Do you wish to sync?"
 * Description: "Your current local data will be overwritten with the cloud backup data if you choose to sync."
 * Buttons: 1. Yes, Sync  2. No, Don't Sync
 */
@Composable
private fun FirstBackupFoundDialog(
    summary: CloudBackupSummary,
    onYesSync: () -> Unit,
    onNoDontSync: () -> Unit
) {
    SignInSyncDialogShell(testTag = "dialog_first_backup_found") {
        DirectionHeaderBadge(
            icon = Icons.Default.CloudDone,
            label = "Cloud Backup Detected",
            accentColor = BentoPrimary
        )

        Text(
            text = "Backup Found",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        Text(
            text = "There's a backup found on the account you are trying to log in with. Do you wish to sync?",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = BentoTextPrimary
        )

        WarningCalloutBox(
            text = "Your current local data will be overwritten with the cloud backup data if you choose to sync.",
            accentColor = DestructiveAmberColor
        )

        BackupSummaryCard(summary = summary)

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onYesSync,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BentoPrimary,
                    contentColor = BentoOnPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_first_yes_sync")
            ) {
                Text("Yes, Sync", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = onNoDontSync,
                shape = CircleShape,
                border = BorderStroke(1.dp, BentoBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoTextPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_first_no_dont_sync")
            ) {
                Text("No, Don't Sync", fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * SECOND CONFIRMATION DIALOG (CLOUD -> LOCAL RESTORE)
 * Title: "Confirm Cloud Restore"
 * Message: "This action is irreversible. Your current local data will be replaced with the cloud backup data, and the replaced data cannot be restored again. Do you wish to continue?"
 * Buttons: 1. Re-think  2. Proceed  3. Cancel
 */
@Composable
private fun SecondConfirmCloudRestoreDialog(
    summary: CloudBackupSummary,
    onRethink: () -> Unit,
    onProceed: () -> Unit,
    onCancel: () -> Unit
) {
    SignInSyncDialogShell(testTag = "dialog_second_confirm_restore") {
        DirectionHeaderBadge(
            icon = Icons.Default.CloudDownload,
            label = "Cloud to Device Restore",
            accentColor = RestoreAccentColor,
            showTransferPair = SignInSyncDirection.CLOUD_TO_LOCAL
        )

        Text(
            text = "Confirm Cloud Restore",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        WarningCalloutBox(
            text = "This action is irreversible. Your current local data will be replaced with the cloud backup data, and the replaced data cannot be restored again. Do you wish to continue?",
            accentColor = DestructiveRedColor
        )

        BackupSummaryCard(summary = summary)

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onProceed,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DestructiveRedColor,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_second_proceed")
            ) {
                Text("Proceed", fontWeight = FontWeight.Bold)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRethink,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, BentoBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoTextPrimary),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_second_rethink")
                ) {
                    Text("Re-think", fontWeight = FontWeight.Medium, maxLines = 1)
                }

                TextButton(
                    onClick = onCancel,
                    shape = CircleShape,
                    colors = ButtonDefaults.textButtonColors(contentColor = BentoTextSecondary),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_second_cancel")
                ) {
                    Text("Cancel", fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

/**
 * THIRD CONFIRMATION DIALOG (CANCEL CLOUD RESTORE)
 * Title: "Cancel Cloud Sync?"
 * Message: "Do you wish to cancel cloud restoration and keep your current local data? Your current local data will be backed up to your account instead of restoring the existing cloud backup."
 * Buttons: 1. Yes, Cancel Sync  2. No, Go Back
 */
@Composable
private fun ThirdCancelCloudSyncDialog(
    onYesCancelSync: () -> Unit,
    onNoGoBack: () -> Unit
) {
    SignInSyncDialogShell(testTag = "dialog_third_cancel_restore") {
        DirectionHeaderBadge(
            icon = Icons.Default.CloudUpload,
            label = "Device to Cloud Backup",
            accentColor = DestructiveAmberColor,
            showTransferPair = SignInSyncDirection.LOCAL_TO_CLOUD
        )

        Text(
            text = "Cancel Cloud Sync?",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        WarningCalloutBox(
            text = "Do you wish to cancel cloud restoration and keep your current local data? Your current local data will be backed up to your account instead of restoring the existing cloud backup.",
            accentColor = DestructiveAmberColor
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onYesCancelSync,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DestructiveAmberColor,
                    contentColor = Color.Black
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_third_yes_cancel")
            ) {
                Text("Yes, Cancel Sync", fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onNoGoBack,
                shape = CircleShape,
                border = BorderStroke(1.dp, BentoBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoTextPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_third_no_go_back")
            ) {
                Text("No, Go Back", fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * FOURTH CONFIRMATION DIALOG (LOCAL -> CLOUD BACKUP)
 * Title: "Replace Existing Cloud Backup?"
 * Message: "You chose to keep your current local data instead of restoring the existing cloud backup."
 * Warning Description: "To keep your current data synchronized, the existing cloud backup will be replaced with your current local data. This action is irreversible, and the previous cloud backup cannot be restored again. Do you wish to continue?"
 * Buttons: 1. Re-think  2. No  3. Yes, Replace Backup
 */
@Composable
private fun FourthReplaceExistingBackupDialog(
    summary: CloudBackupSummary,
    onRethink: () -> Unit,
    onNo: () -> Unit,
    onYesReplaceBackup: () -> Unit
) {
    SignInSyncDialogShell(testTag = "dialog_fourth_replace_backup") {
        DirectionHeaderBadge(
            icon = Icons.Default.CloudUpload,
            label = "Device to Cloud Backup",
            accentColor = DestructiveAmberColor,
            showTransferPair = SignInSyncDirection.LOCAL_TO_CLOUD
        )

        Text(
            text = "Replace Existing Cloud Backup?",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        Text(
            text = "You chose to keep your current local data instead of restoring the existing cloud backup.",
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = BentoTextSecondary
        )

        WarningCalloutBox(
            text = "To keep your current data synchronized, the existing cloud backup will be replaced with your current local data. This action is irreversible, and the previous cloud backup cannot be restored again. Do you wish to continue?",
            accentColor = DestructiveRedColor
        )

        BackupSummaryCard(summary = summary)

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onYesReplaceBackup,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DestructiveRedColor,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_fourth_yes_replace")
            ) {
                Text("Yes, Replace Backup", fontWeight = FontWeight.Bold)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRethink,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, BentoBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoTextPrimary),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_fourth_rethink")
                ) {
                    Text("Re-think", fontWeight = FontWeight.Medium, maxLines = 1)
                }

                TextButton(
                    onClick = onNo,
                    shape = CircleShape,
                    colors = ButtonDefaults.textButtonColors(contentColor = BentoTextSecondary),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_fourth_no")
                ) {
                    Text("No", fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SignInSyncCheckingDialog(isNewAccount: Boolean) {
    SignInSyncDialogShell(testTag = "dialog_sync_checking") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            CircularProgressIndicator(
                color = BentoPrimary,
                strokeWidth = 3.dp,
                modifier = Modifier.size(28.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (isNewAccount) "Setting Up Cloud Backup" else "Checking Account Backup",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = BentoTextPrimary
                )
                Text(
                    text = if (isNewAccount) {
                        "Preparing to back up your local library to your new account..."
                    } else {
                        "Checking for an existing verified cloud backup without modifying your data..."
                    },
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = BentoTextSecondary
                )
            }
        }
    }
}

@Composable
private fun SignInSyncProgressDialog(
    direction: SignInSyncDirection,
    title: String,
    progress: Float,
    statusMessage: String
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 250),
        label = "signInSyncProgress"
    )
    val accentColor = if (direction == SignInSyncDirection.CLOUD_TO_LOCAL) {
        RestoreAccentColor
    } else {
        BentoPrimary
    }
    val badgeLabel = if (direction == SignInSyncDirection.CLOUD_TO_LOCAL) {
        "Cloud to Device"
    } else {
        "Device to Cloud"
    }
    val icon = if (direction == SignInSyncDirection.CLOUD_TO_LOCAL) {
        Icons.Default.CloudDownload
    } else {
        Icons.Default.CloudUpload
    }

    SignInSyncDialogShell(testTag = "dialog_sync_progress") {
        DirectionHeaderBadge(
            icon = icon,
            label = badgeLabel,
            accentColor = accentColor,
            showTransferPair = direction
        )

        Text(
            text = title,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        Text(
            text = statusMessage,
            fontSize = 13.sp,
            lineHeight = 18.5.sp,
            color = BentoTextSecondary
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LinearProgressIndicator(
                progress = { animatedProgress },
                color = accentColor,
                trackColor = BentoBorder.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(CircleShape)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Please keep the app open",
                    fontSize = 11.sp,
                    color = BentoTextSubtle
                )
                Text(
                    text = "${(animatedProgress * 100f).roundToInt()}%",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
            }
        }
    }
}

@Composable
private fun SignInSyncFailureDialog(
    state: SignInSyncWorkflowState.Failed,
    onRetry: () -> Unit,
    onReturnToFirst: () -> Unit,
    onKeepLocal: () -> Unit
) {
    SignInSyncDialogShell(testTag = "dialog_sync_failed") {
        DirectionHeaderBadge(
            icon = Icons.Default.ErrorOutline,
            label = "Data Preserved Safely",
            accentColor = DestructiveAmberColor
        )

        Text(
            text = when (state.direction) {
                SignInSyncDirection.CLOUD_TO_LOCAL -> "Cloud Restore Could Not Complete"
                SignInSyncDirection.LOCAL_TO_CLOUD -> "Cloud Backup Could Not Complete"
                null -> "Cloud Backup Check Incomplete"
            },
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = BentoTextPrimary
        )

        Text(
            text = state.message,
            fontSize = 13.5.sp,
            lineHeight = 19.5.sp,
            color = BentoTextSecondary
        )

        if (state.preservedBothDatasets) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BentoCardPurple.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, BentoBorder.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Your current local data and any existing cloud backup were left untouched.",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = BentoTextPrimary,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.canRetry) {
                Button(
                    onClick = onRetry,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BentoPrimary,
                        contentColor = BentoOnPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_sync_failed_retry")
                ) {
                    Text("Retry", fontWeight = FontWeight.SemiBold)
                }
            }

            if (state.summary != null) {
                OutlinedButton(
                    onClick = onReturnToFirst,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, BentoBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BentoTextPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_sync_failed_back_to_options")
                ) {
                    Text("Back to Sync Options", fontWeight = FontWeight.Medium)
                }
            }

            TextButton(
                onClick = onKeepLocal,
                shape = CircleShape,
                colors = ButtonDefaults.textButtonColors(contentColor = BentoTextSecondary),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("btn_sync_failed_keep_local")
            ) {
                Text("Continue with Local Data", fontWeight = FontWeight.Medium)
            }
        }
    }
}
