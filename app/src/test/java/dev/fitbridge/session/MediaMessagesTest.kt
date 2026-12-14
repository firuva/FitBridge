package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaMessagesTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun utf8(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)

    // ---- Request parsing ----

    @Test
    fun parsesMetadataRequest() {
        // Fixed request header for id 2, no params.
        assertEquals(MediaMessages.Request.METADATA, MediaMessages.requestId(hex("02")))
        // The band may also use the variable format: 0x82, count 0.
        assertEquals(MediaMessages.Request.METADATA, MediaMessages.requestId(hex("82 00")))
        // Responses are the phone's own traffic, not requests.
        assertNull(MediaMessages.requestId(hex("D1 00")))
        assertNull(MediaMessages.requestId(ByteArray(0)))
    }

    // ---- Playback state ----

    @Test
    fun encodesPlaybackState() {
        val message = MediaMessages.playbackStateResponse(
            MediaMessages.PlaybackState(
                playback = MediaMessages.Playback.PLAYING,
                positionMs = 90_000,
                activeItemId = 42,
                appId = "org.player",
            ),
        )
        // D2 = variable response id 18, count 4,
        // 01 state, 02 position LE64, 04 active item LE64, 03 app id.
        val expected = hex("D2 04 01 03") +
            hex("02 90 5F 01 00 00 00 00 00") +
            hex("04 2A 00 00 00 00 00 00 00") +
            hex("03 0A") + utf8("org.player")
        assertArrayEquals(expected, message)
    }

    @Test
    fun playbackStatesUseTheBandCodes() {
        assertEquals(1, MediaMessages.Playback.STOPPED.code)
        assertEquals(2, MediaMessages.Playback.PAUSED.code)
        assertEquals(3, MediaMessages.Playback.PLAYING.code)
        val stopped = MediaMessages.playbackStateResponse(
            MediaMessages.PlaybackState(MediaMessages.Playback.STOPPED),
        )
        // Header, count, param 1, state byte.
        assertEquals(0xD2, stopped[0].toInt() and 0xFF)
        assertEquals(1, stopped[3].toInt() and 0xFF)
        // Negative positions and item ids are clamped, not sent raw.
        val clamped = MediaMessages.playbackStateResponse(
            MediaMessages.PlaybackState(MediaMessages.Playback.PAUSED, positionMs = -5, activeItemId = -1),
        )
        assertEquals(MediaMessages.Playback.PAUSED.code, clamped[3].toInt() and 0xFF)
    }

    // ---- Metadata ----

    @Test
    fun encodesMetadata() {
        val message = MediaMessages.metadataResponse(
            MediaMessages.Metadata(
                title = "Песня",
                artist = "Автор",
                durationMs = 90_000,
                appId = "org.player",
                artworkName = "cover.art",
            ),
        )
        // D1 = variable response id 17, count 5 (no album slot when blank):
        // 01 duration LE64, 02 title, 03 artist, 04 artwork, 05 app id.
        val expected = hex("D1 05") +
            hex("01 90 5F 01 00 00 00 00 00") +
            hex("02 0A") + utf8("Песня") +
            hex("03 0A") + utf8("Автор") +
            hex("04 09") + utf8("cover.art") +
            hex("05 0A") + utf8("org.player")
        assertArrayEquals(expected, message)
    }

    @Test
    fun metadataSendsAlbumOnlyWhenPresent() {
        val message = MediaMessages.metadataResponse(
            MediaMessages.Metadata(title = "T", artist = "A", album = "Album", durationMs = 1),
        )
        assertEquals(6, message[1].toInt() and 0xFF)
        assertTrue(message.toString(Charsets.UTF_8).endsWith("Album"))
        // Param 6 is the album: id, length, text at the tail.
        assertArrayEquals(hex("06 05") + utf8("Album"), message.copyOfRange(message.size - 7, message.size))
    }

    // ---- Remote control keys ----

    @Test
    fun parsesStopKey() {
        // Request 4: param 1 = key code, param 2 = key state (2 = pressed).
        assertEquals(MediaMessages.Command.Stop, MediaMessages.parseCommand(hex("04 01 01 02 02")))
    }

    @Test
    fun parsesPlayPauseKeyAgainstCurrentState() {
        val key = hex("04 01 02 02 02")
        assertEquals(MediaMessages.Command.Play, MediaMessages.parseCommand(key, isPlaying = false))
        assertEquals(MediaMessages.Command.Pause, MediaMessages.parseCommand(key, isPlaying = true))
    }

    @Test
    fun parsesPreviousKey() {
        assertEquals(MediaMessages.Command.Previous, MediaMessages.parseCommand(hex("04 01 03 02 02")))
    }

    @Test
    fun parsesNextKey() {
        assertEquals(MediaMessages.Command.Next, MediaMessages.parseCommand(hex("04 01 04 02 02")))
    }

    @Test
    fun ignoresKeyRelease() {
        // One tap arrives as RELEASED (1) and PRESSED (2); only PRESSED acts.
        assertNull(MediaMessages.parseCommand(hex("04 01 02 02 01")))
    }

    // ---- Volume ----

    @Test
    fun parsesVolumeUpAndDown() {
        assertEquals(MediaMessages.Command.VolumeUp, MediaMessages.parseCommand(hex("07 01 02")))
        assertEquals(MediaMessages.Command.VolumeDown, MediaMessages.parseCommand(hex("07 01 03")))
    }

    @Test
    fun parsesVolumeSetLevel() {
        // One-byte level.
        assertEquals(MediaMessages.Command.VolumeSet(80), MediaMessages.parseCommand(hex("07 01 01 02 50")))
        // Four-byte little-endian level from newer firmware.
        assertEquals(
            MediaMessages.Command.VolumeSet(80),
            MediaMessages.parseCommand(hex("07 01 01 02 50 00 00 00")),
        )
        // SET without a level cannot be executed.
        assertNull(MediaMessages.parseCommand(hex("07 01 01")))
    }

    @Test
    fun encodesVolumeInfo() {
        // 55 = fixed response id 21; the stock layout still counts params:
        // 01 level LE32, 02 output state (2 connected, 1 not).
        assertArrayEquals(
            hex("55 02 01 50 00 00 00 02 02"),
            MediaMessages.volumeInfoResponse(80, connected = true),
        )
        assertArrayEquals(
            hex("55 02 01 00 00 00 00 02 01"),
            MediaMessages.volumeInfoResponse(0, connected = false),
        )
    }

    // ---- Queue ----

    @Test
    fun encodesQueueWithTwoTracks() {
        val message = MediaMessages.queueResponse(
            appId = "org.player",
            title = "My list",
            tracks = listOf(
                MediaMessages.Track(42, "Song A", "Artist A"),
                MediaMessages.Track(7, "Song B", "Artist B"),
            ),
            fileName = "abc.que",
        )
        // D9 = variable response id 25, count 6 = 4 header params + 2 tracks.
        // Track params start at id 5; each record is a field count (3) and
        // three length-prefixed fields: queue id, title, subtitle.
        val expected = hex("D9 06") +
            hex("01 0A") + utf8("org.player") +
            hex("02 07") + utf8("My list") +
            hex("03 02 00 00 00") +
            hex("04 07") + utf8("abc.que") +
            hex("05 03 02") + utf8("42") + hex("06") + utf8("Song A") + hex("08") + utf8("Artist A") +
            hex("06 03 01") + utf8("7") + hex("06") + utf8("Song B") + hex("08") + utf8("Artist B")
        assertArrayEquals(expected, message)
    }

    @Test
    fun queueIsCappedAtTwentyTracks() {
        val tracks = (1L..22L).map { MediaMessages.Track(it, "Track $it", "Artist") }
        val message = MediaMessages.queueResponse("org.player", "Queue", tracks)
        // Four header params plus twenty track params.
        assertEquals(24, message[1].toInt() and 0xFF)
        val text = message.toString(Charsets.UTF_8)
        assertTrue(text.contains("Track 20"))
        assertTrue(!text.contains("Track 21"))
    }
}
