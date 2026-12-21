package dev.cluvex.zedsecure.di

internal object TrafficFlushPolicy {
    const val INTERVAL_MILLIS = 30_000L

    fun shouldFlush(dirty: Boolean, lastFlushMillis: Long, nowMillis: Long): Boolean =
        dirty && nowMillis - lastFlushMillis >= INTERVAL_MILLIS
}