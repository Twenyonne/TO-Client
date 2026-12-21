package com.toclient.android

import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.ui.ConnectionOrbView
import com.toclient.android.ui.LiveSpeedHistoryStore
import com.toclient.android.ui.LiveSpeedSparklineView
import com.toclient.android.ui.OrbState
import com.toclient.android.ui.ToIcon
import com.toclient.android.ui.ToIconView
import com.toclient.android.ui.ToMetrics
import com.toclient.android.ui.ToPalette
import com.toclient.android.ui.ToSurfaceLevel
import com.toclient.android.ui.add
import com.toclient.android.ui.dp
import com.toclient.android.ui.gamingGradientCardBackground
import com.toclient.android.ui.installPressFeedback
import com.toclient.android.ui.label
import com.toclient.android.ui.margin
import com.toclient.android.ui.marginRelative
import com.toclient.android.ui.metricLabel
import com.toclient.android.ui.roundedBackground
import com.toclient.android.ui.scaleAlpha
import com.toclient.android.ui.surfaceBackground
import com.toclient.android.ui.useTabularFigures
import com.toclient.android.ui.vertical
import com.toclient.ui.state.ConnectionState
import com.toclient.ui.state.PerAppMode
import com.toclient.ui.state.VpnProfile
import java.util.concurrent.ConcurrentHashMap

private val shortAppNameCache = ConcurrentHashMap<String, String>()

private class GamingHeroFrameView(
    context: Context,
    private val accentColor: Int,
    private val borderColor: Int,
    private val fillColor: Int,
) : FrameLayout(context) {
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    init {
        setWillNotDraw(false)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(10).toFloat()
            setColor(fillColor)
            setStroke(context.dp(1), borderColor)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = context.dp(10).toFloat()
        val arm = context.dp(14).toFloat()
        bracketPaint.strokeWidth = context.dp(2).toFloat()
        bracketPaint.color = accentColor
        // Top-left
        canvas.drawLine(inset, inset + arm, inset, inset, bracketPaint)
        canvas.drawLine(inset, inset, inset + arm, inset, bracketPaint)
        // Top-right
        canvas.drawLine(w - inset - arm, inset, w - inset, inset, bracketPaint)
        canvas.drawLine(w - inset, inset, w - inset, inset + arm, bracketPaint)
        // Bottom-left
        canvas.drawLine(inset, h - inset - arm, inset, h - inset, bracketPaint)
        canvas.drawLine(inset, h - inset, inset + arm, h - inset, bracketPaint)
        // Bottom-right
        canvas.drawLine(w - inset - arm, h - inset, w - inset, h - inset, bracketPaint)
        canvas.drawLine(w - inset, h - inset - arm, w - inset, h - inset, bracketPaint)
    }
}

internal fun MainActivity.modeSwitcherControl(): View {
    val p = uiPalette
    val activeConn = uiConnectionState
    val isLive = activeConn !is ConnectionState.Idle && activeConn !is ConnectionState.Failed
    val activeProf = uiConnectionProfile()
    val bypassLive = isLive && activeProf != null && !isGamingProfile(activeProf)
    val gamingLive = isLive && activeProf != null && isGamingProfile(activeProf)

    fun segment(
        tagValue: String,
        icon: ToIcon,
        title: String,
        selected: Boolean,
        gamingSegment: Boolean,
        liveDot: Boolean,
        onClick: () -> Unit,
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        tag = tagValue
        minimumHeight = dp(48)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = when {
            selected && gamingSegment -> GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(p.primary.scaleAlpha(if (p.isLight) .18f else .28f), p.selected.scaleAlpha(.95f)),
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1.3f), p.primary.scaleAlpha(.88f))
            }
            selected -> roundedBackground(p.selected, dp(13).toFloat(), p.primary.scaleAlpha(.58f), dp(1.2f))
            else -> null
        }
        isClickable = true
        isFocusable = true
        installPressFeedback(.97f)
        contentDescription = title
        val fg = if (selected) p.primary else p.textSecondary
        add(ToIconView(this@modeSwitcherControl, icon, fg), dp(18), dp(18))
        add(label(title, fg, 12.5f, if (selected) Typeface.BOLD else Typeface.NORMAL, Gravity.CENTER).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(dp(6), 0, if (liveDot) dp(6) else 0, 0)
        })
        if (liveDot) {
            add(View(this@modeSwitcherControl).apply {
                background = roundedBackground(p.success, dp(4).toFloat())
            }, dp(7), dp(7))
        }
        setOnClickListener {
            uiMicroHaptic(this)
            onClick()
        }
    }

    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        tag = "mode:switcher"
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        background = surfaceBackground(p, ToSurfaceLevel.FLOATING, dp(if (isGamingMode) 10 else 16).toFloat(), dp(1))
        setPadding(dp(4), dp(4), dp(4), dp(4))
        weightSum = 2f
        add(
            segment(
                tagValue = "mode:bypass",
                icon = ToIcon.SHIELD,
                title = uiTr("Bypass", "فیلترشکن"),
                selected = !isGamingMode,
                gamingSegment = false,
                liveDot = bypassLive && isGamingMode,
            ) { switchWorkspaceMode(toGaming = false) },
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        )
        add(
            segment(
                tagValue = "mode:gaming",
                icon = ToIcon.GAMEPAD,
                title = uiTr("Gaming", "گیمینگ"),
                selected = isGamingMode,
                gamingSegment = true,
                liveDot = gamingLive && !isGamingMode,
            ) { switchWorkspaceMode(toGaming = true) },
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        )
    }
}

