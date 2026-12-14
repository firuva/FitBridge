package dev.fitbridge.band

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.fitbridge.ble.BandTransport
import dev.fitbridge.notifications.Forwarder
import dev.fitbridge.protocol.SaMessages
import dev.fitbridge.session.BandMessages
import dev.fitbridge.session.HealthChunkReceiver
import dev.fitbridge.session.HealthMessages
import dev.fitbridge.session.HealthPackets
import dev.fitbridge.session.NotificationCodec
import dev.fitbridge.session.PedometerIntervals
import dev.fitbridge.session.Services
import dev.fitbridge.session.Sleep
import dev.fitbridge.session.Vitals
import java.util.Calendar

/**
 * One band session: owns the transport, runs the setup and sync sequence and
 * exposes the received data as Compose state for the UI.
 */
class BandSession(private val context: Context) {

    var status by mutableStateOf("Готово")
        private set
    var connected by mutableStateOf(false)
        private set
    var battery by mutableStateOf<Int?>(null)
        private set
    var charging by mutableStateOf(0)
        private set
    var firmware by mutableStateOf<String?>(null)
        private set
    var steps by mutableStateOf<Int?>(null)
        private set
    var heartRate by mutableStateOf<Int?>(null)
        private set
    var sleepMinutes by mutableStateOf<Int?>(null)
        private set
    var peerInfo by mutableStateOf<BandTransport.PeerInfo?>(null)
        private set
    var forwarded by mutableStateOf(0)
        private set
    var iconCapability by mutableStateOf<NotificationCodec.Capability?>(null)
        private set
    var bandSettings by mutableStateOf<BandMessages.Settings?>(null)
        private set
    var currentFace by mutableStateOf<BandMessages.FaceId?>(null)
        private set
    var log by mutableStateOf(listOf<String>())
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var transport: BandTransport? = null
    private var healthSequence = 0
    private val notificationSequence = intArrayOf(1)
    private val appIds = mutableMapOf<String, Int>()
    private val syncedAppIcons = mutableSetOf<String>()
    private val icons = mutableMapOf<String, android.graphics.Bitmap>()

    private val chunkReceiver = HealthChunkReceiver { complete ->
        when (HealthPackets.typeOf(complete)) {
            HealthPackets.TYPE_PEDOMETER -> {
                val records = PedometerIntervals.parse(complete)
                if (records.isNotEmpty()) {
                    val midnight = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    steps = records.filter { it.startMillis >= midnight }.sumOf { it.steps }
                    append("Шаги: ${records.size} записей, за сегодня $steps")
                }
            }
            HealthPackets.TYPE_HEART_RATE -> {
                VitalSamples.parseHeartRate(complete)?.let {
                    heartRate = it
                    append("Пульс: $it")
                }
            }
            HealthPackets.TYPE_SLEEP -> {
                Sleep.parseMinutes(complete)?.let {
                    sleepMinutes = it
                    append("Сон: $it мин")
                }
            }
        }
    }

    private val sink = object : Forwarder.Sink {
        override fun forward(pending: Forwarder.Pending) {
            val t = transport ?: return
            if (!connected) return
            val appId = appIds.getOrPut(pending.packageName) { 20 + appIds.size % 32000 }
            val sequence = notificationSequence[0]
            notificationSequence[0] =
                if (sequence >= Int.MAX_VALUE) 1 else sequence + 1
            val iconUrl = "APP_ICON_$appId"
            if (!icons.containsKey(iconUrl)) appIcon(pending.packageName)?.let { icons[iconUrl] = it }
            t.send(
                Services.NOTIFICATION,
                NotificationCodec.buildNotification(
                    appId,
                    NotificationCodec.Incoming(
                        sequence = sequence,
                        title = pending.title,
                        body = pending.body,
                        appName = pending.appName,
                        packageName = pending.packageName,
                        whenMillis = System.currentTimeMillis(),
                        canReply = pending.canReply,
                        iconUrl = iconUrl,
                        iconNewlyAdded = syncedAppIcons.add(pending.packageName),
                    ),
                ),
            )
            forwarded++
            append("Уведомление отправлено: ${pending.appName}")
        }

        override fun removed(key: String) {}
    }

    init {
        Forwarder.register(sink)
    }

    fun close() {
        Forwarder.register(null)
        disconnect()
    }

    private fun append(line: String) {
        log = (log + line).takeLast(200)
    }

    /** Answers the band's icon request with the app icon in its format. */
    private fun respondIcon(t: BandTransport, url: String, size: Int) {
        val raw = icons[url]?.let { png ->
            iconCapability?.let { encodeIcon(png, size, it.iconFormat) }
        } ?: byteArrayOf()
        t.send(Services.NOTIFICATION, NotificationCodec.iconResponse(url, raw, size))
        append("Иконка $url: ${raw.size} байт (${size}px)")
    }

