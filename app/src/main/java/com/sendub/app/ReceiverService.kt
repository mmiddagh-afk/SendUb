package com.sendub.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ReceiverService : Service() {

    companion object {
        private const val TAG = "ReceiverService"
        const val CHANNEL_ID = "sendub_receiver_channel"
        const val CHANNEL_NAV_ID = "sendub_nav_dispatch"
        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_NAV_ID = 1002

        const val ACTION_START = "com.sendub.app.action.START_RECEIVER"
        const val ACTION_STOP = "com.sendub.app.action.STOP_RECEIVER"

        private val _isServiceRunningFlow = MutableStateFlow(false)
        val isServiceRunningFlow: StateFlow<Boolean> = _isServiceRunningFlow.asStateFlow()

        fun startService(context: Context) {
            val intent = Intent(context, ReceiverService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            // stopService() never (re)creates the service. startService(ACTION_STOP) did,
            // and can throw IllegalStateException from background on Android 8+.
            context.stopService(Intent(context, ReceiverService::class.java))
        }

        fun toggleService(context: Context) {
            if (_isServiceRunningFlow.value) {
                stopService(context)
            } else {
                startService(context)
            }
        }
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)

    private var tcpServer: TcpServer? = null
    private var discoveryBeacon: UdpDiscoveryBeacon? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var prefs: SharedPreferences

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        createNotificationChannels()
        acquireWakeLock()
        _isServiceRunningFlow.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                _isServiceRunningFlow.value = false
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                _isServiceRunningFlow.value = true
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildStatusNotification("Servidor TCP en escucha activa"),
                    fgsType
                )
                startServers()
            }
        }
        return START_STICKY
    }

    private fun startServers() {
        if (tcpServer != null) return

        val port = prefs.getInt("receiver_port", 8888)

        // 1. TCP Server
        val server = TcpServer(port = port)
        tcpServer = server
        server.start()

        // 2. UDP Auto-Discovery Beacon (Sends unicast to Hotspot Host 192.168.43.1 + Broadcast)
        val gateway = NetworkUtils.getGatewayIp(this)
        val beacon = UdpDiscoveryBeacon(tcpPort = port)
        discoveryBeacon = beacon
        beacon.start(gatewayHint = gateway)

        serviceScope.launch {
            server.payloadFlow.collect { payload ->
                handleIncomingNavigation(payload)
            }
        }

        serviceScope.launch {
            server.serverState.collect { state ->
                updateStatusNotification("Estado: $state")
            }
        }
    }

    private fun handleIncomingNavigation(payload: NavigationPayload) {
        val preferredMap = prefs.getString("preferred_map", "chooser") ?: "chooser"

        val mapIntent: Intent = when (preferredMap) {
            "waze" -> buildWazeIntent(payload)
            "maps" -> buildGoogleMapsIntent(payload)
            else -> buildChooserIntent(payload)
        }

        mapIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        val info = SenderDispatcher.describe(payload)
        val fallbackIntent = buildGeoFallbackIntent(payload)

        // Android 10+: a blocked background startActivity() does NOT throw, it is silently dropped.
        // With overlay permission (SYSTEM_ALERT_WINDOW) background launches are allowed -> launch directly.
        // Without it -> full-screen notification only. Never both (avoids double launch).
        val canLaunchDirectly = Settings.canDrawOverlays(this)
        val launched = canLaunchDirectly &&
            (tryStartActivity(mapIntent) || tryStartActivity(fallbackIntent))

        if (!launched) {
            // Use an intent that actually resolves (e.g. Waze may not be installed)
            val notificationIntent = if (mapIntent.resolveActivity(packageManager) != null) mapIntent else fallbackIntent
            dispatchHighPriorityNavNotification(notificationIntent, info)
        }

        updateStatusNotification("Destino recibido: $info")
    }

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            Log.d(TAG, "startActivity exitoso: ${intent.data ?: intent.action}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "startActivity falló: ${e.message}")
            false
        }
    }

    private fun buildGeoFallbackIntent(payload: NavigationPayload): Intent {
        val uri = if (payload.lat != null && payload.lng != null) {
            Uri.parse("geo:${payload.lat},${payload.lng}?q=${payload.lat},${payload.lng}")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(payload.query ?: "")}")
        }
        return Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun dispatchHighPriorityNavNotification(mapIntent: Intent, infoText: String) {
        try {
            val pendingIntent = PendingIntent.getActivity(
                this,
                (System.currentTimeMillis() % 10000).toInt(),
                mapIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val navNotification = NotificationCompat.Builder(this, CHANNEL_NAV_ID)
                .setContentTitle("📍 Nuevo Destino de Navegación")
                .setContentText("Abriendo en Auto: $infoText")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setFullScreenIntent(pendingIntent, true)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setTimeoutAfter(8000)
                .build()

            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(NOTIFICATION_NAV_ID, navNotification)
        } catch (e: Exception) {
            Log.e(TAG, "Error disparando notificación full screen: ${e.message}")
        }
    }

    private fun buildChooserIntent(payload: NavigationPayload): Intent {
        val uri = if (payload.lat != null && payload.lng != null) {
            Uri.parse("geo:${payload.lat},${payload.lng}?q=${payload.lat},${payload.lng}")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(payload.query ?: "")}")
        }
        val baseIntent = Intent(Intent.ACTION_VIEW, uri)
        return Intent.createChooser(baseIntent, "Seleccionar app de navegación").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun buildGoogleMapsIntent(payload: NavigationPayload): Intent {
        val uri = if (payload.lat != null && payload.lng != null) {
            Uri.parse("google.navigation:q=${payload.lat},${payload.lng}&mode=d")
        } else {
            Uri.parse("google.navigation:q=${Uri.encode(payload.query ?: "")}&mode=d")
        }

        return Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
        }
    }

    private fun buildWazeIntent(payload: NavigationPayload): Intent {
        val uri = if (payload.lat != null && payload.lng != null) {
            Uri.parse("waze://?ll=${payload.lat},${payload.lng}&navigate=yes")
        } else {
            Uri.parse("waze://?q=${Uri.encode(payload.query ?: "")}&navigate=yes")
        }

        return Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.waze")
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            // Status channel (Low importance, silent)
            val statusChannel = NotificationChannel(
                CHANNEL_ID,
                "SendUb Estado de Servicio",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Servicio activo en segundo plano"
                setShowBadge(false)
            }
            manager?.createNotificationChannel(statusChannel)

            // High Priority Navigation Dispatch channel (Heads-up popup)
            val navChannel = NotificationChannel(
                CHANNEL_NAV_ID,
                "SendUb Lanzador de Navegación",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Lanza Maps y Waze automáticamente al recibir destinos"
                setShowBadge(true)
                enableVibration(true)
            }
            manager?.createNotificationChannel(navChannel)
        }
    }

    private fun buildStatusNotification(statusText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ReceiverService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SendUb Auto Receptor")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "Detener", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateStatusNotification(statusText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildStatusNotification(statusText))
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "SendUb::ReceiverWakeLock"
        )?.apply {
            setReferenceCounted(false)
            acquire(24 * 60 * 60 * 1000L)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceRunningFlow.value = false
        tcpServer?.stop()
        tcpServer = null
        discoveryBeacon?.stop()
        discoveryBeacon = null
        wakeLock?.let { if (it.isHeld) it.release() }
        serviceJob.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
