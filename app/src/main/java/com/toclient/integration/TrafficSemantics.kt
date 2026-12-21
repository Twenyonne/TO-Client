package com.toclient.integration

import com.toclient.ui.state.TrafficCounterSource
import dev.cluvex.zedsecure.core.VpnManager

internal object TrafficSemantics {
    fun sourceFor(kind: String?): TrafficCounterSource = when (kind) {
        VpnManager.KIND_XRAY,
        VpnManager.KIND_AMNEZIAWG,
        VpnManager.KIND_SINGBOX,
        -> TrafficCounterSource.DEDICATED_ENGINE

        VpnManager.KIND_IKEV2 -> TrafficCounterSource.DEVICE_TOTAL_APPROXIMATION
        VpnManager.KIND_DNS_TUNNEL,
        VpnManager.KIND_MASTERDNS,
        VpnManager.KIND_SSH,
        VpnManager.KIND_CROSS_CHAIN,
        -> TrafficCounterSource.BRIDGE_OR_MIXED_AGGREGATE

        else -> TrafficCounterSource.SHARED_SESSION_AGGREGATE
    }
}