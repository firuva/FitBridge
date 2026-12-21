package dev.fitbridge.band

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.fitbridge.ble.BandTransport
import dev.fitbridge.notifications.Forwarder
import dev.fitbridge.notifications.StatusNotification
import dev.fitbridge.protocol.SaMessages
import dev.fitbridge.session.ActivityGoals
import dev.fitbridge.session.BandLanguage
import dev.fitbridge.session.BandMessages
import dev.fitbridge.session.HealthChunkReceiver
import dev.fitbridge.session.HealthMessages
import dev.fitbridge.session.HealthPackets
import dev.fitbridge.session.MediaMessages
import dev.fitbridge.session.NotificationCodec
import dev.fitbridge.session.NotificationIcons
import dev.fitbridge.session.OrderCodecs
import dev.fitbridge.session.PedometerIntervals
import dev.fitbridge.session.Services
import dev.fitbridge.session.Sleep
import dev.fitbridge.session.Vitals
import dev.fitbridge.session.WeatherMessages
import dev.fitbridge.session.WeatherSource
import java.util.ArrayDeque
import java.util.Calendar

/**
 * One band session: owns the transport, runs the setup and sync sequence and
 * exposes the received data as Compose state for the UI.
 */
class BandSession(private val context: Context) {

    var status by mutableStateOf("Готово")
        private set
    /** True only while the link is usable (handshake done), never optimistic. */
    var connected by mutableStateOf(false)
        private set
    /** True from the connect request until the handshake completes or fails. */
    var connecting by mutableStateOf(false)
        private set
    /** True while the transport is trying to restore a dropped link. */
    var reconnecting by mutableStateOf(false)
        private set
    /** Address of the band this session talks to, null when disconnected. */
    var bandAddress by mutableStateOf<String?>(null)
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
    /** Minutes per sleep stage value, from the last stage packet. */
    var sleepStages by mutableStateOf<Map<Int, Int>?>(null)
        private set
    /** Daily activity goals reported by the band. */
    var goals by mutableStateOf<ActivityGoals.Goal?>(null)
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
    /** Installed faces from the last list reply; null until one arrives. */
    var faceList by mutableStateOf<List<BandMessages.FaceInfo>?>(null)
        private set
    var quickMessages by mutableStateOf<List<String>?>(null)
        private set
    var widgetOrder by mutableStateOf<List<OrderCodecs.Item>?>(null)
        private set
    var quickPanelOrder by mutableStateOf<List<OrderCodecs.Item>?>(null)
        private set
    var appOrder by mutableStateOf<List<OrderCodecs.Item>?>(null)
        private set
    private val quickMessagesEnabledState = mutableStateOf(false)
    val quickMessagesEnabled: Boolean
        get() = quickMessagesEnabledState.value
    var log by mutableStateOf(listOf<String>())
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var transport: BandTransport? = null
    private var healthSequence = 0

    /**
     * Bumped on every connect/disconnect: delayed work (setup sequence,
     * periodic sync, settings refresh) belongs to the connection it was
     * scheduled on and must not run into the next one.
     */
    private var connectionGeneration = 0

    /** True until the band answers the capability request of this connection. */
    private var awaitingCapability = false

    /**
     * Posts [block] with the transport unless the connection it was
     * scheduled on has ended in the meantime.
     */
    private fun postForConnection(delayMs: Long, block: (BandTransport) -> Unit) {
        val generation = connectionGeneration
        handler.postDelayed({
            if (generation != connectionGeneration) return@postDelayed
            val t = transport ?: return@postDelayed
            block(t)
        }, delayMs)
    }

    /** Choices from onboarding that apply on the next connect (clock style). */
    private val settingsPrefs = context.getSharedPreferences("fitbridge_settings", Context.MODE_PRIVATE)

    /**
     * Notification state survives process restarts: the band keys
     * notifications by sequence, so restarting at 1 again would make every
     * new notification look like an update of an old one.
     */
    private val prefs = context.getSharedPreferences("fitbridge_notifications", Context.MODE_PRIVATE)
    private var notificationSequence = prefs.getInt(KEY_SEQUENCE, 1)
    private val appIds = mutableMapOf<String, Int>()
    private val syncedAppIcons = mutableSetOf<String>()
    /** App icons by their APP_ICON_<id> url, rendered once per app. */
    private val icons = mutableMapOf<String, android.graphics.Bitmap?>()
    /** Encoded mono icons: they are inline in every notification, so encode once. */
    private val monoIcons = mutableMapOf<String, ByteArray?>()
    private val iconChunker = NotificationCodec.IconChunker()
    private var iconGeneration = 0
    /** Band icon requests waiting for the previous transfer to finish. */
    private val iconQueue = ArrayDeque<Pair<String, Int>>()

