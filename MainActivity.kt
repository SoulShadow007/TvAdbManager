package com.example.tvadbmanager

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Launch
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val adb = AdbManager(applicationContext)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4FC3F7),
                    secondary = Color(0xFF8BE9FD),
                    background = Color(0xFF101318),
                    surface = Color(0xFF171C24)
                )
            ) {
                TvAdbApp(adb)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvAdbApp(adb: AdbManager) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("tv_adb_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var ipInput by remember {
        mutableStateOf(prefs.getString("last_ip", "${adb.getLocalSubnetPrefix()}.100") ?: "192.168.1.100")
    }
    var status by remember { mutableStateOf("Отключено") }
    var isConnected by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("TV ADB Manager", fontWeight = FontWeight.SemiBold) },
                actions = {
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                text = status,
                                color = if (isConnected) Color(0xFF50FA7B) else Color(0xFFFFB86C)
                            )
                        },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Gamepad, contentDescription = null) },
                    label = { Text("Пульт") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Apps, contentDescription = null) },
                    label = { Text("APK") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                    label = { Text("Shell") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("Фишки") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxSize()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("IP приставки (:5555)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        scope.launch {
                            val cleanIp = ipInput.trim()
                            status = "Подключение..."
                            val parts = cleanIp.split(":")
                            val host = parts[0]
                            val port = parts.getOrNull(1)?.toIntOrNull() ?: 5555
                            adb.connect(host, port)
                                .onSuccess { model ->
                                    prefs.edit().putString("last_ip", cleanIp).apply()
                                    isConnected = true
                                    status = model
                                }
                                .onFailure {
                                    isConnected = false
                                    status = "Ошибка"
                                }
                        }
                    }
                ) {
                    Text(if (isConnected) "Переподкл." else "Connect")
                }
            }

            Spacer(Modifier.height(10.dp))

            when (selectedTab) {
                0 -> RemoteAndMouseTab(adb)
                1 -> AppsAndLauncherTab(adb)
                2 -> TerminalTab(adb)
                3 -> ToolsTab(adb) { foundIp ->
                    ipInput = foundIp
                }
            }
        }
    }
}

@Composable
fun RemoteAndMouseTab(adb: AdbManager) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var textToSend by remember { mutableStateOf("") }
    var cursorX by remember { mutableFloatStateOf(0.5f) }
    var cursorY by remember { mutableFloatStateOf(0.5f) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(185.dp)
                    .background(Color(0xFF1A202C), RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0xFF2D3748), RoundedCornerShape(16.dp))
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            cursorX = nx
                            cursorY = ny
                            scope.launch { adb.sendTap(nx, ny) }
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val oldX = cursorX
                            val oldY = cursorY
                            cursorX = (cursorX + dragAmount.x / size.width.toFloat()).coerceIn(0f, 1f)
                            cursorY = (cursorY + dragAmount.y / size.height.toFloat()).coerceIn(0f, 1f)
                            scope.launch { adb.sendSwipe(oldX, oldY, cursorX, cursorY, 70) }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val px = cursorX * size.width
                    val py = cursorY * size.height
                    drawCircle(color = Color(0xFF4FC3F7), radius = 10f, center = Offset(px, py))
                }
                Text(
                    text = "Тачпад мыши: тап = клик по экрану, свайп = прокрутка",
                    color = Color.Gray,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp)
                )
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    IconButton(onClick = { scope.launch { adb.sendKeyEvent(19) } }) {
                        Icon(Icons.Default.KeyboardArrowUp, "Вверх", modifier = Modifier.size(36.dp))
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { scope.launch { adb.sendKeyEvent(21) } }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Влево", modifier = Modifier.size(36.dp))
                        }
                        FilledTonalButton(onClick = { scope.launch { adb.sendKeyEvent(23) } }) {
                            Text("OK")
                        }
                        IconButton(onClick = { scope.launch { adb.sendKeyEvent(22) } }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Вправо", modifier = Modifier.size(36.dp))
                        }
                    }
                    IconButton(onClick = { scope.launch { adb.sendKeyEvent(20) } }) {
                        Icon(Icons.Default.KeyboardArrowDown, "Вниз", modifier = Modifier.size(36.dp))
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { scope.launch { adb.sendKeyEvent(4) } }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(18.dp))
                }
                OutlinedButton(onClick = { scope.launch { adb.sendKeyEvent(3) } }) {
                    Icon(Icons.Default.Home, null, modifier = Modifier.size(18.dp))
                }
                OutlinedButton(onClick = { scope.launch { adb.sendKeyEvent(25) } }) {
                    Icon(Icons.AutoMirrored.Filled.VolumeDown, null, modifier = Modifier.size(18.dp))
                }
                OutlinedButton(onClick = { scope.launch { adb.sendKeyEvent(24) } }) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null, modifier = Modifier.size(18.dp))
                }
                OutlinedButton(onClick = { scope.launch { adb.sendKeyEvent(164) } }) {
                    Icon(Icons.AutoMirrored.Filled.VolumeOff, null, modifier = Modifier.size(18.dp))
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                FilledTonalButton(onClick = { scope.launch { adb.sendKeyEvent(88) } }) {
                    Icon(Icons.Default.FastRewind, null, modifier = Modifier.size(18.dp))
                }
                FilledTonalButton(onClick = { scope.launch { adb.sendKeyEvent(85) } }) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                }
                FilledTonalButton(onClick = { scope.launch { adb.sendKeyEvent(87) } }) {
                    Icon(Icons.Default.FastForward, null, modifier = Modifier.size(18.dp))
                }
                FilledTonalButton(onClick = { scope.launch { adb.sendKeyEvent(26) } }) {
                    Icon(Icons.Default.PowerSettingsNew, null, modifier = Modifier.size(18.dp))
                }
            }
        }

        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = textToSend,
                    onValueChange = { textToSend = it },
                    label = { Text("Текст на ТВ") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                IconButton(onClick = {
                    val clipText = clipboard.getText()?.text
                    if (!clipText.isNullOrEmpty()) {
                        scope.launch { adb.sendText(clipText) }
                    }
                }) {
                    Icon(Icons.Default.ContentPaste, "Вставить из буфера")
                }
                Button(onClick = {
                    val msg = textToSend
                    textToSend = ""
                    scope.launch { adb.sendText(msg) }
                }) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Отправить")
                }
            }
        }
    }
}

