package com.toclient.android.tools

internal object LogTail {
    fun latest(entries: List<String>, limit: Int = 50): String {
        require(limit > 0)
        return entries.asSequence().flatMap { it.lineSequence() }.toList().takeLast(limit).joinToString("\n")
    }
}
