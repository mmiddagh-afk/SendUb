package com.sendub.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.*

/**
 * Transparent Activity that intercepts navigation Intents from Uber Driver,
 * parses coordinates, transmits them to Device B over local TCP socket, and finishes immediately.
 */
class SenderInterceptorActivity : Activity() {

    companion object {
        private const val TAG = "SendUbInterceptor"
    }

    private val activityScope = CoroutineScope(Dispatchers.Main + Job())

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
        val rawData = incomingIntent?.dataString
            ?: incomingIntent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: incomingIntent?.extras?.let { bundle ->
                bundle.keySet().joinToString(", ") { key -> "$key=${bundle.get(key)}" }
            } ?: "Sin datos"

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
            finish()
            return
        }

        // Target IP resolution with automatic Gateway fallback
        var receiverIp = prefs.getString("receiver_ip", "")?.trim() ?: ""
        if (receiverIp.isBlank()) {
            receiverIp = NetworkUtils.getGatewayIp(this) ?: "192.168.43.1"
        }

        val receiverPort = prefs.getInt("receiver_port", 8888)
        val showToasts = prefs.getBoolean("show_toasts", true)

        activityScope.launch {
            val client = TcpClient(connectTimeoutMs = 1200, readTimeoutMs = 1200)
            val result = withTimeoutOrNull(2500) {
                client.sendPayloadWithRetry(receiverIp, receiverPort, payload, maxRetries = 2)
            }

            if (showToasts) {
                if (result != null && result.isSuccess) {
                    val coordText = if (payload.lat != null && payload.lng != null) {
                        "${String.format("%.4f", payload.lat)}, ${String.format("%.4f", payload.lng)}"
                    } else {
                        payload.query ?: "Destino"
                    }
                    Toast.makeText(
                        applicationContext,
                        "🚀 Coordenadas enviadas a Auto ($receiverIp): $coordText",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val errorMsg = result?.exceptionOrNull()?.message ?: "Timeout de conexión a $receiverIp:$receiverPort"
                    Toast.makeText(
                        applicationContext,
                        "❌ Error de envío a $receiverIp: $errorMsg",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            finishAndRemoveTask()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activityScope.cancel()
    }
}
