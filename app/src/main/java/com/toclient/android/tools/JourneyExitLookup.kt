package com.toclient.android.tools

import dev.cluvex.zedsecure.data.net.GeoPayload
import dev.cluvex.zedsecure.data.net.NetworkInfo
import dev.cluvex.zedsecure.data.net.NetworkInfoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Fresh user-requested observation, never reusing another route's cached exit. */
internal suspend fun freshJourneyExit(socksPort: Int?): NetworkInfo = withContext(Dispatchers.IO) {
    for (endpoint in NetworkInfoRepository.GEO_ENDPOINTS) {
        ensureActive()
        val connection = journeyConnection(URL(endpoint), socksPort)
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("User-Agent", "TO Client")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Connection", "close")
            if (connection.responseCode !in 200..299) continue
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(8192)
                val text = StringBuilder()
                while (true) {
                    ensureActive()
                    val n = reader.read(buffer)
                    if (n < 0) break
                    require(text.length + n <= 128 * 1024) { "Geo response too large" }
                    text.append(buffer, 0, n)
                }
                text.toString()
            }
            usableJourneyInfo(GeoPayload.parse(body))?.let { return@withContext it }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* try only the existing documented provider list */ }
        finally { connection.disconnect() }
    }
    throw IllegalStateException("Exit lookup unavailable")
}

internal fun journeyConnection(url: URL, socksPort: Int?): HttpURLConnection =
    (if (socksPort != null) url.openConnection(Proxy(Proxy.Type.SOCKS,
        InetSocketAddress.createUnresolved("127.0.0.1", socksPort))) else url.openConnection()) as HttpURLConnection

/** Invalid provider text is not presented as a measured public address. */
internal fun usableJourneyInfo(info: NetworkInfo): NetworkInfo? {
    val ipv4 = info.ipv4?.takeIf { value ->
        val parts = value.split('.')
        parts.size == 4 && parts.all { part -> part.isNotEmpty() && part.all { it.isDigit() } &&
            part.toIntOrNull()?.let { it in 0..255 } == true }
    }
    val ipv6 = info.ipv6?.takeIf { value ->
        ':' in value && value.all { it in "0123456789abcdefABCDEF:." } &&
            runCatching { java.net.InetAddress.getByName(value) }.isSuccess
    }
    return if (ipv4 == null && ipv6 == null) null else info.copy(ipv4 = ipv4, ipv6 = ipv6)
}
