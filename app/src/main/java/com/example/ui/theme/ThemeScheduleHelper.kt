package com.example.ui.theme

import java.util.Calendar
import java.util.Locale

/**
 * Configuration for optional automatic Dark / AMOLED theme scheduling.
 *
 * Times are stored as minutes since midnight (`0..1439`).
 * Overnight windows where [startMinutes] > [endMinutes] (for example `21:00 -> 07:00`)
 * wrap seamlessly across midnight.
 */
data class ThemeScheduleConfig(
    val enabled: Boolean = false,
    val scheduledMode: String = ThemeScheduleHelper.MODE_DARK,
    val startMinutes: Int = ThemeScheduleHelper.DEFAULT_START_MINUTES,
    val endMinutes: Int = ThemeScheduleHelper.DEFAULT_END_MINUTES
)

/**
 * Immutable calendar snapshot used for deterministic schedule evaluation and testing.
 */
data class ThemeScheduleClock(
    val year: Int,
    val dayOfYear: Int,
    val minuteOfDay: Int
)

/**
 * Result of resolving the user's manual display mode against the active theme schedule.
 */
data class ThemeScheduleEvaluation(
    val effectiveThemeMode: String,
    val manualThemeMode: String,
    val isScheduleWindowActive: Boolean,
    val isManuallyOverriddenForWindow: Boolean,
    val activeWindowKey: String?
)

/**
 * Pure helper functions for Dark / AMOLED schedule window math, formatting, and evaluation.
 */
object ThemeScheduleHelper {
    const val MODE_DARK = "DARK"
    const val MODE_AMOLED = "AMOLED"
    const val MODE_LIGHT = "LIGHT"
    const val MODE_SYSTEM = "SYSTEM"

    const val MINUTES_PER_DAY = 24 * 60
    const val DEFAULT_START_MINUTES = 21 * 60 // 21:00 (9:00 PM)
    const val DEFAULT_END_MINUTES = 7 * 60    // 07:00 (7:00 AM)

    fun sanitizeScheduledMode(mode: String?): String {
        return if (mode?.trim()?.equals(MODE_AMOLED, ignoreCase = true) == true) {
            MODE_AMOLED
        } else {
            MODE_DARK
        }
    }

    fun sanitizeManualThemeMode(mode: String?): String {
        return when (mode?.trim()?.uppercase(Locale.ROOT)) {
            MODE_LIGHT -> MODE_LIGHT
            MODE_AMOLED -> MODE_AMOLED
            MODE_SYSTEM -> MODE_SYSTEM
            else -> MODE_DARK
        }
    }

    fun sanitizeMinutesOfDay(minutes: Int): Int {
        return minutes.coerceIn(0, MINUTES_PER_DAY - 1)
    }

