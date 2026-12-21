package com.toclient.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout

/** Sleek five-step telemetry rail supporting both Bypass glass pills and Gaming HUD segments. */
class SpeedStagesView(context: Context) : LinearLayout(context) {

    var palette: ToPalette = ToPalette.Dark
        set(value) {
            field = value
            gamingMode = value == ToPalette.gaming(value.isLight)
            updateLabels()
            invalidate()
        }

    var gamingMode: Boolean = palette == ToPalette.gaming(palette.isLight)
        set(value) {
            if (field != value) {
                field = value
                updateLabels()
                invalidate()
            }
        }

    var labels: List<String> = listOf("Preparing", "Ping", "Download", "Upload", "Finalizing")
        set(value) {
            require(value.size == 5)
            field = value
            updateLabels()
        }

    var stage: SpeedPulseStage = SpeedPulseStage.READY
        set(value) {
            field = value
            updateLabels()
            sync()
            invalidate()
        }

    var screenActive = true
        set(value) {
            field = value
            sync()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val trackRect = RectF()
    private val texts = List(5) {
        context.metricLabel("", palette.muted, 10f, android.graphics.Typeface.BOLD, Gravity.CENTER).apply {
            reserve = "Preparing"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    private var phase = 0f
    private var lastFrame = 0L
    private var animator: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        orientation = HORIZONTAL
        setPadding(0, 0, 0, context.dp(14))
        texts.forEach { addView(it, LayoutParams(0, context.dp(26), 1f)) }
        updateLabels()
    }

    private fun updateLabels() {
        if (texts.size != 5) return
        texts.forEachIndexed { i, t ->
            t.updateValue(labels[i])
            t.setTextColor(
                when {
                    i == stage.step -> palette.primary
                    i < stage.step -> palette.text
                    else -> palette.muted
                },
            )
        }
        contentDescription = labels.getOrNull(stage.step) ?: stage.name
    }

    private fun sync() {
        val run = screenActive && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            stage.step in 0..4 && PresentationMotion.enabled(context)
        if (!run) {
            animator?.cancel()
            animator = null
            return
        }
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (!PresentationMotion.enabled(context)) {
                    cancel()
                    animator = null
                    invalidate()
                    return@addUpdateListener
                }
                phase = it.animatedValue as Float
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
        sync()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        sync()
    }

    override fun onVisibilityChanged(changedView: View, v: Int) {
        super.onVisibilityChanged(changedView, v)
        sync()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val d = resources.displayMetrics.density
        val barH = d * (if (gamingMode) 3.2f else 3.6f)
        val corner = if (gamingMode) d * 1.5f else barH * 0.5f
        val y = height - context.dp(7).toFloat()

        texts.forEachIndexed { i, t ->
            val left = (t.left + context.dp(4)).toFloat()
            val right = (t.right - context.dp(4)).toFloat()
            if (right <= left) return@forEachIndexed
            trackRect.set(left, y - barH * 0.5f, right, y + barH * 0.5f)
            paint.style = Paint.Style.FILL
            when {
                i < stage.step -> {
                    paint.color = palette.primary
                    paint.alpha = 200
                    c.drawRoundRect(trackRect, corner, corner, paint)
                }
                i == stage.step -> {
                    paint.color = palette.primary
                    paint.alpha = 80
                    c.drawRoundRect(trackRect, corner, corner, paint)
                    val pos = if (PresentationMotion.enabled(context)) phase else 0.5f
                    val f = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f - pos else pos
                    val x = left + (right - left) * f
                    val segHalf = context.dp(11).toFloat()
                    trackRect.set(
                        (x - segHalf).coerceAtLeast(left),
                        y - barH * 0.65f,
                        (x + segHalf).coerceAtMost(right),
                        y + barH * 0.65f,
                    )
                    paint.color = palette.primary
                    paint.alpha = 250
                    c.drawRoundRect(trackRect, corner, corner, paint)
                }
                else -> {
                    paint.color = palette.lineStrong
                    paint.alpha = 80
                    c.drawRoundRect(trackRect, corner, corner, paint)
                }
            }
        }
        paint.alpha = 255
    }
}
