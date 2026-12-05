package com.example.util

import android.content.Context
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.example.data.model.WrappedData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Generates crisp 1080x1920 (9:16) shareable PNG images for individual Listening Stats Story slides.
 *
 * Each exported slide renders ONLY that specific slide's stats content with the
 * OffGrid Music app logo and title pinned cleanly in the top-left corner (no story progress bars,
 * slide counters, navigation hints, or action buttons).
 */
object StorySlideImageGenerator {

    const val SLIDE_WIDTH = 1080
    const val SLIDE_HEIGHT = 1920

    private data class SlideColors(
        val isDark: Boolean,
        val canvasBase: Int,
        val canvasDeep: Int,
        val ink: Int,
        val subInk: Int,
        val mutedInk: Int,
        val cardBg: Int,
        val cardElevatedBg: Int,
        val hairline: Int,
        val progressTrack: Int,
        val accent: Int,
        val streakAccent: Int
    )

    fun slideTitleFor(slideIndex: Int): String = when (slideIndex) {
        0 -> "Listening Time & Profile"
        1 -> "Most Played Track"
        2 -> "Top 5 Rotation"
        3 -> "Top Artists & Albums"
        4 -> "Listening Rhythm"
        5 -> "Recap Summary"
        else -> "Listening Stats"
    }

    suspend fun generateStorySlideBitmap(
        context: Context,
        slideIndex: Int,
        wrappedData: WrappedData,
        timePeriodTitle: String,
        accentColorInt: Int,
        isDarkTheme: Boolean = true
    ): Bitmap = withContext(Dispatchers.IO) {
        val colors = buildPalette(accentColorInt, isDarkTheme)
        val bitmap = Bitmap.createBitmap(SLIDE_WIDTH, SLIDE_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 1. Backdrop Gradient + Slide-specific Ambient Radial Wash
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, SLIDE_HEIGHT.toFloat(),
                intArrayOf(colors.canvasBase, colors.canvasDeep),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, SLIDE_WIDTH.toFloat(), SLIDE_HEIGHT.toFloat(), bgPaint)

        val washCenterX = when (slideIndex % 3) {
            0 -> SLIDE_WIDTH * 0.84f
            1 -> SLIDE_WIDTH * 0.18f
            else -> SLIDE_WIDTH * 0.74f
        }
        val washCenterY = when (slideIndex % 3) {
            0 -> 260f
            1 -> 460f
            else -> 680f
        }
        val washAlpha = if (isDarkTheme) 58 else 38
        val washColor = Color.argb(washAlpha, Color.red(colors.accent), Color.green(colors.accent), Color.blue(colors.accent))
        val washZero = Color.argb(0, Color.red(colors.accent), Color.green(colors.accent), Color.blue(colors.accent))
        val washPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                washCenterX, washCenterY, 960f,
                intArrayOf(washColor, washZero),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(washCenterX, washCenterY, 960f, washPaint)

        // 2. Top-Left OffGrid Music Branding (App Icon + Name + Time Period)
        drawTopLeftBranding(canvas, context, timePeriodTitle, colors)

        // 3. Slide-Specific Stats Content
        when (slideIndex) {
            0 -> drawSlideMinutesAndArchetype(canvas, wrappedData, timePeriodTitle, colors)
            1 -> {
                val topArt = wrappedData.topSong?.let { StatsCardImageGenerator.loadAlbumArtBitmap(context, it, 640) }
                drawSlideTopTrack(canvas, wrappedData, topArt, colors)
            }
            2 -> {
                val top5 = wrappedData.topSongs.take(5)
                val thumbs = top5.map { song ->
                    StatsCardImageGenerator.loadAlbumArtBitmap(context, song, 180)
                }
                drawSlideTop5Leaderboard(canvas, wrappedData, thumbs, colors)
            }
            3 -> drawSlideTopArtistsAlbums(canvas, wrappedData, colors)
            4 -> drawSlideTimeOfDay(canvas, wrappedData, colors)
            else -> drawSlideSummaryCard(canvas, context, wrappedData, timePeriodTitle, colors)
        }

        bitmap
    }

