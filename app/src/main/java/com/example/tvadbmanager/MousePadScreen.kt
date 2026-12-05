package com.example.tvadbmanager

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// Коды клавиш Android (KeyEvent.KEYCODE_*): в MainActivity они приватные для файла,
// поэтому здесь свои — та же пара значений.
private const val MOUSE_KEY_BACK = 4
private const val MOUSE_KEY_HOME = 3

/** Удержание на площадке, после которого нажатие становится перетаскиванием. */
private const val PAD_LONG_PRESS_MS = 450L

/** «Без таймаута» для withTimeoutOrNull: ждём следующее касание сколько нужно. */
private const val PAD_WAIT_MS = 600_000L

/** Сколько точек следа держим, чтобы он оставался лёгким, а не превращался в хвост. */
private const val PAD_TRAIL_POINTS = 14

/**
 * Вкладка «Мышь»: тачпад, кнопки мыши и всё, что нужно, чтобы понять состояние курсора.
 *
 * Экран намеренно не показывает картинку с ТВ: указатель рисует сам телевизор,
 * приложение только возит его настоящими событиями мыши. Поэтому весь экран —
 * про ощущение под пальцем и про честный статус канала, а не про видео.
 *
 * [MousePadScreen] — единственная публичная точка входа; [MouseTab] в MainActivity
 * остаётся тонкой обёрткой.
 */
