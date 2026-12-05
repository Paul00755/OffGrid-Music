package com.example.cast

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Song
import com.example.ui.components.CastDeviceSheet
import com.example.ui.theme.MyApplicationTheme
import com.example.util.AudioDeviceType
import com.example.util.AudioRouteInfo
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.google.android.gms.cast.MediaStatus
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CastFeatureTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun localCastMediaServerServesAudioRangeLyricsVttAndCorsPreflight() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val tempAudio1 = File.createTempFile("offgrid_cast_test_1_", ".mp3")
        val tempAudio2 = File.createTempFile("offgrid_cast_test_2_", ".mp3")
        val payload1 = ByteArray(1024) { (it % 251).toByte() }
        val payload2 = ByteArray(512) { ((it * 3) % 239).toByte() }
        tempAudio1.writeBytes(payload1)
        tempAudio2.writeBytes(payload2)

        val server = LocalCastMediaServer(context)
        val httpActivityCount = AtomicInteger(0)
        server.onClientHttpActivity = { httpActivityCount.incrementAndGet() }
        try {
            val song1 = Song(
                id = 42L,
                title = "Midnight Echo",
                artist = "OffGrid Band",
                album = "Live Session",
                durationMs = 180_000L,
                path = tempAudio1.absolutePath,
                contentUriString = ""
            )
            val song2 = Song(
                id = 43L,
                title = "Next Horizon",
                artist = "OffGrid Band",
                album = "Live Session",
                durationMs = 200_000L,
                path = tempAudio2.absolutePath,
                contentUriString = ""
            )

            val vtt = LocalCastMediaServer.buildWebVttFromLyrics(
                syncedLines = listOf(
                    1_500L to "First line of lyrics",
                    5_250L to "Second line of lyrics"
                ),
                songDurationMs = song1.durationMs,
                syncOffsetMs = 200L
            )
            assertNotNull(vtt)
            assertTrue(vtt!!.startsWith("WEBVTT"))
            assertTrue(vtt.contains("00:00:01.700 --> 00:00:05.390"))
            assertTrue(vtt.contains("First line of lyrics"))

            val urls1 = server.prepareMediaForSong(song1, "127.0.0.1", vtt)
            val urls2 = server.prepareMediaForSong(song2, "127.0.0.1", null)
            assertNotNull(urls1)
            assertNotNull(urls2)
            assertEquals("audio/mpeg", urls1!!.mimeType)
            assertEquals(1024L, urls1.fileSizeBytes)
            assertTrue(urls1.hasSyncedLyrics)
            assertNotNull(urls1.lyricsVttUrl)

            val client = OkHttpClient()

            // 1. Full GET for song 1 still works even after pre-queuing song 2
            client.newCall(Request.Builder().url(urls1.streamUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("bytes", resp.header("Accept-Ranges"))
                assertEquals("*", resp.header("Access-Control-Allow-Origin"))
                assertArrayEquals(payload1, resp.body?.bytes())
            }

            // 2. Pre-queued song 2 is also authorized simultaneously
            client.newCall(Request.Builder().url(urls2!!.streamUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertArrayEquals(payload2, resp.body?.bytes())
            }

            // 3. Partial Range request (206) for TV seek support
            val rangeReq = Request.Builder()
                .url(urls1.streamUrl)
                .header("Range", "bytes=100-199")
                .get()
                .build()
            client.newCall(rangeReq).execute().use { resp ->
                assertEquals(206, resp.code)
                assertEquals("bytes 100-199/1024", resp.header("Content-Range"))
                assertArrayEquals(payload1.copyOfRange(100, 200), resp.body?.bytes())
            }

            // 4. WebVTT lyrics GET + OPTIONS CORS preflight
            client.newCall(Request.Builder().url(urls1.lyricsVttUrl!!).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("*", resp.header("Access-Control-Allow-Origin"))
                assertTrue(resp.header("Content-Type").orEmpty().contains("text/vtt"))
                assertTrue(resp.body?.string().orEmpty().contains("First line of lyrics"))
            }
            client.newCall(Request.Builder().url(urls1.lyricsVttUrl!!).method("OPTIONS", null).build()).execute().use { resp ->
                assertEquals(204, resp.code)
                assertEquals("*", resp.header("Access-Control-Allow-Origin"))
            }

            // 5. Invalid token must be rejected with 403
            val badTokenUrl = "http://127.0.0.1:${server.port}/stream/invalid_token/42.mp3"
            client.newCall(Request.Builder().url(badTokenUrl).get().build()).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            // 6. Re-preparing an already-played song generates a brand-new cache-busting URL nonce
            val urls1Replay = server.prepareMediaForSong(song1, "127.0.0.1", vtt, resetHlsSession = true)
            assertNotNull(urls1Replay)
            assertTrue(
                "Replaying an already-played song must emit a fresh unique stream URL",
                urls1.streamUrl != urls1Replay!!.streamUrl
            )
            client.newCall(Request.Builder().url(urls1Replay.streamUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertArrayEquals(payload1, resp.body?.bytes())
            }

            // Valid TV requests must fire HTTP activity callback for fast TV liveness tracking
            assertTrue("Expected onClientHttpActivity callbacks on valid requests", httpActivityCount.get() >= 5)
        } finally {
            server.stop()
            tempAudio1.delete()
            tempAudio2.delete()
        }
    }

    @Test
    fun dlnaEngineParsesSmartTvXmlAndUpnpTime() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val engine = DlnaCastEngine(context)
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>Living Room Samsung QLED</friendlyName>
                <manufacturer>Samsung Electronics</manufacturer>
                <modelName>QN65Q80</modelName>
                <UDN>uuid:12345678-abcd-ef00-1234-56789abcdef0</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/upnp/control/RenderingControl1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val device = engine.parseDeviceDescriptionXml("http://192.168.1.50:9197/dmr", xml)
        assertNotNull(device)
        assertEquals("Living Room Samsung QLED", device!!.name)
        assertEquals(CastProtocol.DLNA_UPNP, device.protocol)
        assertEquals(CastDeviceKind.TV, device.kind)
        assertEquals("http://192.168.1.50:9197/upnp/control/AVTransport1", device.dlnaAvTransportUrl)
        assertEquals("http://192.168.1.50:9197/upnp/control/RenderingControl1", device.dlnaRenderingControlUrl)

        assertEquals("01:02:03", DlnaCastEngine.formatUpnpTime(3_723_000L))
        assertEquals(3_723_000L, DlnaCastEngine.parseUpnpTimeMs("01:02:03"))
    }

    @Test
    fun castDeviceSheetOpensSimplifiedHowItWorksGuideAndConnects() {
        val sampleTv = CastDevice(
            id = "gcast_living_room",
            name = "Living Room Google TV",
            subtitle = "Chromecast / Google TV",
            protocol = CastProtocol.GOOGLE_CAST,
            kind = CastDeviceKind.TV,
            mediaRouteId = "route_1"
        )
        val state = CastSessionState(
            discoveredDevices = listOf(sampleTv),
            isWifiConnected = true,
            localIpAddress = "192.168.1.25"
        )

        var selectedDevice: CastDevice? = null

        composeTestRule.setContent {
            MyApplicationTheme {
                CastDeviceSheet(
                    castState = state,
                    currentSong = null,
                    audioRouteInfo = AudioRouteInfo("Phone speaker", AudioDeviceType.SPEAKER, Icons.AutoMirrored.Filled.VolumeUp),
                    availableAudioDevices = emptyList(),
                    onStartScan = {},
                    onStopScan = {},
                    onSelectCastDevice = { selectedDevice = it },
                    onDisconnectCast = {},
                    onToggleRemotePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekRemote = {},
                    onSetRemoteVolume = {},
                    onToggleTvLyrics = {},
                    onQuickPlayOnCast = {},
                    onSelectAudioDevice = {},
                    onLaunchSystemCast = {},
                    onOpenWifiSettings = {},
                    onOpenBluetoothSettings = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Cast to TV & Devices").assertExists()
        composeTestRule.onNodeWithText("Living Room Google TV").assertExists()
        composeTestRule.onNodeWithTag("btn_how_to_connect_help").assertExists()

        // Tap "How it works" and verify simple 3-step guide renders
        composeTestRule.onNodeWithTag("btn_how_to_connect_help").performClick()
        composeTestRule.onNodeWithText("How should I connect?").assertExists()
        composeTestRule.onNodeWithText("Join the same Wi-Fi").assertExists()
        composeTestRule.onNodeWithText("Tap your TV in the list").assertExists()
        composeTestRule.onNodeWithText("Control from anywhere").assertExists()
        composeTestRule.onNodeWithTag("btn_cast_guide_rescan").assertExists()

        // Go back to Devices and verify tapping TV triggers connection callback
        composeTestRule.onNodeWithTag("btn_cast_guide_back").performClick()
        composeTestRule.onNodeWithTag("cast_device_gcast_living_room").performClick()
        assertTrue(selectedDevice?.id == sampleTv.id)
    }

    @Test
    fun castManagerIdleLifecycleAndReleaseAreSafeWithoutPlayServices() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = CastManager(context)
        try {
            assertEquals(CastConnectionState.IDLE, manager.sessionState.value.connectionState)
            assertEquals(false, manager.isCastingRemote)
            assertEquals(false, manager.isCastingOrConnecting)
            manager.refreshNetworkState()
            manager.stopDiscovery()
            manager.setTvLyricsEnabled(false)
            manager.adjustRemoteVolume(0.05f)
            manager.disconnect()
            assertEquals(CastConnectionState.IDLE, manager.sessionState.value.connectionState)
        } finally {
            manager.release()
        }
    }

    @Test
    fun mpegTsMuxerProducesAlignedValidPacketsAndAdtsHeaders() {
        val muxer = MpegTsMuxer()
        muxer.writePatAndPmt()

        // Synthetic Annex-B SPS + PPS + IDR frame
        val spsPps = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E,
            0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte()
        )
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21, 0x43)
        muxer.writeVideoFrame(idr, pts90k = 90_000L, isKeyframe = true, spsPpsAnnexB = spsPps)

        // Synthetic ADTS-wrapped AAC-LC frame
        val rawAac = ByteArray(120) { (it + 1).toByte() }
        val adts = MpegTsMuxer.wrapAacWithAdtsHeader(rawAac, sampleRate = 44_100, channelCount = 2)
        assertEquals(127, adts.size)
        assertEquals(0xFF.toByte(), adts[0])
        assertEquals(0xF1.toByte(), adts[1])
        muxer.writeAudioAdtsChunk(adts, pts90k = 90_000L)

        val tsBytes = muxer.toByteArray()
        assertTrue(tsBytes.isNotEmpty())
        assertEquals("TS output must be a multiple of 188 bytes", 0, tsBytes.size % MpegTsMuxer.TS_PACKET_SIZE)
        assertTrue(tsBytes.size >= 4 * MpegTsMuxer.TS_PACKET_SIZE)

        // Every 188-byte packet must begin with MPEG-TS sync byte 0x47
        for (offset in tsBytes.indices step MpegTsMuxer.TS_PACKET_SIZE) {
            assertEquals("Sync byte mismatch at packet ${offset / 188}", 0x47.toByte(), tsBytes[offset])
        }

        // First packet PID must be PAT (0x0000), second packet PID must be PMT (0x1000)
        val pid0 = ((tsBytes[1].toInt() and 0x1F) shl 8) or (tsBytes[2].toInt() and 0xFF)
        val pid1 = ((tsBytes[189].toInt() and 0x1F) shl 8) or (tsBytes[190].toInt() and 0xFF)
        assertEquals(MpegTsMuxer.PID_PAT, pid0)
        assertEquals(MpegTsMuxer.PID_PMT, pid1)

        // AVCC length-prefixed NAL conversion to Annex-B
        val avcc = byteArrayOf(0, 0, 0, 3, 0x65, 0x11, 0x22)
        val converted = MpegTsMuxer.ensureAnnexB(avcc)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22), converted)
    }

    @Test
    fun castHlsStreamerGeneratesVodPlaylistAndMatchesTamilSyncedLyricsWithOffset() {
        val m3u8 = CastHlsStreamer.buildVodPlaylistM3u8(durationMs = 10_500L)
        assertTrue(m3u8.startsWith("#EXTM3U"))
        assertTrue(m3u8.contains("#EXT-X-PLAYLIST-TYPE:VOD"))
        assertTrue(m3u8.contains("#EXTINF:2.000,\nseg_0.ts"))
        assertTrue(m3u8.contains("#EXTINF:2.000,\nseg_4.ts"))
        assertTrue(m3u8.contains("#EXTINF:0.500,\nseg_5.ts"))
        assertTrue(m3u8.trimEnd().endsWith("#EXT-X-ENDLIST"))

        // Verify seek target segment indexing with 2-second HLS segments
        assertEquals(0, CastHlsStreamer.segmentIndexForPositionMs(0L, segmentCount = 60))
        assertEquals(0, CastHlsStreamer.segmentIndexForPositionMs(1_999L, segmentCount = 60))
        assertEquals(1, CastHlsStreamer.segmentIndexForPositionMs(2_000L, segmentCount = 60))
        assertEquals(30, CastHlsStreamer.segmentIndexForPositionMs(60_500L, segmentCount = 60))
        assertEquals(59, CastHlsStreamer.segmentIndexForPositionMs(999_000L, segmentCount = 60))

        val tamilLyrics = listOf(
            10_000L to "சிறுக்கி சீனிகட்டி சிணுங்கி சிங்காரி",
            15_000L to "மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி",
            20_000L to "அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி"
        )

        // Before first line
        val (beforeCur, beforeNext) = CastHlsStreamer.findActiveAndNextLyric(tamilLyrics, 5_000L, 0L)
        assertEquals(null, beforeCur)
        assertEquals("சிறுக்கி சீனிகட்டி சிணுங்கி சிங்காரி", beforeNext)

        // Active line + next preview
        val (midCur, midNext) = CastHlsStreamer.findActiveAndNextLyric(tamilLyrics, 16_000L, 0L)
        assertEquals("மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி", midCur)
        assertEquals("அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி", midNext)

        // Positive sync offset matches NowPlayingScreen (advances lyrics earlier)
        val (offsetCur, offsetNext) = CastHlsStreamer.findActiveAndNextLyric(tamilLyrics, 14_500L, 1_000L)
        assertEquals("மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி", offsetCur)
        assertEquals("அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி", offsetNext)
    }

    @Test
    fun castTvFrameRendererDraws720pFrameWithTamilLyricsAndProducesI420Planes() {
        val song = Song(
            id = 99L,
            title = "Siriki",
            artist = "Senthil Ganesh, Ramaniammal",
            album = "Kaappaan",
            durationMs = 282_000L,
            path = "",
            contentUriString = ""
        )
        val renderer = CastTvFrameRenderer(song = song, artworkBytes = null)
        try {
            renderer.renderFrameToYuv(
                positionMs = 134_000L,
                durationMs = song.durationMs,
                currentLyricLine = "மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி",
                nextLyricLine = "அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி",
                showLyrics = true
            )
            assertEquals(CastTvFrameRenderer.VIDEO_WIDTH * CastTvFrameRenderer.VIDEO_HEIGHT, renderer.yPlane.size)
            assertEquals((CastTvFrameRenderer.VIDEO_WIDTH / 2) * (CastTvFrameRenderer.VIDEO_HEIGHT / 2), renderer.uPlane.size)
            assertEquals((CastTvFrameRenderer.VIDEO_WIDTH / 2) * (CastTvFrameRenderer.VIDEO_HEIGHT / 2), renderer.vPlane.size)
            // Verify incremental redraw also succeeds without throwing
            renderer.renderFrameToYuv(
                positionMs = 135_000L,
                durationMs = song.durationMs,
                currentLyricLine = "மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி",
                nextLyricLine = "அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி",
                showLyrics = true
            )
            // Verify toggling lyrics off succeeds cleanly
            renderer.renderFrameToYuv(
                positionMs = 136_000L,
                durationMs = song.durationMs,
                currentLyricLine = "மினுக்கி மீனுக்குட்டி தலுக்கி ஒய்யாரி",
                nextLyricLine = "அவ ஒத்த ஜடை பின்னழகு எத்தனை கோடி",
                showLyrics = false
            )
        } finally {
            renderer.close()
        }
    }

    @Test
    fun castManagerTrackFinishDecisionNeverSkipsNewlyQueuedSong() {
        // 1. Stale outgoing track mediaSessionId must be ignored so newly queued track is never skipped
        assertEquals(
            CastManager.TrackFinishDecision.IGNORE,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 200L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = true,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 239_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 2. Outgoing track songId mismatch must be ignored
        assertEquals(
            CastManager.TrackFinishDecision.IGNORE,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 100L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 239_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 3. Premature IDLE_REASON_FINISHED at 0:00 (e.g. TV renders frame 0 then drops HLS) must recover, NEVER skip
        assertEquals(
            CastManager.TrackFinishDecision.RECOVER_PREMATURE_FINISH,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 200L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 0L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 4. Premature IDLE_REASON_FINISHED early in track (4s of 240s) must recover, NEVER skip
        assertEquals(
            CastManager.TrackFinishDecision.RECOVER_PREMATURE_FINISH,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 200L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 4_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 5. Genuine natural finish near end (235s of 240s) advances to the latest queue next track
        assertEquals(
            CastManager.TrackFinishDecision.ADVANCE_TO_NEXT,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 200L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 235_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 6. Mid-song HLS error recovers by falling back to direct audio instead of skipping
        assertEquals(
            CastManager.TrackFinishDecision.RECOVER_ERROR_FALLBACK,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 200L,
                remoteSongId = 200L,
                idleReason = MediaStatus.IDLE_REASON_ERROR,
                inLoadGraceWindow = true,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = false,
                confirmedPosMs = 2_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 7. Short track (<= 15s) that played naturally still advances cleanly
        assertEquals(
            CastManager.TrackFinishDecision.ADVANCE_TO_NEXT,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 300L,
                remoteSongId = 300L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 8_000L,
                durationMs = 10_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 8. Partial/buffered HLS streamDuration (e.g. 8s reported by TV) must NEVER shrink a 4-min song
        val authoritativeDur = CastManager.resolveAuthoritativeDurationMs(
            songDurationMs = 240_000L,
            clientDurationMs = 8_000L,
            fallbackDurationMs = 240_000L
        )
        assertEquals(240_000L, authoritativeDur)
        assertEquals(
            CastManager.TrackFinishDecision.RECOVER_PREMATURE_FINISH,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 101L,
                remoteSongId = 101L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = true,
                confirmedPosMs = 8_000L,
                durationMs = authoritativeDur,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )

        // 9. Track that never actually entered PLAYING state must NEVER auto-advance even if pos was high
        assertEquals(
            CastManager.TrackFinishDecision.RECOVER_PREMATURE_FINISH,
            CastManager.evaluateTrackFinishDecision(
                activeSongId = 102L,
                remoteSongId = 102L,
                idleReason = MediaStatus.IDLE_REASON_FINISHED,
                inLoadGraceWindow = false,
                isStaleMediaSession = false,
                wasPlayingSinceLoad = false,
                confirmedPosMs = 235_000L,
                durationMs = 240_000L,
                usingHlsVideo = true,
                alreadyFellBackFromHls = false
            )
        )
    }
}
