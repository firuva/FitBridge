package dev.fitbridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fitbridge.band.BandSession
import dev.fitbridge.ble.BlePermissions
import dev.fitbridge.notifications.Forwarder
import dev.fitbridge.session.MediaMessages
import dev.fitbridge.session.NotificationCodec
import dev.fitbridge.session.OrderCodecs
import dev.fitbridge.session.Sleep

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                FitBridgeApp()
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
private fun FitBridgeApp() {
    val context = LocalContext.current
    val session = remember { BandSession(context) }
    var tab by remember { mutableStateOf(Tab.HOME) }
    var permissionTick by remember { mutableStateOf(0) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionTick++ }
    val permissionsOk = remember(permissionTick) { BlePermissions.granted(context) }
    val pairedBand = remember(permissionsOk) { findPairedBand(context) }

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
                Tab.HOME -> HomeTab(
                    session = session,
                    permissionsOk = permissionsOk,
                    requestPermissions = {
                        permissionLauncher.launch(BlePermissions.required())
                    },
                    pairedBand = pairedBand,
                )
                Tab.BAND -> BandTab(session, permissionOk = permissionsOk)
                Tab.LOG -> LogTab(session)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { session.close() }
    }
}

@SuppressLint("MissingPermission")
private fun findPairedBand(context: Context): BluetoothDevice? = runCatching {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    manager.adapter?.bondedDevices?.firstOrNull {
        it.name?.contains("Fit3") == true || it.name?.contains("Galaxy Fit") == true
    }
}.getOrNull()

// ---- Главная ----

@Composable
private fun HomeTab(
    session: BandSession,
    permissionsOk: Boolean,
    requestPermissions: () -> Unit,
    pairedBand: BluetoothDevice?,
    modifier: Modifier = Modifier,
) {
    val connecting = session.connected && session.peerInfo == null
    val ready = session.connected && session.peerInfo != null

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(session, pairedBand, connecting)
        MetricsGrid(session)
        SleepStagesCard(session)
        GoalsCard(session)

        if (!permissionsOk) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Нужен доступ к Bluetooth", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Без разрешения приложение не сможет найти и подключить часы.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = requestPermissions,
                    ) {
                        Text("Разрешить Bluetooth")
                    }
                }
            }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Подключение", style = MaterialTheme.typography.titleMedium)
                    if (pairedBand == null) {
                        EmptyHint(
                            "Часы не найдены - сопрягите их в настройках Bluetooth Android",
                        )
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = session.connected || pairedBand != null,
                        onClick = {
                            if (session.connected) {
                                session.disconnect()
                            } else {
                                pairedBand?.let { session.connect(it.address) }
                            }
                        },
                    ) {
                        Text(if (session.connected) "Отключить" else "Подключить")
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = ready,
                        onClick = { session.syncNow() },
                    ) {
                        Text("Синхронизировать")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    session: BandSession,
    pairedBand: BluetoothDevice?,
    connecting: Boolean,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    text = when {
                        connecting -> "Подключение…"
                        session.connected -> "Подключено"
                        else -> "Не подключено"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (connecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                text = pairedBand?.let { "Часы: ${it.name} · ${it.address}" }
                    ?: "Часы: не найдены",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow("Прошивка", session.firmware ?: "–")
            session.peerInfo?.let { InfoRow("MTU", it.csdu.toString()) }
            Text(
                session.status,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetricsGrid(session: BandSession) {
    val metrics = listOf(
        "Батарея" to session.battery?.let { "$it%" + if (session.charging > 0) " ⚡" else "" },
        "Шаги" to session.steps?.toString(),
        "Пульс" to session.heartRate?.let { "$it уд/мин" },
        "Сон" to session.sleepMinutes?.let { formatSleep(it) },
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        metrics.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (label, value) ->
                    Card(Modifier.weight(1f)) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                label,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(value ?: "–", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
        if (metrics.all { it.second == null }) EmptyHint(noDataHint(session.connected))
    }
}

/** Sleep stage breakdown with a proportional bar per stage. */
@Composable
private fun SleepStagesCard(session: BandSession) {
    val stages = session.sleepStages.orEmpty()
    val total = stages.values.sum().coerceAtLeast(1)
    // Fixed order so the rows do not jump between packets; unknown kinds last.
    val order = listOf(Sleep.LIGHT, Sleep.DEEP, Sleep.REM, Sleep.AWAKE)
    val rows = stages.entries.sortedWith(
        compareBy({ order.indexOf(it.key).takeIf { i -> i >= 0 } ?: order.size }, { it.key }),
    )
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Стадии сна", style = MaterialTheme.typography.titleMedium)
            if (rows.isEmpty()) {
                EmptyHint(noDataHint(session.connected))
                return@Column
            }
            rows.forEach { (kind, minutes) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(Sleep.stageName(kind), fontSize = 13.sp)
                        Text(
                            formatSleep(minutes),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(4.dp),
                            ),
                    ) {
                        Box(
                            Modifier
                                .weight(minutes.toFloat().coerceAtLeast(0.5f))
                                .fillMaxHeight()
                                .background(stageColor(kind), RoundedCornerShape(4.dp)),
                        )
                        Box(Modifier.weight((total - minutes).toFloat().coerceAtLeast(0.5f)))
                    }
                }
            }
        }
    }
}

/** One theme color per stage so the bars stay distinguishable. */
@Composable
private fun stageColor(kind: Int): Color =
    when (kind) {
        Sleep.LIGHT -> MaterialTheme.colorScheme.primary
        Sleep.DEEP -> MaterialTheme.colorScheme.tertiary
        Sleep.REM -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }

/** Daily activity goals with a button to ask the band again. */
@Composable
private fun GoalsCard(session: BandSession) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Цели активности", style = MaterialTheme.typography.titleMedium)
                TextButton(
                    enabled = session.connected,
                    onClick = { session.requestGoals() },
                ) { Text("Запросить") }
            }
            val goals = session.goals
            if (goals == null) {
                EmptyHint(noDataHint(session.connected))
            } else {
                InfoRow("Шаги", goals.steps?.toString() ?: "–")
                InfoRow("Калории", goals.calories?.toString() ?: "–")
                InfoRow("Активные минуты", goals.activeMinutes?.toString() ?: "–")
            }
        }
    }
}

