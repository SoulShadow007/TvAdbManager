package com.example.tvadbmanager

import android.graphics.SurfaceTexture
import android.os.Bundle
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.filled.Mouse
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
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.withTimeoutOrNull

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

/** Удержание на тачпаде, после которого нажатие превращается в перетаскивание. */
private const val LONG_PRESS_MS = 500L

/** «Без таймаута» для withTimeoutOrNull: ждём следующее событие сколько нужно. */
private const val NO_TIMEOUT_MS = 600_000L

private val SHELL_PRESETS = listOf(
    "wm size",
    "getprop ro.product.model",
    "ip addr show wlan0",
    "dumpsys activity activities | grep mResumedActivity",
    "pm list packages -3",
    "df -h"
)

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
                            TextButton(onClick = { vm.selectTab(4) }) {
                                Text("Обновление", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(end = 14.dp)
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (vm.connected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        }
                                    )
                            )
                            Text(
                                text = if (vm.connected) "Подключено" else "Нет связи",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (vm.connected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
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
                        icon = { Icon(Icons.Default.Mouse, contentDescription = null) },
                        label = { Text("Мышь") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 2,
                        onClick = { vm.selectTab(2) },
                        icon = { Icon(Icons.Default.Apps, contentDescription = null) },
                        label = { Text("APK") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 3,
                        onClick = { vm.selectTab(3) },
                        icon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                        label = { Text("Shell") }
                    )
                    NavigationBarItem(
                        selected = vm.selectedTab == 4,
                        onClick = { vm.selectTab(4) },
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
                        1 -> MouseTab(vm)
                        2 -> ApkTab(vm)
                        3 -> ShellTab(vm)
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

/** Компактная строка подключённого устройства: имя, адрес и отключение. */
@Composable
private fun ConnectedBar(vm: TvAdbViewModel) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = vm.deviceName ?: "Устройство",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = vm.statusText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(onClick = vm::disconnect) { Text("Отключить") }
    }
}

@Composable
private fun ConnectionPanel(vm: TvAdbViewModel) {
    // Подключено: панель занимает одну строку, IP больше не нужен,
    // и вкладкам остаётся почти весь экран
    if (vm.connected) {
        ConnectedBar(vm)
        return
    }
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

// ---------------------------------------------------------------------- мышь

/**
 * Вкладка «Мышь».
 *
 * Сверху — живой экран ТВ с курсором, снизу — площадка тачпада. Экран здесь не
 * для красоты: когда смотришь на приставку через телефон, только по трансляции
 * видно, куда попал указатель и что вообще происходит на ТВ.
 */
@Composable
private fun MouseTab(vm: TvAdbViewModel) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScreenPreview(
            vm = vm,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
            showCursor = true
        )
        Touchpad(vm, Modifier.weight(1f))
        TouchpadFooter(vm, haptic)
    }
}

/**
 * Живой экран ТВ с курсором мыши поверх картинки.
 *
 * Курсор рисуем сами, а не ждём его из потока: экран приходит как видео, и
 * системного указателя ТВ в этом видео может не быть (приложения на Android TV
 * часто прячут его). Позиция берётся с ТВ — её присылает сам инжектор.
 */
@Composable
private fun ScreenPreview(
    vm: TvAdbViewModel,
    modifier: Modifier = Modifier,
    showCursor: Boolean
) {
    val ripple = remember { Animatable(0f) }
    LaunchedEffect(vm.clickTick) {
        if (vm.clickTick > 0) {
            ripple.snapTo(1f)
            ripple.animateTo(0f, tween(320))
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        VideoLayer(vm)
        if (vm.screenState == ScreenState.FALLBACK) {
            vm.fallbackFrame?.let { frame ->
                Image(
                    bitmap = frame.asImageBitmap(),
                    contentDescription = "Экран ТВ",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (vm.screenState != ScreenState.STREAMING && vm.screenState != ScreenState.FALLBACK) {
            Text(
                text = when {
                    !vm.connected -> "Нет подключения"
                    vm.screenState == ScreenState.STARTING -> "Запускаю поток…"
                    vm.screenState == ScreenState.ERROR -> vm.screenMessage ?: "Поток не запустился"
                    else -> "Трансляция выключена"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (showCursor && vm.screenState == ScreenState.STREAMING) {
            CursorOverlay(vm, ripple.value)
        }

        MouseStatePill(
            vm = vm,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
        )

        if (vm.connected && vm.screenState != ScreenState.STREAMING) {
            IconButton(
                onClick = vm::restartScreen,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Перезапустить трансляцию",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** Стрелка-курсор и вспышка клика в точке указателя. */
@Composable
private fun CursorOverlay(vm: TvAdbViewModel, flash: Float) {
    val x = vm.cursorX
    val y = vm.cursorY
    val arrow = Color.White
    val outline = Color.Black
    Canvas(Modifier.fillMaxSize()) {
        val px = x * size.width
        val py = y * size.height
        val unit = 1.5.dp.toPx()

        if (flash > 0.01f) {
            drawCircle(
                color = arrow.copy(alpha = 0.5f * flash),
                radius = (10f + 26f * (1f - flash)) * unit,
                center = Offset(px, py),
                style = Stroke(width = 2f * unit)
            )
        }

        // Классическая стрелка: она не теряется на светлом и на тёмном кадре
        val path = Path().apply {
            moveTo(px, py)
            lineTo(px, py + 17f * unit)
            lineTo(px + 4.6f * unit, py + 12.8f * unit)
            lineTo(px + 7.4f * unit, py + 18.8f * unit)
            lineTo(px + 10.4f * unit, py + 17.3f * unit)
            lineTo(px + 7.6f * unit, py + 11.3f * unit)
            lineTo(px + 13.2f * unit, py + 11.3f * unit)
            close()
        }
        drawPath(path, color = outline.copy(alpha = 0.45f), style = Stroke(width = 3.4f * unit))
        drawPath(path, color = arrow)
        drawPath(path, color = outline, style = Stroke(width = 1.1f * unit))
    }
}

/** Компактная плашка: как именно сейчас двигается указатель. */
@Composable
private fun MouseStatePill(vm: TvAdbViewModel, modifier: Modifier = Modifier) {
    val accent = when (vm.mouseState) {
        MouseState.LIVE -> MaterialTheme.colorScheme.primary
        MouseState.STARTING -> MaterialTheme.colorScheme.secondary
        MouseState.FALLBACK -> MaterialTheme.colorScheme.tertiary
        MouseState.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.86f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = vm.mouseState.title,
            style = MaterialTheme.typography.labelSmall,
            color = accent
        )
        if (vm.mouseState == MouseState.STARTING) {
            CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp)
        }
    }
}

/**
 * Площадка тачпада.
 *
 * Жесты:
 *  - палец по площадке — двигает указатель;
 *  - тап — клик;
 *  - задержал палец и повёл — перетаскивание (кнопка мыши зажата);
 *  - два пальца — прокрутка.
 */
@Composable
private fun Touchpad(vm: TvAdbViewModel, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    var active by remember { mutableStateOf(false) }
    val enabled = vm.connected
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.outlineVariant
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(width = if (active) 2.dp else 1.dp, color = borderColor, shape = RoundedCornerShape(20.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val slopPx = 6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()

                    var movedPx = 0f
                    var dragging = false
                    var scrolling = false
                    var last = down.position

                    while (true) {
                        // Пока палец лежит без движения — ждём: удержание включает
                        // перетаскивание, поэтому замирание отличается от тапа по времени
                        val waitLongPress = !dragging && !scrolling && movedPx <= slopPx
                        val event = withTimeoutOrNull(if (waitLongPress) LONG_PRESS_MS else NO_TIMEOUT_MS) {
                            awaitPointerEvent()
                        }
                        if (event == null) {
                            if (!dragging) {
                                dragging = true
                                active = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                vm.touchpadPress()
                            }
                            continue
                        }

                        val alive = event.changes.filter { it.pressed }
                        if (alive.isEmpty()) break

                        // Средняя точка пальцев: по ней одинаково работают и один, и два пальца
                        val current = alive.fold(Offset.Zero) { acc, change -> acc + change.position } /
                            alive.size.toFloat()
                        val delta = current - last
                        last = current
                        movedPx += delta.getDistance()
                        alive.forEach { it.consume() }

                        if (alive.size >= 2) {
                            if (!scrolling) {
                                scrolling = true
                                active = false
                                if (dragging) {
                                    // Ушли в прокрутку вторым пальцем — кнопку отпускаем
                                    dragging = false
                                    vm.touchpadRelease()
                                }
                            }
                            vm.touchpadScroll(delta.y / size.height)
                        } else if (!scrolling) {
                            if (movedPx > slopPx) active = true
                            vm.touchpadMove(delta.x / size.width, delta.y / size.height)
                        }
                    }

                    active = false
                    when {
                        scrolling -> vm.touchpadScrollEnd()
                        dragging -> vm.touchpadRelease()
                        movedPx <= slopPx -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            vm.touchpadClick()
                        }
                        else -> vm.touchpadSettle()
                    }
                }
            }
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Mouse,
                contentDescription = null,
                tint = if (active) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = if (enabled) "Площадка: ведите палец — стрелка на экране" else "Подключитесь к ТВ",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Text(
                text = "тап — клик · задержать и вести — перетаскивание · два пальца — прокрутка",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun TouchpadFooter(vm: TvAdbViewModel, haptic: HapticFeedback) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Скорость",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = vm.sensitivity,
                onValueChange = vm::updateSensitivity,
                valueRange = 0.5f..3.5f,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = String.format("%.1f×", vm.sensitivity),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.sendKey(KEY_BACK)
                },
                enabled = vm.connected,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Назад")
            }
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.sendKey(KEY_HOME)
                },
                enabled = vm.connected,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Домой")
            }
            OutlinedButton(
                onClick = { vm.scrollContent(false) },
                enabled = vm.connected,
                modifier = Modifier.size(52.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Прокрутить вверх")
            }
            OutlinedButton(
                onClick = { vm.scrollContent(true) },
                enabled = vm.connected,
                modifier = Modifier.size(52.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Прокрутить вниз")
            }
        }
    }
}

/** TextureView выбран не случайно: в отличие от SurfaceView он не «прорезает» слой, поэтому поверх картинки можно рисовать. */
@Composable
private fun VideoLayer(vm: TvAdbViewModel) {
    val context = LocalContext.current
    val texture = remember { TextureView(context) }

    DisposableEffect(texture) {
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                vm.attachScreen(Surface(st), texture)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                vm.detachScreen(texture)
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        texture.surfaceTextureListener = listener
        // Если поверхность уже готова, сигнала от системы не будет — подключаемся сразу
        texture.surfaceTexture?.let { vm.attachScreen(Surface(it), texture) }
        onDispose {
            texture.surfaceTextureListener = null
            vm.detachScreen(texture)
        }
    }

    AndroidView(factory = { texture }, modifier = Modifier.fillMaxSize())
}

/**
 * Трансляция экрана ТВ для вкладки «Фишки»: та же картинка, что и во вкладке
 * «Мышь», только квадратом в карточке и без курсора.
 */
@Composable
private fun LiveScreenCard(vm: TvAdbViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Экран ТВ",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = when (vm.screenState) {
                        ScreenState.STREAMING -> "${vm.videoWidth}×${vm.videoHeight}"
                        ScreenState.STARTING -> "запуск…"
                        ScreenState.FALLBACK -> "покадрово"
                        ScreenState.ERROR -> "ошибка"
                        ScreenState.IDLE -> "выключено"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ScreenPreview(
                vm = vm,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
                showCursor = false
            )
            if (vm.screenState == ScreenState.ERROR || vm.screenState == ScreenState.FALLBACK) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = vm.screenMessage ?: "Поток экрана недоступен",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = vm::restartScreen, enabled = vm.connected) { Text("Повторить") }
                }
            }
        }
    }
}

// --------------------------------------------------------------------- пульт

/**
 * Пульт. Каждая группа кнопок — отдельная карточка: так палец не промахивается
 * между «громче» и «питание», и видно, что к чему относится.
 */
@Composable
private fun RemoteTab(vm: TvAdbViewModel) {
    val haptic = LocalHapticFeedback.current
    val sendKey: (Int) -> Unit = { keyCode ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        vm.sendKey(keyCode)
    }

    Column(Modifier.fillMaxSize()) {
        // Экран сверху: по нему видно, куда попал фокус после нажатия
        ScreenPreview(
            vm = vm,
            modifier = Modifier
                .padding(start = 12.dp, end = 12.dp, top = 4.dp)
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
            showCursor = false
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SectionCard("Навигация") {
                    DPad(vm, sendKey)
                }
            }
            item {
                SectionCard("Громкость") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PillKey(
                            icon = Icons.AutoMirrored.Filled.VolumeDown,
                            label = "Тише",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_VOLUME_DOWN) }
                        PillKey(
                            icon = Icons.AutoMirrored.Filled.VolumeUp,
                            label = "Громче",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_VOLUME_UP) }
                        PillKey(
                            icon = Icons.AutoMirrored.Filled.VolumeOff,
                            label = "Mute",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_VOLUME_MUTE) }
                    }
                }
            }
            item {
                SectionCard("Медиа") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PillKey(
                            icon = Icons.Default.FastRewind,
                            label = "Пред.",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_MEDIA_PREVIOUS) }
                        PillKey(
                            icon = Icons.Default.PlayArrow,
                            label = "Пауза",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_MEDIA_PLAY_PAUSE) }
                        PillKey(
                            icon = Icons.Default.FastForward,
                            label = "След.",
                            enabled = vm.connected,
                            modifier = Modifier.weight(1f)
                        ) { sendKey(KEY_MEDIA_NEXT) }
                    }
                }
            }
            item {
                SectionCard("Питание") {
                    PillKey(
                        icon = Icons.Default.PowerSettingsNew,
                        label = "Выключить или разбудить ТВ",
                        enabled = vm.connected,
                        modifier = Modifier.fillMaxWidth()
                    ) { sendKey(KEY_POWER) }
                }
            }
            item {
                SectionCard("Текст на ТВ") {
                    TextSection(vm)
                }
            }
        }
    }
}

