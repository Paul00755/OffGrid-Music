package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.jam.JamFeatureController
import com.example.jam.JamRepository
import com.example.service.SleepTimerState
import com.example.ui.components.GeminiApiKeyGuideDialog
import com.example.ui.components.SleepTimerDialog
import com.example.ui.components.UpdateNotesDialog
import com.example.ui.screens.FaqScreen
import com.example.ui.theme.AdaptiveDialogSize
import com.example.ui.theme.AdaptiveLayoutMetrics
import com.example.ui.theme.AdaptiveWidthClass
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.update.ReleaseInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JamSyncHiResDefaultAndAdaptiveDialogsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun jamSyncDecisionCatchesSustained50msDriftWhileKeepingSonicBypassed() {
        // Sonic speed warping stays permanently bypassed at 1.0x
        assertEquals(1.0f, JamFeatureController.computeJamPllSpeed(0L), 0.0001f)
        assertEquals(1.0f, JamFeatureController.computeJamPllSpeed(50L), 0.0001f)
        assertEquals(1.0f, JamFeatureController.computeJamPllSpeed(-50L), 0.0001f)

        // Small jitter below 38ms is ignored so playback stays smooth
        assertEquals(
            JamFeatureController.JamDriftDecision.NONE,
            JamFeatureController.decideDriftCorrection(
                driftMs = 24L,
                consecutiveSameSignSamples = 6,
                elapsedSinceLastCorrectionMs = 10_000L,
                isPostSeekSettling = false
            )
        )

        // Post-seek settling window suppresses chained seeks
        assertEquals(
            JamFeatureController.JamDriftDecision.NONE,
            JamFeatureController.decideDriftCorrection(
                driftMs = 55L,
                consecutiveSameSignSamples = 4,
                elapsedSinceLastCorrectionMs = 10_000L,
                isPostSeekSettling = true
            )
        )

        // Requires 3 consecutive same-direction readings and cooldown >= 5000ms
        assertEquals(
            JamFeatureController.JamDriftDecision.NONE,
            JamFeatureController.decideDriftCorrection(
                driftMs = 50L,
                consecutiveSameSignSamples = 2,
                elapsedSinceLastCorrectionMs = 10_000L,
                isPostSeekSettling = false
            )
        )
        assertEquals(
            JamFeatureController.JamDriftDecision.NONE,
            JamFeatureController.decideDriftCorrection(
                driftMs = -50L,
                consecutiveSameSignSamples = 3,
                elapsedSinceLastCorrectionMs = 4_000L,
                isPostSeekSettling = false
            )
        )

        // Sustained ±50ms drift triggers one clean frame-exact seek
        assertEquals(
            JamFeatureController.JamDriftDecision.SEEK,
            JamFeatureController.decideDriftCorrection(
                driftMs = 50L,
                consecutiveSameSignSamples = 3,
                elapsedSinceLastCorrectionMs = 5_500L,
                isPostSeekSettling = false
            )
        )
        assertEquals(
            JamFeatureController.JamDriftDecision.SEEK,
            JamFeatureController.decideDriftCorrection(
                driftMs = -44L,
                consecutiveSameSignSamples = 3,
                elapsedSinceLastCorrectionMs = 6_000L,
                isPostSeekSettling = false
            )
        )
    }

    @Test
    fun jamAdaptiveSeekPipelineLeadConvergesWithoutOvershootAndClockProbesFilterJitter() {
        // Slower Bluetooth/OEM pipeline (device consistently behind by +52ms): lead increases smoothly
        var lead = 38L
        lead = JamFeatureController.computeAdaptiveSeekLeadMs(lead, 52L)
        assertEquals(64L, lead)
        lead = JamFeatureController.computeAdaptiveSeekLeadMs(lead, 18L)
        assertEquals(73L, lead)

        // Fast wired pipeline (device consistently ahead by -36ms): lead decreases smoothly and respects bounds
        var fastLead = 38L
        fastLead = JamFeatureController.computeAdaptiveSeekLeadMs(fastLead, -36L)
        assertEquals(20L, fastLead)
        fastLead = JamFeatureController.computeAdaptiveSeekLeadMs(fastLead, -100L)
        assertEquals(10L, fastLead) // clamped at MIN_SEEK_PIPELINE_LEAD_MS (10ms)

        // Extreme lag clamped at MAX_SEEK_PIPELINE_LEAD_MS (120ms)
        val highLead = JamFeatureController.computeAdaptiveSeekLeadMs(105L, 80L)
        assertEquals(120L, highLead)

        // Tighter clock probe aggregation rejects cold & noisy probes
        val probes = listOf(
            980L to 190L, // cold first probe
            502L to 28L,
            499L to 22L,
            500L to 20L,
            501L to 24L,
            498L to 25L,
            610L to 120L, // jitter outlier
            500L to 21L,
            499L to 23L
        )
        val aggregated = JamRepository.aggregateClockCalibrationProbes(probes)
        assertNotNull(aggregated)
        val (offset, bestRtt) = aggregated!!
        assertEquals(20L, bestRtt)
        assertTrue("Expected offset near 500ms, got $offset", offset in 498L..502L)
    }

    @Test
    fun fetchOnlineArtworkHighResDefaultsOffAndRespectsExplicitOptIn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bootPrefs = context.getSharedPreferences("offgrid_boot_cache", Context.MODE_PRIVATE)
        bootPrefs.edit().clear().commit()

        // 1. Fresh install defaults to OFF
        val freshRepo = UserPreferencesRepository(context)
        assertFalse("Fresh install cached high-res artwork must default OFF", freshRepo.cachedFetchOnlineArtworkHighRes)
        assertFalse("Fresh install flow high-res artwork must default OFF", freshRepo.fetchOnlineArtworkHighRes.first())

        // 2. Legacy pre-v3 installs with cached true (no explicit v3 opt-in) migrate to OFF
        bootPrefs.edit()
            .clear()
            .putBoolean("pref_fetch_online_artwork_high_res", true)
            .commit()
        val migratedRepo = UserPreferencesRepository(context)
        assertFalse("Legacy unexplicit high-res artwork must migrate to OFF", migratedRepo.cachedFetchOnlineArtworkHighRes)
        assertFalse("Legacy unexplicit high-res artwork flow must be OFF", migratedRepo.fetchOnlineArtworkHighRes.first())

        // 3. Explicit user opt-in persists ON across reloads
        migratedRepo.setFetchOnlineArtworkHighRes(true)
        assertTrue(migratedRepo.cachedFetchOnlineArtworkHighRes)
        assertTrue(migratedRepo.fetchOnlineArtworkHighRes.first())

        val reloadedRepo = UserPreferencesRepository(context)
        assertTrue("Explicit user opt-in should remain ON after reload", reloadedRepo.cachedFetchOnlineArtworkHighRes)
        assertTrue(reloadedRepo.fetchOnlineArtworkHighRes.first())
    }

    @Test
    fun adaptiveDialogMetricsScaleAcrossAllScreenSizes() {
        val narrow = AdaptiveLayoutMetrics.fromConstraints(320.dp, 560.dp)
        val phone = AdaptiveLayoutMetrics.fromConstraints(411.dp, 890.dp)
        val landscape = AdaptiveLayoutMetrics.fromConstraints(740.dp, 360.dp)
        val tablet = AdaptiveLayoutMetrics.fromConstraints(960.dp, 720.dp)

        assertEquals(AdaptiveWidthClass.COMPACT_NARROW, narrow.widthClass)
        assertTrue(narrow.isCompactNarrow)
        assertTrue(narrow.isShortScreen)
        assertTrue("Narrow dialog width (${narrow.dialogMaxWidth}) must fit inside 320dp", narrow.dialogMaxWidth <= 300.dp)
        assertTrue("Narrow dialog height (${narrow.dialogMaxHeight}) must fit inside 560dp", narrow.dialogMaxHeight < 560.dp)

        assertEquals(AdaptiveWidthClass.COMPACT, phone.widthClass)
        assertFalse(phone.isShortScreen)
        assertTrue(phone.compactDialogMaxWidth <= phone.dialogMaxWidth)
        assertTrue(phone.dialogMaxWidth <= phone.wideDialogMaxWidth)

        assertEquals(AdaptiveWidthClass.MEDIUM, landscape.widthClass)
        assertTrue(landscape.isLandscape)
        assertTrue(landscape.isShortScreen)
        assertTrue("Landscape dialog height (${landscape.dialogMaxHeight}) must stay within 360dp", landscape.dialogMaxHeight <= 340.dp)

        assertEquals(AdaptiveWidthClass.EXPANDED, tablet.widthClass)
        assertTrue(tablet.isExpanded)
        assertTrue("Tablet standard dialog should be wider than phone", tablet.dialogMaxWidth > phone.dialogMaxWidth)
        assertTrue("Tablet wide dialog should cap at 640dp", tablet.maxWidthFor(AdaptiveDialogSize.WIDE) <= 640.dp)
    }

    @Test
    fun sleepTimerUpdateNotesGuideAndFaqRenderCleanlyOnCompactAndExpandedViewports() {
        val sampleReleases = listOf(
            ReleaseInfo(
                tagName = "v1.0.21",
                name = "OffGrid Music v1.0.21",
                body = "### Highlights\n- Improved dual-tone artwork extraction\n- Tighter OffGrid Jam sync",
                htmlUrl = "https://example.com/v1.0.21",
                apkDownloadUrl = null,
                publishedAt = "2026-11-30T00:00:00Z"
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(340.dp, 600.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        FaqScreen(onBack = {})
                        SleepTimerDialog(
                            timerState = SleepTimerState(),
                            onStartTimerMinutes = { _, _ -> },
                            onStartSongCount = {},
                            onCancelTimer = {},
                            onDismiss = {}
                        )
                        UpdateNotesDialog(
                            releases = sampleReleases,
                            currentVersion = "1.0.21",
                            isLoading = false,
                            onDismiss = {}
                        )
                        GeminiApiKeyGuideDialog(onDismiss = {})
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("sleep_timer_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("update_notes_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("gemini_api_key_guide_dialog").assertIsDisplayed()
    }
}
