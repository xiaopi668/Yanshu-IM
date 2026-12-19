package im.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily

// ---------- Material You（Material Design 3） ----------
//
// M3 的配色不是手挑的，而是「一个种子色 → 一族同色相不同明度的颜色 → 按角色取 tone」。
// 因此整套方案只需要一个输入：种子色。换种子色，全站自动重新协调。
//
// 种子从哪来：
//   - Android 12+：默认取系统壁纸（动态取色）；
//   - 其它平台（Web/桌面）：没有壁纸这个概念，用户可以自己选一个 —— 这就是 M3 在 Web 上的做法；
//   - 用户显式选过颜色时，优先用他选的那个（动态取色可以被用户覆盖）。

/** 默认种子：品牌蓝（新 logo 主色） */
const val DEFAULT_SEED_HEX = "2563EB"

/**
 * 预设主题色（用户可选）。
 *
 * 七套预设取自 lnkiai/m3e-canvas 的 PALETTES（紫 / 蓝 / 绿 / 珊瑚 / 琥珀 / 青 / 灰）——
 * 与仓库的设计面板一致；具体色调仍由 TonalPalette 从种子推导，明暗两套自动生成。
 */
val ACCENT_PRESETS = M3E.PALETTE_PRESETS

private const val ERROR_SEED_HEX = "B3261E"

/** 解析 "RRGGBB" / "#RRGGBB"；非法值回落到默认种子 */
fun parseSeedHex(hex: String): Color {
    val h = hex.trim().removePrefix("#")
    if (h.length != 6) return Color(0xFF2563EB)
    val v = h.toLongOrNull(16) ?: return Color(0xFF2563EB)
    return Color(0xFF000000 or v)
}

/**
 * 由种子色推导完整方案。结果按 (种子, 明暗) 缓存 ——
 * 色调板生成含色域裁剪，不适合每次重组都算一遍。
 */
private val schemeCache = mutableMapOf<String, ColorScheme>()

fun materialYouScheme(seedHex: String, dark: Boolean): ColorScheme {
    val key = seedHex.trim().removePrefix("#").lowercase() + if (dark) ":dark" else ":light"
    return schemeCache.getOrPut(key) { buildScheme(parseSeedHex(seedHex), dark) }
}

private fun buildScheme(seed: Color, dark: Boolean): ColorScheme {
    val primary = TonalPalette.primary(seed)
    val secondary = TonalPalette.secondary(seed)
    val tertiary = TonalPalette.tertiary(seed)
    val neutral = TonalPalette.neutral(seed)
    val neutralVariant = TonalPalette.neutralVariant(seed)
    val error = TonalPalette.primary(parseSeedHex(ERROR_SEED_HEX))

    return if (dark) darkColorScheme(
        primary = primary.tone(80),
        onPrimary = primary.tone(20),
        primaryContainer = primary.tone(30),
        onPrimaryContainer = primary.tone(90),
        inversePrimary = primary.tone(40),
        secondary = secondary.tone(80),
        onSecondary = secondary.tone(20),
        secondaryContainer = secondary.tone(30),
        onSecondaryContainer = secondary.tone(90),
        tertiary = tertiary.tone(80),
        onTertiary = tertiary.tone(20),
        tertiaryContainer = tertiary.tone(30),
        onTertiaryContainer = tertiary.tone(90),
        error = error.tone(80),
        onError = error.tone(20),
        errorContainer = error.tone(30),
        onErrorContainer = error.tone(90),
        background = neutral.tone(6),
        onBackground = neutral.tone(90),
        surface = neutral.tone(6),
        onSurface = neutral.tone(90),
        surfaceVariant = neutralVariant.tone(30),
        onSurfaceVariant = neutralVariant.tone(80),
        surfaceTint = primary.tone(80),
        inverseSurface = neutral.tone(90),
        inverseOnSurface = neutral.tone(20),
        outline = neutralVariant.tone(60),
        outlineVariant = neutralVariant.tone(30),
        scrim = neutral.tone(0),
        surfaceBright = neutral.tone(24),
        surfaceDim = neutral.tone(6),
        surfaceContainerLowest = neutral.tone(4),
        surfaceContainerLow = neutral.tone(10),
        surfaceContainer = neutral.tone(12),
        surfaceContainerHigh = neutral.tone(17),
        surfaceContainerHighest = neutral.tone(22),
    ) else lightColorScheme(
        primary = primary.tone(40),
        onPrimary = primary.tone(100),
        primaryContainer = primary.tone(90),
        onPrimaryContainer = primary.tone(10),
        inversePrimary = primary.tone(80),
        secondary = secondary.tone(40),
        onSecondary = secondary.tone(100),
        secondaryContainer = secondary.tone(90),
        onSecondaryContainer = secondary.tone(10),
        tertiary = tertiary.tone(40),
        onTertiary = tertiary.tone(100),
        tertiaryContainer = tertiary.tone(90),
        onTertiaryContainer = tertiary.tone(10),
        error = error.tone(40),
        onError = error.tone(100),
        errorContainer = error.tone(90),
        onErrorContainer = error.tone(10),
        background = neutral.tone(98),
        onBackground = neutral.tone(10),
        surface = neutral.tone(98),
        onSurface = neutral.tone(10),
        surfaceVariant = neutralVariant.tone(90),
        onSurfaceVariant = neutralVariant.tone(30),
        surfaceTint = primary.tone(40),
        inverseSurface = neutral.tone(20),
        inverseOnSurface = neutral.tone(95),
        outline = neutralVariant.tone(50),
        outlineVariant = neutralVariant.tone(80),
        scrim = neutral.tone(0),
        surfaceBright = neutral.tone(98),
        surfaceDim = neutral.tone(87),
        surfaceContainerLowest = neutral.tone(100),
        surfaceContainerLow = neutral.tone(96),
        surfaceContainer = neutral.tone(94),
        surfaceContainerHigh = neutral.tone(92),
        surfaceContainerHighest = neutral.tone(90),
    )
}

