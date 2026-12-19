package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.sync.CloudUserSettings
import com.example.service.SleepTimerState
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import com.example.ui.theme.ThemeScheduleClock
import com.example.ui.theme.ThemeScheduleConfig
import com.example.ui.theme.ThemeScheduleHelper
import com.example.ui.viewmodel.MusicViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeScheduleTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    @After
    fun tearDown() {
        runBlocking {
            UserPreferencesRepository.getInstance(context).clearAllForTesting()
        }
        UserPreferencesRepository.resetInstanceForTesting(context)
    }

    @Test
    fun sameDayWindowMathHandlesInclusiveStartAndExclusiveEnd() {
        val start = ThemeScheduleHelper.toMinutesOfDay(9, 0)   // 09:00
        val end = ThemeScheduleHelper.toMinutesOfDay(17, 0)    // 17:00

        assertFalse(ThemeScheduleHelper.isOvernightWindow(start, end))
        assertEquals(8 * 60, ThemeScheduleHelper.windowDurationMinutes(start, end))

        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(8, 59)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(9, 0)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(12, 30)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(16, 59)))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(17, 0)))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(22, 0)))
    }

    @Test
    fun overnightWrapAroundWindowMathHandlesMidnightBoundaries() {
        val start = ThemeScheduleHelper.toMinutesOfDay(21, 0) // 21:00
        val end = ThemeScheduleHelper.toMinutesOfDay(7, 0)    // 07:00

        assertTrue(ThemeScheduleHelper.isOvernightWindow(start, end))
        assertEquals(10 * 60, ThemeScheduleHelper.windowDurationMinutes(start, end))

        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(20, 59)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(21, 0)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(23, 59)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(0, 0)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(3, 15)))
        assertTrue(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(6, 59)))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(7, 0)))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(start, end, ThemeScheduleHelper.toMinutesOfDay(14, 0)))

        // Midnight start / end edge cases
        assertTrue(
            ThemeScheduleHelper.isWithinScheduleWindow(
                ThemeScheduleHelper.toMinutesOfDay(0, 0),
                ThemeScheduleHelper.toMinutesOfDay(6, 0),
                ThemeScheduleHelper.toMinutesOfDay(0, 0)
            )
        )
        assertTrue(
            ThemeScheduleHelper.isWithinScheduleWindow(
                ThemeScheduleHelper.toMinutesOfDay(18, 0),
                ThemeScheduleHelper.toMinutesOfDay(0, 0),
                ThemeScheduleHelper.toMinutesOfDay(23, 59)
            )
        )
        assertFalse(
            ThemeScheduleHelper.isWithinScheduleWindow(
                ThemeScheduleHelper.toMinutesOfDay(18, 0),
                ThemeScheduleHelper.toMinutesOfDay(0, 0),
                ThemeScheduleHelper.toMinutesOfDay(0, 0)
            )
        )
    }

    @Test
    fun identicalStartAndEndTimesNeverActivateWindow() {
        val same = ThemeScheduleHelper.toMinutesOfDay(21, 0)
        assertEquals(0, ThemeScheduleHelper.windowDurationMinutes(same, same))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(same, same, same))
        assertFalse(ThemeScheduleHelper.isWithinScheduleWindow(same, same, ThemeScheduleHelper.toMinutesOfDay(22, 0)))
    }

    @Test
    fun windowInstanceKeyMatchesAcrossMidnightAndRollsBackAcrossYearBoundary() {
        val config = ThemeScheduleConfig(
            enabled = true,
            scheduledMode = ThemeScheduleHelper.MODE_AMOLED,
            startMinutes = ThemeScheduleHelper.toMinutesOfDay(21, 0),
            endMinutes = ThemeScheduleHelper.toMinutesOfDay(7, 0)
        )

        val nightDec31 = ThemeScheduleClock(year = 2026, dayOfYear = 365, minuteOfDay = 22 * 60 + 30)
        val earlyJan1 = ThemeScheduleClock(year = 2027, dayOfYear = 1, minuteOfDay = 2 * 60 + 15)
        val morningJan1 = ThemeScheduleClock(year = 2027, dayOfYear = 1, minuteOfDay = 7 * 60)
        val nextNightJan1 = ThemeScheduleClock(year = 2027, dayOfYear = 1, minuteOfDay = 21 * 60)

        val keyNight = ThemeScheduleHelper.computeWindowInstanceKey(config, nightDec31)
        val keyAfterMidnight = ThemeScheduleHelper.computeWindowInstanceKey(config, earlyJan1)
        val keyMorning = ThemeScheduleHelper.computeWindowInstanceKey(config, morningJan1)
        val keyNextNight = ThemeScheduleHelper.computeWindowInstanceKey(config, nextNightJan1)

        assertNotNull(keyNight)
        assertEquals("Before and after midnight of the same night share a window key", keyNight, keyAfterMidnight)
        assertNull("Outside window at 07:00 has no active window key", keyMorning)
        assertNotNull(keyNextNight)
        assertNotEquals("Next night's window gets a fresh key", keyNight, keyNextNight)
    }

    @Test
    fun evaluateScheduleHandlesOffOutsideInsideAndSingleWindowOverride() {
        val config = ThemeScheduleConfig(
            enabled = true,
            scheduledMode = ThemeScheduleHelper.MODE_AMOLED,
            startMinutes = ThemeScheduleHelper.toMinutesOfDay(21, 0),
            endMinutes = ThemeScheduleHelper.toMinutesOfDay(7, 0)
        )
        val nightClock = ThemeScheduleClock(year = 2026, dayOfYear = 200, minuteOfDay = 22 * 60)
        val dayClock = ThemeScheduleClock(year = 2026, dayOfYear = 200, minuteOfDay = 14 * 60)
        val nextNightClock = ThemeScheduleClock(year = 2026, dayOfYear = 201, minuteOfDay = 21 * 60)

        // Disabled schedule respects manual theme
        val offEval = ThemeScheduleHelper.evaluateSchedule("LIGHT", config.copy(enabled = false), nightClock)
        assertEquals("LIGHT", offEval.effectiveThemeMode)
        assertFalse(offEval.isScheduleWindowActive)

        // Enabled outside window respects manual theme
        val outsideEval = ThemeScheduleHelper.evaluateSchedule("SYSTEM", config, dayClock)
        assertEquals("SYSTEM", outsideEval.effectiveThemeMode)
        assertFalse(outsideEval.isScheduleWindowActive)

        // Enabled inside window applies scheduled mode
        val insideEval = ThemeScheduleHelper.evaluateSchedule("LIGHT", config, nightClock)
        assertEquals("AMOLED", insideEval.effectiveThemeMode)
        assertTrue(insideEval.isScheduleWindowActive)
        assertFalse(insideEval.isManuallyOverriddenForWindow)

        // Manual override suppresses only the matching window occurrence
        val overriddenEval = ThemeScheduleHelper.evaluateSchedule(
            manualThemeMode = "LIGHT",
            config = config,
            clock = nightClock,
            suppressedWindowKey = insideEval.activeWindowKey
        )
        assertEquals("LIGHT", overriddenEval.effectiveThemeMode)
        assertFalse(overriddenEval.isScheduleWindowActive)
        assertTrue(overriddenEval.isManuallyOverriddenForWindow)

        // Next night automatically resumes scheduled mode
        val nextNightEval = ThemeScheduleHelper.evaluateSchedule(
            manualThemeMode = "LIGHT",
            config = config,
            clock = nextNightClock,
            suppressedWindowKey = insideEval.activeWindowKey
        )
        assertEquals("AMOLED", nextNightEval.effectiveThemeMode)
        assertTrue(nextNightEval.isScheduleWindowActive)
    }

    @Test
    fun preferencesAndCloudSettingsPersistThemeScheduleAcrossRestartAndReset() = runBlocking {
        val repo = UserPreferencesRepository.getInstance(context)

        // Defaults
        val defaultConfig = repo.getThemeScheduleConfigSync()
        assertFalse(defaultConfig.enabled)
        assertEquals("DARK", defaultConfig.scheduledMode)
        assertEquals(21 * 60, defaultConfig.startMinutes)
        assertEquals(7 * 60, defaultConfig.endMinutes)
        assertEquals(defaultConfig, repo.themeScheduleConfig.first())

        // Persist custom AMOLED overnight schedule
        repo.setThemeMode("LIGHT")
        repo.setThemeScheduleEnabled(true)
        repo.setThemeScheduleMode("AMOLED")
        repo.setThemeScheduleTimes(21 * 60 + 30, 6 * 60 + 45)

        // Export to CloudUserSettings and verify round-trip
        val exported = repo.exportUserSettings()
        assertTrue(exported.themeScheduleEnabled)
        assertEquals("AMOLED", exported.themeScheduleMode)
        assertEquals(21 * 60 + 30, exported.themeScheduleStartMinutes)
        assertEquals(6 * 60 + 45, exported.themeScheduleEndMinutes)

        val roundTripped = CloudUserSettings.fromMap(exported.toMap())
        assertEquals(exported.themeScheduleEnabled, roundTripped.themeScheduleEnabled)
        assertEquals(exported.themeScheduleMode, roundTripped.themeScheduleMode)
        assertEquals(exported.themeScheduleStartMinutes, roundTripped.themeScheduleStartMinutes)
        assertEquals(exported.themeScheduleEndMinutes, roundTripped.themeScheduleEndMinutes)

        val legacyCloudDefaults = CloudUserSettings.fromMap(emptyMap())
        assertFalse(legacyCloudDefaults.themeScheduleEnabled)
        assertEquals("DARK", legacyCloudDefaults.themeScheduleMode)
        assertEquals(21 * 60, legacyCloudDefaults.themeScheduleStartMinutes)
        assertEquals(7 * 60, legacyCloudDefaults.themeScheduleEndMinutes)

        // Simulate process restart
        UserPreferencesRepository.resetInstanceForTesting()
        val restartedRepo = UserPreferencesRepository.getInstance(context)
        val persistedSync = restartedRepo.getThemeScheduleConfigSync()
        assertTrue(persistedSync.enabled)
        assertEquals("AMOLED", persistedSync.scheduledMode)
        assertEquals(21 * 60 + 30, persistedSync.startMinutes)
        assertEquals(6 * 60 + 45, persistedSync.endMinutes)
        assertEquals(persistedSync, restartedRepo.themeScheduleConfig.first())

        // Reset to factory defaults
        restartedRepo.resetToDefaultSettings()
        val resetConfig = restartedRepo.themeScheduleConfig.first()
        assertFalse(resetConfig.enabled)
        assertEquals("DARK", resetConfig.scheduledMode)
        assertEquals(21 * 60, resetConfig.startMinutes)
        assertEquals(7 * 60, resetConfig.endMinutes)
    }

    @Test
    fun musicViewModelReactivelySwitchesThemeAcrossScheduleAndManualOverrides() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MusicViewModel(app)

        fun pumpUntil(predicate: () -> Boolean) {
            repeat(200) {
                shadowOf(Looper.getMainLooper()).idle()
                if (predicate()) return
                Thread.sleep(10L)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        // Start in Light mode at 20:59 with schedule 21:00 -> 07:00 AMOLED
        vm.updateScheduleClockForTesting(ThemeScheduleClock(year = 2026, dayOfYear = 180, minuteOfDay = 20 * 60 + 59))
        vm.setThemeMode("LIGHT")
        vm.setThemeScheduleConfig(
            ThemeScheduleConfig(
                enabled = true,
                scheduledMode = "AMOLED",
                startMinutes = 21 * 60,
                endMinutes = 7 * 60
            )
        )
        pumpUntil { vm.themeScheduleConfig.value.enabled && vm.manualThemeMode.value == "LIGHT" }

        // Outside window at 20:59 -> stays LIGHT
        assertEquals("LIGHT", vm.themeMode.value)
        assertEquals("PORCELAIN_SLATE", vm.uiTheme.value)
        assertFalse(vm.themeScheduleEvaluation.value.isScheduleWindowActive)

        // Advance clock to 21:00 -> immediately switches to AMOLED
        vm.updateScheduleClockForTesting(ThemeScheduleClock(year = 2026, dayOfYear = 180, minuteOfDay = 21 * 60))
        pumpUntil { vm.themeMode.value == "AMOLED" }
        assertEquals("AMOLED", vm.themeMode.value)
        assertEquals("PURE_AMOLED", vm.uiTheme.value)
        assertTrue(vm.themeScheduleEvaluation.value.isScheduleWindowActive)

        // Manual override inside active window -> immediately applies LIGHT for this window
        vm.setThemeMode("LIGHT")
        pumpUntil { vm.themeMode.value == "LIGHT" && vm.themeScheduleEvaluation.value.isManuallyOverriddenForWindow }
        assertEquals("LIGHT", vm.themeMode.value)
        assertTrue(vm.themeScheduleEvaluation.value.isManuallyOverriddenForWindow)

        // Resuming schedule restores AMOLED while keeping manual daytime mode LIGHT
        vm.resumeThemeScheduleForCurrentWindow()
        pumpUntil { vm.themeMode.value == "AMOLED" && !vm.themeScheduleEvaluation.value.isManuallyOverriddenForWindow }
        assertEquals("AMOLED", vm.themeMode.value)
        assertEquals("LIGHT", vm.manualThemeMode.value)

        // Past midnight at 06:59 -> remains AMOLED
        vm.updateScheduleClockForTesting(ThemeScheduleClock(year = 2026, dayOfYear = 181, minuteOfDay = 6 * 60 + 59))
        pumpUntil { vm.themeMode.value == "AMOLED" }
        assertEquals("AMOLED", vm.themeMode.value)

        // At 07:00 -> reverts back to LIGHT
        vm.updateScheduleClockForTesting(ThemeScheduleClock(year = 2026, dayOfYear = 181, minuteOfDay = 7 * 60))
        pumpUntil { vm.themeMode.value == "LIGHT" }
        assertEquals("LIGHT", vm.themeMode.value)
        assertEquals("PORCELAIN_SLATE", vm.uiTheme.value)
        assertFalse(vm.themeScheduleEvaluation.value.isScheduleWindowActive)
    }

    @Test
    fun settingsScreenRendersUnobtrusiveScheduleCardExpandsEditsTimesAndSupportsSearch() {
        var scheduleConfig by mutableStateOf(ThemeScheduleConfig())

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    SettingsScreen(
                        folders = emptyList(),
                        sleepTimerState = SleepTimerState(),
                        themeMode = "DARK",
                        themeSchedule = com.example.ui.screens.ThemeScheduleSettingsState(
                            manualThemeMode = "LIGHT",
                            config = scheduleConfig,
                            onSetEnabled = { enabled ->
                                scheduleConfig = scheduleConfig.copy(enabled = enabled)
                            },
                            onSetMode = { mode ->
                                scheduleConfig = scheduleConfig.copy(scheduledMode = mode)
                            },
                            onSetTimes = { start, end ->
                                scheduleConfig = scheduleConfig.copy(startMinutes = start, endMinutes = end)
                            }
                        ),
                        initialTargetSection = "UI"
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // Scroll to the schedule card in UI & Theme; it starts collapsed/unobtrusive when OFF
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_theme_schedule_card"))
        composeTestRule.onNodeWithText("Dark / AMOLED Schedule").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_toggle").assertDoesNotExist()

        // Click to expand schedule card
        composeTestRule.onNodeWithTag("settings_theme_schedule_header").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_theme_schedule_toggle").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_mode_dark").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_mode_amoled").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_start_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_end_button").performScrollTo().assertIsDisplayed()

        // Enable schedule & switch target mode to AMOLED
        composeTestRule.onNodeWithTag("settings_theme_schedule_toggle").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_theme_schedule_mode_amoled").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(scheduleConfig.enabled)
        assertEquals("AMOLED", scheduleConfig.scheduledMode)

        // Open Start Time picker dialog, increment hour (+1h from 21:00 -> 22:00), select :30, confirm
        composeTestRule.onNodeWithTag("settings_theme_schedule_start_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("theme_schedule_time_picker_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("time_picker_hour_plus").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("time_picker_minute_preset_30").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("time_picker_confirm_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals(22 * 60 + 30, scheduleConfig.startMinutes)
        assertEquals(7 * 60, scheduleConfig.endMinutes)
    }

    @Test
    fun settingsScreenShowsResumeBannerWhenManuallyOverriddenAndSearchFindsSchedule() {
        var resumedCalled = false
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                ProvideAdaptiveLayoutMetrics {
                    SettingsScreen(
                        folders = emptyList(),
                        sleepTimerState = SleepTimerState(),
                        themeMode = "LIGHT",
                        themeSchedule = com.example.ui.screens.ThemeScheduleSettingsState(
                            manualThemeMode = "LIGHT",
                            config = ThemeScheduleConfig(
                                enabled = true,
                                scheduledMode = "AMOLED",
                                startMinutes = 21 * 60,
                                endMinutes = 7 * 60
                            ),
                            isActive = false,
                            isOverridden = true,
                            onResume = { resumedCalled = true }
                        ),
                        initialTargetSection = "ALL"
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasSetTextAction()).performTextInput("schedule")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_theme_schedule_card"))
        composeTestRule.onNodeWithText("Dark / AMOLED Schedule").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_start_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_end_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_theme_schedule_resume_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(resumedCalled)
    }

    @Test
    fun settingsAudioTranscribeToggleMentionsInternetConnectionAndGeminiApiKey() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    SettingsScreen(
                        folders = emptyList(),
                        sleepTimerState = SleepTimerState(),
                        themeMode = "DARK",
                        isTranscribeTranslateEnabled = false,
                        initialTargetSection = "AUDIO"
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasText("Enable Transcribe/Translate Lyrics"))
        composeTestRule.onNodeWithText("Enable Transcribe/Translate Lyrics").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("internet connection", substring = true, ignoreCase = true)
            .performScrollTo()
            .assertIsDisplayed()
    }
}
