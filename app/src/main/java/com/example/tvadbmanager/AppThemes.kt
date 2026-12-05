package com.example.tvadbmanager

import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.Window
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * Одна сменная тема: id для хранения в настройках, название для человека и схема Material 3.
 *
 * Превью собирается из самой схемы, чтобы свотч в переключателе не мог разойтись с темой.
 */
internal data class AppTheme(
    val id: String,
    val title: String,
    val scheme: ColorScheme
) {
    /** Четыре кружка для превью: фон, акцент, второй и третий цвет. */
    val preview: List<Color> get() = listOf(scheme.background, scheme.primary, scheme.secondary, scheme.tertiary)
}

/**
 * Исходная палитра темы: только те роли, что реально различаются по смыслу.
 *
 * Остальные роли Material 3 (surfaceContainer*, errorContainer, inverse*) выводятся из них
 * смешиванием, чтобы не держать три десятка ручных констант на каждую тему.
 */
private data class ThemePalette(
    val dark: Boolean,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
    val onError: Color
) {
    fun toScheme(): ColorScheme {
        val blend: (Float) -> Color = { fraction -> lerp(surface, surfaceVariant, fraction) }
        val base = if (dark) {
            darkColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = tertiary,
                onTertiary = onTertiary,
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = onTertiaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                error = error,
                onError = onError,
                outline = outline,
                outlineVariant = outlineVariant
            )
        } else {
            lightColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = tertiary,
                onTertiary = onTertiary,
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = onTertiaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                error = error,
                onError = onError,
                outline = outline,
                outlineVariant = outlineVariant
            )
        }
        return base.copy(
            inverseSurface = onSurface,
            inverseOnSurface = surface,
            inversePrimary = if (dark) lerp(primary, background, 0.45f) else lerp(primary, onPrimary, 0.25f),
            surfaceDim = if (dark) lerp(surface, background, 0.45f) else lerp(surface, background, 0.5f),
            surfaceBright = if (dark) lerp(surface, onSurface, 0.12f) else surface,
            surfaceContainerLowest = lerp(surface, background, if (dark) 0.55f else 0.35f),
            surfaceContainerLow = lerp(surface, background, if (dark) 0.30f else 0.18f),
            surfaceContainer = blend(if (dark) 0.55f else 0.45f),
            surfaceContainerHigh = blend(if (dark) 0.80f else 0.72f),
            surfaceContainerHighest = surfaceVariant,
            errorContainer = lerp(background, error, if (dark) 0.26f else 0.14f),
            onErrorContainer = if (dark) lerp(error, onBackground, 0.5f) else error
        )
    }
}

// ------------------------------------------------------------------ палитры тем

/** «Графит» — исходный вид приложения: графитовые поверхности и холодный голубой акцент. */
private val GraphitePalette = ThemePalette(
    dark = true,
    primary = Color(0xFF66D3FF),
    onPrimary = Color(0xFF00202D),
    primaryContainer = Color(0xFF123B4E),
    onPrimaryContainer = Color(0xFFB8E9FF),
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
    outline = Color(0xFF3B4756),
    outlineVariant = Color(0xFF232D39),
    error = Color(0xFFFF7B86),
    onError = Color(0xFF2F0004)
)

/** «Полночь» — индиго-синие поверхности и сиреневый акцент: тише и глубже графита. */
private val MidnightPalette = ThemePalette(
    dark = true,
    primary = Color(0xFFA9A4FF),
    onPrimary = Color(0xFF151046),
    primaryContainer = Color(0xFF2A2568),
    onPrimaryContainer = Color(0xFFE1DEFF),
    secondary = Color(0xFF8FC8FF),
    onSecondary = Color(0xFF002B4D),
    secondaryContainer = Color(0xFF123A5E),
    onSecondaryContainer = Color(0xFFCFE6FF),
    tertiary = Color(0xFFFFBBDD),
    onTertiary = Color(0xFF3B0726),
    tertiaryContainer = Color(0xFF54173A),
    onTertiaryContainer = Color(0xFFFFD8EC),
    background = Color(0xFF090A1A),
    onBackground = Color(0xFFE4E5F7),
    surface = Color(0xFF111330),
    onSurface = Color(0xFFE4E5F7),
    surfaceVariant = Color(0xFF1B1E42),
    onSurfaceVariant = Color(0xFFA9ADCE),
    outline = Color(0xFF454A78),
    outlineVariant = Color(0xFF262A50),
    error = Color(0xFFFF8199),
    onError = Color(0xFF38000F)
)

