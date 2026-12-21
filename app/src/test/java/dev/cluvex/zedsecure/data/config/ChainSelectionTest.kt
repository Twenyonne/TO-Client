package dev.cluvex.zedsecure.data.config

import dev.cluvex.zedsecure.domain.config.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChainSelectionTest {
    private fun fixture(): Pair<ConfigRepository, List<VpnProfile>> {
        val repo = ConfigRepository(InMemoryKeyValueStore())
        repo.importText((1..3).joinToString("\n") { "vless://11111111-1111-4111-8111-111111111111@192.0.2.$it:443#Hop$it" }).getOrThrow()
        return repo to repo.profiles.value.toList()
    }
    private fun rejected(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }
    @Test fun `duplicate missing and singleton selection rejected without mutation`() {
        val (repo, p) = fixture();val before = repo.state.value
        rejected { repo.validateProxyChain(listOf(p[0].id, p[0].id)) }
        rejected { repo.validateProxyChain(listOf(p[0].id)) }
        rejected { repo.validateProxyChain(listOf(p[0].id, "missing")) }
        rejected { repo.saveProxyChain(listOf(p[0].id, p[0].id), "Invalid") }
        rejected { repo.saveCrossChain(p[0].id, p[1].id, "Invalid") }
        assertEquals(before, repo.state.value)
    }
    @Test fun `nested and managed profiles excluded from proxy choices`() {
        val (repo, p) = fixture()
        val chain = repo.addProxyChain(p.take(2).map { it.id }, "Nested")
        repo.addIkev2(Ikev2Profile(server = "vpn.example"), "IKEv2")
        assertEquals(p.map { it.id }.toSet(), repo.proxyChainCandidates().map { it.id }.toSet())
        rejected { repo.validateProxyChain(listOf(p[0].id, chain.id)) }
    }
    @Test fun `three members survive editing and config dials entry before exit`() {
        val (repo, p) = fixture();val ids = p.map { it.id }
        repo.validateProxyChain(ids)
        val chain = repo.addProxyChain(ids, "Original")
        val edited = repo.saveProxyChain(chain.proxyChainSettings()!!, "Edited", chain.id)
        assertEquals(ids, edited.proxyChainSettings());assertEquals(chain.id, edited.id)
        val out = Json.parseToJsonElement(repo.buildChainConfig(edited, XrayJsonBuilder.BuildOptions())).jsonObject["outbounds"]!!.jsonArray.map { it.jsonObject }.associateBy { it["tag"]!!.jsonPrimitive.content }
        fun dial(tag: String) = out.getValue(tag)["streamSettings"]?.jsonObject?.get("sockopt")?.jsonObject?.get("dialerProxy")?.jsonPrimitive?.content
        assertNull(dial("proxy-h0"));assertEquals("proxy-h0", dial("proxy-h1"));assertEquals("proxy-h1", dial("proxy"))
    }
    @Test fun `cross chain preserves entry and exit ids through edit`() {
        val (repo, p) = fixture()
        val chain = repo.addCrossChain(p[0].id, p[1].id, "Entry to Exit")
        assertEquals(p[0].id to p[1].id, chain.crossChainSettings())
        val edited = repo.addCrossChain(chain.crossChainSettings()!!.first, chain.crossChainSettings()!!.second, "Edited", chain.id)
        assertEquals(p[0].id to p[1].id, edited.crossChainSettings())
    }
    @Test fun `same engine cross chain rejected instead of replacing carrier runtime`() {
        val (repo, p) = fixture()
        rejected { repo.crossChainMembers(VpnProfile.fromCrossChain(p[1].id, p[0].id, "test", 0, "Bad")) }
        val ike1 = repo.addIkev2(Ikev2Profile(server = "a.example"), "IKEv2 1")
        val ike2 = repo.addIkev2(Ikev2Profile(server = "b.example"), "IKEv2 2")
        rejected { repo.crossChainMembers(VpnProfile.fromCrossChain(ike1.id, ike2.id, "test", 0, "Bad")) }
    }
    @Test fun `cross chain refuses duplicate members before execution`() {
        val (repo, p) = fixture()
        rejected { repo.crossChainMembers(VpnProfile.fromCrossChain(p[0].id, p[0].id, "test", 0, "Bad")) }
    }
    @Test fun `local SOCKS fixtures use the real repository builder for native smoke testing`() {
        for (ports in listOf(listOf(19081, 19083), listOf(19081, 19082, 19083))) {
            val repo = ConfigRepository(InMemoryKeyValueStore())
            repo.importText(ports.joinToString("\n") { "socks://127.0.0.1:$it#Hop$it" }).getOrThrow()
            val ids = ports.map { port -> repo.profiles.value.single { it.port == port }.id }
            repo.validateProxyChain(ids)
            val chain = repo.saveProxyChain(ids, "Local smoke")
            val json = repo.buildChainConfig(chain, XrayJsonBuilder.BuildOptions(
                bypassLan = false, sniffing = false, domainStrategy = "AsIs", logLevel = "info", remoteDns = "1.1.1.1",
            ))
            assertTrue(json.contains("proxy-h0"))
            System.getenv("TO_NEXT_QA_DIR")?.let { dir ->
                java.io.File(dir).mkdirs()
                java.io.File(dir, "proxy-chain-${ports.size}-hop.json").writeText(json)
            }
        }
    }

}