// ---- Браслет ----

@Composable
private fun BandTab(session: BandSession, permissionOk: Boolean, modifier: Modifier = Modifier) {
    val canWrite = session.connected && permissionOk
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsCard(session, canWrite)
        WatchFaceCard(session)
        NotificationsCard(session, canWrite)
        QuickMessagesCard(session, canWrite)
        MenuOrderCard(session, canWrite)
        MediaCard()
    }
}

/**
 * Media card for the band tab.
 *
 * [BandSession] keeps its MediaBridge private and exposes no media state or
 * transport API, so no values are passed in and the card shows placeholders
 * instead of inventing a session API.
 */
@Composable
private fun MediaCard(
    nowPlaying: String? = null,
    playback: MediaMessages.Playback? = null,
    volume: Int? = null,
    volumeMax: Int? = null,
) {
    val context = LocalContext.current
    val hasMedia = nowPlaying != null || playback != null || volume != null
    val unavailable = {
        Toast.makeText(
            context,
            "Управление плеером недоступно в текущей сессии",
            Toast.LENGTH_SHORT,
        ).show()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Медиа", style = MaterialTheme.typography.titleMedium)
            InfoRow("Сейчас играет", nowPlaying ?: "Нет данных")
            InfoRow(
                "Состояние",
                when (playback) {
                    MediaMessages.Playback.PLAYING -> "Играет"
                    MediaMessages.Playback.PAUSED -> "Пауза"
                    MediaMessages.Playback.STOPPED -> "Остановлено"
                    null -> "Нет данных"
                },
            )
            VolumeRow(volume, volumeMax)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    modifier = Modifier.iconControl("Предыдущий трек"),
                    enabled = hasMedia,
                    onClick = unavailable,
                ) { Text("⏮") }
                OutlinedButton(
                    modifier = Modifier.iconControl(
                        if (playback == MediaMessages.Playback.PLAYING) "Пауза" else "Воспроизвести",
                    ),
                    enabled = hasMedia,
                    onClick = unavailable,
                ) { Text(if (playback == MediaMessages.Playback.PLAYING) "⏸" else "▶") }
                OutlinedButton(
                    modifier = Modifier.iconControl("Следующий трек"),
                    enabled = hasMedia,
                    onClick = unavailable,
                ) { Text("⏭") }
            }
        }
    }
}

