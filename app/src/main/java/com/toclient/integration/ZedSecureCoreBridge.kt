package com.toclient.integration

import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.widget.EditText
import androidx.core.content.IntentCompat
import com.toclient.android.MainActivity
import com.toclient.ui.bridge.UiCoreBridge
import com.toclient.ui.state.ConnectionState as UiConnection
import com.toclient.ui.state.DnsPolicy
import com.toclient.ui.state.EngineKind
import com.toclient.ui.state.FailureReason
import com.toclient.ui.state.LatencyTestStatus
import com.toclient.ui.state.PerAppMode
import com.toclient.ui.state.PerAppPolicy
import com.toclient.ui.state.ProfileId
import com.toclient.ui.state.ProfileSource as UiSource
import com.toclient.ui.state.ReconnectPolicy
import com.toclient.ui.state.RoutingPolicy
import com.toclient.ui.state.Subscription as UiSubscription
import com.toclient.ui.state.SubscriptionId
import com.toclient.ui.state.TrafficCounter
import com.toclient.ui.state.TrafficSnapshot
import com.toclient.ui.state.UiSnapshot
import com.toclient.ui.state.VpnProfile as UiProfile
import dev.cluvex.zedsecure.ZedSecureApp
import dev.cluvex.zedsecure.core.AndroidVpn
import dev.cluvex.zedsecure.core.DeepLinkBus
import dev.cluvex.zedsecure.core.Ikev2Controller
import dev.cluvex.zedsecure.core.StartPlanner
import dev.cluvex.zedsecure.core.VaultImportBus
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.qr.QrScanActivity
import dev.cluvex.zedsecure.crypto.ZsxCrypto
import dev.cluvex.zedsecure.crypto.ZsxSealRequest
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.config.RepositorySnapshot
import dev.cluvex.zedsecure.data.net.NetworkInfoRepository
import dev.cluvex.zedsecure.data.net.PingService
import dev.cluvex.zedsecure.domain.config.AutoSelectIds
import dev.cluvex.zedsecure.domain.config.DeepLinkParser
import dev.cluvex.zedsecure.domain.config.ProfileSource
import dev.cluvex.zedsecure.domain.config.VpnProfile
import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.AppLanguage
import dev.cluvex.zedsecure.domain.model.ConnectionState
import dev.cluvex.zedsecure.domain.model.NotifChip
import dev.cluvex.zedsecure.domain.model.VpnBypassLan
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Real core behind the preserved TO Client screens.
 *
 * Visual layout stays in MainActivity. This class only maps state and calls
 * the existing ZedSecure repositories, planner, and VPN service.
 */
