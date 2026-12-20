package im.app

import java.io.File
import kotlin.system.exitProcess

/**
 * XWayland 下的 AWT 窗口尺寸修正。
 *
 * niri 用 xwayland-satellite 提供 XWayland —— 它没有 reparenting WM。AWT（X11 toolkit）默认
 * 假定有：窗口几何要按 WM 的框架来算；被平铺管理器 resize 后 AWT 更新不了自己的窗口尺寸，
 * Compose 的容器尺寸也就停在最初的值 —— 界面只占旧宽度，新区域一片黑。
 *
 * xwayland-satellite 的 README 给 Java 应用的解法是启动前设 `_JAVA_AWT_WM_NONREPARENTING=1`，
 * 让 AWT 按「没有 WM 框架」处理。这个环境变量是 JVM 启动时读的（System.getenv 运行时不可改），
 * 所以这里在 main() 最开头检查：Linux Wayland 会话且变量没设时，带着它重新 exec 自己再退出。
 * 子进程已有该变量，不会递归。
 */
internal object LinuxAwtCompat {
    const val ENV = "_JAVA_AWT_WM_NONREPARENTING"

    fun ensureNonReparentingEnv() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("linux")) return
        // 已经设置（不管 0/1）：尊重启动者，不再重 exec
        if (System.getenv(ENV) != null) return
        // 只有在 Wayland 会话（X11 跑在 XWayland 上）才这么做；传统 X11 桌面有 reparenting WM
        val wayland = !System.getenv("WAYLAND_DISPLAY").isNullOrEmpty() ||
            System.getenv("XDG_SESSION_TYPE").equals("wayland", ignoreCase = true)
        if (!wayland) return

        val args: List<String> = runCatching {
            File("/proc/self/cmdline").readBytes().decodeToString().split(Char(0)).filter { it.isNotEmpty() }
        }.getOrNull() ?: return
        if (args.isEmpty()) return

        runCatching {
            val pb = ProcessBuilder(args).inheritIO()
            val env = pb.environment()
            env[ENV] = "1"
            // jpackage launcher 启动 JVM 时会把它自己的标记写进环境（当前进程能看到
            // _JPACKAGE_LAUNCHER 和追加过 lib/app 的 LD_LIBRARY_PATH）。重 exec 时必须去掉
            // 标记，否则新 launcher 会走「已是 JVM 子进程」的分支、不读 .cfg，最后只打出
            // 一段 java 用法提示。LD_LIBRARY_PATH 也还原成启动前的值（不存在则删除）。
            env.remove("_JPACKAGE_LAUNCHER")
            env.remove("LD_LIBRARY_PATH")
            pb.start()
        }.onSuccess {
            exitProcess(0)
        }
    }
}
