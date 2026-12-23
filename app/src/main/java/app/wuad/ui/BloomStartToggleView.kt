package app.wuad.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import app.wuad.R
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import com.google.android.material.R as MR

/**
 * FlClash `BloomStartToggle` 的 Android View 移植：
 *  - 关闭：直径 92dp 的圆 + 填充电源图标（onPrimary）；
 *  - 开启：圆 → 九瓣曲奇（9 峰半径 1、9 谷半径 0.8、圆角 0.5、旋转 -90°、normalized），整体旋转 0→40°、外扩 0.92→1.1；
 *    40ms 延迟生长 0.66 倍内盘（card 色）+ 2dp 阴影，图标颜色 onPrimary→primary；
 *  - 时间轴：bloom 500ms + disc 延迟 40ms = 540ms 开启，关闭 420ms，Cubic(0.3, 1.25, 0.5, 1)；
 *  - 按压：Spring(mass=1, stiffness=311, dampingRatio=0.593)，最大 1.16 倍（100dp 按钮 growth = 16dp/100dp）。
 */
class BloomStartToggleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var running: Boolean = false
        private set
    var suspended: Boolean = false
        private set

    /** 线性时间总进度 0..1；各层再用 _layerAt 施加延迟与曲线（对应 Flutter AnimationController.value）。 */
    private var time = 0f
    private var initialized = false
    private var lift = 0f
    private var animator: ValueAnimator? = null

    private val bloomCurve = PathInterpolator(0.3f, 1.25f, 0.5f, 1f)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = DISC_SHADOW
    }
    private val path = Path()

    private var primary = 0
    private var onPrimary = 0
    private var cardColor = 0
    private val density = resources.displayMetrics.density
    private var powerIcon: Drawable? = null
    private var wifiOffIcon: Drawable? = null

    private val liftProperty = object : FloatPropertyCompat<View>("bloomLift") {
        override fun setValue(view: View, value: Float) {
            lift = value
            invalidate()
        }

        override fun getValue(view: View): Float = lift
    }
    private val liftSpring = SpringAnimation(this, liftProperty, 0f).apply {
        spring = SpringForce(0f).setStiffness(311f).setDampingRatio(0.593f)
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        powerIcon = ContextCompat.getDrawable(context, R.drawable.ic_power_filled)?.mutate()
        wifiOffIcon = ContextCompat.getDrawable(context, R.drawable.ic_wifi_off)?.mutate()
        resolveColors()
        updateContentDescription()
    }

    private fun resolveColors() {
        primary = context.themeColor(MR.attr.colorPrimary)
        onPrimary = context.themeColor(MR.attr.colorOnPrimary)
        cardColor = context.themeColor(MR.attr.colorSurfaceContainerHigh)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resolveColors()
        invalidate()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        resolveColors()
        updateContentDescription()
        invalidate()
    }

    /**
     * 外部驱动状态：
     *  - running 变化时启动正向（540ms）/反向（420ms）形变动画；首次调用直接落到 0/1，不播动画。
     *  - suspended 只切换图标为 wifiOff，不影响形变进度。
     */
    fun setState(running: Boolean, suspended: Boolean) {
        val runningChanged = this.running != running
        this.running = running
        this.suspended = suspended
        if (!initialized) {
            initialized = true
            animator?.cancel()
            animator = null
            time = if (running) 1f else 0f
        } else if (runningChanged) {
            animateTo(running)
        }
        updateContentDescription()
        invalidate()
    }

    private fun animateTo(on: Boolean) {
        animator?.cancel()
        val target = if (on) 1f else 0f
        if (time == target) {
            invalidate()
            return
        }
        val fullDuration = if (on) BLOOM_TOTAL_MS else CLOSE_MS
        val v = ValueAnimator.ofFloat(time, target)
        // 中断后反向：剩余距离按比例缩放时长（与 Flutter AnimationController.reverse 一致）
        v.duration = (abs(target - time) * fullDuration).toLong().coerceAtLeast(1L)
        v.interpolator = LinearInterpolator()
        v.addUpdateListener { a ->
            time = a.animatedValue as Float
            invalidate()
        }
        animator = v
        v.start()
    }

    /** `_layerAt(t, delay)`：elapsed = t*540ms - delay，clamp 到 [0,500ms] 后过 Cubic(0.3,1.25,0.5,1)。 */
    private fun layerAt(t: Float, delayMs: Float): Float {
        val elapsed = t * BLOOM_TOTAL_MS - delayMs
        val x = (elapsed / BLOOM_SPAN_MS).coerceIn(0f, 1f)
        return bloomCurve.getInterpolation(x)
    }

    /** growthOf(side) = min(2*1/8, 16dp/side)；100dp 时为 0.16。 */
    private fun growth(sizePx: Float): Float = min(0.25f, 16f * density / sizePx)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val size = min(w, h)
        val cx = w / 2f
        val cy = h / 2f

        val cookie = layerAt(time, 0f)
        val disc = layerAt(time, DISC_DELAY_MS)
        val extent = size * (CLOSED_SHARE + (COOKIE_SIZE - CLOSED_SHARE) * cookie)
        val press = 1f + lift * growth(size)

        canvas.save()
        canvas.scale(press, press, cx, cy)

        // 1) 主体：圆 ↔ 九瓣曲奇；按 cookie 进度旋转 0→40°、外扩 0.92→1.1
        BloomShape.buildPath(cookie, path)
        fillPaint.color = primary
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(Math.toDegrees((cookie * 2.0 * Math.PI / 9.0)).toFloat())
        canvas.scale(extent, extent)
        canvas.translate(-0.5f, -0.5f)
        canvas.drawPath(path, fillPaint)
        canvas.restore()

        // 2) 内盘（仅 disc > 0 时）：半径 size*0.66/2*disc，阴影 #29000000 偏移 (0,2dp*disc) blur sigma 3dp
        if (disc > 0.001f) {
            val radius = size * DISC_SIZE / 2f * disc
            shadowPaint.maskFilter = BlurMaskFilter(3f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawCircle(cx, cy + 2f * density * disc, radius, shadowPaint)
            discPaint.color = cardColor
            canvas.drawCircle(cx, cy, radius, discPaint)
        }

        // 3) 图标：26dp（size*0.26）；关闭 onPrimary，随 disc 增长过渡到 primary（disc/0.6 后完全切换）
        val icon = if (suspended) wifiOffIcon else powerIcon
        if (icon != null) {
            val half = (size * GLYPH_SHARE / 2f).toInt().coerceAtLeast(1)
            val left = (cx - half).toInt()
            val top = (cy - half).toInt()
            icon.setBounds(left, top, left + half * 2, top + half * 2)
            val blend = (disc / GLYPH_ON_DISC).coerceIn(0f, 1f)
            icon.setTint(ColorUtils.blendARGB(onPrimary, primary, blend))
            icon.draw(canvas)
        }

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isEnabled) return false
                isPressed = true
                liftSpring.cancel()
                liftSpring.animateToFinalPosition(1f)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val inside = event.x >= 0f && event.x <= width && event.y >= 0f && event.y <= height
                if (isPressed != inside) isPressed = inside
                return true
            }
            MotionEvent.ACTION_UP -> {
                val inside = event.x >= 0f && event.x <= width && event.y >= 0f && event.y <= height
                isPressed = false
                liftSpring.animateToFinalPosition(0f)
                if (inside && isEnabled) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                liftSpring.animateToFinalPosition(0f)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.isClickable = true
    }

    private fun updateContentDescription() {
        contentDescription = when {
            suspended -> "防护已暂停，点击恢复"
            running -> "关闭网络防护"
            else -> "开启网络防护"
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        liftSpring.cancel()
        super.onDetachedFromWindow()
    }

    /**
     * 形状几何：
     *  - 开启态 rest 形状直接由 RoundedPolygon.star(9, inner=0.8, rounding=0.5) 旋转 -90° 后 normalized 得到：
     *    顶点交替为外峰（半径 1）与内谷（半径 0.8），每角按 CornerRounding(0.5) 计算圆角切割与三次贝塞尔圆弧；
     *    包围盒映射到 [0,1]×[0,1]（与 prism `normalized()` 一致）。
     *  - 关闭态为 normalized 圆（半径 0.5）。中间帧以极坐标径向插值（360 采样）在两者之间连续形变，
     *    因此两端 rest 形状精确，动画中无跳变。
     */
    private object BloomShape {
        private const val SAMPLES = 360
        private const val ARC_SEGMENTS = 14

        private val radial = FloatArray(SAMPLES)
        private var cookieCx = 0.5f
        private var cookieCy = 0.5f

        init {
            buildCookieRadial()
        }

        private fun buildCookieRadial() {
            val count = 18
            val px = FloatArray(count)
            val py = FloatArray(count)
            for (i in 0 until 9) {
                val aOut = Math.toRadians(-90.0 + i * 40.0)
                val aIn = Math.toRadians(-90.0 + i * 40.0 + 20.0)
                px[i * 2] = cos(aOut).toFloat()
                py[i * 2] = sin(aOut).toFloat()
                px[i * 2 + 1] = (0.8 * cos(aIn)).toFloat()
                py[i * 2 + 1] = (0.8 * sin(aIn)).toFloat()
            }
            val radius = 0.5f
            val d1x = FloatArray(count); val d1y = FloatArray(count)
            val d2x = FloatArray(count); val d2y = FloatArray(count)
            val cosA = FloatArray(count)
            val rawCut = FloatArray(count)
            for (i in 0 until count) {
                val prev = (i + count - 1) % count
                val next = (i + 1) % count
                val ax = px[prev] - px[i]; val ay = py[prev] - py[i]
                val bx = px[next] - px[i]; val by = py[next] - py[i]
                val la = hypot(ax, ay); val lb = hypot(bx, by)
                if (la > 0f && lb > 0f) {
                    d1x[i] = ax / la; d1y[i] = ay / la
                    d2x[i] = bx / lb; d2y[i] = by / lb
                    val c = (d1x[i] * d2x[i] + d1y[i] * d2y[i]).coerceIn(-1f, 1f)
                    cosA[i] = c
                    val s = sqrt(1f - c * c)
                    rawCut[i] = if (s > 1e-3f) radius * (c + 1f) / s else 0f
                }
            }
            val cut = FloatArray(count)
            for (i in 0 until count) {
                val prev = (i + count - 1) % count
                val next = (i + 1) % count
                val lp = hypot(px[i] - px[prev], py[i] - py[prev])
                val ln = hypot(px[next] - px[i], py[next] - py[i])
                val sp = rawCut[i] + rawCut[prev]
                val sn = rawCut[i] + rawCut[next]
                val allowP = if (sp > lp && sp > 0f) rawCut[i] * lp / sp else rawCut[i]
                val allowN = if (sn > ln && sn > 0f) rawCut[i] * ln / sn else rawCut[i]
                cut[i] = min(rawCut[i], min(allowP, allowN))
            }
            // 采样圆角弧 + 直边，得到 cookie 轮廓折线（未归一化，外峰半径 1）
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            for (i in 0 until count) {
                val c = cut[i]
                if (rawCut[i] < 1e-5f || c < 1e-5f) {
                    xs.add(px[i]); ys.add(py[i])
                    continue
                }
                val r = radius * c / rawCut[i]
                val q0x = px[i] + d1x[i] * c; val q0y = py[i] + d1y[i] * c
                val q1x = px[i] + d2x[i] * c; val q1y = py[i] + d2y[i] * c
                val phi = acos(cosA[i].toDouble())
                val alpha = Math.PI - phi
                val k = ((4.0 / 3.0) * tan(alpha / 4.0) * r).toFloat()
                val c1x = q0x - d1x[i] * k; val c1y = q0y - d1y[i] * k
                val c2x = q1x - d2x[i] * k; val c2y = q1y - d2y[i] * k
                for (s in 0..ARC_SEGMENTS) {
                    val t = s.toFloat() / ARC_SEGMENTS
                    val u = 1f - t
                    val x = u * u * u * q0x + 3f * u * u * t * c1x + 3f * u * t * t * c2x + t * t * t * q1x
                    val y = u * u * u * q0y + 3f * u * u * t * c1y + 3f * u * t * t * c2y + t * t * t * q1y
                    xs.add(x); ys.add(y)
                }
            }
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in xs.indices) {
                if (xs[i] < minX) minX = xs[i]
                if (xs[i] > maxX) maxX = xs[i]
                if (ys[i] < minY) minY = ys[i]
                if (ys[i] > maxY) maxY = ys[i]
            }
            val side = maxOf(maxX - minX, maxY - minY)
            val offX = (side - (maxX - minX)) / 2f - minX
            val offY = (side - (maxY - minY)) / 2f - minY
            val n = xs.size
            val nx = FloatArray(n); val ny = FloatArray(n)
            for (i in 0 until n) {
                nx[i] = (xs[i] + offX) / side
                ny[i] = (ys[i] + offY) / side
            }
            // 归一化后形状原点（未归一化原点 (0,0)）在 [0,1] 画框中的位置
            cookieCx = offX / side
            cookieCy = offY / side
            // 从形状中心做 360 条射线求外侧交点半径
            for (i in 0 until SAMPLES) {
                val a = 2.0 * Math.PI * i / SAMPLES
                val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
                var best = 0f
                for (j in 0 until n) {
                    val j2 = (j + 1) % n
                    val ex = nx[j2] - nx[j]; val ey = ny[j2] - ny[j]
                    val den = dx * ey - dy * ex
                    if (abs(den) < 1e-9f) continue
                    val ax = nx[j] - cookieCx; val ay = ny[j] - cookieCy
                    val t = (ax * ey - ay * ex) / den
                    val u = (ax * dy - ay * dx) / den
                    if (t > 0f && u >= -0.001f && u <= 1.001f && t > best) best = t
                }
                radial[i] = best
            }
        }

        fun buildPath(progress: Float, path: Path) {
            path.rewind()
            val p = progress
            val cx = 0.5f + (cookieCx - 0.5f) * p
            val cy = 0.5f + (cookieCy - 0.5f) * p
            for (i in 0 until SAMPLES) {
                val r = 0.5f + (radial[i] - 0.5f) * p
                val a = 2.0 * Math.PI * i / SAMPLES
                val x = cx + r * cos(a).toFloat()
                val y = cy + r * sin(a).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
    }

    companion object {
        private const val BLOOM_SPAN_MS = 500f
        private const val DISC_DELAY_MS = 40f
        private const val BLOOM_TOTAL_MS = 540f
        private const val CLOSE_MS = 420f
        private const val CLOSED_SHARE = 0.92f
        private const val COOKIE_SIZE = 1.1f
        private const val DISC_SIZE = 0.66f
        private const val GLYPH_SHARE = 0.26f
        private const val GLYPH_ON_DISC = 0.6f
        private const val DISC_SHADOW = 0x29000000
    }
}
