package com.example.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.R
import com.example.data.model.Song
import com.example.data.model.WrappedData
import com.example.ui.components.ArtworkResolutionCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

object StatsCardImageGenerator {

    private const val CARD_WIDTH = 1080
    private const val CARD_HEIGHT = 1600

    suspend fun generateStatsCardBitmap(
        context: Context,
        wrappedData: WrappedData,
        timePeriodTitle: String,
        customMessage: String = ""
    ): Bitmap = withContext(Dispatchers.IO) {
        val sanitizedCustomMessage = InputLimits.clampSingleLine(
            customMessage,
            InputLimits.MAX_STATS_SHARE_MESSAGE_LENGTH
        ).trim()
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val topSong = wrappedData.topSong
        val heroArtBitmap = if (topSong != null) loadAlbumArtBitmap(context, topSong, 512) else null
        val appLogoBitmap = loadAppLogoBitmap(context)
        val dominantArtColor = extractDominantVibrantColor(heroArtBitmap) ?: Color.parseColor("#E2C9A8")

        // Subtle high-legibility editorial accent derived from album art (blended with warm alabaster)
        val accentColor = Color.rgb(
            ((Color.red(dominantArtColor) * 0.65f) + 235 * 0.35f).toInt().coerceIn(130, 245),
            ((Color.green(dominantArtColor) * 0.65f) + 235 * 0.35f).toInt().coerceIn(130, 245),
            ((Color.blue(dominantArtColor) * 0.65f) + 235 * 0.35f).toInt().coerceIn(130, 245)
        )
        val surfaceColor = Color.parseColor("#16181D")
        val elevatedSurfaceColor = Color.parseColor("#1D2027")
        val hairlineColor = Color.parseColor("#1EFFFFFF")
        val mutedTextColor = Color.parseColor("#9BA1AE")
        val subtleTextColor = Color.parseColor("#6E7482")

        // 1. Matte Obsidian Editorial Backdrop
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, CARD_HEIGHT.toFloat(),
                intArrayOf(
                    Color.parseColor("#121419"),
                    Color.parseColor("#0D0F13"),
                    Color.parseColor("#0A0B0E")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), bgPaint)

        // 2. Restrained Artwork Wash (single soft corner tint, no neon blobs)
        val washAlpha = Color.argb(36, Color.red(dominantArtColor), Color.green(dominantArtColor), Color.blue(dominantArtColor))
        val washZero = Color.argb(0, Color.red(dominantArtColor), Color.green(dominantArtColor), Color.blue(dominantArtColor))
        val washPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                CARD_WIDTH * 0.85f, 340f, 680f,
                intArrayOf(washAlpha, washZero),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(CARD_WIDTH * 0.85f, 340f, 680f, washPaint)

