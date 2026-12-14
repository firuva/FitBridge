package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages

/**
 * Media agent (SAP service 9): the band's music screen asks for the current
 * track and playback state, sends remote-control keys and volume changes,
 * and downloads the play queue.
 *
 * Wire layout notes:
 * - the header byte is `format<<7 | type<<6 | messageId`;
 * - fixed-format responses still start with a param count byte;
 * - integers are little-endian, strings are `id`, one-byte length, UTF-8.
 */
object MediaMessages {

    /** The band's player screen shows at most this many queue entries. */
    const val MAX_QUEUE_TRACKS = 20

    /** Header bit 6: fixed-format response. */
    private const val FIXED_RESPONSE = 0x40

    /** Request ids sent by the band. */
    object Request {
        const val METADATA = 2
        const val PLAYBACK_STATE = 3
        const val REMOTE_CONTROL = 4
        const val VOLUME_CONTROL = 7
        const val QUEUE = 9
    }

    /** Response ids sent by the phone. */
    object Response {
        const val METADATA = 17
        const val PLAYBACK_STATE = 18
        const val VOLUME_INFO = 21
        const val QUEUE = 25
    }

    /** Playback states the band understands. */
    enum class Playback(val code: Int) {
        STOPPED(1), PAUSED(2), PLAYING(3);

        companion object {
            fun from(code: Int): Playback? = entries.firstOrNull { it.code == code }
        }
    }

    /** Remote-control keys (param 1 of request 4). */
    enum class Key(val code: Int) {
        STOP(1), PLAY_PAUSE(2), PREVIOUS(3), NEXT(4);

        companion object {
            fun from(code: Int): Key? = entries.firstOrNull { it.code == code }
        }
    }

    /** Volume actions (param 1 of request 7). Mute actions are not modelled. */
    enum class VolumeAction(val code: Int) {
        SET(1), UP(2), DOWN(3);

        companion object {
            fun from(code: Int): VolumeAction? = entries.firstOrNull { it.code == code }
        }
    }

    /** A band command decoded into something a media session can execute. */
    sealed interface Command {
        data object Play : Command
        data object Pause : Command
        data object Next : Command
        data object Previous : Command
        data object Stop : Command
        data object VolumeUp : Command
        data object VolumeDown : Command
        data class VolumeSet(val level: Int) : Command
    }

    /**
     * Text for the now-playing screen. The stock layout has no album slot;
     * [album] is sent as an extra param only when non-blank, so the default
     * message stays identical to the stock one.
     */
    data class Metadata(
        val title: String,
        val artist: String,
        val album: String = "",
        val durationMs: Long = 0,
        val appId: String = "",
        val artworkName: String = "",
    )

    /** Response to request 3: state, position, active queue item, player app id. */
    data class PlaybackState(
        val playback: Playback,
        val positionMs: Long = 0,
        val activeItemId: Long = -1,
        val appId: String = "",
    )

    /** One queue entry: queue id plus the two lines the band shows. */
    data class Track(val id: Long, val title: String, val subtitle: String = "")

    /** The request id of a band message, or null for responses and empty input. */
    fun requestId(message: ByteArray): Int? {
        if (message.isEmpty()) return null
        val header = message[0].toInt() and 0xFF
        if (SaMessages.isResponse(header)) return null
        return SaMessages.messageId(header)
    }

    /**
     * Decodes a band command (remote control or volume request).
     *
     * The band sends one PLAY_PAUSE key for both directions; [isPlaying] is
     * the phone's current state and resolves it into [Command.Pause] or
     * [Command.Play]. Key releases are ignored: the band sends RELEASED and
     * PRESSED for a single tap, and acting on both would fire twice.
     */
    fun parseCommand(message: ByteArray, isPlaying: Boolean = false): Command? {
        if (message.isEmpty()) return null
        val header = message[0].toInt() and 0xFF
        if (SaMessages.isResponse(header)) return null
        return when (SaMessages.messageId(header)) {
            Request.REMOTE_CONTROL -> remoteCommand(message, header, isPlaying)
            Request.VOLUME_CONTROL -> volumeCommand(message, header)
            else -> null
        }
    }

    /** Response to request 2: duration, title, artist, artwork name, app id [, album]. */
    fun metadataResponse(metadata: Metadata): ByteArray {
        val builder = SaMessages.builder(SaMessages.variableResponse(Response.METADATA))
            .long(1, metadata.durationMs.coerceAtLeast(0L))
            .string(2, truncated(metadata.title))
            .string(3, truncated(metadata.artist))
            .string(4, truncated(metadata.artworkName))
            .string(5, truncated(metadata.appId))
        if (metadata.album.isNotBlank()) builder.string(6, truncated(metadata.album))
        return builder.build()
    }

