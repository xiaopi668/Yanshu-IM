package im.app

import androidx.compose.ui.unit.dp
import im.app.resources.Res
import im.app.resources.logo
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Toolkit

fun main() {
    // Wayland 会话（XWayland）下没有会 reparent 窗口的 WM：AWT 默认假设有，窗口被
    // 平铺管理器 resize 后 AWT 不知道新尺寸，界面停在旧宽度、多出来的区域一片黑。
    // 这个 env 必须在 JVM 启动前设好 —— 没设就带着它重新 exec 自己（见 LinuxAwtCompat）。
    LinuxAwtCompat.ensureNonReparentingEnv()
    // 必须在 application { } 之前：Skiko 启动时读 skiko.linux.autodpi 并把缩放写进
    // sun.java2d.uiScale；niri / Hyprland 等合成器不设 Xft.dpi 时它会写死 1，
    // 导致 HiDPI 屏上整个界面只有 1x（「安装后界面很小」）。
    LinuxUiScale.applyBeforeCompose()
    application {
        // 说明：桌面端跑在 Wayland 会话的 XWayland（niri 为 xwayland-satellite）路径上。
        // OpenJDK 的 Wayland 原生 toolkit（-Dawt.toolkit.name=WLToolkit）在 JDK 21/25 均会
        // 静默回退 X11，且在内置 runtime 下会导致崩溃，勿开启；待 JDK/Compose 官方适配后再启用。
        // Toolkit.screenSize 是「已按 AWT 缩放折算过」的逻辑像素；Compose 的 WindowState
        // 用 dp，并由窗口密度再乘回像素 —— 所以 0.55 × 逻辑宽度，最终像素 = 0.55 × 物理宽度，
        // 无论 AWT 缩放是 1 还是 2 都成立。（之前除以 scale，在缩放生效后会只剩 1/4。）
        val screen = Toolkit.getDefaultToolkit().screenSize
        val width = (screen.width * 0.55).toInt().dp
        val height = (screen.height * 0.98).toInt().dp
        Window(
            onCloseRequest = ::exitApplication,
            title = "雁书",
            // 窗口/任务栏图标与品牌 logo 保持一致
            icon = painterResource(Res.drawable.logo),
            state = rememberWindowState(width = width, height = height),
        ) {
            AppRoot()
        }
    }
}
