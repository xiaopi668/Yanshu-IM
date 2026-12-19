package im.client

/**
 * 轮询原生端人机验证会话，直到页面把 Turnstile token 交回服务端。
 *
 * 原生端（Android / 桌面）没有 DOM：由 composeApp 的 TurnstileWebPanel 在应用内嵌一个
 * 平台 WebView 打开服务端托管的验证页（/v1/turnstile/verify），页面跑完真正的 Turnstile 后
 * 把 token POST 回服务端；这里只负责轮询会话，ready 时一次性取走 token。
 *
 * @throws IllegalStateException 会话过期、超时
 */
suspend fun pollHostedTurnstileToken(apiBase: String, sessionId: String): String {
    val api = im.client.api.Api(apiBase.trimEnd('/'))
    return try {
        kotlinx.coroutines.withTimeout(180_000) {
            var token = ""
            while (token.isEmpty()) {
                val st = api.turnstilePoll(sessionId)
                when (st.status) {
                    "ready" -> if (st.token.isNotEmpty()) token = st.token
                    "expired" -> error("人机验证会话已过期，请重试")
                }
                if (token.isEmpty()) kotlinx.coroutines.delay(1500)
            }
            token
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        error("人机验证超时，请重试")
    }
}
