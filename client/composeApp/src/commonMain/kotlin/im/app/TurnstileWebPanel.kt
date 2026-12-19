package im.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 应用内嵌的人机验证面板：在平台 WebView 里打开 [url]（服务端托管的 Turnstile 验证页）。
 *
 * Turnstile 没有原生 SDK —— Cloudflare 官方文档写明它必须跑在浏览器里，移动端用 WebView。
 * 各端的 WebView 来源：
 * - Android：系统内置 android.webkit.WebView（零依赖）
 * - 桌面：ca.weblite:webview（封装系统 WebView：macOS WKWebView / Windows WebView2 / Linux WebKitGTK）
 * - Web：不需要（Web 端直接把小组件嵌在页面 DOM 里）
 */
@Composable
expect fun TurnstileWebPanel(url: String, modifier: Modifier)
