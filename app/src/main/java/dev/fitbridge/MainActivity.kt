package dev.fitbridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.fitbridge.band.BandSession
import dev.fitbridge.ble.BandScanner
import dev.fitbridge.ble.BlePermissions
import dev.fitbridge.notifications.Forwarder
import dev.fitbridge.session.BandLanguage
import dev.fitbridge.session.MediaMessages
import dev.fitbridge.session.NotificationCodec
import dev.fitbridge.session.OrderCodecs
import dev.fitbridge.session.Sleep
import java.util.Locale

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

/**
 * Bottom bar icon drawn as a simple vector path, so the app needs no icon
 * dependency. Sizes are in a 24x24 viewport.
 */
@Composable
private fun TabIcon(tab: Tab, selected: Boolean) {
    val color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    val path = when (tab) {
        // House.
        Tab.HOME -> "M12 3 L21 11 H18 V20 H14 V15 H10 V20 H6 V11 H3 Z"
        // Watch: rounded body with a strap.
        Tab.BAND -> "M9 2 H15 V5 H9 Z M9 19 H15 V22 H9 Z M7 5 H17 A2 2 0 0 1 19 7 V17 " +
            "A2 2 0 0 1 17 19 H7 A2 2 0 0 1 5 17 V7 A2 2 0 0 1 7 5 Z"
        // List lines.
        Tab.LOG -> "M4 6 H20 V8 H4 Z M4 11 H20 V13 H4 Z M4 16 H20 V18 H4 Z"
    }
    androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
        val vector = androidx.compose.ui.graphics.vector.PathParser().parsePathString(path).toPath()
        drawPath(vector, color = color)
    }
}

@Composable
private fun FitBridgeBottomBar(
    tab: Tab,
    onSelect: (Tab) -> Unit,
    connected: Boolean,
    reconnecting: Boolean,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Tab.entries.forEach { entry ->
            val selected = tab == entry
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(entry) },
                icon = {
                    Box(contentAlignment = Alignment.TopEnd) {
                        TabIcon(entry, selected)
                        // Connection dot only on the band tab.
                        if (entry == Tab.BAND) {
                            Box(
                                Modifier
                                    .padding(top = 1.dp, end = 1.dp)
                                    .size(8.dp)
                                    .background(
                                        when {
                                            connected -> MaterialTheme.colorScheme.primary
                                            reconnecting -> MaterialTheme.colorScheme.tertiary
                                            else -> MaterialTheme.colorScheme.error
                                        },
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                },
                label = { Text(entry.label, fontSize = 12.sp) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            )
        }
    }
}

/** SharedPreferences file and key of the first-run wizard flag. */
private const val ONBOARDING_PREFS = "fitbridge_onboarding"
private const val ONBOARDING_DONE = "done"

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
    // Android 13+ also gates our own notifications behind a runtime permission;
    // it is asked once, so a denial is not repeated on every resume.
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionTick++ }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && permissionTick == 0 &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationsLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val pairedBand = remember(permissionsOk, session.bandAddress) { findPairedBand(context) }
    // Bands found by an explicit BLE scan, when none is bonded yet: the Fit 3
    // can be connected by address without pairing it in the system settings.
    val scanner = remember { BandScanner(context) }
    var scannedBands by remember { mutableStateOf(listOf<BandScanner.Found>()) }
    var scanning by remember { mutableStateOf(false) }
    val scanForBands = {
        if (!scanning) {
            scannedBands = emptyList()
            scanning = true
            scanner.start(
                onFound = { found ->
                    scannedBands = (scannedBands.filterNot { it.address == found.address } + found)
                },
                onError = { },
                onFinished = { scanning = false },
            )
        }
    }
    DisposableEffect(Unit) {
        onDispose { scanner.stop() }
    }
    val onboardingPrefs = remember {
        context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
    }
    var onboardingDone by remember {
        mutableStateOf(onboardingPrefs.getBoolean(ONBOARDING_DONE, false))
    }

    if (!onboardingDone) {
        OnboardingWizard(
            session = session,
            pairedBand = pairedBand,
            permissionsOk = permissionsOk,
            requestPermissions = { permissionLauncher.launch(BlePermissions.required()) },
            onFinish = {
                onboardingPrefs.edit().putBoolean(ONBOARDING_DONE, true).apply()
                onboardingDone = true
            },
        )
    } else {
        Scaffold(
            bottomBar = {
                FitBridgeBottomBar(
                    tab = tab,
                    onSelect = { tab = it },
                    connected = session.connected,
                    reconnecting = session.reconnecting,
                )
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
                        scannedBands = scannedBands,
                        scanning = scanning,
                        scanForBands = scanForBands,
                    )
                    Tab.BAND -> BandTab(session, permissionOk = permissionsOk)
                    Tab.LOG -> LogTab(session)
                }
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
        it.name?.contains("Fit3") == true ||
            it.name?.contains("Galaxy Fit") == true ||
            it.name?.contains("R390") == true
    }
}.getOrNull()

