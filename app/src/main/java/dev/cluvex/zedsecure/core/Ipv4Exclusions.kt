package dev.cluvex.zedsecure.core

/**
 * IPv4 default-route subtraction used by the TO Client routing screen.
 * The algorithm is the one already proven in TO Client's Ipv4RoutePlanner.
 * It exists here so excluded CIDRs entered in that screen are applied by
 * ZedSecure's VpnService.Builder without copying ZedSecure's route logic.
 */
internal object Ipv4Exclusions {
    fun included(excludedCidrs: List<String>): List<Pair<String, Int>> {
        if (excludedCidrs.isEmpty()) return listOf("0.0.0.0" to 0)
        val merged = excludedCidrs.map(::parseRange)
            .sortedBy { it.start }
            .fold(mutableListOf<AddressRange>()) { ranges, next ->
                val previous = ranges.lastOrNull()
                if (previous != null && next.start <= previous.end + 1) {
                    ranges[ranges.lastIndex] = previous.copy(end = maxOf(previous.end, next.end))
                } else {
                    ranges += next
                }
                ranges
            }
        val included = mutableListOf<AddressRange>()
        var cursor = 0L
        merged.forEach { range ->
            if (cursor < range.start) included += AddressRange(cursor, range.start - 1)
            cursor = maxOf(cursor, range.end + 1)
        }
        if (cursor <= MAX_IPV4) included += AddressRange(cursor, MAX_IPV4)
        return included.flatMap(::rangeToCidrs)
    }

    private fun parseRange(cidr: String): AddressRange {
        val parts = cidr.split('/', limit = 2)
        require(parts.size == 2) { "IPv4 route must use CIDR notation" }
        val prefix = parts[1].toInt()
        require(prefix in 0..32)
        val address = parseAddress(parts[0])
        val size = 1L shl (32 - prefix)
        require(address % size == 0L) { "CIDR is not network-aligned" }
        return AddressRange(address, address + size - 1)
    }

    private fun parseAddress(value: String): Long =
        value.split('.').fold(0L) { result, part ->
            val octet = part.toInt()
            require(octet in 0..255)
            (result shl 8) or octet.toLong()
        }

    private fun rangeToCidrs(range: AddressRange): List<Pair<String, Int>> {
        val result = mutableListOf<Pair<String, Int>>()
        var start = range.start
        while (start <= range.end) {
            val alignment = if (start == 0L) 1L shl 32 else start and -start
            val remaining = range.end - start + 1
            var block = minOf(alignment, java.lang.Long.highestOneBit(remaining))
            while (start + block - 1 > range.end) block = block shr 1
            val prefix = 32 - log2(block)
            result += formatAddress(start) to prefix
            start += block
        }
        return result
    }

    private fun log2(value: Long): Int =
        kotlin.math.floor(kotlin.math.ln(value.toDouble()) / kotlin.math.ln(2.0)).toInt()

    private fun formatAddress(value: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { shift -> ((value shr shift) and 0xff).toString() }

    private data class AddressRange(val start: Long, val end: Long)
    private const val MAX_IPV4 = 0xffff_ffffL
}
