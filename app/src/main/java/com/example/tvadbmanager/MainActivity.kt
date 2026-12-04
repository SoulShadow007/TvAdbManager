package com.example.tvadbmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

// Коды клавиш Android (KeyEvent.KEYCODE_*), вынесены как числа, чтобы не тянуть android.view.
private const val KEY_DPAD_UP = 19
private const val KEY_DPAD_DOWN = 20
private const val KEY_DPAD_LEFT = 21
private const val KEY_DPAD_RIGHT = 22
private const val KEY_DPAD_CENTER = 23
private const val KEY_BACK = 4
private const val KEY_HOME = 3
private const val KEY_VOLUME_UP = 24
private const val KEY_VOLUME_DOWN = 25
private const val KEY_VOLUME_MUTE = 164
private const val KEY_POWER = 26
private const val KEY_MEDIA_PREVIOUS = 88
private const val KEY_MEDIA_PLAY_PAUSE = 85
private const val KEY_MEDIA_NEXT = 87

private val SHELL_PRESETS = listOf(
    "wm size",
    "getprop ro.product.model",
    "ip addr show wlan0",
    "dumpsys activity activities | grep mResumedActivity",
    "pm list packages -3",
    "df -h"
)

/** Троттлинг событий тачпада: не чаще одного события в 70 мс. */
private class TouchpadGate {
    private var lastSentAt: Long = 0L

