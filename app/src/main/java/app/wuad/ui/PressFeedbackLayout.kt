package app.wuad.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import com.google.android.material.R as MR
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * FlClash / prism_ui `PressSurface(PressLook.ink)` 的 Android 近似实现：
 * - 按下 150ms 后（列表滚动容器内的 reveal 延迟）以 `onSurface` 10% 墨迹淡入 200ms linear、松手 200ms linear 淡出；
 *   快速点击不会留下墨迹，仅触发触点的 Sparkle 粒子并执行点击。
 * - Android 上从触点迸出 12 粒短促 Sparkle（617ms，非严格 shader 对齐：半径按 fastOutSlowIn 增至 75% 后保持；
 *   alpha 13% 淡入 / 保持至 40% / 60% 淡出）。
 * - 不缩放、不用水波纹；抬起时 HapticFeedback(VIRTUAL_KEY) + performClick()。
 * - 子 View（如延迟文字）自行消费触摸时不会点亮整张卡片；滑动超出 touchSlop 或收到 CANCEL 会取消按压。
 */
class PressFeedbackLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    companion object {
        private const val PRESS_REVEAL_DELAY_MS = 150L
        private const val INK_FADE_MS = 200L
        private const val SPARKLE_DURATION_MS = 617L
        private const val SPARKLE_COUNT = 12
        private const val INK_ALPHA = 0.10f
        private const val CORNER_RADIUS_DP = 22f
        private const val TWO_PI = 6.2831855f
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val cornerRadius = CORNER_RADIUS_DP * density

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()
    private val clipRect = RectF()
    private var inkColor = Color.GRAY
    private var sparkleColor = Color.GRAY

    // 触摸 / 按压态
    private var pointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var pressing = false
    private var revealed = false
    private var inkAlpha = 0f
    private var inkAnimator: ValueAnimator? = null

    // Sparkle 粒层（固定长度数组，避免按下时分配）
    private var sparkleActive = false
    private var sparkleT = 0f
    private var originX = 0f
    private var originY = 0f
    private var sparkleAnimator: ValueAnimator? = null
    private val pAngle = FloatArray(SPARKLE_COUNT)
    private val pDist = FloatArray(SPARKLE_COUNT)
    private val pSize = FloatArray(SPARKLE_COUNT)
    private val pKind = IntArray(SPARKLE_COUNT)
    private val sparkleRandom = Random(System.nanoTime())
    private val sparkleCurve = PathInterpolator(0.4f, 0f, 0.2f, 1f) // fastOutSlowIn

    private val revealRunnable = Runnable {
        if (!pressing || revealed) return@Runnable
        revealed = true
        fadeInInk()
        startSparkles(downX, downY)
    }

    init {
        resolveColors()
    }

