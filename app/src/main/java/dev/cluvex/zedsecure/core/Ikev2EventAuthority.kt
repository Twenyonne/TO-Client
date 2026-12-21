package dev.cluvex.zedsecure.core

import java.security.MessageDigest

/** Capability returned by Android's startProvisionedVpnProfileSession(), not a profile ID. */
internal class Ikev2EventAuthority {
    private var key: ByteArray? = null

    @Synchronized fun rotate(platformSessionKey: String?) {
        key?.fill(0)
        key = platformSessionKey?.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8)
    }

    @Synchronized fun accepts(candidate: String?): Boolean {
        val expected = key ?: return false
        if (candidate.isNullOrBlank()) return false
        return MessageDigest.isEqual(expected, candidate.toByteArray(Charsets.UTF_8))
    }

    @Synchronized fun invalidate() {
        key?.fill(0)
        key = null
    }
}