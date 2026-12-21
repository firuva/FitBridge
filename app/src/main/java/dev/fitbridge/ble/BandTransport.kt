package dev.fitbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.fitbridge.protocol.SapFraming
import java.util.LinkedList
import java.util.UUID

/**
 * Own implementation of the Galaxy Fit 3 transport: connects over BLE, finds
 * the Samsung Accessory service, performs the capability handshake and moves
 * framed messages in both directions.
 *
 * All state is touched on the main thread only: the GATT callbacks arrive on a
 * binder thread, so they are posted to the main handler before they mutate
 * anything. This serializes them with the watchdog, the handshake timeouts
 * and the write queue drain that run there too.
 */
class BandTransport(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady(transportMtu: Int)
        fun onPeer(peer: PeerInfo)
        fun onMessage(service: Int, payload: ByteArray)
        fun onLog(line: String)
        fun onDisconnected()

        /**
         * The link has been silent for a while: send a cheap request so a live
         * band answers and a dead one is detected by the watchdog.
         */
        fun onLinkStalled()
    }

    /** Identity the band announces in its capability (peer description) frame. */
    data class PeerInfo(
        val protocolVersion: Int,
        val softwareVersion: Int,
        val configCode: Int,
        val peerId: String,
        val csdu: Int,
        val apdu: Int,
        val product: String,
        val manufacturer: String,
        val friendlyName: String,
    )

    companion object {
        const val TAG = "FitBridge"
        val SERVICE: UUID = UUID.fromString("00001a1a-0000-1000-8000-00805f9b34fb")
        val NOTIFY: UUID = UUID.fromString("797ae4e9-2e58-4fe8-b48d-b5c79599fb9b")
        val WRITE: UUID = UUID.fromString("63e30bad-4206-4596-839f-e47cbf7a4b5d")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Pause between writes when the band does not acknowledge them. */
        private const val WRITE_INTERVAL_MS = 250L

        /** A write whose GATT callback never arrives must not stall the queue. */
        private const val WRITE_TIMEOUT_MS = 5_000L

        /** Smallest useful ATT MTU: the capability reply alone is 105 bytes. */
        private const val MIN_ATT_MTU = 108

        /** How often the watchdog checks whether the link is still alive. */
        private const val WATCHDOG_TICK_MS = 5_000L

        /** A GATT connection that never reaches the handshake is useless. */
        private const val HANDSHAKE_TIMEOUT_MS = 15_000L

        /**
         * How long the stack may take to report the connection at all: the
         * connectGatt callback can be lost (adapter off, band gone), and the
         * handshake timeout only starts once it arrives.
         */
        private const val CONNECT_TIMEOUT_MS = 20_000L

        /** Service discovery after the MTU step must also finish eventually. */
        private const val DISCOVERY_TIMEOUT_MS = 15_000L
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val handler = Handler(Looper.getMainLooper())
    private val writeQueue = LinkedList<ByteArray>()

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var transportMtu = 500
    private var ready = false
    private var writeInFlight = false
    private var writeGeneration = 0
    private var acknowledgedWrites = false

    // Incoming message reassembly (one message at a time).
    private var incomingService = -1
    private var incoming = mutableListOf<Byte>()
    private var expectedFragment = 0

    // Reconnect state: deliberate disconnects clear the address.
    private var lastAddress: String? = null
    private val reconnectPolicy = ReconnectPolicy()
    private var reconnectScheduled = false
    private var reconnectToken = 0

    // Liveness is judged by traffic, not by the GATT state: the stack keeps
    // reporting "connected" long after the band is out of range.
    private val watchdog = LinkWatchdog()
    private var watchdogRunning = false
    private var handshakeToken = 0

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        lastAddress = address
        stopWatchdog()
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            listener.onLog("Bluetooth выключен, переподключение позже")
            scheduleReconnect()
            return
        }
        val device: BluetoothDevice = runCatching { adapter.getRemoteDevice(address) }
            .getOrElse {
                listener.onLog("Неверный адрес часов $address")
                scheduleReconnect()
                return
            }
        listener.onLog("Connecting to $address")
        // Tear the previous connection down completely: closing a GATT while
        // it is still connecting leaves its callbacks racing the new one.
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        armConnectTimeout()
        gatt = runCatching {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrElse {
            listener.onLog("Не удалось начать подключение: ${it.message}")
            scheduleReconnect()
            return
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        lastAddress = null
        reconnectScheduled = false
        reconnectToken++
        reconnectPolicy.reset()
        ready = false
        writeGeneration++
        writeInFlight = false
        writeQueue.clear()
        stopWatchdog()
        handshakeToken++
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    /**
     * The stack may never report the connection: without this the session
     * would wait forever instead of reconnecting with backoff.
     */
    private fun armConnectTimeout() {
        handshakeToken++
        val token = handshakeToken
        handler.postDelayed({
            if (token == handshakeToken && gatt != null && !ready) {
                listener.onLog("Подключение не завершилось, переподключение")
                dropLink()
            }
        }, CONNECT_TIMEOUT_MS)
    }

    /** Runs [watchdog] every [WATCHDOG_TICK_MS] and acts on its verdict. */
    private fun startWatchdog() {
        if (watchdogRunning) return
        watchdogRunning = true
        watchdog.onConnected(SystemClock.elapsedRealtime())
        handler.postDelayed(watchdogTick, WATCHDOG_TICK_MS)
    }

    private fun stopWatchdog() {
        watchdogRunning = false
        watchdog.onDisconnected()
        handler.removeCallbacks(watchdogTick)
    }

    private val watchdogTick = object : Runnable {
        override fun run() {
            if (!watchdogRunning) return
            val now = SystemClock.elapsedRealtime()
            when (watchdog.tick(now)) {
                LinkWatchdog.Action.PROBE -> {
                    listener.onLog(
                        "Нет ответа от часов ${watchdog.silentFor(now) / 1000} с, проверка связи",
                    )
                    listener.onLinkStalled()
                }
                LinkWatchdog.Action.RECONNECT -> {
                    listener.onLog("Часы не ответили на проверку, переподключение")
                    dropLink()
                    return
                }
                LinkWatchdog.Action.NONE -> Unit
            }
            handler.postDelayed(this, WATCHDOG_TICK_MS)
        }
    }

    /** Closes a link that looks alive to the stack but carries nothing. */
    private fun dropLink() {
        val g = gatt
        // A second drop (watchdog plus handshake timeout) must not schedule a
        // second reconnect for the same link.
        if (g == null && !ready) return
        ready = false
        handshakeToken++
        writeInFlight = false
        writeGeneration++
        writeQueue.clear()
        incomingService = -1
        incoming = mutableListOf()
        stopWatchdog()
        listener.onDisconnected()
        g?.disconnect()
        g?.close()
        gatt = null
        scheduleReconnect()
    }

    /** Exponential backoff (see [ReconnectPolicy]), cancelled by [disconnect]. */
    private fun scheduleReconnect() {
        val address = lastAddress ?: return
        if (reconnectScheduled) return
        reconnectScheduled = true
        val capped = reconnectPolicy.nextDelayMs()
        val token = ++reconnectToken
        listener.onLog("Reconnecting in ${capped / 1000}s")
        handler.postDelayed({
            if (token != reconnectToken) return@postDelayed
            reconnectScheduled = false
            if (lastAddress == address) connect(address)
        }, capped)
    }

    /**
     * Sends a message, fragmenting it when it does not fit in one write.
     * Returns false when the link is not ready and the message was dropped,
     * so the caller does not record state for a message the band never saw.
     */
    fun send(service: Int, message: ByteArray): Boolean {
        if (!ready) {
            listener.onLog("Not ready, dropping message for service $service")
            return false
        }
        // Real traffic restarts the short detection window: the link is in
        // active use, so silence is suspicious again.
        watchdog.onAppTraffic()
        val frames = runCatching { SapFraming.fragment(service, message, transportMtu) }
            .getOrElse {
                listener.onLog("Cannot frame message for service $service: ${it.message}")
                return false
            }
        android.util.Log.i(
            TAG,
            "TX svc=$service ${message.joinToString(" ") { String.format("%02x", it.toInt() and 0xFF) }}",
        )
        synchronized(writeQueue) {
            frames.forEach { writeQueue.add(it) }
        }
        handler.post { drainQueue() }
        return true
    }

    /** Posts a GATT callback onto the main thread, where all state lives. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            onMain { handleConnectionStateChange(g, newState) }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            onMain { handleMtuChanged(g, mtu, status) }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            onMain { handleServicesDiscovered(g, status) }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (g !== gatt) return
            onMain { handleIncoming(value) }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            onMain { handleIncoming(value) }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            onMain { handleWriteResult(g, status) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleConnectionStateChange(g: BluetoothGatt, newState: Int) {
        if (g !== gatt) return // stale callback from a previous connection
        if (newState == BluetoothGatt.STATE_CONNECTED) {
            listener.onLog("Connected, requesting MTU")
            runCatching { g.requestMtu(517) }
            // A connection that never completes the handshake is dead
            // even though the stack reports it as connected.
            handshakeToken++
            val token = handshakeToken
            handler.postDelayed({
                if (token == handshakeToken && g === gatt && !ready) {
                    listener.onLog("Рукопожатие не завершилось, переподключение")
                    dropLink()
                }
            }, HANDSHAKE_TIMEOUT_MS)
        } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
            handshakeToken++
            ready = false
            stopWatchdog()
            // Frames queued for the dead link must not leak into the next
            // connection: their session state (acks, sequences) is gone.
            writeInFlight = false
            writeGeneration++
            writeQueue.clear()
            incomingService = -1
            incoming = mutableListOf()
            listener.onDisconnected()
            scheduleReconnect()
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
        if (g !== gatt) return
        listener.onLog("MTU changed: $mtu (status $status)")
        if (status == BluetoothGatt.GATT_SUCCESS && mtu < MIN_ATT_MTU) {
            // Too small for the 105-byte capability frame: give up cleanly
            // so the reconnect logic starts over instead of a dead link.
            listener.onLog("ATT MTU too small ($mtu < $MIN_ATT_MTU), disconnecting")
            runCatching { g.disconnect() }
            return
        }
        if (runCatching { g.discoverServices() }.getOrDefault(false)) {
            handshakeToken++
            val token = handshakeToken
            handler.postDelayed({
                if (token == handshakeToken && g === gatt && !ready) {
                    listener.onLog("Обнаружение услуг не завершилось, переподключение")
                    dropLink()
                }
            }, DISCOVERY_TIMEOUT_MS)
        } else {
            listener.onLog("Не удалось запустить обнаружение услуг, переподключение")
            dropLink()
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleServicesDiscovered(g: BluetoothGatt, status: Int) {
        if (g !== gatt) return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            listener.onLog("Service discovery failed: $status")
            dropLink()
            return
        }
        val service = g.getService(SERVICE)
        if (service == null) {
            listener.onLog("Samsung Accessory service 1A1A not found")
            dropLink()
            return
        }
        writeChar = service.getCharacteristic(WRITE)
        val notify = service.getCharacteristic(NOTIFY)
        if (writeChar == null || notify == null) {
            listener.onLog("Required characteristics missing")
            dropLink()
            return
        }
        acknowledgedWrites = writeChar!!.properties and
            BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        g.setCharacteristicNotification(notify, true)
        val descriptor = notify.getDescriptor(CCCD)
        if (descriptor != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                run {
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    g.writeDescriptor(descriptor)
                }
            }
        }
        listener.onLog("Subscribed to notifications, waiting for capability request")
    }

    private fun handleWriteResult(g: BluetoothGatt, status: Int) {
        // A late callback from a write that already timed out must not
        // release the next queued write: only the latest write counts.
        if (g !== gatt || !writeInFlight) return
        writeInFlight = false
        if (status != BluetoothGatt.GATT_SUCCESS) {
            listener.onLog("Write status $status")
        }
        // Acknowledged writes advance on the ack; unacknowledged ones need
        // a fixed pace so the band is not flooded.
        val delay = if (acknowledgedWrites) 0L else WRITE_INTERVAL_MS
        handler.postDelayed({ drainQueue() }, delay)
    }

    /**
     * Parses the capability frame. Byte 0 is the length, so the peer
     * description starts at byte 1: [1] type (20 = offer), [2..3] protocol
     * version, [4..5] software version, [6] config code, [7..42] peer id,
     * [43] mode, [44..45] CSDU, [46..49] APDU, [50..65] product,
     * [66..81] manufacturer, [82..97] friendly name (fixed 16-byte strings).
     */
    private fun parsePeer(frame: ByteArray): PeerInfo? {
        if (frame.size < 98) return null
        fun u16(offset: Int) = ((frame[offset].toInt() and 0xFF) shl 8) or
            (frame[offset + 1].toInt() and 0xFF)
        fun u32(offset: Int) = (u16(offset).toLong() shl 16) or u16(offset + 2).toLong()
        fun text(offset: Int): String =
            String(frame, offset, 16, Charsets.ISO_8859_1).trimEnd('\u0000', ' ').trim()
        // Fixed-size fields are padded, and peer ids can hold embedded NULs;
        // keep only printable characters so they are safe to display.
        fun clean(value: String): String =
            value.filter { it.code in 32..126 }.trim()
        return PeerInfo(
            protocolVersion = u16(2),
            softwareVersion = u16(4),
            configCode = frame[6].toInt() and 0xFF,
            peerId = clean(String(frame, 7, 36, Charsets.ISO_8859_1)),
            csdu = u16(44),
            apdu = u32(46).toInt(),
            product = clean(text(50)),
            manufacturer = clean(text(66)),
            friendlyName = clean(text(82)),
        )
    }

    private fun handleIncoming(frame: ByteArray) {
        // Any frame proves the link is alive; it also answers a pending probe.
        if (ready) watchdog.onTraffic(SystemClock.elapsedRealtime())
        android.util.Log.i(TAG, "RX raw ${frame.size}B ${frame.joinToString(" ") { String.format("%02x", it.toInt() and 0xFF) }}")
        if (!ready) {
            // Handshake: the band sends a raw 105-byte capability request
            // (byte 0 = 104, byte 1 = 0x14), not a framed message.
            if (frame.size == 105 && (frame[0].toInt() and 0xFF) == 104 &&
                (frame[1].toInt() and 0xFF) == 0x14
            ) {
                val mtu = ((frame[0x2c].toInt() and 0xFF) shl 8) or (frame[0x2d].toInt() and 0xFF)
                if (mtu in 15..500) transportMtu = mtu
                parsePeer(frame)?.let { listener.onPeer(it) }
                val reply = frame.copyOf()
                reply[1] = 0x15
                listener.onLog("Capability request received, transport MTU $transportMtu")
                synchronized(writeQueue) { writeQueue.add(reply) }
                handler.post { drainQueue() }
                ready = true
                handshakeToken++
                reconnectPolicy.reset()
                // The handshake proves the link is alive: start the watchdog
                // that detects a silent link later.
                startWatchdog()
                listener.onReady(transportMtu)
            } else {
                listener.onLog("Unexpected pre-handshake data: ${frame.size} bytes")
            }
            return
        }

        val parsed = runCatching { SapFraming.parse(frame, transportMtu) }.getOrElse {
            listener.onLog("Bad frame: ${it.message}")
            return
        }
        when (parsed.kind) {
            SapFraming.KIND_SINGLE -> listener.onMessage(parsed.service ?: return, parsed.payload)
            SapFraming.KIND_FIRST -> {
                incomingService = parsed.service ?: -1
                incoming = parsed.payload.toMutableList()
                expectedFragment = 1
            }
            SapFraming.KIND_CONTINUE -> {
                // A missing fragment corrupts the message: drop it instead of
                // gluing the tail onto stale data.
                if (incomingService >= 0 && parsed.fragment == expectedFragment) {
                    incoming.addAll(parsed.payload.toList())
                    expectedFragment++
                } else {
                    incomingService = -1
                    incoming = mutableListOf()
                }
            }
            SapFraming.KIND_LAST -> {
                if (incomingService >= 0 && parsed.fragment == expectedFragment) {
                    incoming.addAll(parsed.payload.toList())
                    listener.onMessage(incomingService, incoming.toByteArray())
                } else if (incomingService >= 0) {
                    listener.onLog("Dropped incomplete message for service $incomingService")
                }
                incomingService = -1
                incoming = mutableListOf()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainQueue() {
        val g = gatt ?: return
        val characteristic = writeChar ?: return
        if (writeInFlight) return
        val frame = synchronized(writeQueue) { writeQueue.poll() } ?: return

        writeInFlight = true
        writeGeneration++
        val generation = writeGeneration
        // If the stack never calls back (seen on old phones), free the queue
        // so the next frame can go instead of stalling forever.
        handler.postDelayed({
            if (writeInFlight && generation == writeGeneration) {
                writeInFlight = false
                listener.onLog("Write callback timed out")
                drainQueue()
            }
        }, WRITE_TIMEOUT_MS)
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val writeType = if (characteristic.properties and
                BluetoothGattCharacteristic.PROPERTY_WRITE != 0
            ) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            runCatching {
                g.writeCharacteristic(characteristic, frame, writeType)
            }.getOrDefault(BluetoothGatt.GATT_FAILURE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                characteristic.writeType = if (characteristic.properties and
                    BluetoothGattCharacteristic.PROPERTY_WRITE != 0
                ) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                }
                characteristic.value = frame
                runCatching { g.writeCharacteristic(characteristic) }.getOrDefault(false)
            }
        }
        if (!ok) {
            writeInFlight = false
            listener.onLog("Write failed")
        }
    }
}
