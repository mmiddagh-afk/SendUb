package com.sendub.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

@Composable
internal fun PermissionCard(sender: Boolean, advanced: Boolean = false) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val notifications = remember(revision) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val overlay = remember(revision) { Settings.canDrawOverlays(context) }
    val batteryExempt = remember(revision) {
        (context.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)
    }
    val accessibility = remember(revision) { SendUbAccessibilityService.isAccessibilityEnabled(context) }

    fun openSettings(intent: Intent) {
        try { context.startActivity(intent) }
        catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")))
            } catch (_: Exception) {
                Toast.makeText(context, "Abre los ajustes del teléfono manualmente", Toast.LENGTH_LONG).show()
            }
        }
    }

    Section("Permisos · Solo cuando los necesites") {
        if (sender) {
            PermissionItem(
                title = "Accesibilidad",
                subtitle = "Permite capturar destinos de apps de movilidad. Opcional si compartes enlaces con SendUb.",
                isGranted = accessibility,
                grantedBadge = "Habilitado",
                deniedBadge = "Inactivo",
                actionLabel = "Configurar",
                onAction = { openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            )
        } else {
            PermissionItem(
                title = "Notificaciones",
                subtitle = "Requerido para ver avisos en segundo plano y abrir los destinos recibidos.",
                isGranted = notifications,
                grantedBadge = "Permitido",
                deniedBadge = "Bloqueado",
                actionLabel = "Habilitar",
                onAction = {
                    if (Build.VERSION.SDK_INT >= 33 && !notifications) {
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            )
            PermissionItem(
                title = "Superposición",
                subtitle = "Permite intentar abrir el mapa automáticamente al recibir un nuevo destino.",
                isGranted = overlay,
                grantedBadge = "Habilitado",
                deniedBadge = "Inactivo",
                actionLabel = "Configurar",
                onAction = {
                    openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
            )
            if (advanced) {
                PermissionItem(
                    title = "Optimización de batería",
                    subtitle = "Revisa si falla la recepción con la pantalla apagada en reposo prolongado (Doze).",
                    isGranted = batteryExempt,
                    grantedBadge = "Sin optimizar",
                    deniedBadge = "Optimizada",
                    actionLabel = "Revisar",
                    onAction = {
                        openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionItem(
    title: String,
    subtitle: String,
    isGranted: Boolean,
    grantedBadge: String,
    deniedBadge: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = if (isGranted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                    contentColor = if (isGranted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = if (isGranted) grantedBadge else deniedBadge,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (isGranted) {
                    OutlinedButton(onClick = onAction) {
                        Text(actionLabel)
                    }
                } else {
                    Button(onClick = onAction) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}
