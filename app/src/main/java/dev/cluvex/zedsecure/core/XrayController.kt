package dev.cluvex.zedsecure.core

import android.content.Context
import dev.cluvex.zedsecure.core.AppLog as Log
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File

object XrayController {
    private const val TAG = "XrayController"

    @Volatile private var controller: CoreController? = null
    private val controllerSequence = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var activeControllerGeneration = 0L

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    private val reloadBoundary = XrayReloadBoundary()

    var onCoreShutdown: (() -> Unit)? = null

    @Volatile
    var lastError: String? = null
        private set

    fun runtimeReport(limit: Int = 12): String =
        runCatching { Libv2ray.runtimeReport(limit.toLong()) }.getOrElse { "unavailable: ${it.message}" }

    fun cryptoAcceleration(): String =
        runCatching { Libv2ray.cryptoAcceleration() }.getOrElse { "" }

    @Synchronized
    fun init(context: Context) {
        if (initialized) return

        CoreCrashLog.install(context)
        val assets = File(context.filesDir, "assets").apply { mkdirs() }.absolutePath
        Libv2ray.initCoreEnv(assets, "")
        controller = newController(null)
        initialized = true
    }

    private fun newController(shutdown: (() -> Unit)?): CoreController {
        val ownGeneration = controllerSequence.incrementAndGet()
        activeControllerGeneration = ownGeneration
        // Do not capture the Java controller itself in its native callback:
        // gomobile's strong callback reference would create a cross-heap cycle.
        return Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun onEmitStatus(status: Long, message: String?): Long = 0
            override fun startup(): Long = 0
            override fun shutdown(): Long {
                if (activeControllerGeneration == ownGeneration) reloadBoundary.onShutdown { shutdown?.invoke() }
                return 0
            }
        })
    }

    fun warmUp(context: Context) {
        appContext = context.applicationContext
        if (initialized) return
        val app = context.applicationContext
        Thread({ runCatching { init(app) } }, "zed-core-init").apply { isDaemon = true }.start()
    }

    private fun ready(): CoreController? {
        if (!initialized) appContext?.let { runCatching { init(it) } }
        return controller
    }

    val isRunning: Boolean
        get() = controller?.isRunning ?: false

    @Synchronized
    fun start(configJson: String, controlledReload: Boolean = false): Boolean {
        ready() ?: return false
        val old = controller ?: return false
        val c = if (controlledReload) old else newController(onCoreShutdown)
        if (!controlledReload) controller = c
        if (!controlledReload && old.isRunning) runCatching { old.stopLoop() }
        if (!controlledReload && old.isRunning) {
            // Preserve the failed-stop handle for cleanup/retry; never start a
            // second controller alongside an old session that is still alive.
            controller = old
            lastError = "Previous Xray session did not stop"
            return false
        }
        if (c.isRunning) {
            if (controlledReload) reloadBoundary.stopForReload { runCatching { c.stopLoop() } }
            else runCatching { c.stopLoop() }
        }
        lastError = null
        return try {
            c.startLoop(configJson, 0)
            c.isRunning
        } catch (e: Exception) {
            Log.e(TAG, "startLoop failed", e)
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.toString()
            false
        }
    }

    @Synchronized
    fun stop() {
        val old = controller
        controller = null
        activeControllerGeneration = controllerSequence.incrementAndGet()
        runCatching { if (old?.isRunning == true) old.stopLoop() }
            .onFailure { Log.e(TAG, "stopLoop failed", it) }
        if (old?.isRunning == true) {
            controller = old
            lastError = "Previous Xray session did not stop"
            return
        }
        // Keep a non-running controller for delay/error APIs; it cannot emit a
        // shutdown callback for a later session.
        if (initialized) controller = newController(null)
    }

    fun readTrafficDelta(): Pair<Long, Long> =
        trafficDeltaOf(runCatching { controller?.queryAllOutboundTrafficStats() }.getOrNull())

    fun trafficDeltaOf(stats: String?): Pair<Long, Long> {
        val byTag = HashMap<String, LongArray>()
        for (entry in stats.orEmpty().split(';')) {
            if (entry.isEmpty()) continue
            val parts = entry.split(',')
            if (parts.size != 3) continue
            val value = parts[2].toLongOrNull() ?: continue
            val slot = byTag.getOrPut(parts[0]) { LongArray(2) }
            when (parts[1]) {
                "downlink" -> slot[0] += value
                "uplink" -> slot[1] += value
            }
        }
        return TrafficTags.pick(byTag)
    }

    fun measureDelay(url: String): Long =
        runCatching { ready()?.measureDelay(url) ?: -1L }.getOrDefault(-1L)

    fun measureDelayDetailed(url: String): dev.cluvex.zedsecure.core.CoreProbe.DelayOutcome {
        val c = ready()
            ?: return dev.cluvex.zedsecure.core.CoreProbe.DelayOutcome(-1L, null)
        return try {
            dev.cluvex.zedsecure.core.CoreProbe.DelayOutcome(c.measureDelay(url), null)
        } catch (e: Exception) {
            dev.cluvex.zedsecure.core.CoreProbe.DelayOutcome(-1L, e.message)
        }
    }
}
