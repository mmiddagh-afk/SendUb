package com.sendub.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.*

/** Finishes immediately; only application context is retained by process-owned work. */
class SenderInterceptorActivity : Activity() {
    companion object { private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); processIntent(intent) }
    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); setIntent(intent); processIntent(intent) }
    private fun processIntent(incoming: Intent?) {
        val app = applicationContext
        val prefs = app.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        prefs.edit().remove("last_intercepted_intent").apply()
        if (incoming != null && prefs.getBoolean("is_sender_mode", true) && prefs.getBoolean("capture_enabled", false)) {
            val expectedEpoch = SenderDispatcher.currentEpoch()
            val copy = try { Intent(incoming) } catch (_: Exception) { null }
            processScope.launch {
                val payload = withContext(Dispatchers.IO) {
                    IntentParserHelper.parse(copy)?.takeIf { it.isValid() } ?: run {
                        val raw = try { copy?.dataString ?: copy?.getStringExtra(Intent.EXTRA_TEXT) } catch (_: Exception) { null }
                        raw?.let { NavigationLinkResolver.resolve(it) }
                    }
                }
                if (!prefs.getBoolean("is_sender_mode", true) || !prefs.getBoolean("capture_enabled", false)) return@launch
                if (SenderDispatcher.currentEpoch() != expectedEpoch) return@launch
                if (payload != null) SenderDispatcher.dispatchIfCurrent(app, payload.copy(rawUri = null), expectedEpoch)
                else Toast.makeText(app, "SendUb: no se pudo identificar un destino seguro", Toast.LENGTH_SHORT).show()
            }
        }
        finishAndRemoveTask()
    }
}