/**
 * 头像用的调和色板：从同一种子派生 9 个深浅不一的容器色。
 *
 * 之前只在 5 个角色里按名字取，哈希碰撞很常见 —— 一屏里好几个头像同一个颜色，
 * 反而不利于区分。这里用「主/次/三级色 × 三档明度」，既保证彼此可区分，
 * 又都落在同一条色相家族里（M3 的调和思路）。
 */
private fun avatarPalette(seedHex: String, dark: Boolean): List<Pair<Color, Color>> {
    val seed = parseSeedHex(seedHex)
    val palettes = listOf(
        TonalPalette.primary(seed),
        TonalPalette.secondary(seed),
        TonalPalette.tertiary(seed),
    )
    return if (dark) {
        palettes.flatMap { p ->
            listOf(p.tone(30) to p.tone(90), p.tone(45) to p.tone(100), p.tone(60) to p.tone(10))
        }
    } else {
        palettes.flatMap { p ->
            listOf(p.tone(90) to p.tone(10), p.tone(80) to p.tone(20), p.tone(70) to p.tone(10))
        }
    }
}

/** 当前主题下的头像色板，由 YanshuTheme 提供 */
val LocalAvatarPalette = androidx.compose.runtime.compositionLocalOf<List<Pair<Color, Color>>> { emptyList() }

/**
 * 把当前平台字体套到整套 M3 字阶上，并按 M3 Expressive 的「强调字阶」加重标题与标签。
 *
 * 字重取自 lnkiai/m3e-canvas（useWeight：标题/标签的 strong 值）：
 * 标题 600、标签 600、展示字 500、正文 Large 500。M3 默认值偏细（标题 500、标签 500），
 * 强调后层次才拉得开 —— 小屏上更明显。
 *
 * Compose 没有「全局默认字体」这种开关，只能逐个 TextStyle 覆盖 —— 但只在这里写一次。
 */
private fun emphasizedTypography(f: FontFamily?): Typography {
    val base = Typography()
    fun androidx.compose.ui.text.TextStyle.style(weight: androidx.compose.ui.text.font.FontWeight) =
        copy(fontFamily = f ?: fontFamily, fontWeight = weight)
    return Typography(
        displayLarge = base.displayLarge.style(androidx.compose.ui.text.font.FontWeight.Medium),
        displayMedium = base.displayMedium.style(androidx.compose.ui.text.font.FontWeight.Medium),
        displaySmall = base.displaySmall.style(androidx.compose.ui.text.font.FontWeight.Medium),
        headlineLarge = base.headlineLarge.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        headlineMedium = base.headlineMedium.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        headlineSmall = base.headlineSmall.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        titleLarge = base.titleLarge.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        titleMedium = base.titleMedium.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        titleSmall = base.titleSmall.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.style(androidx.compose.ui.text.font.FontWeight.Medium),
        bodyMedium = base.bodyMedium.style(androidx.compose.ui.text.font.FontWeight.Normal),
        bodySmall = base.bodySmall.style(androidx.compose.ui.text.font.FontWeight.Normal),
        labelLarge = base.labelLarge.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        labelMedium = base.labelMedium.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
        labelSmall = base.labelSmall.style(androidx.compose.ui.text.font.FontWeight.SemiBold),
    )
}

/** M3 Expressive 圆角档位（映射见 [M3E.Shapes]） */
private val YanshuShapes = M3E.Shapes

/**
 * 全局主题。
 *
 * @param seedHex 用户显式选的主题色；传 null 表示「跟随平台默认」——
 *                Android 12+ 用壁纸动态取色，其它平台用品牌色。
 */
@Composable
fun YanshuTheme(
    dark: Boolean = isSystemInDarkTheme(),
    seedHex: String? = null,
    content: @Composable () -> Unit,
) {
    val scheme: ColorScheme = if (seedHex != null) {
        // 用户选过的颜色优先：动态取色也要能被覆盖，否则「我选了红色却不生效」
        remember(seedHex, dark) { materialYouScheme(seedHex, dark) }
    } else {
        dynamicColorScheme(dark) ?: remember(dark) { materialYouScheme(DEFAULT_SEED_HEX, dark) }
    }
    // 用「实际生效的 scheme」反推头像色板：动态取色时也跟随系统壁纸，而不是品牌色
    val avatar = remember(scheme) {
        avatarPalette(
            seedHex = seedHex ?: DEFAULT_SEED_HEX,
            dark = scheme.background.luminance() < 0.5f,
        )
    }
    when (val fontState = appFontState()) {
        // Web 端字体还没就绪：先只铺底色。
        // 这一步很关键 —— 如果此时就画文字，Compose 会按「缺字形」渲染成方框并缓存排版，
        // 之后字体到了也不会自动重排（用户看到的现象：鼠标移上去才变正常）。
        AppFontState.Loading -> Surface(Modifier.fillMaxSize(), color = scheme.background) {}

        is AppFontState.Ready -> {
            val family = fontState.family
            val typography = remember(family) { emphasizedTypography(family) }
            androidx.compose.runtime.CompositionLocalProvider(LocalAvatarPalette provides avatar) {
                MaterialTheme(
                    colorScheme = scheme,
                    shapes = YanshuShapes,
                    typography = typography,
                    content = content,
                )
            }
        }
    }
}

/**
 * 平台动态取色：Android 12+（API 31）返回跟随壁纸的配色，其余平台返回 null。
 */
@Composable
expect fun dynamicColorScheme(dark: Boolean): ColorScheme?