    /** Response to request 3: state, position, active queue item, player app id. */
    fun playbackStateResponse(state: PlaybackState): ByteArray =
        SaMessages.builder(SaMessages.variableResponse(Response.PLAYBACK_STATE))
            .byte(1, state.playback.code)
            .long(2, state.positionMs.coerceAtLeast(0L))
            .long(4, state.activeItemId)
            .string(3, truncated(state.appId))
            .build()

    /** Response to request 6: current level and whether audio output is connected. */
    fun volumeInfoResponse(volume: Int, connected: Boolean = true): ByteArray =
        SaMessages.builder(FIXED_RESPONSE or Response.VOLUME_INFO)
            .int(1, volume.coerceAtLeast(0))
            .byte(2, if (connected) 2 else 1)
            .build()

    /**
     * Response to request 9: player app id, queue title, track count, queue
     * file name, then one param per track from id 5 on. A track param holds
     * three length-prefixed fields: queue id, title and subtitle. At most
     * [MAX_QUEUE_TRACKS] tracks are announced.
     */
    fun queueResponse(
        appId: String,
        title: String,
        tracks: List<Track>,
        fileName: String = "",
    ): ByteArray {
        val items = tracks.take(MAX_QUEUE_TRACKS)
        val builder = SaMessages.builder(SaMessages.variableResponse(Response.QUEUE))
            .string(1, truncated(appId))
            .string(2, truncated(title))
            .int(3, items.size)
            .string(4, truncated(fileName))
        items.forEachIndexed { index, track -> builder.rawBytes(index + 5, trackRecord(track)) }
        return builder.build()
    }

    private const val KEY_RELEASED = 1
    private const val KEY_PRESSED = 2

    private fun remoteCommand(message: ByteArray, header: Int, isPlaying: Boolean): Command? {
        var key: Key? = null
        var keyState = KEY_PRESSED
        var i = firstParam(header)
        while (i + 1 < message.size) {
            when (message[i].toInt() and 0xFF) {
                1 -> key = Key.from(message[i + 1].toInt() and 0xFF)
                2 -> keyState = message[i + 1].toInt() and 0xFF
            }
            i += 2
        }
        if (keyState == KEY_RELEASED) return null
        return when (key) {
            Key.STOP -> Command.Stop
            Key.PLAY_PAUSE -> if (isPlaying) Command.Pause else Command.Play
            Key.PREVIOUS -> Command.Previous
            Key.NEXT -> Command.Next
            null -> null
        }
    }

    /**
     * Volume request `07 01 <action> [02 <level>]`. The level is one to four
     * little-endian bytes depending on the band firmware.
     */
    private fun volumeCommand(message: ByteArray, header: Int): Command? {
        var i = firstParam(header)
        if (i + 1 >= message.size || (message[i].toInt() and 0xFF) != 1) return null
        val action = VolumeAction.from(message[i + 1].toInt() and 0xFF) ?: return null
        i += 2
        val level = if (i < message.size && (message[i].toInt() and 0xFF) == 2) {
            leInt(message, i + 1)
        } else {
            null
        }
        return when (action) {
            VolumeAction.UP -> Command.VolumeUp
            VolumeAction.DOWN -> Command.VolumeDown
            VolumeAction.SET -> level?.let { Command.VolumeSet(it) }
        }
    }

    /** Variable format puts a param count byte between the header and the params. */
    private fun firstParam(header: Int): Int = if (header and 0x80 != 0) 2 else 1

    /** Reads up to four little-endian bytes; the band may send a short value. */
    private fun leInt(bytes: ByteArray, offset: Int): Int? {
        if (offset >= bytes.size) return null
        var value = 0
        var shift = 0
        var i = offset
        while (i < bytes.size && shift < 32) {
            value = value or ((bytes[i].toInt() and 0xFF) shl shift)
            i++
            shift += 8
        }
        return value
    }

    private fun trackRecord(track: Track): ByteArray {
        val out = mutableListOf<Byte>(3)
        listOf(track.id.toString(), track.title, track.subtitle).forEach { field ->
            val bytes = truncated(field).toByteArray(Charsets.UTF_8)
            out.add(bytes.size.toByte())
            bytes.forEach { out.add(it) }
        }
        return out.toByteArray()
    }

    /** Cuts UTF-8 on a code-point boundary so a length prefix never splits a char. */
    private fun truncated(value: String, maxBytes: Int = 100): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        val out = StringBuilder()
        var used = 0
        for (codePoint in value.codePoints()) {
            val text = String(Character.toChars(codePoint))
            val size = text.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            out.append(text)
            used += size
        }
        return out.toString()
    }
}
