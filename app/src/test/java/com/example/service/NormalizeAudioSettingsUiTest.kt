package com.example.service

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.ui.components.NormalizeAudioSettingsBlock
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NormalizeAudioSettingsUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun normalizeAudioSettingsUi_displaysExplanationHowItWorksAndContextualMessages() {
        var dismissed = false
        val showEqSuspension = mutableStateOf(false)
        val runtimeStatus = mutableStateOf(
            NormalizationRuntimeStatus(
                mode = NormalizationModeState.ACTIVE_CACHED,
                currentTrackTitle = "Night Owl",
                integratedLufs = -16.8f,
                appliedGainDb = 1.8f,
                lraLu = 7.2f
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Box(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NormalizeAudioSettingsBlock(
                        normalizeAudio = true,
                        onSetNormalizeAudio = {},
                        normalizationStatus = runtimeStatus.value,
                        isEqualizerActive = showEqSuspension.value,
                        voiceBoostAutoDisabledMessage = if (dismissed) null else {
                            "Voice Boost has been turned off because Normalize Audio is enabled. Both effects cannot be used together."
                        },
                        onDismissVoiceBoostAutoDisabledMessage = { dismissed = true }
                    )
                }
            }
        }

        // Core title, description, and all 5 "How it works" bullets
        composeTestRule.onNodeWithText("Normalize Audio").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Automatically balances perceived volume between songs for a more consistent listening experience, while preserving the original dynamics and character of your music."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("How it works").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Analyzes individual songs.").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Adjusts loudness according to each song.").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Preserves intentional vocal and instrumental dynamics.").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Avoids unnecessary compression.").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Analyzes upcoming tracks efficiently.").performScrollTo().assertIsDisplayed()

        // Cached status + Voice Boost auto-disabled message
        composeTestRule.onNodeWithText("Cached loudness analysis reused").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Voice Boost has been turned off because Normalize Audio is enabled. Both effects cannot be used together."
        ).performScrollTo().assertIsDisplayed()

        // Dismiss Voice Boost message
        composeTestRule.onNodeWithContentDescription("Dismiss Voice Boost notice").performScrollTo().performClick()
        assertTrue(dismissed)

        // Analyzing and fallback states
        composeTestRule.runOnUiThread {
            runtimeStatus.value = NormalizationRuntimeStatus(
                mode = NormalizationModeState.ACTIVE_ANALYZING,
                currentTrackTitle = "Symphony No. 5"
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Analyzing song loudness").performScrollTo().assertIsDisplayed()

        composeTestRule.runOnUiThread {
            runtimeStatus.value = NormalizationRuntimeStatus(
                mode = NormalizationModeState.ACTIVE_FALLBACK
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Conservative fallback active").performScrollTo().assertIsDisplayed()

        // Equalizer suspension notice
        composeTestRule.runOnUiThread {
            showEqSuspension.value = true
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("normalize_eq_suspended_notice").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Normalize Audio is temporarily inactive while the Equalizer is enabled. Disable the Equalizer to use audio normalization."
        ).performScrollTo().assertIsDisplayed()
    }
}
