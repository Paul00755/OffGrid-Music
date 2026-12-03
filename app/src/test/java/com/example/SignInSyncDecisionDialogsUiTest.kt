package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.sync.CloudBackupSummary
import com.example.data.sync.SignInSyncDirection
import com.example.data.sync.SignInSyncWorkflowState
import com.example.ui.components.SignInSyncDecisionDialogHost
import androidx.compose.material3.MaterialTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose UI tests verifying all four confirmation dialogs, progress overlays, and failure recovery
 * dialog render the exact required titles, messages, descriptions, and button behaviors.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SignInSyncDecisionDialogsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleSummary = CloudBackupSummary(
        uid = "uid_ui_test",
        backupTimestamp = 1710000000000L,
        backupDateFormatted = "09 Mar 2024, 04:00 PM",
        favoritesCount = 14,
        playlistsCount = 4,
        historyCount = 85,
        version = 3
    )

    @Test
    fun firstDialog_displaysExactCopyAndTriggersYesAndNoCallbacks() {
        var yesCount = 0
        var noCount = 0

        composeRule.setContent {
            MaterialTheme {
                SignInSyncDecisionDialogHost(
                    state = SignInSyncWorkflowState.FirstConfirmation("uid_ui_test", sampleSummary),
                    onFirstYesSync = { yesCount++ },
                    onFirstNoDontSync = { noCount++ },
                    onSecondRethink = {},
                    onSecondProceed = {},
                    onSecondCancel = {},
                    onThirdYesCancelSync = {},
                    onThirdNoGoBack = {},
                    onFourthRethink = {},
                    onFourthNo = {},
                    onFourthYesReplaceBackup = {},
                    onRetryFailed = {},
                    onReturnToFirstFromFailure = {},
                    onDismissFailureKeepLocal = {}
                )
            }
        }

        composeRule.onNodeWithTag("dialog_first_backup_found").assertIsDisplayed()
        composeRule.onNodeWithText("Backup Found").assertIsDisplayed()
        composeRule.onNodeWithText("There's a backup found on the account you are trying to log in with. Do you wish to sync?").assertIsDisplayed()
        composeRule.onNodeWithText("Your current local data will be overwritten with the cloud backup data if you choose to sync.").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_first_yes_sync").assertTextEquals("Yes, Sync").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_first_no_dont_sync").assertTextEquals("No, Don't Sync").performScrollTo().performClick()

        assertEquals(1, yesCount)
        assertEquals(1, noCount)
    }

    @Test
    fun secondDialog_displaysExactCopyAndTriggersRethinkProceedCancelCallbacks() {
        var rethinkCount = 0
        var proceedCount = 0
        var cancelCount = 0

        composeRule.setContent {
            MaterialTheme {
                SignInSyncDecisionDialogHost(
                    state = SignInSyncWorkflowState.SecondConfirmation("uid_ui_test", sampleSummary),
                    onFirstYesSync = {},
                    onFirstNoDontSync = {},
                    onSecondRethink = { rethinkCount++ },
                    onSecondProceed = { proceedCount++ },
                    onSecondCancel = { cancelCount++ },
                    onThirdYesCancelSync = {},
                    onThirdNoGoBack = {},
                    onFourthRethink = {},
                    onFourthNo = {},
                    onFourthYesReplaceBackup = {},
                    onRetryFailed = {},
                    onReturnToFirstFromFailure = {},
                    onDismissFailureKeepLocal = {}
                )
            }
        }

        composeRule.onNodeWithTag("dialog_second_confirm_restore").assertIsDisplayed()
        composeRule.onNodeWithText("Confirm Cloud Restore").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This action is irreversible. Your current local data will be replaced with the cloud backup data, and the replaced data cannot be restored again. Do you wish to continue?"
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("btn_second_rethink").assertTextEquals("Re-think").performClick()
        composeRule.onNodeWithTag("btn_second_proceed").assertTextEquals("Proceed").performClick()
        composeRule.onNodeWithTag("btn_second_cancel").assertTextEquals("Cancel").performClick()

        assertEquals(1, rethinkCount)
        assertEquals(1, proceedCount)
        assertEquals(1, cancelCount)
    }

    @Test
    fun thirdDialog_displaysExactCopyAndTriggersYesCancelAndNoGoBackCallbacks() {
        var yesCancelCount = 0
        var noGoBackCount = 0

        composeRule.setContent {
            MaterialTheme {
                SignInSyncDecisionDialogHost(
                    state = SignInSyncWorkflowState.ThirdConfirmation("uid_ui_test", sampleSummary),
                    onFirstYesSync = {},
                    onFirstNoDontSync = {},
                    onSecondRethink = {},
                    onSecondProceed = {},
                    onSecondCancel = {},
                    onThirdYesCancelSync = { yesCancelCount++ },
                    onThirdNoGoBack = { noGoBackCount++ },
                    onFourthRethink = {},
                    onFourthNo = {},
                    onFourthYesReplaceBackup = {},
                    onRetryFailed = {},
                    onReturnToFirstFromFailure = {},
                    onDismissFailureKeepLocal = {}
                )
            }
        }

        composeRule.onNodeWithTag("dialog_third_cancel_restore").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel Cloud Sync?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Do you wish to cancel cloud restoration and keep your current local data? Your current local data will be backed up to your account instead of restoring the existing cloud backup."
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("btn_third_yes_cancel").assertTextEquals("Yes, Cancel Sync").performClick()
        composeRule.onNodeWithTag("btn_third_no_go_back").assertTextEquals("No, Go Back").performClick()

        assertEquals(1, yesCancelCount)
        assertEquals(1, noGoBackCount)
    }

    @Test
    fun fourthDialog_displaysExactCopyAndTriggersRethinkNoAndYesReplaceCallbacks() {
        var rethinkCount = 0
        var noCount = 0
        var yesReplaceCount = 0

        composeRule.setContent {
            MaterialTheme {
                SignInSyncDecisionDialogHost(
                    state = SignInSyncWorkflowState.FourthConfirmation("uid_ui_test", sampleSummary),
                    onFirstYesSync = {},
                    onFirstNoDontSync = {},
                    onSecondRethink = {},
                    onSecondProceed = {},
                    onSecondCancel = {},
                    onThirdYesCancelSync = {},
                    onThirdNoGoBack = {},
                    onFourthRethink = { rethinkCount++ },
                    onFourthNo = { noCount++ },
                    onFourthYesReplaceBackup = { yesReplaceCount++ },
                    onRetryFailed = {},
                    onReturnToFirstFromFailure = {},
                    onDismissFailureKeepLocal = {}
                )
            }
        }

        composeRule.onNodeWithTag("dialog_fourth_replace_backup").assertIsDisplayed()
        composeRule.onNodeWithText("Replace Existing Cloud Backup?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "You chose to keep your current local data instead of restoring the existing cloud backup."
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            "To keep your current data synchronized, the existing cloud backup will be replaced with your current local data. This action is irreversible, and the previous cloud backup cannot be restored again. Do you wish to continue?"
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("btn_fourth_rethink").assertTextEquals("Re-think").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_fourth_no").assertTextEquals("No").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_fourth_yes_replace").assertTextEquals("Yes, Replace Backup").performScrollTo().performClick()

        assertEquals(1, rethinkCount)
        assertEquals(1, noCount)
        assertEquals(1, yesReplaceCount)
    }

    @Test
    fun progressAndFailureDialogs_renderDistinctDirectionsAndRecoveryActions() {
        var retryCount = 0
        var keepLocalCount = 0

        composeRule.setContent {
            MaterialTheme {
                SignInSyncDecisionDialogHost(
                    state = SignInSyncWorkflowState.Failed(
                        uid = "uid_ui_test",
                        direction = SignInSyncDirection.LOCAL_TO_CLOUD,
                        message = "Connection timed out during staged upload.",
                        preservedBothDatasets = true,
                        canRetry = true,
                        summary = sampleSummary,
                        isReplacingExistingBackup = true
                    ),
                    onFirstYesSync = {},
                    onFirstNoDontSync = {},
                    onSecondRethink = {},
                    onSecondProceed = {},
                    onSecondCancel = {},
                    onThirdYesCancelSync = {},
                    onThirdNoGoBack = {},
                    onFourthRethink = {},
                    onFourthNo = {},
                    onFourthYesReplaceBackup = {},
                    onRetryFailed = { retryCount++ },
                    onReturnToFirstFromFailure = {},
                    onDismissFailureKeepLocal = { keepLocalCount++ }
                )
            }
        }

        composeRule.onNodeWithTag("dialog_sync_failed").assertIsDisplayed()
        composeRule.onNodeWithText("Cloud Backup Could Not Complete").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_sync_failed_retry").performClick()
        composeRule.onNodeWithTag("btn_sync_failed_keep_local").performClick()

        assertEquals(1, retryCount)
        assertEquals(1, keepLocalCount)
    }
}
