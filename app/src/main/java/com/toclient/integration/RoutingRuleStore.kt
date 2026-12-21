package com.toclient.integration

import com.toclient.ui.state.RoutingAction
import com.toclient.ui.state.RoutingRule
import dev.cluvex.zedsecure.domain.model.RulesetItem

internal object RoutingRuleStore {
    fun toUi(items: List<RulesetItem>): List<RoutingRule> =
        items.filter(::isVisible).map { item ->
            val domains = item.domain.map(::canonicalGeoMatcher)
            val ips = item.ip.map(::canonicalGeoMatcher)
            val geo = (domains + ips).filter(::isGeoMatcher)
            RoutingRule(
                action = when (item.outboundTag) {
                    RulesetItem.OUTBOUND_DIRECT -> RoutingAction.DIRECT
                    RulesetItem.OUTBOUND_BLOCK -> RoutingAction.BLOCK
                    else -> RoutingAction.PROXY
                },
                domains = domains.filterNot(::isGeoMatcher),
                cidrs = ips.filterNot(::isGeoMatcher),
                geoMatchers = geo,
                remarks = item.remarks,
                port = item.port,
                network = item.network,
                protocols = item.protocol,
                networkTypes = item.networkType,
                enabled = item.enabled,
                locked = item.locked,
                id = item.id,
            )
        }

    fun merge(current: List<RulesetItem>, incoming: List<RoutingRule>): List<RulesetItem> {
        val incomingById = incoming.mapNotNull { rule -> rule.id?.let { it to rule } }.toMap()
        val visibleIds = current.filter(::isVisible).mapTo(mutableSetOf(), RulesetItem::id)
        val keptOrUpdated = current.mapNotNull { item ->
            val rule = incomingById[item.id]
            when {
                rule != null -> item.copy(
                    outboundTag = rule.action.toOutboundTag(),
                    domain = rule.domains + rule.geoMatchers.filter { it.startsWith("geosite:", true) },
                    ip = rule.cidrs + rule.geoMatchers.filter { it.startsWith("geoip:", true) },
                    remarks = rule.remarks,
                    port = rule.port,
                    network = rule.network,
                    protocol = rule.protocols,
                    networkType = rule.networkTypes.filter { it in RulesetItem.NETWORK_TYPES },
                    enabled = rule.enabled,
                )
                item.id in visibleIds && !item.locked -> null
                else -> item
            }
        }
        val fresh = incoming.filter { it.id == null }.map { rule ->
            RulesetItem(
                id = RulesetItem.newId(),
                outboundTag = rule.action.toOutboundTag(),
                domain = rule.domains + rule.geoMatchers.filter { it.startsWith("geosite:", true) },
                ip = rule.cidrs + rule.geoMatchers.filter { it.startsWith("geoip:", true) },
                remarks = rule.remarks.ifBlank { "to-ui" },
                port = rule.port,
                network = rule.network,
                protocol = rule.protocols,
                networkType = rule.networkTypes.filter { it in RulesetItem.NETWORK_TYPES },
                enabled = rule.enabled,
            )
        }
        return keptOrUpdated + fresh
    }

    private fun RoutingAction.toOutboundTag(): String = when (this) {
        RoutingAction.PROXY -> RulesetItem.OUTBOUND_PROXY
        RoutingAction.DIRECT -> RulesetItem.OUTBOUND_DIRECT
        RoutingAction.BLOCK -> RulesetItem.OUTBOUND_BLOCK
    }

    private fun isVisible(item: RulesetItem): Boolean =
        item.domain.isNotEmpty() || item.ip.isNotEmpty() || item.port.isNotBlank() ||
            item.network.isNotBlank() || item.protocol.isNotEmpty() || item.networkType.isNotEmpty()

    private fun isGeoMatcher(value: String): Boolean =
        value.startsWith("geoip:", true) || value.startsWith("geosite:", true)

    private fun canonicalGeoMatcher(value: String): String =
        if (value.equals("geoprivate", true)) "geoip:private" else value
}