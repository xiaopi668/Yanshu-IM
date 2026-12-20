package im.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 把界面离屏渲染成 PNG。
 *
 * 为什么不在真窗口里截图：桌面窗口尺寸/缩放受窗口管理器影响（HiDPI + XWayland 下
 * resize 事件还会丢），截出来的图不可复现。ImageComposeScene 直接跑 Compose 的
 * 布局与绘制，同样的输入永远得到同样的像素。
 *
 * 产物在 composeApp/build/reports/screenshots/ 下（不提交进仓库）。
 */
class ThemeScreenshotTest {

    @OptIn(ExperimentalMaterial3Api::class)
    private fun gallery(dark: Boolean) = @androidx.compose.runtime.Composable {
        YanshuTheme(dark = dark) {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    // M3 TopAppBar
                    Surface(shape = MaterialTheme.shapes.large) {
                        TopAppBar(
                            title = {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Avatar("阿波", size = 34.dp, round = true)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text("阿波", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "单聊",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            actions = { IconButton(onClick = {}) { Icon(AppIcons.Call, contentDescription = "语音通话") } },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    // M3 SegmentedButton（三个视图切换）
                    SegmentedRow(
                        options = listOf("chat" to "聊天", "contacts" to "通讯录", "moments" to "朋友圈"),
                        selected = "chat",
                        onSelect = {},
                    )

                    Spacer(Modifier.height(8.dp))
                    // M3 ListItem 列表
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            listOf(
                                Triple("产品讨论组", "群聊 · 4 人", 11),
                                Triple("阿波", "单聊", 4),
                                Triple("卡萝", "单聊", 3),
                            ).forEachIndexed { i, (title, sub, unread) ->
                                ListItem(
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    leadingContent = { Avatar(title, size = 40.dp, round = true) },
                                    headlineContent = { Text(title, style = MaterialTheme.typography.bodyLarge) },
                                    supportingContent = {
                                        Text(sub, style = MaterialTheme.typography.labelSmall)
                                    },
                                    trailingContent = {
                                        if (unread > 0) {
                                            Box(
                                                Modifier
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.error)
                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    unread.toString(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onError,
                                                )
                                            }
                                        }
                                    },
                                )
                                if (i < 2) {
                                    Box(
                                        Modifier.fillMaxWidth().height(1.dp)
                                            .background(MaterialTheme.colorScheme.outlineVariant),
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    // 消息气泡：自己的用饱和主色底 + 白字（与 MessageBubble 一致），对方的用描边
                    val mineDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                                .background(
                                    if (mineDark) MaterialTheme.colorScheme.inversePrimary
                                    else MaterialTheme.colorScheme.primary,
                                )
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Text("好，那就八点半，我把接口文档先发群里",
                                color = if (mineDark) Color.White else MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Text("收到 👍", style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    // 输入栏：M3 filled TextField（pill）+ FilledIconButton
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton(onClick = {}) { Icon(AppIcons.AttachFile, contentDescription = "发送附件") }
                        Spacer(Modifier.width(4.dp))
                        TextField(
                            value = "",
                            onValueChange = {},
                            placeholder = { Text("输入消息…") },
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.extraLarge,
                            colors = TextFieldDefaults.colors(
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        M3EIconButton(onClick = {}, variant = M3EIconButtonVariant.Filled) {
                            Icon(AppIcons.Send, contentDescription = "发送")
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    // M3 Expressive 组件区（按 lnkiai/m3e-canvas 的规格）：按钮三档 / 芯片 / 搜索条 / 加载指示器
                    Text("M3 Expressive", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        M3EButton("小", onClick = {}, variant = M3EButtonVariant.Filled, size = M3E.ButtonSize.Small)
                        M3EButton("中（56dp）", onClick = {}, variant = M3EButtonVariant.Filled, size = M3E.ButtonSize.Medium)
                        M3EButton("Tonal", onClick = {}, variant = M3EButtonVariant.Tonal, size = M3E.ButtonSize.Small)
                        M3EButton("Outlined", onClick = {}, variant = M3EButtonVariant.Outlined, size = M3E.ButtonSize.Small)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        M3EChip("紫", selected = false, onClick = {}, size = M3E.ChipSize.XSmall,
                            leadingColor = Color(0xFF6750A4))
                        M3EChip("蓝", selected = true, onClick = {}, size = M3E.ChipSize.XSmall,
                            leadingColor = Color(0xFF0B57D0))
                        M3EChip("绿", selected = false, onClick = {}, size = M3E.ChipSize.XSmall,
                            leadingColor = Color(0xFF2E6A45))
                        M3ELoadingIndicator(size = 36.dp)
                        M3ELoadingIndicator(size = 48.dp, contained = true)
                    }
                    Spacer(Modifier.height(12.dp))
                    M3ESearchPill("搜索消息", onClick = {}, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    private fun render(name: String, dark: Boolean) {
        val scene = ImageComposeScene(width = 900, height = 1120, density = Density(1f)) {
            gallery(dark)()
        }
        val image = scene.render()
        val bytes = image.encodeToData()!!.bytes
        assertTrue(bytes.isNotEmpty(), "渲染结果不应为空")

        val dir = File("build/reports/screenshots").apply { mkdirs() }
        File(dir, name).writeBytes(bytes)
        println("截图已生成: " + File(dir, name).absolutePath + " (" + bytes.size + " B)")
        scene.close()
    }

    @Test
    fun renderDark() = render("m3-gallery-dark.png", dark = true)

    @Test
    fun renderLight() = render("m3-gallery-light.png", dark = false)
}
