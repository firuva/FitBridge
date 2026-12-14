package dev.fitbridge

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fitbridge.ble.BandTransport
import dev.fitbridge.ble.BlePermissions
import dev.fitbridge.protocol.SaMessages
import dev.fitbridge.session.BandMessages
import dev.fitbridge.session.HealthChunkReceiver
import dev.fitbridge.session.HealthMessages
import dev.fitbridge.session.HealthPackets
import dev.fitbridge.session.PedometerIntervals
import dev.fitbridge.session.Sleep
import dev.fitbridge.session.Vitals
import dev.fitbridge.session.Services

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                FitBridgeScreen(
                    context = this,
                    requestPermissions = { permissionLauncher.launch(BlePermissions.required()) },
                )
            }
        }
    }
}

@Composable
private fun FitBridgeScreen(context: Context, requestPermissions: () -> Unit) {
    var log by remember { mutableStateOf(listOf<String>()) }
    var status by remember { mutableStateOf("Ready") }
    var battery by remember { mutableStateOf<Int?>(null) }
    var charging by remember { mutableStateOf(0) }
    var firmware by remember { mutableStateOf<String?>(null) }
    var steps by remember { mutableStateOf<Int?>(null) }
    var heartRate by remember { mutableStateOf<Int?>(null) }
    var sleepMinutes by remember { mutableStateOf<Int?>(null) }
    var peerInfo by remember { mutableStateOf<BandTransport.PeerInfo?>(null) }
    var connected by remember { mutableStateOf(false) }

    fun append(line: String) {
        log = (log + line).takeLast(200)
    }

    val chunkReceiver = remember {
        HealthChunkReceiver { complete ->
            // Each chunk carries one health packet; dispatch by its type.
            val type = HealthPackets.typeOf(complete)
            append("Health payload complete: ${complete.size} bytes, type $type")
            when (type) {
                HealthPackets.TYPE_PEDOMETER -> {
                    val records = PedometerIntervals.parse(complete)
                    if (records.isNotEmpty()) {
                        val today = java.util.Calendar.getInstance().apply {
                            set(java.util.Calendar.HOUR_OF_DAY, 0)
                            set(java.util.Calendar.MINUTE, 0)
                            set(java.util.Calendar.SECOND, 0)
                            set(java.util.Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        val total = records.filter { it.startMillis >= today }.sumOf { it.steps }
                        steps = total
                        append("Pedometer records: ${records.size}, steps today: $total")
                    }
                }
                HealthPackets.TYPE_HEART_RATE -> {
                    val samples = Vitals.parseHeartRate(complete)
                    if (samples.isNotEmpty()) {
                        heartRate = samples.maxOf { it.value }
                        append("Heart rate samples: ${samples.size}, latest ${samples.last().value}")
                    }
                }
                HealthPackets.TYPE_SLEEP -> {
                    val minutes = Sleep.parseMinutes(complete)
                    sleepMinutes = minutes
                    append("Sleep: $minutes minutes")
                }
            }
        }
    }

    val transportRef = remember { arrayOfNulls<BandTransport>(1) }
    val transport = remember {
        BandTransport(
            context = context,
            listener = object : BandTransport.Listener {
                override fun onReady(transportMtu: Int) {
                    status = "Session ready (MTU $transportMtu)"
                    // The band is passive: the phone opens the setup sequence.
                    Handler(Looper.getMainLooper()).postDelayed({
                        append("TX WatchInfo")
                        transportRef[0]?.send(Services.OOBE, BandMessages.watchInfo())
                    }, 250)
                }

                override fun onPeer(peer: BandTransport.PeerInfo) {
                    peerInfo = peer
                }

                override fun onMessage(service: Int, payload: ByteArray) {
                    val transport = transportRef[0] ?: return
                    append("RX svc=$service ${BandMessages.describe(payload)}")
                    when (service) {
                        Services.OOBE -> {
                            val header = payload.firstOrNull()?.toInt()?.and(0xFF) ?: return
                            when (header) {
                                0x41 -> {
                                    firmware = BandMessages.firmwareFromWatchInfo(payload)
                                    transport.send(Services.OOBE, BandMessages.deviceStatus())
                                }
                                0x42 -> {
                                    transport.send(Services.OOBE, BandMessages.initSettings())
                                }
                                0x43 -> {
                                    transport.send(Services.OOBE, BandMessages.userAgreement())
                                }
                                0x44 -> {
                                    append("Setup complete")
                                    transport.send(Services.SETTINGS, BandMessages.batteryRequest())
                                    // Open the health session: the host probe asks
                                    // the band for its health capabilities.
                                    var healthSeq = 0
                                    fun pollHealth() {
                                        transportRef[0]?.send(Services.HEALTH, HealthMessages.hostProbe())
                                        healthSeq = (healthSeq + 1) and 0xFFFF
                                        transportRef[0]?.send(
                                            Services.HEALTH,
                                            HealthMessages.requestData(healthSeq),
                                        )
                                    }
                                    Handler(Looper.getMainLooper()).postDelayed(
                                        { pollHealth() },
                                        400,
                                    )
                                    // The band holds batches until asked; poll again
                                    // periodically while the screen is connected.
                                    repeat(10) { round ->
                                        Handler(Looper.getMainLooper()).postDelayed(
                                            { pollHealth() },
                                            120_000L * (round + 1),
                                        )
                                    }
                                    // Keep the battery reading fresh while connected.
                                    Handler(Looper.getMainLooper()).postDelayed({
                                        transportRef[0]?.send(
                                            Services.SETTINGS,
                                            BandMessages.batteryRequest(),
                                        )
                                    }, 60_000)
                                }
                            }
                        }
                        Services.SETTINGS -> {
                            BandMessages.parseBattery(payload)?.let {
                                battery = it.percent
                                charging = it.charging
                                status = "Battery ${it.percent}%"
                            }
                        }
                        Services.HEALTH -> {
                            if (chunkReceiver.isChunk(payload)) {
                                chunkReceiver.push(payload)?.let { ack ->
                                    transport.send(Services.HEALTH, ack)
                                }
                                return
                            }
                            val header = payload.firstOrNull()?.toInt()?.and(0xFF) ?: return
                            val id = SaMessages.messageId(header)
                            val sequence = HealthMessages.sequenceOf(payload) ?: 0
                            when (id) {
                                HealthMessages.Command.SYNC_DATA -> {
                                    // Store first, then confirm the batch.
                                    HealthMessages.parsePedometerSummary(payload)?.let { s ->
                                        steps = s.steps
                                        append("Steps today: ${s.steps}")
                                    }
                                    transport.send(
                                        Services.HEALTH,
                                        HealthMessages.syncDataAck(sequence),
                                    )
                                }
                                HealthMessages.Command.REQUEST_DATA -> {
                                    transport.send(
                                        Services.HEALTH,
                                        HealthMessages.requestDataReply(sequence),
                                    )
                                }
                                HealthMessages.Command.WEARABLE_REQUEST_CAPABILITY -> {
                                    transport.send(
                                        Services.HEALTH,
                                        HealthMessages.wearableCapabilityReply(sequence),
                                    )
                                }
                                HealthMessages.Command.GM_REQUEST_CAPABILITY -> {
                                    transport.send(
                                        Services.HEALTH,
                                        HealthMessages.gmCapabilityReply(sequence, 0x0433),
                                    )
                                }
                                HealthMessages.Command.CHECK_STATUS -> {
                                    transport.send(
                                        Services.HEALTH,
                                        SaMessages.builder(SaMessages.variableResponse(id))
                                            .short(HealthMessages.Param.SEQ, sequence)
                                            .build(),
                                    )
                                }
                            }
                        }
                    }
                }

                override fun onLog(line: String) {
                    append(line)
                    status = line
                }

                override fun onDisconnected() {
                    connected = false
                    status = "Disconnected"
                }
            },
        )
    }
    transportRef[0] = transport

    val permissionsOk = BlePermissions.granted(context)
    val pairedFit3 = remember {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        @Suppress("MissingPermission")
        manager.adapter?.bondedDevices
            ?.firstOrNull { it.name?.contains("Fit3") == true || it.name?.contains("Galaxy Fit") == true }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("FitBridge", style = MaterialTheme.typography.headlineMedium)
            Text("Bridge for Galaxy Fit 3", style = MaterialTheme.typography.bodyMedium)

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Status: $status", fontSize = 13.sp)
                    Text(
                        "Battery: ${battery?.let { "$it%" } ?: "–"}" +
                            if (charging > 0) " (charging)" else "",
                    )
                    Text("Firmware: ${firmware ?: "–"}")
                    Text("Steps today: ${steps?.toString() ?: "–"}")
                    Text("Heart rate: ${heartRate?.let { "$it bpm" } ?: "–"}")
                    Text("Sleep: ${sleepMinutes?.let { "${it / 60} h ${it % 60} min" } ?: "–"}")
                    Text(
                        "Paired band: ${pairedFit3?.let { "${it.name} (${it.address})" } ?: "none found"}",
                        fontSize = 12.sp,
                    )
                    peerInfo?.let { p ->
                        Text(
                            "Peer: ${p.product} by ${p.manufacturer} · proto ${p.protocolVersion} · " +
                                "CSDU ${p.csdu} · APDU ${p.apdu}",
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            if (!permissionsOk) {
                Button(onClick = requestPermissions) { Text("Grant Bluetooth permissions") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !connected && pairedFit3 != null,
                        onClick = {
                            connected = true
                            append("Connect to ${pairedFit3?.address}")
                            pairedFit3?.let { transport.connect(it.address) }
                        },
                    ) { Text("Connect") }
                    Button(
                        enabled = connected,
                        onClick = {
                            transport.disconnect()
                            connected = false
                        },
                    ) { Text("Disconnect") }
                }
            }

            Text("Log", style = MaterialTheme.typography.titleMedium)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                log.forEach { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}