/** «Изумруд» — глубокий зелёный с мятным акцентом: свежо, но без кислотности. */
private val EmeraldPalette = ThemePalette(
    dark = true,
    primary = Color(0xFF63E6B4),
    onPrimary = Color(0xFF003825),
    primaryContainer = Color(0xFF0D4230),
    onPrimaryContainer = Color(0xFFB6F7DB),
    secondary = Color(0xFF8FD9E8),
    onSecondary = Color(0xFF00363F),
    secondaryContainer = Color(0xFF0F4855),
    onSecondaryContainer = Color(0xFFC7EFF7),
    tertiary = Color(0xFFEBD79A),
    onTertiary = Color(0xFF3A2F00),
    tertiaryContainer = Color(0xFF524415),
    onTertiaryContainer = Color(0xFFFFE9AE),
    background = Color(0xFF06120E),
    onBackground = Color(0xFFDFEDE6),
    surface = Color(0xFF0D1D17),
    onSurface = Color(0xFFDFEDE6),
    surfaceVariant = Color(0xFF152B22),
    onSurfaceVariant = Color(0xFF9DB9AC),
    outline = Color(0xFF3D5A4C),
    outlineVariant = Color(0xFF22382D),
    error = Color(0xFFFF8A8A),
    onError = Color(0xFF3A0000)
)

/** «Пламя» — тёплый тёмный фон с янтарным акцентом: вечерний вариант для кино. */
private val FlamePalette = ThemePalette(
    dark = true,
    primary = Color(0xFFFFB05C),
    onPrimary = Color(0xFF3C1C00),
    primaryContainer = Color(0xFF4D2A08),
    onPrimaryContainer = Color(0xFFFFDFB9),
    secondary = Color(0xFFFF9275),
    onSecondary = Color(0xFF441105),
    secondaryContainer = Color(0xFF5C2415),
    onSecondaryContainer = Color(0xFFFFD9CE),
    tertiary = Color(0xFFF6D97C),
    onTertiary = Color(0xFF3B2F00),
    tertiaryContainer = Color(0xFF544614),
    onTertiaryContainer = Color(0xFFFFE9A8),
    background = Color(0xFF100B09),
    onBackground = Color(0xFFF2E4DC),
    surface = Color(0xFF1B1310),
    onSurface = Color(0xFFF2E4DC),
    surfaceVariant = Color(0xFF2A1E18),
    onSurfaceVariant = Color(0xFFC0A99C),
    outline = Color(0xFF5A4438),
    outlineVariant = Color(0xFF38271F),
    error = Color(0xFFFF8071),
    onError = Color(0xFF3E0400)
)

/** «Светлая» — дневная схема: почти белые поверхности и глубокий синий акцент. */
private val LightPalette = ThemePalette(
    dark = false,
    primary = Color(0xFF00658C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCBE8F7),
    onPrimaryContainer = Color(0xFF001F2C),
    secondary = Color(0xFF3D6B57),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD3EFE2),
    onSecondaryContainer = Color(0xFF002016),
    tertiary = Color(0xFF7A5B00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE3A1),
    onTertiaryContainer = Color(0xFF251A00),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF121A21),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF121A21),
    surfaceVariant = Color(0xFFE6EDF4),
    onSurfaceVariant = Color(0xFF4B5A68),
    outline = Color(0xFF7C8B99),
    outlineVariant = Color(0xFFD2DBE4),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF)
)

