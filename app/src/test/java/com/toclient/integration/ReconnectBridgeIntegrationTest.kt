package com.toclient.integration

import android.app.Application
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import com.toclient.android.MainActivity
import com.toclient.ui.state.ProfileId
import dev.cluvex.zedsecure.ZedSecureApp
import dev.cluvex.zedsecure.core.StartPlanner
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.config.InMemoryKeyValueStore
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.di.AppContainer
import dev.cluvex.zedsecure.domain.config.VpnProfile
import dev.cluvex.zedsecure.domain.model.RunMode
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReconnectBridgeIntegrationTest {
    private fun allocate(type: Class<*>): Any {
        val u = Class.forName("sun.misc.Unsafe")
        val instance = u.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return u.getMethod("allocateInstance", Class::class.java).invoke(instance, type)
    }
    private fun put(owner: Any, name: String, value: Any?) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)
    private fun field(owner: Any, name: String) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    private fun resetOwner() {
        (ZedSecureCoreBridge::class.java.getDeclaredField("retryOwner").apply { isAccessible = true }
            .get(null) as ReconnectOwnership).reset()
    }
    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("production retry did not complete its owned decision", condition())
    }
    private fun markOnline(host: MainActivity) {
        val cm = host.getSystemService(ConnectivityManager::class.java) ?: return
        val net = cm.activeNetwork ?: cm.allNetworks.firstOrNull() ?: return
        val caps = ShadowNetworkCapabilities.newInstance()
        val shadowCaps = shadowOf(caps)
        shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        shadowOf(cm).setNetworkCapabilities(net, caps)
    }
    private fun fixture(delay: Long, test: (ZedSecureCoreBridge, ConfigRepository, VpnProfile, VpnProfile) -> Unit) {
        VpnManager.onDisconnected(); resetOwner()
        MainActivity.coreInstaller = null; MainActivity.corePreload = null
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        markOnline(host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repo = ConfigRepository(InMemoryKeyValueStore())
        repo.importText("vless://11111111-1111-4111-8111-111111111111@192.0.2.1:443#A\n" +
            "vless://11111111-1111-4111-8111-111111111111@192.0.2.2:443#B").getOrThrow()
        val a = repo.profiles.value[0]; val b = repo.profiles.value[1]
        val settings = SettingsRepository(host)
        // No native VPN is started in this host test; the real planner and
        // AndroidVpn handoff run in the existing proxy-only mode.
        settings.update { it.copy(runMode = RunMode.ProxyOnly) }
        val container = allocate(AppContainer::class.java)
        put(container, "configRepository", repo); put(container, "settingsRepository", settings)
        val app = ZedSecureApp()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, host.application)
        put(app, "containerRef", container)
        val wrapper = object : ContextWrapper(host) { override fun getApplicationContext() = app }
        val bridge = allocate(ZedSecureCoreBridge::class.java) as ZedSecureCoreBridge
        put(bridge, "host", host); put(bridge, "app", app); put(bridge, "scope", scope)
        put(bridge, "planner\$delegate", lazyOf(StartPlanner(wrapper)))
        put(bridge, "json", Json { ignoreUnknownKeys = true; encodeDefaults = true })
        put(bridge, "ownedRequestGeneration", -1L)
        val prefs = host.getSharedPreferences("retry-fixture", 0)
        prefs.edit().putString("policies", """{"${a.id}":{"initialDelay":$delay,"maxDelay":$delay}}""").commit()
        put(bridge, "prefs", prefs)
        VpnManager.onStartingSession(a.name, a); VpnManager.onConnected(a.name)
        repo.setActive(b.id)
        VpnManager.onError("carrier failed")
        try { test(bridge, repo, a, b) }
        finally {
            bridge.onHostDestroyed(); scope.cancel(); resetOwner(); VpnManager.onDisconnected()
            controller.pause().stop().destroy()
        }
    }
    private fun retry(bridge: ZedSecureCoreBridge) =
        ZedSecureCoreBridge::class.java.getDeclaredMethod("maybeReconnect").apply { isAccessible = true }.invoke(bridge)

    @Test fun retriesActualFailedRunningProfileWithoutChangingFutureSelection() = fixture(0) { bridge, repo, a, b ->
        retry(bridge)
        await { VpnManager.status.value.sessionId > 0 && VpnManager.status.value.state.isTransitioning }
        assertEquals(a.id, VpnManager.status.value.runningProfile!!.id)
        assertEquals(b.id, repo.activeId.value)
    }
    @Test fun explicitSelectionCancelsThePendingProductionRetry() = fixture(10_000) { bridge, repo, _, b ->
        retry(bridge)
        val job = field(bridge, "reconnectJob") as Job
        bridge.onSelectProfile(ProfileId(b.id))
        assertTrue(job.isCancelled)
        assertEquals(b.id, repo.activeId.value)
        assertEquals(dev.cluvex.zedsecure.domain.model.ConnectionState.Error, VpnManager.status.value.state)
    }
    @Test fun manualConnectSupersedesPendingRetryAndTargetsB() = fixture(10_000) { bridge, _, _, b ->
        retry(bridge)
        val old = field(bridge, "reconnectJob") as Job
        bridge.onConnectRequested(ProfileId(b.id))
        await { VpnManager.status.value.state.isTransitioning }
        assertTrue(old.isCancelled)
        assertEquals(b.id, VpnManager.status.value.runningProfile!!.id)
    }
    @Test fun destructionCancelsOnlyHostRetryNotFailedSessionIdentity() = fixture(10_000) { bridge, _, a, _ ->
        retry(bridge)
        val old = field(bridge, "reconnectJob") as Job
        val before = VpnManager.status.value
        bridge.onHostDestroyed()
        assertTrue(old.isCancelled)
        assertEquals(before, VpnManager.status.value)
        assertEquals(a.id, VpnManager.status.value.runningProfile!!.id)
    }
    @Test fun newerTilePlanningCannotBeSupersededByOldAutomaticRetry() = fixture(100) { bridge, _, _, _ ->
        retry(bridge)
        val old = field(bridge, "reconnectJob") as Job
        ConnectionRequestOwnership.begin()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        await { old.isCompleted }
        assertEquals(dev.cluvex.zedsecure.domain.model.ConnectionState.Error, VpnManager.status.value.state)
    }

    @Test fun rapidRepeatedStartsKeepOnePlanUntilStop() = fixture(0) { bridge, _, _, b ->
        bridge.onConnectRequested(ProfileId(b.id))
        val plan = field(bridge, "planningJob")
        repeat(20) { bridge.onConnectRequested(ProfileId(b.id)) }
        assertSame(plan, field(bridge, "planningJob"))
        await { VpnManager.status.value.state.isTransitioning }
        val session = VpnManager.status.value.sessionId
        bridge.onDisconnectRequested()
        repeat(20) { bridge.onConnectRequested(ProfileId(b.id)); bridge.onDisconnectRequested() }
        assertEquals(session, VpnManager.status.value.sessionId)
        assertEquals(dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting, VpnManager.status.value.state)
    }
}
