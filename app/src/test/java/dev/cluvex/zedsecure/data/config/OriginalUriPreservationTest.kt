package dev.cluvex.zedsecure.data.config

import dev.cluvex.zedsecure.domain.config.Ikev2Profile
import dev.cluvex.zedsecure.domain.config.ProfileSource
import dev.cluvex.zedsecure.domain.config.ZedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OriginalUriPreservationTest {
    @Test
    fun `direct and subscription links keep their own exact URI through persistence`() {
        val store = InMemoryKeyValueStore()
        val repo = ConfigRepository(store)
        val first = "vless://id-1@one.example:443?security=tls&type=tcp#One"
        val second = "trojan://secret@two.example:443?security=tls#Two"

        assertEquals(2, repo.importText("$first\n$second", subscriptionId = "sub").getOrThrow())
        assertEquals(listOf(first, second), repo.profiles.value.map { it.storedOriginalUri() })
        assertEquals(listOf(first, second), ConfigRepository(store).profiles.value.map { it.storedOriginalUri() })
    }

    @Test
    fun `an http proxy URI is exact only after the profile parser accepts it`() {
        val uri = "http://user:pass@proxy.example:8080#Office"
        val repo = ConfigRepository(InMemoryKeyValueStore())

        assertEquals(1, repo.importText(uri).getOrThrow())
        assertEquals(uri, repo.profiles.value.single().storedOriginalUri())
    }

    @Test
    fun `JSON and generated WireGuard links are never exposed as original URI`() {
        val repo = ConfigRepository(InMemoryKeyValueStore())
        val json = """{"outbounds":[{"type":"tuic","tag":"JSON","server":"json.example","server_port":443,"uuid":"u","password":"p"}]}"""
        assertEquals(1, repo.importText(json).getOrThrow())
        assertNull(repo.profiles.value.single().storedOriginalUri())

        val wireGuard = """
            [Interface]
            PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            Address = 10.0.0.2/32
            [Peer]
            PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
            Endpoint = wg.example:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        assertEquals(1, repo.importText(wireGuard).getOrThrow())
        assertNull(repo.profiles.value.first().storedOriginalUri())
    }

    @Test
    fun `a single zedsecure container stays attached to its resulting profile`() {
        val uri = ZedLink.build("IKEv2", ProfileSource.Ikev2(Ikev2Profile(server = "vpn.example")))!!
        val repo = ConfigRepository(InMemoryKeyValueStore())

        assertEquals(1, repo.importText(uri).getOrThrow())
        assertEquals(uri, repo.profiles.value.single().storedOriginalUri())
    }
}