/** Каталог тем: порядок здесь = порядок свотчей в переключателе. */
internal object AppThemes {
    val All: List<AppTheme> = listOf(
        AppTheme("graphite", "Графит", GraphitePalette.toScheme()),
        AppTheme("midnight", "Полночь", MidnightPalette.toScheme()),
        AppTheme("emerald", "Изумруд", EmeraldPalette.toScheme()),
        AppTheme("flame", "Пламя", FlamePalette.toScheme()),
        AppTheme("light", "Светлая", LightPalette.toScheme())
    )

    val Default: AppTheme = All.first()

    fun byId(id: String?): AppTheme = All.firstOrNull { it.id == id } ?: Default
}

/**
 * Выбор темы в SharedPreferences.
 *
 * Читается синхронно при старте (до первого кадра), поэтому приложение открывается
 * сразу в сохранённой теме, без мигания дефолтной.
 */
internal object AppThemeStore {
    private const val PREFS = "tvmouse_ui"
    private const val KEY_THEME = "theme_id"

    fun load(context: Context): String =
        AppThemes.byId(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, null)).id

    fun save(context: Context, themeId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, AppThemes.byId(themeId).id)
            .apply()
    }
}

/**
 * Красит системные панели под текущую тему: фон окна, статус-бар, навигационную панель
 * и иконки в них (тёмные на светлой теме, светлые на тёмной).
 *
 * Вызывается из Activity до первой отрисовки и из [TvAdbTheme] при каждой смене темы.
 */
internal fun applyWindowChrome(window: Window, view: View, scheme: ColorScheme) {
    val color = scheme.background.toArgb()
    window.statusBarColor = color
    window.navigationBarColor = color
    window.setBackgroundDrawable(ColorDrawable(color))
    val controller = WindowCompat.getInsetsController(window, view)
    val lightIcons = scheme.background.luminance() > 0.5f
    controller.isAppearanceLightStatusBars = lightIcons
    controller.isAppearanceLightNavigationBars = lightIcons
}

/**
 * Тема приложения: палитра по id, общие типографика и скругления.
 *
 * Смена [themeId] перекрашивает весь интерфейс и системные панели без перезапуска.
 */
@Composable
fun TvAdbTheme(themeId: String = AppThemes.Default.id, content: @Composable () -> Unit) {
    val theme = AppThemes.byId(themeId)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity ?: return@SideEffect
            applyWindowChrome(activity.window, view, theme.scheme)
        }
    }
    MaterialTheme(
        colorScheme = theme.scheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}

// ---------------------------------------------------------------- переключатель

/** Карточка «Оформление» для вкладки «Фишки»: свотчи тем, выбор применяется сразу. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemePickerCard(
    currentId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    SectionCard(
        title = "Оформление",
        modifier = modifier,
        icon = Icons.Default.Palette
    ) {
        Text(
            text = "Тема применяется сразу ко всему приложению и запоминается.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppThemes.All.forEach { theme ->
                ThemeSwatch(
                    theme = theme,
                    selected = theme.id == currentId,
                    onClick = { onSelect(theme.id) }
                )
            }
        }
    }
}

/** Свотч одной темы: четыре цвета будущей палитры, название и галочка при выборе. */
@Composable
private fun ThemeSwatch(
    theme: AppTheme,
    selected: Boolean,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val borderColor by animateColorAsState(
        targetValue = if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.7f),
        animationSpec = tween(durationMillis = 180),
        label = "themeSwatchBorder"
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            scheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            scheme.surfaceVariant.copy(alpha = 0.45f)
        },
        animationSpec = tween(durationMillis = 180),
        label = "themeSwatchContainer"
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.03f else 1f,
        animationSpec = tween(durationMillis = 160),
        label = "themeSwatchScale"
    )

    Column(
        modifier = Modifier
            .width(96.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor)
            .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            theme.preview.forEach { color ->
                Box(
                    Modifier
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(1.dp, scheme.outline.copy(alpha = 0.35f), CircleShape)
                )
            }
        }
        Row(
            modifier = Modifier.width(78.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = theme.title,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
