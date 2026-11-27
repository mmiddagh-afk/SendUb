package com.sendub.app

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.*
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

enum class NetworkStatus { STOPPED, STARTING, LISTENING, ERROR }
data class NetworkServerState(val status: NetworkStatus, val message: String)

/** Deadline closes blocking reads/writes; cancellation closes the socket too. */
private suspend fun <T> boundedSocket(socket: Socket, timeoutMs: Long, block: suspend (Long) -> T): T = coroutineScope {
    val deadline = System.nanoTime() + timeoutMs * 1000000
    val watchdog = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try { delay(timeoutMs) } finally { runCatching { socket.close() } }
    }
    try { withTimeout(timeoutMs) { block(deadline) } } finally { socket.close(); watchdog.cancel() }
}
private fun readFrame(socket: Socket, deadline: Long): String {
    val stream = socket.getInputStream(); val buffer = StringBuilder()
    while(true) {
        val remaining = (deadline - System.nanoTime()) / 1000000
        if(remaining <= 0) throw SocketTimeoutException("Plazo agotado")
        socket.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
        val value = stream.read()
        if(value == -1) throw IOException("Frame incompleto")
        if(value == 10) return buffer.toString()
        if(value !in 32..126 || buffer.length >= SecureProtocol.MAX_FRAME) throw IOException("Frame inválido")
        buffer.append(value.toChar())
    }
}
private fun writeFrame(socket: Socket, wire: String) {
    require(wire.length <= SecureProtocol.MAX_FRAME)
    socket.getOutputStream().apply { write((wire + "\n").toByteArray(Charsets.US_ASCII)); flush() }
}

class TcpServer(private val port: Int = 8888, pairingKey: ByteArray,
                private val onPayload: suspend (String, NavigationPayload) -> Boolean) {
    private val key = pairingKey.copyOf().also { require(it.size == 32); require(port in 1..65535) }
    private val state = MutableStateFlow(NetworkServerState(NetworkStatus.STOPPED,"Detenido"))
    val serverState: StateFlow<NetworkServerState> = state.asStateFlow()
    private var job: Job? = null
    private var listener: ServerSocket? = null
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val permits = Semaphore(8)
    @Synchronized fun start() {
        if(job?.isActive == true) return
        val lifetime = SupervisorJob(); job = lifetime
        state.value = NetworkServerState(NetworkStatus.STARTING,"Iniciando receptor")
        CoroutineScope(Dispatchers.IO + lifetime).launch {
            var bound: ServerSocket? = null
            try {
                val server = ServerSocket()
                bound = server
                server.reuseAddress = true
                server.bind(InetSocketAddress(port))
                synchronized(this@TcpServer) {
                    if(job !== lifetime || !lifetime.isActive) { server.close(); return@launch }
                    listener = server
                    state.value = NetworkServerState(NetworkStatus.LISTENING,"En escucha en puerto $port")
                }
                while(isActive) {
                    val client = server.accept()
                    if(!permits.tryAcquire()) { client.close(); continue }
                    clients.add(client)
                    val handling = launch {
                        try {
                            boundedSocket(client,3000) { deadline ->
                                val request = SecureProtocol.decode(key,readFrame(client,deadline))
                                val responseType = when(request.type) {
                                    "PING" -> if(request.payload.isEmpty()) "PONG" else null
                                    "PAYLOAD" -> {
                                        val payload = NavigationPayload.fromJson(request.payload)
                                        if(payload != null && payload.isValid() && onPayload(request.id,payload)) "ACK" else "REJECT"
                                    }
                                    else -> null
                                }
                                if(responseType != null) writeFrame(client,SecureProtocol.encode(key,
                                    SecureMessage(responseType,request.id,request.challenge,"",System.currentTimeMillis())))
                            }
                        } catch(e: CancellationException) { throw e }
                        catch(_: Exception) { /* No plaintext errors or sensitive logs. */ }
                        finally { client.close() }
                    }
                    handling.invokeOnCompletion {
                        runCatching { client.close() }; clients.remove(client); permits.release()
                    }
                }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) {
                synchronized(this@TcpServer) {
                    if(job === lifetime && lifetime.isActive) state.value = NetworkServerState(NetworkStatus.ERROR,"No se pudo escuchar; revisa el puerto y la red")
                }
            } finally {
                bound?.close()
                synchronized(this@TcpServer) {
                    if(job === lifetime) clients.forEach { runCatching { it.close() } }
                }
                lifetime.cancel()
            }
        }
    }
    @Synchronized fun stop() {
        job?.cancel(); job = null
        runCatching { listener?.close() }; listener = null
        clients.forEach { runCatching { it.close() } }
        state.value = NetworkServerState(NetworkStatus.STOPPED,"Detenido")
    }
}