@Composable
fun MousePadScreen(vm: TvAdbViewModel, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current

    // Кнопка «Зажать» не может остаться зажатой на потерянной связи:
    // иначе следующий клик на ТВ прилипнет к невидимой кнопке мыши.
    var dragHeld by remember { mutableStateOf(false) }
    LaunchedEffect(vm.connected) {
        if (!vm.connected && dragHeld) {
            dragHeld = false
            vm.touchpadRelease()
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Площадка забирает примерно половину высоты вкладки: на телефоне это ~280–380 dp.
        // Карточка состояния сжалась до одной строки, и эта высота досталась тачпаду,
        // а остальное докручивается страницей — на маленьких экранах ничего не обрезается.
        val padHeight = (maxHeight * 0.5f).coerceIn(230.dp, 420.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MouseConnectionCard(vm)
            MousePad(
                vm = vm,
                dragHeld = dragHeld,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(padHeight)
            )
            MouseButtons(
                vm = vm,
                haptic = haptic,
                dragHeld = dragHeld,
                onDragHeldChange = { dragHeld = it }
            )
            SensitivityControl(vm)
            DiagnosticsCard(vm)
            HowItWorksCard()
        }
    }
}

// ------------------------------------------------------------ состояние канала

/** Цвет состояния мыши: только палитра темы, без кричащих оттенков. */
@Composable
private fun mouseAccent(state: MouseState): Color = when (state) {
    MouseState.LIVE -> MaterialTheme.colorScheme.primary
    MouseState.STARTING -> MaterialTheme.colorScheme.secondary
    MouseState.LOST -> MaterialTheme.colorScheme.error
    MouseState.ERROR -> MaterialTheme.colorScheme.tertiary
    MouseState.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * Строка состояния канала: устройство · режим · состояние.
 *
 * Раньше под карточкой была ещё подсказка «курсор на экране ТВ…», но она повторяла
 * текст внутри площадки и отнимала высоту у тачпада — теперь всё в одной строке.
 */
@Composable
private fun MouseConnectionCard(vm: TvAdbViewModel, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val accent = mouseAccent(vm.mouseState)
    val statusLine = buildString {
        append(vm.deviceName?.takeIf { it.isNotBlank() } ?: "ТВ не подключён")
        vm.mouseMode.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        append(" · ").append(vm.mouseState.title)
        vm.mouseStatus?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
    }
    val canRetry = vm.mouseState == MouseState.ERROR || vm.mouseState == MouseState.LOST

    AppCard(modifier = modifier, tonal = true) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            AnimatedContent(
                targetState = statusLine,
                transitionSpec = {
                    ContentTransform(
                        targetContentEnter = fadeIn(tween(durationMillis = 200)),
                        initialContentExit = fadeOut(tween(durationMillis = 120)),
                        sizeTransform = SizeTransform(clip = false)
                    )
                },
                label = "mouseStatusLine",
                modifier = Modifier.weight(1f)
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (vm.connecting || vm.mouseState == MouseState.STARTING) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp)
            }
            if (canRetry) {
                IconButton(onClick = vm::reconnectNow, enabled = !vm.connecting) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Переподключить",
                        tint = scheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------------- тачпад

/**
 * Площадка тачпада: палец ведёт курсор, тап — клик, удержание и ведение —
 * перетаскивание, два пальца — прокрутка.
 *
 * Обратная связь живёт прямо здесь: ореол и точка под пальцем, лёгкий след
 * движения, подсветка нажатия и кольцо на тапе. Это не украшение: по ним видно,
 * что касание долетело, даже когда телевизор отвечает с задержкой.
 */
@Composable
private fun MousePad(
    vm: TvAdbViewModel,
    dragHeld: Boolean,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val enabled = vm.connected

    var finger by remember { mutableStateOf<Offset?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var scrolling by remember { mutableStateOf(false) }
    val trail = remember { mutableStateListOf<Offset>() }

    // Кольцо на тапе — единственный отклик, который виден, когда палец уже поднят.
    var flashAt by remember { mutableStateOf<Offset?>(null) }
    var flashTick by remember { mutableStateOf(0) }
    val flash = remember { Animatable(1f) }

    // Кнопка «Зажать» уже держит кнопку мыши: удержание на площадке не должно
    // нажимать её второй раз — иначе отпускание оставит её зажатой.
    val dragHeldNow by rememberUpdatedState(dragHeld)

    val active = finger != null || dragging || dragHeld
    val glow by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "padGlow"
    )
    val hintAlpha by animateFloatAsState(
        targetValue = if (finger == null) 1f else 0.16f,
        animationSpec = tween(durationMillis = 200),
        label = "padHint"
    )

    LaunchedEffect(flashTick) {
        if (flashTick == 0) return@LaunchedEffect
        flash.snapTo(0f)
        flash.animateTo(1f, animationSpec = tween(durationMillis = 420))
        flashAt = null
    }

    // След гаснет не мгновенно: даём ему полсекунды после отрыва пальца.
    LaunchedEffect(finger) {
        if (finger == null && trail.isNotEmpty()) {
            delay(320)
            trail.clear()
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        scheme.surface,
                        scheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                )
            )
            .border(
                width = if (active) 2.dp else 1.dp,
                color = if (active) {
                    scheme.primary.copy(alpha = 0.55f)
                } else {
                    scheme.outlineVariant.copy(alpha = 0.55f)
                },
                shape = RoundedCornerShape(24.dp)
            )
            .semantics {
                contentDescription = "Тачпад. Ведите палец, чтобы двигать курсор на телевизоре."
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val slopPx = 8.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()

                    trail.clear()
                    finger = down.position
                    dragging = false
                    scrolling = false

                    var movedPx = 0f
                    // Удержание уже обработано: либо зажали кнопку, либо её уже
                    // держит кнопка «Зажать» — второй раз не нажимаем
                    var longPressHandled = false
                    var last = down.position

                    while (true) {
                        // Пока палец лежит без движения — ждём: удержание включает
                        // перетаскивание, поэтому замирание отличается от тапа по времени
                        val waitLongPress = !longPressHandled && !scrolling && movedPx <= slopPx
                        val event = withTimeoutOrNull(
                            if (waitLongPress) PAD_LONG_PRESS_MS else PAD_WAIT_MS
                        ) {
                            awaitPointerEvent()
                        }
                        if (event == null) {
                            if (!longPressHandled) {
                                longPressHandled = true
                                if (!dragHeldNow) {
                                    dragging = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    vm.touchpadPress()
                                }
                            }
                            continue
                        }

                        val alive = event.changes.filter { it.pressed }
                        if (alive.isEmpty()) break

                        // Средняя точка пальцев: одинаково работает и для одного, и для двух
                        val current = alive.fold(Offset.Zero) { acc, change -> acc + change.position } /
                            alive.size.toFloat()
                        val delta = current - last
                        last = current
                        movedPx += delta.getDistance()
                        alive.forEach { it.consume() }
                        finger = current

                        if (alive.size >= 2) {
                            if (!scrolling) {
                                scrolling = true
                                trail.clear()
                                if (dragging) {
                                    // Ушли в прокрутку вторым пальцем — кнопку отпускаем
                                    dragging = false
                                    vm.touchpadRelease()
                                }
                            }
                            vm.touchpadScroll(delta.y / size.height)
                        } else if (!scrolling) {
                            vm.touchpadMove(delta.x / size.width, delta.y / size.height)
                            trail.add(current)
                            if (trail.size > PAD_TRAIL_POINTS) trail.removeAt(0)
                        }
                    }

                    finger = null
                    when {
                        scrolling -> scrolling = false
                        dragging -> {
                            dragging = false
                            vm.touchpadRelease()
                        }
                        // Тап засчитываем только если палец не держали
                        !longPressHandled && movedPx <= slopPx -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            flashAt = down.position
                            flashTick++
                            vm.touchpadClick()
                        }
                        else -> vm.touchpadSettle()
                    }
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val corner = CornerRadius(24.dp.toPx())
            val center = finger ?: Offset(size.width / 2f, size.height / 2f)

            if (glow > 0.01f) {
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            scheme.primary.copy(alpha = 0.12f * glow),
                            Color.Transparent
                        ),
                        center = center,
                        radius = size.minDimension * 0.85f
                    ),
                    cornerRadius = corner,
                    size = size
                )
            }

            // Лёгкий след: чем старше точка, тем она меньше и прозрачнее
            for (i in trail.indices) {
                val point = trail[i]
                val age = (i + 1f) / trail.size
                drawCircle(
                    color = scheme.primary.copy(alpha = 0.05f + 0.12f * age),
                    radius = 2.dp.toPx() + 6.dp.toPx() * age,
                    center = point
                )
            }

            finger?.let { point ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            scheme.primary.copy(alpha = 0.30f),
                            Color.Transparent
                        ),
                        center = point,
                        radius = 46.dp.toPx()
                    ),
                    radius = 46.dp.toPx(),
                    center = point
                )
                drawCircle(
                    color = scheme.primary.copy(alpha = 0.20f),
                    radius = 15.dp.toPx(),
                    center = point
                )
                drawCircle(
                    color = scheme.primary,
                    radius = 6.dp.toPx(),
                    center = point
                )
            }

            flashAt?.let { point ->
                val progress = flash.value
                drawCircle(
                    color = scheme.primary.copy(alpha = (1f - progress) * 0.5f),
                    radius = 14.dp.toPx() + 62.dp.toPx() * progress,
                    center = point,
                    style = Stroke(width = 2.dp.toPx())
                )
            }

            // Кнопка мыши зажата — обводим площадку целиком, чтобы это было видно
            if (dragging || dragHeld) {
                drawRoundRect(
                    color = scheme.primary.copy(alpha = 0.5f),
                    size = size,
                    cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx())
                )
            }
        }

        // Подсказка жестов: пока палец не на площадке — читаемая, при касании — почти гаснет
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp)
                .graphicsLayer { alpha = hintAlpha },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Mouse,
                contentDescription = null,
                tint = scheme.primary.copy(alpha = if (enabled) 0.5f else 0.28f),
                modifier = Modifier.size(34.dp)
            )
            Text(
                text = when {
                    !enabled -> "Подключитесь к ТВ, чтобы управлять курсором"
                    scrolling -> "Прокрутка двумя пальцами"
                    else -> "Ведите палец — курсор поедет по экрану ТВ"
                },
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Text(
                text = "тап — клик · задержать и вести — перетаскивание · два пальца — прокрутка",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                textAlign = TextAlign.Center
            )
        }

        // Служебная плашка сверху: видно даже когда палец закрывает центр площадки
        if (dragging || dragHeld) {
            PadBadge(
                text = "кнопка мыши зажата",
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        } else if (scrolling) {
            PadBadge(
                text = "прокрутка",
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        }

        if (!enabled) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scheme.surface.copy(alpha = 0.35f))
            )
        }
    }
}

