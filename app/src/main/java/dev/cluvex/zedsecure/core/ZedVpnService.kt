package dev.cluvex.zedsecure.core

import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.service.quicksettings.TileService
import dev.cluvex.zedsecure.core.AppLog as Log
import dev.amirzr.flutter_v2ray_client.v2ray.core.HevTunCore
import dev.cluvex.zedsecure.R
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.domain.config.LocalPorts
import dev.cluvex.zedsecure.domain.config.RoutingMigration
import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.RulesetItem
import dev.cluvex.zedsecure.domain.model.VpnBypassLan
import dev.cluvex.zedsecure.domain.model.VpnInterfaceAddress
import dev.cluvex.zedsecure.domain.config.XrayJsonBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

class ZedVpnService : VpnService() {
    @Volatile private var requestedAttempt: ServiceSessionRuntime.Attempt? = null
    @Volatile private var resourcesAttempt: ServiceSessionRuntime.Attempt? = null
    private val scope: CoroutineScope get() = checkNotNull(resourcesAttempt).scope
    @Volatile private var destroyed = false
    @Volatile private var lastStartId = 0
    // Main-thread stop commands for the same session share a single native cleanup.
    private var stoppingSession: Int? = null
    private var inheritedKillSwitch = false
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var remark: String = ""
    private val notifications by lazy { VpnNotifications(this) }

    private var stage: VpnNotifications.Stage = VpnNotifications.Stage.Preparing

    private var connectWhen: Long = 0L

    private var showSpeed: Boolean = true
    private val notificationTraffic = NotificationTrafficState()
    private var livePromotion: Boolean = true
    private var notifChip: dev.cluvex.zedsecure.domain.model.NotifChip =
        dev.cluvex.zedsecure.domain.model.NotifChip.Speed
    private var dnsTunnel: DnsTunnelController? = null
    private var masterDns: MasterDnsController? = null
    private var ssh: SshController? = null
    private var singBox: SingBoxEngine? = null
    private var amneziaWg: AmneziaWgEngine? = null

    private var singBoxLastUp = 0L
    private var singBoxLastDown = 0L
    private var socksShim: SocksTunBridge? = null
    private var kind: String = VpnManager.KIND_XRAY

    private var outerSsh: SshController? = null
    private var outerDnsTunnel: DnsTunnelController? = null
    private var crossOuterKind: String? = null
    private var crossInnerKind: String? = null

    @Volatile private var userStop = false
    private var killSwitchEnabled = false

    private var killSwitchActive = false

    private var connected = false

    private var proxyOnly = false

    private var autoSelectSession = false
    private var networkWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var sessionNetworkWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var sessionNetworkJob: Job? = null
    private var networkTypeWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var networkTypeJob: Job? = null
    @Volatile private var builtNetworkType: String? = null
    @Volatile private var swappingCore = false
    private var handshakeWakeLock: android.os.PowerManager.WakeLock? = null

    private var hevIpv4: String = VpnInterfaceAddress.Option2.ipv4Client
    private var hevIpv6: String? = null
    private var hevLogLevel: String = HevTunCore.DEFAULT_LOG_LEVEL
    private var hevRwTimeout: String = HevTunCore.DEFAULT_RW_TIMEOUT

    private var useZepTun: Boolean = true
    private var usesHevCarrier = false
    @Volatile private var appGuard: FlowGuard? = null

    override fun attachBaseContext(base: Context) {
        val tag = SettingsRepository.readLanguageTag(base)
        super.attachBaseContext(dev.cluvex.zedsecure.core.platform.LocaleManager.wrap(base, tag))
    }

