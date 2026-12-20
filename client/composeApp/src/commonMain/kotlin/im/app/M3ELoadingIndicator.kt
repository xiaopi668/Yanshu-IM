package im.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 与 Android SpringForce 一致的弹簧（质量 = 1）。
 *
 * 参数直接照搬 m3e-canvas 的 Spring：stiffness 200、dampingRatio 0.6 ——
 * 这正是 Material 3 Expressive 加载指示器的形变弹簧。
 */
internal class M3ESpring(stiffness: Float, dampingRatio: Float) {
    private val k = stiffness
    private val c = dampingRatio * 2f * sqrt(stiffness)
    var pos = 0f
    var vel = 0f
    var target = 0f

    fun step(dt: Float) {
        val sub = dt / 12f
        repeat(12) {
            val accel = -k * (pos - target) - c * vel
            vel += accel * sub
            pos += vel * sub
        }
    }
}

/**
 * 加载指示器的形变状态机，对齐 m3e-canvas 的 LoadingAnimator：
 * 每 650ms 推进到下一个形状，弹簧驱动形状插值，同时叠加 50° 匀速 + 90° 随形变转动的旋转。
 */
internal class M3ELoadingAnimator {
    private val spring = M3ESpring(200f, 0.6f)
    private var morphTarget = 1f
    private var elapsed = 0f
    private var prevCycle = 0
    private var first = true

    var rotation = 0f
        private set
    var morph = 0f
        private set

    init {
        spring.target = 1f
    }

    /** @param dt 秒 */
    fun update(dt: Float) {
        if (first) {
            first = false
            return
        }
        if (dt <= 0f) return
        elapsed += dt * 1000f
        val cycle = floor((elapsed / DURATION_PER_SHAPE_MS).toDouble()).toInt()
        if (cycle > prevCycle) {
            morphTarget += (cycle - prevCycle).toFloat()
            spring.target = morphTarget
            prevCycle = cycle
        }
        val fraction = (elapsed % DURATION_PER_SHAPE_MS) / DURATION_PER_SHAPE_MS
        spring.step(dt)
        val base = morphTarget - 1f
        val perShape = spring.pos - base
        rotation = ((CONSTANT_ROTATION_DEG + EXTRA_ROTATION_DEG) * base +
            CONSTANT_ROTATION_DEG * fraction +
            EXTRA_ROTATION_DEG * perShape) % 360f
        morph = spring.pos
    }

    companion object {
        const val DURATION_PER_SHAPE_MS = 650f
        private const val CONSTANT_ROTATION_DEG = 50f
        private const val EXTRA_ROTATION_DEG = 90f
    }
}

/**
 * Material 3 Expressive 的加载指示器：7 个形状循环变形的那个「会动的点心」。
 *
 * 形状点数据在 [M3EShapes]（采自 lnkai/m3e-canvas 的 lib/shapes.ts），
 * 动画参数同其 LoadingAnimator（650ms 一形状、弹簧 200/0.6、双旋转）。
 *
 * @param contained 是否在背后垫一个圆形底（M3 的 "contained loading indicator"）
 */
@Composable
fun M3ELoadingIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    contained: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
) {
    val anim = remember { M3ELoadingAnimator() }
    var morph by remember { mutableStateOf(0f) }
    var rotation by remember { mutableStateOf(0f) }

    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1_000_000_000f
                last = now
                anim.update(dt)
                morph = anim.morph
                rotation = anim.rotation
            }
        }
    }

    Canvas(modifier.size(size)) {
        val d = this.size.minDimension
        val c = d / 2f
        // 加大约 0.79 的缩放，给旋转与形变留边（与 m3e-canvas 的 Loading.tsx 一致）
        val scale = (d * 0.79f) / 2f
        if (contained) drawCircle(color = containerColor, radius = c)
        val pts = M3EShapes.morphed(morph)
        val path = Path()
        // 形状点坐标在 [-1, 1] 之间、以原点为中心 —— 必须平移到画布中心再画。
        // 之前直接把点乘 scale 画在 (0,0) 附近：形状只有左上角 1/4 落在画布里，
        // 还被 rotate(pivot = center) 绕着画布中心甩来甩去，就是「加载时转的那个东西不对劲」。
        path.moveTo(c + pts[0] * scale, c + pts[1] * scale)
        var i = 2
        while (i < pts.size) {
            path.lineTo(c + pts[i] * scale, c + pts[i + 1] * scale)
            i += 2
        }
        path.close()
        rotate(degrees = rotation, pivot = center) {
            drawPath(path, color = color)
        }
    }
}
