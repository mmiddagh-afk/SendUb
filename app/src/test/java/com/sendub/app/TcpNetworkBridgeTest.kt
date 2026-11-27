package com.sendub.app
import java.net.ServerSocket
import java.net.Socket
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
class TcpNetworkBridgeTest {
    private val key = ByteArray(32) { it.toByte() }
    private fun port() = ServerSocket(0).use { it.localPort }
    private suspend fun listening(server: TcpServer) { withTimeout(3000) { while(server.serverState.value.status != NetworkStatus.LISTENING) delay(10) } }
    @Test fun lostAckRetryPersistsAndOpensExactlyOnce() = runBlocking {
        val storage = File.createTempFile("sendub-inbox", ".json").apply { delete() }
        fun inbox() = DeliveryInbox({ storage.takeIf { it.exists() }?.readText() }, { storage.writeText(it); true })
        val ids = CopyOnWriteArrayList<String>()
        val opened = AtomicInteger()
        val retried = CompletableDeferred<Unit>()
        val p = port()
        val server = TcpServer(p,key) { id,payload ->
            ids.add(id)
            // Reconstruct from committed storage on each attempt, not an in-memory dedup cache.
            val restored = inbox()
            val accepted = restored.accept(id,payload)
            if(accepted && restored.claim(id) != null) opened.incrementAndGet()
            if(ids.size == 1) retried.await() else retried.complete(Unit)
            accepted
        }
        try {
            server.start(); listening(server)
            val result = withTimeout(5000) {
                TcpClient(key,connectTimeoutMs=500,readTimeoutMs=120).sendPayloadWithRetry(
                    "127.0.0.1",p,NavigationPayload(lat=1.0,lng=2.0),maxRetries=2,messageId="lost-ack-stable")
            }
            assertTrue(result.isSuccess)
            assertEquals(listOf("lost-ack-stable","lost-ack-stable"),ids.toList())
            assertEquals(1,opened.get())
            assertTrue(inbox().pending().isEmpty())
            assertEquals(true,inbox().find("lost-ack-stable")?.claimed)
        } finally { retried.complete(Unit); server.stop(); storage.delete() }
    }
    @Test fun loopbackAuthenticatedPingAndRejectedCallback() = runBlocking {
        val p = port()
        val server = TcpServer(p, key) { _, _ -> false }
        try {
            server.start(); listening(server)
            assertTrue(TcpClient(key).ping("127.0.0.1", p).isSuccess)
            assertTrue(TcpClient(ByteArray(32)).ping("127.0.0.1", p).isFailure)
            assertTrue(TcpClient(key).sendPayload("127.0.0.1", p, NavigationPayload(lat=1.0,lng=2.0)).isFailure)
        } finally { server.stop() }
    }
    @Test fun bindFailureReportsError() = runBlocking {
        ServerSocket(0).use { occupied ->
            val server = TcpServer(occupied.localPort, key) { _, _ -> true }
            try { server.start(); withTimeout(3000) { while(server.serverState.value.status != NetworkStatus.ERROR) delay(10) } }
            finally { server.stop() }
        }
    }
    @Test fun retryUsesStableIdAndAcceptedCallbackPrecedesAck() = runBlocking {
        val ids = mutableListOf<String>(); val p = port()
        val server = TcpServer(p,key) { id,_ -> ids.add(id); ids.size > 1 }
        try { server.start(); listening(server)
            assertTrue(TcpClient(key).sendPayloadWithRetry("127.0.0.1",p,NavigationPayload(lat=1.0,lng=2.0),messageId="stable").isSuccess)
            assertEquals(listOf("stable","stable"),ids)
        } finally { server.stop() }
    }
    @Test fun cancelClosesBlockedSocket() = runBlocking {
        ServerSocket(0).use { listener ->
            val accept = async(Dispatchers.IO) { listener.accept() }
            val request = launch { TcpClient(key,readTimeoutMs=10000).ping("127.0.0.1",listener.localPort) }
            val peer = accept.await()
            try { request.cancel(); withTimeout(1000) { request.join() }; peer.soTimeout=1000
                while(peer.getInputStream().read() != -1) { }
            } finally { peer.close() }
        }
    }
    @Test fun clientRejectsPlaintextAndWrongCorrelationOnRealSocket() = runBlocking {
        for(response in listOf("PONG", "other-id", "old-challenge")) {
            ServerSocket(0).use { listener ->
                val peer = async(Dispatchers.IO) {
                    listener.accept().use { socket ->
                        val request = SecureProtocol.decode(key,socket.getInputStream().bufferedReader().readLine())
                        val wire = if(response == "PONG") "PONG" else SecureProtocol.encode(key,
                            request.copy(type="PONG",id=if(response=="other-id") "different" else request.id,
                                challenge=if(response=="old-challenge") "old" else request.challenge))
                        socket.getOutputStream().write((wire+"\n").toByteArray())
                    }
                }
                assertTrue(TcpClient(key).ping("127.0.0.1",listener.localPort).isFailure)
                peer.await()
            }
        }
    }
    @Test fun plaintextRejectedWithoutCallbackAndStopClosesActiveClients() = runBlocking {
        var calls=0; val p=port(); val server=TcpServer(p,key) { _,_ -> calls++; true }
        try {
            server.start(); listening(server)
            Socket("127.0.0.1",p).use { socket ->
                socket.soTimeout=1000
                socket.getOutputStream().write("PING\n".toByteArray())
                assertEquals(-1,socket.getInputStream().read())
                assertEquals(0,calls)
            }
            Socket("127.0.0.1",p).use { socket ->
                socket.soTimeout=1000
                socket.getOutputStream().write("v2:".toByteArray())
                delay(50); server.stop()
                assertEquals(-1,socket.getInputStream().read())
            }
        } finally { server.stop() }
    }
}
