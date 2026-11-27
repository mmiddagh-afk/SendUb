package com.sendub.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Short-link expansion only, never an arbitrary URL fetcher. No HTML/body is downloaded.
 * DNS is pinned to a validated public IP; TLS still verifies the original hostname.
 */
object NavigationLinkResolver {
    private val shortHosts = setOf("maps.app.goo.gl", "goo.gl")
    private val hosts = shortHosts + setOf("www.google.com", "google.com", "maps.google.com")
    private val dnsPool = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(4), { task ->
        Thread(task, "SendUbLinkDNS").apply { isDaemon = true }
    }, ThreadPoolExecutor.AbortPolicy())
    private val connectionSlots = java.util.concurrent.Semaphore(2)
    private val watchdog = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "SendUbLinkDeadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    fun allowedUrl(raw: String): Boolean = try {
        val uri = URI(raw)
        raw.length <= 8192 && uri.scheme == "https" && uri.host?.lowercase(Locale.ROOT) in hosts &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) && uri.rawFragment == null
    } catch (_: Exception) { false }

    fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 4) {
            val a = b[0]; val c = b[1]
            return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
                a == 100 && c in 64..127 || a == 169 && c == 254 ||
                a == 172 && c in 16..31 || a == 192 && (c == 168 || c == 0 || c == 88 && b[2] == 99) ||
                a == 198 && (c in 18..19 || c == 51 && b[2] == 100) || a == 203 && c == 0 && b[2] == 113)
        }
        // Conservative global-unicast IPv6 only; exclude documentation, Teredo and 6to4.
        return b.size == 16 && b[0] in 0x20..0x2f && !(b[0] == 0x20 && b[1] == 0x02) &&
            !(b[0] == 0x20 && b[1] == 0x01 && (b[2] < 2 || b[2] == 0x0d && b[3] == 0xb8))
    }

    suspend fun resolve(raw: String): NavigationPayload? = resolveChecked(raw, { host, deadline ->
        val lookup = dnsPool.submit<Array<InetAddress>> { InetAddress.getAllByName(host) }
        try { lookup.get(remaining(deadline).toLong(), TimeUnit.MILLISECONDS) } finally { lookup.cancel(true) }
    }, ::redirect)

    internal suspend fun resolveChecked(
        raw: String,
        lookup: (String, Long) -> Array<InetAddress>,
        fetchRedirect: (URI, InetAddress, Long) -> String?
    ): NavigationPayload? = withContext(Dispatchers.IO) {
        IntentParserHelper.parseRawString(raw)?.takeIf { it.isValid() }?.let { return@withContext it.copy(rawUri = null) }
        val matches = Regex("https://[^\\s<>\"]+").findAll(raw).toList()
        if (matches.size != 1) return@withContext null
        var uri = try { URI(matches.single().value) } catch (_: Exception) { return@withContext null }
        if (!allowedUrl(uri.toString()) || uri.host.lowercase(Locale.ROOT) !in shortHosts) return@withContext null
        if (!connectionSlots.tryAcquire()) return@withContext null
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        try {
            val seen = mutableSetOf<String>()
            repeat(5) { index ->
                if (!allowedUrl(uri.toString()) || !seen.add(uri.toString())) return@withContext null
                val host = uri.host.lowercase(Locale.ROOT)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                remaining(deadline)
                val addresses = lookup(host, deadline)
                if (addresses.isEmpty() || addresses.any { !publicAddress(it) }) return@withContext null
                // Validate DNS even for the final URL before accepting its navigation data.
                IntentParserHelper.parseRawString(uri.toString())?.takeIf { it.isValid() }?.let { return@withContext it.copy(rawUri = null) }
                if (index == 4) return@withContext null
                val location = fetchRedirect(uri, addresses.first(), deadline) ?: return@withContext null
                if (location.length > 8192) return@withContext null
                uri = uri.resolve(location)
            }
            null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
        finally { connectionSlots.release() }
    }
    private fun remaining(deadline: Long): Int {
        val nanos = deadline - System.nanoTime()
        check(nanos > 0) { "Link deadline exceeded" }
        return TimeUnit.NANOSECONDS.toMillis(nanos).coerceIn(1, 6000).toInt()
    }
    private fun redirect(uri: URI, address: InetAddress, deadline: Long): String? {
        Socket().use { base ->
            val closeTask = watchdog.schedule({ runCatching { base.close() } }, remaining(deadline).toLong(), TimeUnit.MILLISECONDS)
            try {
            base.connect(InetSocketAddress(address, 443), remaining(deadline))
            base.soTimeout = remaining(deadline)
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(base, uri.host, 443, true) as SSLSocket
            tls.use {
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.soTimeout = remaining(deadline)
                tls.startHandshake()
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                require(!path.any { it == '\r' || it == '\n' })
                tls.outputStream.write("GET $path HTTP/1.1\r\nHost: ${uri.host}\r\nConnection: close\r\nUser-Agent: SendUb/2\r\n\r\n".toByteArray(Charsets.US_ASCII))
                val input = tls.inputStream
                val bytes = java.io.ByteArrayOutputStream()
                while (bytes.size() < 16384) {
                    tls.soTimeout = remaining(deadline)
                    val next = input.read()
                    if (next < 0) return null
                    bytes.write(next)
                    val data = bytes.toByteArray()
                    val n = data.size
                    if (n >= 4 && data[n - 4] == 13.toByte() && data[n - 3] == 10.toByte() && data[n - 2] == 13.toByte() && data[n - 1] == 10.toByte()) {
                        val lines = String(data, Charsets.ISO_8859_1).split("\r\n")
                        val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull()
                        if (status !in setOf(301, 302, 303, 307, 308)) return null
                        val locations = lines.drop(1).filter { it.substringBefore(':').equals("Location", true) }
                        return locations.singleOrNull()?.substringAfter(':')?.trim()
                    }
                }
                return null
            }
            } finally { closeTask.cancel(false) }
        }
    }
}
