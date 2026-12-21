package com.toclient.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import java.util.Locale
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/** Precision Radial Telemetry Gauge for Speed Test (Bypass luminous dial & Gaming HUD tachometer). */
class SpeedGaugeView(context: Context) : FrameLayout(context) {

    var palette: ToPalette = ToPalette.Dark
        set(value) {
            field = value
            gamingMode = value == ToPalette.gaming(value.isLight)
            number.setTextColor(value.text)
            unit.setTextColor(if (gamingMode) value.primary else value.textSecondary)
            invalidate()
        }

    var gamingMode: Boolean = palette == ToPalette.gaming(palette.isLight)
        set(value) {
            if (field != value) {
                field = value
                unit.setTextColor(if (value) palette.primary else palette.textSecondary)
                invalidate()
            }
        }

    var mbps: Double? = null
        set(value) {
            field = value?.takeIf { it.isFinite() && it >= 0.0 }
            val small = field != null && field!! > 0.0 && field!! < 1.0
            number.updateValue(
                field?.let { String.format(Locale.US, "%.1f", if (small) it * 1000.0 else it) } ?: "—",
            )
            unit.updateValue(if (small) "Kbps" else "Mbps")
            contentDescription = "${number.text} ${unit.text} · $caption"
            updateTargetFraction()
        }

    var caption: String = "Mbps"
        set(value) {
            field = value
            contentDescription = "${number.text} ${unit.text} · $value"
        }

    var stage: SpeedPulseStage = SpeedPulseStage.READY
        set(value) {
            if (field != value) {
                field = value
                updateTargetFraction()
                transition()
                invalidate()
            }
        }

    var screenActive: Boolean = true
        set(value) {
            field = value
            if (value) transition() else {
                settling?.cancel()
                syncMotion()
            }
        }

    val scale: Double get() = gaugeScale(mbps)

