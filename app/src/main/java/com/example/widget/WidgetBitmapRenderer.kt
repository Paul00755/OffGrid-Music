package com.example.widget

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import com.example.data.model.Song
import kotlin.math.sin

object WidgetBitmapRenderer {

    data class WidgetThemeColors(
        val accentColor: Int,
        val containerBgColor: Int,
        val containerBorderColor: Int,
        val iconColor: Int,
        val titleColor: Int,
        val subtitleColor: Int,
        val durationColor: Int
    )

    enum class ButtonIconType {
        PREV,
        PLAY_PAUSE,
        NEXT,
        FAVORITE
    }

    private var cachedSongKey: String? = null
    private var cachedSourceBitmap: Bitmap? = null
    private var cachedColors: WidgetThemeColors? = null

    private val buttonBitmapCache = mutableMapOf<String, Bitmap>()
    private val backgroundBitmapCache = mutableMapOf<String, Bitmap>()
    private val artworkBitmapCache = mutableMapOf<String, Bitmap>()
    private val progressBitmapCache = mutableMapOf<String, Bitmap>()

    fun getRenderDensity(context: Context): Float {
        return context.resources.displayMetrics.density.coerceIn(1.25f, 1.85f)
    }

    @Synchronized
    fun getOrLoadSongBitmap(context: Context, song: Song?): Bitmap? {
        if (song == null) {
            clearCache()
            return null
        }
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val key = "${song.id}_${song.displayTitle}_${manualCover ?: song.artworkUri ?: song.contentUriString}"
        if (key == cachedSongKey && cachedSourceBitmap != null && !cachedSourceBitmap!!.isRecycled) {
            return cachedSourceBitmap
        }

        clearCache()
        val bmp = loadSongBitmap(context, song)
        cachedSongKey = key
        cachedSourceBitmap = bmp
        cachedColors = computeThemeColors(bmp)
        return bmp
    }

    @Synchronized
    fun getThemeColors(
        songBitmap: Bitmap?,
        isDynamicTheme: Boolean = true,
        manualAccentColor: Int? = null,
        isLightTheme: Boolean = false
    ): WidgetThemeColors {
        val colors = computeThemeColors(songBitmap, isDynamicTheme, manualAccentColor, isLightTheme)
        cachedColors = colors
        return colors
    }

    @Synchronized
    fun clearCache() {
        cachedSongKey = null
        cachedSourceBitmap = null
        cachedColors = null
        buttonBitmapCache.clear()
        backgroundBitmapCache.clear()
        artworkBitmapCache.clear()
        progressBitmapCache.clear()
    }

    @Synchronized
    fun invalidateSong(songId: Long) {
        clearCache()
    }

    fun computeThemeColors(
        bitmap: Bitmap?,
        isDynamicTheme: Boolean = true,
        manualAccentColor: Int? = null,
        isLightTheme: Boolean = false
    ): WidgetThemeColors {
        val accent = if (isDynamicTheme) {
            val extracted = extractDominantAccentColor(bitmap)
            extracted ?: manualAccentColor ?: Color.parseColor("#FF9100")
        } else {
            manualAccentColor ?: Color.parseColor("#FF9100")
        }
        val r = Color.red(accent)
        val g = Color.green(accent)
        val b = Color.blue(accent)

        if (isLightTheme) {
            // Soft luminous pastel-tinted light card surface
            val bgR = (r * 0.08f + 248 * 0.92f).toInt().coerceIn(0, 255)
            val bgG = (g * 0.08f + 250 * 0.92f).toInt().coerceIn(0, 255)
            val bgB = (b * 0.09f + 252 * 0.91f).toInt().coerceIn(0, 255)
            val containerBg = Color.rgb(bgR, bgG, bgB)

            val strokeR = (r * 0.24f + 203 * 0.76f).toInt().coerceIn(0, 255)
            val strokeG = (g * 0.24f + 213 * 0.76f).toInt().coerceIn(0, 255)
            val strokeB = (b * 0.24f + 225 * 0.76f).toInt().coerceIn(0, 255)
            val containerBorder = Color.rgb(strokeR, strokeG, strokeB)

            return WidgetThemeColors(
                accentColor = accent,
                containerBgColor = containerBg,
                containerBorderColor = containerBorder,
                iconColor = Color.parseColor("#1E293B"),
                titleColor = Color.parseColor("#0F172A"),
                subtitleColor = Color.parseColor("#475569"),
                durationColor = Color.parseColor("#64748B")
            )
        }

        // Deep charcoal-navy card surface subtly harmonized with accent
        val bgR = (r * 0.09f + 22 * 0.91f).toInt().coerceIn(0, 255)
        val bgG = (g * 0.09f + 25 * 0.91f).toInt().coerceIn(0, 255)
        val bgB = (b * 0.11f + 34 * 0.89f).toInt().coerceIn(0, 255)
        val containerBg = Color.rgb(bgR, bgG, bgB)

        val strokeR = (r * 0.32f + 42 * 0.68f).toInt().coerceIn(0, 255)
        val strokeG = (g * 0.30f + 46 * 0.70f).toInt().coerceIn(0, 255)
        val strokeB = (b * 0.35f + 58 * 0.65f).toInt().coerceIn(0, 255)
        val containerBorder = Color.rgb(strokeR, strokeG, strokeB)

        return WidgetThemeColors(
            accentColor = accent,
            containerBgColor = containerBg,
            containerBorderColor = containerBorder,
            iconColor = Color.WHITE,
            titleColor = Color.WHITE,
            subtitleColor = Color.parseColor("#9AA2B1"),
            durationColor = Color.parseColor("#8D95A5")
        )
    }

