package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages
import dev.fitbridge.protocol.SaMessages.ParamSize
import java.util.Locale
import java.util.TimeZone

/** Service (Samsung agent) ids used by the app. */
object Services {
    const val OOBE = 1
    const val NOTIFICATION = 7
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