    /**
     * Body last sent per notification key. An update with an unchanged text
     * (a progress bar, a timer ticking) is not worth a band entry, and the
     * band keeps only a few entries per app.
     */
    private val lastSent = mutableMapOf<String, String>()

    /** When this app last told the band to clear all notifications. */
    private var lastClearAllFromMobile = 0L
    private val mediaBridge = MediaBridge(context)
    private val weatherSource = WeatherSource()

    private fun nextSequence(): Int {
        val sequence = notificationSequence
        notificationSequence = if (sequence >= Int.MAX_VALUE) 1 else sequence + 1
        prefs.edit().putInt(KEY_SEQUENCE, notificationSequence).apply()
        return sequence
    }

    private fun appIdFor(packageName: String): Int {
        appIds[packageName]?.let { return it }
        val key = "app:$packageName"
        val stored = prefs.getInt(key, -1)
        val id = if (stored >= 20) stored else {
            // Only app ids live under "app:" keys: the sequence counter and
            // other settings share the file and must not be counted.
            val used = prefs.all.keys.filter { it.startsWith("app:") }
                .mapNotNull { prefs.all[it] as? Int }.toSet()
            var next = 20
            while (next in used) next++
            prefs.edit().putInt(key, next).apply()
            next
        }
        appIds[packageName] = id
        return id
    }