    fun canSend(now: Long): Boolean {
        if (now - lastSentAt < 70L) return false
        lastSentAt = now
        return true
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4FC3F7),
                    secondary = Color(0xFF8BE9FD),
                    background = Color(0xFF101318),
                    surface = Color(0xFF171C24)
                )
            ) {
                TvAdbScreen(vm = viewModel())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvAdbScreen(vm: TvAdbViewModel) {
    val snackbarHostState = remember { SnackbarHostState() }

    // Ошибки показываем текстом из Result.failure(e).exceptionOrNull()?.message.
    LaunchedEffect(vm.errorTick) {
        val message = vm.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
        vm.clearError()
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("TV ADB Manager", fontWeight = FontWeight.SemiBold) },
                    actions = {
                        if (vm.updateInfo != null) {
                            TextButton(onClick = { vm.selectTab(3) }) {
                                Text("Обновление", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(
                            text = if (vm.connected) "Подключено" else "Нет связи",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (vm.connected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = vm.selectedTab == 0,
                        onClick = { vm.selectTab(0) },
                        icon = { Icon(Icons.Default.Gamepad, contentDescription = null) },
                        label = { Text("Пульт") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 1,
                        onClick = { vm.selectTab(1) },
                        icon = { Icon(Icons.Default.Apps, contentDescription = null) },
                        label = { Text("APK") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 2,
                        onClick = { vm.selectTab(2) },
                        icon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                        label = { Text("Shell") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 3,
                        onClick = { vm.selectTab(3) },
                        icon = { Icon(Icons.Default.Build, contentDescription = null) },
                        label = { Text("Фишки") }
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                ConnectionPanel(vm)
                // weight(1f) обязателен: если положить вкладку прямо в Column,
                // её fillMaxSize() меряется по всей высоте колонки и низ экрана обрезается.
                Box(Modifier.weight(1f)) {
                    when (vm.selectedTab) {
                        0 -> RemoteTab(vm)
                        1 -> ApkTab(vm)
                        2 -> ShellTab(vm)
                        else -> ToolsTab(vm)
                    }
                }
            }
        }

        vm.confirmRequest?.let { request ->
            AlertDialog(
                onDismissRequest = vm::dismissConfirm,
                title = { Text(request.title) },
                text = { Text(request.text) },
                confirmButton = {
                    TextButton(onClick = vm::confirmAction) { Text(request.confirmLabel) }
                },
                dismissButton = {
                    TextButton(onClick = vm::dismissConfirm) { Text("Отмена") }
                }
            )
        }
    }
}

// ---------------------------------------------------------------- подключение

@Composable
private fun ConnectionPanel(vm: TvAdbViewModel) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = vm.ipInput,
            onValueChange = vm::onIpChange,
            label = { Text("IP приставки (:5555)") },
            singleLine = true,
            enabled = !vm.connecting,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = vm::connect,
                enabled = !vm.connecting,
                modifier = Modifier.weight(1f)
            ) {
                if (vm.connecting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (vm.connecting) "Подключение…" else "Подключиться")
            }
            OutlinedButton(
                onClick = vm::disconnect,
                enabled = vm.connected && !vm.connecting,
                modifier = Modifier.weight(1f)
            ) {
                Text("Отключиться")
            }
        }
        Text(
            text = vm.statusText,
            style = MaterialTheme.typography.bodySmall,
            color = if (vm.connected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        if (vm.connecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

// --------------------------------------------------------------------- пульт

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Touchpad(vm: TvAdbViewModel) {
    var marker by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    val gate = remember { TouchpadGate() }
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .pointerInput(Unit) {
                val tapSlop = 16.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    val startY = down.position.y
                    var currentX = startX
                    var currentY = startY
                    var moved = false
                    var finished = false
                    while (!finished) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) {
                            finished = true
                            continue
                        }
                        currentX = change.position.x
                        currentY = change.position.y
                        if (change.pressed) {
                            val dx = currentX - startX
                            val dy = currentY - startY
                            if (dx * dx + dy * dy > tapSlop * tapSlop) moved = true
                            if (moved) {
                                marker = Offset(
                                    (currentX / size.width).coerceIn(0f, 1f),
                                    (currentY / size.height).coerceIn(0f, 1f)
                                )
                            }
                        } else {
                            finished = true
                        }
                        change.consume()
                    }

                    val fromX = (startX / size.width).coerceIn(0f, 1f)
                    val fromY = (startY / size.height).coerceIn(0f, 1f)
                    val toX = (currentX / size.width).coerceIn(0f, 1f)
                    val toY = (currentY / size.height).coerceIn(0f, 1f)
                    marker = Offset(toX, toY)
                    // один gesture = одна команда, и не чаще одной в 70 мс
                    if (!gate.canSend(System.currentTimeMillis())) return@awaitEachGesture
                    if (moved) {
                        vm.sendSwipe(fromX, fromY, toX, toY)
                    } else {
                        vm.sendTap(toX, toY)
                    }
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(marker.x * size.width, marker.y * size.height)
            drawCircle(color = accent, radius = 16.dp.toPx(), center = center, alpha = 0.25f)
            drawCircle(color = accent, radius = 10.dp.toPx(), center = center)
        }
        Text(
            text = "Тап — клик, свайп — жест. Не чаще 1 команды в 70 мс",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(8.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteTab(vm: TvAdbViewModel) {
    val haptic = LocalHapticFeedback.current
    val sendKey: (Int) -> Unit = { keyCode ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        vm.sendKey(keyCode)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Touchpad(vm) }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    IconButton(onClick = { sendKey(KEY_DPAD_UP) }, enabled = vm.connected) {
                        Icon(
                            Icons.Default.KeyboardArrowUp,
                            contentDescription = "Вверх",
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        IconButton(onClick = { sendKey(KEY_DPAD_LEFT) }, enabled = vm.connected) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = "Влево",
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        FilledTonalButton(
                            onClick = { sendKey(KEY_DPAD_CENTER) },
                            enabled = vm.connected
                        ) {
                            Text("OK")
                        }
                        IconButton(onClick = { sendKey(KEY_DPAD_RIGHT) }, enabled = vm.connected) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Вправо",
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                    IconButton(onClick = { sendKey(KEY_DPAD_DOWN) }, enabled = vm.connected) {
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            contentDescription = "Вниз",
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
            }
        }

        item {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { sendKey(KEY_BACK) }, enabled = vm.connected) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Назад")
                }
                OutlinedButton(onClick = { sendKey(KEY_HOME) }, enabled = vm.connected) {
                    Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Домой")
                }
                OutlinedButton(onClick = { sendKey(KEY_VOLUME_DOWN) }, enabled = vm.connected) {
                    Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Тише")
                }
                OutlinedButton(onClick = { sendKey(KEY_VOLUME_UP) }, enabled = vm.connected) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Громче")
                }
                OutlinedButton(onClick = { sendKey(KEY_VOLUME_MUTE) }, enabled = vm.connected) {
                    Icon(Icons.AutoMirrored.Filled.VolumeOff, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Mute")
                }
            }
        }

        item {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(onClick = { sendKey(KEY_MEDIA_PREVIOUS) }, enabled = vm.connected) {
                    Icon(Icons.Default.FastRewind, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Пред.")
                }
                FilledTonalButton(onClick = { sendKey(KEY_MEDIA_PLAY_PAUSE) }, enabled = vm.connected) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Пауза")
                }
                FilledTonalButton(onClick = { sendKey(KEY_MEDIA_NEXT) }, enabled = vm.connected) {
                    Icon(Icons.Default.FastForward, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("След.")
                }
                FilledTonalButton(onClick = { sendKey(KEY_POWER) }, enabled = vm.connected) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Питание")
                }
            }
        }

        item { TextSection(vm) }
    }
}

@Composable
private fun TextSection(vm: TvAdbViewModel) {
    val clipboard = LocalClipboardManager.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = vm.textToSend,
                onValueChange = vm::onTextChange,
                label = { Text("Текст на ТВ") },
                singleLine = true,
                enabled = !vm.textBusy,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { vm.sendClipboardText(clipboard.getText()?.text.orEmpty()) },
                enabled = !vm.textBusy && vm.connected
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Отправить текст из буфера обмена")
            }
            IconButton(onClick = vm::refreshImeCheck) {
                Icon(Icons.Default.Refresh, contentDescription = "Проверить ADBKeyboard")
            }
        }
        Button(
            onClick = vm::sendTextFromField,
            enabled = !vm.textBusy && vm.connected && vm.textToSend.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (vm.textBusy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Отправить текст")
        }
        Text(
            text = when {
                !vm.imeChecked ->
                    "Не-ASCII текст (кириллица) уходит через adb.sendTextViaIme. Наличие ADBKeyboard " +
                        "проверится после загрузки списка пакетов или по кнопке обновления."
                vm.adbKeyboardAvailable ->
                    "Не-ASCII текст (кириллица) уходит через adb.sendTextViaIme — ADBKeyboard на ТВ найден. " +
                        "ASCII уходит обычным adb.sendText."
                else ->
                    "Не-ASCII текст (кириллица) уходит через adb.sendTextViaIme, но ADBKeyboard не найден: " +
                        "установите ADBKeyboard.apk на ТВ и включите его в настройках ввода."
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        vm.remoteStatus?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

// ----------------------------------------------------------------------- APK

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ApkTab(vm: TvAdbViewModel) {
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installApk(uri)
    }
    val launcherPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installLauncher(uri)
    }
    val filtered = vm.filteredPackages()

    // Вся вкладка — один LazyColumn: список пакетов получает всю высоту в любой ориентации.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Button(
                onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) },
                enabled = !vm.installBusy && vm.connected,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (vm.installBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(if (vm.installBusy) "Установка…" else "Установить APK с телефона на ТВ")
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Лаунчер с телефона", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = vm.launcherPackage,
                        onValueChange = vm::onLauncherPackageChange,
                        label = { Text("Package name (можно пустым)") },
                        singleLine = true,
                        enabled = !vm.launcherBusy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = vm.freezeStockLauncher,
                            onCheckedChange = vm::onFreezeStockLauncherChange,
                            enabled = !vm.launcherBusy
                        )
                        Text("Заморозить стоковый лаунчер", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = { launcherPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) },
                        enabled = !vm.launcherBusy && vm.connected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (vm.launcherBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (vm.launcherBusy) "Установка лаунчера…" else "Выбрать APK и сделать главным")
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = vm.packageQuery,
                    onValueChange = vm::onPackageQueryChange,
                    label = { Text("Поиск пакета") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = vm.includeSystem,
                    onClick = vm::toggleIncludeSystem,
                    label = { Text(if (vm.includeSystem) "Все" else "Юзер") }
                )
                IconButton(
                    onClick = vm::loadPackages,
                    enabled = !vm.packagesLoading && vm.connected
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Обновить список пакетов")
                }
            }
        }

        if (vm.packagesLoading) {
            item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }

        vm.apkStatus?.let { status ->
            item {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        if (filtered.isEmpty() && !vm.packagesLoading) {
            item {
                Text(
                    text = if (!vm.connected) {
                        "Подключитесь к ТВ и нажмите «Обновить список пакетов»"
                    } else {
                        "Ничего не найдено"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp)
                )
            }
        }

        items(filtered, key = { it.packageName }) { entry ->
            AppRow(vm, entry)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppRow(vm: TvAdbViewModel, entry: AppEntry) {
    val busy = vm.busyPackage != null
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = entry.packageName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    if (entry.system) append("системное · ")
                    append(if (entry.disabled) "заморожено" else "активно")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = { vm.launchApp(entry.packageName) }, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Filled.Launch, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Запустить", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = { vm.requestToggleEnabled(entry) }, enabled = !busy) {
                    Icon(
                        imageVector = if (entry.disabled) Icons.Default.Check else Icons.Default.Block,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (entry.disabled) "Разморозить" else "Заморозить",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                TextButton(onClick = { vm.requestUninstall(entry) }, enabled = !busy) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Удалить", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// -------------------------------------------------------------- терминал

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellTab(vm: TvAdbViewModel) {
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val lineCount = vm.terminalLines.size

    LaunchedEffect(lineCount) {
        if (lineCount > 0) {
            listState.animateScrollToItem(lineCount - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(SHELL_PRESETS) { preset ->
                AssistChip(
                    onClick = { vm.runShell(preset) },
                    label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Вывод", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { clipboard.setText(AnnotatedString(vm.terminalText())) }) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Копировать")
            }
            TextButton(onClick = vm::clearTerminal) {
                Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Очистить")
            }
        }

        if (vm.shellBusy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(vm.terminalLines) { line ->
                Text(
                    text = line.text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (line.isCommand) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = vm.shellInput,
                onValueChange = vm::onShellInputChange,
                label = { Text("adb shell …") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = vm::runShellInput, enabled = !vm.shellBusy) {
                Text("Выполнить")
            }
        }
    }
}

// -------------------------------------------------------------------- фишки

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ToolsTab(vm: TvAdbViewModel) {
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pushFile(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScanCard(vm) }
        item { StatsCard(vm) }
        item { ScreenshotCard(vm) }
        item { PowerCard(vm) }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Файл на ТВ", style = MaterialTheme.typography.titleSmall)
                    Button(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        enabled = !vm.pushBusy && vm.connected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (vm.pushBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (vm.pushBusy) "Отправка файла…" else "Отправить файл в /sdcard/Download")
                    }
                }
            }
        }
        vm.toolsStatus?.let { status ->
            item {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
        item { UpdateCard(vm) }
    }
}

/**
 * Обновление приложения: проверка GitHub Releases, загрузка APK
 * и передача его системному установщику.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateCard(vm: TvAdbViewModel) {
    val info = vm.updateInfo
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Обновление приложения", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Установлена версия ${vm.currentVersion}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (info != null) {
                Text(
                    text = buildString {
                        append("Доступна версия ").append(info.versionName)
                        if (info.apkSizeBytes > 0) {
                            append(" · ").append(formatSize(info.apkSizeBytes))
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (info.notes.isNotBlank()) {
                    Text(
                        text = info.notes.lineSequence()
                            .filter { it.isNotBlank() }
                            .take(6)
                            .joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (vm.updateDownloading) {
                LinearProgressIndicator(
                    progress = { vm.updateProgress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Скачано ${vm.updateProgress}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.checkForUpdates() },
                    enabled = !vm.updateChecking && !vm.updateDownloading
                ) {
                    if (vm.updateChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (vm.updateChecking) "Проверка…" else "Проверить обновления")
                }
                if (info != null) {
                    Button(
                        onClick = vm::downloadAndInstallUpdate,
                        enabled = !vm.updateDownloading
                    ) {
                        Text("Скачать и установить")
                    }
                }
            }
            vm.updateMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes >= 1.0) "%.1f МБ".format(megabytes) else "${bytes / 1024} КБ"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScanCard(vm: TvAdbViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Поиск ТВ в локальной сети", style = MaterialTheme.typography.titleSmall)
            Button(
                onClick = vm::scanNetwork,
                enabled = !vm.scanBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (vm.scanBusy) "Сканирование…" else "Найти ТВ (порт 5555)")
            }
            if (vm.scanBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    text = "Проверено ${vm.scanDone} из ${vm.scanTotal}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (vm.foundIps.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    vm.foundIps.forEach { ip ->
                        AssistChip(onClick = { vm.useFoundIp(ip) }, label = { Text(ip) })
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsCard(vm: TvAdbViewModel) {
    val stats = vm.stats
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Мониторинг устройства",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = vm::loadStats, enabled = !vm.statsBusy && vm.connected) {
                    if (vm.statsBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Обновить")
                }
            }
            if (vm.statsBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (stats == null) {
                Text(
                    text = "Нажмите «Обновить», чтобы прочитать модель, температуру, ОЗУ и память.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text("${stats.manufacturer} ${stats.model}", fontWeight = FontWeight.SemiBold)
                Text(
                    "Android ${stats.androidVersion} · Экран ${stats.resolution}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Температура: ${stats.tempCelsius}", style = MaterialTheme.typography.bodySmall)
                Text("ОЗУ: ${stats.ramInfo}", style = MaterialTheme.typography.bodySmall)
                Text("Память /data: ${stats.storageInfo}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ScreenshotCard(vm: TvAdbViewModel) {
    val bitmap = vm.screenshot
    val markerX = vm.markerX
    val markerY = vm.markerY
    val markerColor = MaterialTheme.colorScheme.primary

    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Экран ТВ",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = vm::takeScreenshot, enabled = !vm.screenshotBusy && vm.connected) {
                    if (vm.screenshotBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (bitmap == null) "Снять" else "Обновить")
                }
            }
            if (vm.screenshotBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (bitmap == null) {
                Text(
                    text = "Тап по картинке — клик на ТВ. Скриншот сам не обновляется: " +
                        "жмите «Снять»/«Обновить», чтобы не гонять 1–3 секунды на каждый тап.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val ratio = if (bitmap.height > 0) {
                    bitmap.width.toFloat() / bitmap.height.toFloat()
                } else {
                    16f / 9f
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                        .border(1.dp, markerColor, RoundedCornerShape(8.dp))
                        .pointerInput(bitmap) {
                            detectTapGestures { offset ->
                                vm.tapOnScreenshot(
                                    (offset.x / size.width).coerceIn(0f, 1f),
                                    (offset.y / size.height).coerceIn(0f, 1f)
                                )
                            }
                        }
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Экран ТВ",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (markerX != null && markerY != null) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawCircle(
                                color = markerColor,
                                radius = 9.dp.toPx(),
                                center = Offset(markerX * size.width, markerY * size.height),
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }
                    }
                }
                if (markerX != null && markerY != null) {
                    Text(
                        text = "Последний тап: ${(markerX * 100).toInt()}% / ${(markerY * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PowerCard(vm: TvAdbViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Питание и перезагрузка", style = MaterialTheme.typography.titleSmall)
            if (vm.rebootBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { vm.requestReboot("") },
                    enabled = vm.connected && !vm.rebootBusy
                ) {
                    Text("Перезагрузка")
                }
                OutlinedButton(
                    onClick = { vm.requestReboot("recovery") },
                    enabled = vm.connected && !vm.rebootBusy
                ) {
                    Text("Recovery")
                }
                OutlinedButton(
                    onClick = { vm.requestReboot("bootloader") },
                    enabled = vm.connected && !vm.rebootBusy
                ) {
                    Text("Bootloader")
                }
            }
        }
    }
}
