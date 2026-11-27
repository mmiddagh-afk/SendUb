package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class SecureProtocolTest {
    private val key = ByteArray(32) { it.toByte() }
    @Test fun encryptedRoundTripAndNoPlaintext() {
        val message = SecureMessage("PAYLOAD", "id", "challenge", "secret destination", System.currentTimeMillis())
        val wire = SecureProtocol.encode(key, message)
        assertFalse(wire.contains("secret destination"))
        assertEquals(message, SecureProtocol.decode(key, wire))
        assertNotEquals(wire, SecureProtocol.encode(key, message))
    }
    @Test fun wrongKeyTamperPlaintextAndExpiredRejected() {
        val wire = SecureProtocol.encode(key, SecureMessage("PING", "id", "challenge", "", System.currentTimeMillis()))
        for (bad in listOf("PING", "{}", wire.dropLast(4) + "AAAA")) {
            assertTrue(runCatching { SecureProtocol.decode(key, bad) }.isFailure)
        }
        assertTrue(runCatching { SecureProtocol.decode(ByteArray(32), wire) }.isFailure)
        val expired = SecureProtocol.encode(key, SecureMessage("PING", "id", "challenge", "", 1))
        assertTrue(runCatching { SecureProtocol.decode(key, expired) }.isFailure)
        val future = SecureProtocol.encode(key, SecureMessage("PING", "id", "challenge", "", System.currentTimeMillis()+180000))
        assertTrue(runCatching { SecureProtocol.decode(key, future) }.isFailure)
    }
    @Test fun oversizedFrameRejected() {
        assertTrue(runCatching { SecureProtocol.decode(key,"v2:"+"A".repeat(SecureProtocol.MAX_FRAME)) }.isFailure)
    }
    @Test fun responseRequiresIdAndFreshChallenge() {
        val request = SecureMessage("PING", "id", "fresh", "", System.currentTimeMillis())
        assertFalse(SecureProtocol.isResponse(request, request.copy(type="PONG", challenge="old"), "PONG"))
        assertFalse(SecureProtocol.isResponse(request, request.copy(type="PONG", id="other"), "PONG"))
        assertTrue(SecureProtocol.isResponse(request, request.copy(type="PONG"), "PONG"))
    }
}
