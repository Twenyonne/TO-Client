package com.toclient.android.tools

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.ui.GamingBackdropView
import com.toclient.android.ui.ToIcon
import com.toclient.android.ui.ToIconView
import com.toclient.android.ui.ToAccentTheme
import com.toclient.android.ui.ToAlertDialogBuilder
import com.toclient.android.ui.ToPalette
import com.toclient.android.ui.add
import com.toclient.android.ui.applyToDialog
import com.toclient.android.ui.dp
import com.toclient.android.ui.gamingGradientCardBackground
import com.toclient.android.ui.label
import com.toclient.android.ui.margin
import com.toclient.android.ui.marginRelative
import com.toclient.android.ui.roundedBackground
import com.toclient.android.ui.scaleAlpha
import com.toclient.android.ui.vertical
import com.toclient.ui.state.ConnectionToolEntry
import dev.cluvex.zedsecure.ZedSecureApp
import dev.cluvex.zedsecure.core.LogBus
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.core.AutoSelect
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.core.DnsProbe
import dev.cluvex.zedsecure.data.net.MtuOptimizer
import dev.cluvex.zedsecure.data.net.MtuResult
import dev.cluvex.zedsecure.domain.config.AutoSelectIds
import dev.cluvex.zedsecure.domain.config.DnsTunnelProfile
import dev.cluvex.zedsecure.domain.config.Ikev2Profile
import dev.cluvex.zedsecure.domain.config.MasterDnsProfile
import dev.cluvex.zedsecure.domain.config.SshProfile
import dev.cluvex.zedsecure.domain.config.ProfileSource
import dev.cluvex.zedsecure.domain.config.VpnProfile
import dev.cluvex.zedsecure.domain.config.ConfigParser
import dev.cluvex.zedsecure.domain.config.ShareLink
import dev.cluvex.zedsecure.domain.config.Protocol
import dev.cluvex.zedsecure.domain.ai.AiAgent
import dev.cluvex.zedsecure.domain.ai.AiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TO Client presentation for engines and tools that have no Home screen.
 * Backend calls stay on the existing repositories. This activity only changes
 * how those tools are shown.
 */
class EngineToolsActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences("to_client_ui", MODE_PRIVATE) }
    private val lightTheme by lazy { prefs.getBoolean("light_theme", false) }
    private val gamingMode: Boolean
        get() = prefs.getBoolean("gaming_mode", false)
    private val persian by lazy { prefs.getBoolean("persian", com.toclient.android.ui.ToLanguage.isSystemPersian()) }
    private val palette: ToPalette
        get() = if (gamingMode) {
            ToPalette.gaming(lightTheme)
        } else {
            ToAccentTheme.fromStorage(prefs.getString("accent_theme", null)).palette(lightTheme)
        }
    private val configs: ConfigRepository
        get() = (application as ZedSecureApp).container.configRepository
    private val settings
        get() = (application as ZedSecureApp).container.settingsRepository

    private var connectionPanel: ConnectionToolsPanel? = null
    private var showingLog = false
    private var standaloneEditorMode = false
    private var showingFailureDialog = false
    private var activeEditorDialog: AlertDialog? = null
    private var logAttached = false
    private var logJob: Job? = null
    private var logText: TextView? = null
    private var logScroll: ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.background))
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { handleBack() }
        }
        val editId = intent.getStringExtra(EXTRA_EDIT_PROFILE_ID)
        if (editId != null) {
            standaloneEditorMode = true
            setContentView(View(this).apply { setBackgroundColor(palette.background) })
            renderProfileEditor(editId)
        } else {
            renderTools()
            when (intent.getStringExtra(ConnectionToolEntry.EXTRA)) {
                ConnectionToolEntry.SPEED -> runSpeed()
                ConnectionToolEntry.JOURNEY -> openConnectionPanel(false)
            }
        }
        applySystemBarAppearance()
    }

    private fun applySystemBarAppearance() {
        if (Build.VERSION.SDK_INT < 30) return
        val appearance = if (lightTheme) {
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        } else {
            0
        }
        runCatching {
            window.decorView.post {
                runCatching {
                    window.insetsController?.setSystemBarsAppearance(
                        appearance,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        connectionPanel?.resume()
    }

    override fun onStop() {
        connectionPanel?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        activeEditorDialog?.let { if (it.isShowing) it.dismiss() }
        activeEditorDialog = null
        connectionPanel?.close()
        detachLog()
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("API 24-32 back")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        if (connectionPanel != null) {
            connectionPanel?.close()
            connectionPanel = null
            if (intent.getStringExtra(ConnectionToolEntry.EXTRA) in listOf(ConnectionToolEntry.SPEED, ConnectionToolEntry.JOURNEY)) finish()
            else renderTools()
        } else if (showingLog) closeLog() else finish()
    }

    private fun wrapWithGamingBackdrop(content: View): View {
        if (!gamingMode || lightTheme) return content
        return android.widget.FrameLayout(this).apply {
            setBackgroundColor(palette.background)
            addView(
                GamingBackdropView(this@EngineToolsActivity, palette),
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            addView(
                content,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
    }

    private fun renderTools() {
        showingLog = false
        val root = ScrollView(this).apply {
            setBackgroundColor(if (gamingMode && !lightTheme) android.graphics.Color.TRANSPARENT else palette.background)
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        val column = vertical().apply {
            setPadding(dp(20), dp(18), dp(20), dp(28))
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        column.add(header(
            if (gamingMode) tr("GAMING · ENGINES", "گیمینگ · موتورها") else tr("Engines", "موتورها"),
            tr("Engines and tools", "موتورها و ابزارها"),
            tr("Real cores, logs, and tests", "هسته‌ها، گزارش و آزمایش‌های واقعی"),
        ))
        section(column, tr("Add an engine", "افزودن موتور"), listOf(
            Tool(ToIcon.DNS, tr("DNS tunnel", "تونل DNS"), tr("DNSTT or VayDNS", "DNSTT یا VayDNS")) { addDnsTunnel() },
            Tool(ToIcon.DNS, "MasterDNS", tr("Domain list and key", "فهرست دامنه و کلید")) { addMasterDns() },
            Tool(ToIcon.TUNNEL, "IKEv2", tr("Platform IPsec", "IPsec سیستم")) { addIkev2() },
            Tool(ToIcon.INFO, "SSH", tr("Direct or as a hop", "مستقیم یا به‌عنوان پرش")) { addSsh() },
        ))
        section(column, tr("Import", "درون‌ریزی"), listOf(
            Tool(ToIcon.BACKUP, "OpenVPN", tr("Paste an .ovpn file", "متن یک فایل ovpn را وارد کنید")) { paste("OpenVPN") { text -> configs.addOvpn(text) } },
            Tool(ToIcon.PLUS, tr("sing-box JSON", "JSON سینگ‌باکس"), tr("Full sing-box config", "پیکربندی کامل sing-box")) { paste("sing-box") { text -> configs.addSingBoxConfig(text) } },
            Tool(ToIcon.PLUS, tr("Xray JSON", "JSON ایکس‌ری"), tr("Raw Xray config", "پیکربندی خام Xray")) { paste("Xray JSON") { text -> configs.addRawJson(text) } },
        ))
        section(column, tr("Chains", "زنجیره‌ها"), listOf(
            Tool(ToIcon.ROUTE, tr("Proxy chain", "زنجیره پروکسی"), tr("Ordered compatible profiles", "پروفایل‌های سازگار به ترتیب")) { addChain(cross = false) },
            Tool(ToIcon.ROUTE, tr("Cross-chain", "زنجیره متقابل"), tr("Inner profile carried by an outer profile", "پروفایل داخلی روی پروفایل بیرونی")) { addChain(cross = true) },
            Tool(ToIcon.BOLT, tr("Fastest server", "سریع‌ترین سرور"), tr("Auto-select across saved servers", "انتخاب خودکار میان سرورهای ذخیره‌شده")) {
                if (configs.autoSelectMembers(null).size < 2) {
                    showFailure(tr("Fastest server", "سریع‌ترین سرور"),
                        tr("At least two compatible configurations are required.",
                            "حداقل دو پیکربندی سازگار لازم است."))
                } else {
                    configs.setActive(AutoSelectIds.ALL)
                    showResult(tr("Fastest server", "سریع‌ترین سرور"), tr("Selected", "انتخاب شد"),
                        tr("Fastest-server profile is now active.", "پروفایل سریع‌ترین سرور فعال شد."),
                        success = true, icon = ToIcon.CHECK)
                }
            },
        ))
        section(column, tr("Advanced", "پیشرفته"), listOf(
            Tool(ToIcon.SETTINGS, tr("VPN & Core", "VPN و هسته"),
                tr("Runtime-backed tunnel and core options", "گزینه‌های واقعی تونل و هسته")) {
                editVpnCoreSettings()
            },
            Tool(ToIcon.DNS, tr("Advanced DNS", "DNS پیشرفته"),
                tr("Resolver override, pool and fallback", "حل‌کننده جایگزین، مجموعه و پشتیبان")) {
                editAdvancedDnsSettings()
            },
            Tool(ToIcon.BOLT, tr("Auto-select & failover", "انتخاب خودکار و جایگزینی"),
                tr("Health checks, recovery and switching", "بررسی سلامت، بازیابی و تعویض")) {
                editAutoSelectSettings()
            },
        ))
        section(column, tr("Tests", "آزمایش‌ها"), listOf(
            Tool(ToIcon.ACTIVITY, tr("Live log", "گزارش زنده"), tr("Engine log, not a fixture", "گزارش واقعی موتور")) { openLog() },
            Tool(ToIcon.BOLT, tr("Speed test", "آزمایش سرعت"), tr("Start a Direct or Tunnel measurement", "شروع اندازه‌گیری مستقیم یا تونل")) { runSpeed() },
            Tool(ToIcon.ROUTE, tr("Connection journey", "مسیر اتصال"), tr("Your live network flow · schematic", "جریان شبکه فعلی شما · شماتیک")) { openConnectionPanel(false) },
            Tool(
                ToIcon.ACTIVITY,
                tr("MTU finder", "یافتن MTU"),
                tr("Measures a public network path; recommendation only", "اندازه‌گیری مسیر عمومی شبکه؛ فقط پیشنهاد"),
            ) { runMtu() },
            Tool(ToIcon.DNS, tr("DNS scan", "پویش DNS"), tr("Ranks the built-in resolver list", "رتبه‌بندی حل‌کننده‌های داخلی")) { runDns() },
            Tool(ToIcon.INFO, tr("Assistant", "دستیار"), tr("Uses the key stored in settings", "از کلید ذخیره‌شده در تنظیمات استفاده می‌کند")) { askAssistant() },
        ))
        root.addView(column)
        setContentView(wrapWithGamingBackdrop(root))
    }

    private data class Tool(val icon: ToIcon, val title: String, val detail: String, val action: () -> Unit)

    private fun renderProfileEditor(id: String) {
        val profile = configs.profile(id)
        if (profile == null) {
            showFailure(tr("Edit configuration", "ویرایش پیکربندی"),
                tr("Configuration is no longer available", "پیکربندی دیگر در دسترس نیست"))
            return
        }
        when (val source = profile.source) {
            is ProfileSource.Link -> editLinkProfile(profile, source)
            is ProfileSource.DnsTunnel -> editSpecial(profile, source.settings)
            is ProfileSource.MasterDns -> editSpecial(profile, source.settings)
            is ProfileSource.Ikev2 -> editSpecial(profile, source.settings)
            is ProfileSource.Ssh -> editSpecial(profile, source.settings)
            is ProfileSource.ProxyChain -> editChainProfile(profile, false)
            is ProfileSource.CrossChain -> editChainProfile(profile, true)
            else -> {
                showFailure(tr("Edit configuration", "ویرایش پیکربندی"),
                    tr("This configuration type is not safely editable here.",
                        "این نوع پیکربندی در این بخش به‌طور امن قابل ویرایش نیست."))
            }
        }
    }

    private fun editLinkProfile(profile: VpnProfile, source: ProfileSource.Link) {
        val server = runCatching { ConfigParser.parse(source.link) }.getOrElse {
            showFailure(tr("Edit configuration", "ویرایش پیکربندی"),
                tr("This link cannot be edited safely.", "این پیوند به‌طور امن قابل ویرایش نیست."))
            return
        }
        val credential = when (server.protocol) {
            Protocol.HYSTERIA, Protocol.WIREGUARD, Protocol.AMNEZIAWG -> server.secretKey
            else -> server.userId
        }
        val labels = listOf(
            tr("Name", "نام"), tr("Address", "آدرس"), tr("Port", "درگاه"),
            tr("Credential", "اعتبارنامه"), tr("Transport", "انتقال"),
            tr("Host / authority", "میزبان / authority"), tr("Path / service", "مسیر / سرویس"),
            tr("Security", "امنیت"), "SNI",
        )
        val initial = listOf(
            profile.name, server.address, server.port.toString(), credential,
            server.transport.network, server.transport.host ?: server.transport.authority.orEmpty(),
            server.transport.path ?: server.transport.serviceName.orEmpty(),
            server.tls.security, server.tls.sni.orEmpty(),
        )
        promptManyInitial(tr("Edit ${server.protocol.label}", "ویرایش ${server.protocol.label}"), labels, initial) { v ->
            val port = v[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: server.port
            val edited = server.copy(
                remark = v[0],
                address = v[1],
                port = port,
                userId = if (server.protocol in listOf(Protocol.HYSTERIA, Protocol.WIREGUARD, Protocol.AMNEZIAWG)) {
                    server.userId
                } else v[3],
                secretKey = if (server.protocol in listOf(Protocol.HYSTERIA, Protocol.WIREGUARD, Protocol.AMNEZIAWG)) {
                    v[3]
                } else server.secretKey,
                transport = server.transport.copy(
                    network = v[4].ifBlank { server.transport.network },
                    host = if (v[4].equals("grpc", true)) server.transport.host else v[5].ifBlank { null },
                    authority = if (v[4].equals("grpc", true)) v[5].ifBlank { null } else server.transport.authority,
                    path = if (v[4].equals("grpc", true)) server.transport.path else v[6].ifBlank { null },
                    serviceName = if (v[4].equals("grpc", true)) v[6].ifBlank { null } else server.transport.serviceName,
                ),
                tls = server.tls.copy(security = v[7], sni = v[8].ifBlank { null }),
            )
            val rebuilt = VpnProfile.fromLink(
                ShareLink.build(edited), profile.id, profile.addedAt,
                profile.isLocked, profile.subscriptionId, retainOriginalUri = false,
            ).copy(
                isFavorite = profile.isFavorite,
                lastPingMs = profile.lastPingMs,
                countryCode = profile.countryCode,
                bytesDown = profile.bytesDown,
                bytesUp = profile.bytesUp,
            )
            configs.update(rebuilt)
            finish()
        }
    }

    private fun editSpecial(profile: VpnProfile, value: Any) {
        when (value) {
            is DnsTunnelProfile -> promptManyInitial(tr("DNS tunnel", "تونل DNS"),
                listOf(tr("Name", "نام"), tr("Domain", "دامنه"), tr("Public key", "کلید عمومی"),
                    tr("Resolvers", "حل‌کننده‌ها")),
                listOf(profile.name, value.domain, value.publicKey, value.resolvers)) { v ->
                configs.addDnsTunnel(value.copy(domain = v[1], publicKey = v[2], resolvers = v[3]), v[0], profile.id)
                invalidateEditedOrigin(profile.id); finish()
            }
            is MasterDnsProfile -> promptManyInitial("MasterDNS",
                listOf(tr("Name", "نام"), tr("Domains", "دامنه‌ها"), tr("Key", "کلید"),
                    tr("Resolvers", "حل‌کننده‌ها")),
                listOf(profile.name, value.domains, value.encryptionKey, value.resolvers)) { v ->
                configs.addMasterDns(value.copy(domains = v[1], encryptionKey = v[2], resolvers = v[3]), v[0], profile.id)
                invalidateEditedOrigin(profile.id); finish()
            }
            is Ikev2Profile -> promptManyInitial("IKEv2",
                listOf(tr("Name", "نام"), tr("Server", "سرور"), tr("Remote ID", "شناسه راه‌دور"),
                    tr("Username", "نام کاربری"), tr("Password", "گذرواژه"), "MTU"),
                listOf(profile.name, value.server, value.remoteId, value.username, value.plainPassword(), value.mtu.toString())) { v ->
                configs.addIkev2(value.copy(server = v[1], remoteId = v[2], username = v[3],
                    password = Ikev2Profile.sealPassword(v[4]), mtu = v[5].toIntOrNull()?.coerceIn(1280, 9000) ?: value.mtu),
                    v[0], profile.id)
                invalidateEditedOrigin(profile.id); finish()
            }
            is SshProfile -> promptManyInitial("SSH",
                listOf(tr("Name", "نام"), tr("Host", "میزبان"), tr("Port", "درگاه"),
                    tr("Username", "نام کاربری"), tr("Password", "گذرواژه"),
                    tr("Private key", "کلید خصوصی"), tr("Key passphrase", "عبارت عبور کلید")),
                listOf(profile.name, value.host, value.port.toString(), value.username, value.password,
                    value.privateKey, value.keyPassphrase)) { v ->
                val edited = value.copy(
                    host = v[1],
                    port = v[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: value.port,
                    username = v[3],
                    password = v[4],
                    privateKey = v[5],
                    keyPassphrase = v[6],
                    authType = if (v[5].isNotBlank()) SshProfile.AUTH_KEY else SshProfile.AUTH_PASSWORD,
                )
                configs.update(VpnProfile.fromSsh(edited, profile.id, profile.addedAt, v[0]).copy(
                    subscriptionId = profile.subscriptionId,
                    lastPingMs = profile.lastPingMs,
                    countryCode = profile.countryCode,
                    bytesDown = profile.bytesDown,
                    bytesUp = profile.bytesUp,
                    isFavorite = profile.isFavorite,
                ))
                finish()
            }
        }
    }

    private fun invalidateEditedOrigin(id: String) {
        configs.profile(id)?.let { configs.update(it.copy(originalUri = null, originalUriExact = false)) }
    }

    private fun editChainProfile(profile: VpnProfile, cross: Boolean) = chainEditor(cross, profile)

    private fun chainEditor(cross: Boolean, existing: VpnProfile? = null) {
        val title = if (cross) tr("Cross-chain", "زنجیره متقابل") else tr("Proxy chain", "زنجیره پروکسی")
        val candidates = if (cross) configs.profiles.value.filter {
            it.id != existing?.id && !it.isAutoSelect && !it.isLocked && !it.isCrossChain &&
                (it.canCarryChain || it.canDialThroughProxy)
        } else configs.proxyChainCandidates(existing?.id)
        if (candidates.size < 2) {
            showFailure(title, tr("At least two compatible profiles are required.", "حداقل دو پروفایل سازگار لازم است."))
            return
        }
        // Physical order: device -> carrier/entry -> exit -> destination.
        val selected = (if (cross) existing?.crossChainSettings()?.let { listOf(it.second, it.first) }
            else existing?.proxyChainSettings()).orEmpty().toMutableList()
        val name = EditText(this).apply {
            setText(existing?.name.orEmpty()); hint = tr("Name", "نام"); setTextColor(palette.text)
            setHintTextColor(palette.muted)
            typeface = com.toclient.android.ui.ToTypography.typeface(this@EngineToolsActivity)
            backgroundTintList = android.content.res.ColorStateList.valueOf(palette.line)
        }
        val rows = vertical()
        val body = vertical().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            add(label(tr("Device → entry / carrier → exit → destination", "دستگاه ← ورودی / حامل ← خروجی ← مقصد"), palette.textSecondary, 13f))
            add(name); add(rows)
        }
        fun button(text: String, click: () -> Unit) = android.widget.Button(this).apply {
            this.text = text; isAllCaps = false
            setTextColor(palette.text)
            typeface = com.toclient.android.ui.ToTypography.typeface(this@EngineToolsActivity, Typeface.BOLD)
            backgroundTintList = null
            background = roundedBackground(palette.elevated, dp(12).toFloat(), palette.line, dp(1))
            setOnClickListener { click() }
        }
        lateinit var render: () -> Unit
        fun choose(index: Int) {
            val choices = candidates.filter { candidate ->
                (candidate.id !in selected || selected.getOrNull(index) == candidate.id) &&
                    (!cross || if (index == 0) candidate.canCarryChain else candidate.canDialThroughProxy) &&
                    (!cross || selected.getOrNull(1 - index) == null || runCatching {
                        val carrier = if (index == 0) candidate.id else selected[0]
                        val exit = if (index == 1) candidate.id else selected[1]
                        configs.crossChainMembers(VpnProfile.fromCrossChain(exit, carrier, existing?.id ?: "validation", 0L, "Validation"))
                    }.isSuccess)
            }
            if (choices.isEmpty()) {
                showFailure(title, if (cross) tr(
                    "No compatible profile available. Cross-chain needs different engines; use Proxy chain for two Xray profiles.",
                    "پروفایل سازگاری موجود نیست. زنجیره متقابل به موتورهای متفاوت نیاز دارد؛ برای دو پروفایل Xray از Proxy chain استفاده کنید."
                ) else tr("No compatible profile available.", "پروفایل سازگاری موجود نیست."))
                return
            }
            dialog(if (index == 0) tr("Entry / carrier", "ورودی / حامل") else tr("Exit / next hop", "خروجی / مرحله بعد"))
                .setSingleChoiceItems(choices.map { it.name }.toTypedArray(), choices.indexOfFirst { it.id == selected.getOrNull(index) }) { picker, which ->
                    if (index < selected.size) selected[index] = choices[which].id else selected.add(choices[which].id)
                    picker.dismiss(); render()
                }.setNegativeButton(tr("Cancel", "لغو"), null).show()
        }
        render = {
            rows.removeAllViews()
            if (cross) {
                repeat(2) { index -> rows.add(button((if (index == 0) tr("1 · Carrier", "۱ · حامل") else tr("2 · Exit", "۲ · خروجی")) + " : " +
                    (selected.getOrNull(index)?.let { configs.profile(it)?.name } ?: tr("Choose", "انتخاب"))) {
                    if (index == 1 && selected.isEmpty()) choose(0) else choose(index)
                }) }
            } else {
                selected.toList().forEachIndexed { index, id ->
                    rows.add(button("${index + 1} · ${configs.profile(id)?.name ?: tr("Missing member", "عضو حذف‌شده")}") { choose(index) })
                    val controls = LinearLayout(this)
                    controls.add(button("↑") { if (index > 0) { java.util.Collections.swap(selected, index, index - 1); render() } }.apply {
                        contentDescription = tr("Move earlier", "انتقال به مرحله قبل"); isEnabled = index > 0; alpha = if (isEnabled) 1f else .35f
                    }, 0, dp(48), 1f)
                    controls.add(button("↓") { if (index < selected.lastIndex) { java.util.Collections.swap(selected, index, index + 1); render() } }.apply {
                        contentDescription = tr("Move later", "انتقال به مرحله بعد"); isEnabled = index < selected.lastIndex; alpha = if (isEnabled) 1f else .35f
                    }, 0, dp(48), 1f)
                    controls.add(button(tr("Remove", "حذف")) { selected.removeAt(index); render() }, 0, dp(48), 1f)
                    rows.add(controls)
                }
                rows.add(button(tr("Add hop", "افزودن مرحله")) { choose(selected.size) })
            }
        }
        render()
        val editor = dialog(title).setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton(tr("Save", "ذخیره"), null)
            .setNegativeButton(tr("Cancel", "لغو")) { _, _ ->
                if (standaloneEditorMode && !isFinishing) finish()
            }
            .create()
        activeEditorDialog = editor
        editor.setOnCancelListener {
            if (standaloneEditorMode && !isFinishing) finish()
        }
        editor.setOnDismissListener {
            if (activeEditorDialog === editor) activeEditorDialog = null
            if (standaloneEditorMode && !showingFailureDialog && !isFinishing) finish()
        }
        editor.setOnShowListener {
            applyToDialog(editor, palette)
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    val chainName = name.text.toString().trim().ifBlank { selected.joinToString(" → ") { configs.profile(it)?.name.orEmpty() } }
                    if (cross) {
                        require(selected.size == 2 && selected.distinct().size == 2) { tr("Choose two different profiles.", "دو پروفایل متفاوت انتخاب کنید.") }
                        val probe = VpnProfile.fromCrossChain(selected[1], selected[0], existing?.id ?: "validation", 0L, chainName)
                        configs.crossChainMembers(probe)
                        val plan = dev.cluvex.zedsecure.core.StartPlanner(this).plan(probe)
                        require(plan !is dev.cluvex.zedsecure.core.StartPlanner.Plan.Failure) {
                            (plan as dev.cluvex.zedsecure.core.StartPlanner.Plan.Failure).message
                        }
                        configs.saveCrossChain(selected[1], selected[0], chainName, existing?.id)
                    } else {
                        configs.validateProxyChain(selected, existing?.id)
                        configs.saveProxyChain(selected.toList(), chainName, existing?.id)
                    }
                }.onSuccess { editor.dismiss(); finish() }
                    .onFailure { showFailure(title, if (it is dev.cluvex.zedsecure.data.config.CrossChainRuntimeConflictException)
                        tr("Cross-chain requires different engines. For two Xray profiles, use Proxy chain.", "زنجیره متقابل به موتورهای متفاوت نیاز دارد. برای دو پروفایل Xray از Proxy chain استفاده کنید.")
                        else it.message ?: tr("Invalid chain", "زنجیره نامعتبر")) }
            }
        }
        editor.show()
    }

    private fun option(label: String, checked: Boolean): CheckBox = CheckBox(this).apply {
        text = label
        isChecked = checked
        setTextColor(palette.text)
        typeface = com.toclient.android.ui.ToTypography.typeface(this@EngineToolsActivity)
        buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
    }

    private fun editVpnCoreSettings() {
        val s = settings.settings.value
        val kill = option(tr("Kill switch", "کلید قطع"), s.killSwitch)
        val sniff = option(tr("Protocol sniffing", "تشخیص پروتکل"), s.sniffingEnabled)
        val routeOnly = option(tr("Route only; do not rewrite destination", "فقط مسیریابی؛ مقصد بازنویسی نشود"), s.routeOnly)
        val localProxy = option(tr("Local proxy", "پروکسی محلی"), s.enableLocalProxy)
        val sharing = option(tr("LAN proxy sharing", "اشتراک پروکسی در شبکه محلی"), s.proxySharing)
        val udp = option(tr("SOCKS UDP", "UDP در SOCKS"), s.socksEnableUdp)
        val mux = option(tr("Xray multiplexing", "چندگانه‌سازی Xray"), s.muxEnabled)
        val fragment = option(tr("TLS fragmentation", "قطعه‌بندی TLS"), s.fragmentEnabled)
        val body = vertical().apply {
            setPadding(dp(18), dp(6), dp(18), 0)
            listOf(kill, sniff, routeOnly, localProxy, sharing, udp, mux, fragment).forEach(::add)
        }
        dialog(tr("VPN & Core", "VPN و هسته")).setView(body)
            .setPositiveButton(tr("Save", "ذخیره")) { _, _ ->
                settings.update {
                    it.copy(
                        killSwitch = kill.isChecked,
                        sniffingEnabled = sniff.isChecked,
                        routeOnly = routeOnly.isChecked,
                        enableLocalProxy = localProxy.isChecked,
                        proxySharing = sharing.isChecked,
                        socksEnableUdp = udp.isChecked,
                        muxEnabled = mux.isChecked,
                        fragmentEnabled = fragment.isChecked,
                    )
                }
            }.setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun editAdvancedDnsSettings() {
        val s = settings.settings.value
        val override = option(tr("Global resolver override", "حل‌کننده سراسری جایگزین"), s.dnsGlobalResolverEnabled)
        val resolvers = styledInput(tr("Resolvers, one per line", "حل‌کننده‌ها، هر خط یکی"), s.dnsGlobalResolvers)
        val pool = option(tr("Resolver pool", "مجموعه حل‌کننده"), s.dnsPoolEnabled)
        val poolValues = styledInput(tr("Pool entries, one per line", "اعضای مجموعه، هر خط یکی"), s.dnsPoolText)
        val verify = option(tr("Full pool verification", "بررسی کامل مجموعه"), s.dnsPoolFullVerification)
        val customRemote = option(tr("Use custom remote DNS", "استفاده از DNS راه‌دور سفارشی"),
            s.remoteDnsMode == "custom")
        val primary = styledInput(tr("Remote DNS primary", "DNS راه‌دور اصلی"), s.remoteDnsPrimary)
        val fallback = styledInput(tr("Remote DNS fallback", "DNS راه‌دور پشتیبان"), s.remoteDnsFallback)
        val workers = styledInput(
            tr("DNS workers: per_query / two / three / five", "کارگرهای DNS: per_query / two / three / five"),
            s.dnsWorkerMode,
        )
        val body = vertical().apply {
            setPadding(dp(18), dp(6), dp(18), 0)
            add(override); add(resolvers).margin(top = 6)
            add(pool).margin(top = 8); add(poolValues).margin(top = 6)
            add(verify); add(customRemote)
            add(primary).margin(top = 8); add(fallback).margin(top = 6); add(workers).margin(top = 6)
        }
        dialog(tr("Advanced DNS", "DNS پیشرفته")).setView(body)
            .setPositiveButton(tr("Save", "ذخیره")) { _, _ ->
                settings.update {
                    it.copy(
                        dnsGlobalResolverEnabled = override.isChecked,
                        dnsGlobalResolvers = resolvers.text.toString().trim(),
                        dnsPoolEnabled = pool.isChecked,
                        dnsPoolText = poolValues.text.toString().trim(),
                        dnsPoolFullVerification = verify.isChecked,
                        remoteDnsMode = if (customRemote.isChecked) "custom" else "default",
                        remoteDnsPrimary = primary.text.toString().trim(),
                        remoteDnsFallback = fallback.text.toString().trim(),
                        dnsWorkerMode = workers.text.toString().trim()
                            .takeIf { it in setOf("per_query", "two", "three", "five") }
                            ?: it.dnsWorkerMode,
                    )
                }
            }.setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun editAutoSelectSettings() {
        val s = settings.settings.value
        val retry = option(tr("Retry and recover failed members", "تلاش مجدد و بازیابی اعضای ناموفق"), s.autoSelectRetry)
        val check = styledInput(tr("Active check interval (seconds)", "فاصله بررسی فعال (ثانیه)"), s.autoSelectCheckSeconds.toString())
        val sweep = styledInput(tr("Full sweep interval (minutes)", "فاصله بررسی کامل (دقیقه)"), s.autoSelectSweepMinutes.toString())
        val margin = styledInput(tr("Switch margin (percent)", "حاشیه تعویض (درصد)"), s.autoSelectSwitchMargin.toString())
        listOf(check, sweep, margin).forEach { it.inputType = InputType.TYPE_CLASS_NUMBER }
        val session = AutoSelect.session.value
        val health = session?.status?.members?.joinToString("\n") { member ->
            "${session.memberProfiles[member.tag] ?: member.tag}: ${member.health.name} · " +
                if (member.delayMs >= 0) "${member.delayMs} ms" else "—"
        }.orEmpty()
        val body = vertical().apply {
            setPadding(dp(18), dp(6), dp(18), 0)
            add(retry); add(check).margin(top = 6); add(sweep).margin(top = 6); add(margin).margin(top = 6)
            if (health.isNotBlank()) add(label(
                tr("Current member health\n", "سلامت فعلی اعضا\n") + health,
                palette.textSecondary, 12f,
            )).margin(top = 10)
        }
        dialog(tr("Auto-select & failover", "انتخاب خودکار و جایگزینی")).setView(body)
            .setPositiveButton(tr("Save", "ذخیره")) { _, _ ->
                settings.update {
                    it.copy(
                        autoSelectRetry = retry.isChecked,
                        autoSelectCheckSeconds = check.text.toString().toIntOrNull()?.coerceIn(5, 3600)
                            ?: it.autoSelectCheckSeconds,
                        autoSelectSweepMinutes = sweep.text.toString().toIntOrNull()?.coerceIn(1, 1440)
                            ?: it.autoSelectSweepMinutes,
                        autoSelectSwitchMargin = margin.text.toString().toIntOrNull()?.coerceIn(0, 500)
                            ?: it.autoSelectSwitchMargin,
                    )
                }
            }.setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun section(parent: LinearLayout, title: String, tools: List<Tool>) {
        parent.add(label(title.uppercase(), if (gamingMode) palette.primary else palette.muted, 11f, Typeface.BOLD).apply {
            setPadding(dp(4), dp(16), dp(4), dp(8))
        })
        val card = vertical().apply {
            background = if (gamingMode) {
                gamingGradientCardBackground(palette, dp(12).toFloat(), active = false, strokeWidth = dp(1))
            } else {
                roundedBackground(palette.glass, dp(18).toFloat(), palette.line, dp(1))
            }
        }
        tools.forEachIndexed { index, tool ->
            if (index > 0) card.add(View(this).apply {
                setBackgroundColor(palette.line)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            })
            card.add(toolRow(tool))
        }
        parent.add(card)
    }

    private fun toolRow(tool: Tool): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        isClickable = true
        isFocusable = true
        contentDescription = tool.detail
        add(ToIconView(this@EngineToolsActivity, tool.icon, palette.primary), dp(22), dp(22))
        add(vertical().apply {
            setPaddingRelative(dp(12), 0, 0, 0)
            add(label(tool.title, palette.text, 15f, Typeface.BOLD))
            add(label(tool.detail, palette.textSecondary, 11f).apply { setPadding(0, dp(3), 0, 0) })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { tool.action() }
    }

    private fun header(eyebrow: String, title: String, subtitle: String): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.add(iconButton(ToIcon.BACK, tr("Back", "بازگشت")) { handleBack() })
        row.add(vertical().apply {
            setPaddingRelative(dp(12), 0, 0, 0)
            add(label(eyebrow.uppercase(), if (gamingMode) palette.primary else palette.muted, 10f, Typeface.BOLD))
            add(label(title, palette.text, 26f, Typeface.BOLD).apply { setPadding(0, dp(4), 0, 0) })
            add(label(subtitle, palette.textSecondary, 12f).apply { setPadding(0, dp(4), 0, 0) })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        return row
    }

    private fun iconButton(icon: ToIcon, description: String, action: () -> Unit): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = roundedBackground(
                palette.glass,
                dp(if (gamingMode) 10 else 14).toFloat(),
                if (gamingMode) palette.primary.scaleAlpha(.44f) else palette.line,
                dp(1),
            )
            contentDescription = description
            isClickable = true
            isFocusable = true
            add(ToIconView(this@EngineToolsActivity, icon, if (gamingMode) palette.primary else palette.text), dp(22), dp(22))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { action() }
        }

    private fun addNamed(kind: String, create: (String) -> Any) {
        prompt(kind, tr("Name", "نام")) { name ->
            runCatching { create(name.ifBlank { kind }) }
                .onSuccess {
                    showResult(kind, tr("Added", "افزوده شد"), tr("$kind was added.", "$kind افزوده شد."), true, ToIcon.CHECK) { finish() }
                }
                .onFailure { showFailure(kind, it.message ?: tr("Could not add $kind", "افزودن $kind ممکن نشد")) }
        }
    }

    private fun addDnsTunnel() {
        val engines = arrayOf("DNSTT", "VayDNS")
        var selected = 0
        dialog(tr("DNS tunnel engine", "موتور تونل DNS"))
            .setSingleChoiceItems(engines, selected) { _, which -> selected = which }
            .setPositiveButton(tr("Continue", "ادامه")) { _, _ ->
                val engine = if (selected == 1) {
                    DnsTunnelProfile.ENGINE_VAYDNS
                } else {
                    DnsTunnelProfile.ENGINE_DNSTT
                }
                promptDnsTunnel(engine)
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun promptDnsTunnel(engine: String) {
        promptMany(
            tr("DNS tunnel", "تونل DNS"),
            listOf(tr("Name", "نام"), tr("Domain", "دامنه"), tr("Public key", "کلید عمومی")),
        ) { values ->
            runCatching {
                configs.addDnsTunnel(
                    DnsTunnelProfile(engine = engine, domain = values[1], publicKey = values[2]),
                    values[0].ifBlank { if (engine == DnsTunnelProfile.ENGINE_VAYDNS) "VayDNS" else "DNSTT" },
                )
            }.onSuccess {
                showResult(
                    tr("DNS tunnel", "تونل DNS"),
                    tr("Added", "افزوده شد"),
                    tr("${if (engine == DnsTunnelProfile.ENGINE_VAYDNS) "VayDNS" else "DNSTT"} tunnel was added.",
                        "تونل ${if (engine == DnsTunnelProfile.ENGINE_VAYDNS) "VayDNS" else "DNSTT"} افزوده شد."),
                    true,
                    ToIcon.CHECK,
                ) { finish() }
            }.onFailure {
                showFailure(
                    tr("DNS tunnel", "تونل DNS"),
                    it.message ?: tr("Could not add DNS tunnel", "افزودن تونل DNS ممکن نشد"),
                )
            }
        }
    }

    private fun addMasterDns() {
        promptMany("MasterDNS", listOf(tr("Name", "نام"), tr("Domains", "دامنه‌ها"), tr("Key", "کلید"))) { values ->
            runCatching {
                configs.addMasterDns(MasterDnsProfile(domains = values[1], encryptionKey = values[2]), values[0].ifBlank { "MasterDNS" })
            }.onSuccess {
                showResult("MasterDNS", tr("Added", "افزوده شد"), tr("MasterDNS was added.", "MasterDNS افزوده شد."), true, ToIcon.CHECK) { finish() }
            }.onFailure { showFailure("MasterDNS", it.message ?: tr("Could not add MasterDNS", "افزودن MasterDNS ممکن نشد")) }
        }
    }

    private fun addIkev2() {
        promptMany("IKEv2", listOf(tr("Name", "نام"), tr("Server", "سرور"), tr("Username", "نام کاربری"), tr("Password", "گذرواژه"))) { values ->
            runCatching {
                configs.addIkev2(Ikev2Profile(server = values[1], username = values[2], password = values[3]), values[0].ifBlank { "IKEv2" })
            }.onSuccess {
                showResult("IKEv2", tr("Added", "افزوده شد"), tr("IKEv2 was added.", "IKEv2 افزوده شد."), true, ToIcon.CHECK) { finish() }
            }.onFailure { showFailure("IKEv2", it.message ?: tr("Could not add IKEv2", "افزودن IKEv2 ممکن نشد")) }
        }
    }

    private fun addSsh() {
        promptMany("SSH", listOf(tr("Name", "نام"), tr("Host", "میزبان"), tr("Username", "نام کاربری"), tr("Password", "گذرواژه"))) { values ->
            runCatching {
                configs.addSsh(SshProfile(host = values[1], username = values[2], password = values[3]), values[0].ifBlank { "SSH" })
            }.onSuccess {
                showResult("SSH", tr("Added", "افزوده شد"), tr("SSH was added.", "SSH افزوده شد."), true, ToIcon.CHECK) { finish() }
            }.onFailure { showFailure("SSH", it.message ?: tr("Could not add SSH", "افزودن SSH ممکن نشد")) }
        }
    }

    private fun addChain(cross: Boolean) = chainEditor(cross)

    private fun paste(title: String, save: (String) -> Result<*>) {
        prompt(title, tr("Configuration", "پیکربندی"), "") { text ->
            scope.launch(Dispatchers.IO) {
                val result = save(text)
                withContext(Dispatchers.Main) {
                    result.onSuccess {
                        showResult(title, tr("Saved", "ذخیره شد"), tr("Configuration was saved.", "پیکربندی ذخیره شد."), true, ToIcon.CHECK) { finish() }
                    }.onFailure { showFailure(title, it.message ?: tr("Not a valid configuration", "پیکربندی معتبر نیست")) }
                }
            }
        }
    }

    private fun openLog() {
        if (!logAttached) {
            LogBus.attach()
            logAttached = true
        }
        showingLog = true
        val scroll = ScrollView(this).apply {
            setBackgroundColor(if (gamingMode && !lightTheme) android.graphics.Color.TRANSPARENT else palette.background)
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        val column = vertical().apply { setPadding(dp(16), dp(16), dp(16), dp(24)) }
        column.add(header(
            if (gamingMode) tr("GAMING · ENGINE", "گیمینگ · موتور") else tr("Engine", "موتور"),
            tr("Live log", "گزارش زنده"),
            tr("Newest lines stay at the bottom", "جدیدترین خطوط پایین می‌مانند"),
        ))
        val body = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(palette.text)
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = if (gamingMode) {
                gamingGradientCardBackground(palette, dp(12).toFloat(), active = false, strokeWidth = dp(1))
            } else {
                roundedBackground(palette.elevated, dp(16).toFloat(), palette.line, dp(1))
            }
        }
        logText = body
        logScroll = scroll
        column.add(body).margin(top = 14)
        scroll.addView(column)
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (showingLog) scroll.post { if (showingLog) scroll.fullScroll(View.FOCUS_DOWN) }
        }
        val screen = vertical().apply {
            setBackgroundColor(if (gamingMode && !lightTheme) android.graphics.Color.TRANSPARENT else palette.background)
            add(scroll, ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            val footer = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(12)) }
            footer.add(android.widget.Button(this@EngineToolsActivity).apply {
                text = tr("Copy last 50 lines", "کپی ۵۰ خط آخر")
                isAllCaps = false
                setTextColor(palette.primary)
                typeface = com.toclient.android.ui.ToTypography.typeface(this@EngineToolsActivity, Typeface.BOLD)
                backgroundTintList = null
                background = roundedBackground(
                    palette.elevated,
                    dp(if (gamingMode) 10 else 14).toFloat(),
                    if (gamingMode) palette.primary.scaleAlpha(.44f) else palette.line,
                    dp(1),
                )
                setOnClickListener {
                    val tail = LogTail.latest(LogBus.lines.value)
                    if (tail.isBlank()) {
                        android.widget.Toast.makeText(this@EngineToolsActivity, tr("No log to copy.", "گزارشی برای کپی نیست."), android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("TO Client log", tail))
                        android.widget.Toast.makeText(this@EngineToolsActivity, tr("Log copied", "گزارش کپی شد"), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }, ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
            add(footer, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        setContentView(wrapWithGamingBackdrop(screen))
        logJob?.cancel()
        logJob = scope.launch {
            LogBus.lines.collect { lines -> if (showingLog) renderLogLines(lines) }
        }
    }

    private fun renderLogLines(lines: List<String>) {
        val shown = lines.takeLast(200)
        val text = if (shown.isEmpty()) {
            tr("No engine log yet.", "هنوز گزارش موتوری نیست.")
        } else {
            val styled = android.text.SpannableStringBuilder()
            shown.forEachIndexed { index, line ->
                if (index > 0) styled.append('\n')
                val start = styled.length
                styled.append(line)
                val levelColor = logLevelColor(line)
                if (levelColor != null) {
                    styled.setSpan(
                        android.text.style.ForegroundColorSpan(levelColor),
                        start,
                        styled.length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
            styled
        }
        logText?.text = text
        logScroll?.post { logScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun logLevelColor(line: String): Int? {
        val marker = when {
            line.startsWith("E/") || " E/" in line -> palette.error
            line.startsWith("W/") || " W/" in line -> palette.warning
            line.startsWith("I/") || " I/" in line -> palette.primary
            line.startsWith("D/") || line.startsWith("V/") -> palette.textSecondary
            else -> null
        }
        return marker
    }

    private fun closeLog() {
        showingLog = false
        logJob?.cancel()
        logJob = null
        logText = null
        logScroll = null
        detachLog()
        renderTools()
    }

    private fun detachLog() {
        if (logAttached) {
            LogBus.detach()
            logAttached = false
        }
    }

    private fun runSpeed() = openConnectionPanel(true)

    private fun openConnectionPanel(speed: Boolean) {
        connectionPanel?.close()
        connectionPanel = ConnectionToolsPanel(
            this,
            scope,
            palette,
            persian,
            configs,
            gamingMode = gamingMode,
        ) { handleBack() }
            .also { setContentView(if (speed) it.speedView() else it.journeyView()) }
    }

    private fun runMtu() {
        val dialog = resultDialog(tr("MTU finder", "یافتن MTU"), tr("Running", "در حال اجرا"),
            label(tr("Measuring path MTU…", "در حال اندازه‌گیری MTU مسیر…"), palette.textSecondary, 13f), true, ToIcon.ACTIVITY)
        dialog.show()
        scope.launch {
            val result = MtuOptimizer.optimize()
            dialog.dismiss()
            val (ok, message) = when (result) {
                is MtuResult.Measured -> true to tr(
                    "Public path MTU ${result.pathMtu}; recommended ${result.recommended}. This result was not applied. Set MTU manually for the intended profile.",
                    "MTU مسیر عمومی ${result.pathMtu}؛ مقدار پیشنهادی ${result.recommended}. این نتیجه اعمال نشد؛ MTU را برای پروفایل موردنظر به‌صورت دستی تنظیم کنید.",
                )
                MtuResult.VpnActive -> false to tr("Disconnect before measuring MTU", "پیش از اندازه‌گیری MTU اتصال را قطع کنید")
                is MtuResult.NotMeasurable -> false to tr("Could not measure MTU", "اندازه‌گیری MTU ممکن نشد")
            }
            showResult(tr("MTU finder", "یافتن MTU"), if (ok) tr("Measured", "اندازه‌گیری شد") else tr("Not measured", "اندازه‌گیری نشد"), message, ok, if (ok) ToIcon.CHECK else ToIcon.INFO)
        }
    }

    private fun runDns() {
        val dialog = resultDialog(tr("DNS scan", "پویش DNS"), tr("Running", "در حال اجرا"),
            label(tr("Scanning resolvers…", "در حال پویش حل‌کننده‌ها…"), palette.textSecondary, 13f), true, ToIcon.DNS)
        dialog.show()
        scope.launch(Dispatchers.IO) {
            val ranked = DnsProbe.fastest(listOf("1.1.1.1", "8.8.8.8", "9.9.9.9", "1.0.0.1"))
            withContext(Dispatchers.Main) {
                dialog.dismiss()
                val ok = ranked.isNotEmpty()
                showResult(tr("DNS scan", "پویش DNS"), if (ok) tr("Ranked", "رتبه‌بندی شد") else tr("No answer", "پاسخی نبود"),
                    if (ok) ranked.joinToString("\n") else tr("No resolver answered", "هیچ حل‌کننده‌ای پاسخ نداد"), ok, if (ok) ToIcon.CHECK else ToIcon.INFO)
            }
        }
    }

    private fun askAssistant() {
        val ai = settings.settings.value.ai
        if (!ai.enabled || !ai.hasKey()) {
            prompt(tr("Assistant key", "کلید دستیار"), tr("API key", "کلید API")) { key ->
                settings.update { current -> current.copy(ai = current.ai.withKey(current.ai.provider, key).copy(enabled = true)) }
                showResult(tr("Assistant", "دستیار"), tr("Saved", "ذخیره شد"), tr("Assistant key saved", "کلید دستیار ذخیره شد"), true, ToIcon.CHECK)
            }
            return
        }
        prompt(tr("Assistant", "دستیار"), tr("Ask", "بپرسید")) { question ->
            val dialog = resultDialog(tr("Assistant", "دستیار"), tr("Running", "در حال اجرا"),
                label(tr("Waiting for an answer…", "در انتظار پاسخ…"), palette.textSecondary, 13f), true, ToIcon.INFO)
            dialog.show()
            scope.launch(Dispatchers.IO) {
                val client = AiClient.of(ai.provider, ai.key())
                val agent = AiAgent(
                    client = client,
                    bridge = dev.cluvex.zedsecure.ai.AndroidAiBridge.create(configs, settings, {}, { null }),
                    model = ai.model().ifBlank { client.models().getOrNull()?.firstOrNull()?.id ?: "gemini-2.5-flash" },
                    systemPrompt = "You help operate this VPN client. Be brief.",
                    allowChanges = ai.allowChanges,
                )
                val turns = agent.ask(emptyList(), question)
                val answer = turns.lastOrNull { it.role == dev.cluvex.zedsecure.domain.ai.AiRole.ASSISTANT }?.text
                    ?: turns.lastOrNull()?.error
                    ?: tr("No answer", "پاسخی نیست")
                val failed = turns.none { it.role == dev.cluvex.zedsecure.domain.ai.AiRole.ASSISTANT && it.text.isNotBlank() }
                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    showResult(tr("Assistant", "دستیار"), if (failed) tr("Failed", "ناموفق") else tr("Answer", "پاسخ"), answer, !failed, if (failed) ToIcon.INFO else ToIcon.CHECK)
                }
            }
        }
    }

    private fun prompt(title: String, hint: String, initial: String = "", onSave: (String) -> Unit) {
        val input = styledInput(hint, initial)
        dialog(title).setView(wrap(input)).setPositiveButton(tr("Save", "ذخیره")) { _, _ -> onSave(input.text.toString().trim()) }
            .setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun promptMany(title: String, hints: List<String>, onSave: (List<String>) -> Unit) {
        val inputs = hints.map { styledInput(it, "") }
        val box = vertical().apply {
            setPadding(dp(18), dp(8), dp(18), 0)
            inputs.forEach { add(it).margin(top = 8) }
        }
        dialog(title).setView(box).setPositiveButton(tr("Save", "ذخیره")) { _, _ -> onSave(inputs.map { it.text.toString().trim() }) }
            .setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun promptManyInitial(
        title: String,
        hints: List<String>,
        initial: List<String>,
        onSave: (List<String>) -> Unit,
    ) {
        val inputs = hints.mapIndexed { index, hint -> styledInput(hint, initial.getOrElse(index) { "" }) }
        val box = vertical().apply {
            setPadding(dp(18), dp(8), dp(18), 0)
            inputs.forEach { add(it).margin(top = 8) }
        }
        val editorDialog = dialog(title).setView(box)
            .setPositiveButton(tr("Save", "ذخیره")) { _, _ ->
                runCatching { onSave(inputs.map { it.text.toString().trim() }) }
                    .onFailure {
                        activeEditorDialog = null
                        showFailure(
                            title,
                            it.message ?: tr("Could not save", "ذخیره ممکن نشد"),
                            closeStandaloneOnDismiss = true,
                        )
                    }
            }
            .setNegativeButton(tr("Cancel", "لغو")) { _, _ ->
                if (standaloneEditorMode && !isFinishing) finish()
            }
            .create()
        activeEditorDialog = editorDialog
        editorDialog.setOnCancelListener {
            if (standaloneEditorMode && !isFinishing) finish()
        }
        editorDialog.setOnDismissListener {
            if (activeEditorDialog === editorDialog) activeEditorDialog = null
            if (standaloneEditorMode && !showingFailureDialog && !isFinishing) finish()
        }
        editorDialog.show()
    }

    private fun styledInput(hint: String, initial: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(initial)
        setTextColor(palette.text)
        setHintTextColor(palette.muted)
        typeface = com.toclient.android.ui.ToTypography.typeface(this@EngineToolsActivity)
        background = com.toclient.android.ui.inputBackground(palette, dp(12).toFloat(), dp(1), palette.glass)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun wrap(view: View): View = vertical().apply {
        setPadding(dp(18), dp(8), dp(18), 0)
        add(view)
    }

    private fun showFailure(title: String, message: String, closeStandaloneOnDismiss: Boolean = false) {
        val closeWhenDismissed = standaloneEditorMode && (closeStandaloneOnDismiss || activeEditorDialog?.isShowing != true)
        if (closeWhenDismissed) showingFailureDialog = true
        showResult(title, tr("Failed", "ناموفق"), message, false, ToIcon.INFO) {
            if (closeWhenDismissed) {
                showingFailureDialog = false
                if (!isFinishing) finish()
            }
        }
    }

    private fun showResult(title: String, status: String, message: String, success: Boolean, icon: ToIcon, onClose: (() -> Unit)? = null) {
        val body = vertical().apply {
            setPadding(dp(18), dp(6), dp(18), dp(4))
            add(LinearLayout(this@EngineToolsActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                add(ToIconView(this@EngineToolsActivity, icon, if (success) palette.primary else palette.error), dp(22), dp(22))
                add(label(status, if (success) palette.primary else palette.error, 13f, Typeface.BOLD).apply {
                    setPaddingRelative(dp(8), 0, 0, 0)
                })
            })
            add(label(message, palette.text, 14f).apply { setPadding(0, dp(10), 0, 0) })
        }
        resultDialog(title, status, body, running = false, icon = icon).apply {
            setOnDismissListener { onClose?.invoke() }
        }.show()
    }

    private fun resultDialog(title: String, status: String, body: View, running: Boolean, icon: ToIcon): AlertDialog {
        return dialog(title).setView(body).setPositiveButton(tr("Close", "بستن"), null).create().also {
            it.setOnShowListener { _ ->
                applyToDialog(it, palette)
                it.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(palette.primary)
            }
            if (running) it.setTitle("$title · $status")
        }
    }

    private fun dialog(title: String): AlertDialog.Builder = ToAlertDialogBuilder(
        this,
        if (lightTheme) com.toclient.android.R.style.Theme_TOClient_Dialog_Light
        else com.toclient.android.R.style.Theme_TOClient_Dialog_Dark,
        palette,
    ).setTitle(title)

    private fun tr(en: String, fa: String): String = if (persian) fa else en

    companion object {
        const val EXTRA_EDIT_PROFILE_ID = "edit_profile_id"
    }
}