@Composable
private fun PadBadge(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = scheme.primary,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(scheme.primary.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

// -------------------------------------------------------------------- кнопки

private enum class PadButtonTone { Primary, Tonal }

/**
 * Кнопки мыши под площадкой: ЛКМ, ПКМ и «Зажать/Отпустить» для перетаскивания.
 * Высота 58 dp — палец попадает без прицеливания.
 */
@Composable
private fun MouseButtons(
    vm: TvAdbViewModel,
    haptic: HapticFeedback,
    dragHeld: Boolean,
    onDragHeldChange: (Boolean) -> Unit
) {
    val enabled = vm.connected
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrimaryPadButton(
                label = "ЛКМ",
                hint = "клик",
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.touchpadClick()
                }
            )
            PrimaryPadButton(
                label = "ПКМ",
                hint = "меню",
                tone = PadButtonTone.Tonal,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.touchpadRightClick()
                }
            )
            PrimaryPadButton(
                label = if (dragHeld) "Отпустить" else "Зажать",
                hint = if (dragHeld) "кнопка зажата" else "перенос",
                tone = if (dragHeld) PadButtonTone.Primary else PadButtonTone.Tonal,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (dragHeld) {
                        vm.touchpadRelease()
                        onDragHeldChange(false)
                    } else {
                        vm.touchpadPress()
                        onDragHeldChange(true)
                    }
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SecondaryPadButton(
                label = "Вверх",
                icon = Icons.Default.KeyboardArrowUp,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                vm.scrollContent(false)
            }
            SecondaryPadButton(
                label = "Вниз",
                icon = Icons.Default.KeyboardArrowDown,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                vm.scrollContent(true)
            }
            SecondaryPadButton(
                label = "Назад",
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                vm.sendKey(MOUSE_KEY_BACK)
            }
            SecondaryPadButton(
                label = "Домой",
                icon = Icons.Default.Home,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                vm.sendKey(MOUSE_KEY_HOME)
            }
        }
    }
}

