package com.toclient.integration

import com.toclient.ui.state.TrafficCounterSource
import dev.cluvex.zedsecure.core.VpnManager
import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficSemanticsTest {
    @Test
    fun `dedicated engine kinds are labelled as dedicated`() {
        listOf(
            VpnManager.KIND_XRAY,
            VpnManager.KIND_AMNEZIAWG,
            VpnManager.KIND_SINGBOX,
        ).forEach {
            assertEquals(TrafficCounterSource.DEDICATED_ENGINE, TrafficSemantics.sourceFor(it))
        }
    }

    @Test
    fun `device-wide approximations are not labelled as exact engine traffic`() {
        assertEquals(
            TrafficCounterSource.DEVICE_TOTAL_APPROXIMATION,
            TrafficSemantics.sourceFor(VpnManager.KIND_IKEV2),
        )
    }

    @Test
    fun `bridge and mixed engines use an aggregate label`() {
        listOf(
            VpnManager.KIND_DNS_TUNNEL,
            VpnManager.KIND_MASTERDNS,
            VpnManager.KIND_SSH,
            VpnManager.KIND_CROSS_CHAIN,
        ).forEach {
            assertEquals(
                TrafficCounterSource.BRIDGE_OR_MIXED_AGGREGATE,
                TrafficSemantics.sourceFor(it),
            )
        }
    }
}