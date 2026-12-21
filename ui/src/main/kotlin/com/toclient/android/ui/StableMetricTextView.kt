package com.toclient.android.ui

import android.content.Context
import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextDirectionHeuristics
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** Stable numeric viewport. Real text remains available to accessibility/copy/tests. */
class StableMetricTextView(context: Context) : TextView(context) {
    var visibleLines: Int = 1
    var reserve: String = "99999.99 GB/s"
    private var updating = false
    private var cached: StaticLayout? = null
    private var cachedKey: String? = null
    init { fontFeatureSettings = "tnum" }

    fun updateValue(value: CharSequence) {
        if (text.toString() == value.toString() && foregroundStyles(text) == foregroundStyles(value)) return
        animate().cancel(); alpha = 1f
        updating = true
        try { text = value } finally { updating = false }
        cachedKey = null
        invalidate()
    }
    override fun requestLayout() {
        if (!updating || !isLaidOut) super.requestLayout()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetricsInt
        val h = (fm.bottom - fm.top) * visibleLines + compoundPaddingTop + compoundPaddingBottom
        val w = paint.measureText(reserve).toInt() + compoundPaddingLeft + compoundPaddingRight
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }
    private fun foregroundStyles(value: CharSequence): String =
        (value as? android.text.Spanned)?.let { styled ->
            styled.getSpans(0, styled.length, android.text.style.ForegroundColorSpan::class.java).joinToString {
                "${styled.getSpanStart(it)}:${styled.getSpanEnd(it)}:${it.foregroundColor}"
            }
        }.orEmpty()

    override fun onDraw(canvas: Canvas) {
        val available = width - compoundPaddingLeft - compoundPaddingRight
        if (available <= 0) return
        val value = text
        val key = "$available/$value/${foregroundStyles(value)}/$textSize/$currentTextColor/$gravity/$layoutDirection/${paint.typeface}/$visibleLines"
        if (cachedKey != key) {
            val p = TextPaint(paint).apply { color = currentTextColor }
            if (visibleLines == 1) {
                val size = p.measureText(value.toString())
                if (size > available) p.textSize *= available / size
            }
            val absolute = Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
            val alignment = when (absolute) {
                Gravity.CENTER_HORIZONTAL -> Layout.Alignment.ALIGN_CENTER
                Gravity.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            fun build() = StaticLayout.Builder.obtain(value, 0, value.length, p, available)
                .setAlignment(alignment).setIncludePad(false)
                .setMaxLines(visibleLines)
                .setTextDirection(TextDirectionHeuristics.LTR).build()
            var layout = build()
            val minTextPx = resources.displayMetrics.scaledDensity * if (visibleLines == 1) 6.5f else 8f
            // Multi-line metric summaries retain all their characters without resizing parents.
            while ((layout.lineCount > visibleLines || (visibleLines == 1 && p.measureText(value.toString()) > available)) &&
                p.textSize > minTextPx
            ) {
                p.textSize *= .95f; layout = build()
            }
            cached = layout; cachedKey = key
        }
        cached?.let { layout ->
            val room = height - compoundPaddingTop - compoundPaddingBottom
            val y = if (gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.CENTER_VERTICAL)
                (room - layout.height) / 2f else 0f
            canvas.save()
            canvas.translate(compoundPaddingLeft.toFloat(), compoundPaddingTop + y)
            layout.draw(canvas)
            canvas.restore()
        }
    }
}

fun Context.metricLabel(value: CharSequence, color: Int, size: Float, style: Int = android.graphics.Typeface.BOLD,
    gravityValue: Int = Gravity.END or Gravity.CENTER_VERTICAL, lines: Int = 1): StableMetricTextView =
    StableMetricTextView(this).apply {
        text = value; setTextColor(color); textSize = size; typeface = ToTypography.typeface(this@metricLabel, style)
        gravity = gravityValue; visibleLines = lines
    }

fun updateMetricValue(view: TextView?, value: CharSequence) {
    if (view == null) return
    if (view is StableMetricTextView) view.updateValue(value)
    else if (view.text.toString() != value.toString()) { view.animate().cancel(); view.alpha = 1f; view.text = value }
}
