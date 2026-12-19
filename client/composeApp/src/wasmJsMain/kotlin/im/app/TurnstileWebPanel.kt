package im.app

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** Web 端不用内嵌面板（直接把 Turnstile 小组件嵌在页面 DOM 里），这里只满足 expect/actual。 */
@Composable
actual fun TurnstileWebPanel(url: String, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) { Text("请在下方的验证框中完成人机验证") }
}
