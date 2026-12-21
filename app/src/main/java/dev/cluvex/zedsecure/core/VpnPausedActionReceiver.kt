package dev.cluvex.zedsecure.core

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Dismisses a paused Gaming VPN notification cleanly without starting a background service. */
class VpnPausedActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != VpnNotifications.ACTION_DISCONNECT_PAUSED) return
        VpnNotifications.clearPausedState(context)
        context.getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID)
        val state = VpnManager.status.value.state
        if (state.isActive || state.isTransitioning) {
            runCatching { AndroidVpn.stop(context) }
        }
    }
}