        // 3. Outer Crisp Hairline Frame
        val outerBorderRect = RectF(28f, 28f, CARD_WIDTH - 28f, CARD_HEIGHT - 28f)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = hairlineColor
        }
        canvas.drawRoundRect(outerBorderRect, 28f, 28f, borderPaint)

        // --- TOP EDITORIAL MASTHEAD ---
        var currentY = 92f

        val logoBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            color = Color.parseColor("#2AFFFFFF")
        }
        val mastLogoSize = 38f
        val brandTextStartX = if (appLogoBitmap != null) {
            val mastLogoRect = RectF(
                60f,
                currentY - 30f,
                60f + mastLogoSize,
                currentY - 30f + mastLogoSize
            )
            val scaledLogo = Bitmap.createScaledBitmap(appLogoBitmap, mastLogoSize.toInt(), mastLogoSize.toInt(), true)
            drawRoundedBitmap(canvas, scaledLogo, mastLogoRect, 10f)
            canvas.drawRoundRect(mastLogoRect, 10f, 10f, logoBorderPaint)
            60f + mastLogoSize + 14f
        } else {
            60f
        }

        val mastheadPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.04f
        }
        val brandTitle = "OffGrid Music"
        canvas.drawText(brandTitle, brandTextStartX, currentY - 2f, mastheadPaint)

        val brandWidth = mastheadPaint.measureText(brandTitle)
        val mastSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedTextColor
            textSize = 16.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            letterSpacing = 0.10f
        }
        val mastRecapX = brandTextStartX + brandWidth + 16f
        val mastRecapLabel = "•  LISTENING RECAP"
        canvas.drawText(mastRecapLabel, mastRecapX, currentY - 3f, mastSubPaint)
        val mastRightEdge = mastRecapX + mastSubPaint.measureText(mastRecapLabel)

        // Right Timeframe Badge Pill
        val periodText = timePeriodTitle.uppercase()
        val periodTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        val maxPeriodWidth = ((CARD_WIDTH - 60f) - (mastRightEdge + 22f)).coerceAtLeast(160f)
        var currentTextSize = 18.5f
        while (periodTextPaint.measureText(periodText) > maxPeriodWidth - 36f && currentTextSize > 12f) {
            currentTextSize -= 1f
            periodTextPaint.textSize = currentTextSize
        }
        val measuredPeriodW = periodTextPaint.measureText(periodText)
        val periodPillRect = RectF(
            (CARD_WIDTH - 60f) - measuredPeriodW - 36f,
            currentY - 31f,
            CARD_WIDTH - 60f,
            currentY + 13f
        )
        val periodPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = elevatedSurfaceColor }
        val periodPillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = hairlineColor
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        canvas.drawRoundRect(periodPillRect, 22f, 22f, periodPillBg)
        canvas.drawRoundRect(periodPillRect, 22f, 22f, periodPillStroke)
        canvas.drawText(periodText, periodPillRect.left + 18f, currentY - 2f, periodTextPaint)

        // Masthead rule
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = hairlineColor
            strokeWidth = 1.5f
        }
        canvas.drawLine(60f, currentY + 30f, CARD_WIDTH - 60f, currentY + 30f, rulePaint)
        currentY += 60f

        // --- HERO METRICS ROW: TOTAL TIME (LEFT) + STREAK (RIGHT) ---
        val heroRowHeight = 230f
        val leftBentoRect = RectF(60f, currentY, 668f, currentY + heroRowHeight)
        val rightBentoRect = RectF(688f, currentY, CARD_WIDTH - 60f, currentY + heroRowHeight)

        val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceColor }
        val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = hairlineColor
        }
        canvas.drawRoundRect(leftBentoRect, 22f, 22f, cardFillPaint)
        canvas.drawRoundRect(leftBentoRect, 22f, 22f, cardStrokePaint)

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedTextColor
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        canvas.drawText("TOTAL LISTENING", leftBentoRect.left + 30f, currentY + 46f, eyebrowPaint)

        val durationFormatted = formatStatsCardDuration(wrappedData.totalMinutes)
        val bigValPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 72f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = -0.03f
        }
        var durSize = 72f
        while (bigValPaint.measureText(durationFormatted) > leftBentoRect.width() - 60f && durSize > 40f) {
            durSize -= 2f
            bigValPaint.textSize = durSize
        }
        canvas.drawText(durationFormatted, leftBentoRect.left + 30f, currentY + 134f, bigValPaint)

        val subMetricsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedTextColor
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val statsRowText = "${wrappedData.totalTracks} plays  •  ${wrappedData.uniqueTracks} unique  •  ${wrappedData.activeDaysCount} active days"
        val ellipsizedStatsRow = TextUtils.ellipsize(
            statsRowText,
            subMetricsPaint,
            leftBentoRect.width() - 60f,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(ellipsizedStatsRow, leftBentoRect.left + 30f, currentY + 192f, subMetricsPaint)

        // Right Card: Streak Record
        canvas.drawRoundRect(rightBentoRect, 22f, 22f, cardFillPaint)
        canvas.drawRoundRect(rightBentoRect, 22f, 22f, cardStrokePaint)

        val amberAccent = Color.parseColor("#E8B05C")
        val streakHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = amberAccent
            textSize = 17f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        canvas.drawText("STREAK", rightBentoRect.left + 26f, currentY + 44f, streakHeaderPaint)

        val streakValPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 40f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val streakSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = subtleTextColor
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        val currentStreakStr = "${wrappedData.currentStreakDays}d"
        canvas.drawText(currentStreakStr, rightBentoRect.left + 26f, currentY + 96f, streakValPaint)
        canvas.drawText("CURRENT", rightBentoRect.right - 26f, currentY + 90f, streakSubPaint)

        canvas.drawLine(
            rightBentoRect.left + 26f,
            currentY + 120f,
            rightBentoRect.right - 26f,
            currentY + 120f,
            rulePaint
        )

        canvas.drawText("BEST RECORD", rightBentoRect.left + 26f, currentY + 154f, eyebrowPaint)
        val bestStreakStr = "${wrappedData.longestStreakDays}d"
        canvas.drawText(bestStreakStr, rightBentoRect.left + 26f, currentY + 204f, streakValPaint)
        canvas.drawText("ALL-TIME", rightBentoRect.right - 26f, currentY + 198f, streakSubPaint)

        currentY += heroRowHeight + 22f

        // --- LISTENER PROFILE & PEAK WINDOW STRIP ---
        val personaCardHeight = 104f
        val personaCardRect = RectF(60f, currentY, CARD_WIDTH - 60f, currentY + personaCardHeight)
        canvas.drawRoundRect(personaCardRect, 20f, 20f, cardFillPaint)
        canvas.drawRoundRect(personaCardRect, 20f, 20f, cardStrokePaint)

        canvas.drawText("LISTENER PROFILE", personaCardRect.left + 28f, currentY + 36f, eyebrowPaint)

        val personaValPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 31f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val vibeBadgeText = wrappedData.timeOfDay.dominantVibe
        val personaMaxW = personaCardRect.width() - 340f
        val personaTitleStr = TextUtils.ellipsize(
            wrappedData.listenerArchetype,
            personaValPaint,
            personaMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(personaTitleStr, personaCardRect.left + 28f, currentY + 79f, personaValPaint)

        val vibeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val vibeTextW = vibeTextPaint.measureText(vibeBadgeText)
        val vibePillRect = RectF(
            personaCardRect.right - vibeTextW - 52f,
            currentY + 28f,
            personaCardRect.right - 24f,
            currentY + 76f
        )
        val vibePillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(30, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        }
        canvas.drawRoundRect(vibePillRect, 24f, 24f, vibePillBg)
        canvas.drawText(vibeBadgeText, vibePillRect.left + 22f, vibePillRect.centerY() + 7f, vibeTextPaint)

        currentY += personaCardHeight + 24f

        // --- #1 MOST PLAYED TRACK SPOTLIGHT (PROMINENT HERO CARD) ---
        val anthemCardHeight = 314f
        val anthemCardRect = RectF(60f, currentY, CARD_WIDTH - 60f, currentY + anthemCardHeight)
        val anthemFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = elevatedSurfaceColor }
        canvas.drawRoundRect(anthemCardRect, 24f, 24f, anthemFillPaint)
        canvas.drawRoundRect(anthemCardRect, 24f, 24f, cardStrokePaint)

        val artSize = 258f
        val artRect = RectF(
            anthemCardRect.left + 28f,
            anthemCardRect.top + 28f,
            anthemCardRect.left + 28f + artSize,
            anthemCardRect.top + 28f + artSize
        )

        // Subtle matte vinyl disc peeking right of enlarged album sleeve
        val vinylCenterX = artRect.right - 34f
        val vinylCenterY = artRect.centerY()
        val vinylRadius = artSize * 0.42f
        val vinylDiscPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D0F12")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius, vinylDiscPaint)
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1DFFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.80f, groovePaint)
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.58f, groovePaint)
        val vinylCenterLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dominantArtColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.24f, vinylCenterLabelPaint)
        canvas.drawCircle(vinylCenterX, vinylCenterY, vinylRadius * 0.08f, vinylDiscPaint)

        val textStartX = artRect.right + 98f
        val textMaxW = (anthemCardRect.right - textStartX - 28f).coerceAtLeast(220f)

        if (topSong != null) {
            if (heroArtBitmap != null) {
                val scaledHeroArt = Bitmap.createScaledBitmap(heroArtBitmap, artSize.toInt(), artSize.toInt(), true)
                drawRoundedBitmap(canvas, scaledHeroArt, artRect, 22f)
            } else {
                drawStylizedArtworkPlaceholder(canvas, artRect, 22f)
            }
            val sleeveBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.8f
                color = Color.parseColor("#38FFFFFF")
            }
            canvas.drawRoundRect(artRect, 22f, 22f, sleeveBorderPaint)

            val topLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                textSize = 18.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = 0.14f
            }
            canvas.drawText("NO. 01  •  MOST PLAYED", textStartX, anthemCardRect.top + 54f, topLabelPaint)

            if (wrappedData.topSongPlayCount > 0) {
                val playsBadgeStr = "${wrappedData.topSongPlayCount} PLAYS"
                val playsBadgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentColor
                    textSize = 17.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    letterSpacing = 0.06f
                }
                val playsW = playsBadgePaint.measureText(playsBadgeStr)
                val playsPillRect = RectF(
                    anthemCardRect.right - 26f - playsW - 24f,
                    anthemCardRect.top + 29f,
                    anthemCardRect.right - 26f,
                    anthemCardRect.top + 63f
                )
                val playsPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(26, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
                }
                canvas.drawRoundRect(playsPillRect, 17f, 17f, playsPillBg)
                canvas.drawText(playsBadgeStr, playsPillRect.left + 12f, playsPillRect.centerY() + 6f, playsBadgePaint)
            }

            // Enlarged #1 Song Title (supports up to 2 crisp wrapped lines)
            val songTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 48f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = -0.02f
            }
            val titleLayout = StaticLayout.Builder.obtain(
                topSong.displayTitle,
                0,
                topSong.displayTitle.length,
                songTitlePaint,
                textMaxW.toInt()
            )
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .setLineSpacing(2f, 1.05f)
                .build()

            val titleTopY = anthemCardRect.top + if (titleLayout.lineCount == 1) 104f else 82f
            canvas.save()
            canvas.translate(textStartX, titleTopY)
            titleLayout.draw(canvas)
            canvas.restore()

            val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#DCE1EB")
                textSize = 27f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val artistBaselineY = (titleTopY + titleLayout.height + 40f).coerceAtMost(anthemCardRect.bottom - 58f)
            val artistEllipsized = TextUtils.ellipsize(topSong.displayArtist, artistPaint, textMaxW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(artistEllipsized, textStartX, artistBaselineY, artistPaint)

            val albumSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedTextColor
                textSize = 21f
            }
            val albumStr = if (topSong.album.isNotBlank() && !topSong.album.equals("<unknown>", ignoreCase = true)) {
                topSong.album
            } else {
                "Most repeated track"
            }
            val albumBaselineY = (artistBaselineY + 34f).coerceAtMost(anthemCardRect.bottom - 26f)
            val albumEllipsized = TextUtils.ellipsize(albumStr, albumSubPaint, textMaxW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(albumEllipsized, textStartX, albumBaselineY, albumSubPaint)
        } else {
            drawStylizedArtworkPlaceholder(canvas, artRect, 22f)
            canvas.drawText("NO. 01  •  MOST PLAYED", textStartX, anthemCardRect.top + 60f, eyebrowPaint)
            val songTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 40f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("Start playing your library", textStartX, anthemCardRect.top + 136f, songTitlePaint)
            val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedTextColor
                textSize = 24f
            }
            canvas.drawText("Your top track will appear here", textStartX, anthemCardRect.top + 180f, artistPaint)
        }

        currentY += anthemCardHeight + 30f

        // --- TOP TRACKS LEADERBOARD (SINGLE UNIFIED EDITORIAL TABLE) ---
        canvas.drawText("TOP ROTATION", 64f, currentY + 18f, eyebrowPaint)

        wrappedData.topArtists.firstOrNull()?.let { topArtist ->
            val topArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                textSize = 19f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val artistBadge = TextUtils.ellipsize(
                "Top Artist: ${topArtist.name}",
                topArtistPaint,
                480f,
                TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(artistBadge, CARD_WIDTH - 64f, currentY + 18f, topArtistPaint)
        }

        currentY += 36f

        val topSongsList = wrappedData.topSongs.take(5)
        val maxPlaysInList = (topSongsList.firstOrNull()?.playCount ?: 1).coerceAtLeast(1)
        val rowHeight = if (sanitizedCustomMessage.isNotEmpty()) 90f else 96f
        val listCardHeight = (topSongsList.size.coerceAtLeast(1) * rowHeight) + 16f
        val listCardRect = RectF(60f, currentY, CARD_WIDTH - 60f, currentY + listCardHeight)
        canvas.drawRoundRect(listCardRect, 22f, 22f, cardFillPaint)
        canvas.drawRoundRect(listCardRect, 22f, 22f, cardStrokePaint)

        var rowY = currentY + 8f
        topSongsList.forEachIndexed { index, song ->
            val rowTop = rowY
            val rowCenterY = rowTop + rowHeight / 2f

            if (index > 0) {
                canvas.drawLine(84f, rowTop, CARD_WIDTH - 84f, rowTop, rulePaint)
            }

            // Tabular 2-digit rank ("01" .. "05")
            val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (index == 0) accentColor else subtleTextColor
                textSize = 23f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(String.format(Locale.US, "%02d", index + 1), listCardRect.left + 40f, rowCenterY + 8f, rankPaint)

            // Mini Album Art Thumbnail (58x58)
            val thumbSize = 58f
            val thumbRect = RectF(
                listCardRect.left + 74f,
                rowCenterY - thumbSize / 2f,
                listCardRect.left + 74f + thumbSize,
                rowCenterY + thumbSize / 2f
            )
            val thumbBmp = loadAlbumArtBitmap(context, song, 144)
            if (thumbBmp != null) {
                val scaledThumb = Bitmap.createScaledBitmap(thumbBmp, thumbSize.toInt(), thumbSize.toInt(), true)
                drawRoundedBitmap(canvas, scaledThumb, thumbRect, 12f)
            } else {
                drawStylizedArtworkPlaceholder(canvas, thumbRect, 12f)
            }

            val rowTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val rowArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedTextColor
                textSize = 19f
            }

            val textLeft = thumbRect.right + 18f
            val maxTextW2 = listCardRect.width() - 332f
            val itemTitle = TextUtils.ellipsize(song.displayTitle, rowTitlePaint, maxTextW2, TextUtils.TruncateAt.END).toString()
            val itemArtist = TextUtils.ellipsize(song.displayArtist, rowArtistPaint, maxTextW2, TextUtils.TruncateAt.END).toString()

            canvas.drawText(itemTitle, textLeft, rowCenterY - 4f, rowTitlePaint)
            canvas.drawText(itemArtist, textLeft, rowCenterY + 22f, rowArtistPaint)

            if (song.playCount > 0) {
                val countText = "${song.playCount} plays"
                val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (index == 0) accentColor else Color.parseColor("#D5DAE4")
                    textSize = 20f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.RIGHT
                }
                canvas.drawText(countText, listCardRect.right - 26f, rowCenterY - 4f, countPaint)

                val barWidth = 108f
                val barRight = listCardRect.right - 26f
                val barLeft = barRight - barWidth
                val barTop = rowCenterY + 12f
                val barBottom = barTop + 6f
                val trackRect = RectF(barLeft, barTop, barRight, barBottom)
                val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1DFFFFFF") }
                canvas.drawRoundRect(trackRect, 3f, 3f, trackPaint)

                val fraction = (song.playCount.toFloat() / maxPlaysInList.toFloat()).coerceIn(0.12f, 1f)
                val fillRect = RectF(barRight - barWidth * fraction, barTop, barRight, barBottom)
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (index == 0) accentColor else Color.parseColor("#7D8596")
                }
                canvas.drawRoundRect(fillRect, 3f, 3f, fillPaint)
            }

            rowY += rowHeight
        }

        // --- OPTIONAL USER CUSTOM ONE-LINE NOTE AT BOTTOM ---
        val footerY = CARD_HEIGHT - 64f
        val footerRuleY = footerY - 30f
        if (sanitizedCustomMessage.isNotEmpty()) {
            val noteBannerHeight = 66f
            val availableTop = listCardRect.bottom + 14f
            val availableBottom = footerRuleY - 16f
            val noteTop = ((availableTop + availableBottom - noteBannerHeight) / 2f)
                .coerceIn(availableTop, (availableBottom - noteBannerHeight).coerceAtLeast(availableTop))
            val noteRect = RectF(60f, noteTop, CARD_WIDTH - 60f, noteTop + noteBannerHeight)

            val noteBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = elevatedSurfaceColor
            }
            val noteStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.argb(
                    88,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
            }
            canvas.drawRoundRect(noteRect, 18f, 18f, noteBgPaint)
            canvas.drawRoundRect(noteRect, 18f, 18f, noteStrokePaint)

            val noteMaxTextWidth = (noteRect.width() - 56f).coerceAtLeast(200f)
            val noteTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 27f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = 0.01f
            }
            var fittedSize = 27f
            while (noteTextPaint.measureText(sanitizedCustomMessage) > noteMaxTextWidth && fittedSize > 20f) {
                fittedSize -= 1f
                noteTextPaint.textSize = fittedSize
            }
            val displayNote = TextUtils.ellipsize(
                sanitizedCustomMessage,
                noteTextPaint,
                noteMaxTextWidth,
                TextUtils.TruncateAt.END
            ).toString()

            val noteLayout = StaticLayout.Builder.obtain(
                displayNote,
                0,
                displayNote.length,
                noteTextPaint,
                noteMaxTextWidth.toInt()
            )
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(1)
                .setIncludePad(false)
                .build()

            val noteTextY = noteRect.centerY() - (noteLayout.height / 2f)
            canvas.save()
            canvas.translate(noteRect.left + 28f, noteTextY)
            noteLayout.draw(canvas)
            canvas.restore()
        }

        // --- MINIMAL EDITORIAL FOOTER ---
        canvas.drawLine(60f, footerRuleY, (CARD_WIDTH - 60).toFloat(), footerRuleY, rulePaint)

        val footerLogoSize = 30f
        val footerBrandStartX = if (appLogoBitmap != null) {
            val footerLogoRect = RectF(
                60f,
                footerY - 15f,
                60f + footerLogoSize,
                footerY - 15f + footerLogoSize
            )
            val scaledFooterLogo = Bitmap.createScaledBitmap(appLogoBitmap, footerLogoSize.toInt(), footerLogoSize.toInt(), true)
            drawRoundedBitmap(canvas, scaledFooterLogo, footerLogoRect, 8f)
            canvas.drawRoundRect(footerLogoRect, 8f, 8f, logoBorderPaint)
            60f + footerLogoSize + 12f
        } else {
            60f
        }

        val footerLeftPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.03f
        }
        canvas.drawText("OffGrid Music", footerBrandStartX, footerY + 8f, footerLeftPaint)

        val footerRightPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = subtleTextColor
            textSize = 19f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("Local Listening Archive", CARD_WIDTH - 60f, footerY + 8f, footerRightPaint)

        return@withContext bitmap
    }

    private fun loadAppLogoBitmap(context: Context): Bitmap? {
        return try {
            BitmapFactory.decodeResource(context.resources, R.drawable.app_logo)
        } catch (_: Exception) {
            null
        }
    }

    private fun drawStylizedArtworkPlaceholder(canvas: Canvas, rect: RectF, cornerRadius: Float) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#222630")
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor("#44FFFFFF")
        }
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() * 0.28f, ringPaint)
    }

    private fun extractDominantVibrantColor(bitmap: Bitmap?): Int? {
        if (bitmap == null) return null
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0L
            for (x in 0 until scaled.width) {
                for (y in 0 until scaled.height) {
                    val pixel = scaled.getPixel(x, y)
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    val brightness = (r + g + b) / 3
                    if (brightness in 35..235) {
                        rSum += r
                        gSum += g
                        bSum += b
                        count++
                    }
                }
            }
            if (count > 0) {
                Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun formatStatsCardDuration(totalMins: Long): String {
        val hours = totalMins / 60
        val mins = totalMins % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours} hours"
            else -> "${totalMins} mins"
        }
    }

    private fun decodeFileHighRes(filePath: String, targetSize: Int): Bitmap? {
        val file = File(filePath)
        if (!file.exists() || file.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetSize && bounds.outHeight / (sample * 2) >= targetSize) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(filePath, decodeOpts) ?: return null
        return Bitmap.createScaledBitmap(decoded, targetSize, targetSize, true)
    }

    private suspend fun loadAlbumArtBitmap(context: Context, song: Song, targetSize: Int): Bitmap? {
        try {
            // 1. Prefer authoritative/cached high-res artwork (manual, hashed disk cache, embedded)
            val authoritativeUri = try {
                ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
                    ?: ArtworkResolutionCache.getAuthoritativeArtwork(context, song)
            } catch (_: Exception) {
                null
            }
            if (!authoritativeUri.isNullOrBlank()) {
                if (authoritativeUri.startsWith("file://")) {
                    val filePath = Uri.parse(authoritativeUri).path
                    if (!filePath.isNullOrBlank()) {
                        decodeFileHighRes(filePath, targetSize)?.let { return it }
                    }
                } else if (authoritativeUri.startsWith("content://")) {
                    try {
                        context.contentResolver.openInputStream(Uri.parse(authoritativeUri))?.use { stream ->
                            val decoded = BitmapFactory.decodeStream(stream)
                            if (decoded != null) {
                                return Bitmap.createScaledBitmap(decoded, targetSize, targetSize, true)
                            }
                        }
                    } catch (_: Exception) {}
                }
            }

            // 2. Check legacy cached artwork file
            val cacheDir = File(context.cacheDir, "artworks")
            val cacheFile = File(cacheDir, "${song.id}.jpg")
            if (cacheFile.exists() && cacheFile.length() > 0) {
                decodeFileHighRes(cacheFile.absolutePath, targetSize)?.let { return it }
            }

            // 3. Try reading full-res embedded artwork from song file path
            if (song.path.isNotBlank() && File(song.path).exists()) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(song.path)
                    val artBytes = mmr.embeddedPicture
                    if (artBytes != null && artBytes.isNotEmpty()) {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, opts)

                        var sample = 1
                        while (opts.outWidth / (sample * 2) >= targetSize && opts.outHeight / (sample * 2) >= targetSize) {
                            sample *= 2
                        }

                        val decodeOpts = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        val decoded = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, decodeOpts)
                        if (decoded != null) {
                            return Bitmap.createScaledBitmap(decoded, targetSize, targetSize, true)
                        }
                    }
                } finally {
                    try { mmr.release() } catch (_: Exception) {}
                }
            }

            // 4. Fallback to artworkUri
            val uriToTry = song.artworkUri
            if (!uriToTry.isNullOrBlank()) {
                try {
                    val uri = Uri.parse(uriToTry)
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val decoded = BitmapFactory.decodeStream(stream)
                        if (decoded != null) {
                            return Bitmap.createScaledBitmap(decoded, targetSize, targetSize, true)
                        }
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return null
    }

    private fun drawRoundedBitmap(canvas: Canvas, bitmap: Bitmap, rect: RectF, cornerRadius: Float) {
        val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val clipCanvas = Canvas(output)
        val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        val rRect = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        clipCanvas.drawRoundRect(rRect, cornerRadius, cornerRadius, clipPaint)
        clipPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        clipCanvas.drawBitmap(bitmap, 0f, 0f, clipPaint)

        canvas.drawBitmap(output, null, rect, Paint(Paint.ANTI_ALIAS_FLAG))
    }

    suspend fun saveBitmapToCache(context: Context, bitmap: Bitmap): Uri? = withContext(Dispatchers.IO) {
        try {
            val imagesFolder = File(context.cacheDir, "images").apply { mkdirs() }
            val file = File(imagesFolder, "offgrid_stats_${System.currentTimeMillis()}.png")
            val stream = FileOutputStream(file)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            stream.flush()
            stream.close()

            return@withContext FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (e: Exception) {
            e.printStackTrace()
            return@withContext null
        }
    }

    fun shareImageCard(context: Context, imageUri: Uri, captionText: String) {
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, imageUri)
                putExtra(Intent.EXTRA_TEXT, captionText)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Share My Stats Card"))
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to launch share dialog: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun saveImageToGallery(context: Context, bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
        try {
            val filename = "OffGrid_Recap_${System.currentTimeMillis()}.png"
            var fos: OutputStream? = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/OffGrid")
                }
                val imageUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                if (imageUri != null) {
                    fos = context.contentResolver.openOutputStream(imageUri)
                }
            } else {
                val imagesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).toString() + "/OffGrid"
                val file = File(imagesDir).apply { if (!exists()) mkdirs() }
                val image = File(file, filename)
                fos = FileOutputStream(image)
            }

            fos?.use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            return@withContext true
        } catch (e: Exception) {
            e.printStackTrace()
            return@withContext false
        }
    }
}