class ZedSecureCoreBridge(
    private val host: MainActivity,
) : UiCoreBridge {
    private val app = host.application as ZedSecureApp
    private val configs: ConfigRepository get() = app.container.configRepository
    private val settingsRepo get() = app.container.settingsRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val planner by lazy { StartPlanner(host) }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val prefs = host.getSharedPreferences(POLICY_PREFS, android.content.Context.MODE_PRIVATE)

    private var pendingStart: PendingStart? = null
    private var pendingIkev2: PendingIkev2? = null
    private var userStopped = false
    private var reconnectJob: Job? = null
    private var reconnectTicket: ReconnectOwnership.Ticket? = null
    private val reconnectAttempt: Int get() = retryOwner.attemptNumber()
    private var connectedAt = 0L
    private var seenSession = -1
    private var planningJob: Job? = null
    private var planningSelectionVersion = 0L
    private var ownedRequestGeneration = -1L
    private val sessionUiLock = Any()
    private var uiSessionId = -1
    private var sessionUiProfile: UiProfile? = null
    private var sessionUiSubscriptionName: String? = null
    @Volatile private var policyVersion = 0L
    @Volatile private var cachedCatalog: CachedCatalog? = null
    @Volatile private var lastPublishedSessionId = -1
    @Volatile private var lastPublishedState: ConnectionState? = null
    @Volatile private var lastPublishedServerName: String? = null
    @Volatile private var lastPublishedKind: String? = null
    @Volatile private var hostForeground = true

    private val lifecycleCallbacks = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: android.app.Activity) {
            if (activity === host) {
                hostForeground = true
                scope.launch(Dispatchers.Default) { publish(forceSnapshot = false) }
            }
        }
        override fun onActivityResumed(activity: android.app.Activity) {
            if (activity === host) hostForeground = true
        }
        override fun onActivityPaused(activity: android.app.Activity) = Unit
        override fun onActivityStopped(activity: android.app.Activity) {
            if (activity === host) hostForeground = false
        }
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
    }

    init {
        val persian = host.getSharedPreferences("to_client_ui", android.content.Context.MODE_PRIVATE)
            .getBoolean("persian", com.toclient.android.ui.ToLanguage.isSystemPersian())
        settingsRepo.update {
            it.copy(language = if (persian) AppLanguage.Persian else AppLanguage.English)
        }
        dev.cluvex.zedsecure.core.platform.LocaleManager.reassert(
            if (persian) AppLanguage.Persian.tag else AppLanguage.English.tag,
        )
        dev.cluvex.zedsecure.core.Ikev2CertBridgeAndroid.install(host)
        installCertificateHook()
        app.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        observe()
        observePrompts()
        requestNotifications()
        processIntent(host.intent)
    }

    private fun observe() {
        scope.launch(Dispatchers.Default) {
            combine(configs.state, settingsRepo.settings) { _, _ -> Unit }.collectLatest {
                publish(forceSnapshot = true)
            }
        }
        scope.launch(Dispatchers.Default) {
            VpnManager.status.collectLatest { status ->
                val metricsOnly = status.state == ConnectionState.Connected &&
                    lastPublishedState == ConnectionState.Connected &&
                    lastPublishedSessionId == status.sessionId &&
                    lastPublishedServerName == status.serverName &&
                    lastPublishedKind == VpnManager.activeKind.value
                publish(forceSnapshot = !metricsOnly)
                withContext(Dispatchers.Main) {
                    maybeReconnect()
                }
            }
        }
    }

    private fun observePrompts() {
        scope.launch {
            dev.cluvex.zedsecure.core.SshHostTrust.pending.collectLatest { prompt ->
                if (prompt == null) return@collectLatest
                val dialog = host.themedDialogBuilder()
                    .setTitle(host.getString(dev.cluvex.zedsecure.R.string.to_ssh_verify_host))
                    .setMessage(host.getString(dev.cluvex.zedsecure.R.string.to_ssh_verify_message,
                        prompt.endpoint, prompt.fingerprint))
                    .setPositiveButton(host.getString(dev.cluvex.zedsecure.R.string.to_ssh_verified_trust)) { _, _ ->
                        dev.cluvex.zedsecure.core.SshHostTrust.answer(prompt, true)
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        dev.cluvex.zedsecure.core.SshHostTrust.answer(prompt, false)
                    }
                    .setOnCancelListener { dev.cluvex.zedsecure.core.SshHostTrust.answer(prompt, false) }
                    .show()
                try { kotlinx.coroutines.awaitCancellation() }
                finally {
                    dev.cluvex.zedsecure.core.SshHostTrust.answer(prompt, false)
                    dialog.dismiss()
                }
            }
        }
        scope.launch { VaultImportBus.pending.collectLatest { pending -> if (pending != null) showVault(pending) } }
        scope.launch { DeepLinkBus.pending.collectLatest { pending -> if (pending != null) importDeepLink(pending.request) } }
    }

    private suspend fun publish(forceSnapshot: Boolean = true): Boolean {
        val settings = settingsRepo.settings.value
        val snapshot = configs.state.value
        val currentPolicyVersion = policyVersion
        val status = VpnManager.status.value
        val activeKind = VpnManager.activeKind.value

        val existing = cachedCatalog
        val catalogMatches = existing != null &&
            existing.snapshot == snapshot &&
            existing.settings == settings &&
            existing.policyVersion == currentPolicyVersion

        val catalog = if (catalogMatches) {
            existing!!
        } else {
            val overlays = readPolicies()
            val stored = snapshot.profiles
            val auto = autoProfiles(snapshot)
            val all = stored + auto
            val uiProfiles = all.mapNotNull { toUi(it, settings, overlays[it.id]) }
            val subs = snapshot.subscriptions.mapNotNull { toUiSub(it, stored) }
            val uiPrefs = host.getSharedPreferences("to_client_ui", android.content.Context.MODE_PRIVATE)
            val savedProfile = uiPrefs.getString("selected_profile", null)
            val selected = snapshot.activeId?.let { raw -> uiProfiles.firstOrNull { it.id.value == raw }?.id }
                ?: savedProfile?.let { raw -> uiProfiles.firstOrNull { it.id.value == raw }?.id }
                ?: uiProfiles.firstOrNull()?.id
            val savedSub = uiPrefs.getString("selected_subscription", null)
            val selectedSub = savedSub?.let { raw -> subs.firstOrNull { it.id.value == raw }?.id }
                ?: subs.firstOrNull()?.id
            val sourceSelection = com.toclient.ui.state.SourceSelectionPreferences(uiPrefs)
                .resolve(selected, selectedSub, uiProfiles, subs)
            val display = all.mapNotNull { profile ->
                profile.rawPayload()?.takeIf { it.isNotBlank() }?.let { profile.id to it }
            }.toMap()
            val accountedTotal = accountedTrafficOf(snapshot)
            CachedCatalog(
                snapshot = snapshot,
                settings = settings,
                policyVersion = currentPolicyVersion,
                overlays = overlays,
                uiProfiles = uiProfiles,
                subs = subs,
                display = display,
                selectedProfileId = sourceSelection.profileId,
                selectedSubscriptionId = sourceSelection.subscriptionId,
                accountedTotal = accountedTotal,
            ).also { synchronized(this) { cachedCatalog = it } }
        }

        val canUseTrafficFastPath = !forceSnapshot &&
            catalogMatches &&
            status.state == ConnectionState.Connected &&
            lastPublishedState == ConnectionState.Connected &&
            lastPublishedSessionId == status.sessionId &&
            lastPublishedServerName == status.serverName &&
            lastPublishedKind == activeKind

        if (canUseTrafficFastPath) {
            if (!hostForeground) return true
            val traffic = trafficOf(status, catalog.accountedTotal, activeKind)
            return withContext(Dispatchers.Main) {
                val current = VpnManager.status.value
                if (current.sessionId != status.sessionId || current.state != status.state ||
                    configs.state.value != snapshot) return@withContext false
                host.applyTraffic(traffic)
                true
            }
        }

        val running = runningUiProfile(status, settings, catalog.overlays, snapshot)
        val runningSubscription = synchronized(sessionUiLock) { sessionUiSubscriptionName }
        val connection = toUiConnection(status, catalog.uiProfiles)
        val traffic = trafficOf(status, catalog.accountedTotal, activeKind)

        return withContext(Dispatchers.Main) {
            val current = VpnManager.status.value
            if (current.sessionId != status.sessionId || current.state != status.state ||
                configs.state.value != snapshot) return@withContext false
            lastPublishedSessionId = status.sessionId
            lastPublishedState = status.state
            lastPublishedServerName = status.serverName
            lastPublishedKind = activeKind
            host.applyUiSnapshot(
                UiSnapshot(
                    profiles = catalog.uiProfiles,
                    subscriptions = catalog.subs,
                    displayConfig = catalog.display,
                    autoUpdateSubscriptions = settings.autoUpdateSubscriptions,
                    subscriptionUpdateIntervalHours = settings.subscriptionUpdateIntervalHours,
                    subscriptionUserAgentPresets = linkedMapOf(
                        "v2rayNG" to ConfigRepository.DEFAULT_UA,
                        "TO Client" to ConfigRepository.ALT_UA,
                        "sing-box" to ConfigRepository.SING_BOX_UA,
                    ),
                    selectedProfileId = catalog.selectedProfileId,
                    selectedSubscriptionId = catalog.selectedSubscriptionId,
                    connection = connection,
                    runningProfile = running,
                    runningSubscriptionName = runningSubscription,
                    traffic = traffic,
                ),
            )
            true
        }
    }

    private fun runningUiProfile(status: VpnManager.Status, settings: AppSettings,
        overlays: Map<String, TunnelPolicy>, snapshot: RepositorySnapshot): UiProfile? = synchronized(sessionUiLock) {
        val current = VpnManager.status.value
        if (current.sessionId != status.sessionId || current.state != status.state) return@synchronized null
        if (status.state == ConnectionState.Idle) {
            uiSessionId = -1
            sessionUiProfile = null
            sessionUiSubscriptionName = null
        } else if (uiSessionId != status.sessionId) {
            uiSessionId = status.sessionId
            sessionUiProfile = status.runningProfile?.let { toUi(it, settings, overlays[it.id]) }
            sessionUiSubscriptionName = status.runningProfile?.subscriptionId?.let { id ->
                snapshot.subscriptions.firstOrNull { it.id == id }?.name
            }
        }
        sessionUiProfile
    }

    override fun onSelectProfile(id: ProfileId) {
        retryOwner.cancelForUser(VpnManager.status.value.sessionId)
        reconnectJob?.cancel()
        ConnectionRequestOwnership.cancel()
        planningJob?.cancel()
        configs.setActive(id.value)
    }

    private var planningTarget: String? = null
    override fun onConnectRequested(profileId: ProfileId) {
        val state = VpnManager.status.value
        if (state.state == ConnectionState.Disconnecting) return
        if (state.state.isActive && state.runningProfile?.id == profileId.value) return
        if (planningTarget == profileId.value && ConnectionRequestOwnership.isCurrent(ownedRequestGeneration) &&
            (planningJob?.isActive == true || pendingStart != null || pendingIkev2 != null)) return
        connect(profileId, fromUser = true)
    }

    private fun connect(profileId: ProfileId, fromUser: Boolean) {
        if (fromUser) {
            userStopped = false
            retryOwner.reset()
            reconnectJob?.cancel()
        }
        val generation = ConnectionRequestOwnership.begin()
        ownedRequestGeneration = generation
        planningTarget = if (fromUser) profileId.value else null
        planningJob?.cancel()
        pendingStart = null
        pendingIkev2 = null
        if (fromUser) configs.setActive(profileId.value)
        planningSelectionVersion = configs.selectionVersion()
        applyPolicy(profileId.value)
        planningJob = scope.launch {
            val profile = resolve(profileId.value)
            val plan = try {
                withContext(Dispatchers.IO) {
                    val localInitial = if (profile?.id == AutoSelectIds.MANUAL) {
                        LocalAutoDecision.forRepository(configs)?.id
                            ?: return@withContext StartPlanner.Plan.Failure(
                                host.getString(dev.cluvex.zedsecure.R.string.to_local_auto_no_valid_ping))
                    } else null
                    planner.plan(profile, localAutoInitialId = localInitial)
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (_: Exception) {
                StartPlanner.Plan.Failure(host.getString(dev.cluvex.zedsecure.R.string.engine_failed_tunnel))
            }
            if (!isCurrentRequest(generation, profileId.value) || VpnManager.status.value.state == ConnectionState.Disconnecting) return@launch
            when (plan) {
                is StartPlanner.Plan.Failure -> {
                    VpnManager.onError(plan.message)
                    host.showCoreMessage(plan.message)
                }
                is StartPlanner.Plan.Ikev2 -> startIkev2(plan.remark, plan.profile, generation, profileId.value, plan.profileSnapshot)
                is StartPlanner.Plan.Start -> startPlanned(plan, generation, profileId.value)
            }
        }
    }

    override fun onDisconnectRequested() {
        if (VpnManager.status.value.state == ConnectionState.Disconnecting) return
        userStopped = true
        retryOwner.cancelForUser(VpnManager.status.value.sessionId)
        ConnectionRequestOwnership.cancel()
        planningJob?.cancel()
        planningJob = null
        pendingStart = null
        pendingIkev2 = null
        reconnectJob?.cancel()
        if (Ikev2Controller.isActive) {
            Ikev2Controller.stop(host)
            return
        }
        AndroidVpn.stop(host)
    }

    override fun onVpnConsentResult(granted: Boolean) {
        val start = pendingStart
        val ikev2 = pendingIkev2
        pendingStart = null
        pendingIkev2 = null
        val requestIsCurrent = when {
            start != null -> isCurrentRequest(start.generation, start.profileId)
            ikev2 != null -> isCurrentRequest(ikev2.generation, ikev2.profileId)
            else -> false
        }
        if (!requestIsCurrent) return
        if (!granted) {
            if (ikev2 != null) Ikev2Controller.forgetProvisionedProfile(host)
            VpnManager.onDisconnected()
            host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.vpn_permission_denied))
            return
        }
        if (start != null) {
            AndroidVpn.start(
                host,
                start.plan.configJson,
                start.plan.remark,
                start.plan.socksPort,
                start.plan.kind,
                start.plan.proxyOnly,
                start.plan.profileSnapshot,
                start.plan.memberSnapshots,
            )
        } else if (ikev2 != null) {
            scope.launch(Dispatchers.IO) { Ikev2Controller.startProvisioned(host, ikev2.remark, ikev2.sessionId) }
        }
    }

    private fun startPlanned(plan: StartPlanner.Plan.Start, generation: Long, profileId: String) {
        if (!isCurrentRequest(generation, profileId)) return
        if (plan.proxyOnly) {
            AndroidVpn.start(host, plan.configJson, plan.remark, plan.socksPort, plan.kind, proxyOnly = true,
                profileSnapshot = plan.profileSnapshot, memberSnapshots = plan.memberSnapshots)
            return
        }
        val consent = VpnService.prepare(host)
        if (consent != null) {
            pendingStart = PendingStart(plan, generation, profileId)
            host.requestVpnConsent(consent)
        } else {
            AndroidVpn.start(host, plan.configJson, plan.remark, plan.socksPort, plan.kind, plan.proxyOnly,
                plan.profileSnapshot, plan.memberSnapshots)
        }
    }

    private fun startIkev2(
        remark: String,
        profile: dev.cluvex.zedsecure.domain.config.Ikev2Profile,
        generation: Long,
        profileId: String,
        profileSnapshot: VpnProfile?,
    ) {
        if (!isCurrentRequest(generation, profileId)) return
        if (!Ikev2Controller.isSupportedSdk) {
            host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.ikev2_requires_android11))
            return
        }
        if (!Ikev2Controller.isSupported(host)) {
            host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.ikev2_requires_ipsec))
            return
        }
        val sessionId = VpnManager.beginStartingSession(remark, profileSnapshot)
        scope.launch(Dispatchers.IO) {
            val consent = try {
                Ikev2Controller.provision(host, profile) {
                    isCurrentRequest(generation, profileId) && VpnManager.status.value.sessionId == sessionId
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: dev.cluvex.zedsecure.core.Ikev2Exception) {
                withContext(Dispatchers.Main) {
                    if (isCurrentRequest(generation, profileId) && VpnManager.status.value.sessionId == sessionId) {
                        VpnManager.onError(host.getString(e.messageRes))
                    }
                }
                return@launch
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isCurrentRequest(generation, profileId) && VpnManager.status.value.sessionId == sessionId) {
                        VpnManager.onError(e.message ?: host.getString(dev.cluvex.zedsecure.R.string.ikev2_failed_generic))
                    }
                }
                return@launch
            }
            if (!isCurrentRequest(generation, profileId)) return@launch
            if (consent != null) {
                withContext(Dispatchers.Main) {
                    if (!isCurrentRequest(generation, profileId)) return@withContext
                    pendingIkev2 = PendingIkev2(remark, generation, profileId, sessionId)
                    host.requestVpnConsent(consent)
                }
            } else {
                Ikev2Controller.startProvisioned(host, remark, sessionId)
            }
        }
    }

    private fun isCurrentRequest(generation: Long, profileId: String): Boolean =
        !userStopped && ConnectionRequestOwnership.isCurrent(generation) && configs.selectionVersion() == planningSelectionVersion

    private fun maybeReconnect() {
        val status = VpnManager.status.value
        if (status.state == ConnectionState.Connected) {
            retryOwner.reset()
            return
        }
        if (status.state != ConnectionState.Error || userStopped) return
        // Recovery belongs to the failed tunnel, not a subsequently selected row.
        val id = status.runningProfile?.id ?: return
        if (resolve(id) == null) return
        val policy = readPolicies()[id] ?: TunnelPolicy()
        if (!policy.reconnect) return
        if (reconnectJob?.isActive == true) return
        val ticket = retryOwner.reserve(id, status.sessionId, configs.selectionVersion(),
            policy.maxAttempts, policy.initialDelay, policy.maxDelay) ?: return
        val requestGeneration = ConnectionRequestOwnership.snapshot()
        reconnectTicket = ticket
        reconnectJob = scope.launch {
            try {
                delay(ticket.delayMillis)
                if (userStopped || !ConnectionRequestOwnership.isCurrent(requestGeneration) ||
                    VpnManager.status.value.state != ConnectionState.Error || resolve(id) == null) {
                    return@launch
                }
                if (!hasUsableInternet()) {
                    awaitUsableInternet(OFFLINE_RECONNECT_WAIT_MS)
                }
                val current = VpnManager.status.value
                if (!userStopped && ConnectionRequestOwnership.isCurrent(requestGeneration) &&
                    current.state == ConnectionState.Error && resolve(id) != null &&
                    retryOwner.claim(ticket, current.sessionId, configs.selectionVersion())) {
                    connect(ProfileId(id), fromUser = false)
                }
            } finally {
                retryOwner.release(ticket)
            }
        }
    }

    private fun hasUsableInternet(): Boolean = runCatching {
        val cm = host.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val networks = cm.allNetworks
        networks.any { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@any false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        }
    }.getOrDefault(true)

    private suspend fun awaitUsableInternet(timeoutMs: Long): Boolean {
        if (hasUsableInternet()) return true
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                ready.complete(true)
            }
        }
        val watched = dev.cluvex.zedsecure.core.UnderlyingNetwork.watch(host, callback).isSuccess
        if (!watched) return false
        return try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { ready.await() } == true
        } finally {
            dev.cluvex.zedsecure.core.UnderlyingNetwork.unwatch(host, callback)
        }
    }

    override fun onHostDestroyed() {
        runCatching { app.unregisterActivityLifecycleCallbacks(lifecycleCallbacks) }
        onCancelLatencyTest()
        ConnectionRequestOwnership.cancel(ownedRequestGeneration)
        planningJob?.cancel()
        reconnectJob?.cancel()
        retryOwner.release(reconnectTicket)
        scope.cancel()
    }

    override fun onImportText(text: String) {
        scope.launch(Dispatchers.IO) {
            try {
                com.toclient.ui.state.BoundedImportInput.requireTextSize(text)
            } catch (error: IllegalArgumentException) {
                withContext(Dispatchers.Main) { host.showCoreMessage(error.message.orEmpty()) }
                return@launch
            }
            val trimmed = text.trim()
            val deep = DeepLinkParser.parse(trimmed)
            if (deep != null) {
                withContext(Dispatchers.Main) { importDeepLink(deep) }
                return@launch
            }
            val result = configs.importPasted(trimmed)
            withContext(Dispatchers.Main) {
                result.onSuccess { imported ->
                    host.showCoreMessage(
                        if (imported.count > 0) host.getString(dev.cluvex.zedsecure.R.string.to_imported_count, imported.count)
                        else if (imported.duplicates > 0) host.getString(dev.cluvex.zedsecure.R.string.to_already_added)
                        else host.getString(dev.cluvex.zedsecure.R.string.to_nothing_new_to_import),
                    )
                }.onFailure {
                    host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_import_failed))
                }
            }
        }
    }

    override fun onQrScanRequested() {
        host.onActivityResultExtra = callback@{ requestCode, resultCode, data ->
            if (requestCode != REQUEST_QR_SCAN) return@callback false
            host.onActivityResultExtra = null
            if (resultCode == android.app.Activity.RESULT_OK) {
                data?.getStringExtra(QrScanActivity.EXTRA_RESULT)?.let(host::acceptQrResult)
            }
            true
        }
        host.startActivityForResult(Intent(host, QrScanActivity::class.java), REQUEST_QR_SCAN)
    }

    override fun onImportBytes(bytes: ByteArray) {
        if (bytes.size > com.toclient.ui.state.BoundedImportInput.PROFILE_BYTES) {
            host.showCoreMessage("Import exceeds the ${com.toclient.ui.state.BoundedImportInput.PROFILE_BYTES} byte size limit")
            return
        }
        scope.launch(Dispatchers.IO) {
        if (bytes.size >= 4 && bytes.copyOfRange(0, 4).decodeToString() == "ZSX1") {
            offerLocked(bytes)
            return@launch
        }
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (text.contains("dev tun") || text.contains("\nremote ") || text.startsWith("remote ")) {
            scope.launch(Dispatchers.IO) {
                val added = configs.addOvpn(text)
                withContext(Dispatchers.Main) {
                    added.onSuccess {
                        host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_imported_named, it.name))
                    }.onFailure {
                        host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_openvpn_import_failed))
                    }
                }
            }
            return@launch
        }
        onImportText(text)
        }
    }

    override fun onAddSubscription(name: String, url: String) {
        scope.launch(Dispatchers.IO) {
            val sub = configs.addSubscription(name, url)
            val refreshed = configs.updateSubscription(sub.id)
            withContext(Dispatchers.Main) {
                refreshed.onSuccess {
                    host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_subscription_updated_count, it))
                }.onFailure {
                    host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_subscription_saved_refresh_failed))
                }
            }
        }
    }

    private var refreshedAt: MutableMap<String, Long>? = null

    override fun onRefreshSubscription(id: SubscriptionId) {
        scope.launch {
            var ready = false
            try {
                if (configs.subscriptions.value.none { it.id == id.value && it.enabled }) {
                    host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_subscription_updates_paused))
                    return@launch
                }
                val refreshed = withContext(Dispatchers.IO) { configs.updateSubscription(id.value) }
                // A simultaneous status change can reject an obsolete UI snapshot.
                var published = withContext(Dispatchers.Default) { publish(forceSnapshot = true) }
                for (i in 1..3) {
                    if (published) break
                    delay(40L * i)
                    published = withContext(Dispatchers.Default) { publish(forceSnapshot = true) }
                }
                ready = refreshed.isSuccess && published
                if (ready) {
                    val marks = refreshedAt ?: mutableMapOf<String, Long>().also { refreshedAt = it }
                    val now = android.os.SystemClock.elapsedRealtime()
                    marks.entries.removeAll { now - it.value > 10_000L }
                    marks[id.value] = now
                }
                host.showSubscriptionUpdateResult(ready)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                host.showSubscriptionUpdateResult(false)
            } finally {
                host.completeSourceRefresh(id.value, ready)
            }
        }
    }

    override fun onEditSubscription(id: SubscriptionId, name: String, url: String, userAgent: String?, intervalHours: Int?) {
        val sub = configs.subscriptions.value.firstOrNull { it.id == id.value } ?: return
        if (sub.url.isBlank()) { configs.renameSubscription(id.value, name); return }
        val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull()
        if (parsed?.scheme?.lowercase() !in listOf("https", "http") || parsed?.host.isNullOrBlank() ||
            (intervalHours != null && intervalHours !in 1..168) || userAgent?.any { it == '\r' || it == '\n' } == true) return
        configs.editSubscription(id.value, name, userAgent, url)
        configs.setSubscriptionUpdateInterval(id.value, intervalHours)
    }

    override fun onSubscriptionSchedule(enabled: Boolean, intervalHours: Int) {
        if (intervalHours !in 1..168) return
        settingsRepo.update { it.copy(autoUpdateSubscriptions = enabled, subscriptionUpdateIntervalHours = intervalHours) }
    }

    override fun onCreateGroup(name: String) { if (name.isNotBlank()) configs.addGroup(name) }

    private fun storedIds(ids: List<ProfileId>): List<String> = ids.map { it.value }
        .distinct().filter { configs.profile(it) != null && !AutoSelectIds.isAuto(it) }

    override fun onMoveProfiles(ids: List<ProfileId>, groupId: SubscriptionId?) {
        if (groupId != null && configs.subscriptions.value.none { it.id == groupId.value && it.url.isBlank() }) return
        configs.moveToGroup(storedIds(ids), groupId?.value.orEmpty())
    }

    override fun onReorderProfiles(ids: List<ProfileId>) { configs.reorder(storedIds(ids)) }
    override fun onBulkDelete(ids: List<ProfileId>) { configs.removeAll(storedIds(ids)) }
    override fun onCleanupProfiles(ids: List<ProfileId>, duplicates: Boolean) {
        val stored = storedIds(ids)
        val removed = if (duplicates) configs.removeDuplicates(stored) else configs.removeInvalid(stored)
        host.showCoreMessage(if (settingsRepo.settings.value.language == dev.cluvex.zedsecure.domain.model.AppLanguage.Persian) "$removed پیکربندی حذف شد" else "$removed configurations removed")
    }
    override fun onSortByTestResults() { configs.sortByTestResults() }

    override fun onRenameSubscription(id: SubscriptionId, name: String) {
        configs.renameSubscription(id.value, name)
    }

    override fun onSetSubscriptionEnabled(id: SubscriptionId, enabled: Boolean) {
        configs.setSubscriptionEnabled(id.value, enabled)
    }

    override fun onSubscriptionDeleted(id: SubscriptionId) {
        configs.removeSubscription(id.value, alsoRemoveServers = true)
    }

    override fun onProfileDeleted(id: ProfileId) {
        if (!AutoSelectIds.isAuto(id.value)) configs.remove(id.value)
        else if (configs.activeId.value == id.value) configs.setActive(configs.profiles.value.firstOrNull()?.id)
    }

    override fun onProfileUpdated(profile: UiProfile) {
        val policies = readPolicies().toMutableMap()
        policies[profile.id.value] = TunnelPolicy(
            dns = profile.dns.servers,
            bypassLan = profile.routing.bypassLan,
            excluded = profile.routing.excludedCidrs,
            mtu = profile.mtu,
            ipv6 = profile.ipv6Enabled,
            perAppMode = profile.perApp.mode.name,
            packages = profile.perApp.packages.toList(),
            reconnect = profile.reconnect.enabled,
            maxAttempts = profile.reconnect.maxAttempts,
            initialDelay = profile.reconnect.initialDelayMillis,
            maxDelay = profile.reconnect.maxDelayMillis,
        )
        writePolicies(policies)
        configs.profile(profile.id.value)?.let { existing ->
            if (existing.name != profile.name || existing.isFavorite != profile.isFavorite) {
                configs.update(existing.copy(name = profile.name, isFavorite = profile.isFavorite))
            }
        }
        if (configs.activeId.value == profile.id.value || configs.activeId.value == null) {
            applyPolicy(profile.id.value)
            writeRules(profile)
        }
    }

    override fun onSaveDisplayConfig(profileId: ProfileId, text: String) {
        val existing = configs.profile(profileId.value)
        scope.launch(Dispatchers.IO) {
            val result = when (existing?.source) {
                is ProfileSource.SingBox, is ProfileSource.SingBoxConfig ->
                    configs.updateSingBox(profileId.value, text)
                is ProfileSource.RawJson -> configs.updateRawJson(profileId.value, text)
                else -> Result.failure(IllegalArgumentException(
                    host.getString(dev.cluvex.zedsecure.R.string.to_profile_json_unsupported),
                ))
            }
            withContext(Dispatchers.Main) {
                result.onFailure {
                    host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_configuration_not_saved))
                }
            }
        }
    }

    override fun onBackupExport(password: CharArray) {
        if (password.size < 8) {
            password.fill('\u0000')
            host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_backup_password_too_short))
            return
        }
        val bundle = json.encodeToString(
            BackupBundle(
                version = 2,
                payloads = configs.exportAllPayloads(),
                settings = json.encodeToString(settingsRepo.settings.value),
                profiles = configs.profiles.value,
                subscriptions = configs.subscriptions.value,
                activeProfileId = configs.activeId.value,
                policies = readPolicies(),
            ),
        )
        val bytes = ZsxCrypto.seal(
            ZsxSealRequest(
                configPayload = bundle,
                nameEn = "TO Client backup",
                nameFa = "پشتیبان",
                note = "profiles-and-settings",
                expiresAt = null,
                password = String(password),
            ),
        )
        password.fill('\u0000')
        host.acceptBackupExport(bytes)
    }

    override fun onBackupRestore(bytes: ByteArray, password: CharArray) {
        if (bytes.size > com.toclient.ui.state.BoundedImportInput.BACKUP_BYTES) {
            password.fill('\u0000')
            host.showCoreMessage("Import exceeds the ${com.toclient.ui.state.BoundedImportInput.BACKUP_BYTES} byte size limit")
            return
        }
        val secret = String(password).ifBlank { null }
        password.fill('\u0000')
        scope.launch(Dispatchers.IO) {
            val restored = runCatching {
                val payload = ZsxCrypto.open(bytes, secret)
                    val bundle = runCatching { json.decodeFromString<BackupBundle>(payload) }.getOrNull()
                    if (bundle != null) {
                        if (bundle.version >= 2 && bundle.profiles != null && bundle.subscriptions != null) {
                            configs.restoreSnapshot(
                                profiles = bundle.profiles,
                                subscriptions = bundle.subscriptions,
                                activeId = bundle.activeProfileId,
                            )
                            writePolicies(bundle.policies)
                        } else if (bundle.payloads.isNotBlank()) {
                            configs.importText(bundle.payloads)
                        }
                        runCatching { json.decodeFromString<AppSettings>(bundle.settings) }
                            .onSuccess { restored -> settingsRepo.update { restored } }
                        dev.cluvex.zedsecure.R.string.to_backup_restored
                    } else {
                        configs.importLocked(bytes, secret).getOrThrow()
                        dev.cluvex.zedsecure.R.string.to_locked_config_imported
                    }
            }
            withContext(Dispatchers.Main) {
                restored.onSuccess { host.showCoreMessage(host.getString(it)) }.onFailure {
                    host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_backup_open_failed))
                }
            }
        }
    }

    override fun onQuickPing() {
        scope.launch(Dispatchers.IO) {
            val session = VpnManager.status.value
            val connected = session.state == ConnectionState.Connected
            val outcome = if (connected) PingService.activeConnectionHealth() else null
            val ms = outcome?.takeIf { it.ok }?.ms ?: -1L
            val id = session.runningProfile?.id
            if (VpnManager.status.value.sessionId != session.sessionId ||
                VpnManager.status.value.state != session.state) return@launch
            if (ms > 0 && id != null && !AutoSelectIds.isAuto(id)) configs.setPing(id, ms.toInt())
            withContext(Dispatchers.Main) {
                if (VpnManager.status.value.sessionId != session.sessionId ||
                    VpnManager.status.value.state != session.state) return@withContext
                host.applyQuickPing(
                    when {
                        !connected -> "connect"
                        ms > 0 -> "$ms ms"
                        else -> "failed"
                    },
                )
            }
        }
    }

    override fun onIcmpPing(profileId: ProfileId, generation: Int) {
        scope.launch(Dispatchers.IO) {
            val snapshot = configs.state.value
            val profile = snapshot.profiles.firstOrNull { it.id == profileId.value }
            val target = profile?.address?.trim().orEmpty()
            val outcome = if (target.isBlank() || target == "-") {
                dev.cluvex.zedsecure.data.net.IcmpPing.Outcome(
                    dev.cluvex.zedsecure.data.net.IcmpPing.Status.INVALID_TARGET,
                    detail = "invalid target",
                )
            } else {
                dev.cluvex.zedsecure.data.net.IcmpPing.measure(target)
            }
            val code = when (outcome.status) {
                dev.cluvex.zedsecure.data.net.IcmpPing.Status.OK -> "ok"
                dev.cluvex.zedsecure.data.net.IcmpPing.Status.TIMEOUT -> "timeout"
                dev.cluvex.zedsecure.data.net.IcmpPing.Status.INVALID_TARGET -> "invalid"
                dev.cluvex.zedsecure.data.net.IcmpPing.Status.UNAVAILABLE -> "unavailable"
            }
            withContext(Dispatchers.Main) {
                val measured = code to (outcome.millis ?: -1L)
                if (host.isCurrentProbe("icmp", generation) && persistManualPing(profile, snapshot, measured))
                    host.applyMeasuredPing("icmp", generation, code, measured.second, profileId.value)
            }
        }
    }

    override fun onTcpPing(profileId: ProfileId, generation: Int) {
        scope.launch(Dispatchers.IO) {
            val snapshot = configs.state.value
            val profile = snapshot.profiles.firstOrNull { it.id == profileId.value }
            val target = profile?.address?.trim().orEmpty()
            val port = profile?.port ?: 0
            if (target.isBlank() || target == "-" || port !in 1..65535) {
                withContext(Dispatchers.Main) {
                    host.applyMeasuredPing("tcp", generation, "invalid", -1L, profileId.value)
                }
                return@launch
            }
            val ms = runCatching { PingService.tcpPing(target, port) }.getOrDefault(-1L)
            withContext(Dispatchers.Main) {
                val measured = (if (ms > 0) "ok" else "timeout") to ms
                if (host.isCurrentProbe("tcp", generation) && persistManualPing(profile, snapshot, measured))
                    host.applyMeasuredPing("tcp", generation, measured.first, ms, profileId.value)
            }
        }
    }

    override fun onLatencyDiagnostic() {
        onQuickPing()
    }

    // Main owns job replacement. Every delivery (including completion) is scoped to its run.
    @Volatile private var pingRun: Any? = null
    private var pingJob: Job? = null
    // A non-interruptible platform call can return late. Bound overlap across rapid restarts.


    override fun onCancelLatencyTest() {
        pingRun = null
        pingJob?.cancel()
        pingJob = null
    }

    private fun launchPingBatch(block: suspend (Any) -> Unit) {
        onCancelLatencyTest()
        val token = Any()
        pingRun = token
        pingJob = scope.launch(Dispatchers.Main) {
            try {
                withContext(Dispatchers.IO) { block(token) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (pingRun === token) host.showPingFailure()
            } finally {
                if (pingRun === token) {
                    pingRun = null
                    pingJob = null
                    if (!host.isFinishing && !host.isDestroyed) host.finishLatencyTest()
                }
            }
        }
    }

    override fun onSubscriptionPing(
        profileIds: List<ProfileId>,
        kind: String,
        generation: Int,
        selectFastest: Boolean,
    ) {
        val order = profileIds.map { it.value }.distinct()
        val snapshot = configs.state.value
        val byId = snapshot.profiles.associateBy { it.id }
        val targets = order.mapNotNull { byId[it] }
        val owner = targets.firstOrNull()?.subscriptionId
        val mark = if (owner != null && targets.all { it.subscriptionId == owner }) refreshedAt?.remove(owner) else null
        val refreshedBatch = mark != null && android.os.SystemClock.elapsedRealtime() - mark in 0L..10_000L
        launchPingBatch { token ->
            if (refreshedBatch) delay(300)
            // Bound both concurrency and cancellation cost, even for thousands of rows.
            val limit = if (refreshedBatch) 4 else if (kind == "core") 8 else 16
            val next = AtomicInteger()
            coroutineScope {
                repeat(minOf(limit, targets.size)) {
                    launch(Dispatchers.IO) {
                        while (isActive && pingRun === token) {
                            val profile = targets.getOrNull(next.getAndIncrement()) ?: break
                            val measured = try {
                                probeAfterRefresh(refreshedBatch, { pingRun !== token || !isActive }) {
                                    slots.withPermit { ensureActive(); measureProbe(kind, profile) }
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) { "failed" to -1L }
                            ensureActive()
                            withContext(Dispatchers.Main) {
                                if (pingRun !== token || !host.isCurrentProbe(kind, generation)) return@withContext
                                val currentOwner = profile.subscriptionId?.let { id ->
                                    configs.state.value.subscriptions.firstOrNull { it.id == id } ==
                                        snapshot.subscriptions.firstOrNull { it.id == id }
                                } ?: true
                                if (currentOwner && measured != null && persistManualPing(profile, snapshot, measured)) {
                                    host.applyProbeResult(profile.id, kind, generation, measured.first, measured.second)
                                } else host.noteProbeFinished(profile.id, kind, generation)
                            }
                        }
                    }
                }
            }
            if (selectFastest) withContext(Dispatchers.Main) {
                if (pingRun === token && host.isCurrentProbe(kind, generation)) {
                    val best = host.fastestProbe(kind)
                    if (best != null) {
                        configs.setActive(best.first)
                        host.showFastestSelection(best.first, best.second)
                    }
                }
            }
        }
    }

    private fun persistManualPing(profile: VpnProfile?, snapshot: RepositorySnapshot, result: Pair<String, Long>): Boolean {
        if (result.first != "ok") return true
        if (profile == null || result.second !in 1L..Int.MAX_VALUE.toLong()) return false
        val owner = snapshot.subscriptions.firstOrNull { it.id == profile.subscriptionId }
        return runCatching { configs.setMeasuredPing(profile, owner, result.second.toInt()) }.getOrDefault(false)
    }

    private suspend fun measureProbe(kind: String, profile: VpnProfile): Pair<String, Long> {
        val target = profile.address.trim()
        return when (kind) {
            "icmp" -> {
                if (target.isBlank() || target == "-") return "invalid" to -1L
                val outcome = dev.cluvex.zedsecure.data.net.IcmpPing.measure(target)
                val code = when (outcome.status) {
                    dev.cluvex.zedsecure.data.net.IcmpPing.Status.OK -> "ok"
                    dev.cluvex.zedsecure.data.net.IcmpPing.Status.TIMEOUT -> "timeout"
                    dev.cluvex.zedsecure.data.net.IcmpPing.Status.INVALID_TARGET -> "invalid"
                    dev.cluvex.zedsecure.data.net.IcmpPing.Status.UNAVAILABLE -> "unavailable"
                }
                code to (outcome.millis ?: -1L)
            }
            "tcp" -> {
                val port = profile.port
                if (target.isBlank() || target == "-" || port !in 1..65535) return "invalid" to -1L
                val ms = runCatching { PingService.tcpPing(target, port) }.getOrDefault(-1L)
                if (ms > 0) "ok" to ms else "timeout" to ms
            }
            else -> {
                val ms = runCatching {
                    PingService.realDelay(profile, chainConfig = configs::chainProbeConfig)
                }.getOrDefault(-1L)
                if (ms > 0) "ok" to ms else "failed" to -1L
            }
        }
    }

    override fun onTestAllLatencies(profileIds: List<ProfileId>, selectFastest: Boolean) {
        val wanted = profileIds.map { it.value }.toSet()
        val snapshot = configs.state.value
        val targets = snapshot.profiles.filter { it.id in wanted }
        host.beginLatencyTest(targets.size)
        launchPingBatch { token ->
            val next = AtomicInteger()
            var best: Pair<String, Long>? = null
            coroutineScope {
                repeat(minOf(16, targets.size)) {
                    launch(Dispatchers.IO) {
                        while (isActive && pingRun === token) {
                            val profile = targets.getOrNull(next.getAndIncrement()) ?: break
                            val result = slots.withPermit {
                                ensureActive()
                                measureProbe(if (profile.isProxyChain) "core" else "tcp", profile)
                            }
                            ensureActive()
                            withContext(Dispatchers.Main) {
                                if (pingRun !== token) return@withContext
                                if (result.first == "ok" && persistManualPing(profile, snapshot, result) &&
                                    result.second < (best?.second ?: Long.MAX_VALUE)) best = profile.id to result.second
                                host.noteLatencyStep(profile.id)
                            }
                        }
                    }
                }
            }
            if (selectFastest) withContext(Dispatchers.Main) {
                val winner = best ?: return@withContext
                if (pingRun === token) {
                    configs.setActive(winner.first)
                    host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_selected_fastest, winner.second.toInt()))
                }
            }
        }
    }

    override fun onNotificationTrafficTotals(enabled: Boolean) {
        settingsRepo.update {
            it.copy(
                speedInNotification = enabled,
                notifChip = if (enabled) NotifChip.Total else NotifChip.Speed,
            )
        }
    }

    override fun onThemeColorChanged() {
        val state = VpnManager.status.value.state
        if (!state.isActive && !state.isTransitioning) return
        host.startService(
            Intent(host, dev.cluvex.zedsecure.core.ZedVpnService::class.java)
                .putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_REFRESH_NOTIFICATION_THEME),
        )
    }

    override fun onExitInfoRequested(profileId: ProfileId) {
        scope.launch(Dispatchers.IO) {
            val info = runCatching { NetworkInfoRepository().fetchInfo(null) }.getOrNull()
            withContext(Dispatchers.Main) {
                val place = listOfNotNull(info?.city, info?.country).joinToString(", ").ifBlank { null }
                host.applyExitInfo(info?.ipv4 ?: info?.ipv6, place, info?.isp)
            }
        }
    }

    override fun onHostIntent(action: String?, data: String?, text: String?) {
        if (action == VpnNotificationsAction.CONNECT) {
            if (!VpnManager.status.value.state.isActive &&
                !VpnManager.status.value.state.isTransitioning
            ) {
                val prefs = host.getSharedPreferences("to_client_ui", android.content.Context.MODE_PRIVATE)
                val wantGaming = prefs.getBoolean("gaming_mode", false)
                val all = configs.profiles.value
                val targetId = if (wantGaming) {
                    val savedId = prefs.getString("selected_gaming_profile", null)
                    all.firstOrNull { it.id == savedId && it.isWireguardFamily }?.id
                        ?: all.firstOrNull { it.isWireguardFamily }?.id
                } else {
                    val savedId = prefs.getString("selected_bypass_profile", null)
                    val active = configs.activeProfile()
                    active?.takeIf { !it.isWireguardFamily }?.id
                        ?: all.firstOrNull { it.id == savedId && !it.isWireguardFamily }?.id
                        ?: all.firstOrNull { !it.isWireguardFamily }?.id
                }
                if (targetId != null) onConnectRequested(ProfileId(targetId))
            }
        } else if (!text.isNullOrBlank()) onImportText(text)
        else if (!data.isNullOrBlank()) processUri(Uri.parse(data))
    }

    override fun onLanguageChanged(persian: Boolean) {
        settingsRepo.update {
            it.copy(language = if (persian) AppLanguage.Persian else AppLanguage.English)
        }
        dev.cluvex.zedsecure.core.platform.LocaleManager.reassert(
            if (persian) AppLanguage.Persian.tag else AppLanguage.English.tag,
        )
    }

    private fun processIntent(intent: Intent?) {
        if (intent == null) return
        val data = intent.data
        val scheme = data?.scheme?.lowercase()
        if (intent.action == Intent.ACTION_VIEW && scheme != null && scheme in DeepLinkParser.SCHEMES) {
            scope.launch {
                val request = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = intent.dataString.orEmpty()
                        com.toclient.ui.state.BoundedImportInput.requireTextSize(text)
                        DeepLinkParser.parse(text)
                    }.getOrNull()
                }
                if (request != null) importDeepLink(request)
                else host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_unsupported_configuration_link))
            }
            return
        }
        if (intent.action == VpnNotificationsAction.CONNECT) {
            intent.action = null
            val id = configs.activeId.value
            if (id != null && !VpnManager.status.value.state.isActive) onConnectRequested(ProfileId(id))
            return
        }
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) processUri(uri)
    }

    private fun processUri(uri: Uri) {
        scope.launch {
            try {
                val bytes = com.toclient.ui.state.BoundedImportInput.read(
                    host, uri, com.toclient.ui.state.BoundedImportInput.PROFILE_BYTES)
                onImportBytes(bytes)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                host.showCoreMessage(error.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_import_failed))
            }
        }
    }

    private suspend fun offerLocked(bytes: ByteArray) {
        val peeked = runCatching { configs.peekLocked(bytes) }
        withContext(Dispatchers.Main) {
        val meta = peeked.getOrNull()
        if (meta == null) {
            host.showCoreMessage(
                peeked.exceptionOrNull()?.message
                    ?: host.getString(dev.cluvex.zedsecure.R.string.to_locked_config_invalid),
            )
            return@withContext
        }
        if (meta.isExpired) {
            host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_locked_config_expired))
            return@withContext
        }
        VaultImportBus.request(bytes, meta)
        }
    }

    private fun importDeepLink(request: dev.cluvex.zedsecure.domain.config.DeepLinkRequest) {
        DeepLinkBus.clear()
        scope.launch(Dispatchers.IO) {
            val outcome = when (request) {
                is dev.cluvex.zedsecure.domain.config.DeepLinkRequest.Subscription ->
                    configs.importSubscriptionUrl(request.url, request.name)
                is dev.cluvex.zedsecure.domain.config.DeepLinkRequest.ConfigText ->
                    configs.importPasted(request.text)
            }
            withContext(Dispatchers.Main) {
                outcome.onSuccess {
                    host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_imported_count, it.count))
                }.onFailure {
                    host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_import_failed))
                }
            }
        }
    }

    private fun applyPolicy(id: String) {
        val policy = readPolicies()[id] ?: return
        settingsRepo.update { current ->
            current.copy(
                vpnDns = policy.dns.joinToString(",").ifBlank { current.vpnDns },
                vpnMtu = policy.mtu.coerceIn(1280, 9000),
                enableIpv6 = policy.ipv6,
                vpnBypassLan = if (policy.bypassLan) VpnBypassLan.Bypass else VpnBypassLan.NotBypass,
                tunExcludedCidrs = policy.excluded.joinToString("\n"),
                perAppProxyEnabled = policy.perAppMode != PerAppMode.ALL_APPS.name,
                perAppBypassMode = policy.perAppMode != PerAppMode.ONLY_SELECTED.name,
                perAppPackages = policy.packages.toSet(),
            )
        }
    }

    private fun writeRules(profile: UiProfile) {
        settingsRepo.update { current ->
            current.copy(rulesets = RoutingRuleStore.merge(current.rulesets, profile.routing.rules))
        }
    }

    private fun accountedTrafficOf(snapshot: RepositorySnapshot): TrafficCounter =
        (snapshot.profiles + snapshot.retiredProfiles).distinctBy { it.id }.fold(TrafficCounter()) { total, profile ->
            TrafficCounter(
                uploadedBytes = total.uploadedBytes + profile.bytesUp,
                downloadedBytes = total.downloadedBytes + profile.bytesDown,
            )
        }

    private fun trafficOf(
        status: VpnManager.Status,
        accounted: TrafficCounter,
        activeKind: String?,
    ): TrafficSnapshot {
        val connected = status.state == ConnectionState.Connected
        return TrafficSnapshot(
            capturedAtMillis = System.currentTimeMillis(),
            tun = if (connected) TrafficCounter(status.totalUpload, status.totalDownload) else TrafficCounter(),
            engineTotal = if (connected) TrafficCounter(status.totalUpload, status.totalDownload) else TrafficCounter(),
            engineOutbounds = emptyList(),
            downloadBytesPerSecond = status.downloadBps.coerceAtLeast(0L).takeIf { connected },
            uploadBytesPerSecond = status.uploadBps.coerceAtLeast(0L).takeIf { connected },
            accountedTotal = accounted,
            sessionCounterSource = TrafficSemantics.sourceFor(activeKind),
            tunSharesSessionCounter = true,
        )
    }

    private fun toUi(profile: VpnProfile, settings: AppSettings, policy: TunnelPolicy?): UiProfile? {
        val id = runCatching { ProfileId(profile.id) }.getOrNull() ?: return null
        val overlay = policy ?: policyFrom(settings)
        val rules = RoutingRuleStore.toUi(settings.rulesets)
        val ping = profile.lastPingMs
        return UiProfile(
            id = id,
            name = profile.name.ifBlank { profile.protocol.ifBlank { "Profile" } },
            engine = EngineKind.XRAY,
            secretRef = "zed:${profile.id}",
            enabled = profile.subscriptionId.isNotBlank() || profile.isManagedTunnel || profile.isLocked ||
                profile.isAutoSelect || runCatching { profile.toXrayConfigJson() }.isSuccess,
            source = if (profile.subscriptionId.isNotBlank()) {
                UiSource.Subscription(profile.subscriptionId)
            } else {
                UiSource.Manual
            },
            protocolLabel = protocolOf(profile),
            endpointLabel = profile.address.takeIf { it.isNotBlank() }?.let { "$it:${profile.port}" },
            transportLabel = profile.transportLabel.takeIf { it.isNotBlank() },
            dns = DnsPolicy(overlay.dns.ifEmpty { listOf("1.1.1.1") }),
            routing = RoutingPolicy(
                bypassLan = overlay.bypassLan,
                excludedCidrs = overlay.excluded,
                rules = rules,
            ),
            perApp = PerAppPolicy(
                mode = runCatching { PerAppMode.valueOf(overlay.perAppMode) }.getOrDefault(PerAppMode.ALL_APPS),
                packages = overlay.packages.toSet(),
            ),
            mtu = overlay.mtu.coerceIn(1280, 9000),
            ipv6Enabled = overlay.ipv6,
            reconnect = ReconnectPolicy(
                enabled = overlay.reconnect,
                maxAttempts = overlay.maxAttempts.coerceIn(0, 20),
                initialDelayMillis = overlay.initialDelay.coerceIn(0, 60_000),
                maxDelayMillis = overlay.maxDelay.coerceAtLeast(overlay.initialDelay),
            ),
            latencyMillis = ping?.takeIf { it >= 0 }?.toLong(),
            latencyStatus = when {
                ping == null -> LatencyTestStatus.NOT_TESTED
                ping >= 0 -> LatencyTestStatus.SUCCESS
                else -> LatencyTestStatus.FAILED
            },
            originalUri = profile.storedOriginalUri(),
            isFavorite = profile.isFavorite,
            canEditJson = ProfileUiCapabilities.canEditJson(profile.source),
            canEditTyped = ProfileUiCapabilities.canEditTyped(profile.source),
            dnsPolicyEditable = ProfileUiCapabilities.supportsGenericDnsPolicy(profile.source),
        )
    }

    private fun toUiSub(sub: dev.cluvex.zedsecure.domain.config.Subscription, profiles: List<VpnProfile>): UiSubscription? {
        val id = runCatching { SubscriptionId(sub.id) }.getOrNull() ?: return null
        val hostName = runCatching { Uri.parse(sub.url).host }.getOrNull()
        return UiSubscription(
            id = id,
            name = sub.name.ifBlank { hostName ?: "Subscription" },
            urlSecretRef = "sub:${sub.id}",
            enabled = sub.enabled,
            updateIntervalHours = dev.cluvex.zedsecure.domain.config.SubscriptionSchedule.intervalHours(sub, settingsRepo.settings.value.subscriptionUpdateIntervalHours),
            lastSuccessMillis = sub.lastUpdated.takeIf { it > 0 },
            profileCount = profiles.count { it.subscriptionId == sub.id },
            sourceHost = hostName,
            uploadedBytes = sub.upload?.coerceAtLeast(0),
            downloadedBytes = sub.download?.coerceAtLeast(0),
            totalBytes = sub.total?.coerceAtLeast(0),
            expiresAtMillis = sub.expireAt?.takeIf { it > 0 },
            sourceUrl = sub.url.takeIf { it.isNotBlank() },
            isManualGroup = sub.url.isBlank(),
            userAgent = sub.userAgent,
            userUpdateIntervalHours = sub.userUpdateIntervalHours,
            providerUpdateIntervalHours = sub.updateIntervalHours,
        )
    }

    private fun toUiConnection(status: VpnManager.Status, profiles: List<UiProfile>): UiConnection {
        // An adopted platform session may have no recoverable profile snapshot.
        // Its opaque session ID is deliberately not the currently selected profile.
        val id = status.runningProfile?.id?.let(::ProfileId)
            ?: ProfileId("unavailable-session-${status.sessionId}")
        return when (status.state) {
            ConnectionState.Idle -> UiConnection.Idle
            ConnectionState.Connecting -> {
                val profileId = id ?: return UiConnection.Idle
                when (status.stage) {
                    "Engine" -> UiConnection.StartingEngine(profileId)
                    "Interface" -> UiConnection.EstablishingTun(profileId)
                    "Tunnel" -> UiConnection.StartingBridge(profileId)
                    else -> UiConnection.Preparing(profileId)
                }
            }
            ConnectionState.Connected -> {
                val profileId = id ?: return UiConnection.Idle
                if (seenSession != status.sessionId) {
                    seenSession = status.sessionId
                    connectedAt = System.currentTimeMillis()
                }
                UiConnection.Connected(profileId, connectedAt, status.sessionId.toLong())
            }
            ConnectionState.Reconnecting -> {
                val profileId = id ?: return UiConnection.Idle
                UiConnection.Reconnecting(profileId, reconnectAttempt.coerceAtLeast(1), status.error ?: "Network changed")
            }
            ConnectionState.Disconnecting -> UiConnection.Stopping(id)
            ConnectionState.Error -> UiConnection.Failed(
                profileId = id,
                reason = FailureReason.ENGINE_START_FAILED,
                message = status.error ?: "Connection failed",
                recoverable = true,
            )
        }
    }

    private fun protocolOf(profile: VpnProfile): String = when {
        profile.isAutoSelect -> "Auto"
        profile.isDnsTunnel -> "DNS tunnel"
        profile.isMasterDns -> "MasterDNS"
        profile.isIkev2 -> "IKEv2"
        profile.isSsh -> "SSH"
        profile.isWireguardFamily -> if (profile.protocol.equals("AMNEZIAWG", ignoreCase = true)) "AmneziaWG" else "WireGuard"
        profile.isProxyChain -> "Chain"
        profile.isCrossChain -> "Cross-chain"
        profile.isSingBox || profile.isSingBoxConfig -> profile.protocol.ifBlank { "sing-box" }
        else -> profile.protocol.ifBlank { "Xray" }
    }

    private fun autoProfiles(snapshot: RepositorySnapshot): List<VpnProfile> {
        val ids = buildList {
            if (snapshot.profiles.any { !it.isLocked }) add(AutoSelectIds.ALL)
            if (snapshot.profiles.any { !it.isLocked && it.subscriptionId.isBlank() &&
                (it.source is ProfileSource.Link || it.source is ProfileSource.RawJson || it.source is ProfileSource.SingBox) }) {
                add(AutoSelectIds.MANUAL)
            }
            snapshot.subscriptions.forEach { add(AutoSelectIds.of(it.id)) }
        }
        return ids.mapNotNull { configs.autoSelectProfile(it, snapshot) }
    }

    private fun resolve(id: String): VpnProfile? =
        configs.profile(id) ?: configs.autoSelectProfile(id)

    private fun policyFrom(settings: AppSettings) = TunnelPolicy(
        dns = settings.vpnDns.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("1.1.1.1") },
        bypassLan = settings.vpnBypassLan != VpnBypassLan.NotBypass,
        excluded = settings.tunExcludedCidrs.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(),
        mtu = settings.vpnMtu.coerceIn(1280, 9000),
        ipv6 = settings.enableIpv6,
        perAppMode = when {
            !settings.perAppProxyEnabled -> PerAppMode.ALL_APPS.name
            settings.perAppBypassMode -> PerAppMode.BYPASS_SELECTED.name
            else -> PerAppMode.ONLY_SELECTED.name
        },
        packages = settings.perAppPackages.toList(),
    )

    private fun readPolicies(): Map<String, TunnelPolicy> {
        val raw = prefs.getString(POLICY_KEY, null) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, TunnelPolicy>>(raw) }.getOrDefault(emptyMap())
    }

    private fun writePolicies(policies: Map<String, TunnelPolicy>) {
        prefs.edit().putString(POLICY_KEY, json.encodeToString(policies)).apply()
        synchronized(this) { policyVersion += 1L }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            host.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 102)
        }
    }

    private fun installCertificateHook() {
        dev.cluvex.zedsecure.core.CertImportAndroid.install()
        host.onActivityResultExtra = { request, result, _ ->
            if (request != CERT_REQUEST) false else {
                certWaiter?.complete(
                    if (result == android.app.Activity.RESULT_OK) {
                        dev.cluvex.zedsecure.ui.servers.CertInstallResult.Installed
                    } else {
                        dev.cluvex.zedsecure.ui.servers.CertInstallResult.Cancelled
                    },
                )
                certWaiter = null
                true
            }
        }
        dev.cluvex.zedsecure.core.CertImportAndroid.installer = { bytes, name ->
            val deferred = kotlinx.coroutines.CompletableDeferred<dev.cluvex.zedsecure.ui.servers.CertInstallResult>()
            certWaiter = deferred
            val intent = android.security.KeyChain.createInstallIntent().apply {
                putExtra(android.security.KeyChain.EXTRA_PKCS12, bytes)
                if (name.isNotBlank()) putExtra(android.security.KeyChain.EXTRA_NAME, name)
            }
            withContext(Dispatchers.Main) {
                runCatching { host.startActivityForResult(intent, CERT_REQUEST) }
                    .onFailure {
                        certWaiter = null
                        deferred.complete(dev.cluvex.zedsecure.ui.servers.CertInstallResult.Unsupported)
                    }
            }
            deferred.await()
        }
    }

    private fun showVault(pending: VaultImportBus.Pending) {
        val password = EditText(host).apply {
            hint = host.getString(dev.cluvex.zedsecure.R.string.to_password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        host.themedDialogBuilder()
            .setTitle(pending.metadata.nameEn.ifBlank { pending.metadata.nameFa }
                .ifBlank { host.getString(dev.cluvex.zedsecure.R.string.to_locked_config) })
            .setMessage(pending.metadata.note.ifBlank { null })
            .setView(if (pending.metadata.passwordProtected) password else null)
            .setPositiveButton(host.getString(dev.cluvex.zedsecure.R.string.to_action_import)) { _, _ ->
                val secret = password.text?.toString()?.ifBlank { null }
                configs.importLocked(pending.bytes, secret)
                    .onSuccess {
                        VaultImportBus.clear()
                        host.showCoreMessage(host.getString(dev.cluvex.zedsecure.R.string.to_locked_config_imported))
                    }
                    .onFailure {
                        host.showCoreMessage(it.message ?: host.getString(dev.cluvex.zedsecure.R.string.to_unlock_failed))
                    }
            }
            .setNegativeButton(host.getString(dev.cluvex.zedsecure.R.string.to_action_cancel)) { _, _ ->
                VaultImportBus.clear()
            }
            .show()
    }

    private object VpnNotificationsAction {
        const val CONNECT = "dev.cluvex.zedsecure.action.CONNECT"
    }

    companion object {
        private val slots = kotlinx.coroutines.sync.Semaphore(24)
        private val retryOwner = ReconnectOwnership()
        internal fun supersedeAutomaticRetry() { retryOwner.reset() }
        private const val REQUEST_QR_SCAN = 7_104
        private const val OFFLINE_RECONNECT_WAIT_MS = 30_000L
        private const val POLICY_PREFS = "to_zed_policy"
        private const val POLICY_KEY = "policies"
        private const val CERT_REQUEST = 410
        private var certWaiter: kotlinx.coroutines.CompletableDeferred<dev.cluvex.zedsecure.ui.servers.CertInstallResult>? = null
    }
}

private data class CachedCatalog(
    val snapshot: RepositorySnapshot,
    val settings: AppSettings,
    val policyVersion: Long,
    val overlays: Map<String, TunnelPolicy>,
    val uiProfiles: List<UiProfile>,
    val subs: List<UiSubscription>,
    val display: Map<String, String>,
    val selectedProfileId: ProfileId?,
    val selectedSubscriptionId: SubscriptionId?,
    val accountedTotal: TrafficCounter,
)

private data class PendingStart(
    val plan: StartPlanner.Plan.Start,
    val generation: Long,
    val profileId: String,
)

private data class PendingIkev2(
    val remark: String,
    val generation: Long,
    val profileId: String,
    val sessionId: Int,
)

@Serializable
private data class TunnelPolicy(
    val dns: List<String> = listOf("1.1.1.1", "1.0.0.1"),
    val bypassLan: Boolean = true,
    val excluded: List<String> = emptyList(),
    val mtu: Int = 1500,
    val ipv6: Boolean = false,
    val perAppMode: String = "ALL_APPS",
    val packages: List<String> = emptyList(),
    val reconnect: Boolean = true,
    val maxAttempts: Int = 5,
    val initialDelay: Long = 1000,
    val maxDelay: Long = 30_000,
)

@Serializable
private data class BackupBundle(
    val version: Int = 1,
    val payloads: String = "",
    val settings: String = "",
    val profiles: List<VpnProfile>? = null,
    val subscriptions: List<dev.cluvex.zedsecure.domain.config.Subscription>? = null,
    val activeProfileId: String? = null,
    val policies: Map<String, TunnelPolicy> = emptyMap(),
)