/** Volume level as a proportional bar, or a placeholder when unknown. */
@Composable
private fun VolumeRow(volume: Int?, volumeMax: Int?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Громкость", fontSize = 13.sp)
        if (volume == null || volumeMax == null || volumeMax <= 0) {
            Text(
                "Нет данных",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Row
        }
        val fraction = volume.coerceIn(0, volumeMax).toFloat() / volumeMax
        Row(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)),
        ) {
            Box(
                Modifier
                    .weight(fraction.coerceAtLeast(0.001f))
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
            )
            Box(Modifier.weight((1f - fraction).coerceAtLeast(0.001f)))
        }
        Text(
            "$volume из $volumeMax",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MenuOrderCard(session: BandSession, canWrite: Boolean) {
    var widgets by remember { mutableStateOf<List<OrderCodecs.Item>?>(null) }
    var quickPanel by remember { mutableStateOf<List<OrderCodecs.Item>?>(null) }
    var apps by remember { mutableStateOf<List<OrderCodecs.Item>?>(null) }

    LaunchedEffect(session.widgetOrder) {
        session.widgetOrder?.let { widgets = it.sortedBy(OrderCodecs.Item::order) }
    }
    LaunchedEffect(session.quickPanelOrder) {
        session.quickPanelOrder?.let { quickPanel = it.sortedBy(OrderCodecs.Item::order) }
    }
    LaunchedEffect(session.appOrder) {
        session.appOrder?.let { apps = it.sortedBy(OrderCodecs.Item::order) }
    }

    fun move(items: List<OrderCodecs.Item>, from: Int, to: Int): List<OrderCodecs.Item> {
        if (to !in items.indices) return items
        return items.toMutableList().also { list ->
            val item = list.removeAt(from)
            list.add(to, item)
        }.mapIndexed { index, item -> item.copy(order = index + 1) }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Порядок меню", style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = session.connected, onClick = { session.refreshMenuOrders() }) {
                    Text("Обновить")
                }
            }
            MenuOrderSection("Карточки", widgets, OrderCodecs.WIDGET_NAMES) { from, to ->
                widgets = widgets?.let { move(it, from, to) }
            }
            MenuOrderSection(
                "Быстрая панель",
                quickPanel,
                OrderCodecs.QUICK_PANEL_NAMES,
            ) { from, to -> quickPanel = quickPanel?.let { move(it, from, to) } }
            MenuOrderSection("Приложения", apps, OrderCodecs.APP_NAMES) { from, to ->
                apps = apps?.let { move(it, from, to) }
            }
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = canWrite && (widgets != null || quickPanel != null || apps != null),
                onClick = {
                    widgets?.let { session.saveWidgetOrder(it) }
                    quickPanel?.let { session.saveQuickPanelOrder(it) }
                    apps?.let { session.saveAppOrder(it.map(OrderCodecs.Item::id)) }
                },
            ) { Text("Сохранить") }
        }
    }
}

