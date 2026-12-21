package dev.cluvex.zedsecure.core

internal data class NotificationTrafficValues(
    val downBps: Long = 0,
    val upBps: Long = 0,
    val totalDown: Long = 0,
    val totalUp: Long = 0,
)

/** Last authoritative session values used when a notification is rebuilt. */
internal class NotificationTrafficState {
    @Volatile
    private var current = NotificationTrafficValues()

    fun update(downBps: Long, upBps: Long, totalDown: Long, totalUp: Long) {
        current = NotificationTrafficValues(downBps, upBps, totalDown, totalUp)
    }

    fun snapshot(): NotificationTrafficValues = current

    fun reset() {
        current = NotificationTrafficValues()
    }
}