@Composable
private fun PrimaryPadButton(
    label: String,
    hint: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: PadButtonTone = PadButtonTone.Primary
) {
    val shape = RoundedCornerShape(16.dp)
    val padding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    val interaction = remember { MutableInteractionSource() }
    val content: @Composable () -> Unit = {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = LocalContentColor.current.copy(alpha = 0.72f),
                maxLines = 1
            )
        }
    }
    when (tone) {
        PadButtonTone.Primary -> Button(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            contentPadding = padding,
            interactionSource = interaction,
            modifier = modifier
                .height(58.dp)
                .pressScale(interaction)
        ) { content() }

        PadButtonTone.Tonal -> FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            contentPadding = padding,
            interactionSource = interaction,
            modifier = modifier
                .height(58.dp)
                .pressScale(interaction)
        ) { content() }
    }
}

@Composable
private fun SecondaryPadButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
        interactionSource = interaction,
        modifier = modifier
            .height(54.dp)
            .pressScale(interaction)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

// ------------------------------------------------------------------ скорость

/**
 * Границы слайдера спрашиваем у физики, а не держим числа в UI.
 *
 * ViewModel сам коэрцит значение в [TvAdbViewModel.updateSensitivity], поэтому
 * крайние значения дают настоящий диапазон. После опроса чувствительность
 * возвращается как была — у пользователя ничего не меняется.
 */
private fun TvAdbViewModel.readSensitivityRange(): ClosedFloatingPointRange<Float> {
    val saved = sensitivity
    updateSensitivity(Float.MAX_VALUE)
    val top = sensitivity
    updateSensitivity(-Float.MAX_VALUE)
    val bottom = sensitivity
    updateSensitivity(saved)
    return if (top > bottom) bottom..top else saved..saved
}

/**
 * Скорость курсора: одно значение, которое реально меняет ощущение тачпада.
 * Слева «точнее» (медленнее, но легче попасть), справа «быстрее».
 * Значение уезжает в ViewModel и сохраняется в настройках.
 */
