package dev.cluvex.zedsecure.core

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

object AndroidVpn {
    fun start(
        context: Context,
        configJson: String,
        remark: String,
        socksPort: Int,
        kind: String = VpnManager.KIND_XRAY,

        proxyOnly: Boolean = false,
        profileSnapshot: dev.cluvex.zedsecure.domain.config.VpnProfile? = null,
        memberSnapshots: List<dev.cluvex.zedsecure.domain.config.VpnProfile> = emptyList(),
    ) {
        val sessionId = VpnManager.withSessionOwnership {
            if (VpnManager.status.value.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting) null
            else VpnManager.beginStartingSession(remark, profileSnapshot, memberSnapshots)
        } ?: return

        val viaFile = configJson.length > INLINE_CONFIG_LIMIT
        val handoff = if (viaFile) {
            runCatching {
                java.io.File.createTempFile("pending-config-$sessionId-", ".json", context.filesDir)
                    .apply { writeText(configJson) }
            }.getOrNull()
        } else {
            null
        }
        val intent = Intent(context, ZedVpnService::class.java).apply {
            putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_START)
            putExtra(VpnManager.EXTRA_SESSION_ID, sessionId)
            if (handoff != null) putExtra(VpnManager.EXTRA_CONFIG_PATH, handoff.absolutePath)
            else putExtra(VpnManager.EXTRA_CONFIG, configJson)
            putExtra(VpnManager.EXTRA_REMARK, remark)
            putExtra(VpnManager.EXTRA_SOCKS_PORT, socksPort)
            putExtra(VpnManager.EXTRA_KIND, kind)
            putExtra(VpnManager.EXTRA_PROXY_ONLY, proxyOnly)
        }
        try {
            check(ContextCompat.startForegroundService(context, intent) != null)
        } catch (_: Exception) {
            runCatching { handoff?.delete() }
            val error = context.getString(dev.cluvex.zedsecure.R.string.engine_failed_tunnel)
            VpnManager.withSessionOwnership {
                val status = VpnManager.status.value
                if (status.sessionId == sessionId && status.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Connecting)
                    VpnManager.onError(error)
            }
        }
    }

    private const val INLINE_CONFIG_LIMIT = 48 * 1024

    fun stop(context: Context) {
        val previous = VpnManager.withSessionOwnership {
            val old = VpnManager.status.value
            if (old.state == dev.cluvex.zedsecure.domain.model.ConnectionState.Disconnecting || !VpnManager.onStopping()) null
            else old
        } ?: return
        val sessionId = previous.sessionId
        val intent = Intent(context, ZedVpnService::class.java).apply {
            putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_STOP)
            putExtra(VpnManager.EXTRA_SESSION_ID, sessionId)
        }
        try {
            check(context.startService(intent) != null)
        } catch (_: Exception) {
            // Rejected delivery is not proof of disconnection. Allow an explicit retry.
            VpnManager.restoreRejectedStop(previous)
        }
    }
}
