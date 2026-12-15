package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages
import dev.fitbridge.protocol.SaMessages.ParamSize
import java.util.Locale
import java.util.TimeZone

/** Service (Samsung agent) ids used by the app. */
object Services {
    const val OOBE = 1
    const val WEATHER = 5
    const val WATCHFACE = 6
    const val NOTIFICATION = 7
    const val MEDIA = 9
    const val HEALTH = 10
    const val SETTINGS = 11
}

/**
 * Builds and interprets the messages exchanged with the band: the setup
 * sequence sent on every connect and the battery query.
 */
object BandMessages {

    /** WatchInfo request: firmware and model info. */
    fun watchInfo(): ByteArray =
        byteArrayOf(0x01, 0x04, 0x02, 0x00, 0x00, 0x00, 0x05, 0x00, 0x0e)

    /** Device status request. */
    fun deviceStatus(): ByteArray = byteArrayOf(0x02, 0x01, 0x00)

    /** User agreement. */
    fun userAgreement(): ByteArray = byteArrayOf(0x84.toByte(), 0x01, 0x01)

    /**
     * Init settings / time sync:
     * `83 01 <localeLE16> 02 00 03 <len> <epochSeconds> 04 <neg> <absOffsetLE16> 05 <24h>`.
     */
    fun initSettings(
        nowMillis: Long = System.currentTimeMillis(),
        locale: Int = 57,
        timeZone: TimeZone = TimeZone.getDefault(),
        is24Hour: Boolean = true,
    ): ByteArray {
        val epochSeconds = (nowMillis / 1000).toString()
        // Param 4 carries the UTC offset in seconds: sign byte, then absolute
        // value as little-endian 16 bit.
        val offsetSeconds = timeZone.getOffset(nowMillis) / 1000
        val negative = offsetSeconds < 0
        val absOffset = kotlin.math.abs(offsetSeconds)

        val out = mutableListOf<Byte>()
        out.add(0x83.toByte())
        out.add(0x01)
        out.add((locale and 0xFF).toByte())
        out.add(((locale shr 8) and 0xFF).toByte())
        out.add(0x02)
        out.add(0x00)
        out.add(0x03)
        out.add(epochSeconds.length.toByte())
        epochSeconds.forEach { out.add(it.code.toByte()) }
        out.add(0x04)
        out.add(if (negative) 1 else 0)
        out.add((absOffset and 0xFF).toByte())
        out.add(((absOffset shr 8) and 0xFF).toByte())
        out.add(0x05)
        out.add(if (is24Hour) 1 else 0)
        return out.toByteArray()
    }

    // ---- Settings (service 11) ----

    /** Read all settings: fixed request id 32, answered by `60 <count> <id value>…`. */
    fun fullSettingsRequest(): ByteArray = byteArrayOf(0x20)

    data class Settings(val values: Map<Int, Int>) {
        val brightness get() = values[7]
        val autoBrightness get() = values[8]
        val alwaysOnDisplay get() = values[9]
        val raiseToWake get() = values[10]
        val touchToWake get() = values[11]
        val timeoutSeconds get() = values[14]
        val doublePress get() = values[17]
        val statusIndicator get() = values[18]
        val wristRight get() = values[20]
        val buttonRight get() = values[21]
        val vibration get() = values[2]

        /** Wearing position from the same byte as [wristRight]: 0 = left, 1 = right. */
        val wristPosition get() = values[20]
        val sleepMode get() = values[22]
        val theatreMode get() = values[27]
    }

    /** Parses the FULL_SETTINGS reply; ids 5, 6, 14..18 are two-byte values. */
    fun parseFullSettings(payload: ByteArray): Settings? {
        if (payload.size < 2) return null
        if ((payload[0].toInt() and 0xFF) != 0x60) return null
        val count = payload[1].toInt() and 0xFF
        if (count !in 1..64) return null
        val values = mutableMapOf<Int, Int>()
        var i = 2
        repeat(count) {
            if (i >= payload.size) return@repeat
            val id = payload[i].toInt() and 0xFF
            i++
            val wide = id in setOf(5, 6, 14, 15, 16, 17, 18)
            val size = if (wide) 2 else 1
            if (i + size > payload.size) return Settings(values)
            values[id] = if (wide) {
                (payload[i].toInt() and 0xFF) or ((payload[i + 1].toInt() and 0xFF) shl 8)
            } else {
                payload[i].toInt() and 0xFF
            }
            i += size
        }
        return Settings(values)
    }

    /** Brightness 1..10: `05 07 <v>`. */
    fun setBrightness(value: Int): ByteArray = byteArrayOf(0x05, 0x07, (value and 0xFF).toByte())

    /** A display toggle, e.g. AOD is id 9: `06 09 00|01`. */
    fun setDisplayToggle(id: Int, on: Boolean): ByteArray =
        byteArrayOf(0x06, id.toByte(), if (on) 1 else 0)

    /** Screen timeout in seconds (4, 7, 10, 15, 30): `07 0E <lo> <hi>`. */
    fun setScreenTimeout(seconds: Int): ByteArray = byteArrayOf(
        0x07, 0x0E, (seconds and 0xFF).toByte(), ((seconds shr 8) and 0xFF).toByte(),
    )

    /**
     * Sleep mode on/off: message 11, param 22. The band expects a response-type
     * header (`4B`), as Samsung sends mode state that way.
     */
    fun setSleepMode(on: Boolean): ByteArray =
        byteArrayOf(0x4B, 0x16, if (on) 1 else 0)

