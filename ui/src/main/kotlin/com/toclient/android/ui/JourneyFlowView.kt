package com.toclient.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import org.json.JSONArray
import java.util.Locale
import kotlin.math.*

/** 3D holographic dot-matrix globe overview. Device anchor and orbital arc are symbolic. */
class JourneyFlowView(
    context: Context,
    val palette: ToPalette,
    private val persian: Boolean,
) : View(context) {

    var gamingMode: Boolean = palette == ToPalette.gaming(palette.isLight)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val pulse = VisibleFlowPulse(this, 3600)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flagPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    internal var cardBounds = RectF(); private set
    internal var exitBounds = RectF(); private set
    internal var deviceBounds = RectF(); private set
    internal var captionBounds = RectF(); private set

    private val route = Path()
    private val trail = Path()
    private val measure = PathMeasure()
    private val point = FloatArray(2)
    private val pathWork = Path()
    private val countryPath = Path()
    private val countryBox = RectF()
    private val flagDstRect = RectF()

    private var network = ""
    private var country: String? = null
    private var city: String? = null
    private var code: String? = null
    private var latitude: Double? = null
    private var longitude: Double? = null
    private var flag: Bitmap? = null
    private val world = World.read(context)

    // Smooth camera state: gentle idle rotation before Check, calmer spin + dual zoom after Check
    private var viewLon = 22.0
    private var viewLat = 16.0
    private var viewZoom = 1.0f
    private var viewFocusExpand = 0f
    private var idleSpinAnimator: ValueAnimator? = null
    private var focusAnimator: ValueAnimator? = null
    private var focusedCode: String? = null

    private fun tr(en: String, fa: String) = if (persian) fa else en

    /** True when exit is checked directly on device without an active VPN tunnel. */
    var directExit: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var flowing: Boolean = false
        set(value) {
            field = value
            pulse.active = value
            syncGlobeMotion()
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun normalizeLon(lon: Double): Double {
        var v = (lon + 180.0) % 360.0
        if (v < 0) v += 360.0
        return v - 180.0
    }

    private fun shortestLonDelta(from: Double, to: Double): Double {
        var d = (to - from + 540.0) % 360.0
        if (d < 0) d += 360.0
        return d - 180.0
    }

    private fun computeFocusCamera(targetCode: String?, lat: Double, lon: Double): Triple<Double, Double, Float> {
        val matched = world.countries.firstOrNull { it.code.equals(targetCode, true) }
        val primary = matched?.clusters?.firstOrNull()
        if (primary != null) {
            val targetLon = primary.centerLon
            val targetLat = primary.centerLat.coerceIn(-62.0, 66.0)
            val latRad = Math.toRadians(targetLat)
            val lonSpan = (primary.maxLon - primary.minLon).coerceAtLeast(0.4)
            val latSpan = (primary.maxLat - primary.minLat).coerceAtLeast(0.4)
            val sinX = abs(cos(latRad) * sin(Math.toRadians((lonSpan * 0.5).coerceAtMost(85.0))))
            val sinY = abs(sin(Math.toRadians((latSpan * 0.5).coerceAtMost(85.0))))
            val halfExtent = max(sinX, sinY).coerceAtLeast(0.004)
            // Keep target country ~54% of globe diameter whether huge (USA) or compact (Belgium/Switzerland)
            val zoom = (0.54 / halfExtent).toFloat().coerceIn(1.28f, 28.0f)
            return Triple(targetLon, targetLat, zoom)
        }
        return Triple(matched?.lon ?: lon, (matched?.lat ?: lat).coerceIn(-62.0, 66.0), 2.8f)
    }

    private fun syncGlobeMotion() {
        val canAnimate = isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            PresentationMotion.enabled(context)
        if (country == null && canAnimate) {
            if (idleSpinAnimator == null) {
                var lastFraction = 0f
                idleSpinAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 68_000L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        val frac = anim.animatedFraction
                        var delta = frac - lastFraction
                        if (delta < 0f) delta += 1f
                        lastFraction = frac
                        viewLon = normalizeLon(viewLon + delta * 360.0)
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            idleSpinAnimator?.cancel()
            idleSpinAnimator = null
        }
        if (!canAnimate) {
            focusAnimator?.cancel()
            focusAnimator = null
            val latVal = latitude
            val lonVal = longitude
            if (country != null && latVal != null && lonVal != null) {
                val (tLon, tLat, tZoom) = computeFocusCamera(code, latVal, lonVal)
                viewLon = tLon
                viewLat = tLat
                viewZoom = tZoom
                viewFocusExpand = 1f
            } else if (country == null) {
                viewLat = 16.0
                viewZoom = 1.0f
                viewFocusExpand = 0f
            }
        }
    }

    fun update(device: String, network: String, session: String?, internet: String, sessionDetails: String = "") {
        this.network = network
        contentDescription = listOfNotNull(device, network, session, country, city, internet).joinToString(" · ")
        invalidate()
    }

    fun setExit(country: String?, city: String?, countryCode: String?, latitude: Double?, longitude: Double?) {
        this.country = country
        this.city = city
        val providedCode = countryCode?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
        val fallback = world.countries.firstOrNull {
            it.code.equals(providedCode, true) || (country != null && it.name.equals(country, true))
        }
        val next = providedCode ?: fallback?.code?.lowercase(Locale.ROOT)
            ?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
        if (next != code) {
            flag = next?.let {
                runCatching { context.assets.open("journey/flags/$it.png").use(BitmapFactory::decodeStream) }.getOrNull()
            }
            code = next
        }
        this.country = next?.let {
            Locale.forLanguageTag("und-${it.uppercase(Locale.ROOT)}")
                .getDisplayCountry(Locale.forLanguageTag(if (persian) "fa" else "en"))
        }?.takeIf { it.isNotBlank() }
            ?: country?.takeIf { it.isNotBlank() }
            ?: fallback?.name
            ?: countryCode?.uppercase(Locale.ROOT)
        val latVal = latitude?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: fallback?.lat
        val lonVal = longitude?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: fallback?.lon
        this.latitude = latVal
        this.longitude = lonVal
        val targetKey = next ?: this.country
        if (this.country == null || latVal == null || lonVal == null) {
            focusedCode = null
            focusAnimator?.cancel()
            focusAnimator = null
            if (viewZoom != 1.0f || abs(viewLat - 16.0) > 0.1 || viewFocusExpand != 0f) {
                viewLat = 16.0
                viewZoom = 1.0f
                viewFocusExpand = 0f
            }
            syncGlobeMotion()
        } else if (targetKey != focusedCode) {
            focusedCode = targetKey
            val (tLon, tLat, tZoom) = computeFocusCamera(next, latVal, lonVal)
            idleSpinAnimator?.cancel()
            idleSpinAnimator = null
            focusAnimator?.cancel()
            val canAnimate = isAttachedToWindow && isLaidOut && isShown &&
                windowVisibility == VISIBLE && PresentationMotion.enabled(context)
            if (canAnimate) {
                val startLon = viewLon
                val dLon = shortestLonDelta(startLon, tLon)
                val startLat = viewLat
                val startZoom = viewZoom
                val startExpand = viewFocusExpand
                focusAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1650L
                    interpolator = DecelerateInterpolator(2.0f)
                    addUpdateListener { anim ->
                        val f = anim.animatedFraction
                        // Calm smooth spin first, followed by dual map + sphere zoom settling gently
                        val spinF = (f / 0.85f).coerceIn(0f, 1f)
                        val smoothSpin = spinF * spinF * (3f - 2f * spinF)
                        val zoomF = ((f - 0.10f) / 0.90f).coerceIn(0f, 1f)
                        val smoothZoom = zoomF * zoomF * (3f - 2f * zoomF)
                        viewLon = normalizeLon(startLon + dLon * smoothSpin)
                        viewLat = startLat + (tLat - startLat) * smoothSpin
                        viewZoom = startZoom + (tZoom - startZoom) * smoothZoom
                        viewFocusExpand = startExpand + (1f - startExpand) * smoothZoom
                        invalidate()
                    }
                    start()
                }
            } else {
                viewLon = tLon
                viewLat = tLat
                viewZoom = tZoom
                viewFocusExpand = 1f
            }
        }
        contentDescription = listOfNotNull(
            tr("Your device", "دستگاه شما"),
            network,
            this.country,
            city,
            tr("Approximate public exit location", "موقعیت تقریبی خروجی عمومی"),
        ).joinToString(" · ")
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val maxRadius = w * 0.452f
        val cy = w * 0.475f
        val node = min(context.dp(17).toFloat(), w * 0.052f)
        val sy = cy + maxRadius * 0.64f
        val labelY = sy + node + min(context.dp(17).toFloat(), w * 0.048f)
        val networkY = labelY + min(context.dp(15).toFloat(), w * 0.042f)
        val desiredH = max(cy + maxRadius + context.dp(16), networkY + context.dp(12))
            .toInt()
            .coerceAtMost((w * 1.08f).toInt())
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
    }

    private data class Projected(val x: Float, val y: Float, val z: Double)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.50f
        val cy = w * 0.475f
        val radius = w * (0.405f + 0.047f * viewFocusExpand)
        val d = resources.displayMetrics.density

        val centerLon = viewLon
        val tilt = Math.toRadians(viewLat)
        val sinTilt = sin(tilt)
        val cosTilt = cos(tilt)
        val projRadius = radius * viewZoom

        fun project(lon: Double, lat: Double): Projected {
            val a = Math.toRadians(lon - centerLon)
            val b = Math.toRadians(lat)
            val cosB = cos(b)
            val sinB = sin(b)
            val cosA = cos(a)
            val z = sinB * sinTilt + cosB * cosA * cosTilt
            return Projected(
                x = cx + projRadius * (cosB * sin(a)).toFloat(),
                y = cy - projRadius * (sinB * cosTilt - cosB * cosA * sinTilt).toFloat(),
                z = z,
            )
        }

        // 1. Subtle outer atmospheric halo & gaming tactical framing
        if (gamingMode) {
            drawGamingViewportFrame(canvas, cx, cy, radius, d)
        } else {
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx,
                cy,
                radius * 1.24f,
                intArrayOf(
                    palette.primary.scaleAlpha(if (palette.isLight) 0.14f else 0.16f),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy, radius * 1.24f, paint)
            paint.shader = null
        }

        // 2. Back half of tilted orbital ring (behind globe)
        drawOrbitalRing(canvas, cx, cy, radius, frontHalf = false, d = d)

        // 3. 3D Holographic Sphere Core
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx - radius * 0.34f,
            cy - radius * 0.34f,
            radius * 1.48f,
            intArrayOf(
                blend(palette.background, palette.primary, if (palette.isLight) 0.16f else if (gamingMode) 0.18f else 0.24f),
                blend(palette.background, palette.elevated, if (palette.isLight) 0.65f else 0.85f),
                palette.background,
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null

        val globeClip = Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(globeClip)

        // 4. Back-hemisphere faint graticule for 3D glass-sphere depth
        drawGraticule(canvas, front = false, d = d) { lon, lat -> project(lon, lat) }

        // 5. Front-hemisphere continent glow outlines (crisper stroke at higher regional zoom)
        val borderStrokeDp = (0.55f + ((viewZoom - 2.0f) / 14.0f).coerceIn(0f, 0.45f))
        val borderAlphaBoost = (((viewZoom - 2.5f) / 10.0f).coerceIn(0f, 1f) * 35f).toInt()
        for (land in world.countries) {
            for (ring in land.rings) {
                pathWork.reset()
                var started = false
                for (coord in ring) {
                    val v = project(coord[0], coord[1])
                    if (v.z >= -0.02) {
                        if (!started) {
                            pathWork.moveTo(v.x, v.y)
                            started = true
                        } else {
                            pathWork.lineTo(v.x, v.y)
                        }
                    } else if (started) {
                        pathWork.close()
                        started = false
                    }
                }
                if (started) pathWork.close()
                paint.style = Paint.Style.FILL
                paint.color = blend(
                    palette.background,
                    palette.primary,
                    if (palette.isLight) 0.16f else if (gamingMode) 0.13f else 0.17f,
                )
                paint.alpha = if (gamingMode) 150 else 165
                canvas.drawPath(pathWork, paint)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = d * borderStrokeDp
                paint.color = palette.primary
                paint.alpha = (if (palette.isLight) 75 else if (gamingMode) 95 else 82) + borderAlphaBoost
                canvas.drawPath(pathWork, paint)
            }
        }
        paint.alpha = 255

        // 6. Front-hemisphere subtle latitude/longitude lines
        drawGraticule(canvas, front = true, d = d) { lon, lat -> project(lon, lat) }

        // 7. 3D Holographic Dot-Matrix Layer (gracefully fades out at deep regional zoom so borders stay clean)
        val dotFade = ((8.8f - viewZoom) / 4.8f).coerceIn(0f, 1f)
        if (dotFade > 0.02f) {
            paint.style = Paint.Style.FILL
            val dots = world.dots
            var idx = 0
            while (idx < dots.size) {
                val lon = dots[idx].toDouble()
                val lat = dots[idx + 1].toDouble()
                val isLand = dots[idx + 2] > 0.5f
                idx += 3
                val v = project(lon, lat)
                if (v.z < 0.02) continue
                val depth = v.z.toFloat().coerceIn(0f, 1f)
                if (isLand) {
                    paint.color = if (gamingMode && depth > 0.72f) {
                        blend(palette.primary, palette.text, 0.25f)
                    } else {
                        palette.primary
                    }
                    paint.alpha = (((0.28f + 0.70f * depth) * 255) * dotFade).toInt().coerceIn(0, 245)
                    canvas.drawCircle(v.x, v.y, d * (0.85f + 0.75f * depth), paint)
                } else if (depth > 0.22f) {
                    paint.color = palette.secondary
                    paint.alpha = (depth * (if (palette.isLight) 42 else 36) * dotFade).toInt()
                    canvas.drawCircle(v.x, v.y, d * 0.65f, paint)
                }
            }
            paint.alpha = 255
        }

        // 7b. Destination country silhouette filled with its full flag per landmass cluster
        // (keeps Metropolitan France, contiguous USA, mainland Norway, etc. undistorted by distant territories)
        val activeCode = code
        val activeFlag = flag
        if (country != null && activeCode != null) {
            val selectedLand = world.countries.firstOrNull { it.code.equals(activeCode, true) }
            if (selectedLand != null) {
                for (cluster in selectedLand.clusters) {
                    countryPath.reset()
                    countryBox.set(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
                    var hasAnyPoint = false
                    for (ring in cluster.rings) {
                        var started = false
                        for (coord in ring) {
                            val v = project(coord[0], coord[1])
                            if (v.z >= -0.04) {
                                if (!started) {
                                    countryPath.moveTo(v.x, v.y)
                                    started = true
                                } else {
                                    countryPath.lineTo(v.x, v.y)
                                }
                                if (v.x < countryBox.left) countryBox.left = v.x
                                if (v.y < countryBox.top) countryBox.top = v.y
                                if (v.x > countryBox.right) countryBox.right = v.x
                                if (v.y > countryBox.bottom) countryBox.bottom = v.y
                                hasAnyPoint = true
                            } else if (started) {
                                countryPath.close()
                                started = false
                            }
                        }
                        if (started) countryPath.close()
                    }
                    if (!hasAnyPoint || countryBox.width() <= 2f || countryBox.height() <= 2f) continue
                    if (activeFlag != null) {
                        canvas.save()
                        canvas.clipPath(countryPath)
                        flagDstRect.set(countryBox)
                        flagPaint.alpha = 240
                        // Draw the full flag without center-cropping so vertical tricolors (FR/BE) and cantons (US) stay complete
                        canvas.drawBitmap(activeFlag, null, flagDstRect, flagPaint)
                        flagPaint.alpha = 255
                        // Subtle holographic glass tint so the flag sits naturally inside the 3D sphere
                        paint.style = Paint.Style.FILL
                        paint.color = palette.primary
                        paint.alpha = if (palette.isLight) 14 else 18
                        canvas.drawPath(countryPath, paint)
                        canvas.restore()
                    } else {
                        paint.style = Paint.Style.FILL
                        paint.color = palette.primary
                        paint.alpha = 115
                        canvas.drawPath(countryPath, paint)
                    }
                    val minDim = min(countryBox.width(), countryBox.height())
                    val glowWidth = d * (minDim / (d * 26f)).coerceIn(1.8f, 3.4f)
                    val rimWidth = d * (minDim / (d * 54f)).coerceIn(0.95f, 1.35f)
                    paint.style = Paint.Style.STROKE
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.strokeWidth = glowWidth
                    paint.color = palette.primary
                    paint.alpha = 95
                    canvas.drawPath(countryPath, paint)

                    paint.strokeWidth = rimWidth
                    paint.color = blend(palette.primary, Color.WHITE, 0.58f)
                    paint.alpha = 242
                    canvas.drawPath(countryPath, paint)
                    paint.alpha = 255
                }
            }
        }

        // 8. Fresnel inner atmospheric rim inside the globe
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d * 6f
        paint.color = palette.primary
        paint.alpha = if (palette.isLight) 26 else 36
        canvas.drawCircle(cx, cy, radius - d * 2f, paint)
        paint.alpha = 255

        canvas.restore()

        // Crisp outer rim + degree ticks
        paint.style = Paint.Style.STROKE
        paint.color = if (gamingMode) palette.primary.scaleAlpha(0.75f) else palette.lineStrong
        paint.strokeWidth = d * (if (gamingMode) 1.35f else 1.0f)
        canvas.drawCircle(cx, cy, radius, paint)

        if (gamingMode) {
            drawPerimeterTicks(canvas, cx, cy, radius, d)
        }

        // 9. Front half of tilted orbital ring + animated orbital beacon
        drawOrbitalRing(canvas, cx, cy, radius, frontHalf = true, d = d)

        // 10. Device anchor & Exit anchor + 3D Elevated Flight Route (computed for bounds contracts)
        val node = min(context.dp(17).toFloat(), w * 0.052f)
        val inset = min(context.dp(6).toFloat(), w * 0.02f)
        val sx = cx - radius * 0.78f
        val sy = cy + radius * 0.64f

        var ex = cx
        var ey = cy
        val latVal = latitude
        val lonVal = longitude
        if (latVal != null && lonVal != null) {
            val projectedExit = project(lonVal, latVal)
            ex = projectedExit.x.coerceIn(inset + node, w - inset - node)
            ey = projectedExit.y.coerceIn(inset + node, cy + radius * 0.62f)
            if (country != null && !directExit && hypot(ex - sx, ey - sy) < node * 3.4f) {
                ex = (sx + node * 3.5f).coerceAtMost(w - inset - node)
                ey = (sy - node * 2.1f).coerceAtLeast(inset + node)
            }
        }

        // Compute upward-arching 3D trajectory (kept in `route` Path for collision checks & test contracts)
        val midX = (sx + ex) * 0.5f
        val lift = radius * 0.42f + hypot(ex - sx, ey - sy) * 0.15f
        val ctrlY = (min(sy, ey) - lift).coerceAtLeast(cy - radius * 0.94f)
        val ctrlX = midX + (cx - midX) * 0.24f
        route.reset()
        route.moveTo(sx, sy)
        route.quadTo(ctrlX, ctrlY, ex, ey)
        measure.setPath(route, false)

        // Bounds registration & collision-free card geometry (kept updated cleanly without cluttering the map canvas)
        val labelY = sy + node + min(context.dp(17).toFloat(), w * 0.048f)
        val networkY = labelY + min(context.dp(15).toFloat(), w * 0.042f)
        val labelWidth = min(w * 0.34f, context.dp(144).toFloat())
        val labelX = sx.coerceIn(labelWidth * 0.5f + inset, w - labelWidth * 0.5f - inset)

        val gap = min(context.dp(8).toFloat(), w * 0.025f)
        exitBounds = RectF(ex - node - gap * 0.5f, ey - node - gap * 0.5f, ex + node + gap * 0.5f, ey + node + gap * 0.5f)
        deviceBounds = RectF(sx - node - gap * 0.5f, sy - node - gap * 0.5f, sx + node + gap * 0.5f, sy + node + gap * 0.5f)
        captionBounds = RectF(
            labelX - labelWidth * 0.5f,
            labelY - context.dp(14),
            labelX + labelWidth * 0.5f,
            networkY + context.dp(5),
        )
        val cardW = min(w * 0.38f, context.dp(152).toFloat())
        val cardH = min(w * 0.145f, context.dp(52).toFloat())
        cardBounds = pickExitCardBounds(
            w = w,
            h = h,
            cx = cx,
            cy = cy,
            radius = radius,
            ex = ex,
            ey = ey,
            node = node,
            inset = inset,
            cardW = cardW,
            cardH = cardH,
            d = d,
        )

        val hasCountry = country != null
        val isTunnelVisual = hasCountry && !directExit
        val isDirectVisual = hasCountry && directExit

        // 11. Draw Tunnel comet + device node ONLY when checked via an active VPN tunnel
        if (isTunnelVisual) {
            val totalLen = measure.length
            if (totalLen > 1f) {
                val headPos = if (pulse.animator != null) pulse.position.coerceIn(0f, 1f) else 0.72f
                val cometOpacity = if (pulse.animator != null) pulse.opacity.coerceIn(0f, 1f) else 0.85f
                val tailLen = min(totalLen * 0.58f, d * 112f)
                val headAt = totalLen * headPos
                val tailSegments = 10
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                for (seg in 0 until tailSegments) {
                    val t0 = seg / tailSegments.toFloat()
                    val t1 = (seg + 1) / tailSegments.toFloat()
                    val segStart = (headAt - tailLen * (1f - t0)).coerceAtLeast(0f)
                    val segEnd = (headAt - tailLen * (1f - t1)).coerceAtLeast(0f)
                    if (segEnd <= segStart + 0.2f) continue
                    trail.reset()
                    measure.getSegment(segStart, segEnd, trail, true)
                    val taper = t1 * t1
                    paint.color = palette.primary
                    paint.alpha = (taper * 78f * cometOpacity).toInt().coerceIn(0, 110)
                    paint.strokeWidth = d * (1.8f + 7.2f * t1)
                    canvas.drawPath(trail, paint)

                    paint.color = blend(palette.primary, Color.WHITE, 0.35f + 0.48f * t1)
                    paint.alpha = (taper * 238f * cometOpacity).toInt().coerceIn(0, 245)
                    paint.strokeWidth = d * (0.4f + 2.5f * t1)
                    canvas.drawPath(trail, paint)
                }
                paint.style = Paint.Style.FILL
                for (spark in 1..4) {
                    val spAt = (headAt - tailLen * (spark * 0.17f)).coerceAtLeast(0f)
                    if (spAt > 0f && measure.getPosTan(spAt, point, null)) {
                        val drift = (if (spark % 2 == 0) 1f else -1f) * d * (1.8f + spark * 0.9f)
                        val sAlpha = ((1f - spark * 0.20f) * 155f * cometOpacity).toInt().coerceIn(0, 180)
                        paint.color = blend(palette.primary, Color.WHITE, 0.65f)
                        paint.alpha = sAlpha
                        canvas.drawCircle(point[0] + drift * 0.4f, point[1] + drift, d * (1.35f - spark * 0.20f), paint)
                    }
                }
                if (measure.getPosTan(headAt, point, null)) {
                    paint.style = Paint.Style.FILL
                    paint.color = palette.primary
                    paint.alpha = (72f * cometOpacity).toInt().coerceIn(0, 95)
                    canvas.drawCircle(point[0], point[1], d * 9.5f, paint)
                    paint.alpha = (155f * cometOpacity).toInt().coerceIn(0, 185)
                    canvas.drawCircle(point[0], point[1], d * 4.8f, paint)
                    paint.color = Color.WHITE
                    paint.alpha = (250f * cometOpacity).toInt().coerceIn(0, 255)
                    canvas.drawCircle(point[0], point[1], d * 2.3f, paint)
                }
                paint.alpha = 255
            }

            drawText(canvas, tr("Your device", "دستگاه شما"), labelX, labelY, 13f, true, palette.text, labelWidth)
            drawText(canvas, network, labelX, networkY, 11f, false, palette.textSecondary, labelWidth)
            drawEndpointNode(canvas, sx, sy, node, active = true, d = d)

            paint.style = Paint.Style.STROKE
            paint.color = palette.primary
            paint.strokeWidth = d * 1.6f
            val phone = RectF(sx - node * 0.28f, sy - node * 0.50f, sx + node * 0.28f, sy + node * 0.50f)
            canvas.drawRoundRect(phone, d * 3f, d * 3f, paint)
            canvas.drawLine(sx - node * 0.09f, sy + node * 0.34f, sx + node * 0.09f, sy + node * 0.34f, paint)
        }

        // 12. Destination pinpoint (no round flag circle or floating banner covering the country)
        if (hasCountry) {
            val wavePhase = if (pulse.animator != null) pulse.phase.coerceIn(0f, 1f) else 0.35f
            if (isDirectVisual || pulse.animator != null) {
                val maxWave = d * (if (isDirectVisual) 22f else 15f)
                for (waveIdx in 0..1) {
                    val phase = (wavePhase + waveIdx * 0.5f) % 1f
                    val alpha = ((1f - phase) * (if (isDirectVisual) 135f else 95f)).toInt().coerceIn(0, 160)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = d * (1.5f - phase * 0.7f)
                    paint.color = palette.primary
                    paint.alpha = alpha
                    canvas.drawCircle(ex, ey, d * 3.5f + maxWave * phase, paint)
                }
            }
            paint.style = Paint.Style.FILL
            paint.color = palette.primary
            paint.alpha = 72
            canvas.drawCircle(ex, ey, d * 8.2f, paint)
            paint.alpha = 185
            canvas.drawCircle(ex, ey, d * 4.4f, paint)
            paint.color = Color.WHITE
            paint.alpha = 248
            canvas.drawCircle(ex, ey, d * 2.1f, paint)
            paint.alpha = 255
        } else {
            // Unchecked idle globe: sleek unobtrusive holographic center reticle
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d * 1.15f
            paint.color = palette.primary
            paint.alpha = 105
            canvas.drawCircle(cx, cy, d * 16f, paint)
            paint.alpha = 45
            canvas.drawCircle(cx, cy, d * 26f, paint)
            paint.alpha = 255
            drawText(canvas, "?", cx, cy + d * 5.2f, 15f, true, palette.primary.scaleAlpha(0.85f))
        }
    }

    private fun pickExitCardBounds(
        w: Float,
        h: Float,
        cx: Float,
        cy: Float,
        radius: Float,
        ex: Float,
        ey: Float,
        node: Float,
        inset: Float,
        cardW: Float,
        cardH: Float,
        d: Float,
    ): RectF {
        val candidates = ArrayList<RectF>(64)
        val pad = max(context.dp(8).toFloat(), node * 0.35f)
        val dirs = listOf(
            1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f,
            0.85f to 0.85f, -0.85f to 0.85f, 0.85f to -0.85f, -0.85f to -0.85f,
            1f to 0.45f, -1f to 0.45f, 1f to -0.45f, -1f to -0.45f,
            0.45f to 1f, -0.45f to 1f, 0.45f to -1f, -0.45f to -1f,
        )
        for (scale in listOf(1f, 1.35f, 1.75f)) {
            for ((dxU, dyU) in dirs) {
                val ccx = ex + dxU * (node + pad * scale + cardW * 0.5f * (if (abs(dxU) > 0.3f) abs(dxU) else 0f))
                val ccy = ey + dyU * (node + pad * scale + cardH * 0.5f * (if (abs(dyU) > 0.3f) abs(dyU) else 0f))
                val left = (ccx - cardW * 0.5f).coerceIn(inset, max(inset, w - cardW - inset))
                val top = (ccy - cardH * 0.5f).coerceIn(inset, max(inset, h - cardH - inset))
                candidates.add(RectF(left, top, left + cardW, top + cardH))
            }
        }
        val leftAnchors = listOf(ex - cardW * 0.5f, ex + node + pad, ex - node - pad - cardW, inset, w - cardW - inset)
        val topAnchors = listOf(ey + node + pad, ey - node - pad - cardH, cy + radius + context.dp(6), h - cardH - inset)
        for (lt in leftAnchors) {
            for (tt in topAnchors) {
                val left = lt.coerceIn(inset, max(inset, w - cardW - inset))
                val top = tt.coerceIn(inset, max(inset, h - cardH - inset))
                candidates.add(RectF(left, top, left + cardW, top + cardH))
            }
        }

        val routeSamples = ArrayList<Pair<Float, Float>>(121)
        val len = measure.length
        val samplePos = FloatArray(2)
        for (i in 0..120) {
            if (measure.getPosTan(len * i / 120f, samplePos, null)) {
                routeSamples.add(samplePos[0] to samplePos[1])
            }
        }
        val routeMargin = max(2f, d * 2f)
        var best: RectF? = null
        var bestScore = Float.MAX_VALUE
        val expanded = RectF()
        for (cand in candidates) {
            if (RectF.intersects(cand, exitBounds) ||
                RectF.intersects(cand, deviceBounds) ||
                RectF.intersects(cand, captionBounds)
            ) {
                continue
            }
            expanded.set(
                cand.left - routeMargin,
                cand.top - routeMargin,
                cand.right + routeMargin,
                cand.bottom + routeMargin,
            )
            var hitsRoute = false
            for ((rx, ry) in routeSamples) {
                if (expanded.contains(rx, ry)) {
                    hitsRoute = true
                    break
                }
            }
            if (hitsRoute) continue

            val dist = hypot(cand.centerX() - exitBounds.centerX(), cand.centerY() - exitBounds.centerY())
            if (dist >= w * 0.39f) continue
            val globeDist = hypot(cand.centerX() - cx, cand.centerY() - cy)
            val score = dist - globeDist * 0.25f
            if (score < bestScore) {
                bestScore = score
                best = cand
            }
        }
        return best ?: candidates.firstOrNull { cand ->
            !RectF.intersects(cand, exitBounds) &&
                !RectF.intersects(cand, deviceBounds) &&
                !RectF.intersects(cand, captionBounds)
        } ?: RectF(
            (ex - cardW * 0.5f).coerceIn(inset, max(inset, w - cardW - inset)),
            (ey + node + pad).coerceIn(inset, max(inset, h - cardH - inset)),
            (ex - cardW * 0.5f).coerceIn(inset, max(inset, w - cardW - inset)) + cardW,
            (ey + node + pad).coerceIn(inset, max(inset, h - cardH - inset)) + cardH,
        )
    }

    private fun drawGraticule(
        canvas: Canvas,
        front: Boolean,
        d: Float,
        project: (Double, Double) -> Projected,
    ) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d * (if (front) 0.55f else 0.45f)
        paint.color = if (front) palette.primary else palette.secondary
        paint.alpha = if (front) (if (palette.isLight) 42 else 36) else (if (palette.isLight) 16 else 18)

        fun curve(coords: List<Pair<Double, Double>>) {
            pathWork.reset()
            var started = false
            for ((lon, lat) in coords) {
                val v = project(lon, lat)
                val visible = if (front) v.z >= 0.0 else v.z < 0.0
                if (visible) {
                    if (!started) {
                        pathWork.moveTo(v.x, v.y)
                        started = true
                    } else {
                        pathWork.lineTo(v.x, v.y)
                    }
                } else {
                    started = false
                }
            }
            canvas.drawPath(pathWork, paint)
        }

        for (lat in -60..60 step 30) {
            curve((-180..180 step 4).map { it.toDouble() to lat.toDouble() })
        }
        for (lon in -180 until 180 step 30) {
            curve((-90..90 step 4).map { lon.toDouble() to it.toDouble() })
        }
        paint.alpha = 255
    }

    private fun drawOrbitalRing(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        frontHalf: Boolean,
        d: Float,
    ) {
        val rx = radius * 1.18f
        val ry = radius * 0.30f
        canvas.save()
        canvas.rotate(-19f, cx, cy)
        val oval = RectF(cx - rx, cy - ry, cx + rx, cy + ry)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = d * (if (frontHalf) 1.3f else 0.9f)
        paint.color = palette.primary
        paint.alpha = if (frontHalf) (if (gamingMode) 155 else 120) else (if (gamingMode) 48 else 38)
        canvas.drawArc(oval, if (frontHalf) 4f else 184f, 172f, false, paint)

        if (frontHalf && pulse.animator != null) {
            val angle = Math.toRadians((10.0 + pulse.phase * 160.0))
            val satX = cx + rx * cos(angle).toFloat()
            val satY = cy + ry * sin(angle).toFloat()
            paint.style = Paint.Style.FILL
            paint.color = palette.primary
            paint.alpha = 90
            canvas.drawCircle(satX, satY, d * 4.5f, paint)
            paint.color = palette.text
            paint.alpha = 240
            canvas.drawCircle(satX, satY, d * 1.8f, paint)
        }
        paint.alpha = 255
        canvas.restore()
    }

    private fun drawPerimeterTicks(canvas: Canvas, cx: Float, cy: Float, radius: Float, d: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 24) {
            val deg = i * 15.0
            val rad = Math.toRadians(deg)
            val major = i % 6 == 0
            val inner = radius + d * 3f
            val outer = radius + d * (if (major) 9f else 5.5f)
            paint.color = palette.primary
            paint.alpha = if (major) 190 else 80
            paint.strokeWidth = d * (if (major) 1.5f else 0.9f)
            canvas.drawLine(
                cx + inner * cos(rad).toFloat(),
                cy + inner * sin(rad).toFloat(),
                cx + outer * cos(rad).toFloat(),
                cy + outer * sin(rad).toFloat(),
                paint,
            )
        }
        paint.alpha = 255
    }

    private fun drawGamingViewportFrame(canvas: Canvas, cx: Float, cy: Float, radius: Float, d: Float) {
        val left = cx - radius * 1.24f
        val right = cx + radius * 1.24f
        val top = cy - radius * 1.12f
        val bottom = cy + radius * 1.06f
        val len = d * 14f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.SQUARE
        paint.strokeWidth = d * 1.6f
        paint.color = palette.primary
        paint.alpha = 185
        // Top-left
        canvas.drawLine(left, top + len, left, top, paint)
        canvas.drawLine(left, top, left + len, top, paint)
        // Top-right
        canvas.drawLine(right - len, top, right, top, paint)
        canvas.drawLine(right, top, right, top + len, paint)
        // Bottom-left
        canvas.drawLine(left, bottom - len, left, bottom, paint)
        canvas.drawLine(left, bottom, left + len, bottom, paint)
        // Bottom-right
        canvas.drawLine(right - len, bottom, right, bottom, paint)
        canvas.drawLine(right, bottom, right, bottom - len, paint)
        paint.alpha = 255
    }

    private fun drawEndpointNode(canvas: Canvas, x: Float, y: Float, node: Float, active: Boolean, d: Float) {
        paint.style = Paint.Style.FILL
        paint.color = palette.primary
        paint.alpha = if (active) 36 else 18
        canvas.drawCircle(x, y, node + d * 7f, paint)

        paint.alpha = 255
        paint.color = palette.elevated
        canvas.drawCircle(x, y, node + d * 3.5f, paint)

        paint.style = Paint.Style.STROKE
        paint.color = if (active) palette.primary else palette.lineStrong
        paint.strokeWidth = d * (if (gamingMode) 1.5f else 1.2f)
        canvas.drawCircle(x, y, node, paint)

        paint.color = if (gamingMode) palette.primary.scaleAlpha(0.42f) else palette.lineStrong
        paint.strokeWidth = d * 0.9f
        canvas.drawCircle(x, y, node + d * 4.2f, paint)
    }

    private fun drawText(
        c: Canvas,
        text: String,
        x: Float,
        y: Float,
        size: Float,
        bold: Boolean,
        color: Int,
        maxWidth: Float = width.toFloat(),
    ) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = 255
        paint.shader = null
        paint.textSize = size * resources.displayMetrics.scaledDensity
        paint.typeface = ToTypography.typeface(context, if (bold) Typeface.BOLD else Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        var line = text
        while (line.length > 1 && paint.measureText(line) > maxWidth) line = line.dropLast(2) + "…"
        c.drawText(line, x, y, paint)
    }

    private fun blend(a: Int, b: Int, f: Float): Int = Color.rgb(
        (Color.red(a) * (1 - f) + Color.red(b) * f).toInt(),
        (Color.green(a) * (1 - f) + Color.green(b) * f).toInt(),
        (Color.blue(a) * (1 - f) + Color.blue(b) * f).toInt(),
    )

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pulse.attach()
        syncGlobeMotion()
    }

    override fun onDetachedFromWindow() {
        idleSpinAnimator?.cancel()
        idleSpinAnimator = null
        focusAnimator?.cancel()
        focusAnimator = null
        pulse.detach()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        pulse.sync()
        syncGlobeMotion()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            pulse.sync()
            syncGlobeMotion()
        } else {
            pulse.stop()
            idleSpinAnimator?.cancel()
            idleSpinAnimator = null
            focusAnimator?.cancel()
            focusAnimator = null
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        pulse.sync()
        syncGlobeMotion()
    }

    private data class RingCluster(
        val rings: List<List<DoubleArray>>,
        val area: Double,
        val minLon: Double,
        val maxLon: Double,
        val minLat: Double,
        val maxLat: Double,
        val centerLon: Double,
        val centerLat: Double,
    )

    private data class Country(
        val code: String,
        val name: String,
        val lon: Double,
        val lat: Double,
        val rings: List<List<DoubleArray>>,
        val clusters: List<RingCluster>,
        val minLon: Double,
        val maxLon: Double,
        val minLat: Double,
        val maxLat: Double,
    )

    private class World(
        val countries: List<Country>,
        val dots: FloatArray,
    ) {
        companion object {
            @Volatile
            private var cached: World? = null

            private fun buildClusters(rings: List<List<DoubleArray>>): List<RingCluster> {
                data class RingStat(
                    val ring: List<DoubleArray>,
                    val area: Double,
                    val minLon: Double,
                    val maxLon: Double,
                    val minLat: Double,
                    val maxLat: Double,
                    val cLon: Double,
                    val cLat: Double,
                )

                val stats = rings.mapNotNull { ring ->
                    if (ring.size < 3) return@mapNotNull null
                    var rMinLon = 180.0
                    var rMaxLon = -180.0
                    var rMinLat = 90.0
                    var rMaxLat = -90.0
                    for (p in ring) {
                        if (p[0] < rMinLon) rMinLon = p[0]
                        if (p[0] > rMaxLon) rMaxLon = p[0]
                        if (p[1] < rMinLat) rMinLat = p[1]
                        if (p[1] > rMaxLat) rMaxLat = p[1]
                    }
                    if (rMaxLon - rMinLon > 200.0) {
                        rMinLon = 360.0
                        rMaxLon = 0.0
                        for (p in ring) {
                            val sl = if (p[0] < 0.0) p[0] + 360.0 else p[0]
                            if (sl < rMinLon) rMinLon = sl
                            if (sl > rMaxLon) rMaxLon = sl
                        }
                    }
                    val midLon = (rMinLon + rMaxLon) * 0.5
                    val cLon = if (midLon > 180.0) midLon - 360.0 else midLon
                    val cLat = (rMinLat + rMaxLat) * 0.5
                    val cosLat = cos(Math.toRadians(cLat)).coerceAtLeast(0.2)
                    var area = 0.0
                    for (i in ring.indices) {
                        val p1 = ring[i]
                        val p2 = ring[(i + 1) % ring.size]
                        var dx = p2[0] - p1[0]
                        if (dx > 180.0) dx -= 360.0
                        if (dx < -180.0) dx += 360.0
                        area += (p1[0] * p2[1] - (p1[0] + dx) * p1[1])
                    }
                    RingStat(ring, abs(area) * 0.5 * cosLat, rMinLon, rMaxLon, rMinLat, rMaxLat, cLon, cLat)
                }.sortedByDescending { it.area }

                class MutableCluster(s: RingStat) {
                    val rings = ArrayList<List<DoubleArray>>().apply { add(s.ring) }
                    var area = s.area
                    var minLon = s.minLon
                    var maxLon = s.maxLon
                    var minLat = s.minLat
                    var maxLat = s.maxLat
                    var cLat = s.cLat
                }

                val groups = ArrayList<MutableCluster>()
                for (s in stats) {
                    var target: MutableCluster? = null
                    for (g in groups) {
                        val dx = max(0.0, max(s.minLon - g.maxLon, g.minLon - s.maxLon))
                        val dy = max(0.0, max(s.minLat - g.maxLat, g.minLat - s.maxLat))
                        val avgLat = (s.cLat + g.cLat) * 0.5
                        val dxScaled = dx * cos(Math.toRadians(avgLat)).coerceAtLeast(0.25)
                        if (hypot(dxScaled, dy) <= 3.2) {
                            target = g
                            break
                        }
                    }
                    if (target != null) {
                        target.rings.add(s.ring)
                        target.area += s.area
                        if (s.minLon < target.minLon) target.minLon = s.minLon
                        if (s.maxLon > target.maxLon) target.maxLon = s.maxLon
                        if (s.minLat < target.minLat) target.minLat = s.minLat
                        if (s.maxLat > target.maxLat) target.maxLat = s.maxLat
                        target.cLat = (target.minLat + target.maxLat) * 0.5
                    } else {
                        groups.add(MutableCluster(s))
                    }
                }
                return groups.sortedByDescending { it.area }.map { g ->
                    val midLon = (g.minLon + g.maxLon) * 0.5
                    RingCluster(
                        rings = g.rings,
                        area = g.area,
                        minLon = g.minLon,
                        maxLon = g.maxLon,
                        minLat = g.minLat,
                        maxLat = g.maxLat,
                        centerLon = if (midLon > 180.0) midLon - 360.0 else midLon,
                        centerLat = g.cLat,
                    )
                }
            }

            fun read(context: Context): World = cached ?: synchronized(this) {
                cached ?: run {
                    val array = JSONArray(context.assets.open("journey/world.json").bufferedReader().use { it.readText() })
                    val countries = (0 until array.length()).map { i ->
                        val item = array.getJSONObject(i)
                        val ringsJson = item.getJSONArray("rings")
                        var minLon = 180.0
                        var maxLon = -180.0
                        var minLat = 90.0
                        var maxLat = -90.0
                        val rings = (0 until ringsJson.length()).map { n ->
                            val ringJson = ringsJson.getJSONArray(n)
                            (0 until ringJson.length()).map { j ->
                                val p = ringJson.getJSONArray(j)
                                val lon = p.getDouble(0)
                                val lat = p.getDouble(1)
                                if (lon < minLon) minLon = lon
                                if (lon > maxLon) maxLon = lon
                                if (lat < minLat) minLat = lat
                                if (lat > maxLat) maxLat = lat
                                doubleArrayOf(lon, lat)
                            }
                        }
                        Country(
                            code = item.getString("code"),
                            name = item.getString("name"),
                            lon = item.getDouble("lon"),
                            lat = item.getDouble("lat"),
                            rings = rings,
                            clusters = buildClusters(rings),
                            minLon = minLon,
                            maxLon = maxLon,
                            minLat = minLat,
                            maxLat = maxLat,
                        )
                    }
                    val dots = buildSphereMatrix(countries)
                    World(countries, dots).also { cached = it }
                }
            }

            private fun pointInRing(lon: Double, lat: Double, ring: List<DoubleArray>): Boolean {
                var inside = false
                var j = ring.size - 1
                for (i in ring.indices) {
                    val xi = ring[i][0]
                    val yi = ring[i][1]
                    val xj = ring[j][0]
                    val yj = ring[j][1]
                    if ((yi > lat) != (yj > lat) &&
                        lon < (xj - xi) * (lat - yi) / ((yj - yi).takeIf { abs(it) > 1e-9 } ?: 1e-9) + xi
                    ) {
                        inside = !inside
                    }
                    j = i
                }
                return inside
            }

            private fun isLand(lon: Double, lat: Double, countries: List<Country>): Boolean {
                for (c in countries) {
                    if (lon < c.minLon || lon > c.maxLon || lat < c.minLat || lat > c.maxLat) continue
                    for (ring in c.rings) {
                        if (pointInRing(lon, lat, ring)) return true
                    }
                }
                return false
            }

            private fun buildSphereMatrix(countries: List<Country>): FloatArray {
                val out = ArrayList<Float>(4200)
                var lat = -64.0
                while (lat <= 78.0) {
                    val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.28)
                    val lonStep = (4.8 / cosLat).coerceIn(4.8, 16.0)
                    var lon = -180.0
                    while (lon < 180.0) {
                        val land = isLand(lon, lat, countries)
                        if (land || ((abs(lat).toInt() % 12 == 0) && (abs(lon).toInt() % 15 == 0))) {
                            out.add(lon.toFloat())
                            out.add(lat.toFloat())
                            out.add(if (land) 1f else 0f)
                        }
                        lon += lonStep
                    }
                    lat += 4.6
                }
                return out.toFloatArray()
            }
        }
    }
}