    private fun buildPalette(accentColorInt: Int, isDark: Boolean): SlideColors {
        return if (isDark) {
            SlideColors(
                isDark = true,
                canvasBase = Color.parseColor("#101216"),
                canvasDeep = Color.parseColor("#0A0B0E"),
                ink = Color.parseColor("#F5F6F8"),
                subInk = Color.parseColor("#A0A6B4"),
                mutedInk = Color.parseColor("#6B7280"),
                cardBg = Color.parseColor("#171A21"),
                cardElevatedBg = Color.parseColor("#1E222B"),
                hairline = Color.argb(28, 255, 255, 255),
                progressTrack = Color.argb(46, 255, 255, 255),
                accent = accentColorInt,
                streakAccent = Color.parseColor("#E8B05C")
            )
        } else {
            SlideColors(
                isDark = false,
                canvasBase = Color.parseColor("#F6F5F2"),
                canvasDeep = Color.parseColor("#ECEAE4"),
                ink = Color.parseColor("#15171C"),
                subInk = Color.parseColor("#565C68"),
                mutedInk = Color.parseColor("#7D8390"),
                cardBg = Color.argb(235, 255, 255, 255),
                cardElevatedBg = Color.WHITE,
                hairline = Color.argb(23, 21, 23, 28),
                progressTrack = Color.argb(36, 21, 23, 28),
                accent = accentColorInt,
                streakAccent = Color.parseColor("#B4690E")
            )
        }
    }

