package com.toclient.android

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.ui.ToIcon
import com.toclient.android.ui.ToIconView
import com.toclient.android.ui.ToMetrics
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
import com.toclient.ui.state.PerAppMode
import com.toclient.ui.state.PerAppPolicy
import com.toclient.ui.state.ProfileId
import com.toclient.ui.state.ProfileRowInteraction
import com.toclient.ui.state.ProfileSource
import com.toclient.ui.state.SubscriptionId
import com.toclient.ui.state.VpnProfile
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private val GAMING_PACKAGE_PREFIXES = listOf(
    "com.tencent.ig",
    "com.pubg.",
    "com.rekoo.pubgm",
    "com.vng.pubgmobile",
    "com.activision.callofduty",
    "com.garena.game.",
    "com.dts.freefire",
    "com.mihoyo.",
    "com.hoyoverse.",
    "com.mobile.legends",
    "com.supercell.",
    "com.riotgames.",
    "com.ea.gp.",
    "com.gameloft.",
    "com.epicgames.",
    "com.roblox.",
    "com.mojang.",
    "com.krafton.",
    "com.netease.",
    "com.levelinfinite.",
    "com.proximabeta.",
    "com.innersloth.",
    "com.miniclip.",
    "com.kiloo.",
    "com.rockstargames.",
    "com.valve.",
    "com.blizzard.",
)

private data class GamePickerAppEntry(
    val label: String,
    val packageName: String,
    val isGame: Boolean,
    val lowerLabel: String,
    val lowerPackage: String,
)

private sealed class PickerRow {
    data class Header(val title: String, val isPrimary: Boolean) : PickerRow()
    data class App(val entry: GamePickerAppEntry) : PickerRow()
}

private val gameIconCache = LruCache<String, Drawable>(96)
private val gameIconExecutor = Executors.newFixedThreadPool(2) { r ->
    Thread(r, "to-game-icon-loader").apply { isDaemon = true }
}

@Volatile
private var cachedPickerEntries: List<GamePickerAppEntry>? = null
@Volatile
private var cachedPickerTimestampMs: Long = 0L
private const val PICKER_CACHE_TTL_MS = 60_000L

internal data class WireguardFormInput(
    val name: String,
    val privateKey: String,
    val address: String,
    val dns: String,
    val mtu: Int,
    val peerPublicKey: String,
    val endpoint: String,
    val allowedIps: String,
    val keepalive: Int,
    val presharedKey: String,
    val amneziaEnabled: Boolean,
    val jc: Int = 4,
    val jmin: Int = 40,
    val jmax: Int = 120,
    val s1: Int = 30,
    val s2: Int = 40,
    val h1: Long = 1001L,
    val h2: Long = 1002L,
    val h3: Long = 1003L,
    val h4: Long = 1004L,
)

internal fun MainActivity.checkLastCrashReport() {
    if (isFinishing || isDestroyed) return
    val crashFile = File(filesDir, "last_crash.txt")
    val coreCrashLast = File(filesDir, "core-crash-last.txt")
    val coreCrashCurrent = File(filesDir, "core-crash.txt")
    val awgStepFile = File(filesDir, "last_awg_step.txt")
    val prefs = getSharedPreferences("to_crash_report", Context.MODE_PRIVATE)
    val sections = mutableListOf<String>()
    var reportedExitTs = 0L

    if (crashFile.exists()) {
        runCatching { crashFile.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { sections += it }
            ?: runCatching { crashFile.delete() }
    }

    val coreDump = listOf(coreCrashLast, coreCrashCurrent).firstOrNull { it.isFile && it.length() > 0L }
    if (coreDump != null) {
        runCatching { coreDump.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { sections += "[Go Core Crash: ${coreDump.name}]\n" + it.take(2500) }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val lastShown = prefs.getLong("last_reported_exit_ts", 0L)
            val exitInfo = am?.getHistoricalProcessExitReasons(packageName, 0, 5)
                ?.firstOrNull { info ->
                    info.timestamp > lastShown && info.reason in setOf(
                        android.app.ApplicationExitInfo.REASON_CRASH,
                        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
                        android.app.ApplicationExitInfo.REASON_ANR,
                        android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
                    )
                }
            if (exitInfo != null) {
                reportedExitTs = exitInfo.timestamp
                val reasonLabel = when (exitInfo.reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
                    android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                    else -> "EXIT_${exitInfo.reason}"
                }
                val traceSnippet = runCatching {
                    exitInfo.traceInputStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val buf = CharArray(2500)
                        val count = reader.read(buf)
                        if (count > 0) String(buf, 0, count).trim() else ""
                    }.orEmpty()
                }.getOrDefault("")
                val header = buildString {
                    append("[Process Exit: ").append(reasonLabel).append("]\n")
                    append("Process: ").append(exitInfo.processName).append('\n')
                    append("Status/Signal: ").append(exitInfo.status).append('\n')
                    append("Description: ").append(exitInfo.description.orEmpty()).append('\n')
                    if (traceSnippet.isNotEmpty()) {
                        append("\n").append(traceSnippet)
                    }
                }
                sections += header
            }
        }
    }

    if (sections.isEmpty()) return

    val awgStep = if (awgStepFile.isFile) {
        runCatching { awgStepFile.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    } else null
    if (awgStep != null) {
        sections.add(0, "[Last AWG Step]\n$awgStep")
    }

    val details = sections.joinToString("\n\n---\n\n").take(6000)
    fun clearAll() {
        runCatching { crashFile.delete() }
        runCatching { coreCrashLast.delete() }
        runCatching { if (coreCrashCurrent.isFile && coreCrashCurrent.length() > 0L) coreCrashCurrent.writeText("") }
        runCatching { awgStepFile.delete() }
        if (reportedExitTs > 0L) {
            runCatching { prefs.edit().putLong("last_reported_exit_ts", reportedExitTs).apply() }
        }
    }

    val p = uiPalette
    val body = vertical().apply {
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(16), dp(8), dp(16), dp(12))
        add(
            label(
                uiTr(
                    "The app closed unexpectedly last time. Copy this report to inspect the cause.",
                    "اپ در اجرای قبلی به‌صورت ناگهانی بسته شد. برای بررسی علت می‌توانید گزارش را کپی کنید.",
                ),
                p.textSecondary,
                12f,
            ),
        )
        add(
            ScrollView(this@checkLastCrashReport).apply {
                background = roundedBackground(p.glass, dp(12).toFloat(), p.error.scaleAlpha(.45f), dp(1))
                addView(
                    label(details.take(3500), p.text, 10.5f).apply {
                        typeface = Typeface.MONOSPACE
                        setTextIsSelectable(true)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    },
                )
            },
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(220),
        ).margin(top = 10)
    }
    runCatching {
        uiDialogBuilder(uiTr("Previous Crash Report", "گزارش کرش قبلی"))
            .setView(body)
            .setPositiveButton(uiTr("Copy & Clear", "کپی و بستن")) { _, _ ->
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("TO Client Crash", details))
                }
                clearAll()
                uiFeedback(uiTr("Crash report copied", "گزارش کرش کپی شد"), ToIcon.CLIPBOARD)
            }
            .setNegativeButton(uiTr("Clear", "پاک کردن")) { _, _ ->
                clearAll()
            }
            .setCancelable(true)
            .show()
    }
}

