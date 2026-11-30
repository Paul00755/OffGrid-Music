package com.example

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.example.ui.screens.layouts.ensureNeonDarkStage
import com.example.ui.screens.layouts.ensureNeonPastelStage
import com.example.ui.theme.computeDarkDoubleToneStops
import com.example.ui.theme.isMonochromeNeutral
import com.example.util.ArtworkColorExtractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DualToneColorExtractionRefinementTest {

    private fun hueOf(color: Color): Float {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        return hsv[0]
    }

    private fun satOf(color: Color): Float {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        return hsv[1]
    }

    private fun valOf(color: Color): Float {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        return hsv[2]
    }

    private fun angularDistance(h1: Float, h2: Float): Float {
        val d = abs(h1 - h2)
        return minOf(d, 360f - d)
    }

    @Test
    fun goldenSunsetAndCrimsonArtwork_extractsDistinctGoldTopAndCrimsonBottom() {
        // Models "Theethiriyaai": bright warm golden sunset sky on top + fiery crimson sari & deep shadows on bottom
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    val rgb = when {
                        y < 30 -> android.graphics.Color.rgb(244, 192, 86) // warm golden sunset sky
                        x < 28 && y >= 32 -> android.graphics.Color.rgb(196, 36, 26) // fiery crimson sari
                        y >= 30 && x >= 34 -> android.graphics.Color.rgb(142, 74, 34) // warm sunlit shadow/pillar
                        else -> android.graphics.Color.rgb(236, 176, 84) // golden glow mid-zone
                    }
                    bmp.setPixel(x, y, rgb)
                }
            }

            val dual = ArtworkColorExtractor.findDualGradientColors(bmp)
            assertNotNull("Dual colors must be extracted for sunset + crimson cover", dual)
            val (top, bottom) = dual!!
            val topHue = hueOf(top)
            val botHue = hueOf(bottom)
            val sep = angularDistance(topHue, botHue)

            assertTrue("Top should preserve warm golden hue (24..54°), got $topHue", topHue in 24f..54f)
            assertTrue(
                "Bottom should preserve fiery crimson/red hue (348..360 or 0..18°), got $botHue",
                botHue >= 348f || botHue <= 18f
            )
            assertTrue("Top and bottom hues must be clearly distinct (sep=$sep)", sep >= 24f)

            val stageTop = top.ensureNeonPastelStage(isBottom = false)
            val stageBottom = bottom.ensureNeonPastelStage(isBottom = true)
            assertTrue(
                "Neon Studio stage must keep sunset + crimson visibly separated (sep=${angularDistance(hueOf(stageTop), hueOf(stageBottom))})",
                angularDistance(hueOf(stageTop), hueOf(stageBottom)) >= 24f
            )
            assertTrue("Stage top must keep white text legible (lum=${stageTop.luminance()})", stageTop.luminance() < 0.36f)
            assertTrue("Stage bottom must keep white text legible (lum=${stageBottom.luminance()})", stageBottom.luminance() < 0.36f)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun darkStageAndEmeraldShawlArtwork_extractsTwoDistinctColorsInsteadOfFlatSage() {
        // Models "Muththa Mazhai": dark burgundy stage on left/top + sage-green shawl & deep emerald-teal dress on right/bottom
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    val rgb = when {
                        x < 28 && y < 44 -> android.graphics.Color.rgb(58, 34, 40) // dark burgundy-charcoal stage
                        x in 34..54 && y in 28..62 -> android.graphics.Color.rgb(28, 92, 82) // rich emerald-teal dress
                        x in 28..62 && y in 12..34 -> android.graphics.Color.rgb(138, 174, 126) // sage-green shawl
                        x in 38..52 && y in 4..18 -> android.graphics.Color.rgb(198, 152, 128) // singer skin tone
                        else -> android.graphics.Color.rgb(42, 30, 34) // deep stage shadow
                    }
                    bmp.setPixel(x, y, rgb)
                }
            }

            val dual = ArtworkColorExtractor.findDualGradientColors(bmp)
            assertNotNull("Dual colors must be extracted for stage + emerald cover", dual)
            val (top, bottom) = dual!!
            val sep = angularDistance(hueOf(top), hueOf(bottom))
            assertTrue(
                "Stage + emerald cover must render two genuinely distinct hues (top=${hueOf(top)}, bot=${hueOf(bottom)}, sep=$sep)",
                sep >= 40f
            )
            // Neither extracted stop should fall back to human skin peach-tan
            assertFalse("Top must not collapse to pale skin tone", hueOf(top) in 16f..34f && satOf(top) < 0.45f)
            assertFalse("Bottom must not collapse to pale skin tone", hueOf(bottom) in 16f..34f && satOf(bottom) < 0.45f)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun paleIvorySkyAndDuskSlateBlueLeatherArtwork_avoidsMuddyOliveCollapse() {
        // Models "Ulaa": large pale cream sky on top + forest-teal title + cool dusk slate-blue sea & dark leather jacket at bottom
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    val rgb = when {
                        y in 8..18 && x in 12..52 -> android.graphics.Color.rgb(24, 72, 68) // forest-teal title shadow
                        y < 36 -> android.graphics.Color.rgb(236, 228, 212) // large pale cream-ivory sky
                        y >= 36 && x in 32..50 -> android.graphics.Color.rgb(82, 42, 20) // rich dark chocolate leather jacket
                        else -> android.graphics.Color.rgb(72, 98, 126) // cool dusky slate-blue horizon & denim
                    }
                    bmp.setPixel(x, y, rgb)
                }
            }

            val dual = ArtworkColorExtractor.findDualGradientColors(bmp)
            assertNotNull("Dual colors must be extracted for ivory/teal/slate-blue/leather cover", dual)
            val (top, bottom) = dual!!
            val sep = angularDistance(hueOf(top), hueOf(bottom))
            assertTrue(
                "Must extract two genuinely distinct tones rather than one flat olive-tan (top=${hueOf(top)}, bot=${hueOf(bottom)}, sep=$sep)",
                sep >= 34f
            )
            // At least one stop must faithfully capture the cool teal/slate-blue region (160..235°)
            val hasCoolTone = hueOf(top) in 155f..240f || hueOf(bottom) in 155f..240f
            assertTrue(
                "Extracted pair must preserve cool slate-blue/teal tone (top=${hueOf(top)}, bot=${hueOf(bottom)})",
                hasCoolTone
            )
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun skyBlueJerseyAndMahoganyBatGrassArtwork_extractsCoolBlueAndWarmBottom() {
        // Models "Konjam" (M.S. Dhoni): pale sky clouds + royal blue jersey + warm mahogany bat + sunlit stadium grass
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    val rgb = when {
                        y < 24 && x > 32 -> android.graphics.Color.rgb(206, 224, 236) // pale sky blue clouds
                        y in 18..44 && x in 20..36 -> android.graphics.Color.rgb(36, 84, 158) // royal blue cricket jersey
                        y in 20..46 && x in 36..54 -> android.graphics.Color.rgb(142, 78, 36) // rich warm wooden cricket bat
                        y >= 52 -> android.graphics.Color.rgb(122, 154, 86) // stadium grass strip near bottom
                        y < 28 -> android.graphics.Color.rgb(238, 233, 218) // bright sunlit sky haze
                        else -> android.graphics.Color.rgb(46, 90, 148) // navy suit / stadium shadow
                    }
                    bmp.setPixel(x, y, rgb)
                }
            }

            val dual = ArtworkColorExtractor.findDualGradientColors(bmp)
            assertNotNull("Dual colors must be extracted for sky-blue + bat/grass cover", dual)
            val (top, bottom) = dual!!
            val sep = angularDistance(hueOf(top), hueOf(bottom))
            assertTrue(
                "Must clearly separate cool blue from warm bat/grass (top=${hueOf(top)}, bot=${hueOf(bottom)}, sep=$sep)",
                sep >= 60f
            )
            val hasBlue = hueOf(top) in 190f..245f || hueOf(bottom) in 190f..245f
            assertTrue("Extracted pair must include the royal/sky blue tone (top=${hueOf(top)}, bot=${hueOf(bottom)})", hasBlue)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun trueSingleColorArtwork_staysFaithfullyWithinSingleHueFamilyWithNaturalDepth() {
        // Solid/shaded indigo album artwork -> must NOT invent an unrelated second color
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                val factor = 1.0f - (y / 64f) * 0.35f
                val r = (54 * factor).toInt().coerceIn(0, 255)
                val g = (68 * factor).toInt().coerceIn(0, 255)
                val b = (196 * factor).toInt().coerceIn(0, 255)
                val rgb = android.graphics.Color.rgb(r, g, b)
                for (x in 0 until 64) {
                    bmp.setPixel(x, y, rgb)
                }
            }

            val dual = ArtworkColorExtractor.findDualGradientColors(bmp)
            assertNotNull(dual)
            val (top, bottom) = dual!!
            val topHue = hueOf(top)
            val botHue = hueOf(bottom)
            val sep = angularDistance(topHue, botHue)

            assertTrue("Top hue must stay indigo (220..255°), got $topHue", topHue in 220f..255f)
            assertTrue("Bottom hue must stay in same indigo family (sep=$sep <= 12°)", sep <= 12f)
            assertTrue(
                "Single-color gradient should maintain natural top-to-bottom depth (topV=${valOf(top)}, botV=${valOf(bottom)})",
                valOf(top) > valOf(bottom) + 0.08f
            )

            val stageTop = top.ensureNeonPastelStage(isBottom = false)
            val stageBottom = bottom.ensureNeonPastelStage(isBottom = true)
            assertTrue(
                "Neon stage should preserve top-to-bottom depth for single-color covers",
                valOf(stageTop) > valOf(stageBottom) + 0.05f
            )
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun darkAndAmoledDoubleToneStopsPreserveExtractedDualHuesAndMonochromeNeutrality() {
        val warmGold = Color(0xFFD49A3A)
        val crimsonRed = Color(0xFFB52B24)

        val darkStops = computeDarkDoubleToneStops(
            baseBg = Color(0xFF0E111A),
            rawTop = warmGold,
            rawBottom = crimsonRed,
            isAmoled = false,
            useRichDark = false,
            preserveExactDark = false
        )
        val darkSep = angularDistance(hueOf(darkStops.topStart), hueOf(darkStops.bottomEnd))
        assertTrue("Dark double-tone must preserve gold-to-crimson separation (sep=$darkSep)", darkSep >= 18f)

        val amoledStops = computeDarkDoubleToneStops(
            baseBg = Color.Black,
            rawTop = warmGold,
            rawBottom = crimsonRed,
            isAmoled = true,
            useRichDark = false,
            preserveExactDark = false
        )
        val amoledSep = angularDistance(hueOf(amoledStops.topStart), hueOf(amoledStops.bottomEnd))
        assertTrue("AMOLED double-tone must preserve gold-to-crimson separation (sep=$amoledSep)", amoledSep >= 18f)

        // Monochrome bitmap remains strictly neutral across all stages
        val bwBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 64) {
                val g = if (y < 32) 210 else 48
                for (x in 0 until 64) {
                    bwBmp.setPixel(x, y, android.graphics.Color.rgb(g, g, g))
                }
            }
            val monoDual = ArtworkColorExtractor.findDualGradientColors(bwBmp)!!
            assertTrue(monoDual.first.isMonochromeNeutral())
            assertTrue(monoDual.second.isMonochromeNeutral())
            assertTrue(monoDual.first.ensureNeonPastelStage(isBottom = false).isMonochromeNeutral())
            assertTrue(monoDual.second.ensureNeonPastelStage(isBottom = true).isMonochromeNeutral())
            assertTrue(monoDual.first.ensureNeonDarkStage(isBottom = false).isMonochromeNeutral())
            assertTrue(monoDual.second.ensureNeonDarkStage(isBottom = true).isMonochromeNeutral())
        } finally {
            bwBmp.recycle()
        }
    }
}
