package com.toclient.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.integration.android.IntentIntegrator
import com.google.zxing.qrcode.QRCodeWriter
import com.toclient.android.compat.AndroidCompatibility
import com.toclient.android.compat.CompatibilityIssue
import com.toclient.android.ui.ConnectionOrbView
import com.toclient.android.ui.GamingBackdropView
import com.toclient.android.ui.LiveSpeedHistoryStore
import com.toclient.android.ui.LiveSpeedSparklineView
import com.toclient.android.ui.OrbMotionSnapshot
import com.toclient.android.ui.OrbState
import com.toclient.android.ui.PresentationMotion
import com.toclient.android.ui.metricLabel
import com.toclient.android.ui.updateMetricValue
import com.toclient.android.ui.SubscriptionUsageView
import com.toclient.android.ui.ToAccentTheme
import com.toclient.android.ui.ToAlertDialogBuilder
import com.toclient.android.ui.ToIcon
import com.toclient.android.ui.ToIconView
import com.toclient.android.ui.QuickPingBoltStrikeView
import com.toclient.android.ui.QuickPingIconView
import com.toclient.android.ui.ToMetrics
import com.toclient.android.ui.ToPalette
import com.toclient.android.ui.AppFontMode
import com.toclient.android.ui.ToTypography
import com.toclient.android.ui.UpdatedTimeFormatter
import com.toclient.android.ui.StableMetricTextView
import com.toclient.android.ui.PingColors
import com.toclient.android.ui.ToSurfaceLevel
import com.toclient.android.ui.add
import com.toclient.android.ui.animateScreenEntrance
import com.toclient.android.ui.animateSelectionPop
import com.toclient.android.ui.animateSoftEntrance
import com.toclient.android.ui.dp
import com.toclient.android.ui.installPressFeedback
import com.toclient.android.ui.inputBackground
import com.toclient.android.ui.label
import com.toclient.android.ui.margin
import com.toclient.android.ui.marginRelative
import com.toclient.android.ui.roundedBackground
import com.toclient.android.ui.scaleAlpha
import com.toclient.android.ui.showToClientMessage
import com.toclient.android.ui.surfaceBackground
import com.toclient.android.ui.useTabularFigures
import com.toclient.android.ui.vertical
import com.toclient.ui.bridge.UiCoreBridge
import com.toclient.ui.form.UiFormChecks
import com.toclient.ui.state.ConnectionState
import com.toclient.ui.state.ConnectionToolEntry
import com.toclient.ui.state.DnsPolicy
import com.toclient.ui.state.ExitInfoPreview
import com.toclient.ui.state.LatencyTestStatus
import com.toclient.ui.state.LiveSessionRates
import com.toclient.ui.state.PerAppMode
import com.toclient.ui.state.ProbeKind
import com.toclient.ui.state.ProbeResult
import com.toclient.ui.state.ProbeStatus
import com.toclient.ui.state.ProfileProbeStore
import com.toclient.ui.state.ProfileRowInteraction
import com.toclient.ui.state.PerAppPolicy
import com.toclient.ui.state.ProfileId
import com.toclient.ui.state.ProfileSource
import com.toclient.ui.state.SourceSelectionPreferences
import com.toclient.ui.state.ManualPingPreferences
import com.toclient.ui.state.ReconnectPolicy
import com.toclient.ui.state.RoutingAction
import com.toclient.ui.state.RoutingRule
import com.toclient.ui.state.Subscription
import com.toclient.ui.state.SubscriptionId
import com.toclient.ui.state.SubscriptionUpdateResult
import com.toclient.ui.state.TaggedTrafficCounter
import com.toclient.ui.state.TrafficCounter
import com.toclient.ui.state.TrafficSnapshot
import com.toclient.ui.state.TrafficCounterSource
import com.toclient.ui.state.TrafficPresentation
import com.toclient.ui.state.UiFixtures
import com.toclient.ui.state.UiSnapshot
import com.toclient.ui.state.VpnProfile
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Preserved TO Client screen host.
 *
 * Visual builders are copied from the original activity and are not restyled.
 * Engine, tunnel, importer, subscription fetch, backup crypto, and persistence
 * calls are not included. Attach a [UiCoreBridge] to drive the same screens
 * from another Core. With no bridge, this host only demonstrates existing
 * visual states. It is not a VPN client.
 */
class MainActivity : Activity() {
    internal data class ExitInfo(val ip: String, val location: String, val isp: String)
    private data class InstalledAppChoice(
        val label: String,
        val packageName: String,
        val icon: android.graphics.drawable.Drawable,
    )

    private enum class Screen {
        HOME, PROFILES, DIAGNOSTICS, SETTINGS, PROFILE_DETAIL, DNS, ROUTING,
        NETWORK, SUBSCRIPTIONS, BACKUP, ABOUT,
    }

    private enum class PendingDocument { IMPORT, QR_IMAGE, EXPORT_BACKUP, RESTORE_BACKUP }
    private enum class ConfigurationSort { DEFAULT, LATENCY, NAME, FAVORITES }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val connectionFlow = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    private val trafficFlow = MutableStateFlow<TrafficSnapshot?>(null)
    private val displayConfig = mutableMapOf<String, String>()
    private var coreBridge: UiCoreBridge? = null
    private var previewJob: Job? = null
    private var trafficJob: Job? = null
    private var connectionGeneration = 0
    private var sessionReady = false
    private val screens = ArrayDeque<Screen>()
    private var screen = Screen.HOME
    private var profiles = emptyList<VpnProfile>()
    private var subscriptions = emptyList<Subscription>()
    private val bulkSelection = com.toclient.ui.state.ProfileSelection()
    private var autoUpdateSubscriptions = false
    private var subscriptionUpdateIntervalHours = 12
    private var subscriptionUserAgentPresets = emptyMap<String, String>()
    private var selectedProfileId: ProfileId? = null
    private var selectedSubscriptionId: SubscriptionId? = null
    private val expandedSubscriptionIds = mutableSetOf<SubscriptionId>()
    private var pendingConnectId: ProfileId? = null
    private var pendingDocument: PendingDocument? = null
    private var pendingBackupBytes: ByteArray? = null
    private var pendingRestoreBytes: ByteArray? = null
    private var connectionState: ConnectionState = ConnectionState.Idle
    private var runningProfile: VpnProfile? = null
    private var runningSubscriptionName: String? = null
    private var traffic: TrafficSnapshot? = null
    private var previousTraffic: TrafficSnapshot? = null
    private val liveRates = LiveSessionRates()
    private val probeStore = ProfileProbeStore()
    private val manualPings by lazy { ManualPingPreferences(getSharedPreferences(PREFS, MODE_PRIVATE)) }
    private var contentScroll: ScrollView? = null
    private var renderedScreen: Screen? = null
    private var profilesScrollY = 0
    private var pingTestButton: TextView? = null
    private var probeBatchIds: List<String> = emptyList()
    private var latencySelectFastest = false
    private var lightTheme = false
    private var accentTheme = ToAccentTheme.DEFAULT
    private var persian = false
    private var showNotificationTraffic = true
    private var downloadValue: TextView? = null
    private var uploadValue: TextView? = null
    private var downloadArrow: TextView? = null
    private var uploadArrow: TextView? = null
    private var trafficCaption: TextView? = null
    private var durationValue: TextView? = null
    private val diagnosticMetricValues = mutableMapOf<String, TextView>()
    private var diagnosticMetricShape: String? = null
    private var totalDownloadValue: TextView? = null
    private var totalUploadValue: TextView? = null
    private var quickPingValue: TextView? = null
    private var gamingPingCellValue: TextView? = null
    private var quickPingBolt: View? = null
    private var quickPingRunning = false
    private var quickPingResult: String? = null
    private var startupScheduled = false
    private var suppressConnectionRender = false
    private var renderedHomeKey: String? = null
    private var orbView: ConnectionOrbView? = null
    private var savedHomeOrbMotion: OrbMotionSnapshot? = null
    private var diagPipelineExpanded = false
    private var diagCompatExpanded = false
    private var headlineView: TextView? = null
    private var supportingView: TextView? = null
    private var liveSessionCard: View? = null
    private var speedSparklineView: LiveSpeedSparklineView? = null
    private var profilesContentHost: LinearLayout? = null
    private var profilesAnchorChildCount = 0
    private var sourceChipStripScroll: HorizontalScrollView? = null
    private var sourceChipRow: LinearLayout? = null
    private val sourceChipViews = mutableMapOf<String, View>()
    private var latencyTesting = false
    private var latencyTestCompleted = 0
    private var latencyTestTotal = 0
    private var latencyTestingProfileId: ProfileId? = null
    @Volatile private var latencyCancelRequested = false
    // Only main-thread UI callbacks touch this queue. Never retain rows across a refresh.
    private val updatingSources = mutableSetOf<String>()
    private data class DeferredTest(val source: String, val kind: ProbeKind, val fastest: Boolean)
    private var afterUpdate: DeferredTest? = null

