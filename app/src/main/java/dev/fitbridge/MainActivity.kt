package dev.fitbridge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fitbridge.ble.BlePermissions
import dev.fitbridge.ble.FitBleClient
import dev.fitbridge.ble.FoundDevice
import dev.fitbridge.ble.GattServiceInfo

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                FitBridgeScreen(
                    requestPermissions = {
                        permissionLauncher.launch(BlePermissions.required())
                    },
                    context = this,
                )
            }
        }
    }
}

@Composable
private fun FitBridgeScreen(
    requestPermissions: () -> Unit,
    context: android.content.Context,
) {
    val devices = remember { mutableStateListOf<FoundDevice>() }
    val services = remember { mutableStateListOf<GattServiceInfo>() }
    var status by remember { mutableStateOf("Ready") }
    var connectedAddress by remember { mutableStateOf<String?>(null) }

    val client = remember {
        FitBleClient(
            context = context,
            onDevice = { found ->
                val index = devices.indexOfFirst { it.address == found.address }
                if (index >= 0) devices[index] = found else devices.add(found)
            },
            onStatus = { status = it },
            onServices = { list ->
                services.clear()
                services.addAll(list)
            },
        )
    }

    val permissionsOk = BlePermissions.granted(context)

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("FitBridge", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Bridge for Galaxy Fit 3",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Status: $status", fontSize = 13.sp)

            if (!permissionsOk) {
                Button(onClick = requestPermissions) { Text("Grant Bluetooth permissions") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        devices.clear()
                        client.startScan()
                    }) { Text("Scan") }
                    Button(onClick = { client.stopScan() }) { Text("Stop") }
                }
            }

            if (connectedAddress != null) {
                Text(
                    "GATT services (${services.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(services) { service ->
                        Text(
                            "${service.uuid}\n  chars: ${service.characteristicCount}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(devices, key = { it.address }) { device ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column {
                                        Text(device.name ?: "(no name)")
                                        Text(
                                            "${device.address}  RSSI ${device.rssi}",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                    Button(onClick = {
                                        connectedAddress = device.address
                                        services.clear()
                                        client.connect(device.address)
                                    }) { Text("Connect") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