internal fun MainActivity.oppositeModeActiveBanner(expectGaming: Boolean): View? {
    val state = uiConnectionState
    if (state is ConnectionState.Idle || state is ConnectionState.Failed) return null
    val active = uiConnectionProfile() ?: return null
    val activeIsGaming = isGamingProfile(active)
    if (activeIsGaming == expectGaming) return null
    val p = uiPalette
    val modeName = if (activeIsGaming) {
        uiTr("Gaming tunnel active", "تونل گیمینگ فعال است")
    } else {
        uiTr("Bypass tunnel active", "تونل فیلترشکن فعال است")
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        tag = "home:opposite_mode_banner"
        background = roundedBackground(
            p.selected,
            dp(16).toFloat(),
            p.warning.scaleAlpha(.72f),
            dp(1.2f),
        )
        setPadding(dp(12), dp(10), dp(10), dp(10))
        add(ToIconView(this@oppositeModeActiveBanner, if (activeIsGaming) ToIcon.GAMEPAD else ToIcon.SHIELD, p.warning), dp(19), dp(19))
        add(vertical().apply {
            setPaddingRelative(dp(10), 0, dp(8), 0)
            add(label(modeName, p.warning, 11.5f, Typeface.BOLD).apply { maxLines = 1 })
            add(label("${active.name} · ${active.protocolLabel}", p.text, 12.5f, Typeface.BOLD).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        add(uiCompactAction(uiTr("Disconnect", "قطع اتصال")) {
            uiDisconnectRequested()
        })
    }
}

internal fun MainActivity.buildGamingHome(parent: LinearLayout, previousOrb: ConnectionOrbView? = null) {
    val p = uiPalette
    val state = uiConnectionState
    val profile = activeGamingProfile()
    val sessionProfile = uiConnectionProfile()
    val sameModeSession = sessionProfile == null || isGamingProfile(sessionProfile)
    val connected = state is ConnectionState.Connected && sameModeSession
    val failed = state is ConnectionState.Failed
    val amnezia = isAmneziaProfile(profile)

    parent.add(gamingHeaderBrand(amnezia, connected))
    parent.add(modeSwitcherControl()).margin(top = 10)
    oppositeModeActiveBanner(expectGaming = true)?.let { banner ->
        parent.add(banner).margin(top = 10)
    }

    // Distinct Tactical Hero Deck: framed reticle orb + live HUD strip sits front-and-center.
    val orbState = when (state) {
        is ConnectionState.Connected -> OrbState.CONNECTED
        is ConnectionState.Reconnecting -> OrbState.RECONNECTING
        is ConnectionState.Failed -> OrbState.ERROR
        is ConnectionState.Stopping -> OrbState.DISCONNECTING
        ConnectionState.Idle -> OrbState.DISCONNECTED
        else -> OrbState.CONNECTING
    }
    val orb = ConnectionOrbView(this).apply {
        palette = p
        gamingMode = true
        this.state = orbState
        uiRestoreOrbMotion(this, previousOrb)
        installPressFeedback(.98f)
        contentDescription = "${gamingConnectionHeadline(state, profile)}. ${gamingConnectionSupportingText(state, profile)}"
        setOnClickListener {
            uiMicroHaptic(this)
            uiConnectOrDisconnect()
        }
    }

    val headline = label(gamingConnectionHeadline(state, profile), p.text, 20.5f, Typeface.BOLD, Gravity.CENTER).apply {
        minHeight = dp(28)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    val supporting = label(
        gamingConnectionSupportingText(state, profile),
        if (failed) p.error else p.textSecondary,
        12f,
        gravityValue = Gravity.CENTER,
    ).apply {
        setPadding(dp(14), dp(3), dp(14), 0)
        minHeight = dp(28)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    val heroAccent = if (failed) p.error.scaleAlpha(.86f) else p.primary.scaleAlpha(if (connected) .84f else .62f)
    val heroFill = if (p.isLight) p.glassStrong.scaleAlpha(.96f) else Color.argb(242, 7, 8, 12)
    val heroFrame = GamingHeroFrameView(
        context = this,
        accentColor = heroAccent,
        borderColor = p.primary.scaleAlpha(if (connected) .44f else .24f),
        fillColor = heroFill,
    ).apply {
        val inner = vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(8), dp(12), dp(14))

            // Compact top HUD status strip inside hero deck
            val statusRow = LinearLayout(this@buildGamingHome).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val statusDotColor = when {
                connected -> p.success
                failed -> p.error
                state != ConnectionState.Idle -> p.warning
                else -> p.muted
            }
            statusRow.add(View(this@buildGamingHome).apply {
                background = roundedBackground(statusDotColor, dp(4).toFloat())
            }, dp(8), dp(8))
            statusRow.add(label(
                when {
                    connected -> uiTr("UDP LINK LOCKED", "مسیر UDP قفل است")
                    failed -> uiTr("LINK ERROR", "خطای لینک")
                    state != ConnectionState.Idle -> uiTr("NEGOTIATING", "در حال اتصال")
                    else -> uiTr("STANDBY · LOW JITTER", "آماده · نوسان کم")
                },
                statusDotColor,
                10f,
                Typeface.BOLD,
            ).apply {
                letterSpacing = 0.08f
                setPaddingRelative(dp(6), 0, 0, 0)
            })
            add(statusRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).margin(top = 6)

            add(orb, ViewGroup.LayoutParams.MATCH_PARENT, dp(208)).margin(top = 2)
            add(headline).margin(top = 2)
            add(supporting)
            add(gamingHudTelemetryStrip(profile, connected, p)).margin(top = 12, left = 4, right = 4)
            if (connected && sessionProfile != null) {
                clipChildren = false
                clipToPadding = false
                add(
                    uiQuickPingControl(true),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    (layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL
                }.margin(top = 10)
            }
        }
        clipChildren = false
        clipToPadding = false
        addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    parent.add(heroFrame).margin(top = 12)

    // Active gaming server selector + Game Loadout card
    parent.add(gamingConfigurationCard(profile, state) { uiNavigateProfiles() }).margin(top = 12)
    parent.add(gamingQuickControlsCard(profile)).margin(top = 10)

    lateinit var sparklineRef: LiveSpeedSparklineView
    lateinit var captionRef: TextView
    val liveCard = uiStatisticsCard(uiTr("UDP Live Telemetry", "تله‌متری زنده UDP"), connected) {
        val metrics = LinearLayout(this@buildGamingHome).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            gravity = Gravity.CENTER
            isBaselineAligned = false
        }
        metrics.addView(
            uiMetricBlock("↓", uiTr("Download", "دریافت"), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        metrics.addView(
            uiMetricBlock("↑", uiTr("Upload", "ارسال"), false),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(metrics, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        sparklineRef = LiveSpeedSparklineView(this@buildGamingHome).apply {
            palette = p
            gamingMode = true
            tag = "home:sparkline"
            contentDescription = uiTr("Live transfer graph", "نمودار زنده انتقال")
            val peakBps = LiveSpeedHistoryStore.allTimePeakBps()
            peakText = if (peakBps > 0L) "${uiTr("PK", "اوج")} ${uiFormatBytes(peakBps)}/s" else ""
            syncFromStore(animateLatest = false)
        }
        addView(sparklineRef, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(58),
        ).apply { setMargins(0, dp(6), 0, dp(2)) })
        captionRef = label(
            if (connected) uiTr("Current transfer speed", "سرعت لحظه‌ای انتقال")
            else uiTr("Traffic appears after a connection starts", "ترافیک پس از شروع اتصال نمایش داده می‌شود"),
            p.muted,
            10.5f,
            gravityValue = Gravity.CENTER,
        ).apply { setPadding(0, dp(2), 0, 0) }
        add(captionRef)
    }.apply {
        visibility = if (connected) View.VISIBLE else View.GONE
    }
    parent.add(liveCard).margin(top = 12)

    val downTotal = metricLabel("—", p.text, 14f, Typeface.BOLD, Gravity.CENTER).useTabularFigures()
    val upTotal = metricLabel("—", p.text, 14f, Typeface.BOLD, Gravity.CENTER).useTabularFigures()
    val totalsCard = uiStatisticsCard(uiLs(R.string.total_overall), false) {
        val totals = LinearLayout(this@buildGamingHome).apply { weightSum = 3f }
        totals.add(uiTrafficTotalBlock(downTotal, uiTr("Downloaded", "دریافت‌شده")), 0, dp(52), 1f)
        totals.add(uiTrafficTotalBlock(upTotal, uiTr("Uploaded", "ارسال‌شده")), 0, dp(52), 1f)
        totals.add(
            uiLiveDurationMetric(
                if (connected) uiFormatDuration(System.currentTimeMillis() - (state as ConnectionState.Connected).connectedAtMillis) else "—",
                uiTr("Duration", "مدت"),
            ),
            0,
            dp(52),
            1f,
        )
        add(totals)
    }.apply {
        visibility = if (connected) View.VISIBLE else View.GONE
    }
    parent.add(totalsCard).margin(top = 10)

    uiBindHomeRefs(orb, headline, supporting, liveCard, sparklineRef, downTotal, upTotal, captionRef)

    if (connected) {
        val unavailable = uiTr("Unavailable", "در دسترس نیست")
        val loadingValue = uiTr("Loading…", "در حال بارگذاری…")
        uiDetailGroup(
            parent,
            uiTr("Exit network", "شبکه خروجی"),
            listOf(
                uiTr("Location", "موقعیت") to (uiExitInfo?.location ?: if (uiExitInfoLoading) loadingValue else unavailable),
                uiTr("Exit IP", "آی‌پی خروجی") to (uiExitInfo?.ip ?: if (uiExitInfoLoading) loadingValue else unavailable),
                "ISP" to (uiExitInfo?.isp ?: if (uiExitInfoLoading) loadingValue else unavailable),
            ),
        )
    }

    uiRecordRenderedHomeKey()
    when {
        !uiSessionReady && uiHasCoreInstaller() ->
            uiLoadingCard(parent, uiTr("Starting secure core…", "در حال راه‌اندازی هسته امن…"))
        gamingProfiles().isEmpty() ->
            uiEmptyCard(
                parent,
                uiTr("Ready for WireGuard & AmneziaWG", "آماده برای WireGuard و AmneziaWG"),
                uiTr(
                    "Import a .conf file, scan a QR code, or create a low-jitter AmneziaWG profile for games.",
                    "فایل .conf وارد کنید، QR اسکن کنید، یا یک پروفایل AmneziaWG با پینگ پایدار بسازید.",
                ),
                uiTr("Create Gaming Config", "ساخت کانفیگ گیمینگ"),
            ) { showWireguardCreatorDialog() }
        failed ->
            parent.add(
                uiMessageCard(
                    (state as ConnectionState.Failed).reason.name,
                    state.message,
                    p.error,
                ),
            ).margin(top = 14)
    }
}

private fun MainActivity.gamingHudTelemetryStrip(
    profile: VpnProfile?,
    connected: Boolean,
    p: ToPalette,
): View {
    val amnezia = isAmneziaProfile(profile)
    val protoValue = when {
        profile == null -> "—"
        amnezia -> "AWG"
        else -> "WG"
    }
    val mtuValue = profile?.mtu?.toString() ?: "—"
    val hasPing = profile != null && (profile.lastTestedMillis != null || profile.latencyMillis != null)
    val quickOverride = if (connected) uiQuickPingMs() else null
    val pingValue = quickOverride?.first ?: if (hasPing) uiLatencyLabel(profile!!) else "—"
    val pingColor = quickOverride?.second ?: if (hasPing) uiLatencyColor(profile!!) else p.muted

    fun cell(caption: String, value: String, valueColor: Int, onBind: ((TextView) -> Unit)? = null): View = vertical().apply {
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(8), dp(6), dp(8))
        background = roundedBackground(
            if (p.isLight) p.glass else p.elevated.scaleAlpha(.98f),
            dp(6).toFloat(),
            p.line,
            dp(1),
        )
        add(label(caption, p.muted, 9.5f, Typeface.BOLD, Gravity.CENTER).apply {
            letterSpacing = 0.08f
            maxLines = 1
        })
        val valueView = metricLabel(value, valueColor, 13f, Typeface.BOLD, Gravity.CENTER).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            useTabularFigures()
            setPadding(0, dp(2), 0, 0)
        }
        onBind?.invoke(valueView)
        add(valueView)
    }

    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        weightSum = 3f
        add(cell(uiTr("ENGINE", "موتور"), protoValue, p.primary), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        add(cell("MTU", mtuValue, p.text), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).marginRelative(start = 6)
        add(cell(uiTr("PING", "پینگ"), pingValue, pingColor) { uiBindGamingPingValue(it) }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).marginRelative(start = 6)
    }
}

private fun MainActivity.gamingHeaderBrand(amnezia: Boolean, connected: Boolean): View {
    val p = uiPalette
    val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    row.add(uiIconTile(ToIcon.GAMEPAD, compact = true))
    row.add(vertical().apply {
        setPaddingRelative(dp(10), 0, dp(8), 0)
        add(label("TO Client", p.text, 16.5f, Typeface.BOLD).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        add(label(
            uiTr("GAMING HUD · DIRECT UDP", "گیمینگ HUD · مسیر مستقیم UDP"),
            p.primary,
            9.5f,
            Typeface.BOLD,
        ).apply {
            letterSpacing = 0.06f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    row.add(
        uiStatusBadge(
            if (amnezia) "AWG · ANTI-DPI" else "GAMING · WG",
            p.primary,
        ).apply {
            tag = "home:gaming_badge"
        },
    )
    return row
}

private fun MainActivity.gamingConfigurationCard(
    profile: VpnProfile?,
    state: ConnectionState,
    action: () -> Unit,
): View {
    val p = uiPalette
    val active = profile != null && uiIsProfileConnected(profile.id)
    val amnezia = isAmneziaProfile(profile)
    val hasPing = profile != null && (profile.lastTestedMillis != null || profile.latencyMillis != null)
    val pingText = if (hasPing) uiLatencyLabel(profile!!) else ""
    val title = if (profile == null) {
        uiTr("Select WireGuard / AmneziaWG", "انتخاب WireGuard / AmneziaWG")
    } else {
        profile.name
    }
    val subLine = if (profile == null) {
        uiTr("Tap to import or create a gaming tunnel", "برای افزودن یا ساخت تونل گیمینگ ضربه بزنید")
    } else {
        listOfNotNull(
            if (amnezia) "AMNEZIAWG" else "WIREGUARD",
            "UDP",
            profile.endpointLabel,
        ).joinToString(" · ")
    }

    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = gamingGradientCardBackground(
            p,
            dp(10).toFloat(),
            active = active,
            strokeWidth = dp(if (active) 1.5f else 1f),
        )
        minimumHeight = dp(68)
        setPadding(dp(10), dp(10), dp(12), dp(10))
        isClickable = true
        isFocusable = true
        installPressFeedback()

        // Crisp tactical edge bar
        add(View(this@gamingConfigurationCard).apply {
            background = roundedBackground(p.primary, dp(3).toFloat())
        }, dp(4), dp(38))

        add(FrameLayout(this@gamingConfigurationCard).apply {
            background = roundedBackground(
                p.primary.scaleAlpha(.14f),
                dp(12).toFloat(),
                p.primary.scaleAlpha(.38f),
                dp(1),
            )
            addView(
                ToIconView(this@gamingConfigurationCard, if (amnezia) ToIcon.SHIELD else ToIcon.BOLT, p.primary),
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
            )
        }, dp(40), dp(40)).marginRelative(start = 10)

        add(vertical().apply {
            setPaddingRelative(dp(10), 0, dp(8), 0)
            add(label(
                if (state == ConnectionState.Idle) uiTr("SELECTED NODE", "سرور انتخاب‌شده")
                else uiTr("ACTIVE NODE", "سرور فعال"),
                p.primary,
                9.5f,
                Typeface.BOLD,
            ).apply { letterSpacing = 0.06f })
            add(label(title, p.text, 14.5f, Typeface.BOLD).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
            add(label(subLine, p.textSecondary, 11f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        add(
            metricLabel(
                pingText,
                if (hasPing) uiLatencyColor(profile!!) else p.muted,
                11.5f,
                Typeface.BOLD,
                Gravity.END,
            ).apply {
                tag = "home:configuration"
                reserve = "9999 ms"
                textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                maxLines = 1
                useTabularFigures()
            },
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        add(ToIconView(this@gamingConfigurationCard, ToIcon.BACK, p.muted).apply {
            rotation = if (uiPersian) 0f else 180f
        }, dp(15), dp(15)).marginRelative(start = 5)
        setOnClickListener {
            uiMicroHaptic(this)
            action()
        }
    }
}

internal fun MainActivity.gamingQuickControlsCard(profile: VpnProfile?): View {
    val p = uiPalette
    val scopeMode = profile?.perApp?.mode ?: PerAppMode.ALL_APPS
    val selectedPkgs = profile?.perApp?.packages ?: emptySet()
    val scopeSummary = when {
        profile == null -> uiTr("Add profile", "پروفایل بسازید")
        scopeMode == PerAppMode.ALL_APPS -> uiTr("All traffic", "کل ترافیک")
        scopeMode == PerAppMode.ONLY_SELECTED -> uiTr(
            "${selectedPkgs.size} ${if (selectedPkgs.size == 1) "game" else "games"}",
            "${selectedPkgs.size} بازی",
        )
        else -> uiTr("Bypass ${selectedPkgs.size}", "عبور ${selectedPkgs.size}")
    }

    return vertical().apply {
        tag = "home:gaming_quick_card"
        background = surfaceBackground(p, ToSurfaceLevel.BASE, dp(10).toFloat(), dp(1))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        val top = LinearLayout(this@gamingQuickControlsCard).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        top.add(ToIconView(this@gamingQuickControlsCard, ToIcon.TUNE, p.secondary), dp(18), dp(18))
        top.add(label(uiTr("Game Loadout & MTU", "چیدمان بازی و MTU"), p.text, 13.5f, Typeface.BOLD).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPaddingRelative(dp(8), 0, dp(8), 0)
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        top.add(uiStatusBadge(scopeSummary, if (scopeMode == PerAppMode.ONLY_SELECTED) p.primary else p.secondary))
        add(top)

        if (profile != null && scopeMode != PerAppMode.ALL_APPS && selectedPkgs.isNotEmpty()) {
            val previewNames = selectedPkgs.take(3).map { pkg -> resolveShortAppName(pkg) }
            val overflowCount = (selectedPkgs.size - 3).coerceAtLeast(0)
            val chipsRow = LinearLayout(this@gamingQuickControlsCard).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            previewNames.forEachIndexed { index, appName ->
                val chip = LinearLayout(this@gamingQuickControlsCard).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBackground(p.selected, dp(10).toFloat(), p.primary.scaleAlpha(.46f), dp(1))
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                    add(View(this@gamingQuickControlsCard).apply {
                        background = roundedBackground(p.primary, dp(3).toFloat())
                    }, dp(6), dp(6))
                    add(label(appName, p.primary, 10.5f, Typeface.BOLD).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        maxWidth = dp(90)
                        setPaddingRelative(dp(5), 0, 0, 0)
                    })
                }
                chipsRow.add(chip).marginRelative(start = if (index > 0) 6 else 0)
            }
            if (overflowCount > 0) {
                chipsRow.add(label("+$overflowCount", p.textSecondary, 10.5f, Typeface.BOLD).apply {
                    setPadding(dp(7), dp(5), dp(7), dp(5))
                    background = roundedBackground(p.glassStrong, dp(10).toFloat(), p.line, dp(1))
                }).marginRelative(start = 6)
            }
            add(chipsRow).margin(top = 9)
        } else if (profile != null && scopeMode == PerAppMode.ALL_APPS) {
            add(
                label(
                    uiTr(
                        "Pick specific games for zero background interference & steadier ping.",
                        "انتخاب اختصاصی بازی‌ها باعث ثبات بیشتر پینگ و حذف ترافیک پس‌زمینه می‌شود.",
                    ),
                    p.textSecondary,
                    11f,
                ),
            ).margin(top = 7)
        }

        val actions = LinearLayout(this@gamingQuickControlsCard).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        val selectBtn = label(
            uiTr("Select Games", "انتخاب بازی‌ها"),
            p.primary,
            12.5f,
            Typeface.BOLD,
            Gravity.CENTER,
        ).apply {
            tag = "gaming:select_games_btn"
            minimumHeight = dp(48)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = roundedBackground(
                p.primary.scaleAlpha(if (p.isLight) .14f else .18f),
                dp(8).toFloat(),
                p.primary.scaleAlpha(.78f),
                dp(1.2f),
            )
            isClickable = true
            isFocusable = true
            installPressFeedback(.96f)
            setOnClickListener {
                uiMicroHaptic(this)
                if (profile == null) {
                    uiFeedback(uiTr("Import or create a WireGuard profile first", "ابتدا یک پروفایل WireGuard بسازید"), ToIcon.GAMEPAD)
                    uiNavigateProfiles()
                } else {
                    showGameSelectionDialog(profile)
                }
            }
        }
        actions.add(selectBtn, 0, dp(48), 1f)
        actions.add(
            uiCompactAction("MTU · ${profile?.mtu ?: 1360}") {
                if (profile == null) {
                    uiFeedback(uiTr("Import or create a WireGuard profile first", "ابتدا یک پروفایل WireGuard بسازید"), ToIcon.TUNE)
                    uiNavigateProfiles()
                } else {
                    showQuickMtuDialog(profile)
                }
            }.apply {
                tag = "gaming:mtu_btn"
                minimumHeight = dp(48)
            },
            0,
            dp(48),
            1f,
        ).marginRelative(start = 8)
        add(actions).margin(top = 10)
    }
}

private fun MainActivity.resolveShortAppName(pkg: String): String {
    shortAppNameCache[pkg]?.let { return it }
    val resolved = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(pkg, 0)
        }
        packageManager.getApplicationLabel(info).toString()
    }.getOrElse { pkg.substringAfterLast('.') }
    shortAppNameCache[pkg] = resolved
    return resolved
}

internal fun MainActivity.gamingConnectionHeadline(state: ConnectionState, profile: VpnProfile?): String {
    val sessionProfile = uiConnectionProfile()
    if (state !is ConnectionState.Idle && state !is ConnectionState.Failed &&
        sessionProfile != null && !isGamingProfile(sessionProfile)
    ) {
        return uiTr("Bypass tunnel active", "تونل فیلترشکن فعال است")
    }
    return when (state) {
        ConnectionState.Idle -> when {
            uiHasCoreInstaller() && !uiSessionReady -> uiTr("Starting secure core", "راه‌اندازی هسته امن")
            profile == null -> uiTr("Add WireGuard or AmneziaWG", "افزودن کانفیگ گیمینگ")
            else -> uiTr("Gaming tunnel standby", "تونل گیمینگ آماده")
        }
        is ConnectionState.Preparing,
        is ConnectionState.StartingEngine,
        is ConnectionState.EstablishingTun,
        is ConnectionState.StartingBridge -> uiTr("Locking UDP path…", "در حال قفل مسیر UDP…")
        is ConnectionState.Connected -> uiTr("Gaming tunnel active", "تونل گیمینگ فعال")
        is ConnectionState.Reconnecting -> uiTr("Restoring UDP link", "بازیابی لینک UDP")
        is ConnectionState.Stopping -> uiTr("Disconnecting", "در حال قطع")
        is ConnectionState.Failed -> uiTr("Tunnel needs attention", "تونل نیاز به بررسی دارد")
    }
}

internal fun MainActivity.gamingConnectionSupportingText(state: ConnectionState, profile: VpnProfile?): String {
    val sessionProfile = uiConnectionProfile()
    if (state !is ConnectionState.Idle && state !is ConnectionState.Failed &&
        sessionProfile != null && !isGamingProfile(sessionProfile)
    ) {
        return uiTr(
            "Disconnect Bypass first to launch ${profile?.name ?: "Gaming"}.",
            "برای شروع گیمینگ، ابتدا تونل فیلترشکن را قطع کنید.",
        )
    }
    return when (state) {
        ConnectionState.Idle -> when {
            profile != null -> "${profile.name} · ${if (isAmneziaProfile(profile)) "AmneziaWG" else "WireGuard"} · MTU ${profile.mtu}"
            else -> uiTr("Direct WireGuard / AmneziaWG backend without Xray overhead.", "اتصال مستقیم WireGuard / AmneziaWG بدون سربار اضافی.")
        }
        is ConnectionState.Connected -> sessionProfile?.let {
            "${it.name} · MTU ${it.mtu}"
        } ?: uiTr("Game UDP traffic protected.", "ترافیک UDP بازی محافظت می‌شود.")
        is ConnectionState.Failed -> state.message
        else -> profile?.name.orEmpty()
    }
}

internal fun MainActivity.showQuickMtuDialog(profile: VpnProfile) {
    val p = uiPalette
    val presets = listOf(
        1280 to uiTr("Ultra-safe (Cellular / Strict CGNAT)", "فوق‌العاده امن (نت همراه / محدودیت شدید)"),
        1360 to uiTr("Recommended AmneziaWG (Low Jitter)", "پیشنهادی AmneziaWG (کمترین نوسان)"),
        1420 to uiTr("Standard WireGuard Balanced", "استاندارد متعادل WireGuard"),
        1480 to uiTr("High-throughput Wi-Fi / Fiber", "حداکثر سرعت Wi-Fi / فیبر"),
    )
    lateinit var dialog: AlertDialog
    val body = vertical().apply {
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(16), dp(6), dp(16), dp(8))
        presets.forEachIndexed { index, (mtuValue, subtitle) ->
            val selected = profile.mtu == mtuValue
            val row = LinearLayout(this@showQuickMtuDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = if (selected) {
                    roundedBackground(p.selected, dp(14).toFloat(), p.primary, dp(1.5f))
                } else {
                    surfaceBackground(p, ToSurfaceLevel.BASE, dp(14).toFloat(), dp(1))
                }
                isClickable = true
                isFocusable = true
                installPressFeedback()
                add(vertical().apply {
                    add(label("MTU $mtuValue", if (selected) p.primary else p.text, 14f, Typeface.BOLD))
                    add(label(subtitle, p.textSecondary, 11f).apply { setPadding(0, dp(2), 0, 0) })
                }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (selected) {
                    add(ToIconView(this@showQuickMtuDialog, ToIcon.CHECK, p.primary), dp(18), dp(18))
                }
                setOnClickListener {
                    uiMicroHaptic(this)
                    dialog.dismiss()
                    uiUpdateProfile(profile.copy(mtu = mtuValue)) {
                        uiFeedback("MTU $mtuValue", ToIcon.TUNE)
                    }
                }
            }
            add(row).margin(top = if (index == 0) 4 else 8)
        }
        val customInput = uiStyledInput(profile.mtu.toString(), "1280–1500").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        uiFormField(this, uiTr("Custom MTU (1200–9000)", "MTU دلخواه (۱۲۰۰ تا ۹۰۰۰)"), customInput)
        add(uiPrimaryButton(uiTr("Apply custom MTU", "اعمال MTU دلخواه")) {
            val entered = customInput.text.toString().trim().toIntOrNull()
            if (entered == null || entered !in 1200..9000) {
                customInput.error = uiTr("Enter MTU between 1200 and 9000", "مقدار MTU باید بین ۱۲۰۰ تا ۹۰۰۰ باشد")
            } else {
                dialog.dismiss()
                uiUpdateProfile(profile.copy(mtu = entered)) {
                    uiFeedback("MTU $entered", ToIcon.TUNE)
                }
            }
        }).margin(top = 10)
    }
    dialog = uiDialogBuilder(uiTr("Gaming MTU", "تنظیم MTU گیمینگ"))
        .setView(ScrollView(this).apply { addView(body) })
        .setNegativeButton(uiTr("Close", "بستن"), null)
        .create()
    dialog.show()
}
