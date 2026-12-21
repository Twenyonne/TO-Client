package dev.cluvex.zedsecure.core

/** Only the synchronous StopLoop callback for a controlled reload is expected. */
internal class XrayReloadBoundary {
    @Volatile private var stoppingForReload = false

    fun stopForReload(stop: () -> Unit) {
        stoppingForReload = true
        try {
            stop()
        } finally {
            stoppingForReload = false
        }
    }

    fun onShutdown(unexpectedShutdown: () -> Unit) {
        if (!stoppingForReload) unexpectedShutdown()
    }
}
