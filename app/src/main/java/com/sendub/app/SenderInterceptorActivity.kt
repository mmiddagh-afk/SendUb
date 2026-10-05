package com.sendub.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Transparent Activity that intercepts navigation Intents from Uber Driver,
 * parses coordinates, hands them to [SenderDispatcher] (process-wide scope) and finishes immediately.
 */
class SenderInterceptorActivity : Activity() {

    companion object {
        private const val TAG = "SendUbInterceptor"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        processIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(incomingIntent: Intent?) {
        val rawData = describeRawIntent(incomingIntent)
        val action = incomingIntent?.action ?: "Sin acción"
        val logInfo = "Acción: $action | Data: $rawData"
        Log.d(TAG, logInfo)

        val prefs = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("last_intercepted_intent", logInfo).apply()

        val payload = IntentParserHelper.parse(incomingIntent)

        if (payload == null || !payload.isValid()) {
            Log.w(TAG, "No se pudieron extraer coordenadas de: $logInfo")
            Toast.makeText(
                this,
                "SendUb: Intent recibido sin coordenadas válidas:\n$rawData",
                Toast.LENGTH_LONG
            ).show()
            finishAndRemoveTask()
            return
        }

        // The send runs in a process-wide scope: finishing this Activity no longer cancels it.
        SenderDispatcher.dispatch(this, payload)
        finishAndRemoveTask()
    }

    private fun describeRawIntent(intent: Intent?): String {
        if (intent == null) return "Sin datos"
        intent.dataString?.let { return it }
        // Extras from third-party apps may contain unknown Parcelables -> BadParcelableException
        return try {
            intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.extras?.let { bundle ->
                    bundle.keySet().joinToString(", ") { key -> "$key=${bundle.getString(key) ?: "?"}" }
                }
                ?: "Sin datos"
        } catch (e: Exception) {
            "Extras ilegibles: ${e.javaClass.simpleName}"
        }
    }
}