// ---- Первый запуск ----

private enum class WizardStep {
    WELCOME,
    PERMISSIONS,
    CONNECT,
    NOTIFICATIONS,
    BAND,
    DONE,
}

/** Languages offered in the wizard: label plus the tag [BandLanguage] resolves. */
private data class BandLanguageOption(val label: String, val tag: String)

private val bandLanguageOptions = listOf(
    BandLanguageOption("Русский", "ru"),
    BandLanguageOption("English", "en"),
    BandLanguageOption("Deutsch", "de"),
    BandLanguageOption("Français", "fr"),
    BandLanguageOption("Español", "es"),
    BandLanguageOption("Polski", "pl"),
    BandLanguageOption("Українська", "uk"),
    BandLanguageOption("Türkçe", "tr"),
)

/** Notification access is granted through the secure setting and a reboot. */
private const val ADB_NOTIFICATION_ACCESS =
    "adb shell settings put secure enabled_notification_listeners " +
        "dev.fitbridge/dev.fitbridge.notifications.FitNotificationListener"

@Composable
private fun OnboardingWizard(
    session: BandSession,
    pairedBand: BluetoothDevice?,
    permissionsOk: Boolean,
    requestPermissions: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val steps = WizardStep.entries
    var step by remember { mutableStateOf(WizardStep.WELCOME) }
    val index = steps.indexOf(step)
    var languageTag by remember {
        mutableStateOf(
            bandLanguageOptions.firstOrNull { it.tag == Locale.getDefault().language }?.tag
                ?: bandLanguageOptions.first().tag,
        )
    }
    var is24Hour by remember {
        mutableStateOf(
            BandLanguage.is24Hour(
                Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24),
            ),
        )
    }

    // Leaves the watches step by applying its choices, and finishes on the last one.
    val advance = {
        when (step) {
            WizardStep.BAND -> {
                if (session.connected) {
                    session.sendBandLanguage(BandLanguage.localeId(languageTag))
                }
                // The clock style goes out in OOBE InitSettings on the next connect.
                session.set24HourFormat(is24Hour)
            }
            WizardStep.DONE -> onFinish()
            else -> Unit
        }
        if (step != WizardStep.DONE) step = steps[index + 1]
    }

    Card(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text(
                "Шаг ${index + 1} из ${steps.size}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { (index + 1f) / steps.size },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (step) {
                    WizardStep.WELCOME -> WelcomeStep()
                    WizardStep.PERMISSIONS -> PermissionsStep(permissionsOk, requestPermissions)
                    WizardStep.CONNECT -> ConnectStep(
                        session = session,
                        pairedBand = pairedBand,
                        onSkip = advance,
                    )
                    WizardStep.NOTIFICATIONS -> NotificationsStep(onSkip = advance)
                    WizardStep.BAND -> BandSetupStep(
                        languageTag = languageTag,
                        onLanguage = { languageTag = it },
                        is24Hour = is24Hour,
                        on24Hour = { is24Hour = it },
                    )
                    WizardStep.DONE -> SummaryStep(
                        session = session,
                        pairedBand = pairedBand,
                        permissionsOk = permissionsOk,
                        languageLabel = bandLanguageOptions.first { it.tag == languageTag }.label,
                        is24Hour = is24Hour,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (index > 0) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { step = steps[index - 1] },
                    ) { Text("Назад") }
                }
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = advance,
                ) {
                    Text(
                        when (step) {
                            WizardStep.WELCOME -> "Начать"
                            WizardStep.DONE -> "Завершить"
                            else -> "Далее"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep() {
    Text("FitBridge", style = MaterialTheme.typography.headlineSmall)
    Text(
        "FitBridge соединяет телефон с фитнес-браслетом Samsung Galaxy Fit3: показывает шаги, " +
            "пульс, сон и цели активности, настраивает циферблаты, яркость и быстрые ответы, " +
            "а также пересылает уведомления на часы.",
        fontSize = 14.sp,
    )
    Text(
        "Проект сделан с помощью ИИ.",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "Мастер первого запуска поможет выдать разрешения, подключить часы, включить " +
            "уведомления и выбрать язык часов.",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PermissionsStep(permissionsOk: Boolean, requestPermissions: () -> Unit) {
    Text("Разрешения", style = MaterialTheme.typography.titleMedium)
    Text(
        "Для поиска и подключения часов приложению нужен доступ к Bluetooth.",
        fontSize = 13.sp,
    )
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        Text(
            "На Android 11 и ниже Bluetooth требует разрешения на геолокацию " +
                "(ACCESS_FINE_LOCATION). Приложение использует её только для поиска часов, " +
                "а не для отслеживания.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    InfoRow("Bluetooth", if (permissionsOk) "разрешён" else "не разрешён")
    Button(
        modifier = Modifier.fillMaxWidth(),
        enabled = !permissionsOk,
        onClick = requestPermissions,
    ) { Text(if (permissionsOk) "Разрешено" else "Разрешить") }
}

@Composable
private fun ConnectStep(session: BandSession, pairedBand: BluetoothDevice?, onSkip: () -> Unit) {
    Text("Подключение", style = MaterialTheme.typography.titleMedium)
    Text(
        "Сначала сопрягите часы в настройках Bluetooth Android, затем подключите их здесь.",
        fontSize = 13.sp,
    )
    if (pairedBand == null) {
        EmptyHint("Часы не найдены - сопрягите их в настройках Bluetooth Android")
    } else {
        Text("Найдены часы: ${pairedBand.name} · ${pairedBand.address}", fontSize = 13.sp)
    }
    InfoRow("Статус", connectionLabel(session))
    Text(
        session.status,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(
        modifier = Modifier.fillMaxWidth(),
        enabled = pairedBand != null && !session.connected && !session.connecting,
        onClick = { pairedBand?.let { session.connect(it.address) } },
    ) { Text("Подключить") }
    if (session.connected || session.connecting || session.reconnecting) {
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { session.disconnect() },
        ) { Text("Отключить") }
    }
    TextButton(onClick = onSkip) { Text("Пропустить") }
}

/**
 * One honest connection label for every screen: optimistic "connected" is
 * never shown while the link is down or still being established.
 */
private fun connectionLabel(session: BandSession): String = when {
    session.connected -> "Подключено"
    session.reconnecting -> "Переподключение…"
    session.connecting -> "Подключение…"
    else -> "Не подключено"
}

@Composable
private fun NotificationsStep(onSkip: () -> Unit) {
    val context = LocalContext.current
    fun listenerEnabled() = NotificationManagerCompat.getEnabledListenerPackages(context)
        .contains(context.packageName)
    var enabled by remember { mutableStateOf(listenerEnabled()) }
    // Re-check after returning from the system settings page.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { enabled = listenerEnabled() }
    Text("Уведомления", style = MaterialTheme.typography.titleMedium)
    Text(
        "Чтобы пересылать уведомления и быстрые ответы на часы, Android должен разрешить " +
            "FitBridge доступ к уведомлениям.",
        fontSize = 13.sp,
    )
    InfoRow("Доступ", if (enabled) "включён" else "выключен")
    Text(
        "На некоторых телефонах (например, Samsung J2 Core) страница настроек недоступна. " +
            "Включите доступ командой adb и перезагрузите телефон:",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SelectionContainer {
        Text(
            ADB_NOTIFICATION_ACCESS,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
        )
    }
    Button(
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }.onFailure {
                Toast.makeText(
                    context,
                    "Настройки уведомлений недоступны на этом телефоне",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    ) { Text("Открыть настройки") }
    TextButton(onClick = onSkip) { Text("Пропустить") }
}

@Composable
private fun BandSetupStep(
    languageTag: String,
    onLanguage: (String) -> Unit,
    is24Hour: Boolean,
    on24Hour: (Boolean) -> Unit,
) {
    Text("Часы", style = MaterialTheme.typography.titleMedium)
    Text(
        "Язык интерфейса часов отправится им сразу, если они подключены. Формат времени " +
            "применится при следующем подключении.",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    bandLanguageOptions.forEach { option ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onLanguage(option.tag) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = languageTag == option.tag,
                onClick = { onLanguage(option.tag) },
            )
            Text(option.label, fontSize = 14.sp)
        }
    }
    HorizontalDivider()
    ToggleRow("24-часовой формат", is24Hour, enabled = true, onChange = on24Hour)
}

@Composable
private fun SummaryStep(
    session: BandSession,
    pairedBand: BluetoothDevice?,
    permissionsOk: Boolean,
    languageLabel: String,
    is24Hour: Boolean,
) {
    Text("Готово", style = MaterialTheme.typography.titleMedium)
    Text("FitBridge настроен. Итоги:", fontSize = 13.sp)
    InfoRow("Bluetooth", if (permissionsOk) "разрешён" else "не разрешён")
    InfoRow(
        "Часы",
        when {
            session.connected -> "подключены"
            pairedBand != null -> "найдены: ${pairedBand.name}"
            else -> "не найдены"
        },
    )
    InfoRow("Язык часов", languageLabel)
    InfoRow("Формат времени", if (is24Hour) "24 часа" else "12 часов")
    Text(
        "Всё это можно изменить позже на вкладках «Главная» и «Браслет».",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---- Главная ----

@Composable
private fun HomeTab(
    session: BandSession,
    permissionsOk: Boolean,
    requestPermissions: () -> Unit,
    pairedBand: BluetoothDevice?,
    scannedBands: List<BandScanner.Found>,
    scanning: Boolean,
    scanForBands: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ready = session.connected && session.peerInfo != null

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(session, pairedBand)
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
                    if (pairedBand == null && scannedBands.isEmpty()) {
                        EmptyHint(
                            "Часы не сопряжены - нажмите «Найти часы» или сопрягите их " +
                                "в настройках Bluetooth Android",
                        )
                    }
                    // Every known band is offered: the bonded one first, then
                    // anything the BLE scan found by address.
                    val candidates = buildList<Pair<String, String>> {
                        pairedBand?.let { add((it.name ?: "Galaxy Fit3") to it.address) }
                        scannedBands.filterNot { s -> s.address == pairedBand?.address }
                            .forEach { add("${it.name} (RSSI ${it.rssi})" to it.address) }
                    }
                    candidates.forEach { (label, address) ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !session.connected && !session.connecting,
                            onClick = { session.connect(address) },
                        ) { Text("Подключить: $label") }
                    }
                    if (session.connected || session.connecting || session.reconnecting) {
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { session.disconnect() },
                        ) { Text("Отключить") }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !scanning && !session.connected,
                        onClick = scanForBands,
                    ) { Text(if (scanning) "Поиск часов…" else "Найти часы") }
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
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(
                            when {
                                session.connected -> MaterialTheme.colorScheme.primary
                                session.connecting || session.reconnecting ->
                                    MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.outline
                            },
                            CircleShape,
                        ),
                )
                Text(
                    text = connectionLabel(session),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (session.connecting || session.reconnecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                text = session.bandAddress?.let { "Часы: $it" }
                    ?: pairedBand?.let { "Часы: ${it.name} · ${it.address}" }
                    ?: "Часы: не сопряжены",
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
            // Local state: the session stores the flag in prefs, which is not observable.
            var statusNotify by remember { mutableStateOf(session.statusNotificationEnabled()) }
            ToggleRow(
                "Фоновое уведомление (подключение и заряд)",
                statusNotify,
                enabled = true,
                onChange = {
                    statusNotify = it
                    session.setStatusNotification(it)
                },
            )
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