    override fun onCreate() {
        super.onCreate()
        notifications.createChannel()
        VpnSocketGuard.service = this
        XrayController.warmUp(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent?.getStringExtra(VpnManager.EXTRA_COMMAND)
        if (command == VpnManager.CMD_STOP &&
            intent.getIntExtra(VpnManager.EXTRA_SESSION_ID, VpnManager.status.value.sessionId) != VpnManager.status.value.sessionId) {
            return START_STICKY
        }
        if (command == VpnManager.CMD_START &&
            intent.getIntExtra(VpnManager.EXTRA_SESSION_ID, VpnManager.status.value.sessionId) != VpnManager.status.value.sessionId) {
            configHandoff(intent)?.let { runCatching { it.delete() } }
            if (requestedAttempt == null && resourcesAttempt == null) stopSelfResult(startId)
            return START_STICKY
        }
        val stateAtDelivery = VpnManager.status.value
        if (stateAtDelivery.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting &&
            (command == VpnManager.CMD_START_ACTIVE ||
                command == VpnManager.CMD_REFRESH_NOTIFICATION_THEME ||
                intent?.action == VpnNotifications.ACTION_PAUSE ||
                intent?.action == VpnNotifications.ACTION_RESUME ||
                intent?.action == VpnNotifications.ACTION_RECONNECT ||
                intent?.action == VpnService.SERVICE_INTERFACE)) {
            lastStartId = startId
            requestStop(startId)
            return START_NOT_STICKY
        }
        lastStartId = startId
        if (intent?.action == VpnNotifications.ACTION_RESUME && remark.isBlank()) {
            remark = VpnNotifications.pausedRemark(this)
        }

        if (command != VpnManager.CMD_STOP) {
            val wentForeground = runCatching {
                startInForeground(
                    if (connected && VpnManager.status.value.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Connected)
                        currentConnectedNotification() else connectingNotification(),
                )
            }.isSuccess
            if (!wentForeground) {
                Log.w(TAG, "could not enter the foreground; standing down")
                VpnManager.onError(getString(R.string.engine_missing_config))
                stopSelf()
                return START_NOT_STICKY
            }
        }
        when {
            command == VpnManager.CMD_START && intent != null -> {
                pauseRequested = false
                VpnNotifications.clearPausedState(this)
                val statusId = intent.getIntExtra(VpnManager.EXTRA_SESSION_ID, VpnManager.status.value.sessionId)
                if (statusId != VpnManager.status.value.sessionId) return START_STICKY
                if (VpnManager.status.value.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting) {
                    configHandoff(intent)?.let { runCatching { it.delete() } }
                    requestStop(startId)
                    return START_NOT_STICKY
                }
                stoppingSession = null
                val attempt = ServiceSessionRuntime.begin(statusId)
                requestedAttempt = attempt
                val handoff = configHandoff(intent)
                enqueueSession(attempt) {
                if (!prepareAttempt(attempt)) return@enqueueSession
                val config = intent.getStringExtra(VpnManager.EXTRA_CONFIG)
                    ?: handoff?.let { file ->
                        runCatching { file.readText() }.getOrNull()
                    }
                remark = intent.getStringExtra(VpnManager.EXTRA_REMARK).orEmpty()
                val socksPort = intent.getIntExtra(VpnManager.EXTRA_SOCKS_PORT, LocalPorts.XRAY_SOCKS)
                kind = intent.getStringExtra(VpnManager.EXTRA_KIND) ?: VpnManager.KIND_XRAY
                proxyOnly = intent.getBooleanExtra(VpnManager.EXTRA_PROXY_ONLY, false)
                if (config.isNullOrBlank()) {
                    VpnManager.onError(getString(R.string.engine_missing_config))
                    stopEverything()
                    return@enqueueSession
                }

                if (Ikev2Controller.isActive) Ikev2Controller.stop(this)

                resetSessionState()
                stage = VpnNotifications.Stage.Preparing
                startInForeground(connectingNotification())
                startTunnel(config, socksPort, kind)
                }.invokeOnCompletion { runCatching { handoff?.delete() } }
            }
            command == VpnManager.CMD_STOP -> requestStop(startId)

            command == VpnManager.CMD_START_ACTIVE -> {
                pauseRequested = false
                VpnNotifications.clearPausedState(this)
                startActiveProfile(allowProxyOnly = true)
            }

            intent?.action == VpnNotifications.ACTION_PAUSE -> pauseGamingTunnel(startId)

            intent?.action == VpnNotifications.ACTION_RESUME -> resumePausedGamingProfile()

            intent?.action == VpnNotifications.ACTION_RECONNECT -> {
                pauseRequested = false
                VpnNotifications.clearPausedState(this)
                reconnectActiveProfile()
            }

            command == VpnManager.CMD_REFRESH_NOTIFICATION_THEME -> Unit

            intent?.action == VpnService.SERVICE_INTERFACE -> {
                pauseRequested = false
                VpnNotifications.clearPausedState(this)
                startActiveProfile(allowProxyOnly = false)
            }

            intent == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isAlwaysOn ->
                startActiveProfile(allowProxyOnly = false)
            else -> requestStop(startId)
        }
        return START_STICKY
    }

    private fun configHandoff(intent: Intent): java.io.File? =
        intent.getStringExtra(VpnManager.EXTRA_CONFIG_PATH)?.let { path ->
            runCatching {
                java.io.File(path).takeIf {
                    it.name.startsWith("pending-config-") && it.extension == "json" &&
                        it.canonicalFile.parentFile == filesDir.canonicalFile
                }
            }.getOrNull()
        }

    private fun startActiveProfile(allowProxyOnly: Boolean) {
        val state = VpnManager.status.value.state
        if (state.isActive || state.isTransitioning) {
            startInForeground(if (connected) currentConnectedNotification() else connectingNotification())
            return
        }
        restartActiveProfile(allowProxyOnly)
    }

    private fun reconnectActiveProfile() {
        restartActiveProfile(allowProxyOnly = true)
    }

    private fun pauseGamingTunnel(startId: Int) {
        val prefs = getSharedPreferences("to_client_ui", Context.MODE_PRIVATE)
        val gamingActive = VpnNotifications.isSessionGaming(this)
        val status = VpnManager.status.value
        if (!gamingActive || (!connected && !status.state.isActive && !status.state.isTransitioning)) {
            pauseRequested = false
            VpnNotifications.clearPausedState(this)
            requestStop(startId)
            return
        }
        val profileId = status.runningProfile?.id ?: prefs.getString("selected_gaming_profile", null)
        val savedRemark = remark.ifBlank { status.serverName.orEmpty() }
        val savedProto = protocolLabel()
        VpnNotifications.savePausedState(
            this,
            remark = savedRemark,
            protocol = savedProto,
            profileId = profileId,
        )
        pauseRequested = true
        requestStop(startId)
    }

    private fun resumePausedGamingProfile() {
        val savedProfileId = VpnNotifications.pausedProfileId(this)
        val savedRemark = VpnNotifications.pausedRemark(this)
        pauseRequested = false
        VpnNotifications.clearPausedState(this)

        val prefs = getSharedPreferences("to_client_ui", Context.MODE_PRIVATE)
        val targetId = savedProfileId ?: prefs.getString("selected_gaming_profile", null)
        prefs.edit().putBoolean("gaming_mode", true).apply()

        stoppingSession = null
        val attempt = ServiceSessionRuntime.begin(VpnManager.status.value.sessionId)
        com.toclient.integration.ZedSecureCoreBridge.supersedeAutomaticRetry()
        val requestGeneration = com.toclient.integration.ConnectionRequestOwnership.begin()
        requestedAttempt = attempt
        enqueueSession(attempt) {
            if (!prepareAttempt(attempt)) return@enqueueSession
            if (Ikev2Controller.isActive) Ikev2Controller.stop(this)
            resetSessionState()
            val container = (application as dev.cluvex.zedsecure.ZedSecureApp).container
            val all = container.configRepository.profiles.value
            val gamingProfile = all.firstOrNull { it.id == targetId && it.isWireguardFamily }
                ?: all.firstOrNull { it.isWireguardFamily }
            remark = gamingProfile?.name ?: savedRemark
            kind = VpnManager.KIND_XRAY
            proxyOnly = false
            stage = VpnNotifications.Stage.Preparing
            startInForeground(connectingNotification())

            if (gamingProfile == null) {
                VpnManager.onError(getString(R.string.select_config_first))
                stopEverything()
                return@enqueueSession
            }
            prefs.edit()
                .putBoolean("gaming_mode", true)
                .putString("selected_gaming_profile", gamingProfile.id)
                .apply()

            val plan = StartPlanner(this@ZedVpnService).plan(gamingProfile, allowProxyOnly = true)
            if (!attempt.isCurrent()) return@enqueueSession
            if (!com.toclient.integration.ConnectionRequestOwnership.isCurrent(requestGeneration)) {
                stopEverything()
                return@enqueueSession
            }
            when (plan) {
                is StartPlanner.Plan.Start -> {
                    if (!attempt.isCurrent()) return@enqueueSession
                    attempt.statusSessionId = VpnManager.beginStartingSession(plan.remark, plan.profileSnapshot, plan.memberSnapshots)
                    remark = plan.remark
                    kind = plan.kind
                    proxyOnly = plan.proxyOnly
                    startTunnel(plan.configJson, plan.socksPort, plan.kind)
                }
                is StartPlanner.Plan.Ikev2 -> {
                    VpnManager.onError(getString(R.string.engine_ikev2_needs_app))
                    stopEverything()
                }
                is StartPlanner.Plan.Failure -> {
                    VpnManager.onError(plan.message)
                    stopEverything()
                }
            }
        }
    }

    private fun restartActiveProfile(allowProxyOnly: Boolean) {
        stoppingSession = null
        val attempt = ServiceSessionRuntime.begin(VpnManager.status.value.sessionId)
        com.toclient.integration.ZedSecureCoreBridge.supersedeAutomaticRetry()
        val requestGeneration = com.toclient.integration.ConnectionRequestOwnership.begin()
        requestedAttempt = attempt
        enqueueSession(attempt) {
        if (!prepareAttempt(attempt)) return@enqueueSession
        if (Ikev2Controller.isActive) Ikev2Controller.stop(this)
        resetSessionState()
        val container = (application as dev.cluvex.zedsecure.ZedSecureApp).container
        remark = container.configRepository.activeProfile()?.name.orEmpty()
        kind = VpnManager.KIND_XRAY
        proxyOnly = false
        stage = VpnNotifications.Stage.Preparing

        startInForeground(connectingNotification())
            val plan = StartPlanner(this@ZedVpnService).planActive(allowProxyOnly)
            if (!attempt.isCurrent()) return@enqueueSession
            if (!com.toclient.integration.ConnectionRequestOwnership.isCurrent(requestGeneration)) {
                stopEverything()
                return@enqueueSession
            }
            when (plan) {
                is StartPlanner.Plan.Start -> {
                    if (!attempt.isCurrent()) return@enqueueSession
                    attempt.statusSessionId = VpnManager.beginStartingSession(plan.remark, plan.profileSnapshot, plan.memberSnapshots)
                    remark = plan.remark
                    kind = plan.kind
                    proxyOnly = plan.proxyOnly
                    startTunnel(plan.configJson, plan.socksPort, plan.kind)
                }
                is StartPlanner.Plan.Ikev2 -> {
                    VpnManager.onError(getString(R.string.engine_ikev2_needs_app))
                    stopEverything()
                }
                is StartPlanner.Plan.Failure -> {
                    VpnManager.onError(plan.message)
                    stopEverything()
                }
            }
        }
    }

    private fun startTunnel(configJson: String, socksPort: Int, kind: String) {
        if (!sessionCurrent()) return
        acquireHandshakeWakeLock()
        val settings = SettingsRepository(this).settings.value
        killSwitchEnabled = settings.killSwitch
        userStop = false
        killSwitchActive = false
        connected = false
        showSpeed = settings.speedInNotification
        livePromotion = settings.liveNotification
        notifChip = settings.notifChip
        val iface = settings.vpnInterfaceAddress
        hevIpv4 = iface.ipv4Client
        hevIpv6 = if (settings.enableIpv6) iface.ipv6Client else null
        appGuard = if (proxyOnly) null else FlowGuard.forApps(this, settings)
        useZepTun = settings.useZepTun && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && appGuard == null
        if (settings.useZepTun && appGuard != null) {
            LogBus.append("I/tun split tunneling is on, so hev carries the tunnel: zeptun cannot check which app opened a connection")
        }
        hevLogLevel = settings.hevTunLogLevel.value
        hevRwTimeout = settings.hevTunRwTimeout

        if (proxyOnly) {
            if (kind == VpnManager.KIND_XRAY) { startProxyOnly(configJson, socksPort); return }
            proxyOnly = false
        }

        if (kind == VpnManager.KIND_SINGBOX) { startSingBox(configJson, settings); return }
        if (kind == VpnManager.KIND_AMNEZIAWG) { startAmneziaWg(configJson, settings); return }

        val dnsInChain = kind == VpnManager.KIND_DNS_TUNNEL || kind == VpnManager.KIND_MASTERDNS ||
            (kind == VpnManager.KIND_CROSS_CHAIN && crossChainHasDnsTunnel(configJson))
        val tunMtu = if (dnsInChain) 1280
        else settings.vpnMtu.coerceIn(1000, 9000)

        val bypassLan = shouldBypassLan(settings, configJson, kind)

        val descriptor = try {
            createOwnedTun {
            Builder().apply {
                setSession(remark.ifBlank { "TO Client" })
                setMtu(tunMtu)

                addAddress(iface.ipv4Router, 30)
                if (settings.enableIpv6) addAddress(iface.ipv6Router, 126)
                addLanAwareRoutes(bypassLan, settings.enableIpv6, extraExcluded = settings.tunExcludedCidrs)
                applyAppRules(settings)

                if (kind == VpnManager.KIND_XRAY) {
                    val vpnDns = if (settings.localDnsEnabled) emptyList()
                    else vpnDnsServers(settings.vpnDns, settings.enableIpv6)
                    if (vpnDns.isNotEmpty()) vpnDns.forEach { runCatching { addDnsServer(it) } }
                    else addDnsServersFrom(configJson)
                } else {
                    val primary = if (settings.remoteDnsMode == "custom") {
                        settings.remoteDnsPrimary.ifBlank { "8.8.8.8" }
                    } else "8.8.8.8"
                    val fallback = if (settings.remoteDnsMode == "custom") {
                        settings.remoteDnsFallback.ifBlank { "1.1.1.1" }
                    } else "1.1.1.1"
                    runCatching { addDnsServer(primary) }
                    runCatching { addDnsServer(fallback) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
            }.establish()
            }
        } catch (e: Exception) {
            Log.e(TAG, "establish failed", e)
            null
        }
        if (descriptor == null) {
            VpnManager.onError(getString(R.string.engine_no_interface))
            stopEverything()
            return
        }
        if (!sessionCurrent()) { runCatching { descriptor.close() }; return }
        val previousTun = tun
        tun = descriptor
        runCatching { previousTun?.close() }
        inheritedKillSwitch = false
        advance(VpnNotifications.Stage.Interface)

        VpnManager.setActiveKind(kind)

        when (kind) {
            VpnManager.KIND_DNS_TUNNEL -> startDnsTunnel(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_MASTERDNS -> startMasterDns(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_SSH -> startSsh(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_CROSS_CHAIN -> startCrossChain(configJson, descriptor, tunMtu, settings)
            else -> startXray(configJson, socksPort, descriptor, tunMtu)
        }
    }

    private var installedShutdownCallback: (() -> Unit)? = null

    private fun sessionCurrent(): Boolean =
        !destroyed && ServiceSessionRuntime.executing()?.let {
            it === resourcesAttempt && it.isCurrent()
        } == true

    private fun prepareAttempt(attempt: ServiceSessionRuntime.Attempt): Boolean {
        ServiceSessionRuntime.claimResources(this) { cleanupResources() }
        val keepBlockingTun = killSwitchActive && killSwitchEnabled && tun != null
        stopEngines()
        if (!keepBlockingTun) {
            runCatching { tun?.close() }
            tun = null
        }
        if (!attempt.isCurrent() || destroyed) {
            ServiceSessionRuntime.invalidate(attempt)
            return false
        }
        resourcesAttempt = attempt
        inheritedKillSwitch = keepBlockingTun
        userStop = false
        resetSessionState()
        installedShutdownCallback = ownedCallback { onTunnelFailed(null) }
        XrayController.onCoreShutdown = installedShutdownCallback
        return true
    }

    private fun ownedCallback(action: () -> Unit): () -> Unit {
        val attempt = checkNotNull(ServiceSessionRuntime.executing())
        return { enqueueSession(attempt, action); Unit }
    }

    private fun enqueueSession(attempt: ServiceSessionRuntime.Attempt, action: () -> Unit) =
        ServiceSessionRuntime.enqueue(attempt) {
            try { action() }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (error: Exception) {
                Log.e(TAG, "session operation failed", error)
                if (sessionCurrent()) onTunnelFailed(getString(R.string.engine_failed_tunnel))
            }
        }

    private fun createOwnedTun(create: () -> ParcelFileDescriptor?): ParcelFileDescriptor? =
        ServiceSessionRuntime.createNativeResource(checkNotNull(ServiceSessionRuntime.executing()), create) {
            runCatching { it?.close() }
        }

    private fun ownedTunFactory(): (VpnService.Builder) -> ParcelFileDescriptor? {
        val attempt = checkNotNull(ServiceSessionRuntime.executing())
        return { builder ->
            ServiceSessionRuntime.createNativeResource(attempt, { builder.establish() }) {
                runCatching { it?.close() }
            }
        }
    }

    private fun ownedSessionPredicate(): () -> Boolean {
        val attempt = checkNotNull(ServiceSessionRuntime.executing())
        return { !destroyed && attempt.isCurrent() }
    }

    private fun <T> ownedCallback(action: (T) -> Unit): (T) -> Unit {
        val attempt = checkNotNull(ServiceSessionRuntime.executing())
        return { value -> enqueueSession(attempt) { action(value) }; Unit }
    }

    private fun startSsh(
        configJson: String,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val sshProfile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.cluvex.zedsecure.domain.config.SshProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad SSH config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_ssh))
            stopEverything(); return
        }
        scope.launch {
            val controller = SshController(
                profile = sshProfile,
                cipher = appSettings.sshCipher,
                compression = appSettings.sshCompression,
                listenPort = LocalPorts.SSH,
                maxListenPort = LocalPorts.SSH_MAX,
                hostKeyVerifier = sshHostVerifier(),
            )
            ssh = controller
            val port = controller.start()
            if (!sessionCurrent()) return@launch
            if (port < 0) {
                VpnManager.onError(engineFailed(R.string.engine_failed_ssh, controller.lastError))
                stopEverything(); return@launch
            }
            val dns = if (appSettings.remoteDnsMode == "custom") appSettings.remoteDnsPrimary.ifBlank { "8.8.8.8" } else "8.8.8.8"
            val shim = SocksTunBridge("127.0.0.1", SHIM_PORT, "127.0.0.1", port, dnsHost = dns)
            socksShim = shim
            if (shim.start() && bridge(descriptor, SHIM_PORT, tunMtu, udpOverTcp = true)) {
                finishConnected()
            } else {
                stopEverything()
            }
        }
    }

    private fun startDnsTunnel(
        configJson: String,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val dnsProfile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.cluvex.zedsecure.domain.config.DnsTunnelProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad DNS-tunnel config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_dnstunnel))
            stopEverything(); return
        }
        val pool = if (appSettings.dnsPoolEnabled) {
            appSettings.dnsPoolText.split('\n', ',').map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } else emptyList()
        val controller = DnsTunnelController(
            dnsProfile,
            listenPort = LocalPorts.DNS_TUNNEL,
            maxListenPort = LocalPorts.DNS_TUNNEL_MAX,
            pool = pool,
            poolFullVerification = appSettings.dnsPoolFullVerification,
        )
        dnsTunnel = controller
        val port = controller.start()
        if (port < 0) {
            VpnManager.onError(engineFailed(R.string.engine_failed_dnstunnel, controller.lastError))
            stopEverything(); return
        }

        val upstreamPort = if (dnsProfile.sshEnabled && dnsProfile.sshHost.isNotBlank()) {
            val sshProfile = dev.cluvex.zedsecure.domain.config.SshProfile(
                host = dnsProfile.sshHost,
                port = dnsProfile.sshPort,
                username = dnsProfile.sshUsername,
                authType = dnsProfile.sshAuthType,
                password = dnsProfile.sshPassword,
                privateKey = dnsProfile.sshPrivateKey,
                keyPassphrase = dnsProfile.sshKeyPassphrase,
            )
            val sshController = SshController(
                profile = sshProfile,
                cipher = appSettings.sshCipher,
                compression = appSettings.sshCompression,
                listenPort = LocalPorts.SSH_OVER_DNS,
                maxListenPort = LocalPorts.SSH_OVER_DNS_MAX,
                proxySocksHost = "127.0.0.1",
                proxySocksPort = port,
                proxySocksUser = dnsProfile.socksUser,
                proxySocksPass = dnsProfile.socksPass,
                hostKeyVerifier = sshHostVerifier(),
            )
            ssh = sshController
            val sshPort = sshController.start()
            if (sshPort < 0) {
                VpnManager.onError(engineFailed(R.string.engine_failed_ssh_over_dns, sshController.lastError))
                stopEverything(); return
            }
            Log.i(TAG, "DNS+SSH: SSH SOCKS on $sshPort (via DNS tunnel $port)")
            sshPort
        } else {
            port
        }

        val dns = if (appSettings.remoteDnsMode == "custom") appSettings.remoteDnsPrimary.ifBlank { "8.8.8.8" } else "8.8.8.8"
        val shim = SocksTunBridge("127.0.0.1", SHIM_PORT, "127.0.0.1", upstreamPort, dnsHost = dns)
        socksShim = shim
        if (!shim.start() || !bridge(descriptor, SHIM_PORT, tunMtu, udpOverTcp = true)) {
            stopEverything(); return
        }

        if (!TunnelReadiness.verify(SHIM_PORT)) {
            VpnManager.onError(getString(R.string.dns_tunnel_unreachable))
            stopEverything(); return
        }
        finishConnected()
    }

