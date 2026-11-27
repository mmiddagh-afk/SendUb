package com.sendub.app

import java.io.*
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class SecureMessage(val type: String, val id: String, val challenge: String, val payload: String, val timestamp: Long)

/** All fields, including direction/type and correlation, are inside authenticated ciphertext. */
object SecureProtocol {
    const val MAX_FRAME = 16384
    private val random = SecureRandom()
    private val aad = "SendUb/authenticated-protocol/v2".toByteArray(Charsets.UTF_8)
    fun challenge(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
    fun encode(key: ByteArray, message: SecureMessage): String {
        require(key.size == 32)
        validateFields(message)
        val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use {
            it.writeUTF(message.type); it.writeUTF(message.id); it.writeUTF(message.challenge)
            it.writeLong(message.timestamp); it.writeUTF(message.payload)
        } }.toByteArray()
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key,"AES"), GCMParameterSpec(128,nonce))
        cipher.updateAAD(aad)
        return ("v2:" + Base64.getEncoder().encodeToString(nonce + cipher.doFinal(bytes))).also { require(it.length <= MAX_FRAME) }
    }
    fun decode(key: ByteArray, wire: String, now: Long = System.currentTimeMillis()): SecureMessage {
        require(key.size == 32 && wire.length <= MAX_FRAME && wire.startsWith("v2:"))
        val bytes = Base64.getDecoder().decode(wire.substring(3))
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        cipher.updateAAD(aad)
        val message = DataInputStream(ByteArrayInputStream(cipher.doFinal(bytes,12,bytes.size-12))).use {
            val type = it.readUTF(); val id = it.readUTF(); val challenge = it.readUTF(); val time = it.readLong(); val payload = it.readUTF()
            require(it.available() == 0)
            SecureMessage(type,id,challenge,payload,time)
        }
        validateFields(message)
        require(message.timestamp >= now - 300000 && message.timestamp <= now + 120000) { "Fecha inválida" }
        return message
    }
    private fun validateFields(message: SecureMessage) {
        require(message.type in setOf("PING","PONG","PAYLOAD","ACK","REJECT"))
        require(message.id.isNotBlank() && message.id.length <= 128)
        require(message.challenge.isNotBlank() && message.challenge.length <= 128)
        require(message.payload.length <= 8000)
    }
    fun isResponse(request: SecureMessage, response: SecureMessage, expected: String): Boolean =
        response.type == expected && response.id == request.id && response.challenge == request.challenge && response.payload.isEmpty()
}
