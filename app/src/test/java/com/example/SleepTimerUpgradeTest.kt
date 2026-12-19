package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.service.SleepTimerManager
import com.example.service.SleepTimerState
import com.example.ui.components.SleepTimerDialog
import com.example.ui.components.roundRemainingSecondsUpToFiveMinutes
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SleepTimerUpgradeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun roundRemainingSecondsUpToFiveMinutes_handlesMultiplesSecondsAndCap() {
        // User examples
        assertEquals(35, roundRemainingSecondsUpToFiveMinutes(32L * 60L))
        assertEquals(40, roundRemainingSecondsUpToFiveMinutes(37L * 60L + 57L))
        assertEquals(50, roundRemainingSecondsUpToFiveMinutes(47L * 60L))

        // Exact multiples of 5 stay as-is; any extra seconds > 0 round up to next 5m increment
        assertEquals(35, roundRemainingSecondsUpToFiveMinutes(35L * 60L))
        assertEquals(35, roundRemainingSecondsUpToFiveMinutes(34L * 60L + 59L))
        assertEquals(40, roundRemainingSecondsUpToFiveMinutes(35L * 60L + 1L))

        // Lower boundary
        assertEquals(5, roundRemainingSecondsUpToFiveMinutes(0L))
        assertEquals(5, roundRemainingSecondsUpToFiveMinutes(1L))
        assertEquals(5, roundRemainingSecondsUpToFiveMinutes(5L * 60L))
        assertEquals(10, roundRemainingSecondsUpToFiveMinutes(5L * 60L + 1L))

        // Upper cap at 180m (3h)
        assertEquals(180, roundRemainingSecondsUpToFiveMinutes(176L * 60L))
        assertEquals(180, roundRemainingSecondsUpToFiveMinutes(180L * 60L))
        assertEquals(180, roundRemainingSecondsUpToFiveMinutes(185L * 60L))
    }

    @Test
    fun sleepTimerManager_dynamicPlusAndMinusAdjustmentsRespectBoundsAndNeverReachZero() {
        val manager = SleepTimerManager()

        // Inactive timer rejects all adjustments
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -10))
        assertFalse(manager.addMinutes(-5))

        // SONGS mode rejects minute adjustments
        manager.startSongCount(5, currentSongId = 1L)
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertFalse(manager.addMinutes(-5))

        // Active TIME mode at 20m with finishLastSong=true
        manager.startTimerMinutes(20, finishLastSong = true)
        assertTrue(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertTrue(SleepTimerManager.canAddMinutes(manager.state.value, -10))
        assertTrue(manager.addMinutes(-5))
        assertEquals(15L * 60L, manager.state.value.remainingSeconds)
        assertTrue(manager.state.value.finishLastSong)

        // Subtract 10m from 15m -> 5m (300s)
        assertTrue(manager.addMinutes(-10))
        assertEquals(5L * 60L, manager.state.value.remainingSeconds)

        // At exactly 5m (<= 5m), -5m and -10m are blocked so timer never goes <= 0
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -10))
        assertFalse(manager.addMinutes(-5))
        assertFalse(manager.addMinutes(-10))
        assertEquals(5L * 60L, manager.state.value.remainingSeconds)
        assertTrue(manager.state.value.isActive)

        // At 10m, -10m is blocked (<= 10m), while -5m is allowed
        manager.startTimerMinutes(10)
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, -10))
        assertTrue(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertFalse(manager.addMinutes(-10))
        assertTrue(manager.addMinutes(-5))
        assertEquals(5L * 60L, manager.state.value.remainingSeconds)

        // At 180m cap, +5m is blocked, while -5m and -10m are allowed
        manager.startTimerMinutes(180)
        assertFalse(SleepTimerManager.canAddMinutes(manager.state.value, 5))
        assertTrue(SleepTimerManager.canAddMinutes(manager.state.value, -5))
        assertTrue(SleepTimerManager.canAddMinutes(manager.state.value, -10))
        assertTrue(manager.addMinutes(-10))
        assertEquals(170L * 60L, manager.state.value.remainingSeconds)

        // Waiting for current track to end (remainingSeconds = 0) rejects -5m and -10m
        val waitingState = SleepTimerState(
            isActive = true,
            mode = "TIME",
            remainingSeconds = 0L,
            finishLastSong = true,
            isWaitingForCurrentTrackToEnd = true
        )
        assertFalse(SleepTimerManager.canAddMinutes(waitingState, -5))
        assertFalse(SleepTimerManager.canAddMinutes(waitingState, -10))

        manager.cancelTimer()
    }

    @Test
    fun sleepTimerDialog_updateButtonRoundsRemainingUpToFiveMinutesAndCapsAt3h() {
        val timerState = mutableStateOf(
            SleepTimerState(
                isActive = true,
                mode = "TIME",
                remainingSeconds = 37L * 60L + 57L,
                initialMinutes = 40
            )
        )
        var committedMinutes = -1

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                SleepTimerDialog(
                    timerState = timerState.value,
                    onStartTimerMinutes = { mins, _ -> committedMinutes = mins },
                    onStartSongCount = {},
                    onCancelTimer = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // 37:57 -> Update to 40m
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 40m")

        // 32:00 -> Update to 35m
        timerState.value = timerState.value.copy(remainingSeconds = 32L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 35m")

        // 47:00 -> Update to 50m
        timerState.value = timerState.value.copy(remainingSeconds = 47L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 50m")

        // 35:00 exact multiple stays 35m
        timerState.value = timerState.value.copy(remainingSeconds = 35L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 35m")

        // 35:01 rounds up to 40m
        timerState.value = timerState.value.copy(remainingSeconds = 35L * 60L + 1L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 40m")

        // 178:00 caps at 3h (180m)
        timerState.value = timerState.value.copy(remainingSeconds = 178L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 3h")
            .performScrollTo()
            .performClick()
        assertEquals(180, committedMinutes)
    }

    @Test
    fun sleepTimerDialog_dynamicChipsOnlyShownWhenActiveAndSafelyDisabledAtLowRemaining() {
        val timerState = mutableStateOf(SleepTimerState(isActive = false))
        val adjustments = mutableListOf<Int>()

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                Box(modifier = Modifier.size(340.dp, 640.dp)) {
                    ProvideAdaptiveLayoutMetrics {
                        SleepTimerDialog(
                            timerState = timerState.value,
                            onStartTimerMinutes = { _, _ -> },
                            onStartSongCount = {},
                            onAddMinutes = { adjustments.add(it) },
                            onCancelTimer = {},
                            onDismiss = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // When timer is inactive, dynamic adjustment chips must NOT be displayed
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_15").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_30").assertDoesNotExist()

        // Active with 25m left -> -10m, -5m, +5m, +10m, +15m, +30m all shown & clickable
        timerState.value = SleepTimerState(
            isActive = true,
            mode = "TIME",
            remainingSeconds = 25L * 60L,
            initialMinutes = 25
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_15").assertIsEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_30").assertIsEnabled()
        assertEquals(listOf(-10, -5, 5, 10), adjustments)

        // At 10m left (<= 10m) -> -10m disabled, -5m enabled
        adjustments.clear()
        timerState.value = timerState.value.copy(remainingSeconds = 10L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsEnabled().performClick()
        assertEquals(listOf(-5), adjustments)

        // At 5m left (<= 5m) -> both -10m and -5m disabled, +5m/+10m enabled
        timerState.value = timerState.value.copy(remainingSeconds = 5L * 60L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertIsEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertIsEnabled()

        // Active in SONGS mode -> time dynamic chips must NOT appear
        timerState.value = SleepTimerState(
            isActive = true,
            isTrackTimerActive = true,
            mode = "SONGS",
            totalSongs = 5,
            targetTrackCount = 5,
            remainingSongs = 5
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sleep_timer_add_song_1").assertIsEnabled()
    }

    @Test
    fun sleepTimerDialog_interactiveManagerWiringUpdatesButtonAndChipStatesEndToEnd() {
        val manager = SleepTimerManager()
        manager.startTimerMinutes(15)

        composeTestRule.setContent {
            val state by manager.state.collectAsState()
            MyApplicationTheme(themeMode = "LIGHT") {
                SleepTimerDialog(
                    timerState = state,
                    onStartTimerMinutes = { mins, finishLast -> manager.startTimerMinutes(mins, finishLast) },
                    onStartSongCount = {},
                    onAddMinutes = { manager.addMinutes(it) },
                    onCancelTimer = { manager.cancelTimer() },
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 15m")
            .assertHeightIsAtLeast(38.dp)
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5")
            .assertHeightIsAtLeast(32.dp)
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(manager.state.value.remainingSeconds in 595L..600L)
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 10m")
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertTrue(manager.state.value.remainingSeconds in 295L..300L)
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 5m")
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_10").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertTrue(manager.state.value.remainingSeconds in 895L..900L)
        composeTestRule.onNodeWithTag("sleep_timer_dial_start_button")
            .assertTextEquals("Update to 15m")
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_5").assertIsEnabled()
        composeTestRule.onNodeWithTag("sleep_timer_sub_min_10").assertIsEnabled()

        manager.cancelTimer()
    }
}
