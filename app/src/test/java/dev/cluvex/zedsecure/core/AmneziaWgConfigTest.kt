package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.config.AwgConfig
import dev.cluvex.zedsecure.domain.config.Protocol
import dev.cluvex.zedsecure.domain.config.ServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmneziaWgConfigTest {
    private val samplePrivateKeyB64 = "cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MDA="
    private val samplePrivateKeyUrlSafe = "cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MDA"
    private val samplePublicKeyB64 = "cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5MDAwMDA="
    private val samplePskB64 = "cHJlc2hhcmVka2V5cHJlc2hhcmVka2V5cHJlc2hhcmU="

    @Test
    fun `base64 and url-safe base64 keys convert to 64-char lowercase hex`() {
        val hexStd = AmneziaWgConfig.base64ToHex(samplePrivateKeyB64)
        val hexUrl = AmneziaWgConfig.base64ToHex(samplePrivateKeyUrlSafe)
        assertEquals(64, hexStd?.length)
        assertEquals(hexStd, hexUrl)
        assertEquals(hexStd, AmneziaWgConfig.base64ToHex(hexStd!!.uppercase()))
        assertNull(AmneziaWgConfig.base64ToHex("not-a-valid-32-byte-key"))
    }

    @Test
    fun `parses wg uri and awg conf payloads`() {
        val uriServer = AmneziaWgConfig.parseServer(
            "wireguard://cHJpdmF0ZWtleXByaXZhdGVrZXlwcml2YXRla2V5MDA%3D@wg.example:51820" +
                "?publickey=cHVibGlja2V5cHVibGlja2V5cHVibGlja2V5MDAwMDA%3D&address=10.8.0.2/32#GamingWG",
        )
        assertEquals(Protocol.WIREGUARD, uriServer.protocol)
        assertEquals("wg.example", uriServer.address)
        assertEquals(51820, uriServer.port)

        val confServer = AmneziaWgConfig.parseServer(
            """
            [Interface]
            PrivateKey = $samplePrivateKeyB64
            Address = 10.9.0.2/32
            DNS = 1.1.1.1
            MTU = 1380
            Jc = 5
            Jmin = 40
            Jmax = 120
            S1 = 30
            S2 = 40
            H1 = 1001
            H2 = 1002
            H3 = 1003
            H4 = 1004

            [Peer]
            PublicKey = $samplePublicKeyB64
            PresharedKey = $samplePskB64
            Endpoint = [2001:db8::1]:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 15
            """.trimIndent(),
        )
        assertEquals(1380, confServer.wireguardMtu)
        assertEquals(15, confServer.wireguardKeepalive)
        assertTrue(AmneziaWgConfig.isAmneziaObfuscated(confServer))
        assertEquals("5", confServer.awg["jc"])
        assertEquals("1004", confServer.awg["h4"])
    }

    @Test
    fun `uapi places device and amneziawg obfuscation keys before peer and brackets ipv6 endpoints`() {
        val server = ServerConfig(
            protocol = Protocol.AMNEZIAWG,
            remark = "AWG",
            address = "edge.example",
            port = 51820,
            secretKey = samplePrivateKeyB64,
            peerPublicKey = samplePublicKeyB64,
            preSharedKey = samplePskB64,
            wireguardKeepalive = 20,
            allowedIps = listOf("0.0.0.0/0", "::/0"),
            awg = AwgConfig.from(
                mapOf(
                    "jc" to "4",
                    "jmin" to "10",
                    "jmax" to "50",
                    "s1" to "15",
                    "s2" to "25",
                    "s3" to "10",
                    "s4" to "20",
                    "h1" to "11",
                    "h2" to "22",
                    "h3" to "33",
                    "h4" to "44",
                    "i1" to "<b 0xc0a80001>",
                    "header_protection_key" to samplePskB64,
                    "disable_cookies" to "1",
                ),
            ),
        )

        val uapiV4 = AmneziaWgConfig.buildUapiConfig(server, "198.51.100.10", enableIpv6 = false)
        val linesV4 = uapiV4.lines().filter { it.isNotEmpty() }
        val peerIdx = linesV4.indexOf("replace_peers=true")
        assertTrue(peerIdx > 0)
        assertTrue(linesV4.indexOfFirst { it.startsWith("jc=4") } in 1 until peerIdx)
        assertTrue(linesV4.indexOfFirst { it.startsWith("i1=<b 0xc0a80001>") } in 1 until peerIdx)
        assertTrue(linesV4.indexOfFirst { it == "disable_cookies=true" } in 1 until peerIdx)
        val hpkLine = linesV4.first { it.startsWith("header_protection_key=") }
        assertEquals(64, hpkLine.substringAfter('=').length)
        assertTrue("endpoint=198.51.100.10:51820" in linesV4)
        assertTrue("persistent_keepalive_interval=20" in linesV4)
        assertTrue("allowed_ip=0.0.0.0/0" in linesV4)
        assertFalse("allowed_ip=::/0" in linesV4)

        val uapiV6 = AmneziaWgConfig.buildUapiConfig(server, "2001:db8::42", enableIpv6 = true)
        assertTrue("endpoint=[2001:db8::42]:51820" in uapiV6.lines())
        assertTrue("allowed_ip=::/0" in uapiV6.lines())
    }

    @Test
    fun `parses ipc telemetry for rx, tx, handshake timestamp, and endpoint`() {
        val ipc = """
            private_key=0000
            listen_port=12345
            public_key=aaaa
            endpoint=198.51.100.10:51820
            last_handshake_time_sec=1700000000
            last_handshake_time_nsec=500000000
            tx_bytes=12345
            rx_bytes=67890
            errno=0
        """.trimIndent()
        val stats = AmneziaWgConfig.parseIpcStats(ipc)
        assertEquals(67890L, stats.rxBytes)
        assertEquals(12345L, stats.txBytes)
        assertEquals(1700000000500L, stats.lastHandshakeEpochMillis)
        assertEquals("198.51.100.10:51820", stats.endpoint)
    }
}
