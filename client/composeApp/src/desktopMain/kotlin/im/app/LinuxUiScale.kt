package im.app

import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Linux 桌面端（X11 / XWayland）的界面缩放修复。
 *
 * 背景：Skiko 默认开启 Linux 自动 DPI 探测（\`skiko.linux.autodpi=true\`）—— 它从 X 资源库
 * 读 Xft.dpi，读不到就当成 1，并把结果写回 \`sun.java2d.uiScale\`（覆盖掉启动参数里的值）。
 * niri（xwayland-satellite）、Hyprland（force_zero_scaling）这类 Wayland 合成器不设 Xft.dpi，
 * 于是 1.75x / 2x 的屏幕上整个界面只有 1x，小得看不清。GDK_SCALE 也因此被覆盖失效。
 *
 * 做法：在 Compose 启动前（main 第一行）探测真实缩放，关掉 Skiko 自动探测，把整数量级的
 * 缩放显式交给 AWT。JDK/X11 的 sun.java2d.uiScale 只支持整数（实测 1.75 会被忽略），
 * 所以取最接近的整数（1.25→1，1.5/1.75→2，2→2）。
 *
 * 探测顺序：显式设置（-Dyanshu.uiScale / YANSHU_UI_SCALE）→ niri → Hyprland → sway →
 * GDK_SCALE → GNOME gsettings → 1（保持 Skiko 原有行为）。
 */
internal object LinuxUiScale {

    /** 在 application { } 之前调用：把缩放写进系统属性（Skiko/Compose 启动时读取） */
    fun applyBeforeCompose() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("linux")) return

        // 启动参数里已经明确给了 sun.java2d.uiScale：只关掉自动探测，别让 Skiko 覆盖它
        if (System.getProperty("sun.java2d.uiScale") != null) {
            System.setProperty("skiko.linux.autodpi", "false")
            return
        }
        val explicit = parseScale(System.getProperty("yanshu.uiScale") ?: System.getenv("YANSHU_UI_SCALE"))
        if (explicit != null && explicit > 0f) {
            System.setProperty("skiko.linux.autodpi", "false")
            System.setProperty("sun.java2d.uiScale", explicit.roundToInt().coerceAtLeast(1).toString())
            return
        }
        // 用户自己在启动脚本里指定了 autodpi，尊重它
        if (System.getProperty("skiko.linux.autodpi") == "false") return

        val detected = detect()
        if (detected > 1.0f) {
            System.setProperty("skiko.linux.autodpi", "false")
            System.setProperty("sun.java2d.uiScale", detected.roundToInt().coerceAtLeast(1).toString())
        }
    }

    /** 当前桌面的显示缩放（探测不到返回 1） */
    internal fun detect(): Float {
        // niri：输出 JSON 里 logical.scale 是真实缩放（含小数，如 1.75）
        niriScale()?.let { if (it > 1f) return it }
        hyprlandScale()?.let { if (it > 1f) return it }
        swayScale()?.let { if (it > 1f) return it }

        parseScale(System.getenv("GDK_SCALE"))?.let { if (it > 1f) return it }

        // GNOME：scaling-factor 为 2 表示 200%（0 = 自动）；text-scaling-factor 是字体缩放
        parseScale(sh("gsettings", "get", "org.gnome.desktop.interface", "scaling-factor"))?.let {
            if (it >= 1.5f) return it
        }
        return 1f
    }

    private fun niriScale(): Float? {
        if (System.getenv("NIRI_SOCKET").isNullOrBlank()) return null
        val focused = sh("niri", "msg", "--json", "focused-output") ?: return null
        // focused-output 只有一个输出，拿它的 logical.scale；拿不到再试全部输出取最大值
        floatAfter(focused, "logical")?.let { if (it > 1f) return it }
        val outputs = sh("niri", "msg", "--json", "outputs") ?: return null
        return allFloatsAfter(outputs, "logical").maxOrNull()
    }

    private fun hyprlandScale(): Float? {
        if (System.getenv("HYPRLAND_INSTANCE_SIGNATURE").isNullOrBlank()) return null
        val out = sh("hyprctl", "-j", "monitors") ?: return null
        return Regex("\"scale\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").findAll(out)
            .mapNotNull { it.groupValues[1].toFloatOrNull() }.maxOrNull()
    }

    private fun swayScale(): Float? {
        if (System.getenv("SWAYSOCK").isNullOrBlank()) return null
        val out = sh("swaymsg", "-t", "get_outputs", "-r") ?: return null
        return Regex("\"scale\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").findAll(out)
            .mapNotNull { it.groupValues[1].toFloatOrNull() }.maxOrNull()
    }

    /** 取 JSON 片段 logical:{...,"scale":x} 里的 x（不引 JSON 解析库，正则够用） */
    private fun floatAfter(json: String, key: String): Float? {
        val re = Regex("\"$key\"\\s*:\\s*\\{[^{}]*\"scale\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        return re.find(json)?.groupValues?.get(1)?.toFloatOrNull()
    }

    private fun allFloatsAfter(json: String, key: String): List<Float> {
        val re = Regex("\"$key\"\\s*:\\s*\\{[^{}]*\"scale\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        return re.findAll(json).mapNotNull { it.groupValues[1].toFloatOrNull() }.toList()
    }

    private fun parseScale(s: String?): Float? {
        val t = s?.trim()?.removePrefix("uint32 ")?.removePrefix("int32 ")?.trim() ?: return null
        return t.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
    }

    private fun sh(vararg cmd: String): String? = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        if (!p.waitFor(2, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return@runCatching null
        }
        out
    }.getOrNull()
}
