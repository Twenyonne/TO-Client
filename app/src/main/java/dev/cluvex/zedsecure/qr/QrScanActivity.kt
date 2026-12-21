package dev.cluvex.zedsecure.qr

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import dev.cluvex.zedsecure.core.AppLog as Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat
import com.toclient.android.ui.ToAccentTheme
import com.toclient.android.ui.ToPalette
import com.google.zxing.PlanarYUVLuminanceSource
import dev.cluvex.zedsecure.R
import dev.cluvex.zedsecure.domain.config.AmneziaQr
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QrScanActivity : ComponentActivity() {
    private val decoded = AtomicBoolean(false)
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private val amneziaChunks = AmneziaQr.Assembler()

    private lateinit var surfaceView: SurfaceView
    private lateinit var hintView: TextView

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else finishWith(null)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uiPreferences = getSharedPreferences("to_client_ui", MODE_PRIVATE)
        val palette = ToAccentTheme.fromStorage(
            uiPreferences.getString("accent_theme", null),
        ).palette(uiPreferences.getBoolean("light_theme", false))

        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLight
            isAppearanceLightNavigationBars = palette.isLight
        }

        surfaceView = SurfaceView(this)
        val hint = TextView(this).apply {
            text = getString(R.string.qr_scan_hint)
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPaddingRelative(dp(12), 0, 0, 0)
            layoutDirection = resources.configuration.layoutDirection
        }

        val statusIndicator = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                color = ColorStateList.valueOf(palette.primary)
                setStroke(dp(3), ColorUtils.setAlphaComponent(palette.primary, 42))
            }
        }
        val statusPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = resources.configuration.layoutDirection
            background = glassPanel(palette, radiusDp = 20)
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(statusIndicator, LinearLayout.LayoutParams(dp(8), dp(8)))
            addView(
                hint,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        }

        val scannerLabel = TextView(this).apply {
            text = "TO CLIENT  /  QR"
            setTextColor(palette.text)
            textSize = 12f
            letterSpacing = 0.13f
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = glassPanel(palette, radiusDp = 18)
            elevation = dp(10).toFloat()
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }

        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(palette.background)
                addView(
                    surfaceView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                addView(
                    ScannerOverlayView(this@QrScanActivity, palette),
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                addView(
                    scannerLabel,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                    ).apply { topMargin = dp(24) },
                )
                addView(
                    statusPanel,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM,
                    ).apply {
                        marginStart = dp(24)
                        marginEnd = dp(24)
                        bottomMargin = dp(28)
                    },
                )
            },
        )
        hintView = hint

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener finishWith(null)
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(::provideSurface) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysisExecutor, ::analyse) }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }.onFailure {
                Log.e(TAG, "camera bind failed", it)
                finishWith(null)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun provideSurface(request: SurfaceRequest) {
        val holder = surfaceView.holder
        holder.setFixedSize(request.resolution.width, request.resolution.height)
        if (holder.surface.isValid) {
            request.provideSurface(holder.surface, ContextCompat.getMainExecutor(this)) {}
            return
        }
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                request.provideSurface(h.surface, ContextCompat.getMainExecutor(this@QrScanActivity)) {}
                h.removeCallback(this)
            }

            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = Unit
            override fun surfaceDestroyed(h: SurfaceHolder) = Unit
        })
    }

    private fun analyse(image: ImageProxy) {
        try {
            if (decoded.get()) return
            if (image.format != ImageFormat.YUV_420_888) return
            val plane = image.planes[0]
            val buffer = plane.buffer
            val width = image.width
            val height = image.height
            val data = ByteArray(width * height)
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            for (row in 0 until height) {
                val rowStart = row * rowStride
                val outputStart = row * width
                for (column in 0 until width) {
                    data[outputStart + column] = buffer.get(rowStart + column * pixelStride)
                }
            }

            val source = PlanarYUVLuminanceSource(
                data, width, height, 0, 0, width, height, false,
            )
            val resultText = QrLuminanceDecoder.decode(source) ?: return

            if (AmneziaQr.chunk(resultText) != null) {
                val whole = amneziaChunks.offer(resultText)
                if (whole == null) {
                    val have = amneziaChunks.received
                    val want = amneziaChunks.expected
                    runOnUiThread {
                        hintView.text = getString(R.string.qr_scan_chunk_progress, have, want)
                    }
                    return
                }
                if (decoded.compareAndSet(false, true)) runOnUiThread { finishWith(whole) }
                return
            }

            if (decoded.compareAndSet(false, true)) {
                runOnUiThread { finishWith(resultText) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "frame decode failed: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun finishWith(text: String?) {
        setResult(
            if (text == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Intent().putExtra(EXTRA_RESULT, text),
        )
        finish()
    }

    override fun onDestroy() {
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "QrScan"
        const val EXTRA_RESULT = "qr_result"
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun glassPanel(palette: ToPalette, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(ColorUtils.setAlphaComponent(palette.glassStrong, if (palette.isLight) 224 else 218))
            setStroke(dp(1), ColorUtils.setAlphaComponent(palette.primary, 76))
        }
}

private class ScannerOverlayView(
    context: android.content.Context,
    private val palette: ToPalette,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val frame = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corners = Path()
    private var scanProgress = 0.08f
    private val animator = android.animation.ValueAnimator.ofFloat(0.08f, 0.92f).apply {
        duration = 2_250L
        repeatCount = android.animation.ValueAnimator.INFINITE
        repeatMode = android.animation.ValueAnimator.RESTART
        interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        addUpdateListener {
            scanProgress = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        val horizontalMargin = dp(34)
        val availableWidth = (width - horizontalMargin * 2).coerceAtLeast(0f)
        val side = minOf(availableWidth, height * 0.39f, dp(348))
        val centerY = height * 0.47f
        frame.set(
            (width - side) / 2f,
            centerY - side / 2f,
            (width + side) / 2f,
            centerY + side / 2f,
        )
        rebuildCorners()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawCameraScrim(canvas)
        drawFrame(canvas)
        drawScanLine(canvas)
    }

    private fun drawCameraScrim(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.argb(if (palette.isLight) 88 else 112, 0, 0, 0)
        canvas.drawRect(0f, 0f, width.toFloat(), frame.top, paint)
        canvas.drawRect(0f, frame.bottom, width.toFloat(), height.toFloat(), paint)
        canvas.drawRect(0f, frame.top, frame.left, frame.bottom, paint)
        canvas.drawRect(frame.right, frame.top, width.toFloat(), frame.bottom, paint)
    }

    private fun drawFrame(canvas: Canvas) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1)
        paint.color = ColorUtils.setAlphaComponent(palette.primary, 72)
        canvas.drawRoundRect(frame, dp(24), dp(24), paint)

        paint.strokeWidth = dp(3)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = ColorUtils.setAlphaComponent(palette.primary, 232)
        canvas.drawPath(corners, paint)

        val tick = dp(8)
        paint.strokeWidth = dp(1)
        paint.color = ColorUtils.setAlphaComponent(palette.primary, 120)
        canvas.drawLine(frame.centerX(), frame.top - tick, frame.centerX(), frame.top, paint)
        canvas.drawLine(frame.centerX(), frame.bottom, frame.centerX(), frame.bottom + tick, paint)
        canvas.drawLine(frame.left - tick, frame.centerY(), frame.left, frame.centerY(), paint)
        canvas.drawLine(frame.right, frame.centerY(), frame.right + tick, frame.centerY(), paint)
    }

    private fun drawScanLine(canvas: Canvas) {
        val inset = dp(22)
        val y = frame.top + inset + (frame.height() - inset * 2f) * scanProgress
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            frame.left + inset,
            y,
            frame.right - inset,
            y,
            intArrayOf(
                Color.TRANSPARENT,
                ColorUtils.setAlphaComponent(palette.primary, 208),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(
            frame.left + inset,
            y - dp(1),
            frame.right - inset,
            y + dp(1),
            dp(1),
            dp(1),
            paint,
        )
        paint.shader = null
    }

    private fun rebuildCorners() {
        corners.reset()
        val length = dp(34)
        val radius = dp(18)

        corners.moveTo(frame.left, frame.top + length)
        corners.lineTo(frame.left, frame.top + radius)
        corners.quadTo(frame.left, frame.top, frame.left + radius, frame.top)
        corners.lineTo(frame.left + length, frame.top)

        corners.moveTo(frame.right - length, frame.top)
        corners.lineTo(frame.right - radius, frame.top)
        corners.quadTo(frame.right, frame.top, frame.right, frame.top + radius)
        corners.lineTo(frame.right, frame.top + length)

        corners.moveTo(frame.right, frame.bottom - length)
        corners.lineTo(frame.right, frame.bottom - radius)
        corners.quadTo(frame.right, frame.bottom, frame.right - radius, frame.bottom)
        corners.lineTo(frame.right - length, frame.bottom)

        corners.moveTo(frame.left + length, frame.bottom)
        corners.lineTo(frame.left + radius, frame.bottom)
        corners.quadTo(frame.left, frame.bottom, frame.left, frame.bottom - radius)
        corners.lineTo(frame.left, frame.bottom - length)
    }

    private fun dp(value: Int): Float = value * density
}
