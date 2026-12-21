package dev.cluvex.zedsecure.data.config

import com.sun.net.httpserver.HttpServer
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.domain.config.*
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionAdmissionRegressionTest {
    private val working = "vless://11111111-1111-4111-8111-111111111111@old.example:443#Working"
    private val fresh = working.replace("old.example", "new.example").replace("Working", "Fresh")
    private val ssh = "ssh://alice,password,@203.0.113.9:2222#SSH"
    private fun fixture(body: String, type: String? = null, test: suspend (ConfigRepository, InMemoryKeyValueStore, String) -> Unit) = runBlocking {
        VpnManager.onDisconnected()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/sub") {
            if (type != null) it.responseHeaders.add("Content-Type", type)
            val bytes = body.toByteArray()
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.use { output -> output.write(bytes) }
        }
        server.start()
        try {
            val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
            val sub = repo.addSubscription("Fixture", "http://127.0.0.1:${server.address.port}/sub", "Test-UA")
            repo.importText(working, sub.id).getOrThrow()
            val old = repo.profiles.value.single()
            repo.update(old.copy(isFavorite = true, lastPingMs = 42, bytesDown = 123, bytesUp = 456))
            test(repo, store, sub.id)
        } finally { server.stop(0) }
    }
    private fun rejected(body: String, type: String? = null) = fixture(body, type) { repo, store, id ->
        val before = repo.state.value
        assertTrue(repo.updateSubscription(id).isFailure)
        assertEquals(before, repo.state.value)
        assertEquals(before, ConfigRepository(store).state.value)
    }

    @Test fun `ordinary HTML is rejected without losing known good state`() = rejected("<html>provider error</html>")
    @Test fun `HTML containing a misleading supported link is rejected`() =
        rejected("<html><body>Error\n$fresh\n</body></html>")
    @Test fun `HTML content type cannot masquerade as a subscription`() = rejected(fresh, "text/html; charset=utf-8")
    @Test fun `empty subscription is rejected`() = rejected("")
    @Test fun `malformed subscription is rejected`() = rejected("not a subscription")
    @Test fun `incomplete Xray JSON is rejected`() =
        rejected("""{"outbounds":[{"protocol":"vless","settings":{}}]}""")
    @Test fun `empty JSON subscription is rejected`() = rejected("[]")
    @Test fun `missing Xray credentials are rejected`() =
        rejected("""{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"server.example","port":443,"users":[]}]}}]}""")
    @Test fun `pinned Xray Hysteria schema remains admissible`() =
        fixture("""{"outbounds":[{"protocol":"hysteria","settings":{"version":2,"address":"hy.example","port":443},"streamSettings":{"network":"hysteria","security":"tls","tlsSettings":{"serverName":"hy.example"}}}]}""") { repo, _, id ->
            assertEquals(1, repo.updateSubscription(id).getOrThrow())
            assertEquals(id, repo.profiles.value.single().subscriptionId)
        }
    @Test fun `wrong pinned Xray Hysteria version is rejected`() =
        rejected("""{"outbounds":[{"protocol":"hysteria","settings":{"version":1,"address":"hy.example","port":443}}]}""")
    @Test fun `supported invalid entry rejects the whole partial replacement`() = rejected("$fresh\nvless://")
    @Test fun `unknown URI schemes may be skipped while valid supported content remains`() =
        fixture("# provider comment\nfuture-protocol://opaque\n$fresh") { repo, _, id ->
            assertEquals(1, repo.updateSubscription(id).getOrThrow())
            assertEquals("Fresh", repo.profiles.value.single().name)
            assertEquals(id, repo.profiles.value.single().subscriptionId)
        }

    @Test fun `mixed SSH and VLESS refresh owns both and does not accumulate`() = fixture("$ssh\n$fresh") { repo, store, id ->
        repeat(2) {
            assertEquals(2, repo.updateSubscription(id).getOrThrow())
            assertEquals(2, repo.profiles.value.size)
            assertTrue(repo.profiles.value.all { it.subscriptionId == id })
            assertEquals(repo.state.value, ConfigRepository(store).state.value)
        }
    }

    @Test fun `IKEv2 zedsecure refresh preserves exact URI and subscription ownership`() {
        val uri = ZedLink.build("IKEv2", ProfileSource.Ikev2(Ikev2Profile(server = "ike.example", username = "u")))!!
        fixture(uri) { repo, _, id ->
            repeat(2) {
                assertEquals(1, repo.updateSubscription(id).getOrThrow())
                assertEquals(id, repo.profiles.value.single().subscriptionId)
                assertEquals(uri, repo.profiles.value.single().storedOriginalUri())
            }
        }
    }

    @Test fun `zedsecure managed subscription remains owned after repeated refresh`() {
        val uri = ZedLink.build("Managed SSH", ProfileSource.Ssh(SshProfile(host = "ssh.example", port = 22, username = "alice", password = "password")))!!
        fixture(uri) { repo, _, id ->
            repeat(2) {
                assertEquals(1, repo.updateSubscription(id).getOrThrow())
                assertEquals(id, repo.profiles.value.single().subscriptionId)
                assertEquals(uri, repo.profiles.value.single().storedOriginalUri())
            }
        }
    }

    @Test fun `zedsecure composite members retain ownership and remapped identities`() {
        val uri = ZedLink.build("Chain", ProfileSource.ProxyChain(emptyList()), listOf(working, fresh))!!
        fixture(uri) { repo, _, id ->
            repeat(2) {
                assertEquals(3, repo.updateSubscription(id).getOrThrow())
                val profiles = repo.profiles.value
                assertEquals(3, profiles.size)
                assertTrue(profiles.all { it.subscriptionId == id })
                val chain = profiles.single { it.source is ProfileSource.ProxyChain }.source as ProfileSource.ProxyChain
                assertTrue(chain.memberIds.all { member -> profiles.any { it.id == member } })
                assertEquals(3, profiles.map { it.id }.distinct().size)
            }
        }
    }

    @Test fun `direct subscription import special formats keep ownership`() {
        val repo = ConfigRepository(InMemoryKeyValueStore())
        val zed = ZedLink.build("IKEv2", ProfileSource.Ikev2(Ikev2Profile(server = "ike.example")))!!
        val dns = ZedLink.build(
            "DNSTT",
            ProfileSource.DnsTunnel(DnsTunnelProfile(engine = DnsTunnelProfile.ENGINE_DNSTT, domain = "t.example", publicKey = "abc")),
        )!!
        for (uri in listOf(ssh, zed, dns)) repo.importText(uri, "subscription").getOrThrow()
        assertEquals(3, repo.profiles.value.size)
        assertTrue(repo.profiles.value.all { it.subscriptionId == "subscription" })
    }
}