    /** Theatre mode on/off: message 13, param 27, response-type header `4D`. */
    fun setTheatreMode(on: Boolean): ByteArray =
        byteArrayOf(0x4D, 0x1B, if (on) 1 else 0)

    /** Wrist position: message 10, param 20; 0 = left, 1 = right. */
    fun setWristPosition(value: Int): ByteArray {
        require(value in 0..1) { "wrist position must be 0 (left) or 1 (right)" }
        return byteArrayOf(0x0A, 0x14, value.toByte())
    }

    /** Vibration intensity: message 3, param 2, one byte 0..3 (0 = off). */
    fun setVibration(value: Int): ByteArray {
        require(value in 0..3) { "vibration must be 0..3" }
        return byteArrayOf(0x03, 0x02, value.toByte())
    }

    // ---- Watch faces (service 6) ----

    /** Current face: request `02`, reply `42 04 <id> 1D <sampler>`. */
    fun currentFaceRequest(): ByteArray = byteArrayOf(0x02)

    data class FaceId(val id: Int, val sampler: Int)

    fun parseCurrentFace(payload: ByteArray): FaceId? {
        if (payload.size != 5) return null
        if ((payload[0].toInt() and 0xFF) != 0x42) return null
        if ((payload[1].toInt() and 0xFF) != 4) return null
        if ((payload[3].toInt() and 0xFF) != 0x1D) return null
        return FaceId(payload[2].toInt() and 0xFF, payload[4].toInt() and 0xFF)
    }

    /** Select face: `03 04 <id> 1D <sampler>`. */
    fun switchFace(id: Int, sampler: Int): ByteArray = byteArrayOf(
        0x03, 0x04, id.toByte(), 0x1D, sampler.toByte(),
    )

    fun selectFace(face: FaceId): ByteArray = switchFace(face.id, face.sampler)

    data class FaceInfo(
        val id: Int,
        val sampler: Int,
        val current: Boolean,
        val name: String? = null,
    )

    /**
     * Installed face list reply: `41 03 <count>` followed by one entry per
     * face, each `18 <fieldCount>` and then `id value` pairs. WF_ID is 4,
     * STYLE_ID/WF_SAMPLER_ID are 8/29, the current flag is 11, and 5/6/7/19
     * (version/name/description/background) plus 17 (widget index) carry a
     * length byte before their data. Returns null for anything malformed.
     */
    fun parseFaceList(payload: ByteArray): List<FaceInfo>? {
        if (payload.size < 3) return null
        val header = payload[0].toInt() and 0xFF
        if (!SaMessages.isResponse(header) || SaMessages.messageId(header) != 1) return null
        if ((payload[1].toInt() and 0xFF) != 3) return null
        val count = payload[2].toInt() and 0xFF
        if (count > 100) return null
        val faces = mutableListOf<FaceInfo>()
        var offset = 3
        repeat(count) {
            if (offset + 2 > payload.size) return null
            if ((payload[offset].toInt() and 0xFF) != 0x18) return null
            val fields = payload[offset + 1].toInt() and 0xFF
            offset += 2
            if (fields !in 1..32) return null
            var id: Int? = null
            var sampler: Int? = null
            var current = false
            var name: String? = null
            val seen = mutableSetOf<Int>()
            repeat(fields) {
                if (offset + 2 > payload.size) return null
                val field = payload[offset].toInt() and 0xFF
                val value = payload[offset + 1].toInt() and 0xFF
                offset += 2
                if (!seen.add(field)) return null
                when (field) {
                    4 -> id = value
                    8, 29 -> {
                        if (sampler != null && sampler != value) return null
                        sampler = value
                    }
                    11 -> {
                        if (value !in 0..1) return null
                        current = value == 1
                    }
                    5, 6, 7, 17, 19 -> {
                        if (offset + value > payload.size) return null
                        if (field == 6) {
                            name = String(payload, offset, value, Charsets.UTF_8)
                                .trimEnd('\u0000').trim().takeIf { it.isNotEmpty() }
                        }
                        offset += value
                    }
                    in 9..10, in 12..16, 18, 30 -> Unit
                    else -> return null
                }
            }
            faces += FaceInfo(id ?: return null, sampler ?: return null, current, name)
        }
        if (offset != payload.size) return null
        if (faces.count { it.current } > 1) return null
        return faces
    }

    /** Battery level request (service 11, message id 2). */
    fun batteryRequest(): ByteArray =
        SaMessages.builder(SaMessages.variableRequest(2)).build()

    data class Battery(val percent: Int, val charging: Int)

    /** Parses a battery reply: fixed format `42 05 <level> 06 <charging>`. */
    fun parseBattery(payload: ByteArray): Battery? {
        if (payload.isEmpty()) return null
        val header = payload[0].toInt() and 0xFF
        if (SaMessages.messageId(header) != 2) return null
        val params = SaMessages.decode(payload, mapOf(5 to ParamSize.One, 6 to ParamSize.One))
        val level = params.firstOrNull { it.id == 5 }?.asByte() ?: return null
        val charging = params.firstOrNull { it.id == 6 }?.asByte() ?: 0
        return Battery(level, charging)
    }

    /** Firmware/model string from a WatchInfo reply, if present. */
    fun firmwareFromWatchInfo(payload: ByteArray): String? =
        runCatching {
            String(payload, Charsets.ISO_8859_1)
                .split(Regex("[^A-Za-z0-9._()-]"))
                .firstOrNull { it.startsWith("R390") }
        }.getOrNull()

    fun describe(payload: ByteArray): String =
        payload.joinToString(" ") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
}
