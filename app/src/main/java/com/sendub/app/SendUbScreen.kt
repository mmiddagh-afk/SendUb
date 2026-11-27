package com.sendub.app

import android.content.Context
import android.widget.Toast
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun StatusSummaryCard(
    sender: Boolean,
    fingerprint: String?,
    busy: Boolean,
    heartbeat: String,
    running: Boolean,
    receiverStatus: String,
    error: String?
) {
    val isAuthed = heartbeat.contains("autenticado", ignoreCase = true)
    val isUnavailable = heartbeat.contains("no disponible", ignoreCase = true) || error != null

    val containerColor: androidx.compose.ui.graphics.Color
    val contentColor: androidx.compose.ui.graphics.Color
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    val iconTint: androidx.compose.ui.graphics.Color
    val title: String
    val subtitle: String
    val showProgress: Boolean

    if (sender) {
        when {
            fingerprint == null -> {
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                icon = Icons.Default.Info
                iconTint = MaterialTheme.colorScheme.tertiary
                title = "Emparejamiento pendiente"
                subtitle = "Empareja este teléfono con el receptor B para comenzar."
                showProgress = false
            }
            busy -> {
                containerColor = MaterialTheme.colorScheme.secondaryContainer
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                icon = Icons.Default.Refresh
                iconTint = MaterialTheme.colorScheme.secondary
                title = "Buscando receptor…"
                subtitle = "Localizando y autenticando B en la red…"
                showProgress = true
            }
            isAuthed -> {
                containerColor = MaterialTheme.colorScheme.primaryContainer
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                icon = Icons.Default.CheckCircle
                iconTint = MaterialTheme.colorScheme.primary
                title = "Listo para enviar"
                subtitle = heartbeat
                showProgress = false
            }
            isUnavailable -> {
                containerColor = MaterialTheme.colorScheme.errorContainer
                contentColor = MaterialTheme.colorScheme.onErrorContainer
                icon = Icons.Default.Warning
                iconTint = MaterialTheme.colorScheme.error
                title = "Receptor no disponible"
                subtitle = "Verifica que el receptor B esté activo y en la misma red Wi-Fi."
                showProgress = false
            }
            else -> {
                containerColor = MaterialTheme.colorScheme.surfaceVariant
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                icon = Icons.Default.Refresh
                iconTint = MaterialTheme.colorScheme.onSurfaceVariant
                title = "Comprobando conexión…"
                subtitle = heartbeat
                showProgress = false
            }
        }
    } else {
        if (running) {
            containerColor = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            icon = Icons.Default.CheckCircle
            iconTint = MaterialTheme.colorScheme.primary
            title = "Receptor listo · Esperando destinos"
            subtitle = receiverStatus.ifEmpty { "Servicio activo en segundo plano" }
            showProgress = false
        } else {
            containerColor = MaterialTheme.colorScheme.surfaceVariant
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            icon = Icons.Default.Info
            iconTint = MaterialTheme.colorScheme.onSurfaceVariant
            title = "Receptor inactivo"
            subtitle = "Pulsa Preparar receptor para iniciar el servicio."
            showProgress = false
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (showProgress) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = iconTint,
                    strokeWidth = 2.5.dp
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(28.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

@Composable
fun SendUbAppScreen() {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { context.getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE) }
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val running by ReceiverService.isServiceRunningFlow.collectAsStateWithLifecycle()
    val receiverStatus by ReceiverService.statusFlow.collectAsStateWithLifecycle()
    val deliveryStatus by SenderDispatcher.statusFlow.collectAsStateWithLifecycle()
    var sender by rememberSaveable { mutableStateOf(prefs.getBoolean("is_sender_mode", true)) }
    var ip by rememberSaveable { mutableStateOf(prefs.getString("receiver_ip", "") ?: "") }
    var port by rememberSaveable { mutableStateOf(prefs.getInt("receiver_port", 8888).toString()) }
    var map by rememberSaveable { mutableStateOf(prefs.getString("preferred_map", "chooser") ?: "chooser") }
    var capture by rememberSaveable { mutableStateOf(prefs.getBoolean("capture_enabled", false)) }
    var fingerprint by remember { mutableStateOf(PairingStore.fingerprint(context)) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var heartbeat by remember { mutableStateOf("Sin comprobar") }
    var localIp by remember { mutableStateOf(NetworkUtils.getLocalIpAddress() ?: "No disponible") }
    var diagnostic by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var setupStatus by remember { mutableStateOf("") }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (!allowed) setupStatus = "Receptor preparado. Activa notificaciones para poder abrir los destinos desde el aviso."
    }

    fun saveConfiguration(edit: (android.content.SharedPreferences.Editor) -> Unit): Boolean {
        val result = ConfigurationStore.safeConfigCommit(context, edit)
        if (result == ConfigurationCommitResult.SAVED) { error = null; return true }
        if (result == ConfigurationCommitResult.FAILED_CLOSED) {
            sender = true; capture = false; ip = ""; revision++
            error = "Fallo de almacenamiento. Captura desactivada y receptor detenido por seguridad. Reconfigura y aplica antes de continuar."
        } else error = "No se pudo guardar. Se restauró la configuración anterior."
        return false
    }

    fun restartIfNeeded(changed: Boolean) {
        when (ConfigurationPolicy.receiverAction(sender, running, changed)) {
            ReceiverAction.STOP -> ReceiverService.stopService(context)
            ReceiverAction.RESTART -> ReceiverService.startService(context)
            ReceiverAction.NONE -> Unit
        }
    }

    fun connectReceiver() {
        if (busy || !sender) return
        val identity = PairingStore.storageIdentity(context)
        val key = PairingStore.key(context)
        if (identity == null || key == null) { error = "Importa el código de B primero."; return }
        SenderDispatcher.cancelPending(context)
        val epoch = SenderDispatcher.currentEpoch()
        val appliedPort = prefs.getInt("receiver_port", 8888)
        busy = true; error = null; setupStatus = "Buscando y autenticando B…"
        scope.launch {
            fun current() = sender && prefs.getBoolean("is_sender_mode", true) &&
                SenderDispatcher.currentEpoch() == epoch && PairingStore.storageIdentity(context) == identity
            try {
                val connected = QuickSetupPolicy.connect(
                    discover = { DiscoveryEngine.autoDiscover(context, appliedPort)?.let {
                        ValidatedConfiguration(it.ip, it.port)
                    } },
                    verify = { TcpClient(pairingKey = key).ping(it.ip, it.port).isSuccess },
                    current = ::current,
                    save = { config ->
                        val saved = saveConfiguration { it.putString("receiver_ip", config.ip).putInt("receiver_port", config.port) }
                        if (saved) { ip = config.ip; port = config.port.toString(); revision++ }
                        saved
                    })
                if (current()) {
                    if (connected) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        setupStatus = "Conectado a B. IP y puerto guardados automáticamente."
                    } else {
                        setupStatus = "No se pudo conectar con B."
                    }
                    if (!connected && error == null) error = "Prepara B y conecta ambos teléfonos a la misma red. Puedes reintentar o configurar la IP en Ajustes avanzados."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) { error = "No se pudo completar la conexión. Reintenta."; setupStatus = "Conexión no completada" }
            } finally {
                if (!current() && setupStatus == "Buscando y autenticando B…") {
                    setupStatus = "Conexión cancelada. Pulsa Conectar con B para reintentar."
                }
                busy = false
            }
        }
    }

    fun pairingChanged() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        SenderDispatcher.cancelPending(context)
        setupStatus = ""
        fingerprint = PairingStore.fingerprint(context)
        restartIfNeeded(true)
        revision++
        if (sender && fingerprint != null) connectReceiver()
    }

    fun prepareReceiver(): Boolean {
        if (sender) return false
        if (ConfigurationPolicy.validate(false, "", prefs.getInt("receiver_port", 8888).toString()) == null) {
            error = "Revisa el puerto en Ajustes avanzados."; return false
        }
        try {
            QuickSetupPolicy.ensurePairing(
                read = { PairingStore.readPrivate(context, "pairing") },
                generate = { PairingStore.generate(context) },
                valid = { PairingStore.decodeCode(it) != null })
            fingerprint = PairingStore.fingerprint(context)
            error = null; setupStatus = "Muestra el QR o copia el código para A."
            ReceiverService.startService(context)
            if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            return true
        } catch (_: Exception) {
            error = "No se pudo preparar B de forma segura. No se reemplazó el código existente. Revisa Ajustes avanzados."
            return false
        }
    }

    LaunchedEffect(owner, sender, revision) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                localIp = NetworkUtils.getLocalIpAddress() ?: "No disponible"
                val config = ConfigurationPolicy.validate(true,
                    prefs.getString("receiver_ip", "") ?: "", prefs.getInt("receiver_port", 8888).toString())
                val key = PairingStore.key(context)
                heartbeat = if (!sender || key == null || config == null) "Sin comprobar"
                else {
                    val result = TcpClient(pairingKey = key).ping(config.ip, config.port)
                    if (result.isSuccess) "Receptor autenticado · ${result.getOrNull()} ms" else "Receptor no disponible"
                }
                delay(6000)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // App header
        Text("SendUb", style = MaterialTheme.typography.headlineLarge)
        Text("Destinos entre tus dos teléfonos", style = MaterialTheme.typography.bodyLarge)

        // 1. Top status summary card
        StatusSummaryCard(
            sender = sender,
            fingerprint = fingerprint,
            busy = busy,
            heartbeat = heartbeat,
            running = running,
            receiverStatus = receiverStatus,
            error = error
        )

        // 2. Role Selector
        RoleCard(sender) { next ->
            if (next != sender) {
                SenderDispatcher.cancelPending(context)
                setupStatus = ""
                ReceiverService.stopService(context)
                if (saveConfiguration { it.putBoolean("is_sender_mode", next) }) {
                    sender = next
                    revision++
                }
            }
        }

        // 3. Error container card
        AnimatedVisibility(
            visible = error != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            error?.let { errText ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Error",
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { error = null }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Descartar",
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }

        // 4. Setup status feedback
        if (setupStatus.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = setupStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 5. Pairing Card
        PairingCard(sender, fingerprint, advanced, busy, ::prepareReceiver, ::pairingChanged)

        // 6. Prominent "Conectar con B" button for Sender
        if (sender && fingerprint != null) {
            val isAuthed = heartbeat.contains("autenticado", ignoreCase = true)
            if (!isAuthed) {
                Button(
                    onClick = ::connectReceiver,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    enabled = !busy
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Conectando con B…")
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Conectar con B", style = MaterialTheme.typography.titleMedium)
                    }
                }
            } else {
                OutlinedButton(
                    onClick = ::connectReceiver,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Verificando…")
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Reconectar con B")
                    }
                }
            }
        }

        // 7. Delivery / Receiver primary actions
        Section(if (sender) "Entrega" else "Estado del receptor") {
            if (sender) {
                Text(heartbeat)
                if (deliveryStatus.isNotEmpty()) {
                    Text(deliveryStatus)
                }
                Text(
                    "ACK confirma recepción durable en B, no conexión a Android Auto ni inicio de navegación.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Touch-friendly Captura habilitada row
                OutlinedCard(
                    onClick = {
                        val next = !capture
                        if (saveConfiguration { editor -> editor.putBoolean("capture_enabled", next) }) {
                            capture = next
                            if (!next) SenderDispatcher.cancelPending(context)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = if (capture) "Captura habilitada" else "Captura pausada",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (capture) "Captura destinos automáticamente desde apps compatibles y enlaces compartidos"
                                else "La captura de destinos está pausada",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = capture,
                            onCheckedChange = { next ->
                                if (saveConfiguration { editor -> editor.putBoolean("capture_enabled", next) }) {
                                    capture = next
                                    if (!next) SenderDispatcher.cancelPending(context)
                                }
                            }
                        )
                    }
                }

                if (advanced) {
                    OutlinedButton(
                        onClick = { SenderDispatcher.retryLast(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reenviar último fallo")
                    }
                    OutlinedButton(
                        onClick = {
                            SenderDispatcher.dispatch(
                                context,
                                NavigationPayload(
                                    lat = -16.5,
                                    lng = -68.15,
                                    targetApp = prefs.getString("preferred_map", "chooser") ?: "chooser"
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = fingerprint != null && capture
                    ) {
                        Text("Enviar destino de prueba")
                    }
                }
            } else {
                Text(receiverStatus)

                // Prominent Primary Action: Abrir último destino
                Button(
                    onClick = { ReceiverService.openLatest(context) },
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) {
                    Icon(Icons.Default.Navigation, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Abrir último destino", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    "También puedes abrir aquí el destino guardado si las notificaciones están bloqueadas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Direct preferred map selector
                Text("Mapa de destino preferido", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "maps" to "Google Maps",
                        "waze" to "Waze",
                        "chooser" to "Elegir al abrir"
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = map == id,
                            onClick = {
                                map = id
                                saveConfiguration { it.putString("preferred_map", id) }
                            },
                            label = { Text(label) }
                        )
                    }
                }

                if (advanced && running) {
                    OutlinedButton(
                        onClick = { ReceiverService.stopService(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Detener receptor")
                    }
                }
            }
        }

        // 8. Permissions Card
        PermissionCard(sender, advanced)

        // 9. Collapsible Advanced Settings Section at the bottom
        OutlinedCard(
            onClick = { advanced = !advanced },
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Ajustes avanzados",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (advanced) "Ocultar opciones avanzadas" else "IP manual, puertos y diagnóstico",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (advanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (advanced) "Ocultar" else "Mostrar"
                )
            }
        }

        AnimatedVisibility(
            visible = advanced,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ConnectionCard(
                    sender = sender,
                    ip = ip,
                    port = port,
                    map = map,
                    localIp = localIp,
                    error = null,
                    onIp = { ip = it },
                    onPort = { port = it },
                    onMap = { map = it },
                    onApply = {
                        val config = ConfigurationPolicy.validate(sender, ip, port)
                        if (config == null) {
                            error = "Escribe una IPv4 válida y un puerto entre 1 y 65535. No se guardó ningún cambio."
                        } else {
                            val changed = config.port != prefs.getInt("receiver_port", 8888)
                            SenderDispatcher.cancelPending(context)
                            val saved = saveConfiguration {
                                it.putString("receiver_ip", config.ip)
                                    .putInt("receiver_port", config.port)
                                    .putString("preferred_map", map)
                            }
                            if (saved) {
                                restartIfNeeded(changed)
                                revision++
                            }
                        }
                    },
                    onDiscover = ::connectReceiver,
                    busy = busy
                )

                if (sender) {
                    val hasWaze = remember { NavigationIntents.isPackageInstalled(context, "com.waze") }
                    MapDefaultsResetCard(
                        onOpenSendUbSettings = {
                            if (!NavigationIntents.openAppDefaultsSettings(context, context.packageName)) {
                                Toast.makeText(context, "No se pudieron abrir los ajustes de SendUb", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenMapsSettings = {
                            if (!NavigationIntents.openAppDefaultsSettings(context, "com.google.android.apps.maps")) {
                                Toast.makeText(context, "No se pudieron abrir los ajustes de Google Maps", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenWazeSettings = if (hasWaze) {
                            {
                                if (!NavigationIntents.openAppDefaultsSettings(context, "com.waze")) {
                                    Toast.makeText(context, "No se pudieron abrir los ajustes de Waze", Toast.LENGTH_SHORT).show()
                                }
                            }
                        } else null
                    )
                }

                Section("Diagnóstico opcional") {
                    TextButton(onClick = { diagnostic = !diagnostic }) {
                        Text(if (diagnostic) "Ocultar" else "Mostrar estado mínimo")
                    }
                    if (diagnostic) {
                        Text("Rol: ${if (sender) "Emisor" else "Receptor"} · Emparejado: ${fingerprint != null}")
                        Text("Servicio receptor: ${if (running) "activo" else "detenido"}")
                        Text("No se muestran coordenadas, enlaces ni códigos privados en el diagnóstico.")
                    }
                }
            }
        }
    }
}