    /** Renders the installed app's launcher icon, or null when it is gone. */
    private fun appIcon(packageName: String): android.graphics.Bitmap? = runCatching {
        val drawable = context.packageManager.getApplicationIcon(packageName)
        val bitmap = android.graphics.Bitmap.createBitmap(
            112, 112, android.graphics.Bitmap.Config.ARGB_8888,
        )
        drawable.setBounds(0, 0, 112, 112)
        drawable.draw(android.graphics.Canvas(bitmap))
        bitmap
    }.getOrNull()

    private fun encodeIcon(source: android.graphics.Bitmap, size: Int, format: Int): ByteArray? {
        if (format !in listOf(1, 2, 3, 5)) return null
        val scaled = android.graphics.Bitmap.createScaledBitmap(source, size, size, true)
        if (format == 1) {
            val rowBytes = (size + 7) / 8
            val bits = ByteArray(size * rowBytes)
            for (y in 0 until size) for (x in 0 until size) {
                if ((scaled.getPixel(x, y) ushr 24 and 0xFF) > 128) {
                    val offset = y * rowBytes + x / 8
                    bits[offset] = (bits[offset].toInt() or (1 shl (7 - x % 8))).toByte()
                }
            }
            return bits
        }
        val out = ByteArray(size * size * if (format == 3) 4 else if (format == 5) 3 else 2)
        var index = 0
        for (y in 0 until size) for (x in 0 until size) {
            val pixel = scaled.getPixel(x, y)
            val alpha = pixel ushr 24 and 0xFF
            val red = pixel ushr 16 and 0xFF
            val green = pixel ushr 8 and 0xFF
            val blue = pixel and 0xFF
            when (format) {
                2 -> {
                    val rgb565 = ((red and 0xF8) shl 8) or ((green and 0xFC) shl 3) or (blue ushr 3)
                    out[index++] = rgb565.toByte()
                    out[index++] = (rgb565 ushr 8).toByte()
                }
                3 -> {
                    out[index++] = red.toByte(); out[index++] = green.toByte()
                    out[index++] = blue.toByte(); out[index++] = (255 - alpha).toByte()
                }
                5 -> {
                    out[index++] = if (alpha > 127) 0 else 0xFF.toByte()
                    out[index++] = ((red and 0xF8) or (green ushr 5)).toByte()
                    out[index++] = (((green shl 3) and 0xE0) or (blue ushr 3)).toByte()
                }
            }
        }
        return out
    }

    fun clearLog() {
        log = emptyList()
    }

    fun connect(address: String) {
        transport?.disconnect()
        val t = BandTransport(context, listener)
        transport = t
        connected = true
        status = "Подключение к $address"
        t.connect(address)
    }

    fun disconnect() {
        transport?.disconnect()
        transport = null
        connected = false
        status = "Отключено"
    }

    /** Ask the band to push whatever health data it holds. */
    fun syncNow() {
        val t = transport ?: return
        t.send(Services.HEALTH, HealthMessages.hostProbe())
        healthSequence = (healthSequence + 1) and 0xFFFF
        t.send(Services.HEALTH, HealthMessages.requestData(healthSequence))
    }

    /** Sends a synthetic notification through the same path as real ones. */
    fun sendTestNotification() {
        sink.forward(
            Forwarder.Pending(
                key = "fitbridge:test",
                title = "Тест FitBridge",
                body = "Уведомление №${forwarded + 1} с телефона",
                appName = "FitBridge",
                packageName = "dev.fitbridge",
                canReply = false,
            ),
        )
    }

    // ---- Band settings ----

    fun setBrightness(value: Int) {
        transport?.send(Services.SETTINGS, BandMessages.setBrightness(value))
        refreshSettings()
    }

    fun setDisplayToggle(id: Int, on: Boolean) {
        transport?.send(Services.SETTINGS, BandMessages.setDisplayToggle(id, on))
        refreshSettings()
    }

    fun refreshSettings() {
        handler.postDelayed({
            transport?.send(Services.SETTINGS, BandMessages.fullSettingsRequest())
        }, 600)
    }

