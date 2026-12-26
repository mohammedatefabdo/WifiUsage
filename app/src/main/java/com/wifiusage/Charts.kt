package com.wifiusage

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import java.time.LocalDate
import kotlin.math.min

/** Animated circular usage gauge designed for the hero dashboard card. */
class CircularGaugeView(ctx: Context) : View(ctx) {
    private var targetProgress = 0f
    private var currentProgress = 0f
    private var centerMain = "0%"
    private var centerSub = ""
    private var centerBottom = ""
    private var animator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#3DFFFFFF")
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F2FE")
        textAlign = Paint.Align.CENTER
    }
    private val bottomTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3E5FC")
        textAlign = Paint.Align.CENTER
    }
    private val oval = RectF()

    fun setState(progress: Float, main: String, sub: String, bottom: String, animate: Boolean = true) {
        val clamped = progress.coerceIn(0f, 1f)
        centerMain = main
        centerSub = sub
        centerBottom = bottom
        animator?.cancel()
        if (animate) {
            animator = ValueAnimator.ofFloat(currentProgress, clamped).apply {
                duration = 700
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    currentProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            currentProgress = clamped
            invalidate()
        }
        targetProgress = clamped
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        if (size <= 4f) return
        val stroke = size * 0.095f
        val pad = stroke * 0.7f
        val left = (w - size) / 2f + pad
        val top = (h - size) / 2f + pad
        oval.set(left, top, left + size - pad * 2f, top + size - pad * 2f)

        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke

        val colors = when {
            targetProgress >= 0.95f -> intArrayOf(Color.parseColor("#FB923C"), Color.parseColor("#EF4444"))
            targetProgress >= 0.80f -> intArrayOf(Color.parseColor("#FDE047"), Color.parseColor("#F59E0B"))
            else -> intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#BAE6FD"))
        }
        arcPaint.shader = SweepGradient(oval.centerX(), oval.centerY(), colors, null).apply {
            val m = Matrix()
            m.postRotate(-90f, oval.centerX(), oval.centerY())
            setLocalMatrix(m)
        }

        // Subtle full track + animated active arc starting at 12 o'clock
        canvas.drawArc(oval, 0f, 360f, false, trackPaint)
        val sweep = currentProgress * 360f
        if (sweep > 0.5f) {
            canvas.drawArc(oval, -90f, sweep, false, arcPaint)
        }

        val cx = oval.centerX()
        val cy = oval.centerY()
        mainTextPaint.textSize = size * 0.20f
        subTextPaint.textSize = size * 0.095f
        bottomTextPaint.textSize = size * 0.080f

        if (centerBottom.isEmpty()) {
            canvas.drawText(centerMain, cx, cy + mainTextPaint.textSize * 0.20f, mainTextPaint)
            if (centerSub.isNotEmpty()) {
                canvas.drawText(centerSub, cx, cy + mainTextPaint.textSize * 0.20f + subTextPaint.textSize * 1.45f, subTextPaint)
            }
        } else {
            canvas.drawText(centerMain, cx, cy - size * 0.02f, mainTextPaint)
            canvas.drawText(centerSub, cx, cy + size * 0.12f, subTextPaint)
            canvas.drawText(centerBottom, cx, cy + size * 0.235f, bottomTextPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}

data class BarPoint(val date: LocalDate, val label: String, val value: Long)

/** Interactive rounded gradient bar chart supporting 7-day and 30-day usage history. */
class BarChartView(ctx: Context, private val p: Palette) : View(ctx) {
    private var points: List<BarPoint> = emptyList()
    private var selectedIndex: Int = -1
    var onBarSelected: ((BarPoint) -> Unit)? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.border
        strokeWidth = Ui.dpf(ctx, 1f)
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.track
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = Ui.dpf(ctx, 11f)
        color = p.textSecondary
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = Ui.dpf(ctx, 10.5f)
        typeface = Typeface.DEFAULT_BOLD
        color = p.primary
    }
    private val rect = RectF()
    private val barCenters = ArrayList<Float>()
    private var animFraction = 1f
    private var animator: ValueAnimator? = null

    fun setData(items: List<BarPoint>, selectIdx: Int = items.lastIndex, animate: Boolean = true) {
        points = items
        selectedIndex = selectIdx.coerceIn(-1, items.lastIndex)
        animator?.cancel()
        if (animate && items.isNotEmpty()) {
            animator = ValueAnimator.ofFloat(0.15f, 1f).apply {
                duration = 480
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    animFraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animFraction = 1f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || points.isEmpty()) return

        val topPad = Ui.dpf(context, 24f)
        val bottomPad = Ui.dpf(context, 28f)
        val sidePad = Ui.dpf(context, 8f)
        val chartH = (height - topPad - bottomPad).coerceAtLeast(10f)
        val chartW = (width - sidePad * 2f).coerceAtLeast(10f)
        val baseline = topPad + chartH

        // Subtle horizontal gridlines
        canvas.drawLine(sidePad, topPad, width - sidePad, topPad, gridPaint)
        canvas.drawLine(sidePad, topPad + chartH * 0.5f, width - sidePad, topPad + chartH * 0.5f, gridPaint)
        canvas.drawLine(sidePad, baseline, width - sidePad, baseline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = p.border
            strokeWidth = Ui.dpf(context, 1f)
        })

        val maxVal = points.maxOf { it.value }.coerceAtLeast(1L).toFloat()
        val n = points.size
        val slotW = chartW / n
        val barW = if (n <= 8) min(slotW * 0.52f, Ui.dpf(context, 26f)) else (slotW * 0.62f).coerceAtLeast(Ui.dpf(context, 4f))
        val corner = barW / 2f
        val showEvery = when {
            n <= 8 -> 1
            n <= 15 -> 2
            else -> 5
        }

        barCenters.clear()
        for (i in points.indices) {
            val pt = points[i]
            val cx = sidePad + slotW * i + slotW / 2f
            barCenters.add(cx)

            val isSelected = i == selectedIndex
            // Background subtle track for compact charts
            if (n <= 10) {
                rect.set(cx - barW / 2f, topPad, cx + barW / 2f, baseline)
                canvas.drawRoundRect(rect, corner, corner, trackPaint)
            }

            val ratio = (pt.value.toFloat() / maxVal) * animFraction
            val barH = if (pt.value > 0L) (ratio * chartH).coerceAtLeast(Ui.dpf(context, 5f)) else Ui.dpf(context, 2f)
            val top = baseline - barH
            rect.set(cx - barW / 2f, top, cx + barW / 2f, baseline)

            if (pt.value > 0L) {
                barPaint.shader = if (isSelected) {
                    LinearGradient(cx, top, cx, baseline, p.cyan, p.primaryDeep, Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(
                        cx, top, cx, baseline,
                        if (p.isDark) Color.parseColor("#38BDF8") else Color.parseColor("#60A5FA"),
                        if (p.isDark) Color.parseColor("#1D4ED8") else Color.parseColor("#2563EB"),
                        Shader.TileMode.CLAMP
                    )
                }
                barPaint.alpha = if (isSelected) 255 else 160
            } else {
                barPaint.shader = null
                barPaint.color = p.border
                barPaint.alpha = 255
            }
            canvas.drawRoundRect(rect, corner, corner, barPaint)

            if (isSelected && pt.value > 0L) {
                valuePaint.color = p.primary
                canvas.drawText(Format.bytesPlain(pt.value), cx, (top - Ui.dpf(context, 7f)).coerceAtLeast(Ui.dpf(context, 12f)), valuePaint)
            }

            if (i % showEvery == 0 || i == points.lastIndex) {
                labelPaint.color = if (isSelected) p.primary else p.textSecondary
                labelPaint.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                canvas.drawText(pt.label, cx, height - Ui.dpf(context, 8f), labelPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP && points.isNotEmpty() && barCenters.isNotEmpty()) {
            var best = 0
            var bestDist = Float.MAX_VALUE
            for (i in barCenters.indices) {
                val d = kotlin.math.abs(event.x - barCenters[i])
                if (d < bestDist) {
                    bestDist = d
                    best = i
                }
            }
            selectedIndex = best
            invalidate()
            onBarSelected?.invoke(points[best])
            performClick()
            return true
        }
        return event.action == MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}

/** Smooth rounded pill horizontal progress bar. */
class GradientBarView(ctx: Context, private val trackColor: Int, private val startColor: Int, private val endColor: Int) : View(ctx) {
    private var progress = 0f
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, trackPaint)
        if (progress > 0.005f) {
            val fw = (w * progress).coerceAtLeast(h)
            rect.set(0f, 0f, fw, h)
            fillPaint.shader = LinearGradient(0f, 0f, fw, 0f, startColor, endColor, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, r, r, fillPaint)
        }
    }
}

/** Small pulsing live status indicator dot. */
class LiveDotView(ctx: Context, private val dotColor: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pulse = 0f
    private var animator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy)
        paint.color = dotColor
        paint.alpha = ((1f - pulse) * 90).toInt()
        canvas.drawCircle(cx, cy, maxR * (0.45f + pulse * 0.55f), paint)
        paint.alpha = 255
        canvas.drawCircle(cx, cy, maxR * 0.44f, paint)
    }
}

/** Clean 4-bar signal indicator matching Wi-Fi RSSI level. */
class SignalBarsView(ctx: Context, private val activeColor: Int, private val inactiveColor: Int) : View(ctx) {
    private var level = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setLevel(lvl: Int) {
        level = lvl.coerceIn(0, 4)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = w * 0.10f
        val barW = (w - gap * 3f) / 4f
        for (i in 0 until 4) {
            val barH = h * (0.32f + i * 0.22f)
            val x = i * (barW + gap)
            rect.set(x, h - barH, x + barW, h)
            paint.color = if (i < level) activeColor else inactiveColor
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
    }
}

/** Crisp custom Canvas vector icons for bottom navigation tabs. */
class NavIconView(ctx: Context, private val kind: Int) : View(ctx) {
    companion object {
        const val HOME = 0
        const val APPS = 1
        const val NETWORKS = 2
        const val SETTINGS = 3
    }

    private var tint = Color.GRAY
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val rect = RectF()

    fun setTint(color: Int) {
        tint = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val sw = s * 0.085f
        strokePaint.strokeWidth = sw
        strokePaint.color = tint
        fillPaint.color = tint

        when (kind) {
            HOME -> {
                path.reset()
                path.moveTo(cx - s * 0.34f, cy - s * 0.02f)
                path.lineTo(cx, cy - s * 0.32f)
                path.lineTo(cx + s * 0.34f, cy - s * 0.02f)
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(cx - s * 0.25f, cy - s * 0.05f)
                path.lineTo(cx - s * 0.25f, cy + s * 0.30f)
                path.lineTo(cx + s * 0.25f, cy + s * 0.30f)
                path.lineTo(cx + s * 0.25f, cy - s * 0.05f)
                canvas.drawPath(path, strokePaint)
                rect.set(cx - s * 0.08f, cy + s * 0.09f, cx + s * 0.08f, cy + s * 0.30f)
                canvas.drawRoundRect(rect, s * 0.04f, s * 0.04f, strokePaint)
            }
            APPS -> {
                val cell = s * 0.24f
                val gap = s * 0.12f
                val ox = cx - cell - gap / 2f
                val oy = cy - cell - gap / 2f
                for (r in 0..1) for (c in 0..1) {
                    val x = ox + c * (cell + gap)
                    val y = oy + r * (cell + gap)
                    rect.set(x, y, x + cell, y + cell)
                    canvas.drawRoundRect(rect, s * 0.06f, s * 0.06f, strokePaint)
                }
            }
            NETWORKS -> {
                rect.set(cx - s * 0.38f, cy - s * 0.16f, cx + s * 0.38f, cy + s * 0.60f)
                canvas.drawArc(rect, -138f, 96f, false, strokePaint)
                rect.set(cx - s * 0.22f, cy + s * 0.00f, cx + s * 0.22f, cy + s * 0.44f)
                canvas.drawArc(rect, -138f, 96f, false, strokePaint)
                canvas.drawCircle(cx, cy + s * 0.24f, s * 0.06f, fillPaint)
            }
            SETTINGS -> {
                canvas.drawCircle(cx, cy, s * 0.14f, strokePaint)
                for (i in 0 until 8) {
                    val a = Math.toRadians((i * 45).toDouble())
                    val x1 = cx + (Math.cos(a) * s * 0.21f).toFloat()
                    val y1 = cy + (Math.sin(a) * s * 0.21f).toFloat()
                    val x2 = cx + (Math.cos(a) * s * 0.32f).toFloat()
                    val y2 = cy + (Math.sin(a) * s * 0.32f).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, strokePaint)
                }
            }
        }
    }
}