class TcpClient(pairingKey: ByteArray, private val connectTimeoutMs: Int = 1200, private val readTimeoutMs: Int = 1500) {
    private val key = pairingKey.copyOf().also { require(it.size == 32); require(connectTimeoutMs > 0 && readTimeoutMs > 0) }
    private suspend fun exchange(host: String, port: Int, request: SecureMessage, expected: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            require(port in 1..65535)
            require(host.split('.').let { parts -> parts.size == 4 && parts.all { part ->
                part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull() in 0..255
            } }) { "Se requiere una dirección IPv4" }
            val socket = Socket()
            boundedSocket(socket,connectTimeoutMs.toLong()+readTimeoutMs) { deadline ->
                socket.connect(InetSocketAddress(host,port),connectTimeoutMs)
                writeFrame(socket,SecureProtocol.encode(key,request))
                val response = SecureProtocol.decode(key,readFrame(socket,deadline))
                if(!SecureProtocol.isResponse(request,response,expected)) throw IOException("Respuesta no correlacionada")
                Result.success("Destino aceptado por el receptor")
            }
        } catch(e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Result.failure(SocketTimeoutException("Plazo de transporte agotado"))
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { currentCoroutineContext().ensureActive(); Result.failure(e) }
    }
    suspend fun ping(host: String, port: Int): Result<Long> {
        val start = System.nanoTime()
        return exchange(host,port,SecureMessage("PING",UUID.randomUUID().toString(),SecureProtocol.challenge(),"",System.currentTimeMillis()),"PONG")
            .map { (System.nanoTime()-start)/1000000 }
    }
    suspend fun sendPayload(host: String, port: Int, payload: NavigationPayload, messageId: String = UUID.randomUUID().toString()): Result<String> {
        if(!payload.isValid()) return Result.failure(IllegalArgumentException("Destino inválido"))
        return exchange(host,port,SecureMessage("PAYLOAD",messageId,SecureProtocol.challenge(),payload.toJson(),System.currentTimeMillis()),"ACK")
    }
    suspend fun sendPayloadWithRetry(host: String, port: Int, payload: NavigationPayload, maxRetries: Int = 2,
                                     initialBackoffMs: Long = 150, messageId: String = UUID.randomUUID().toString()): Result<String> {
        require(maxRetries in 0..5 && initialBackoffMs in 0..10000)
        var result: Result<String> = Result.failure(IOException("Sin intentos"))
        for(attempt in 0..maxRetries) {
            currentCoroutineContext().ensureActive()
            result = sendPayload(host,port,payload,messageId)
            if(result.isSuccess) return result
            if(attempt < maxRetries) delay((initialBackoffMs * (1L shl attempt)).coerceAtMost(10000))
        }
        return result
    }
}

data class DiscoveredDevice(val ip: String, val port: Int, val method: String, val latencyMs: Long)
object DiscoveryPolicy {
    fun advertisedPort(message: String): Int? {
        if(!message.startsWith("SENDUB_BEACON:") && !message.startsWith("SENDUB_RECEIVER:")) return null
        return message.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 }
    }
    fun targets(localIps: List<String>): List<String> = localIps.filter { it.split('.').size == 4 && !it.startsWith("127.") }
        .map { it.substringBeforeLast('.') }.distinct().flatMap { prefix -> (1..254).map { "$prefix.$it" } }.filter { it !in localIps }
}

class UdpDiscoveryBeacon(private val tcpPort: Int = 8888, private val udpPort: Int = 8889) {
    private var socket: DatagramSocket? = null
    private var scope: CoroutineScope? = null
    @Synchronized fun start(gatewayHint: String? = null) {
        if(scope != null) return
        val s = try { DatagramSocket(null).apply { reuseAddress=true; broadcast=true; bind(InetSocketAddress(udpPort)); soTimeout=1000 } } catch(_: Exception) { return }
        socket=s
        val running = CoroutineScope(Dispatchers.IO+SupervisorJob()); scope=running
        running.launch {
            val buffer = ByteArray(256)
            while(isActive) {
                try {
                    val packet=DatagramPacket(buffer,buffer.size); s.receive(packet)
                    if(String(packet.data,0,packet.length,Charsets.US_ASCII)=="SENDUB_PROBE") {
                        val bytes="SENDUB_RECEIVER:$tcpPort".toByteArray(Charsets.US_ASCII)
                        s.send(DatagramPacket(bytes,bytes.size,packet.address,packet.port))
                    }
                } catch(_: SocketTimeoutException) { }
                catch(_: Exception) { if(isActive) delay(200) }
            }
        }
        running.launch {
            while(isActive) {
                val bytes="SENDUB_BEACON:$tcpPort".toByteArray(Charsets.US_ASCII)
                for(target in NetworkUtils.broadcastAddresses() + listOfNotNull(gatewayHint))
                    runCatching { s.send(DatagramPacket(bytes,bytes.size,InetAddress.getByName(target),udpPort)) }
                delay(5000)
            }
        }
    }
    @Synchronized fun stop() { scope?.cancel(); scope=null; socket?.close(); socket=null }
}