    private fun startMasterDns(
        configJson: String,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val profile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.cluvex.zedsecure.domain.config.MasterDnsProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad MasterDNS config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_masterdns))
            stopEverything(); return
        }

        val effective = if (appSettings.dnsGlobalResolverEnabled && appSettings.dnsGlobalResolvers.isNotBlank()) {
            profile.copy(resolvers = appSettings.dnsGlobalResolvers)
        } else profile
        val pool = if (appSettings.dnsPoolEnabled) {
            appSettings.dnsPoolText.split('\n', ',').map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } else emptyList()
        val controller = MasterDnsController(
            effective, filesDir,
            listenPort = LocalPorts.MASTER_DNS,
            maxListenPort = LocalPorts.MASTER_DNS_MAX,
            pool = pool,
            poolFullVerification = appSettings.dnsPoolFullVerification,
        )
        masterDns = controller
        val port = controller.start()
        if (port < 0) {
            if (controller.stopped) return
            VpnManager.onError(masterDnsError(controller))
            stopEverything(); return
        }

        if (!controller.awaitReady(MASTERDNS_IDLE_TIMEOUT_MS, MASTERDNS_MAX_WAIT_MS)) {
            if (controller.stopped) return
            VpnManager.onError(masterDnsError(controller))
            stopEverything(); return
        }
        val dns = if (appSettings.remoteDnsMode == "custom") appSettings.remoteDnsPrimary.ifBlank { "8.8.8.8" } else "8.8.8.8"
        val shim = SocksTunBridge("127.0.0.1", SHIM_PORT, "127.0.0.1", port, dnsHost = dns)
        socksShim = shim
        if (shim.start() && bridge(descriptor, SHIM_PORT, tunMtu, udpOverTcp = true)) {
            finishConnected()
        } else {
            stopEverything()
        }
    }

    private fun masterDnsError(c: MasterDnsController): String = when (val f = c.failure) {
        is MasterDnsController.Failure.NoUsableResolver ->
            getString(R.string.masterdns_no_resolver, f.tried)
        is MasterDnsController.Failure.SessionRefused ->
            getString(R.string.masterdns_session_refused, f.usable, f.reason.ifBlank { "—" })
        is MasterDnsController.Failure.Stalled ->
            getString(R.string.masterdns_stalled, f.checked, f.total, f.usable)
        is MasterDnsController.Failure.Other ->
            getString(R.string.masterdns_failed_reason, f.reason.take(200))
        null -> getString(R.string.masterdns_failed)
    }

    private fun startSingBox(configJson: String, appSettings: AppSettings) {
        VpnManager.setActiveKind(kind)
        advance(VpnNotifications.Stage.Engine)
        val engine = SingBoxEngine(
            service = this,
            session = remark,
            settings = appSettings,
            onLog = ownedCallback { line: String -> LogBus.append(line) },
            onStopped = ownedCallback { reason: String? -> onTunnelFailed(reason) },
            createTun = ownedTunFactory(),
            sessionCurrent = ownedSessionPredicate(),
        )
        singBox = engine
        singBoxLastUp = 0L
        singBoxLastDown = 0L
        scope.launch {
            try {
                engine.start(configJson)
            } catch (e: Exception) {
                Log.e(TAG, "sing-box failed to start", e)
                VpnManager.onError(engineFailed(R.string.engine_singbox_failed, e.message))
                stopEverything()
                return@launch
            }
            if (!sessionCurrent()) return@launch
            VpnManager.activeSocksPort = runCatching {
                dev.cluvex.zedsecure.domain.config.SingBoxConfigs.prepareForDevice(configJson).socksPort
            }.getOrNull()
            advance(VpnNotifications.Stage.Tunnel)
            finishConnected()
        }
    }

    private fun startAmneziaWg(rawConfig: String, appSettings: AppSettings) {
        VpnManager.setActiveKind(kind)
        advance(VpnNotifications.Stage.Engine)
        val engine = AmneziaWgEngine(
            service = this,
            session = remark,
            settings = appSettings,
            onTunEstablished = { descriptor ->
                val previousTun = tun
                tun = descriptor
                runCatching { previousTun?.close() }
                inheritedKillSwitch = false
                advance(VpnNotifications.Stage.Interface)
            },
            createTun = ownedTunFactory(),
            applyAppRules = { s -> applyAppRules(s) },
            addLanRoutes = { bypassLan, ipv6, extraExcluded ->
                addLanAwareRoutes(bypassLan, ipv6, extraExcluded = extraExcluded)
            },
            sessionCurrent = ownedSessionPredicate(),
        )
        amneziaWg = engine
        scope.launch {
            try {
                engine.start(rawConfig)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Log.e(TAG, "AmneziaWG failed to start", t)
                val reason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                VpnManager.onError(engineFailed(R.string.engine_amneziawg_failed, reason))
                stopEverything()
                return@launch
            }
            if (!sessionCurrent()) return@launch
            advance(VpnNotifications.Stage.Tunnel)
            finishConnected()
        }
    }

    private fun engineFailed(res: Int, reason: String?): String =
        reason?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { getString(R.string.engine_failed_with_reason, getString(res), it.take(240)) }
            ?: getString(res)

    private fun coreStartError(): String {
        val raw = XrayController.lastError ?: return getString(R.string.core_start_failed)

        Regex("failed to (?:check|load) code ([^ ]+) from ([^ :]+)").find(raw)?.let { m ->
            return getString(R.string.core_geo_code_missing, m.groupValues[1], m.groupValues[2])
        }

        Regex("failed to open (geoip[^ :]*\\.dat|geosite[^ :]*\\.dat)").find(raw)?.let { m ->
            return getString(R.string.core_geo_file_missing, m.groupValues[1])
        }
        return getString(R.string.core_start_failed_reason, raw.take(240))
    }

    private fun startProxyOnly(configJson: String, socksPort: Int) {
        killSwitchEnabled = false
        VpnManager.setActiveKind(kind)
        advance(VpnNotifications.Stage.Engine)
        if (!XrayController.start(configJson)) {
            VpnManager.onError(coreStartError())
            stopEverything()
            return
        }
        onXrayStarted()
        VpnManager.activeSocksPort = socksPort
        finishConnected()
    }

    private fun vpnDnsServers(value: String, ipv6: Boolean): List<String> =
        value.split(',', ' ', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() && XrayJsonBuilder.isIpLiteral(it) }
            .filter { ipv6 || !it.contains(':') }
            .distinct()

    private fun startXray(configJson: String, socksPort: Int, descriptor: ParcelFileDescriptor, tunMtu: Int) {
        if (!XrayController.start(configJson)) {
            VpnManager.onError(coreStartError())
            stopEverything()
            return
        }
        onXrayStarted()

        if (!bridge(descriptor, socksPort, tunMtu, pipeline = true, socksAuth = socksAuthFromConfig(configJson, socksPort))) return
        VpnManager.activeSocksPort = socksPort
        finishConnected()
    }

    private fun onXrayStarted() {
        autoSelectSession = AutoSelect.activate()
        if (!autoSelectSession) return
        LogBus.append("I/Auto-select: started over ${AutoSelect.session.value?.memberProfiles?.size ?: 0} servers")
        watchNetworkChanges()
    }

    private fun pollAutoSelect() {
        val events = AutoSelect.poll()
        val session = AutoSelect.session.value ?: return
        val container = (application as dev.cluvex.zedsecure.ZedSecureApp).container
        val selectedId = session.selectedProfileId ?: return
        container.configRepository.rememberAutoSelectPick(session.profileId, selectedId)
        val name = container.configRepository.profile(selectedId)?.name ?: return
        val label = getString(R.string.auto_notif_remark, name)
        if (label != remark) {
            remark = label
            VpnManager.onConnected(remark)
        }
        events.forEach { e ->
            val from = session.memberProfiles[e.from]?.let { container.configRepository.profile(it)?.name } ?: e.from
            val to = session.memberProfiles[e.to]?.let { container.configRepository.profile(it)?.name } ?: e.to
            LogBus.append("I/Auto-select: ${e.reason} $from -> $to")
        }
    }

    private fun watchNetworkChanges() {
        if (networkWatch != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val attempt = checkNotNull(resourcesAttempt)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null
            private var pending: Job? = null

            override fun onAvailable(network: android.net.Network) {
                if (!attempt.isCurrent()) return
                val previous = current
                current = network

                if (previous == null || previous == network) return
                pending?.cancel()

                pending = attempt.scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    LogBus.append("I/Auto-select: network changed, re-measuring every server")
                    AutoSelect.networkChanged()
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkWatch = callback }
            .onFailure { Log.w(TAG, "network watch unavailable", it) }
    }

    private fun stopAutoSelectSession() {
        networkWatch?.let { cb ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkWatch = null
        if (autoSelectSession) AutoSelect.end()
        autoSelectSession = false
    }

    private fun socksAuthFromConfig(configJson: String, socksPort: Int): Pair<String, String>? {
        runCatching {
            val inbounds = JSONObject(configJson).optJSONArray("inbounds") ?: return@runCatching
            for (i in 0 until inbounds.length()) {
                val inbound = inbounds.optJSONObject(i) ?: continue
                if (inbound.optString("protocol") != "socks") continue
                val port = inbound.optInt("port", -1)
                if (port != socksPort && inbound.optString("tag") != "socks") continue
                val settings = inbound.optJSONObject("settings") ?: continue
                if (settings.optString("auth") != "password") continue
                val first = settings.optJSONArray("accounts")?.optJSONObject(0) ?: continue
                val user = first.optString("user")
                val pass = first.optString("pass")
                if (user.isNotEmpty()) return user to pass
            }
        }
        return null
    }

    private fun bridge(
        descriptor: ParcelFileDescriptor,
        socksPort: Int,
        tunMtu: Int,
        udpOverTcp: Boolean = false,
        pipeline: Boolean = false,
        socksAuth: Pair<String, String>? = null,
    ): Boolean {
        if (!sessionCurrent()) return false
        advance(VpnNotifications.Stage.Engine)

        val startHev = {
            usesHevCarrier = true
            HevTunCore.start(
                context = this,
                tun = descriptor,
                socksPort = socksPort,
                mtu = tunMtu,
                ipv4 = hevIpv4,
                ipv6 = hevIpv6,
                preferIpv6 = hevIpv6 != null,
                udpOverTcp = udpOverTcp,
                socksUser = socksAuth?.first,
                socksPass = socksAuth?.second,
                pipeline = pipeline,
                logLevel = hevLogLevel,
                rwTimeout = hevRwTimeout,
                flowCheck = appGuard,
            )
        }
        var onZepTun = false
        usesHevCarrier = false
        LogBus.append("I/tun bridge port=$socksPort auth=${socksAuth != null} zeptun=$useZepTun")
        val ok = if (useZepTun) {
            onZepTun = ZepTunCore.start(
                service = this,
                tun = descriptor,
                socksPort = socksPort,
                mtu = tunMtu,
                ipv4 = hevIpv4,
                ipv6 = hevIpv6,
                udpOverTcp = udpOverTcp,
                socksUser = socksAuth?.first,
                socksPass = socksAuth?.second,
                pipeline = pipeline,
                logLevel = hevLogLevel,
                rwTimeout = hevRwTimeout,
            )
            if (onZepTun) {
                LogBus.append("I/tun zeptun ${ZepTunCore.version} carrying the tunnel")
                true
            } else {
                Log.w(TAG, "zeptun did not start; falling back to hev")
                LogBus.append("W/tun zeptun did not start, falling back to hev")
                startHev()
            }
        } else {
            startHev()
        }

        if (ok && onZepTun) {
            scope.launch {
                kotlinx.coroutines.delay(ZEPTUN_PROOF_MS)
                if (!sessionCurrent()) return@launch
                if (!ZepTunCore.carryingTraffic()) {
                    LogBus.append("W/tun zeptun carried nothing (${ZepTunCore.stats()}), switching to hev")
                    Log.w(TAG, "zeptun carried nothing (${ZepTunCore.stats()}); switching to hev")
                    ZepTunCore.stop()
                    if (!startHev()) {
                        VpnManager.onError(getString(R.string.engine_failed_tunnel))
                        stopEverything()
                    }
                }
            }
        }

        if (ok && udpOverTcp) VpnManager.activeSocksPort = socksPort
        if (!ok) {
            VpnManager.onError(getString(R.string.engine_failed_tunnel))
            stopEverything()
        } else {
            advance(VpnNotifications.Stage.Tunnel)
        }
        return ok
    }

    private fun advance(next: VpnNotifications.Stage) {
        if (!sessionCurrent()) return
        if (connected) return
        stage = next
        VpnManager.onConnectStage(next.name)
        runCatching { notify(connectingNotification()) }
        ZedWidgetProvider.refresh(this, force = true)
    }

    private fun connectingNotification(): android.app.Notification {
        val safeStage = if (stage == VpnNotifications.Stage.Connected) {
            VpnNotifications.Stage.Preparing
        } else {
            stage
        }
        return notifications.build(
            server = remark,
            phase = VpnNotifications.Phase.Connecting(safeStage),
            protocolLabel = "",
            livePromotion = livePromotion,
        )
    }

    private fun protocolLabel(): String = when (kind) {
        VpnManager.KIND_DNS_TUNNEL -> "DNS"
        VpnManager.KIND_MASTERDNS -> "MasterDNS"
        VpnManager.KIND_SSH -> "SSH"
        VpnManager.KIND_SINGBOX -> "sing-box"
        VpnManager.KIND_AMNEZIAWG -> if (amneziaWg?.isAmneziaObfs == true) "AmneziaWG" else "WireGuard"
        VpnManager.KIND_IKEV2 -> "IKEv2"
        VpnManager.KIND_CROSS_CHAIN ->
            "${engineLabel(crossInnerKind)} → ${engineLabel(crossOuterKind)}"
        else -> if (proxyOnly) "Xray · Proxy" else "Xray"
    }

    private fun engineLabel(k: String?): String = when (k) {
        VpnManager.KIND_DNS_TUNNEL -> "DNS"
        VpnManager.KIND_MASTERDNS -> "MasterDNS"
        VpnManager.KIND_SSH -> "SSH"
        else -> "Xray"
    }

    private fun finishConnected() {
        if (!sessionCurrent()) return
        if (usesHevCarrier && !HevTunCore.isRunning) {
            onTunnelFailed(getString(R.string.engine_failed_tunnel))
            return
        }
        connected = true
        releaseHandshakeWakeLock()
        stage = VpnNotifications.Stage.Connected
        connectWhen = System.currentTimeMillis()
        VpnManager.onConnected(remark)
        notify(currentConnectedNotification())
        ZedWidgetProvider.refresh(this, force = true)
        refreshQuickSettingsTiles()
        startStatsLoop()
        startSessionNetworkObserver()
        watchNetworkType()
    }

    private fun startSessionNetworkObserver() {
        if (sessionNetworkWatch != null) return
        if (kind != VpnManager.KIND_SINGBOX && kind != VpnManager.KIND_AMNEZIAWG) return
        val attempt = resourcesAttempt ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            @Volatile private var activeHandle: Long = -1L
            private var settleJob: Job? = null

            override fun onAvailable(network: android.net.Network) {
                if (!attempt.isCurrent() || !connected) return
                val handle = network.networkHandle
                val previous = activeHandle
                activeHandle = handle
                if (previous == -1L || previous == handle) return
                settleJob?.cancel()
                settleJob = attempt.scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    if (!attempt.isCurrent() || !connected) return@launch
                    when (kind) {
                        VpnManager.KIND_SINGBOX -> {
                            singBox?.resetNetwork()
                            LogBus.append("I/sing-box: underlying network switched, reset sockets")
                        }
                        VpnManager.KIND_AMNEZIAWG -> {
                            amneziaWg?.refreshNetworkProtection()
                            LogBus.append("I/AmneziaWG: underlying network switched, refreshed socket protection")
                        }
                    }
                }
                sessionNetworkJob = settleJob
            }
        }
        UnderlyingNetwork.watch(this, callback)
            .onSuccess { sessionNetworkWatch = callback }
            .onFailure { Log.w(TAG, "session network observer unavailable", it) }
    }

    private fun stopSessionNetworkObserver() {
        sessionNetworkJob?.cancel()
        sessionNetworkJob = null
        sessionNetworkWatch?.let { cb ->
            UnderlyingNetwork.unwatch(this, cb)
        }
        sessionNetworkWatch = null
    }

    /**
     * Network-qualified routing is metadata on global Xray rules. Rebuild only
     * the Xray core after Android's active transport settles; the established
     * TUN and traffic-accounting session remain untouched.
     */
    private fun watchNetworkType() {
        if (networkTypeWatch != null || kind != VpnManager.KIND_XRAY || autoSelectSession) return
        val rules = RoutingMigration.effectiveRulesets(SettingsRepository(this).settings.value)
        if (rules.none { it.enabled && it.networkType.isNotEmpty() }) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val attempt = checkNotNull(resourcesAttempt)
        builtNetworkType = NetworkKind.current(this)
        val changed = ownedCallback { caps: android.net.NetworkCapabilities ->
            val type = NetworkKind.of(caps)
            if (type != null && type != builtNetworkType) {
                networkTypeJob?.cancel()
                networkTypeJob = attempt.scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    rebuildForNetworkType(type)
                }
            }
        }
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: android.net.Network,
                caps: android.net.NetworkCapabilities,
            ) {
                changed(caps)
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkTypeWatch = callback }
            .onFailure { Log.w(TAG, "network type watch unavailable", it) }
    }

    private fun stopNetworkTypeWatch() {
        networkTypeJob?.cancel()
        networkTypeJob = null
        networkTypeWatch?.let { callback ->
            runCatching {
                getSystemService(android.net.ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(callback)
            }
        }
        networkTypeWatch = null
        builtNetworkType = null
    }

    private fun rebuildForNetworkType(type: String) {
        if (!sessionCurrent()) return
        if (!connected || kind != VpnManager.KIND_XRAY || autoSelectSession) return
        val plan = StartPlanner(this).plan(VpnManager.status.value.runningProfile, allowProxyOnly = proxyOnly)
        val start = plan as? StartPlanner.Plan.Start
        val sameSession = start != null &&
            start.kind == VpnManager.KIND_XRAY &&
            start.proxyOnly == proxyOnly &&
            start.remark == remark &&
            start.socksPort == (VpnManager.activeSocksPort ?: start.socksPort)
        if (!sameSession) {
            builtNetworkType = type
            LogBus.append("W/Routing: network changed to $type; reconnect to apply qualified rules")
            return
        }
        swappingCore = true
        val started = try {
            XrayController.start(start.configJson, controlledReload = true)
        } finally {
            swappingCore = false
        }
        if (started) {
            builtNetworkType = type
            LogBus.append("I/Routing: applied rules for $type")
        } else {
            VpnManager.onError(coreStartError())
            stopEverything()
        }
    }

    private fun connectedNotification(
        downBps: Long,
        upBps: Long,
        totalDown: Long,
        totalUp: Long,
    ): android.app.Notification = notifications.build(
        server = remark,
        phase = VpnNotifications.Phase.Connected,
        protocolLabel = "",
        downBps = downBps,
        upBps = upBps,
        totalDown = totalDown,
        totalUp = totalUp,
        connectedAt = connectWhen,
        showSpeed = showSpeed,
        livePromotion = livePromotion,
        chip = notifChip,
    )

    private fun currentConnectedNotification(): android.app.Notification =
        notificationTraffic.snapshot().let {
            connectedNotification(it.downBps, it.upBps, it.totalDown, it.totalUp)
        }

    private var lastUidRx = -1L
    private var lastUidTx = -1L

    private fun uidTrafficDelta(): Pair<Long, Long> {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        val unsupported = android.net.TrafficStats.UNSUPPORTED.toLong()
        if (rx == unsupported || tx == unsupported) return 0L to 0L
        val delta = if (lastUidRx < 0) {
            0L to 0L
        } else {
            (rx - lastUidRx).coerceAtLeast(0) to (tx - lastUidTx).coerceAtLeast(0)
        }
        lastUidRx = rx
        lastUidTx = tx
        return delta
    }

    private val powerManager by lazy { getSystemService(POWER_SERVICE) as android.os.PowerManager }

    private fun acquireHandshakeWakeLock() {
        runCatching {
            val lock = handshakeWakeLock ?: powerManager.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "$packageName:handshake",
            ).apply {
                setReferenceCounted(false)
                handshakeWakeLock = this
            }
            if (!lock.isHeld) {
                lock.acquire(HANDSHAKE_WAKE_LOCK_MS)
            }
        }
    }

    private fun releaseHandshakeWakeLock() {
        runCatching {
            handshakeWakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        }
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var lastSampleAt = startedAt
            var totalDown = 0L
            var totalUp = 0L
            var consecutiveIdleTicks = 0
            var lastPollSec = 0
            var lastNotifySec = 0
            var lastWidgetSec = 0
            var lastNotifiedIdle = false
            var lastWidgetIdle = false

            var waitMs = AdaptivePowerPolicy.cadence(
                AdaptivePowerPolicy.SampleContext(
                    screenOn = runCatching { powerManager.isInteractive }.getOrDefault(true),
                    isGamingDirect = kind == VpnManager.KIND_AMNEZIAWG,
                ),
            ).tickMs

            while (isActive) {
                delay(waitMs)
                val running = when (kind) {
                    VpnManager.KIND_DNS_TUNNEL -> dnsTunnel?.isRunning == true
                    VpnManager.KIND_MASTERDNS -> masterDns?.isRunning == true
                    VpnManager.KIND_SSH -> ssh?.isRunning == true
                    VpnManager.KIND_SINGBOX -> singBox?.isRunning == true
                    VpnManager.KIND_AMNEZIAWG -> amneziaWg?.isRunning == true

                    VpnManager.KIND_CROSS_CHAIN ->
                        engineAlive(crossInnerKind, outer = false) && engineAlive(crossOuterKind, outer = true)
                    else -> swappingCore || XrayController.isRunning
                }
                if (!running || usesHevCarrier && !HevTunCore.isRunning) {
                    onTunnelFailed(getString(R.string.engine_failed_tunnel)); break
                }

                val nowMs = android.os.SystemClock.elapsedRealtime()
                val sampleWindowMs = (nowMs - lastSampleAt).coerceAtLeast(500L)
                lastSampleAt = nowMs
                val elapsed = ((nowMs - startedAt) / 1000L).toInt()

                var lastHandshakeEpochMillis: Long? = null
                var wireguardEndpoint: String? = null
                val (down, up) = when (kind) {
                    VpnManager.KIND_XRAY -> XrayController.readTrafficDelta()

                    VpnManager.KIND_SINGBOX -> singBox?.let { engine ->
                        val downDelta = (engine.downlinkTotal - singBoxLastDown).coerceAtLeast(0)
                        val upDelta = (engine.uplinkTotal - singBoxLastUp).coerceAtLeast(0)
                        singBoxLastDown = engine.downlinkTotal
                        singBoxLastUp = engine.uplinkTotal
                        downDelta to upDelta
                    } ?: (0L to 0L)

                    VpnManager.KIND_AMNEZIAWG -> runCatching { amneziaWg?.readMetricsDelta() }.getOrNull()?.let { delta ->
                        if (elapsed >= 10) amneziaWg?.markHealthy()
                        lastHandshakeEpochMillis = delta.lastHandshakeEpochMillis
                        wireguardEndpoint = delta.endpoint
                        delta.downDelta to delta.upDelta
                    } ?: (0L to 0L)

                    VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS, VpnManager.KIND_SSH ->
                        socksShim?.readDelta() ?: (0L to 0L)

                    else -> when (crossInnerKind) {
                        VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS, VpnManager.KIND_SSH ->
                            socksShim?.readDelta() ?: (0L to 0L)
                        else -> XrayController.readTrafficDelta()
                    }
                }
                totalDown += down
                totalUp += up

                val hasTraffic = down > 0L || up > 0L
                consecutiveIdleTicks = if (hasTraffic) 0 else (consecutiveIdleTicks + 1).coerceAtMost(1_000)

                val awake = runCatching { powerManager.isInteractive }.getOrDefault(true)
                val powerSave = runCatching { powerManager.isPowerSaveMode }.getOrDefault(false)
                val doze = runCatching { powerManager.isDeviceIdleMode }.getOrDefault(false)
                val cadence = AdaptivePowerPolicy.cadence(
                    AdaptivePowerPolicy.SampleContext(
                        screenOn = awake,
                        powerSaveMode = powerSave,
                        deviceIdleMode = doze,
                        isGamingDirect = kind == VpnManager.KIND_AMNEZIAWG,
                        hasActiveTraffic = hasTraffic,
                        consecutiveIdleTicks = consecutiveIdleTicks,
                    ),
                )
                waitMs = cadence.tickMs

                val pollEvery = cadence.autoPollSeconds
                if (autoSelectSession && elapsed - lastPollSec >= pollEvery) {
                    lastPollSec = elapsed
                    pollAutoSelect()
                }

                val downBps = (down * 1000L) / sampleWindowMs
                val upBps = (up * 1000L) / sampleWindowMs
                notificationTraffic.update(downBps, upBps, totalDown, totalUp)
                VpnManager.onMetrics(
                    elapsed,
                    downBps,
                    upBps,
                    totalDown,
                    totalUp,
                    lastHandshakeEpochMillis,
                    wireguardEndpoint,
                )

                val currentSettings = SettingsRepository(this@ZedVpnService).settings.value
                val nextShowSpeed = currentSettings.speedInNotification
                val trafficVisibilityChanged = showSpeed != nextShowSpeed
                showSpeed = nextShowSpeed
                notifChip = currentSettings.notifChip

                if (AdaptivePowerPolicy.shouldRepaintNotification(
                        elapsedSec = elapsed,
                        lastNotifySec = lastNotifySec,
                        cadence = cadence,
                        showSpeed = showSpeed,
                        trafficVisibilityChanged = trafficVisibilityChanged,
                        notifChip = notifChip,
                        downBps = downBps,
                        upBps = upBps,
                        lastNotifiedIdle = lastNotifiedIdle,
                    )
                ) {
                    lastNotifySec = elapsed
                    lastNotifiedIdle = downBps <= 0L && upBps <= 0L
                    notify(currentConnectedNotification())
                }

                if (AdaptivePowerPolicy.shouldRefreshWidget(
                        elapsedSec = elapsed,
                        lastWidgetSec = lastWidgetSec,
                        cadence = cadence,
                        hadTrafficDelta = hasTraffic,
                        lastWidgetIdle = lastWidgetIdle,
                    )
                ) {
                    lastWidgetSec = elapsed
                    lastWidgetIdle = !hasTraffic
                    ZedWidgetProvider.refresh(this@ZedVpnService)
                }
            }
        }
    }

    private fun notify(notification: android.app.Notification) {
        if (!sessionCurrent()) return
        getSystemService(NotificationManager::class.java)?.notify(VpnNotifications.NOTIFICATION_ID, notification)
    }

    private fun VpnService.Builder.applyAppRules(settings: AppSettings, selfInTunnel: Boolean = false) {
        val self = packageName
        if (!settings.perAppProxyEnabled || settings.perAppPackages.isEmpty()) {
            if (!selfInTunnel) runCatching { addDisallowedApplication(self) }
            return
        }
        if (settings.perAppBypassMode) {
            (settings.perAppPackages + self).forEach { pkg ->
                runCatching { addDisallowedApplication(pkg) }
            }
        } else {
            settings.perAppPackages.forEach { pkg ->
                if (pkg == self && !selfInTunnel) return@forEach
                runCatching { addAllowedApplication(pkg) }
            }
            if (selfInTunnel && self !in settings.perAppPackages) {
                runCatching { addAllowedApplication(self) }
            }
        }
    }

    private fun VpnService.Builder.addLanAwareRoutes(
        bypassLan: Boolean,
        ipv6: Boolean,
        excludeIp: String? = null,
        extraExcluded: String = "",
    ) {
        val extras = extraExcluded.lineSequence().map { it.trim() }.filter { '/' in it }.toList()
        if (extras.isNotEmpty() && excludeIp == null) {
            val excluded = buildList {
                if (bypassLan) addAll(LAN_BYPASS_ROUTES)
                addAll(extras)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                extras.forEach { cidr ->
                    val slash = cidr.indexOf('/')
                    runCatching {
                        excludeRoute(
                            android.net.IpPrefix(
                                java.net.InetAddress.getByName(cidr.substring(0, slash)),
                                cidr.substring(slash + 1).toInt(),
                            ),
                        )
                    }
                }
            } else {
                runCatching { Ipv4Exclusions.included(excluded) }
                    .getOrElse { listOf("0.0.0.0" to 0) }
                    .forEach { (addr, prefix) -> runCatching { addRoute(addr, prefix) } }
                if (ipv6) runCatching { addRoute("::", 0) }
                return
            }
        }

        if (excludeIp != null && Build.VERSION.SDK_INT >= 33) {
            val excluded = runCatching {
                excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(excludeIp), 32))
                true
            }.getOrDefault(false)
            if (excluded) {
                Log.i(TAG, "excludeRoute: SNI-spoof edge $excludeIp kept off the tunnel")
                if (bypassLan) {
                    LAN_BYPASS_ROUTES.forEach { cidr ->
                        val slash = cidr.indexOf('/')
                        runCatching { addRoute(cidr.substring(0, slash), cidr.substring(slash + 1).toInt()) }
                    }
                } else {
                    addRoute("0.0.0.0", 0)
                }
                if (ipv6) runCatching { addRoute("::", 0) }
                return
            }
        }

        if (!bypassLan && excludeIp != null) {
            val split = RouteSplit.defaultExcluding(excludeIp)
            if (split.isNotEmpty()) {
                Log.i(TAG, "routing around SNI-spoof edge $excludeIp (${split.size} routes)")
                split.forEach { (addr, prefix) -> runCatching { addRoute(addr, prefix) } }
                if (ipv6) runCatching { addRoute("::", 0) }
                return
            }
        }
        if (bypassLan) {
            LAN_BYPASS_ROUTES.forEach { cidr ->
                val slash = cidr.indexOf('/')
                runCatching { addRoute(cidr.substring(0, slash), cidr.substring(slash + 1).toInt()) }
            }
        } else {
            addRoute("0.0.0.0", 0)
        }
        if (!ipv6) return
        if (bypassLan) {
            addRoute("2000::", 3)
            addRoute("fc00::", 18)
        } else {
            addRoute("::", 0)
        }
    }

    private fun shouldBypassLan(settings: AppSettings, configJson: String, kind: String): Boolean =
        when (settings.vpnBypassLan) {
            VpnBypassLan.Bypass -> true
            VpnBypassLan.NotBypass -> false
            VpnBypassLan.FollowConfig ->
                if (kind == VpnManager.KIND_XRAY) {
                    configRoutesPrivateDirect(configJson)
                } else {
                    RoutingMigration.effectiveRulesets(settings).any { rule ->
                        rule.enabled && rule.outboundTag == RulesetItem.OUTBOUND_DIRECT &&
                            (rule.domain.any(::isPrivateMatcher) || rule.ip.any(::isPrivateMatcher))
                    }
                }
        }

    private fun configRoutesPrivateDirect(configJson: String): Boolean = runCatching {
        val root = JSONObject(configJson)

        val xray = root.optJSONObject("xray") ?: root
        val rules = xray.optJSONObject("routing")?.optJSONArray("rules") ?: return false
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            if (rule.optString("outboundTag") != "direct") continue
            for (key in arrayOf("domain", "ip")) {
                val arr = rule.optJSONArray(key) ?: continue
                for (j in 0 until arr.length()) {
                    if (isPrivateMatcher(arr.optString(j))) return true
                }
            }
        }
        false
    }.getOrDefault(false)

    private fun isPrivateMatcher(entry: String): Boolean =
        entry == "geoip:private" || entry == "geosite:private" ||
            entry == "192.168.0.0/16" || entry == "10.0.0.0/8" || entry == "172.16.0.0/12"

    private fun VpnService.Builder.addDnsServersFrom(configJson: String) {
        var added = false
        runCatching {
            val dns = JSONObject(configJson).optJSONObject("dns") ?: return@runCatching
            val servers = dns.optJSONArray("servers") ?: return@runCatching
            for (i in 0 until servers.length()) {
                val entry = servers.opt(i)
                val addr = when (entry) {
                    is String -> entry
                    is JSONObject -> entry.optString("address").ifBlank { null }
                    else -> null
                }
                if (addr != null && !addr.startsWith("http")) {
                    runCatching { addDnsServer(addr); added = true }
                }
            }
        }
        if (!added) {
            runCatching { addDnsServer("1.1.1.1") }
            runCatching { addDnsServer("8.8.8.8") }
        }
    }

    private fun stopEngines() {
        releaseHandshakeWakeLock()
        statsJob?.cancel()
        stopSessionNetworkObserver()
        stopNetworkTypeWatch()
        stopAutoSelectSession()
        runCatching { dnsTunnel?.stop() }; dnsTunnel = null
        runCatching { masterDns?.stop() }; masterDns = null
        runCatching { ssh?.stop() }; ssh = null
        runCatching { singBox?.stop() }; singBox = null
        runCatching { amneziaWg?.stop() }; amneziaWg = null
        runCatching { socksShim?.stop() }; socksShim = null
        runCatching { outerSsh?.stop() }; outerSsh = null
        runCatching { outerDnsTunnel?.stop() }; outerDnsTunnel = null
        appGuard = null
        runCatching { ZepTunCore.stop() }
        runCatching { HevTunCore.stop() }
        runCatching { XrayController.stop() }
    }

    private fun resetSessionState() {
        statsJob?.cancel()
        statsJob = null
        connected = false
        connectWhen = 0L
        notificationTraffic.reset()
        crossInnerKind = null
        usesHevCarrier = false
    }

    private val tearingDown = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var pauseRequested = false

    private fun stopEverything() {
        if (!sessionCurrent()) return
        if (!userStop && inheritedKillSwitch && killSwitchEnabled && tun != null &&
            VpnManager.status.value.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Error) {
            onTunnelFailed(VpnManager.status.value.error)
            return
        }
        scheduleCleanup(checkNotNull(ServiceSessionRuntime.executing()), lastStartId, userStop)
    }

    private fun requestStop(startId: Int) {
        val session = VpnManager.status.value.sessionId
        if (stoppingSession == session) return
        stoppingSession = session
        userStop = true
        val attempt = requestedAttempt ?: resourcesAttempt
        VpnManager.withSessionOwnership {
            if (attempt == null || VpnManager.status.value.sessionId == attempt.statusSessionId) VpnManager.onStopping()
        }
        ServiceSessionRuntime.invalidate(attempt)
        SshHostTrust.cancelObsolete()
        if (!pauseRequested) {
            VpnNotifications.clearPausedState(this)
            if (requestedAttempt == null && resourcesAttempt == null) {
                getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID)
            }
        }
        scheduleCleanup(attempt, startId, true)
    }

    private fun cleanupResources() {
        stopEngines()
        runCatching { tun?.close() }
        tun = null
        connected = false
        resourcesAttempt = null
        inheritedKillSwitch = false
    }

    private fun scheduleCleanup(attempt: ServiceSessionRuntime.Attempt?, startId: Int, explicitStop: Boolean) {
        val resourcesAtRequest = resourcesAttempt
        val stopSession = if (explicitStop) VpnManager.status.value.sessionId else attempt?.statusSessionId
        ServiceSessionRuntime.invalidate(attempt)
        tearingDown.set(true)
        ServiceSessionRuntime.command {
            try {
                if (resourcesAttempt === resourcesAtRequest || resourcesAttempt === attempt || resourcesAttempt == null) {
                    ServiceSessionRuntime.releaseResources(this) { cleanupResources() }
                }
            }
            finally { tearingDown.set(false) }
            android.os.Handler(Looper.getMainLooper()).post {
                if (destroyed || ServiceSessionRuntime.hasActiveAttempt()) return@post
                if (stopSession != null && VpnManager.status.value.sessionId != stopSession) return@post
                val finalStartId = if (explicitStop && stoppingSession == stopSession) lastStartId else startId
                if (lastStartId != finalStartId) return@post
                if (explicitStop) stoppingSession = null
                if (explicitStop || VpnManager.status.value.state != dev.cluvex.zedsecure.domain.model.ConnectionState.Error) {
                    VpnManager.onDisconnected()
                }
                val keepPaused = pauseRequested && VpnNotifications.isPaused(this)
                pauseRequested = false
                try {
                    if (keepPaused) {
                        stopForeground(Service.STOP_FOREGROUND_DETACH)
                        val pausedNotif = notifications.build(
                            server = VpnNotifications.pausedRemark(this),
                            phase = VpnNotifications.Phase.Paused,
                            protocolLabel = VpnNotifications.pausedProtocol(this),
                            livePromotion = false,
                        )
                        getSystemService(NotificationManager::class.java)
                            ?.notify(VpnNotifications.NOTIFICATION_ID, pausedNotif)
                    } else {
                        stopForeground(Service.STOP_FOREGROUND_REMOVE)
                    }
                    runCatching { ZedWidgetProvider.refresh(this, force = true) }
                    refreshQuickSettingsTiles()
                } finally {
                    stopSelfResult(finalStartId)
                }
            }
        }
    }

    private fun refreshQuickSettingsTiles() {
        runCatching {
            TileService.requestListeningState(this, ComponentName(this, ZedTileService::class.java))
        }
        runCatching {
            TileService.requestListeningState(this, ComponentName(this, ZedGamingTileService::class.java))
        }
    }

    private fun ensureKillSwitchTun(): Boolean {
        if (tun != null) return true
        return runCatching {
            val b = Builder()
                .setSession(getString(R.string.kill_switch))
                .setMtu(1400)
                .addAddress("10.111.222.1", 32)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)

            runCatching { b.addDisallowedApplication(packageName) }
            tun = createOwnedTun { b.establish() }
            tun != null
        }.getOrElse {
            Log.w(TAG, "kill-switch tun failed", it)
            false
        }
    }

    private fun onTunnelFailed(reason: String?) {
        if (!sessionCurrent() || userStop || killSwitchActive) return
        if (killSwitchEnabled && (connected || inheritedKillSwitch) && ensureKillSwitchTun()) {
            killSwitchActive = true
            stopEngines()
            VpnManager.onError(reason ?: getString(R.string.kill_switch))
            runCatching {
                notify(
                    notifications.build(
                        server = remark,
                        phase = VpnNotifications.Phase.Failed(
                            reason = getString(R.string.notif_kill_switch_body),
                        ),
                        protocolLabel = protocolLabel(),
                    ),
                )
            }
            ZedWidgetProvider.refresh(this, force = true)
        } else {
            VpnManager.onError(reason ?: getString(R.string.engine_failed_tunnel))
            stopEverything()
        }
    }

    override fun onRevoke() {
        // Android can revoke on a binder thread. Never stop a replacement session.
        val id = VpnManager.status.value.sessionId
        android.os.Handler(Looper.getMainLooper()).post {
            if (!destroyed && VpnManager.status.value.sessionId == id) requestStop(lastStartId)
        }
    }

    override fun onDestroy() {
        val intentionalStop = userStop
        val stoppedId = stoppingSession
        destroyed = true
        userStop = true
        val attempt = requestedAttempt ?: resourcesAttempt
        val wasCurrent = ServiceSessionRuntime.invalidate(attempt)
        SshHostTrust.cancelObsolete()
        tearingDown.set(true)
        ServiceSessionRuntime.command {
        ServiceSessionRuntime.releaseResources(this) { cleanupResources() }
        if (VpnSocketGuard.service === this) VpnSocketGuard.service = null
        if (XrayController.onCoreShutdown === installedShutdownCallback) XrayController.onCoreShutdown = null
        runCatching {
            (application as dev.cluvex.zedsecure.ZedSecureApp)
                .container.configRepository.flushProfiles()
        }
        if (!ServiceSessionRuntime.hasActiveAttempt() && VpnManager.status.value.sessionId == (stoppedId ?: attempt?.statusSessionId)) {
            if (intentionalStop && VpnManager.status.value.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting) {
                VpnManager.onDisconnected()
            } else if (wasCurrent &&
                VpnManager.status.value.state != dev.cluvex.zedsecure.domain.model.ConnectionState.Idle &&
                VpnManager.status.value.state != dev.cluvex.zedsecure.domain.model.ConnectionState.Error) {
                VpnManager.onError(getString(R.string.engine_failed_tunnel))
            }
        }
        tearingDown.set(false)
        }
        releaseHandshakeWakeLock()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching {
            (application as dev.cluvex.zedsecure.ZedSecureApp)
                .container.configRepository.flushProfiles()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>?) {
        writer.println("engine=$kind tun=${tun != null} core=${XrayController.isRunning} amneziaWg=${amneziaWg?.isRunning == true}")
        writer.println("crypto=" + XrayController.cryptoAcceleration())
        writer.println(ZepTunCore.stats())
        writer.println()
        writer.println(XrayController.runtimeReport(if (args?.contains("all") == true) 40 else 12))
    }

    private fun startInForeground(notification: android.app.Notification) {
        if (ServiceSessionRuntime.executing() != null && !sessionCurrent()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(VpnNotifications.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(VpnNotifications.NOTIFICATION_ID, notification)
        }
    }

    private fun crossChainHasDnsTunnel(wrapper: String): Boolean = runCatching {
        val o = JSONObject(wrapper)
        val dns = setOf(VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS)
        o.optString("innerKind") in dns || o.optString("outerKind") in dns
    }.getOrDefault(false)

    private fun engineAlive(k: String?, outer: Boolean): Boolean = when (k) {
        VpnManager.KIND_DNS_TUNNEL -> (if (outer) outerDnsTunnel else dnsTunnel)?.isRunning == true
        VpnManager.KIND_MASTERDNS -> masterDns?.isRunning == true
        VpnManager.KIND_SSH -> (if (outer) outerSsh else ssh)?.isRunning == true
        else -> XrayController.isRunning
    }

    private fun startCrossChain(
        wrapper: String,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        settings: AppSettings,
    ) {
        val parsed = runCatching { JSONObject(wrapper) }.getOrNull()
        if (parsed == null) {
            VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
        }
        val innerKind = parsed.optString("innerKind")
        val outerKind = parsed.optString("outerKind")
        val innerConfig = parsed.optString("inner")
        val outerConfig = parsed.optString("outer")
        crossInnerKind = innerKind
        crossOuterKind = outerKind
        Log.i(TAG, "cross chain: $innerKind through $outerKind")

        startCrossOuter(outerKind, outerConfig, settings) { carrierPort ->
            if (carrierPort <= 0) {
                VpnManager.onError(getString(R.string.crosschain_outer_failed))
                stopEverything()
            } else {
                Log.i(TAG, "cross chain: carrier up on $carrierPort")
                startCrossInner(innerKind, innerConfig, carrierPort, descriptor, tunMtu, settings)
            }
        }
    }

    private fun startCrossOuter(
        outerKind: String,
        config: String,
        settings: AppSettings,
        onReady: (Int) -> Unit,
    ) {
        when (outerKind) {
            VpnManager.KIND_SSH -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.cluvex.zedsecure.domain.config.SshProfile.serializer(), config,
                    )
                }.getOrNull() ?: return onReady(-1)
                scope.launch {
                    val c = SshController(
                        profile = p,
                        cipher = settings.sshCipher,
                        compression = settings.sshCompression,
                        listenPort = LocalPorts.SSH,
                        maxListenPort = LocalPorts.SSH_MAX,
                        hostKeyVerifier = sshHostVerifier(),
                    )
                    outerSsh = c
                    onReady(c.start())
                }
            }
            VpnManager.KIND_DNS_TUNNEL -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.cluvex.zedsecure.domain.config.DnsTunnelProfile.serializer(), config,
                    )
                }.getOrNull() ?: return onReady(-1)
                scope.launch {
                    val c = DnsTunnelController(
                        p,
                        listenPort = LocalPorts.DNS_TUNNEL,
                        maxListenPort = LocalPorts.DNS_TUNNEL_MAX,
                        pool = dnsPoolOf(settings),
                        poolFullVerification = settings.dnsPoolFullVerification,
                    )
                    outerDnsTunnel = c
                    onReady(c.start())
                }
            }

            else -> {
                if (!XrayController.start(config)) {
                    VpnManager.onError(coreStartError())
                    onReady(-1)
                } else {
                    onReady(LocalPorts.XRAY_SOCKS)
                }
            }
        }
    }

    private fun startCrossInner(
        innerKind: String,
        config: String,
        carrierPort: Int,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        settings: AppSettings,
    ) {
        val dns = if (settings.remoteDnsMode == "custom") {
            settings.remoteDnsPrimary.ifBlank { "8.8.8.8" }
        } else "8.8.8.8"

        fun bridgeThroughShim(upstreamPort: Int) {
            if (upstreamPort <= 0) {
                VpnManager.onError(getString(R.string.crosschain_inner_failed)); stopEverything(); return
            }
            val shim = SocksTunBridge("127.0.0.1", LocalPorts.SHIM, "127.0.0.1", upstreamPort, dnsHost = dns)
            socksShim = shim
            if (shim.start() && bridge(descriptor, LocalPorts.SHIM, tunMtu, udpOverTcp = true)) {
                finishConnected()
            } else {
                stopEverything()
            }
        }

        when (innerKind) {
            VpnManager.KIND_DNS_TUNNEL -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.cluvex.zedsecure.domain.config.DnsTunnelProfile.serializer(), config,
                    )
                }.getOrNull()
                if (p == null) { VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return }
                scope.launch {
                    val c = DnsTunnelController(
                        p,
                        listenPort = LocalPorts.DNS_TUNNEL,
                        maxListenPort = LocalPorts.DNS_TUNNEL_MAX,
                        pool = dnsPoolOf(settings),
                        poolFullVerification = settings.dnsPoolFullVerification,
                        upstreamSocks = "127.0.0.1:$carrierPort",
                        upstreamSocksUser = "",
                        upstreamSocksPass = "",
                    )
                    dnsTunnel = c
                    bridgeThroughShim(c.start())
                }
            }
            VpnManager.KIND_SSH -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.cluvex.zedsecure.domain.config.SshProfile.serializer(), config,
                    )
                }.getOrNull()
                if (p == null) { VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return }
                scope.launch {
                    val c = SshController(
                        profile = p,
                        cipher = settings.sshCipher,
                        compression = settings.sshCompression,
                        listenPort = LocalPorts.SSH_OVER_DNS,
                        maxListenPort = LocalPorts.SSH_OVER_DNS_MAX,
                        proxySocksHost = "127.0.0.1",
                        proxySocksPort = carrierPort,
                        hostKeyVerifier = sshHostVerifier(),
                    )
                    ssh = c
                    bridgeThroughShim(c.start())
                }
            }

            else -> {
                val patched = runCatching {
                    dev.cluvex.zedsecure.domain.config.XrayJsonBuilder
                        .withCarrierProxy(config, carrierPort)
                }.getOrNull()
                if (patched == null) {
                    VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
                }
                if (!XrayController.start(patched)) {
                    VpnManager.onError(coreStartError()); stopEverything(); return
                }

                if (bridge(descriptor, LocalPorts.XRAY_SOCKS, tunMtu, pipeline = true, socksAuth = socksAuthFromConfig(patched, LocalPorts.XRAY_SOCKS))) {
                    VpnManager.activeSocksPort = LocalPorts.XRAY_SOCKS
                    finishConnected()
                } else {
                    stopEverything()
                }
            }
        }
    }

    private fun dnsPoolOf(settings: AppSettings): List<String> =
        if (settings.dnsPoolEnabled) {
            settings.dnsPoolText.split('\n', ',').map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } else emptyList()

    private fun sshHostVerifier(): (String, Int, ByteArray) -> Boolean {
        val attempt = resourcesAttempt
        val session = VpnManager.status.value.sessionId
        return SshHostTrust.verifier(this) {
            val state = VpnManager.status.value
            !userStop && !destroyed && attempt?.isCurrent() == true && state.sessionId == session &&
                (state.state.isActive || state.state.isTransitioning)
        }
    }

    companion object {
        private const val TAG = "ZedVpnService"

        private const val ZEPTUN_PROOF_MS = 6_000L

        private const val NETWORK_SETTLE_MS = 1_200L

        private const val HANDSHAKE_WAKE_LOCK_MS = 15_000L

        private const val SHIM_PORT = LocalPorts.SHIM

        private const val MASTERDNS_IDLE_TIMEOUT_MS = 90_000L

        private const val MASTERDNS_MAX_WAIT_MS = 300_000L

        private const val MTU = 1500

        private val LAN_BYPASS_ROUTES = listOf(
            "0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4",
            "32.0.0.0/3", "64.0.0.0/2", "128.0.0.0/3", "160.0.0.0/5", "168.0.0.0/6",
            "172.0.0.0/12", "172.32.0.0/11", "172.64.0.0/10", "172.128.0.0/9", "173.0.0.0/8",
            "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11", "192.160.0.0/13",
            "192.169.0.0/16", "192.170.0.0/15", "192.172.0.0/14", "192.176.0.0/12",
            "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7", "196.0.0.0/6", "200.0.0.0/5",
            "208.0.0.0/4", "240.0.0.0/4",
        )
    }
}