@Composable
private fun MenuOrderSection(
    title: String,
    items: List<OrderCodecs.Item>?,
    names: Map<Int, String>,
    onMove: (Int, Int) -> Unit,
) {
    Text(title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (items == null) {
        EmptyHint("Нет данных")
        return
    }
    if (items.isEmpty()) {
        EmptyHint("Список пуст")
        return
    }
    CappedList(itemHeight = 40.dp, count = items.size) {
        items.forEachIndexed { index, item ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${index + 1}. ${names[item.id] ?: "Элемент №${item.id}"}",
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    modifier = Modifier.iconControl("Выше: элемент ${index + 1}", minSize = 40.dp),
                    enabled = index > 0,
                    onClick = { onMove(index, index - 1) },
                ) {
                    Text("↑")
                }
                TextButton(
                    modifier = Modifier.iconControl("Ниже: элемент ${index + 1}", minSize = 40.dp),
                    enabled = index < items.lastIndex,
                    onClick = { onMove(index, index + 1) },
                ) {
                    Text("↓")
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(session: BandSession, canWrite: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Настройки часов", style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = canWrite, onClick = { session.refreshSettings() }) {
                    Text("Обновить")
                }
            }
            val settings = session.bandSettings
            if (settings == null) {
                EmptyHint(noDataHint(session.connected))
            } else {
                val brightness = settings.brightness
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Яркость", fontSize = 13.sp)
                        Text(
                            brightness?.let { "$it из 10" } ?: "Нет данных",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.iconControl("Уменьшить яркость"),
                            enabled = canWrite && brightness != null && brightness > 1,
                            onClick = { brightness?.let { session.setBrightness(it - 1) } },
                        ) { Text("−") }
                        OutlinedButton(
                            modifier = Modifier.iconControl("Увеличить яркость"),
                            enabled = canWrite && brightness != null && brightness < 10,
                            onClick = { brightness?.let { session.setBrightness(it + 1) } },
                        ) { Text("+") }
                    }
                }
                HorizontalDivider()
                ToggleRow(
                    "Постоянный экран (AOD)",
                    settings.alwaysOnDisplay == 1,
                    canWrite,
                ) { session.setDisplayToggle(9, it) }
                ToggleRow(
                    "Экран при подъёме руки",
                    settings.raiseToWake == 1,
                    canWrite,
                ) { session.setDisplayToggle(10, it) }
                ToggleRow(
                    "Экран по касанию",
                    settings.touchToWake == 1,
                    canWrite,
                ) { session.setDisplayToggle(11, it) }
                HorizontalDivider()
                InfoRow("Тайм-аут экрана", settings.timeoutSeconds?.let { "$it с" } ?: "–")
            }
        }
    }
}

