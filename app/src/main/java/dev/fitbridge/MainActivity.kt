package dev.fitbridge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fitbridge.band.BandSession
import dev.fitbridge.ble.BlePermissions

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                FitBridgeApp(
                    requestPermissions = { permissionLauncher.launch(BlePermissions.required()) },
                )
            }
        }
    }
}

private enum class Tab(val label: String) {
    HOME("Главная"),
    BAND("Браслет"),
    LOG("Журнал"),
}

@Composable
private fun FitBridgeApp(requestPermissions: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val session = remember { BandSession(context) }
    var tab by remember { mutableStateOf(Tab.HOME) }
    val permissionsOk = BlePermissions.granted(context)
    val pairedBand = remember {
        val manager = context.getSystemService(android.content.Context.BLUETOOTH_SERVICE)
            as android.bluetooth.BluetoothManager
        @Suppress("MissingPermission")
        manager.adapter?.bondedDevices
            ?.firstOrNull { it.name?.contains("Fit3") == true || it.name?.contains("Galaxy Fit") == true }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .background(
                                        if (tab == entry) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline,
                                        CircleShape,
                                    ),
                            )
                        },
                        label = { Text(entry.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("FitBridge", style = MaterialTheme.typography.headlineSmall)
            when (tab) {
                Tab.HOME -> HomeTab(session, permissionsOk, requestPermissions, pairedBand)
                Tab.BAND -> BandTab(session, permissionOk = permissionsOk)
                Tab.LOG -> LogTab(session)
            }
        }
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { session.close() }
    }
}

@Composable
private fun HomeTab(
    session: BandSession,
    permissionsOk: Boolean,
    requestPermissions: () -> Unit,
    pairedBand: android.bluetooth.BluetoothDevice?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(session, pairedBand)
        MetricsGrid(session)
        if (!permissionsOk) {
            Button(onClick = requestPermissions) { Text("Разрешить Bluetooth") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !session.connected && pairedBand != null,
                    onClick = { pairedBand?.let { session.connect(it.address) } },
                ) { Text("Подключить") }
                OutlinedButton(
                    enabled = session.connected,
                    onClick = { session.disconnect() },
                ) { Text("Отключить") }
                TextButton(
                    enabled = session.connected,
                    onClick = { session.syncNow() },
                ) { Text("Синхронизировать") }
            }
        }
    }
}

@Composable
private fun StatusCard(session: BandSession, pairedBand: android.bluetooth.BluetoothDevice?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(
                            if (session.connected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            CircleShape,
                        ),
                )
                Text(
                    "  ${if (session.connected) "Подключено" else "Не подключено"}",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(session.status, fontSize = 12.sp)
            Text(
                "Часы: ${pairedBand?.let { "${it.name} · ${it.address}" } ?: "не найдены"}",
                fontSize = 12.sp,
            )
            session.peerInfo?.let {
                Text("Прошивка: ${session.firmware ?: "–"} · MTU ${it.csdu}", fontSize = 12.sp)
            } ?: Text("Прошивка: ${session.firmware ?: "–"}", fontSize = 12.sp)
        }
    }
}

@Composable
private fun MetricsGrid(session: BandSession) {
    val metrics = listOf(
        "Батарея" to session.battery?.let { "$it%" + if (session.charging > 0) " ⚡" else "" },
        "Шаги" to session.steps?.toString(),
        "Пульс" to session.heartRate?.let { "$it уд/мин" },
        "Сон" to session.sleepMinutes?.let { "${it / 60} ч ${it % 60} мин" },
    )
    metrics.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { (label, value) ->
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(label, fontSize = 12.sp)
                        Text(
                            value ?: "–",
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BandTab(session: BandSession, permissionOk: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Настройки часов", style = MaterialTheme.typography.titleMedium)
                val settings = session.bandSettings
                if (settings == null) {
                    Text("Подключитесь, чтобы прочитать настройки", fontSize = 12.sp)
                } else {
                    Text("Яркость: ${settings.brightness ?: "?"} / 10", fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = permissionOk && session.connected,
                            onClick = {
                                session.setBrightness(((settings.brightness ?: 5) - 1).coerceAtLeast(1))
                            },
                        ) { Text("−") }
                        OutlinedButton(
                            enabled = permissionOk && session.connected,
                            onClick = {
                                session.setBrightness(((settings.brightness ?: 5) + 1).coerceAtMost(10))
                            },
                        ) { Text("+") }
                    }
                    ToggleRow(
                        "Постоянный экран (AOD)",
                        settings.alwaysOnDisplay == 1,
                        enabled = session.connected,
                        onChange = { session.setDisplayToggle(9, it) },
                    )
                    ToggleRow(
                        "Экран при подъёме руки",
                        settings.raiseToWake == 1,
                        enabled = session.connected,
                        onChange = { session.setDisplayToggle(10, it) },
                    )
                    ToggleRow(
                        "Экран по касанию",
                        settings.touchToWake == 1,
                        enabled = session.connected,
                        onChange = { session.setDisplayToggle(11, it) },
                    )
                    Text("Тайм-аут экрана: ${settings.timeoutSeconds} с", fontSize = 13.sp)
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Циферблат", style = MaterialTheme.typography.titleMedium)
                val face = session.currentFace
                Text(
                    face?.let { "Текущий: id ${it.id}, стиль ${it.sampler}" }
                        ?: "Подключитесь, чтобы прочитать",
                    fontSize = 13.sp,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Уведомления", style = MaterialTheme.typography.titleMedium)
                Text("Переслано на часы: ${session.forwarded}", fontSize = 13.sp)
                Button(
                    enabled = session.connected,
                    onClick = { session.sendTestNotification() },
                ) { Text("Тестовое уведомление") }
                Text(
                    "Доступ к уведомлениям включается в настройках Android " +
                        "(«Доступ к уведомлениям»).",
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 13.sp)
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

@Composable
private fun LogTab(session: BandSession, modifier: Modifier = Modifier) {
    val state = rememberLazyListState()
    LaunchedEffect(session.log.size) {
        if (session.log.isNotEmpty()) state.scrollToItem(session.log.lastIndex)
    }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { session.clearLog() }) { Text("Очистить") }
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(session.log) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}
