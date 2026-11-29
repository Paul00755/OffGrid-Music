package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import com.example.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object ArtworkColorExtractor {
    private const val PREFS_NAME = "artwork_palette_cache_v7"
    private val colorCache = object : android.util.LruCache<String, Color>(500) {}
    private val dualGradientCache = object : android.util.LruCache<String, Pair<Color, Color>>(250) {}
    private val bottomStageColorCache = object : android.util.LruCache<String, Color>(250) {}
    private val failedCache = object : android.util.LruCache<String, Boolean>(250) {}
    private val diskColorMemoryMirror = ConcurrentHashMap<String, Int>()
    @Volatile
    private var isDiskMirrorLoaded = false

    @Synchronized
    fun clearCache() {
        colorCache.evictAll()
        dualGradientCache.evictAll()
        bottomStageColorCache.evictAll()
        failedCache.evictAll()
        diskColorMemoryMirror.clear()
    }

    private fun ensureDiskMirrorLoaded(context: Context) {
        if (isDiskMirrorLoaded) return
        synchronized(this) {
            if (isDiskMirrorLoaded) return
            isDiskMirrorLoaded = true
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                for ((k, v) in prefs.all) {
                    if (v is Int) {
                        diskColorMemoryMirror[k] = v
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun getCachedColor(context: Context, key: String): Color? {
        synchronized(this) {
            colorCache.get(key)?.let { return it }
        }
        ensureDiskMirrorLoaded(context)
        val argb = diskColorMemoryMirror[key] ?: return null
        val color = Color(argb)
        synchronized(this) {
            colorCache.put(key, color)
        }
        return color
    }

    private fun saveCachedColor(context: Context, key: String, color: Color) {
        val argb = color.toArgb()
        synchronized(this) {
            colorCache.put(key, color)
        }
        if (diskColorMemoryMirror.put(key, argb) != argb) {
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(key, argb)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    suspend fun extractPrimaryColorForSong(context: Context, song: Song?): Color? {
        if (song == null) return null
        val thumbImgBmp = com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedMemUri = com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
        val cachedDisk = com.example.ui.components.ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
        val resolvedArtKey = manualCover ?: cachedMemUri ?: cachedDisk ?: song.artworkUri ?: ""
        val cacheKey = "song_v7_${song.trackIdentityKey}_${thumbImgBmp != null}_$resolvedArtKey"
        getCachedColor(context, cacheKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            try {
                // 1. Try pre-decoded in-memory thumbnail bitmap from ArtworkResolutionCache (exact match with AlbumArtView)
                if (thumbImgBmp != null) {
                    val androidBmp: Bitmap? = try {
                        thumbImgBmp.asAndroidBitmap()
                    } catch (_: Throwable) {
                        null
                    }
                    if (androidBmp != null && !androidBmp.isRecycled) {
                        val color = findProminentColor(androidBmp)
                        if (color != null) {
                            saveCachedColor(context, cacheKey, color)
                            return@withContext color
                        }
                    }
                }

                // 2. Try fast in-memory bitmap from ArtworkManager
                val cachedBmp = ArtworkManager.getCachedNotificationBitmap(song.id, song.path)
                if (cachedBmp != null && !cachedBmp.isRecycled) {
                    val color = findProminentColor(cachedBmp)
                    if (color != null) {
                        saveCachedColor(context, cacheKey, color)
                        return@withContext color
                    }
                }

                // 3. Try per-song manual cover and cached disk cover BEFORE shared MediaStore albumart URI
                val candidateUris = listOfNotNull(manualCover, cachedMemUri, cachedDisk, song.artworkUri).distinct()
                for (uriCandidate in candidateUris) {
                    if (uriCandidate.isNotBlank()) {
                        val uriColor = extractPrimaryColor(context, uriCandidate)
                        if (uriColor != null) {
                            saveCachedColor(context, cacheKey, uriColor)
                            return@withContext uriColor
                        }
                    }
                }

                // 4. Fallback to extracting bytes via ArtworkManager
                val rawBytes = ArtworkManager.getNotificationArtworkBytes(
                    context,
                    song.id,
                    song.path,
                    song.albumId,
                    song.artworkUri
                )
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                    if (bmp != null) {
                        val color = findProminentColor(bmp)
                        bmp.recycle()
                        if (color != null) {
                            saveCachedColor(context, cacheKey, color)
                            return@withContext color
                        }
                    }
                }
                null
            } catch (e: Exception) {
                null
            }
        }
    }

    fun getCachedDualGradientForSongSync(context: Context, song: Song?): Pair<Color, Color>? {
        if (song == null) return null
        val thumbImgBmp = com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedMemUri = com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
        val resolvedArtKey = manualCover ?: cachedMemUri ?: song.artworkUri ?: ""
        val cacheKey = "dual_v7_${song.trackIdentityKey}_${thumbImgBmp != null}_$resolvedArtKey"
        synchronized(this) {
            dualGradientCache.get(cacheKey)?.let { return it }
        }
        ensureDiskMirrorLoaded(context)
        val topArgb = diskColorMemoryMirror["${cacheKey}_top"]
        val botArgb = diskColorMemoryMirror["${cacheKey}_bot"]
        if (topArgb != null && botArgb != null) {
            val pair = Color(topArgb) to Color(botArgb)
            synchronized(this) {
                dualGradientCache.put(cacheKey, pair)
            }
            return pair
        }
        return null
    }

    private fun saveCachedDualGradient(context: Context, cacheKey: String, pair: Pair<Color, Color>) {
        val topArgb = pair.first.toArgb()
        val botArgb = pair.second.toArgb()
        synchronized(this) {
            dualGradientCache.put(cacheKey, pair)
        }
        val prevTop = diskColorMemoryMirror.put("${cacheKey}_top", topArgb)
        val prevBot = diskColorMemoryMirror.put("${cacheKey}_bot", botArgb)
        if (prevTop != topArgb || prevBot != botArgb) {
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt("${cacheKey}_top", topArgb)
                    .putInt("${cacheKey}_bot", botArgb)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Extracts a lush top-to-bottom dual-tone ambient gradient pair from a song's album artwork.
     * Samples the upper region for the top gradient color and lower region / complementary accent
     * for the bottom color, guaranteeing visible richness even on dark or monochrome covers.
     */
    suspend fun extractDualGradientColorsForSong(context: Context, song: Song?): Pair<Color, Color>? {
        if (song == null) return null
        val thumbImgBmp = com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedMemUri = com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
        val cachedDisk = com.example.ui.components.ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
        val resolvedArtKey = manualCover ?: cachedMemUri ?: cachedDisk ?: song.artworkUri ?: ""
        val cacheKey = "dual_v7_${song.trackIdentityKey}_${thumbImgBmp != null}_$resolvedArtKey"
        synchronized(this) {
            dualGradientCache.get(cacheKey)?.let { return it }
        }
        ensureDiskMirrorLoaded(context)
        val diskTop = diskColorMemoryMirror["${cacheKey}_top"]
        val diskBot = diskColorMemoryMirror["${cacheKey}_bot"]
        if (diskTop != null && diskBot != null) {
            val pair = Color(diskTop) to Color(diskBot)
            synchronized(this) { dualGradientCache.put(cacheKey, pair) }
            return pair
        }

        return withContext(Dispatchers.IO) {
            try {
                if (thumbImgBmp != null) {
                    val androidBmp: Bitmap? = try { thumbImgBmp.asAndroidBitmap() } catch (_: Throwable) { null }
                    if (androidBmp != null && !androidBmp.isRecycled) {
                        val pair = findDualGradientColors(androidBmp)
                        if (pair != null) {
                            saveCachedDualGradient(context, cacheKey, pair)
                            return@withContext pair
                        }
                    }
                }
                val cachedBmp = ArtworkManager.getCachedNotificationBitmap(song.id, song.path)
                if (cachedBmp != null && !cachedBmp.isRecycled) {
                    val pair = findDualGradientColors(cachedBmp)
                    if (pair != null) {
                        saveCachedDualGradient(context, cacheKey, pair)
                        return@withContext pair
                    }
                }
                val candidateUris = listOfNotNull(manualCover, cachedMemUri, cachedDisk, song.artworkUri).distinct()
                for (uriCandidate in candidateUris) {
                    if (uriCandidate.isNotBlank()) {
                        val bmp = loadThumbnailBitmap(context, uriCandidate)
                        if (bmp != null) {
                            val pair = findDualGradientColors(bmp)
                            bmp.recycle()
                            if (pair != null) {
                                saveCachedDualGradient(context, cacheKey, pair)
                                return@withContext pair
                            }
                        }
                    }
                }
                val rawBytes = ArtworkManager.getNotificationArtworkBytes(
                    context,
                    song.id,
                    song.path,
                    song.albumId,
                    song.artworkUri
                )
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                    if (bmp != null) {
                        val pair = findDualGradientColors(bmp)
                        bmp.recycle()
                        if (pair != null) {
                            saveCachedDualGradient(context, cacheKey, pair)
                            return@withContext pair
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Synchronous 0ms cache lookup for the full-bleed bottom-edge atmospheric stage color.
     */
    fun getCachedBottomStageColorSync(context: Context, song: Song?): Color? {
        if (song == null) return null
        val thumbImgBmp = com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedMemUri = com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
        val resolvedArtKey = manualCover ?: cachedMemUri ?: song.artworkUri ?: ""
        val cacheKey = "bstage_v3_${song.trackIdentityKey}_${thumbImgBmp != null}_$resolvedArtKey"
        synchronized(this) {
            bottomStageColorCache.get(cacheKey)?.let { return it }
        }
        ensureDiskMirrorLoaded(context)
        diskColorMemoryMirror[cacheKey]?.let { argb ->
            val color = Color(argb)
            synchronized(this) { bottomStageColorCache.put(cacheKey, color) }
            return color
        }
        return null
    }

    private fun saveCachedBottomStageColor(context: Context, cacheKey: String, color: Color) {
        val argb = color.toArgb()
        synchronized(this) {
            bottomStageColorCache.put(cacheKey, color)
        }
        val prev = diskColorMemoryMirror.put(cacheKey, argb)
        if (prev != argb) {
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(cacheKey, argb)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Extracts the authentic atmospheric stage color from the lower third of a song's album cover
     * so full-bleed artwork dissolves seamlessly into the lower controls canvas without muddy
     * hue shifts or harsh cutoffs.
     */
    suspend fun extractBottomStageColorForSong(context: Context, song: Song?): Color? {
        if (song == null) return null
        val thumbImgBmp = com.example.ui.components.ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        val manualCover = com.example.ui.components.ArtworkResolutionCache.getManualCoverUri(context, song.id, song.path)
        val cachedMemUri = com.example.ui.components.ArtworkResolutionCache.getMemory(song.id, song.path)
        val cachedDisk = com.example.ui.components.ArtworkResolutionCache.getOrCheckDisk(context, song.id, song.path)
        val resolvedArtKey = manualCover ?: cachedMemUri ?: cachedDisk ?: song.artworkUri ?: ""
        val cacheKey = "bstage_v3_${song.trackIdentityKey}_${thumbImgBmp != null}_$resolvedArtKey"
        synchronized(this) {
            bottomStageColorCache.get(cacheKey)?.let { return it }
        }
        ensureDiskMirrorLoaded(context)
        diskColorMemoryMirror[cacheKey]?.let { argb ->
            val color = Color(argb)
            synchronized(this) { bottomStageColorCache.put(cacheKey, color) }
            return color
        }

        return withContext(Dispatchers.IO) {
            try {
                if (thumbImgBmp != null) {
                    val androidBmp: Bitmap? = try { thumbImgBmp.asAndroidBitmap() } catch (_: Throwable) { null }
                    if (androidBmp != null && !androidBmp.isRecycled) {
                        val color = findBottomStageColor(androidBmp)
                        if (color != null) {
                            saveCachedBottomStageColor(context, cacheKey, color)
                            return@withContext color
                        }
                    }
                }
                val cachedBmp = ArtworkManager.getCachedNotificationBitmap(song.id, song.path)
                if (cachedBmp != null && !cachedBmp.isRecycled) {
                    val color = findBottomStageColor(cachedBmp)
                    if (color != null) {
                        saveCachedBottomStageColor(context, cacheKey, color)
                        return@withContext color
                    }
                }
                val candidateUris = listOfNotNull(manualCover, cachedMemUri, cachedDisk, song.artworkUri).distinct()
                for (uriCandidate in candidateUris) {
                    if (uriCandidate.isNotBlank()) {
                        val bmp = loadThumbnailBitmap(context, uriCandidate)
                        if (bmp != null) {
                            val color = findBottomStageColor(bmp)
                            bmp.recycle()
                            if (color != null) {
                                saveCachedBottomStageColor(context, cacheKey, color)
                                return@withContext color
                            }
                        }
                    }
                }
                val rawBytes = ArtworkManager.getNotificationArtworkBytes(
                    context,
                    song.id,
                    song.path,
                    song.albumId,
                    song.artworkUri
                )
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                    if (bmp != null) {
                        val color = findBottomStageColor(bmp)
                        bmp.recycle()
                        if (color != null) {
                            saveCachedBottomStageColor(context, cacheKey, color)
                            return@withContext color
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun extractPrimaryColor(context: Context, artworkUriStr: String?): Color? {
        if (artworkUriStr.isNullOrBlank()) return null
        val uriCacheKey = "uri_v7_$artworkUriStr"
        synchronized(this) {
            if (failedCache.get(uriCacheKey) == true) return null
        }
        getCachedColor(context, uriCacheKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            try {
                val bitmap = loadThumbnailBitmap(context, artworkUriStr)
                if (bitmap == null) {
                    synchronized(this@ArtworkColorExtractor) {
                        failedCache.put(uriCacheKey, true)
                    }
                    return@withContext null
                }
                val extractedColor = findProminentColor(bitmap)
                bitmap.recycle()
                if (extractedColor != null) {
                    saveCachedColor(context, uriCacheKey, extractedColor)
                } else {
                    synchronized(this@ArtworkColorExtractor) {
                        failedCache.put(uriCacheKey, true)
                    }
                }
                extractedColor
            } catch (e: Exception) {
                synchronized(this@ArtworkColorExtractor) {
                    failedCache.put(uriCacheKey, true)
                }
                null
            }
        }
    }

    private fun loadThumbnailBitmap(context: Context, uriStr: String): Bitmap? {
        return try {
            val uri = Uri.parse(uriStr)
            val options = BitmapFactory.Options().apply {
                inSampleSize = 4
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (uriStr.startsWith("content://")) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    try {
                        val thumb = context.contentResolver.loadThumbnail(uri, android.util.Size(128, 128), null)
                        if (thumb != null) return thumb
                    } catch (_: Throwable) {}
                }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, options)
                }
            } else if (uriStr.startsWith("file://")) {
                val path = uri.path
                if (!path.isNullOrBlank()) {
                    val file = File(path)
                    if (file.exists()) {
                        BitmapFactory.decodeFile(file.absolutePath, options)
                    } else null
                } else {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, options)
                    }
                }
            } else {
                val file = File(uriStr)
                if (file.exists()) {
                    BitmapFactory.decodeFile(file.absolutePath, options)
                } else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Perceptually accurate prominent color extractor:
     * - Downsamples source bitmaps larger than 64x64 to a 48x48 grid.
     * - Uses 24 Hue Buckets (15 degrees each) with circular neighbor smoothing across the 0°/360° wrap-around
     *   so Pink / Rose / Magenta hues (330°..360° and 0°..20°) are never split in half.
     * - Excludes near-black shadow pixels (which have artificially inflated HSV saturation) from outvoting
     *   pale/pastel background & subject colors (like pale pink, lavender, mint, or peach).
     */
    internal fun findProminentColor(bitmap: Bitmap): Color? {
        val rawWidth = bitmap.width
        val rawHeight = bitmap.height
        if (rawWidth <= 0 || rawHeight <= 0 || bitmap.isRecycled) return null

        val sampleBmp = if (rawWidth > 64 || rawHeight > 64) {
            try {
                Bitmap.createScaledBitmap(bitmap, 48, 48, true)
            } catch (_: Throwable) {
                bitmap
            }
        } else {
            bitmap
        }

        val width = sampleBmp.width
        val height = sampleBmp.height
        val pixels = IntArray(width * height)
        try {
            sampleBmp.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            if (sampleBmp !== bitmap && !sampleBmp.isRecycled) {
                sampleBmp.recycle()
            }
        }

        if (isMonochromeArtwork(pixels, width, height)) {
            return NEUTRAL_MONOCHROME_PRIMARY
        }

        return findProminentColorInSlice(pixels, width, height, 0, height)
    }

    private val NEUTRAL_MONOCHROME_PRIMARY = Color(0xFFCCCCCC)
    private val NEUTRAL_MONOCHROME_BOTTOM_STAGE = Color(0xFF222222)
    private val NEUTRAL_MONOCHROME_DUAL_TOP = Color(0xFF525252)
    private val NEUTRAL_MONOCHROME_DUAL_BOTTOM = Color(0xFF1F1F1F)

    /**
     * Detects genuinely black-and-white / grayscale artworks while ignoring small colored
     * corner watermarks or bottom site banners (e.g., bottom 16% strip & 4% outer border).
     */
    internal fun isMonochromeArtwork(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return false
        val xStart = (width * 0.04f).toInt().coerceIn(0, width - 1)
        val xEnd = (width * 0.96f).toInt().coerceIn(xStart + 1, width)
        val yStart = (height * 0.04f).toInt().coerceIn(0, height - 1)
        val yEnd = (height * 0.84f).toInt().coerceIn(yStart + 1, height)

        var totalOpaque = 0
        var chromaticPixels = 0
        var nonBlackPixels = 0
        val satHistogram = IntArray(101)

        for (y in yStart until yEnd) {
            val rowOffset = y * width
            for (x in xStart until xEnd) {
                val colorInt = pixels[rowOffset + x]
                if (((colorInt ushr 24) and 0xFF) < 128) continue
                totalOpaque++

                val r = (colorInt ushr 16) and 0xFF
                val g = (colorInt ushr 8) and 0xFF
                val b = colorInt and 0xFF

                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val delta = maxC - minC

                if (maxC >= 20) {
                    val sat = delta.toFloat() / maxC.toFloat()
                    val bin = (sat * 100f).toInt().coerceIn(0, 100)
                    satHistogram[bin]++
                    nonBlackPixels++
                    if (delta >= 22 && sat >= 0.16f && maxC <= 248) {
                        chromaticPixels++
                    }
                }
            }
        }

        if (totalOpaque == 0) return false
        val chromaticRatio = chromaticPixels.toFloat() / totalOpaque.toFloat()
        if (chromaticRatio < 0.045f) return true

        if (nonBlackPixels > 0) {
            val targetRank = (nonBlackPixels * 0.92f).toInt().coerceAtLeast(1)
            var cumulative = 0
            var p92Bin = 0
            for (bin in 0..100) {
                cumulative += satHistogram[bin]
                if (cumulative >= targetRank) {
                    p92Bin = bin
                    break
                }
            }
            if (p92Bin < 13) return true
        }
        return false
    }

    private fun isBrownOrMuddyHue(hue: Float, saturation: Float, value: Float): Boolean {
        return (hue in 10f..48f && value < 0.86f && saturation < 0.90f) ||
            (hue in 4f..10f && value < 0.56f && saturation < 0.76f) ||
            (hue in 48f..62f && value < 0.62f && saturation < 0.74f)
    }

    private fun isBrownBucket(bucketIdx: Int, avgR: Int, avgG: Int, avgB: Int): Boolean {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(android.graphics.Color.rgb(avgR, avgG, avgB), hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val value = hsv[2]
        // Buckets 1..3 cover 15°..60° (orange-brown, tan, ochre, skin tones)
        return isBrownOrMuddyHue(hue, sat, value) || (bucketIdx in 1..2 && value < 0.78f && sat < 0.85f)
    }

    private fun findProminentColorInSlice(
        pixels: IntArray,
        width: Int,
        totalHeight: Int,
        startRow: Int,
        endRow: Int,
        excludeHueCenter: Float? = null
    ): Color? {
        val numBuckets = 24 // 15 degrees per bucket
        val bucketCount = IntArray(numBuckets)
        val bucketWeight = FloatArray(numBuckets)
        val bucketRawWeight = FloatArray(numBuckets)
        val bucketSumR = DoubleArray(numBuckets)
        val bucketSumG = DoubleArray(numBuckets)
        val bucketSumB = DoubleArray(numBuckets)
        val bucketNonBrownCount = IntArray(numBuckets)

        var fallbackR = 0L
        var fallbackG = 0L
        var fallbackB = 0L
        var fallbackCount = 0
        var totalChromaticPixels = 0

        val bottomWatermarkCutoffY = (totalHeight * 0.84f).toInt()
        val safeStart = startRow.coerceIn(0, totalHeight)
        val safeEnd = endRow.coerceIn(safeStart, totalHeight)

        for (y in safeStart until safeEnd) {
            val rowOffset = y * width
            val spatialWeight = if (y < bottomWatermarkCutoffY) 1.25f else 0.60f
            for (x in 0 until width) {
                val colorInt = pixels[rowOffset + x]
                val alpha = (colorInt ushr 24) and 0xFF
                if (alpha < 128) continue

                val r = (colorInt ushr 16) and 0xFF
                val g = (colorInt ushr 8) and 0xFF
                val b = colorInt and 0xFF

                fallbackR += r
                fallbackG += g
                fallbackB += b
                fallbackCount++

                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val delta = maxC - minC

                val value = maxC / 255f
                val saturation = if (maxC == 0) 0f else delta.toFloat() / maxC.toFloat()

                if (value < 0.16f) continue
                // Keep bright pastel blues, pinks, cyans, greens, and lavenders even when gently saturated
                val minSatThreshold = when {
                    value >= 0.58f -> 0.055f
                    value >= 0.36f -> 0.09f
                    else -> 0.15f
                }
                if (saturation < minSatThreshold) continue
                if (value > 0.985f && saturation < 0.055f) continue

                var hue = when {
                    delta == 0 -> 0f
                    maxC == r -> 60f * (((g - b).toFloat() / delta.toFloat()) % 6f)
                    maxC == g -> 60f * (((b - r).toFloat() / delta.toFloat()) + 2f)
                    else -> 60f * (((r - g).toFloat() / delta.toFloat()) + 4f)
                }
                if (hue < 0f) hue += 360f

                if (excludeHueCenter != null) {
                    val d = kotlin.math.abs(hue - excludeHueCenter)
                    val angularDist = minOf(d, 360f - d)
                    if (angularDist < 36f) continue
                }

                totalChromaticPixels++

                val isMuddyBrown = isBrownOrMuddyHue(hue, saturation, value)
                // Do not crush lush mid-dark emerald greens, teals, blues, and purples (value 0.22..0.48)
                val isRichNonBrownJewel = !isMuddyBrown && (hue in 75f..355f) && saturation >= 0.22f
                val brightnessWeight = when {
                    value in 0.42f..0.95f -> 1.60f
                    isRichNonBrownJewel && value in 0.20f..0.42f -> 1.32f
                    value > 0.95f -> 1.20f
                    else -> 0.65f
                }
                val satWeight = 0.72f + saturation.coerceAtMost(0.85f) * 0.42f

                // Strongly de-prioritize muddy brown / skin-tone / ochre regions so vivid scene hues
                // (greens, teals, blues, violets, pinks, reds) lead the palette. Covers that are genuinely
                // brown/sepia overall still win cleanly when no meaningful non-brown hue exists.
                val hueBalanceWeight = when {
                    isMuddyBrown -> 0.26f
                    isRichNonBrownJewel -> 1.24f
                    else -> 1.0f
                }

                val rawW = satWeight * brightnessWeight * spatialWeight
                val weight = rawW * hueBalanceWeight

                val bucketIdx = ((hue / 15f).toInt()) % numBuckets
                bucketCount[bucketIdx]++
                if (!isMuddyBrown) {
                    bucketNonBrownCount[bucketIdx]++
                }
                bucketWeight[bucketIdx] += weight
                bucketRawWeight[bucketIdx] += rawW
                bucketSumR[bucketIdx] += r * weight.toDouble()
                bucketSumG[bucketIdx] += g * weight.toDouble()
                bucketSumB[bucketIdx] += b * weight.toDouble()
            }
        }

        // Helper to compute bucket RGB average for classification
        fun bucketAvgRgb(idx: Int): Triple<Int, Int, Int> {
            val prevIdx = (idx - 1 + numBuckets) % numBuckets
            val nextIdx = (idx + 1) % numBuckets
            val totalW = bucketWeight[idx].toDouble() +
                (bucketWeight[prevIdx].toDouble() * 0.42) +
                (bucketWeight[nextIdx].toDouble() * 0.42)
            if (totalW <= 0.0) return Triple(128, 128, 128)
            val sumR = bucketSumR[idx] + (bucketSumR[prevIdx] * 0.42) + (bucketSumR[nextIdx] * 0.42)
            val sumG = bucketSumG[idx] + (bucketSumG[prevIdx] * 0.42) + (bucketSumG[nextIdx] * 0.42)
            val sumB = bucketSumB[idx] + (bucketSumB[prevIdx] * 0.42) + (bucketSumB[nextIdx] * 0.42)
            return Triple(
                (sumR / totalW).toInt().coerceIn(0, 255),
                (sumG / totalW).toInt().coerceIn(0, 255),
                (sumB / totalW).toInt().coerceIn(0, 255)
            )
        }

        // Circular neighbor smoothing across 0°/360° while separating non-brown champions from brown candidates
        var bestOverallIdx = -1
        var bestOverallSmoothed = -1f
        var bestNonBrownIdx = -1
        var bestNonBrownSmoothed = -1f
        var bestNonBrownClusterPixels = 0

        for (idx in 0 until numBuckets) {
            if (bucketCount[idx] == 0) continue
            val prevIdx = (idx - 1 + numBuckets) % numBuckets
            val nextIdx = (idx + 1) % numBuckets
            val smoothed = bucketWeight[idx] + (bucketWeight[prevIdx] * 0.48f) + (bucketWeight[nextIdx] * 0.48f)
            if (smoothed > bestOverallSmoothed) {
                bestOverallSmoothed = smoothed
                bestOverallIdx = idx
            }

            val (candR, candG, candB) = bucketAvgRgb(idx)
            val clusterNonBrownCount = bucketNonBrownCount[idx] + bucketNonBrownCount[prevIdx] + bucketNonBrownCount[nextIdx]
            if (!isBrownBucket(idx, candR, candG, candB) && bucketNonBrownCount[idx] > 0) {
                if (smoothed > bestNonBrownSmoothed) {
                    bestNonBrownSmoothed = smoothed
                    bestNonBrownIdx = idx
                    bestNonBrownClusterPixels = clusterNonBrownCount
                }
            }
        }

        // Two-tier brown guard: if the highest-scoring bucket is still brown/skin-tone, prefer a vivid
        // non-brown hue whenever that non-brown color has genuine visual presence in the artwork.
        // Only when the artwork is genuinely brown/sepia overall does brown win.
        val winningIdx = if (bestOverallIdx >= 0 && bestNonBrownIdx >= 0 && bestOverallIdx != bestNonBrownIdx) {
            val (winR, winG, winB) = bucketAvgRgb(bestOverallIdx)
            val overallIsBrown = isBrownBucket(bestOverallIdx, winR, winG, winB)
            val nonBrownShare = if (totalChromaticPixels > 0) {
                bestNonBrownClusterPixels.toFloat() / totalChromaticPixels.toFloat()
            } else 0f
            val hasMeaningfulNonBrownPresence =
                bestNonBrownClusterPixels >= 10 &&
                    (nonBrownShare >= 0.085f || bestNonBrownSmoothed >= bestOverallSmoothed * 0.22f)
            if (overallIsBrown && hasMeaningfulNonBrownPresence) {
                bestNonBrownIdx
            } else {
                bestOverallIdx
            }
        } else {
            bestOverallIdx
        }

        val avgR: Int
        val avgG: Int
        val avgB: Int

        if (winningIdx >= 0 && bucketWeight[winningIdx] > 0f) {
            val (rVal, gVal, bVal) = bucketAvgRgb(winningIdx)
            avgR = rVal
            avgG = gVal
            avgB = bVal
        } else if (fallbackCount > 0) {
            avgR = (fallbackR / fallbackCount).toInt().coerceIn(0, 255)
            avgG = (fallbackG / fallbackCount).toInt().coerceIn(0, 255)
            avgB = (fallbackB / fallbackCount).toInt().coerceIn(0, 255)
        } else {
            return null
        }

        val hsv = FloatArray(3)
        val rawColorInt = android.graphics.Color.rgb(avgR, avgG, avgB)
        android.graphics.Color.colorToHSV(rawColorInt, hsv)

        // Preserve the extracted hue while shaping into a clean, luminous pastel palette
        hsv[1] = hsv[1].coerceIn(0.30f, 0.52f)
        hsv[2] = hsv[2].coerceIn(0.90f, 0.97f)

        val adjustedColorInt = android.graphics.Color.HSVToColor(hsv)
        return Color(adjustedColorInt)
    }

    internal fun findDualGradientColors(bitmap: Bitmap): Pair<Color, Color>? {
        val rawWidth = bitmap.width
        val rawHeight = bitmap.height
        if (rawWidth <= 1 || rawHeight <= 1 || bitmap.isRecycled) return null

        val scaled = if (rawWidth > 64 || rawHeight > 64) {
            try { Bitmap.createScaledBitmap(bitmap, 48, 48, true) } catch (_: Throwable) { bitmap }
        } else bitmap

        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)

            // Monochrome / B&W artworks get a sleek neutral silver-to-charcoal studio gradient
            if (isMonochromeArtwork(pixels, w, h)) {
                return NEUTRAL_MONOCHROME_DUAL_TOP to NEUTRAL_MONOCHROME_DUAL_BOTTOM
            }

            // Exclude bottom 12% watermark strip so site banners never pollute the gradient
            val sampleEndY = (h * 0.88f).toInt().coerceIn(1, h)
            val numBuckets = 24 // 15° per hue bucket
            val bucketCount = IntArray(numBuckets)
            val bucketNonBrownCount = IntArray(numBuckets)
            val bucketRichEarthCount = IntArray(numBuckets)
            val bucketWeight = FloatArray(numBuckets)
            val bucketRawWeight = FloatArray(numBuckets)
            val bucketSumR = DoubleArray(numBuckets)
            val bucketSumG = DoubleArray(numBuckets)
            val bucketSumB = DoubleArray(numBuckets)
            val bucketSumY = DoubleArray(numBuckets)
            var totalChromatic = 0

            for (y in 0 until sampleEndY) {
                val rowOffset = y * w
                for (x in 0 until w) {
                    val pixel = pixels[rowOffset + x]
                    if (((pixel ushr 24) and 0xFF) < 128) continue
                    val r = (pixel ushr 16) and 0xFF
                    val g = (pixel ushr 8) and 0xFF
                    val b = pixel and 0xFF

                    val maxC = maxOf(r, g, b)
                    val minC = minOf(r, g, b)
                    val delta = maxC - minC
                    val value = maxC / 255f
                    val sat = if (maxC == 0) 0f else delta.toFloat() / maxC.toFloat()

                    // Match findProminentColor's adaptive saturation floor so subtle poster tints
                    // (e.g. pale sage/olive-green, mist blue, pastel lavender) are faithfully captured
                    // instead of being discarded while skin tones dominate.
                    if (value < 0.14f || delta < 10) continue
                    val minSatThreshold = when {
                        value >= 0.58f -> 0.055f
                        value >= 0.36f -> 0.085f
                        else -> 0.13f
                    }
                    if (sat < minSatThreshold) continue
                    if (value > 0.985f && sat < 0.055f) continue

                    var hue = when {
                        delta == 0 -> 0f
                        maxC == r -> 60f * (((g - b).toFloat() / delta.toFloat()) % 6f)
                        maxC == g -> 60f * (((b - r).toFloat() / delta.toFloat()) + 2f)
                        else -> 60f * (((r - g).toFloat() / delta.toFloat()) + 4f)
                    }
                    if (hue < 0f) hue += 360f

                    val isMuddyBrown = isBrownOrMuddyHue(hue, sat, value)
                    // Distinguish deep rich earth/wood/chocolate browns from pale human skin tones
                    val isRichEarthBrown = isMuddyBrown && sat >= 0.34f && value in 0.16f..0.64f
                    val isRichNonBrownJewel = !isMuddyBrown && (hue in 75f..355f) && sat >= 0.20f

                    val brightnessWeight = when {
                        value in 0.38f..0.94f -> 1.45f
                        isRichNonBrownJewel && value in 0.18f..0.38f -> 1.25f
                        else -> 0.80f
                    }
                    val satWeight = 0.70f + sat.coerceAtMost(0.88f) * 0.45f
                    val hueBalanceWeight = when {
                        isMuddyBrown -> 0.26f
                        isRichNonBrownJewel -> 1.24f
                        else -> 1.0f
                    }

                    val rawW = satWeight * brightnessWeight
                    val weight = rawW * hueBalanceWeight
                    val idx = ((hue / 15f).toInt()) % numBuckets

                    bucketCount[idx]++
                    if (!isMuddyBrown) {
                        bucketNonBrownCount[idx]++
                    } else if (isRichEarthBrown) {
                        bucketRichEarthCount[idx]++
                    }
                    bucketWeight[idx] += weight
                    bucketRawWeight[idx] += rawW
                    bucketSumR[idx] += r * rawW.toDouble()
                    bucketSumG[idx] += g * rawW.toDouble()
                    bucketSumB[idx] += b * rawW.toDouble()
                    bucketSumY[idx] += y * rawW.toDouble()
                    totalChromatic++
                }
            }

            if (totalChromatic == 0) {
                return NEUTRAL_MONOCHROME_DUAL_TOP to NEUTRAL_MONOCHROME_DUAL_BOTTOM
            }

            fun smoothedWeight(idx: Int): Float {
                val prev = (idx - 1 + numBuckets) % numBuckets
                val next = (idx + 1) % numBuckets
                return bucketWeight[idx] + bucketWeight[prev] * 0.45f + bucketWeight[next] * 0.45f
            }

            fun smoothedRawWeight(idx: Int): Float {
                val prev = (idx - 1 + numBuckets) % numBuckets
                val next = (idx + 1) % numBuckets
                return bucketRawWeight[idx] + bucketRawWeight[prev] * 0.45f + bucketRawWeight[next] * 0.45f
            }

            fun clusterRgbAndY(idx: Int): Pair<Triple<Int, Int, Int>, Float> {
                val prev = (idx - 1 + numBuckets) % numBuckets
                val next = (idx + 1) % numBuckets
                val wSum = bucketRawWeight[idx].toDouble() +
                    bucketRawWeight[prev].toDouble() * 0.45 +
                    bucketRawWeight[next].toDouble() * 0.45
                if (wSum <= 0.0) return Triple(128, 128, 128) to (sampleEndY * 0.5f)
                val r = ((bucketSumR[idx] + bucketSumR[prev] * 0.45 + bucketSumR[next] * 0.45) / wSum).toInt().coerceIn(0, 255)
                val g = ((bucketSumG[idx] + bucketSumG[prev] * 0.45 + bucketSumG[next] * 0.45) / wSum).toInt().coerceIn(0, 255)
                val b = ((bucketSumB[idx] + bucketSumB[prev] * 0.45 + bucketSumB[next] * 0.45) / wSum).toInt().coerceIn(0, 255)
                val meanY = ((bucketSumY[idx] + bucketSumY[prev] * 0.45 + bucketSumY[next] * 0.45) / wSum).toFloat()
                return Triple(r, g, b) to meanY
            }

            fun hueOf(r: Int, g: Int, b: Int): Float {
                val arr = FloatArray(3)
                android.graphics.Color.colorToHSV(android.graphics.Color.rgb(r, g, b), arr)
                return arr[0]
            }

            fun angularDist(h1: Float, h2: Float): Float {
                val d = kotlin.math.abs(h1 - h2)
                return minOf(d, 360f - d)
            }

            // 1. Primary dominant cluster with the same two-tier brown/skin-tone guard as Home Screen
            var bestOverallIdx = -1
            var bestOverallSmoothed = -1f
            var bestNonBrownIdx = -1
            var bestNonBrownSmoothed = -1f
            var bestNonBrownClusterPixels = 0

            for (i in 0 until numBuckets) {
                if (bucketCount[i] == 0) continue
                val prev = (i - 1 + numBuckets) % numBuckets
                val next = (i + 1) % numBuckets
                val sw = smoothedWeight(i)
                if (sw > bestOverallSmoothed) {
                    bestOverallSmoothed = sw
                    bestOverallIdx = i
                }
                val (rgb, _) = clusterRgbAndY(i)
                val nonBrownPx = bucketNonBrownCount[i] + bucketNonBrownCount[prev] + bucketNonBrownCount[next]
                if (!isBrownBucket(i, rgb.first, rgb.second, rgb.third) && bucketNonBrownCount[i] > 0) {
                    if (sw > bestNonBrownSmoothed) {
                        bestNonBrownSmoothed = sw
                        bestNonBrownIdx = i
                        bestNonBrownClusterPixels = nonBrownPx
                    }
                }
            }

            val primaryIdx = if (bestOverallIdx >= 0 && bestNonBrownIdx >= 0 && bestOverallIdx != bestNonBrownIdx) {
                val (winRgb, _) = clusterRgbAndY(bestOverallIdx)
                val overallIsBrown = isBrownBucket(bestOverallIdx, winRgb.first, winRgb.second, winRgb.third)
                val nonBrownShare = bestNonBrownClusterPixels.toFloat() / totalChromatic.toFloat()
                val hasMeaningfulNonBrown =
                    bestNonBrownClusterPixels >= 10 &&
                        (nonBrownShare >= 0.085f || bestNonBrownSmoothed >= bestOverallSmoothed * 0.22f)
                if (overallIsBrown && hasMeaningfulNonBrown) bestNonBrownIdx else bestOverallIdx
            } else {
                bestOverallIdx
            }

            if (primaryIdx < 0) return NEUTRAL_MONOCHROME_DUAL_TOP to NEUTRAL_MONOCHROME_DUAL_BOTTOM

            val (primaryRgb, primaryMeanY) = clusterRgbAndY(primaryIdx)
            val primaryColor = Color(android.graphics.Color.rgb(primaryRgb.first, primaryRgb.second, primaryRgb.third))
            val primaryHue = hueOf(primaryRgb.first, primaryRgb.second, primaryRgb.third)
            val primarySmoothed = smoothedWeight(primaryIdx)
            val primaryRawSmoothed = smoothedRawWeight(primaryIdx)

            // 2. Secondary distinct dominant cluster (>= 34° hue separation):
            //    - Prefer a genuine non-brown secondary color (e.g. blue + magenta, green + gold).
            //    - Allow a rich earth-brown secondary (e.g. blue sky + brown earth/wood) ONLY when it has
            //      substantial artwork coverage (>= 22% of chromatic pixels AND predominantly deep earth brown,
            //      NOT incidental pale human skin tones).
            var bestNonBrownSecIdx = -1
            var bestNonBrownSecSmoothed = -1f
            var bestNonBrownSecPixels = 0

            var bestEarthSecIdx = -1
            var bestEarthSecRawSmoothed = -1f
            var bestEarthSecPixels = 0
            var bestEarthSecRichPixels = 0

            for (i in 0 until numBuckets) {
                if (bucketCount[i] == 0) continue
                val bucketCenterHue = i * 15f + 7.5f
                if (angularDist(bucketCenterHue, primaryHue) < 34f) continue
                val prev = (i - 1 + numBuckets) % numBuckets
                val next = (i + 1) % numBuckets
                val (rgb, _) = clusterRgbAndY(i)
                val candHue = hueOf(rgb.first, rgb.second, rgb.third)
                if (angularDist(candHue, primaryHue) < 34f) continue

                val isBrownCand = isBrownBucket(i, rgb.first, rgb.second, rgb.third)
                val pxCount = bucketCount[i] + bucketCount[prev] + bucketCount[next]
                if (!isBrownCand && bucketNonBrownCount[i] > 0) {
                    val sw = smoothedWeight(i)
                    if (sw > bestNonBrownSecSmoothed) {
                        bestNonBrownSecSmoothed = sw
                        bestNonBrownSecIdx = i
                        bestNonBrownSecPixels = bucketNonBrownCount[i] + bucketNonBrownCount[prev] + bucketNonBrownCount[next]
                    }
                } else if (isBrownCand) {
                    val richPx = bucketRichEarthCount[i] + bucketRichEarthCount[prev] + bucketRichEarthCount[next]
                    val rawSw = smoothedRawWeight(i)
                    if (rawSw > bestEarthSecRawSmoothed) {
                        bestEarthSecRawSmoothed = rawSw
                        bestEarthSecIdx = i
                        bestEarthSecPixels = pxCount
                        bestEarthSecRichPixels = richPx
                    }
                }
            }

            val hasNonBrownSecondary = bestNonBrownSecIdx >= 0 &&
                bestNonBrownSecPixels >= (totalChromatic * 0.08f).toInt().coerceAtLeast(10) &&
                bestNonBrownSecSmoothed >= primarySmoothed * 0.18f

            val hasRichEarthSecondary = !hasNonBrownSecondary && bestEarthSecIdx >= 0 &&
                bestEarthSecPixels >= (totalChromatic * 0.22f).toInt().coerceAtLeast(20) &&
                bestEarthSecRichPixels >= (bestEarthSecPixels * 0.45f).toInt().coerceAtLeast(10) &&
                bestEarthSecRawSmoothed >= primaryRawSmoothed * 0.30f

            val secondaryIdx = when {
                hasNonBrownSecondary -> bestNonBrownSecIdx
                hasRichEarthSecondary -> bestEarthSecIdx
                else -> -1
            }

            fun shapeVibrantStageColor(c: Color, isTop: Boolean): Color {
                val hsv = FloatArray(3)
                android.graphics.Color.colorToHSV(c.toArgb(), hsv)
                if (hsv[1] < 0.05f) {
                    hsv[1] = 0f
                    hsv[2] = if (isTop) 0.36f else 0.22f
                    return Color(android.graphics.Color.HSVToColor(hsv))
                }
                // Preserve exact artwork hue; gently lift subtle poster hues without forcing artificial neon tones
                hsv[1] = if (hsv[1] < 0.22f) {
                    (hsv[1] * 1.45f).coerceIn(0.20f, 0.36f)
                } else {
                    hsv[1].coerceIn(0.28f, 0.84f)
                }
                hsv[2] = if (isTop) {
                    hsv[2].coerceIn(0.36f, 0.68f)
                } else {
                    hsv[2].coerceIn(0.26f, 0.56f)
                }
                return Color(android.graphics.Color.HSVToColor(hsv))
            }

            if (secondaryIdx >= 0) {
                val (secondaryRgb, secondaryMeanY) = clusterRgbAndY(secondaryIdx)
                val secondaryColor = Color(android.graphics.Color.rgb(secondaryRgb.first, secondaryRgb.second, secondaryRgb.third))
                // Respect the artwork's natural vertical layout (e.g. blue sky top -> brown ground bottom)
                if (primaryMeanY <= secondaryMeanY) {
                    shapeVibrantStageColor(primaryColor, isTop = true) to
                        shapeVibrantStageColor(secondaryColor, isTop = false)
                } else {
                    shapeVibrantStageColor(secondaryColor, isTop = true) to
                        shapeVibrantStageColor(primaryColor, isTop = false)
                }
            } else {
                // Single-dominant-hue artwork: render a faithful same-hue tonal depth gradient
                // (never shift hue by -20°/+24° into an unrelated color not present in the artwork).
                val top = shapeVibrantStageColor(primaryColor, isTop = true)
                val botHsv = FloatArray(3)
                android.graphics.Color.colorToHSV(top.toArgb(), botHsv)
                if (botHsv[1] >= 0.05f) {
                    botHsv[0] = (botHsv[0] + 4f) % 360f
                    botHsv[1] = (botHsv[1] * 1.08f).coerceIn(0.22f, 0.82f)
                }
                botHsv[2] = (botHsv[2] * 0.66f).coerceIn(0.18f, 0.44f)
                top to Color(android.graphics.Color.HSVToColor(botHsv))
            }
        } catch (_: Throwable) {
            findProminentColor(bitmap)?.let { it to it }
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    /**
     * Samples the lower portion of the album artwork for a velvety dark atmospheric stage color,
     * preserving pure monochrome graphite for B&W covers and excluding bottom watermark strips.
     */
    internal fun findBottomStageColor(bitmap: Bitmap): Color? {
        val rawWidth = bitmap.width
        val rawHeight = bitmap.height
        if (rawWidth <= 1 || rawHeight <= 1 || bitmap.isRecycled) return null

        val scaled = if (rawWidth > 64 || rawHeight > 64) {
            try { Bitmap.createScaledBitmap(bitmap, 48, 48, true) } catch (_: Throwable) { bitmap }
        } else bitmap

        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)

            // Monochrome / B&W artworks always get a clean neutral dark graphite stage (never olive/green/blue)
            if (isMonochromeArtwork(pixels, w, h)) {
                return NEUTRAL_MONOCHROME_BOTTOM_STAGE
            }

            val startY = (h * 0.58f).toInt().coerceIn(0, h - 1)
            val endY = (h * 0.88f).toInt().coerceIn(startY + 1, h)
            val numBuckets = 24
            val bucketWeight = FloatArray(numBuckets)
            val bucketSumR = DoubleArray(numBuckets)
            val bucketSumG = DoubleArray(numBuckets)
            val bucketSumB = DoubleArray(numBuckets)
            var sumAllR = 0L
            var sumAllG = 0L
            var sumAllB = 0L
            var allCount = 0
            val hsv = FloatArray(3)

            for (y in startY until endY) {
                val rowOffset = y * w
                val rowProximity = 0.7f + 0.6f * ((y - startY).toFloat() / (endY - startY).coerceAtLeast(1).toFloat())
                for (x in 0 until w) {
                    val pixel = pixels[rowOffset + x]
                    val a = android.graphics.Color.alpha(pixel)
                    if (a < 180) continue
                    val r = android.graphics.Color.red(pixel)
                    val g = android.graphics.Color.green(pixel)
                    val b = android.graphics.Color.blue(pixel)
                    sumAllR += r
                    sumAllG += g
                    sumAllB += b
                    allCount++

                    android.graphics.Color.colorToHSV(pixel, hsv)
                    val hue = hsv[0]
                    val sat = hsv[1]
                    val value = hsv[2]
                    if (value < 0.05f || value > 0.92f || sat < 0.14f) continue

                    val bucketIdx = ((hue / 15f).toInt()).coerceIn(0, numBuckets - 1)
                    val shadowAffinity = if (value in 0.10f..0.58f) 1.35f else 0.75f
                    val coolOrGreenClarityBonus = if (hue in 85f..295f) 1.18f else 1.0f
                    val muddyPenalty = if (isBrownOrMuddyHue(hue, sat, value)) 0.35f else 1.0f
                    val weight = rowProximity * shadowAffinity * coolOrGreenClarityBonus * muddyPenalty * (0.45f + sat)

                    bucketWeight[bucketIdx] += weight
                    bucketSumR[bucketIdx] += r * weight
                    bucketSumG[bucketIdx] += g * weight
                    bucketSumB[bucketIdx] += b * weight
                }
            }

            var winningIdx = -1
            var bestSmoothed = 0f
            for (i in 0 until numBuckets) {
                val prev = (i - 1 + numBuckets) % numBuckets
                val next = (i + 1) % numBuckets
                val smoothed = bucketWeight[i] + bucketWeight[prev] * 0.5f + bucketWeight[next] * 0.5f
                if (smoothed > bestSmoothed) {
                    bestSmoothed = smoothed
                    winningIdx = i
                }
            }

            val baseR: Int
            val baseG: Int
            val baseB: Int
            if (winningIdx >= 0 && bucketWeight[winningIdx] > 0f) {
                val prev = (winningIdx - 1 + numBuckets) % numBuckets
                val next = (winningIdx + 1) % numBuckets
                val totalW = bucketWeight[winningIdx].toDouble() +
                    bucketWeight[prev].toDouble() * 0.45 +
                    bucketWeight[next].toDouble() * 0.45
                baseR = ((bucketSumR[winningIdx] + bucketSumR[prev] * 0.45 + bucketSumR[next] * 0.45) / totalW).toInt().coerceIn(0, 255)
                baseG = ((bucketSumG[winningIdx] + bucketSumG[prev] * 0.45 + bucketSumG[next] * 0.45) / totalW).toInt().coerceIn(0, 255)
                baseB = ((bucketSumB[winningIdx] + bucketSumB[prev] * 0.45 + bucketSumB[next] * 0.45) / totalW).toInt().coerceIn(0, 255)
            } else if (allCount > 0) {
                baseR = (sumAllR / allCount).toInt().coerceIn(0, 255)
                baseG = (sumAllG / allCount).toInt().coerceIn(0, 255)
                baseB = (sumAllB / allCount).toInt().coerceIn(0, 255)
            } else {
                return null
            }

            val outHsv = FloatArray(3)
            android.graphics.Color.colorToHSV(android.graphics.Color.rgb(baseR, baseG, baseB), outHsv)

            if (outHsv[1] < 0.08f) {
                return NEUTRAL_MONOCHROME_BOTTOM_STAGE
            }

            val bottomLooksBrown = outHsv[0] in 8f..52f && (outHsv[1] < 0.78f || outHsv[2] < 0.72f)
            if (bottomLooksBrown) {
                val fullPrimary = findProminentColorInSlice(pixels, w, h, 0, h)
                if (fullPrimary != null) {
                    val fullHsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(fullPrimary.toArgb(), fullHsv)
                    if (fullHsv[0] !in 8f..52f && fullHsv[1] >= 0.14f) {
                        outHsv[0] = fullHsv[0]
                        outHsv[1] = fullHsv[1].coerceIn(0.32f, 0.48f)
                        outHsv[2] = 0.25f
                        return Color(android.graphics.Color.HSVToColor(outHsv))
                    }
                }
            }

            if (outHsv[0] in 305f..352f && outHsv[2] < 0.45f) {
                outHsv[0] = (outHsv[0] - 28f).coerceAtLeast(245f)
            }
            outHsv[1] = outHsv[1].coerceIn(0.24f, 0.46f)
            outHsv[2] = 0.25f
            Color(android.graphics.Color.HSVToColor(outHsv))
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }
}