@Composable
private fun SensitivityControl(vm: TvAdbViewModel) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    // Диапазон живёт в ViewModel: поменяет физика границы — слайдер поедет за ней.
    // Границы спрашиваем в эффекте, а не в композиции: опрос трогает состояние
    // ViewModel, и писать в него во время композиции нельзя.
    var range by remember(vm) { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    LaunchedEffect(vm) {
        if (range == null) range = vm.readSensitivityRange()
    }
    // Пустой диапазон рисовать нельзя: Material3 делит на его ширину.
    val bounds = range?.takeIf { it.start < it.endInclusive }

    AppCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Скорость",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant
                )
                if (bounds == null) {
                    // Первый кадр: слайдер появится сразу, как только ViewModel
                    // сообщит свои границы. Место держим, чтобы строка не прыгала.
                    Spacer(Modifier.weight(1f))
                } else {
                    Slider(
                        value = vm.sensitivity.coerceIn(bounds),
                        onValueChange = vm::updateSensitivity,
                        onValueChangeFinished = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        valueRange = bounds,
                        modifier = Modifier.weight(1f)
                    )
                }
                // Значение меняется на каждый тик пальца: анимация текста здесь
                // только рябила бы, поэтому цифра живая, без переходов.
                Text(
                    text = String.format("%.1f×", vm.sensitivity),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.primary
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
            ) {
                Text(
                    text = "точнее",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "быстрее",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

// ----------------------------------------------------------------- диагностика

/**
 * «Диагностика»: отчёт инжектора строками, кнопка переподключения и возможность
 * сразу отправить отчёт в чат поддержки.
 */
@Composable
private fun DiagnosticsCard(vm: TvAdbViewModel) {
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    val lines = remember(vm.mouseDiagnostics) {
        vm.mouseDiagnostics.lineSequence().filter { it.isNotBlank() }.toList()
    }

    ExpandableCard(
        title = "Диагностика",
        caption = if (lines.isEmpty()) "данных пока нет" else "${lines.size} строк: режим, канал, экран ТВ",
        expanded = expanded,
        onToggle = { expanded = !expanded }
    ) {
        // Подсказку «ведите палец…» здесь не повторяем: она живёт на площадке,
        // а тут нужен только факт состояния и причина, если что-то не поднялось.
        Text(
            text = buildString {
                append("Состояние: ").append(vm.mouseState.title)
                vm.mouseStatus?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            },
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )

        if (lines.isEmpty()) {
            Text(
                text = "Подключитесь к ТВ — здесь появится отчёт о том, как поднялась мышь.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 168.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                    .verticalScroll(rememberScrollState())
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    lines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = vm::reconnectNow,
                enabled = !vm.connecting,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (vm.connecting) "Переподключаюсь…" else "Переподключить")
            }
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(vm.mouseDiagnostics))
                    copied = true
                }
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (copied) "Скопировано" else "Копировать")
            }
        }

        Text(
            text = "Если мышь молчит: проверьте, что ТВ включён и в той же сети, и нажмите «Переподключить».",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant.copy(alpha = 0.65f)
        )
    }
}

// --------------------------------------------------------------------- справка

/** «Как это работает»: жесты человеческим языком и честно о том, кто рисует курсор. */
@Composable
private fun HowItWorksCard() {
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }

    ExpandableCard(
        title = "Как это работает",
        caption = "жесты и честно про курсор на ТВ",
        expanded = expanded,
        onToggle = { expanded = !expanded }
    ) {
        GestureRow(
            icon = Icons.Default.Mouse,
            title = "Вести пальцем",
            text = "Указатель едет по экрану телевизора. Чувствительность — слайдером «Скорость»."
        )
        GestureRow(
            icon = Icons.Default.TouchApp,
            title = "Тап",
            text = "Левый клик в точке, где стоит курсор. Сработает и короткое касание кнопки «ЛКМ»."
        )
        GestureRow(
            icon = Icons.Default.Gesture,
            title = "Задержать и вести",
            text = "Перетаскивание: кнопка мыши зажата, пока палец не оторвётся. То же даёт «Зажать» + «Отпустить»."
        )
        GestureRow(
            icon = Icons.Default.KeyboardArrowUp,
            title = "Два пальца",
            text = "Прокрутка списков прямо во время жеста — как колесо мыши на ноутбуке."
        )

        Text(
            text = "Курсор рисует сам телевизор: приложение не снимает экран, а отправляет ТВ " +
                "настоящие события мыши. Поэтому на телефоне стрелки нет, а на слабом Wi-Fi " +
                "курсор может чуть запаздывать.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        Text(
            text = "Если ТВ не принимает виртуальную мышь, приложение переходит на резервный " +
                "способ — он медленнее, движение идёт отдельными командами. Обычную USB-мышь " +
                "по-прежнему можно воткнуть прямо в ТВ: приложение ей не мешает.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GestureRow(icon: ImageVector, title: String, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant
            )
        }
    }
}

// ------------------------------------------------------------ раскрывающаяся карточка

/**
 * Карточка с заголовком, которая раскрывается по тапу.
 *
 * Название и подпись всегда на месте — состояние видно, даже когда карточка
 * свернута. Chevron поворачивается, содержимое раскрывается по высоте: карточка
 * не прыгает, а плавно отдаёт место соседям.
 */
@Composable
private fun ExpandableCard(
    title: String,
    caption: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "chevron"
    )

    AppCard(modifier = Modifier.animateContentSize()) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggle()
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Свернуть" else "Развернуть",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = chevron }
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(durationMillis = 160)) + expandVertically(tween(durationMillis = 200)),
                exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(tween(durationMillis = 180))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}
