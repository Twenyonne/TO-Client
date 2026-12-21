package com.toclient.integration

import dev.cluvex.zedsecure.domain.config.Ikev2Profile
import dev.cluvex.zedsecure.domain.config.ProfileSource
import dev.cluvex.zedsecure.domain.config.DnsTunnelProfile
import dev.cluvex.zedsecure.domain.config.MasterDnsProfile
import dev.cluvex.zedsecure.domain.config.SshProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileUiCapabilitiesTest {
    @Test
    fun `only round-trippable JSON sources expose the JSON editor`() {
        assertTrue(ProfileUiCapabilities.canEditJson(ProfileSource.RawJson("{}")))
        assertTrue(ProfileUiCapabilities.canEditJson(ProfileSource.SingBox("{}")))
        assertTrue(ProfileUiCapabilities.canEditJson(ProfileSource.SingBoxConfig("{}")))

        assertFalse(ProfileUiCapabilities.canEditJson(ProfileSource.Link("vless://example")))
        assertFalse(ProfileUiCapabilities.canEditJson(ProfileSource.Ikev2(Ikev2Profile())))
        assertFalse(ProfileUiCapabilities.canEditJson(ProfileSource.Ssh(SshProfile("host.example"))))
    }

    @Test
    fun `engine-owned DNS sources do not expose the generic DNS editor`() {
        assertTrue(ProfileUiCapabilities.supportsGenericDnsPolicy(ProfileSource.Link("vless://example")))
        assertTrue(ProfileUiCapabilities.supportsGenericDnsPolicy(ProfileSource.RawJson("{}")))
        assertFalse(ProfileUiCapabilities.supportsGenericDnsPolicy(ProfileSource.SingBoxConfig("{}")))
        assertFalse(ProfileUiCapabilities.supportsGenericDnsPolicy(ProfileSource.Ssh(SshProfile("host.example"))))
        assertFalse(ProfileUiCapabilities.supportsGenericDnsPolicy(ProfileSource.Ikev2(Ikev2Profile())))
    }

    @Test
    fun `typed editor is offered only for sources with a safe typed dispatch`() {
        assertTrue(ProfileUiCapabilities.canEditTyped(ProfileSource.Link("vless://example")))
        assertTrue(ProfileUiCapabilities.canEditTyped(ProfileSource.DnsTunnel(
            DnsTunnelProfile(DnsTunnelProfile.ENGINE_DNSTT, "d.example", "key"),
        )))
        assertTrue(ProfileUiCapabilities.canEditTyped(ProfileSource.MasterDns(MasterDnsProfile())))
        assertTrue(ProfileUiCapabilities.canEditTyped(ProfileSource.Ikev2(Ikev2Profile())))
        assertTrue(ProfileUiCapabilities.canEditTyped(ProfileSource.Ssh(SshProfile("host.example"))))
        assertFalse(ProfileUiCapabilities.canEditTyped(ProfileSource.RawJson("{}")))
        assertFalse(ProfileUiCapabilities.canEditTyped(ProfileSource.SingBoxConfig("{}")))
    }
}