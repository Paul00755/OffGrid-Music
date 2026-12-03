package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.widget.WidgetUpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("OffGrid Music", appName)
  }

  @Test
  fun `adaptive lyrics layout scales surrounding lines with vertical height and always shows current line`() {
    // 2-row standard/horizontally-shrunk height (< 180dp): 2 previous + current + 2 upcoming (5 lines centered)
    val shrunk = WidgetUpdateManager.computeAdaptiveLyricsLayout(
      widthDp = 280,
      heightDp = 130,
      availablePrevLines = 6,
      availableNextLines = 6,
      density = 2.75f
    )
    assertEquals(2, shrunk.prevCount)
    assertEquals(2, shrunk.nextCount)
    assertTrue(shrunk.currTextSizeSp >= 13.4f)

    // Standard 2-row height (175dp): 2 previous + current + 2 upcoming
    val standard = WidgetUpdateManager.computeAdaptiveLyricsLayout(
      widthDp = 320,
      heightDp = 175,
      availablePrevLines = 6,
      availableNextLines = 6,
      density = 2.75f
    )
    assertEquals(2, standard.prevCount)
    assertEquals(2, standard.nextCount)

    // Expanded 3-row height (190dp): symmetric centered lines fitted to true stage height
    val tall = WidgetUpdateManager.computeAdaptiveLyricsLayout(
      widthDp = 340,
      heightDp = 190,
      availablePrevLines = 6,
      availableNextLines = 6,
      density = 2.75f
    )
    assertTrue(tall.keepSymmetricCenter)
    assertEquals(tall.prevCount, tall.nextCount)
    assertTrue("Expanded 190dp should fit cleanly without overflow (prev=${tall.prevCount})", tall.prevCount in 1..4)

    // Extra-expanded 4+ row vertical height (360dp): more symmetric lines + larger current line
    val extraExpanded = WidgetUpdateManager.computeAdaptiveLyricsLayout(
      widthDp = 360,
      heightDp = 360,
      availablePrevLines = 6,
      availableNextLines = 6,
      density = 2.75f
    )
    assertTrue(extraExpanded.keepSymmetricCenter)
    assertEquals(extraExpanded.prevCount, extraExpanded.nextCount)
    assertTrue("360dp widget must show more lines than 190dp (${extraExpanded.prevCount} vs ${tall.prevCount})", extraExpanded.prevCount > tall.prevCount)
    assertTrue(extraExpanded.currTextSizeSp > standard.currTextSizeSp)
  }

  @Test
  fun `adaptive lyrics layout keeps current line vertically centered at start of song when expanded`() {
    // At the very first lyric line (0 previous lines available, 6 upcoming available) in a 230dp widget,
    // symmetricSlotCount reserves equal top spacers so the active line stays centered instead of jumping to the top.
    val startOfSong = WidgetUpdateManager.computeAdaptiveLyricsLayout(
      widthDp = 320,
      heightDp = 230,
      availablePrevLines = 0,
      availableNextLines = 6,
      density = 2.75f
    )
    assertTrue(startOfSong.keepSymmetricCenter)
    assertEquals(0, startOfSong.prevCount)
    assertEquals(startOfSong.symmetricSlotCount, startOfSong.nextCount)
    assertTrue(startOfSong.nextCount in 2..4)
  }
}

