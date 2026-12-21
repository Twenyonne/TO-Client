package com.toclient.integration

import kotlinx.coroutines.delay

/** Retry only a transient negative outcome in the first batch after refresh.
 * Preserve the chosen method and report only the actual measurement. */
internal suspend fun probeAfterRefresh(
    refreshed: Boolean,
    cancelled: () -> Boolean,
    measure: suspend () -> Pair<String, Long>,
): Pair<String, Long>? {
    if (cancelled()) return null
    val first = measure()
    if (!refreshed || (first.first != "timeout" && first.first != "failed")) return first
    if (cancelled()) return null
    delay(400)
    return if (cancelled()) null else measure()
}
