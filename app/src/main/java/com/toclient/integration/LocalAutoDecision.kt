package com.toclient.integration

import com.toclient.ui.state.ProbeResult
import com.toclient.ui.state.ProbeStatus
import dev.cluvex.zedsecure.domain.config.ProfileSource
import dev.cluvex.zedsecure.domain.config.VpnProfile
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.net.PingService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One connection/reconnect decision. Never observes or switches a running tunnel. */
internal object LocalAutoDecision {
    suspend fun forRepository(repo: ConfigRepository): VpnProfile? =
        choose(repo.autoSelectMembers(""), isCurrent = { p ->
            repo.profile(p.id)?.let { it.subscriptionId.isBlank() && it.source == p.source } == true
        }) { p ->
            val ms = PingService.realDelay(p, chainConfig = repo::chainProbeConfig)
            com.toclient.ui.state.ProfileProbeStore.fromWire(if (ms > 0) "ok" else "failed", ms)
        }

    suspend fun choose(
        profiles: List<VpnProfile>,
        isCurrent: (VpnProfile) -> Boolean = { true },
        probe: suspend (VpnProfile) -> ProbeResult,
    ): VpnProfile? = coroutineScope {
        val permits = Semaphore(2)
        val eligible = profiles.filter { p ->
            p.subscriptionId.isBlank() && !p.isLocked &&
                (p.source is ProfileSource.Link || p.source is ProfileSource.RawJson || p.source is ProfileSource.SingBox) &&
                runCatching { p.toXrayConfigJson() }.isSuccess
        }
        // Cached lastPingMs has no freshness timestamp. Use the existing Core
        // probe for this decision, rather than trusting a stale persisted ping.
        val jobs = eligible.map { p -> async {
            permits.withPermit {
                currentCoroutineContext().ensureActive()
                val result = try { probe(p) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { ProbeResult(ProbeStatus.FAILED) }
                currentCoroutineContext().ensureActive()
                if (isCurrent(p) && result.status == ProbeStatus.SUCCESS && (result.millis ?: 0L) > 0L)
                    p to result.millis!! else null
            }
        } }
        jobs.mapNotNull { it.await() }.filter { isCurrent(it.first) }
            .minWithOrNull(compareBy<Pair<VpnProfile, Long>> { it.second }.thenBy { it.first.id })?.first
    }
}