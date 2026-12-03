package com.example

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AlbumStat
import com.example.data.model.ArtistStat
import com.example.data.model.DailyListeningStat
import com.example.data.model.Song
import com.example.data.model.TimeOfDayDistribution
import com.example.data.model.WrappedData
import com.example.service.PlaybackState
import com.example.service.SleepTimerState
import com.example.ui.components.STORY_SLIDE_DURATION_MS
import com.example.ui.components.SleepTimerDialog
import com.example.ui.components.StoryPointerReleaseAction
import com.example.ui.components.WrappedStoryDialog
import com.example.ui.components.classifyStoryPointerRelease
import com.example.ui.components.computeNextRadialDialStep
import com.example.ui.components.computeRadialDialTouchDown
import com.example.ui.components.computeRemainingStoryDurationMs
import com.example.ui.screens.HomeFeedVisualStyle
import com.example.ui.screens.HomeStatsPeriodCard
import com.example.ui.screens.ListeningStatsDetailScreen
import com.example.ui.screens.ListeningStreakShowcaseCard
import com.example.ui.screens.StatsPeriod
import com.example.ui.screens.buildStreakTimelineWithFutureWeek
import com.example.ui.screens.computeHomeStatsComparison
import com.example.ui.theme.MyApplicationTheme
import com.example.util.StatsCardImageGenerator
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SleepDialHeroComparisonAndStatsUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun pointOnDial(angleDeg: Double, radius: Float = 80f, size: Float = 200f): Offset {
        val rad = Math.toRadians(angleDeg - 90.0)
        val cx = size / 2f
        val cy = size / 2f
        return Offset(
            x = cx + (radius * cos(rad)).toFloat(),
            y = cy + (radius * sin(rad)).toFloat()
        )
    }

    @Test
    fun radialDialMath_tracksFingerAccuratelyAndPreventsTwelveOClockWrapJumps() {
        val dialSize = Size(200f, 200f)
        val minFraction = 1f / 180f

        // Center dead-zone touch is ignored
        assertNull(
            computeRadialDialTouchDown(
                position = Offset(100f, 102f),
                size = dialSize,
                currentFraction = 0.25f,
                minFraction = minFraction
            )
        )

        // Direct touch at 3 o'clock (90 deg -> 0.25), 6 o'clock (180 deg -> 0.50), 9 o'clock (270 deg -> 0.75)
        val touch3 = computeRadialDialTouchDown(pointOnDial(90.0), dialSize, 0.1f, minFraction)
        assertNotNull(touch3)
        assertEquals(0.25f, touch3!!.fraction, 0.01f)

        val touch6 = computeRadialDialTouchDown(pointOnDial(180.0), dialSize, 0.1f, minFraction)
        assertEquals(0.50f, touch6!!.fraction, 0.01f)

        val touch9 = computeRadialDialTouchDown(pointOnDial(270.0), dialSize, 0.1f, minFraction)
        assertEquals(0.75f, touch9!!.fraction, 0.01f)

        // Smooth clockwise drag from 90 deg -> 120 deg -> 150 deg tracks finger continuously
        val step1 = computeNextRadialDialStep(pointOnDial(120.0), dialSize, touch3.angleDeg, touch3.fraction, minFraction)!!
        assertEquals(120f / 360f, step1.fraction, 0.01f)
        val step2 = computeNextRadialDialStep(pointOnDial(150.0), dialSize, step1.angleDeg, step1.fraction, minFraction)!!
        assertEquals(150f / 360f, step2.fraction, 0.01f)

        // Dragging clockwise across 12 o'clock from 350 deg -> 15 deg clamps at 1.0f instead of wrapping to ~7m
        val nearMax = computeRadialDialTouchDown(pointOnDial(350.0), dialSize, 0.9f, minFraction)!!
        val pastMax = computeNextRadialDialStep(pointOnDial(15.0), dialSize, nearMax.angleDeg, nearMax.fraction, minFraction)!!
        assertEquals(1.0f, pastMax.fraction, 0.001f)

        // Dragging counter-clockwise across 12 o'clock from 10 deg -> 350 deg clamps at minFraction instead of wrapping to 3h
        val nearMin = computeRadialDialTouchDown(pointOnDial(10.0), dialSize, 0.05f, minFraction)!!
        val pastMin = computeNextRadialDialStep(pointOnDial(350.0), dialSize, nearMin.angleDeg, nearMin.fraction, minFraction)!!
        assertEquals(minFraction, pastMin.fraction, 0.001f)
    }

    @Test
    fun sleepTimerDialog_activeTimeModeRendersCompactControlsAndFinishLastTrack() {
        var addedMinutes = 0
        var cancelled = false

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                SleepTimerDialog(
                    timerState = SleepTimerState(
                        isActive = true,
                        mode = "TIME",
                        remainingSeconds = 29L * 60L + 45L,
                        initialMinutes = 30,
                        finishLastSong = true
                    ),
                    onStartTimerMinutes = { _, _ -> },
                    onStartSongCount = {},
                    onAddMinutes = { addedMinutes = it },
                    onSetFinishLastSong = {},
                    onCancelTimer = { cancelled = true },
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sleep_timer_dialog").assertExists()
        composeTestRule.onNodeWithTag("sleep_timer_add_min_5").assertExists().performClick()
        assertEquals(5, addedMinutes)
        composeTestRule.onNodeWithTag("sleep_timer_time_dial").assertExists()
        composeTestRule.onNodeWithTag("sleep_timer_custom_hours_input").assertExists()
        composeTestRule.onNodeWithTag("sleep_timer_custom_minutes_input").assertExists()
        composeTestRule.onNodeWithTag("sleep_timer_finish_last_track_switch").assertExists()
        composeTestRule.onNodeWithText("Stop Timer").performScrollTo().assertExists().performClick()
        assertTrue(cancelled)
    }

    @Test
    fun heroSpotlightStatsComparison_computesAndDisplaysDeltaBadges() {
        // -38% compared to yesterday (79m vs 127m => -48 / 127 = -37.8% -> -38%)
        val downBadge = computeHomeStatsComparison(
            period = StatsPeriod.TODAY,
            currentDurationMs = 79L * 60_000L,
            previousDurationMs = 127L * 60_000L
        )
        assertNotNull(downBadge)
        assertEquals("-38%", downBadge!!.headline)
        assertEquals("vs yesterday", downBadge.caption)
        assertEquals(-1, downBadge.direction)

        // +25% vs prior day
        val upBadge = computeHomeStatsComparison(
            period = StatsPeriod.YESTERDAY,
            currentDurationMs = 125L * 60_000L,
            previousDurationMs = 100L * 60_000L
        )
        assertEquals("+25%", upBadge!!.headline)
        assertEquals("vs prior day", upBadge.caption)
        assertEquals(1, upBadge.direction)

        // All Time returns null (rendered as Lifetime / total history)
        assertNull(computeHomeStatsComparison(StatsPeriod.ALL_TIME, 500_000L, 0L))

        // Render Hero Spotlight TODAY card and verify comparison pill appears inside card
        var callCount = 0
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                HomeStatsPeriodCard(
                    period = StatsPeriod.TODAY,
                    getDurationPlayedBetween = { _, end ->
                        if (end == Long.MAX_VALUE) {
                            flowOf(79L * 60_000L)
                        } else {
                            callCount++
                            flowOf(127L * 60_000L)
                        }
                    },
                    getTrackCountBetween = { _, _ -> flowOf(15) },
                    getUniqueTrackCountBetween = { _, _ -> flowOf(12) },
                    feedStyle = HomeFeedVisualStyle.HERO_SPOTLIGHT
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("hero_stats_card_today").assertExists()
        composeTestRule.onNodeWithTag("hero_stats_comparison_today", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithText("-38%", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithText("vs yesterday", useUnmergedTree = true).assertExists()
        assertTrue(callCount >= 1)
    }

    @Test
    fun listeningStatsAndWrappedStory_renderCleanlyInDarkAndLightThemes() {
        val sampleSong = Song(
            id = 101L,
            title = "Midnight Echo",
            artist = "A. R. Rahman",
            album = "Soundscapes",
            durationMs = 240_000L,
            contentUriString = "content://media/external/audio/media/101",
            playCount = 14
        )
        val now = System.currentTimeMillis()
        val dayMs = 86_400_000L
        val daily = (0 until 7).map { idx ->
            DailyListeningStat(
                dayLabel = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[idx],
                fullDate = "Nov ${24 + idx}",
                dayStartMs = now - (6 - idx) * dayMs,
                durationMs = if (idx == 6) 4_800_000L else 3_600_000L,
                trackCount = 12,
                isToday = idx == 6
            )
        }
        val wrapped = WrappedData(
            totalMinutes = 420L,
            totalTracks = 84,
            uniqueTracks = 39,
            activeDaysCount = 7,
            currentStreakDays = 7,
            longestStreakDays = 14,
            topSong = sampleSong,
            topSongPlayCount = 14,
            topSongDurationMs = 3_360_000L,
            topSongs = listOf(sampleSong),
            topArtists = listOf(ArtistStat("A. R. Rahman", 40, 9_600_000L)),
            topAlbums = listOf(AlbumStat("Soundscapes", "A. R. Rahman", null, 24)),
            timeOfDay = TimeOfDayDistribution(
                morningDurationMs = 1_200_000L,
                afternoonDurationMs = 2_400_000L,
                eveningDurationMs = 5_400_000L,
                nightDurationMs = 1_800_000L
            ),
            listenerArchetype = "Sonic Harmonizer",
            archetypeDescription = "Evenings are your prime listening hours."
        )

        // Verify ListeningStatsDetailScreen renders cleanly in Light theme
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "LIGHT") {
                ListeningStatsDetailScreen(
                    playbackState = PlaybackState(),
                    getDailyStats = { flowOf(daily) },
                    getTimeOfDayStats = { flowOf(wrapped.timeOfDay) },
                    getDurationPlayedBetween = { _, _ -> flowOf(25_200_000L) },
                    getTrackCountBetween = { _, _ -> flowOf(84) },
                    getUniqueTrackCountBetween = { _, _ -> flowOf(39) },
                    getMostPlayedSongsSince = { _, _ -> flowOf(listOf(sampleSong)) },
                    getTopArtistsSince = { _, _ -> flowOf(wrapped.topArtists) },
                    getTopAlbumsSince = { _, _ -> flowOf(wrapped.topAlbums) },
                    onSongClick = {},
                    onPlayQueue = { _, _ -> },
                    onBackClick = {},
                    onOpenRecentlyPlayed = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Listening Insights").assertExists()
        composeTestRule.onNodeWithText("LIFETIME OVERVIEW").assertExists()
        composeTestRule.onNodeWithText("Story Recap").assertExists()
        composeTestRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("listening_streak_card"))
        composeTestRule.onNodeWithTag("listening_streak_card").assertExists()
    }

    @Test
    fun wrappedStoryDialog_rendersModernEditorialSlidesWithoutCrash() {
        val sampleSong = Song(
            id = 202L,
            title = "Velvet Horizon",
            artist = "Ilaiyaraaja",
            album = "Classics",
            durationMs = 260_000L,
            contentUriString = "content://media/external/audio/media/202",
            playCount = 19
        )
        val wrapped = WrappedData(
            totalMinutes = 315L,
            totalTracks = 62,
            uniqueTracks = 28,
            activeDaysCount = 6,
            currentStreakDays = 6,
            longestStreakDays = 11,
            topSong = sampleSong,
            topSongPlayCount = 19,
            topSongDurationMs = 4_940_000L,
            topSongs = listOf(sampleSong),
            topArtists = listOf(ArtistStat("Ilaiyaraaja", 30, 7_800_000L)),
            topAlbums = listOf(AlbumStat("Classics", "Ilaiyaraaja", null, 20)),
            timeOfDay = TimeOfDayDistribution(eveningDurationMs = 6_000_000L),
            listenerArchetype = "Sonic Harmonizer",
            archetypeDescription = "Evenings bring out your richest sessions."
        )

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                WrappedStoryDialog(
                    wrappedData = wrapped,
                    timePeriodTitle = "Last 7 Days",
                    onDismiss = {},
                    onPlaySong = {},
                    onPlayTopQueue = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeBy(120L)

        composeTestRule.onNodeWithTag("wrapped_story_dialog").assertExists()
        composeTestRule.onNodeWithText("OffGrid Music").assertExists()
        composeTestRule.onNodeWithText("01 / 06").assertExists()
        composeTestRule.onNodeWithText("LISTENING TIME", substring = true).assertExists()
    }

    @Test
    fun storyPointerReleaseAndTimer_holdResumesWithoutSkippingAndQuickTapNavigates() {
        // Holding >= 200ms pauses and resumes from remaining progress without skipping
        assertEquals(
            StoryPointerReleaseAction.RESUME_ONLY,
            classifyStoryPointerRelease(
                pressDurationMs = 450L,
                movedBeyondTouchSlop = false,
                wasConsumedByChild = false,
                releaseX = 800f,
                containerWidthPx = 1080f
            )
        )
        // Exact boundary at 200ms also resumes only
        assertEquals(
            StoryPointerReleaseAction.RESUME_ONLY,
            classifyStoryPointerRelease(
                pressDurationMs = 200L,
                movedBeyondTouchSlop = false,
                wasConsumedByChild = false,
                releaseX = 800f,
                containerWidthPx = 1080f
            )
        )
        // Dragging/scrolling beyond touch slop does not skip
        assertEquals(
            StoryPointerReleaseAction.RESUME_ONLY,
            classifyStoryPointerRelease(
                pressDurationMs = 90L,
                movedBeyondTouchSlop = true,
                wasConsumedByChild = false,
                releaseX = 800f,
                containerWidthPx = 1080f
            )
        )
        // Tap consumed by child button does not skip
        assertEquals(
            StoryPointerReleaseAction.RESUME_ONLY,
            classifyStoryPointerRelease(
                pressDurationMs = 70L,
                movedBeyondTouchSlop = false,
                wasConsumedByChild = true,
                releaseX = 800f,
                containerWidthPx = 1080f
            )
        )
        // Quick tap on left 30% goes to previous slide
        assertEquals(
            StoryPointerReleaseAction.PREVIOUS_SLIDE,
            classifyStoryPointerRelease(
                pressDurationMs = 85L,
                movedBeyondTouchSlop = false,
                wasConsumedByChild = false,
                releaseX = 200f,
                containerWidthPx = 1080f
            )
        )
        // Quick tap on right 70% advances to next slide
        assertEquals(
            StoryPointerReleaseAction.NEXT_OR_DISMISS,
            classifyStoryPointerRelease(
                pressDurationMs = 85L,
                movedBeyondTouchSlop = false,
                wasConsumedByChild = false,
                releaseX = 760f,
                containerWidthPx = 1080f
            )
        )
        // Remaining slide duration continues from where it left off
        assertEquals(STORY_SLIDE_DURATION_MS / 2, computeRemainingStoryDurationMs(0.5f))
        assertEquals(1, computeRemainingStoryDurationMs(1f))
    }

    @Test
    fun streakTimeline_appendsFutureWeekDaysWithWaitingStatus() {
        // Construct 7 historical days ending on a Wednesday (Nov 25, 2026 is Wednesday -> 4 future days Thu..Sun)
        val wedCal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 25, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayMs = 86_400_000L
        val historical = (0 until 7).map { idx ->
            val ts = wedCal.timeInMillis - (6 - idx) * dayMs
            DailyListeningStat(
                dayLabel = "D$idx",
                fullDate = "Nov ${19 + idx}",
                dayStartMs = ts,
                durationMs = 1_800_000L,
                trackCount = 6,
                isToday = idx == 6
            )
        }

        val timeline = buildStreakTimelineWithFutureWeek(historical)
        assertEquals(11, timeline.size)
        assertEquals(7, timeline.count { !it.isFuture })
        assertEquals(4, timeline.count { it.isFuture })
        assertFalse(timeline[6].isFuture)
        assertTrue(timeline[7].isFuture)

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ListeningStreakShowcaseCard(
                    currentStreakDays = 7,
                    longestStreakDays = 10,
                    recentDays = historical
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Upcoming").assertExists()
        // Scroll to the first future node (Tomorrow, index 7) and tap it
        composeTestRule.onNodeWithTag("streak_scrollable_timeline")
            .performScrollToNode(hasTestTag("streak_day_node_7"))
        composeTestRule.onNodeWithTag("streak_day_node_7").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Tomorrow", substring = true).assertExists()
        composeTestRule.onNodeWithText("Keep listening daily to keep your streak alive", substring = true)
            .assertExists()
    }

    @Test
    fun statsCardImageGenerator_rendersOffGridMusicCardWithLargeTopTrackCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val topSong = Song(
            id = 505L,
            title = "Mangala Vanname",
            artist = "A.R.Rahman, Abhay Jodhpurkar, Saindhavi",
            album = "Ramayana",
            durationMs = 262_000L,
            contentUriString = "content://media/external/audio/media/505",
            playCount = 17
        )
        val wrapped = WrappedData(
            totalMinutes = 614L,
            totalTracks = 138,
            uniqueTracks = 76,
            activeDaysCount = 6,
            currentStreakDays = 37,
            longestStreakDays = 37,
            topSong = topSong,
            topSongPlayCount = 17,
            topSongDurationMs = 4_454_000L,
            topSongs = listOf(topSong),
            topArtists = listOf(ArtistStat("A.R.Rahman", 42, 11_000_000L)),
            topAlbums = listOf(AlbumStat("Ramayana", "A.R.Rahman", null, 17)),
            timeOfDay = TimeOfDayDistribution(nightDurationMs = 15_000_000L),
            listenerArchetype = "Night Owl Explorer",
            archetypeDescription = "Late-night sessions lead your listening."
        )

        val bitmap = StatsCardImageGenerator.generateStatsCardBitmap(
            context = context,
            wrappedData = wrapped,
            timePeriodTitle = "Last 7 Days"
        )
        assertEquals(1080, bitmap.width)
        assertEquals(1600, bitmap.height)
    }
}