/** Крестовина с крупной кнопкой OK: основные кнопки ТВ-пульта в одном месте. */
@Composable
private fun DPad(vm: TvAdbViewModel, sendKey: (Int) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DPadKey(Icons.Default.KeyboardArrowUp, "Вверх", vm.connected) { sendKey(KEY_DPAD_UP) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DPadKey(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Влево", vm.connected) {
                sendKey(KEY_DPAD_LEFT)
            }
            FilledTonalButton(
                onClick = { sendKey(KEY_DPAD_CENTER) },
                enabled = vm.connected,
                shape = CircleShape,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(78.dp)
            ) {
                Text("OK", style = MaterialTheme.typography.titleMedium)
            }
            DPadKey(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Вправо", vm.connected) {
                sendKey(KEY_DPAD_RIGHT)
            }
        }
        DPadKey(Icons.Default.KeyboardArrowDown, "Вниз", vm.connected) { sendKey(KEY_DPAD_DOWN) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PillKey(Icons.AutoMirrored.Filled.ArrowBack, "Назад", vm.connected) { sendKey(KEY_BACK) }
            PillKey(Icons.Default.Home, "Домой", vm.connected) { sendKey(KEY_HOME) }
        }
    }
}

/** Кнопка крестовины: крупная квадратная площадка, читается на ощупь. */
@Composable
private fun DPadKey(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(64.dp)
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(30.dp))
    }
}

/** Кнопка с иконкой и подписью — для громкости, медиа и питания. */
@Composable
private fun PillKey(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = modifier
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Карточка-секция: заголовок мелким шрифтом и содержимое с одинаковыми отступами. */
@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            content()
        }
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
        item { LiveScreenCard(vm) }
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
