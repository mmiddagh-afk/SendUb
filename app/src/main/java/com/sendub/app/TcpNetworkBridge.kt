package com.sendub.app

import android.content.Context
import android.net.DhcpInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.*
import java.nio.charset.StandardCharsets
import java.util.*

/**
 * TCP Server running on Receiver (Device B - Connected to Android Auto).
 */
class TcpServer(
    private val port: Int = 8888,
    private val maxBufferSize: Int = 4096
) {
    companion object {
        private const val TAG = "TcpServer"
    }

    private var serverSocket: ServerSocket? = null
    @Volatile private var isRunning = false
    private val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _payloadFlow = MutableSharedFlow<NavigationPayload>(extraBufferCapacity = 10)
    val payloadFlow: SharedFlow<NavigationPayload> = _payloadFlow.asSharedFlow()

    private val _serverState = MutableStateFlow("Detenido")
    val serverState: StateFlow<String> = _serverState.asStateFlow()

    fun start() {
        if (isRunning) return
        isRunning = true

        serverScope.launch {
            try {
                serverSocket = ServerSocket().apply {
                    // reuseAddress only takes effect if set BEFORE bind()
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
                _serverState.value = "En escucha en puerto $port"
                Log.d(TAG, "Servidor TCP iniciado en puerto $port")

                while (isActive && isRunning) {
                    try {
                        val clientSocket = serverSocket?.accept() ?: break
                        clientSocket.keepAlive = true
                        clientSocket.tcpNoDelay = true
                        launch { handleClient(clientSocket) }
                    } catch (e: Exception) {
                        if (isRunning) {
                            Log.e(TAG, "Error aceptando cliente TCP: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                isRunning = false
                _serverState.value = "Error: ${e.message}"
                Log.e(TAG, "Error iniciando Servidor TCP: ${e.message}")
            }
        }
    }

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        try {
            socket.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val writer = PrintWriter(socket.getOutputStream(), true)

            val rawData = reader.readLineLimited(maxBufferSize)
            if (!rawData.isNullOrBlank()) {
                if (rawData.trim() == "PING") {
                    writer.println("PONG")
                    return@withContext
                }

                val payload = NavigationPayload.fromJson(rawData)
                if (payload != null && payload.isValid()) {
                    writer.println("ACK:OK")
                    _payloadFlow.emit(payload)
                } else {
                    writer.println("ERR:INVALID_PAYLOAD")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error procesando cliente: ${e.message}")
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    fun stop() {
        isRunning = false
        _serverState.value = "Detenido"
        try {
            serverSocket?.close()
        } catch (_: Exception) { }
        serverSocket = null
        serverScope.cancel()
    }
}

/**
 * Reads one line but aborts if it exceeds [maxChars] (protects against memory exhaustion
 * from a client that never sends a newline).
 */
private fun BufferedReader.readLineLimited(maxChars: Int): String? {
    val sb = StringBuilder()
    while (true) {
        val c = read()
        if (c == -1) return if (sb.isEmpty()) null else sb.toString()
        if (c == '\n'.code) return sb.toString()
        if (c != '\r'.code) {
            sb.append(c.toChar())
            if (sb.length > maxChars) throw IOException("Payload excede $maxChars caracteres")
        }
    }
}

/**
 * TCP Client running on Sender (Device A - Uber Driver / Interceptor).
 */
class TcpClient(
    private val connectTimeoutMs: Int = 1200,
    private val readTimeoutMs: Int = 1500
) {
    companion object {
        private const val TAG = "TcpClient"
    }

    suspend fun sendPayloadWithRetry(
        host: String,
        port: Int,
        payload: NavigationPayload,
        maxRetries: Int = 2,
        initialBackoffMs: Long = 150
    ): Result<String> {
        var lastResult: Result<String> = Result.failure(Exception("Sin intentos"))
        var currentBackoff = initialBackoffMs
        for (attempt in 0..maxRetries) {
            lastResult = sendPayload(host, port, payload)
            if (lastResult.isSuccess) {
                return lastResult
            }
            if (attempt < maxRetries) {
                delay(currentBackoff)
                currentBackoff *= 2
            }
        }
        return lastResult
    }

    suspend fun sendPayload(host: String, port: Int, payload: NavigationPayload): Result<String> {
        return withContext(Dispatchers.IO) {
            var socket: Socket? = null
            try {
                socket = Socket().apply {
                    keepAlive = true
                    tcpNoDelay = true
                }
                val socketAddress = InetSocketAddress(host, port)
                socket.connect(socketAddress, connectTimeoutMs)
                socket.soTimeout = readTimeoutMs

                val writer = PrintWriter(socket.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))

                val jsonPayload = payload.toJson()
                writer.println(jsonPayload)

                val response = reader.readLine()
                if (response != null && response.startsWith("ACK:OK")) {
                    Result.success("Destino entregado con éxito: $response")
                } else {
                    Result.failure(Exception("Respuesta inválida del receptor: $response"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error enviando payload a $host:$port -> ${e.message}")
                Result.failure(e)
            } finally {
                try { socket?.close() } catch (_: Exception) { }
            }
        }
    }

    suspend fun ping(host: String, port: Int): Result<Long> {
        return withContext(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()
            var socket: Socket? = null
            try {
                socket = Socket().apply {
                    keepAlive = true
                    tcpNoDelay = true
                }
                val socketAddress = InetSocketAddress(host, port)
                socket.connect(socketAddress, connectTimeoutMs)
                socket.soTimeout = readTimeoutMs

                val writer = PrintWriter(socket.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))

                writer.println("PING")
                val response = reader.readLine()
                val latency = System.currentTimeMillis() - startTime

                if (response?.trim() == "PONG") {
                    Result.success(latency)
                } else {
                    Result.failure(Exception("Respuesta inesperada: $response"))
                }
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                try { socket?.close() } catch (_: Exception) { }
            }
        }
    }
}

data class DiscoveredDevice(
    val ip: String,
    val port: Int,
    val method: String,
    val latencyMs: Long
)

/**
 * UDP Discovery Beacon (Runs on Receiver / Device B).
 * Periodically announces presence via broadcast and unicast to Hotspot Gateway (192.168.43.1).
 */
class UdpDiscoveryBeacon(
    private val tcpPort: Int = 8888,
    private val udpPort: Int = 8889
) {
    private var socket: DatagramSocket? = null
    @Volatile private var isRunning = false
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun start(gatewayHint: String? = null) {
        if (isRunning) return

        socket = openSocket()
        if (socket == null) {
            // Without a socket the loops below would busy-spin; stay stopped instead.
            return
        }
        isRunning = true

        // 1. Listen for PROBE requests
        scope.launch {
            val buffer = ByteArray(512)
            while (isActive && isRunning) {
                val s = socket ?: break
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    s.receive(packet)
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()

                    if (msg == "SENDUB_PROBE") {
                        val responseText = "SENDUB_RECEIVER:$tcpPort"
                        val respBytes = responseText.toByteArray(StandardCharsets.UTF_8)
                        val replyPacket = DatagramPacket(
                            respBytes,
                            respBytes.size,
                            packet.address,
                            packet.port
                        )
                        s.send(replyPacket)
                    }
                } catch (_: Exception) {
                    // Avoid a tight loop on repeated socket errors
                    if (isRunning) delay(200)
                }
            }
        }

        // 2. Announce directly to Gateway and Broadcast every 2s
        scope.launch {
            while (isActive && isRunning) {
                val s = socket ?: break
                try {
                    val broadcastMsg = "SENDUB_BEACON:$tcpPort"
                    val bytes = broadcastMsg.toByteArray(StandardCharsets.UTF_8)

                    // Target A: Global Broadcast
                    val broadcastPacket = DatagramPacket(
                        bytes,
                        bytes.size,
                        InetAddress.getByName("255.255.255.255"),
                        udpPort
                    )
                    s.send(broadcastPacket)

                    // Target B: Hotspot Host Unicast (192.168.43.1 / Gateway)
                    val gateway = gatewayHint ?: "192.168.43.1"
                    val gatewayPacket = DatagramPacket(
                        bytes,
                        bytes.size,
                        InetAddress.getByName(gateway),
                        udpPort
                    )
                    s.send(gatewayPacket)
                } catch (_: Exception) { }
                delay(2000)
            }
        }
    }

    /** Binds udpPort with reuseAddress set BEFORE bind; falls back to an ephemeral port. */
    private fun openSocket(): DatagramSocket? {
        try {
            val bound = DatagramSocket(null as SocketAddress?)
            try {
                bound.reuseAddress = true
                bound.broadcast = true
                bound.bind(InetSocketAddress(udpPort))
                return bound
            } catch (_: Exception) {
                bound.close()
            }
        } catch (_: Exception) { }

        return try {
            DatagramSocket().apply { broadcast = true }
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        isRunning = false
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        scope.cancel()
    }
}

/**
 * Universal Discovery Engine (Runs on Sender / Device A - Tecno Spark / Host / Client).
 * Detects connected clients on Hotspot AP mode, Wi-Fi networks, and via UDP.
 */
object DiscoveryEngine {

    suspend fun autoDiscover(context: Context, tcpPort: Int = 8888): DiscoveredDevice? {
        return withContext(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()

            // 1. Check Gateway TCP (If Phone A is client connected to Phone B's Wi-Fi)
            val gatewayIp = NetworkUtils.getGatewayIp(context)
            if (!gatewayIp.isNullOrBlank() && gatewayIp != "127.0.0.1") {
                val pingRes = TcpClient(connectTimeoutMs = 150).ping(gatewayIp, tcpPort)
                if (pingRes.isSuccess) {
                    return@withContext DiscoveredDevice(
                        ip = gatewayIp,
                        port = tcpPort,
                        method = "Gateway",
                        latencyMs = pingRes.getOrNull() ?: (System.currentTimeMillis() - startTime)
                    )
                }
            }

            // 2. Listen briefly for UDP Beacon (Device B announcements)
            try {
                var listenSocket: DatagramSocket? = null
                try {
                    listenSocket = DatagramSocket(8889).apply {
                        soTimeout = 400
                        reuseAddress = true
                    }
                    val buffer = ByteArray(256)
                    val packet = DatagramPacket(buffer, buffer.size)
                    listenSocket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()
                    if (msg.startsWith("SENDUB_BEACON:") || msg.startsWith("SENDUB_RECEIVER:")) {
                        val clientIp = packet.address.hostAddress
                        if (clientIp != null && clientIp != "127.0.0.1") {
                            return@withContext DiscoveredDevice(
                                ip = clientIp,
                                port = tcpPort,
                                method = "Baliza UDP",
                                latencyMs = System.currentTimeMillis() - startTime
                            )
                        }
                    }
                } finally {
                    try { listenSocket?.close() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }

            // 3. Fast Parallel Subnet Sweep (Solves Hotspot AP Mode on Tecno / HiOS / Samsung / iOS / Windows Tethering)
            // When Phone A is the Hotspot host (e.g. 192.168.43.1), Device B is on 192.168.43.2 .. 192.168.43.254
            val localIps = NetworkUtils.getAllLocalIps()
            val subnetPrefixes = mutableSetOf<String>()
            
            for (ip in localIps) {
                if (ip.count { it == '.' } == 3 && !ip.startsWith("127.")) {
                    subnetPrefixes.add(ip.substringBeforeLast('.'))
                }
            }
            // Standard mobile hotspot and tethering subnets across Android / iOS / Wi-Fi Direct
            subnetPrefixes.addAll(listOf("192.168.43", "192.168.44", "192.168.49", "192.168.137", "172.20.10", "192.168.1", "192.168.0", "10.0.0", "10.42.0"))

            val myIpSet = localIps.toSet()

            for (prefix in subnetPrefixes) {
                // Scan typical DHCP ranges in parallel (2..50 and common leases)
                val targets = (2..50).map { "$prefix.$it" }
                    .filter { it !in myIpSet }

                val deferreds = targets.map { targetIp ->
                    async(Dispatchers.IO) {
                        val res = TcpClient(connectTimeoutMs = 120, readTimeoutMs = 150).ping(targetIp, tcpPort)
                        if (res.isSuccess) {
                            DiscoveredDevice(
                                ip = targetIp,
                                port = tcpPort,
                                method = "Escaneo Subred ($prefix.x)",
                                latencyMs = res.getOrNull() ?: (System.currentTimeMillis() - startTime)
                            )
                        } else null
                    }
                }

                val results = deferreds.awaitAll().filterNotNull()
                if (results.isNotEmpty()) {
                    return@withContext results.first()
                }
            }

            // 4. Extended Hotspot sweep for higher IPs (51..254) in fast parallel batches
            for (prefix in listOf("192.168.43", "192.168.44", "172.20.10")) {
                val targets = (51..254).map { "$prefix.$it" }.filter { it !in myIpSet }
                val deferreds = targets.map { targetIp ->
                    async(Dispatchers.IO) {
                        val res = TcpClient(connectTimeoutMs = 100, readTimeoutMs = 120).ping(targetIp, tcpPort)
                        if (res.isSuccess) {
                            DiscoveredDevice(
                                ip = targetIp,
                                port = tcpPort,
                                method = "Escaneo Subred Extendido ($prefix.x)",
                                latencyMs = res.getOrNull() ?: (System.currentTimeMillis() - startTime)
                            )
                        } else null
                    }
                }
                val results = deferreds.awaitAll().filterNotNull()
                if (results.isNotEmpty()) {
                    return@withContext results.first()
                }
            }

            null
        }
    }
}

/**
 * Network utilities for IP addresses, Hotspot interface detection, and DHCP.
 */
object NetworkUtils {

    fun getLocalIpAddress(): String? {
        val all = getAllLocalIps()
        // Prefer Hotspot AP interface (192.168.43.x) or Wi-Fi (192.168.x.x)
        return all.firstOrNull { it.startsWith("192.168.43.") }
            ?: all.firstOrNull { it.startsWith("192.168.") }
            ?: all.firstOrNull()
    }

    fun getAllLocalIps(): List<String> {
        val result = mutableListOf<String>()
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (intf in interfaces) {
                if (intf.isLoopback || !intf.isUp) continue
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress && addr is InetAddress) {
                        val hostAddress = addr.hostAddress ?: continue
                        if (hostAddress.indexOf(':') < 0 && !hostAddress.startsWith("127.")) {
                            result.add(hostAddress)
                        }
                    }
                }
            }
        } catch (_: Exception) { }
        return result
    }

    fun getGatewayIp(context: Context): String? {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val dhcpInfo: DhcpInfo? = wifiManager?.dhcpInfo
            if (dhcpInfo != null && dhcpInfo.gateway != 0) {
                val gatewayInt = dhcpInfo.gateway
                String.format(
                    "%d.%d.%d.%d",
                    gatewayInt and 0xff,
                    gatewayInt shr 8 and 0xff,
                    gatewayInt shr 16 and 0xff,
                    gatewayInt shr 24 and 0xff
                )
            } else {
                "192.168.43.1"
            }
        } catch (_: Exception) {
            "192.168.43.1"
        }
    }
}