@Composable
fun AppsAndLauncherTab(adb: AdbManager) {
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("") }
    var launcherPackage by remember { mutableStateOf("") }
    var disableStock by remember { mutableStateOf(false) }
    var onlyThirdParty by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var packages by remember { mutableStateOf(emptyList<String>()) }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                log = "Установка APK на ТВ..."
                log = adb.installApkFromUri(uri).fold({ it }, { "Ошибка: ${it.message}" })
            }
        }
    }

    val launcherPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                log = "Установка и активация лаунчера..."
                log = adb.installAndSetLauncher(uri, launcherPackage, disableStock)
                    .fold({ it }, { "Ошибка: ${it.message}" })
            }
        }
    }

    val filteredPackages = remember(packages, searchQuery) {
        if (searchQuery.isBlank()) packages
        else packages.filter { it.contains(searchQuery.trim(), ignoreCase = true) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        Button(
            onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Установить APK с телефона на ТВ")
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Установка лаунчера с телефона", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = launcherPackage,
                    onValueChange = { launcherPackage = it },
                    label = { Text("Package name (можно оставить пустым)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = disableStock, onCheckedChange = { disableStock = it })
                    Text("Заморозить стоковый TV-лаунчер", style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = { launcherPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Выбрать APK лаунчера и сделать главным")
                }
            }
        }

        if (log.isNotEmpty()) {
            Text(log, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8BE9FD))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Поиск пакета") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = onlyThirdParty,
                onClick = { onlyThirdParty = !onlyThirdParty },
                label = { Text(if (onlyThirdParty) "Юзер" else "Все") }
            )
            IconButton(onClick = {
                scope.launch {
                    log = "Загрузка списка..."
                    packages = adb.getInstalledPackages(onlyThirdParty)
                    log = "Найдено пакетов: ${packages.size}"
                }
            }) {
                Icon(Icons.Default.Refresh, "Обновить")
            }
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(filteredPackages) { pkg ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(pkg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { scope.launch { log = adb.launchPackage(pkg) } }) {
                            Icon(Icons.AutoMirrored.Filled.Launch, "Запустить", tint = Color(0xFF50FA7B))
                        }
                        IconButton(onClick = { scope.launch { log = adb.disablePackage(pkg) } }) {
                            Icon(Icons.Default.Block, "Заморозить", tint = Color(0xFFFFB86C))
                        }
                        IconButton(onClick = {
                            scope.launch {
                                log = adb.shell("pm uninstall $pkg")
                                packages = adb.getInstalledPackages(onlyThirdParty)
                            }
                        }) {
                            Icon(Icons.Default.Delete, "Удалить", tint = Color(0xFFFF5555))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TerminalTab(adb: AdbManager) {
    val scope = rememberCoroutineScope()
    var cmd by remember { mutableStateOf("") }
    var history by remember { mutableStateOf("ADB Shell готов. Выберите пресет или введите команду...\n") }

    val quickCommands = listOf(
        "wm size",
        "getprop ro.product.model",
        "ip addr show wlan0",
        "dumpsys activity activities | grep mResumedActivity",
        "pm list packages -3",
        "df -h"
    )

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(quickCommands) { preset ->
                AssistChip(
                    onClick = {
                        scope.launch {
                            val out = adb.shell(preset)
                            history += "\n$ $preset\n$out\n"
                        }
                    },
                    label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0B0E14), RoundedCornerShape(12.dp))
                .padding(10.dp)
        ) {
            item {
                Text(
                    text = history,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF8BE9FD)
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = cmd,
                onValueChange = { cmd = it },
                label = { Text("adb shell ...") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(onClick = {
                val toRun = cmd.trim()
                if (toRun.isNotEmpty()) {
                    cmd = ""
                    scope.launch {
                        val out = adb.shell(toRun)
                        history += "\n$ $toRun\n$out\n"
                    }
                }
            }) {
                Text("Run")
            }
        }
    }
}

@Composable
fun ToolsTab(adb: AdbManager, onIpFound: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<DeviceStats?>(null) }
    var screenshot by remember { mutableStateOf<Bitmap?>(null) }
    var foundIps by remember { mutableStateOf(emptyList<String>()) }
    var scanning by remember { mutableStateOf(false) }
    var toolLog by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                toolLog = "Отправка файла на ТВ..."
                toolLog = adb.pushFileToTv(uri).fold({ it }, { "Ошибка: ${it.message}" })
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        scope.launch {
                            scanning = true
                            val subnet = adb.getLocalSubnetPrefix()
                            toolLog = "Сканирование $subnet.1-254 (порт 5555)..."
                            foundIps = adb.scanLocalNetwork(subnet)
                            toolLog = if (foundIps.isEmpty()) "Устройств с ADB не найдено" else "Найдено: ${foundIps.size}"
                            scanning = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (scanning) "Поиск..." else "Найти ТВ")
                }

                Button(
                    onClick = { scope.launch { stats = adb.getDeviceStats() } },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Мониторинг")
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        scope.launch {
                            toolLog = "Снимаю скриншот..."
                            screenshot = adb.takeScreenshot()
                            toolLog = if (screenshot != null) "Нажмите на скриншот, чтобы кликнуть по ТВ" else "Не удалось снять скриншот"
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Скриншот")
                }

                Button(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Файл на ТВ")
                }
            }
        }

        if (toolLog.isNotEmpty()) {
            item {
                Text(toolLog, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8BE9FD))
            }
        }

        if (foundIps.isNotEmpty()) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(foundIps) { ip ->
                        AssistChip(
                            onClick = {
                                onIpFound(ip)
                                toolLog = "Выбран IP: $ip. Нажмите Connect вверху."
                            },
                            label = { Text(ip) }
                        )
                    }
                }
            }
        }

        stats?.let { s ->
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${s.manufacturer} ${s.model}", fontWeight = FontWeight.Bold)
                        Text("Android: ${s.androidVersion} | Экран: ${s.resolution}")
                        Text("Температура CPU: ${s.tempCelsius}")
                        Text("ОЗУ: ${s.ramInfo}")
                        Text("Память (/data): ${s.storageInfo}")
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Питание и перезагрузка", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { scope.launch { adb.shell("reboot") } }) { Text("Reboot") }
                        OutlinedButton(onClick = { scope.launch { adb.shell("reboot recovery") } }) { Text("Recovery") }
                        OutlinedButton(onClick = { scope.launch { adb.shell("reboot bootloader") } }) { Text("Bootloader") }
                    }
                }
            }
        }

        screenshot?.let { bmp ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Интерактивный скриншот (тап = клик на ТВ):", style = MaterialTheme.typography.labelMedium)
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Скриншот ТВ",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF4FC3F7), RoundedCornerShape(8.dp))
                            .pointerInput(bmp) {
                                detectTapGestures { offset ->
                                    val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                    scope.launch {
                                        adb.sendTap(nx, ny)
                                        screenshot = adb.takeScreenshot()
                                    }
                                }
                            }
                    )
                }
            }
        }
    }
}