    private val number = context.metricLabel("—", palette.text, 42f, gravityValue = Gravity.CENTER).apply {
        reserve = "9999.9"
        tag = "speed:pulse-value"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val unit = context.metricLabel("Mbps", palette.textSecondary, 12f, Typeface.BOLD, Gravity.CENTER).apply {
        reserve = "Mbps"
        tag = "speed:pulse-unit"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arcRect = RectF()
    private val wavePath = Path()

    private var clock = 0f
    private var energy = 0f
    private var outward = 0f
    private var displayFraction = 0f
    private var targetFraction = 0f
    private var lastFrame = 0L
    private var flow: ValueAnimator? = null
    private var settling: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        addView(number)
        addView(unit)
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = resolveSize(context.dp(300), w)
        val height = resolveSize(context.dp(236), h)
        setMeasuredDimension(width, height)
        number.measure(
            MeasureSpec.makeMeasureSpec((width * 0.56f).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(context.dp(56), MeasureSpec.EXACTLY),
        )
        unit.measure(
            MeasureSpec.makeMeasureSpec((width * 0.44f).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(context.dp(20), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cx = width / 2
        val cy = (height * 0.49f).toInt()
        val numTop = cy - number.measuredHeight / 2 - context.dp(6)
        number.layout(cx - number.measuredWidth / 2, numTop, cx + number.measuredWidth / 2, numTop + number.measuredHeight)
        val unitTop = numTop + number.measuredHeight - context.dp(2)
        unit.layout(cx - unit.measuredWidth / 2, unitTop, cx + unit.measuredWidth / 2, unitTop + unit.measuredHeight)
    }

    private fun updateTargetFraction() {
        val v = mbps
        targetFraction = if (v == null || v <= 0.0) {
            when (stage) {
                SpeedPulseStage.PREPARING -> 0.10f
                SpeedPulseStage.PING -> 0.18f
                SpeedPulseStage.FINALIZING -> 0.94f
                else -> 0f
            }
        } else {
            // Logarithmic curve: 1 Mbps -> ~0.18, 10 Mbps -> ~0.42, 50 Mbps -> ~0.68, 200+ Mbps -> ~0.90..1.0
            (log10(1.0 + v) / log10(1.0 + 360.0)).toFloat().coerceIn(0.06f, 1.0f)
        }
        if (!visibleMotion()) {
            displayFraction = targetFraction
        }
    }

    private fun live() = stage.step in 0..4

    private fun visibleMotion() =
        screenActive && isAttachedToWindow && isShown && windowVisibility == VISIBLE && PresentationMotion.enabled(context)

    private fun transition() {
        settling?.cancel()
        val target = when {
            stage == SpeedPulseStage.DOWNLOAD || stage == SpeedPulseStage.UPLOAD -> 1f
            live() -> 0.55f
            stage == SpeedPulseStage.DONE -> 0.72f
            else -> 0.15f
        }
        val targetOutward = if (stage == SpeedPulseStage.UPLOAD) 1f else 0f
        if (!visibleMotion()) {
            energy = target
            outward = targetOutward
            displayFraction = targetFraction
            syncMotion()
            return
        }
        val from = energy
        val fromOutward = outward
        val fromFraction = displayFraction
        settling = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = PathInterpolator(0.22f, 0f, 0.2f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                energy = from + (target - from) * f
                outward = fromOutward + (targetOutward - fromOutward) * f
                if (!live()) {
                    displayFraction = fromFraction + (targetFraction - fromFraction) * f
                }
                invalidate()
            }
            start()
        }
        syncMotion()
    }

    private fun syncMotion() {
        val run = visibleMotion() && live()
        if (!run) {
            flow?.cancel()
            flow = null
            invalidate()
            return
        }
        if (flow != null) return
        flow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (!visibleMotion()) {
                    cancel()
                    flow = null
                    return@addUpdateListener
                }
                clock = it.animatedValue as Float
                displayFraction += (targetFraction - displayFraction) * 0.18f
                val now = SystemClock.uptimeMillis()
                if (now - lastFrame >= 32) {
                    lastFrame = now
                    invalidate()
                }
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        transition()
    }

    override fun onDetachedFromWindow() {
        flow?.cancel()
        flow = null
        settling?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        if (v == VISIBLE && isAttachedToWindow) transition() else {
            settling?.cancel()
            syncMotion()
        }
    }

    override fun onVisibilityChanged(changedView: View, v: Int) {
        super.onVisibilityChanged(changedView, v)
        if (v == VISIBLE && isAttachedToWindow) transition() else {
            settling?.cancel()
            syncMotion()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val w = width.toFloat()
        val h = height.toFloat()
        val d = resources.displayMetrics.density
        val cx = w * 0.50f
        val cy = h * 0.50f
        val dialRadius = min(w * 0.42f, h * 0.44f)
        val startAngle = 140f
        val totalSweep = 260f

        val activeAccent = when (stage) {
            SpeedPulseStage.ERROR -> palette.error
            SpeedPulseStage.UPLOAD -> if (gamingMode) palette.secondary else palette.secondary
            else -> palette.primary
        }

        // 1. Gaming mode subtle tactical viewport corner brackets
        if (gamingMode) {
            val bx = dialRadius + d * 14f
            val by = dialRadius + d * 6f
            val corner = d * 12f
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.SQUARE
            paint.strokeWidth = d * 1.4f
            paint.color = activeAccent
            paint.alpha = 145
            val left = (cx - bx).coerceAtLeast(d * 6f)
            val right = (cx + bx).coerceAtMost(w - d * 6f)
            val top = (cy - by).coerceAtLeast(d * 6f)
            val bottom = (cy + by).coerceAtMost(h - d * 6f)
            canvas.drawLine(left, top + corner, left, top, paint)
            canvas.drawLine(left, top, left + corner, top, paint)
            canvas.drawLine(right - corner, top, right, top, paint)
            canvas.drawLine(right, top, right, top + corner, paint)
            canvas.drawLine(left, bottom - corner, left, bottom, paint)
            canvas.drawLine(left, bottom, left + corner, bottom, paint)
            canvas.drawLine(right - corner, bottom, right, bottom, paint)
            canvas.drawLine(right, bottom, right, bottom - corner, paint)
            paint.alpha = 255
        }

        // 2. Inner radial dial ambiance
        paint.style = Paint.Style.FILL
        paint.color = activeAccent
        paint.alpha = if (gamingMode) (if (live()) 20 else 10) else (if (live()) 24 else 14)
        canvas.drawCircle(cx, cy, dialRadius * 0.80f, paint)
        paint.alpha = 255

        // Inner dashed calibration ring
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d * 0.9f
        paint.color = palette.lineStrong
        paint.alpha = if (gamingMode) 95 else 75
        canvas.drawCircle(cx, cy, dialRadius * 0.72f, paint)

        // 3. Outer precision calibrated tick ring (40 segments across 260 degrees)
        val tickCount = 40
        val frac = displayFraction.coerceIn(0f, 1f)
        paint.strokeCap = if (gamingMode) Paint.Cap.SQUARE else Paint.Cap.ROUND
        for (i in 0..tickCount) {
            val t = i.toFloat() / tickCount
            val deg = startAngle + totalSweep * t
            val rad = Math.toRadians(deg.toDouble())
            val major = i % 5 == 0
            val inner = dialRadius - d * (if (major) 9f else 5f)
            val outer = dialRadius + d * (if (major) 2f else 0f)
            val lit = t <= frac + 0.002f && (frac > 0.01f || stage == SpeedPulseStage.DONE)
            val redline = gamingMode && t >= 0.76f
            paint.strokeWidth = d * (if (major) 1.7f else 1.0f)
            paint.color = when {
                lit -> activeAccent
                redline -> palette.error
                else -> palette.lineStrong
            }
            paint.alpha = when {
                lit -> 240
                redline -> 115
                major -> 125
                else -> 65
            }
            canvas.drawLine(
                cx + inner * cos(rad).toFloat(),
                cy + inner * sin(rad).toFloat(),
                cx + outer * cos(rad).toFloat(),
                cy + outer * sin(rad).toFloat(),
                paint,
            )
        }
        paint.alpha = 255

        // 4. Main Arc Track
        val arcR = dialRadius - d * 15f
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = if (gamingMode) Paint.Cap.BUTT else Paint.Cap.ROUND
        paint.strokeWidth = d * (if (gamingMode) 8.5f else 9.5f)
        paint.color = palette.glassStrong
        paint.alpha = if (palette.isLight) 200 else 235
        canvas.drawArc(arcRect, startAngle, totalSweep, false, paint)

        paint.strokeWidth = d * 1f
        paint.color = palette.lineStrong
        paint.alpha = 110
        canvas.drawArc(arcRect, startAngle, totalSweep, false, paint)

        // 5. Active Energy Sweep Arc (glow + crisp core)
        val sweep = totalSweep * frac
        if (sweep > 1f) {
            paint.strokeCap = if (gamingMode) Paint.Cap.BUTT else Paint.Cap.ROUND
            paint.strokeWidth = d * 15f
            paint.color = activeAccent
            paint.alpha = if (gamingMode) 48 else 42
            canvas.drawArc(arcRect, startAngle, sweep, false, paint)

            paint.strokeWidth = d * (if (gamingMode) 8.5f else 9.5f)
            paint.color = activeAccent
            paint.alpha = 245
            canvas.drawArc(arcRect, startAngle, sweep, false, paint)

            // Tip marker dot / needle pip
            val tipRad = Math.toRadians((startAngle + sweep).toDouble())
            val tipX = cx + arcR * cos(tipRad).toFloat()
            val tipY = cy + arcR * sin(tipRad).toFloat()
            paint.style = Paint.Style.FILL
            paint.color = palette.text
            paint.alpha = 255
            canvas.drawCircle(tipX, tipY, d * 3.4f, paint)
        } else if (stage == SpeedPulseStage.READY) {
            // Subtle idle ready indicator arc on top so it never looks dead/empty
            paint.strokeCap = if (gamingMode) Paint.Cap.BUTT else Paint.Cap.ROUND
            paint.strokeWidth = d * 4f
            paint.color = activeAccent
            paint.alpha = 85
            canvas.drawArc(arcRect, 240f, 60f, false, paint)
        }

        // 6. Scanner sweep during Preparing / Ping / Finalizing
        if (stage == SpeedPulseStage.PREPARING || stage == SpeedPulseStage.PING || stage == SpeedPulseStage.FINALIZING) {
            val scanStart = startAngle + ((clock * 2f) % 1f) * (totalSweep - 52f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = d * 5f
            paint.color = activeAccent
            paint.alpha = 215
            canvas.drawArc(arcRect, scanStart, 48f, false, paint)
        }

        // 7. Live Micro Telemetry Waveform inside the bottom throat of the dial
        val waveW = dialRadius * 1.05f
        val waveBaseY = cy + dialRadius * 0.64f
        val waveLeft = cx - waveW * 0.5f
        val amp = d * (if (live()) (4.5f + 4.5f * energy) else 1.8f)
        wavePath.reset()
        val steps = 36
        val direction = 1f - 2f * outward
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = waveLeft + waveW * t
            val env = sin(Math.PI * t).toFloat()
            val sig = if (live()) {
                sin((t * 14f - clock * 12f * direction).toDouble()).toFloat() *
                    (if (gamingMode) kotlin.math.abs(cos((t * 9f + clock * 6f * direction).toDouble())).toFloat() else 1f)
            } else {
                0f
            }
            val y = waveBaseY - sig * amp * env
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = d * (if (gamingMode) 1.6f else 1.4f)
        paint.color = activeAccent
        paint.alpha = if (live()) 205 else 65
        canvas.drawPath(wavePath, paint)
        paint.alpha = 255
    }
}

fun gaugeScale(value: Double?): Double {
    val valid = value?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
    var scale = 10.0
    while (scale < valid && scale < 1e12) scale *= 10
    return maxOf(scale, valid)
}
