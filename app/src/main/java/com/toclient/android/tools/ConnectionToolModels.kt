package com.toclient.android.tools

import dev.cluvex.zedsecure.data.net.SpeedTestPhase
import dev.cluvex.zedsecure.data.net.SpeedTestState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Presentation-only route identity: never starts, stops or configures a VPN. */
data class ToolRoute(
    val mode: TestMode,
    val network: Long? = null,
    val session: Int = 0,
    val socksPort: Int? = null,
    val exitGeneration: Int = 0,
)

enum class TestMode { Direct, Tunnel, Unavailable }

data class ToolSpeedResult(
    val measurement: SpeedTestState = SpeedTestState(),
    val route: ToolRoute? = null,
    val busy: Boolean = false,
    val preparing: Boolean = false,
    val stopping: Boolean = false,
    val finalizing: Boolean = false,
    val durationMillis: Long = 0,
    val interruption: String? = null,
)

/** One foreground test at a time, including bounded I/O cancellation cleanup. */
class ToolSpeedSession(
    private val scope: CoroutineScope,
    private val route: () -> ToolRoute,
    private val clock: () -> Long,
    private val test: suspend (Int?, (SpeedTestState) -> Unit) -> Unit,
    private val cancelTransfer: () -> Unit,
) {
    private val mutable = MutableStateFlow(ToolSpeedResult())
    val state: StateFlow<ToolSpeedResult> = mutable
    private var job: Job? = null

    fun start(): Boolean {
        if (job != null) return false
        val selected = route()
        if (selected.mode == TestMode.Unavailable) return false
        val started = clock()
        mutable.value = ToolSpeedResult(route = selected, busy = true, preparing = true)
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                test(selected.socksPort) { sample ->
                    if (!mutable.value.stopping) mutable.value = mutable.value.copy(
                        measurement = sample, preparing = false,
                        durationMillis = (clock() - started).coerceAtLeast(0),
                    )
                }
                mutable.value = mutable.value.copy(preparing = false, finalizing = true)
                kotlinx.coroutines.yield()
                val sample = mutable.value.measurement
                if (sample.phase == SpeedTestPhase.Done &&
                    (sample.downloadMbps == null || sample.uploadMbps == null)) {
                    mutable.value = mutable.value.copy(measurement = sample.copy(
                        phase = SpeedTestPhase.Error, error = "Incomplete measurement",
                    ))
                }
            } catch (cancelled: CancellationException) {
                mutable.value = mutable.value.copy(measurement = mutable.value.measurement.copy(
                    phase = SpeedTestPhase.Stopped, liveMbps = 0.0,
                ))
                throw cancelled
            } catch (failure: Exception) {
                mutable.value = mutable.value.copy(measurement = mutable.value.measurement.copy(
                    phase = SpeedTestPhase.Error, error = failure.message ?: "Measurement failed",
                ))
            } finally {
                mutable.value = mutable.value.copy(busy = false, preparing = false, stopping = false, finalizing = false,
                    durationMillis = (clock() - started).coerceAtLeast(0))
            }
        }
        job = next
        next.invokeOnCompletion {
            if (mutable.value.busy) mutable.value = mutable.value.copy(
                busy = false, preparing = false, stopping = false, finalizing = false,
                measurement = mutable.value.measurement.copy(phase = SpeedTestPhase.Stopped, liveMbps = 0.0),
                durationMillis = (clock() - started).coerceAtLeast(0),
            )
            job = null
        }
        next.start()
        return true
    }

    fun routeChanged() {
        if (mutable.value.busy && mutable.value.route != route()) stop("Connection changed")
    }

    fun stop(reason: String? = null) {
        val current = job ?: return
        mutable.value = mutable.value.copy(stopping = true, interruption = reason)
        cancelTransfer()
        current.cancel()
    }

    fun close() = stop()
}

/** Only validated app/default routes get a label; transitional/uncertain routes cannot start. */
fun toolTestMode(connected: Boolean, transitioning: Boolean, socksPort: Int?,
    defaultVpn: Boolean, anyVpn: Boolean, online: Boolean): TestMode = when {
    !online || transitioning -> TestMode.Unavailable
    connected && socksPort != null -> TestMode.Tunnel
    defaultVpn -> TestMode.Tunnel
    connected || anyVpn -> TestMode.Unavailable
    else -> TestMode.Direct
}
