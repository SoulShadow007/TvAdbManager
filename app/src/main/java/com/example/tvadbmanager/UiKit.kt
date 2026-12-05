package com.example.tvadbmanager

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Тёмная палитра приложения: графитовые поверхности и один холодный акцент.
 *
 * Цвета живут здесь, а не в экранах: вкладки берут оттенки только из
 * `MaterialTheme.colorScheme`, поэтому новый экран не может «выпасть» из стиля.
 */
private val AppDarkColors = darkColorScheme(
    primary = Color(0xFF66D3FF),
    onPrimary = Color(0xFF00202D),
    primaryContainer = Color(0xFF123B4E),
    onPrimaryContainer = Color(0xFFB8E9FF),
    inversePrimary = Color(0xFF00658A),
    secondary = Color(0xFF94E8C2),
    onSecondary = Color(0xFF00382A),
    secondaryContainer = Color(0xFF123A2E),
    onSecondaryContainer = Color(0xFFB7F5DA),
    tertiary = Color(0xFFFFC978),
    onTertiary = Color(0xFF2E1A00),
    tertiaryContainer = Color(0xFF40290A),
    onTertiaryContainer = Color(0xFFFFDFAE),
    background = Color(0xFF090D12),
    onBackground = Color(0xFFE4EBF3),
    surface = Color(0xFF111821),
    onSurface = Color(0xFFE4EBF3),
    surfaceVariant = Color(0xFF1A222D),
    onSurfaceVariant = Color(0xFFA2AFBE),
    inverseSurface = Color(0xFFE1E9F1),
    inverseOnSurface = Color(0xFF0D1319),
    outline = Color(0xFF3B4756),
    outlineVariant = Color(0xFF232D39),
    error = Color(0xFFFF7B86),
    onError = Color(0xFF2F0004)
)

/** Верхний и нижний оттенок фонового градиента: разница barely visible, но экран «дышит». */
private val AppBackgroundTop = Color(0xFF080C11)
private val AppBackgroundBottom = Color(0xFF111A24)

/** Типографика: крупнее заголовки, плотнее подписи, без разнобоя по вкладкам. */
private val AppTypography = Typography(
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp)
)

/** Скругления: карточки 20 dp, кнопки 16 dp, чипы 12 dp — одна система, а не зоопарк. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun TvAdbTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppDarkColors,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}

/** Общие размеры: один шаг отступов на все экраны. */
internal object AppDimens {
    val ScreenPadding = 12.dp
    val CardPadding = 14.dp
    val CardGap = 10.dp
    val TapTarget = 56.dp
    val CardShape = RoundedCornerShape(20.dp)
}

/** Фон приложения: мягкий вертикальный градиент вместо плоской заливки. */
@Composable
internal fun AppBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(AppBackgroundTop, AppBackgroundBottom))),
        content = content
    )
}

/**
 * Базовый контейнер контента: тональная поверхность, тонкая рамка и скругление.
 *
 * [tonal] — для вложенных блоков: они чуть светлее карточки и не сливаются с фоном.
 */
@Composable
internal fun AppCard(
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val container = if (tonal) scheme.surfaceVariant.copy(alpha = 0.55f) else scheme.surface
    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.55f), AppDimens.CardShape),
        shape = AppDimens.CardShape,
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = if (tonal) 0.dp else 1.dp)
    ) {
        content()
    }
}

/** Карточка-секция: иконка, заголовок и содержимое с одинаковыми отступами. */
@Composable
internal fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    AppCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppDimens.CardPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(AppDimens.CardGap)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

/** Заголовок группы в списке: мелкий капс и тонкая линия до края. */
@Composable
internal fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
            letterSpacing = 1.sp
        )
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(scheme.outlineVariant.copy(alpha = 0.6f))
        )
    }
}

/**
 * Пилюля состояния: точка и короткий текст.
 *
 * [pulsing] — пока идёт подключение: точка плавно дышит, чтобы было видно,
 * что приложение работает, а не зависло.
 */
@Composable
internal fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false
) {
    val dotAlpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pillPulse")
        val pulse by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 650), RepeatMode.Reverse),
            label = "pillPulseAlpha"
        )
        pulse
    } else {
        1f
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .size(7.dp)
                .graphicsLayer { alpha = dotAlpha }
                .clip(RoundedCornerShape(50))
                .background(color)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
    }
}

/**
 * Отклик на нажатие: кнопка чуть уменьшается под пальцем.
 *
 * Нужен один и тот же [interactionSource], что передан самой кнопке, — иначе
 * анимация не узнает о касании.
 */
@Composable
internal fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "pressScale"
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Пустое состояние: иконка, заголовок и подсказка вместо одинокой строки текста. */
@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    AppCard(modifier = modifier, tonal = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.size(30.dp)
            )
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** Мягкое предупреждение «нет связи» в начале вкладки. */
@Composable
internal fun OfflineNotice(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.tertiary.copy(alpha = 0.10f))
            .border(1.dp, scheme.tertiary.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(scheme.tertiary)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurface.copy(alpha = 0.86f)
        )
    }
}

/** Индикатор долгой операции: появляется и исчезает, а не прыгает в верстке. */
@Composable
internal fun ProgressLine(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(durationMillis = 140)) + expandVertically(tween(durationMillis = 180)),
        exit = fadeOut(tween(durationMillis = 120)) + shrinkVertically(tween(durationMillis = 160))
    ) {
        LinearProgressIndicator(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
        )
    }
}

/** Пара «подпись — значение» для карточек состояния устройства. */
@Composable
internal fun KeyValueRow(label: String, value: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.width(104.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurface
        )
    }
}
