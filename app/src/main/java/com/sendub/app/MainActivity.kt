package com.sendub.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF00E676),
                    secondary = Color(0xFF00B0FF),
                    background = Color(0xFF0B0F17),
                    surface = Color(0xFF161F2E),
                    onSurface = Color.White
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SendUbAppScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendUbAppScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    // Service state
    val isServiceRunning by ReceiverService.isServiceRunningFlow.collectAsState()

    var isSenderMode by remember { mutableStateOf(prefs.getBoolean("is_sender_mode", true)) }
    var targetIp by remember { mutableStateOf(prefs.getString("receiver_ip", "") ?: "") }
    var targetPort by remember { mutableStateOf(prefs.getInt("receiver_port", 8888).toString()) }
    val isPortValid = targetPort.toIntOrNull()?.let { it in 1..65535 } == true
    var preferredMap by remember { mutableStateOf(prefs.getString("preferred_map", "chooser") ?: "chooser") }
    var showToasts by remember { mutableStateOf(prefs.getBoolean("show_toasts", true)) }
    var lastIntercepted by remember { mutableStateOf(prefs.getString("last_intercepted_intent", "Ningún intent recibido aún") ?: "") }

    var isScanning by remember { mutableStateOf(false) }
    var scanStatus by remember { mutableStateOf<String?>(null) }
    var pingStatus by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    // Live Heartbeat Connection Status
    var connectionStatus by remember { mutableStateOf("IDLE") } // "CONNECTED", "DISCONNECTED", "CHECKING", "IDLE"
    var liveLatencyMs by remember { mutableStateOf<Long?>(null) }

    // Live permission states
    var hasOverlayPermission by remember {
        mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true)
    }
    var hasBatteryExemption by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName))
    }
    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true
        )
    }

    val isAccessibilityActiveByFlow by SendUbAccessibilityService.isServiceActiveFlow.collectAsState()
    var isAccessibilitySettingActive by remember {
        mutableStateOf(SendUbAccessibilityService.isAccessibilityEnabled(context))
    }
    val hasAccessibilityPermission = isAccessibilityActiveByFlow || isAccessibilitySettingActive

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
    }

    var localIpAddress by remember { mutableStateOf(NetworkUtils.getLocalIpAddress() ?: "192.168.43.1") }

    fun refreshPermissions() {
        localIpAddress = NetworkUtils.getLocalIpAddress() ?: "192.168.43.1"
        lastIntercepted = prefs.getString("last_intercepted_intent", "Ningún intent recibido aún") ?: ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            hasOverlayPermission = Settings.canDrawOverlays(context)
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        hasBatteryExemption = pm.isIgnoringBatteryOptimizations(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasNotificationPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }
        isAccessibilitySettingActive = SendUbAccessibilityService.isAccessibilityEnabled(context)
    }

    // Auto-refresh when returning from Settings
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Periodic Heartbeat Monitor (Sender Mode)
    LaunchedEffect(isSenderMode, targetIp, targetPort) {
        if (!isSenderMode || targetIp.isBlank()) {
            connectionStatus = "IDLE"
            liveLatencyMs = null
            return@LaunchedEffect
        }
        // Debounce: this effect restarts on every keystroke in the IP / port fields
        kotlinx.coroutines.delay(800)
        while (true) {
            connectionStatus = "CHECKING"
            val port = targetPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8888
            val client = TcpClient(connectTimeoutMs = 1200, readTimeoutMs = 1200)
            val res = client.ping(targetIp.trim(), port)
            if (res.isSuccess) {
                connectionStatus = "CONNECTED"
                liveLatencyMs = res.getOrNull()
            } else {
                connectionStatus = "DISCONNECTED"
                liveLatencyMs = null
            }
            kotlinx.coroutines.delay(6000)
        }
    }

    fun saveConfig() {
        prefs.edit().apply {
            putBoolean("is_sender_mode", isSenderMode)
            putString("receiver_ip", targetIp.trim())
            putInt("receiver_port", targetPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8888)
            putString("preferred_map", preferredMap)
            putBoolean("show_toasts", showToasts)
            apply()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF00E676), Color(0xFF00B0FF))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column {
                    Text(
                        text = "SendUb",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "Uber & Android Auto Bridge",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isSenderMode && targetIp.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                when (connectionStatus) {
                                    "CONNECTED" -> Color(0xFF00E676).copy(alpha = 0.2f)
                                    "DISCONNECTED" -> Color(0xFFEF4444).copy(alpha = 0.2f)
                                    else -> Color(0xFFF59E0B).copy(alpha = 0.2f)
                                }
                            )
                            .border(
                                width = 1.dp,
                                color = when (connectionStatus) {
                                    "CONNECTED" -> Color(0xFF00E676)
                                    "DISCONNECTED" -> Color(0xFFEF4444)
                                    else -> Color(0xFFF59E0B)
                                },
                                shape = RoundedCornerShape(20.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = when (connectionStatus) {
                                "CONNECTED" -> "🟢 AUTO (${liveLatencyMs ?: 0}ms)"
                                "DISCONNECTED" -> "🔴 OFF"
                                else -> "🟡 ..."
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = when (connectionStatus) {
                                "CONNECTED" -> Color(0xFF00E676)
                                "DISCONNECTED" -> Color(0xFFF87171)
                                else -> Color(0xFFFCD34D)
                            }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isSenderMode) Color(0xFF0284C7).copy(alpha = 0.2f) else Color(0xFF00E676).copy(alpha = 0.2f))
                        .border(
                            width = 1.dp,
                            color = if (isSenderMode) Color(0xFF38BDF8) else Color(0xFF00E676),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isSenderMode) "EMISOR" else "RECEPTOR",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isSenderMode) Color(0xFF38BDF8) else Color(0xFF00E676)
                    )
                }
            }
        }

        // Mode Switcher Card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Rol del Dispositivo",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFFE2E8F0)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = isSenderMode,
                        onClick = {
                            isSenderMode = true
                            saveConfig()
                        },
                        label = { Text("Teléfono A (Uber)") },
                        modifier = Modifier.weight(1f),
                        leadingIcon = if (isSenderMode) {
                            { Icon(Icons.Default.Upload, contentDescription = null) }
                        } else null
                    )
                    FilterChip(
                        selected = !isSenderMode,
                        onClick = {
                            isSenderMode = false
                            saveConfig()
                        },
                        label = { Text("Teléfono B (Auto)") },
                        modifier = Modifier.weight(1f),
                        leadingIcon = if (!isSenderMode) {
                            { Icon(Icons.Default.Download, contentDescription = null) }
                        } else null
                    )
                }
            }
        }

        // High-Visibility Permissions & Background Execution Card
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (!hasOverlayPermission || !hasBatteryExemption) Color(0xFF1E293B) else Color(0xFF161F2E)
            ),
            modifier = Modifier.border(
                width = if (!hasOverlayPermission) 1.5.dp else 0.dp,
                color = if (!hasOverlayPermission) Color(0xFFF59E0B) else Color.Transparent,
                shape = RoundedCornerShape(16.dp)
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = if (!hasOverlayPermission) Color(0xFFF59E0B) else Color(0xFF00E676)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Permisos de Segundo Plano",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = Color.White
                        )
                    }

                    IconButton(onClick = { refreshPermissions() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refrescar estado", tint = Color.LightGray)
                    }
                }

                if (!hasOverlayPermission) {
                    Text(
                        text = "⚠️ CRÍTICO: Para abrir Maps/Waze cuando SendUb está cerrada o en segundo plano, debes conceder el permiso de superposición.",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFFCD34D)
                    )
                }

                // 1. High-Contrast Overlay Button
                Button(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (hasOverlayPermission) Color(0xFF065F46) else Color(0xFF0284C7)
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Layers, contentDescription = null, tint = Color.White)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Mostrar sobre otras Apps",
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 14.sp
                            )
                        }
                        Text(
                            text = if (hasOverlayPermission) "ACTIVO ✅" else "ACTIVAR ➡️",
                            fontWeight = FontWeight.ExtraBold,
                            color = if (hasOverlayPermission) Color(0xFFA7F3D0) else Color(0xFFE0F2FE),
                            fontSize = 12.sp
                        )
                    }
                }

                // 2. High-Contrast Battery Exemption Button
                Button(
                    onClick = {
                        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                        if (!powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        } else {
                            Toast.makeText(context, "Optimización de batería ya desactivada", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (hasBatteryExemption) Color(0xFF065F46) else Color(0xFFD97706)
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.BatteryChargingFull, contentDescription = null, tint = Color.White)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Batería Sin Restricciones",
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 14.sp
                            )
                        }
                        Text(
                            text = if (hasBatteryExemption) "SIN LÍMITE ✅" else "ACTIVAR ➡️",
                            fontWeight = FontWeight.ExtraBold,
                            color = if (hasBatteryExemption) Color(0xFFA7F3D0) else Color(0xFFFEF3C7),
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Single Dynamic Service Toggle Button (When in Receiver Mode)
        if (!isSenderMode) {
            val buttonBgColor by animateColorAsState(
                targetValue = if (isServiceRunning) Color(0xFF00E676) else Color(0xFF1E293B),
                animationSpec = tween(durationMillis = 300),
                label = "ServiceButtonBg"
            )
            val buttonTextColor = if (isServiceRunning) Color.Black else Color.White

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Servicio Receptor (Android Auto)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color(0xFFE2E8F0)
                    )

                    // Single Toggle Button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(buttonBgColor)
                            .border(
                                width = if (isServiceRunning) 0.dp else 1.dp,
                                color = if (isServiceRunning) Color.Transparent else Color(0xFF475569),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                saveConfig()
                                ReceiverService.toggleService(context)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = if (isServiceRunning) Icons.Default.Sensors else Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = buttonTextColor,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (isServiceRunning) "RECEPTOR ACTIVO" else "ACTIVAR RECEPTOR",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = buttonTextColor
                                )
                                Text(
                                    text = if (isServiceRunning) "Escuchando socket y baliza UDP" else "Toca para iniciar en segundo plano",
                                    fontSize = 12.sp,
                                    color = if (isServiceRunning) Color(0xFF1E293B) else Color(0xFF94A3B8)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Auto-Discovery & Zero-Config IP Card (Sender Mode)
        if (isSenderMode) {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Auto-Descubrimiento de Red",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = Color(0xFFE2E8F0)
                        )
                        Icon(
                            imageVector = Icons.Default.WifiTethering,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    Text(
                        text = "Encuentra automáticamente el teléfono del auto sin ingresar la IP a mano:",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )

                    Button(
                        onClick = {
                            isScanning = true
                            scanStatus = "Buscando Dispositivo B en la red..."
                            scope.launch {
                                val port = targetPort.toIntOrNull() ?: 8888
                                val discovered = DiscoveryEngine.autoDiscover(context, port)
                                isScanning = false
                                if (discovered != null) {
                                    targetIp = discovered.ip
                                    saveConfig()
                                    scanStatus = "✅ ¡Encontrado! IP: ${discovered.ip} vía ${discovered.method} (${discovered.latencyMs} ms)"
                                } else {
                                    scanStatus = "❌ No se encontró receptor. Asegúrate de que el Modo Receptor esté ACTIVO en el otro teléfono."
                                }
                            }
                        },
                        enabled = !isScanning,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Escaneando...")
                        } else {
                            Icon(Icons.Default.Search, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Auto-Detectar y Vincular Dispositivo B")
                        }
                    }

                    scanStatus?.let {
                        Text(
                            text = it,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (it.startsWith("✅")) Color(0xFF00E676) else Color(0xFFF87171)
                        )
                    }
                }
            }
        }

        // Navigation Target Application Selector Card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "App Destino en Android Auto",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFFE2E8F0)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = preferredMap == "maps",
                        onClick = { preferredMap = "maps"; saveConfig() },
                        label = { Text("Maps", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        leadingIcon = if (preferredMap == "maps") {
                            { Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                    FilterChip(
                        selected = preferredMap == "waze",
                        onClick = { preferredMap = "waze"; saveConfig() },
                        label = { Text("Waze", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        leadingIcon = if (preferredMap == "waze") {
                            { Icon(Icons.Default.Navigation, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                    FilterChip(
                        selected = preferredMap == "chooser",
                        onClick = { preferredMap = "chooser"; saveConfig() },
                        label = { Text("Elegir", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        leadingIcon = if (preferredMap == "chooser") {
                            { Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                }
            }
        }

        // IP & Socket Configuration Card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (isSenderMode) "Conexión con Dispositivo B" else "Configuración Socket Local",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFFE2E8F0)
                )

                Text(
                    text = "📡 IP asignada a este teléfono: $localIpAddress",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF38BDF8)
                )

                if (isSenderMode && targetIp.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                when (connectionStatus) {
                                    "CONNECTED" -> Color(0xFF065F46).copy(alpha = 0.4f)
                                    "DISCONNECTED" -> Color(0xFF7F1D1D).copy(alpha = 0.4f)
                                    else -> Color(0xFF78350F).copy(alpha = 0.4f)
                                }
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = when (connectionStatus) {
                                "CONNECTED" -> "🟢 Conectado con Auto (${liveLatencyMs ?: 0} ms)"
                                "DISCONNECTED" -> "🔴 Sin conexión con Auto en $targetIp"
                                else -> "🟡 Verificando enlace..."
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when (connectionStatus) {
                                "CONNECTED" -> Color(0xFFA7F3D0)
                                "DISCONNECTED" -> Color(0xFFFECACA)
                                else -> Color(0xFFFEF3C7)
                            }
                        )
                    }
                }

                if (isSenderMode) {
                    OutlinedTextField(
                        value = targetIp,
                        onValueChange = { targetIp = it; saveConfig() },
                        label = { Text("IP Receptor (Dispositivo B)") },
                        placeholder = { Text("Ej: 192.168.43.2") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = targetPort,
                        onValueChange = { targetPort = it; saveConfig() },
                        label = { Text("Puerto TCP") },
                        isError = !isPortValid,
                        supportingText = if (!isPortValid) {
                            { Text("Puerto inválido (1-65535)") }
                        } else null,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Notificaciones Toast en pantalla", fontSize = 14.sp, color = Color(0xFFCBD5E1))
                    Switch(checked = showToasts, onCheckedChange = { showToasts = it; saveConfig() })
                }
            }
        }

        // Sender Uber Diagnostics & Defaults
        if (isSenderMode) {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF38BDF8))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Ajustes de Uber Driver",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF38BDF8)
                        )
                    }

                    Text(
                        text = "1. En Uber Driver → Cuenta → Configuración de app → Navegación → Elegí Google Maps o Waze.\n" +
                               "2. Si marcaste \"Abrir siempre\" y querés que el dispositivo vuelva a preguntarte qué app usar, restablecé los valores predeterminados de SendUb:",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )

                    Button(
                        onClick = {
                            try {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val intent = Intent(
                                        Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } else {
                                    val intent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                }
                            } catch (_: Exception) {
                                try {
                                    val fallbackIntent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
                                    context.startActivity(fallbackIntent)
                                } catch (_: Exception) {
                                    Toast.makeText(context, "No se pudo abrir ajustes de la aplicación", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Restablecer Selección de Mapa (SendUb)")
                    }

                    HorizontalDivider(color = Color(0xFF334155))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = Color(0xFF00E676))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Captura Automática (Yango Pro / Maps)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF00E676)
                        )
                    }

                    Text(
                        text = "Como Yango Pro abre Google Maps directamente en este teléfono, activá este servicio: SendUb captura la ruta en segundo plano, la envía al Auto y cierra Maps de inmediato para mantenerte en Yango.",
                        fontSize = 12.sp,
                        color = Color(0xFFCBD5E1)
                    )

                    Button(
                        onClick = {
                            try {
                                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                Toast.makeText(context, "No se pudo abrir accesibilidad", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !hasAccessibilityPermission,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF065F46),
                            disabledContainerColor = Color(0xFF1E293B)
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        if (hasAccessibilityPermission) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = Color(0xFF00E676)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "CAPTURA AUTOMÁTICA ACTIVA ✅",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF00E676),
                                fontSize = 13.sp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.AccessibilityNew,
                                contentDescription = null,
                                tint = Color.White
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Activar Captura Automática SendUb ➡️",
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 13.sp
                            )
                        }
                    }

                    HorizontalDivider(color = Color(0xFF334155))

                    Text(
                        text = "Último Intent Interceptado:",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = Color(0xFFE2E8F0)
                    )
                    Text(
                        text = lastIntercepted,
                        fontSize = 11.sp,
                        color = Color(0xFF6EE7B7)
                    )
                }
            }
        }

        // Test Panel
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Pruebas de Conexión",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFFE2E8F0)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            saveConfig()
                            isTesting = true
                            pingStatus = "Probando conexión..."
                            scope.launch {
                                val client = TcpClient(connectTimeoutMs = 1500)
                                val port = targetPort.toIntOrNull() ?: 8888
                                val res = client.ping(targetIp.trim(), port)
                                isTesting = false
                                pingStatus = if (res.isSuccess) "OK: Latencia ${res.getOrNull()} ms" else "Error: ${res.exceptionOrNull()?.message}"
                            }
                        },
                        enabled = !isTesting && targetIp.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                    ) {
                        Text("Ping TCP")
                    }

                    Button(
                        onClick = {
                            saveConfig()
                            scope.launch {
                                val client = TcpClient()
                                val port = targetPort.toIntOrNull() ?: 8888
                                val payload = NavigationPayload(
                                    lat = -34.603738,
                                    lng = -58.381570,
                                    targetApp = preferredMap
                                )
                                val res = client.sendPayload(targetIp.trim(), port, payload)
                                Toast.makeText(
                                    context,
                                    if (res.isSuccess) "Test GPS enviado ($preferredMap)" else "Error: ${res.exceptionOrNull()?.message}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = targetIp.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676))
                    ) {
                        Text("Test GPS", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }

                pingStatus?.let {
                    Text(
                        text = it,
                        fontSize = 12.sp,
                        color = if (it.startsWith("OK")) Color(0xFF00E676) else Color(0xFFF87171)
                    )
                }
            }
        }
    }
}
