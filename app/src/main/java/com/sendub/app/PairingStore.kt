package com.sendub.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** commit(false) may mutate memory; restore the snapshot before releasing the storage lock. */
internal class PrivateCommitPolicy {
    private var storageFault = false
    fun requireReadable() { check(!storageFault) { "Almacenamiento privado requiere reparación" } }
    fun commit(previous: Map<String,String>, next: Map<String,String>, persist: (Map<String,String>) -> Boolean): Boolean {
        if(storageFault) return false
        if(runCatching { persist(next) }.getOrDefault(false)) return true
        if(!runCatching { persist(previous) }.getOrDefault(false)) storageFault = true
        return false
    }
    /** Explicit destructive repair is the only way to clear an uncertain rollback. */
    fun repair(clear: () -> Boolean): Boolean {
        val success = runCatching(clear).getOrDefault(false)
        storageFault = !success
        return success
    }
}

internal class PrivateStorageVersion {
    private var revision = 0L
    fun snapshot(): Long = revision
    fun changed() { revision++ }
    fun isCurrent(expected: Long): Boolean = revision == expected
}

data class StorageIdentity(val fingerprint: String, val revision: Long)

/** No pairing or navigation material is persisted in plaintext. Failed storage is never success. */
object PairingStore {
    private const val ALIAS = "SendUb.private.v2"
    private val commitPolicy = PrivateCommitPolicy()
    private val storageVersion = PrivateStorageVersion()
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("sendub_private_v2",Context.MODE_PRIVATE)
    @Synchronized private fun storageKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    @Synchronized fun readPrivate(context: Context, name: String): String? = try {
        commitPolicy.requireReadable()
        val stored = prefs(context).getString(name,null)
        if(stored == null) null else {
            val bytes = Base64.getDecoder().decode(stored); require(bytes.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,storageKey(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(bytes,12,bytes.size-12),Charsets.UTF_8)
        }
    } catch (e: Exception) { throw IllegalStateException("Almacenamiento privado no disponible", e) }
    @Synchronized fun writePrivate(context: Context, name: String, value: String?): Boolean = try {
        commitPolicy.requireReadable()
        val preferences = prefs(context)
        val previous = preferences.all.mapValues { (_,value) -> value as String }
        val next = previous.toMutableMap()
        var identityChanged = false
        if(value == null) next.remove(name) else {
            require(value.length <= 1048576)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,storageKey()); cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            // A new identity atomically drops the old inbox and pending sender destination.
            if(name == "pairing" && runCatching { readPrivate(context,name) }.getOrNull() != value) {
                next.clear(); identityChanged = true
            }
            next[name] = Base64.getEncoder().encodeToString(bytes)
        }
        val committed = commitPolicy.commit(previous,next) { values ->
            val editor = preferences.edit().clear()
            values.forEach { (key,value) -> editor.putString(key,value) }
            editor.commit()
        }
        if (committed && identityChanged) storageVersion.changed()
        committed
    } catch (_: Exception) { false }
    @Synchronized fun storageIdentity(context: Context): StorageIdentity? = fingerprint(context)?.let {
        StorageIdentity(it, storageVersion.snapshot())
    }
    @Synchronized fun writePrivateIfCurrent(context: Context, name: String, value: String?, revision: Long,
                                            guard: () -> Boolean = { true }): Boolean {
        if (!storageVersion.isCurrent(revision) || !guard()) return false
        return writePrivate(context, name, value)
    }
    fun key(context: Context): ByteArray? = runCatching { readPrivate(context,"pairing")?.let { decodeCode(it) } }.getOrNull()
    fun generate(context: Context): String {
        val code = "SENDUB2:" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        check(writePrivate(context,"pairing",code)) { "No se pudo guardar el emparejamiento" }; return code
    }
    internal fun decodeCode(code: String): ByteArray? = try {
        if(!code.startsWith("SENDUB2:") || code.length != 51) null
        else Base64.getUrlDecoder().decode(code.substring(8)).takeIf {
            it.size == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(it) == code.substring(8)
        }
    } catch (_: Exception) { null }
    fun importCode(context: Context, code: String): Boolean = decodeCode(code.trim()) != null && writePrivate(context,"pairing",code.trim())
    fun exportCode(context: Context): String? = runCatching { readPrivate(context,"pairing")?.takeIf { decodeCode(it) != null } }.getOrNull()
    @Synchronized fun clear(context: Context) {
        check(commitPolicy.repair { prefs(context).edit().clear().commit() }) { "No se pudo borrar el emparejamiento" }
        storageVersion.changed()
    }
    fun fingerprint(context: Context): String? = key(context)?.let { MessageDigest.getInstance("SHA-256").digest(it).take(8).joinToString("") { byte -> "%02X".format(byte.toInt() and 255) } }
}