@Composable
private fun WatchFaceCard(session: BandSession) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Циферблат", style = MaterialTheme.typography.titleMedium)
                TextButton(
                    enabled = session.connected,
                    onClick = { session.refreshFaceList() },
                ) { Text("Обновить") }
            }
            val face = session.currentFace
            if (face == null) {
                EmptyHint(noDataHint(session.connected))
            } else {
                InfoRow("Текущий", "№${face.id}")
                InfoRow("Стиль", face.sampler.toString())
            }
            val faces = session.faceList
            if (faces == null) {
                EmptyHint("Список не загружен")
            } else if (faces.isEmpty()) {
                EmptyHint("Установленных циферблатов нет")
            } else {
                HorizontalDivider()
                CappedList(itemHeight = 40.dp, count = faces.size) {
                    faces.forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "№${entry.id} · стиль ${entry.sampler}",
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (entry.current) {
                                Text(
                                    "Текущий",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                TextButton(
                                    enabled = session.connected,
                                    onClick = { session.applyFace(entry) },
                                ) { Text("Выбрать") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationsCard(session: BandSession, canWrite: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Уведомления", style = MaterialTheme.typography.titleMedium)
            InfoRow("Переслано на часы", session.forwarded.toString())
            InfoRow(
                "Иконки приложений",
                session.iconCapability?.let {
                    "формат ${it.iconFormat}, ${it.sizes.joinToString(", ")} px"
                } ?: "–",
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = canWrite,
                onClick = { session.sendTestNotification() },
            ) { Text("Отправить тестовое уведомление") }
            Text(
                "Чтобы пересылать уведомления, включите для FitBridge «Доступ к уведомлениям» " +
                    "в настройках Android.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QuickMessagesCard(session: BandSession, canWrite: Boolean) {
    val bandMessages = session.quickMessages
    var texts by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(bandMessages) {
        if (bandMessages != null) texts = bandMessages
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Быстрые ответы", style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = canWrite, onClick = { session.refreshQuickMessages() }) {
                    Text("Обновить")
                }
            }
            ToggleRow(
                "Включены",
                session.quickMessagesEnabled,
                canWrite,
            ) { session.setQuickMessagesEnabled(it) }
            if (bandMessages == null) {
                EmptyHint(noDataHint(session.connected))
            } else {
                val rows = texts ?: bandMessages
                if (rows.isEmpty()) {
                    EmptyHint("Список ответов пуст")
                } else {
                    CappedList(itemHeight = 72.dp, count = rows.size) {
                        rows.forEachIndexed { index, value ->
                            OutlinedTextField(
                                value = value,
                                onValueChange = { updated ->
                                    texts = rows.toMutableList().also { it[index] = updated }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = canWrite,
                                label = { Text("Ответ ${index + 1}") },
                                singleLine = true,
                            )
                        }
                    }
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = canWrite && rows.size < 20,
                    onClick = { texts = rows + "" },
                ) { Text("Добавить") }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = canWrite,
                    onClick = {
                        session.saveQuickMessages(rows.map {
                            NotificationCodec.truncateUtf8(it, 120)
                        })
                    },
                ) { Text("Сохранить") }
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
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

// ---- Журнал ----

@Composable
private fun LogTab(session: BandSession, modifier: Modifier = Modifier) {
    val state = rememberLazyListState()
    LaunchedEffect(session.log.size) {
        if (session.log.isNotEmpty()) state.scrollToItem(session.log.lastIndex)
    }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReplyCard(logLines = session.log.size)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Журнал", style = MaterialTheme.typography.titleMedium)
                Text(
                    lineCountLabel(session.log.size),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(enabled = session.log.isNotEmpty(), onClick = { session.clearLog() }) {
                Text("Очистить")
            }
        }
        if (session.log.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) { EmptyHint("Журнал пуст") }
        } else {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(session.log) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * Replies to the newest forwarded notification from the phone UI.
 *
 * [Forwarder] is not observable, so it is re-read whenever the session log
 * grows (a forward appends a line): that is what [logLines] is for.
 */
@Composable
private fun ReplyCard(logLines: Int) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    val sequence = remember(logLines) { Forwarder.lastSequence() }
    val key = remember(logLines) { Forwarder.lastKey() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ответы на уведомления", style = MaterialTheme.typography.titleMedium)
            if (sequence == null) {
                Text(
                    "Нет пересланных уведомлений",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                InfoRow("Последнее уведомление", "№$sequence")
                key?.let { InfoRow("Приложение", packageFromKey(it)) }
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Текст ответа") },
                singleLine = true,
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = sequence != null && text.isNotBlank(),
                onClick = {
                    // Re-read: the notification may be gone since composition.
                    val seq = Forwarder.lastSequence()
                    val reply = text.trim()
                    if (seq == null || reply.isEmpty()) {
                        Toast.makeText(
                            context,
                            "Нет уведомления для ответа",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Forwarder.get()?.reply(seq, reply)
                        Toast.makeText(context, "Ответ отправлен", Toast.LENGTH_SHORT).show()
                        text = ""
                    }
                },
            ) { Text("Ответить на последнее") }
        }
    }
}

// ---- Общие элементы ----

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyHint(text: String = "Нет данных - подключитесь к часам") {
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Hint for a card without data: nudge to connect only when the band is away. */
private fun noDataHint(connected: Boolean): String =
    if (connected) "Нет данных" else "Нет данных - подключитесь к часам"

/**
 * At most [maxRows] rows are shown; longer lists scroll inside a fixed
 * height so one long list cannot push the rest of the card away.
 */
@Composable
private fun CappedList(
    itemHeight: Dp,
    count: Int,
    maxRows: Int = 8,
    content: @Composable ColumnScope.() -> Unit,
) {
        if (count <= maxRows) {
            Column(content = content)
        } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(itemHeight * maxRows)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/** Touch target of at least [minSize] plus a spoken label for icon-only buttons. */
private fun Modifier.iconControl(label: String, minSize: Dp = 48.dp): Modifier =
    defaultMinSize(minWidth = minSize, minHeight = minSize)
        .semantics { contentDescription = label }

private fun formatSleep(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return if (hours > 0) "$hours ч $rest мин" else "$rest мин"
}

private fun lineCountLabel(count: Int): String {
    val lastTwo = count % 100
    val last = count % 10
    val word = when {
        lastTwo in 11..14 -> "строк"
        last == 1 -> "строка"
        last in 2..4 -> "строки"
        else -> "строк"
    }
    return "$count $word"
}

/** The package name inside a status-bar notification key ("0|pkg|id|tag|uid"). */
private fun packageFromKey(key: String): String =
    key.split('|').getOrNull(1)?.takeIf { it.isNotEmpty() } ?: key
