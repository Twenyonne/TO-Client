package dev.cluvex.zedsecure.core

/** Native carrier lifecycle only; does not own recovery or schedule polling. */
internal class CarrierStartGate {
    private var started = false
    private var stopping = false

    @Synchronized fun start(nativeStart: () -> Boolean, releaseFailed: () -> Unit): Boolean {
        if (started || stopping) return false
        return try {
            val success = nativeStart()
            if (success) started = true else runCatching(releaseFailed)
            success
        } catch (error: Throwable) {
            runCatching(releaseFailed)
            throw error
        }
    }

    @Synchronized fun isAlive(nativeAlive: () -> Boolean): Boolean =
        started && !stopping && runCatching(nativeAlive).getOrDefault(false)

    @Synchronized fun beginStop(): Boolean {
        if (!started || stopping) return false
        started = false
        stopping = true
        return true
    }

    @Synchronized fun stopped() { stopping = false }
}