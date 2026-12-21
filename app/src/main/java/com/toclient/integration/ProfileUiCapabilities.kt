package com.toclient.integration

import dev.cluvex.zedsecure.domain.config.ProfileSource

internal object ProfileUiCapabilities {
    fun canEditJson(source: ProfileSource): Boolean =
        source is ProfileSource.RawJson ||
            source is ProfileSource.SingBox ||
            source is ProfileSource.SingBoxConfig

    fun canEditTyped(source: ProfileSource): Boolean = when (source) {
        is ProfileSource.Link,
        is ProfileSource.DnsTunnel,
        is ProfileSource.MasterDns,
        is ProfileSource.Ikev2,
        is ProfileSource.Ssh,
        is ProfileSource.ProxyChain,
        is ProfileSource.CrossChain,
        -> true
        else -> false
    }

    fun supportsGenericDnsPolicy(source: ProfileSource): Boolean = when (source) {
        is ProfileSource.Link,
        is ProfileSource.RawJson,
        is ProfileSource.Sealed,
        is ProfileSource.ProxyChain,
        is ProfileSource.CrossChain,
        is ProfileSource.AutoSelect,
        -> true
        else -> false
    }
}