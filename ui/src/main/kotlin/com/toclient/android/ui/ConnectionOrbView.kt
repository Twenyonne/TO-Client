package com.toclient.android.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class OrbState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTING,
    ERROR,
}

data class OrbMotionSnapshot(
    val phase: Float,
    val breathPhase: Float,
    val angularVelocity: Float,
    val numberEmphasis: Float,
    val uptimeMillis: Long,
    val state: OrbState,
)

class ConnectionOrbView(context: Context) : View(context) {
    var palette: ToPalette = ToPalette.Dark
        set(value) { field = value; rebuildGlowShader(); invalidate() }
    var state: OrbState = OrbState.DISCONNECTED
        set(value) {
            if (field == value) return
            updateNumberEmphasis()
            field = value
            transitionNumbers(value)
            if (value != OrbState.CONNECTED) quickPingAnimator.cancel()
            contentDescription = value.name.lowercase().replaceFirstChar(Char::uppercase)
            animator.duration = motionDuration(value)
            rebuildGlowShader()
            invalidate()
        }

    var gamingMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildGlowShader()
            invalidate()
        }

    private val lowRamDevice = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    private val orbitSteps = if (lowRamDevice) 60 else 120
    private val reticleArcOval = RectF()
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = numberTypeface(context)
        textAlign = Paint.Align.CENTER
    }
    private val bloodTextBounds = android.graphics.Rect()
    private val bloodDripPath = Path()
    private val bloodClipPath = Path()
    private val bloodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bloodHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var numberEmphasis = 0f
    private var numberFadeFrom = 0f
    private var numberFadeTarget = 0f
    private var numberFadeStarted = 0L
    private var numberFading = false
    private var deferredNumberFade = false
    private var motionReady = false
    private var lastFrameAt = 0L
    private var phase = 0f
    private var breathPhase = 0f
    private var angularVelocity = -1f / 14_000f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var glowShader: RadialGradient? = null
    private var radarSweepShader: SweepGradient? = null
    private val radarMatrix = android.graphics.Matrix()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = motionDuration(state)
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            // Bound low-RAM redraws to 30 fps; number fading shares this clock.
            if (!lowRamDevice || now - lastFrameAt >= 33L) {
                val elapsed = if (lastFrameAt == 0L) 0L else (now - lastFrameAt).coerceAtMost(50L)
                lastFrameAt = now
                val target = if (state == OrbState.DISCONNECTED || state == OrbState.DISCONNECTING) -1f / 14_000f else 1f / 5_400f
                angularVelocity += (target - angularVelocity) * (1f - kotlin.math.exp(-elapsed / 1_100f))
                phase = ((phase + elapsed * angularVelocity) % 1f + 1f) % 1f
                breathPhase = ((breathPhase + elapsed / 5_400f) % 1f + 1f) % 1f
                updateNumberEmphasis(now)
                postInvalidateOnAnimation()
            }
        }
    }
    private var tapProgress = 1f
    private val tapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 500L
        addUpdateListener { tapProgress = it.animatedFraction; invalidate() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && motionEnabled()) {
            tapAnimator.cancel(); tapProgress = 0f; tapAnimator.start()
        }
        return super.onTouchEvent(event)
    }

    private var quickPingProgress = 1f
    private val quickPingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 680L
        interpolator = LinearInterpolator()
        addUpdateListener { quickPingProgress = it.animatedFraction; invalidate() }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                quickPingProgress = 1f
                invalidate()
            }
        })
    }

    /** Presentation-only overlay; never changes the Orb/connection state or ping operation. */
    fun pulseForQuickPing() {
        if (state != OrbState.CONNECTED ||
            (android.os.Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) return
        quickPingAnimator.cancel()
        quickPingProgress = 0f
        quickPingAnimator.start()
    }

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = context.dp(248)
        minimumWidth = context.dp(248)
        contentDescription = "Connect"
        motionReady = true
    }

    private fun motionEnabled(): Boolean = if (android.os.Build.VERSION.SDK_INT >= 26) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) > 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncMotion()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (motionReady) syncMotion()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (motionReady) syncMotion(isVisible)
    }

    private fun syncMotion(visible: Boolean = isShown) {
        if (isAttachedToWindow && windowVisibility == VISIBLE && visible && motionEnabled()) {
            if (deferredNumberFade) {
                numberFadeStarted = SystemClock.uptimeMillis()
                deferredNumberFade = false
            }
            if (!animator.isStarted) {
                lastFrameAt = 0L
                animator.start()
            }
        } else {
            animator.cancel()
            quickPingAnimator.cancel()
            tapAnimator.cancel()
            tapProgress = 1f
            if (!motionEnabled()) {
                numberFading = false
                deferredNumberFade = false
                numberEmphasis = numberFadeTarget
            } else if (numberFading && !deferredNumberFade) {
                // A newly attached home can briefly be non-visible before layout. Pause,
                // rather than snap to the target and lose the handoff on that traversal.
                updateNumberEmphasis()
                numberFadeFrom = numberEmphasis
                deferredNumberFade = numberEmphasis != numberFadeTarget
                numberFading = deferredNumberFade
            }
        }
    }

    fun captureMotionSnapshot(): OrbMotionSnapshot {
        updateNumberEmphasis()
        return OrbMotionSnapshot(
            phase = phase,
            breathPhase = breathPhase,
            angularVelocity = angularVelocity,
            numberEmphasis = numberEmphasis,
            uptimeMillis = SystemClock.uptimeMillis(),
            state = state,
        )
    }

    fun restoreMotionSnapshot(snapshot: OrbMotionSnapshot?) {
        if (snapshot == null) return
        val elapsed = (SystemClock.uptimeMillis() - snapshot.uptimeMillis).coerceIn(0L, 60_000L)
        val velocity = if (snapshot.state == state) snapshot.angularVelocity else {
            if (state == OrbState.DISCONNECTED || state == OrbState.DISCONNECTING) -1f / 14_000f else 1f / 5_400f
        }
        phase = ((snapshot.phase + elapsed * velocity) % 1f + 1f) % 1f
        breathPhase = ((snapshot.breathPhase + elapsed / 5_400f) % 1f + 1f) % 1f
        angularVelocity = velocity
        numberFadeTarget = if (state == OrbState.CONNECTED || state == OrbState.RECONNECTING) 1f else 0f
        if (snapshot.state == state) {
            numberEmphasis = numberFadeTarget
            numberFadeFrom = numberEmphasis
            deferredNumberFade = false
            numberFading = false
        } else {
            numberFadeFrom = snapshot.numberEmphasis
            numberEmphasis = numberFadeFrom
            deferredNumberFade = motionEnabled() && numberEmphasis != numberFadeTarget
            numberFading = deferredNumberFade
            if (!deferredNumberFade) numberEmphasis = numberFadeTarget
        }
    }

    /** Carry only presentation values across a home rebuild; never retain the old View/Activity. */
    fun continueVisualsFrom(previous: ConnectionOrbView?) {
        if (previous == null || previous === this) return
        previous.updateNumberEmphasis()
        phase = previous.phase
        breathPhase = previous.breathPhase
        angularVelocity = previous.angularVelocity
        numberFadeFrom = previous.numberEmphasis
        numberEmphasis = numberFadeFrom
        numberFadeTarget = if (state == OrbState.CONNECTED || state == OrbState.RECONNECTING) 1f else 0f
        deferredNumberFade = motionEnabled() && numberEmphasis != numberFadeTarget
        numberFading = deferredNumberFade
        if (!deferredNumberFade) numberEmphasis = numberFadeTarget
    }

    private fun transitionNumbers(value: OrbState) {
        deferredNumberFade = false
        numberFadeFrom = numberEmphasis
        numberFadeTarget = if (value == OrbState.CONNECTED || value == OrbState.RECONNECTING) 1f else 0f
        numberFadeStarted = SystemClock.uptimeMillis()
        numberFading = isAttachedToWindow && isShown && windowVisibility == VISIBLE && motionEnabled() &&
            numberFadeFrom != numberFadeTarget
        if (!numberFading) numberEmphasis = numberFadeTarget
    }

    private fun updateNumberEmphasis(now: Long = SystemClock.uptimeMillis()) {
        if (!numberFading) return
        val t = ((now - numberFadeStarted) / 1200f).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        numberEmphasis = numberFadeFrom + (numberFadeTarget - numberFadeFrom) * eased
        if (t >= 1f) numberFading = false
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        quickPingAnimator.cancel()
        tapAnimator.cancel()
        numberFading = false
        deferredNumberFade = false
        numberEmphasis = numberFadeTarget
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = context.dp(256)
        setMeasuredDimension(resolveSize(desired, widthMeasureSpec), resolveSize(desired, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGlowShader()
    }

    private fun rebuildGlowShader() {
        if (width == 0 || height == 0) return
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * .31f
        val signal = when (state) {
            OrbState.ERROR -> palette.error
            OrbState.CONNECTED, OrbState.RECONNECTING -> palette.primary
            OrbState.CONNECTING -> palette.secondary
            OrbState.DISCONNECTING, OrbState.DISCONNECTED -> palette.muted
        }
        glowShader = RadialGradient(
            cx - radius * .2f,
            cy - radius * .25f,
            radius * 1.18f,
            intArrayOf(
                Color.argb(
                    when (state) {
                        OrbState.CONNECTED -> if (gamingMode) 168 else 155
                        OrbState.CONNECTING, OrbState.RECONNECTING -> 122
                        OrbState.DISCONNECTING -> 88
                        OrbState.ERROR -> 112
                        OrbState.DISCONNECTED -> 72
                    },
                    Color.red(signal),
                    Color.green(signal),
                    Color.blue(signal),
                ),
                Color.argb(if (palette.isLight) 26 else 48, Color.red(signal), Color.green(signal), Color.blue(signal)),
                Color.argb(0, Color.red(signal), Color.green(signal), Color.blue(signal)),
            ),
            floatArrayOf(0f, .44f, 1f),
            Shader.TileMode.CLAMP,
        )
        radarSweepShader = if (gamingMode) {
            SweepGradient(
                cx,
                cy,
                intArrayOf(
                    Color.argb(0, Color.red(signal), Color.green(signal), Color.blue(signal)),
                    Color.argb(0, Color.red(signal), Color.green(signal), Color.blue(signal)),
                    Color.argb(if (state == OrbState.CONNECTED) 92 else 48, Color.red(signal), Color.green(signal), Color.blue(signal)),
                    Color.argb(0, Color.red(signal), Color.green(signal), Color.blue(signal)),
                ),
                floatArrayOf(0f, 0.72f, 0.985f, 1f),
            )
        } else {
            null
        }
    }

    private fun motionDuration(value: OrbState): Long = when (value) {
        OrbState.DISCONNECTED -> 14_000L
        OrbState.CONNECTING -> 3_250L
        OrbState.CONNECTED -> 5_400L
        OrbState.RECONNECTING -> 2_850L
        OrbState.DISCONNECTING -> 4_200L
        OrbState.ERROR -> 7_800L
    }

    override fun onDraw(canvas: Canvas) {
        updateNumberEmphasis()
        val cx = width / 2f
        val cy = height / 2f
        val pulse = when (state) {
            OrbState.CONNECTING -> sin(breathPhase * 6.283f) * context.dp(2) * .8f
            OrbState.RECONNECTING -> sin(breathPhase * 6.283f) * context.dp(2) * .9f
            OrbState.CONNECTED -> sin(breathPhase * 6.283f) * context.dp(1) * .7f
            OrbState.DISCONNECTING -> sin(breathPhase * 6.283f) * context.dp(1) * .9f
            OrbState.ERROR -> sin(breathPhase * 6.283f) * context.dp(1) * .35f
            OrbState.DISCONNECTED -> sin(breathPhase * 6.283f) * context.dp(1) * .12f
        }
        val baseRadius = minOf(width, height) * .31f
        val radius = baseRadius + pulse
        val signal = when (state) {
            OrbState.ERROR -> palette.error
            OrbState.CONNECTED, OrbState.RECONNECTING -> palette.primary
            OrbState.CONNECTING -> palette.secondary
            OrbState.DISCONNECTING, OrbState.DISCONNECTED -> palette.muted
        }
        val ringAlpha = when (state) {
            OrbState.DISCONNECTED -> 28
            OrbState.CONNECTING -> 48
            OrbState.CONNECTED -> 40
            OrbState.RECONNECTING -> 52
            OrbState.DISCONNECTING -> 32
            OrbState.ERROR -> 44
        }
        val breathWave = sin(breathPhase * 6.283f)
        // Smooth subtle breathing zoom ONLY when Bypass orb is active/connected (calm when disconnected).
        val coreBreathScale = if (!gamingMode) {
            when (state) {
                OrbState.CONNECTED -> 1f + breathWave * 0.048f
                OrbState.RECONNECTING, OrbState.CONNECTING -> 1f + breathWave * 0.032f
                else -> 1f
            }
        } else {
            if (state == OrbState.CONNECTED) 1f + breathWave * 0.018f else 1f
        }
        val direction = 1f // phase already contains continuous signed angular motion
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1).toFloat()
        if (gamingMode) {
            // Outer octagonal tactical frame: exact 1/8 turn (45 deg) per cycle keeps rotation 100% seamless with zero snap.
            val hexR = radius * 1.44f
            val frameSpin = phase * 6.2831855f * .125f
            path.reset()
            for (corner in 0..7) {
                val a = frameSpin + corner * (6.2831855f / 8f) + 0.3927f
                val hx = cx + cos(a) * hexR
                val hy = cy + sin(a) * hexR
                if (corner == 0) path.moveTo(hx, hy) else path.lineTo(hx, hy)
            }
            path.close()
            paint.strokeWidth = context.dp(1).toFloat()
            paint.color = Color.argb((ringAlpha + 26).coerceIn(22, 110), Color.red(palette.secondary), Color.green(palette.secondary), Color.blue(palette.secondary))
            canvas.drawPath(path, paint)

            // 36-tick tactical rangefinder compass dial
            val dialR = radius * 1.25f
            val dialSpin = phase * 6.283f * direction
            for (tick in 0 until 36) {
                val major = tick % 9 == 0
                val mid = tick % 3 == 0
                val a = dialSpin + tick * (6.2831855f / 36f)
                val innerR = dialR - context.dp(when { major -> 10f; mid -> 6f; else -> 3f })
                val outerR = dialR + context.dp(if (major) 3f else 0f)
                paint.strokeWidth = context.dp(if (major) 1.8f else 1f).toFloat()
                paint.color = Color.argb(
                    (ringAlpha + when { major -> 130; mid -> 72; else -> 24 }).coerceIn(20, 215),
                    Color.red(signal),
                    Color.green(signal),
                    Color.blue(signal),
                )
                canvas.drawLine(
                    cx + cos(a) * innerR,
                    cy + sin(a) * innerR,
                    cx + cos(a) * outerR,
                    cy + sin(a) * outerR,
                    paint,
                )
            }

            // Counter-rotating segmented target-lock arcs: exact 180 deg (2 * 90 deg) per cycle matches 4-fold symmetry seamlessly.
            val arcR = radius * 1.09f
            reticleArcOval.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            paint.strokeWidth = context.dp(1.8f).toFloat()
            val arcSpinDeg = -phase * 360f * .5f
            paint.color = Color.argb((ringAlpha + 100).coerceIn(48, 225), Color.red(palette.secondary), Color.green(palette.secondary), Color.blue(palette.secondary))
            repeat(4) { quadrant ->
                canvas.drawArc(reticleArcOval, arcSpinDeg + quadrant * 90f - 24f, 48f, false, paint)
            }

            // Live radar sweep sector (connected / negotiating only, bounded cleanly inside dial)
            val sweep = radarSweepShader
            if (sweep != null && (state == OrbState.CONNECTED || state == OrbState.CONNECTING || state == OrbState.RECONNECTING)) {
                radarMatrix.setRotate(phase * 360f, cx, cy)
                sweep.setLocalMatrix(radarMatrix)
                paint.style = Paint.Style.FILL
                paint.shader = sweep
                canvas.drawCircle(cx, cy, radius * 0.97f, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
            }
            paint.strokeWidth = context.dp(1).toFloat()
        } else {
            repeat(3) { index ->
                val offset = phase * 6.283f * direction + index * 2.094f
                path.reset()
                for (step in 0..orbitSteps) {
                    val a = step / orbitSteps.toFloat() * 6.283f
                    val wobble = sin(a * (2 + index) + offset) * context.dp(7 + index * 2)
                    val rx = radius * (1.28f + index * .13f) + wobble
                    val ry = radius * (.72f + index * .11f) - wobble * .25f
                    val x = cx + cos(a) * rx
                    val y = cy + sin(a) * ry
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                paint.color = Color.argb(
                    ((ringAlpha + 18) * when (index) { 0 -> 1.25f; 1 -> .65f; else -> .42f }).toInt().coerceIn(12, 110),
                    Color.red(signal),
                    Color.green(signal),
                    Color.blue(signal),
                )
                canvas.drawPath(path, paint)
            }
            paint.color = Color.argb(ringAlpha + 18, Color.red(signal), Color.green(signal), Color.blue(signal))
            canvas.drawCircle(cx, cy, radius * 1.18f * (1f + (coreBreathScale - 1f) * 0.45f), paint)
        }

        // Core sphere + bounded radial glow breathe smoothly without any white halo or blur filter.
        canvas.save()
        canvas.scale(coreBreathScale, coreBreathScale, cx, cy)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(if (gamingMode) 1.6f else 1f).toFloat()
        paint.color = Color.argb(ringAlpha + if (gamingMode) 96 else 62, Color.red(signal), Color.green(signal), Color.blue(signal))
        canvas.drawCircle(cx, cy, radius, paint)
        // Bounded cached core only: avoid the old broad white rim on software/low-end renderers.
        paint.style = Paint.Style.FILL
        paint.shader = glowShader
        val glowAlpha = if (!gamingMode && state == OrbState.CONNECTED) {
            (226f + breathWave * 28f).toInt().coerceIn(180, 255)
        } else {
            (235f + breathWave * 16f * numberEmphasis).toInt().coerceIn(0, 255)
        }
        paint.alpha = glowAlpha
        canvas.drawCircle(cx, cy, radius * .98f, paint)
        paint.shader = null
        paint.alpha = 255
        canvas.restore()

        // Fixed ASCII strings and physical positions: identical numerals in Persian and English.
        // Bypass keeps 21 (top-left) / 23 (bottom-right) in original font.
        // Gaming flips diagonal (18 top-right / 19 bottom-left) with dedicated Rye display font + blood drips.
        val firstNum = if (gamingMode) GAMING_FIRST_NUMBER else FIRST_NUMBER
        val secondNum = if (gamingMode) GAMING_SECOND_NUMBER else SECOND_NUMBER
        numberPaint.typeface = if (gamingMode) gamingNumberTypeface(context) else numberTypeface(context)
        numberPaint.textSize = baseRadius * (if (gamingMode) .36f else .39f)
        canvas.save()
        canvas.translate(0f, breathWave * context.dp(1) * .4f)
        val tint = palette.primary
        numberPaint.color = tint
        val faint = if (gamingMode) 76f else 32f
        val clear = if (palette.isLight) 135f else 150f
        if (gamingMode) {
            val activeDrip = state == OrbState.CONNECTED || state == OrbState.CONNECTING || state == OrbState.RECONNECTING
            val innerClipR = radius * 0.96f
            val firstX = cx + baseRadius * .46f
            val firstY = cy - baseRadius * .30f
            val firstAlpha = (clear + (faint - clear) * numberEmphasis * .55f).toInt().coerceIn(88, 235)
            numberPaint.alpha = firstAlpha
            canvas.drawText(firstNum, firstX, firstY, numberPaint)
            drawBloodDrips(
                canvas, firstNum, firstX, firstY, numberPaint.textSize, firstAlpha,
                phaseShift = 0f, orbCx = cx, orbCy = cy, orbInnerR = innerClipR, activeDrip = activeDrip,
            )

            val secondX = cx - baseRadius * .46f
            val secondY = cy + baseRadius * .58f
            val secondAlpha = (faint + (clear - faint) * (0.35f + 0.65f * numberEmphasis)).toInt().coerceIn(92, 240)
            numberPaint.alpha = secondAlpha
            canvas.drawText(secondNum, secondX, secondY, numberPaint)
            drawBloodDrips(
                canvas, secondNum, secondX, secondY, numberPaint.textSize, secondAlpha,
                phaseShift = 1.9f, orbCx = cx, orbCy = cy, orbInnerR = innerClipR, activeDrip = activeDrip,
            )
        } else {
            numberPaint.alpha = (clear + (faint - clear) * numberEmphasis).toInt()
            canvas.drawText(firstNum, cx - baseRadius * .48f, cy - baseRadius * .36f, numberPaint)
            numberPaint.alpha = (faint + (clear - faint) * numberEmphasis).toInt()
            canvas.drawText(secondNum, cx + baseRadius * .48f, cy + baseRadius * .64f, numberPaint)
        }
        canvas.restore()

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(2).toFloat()
        paint.color = if (palette.isLight) palette.textSecondary else palette.text
        val mark = radius * .28f
        if (gamingMode) {
            // Sharp diamond tactical reticle center
            val dR = mark * .46f
            val outerR = mark * 1.02f
            path.reset()
            path.moveTo(cx, cy - dR)
            path.lineTo(cx + dR, cy)
            path.lineTo(cx, cy + dR)
            path.lineTo(cx - dR, cy)
            path.close()
            canvas.drawPath(path, paint)
            paint.color = palette.primary
            canvas.drawLine(cx - outerR, cy, cx - dR * 1.3f, cy, paint)
            canvas.drawLine(cx + dR * 1.3f, cy, cx + outerR, cy, paint)
            canvas.drawLine(cx, cy - outerR, cx, cy - dR * 1.3f, paint)
            canvas.drawLine(cx, cy + dR * 1.3f, cx, cy + outerR, paint)
        } else {
            canvas.save()
            canvas.scale(coreBreathScale, coreBreathScale, cx, cy)
            val atomSpin = phase * 180f
            repeat(3) { index ->
                canvas.save()
                canvas.rotate(index * 60f + atomSpin, cx, cy)
                canvas.drawOval(cx - mark, cy - mark * .42f, cx + mark, cy + mark * .42f, paint)
                canvas.restore()
            }
            canvas.restore()
        }

        // A brief, theme-colored radar echo sits over the existing motion, then disappears.
        if (state == OrbState.CONNECTED && quickPingProgress < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dp(1).toFloat()
            repeat(2) { index ->
                val progress = (quickPingProgress - index * .16f) / (1f - index * .16f)
                if (progress in 0f..1f) {
                    val color = if (index == 0) palette.primary else palette.secondary
                    val alpha = (sin(progress * Math.PI).toFloat() * (1f - progress) *
                        if (palette.isLight) 72f else 96f).toInt().coerceIn(0, 96)
                    paint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
                    canvas.drawCircle(cx, cy, radius * (1.02f + progress * .52f), paint)
                }
            }
        }
        if (tapProgress < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dp(1).toFloat()
            val tapTint = palette.primary
            paint.color = Color.argb(((1f - tapProgress) * 70f).toInt(), Color.red(tapTint), Color.green(tapTint), Color.blue(tapTint))
            canvas.drawCircle(cx, cy, baseRadius * (1f + tapProgress * .3f), paint)
        }
        if (!gamingMode) {
            paint.style = Paint.Style.FILL
            val trailAlphaMax = if (state == OrbState.CONNECTED || state == OrbState.CONNECTING || state == OrbState.RECONNECTING) 84 else 40
            repeat(3) { index ->
                val a = phase * 6.283 * direction + index * 2.094
                val nr = radius * 1.58f
                // Subtle low-alpha comet wake (bounded <= 84 alpha so weak GPUs & opaqueOutside tests remain crisp)
                for (step in 1..2) {
                    val ta = a - angularVelocity * 160.0 * step
                    val wakeAlpha = (trailAlphaMax / (step + 1)).coerceIn(12, 95)
                    paint.color = Color.argb(wakeAlpha, Color.red(signal), Color.green(signal), Color.blue(signal))
                    canvas.drawCircle(
                        cx + cos(ta).toFloat() * nr,
                        cy + sin(ta).toFloat() * nr * .62f,
                        context.dp(if (step == 1) 1.6f else 1.1f).toFloat(),
                        paint,
                    )
                }
                paint.color = signal
                canvas.drawCircle(
                    cx + cos(a).toFloat() * nr,
                    cy + sin(a).toFloat() * nr * .62f,
                    context.dp(2).toFloat(),
                    paint,
                )
            }
        }
    }

    private fun drawBloodDrips(
        canvas: Canvas,
        text: String,
        textCx: Float,
        baselineY: Float,
        textSize: Float,
        alpha: Int,
        phaseShift: Float,
        orbCx: Float,
        orbCy: Float,
        orbInnerR: Float,
        activeDrip: Boolean,
    ) {
        numberPaint.getTextBounds(text, 0, text.length, bloodTextBounds)
        val width = bloodTextBounds.width().toFloat().coerceAtLeast(textSize * 0.78f)
        val originY = baselineY + bloodTextBounds.bottom.toFloat() - textSize * 0.055f
        val baseAlpha = (alpha + 48).coerceIn(130, 248)

        // Asymmetric serif-hugging anchors: xRatio, baseLenRatio, bulbRadiusRatio, swayRatio, meniscusWidthRatio
        val streams = if (phaseShift == 0f) {
            listOf(
                floatArrayOf(-0.37f, 0.25f, 0.064f, -0.015f, 1.85f),
                floatArrayOf(-0.08f, 0.14f, 0.044f, 0.008f, 1.55f),
                floatArrayOf(0.08f, 0.46f, 0.082f, -0.012f, 2.05f),
                floatArrayOf(0.35f, 0.30f, 0.066f, 0.018f, 1.75f),
            )
        } else {
            listOf(
                floatArrayOf(-0.35f, 0.40f, 0.078f, -0.014f, 2.00f),
                floatArrayOf(-0.09f, 0.16f, 0.048f, 0.010f, 1.60f),
                floatArrayOf(0.14f, 0.22f, 0.058f, -0.008f, 1.70f),
                floatArrayOf(0.36f, 0.32f, 0.070f, 0.016f, 1.82f),
            )
        }

        // Clip cleanly inside the orb's inner glass circle so falling drops never escape the rim
        canvas.save()
        bloodClipPath.reset()
        bloodClipPath.addCircle(orbCx, orbCy, orbInnerR, Path.Direction.CW)
        canvas.clipPath(bloodClipPath)

        // Viscous idle sag vs active gravity cycle
        val cycle = ((breathPhase + phaseShift * 0.19f) % 1f + 1f) % 1f
        val sagWave = sin(cycle * 6.2831855f)
        val slowStretch = if (activeDrip) {
            1.02f + 0.18f * (0.5f + 0.5f * sagWave)
        } else {
            0.96f + 0.22f * (0.5f + 0.5f * sagWave)
        }

        val rimBottomY = orbCy + sqrt((orbInnerR * orbInnerR - (textCx - orbCx) * (textCx - orbCx)).coerceAtLeast(1f))

        streams.forEachIndexed { idx, spec ->
            val dx = textCx + width * spec[0]
            val sway = textSize * spec[3] * (0.4f + 0.6f * sagWave)
            val isPrimary = (phaseShift == 0f && idx == 2) || (phaseShift != 0f && idx == 0)
            val lenFactor = if (isPrimary && activeDrip) {
                // Swell slowly before pinch-off, then retract slightly after release
                if (cycle < 0.42f) 0.92f + 0.52f * (cycle / 0.42f) else 0.86f + 0.14f * ((1f - cycle) / 0.58f)
            } else {
                slowStretch * (0.94f + 0.08f * sin(cycle * 6.2831855f + idx * 1.4f))
            }
            val len = textSize * spec[1] * lenFactor
            val bulbR = (textSize * spec[2] * (if (isPrimary && activeDrip && cycle < 0.42f) 1.0f + 0.16f * (cycle / 0.42f) else 1f))
                .coerceAtLeast(1.9f)
            val topHalfW = bulbR * spec[4]
            val neckHalfW = bulbR * (if (isPrimary && activeDrip && cycle in 0.28f..0.44f) 0.20f else 0.34f)
            val tipY = originY + len
            val tipX = dx + sway

            // Dark pooled meniscus collar hugging the serif base
            bloodPaint.shader = null
            bloodPaint.color = Color.argb((baseAlpha * 0.86f).toInt().coerceIn(80, 235), 48, 3, 7)
            canvas.drawOval(
                dx - topHalfW * 1.08f,
                originY - bulbR * 0.30f,
                dx + topHalfW * 1.08f,
                originY + bulbR * 0.42f,
                bloodPaint,
            )

            // Organic tapered teardrop stream with asymmetric neck pinch
            bloodDripPath.reset()
            bloodDripPath.moveTo(dx - topHalfW, originY)
            bloodDripPath.cubicTo(
                dx - topHalfW * 0.55f, originY + len * 0.20f,
                tipX - neckHalfW * 1.15f, tipY - bulbR * 2.10f,
                tipX - bulbR * 0.96f, tipY - bulbR * 0.72f,
            )
            bloodDripPath.cubicTo(
                tipX - bulbR * 1.10f, tipY + bulbR * 0.24f,
                tipX - bulbR * 0.46f, tipY + bulbR * 0.72f,
                tipX, tipY + bulbR * 0.76f,
            )
            bloodDripPath.cubicTo(
                tipX + bulbR * 0.50f, tipY + bulbR * 0.70f,
                tipX + bulbR * 1.06f, tipY + bulbR * 0.20f,
                tipX + bulbR * 0.92f, tipY - bulbR * 0.70f,
            )
            bloodDripPath.cubicTo(
                tipX + neckHalfW * 1.05f, tipY - bulbR * 2.05f,
                dx + topHalfW * 0.52f, originY + len * 0.18f,
                dx + topHalfW, originY,
            )
            bloodDripPath.close()

            bloodPaint.shader = android.graphics.LinearGradient(
                dx, originY, tipX, tipY + bulbR * 0.8f,
                intArrayOf(
                    Color.argb(baseAlpha, 56, 4, 8),
                    Color.argb(baseAlpha, 128, 8, 17),
                    Color.argb(baseAlpha, 176, 14, 26),
                    Color.argb((baseAlpha * 0.96f).toInt().coerceIn(80, 240), 118, 6, 14),
                ),
                floatArrayOf(0f, 0.36f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(bloodDripPath, bloodPaint)
            bloodPaint.shader = null

            // Thin curved wet specular highlight (replaces cartoon white circle dot)
            bloodHighlightPaint.strokeWidth = (bulbR * 0.18f).coerceAtLeast(0.9f)
            bloodHighlightPaint.color = Color.argb((baseAlpha * 0.44f).toInt().coerceIn(32, 130), 255, 210, 215)
            bloodDripPath.reset()
            bloodDripPath.moveTo(tipX - bulbR * 0.50f, tipY - bulbR * 0.82f)
            bloodDripPath.quadTo(
                tipX - bulbR * 0.62f, tipY - bulbR * 0.18f,
                tipX - bulbR * 0.24f, tipY + bulbR * 0.28f,
            )
            canvas.drawPath(bloodDripPath, bloodHighlightPaint)

            // Secondary micro-glint along the wet upper meniscus
            bloodHighlightPaint.strokeWidth = (bulbR * 0.11f).coerceAtLeast(0.7f)
            bloodHighlightPaint.color = Color.argb((baseAlpha * 0.28f).toInt().coerceIn(22, 95), 255, 195, 202)
            canvas.drawLine(dx - topHalfW * 0.42f, originY + bulbR * 0.08f, dx - neckHalfW * 0.95f, originY + len * 0.26f, bloodHighlightPaint)

            // Connected/active mode: gravity-eased falling teardrop that fades smoothly near the inner orb circle rim
            if (activeDrip && isPrimary && cycle >= 0.42f) {
                val u = ((cycle - 0.42f) / 0.58f).coerceIn(0f, 1f)
                val gravity = u * u
                val maxTravel = (rimBottomY - tipY - bulbR * 0.6f).coerceAtLeast(textSize * 0.95f)
                val dropY = tipY + bulbR * 0.7f + maxTravel * gravity
                // Fade out smoothly during the last 40% of its fall (never pops out abruptly)
                val fadeOut = when {
                    u < 0.58f -> 1f
                    else -> {
                        val f = ((u - 0.58f) / 0.42f).coerceIn(0f, 1f)
                        (1f - f) * (1f - f)
                    }
                }
                val nearRimFade = ((rimBottomY - dropY) / (orbInnerR * 0.26f)).coerceIn(0f, 1f)
                val dropAlpha = (baseAlpha * fadeOut * nearRimFade).toInt().coerceIn(0, 245)
                if (dropAlpha > 4) {
                    val spread = 1f + 0.30f * (1f - fadeOut)
                    val dr = (bulbR * 0.72f * spread).coerceAtLeast(1.5f)
                    val tailH = dr * (2.6f - 0.9f * gravity)
                    val dropX = tipX + sway * 0.6f * u

                    bloodDripPath.reset()
                    bloodDripPath.moveTo(dropX, dropY - tailH)
                    bloodDripPath.cubicTo(
                        dropX - dr * 0.22f, dropY - dr * 1.1f,
                        dropX - dr * 1.05f, dropY - dr * 0.2f,
                        dropX - dr * 0.92f, dropY + dr * 0.34f,
                    )
                    bloodDripPath.cubicTo(
                        dropX - dr * 0.78f, dropY + dr * 0.95f,
                        dropX + dr * 0.78f, dropY + dr * 0.95f,
                        dropX + dr * 0.92f, dropY + dr * 0.34f,
                    )
                    bloodDripPath.cubicTo(
                        dropX + dr * 1.05f, dropY - dr * 0.2f,
                        dropX + dr * 0.22f, dropY - dr * 1.1f,
                        dropX, dropY - tailH,
                    )
                    bloodDripPath.close()

                    bloodPaint.shader = android.graphics.LinearGradient(
                        dropX, dropY - tailH, dropX, dropY + dr,
                        intArrayOf(
                            Color.argb((dropAlpha * 0.72f).toInt(), 74, 5, 10),
                            Color.argb(dropAlpha, 166, 14, 24),
                            Color.argb(dropAlpha, 112, 6, 13),
                        ),
                        floatArrayOf(0f, 0.72f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawPath(bloodDripPath, bloodPaint)
                    bloodPaint.shader = null

                    bloodHighlightPaint.strokeWidth = (dr * 0.19f).coerceAtLeast(0.8f)
                    bloodHighlightPaint.color = Color.argb((dropAlpha * 0.48f).toInt().coerceIn(0, 140), 255, 212, 218)
                    bloodDripPath.reset()
                    bloodDripPath.moveTo(dropX - dr * 0.44f, dropY - dr * 0.32f)
                    bloodDripPath.quadTo(dropX - dr * 0.50f, dropY + dr * 0.15f, dropX - dr * 0.20f, dropY + dr * 0.48f)
                    canvas.drawPath(bloodDripPath, bloodHighlightPaint)
                }
            }
        }
        canvas.restore()
    }

    companion object {
        internal const val FIRST_NUMBER = "21"
        internal const val SECOND_NUMBER = "23"
        internal const val GAMING_FIRST_NUMBER = "18"
        internal const val GAMING_SECOND_NUMBER = "19"
        @Volatile private var cachedNumberTypeface: Typeface? = null
        @Volatile private var cachedGamingNumberTypeface: Typeface? = null
        @Synchronized private fun numberTypeface(context: Context): Typeface {
            return cachedNumberTypeface ?: Typeface.createFromAsset(context.assets, "fonts/to_orb_numbers.ttf")
                .also { cachedNumberTypeface = it }
        }
        @Synchronized private fun gamingNumberTypeface(context: Context): Typeface {
            return cachedGamingNumberTypeface ?: runCatching {
                Typeface.createFromAsset(context.assets, "fonts/rye.ttf")
            }.getOrElse {
                numberTypeface(context)
            }.also { cachedGamingNumberTypeface = it }
        }
    }
}
