package com.sendub.app

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Serialized, bounded sends survive Activity destruction; cancellation closes client sockets. */
object SenderDispatcher {
    private const val FAILED = "last_failed_v2"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serial = Mutex()
    private val jobs = mutableSetOf<Job>()
    @Volatile private var epoch = 0L
    private val _statusFlow = MutableStateFlow("Sin envíos pendientes")
    val statusFlow: StateFlow<String> = _statusFlow.asStateFlow()
    data class Target(val ip: String, val port: Int)
    fun currentEpoch(): Long = epoch
    fun dispatchIfCurrent(context: Context, payload: NavigationPayload, expectedEpoch: Long,
                          onResult: (Result<String>) -> Unit = {}) {
        if (epoch != expectedEpoch) {
            onResult(Result.failure(IllegalStateException("Captura cancelada por cambio de configuración")))
        } else dispatch(context, payload, onResult)
    }

    fun resolveTarget(context: Context): Target {
        val prefs = context.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        val config = ConfigurationPolicy.validate(true, prefs.getString("receiver_ip", "").orEmpty(),
            prefs.getInt("receiver_port", 8888).toString()) ?: throw IllegalArgumentException("Aplica una IP y puerto válidos")
        return Target(config.ip, config.port)
    }

    fun describe(payload: NavigationPayload): String = if (payload.lat != null && payload.lng != null)
        String.format(Locale.US, "%.4f, %.4f", payload.lat, payload.lng) else payload.query ?: "Destino"

    fun dispatch(context: Context, payload: NavigationPayload, onResult: (Result<String>) -> Unit = {}) {
        submit(context.applicationContext, payload, UUID.randomUUID().toString(), onResult)
    }

    fun retryLast(context: Context, onResult: (Result<String>) -> Unit = {}) {
        val app = context.applicationContext
        val expectedEpoch = epoch
        scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { PairingStore.readPrivate(app, FAILED) }.getOrNull() }
            if (expectedEpoch != epoch) {
                onResult(Result.failure(IllegalStateException("Reintento cancelado por cambio de configuración")))
                return@launch
            }
            val retry = runCatching {
                val record = JSONObject(saved ?: error("No hay un envío fallido"))
                val age = System.currentTimeMillis() - record.getLong("createdAt")
                require(age in 0..DeliveryInbox.RETENTION_MS)
                require(record.getString("identity") == PairingStore.fingerprint(app))
                val payload = NavigationPayload.fromJson(record.getJSONObject("payload").toString()) ?: error("Destino inválido")
                record.getString("id") to payload
            }.getOrNull()
            if (retry == null) {
                _statusFlow.value = "No hay un fallo reciente para reenviar con este emparejamiento"
                onResult(Result.failure(IllegalStateException(_statusFlow.value)))
            } else submit(app, retry.second, retry.first, onResult)
        }
    }

    fun cancelPending(context: Context) {
        epoch++
        jobs.toList().forEach { it.cancel(CancellationException("Configuración o captura modificada")) }
        jobs.clear()
        PairingStore.writePrivate(context.applicationContext, FAILED, null)
        _statusFlow.value = "Envíos cancelados; configuración actualizada"
    }

    private fun submit(app: Context, payload: NavigationPayload, id: String, onResult: (Result<String>) -> Unit) {
        if (!payload.isValid() || jobs.size >= 8) {
            onResult(Result.failure(IllegalArgumentException("Destino inválido o cola de envío llena")))
            return
        }
        val generation = epoch
        val clean = payload.copy(rawUri = null)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                serial.withLock {
                    val prefs = app.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
                    check(generation == epoch && prefs.getBoolean("is_sender_mode", true)) { "Este teléfono no está en modo emisor" }
                    val key = PairingStore.key(app) ?: error("Empareja los teléfonos primero")
                    val identity = PairingStore.storageIdentity(app) ?: error("Emparejamiento no disponible")
                    val target = resolveTarget(app)
                    _statusFlow.value = "Enviando destino al receptor autenticado…"
                    val sent = withTimeoutOrNull(8000L) {
                        TcpClient(key, 1200, 1200).sendPayloadWithRetry(target.ip, target.port, clean, messageId = id)
                    } ?: Result.failure(IllegalStateException("Se agotó el tiempo de entrega"))
                    if (generation == epoch) {
                        val stored = withContext(Dispatchers.IO) {
                            val record = if (sent.isSuccess) null else JSONObject().put("id", id)
                                .put("payload", JSONObject(clean.toJson())).put("createdAt", System.currentTimeMillis())
                                .put("identity", identity.fingerprint).toString()
                            PairingStore.writePrivateIfCurrent(app, FAILED, record, identity.revision) { generation == epoch }
                        }
                        _statusFlow.value = when {
                            sent.isSuccess -> "Destino aceptado y guardado en B; revisa su app de mapas"
                            stored -> "Entrega no confirmada. Puedes reenviar el último fallo"
                            else -> "Entrega no confirmada; no se pudo guardar el reintento"
                        }
                    }
                    sent
                }
            } catch (_: CancellationException) {
                Result.failure(IllegalStateException("Envío cancelado por cambio de configuración"))
            } catch (e: Exception) {
                if (generation == epoch) _statusFlow.value = e.message ?: "No se pudo preparar el envío"
                Result.failure(e)
            }
            if (generation == epoch && app.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE).getBoolean("show_toasts", true))
                Toast.makeText(app, if (result.isSuccess) "Destino aceptado en el receptor" else "Entrega no confirmada: revisa SendUb", Toast.LENGTH_SHORT).show()
            // Callbacks release accessibility's in-flight state, including cancellations.
            runCatching { onResult(result) }
        }
        jobs += job
        job.invokeOnCompletion { jobs.remove(job) }
        job.start()
    }
}
