package com.toclient.integration

/** One process-wide policy gate. The existing UI bridge remains the sole retry executor. */
internal class ReconnectOwnership {
    data class Ticket internal constructor(
        val profileId: String, val failedSession: Int, val selectionVersion: Long,
        val attempt: Int, val delayMillis: Long,
    )
    private var pending: Ticket? = null
    private var profile: String? = null
    private var attempts = 0
    private var handledSession: Int? = null
    private var suppressedSession: Int? = null

    @Synchronized fun reserve(
        profileId: String, failedSession: Int, selectionVersion: Long,
        maximum: Int, initialDelay: Long, maximumDelay: Long,
    ): Ticket? {
        if (pending != null || failedSession == handledSession || failedSession == suppressedSession) return null
        if (profile != profileId) { profile = profileId; attempts = 0 }
        if (attempts >= maximum) return null
        val attempt = attempts + 1
        val multiplier = 1L shl (attempt - 1).coerceAtMost(6)
        val delay = if (initialDelay > Long.MAX_VALUE / multiplier) maximumDelay
            else (initialDelay * multiplier).coerceAtMost(maximumDelay)
        return Ticket(profileId, failedSession, selectionVersion, attempt, delay.coerceAtLeast(0))
            .also { pending = it }
    }

    @Synchronized fun claim(ticket: Ticket, failedSession: Int, selectionVersion: Long): Boolean {
        if (pending !== ticket || ticket.failedSession != failedSession ||
            ticket.selectionVersion != selectionVersion || suppressedSession == failedSession) return false
        pending = null
        attempts = ticket.attempt
        handledSession = failedSession
        return true
    }

    @Synchronized fun release(ticket: Ticket?) {
        if (pending === ticket) pending = null
    }

    @Synchronized fun cancelForUser(session: Int) {
        pending = null
        suppressedSession = session
    }

    @Synchronized fun reset() {
        pending = null; profile = null; attempts = 0; handledSession = null; suppressedSession = null
    }

    @Synchronized fun attemptNumber(): Int = pending?.attempt ?: attempts
}