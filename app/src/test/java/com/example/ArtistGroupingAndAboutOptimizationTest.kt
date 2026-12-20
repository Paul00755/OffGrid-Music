package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Song
import com.example.ui.screens.ArtistAboutScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.util.ArtistUtils
import com.example.util.AudioTagWriter
import com.example.util.OnlineArtistImageFetcher
import com.example.util.TagCleaner
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ArtistGroupingAndAboutOptimizationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private var mockServer: HttpServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ArtistUtils.clearAliasSnapshot()
        OnlineArtistImageFetcher.resetArtistCachesForTesting()
        context.getSharedPreferences("artist_about_cache", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("artist_images_cache", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        mockServer?.stop(0)
        mockServer = null
        ArtistUtils.clearAliasSnapshot()
        OnlineArtistImageFetcher.resetArtistCachesForTesting()
        context.getSharedPreferences("artist_about_cache", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("artist_images_cache", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun fakeSong(id: Long, title: String, artist: String, album: String = "Test Album"): Song {
        return Song(
            id = id,
            title = title,
            artist = artist,
            album = album,
            albumId = id * 10L,
            durationMs = 200_000L,
            path = "/storage/emulated/0/Music/$title.mp3",
            contentUriString = "content://media/external/audio/media/$id",
            artworkUri = null
        )
    }

    private fun startMockServer(handler: (HttpExchange) -> Unit): Int {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
        mockServer = server
        val port = server.address.port
        OnlineArtistImageFetcher.aboutEndpointsOverride = OnlineArtistImageFetcher.AboutApiEndpoints(
            wikipediaRestBaseUrl = "http://127.0.0.1:$port/wiki/rest/",
            wikipediaSearchApiUrl = "http://127.0.0.1:$port/wiki/api.php",
            deezerArtistSearchUrl = "http://127.0.0.1:$port/deezer/artist",
            itunesSearchUrl = "http://127.0.0.1:$port/itunes/search",
            connectTimeoutMs = 2500,
            readTimeoutMs = 2500
        )
        return port
    }

    private fun sendJson(exchange: HttpExchange, statusCode: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun queryParam(exchange: HttpExchange, name: String): String {
        val rawQuery = exchange.requestURI.rawQuery.orEmpty()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                if (key == name) {
                    return URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                }
            }
        }
        return ""
    }

    // =========================================================================
    // 1. Smart Artist Grouping & Canonical Matching Tests
    // =========================================================================

    @Test
    fun testInitialsPunctuationAndDiacriticsNormalizeAndGroupTogether() {
        assertEquals("ar rahman", ArtistUtils.normalizeArtistKey("A.R. Rahman"))
        assertEquals("ar rahman", ArtistUtils.normalizeArtistKey("A. R. Rahman"))
        assertEquals("ar rahman", ArtistUtils.normalizeArtistKey("AR Rahman"))
        assertEquals("ar rahman", ArtistUtils.normalizeArtistKey("A R Rahman"))
        assertEquals("beyonce", ArtistUtils.normalizeArtistKey("Beyoncé"))
        assertEquals("அனிருத்", ArtistUtils.normalizeArtistKey("அனிருத்"))

        val s1 = fakeSong(1L, "Kun Faya Kun", "A.R. Rahman")
        val s2 = fakeSong(2L, "Jai Ho", "AR Rahman")
        val s3 = fakeSong(3L, "Vande Mataram", "A R Rahman")
        val s4 = fakeSong(4L, "Halo", "Beyoncé")
        val s5 = fakeSong(5L, "Single Ladies", "Beyonce")

        val grouped = ArtistUtils.groupSongsByIndividualArtist(listOf(s1, s2, s3, s4, s5))
        assertEquals(2, grouped.size)

        val rahmanEntry = grouped.entries.first { it.key.contains("Rahman") }
        assertEquals(3, rahmanEntry.value.size)

        val beyonceEntry = grouped.entries.first { it.key.contains("Beyonc") }
        assertEquals(2, beyonceEntry.value.size)

        assertTrue(ArtistUtils.songMatchesArtist(s1.displayArtist, "AR Rahman"))
        assertTrue(ArtistUtils.songMatchesArtist(s2.displayArtist, "A.R. Rahman"))
        assertTrue(ArtistUtils.songMatchesArtist(s3.displayArtist, "A. R. Rahman"))
        assertTrue(ArtistUtils.songMatchesArtist(s4.displayArtist, "Beyonce"))
        assertTrue(ArtistUtils.songMatchesArtist(s5.displayArtist, "Beyoncé"))
    }

    @Test
    fun testAnirudhMononymAndTypoVariantsGroupMatchAndExcludeSelfCollaborators() {
        val s1 = fakeSong(1L, "Why This Kolaveri Di", "Anirudh")
        val s2 = fakeSong(2L, "Hukum", "Anirudh rachichander")
        val s3 = fakeSong(3L, "Arabic Kuthu", "Anirudh Ravichander, Jonita Gandhi")
        val s4 = fakeSong(4L, "Aaluma Doluma", "Anirudh, Yogi B")
        val s5 = fakeSong(5L, "Vaathi Coming", "Anirudh Ravichander")

        val grouped = ArtistUtils.groupSongsByIndividualArtist(listOf(s1, s2, s3, s4, s5))

        assertTrue(grouped.containsKey("Anirudh Ravichander"))
        assertFalse(grouped.containsKey("Anirudh"))
        assertFalse(grouped.containsKey("Anirudh rachichander"))
        assertEquals(5, grouped["Anirudh Ravichander"]?.size)
        assertEquals(1, grouped["Jonita Gandhi"]?.size)
        assertEquals(1, grouped["Yogi B"]?.size)

        // Opening "Anirudh Ravichander" or "Anirudh" must match all 5 variant tracks
        for (song in listOf(s1, s2, s3, s4, s5)) {
            assertTrue(
                "Expected ${song.displayArtist} to match Anirudh Ravichander",
                ArtistUtils.songMatchesArtist(song.displayArtist, "Anirudh Ravichander")
            )
            assertTrue(
                "Expected ${song.displayArtist} to match Anirudh",
                ArtistUtils.songMatchesArtist(song.displayArtist, "Anirudh")
            )
        }

        // Extract collaborators must NOT list "Anirudh" or "Anirudh rachichander"
        val collaborators = ArtistUtils.extractCollaborators(listOf(s1, s2, s3, s4, s5), "Anirudh Ravichander")
        assertEquals(listOf("Jonita Gandhi", "Yogi B"), collaborators)
    }

    @Test
    fun testSingleTokenMergesIntoUniqueTypoFullerClusterWhenCanonicalAbsent() {
        val s1 = fakeSong(1L, "Song A", "Anirudh")
        val s2 = fakeSong(2L, "Song B", "Anirudh rachichander")

        val grouped = ArtistUtils.groupSongsByIndividualArtist(listOf(s1, s2))
        assertEquals(1, grouped.size)
        assertEquals(2, grouped["Anirudh rachichander"]?.size)
        assertTrue(ArtistUtils.songMatchesArtist(s1.displayArtist, "Anirudh rachichander"))
        assertTrue(ArtistUtils.songMatchesArtist(s2.displayArtist, "Anirudh"))
    }

    @Test
    fun testAmbiguousFirstNamesAndUnrelatedMultiTokenArtistsStaySeparate() {
        val s1 = fakeSong(1L, "Track 1", "John Smith")
        val s2 = fakeSong(2L, "Track 2", "John Williams")
        val s3 = fakeSong(3L, "Track 3", "Michael")
        val s4 = fakeSong(4L, "Track 4", "Michael Jackson")
        val s5 = fakeSong(5L, "Track 5", "Michael Learns to Rock")
        val s6 = fakeSong(6L, "Track 6", "Prince")
        val s7 = fakeSong(7L, "Track 7", "Prince Royce")

        val grouped = ArtistUtils.groupSongsByIndividualArtist(listOf(s1, s2, s3, s4, s5, s6, s7))

        assertEquals(7, grouped.size)
        assertEquals(1, grouped["John Smith"]?.size)
        assertEquals(1, grouped["John Williams"]?.size)
        assertEquals(1, grouped["Michael"]?.size)
        assertEquals(1, grouped["Michael Jackson"]?.size)
        assertEquals(1, grouped["Michael Learns to Rock"]?.size)
        assertEquals(1, grouped["Prince"]?.size)
        assertEquals(1, grouped["Prince Royce"]?.size)

        assertFalse(ArtistUtils.songMatchesArtist("John Smith", "John Williams"))
        assertFalse(ArtistUtils.songMatchesArtist("Michael", "Michael Jackson"))
        assertFalse(ArtistUtils.songMatchesArtist("Michael Jackson", "Michael"))
        assertFalse(ArtistUtils.songMatchesArtist("Prince", "Prince Royce"))
        assertEquals(
            listOf("Michael Jackson"),
            ArtistUtils.extractCollaborators(listOf(fakeSong(8L, "Duet", "Michael, Michael Jackson")), "Michael")
        )
    }

    @Test
    fun testPureAliasHelpersAndCollaboratorVariantDeduplication() {
        val s1 = fakeSong(1L, "Song 1", "Anirudh Ravichander, A.R. Rahman")
        val s2 = fakeSong(2L, "Song 2", "Anirudh, AR Rahman")
        val s3 = fakeSong(3L, "Song 3", "Anirudh rachichander, Chinmayi")

        // Use pure computation without relying on @Volatile snapshot
        val grouping = ArtistUtils.groupSongsWithAliases(listOf(s1, s2, s3))
        ArtistUtils.clearAliasSnapshot()

        assertEquals(3, grouping.groupedSongs["Anirudh Ravichander"]?.size)
        assertEquals(2, grouping.groupedSongs["A.R. Rahman"]?.size)

        assertTrue(ArtistUtils.songMatchesArtist(s2.displayArtist, "Anirudh Ravichander", grouping.aliasToCanonical))
        assertTrue(ArtistUtils.songMatchesArtist(s3.displayArtist, "Anirudh Ravichander", grouping.aliasToCanonical))

        val collaborators = ArtistUtils.extractCollaborators(
            songs = listOf(s1, s2, s3),
            mainArtist = "Anirudh Ravichander",
            aliasMap = grouping.aliasToCanonical,
            canonicalDisplayMap = grouping.canonicalDisplayByKey
        )
        assertEquals(listOf("A.R. Rahman", "Chinmayi"), collaborators)

        // Existing splitArtists & primaryArtist behavior remains intact
        assertEquals(
            listOf("Anirudh Ravichander", "Jonita Gandhi", "Yogi B"),
            ArtistUtils.splitArtists("Anirudh Ravichander, Jonita Gandhi, feat. Yogi B")
        )
        assertEquals(
            listOf("A.R. Rahman", "Chinmayi", "Shashaa Tirupati"),
            ArtistUtils.splitArtists("A.R. Rahman, Chinmayi (feat. Shashaa Tirupati)")
        )
        assertEquals("Anirudh Ravichander", ArtistUtils.primaryArtist("Anirudh Ravichander, Jonita Gandhi"))
    }

    // =========================================================================
    // 2. Artist About Info Optimization & Mock HTTP Tests
    // =========================================================================

    @Test
    fun testAboutSourcesRunConcurrentlyAndMergeResults() = runBlocking {
        val allThreeStartedLatch = CountDownLatch(3)
        val sawConcurrentOverlap = AtomicInteger(0)

        startMockServer { exchange ->
            val path = exchange.requestURI.path
            when {
                path.startsWith("/wiki/rest/") -> {
                    allThreeStartedLatch.countDown()
                    if (allThreeStartedLatch.await(1200, TimeUnit.MILLISECONDS)) {
                        sawConcurrentOverlap.incrementAndGet()
                    }
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "A. R. Rahman")
                        put("description", "Indian music composer and singer")
                        put("extract", "Allah Rakha Rahman is an Indian music director, composer, and playback singer.")
                        put("originalimage", JSONObject().put("source", "https://example.org/wiki_rahman.jpg"))
                        put("content_urls", JSONObject().put("mobile", JSONObject().put("page", "https://en.wikipedia.org/wiki/A._R._Rahman")))
                    }
                    sendJson(exchange, 200, json.toString())
                }
                path.startsWith("/deezer/artist") -> {
                    allThreeStartedLatch.countDown()
                    if (allThreeStartedLatch.await(1200, TimeUnit.MILLISECONDS)) {
                        sawConcurrentOverlap.incrementAndGet()
                    }
                    val data = JSONArray().put(
                        JSONObject().apply {
                            put("name", "A.R. Rahman")
                            put("nb_fan", 2_500_000L)
                            put("nb_album", 140)
                            put("picture_xl", "https://example.org/deezer_rahman.jpg")
                        }
                    )
                    sendJson(exchange, 200, JSONObject().put("data", data).toString())
                }
                path.startsWith("/itunes/search") -> {
                    allThreeStartedLatch.countDown()
                    if (allThreeStartedLatch.await(1200, TimeUnit.MILLISECONDS)) {
                        sawConcurrentOverlap.incrementAndGet()
                    }
                    val results = JSONArray().put(
                        JSONObject().apply {
                            put("artistName", "A.R. Rahman")
                            put("primaryGenreName", "Soundtrack")
                        }
                    )
                    sendJson(exchange, 200, JSONObject().put("results", results).toString())
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        val info = OnlineArtistImageFetcher.getArtistAboutInfo(context, "AR Rahman")
        assertNotNull(info)
        assertEquals("All 3 endpoints must run concurrently", 3, sawConcurrentOverlap.get())
        assertEquals("A. R. Rahman", info!!.artistName)
        assertTrue(info.summary.contains("music director"))
        assertEquals("https://example.org/deezer_rahman.jpg", info.imageUrl)
        assertEquals("https://en.wikipedia.org/wiki/A._R._Rahman", info.sourceUrl)
        assertEquals(2_500_000L, info.fanCount)
        assertEquals(140, info.albumCount)
        assertEquals(listOf("Soundtrack"), info.genres)
        assertFalse(info.isFallbackSummary)
    }

    @Test
    fun testWikipediaSearchApiFallbackResolvesTypoWithoutSequentialSuffixProbes() = runBlocking {
        val requestedPaths = Collections.synchronizedList(mutableListOf<String>())

        startMockServer { exchange ->
            val path = exchange.requestURI.path
            requestedPaths.add(path)
            when {
                path == "/wiki/rest/Anirudh_Ravichander" -> {
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "Anirudh Ravichander")
                        put("description", "Indian composer and playback singer")
                        put("extract", "Anirudh Ravichander is an Indian music director known for his film score compositions.")
                        put("content_urls", JSONObject().put("mobile", JSONObject().put("page", "https://en.wikipedia.org/wiki/Anirudh_Ravichander")))
                    }
                    sendJson(exchange, 200, json.toString())
                }
                path.startsWith("/wiki/rest/") -> sendJson(exchange, 404, "{}")
                path == "/wiki/api.php" -> {
                    val searchArr = JSONArray()
                        .put(
                            JSONObject().apply {
                                put("title", "Anirudh Pisharody")
                                put("snippet", "Anirudh Pisharody is an American actor known for television.")
                            }
                        )
                        .put(
                            JSONObject().apply {
                                put("title", "Anirudh Ravichander")
                                put("snippet", "Indian <span>music director</span> and playback singer.")
                            }
                        )
                    sendJson(exchange, 200, JSONObject().put("query", JSONObject().put("search", searchArr)).toString())
                }
                path == "/deezer/artist" -> {
                    val q = queryParam(exchange, "q")
                    if (q.equals("Anirudh Ravichander", ignoreCase = true)) {
                        val data = JSONArray().put(
                            JSONObject().apply {
                                put("name", "Anirudh Ravichander")
                                put("nb_fan", 950_000L)
                                put("nb_album", 62)
                                put("picture_xl", "https://example.org/anirudh.jpg")
                            }
                        )
                        sendJson(exchange, 200, JSONObject().put("data", data).toString())
                    } else {
                        sendJson(exchange, 200, JSONObject().put("data", JSONArray()).toString())
                    }
                }
                path == "/itunes/search" -> {
                    sendJson(exchange, 200, JSONObject().put("results", JSONArray()).toString())
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        val info = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Anirudh rachichander")
        assertNotNull(info)
        assertEquals("Anirudh Ravichander", info!!.artistName)
        assertTrue(info.summary.contains("film score"))
        assertEquals("https://example.org/anirudh.jpg", info.imageUrl)
        assertEquals(950_000L, info.fanCount)
        assertFalse(info.isFallbackSummary)

        // Ensure old sequential suffix probes (musician/singer/band/composer) were NOT issued
        assertFalse(requestedPaths.any { it.contains("musician") || it.contains("singer") || it.contains("band") || it.contains("composer") })
        assertTrue(requestedPaths.contains("/wiki/api.php"))
        assertTrue(requestedPaths.contains("/wiki/rest/Anirudh_Ravichander"))
    }

    @Test
    fun testDeezerCanonicalNameFallbackResolvesWikipediaForMononym() = runBlocking {
        startMockServer { exchange ->
            val path = exchange.requestURI.path
            when {
                path == "/wiki/rest/Anirudh" -> {
                    sendJson(exchange, 200, JSONObject().put("type", "disambiguation").toString())
                }
                path == "/wiki/rest/Anirudh_Ravichander" -> {
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "Anirudh Ravichander")
                        put("description", "Indian composer")
                        put("extract", "Anirudh Ravichander is an Indian playback singer and film score composer.")
                    }
                    sendJson(exchange, 200, json.toString())
                }
                path == "/wiki/api.php" -> {
                    // Simulate Wikipedia Search API missing the mononym directly
                    sendJson(exchange, 200, JSONObject().put("query", JSONObject().put("search", JSONArray())).toString())
                }
                path == "/deezer/artist" -> {
                    val data = JSONArray().put(
                        JSONObject().apply {
                            put("name", "Anirudh Ravichander")
                            put("nb_fan", 800_000L)
                            put("nb_album", 50)
                            put("picture_xl", "https://example.org/anirudh_dz.jpg")
                        }
                    )
                    sendJson(exchange, 200, JSONObject().put("data", data).toString())
                }
                path == "/itunes/search" -> {
                    sendJson(exchange, 200, JSONObject().put("results", JSONArray()).toString())
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        val info = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Anirudh")
        assertNotNull(info)
        assertEquals("Anirudh Ravichander", info!!.artistName)
        assertTrue(info.summary.contains("playback singer"))
        assertEquals("https://example.org/anirudh_dz.jpg", info.imageUrl)
        assertFalse(info.isFallbackSummary)
    }

    @Test
    fun testInFlightDeduplicationSharesSingleFetchAcrossNormalizedVariants() = runBlocking {
        val wikiCalls = AtomicInteger(0)
        val deezerCalls = AtomicInteger(0)
        val itunesCalls = AtomicInteger(0)

        startMockServer { exchange ->
            Thread.sleep(120)
            when (exchange.requestURI.path) {
                "/wiki/rest/A.R._Rahman", "/wiki/rest/AR_Rahman", "/wiki/rest/A_R_Rahman" -> {
                    wikiCalls.incrementAndGet()
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "A. R. Rahman")
                        put("description", "Indian composer")
                        put("extract", "A. R. Rahman is an Indian music composer and playback singer.")
                    }
                    sendJson(exchange, 200, json.toString())
                }
                "/deezer/artist" -> {
                    deezerCalls.incrementAndGet()
                    sendJson(exchange, 200, JSONObject().put("data", JSONArray()).toString())
                }
                "/itunes/search" -> {
                    itunesCalls.incrementAndGet()
                    sendJson(exchange, 200, JSONObject().put("results", JSONArray()).toString())
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        val results = listOf(
            async { OnlineArtistImageFetcher.getArtistAboutInfo(context, "A.R. Rahman") },
            async { OnlineArtistImageFetcher.getArtistAboutInfo(context, "AR Rahman") },
            async { OnlineArtistImageFetcher.getArtistAboutInfo(context, "A R Rahman") }
        ).awaitAll()

        assertEquals(3, results.count { it != null && it.summary.contains("music composer") })
        assertEquals(1, wikiCalls.get())
        assertEquals(1, deezerCalls.get())
        assertEquals(1, itunesCalls.get())
    }

    @Test
    fun testFallbackSummaryNotPersistedAndRecoversAutomaticallyOnline() = runBlocking {
        val onlineEnabled = AtomicReference(false)

        startMockServer { exchange ->
            if (!onlineEnabled.get()) {
                sendJson(exchange, 500, "{}")
                return@startMockServer
            }
            when (exchange.requestURI.path) {
                "/wiki/rest/Yuvan_Shankar_Raja" -> {
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "Yuvan Shankar Raja")
                        put("description", "Indian composer")
                        put("extract", "Yuvan Shankar Raja is an Indian composer and playback singer.")
                    }
                    sendJson(exchange, 200, json.toString())
                }
                "/deezer/artist", "/itunes/search" -> {
                    sendJson(exchange, 200, JSONObject().put("data", JSONArray()).put("results", JSONArray()).toString())
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        // 1. Offline attempt produces fallback summary but does NOT persist it to artist_about_cache
        val offlineInfo = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Yuvan Shankar Raja")
        assertNotNull(offlineInfo)
        assertTrue(offlineInfo!!.isFallbackSummary)
        assertTrue(offlineInfo.summary.contains("is a featured artist in your music library"))

        val prefs = context.getSharedPreferences("artist_about_cache", Context.MODE_PRIVATE)
        assertTrue("Fallback placeholder must never be persisted to prefs", prefs.all.isEmpty())

        // Also seed a legacy poisoned fallback cache entry to verify cleanup & recovery
        val poisonedJson = JSONObject().apply {
            put("artistName", "Yuvan Shankar Raja")
            put("summary", "Yuvan Shankar Raja is a featured artist in your music library.")
        }.toString()
        prefs.edit().putString("yuvan shankar raja", poisonedJson).commit()

        // 2. Now network comes back online -> regular call (forceRefresh = false) fetches real bio automatically
        onlineEnabled.set(true)
        val onlineInfo = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Yuvan Shankar Raja", forceRefresh = false)
        assertNotNull(onlineInfo)
        assertFalse(onlineInfo!!.isFallbackSummary)
        assertTrue(onlineInfo.summary.contains("playback singer"))
        assertTrue("Real online bio must be persisted to prefs", prefs.contains("yuvan shankar raja"))
    }

    @Test
    fun testForceRefreshBypassesCacheAndScreenRefreshButtonFetchesFreshBio() {
        val bioVersion = AtomicReference("Initial online bio version 1 for Anirudh Ravichander.")

        startMockServer { exchange ->
            when (exchange.requestURI.path) {
                "/wiki/rest/Anirudh_Ravichander" -> {
                    val json = JSONObject().apply {
                        put("type", "standard")
                        put("title", "Anirudh Ravichander")
                        put("description", "Indian music director")
                        put("extract", bioVersion.get())
                    }
                    sendJson(exchange, 200, json.toString())
                }
                "/deezer/artist" -> sendJson(exchange, 200, JSONObject().put("data", JSONArray()).toString())
                "/itunes/search" -> sendJson(exchange, 200, JSONObject().put("results", JSONArray()).toString())
                else -> sendJson(exchange, 404, "{}")
            }
        }

        // Direct API check: cached vs forceRefresh
        runBlocking {
            val first = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Anirudh Ravichander")
            assertEquals("Initial online bio version 1 for Anirudh Ravichander.", first?.summary)

            bioVersion.set("Updated online bio version 2 for Anirudh Ravichander.")
            val cached = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Anirudh Ravichander", forceRefresh = false)
            assertEquals("Initial online bio version 1 for Anirudh Ravichander.", cached?.summary)

            val refreshed = OnlineArtistImageFetcher.getArtistAboutInfo(context, "Anirudh Ravichander", forceRefresh = true)
            assertEquals("Updated online bio version 2 for Anirudh Ravichander.", refreshed?.summary)
        }

        // Compose ArtistAboutScreen test: verify Refresh button passes forceRefresh = true
        composeTestRule.setContent {
            MyApplicationTheme {
                ArtistAboutScreen(
                    artistName = "Anirudh Ravichander",
                    artistSongs = listOf(fakeSong(10L, "Hukum", "Anirudh Ravichander")),
                    onBackClick = {},
                    onOpenAlbum = { _, _ -> },
                    onOpenArtist = {}
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodesWithText("Updated online bio version 2 for Anirudh Ravichander.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Updated online bio version 2 for Anirudh Ravichander.").assertIsDisplayed()

        bioVersion.set("Refreshed via screen button bio version 3 for Anirudh Ravichander.")
        composeTestRule.onNodeWithTag("artist_about_refresh_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodesWithText("Refreshed via screen button bio version 3 for Anirudh Ravichander.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule
            .onNodeWithText("Refreshed via screen button bio version 3 for Anirudh Ravichander.")
            .assertIsDisplayed()
    }

    @Test
    fun testIsValidArtworkMatchPreserved() {
        assertTrue(
            OnlineArtistImageFetcher.isValidArtworkMatch(
                requestedTitle = "Mayakkama Kalakkama",
                requestedArtist = "Dhanush, Anirudh Ravichander",
                requestedAlbum = "Thiruchitrambalam",
                candidateTitle = "Mayakkama Kalakkama (From \"Thiruchitrambalam\")",
                candidateArtist = "Anirudh Ravichander & Dhanush",
                candidateAlbum = "Thiruchitrambalam (Original Motion Picture Soundtrack)"
            )
        )
        assertFalse(
            OnlineArtistImageFetcher.isValidArtworkMatch(
                requestedTitle = "Summertime Sadness",
                requestedArtist = "Lana Del Rey",
                requestedAlbum = "Born to Die",
                candidateTitle = "Summertime Sadness",
                candidateArtist = "Random Cover Band XYZ",
                candidateAlbum = "Tribute Hits"
            )
        )
    }

    @Test
    fun testTagCleanerAndDisplayArtistStripMasstamilanWithoutBracketsOrDots() {
        assertEquals("Anirudh Ravichander", TagCleaner.cleanArtist("Anirudh Ravichander -Masstamilan"))
        assertEquals("Anirudh Ravichander", TagCleaner.cleanArtist("Anirudh Ravichander - MassTamilan"))
        assertEquals(
            "Anirudh Ravichander, Jonita Gandhi",
            TagCleaner.cleanArtist("Anirudh Ravichander -Masstamilan, Jonita Gandhi - StarMusiQ")
        )
        assertEquals("A.R. Rahman", TagCleaner.cleanArtist("A.R. Rahman - MassTamilan"))
        assertEquals("S.P. Balasubrahmanyam", TagCleaner.cleanArtist("S.P. Balasubrahmanyam"))

        val autoSong = songWith(1L, "Hukum", "Anirudh Ravichander -Masstamilan")
        assertEquals("Anirudh Ravichander", autoSong.displayArtist)

        val manualSong = autoSong.copy(isManuallyEdited = true)
        assertEquals("Anirudh Ravichander -Masstamilan", manualSong.displayArtist)
    }

    @Test
    fun testGroupingMergesMasstamilanAndSpbAcronymsAndArrVariants() {
        val songs = listOf(
            songWith(1L, "Track 1", "Anirudh"),
            songWith(2L, "Track 2", "Anirudh Ravichander"),
            songWith(3L, "Track 3", "Anirudh Ravichander -Masstamilan"),
            songWith(4L, "Track 4", "S.P.B"),
            songWith(5L, "Track 5", "SPB"),
            songWith(6L, "Track 6", "S.P. Balasubramaniyan"),
            songWith(7L, "Track 7", "S.P. Balasubrahmanyam"),
            songWith(8L, "Track 8", "A.R Rahman"),
            songWith(9L, "Track 9", "AR Rahman"),
            songWith(10L, "Track 10", "A.R. Rahman - MassTamilan")
        )
        val result = ArtistUtils.groupSongsWithAliases(songs)
        assertEquals("Expected exactly 3 canonical artist clusters, got ${result.groupedSongs.keys}", 3, result.groupedSongs.size)

        val anirudhEntry = result.groupedSongs.entries.first { it.key.contains("Anirudh", ignoreCase = true) }
        assertEquals("Anirudh Ravichander", anirudhEntry.key)
        assertEquals(3, anirudhEntry.value.size)

        val spbEntry = result.groupedSongs.entries.first { it.key.contains("Balasubra", ignoreCase = true) }
        assertEquals(4, spbEntry.value.size)

        val arrEntry = result.groupedSongs.entries.first { it.key.contains("Rahman", ignoreCase = true) }
        assertEquals(3, arrEntry.value.size)

        // Multi-artist tag normalization saves clean canonical names
        val resolvedCollab = ArtistUtils.resolveCanonicalArtistTag(
            rawArtist = "SPB, Anirudh Ravichander -Masstamilan",
            aliasMap = result.aliasToCanonical,
            canonicalDisplayMap = result.canonicalDisplayByKey
        )
        assertTrue(resolvedCollab.contains("Balasubra", ignoreCase = true))
        assertTrue(resolvedCollab.contains("Anirudh Ravichander", ignoreCase = true))
        assertFalse(resolvedCollab.contains("Masstamilan", ignoreCase = true))
    }

    @Test
    fun testNeedsLocalSongNameSyncDetectsDirtyOrNonCanonicalArtist() {
        val song = songWith(11L, "Munbe Vaa", "AR Rahman -Masstamilan")
        assertTrue(
            AudioTagWriter.needsLocalSongNameSync(
                song = song,
                context = context,
                targetArtistOverride = "A.R. Rahman"
            )
        )
    }

    private fun songWith(id: Long, title: String, artist: String): Song = Song(
        id = id,
        title = title,
        artist = artist,
        album = "Test Album",
        durationMs = 180_000L,
        path = "/music/$title.mp3",
        contentUriString = "file:///music/$title.mp3"
    )
}
