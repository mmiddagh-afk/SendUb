package com.sendub.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ReceiverService : Service() {
    companion object {
        const val CHANNEL_ID = "sendub_receiver_channel"
        const val CHANNEL_NAV_ID = "sendub_nav_dispatch"
        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_NAV_ID = 1002
        const val ACTION_START = "com.sendub.app.action.START_RECEIVER"
        const val ACTION_STOP = "com.sendub.app.action.STOP_RECEIVER"
        private const val INBOX_NAME = "delivery_inbox_v2"
        private val _isServiceRunningFlow = MutableStateFlow(false)
        val isServiceRunningFlow: StateFlow<Boolean> = _isServiceRunningFlow.asStateFlow()
        private val _statusFlow = MutableStateFlow("Receptor detenido")
        val statusFlow: StateFlow<String> = _statusFlow.asStateFlow()
        fun startService(context: Context) {
            try { context.startForegroundService(Intent(context, ReceiverService::class.java).setAction(ACTION_START)) }
            catch (_: Exception) {
                _isServiceRunningFlow.value = false
                _statusFlow.value = "Error: abre SendUb y revisa permisos para iniciar receptor"
            }
        }
        fun stopService(context: Context) { context.stopService(Intent(context, ReceiverService::class.java)) }
        fun toggleService(context: Context) { if (_isServiceRunningFlow.value) stopService(context) else startService(context) }
        internal fun inbox(context: Context): DeliveryInbox {
            val identity = PairingStore.storageIdentity(context) ?: error("Emparejamiento no disponible")
            val name = "$INBOX_NAME:${identity.fingerprint}"
            return DeliveryInbox({ PairingStore.readPrivate(context, name) },
                { PairingStore.writePrivateIfCurrent(context, name, it, identity.revision) })
        }
        fun openLatest(context: Context) {
            try {
                val last = inbox(context).latest()
                if (last == null) _statusFlow.value = "No hay un destino reciente disponible"
                else context.startActivity(NavigationLaunchActivity.intent(context, last.id))
            } catch (_: Exception) { _statusFlow.value = "Error: no se pudo recuperar el destino" }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private lateinit var prefs: SharedPreferences
    private lateinit var inbox: DeliveryInbox
    private var server: TcpServer? = null
    private var beacon: UdpDiscoveryBeacon? = null
    private var stateJob: Job? = null
    private var activePort: Int? = null
    private var activeKey: ByteArray? = null
    private var terminalError = false

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("sendub_prefs", MODE_PRIVATE)
        prefs.edit().remove("last_intercepted_intent").apply()
        createChannels()
        // Storage owns messages; this channel only wakes a serial consumer, installed before bind.
        scope.launch {
            for (ignored in signals) {
                try {
                    val batchInbox = inbox
                    val batchKey = activeKey?.copyOf() ?: continue
                    for (delivery in withContext(Dispatchers.IO) { batchInbox.pending() }) {
                        val payload = withContext(Dispatchers.IO) { batchInbox.claim(delivery.id) } ?: continue
                        if (!identityIsCurrent(batchKey)) continue
                        presentDestination(delivery.id, payload)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { setStatus("Error: cola de recepción no disponible") }
            }
        }
        scope.launch {
            while (isActive) {
                delay(60 * 60 * 1000L)
                if (::inbox.isInitialized) withContext(Dispatchers.IO) { runCatching { inbox.pruneExpired() } }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            val key = PairingStore.key(this)
            val port = prefs.getInt("receiver_port", 8888)
            if (prefs.getBoolean("is_sender_mode", true) || key == null || port !in 1..65535) {
                fail("Selecciona receptor, empareja y configura un puerto válido"); return START_NOT_STICKY
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, statusNotification("Iniciando receptor seguro"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
            if (server == null || activePort != port || activeKey?.contentEquals(key) != true) restartServer(port, key)
        } catch (_: Exception) {
            fail("No se pudo iniciar el receptor; revisa permisos y emparejamiento"); return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun restartServer(port: Int, key: ByteArray) {
        stopServers()
        terminalError = false
        activePort = port
        activeKey?.fill(0)
        activeKey = key.copyOf()
        inbox = inbox(this)
        val listenerInbox = inbox
        val listener = TcpServer(port, key) { id, payload ->
            if (prefs.getBoolean("is_sender_mode", true) || PairingStore.key(this)?.contentEquals(key) != true) false
            else listenerInbox.accept(id, payload).also { if (it) signals.trySend(Unit) }
        }
        server = listener
        stateJob = scope.launch {
            listener.serverState.collect { state ->
                _isServiceRunningFlow.value = state.status == NetworkStatus.LISTENING
                setStatus(state.message)
                when (state.status) {
                    NetworkStatus.LISTENING -> if (beacon == null) {
                        beacon = UdpDiscoveryBeacon(port).also { it.start(NetworkUtils.getGatewayIp(this@ReceiverService)) }
                    }
                    NetworkStatus.ERROR -> fail("No se pudo escuchar en puerto $port; comprueba que esté libre")
                    else -> { beacon?.stop(); beacon = null }
                }
            }
        }
        listener.start()
        signals.trySend(Unit)
        val restoredInbox = inbox
        scope.launch {
            val last = withContext(Dispatchers.IO) { runCatching { restoredInbox.latest() }.getOrNull() }
            if (last?.claimed == true && identityIsCurrent(key)) notifyDestination(last.id)
        }
    }

    private fun identityIsCurrent(key: ByteArray): Boolean = !prefs.getBoolean("is_sender_mode", true) &&
        activeKey?.contentEquals(key) == true && PairingStore.key(this)?.contentEquals(key) == true

    private fun presentDestination(id: String, payload: NavigationPayload) {
        if (prefs.getBoolean("is_sender_mode", true) || activeKey?.contentEquals(PairingStore.key(this)) != true) return
        val lock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SendUb::ProcessDestination")
        try {
            lock.acquire(10_000L)
            // A persistent user gesture fallback also covers silently blocked background launches.
            val notified = notifyDestination(id)
            val launched = Settings.canDrawOverlays(this) && NavigationIntents.launch(this, payload)
            setStatus(when {
                launched -> "Destino aceptado; apertura solicitada en receptor"
                notified -> "Destino aceptado; toca Abrir destino en la notificación"
                else -> "Destino guardado; habilita notificaciones o pulsa Abrir último destino"
            })
        } finally { if (lock.isHeld) lock.release() }
    }

    private fun notifyDestination(id: String): Boolean {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return false
        if (getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_NAV_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        return try {
            val launch = PendingIntent.getActivity(this, 2, NavigationLaunchActivity.intent(this, id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(NOTIFICATION_NAV_ID, NotificationCompat.Builder(this, CHANNEL_NAV_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass).setContentTitle("Destino recibido en SendUb")
                .setContentText("Toca para abrirlo en tu app de mapas")
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(launch).addAction(android.R.drawable.ic_menu_compass, "Abrir destino", launch)
                .setAutoCancel(true).build())
            true
        } catch (_: SecurityException) { false }
    }

    private fun createChannels() {
        getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel(CHANNEL_ID, "Estado de SendUb", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(CHANNEL_NAV_ID, "Destinos recibidos", NotificationManager.IMPORTANCE_HIGH))
        }
    }
    private fun statusNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ReceiverService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("SendUb · receptor seguro").setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "Detener", stop).build()
    }
    private fun setStatus(message: String) {
        _statusFlow.value = message
        try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, statusNotification(message)) }
        catch (_: SecurityException) { /* Inbox retains accepted destinations. */ }
    }
    private fun fail(message: String) {
        terminalError = true; _isServiceRunningFlow.value = false
        setStatus("Error: $message"); stopSelf()
    }
    private fun stopServers() {
        stateJob?.cancel(); stateJob = null
        beacon?.stop(); beacon = null
        server?.stop(); server = null
        _isServiceRunningFlow.value = false
    }
    override fun onDestroy() {
        stopServers(); signals.close(); scope.cancel(); activeKey?.fill(0)
        if (!terminalError) _statusFlow.value = "Receptor detenido"
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
