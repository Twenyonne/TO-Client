package dev.cluvex.zedsecure.core

import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import dev.cluvex.zedsecure.core.AppLog as Log
import dev.cluvex.zedsecure.domain.config.DnsGuard
import dev.cluvex.zedsecure.domain.config.ServerConfig
import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.VpnBypassLan
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.amnezia.awg.GoBackend

class AmneziaWgEngine(
    private val service: VpnService,
    private val session: String,
    private val settings: AppSettings,
    private val onTunEstablished: (ParcelFileDescriptor) -> Unit,
    private val createTun: (VpnService.Builder) -> ParcelFileDescriptor? = { it.establish() },
    private val applyAppRules: VpnService.Builder.(AppSettings) -> Unit = { _ -> },
    private val addLanRoutes: VpnService.Builder.(Boolean, Boolean, String) -> Unit = { _, _, _ -> },
    private val sessionCurrent: () -> Boolean = { true },
) {
    data class MetricsDelta(
        val downDelta: Long,
        val upDelta: Long,
        val lastHandshakeEpochMillis: Long? = null,
        val endpoint: String? = null,
    )

    private val stateLock = Any()
    private val running = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var handle: Int = -1

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var isAmneziaObfs: Boolean = false
        private set

    private var lastRxBytes: Long = -1L
    private var lastTxBytes: Long = -1L

    private val firstConfigLogged = AtomicBoolean(false)
    private val healthyMarked = AtomicBoolean(false)

    val isRunning: Boolean
        get() = running.get() && !stopped.get() && handle >= 0

    fun markHealthy() {
        if (healthyMarked.compareAndSet(false, true)) {
            AwgCrashGuard.markHealthy(service)
        }
    }

    suspend fun start(rawConfig: String) {
        if (stopped.get() || !sessionCurrent()) return
        firstConfigLogged.set(false)
        healthyMarked.set(false)
        AwgCrashGuard.markStep(service, "before_load", markInFlight = true)
        check(GoBackend.ensureLoaded()) {
            AwgCrashGuard.markHealthy(service)
            "AmneziaWG native library (libwg-go.so) is not loaded"
        }
        AwgCrashGuard.markStep(service, "after_load")

        val server = AmneziaWgConfig.parseServer(rawConfig)
        val endpointIp = withContext(Dispatchers.IO) {
            resolveEndpointIp(server.address, settings.preferIpv6)
        }
        if (stopped.get() || !sessionCurrent()) {
            AwgCrashGuard.markHealthy(service)
            return
        }

        val powerSave = runCatching {
            service.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
        }.getOrDefault(false)
        val uapiConfig = AmneziaWgConfig.buildUapiConfig(
            server = server,
            resolvedHostIp = endpointIp,
            enableIpv6 = settings.enableIpv6,
            defaultKeepaliveSeconds = AdaptivePowerPolicy.defaultKeepaliveSeconds(powerSave),
        )
        val mtu = resolveMtu(server)
        val builder = buildTunInterface(server, mtu)

        val descriptor = createTun(builder)
            ?: throw IllegalStateException("Could not create WireGuard VPN interface")
        if (stopped.get() || !sessionCurrent()) {
            runCatching { descriptor.close() }
            AwgCrashGuard.markHealthy(service)
            return
        }
        onTunEstablished(descriptor)

        AwgCrashGuard.markStep(service, "before_awgTurnOn mtu=$mtu obfs=${AmneziaWgConfig.isAmneziaObfuscated(server)}")
        val newHandle = withContext(Dispatchers.IO) {
            // Transfer a duplicated fd to awgTurnOn: Go closes its fd on awgTurnOff or on startup error,
            // leaving `descriptor` cleanly owned by ZedVpnService's ServiceSessionRuntime.
            val dupPfd = ParcelFileDescriptor.dup(descriptor.fileDescriptor)
                ?: throw IllegalStateException("Could not duplicate WireGuard TUN descriptor")
            val dupFd = try {
                dupPfd.detachFd()
            } catch (t: Throwable) {
                runCatching { dupPfd.close() }
                throw t
            }
            GoBackend.awgTurnOn("awg0", dupFd, uapiConfig)
        }
        AwgCrashGuard.markStep(service, "after_awgTurnOn handle=$newHandle")
        if (newHandle < 0) {
            AwgCrashGuard.markHealthy(service)
            throw IllegalStateException("AmneziaWG backend failed to start (code=$newHandle)")
        }

        val activeAfterStart = synchronized(stateLock) {
            if (stopped.get() || !sessionCurrent()) {
                false
            } else {
                handle = newHandle
                isAmneziaObfs = AmneziaWgConfig.isAmneziaObfuscated(server)
                lastRxBytes = -1L
                lastTxBytes = -1L
                running.set(true)
                true
            }
        }
        if (!activeAfterStart) {
            runCatching { GoBackend.awgTurnOff(newHandle) }
            AwgCrashGuard.markHealthy(service)
            return
        }

        AwgCrashGuard.markStep(service, "before_protectSockets")
        protectSockets(newHandle)
        AwgCrashGuard.markStep(service, "after_protectSockets")
        watchNetwork()
        AwgCrashGuard.markStep(service, "running")
        Log.i(
            TAG,
            "started ${if (isAmneziaObfs) "AmneziaWG" else "WireGuard"} " +
                "-> ${AmneziaWgConfig.formatEndpoint(endpointIp, server.port)} mtu=$mtu",
        )
    }

    fun readMetricsDelta(): MetricsDelta {
        val activeHandle = handle
        if (activeHandle < 0 || !isRunning) return MetricsDelta(0L, 0L)
        val logFirst = firstConfigLogged.compareAndSet(false, true)
        if (logFirst) AwgCrashGuard.markStep(service, "before_first_awgGetConfig")
        val raw = runCatching { GoBackend.awgGetConfig(activeHandle) }.getOrNull()
            ?: return MetricsDelta(0L, 0L)
        if (logFirst) AwgCrashGuard.markStep(service, "after_first_awgGetConfig len=${raw.length}")
        val telemetry = AmneziaWgConfig.parseIpcStats(raw)
        val downDelta = if (lastRxBytes < 0L) 0L else (telemetry.rxBytes - lastRxBytes).coerceAtLeast(0L)
        val upDelta = if (lastTxBytes < 0L) 0L else (telemetry.txBytes - lastTxBytes).coerceAtLeast(0L)
        lastRxBytes = telemetry.rxBytes
        lastTxBytes = telemetry.txBytes
        return MetricsDelta(
            downDelta = downDelta,
            upDelta = upDelta,
            lastHandshakeEpochMillis = telemetry.lastHandshakeEpochMillis,
            endpoint = telemetry.endpoint,
        )
    }

    fun stop() {
        val hadState = !stopped.getAndSet(true)
        running.set(false)
        unwatchNetwork()
        val handleToClose = synchronized(stateLock) {
            val current = handle
            handle = -1
            current
        }
        if (handleToClose >= 0) {
            AwgCrashGuard.markStep(service, "before_awgTurnOff", markInFlight = false)
            runCatching { GoBackend.awgTurnOff(handleToClose) }
                .onFailure { Log.w(TAG, "awgTurnOff failed", it) }
        }
        AwgCrashGuard.markHealthy(service)
        if (hadState && handleToClose >= 0) {
            Log.i(TAG, "stopped")
        }
    }

    private fun resolveMtu(server: ServerConfig): Int =
        server.wireguardMtu?.takeIf { it in 576..9000 }
            ?: settings.vpnMtu.coerceIn(1000, 1500)

    private fun buildTunInterface(server: ServerConfig, mtu: Int): VpnService.Builder {
        val builder = service.Builder()
            .setSession(session.ifBlank { "TO Client" })
            .setMtu(mtu)

        val localAddresses = server.localAddresses.mapNotNull(AmneziaWgConfig::parseCidr)
        val ipv4Locals = localAddresses.filter { ':' !in it.first }
        val ipv6Locals = localAddresses.filter { ':' in it.first }

        var addedIpv4 = false
        if (ipv4Locals.isNotEmpty()) {
            ipv4Locals.forEach { (addr, prefix) ->
                if (runCatching { builder.addAddress(addr, prefix) }.isSuccess) addedIpv4 = true
            }
        }
        if (!addedIpv4) {
            builder.addAddress(DEFAULT_IPV4_ADDR, DEFAULT_IPV4_PREFIX)
        }
        if (settings.enableIpv6) {
            ipv6Locals.forEach { (addr, prefix) ->
                runCatching { builder.addAddress(addr, prefix) }
            }
        }

        val dnsServers = resolveDnsServers(server)
        dnsServers.forEach { dns -> runCatching { builder.addDnsServer(dns) } }

        val allowed = server.allowedIps.mapNotNull(AmneziaWgConfig::parseCidr)
        val hasDefaultRoute = allowed.isEmpty() || allowed.any { (addr, prefix) ->
            prefix == 0 && (addr == "0.0.0.0" || addr == "::")
        }
        if (hasDefaultRoute) {
            val bypassLan = settings.vpnBypassLan != VpnBypassLan.NotBypass
            builder.addLanRoutes(bypassLan, settings.enableIpv6, settings.tunExcludedCidrs)
        } else {
            allowed.forEach { (addr, prefix) ->
                if (settings.enableIpv6 || ':' !in addr) {
                    runCatching { builder.addRoute(addr, prefix) }
                }
            }
        }

        builder.applyAppRules(settings)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        builder.setBlocking(true)
        return builder
    }

    private fun resolveDnsServers(server: ServerConfig): List<String> {
        val profileDns = server.dnsServers
            .map { AmneziaWgConfig.stripBracketsAndScope(it) }
            .filter { AmneziaWgConfig.isIpLiteral(it) }
            .filter { settings.enableIpv6 || ':' !in it }
            .distinct()
        if (profileDns.isNotEmpty()) return profileDns

        val settingsDns = settings.vpnDns
            .split(',', ' ', '\n', ';')
            .map { AmneziaWgConfig.stripBracketsAndScope(it) }
            .filter { AmneziaWgConfig.isIpLiteral(it) }
            .filter { settings.enableIpv6 || ':' !in it }
            .distinct()
        if (settingsDns.isNotEmpty()) return settingsDns

        val fallbackList = if (settings.remoteDnsMode == "custom") {
            listOf(settings.remoteDnsPrimary, settings.remoteDnsFallback)
        } else {
            listOf("1.1.1.1", "8.8.8.8")
        }
        return fallbackList
            .map { AmneziaWgConfig.stripBracketsAndScope(it) }
            .filter { AmneziaWgConfig.isIpLiteral(it) && (settings.enableIpv6 || ':' !in it) }
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
            .distinct()
    }

    private suspend fun resolveEndpointIp(hostRaw: String, preferIpv6: Boolean): String {
        val host = hostRaw.trim()
        require(host.isNotEmpty()) { "WireGuard endpoint host is empty" }
        if (AmneziaWgConfig.isIpLiteral(host)) {
            return AmneziaWgConfig.stripBracketsAndScope(host)
        }

        val resolved = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        val clean = resolved.filterNot { DnsGuard.isPoisoned(it.hostAddress.orEmpty()) }
        if (clean.isNotEmpty()) {
            val picked = orderResolvedIps(clean, preferIpv6).firstOrNull()
            if (picked != null) return picked
        }

        val dohIp = DnsGuard.lookup(host)?.trim()?.takeIf { AmneziaWgConfig.isIpLiteral(it) }
        if (dohIp != null) {
            return AmneziaWgConfig.stripBracketsAndScope(dohIp)
        }
        throw IllegalStateException("Could not resolve WireGuard endpoint: $host")
    }

    private fun orderResolvedIps(addresses: List<InetAddress>, preferIpv6: Boolean): List<String> {
        val v4 = addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        val v6 = addresses.filterIsInstance<Inet6Address>().mapNotNull { it.hostAddress?.substringBefore('%') }
        return if (preferIpv6) (v6 + v4).distinct() else (v4 + v6).distinct()
    }

    fun refreshNetworkProtection() {
        val activeHandle = handle
        if (activeHandle >= 0 && isRunning) {
            protectSockets(activeHandle)
        }
    }

    private fun protectSockets(activeHandle: Int) {
        if (activeHandle < 0) return
        val v4 = runCatching { GoBackend.awgGetSocketV4(activeHandle) }.getOrDefault(-1)
        if (v4 >= 0 && !service.protect(v4)) {
            Log.w(TAG, "protect(v4=$v4) returned false")
        }
        val v6 = runCatching { GoBackend.awgGetSocketV6(activeHandle) }.getOrDefault(-1)
        if (v6 >= 0 && !service.protect(v6)) {
            Log.w(TAG, "protect(v6=$v6) returned false")
        }
    }

    private fun watchNetwork() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            @Volatile private var lastNetworkHandle: Long = -1L

            private fun handleNetworkUpdate(network: Network) {
                val activeHandle = handle
                if (activeHandle < 0 || !isRunning) return
                val netHandle = network.networkHandle
                if (netHandle != lastNetworkHandle) {
                    lastNetworkHandle = netHandle
                    protectSockets(activeHandle)
                }
            }

            override fun onAvailable(network: Network) {
                handleNetworkUpdate(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: android.net.NetworkCapabilities,
            ) {
                handleNetworkUpdate(network)
            }

            override fun onLost(network: Network) {
                if (network.networkHandle == lastNetworkHandle) {
                    lastNetworkHandle = -1L
                }
                refreshNetworkProtection()
            }
        }
        UnderlyingNetwork.watch(service, callback)
            .onSuccess { networkCallback = callback }
            .onFailure { Log.w(TAG, "network watch unavailable", it) }
    }

    private fun unwatchNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        UnderlyingNetwork.unwatch(service, callback)
    }

    companion object {
        private const val TAG = "AmneziaWgEngine"
        private const val DEFAULT_IPV4_ADDR = "10.7.0.2"
        private const val DEFAULT_IPV4_PREFIX = 32
    }
}