    private val listener = object : BandTransport.Listener {
        override fun onReady(transportMtu: Int) {
            status = "Сессия готова (MTU $transportMtu)"
            handler.postDelayed({
                transport?.send(Services.OOBE, BandMessages.watchInfo())
            }, 250)
        }

        override fun onPeer(peer: BandTransport.PeerInfo) {
            peerInfo = peer
        }

        override fun onMessage(service: Int, payload: ByteArray) {
            val t = transport ?: return
            when (service) {
                Services.OOBE -> when (payload.firstOrNull()?.toInt()?.and(0xFF)) {
                    0x41 -> {
                        firmware = BandMessages.firmwareFromWatchInfo(payload)
                        t.send(Services.OOBE, BandMessages.deviceStatus())
                    }
                    0x42 -> t.send(Services.OOBE, BandMessages.initSettings())
                    0x43 -> t.send(Services.OOBE, BandMessages.userAgreement())
                    0x44 -> onSetupComplete(t)
                }
                Services.SETTINGS -> {
                    BandMessages.parseBattery(payload)?.let {
                        battery = it.percent
                        charging = it.charging
                    }
                    BandMessages.parseFullSettings(payload)?.let { bandSettings = it }
                }
                Services.WATCHFACE -> {
                    BandMessages.parseCurrentFace(payload)?.let { currentFace = it }
                }
                Services.NOTIFICATION -> {
                    if (NotificationCodec.isIconChunkAck(payload)) {
                        // Icon transfer ack: the icon batcher advances itself.
                        append("Иконка: ack ${payload.joinToString(" ") { String.format("%02x", it) }}")
                    } else {
                        NotificationCodec.parseIconRequest(payload)?.let { (url, size) ->
                            respondIcon(t, url, size)
                        }
                        NotificationCodec.parseCapability(payload)?.let {
                            iconCapability = it
                            append("Иконки часов: формат ${it.iconFormat}, размеры ${it.sizes}")
                        }
                        NotificationCodec.parseAck(payload)?.let {
                            status = "Уведомление ${it.sequence}: ${if (it.accepted) "принято" else "отклонено"}"
                        }
                        NotificationCodec.parseBandCommand(payload)?.let {
                            append("Команда часов: $it")
                        }
                    }
                }
                Services.HEALTH -> handleHealth(t, payload)
            }
        }

        override fun onLog(line: String) {
            status = line
        }

        override fun onDisconnected() {
            connected = false
            status = "Отключено"
        }
    }

    private fun onSetupComplete(t: BandTransport) {
        status = "Настройка завершена"
        t.send(Services.SETTINGS, BandMessages.batteryRequest())
        handler.postDelayed({ syncNow() }, 400)
        handler.postDelayed({
            transport?.send(Services.NOTIFICATION, NotificationCodec.capabilityRequest())
        }, 650)
        handler.postDelayed({
            transport?.send(Services.SETTINGS, BandMessages.fullSettingsRequest())
            transport?.send(Services.WATCHFACE, BandMessages.currentFaceRequest())
        }, 900)
        repeat(10) { round ->
            handler.postDelayed({ syncNow() }, 120_000L * (round + 1))
        }
        handler.postDelayed({
            transport?.send(Services.SETTINGS, BandMessages.batteryRequest())
        }, 60_000)
    }

    private fun handleHealth(t: BandTransport, payload: ByteArray) {
        if (chunkReceiver.isChunk(payload)) {
            chunkReceiver.push(payload)?.let { t.send(Services.HEALTH, it) }
            return
        }
        val header = payload.firstOrNull()?.toInt()?.and(0xFF) ?: return
        val id = SaMessages.messageId(header)
        val sequence = HealthMessages.sequenceOf(payload) ?: 0
        when (id) {
            HealthMessages.Command.SYNC_DATA ->
                t.send(Services.HEALTH, HealthMessages.syncDataAck(sequence))
            HealthMessages.Command.REQUEST_DATA ->
                t.send(Services.HEALTH, HealthMessages.requestDataReply(sequence))
            HealthMessages.Command.WEARABLE_REQUEST_CAPABILITY ->
                t.send(Services.HEALTH, HealthMessages.wearableCapabilityReply(sequence))
            HealthMessages.Command.GM_REQUEST_CAPABILITY ->
                t.send(Services.HEALTH, HealthMessages.gmCapabilityReply(sequence, 0x0433))
            HealthMessages.Command.CHECK_STATUS ->
                t.send(
                    Services.HEALTH,
                    SaMessages.builder(SaMessages.variableResponse(id))
                        .short(HealthMessages.Param.SEQ, sequence)
                        .build(),
                )
        }
    }
}

/** Small adapter so the UI code reads samples uniformly. */
private object VitalSamples {
    fun parseHeartRate(packet: ByteArray): Int? {
        val samples = Vitals.parseHeartRate(packet)
        return samples.lastOrNull()?.value?.takeIf { it in 25..250 }
    }
}
