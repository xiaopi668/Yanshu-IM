package im.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.FilledIconButton
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** M3E 按钮的色调（与 m3e-canvas 的 Variant 对应） */
enum class M3EButtonVariant { Filled, Tonal, Outlined, Elevated, Text }

/**
 * M3 Expressive 按钮。
 *
 * 与 M3 默认按钮的两处差别（都来自 m3e-canvas）：
 * - 五档尺寸（XS 32 / S 40 / M 56 / L 96 / XL 136），内边距、图标与字号随高度一起长；
 * - 按下时药丸形状收成圆角矩形 —— M3 Expressive 的「形状变形」反馈。
 */
@Composable
fun M3EButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: M3EButtonVariant = M3EButtonVariant.Filled,
    size: M3E.ButtonSize = M3E.ButtonSize.Medium,
    enabled: Boolean = true,
    leading: String? = null,
    colors: ButtonColors? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 药丸 ↔ 圆角矩形：目标高度的一半在按下时收成 12dp
    val radius by animateDpAsState(
        targetValue = if (pressed) 12.dp else (size.height / 2).dp,
        // M3 Expressive 的 fast spatial 弹簧（stiffness 380 / damping 0.6）：
        // 默认的 tween 会像「慢半拍地缩」，弹簧才有形状变形的弹性
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 380f),
        label = "m3e-button-radius",
    )
    val shape = RoundedCornerShape(radius)
    val padding = PaddingValues(horizontal = size.padX.dp, vertical = 0.dp)
    val content: @Composable RowScope.() -> Unit = {
        if (leading != null) {
            Text(leading, fontSize = size.font.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(size.gap.dp))
        }
        Text(
            text,
            fontSize = size.font.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val m = modifier.height(size.height.dp)
    when (variant) {
        M3EButtonVariant.Filled -> Button(
            onClick = onClick, modifier = m, enabled = enabled, shape = shape,
            colors = colors ?: ButtonDefaults.buttonColors(),
            contentPadding = padding, interactionSource = interaction, content = content,
        )
        M3EButtonVariant.Tonal -> FilledTonalButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = shape,
            colors = colors ?: ButtonDefaults.filledTonalButtonColors(),
            contentPadding = padding, interactionSource = interaction, content = content,
        )
        M3EButtonVariant.Outlined -> OutlinedButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = shape,
            colors = colors ?: ButtonDefaults.outlinedButtonColors(),
            contentPadding = padding, interactionSource = interaction, content = content,
        )
        M3EButtonVariant.Elevated -> ElevatedButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = shape,
            colors = colors ?: ButtonDefaults.elevatedButtonColors(),
            contentPadding = padding, interactionSource = interaction, content = content,
        )
        M3EButtonVariant.Text -> TextButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = shape,
            colors = colors ?: ButtonDefaults.textButtonColors(),
            contentPadding = padding, interactionSource = interaction, content = content,
        )
    }
}

/**
 * M3E 图标按钮：48dp 圆形（M3 Expressive 里按钮的「全图标」形态）。
 * tonal=true 用填充色调底（相当于 FilledTonalIconButton），否则是标准 IconButton。
 */
/** M3E 图标按钮的色调 */
enum class M3EIconButtonVariant { Filled, Tonal, Standard }

@Composable
fun M3EIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: M3EIconButtonVariant = M3EIconButtonVariant.Tonal,
    size: Dp = 48.dp,
    content: @Composable () -> Unit,
) {
    val m = modifier.size(size)
    when (variant) {
        M3EIconButtonVariant.Filled -> FilledIconButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = CircleShape, content = content,
        )
        M3EIconButtonVariant.Tonal -> FilledTonalIconButton(
            onClick = onClick, modifier = m, enabled = enabled, shape = CircleShape, content = content,
        )
        M3EIconButtonVariant.Standard -> IconButton(onClick = onClick, modifier = m, enabled = enabled) { content() }
    }
}

/**
 * M3E 搜索条（Search bar）：56dp 高、28dp 圆角、surfaceContainerHigh 底。
 * 点击后进入搜索（与 m3e-canvas 的 searchBar 部件同款形态）。
 */
@Composable
fun M3ESearchPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(56.dp),
        shape = RoundedCornerShape(M3E.RADIUS_SEARCH_BAR.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                AppIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** M3E 芯片（Chip）：32 / 40 / 56 三档高度，8dp 圆角（与 m3e-canvas 的 CHIP_SIZES 一致） */
@Composable
fun M3EChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: M3E.ChipSize = M3E.ChipSize.Small,
    /** 前置色点（例如主题色选择）；为空则不画 */
    leadingColor: androidx.compose.ui.graphics.Color? = null,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(size.height.dp),
        enabled = enabled,
        shape = RoundedCornerShape(M3E.RADIUS_CHIP.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.fillMaxHeight().padding(horizontal = size.padX.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingColor != null) {
                Surface(
                    modifier = Modifier.size(16.dp),
                    shape = CircleShape,
                    color = leadingColor,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {}
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                fontSize = size.font.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}