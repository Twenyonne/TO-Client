package com.toclient.integration

import android.app.Application
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import dev.cluvex.zedsecure.ZedSecureApp
import dev.cluvex.zedsecure.core.AutoSelect
import dev.cluvex.zedsecure.core.StartPlanner
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.config.InMemoryKeyValueStore
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.di.AppContainer
import dev.cluvex.zedsecure.domain.config.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChainPlannerRegressionTest {
    private fun allocate(type: Class<*>): Any {
        val u = Class.forName("sun.misc.Unsafe")
        val instance = u.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return u.getMethod("allocateInstance", Class::class.java).invoke(instance, type)
    }
    private fun put(owner: Any, name: String, value: Any?) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)

    private fun fixture(block: (StartPlanner, ConfigRepository, VpnProfile, VpnProfile, VpnProfile) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repo = ConfigRepository(InMemoryKeyValueStore())
        fun link(host: String, name: String) = "vless://11111111-1111-4111-8111-111111111111@$host:443#$name"
        repo.importText(link("192.0.2.1", "Local A") + "\n" + link("192.0.2.2", "Local B")).getOrThrow()
        val a = repo.profiles.value[0];val b = repo.profiles.value[1]
        val subscription = repo.addSubscription("Remote", "https://fixture.example/sub")
        repo.importText(link("192.0.2.3", "Remote"), subscription.id).getOrThrow()
        val remote = repo.profiles.value.last()
        val container = allocate(AppContainer::class.java)
        put(container, "configRepository", repo);put(container, "settingsRepository", SettingsRepository(context))
        val app = ZedSecureApp()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        put(app, "containerRef", container)
        val wrapper = object : ContextWrapper(context) { override fun getApplicationContext() = app }
        VpnManager.onDisconnected()
        try { block(StartPlanner(wrapper), repo, a, b, remote) }
        finally { AutoSelect.clearPrepared();VpnManager.onDisconnected() }
    }
    @Test fun `retained engines plan expected kinds`() = fixture { planner, repo, a, _, _ ->
        val ssh = repo.addSsh(SshProfile(host = "ssh.example", port = 22, username = "alice", password = "pw"), "SSH")
        val sshPlan = planner.plan(ssh) as StartPlanner.Plan.Start
        assertEquals(VpnManager.KIND_SSH, sshPlan.kind)

        val dnstt = repo.addDnsTunnel(
            DnsTunnelProfile(engine = DnsTunnelProfile.ENGINE_DNSTT, domain = "t.example.com", publicKey = "abc"),
            "DNSTT",
        )
        val dnsPlan = planner.plan(dnstt) as StartPlanner.Plan.Start
        assertEquals(VpnManager.KIND_DNS_TUNNEL, dnsPlan.kind)

        val wg = ConfigParser.parse("wireguard://cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MDA9@wg.example:51820?publickey=cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5MDAwMD0%3D&address=10.8.0.2/32#WG")
        repo.importText("wireguard://cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MDA9@wg.example:51820?publickey=cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5MDAwMD0%3D&address=10.8.0.2/32#WG").getOrThrow()
        val wgProfile = repo.profiles.value.first { it.isWireguardFamily }
        assertEquals(VpnManager.KIND_AMNEZIAWG, planner.engineKindOf(wgProfile))
        assertNotNull(wg)
    }
    @Test fun `Xray on Xray fails planning rather than replacing the running carrier`() = fixture { planner, _, a, b, _ ->
        assertTrue(planner.plan(VpnProfile.fromCrossChain(a.id, b.id, "bad", 0, "Bad")) is StartPlanner.Plan.Failure)
    }
    @Test fun `three hop Proxy chain generates usable planner config without changing active session`() = fixture { planner, repo, a, b, remote ->
        val ids = listOf(a.id, b.id, remote.id)
        val chain = VpnProfile.fromProxyChain(ids, "chain", 0, "Three")
        val before = VpnManager.status.value
        val plan = planner.plan(chain) as StartPlanner.Plan.Start
        assertEquals(VpnManager.KIND_XRAY, plan.kind)
        val out = Json.parseToJsonElement(plan.configJson).jsonObject["outbounds"]!!.jsonArray.map { it.jsonObject }.associateBy { it["tag"]!!.jsonPrimitive.content }
        assertTrue("proxy-h0" in out);assertTrue("proxy-h1" in out);assertTrue("proxy" in out)
        assertEquals(before, VpnManager.status.value)
    }
}
