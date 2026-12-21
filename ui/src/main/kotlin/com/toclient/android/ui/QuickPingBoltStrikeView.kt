package com.toclient.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Presentation-only high-voltage lightning bolt + branching plasma veins overlay for Quick Ping.
 * Extends naturally beyond the pill bounds when triggered (with clipChildren=false on parent).
 */
class QuickPingBoltStrikeView(
    context: Context,
    private var boltColor: Int,
) : View(context) {
    private data class Branch(
        val points: FloatArray, // interleaved x, y in normalized overlay coords relative to center
        val widthFactor: Float,
        val revealAt: Float,
        val energy: Float,
    )

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val veinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val boltPath = Path()
    private val veinPath = Path()
    private var branches: List<Branch> = emptyList()
    private var seedCounter = 1L
    private var progress = 1f
    private var animator: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
    }

    fun updateColor(color: Int) {
        boltColor = color
        invalidate()
    }

    fun strike() {
        if (!PresentationMotion.enabled(context)) return
        animator?.cancel()
        seedCounter++
        branches = generatePlasmaVeins(Random(System.nanoTime() xor seedCounter))
        progress = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                progress = it.animatedFraction
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        progress = 1f
        super.onDetachedFromWindow()
    }

    private fun generatePlasmaVeins(rng: Random): List<Branch> {
        val out = ArrayList<Branch>(22)
        // 8 primary lightning tendrils radiating generously outward left, right, up, and down
        val baseAngles = floatArrayOf(
            -168f, -138f, -52f, -14f,
            16f, 54f, 134f, 166f,
        )
        for (i in baseAngles.indices) {
            val angleDeg = baseAngles[i] + (rng.nextFloat() - 0.5f) * 18f
            val angle = Math.toRadians(angleDeg.toDouble())
            val horizontal = kotlin.math.abs(cos(angle)).toFloat()
            // Reach wider sideways across the pill edges while still leaping dramatically above/below
            val reach = 0.72f + horizontal * 0.58f + rng.nextFloat() * 0.24f
            val segments = 6 + rng.nextInt(3)
            val startOffX = cos(angle).toFloat() * 0.08f
            val startOffY = sin(angle).toFloat() * 0.08f
            val coords = buildJaggedPolyline(
                rng = rng,
                sx = startOffX,
                sy = startOffY,
                ex = cos(angle).toFloat() * reach,
                ey = sin(angle).toFloat() * (0.78f + (1f - horizontal) * 0.68f + rng.nextFloat() * 0.22f),
                segments = segments,
                jitter = 0.14f,
            )
            val primaryEnergy = 0.78f + rng.nextFloat() * 0.22f
            val reveal = rng.nextFloat() * 0.08f
            out.add(Branch(coords, widthFactor = 1.0f, revealAt = reveal, energy = primaryEnergy))

            // 1–2 crisp secondary forks branching off mid-tendril for authentic fractal electricity
            val forkCount = 1 + rng.nextInt(2)
            repeat(forkCount) { forkIdx ->
                val node = (2 + forkIdx * 2).coerceAtMost(segments - 1)
                val fx = coords[node * 2]
                val fy = coords[node * 2 + 1]
                val forkDir = angleDeg + (if (rng.nextBoolean()) 1f else -1f) * (24f + rng.nextFloat() * 34f)
                val fRad = Math.toRadians(forkDir.toDouble())
                val fLen = 0.24f + rng.nextFloat() * 0.30f
                val forkCoords = buildJaggedPolyline(
                    rng = rng,
                    sx = fx,
                    sy = fy,
                    ex = fx + cos(fRad).toFloat() * fLen * 1.15f,
                    ey = fy + sin(fRad).toFloat() * fLen * 1.25f,
                    segments = 4,
                    jitter = 0.10f,
                )
                out.add(Branch(forkCoords, widthFactor = 0.56f, revealAt = reveal + 0.04f, energy = primaryEnergy * 0.72f))

                // Occasional fine tertiary hairline arc for realism
                if (rng.nextFloat() < 0.45f) {
                    val mNode = 2
                    val tx = forkCoords[mNode * 2]
                    val ty = forkCoords[mNode * 2 + 1]
                    val tRad = Math.toRadians((forkDir + (if (rng.nextBoolean()) 32f else -32f)).toDouble())
                    val tLen = 0.12f + rng.nextFloat() * 0.14f
                    val microCoords = buildJaggedPolyline(
                        rng = rng,
                        sx = tx,
                        sy = ty,
                        ex = tx + cos(tRad).toFloat() * tLen,
                        ey = ty + sin(tRad).toFloat() * tLen * 1.2f,
                        segments = 3,
                        jitter = 0.06f,
                    )
                    out.add(Branch(microCoords, widthFactor = 0.34f, revealAt = reveal + 0.07f, energy = primaryEnergy * 0.50f))
                }
            }
        }
        return out
    }

    private fun buildJaggedPolyline(
        rng: Random,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        segments: Int,
        jitter: Float,
    ): FloatArray {
        val pts = FloatArray((segments + 1) * 2)
        val dx = ex - sx
        val dy = ey - sy
        val nx = -dy
        val ny = dx
        for (i in 0..segments) {
            val t = i / segments.toFloat()
            // Stronger mid-path crinkle, pinned tightly at root and slightly relaxed at tip
            val env = sin(t * Math.PI).toFloat()
            val disp = if (i == 0 || i == segments) 0f else (rng.nextFloat() - 0.5f) * 2f * jitter * (0.45f + 0.55f * env)
            pts[i * 2] = sx + dx * t + nx * disp
            pts[i * 2 + 1] = sy + dy * t + ny * disp
        }
        return pts
    }

    override fun onDraw(canvas: Canvas) {
        if (progress >= 1f || width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val scaleX = width * 0.42f
        val scaleY = height * 0.70f

        // Natural 2-stage electric flicker envelope: sharp crack -> brief dip -> secondary restrike -> decay
        val firstFlash = exp(-progress * 5.2f)
        val restrike = 0.62f * exp(-((progress - 0.24f) * (progress - 0.24f)) / 0.0085f)
        val flicker = (0.78f + 0.22f * sin(progress * 44f))
        val envelope = ((firstFlash + restrike) * flicker * (1f - progress * 0.85f)).coerceIn(0f, 1f)
        if (envelope <= 0.01f) return

        // 1. Radiating branching plasma veins (3-layer render: aura -> colored vein -> white-hot filament)
        val d = resources.displayMetrics.density
        for (branch in branches) {
            val local = ((progress - branch.revealAt) / (1f - branch.revealAt)).coerceIn(0f, 1f)
            if (local <= 0f) continue
            val growth = ((progress - branch.revealAt) / 0.14f).coerceIn(0f, 1f)
            val totalSegs = (branch.points.size / 2) - 1
            if (totalSegs <= 0) continue
            val drawSegs = (totalSegs * growth).coerceAtLeast(1f)
            val fullSegs = drawSegs.toInt().coerceAtMost(totalSegs)
            val frac = (drawSegs - fullSegs).coerceIn(0f, 1f)

            veinPath.reset()
            veinPath.moveTo(cx + branch.points[0] * scaleX, cy + branch.points[1] * scaleY)
            for (s in 1..fullSegs) {
                veinPath.lineTo(cx + branch.points[s * 2] * scaleX, cy + branch.points[s * 2 + 1] * scaleY)
            }
            if (fullSegs < totalSegs && frac > 0.01f) {
                val ax = branch.points[fullSegs * 2]
                val ay = branch.points[fullSegs * 2 + 1]
                val bx = branch.points[(fullSegs + 1) * 2]
                val by = branch.points[(fullSegs + 1) * 2 + 1]
                veinPath.lineTo(
                    cx + (ax + (bx - ax) * frac) * scaleX,
                    cy + (ay + (by - ay) * frac) * scaleY,
                )
            }

            val power = envelope * branch.energy
            // Outer plasma aura
            glowPaint.strokeWidth = d * (4.6f * branch.widthFactor)
            glowPaint.color = boltColor.scaleAlpha(0.36f * power)
            canvas.drawPath(veinPath, glowPaint)

            // Primary electric bolt vein
            veinPaint.strokeWidth = d * (1.75f * branch.widthFactor)
            veinPaint.color = boltColor.scaleAlpha(0.95f * power)
            canvas.drawPath(veinPath, veinPaint)

            // Razor-thin hot-white filament core
            val coreA = (power * 1.15f).coerceIn(0f, 1f)
            if (coreA > 0.05f) {
                coreStrokePaint.strokeWidth = d * (0.72f * branch.widthFactor)
                coreStrokePaint.alpha = (coreA * 240f).toInt().coerceIn(0, 240)
                canvas.drawPath(veinPath, coreStrokePaint)
            }
        }

        // 2. Central dramatic bolt strike (retains the bold signature flash)
        val halfH = height * 0.96f * (0.85f + 0.30f * sin(progress * Math.PI).toFloat())
        val halfW = minOf(width * 0.14f, context.dp(19).toFloat())
        boltPath.reset()
        boltPath.moveTo(cx + halfW * 0.28f, cy - halfH)
        boltPath.lineTo(cx - halfW * 0.86f, cy + halfH * 0.08f)
        boltPath.lineTo(cx - halfW * 0.04f, cy + halfH * 0.08f)
        boltPath.lineTo(cx - halfW * 0.30f, cy + halfH)
        boltPath.lineTo(cx + halfW * 0.88f, cy - halfH * 0.12f)
        boltPath.lineTo(cx + halfW * 0.08f, cy - halfH * 0.12f)
        boltPath.close()

        glowPaint.strokeWidth = d * 5.8f
        glowPaint.color = boltColor.scaleAlpha(0.46f * envelope)
        canvas.drawPath(boltPath, glowPaint)

        boltPaint.color = boltColor.scaleAlpha(0.96f * envelope)
        canvas.drawPath(boltPath, boltPaint)

        val coreAlpha = (envelope * 1.2f).coerceIn(0f, 1f)
        if (coreAlpha > 0.04f) {
            canvas.save()
            canvas.scale(0.56f, 0.82f, cx, cy)
            corePaint.alpha = (coreAlpha * 242f).toInt().coerceIn(0, 242)
            canvas.drawPath(boltPath, corePaint)
            canvas.restore()
        }
    }
}
