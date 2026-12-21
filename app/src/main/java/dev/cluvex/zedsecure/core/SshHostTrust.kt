package dev.cluvex.zedsecure.core

import android.content.Context
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Explicit out-of-band confirmation, never implicit TOFU. */
object SshHostTrust {
    class Prompt internal constructor(
        val endpoint: String, val fingerprint: String,
        internal val current: () -> Boolean,
        internal val answer: CompletableFuture<Boolean>,
    )
    private val lock = Any()
    private val prompts = ArrayList<Prompt>()
    private val pendingValue = MutableStateFlow<Prompt?>(null)
    val pending = pendingValue.asStateFlow()
    private var identity: SshHostIdentity? = null

    private fun identity(context: Context): SshHostIdentity = synchronized(lock) {
        identity ?: context.applicationContext.getSharedPreferences("ssh_verified_hosts", Context.MODE_PRIVATE)
            .let { prefs -> SshHostIdentity(
                readPin = { endpoint -> prefs.getString(endpoint, null) },
                writePin = { endpoint, key -> prefs.edit().putString(endpoint, key).commit() },
            ) }.also { identity = it }
    }

    fun verifier(context: Context, current: () -> Boolean): (String, Int, ByteArray) -> Boolean {
        val pins = identity(context)
        return { host, port, key ->
            pins.verify(host, port, key, current) { endpoint, fingerprint ->
                val prompt = Prompt(endpoint, fingerprint, current, CompletableFuture())
                synchronized(lock) { prompts.add(prompt); pendingValue.value = prompts.firstOrNull() }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                try {
                    var accepted = false
                    while (current() && System.nanoTime() < deadline) {
                        try {
                            accepted = prompt.answer.get(200, TimeUnit.MILLISECONDS)
                            break
                        } catch (_: java.util.concurrent.TimeoutException) { }
                    }
                    accepted && current()
                } catch (_: Exception) {
                    false
                } finally {
                    synchronized(lock) { prompts.remove(prompt); pendingValue.value = prompts.firstOrNull() }
                }
            }
        }
    }

    fun answer(prompt: Prompt, accepted: Boolean) {
        // The answer belongs to this exact challenge, never the latest prompt.
        prompt.answer.complete(accepted && prompt.current())
    }

    fun cancelObsolete() = synchronized(lock) {
        prompts.filterNot { it.current() }.forEach { it.answer.complete(false) }
    }
}