package com.sendub.app

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Single entry point to send a [NavigationPayload] from Device A to Device B.
 *
 * Uses a process-wide scope so the send survives the caller (Activity / AccessibilityService)
 * being finished or destroyed right after dispatching.
 */
object SenderDispatcher {

    private const val PREFS_NAME = "sendub_prefs"
    private const val DEFAULT_PORT = 8888
    private const val FALLBACK_IP = "192.168.43.1"

    // 3 attempts x (1200 ms connect + 1200 ms read) + backoff (150 + 300) ≈ 7.65 s
    private const val TOTAL_TIMEOUT_MS = 8000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    data class Target(val ip: String, val port: Int)

    fun resolveTarget(context: Context): Target {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedIp = prefs.getString("receiver_ip", "")?.trim().orEmpty()
        val ip = savedIp.ifBlank { NetworkUtils.getGatewayIp(context) ?: FALLBACK_IP }
        val port = prefs.getInt("receiver_port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
        return Target(ip, port)
    }

    /** Human readable destination, locale-independent (always '.' as decimal separator). */
    fun describe(payload: NavigationPayload): String {
        return if (payload.lat != null && payload.lng != null) {
            String.format(Locale.US, "%.4f, %.4f", payload.lat, payload.lng)
        } else {
            payload.query ?: "Destino"
        }
    }

    fun dispatch(
        context: Context,
        payload: NavigationPayload,
        onResult: (Result<String>) -> Unit = {}
    ) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val showToasts = prefs.getBoolean("show_toasts", true)
        val target = resolveTarget(appContext)

        scope.launch {
            val client = TcpClient(connectTimeoutMs = 1200, readTimeoutMs = 1200)
            val result = withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
                client.sendPayloadWithRetry(target.ip, target.port, payload, maxRetries = 2)
            } ?: Result.failure(Exception("Timeout de conexión a ${target.ip}:${target.port}"))

            if (showToasts) {
                val message = if (result.isSuccess) {
                    "🚀 Destino enviado al Auto (${target.ip}): ${describe(payload)}"
                } else {
                    "❌ Error de envío a ${target.ip}: ${result.exceptionOrNull()?.message}"
                }
                Toast.makeText(
                    appContext,
                    message,
                    if (result.isSuccess) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                ).show()
            }

            onResult(result)
        }
    }
}