    private fun drawTopLeftBranding(
        canvas: Canvas,
        context: Context,
        timePeriodTitle: String,
        c: SlideColors
    ) {
        val leftX = 72f
        val topY = 84f
        val logoSize = 54f
        val appLogo = StatsCardImageGenerator.loadAppLogoBitmap(context)
        val textStartX = if (appLogo != null) {
            val logoRect = RectF(leftX, topY, leftX + logoSize, topY + logoSize)
            val scaled = Bitmap.createScaledBitmap(appLogo, logoSize.toInt(), logoSize.toInt(), true)
            StatsCardImageGenerator.drawRoundedBitmap(canvas, scaled, logoRect, 14f)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = c.hairline
            }
            canvas.drawRoundRect(logoRect, 14f, 14f, borderPaint)
            leftX + logoSize + 18f
        } else {
            leftX
        }

        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 33f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.02f
        }
        val baselineY = topY + logoSize * 0.68f
        val brandText = "OffGrid Music"
        canvas.drawText(brandText, textStartX, baselineY, brandPaint)

        val dotX = textStartX + brandPaint.measureText(brandText) + 18f
        val dotPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.mutedInk
            textSize = 28f
        }
        canvas.drawText("•", dotX, baselineY - 1f, dotPaint)

        val periodPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 29f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val periodX = dotX + dotPaint.measureText("•") + 16f
        val maxPeriodWidth = (SLIDE_WIDTH - 72f - periodX).coerceAtLeast(160f)
        val ellipsizedPeriod = TextUtils.ellipsize(timePeriodTitle, periodPaint, maxPeriodWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsizedPeriod, periodX, baselineY, periodPaint)
    }

    private fun drawCard(canvas: Canvas, rect: RectF, radius: Float, bgColor: Int, hairlineColor: Int) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = bgColor
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = hairlineColor
        }
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun drawDivider(canvas: Canvas, startX: Float, endX: Float, y: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = 1.5f
        }
        canvas.drawLine(startX, y, endX, y, p)
    }

    private fun drawProgressBar(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        fraction: Float,
        trackColor: Int,
        fillColor: Int,
        alignEnd: Boolean = false
    ) {
        val r = height / 2f
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
        canvas.drawRoundRect(RectF(left, top, left + width, top + height), r, r, trackPaint)

        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped > 0f) {
            val fillW = (width * clamped).coerceAtLeast(height)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
            val fillRect = if (alignEnd) {
                RectF(left + width - fillW, top, left + width, top + height)
            } else {
                RectF(left, top, left + fillW, top + height)
            }
            canvas.drawRoundRect(fillRect, r, r, fillPaint)
        }
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        width: Int,
        maxLines: Int = 3
    ): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(10))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f, 1.0f)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(maxLines)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun formatDuration(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}h ${mins}m"
            hours > 0L -> "${hours}h"
            else -> "${mins}m"
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 0: Listening Time & Archetype
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideMinutesAndArchetype(
        canvas: Canvas,
        data: WrappedData,
        timePeriodTitle: String,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        val contentW = (right - left).toInt()
        var y = 520f

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("${timePeriodTitle.uppercase(Locale.US)}  •  LISTENING TIME", left, y, eyebrowPaint)
        y += 126f

        val heroDuration = if (data.totalMinutes >= 60L) {
            formatDuration(data.totalMinutes * 60_000L)
        } else {
            "${data.totalMinutes} min${if (data.totalMinutes == 1L) "" else "s"}"
        }
        val heroPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 128f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = -0.03f
        }
        canvas.drawText(heroDuration, left, y, heroPaint)
        y += 66f

        val daysCount = data.activeDaysCount
        val daysText = if (daysCount == 1) "1 active day" else "$daysCount active days"
        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 36f
        }
        canvas.drawText("${data.totalTracks} plays across $daysText", left, y, subPaint)
        y += 72f

        // 3-Column Metric Strip Card
        val stripRect = RectF(left, y, right, y + 210f)
        drawCard(canvas, stripRect, 40f, c.cardBg, c.hairline)

        val colW = stripRect.width() / 3f
        val metrics = listOf(
            Triple("${data.uniqueTracks}", "Unique Tracks", c.ink),
            Triple("${data.currentStreakDays}d", "Current Streak", c.streakAccent),
            Triple("${data.longestStreakDays}d", "Best Streak", c.accent)
        )
        val valPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val lblPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 27f
            textAlign = Paint.Align.CENTER
        }
        metrics.forEachIndexed { idx, (value, label, colColor) ->
            val cx = stripRect.left + colW * (idx + 0.5f)
            valPaint.color = colColor
            canvas.drawText(value, cx, stripRect.top + 98f, valPaint)
            canvas.drawText(label, cx, stripRect.top + 150f, lblPaint)
            if (idx > 0) {
                val divX = stripRect.left + colW * idx
                val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = c.hairline
                    strokeWidth = 2f
                }
                canvas.drawLine(divX, stripRect.top + 52f, divX, stripRect.bottom - 52f, divPaint)
            }
        }
        y = stripRect.bottom + 48f

        // Listener Profile Card
        val descPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 34f
        }
        val descLayout = StaticLayout.Builder.obtain(
            data.archetypeDescription, 0, data.archetypeDescription.length, descPaint, contentW - 96
        ).setLineSpacing(10f, 1.0f).setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()

        val profileCardH = 196f + descLayout.height
        val profileRect = RectF(left, y, right, y + profileCardH)
        drawCard(canvas, profileRect, 40f, c.cardBg, c.hairline)

        val profileEyebrow = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("LISTENER PROFILE", profileRect.left + 48f, profileRect.top + 68f, profileEyebrow)

        val archPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 56f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val archTitle = TextUtils.ellipsize(data.listenerArchetype, archPaint, profileRect.width() - 96f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(archTitle, profileRect.left + 48f, profileRect.top + 144f, archPaint)

        canvas.save()
        canvas.translate(profileRect.left + 48f, profileRect.top + 174f)
        descLayout.draw(canvas)
        canvas.restore()
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 1: No. 01 Most Played Track
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideTopTrack(
        canvas: Canvas,
        data: WrappedData,
        artBitmap: Bitmap?,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        val contentW = (right - left).toInt()
        var y = 340f

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("NO. 01  •  MOST PLAYED TRACK", left, y, eyebrowPaint)
        y += 72f

        val song = data.topSong
        if (song == null) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = c.subInk
                textSize = 36f
            }
            canvas.drawText("No track plays recorded in this period", left, y + 120f, emptyPaint)
            return
        }

        // Album Sleeve + Peeking Matte Vinyl Disc (centered)
        val sleeveSize = 520f
        val groupW = 680f
        val groupLeft = (SLIDE_WIDTH - groupW) / 2f
        val vinylRadius = 225f
        val vinylCenterX = groupLeft + groupW - vinylRadius
        val vinylCenterY = y + sleeveSize / 2f

        val vinylPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#13151B") }
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius, vinylPaint)
        val vinylRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(34, 255, 255, 255)
        }
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius, vinylRing)
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.74f, vinylRing)
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.56f, vinylRing)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, Color.red(c.accent), Color.green(c.accent), Color.blue(c.accent))
        }
        canvas.drawCircle(vinylCenterX, vinylCenterY, 72f, labelPaint)
        canvas.drawCircle(vinylCenterX, vinylCenterY, 18f, vinylPaint)

        // Square Album Sleeve
        val sleeveRect = RectF(groupLeft, y, groupLeft + sleeveSize, y + sleeveSize)
        if (artBitmap != null) {
            StatsCardImageGenerator.drawRoundedBitmap(canvas, artBitmap, sleeveRect, 42f)
        } else {
            StatsCardImageGenerator.drawStylizedArtworkPlaceholder(canvas, sleeveRect, 42f, c.isDark)
        }
        val sleeveBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = c.hairline
        }
        canvas.drawRoundRect(sleeveRect, 42f, 42f, sleeveBorder)

        y = sleeveRect.bottom + 84f

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 68f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = -0.02f
        }
        val titleH = drawWrappedText(canvas, song.displayTitle, titlePaint, left, y, contentW, maxLines = 2)
        y += titleH + 20f

        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 40f
        }
        val artistText = TextUtils.ellipsize(song.displayArtist, artistPaint, contentW.toFloat(), TextUtils.TruncateAt.END).toString()
        canvas.drawText(artistText, left, y + 36f, artistPaint)
        y += 96f

        // Stats Strip Card
        val statsRect = RectF(left, y, right, y + 128f)
        drawCard(canvas, statsRect, 34f, c.cardBg, c.hairline)

        val playsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val playsLabel = "${data.topSongPlayCount} play${if (data.topSongPlayCount == 1) "" else "s"}"
        canvas.drawText(playsLabel, statsRect.left + 44f, statsRect.centerY() + 12f, playsPaint)

        if (data.topSongDurationMs > 0L) {
            val durPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = c.accent
                textSize = 36f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(formatDuration(data.topSongDurationMs), statsRect.right - 44f, statsRect.centerY() + 12f, durPaint)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 2: Top 5 Rotation
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideTop5Leaderboard(
        canvas: Canvas,
        data: WrappedData,
        thumbs: List<Bitmap?>,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        var y = 330f

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("TOP 5 ROTATION", left, y, eyebrowPaint)
        y += 66f

        val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 56f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Tracks you returned to most", left, y, headingPaint)
        y += 64f

        val top5 = data.topSongs.take(5)
        if (top5.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = c.subInk
                textSize = 36f
            }
            canvas.drawText("Keep listening to unlock your top 5 tracks.", left, y + 80f, emptyPaint)
            return
        }

        val maxPlays = (top5.firstOrNull()?.playCount ?: 1).coerceAtLeast(1)
        val rowHeight = 186f
        val cardRect = RectF(left, y, right, y + rowHeight * top5.size)
        drawCard(canvas, cardRect, 42f, c.cardBg, c.hairline)

        val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val songPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 35f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 29f
        }
        val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        top5.forEachIndexed { idx, song ->
            val rowTop = cardRect.top + idx * rowHeight
            if (idx > 0) {
                drawDivider(canvas, cardRect.left + 36f, cardRect.right - 36f, rowTop, c.hairline)
            }
            val cy = rowTop + rowHeight / 2f

            rankPaint.color = if (idx == 0) c.accent else c.mutedInk
            canvas.drawText(String.format(Locale.US, "%02d", idx + 1), cardRect.left + 36f, cy + 12f, rankPaint)

            val thumbSize = 110f
            val thumbLeft = cardRect.left + 110f
            val thumbRect = RectF(thumbLeft, cy - thumbSize / 2f, thumbLeft + thumbSize, cy + thumbSize / 2f)
            val thumb = thumbs.getOrNull(idx)
            if (thumb != null) {
                StatsCardImageGenerator.drawRoundedBitmap(canvas, thumb, thumbRect, 20f)
            } else {
                StatsCardImageGenerator.drawStylizedArtworkPlaceholder(canvas, thumbRect, 20f, c.isDark)
            }

            val textX = thumbRect.right + 30f
            val barW = 116f
            val textMaxW = (cardRect.right - 36f - barW - 24f - textX).coerceAtLeast(180f)
            val titleText = TextUtils.ellipsize(song.displayTitle, songPaint, textMaxW, TextUtils.TruncateAt.END).toString()
            val artistText = TextUtils.ellipsize(song.displayArtist, artistPaint, textMaxW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(titleText, textX, cy - 8f, songPaint)
            canvas.drawText(artistText, textX, cy + 36f, artistPaint)

            if (song.playCount > 0) {
                countPaint.color = if (idx == 0) c.accent else c.ink
                canvas.drawText("${song.playCount}", cardRect.right - 36f, cy - 4f, countPaint)
                val frac = (song.playCount.toFloat() / maxPlays.toFloat()).coerceIn(0.14f, 1f)
                drawProgressBar(
                    canvas = canvas,
                    left = cardRect.right - 36f - barW,
                    top = cy + 18f,
                    width = barW,
                    height = 10f,
                    fraction = frac,
                    trackColor = c.progressTrack,
                    fillColor = if (idx == 0) c.accent else c.subInk,
                    alignEnd = true
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 3: Top Artists & Albums
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideTopArtistsAlbums(
        canvas: Canvas,
        data: WrappedData,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        var y = 270f

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("ARTISTS & ALBUMS", left, y, eyebrowPaint)
        y += 66f

        val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 56f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Who defined this period", left, y, headingPaint)
        y += 56f

        val sectionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 31f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 35f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 28f
            textAlign = Paint.Align.RIGHT
        }

        // Top Artists Card
        val artists = data.topArtists.take(4)
        val artistRowH = 148f
        val artistCardH = 104f + (artists.size.coerceAtLeast(1) * artistRowH)
        val artistCard = RectF(left, y, right, y + artistCardH)
        drawCard(canvas, artistCard, 42f, c.cardBg, c.hairline)
        canvas.drawText("TOP ARTISTS", artistCard.left + 44f, artistCard.top + 66f, sectionPaint)

        val maxArtistPlays = (artists.firstOrNull()?.playCount ?: 1).coerceAtLeast(1)
        if (artists.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c.mutedInk; textSize = 32f }
            canvas.drawText("No artist stats yet", artistCard.left + 44f, artistCard.top + 148f, emptyPaint)
        } else {
            artists.forEachIndexed { idx, artist ->
                val rowTop = artistCard.top + 96f + idx * artistRowH
                if (idx > 0) {
                    drawDivider(canvas, artistCard.left + 44f, artistCard.right - 44f, rowTop, c.hairline)
                }
                val textY = rowTop + 62f
                rankPaint.color = if (idx == 0) c.accent else c.mutedInk
                canvas.drawText(String.format(Locale.US, "%02d", idx + 1), artistCard.left + 44f, textY, rankPaint)

                val metaText = if (artist.totalDurationMs > 0L) {
                    "${artist.playCount} plays • ${formatDuration(artist.totalDurationMs)}"
                } else {
                    "${artist.playCount} plays"
                }
                val metaW = metaPaint.measureText(metaText)
                canvas.drawText(metaText, artistCard.right - 44f, textY, metaPaint)

                val nameX = artistCard.left + 112f
                val nameMaxW = (artistCard.right - 44f - metaW - 24f - nameX).coerceAtLeast(160f)
                val ellipName = TextUtils.ellipsize(artist.name, namePaint, nameMaxW, TextUtils.TruncateAt.END).toString()
                canvas.drawText(ellipName, nameX, textY, namePaint)

                val frac = (artist.playCount.toFloat() / maxArtistPlays.toFloat()).coerceIn(0.08f, 1f)
                drawProgressBar(
                    canvas = canvas,
                    left = artistCard.left + 44f,
                    top = rowTop + 92f,
                    width = artistCard.width() - 88f,
                    height = 12f,
                    fraction = frac,
                    trackColor = c.progressTrack,
                    fillColor = if (idx == 0) c.accent else Color.argb(145, Color.red(c.subInk), Color.green(c.subInk), Color.blue(c.subInk))
                )
            }
        }

        y = artistCard.bottom + 42f

        // Top Albums Card
        val albums = data.topAlbums.take(3)
        val albumRowH = 148f
        val albumCardH = 104f + (albums.size.coerceAtLeast(1) * albumRowH)
        val albumCard = RectF(left, y, right, y + albumCardH)
        drawCard(canvas, albumCard, 42f, c.cardBg, c.hairline)
        canvas.drawText("TOP ALBUMS", albumCard.left + 44f, albumCard.top + 66f, sectionPaint)

        val albumArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.mutedInk
            textSize = 28f
        }
        if (albums.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c.mutedInk; textSize = 32f }
            canvas.drawText("No album stats yet", albumCard.left + 44f, albumCard.top + 148f, emptyPaint)
        } else {
            albums.forEachIndexed { idx, album ->
                val rowTop = albumCard.top + 96f + idx * albumRowH
                if (idx > 0) {
                    drawDivider(canvas, albumCard.left + 44f, albumCard.right - 44f, rowTop, c.hairline)
                }
                val cy = rowTop + albumRowH / 2f
                rankPaint.color = if (idx == 0) c.accent else c.mutedInk
                canvas.drawText(String.format(Locale.US, "%02d", idx + 1), albumCard.left + 44f, cy + 10f, rankPaint)

                val playsText = "${album.playCount} plays"
                val playsW = metaPaint.measureText(playsText)
                canvas.drawText(playsText, albumCard.right - 44f, cy + 10f, metaPaint)

                val nameX = albumCard.left + 112f
                val nameMaxW = (albumCard.right - 44f - playsW - 24f - nameX).coerceAtLeast(160f)
                val albumTitle = TextUtils.ellipsize(album.name, namePaint, nameMaxW, TextUtils.TruncateAt.END).toString()
                val albumSub = TextUtils.ellipsize(album.artist, albumArtistPaint, nameMaxW, TextUtils.TruncateAt.END).toString()
                canvas.drawText(albumTitle, nameX, cy - 6f, namePaint)
                canvas.drawText(albumSub, nameX, cy + 34f, albumArtistPaint)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 4: Listening Rhythm (Time of Day)
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideTimeOfDay(
        canvas: Canvas,
        data: WrappedData,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        var y = 370f

        val total = data.timeOfDay.totalMs.coerceAtLeast(1L)
        val hasClockData = data.timeOfDay.totalMs > 0L
        val slots = listOf(
            Triple("Morning", "05:00 – 12:00", data.timeOfDay.morningDurationMs),
            Triple("Afternoon", "12:00 – 17:00", data.timeOfDay.afternoonDurationMs),
            Triple("Evening", "17:00 – 22:00", data.timeOfDay.eveningDurationMs),
            Triple("Night", "22:00 – 05:00", data.timeOfDay.nightDurationMs)
        )
        val peakMs = slots.maxOfOrNull { it.third } ?: 0L

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("LISTENING RHYTHM", left, y, eyebrowPaint)
        y += 78f

        val vibePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 68f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val vibeText = if (hasClockData) data.timeOfDay.dominantVibe else "No listening logged yet"
        canvas.drawText(TextUtils.ellipsize(vibeText, vibePaint, right - left, TextUtils.TruncateAt.END).toString(), left, y, vibePaint)
        y += 54f

        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 34f
        }
        canvas.drawText("Distribution across your day", left, y, subPaint)
        y += 66f

        val rowH = 196f
        val cardRect = RectF(left, y, right, y + rowH * slots.size)
        drawCard(canvas, cardRect, 42f, c.cardBg, c.hairline)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val hoursPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.mutedInk
            textSize = 28f
        }
        val durPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 29f
            textAlign = Paint.Align.RIGHT
        }
        val pctPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        slots.forEachIndexed { idx, (label, hours, durMs) ->
            val rowTop = cardRect.top + idx * rowH
            if (idx > 0) {
                drawDivider(canvas, cardRect.left + 44f, cardRect.right - 44f, rowTop, c.hairline)
            }
            val pct = if (hasClockData) ((durMs.toFloat() / total) * 100f).toInt() else 0
            val isPeak = hasClockData && durMs == peakMs && durMs > 0L

            val baseline = rowTop + 82f
            canvas.drawText(label, cardRect.left + 44f, baseline, titlePaint)
            val hoursX = cardRect.left + 44f + titlePaint.measureText(label) + 18f
            canvas.drawText(hours, hoursX, baseline, hoursPaint)

            if (isPeak) {
                val badgeX = hoursX + hoursPaint.measureText(hours) + 18f
                val badgeRect = RectF(badgeX, baseline - 30f, badgeX + 94f, baseline + 8f)
                val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(38, Color.red(c.accent), Color.green(c.accent), Color.blue(c.accent))
                }
                canvas.drawRoundRect(badgeRect, 10f, 10f, badgeBg)
                val badgeTxt = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = c.accent
                    textSize = 22f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.08f
                }
                canvas.drawText("PEAK", badgeRect.centerX(), badgeRect.bottom - 10f, badgeTxt)
            }

            pctPaint.color = if (isPeak) c.accent else c.ink
            val pctText = "$pct%"
            canvas.drawText(pctText, cardRect.right - 44f, baseline, pctPaint)
            val durRight = cardRect.right - 44f - pctPaint.measureText(pctText) - 22f
            canvas.drawText(formatDuration(durMs), durRight, baseline, durPaint)

            drawProgressBar(
                canvas = canvas,
                left = cardRect.left + 44f,
                top = rowTop + 124f,
                width = cardRect.width() - 88f,
                height = 14f,
                fraction = pct / 100f,
                trackColor = c.progressTrack,
                fillColor = if (isPeak) c.accent else Color.argb(145, Color.red(c.subInk), Color.green(c.subInk), Color.blue(c.subInk))
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SLIDE 5: Editorial Summary Poster Card
    // ---------------------------------------------------------------------------------------------
    private fun drawSlideSummaryCard(
        canvas: Canvas,
        context: Context,
        data: WrappedData,
        timePeriodTitle: String,
        c: SlideColors
    ) {
        val left = 72f
        val right = SLIDE_WIDTH - 72f
        val topSongs = data.topSongs.take(4)
        val hasTopArtist = data.topArtists.isNotEmpty()
        val cardTop = 380f
        val topTracksHeight = 76f + (topSongs.size.coerceAtLeast(1) * 76f)
        val cardHeight = 420f + topTracksHeight + (if (hasTopArtist) 118f else 0f)
        val cardRect = RectF(left, cardTop, right, cardTop + cardHeight)
        drawCard(canvas, cardRect, 48f, c.cardElevatedBg, c.hairline)

        var y = cardRect.top + 68f
        val innerL = cardRect.left + 48f
        val innerR = cardRect.right - 48f

        // Card Header: App logo + OffGrid Music | Time period
        val logoSize = 54f
        val appLogo = StatsCardImageGenerator.loadAppLogoBitmap(context)
        val brandX = if (appLogo != null) {
            val lr = RectF(innerL, y - 38f, innerL + logoSize, y - 38f + logoSize)
            val scaled = Bitmap.createScaledBitmap(appLogo, logoSize.toInt(), logoSize.toInt(), true)
            StatsCardImageGenerator.drawRoundedBitmap(canvas, scaled, lr, 14f)
            innerL + logoSize + 18f
        } else {
            innerL
        }
        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 33f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("OffGrid Music", brandX, y, brandPaint)

        val periodPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 27f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
            letterSpacing = 0.08f
        }
        canvas.drawText(timePeriodTitle.uppercase(Locale.US), innerR, y - 2f, periodPaint)
        y += 46f
        drawDivider(canvas, innerL, innerR, y, c.hairline)
        y += 88f

        // Key Metrics Row
        val metricValPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val metricLblPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 27f
        }
        val listenedText = if (data.totalMinutes >= 60L) formatDuration(data.totalMinutes * 60_000L) else "${data.totalMinutes}m"
        canvas.drawText(listenedText, innerL, y, metricValPaint)
        canvas.drawText("Listened", innerL, y + 40f, metricLblPaint)

        metricValPaint.textAlign = Paint.Align.CENTER
        metricLblPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("${data.totalTracks}", cardRect.centerX(), y, metricValPaint)
        canvas.drawText("Plays", cardRect.centerX(), y + 40f, metricLblPaint)

        val peakPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.accent
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        metricLblPaint.textAlign = Paint.Align.RIGHT
        val peakVibe = if (data.timeOfDay.totalMs > 0L) data.timeOfDay.dominantVibe else "—"
        canvas.drawText(TextUtils.ellipsize(peakVibe, peakPaint, 260f, TextUtils.TruncateAt.END).toString(), innerR, y - 4f, peakPaint)
        canvas.drawText("Peak Window", innerR, y + 40f, metricLblPaint)

        y += 84f
        drawDivider(canvas, innerL, innerR, y, c.hairline)
        y += 56f

        val secPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.subInk
            textSize = 25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        canvas.drawText("TOP TRACKS", innerL, y, secPaint)
        y += 56f

        if (topSongs.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c.mutedInk; textSize = 31f }
            canvas.drawText("No tracks played in this timeframe yet.", innerL, y, emptyPaint)
            y += 66f
        } else {
            val rankP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
            val trackP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c.ink; textSize = 33f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
            val artP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c.mutedInk; textSize = 29f; textAlign = Paint.Align.RIGHT }
            topSongs.forEachIndexed { idx, song ->
                rankP.color = if (idx == 0) c.accent else c.mutedInk
                canvas.drawText(String.format(Locale.US, "%02d", idx + 1), innerL, y, rankP)
                val artistEllip = TextUtils.ellipsize(song.displayArtist, artP, 260f, TextUtils.TruncateAt.END).toString()
                val artistW = artP.measureText(artistEllip)
                canvas.drawText(artistEllip, innerR, y, artP)
                val titleMaxW = (innerR - artistW - 24f - (innerL + 62f)).coerceAtLeast(180f)
                val titleEllip = TextUtils.ellipsize(song.displayTitle, trackP, titleMaxW, TextUtils.TruncateAt.END).toString()
                canvas.drawText(titleEllip, innerL + 62f, y, trackP)
                y += 74f
            }
        }

        if (hasTopArtist) {
            drawDivider(canvas, innerL, innerR, y - 16f, c.hairline)
            y += 46f
            canvas.drawText("TOP ARTIST", innerL, y, secPaint)
            val topArtPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = c.accent
                textSize = 35f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val topArtistName = TextUtils.ellipsize(data.topArtists.first().name, topArtPaint, 480f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(topArtistName, innerR, y, topArtPaint)
        }
    }
}
