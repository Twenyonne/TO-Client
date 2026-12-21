package com.toclient.integration

/** Monotonic ownership token for asynchronous connection planning and consent. */
internal class ConnectionRequestGate {
    private var generation = 0L

    fun begin(): Long = ++generation

    fun cancel() {
        ++generation
    }

    fun cancel(token: Long): Boolean {
        if (!isCurrent(token)) return false
        cancel()
        return true
    }

    fun isCurrent(token: Long): Boolean = token == generation
    fun snapshot(): Long = generation
}

/**
 * One process-wide owner for connection planning, regardless of whether a
 * request came from the activity or the Quick Settings tile.
 */
internal object ConnectionRequestOwnership {
    private val gate = ConnectionRequestGate()

    @Synchronized
    fun begin(): Long = gate.begin()

    @Synchronized
    fun cancel() = gate.cancel()

    @Synchronized
    fun cancel(token: Long): Boolean = gate.cancel(token)

    @Synchronized
    fun isCurrent(token: Long): Boolean = gate.isCurrent(token)

    @Synchronized
    fun snapshot(): Long = gate.snapshot()
}