package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Song
import com.example.scanner.ScanProgress
import com.example.service.PlaybackState
import com.example.service.SleepTimerState
import com.example.ui.components.AlbumArtView
import com.example.ui.components.ArtworkResolutionCache
import com.example.ui.components.SongItem
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.RecentlyPlayedScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ProvideAdaptiveLayoutMetrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class RecentlyPlayedArtworkQualityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ArtworkResolutionCache.clear()
        File(context.filesDir, "artworks").deleteRecursively()
        File(context.filesDir, ".thumbnail").deleteRecursively()
        File(context.filesDir, "manual_song_tags.json").delete()
        context.getSharedPreferences("manual_song_tags_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        tempDir = File(context.cacheDir, "recent_art_test_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        ArtworkResolutionCache.clear()
        tempDir.deleteRecursively()
        File(context.filesDir, "artworks").deleteRecursively()
        File(context.filesDir, ".thumbnail").deleteRecursively()
        File(context.filesDir, "manual_song_tags.json").delete()
        context.getSharedPreferences("manual_song_tags_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun createJpeg(file: File, width: Int, height: Int, color: Int = Color.CYAN): File {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bmp.recycle()
        return file
    }

    private fun createSong(id: Long, title: String, artFile: File?): Song {
        val audioFile = File(tempDir, "song_$id.mp3").apply { writeBytes(ByteArray(128)) }
        return Song(
            id = id,
            title = title,
            artist = "Test Artist",
            album = "Test Album",
            albumId = id * 10L,
            durationMs = 210_000L,
            path = audioFile.absolutePath,
            contentUriString = Uri.fromFile(audioFile).toString(),
            artworkUri = artFile?.let { Uri.fromFile(it).toString() },
            lastPlayed = System.currentTimeMillis() - id * 1000L,
            playCount = 3
        )
    }

    private fun waitForCondition(timeoutMs: Long = 5000L, condition: () -> Boolean) {
        composeTestRule.waitUntil(timeoutMillis = timeoutMs) {
            condition()
        }
    }

    @Test
    fun recentlyPlayedCardsAcrossAllHomeLayoutsDecodeSharpCardArtworkWhileThumbnailStaysCompact() {
        val layouts = listOf("HERO_SPOTLIGHT", "BENTO_DEFAULT", "MINIMAL_STREAM", "STUDIO_DECK")
        val layoutIndexState = androidx.compose.runtime.mutableIntStateOf(0)
        val hdCover = createJpeg(File(tempDir, "hd_cover_1200.jpg"), 1200, 1200, Color.MAGENTA)
        val songsByLayout = layouts.indices.map { idx ->
            createSong(7101L + idx, "Crystal Cover Track $idx", hdCover)
        }

        // Pre-populate lightweight thumbnail cache for all tracks before rendering HomeScreen
        for (song in songsByLayout) {
            val preThumb = ArtworkResolutionCache.decodeAndCacheThumbnail(context, song.id, song.artworkUri!!, song.path)
            assertNotNull(preThumb)
            assertTrue(
                "List thumbnail must remain compact (<= 160px)",
                preThumb!!.width <= 160 && preThumb.height <= 160
            )
            assertNull(
                "Card bitmap should not be decoded yet before card render/preload",
                ArtworkResolutionCache.getCardBitmap(song.id, song.path)
            )
        }

        composeTestRule.setContent {
            val activeIdx = layoutIndexState.intValue
            val activeSong = songsByLayout[activeIdx]
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    HomeScreen(
                        allSongs = listOf(activeSong),
                        favoriteSongs = emptyList(),
                        recentlyPlayed = listOf(activeSong),
                        recentlyAdded = emptyList(),
                        allPlaylists = emptyList(),
                        playbackState = PlaybackState(),
                        scanProgress = ScanProgress(),
                        sleepTimerState = SleepTimerState(),
                        onSongClick = {},
                        onPlaySongQueue = { _, _ -> },
                        onTogglePlayPause = {},
                        onQuickShuffle = {},
                        onScanClick = {},
                        onFavoriteToggle = {},
                        onOpenNowPlaying = {},
                        getDurationPlayedBetween = { _, _ -> flowOf(0L) },
                        getTrackCountBetween = { _, _ -> flowOf(0) },
                        getUniqueTrackCountBetween = { _, _ -> flowOf(0) },
                        getMostPlayedSongsSince = { _, _ -> flowOf(emptyList()) },
                        getTopArtistsSince = { _, _ -> flowOf(emptyList()) },
                        getTopAlbumsSince = { _, _ -> flowOf(emptyList()) },
                        homeScreenLayout = layouts[activeIdx],
                        homeSections = listOf("recently_played")
                    )
                }
            }
        }

        for ((idx, layout) in layouts.withIndex()) {
            val song = songsByLayout[idx]
            layoutIndexState.intValue = idx
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("recent_played_art_${song.id}", useUnmergedTree = true).assertIsDisplayed()

            waitForCondition(timeoutMs = 8000L) {
                ArtworkResolutionCache.getCardBitmap(song.id, song.path) != null
            }

            val cardBmp = ArtworkResolutionCache.getCardBitmap(song.id, song.path)
            assertNotNull("Layout $layout must decode sharp card artwork for Recently Played", cardBmp)
            assertTrue(
                "Layout $layout card artwork (${cardBmp!!.width}x${cardBmp.height}) must be sharp (>= 360px)",
                cardBmp.width >= 360 && cardBmp.height >= 360
            )
            assertTrue(
                "Layout $layout card artwork must stay bounded (<= 512px) for memory efficiency",
                cardBmp.width <= 512 && cardBmp.height <= 512
            )

            val listThumb = ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
            assertNotNull(listThumb)
            assertTrue(
                "List thumbnail cache must remain compact (<= 160px) in layout $layout",
                listThumb!!.width <= 160 && listThumb.height <= 160
            )
        }
    }

    @Test
    fun preloadCardArtworkAndFullResCacheHoldFullCarouselWithoutEvictionThrashing() = runBlocking {
        val songs = (1L..12L).map { idx ->
            val cover = createJpeg(File(tempDir, "carousel_$idx.jpg"), 1000, 1000, Color.BLUE)
            createSong(7200L + idx, "Recent Song $idx", cover)
        }

        ArtworkResolutionCache.preloadCardArtwork(context, songs)

        val deadline = System.currentTimeMillis() + 8000L
        while (!songs.all { ArtworkResolutionCache.getCardBitmap(it.id, it.path) != null } &&
            System.currentTimeMillis() < deadline
        ) {
            delay(25L)
        }

        for (song in songs) {
            val cardBmp = ArtworkResolutionCache.getCardBitmap(song.id, song.path)
            assertNotNull("Song ${song.id} must remain in cardBitmapCache without LRU eviction", cardBmp)
            assertTrue("Expected sharp >= 360px card bitmap, got ${cardBmp!!.width}x${cardBmp.height}", cardBmp.width >= 360)
        }

        // Verify fullResBitmapCache holds 10 songs without evicting the first song (previously capped at 4 songs)
        for (song in songs.take(10)) {
            ArtworkResolutionCache.decodeAndCacheFullResBitmap(context, song.id, song.artworkUri!!, song.path)
        }
        for (song in songs.take(10)) {
            assertNotNull(
                "fullResBitmapCache must retain song ${song.id} alongside 9 other tracks",
                ArtworkResolutionCache.getFullResBitmap(song.id, song.path, song.artworkUri)
            )
        }
    }

    @Test
    fun aspectRatioPreservedAndLowPriorityThumbnailAndMediaStoreUrisHandledProperly() = runBlocking {
        // Non-square 16:9 artwork must preserve aspect ratio in both thumbnail and card caches
        val wideCover = createJpeg(File(tempDir, "wide_16_9.jpg"), 1600, 900, Color.GREEN)
        val wideSong = createSong(7301L, "Wide Video Cover", wideCover)

        val thumb = ArtworkResolutionCache.decodeAndCacheThumbnail(context, wideSong.id, wideSong.artworkUri!!, wideSong.path)
        val card = ArtworkResolutionCache.decodeAndCacheCardBitmap(context, wideSong.id, wideSong.artworkUri!!, wideSong.path)
        assertNotNull(thumb)
        assertNotNull(card)
        assertTrue("Thumbnail must stay <= 160px", thumb!!.width <= 160 && thumb.height <= 160)
        assertTrue("Thumbnail must preserve landscape aspect ratio (w=${thumb.width}, h=${thumb.height})", thumb.width > thumb.height)
        assertTrue("Card bitmap must preserve landscape aspect ratio (w=${card!!.width}, h=${card.height})", card.width > card.height)
        assertEquals(512, card.width)

        // Low-priority .thumbnail songArtwork must NOT shadow high-res artworks/ file on disk
        val tinyThumbFile = createJpeg(File(File(context.filesDir, ".thumbnail"), "legacy_tiny.jpg"), 64, 64, Color.RED)
        val highResArtDir = File(context.filesDir, "artworks").apply { mkdirs() }
        val songPath = File(tempDir, "ShadowedTrack.mp3").apply { writeBytes(ByteArray(128)) }.absolutePath
        val highResFile = createJpeg(
            File(highResArtDir, ArtworkResolutionCache.trackFileName(7302L, songPath)),
            1000,
            1000,
            Color.YELLOW
        )
        val shadowedSong = Song(
            id = 7302L,
            title = "Shadowed Track",
            artist = "Artist",
            album = "Album",
            durationMs = 200_000L,
            path = songPath,
            contentUriString = "file://$songPath",
            artworkUri = Uri.fromFile(tinyThumbFile).toString()
        )
        val authoritative = ArtworkResolutionCache.getAuthoritativeArtwork(context, shadowedSong)
        assertEquals(Uri.fromFile(highResFile).toString(), authoritative)

        // Reject all MediaStore albumart URI variants while keeping photo-picker content URIs
        assertFalse(ArtworkResolutionCache.isSupportedArtworkUriSyntax("content://media/external/audio/albumart/12"))
        assertFalse(ArtworkResolutionCache.isSupportedArtworkUriSyntax("content://media/external/audio/media/12/albumart"))
        assertFalse(ArtworkResolutionCache.isSupportedArtworkUriSyntax("content://media/external/audio/albums/12"))
        assertTrue(ArtworkResolutionCache.isSupportedArtworkUriSyntax("content://media/picker/0/com.android.providers.media.photopicker/media/12"))
    }

    @Test
    fun largeAlbumArtViewAutoUpgradesWhileCompactListItemStaysLightweight() {
        val coverA = createJpeg(File(tempDir, "auto_large.jpg"), 1200, 1200, Color.CYAN)
        val coverB = createJpeg(File(tempDir, "compact_row.jpg"), 1200, 1200, Color.MAGENTA)
        val largeSong = createSong(7401L, "Large Auto Card", coverA)
        val rowSong = createSong(7402L, "Compact Row Song", coverB)

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    Box {
                        // Large 110dp card (330px at xxhdpi) without explicit flag -> auto-upgrades via onSizeChanged
                        AlbumArtView(
                            song = largeSong,
                            modifier = Modifier.size(110.dp),
                            cornerRadius = 16
                        )
                        // Compact 42dp SongItem (126px at xxhdpi) -> stays lightweight thumbnail only
                        SongItem(
                            song = rowSong,
                            isPlaying = false,
                            onClick = {},
                            onFavoriteToggle = {},
                            onMoreClick = {}
                        )
                    }
                }
            }
        }

        waitForCondition(timeoutMs = 8000L) {
            ArtworkResolutionCache.getCardBitmap(largeSong.id, largeSong.path) != null &&
                ArtworkResolutionCache.getThumbnailBitmap(rowSong.id, rowSong.path) != null
        }

        val largeCard = ArtworkResolutionCache.getCardBitmap(largeSong.id, largeSong.path)
        assertNotNull("Large AlbumArtView (> 192px) must auto-upgrade to card bitmap", largeCard)
        assertTrue(largeCard!!.width >= 360)

        val rowThumb = ArtworkResolutionCache.getThumbnailBitmap(rowSong.id, rowSong.path)
        assertNotNull(rowThumb)
        assertTrue("Compact row thumbnail must remain <= 160px", rowThumb!!.width <= 160 && rowThumb.height <= 160)
        assertNull(
            "Compact 42dp SongItem must NOT bloat cardBitmapCache",
            ArtworkResolutionCache.getCardBitmap(rowSong.id, rowSong.path)
        )
    }

    @Test
    fun recentlyPlayedScreenRendersSongsWithCompactThumbnails() {
        val cover = createJpeg(File(tempDir, "recent_screen_1200.jpg"), 1200, 1200, Color.BLUE)
        val song = createSong(7501L, "Recent Screen Track", cover)

        composeTestRule.setContent {
            MyApplicationTheme(themeMode = "DARK") {
                ProvideAdaptiveLayoutMetrics {
                    RecentlyPlayedScreen(
                        recentlyPlayedSongs = listOf(song),
                        playbackState = PlaybackState(),
                        onSongClick = { _, _ -> },
                        onFavoriteToggle = {},
                        onShuffleAll = {},
                        onBackClick = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Recent Screen Track").assertIsDisplayed()

        waitForCondition(timeoutMs = 8000L) {
            ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path) != null
        }
        val thumb = ArtworkResolutionCache.getThumbnailBitmap(song.id, song.path)
        assertNotNull(thumb)
        assertTrue("RecentlyPlayedScreen list thumbnail must stay <= 160px", thumb!!.width <= 160 && thumb.height <= 160)
    }
}