    fun wrapMinutesOfDay(minutes: Int): Int {
        return ((minutes % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
    }

    fun toMinutesOfDay(hour24: Int, minute: Int): Int {
        val h = ((hour24 % 24) + 24) % 24
        val m = ((minute % 60) + 60) % 60
        return h * 60 + m
    }

    data class ParsedTimeInput(
        val minutesOfDay: Int,
        val hour24: Int,
        val minute: Int,
        val isPm: Boolean,
        val warningMessage: String? = null
    )

    /**
     * Parses raw typed Hour and Minute strings for either 12-hour or 24-hour pickers.
     * Safely strips non-digits, falls back to [fallbackMinutes] when empty, clamps invalid
     * minutes (e.g. `70` -> `59`) and hours (`25` -> `23` or `12`), and smartly maps `0` -> `12 AM`
     * and `13..23` -> `1..11 PM` in 12-hour mode, returning a user-friendly inline notice whenever
     * input required adjustment.
     */
    fun parseTimeInput(
        hourRaw: String,
        minuteRaw: String,
        is24Hour: Boolean,
        currentIsPm: Boolean,
        fallbackMinutes: Int
    ): ParsedTimeInput {
        val safeFallback = sanitizeMinutesOfDay(fallbackMinutes)
        val fallbackHour24 = safeFallback / 60
        val fallbackMinute = safeFallback % 60
        val warnings = ArrayList<String>(2)

        val hourDigits = hourRaw.filter { it.isDigit() }
        val minuteDigits = minuteRaw.filter { it.isDigit() }

        val parsedMinute = if (minuteDigits.isEmpty()) {
            fallbackMinute
        } else {
            val rawM = minuteDigits.toIntOrNull() ?: fallbackMinute
            if (rawM > 59) {
                warnings.add("Minutes must be 00–59 (adjusted to 59)")
                59
            } else {
                rawM.coerceIn(0, 59)
            }
        }

        val resolvedHour24: Int
        val resolvedIsPm: Boolean
        if (is24Hour) {
            resolvedHour24 = if (hourDigits.isEmpty()) {
                fallbackHour24
            } else {
                val rawH = hourDigits.toIntOrNull() ?: fallbackHour24
                if (rawH > 23) {
                    warnings.add("Hours must be 00–23 (adjusted to 23)")
                    23
                } else {
                    rawH.coerceIn(0, 23)
                }
            }
            resolvedIsPm = resolvedHour24 >= 12
        } else {
            if (hourDigits.isEmpty()) {
                val fallbackH12 = (fallbackHour24 % 12).let { if (it == 0) 12 else it }
                resolvedIsPm = currentIsPm
                resolvedHour24 = when {
                    !currentIsPm && fallbackH12 == 12 -> 0
                    currentIsPm && fallbackH12 == 12 -> 12
                    currentIsPm -> fallbackH12 + 12
                    else -> fallbackH12
                }
            } else {
                val rawH = hourDigits.toIntOrNull() ?: 12
                when {
                    rawH == 0 -> {
                        resolvedHour24 = 0
                        resolvedIsPm = false
                        warnings.add("0 in 12h mode maps to 12 AM")
                    }
                    rawH in 13..23 -> {
                        resolvedHour24 = rawH
                        resolvedIsPm = true
                        warnings.add("Converted $rawH to ${rawH - 12} PM")
                    }
                    rawH > 23 -> {
                        resolvedIsPm = currentIsPm
                        resolvedHour24 = if (currentIsPm) 12 else 0
                        warnings.add("Hours must be 1–12 (adjusted to 12)")
                    }
                    else -> {
                        resolvedIsPm = currentIsPm
                        resolvedHour24 = when {
                            !currentIsPm && rawH == 12 -> 0
                            currentIsPm && rawH == 12 -> 12
                            currentIsPm -> rawH + 12
                            else -> rawH
                        }
                    }
                }
            }
        }

        val total = toMinutesOfDay(resolvedHour24, parsedMinute)
        return ParsedTimeInput(
            minutesOfDay = total,
            hour24 = resolvedHour24,
            minute = parsedMinute,
            isPm = resolvedIsPm,
            warningMessage = warnings.joinToString(" • ").takeIf { it.isNotEmpty() }
        )
    }

    fun clockFromCalendar(calendar: Calendar = Calendar.getInstance()): ThemeScheduleClock {
        val year = calendar.get(Calendar.YEAR)
        val dayOfYear = calendar.get(Calendar.DAY_OF_YEAR)
        val minuteOfDay = toMinutesOfDay(
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE)
        )
        return ThemeScheduleClock(year = year, dayOfYear = dayOfYear, minuteOfDay = minuteOfDay)
    }

    /**
     * Returns true when [currentMinutes] lies inside `[startMinutes, endMinutes)`.
     * Supports both same-day windows (`start < end`) and overnight wrap-around windows (`start > end`).
     * A zero-length window (`start == end`) never activates automatically.
     */
    fun isWithinScheduleWindow(
        startMinutes: Int,
        endMinutes: Int,
        currentMinutes: Int
    ): Boolean {
        val start = sanitizeMinutesOfDay(startMinutes)
        val end = sanitizeMinutesOfDay(endMinutes)
        val current = sanitizeMinutesOfDay(currentMinutes)
        if (start == end) return false
        return if (start < end) {
            current in start until end
        } else {
            current >= start || current < end
        }
    }

    fun isOvernightWindow(startMinutes: Int, endMinutes: Int): Boolean {
        return sanitizeMinutesOfDay(startMinutes) > sanitizeMinutesOfDay(endMinutes)
    }

    fun windowDurationMinutes(startMinutes: Int, endMinutes: Int): Int {
        val start = sanitizeMinutesOfDay(startMinutes)
        val end = sanitizeMinutesOfDay(endMinutes)
        return when {
            start == end -> 0
            start < end -> end - start
            else -> (MINUTES_PER_DAY - start) + end
        }
    }

    /**
     * Computes a stable identifier for the specific window occurrence active at [clock],
     * or `null` when the schedule is disabled or [clock] is outside the window.
     *
     * For overnight windows after midnight (e.g. 02:30 inside 21:00 -> 07:00), the key
     * anchors to the previous calendar day when the window started so an override lasts
     * through that morning's end time and automatically resets for the next night.
     */
    fun computeWindowInstanceKey(
        config: ThemeScheduleConfig,
        clock: ThemeScheduleClock
    ): String? {
        if (!config.enabled) return null
        val start = sanitizeMinutesOfDay(config.startMinutes)
        val end = sanitizeMinutesOfDay(config.endMinutes)
        val current = sanitizeMinutesOfDay(clock.minuteOfDay)
        if (!isWithinScheduleWindow(start, end, current)) return null

        val (startYear, startDayOfYear) = if (start > end && current < end) {
            val cal = Calendar.getInstance().apply {
                clear()
                set(Calendar.YEAR, clock.year)
                set(Calendar.DAY_OF_YEAR, clock.dayOfYear)
                add(Calendar.DAY_OF_YEAR, -1)
            }
            cal.get(Calendar.YEAR) to cal.get(Calendar.DAY_OF_YEAR)
        } else {
            clock.year to clock.dayOfYear
        }
        return "$startYear-$startDayOfYear-$start-$end"
    }

    /**
     * Resolves the effective app theme mode given the user's manual selection, schedule config,
     * current clock snapshot, and optional single-window manual override key.
     */
    fun evaluateSchedule(
        manualThemeMode: String,
        config: ThemeScheduleConfig,
        clock: ThemeScheduleClock = clockFromCalendar(),
        suppressedWindowKey: String? = null
    ): ThemeScheduleEvaluation {
        val baseMode = sanitizeManualThemeMode(manualThemeMode)
        if (!config.enabled) {
            return ThemeScheduleEvaluation(
                effectiveThemeMode = baseMode,
                manualThemeMode = baseMode,
                isScheduleWindowActive = false,
                isManuallyOverriddenForWindow = false,
                activeWindowKey = null
            )
        }

        val activeWindowKey = computeWindowInstanceKey(config, clock)
        if (activeWindowKey == null) {
            return ThemeScheduleEvaluation(
                effectiveThemeMode = baseMode,
                manualThemeMode = baseMode,
                isScheduleWindowActive = false,
                isManuallyOverriddenForWindow = false,
                activeWindowKey = null
            )
        }

        if (!suppressedWindowKey.isNullOrBlank() && suppressedWindowKey == activeWindowKey) {
            return ThemeScheduleEvaluation(
                effectiveThemeMode = baseMode,
                manualThemeMode = baseMode,
                isScheduleWindowActive = false,
                isManuallyOverriddenForWindow = true,
                activeWindowKey = activeWindowKey
            )
        }

        return ThemeScheduleEvaluation(
            effectiveThemeMode = sanitizeScheduledMode(config.scheduledMode),
            manualThemeMode = baseMode,
            isScheduleWindowActive = true,
            isManuallyOverriddenForWindow = false,
            activeWindowKey = activeWindowKey
        )
    }

    fun resolveEffectiveThemeMode(
        manualThemeMode: String,
        config: ThemeScheduleConfig,
        clock: ThemeScheduleClock = clockFromCalendar(),
        suppressedWindowKey: String? = null
    ): String {
        return evaluateSchedule(manualThemeMode, config, clock, suppressedWindowKey).effectiveThemeMode
    }

    /**
     * Resolves a compatible [AppUiTheme] id for [effectiveThemeMode] without mutating the
     * user's saved theme preference during scheduled transitions.
     */
    fun resolveEffectiveUiTheme(
        savedUiThemeId: String,
        effectiveThemeMode: String,
        isSystemDark: Boolean = false
    ): String {
        val mode = sanitizeManualThemeMode(effectiveThemeMode)
        val saved = AppUiTheme.fromId(savedUiThemeId)
        return if (AppUiTheme.isThemeCompatibleWith(saved, mode, isSystemDark)) {
            saved.id
        } else {
            AppUiTheme.getDefaultThemeForMode(mode, isSystemDark).id
        }
    }

    fun formatTime(minutesOfDay: Int, is24Hour: Boolean = false): String {
        val clamped = sanitizeMinutesOfDay(minutesOfDay)
        val hour24 = clamped / 60
        val minute = clamped % 60
        return if (is24Hour) {
            String.format(Locale.US, "%02d:%02d", hour24, minute)
        } else {
            val suffix = if (hour24 < 12) "AM" else "PM"
            val hour12 = when (val h = hour24 % 12) {
                0 -> 12
                else -> h
            }
            String.format(Locale.US, "%d:%02d %s", hour12, minute, suffix)
        }
    }

    fun formatDurationShort(durationMinutes: Int): String {
        val safe = durationMinutes.coerceAtLeast(0)
        val hours = safe / 60
        val mins = safe % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins}m"
        }
    }

    fun formatModeLabel(mode: String): String {
        return when (mode.trim().uppercase(Locale.ROOT)) {
            MODE_AMOLED -> "AMOLED"
            MODE_LIGHT -> "Light"
            MODE_SYSTEM -> "System"
            else -> "Dark"
        }
    }

    /**
     * Returns milliseconds until just after the next wall-clock minute boundary so reactive
     * schedule transitions fire promptly on minute change with minimal idle wakeups.
     */
    fun millisUntilNextMinuteBoundary(calendar: Calendar = Calendar.getInstance()): Long {
        val seconds = calendar.get(Calendar.SECOND).coerceIn(0, 59)
        val millis = calendar.get(Calendar.MILLISECOND).coerceIn(0, 999)
        val remainingMs = ((60 - seconds) * 1000L) - millis + 50L
        return remainingMs.coerceIn(1_000L, 60_050L)
    }
}
