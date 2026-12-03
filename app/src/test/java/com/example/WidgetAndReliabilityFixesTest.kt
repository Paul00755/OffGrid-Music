package com.example

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.UserPreferencesRepository
import com.example.data.model.Song
import com.example.data.sync.BackupFrequency
import com.example.data.sync.CloudUserSettings
import com.example.service.AudioFocusManager
import com.example.service.PlaybackState
import com.example.widget.WidgetBitmapRenderer
import com.example.widget.WidgetUpdateManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WidgetAndReliabilityFixesTest {

    @Test
    fun testWidgetLayoutsExposeSecondaryTapSeekTargets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inflater = LayoutInflater.from(context)

        val fullView = inflater.inflate(R.layout.widget_full_artwork, null)
        assertNotNull(fullView.findViewById<View>(R.id.widget_full_bg))
        assertNotNull(fullView.findViewById<View>(R.id.widget_full_btn_favorite))
        assertNotNull(fullView.findViewById<View>(R.id.widget_full_btn_play_pause))
        assertEquals(0, context.resources.getIdentifier("widget_full_progress", "id", context.packageName))
        assertEquals(0, context.resources.getIdentifier("widget_full_time_current", "id", context.packageName))

        val smallView = inflater.inflate(R.layout.widget_small, null)
        assertNotNull(smallView.findViewById<View>(R.id.widget_small_artwork))
        assertNotNull(smallView.findViewById<View>(R.id.widget_small_btn_favorite))
        assertNotNull(smallView.findViewById<View>(R.id.widget_small_btn_play_pause))
        assertEquals(0, context.resources.getIdentifier("widget_small_progress", "id", context.packageName))
        assertEquals(0, context.resources.getIdentifier("widget_small_time_current", "id", context.packageName))

        val mediumView = inflater.inflate(R.layout.widget_medium, null)
        assertNotNull(mediumView.findViewById<View>(R.id.widget_medium_progress))
        assertNotNull(mediumView.findViewById<View>(R.id.widget_medium_time_current))
        assertNotNull(mediumView.findViewById<View>(R.id.widget_medium_time_total))
        assertEquals(0, context.resources.getIdentifier("widget_medium_seek_0", "id", context.packageName))

        val secondaryView = inflater.inflate(R.layout.widget_secondary, null)
        assertNotNull(secondaryView.findViewById<View>(R.id.widget_secondary_progress))
        assertNotNull(secondaryView.findViewById<View>(R.id.widget_secondary_time_current))
        assertNotNull(secondaryView.findViewById<View>(R.id.widget_secondary_time_total))
        for (index in 0 until 10) {
            val zoneId = context.resources.getIdentifier("widget_secondary_seek_zone_$index", "id", context.packageName)
            assertTrue("Missing secondary seek target $index", zoneId != 0)
            assertNotNull(secondaryView.findViewById<View>(zoneId))
        }
    }

    @Test
    fun testAuthoritativeWidgetStatePreservesPositionAndDurationOnFavoriteToggle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val song = Song(
            id = 777L,
            title = "Test Track",
            artist = "Test Artist",
            album = "Test Album",
            albumId = 10L,
            durationMs = 240_000L,
            path = "/storage/emulated/0/Music/test.mp3",
            contentUriString = "content://media/external/audio/media/777",
            isFavorite = false
        )
        val initialState = PlaybackState(
            currentSong = song,
            isPlaying = true,
            positionMs = 95_400L,
            durationMs = 240_000L,
            queue = listOf(song),
            queueIndex = 0
        )

        // Save initial authoritative snapshot
        WidgetUpdateManager.savePlaybackSnapshot(context, initialState)

        // Simulate a stale candidate state where positionMs was accidentally 0L when toggling favorite
        val staleFavCandidate = initialState.copy(
            currentSong = song.copy(isFavorite = true),
            positionMs = 0L,
            durationMs = 0L
        )

        val resolved = WidgetUpdateManager.getAuthoritativeState(context, staleFavCandidate)
        assertNotNull(resolved.currentSong)
        assertTrue(resolved.currentSong!!.isFavorite)
        assertEquals(95_400L, resolved.positionMs)
        assertEquals(240_000L, resolved.durationMs)
    }

    @Test
    fun testWaveformProgressBarRendersVisibleTrackEvenAtZeroProgress() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bmp = WidgetBitmapRenderer.renderWaveformProgressBar(
            context = context,
            widthPx = 320,
            heightPx = 36,
            progressRatio = 0f,
            accentColor = 0xFFFF6D00.toInt()
        )
        assertNotNull(bmp)
        assertEquals(320, bmp.width)
        assertEquals(36, bmp.height)
    }

    @Test
    fun testAutomaticBackupAndFrequencyPersistAcrossEqualOrOlderCloudSync() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = UserPreferencesRepository.getInstance(context)

        prefs.setAutomaticBackupEnabled(true)
        prefs.setBackupFrequency(BackupFrequency.DAILY)

        assertTrue(prefs.automaticBackupEnabled.first())
        assertEquals(BackupFrequency.DAILY, prefs.backupFrequency.first())
        val localUpdated = prefs.settingsLastUpdatedAt.first()
        assertTrue("Expected settingsLastUpdatedAt > 0 after backup preference update", localUpdated > 0L)

        // Simulate a cloud settings snapshot with an older or equal updatedAt that has default WEEKLY / false
        val staleCloudSettings = CloudUserSettings(
            automaticBackupEnabled = false,
            backupFrequency = "WEEKLY",
            updatedAt = localUpdated
        )
        val applied = prefs.importUserSettings(staleCloudSettings, checkTimestamp = true)
        assertFalse("Stale or equal-timestamp cloud settings must not overwrite local settings", applied)
        assertTrue(prefs.automaticBackupEnabled.first())
        assertEquals(BackupFrequency.DAILY, prefs.backupFrequency.first())
    }

    @Test
    fun testRepeatedBackgroundToForegroundCyclesPreservePlaybackAndSyncPositionImmediately() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = UserPreferencesRepository.getInstance(context)
        val prevInstance = com.example.service.PlaybackManager.activeInstance
        val pm = com.example.service.PlaybackManager.getInstance(context)
        try {
            val songA = Song(
                id = 901L,
                title = "Background Smoothness A",
                artist = "OffGrid Artist",
                album = "OffGrid Album",
                albumId = 21L,
                durationMs = 210_000L,
                path = "/storage/emulated/0/Music/bg_a.mp3",
                contentUriString = "content://media/external/audio/media/901"
            )
            val songB = Song(
                id = 902L,
                title = "Background Smoothness B",
                artist = "OffGrid Artist",
                album = "OffGrid Album",
                albumId = 21L,
                durationMs = 195_000L,
                path = "/storage/emulated/0/Music/bg_b.mp3",
                contentUriString = "content://media/external/audio/media/902"
            )

            pm.restorePlaybackState(listOf(songA, songB), startIndex = 0, startPositionMs = 45_000L, fallbackDurationMs = 210_000L)
            val initialPlayerRef = pm.player

            // Test across both High Refresh Rate enabled (90Hz/120Hz) and disabled (60Hz)
            for (highRefresh in listOf(true, false)) {
                prefs.setHighRefreshRate(highRefresh)
                assertEquals(highRefresh, prefs.highRefreshRate.first())

                // Run 4 repeated background -> foreground cycles
                for (cycle in 1..4) {
                    // 1. App goes to background while music is active
                    pm.onAppForegroundStateChanged(false)
                    assertFalse("Expected isUiInForeground == false when backgrounded (cycle $cycle)", pm.isUiInForeground)

                    // Simulate position advancing while backgrounded
                    val simulatedBgPos = 45_000L + (cycle * 15_000L)
                    pm.seekTo(simulatedBgPos)
                    WidgetUpdateManager.updateWidgetsProgress(context, simulatedBgPos, 210_000L)

                    // 2. App returns to foreground
                    val resumeStartNs = System.nanoTime()
                    pm.onAppForegroundStateChanged(true)
                    val resumeElapsedMs = (System.nanoTime() - resumeStartNs) / 1_000_000.0

                    assertTrue("Expected isUiInForeground == true on resume (cycle $cycle)", pm.isUiInForeground)
                    assertSame("Media3 ExoPlayer instance must be reused across background/foreground cycles", initialPlayerRef, pm.player)
                    assertEquals("Current song must be preserved on resume", songA.id, pm.playbackState.value.currentSong?.id)
                    assertEquals("Position must be immediately synchronized on resume", simulatedBgPos, pm.playbackPositionMs.value)
                    assertEquals("PlaybackState.positionMs must be immediately synchronized on resume", simulatedBgPos, pm.playbackState.value.positionMs)
                    assertEquals("Duration must be preserved on resume", 210_000L, pm.playbackState.value.durationMs)
                    assertTrue("Foreground sync latency should be under 50ms (was ${resumeElapsedMs}ms)", resumeElapsedMs < 50.0)
                }
            }
        } finally {
            com.example.service.PlaybackManager.activeInstance = prevInstance
        }
    }

    @Test
    fun artworkCacheSeparatesTracksThatShareRoomIdentity() {
        val cache = com.example.ui.components.ArtworkResolutionCache
        val songId = 98_765_432L
        val pathA = "/music/album-a/track.mp3"
        val pathB = "/music/album-b/track.mp3"
        val uriA = "file:///cache/track-a.jpg"
        val uriB = "file:///cache/track-b.jpg"

        cache.invalidateTrack(songId, pathA)
        cache.invalidateTrack(songId, pathB)
        cache.cacheArtwork(songId, pathA, uriA)
        assertEquals(uriA, cache.getMemory(songId, pathA))
        assertNull("A different file must not inherit the first track's artwork", cache.getMemory(songId, pathB))

        cache.cacheArtwork(songId, pathB, uriB)
        assertEquals(uriA, cache.getMemory(songId, pathA))
        assertEquals(uriB, cache.getMemory(songId, pathB))

        val bitmapA = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val bitmapB = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val bytesA = byteArrayOf(1, 2, 3)
        val bytesB = byteArrayOf(4, 5, 6)
        val artworkManager = com.example.util.ArtworkManager
        try {
            artworkManager.putCachedNotificationBitmap(songId, bitmapA, pathA)
            artworkManager.putCachedNotificationArtwork(songId, bytesA, pathA)
            assertSame(bitmapA, artworkManager.getCachedNotificationBitmap(songId, pathA))
            assertArrayEquals(bytesA, artworkManager.getCachedNotificationArtwork(songId, pathA))
            assertNull("Notification artwork must not cross paths for a reused Room ID", artworkManager.getCachedNotificationBitmap(songId, pathB))
            assertNull(artworkManager.getCachedNotificationArtwork(songId, pathB))

            artworkManager.putCachedNotificationBitmap(songId, bitmapB, pathB)
            artworkManager.putCachedNotificationArtwork(songId, bytesB, pathB)
            assertSame(bitmapA, artworkManager.getCachedNotificationBitmap(songId, pathA))
            assertSame(bitmapB, artworkManager.getCachedNotificationBitmap(songId, pathB))
            assertArrayEquals(bytesA, artworkManager.getCachedNotificationArtwork(songId, pathA))
            assertArrayEquals(bytesB, artworkManager.getCachedNotificationArtwork(songId, pathB))
            artworkManager.invalidateNotificationArtwork(songId, pathA)
            assertNull(artworkManager.getCachedNotificationBitmap(songId, pathA))
            assertNull(artworkManager.getCachedNotificationArtwork(songId, pathA))
            assertSame("Invalidating one file must retain the other file's cover", bitmapB, artworkManager.getCachedNotificationBitmap(songId, pathB))
            assertArrayEquals(bytesB, artworkManager.getCachedNotificationArtwork(songId, pathB))
        } finally {
            artworkManager.invalidateNotificationArtwork(songId)
            bitmapA.recycle()
            bitmapB.recycle()
        }
        cache.invalidateTrack(songId, pathA)
        cache.invalidateTrack(songId, pathB)
    }

    @Test
    fun overlappingAudioFocusLossResumesOnceAndManualPauseCancelsResume() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun listenerFor(manager: AudioFocusManager): android.media.AudioManager.OnAudioFocusChangeListener {
            val field = AudioFocusManager::class.java.getDeclaredField("focusChangeListener")
            field.isAccessible = true
            return field.get(manager) as android.media.AudioManager.OnAudioFocusChangeListener
        }

        var playing = true
        var pauseCount = 0
        var resumeCount = 0
        val manager = AudioFocusManager(
            context = context,
            isPlayingProvider = { playing },
            onPauseRequested = { pauseCount++; playing = false },
            onResumeRequested = { resumeCount++; playing = true }
        )
        val listener = listenerFor(manager)
        listener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        listener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        listener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertEquals("Overlapping focus-loss callbacks pause only once", 1, pauseCount)
        assertEquals("One focus gain resumes the interrupted playback once", 1, resumeCount)

        playing = true
        val manuallyPausedManager = AudioFocusManager(
            context = context,
            isPlayingProvider = { playing },
            onPauseRequested = { playing = false },
            onResumeRequested = { resumeCount++ }
        )
        val manualPauseListener = listenerFor(manuallyPausedManager)
        manualPauseListener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        manuallyPausedManager.cancelPendingResume()
        manualPauseListener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertEquals("An explicit pause prevents automatic resume", 1, resumeCount)
    }

    @Test
    fun testPlainLyricsRemainStaticAndWidgetAdaptsToAppConfiguredLyrics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val song = Song(
            id = 555_123L,
            title = "Static Plain Lyrics Song",
            artist = "Test Artist",
            album = "Test Album",
            albumId = 42L,
            durationMs = 240_000L,
            path = "/storage/emulated/0/Music/static_plain.mp3",
            contentUriString = "content://media/external/audio/media/555123"
        )

        val resolveMethod = WidgetUpdateManager::class.java.getDeclaredMethod(
            "resolveLyricsWindow",
            Context::class.java,
            Song::class.java,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType
        ).apply { isAccessible = true }

        // 1. Configure multi-line plain lyrics in app -> widget must stay static across all playback timestamps
        val plainLyrics = com.example.data.model.Lyrics(
            songId = song.id,
            plainLyrics = (1..12).joinToString("\n") { "Plain lyric line $it" },
            syncedLyricsJson = null,
            isCached = true,
            source = "Tag Editor"
        )
        WidgetUpdateManager.syncLyricsFromApp(context, song.id, plainLyrics)

        val windowStart = resolveMethod.invoke(WidgetUpdateManager, context, song, 0L, 240_000L)!!
        val windowMid = resolveMethod.invoke(WidgetUpdateManager, context, song, 120_000L, 240_000L)!!
        val windowEnd = resolveMethod.invoke(WidgetUpdateManager, context, song, 235_000L, 240_000L)!!

        val prevProp = windowStart.javaClass.getDeclaredField("prevLine").apply { isAccessible = true }
        val currProp = windowStart.javaClass.getDeclaredField("currLine").apply { isAccessible = true }
        val nextProp = windowStart.javaClass.getDeclaredField("nextLine").apply { isAccessible = true }
        val sigProp = windowStart.javaClass.getDeclaredField("signature").apply { isAccessible = true }
        val animProp = windowStart.javaClass.getDeclaredField("shouldAnimateTransition").apply { isAccessible = true }

        assertEquals("♪ PLAIN LYRICS • STATIC", prevProp.get(windowStart))
        assertEquals("Plain lyric line 1", currProp.get(windowStart))
        assertEquals("Plain lyric line 2", nextProp.get(windowStart))
        assertFalse(animProp.getBoolean(windowStart))

        // Verify lines and signature never scroll or change as playback progresses
        assertEquals(currProp.get(windowStart), currProp.get(windowMid))
        assertEquals(currProp.get(windowStart), currProp.get(windowEnd))
        assertEquals(nextProp.get(windowStart), nextProp.get(windowMid))
        assertEquals(nextProp.get(windowStart), nextProp.get(windowEnd))
        assertEquals(sigProp.get(windowStart), sigProp.get(windowMid))
        assertEquals(sigProp.get(windowStart), sigProp.get(windowEnd))
        assertFalse(animProp.getBoolean(windowMid))
        assertFalse(animProp.getBoolean(windowEnd))

        // 2. User now configures synced lyrics in the app -> widget immediately adapts to user's synced lyrics
        val syncedLyrics = com.example.data.model.Lyrics(
            songId = song.id,
            plainLyrics = "App Synced Line A\nApp Synced Line B",
            syncedLyricsJson = """[{"timeMs":0,"text":"App Synced Line A"},{"timeMs":60000,"text":"App Synced Line B"}]""",
            isCached = true,
            source = "Custom File"
        )
        WidgetUpdateManager.syncLyricsFromApp(context, song.id, syncedLyrics)

        val syncedAt10s = resolveMethod.invoke(WidgetUpdateManager, context, song, 10_000L, 240_000L)!!
        val syncedAt90s = resolveMethod.invoke(WidgetUpdateManager, context, song, 90_000L, 240_000L)!!

        assertEquals("App Synced Line A", currProp.get(syncedAt10s))
        assertEquals("App Synced Line B", currProp.get(syncedAt90s))
        assertTrue(animProp.getBoolean(syncedAt10s))
    }

    @Test
    fun testLyricsWidgetLayoutExposesAdaptiveExpandedLines() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inflater = LayoutInflater.from(context)
        val lyricsView = inflater.inflate(R.layout.widget_lyrics, null)

        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_prev2_0))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_prev_0))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_curr_0))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next_0))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next2_0))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next3_0))

        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_prev2_1))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_prev_1))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_curr_1))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next_1))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next2_1))
        assertNotNull(lyricsView.findViewById<View>(R.id.widget_lyrics_next3_1))
    }

    @Test
    fun testLyricsWidgetResolvesExpandedContextualLines() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val song = Song(
            id = 999_888L,
            title = "Expanded Synced Song",
            artist = "Expanded Artist",
            album = "Expanded Album",
            albumId = 88L,
            durationMs = 300_000L,
            path = "/storage/emulated/0/Music/expanded.mp3",
            contentUriString = "content://media/external/audio/media/999888"
        )
        val resolveMethod = WidgetUpdateManager::class.java.getDeclaredMethod(
            "resolveLyricsWindow",
            Context::class.java,
            Song::class.java,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType
        ).apply { isAccessible = true }

        val syncedLyrics = com.example.data.model.Lyrics(
            songId = song.id,
            plainLyrics = "Line 0\nLine 1\nLine 2\nLine 3\nLine 4\nLine 5",
            syncedLyricsJson = """[
                {"timeMs":0,"text":"Line 0"},
                {"timeMs":10000,"text":"Line 1"},
                {"timeMs":20000,"text":"Line 2"},
                {"timeMs":30000,"text":"Line 3"},
                {"timeMs":40000,"text":"Line 4"},
                {"timeMs":50000,"text":"Line 5"}
            ]""",
            isCached = true,
            source = "Test Sync"
        )
        WidgetUpdateManager.syncLyricsFromApp(context, song.id, syncedLyrics)

        // At 25s, active line is Line 2 (index 2).
        // prev2 should be Line 0, prev should be Line 1, curr should be Line 2,
        // next should be Line 3, next2 should be Line 4, next3 should be Line 5.
        val window = resolveMethod.invoke(WidgetUpdateManager, context, song, 25_000L, 300_000L)!!
        val prev2Prop = window.javaClass.getDeclaredField("prev2Line").apply { isAccessible = true }
        val prevProp = window.javaClass.getDeclaredField("prevLine").apply { isAccessible = true }
        val currProp = window.javaClass.getDeclaredField("currLine").apply { isAccessible = true }
        val nextProp = window.javaClass.getDeclaredField("nextLine").apply { isAccessible = true }
        val next2Prop = window.javaClass.getDeclaredField("next2Line").apply { isAccessible = true }
        val next3Prop = window.javaClass.getDeclaredField("next3Line").apply { isAccessible = true }

        assertEquals("Line 0", prev2Prop.get(window))
        assertEquals("Line 1", prevProp.get(window))
        assertEquals("Line 2", currProp.get(window))
        assertEquals("Line 3", nextProp.get(window))
        assertEquals("Line 4", next2Prop.get(window))
        assertEquals("Line 5", next3Prop.get(window))
    }

    @Test
    fun testAdaptiveLyricsLayoutScalesAcrossShrunkStandardExpandedAndExtraExpandedSizes() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Verify widget_lyrics_info.xml prevents vertical shrinking below standard 2-row height (130dp)
        // while still allowing horizontal shrinking down to 180dp.
        val parser = context.resources.getXml(R.xml.widget_lyrics_info)
        var minHeightAttr = ""
        var minResizeHeightAttr = ""
        var minResizeWidthAttr = ""
        while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                for (i in 0 until parser.attributeCount) {
                    when (parser.getAttributeName(i)) {
                        "minHeight" -> minHeightAttr = parser.getAttributeValue(i)
                        "minResizeHeight" -> minResizeHeightAttr = parser.getAttributeValue(i)
                        "minResizeWidth" -> minResizeWidthAttr = parser.getAttributeValue(i)
                    }
                }
            }
        }
        assertTrue("minHeight must be 130dp (was $minHeightAttr)", minHeightAttr.startsWith("130"))
        assertTrue("minResizeHeight must be 130dp to prevent 1-row vertical shrinking (was $minResizeHeightAttr)", minResizeHeightAttr.startsWith("130"))
        assertTrue("minResizeWidth must remain 180dp for horizontal shrinking (was $minResizeWidthAttr)", minResizeWidthAttr.startsWith("180"))

        // 2. Any height input below 130dp is clamped to standard 2-row layout (2 prev + 1 curr + 2 next, centered)
        val clampedBelowMin = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 320,
            heightDp = 90,
            availablePrevLines = 6,
            availableNextLines = 6,
            density = 3.0f
        )
        assertEquals(2, clampedBelowMin.prevCount)
        assertEquals(2, clampedBelowMin.nextCount)
        assertTrue(clampedBelowMin.keepSymmetricCenter)

        // 3. Standard 4x2 (~145dp and ~173dp physical 2-row height): 2 prev + 1 curr + 2 next (5 lines, centered)
        for (stdH in listOf(145, 173)) {
            val standard = WidgetUpdateManager.computeAdaptiveLyricsLayout(
                widthDp = 320,
                heightDp = stdH,
                availablePrevLines = 6,
                availableNextLines = 6,
                density = 3.0f
            )
            assertEquals("Standard 4x2 ($stdH dp) must show 2 previous lines", 2, standard.prevCount)
            assertEquals("Standard 4x2 ($stdH dp) must show 2 upcoming lines", 2, standard.nextCount)
            assertTrue("Standard 4x2 ($stdH dp) must keep symmetric center", standard.keepSymmetricCenter)
        }

        // 4. Horizontally Shrunk 3x2 / 2x2 (~210dp width, ~145..173dp height): 2 prev + 1 curr + 2 next (centered)
        for (stdH in listOf(145, 173)) {
            val horizontallyShrunk = WidgetUpdateManager.computeAdaptiveLyricsLayout(
                widthDp = 210,
                heightDp = stdH,
                availablePrevLines = 6,
                availableNextLines = 6,
                density = 3.0f
            )
            assertEquals("Horizontally shrunk ($stdH dp) must show 2 previous lines", 2, horizontallyShrunk.prevCount)
            assertEquals("Horizontally shrunk ($stdH dp) must show 2 upcoming lines", 2, horizontallyShrunk.nextCount)
            assertTrue("Horizontally shrunk ($stdH dp) must keep symmetric center", horizontallyShrunk.keepSymmetricCenter)
        }

        // 5. Verify symmetric center slot reservation at song start (0 previous lines available)
        val startOfSongStandard = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 320,
            heightDp = 173,
            availablePrevLines = 0,
            availableNextLines = 6,
            density = 3.0f
        )
        assertEquals("At song start in standard size, nextCount must not rebalance to push curr off-center", 2, startOfSongStandard.nextCount)

        // 6. Expanded 4x3 (~190dp): strictly symmetric centered layout fitted to true stage height
        val tallExpanded = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 320,
            heightDp = 190,
            availablePrevLines = 6,
            availableNextLines = 6,
            density = 3.0f
        )
        assertTrue("Expanded 4x3 must keep current line vertically centered", tallExpanded.keepSymmetricCenter)
        assertEquals("Expanded 4x3 must balance previous and upcoming lines", tallExpanded.prevCount, tallExpanded.nextCount)
        assertEquals(tallExpanded.prevCount, tallExpanded.symmetricSlotCount)
        assertTrue("Expanded 4x3 must fit without vertical overflow (prev=${tallExpanded.prevCount})", tallExpanded.prevCount in 1..4)

        // 7. Extra-Expanded 4x4 (~210dp on launcher grid): symmetric centered layout without bottom clipping
        val extraExpanded4x4 = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 320,
            heightDp = 210,
            availablePrevLines = 6,
            availableNextLines = 6,
            density = 3.0f
        )
        assertTrue("Expanded 4x4 must keep current line vertically centered", extraExpanded4x4.keepSymmetricCenter)
        assertEquals("Expanded 4x4 must balance previous and upcoming lines", extraExpanded4x4.prevCount, extraExpanded4x4.nextCount)
        assertTrue("Expanded 4x4 must stay within stage height (prev=${extraExpanded4x4.prevCount})", extraExpanded4x4.prevCount in 2..5)
        assertTrue("Taller widget must show at least as many lines as 190dp", extraExpanded4x4.prevCount >= tallExpanded.prevCount)

        // 8. Expanded 250dp widget with 2-line Tamil lyrics stays centered with balanced symmetric slots
        val expandedTamil = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 320,
            heightDp = 250,
            availablePrevLines = 6,
            availableNextLines = 6,
            density = 3.0f,
            currLineText = "ஆனந்த யாழை மீட்டுகிறாய் அடி நெஞ்சில் வண்ணம் தீட்டுகிறாய்",
            actualWidgetHeightDp = 250,
            surroundingSampleText = "அதிசய மலர் இது"
        )
        assertTrue("Expanded Tamil widget must keep active line centered", expandedTamil.keepSymmetricCenter)
        assertEquals("Expanded Tamil widget must use symmetric prev/next counts", expandedTamil.prevCount, expandedTamil.nextCount)
        assertTrue("Expanded Tamil widget must cap side lines to avoid clipping above seekbar (prev=${expandedTamil.prevCount})", expandedTamil.prevCount in 1..3)
    }

    @Test
    fun testCompactHighFontScaleTamilLyricsWidgetAdaptsWithoutClipping() {
        val compactTamilSpec = WidgetUpdateManager.computeAdaptiveLyricsLayout(
            widthDp = 280,
            heightDp = 140,
            availablePrevLines = 6,
            availableNextLines = 6,
            density = 2.75f,
            fontScale = 1.40f,
            currLineText = "ஆனந்த யாழை மீட்டுகிறாய் அடி நெஞ்சில் வண்ணம் தீட்டுகிறாய்",
            actualWidgetHeightDp = 136
        )
        assertTrue("Widget text sizing must use dp units to shield against XL system font overflow", compactTamilSpec.useDpUnits)
        assertTrue(
            "Compact high-fontScale 2-line Tamil widget must reduce surrounding lines so active lyric never clips (prev=${compactTamilSpec.prevCount}, next=${compactTamilSpec.nextCount})",
            compactTamilSpec.prevCount <= 1 && compactTamilSpec.nextCount <= 1
        )
        assertTrue(
            "Active Tamil lyric size must stay readable yet bounded (was ${compactTamilSpec.currTextSizeSp})",
            compactTamilSpec.currTextSizeSp in 11.0f..15.0f
        )
    }

    @Test
    fun testBlueArtworkWithWarmRustShirtExtractsBlueNotBrown() {
        val bmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint()
        // 72% bright sky blue + blue city background (like Idhayaa artwork)
        paint.color = android.graphics.Color.rgb(176, 214, 236)
        canvas.drawRect(0f, 0f, 48f, 48f, paint)
        // 28% rust-orange/brown shirt + skin patch in center
        paint.color = android.graphics.Color.rgb(174, 92, 68)
        canvas.drawRect(14f, 14f, 34f, 38f, paint)

        val extracted = com.example.util.ArtworkColorExtractor.findProminentColor(bmp)
        bmp.recycle()
        assertNotNull(extracted)
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(extracted!!.toArgb(), hsv)
        assertTrue(
            "Dominant blue artwork with smaller rust-orange shirt must extract blue hue (175°..240°), got hue=${hsv[0]}",
            hsv[0] in 175f..240f
        )
    }
}