internal fun isGamingProfileToken(raw: String?): Boolean {
    if (raw.isNullOrBlank()) return false
    val tokens = raw.trim().lowercase(Locale.ROOT)
        .split(Regex("[\\s·•/_,|:+-]+"))
        .filter { it.isNotEmpty() }
    return tokens.any {
        it == "wireguard" || it == "amneziawg" || it == "amnezia" || it == "wg" || it == "awg"
    }
}

internal fun MainActivity.isGamingProfile(profile: VpnProfile?): Boolean {
    if (profile == null) return false
    if (profile.id.value.startsWith("auto:")) return false
    return isGamingProfileToken(profile.protocolLabel) ||
        isGamingProfileToken(profile.transportLabel) ||
        isGamingProfileToken(profile.securityLabel)
}

internal fun MainActivity.isAmneziaProfile(profile: VpnProfile?): Boolean {
    if (profile == null) return false
    return listOfNotNull(profile.protocolLabel, profile.transportLabel, profile.securityLabel).any { raw ->
        val low = raw.lowercase(Locale.ROOT)
        "amnezia" in low || "awg" in low
    }
}

internal fun MainActivity.gamingProfiles(): List<VpnProfile> =
    uiProfiles.filter { isGamingProfile(it) }

internal fun MainActivity.activeGamingProfile(): VpnProfile? {
    val selected = uiSelectedProfile()
    if (isGamingProfile(selected)) return selected
    return gamingProfiles().firstOrNull()
}

internal fun MainActivity.switchWorkspaceMode(toGaming: Boolean) {
    if (isGamingMode == toGaming) return
    val targetProfiles = if (toGaming) {
        uiProfiles.filter { isGamingProfile(it) }
    } else {
        uiProfiles.filter { !isGamingProfile(it) && !it.id.value.startsWith("auto:") }
    }
    val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
    val rememberedKey = if (toGaming) MainActivity.KEY_GAMING_PROFILE_ID else MainActivity.KEY_BYPASS_PROFILE_ID
    val rememberedId = prefs.getString(rememberedKey, null)?.let { raw ->
        runCatching { ProfileId(raw) }.getOrNull()
    }
    val targetProfile = targetProfiles.firstOrNull { it.id == rememberedId } ?: targetProfiles.firstOrNull()
    val targetSubId = (targetProfile?.source as? ProfileSource.Subscription)
        ?.subscriptionId?.let(::SubscriptionId)
        ?: if (toGaming) null else uiSelectedSubscriptionId
    uiCommitModeSwitch(
        toGaming = toGaming,
        targetProfileId = targetProfile?.id,
        targetSubscriptionId = targetSubId,
    )
}

