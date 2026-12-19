package im.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.unit.dp
import ca.weblite.webview.swing.WebViewComponent
import im.client.openUrl

/**
 * 桌面内嵌 WebView：ca.weblite:webview（「SDK」），实际调的是系统 WebView ——
 * macOS WKWebView / Windows WebView2 / Linux WebKitGTK。
 *
 * 某些机器没装系统 WebView 运行时（典型是 Linux 没装 WebKitGTK）：create() 会失败。
 * 这时退回「用系统浏览器打开验证页」—— 页面照样把 token 交回服务端，轮询一样能拿到，
 * 不至于把用户卡死在验证这一步。
 */
@Composable
actual fun TurnstileWebPanel(url: String, modifier: Modifier) {
    val webView = remember { runCatching { WebViewComponent.create() }.getOrNull() }
    if (webView == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(16.dp),
            ) {
                Text(
                    "内嵌浏览器不可用（缺少系统 WebView 运行时：Linux 需 WebKitGTK，Windows 需 WebView2）。" +
                        "可以用系统浏览器完成验证，完成后回到本窗口即可。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                TextButton(onClick = { runCatching { openUrl(url) } }) {
                    Text("用浏览器打开验证页")
                }
            }
        }
        return
    }
    DisposableEffect(webView) { onDispose { runCatching { webView.dispose() } } }
    SwingPanel(factory = { webView }, modifier = modifier)
    LaunchedEffect(webView, url) { runCatching { webView.setUrl(url) } }
}