    private val chunkReceiver = HealthChunkReceiver { complete ->
        // Goal datasets (types 9/0x7C/0x7D) share the health envelope, so they
        // are recognized by their own parser before the data-type switch.
        if (handleGoal(complete)) return@HealthChunkReceiver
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
            HealthPackets.TYPE_SLEEP, HealthPackets.TYPE_SLEEP_STAGE -> {
                Sleep.parse(complete)?.let { summary ->
                    sleepMinutes = summary.totalMinutes
                    if (summary.stageMinutes.isNotEmpty()) sleepStages = summary.stageMinutes
                    append("Сон: ${summary.totalMinutes} мин")
                }
            }
        }
    }

    private val sink = object : Forwarder.Sink {
        override fun forward(pending: Forwarder.Pending) {
            val t = transport ?: return
            if (!connected) return
            // An update of a notification already on the band replaces it:
            // an unchanged text is skipped, a changed one is sent as a new
            // entry and the old one is deleted from the band.
            val previous = Forwarder.sequenceFor(pending.key)
            if (previous != null) {
                val text = pending.title + "\n" + pending.body
                if (lastSent[pending.key] == text) return
                t.send(Services.NOTIFICATION, NotificationCodec.deleteFromMobile(previous))
            }
            if (!sendNotification(t, pending, pending.popup)) return
            forwarded++
            append("Уведомление отправлено: ${pending.appName}")
        }

        override fun removed(key: String) {
            val t = transport ?: return
            lastSent.remove(key)
            if (!connected) return
            val sequence = Forwarder.sequenceFor(key) ?: return
            t.send(Services.NOTIFICATION, NotificationCodec.deleteFromMobile(sequence))
        }
    }

    /**
     * Sends one notification to the band and records its sequence, so a
     * later update, dismissal or reply can refer to it. The mapping is only
     * recorded when the message really left: a dropped frame must not make
     * the band sequence look used.
     */
    private fun sendNotification(t: BandTransport, pending: Forwarder.Pending, popup: Boolean): Boolean {
        val appId = appIdFor(pending.packageName)
        val sequence = nextSequence()
        val iconUrl = "APP_ICON_$appId"
        icon(iconUrl, pending.packageName)
        // Mono icons cannot be fetched back by url: they go inline as param 7.
        val mono = if (iconCapability?.iconFormat == NotificationIcons.MONO) {
            monoIcons.getOrPut(iconUrl) {
                icons[iconUrl]?.let {
                    NotificationIcons.encode(
                        iconPixels(it, MONO_ICON_SIZE), MONO_ICON_SIZE, NotificationIcons.MONO,
                    )
                }
            }
        } else {
            null
        }
        val sent = t.send(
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
                    popup = popup,
                    iconUrl = iconUrl,
                    iconNewlyAdded = syncedAppIcons.add(pending.packageName),
                    iconBinary = mono,
                ),
            ),
        )
        if (!sent) return false
        Forwarder.register(pending.key, sequence)
        lastSent[pending.key] = pending.title + "\n" + pending.body
        if (lastSent.size > SENT_MAX) lastSent.clear()
        return true
    }

    init {
        Forwarder.register(sink)
    }

    private fun append(line: String) {
        log = (log + line).takeLast(200)
    }

    private companion object {
        /** Largest agent-7 icon packet: 980 bytes total, 974 of image data. */
        const val ICON_MAX_PACKET = 980

        /** How long the band has to ack one icon chunk before it is dropped. */
        const val ICON_ACK_TIMEOUT_MS = 15_000L

        /** Mono icons are sent inline at the band's fixed 35px thumbnail size. */
        const val MONO_ICON_SIZE = 35

        /** Icon requests held while a transfer runs; the band re-asks if needed. */
        const val ICON_QUEUE_MAX = 8

        /** Forwarded notifications remembered for update detection. */
        const val SENT_MAX = 300

        /** A clear echoed by the band this soon after ours is not the user's. */
        const val CLEAR_ECHO_MS = 5_000L

        /**
         * After this long without an icon-format reply the notification
         * resync runs anyway, so a silent band does not lose the mirror.
         */
        const val CAPABILITY_FALLBACK_MS = 5_000L

        /** Key of the last used notification sequence in the prefs file. */
        const val KEY_SEQUENCE = "sequence"

        /** Address of the band used last, for an automatic reconnect. */
        const val KEY_LAST_ADDRESS = "last_address"

        /** Clock style picked during onboarding, used by the next connect. */
        const val KEY_TIME_24H = "time_24h"

        /** Quick replies service is not listed in [Services]. */
        private const val SERVICE_QUICK_MESSAGES = 18
        /** Menu order services are not listed in [Services]. */
        private const val SERVICE_WIDGETS = 15
        private const val SERVICE_QUICK_PANEL = 19
        private const val SERVICE_APPS = 24
    }

    /**
     * Answers the band's icon request with the app icon in its advertised
     * format. Skips silently when the icon or the capability is unknown
     * rather than sending an empty image the band cannot render.
     *
     * Only one transfer runs at a time (the band acks the batch, not each
     * chunk), so a request arriving mid-transfer is queued and sent when the
     * current one finishes instead of being dropped.
     */
    private fun respondIcon(t: BandTransport, url: String, size: Int) {
        if (iconChunker.active) {
            if (iconQueue.size < ICON_QUEUE_MAX) {
                iconQueue.addLast(url to size)
                append("Иконка $url: в очереди (${iconQueue.size})")
            }
            return
        }
        val bitmap = icons[url]
        if (bitmap == null) {
            append("Иконка $url: нет изображения, пропуск")
            return
        }
        val capability = iconCapability
        if (capability == null) {
            append("Иконка $url: формат часов неизвестен, пропуск")
            return
        }
        val raw = NotificationIcons.encode(iconPixels(bitmap, size), size, capability.iconFormat)
        if (raw == null) {
            append("Иконка $url: формат ${capability.iconFormat} не поддерживается")
            return
        }
        val response = NotificationCodec.iconResponse(url, raw, size)
        if (response.size <= ICON_MAX_PACKET) {
            t.send(Services.NOTIFICATION, response)
            append("Иконка $url: ${raw.size} байт (${size}px)")
            return
        }
        // Long icons travel as one 3F batch; the band acks the batch with 3E.
        val batch = iconChunker.start(response)
        if (batch == null) {
            append("Иконка $url: предыдущая передача ещё идёт")
            return
        }
        sendIconBatch(t, batch)
        append("Иконка $url: ${response.size} байт частями (${batch.size} кадров)")
    }

    /** Starts the next queued icon transfer after one finished or timed out. */
    private fun nextQueuedIcon() {
        val t = transport ?: return
        if (!connected) return
        val (url, size) = iconQueue.pollFirst() ?: return
        respondIcon(t, url, size)
    }

    /** Scales the icon and reads it as ARGB pixels for the pure encoder. */
    private fun iconPixels(bitmap: android.graphics.Bitmap, size: Int): IntArray {
        val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        if (scaled !== bitmap) scaled.recycle()
        return pixels
    }

    private fun sendIconBatch(t: BandTransport, batch: List<ByteArray>) {
        iconGeneration++
        batch.forEach { t.send(Services.NOTIFICATION, it) }
        scheduleIconTimeout(iconGeneration)
    }

    /** Gives up on the transfer when the band stops acking a chunk. */
    private fun scheduleIconTimeout(generation: Int) {
        handler.postDelayed({
            if (generation != iconGeneration) return@postDelayed
            if (iconChunker.timeout()) {
                status = "Иконка: таймаут подтверждения"
                append("Иконка: подтверждение не получено, передача прервана")
                nextQueuedIcon()
            }
        }, ICON_ACK_TIMEOUT_MS)
    }

    private fun onIconAck(t: BandTransport, payload: ByteArray) {
        when (val result = iconChunker.acknowledge(payload)) {
            NotificationCodec.IconChunker.AckResult.Done -> {
                iconGeneration++
                append("Иконка: передана на часы")
                nextQueuedIcon()
            }
            is NotificationCodec.IconChunker.AckResult.Failed -> {
                iconGeneration++
                append("Иконка: браслет отклонил передачу (${result.result})")
                nextQueuedIcon()
            }
            NotificationCodec.IconChunker.AckResult.Ignored -> Unit
        }
    }

    /**
     * Renders the installed app's launcher icon once and remembers it. A
     * missing icon is cached as null too: it will not reappear while the app
     * runs, and the package manager lookup is not cheap.
     */
    private fun icon(url: String, packageName: String) {
        if (icons.containsKey(url)) return
        icons[url] = appIcon(packageName)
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

    fun clearLog() {
        log = emptyList()
    }

    fun connect(address: String) {
        transport?.disconnect()
        connectionGeneration++
        val t = BandTransport(context, listener)
        transport = t
        connected = false
        connecting = true
        reconnecting = false
        bandAddress = address
        // Remembered so a restarted process (boot, background service) can
        // reconnect on its own; a deliberate disconnect clears it.
        prefs.edit().putString(KEY_LAST_ADDRESS, address).apply()
        status = "Подключение к $address"
        t.connect(address)
    }

    /**
     * Reconnects to the band used last, e.g. after a reboot or when the
     * process was restarted. Does nothing while a link exists or is starting;
     * the address is only remembered once the user connected on purpose.
     */
    fun reconnectLast() {
        if (transport != null || connected || connecting) return
        val address = prefs.getString(KEY_LAST_ADDRESS, null) ?: return
        connect(address)
    }

    fun disconnect() {
        // Drop any icon transfer: its acks can no longer arrive.
        iconChunker.reset()
        iconQueue.clear()
        iconGeneration++
        connectionGeneration++
        awaitingCapability = false
        transport?.disconnect()
        transport = null
        connected = false
        connecting = false
        reconnecting = false
        bandAddress = null
        // A deliberate disconnect must not be undone by the boot receiver.
        prefs.edit().remove(KEY_LAST_ADDRESS).apply()
        status = "Отключено"
        refreshStatusNotification()
    }

    /** Ask the band to push whatever health data it holds. */
    fun syncNow() {
        val t = transport ?: return
        t.send(Services.HEALTH, HealthMessages.hostProbe())
        healthSequence = (healthSequence + 1) and 0xFFFF
        t.send(Services.HEALTH, HealthMessages.requestData(healthSequence))
    }

    /** Asks the band for its stored daily activity goals (service 10). */
    fun requestGoals() {
        transport?.send(Services.HEALTH, ActivityGoals.request())
        append("Запрос целей активности")
    }

    /** Stores the goals of one goal packet; false when it is not one. */
    private fun handleGoal(packet: ByteArray): Boolean {
        val goal = ActivityGoals.parse(packet) ?: return false
        goals = goal
        append(
            "Цели: шаги ${goal.steps ?: "–"}, калории ${goal.calories ?: "–"}, " +
                "минуты ${goal.activeMinutes ?: "–"}",
        )
        return true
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

    // ---- Status notification ----

    /** Whether the persistent status notification is enabled. */
    fun statusNotificationEnabled(): Boolean = StatusNotification.enabled(context)

    /** Turns the persistent status notification on or off and refreshes it. */
    fun setStatusNotification(enabled: Boolean) {
        StatusNotification.setEnabled(context, enabled)
        refreshStatusNotification()
    }

    /** Re-renders the status notification from the current state. */
    fun refreshStatusNotification() {
        StatusNotification.update(context, connected, battery, charging)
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
        postForConnection(600) { t -> t.send(Services.SETTINGS, BandMessages.fullSettingsRequest()) }
    }

    /** Sends the band language (Settings id 1, param 4); no-op when disconnected. */
    fun sendBandLanguage(localeId: Int) {
        transport?.send(Services.SETTINGS, BandLanguage.languageMessage(localeId))
        append("Язык часов: $localeId")
    }

    /** Remembers the clock style for the next connect (OOBE InitSettings). */
    fun set24HourFormat(on: Boolean) {
        settingsPrefs.edit().putBoolean(KEY_TIME_24H, on).apply()
    }

    // ---- Quick replies ----

    fun refreshQuickMessages() {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_QUICK_MESSAGES, byteArrayOf(0x00))
    }

    fun saveQuickMessages(texts: List<String>) {
        val t = transport ?: return
        if (!connected) return
        val limited = texts.take(20)
        t.send(SERVICE_QUICK_MESSAGES, OrderCodecs.quickMessagesSet(limited))
        quickMessages = limited
    }

    fun setQuickMessagesEnabled(on: Boolean) {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_QUICK_MESSAGES, OrderCodecs.quickMessagesEnabled(on))
        quickMessagesEnabledState.value = on
    }

    // ---- Menu order ----

    fun refreshMenuOrders() {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_WIDGETS, OrderCodecs.widgetsRequest())
        t.send(SERVICE_QUICK_PANEL, OrderCodecs.quickPanelRequest())
        t.send(SERVICE_APPS, OrderCodecs.appsRequest())
    }

    fun saveWidgetOrder(items: List<OrderCodecs.Item>) {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_WIDGETS, OrderCodecs.widgetsSet(items))
        widgetOrder = items.mapIndexed { index, item -> item.copy(order = index + 1) }
    }

    fun saveQuickPanelOrder(items: List<OrderCodecs.Item>) {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_QUICK_PANEL, OrderCodecs.quickPanelSet(items))
        quickPanelOrder = items.mapIndexed { index, item -> item.copy(order = index + 1) }
    }

    fun saveAppOrder(ids: List<Int>) {
        val t = transport ?: return
        if (!connected) return
        t.send(SERVICE_APPS, OrderCodecs.appsSet(ids))
        appOrder = ids.mapIndexed { index, id -> OrderCodecs.Item(id, index + 1) }
    }

    // ---- Watch faces ----

    /**
     * Asks the band for the installed face list. The request is the bare
     * message id 1 (service 6), as the reference implementation sends it;
     * BandMessages has no builder for it, so it is built inline.
     */
    fun refreshFaceList() {
        transport?.send(Services.WATCHFACE, byteArrayOf(0x01))
        append("Запрос списка циферблатов")
    }

    /** Switches to an installed face and re-reads the current one afterwards. */
    fun applyFace(face: BandMessages.FaceInfo) {
        val t = transport ?: return
        t.send(Services.WATCHFACE, BandMessages.switchFace(face.id, face.sampler))
        append("Циферблат: выбор №${face.id} (стиль ${face.sampler})")
        // Mark the choice locally right away and re-read both the current
        // face and the list, so the list never shows a stale "current".
        currentFace = BandMessages.FaceId(face.id, face.sampler)
        faceList = faceList?.map {
            it.copy(current = it.id == face.id && it.sampler == face.sampler)
        }
        postForConnection(600) { t ->
            t.send(Services.WATCHFACE, BandMessages.currentFaceRequest())
            refreshFaceListOn(t)
        }
    }

    /** Face list request on an explicit transport (used inside delayed work). */
    private fun refreshFaceListOn(t: BandTransport) {
        t.send(Services.WATCHFACE, byteArrayOf(0x01))
        append("Запрос списка циферблатов")
    }

    private val listener = object : BandTransport.Listener {
        override fun onReady(transportMtu: Int) {
            // Also reached after an automatic reconnect, not only after the
            // user pressed Connect: the link is usable again.
            connected = true
            connecting = false
            reconnecting = false
            status = "Сессия готова (MTU $transportMtu)"
            refreshStatusNotification()
            // A fresh connection: the old link's icon transfer and mappings
            // are meaningless now.
            iconChunker.reset()
            iconQueue.clear()
            iconGeneration++
            awaitingCapability = true
            postForConnection(250) { t -> t.send(Services.OOBE, BandMessages.watchInfo()) }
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
                    0x42 -> t.send(
                        Services.OOBE,
                        BandMessages.initSettings(
                            is24Hour = settingsPrefs.getBoolean(KEY_TIME_24H, true),
                        ),
                    )
                    0x43 -> t.send(Services.OOBE, BandMessages.userAgreement())
                    0x44 -> onSetupComplete(t)
                }
                Services.SETTINGS -> {
                    BandMessages.parseBattery(payload)?.let {
                        battery = it.percent
                        charging = it.charging
                        refreshStatusNotification()
                    }
                    BandMessages.parseFullSettings(payload)?.let { bandSettings = it }
                }
                Services.WATCHFACE -> {
                    BandMessages.parseCurrentFace(payload)?.let { currentFace = it }
                    BandMessages.parseFaceList(payload)?.let {
                        faceList = it
                        append("Циферблаты: установлено ${it.size}")
                    }
                }
                Services.NOTIFICATION -> {
                    // Id 3 (icon request) is checked before the 3E chunk ack:
                    // the two are independent messages and must never shadow
                    // each other.
                    NotificationCodec.parseIconRequest(payload)?.let { (url, size) ->
                        respondIcon(t, url, size)
                    }
                    if (NotificationCodec.isIconChunkAck(payload)) {
                        onIconAck(t, payload)
                    }
                    NotificationCodec.parseCapability(payload)?.let {
                        iconCapability = it
                        awaitingCapability = false
                        append("Иконки часов: формат ${it.iconFormat}, размеры ${it.sizes}")
                        // Mirror the phone's notifications once the band can
                        // render their icons: a resync before this would post
                        // entries with a placeholder icon.
                        postForConnection(300) { resyncNotifications() }
                    }
                    NotificationCodec.parseAck(payload)?.let {
                        status = "Уведомление ${it.sequence}: ${if (it.accepted) "принято" else "отклонено"}"
                    }
                    NotificationCodec.parseBandCommand(payload)?.let { command ->
                        append("Команда часов: $command")
                        handleBandCommand(command)
                    }
                }
                SERVICE_QUICK_MESSAGES -> {
                    OrderCodecs.parseQuickMessages(payload)?.let { quickMessages = it }
                }
                SERVICE_WIDGETS -> {
                    OrderCodecs.parseWidgets(payload)?.let { widgetOrder = it }
                }
                SERVICE_QUICK_PANEL -> {
                    OrderCodecs.parseQuickPanel(payload)?.let { quickPanelOrder = it }
                }
                SERVICE_APPS -> {
                    OrderCodecs.parseApps(payload)?.let { appOrder = it }
                }
                Services.HEALTH -> handleHealth(t, payload)
                Services.MEDIA -> handleMedia(t, payload)
                Services.WEATHER -> handleWeather(t, payload)
            }
        }

        override fun onLog(line: String) {
            status = line
        }

        override fun onLinkStalled() {
            // A cheap request the band always answers: its reply resets the
            // watchdog, its absence makes the watchdog reconnect.
            transport?.send(Services.SETTINGS, BandMessages.batteryRequest())
        }

        override fun onDisconnected() {
            connected = false
            connecting = false
            // The transport reconnects on its own unless the user disconnected,
            // which clears the transport and cannot reach this callback.
            reconnecting = transport != null
            status = if (reconnecting) "Переподключение…" else "Отключено"
            awaitingCapability = false
            // In-flight icon transfer state belongs to the dead link; queued
            // requests are re-asked by the band if still needed.
            iconChunker.reset()
            iconQueue.clear()
            iconGeneration++
            refreshStatusNotification()
        }
    }

    /**
     * Acts on a band-originated notification command instead of only logging
     * it: a dismissal or clear on the band removes the notification on the
     * phone too, a tap opens it, a reply is delivered to its app.
     */
    private fun handleBandCommand(command: NotificationCodec.BandCommand) {
        when (command) {
            is NotificationCodec.BandCommand.Delete -> {
                val key = Forwarder.keyFor(command.sequence) ?: return
                // Forget first: dismissing on the phone reposts a removal,
                // and this entry is already gone from the band.
                Forwarder.forget(key)
                lastSent.remove(key)
                Forwarder.dismissOnPhone(key)
            }
            NotificationCodec.BandCommand.ClearAll -> {
                // The band also echoes the clear this app just sent (e.g. on a
                // resync); acting on the echo would wipe the phone's shade.
                if (System.currentTimeMillis() - lastClearAllFromMobile < CLEAR_ECHO_MS) return
                // Same as above: the mappings go before the phone clears.
                Forwarder.clearMappings()
                lastSent.clear()
                Forwarder.dismissAllOnPhone()
            }
            is NotificationCodec.BandCommand.ShowOnPhone -> {
                Forwarder.keyFor(command.sequence)?.let { Forwarder.openOnPhone(it) }
            }
            is NotificationCodec.BandCommand.Reply -> sink.reply(command.sequence, command.text)
        }
    }

    /**
     * After a (re)connect the band still shows the entries from the previous
     * link, and notifications posted while it was down were never sent. The
     * band's list is cleared and the phone's current notifications are
     * mirrored silently (no popups for old messages).
     */
    private fun resyncNotifications() {
        val t = transport ?: return
        if (!connected) return
        Forwarder.clearMappings()
        lastSent.clear()
        // The band's icon registry is re-announced like in the reference
        // implementation; the rendered bitmaps stay cached.
        syncedAppIcons.clear()
        lastClearAllFromMobile = System.currentTimeMillis()
        t.send(Services.NOTIFICATION, NotificationCodec.clearAllFromMobile())
        val shown = Forwarder.snapshot()
        if (shown.isEmpty()) return
        append("Восстановление уведомлений: ${shown.size}")
        shown.forEach { sendNotification(t, it, popup = false) }
    }

    private fun onSetupComplete(t: BandTransport) {
        status = "Настройка завершена"
        t.send(Services.SETTINGS, BandMessages.batteryRequest())
        postForConnection(400) { it.send(Services.HEALTH, HealthMessages.hostProbe()) }
        postForConnection(700) { requestGoalsOn(it) }
        postForConnection(650) { it.send(Services.NOTIFICATION, NotificationCodec.capabilityRequest()) }
        postForConnection(900) {
            it.send(Services.SETTINGS, BandMessages.fullSettingsRequest())
            it.send(Services.WATCHFACE, BandMessages.currentFaceRequest())
        }
        postForConnection(1200) { refreshFaceListOn(it) }
        postForConnection(1500) { it.send(SERVICE_QUICK_MESSAGES, byteArrayOf(0x00)) }
        postForConnection(1800) { refreshMenuOrdersOn(it) }
        // Periodic health sync for this connection only: ten rounds two
        // minutes apart, then a final battery read. They stop with the link.
        repeat(10) { round ->
            postForConnection(120_000L * (round + 1)) { syncNowOn(it) }
        }
        postForConnection(60_000) { it.send(Services.SETTINGS, BandMessages.batteryRequest()) }
        // Safety net: if the band never answers the capability request, the
        // icon-format reply never schedules a resync, and notifications that
        // arrived during the outage would stay unmirrored. Resync anyway,
        // once per connection, after a delay that outlasts the normal path.
        postForConnection(CAPABILITY_FALLBACK_MS) {
            if (awaitingCapability) {
                append("Нет ответа о формате иконок, восстановление уведомлений без него")
                awaitingCapability = false
                resyncNotifications()
            }
        }
    }

    private fun requestGoalsOn(t: BandTransport) {
        t.send(Services.HEALTH, ActivityGoals.request())
        append("Запрос целей активности")
    }

    private fun refreshMenuOrdersOn(t: BandTransport) {
        t.send(SERVICE_WIDGETS, OrderCodecs.widgetsRequest())
        t.send(SERVICE_QUICK_PANEL, OrderCodecs.quickPanelRequest())
        t.send(SERVICE_APPS, OrderCodecs.appsRequest())
    }

    private fun syncNowOn(t: BandTransport) {
        t.send(Services.HEALTH, HealthMessages.hostProbe())
        healthSequence = (healthSequence + 1) and 0xFFFF
        t.send(Services.HEALTH, HealthMessages.requestData(healthSequence))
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

    /** Band media requests (service 9): now-playing, transport keys, volume. */
    private fun handleMedia(t: BandTransport, payload: ByteArray) {
        val request = MediaMessages.requestId(payload)
        if (request != null) {
            when (request) {
                MediaMessages.Request.METADATA -> {
                    t.send(Services.MEDIA, MediaMessages.metadataResponse(mediaBridge.snapshot().metadata))
                    append("Медиа: запрос метаданных")
                }
                MediaMessages.Request.PLAYBACK_STATE -> {
                    t.send(Services.MEDIA, MediaMessages.playbackStateResponse(mediaBridge.snapshot().state))
                    append("Медиа: запрос состояния")
                }
                MediaMessages.Request.VOLUME_CONTROL -> {
                    val snapshot = mediaBridge.snapshot()
                    t.send(Services.MEDIA, MediaMessages.volumeInfoResponse(snapshot.volume))
                }
                else -> append("Медиа: запрос $request")
            }
            return
        }
        val command = MediaMessages.parseCommand(payload, mediaBridge.isPlaying()) ?: return
        append("Медиа: ${mediaBridge.execute(command)}")
    }

    /** Band weather requests (service 5): answer with the local forecast. */
    private fun handleWeather(t: BandTransport, payload: ByteArray) {
        when (WeatherMessages.parseRequest(payload)) {
            WeatherMessages.Request.AddLocation -> {
                append("Погода: часы просят текущее местоположение")
                sendForecast(t)
            }
            WeatherMessages.Request.Refresh -> {
                sendForecast(t)
                append("Погода: прогноз отправлен")
            }
            null -> Unit
        }
    }

    /**
     * Fetches the Open-Meteo forecast for the phone's last known location
     * off the main thread and sends it to the band. Falls back to the
     * placeholder when the location or the network is unavailable.
     */
    private fun sendForecast(t: BandTransport) {
        val location = lastLocation()
        if (location == null) {
            t.send(Services.WEATHER, WeatherMessages.weatherResponse(placeholderForecast()))
            append("Погода: местоположение неизвестно, отправлен плейсхолдер")
            return
        }
        Thread {
            val forecast = weatherSource.fetch(location.first, location.second)
            handler.post {
                if (forecast != null) {
                    t.send(Services.WEATHER, WeatherMessages.weatherResponse(forecast))
                    append("Погода: прогноз ${forecast.current.temperatureC} °C")
                } else {
                    t.send(Services.WEATHER, WeatherMessages.weatherResponse(placeholderForecast()))
                    append("Погода: нет сети, отправлен плейсхолдер")
                }
            }
        }.start()
    }

    /** Last known coordinates from the system location manager, or null. */
    @SuppressLint("MissingPermission")
    private fun lastLocation(): Pair<Double, Double>? {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return null
        val manager = context.getSystemService(android.content.Context.LOCATION_SERVICE)
            as? android.location.LocationManager ?: return null
        val location = runCatching {
            manager.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                ?: manager.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
        }.getOrNull() ?: return null
        return location.latitude to location.longitude
    }

    /** Placeholder forecast when the location or the network is unavailable. */
    private fun placeholderForecast(): WeatherMessages.Forecast {
        val now = System.currentTimeMillis() / 1000
        return WeatherMessages.Forecast(
            current = WeatherMessages.Current(
                temperatureC = 0,
                condition = WeatherMessages.Condition.CLOUDY,
            ),
            daily = listOf(
                WeatherMessages.Daily(
                    epochSec = now,
                    highC = 0,
                    lowC = 0,
                    condition = WeatherMessages.Condition.CLOUDY,
                ),
            ),
        )
    }
}

/** Small adapter so the UI code reads samples uniformly. */
private object VitalSamples {
    fun parseHeartRate(packet: ByteArray): Int? {
        val samples = Vitals.parseHeartRate(packet)
        return samples.lastOrNull()?.value?.takeIf { it in 25..250 }
    }
}
