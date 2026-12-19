package im.client

/** 注册 Turnstile token 回调（Web 端有效） */
expect fun registerTurnstileCallback(onToken: (String) -> Unit)

/**
 * 注册人机验证失败回调（Web 端有效）：脚本被 CSP/插件拦截、网络到不了
 * challenges.cloudflare.com、Site Key 与域名不匹配、验证超时等。
 * 没有它的话页面只会留下一个永远转圈的框，用户和运维都无从判断原因。
 */
expect fun registerTurnstileErrorCallback(onError: (String) -> Unit)

/**
 * 渲染 Turnstile 小组件；返回 false = 平台不支持。
 *
 * 初始是隐藏的，等 [positionTurnstileWidget] 拿到布局位置后再显示 ——
 * Web 端 Compose 画在 canvas 上、DOM 里没有对应节点，小组件只能靠外部定位，
 * 之前写死 position:fixed;bottom:72px 会变成一个浮层盖住页面其它元素。
 */
expect fun renderTurnstileWidget(siteKey: String, containerId: String): Boolean

/** 按 Compose 布局回传的位置/尺寸摆放小组件（CSS 像素，窗口坐标系），并显示出来 */
expect fun positionTurnstileWidget(containerId: String, left: Int, top: Int, width: Int, height: Int)

/** 隐藏小组件（验证已通过、或当前不在注册界面时） */
expect fun hideTurnstileWidget(containerId: String)

/**
 * 重新发起一次验证，并清空当前令牌。
 *
 * **Turnstile 令牌是一次性的**：每次 siteverify 成功后该令牌立即失效。
 * 而登录要发两次请求（先探 totp_required、再带验证码重发），发邮箱验证码也算一次 ——
 * 复用同一令牌的第二次请求会被 Cloudflare 拒绝，表现就是「组件显示成功，但提示人机验证未通过」。
 * 所以每次带令牌的请求之前都要重新取一个。
 */
expect fun resetTurnstileWidget()
/**
 * 该平台是否走「托管验证页」流程（Android / 桌面为 true；Web 用内嵌 DOM 小组件，为 false）。
 *
 * Turnstile 没有原生 SDK —— Cloudflare 官方文档写明它必须跑在浏览器里，移动端用 WebView。
 * 原生端因此：服务端托管一页与站点同源的验证页（/v1/turnstile/verify，site key 的域名校验才过得了），
 * 客户端在应用内的平台 WebView 里打开它（Android 内置 WebView、桌面 ca.weblite:webview），
 * 页面验证成功后把 token 交回服务端，客户端轮询会话一次性取走。
 */
expect val turnstileUsesHostedFlow: Boolean