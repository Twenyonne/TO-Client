package com.toclient.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.pow

/**
 * Session-scoped ring buffer so live throughput history survives Home <-> tab switches,
 * Light/Dark or accent theme toggles, language changes, and Exit IP refreshes.
 * Cleared strictly when a session disconnects or switches to a new server.
 */
object LiveSpeedHistoryStore {
    const val CAPACITY = 32

    private val downSamples = LongArray(CAPACITY)
    private val upSamples = LongArray(CAPACITY)
    private var head = 0
    private var count = 0
    private var smoothedPeak = 4096f
    private var allTimePeak = 0L
    private var sessionKey: String? = null
    private var lastCapturedAtMillis: Long = -1L
    private var lastDown: Long = -1L
    private var lastUp: Long = -1L
    private var prevDown: Long = 0L
    private var prevUp: Long = 0L
    private var revision: Long = 0L

    fun ensureSession(key: String?) {
        if (key == null) {
            reset()
            return
        }
        if (sessionKey != key) {
            reset()
            sessionKey = key
        }
    }

    fun reset() {
        head = 0
        count = 0
        smoothedPeak = 4096f
        allTimePeak = 0L
        sessionKey = null
        lastCapturedAtMillis = -1L
        lastDown = -1L
        lastUp = -1L
        prevDown = 0L
        prevUp = 0L
        revision++
    }

    fun recordSample(downloadBps: Long, uploadBps: Long, capturedAtMillis: Long = 0L): Boolean {
        val d = downloadBps.coerceAtLeast(0L)
        val u = uploadBps.coerceAtLeast(0L)
        if (capturedAtMillis > 0L && capturedAtMillis == lastCapturedAtMillis && d == lastDown && u == lastUp) {
            return false
        }
        if (count > 0) {
            val lastIdx = (head - 1 + CAPACITY) % CAPACITY
            prevDown = downSamples[lastIdx]
            prevUp = upSamples[lastIdx]
        } else {
            prevDown = 0L
            prevUp = 0L
        }
        downSamples[head] = d
        upSamples[head] = u
        head = (head + 1) % CAPACITY
        if (count < CAPACITY) count++
        lastCapturedAtMillis = capturedAtMillis
        lastDown = d
        lastUp = u
        revision++
        if (d > allTimePeak) allTimePeak = d
        if (u > allTimePeak) allTimePeak = u

        var maxWindow = 4096L
        for (i in 0 until count) {
            val idx = (head - count + i + CAPACITY) % CAPACITY
            if (downSamples[idx] > maxWindow) maxWindow = downSamples[idx]
            if (upSamples[idx] > maxWindow) maxWindow = upSamples[idx]
        }
        val targetPeak = max(4096f, maxWindow * 1.18f)
        smoothedPeak = if (targetPeak > smoothedPeak) {
            smoothedPeak * 0.25f + targetPeak * 0.75f
        } else {
            smoothedPeak * 0.86f + targetPeak * 0.14f
        }
        return true
    }

    fun revision(): Long = revision
    fun sampleCount(): Int = count
    fun peakScale(): Float = max(4096f, smoothedPeak)
    fun allTimePeakBps(): Long = allTimePeak
    fun previousDown(): Long = prevDown
    fun previousUp(): Long = prevUp

    fun copyInto(outDown: LongArray, outUp: LongArray): Int {
        val n = count.coerceAtMost(outDown.size).coerceAtMost(outUp.size)
        for (i in 0 until n) {
            val idx = (head - n + i + CAPACITY) % CAPACITY
            outDown[i] = downSamples[idx]
            outUp[i] = upSamples[idx]
        }
        return n
    }
}

/**
 * 120Hz zero-allocation smooth dual-wave monitor for live transfer speeds.
 * Maintains a full-width historical baseline track so early samples never collapse
 * into a corner, while drawing smooth cubic Bezier curves and a vertical Download gradient.
 */
class LiveSpeedSparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var palette: ToPalette = ToPalette.Dark
        set(value) {
            if (field == value) return
            field = value
            rebuildFillShader()
            invalidate()
        }

    var peakText: String = ""
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var gamingMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildFillShader()
            invalidate()
        }

    private val localDown = LongArray(LiveSpeedHistoryStore.CAPACITY)
    private val localUp = LongArray(LiveSpeedHistoryStore.CAPACITY)
    private val downX = FloatArray(LiveSpeedHistoryStore.CAPACITY)
    private val downY = FloatArray(LiveSpeedHistoryStore.CAPACITY)
    private val upY = FloatArray(LiveSpeedHistoryStore.CAPACITY)
    private var localCount = 0
    private var syncedRevision = -1L
    private var animPrevDown = 0L
    private var animPrevUp = 0L
    private var revealProgress = 1f
    private var revealAnimator: ValueAnimator? = null

    private var cachedPadTop = 0f
    private var cachedBaselineY = 0f
    private var fillShader: LinearGradient? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(context.dp(3).toFloat(), context.dp(4).toFloat()), 0f)
    }
    private val downFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val downStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val upStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dotCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val peakLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.resources.displayMetrics.scaledDensity * 9.5f
        typeface = ToTypography.typeface(context, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    private val downLinePath = Path()
    private val downAreaPath = Path()
    private val upLinePath = Path()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }

    fun refreshTypography() {
        peakLabelPaint.typeface = ToTypography.typeface(context, Typeface.BOLD)
        invalidate()
    }

    fun syncFromStore(animateLatest: Boolean = false) {
        val currentRevision = LiveSpeedHistoryStore.revision()
        val changed = currentRevision != syncedRevision
        syncedRevision = currentRevision
        localCount = LiveSpeedHistoryStore.copyInto(localDown, localUp)
        animPrevDown = LiveSpeedHistoryStore.previousDown()
        animPrevUp = LiveSpeedHistoryStore.previousUp()
        if (!changed && !animateLatest) {
            invalidate()
            return
        }
        revealAnimator?.cancel()
        if (animateLatest && changed && isAttachedToWindow && PresentationMotion.enabled(context) && localCount > 0) {
            revealProgress = 0f
            revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 175L
                interpolator = DECELERATE
                addUpdateListener { anim ->
                    revealProgress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            revealProgress = 1f
            invalidate()
        }
    }

    fun pushSample(downloadBps: Long, uploadBps: Long, capturedAtMillis: Long = 0L) {
        val added = LiveSpeedHistoryStore.recordSample(downloadBps, uploadBps, capturedAtMillis)
        if (added) syncFromStore(animateLatest = true)
    }

    fun reset() {
        revealAnimator?.cancel()
        revealAnimator = null
        LiveSpeedHistoryStore.reset()
        syncedRevision = LiveSpeedHistoryStore.revision()
        localCount = 0
        revealProgress = 1f
        peakText = ""
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildFillShader()
    }

    private fun rebuildFillShader() {
        if (height <= 0) return
        val padTop = context.dp(12).toFloat()
        val baselineY = height - context.dp(3).toFloat()
        cachedPadTop = padTop
        cachedBaselineY = baselineY
        fillShader = LinearGradient(
            0f,
            padTop,
            0f,
            baselineY,
            intArrayOf(
                palette.primary.scaleAlpha(if (palette.isLight) 0.24f else 0.30f),
                palette.primary.scaleAlpha(0.03f),
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDetachedFromWindow() {
        revealAnimator?.cancel()
        revealAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padX = context.dp(4).toFloat()
        val padTop = context.dp(12).toFloat()
        val padBottom = context.dp(3).toFloat()
        val drawW = (w - padX * 2f).coerceAtLeast(1f)
        val baselineY = h - padBottom
        val drawH = (baselineY - padTop).coerceAtLeast(1f)

        if (fillShader == null || cachedPadTop != padTop || cachedBaselineY != baselineY) {
            rebuildFillShader()
        }

        // Subtle ceiling & mid dashed rules + solid baseline
        dashedPaint.strokeWidth = context.dp(1).toFloat()
        dashedPaint.color = palette.line.scaleAlpha(0.42f)
        canvas.drawLine(padX, padTop, w - padX, padTop, dashedPaint)
        dashedPaint.color = palette.line.scaleAlpha(0.24f)
        canvas.drawLine(padX, padTop + drawH * 0.5f, w - padX, padTop + drawH * 0.5f, dashedPaint)

        gridPaint.strokeWidth = context.dp(1).toFloat()
        gridPaint.color = palette.line.scaleAlpha(0.55f)
        canvas.drawLine(padX, baselineY, w - padX, baselineY, gridPaint)

        // Micro peak label inside upper-end corner (zero layout height cost)
        if (peakText.isNotEmpty()) {
            peakLabelPaint.color = palette.muted.scaleAlpha(0.90f)
            val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
            peakLabelPaint.textAlign = if (isRtl) Paint.Align.LEFT else Paint.Align.RIGHT
            val labelX = if (isRtl) padX else w - padX
            canvas.drawText(peakText, labelX, padTop - context.dp(3).toFloat(), peakLabelPaint)
        }

        val capacity = LiveSpeedHistoryStore.CAPACITY
        val peak = LiveSpeedHistoryStore.peakScale()
        val startSlot = capacity - localCount

        for (slot in 0 until capacity) {
            val sampleIdx = slot - startSlot
            downX[slot] = padX + (slot.toFloat() / (capacity - 1).coerceAtLeast(1)) * drawW
            if (sampleIdx < 0) {
                downY[slot] = baselineY
                upY[slot] = baselineY
                continue
            }
            var dVal = localDown[sampleIdx].toFloat()
            var uVal = localUp[sampleIdx].toFloat()
            if (sampleIdx == localCount - 1 && revealProgress < 1f) {
                dVal = animPrevDown + (dVal - animPrevDown) * revealProgress
                uVal = animPrevUp + (uVal - animPrevUp) * revealProgress
            }
            val dRatio = (dVal / peak).coerceIn(0f, 1f).pow(0.55f)
            val uRatio = (uVal / peak).coerceIn(0f, 1f).pow(0.55f)
            downY[slot] = baselineY - dRatio * drawH
            upY[slot] = baselineY - uRatio * drawH
        }

        if (gamingMode) {
            drawGamingTelemetry(canvas, capacity, padX, padTop, drawW, drawH, baselineY, peak)
            return
        }

        buildSmoothPaths(capacity, baselineY)

        downFillPaint.shader = fillShader
        canvas.drawPath(downAreaPath, downFillPaint)
        downFillPaint.shader = null

        // Upload curve sits softly underneath Download curve
        upStrokePaint.strokeWidth = context.dp(1.5f).toFloat()
        upStrokePaint.color = palette.secondary.scaleAlpha(0.84f)
        canvas.drawPath(upLinePath, upStrokePaint)

        // Download primary smooth wave
        downStrokePaint.strokeWidth = context.dp(2.1f).toFloat()
        downStrokePaint.color = palette.primary
        canvas.drawPath(downLinePath, downStrokePaint)

        // Glowing leading pulse dots on the live frontier
        val lastSlot = capacity - 1
        val endX = downX[lastSlot]
        val endDownY = downY[lastSlot]
        val endUpY = upY[lastSlot]

        val activeUpload = localCount > 0 && (localUp[localCount - 1] > 0L || (revealProgress < 1f && animPrevUp > 0L))
        if (activeUpload) {
            dotCorePaint.color = palette.secondary
            canvas.drawCircle(endX, endUpY, context.dp(2.2f).toFloat(), dotCorePaint)
        }

        val activeDownload = localCount > 0 && (localDown[localCount - 1] > 0L || (revealProgress < 1f && animPrevDown > 0L))
        if (activeDownload || localCount > 0) {
            if (activeDownload) {
                dotHaloPaint.color = palette.primary.scaleAlpha(0.26f)
                canvas.drawCircle(endX, endDownY, context.dp(5.5f).toFloat(), dotHaloPaint)
            }
            dotCorePaint.color = palette.primary
            canvas.drawCircle(endX, endDownY, context.dp(2.9f).toFloat(), dotCorePaint)
        }
    }

    /**
     * Pro hybrid Gaming telemetry graph: subtle segmented LED bars underneath
     * a razor-sharp stepped net_graph oscilloscope polyline + live peak marker.
     */
    private fun drawGamingTelemetry(
        canvas: Canvas,
        capacity: Int,
        padX: Float,
        padTop: Float,
        drawW: Float,
        drawH: Float,
        baselineY: Float,
        peak: Float,
    ) {
        // Subtle vertical telemetry grid ticks every 8 samples
        tickPaint.strokeWidth = context.dp(0.8f).toFloat().coerceAtLeast(1f)
        tickPaint.color = palette.line.scaleAlpha(0.28f)
        val step = 8
        var s = 0
        while (s < capacity) {
            val gx = downX[s]
            canvas.drawLine(gx, padTop, gx, baselineY, tickPaint)
            s += step
        }

        val barSlotW = drawW / capacity.toFloat()
        val barW = (barSlotW * 0.56f).coerceAtLeast(context.dp(2).toFloat())
        val segH = context.dp(3).toFloat().coerceAtLeast(2.5f)
        val segGap = context.dp(1.6f).toFloat().coerceAtLeast(1.2f)
        val segStep = segH + segGap
        var peakSlot = -1
        var peakY = baselineY

        // 1. Segmented LED bars for Download volume
        for (slot in 0 until capacity) {
            val sampleH = (baselineY - downY[slot]).coerceAtLeast(0f)
            val cx = downX[slot]
            if (downY[slot] < peakY) {
                peakY = downY[slot]
                peakSlot = slot
            }
            if (sampleH < 1f) {
                // Idle floor tick keeps the net_graph baseline feeling alive
                barPaint.color = palette.line.scaleAlpha(0.26f)
                canvas.drawRect(cx - barW * 0.5f, baselineY - context.dp(1.4f), cx + barW * 0.5f, baselineY, barPaint)
                continue
            }
            val segments = (sampleH / segStep).toInt().coerceAtLeast(1)
            for (seg in 0 until segments) {
                val top = (baselineY - (seg + 1) * segStep + segGap).coerceAtLeast(padTop)
                val bottom = (top + segH).coerceAtMost(baselineY)
                if (bottom <= top) continue
                val ratio = (seg + 1).toFloat() / segments.toFloat()
                val alpha = (0.14f + ratio * 0.24f).coerceIn(0.12f, 0.42f)
                barPaint.color = palette.primary.scaleAlpha(alpha)
                canvas.drawRect(cx - barW * 0.5f, top, cx + barW * 0.5f, bottom, barPaint)
            }
        }

        // 2. Stepped net_graph polylines (Upload steel-blue dashed, Download laser-red crisp)
        downLinePath.reset()
        upLinePath.reset()
        downLinePath.moveTo(downX[0], downY[0])
        upLinePath.moveTo(downX[0], upY[0])
        for (i in 0 until capacity - 1) {
            val xNext = downX[i + 1]
            // Crisp horizontal step then vertical jump (oscilloscope / net_graph style)
            upLinePath.lineTo(xNext, upY[i])
            upLinePath.lineTo(xNext, upY[i + 1])
            downLinePath.lineTo(xNext, downY[i])
            downLinePath.lineTo(xNext, downY[i + 1])
        }

        upStrokePaint.strokeWidth = context.dp(1.3f).toFloat()
        upStrokePaint.strokeCap = Paint.Cap.SQUARE
        upStrokePaint.strokeJoin = Paint.Join.MITER
        upStrokePaint.color = palette.secondary.scaleAlpha(0.88f)
        canvas.drawPath(upLinePath, upStrokePaint)

        downStrokePaint.strokeWidth = context.dp(2.0f).toFloat()
        downStrokePaint.strokeCap = Paint.Cap.SQUARE
        downStrokePaint.strokeJoin = Paint.Join.MITER
        downStrokePaint.color = palette.primary
        canvas.drawPath(downLinePath, downStrokePaint)

        // 3. Peak spike crosshair diamond
        if (peakSlot >= 0 && peakY < baselineY - context.dp(4)) {
            val px = downX[peakSlot]
            tickPaint.strokeWidth = context.dp(1).toFloat()
            tickPaint.color = palette.primary.scaleAlpha(0.45f)
            canvas.drawLine(px, padTop, px, peakY, tickPaint)
            barPaint.color = palette.text
            val r = context.dp(2.1f).toFloat()
            canvas.drawRect(px - r, peakY - r, px + r, peakY + r, barPaint)
        }

        // 4. Live frontier crisp square cursor
        val lastSlot = capacity - 1
        val endX = downX[lastSlot]
        val endDownY = downY[lastSlot]
        val endUpY = upY[lastSlot]
        val activeUpload = localCount > 0 && (localUp[localCount - 1] > 0L || (revealProgress < 1f && animPrevUp > 0L))
        if (activeUpload) {
            val uR = context.dp(2.0f).toFloat()
            barPaint.color = palette.secondary
            canvas.drawRect(endX - uR, endUpY - uR, endX + uR, endUpY + uR, barPaint)
        }
        if (localCount > 0) {
            val dHalo = context.dp(4.8f).toFloat()
            val dCore = context.dp(2.6f).toFloat()
            barPaint.color = palette.primary.scaleAlpha(0.30f)
            canvas.drawRect(endX - dHalo, endDownY - dHalo, endX + dHalo, endDownY + dHalo, barPaint)
            barPaint.color = palette.primary
            canvas.drawRect(endX - dCore, endDownY - dCore, endX + dCore, endDownY + dCore, barPaint)
        }

        // Restore round caps for non-gaming mode safety
        upStrokePaint.strokeCap = Paint.Cap.ROUND
        upStrokePaint.strokeJoin = Paint.Join.ROUND
        downStrokePaint.strokeCap = Paint.Cap.ROUND
        downStrokePaint.strokeJoin = Paint.Join.ROUND
        // Keep peak parameter used cleanly
        if (peak <= 0f) return
    }

    private fun buildSmoothPaths(count: Int, baselineY: Float) {
        downLinePath.reset()
        downAreaPath.reset()
        upLinePath.reset()
        if (count <= 0) return

        downLinePath.moveTo(downX[0], downY[0])
        downAreaPath.moveTo(downX[0], baselineY)
        downAreaPath.lineTo(downX[0], downY[0])
        upLinePath.moveTo(downX[0], upY[0])

        for (i in 0 until count - 1) {
            val x0 = downX[i]
            val x1 = downX[i + 1]
            val midX = (x0 + x1) * 0.5f

            val dy0 = downY[i]
            val dy1 = downY[i + 1]
            downLinePath.cubicTo(midX, dy0, midX, dy1, x1, dy1)
            downAreaPath.cubicTo(midX, dy0, midX, dy1, x1, dy1)

            val uy0 = upY[i]
            val uy1 = upY[i + 1]
            upLinePath.cubicTo(midX, uy0, midX, uy1, x1, uy1)
        }

        downAreaPath.lineTo(downX[count - 1], baselineY)
        downAreaPath.close()
    }

    companion object {
        private val DECELERATE = DecelerateInterpolator(1.5f)
    }
}