    private fun resolveColors() {
        inkColor = context.themeColor(MR.attr.colorOnSurface)
        sparkleColor = inkColor
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resolveColors()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        resolveColors()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clipPath.reset()
        clipRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.addRoundRect(clipRect, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(revealRunnable)
        inkAnimator?.cancel()
        inkAnimator = null
        sparkleAnimator?.cancel()
        sparkleAnimator = null
        pressing = false
        revealed = false
        pointerId = -1
        inkAlpha = 0f
        sparkleActive = false
        super.onDetachedFromWindow()
    }

    // ---------- 触摸 ----------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                pressing = true
                revealed = false
                removeCallbacks(revealRunnable)
                postDelayed(revealRunnable, PRESS_REVEAL_DELAY_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressing) return true
                val idx = event.findPointerIndex(pointerId)
                if (idx >= 0) {
                    val dx = event.getX(idx) - downX
                    val dy = event.getY(idx) - downY
                    if (hypot(dx, dy) > touchSlop) cancelPress()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (pressing) {
                    removeCallbacks(revealRunnable)
                    val quick = !revealed
                    pressing = false
                    revealed = false
                    if (quick) {
                        // 快速点击：Flutter tap recognizer 在抬起时触发 onTapDown → sparkle + 墨迹淡入，随即淡出。
                        fadeInInk()
                        startSparkles(downX, downY)
                    }
                    releaseInk()
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    performClick()
                }
                pointerId = -1
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelPress() {
        removeCallbacks(revealRunnable)
        if (!pressing) return
        pressing = false
        revealed = false
        pointerId = -1
        releaseInk()
    }

    // ---------- 墨迹 ----------

    private fun fadeInInk() = animateInkTo(1f)

    private fun releaseInk() = animateInkTo(0f)

    private fun animateInkTo(target: Float) {
        inkAnimator?.cancel()
        if (inkAlpha == target) return
        val anim = ValueAnimator.ofFloat(inkAlpha, target)
        anim.duration = INK_FADE_MS
        anim.interpolator = LinearInterpolator()
        anim.addUpdateListener { v ->
            inkAlpha = v.animatedValue as Float
            invalidate()
        }
        inkAnimator = anim
        anim.start()
    }

    // ---------- Sparkle ----------

    private fun startSparkles(x: Float, y: Float) {
        if (!isAttachedToWindow || width == 0 || height == 0) return
        originX = x.coerceIn(0f, width.toFloat())
        originY = y.coerceIn(0f, height.toFloat())
        for (i in 0 until SPARKLE_COUNT) {
            pAngle[i] = sparkleRandom.nextFloat() * TWO_PI
            pDist[i] = 0.25f + sparkleRandom.nextFloat() * 0.75f
            pSize[i] = (1.1f + sparkleRandom.nextFloat() * 1.9f) * density
            pKind[i] = if (i < 4) 1 else 0
        }
        sparkleT = 0f
        sparkleActive = true
        sparkleAnimator?.cancel()
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = SPARKLE_DURATION_MS
        anim.interpolator = LinearInterpolator()
        anim.addUpdateListener { v ->
            val t = v.animatedValue as Float
            sparkleT = t
            if (t >= 1f) sparkleActive = false
            invalidate()
        }
        sparkleAnimator = anim
        anim.start()
    }

    // ---------- 绘制 ----------

    override fun dispatchDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val hasInk = inkAlpha > 0.001f && w > 0f && h > 0f
        val hasSparkle = sparkleActive && w > 0f && h > 0f
        if (!hasInk && !hasSparkle) {
            super.dispatchDraw(canvas)
            return
        }
        val save = canvas.save()
        canvas.clipPath(clipPath)
        // 墨迹画在内容之下（与 Flutter Material ink 层一致，不压暗文字），Sparkle 画在最上层。
        if (hasInk) {
            inkPaint.color = inkColor
            inkPaint.alpha = (INK_ALPHA * inkAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, inkPaint)
        }
        super.dispatchDraw(canvas)
        if (hasSparkle) drawSparkles(canvas, w, h)
        canvas.restoreToCount(save)
    }

    private fun drawSparkles(canvas: Canvas, w: Float, h: Float) {
        val t = sparkleT.coerceIn(0f, 1f)
        // 半径 fastOutSlowIn 增长到 75%，之后保持；alpha 13% 淡入 / 40% 前保持 / 60% 淡出。
        val grow = sparkleCurve.getInterpolation(min(1f, t / 0.75f))
        val env = when {
            t < 0.13f -> t / 0.13f
            t < 0.40f -> 1f
            else -> ((1f - t) / 0.60f).coerceAtLeast(0f)
        }
        if (env <= 0.001f) return
        val maxR = (if (w > h) w else h) * 0.55f
        val alpha = (env * 0.55f * 255f).toInt().coerceIn(0, 255)
        dotPaint.color = sparkleColor
        rayPaint.color = sparkleColor
        dotPaint.alpha = alpha
        rayPaint.alpha = (alpha * 0.9f).toInt().coerceIn(0, 255)
        for (i in 0 until SPARKLE_COUNT) {
            val r = maxR * grow * pDist[i]
            val px = originX + cos(pAngle[i]) * r
            val py = originY + sin(pAngle[i]) * r
            val size = pSize[i]
            if (pKind[i] == 1) {
                val len = size * 2.6f
                canvas.drawLine(px - len, py, px + len, py, rayPaint)
                canvas.drawLine(px, py - len, px, py + len, rayPaint)
                canvas.drawCircle(px, py, size * 0.55f, dotPaint)
            } else {
                canvas.drawCircle(px, py, size, dotPaint)
            }
        }
    }
}
