package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.model.NotifChip

/**
 * Adaptive polling, notification, widget, and keepalive cadence policy that
 * lowers CPU wakeups, IPC overhead, and battery drain across engines.
 *
 * Gaming direct sessions (AmneziaWG / WireGuard) avoid SOCKS/TUN userspace
 * bridging and scale polling back aggressively when idle or screen-off.
 */
internal object AdaptivePowerPolicy {
    data class SampleContext(
        val screenOn: Boolean,
        val powerSaveMode: Boolean = false,
        val deviceIdleMode: Boolean = false,
        val isGamingDirect: Boolean = false,
        val hasActiveTraffic: Boolean = true,
        val consecutiveIdleTicks: Int = 0,
    )

    data class Cadence(
        val tickMs: Long,
        val notifySeconds: Int,
        val autoPollSeconds: Int,
        val widgetSeconds: Int,
        val skipRedundantIdleNotify: Boolean,
    )

    fun cadence(context: SampleContext): Cadence {
        if (context.deviceIdleMode) {
            return Cadence(
                tickMs = 15_000L,
                notifySeconds = 45,
                autoPollSeconds = 60,
                widgetSeconds = 60,
                skipRedundantIdleNotify = true,
            )
        }

        if (!context.screenOn) {
            if (context.powerSaveMode) {
                return Cadence(
                    tickMs = 15_000L,
                    notifySeconds = 45,
                    autoPollSeconds = 60,
                    widgetSeconds = 60,
                    skipRedundantIdleNotify = true,
                )
            }
            val gamingIdleTick = if (context.isGamingDirect && !context.hasActiveTraffic && context.consecutiveIdleTicks >= 1) {
                12_000L
            } else {
                10_000L
            }
            return Cadence(
                tickMs = gamingIdleTick,
                notifySeconds = 30,
                autoPollSeconds = 45,
                widgetSeconds = 45,
                skipRedundantIdleNotify = true,
            )
        }

        if (context.powerSaveMode) {
            return if (context.hasActiveTraffic || context.consecutiveIdleTicks < 2) {
                Cadence(
                    tickMs = 2_000L,
                    notifySeconds = 3,
                    autoPollSeconds = 10,
                    widgetSeconds = 20,
                    skipRedundantIdleNotify = true,
                )
            } else {
                Cadence(
                    tickMs = 5_000L,
                    notifySeconds = 10,
                    autoPollSeconds = 20,
                    widgetSeconds = 30,
                    skipRedundantIdleNotify = true,
                )
            }
        }

        if (context.hasActiveTraffic) {
            return Cadence(
                tickMs = 1_000L,
                notifySeconds = 1,
                autoPollSeconds = 3,
                widgetSeconds = 15,
                skipRedundantIdleNotify = true,
            )
        }

        return when {
            context.consecutiveIdleTicks < 2 -> Cadence(
                tickMs = 1_000L,
                notifySeconds = 2,
                autoPollSeconds = 4,
                widgetSeconds = 15,
                skipRedundantIdleNotify = true,
            )
            context.consecutiveIdleTicks < 6 -> Cadence(
                tickMs = 2_500L,
                notifySeconds = 5,
                autoPollSeconds = 8,
                widgetSeconds = 25,
                skipRedundantIdleNotify = true,
            )
            else -> Cadence(
                tickMs = if (context.isGamingDirect) 5_000L else 4_000L,
                notifySeconds = 12,
                autoPollSeconds = 15,
                widgetSeconds = 30,
                skipRedundantIdleNotify = true,
            )
        }
    }

    fun shouldRepaintNotification(
        elapsedSec: Int,
        lastNotifySec: Int,
        cadence: Cadence,
        showSpeed: Boolean,
        trafficVisibilityChanged: Boolean,
        notifChip: NotifChip,
        downBps: Long,
        upBps: Long,
        lastNotifiedIdle: Boolean,
    ): Boolean {
        if (trafficVisibilityChanged) return true
        if (!showSpeed && notifChip != NotifChip.Duration) return false
        if (elapsedSec - lastNotifySec < cadence.notifySeconds) return false

        val isIdle = downBps <= 0L && upBps <= 0L
        if (cadence.skipRedundantIdleNotify && isIdle && lastNotifiedIdle && notifChip != NotifChip.Duration) {
            // Only heartbeat every 30s once an idle notification has already been posted.
            return elapsedSec - lastNotifySec >= IDLE_NOTIFY_HEARTBEAT_SEC
        }
        return true
    }

    fun shouldRefreshWidget(
        elapsedSec: Int,
        lastWidgetSec: Int,
        cadence: Cadence,
        hadTrafficDelta: Boolean,
        lastWidgetIdle: Boolean,
    ): Boolean {
        if (elapsedSec - lastWidgetSec < cadence.widgetSeconds) return false
        if (!hadTrafficDelta && lastWidgetIdle) {
            return elapsedSec - lastWidgetSec >= IDLE_WIDGET_HEARTBEAT_SEC
        }
        return true
    }

    fun defaultKeepaliveSeconds(powerSaveMode: Boolean): Int =
        if (powerSaveMode) 30 else 25

    private const val IDLE_NOTIFY_HEARTBEAT_SEC = 30
    private const val IDLE_WIDGET_HEARTBEAT_SEC = 60
}