internal fun MainActivity.buildGamingProfiles(parent: LinearLayout) {
    val p = uiPalette
    parent.add(
        uiPageHeader(
            uiTr("Low-jitter UDP", "UDP با کمترین نوسان"),
            uiTr("Gaming Profiles", "پروفایل‌های گیمینگ"),
            uiTr("WireGuard & AmneziaWG tunnels tuned for games", "تونل‌های WireGuard و AmneziaWG بهینه برای بازی"),
            ToIcon.PLUS,
        ) { showGamingImportChoices() },
    )
    parent.add(modeSwitcherControl()).margin(top = 6, bottom = 10)

    val quickBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        tag = "profiles:gaming_quick_bar"
        weightSum = 3f
    }
    fun quickTile(icon: ToIcon, title: String, accent: Int, onClick: () -> Unit): View = vertical().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(74)
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = roundedBackground(p.glassStrong, dp(16).toFloat(), accent.scaleAlpha(.36f), dp(1))
        isClickable = true
        isFocusable = true
        contentDescription = title
        installPressFeedback(.96f)
        add(FrameLayout(this@buildGamingProfiles).apply {
            background = roundedBackground(accent.scaleAlpha(.15f), dp(12).toFloat())
            addView(
                ToIconView(this@buildGamingProfiles, icon, accent),
                FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER),
            )
        }, dp(36), dp(36))
        add(label(title, p.text, 11.5f, Typeface.BOLD, Gravity.CENTER).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(7), 0, 0)
        })
        setOnClickListener {
            uiMicroHaptic(this)
            onClick()
        }
    }
    quickBar.add(
        quickTile(ToIcon.FILE, uiTr(".conf File", "فایل .conf"), p.primary) { uiOpenWireguardConfImport() },
        0,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        1f,
    )
    quickBar.add(
        quickTile(ToIcon.QR, uiTr("Scan QR", "اسکن QR"), p.secondary) { uiStartQrScanner() },
        0,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        1f,
    ).marginRelative(start = 8)
    quickBar.add(
        quickTile(ToIcon.GAMEPAD, uiTr("Create New", "ساخت جدید"), p.primary) { showWireguardCreatorDialog() },
        0,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        1f,
    ).marginRelative(start = 8)
    parent.add(quickBar).margin(bottom = 12)

    val allGaming = gamingProfiles()
    val visible = uiVisibleConfigs(allGaming)
    uiSectionTitle(
        parent,
        uiTr("WireGuard & AmneziaWG", "WireGuard و AmneziaWG"),
        "${visible.size}/${allGaming.size}",
    )

    if (allGaming.isNotEmpty()) {
        val controls = LinearLayout(this).apply { weightSum = if (uiConfigSearch.isEmpty()) 2f else 3f }
        controls.add(uiCompactAction(
            if (uiConfigSearch.isEmpty()) uiTr("Search", "جستجو")
            else uiTr("Search: $uiConfigSearch", "جستجو: $uiConfigSearch"),
        ) { uiShowConfigSearch() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f)
        controls.add(uiCompactAction(
            uiTr("Sort: ${uiSortLabel()}", "مرتب‌سازی: ${uiSortLabel()}"),
        ) { uiShowConfigSort() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f).marginRelative(start = 8)
        if (uiConfigSearch.isNotEmpty()) {
            controls.add(uiCompactAction(uiTr("Clear", "پاک کردن")) {
                uiClearConfigSearch()
            }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f).marginRelative(start = 8)
        }
        parent.add(controls).margin(bottom = 8)
    }

    when {
        allGaming.isEmpty() -> uiEmptyCard(
            parent,
            uiTr("No gaming configs yet", "هنوز کانفیگ گیمینگی وجود ندارد"),
            uiTr(
                "Import a WireGuard / AmneziaWG .conf file, scan a QR code, or create a custom config manually.",
                "یک فایل .conf وارد کنید، کد QR اسکن کنید، یا به‌صورت دستی کانفیگ بسازید.",
            ),
            uiTr("Create WireGuard / AmneziaWG", "ساخت WireGuard / AmneziaWG"),
        ) { showWireguardCreatorDialog() }

        visible.isEmpty() -> uiEmptyCard(
            parent,
            uiTr("No matching configs", "کانفیگ منطبقی یافت نشد"),
            uiTr("Clear the current search filter to see all gaming tunnels.", "فیلتر جستجو را پاک کنید تا همه تونل‌ها نمایش داده شوند."),
            uiTr("Clear search", "پاک کردن جستجو"),
        ) { uiClearConfigSearch() }

        else -> {
            val pingBtn = uiSecondaryButton(
                if (uiLatencyTesting) {
                    uiTr("Cancel · $uiLatencyCompleted/$uiLatencyTotal", "لغو · $uiLatencyCompleted/$uiLatencyTotal")
                } else {
                    uiTr("Ping Test", "آزمایش پینگ")
                },
            ) {
                if (uiLatencyTesting) uiCancelPingNow()
                else uiShowPingChooser(allGaming)
            }
            uiSetPingTestButton(pingBtn)
            parent.add(pingBtn).margin(bottom = 6)

            visible.forEach { profile ->
                parent.add(
                    gamingConfigurationRow(
                        profile = profile,
                        select = { uiSelectProfile(profile) },
                        overflow = { uiShowConfigActions(profile) },
                    ),
                ).margin(top = 8)
            }
        }
    }
}

private fun MainActivity.gamingConfigurationRow(
    profile: VpnProfile,
    select: () -> Unit,
    overflow: () -> Unit,
): View {
    val p = uiPalette
    val connected = uiIsProfileConnected(profile.id)
    val selected = profile.id == uiSelectedProfileId
    val amnezia = isAmneziaProfile(profile)
    val appCount = if (profile.perApp.mode == PerAppMode.ONLY_SELECTED) profile.perApp.packages.size else 0
    val accent = when {
        connected -> p.success
        selected -> p.primary
        amnezia -> p.primary
        else -> p.secondary
    }

    return LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = if (connected || selected) {
            gamingGradientCardBackground(p, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), active = true, strokeWidth = dp(ToMetrics.SELECTED_STROKE_DP))
        } else {
            roundedBackground(p.glass, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), p.line, dp(ToMetrics.NORMAL_STROKE_DP))
        }
        minimumHeight = dp(74)
        setPadding(dp(10), dp(11), dp(6), dp(11))
        isClickable = true
        isFocusable = true
        installPressFeedback()

        // Left neon edge indicator for active/selected rows
        add(View(this@gamingConfigurationRow).apply {
            background = roundedBackground(if (connected || selected) accent else accent.scaleAlpha(.25f), dp(3).toFloat())
        }, dp(3.5f), dp(40))

        add(FrameLayout(this@gamingConfigurationRow).apply {
            background = roundedBackground(accent.scaleAlpha(.13f), dp(11).toFloat())
            addView(
                ToIconView(
                    this@gamingConfigurationRow,
                    if (amnezia) ToIcon.SHIELD else ToIcon.GAMEPAD,
                    if (connected || selected) accent else p.textSecondary,
                ),
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
            )
        }, dp(38), dp(38)).marginRelative(start = 10)

        add(vertical().apply {
            setPaddingRelative(dp(10), 0, dp(8), 0)
            add(LinearLayout(this@gamingConfigurationRow).apply {
                gravity = Gravity.CENTER_VERTICAL
                add(label(profile.name, p.text, 14.5f, Typeface.BOLD).apply {
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                add(label(if (amnezia) "AWG" else "WG", accent, 9.5f, Typeface.BOLD).apply {
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = roundedBackground(accent.scaleAlpha(.16f), dp(6).toFloat())
                }).marginRelative(start = 6)
            })
            val spec = listOfNotNull(
                profile.endpointLabel,
                "MTU ${profile.mtu}",
                if (appCount > 0) uiTr("$appCount games", "$appCount بازی") else null,
            ).joinToString(" · ")
            add(label(spec, p.textSecondary, 11.2f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        add(vertical().apply {
            gravity = Gravity.END
            when {
                connected -> add(uiStatusBadge(uiTr("ACTIVE", "فعال"), p.success))
                selected -> add(uiStatusBadge(uiTr("SELECTED", "انتخاب‌شده"), p.primary))
            }
            add(
                metricLabel(uiLatencyLabel(profile), uiLatencyColor(profile), 12f, Typeface.BOLD, Gravity.END).apply {
                    tag = "latency:${profile.id.value}"
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                    maxLines = 1
                    useTabularFigures()
                    if (connected || selected) setPadding(0, dp(4), 0, 0)
                },
                dp(80),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        })
        add(
            uiOverflowIconButton(uiTr("Configuration actions", "عملیات پیکربندی")) {
                ProfileRowInteraction.overflowTap(overflow)
            },
        ).marginRelative(start = 2)
        setOnClickListener { ProfileRowInteraction.rowTap(select) }
    }
}

internal fun MainActivity.showGamingImportChoices() {
    val p = uiPalette
    lateinit var dialog: AlertDialog
    val choices = listOf(
        Triple(ToIcon.FILE, uiTr("Import .conf file", "وارد کردن فایل .conf")) { uiOpenWireguardConfImport() },
        Triple(ToIcon.QR, uiTr("Scan QR code", "اسکن کد QR")) { uiStartQrScanner() },
        Triple(ToIcon.CLIPBOARD, uiTr("Paste WireGuard URI / .conf", "چسباندن متن یا لینک")) { uiShowImportTextDialog() },
        Triple(ToIcon.GAMEPAD, uiTr("Create WireGuard / AmneziaWG", "ساخت WireGuard / AmneziaWG")) { showWireguardCreatorDialog() },
    )
    val content = vertical().apply {
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(16), dp(8), dp(16), dp(16))
        choices.chunked(2).forEachIndexed { rowIdx, pair ->
            add(LinearLayout(this@showGamingImportChoices).apply {
                weightSum = 2f
                pair.forEachIndexed { idx, item ->
                    val tile = vertical().apply {
                        gravity = Gravity.CENTER
                        minimumHeight = dp(98)
                        setPadding(dp(10), dp(14), dp(10), dp(14))
                        background = roundedBackground(p.glassStrong, dp(16).toFloat(), p.primary.scaleAlpha(.32f), dp(1))
                        isClickable = true
                        isFocusable = true
                        contentDescription = item.second
                        installPressFeedback()
                        add(FrameLayout(this@showGamingImportChoices).apply {
                            background = roundedBackground(p.primary.scaleAlpha(.14f), dp(12).toFloat())
                            addView(
                                ToIconView(this@showGamingImportChoices, item.first, p.primary),
                                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
                            )
                        }, dp(44), dp(44))
                        add(label(item.second, p.text, 12.2f, Typeface.BOLD, Gravity.CENTER).apply {
                            maxLines = 2
                            setPadding(0, dp(9), 0, 0)
                        })
                        setOnClickListener {
                            dialog.dismiss()
                            item.third()
                        }
                    }
                    add(tile, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .marginRelative(start = if (idx > 0) 10 else 0)
                }
            }).margin(top = if (rowIdx == 0) 4 else 10)
        }
    }
    dialog = uiDialogBuilder(uiTr("Add Gaming Config", "افزودن کانفیگ گیمینگ"))
        .setView(ScrollView(this).apply { addView(content) })
        .setNegativeButton(uiTr("Cancel", "لغو"), null)
        .create()
    dialog.show()
}

internal fun isDetectedGamePackage(packageName: String, info: ApplicationInfo?): Boolean {
    val low = packageName.lowercase(Locale.ROOT)
    if (GAMING_PACKAGE_PREFIXES.any { low.startsWith(it) || it in low }) return true
    if (info == null) return false
    if (Build.VERSION.SDK_INT >= 26 && info.category == ApplicationInfo.CATEGORY_GAME) return true
    @Suppress("DEPRECATION")
    return (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
}

private fun MainActivity.loadGamePickerEntries(selectedSnapshot: Set<String>): List<GamePickerAppEntry> {
    val now = System.currentTimeMillis()
    val cached = cachedPickerEntries
    if (cached != null && now - cachedPickerTimestampMs < PICKER_CACHE_TTL_MS) {
        val known = cached.map { it.packageName }.toSet()
        if (selectedSnapshot.all { it in known }) return cached
    }

    val pm = packageManager
    val selfPkg = packageName
    val installed = if (Build.VERSION.SDK_INT >= 33) {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(0)
    }

    val launcherIntent = android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    @Suppress("DEPRECATION")
    val launchablePackages = pm.queryIntentActivities(launcherIntent, 0)
        .mapNotNull { it.activityInfo?.packageName }
        .toSet()

    val entries = installed.asSequence()
        .filter { it.enabled && it.packageName != selfPkg }
        .filter {
            it.packageName in launchablePackages ||
                (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                it.packageName in selectedSnapshot ||
                isDetectedGamePackage(it.packageName, it)
        }
        .mapNotNull { info ->
            runCatching {
                val appLabel = pm.getApplicationLabel(info).toString()
                GamePickerAppEntry(
                    label = appLabel,
                    packageName = info.packageName,
                    isGame = isDetectedGamePackage(info.packageName, info),
                    lowerLabel = appLabel.lowercase(Locale.getDefault()),
                    lowerPackage = info.packageName.lowercase(Locale.ROOT),
                )
            }.getOrNull()
        }
        .distinctBy { it.packageName }
        .sortedWith(
            compareByDescending<GamePickerAppEntry> { it.isGame }
                .thenBy { it.lowerLabel },
        )
        .toList()

    cachedPickerEntries = entries
    cachedPickerTimestampMs = System.currentTimeMillis()
    return entries
}

internal fun MainActivity.showGameSelectionDialog(profile: VpnProfile) {
    val p = uiPalette
    val mainHandler = Handler(Looper.getMainLooper())
    val dismissed = AtomicBoolean(false)
    val selectedPackages = profile.perApp.packages.toMutableSet()
    var selectedMode = if (profile.perApp.mode == PerAppMode.ALL_APPS && selectedPackages.isEmpty()) {
        PerAppMode.ONLY_SELECTED
    } else {
        profile.perApp.mode
    }

    var allEntries: List<GamePickerAppEntry> = emptyList()
    var detectedGames: List<GamePickerAppEntry> = emptyList()
    var displayRows: List<PickerRow> = emptyList()
    var searchQuery = ""
    var pendingSearchRunnable: Runnable? = null

    lateinit var dialog: AlertDialog
    lateinit var countBadge: TextView
    lateinit var onlyGamesBtn: View
    lateinit var allTrafficBtn: View
    lateinit var selectAllBtn: TextView
    lateinit var loadingBox: LinearLayout
    lateinit var emptyLabel: TextView
    lateinit var listView: ListView

    fun refreshScopeButtons() {
        val onlySel = selectedMode == PerAppMode.ONLY_SELECTED
        onlyGamesBtn.background = if (onlySel) {
            roundedBackground(p.selected, dp(12).toFloat(), p.primary, dp(1.3f))
        } else {
            surfaceBackground(p, ToSurfaceLevel.BASE, dp(12).toFloat(), dp(1))
        }
        allTrafficBtn.background = if (!onlySel) {
            roundedBackground(p.selected, dp(12).toFloat(), p.primary, dp(1.3f))
        } else {
            surfaceBackground(p, ToSurfaceLevel.BASE, dp(12).toFloat(), dp(1))
        }
        countBadge.text = if (selectedMode == PerAppMode.ALL_APPS) {
            uiTr("All traffic", "کل ترافیک")
        } else {
            uiTr("${selectedPackages.size} selected", "${selectedPackages.size} انتخاب")
        }
    }

    class AppRowHolder(
        val iconView: ImageView,
        val initialBadge: TextView,
        val titleView: TextView,
        val pkgView: TextView,
        val gameBadge: TextView,
        val checkBox: CheckBox,
    )

    val adapter = object : BaseAdapter() {
        override fun getCount(): Int = displayRows.size
        override fun getItem(position: Int): Any = displayRows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int =
            if (displayRows[position] is PickerRow.Header) 0 else 1
        override fun isEnabled(position: Int): Boolean =
            displayRows.getOrNull(position) is PickerRow.App

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val rowItem = displayRows[position]
            if (rowItem is PickerRow.Header) {
                val tv = (convertView as? TextView) ?: label("", p.textSecondary, 11.2f, Typeface.BOLD).apply {
                    setPadding(dp(12), dp(12), dp(12), dp(6))
                }
                tv.text = rowItem.title
                tv.setTextColor(if (rowItem.isPrimary) p.primary else p.textSecondary)
                return tv
            }

            val entry = (rowItem as PickerRow.App).entry
            val rowView: LinearLayout
            val holder: AppRowHolder
            if (convertView is LinearLayout && convertView.tag is AppRowHolder) {
                rowView = convertView
                holder = convertView.tag as AppRowHolder
            } else {
                val iconImg = ImageView(this@showGameSelectionDialog).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val initial = label("", p.primary, 13f, Typeface.BOLD, Gravity.CENTER).apply {
                    background = roundedBackground(p.selected, dp(10).toFloat(), p.primary.scaleAlpha(.35f), dp(1))
                }
                val iconFrame = FrameLayout(this@showGameSelectionDialog).apply {
                    addView(initial, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
                    addView(iconImg, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
                }
                val title = label("", p.text, 13f, Typeface.BOLD).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val pkg = uiTechnicalLabel("").apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                }
                val badge = uiStatusBadge(uiTr("GAME", "بازی"), p.primary)
                val box = CheckBox(this@showGameSelectionDialog).apply {
                    buttonTintList = android.content.res.ColorStateList.valueOf(p.primary)
                    isClickable = false
                    isFocusable = false
                }
                holder = AppRowHolder(iconImg, initial, title, pkg, badge, box)
                rowView = LinearLayout(this@showGameSelectionDialog).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(58)
                    setPadding(dp(12), dp(8), dp(8), dp(8))
                    tag = holder
                    add(iconFrame, dp(36), dp(36))
                    add(vertical().apply {
                        setPaddingRelative(dp(10), 0, dp(8), 0)
                        add(title)
                        add(pkg)
                    }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    add(badge).marginRelative(end = 4)
                    add(box, dp(48), dp(48))
                }
            }

            holder.titleView.text = entry.label
            holder.pkgView.text = entry.packageName
            holder.gameBadge.visibility = if (entry.isGame) View.VISIBLE else View.GONE
            holder.checkBox.isChecked = entry.packageName in selectedPackages
            holder.checkBox.contentDescription = entry.label
            holder.iconView.contentDescription = entry.label

            // Bind cached icon or lazy-load on background executor without blocking scroll
            val pkg = entry.packageName
            holder.iconView.tag = pkg
            val cachedIcon = gameIconCache.get(pkg)
            if (cachedIcon != null) {
                holder.iconView.setImageDrawable(cachedIcon)
                holder.iconView.visibility = View.VISIBLE
                holder.initialBadge.visibility = View.GONE
            } else {
                holder.iconView.setImageDrawable(null)
                holder.iconView.visibility = View.INVISIBLE
                holder.initialBadge.text = entry.label.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                holder.initialBadge.visibility = View.VISIBLE
                val pm = packageManager
                gameIconExecutor.execute {
                    if (dismissed.get()) return@execute
                    val loaded = runCatching { pm.getApplicationIcon(pkg) }.getOrNull() ?: return@execute
                    gameIconCache.put(pkg, loaded)
                    mainHandler.post {
                        if (!dismissed.get() && holder.iconView.tag == pkg) {
                            holder.iconView.setImageDrawable(loaded)
                            holder.iconView.visibility = View.VISIBLE
                            holder.initialBadge.visibility = View.GONE
                        }
                    }
                }
            }

            rowView.setOnClickListener {
                val nowChecked = entry.packageName !in selectedPackages
                if (nowChecked) {
                    selectedPackages.add(entry.packageName)
                    selectedMode = PerAppMode.ONLY_SELECTED
                } else {
                    selectedPackages.remove(entry.packageName)
                }
                holder.checkBox.isChecked = nowChecked
                refreshScopeButtons()
            }
            return rowView
        }
    }

    fun applyFilter() {
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        val filteredGames = ArrayList<GamePickerAppEntry>()
        val filteredOthers = ArrayList<GamePickerAppEntry>()
        for (item in allEntries) {
            if (q.isEmpty() || q in item.lowerLabel || q in item.lowerPackage) {
                if (item.isGame) filteredGames.add(item) else filteredOthers.add(item)
            }
        }
        val rows = ArrayList<PickerRow>(filteredGames.size + filteredOthers.size + 2)
        if (filteredGames.isNotEmpty()) {
            rows.add(
                PickerRow.Header(
                    uiTr("Detected Games (${filteredGames.size})", "بازی‌های شناسایی‌شده (${filteredGames.size})"),
                    isPrimary = true,
                ),
            )
            filteredGames.forEach { rows.add(PickerRow.App(it)) }
        }
        if (filteredOthers.isNotEmpty()) {
            rows.add(
                PickerRow.Header(
                    uiTr("Other Applications (${filteredOthers.size})", "سایر برنامه‌ها (${filteredOthers.size})"),
                    isPrimary = false,
                ),
            )
            filteredOthers.forEach { rows.add(PickerRow.App(it)) }
        }
        displayRows = rows
        adapter.notifyDataSetChanged()
        emptyLabel.visibility = if (allEntries.isNotEmpty() && rows.isEmpty()) View.VISIBLE else View.GONE
        listView.visibility = if (rows.isNotEmpty()) View.VISIBLE else View.GONE
    }

    val container = vertical().apply {
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(16), dp(8), dp(16), dp(8))

        val scopeRow = LinearLayout(this@showGameSelectionDialog).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        onlyGamesBtn = label(uiTr("Only Selected Games", "فقط بازی‌های انتخابی"), p.text, 12f, Typeface.BOLD, Gravity.CENTER).apply {
            tag = "gaming_picker:scope_only"
            minimumHeight = dp(48)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                selectedMode = PerAppMode.ONLY_SELECTED
                refreshScopeButtons()
            }
        }
        allTrafficBtn = label(uiTr("All Device Traffic", "کل ترافیک دستگاه"), p.text, 12f, Typeface.BOLD, Gravity.CENTER).apply {
            tag = "gaming_picker:scope_all"
            minimumHeight = dp(48)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                selectedMode = PerAppMode.ALL_APPS
                refreshScopeButtons()
            }
        }
        scopeRow.add(onlyGamesBtn, 0, dp(48), 1f)
        scopeRow.add(allTrafficBtn, 0, dp(48), 1f).marginRelative(start = 8)
        add(scopeRow)

        val statusBar = LinearLayout(this@showGameSelectionDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        countBadge = uiStatusBadge("", p.primary)
        statusBar.add(countBadge)
        selectAllBtn = uiCompactAction(uiTr("Select all games", "انتخاب همه بازی‌ها")) {
            selectedPackages.addAll(detectedGames.map { it.packageName })
            selectedMode = PerAppMode.ONLY_SELECTED
            refreshScopeButtons()
            adapter.notifyDataSetChanged()
        }.apply {
            tag = "gaming_picker:select_all_games"
            visibility = View.GONE
        }
        statusBar.add(selectAllBtn, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f).marginRelative(start = 8)
        add(statusBar).margin(top = 8)

        val searchInput = uiStyledInput("", uiTr("Search games or package name…", "جستجوی بازی یا نام بسته…")).apply {
            tag = "gaming_picker:search"
            minHeight = dp(48)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
                    val task = Runnable {
                        if (!dismissed.get()) applyFilter()
                    }
                    pendingSearchRunnable = task
                    mainHandler.postDelayed(task, 140L)
                }
            })
        }
        add(searchInput).margin(top = 8, bottom = 8)

        loadingBox = vertical().apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(36), dp(16), dp(36))
            add(ProgressBar(this@showGameSelectionDialog).apply {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(p.primary)
            }, dp(34), dp(34))
            add(label(
                uiTr("Scanning installed games & apps…", "در حال بررسی بازی‌ها و برنامه‌های نصب‌شده…"),
                p.textSecondary,
                12f,
                gravityValue = Gravity.CENTER,
            ).apply { setPadding(0, dp(12), 0, 0) })
        }

        emptyLabel = label(
            uiTr("No matching games or apps found", "بازی یا برنامه منطبقی یافت نشد"),
            p.muted,
            12.5f,
            gravityValue = Gravity.CENTER,
        ).apply {
            visibility = View.GONE
            setPadding(dp(12), dp(24), dp(12), dp(24))
        }

        listView = ListView(this@showGameSelectionDialog).apply {
            visibility = View.GONE
            divider = android.graphics.drawable.ColorDrawable(p.line)
            dividerHeight = dp(1).coerceAtLeast(1)
            cacheColorHint = android.graphics.Color.TRANSPARENT
            isScrollingCacheEnabled = false
            this.adapter = adapter
        }

        val listFrame = FrameLayout(this@showGameSelectionDialog).apply {
            background = roundedBackground(p.glass, dp(16).toFloat(), p.line, dp(1))
            addView(loadingBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(emptyLabel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(listView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        add(listFrame, ViewGroup.LayoutParams.MATCH_PARENT, dp(320))
        refreshScopeButtons()
    }

    dialog = uiDialogBuilder(uiTr("Gaming Split-Tunnel", "انتخاب بازی‌های تونل گیمینگ"))
        .setView(container)
        .setPositiveButton(uiTr("Save", "ذخیره"), null)
        .setNeutralButton(uiTr("Clear", "پاک کردن")) { _, _ ->
            selectedPackages.clear()
            selectedMode = PerAppMode.ALL_APPS
            uiUpdateProfile(profile.copy(perApp = PerAppPolicy(PerAppMode.ALL_APPS, emptySet()))) {
                uiFeedback(uiTr("Routing all traffic", "کل ترافیک در تونل قرار گرفت"), ToIcon.GAMEPAD)
            }
        }
        .setNegativeButton(uiTr("Cancel", "لغو"), null)
        .create()

    dialog.setOnDismissListener {
        dismissed.set(true)
        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
    }

    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (selectedMode == PerAppMode.ONLY_SELECTED && selectedPackages.isEmpty()) {
                uiFeedback(
                    uiTr("Select at least one game or switch to All Device Traffic.", "حداقل یک بازی انتخاب کنید یا حالت کل ترافیک را بزنید."),
                    ToIcon.INFO,
                )
                return@setOnClickListener
            }
            val finalSet = if (selectedMode == PerAppMode.ALL_APPS) emptySet() else selectedPackages.toSet()
            dialog.dismiss()
            uiUpdateProfile(profile.copy(perApp = PerAppPolicy(selectedMode, finalSet))) {
                uiFeedback(
                    if (selectedMode == PerAppMode.ALL_APPS) uiTr("All traffic active", "کل ترافیک فعال شد")
                    else uiTr("${finalSet.size} games assigned", "${finalSet.size} بازی تنظیم شد"),
                    ToIcon.GAMEPAD,
                )
            }
        }
    }

    dialog.show()

    // Scan installed apps completely off the UI thread so the dialog opens instantaneously.
    val selectedSnapshot = selectedPackages.toSet()
    Thread({
        val scanned = runCatching { loadGamePickerEntries(selectedSnapshot) }.getOrDefault(emptyList())
        mainHandler.post {
            if (dismissed.get() || isFinishing || isDestroyed) return@post
            allEntries = scanned
            detectedGames = scanned.filter { it.isGame }
            loadingBox.visibility = View.GONE
            if (detectedGames.isNotEmpty()) {
                selectAllBtn.text = uiTr(
                    "Select all games (${detectedGames.size})",
                    "انتخاب همه بازی‌ها (${detectedGames.size})",
                )
                selectAllBtn.visibility = View.VISIBLE
            }
            applyFilter()
        }
    }, "to-game-picker-scan").apply { isDaemon = true }.start()
}

internal fun buildWireguardConfPayload(input: WireguardFormInput): Result<String> {
    val priv = input.privateKey.trim()
    val addr = input.address.trim().ifEmpty { "10.8.0.2/32" }
    val dns = input.dns.trim().ifEmpty { "1.1.1.1" }
    val pub = input.peerPublicKey.trim()
    val endpoint = input.endpoint.trim()
    val allowed = input.allowedIps.trim().ifEmpty { "0.0.0.0/0, ::/0" }

    if (priv.length < 20) return Result.failure(IllegalArgumentException("Interface PrivateKey is required (Base64 WireGuard key)"))
    if (pub.length < 20) return Result.failure(IllegalArgumentException("Peer PublicKey is required (Base64 WireGuard key)"))
    val lastColon = endpoint.lastIndexOf(':')
    val port = if (lastColon > 0) endpoint.substring(lastColon + 1).trim().toIntOrNull() else null
    if (lastColon <= 0 || endpoint.substring(0, lastColon).isBlank() || port == null || port !in 1..65535) {
        return Result.failure(IllegalArgumentException("Endpoint must be host:port (example: 1.2.3.4:51820)"))
    }
    if (input.mtu !in 1200..9000) {
        return Result.failure(IllegalArgumentException("MTU must be between 1200 and 9000"))
    }
    if (input.keepalive !in 0..65535) {
        return Result.failure(IllegalArgumentException("PersistentKeepalive must be 0..65535"))
    }

    val lines = buildList {
        val cleanName = input.name.trim().replace("\n", " ").replace("\r", "")
        if (cleanName.isNotEmpty()) add("# $cleanName")
        add("[Interface]")
        add("PrivateKey = $priv")
        add("Address = $addr")
        add("DNS = $dns")
        add("MTU = ${input.mtu}")
        if (input.amneziaEnabled) {
            add("Jc = ${input.jc.coerceIn(0, 128)}")
            add("Jmin = ${input.jmin.coerceAtLeast(0)}")
            add("Jmax = ${input.jmax.coerceAtLeast(input.jmin)}")
            add("S1 = ${input.s1.coerceAtLeast(0)}")
            add("S2 = ${input.s2.coerceAtLeast(0)}")
            add("H1 = ${input.h1}")
            add("H2 = ${input.h2}")
            add("H3 = ${input.h3}")
            add("H4 = ${input.h4}")
        }
        add("")
        add("[Peer]")
        add("PublicKey = $pub")
        val psk = input.presharedKey.trim()
        if (psk.isNotEmpty()) add("PresharedKey = $psk")
        add("Endpoint = $endpoint")
        add("AllowedIPs = $allowed")
        if (input.keepalive > 0) add("PersistentKeepalive = ${input.keepalive}")
    }
    return Result.success(lines.joinToString("\n"))
}

internal fun MainActivity.showWireguardCreatorDialog() {
    val p = uiPalette
    val nameInput = uiStyledInput("Gaming AmneziaWG", uiTr("Config name", "نام کانفیگ"))
    val privInput = uiStyledInput("", "Interface PrivateKey (Base64)")
    val addrInput = uiStyledInput("10.8.0.2/32", "10.8.0.2/32")
    val dnsInput = uiStyledInput("1.1.1.1", "1.1.1.1, 1.0.0.1")
    val mtuInput = uiStyledInput("1360", "1360").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val pubInput = uiStyledInput("", "Peer PublicKey (Base64)")
    val endpointInput = uiStyledInput("", "host:51820")
    val allowedInput = uiStyledInput("0.0.0.0/0, ::/0", "0.0.0.0/0, ::/0")
    val keepaliveInput = uiStyledInput("15", "15").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val pskInput = uiStyledInput("", uiTr("Optional PresharedKey", "PresharedKey (اختیاری)"))

    val jcInput = uiStyledInput("4", "4").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val jminInput = uiStyledInput("40", "40").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val jmaxInput = uiStyledInput("120", "120").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val s1Input = uiStyledInput("30", "30").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val s2Input = uiStyledInput("40", "40").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val h1Input = uiStyledInput("1001", "1001").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val h2Input = uiStyledInput("1002", "1002").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val h3Input = uiStyledInput("1003", "1003").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    val h4Input = uiStyledInput("1004", "1004").apply { inputType = InputType.TYPE_CLASS_NUMBER }

    val amneziaToggle = uiCheckRow(
        uiTr("Enable AmneziaWG Obfuscation (Anti-DPI)", "فعال‌سازی مبهم‌سازی AmneziaWG (ضد فیلتر UDP)"),
        true,
    ).apply { tag = "wg_creator:amnezia_toggle" }

    val amneziaSection = vertical().apply {
        setPadding(dp(12), dp(8), dp(12), dp(12))
        background = roundedBackground(p.selected.scaleAlpha(.7f), dp(14).toFloat(), p.primary.scaleAlpha(.35f), dp(1))
        add(label(
            uiTr("Junk packet & header randomization parameters", "پارامترهای بسته‌های گمراه‌کننده و هدر تصادفی"),
            p.primary,
            11f,
            Typeface.BOLD,
        ))
        uiFormField(this, "Jc (Junk count)", jcInput)
        uiFormField(this, "Jmin (Min junk bytes)", jminInput)
        uiFormField(this, "Jmax (Max junk bytes)", jmaxInput)
        uiFormField(this, "S1 (Init handshake junk)", s1Input)
        uiFormField(this, "S2 (Response handshake junk)", s2Input)
        uiFormField(this, "H1 (Init header magic)", h1Input)
        uiFormField(this, "H2 (Response header magic)", h2Input)
        uiFormField(this, "H3 (Cookie header magic)", h3Input)
        uiFormField(this, "H4 (Transport header magic)", h4Input)
    }

    amneziaToggle.setOnCheckedChangeListener { _, checked ->
        amneziaSection.visibility = if (checked) View.VISIBLE else View.GONE
    }

    val body = vertical().apply {
        layoutDirection = if (uiPersian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(18), dp(4), dp(18), dp(12))
        uiFormField(this, uiTr("Profile Name", "نام پروفایل"), nameInput)
        uiFormField(this, "Interface · PrivateKey", privInput)
        uiFormField(this, "Interface · Address", addrInput)
        uiFormField(this, "Interface · DNS", dnsInput)
        uiFormField(this, "Interface · MTU", mtuInput)
        uiFormField(this, "Peer · PublicKey", pubInput)
        uiFormField(this, "Peer · Endpoint (host:port)", endpointInput)
        uiFormField(this, "Peer · AllowedIPs", allowedInput)
        uiFormField(this, "Peer · PersistentKeepalive", keepaliveInput)
        uiFormField(this, "Peer · PresharedKey", pskInput)
        add(amneziaToggle).margin(top = 14)
        add(amneziaSection).margin(top = 10)
    }

    val dialog = uiDialogBuilder(uiTr("Create WireGuard / AmneziaWG", "ساخت کانفیگ WireGuard / AmneziaWG"))
        .setView(ScrollView(this).apply { addView(body) })
        .setPositiveButton(uiTr("Create & Import", "ساخت و افزودن"), null)
        .setNegativeButton(uiTr("Cancel", "لغو"), null)
        .create()

    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val form = WireguardFormInput(
                name = nameInput.text.toString(),
                privateKey = privInput.text.toString(),
                address = addrInput.text.toString(),
                dns = dnsInput.text.toString(),
                mtu = mtuInput.text.toString().trim().toIntOrNull() ?: 1360,
                peerPublicKey = pubInput.text.toString(),
                endpoint = endpointInput.text.toString(),
                allowedIps = allowedInput.text.toString(),
                keepalive = keepaliveInput.text.toString().trim().toIntOrNull() ?: 15,
                presharedKey = pskInput.text.toString(),
                amneziaEnabled = amneziaToggle.isChecked,
                jc = jcInput.text.toString().trim().toIntOrNull() ?: 4,
                jmin = jminInput.text.toString().trim().toIntOrNull() ?: 40,
                jmax = jmaxInput.text.toString().trim().toIntOrNull() ?: 120,
                s1 = s1Input.text.toString().trim().toIntOrNull() ?: 30,
                s2 = s2Input.text.toString().trim().toIntOrNull() ?: 40,
                h1 = h1Input.text.toString().trim().toLongOrNull() ?: 1001L,
                h2 = h2Input.text.toString().trim().toLongOrNull() ?: 1002L,
                h3 = h3Input.text.toString().trim().toLongOrNull() ?: 1003L,
                h4 = h4Input.text.toString().trim().toLongOrNull() ?: 1004L,
            )
            buildWireguardConfPayload(form).onSuccess { conf ->
                pendingCreatedGamingName = form.name.trim().takeIf { it.isNotEmpty() }
                dialog.dismiss()
                uiImportConfig(conf)
                uiFeedback(uiTr("Gaming configuration created", "کانفیگ گیمینگ ساخته شد"), ToIcon.GAMEPAD)
            }.onFailure { err ->
                uiShowError(err)
            }
        }
    }
    dialog.show()
}
