package im.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Material 3 Expressive 的设计 token —— 数值全部取自 lnkiai/m3e-canvas 的 lib/tokens.ts。
 *
 * 之所以单独一个文件而不是散在各处：这些数字是「一套」的 —— 按钮五档高度与它的
 * 内边距、图标、字号是一起长的，换掉一个而不换另一个就不再是 M3 Expressive 的形状。
 * 集中在这里，界面层只按名字取。
 */
object M3E {

    // ---------- 调色板 ----------
    // m3e-canvas 的七套预设（PALETTES）。这里只存种子色，整族色调由 TonalPalette 生成，
    // 与仓库里「由种子推导整套 scheme」的做法一致。
    val PALETTE_PRESETS: List<Pair<String, String>> = listOf(
        "6750A4" to "紫",
        "0B57D0" to "蓝",
        "2E6A45" to "绿",
        "984061" to "珊瑚",
        "8B5000" to "琥珀",
        "00696E" to "青",
        "4A4459" to "灰",
    )

    // ---------- 形状比例 ----------
    // m3e-canvas 的 scaleR：以「圆角值」为基准的三档缩放（square 0.35 / rounded 1 / full 1.6）。
    enum class ShapeScale(val factor: Float) { Square(0.35f), Rounded(1f), Full(1.6f) }

    /** 按形状比例缩放一个基准圆角 */
    fun scaledRadius(baseDp: Int, scale: ShapeScale = ShapeScale.Rounded): Int =
        kotlin.math.round(baseDp * scale.factor).toInt().coerceAtLeast(0)

    // ---------- 按钮 ----------
    // M3 Expressive 的五档按钮高度，以及每档的内边距 / 图标与标签间距 / 图标 / 字号。
    enum class ButtonSize(val height: Int, val padX: Int, val gap: Int, val icon: Int, val font: Int) {
        XSmall(32, 12, 8, 20, 14),
        Small(40, 16, 8, 20, 14),
        Medium(56, 24, 8, 24, 16),
        Large(96, 48, 12, 32, 24),
        XLarge(136, 64, 16, 40, 32),
    }

    // ---------- 芯片 ----------
    enum class ChipSize(val height: Int, val padX: Int, val leading: Int, val gap: Int, val icon: Int, val font: Int) {
        XSmall(32, 16, 8, 8, 18, 14),
        Small(40, 20, 12, 8, 20, 14),
        Medium(56, 24, 16, 8, 24, 16),
    }

    // ---------- FAB ----------
    enum class FabSize(val diameter: Int, val extendedHeight: Int) {
        Small(40, 56),
        Medium(56, 80),
        Large(96, 96),
    }

    // ---------- 部件圆角（KIND_SPEC.radius） ----------
    const val RADIUS_BUTTON = 28      // 药丸（R_FULL）
    const val RADIUS_FAB = 16
    const val RADIUS_CHIP = 8
    const val RADIUS_TEXT_FIELD = 16
    const val RADIUS_CARD = 20
    const val RADIUS_LIST_ITEM = 28   // R_FULL
    const val RADIUS_DIALOG = 28
    const val RADIUS_SNACKBAR = 8
    const val RADIUS_SEARCH_BAR = 28

    /** 连接组的内角（R_INNER） */
    const val RADIUS_CONNECTED_INNER = 8

    /**
     * Compose 的 Shapes 五档 —— 映射到 m3e-canvas 的部件圆角：
     *   extraSmall 4  /  small 8  /  medium 16（输入框）  /  large 20（卡片）  /  extraLarge 28（弹窗、列表项、搜索栏）
     */
    val Shapes: Shapes = Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )
}