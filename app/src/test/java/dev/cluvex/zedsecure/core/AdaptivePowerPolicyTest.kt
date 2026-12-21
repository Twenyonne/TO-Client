package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.model.NotifChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePowerPolicyTest {

    @Test
    fun `screen on active traffic stays responsive and throttles widget updates`() {
        val cadence = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = true,
                powerSaveMode = false,
                deviceIdleMode = false,
                isGamingDirect = false,
                hasActiveTraffic = true,
                consecutiveIdleTicks = 0,
            ),
        )
        assertEquals(1_000L, cadence.tickMs)
        assertEquals(1, cadence.notifySeconds)
        assertEquals(15, cadence.widgetSeconds)
    }

    @Test
    fun `idle traffic backs off more deeply for direct gaming mode`() {
        val bypassIdle = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = true,
                isGamingDirect = false,
                hasActiveTraffic = false,
                consecutiveIdleTicks = 8,
            ),
        )
        val gamingIdle = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = true,
                isGamingDirect = true,
                hasActiveTraffic = false,
                consecutiveIdleTicks = 8,
            ),
        )

        assertEquals(4_000L, bypassIdle.tickMs)
        assertEquals(5_000L, gamingIdle.tickMs)
        assertEquals(12, gamingIdle.notifySeconds)
        assertEquals(30, gamingIdle.widgetSeconds)
    }

    @Test
    fun `doze and power save scale intervals aggressively`() {
        val doze = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = false,
                deviceIdleMode = true,
                hasActiveTraffic = true,
            ),
        )
        val screenOffPowerSave = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = false,
                powerSaveMode = true,
                hasActiveTraffic = false,
            ),
        )

        assertEquals(15_000L, doze.tickMs)
        assertEquals(45, doze.notifySeconds)
        assertEquals(15_000L, screenOffPowerSave.tickMs)
        assertEquals(60, screenOffPowerSave.widgetSeconds)
    }

    @Test
    fun `redundant zero traffic notifications are skipped until heartbeat`() {
        val cadence = AdaptivePowerPolicy.cadence(
            AdaptivePowerPolicy.SampleContext(
                screenOn = true,
                hasActiveTraffic = false,
                consecutiveIdleTicks = 6,
            ),
        )
        assertFalse(
            AdaptivePowerPolicy.shouldRepaintNotification(
                elapsedSec = 15,
                lastNotifySec = 2,
                cadence = cadence,
                showSpeed = true,
                trafficVisibilityChanged = false,
                notifChip = NotifChip.Speed,
                downBps = 0L,
                upBps = 0L,
                lastNotifiedIdle = true,
            ),
        )
        assertTrue(
            AdaptivePowerPolicy.shouldRepaintNotification(
                elapsedSec = 35,
                lastNotifySec = 2,
                cadence = cadence,
                showSpeed = true,
                trafficVisibilityChanged = false,
                notifChip = NotifChip.Speed,
                downBps = 0L,
                upBps = 0L,
                lastNotifiedIdle = true,
            ),
        )
    }

    @Test
    fun `power save extends default wireguard keepalive safely`() {
        assertEquals(25, AdaptivePowerPolicy.defaultKeepaliveSeconds(powerSaveMode = false))
        assertEquals(30, AdaptivePowerPolicy.defaultKeepaliveSeconds(powerSaveMode = true))
    }
}