object DiscoveryEngine {
    suspend fun autoDiscover(context: Context, tcpPort: Int = 8888): DiscoveredDevice? {
        val key=PairingStore.key(context) ?: return null
        return withContext(Dispatchers.IO) {
            withTimeoutOrNull(5000) {
                // Saved configuration is only a hint: it must authenticate with the current pairing key.
                val prefs = context.getSharedPreferences("sendub_prefs",Context.MODE_PRIVATE)
                val saved = ConfigurationPolicy.validate(true,prefs.getString("receiver_ip","").orEmpty(),
                    prefs.getInt("receiver_port",tcpPort).toString())
                if(saved != null) {
                    val latency = TcpClient(key,150,250).ping(saved.ip,saved.port).getOrNull()
                    if(latency != null) return@withTimeoutOrNull DiscoveredDevice(saved.ip,saved.port,"Receptor guardado autenticado",latency)
                }
                coroutineScope {
                    val results=Channel<DiscoveredDevice>(Channel.UNLIMITED)
                    val candidates=Channel<Pair<String,Int>>(Channel.UNLIMITED)
                    val localIps=NetworkUtils.getAllLocalIps()
                    val udp = launch {
                        val s=DatagramSocket(null)
                        val closer=launch(start=CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { s.close() } }
                        try {
                            s.reuseAddress=true; s.broadcast=true
                            try { s.bind(InetSocketAddress(8889)) } catch(_: Exception) { s.bind(InetSocketAddress(0)) }
                            s.soTimeout=150
                            val probe="SENDUB_PROBE".toByteArray(Charsets.US_ASCII)
                            for(ip in NetworkUtils.broadcastAddresses()+listOfNotNull(NetworkUtils.getGatewayIp(context)))
                                runCatching { s.send(DatagramPacket(probe,probe.size,InetAddress.getByName(ip),8889)) }
                            val until=System.nanoTime()+1000000000
                            val seen=mutableSetOf<Pair<String,Int>>()
                            while(isActive && System.nanoTime()<until && seen.size<64) {
                                try {
                                    val packet=DatagramPacket(ByteArray(256),256); s.receive(packet)
                                    val port=DiscoveryPolicy.advertisedPort(String(packet.data,0,packet.length,Charsets.US_ASCII))
                                    val ip=packet.address.hostAddress
                                    if(port!=null && ip!=null && packet.address is Inet4Address && !packet.address.isLoopbackAddress) {
                                        val candidate=ip to port
                                        if(seen.add(candidate)) candidates.send(candidate)
                                    }
                                } catch(_: SocketTimeoutException) { }
                            }
                        } catch(e: CancellationException) { throw e }
                        catch(_: Exception) { }
                        finally { s.close(); closer.cancel() }
                    }
                    val producer=launch {
                        NetworkUtils.getGatewayIp(context)?.let { candidates.send(it to tcpPort) }
                        udp.join()
                        DiscoveryPolicy.targets(localIps).take(512).forEach { candidates.send(it to tcpPort) }
                        candidates.close()
                    }
                    val workers=List(8) { launch {
                        val client=TcpClient(key,150,250)
                        for((ip,port) in candidates) client.ping(ip,port).getOrNull()?.let {
                            results.send(DiscoveredDevice(ip,port,"Receptor autenticado",it))
                        }
                    } }
                    val completion=launch { workers.joinAll(); results.close() }
                    try { results.receiveCatching().getOrNull() }
                    finally { udp.cancel(); producer.cancel(); workers.forEach { it.cancel() }; completion.cancel() }
                }
            }
        }
    }
}

object NetworkUtils {
    fun getLocalIpAddress(): String? = getAllLocalIps().firstOrNull()
    fun getAllLocalIps(): List<String> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).filter { it.isUp && !it.isLoopback }
            .flatMap { Collections.list(it.inetAddresses) }.filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress }.mapNotNull { it.hostAddress }
    } catch(_: Exception) { emptyList() }
    fun broadcastAddresses(): List<String> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast?.hostAddress }.distinct()
    } catch(_: Exception) { emptyList() }
    fun getGatewayIp(context: Context): String? = try {
        val value=(context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.dhcpInfo?.gateway ?: 0
        if(value==0) null else (0..3).joinToString(".") { ((value shr (it*8)) and 255).toString() }
    } catch(_: Exception) { null }
}
