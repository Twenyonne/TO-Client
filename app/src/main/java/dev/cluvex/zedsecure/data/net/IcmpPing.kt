package dev.cluvex.zedsecure.data.net

import java.util.concurrent.TimeUnit

/**
 * Real ICMP echo via the platform ping binary.
 *
 * This is not the Xray HTTPS delay probe and it never falls back to TCP.
 * If ICMP cannot be sent, the result is an explicit failure.
 */
object IcmpPing {
    enum class Status { OK, TIMEOUT, UNAVAILABLE, INVALID_TARGET }

    data class Outcome(val status: Status, val millis: Long? = null, val detail: String? = null)

    fun measure(host: String, timeoutMs: Int = 4_000): Outcome {
        val target = host.trim()
        if (!isHost(target)) return Outcome(Status.INVALID_TARGET, detail = "invalid target")
        val seconds = (timeoutMs / 1_000).coerceIn(1, 10)
        val process = runCatching {
            ProcessBuilder(
                "/system/bin/ping",
                "-n",
                "-c", "1",
                "-W", seconds.toString(),
                target,
            ).redirectErrorStream(true).start()
        }.getOrNull() ?: return Outcome(Status.UNAVAILABLE, detail = "ping binary unavailable")

        val output = runCatching {
            val text = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(seconds + 2L, TimeUnit.SECONDS)) process.destroy()
            text
        }.getOrElse {
            runCatching { process.destroy() }
            return Outcome(Status.UNAVAILABLE, detail = it.message)
        }
        return classify(output)
    }

    internal fun classify(output: String): Outcome {
        val lower = output.lowercase()
        TIME.find(lower)?.groupValues?.get(1)?.toDoubleOrNull()?.let { value ->
            return Outcome(Status.OK, value.toLong().coerceAtLeast(1))
        }
        if (UNAVAILABLE.any { it in lower }) return Outcome(Status.UNAVAILABLE, detail = firstLine(output))
        if (INVALID.any { it in lower }) return Outcome(Status.INVALID_TARGET, detail = firstLine(output))
        if (output.isBlank()) return Outcome(Status.UNAVAILABLE, detail = "no ping response")
        return Outcome(Status.TIMEOUT, detail = firstLine(output))
    }

    private fun isHost(value: String): Boolean {
        if (value.isEmpty() || value == "-" || value.length > 253) return false
        if (value.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' }) return false
        if ("://" in value) return false
        return true
    }

    private fun firstLine(output: String): String =
        output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "icmp failed"

    private val TIME = Regex("""time[=<]\s*([0-9]+(?:\.[0-9]+)?)\s*ms""")
    private val UNAVAILABLE = listOf(
        "operation not permitted",
        "permission denied",
        "icmp open socket",
        "network is unreachable",
        "not permitted",
        "unknown command",
        "not found",
    )
    private val INVALID = listOf(
        "unknown host",
        "bad address",
        "invalid argument",
        "name or service not known",
    )
}
