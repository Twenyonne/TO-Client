package com.toclient.android.tools

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.ui.*
import dev.cluvex.zedsecure.core.AutoSelect
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.net.NetworkInfo
import dev.cluvex.zedsecure.data.net.NetworkInfoRepository
import dev.cluvex.zedsecure.data.net.SpeedTestEngine
import dev.cluvex.zedsecure.data.net.SpeedTestPhase
import dev.cluvex.zedsecure.domain.model.ConnectionState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale

/** TO-native foreground tools; no mutation of configuration, traffic or runtime state. */
class ConnectionToolsPanel(
    private val activity: Activity,
    parent: CoroutineScope,
    private val palette: ToPalette,
    private val persian: Boolean,
    private val configs: ConfigRepository,
    private val exitLookup: suspend (Int?) -> NetworkInfo = ::freshJourneyExit,
    private val gamingMode: Boolean = false,
    private val back: () -> Unit,
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val cm = activity.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var watcher: Job? = null
    private var autoWatcher: Job? = null
    private var refresh: (() -> Unit)? = null
    private var engine: SpeedTestEngine? = null
    private var geoJob: Job? = null
    private var geo: NetworkInfo? = null
    private var geoRoute: ToolRoute? = null
    private var geoObservedAt: Long? = null
    private var lookupFailed = false
    private var journeyForeground = false
    private var journeyFlow: JourneyFlowView? = null
    private var speedPulse: SpeedGaugeView? = null
    private var speedStages: SpeedStagesView? = null
    private var speedTicker: Job? = null
    private var speedStartedAtMs: Long? = null
    private var journeyLastKey: Pair<ToolRoute, String?>? = null
    private val speed = ToolSpeedSession(scope, ::route, SystemClock::elapsedRealtime,
        test = { port, publish ->
            val current = SpeedTestEngine(port)
            engine = current
            coroutineScope {
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { current.state.collect { publish(it) } }
                try { current.run(); publish(current.state.value) }
                finally { collector.cancel(); engine = null }
            }
        }, cancelTransfer = { engine?.cancel() })

    private fun tr(en: String, fa: String) = if (persian) fa else en
    private fun capabilities(): NetworkCapabilities? = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    private fun route(): ToolRoute {
        val s = VpnManager.status.value
        val cap = capabilities()
        val connected = s.state == ConnectionState.Connected
        val port = VpnManager.activeSocksPort.takeIf { connected }
        return ToolRoute(toolTestMode(connected, s.state.isTransitioning, port,
            cap?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
            VpnManager.deviceVpnActive(), cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true),
            cm?.activeNetwork?.networkHandle, s.sessionId, port, AutoSelect.exitGeneration())
    }
    private fun modeLabel(mode: TestMode) = when (mode) {
        TestMode.Direct -> tr("Direct connection", "اتصال مستقیم")
        TestMode.Tunnel -> tr("Tunnel / VPN", "تونل / VPN")
        TestMode.Unavailable -> tr("No stable test route", "مسیر پایدار برای آزمایش موجود نیست")
    }
    private fun root(title: String, subtitle: String): Pair<View, LinearLayout> {
        val column = activity.vertical().apply {
            setPadding(activity.dp(20), activity.dp(18), activity.dp(20), activity.dp(28))
        }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            add(action(tr("Back", "بازگشت"), false, back), activity.dp(74), activity.dp(48))
            add(activity.vertical().apply {
                setPaddingRelative(activity.dp(12), 0, 0, 0)
                add(text(title, 24f, true))
                add(text(subtitle, 12f, gamingMode, if (gamingMode) palette.primary else palette.textSecondary)).margin(top = 5)
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        column.add(header).margin(bottom = 20)
        val scroll = ScrollView(activity).apply {
            setBackgroundColor(if (gamingMode && !palette.isLight) Color.TRANSPARENT else palette.background)
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            addView(column)
        }
        val rootView: View = if (gamingMode && !palette.isLight) {
            FrameLayout(activity).apply {
                setBackgroundColor(palette.background)
                addView(
                    GamingBackdropView(activity, palette),
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                addView(
                    scroll,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
        } else {
            scroll
        }
        return rootView to column
    }
    private fun text(value: String, size: Float = 14f, bold: Boolean = false, color: Int = palette.text) =
        activity.label(value, color, size, if (bold) Typeface.BOLD else Typeface.NORMAL)
    private fun card(): LinearLayout = activity.vertical().apply {
        background = if (gamingMode) {
            gamingGradientCardBackground(palette, activity.dp(12).toFloat(), active = false, strokeWidth = activity.dp(1))
        } else {
            roundedBackground(palette.glass, activity.dp(18).toFloat(), palette.line, activity.dp(1))
        }
        setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(16))
    }
    private fun action(title: String, primary: Boolean, block: () -> Unit): TextView {
        val textColor = when {
            primary && gamingMode -> Color.WHITE
            primary -> if (palette.isLight) Color.WHITE else palette.background
            else -> palette.text
        }
        val radius = activity.dp(if (gamingMode) 10 else 14).toFloat()
        val strokeColor = when {
            primary -> palette.primary
            gamingMode -> palette.primary.scaleAlpha(0.38f)
            else -> palette.lineStrong
        }
        return text(title, 15f, true, textColor).apply {
            gravity = Gravity.CENTER
            minHeight = activity.dp(48)
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
            background = roundedBackground(
                if (primary) palette.primary else palette.glassStrong,
                radius,
                strokeColor,
                activity.dp(1),
            )
            isClickable = true; isFocusable = true
            setOnClickListener { block() }
        }
    }

    fun speedView(): View {
        val (root, column) = root(
            tr("Speed test", "آزمایش سرعت"),
            if (gamingMode) tr("GAMING · LIVE TELEMETRY", "گیمینگ · سنجش زنده")
            else tr("Measured, not simulated", "اندازه‌گیری واقعی، نه شبیه‌سازی"),
        )
        val mode = text("", 14f, true, palette.primary)
        val pathDetail = text("", 12f, false, palette.textSecondary)
        val stage = text(tr("Ready", "آماده"), 18f, true)
        val gauge = SpeedGaugeView(activity).apply {
            palette = this@ConnectionToolsPanel.palette
            gamingMode = this@ConnectionToolsPanel.gamingMode
            tag = "speed:pulse"
        }
        speedPulse = gauge
        val progress = SpeedStagesView(activity).apply {
            palette = this@ConnectionToolsPanel.palette
            gamingMode = this@ConnectionToolsPanel.gamingMode
            labels = listOf(
                tr("Preparing", "آماده‌سازی"),
                tr("Ping", "پینگ"),
                tr("Download", "دریافت"),
                tr("Upload", "ارسال"),
                tr("Finalizing", "نهایی‌سازی"),
            )
            tag = "speed:stages"
        }
        speedStages = progress
        val stageDetail = activity.metricLabel("", palette.textSecondary, 12f, Typeface.NORMAL, Gravity.START, lines = 2)
        val values = List(4) { activity.metricLabel("—", palette.text, if (it < 2) 18f else 22f, gravityValue = Gravity.START) }
        val details = activity.metricLabel("", palette.textSecondary, 12f, Typeface.NORMAL, Gravity.START, lines = 2)
        lateinit var start: TextView
        start = action(tr("Start test", "شروع آزمایش"), true) { speed.start() }
        val stop = action(tr("Stop", "توقف"), false) { speed.stop() }
        start.minHeight = activity.dp(54); stop.minHeight = activity.dp(54)
        val display = card().apply {
            add(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                add(mode, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                add(text(
                    if (gamingMode) "GAMING · PULSE" else "TO / PULSE",
                    10f,
                    true,
                    if (gamingMode) palette.primary else palette.textSecondary,
                ))
            })
            pathDetail.minHeight = activity.dp(24)
            add(pathDetail).margin(top = 5)
            add(gauge, ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(236)).margin(top = 4)
            add(stage).margin(top = 4)
            add(progress, ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(42)).margin(top = 10)
            add(stageDetail).margin(top = 6)
        }
        column.add(display)
        column.add(LinearLayout(activity).apply {
            add(start, 0, activity.dp(54), 3f)
            add(stop, 0, activity.dp(54), 1f).marginRelative(start = 10)
        }).margin(top = 14)

        val captions = listOf(
            tr("Ping", "پینگ"),
            tr("Jitter", "نوسان"),
            tr("Download", "دریافت"),
            tr("Upload", "ارسال"),
        )
        val telemetryCard = card().apply {
            add(text(
                if (gamingMode) tr("TELEMETRY MATRIX", "ماتریس سنجش") else tr("Transfer result", "نتیجه انتقال"),
                11f,
                true,
                if (gamingMode) palette.primary else palette.textSecondary,
            )).margin(bottom = 12)
            for (row in 0..1) {
                if (row == 1) {
                    add(View(activity).apply {
                        setBackgroundColor(palette.line)
                    }, ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1)).margin(top = 12, bottom = 12)
                }
                add(LinearLayout(activity).apply {
                    for (col in 0..1) {
                        val index = row * 2 + col
                        if (col == 1) {
                            add(View(activity).apply {
                                setBackgroundColor(palette.line)
                            }, activity.dp(1), ViewGroup.LayoutParams.MATCH_PARENT).marginRelative(start = 10, end = 14)
                        }
                        add(activity.vertical().apply {
                            add(text(captions[index], 11f, true, palette.textSecondary))
                            add(values[index], ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).margin(top = 5)
                        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                })
            }
        }
        column.add(telemetryCard).margin(top = 12)
        column.add(details).margin(top = 14)
        column.add(text(tr("Cloudflare HTTP latency / throughput. Jitter is calculated from consecutive ping samples. Transfer stages can repeat as the existing engine adapts its request size. Up to 150 MB of payload; network overhead is additional.",
            "تأخیر HTTP و سرعت Cloudflare. نوسان از نمونه‌های متوالی پینگ محاسبه می‌شود. با تغییر اندازه درخواست‌ها، مراحل دریافت و ارسال ممکن است تکرار شوند. تا ۱۵۰ مگابایت داده؛ سربار شبکه جداست."), 12f, false, palette.textSecondary)).margin(top = 12)
        fun render(result: ToolSpeedResult) {
            val s = result.measurement
            val current = route()
            val usedRoute = result.route ?: current
            mode.text = modeLabel(usedRoute.mode)
            pathDetail.text = when {
                usedRoute.socksPort != null -> tr("Active local proxy path; existing routing applies.", "مسیر پروکسی محلی فعال؛ مسیریابی فعلی اعمال می‌شود.")
                usedRoute.mode == TestMode.Tunnel -> tr("System VPN route for this app.", "مسیر VPN سیستم برای این برنامه.")
                usedRoute.mode == TestMode.Direct -> tr("System default route; no VPN detected.", "مسیر پیش‌فرض سیستم؛ VPN شناسایی نشد.")
                else -> tr("Offline, transitioning, or route cannot be confirmed.", "آفلاین، در حال تغییر یا مسیر قابل تأیید نیست.")
            }
            start.isEnabled = !result.busy && current.mode != TestMode.Unavailable
            start.alpha = if (start.isEnabled) 1f else .5f
            start.text = when {
                result.busy -> tr("Testing…", "در حال آزمایش…")
                s.phase == SpeedTestPhase.Idle -> tr("Start test", "شروع آزمایش")
                else -> tr("Test again", "آزمایش دوباره")
            }
            stop.isEnabled = result.busy && !result.stopping
            stop.alpha = if (stop.isEnabled) 1f else .45f
            val failed = s.phase == SpeedTestPhase.Error
            stage.setTextColor(if (failed) palette.error else palette.text)
            stage.text = when {
                result.stopping -> tr("Stopping…", "در حال توقف…")
                result.preparing -> tr("Preparing", "آماده‌سازی")
                result.finalizing -> tr("Finalizing", "نهایی‌سازی")
                else -> when (s.phase) {
                    SpeedTestPhase.Idle -> tr("Ready when you are", "آماده شروع شما")
                    SpeedTestPhase.Ping -> tr("Ping & jitter", "پینگ و نوسان")
                    SpeedTestPhase.Download -> tr("Download", "دریافت")
                    SpeedTestPhase.Upload -> tr("Upload", "ارسال")
                    SpeedTestPhase.Done -> tr("Result", "نتیجه")
                    SpeedTestPhase.Stopped -> tr("Test stopped", "آزمایش متوقف شد")
                    SpeedTestPhase.Error -> tr("Test failed", "آزمایش ناموفق")
                }
            }
            val throughput = s.phase == SpeedTestPhase.Download || s.phase == SpeedTestPhase.Upload
            gauge.stage = when {
                result.stopping -> SpeedPulseStage.STOPPED
                result.preparing -> SpeedPulseStage.PREPARING
                result.finalizing -> SpeedPulseStage.FINALIZING
                else -> when (s.phase) {
                    SpeedTestPhase.Idle -> SpeedPulseStage.READY
                    SpeedTestPhase.Ping -> SpeedPulseStage.PING
                    SpeedTestPhase.Download -> SpeedPulseStage.DOWNLOAD
                    SpeedTestPhase.Upload -> SpeedPulseStage.UPLOAD
                    SpeedTestPhase.Done -> SpeedPulseStage.DONE
                    SpeedTestPhase.Stopped -> SpeedPulseStage.STOPPED
                    SpeedTestPhase.Error -> SpeedPulseStage.ERROR
                }
            }
            progress.stage = gauge.stage
            gauge.mbps = when { throughput -> s.liveMbps.takeIf { it > 0 }; !result.busy -> s.downloadMbps; else -> null }
            gauge.caption = when (s.phase) {
                SpeedTestPhase.Upload -> tr("Upload · Mb/s", "ارسال · Mb/s")
                else -> tr("Download · Mb/s", "دریافت · Mb/s")
            }
            fun formatClock(totalSeconds: Long): String {
                val sec = totalSeconds.coerceAtLeast(0L)
                val m = sec / 60L
                val r = sec % 60L
                return String.format(Locale.US, "%02d:%02d", m, r)
            }
            val elapsedMs = if (result.busy) {
                val started = speedStartedAtMs ?: SystemClock.elapsedRealtime().also { speedStartedAtMs = it }
                (SystemClock.elapsedRealtime() - started).coerceAtLeast(result.durationMillis)
            } else {
                speedStartedAtMs = null
                result.durationMillis
            }
            val elapsedClock = formatClock(elapsedMs / 1000L)
            val progressFrac = s.progress.coerceIn(0f, 1f)
            val percentage = (progressFrac * 100).toInt()
            val etaSuffix = if (result.busy && s.running && progressFrac in 0.08f..0.96f && elapsedMs >= 1500L) {
                val estTotalMs = elapsedMs / progressFrac
                val remainSec = ((estTotalMs - elapsedMs) / 1000f).toLong().coerceAtLeast(1L)
                tr(" · ~${formatClock(remainSec)} left", " · حدود ${formatClock(remainSec)} مانده")
            } else ""
            stageDetail.updateValue(when {
                result.interruption != null -> tr("Connection changed. Start a new test on the current route.", "اتصال تغییر کرد. آزمایش جدید را روی مسیر فعلی شروع کنید.")
                failed -> s.error ?: tr("No measurement available", "اندازه‌گیری موجود نیست")
                result.stopping -> tr("Stopping… · Elapsed $elapsedClock", "در حال توقف… · زمان $elapsedClock")
                result.finalizing || (result.busy && progressFrac > 0.96f) -> tr("Finalizing… · Elapsed $elapsedClock", "در حال نهایی‌سازی… · زمان $elapsedClock")
                result.busy && !s.running -> tr("Starting… · Elapsed $elapsedClock", "در حال شروع… · زمان $elapsedClock")
                s.running -> tr("Round $percentage% · Elapsed $elapsedClock$etaSuffix", "پیشرفت $percentage٪ · زمان $elapsedClock$etaSuffix")
                s.phase == SpeedTestPhase.Done -> tr("Finalized · Elapsed $elapsedClock", "نهایی شد · زمان کل $elapsedClock")
                else -> tr("Tap Start to measure live route", "برای سنجش مسیر زنده، شروع را بزنید")
            })
            fun number(v: Double?, unit: String) = v?.let { String.format(Locale.US, "%.1f %s", it, unit) } ?: "—"
            values[0].setTextColor(if (s.pingMs != null) PingColors.success(palette.isLight) else palette.muted)
            values[2].setTextColor(if (s.downloadMbps != null) palette.primary else palette.text)
            values[3].setTextColor(if (s.uploadMbps != null) palette.secondary else palette.text)
            values[0].updateValue(number(s.pingMs, "ms")); values[1].updateValue(number(s.jitterMs, "ms"))
            values[2].updateValue(number(s.downloadMbps, "Mb/s")); values[3].updateValue(number(s.uploadMbps, "Mb/s"))
            details.updateValue(if (s.phase == SpeedTestPhase.Idle && !result.busy) {
                tr("No test starts automatically. ${modeLabel(current.mode)}", "آزمایش خودکار شروع نمی‌شود. ${modeLabel(current.mode)}")
            } else {
                tr(
                    "Duration: ${String.format(Locale.US, "%.1f", elapsedMs / 1000.0)} s · Payload: ${String.format(Locale.US, "%.2f", s.bytesUsed / 1e6)} MB (approx.)",
                    "مدت: ${String.format(Locale.US, "%.1f", elapsedMs / 1000.0)} ثانیه · داده: ${String.format(Locale.US, "%.2f", s.bytesUsed / 1e6)} مگابایت (تقریبی)",
                )
            })
        }
        fun syncTicker(busy: Boolean) {
            if (busy) {
                if (speedStartedAtMs == null) speedStartedAtMs = SystemClock.elapsedRealtime()
                if (speedTicker == null) {
                    speedTicker = scope.launch {
                        while (isActive) {
                            delay(250L)
                            val latest = speed.state.value
                            if (!latest.busy) break
                            render(latest)
                        }
                        speedTicker = null
                    }
                }
            } else {
                speedTicker?.cancel()
                speedTicker = null
                speedStartedAtMs = null
            }
        }
        scope.launch {
            speed.state.collect { result ->
                syncTicker(result.busy)
                render(result)
            }
        }
        refresh = { speed.routeChanged(); render(speed.state.value) }
        resume()
        return root
    }

    fun journeyView(): View {
        val (root, column) = root(
            tr("Connection journey", "مسیر اتصال"),
            if (gamingMode) tr("GAMING · HOLOGRAPHIC ROUTE", "گیمینگ · مسیر هولوگرافیک") else "TO CLIENT",
        )
        val status = text("", 13f, true, palette.primary)
        val sessionLabel = text("", 13f, false, palette.textSecondary)
        val flow = JourneyFlowView(activity, palette, persian).apply {
            gamingMode = this@ConnectionToolsPanel.gamingMode
        }.also { journeyFlow = it }
        val section = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        section.add(text(tr("Exit details", "اطلاعات خروجی"), 14f), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val checked = text("", 11f, false, palette.textSecondary)
        section.add(checked)
        val observed = card()
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val flagBadge = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, activity.dp(4).toFloat())
                }
            }
        }
        var lastFlagCode: String? = null
        val title = text("", 18f, true)
        titleRow.add(flagBadge, activity.dp(30), activity.dp(20)).marginRelative(end = 10)
        titleRow.add(title, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val subtitle = text("", 13f, false, palette.textSecondary)
        val address = text("", 14f).apply {
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val networkLabel = text("", 14f).apply { setTextIsSelectable(true) }
        val updated = text("", 11f, false, palette.textSecondary)
        observed.add(titleRow)
        observed.add(subtitle).margin(top = 8)
        observed.add(address).margin(top = 18)
        observed.add(networkLabel).margin(top = 12)
        observed.add(updated).margin(top = 16)
        val feedback = text("", 12f, false, palette.error)
        val lookup = action(tr("Check public exit", "بررسی خروجی عمومی"), true) { lookupExit() }
        column.add(status)
        column.add(sessionLabel).margin(top = 6)
        column.add(flow, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).margin(top = 14)
        column.add(section).margin(top = 20)
        column.add(observed).margin(top = 14)
        column.add(feedback).margin(top = 10)
        column.add(lookup).margin(top = 16)
        refresh = {
            val r = route()
            val s = VpnManager.status.value
            val key = r to AutoSelect.session.value?.selectedProfileId
            if (journeyLastKey != null && journeyLastKey != key) { geo = null; geoRoute = null; geoObservedAt = null; lookupFailed = false }
            journeyLastKey = key
            val connected = s.state == ConnectionState.Connected
            status.text = when {
                connected -> tr("VPN connected", "متصل")
                s.state.isTransitioning -> tr("Connection changing", "اتصال در حال تغییر")
                r.mode == TestMode.Tunnel -> tr("System VPN active", "VPN سیستم فعال است")
                r.mode == TestMode.Direct -> tr("Direct connection", "اتصال مستقیم")
                else -> tr("No active connection", "بدون اتصال فعال")
            }
            val cap = capabilities()
            val network = when {
                cap == null -> tr("Offline", "آفلاین")
                cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> tr("Wi-Fi", "وای‌فای")
                cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> tr("Mobile data", "داده همراه")
                cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> tr("Ethernet", "اترنت")
                cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> tr("VPN", "VPN")
                else -> tr("Network", "شبکه")
            }
            val session = if (connected) s.runningProfile?.name ?: s.runningName else null
            sessionLabel.text = session ?: ""
            sessionLabel.visibility = if (session.isNullOrBlank()) View.GONE else View.VISIBLE
            flow.update(tr("Your device", "دستگاه شما"), network, session, status.text.toString())
            val info = geo
            flow.directExit = r.mode != TestMode.Tunnel
            flow.setExit(info?.country, info?.city, info?.countryCode, info?.latitude, info?.longitude)
            flow.flowing = journeyForeground && (r.mode == TestMode.Tunnel || info != null)
            val isChecked = info != null
            checked.text = if (isChecked) tr("Checked", "بررسی شد") else tr("Not checked", "بررسی نشده")
            val normalizedCode = info?.countryCode?.lowercase(Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
            if (isChecked && normalizedCode != null) {
                if (normalizedCode != lastFlagCode) {
                    val bmp = runCatching {
                        activity.assets.open("journey/flags/$normalizedCode.png").use(BitmapFactory::decodeStream)
                    }.getOrNull()
                    if (bmp != null) {
                        flagBadge.setImageBitmap(bmp)
                        flagBadge.visibility = View.VISIBLE
                    } else {
                        flagBadge.setImageDrawable(null)
                        flagBadge.visibility = View.GONE
                    }
                    lastFlagCode = normalizedCode
                } else if (flagBadge.drawable != null) {
                    flagBadge.visibility = View.VISIBLE
                }
            } else {
                lastFlagCode = null
                flagBadge.setImageDrawable(null)
                flagBadge.visibility = View.GONE
            }
            val fallbackEmoji = if (flagBadge.visibility == View.VISIBLE) "" else {
                normalizedCode?.uppercase(Locale.ROOT)
                    ?.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }
                    ?.joinToString("") ?: ""
            }
            val localizedCountry = normalizedCode?.let {
                Locale.forLanguageTag("und-${it.uppercase(Locale.ROOT)}")
                    .getDisplayCountry(Locale.forLanguageTag(if (persian) "fa" else "en"))
                    .takeIf { name -> name.isNotBlank() }
            } ?: info?.country ?: info?.countryCode
            title.text = if (isChecked) listOfNotNull(
                fallbackEmoji.takeIf { it.isNotBlank() },
                info?.city?.takeIf { it.isNotBlank() },
                localizedCountry?.takeIf { it.isNotBlank() },
            ).joinToString(" · ").ifBlank { tr("Public exit", "خروجی عمومی") }
                else tr("Discover your public exit", "خروجی اتصال شما کجاست؟")
            subtitle.text = if (isChecked) tr("Public exit", "خروجی عمومی")
                else tr("Check your IP address and exit location.", "آدرس اینترنتی و موقعیت خروجی اتصال را بررسی کنید.")
            val ip = listOfNotNull(info?.ipv4, info?.ipv6).joinToString("\n")
            address.text = ip.ifBlank { tr("IP address unavailable", "آدرس اینترنتی در دسترس نیست") }
            networkLabel.text = info?.isp?.takeIf { it.isNotBlank() } ?: tr("Network unavailable", "شبکه نامشخص")
            address.visibility = if (isChecked) View.VISIBLE else View.GONE
            networkLabel.visibility = address.visibility
            updated.visibility = address.visibility
            updated.text = geoObservedAt?.let {
                tr("Updated: ", "آخرین بررسی: ") + UpdatedTimeFormatter.describe(it, persian)
            } ?: ""
            feedback.visibility = if (lookupFailed) View.VISIBLE else View.GONE
            feedback.text = if (geo != null) tr("Recheck failed. Showing the last valid result for this connection.",
                "بررسی مجدد ناموفق بود. آخرین نتیجه معتبر همین اتصال نمایش داده می‌شود.")
                else tr("Lookup failed or connection changed. Try again.", "بررسی ناموفق بود یا اتصال تغییر کرد. دوباره تلاش کنید.")
            lookup.isEnabled = r.mode != TestMode.Unavailable && geoJob == null
            lookup.alpha = if (lookup.isEnabled) 1f else .5f
            lookup.text = when {
                geoJob != null -> tr("Checking…", "در حال بررسی…")
                isChecked -> tr("Check again", "بررسی دوباره")
                else -> tr("Check public exit", "بررسی خروجی عمومی")
            }
        }
        resume()
        return root
    }
    private fun lookupExit() {
        if (geoJob != null || route().mode == TestMode.Unavailable) return
        val atStart = route()
        val memberAtStart = AutoSelect.session.value?.selectedProfileId
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val found = usableJourneyInfo(exitLookup(atStart.socksPort))
                if (route() == atStart && AutoSelect.session.value?.selectedProfileId == memberAtStart && found != null && found.error == null) {
                    geo = found; geoRoute = atStart; geoObservedAt = System.currentTimeMillis(); lookupFailed = false
                } else { if (route() != atStart) geo = null; lookupFailed = true }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (route() != atStart) geo = null; lookupFailed = true }
            finally { geoJob = null; refresh?.invoke() }
        }
        geoJob = task
        task.invokeOnCompletion { if (geoJob === task) geoJob = null; refresh?.invoke() }
        task.start()
        refresh?.invoke()
    }
    fun resume() {
        speedPulse?.screenActive = true
        speedStages?.screenActive = true
        if (watcher != null) return
        journeyForeground = true
        journeyFlow?.flowing = route().mode == TestMode.Tunnel
        watcher = scope.launch {
            VpnManager.status.map { Triple(it.state, it.sessionId, it.runningProfile?.name ?: it.runningName) }.distinctUntilChanged()
                .collect { refresh?.invoke() }
        }
        autoWatcher = scope.launch { AutoSelect.session.map { it?.selectedProfileId to it?.exitGeneration }
            .distinctUntilChanged().collect { refresh?.invoke() } }
        val next = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { handler.post { refresh?.invoke() } }
            override fun onLost(network: Network) { handler.post { refresh?.invoke() } }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { handler.post { refresh?.invoke() } }
        }
        runCatching { cm?.registerDefaultNetworkCallback(next) }.onSuccess { callback = next }
        refresh?.invoke()
    }
    fun pause() {
        speedPulse?.screenActive = false
        speedStages?.screenActive = false
        journeyForeground = false
        journeyFlow?.flowing = false
        speedTicker?.cancel(); speedTicker = null; speedStartedAtMs = null
        speed.close(); geoJob?.cancel()
        watcher?.cancel(); watcher = null; autoWatcher?.cancel(); autoWatcher = null
        callback?.let { runCatching { cm?.unregisterNetworkCallback(it) } }; callback = null
    }
    fun close() { pause(); refresh = null; scope.cancel() }
}
