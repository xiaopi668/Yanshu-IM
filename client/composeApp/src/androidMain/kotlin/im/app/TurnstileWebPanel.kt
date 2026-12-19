package im.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Android 内置 WebView。
 *
 * 只让它加载页面并把 token POST 回服务端 —— 客户端通过轮询拿 token，不注册
 * addJavascriptInterface：少一个 JS 桥就少一个攻击面。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun TurnstileWebPanel(url: String, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                // Cloudflare 官方移动端 WebView 要求：启用 JS、DOM storage、放行第三方 Cookie，
                // 否则挑战状态保不住（见 Turnstile docs · Mobile implementation）
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                setBackgroundColor(Color.TRANSPARENT)
                loadUrl(url)
            }
        },
        update = { view ->
            // url 在一次验证会话里不变；只有重试换了新会话才重新加载
            if (view.url != url) view.loadUrl(url)
        },
        onRelease = { view ->
            runCatching { view.stopLoading() }
            runCatching { view.destroy() }
        },
    )
}
