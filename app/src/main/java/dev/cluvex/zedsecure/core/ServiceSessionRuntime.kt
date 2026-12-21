package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.model.ConnectionState
import dev.cluvex.zedsecure.platform.VpnMutationContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Serial native-resource ownership, not a retry/recovery system. */
internal object ServiceSessionRuntime {
    val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "vpn-session-lifecycle").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val commands = CoroutineScope(SupervisorJob() + dispatcher)
    private val sequence = AtomicLong()
    private val active = AtomicReference<Attempt?>()
    private val executing = ThreadLocal<Attempt?>()
    private val nativeLease = java.util.concurrent.locks.ReentrantLock()
    // Accessed only by lifecycle commands. Also covers Android replacing the
    // Service instance: destruction of the old instance cannot stop new JNI.
    private var resourceService: Any? = null
    private var retireResources: (() -> Unit)? = null

    fun claimResources(service: Any, retire: () -> Unit) {
        if (resourceService !== service) retireResources?.invoke()
        resourceService = service
        retireResources = retire
    }

    fun releaseResources(service: Any, release: () -> Unit) {
        if (resourceService != null && resourceService !== service) return
        release()
        resourceService = null
        retireResources = null
    }

    class Attempt internal constructor(val token: Long, @Volatile var statusSessionId: Int) {
        private val job = SupervisorJob()
        val guard = VpnMutationContext.Guard({ statusSessionId }, { isCurrent() })
        val context = dispatcher + VpnMutationContext.element(guard) + executing.asContextElement(this)
        val scope = CoroutineScope(job + context)
        fun isCurrent(): Boolean = active.get() === this && job.isActive &&
            VpnManager.status.value.sessionId == statusSessionId &&
            VpnManager.status.value.state != ConnectionState.Disconnecting
        internal fun cancel() { scope.cancel() }
    }

    fun begin(statusSessionId: Int): Attempt {
        val attempt = Attempt(sequence.incrementAndGet(), statusSessionId)
        val previous = VpnManager.withSessionOwnership {
            val status = VpnManager.status.value
            if (status.sessionId == statusSessionId && status.state != ConnectionState.Disconnecting) {
                active.getAndSet(attempt)
            } else {
                null
            }
        }
        previous?.cancel()
        if (active.get() !== attempt) attempt.cancel()
        return attempt
    }

    fun invalidate(attempt: Attempt?): Boolean {
        if (attempt == null) return false
        val removed = VpnManager.withSessionOwnership { active.compareAndSet(attempt, null) }
        attempt.cancel()
        return removed
    }

    fun executing(): Attempt? = executing.get()
    fun hasActiveAttempt(): Boolean = active.get() != null
    fun command(action: () -> Unit) = commands.launch { action() }
    fun enqueue(attempt: Attempt, action: () -> Unit): Job {
        if (!attempt.isCurrent()) {
            invalidate(attempt)
            return Job().apply { complete() }
        }
        return commands.launch(attempt.context) {
            if (attempt.isCurrent()) action() else invalidate(attempt)
        }
    }

    /** Native callbacks may run on foreign threads while a JNI start is blocked. */
    fun <T> createNativeResource(attempt: Attempt, create: () -> T, discard: (T) -> Unit): T? {
        nativeLease.lock()
        try {
            if (!attempt.isCurrent()) return null
            val resource = create()
            if (!attempt.isCurrent()) {
                discard(resource)
                return null
            }
            return resource
        } finally { nativeLease.unlock() }
    }
}