    fun completeSourceRefresh(source: String, success: Boolean) {
        updatingSources.remove(source)
        val pending = afterUpdate?.takeIf { it.source == source } ?: return
        afterUpdate = null
        if (screen == Screen.PROFILES) render()
        if (!success || isFinishing || isDestroyed || latencyTesting ||
            selectedSubscriptionId?.value != source) return
        val current = profilesFor(SubscriptionId(source))
        if (current.isNotEmpty()) startSubscriptionPing(current, pending.kind, pending.fastest)
    }
    private var latencyTestJob: Job? = null
    private var configurationSearch = ""
    private var configurationSort = ConfigurationSort.DEFAULT
    private var exitInfo: ExitInfo? = null
    private var exitInfoLoading = false
    private var exitInfoSessionKey: String? = null
    private var loading = true
    private var themePickerDialog: AlertDialog? = null
    private var gamingMode = false
    private var startupUpdateChecked = false
    internal var pendingCreatedGamingName: String? = null
    private val homeStatus = com.toclient.ui.state.HomeStatusPresentation()
    private var homeStatusJob: Job? = null
    private val palette: ToPalette get() = if (gamingMode) ToPalette.gaming(lightTheme) else accentTheme.palette(lightTheme)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configurationSort = getSharedPreferences(PREFS, MODE_PRIVATE).getString("configuration_sort", null)
            ?.let { runCatching { ConfigurationSort.valueOf(it) }.getOrNull() } ?: ConfigurationSort.DEFAULT
        getSharedPreferences(PREFS, MODE_PRIVATE).let {
            lightTheme = it.getBoolean(KEY_LIGHT, false)
            accentTheme = ToAccentTheme.fromStorage(it.getString(KEY_ACCENT_THEME, null))
            persian = it.getBoolean(KEY_PERSIAN, com.toclient.android.ui.ToLanguage.isSystemPersian())
            showNotificationTraffic = it.getBoolean(KEY_SHOW_NOTIFICATION_TRAFFIC, true)
            gamingMode = it.getBoolean(KEY_GAMING_MODE, false)
            val modeProfileRaw = it.getString(
                if (gamingMode) KEY_GAMING_PROFILE else KEY_BYPASS_PROFILE,
                null,
            ) ?: it.getString(KEY_SELECTED_PROFILE, null)
            modeProfileRaw?.let { raw ->
                runCatching { ProfileId(raw) }.getOrNull()?.let { id -> selectedProfileId = id }
            }
            it.getString(KEY_SELECTED_SUBSCRIPTION, null)?.let { raw ->
                runCatching { SubscriptionId(raw) }.getOrNull()
                    ?.let { id -> selectedSubscriptionId = id }
            }
        }
        configureWindow()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { handleBack() }
        }
        render()
        android.view.Choreographer.getInstance().postFrameCallback {
            if (!startupScheduled) {
                startupScheduled = true
                startCoreAfterFirstFrame()
            }
        }
        window?.decorView?.post { checkLastCrashReport() }
        scope.launch {
            connectionFlow.collectLatest { state ->
                val previous = connectionState
                connectionState = state
                updateHomeStatus(state)
                // Selection is supplied independently. Session events must not
                // select/relabel a different configuration after refresh.
                when (state) {
                    is ConnectionState.Connected -> {
                        LiveSpeedHistoryStore.ensureSession("${state.profileId.value}:${state.connectedAtMillis}:${state.networkGeneration}")
                        loadExitInfoFor(state)
                    }
                    ConnectionState.Idle, is ConnectionState.Failed, is ConnectionState.Stopping -> {
                        if (state !is ConnectionState.Stopping) {
                            exitInfo = null
                            exitInfoLoading = false
                            exitInfoSessionKey = null
                            quickPingResult = null
                            quickPingRunning = false
                        }
                        LiveSpeedHistoryStore.reset()
                    }
                    else -> Unit
                }
                liveRates.onState(state)
                if (!suppressConnectionRender && state != previous) {
                    if (screen == Screen.HOME && patchHomeConnection()) Unit
                    else if (screen == Screen.HOME || screen == Screen.DIAGNOSTICS || screen == Screen.PROFILES) render()
                }
                syncPreviewTraffic(state)
            }
        }
        scope.launch {
            trafficFlow.collectLatest { snapshot ->
                if (snapshot == null && liveRates.showsLive(connectionState)) return@collectLatest
                liveRates.apply(snapshot)
                if (snapshot != null) {
                    previousTraffic = snapshot
                    traffic = snapshot
                } else if (!liveRates.showsLive(connectionState)) {
                    traffic = null
                }
                updateTrafficViews(recordGraphSample = snapshot != null)
            }
        }
    }

    override fun onResume() {
        super.onResume()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedIntent(intent)
    }

    override fun onDestroy() {
        coreBridge?.onHostDestroyed()
        scope.cancel()
        pendingBackupBytes?.fill(0)
        pendingRestoreBytes?.fill(0)
        super.onDestroy()
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Used as the API 24-32 compatibility back entry point")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        if (bulkSelection.active) { bulkSelection.exit(); render(); return }
        if (screens.isNotEmpty()) {
            screen = screens.removeLast()
            render()
        } else if (screen != Screen.HOME) {
            screen = Screen.HOME
            render()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    @Deprecated("Deprecated in Android API; retained for API 24 compatibility")
    var onActivityResultExtra: ((Int, Int, Intent?) -> Boolean)? = null

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (onActivityResultExtra?.invoke(requestCode, resultCode, data) == true) return
        val scanResult = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scanResult != null) {
            scanResult.contents?.let(::handleDecodedQr)
                ?: toast(tr("QR scan cancelled", "اسکن QR لغو شد"))
            return
        }
        if (requestCode == REQUEST_VPN_CONSENT) {
            coreBridge?.onVpnConsentResult(resultCode == RESULT_OK)
            pendingConnectId = null
            return
        }
        if (requestCode != REQUEST_DOCUMENT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (pendingDocument) {
            PendingDocument.IMPORT -> importDocument(uri)
            PendingDocument.QR_IMAGE -> importQrImage(uri)
            PendingDocument.EXPORT_BACKUP -> writeBackup(uri)
            PendingDocument.RESTORE_BACKUP -> readBackup(uri)
            null -> Unit
        }
        pendingDocument = null
    }

    private fun configureWindow() {
        val decorView = window.decorView
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        if (Build.VERSION.SDK_INT >= 30) {
            decorView.windowInsetsController?.setSystemBarsAppearance(
                if (lightTheme) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = when {
                !lightTheme -> 0
                Build.VERSION.SDK_INT >= 26 ->
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                else -> View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
        decorView.layoutDirection =
            if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    }

    private fun startCoreAfterFirstFrame() {
        scope.launch(Dispatchers.Default) {
            runCatching { corePreload?.invoke() }
            withContext(Dispatchers.Main) {
                if (isFinishing || sessionReady || coreBridge != null) return@withContext
                val installer = coreInstaller
                if (installer != null) {
                    coreBridge = runCatching { installer(this@MainActivity) }.getOrElse {
                        showGlassFeedback(
                            tr("Secure core did not start", "هسته امن راه‌اندازی نشد"),
                            ToIcon.INFO,
                        )
                        null
                    }
                    coreBridge?.onLanguageChanged(persian)
                    coreBridge?.onNotificationTrafficTotals(showNotificationTraffic)
                    return@withContext
                }
                loadFixtureSnapshot()
                sessionReady = true
                loading = false
                render()
                handleSharedIntent(intent)
            }
        }
    }

    private fun loadFixtureSnapshot() {
        val fixture = intent?.getStringExtra(EXTRA_FIXTURE) ?: "populated"
            val snapshot = UiFixtures.snapshot(fixture)
            profiles = snapshot.profiles
            subscriptions = snapshot.subscriptions
            displayConfig.clear()
            displayConfig.putAll(snapshot.displayConfig)
            if (selectedProfileId == null || profiles.none { it.id == selectedProfileId }) {
                selectedProfileId = snapshot.selectedProfileId
            }
            if (selectedSubscriptionId == null || subscriptions.none { it.id == selectedSubscriptionId }) {
                selectedSubscriptionId = snapshot.selectedSubscriptionId
            }
            val connected = snapshot.connection as? ConnectionState.Connected
            if (connected != null && snapshot.exitInfo != null) {
                exitInfoSessionKey = "${connected.profileId.value}:${connected.networkGeneration}:${connected.connectedAtMillis}"
                exitInfo = ExitInfo(snapshot.exitInfo.ip, snapshot.exitInfo.location, snapshot.exitInfo.isp)
                exitInfoLoading = false
            }
            connectionState = snapshot.connection
            updateHomeStatus(snapshot.connection)
            connectionFlow.value = snapshot.connection
            trafficFlow.value = snapshot.traffic
    }

    private fun reloadData(after: (() -> Unit)? = null) {
        if (!sessionReady) {
            if (coreBridge == null && !startupScheduled) startCoreAfterFirstFrame()
            after?.invoke()
            return
        }
        loading = false
        persistSelection()
        render()
        after?.invoke()
    }

    private fun render() {
        val previousOrb = orbView
        if (previousOrb != null) {
            savedHomeOrbMotion = previousOrb.captureMotionSnapshot()
        }
        val currentScroll = contentScroll?.scrollY ?: 0
        if (screen == Screen.PROFILES) {
            if (renderedScreen != Screen.PROFILES) {
                profilesScrollY = 0
            } else if (currentScroll > 0 || profilesScrollY == 0) {
                profilesScrollY = currentScroll
            }
        }
        val savedScroll = if (screen == Screen.PROFILES) profilesScrollY else currentScroll
        val targetScreen = screen
        configureWindow()
        downloadValue = null
        uploadValue = null
        downloadArrow = null
        uploadArrow = null
        trafficCaption = null
        durationValue = null
        diagnosticMetricValues.clear()
        diagnosticMetricShape = null
        totalDownloadValue = null
        totalUploadValue = null
        quickPingValue = null
        gamingPingCellValue = null
        quickPingBolt = null
        pingTestButton = null
        renderedHomeKey = null
        orbView = null
        headlineView = null
        supportingView = null
        liveSessionCard = null
        speedSparklineView = null
        profilesContentHost = null
        profilesAnchorChildCount = 0
        sourceChipStripScroll = null
        sourceChipRow = null
        sourceChipViews.clear()
        val root = FrameLayout(this).apply { setBackgroundColor(palette.background) }
        if (gamingMode) {
            root.addView(
                GamingBackdropView(this, palette),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(0, 0, 0, dp(104))
        }
        contentScroll = scroll
        val content = vertical().apply {
            setPadding(dp(ToMetrics.PAGE_HORIZONTAL_DP), dp(18), dp(ToMetrics.PAGE_HORIZONTAL_DP), dp(32))
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        when (screen) {
            Screen.HOME -> if (gamingMode) buildGamingHome(content, previousOrb) else buildHome(content, previousOrb)
            Screen.PROFILES -> if (gamingMode) buildGamingProfiles(content) else buildProfiles(content)
            Screen.DIAGNOSTICS -> buildDiagnostics(content)
            Screen.SETTINGS -> buildSettings(content)
            Screen.PROFILE_DETAIL -> buildProfileDetail(content)
            Screen.DNS -> buildDns(content)
            Screen.ROUTING -> buildRouting(content)
            Screen.NETWORK -> buildNetwork(content)
            Screen.SUBSCRIPTIONS -> buildSubscriptions(content)
            Screen.BACKUP -> buildBackup(content)
            Screen.ABOUT -> buildAbout(content)
        }
        val prevScreen = renderedScreen
        val animateTabSwitch = prevScreen != null && rootTabIndex(prevScreen) != rootTabIndex(targetScreen)
        if (prevScreen != null && prevScreen != targetScreen) {
            val prevTab = rootTabIndex(prevScreen)
            val nextTab = rootTabIndex(targetScreen)
            val direction = if (prevTab != null && nextTab != null && prevTab != nextTab) {
                (if (nextTab > prevTab) 1 else -1) * (if (persian) -1 else 1)
            } else 0
            content.animateScreenEntrance(direction = direction, durationMs = 165L)
        }
        scroll.addView(
            content,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        root.addView(scroll)
        val bottomNav = buildBottomNav(animateSelection = animateTabSwitch)
        val navParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(72),
            Gravity.BOTTOM,
        ).apply { setMargins(dp(15), 0, dp(15), dp(14)) }
        root.addView(bottomNav, navParams)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val topInset = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.systemBars()).top
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop
            }
            val bottomInset = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            v.setPadding(0, topInset, 0, 0)
            scroll.setPadding(0, 0, 0, dp(104) + bottomInset)
            navParams.bottomMargin = dp(14) + bottomInset
            bottomNav.layoutParams = navParams
            insets
        }
        setContentView(root)
        if (savedScroll > 0) {
            val observer = scroll.viewTreeObserver
            observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (observer.isAlive) {
                        observer.removeOnPreDrawListener(this)
                    }
                    if (contentScroll !== scroll || screen != targetScreen) return true
                    scroll.scrollTo(0, savedScroll)
                    return false
                }
            })
        }
        renderedScreen = targetScreen
        if (targetScreen == Screen.PROFILES) {
            scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                profilesScrollY = scrollY
            }
        }
        updateTrafficViews(recordGraphSample = false)
        updateLatencyViews()
    }

    private fun buildHome(parent: LinearLayout, previousOrb: ConnectionOrbView? = null) {
        val state = connectionState
        val profile = selectedProfile()
        val sessionProfile = connectionProfile()
        val subscription = selectedSubscription()
        val connected = state is ConnectionState.Connected
        val failed = state is ConnectionState.Failed
        val hasAnySource = subscriptions.isNotEmpty() || profiles.any { it.source is ProfileSource.Manual }
        parent.add(headerBrand(subscription, hasAnySource))
        parent.add(modeSwitcherControl()).margin(top = 10)
        oppositeModeActiveBanner(expectGaming = false)?.let { banner ->
            parent.add(banner).margin(top = 10)
        }
        parent.add(homeConfigurationRow(profile, state) { navigateRoot(Screen.PROFILES) })
            .margin(top = 10)

        val orbState = when (state) {
            is ConnectionState.Connected -> OrbState.CONNECTED
            is ConnectionState.Reconnecting -> OrbState.RECONNECTING
            is ConnectionState.Failed -> OrbState.ERROR
            is ConnectionState.Stopping -> OrbState.DISCONNECTING
            ConnectionState.Idle -> OrbState.DISCONNECTED
            else -> OrbState.CONNECTING
        }
        val orb = ConnectionOrbView(this).apply {
            palette = this@MainActivity.palette
            this.state = orbState
            if (previousOrb != null) {
                continueVisualsFrom(previousOrb)
            } else {
                restoreMotionSnapshot(savedHomeOrbMotion)
            }
            installPressFeedback(.98f)
            contentDescription = "${connectionActionLabel(state)}. ${connectionHeadline(state, profile)}"
            setOnClickListener {
                microHaptic(this)
                connectOrDisconnect()
            }
        }
        orbView = orb
        if (accentTheme == ToAccentTheme.HELLO_KITTY) {
            parent.add(FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.hello_kitty_theme)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    imageTintList = android.content.res.ColorStateList.valueOf(palette.primary)
                    alpha = if (lightTheme) 0.09f else 0.12f
                    rotation = -3f
                    translationX = dp(10).toFloat()
                    translationY = dp(8).toFloat()
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(dp(200), dp(172), Gravity.CENTER))
                addView(orb, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            }, ViewGroup.LayoutParams.MATCH_PARENT, dp(256)).margin(top = 4)
        } else {
            parent.add(orb, ViewGroup.LayoutParams.MATCH_PARENT, dp(256)).margin(top = 4)
        }
        val headline = label(connectionHeadline(state, profile), palette.text, 21f, Typeface.BOLD, Gravity.CENTER).apply {
            minHeight = dp(30); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        headlineView = headline
        parent.add(headline).margin(top = 6)
        val supporting = label(connectionSupportingText(state, profile), if (failed) palette.error else palette.textSecondary,
            12.5f, gravityValue = Gravity.CENTER).apply {
            setPadding(dp(18), dp(4), dp(18), 0)
            minHeight = dp(32); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        supportingView = supporting
        parent.add(supporting)
        if (connected && sessionProfile != null) {
            parent.clipChildren = false
            parent.clipToPadding = false
            parent.add(
                quickPingControl(true),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL
            }.margin(top = 10)
        }
        val liveCard = statisticsCard(tr("Live session", "نشست زنده"), active = connected) {
            val metrics = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
                gravity = Gravity.CENTER
                isBaselineAligned = false
            }
            metrics.addView(metricBlock("↓", tr("Download", "دریافت"), true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            metrics.addView(metricBlock("↑", tr("Upload", "ارسال"), false),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(metrics, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            val sparkline = LiveSpeedSparklineView(this@MainActivity).apply {
                palette = this@MainActivity.palette
                tag = "home:sparkline"
                contentDescription = tr("Live transfer graph", "نمودار زنده انتقال")
                val peakBps = LiveSpeedHistoryStore.allTimePeakBps()
                peakText = if (peakBps > 0L) "${tr("Peak", "اوج")} ${formatBytes(peakBps)}/s" else ""
                syncFromStore(animateLatest = false)
            }
            speedSparklineView = sparkline
            addView(sparkline, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply { setMargins(0, dp(6), 0, dp(2)) })
            trafficCaption = label(
                if (connected) tr("Current transfer speed", "سرعت لحظه‌ای انتقال")
                else tr("Traffic appears after a connection starts", "ترافیک پس از شروع اتصال نمایش داده می‌شود"),
                palette.muted, 10.5f, gravityValue = Gravity.CENTER,
            ).apply { setPadding(0, dp(2), 0, 0) }
            add(trafficCaption!!)
        }.apply {
            visibility = if (connected) View.VISIBLE else View.GONE
        }
        liveSessionCard = liveCard
        parent.add(liveCard).margin(top = 14)

        val totalsCard = statisticsCard(ls(R.string.total_overall)) {
            val totals = LinearLayout(this@MainActivity).apply { weightSum = 3f }
            totalDownloadValue = metricLabel("—", palette.text, 14f, Typeface.BOLD, Gravity.CENTER)
                .useTabularFigures()
            totalUploadValue = metricLabel("—", palette.text, 14f, Typeface.BOLD, Gravity.CENTER)
                .useTabularFigures()
            totals.add(trafficTotalBlock(totalDownloadValue!!, tr("Downloaded", "دریافت‌شده")),
                0, dp(52), 1f)
            totals.add(trafficTotalBlock(totalUploadValue!!, tr("Uploaded", "ارسال‌شده")),
                0, dp(52), 1f)
            totals.add(liveDurationMetric(
                if (state is ConnectionState.Connected) formatDuration(System.currentTimeMillis() - state.connectedAtMillis) else "—",
                tr("Duration", "مدت"),
            ), 0, dp(52), 1f)
            add(totals)
        }.apply {
            visibility = if (connected) View.VISIBLE else View.GONE
        }
        parent.add(totalsCard).margin(top = 10)

        if (connected) {
            val unavailable = tr("Unavailable", "در دسترس نیست")
            val loadingValue = tr("Loading…", "در حال بارگذاری…")
            detailGroup(parent, tr("Exit network", "شبکه خروجی"), listOf(
                tr("Location", "موقعیت") to (exitInfo?.location
                    ?: if (exitInfoLoading) loadingValue else unavailable),
                tr("Exit IP", "آی‌پی خروجی") to (exitInfo?.ip
                    ?: if (exitInfoLoading) loadingValue else unavailable),
                "ISP" to (exitInfo?.isp
                    ?: if (exitInfoLoading) loadingValue else unavailable),
            ))
        }

        renderedHomeKey = homeStructureKey()
        when {
            !sessionReady && coreInstaller != null -> loadingCard(
                parent,
                tr("Starting secure core…", "در حال راه‌اندازی هسته امن…"),
            )
            subscriptions.isEmpty() && profiles.isEmpty() -> emptyCard(
                parent,
                tr("Start with a trusted source", "با یک منبع معتبر شروع کنید"),
                tr("Add a subscription or import one configuration.", "یک اشتراک اضافه کنید یا یک پیکربندی وارد کنید."),
                tr("Add source", "افزودن منبع"),
            ) { showImportChoices() }
            subscription != null && profilesFor(subscription.id).isEmpty() ->
                parent.add(messageCard(
                    tr("Subscription has no configurations", "اشتراک پیکربندی ندارد"),
                    tr("Refresh it or inspect the last update error.", "آن را به‌روز کنید یا خطای آخر را بررسی کنید."),
                    palette.warning,
                )).margin(top = 18)
            failed -> parent.add(messageCard(
                (state as ConnectionState.Failed).reason.name,
                state.message,
                palette.error,
            )).margin(top = 18)
        }
    }

    private fun buildProfiles(parent: LinearLayout) {
        parent.add(pageHeader(
            tr("Subscription → configuration", "اشتراک ← پیکربندی"),
            tr("Configurations", "پیکربندی‌ها"),
            tr("Choose a source, then choose its server", "ابتدا منبع و سپس سرور آن را انتخاب کنید"),
            ToIcon.PLUS,
        ) { showImportChoices() })
        parent.add(modeSwitcherControl()).margin(top = 6, bottom = 6)
        addHelloKittyBackgroundDecoration(parent, Gravity.END, -6f)
        if (loading) {
            loadingCard(parent, tr("Loading encrypted configurations…", "در حال بارگذاری پیکربندی‌های رمزگذاری‌شده…"))
            return
        }
        val hasManual = profiles.any { it.source is ProfileSource.Manual }
        val totalSources = subscriptions.size + if (hasManual) 1 else 0
        sectionTitle(
            parent,
            tr("Sources", "منابع"),
            if (totalSources > 0) "$totalSources" else null,
            if (totalSources > 1) ({ showHomeSubscriptionQuickPicker(fromProfiles = true) }) else null,
        )
        if (subscriptions.isEmpty() && !hasManual) {
            emptyCard(
                parent,
                tr("No sources yet", "هنوز منبعی وجود ندارد"),
                tr("Subscriptions stay separate and keep ownership of their configurations.",
                    "اشتراک‌ها جدا می‌مانند و مالکیت پیکربندی‌های خود را حفظ می‌کنند."),
                tr("Add source", "افزودن منبع"),
            ) { showImportChoices() }
            return
        }

        val stripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        val chipsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(0, dp(2), 0, dp(2))
        }
        sourceChipRow = chipsContainer
        subscriptions.forEachIndexed { index, subscription ->
            val chip = sourceChip(subscription)
            sourceChipViews[subscription.id.value] = chip
            chipsContainer.add(chip, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .marginRelative(start = if (index > 0) 8 else 0)
        }
        if (hasManual) {
            val chip = sourceChip(null)
            sourceChipViews[LOCAL_SOURCE_KEY] = chip
            chipsContainer.add(chip, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .marginRelative(start = if (subscriptions.isNotEmpty()) 8 else 0)
        }
        val hScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            tag = "profiles:source_strip"
            addView(chipsContainer, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        sourceChipStripScroll = hScroll
        stripRow.add(hScroll, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (totalSources > 1) {
            stripRow.add(iconButton(ToIcon.LIST, tr("All sources", "همه منابع")) {
                showHomeSubscriptionQuickPicker(fromProfiles = true)
            }.apply {
                tag = "profiles:all_sources"
            }, dp(48), dp(48)).marginRelative(start = 8)
        }
        parent.add(stripRow).margin(top = 4, bottom = 4)
        centerSelectedSourceChip(animate = false)

        profilesContentHost = parent
        profilesAnchorChildCount = parent.childCount
        buildProfilesBody(parent)
    }

    private fun buildProfilesBody(parent: LinearLayout) {
        val sourceName = selectedSubscription()?.name ?: tr("Local configurations", "پیکربندی‌های محلی")
        val allCandidates = profilesFor(selectedSubscriptionId)
        val candidates = visibleConfigurations(allCandidates)
        sectionTitle(parent, sourceName, "${candidates.size}/${allCandidates.size} ${tr("configs", "پیکربندی")}")
        selectedSubscription()?.takeUnless { it.isManualGroup }?.let { subscription ->
            val subscriptionActions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            subscriptionActions.add(secondaryButton(ls(R.string.subscription_update)) {
                refreshSubscription(subscription)
            }, 0, dp(48), 1f)
            subscriptionActions.add(iconButton(ToIcon.MORE, tr("Subscription actions", "عملیات اشتراک")) {
                showSubscriptionActions(subscription)
            }, dp(48), dp(48)).marginRelative(start = 8)
            parent.add(subscriptionActions).margin(bottom = 8)
            parent.add(subscriptionUsagePanel(subscription)).margin(bottom = 8)
        }
        if (bulkSelection.active) {
            val controls = LinearLayout(this).apply { weightSum = 3f }
            controls.add(compactAction(tr("${bulkSelection.ids.size} selected", "${bulkSelection.ids.size} انتخاب")) {
                val eligible = candidates.filter { !it.id.value.startsWith("auto:") }.map { it.id.value }
                bulkSelection.toggleAll(eligible); render()
            }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f)
            controls.add(compactAction(tr("Actions", "عملیات")) { showBulkActions() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f)
                .marginRelative(start = 8)
            controls.add(compactAction(tr("Done", "پایان")) { bulkSelection.exit(); render() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f)
                .marginRelative(start = 8)
            parent.add(controls).margin(bottom = 8)
        }
        if (allCandidates.isNotEmpty()) {
            val controls = LinearLayout(this).apply { weightSum = if (configurationSearch.isEmpty()) 2f else 3f }
            controls.add(compactAction(
                if (configurationSearch.isEmpty()) tr("Search", "جستجو")
                else tr("Search: $configurationSearch", "جستجو: $configurationSearch"),
            ) { showConfigurationSearch() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f)
            controls.add(compactAction(
                tr("Sort: ${configurationSortLabel()}", "مرتب‌سازی: ${configurationSortLabel()}"),
            ) { showConfigurationSort() }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f).marginRelative(start = 8)
            if (configurationSearch.isNotEmpty()) {
                controls.add(compactAction(tr("Clear", "پاک کردن")) {
                    configurationSearch = ""
                    render()
                }, 0, dp(ToMetrics.BUTTON_HEIGHT_DP), 1f).marginRelative(start = 8)
            }
            parent.add(controls).margin(bottom = 8)
        }
        if (allCandidates.isEmpty()) {
            emptyCard(
                parent,
                tr("No configurations", "پیکربندی وجود ندارد"),
                tr("Refresh this subscription or import a local configuration.",
                    "این اشتراک را به‌روز کنید یا یک پیکربندی محلی وارد کنید."),
                if (selectedSubscriptionId != null) tr("Refresh", "به‌روزرسانی") else tr("Import", "درون‌ریزی"),
            ) {
                selectedSubscription()?.let(::refreshSubscription) ?: showImportChoices()
            }
        } else if (candidates.isEmpty()) {
            emptyCard(
                parent,
                tr("No matching configurations", "پیکربندی منطبق پیدا نشد"),
                tr("Change or clear the current search.", "جستجوی فعلی را تغییر دهید یا پاک کنید."),
                tr("Clear search", "پاک کردن جستجو"),
            ) {
                configurationSearch = ""
                render()
            }
        } else {
            val pingButton = secondaryButton(
                if (latencyTesting) {
                    tr("Cancel · $latencyTestCompleted/$latencyTestTotal",
                        "لغو · $latencyTestCompleted/$latencyTestTotal")
                } else if (afterUpdate != null) tr("Cancel · Waiting for update", "لغو · منتظر به‌روزرسانی")
                else tr("Ping Test", "آزمایش پینگ"),
            ) {
                if (latencyTesting || afterUpdate != null) cancelPingNow()
                else showPingTestChooser(allCandidates)
            }
            pingTestButton = pingButton
            parent.add(pingButton).margin(bottom = 6)
            candidates.forEach { profile ->
                parent.add(configurationRow(
                    profile,
                    select = {
                        if (bulkSelection.active) {
                            if (!profile.id.value.startsWith("auto:")) bulkSelection.toggle(profile.id.value)
                            render()
                        } else selectProfile(profile)
                    },
                    overflow = { showConfigurationActions(profile) },
                )).margin(top = 8)
            }
        }
    }

    private fun buildProfileDetail(parent: LinearLayout) {
        val profile = selectedProfile()
        if (profile == null) {
            parent.add(backHeader(tr("Profile unavailable", "پروفایل در دسترس نیست"), ""))
            emptyCard(parent, tr("This profile no longer exists", "این پروفایل دیگر وجود ندارد"), "", tr("Back", "بازگشت")) {
                navigateRoot(Screen.PROFILES)
            }
            return
        }
        parent.add(backHeader(profile.name, tr("Network identity", "هویت شبکه")))
        val hero = vertical().apply {
            background = roundedBackground(palette.glass, dp(22).toFloat(), palette.primary, dp(1))
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.add(iconTile(ToIcon.GLOBE))
        row.add(vertical().apply {
            setPaddingRelative(dp(12), 0, dp(8), 0)
            add(label(profile.name, palette.text, 19f, Typeface.BOLD))
            add(label(profile.protocolLabel.uppercase(Locale.ROOT), palette.textSecondary, 11f, Typeface.BOLD))
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.add(statusBadge(
            if (profile.id == selectedProfileId) tr("SELECTED", "انتخاب‌شده") else tr("READY", "آماده"),
            palette.primary,
        ))
        hero.add(row)
        profile.endpointLabel?.let {
            hero.add(technicalLabel(it).apply { setPadding(0, dp(16), 0, 0) })
        }
        val actions = LinearLayout(this).apply {
            setPadding(0, dp(18), 0, 0)
        }
        actions.add(primaryButton(
            if (isProfileConnected(profile.id)) tr("Disconnect", "قطع اتصال") else tr("Connect", "اتصال"),
        ) {
            selectProfile(profile)
            connectProfile(profile.id)
        }, 0, dp(48), 1f)
        actions.add(secondaryButton(tr("Rename", "تغییر نام")) { showRenameProfile(profile) },
            0, dp(48), 1f).marginRelative(start = 10)
        actions.add(iconButton(ToIcon.STAR, tr("Favorite", "علاقه‌مندی")) {
            updateProfile(profile.copy(isFavorite = !profile.isFavorite))
        }, dp(48), dp(48)).marginRelative(start = 10)
        hero.add(actions)
        parent.add(hero).margin(top = 8)
        detailGroup(parent, tr("Identity", "هویت"), buildList {
            add(tr("Engine", "موتور") to profile.engine.name)
            add(tr("Transport", "انتقال") to (profile.transportLabel ?: "—"))
            add(tr("Security", "امنیت") to (profile.securityLabel ?: "—"))
            add(tr("Latency", "تأخیر") to latencyLabel(profile))
            if (profile.latencyMillis != null &&
                profile.latencyStatus in setOf(LatencyTestStatus.TIMEOUT, LatencyTestStatus.FAILED)
            ) {
                add(tr("Last successful latency", "آخرین تأخیر موفق") to "${profile.latencyMillis} ms")
            }
            profile.latencyError?.let {
                add(tr("Test detail", "جزئیات آزمایش") to it)
            }
            add(tr("Source", "منبع") to when (val source = profile.source) {
                ProfileSource.Manual -> tr("Manual import", "درون‌ریزی دستی")
                is ProfileSource.Subscription -> subscriptions.firstOrNull {
                    it.id.value == source.subscriptionId
                }?.name ?: tr("Subscription", "اشتراک")
            })
            add(tr("Fingerprint", "اثر انگشت") to (profile.fingerprint?.take(16) ?: "—"))
        }, buildMap {
            put(3, "detail:latency")
            if (profile.latencyMillis != null && profile.latencyStatus in setOf(LatencyTestStatus.TIMEOUT, LatencyTestStatus.FAILED)) put(4, "detail:successful")
        })
        detailGroup(parent, tr("Network policy", "سیاست شبکه"), listOf(
            "DNS" to profile.dns.servers.joinToString(", "),
            tr("Routing rules", "قوانین مسیریابی") to profile.routing.rules.size.toString(),
            tr("Applications", "برنامه‌ها") to profile.perApp.mode.name,
            "MTU" to profile.mtu.toString(),
            "IPv6" to if (profile.ipv6Enabled) tr("Enabled", "فعال") else tr("Disabled", "غیرفعال"),
        ))
        if (connectionState is ConnectionState.Connected && isProfileConnected(profile.id)) {
            detailGroup(parent, tr("Exit information", "اطلاعات خروج"), listOf(
                tr("Location", "موقعیت") to (exitInfo?.location ?: tr("Unavailable", "در دسترس نیست")),
                tr("Exit IP", "آی‌پی خروجی") to (exitInfo?.ip ?: tr("Unavailable", "در دسترس نیست")),
                "ISP" to (exitInfo?.isp ?: tr("Unavailable", "در دسترس نیست")),
            ))
        }
        (profile.source as? ProfileSource.Subscription)?.let { source ->
            subscriptions.firstOrNull { it.id.value == source.subscriptionId }?.takeUnless { it.isManualGroup }?.let { subscription ->
                sectionTitle(parent, tr("Subscription", "اشتراک"))
                parent.add(subscriptionUsagePanel(subscription))
                val subscriptionActions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                subscriptionActions.add(secondaryButton(ls(R.string.subscription_update)) {
                    refreshSubscription(subscription)
                }, 0, dp(48), 1f)
                subscriptionActions.add(iconButton(ToIcon.MORE, tr("Subscription actions", "عملیات اشتراک")) {
                    showSubscriptionActions(subscription)
                }, dp(48), dp(48)).marginRelative(start = 8)
                parent.add(subscriptionActions).margin(top = 10)
            }
        }
        if (profile.canEditJson) {
            parent.add(secondaryButton(tr("View / edit configuration JSON", "مشاهده / ویرایش JSON پیکربندی")) {
                showXrayJsonEditor(profile)
            }).margin(top = 10)
        }
        if (profile.canEditTyped) {
            parent.add(secondaryButton(tr("Edit configuration", "ویرایش پیکربندی")) {
                openTypedProfileEditor(profile)
            }).margin(top = 10)
        }
        sectionTitle(parent, tr("Copy & share", "کپی و اشتراک‌گذاری"))
        val sharing = LinearLayout(this).apply { weightSum = 3f }
        sharing.add(secondaryButton(tr("Copy", "کپی")) { showCopyChoices(profile) }, 0, dp(48), 1f)
        sharing.add(secondaryButton(tr("Share", "اشتراک")) { showShareChoices(profile) }, 0, dp(48), 1f).marginRelative(start = 8)
        sharing.add(secondaryButton("QR") { showQrChoices(profile) }, 0, dp(48), 1f).marginRelative(start = 8)
        parent.add(sharing)
        parent.add(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            background = roundedBackground(palette.glassStrong, dp(14).toFloat(), palette.error, dp(1))
            add(ToIconView(this@MainActivity, ToIcon.TRASH, palette.error), dp(20), dp(20))
            add(label(tr("Delete configuration", "حذف پیکربندی"), palette.error, 13f, Typeface.BOLD).apply {
                setPaddingRelative(dp(8), 0, dp(8), 0)
            })
            isClickable = true; isFocusable = true; installPressFeedback()
            setOnClickListener { microHaptic(this); confirmDeleteProfile(profile) }
        }).margin(top = 18)
    }

    private fun buildDiagnostics(parent: LinearLayout) {
        parent.add(pageHeader(
            tr("Network visibility", "دید شبکه"),
            tr("Diagnostics", "عیب‌یابی"),
            tr("Truthful live checks from the running core", "بررسی‌های واقعی از هسته در حال اجرا"),
            ToIcon.ACTIVITY,
        ) { runLatencyDiagnostic() })
        parent.add(vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(19).toFloat(), dp(1))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            tag = "diagnostics:quick-access"
            add(settingActionRow(ToIcon.BOLT, tr("Speed Test", "آزمایش سرعت"),
                tr("Throughput & ping", "سرعت و تأخیر")) {
                openConnectionTool(ConnectionToolEntry.SPEED)
            })
            add(divider())
            add(settingActionRow(ToIcon.ROUTE, tr("Connection Journey", "مسیر اتصال"),
                tr("Live tunnel hops", "مسیر زنده تونل")) {
                openConnectionTool(ConnectionToolEntry.JOURNEY)
            })
        }).margin(top = 10)
        val connected = connectionState is ConnectionState.Connected
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        summary.add(summaryCard(
            if (connectionState is ConnectionState.Failed) tr("Error", "خطا")
            else if (connected) tr("Healthy", "سالم") else tr("Idle", "آماده"),
            tr("Current status", "وضعیت فعلی"),
            if (connectionState is ConnectionState.Failed) palette.error else palette.primary,
            active = connected,
        ), 0, dp(76), 1f)
        summary.add(summaryCard(
            traffic?.takeIf { connected }
                ?.let { formatBytes(it.engineTotal.downloadedBytes + it.engineTotal.uploadedBytes) } ?: "—",
            tr("Session traffic", "ترافیک نشست"),
            palette.text,
            metricKey = "session",
        ), 0, dp(76), 1f).marginRelative(start = 8)
        parent.add(summary).margin(top = 10)
        addHelloKittyBackgroundDecoration(parent, Gravity.START, 5f)
        val diagnosticProfile = connectionProfile()
        val sessionContext = connectionState != ConnectionState.Idle
        val diagnosticSubscription = (diagnosticProfile?.source as? ProfileSource.Subscription)
            ?.subscriptionId?.let { raw -> subscriptions.firstOrNull { it.id.value == raw } }
        val contextRows = buildList {
            add(tr("Subscription", "اشتراک") to (
                if (diagnosticProfile?.source is ProfileSource.Subscription) {
                    (if (sessionContext) runningSubscriptionName else diagnosticSubscription?.name)
                        ?: tr("Unavailable", "در دسترس نیست")
                } else if (sessionContext && diagnosticProfile == null) tr("Unavailable", "در دسترس نیست")
                else tr("Local configurations", "پیکربندی‌های محلی")))
            add(tr("Configuration", "پیکربندی") to (diagnosticProfile?.name ?: "—"))
            add(tr("Endpoint", "نقطه پایانی") to (diagnosticProfile?.endpointLabel ?: "—"))
            add(tr("Latency", "تأخیر") to (diagnosticProfile?.let(::latencyLabel)
                ?: tr("Not measured", "اندازه‌گیری نشده")))
            diagnosticProfile?.lastTestedMillis?.let { testedMillis ->
                add(tr("Last tested", "آخرین آزمایش") to formatTimestamp(testedMillis))
            }
        }
        val contextMetricKeys = buildMap {
            put(3, "context:latency")
            if (contextRows.size > 4) put(4, "context:tested")
        }
        detailGroup(parent, if (sessionContext) tr("Running context", "زمینه در حال اجرا")
            else tr("Selected context", "زمینه انتخاب‌شده"), contextRows, contextMetricKeys)
        traffic?.takeIf { connected }?.let { snapshot ->
            val counters = if (!TrafficPresentation.hasIndependentTunMeasurement(snapshot)) {
                listOf(
                    tr("Session download", "دریافت نشست") to formatBytes(snapshot.engineTotal.downloadedBytes),
                    tr("Session upload", "ارسال نشست") to formatBytes(snapshot.engineTotal.uploadedBytes),
                    tr("Counter source", "منبع شمارنده") to trafficCounterSourceLabel(snapshot.sessionCounterSource),
                )
            } else {
                listOf(
                    tr("Engine download", "دریافت موتور") to formatBytes(snapshot.engineTotal.downloadedBytes),
                    tr("Engine upload", "ارسال موتور") to formatBytes(snapshot.engineTotal.uploadedBytes),
                    tr("TUN download", "دریافت TUN") to formatBytes(snapshot.tun.downloadedBytes),
                    tr("TUN upload", "ارسال TUN") to formatBytes(snapshot.tun.uploadedBytes),
                )
            }
            detailGroup(parent, tr("Traffic counters", "شمارنده‌های ترافیک"), counters, counters.indices.associateWith { "counter:$it" })
            if (snapshot.engineOutbounds.isNotEmpty()) {
                detailGroup(parent, tr("Outbound counters", "شمارنده‌های خروجی"), snapshot.engineOutbounds
                    .sortedBy { it.tag }
                    .map {
                        it.tag to tr(
                            "↓ ${formatBytes(it.traffic.downloadedBytes)} · ↑ ${formatBytes(it.traffic.uploadedBytes)}",
                            "↓ ${formatBytes(it.traffic.downloadedBytes)} · ↑ ${formatBytes(it.traffic.uploadedBytes)}",
                        )
                    }, snapshot.engineOutbounds.sortedBy { it.tag }.mapIndexed { index, item -> index to "outbound:${item.tag}" }.toMap())
            }
        }
        diagnosticMetricShape = diagnosticShape(traffic?.takeIf { connected })
        if (connectionState is ConnectionState.Failed) {
            val failure = connectionState as ConnectionState.Failed
            sectionTitle(parent, tr("Last failure", "آخرین خطا"))
            parent.add(messageCard(failure.reason.name, failure.message, palette.error))
        }
        val steps = listOf(
            tr("Profile & secrets", "پروفایل و داده محرمانه") to stageAtLeast(1),
            tr("Xray engine", "موتور Xray") to stageAtLeast(2),
            tr("Android VPN tunnel", "تونل VPN اندروید") to stageAtLeast(3),
            tr("TUN bridge", "پل TUN") to stageAtLeast(4),
        )
        val readySteps = steps.count { it.second }
        val pipelineExpandedByDefault = connectionState != ConnectionState.Idle && connectionState !is ConnectionState.Connected
        val pipelineOpen = diagPipelineExpanded || pipelineExpandedByDefault
        val pipelineBody = vertical().apply {
            visibility = if (pipelineOpen) View.VISIBLE else View.GONE
            steps.forEachIndexed { index, (name, ready) ->
                val step = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
                step.add(com.toclient.android.ui.PipelineMarker(this@MainActivity, palette, ready, index > 0, index < steps.lastIndex), dp(28), dp(54))
                step.add(diagnosticRow(name, if (ready) tr("READY", "آماده") else tr("WAITING", "در انتظار"), ready), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                add(step).margin(top = 2)
            }
        }
        parent.add(vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
            add(settingActionRow(
                ToIcon.ROUTE,
                tr("Connection pipeline", "مسیر اتصال"),
                "$readySteps/${steps.size} ${tr("ready", "آماده")}",
            ) {
                microHaptic(pipelineBody)
                diagPipelineExpanded = pipelineBody.visibility != View.VISIBLE
                pipelineBody.visibility = if (diagPipelineExpanded) View.VISIBLE else View.GONE
                if (diagPipelineExpanded) pipelineBody.animateSoftEntrance(offsetDp = -4f, durationMs = 150L)
            })
            add(pipelineBody.apply { setPadding(dp(8), 0, dp(8), dp(8)) })
        }).margin(top = 10)

        val report = AndroidCompatibility.inspect(this)
        val hasCompatIssues = report.issues.isNotEmpty()
        val compatOpen = diagCompatExpanded || hasCompatIssues
        val issueText = if (!hasCompatIssues) {
            tr("API and ABI checks passed", "بررسی‌های API و ABI موفق بود")
        } else report.issues.joinToString(" · ") { localizedIssue(it) }
        val compatCritical = report.issues.any {
            it == CompatibilityIssue.ANDROID_VERSION_UNSUPPORTED ||
                it == CompatibilityIssue.NATIVE_ABI_UNSUPPORTED
        }
        val compatBody = vertical().apply {
            visibility = if (compatOpen) View.VISIBLE else View.GONE
            setPadding(dp(14), 0, dp(14), dp(12))
            add(label(
                "${report.supportedAbis.joinToString()} · $issueText",
                if (compatCritical) palette.error else palette.textSecondary,
                12f,
            ))
        }
        parent.add(vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
            add(settingActionRow(
                ToIcon.INFO,
                tr("Compatibility", "سازگاری"),
                "Android ${report.sdk} · ${if (hasCompatIssues) tr("Check", "بررسی") else tr("OK", "سالم")}",
            ) {
                microHaptic(compatBody)
                diagCompatExpanded = compatBody.visibility != View.VISIBLE
                compatBody.visibility = if (diagCompatExpanded) View.VISIBLE else View.GONE
                if (diagCompatExpanded) compatBody.animateSoftEntrance(offsetDp = -4f, durationMs = 150L)
            })
            add(compatBody)
        }).margin(top = 8)

        parent.add(primaryButton(tr("Measure Core/HTTPS delay", "اندازه‌گیری تأخیر هسته/HTTPS")) {
            runLatencyDiagnostic()
        }).margin(top = 14)
        parent.add(secondaryButton(tr("Share diagnostic snapshot", "اشتراک‌گذاری گزارش عیب‌یابی")) {
            shareDiagnosticSnapshot()
        }).margin(top = 8)
    }

    private fun buildSettings(parent: LinearLayout) {
        parent.add(pageHeader(
            tr("Control center", "مرکز کنترل"),
            tr("Settings", "تنظیمات"),
            tr("Connection, privacy and appearance", "اتصال، حریم خصوصی و ظاهر"),
            ToIcon.THEME,
        ) { toggleTheme() })
        val mainSettings = listOf(
            SettingItem(ToIcon.DNS, "DNS", selectedProfile()?.dns?.servers?.joinToString() ?: "—", Screen.DNS),
            SettingItem(ToIcon.ROUTE, tr("Routing", "مسیریابی"), "${selectedProfile()?.routing?.rules?.size ?: 0} ${tr("rules", "قانون")}", Screen.ROUTING),
            SettingItem(ToIcon.TUNNEL, tr("Tunnel & applications", "تونل و برنامه‌ها"), "MTU ${selectedProfile()?.mtu ?: 1500}", Screen.NETWORK),
            SettingItem(ToIcon.SUBSCRIPTION, tr("Subscriptions", "اشتراک‌ها"), "${subscriptions.size}", Screen.SUBSCRIPTIONS),
            SettingItem(ToIcon.BACKUP, tr("Encrypted backup", "پشتیبان رمزگذاری‌شده"), "TOCLIENT-BACKUP", Screen.BACKUP),
            SettingItem(ToIcon.ACTIVITY, tr("Diagnostics", "عیب‌یابی"), connectionLabel(connectionState), Screen.DIAGNOSTICS),
        )
        sectionTitle(parent, ls(R.string.settings_group).uppercase())
        val unified = vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(19).toFloat(), dp(1))
            mainSettings.forEachIndexed { index, item ->
                if (index > 0) add(divider())
                add(settingActionRow(item.icon, item.title, item.value) { navigate(item.screen) })
            }
            add(divider())
            add(settingActionRow(
                ToIcon.BOLT,
                tr("Engines and tools", "موتورها و ابزارها"),
                tr("Cores, logs, tests", "هسته‌ها، گزارش، آزمایش"),
            ) {
                startActivity(Intent().setClassName(packageName, "com.toclient.android.tools.EngineToolsActivity"))
            })
            add(divider())
            add(settingToggleRow(
                ToIcon.ACTIVITY,
                ls(R.string.show_notification_traffic),
                ls(R.string.show_notification_traffic_summary),
                showNotificationTraffic,
            ) { enabled ->
                showNotificationTraffic = enabled
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_SHOW_NOTIFICATION_TRAFFIC, enabled)
                    .apply()
                coreBridge?.onNotificationTrafficTotals(enabled)
            })
            add(divider())
            add(settingActionRow(
                ToIcon.INFO,
                tr("About TO Client", "درباره TO Client"),
                "v${appVersionName()}",
                emphasize = true,
            ) { navigate(Screen.ABOUT) })
        }
        parent.add(unified)
        addHelloKittyBackgroundDecoration(parent, Gravity.CENTER_HORIZONTAL, -4f)
        sectionTitle(parent, tr("Appearance", "ظاهر"))
        val appearance = vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(1))
            add(settingActionRow(
                ToIcon.THEME,
                tr("Theme", "پوسته"),
                if (lightTheme) tr("Light", "روشن") else tr("Dark", "تیره"),
            ) { toggleTheme() })
            add(divider())
            add(themeColorSelector())
            add(divider())
            add(settingActionRow(
                ToIcon.EDIT,
                tr("Font", "فونت"),
                when (ToTypography.fontMode(this@MainActivity)) {
                    AppFontMode.CUSTOM -> tr("App custom", "اختصاصی برنامه")
                    AppFontMode.CLASSIC_SLAB -> tr("Classic Slab", "کلاسیک")
                    AppFontMode.SYSTEM -> tr("System default", "پیش‌فرض سیستم")
                },
            ) { showFontSelector() })
            add(divider())
            add(settingActionRow(
                ToIcon.GLOBE,
                tr("Language", "زبان"),
                if (persian) "فارسی" else "English",
            ) { toggleLanguage() })
        }
        parent.add(appearance)
    }

    private fun buildDns(parent: LinearLayout) {
        val profile = selectedProfile()
        parent.add(backHeader("DNS", tr("Resolver policy inside the tunnel", "سیاست حل نام داخل تونل")))
        if (profile == null) {
            noProfileCard(parent)
            return
        }
        if (!profile.dnsPolicyEditable) {
            parent.add(messageCard(
                tr("DNS is controlled by this engine", "DNS توسط این موتور کنترل می‌شود"),
                tr(
                    "This profile keeps DNS in its own engine configuration. Change that configuration and reconnect.",
                    "این پروفایل DNS را در پیکربندی موتور خود نگه می‌دارد. همان پیکربندی را تغییر دهید و دوباره متصل شوید.",
                ),
                palette.textSecondary,
            ))
            return
        }
        parent.add(messageCard(
            tr("Leak-safe numeric resolvers", "حل‌کننده‌های عددی امن"),
            tr(
                "Hostnames are rejected so Android never resolves the DNS server outside the tunnel.",
                "نام میزبان رد می‌شود تا اندروید DNS را خارج از تونل حل نکند.",
            ),
            palette.primary,
        ))
        val servers = styledInput(profile.dns.servers.joinToString("\n"), "1.1.1.1\n1.0.0.1").apply {
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        formField(parent, tr("DNS servers · one per line", "سرورهای DNS · هر خط یک مورد"), servers)
        val dnsActions = LinearLayout(this).apply { weightSum = 2f }
        dnsActions.add(secondaryButton(tr("Reset defaults", "بازنشانی پیش‌فرض‌ها")) {
            servers.setText(DnsPolicy().servers.joinToString("\n"))
            servers.error = null
        }, 0, dp(48), 1f)
        dnsActions.add(secondaryButton(tr("Clear", "پاک کردن")) {
            servers.setText("")
            servers.error = null
        }, 0, dp(48), 1f).marginRelative(start = 8)
        parent.add(dnsActions).margin(top = 10)
        parent.add(primaryButton(tr("Save DNS policy", "ذخیره سیاست DNS")) {
            runCatching {
                val values = servers.text.toString().lineSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .map(::normalizeNumericDns)
                    .distinct()
                    .toList()
                require(values.isNotEmpty()) {
                    tr("Add at least one numeric DNS server or reset defaults.",
                        "حداقل یک سرور DNS عددی اضافه کنید یا پیش‌فرض‌ها را بازنشانی کنید.")
                }
                values
            }.onSuccess { values ->
                servers.error = null
                updateProfile(profile.copy(dns = DnsPolicy(values))) {
                    handleBack()
                    showGlassFeedback(tr("DNS policy saved", "سیاست DNS ذخیره شد"), ToIcon.DNS)
                }
            }.onFailure {
                servers.error = it.message ?: tr("Invalid DNS server", "سرور DNS نامعتبر است")
            }
        }).margin(top = 18)
    }

    private fun buildRouting(parent: LinearLayout) {
        val profile = selectedProfile()
        parent.add(pageHeader(
            tr("Traffic policy", "سیاست ترافیک"),
            tr("Routing", "مسیریابی"),
            tr("Rules apply on the next connection", "قوانین در اتصال بعدی اعمال می‌شوند"),
            ToIcon.PLUS,
        ) { if (profile != null) showAddRule(profile) })
        if (profile == null) {
            noProfileCard(parent)
            return
        }
        val base = vertical()
        base.add(messageCard(
            tr("Global routing rules", "قوانین مسیریابی سراسری"),
            tr(
                "These rules apply to supported generated configurations. Engine-owned JSON keeps its own routing.",
                "این قوانین روی پیکربندی‌های تولیدشدهٔ پشتیبانی‌شده اعمال می‌شوند. JSON متعلق به موتور مسیریابی خودش را حفظ می‌کند.",
            ),
            palette.textSecondary,
        )).margin(top = 8)
        base.add(messageCard(
            tr("Full tunnel", "تونل کامل"),
            if (profile.routing.bypassLan) {
                tr("Private LAN ranges stay reachable.", "محدوده‌های شبکه محلی در دسترس می‌مانند.")
            } else tr("All routable traffic enters the tunnel.", "تمام ترافیک قابل مسیریابی وارد تونل می‌شود."),
            palette.primary,
        )).margin(top = 8)
        val lanToggle = CheckBox(this).apply {
            text = tr("Keep private LAN reachable", "شبکه محلی در دسترس بماند")
            setTextColor(palette.text)
            typeface = ToTypography.typeface(this@MainActivity, Typeface.NORMAL)
            isChecked = profile.routing.bypassLan
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
            setPadding(dp(6), dp(12), dp(6), dp(12))
        }
        base.add(lanToggle).margin(top = 12)
        val excluded = styledInput(
            profile.routing.excludedCidrs.joinToString("\n"),
            "198.51.100.0/24",
        ).apply {
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        formField(base, tr("Excluded TUN routes · one CIDR per line", "مسیرهای مستثنی TUN · هر خط یک CIDR"), excluded)
        base.add(secondaryButton(tr("Save base routing policy", "ذخیره سیاست پایه مسیریابی")) {
            val values = excluded.text.toString().lineSequence().map(String::trim)
                .filter(String::isNotEmpty).distinct().toList()
            updateProfile(profile.copy(routing = profile.routing.copy(
                bypassLan = lanToggle.isChecked,
                excludedCidrs = values,
            ))) {
                showGlassFeedback(
                    tr("Base routing policy saved", "سیاست پایه مسیریابی ذخیره شد"),
                    ToIcon.ROUTE,
                )
            }
        }).margin(top = 12)
        collapsibleSection(parent, tr("Base routing policy", "سیاست پایهٔ مسیریابی"),
            if (profile.routing.bypassLan) tr("Full tunnel · LAN reachable", "تونل کامل · شبکهٔ محلی در دسترس")
            else tr("Full tunnel", "تونل کامل"), base)
        val routingActions = LinearLayout(this).apply { weightSum = 2f }
        routingActions.add(secondaryButton(tr("Add rule", "افزودن قانون")) {
            showAddRule(profile)
        }, 0, dp(46), 1f)
        routingActions.add(secondaryButton(tr("Presets", "الگوها")) {
            showRoutingPresets(profile)
        }, 0, dp(46), 1f).marginRelative(start = 8)
        parent.add(routingActions).margin(top = 14)
        sectionTitle(parent, tr("Rules", "قوانین"), "${profile.routing.rules.size}")
        if (profile.routing.rules.isEmpty()) {
            emptyCard(
                parent,
                tr("No custom rules", "قانون سفارشی وجود ندارد"),
                tr("The active profile handles all traffic.", "پروفایل فعال تمام ترافیک را مدیریت می‌کند."),
                tr("Add rule", "افزودن قانون"),
            ) { showAddRule(profile) }
        } else {
            profile.routing.rules.forEachIndexed { index, rule ->
                parent.add(ruleCard(
                    rule = rule,
                    edit = { showRuleEditor(profile, rule, index) },
                    remove = if (rule.locked) null else {
                        {
                            val updated = profile.routing.rules.toMutableList().apply { removeAt(index) }
                            updateProfile(profile.copy(routing = profile.routing.copy(rules = updated))) {
                                showGlassFeedback(tr("Rule removed", "قانون حذف شد"), ToIcon.ROUTE)
                            }
                        }
                    },
                )).margin(top = 9)
            }
        }
    }

    private fun buildNetwork(parent: LinearLayout) {
        val profile = selectedProfile()
        parent.add(backHeader(
            tr("Tunnel & applications", "تونل و برنامه‌ها"),
            tr("Packet path, IPv6 and reconnect behavior", "مسیر بسته، IPv6 و رفتار اتصال مجدد"),
        ))
        if (profile == null) {
            noProfileCard(parent)
            return
        }
        val mtu = styledInput(profile.mtu.toString(), "1500").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        formField(parent, "MTU", mtu)
        val ipv6 = checkRow(tr("Enable IPv6 inside the tunnel", "فعال‌سازی IPv6 در تونل"), profile.ipv6Enabled)
        val reconnect = checkRow(
            tr("Retry after recoverable connection errors", "تلاش دوباره پس از خطاهای قابل‌بازیابی اتصال"),
            profile.reconnect.enabled,
        )
        parent.add(ipv6).margin(top = 10)
        parent.add(reconnect).margin(top = 8)
        sectionTitle(parent, tr("Per-app routing", "مسیریابی برنامه‌ها"))
        var selectedMode = profile.perApp.mode
        val selectedPackages = profile.perApp.packages.toMutableSet()
        lateinit var appSelectionButton: TextView
        val modeChoices = android.widget.RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(palette.glass, dp(14).toFloat(), palette.line, dp(1))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val labels = listOf(
                tr("All applications", "همهٔ برنامه‌ها"),
                tr("Only selected applications", "فقط برنامه‌های انتخاب‌شده"),
                tr("Bypass selected applications", "همه به‌جز برنامه‌های انتخاب‌شده"),
            )
            PerAppMode.entries.forEachIndexed { index, mode ->
                addView(android.widget.RadioButton(this@MainActivity).apply {
                    id = 700 + index; text = labels[index]; textSize = 13f; minHeight = dp(48)
                    typeface = ToTypography.typeface(this@MainActivity, Typeface.NORMAL)
                    setTextColor(palette.text); buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
                })
            }
            check(700 + selectedMode.ordinal)
        }
        appSelectionButton = secondaryButton(
            selectedAppsLabel(selectedPackages.size),
        ) {
            showAppSelection(selectedPackages) { count ->
                appSelectionButton.text = selectedAppsLabel(count)
            }
        }.apply {
            isEnabled = selectedMode != PerAppMode.ALL_APPS
            alpha = if (isEnabled) 1f else .55f
        }
        parent.add(label(tr("Mode", "حالت"), palette.textSecondary, 11f, Typeface.BOLD).apply {
            setPadding(dp(4), dp(17), dp(4), dp(8))
        })
        modeChoices.setOnCheckedChangeListener { _, id ->
            selectedMode = PerAppMode.entries[id - 700]
            microHaptic(modeChoices)
            appSelectionButton.isEnabled = selectedMode != PerAppMode.ALL_APPS
            appSelectionButton.alpha = if (appSelectionButton.isEnabled) 1f else .55f
        }
        parent.add(modeChoices)
        parent.add(label(tr("Applications", "برنامه‌ها"), palette.textSecondary, 11f, Typeface.BOLD).apply {
            setPaddingRelative(dp(4), dp(17), dp(4), dp(8))
        })
        parent.add(appSelectionButton)
        val maxAttempts = styledInput(profile.reconnect.maxAttempts.toString(), "5").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val initialDelay = styledInput(profile.reconnect.initialDelayMillis.toString(), "1000").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val maxDelay = styledInput(profile.reconnect.maxDelayMillis.toString(), "30000").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val reconnectDetails = vertical().apply {
            sectionTitle(this, tr("Reconnect limits", "محدودیت‌های اتصال مجدد"))
            formField(this, tr("Maximum attempts", "حداکثر تلاش"), maxAttempts)
            formField(this, tr("Initial delay · milliseconds", "تأخیر اولیه · میلی‌ثانیه"), initialDelay)
            formField(this, tr("Maximum delay · milliseconds", "حداکثر تأخیر · میلی‌ثانیه"), maxDelay)
            visibility = if (reconnect.isChecked) View.VISIBLE else View.GONE
        }
        parent.add(reconnectDetails)
        reconnect.setOnCheckedChangeListener { _, checked ->
            microHaptic(reconnect)
            reconnectDetails.visibility = if (checked) View.VISIBLE else View.GONE
            if (checked && com.toclient.android.ui.PresentationMotion.enabled(this)) {
                reconnectDetails.alpha = 0f; reconnectDetails.animate().alpha(1f).setDuration(140).start()
            }
        }
        parent.add(primaryButton(tr("Save tunnel policy", "ذخیره سیاست تونل")) {
            runCatching {
                val packageSet = if (selectedMode == PerAppMode.ALL_APPS) emptySet()
                else selectedPackages.toSet()
                require(selectedMode == PerAppMode.ALL_APPS || packageSet.isNotEmpty()) {
                    tr("Select at least one application", "حداقل یک برنامه را انتخاب کنید")
                }
                profile.copy(
                    mtu = mtu.text.toString().toIntOrNull() ?: -1,
                    ipv6Enabled = ipv6.isChecked,
                    reconnect = ReconnectPolicy(
                        enabled = reconnect.isChecked,
                        maxAttempts = maxAttempts.text.toString().toIntOrNull() ?: -1,
                        initialDelayMillis = initialDelay.text.toString().toLongOrNull() ?: -1,
                        maxDelayMillis = maxDelay.text.toString().toLongOrNull() ?: -1,
                    ),
                    perApp = PerAppPolicy(selectedMode, packageSet),
                )
            }.onSuccess { newProfile ->
                updateProfile(newProfile) {
                    handleBack()
                    showGlassFeedback(
                        tr("Tunnel policy saved", "سیاست تونل ذخیره شد"),
                        ToIcon.TUNNEL,
                    )
                }
            }.onFailure(::showError)
        }).margin(top = 18)
    }

    private fun buildSubscriptions(parent: LinearLayout) {
        parent.add(pageHeader(
            tr("Independent grouped sources", "منابع گروه‌بندی‌شده مستقل"),
            tr("Subscriptions", "اشتراک‌ها"),
            tr("Each source owns and refreshes only its configurations", "هر منبع فقط پیکربندی‌های خودش را نگه می‌دارد"),
            ToIcon.PLUS,
        ) { showSubscriptionDialog() })
        parent.add(secondaryButton(tr("Automatic refresh", "به‌روزرسانی خودکار")) { showSubscriptionSchedule() }).margin(bottom = 8)
        if (subscriptions.isEmpty()) {
            emptyCard(
                parent,
                tr("No subscriptions", "اشتراکی وجود ندارد"),
                tr("Add a trusted HTTPS source. Its configurations will remain in a separate group.",
                    "یک منبع HTTPS معتبر اضافه کنید. پیکربندی‌های آن در گروهی جدا می‌مانند."),
                tr("Add subscription", "افزودن اشتراک"),
            ) { showSubscriptionDialog() }
            return
        }
        subscriptions.forEach { subscription ->
            parent.add(subscriptionCard(subscription)).margin(top = 10)
        }
    }

    private fun subscriptionCard(subscription: Subscription): View {
        val expanded = subscription.id in expandedSubscriptionIds
        val owned = profilesFor(subscription.id)
        val selected = subscription.id == selectedSubscriptionId
        return vertical().apply {
            background = roundedBackground(
                if (selected) palette.selected else palette.glass,
                dp(16).toFloat(), if (selected) palette.primary else palette.line, dp(1),
            )
            setPadding(dp(14), dp(13), dp(14), dp(13))
            val header = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                add(ToIconView(this@MainActivity, ToIcon.SUBSCRIPTION,
                    if (selected) palette.primary else palette.textSecondary), dp(22), dp(22))
                add(vertical().apply {
                    setPaddingRelative(dp(11), 0, dp(8), 0)
                    add(label(subscription.name, palette.text, 15f, Typeface.BOLD).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
                    add(label(listOfNotNull(
                        subscription.sourceHost,
                        "${owned.size} ${tr("configs", "پیکربندی")}",
                        subscription.lastSuccessMillis?.let { relativeTime(it) },
                    ).joinToString(" · "), palette.textSecondary, 10f).apply {
                        setPadding(0, dp(4), 0, 0)
                    })
                }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                add(statusBadge(
                    when {
                        subscription.isManualGroup -> tr("GROUP", "گروه")
                        subscription.lastError != null -> tr("ERROR", "خطا")
                        !subscription.enabled -> tr("PAUSED", "متوقف")
                        selected -> tr("SELECTED", "انتخاب‌شده")
                        else -> tr("READY", "آماده")
                    },
                    if (subscription.lastError != null) palette.error
                    else if (subscription.enabled) palette.primary else palette.muted,
                ))
            }
            add(header)
            if (!subscription.isManualGroup) add(subscriptionUsagePanel(subscription)).margin(top = 10)
            subscription.lastError?.let { error ->
                add(label(error, palette.error, 12f).apply {
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(8), 0, dp(8)); minimumHeight = dp(44)
                    isClickable = true; isFocusable = true
                    setOnClickListener { microHaptic(this); styledDialogBuilder(tr("Update error", "خطای به‌روزرسانی")).setMessage(error).setPositiveButton(tr("Close", "بستن"), null).show() }
                })
            }
            val configsContainer = vertical().apply {
                visibility = if (expanded) View.VISIBLE else View.GONE
            }
            fun populateConfigs() {
                if (configsContainer.childCount > 0) return
                owned.forEach { profile ->
                    configsContainer.add(configurationRow(profile, select = {
                        selectProfile(profile)
                        navigateRoot(Screen.PROFILES)
                    }, overflow = { showConfigurationActions(profile) })).margin(top = 7)
                }
                if (owned.isEmpty()) {
                    configsContainer.add(label(tr("No configurations. Refresh to try again.", "پیکربندی وجود ندارد. دوباره به‌روز کنید."),
                        palette.muted, 11f).apply { setPadding(dp(4), dp(12), dp(4), 0) })
                }
            }
            if (expanded) populateConfigs()

            val chevron = ToIconView(this@MainActivity, ToIcon.CHEVRON_DOWN, palette.textSecondary).apply {
                rotation = if (expanded) 180f else 0f
            }
            val expandButton = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = roundedBackground(palette.glassStrong, dp(ToMetrics.BUTTON_RADIUS_DP).toFloat(), palette.line, dp(1))
                minimumHeight = dp(42)
                setPadding(dp(10), 0, dp(10), 0)
                isClickable = true
                isFocusable = true
                installPressFeedback()
                addView(label(tr("${owned.size} configs", "${owned.size} پیکربندی"), palette.text, 12f, Typeface.BOLD, Gravity.CENTER))
                addView(chevron, LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(6) })
                setOnClickListener {
                    microHaptic(this)
                    val nowExpanded = expandedSubscriptionIds.add(subscription.id)
                    if (!nowExpanded) expandedSubscriptionIds.remove(subscription.id)
                    if (nowExpanded) {
                        populateConfigs()
                        configsContainer.visibility = View.VISIBLE
                        configsContainer.animateSoftEntrance(offsetDp = -4f, durationMs = 150L)
                    } else {
                        configsContainer.visibility = View.GONE
                    }
                    if (PresentationMotion.enabled(this@MainActivity)) {
                        chevron.animate().rotation(if (nowExpanded) 180f else 0f).setDuration(150L).start()
                    } else {
                        chevron.rotation = if (nowExpanded) 180f else 0f
                    }
                }
            }
            val controls = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(11), 0, 0)
                add(expandButton, 0, dp(42), 1f)
                if (!subscription.isManualGroup) add(compactAction(tr("Update", "به‌روزرسانی")) { refreshSubscription(subscription) },
                    0, dp(42), 1f).marginRelative(start = 7)
                add(iconButton(ToIcon.MORE, tr("Subscription actions", "عملیات اشتراک")) {
                    showSubscriptionActions(subscription)
                }, dp(42), dp(42)).marginRelative(start = 7)
            }
            add(controls)
            add(configsContainer)
        }
    }

    private fun buildBackup(parent: LinearLayout) {
        parent.add(backHeader(
            tr("Encrypted backup", "پشتیبان رمزگذاری‌شده"),
            tr("Independent, password-protected TO Client format", "فرمت مستقل و رمزدار TO Client"),
        ))
        parent.add(messageCard(
            "TOCLIENT-BACKUP",
            tr(
                "Profiles, encrypted configuration content, subscriptions and routing policies are exported only after local AES-256-GCM encryption.",
                "پروفایل‌ها، پیکربندی‌ها، اشتراک‌ها و سیاست‌ها فقط پس از رمزگذاری محلی AES-256-GCM صادر می‌شوند.",
            ),
            palette.primary,
        ))
        parent.add(primaryButton(tr("Create encrypted backup", "ساخت پشتیبان رمزگذاری‌شده")) {
            promptBackupPassword(export = true)
        }).margin(top = 18)
        parent.add(secondaryButton(tr("Restore encrypted backup", "بازیابی پشتیبان رمزگذاری‌شده")) {
            pendingDocument = PendingDocument.RESTORE_BACKUP
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/octet-stream"
                },
                REQUEST_DOCUMENT,
            )
        }).margin(top = 10)
        parent.add(label(
            tr(
                "Restoring replaces matching profile IDs and subscriptions. Existing unrelated records remain.",
                "بازیابی رکوردهای هم‌نام را جایگزین می‌کند و رکوردهای نامرتبط باقی می‌مانند.",
            ),
            palette.muted,
            12f,
        ).apply { setPadding(dp(6), dp(18), dp(6), 0) })
    }

    private fun buildAbout(parent: LinearLayout) {
        parent.add(backHeader(tr("About", "درباره"), tr("The client behind the tunnel", "کلاینت پشت تونل")))
        val mark = FrameLayout(this).apply {
            background = roundedBackground(palette.selected, dp(32).toFloat(), palette.primary, dp(1))
            addView(ToIconView(this@MainActivity, ToIcon.BRAND, palette.text, palette.primary),
                FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        }
        parent.add(mark, dp(112), dp(112)).margin(top = 30)
        (mark.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        parent.add(label("TO Client", palette.text, 28f, Typeface.BOLD, Gravity.CENTER).apply {
            setPadding(0, dp(18), 0, 0)
        })
        parent.add(label(tr("Network Engine & Client", "موتور شبکه و کلاینت"), palette.textSecondary, 14f, gravityValue = Gravity.CENTER).apply {
            setPadding(0, dp(7), 0, dp(22))
        })
        val xrayLabel = runCatching {
            val raw = Class.forName("libv2ray.Libv2ray")
                .getMethod("checkVersionX")
                .invoke(null)
                ?.toString()
                ?.trim()
                .orEmpty()
            val cleaned = raw.removePrefix("Xray").trim()
            if (cleaned.isNotEmpty()) "Xray $cleaned" else "Xray"
        }.getOrElse { "Xray" }
        val singBoxVersion = runCatching {
            Class.forName("libbox.Libbox")
                .getMethod("version")
                .invoke(null)
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
        detailGroup(parent, tr("Build", "ساخت"), buildList {
            add(tr("Version", "نسخه") to appVersionName())
            add(tr("Core", "هسته") to xrayLabel)
            if (singBoxVersion != null) {
                add("sing-box" to singBoxVersion)
            }
            add(tr("TUN bridge", "پل TUN") to "HevTun 2.20.0 · ZepTun 1.1.3")
            add(tr("Gaming engine", "موتور گیمینگ") to "AmneziaWG v3")
            add(tr("Minimum Android", "حداقل اندروید") to "API 24")
        })
        buildDeveloperSupportCard(parent)
        parent.add(label(
            tr("With special thanks to Seeyen", "با تشکر ویژه از Seeyen"),
            palette.warning,
            13f,
            Typeface.BOLD,
            Gravity.CENTER,
        ).apply {
            setPadding(dp(12), dp(16), dp(12), dp(2))
        })
        buildUpdatesAndRepoSection(parent)
        parent.add(messageCard(
            tr("Independent implementation", "پیاده‌سازی مستقل"),
            tr(
                "TO Client uses its own architecture, profile format, visual identity and encrypted storage.",
                "TO Client از معماری، فرمت پروفایل، هویت بصری و ذخیره‌سازی رمزگذاری‌شده مستقل استفاده می‌کند.",
            ),
            palette.primary,
        )).margin(top = 18)
        parent.add(messageCard(
            tr("ZedSecure attribution", "اعتبار ZedSecure"),
            tr(
                "VPN and core integration work is based in part on the ZedSecure project. TO Client's interface and original client work remain independently developed.",
                "بخشی از یکپارچه‌سازی VPN و هسته بر پایه پروژه ZedSecure است. رابط کاربری و بخش‌های اصیل TO Client به‌صورت مستقل توسعه یافته‌اند.",
            ),
            palette.secondary,
        )).margin(top = 10)
        buildLicenseAndPrivacyCard(parent)
    }

    private fun openDeveloperProfile() {
        runCatching {
            startActivity(developerIntent())
        }.onFailure {
            toast(tr("No browser or app found to open link", "برنامه‌ای برای باز کردن لینک پیدا نشد"))
        }
    }

    private fun headerBrand(subscription: Subscription?, hasAnySource: Boolean): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.add(iconTile(ToIcon.BRAND, compact = true))
        row.add(label("TO Client", palette.text, 17f, Typeface.BOLD).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPaddingRelative(dp(10), 0, dp(8), 0)
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (accentTheme == ToAccentTheme.HELLO_KITTY) {
            row.add(ImageView(this).apply {
                setImageResource(R.drawable.hello_kitty_theme)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = roundedBackground(palette.selected, dp(15).toFloat(), palette.lineStrong, dp(1))
                setPadding(dp(3), dp(5), dp(3), dp(5))
                alpha = 0.92f
                contentDescription = "Hello Kitty"
            }, dp(44), dp(44)).marginRelative(end = 6)
        }
        val subTitle = subscription?.name ?: if (profiles.any { it.source is ProfileSource.Manual }) {
            tr("Local", "محلی")
        } else {
            tr("Add sub", "افزودن اشتراک")
        }
        val subPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "home:subscription_pill"
            minimumHeight = dp(48)
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(16).toFloat(), dp(1))
            setPaddingRelative(dp(12), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            installPressFeedback(.97f)
            contentDescription = "${tr("Subscription", "اشتراک")}: $subTitle"
            add(ToIconView(this@MainActivity, ToIcon.SUBSCRIPTION, palette.primary), dp(15), dp(15))
            add(label(subTitle, palette.text, 12.5f, Typeface.BOLD).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(128)
                setPaddingRelative(dp(6), 0, dp(4), 0)
            })
            add(ToIconView(this@MainActivity, ToIcon.CHEVRON_DOWN, palette.muted), dp(13), dp(13))
            setOnClickListener {
                microHaptic(this)
                if (hasAnySource) showHomeSubscriptionQuickPicker(fromProfiles = false)
                else showImportChoices()
            }
        }
        row.add(subPill)
        return row
    }

    private fun pageHeader(
        @Suppress("UNUSED_PARAMETER") eyebrow: String,
        title: String,
        @Suppress("UNUSED_PARAMETER") subtitle: String,
        actionIcon: ToIcon,
        action: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        row.add(label(title, palette.text, 24f, Typeface.BOLD).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPaddingRelative(0, 0, dp(10), 0)
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.add(iconButton(actionIcon, title, action))
        return row
    }

    private fun addHelloKittyBackgroundDecoration(
        parent: LinearLayout,
        horizontalGravity: Int,
        rotationDegrees: Float,
    ) {
        if (accentTheme != ToAccentTheme.HELLO_KITTY) return
        parent.add(FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.hello_kitty_theme)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                alpha = if (lightTheme) 0.22f else 0.28f
                rotation = rotationDegrees
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(88), dp(76), horizontalGravity or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
        }, ViewGroup.LayoutParams.MATCH_PARENT, dp(78))
    }

    private fun backHeader(title: String, subtitle: String): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.add(iconButton(ToIcon.BACK, tr("Back", "بازگشت")) { handleBack() })
        row.add(vertical().apply {
            setPaddingRelative(dp(13), 0, 0, 0)
            add(label(title, palette.text, 22f, Typeface.BOLD))
            if (subtitle.isNotEmpty()) add(label(subtitle, palette.textSecondary, 12f).apply {
                setPadding(0, dp(5), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        return row
    }

    private fun rootTabIndex(target: Screen): Int? = when (target) {
        Screen.HOME -> 0
        Screen.PROFILES, Screen.PROFILE_DETAIL -> 1
        Screen.DIAGNOSTICS -> 2
        Screen.SETTINGS, Screen.DNS, Screen.ROUTING, Screen.NETWORK,
        Screen.SUBSCRIPTIONS, Screen.BACKUP, Screen.ABOUT -> 3
    }

    private fun buildBottomNav(animateSelection: Boolean = false): View {
        val barRadius = if (gamingMode) 10f else 22f
        val pillRadius = if (gamingMode) 7f else 17f
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = if (gamingMode) {
                roundedBackground(
                    if (palette.isLight) palette.elevated else Color.argb(252, 6, 7, 10),
                    dp(barRadius).toFloat(),
                    palette.primary.scaleAlpha(if (palette.isLight) 0.42f else 0.46f),
                    dp(1.1f),
                )
            } else {
                surfaceBackground(palette, ToSurfaceLevel.FLOATING, dp(barRadius).toFloat(), dp(1))
            }
            elevation = dp(9).toFloat()
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        listOf(
            Triple(
                Screen.HOME,
                if (gamingMode) ToIcon.GAMEPAD else ToIcon.HOME,
                if (gamingMode) tr("Gaming", "گیمینگ") else tr("Home", "خانه"),
            ),
            Triple(
                Screen.PROFILES,
                if (gamingMode) ToIcon.TUNE else ToIcon.PROFILES,
                if (gamingMode) tr("WireGuard", "وایرگارد") else tr("Profiles", "پروفایل‌ها"),
            ),
            Triple(Screen.DIAGNOSTICS, ToIcon.ACTIVITY, tr("Diagnostics", "عیب‌یابی")),
            Triple(Screen.SETTINGS, ToIcon.SETTINGS, tr("Settings", "تنظیمات")),
        ).forEach { (destination, icon, title) ->
            val selected = screen == destination ||
                (destination == Screen.PROFILES && screen == Screen.PROFILE_DETAIL) ||
                (destination == Screen.SETTINGS && screen in setOf(
                    Screen.DNS, Screen.ROUTING, Screen.NETWORK, Screen.SUBSCRIPTIONS,
                    Screen.BACKUP, Screen.ABOUT,
                ))
            val item = vertical().apply {
                gravity = Gravity.CENTER
                background = if (selected) {
                    roundedBackground(
                        palette.selected,
                        dp(pillRadius).toFloat(),
                        palette.primary.scaleAlpha(if (gamingMode) 0.72f else 0.32f),
                        dp(if (gamingMode) 1.2f else 1f),
                    )
                } else null
                isClickable = true
                isFocusable = true
                installPressFeedback(.97f)
                contentDescription = title
                add(ToIconView(this@MainActivity, icon, if (selected) palette.primary else palette.muted),
                    dp(22), dp(22))
                add(label(title, if (selected) palette.primary else palette.muted, 12f,
                    if (selected) Typeface.BOLD else Typeface.NORMAL, Gravity.CENTER)
                    .apply { setPadding(0, dp(4), 0, 0) })
                if (gamingMode && selected) {
                    add(View(this@MainActivity).apply {
                        background = roundedBackground(palette.primary, dp(2).toFloat())
                    }, dp(22), dp(2)).margin(top = 3)
                }
                setOnClickListener {
                    microHaptic(this)
                    navigateRoot(destination)
                }
            }
            if (selected && animateSelection) {
                item.animateSelectionPop(185L)
            }
            row.add(item, 0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        return row
    }

    private fun formatProtocolToken(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "ws" -> "WebSocket"
        "tls" -> "TLS"
        "reality" -> "Reality"
        "grpc" -> "gRPC"
        "tcp" -> "TCP"
        "udp" -> "UDP"
        "quic" -> "QUIC"
        "h2", "http2" -> "HTTP/2"
        "httpupgrade" -> "HTTPUpgrade"
        "xhttp" -> "XHTTP"
        "shadowsocks" -> "Shadowsocks"
        "vless" -> "VLESS"
        "vmess" -> "VMess"
        "trojan" -> "Trojan"
        "hysteria2", "hy2" -> "Hysteria2"
        "tuic" -> "TUIC"
        "wireguard" -> "WireGuard"
        "amneziawg" -> "AmneziaWG"
        "openvpn" -> "OpenVPN"
        "ssh" -> "SSH"
        "dnstt" -> "DNSTT"
        "vaydns" -> "VayDNS"
        "masterdns" -> "MasterDNS"
        else -> raw.trim()
    }

    private fun configurationSpecLine(profile: VpnProfile): String {
        val seen = linkedSetOf<String>()
        val tokens = listOfNotNull(
            profile.protocolLabel,
            profile.transportLabel,
            profile.securityLabel,
        )
        for (raw in tokens) {
            for (part in raw.split(Regex("\\s*[·•]\\s*|\\s+/\\s+"))) {
                val trimmed = part.trim()
                if (trimmed.isEmpty() || trimmed.equals("none", ignoreCase = true)) continue
                val formatted = formatProtocolToken(trimmed)
                if (seen.none { it.equals(formatted, ignoreCase = true) }) seen.add(formatted)
            }
        }
        return seen.joinToString(" · ")
    }

    private fun homeConfigurationLabel(profile: VpnProfile?): String = profile?.let { p ->
        listOfNotNull(
            p.name,
            configurationSpecLine(p).takeIf(String::isNotEmpty),
            latencyLabel(p).takeIf { p.lastTestedMillis != null || p.latencyMillis != null },
        ).joinToString(" · ")
    } ?: tr("Select a configuration", "یک پیکربندی انتخاب کنید")

    private fun homeConfigurationRow(
        profile: VpnProfile?,
        state: ConnectionState,
        action: () -> Unit,
    ): View {
        val title = if (state == ConnectionState.Idle) tr("Configuration", "پیکربندی")
        else tr("Selected configuration", "پیکربندی انتخاب‌شده")
        val primary = profile?.name ?: tr("Select a configuration", "یک پیکربندی انتخاب کنید")
        val spec = profile?.let(::configurationSpecLine).orEmpty()
        val hasPing = profile != null && (profile.lastTestedMillis != null || profile.latencyMillis != null)
        val pingText = if (hasPing) latencyLabel(profile!!) else ""
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(1))
            minimumHeight = dp(58)
            setPadding(dp(13), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            installPressFeedback()
            add(ToIconView(this@MainActivity, ToIcon.GLOBE, palette.primary), dp(20), dp(20))
            add(vertical().apply {
                setPaddingRelative(dp(11), 0, dp(8), 0)
                add(label(title, palette.muted, 10.5f, Typeface.BOLD))
                add(label(primary, palette.text, 14f, Typeface.BOLD).apply {
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                })
                if (spec.isNotEmpty()) {
                    add(label(spec, palette.textSecondary, 11.5f).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(2), 0, 0)
                    })
                }
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(metricLabel(
                pingText,
                if (hasPing) latencyColor(profile!!) else palette.muted,
                11.5f,
                Typeface.BOLD,
                Gravity.END,
            ).apply {
                tag = "home:configuration"
                reserve = "9999 ms"
                textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                maxLines = 1
                useTabularFigures()
            }, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            add(ToIconView(this@MainActivity, ToIcon.BACK, palette.muted).apply {
                rotation = if (persian) 0f else 180f
            }, dp(15), dp(15)).marginRelative(start = 5)
            setOnClickListener {
                microHaptic(this)
                action()
            }
        }
    }

    private fun selectionRow(icon: ToIcon, title: String, value: String, metricValueKey: String? = null, action: () -> Unit): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(1))
            minimumHeight = dp(60)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            installPressFeedback()
            add(ToIconView(this@MainActivity, icon, palette.primary), dp(20), dp(20))
            add(vertical().apply {
                setPaddingRelative(dp(12), 0, dp(8), 0)
                add(label(title, palette.muted, 11f, Typeface.BOLD))
                add((if (metricValueKey != null) metricLabel(value, palette.text, 14f, Typeface.BOLD, Gravity.START).apply { tag = metricValueKey }
                    else label(value, palette.text, 14f, Typeface.BOLD)).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                }, if (metricValueKey != null) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(ToIconView(this@MainActivity, ToIcon.BACK, palette.muted).apply {
                rotation = if (persian) 0f else 180f
            }, dp(16), dp(16))
            setOnClickListener {
                microHaptic(this)
                action()
            }
        }

    private fun sourceChip(subscription: Subscription?): View {
        val id = subscription?.id
        val selected = selectedSubscriptionId == id
        val count = profilesFor(id).size
        val chipTitle = subscription?.name ?: tr("Local", "محلی")
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
            isFocusable = true
            installPressFeedback(.96f)
            contentDescription = "$chipTitle ($count)"
            val iconView = ToIconView(
                this@MainActivity,
                if (subscription == null) ToIcon.GLOBE else if (subscription.isManualGroup) ToIcon.ROUTE else ToIcon.SUBSCRIPTION,
                if (selected) palette.primary else palette.textSecondary,
            )
            val titleView = label(chipTitle, if (selected) palette.primary else palette.text, 13f, Typeface.BOLD).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(164)
                setPaddingRelative(dp(8), 0, dp(6), 0)
            }
            val countView = label("$count", if (selected) palette.primary else palette.muted, 11f, Typeface.BOLD).apply {
                useTabularFigures()
                setPadding(dp(7), dp(2), dp(7), dp(2))
            }
            addView(iconView, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(titleView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(countView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            tag = SourceChipRefs(id, iconView, titleView, countView)
            applySourceChipStyle(this, selected)
            setOnClickListener {
                microHaptic(this)
                selectSubscription(id)
            }
        }
    }

    private data class SourceChipRefs(
        val id: SubscriptionId?,
        val icon: ToIconView,
        val title: TextView,
        val count: TextView,
    )

    private fun applySourceChipStyle(chip: View, selected: Boolean) {
        val refs = chip.tag as? SourceChipRefs ?: return
        chip.background = if (selected) {
            roundedBackground(palette.selected, dp(16).toFloat(), palette.primary, dp(ToMetrics.SELECTED_STROKE_DP))
        } else {
            surfaceBackground(palette, ToSurfaceLevel.BASE, dp(16).toFloat(), dp(1))
        }
        refs.icon.tint = if (selected) palette.primary else palette.textSecondary
        refs.icon.invalidate()
        refs.title.setTextColor(if (selected) palette.primary else palette.text)
        refs.count.setTextColor(if (selected) palette.primary else palette.muted)
        refs.count.background = roundedBackground(
            if (selected) palette.primary.scaleAlpha(0.16f) else palette.glassStrong,
            dp(9).toFloat(),
        )
    }

    private fun centerSelectedSourceChip(animate: Boolean) {
        val scroll = sourceChipStripScroll ?: return
        val key = selectedSubscriptionId?.value ?: LOCAL_SOURCE_KEY
        val target = sourceChipViews[key] ?: return
        scroll.post {
            if (sourceChipStripScroll !== scroll) return@post
            val scrollW = scroll.width
            if (scrollW <= 0) return@post
            val targetX = (target.left + target.width / 2 - scrollW / 2).coerceAtLeast(0)
            if (animate && PresentationMotion.enabled(this)) scroll.smoothScrollTo(targetX, 0)
            else scroll.scrollTo(targetX, 0)
        }
    }

    private fun showHomeSubscriptionQuickPicker(fromProfiles: Boolean) {
        val hasManual = profiles.any { it.source is ProfileSource.Manual }
        val totalSources = subscriptions.size + if (hasManual) 1 else 0
        if (totalSources == 0) {
            showImportChoices()
            return
        }
        lateinit var dialog: AlertDialog
        val listHost = vertical()
        var filterQuery = ""

        fun rebuildRows() {
            listHost.removeAllViews()
            val q = filterQuery.trim().lowercase(Locale.getDefault())
            val matchedSubs = subscriptions.filter {
                q.isEmpty() || it.name.lowercase(Locale.getDefault()).contains(q) ||
                    (it.sourceHost?.lowercase(Locale.getDefault())?.contains(q) == true)
            }
            val showLocal = hasManual && (q.isEmpty() || tr("local configurations", "پیکربندی‌های محلی").contains(q))
            val entries = matchedSubs.map { it as Subscription? } + if (showLocal) listOf(null) else emptyList()
            if (entries.isEmpty()) {
                listHost.add(label(tr("No matching subscriptions", "اشتراکی پیدا نشد"), palette.muted, 12f, gravityValue = Gravity.CENTER).apply {
                    setPadding(dp(12), dp(20), dp(12), dp(20))
                })
                return
            }
            entries.forEachIndexed { idx, sub ->
                val row = sourceSelectorRow(sub).apply {
                    setOnClickListener {
                        microHaptic(this)
                        dialog.dismiss()
                        selectSubscription(sub?.id)
                    }
                }
                listHost.add(row).margin(top = if (idx == 0) 0 else 8)
            }
        }

        val container = vertical().apply {
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(16), dp(8), dp(16), dp(10))
            if (totalSources > 4) {
                val searchInput = styledInput("", tr("Search subscriptions…", "جستجوی اشتراک…")).apply {
                    minHeight = dp(46)
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: android.text.Editable?) {
                            filterQuery = s?.toString().orEmpty()
                            rebuildRows()
                        }
                    })
                }
                add(searchInput).margin(bottom = 10)
            }
            rebuildRows()
            add(ScrollView(this@MainActivity).apply {
                isFillViewport = false
                addView(listHost, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val builder = styledDialogBuilder(tr("Switch subscription", "تغییر اشتراک"))
            .setView(container)
            .setNegativeButton(tr("Close", "بستن"), null)
        if (!fromProfiles) {
            builder.setNeutralButton(tr("Manage in Profiles", "مدیریت در پروفایل‌ها")) { _, _ ->
                navigateRoot(Screen.PROFILES)
            }
        }
        dialog = builder.create()
        dialog.show()
    }

    private fun sourceSelectorRow(subscription: Subscription?): View {
        val id = subscription?.id
        val selected = selectedSubscriptionId == id
        val count = profilesFor(id).size
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            background = if (selected) {
                roundedBackground(palette.selected, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), palette.primary, dp(1))
            } else {
                surfaceBackground(palette, ToSurfaceLevel.BASE, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(1))
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            isClickable = true
            isFocusable = true
            installPressFeedback()
            add(ToIconView(this@MainActivity,
                if (subscription == null) ToIcon.GLOBE else if (subscription.isManualGroup) ToIcon.ROUTE else ToIcon.SUBSCRIPTION,
                if (selected) palette.primary else palette.textSecondary), dp(21), dp(21))
            add(vertical().apply {
                setPaddingRelative(dp(11), 0, dp(8), 0)
                add(label(subscription?.name ?: tr("Local configurations", "پیکربندی‌های محلی"),
                    palette.text, 14f, Typeface.BOLD).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
                add(label("$count ${tr("configurations", "پیکربندی")}", palette.muted, 11.5f).apply {
                    setPadding(0, dp(3), 0, 0)
                })
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (selected) add(statusBadge(tr("SELECTED", "انتخاب‌شده"), palette.primary))
            setOnClickListener { selectSubscription(id) }
        }
    }

    private fun configurationRow(
        profile: VpnProfile,
        select: () -> Unit,
        overflow: () -> Unit,
    ): View =
        LinearLayout(this).apply {
            val connected = isProfileConnected(profile.id)
            val bulkChecked = bulkSelection.active && profile.id.value in bulkSelection.ids
            val selected = if (bulkSelection.active) bulkChecked else profile.id == selectedProfileId
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBackground(
                when {
                    connected -> palette.selected
                    selected -> palette.glassStrong
                    else -> palette.glass
                },
                dp(ToMetrics.CARD_RADIUS_DP).toFloat(),
                when {
                    connected -> palette.success
                    selected -> palette.primary
                    else -> palette.line
                },
                dp(if (connected || selected) ToMetrics.SELECTED_STROKE_DP else ToMetrics.NORMAL_STROKE_DP),
            )
            minimumHeight = dp(68)
            setPadding(dp(14), dp(12), dp(8), dp(12))
            isClickable = true
            isFocusable = true
            if (bulkSelection.active) contentDescription = profile.name + " · " +
                if (bulkChecked) tr("Selected", "انتخاب‌شده") else tr("Not selected", "انتخاب‌نشده")
            installPressFeedback()
            add(ToIconView(this@MainActivity, if (if (bulkSelection.active) bulkChecked else profile.isFavorite) ToIcon.CHECK else ToIcon.GLOBE,
                if (connected) palette.success else if (selected) palette.primary else palette.textSecondary), dp(21), dp(21))
            add(vertical().apply {
                setPaddingRelative(dp(12), 0, dp(8), 0)
                add(label(profile.name, palette.text, 14.5f, Typeface.BOLD).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                val spec = configurationSpecLine(profile)
                if (spec.isNotEmpty()) {
                    add(label(spec, palette.textSecondary, 11.5f).apply {
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(4), 0, 0)
                    })
                }
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(vertical().apply {
                gravity = Gravity.END
                when {
                    connected -> add(statusBadge(tr("CONNECTED", "متصل"), palette.success))
                    selected -> add(statusBadge(tr("SELECTED", "انتخاب‌شده"), palette.primary))
                }
                val latencyText = latencyLabel(profile)
                add(metricLabel(latencyText, latencyColor(profile),
                    12f, Typeface.BOLD, Gravity.END).apply {
                    tag = "latency:${profile.id.value}"
                    reserve = if (latencyText.length > 7) latencyText else "9999 ms"
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                    maxLines = 1
                    useTabularFigures()
                    if (connected || selected) setPadding(0, dp(4), 0, 0)
                }, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            add(overflowIconButton(
                tr("Configuration actions", "عملیات پیکربندی"),
            ) { ProfileRowInteraction.overflowTap(overflow) }).marginRelative(start = 2)
            setOnClickListener { ProfileRowInteraction.rowTap(select) }
            setOnLongClickListener {
                if (profile.id.value.startsWith("auto:")) false else {
                    selectSubscription((profile.source as? ProfileSource.Subscription)?.subscriptionId?.let(::SubscriptionId)); bulkSelection.enter(profile.id.value); navigateRoot(Screen.PROFILES); true
                }
            }
        }

    private fun compactMetric(value: String, caption: String): View =
        vertical().apply {
            gravity = Gravity.CENTER
            add((if (caption == tr("Latency", "تأخیر")) metricLabel(value, palette.text, 13f, Typeface.BOLD, Gravity.CENTER)
                else label(value, palette.text, 13f, Typeface.BOLD, Gravity.CENTER)).apply {
                if (caption == tr("Latency", "تأخیر")) tag = "home:latency"
                maxLines = 1
                useTabularFigures()
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            add(label(caption, palette.muted, 10f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun statisticsCard(
        title: String,
        active: Boolean = false,
        content: LinearLayout.() -> Unit,
    ): View =
        vertical().apply {
            val radius = dp(if (gamingMode) 10 else 18).toFloat()
            background = if (active) {
                if (gamingMode) {
                    roundedBackground(
                        if (palette.isLight) palette.glass else Color.argb(232, 16, 17, 23),
                        radius,
                        palette.primary.scaleAlpha(0.68f),
                        dp(1.2f),
                    )
                } else {
                    surfaceBackground(
                        palette,
                        ToSurfaceLevel.SELECTED,
                        radius,
                        dp(1),
                    )
                }
            } else {
                surfaceBackground(palette, ToSurfaceLevel.BASE, radius, dp(1))
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            add(label(
                if (gamingMode) title.uppercase(Locale.ROOT) else title,
                if (active) (if (gamingMode) palette.primary else palette.text) else palette.textSecondary,
                if (gamingMode) 11f else 12f,
                Typeface.BOLD,
            ).apply {
                if (gamingMode) letterSpacing = 0.06f
            })
            content()
        }

    private fun liveDurationMetric(value: String, caption: String): View =
        vertical().apply {
            gravity = Gravity.CENTER
            val liveValue = metricLabel(value, palette.text, 14f, Typeface.BOLD, Gravity.CENTER).apply {
                maxLines = 1
                useTabularFigures()
            }
            durationValue = liveValue
            add(liveValue, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            add(label(caption, palette.muted, 10f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun updateHomeStatus(actual: ConnectionState) {
        val now = android.os.SystemClock.elapsedRealtime()
        homeStatus.accept(actual, now)
        val remaining = homeStatus.remainingDelay(now)
        if (remaining == null) {
            homeStatusJob?.cancel()
            homeStatusJob = null
        } else if (homeStatusJob?.isActive != true) {
            homeStatusJob = scope.launch {
                delay(remaining)
                homeStatus.accept(connectionState, android.os.SystemClock.elapsedRealtime())
                homeStatusJob = null
                if (screen == Screen.HOME) {
                    if (!patchHomeConnection()) render()
                }
            }
        }
    }

    private fun connectionHeadline(state: ConnectionState, profile: VpnProfile?): String = when (homeStatus.state) {
        ConnectionState.Idle -> when {
            coreInstaller != null && !sessionReady -> tr("Starting secure core", "راه‌اندازی هسته امن")
            profile == null -> tr("Choose a configuration", "یک پیکربندی انتخاب کنید")
            else -> tr("Ready to connect", "آماده اتصال")
        }
        is ConnectionState.Preparing -> tr("Connecting…", "در حال اتصال…")
        is ConnectionState.StartingEngine -> tr("Connecting…", "در حال اتصال…")
        is ConnectionState.EstablishingTun -> tr("Connecting…", "در حال اتصال…")
        is ConnectionState.StartingBridge -> tr("Connecting…", "در حال اتصال…")
        is ConnectionState.Connected -> tr("Connected", "متصل")
        is ConnectionState.Reconnecting -> tr("Reconnecting", "اتصال مجدد")
        is ConnectionState.Stopping -> tr("Disconnecting", "در حال قطع")
        is ConnectionState.Failed -> tr("Connection needs attention", "اتصال نیاز به بررسی دارد")
    }

    private fun connectionSupportingText(state: ConnectionState, profile: VpnProfile?): String = when (val shown = homeStatus.state) {
        ConnectionState.Idle -> when {
            coreInstaller != null && !sessionReady -> tr(
                "Connect stays unavailable until the real core is ready.",
                "اتصال تا آماده شدن هسته واقعی در دسترس نیست.",
            )
            profile != null -> profile.name
            else -> tr("Add a subscription or local configuration to begin.",
                "برای شروع یک اشتراک یا پیکربندی محلی اضافه کنید.")
        }
        is ConnectionState.Connected -> connectionProfile()?.let {
            it.name
        }
            ?: tr("Traffic is protected by the active tunnel.", "ترافیک توسط تونل فعال محافظت می‌شود.")
        is ConnectionState.Reconnecting -> tr("Restoring the network path after a change.",
            "بازیابی مسیر شبکه پس از تغییر.")
        is ConnectionState.Failed -> shown.message
        else -> profile?.name.orEmpty()
    }

    private fun profileCard(profile: VpnProfile, selected: Boolean, action: () -> Unit): View =
        vertical().apply {
            background = roundedBackground(
                if (selected) palette.selected else palette.glass,
                dp(18).toFloat(),
                if (selected) palette.primary else palette.line,
                dp(1),
            )
            setPadding(dp(16), dp(15), dp(16), dp(15))
            isClickable = true
            isFocusable = true
            installPressFeedback()
            contentDescription = "${profile.name}, ${profile.protocolLabel}"
            val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            top.add(iconTile(ToIcon.GLOBE))
            top.add(vertical().apply {
                setPaddingRelative(dp(11), 0, dp(8), 0)
                add(label(profile.name, palette.text, 16f, Typeface.BOLD))
                add(label(profile.protocolLabel, palette.textSecondary, 11f).apply {
                    setPadding(0, dp(4), 0, 0)
                })
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val connected = isProfileConnected(profile.id)
            top.add(statusBadge(
                when {
                    connected -> tr("ACTIVE", "فعال")
                    selected -> tr("SELECTED", "انتخاب‌شده")
                    else -> tr("READY", "آماده")
                },
                if (connected || selected) palette.primary else palette.muted,
            ))
            add(top)
            profile.endpointLabel?.let {
                add(technicalLabel(it).apply { setPadding(dp(47), dp(12), 0, 0) })
            }
            add(label(
                listOf(
                    if (profile.ipv6Enabled) "IPv4 + IPv6" else "IPv4",
                    "${profile.routing.rules.size} ${tr("rules", "قانون")}",
                    "MTU ${profile.mtu}",
                ).joinToString("  ·  "),
                palette.muted,
                11f,
            ).apply { setPadding(dp(47), dp(12), 0, 0) })
            setOnClickListener { action() }
        }

    private fun metricBlock(symbol: String, caption: String, download: Boolean): View =
        vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            val value = metricLabel("—", palette.text, 16f, Typeface.BOLD, Gravity.CENTER).apply {
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(dp(6), 0, dp(6), 0)
                useTabularFigures()
            }
            if (download) downloadValue = value else uploadValue = value
            val arrow = label(symbol, palette.muted, 18f, Typeface.NORMAL, Gravity.CENTER)
            if (download) downloadArrow = arrow else uploadArrow = arrow
            val speed = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isBaselineAligned = false
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(dp(8), 0, dp(8), 0)
                addView(arrow, LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                // Balance the arrow slot so the numeric viewport shares the caption center.
                addView(android.widget.Space(this@MainActivity), LinearLayout.LayoutParams(dp(18), 1))
                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionTrafficArrow(arrow, value) }
            }
            addView(speed, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER_HORIZONTAL })
            add(label(caption, palette.muted, 10f, gravityValue = Gravity.CENTER).apply {
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun positionTrafficArrow(arrow: TextView?, value: TextView?) {
        if (arrow == null || value == null || value.width <= 0) return
        val available = value.width - value.compoundPaddingLeft - value.compoundPaddingRight
        if (available <= 0) return
        // StableMetricTextView centers (and, if needed, shrinks) its text inside
        // the unchanged viewport. Move only the arrow drawing beside that text.
        val numberWidth = minOf(value.paint.measureText(value.text.toString()), available.toFloat())
        val numberLeft = value.left + value.compoundPaddingLeft + (available - numberWidth) / 2f
        val arrowRight = arrow.left + arrow.width / 2f + arrow.paint.measureText(arrow.text.toString()) / 2f
        arrow.translationX = numberLeft - dp(4) - arrowRight
    }

    private fun quickPingControl(connected: Boolean): View {
        val wrapper = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            if (!connected) visibility = View.GONE
        }
        val strikeOverlay = QuickPingBoltStrikeView(this, palette.primary)
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val radius = dp(if (gamingMode) 8 else ToMetrics.BUTTON_RADIUS_DP).toFloat()
            background = roundedBackground(
                palette.glass,
                radius,
                if (gamingMode) palette.primary.scaleAlpha(0.68f) else palette.lineStrong,
                dp(if (gamingMode) 1.2f else 1f),
            )
            minimumHeight = dp(40)
            minimumWidth = dp(136)
            setPadding(dp(16), 0, dp(16), 0)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            contentDescription = ls(R.string.quick_ping)
            val bolt = QuickPingIconView(
                this@MainActivity,
                if (connected) palette.primary else palette.muted,
                palette.primary,
            )
            quickPingBolt = bolt
            addView(bolt, LinearLayout.LayoutParams(dp(20), dp(20)))
            val value = metricLabel(
                when {
                    quickPingRunning -> "…"
                    quickPingResult != null -> quickPingResult!!
                    else -> ls(R.string.quick_ping)
                },
                when {
                    quickPingRunning -> palette.textSecondary
                    quickPingResult?.endsWith("ms") == true -> com.toclient.android.ui.PingColors.success(lightTheme)
                    quickPingResult != null -> com.toclient.android.ui.PingColors.error(lightTheme)
                    else -> palette.textSecondary
                },
                12.5f,
                Typeface.BOLD,
                Gravity.CENTER,
            ).apply {
                setPadding(dp(6), 0, dp(4), 0)
                minWidth = dp(64)
                maxWidth = dp(180)
                maxLines = 1
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                useTabularFigures()
            }
            quickPingValue = value
            addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnClickListener {
                microHaptic(this)
                bolt.pulse()
                strikeOverlay.strike()
                if (connectionState is ConnectionState.Connected) orbView?.pulseForQuickPing()
                runQuickPing()
            }
        }
        wrapper.addView(
            pill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        wrapper.addView(
            strikeOverlay,
            FrameLayout.LayoutParams(
                dp(240),
                dp(56),
                Gravity.CENTER,
            ),
        )
        return wrapper
    }

    private fun positionQuickPingIcon() {
        // Quick Ping icon sits directly inline next to the label inside the compact pill.
    }

    private fun runQuickPing() {
        if (quickPingRunning) return
        val state = connectionState as? ConnectionState.Connected
        val profile = connectionProfile()
        if (state == null || profile == null || state.profileId != profile.id) {
            showGlassFeedback(ls(R.string.ping_connect_first), ToIcon.INFO)
            return
        }
        quickPingRunning = true
        quickPingResult = null
        updateMetricValue(quickPingValue, "…")
        quickPingValue?.setTextColor(palette.textSecondary)
        positionQuickPingIcon()
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onQuickPing()
            return
        }
        applyQuickPing("failed")
    }

    fun applyMeasuredPing(kind: String, generation: Int, code: String, millis: Long,
        profileId: String? = selectedProfileId?.value) {
        if (isFinishing || generation < 0) return
        val probeKind = ProbeKind.fromWire(kind) ?: return
        val id = profileId ?: return
        if (!isCurrentProbe(kind, generation)) return
        val result = ProfileProbeStore.fromWire(code, millis)
        probeStore.record(id, probeKind, result)
        profiles.firstOrNull { it.id.value == id }?.let { manualPings.remember(it, subscriptions, probeKind, result) }
    }

    private fun trafficTotalBlock(value: TextView, caption: String): View =
        vertical().apply {
            gravity = Gravity.CENTER
            add(value, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            add(label(caption, palette.muted, 10f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun healthCell(icon: ToIcon, value: String, caption: String): View =
        vertical().apply {
            gravity = Gravity.CENTER
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(16).toFloat(), dp(1))
            add(ToIconView(this@MainActivity, icon, palette.primary), dp(22), dp(22))
            add(label(value, palette.text, if (value.length > 12) 10f else 13f, Typeface.BOLD, Gravity.CENTER).apply {
                maxLines = 1
                setPadding(dp(4), dp(8), dp(4), 0)
            })
            add(label(caption, palette.muted, 10f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun summaryCard(value: String, caption: String, color: Int, metricKey: String? = null, active: Boolean = false): View =
        vertical().apply {
            background = if (active) {
                surfaceBackground(palette, ToSurfaceLevel.SELECTED, dp(18).toFloat(), dp(ToMetrics.SELECTED_STROKE_DP), color)
            } else {
                surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
            }
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(14))
            add((if (metricKey != null) metricLabel(value, color, 18f, gravityValue = Gravity.CENTER).also { diagnosticMetricValues[metricKey] = it } else label(value, color, 18f, Typeface.BOLD).useTabularFigures()), if (metricKey != null) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            add(label(caption, palette.textSecondary, 11f, gravityValue = if (metricKey != null) Gravity.CENTER else Gravity.START).apply { setPadding(0, dp(7), 0, 0) })
        }

    private fun diagnosticRow(title: String, state: String, ready: Boolean): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(16).toFloat(), dp(1))
            setPadding(dp(15), dp(14), dp(15), dp(14))
            add(label(title, palette.text, 14f, Typeface.BOLD).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START; setPaddingRelative(dp(11), 0, dp(8), 0) },
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(label(state, if (ready) palette.primary else palette.muted, 10f, Typeface.BOLD))
        }

    private data class SettingItem(val icon: ToIcon, val title: String, val value: String, val screen: Screen)

    private fun settingSection(parent: LinearLayout, title: String, items: List<SettingItem>) {
        sectionTitle(parent, title)
        val group = vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(19).toFloat(), dp(1))
        }
        items.forEachIndexed { index, item ->
            if (index > 0) group.add(divider())
            group.add(settingActionRow(item.icon, item.title, item.value) { navigate(item.screen) })
        }
        parent.add(group)
    }

    private fun settingActionRow(
        icon: ToIcon,
        title: String,
        value: String,
        emphasize: Boolean = false,
        action: () -> Unit,
    ): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(12))
            minimumHeight = dp(62)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            add(iconTile(icon, compact = true))
            add(label(title, palette.text, if (emphasize) 15.5f else 14f, Typeface.BOLD).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPaddingRelative(dp(11), 0, dp(8), 0)
                if (emphasize) paint.isFakeBoldText = true
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(label(
                value,
                if (emphasize) palette.primary else palette.textSecondary,
                if (emphasize) 12f else 11f,
                if (emphasize) Typeface.BOLD else Typeface.NORMAL,
            ).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                maxWidth = dp(132)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPaddingRelative(dp(8), 0, dp(6), 0)
                maxLines = 1
                gravity = Gravity.END
                useTabularFigures()
            })
            add(ToIconView(this@MainActivity, ToIcon.BACK, if (emphasize) palette.primary else palette.muted).apply {
                rotation = if (persian) 0f else 180f
            }, dp(18), dp(18))
            setOnClickListener { action() }
        }

    private fun settingToggleRow(
        icon: ToIcon,
        title: String,
        summary: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(13), dp(11), dp(13), dp(11))
        minimumHeight = dp(66)
        add(iconTile(icon, compact = true))
        add(vertical().apply {
            setPaddingRelative(dp(11), 0, dp(8), 0)
            add(label(title, palette.text, 14f, Typeface.BOLD))
            add(label(summary, palette.textSecondary, 10f).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val toggle = CheckBox(this@MainActivity).apply {
            isChecked = checked
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
            contentDescription = title
            setOnCheckedChangeListener { _, value -> onChanged(value) }
        }
        add(toggle, dp(48), dp(48))
        isClickable = true
        isFocusable = true
        installPressFeedback()
        setOnClickListener {
            microHaptic(this)
            toggle.isChecked = !toggle.isChecked
        }
    }

    private fun themeColorSelector(): View = settingActionRow(
        ToIcon.THEME, tr("Theme color", "رنگ پوسته"), accentThemeName(accentTheme),
    ) {
        val picker = ScrollView(this).apply { addView(buildThemeColorPicker()) }
        themePickerDialog = styledDialogBuilder(tr("Choose theme color", "انتخاب رنگ پوسته"))
            .setView(picker).setNegativeButton(tr("Close", "بستن"), null).create().also { it.show() }
    }

    private fun themeColorOption(theme: ToAccentTheme): View {
        val selected = accentTheme == theme
        val swatch = theme.palette(lightTheme).primary
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBackground(
                if (selected) palette.selected else palette.glassStrong,
                dp(14).toFloat(),
                if (selected) palette.primary else palette.line,
                dp(if (selected) 2 else 1),
            )
            isClickable = true
            isFocusable = true
            installPressFeedback()
            contentDescription = accentThemeName(theme)
            if (theme == ToAccentTheme.HELLO_KITTY) {
                add(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.hello_kitty_theme)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    background = roundedBackground(
                        theme.palette(lightTheme).selected,
                        dp(12).toFloat(),
                        Color.argb(82, Color.red(swatch), Color.green(swatch), Color.blue(swatch)),
                        dp(1),
                    )
                    setPadding(dp(2), dp(3), dp(2), dp(3))
                }, dp(40), dp(40))
            } else {
                add(FrameLayout(this@MainActivity).apply {
                    background = roundedBackground(
                        swatch,
                        dp(12).toFloat(),
                        Color.argb(70, Color.red(swatch), Color.green(swatch), Color.blue(swatch)),
                        dp(1),
                    )
                }, dp(24), dp(24))
            }
            add(label(accentThemeName(theme), palette.text, 11f, Typeface.BOLD).apply {
                setPaddingRelative(dp(9), 0, dp(4), 0)
                maxLines = 2
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (selected) {
                add(ToIconView(this@MainActivity, ToIcon.CHECK, palette.primary), dp(17), dp(17))
            }
            setOnClickListener { selectAccentTheme(theme) }
        }
    }

    private fun accentThemeName(theme: ToAccentTheme): String = when (theme) {
        ToAccentTheme.DEFAULT -> tr("Default / Current", "پیش‌فرض / فعلی")
        ToAccentTheme.OCEAN_BLUE -> tr("Ocean Blue", "آبی اقیانوسی")
        ToAccentTheme.ELECTRIC_PURPLE -> tr("Electric Purple", "بنفش الکتریکی")
        ToAccentTheme.EMERALD -> tr("Emerald", "زمردی")
        ToAccentTheme.CYAN_AQUA -> tr("Cyan / Aqua", "فیروزه‌ای / آبی")
        ToAccentTheme.AMBER -> tr("Amber", "کهربایی")
        ToAccentTheme.ROSE -> tr("Rose", "رز")
        ToAccentTheme.CRIMSON -> tr("Crimson", "زرشکی")
        ToAccentTheme.GRAY -> tr("Gray", "خاکستری")
        ToAccentTheme.HELLO_KITTY -> "Hello Kitty"
    }

    private fun selectAccentTheme(theme: ToAccentTheme) {
        if (accentTheme == theme) return
        themePickerDialog?.dismiss()
        accentTheme = theme
        microHaptic(window.decorView)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_ACCENT_THEME, theme.storageKey)
            .apply()
        coreBridge?.onThemeColorChanged()
        render()
    }

    private fun ruleCard(rule: RoutingRule, edit: () -> Unit, remove: (() -> Unit)?): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBackground(palette.glass, dp(16).toFloat(), palette.line, dp(1))
            setPadding(dp(14), dp(13), dp(12), dp(13))
            add(statusBadge(rule.action.name, when (rule.action) {
                RoutingAction.PROXY -> palette.primary
                RoutingAction.DIRECT -> palette.textSecondary
                RoutingAction.BLOCK -> palette.error
            }))
            add(vertical().apply {
                setPaddingRelative(dp(12), 0, dp(8), 0)
                add(technicalLabel(
                    (rule.domains + rule.cidrs + rule.geoMatchers +
                        rule.port.takeIf(String::isNotBlank).orEmpty() +
                        rule.protocols + rule.networkTypes)
                        .filter(String::isNotBlank)
                        .joinToString(),
                ))
                add(label(
                    listOfNotNull(
                        rule.remarks.takeIf(String::isNotBlank),
                        when (rule.action) {
                        RoutingAction.PROXY -> tr("Send through active profile", "ارسال از پروفایل فعال")
                        RoutingAction.DIRECT -> tr("Use direct network path", "استفاده از مسیر مستقیم")
                        RoutingAction.BLOCK -> tr("Reject matching traffic", "مسدودسازی ترافیک منطبق")
                        },
                        if (!rule.enabled) tr("Disabled", "غیرفعال") else null,
                    ).joinToString(" · "),
                    palette.muted,
                    11f,
                ).apply { setPadding(0, dp(5), 0, 0) })
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            add(iconButton(ToIcon.INFO, tr("Edit rule", "ویرایش قانون"), edit))
            remove?.let {
                add(iconButton(ToIcon.CLOSE, tr("Remove rule", "حذف قانون"), it))
                    .marginRelative(start = 6)
            }
        }

    private fun messageCard(title: String, message: String, accent: Int): View =
        vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
            setPadding(dp(16), dp(15), dp(16), dp(15))
            add(label(title, accent, 15f, Typeface.BOLD))
            add(label(message, palette.textSecondary, 12f).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }

    private fun detailGroup(parent: LinearLayout, title: String, values: List<Pair<String, String>>, metricKeys: Map<Int, String> = emptyMap()) {
        sectionTitle(parent, title)
        val group = vertical().apply {
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
        }
        values.forEachIndexed { index, pair ->
            if (index > 0) group.add(divider())
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(15), dp(13), dp(15), dp(13))
                add(label(pair.first, palette.textSecondary, 12f).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START; setPaddingRelative(0, 0, dp(8), 0) }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                add((if (index in metricKeys) metricLabel(pair.second, palette.text, 12f).also { diagnosticMetricValues[metricKeys.getValue(index)] = it } else technicalLabel(pair.second)).apply {
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                    setPaddingRelative(dp(8), 0, 0, 0)
                    gravity = Gravity.END
                    maxLines = 2
                }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            group.add(row)
        }
        parent.add(group)
    }

    private fun buildThemeColorPicker(): View = vertical().apply {
        background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(19).toFloat(), dp(1))
        setPadding(dp(13), dp(13), dp(13), dp(13))
        ToAccentTheme.entries.chunked(2).forEachIndexed { rowIndex, themes ->
            val row = LinearLayout(this@MainActivity).apply {
                weightSum = 2f
            }
            themes.forEachIndexed { index, theme ->
                row.add(themeColorOption(theme), 0, dp(58), 1f).marginRelative(
                    start = if (index > 0) 8 else 0,
                )
            }
            add(row).margin(top = if (rowIndex == 0) 12 else 8)
        }
    }

    private fun collapsibleSection(parent: LinearLayout, title: String, summary: String, body: View) {
        val group = vertical()
        body.visibility = View.GONE
        val header = settingActionRow(ToIcon.ROUTE, title, summary) {
            microHaptic(body)
            val expanding = body.visibility != View.VISIBLE
            body.visibility = if (expanding) View.VISIBLE else View.GONE
            if (expanding) body.animateSoftEntrance(offsetDp = -4f, durationMs = 150L)
        }
        group.add(header); group.add(body)
        parent.add(group).margin(top = 10)
    }

    private fun showCopyChoices(profile: VpnProfile) {
        showGlassActions(tr("Copy", "کپی"), profile.name, buildList {
            if (originalUriOf(profile) != null) add(GlassAction(ToIcon.CLIPBOARD, tr("Original URI", "URI اصلی")) { copyOriginalUri(profile) })
            add(GlassAction(ToIcon.CODE, "JSON") { copyProfile(profile) })
        })
    }

    private fun sectionTitle(parent: LinearLayout, title: String, action: String? = null, onAction: (() -> Unit)? = null) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(6))
        }
        row.add(label(title, palette.text, 14f, Typeface.BOLD).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_START; setPaddingRelative(0, 0, dp(8), 0) }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (action != null) {
            val view = label(action, if (onAction != null) palette.primary else palette.muted, 10f, Typeface.BOLD)
            if (onAction != null) {
                view.setPadding(dp(12), dp(8), dp(4), dp(8))
                view.isClickable = true
                view.isFocusable = true
                view.installPressFeedback()
                view.setOnClickListener { onAction() }
            }
            row.add(view)
        }
        parent.add(row)
    }

    private fun emptyCard(parent: LinearLayout, title: String, message: String, actionText: String, action: () -> Unit) {
        val card = vertical().apply {
            gravity = Gravity.CENTER
            background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(22).toFloat(), dp(1))
            setPadding(dp(24), dp(28), dp(24), dp(28))
            add(iconTile(ToIcon.BRAND))
            add(label(title, palette.text, 18f, Typeface.BOLD, Gravity.CENTER).apply {
                setPadding(0, dp(15), 0, 0)
            })
            if (message.isNotEmpty()) add(label(message, palette.textSecondary, 12f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(9), 0, 0)
            })
            add(primaryButton(actionText, action)).margin(top = 18)
        }
        parent.add(card).margin(top = 12)
    }

    private fun loadingCard(parent: LinearLayout, message: String) {
        val card = messageCard(tr("Loading", "در حال بارگذاری"), message, palette.primary).apply {
            minimumHeight = dp(72)
            alpha = .82f
        }
        parent.add(card).margin(top = 18)
        card.animate().alpha(1f).setDuration(140L).start()
    }

    private fun noProfileCard(parent: LinearLayout) {
        emptyCard(
            parent,
            tr("Select a profile first", "ابتدا یک پروفایل انتخاب کنید"),
            tr("Network policies belong to a real stored profile.", "سیاست شبکه متعلق به یک پروفایل ذخیره‌شده واقعی است."),
            tr("Open profiles", "باز کردن پروفایل‌ها"),
        ) { navigateRoot(Screen.PROFILES) }
    }

    private fun compactAction(text: String, action: () -> Unit): TextView =
        label(text, palette.text, 12f, Typeface.BOLD, Gravity.CENTER).apply {
            background = roundedBackground(palette.glassStrong, dp(ToMetrics.BUTTON_RADIUS_DP).toFloat(), palette.line, dp(1))
            minimumHeight = dp(ToMetrics.BUTTON_HEIGHT_DP)
            setPadding(dp(12), 0, dp(12), 0)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            setOnClickListener { action() }
        }

    private fun subscriptionUsagePanel(subscription: Subscription): View {
        val total = subscription.totalBytes?.takeIf { it > 0 }
        val hasUsage = subscription.uploadedBytes != null || subscription.downloadedBytes != null
        val used = (subscription.uploadedBytes ?: 0) + (subscription.downloadedBytes ?: 0)
        val remaining = total?.takeIf { hasUsage }?.let { (it - used).coerceAtLeast(0) }
        val unavailable = tr("Not provided", "ارائه نشده")
        val unlimited = tr("Unlimited", "نامحدود")
        val unlimitedOrUnknown = tr("Unlimited / Unknown", "نامحدود / نامشخص")
        val noDataCap = tr("No data cap limit", "بدون محدودیت حجم")
        val lowVolume = total != null && remaining != null && remaining.toDouble() / total <= .1
        val lowTime = subscription.expiresAtMillis?.let { it - System.currentTimeMillis() <= 3 * DAY_MILLIS } == true
        return vertical().apply {
            background = roundedBackground(palette.glassStrong, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), palette.line, dp(1))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            add(label(ls(R.string.subscription_remaining), palette.textSecondary, 11.5f))
            add(label(
                remaining?.let(::formatBytes) ?: if (total == null) unlimited else unavailable,
                if (lowVolume) palette.warning else palette.text, 22f, Typeface.BOLD,
            ).apply { useTabularFigures() }).margin(top = 4)
            add(label(
                subscription.expiresAtMillis?.let(::remainingSubscriptionTime)
                    ?: if (total == null) noDataCap else unavailable,
                if (lowTime) palette.warning else palette.textSecondary, 12.5f,
            )).margin(top = 4)
            if (total != null && hasUsage) {
                add(SubscriptionUsageView(this@MainActivity).apply {
                    palette = this@MainActivity.palette; usedBytes = used; totalBytes = total
                    contentDescription = "${((used.toDouble() / total) * 100).toInt()}%"
                    layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                }, ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).margin(top = 8)
            }
            add(LinearLayout(this@MainActivity).apply {
                add(usageMetric(total?.let(::formatBytes) ?: unlimitedOrUnknown, ls(R.string.subscription_total)), 0, dp(46), 1f)
                add(usageMetric(if (hasUsage) formatBytes(used) else unavailable, ls(R.string.subscription_used)), 0, dp(46), 1f)
            }).margin(top = 6)
            if (lowVolume || lowTime) add(label(when {
                lowVolume && lowTime -> tr("Low remaining data and time", "حجم و زمان باقی‌مانده کم است")
                lowVolume -> tr("Low remaining data", "حجم باقی‌مانده کم است")
                else -> tr("Subscription expires soon", "اشتراک به‌زودی منقضی می‌شود")
            }, palette.warning, 11.5f)).margin(top = 6)
            val footer = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            footer.add(label(subscription.lastSuccessMillis?.let {
                tr("Updated: ", "آخرین به‌روزرسانی: ") + UpdatedTimeFormatter.describe(it, persian)
            } ?: tr("Not refreshed yet", "هنوز به‌روزرسانی نشده"), palette.textSecondary, 11f).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPaddingRelative(0, 0, dp(8), 0)
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val autoActive = autoUpdateSubscriptions && subscription.enabled
            val scheduleColor = when {
                !autoActive -> palette.muted
                subscription.userUpdateIntervalHours != null -> palette.primary
                else -> palette.textSecondary
            }
            footer.add(label(subscriptionScheduleLabel(subscription), scheduleColor, 10.5f, Typeface.BOLD, Gravity.CENTER).apply {
                useTabularFigures()
                minimumHeight = dp(32)
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = roundedBackground(
                    if (autoActive && subscription.userUpdateIntervalHours != null) palette.selected else palette.glass,
                    dp(10).toFloat(),
                    if (autoActive && subscription.userUpdateIntervalHours != null) palette.primary.scaleAlpha(.45f) else palette.line,
                    dp(1),
                )
                isClickable = true
                isFocusable = true
                installPressFeedback(.96f)
                contentDescription = tr("Auto-update interval", "بازه به‌روزرسانی خودکار")
                setOnClickListener {
                    microHaptic(this)
                    showSubscriptionIntervalPicker(subscription)
                }
            })
            add(footer).margin(top = 8)
        }
    }

    private fun usageMetric(value: String, caption: String): View =
        vertical().apply {
            gravity = Gravity.CENTER
            add(label(value, palette.text, 12.5f, Typeface.BOLD, Gravity.CENTER).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                useTabularFigures()
            })
            add(label(caption, palette.muted, 11f, gravityValue = Gravity.CENTER).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }

    private fun remainingSubscriptionTime(expiresAtMillis: Long): String {
        val remaining = expiresAtMillis - System.currentTimeMillis()
        if (remaining <= 0) return ls(R.string.subscription_expired)
        val days = ((remaining + DAY_MILLIS - 1) / DAY_MILLIS).coerceAtLeast(1)
        return ls(R.string.subscription_days_remaining, days)
    }

    private fun primaryButton(text: String, action: () -> Unit): TextView =
        label(
            text,
            if (lightTheme) Color.WHITE
            else if (accentTheme == ToAccentTheme.GRAY) Color.rgb(12, 12, 12)
            else Color.rgb(4, 24, 20),
            13.5f,
            Typeface.BOLD,
            Gravity.CENTER,
        ).apply {
            background = roundedBackground(palette.primary, dp(ToMetrics.BUTTON_RADIUS_DP).toFloat())
            minimumHeight = dp(ToMetrics.BUTTON_HEIGHT_DP)
            setPadding(dp(18), 0, dp(18), 0)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            setOnClickListener {
                microHaptic(this)
                action()
            }
        }

    private fun secondaryButton(text: String, danger: Boolean = false, action: () -> Unit): TextView =
        label(text, if (danger) palette.error else palette.text, 13.5f, Typeface.BOLD, Gravity.CENTER).apply {
            background = roundedBackground(palette.glassStrong, dp(ToMetrics.BUTTON_RADIUS_DP).toFloat(),
                if (danger) palette.error else palette.lineStrong, dp(1))
            minimumHeight = dp(ToMetrics.BUTTON_HEIGHT_DP)
            setPadding(dp(18), 0, dp(18), 0)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            setOnClickListener { microHaptic(this); action() }
        }

    private fun iconButton(icon: ToIcon, description: String, action: () -> Unit): FrameLayout =
        FrameLayout(this).apply {
            background = roundedBackground(palette.glass, dp(14).toFloat(), palette.lineStrong, dp(1))
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            installPressFeedback()
            contentDescription = description
            addView(ToIconView(this@MainActivity, icon, palette.textSecondary),
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            setOnClickListener { action() }
        }

    private fun overflowIconButton(description: String, action: () -> Unit): FrameLayout =
        FrameLayout(this).apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            installPressFeedback(.94f)
            contentDescription = description
            addView(
                ToIconView(this@MainActivity, ToIcon.MORE, palette.textSecondary),
                FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER),
            )
            setOnClickListener { action() }
        }

    private fun iconTile(icon: ToIcon, compact: Boolean = false): FrameLayout =
        FrameLayout(this).apply {
            val size = if (compact) 38 else 44
            background = roundedBackground(palette.selected, dp(if (compact) 12 else 14).toFloat(),
                Color.argb(45, Color.red(palette.primary), Color.green(palette.primary), Color.blue(palette.primary)), dp(1))
            val iconView = if (icon == ToIcon.BRAND) {
                ToIconView(this@MainActivity, ToIcon.BRAND, palette.text, palette.primary)
            } else {
                ToIconView(this@MainActivity, icon, palette.primary)
            }
            addView(iconView,
                FrameLayout.LayoutParams(dp(if (compact) 19 else 21), dp(if (compact) 19 else 21), Gravity.CENTER))
            minimumWidth = dp(size)
            minimumHeight = dp(size)
        }

    private fun statusBadge(text: String, color: Int): TextView =
        label(text.uppercase(Locale.ROOT), color, 10f, Typeface.BOLD, Gravity.CENTER).apply {
            background = roundedBackground(
                Color.argb(25, Color.red(color), Color.green(color), Color.blue(color)),
                dp(10).toFloat(),
                Color.argb(55, Color.red(color), Color.green(color), Color.blue(color)),
                dp(1),
            )
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }

    private fun technicalLabel(value: String): TextView =
        label(value, palette.textSecondary, 11f).apply {
            typeface = if (ToTypography.isCustomFontEnabled(this@MainActivity)) {
                ToTypography.typeface(this@MainActivity, Typeface.NORMAL)
            } else {
                Typeface.MONOSPACE
            }
            useTabularFigures()
            textDirection = View.TEXT_DIRECTION_LTR
        }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(palette.line.scaleAlpha(.72f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            marginStart = dp(14)
            marginEnd = dp(14)
        }
    }

    private fun styledInput(value: String, hintValue: String): EditText =
        EditText(this).apply {
            setText(value)
            hint = hintValue
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            textSize = 14f
            typeface = ToTypography.typeface(this@MainActivity, Typeface.NORMAL)
            background = inputBackground(palette, dp(14).toFloat(), dp(1))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(50)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }

    private fun formField(parent: LinearLayout, title: String, input: EditText) {
        parent.add(label(title, palette.textSecondary, 11f, Typeface.BOLD).apply {
            setPadding(dp(4), dp(17), dp(4), dp(8))
        })
        parent.add(input)
    }

    private fun checkRow(text: String, checked: Boolean): CheckBox =
        CheckBox(this).apply {
            this.text = text
            setTextColor(palette.text)
            typeface = ToTypography.typeface(this@MainActivity, Typeface.NORMAL)
            isChecked = checked
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
            background = roundedBackground(palette.glass, dp(14).toFloat(), palette.line, dp(1))
            setPadding(dp(12), dp(9), dp(12), dp(9))
            minHeight = dp(52)
        }

    private fun connectOrDisconnect() {
        if (connectionState is ConnectionState.Stopping) return
        if (coreInstaller != null && (coreBridge == null || !sessionReady)) {
            showGlassFeedback(tr("Secure core is still starting", "هسته امن هنوز در حال راه‌اندازی است"), ToIcon.INFO)
            return
        }
        if (connectionState !is ConnectionState.Idle && connectionState !is ConnectionState.Failed) {
            disconnectRequested()
            return
        }
        val id = if (gamingMode) {
            activeGamingProfile()?.id ?: run {
                toast(tr("Import or create a WireGuard config first", "ابتدا یک کانفیگ WireGuard وارد کنید یا بسازید"))
                navigateRoot(Screen.PROFILES)
                return
            }
        } else {
            selectedProfileId ?: run {
                toast(tr("Import or select a profile first", "ابتدا یک پروفایل وارد یا انتخاب کنید"))
                navigateRoot(Screen.PROFILES)
                return
            }
        }
        connectRequested(id)
    }

    private fun connectProfile(id: ProfileId) {
        if (isProfileConnected(id)) disconnectRequested() else connectRequested(id)
    }

    private fun requestVpnConnect(id: ProfileId) {
        connectRequested(id)
    }

    private fun startVpn(id: ProfileId) {
        connectRequested(id)
    }

    private fun showImportChoices() {
        val importChoices = listOf(
            Triple(ToIcon.CLIPBOARD, tr("From clipboard", "از کلیپ‌بورد")) { importClipboard() },
            Triple(ToIcon.FILE, tr("From file", "از فایل")) {
                pendingDocument = PendingDocument.IMPORT
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }, REQUEST_DOCUMENT)
            },
            Triple(ToIcon.QR, tr("Scan QR code", "اسکن با دوربین")) { startQrScanner() },
            Triple(ToIcon.IMAGE, tr("QR from image", "اسکن از تصویر")) {
                pendingDocument = PendingDocument.QR_IMAGE
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }, REQUEST_DOCUMENT)
            },
            Triple(ToIcon.EDIT, tr("Enter manually", "ورود دستی")) {
                showConfigTextDialog(
                    title = ls(R.string.add_manually),
                    description = ls(R.string.manual_config_hint),
                )
            },
            Triple(ToIcon.CODE, tr("Custom config", "کانفیگ سفارشی")) {
                showConfigTextDialog(
                    title = ls(R.string.custom_config_json),
                    description = ls(R.string.to_custom_json_hint),
                    placeholder = "{ \"outbounds\": […] }",
                )
            },
        )
        lateinit var dialog: AlertDialog
        fun tile(icon: ToIcon, title: String, block: () -> Unit): View = vertical().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(100)
            setPadding(dp(10), dp(16), dp(10), dp(16))
            background = roundedBackground(palette.glassStrong, dp(18).toFloat(), palette.lineStrong, dp(1))
            isClickable = true; isFocusable = true; contentDescription = title
            installPressFeedback()
            add(ToIconView(this@MainActivity, icon, palette.primary), dp(25), dp(25))
            add(label(title, palette.text, 13f, Typeface.BOLD, Gravity.CENTER).apply {
                maxLines = 2; setPadding(0, dp(10), 0, 0)
            })
            setOnClickListener { dialog.dismiss(); block() }
        }
        val content = vertical().apply {
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(16), dp(8), dp(16), dp(16))
            add(settingActionRow(ToIcon.SUBSCRIPTION, tr("Add subscription", "افزودن سابسکریپشن"),
                tr("Add using a subscription link", "افزودن با لینک اشتراک")) {
                dialog.dismiss(); showSubscriptionDialog()
            }.apply { background = roundedBackground(palette.selected, dp(18).toFloat(), palette.lineStrong, dp(1)) })
            add(settingActionRow(ToIcon.EDIT, tr("Manage configurations", "مدیریت پیکربندی‌ها"),
                tr("Groups, cleanup & multi-select", "گروه‌ها، پاک‌سازی و انتخاب چندتایی")) {
                dialog.dismiss(); showProfileManagement()
            }.apply { background = surfaceBackground(palette, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1)) }).margin(top = 8)
            sectionTitle(this, tr("Import configuration", "واردکردن کانفیگ"))
            importChoices.chunked(2).forEach { choices ->
                add(LinearLayout(this@MainActivity).apply {
                    weightSum = 2f
                    choices.forEachIndexed { index, choice ->
                        add(tile(choice.first, choice.second, choice.third), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            .marginRelative(start = if (index > 0) 10 else 0)
                    }
                }).margin(top = 10)
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        dialog = styledDialogBuilder(tr("Add", "افزودن"))
            .setView(scroll)
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .create()
        dialog.show()
    }

    private fun showConfigTextDialog(
        initial: String = "",
        title: String = tr("Configuration text", "متن پیکربندی"),
        description: String = tr(
            "Paste one supported URI or raw Xray JSON.",
            "یک URI پشتیبانی‌شده یا JSON خام Xray را وارد کنید.",
        ),
        placeholder: String = "vless://…",
    ) {
        val input = styledInput(initial, placeholder).apply {
            minLines = 5
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val container = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            add(label(
                description,
                palette.textSecondary,
                12f,
            ))
            add(input).margin(top = 12)
        }
        styledDialogBuilder(title)
            .setView(container)
            .setPositiveButton(tr("Import", "درون‌ریزی")) { _, _ -> importConfig(input.text.toString()) }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun importClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val value = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (value.isBlank()) toast(tr("Clipboard has no configuration text", "کلیپ‌بورد متن پیکربندی ندارد"))
        else showConfigTextDialog(value)
    }

    private fun handleSharedIntent(intent: Intent?) {
        if (coreBridge != null) {
            coreBridge?.onHostIntent(
                intent?.action,
                intent?.dataString,
                intent?.getStringExtra(Intent.EXTRA_TEXT),
            )
            return
        }
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val value = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        intent.action = null
        if (value.isNotBlank()) showConfigTextDialog(value)
    }

    private fun importQrImage(uri: Uri) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)
                        ?: error("Unable to decode QR image")
                }
            }.onSuccess(::importQrBitmap).onFailure(::showError)
        }
    }

    private fun importQrBitmap(bitmap: Bitmap) {
        runCatching {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        }.onSuccess(::handleDecodedQr)
            .onFailure { showError(IllegalArgumentException("No supported QR code was found", it)) }
    }

    private fun startQrScanner() {
        coreBridge?.let {
            it.onQrScanRequested()
            return
        }
        runCatching {
            IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt(tr("Point the camera at a QR code", "دوربین را روی کد QR بگیرید"))
                .setBeepEnabled(false)
                .setBarcodeImageEnabled(false)
                .setOrientationLocked(false)
                .initiateScan()
        }.onFailure(::showError)
    }

    fun acceptQrResult(rawValue: String) {
        handleDecodedQr(rawValue)
    }

    private fun handleDecodedQr(rawValue: String) {
        val value = rawValue.trim()
        if (value.isEmpty()) {
            toast(tr("The QR code is empty", "کد QR خالی است"))
            return
        }
        val uri = runCatching { java.net.URI(value) }.getOrNull()
        when {
            (uri?.scheme.equals("https", ignoreCase = true) ||
                uri?.scheme.equals("http", ignoreCase = true)) && !uri?.host.isNullOrBlank() ->
                importConfig(value)
            value.startsWith("{") || "://" in value -> importConfig(value)
            else -> showError(IllegalArgumentException(tr(
                "This QR code does not contain a supported subscription URL or configuration.",
                "این کد QR شامل نشانی اشتراک یا پیکربندی پشتیبانی‌شده نیست.",
            )))
        }
    }

    private fun importConfig(value: String) {
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onImportText(value)
            return
        }
        showError(IllegalStateException(coreUnavailable(
            "Configuration import belongs to Core and is not part of this UI reference package.",
            "درون‌ریزی پیکربندی مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
        )))
    }

    private fun importDocument(uri: Uri) {
        val bridge = coreBridge
        if (bridge == null) {
            showError(IllegalStateException(coreUnavailable(
                "Configuration import belongs to Core and is not part of this UI reference package.",
                "درون‌ریزی پیکربندی مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
            )))
            return
        }
        scope.launch {
            runCatching {
                com.toclient.ui.state.BoundedImportInput.read(
                    this@MainActivity, uri, com.toclient.ui.state.BoundedImportInput.PROFILE_BYTES)
            }.onSuccess { bridge.onImportBytes(it) }.onFailure(::showError)
        }
    }

    private fun showSubscriptionDialog(initialUrl: String = "") {
        val name = styledInput("", tr("My subscription", "اشتراک من"))
        val url = styledInput(initialUrl, "https://example.com/subscription")
        val box = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            add(label(tr("Name", "نام"), palette.textSecondary, 11f, Typeface.BOLD))
            add(name).margin(top = 7)
            add(label("HTTPS URL", palette.textSecondary, 11f, Typeface.BOLD).apply {
                setPadding(0, dp(14), 0, 0)
            })
            add(url).margin(top = 7)
        }
        styledDialogBuilder(tr("Add subscription", "افزودن اشتراک"))
            .setView(box)
            .setPositiveButton(tr("Save & refresh", "ذخیره و به‌روزرسانی")) { _, _ ->
                addSubscription(name.text.toString(), url.text.toString())
            }
            .setNeutralButton(tr("Scan QR code", "اسکن کد QR")) { _, _ -> startQrScanner() }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun addSubscription(name: String, url: String) {
        val normalizedUrl = url.trim()
        val parsedUrl = runCatching { java.net.URI(normalizedUrl) }.getOrNull()
        if (!parsedUrl?.scheme.equals("https", ignoreCase = true) || parsedUrl?.host.isNullOrBlank()) {
            showError(IllegalArgumentException(tr(
                "Enter a valid HTTPS subscription URL.",
                "یک نشانی معتبر HTTPS برای اشتراک وارد کنید.",
            )))
            return
        }
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onAddSubscription(name, normalizedUrl)
            return
        }
        showError(IllegalStateException(coreUnavailable(
            "Subscription fetch belongs to Core and is not part of this UI reference package.",
            "دریافت اشتراک مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
        )))
    }

    private fun subscriptionErrorMessage(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.toList()
        val message = chain.firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) }
            ?: tr("The subscription could not be validated.", "اعتبارسنجی اشتراک ممکن نشد.")
        return when {
            chain.any { it is java.net.SocketTimeoutException } ->
                tr("Subscription validation timed out. Check the URL or network and try again.",
                    "زمان اعتبارسنجی اشتراک تمام شد. نشانی یا شبکه را بررسی و دوباره تلاش کنید.")
            chain.any { it is java.net.UnknownHostException } ->
                tr("The subscription host could not be reached.",
                    "دسترسی به میزبان اشتراک ممکن نشد.")
            chain.any { it is javax.net.ssl.SSLException } ->
                tr("The subscription has an invalid or untrusted HTTPS certificate.",
                    "گواهی HTTPS اشتراک نامعتبر یا غیرقابل اعتماد است.")
            "no supported profiles" in message.lowercase() ->
                tr("The subscription contains no configurations supported by TO Client.",
                    "اشتراک هیچ پیکربندی پشتیبانی‌شده‌ای برای TO Client ندارد.")
            "empty" in message.lowercase() ->
                tr("The subscription is empty.", "اشتراک خالی است.")
            "http status" in message.lowercase() -> message
            else -> tr("Subscription validation failed: $message",
                "اعتبارسنجی اشتراک ناموفق بود: $message")
        }
    }

    private fun showSubscriptionActions(subscription: Subscription) {
        if (subscription.isManualGroup) {
            showGlassActions(subscription.name, tr("Manual group", "گروه دستی"), listOf(
                GlassAction(ToIcon.INFO, tr("Rename group", "تغییر نام گروه")) { showEditSubscription(subscription) },
                GlassAction(ToIcon.CLOSE, tr("Delete group and configurations", "حذف گروه و پیکربندی‌ها")) { confirmDeleteSubscription(subscription) },
            ))
            return
        }
        val actions = arrayOf(
            tr("Use this subscription", "استفاده از این اشتراک"),
            tr("Edit subscription", "ویرایش اشتراک"),
            if (subscription.enabled) tr("Pause updates", "توقف به‌روزرسانی")
            else tr("Enable updates", "فعال‌سازی به‌روزرسانی"),
            tr("Copy Subscription URL", "کپی نشانی اشتراک"),
            tr("Auto-update interval", "بازه به‌روزرسانی خودکار"),
            tr("Subscription QR code", "کد QR اشتراک"),
            tr("Delete subscription", "حذف اشتراک"),
        )
        styledDialogBuilder(subscription.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        selectSubscription(subscription.id)
                        navigateRoot(Screen.PROFILES)
                    }
                    1 -> showEditSubscription(subscription)
                    2 -> setSubscriptionEnabled(subscription, !subscription.enabled)
                    3 -> copySubscriptionUrl(subscription)
                    4 -> showSubscriptionIntervalPicker(subscription)
                    5 -> showSubscriptionQr(subscription)
                    6 -> confirmDeleteSubscription(subscription)
                }
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun showSubscriptionQr(subscription: Subscription) {
        val url = subscription.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (url == null) {
            showGlassFeedback(tr("No original subscription URL is stored.", "نشانی اصلی اشتراک ذخیره نشده است."), ToIcon.INFO)
            return
        }
        showTextQr(subscription.name + " · QR", url)
    }

    private fun subscriptionScheduleLabel(subscription: Subscription): String = when {
        !autoUpdateSubscriptions -> tr("Auto off", "خاموش")
        !subscription.enabled -> tr("Paused", "متوقف")
        subscription.userUpdateIntervalHours != null ->
            tr("Every ${subscription.userUpdateIntervalHours}h", "هر ${subscription.userUpdateIntervalHours} ساعت")
        else -> tr("Auto ${subscription.updateIntervalHours}h", "خودکار ${subscription.updateIntervalHours} ساعت")
    }

    private fun showSubscriptionIntervalPicker(subscription: Subscription) {
        val presets = listOf(1, 3, 6, 12, 24)
        val options = buildList {
            add(tr("Off (pause updates)", "خاموش (توقف خودکار)"))
            add(tr("Default (${subscriptionUpdateIntervalHours}h / provider)", "پیش‌فرض (${subscriptionUpdateIntervalHours} ساعت / ارائه‌دهنده)"))
            presets.forEach { hours ->
                add(tr("Every $hours ${if (hours == 1) "hour" else "hours"}", "هر $hours ساعت"))
            }
            add(tr("Custom hours…", "ساعت دلخواه…"))
        }
        val selectedIndex = when {
            !subscription.enabled || !autoUpdateSubscriptions -> 0
            subscription.userUpdateIntervalHours == null -> 1
            subscription.userUpdateIntervalHours in presets -> 2 + presets.indexOf(subscription.userUpdateIntervalHours)
            else -> options.lastIndex
        }
        styledDialogBuilder(tr("Auto-update interval", "بازه به‌روزرسانی خودکار"))
            .setSingleChoiceItems(options.toTypedArray(), selectedIndex) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> setSubscriptionEnabled(subscription, false)
                    1 -> applySubscriptionInterval(subscription, null)
                    in 2 until (2 + presets.size) -> applySubscriptionInterval(subscription, presets[which - 2])
                    else -> showCustomSubscriptionIntervalDialog(subscription)
                }
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun applySubscriptionInterval(subscription: Subscription, hours: Int?) {
        val address = subscription.sourceUrl?.trim().orEmpty()
        if (address.isEmpty()) {
            showError(IllegalArgumentException(tr("Subscription URL is missing", "نشانی اشتراک موجود نیست")))
            return
        }
        if (!autoUpdateSubscriptions) {
            coreBridge?.onSubscriptionSchedule(true, subscriptionUpdateIntervalHours.coerceIn(1, 168))
        }
        if (!subscription.enabled) {
            coreBridge?.onSetSubscriptionEnabled(subscription.id, true)
        }
        coreBridge?.onEditSubscription(subscription.id, subscription.name, address, subscription.userAgent, hours)
        showGlassFeedback(
            hours?.let { tr("Auto-update: every ${it}h", "به‌روزرسانی خودکار: هر $it ساعت") }
                ?: tr("Auto-update: default", "به‌روزرسانی خودکار: پیش‌فرض"),
            ToIcon.SUBSCRIPTION,
        )
    }

    private fun showCustomSubscriptionIntervalDialog(subscription: Subscription) {
        val current = (subscription.userUpdateIntervalHours ?: subscription.updateIntervalHours).toString()
        val input = styledInput(current, "1–168").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val dialog = styledDialogBuilder(tr("Custom update interval", "بازه به‌روزرسانی دلخواه"))
            .setView(vertical().apply {
                setPadding(dp(20), dp(8), dp(20), dp(12))
                formField(this, tr("Hours (1–168)", "ساعت (۱ تا ۱۶۸)"), input)
            })
            .setPositiveButton(tr("Save", "ذخیره"), null)
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val hours = input.text.toString().trim().toIntOrNull()
            if (hours == null || hours !in 1..168) {
                showError(IllegalArgumentException(tr("Interval must be 1–168 hours", "فاصله باید ۱ تا ۱۶۸ ساعت باشد")))
            } else {
                dialog.dismiss()
                applySubscriptionInterval(subscription, hours)
            }
        }
    }

    private fun showEditSubscription(subscription: Subscription) {
        val name = styledInput(subscription.name, subscription.name)
        val url = styledInput(subscription.sourceUrl.orEmpty(), "https://example.com/subscription")
        val ua = styledInput(subscription.userAgent.orEmpty(), tr("Default User-Agent", "عامل کاربر پیش‌فرض"))
        val interval = styledInput(subscription.userUpdateIntervalHours?.toString().orEmpty(),
            tr("Provider/global · ${subscription.updateIntervalHours} h", "ارائه‌دهنده/سراسری · ${subscription.updateIntervalHours} ساعت"))
            .apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val box = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), dp(16))
            formField(this, tr("Name", "نام"), name)
            if (!subscription.isManualGroup) {
                formField(this, tr("Subscription URL", "نشانی اشتراک"), url)
                formField(this, "User-Agent", ua)
                add(compactAction(tr("Choose User-Agent", "انتخاب عامل کاربر")) {
                    val choices = listOf(tr("Default", "پیش‌فرض")) + subscriptionUserAgentPresets.keys
                    styledDialogBuilder("User-Agent").setItems(choices.toTypedArray()) { _, index ->
                        ua.setText(if (index == 0) "" else subscriptionUserAgentPresets.values.elementAt(index - 1))
                    }.setNegativeButton(tr("Cancel", "لغو"), null).show()
                }.apply { minimumHeight = dp(44) }).margin(top = 8)
                formField(this, tr("Update interval (1–168 hours; blank = provider/global)", "فاصله به‌روزرسانی (۱ تا ۱۶۸ ساعت؛ خالی = ارائه‌دهنده/سراسری)"), interval)
                add(label(tr("Saving does not refresh or change paused state.", "ذخیره باعث به‌روزرسانی یا تغییر وضعیت توقف نمی‌شود."), palette.muted, 11f))
            }
        }
        val dialog = styledDialogBuilder(if (subscription.isManualGroup) tr("Rename group", "تغییر نام گروه") else tr("Edit subscription", "ویرایش اشتراک"))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(tr("Save", "ذخیره"), null)
            .setNegativeButton(tr("Cancel", "لغو"), null).create()
        // Keep ToAlertDialogBuilder's on-show theme hook intact.
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching {
                val value = name.text.toString().trim()
                require(value.isNotEmpty()) { tr("Name is required", "نام الزامی است") }
                if (subscription.isManualGroup) coreBridge?.onRenameSubscription(subscription.id, value.take(120))
                else {
                    val address = url.text.toString().trim()
                    val parsed = runCatching { java.net.URI(address) }.getOrNull()
                    require(parsed?.scheme?.lowercase() in listOf("https", "http") && !parsed?.host.isNullOrBlank()) {
                        tr("Enter a valid HTTP(S) subscription URL.", "نشانی معتبر HTTP(S) وارد کنید.")
                    }
                    val text = interval.text.toString().trim()
                    val hours = if (text.isEmpty()) null else text.toIntOrNull()
                    require(text.isEmpty() || (hours != null && hours in 1..168)) { tr("Interval must be 1–168 hours", "فاصله باید ۱ تا ۱۶۸ ساعت باشد") }
                    val agent = ua.text.toString().trim().takeIf { it.isNotEmpty() }
                    require(agent?.any { it == '\r' || it == '\n' } != true) { tr("User-Agent cannot contain line breaks", "عامل کاربر نباید خط جدید داشته باشد") }
                    coreBridge?.onEditSubscription(subscription.id, value.take(120), address, agent, hours)
                }
            }.onSuccess { dialog.dismiss() }.onFailure(::showError)
        }
    }

    private fun showSubscriptionSchedule() {
        val enabled = checkRow(tr("Automatic scheduled refresh", "به‌روزرسانی زمان‌بندی‌شده خودکار"), autoUpdateSubscriptions)
        val interval = styledInput(subscriptionUpdateIntervalHours.toString(), "12")
            .apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val dialog = styledDialogBuilder(tr("Automatic refresh", "به‌روزرسانی خودکار"))
            .setView(vertical().apply {
                setPadding(dp(20), dp(8), dp(20), dp(16))
                add(enabled)
                formField(this, tr("Default interval (1–168 hours)", "فاصله پیش‌فرض (۱ تا ۱۶۸ ساعت)"), interval)
                add(label(tr("Per-source overrides take priority. Paused sources and manual groups are excluded. Android may defer background jobs.",
                    "تنظیم هر منبع اولویت دارد. منابع متوقف و گروه‌های دستی به‌روز نمی‌شوند. اندروید ممکن است اجرای پس‌زمینه را به تأخیر بیندازد."), palette.muted, 11f))
            }).setPositiveButton(tr("Save", "ذخیره"), null).setNegativeButton(tr("Cancel", "لغو"), null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val hours = interval.text.toString().toIntOrNull()
            if (hours == null || hours !in 1..168) showError(IllegalArgumentException(tr("Interval must be 1–168 hours", "فاصله باید ۱ تا ۱۶۸ ساعت باشد")))
            else { coreBridge?.onSubscriptionSchedule(enabled.isChecked, hours); dialog.dismiss() }
        }
    }

    private fun setSubscriptionEnabled(subscription: Subscription, enabled: Boolean) {
        coreBridge?.onSetSubscriptionEnabled(subscription.id, enabled)
    }

    private fun refreshSubscription(subscription: Subscription) {
        if (latencyTesting) {
            showGlassFeedback(tr("Finish or cancel the ping test first", "اول تست پینگ را تمام یا لغو کنید"), ToIcon.INFO)
            return
        }
        if (subscription.id.value in updatingSources) return
        showGlassFeedback(
            tr("Refreshing subscription…", "در حال به‌روزرسانی اشتراک…"),
            ToIcon.SUBSCRIPTION,
        )
        val bridge = coreBridge
        if (bridge != null) {
            updatingSources.add(subscription.id.value)
            bridge.onRefreshSubscription(subscription.id)
            return
        }
        showError(IllegalStateException(coreUnavailable(
            "Subscription fetch belongs to Core and is not part of this UI reference package.",
            "دریافت اشتراک مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
        )))
    }

    private fun importResultMessage(result: SubscriptionUpdateResult): String =
        if (result.changed) {
            "${result.importedProfiles.size} ${tr("profiles imported", "پروفایل درون‌ریزی شد")}"
        } else tr("Subscription is already current", "اشتراک به‌روز است")

    private fun showRenameProfile(profile: VpnProfile) {
        val input = styledInput(profile.name, profile.name)
        styledDialogBuilder(tr("Rename profile", "تغییر نام پروفایل"))
            .setView(vertical().apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                add(input)
            })
            .setPositiveButton(tr("Save", "ذخیره")) { _, _ ->
                runCatching { profile.copy(name = input.text.toString().trim()) }
                    .onSuccess {
                        updateProfile(it) {
                            toast(tr("Profile renamed", "نام پروفایل تغییر کرد"))
                        }
                    }.onFailure(::showError)
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun copyProfile(profile: VpnProfile) {
        val value = realPayload(profile)
        if (value.isBlank()) return
        getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText("TO Client profile", value),
        )
        toast(tr("Configuration copied", "پیکربندی کپی شد"))
    }

    private fun showXrayJsonEditor(profile: VpnProfile) {
        scope.launch {
            runCatching {
                realPayload(profile)
            }.onSuccess { currentJson ->
                val input = styledInput(currentJson, "{ \"outbounds\": […] }").apply {
                    minLines = 12
                    maxLines = 22
                    gravity = Gravity.TOP or Gravity.START
                    typeface = Typeface.MONOSPACE
                    textDirection = View.TEXT_DIRECTION_LTR
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    inputType = InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                val container = vertical().apply {
                    setPadding(dp(18), dp(6), dp(18), 0)
                    add(label(
                        tr(
                            "The JSON is validated with the existing Xray planner before it is saved.",
                            "JSON پیش از ذخیره با برنامه‌ریز فعلی Xray اعتبارسنجی می‌شود.",
                        ),
                        palette.textSecondary,
                        11f,
                    ))
                    add(input).margin(top = 10)
                }
                val dialog = styledDialogBuilder(tr("Xray JSON", "JSON ایکس‌ری"))
                    .setView(container)
                    .setPositiveButton(tr("Validate & save", "اعتبارسنجی و ذخیره"), null)
                    .setNegativeButton(tr("Cancel", "لغو"), null)
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val candidate = input.text.toString().trim()
                        if (candidate.isEmpty()) {
                            input.error = tr("Configuration JSON cannot be empty", "JSON پیکربندی نمی‌تواند خالی باشد")
                            return@setOnClickListener
                        }
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                        val bridge = coreBridge
                        if (bridge != null) {
                            bridge.onSaveDisplayConfig(profile.id, candidate)
                            dialog.dismiss()
                            return@setOnClickListener
                        }
                        displayConfig[profile.id.value] = candidate
                        dialog.dismiss()
                        toast(tr(
                            "Configuration saved. Reconnect to apply it.",
                            "پیکربندی ذخیره شد. برای اعمال دوباره متصل شوید.",
                        ))
                    }
                }
                dialog.show()
            }.onFailure(::showError)
        }
    }

    private fun shareProfile(profile: VpnProfile) {
        val value = realPayload(profile)
        if (value.isBlank()) return
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, value)
            },
            tr("Share configuration", "اشتراک‌گذاری پیکربندی"),
        ))
    }

    private fun originalUriOf(profile: VpnProfile): String? =
        profile.originalUri?.trim()?.takeIf { it.isNotEmpty() && "://" in it && !it.trimStart().startsWith("{") }

    private fun copyOriginalUri(profile: VpnProfile) {
        val uri = originalUriOf(profile)
        if (uri == null) {
            showGlassFeedback(tr(
                "No original configuration URI is stored. JSON export is still available.",
                "URI اصلی پیکربندی ذخیره نشده است. خروجی JSON همچنان موجود است.",
            ), ToIcon.INFO)
            return
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TO Client URI", uri))
        showGlassFeedback(tr("Original URI copied", "URI اصلی کپی شد"), ToIcon.CHECK)
    }

    private fun shareOriginalUri(profile: VpnProfile) {
        val uri = originalUriOf(profile)
        if (uri == null) {
            showGlassFeedback(tr(
                "No original configuration URI is stored. An original link was not invented.",
                "URI اصلی پیکربندی ذخیره نشده است. لینک اصلی ساخته نشد.",
            ), ToIcon.INFO)
            return
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, uri)
        }, tr("Share original URI", "اشتراک URI اصلی")))
    }

    private fun copySubscriptionUrl(subscription: Subscription) {
        val url = subscription.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (url == null) {
            showGlassFeedback(tr("No original subscription URL is stored.", "نشانی اصلی اشتراک ذخیره نشده است."), ToIcon.INFO)
            return
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TO Client subscription", url))
        showGlassFeedback(tr("Subscription URL copied", "نشانی اشتراک کپی شد"), ToIcon.CHECK)
    }

    private fun compactJsonQrPayload(value: String): String = runCatching {
        // Validate only; retain every token, duplicate key, number and string escape verbatim.
        val originalReader = org.json.JSONTokener(value)
        val original = originalReader.nextValue()
        require((original is org.json.JSONObject || original is org.json.JSONArray) && originalReader.nextClean() == '\u0000')
        val candidate = buildString(value.length) {
            var inString = false
            var escaped = false
            for (character in value) {
                if (inString) {
                    append(character)
                    if (escaped) escaped = false
                    else if (character == '\\') escaped = true
                    else if (character == '"') inString = false
                } else if (character == '"') {
                    append(character)
                    inString = true
                } else if (character !in " \t\r\n") {
                    append(character)
                }
            }
        }
        val compactReader = org.json.JSONTokener(candidate)
        val compact = compactReader.nextValue()
        require(compactReader.nextClean() == '\u0000' && original.toString() == compact.toString())
        candidate
    }.getOrDefault(value)

    private fun showProfileQr(profile: VpnProfile) {
        val value = realPayload(profile)
        if (value.isBlank()) return
        showTextQr(profile.name + " · JSON", compactJsonQrPayload(value),
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.QR_MASK_PATTERN to 5))
    }

    private fun showTextQr(title: String, value: String,
        encodingHints: Map<EncodeHintType, Any> = mapOf(EncodeHintType.MARGIN to 2),
    ) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.Default) {
                    val matrix = QRCodeWriter().encode(
                        value,
                        BarcodeFormat.QR_CODE,
                        720,
                        720,
                        encodingHints,
                    )
                    Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
                        val pixels = IntArray(matrix.width * matrix.height) { index ->
                            if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
                        }
                        setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
                    }
                }
            }.onSuccess { bitmap ->
                styledDialogBuilder(title)
                    .setView(ImageView(this@MainActivity).apply {
                        setImageBitmap(bitmap)
                        adjustViewBounds = true
                        setPadding(dp(18), dp(12), dp(18), 0)
                        contentDescription = tr("Configuration QR code", "کد QR پیکربندی")
                    })
                    .setPositiveButton(tr("Done", "تمام"), null)
                    .show()
            }.onFailure {
                showError(IllegalArgumentException(tr(
                    "This configuration is too large for a QR code. Use Copy or Share instead.",
                    "این پیکربندی برای کد QR بیش از حد بزرگ است. از کپی یا اشتراک‌گذاری استفاده کنید.",
                ), it))
            }
        }
    }

    private fun confirmDeleteProfile(profile: VpnProfile) {
        styledDialogBuilder(tr("Delete profile?", "پروفایل حذف شود؟"))
            .setMessage(tr(
                "The encrypted configuration will also be removed.",
                "پیکربندی رمزگذاری‌شده نیز حذف خواهد شد.",
            ))
            .setPositiveButton(tr("Delete", "حذف")) { _, _ ->
                profiles = profiles.filterNot { it.id == profile.id }
                displayConfig.remove(profile.id.value)
                coreBridge?.onProfileDeleted(profile.id)
                if (selectedProfileId == profile.id) selectedProfileId = null
                reloadData { navigateRoot(Screen.PROFILES) }
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun confirmDeleteSubscription(subscription: Subscription) {
        styledDialogBuilder(if (subscription.isManualGroup) tr("Delete group?", "گروه حذف شود؟") else tr("Delete subscription?", "اشتراک حذف شود؟"))
            .setMessage(tr(
                if (subscription.isManualGroup) "Configurations in this group will also be removed." else "Profiles originating from this subscription will also be removed.",
                if (subscription.isManualGroup) "پیکربندی‌های این گروه نیز حذف می‌شوند." else "پروفایل‌های این اشتراک نیز حذف می‌شوند.",
            ))
            .setPositiveButton(tr("Delete", "حذف")) { _, _ ->
                profiles = profiles.filterNot {
                    (it.source as? ProfileSource.Subscription)?.subscriptionId == subscription.id.value
                }
                subscriptions = subscriptions.filterNot { it.id == subscription.id }
                coreBridge?.onSubscriptionDeleted(subscription.id)
                expandedSubscriptionIds.remove(subscription.id)
                if (selectedSubscriptionId == subscription.id) {
                    selectedSubscriptionId = null
                    selectedProfileId = null
                }
                reloadData()
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun showAddRule(profile: VpnProfile) {
        showRuleEditor(profile, null, -1)
    }

    private fun showRuleEditor(profile: VpnProfile, current: RoutingRule?, index: Int) {
        val remarks = styledInput(current?.remarks.orEmpty(), tr("Optional name", "نام اختیاری"))
        val values = styledInput(
            (current?.domains.orEmpty() + current?.cidrs.orEmpty() + current?.geoMatchers.orEmpty())
                .joinToString("\n"),
            "example.com / 203.0.113.0/24 / geoip:private",
        ).apply { minLines = 3 }
        val port = styledInput(current?.port.orEmpty(), "80,443,1000-2000")
        val network = styledInput(current?.network.orEmpty(), "tcp / udp / tcp,udp")
        val protocols = styledInput(current?.protocols?.joinToString(",").orEmpty(), "bittorrent,http,tls")
        val actions = arrayOf("PROXY", "DIRECT", "BLOCK")
        var selected = current?.action?.ordinal ?: 0
        fun networkType(label: String, value: String) = CheckBox(this).apply {
            text = label
            setTextColor(palette.text)
            isChecked = value in current?.networkTypes.orEmpty()
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
            tag = value
        }
        val enabled = CheckBox(this).apply {
            text = tr("Enabled", "فعال")
            setTextColor(palette.text)
            isChecked = current?.enabled ?: true
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
        }
        val networkTypes = listOf(
            networkType(tr("Wi-Fi", "وای‌فای"), "wifi"),
            networkType(tr("Cellular", "شبکه همراه"), "cellular"),
            networkType(tr("Ethernet", "اترنت"), "ethernet"),
            networkType(tr("Other networks", "سایر شبکه‌ها"), "other"),
        )
        val box = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            add(label(
                tr(
                    "One matcher per line. Geo matchers use geoip: or geosite:.",
                    "هر تطبیق در یک خط. تطبیق جغرافیایی با geoip: یا geosite:.",
                ),
                palette.textSecondary,
                12f,
            ))
            add(remarks).margin(top = 10)
            add(values).margin(top = 8)
            add(port).margin(top = 8)
            add(network).margin(top = 8)
            add(protocols).margin(top = 8)
            add(enabled).margin(top = 8)
            networkTypes.forEach { add(it) }
        }
        styledDialogBuilder(if (current == null) {
            tr("Add routing rule", "افزودن قانون مسیریابی")
        } else tr("Edit routing rule", "ویرایش قانون مسیریابی"))
            .setView(box)
            .setSingleChoiceItems(actions, selected) { _, which -> selected = which }
            .setPositiveButton(if (current == null) tr("Add", "افزودن") else tr("Save", "ذخیره")) { _, _ ->
                val matchers = values.text.toString().lineSequence().map(String::trim)
                    .filter(String::isNotEmpty).distinct().toList()
                val protocolValues = protocols.text.toString().split(',', '\n')
                    .map(String::trim).filter(String::isNotEmpty).distinct()
                val chosenNetworkTypes = networkTypes.filter(CheckBox::isChecked).map { it.tag.toString() }
                if (matchers.isEmpty() && port.text.isBlank() && network.text.isBlank() &&
                    protocolValues.isEmpty() && chosenNetworkTypes.isEmpty()
                ) {
                    showGlassFeedback(
                        tr("Enter at least one matcher", "حداقل یک تطبیق وارد کنید"),
                        ToIcon.ROUTE,
                    )
                } else runCatching {
                    val geo = matchers.filter {
                        it.startsWith("geoip:", true) || it.startsWith("geosite:", true) ||
                            it.equals("geoprivate", true)
                    }.map { if (it.equals("geoprivate", true)) "geoip:private" else it }
                    val rawIps = matchers.filterNot(geo::contains).filter {
                        '/' in it || it.matches(Regex("[0-9A-Fa-f:.]+"))
                    }
                    val cidrs = rawIps.map { if ('/' in it) it else "$it/${if (':' in it) 128 else 32}" }
                    val domains = matchers - geo.toSet() - rawIps.toSet()
                    val rule = RoutingRule(
                        action = RoutingAction.valueOf(actions[selected]),
                        domains = domains,
                        cidrs = cidrs,
                        geoMatchers = geo,
                        remarks = remarks.text.toString().trim(),
                        port = port.text.toString().trim(),
                        network = network.text.toString().trim().lowercase(Locale.ROOT),
                        protocols = protocolValues,
                        networkTypes = chosenNetworkTypes,
                        enabled = enabled.isChecked,
                        locked = current?.locked ?: false,
                        id = current?.id,
                    )
                    val updated = profile.routing.rules.toMutableList()
                    if (index in updated.indices) updated[index] = rule else updated += rule
                    profile.copy(routing = profile.routing.copy(rules = updated))
                }.onSuccess {
                    updateProfile(it) {
                        showGlassFeedback(
                            if (current == null) tr("Routing rule added", "قانون مسیریابی افزوده شد")
                            else tr("Routing rule saved", "قانون مسیریابی ذخیره شد"),
                            ToIcon.ROUTE,
                        )
                    }
                }.onFailure(::showError)
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun showRoutingPresets(profile: VpnProfile) {
        showGlassActions(
            tr("Routing presets", "الگوهای مسیریابی"),
            tr("Presets are appended; existing and locked rules are preserved.",
                "الگوها افزوده می‌شوند؛ قوانین موجود و قفل‌شده حفظ می‌شوند."),
            listOf(
                GlassAction(ToIcon.ROUTE, tr("Bypass private networks", "عبور مستقیم شبکه‌های خصوصی")) {
                    val rule = RoutingRule(RoutingAction.DIRECT, geoMatchers = listOf("geoip:private"),
                        remarks = tr("Private networks", "شبکه‌های خصوصی"))
                    updateProfile(profile.copy(routing = profile.routing.copy(rules = profile.routing.rules + rule)))
                },
                GlassAction(ToIcon.ROUTE, tr("Block ads", "مسدودسازی تبلیغات")) {
                    val rule = RoutingRule(RoutingAction.BLOCK, geoMatchers = listOf("geosite:category-ads-all"),
                        remarks = tr("Advertising", "تبلیغات"))
                    updateProfile(profile.copy(routing = profile.routing.copy(rules = profile.routing.rules + rule)))
                },
                GlassAction(ToIcon.ROUTE, tr("Block BitTorrent", "مسدودسازی بیت‌تورنت")) {
                    val rule = RoutingRule(RoutingAction.BLOCK, protocols = listOf("bittorrent"),
                        remarks = "BitTorrent")
                    updateProfile(profile.copy(routing = profile.routing.copy(rules = profile.routing.rules + rule)))
                },
            ),
        )
    }

    private fun updateProfile(profile: VpnProfile, success: (() -> Unit)? = null) {
        scope.launch {
            runCatching { UiFormChecks.validate(profile) }
                .onSuccess {
                    profiles = profiles.map { if (it.id == profile.id) profile else it }
                    coreBridge?.onProfileUpdated(profile)
                    reloadData { success?.invoke() }
                }
                .onFailure(::showError)
        }
    }

    private fun probeSortMillis(profile: VpnProfile): Long? {
        val kind = probeStore.activeKind ?: return profile.latencyMillis?.takeIf {
            profile.latencyStatus == LatencyTestStatus.SUCCESS
        }
        val result = probeStore.result(profile.id.value, kind)
        return if (result.status == ProbeStatus.SUCCESS) result.millis else null
    }

    private fun probeText(kind: ProbeKind, result: ProbeResult, short: Boolean): String {
        val fullName = when (kind) {
            ProbeKind.ICMP -> tr("Real Ping (ICMP)", "پینگ واقعی (ICMP)")
            ProbeKind.TCP -> tr("TCP Ping", "پینگ TCP")
            ProbeKind.CORE -> tr("Core/HTTPS Delay", "تأخیر هسته/HTTPS")
        }
        val value = when (result.status) {
            ProbeStatus.NOT_TESTED -> tr("Not tested", "آزمایش‌نشده")
            ProbeStatus.SUCCESS -> "${result.millis} ms"
            ProbeStatus.TIMEOUT -> tr("Timeout", "پایان زمان")
            ProbeStatus.UNAVAILABLE -> tr("Unavailable", "در دسترس نیست")
            ProbeStatus.INVALID -> tr("Invalid target", "مقصد نامعتبر")
            ProbeStatus.FAILED -> tr("Failed", "ناموفق")
        }
        return if (short) value else "$fullName: $value"
    }

    private data class GlassAction(
        val icon: ToIcon,
        val title: String,
        val detail: String? = null,
        val action: () -> Unit,
    )

    private fun showGlassActions(title: String, message: String?, actions: List<GlassAction>) {
        lateinit var dialog: AlertDialog
        val body = vertical().apply {
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(14), dp(4), dp(14), dp(8))
            if (!message.isNullOrBlank()) {
                add(label(message, palette.textSecondary, 12f).apply {
                    setPadding(dp(4), 0, dp(4), dp(8))
                })
            }
            actions.forEachIndexed { index, item ->
                if (index > 0) addView(divider())
                add(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    minimumHeight = dp(52)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    isClickable = true
                    isFocusable = true
                    installPressFeedback()
                    contentDescription = item.title
                    add(ToIconView(this@MainActivity, item.icon, palette.primary), dp(18), dp(18))
                    add(vertical().apply {
                        setPaddingRelative(dp(10), 0, 0, 0)
                        add(label(item.title, palette.text, 13f, Typeface.BOLD))
                        item.detail?.let {
                            add(label(it, palette.muted, 11f).apply { setPadding(0, dp(2), 0, 0) })
                        }
                    }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        dialog.dismiss()
                        item.action()
                    }
                })
            }
        }
        dialog = styledDialogBuilder(title)
            .setView(body)
            .setNegativeButton(tr("Close", "بستن"), null)
            .create()
        dialog.show()
    }

    private fun showProfileManagement() {
        val scope = profilesFor(selectedSubscriptionId).filter { !it.id.value.startsWith("auto:") }.map { it.id }
        showGlassActions(tr("Manage configurations", "مدیریت پیکربندی‌ها"),
            tr("Cleanup applies only to the current source. Invalid includes stored failed tests. Locked profiles are kept by cleanup.",
                "پاک‌سازی فقط برای منبع فعلی است. نامعتبر شامل تست ناموفق ذخیره‌شده است. پیکربندی‌های قفل‌شده در پاک‌سازی حفظ می‌شوند."), buildList {
                add(GlassAction(ToIcon.PLUS, tr("Create manual group", "ساخت گروه دستی")) { showCreateGroup() })
                selectedSubscription()?.takeIf { it.isManualGroup }?.let { group ->
                    add(GlassAction(ToIcon.INFO, tr("Rename group", "تغییر نام گروه")) { showEditSubscription(group) })
                }
                if (scope.isNotEmpty()) {
                    add(GlassAction(ToIcon.CHECK, tr("Select multiple", "انتخاب چندتایی")) { bulkSelection.enter(); render() })
                    add(GlassAction(ToIcon.CLOSE, tr("Remove duplicates", "حذف تکراری‌ها")) { confirmCleanup(scope, true) })
                    add(GlassAction(ToIcon.CLOSE, tr("Remove invalid / failed", "حذف نامعتبر / ناموفق")) { confirmCleanup(scope, false) })
                    add(GlassAction(ToIcon.ROUTE, tr("Save order by stored tests (all sources)", "ذخیره ترتیب بر اساس تست ذخیره‌شده (همه منابع)")) {
                        setConfigurationSort(ConfigurationSort.DEFAULT); coreBridge?.onSortByTestResults()
                    })
                }
            })
    }

    private fun showCreateGroup() {
        val name = styledInput("", tr("Group name", "نام گروه"))
        val dialog = styledDialogBuilder(tr("Create manual group", "ساخت گروه دستی"))
            .setView(vertical().apply { setPadding(dp(20), dp(8), dp(20), dp(16)); add(name) })
            .setPositiveButton(tr("Create", "ساخت"), null).setNegativeButton(tr("Cancel", "لغو"), null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = name.text.toString().trim()
            if (value.isEmpty()) showError(IllegalArgumentException(tr("Name is required", "نام الزامی است")))
            else { coreBridge?.onCreateGroup(value.take(120)); dialog.dismiss() }
        }
    }

    private fun showMoveProfiles(ids: List<ProfileId>) {
        val groups = subscriptions.filter { it.isManualGroup }
        val labels = listOf(tr("Local configurations", "پیکربندی‌های محلی")) + groups.map { it.name }
        styledDialogBuilder(tr("Move to group", "انتقال به گروه"))
            .setItems(labels.toTypedArray()) { _, index ->
                coreBridge?.onMoveProfiles(ids, if (index == 0) null else groups[index - 1].id)
                bulkSelection.exit()
            }.setNeutralButton(tr("Create group", "ساخت گروه")) { _, _ -> showCreateGroup() }
            .setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun showReorderProfile(profile: VpnProfile) {
        val sourceId = (profile.source as? ProfileSource.Subscription)?.subscriptionId?.let(::SubscriptionId)
        val rows = profilesFor(sourceId).filter { !it.id.value.startsWith("auto:") }
        val index = rows.indexOfFirst { it.id == profile.id }
        if (index < 0) return
        styledDialogBuilder(tr("Move configuration", "جابه‌جایی پیکربندی"))
            .setItems(rows.mapIndexed { i, p -> "${i + 1}. ${p.name}" }.toTypedArray()) { _, target ->
                val order = rows.map { it.id }.toMutableList()
                order.add(target, order.removeAt(index))
                setConfigurationSort(ConfigurationSort.DEFAULT)
                coreBridge?.onReorderProfiles(order)
            }.setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun showBulkActions() {
        val ids = bulkSelection.ids.map(::ProfileId)
        if (ids.isEmpty()) { toast(tr("Select configurations first", "ابتدا پیکربندی‌ها را انتخاب کنید")); return }
        showGlassActions(tr("${ids.size} selected", "${ids.size} انتخاب"), "", listOf(
            GlassAction(ToIcon.ROUTE, tr("Move to group", "انتقال به گروه")) { showMoveProfiles(ids) },
            GlassAction(ToIcon.CLOSE, tr("Delete selected", "حذف انتخاب‌شده‌ها")) {
                styledDialogBuilder(tr("Delete ${ids.size} configurations?", "حذف ${ids.size} پیکربندی؟"))
                    .setPositiveButton(tr("Delete", "حذف")) { _, _ -> coreBridge?.onBulkDelete(ids); bulkSelection.exit() }
                    .setNegativeButton(tr("Cancel", "لغو"), null).show()
            },
        ))
    }

    private fun confirmCleanup(ids: List<ProfileId>, duplicates: Boolean) {
        styledDialogBuilder(if (duplicates) tr("Remove duplicates?", "حذف تکراری‌ها؟") else tr("Remove invalid and failed configurations?", "حذف پیکربندی‌های نامعتبر و ناموفق؟"))
            .setMessage(tr("Only this source is affected. This cannot be undone.", "فقط این منبع تغییر می‌کند. این عملیات قابل برگشت نیست."))
            .setPositiveButton(tr("Remove", "حذف")) { _, _ -> coreBridge?.onCleanupProfiles(ids, duplicates) }
            .setNegativeButton(tr("Cancel", "لغو"), null).show()
    }

    private fun showConfigurationActions(profile: VpnProfile) {
        val connected = isProfileConnected(profile.id)
        val results = ProbeKind.entries.joinToString("\n") { kind ->
            probeText(kind, probeStore.result(profile.id.value, kind), short = false)
        }
        showGlassActions(
            profile.name,
            listOfNotNull(profile.endpointLabel, results).joinToString("\n"),
            buildList {
                GlassAction(
                    ToIcon.CHECK,
                    if (connected) tr("Disconnect", "قطع اتصال") else tr("Connect", "اتصال"),
                ) {
                    if (connected) {
                        disconnectRequested()
                    } else {
                        if (profile.id != selectedProfileId) selectProfile(profile)
                        connectProfile(profile.id)
                    }
                }.also(::add)
                add(GlassAction(ToIcon.ROUTE, tr("Details", "جزئیات")) {
                    selectProfile(profile)
                    navigate(Screen.PROFILE_DETAIL)
                })
                add(GlassAction(ToIcon.BACKUP, tr("Share", "اشتراک‌گذاری")) { showShareChoices(profile) })
                add(GlassAction(ToIcon.BACKUP, tr("Copy", "کپی")) { copyProfile(profile) })
                add(GlassAction(ToIcon.INFO, tr("QR code", "کد QR")) { showQrChoices(profile) })
                if (profile.canEditJson) {
                    add(GlassAction(ToIcon.INFO, tr("Edit JSON", "ویرایش JSON")) {
                        showXrayJsonEditor(profile)
                    })
                }
                if (profile.canEditTyped) {
                    add(GlassAction(ToIcon.INFO, tr("Edit configuration", "ویرایش پیکربندی")) {
                        openTypedProfileEditor(profile)
                    })
                }
                if (!profile.id.value.startsWith("auto:")) {
                    add(GlassAction(ToIcon.CHECK, tr("Select multiple", "انتخاب چندتایی")) { selectSubscription((profile.source as? ProfileSource.Subscription)?.subscriptionId?.let(::SubscriptionId)); bulkSelection.enter(profile.id.value); navigateRoot(Screen.PROFILES) })
                    add(GlassAction(ToIcon.ROUTE, tr("Move to group", "انتقال به گروه")) { showMoveProfiles(listOf(profile.id)) })
                    add(GlassAction(ToIcon.ROUTE, tr("Reorder", "تغییر ترتیب")) { showReorderProfile(profile) })
                }
                add(GlassAction(ToIcon.CLOSE, tr("Delete configuration", "حذف پیکربندی")) {
                    confirmDeleteProfile(profile)
                })
            },
        )
    }

    private fun openTypedProfileEditor(profile: VpnProfile) {
        startActivity(
            Intent().setClassName(packageName, "com.toclient.android.tools.EngineToolsActivity")
                .putExtra("edit_profile_id", profile.id.value),
        )
    }

    private fun openConnectionTool(destination: String) {
        startActivity(Intent().setClassName(packageName, "com.toclient.android.tools.EngineToolsActivity")
            .putExtra(ConnectionToolEntry.EXTRA, destination))
    }

    private fun showQrChoices(profile: VpnProfile) {
        val uri = originalUriOf(profile)
        showGlassActions(
            tr("QR code", "کد QR"),
            profile.name,
            buildList {
                if (uri != null) {
                    add(GlassAction(ToIcon.GLOBE, tr("Original URI", "URI اصلی")) {
                        showTextQr(profile.name + " · " + tr("Original URI", "URI اصلی"), uri)
                    })
                }
                add(GlassAction(ToIcon.INFO, tr("JSON", "JSON")) { showProfileQr(profile) })
            },
        )
    }

    private fun showShareChoices(profile: VpnProfile) {
        val uri = originalUriOf(profile)
        showGlassActions(
            tr("Share", "اشتراک‌گذاری"),
            if (uri == null) tr(
                "No original configuration URI is stored. JSON sharing is still available.",
                "URI اصلی پیکربندی ذخیره نشده است. اشتراک JSON همچنان موجود است.",
            ) else tr(
                "The original URI is shared unchanged.",
                "URI اصلی بدون تغییر اشتراک گذاشته می‌شود.",
            ),
            buildList {
                if (uri != null) {
                    add(GlassAction(ToIcon.GLOBE, tr("Share original URI", "اشتراک URI اصلی")) {
                        shareOriginalUri(profile)
                    })
                    add(GlassAction(ToIcon.CHECK, tr("Copy original URI", "کپی URI اصلی")) {
                        copyOriginalUri(profile)
                    })
                }
                add(GlassAction(ToIcon.BACKUP, tr("Share JSON", "اشتراک JSON")) { shareProfile(profile) })
                add(GlassAction(ToIcon.INFO, tr("Copy JSON", "کپی JSON")) { copyProfile(profile) })
                add(GlassAction(ToIcon.INFO, tr("QR code", "کد QR")) { showQrChoices(profile) })
            },
        )
    }

    private fun allowProfilePing(accepted: Boolean, proceed: () -> Unit): Boolean {
        if (connectionState is ConnectionState.Connected) {
            if (accepted) return true
            styledDialogBuilder(tr("Ping test while connected", "تست پینگ هنگام اتصال"))
                .setMessage(tr(
                    "Your VPN is connected and may affect the results. For a more accurate server latency test, disconnect first. You can continue without disconnecting.",
                    "اتصال وی‌پی‌ان فعال است و ممکن است روی نتیجه تأثیر بگذارد. برای سنجش دقیق‌تر تأخیر سرورها، ابتدا اتصال را قطع کنید. می‌توانید بدون قطع اتصال هم ادامه دهید."))
                .setPositiveButton(tr("Continue test", "ادامهٔ تست")) { _, _ -> proceed() }
                .setNegativeButton(tr("Cancel", "انصراف"), null).show()
            return false
        }
        if (connectionState !is ConnectionState.Idle && connectionState !is ConnectionState.Failed) {
            showGlassFeedback(tr("Wait until the connection settles", "تا پایان تغییر وضعیت اتصال صبر کنید"), ToIcon.INFO)
            return false
        }
        return true
    }

    private fun showPingTestChooser(candidates: List<VpnProfile>) {
        var selectFastest = false
        lateinit var dialog: AlertDialog
        val body = vertical().apply {
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(16), dp(6), dp(16), dp(4))
            add(label(tr(
                "Tests every configuration in this subscription.",
                "همه پیکربندی‌های این اشتراک آزمایش می‌شوند.",
            ), palette.textSecondary, 12f).apply { setPadding(dp(2), 0, dp(2), 0) })
            add(CheckBox(this@MainActivity).apply {
                text = tr("Select fastest", "انتخاب سریع‌ترین")
                setTextColor(palette.text)
                textSize = 13f
                buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
                setPaddingRelative(dp(4), dp(10), 0, dp(6))
                setOnCheckedChangeListener { _, checked -> selectFastest = checked }
            })
            listOf(
                Triple(ToIcon.ROUTE, ProbeKind.TCP, tr("TCP Ping", "پینگ TCP")),
                Triple(ToIcon.BOLT, ProbeKind.CORE, tr("Core/HTTPS Delay", "تأخیر هسته/HTTPS")),
            ).forEach { (icon, kind, title) ->
                add(probeChoiceRow(icon, title) {
                    dialog.dismiss()
                    startSubscriptionPing(candidates, kind, selectFastest)
                }).margin(top = 8)
            }
        }
        dialog = styledDialogBuilder(tr("Ping Test", "آزمایش پینگ"))
            .setView(body)
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .create()
        dialog.show()
    }

    private fun probeChoiceRow(icon: ToIcon, title: String, action: () -> Unit): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = roundedBackground(palette.glassStrong, dp(12).toFloat(), palette.lineStrong, dp(1))
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
            isFocusable = true
            installPressFeedback()
            contentDescription = title
            add(ToIconView(this@MainActivity, icon, palette.primary), dp(18), dp(18))
            add(label(title, palette.text, 13f, Typeface.BOLD).apply {
                setPaddingRelative(dp(10), 0, 0, 0)
            }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }

    private fun startSubscriptionPing(
        candidates: List<VpnProfile>,
        kind: ProbeKind,
        selectFastest: Boolean,
        acceptedConnectedWarning: Boolean = false,
    ) {
        if (latencyTesting) return
        val source = (candidates.firstOrNull { !it.id.value.startsWith("auto:") }?.source as? ProfileSource.Subscription)?.subscriptionId
        if (source != null && source in updatingSources) {
            afterUpdate = DeferredTest(source, kind, selectFastest)
            if (screen == Screen.PROFILES) render()
            showGlassFeedback(tr("Ping will start after the update", "پینگ بعد از به‌روزرسانی شروع می‌شود"), ToIcon.INFO)
            return
        }
        if (!allowProfilePing(acceptedConnectedWarning) {
                startSubscriptionPing(candidates, kind, selectFastest, true)
            }) return
        // A chooser/confirmation dialog can outlive a complete replacement of the list.
        val latest = if (source == null) candidates else profilesFor(SubscriptionId(source))
        val rows = latest.filterNot { it.id.value.startsWith("auto:") }.distinctBy { it.id }
        if (rows.isEmpty()) return
        if (coreInstaller != null && (coreBridge == null || !sessionReady)) {
            showGlassFeedback(tr("Secure core is still starting", "هسته امن هنوز در حال راه‌اندازی است"), ToIcon.INFO)
            return
        }
        probeBatchIds = rows.map { it.id.value }
        val generation = probeStore.begin(kind, probeBatchIds)
        latencySelectFastest = selectFastest
        latencyTesting = true
        latencyCancelRequested = false
        latencyTestCompleted = 0
        latencyTestTotal = rows.size
        latencyTestingProfileId = null
        render()
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onSubscriptionPing(rows.map { it.id }, kind.wire, generation, selectFastest)
            return
        }
        rows.forEach { profile ->
            probeStore.accept(profile.id.value, kind, generation, ProbeResult(ProbeStatus.UNAVAILABLE))
        }
        finishLatencyTest()
        showGlassFeedback(tr(
            "Ping is unavailable until the secure core is ready.",
            "پینگ تا آماده شدن هسته امن در دسترس نیست.",
        ), ToIcon.INFO)
    }

    private fun testAllLatencies(candidates: List<VpnProfile>, selectFastest: Boolean = false, acceptedConnectedWarning: Boolean = false) {
        if (!allowProfilePing(acceptedConnectedWarning) { testAllLatencies(candidates, selectFastest, true) }) return
        if (candidates.isEmpty() || latencyTesting) return
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onTestAllLatencies(candidates.map { it.id }, selectFastest)
            return
        }
        latencyTesting = true
        latencyTestCompleted = 0
        latencyTestTotal = candidates.size
        latencyCancelRequested = false
        render()
        latencyTestJob = scope.launch {
            var successful = 0
            var timedOut = 0
            var failed = 0
            for ((index, profile) in candidates.withIndex()) {
                if (latencyCancelRequested) break
                latencyTestingProfileId = profile.id
                if (screen == Screen.PROFILES) render()
                delay(280)
                val status = when (index % 5) {
                    1 -> LatencyTestStatus.TIMEOUT
                    3 -> LatencyTestStatus.FAILED
                    else -> LatencyTestStatus.SUCCESS
                }
                val updated = profile.copy(
                    latencyMillis = if (status == LatencyTestStatus.SUCCESS) 40L + index * 17 else profile.latencyMillis,
                    lastTestedMillis = System.currentTimeMillis(),
                    latencyStatus = status,
                    latencyError = when (status) {
                        LatencyTestStatus.TIMEOUT -> "Timed out after 15s"
                        LatencyTestStatus.FAILED -> "Preview test failed"
                        else -> null
                    },
                )
                when (updated.latencyStatus) {
                    LatencyTestStatus.SUCCESS -> successful++
                    LatencyTestStatus.TIMEOUT -> timedOut++
                    else -> failed++
                }
                profiles = profiles.map { if (it.id == updated.id) updated else it }
                latencyTestCompleted++
                if (screen == Screen.PROFILES) render()
            }
            if (selectFastest && !latencyCancelRequested) {
                val candidateIds = candidates.map { it.id }.toSet()
                val best = profiles.asSequence()
                    .filter { it.id in candidateIds }
                    .filter {
                        it.latencyStatus == LatencyTestStatus.SUCCESS &&
                            it.latencyMillis != null
                    }
                    .minByOrNull { it.latencyMillis ?: Long.MAX_VALUE }
                if (best != null) {
                    selectProfile(best)
                    toast(tr(
                        "Selected ${best.name} · ${best.latencyMillis} ms",
                        "${best.name} انتخاب شد · ${best.latencyMillis} میلی‌ثانیه",
                    ))
                } else {
                    toast(tr(
                        "No configuration returned a successful latency result.",
                        "هیچ پیکربندی نتیجه تأخیر موفقی نداشت.",
                    ))
                }
            } else {
                toast(tr(
                    "$successful succeeded · $timedOut timed out · $failed failed",
                    "$successful موفق · $timedOut زمان‌تمام · $failed ناموفق",
                ))
            }
            latencyTesting = false
            latencyTestingProfileId = null
            latencyCancelRequested = false
            latencyTestJob = null
            if (screen == Screen.PROFILES) render()
        }
    }

    private fun runLatencyDiagnostic() {
        if (connectionState !is ConnectionState.Connected) {
            showGlassFeedback(
                tr("Connect the VPN before measuring latency", "پیش از اندازه‌گیری تأخیر به VPN متصل شوید"),
                ToIcon.ACTIVITY,
            )
            return
        }
        showGlassFeedback(
            tr("Measuring through Xray…", "اندازه‌گیری از طریق Xray…"),
            ToIcon.ACTIVITY,
        )
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onLatencyDiagnostic()
            return
        }
        // Reference-only fixture so the existing result dialog can render.
        // This number is not measured and no engine is started.
        val profile = selectedProfile()
        val latency = profile?.latencyMillis ?: 48L
        val showResult = {
            styledDialogBuilder(tr("Latency result", "نتیجه تأخیر"))
                .setMessage("$latency ms\n${tr("Measured by the active Xray engine.", "اندازه‌گیری توسط موتور فعال Xray.")}")
                .setPositiveButton(tr("Done", "تمام"), null)
                .show()
        }
        if (profile != null) {
            updateProfile(profile.copy(
                latencyMillis = latency,
                lastTestedMillis = System.currentTimeMillis(),
                latencyStatus = LatencyTestStatus.SUCCESS,
                latencyError = null,
            )) { showResult() }
        } else {
            showResult()
        }
    }

    private fun promptBackupPassword(export: Boolean) {
        val password = styledInput("", tr("At least 8 characters", "حداقل ۸ نویسه")).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val confirm = if (export) styledInput("", tr("Repeat password", "تکرار گذرواژه")).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else null
        val box = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            add(password)
            confirm?.let { add(it).margin(top = 10) }
        }
        styledDialogBuilder(if (export) tr("Protect backup", "محافظت از پشتیبان") else tr("Unlock backup", "باز کردن پشتیبان"))
            .setView(box)
            .setPositiveButton(if (export) tr("Continue", "ادامه") else tr("Restore", "بازیابی")) { _, _ ->
                val chars = password.text.toString().toCharArray()
                if (password.text.length < 8) {
                    chars.fill('\u0000')
                    showGlassFeedback(
                        tr("Password must contain at least 8 characters", "گذرواژه باید حداقل ۸ نویسه داشته باشد"),
                        ToIcon.BACKUP,
                    )
                } else if (export && password.text.toString() != confirm?.text.toString()) {
                    chars.fill('\u0000')
                    showGlassFeedback(
                        tr("Passwords do not match", "گذرواژه‌ها یکسان نیستند"),
                        ToIcon.BACKUP,
                    )
                } else if (export) {
                    createBackup(chars)
                } else {
                    restoreBackup(chars)
                }
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun createBackup(password: CharArray) {
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onBackupExport(password)
            return
        }
        password.fill('\u0000')
        showError(IllegalStateException(coreUnavailable(
            "Encrypted backup belongs to Core and is not part of this UI reference package.",
            "پشتیبان رمزگذاری‌شده مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
        )))
    }

    private fun writeBackup(uri: Uri) {
        val bytes = pendingBackupBytes ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                        ?: error("Unable to write backup")
                }
            }.onSuccess {
                showGlassFeedback(
                    tr("Encrypted backup saved", "پشتیبان رمزگذاری‌شده ذخیره شد"),
                    ToIcon.BACKUP,
                )
            }
                .onFailure(::showError)
            bytes.fill(0)
            pendingBackupBytes = null
        }
    }

    private fun readBackup(uri: Uri) {
        scope.launch {
            runCatching {
                com.toclient.ui.state.BoundedImportInput.read(
                    this@MainActivity, uri, com.toclient.ui.state.BoundedImportInput.BACKUP_BYTES)
            }.onSuccess {
                pendingRestoreBytes?.fill(0)
                pendingRestoreBytes = it
                promptBackupPassword(export = false)
            }.onFailure(::showError)
        }
    }

    private fun restoreBackup(password: CharArray) {
        val bridge = coreBridge
        val bytes = pendingRestoreBytes
        if (bridge != null && bytes != null) {
            bridge.onBackupRestore(bytes, password)
            return
        }
        password.fill('\u0000')
        bytes?.fill(0)
        pendingRestoreBytes = null
        showError(IllegalStateException(coreUnavailable(
            "Encrypted backup belongs to Core and is not part of this UI reference package.",
            "پشتیبان رمزگذاری‌شده مربوط به هسته است و در این بسته مرجع رابط کاربری نیست.",
        )))
    }

    private fun toggleTheme() {
        lightTheme = !lightTheme
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_LIGHT, lightTheme).apply()
        coreBridge?.onThemeColorChanged()
        render()
        showGlassFeedback(
            ls(if (lightTheme) R.string.theme_light_enabled else R.string.theme_dark_enabled),
            ToIcon.THEME,
        )
    }

    private fun toggleLanguage() {
        persian = !persian
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_PERSIAN, persian).apply()
        coreBridge?.onLanguageChanged(persian)
        render()
        showGlassFeedback(if (persian) "فارسی" else "English", ToIcon.GLOBE)
    }

    private fun showFontSelector() {
        val currentMode = ToTypography.fontMode(this)
        val modes = listOf(AppFontMode.CUSTOM, AppFontMode.CLASSIC_SLAB, AppFontMode.SYSTEM)
        val options = arrayOf(
            tr("App custom (Default)", "اختصاصی برنامه (پیش‌فرض)"),
            tr("Classic Slab", "کلاسیک (Slab Serif)"),
            tr("System default", "پیش‌فرض سیستم"),
        )
        val selectedIndex = modes.indexOf(currentMode).coerceAtLeast(0)
        styledDialogBuilder(tr("Font", "فونت"))
            .setSingleChoiceItems(options, selectedIndex) { dialog, which ->
                val chosen = modes.getOrElse(which) { AppFontMode.CUSTOM }
                dialog.dismiss()
                if (chosen != currentMode) {
                    ToTypography.setFontMode(this, chosen)
                    microHaptic(window.decorView)
                    render()
                    val msg = when (chosen) {
                        AppFontMode.CUSTOM -> tr("App custom font active", "فونت اختصاصی برنامه فعال شد")
                        AppFontMode.CLASSIC_SLAB -> tr("Classic Slab font active", "فونت کلاسیک فعال شد")
                        AppFontMode.SYSTEM -> tr("System font active", "فونت سیستم فعال شد")
                    }
                    showGlassFeedback(msg, ToIcon.EDIT)
                }
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun navigate(destination: Screen) {
        if (destination != Screen.PROFILES) bulkSelection.exit()
        if (screen != destination) screens.addLast(screen)
        screen = destination
        render()
    }

    private fun navigateRoot(destination: Screen) {
        if (destination != Screen.PROFILES) bulkSelection.exit()
        screens.clear()
        screen = destination
        render()
    }

    private fun profilesFor(subscriptionId: SubscriptionId?): List<VpnProfile> =
        profiles.filter { profile ->
            when (val source = profile.source) {
                ProfileSource.Manual -> subscriptionId == null && profile.id.value != SourceSelectionPreferences.GLOBAL_AUTO
                is ProfileSource.Subscription -> source.subscriptionId == subscriptionId?.value
            }
        }

    private fun visibleConfigurations(source: List<VpnProfile>): List<VpnProfile> {
        val query = configurationSearch.trim().lowercase(Locale.getDefault())
        val filtered = if (query.isEmpty()) source else source.filter { profile ->
            listOfNotNull(
                profile.name,
                profile.endpointLabel,
                profile.protocolLabel,
                profile.transportLabel,
                profile.securityLabel,
            ).any { query in it.lowercase(Locale.getDefault()) }
        }
        return when (configurationSort) {
            ConfigurationSort.DEFAULT -> filtered
            ConfigurationSort.LATENCY -> filtered.sortedWith(
                compareBy<VpnProfile> { probeSortMillis(it) == null }
                    .thenBy { probeSortMillis(it) ?: Long.MAX_VALUE }
                    .thenBy { it.name.lowercase(Locale.getDefault()) },
            )
            ConfigurationSort.NAME -> filtered.sortedBy { it.name.lowercase(Locale.getDefault()) }
            ConfigurationSort.FAVORITES -> filtered.sortedWith(
                compareByDescending<VpnProfile> { it.isFavorite }
                    .thenBy { it.name.lowercase(Locale.getDefault()) },
            )
        }
    }

    private fun showConfigurationSearch() {
        val input = styledInput(configurationSearch, tr("Name, endpoint or protocol", "نام، نقطه پایانی یا پروتکل"))
        styledDialogBuilder(tr("Search configurations", "جستجوی پیکربندی‌ها"))
            .setView(vertical().apply {
                setPadding(dp(18), dp(8), dp(18), 0)
                add(input)
            })
            .setPositiveButton(tr("Apply", "اعمال")) { _, _ ->
                configurationSearch = input.text.toString().trim().take(120)
                render()
            }
            .setNeutralButton(tr("Clear", "پاک کردن")) { _, _ ->
                configurationSearch = ""
                render()
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun showConfigurationSort() {
        val values = ConfigurationSort.entries
        val labels = values.map {
            when (it) {
                ConfigurationSort.DEFAULT -> tr("Default", "پیش‌فرض")
                ConfigurationSort.LATENCY -> tr("Latency", "تأخیر")
                ConfigurationSort.NAME -> tr("Name", "نام")
                ConfigurationSort.FAVORITES -> tr("Favorites first", "ابتدا علاقه‌مندی‌ها")
            }
        }.toTypedArray()
        styledDialogBuilder(tr("Sort configurations", "مرتب‌سازی پیکربندی‌ها"))
            .setSingleChoiceItems(labels, values.indexOf(configurationSort)) { dialog, which ->
                setConfigurationSort(values[which])
                dialog.dismiss()
                render()
            }
            .setNegativeButton(tr("Cancel", "لغو"), null)
            .show()
    }

    private fun configurationSortLabel(): String = when (configurationSort) {
        ConfigurationSort.DEFAULT -> tr("Default", "پیش‌فرض")
        ConfigurationSort.LATENCY -> tr("Latency", "تأخیر")
        ConfigurationSort.NAME -> tr("Name", "نام")
        ConfigurationSort.FAVORITES -> tr("Favorites", "علاقه‌مندی‌ها")
    }

    private fun setConfigurationSort(value: ConfigurationSort) {
        configurationSort = value
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("configuration_sort", value.name).apply()
    }

    private fun selectedProfile(): VpnProfile? =
        profiles.firstOrNull { it.id == selectedProfileId }

    private fun connectionProfile(): VpnProfile? {
        val id = (connectionState as? ConnectionState.Connected)?.profileId
            ?: when (val state = connectionState) {
                is ConnectionState.Preparing -> state.profileId
                is ConnectionState.StartingEngine -> state.profileId
                is ConnectionState.EstablishingTun -> state.profileId
                is ConnectionState.StartingBridge -> state.profileId
                is ConnectionState.Reconnecting -> state.profileId
                is ConnectionState.Stopping -> state.profileId
                is ConnectionState.Failed -> state.profileId
                else -> return selectedProfile()
            }
        return runningProfile?.takeIf { it.id == id } ?: profiles.firstOrNull { it.id == id }
    }

    private fun selectedSubscription(): Subscription? =
        subscriptions.firstOrNull { it.id == selectedSubscriptionId }

    private fun selectSubscription(id: SubscriptionId?) {
        bulkSelection.exit()
        val selections = SourceSelectionPreferences(getSharedPreferences(PREFS, MODE_PRIVATE))
        selectedProfile()?.let(selections::remember)
        if (id?.value != afterUpdate?.source) afterUpdate = null
        val restored = selections.chooseSource(id, profiles)
        val previous = selectedProfileId
        selectedSubscriptionId = restored.subscriptionId
        selectedProfileId = restored.profileId
        if (previous != selectedProfileId) selectedProfileId?.let { coreBridge?.onSelectProfile(it) }
        persistSelection()
        if (screen == Screen.PROFILES && profilesContentHost != null && sourceChipViews.isNotEmpty()) {
            refreshProfilesForSelectedSource()
        } else {
            render()
        }
    }

    private fun refreshProfilesForSelectedSource() {
        val host = profilesContentHost ?: run { render(); return }
        val activeKey = selectedSubscriptionId?.value ?: LOCAL_SOURCE_KEY
        sourceChipViews.forEach { (key, view) ->
            val isSelected = key == activeKey
            applySourceChipStyle(view, isSelected)
            if (isSelected) view.animateSelectionPop(175L)
        }
        centerSelectedSourceChip(animate = true)

        if (host.childCount > profilesAnchorChildCount) {
            host.removeViews(profilesAnchorChildCount, host.childCount - profilesAnchorChildCount)
        }
        pingTestButton = null
        buildProfilesBody(host)
        if (PresentationMotion.enabled(this)) {
            val endIndex = minOf(host.childCount, profilesAnchorChildCount + 10)
            for (i in profilesAnchorChildCount until endIndex) {
                val child = host.getChildAt(i)
                child.animateSoftEntrance(offsetDp = 6f, durationMs = 150L)
            }
        }
        updateLatencyViews()
    }

    private fun selectProfile(profile: VpnProfile) {
        if (profile.source is ProfileSource.Manual && !profile.enabled) {
            selectSubscription(null)
            return
        }
        selectedProfileId = profile.id
        selectedSubscriptionId = (profile.source as? ProfileSource.Subscription)
            ?.subscriptionId?.let(::SubscriptionId)
        SourceSelectionPreferences(getSharedPreferences(PREFS, MODE_PRIVATE)).apply {
            remember(profile)
            chooseSource(selectedSubscriptionId, profiles)
        }
        coreBridge?.onSelectProfile(profile.id)
        persistSelection()
        render()
    }

    private fun persistSelection() {
        selectedProfile()?.let { SourceSelectionPreferences(getSharedPreferences(PREFS, MODE_PRIVATE)).remember(it) }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().apply {
            putBoolean(KEY_GAMING_MODE, gamingMode)
            putString(KEY_SELECTED_PROFILE, selectedProfileId?.value)
            putString(KEY_SELECTED_SUBSCRIPTION, selectedSubscriptionId?.value)
            selectedProfile()?.let { current ->
                if (isGamingProfile(current)) putString(KEY_GAMING_PROFILE, current.id.value)
                else if (!current.id.value.startsWith("auto:")) putString(KEY_BYPASS_PROFILE, current.id.value)
            }
            apply()
        }
    }

    private fun loadExitInfoFor(state: ConnectionState.Connected) {
        val sessionKey = "${state.profileId.value}:${state.networkGeneration}:${state.connectedAtMillis}"
        if (exitInfoSessionKey == sessionKey && exitInfo != null) return
        exitInfoSessionKey = sessionKey
        exitInfo = null
        exitInfoLoading = true
        if (coreBridge != null) {
            coreBridge?.onExitInfoRequested(state.profileId)
            return
        }
        scope.launch {
            delay(700)
            if (exitInfoSessionKey == sessionKey) {
                val preview = UiFixtures.previewExit()
                exitInfo = ExitInfo(preview.ip, preview.location, preview.isp)
                exitInfoLoading = false
                if (screen == Screen.HOME || screen == Screen.PROFILE_DETAIL) render()
            }
        }
    }

    private fun updateDynamicText(view: TextView?, value: CharSequence) {
        if (view == null || view.text.toString() == value.toString()) return
        view.animate().cancel()
        view.text = value
        if (view.isAttachedToWindow &&
            (Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled())
        ) {
            view.alpha = .76f
            view.animate().alpha(1f).setDuration(90L).start()
        } else {
            view.alpha = 1f
        }
    }

    private fun updateTrafficViews(recordGraphSample: Boolean = false) {
        val current = traffic
        val accounted = if (connectionState is ConnectionState.Connected) current?.let(TrafficPresentation::homeTotal) else TrafficCounter()
        val live = liveRates.showsLive(connectionState) && current != null
        if (live) {
            val conn = connectionState as? ConnectionState.Connected
            if (conn != null) {
                LiveSpeedHistoryStore.ensureSession("${conn.profileId.value}:${conn.connectedAtMillis}:${conn.networkGeneration}")
            }
            updateMetricValue(downloadValue, "${formatBytes(liveRates.downloadBps)}/s")
            updateMetricValue(uploadValue, "${formatBytes(liveRates.uploadBps)}/s")
            updateMetricValue(totalDownloadValue, formatBytes(accounted!!.downloadedBytes))
            updateMetricValue(totalUploadValue, formatBytes(accounted.uploadedBytes))
            if (recordGraphSample || LiveSpeedHistoryStore.sampleCount() == 0) {
                val added = LiveSpeedHistoryStore.recordSample(
                    liveRates.downloadBps,
                    liveRates.uploadBps,
                    current!!.capturedAtMillis,
                )
                speedSparklineView?.syncFromStore(animateLatest = recordGraphSample && added)
            } else {
                speedSparklineView?.syncFromStore(animateLatest = false)
            }
            val peakBps = LiveSpeedHistoryStore.allTimePeakBps()
            speedSparklineView?.peakText = if (peakBps > 0L) "${tr("Peak", "اوج")} ${formatBytes(peakBps)}/s" else ""
            trafficCaption?.let { view ->
                val caption = tr("Current transfer speed", "سرعت لحظه‌ای انتقال")
                if (view.text.toString() != caption) view.text = caption
            }
        } else if (connectionState is ConnectionState.Connected && current != null) {
            updateMetricValue(downloadValue, "—")
            updateMetricValue(uploadValue, "—")
            updateMetricValue(totalDownloadValue, formatBytes(accounted!!.downloadedBytes))
            updateMetricValue(totalUploadValue, formatBytes(accounted.uploadedBytes))
            trafficCaption?.let { view ->
                val caption = tr("Current transfer speed", "سرعت لحظه‌ای انتقال")
                if (view.text.toString() != caption) view.text = caption
            }
        } else {
            updateMetricValue(downloadValue, "—")
            updateMetricValue(uploadValue, "—")
            updateMetricValue(totalDownloadValue, accounted?.let { formatBytes(it.downloadedBytes) } ?: "—")
            updateMetricValue(totalUploadValue, accounted?.let { formatBytes(it.uploadedBytes) } ?: "—")
            if (connectionState !is ConnectionState.Connected && connectionState !is ConnectionState.Reconnecting) {
                speedSparklineView?.reset()
                LiveSpeedHistoryStore.reset()
            }
        }
        downloadArrow?.setTextColor(if (live && liveRates.downloadBps > 0L) palette.primary else palette.muted)
        uploadArrow?.setTextColor(if (live && liveRates.uploadBps > 0L) palette.secondary else palette.muted)
        positionTrafficArrow(downloadArrow, downloadValue)
        positionTrafficArrow(uploadArrow, uploadValue)
        updateMetricValue(durationValue, (connectionState as? ConnectionState.Connected)?.let {
            formatDuration(System.currentTimeMillis() - it.connectedAtMillis)
        } ?: "—")
        updateDiagnosticMetrics()
    }

    private fun diagnosticShape(value: TrafficSnapshot?): String = value?.let {
        "${TrafficPresentation.hasIndependentTunMeasurement(it)}:${it.engineOutbounds.map { c -> c.tag }.sorted()}"
    } ?: "-"

    private fun updateDiagnosticMetrics() {
        if (screen != Screen.DIAGNOSTICS) return
        val current = traffic?.takeIf { connectionState is ConnectionState.Connected }
        if (diagnosticMetricShape != diagnosticShape(current)) { render(); return }
        updateMetricValue(diagnosticMetricValues["session"], current?.let {
            formatBytes(it.engineTotal.downloadedBytes + it.engineTotal.uploadedBytes)
        } ?: "—")
        current?.let { snapshot ->
            val counters = if (!TrafficPresentation.hasIndependentTunMeasurement(snapshot)) listOf(
                formatBytes(snapshot.engineTotal.downloadedBytes), formatBytes(snapshot.engineTotal.uploadedBytes),
                trafficCounterSourceLabel(snapshot.sessionCounterSource),
            ) else listOf(formatBytes(snapshot.engineTotal.downloadedBytes), formatBytes(snapshot.engineTotal.uploadedBytes),
                formatBytes(snapshot.tun.downloadedBytes), formatBytes(snapshot.tun.uploadedBytes))
            counters.forEachIndexed { index, value -> updateMetricValue(diagnosticMetricValues["counter:$index"], value) }
            snapshot.engineOutbounds.forEach { c -> updateMetricValue(diagnosticMetricValues["outbound:${c.tag}"],
                "↓ ${formatBytes(c.traffic.downloadedBytes)} · ↑ ${formatBytes(c.traffic.uploadedBytes)}") }
        }
    }

    private fun sameExceptLatency(before: List<VpnProfile>, after: List<VpnProfile>): Boolean =
        (screen != Screen.PROFILE_DETAIL || before.firstOrNull { it.id == selectedProfileId }?.let { previous ->
            val next = after.firstOrNull { it.id == previous.id }
            val previousExtra = previous.latencyMillis != null && previous.latencyStatus in setOf(LatencyTestStatus.TIMEOUT, LatencyTestStatus.FAILED)
            val nextExtra = next?.latencyMillis != null && next.latencyStatus in setOf(LatencyTestStatus.TIMEOUT, LatencyTestStatus.FAILED)
            next != null && previous.latencyError == next.latencyError && previousExtra == nextExtra
        } != false) &&
        before.map { it.copy(latencyMillis = null, lastTestedMillis = null, latencyStatus = LatencyTestStatus.NOT_TESTED, latencyError = null) } ==
            after.map { it.copy(latencyMillis = null, lastTestedMillis = null, latencyStatus = LatencyTestStatus.NOT_TESTED, latencyError = null) }

    private fun updateLatencyViews() {
        profiles.forEach { profile ->
            val labelView = window?.decorView?.findViewWithTag<TextView>("latency:${profile.id.value}")
            updateMetricValue(labelView, latencyLabel(profile)); labelView?.setTextColor(latencyColor(profile))
        }
        selectedProfile()?.let {
            val configLabel = window?.decorView?.findViewWithTag<TextView>("home:configuration")
            val hasPing = it.lastTestedMillis != null || it.latencyMillis != null
            val pingText = if (hasPing) latencyLabel(it) else ""
            updateMetricValue(configLabel, pingText)
            configLabel?.setTextColor(if (hasPing) latencyColor(it) else palette.muted)
            updateMetricValue(diagnosticMetricValues["detail:latency"], latencyLabel(it)); diagnosticMetricValues["detail:latency"]?.setTextColor(latencyColor(it))
            updateMetricValue(diagnosticMetricValues["detail:successful"], "${it.latencyMillis} ms"); diagnosticMetricValues["detail:successful"]?.setTextColor(PingColors.success(lightTheme))
        }
        connectionProfile()?.let {
            updateMetricValue(window?.decorView?.findViewWithTag("home:latency"), latencyLabel(it)); window?.decorView?.findViewWithTag<TextView>("home:latency")?.setTextColor(latencyColor(it))
            updateMetricValue(diagnosticMetricValues["context:latency"], latencyLabel(it)); diagnosticMetricValues["context:latency"]?.setTextColor(latencyColor(it))
            updateMetricValue(diagnosticMetricValues["context:tested"], it.lastTestedMillis?.let(::formatTimestamp) ?: "—")
        }
    }

    private fun trafficCounterSourceLabel(source: TrafficCounterSource): String = when (source) {
        TrafficCounterSource.DEDICATED_ENGINE ->
            tr("Dedicated engine counters", "شمارنده‌های اختصاصی موتور")
        TrafficCounterSource.APP_UID_APPROXIMATION ->
            tr("Approximate · app-level network counters", "تقریبی · شمارنده‌های شبکه در سطح برنامه")
        TrafficCounterSource.DEVICE_TOTAL_APPROXIMATION ->
            tr("Approximate · device-wide network counters", "تقریبی · شمارنده‌های کل دستگاه")
        TrafficCounterSource.BRIDGE_OR_MIXED_AGGREGATE ->
            tr("Bridge or mixed aggregate counters", "شمارنده‌های تجمیعی پل یا ترکیبی")
        TrafficCounterSource.SHARED_SESSION_AGGREGATE ->
            tr("Shared session aggregate", "تجمیع مشترک نشست")
    }

    private fun ConnectionState.profileIdOrNull(): ProfileId? = when (this) {
        ConnectionState.Idle -> null
        is ConnectionState.Preparing -> profileId
        is ConnectionState.StartingEngine -> profileId
        is ConnectionState.EstablishingTun -> profileId
        is ConnectionState.StartingBridge -> profileId
        is ConnectionState.Connected -> profileId
        is ConnectionState.Reconnecting -> profileId
        is ConnectionState.Stopping -> profileId
        is ConnectionState.Failed -> profileId
    }

    private fun localizedPerAppMode(mode: PerAppMode): String = when (mode) {
        PerAppMode.ALL_APPS -> tr("All applications", "همه برنامه‌ها")
        PerAppMode.ONLY_SELECTED -> tr("Only selected packages", "فقط بسته‌های انتخاب‌شده")
        PerAppMode.BYPASS_SELECTED -> tr("Bypass selected packages", "عبور بسته‌های انتخاب‌شده")
    }

    private fun latencyLabel(profile: VpnProfile): String {
        if (probeStore.isPending(profile.id.value) || latencyTestingProfileId == profile.id) {
            return tr("Testing…", "در حال آزمایش…")
        }
        probeStore.latest(profile.id.value)?.let { (kind, result) ->
            return probeText(kind, result, short = true)
        }
        return when {
            profile.latencyStatus == LatencyTestStatus.TIMEOUT -> tr("Timed out", "زمان تمام شد")
            profile.latencyStatus == LatencyTestStatus.FAILED -> tr("Failed", "ناموفق")
            profile.latencyMillis != null -> "${profile.latencyMillis} ms"
            else -> tr("Not tested", "آزمایش‌نشده")
        }
    }

    private fun latencyColor(profile: VpnProfile): Int {
        if (probeStore.isPending(profile.id.value) || latencyTestingProfileId == profile.id) return palette.textSecondary
        probeStore.latest(profile.id.value)?.let { (_, result) ->
            return when (result.status) {
                ProbeStatus.SUCCESS -> com.toclient.android.ui.PingColors.success(lightTheme)
                ProbeStatus.TIMEOUT -> com.toclient.android.ui.PingColors.error(lightTheme)
                ProbeStatus.NOT_TESTED -> palette.muted
                else -> com.toclient.android.ui.PingColors.error(lightTheme)
            }
        }
        return when {
            profile.latencyStatus == LatencyTestStatus.TIMEOUT -> com.toclient.android.ui.PingColors.error(lightTheme)
            profile.latencyStatus == LatencyTestStatus.FAILED -> com.toclient.android.ui.PingColors.error(lightTheme)
            profile.latencyMillis != null -> com.toclient.android.ui.PingColors.success(lightTheme)
            else -> palette.muted
        }
    }

    private fun selectedAppsLabel(count: Int): String =
        if (count == 0) tr("Select applications", "انتخاب برنامه‌ها")
        else tr("$count applications selected", "$count برنامه انتخاب شده")

    private fun showAppSelection(
        selectedPackages: MutableSet<String>,
        onChanged: (Int) -> Unit,
    ) {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val launchablePackages = packageManager.queryIntentActivities(launcherIntent, 0)
            .map { it.activityInfo.packageName }
            .toSet()
        val installed = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledApplications(0)
        }
        val selectablePackages = installed.asSequence()
            .filter { it.enabled }
            .filter {
                it.packageName in launchablePackages ||
                    it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0 ||
                    it.packageName in selectedPackages
            }
            .map { it.packageName }
            .toSet()
        val entries = (selectablePackages + selectedPackages)
            .filterNot { it == packageName }
            .mapNotNull { packageName ->
                runCatching {
                    val info = if (Build.VERSION.SDK_INT >= 33) {
                        packageManager.getApplicationInfo(
                            packageName,
                            PackageManager.ApplicationInfoFlags.of(0),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        packageManager.getApplicationInfo(packageName, 0)
                    }
                    InstalledAppChoice(
                        label = packageManager.getApplicationLabel(info).toString(),
                        packageName = packageName,
                        icon = packageManager.getApplicationIcon(info),
                    )
                }.getOrNull()
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
        if (entries.isEmpty()) {
            showGlassFeedback(
                tr("No selectable applications were found", "برنامه‌ای برای انتخاب یافت نشد"),
                ToIcon.TUNNEL,
            )
            return
        }
        val list = vertical().apply {
            background = roundedBackground(palette.glass, dp(16).toFloat(), palette.line, dp(1))
            entries.forEachIndexed { index, app ->
                if (index > 0) add(divider())
                val row = LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(9), dp(10), dp(9))
                    minimumHeight = dp(58)
                }
                row.add(ImageView(this@MainActivity).apply {
                    setImageDrawable(app.icon)
                    contentDescription = app.label
                }, dp(38), dp(38))
                row.add(vertical().apply {
                    setPaddingRelative(dp(11), 0, dp(8), 0)
                    add(label(app.label, palette.text, 13f, Typeface.BOLD).apply { maxLines = 1 })
                    add(technicalLabel(app.packageName).apply {
                        maxLines = 1
                        setPadding(0, dp(3), 0, 0)
                    })
                }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                val selection = CheckBox(this@MainActivity).apply {
                    isChecked = app.packageName in selectedPackages
                    buttonTintList = android.content.res.ColorStateList.valueOf(palette.primary)
                    contentDescription = app.label
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selectedPackages.add(app.packageName)
                        else selectedPackages.remove(app.packageName)
                        onChanged(selectedPackages.size)
                    }
                }
                row.add(selection, dp(48), dp(48))
                row.setOnClickListener { selection.isChecked = !selection.isChecked }
                add(row)
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(list, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        styledDialogBuilder(tr("Select applications", "انتخاب برنامه‌ها"))
            .setView(scroll)
            .setPositiveButton(tr("Done", "انجام شد"), null)
            .setNeutralButton(tr("Clear", "پاک کردن")) { _, _ ->
                selectedPackages.clear()
                onChanged(0)
            }
            .show()
    }

    private fun itFromTag(tagValue: Any): View? =
        window.decorView.findViewWithTag(tagValue)

    private fun stageAtLeast(stage: Int): Boolean = when (connectionState) {
        is ConnectionState.Connected -> true
        is ConnectionState.StartingBridge -> stage <= 3
        is ConnectionState.EstablishingTun -> stage <= 2
        is ConnectionState.StartingEngine -> stage <= 1
        is ConnectionState.Preparing -> stage <= 1
        else -> false
    }

    private fun connectionLabel(state: ConnectionState): String = when (state) {
        ConnectionState.Idle -> tr("Disconnected", "قطع")
        is ConnectionState.Preparing -> tr("Preparing", "آماده‌سازی")
        is ConnectionState.StartingEngine -> tr("Starting engine", "راه‌اندازی موتور")
        is ConnectionState.EstablishingTun -> tr("Establishing VPN", "برقراری VPN")
        is ConnectionState.StartingBridge -> tr("Starting bridge", "راه‌اندازی پل")
        is ConnectionState.Connected -> tr("Connected", "متصل")
        is ConnectionState.Reconnecting -> tr("Reconnecting", "اتصال مجدد")
        is ConnectionState.Stopping -> tr("Disconnecting", "در حال قطع")
        is ConnectionState.Failed -> tr("Connection error", "خطای اتصال")
    }

    private fun connectionActionLabel(state: ConnectionState): String = when (state) {
        ConnectionState.Idle, is ConnectionState.Failed -> tr("Connect", "اتصال")
        is ConnectionState.Connected -> tr("Disconnect", "قطع اتصال")
        else -> tr("Cancel", "لغو")
    }

    private fun isProfileConnected(id: ProfileId): Boolean =
        (connectionState as? ConnectionState.Connected)?.profileId == id

    private fun localizedIssue(issue: CompatibilityIssue): String = when (issue) {
        CompatibilityIssue.ANDROID_VERSION_UNSUPPORTED -> tr("Android version unsupported", "نسخه اندروید پشتیبانی نمی‌شود")
        CompatibilityIssue.NATIVE_ABI_UNSUPPORTED -> tr("ABI unsupported", "معماری پشتیبانی نمی‌شود")
        CompatibilityIssue.NOTIFICATION_PERMISSION_REQUIRED -> tr("Notification permission needed", "اجازه اعلان لازم است")
        CompatibilityIssue.VPN_CONSENT_REQUIRED -> tr("VPN consent needed", "اجازه VPN لازم است")
    }

    fun themedDialogBuilder(title: String? = null): AlertDialog.Builder =
        ToAlertDialogBuilder(
            this,
            if (lightTheme) R.style.Theme_TOClient_Dialog_Light
            else R.style.Theme_TOClient_Dialog_Dark,
            palette,
        )
            .apply {
                if (title != null) setTitle(title)
                setOnDismissListener { }
            }

    private fun styledDialogBuilder(title: String): AlertDialog.Builder =
        themedDialogBuilder(title)

    private fun microHaptic(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun showError(error: Throwable) {
        styledDialogBuilder(tr("Unable to complete action", "انجام عملیات ممکن نیست"))
            .setMessage(error.message ?: error::class.simpleName)
            .setPositiveButton(tr("Close", "بستن"), null)
            .show()
    }

    private fun showGlassFeedback(message: String, icon: ToIcon, resultSymbol: String? = null) {
        val content = findViewById<ViewGroup>(android.R.id.content)
        val root = content.getChildAt(0) as? FrameLayout ?: return
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (persian) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = surfaceBackground(palette, ToSurfaceLevel.TRANSIENT, dp(18).toFloat(), dp(1))
            elevation = dp(14).toFloat()
            setPadding(dp(14), dp(11), dp(14), dp(11))
            if (resultSymbol == null) {
                add(ToIconView(this@MainActivity, icon, palette.primary), dp(20), dp(20))
            } else {
                add(label(resultSymbol, if (resultSymbol == "✓") palette.success else palette.error,
                    18f, Typeface.BOLD, Gravity.CENTER), dp(20), dp(20))
            }
            add(label(message, palette.text, 12f, Typeface.BOLD).apply {
                setPaddingRelative(dp(9), 0, 0, 0)
            })
            alpha = 0f
            translationY = dp(12).toFloat()
        }
        root.addView(
            pill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                marginStart = dp(20)
                marginEnd = dp(20)
                bottomMargin = dp(98)
            },
        )
        pill.animate().alpha(1f).translationY(0f).setDuration(170).withEndAction {
            pill.postDelayed({
                pill.animate().alpha(0f).translationY(dp(8).toFloat()).setDuration(160)
                    .withEndAction { root.removeView(pill) }
                    .start()
            }, 1_450)
        }.start()
    }

    private fun normalizeNumericDns(value: String): String {
        val candidate = value.trim()
        val ipv4Shape = candidate.matches(Regex("[0-9.]+"))
        val ipv6Shape = ':' in candidate && candidate.matches(Regex("[0-9A-Fa-f:]+"))
        require(ipv4Shape || ipv6Shape) {
            tr("$candidate is not a numeric IPv4 or IPv6 address.",
                "$candidate یک نشانی عددی IPv4 یا IPv6 نیست.")
        }
        if (ipv4Shape) {
            val octets = candidate.split('.')
            require(octets.size == 4 && octets.all {
                it.isNotEmpty() && it.length <= 3 &&
                    it.toIntOrNull()?.let { value -> value in 0..255 } == true
            }) {
                tr("$candidate is not a valid IPv4 address.",
                    "$candidate نشانی IPv4 معتبری نیست.")
            }
            return octets.joinToString(".") { it.toInt().toString() }
        }
        val address = runCatching { java.net.InetAddress.getByName(candidate) }
            .getOrElse {
                throw IllegalArgumentException(tr(
                    "$candidate is not a valid IP address.",
                    "$candidate نشانی IP معتبری نیست.",
                ))
            }
        require(address is java.net.Inet6Address) {
            tr("$candidate is not a valid numeric DNS address.",
                "$candidate نشانی عددی DNS معتبری نیست.")
        }
        return requireNotNull(address.hostAddress).substringBefore('%').lowercase(Locale.US)
    }

    private fun shareDiagnosticSnapshot() {
        val profile = connectionProfile()
        val snapshot = traffic
        // Support snapshots intentionally use one stable English schema so
        // reports remain comparable across UI languages.
        val report = buildList {
            add("TO Client diagnostic snapshot")
            add("App version: ${appVersionName()}")
            add("Android API: ${Build.VERSION.SDK_INT}")
            add("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            add("State: ${connectionState::class.simpleName}")
            add("Engine: ${profile?.engine?.name ?: "none"}")
            add("Protocol: ${profile?.protocolLabel ?: "none"}")
            add("Source type: ${when (profile?.source) {
                ProfileSource.Manual -> "manual"
                is ProfileSource.Subscription -> "subscription"
                null -> "none"
            }}")
            (connectionState as? ConnectionState.Connected)?.let {
                add("Connected duration: ${formatDuration(System.currentTimeMillis() - it.connectedAtMillis)}")
            }
            add("Latency status: ${profile?.latencyStatus?.name ?: "NOT_TESTED"}")
            add("Latency ms: ${profile?.latencyMillis ?: "unavailable"}")
            add("DNS server count: ${profile?.dns?.servers?.size ?: 0}")
            add("Routing rule count: ${profile?.routing?.rules?.size ?: 0}")
            add("Per-app mode: ${profile?.perApp?.mode?.name ?: "none"}")
            add("Selected app count: ${profile?.perApp?.packages?.size ?: 0}")
            add("Engine download: ${snapshot?.engineTotal?.downloadedBytes ?: 0}")
            add("Engine upload: ${snapshot?.engineTotal?.uploadedBytes ?: 0}")
            add("TUN download: ${snapshot?.tun?.downloadedBytes ?: 0}")
            add("TUN upload: ${snapshot?.tun?.uploadedBytes ?: 0}")
            add("Outbound counter count: ${snapshot?.engineOutbounds?.size ?: 0}")
            (connectionState as? ConnectionState.Failed)?.let {
                add("Failure reason: ${it.reason.name}")
            }
            add("")
            add("Excluded: configuration names, endpoints, IP/location, DNS addresses, package names, credentials and raw logs.")
        }.joinToString("\n")
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, report)
            },
            tr("Share diagnostic snapshot", "اشتراک‌گذاری گزارش عیب‌یابی"),
        ))
    }

    private fun toast(value: String) {
        showToClientMessage(value)
    }

    private fun ls(id: Int, vararg args: Any): String {
        val configuration = android.content.res.Configuration(resources.configuration).apply {
            setLocale(if (persian) Locale("fa") else Locale.ENGLISH)
        }
        return createConfigurationContext(configuration).resources.getString(id, *args)
    }

    private fun tr(en: String, fa: String): String = if (persian) fa else en

    private fun appVersionName(): String = AppVersion.name(this)

    private fun formatBytes(value: Long): String = when {
        value >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", value / 1_073_741_824.0)
        value >= 1_048_576L -> String.format(Locale.US, "%.1f MB", value / 1_048_576.0)
        value >= 1_024L -> String.format(Locale.US, "%.1f KB", value / 1_024.0)
        else -> "$value B"
    }

    private fun formatDuration(value: Long): String {
        val seconds = (value / 1_000).coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun relativeTime(value: Long): String {
        val elapsed = (System.currentTimeMillis() - value).coerceAtLeast(0)
        val minutes = elapsed / 60_000
        return when {
            minutes < 1 -> tr("Updated now", "هم‌اکنون به‌روز شد")
            minutes < 60 -> tr("Updated ${minutes}m ago", "${minutes} دقیقه پیش")
            minutes < 1_440 -> tr("Updated ${minutes / 60}h ago", "${minutes / 60} ساعت پیش")
            else -> tr("Updated ${minutes / 1_440}d ago", "${minutes / 1_440} روز پیش")
        }
    }

    private fun expirationLabel(value: Long): String {
        val days = (value - System.currentTimeMillis()) / 86_400_000L
        return when {
            days < 0 -> tr("Subscription expired", "اشتراک منقضی شده")
            days == 0L -> tr("Expires today", "امروز منقضی می‌شود")
            else -> tr("Expires in $days days", "$days روز تا انقضا")
        }
    }

    private fun formatTimestamp(value: Long): String =
        UpdatedTimeFormatter.absolute(value, persian)

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun attachCore(bridge: UiCoreBridge) {
        coreBridge = bridge
    }

    fun applyUiSnapshot(incoming: UiSnapshot) {
        val restored = SourceSelectionPreferences(getSharedPreferences(PREFS, MODE_PRIVATE)).resolve(
            incoming.selectedProfileId, incoming.selectedSubscriptionId, incoming.profiles, incoming.subscriptions)
        val snapshot = incoming.copy(selectedProfileId = restored.profileId, selectedSubscriptionId = restored.subscriptionId)
        manualPings.reconcile(snapshot.profiles, snapshot.subscriptions, probeStore)
        val metricOnly = sessionReady && !loading && sameExceptLatency(profiles, snapshot.profiles) &&
            runningProfile == snapshot.runningProfile &&
            runningSubscriptionName == snapshot.runningSubscriptionName &&
            subscriptions == snapshot.subscriptions && displayConfig == snapshot.displayConfig &&
            (snapshot.exitInfo == null || exitInfo?.let { ExitInfoPreview(it.ip, it.location, it.isp) } == snapshot.exitInfo) &&
            selectedProfileId == snapshot.selectedProfileId && selectedSubscriptionId == snapshot.selectedSubscriptionId &&
            connectionState == snapshot.connection && autoUpdateSubscriptions == snapshot.autoUpdateSubscriptions &&
            subscriptionUpdateIntervalHours == snapshot.subscriptionUpdateIntervalHours &&
            subscriptionUserAgentPresets == snapshot.subscriptionUserAgentPresets

        suppressConnectionRender = true
        profiles = snapshot.profiles
        runningProfile = snapshot.runningProfile
        runningSubscriptionName = snapshot.runningSubscriptionName
        subscriptions = snapshot.subscriptions
        bulkSelection.retain(profiles.map { it.id.value })
        autoUpdateSubscriptions = snapshot.autoUpdateSubscriptions
        subscriptionUpdateIntervalHours = snapshot.subscriptionUpdateIntervalHours
        subscriptionUserAgentPresets = snapshot.subscriptionUserAgentPresets
        displayConfig.clear()
        displayConfig.putAll(snapshot.displayConfig)
        selectedProfileId = snapshot.selectedProfileId
        selectedSubscriptionId = snapshot.selectedSubscriptionId
        pendingCreatedGamingName?.let { createdName ->
            val createdProfile = profiles.lastOrNull { isGamingProfile(it) && it.name == createdName }
                ?: profiles.lastOrNull { isGamingProfile(it) }
            if (createdProfile != null) {
                selectedProfileId = createdProfile.id
                selectedSubscriptionId = (createdProfile.source as? ProfileSource.Subscription)
                    ?.subscriptionId?.let(::SubscriptionId)
                coreBridge?.onSelectProfile(createdProfile.id)
            }
            pendingCreatedGamingName = null
        }
        val connected = snapshot.connection as? ConnectionState.Connected
        if (connected != null) {
            LiveSpeedHistoryStore.ensureSession("${connected.profileId.value}:${connected.connectedAtMillis}:${connected.networkGeneration}")
        } else if (snapshot.connection !is ConnectionState.Reconnecting) {
            LiveSpeedHistoryStore.reset()
        }
        if (connected != null && snapshot.exitInfo != null) {
            exitInfoSessionKey = "${connected.profileId.value}:${connected.networkGeneration}:${connected.connectedAtMillis}"
            exitInfo = ExitInfo(snapshot.exitInfo.ip, snapshot.exitInfo.location, snapshot.exitInfo.isp)
            exitInfoLoading = false
        }
        connectionState = snapshot.connection
        updateHomeStatus(snapshot.connection)
        liveRates.onState(snapshot.connection)
        snapshot.traffic?.let { sample ->
            liveRates.apply(sample)
            previousTraffic = sample
            traffic = sample
        }
        connectionFlow.value = snapshot.connection
        if (snapshot.traffic != null || !liveRates.showsLive(snapshot.connection)) {
            trafficFlow.value = snapshot.traffic
        }
        loading = false
        sessionReady = true
        if (!startupUpdateChecked) {
            startupUpdateChecked = true
            window?.decorView?.postDelayed({ maybeCheckUpdatesOnStartup() }, 1800L)
        }
        persistSelection()
        val homeUnchanged = screen == Screen.HOME && renderedHomeKey != null && renderedHomeKey == homeStructureKey()
        if (metricOnly) { updateTrafficViews(recordGraphSample = snapshot.traffic != null); updateLatencyViews() }
        else if (homeUnchanged) { patchHomeConnection(recordGraphSample = snapshot.traffic != null); updateLatencyViews() } else render()
        window?.decorView?.post { suppressConnectionRender = false }
    }

    private fun homeStructureKey(): String {
        val state = connectionState
        val sessionIsGaming = connectionProfile()?.let { isGamingProfile(it) } ?: gamingMode
        return listOf(
            screen.name, gamingMode, lightTheme, accentTheme.storageKey, persian, loading, sessionReady,
            state is ConnectionState.Connected, state is ConnectionState.Failed,
            state !is ConnectionState.Idle && state !is ConnectionState.Failed && sessionIsGaming != gamingMode,
            selectedProfileId?.value ?: "-", selectedSubscriptionId?.value ?: "-",
            profiles.size, subscriptions.size,
            runningProfile?.id?.value ?: "-",
        ).joinToString("|")
    }

    private fun patchHomeConnection(recordGraphSample: Boolean = false): Boolean {
        if (renderedHomeKey == null || renderedHomeKey != homeStructureKey()) return false
        val state = connectionState
        val profile = if (gamingMode) activeGamingProfile() else selectedProfile()
        val failed = state is ConnectionState.Failed
        orbView?.state = when (state) {
            is ConnectionState.Connected -> OrbState.CONNECTED
            is ConnectionState.Reconnecting -> OrbState.RECONNECTING
            is ConnectionState.Failed -> OrbState.ERROR
            is ConnectionState.Stopping -> OrbState.DISCONNECTING
            ConnectionState.Idle -> OrbState.DISCONNECTED
            else -> OrbState.CONNECTING
        }
        updateDynamicText(
            headlineView,
            if (gamingMode) gamingConnectionHeadline(state, profile) else connectionHeadline(state, profile),
        )
        updateDynamicText(
            supportingView,
            if (gamingMode) gamingConnectionSupportingText(state, profile) else connectionSupportingText(state, profile),
        )
        supportingView?.setTextColor(if (failed) palette.error else palette.textSecondary)
        liveSessionCard?.background = if (state is ConnectionState.Connected) {
            surfaceBackground(palette, ToSurfaceLevel.SELECTED, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(ToMetrics.SELECTED_STROKE_DP))
        } else {
            surfaceBackground(palette, ToSurfaceLevel.BASE, dp(ToMetrics.CARD_RADIUS_DP).toFloat(), dp(1))
        }
        updateTrafficViews(recordGraphSample = recordGraphSample)
        return true
    }

    fun applyConnection(state: ConnectionState) {
        connectionFlow.value = state
    }

    fun applyTraffic(snapshot: TrafficSnapshot?) {
        if (snapshot == null && liveRates.showsLive(connectionState)) return
        trafficFlow.value = snapshot
    }

    fun applyProfiles(next: List<VpnProfile>) {
        val metricOnly = sameExceptLatency(profiles, next)
        profiles = next
        if (metricOnly) updateLatencyViews() else render()
    }

    fun applySubscriptions(next: List<Subscription>) {
        subscriptions = next
        render()
    }

    private fun connectRequested(id: ProfileId) {
        val bridge = coreBridge
        if (bridge != null && sessionReady) {
            bridge.onConnectRequested(id)
            return
        }
        if (coreInstaller != null) {
            showGlassFeedback(tr("Secure core is still starting", "هسته امن هنوز در حال راه‌اندازی است"), ToIcon.INFO)
            return
        }
        previewConnect(id)
    }

    private fun disconnectRequested() {
        val bridge = coreBridge
        if (bridge != null) {
            bridge.onDisconnectRequested()
            return
        }
        previewDisconnect()
    }

    private fun previewConnect(id: ProfileId) {
        val generation = ++connectionGeneration
        previewJob?.cancel()
        previewJob = scope.launch {
            val steps = listOf(
                ConnectionState.Preparing(id),
                ConnectionState.StartingEngine(id),
                ConnectionState.EstablishingTun(id),
                ConnectionState.StartingBridge(id),
            )
            for (step in steps) {
                if (generation != connectionGeneration) return@launch
                connectionFlow.value = step
                delay(40)
            }
            if (generation != connectionGeneration) return@launch
            connectionFlow.value = ConnectionState.Connected(
                profileId = id,
                connectedAtMillis = System.currentTimeMillis(),
                networkGeneration = 1,
            )
        }
    }

    private fun previewDisconnect() {
        connectionGeneration++
        val id = connectionState.profileIdOrNull()
        previewJob?.cancel()
        trafficJob?.cancel()
        scope.launch {
            connectionFlow.value = ConnectionState.Stopping(id)
            delay(80)
            trafficFlow.value = null
            connectionFlow.value = ConnectionState.Idle
        }
    }

    private fun syncPreviewTraffic(state: ConnectionState) {
        if (coreBridge != null || state !is ConnectionState.Connected) {
            if (state !is ConnectionState.Connected) trafficJob?.cancel()
            return
        }
        trafficJob?.cancel()
        trafficJob = scope.launch {
            var down = traffic?.engineTotal?.downloadedBytes ?: 0L
            var up = traffic?.engineTotal?.uploadedBytes ?: 0L
            while (connectionState is ConnectionState.Connected) {
                delay(1_000)
                down += 220_000
                up += 36_000
                val now = System.currentTimeMillis()
                trafficFlow.value = TrafficSnapshot(
                    capturedAtMillis = now,
                    tun = TrafficCounter(up, down),
                    engineTotal = TrafficCounter(up, down),
                    engineOutbounds = listOf(TaggedTrafficCounter("preview", TrafficCounter(up, down))),
                    downloadBytesPerSecond = 220_000,
                    uploadBytesPerSecond = 36_000,
                )
            }
        }
    }

    private fun coreUnavailable(en: String, fa: String): String = tr(en, fa)

    fun requestVpnConsent(consent: Intent) {
        @Suppress("DEPRECATION")
        startActivityForResult(consent, REQUEST_VPN_CONSENT)
    }

    fun acceptBackupExport(bytes: ByteArray) {
        pendingBackupBytes?.fill(0)
        pendingBackupBytes = bytes
        pendingDocument = PendingDocument.EXPORT_BACKUP
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "TOClient-backup.zsx")
        }, REQUEST_DOCUMENT)
    }

    fun showSubscriptionUpdateResult(success: Boolean) {
        showGlassFeedback(
            if (success) tr("Subscription update successful", "به‌روزرسانی اشتراک موفق بود")
            else tr("Subscription update failed", "به‌روزرسانی اشتراک ناموفق بود"),
            if (success) ToIcon.CHECK else ToIcon.CLOSE,
            resultSymbol = if (success) "✓" else "×",
        )
    }

    fun showCoreMessage(message: String) {
        toast(message)
    }

    fun applyExitInfo(ip: String?, location: String?, isp: String?) {
        exitInfoLoading = false
        exitInfo = if (ip.isNullOrBlank()) null else ExitInfo(ip, location.orEmpty(), isp.orEmpty())
        if (screen == Screen.HOME || screen == Screen.PROFILE_DETAIL) render()
    }

    fun applyQuickPing(text: String?) {
        quickPingRunning = false
        val shown = when (text) {
            "connect" -> tr("Connect first", "ابتدا متصل شوید")
            "failed" -> tr("Core/HTTPS delay failed", "تأخیر هسته/HTTPS ناموفق بود")
            else -> text
        }
        quickPingResult = shown
        updateMetricValue(quickPingValue, shown ?: "—")
        positionQuickPingIcon()
        val pingColor = when {
            shown?.endsWith("ms") == true -> com.toclient.android.ui.PingColors.success(lightTheme)
            shown == null -> palette.textSecondary
            else -> com.toclient.android.ui.PingColors.error(lightTheme)
        }
        quickPingValue?.setTextColor(pingColor)
        if (shown != null && shown.endsWith("ms")) {
            updateMetricValue(gamingPingCellValue, shown)
            gamingPingCellValue?.setTextColor(pingColor)
        }
        val id = (connectionState as? ConnectionState.Connected)?.profileId?.value ?: selectedProfileId?.value
        if (id != null && text != "connect") {
            val result = if (shown != null && shown.endsWith("ms")) {
                val millis = shown.substringBefore(" ").toLongOrNull()
                if (millis != null && millis > 0) ProbeResult(ProbeStatus.SUCCESS, millis) else ProbeResult(ProbeStatus.FAILED)
            } else {
                ProbeResult(ProbeStatus.FAILED)
            }
            probeStore.record(id, ProbeKind.CORE, result)
        }
    }

    fun beginLatencyTest(total: Int) {
        latencyTesting = true
        latencyCancelRequested = false
        latencyTestCompleted = 0
        latencyTestTotal = total
        render()
    }

    fun noteLatencyStep(id: String) {
        latencyTestingProfileId = runCatching { ProfileId(id) }.getOrNull()
        latencyTestCompleted = (latencyTestCompleted + 1).coerceAtMost(latencyTestTotal)
        if (screen == Screen.PROFILES) render()
    }

    fun showPingFailure() { toast(tr("Ping test failed", "تست پینگ ناموفق بود")) }

    private fun cancelPingNow() {
        afterUpdate = null
        if (latencyTesting) {
            latencyCancelRequested = true
            probeStore.cancelBatch()
            probeBatchIds = emptyList()
            latencyTestJob?.cancel()
            latencyTestJob = null
            coreBridge?.onCancelLatencyTest()
        }
        latencyTestCompleted = 0
        latencyTestTotal = 0
        finishLatencyTest()
    }

    fun finishLatencyTest() {
        latencyTesting = false
        latencyTestingProfileId = null
        latencyCancelRequested = false
        latencySelectFastest = false
        probeStore.clearPending()
        render()
    }

    fun applyProbeResult(profileId: String, kind: String, generation: Int, code: String, millis: Long) {
        if (isFinishing) return
        val probeKind = ProbeKind.fromWire(kind) ?: return
        val result = ProfileProbeStore.fromWire(code, millis)
        if (!probeStore.accept(profileId, probeKind, generation, result)) return
        profiles.firstOrNull { it.id.value == profileId }?.let { manualPings.remember(it, subscriptions, probeKind, result) }
        noteProbeProgress(profileId)
    }

    fun isCurrentProbe(kind: String, generation: Int): Boolean =
        ProbeKind.fromWire(kind)?.let { probeStore.currentGeneration(it) == generation } == true

    fun noteProbeFinished(profileId: String, kind: String, generation: Int) {
        if (isFinishing) return
        val probeKind = ProbeKind.fromWire(kind) ?: return
        if (probeStore.currentGeneration(probeKind) != generation) return
        probeStore.finish(profileId, probeKind, generation)
        noteProbeProgress(profileId)
    }

    fun fastestProbe(kind: String): Pair<String, Long>? {
        val probeKind = ProbeKind.fromWire(kind) ?: return null
        return probeStore.fastest(probeBatchIds, probeKind)
    }

    fun showFastestSelection(profileId: String, millis: Long) {
        val name = profiles.firstOrNull { it.id.value == profileId }?.name ?: return
        toast(tr(
            "Selected $name · $millis ms",
            "$name انتخاب شد · $millis میلی‌ثانیه",
        ))
    }

    private fun noteProbeProgress(profileId: String) {
        latencyTestCompleted = (probeBatchIds.size - probeStorePendingCount()).coerceIn(0, latencyTestTotal)
        updateMetricValue(pingTestButton, tr(
            "Cancel · $latencyTestCompleted/$latencyTestTotal",
            "لغو · $latencyTestCompleted/$latencyTestTotal",
        ))
        val profile = profiles.firstOrNull { it.id.value == profileId } ?: return
        val labelView = window?.decorView?.findViewWithTag<TextView>("latency:$profileId") ?: return
        updateMetricValue(labelView, latencyLabel(profile))
        labelView.setTextColor(latencyColor(profile))
    }

    private fun probeStorePendingCount(): Int = probeBatchIds.count { probeStore.isPending(it) }

    fun latencyCancelled(): Boolean = latencyCancelRequested

    private fun realPayload(profile: VpnProfile): String {
        val value = displayConfig[profile.id.value]
        if (!value.isNullOrBlank()) return value
        if (coreBridge != null) {
            showError(IllegalStateException(tr(
                "This profile has no exportable configuration yet.",
                "این پروفایل هنوز پیکربندی قابل خروجی ندارد.",
            )))
        }
        return value.orEmpty()
    }

    internal val uiPalette: ToPalette get() = palette
    internal val uiPersian: Boolean get() = persian
    internal val uiLightTheme: Boolean get() = lightTheme
    internal val isGamingMode: Boolean get() = gamingMode
    internal val uiProfiles: List<VpnProfile> get() = profiles
    internal val uiSelectedProfileId: ProfileId? get() = selectedProfileId
    internal val uiConnectionState: ConnectionState get() = connectionState
    internal val uiSessionReady: Boolean get() = sessionReady
    internal val uiTraffic: TrafficSnapshot? get() = traffic
    internal val uiExitInfo: ExitInfo? get() = exitInfo
    internal val uiExitInfoLoading: Boolean get() = exitInfoLoading
    internal val uiConfigSearch: String get() = configurationSearch
    internal val uiLatencyTesting: Boolean get() = latencyTesting
    internal val uiLatencyCompleted: Int get() = latencyTestCompleted
    internal val uiLatencyTotal: Int get() = latencyTestTotal
    internal val uiSelectedSubscriptionId: SubscriptionId? get() = selectedSubscriptionId
    internal val uiBulkSelection get() = bulkSelection
    internal val uiScope get() = scope
    internal val uiHasCoreBridge: Boolean get() = coreBridge != null

    internal fun uiTr(en: String, fa: String): String = tr(en, fa)
    internal fun uiLs(id: Int, vararg args: Any): String = ls(id, *args)
    internal fun uiOpenDeveloperSupport() = openDeveloperProfile()
    internal fun uiSettingToggleRowBridge(
        icon: ToIcon,
        title: String,
        summary: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): View = settingToggleRow(icon, title, summary, checked, onChanged)
    internal fun uiSelectedProfile(): VpnProfile? = selectedProfile()
    internal fun uiConnectionProfile(): VpnProfile? = connectionProfile()
    internal fun uiIsProfileConnected(id: ProfileId): Boolean = isProfileConnected(id)
    internal fun uiSelectProfile(p: VpnProfile) = selectProfile(p)
    internal fun uiUpdateProfile(p: VpnProfile, success: (() -> Unit)? = null) = updateProfile(p, success)
    internal fun uiConnectOrDisconnect() = connectOrDisconnect()
    internal fun uiDisconnectRequested() = disconnectRequested()
    internal fun uiNavigateProfiles() = navigateRoot(Screen.PROFILES)
    internal fun uiOpenWireguardConfImport() {
        pendingDocument = PendingDocument.IMPORT
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, REQUEST_DOCUMENT)
    }
    internal fun uiStartQrScanner() = startQrScanner()
    internal fun uiImportConfig(value: String) = importConfig(value)
    internal fun uiShowImportTextDialog() = showConfigTextDialog(
        title = tr("Import WireGuard / AmneziaWG", "افزودن WireGuard / AmneziaWG"),
        description = tr(
            "Paste full [Interface]/[Peer] .conf text or a wireguard:// link.",
            "متن کامل فایل [Interface]/[Peer] یا لینک wireguard:// را وارد کنید.",
        ),
        placeholder = "[Interface]\nPrivateKey = …",
    )
    internal fun uiShowConfigActions(p: VpnProfile) = showConfigurationActions(p)
    internal fun uiShowConfigSearch() = showConfigurationSearch()
    internal fun uiClearConfigSearch() {
        configurationSearch = ""
        render()
    }
    internal fun uiShowConfigSort() = showConfigurationSort()
    internal fun uiSortLabel(): String = configurationSortLabel()
    internal fun uiShowPingChooser(candidates: List<VpnProfile>) = showPingTestChooser(candidates)
    internal fun uiCancelPingNow() = cancelPingNow()
    internal fun uiSetPingTestButton(btn: TextView) { pingTestButton = btn }
    internal fun uiVisibleConfigs(list: List<VpnProfile>): List<VpnProfile> = visibleConfigurations(list)
    internal fun uiLatencyLabel(p: VpnProfile): String = latencyLabel(p)
    internal fun uiLatencyColor(p: VpnProfile): Int = latencyColor(p)
    internal fun uiConfigSpecLine(p: VpnProfile): String = configurationSpecLine(p)
    internal fun uiDialogBuilder(title: String): AlertDialog.Builder = styledDialogBuilder(title)
    internal fun uiStyledInput(value: String, hint: String): EditText = styledInput(value, hint)
    internal fun uiFormField(parent: LinearLayout, title: String, input: EditText) = formField(parent, title, input)
    internal fun uiCheckRow(text: String, checked: Boolean): CheckBox = checkRow(text, checked)
    internal fun uiPrimaryButton(text: String, action: () -> Unit): TextView = primaryButton(text, action)
    internal fun uiSecondaryButton(text: String, danger: Boolean = false, action: () -> Unit): TextView = secondaryButton(text, danger, action)
    internal fun uiCompactAction(text: String, action: () -> Unit): TextView = compactAction(text, action)
    internal fun uiIconButton(icon: ToIcon, desc: String, action: () -> Unit): FrameLayout = iconButton(icon, desc, action)
    internal fun uiOverflowIconButton(desc: String, action: () -> Unit): FrameLayout = overflowIconButton(desc, action)
    internal fun uiIconTile(icon: ToIcon, compact: Boolean = false): FrameLayout = iconTile(icon, compact)
    internal fun uiStatusBadge(text: String, color: Int): TextView = statusBadge(text, color)
    internal fun uiSectionTitle(parent: LinearLayout, title: String, action: String? = null, onAction: (() -> Unit)? = null) = sectionTitle(parent, title, action, onAction)
    internal fun uiPageHeader(eyebrow: String, title: String, subtitle: String, icon: ToIcon, action: () -> Unit): View = pageHeader(eyebrow, title, subtitle, icon, action)
    internal fun uiEmptyCard(parent: LinearLayout, title: String, msg: String, btn: String, action: () -> Unit) = emptyCard(parent, title, msg, btn, action)
    internal fun uiLoadingCard(parent: LinearLayout, msg: String) = loadingCard(parent, msg)
    internal fun uiMessageCard(title: String, msg: String, accent: Int): View = messageCard(title, msg, accent)
    internal fun uiDivider(): View = divider()
    internal fun uiMicroHaptic(v: View) = microHaptic(v)
    internal fun uiFeedback(msg: String, icon: ToIcon) = showGlassFeedback(msg, icon)
    internal fun uiShowError(e: Throwable) = showError(e)
    internal fun uiFormatBytes(v: Long): String = formatBytes(v)
    internal fun uiFormatDuration(v: Long): String = formatDuration(v)
    internal fun uiTechnicalLabel(v: String): TextView = technicalLabel(v)
    internal fun uiStatisticsCard(title: String, active: Boolean, block: LinearLayout.() -> Unit): View = statisticsCard(title, active, block)
    internal fun uiMetricBlock(sym: String, caption: String, down: Boolean): View = metricBlock(sym, caption, down)
    internal fun uiTrafficTotalBlock(tv: TextView, caption: String): View = trafficTotalBlock(tv, caption)
    internal fun uiLiveDurationMetric(value: String, caption: String): View = liveDurationMetric(value, caption)
    internal fun uiDetailGroup(parent: LinearLayout, title: String, values: List<Pair<String, String>>) = detailGroup(parent, title, values)
    internal fun uiQuickPingControl(connected: Boolean): View = quickPingControl(connected)
    internal fun uiBindGamingPingValue(tv: TextView) { gamingPingCellValue = tv }
    internal fun uiQuickPingMs(): Pair<String, Int>? =
        quickPingResult?.takeIf { it.endsWith("ms") }?.let {
            it to com.toclient.android.ui.PingColors.success(lightTheme)
        }
    internal fun uiBindHomeRefs(
        orb: ConnectionOrbView,
        headline: TextView,
        supporting: TextView,
        liveCard: View,
        sparkline: LiveSpeedSparklineView,
        downTotal: TextView,
        upTotal: TextView,
        caption: TextView,
    ) {
        orbView = orb
        headlineView = headline
        supportingView = supporting
        liveSessionCard = liveCard
        speedSparklineView = sparkline
        totalDownloadValue = downTotal
        totalUploadValue = upTotal
        trafficCaption = caption
    }
    internal fun uiRestoreOrbMotion(orb: ConnectionOrbView, previousOrb: ConnectionOrbView?) {
        if (previousOrb != null) {
            orb.continueVisualsFrom(previousOrb)
        } else {
            orb.restoreMotionSnapshot(savedHomeOrbMotion)
        }
    }
    internal fun uiRecordRenderedHomeKey() { renderedHomeKey = homeStructureKey() }
    internal fun uiHasCoreInstaller(): Boolean = coreInstaller != null
    internal fun uiRender() = render()
    internal fun uiCommitModeSwitch(
        toGaming: Boolean,
        targetProfileId: ProfileId?,
        targetSubscriptionId: SubscriptionId?,
    ) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
        selectedProfile()?.let { current ->
            if (isGamingProfile(current)) prefs.putString(KEY_GAMING_PROFILE, current.id.value)
            else if (!current.id.value.startsWith("auto:")) prefs.putString(KEY_BYPASS_PROFILE, current.id.value)
        }
        gamingMode = toGaming
        selectedProfileId = targetProfileId
        selectedSubscriptionId = targetSubscriptionId
        prefs.putBoolean(KEY_GAMING_MODE, gamingMode).apply()
        targetProfileId?.let { coreBridge?.onSelectProfile(it) }
        persistSelection()
        render()
        showGlassFeedback(
            if (toGaming) tr("Gaming Mode active", "حالت گیمینگ فعال شد")
            else tr("Bypass Mode active", "حالت فیلترشکن فعال شد"),
            if (toGaming) ToIcon.GAMEPAD else ToIcon.SHIELD,
        )
    }

    companion object {
        var coreInstaller: ((MainActivity) -> com.toclient.ui.bridge.UiCoreBridge)? = null
        var corePreload: (() -> Unit)? = null
        internal const val DEVELOPER_URL = "https://doneat.pages.dev"
        internal fun developerIntent(): Intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                if (AppDistributionConfig.isPlayBuild) AppDistributionConfig.githubRepoUrl()
                else DEVELOPER_URL,
            ),
        )
        internal const val PREFS_NAME = "to_client_ui"
        internal const val KEY_GAMING_MODE = "gaming_mode"
        internal const val KEY_BYPASS_PROFILE_ID = "selected_bypass_profile"
        internal const val KEY_GAMING_PROFILE_ID = "selected_gaming_profile"
        private const val PREFS = PREFS_NAME
        private const val KEY_LIGHT = "light_theme"
        private const val KEY_ACCENT_THEME = "accent_theme"
        private const val KEY_PERSIAN = "persian"
        private const val KEY_SELECTED_PROFILE = "selected_profile"
        private const val KEY_SELECTED_SUBSCRIPTION = "selected_subscription"
        private const val KEY_SHOW_NOTIFICATION_TRAFFIC = "show_notification_traffic_totals"
        private const val KEY_GAMING_PROFILE = KEY_GAMING_PROFILE_ID
        private const val KEY_BYPASS_PROFILE = KEY_BYPASS_PROFILE_ID
        private const val REQUEST_VPN_CONSENT = 100
        private const val REQUEST_DOCUMENT = 101
        private const val REQUEST_NOTIFICATIONS = 102
        private const val MODE_BUTTON_TAG = "per_app_mode_button"
        private const val LOCAL_SOURCE_KEY = "__LOCAL__"
        private const val LATENCY_TEST_TIMEOUT_MILLIS = 15_000L
        private const val DAY_MILLIS = 86_400_000L
        const val EXTRA_FIXTURE = "to_ui_fixture"
    }
}