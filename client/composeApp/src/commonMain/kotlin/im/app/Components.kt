package im.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import im.client.net.ConnState

// ---------- 通用小部件：头像 / 状态徽标 / 分段切换 ----------

private const val AVATAR_ROLES = 9

/** 按名字取稳定的角色下标，同一个昵称每次进来颜色都一样 */
private fun avatarRoleIndex(seed: String): Int {
    var h = 0
    for (ch in seed) h = 31 * h + ch.code
    return ((h % AVATAR_ROLES) + AVATAR_ROLES) % AVATAR_ROLES
}

/**
 * 头像配色：优先用主题提供的「调和色板」（从种子派生的 9 个容器色），
 * 色板缺失时（理论上不会发生）回落到当前的 container 角色。
 */
@Composable
private fun avatarColorsFor(seed: String): Pair<Color, Color> {
    val palette = LocalAvatarPalette.current
    if (palette.isNotEmpty()) return palette[avatarRoleIndex(seed) % palette.size]
    val s = MaterialTheme.colorScheme
    return when (avatarRoleIndex(seed)) {
        0 -> s.primaryContainer to s.onPrimaryContainer
        1 -> s.secondaryContainer to s.onSecondaryContainer
        else -> s.tertiaryContainer to s.onTertiaryContainer
    }
}

// 原写法：Box + clip(RoundedCornerShape) + background(bg) 自绘一个圆形/圆角色块。
// 现在：M3 Surface 提供形状与底色（Surface 自己会裁剪内容），不再手写 clip/background。
@Composable
fun Avatar(name: String, size: Dp = 40.dp, round: Boolean = false, modifier: Modifier = Modifier) {
    val fontSize = with(LocalDensity.current) { (size.value * 0.38f).toSp() }
    val (bg, fg) = avatarColorsFor(name)
    Surface(
        modifier = modifier.size(size),
        shape = if (round) CircleShape else MaterialTheme.shapes.large,
        color = bg,
        contentColor = fg,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                name.trim().take(1).ifEmpty { "?" }.uppercase(),
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * 带头像图片的圆形头像：有 key 就显示图片，没有（或加载失败）回落到首字母。
 *
 * 之所以单独一个组件而不是给 [Avatar] 加参数：Avatar 被通讯录、消息气泡等十几处调用，
 * 那些地方大多只有昵称、不想每处都传 api/token。需要真头像的地方用这个。
 */
@Composable
fun UserAvatar(
    api: im.client.api.Api,
    token: String,
    imageKey: String?,
    name: String,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
) {
    val key = imageKey?.takeIf { it.isNotBlank() }
    if (key == null) {
        Avatar(name, size = size, round = true, modifier = modifier)
        return
    }
    Surface(
        modifier = modifier.size(size),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        NetImage(
            api = api,
            token = token,
            key = key,
            modifier = Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
    }
}

// 原写法：三个硬编码色值 Color(0xFF16A34A/0xFFF59E0B/0xFF94A3B8) + Box 画圆点。
// 现在：圆点交给 Surface，颜色改用语义角色（在线=primary、连接中=tertiary、离线=outline）。
// 状态同时有文字标签，不靠颜色单独传达 ✅
@Composable
fun StatusPill(state: ConnState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (label, color) = when (state) {
        is ConnState.Authenticated -> "在线" to scheme.primary
        is ConnState.Connecting -> "连接中" to scheme.tertiary
        else -> "离线" to scheme.outline
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Surface(modifier = Modifier.size(8.dp), shape = CircleShape, color = color) {}
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}

/**
 * 顶层切换（聊天 / 通讯录 / 朋友圈）—— M3 Expressive 的「连接按钮组」。
 *
 * 与 M3 自带 SegmentedButton 的差别（对照 lnkiai/m3e-canvas 的 GAP / R_FULL / R_INNER）：
 * - 段与段之间留 3dp 间隙；外侧两端是药丸（28dp），接缝的内角收成 8dp；
 * - 选中的那段是整颗药丸并带 ✓（M3 Expressive 用勾选表达「当前项」）；
 * - 切换时圆角用弹簧过渡 —— 形状从「连体的一段」长成药丸，而不是直接跳。
 *
 * 不用 SingleChoiceSegmentedButtonRow：它的段紧贴、没有间隙，选中也不会变成整颗药丸，
 * 与 Material 3 Expressive 的形态对不上。
 */
@Composable
fun SegmentedRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    // 深色模式下用 primary（亮色）做选中底 —— 对应 M3E 深色主题里那颗亮色药丸；
    // 浅色模式用 primaryContainer（浅底深字），两种模式下都是「选中项最醒目」
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val outer = 28.dp   // R_FULL：连接组的外角
    val inner = 8.dp    // R_INNER：连接组的内角
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, (id, label) ->
            if (i > 0) Spacer(Modifier.width(3.dp))   // GAP = 3
            val isSelected = selected == id
            val first = i == 0
            val last = i == options.lastIndex
            val spec = spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.6f, stiffness = 380f)
            val tl by animateDpAsState(if (isSelected || first) outer else inner, spec, label = "seg-tl")
            val tr by animateDpAsState(if (isSelected || last) outer else inner, spec, label = "seg-tr")
            val br by animateDpAsState(if (isSelected || last) outer else inner, spec, label = "seg-br")
            val bl by animateDpAsState(if (isSelected || first) outer else inner, spec, label = "seg-bl")
            Surface(
                onClick = { onSelect(id) },
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(topStart = tl, topEnd = tr, bottomEnd = br, bottomStart = bl),
                color = when {
                    isSelected && dark -> MaterialTheme.colorScheme.primary
                    isSelected -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = when {
                    isSelected && dark -> MaterialTheme.colorScheme.onPrimary
                    isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            ) {
                Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isSelected) {
                        Icon(
                            AppIcons.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

/** 空状态 */
@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}