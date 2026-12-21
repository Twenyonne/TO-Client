package org.amnezia.awg

import dev.cluvex.zedsecure.core.AppLog as Log

object GoBackend {
    private const val TAG = "AmneziaWG/GoBackend"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var libraryReady = false

    fun ensureLoaded(): Boolean {
        if (libraryReady) return true
        if (loadAttempted) return false
        synchronized(this) {
            if (libraryReady) return true
            if (loadAttempted) return false
            loadAttempted = true
            libraryReady = try {
                System.loadLibrary("wg-go")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "libwg-go.so not available: ${t.message}")
                false
            }
            return libraryReady
        }
    }

    @JvmStatic
    external fun awgTurnOn(ifname: String, tunFd: Int, settings: String): Int

    @JvmStatic
    external fun awgTurnOff(handle: Int)

    @JvmStatic
    external fun awgGetSocketV4(handle: Int): Int

    @JvmStatic
    external fun awgGetSocketV6(handle: Int): Int

    @JvmStatic
    external fun awgGetConfig(handle: Int): String?

    @JvmStatic
    external fun awgVersion(): String?
}
