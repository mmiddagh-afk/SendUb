package com.sendub.app

import android.content.Context
import android.content.SharedPreferences

/** commit(false) may already have changed SharedPreferences' in-memory map. */
object ConfigurationStore {
    private val lock = Any()

    fun safeConfigCommit(context: Context, edit: (SharedPreferences.Editor) -> Unit): ConfigurationCommitResult = synchronized(lock) {
        val prefs = context.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        val snapshot = prefs.all.mapValues { (_, value) -> if (value is Set<*>) value.toSet() else value }
        ConfigurationCommitPolicy.commit(snapshot,
            write = { prefs.edit().also(edit).commit() },
            restore = { saved -> prefs.edit().clear().also { editor ->
                saved.forEach { (key, value) -> editor.restoreValue(key, value) }
            }.commit() },
            failClosed = {
                // commit still updates memory on false. Empty IP also inhibits manual/retry sends.
                runCatching { prefs.edit().putBoolean("capture_enabled", false)
                    .putBoolean("is_sender_mode", true).putString("receiver_ip", "").commit() }
                runCatching { ReceiverService.stopService(context) }
                runCatching { SenderDispatcher.cancelPending(context) }
            })
    }

    private fun SharedPreferences.Editor.restoreValue(key: String, value: Any?) {
        when (value) {
            null -> remove(key)
            is String -> putString(key, value)
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is Set<*> -> putStringSet(key, value.map { it as String }.toSet())
            else -> error("Unsupported preference type")
        }
    }
}
