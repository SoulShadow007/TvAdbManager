package com.example.tvadbmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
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

/** Вкладка нижней навигации: подпись и иконка, чтобы порядок жил в одном месте. */
private data class AppTab(val title: String, val icon: ImageVector)

private val APP_TABS = listOf(
    AppTab("Пульт", Icons.Default.Gamepad),
    AppTab("Мышь", Icons.Default.Mouse),
    AppTab("APK", Icons.Default.Apps),
    AppTab("Shell", Icons.Default.Terminal),
    AppTab("Фишки", Icons.Default.Build)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Тему читаем до первого кадра: окно и системные панели сразу в сохранённых
        // цветах, поэтому при старте нет вспышки дефолтного графита.
        val savedTheme = AppThemeStore.load(this)
        applyWindowChrome(window, window.decorView, AppThemes.byId(savedTheme).scheme)

        setContent {
            val context = LocalContext.current
            var themeId by remember { mutableStateOf(savedTheme) }
            TvAdbTheme(themeId = themeId) {
                TvAdbScreen(
                    vm = viewModel(),
                    themeId = themeId,
                    onThemeSelected = { id ->
                        themeId = id
                        AppThemeStore.save(context, id)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvAdbScreen(
    vm: TvAdbViewModel,
    themeId: String = AppThemes.Default.id,
    onThemeSelected: (String) -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }

    // Ошибки показываем текстом из Result.failure(e).exceptionOrNull()?.message.
    LaunchedEffect(vm.errorTick) {
        val message = vm.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
        vm.clearError()
    }

    AppBackground {
        Scaffold(
            containerColor = Color.Transparent,
            // Фон прозрачный (под ним градиент темы), поэтому цвет контента задаём явно:
            // иначе текст вне карточек остался бы чёрным по умолчанию и пропал на тёмной теме.
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = { TvAdbTopBar(vm) },
            snackbarHost = {
                SnackbarHost(snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = MaterialTheme.shapes.medium,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        actionColor = MaterialTheme.colorScheme.primary
                    )
                }
            },
            bottomBar = { TvAdbBottomBar(vm) }
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                // Строка подключённого устройства дублировала заголовок и отнимала высоту
                // у пульта и тачпада — на этих двух вкладках её нет. Форма подключения
                // (пока связи нет) остаётся везде, иначе подключиться было бы неоткуда,
                // а «Отключить» доступно на APK, Shell и «Фишках».
                val compactBarVisible = !(vm.connected && (vm.selectedTab == 0 || vm.selectedTab == 1))
                AnimatedVisibility(
                    visible = compactBarVisible,
                    enter = fadeIn(tween(durationMillis = 160)) + expandVertically(tween(durationMillis = 200)),
                    exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(tween(durationMillis = 180))
                ) {
                    ConnectionPanel(vm)
                }

                // weight(1f) обязателен: без него вкладка меряется по всей высоте колонки
                // и низ экрана обрезается.
                Box(Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = vm.selectedTab,
                        transitionSpec = { tabTransition(initialState, targetState) },
                        label = "tabContent"
                    ) { tab ->
                        when (tab) {
                            0 -> RemoteTab(vm)
                            1 -> MouseTab(vm)
                            2 -> ApkTab(vm)
                            3 -> ShellTab(vm)
                            else -> ToolsTab(vm, themeId, onThemeSelected)
                        }
                    }
                }
            }
        }

        vm.confirmRequest?.let { request ->
            AlertDialog(
                onDismissRequest = vm::dismissConfirm,
                shape = MaterialTheme.shapes.large,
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

/**
 * Смена вкладки: короткий сдвиг в сторону движения и мягкое проявление.
 * 200–260 мс — заметно, но не заставляет ждать.
 */
private fun tabTransition(from: Int, to: Int): ContentTransform {
    val forward = to >= from
    val shift = 12
    return ContentTransform(
        targetContentEnter = fadeIn(tween(durationMillis = 200)) +
            slideInHorizontally(tween(durationMillis = 260)) { width ->
                if (forward) width / shift else -width / shift
            },
        initialContentExit = fadeOut(tween(durationMillis = 140)) +
            slideOutHorizontally(tween(durationMillis = 220)) { width ->
                if (forward) -width / shift else width / shift
            },
        sizeTransform = SizeTransform(clip = true)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TvAdbTopBar(vm: TvAdbViewModel) {
    TopAppBar(
        title = {
            Column {
                Text(
                    text = "TV ADB Manager",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = vm.deviceName?.takeIf { it.isNotBlank() } ?: "Пульт и тачпад для телевизора",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        actions = {
            if (vm.updateInfo != null) {
                TextButton(onClick = { vm.selectTab(4) }) {
                    Text("Обновление", style = MaterialTheme.typography.labelMedium)
                }
            }
            ConnectionPill(vm)
            Spacer(Modifier.width(12.dp))
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
    )
}

/** Состояние связи одной пилюлей: подключение «дышит», остальные состояния просто меняют цвет. */
@Composable
private fun ConnectionPill(vm: TvAdbViewModel) {
    val scheme = MaterialTheme.colorScheme
    val connecting = vm.connecting
    val label = when {
        connecting -> "Подключение…"
        vm.connected -> "На связи"
        else -> "Нет связи"
    }
    val color by animateColorAsState(
        targetValue = when {
            connecting -> scheme.secondary
            vm.connected -> scheme.primary
            else -> scheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 220),
        label = "pillColor"
    )

    AnimatedContent(
        targetState = label,
        transitionSpec = {
            ContentTransform(
                targetContentEnter = fadeIn(tween(durationMillis = 180)),
                initialContentExit = fadeOut(tween(durationMillis = 120)),
                sizeTransform = SizeTransform(clip = false)
            )
        },
        label = "pillLabel"
    ) { text ->
        StatusPill(text = text, color = color, pulsing = connecting)
    }
}

@Composable
private fun TvAdbBottomBar(vm: TvAdbViewModel) {
    val haptic = LocalHapticFeedback.current
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
        tonalElevation = 0.dp
    ) {
        APP_TABS.forEachIndexed { index, tab ->
            val selected = vm.selectedTab == index
            val iconScale by animateFloatAsState(
                targetValue = if (selected) 1.12f else 1f,
                animationSpec = tween(durationMillis = 180),
                label = "tabIconScale"
            )
            NavigationBarItem(
                selected = selected,
                onClick = {
                    if (!selected) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.selectTab(index)
                    }
                },
                icon = {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        modifier = Modifier.graphicsLayer {
                            scaleX = iconScale
                            scaleY = iconScale
                        }
                    )
                },
                label = { Text(tab.title, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}

// ---------------------------------------------------------------- подключение

/** Компактная строка подключённого устройства: имя, статус и отключение. */
@Composable
private fun ConnectedBar(vm: TvAdbViewModel) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = AppDimens.ScreenPadding, end = AppDimens.ScreenPadding, top = 6.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surface)
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(scheme.primary)
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = vm.deviceName ?: "Устройство",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = vm.statusText,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(onClick = vm::disconnect) {
            Text("Отключить", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ConnectionPanel(vm: TvAdbViewModel) {
    // Подключено: панель занимает одну строку, IP больше не нужен,
    // и вкладкам остаётся почти весь экран.
    if (vm.connected) {
        ConnectedBar(vm)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = AppDimens.ScreenPadding, end = AppDimens.ScreenPadding, top = 6.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = vm.ipInput,
            onValueChange = vm::onIpChange,
            label = { Text("IP приставки (:5555)") },
            singleLine = true,
            enabled = !vm.connecting,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.connect()
                },
                enabled = !vm.connecting,
                shape = MaterialTheme.shapes.small,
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
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f)
            ) {
                Text("Отключиться")
            }
        }
        Text(
            text = vm.statusText,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        ProgressLine(visible = vm.connecting)
    }
}

// ---------------------------------------------------------------------- мышь

/**
 * Вкладка «Мышь».
 *
 * Сам экран переехал в MousePadScreen.kt: это тачпад с кнопками мыши, статусом
 * курсора, диагностикой и справкой. Здесь остаётся только вход — каркас экрана
 * и остальные вкладки о переезде ничего не знают.
 *
 * Экран ТВ намеренно не показывается: указатель живёт на телевизоре и его рисует
 * сам ТВ, а приложению не нужен ни поток экрана, ни собственная стрелка.
 */
@Composable
private fun MouseTab(vm: TvAdbViewModel) {
    MousePadScreen(vm)
}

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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = AppDimens.ScreenPadding, end = AppDimens.ScreenPadding, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(AppDimens.CardGap)
    ) {
        if (!vm.connected) {
            item { OfflineNotice("Нет связи с ТВ — пульт оживёт сразу после подключения.") }
        }
        item {
            SectionCard(title = "Навигация", icon = Icons.Default.Gamepad) {
                DPad(vm, sendKey)
            }
        }
        item {
            SectionCard(title = "Громкость", icon = Icons.AutoMirrored.Filled.VolumeUp) {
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
                        label = "Без звука",
                        enabled = vm.connected,
                        modifier = Modifier.weight(1f)
                    ) { sendKey(KEY_VOLUME_MUTE) }
                }
            }
        }
        item {
            SectionCard(title = "Медиа", icon = Icons.Default.PlayArrow) {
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
            SectionCard(title = "Питание", icon = Icons.Default.PowerSettingsNew) {
                PillKey(
                    icon = Icons.Default.PowerSettingsNew,
                    label = "Выключить или разбудить ТВ",
                    enabled = vm.connected,
                    modifier = Modifier.fillMaxWidth()
                ) { sendKey(KEY_POWER) }
            }
        }
        item {
            SectionCard(title = "Текст на ТВ", icon = Icons.AutoMirrored.Filled.Send) {
                TextSection(vm)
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
            val okInteraction = remember { MutableInteractionSource() }
            FilledTonalButton(
                onClick = { sendKey(KEY_DPAD_CENTER) },
                enabled = vm.connected,
                shape = CircleShape,
                contentPadding = PaddingValues(0.dp),
                interactionSource = okInteraction,
                modifier = Modifier
                    .size(80.dp)
                    .pressScale(okInteraction, pressedScale = 0.93f)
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
    val interaction = remember { MutableInteractionSource() }
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(0.dp),
        interactionSource = interaction,
        modifier = Modifier
            .size(66.dp)
            .pressScale(interaction)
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
    val interaction = remember { MutableInteractionSource() }
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        interactionSource = interaction,
        modifier = modifier
            .heightIn(min = 50.dp)
            .pressScale(interaction)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TextSection(vm: TvAdbViewModel) {
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                shape = MaterialTheme.shapes.small,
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
        val sendInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                vm.sendTextFromField()
            },
            enabled = !vm.textBusy && vm.connected && vm.textToSend.isNotEmpty(),
            shape = MaterialTheme.shapes.small,
            interactionSource = sendInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .pressScale(sendInteraction)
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
    val haptic = LocalHapticFeedback.current

    // Вся вкладка — один LazyColumn: список пакетов получает всю высоту в любой ориентации.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = AppDimens.ScreenPadding, end = AppDimens.ScreenPadding, top = 8.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(AppDimens.CardGap)
    ) {
        item { SectionHeader("Установка") }

        item {
            AppCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(AppDimens.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("APK с телефона", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Выберите файл — приложение поставит его на ТВ и покажет результат установки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val installInteraction = remember { MutableInteractionSource() }
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            apkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                        },
                        enabled = !vm.installBusy && vm.connected,
                        shape = MaterialTheme.shapes.small,
                        interactionSource = installInteraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScale(installInteraction)
                    ) {
                        if (vm.installBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (vm.installBusy) "Установка…" else "Установить APK на ТВ")
                    }
                    ProgressLine(visible = vm.installBusy)
                }
            }
        }

        item { SectionHeader("Лаунчер") }

        item {
            LauncherCard(
                vm = vm,
                onPickLauncherFile = {
                    launcherPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                }
            )
        }

        item {
            SectionHeader(
                text = if (filtered.isEmpty()) "Приложения" else "Приложения · ${filtered.size}"
            )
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
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = vm.includeSystem,
                    onClick = vm::toggleIncludeSystem,
                    label = { Text(if (vm.includeSystem) "Все" else "Юзер") }
                )
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.loadPackages()
                    },
                    enabled = !vm.packagesLoading && vm.connected
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Обновить список пакетов")
                }
            }
        }

        item { ProgressLine(visible = vm.packagesLoading) }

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
                EmptyState(
                    icon = Icons.Default.Apps,
                    title = if (vm.connected) "Ничего не найдено" else "Список ещё не загружен",
                    text = if (vm.connected) {
                        "Измените запрос или разрешите показывать системные приложения."
                    } else {
                        "Подключитесь к ТВ и нажмите «Обновить список пакетов»."
                    }
                )
            }
        }

        items(filtered, key = { it.packageName }) { entry ->
            AppRow(vm, entry)
        }
    }
}

/** «3.0.0 (1569)» → [3, 0, 0, 1569]: версии сравниваем числами, а не строками. */
private fun versionTokens(raw: String?): List<Int> =
    raw.orEmpty()
        .split(Regex("[^0-9]+"))
        .mapNotNull { it.toIntOrNull() }

/** <0 — установленная старее вшитой, >0 — новее, 0 — одинаковые (или обе неизвестны). */
private fun compareVersions(installed: String?, bundled: String?): Int {
    val left = versionTokens(installed)
    val right = versionTokens(bundled)
    for (index in 0 until maxOf(left.size, right.size)) {
        val a = left.getOrElse(index) { 0 }
        val b = right.getOrElse(index) { 0 }
        if (a != b) return a.compareTo(b)
    }
    return 0
}

/**
 * Плитка «Лаунчер» под ShadowDeck: одна основная кнопка, которая сама понимает,
 * что делать — установить, обновить или назначить главным экраном.
 *
 * Версии не понижаем: если на ТВ стоит новее вшитой, кнопка предлагает только HOME.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LauncherCard(vm: TvAdbViewModel, onPickLauncherFile: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val installed = vm.shadowDeckInstalled
    val bundled = vm.shadowDeckBundled
    val busy = vm.launcherBusy
    val versionDelta = compareVersions(installed, bundled)
    val actionEnabled = vm.connected && !busy
    var advanced by remember { mutableStateOf(false) }

    // Установка нужна, если на ТВ пусто или версия старее вшитой.
    val installNeeded = installed == null || (bundled != null && versionDelta < 0)
    val primaryLabel = when {
        installed == null -> "Установить ShadowDeck"
        installNeeded -> "Обновить ShadowDeck"
        else -> "Сделать главным"
    }
    val primaryEnabled = actionEnabled && (installed != null || bundled != null)
    val primaryAction: () -> Unit = {
        if (installNeeded) vm.installShadowDeck() else vm.makeShadowDeckHome()
    }

    val stateText = when {
        !vm.connected -> "Нет связи"
        busy -> "Идёт установка"
        installed == null -> "Не установлен"
        installNeeded -> "Нужно обновить"
        else -> "Готово"
    }
    val stateColor = when {
        !vm.connected -> scheme.tertiary
        busy -> scheme.primary
        installed == null -> scheme.primary
        installNeeded -> scheme.tertiary
        else -> scheme.secondary
    }

    SectionCard(
        title = "ShadowDeck",
        icon = Icons.Default.Home,
        trailing = { StatusPill(text = stateText, color = stateColor, pulsing = busy) }
    ) {
        Text(
            text = "Рабочий стол и запуск приложений на ТВ. Пакет com.slimbox.pulselauncher.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )

        AppCard(tonal = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                KeyValueRow("Установлено", installed ?: "нет")
                KeyValueRow("В приложении", bundled ?: "нет вшитого APK")
            }
        }

        if (vm.shadowDeckStatus.isNotBlank()) {
            Text(
                text = vm.shadowDeckStatus,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurface.copy(alpha = 0.82f)
            )
        }

        if (bundled == null) {
            OfflineNotice(
                "В этой сборке нет вшитого ShadowDeck: поставьте APK вручную или обновите приложение."
            )
        }

        ProgressLine(visible = busy)

        AnimatedVisibility(
            visible = installNeeded && bundled != null,
            enter = fadeIn(tween(durationMillis = 140)) + expandVertically(tween(durationMillis = 180)),
            exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(tween(durationMillis = 160))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = actionEnabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.setMakeHomeAfterInstall(!vm.makeHomeAfterInstall)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = vm.makeHomeAfterInstall,
                    onCheckedChange = null,
                    enabled = actionEnabled
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = "Сделать главным после установки",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        val primaryInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                primaryAction()
            },
            enabled = primaryEnabled,
            shape = MaterialTheme.shapes.small,
            interactionSource = primaryInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = AppDimens.TapTarget)
                .pressScale(primaryInteraction)
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = if (installNeeded) Icons.Default.UploadFile else Icons.Default.Home,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(if (busy) "Выполняю…" else primaryLabel)
        }

        OutlinedButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onPickLauncherFile()
            },
            enabled = actionEnabled,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = AppDimens.TapTarget)
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Выбрать APK и сделать главным")
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.checkShadowDeckUpdate()
                },
                enabled = actionEnabled,
                shape = MaterialTheme.shapes.small
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Проверить обновление ShadowDeck", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.restoreStockLauncher()
                },
                enabled = actionEnabled,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Вернуть стандартный лаунчер", style = MaterialTheme.typography.labelMedium)
            }
        }

        TextButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                advanced = !advanced
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = if (advanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("Дополнительно: свой APK и заморозка", style = MaterialTheme.typography.labelMedium)
        }

        AnimatedVisibility(
            visible = advanced,
            enter = fadeIn(tween(durationMillis = 140)) + expandVertically(tween(durationMillis = 180)),
            exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(tween(durationMillis = 160))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = vm.launcherPackage,
                    onValueChange = vm::onLauncherPackageChange,
                    label = { Text("Package name (пусто — определится сам)") },
                    singleLine = true,
                    enabled = !busy,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            vm.onFreezeStockLauncherChange(!vm.freezeStockLauncher)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = vm.freezeStockLauncher,
                        onCheckedChange = null,
                        enabled = !busy
                    )
                    Spacer(Modifier.width(2.dp))
                    Text("Заморозить стоковый лаунчер", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    text = "Заморозка отключает штатный лаунчер ТВ, чтобы тот не перехватывал кнопку Домой. " +
                        "Возврат — кнопкой «Вернуть стандартный».",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppRow(vm: TvAdbViewModel, entry: AppEntry) {
    val busy = vm.busyPackage != null
    val scheme = MaterialTheme.colorScheme
    AppCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(scheme.primaryContainer.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = entry.packageName.take(1).uppercase(),
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onPrimaryContainer
                )
            }
            Column(Modifier.weight(1f)) {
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
                    color = scheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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
}

// -------------------------------------------------------------- терминал

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellTab(vm: TvAdbViewModel) {
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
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
            .padding(horizontal = AppDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 6.dp)
        ) {
            items(SHELL_PRESETS) { preset ->
                AssistChip(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.runShell(preset)
                    },
                    label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Terminal,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("Вывод", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                clipboard.setText(AnnotatedString(vm.terminalText()))
            }) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Копировать", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = vm::clearTerminal) {
                Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Очистить", style = MaterialTheme.typography.labelMedium)
            }
        }

        ProgressLine(visible = vm.shellBusy)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    RoundedCornerShape(16.dp)
                )
        ) {
            if (vm.terminalLines.isEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Терминал пуст",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Выберите готовую команду выше или введите свою — вывод появится здесь.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize()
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
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.runShellInput()
                },
                enabled = !vm.shellBusy,
                shape = MaterialTheme.shapes.small
            ) {
                Text("Выполнить")
            }
        }
    }
}

// -------------------------------------------------------------------- фишки

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ToolsTab(
    vm: TvAdbViewModel,
    themeId: String,
    onThemeSelected: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pushFile(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = AppDimens.ScreenPadding, end = AppDimens.ScreenPadding, top = 8.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(AppDimens.CardGap)
    ) {
        item { SectionHeader("Оформление") }
        item { ThemePickerCard(currentId = themeId, onSelect = onThemeSelected) }

        item { SectionHeader("Сеть") }
        item { ScanCard(vm) }

        item { SectionHeader("Устройство") }
        item { StatsCard(vm) }

        item { SectionHeader("Питание") }
        item { PowerCard(vm) }

        item { SectionHeader("Файлы") }
        item {
            SectionCard(title = "Файл на ТВ", icon = Icons.Default.UploadFile) {
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        filePicker.launch(arrayOf("*/*"))
                    },
                    enabled = !vm.pushBusy && vm.connected,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (vm.pushBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (vm.pushBusy) "Отправка файла…" else "Отправить в /sdcard/Download")
                }
                ProgressLine(visible = vm.pushBusy)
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

        item { SectionHeader("Обновление") }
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
    SectionCard(title = "Обновление приложения", icon = Icons.Default.Refresh) {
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { vm.checkForUpdates() },
                enabled = !vm.updateChecking && !vm.updateDownloading,
                shape = MaterialTheme.shapes.small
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
                    enabled = !vm.updateDownloading,
                    shape = MaterialTheme.shapes.small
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

private fun formatSize(bytes: Long): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes >= 1.0) "%.1f МБ".format(megabytes) else "${bytes / 1024} КБ"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScanCard(vm: TvAdbViewModel) {
    SectionCard(title = "Поиск ТВ в локальной сети", icon = Icons.Default.Search) {
        Button(
            onClick = vm::scanNetwork,
            enabled = !vm.scanBusy,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (vm.scanBusy) "Сканирование…" else "Найти ТВ (порт 5555)")
        }
        ProgressLine(visible = vm.scanBusy)
        if (vm.scanBusy) {
            Text(
                text = "Проверено ${vm.scanDone} из ${vm.scanTotal}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (vm.foundIps.isEmpty() && !vm.scanBusy) {
            Text(
                text = "Адреса, где открыт порт 5555, появятся здесь — нажмите на адрес, чтобы подставить его.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.foundIps.forEach { ip ->
                AssistChip(
                    onClick = { vm.useFoundIp(ip) },
                    label = { Text(ip, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }
    }
}

@Composable
private fun StatsCard(vm: TvAdbViewModel) {
    val stats = vm.stats
    SectionCard(
        title = "Мониторинг устройства",
        icon = Icons.Default.Info,
        trailing = {
            Button(
                onClick = vm::loadStats,
                enabled = !vm.statsBusy && vm.connected,
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (vm.statsBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Обновить", style = MaterialTheme.typography.labelMedium)
            }
        }
    ) {
        ProgressLine(visible = vm.statsBusy)
        if (stats == null) {
            Text(
                text = "Нажмите «Обновить», чтобы прочитать модель, температуру, ОЗУ и память.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = "${stats.manufacturer} ${stats.model}",
                style = MaterialTheme.typography.titleSmall
            )
            KeyValueRow("Android", stats.androidVersion)
            KeyValueRow("Экран", stats.resolution)
            KeyValueRow("Температура", stats.tempCelsius)
            KeyValueRow("ОЗУ", stats.ramInfo)
            KeyValueRow("Память /data", stats.storageInfo)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PowerCard(vm: TvAdbViewModel) {
    SectionCard(title = "Питание и перезагрузка", icon = Icons.Default.PowerSettingsNew) {
        ProgressLine(visible = vm.rebootBusy)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { vm.requestReboot("") },
                enabled = vm.connected && !vm.rebootBusy,
                shape = MaterialTheme.shapes.small
            ) {
                Text("Перезагрузка")
            }
            OutlinedButton(
                onClick = { vm.requestReboot("recovery") },
                enabled = vm.connected && !vm.rebootBusy,
                shape = MaterialTheme.shapes.small
            ) {
                Text("Recovery")
            }
            OutlinedButton(
                onClick = { vm.requestReboot("bootloader") },
                enabled = vm.connected && !vm.rebootBusy,
                shape = MaterialTheme.shapes.small
            ) {
                Text("Bootloader")
            }
        }
    }
}