    fun extractDominantAccentColor(bitmap: Bitmap?): Int? {
        if (bitmap == null || bitmap.isRecycled) return null
        try {
            val extracted = com.example.util.ArtworkColorExtractor.findProminentColor(bitmap)
            if (extracted != null) {
                val r = (extracted.red * 255f).toInt().coerceIn(0, 255)
                val g = (extracted.green * 255f).toInt().coerceIn(0, 255)
                val b = (extracted.blue * 255f).toInt().coerceIn(0, 255)
                return Color.rgb(r, g, b)
            }
        } catch (_: Exception) {}
        return Color.parseColor("#FF6D3F")
    }

    fun loadSongBitmap(context: Context, song: Song?): Bitmap? {
        if (song == null) return null

        // 1. Check authoritative in-memory notification bitmap
        val memBmp = com.example.util.ArtworkManager.getCachedNotificationBitmap(song.id, song.path)
        if (memBmp != null && !memBmp.isRecycled) return memBmp

        // 2. Check in-memory notification artwork bytes
        val memBytes = com.example.util.ArtworkManager.getCachedNotificationArtwork(song.id, song.path)
        if (memBytes != null && memBytes.isNotEmpty()) {
            try {
                val bmp = BitmapFactory.decodeByteArray(memBytes, 0, memBytes.size)
                if (bmp != null) {
                    com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                    return bmp
                }
            } catch (_: Throwable) {}
        }

        // 3. Resolve effective per-song image URI (manual cover or cached disk cover)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedDisk = com.example.ui.components.ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
        val artUriStr = manualCover ?: cachedDisk

        if (!artUriStr.isNullOrBlank()) {
            try {
                val uri = Uri.parse(artUriStr)
                if (artUriStr.startsWith("content://")) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        try {
                            val thumb = context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
                            if (thumb != null) {
                                com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, thumb, song.path)
                                return thumb
                            }
                        } catch (_: Exception) {}
                    }
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = 1
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        val bmp = BitmapFactory.decodeStream(stream, null, options)
                        if (bmp != null) {
                            com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                            return bmp
                        }
                    }
                } else if (artUriStr.startsWith("file://") || artUriStr.startsWith("/")) {
                    val path = if (artUriStr.startsWith("file://")) uri.path else artUriStr
                    if (path != null && java.io.File(path).exists()) {
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = 1
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        val bmp = BitmapFactory.decodeFile(path, options)
                        if (bmp != null) {
                            com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                            return bmp
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // 4. Synchronous extraction via ArtworkManager (strictly per-song embedded tags)
        try {
            val rawBytes = com.example.util.ArtworkManager.getNotificationArtworkBytes(
                context,
                song.id,
                song.path,
                song.albumId,
                song.artworkUri
            )
            if (rawBytes != null && rawBytes.isNotEmpty()) {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                if (bmp != null) {
                    com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                    return bmp
                }
            }
        } catch (_: Throwable) {}

        // 5. Fallback: MediaMetadataRetriever embedded picture
        return try {
            val retriever = MediaMetadataRetriever()
            try {
                var setOk = false
                if (song.contentUriString.isNotBlank()) {
                    try {
                        retriever.setDataSource(context, Uri.parse(song.contentUriString))
                        setOk = true
                    } catch (_: Exception) {}
                }
                if (!setOk && song.path.isNotBlank() && java.io.File(song.path).exists()) {
                    retriever.setDataSource(song.path)
                    setOk = true
                }
                if (setOk) {
                    val artBytes = retriever.embeddedPicture
                    if (artBytes != null) {
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = 1
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        val bmp = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, options)
                        if (bmp != null) {
                            com.example.util.ArtworkManager.putCachedNotificationBitmap(song.id, bmp, song.path)
                            bmp
                        } else null
                    } else null
                } else null
            } finally {
                try { retriever.release() } catch (_: Throwable) {}
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun renderCardBackground(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        cornerRadiusDp: Float,
        bgColor: Int,
        borderColor: Int
    ): Bitmap {
        val key = "bg_${widthPx}_${heightPx}_${cornerRadiusDp}_${bgColor}_${borderColor}"
        backgroundBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val density = getRenderDensity(context)
        val radiusPx = (cornerRadiusDp * density).coerceAtMost(minOf(widthPx, heightPx) * 0.45f)

        val bitmap = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val strokeWidth = 1.2f * density
        val halfStroke = strokeWidth / 2f
        val rect = RectF(halfStroke, halfStroke, widthPx - halfStroke, heightPx - halfStroke)

        paint.style = Paint.Style.FILL
        paint.color = bgColor
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeWidth
        paint.color = borderColor
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        backgroundBitmapCache[key] = bitmap
        return bitmap
    }

    @Synchronized
    fun renderLyricsGradientBackground(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        cornerRadiusDp: Float,
        accentColor: Int,
        isLightTheme: Boolean,
        borderColor: Int
    ): Bitmap {
        val key = "lyrics_grad_bg_${widthPx}_${heightPx}_${cornerRadiusDp}_${accentColor}_${isLightTheme}_${borderColor}"
        backgroundBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val safeW = widthPx.coerceAtLeast(1)
        val safeH = heightPx.coerceAtLeast(1)
        val density = getRenderDensity(context)
        val radiusPx = (cornerRadiusDp * density).coerceAtMost(minOf(safeW, safeH) * 0.45f)

        val bitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val strokeWidth = 1.25f * density
        val halfStroke = strokeWidth / 2f
        val rect = RectF(halfStroke, halfStroke, safeW - halfStroke, safeH - halfStroke)

        val ar = Color.red(accentColor)
        val ag = Color.green(accentColor)
        val ab = Color.blue(accentColor)

        fun blend(baseR: Int, baseG: Int, baseB: Int, ratio: Float): Int {
            val inv = 1f - ratio
            return Color.rgb(
                (baseR * inv + ar * ratio).toInt().coerceIn(0, 255),
                (baseG * inv + ag * ratio).toInt().coerceIn(0, 255),
                (baseB * inv + ab * ratio).toInt().coerceIn(0, 255)
            )
        }

        // Clean solid card base so the center stays neat, sharp, and legible
        val baseColor = if (isLightTheme) {
            Color.rgb(250, 251, 253)
        } else {
            Color.rgb(12, 15, 22)
        }

        // Shift companion corner hue subtly for multi-corner depth while staying true to track artwork
        val hsv = FloatArray(3)
        Color.colorToHSV(accentColor, hsv)
        hsv[0] = (hsv[0] + 38f) % 360f
        hsv[1] = hsv[1].coerceIn(0.32f, 0.85f)
        hsv[2] = if (isLightTheme) hsv[2].coerceIn(0.55f, 0.88f) else hsv[2].coerceIn(0.45f, 0.90f)
        val companionColor = Color.HSVToColor(hsv)
        val cr = Color.red(companionColor)
        val cg = Color.green(companionColor)
        val cb = Color.blue(companionColor)

        val primaryCornerColor: Int
        val secondaryCornerColor: Int
        val subtleTopRightColor: Int
        val subtleBottomLeftColor: Int
        val effectiveBorderColor: Int

        if (isLightTheme) {
            primaryCornerColor = Color.argb(74, ar, ag, ab)
            secondaryCornerColor = Color.argb(62, cr, cg, cb)
            subtleTopRightColor = Color.argb(30, cr, cg, cb)
            subtleBottomLeftColor = Color.argb(28, ar, ag, ab)
            effectiveBorderColor = Color.argb(
                90,
                (Color.red(borderColor) * 0.58f + ar * 0.42f).toInt().coerceIn(0, 255),
                (Color.green(borderColor) * 0.58f + ag * 0.42f).toInt().coerceIn(0, 255),
                (Color.blue(borderColor) * 0.58f + ab * 0.42f).toInt().coerceIn(0, 255)
            )
        } else {
            primaryCornerColor = Color.argb(98, ar, ag, ab)
            secondaryCornerColor = Color.argb(86, cr, cg, cb)
            subtleTopRightColor = Color.argb(42, cr, cg, cb)
            subtleBottomLeftColor = Color.argb(38, ar, ag, ab)
            effectiveBorderColor = Color.argb(
                104,
                (ar * 0.46f + 190 * 0.54f).toInt().coerceIn(0, 255),
                (ag * 0.46f + 200 * 0.54f).toInt().coerceIn(0, 255),
                (ab * 0.46f + 220 * 0.54f).toInt().coerceIn(0, 255)
            )
        }

        // Solid clean interior base
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = baseColor
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Tight corner-only radial glows so the center behind lyrics remains clean and crisp
        val cornerRadiusPx = minOf(safeW, safeH) * 0.86f
        val accentCornerRadiusPx = minOf(safeW, safeH) * 0.58f

        // Top-left corner bloom
        paint.shader = RadialGradient(
            0f, 0f, cornerRadiusPx,
            intArrayOf(primaryCornerColor, Color.argb((Color.alpha(primaryCornerColor) * 0.28f).toInt(), ar, ag, ab), Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Bottom-right corner bloom
        paint.shader = RadialGradient(
            safeW.toFloat(), safeH.toFloat(), cornerRadiusPx,
            intArrayOf(secondaryCornerColor, Color.argb((Color.alpha(secondaryCornerColor) * 0.26f).toInt(), cr, cg, cb), Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Delicate top-right & bottom-left framing whispers
        paint.shader = RadialGradient(
            safeW.toFloat(), 0f, accentCornerRadiusPx,
            subtleTopRightColor, Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        paint.shader = RadialGradient(
            0f, safeH.toFloat(), accentCornerRadiusPx,
            subtleBottomLeftColor, Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Crisp subtle perimeter stroke
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeWidth
        paint.color = effectiveBorderColor
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        backgroundBitmapCache[key] = bitmap
        return bitmap
    }

    @Synchronized
    fun renderFullBleedArtworkBackground(
        context: Context,
        source: Bitmap?,
        widthPx: Int,
        heightPx: Int,
        cornerRadiusDp: Float,
        accentColor: Int
    ): Bitmap {
        val key = "full_art_bg_${source?.hashCode()}_${widthPx}_${heightPx}_${cornerRadiusDp}_${accentColor}"
        backgroundBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val density = getRenderDensity(context)
        val radiusPx = (cornerRadiusDp * density).coerceAtMost(minOf(widthPx, heightPx) * 0.45f)

        val output = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())

        if (source != null && !source.isRecycled) {
            val srcW = source.width.toFloat()
            val srcH = source.height.toFloat()
            val scale = maxOf(widthPx / srcW, heightPx / srcH)
            val dx = (widthPx - srcW * scale) / 2f
            val dy = (heightPx - srcH * scale) / 2f

            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(matrix)
            }
            paint.shader = shader
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        } else {
            val gradient = LinearGradient(
                0f, 0f, widthPx.toFloat(), heightPx.toFloat(),
                Color.parseColor("#2A2F42"), Color.parseColor("#141722"),
                Shader.TileMode.CLAMP
            )
            paint.shader = gradient
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        }

        // Smooth bottom dark gradient vignette for legible white typography and controls
        val vignetteShader = LinearGradient(
            0f, 0f, 0f, heightPx.toFloat(),
            intArrayOf(
                Color.argb(30, 8, 10, 16),
                Color.argb(95, 10, 12, 20),
                Color.argb(220, 8, 10, 18),
                Color.argb(248, 6, 8, 14)
            ),
            floatArrayOf(0f, 0.36f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.shader = vignetteShader
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Subtle outer border
        val strokeWidth = 1.2f * density
        val half = strokeWidth / 2f
        val borderRect = RectF(half, half, widthPx - half, heightPx - half)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeWidth
        paint.color = Color.argb(75, 255, 255, 255)
        canvas.drawRoundRect(borderRect, radiusPx, radiusPx, paint)

        backgroundBitmapCache[key] = output
        return output
    }

    @Synchronized
    fun renderRoundedArtwork(
        source: Bitmap?,
        widthPx: Int,
        heightPx: Int,
        cornerRadiusDp: Float,
        context: Context
    ): Bitmap {
        val key = "art_${source?.hashCode()}_${widthPx}_${heightPx}_${cornerRadiusDp}"
        artworkBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val density = getRenderDensity(context)
        val radiusPx = (cornerRadiusDp * density).coerceAtMost(minOf(widthPx, heightPx) * 0.45f)

        val output = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())

        if (source != null && !source.isRecycled) {
            val srcW = source.width.toFloat()
            val srcH = source.height.toFloat()
            val scale = maxOf(widthPx / srcW, heightPx / srcH)
            val dx = (widthPx - srcW * scale) / 2f
            val dy = (heightPx - srcH * scale) / 2f

            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(matrix)
            }
            paint.shader = shader
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        } else {
            val gradient = LinearGradient(
                0f, 0f, widthPx.toFloat(), heightPx.toFloat(),
                Color.parseColor("#2E2438"), Color.parseColor("#171A26"),
                Shader.TileMode.CLAMP
            )
            paint.shader = gradient
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

            paint.shader = null
            paint.color = Color.parseColor("#FF6D3F")
            paint.alpha = 200
            paint.textSize = minOf(widthPx, heightPx) * 0.36f
            paint.textAlign = Paint.Align.CENTER
            val yPos = (heightPx / 2f) - ((paint.descent() + paint.ascent()) / 2f)
            canvas.drawText("♪", widthPx / 2f, yPos, paint)
        }

        artworkBitmapCache[key] = output
        return output
    }

    @Synchronized
    fun renderLeftBleedArtwork(
        source: Bitmap?,
        widthPx: Int,
        heightPx: Int,
        leftCornerRadiusDp: Float,
        context: Context
    ): Bitmap {
        val key = "left_bleed_art_${source?.hashCode()}_${widthPx}_${heightPx}_${leftCornerRadiusDp}"
        artworkBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val density = getRenderDensity(context)
        val radiusPx = (leftCornerRadiusDp * density).coerceAtMost(minOf(widthPx, heightPx) * 0.45f)

        val output = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Rounded on top-left and bottom-left corners, flush on right edge
        val radii = floatArrayOf(
            radiusPx, radiusPx, // top-left
            0f, 0f,             // top-right
            0f, 0f,             // bottom-right
            radiusPx, radiusPx  // bottom-left
        )
        val path = Path().apply {
            addRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), radii, Path.Direction.CW)
        }

        if (source != null && !source.isRecycled) {
            val srcW = source.width.toFloat()
            val srcH = source.height.toFloat()
            val scale = maxOf(widthPx / srcW, heightPx / srcH)
            val dx = (widthPx - srcW * scale) / 2f
            val dy = (heightPx - srcH * scale) / 2f

            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(matrix)
            }
            paint.shader = shader
            canvas.drawPath(path, paint)
        } else {
            val gradient = LinearGradient(
                0f, 0f, widthPx.toFloat(), heightPx.toFloat(),
                Color.parseColor("#2E2438"), Color.parseColor("#171A26"),
                Shader.TileMode.CLAMP
            )
            paint.shader = gradient
            canvas.drawPath(path, paint)

            paint.shader = null
            paint.color = Color.parseColor("#FF6D3F")
            paint.alpha = 200
            paint.textSize = minOf(widthPx, heightPx) * 0.36f
            paint.textAlign = Paint.Align.CENTER
            val yPos = (heightPx / 2f) - ((paint.descent() + paint.ascent()) / 2f)
            canvas.drawText("♪", widthPx / 2f, yPos, paint)
        }

        artworkBitmapCache[key] = output
        return output
    }

    @Synchronized
    fun renderStraightProgressBar(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        progressRatio: Float,
        accentColor: Int,
        trackColor: Int = Color.argb(85, 255, 255, 255)
    ): Bitmap {
        val quantizedRatio = ((progressRatio.coerceIn(0f, 1f) * 200f).toInt()) / 200f
        val key = "prog_straight_${widthPx}_${heightPx}_${quantizedRatio}_${accentColor}_${trackColor}"
        progressBitmapCache[key]?.let { if (!it.isRecycled) return it }

        if (progressBitmapCache.size > 40) {
            progressBitmapCache.clear()
        }

        val density = getRenderDensity(context)
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val centerY = heightPx / 2f
        val barHeight = (3.0f * density).coerceAtMost(heightPx * 0.32f)
        val thumbRadius = (4.6f * density).coerceAtMost(heightPx * 0.42f)
        val startX = thumbRadius + 2f
        val endX = (widthPx - thumbRadius - 2f).coerceAtLeast(startX + 1f)
        val thumbX = startX + (endX - startX) * quantizedRatio

        // Inactive background track
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = barHeight
        paint.color = trackColor
        canvas.drawLine(startX, centerY, endX, centerY, paint)

        // Active accent progress fill
        paint.color = accentColor
        canvas.drawLine(startX, centerY, thumbX, centerY, paint)

        // Subtle outer glow on thumb
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(75, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        canvas.drawCircle(thumbX, centerY, thumbRadius * 1.32f, paint)

        // Solid circular thumb
        paint.color = accentColor
        canvas.drawCircle(thumbX, centerY, thumbRadius, paint)

        progressBitmapCache[key] = bmp
        return bmp
    }

    @Synchronized
    fun renderWaveformProgressBar(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        progressRatio: Float,
        accentColor: Int,
        trackColor: Int = Color.argb(85, 255, 255, 255)
    ): Bitmap {
        val quantizedRatio = ((progressRatio.coerceIn(0f, 1f) * 200f).toInt()) / 200f
        val key = "prog_wave_${widthPx}_${heightPx}_${quantizedRatio}_${accentColor}_${trackColor}"
        progressBitmapCache[key]?.let { if (!it.isRecycled) return it }

        if (progressBitmapCache.size > 40) {
            progressBitmapCache.clear()
        }

        val density = getRenderDensity(context)
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val centerY = heightPx / 2f
        val strokeW = (2.3f * density).coerceAtLeast(1.8f)
        val thumbRadius = (4.6f * density).coerceAtMost(heightPx * 0.38f)
        val startX = thumbRadius + 2f
        val endX = (widthPx - thumbRadius - 2f).coerceAtLeast(startX + 1f)
        val thumbX = startX + (endX - startX) * quantizedRatio

        val amplitude = (heightPx * 0.27f).coerceAtLeast(3.0f)
        val wavelength = (15f * density).coerceAtLeast(10f)
        val phaseShift = quantizedRatio * 14.0

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        // 1. Draw subtle unplayed waveform path from thumbX to endX so waveform is always visible even at 0:00
        if (thumbX < endX) {
            val inactiveWavePath = Path()
            var ix = thumbX
            val startPhase = (((ix - startX) / wavelength) * (2.0 * Math.PI)) - phaseShift
            inactiveWavePath.moveTo(ix, centerY + (sin(startPhase) * (amplitude * 0.68f)).toFloat())
            while (ix <= endX) {
                val phase = (((ix - startX) / wavelength) * (2.0 * Math.PI)) - phaseShift
                val y = centerY + (sin(phase) * (amplitude * 0.68f)).toFloat()
                inactiveWavePath.lineTo(ix, y)
                ix += 2f
            }
            paint.strokeWidth = strokeW * 0.85f
            paint.color = trackColor
            canvas.drawPath(inactiveWavePath, paint)
        }

        // 2. Draw active squiggly sine-wave path from startX to thumbX
        val wavePath = Path()
        var x = startX
        val zeroPhase = -phaseShift
        wavePath.moveTo(startX, centerY + (sin(zeroPhase) * amplitude).toFloat())
        while (x <= thumbX) {
            val phase = (((x - startX) / wavelength) * (2.0 * Math.PI)) - phaseShift
            val y = centerY + (sin(phase) * amplitude).toFloat()
            wavePath.lineTo(x, y)
            x += 2f
        }
        val thumbPhase = (((thumbX - startX) / wavelength) * (2.0 * Math.PI)) - phaseShift
        val thumbY = if (quantizedRatio > 0.005f) {
            centerY + (sin(thumbPhase) * amplitude).toFloat()
        } else {
            centerY
        }

        if (thumbX > startX + 1f) {
            // Outer neon glow on active wave
            paint.color = Color.argb(75, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            paint.strokeWidth = strokeW * 2.2f
            canvas.drawPath(wavePath, paint)

            // Crisp active wave stroke
            paint.color = accentColor
            paint.strokeWidth = strokeW
            canvas.drawPath(wavePath, paint)
        }

        // Glowing orb thumb at wave tip
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(95, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        canvas.drawCircle(thumbX, thumbY, thumbRadius * 1.40f, paint)

        paint.color = accentColor
        canvas.drawCircle(thumbX, thumbY, thumbRadius, paint)

        progressBitmapCache[key] = bmp
        return bmp
    }

    enum class FavoriteAnimFrame {
        NORMAL,
        BURST,
        BROKEN,
        BROKEN_SPLIT
    }

    @Synchronized
    fun renderFavoriteChipButton(
        sizePx: Int,
        isFavorite: Boolean,
        accentColor: Int,
        isLightSurface: Boolean = false,
        animFrame: FavoriteAnimFrame = FavoriteAnimFrame.NORMAL
    ): Bitmap {
        val key = "fav_chip_${sizePx}_${isFavorite}_${accentColor}_${isLightSurface}_${animFrame.name}"
        buttonBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val bitmap = Bitmap.createBitmap(sizePx.coerceAtLeast(1), sizePx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val center = sizePx / 2f
        val radius = center - 1f

        // Theme-aware circular pill backdrop
        paint.style = Paint.Style.FILL
        paint.color = if (isLightSurface) {
            Color.argb(26, 15, 23, 42)
        } else {
            Color.argb(140, 32, 36, 48)
        }
        canvas.drawCircle(center, center, radius, paint)

        val scaleMult = if (animFrame == FavoriteAnimFrame.BURST) 1.12f else 1.0f
        val heartScale = sizePx * 0.42f * scaleMult
        val x = center
        val y = center + (heartScale * 0.08f)
        val w = heartScale * 0.62f
        val h = heartScale * 0.52f

        val path = Path().apply {
            moveTo(x, y + h * 0.62f)
            cubicTo(x - w * 1.25f, y - h * 0.22f, x - w * 0.72f, y - h * 1.12f, x, y - h * 0.38f)
            cubicTo(x + w * 0.72f, y - h * 1.12f, x + w * 1.25f, y - h * 0.22f, x, y + h * 0.62f)
            close()
        }

        when (animFrame) {
            FavoriteAnimFrame.BROKEN, FavoriteAnimFrame.BROKEN_SPLIT -> {
                // Stage 1 (BROKEN): crisp crack & initial split; Stage 2 (BROKEN_SPLIT): wider split, downward fall & micro-shards
                val isSplitStage = animFrame == FavoriteAnimFrame.BROKEN_SPLIT
                val leftClip = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(x, 0f)
                    lineTo(x, y - h * 0.36f)
                    lineTo(x - w * 0.18f, y - h * 0.04f)
                    lineTo(x + w * 0.16f, y + h * 0.24f)
                    lineTo(x - w * 0.10f, y + h * 0.52f)
                    lineTo(x, sizePx.toFloat())
                    lineTo(0f, sizePx.toFloat())
                    close()
                }
                val rightClip = Path().apply {
                    moveTo(x, 0f)
                    lineTo(sizePx.toFloat(), 0f)
                    lineTo(sizePx.toFloat(), sizePx.toFloat())
                    lineTo(x, sizePx.toFloat())
                    lineTo(x - w * 0.10f, y + h * 0.52f)
                    lineTo(x + w * 0.16f, y + h * 0.24f)
                    lineTo(x - w * 0.18f, y - h * 0.04f)
                    lineTo(x, y - h * 0.36f)
                    close()
                }
                val splitDx = sizePx * (if (isSplitStage) 0.105f else 0.062f)
                val splitDy = sizePx * (if (isSplitStage) 0.075f else 0.025f)
                val tiltDeg = if (isSplitStage) 21f else 12f
                val alphaVal = if (isSplitStage) 180 else 245

                paint.style = Paint.Style.FILL
                paint.color = Color.argb(
                    alphaVal,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )

                canvas.save()
                canvas.translate(-splitDx, splitDy)
                canvas.rotate(-tiltDeg, x, y + h * 0.25f)
                canvas.clipPath(leftClip)
                canvas.drawPath(path, paint)
                canvas.restore()

                canvas.save()
                canvas.translate(splitDx, splitDy)
                canvas.rotate(tiltDeg, x, y + h * 0.25f)
                canvas.clipPath(rightClip)
                canvas.drawPath(path, paint)
                canvas.restore()

                // Tiny shattered fragment particles near the crack line so the break pops cleanly at small widget sizes
                val shardR = (sizePx * 0.032f).coerceAtLeast(1.1f)
                paint.color = Color.argb(
                    if (isSplitStage) 150 else 210,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
                val shardSpread = if (isSplitStage) sizePx * 0.14f else sizePx * 0.07f
                canvas.drawCircle(x - shardSpread * 0.45f, y - h * 0.55f - shardSpread * 0.3f, shardR, paint)
                canvas.drawCircle(x + shardSpread * 0.50f, y - h * 0.45f - shardSpread * 0.2f, shardR * 0.85f, paint)
                if (isSplitStage) {
                    canvas.drawCircle(x, y + h * 0.72f + shardSpread * 0.25f, shardR * 0.9f, paint)
                }
            }
            FavoriteAnimFrame.BURST -> {
                // 6 minimal radial pastel burst dots around the popping heart
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(210, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
                val orbitR = radius * 0.76f
                val dotR = (sizePx * 0.042f).coerceAtLeast(1.4f)
                for (i in 0 until 6) {
                    val rad = Math.toRadians(i * 60.0 - 90.0)
                    val dx = center + (kotlin.math.cos(rad) * orbitR).toFloat()
                    val dy = center + (kotlin.math.sin(rad) * orbitR).toFloat()
                    canvas.drawCircle(dx, dy, dotR, paint)
                }
                paint.color = accentColor
                canvas.drawPath(path, paint)
            }
            FavoriteAnimFrame.NORMAL -> {
                if (isFavorite) {
                    paint.style = Paint.Style.FILL
                    paint.color = accentColor
                    canvas.drawPath(path, paint)
                } else {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = (sizePx * 0.068f).coerceAtLeast(1.8f)
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.color = if (isLightSurface) Color.parseColor("#334155") else Color.WHITE
                    canvas.drawPath(path, paint)
                }
            }
        }

        buttonBitmapCache[key] = bitmap
        return bitmap
    }

    @Synchronized
    fun renderCircularButton(
        context: Context,
        sizePx: Int,
        buttonColor: Int,
        iconType: ButtonIconType,
        isPlaying: Boolean = false,
        isFavorite: Boolean = false,
        iconColor: Int = Color.WHITE
    ): Bitmap {
        val key = "btn_${sizePx}_${buttonColor}_${iconType}_${isPlaying}_${isFavorite}_${iconColor}"
        buttonBitmapCache[key]?.let { if (!it.isRecycled) return it }

        val bitmap = Bitmap.createBitmap(sizePx.coerceAtLeast(1), sizePx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val center = sizePx / 2f

        when (iconType) {
            ButtonIconType.PLAY_PAUSE -> {
                // Soft outer glow halo around the circular Play/Pause button
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(65, Color.red(buttonColor), Color.green(buttonColor), Color.blue(buttonColor))
                canvas.drawCircle(center, center, center - 1f, paint)

                // Solid accent circle
                val innerRadius = center * 0.84f
                paint.color = buttonColor
                canvas.drawCircle(center, center, innerRadius, paint)

                // Crisp white Play/Pause glyph inside
                paint.color = Color.WHITE
                if (isPlaying) {
                    val barWidth = sizePx * 0.088f
                    val barHeight = sizePx * 0.32f
                    val gap = sizePx * 0.065f
                    val corner = barWidth / 2f

                    val leftBar = RectF(
                        center - gap - barWidth,
                        center - (barHeight / 2f),
                        center - gap,
                        center + (barHeight / 2f)
                    )
                    val rightBar = RectF(
                        center + gap,
                        center - (barHeight / 2f),
                        center + gap + barWidth,
                        center + (barHeight / 2f)
                    )
                    canvas.drawRoundRect(leftBar, corner, corner, paint)
                    canvas.drawRoundRect(rightBar, corner, corner, paint)
                } else {
                    val triSize = sizePx * 0.30f
                    val offsetX = sizePx * 0.03f
                    val path = Path().apply {
                        moveTo(center - (triSize * 0.42f) + offsetX, center - (triSize * 0.55f))
                        lineTo(center + (triSize * 0.58f) + offsetX, center)
                        lineTo(center - (triSize * 0.42f) + offsetX, center + (triSize * 0.55f))
                        close()
                    }
                    paint.pathEffect = CornerPathEffect(sizePx * 0.04f)
                    canvas.drawPath(path, paint)
                    paint.pathEffect = null
                }
            }
            ButtonIconType.NEXT -> {
                // Crisp balanced skip-next icon (▶|) with rounded joins
                paint.color = iconColor
                paint.style = Paint.Style.FILL
                paint.pathEffect = CornerPathEffect(sizePx * 0.035f)

                val halfH = sizePx * 0.21f
                val triLeft = center - sizePx * 0.17f
                val triRight = center + sizePx * 0.08f
                val path = Path().apply {
                    moveTo(triLeft, center - halfH)
                    lineTo(triRight, center)
                    lineTo(triLeft, center + halfH)
                    close()
                }
                canvas.drawPath(path, paint)
                paint.pathEffect = null

                val barW = (sizePx * 0.07f).coerceAtLeast(2.2f)
                val barLeft = center + sizePx * 0.11f
                val barRect = RectF(barLeft, center - halfH, barLeft + barW, center + halfH)
                canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, paint)
            }
            ButtonIconType.PREV -> {
                // Crisp balanced skip-previous icon (|◀) with rounded joins
                paint.color = iconColor
                paint.style = Paint.Style.FILL

                val halfH = sizePx * 0.21f
                val barW = (sizePx * 0.07f).coerceAtLeast(2.2f)
                val barRight = center - sizePx * 0.11f
                val barRect = RectF(barRight - barW, center - halfH, barRight, center + halfH)
                canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, paint)

                paint.pathEffect = CornerPathEffect(sizePx * 0.035f)
                val triLeft = center - sizePx * 0.08f
                val triRight = center + sizePx * 0.17f
                val path = Path().apply {
                    moveTo(triRight, center - halfH)
                    lineTo(triLeft, center)
                    lineTo(triRight, center + halfH)
                    close()
                }
                canvas.drawPath(path, paint)
                paint.pathEffect = null
            }
            ButtonIconType.FAVORITE -> {
                return renderFavoriteChipButton(sizePx, isFavorite, buttonColor)
            }
        }

        buttonBitmapCache[key] = bitmap
        return bitmap
    }
}
