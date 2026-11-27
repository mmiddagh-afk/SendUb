package com.sendub.app

import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun PairingCard(
    sender: Boolean,
    fingerprint: String?,
    advanced: Boolean,
    busy: Boolean,
    onPrepare: () -> Boolean,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    // Secrets deliberately not Saveable: they must not enter saved-instance-state.
    var code by remember(sender) { mutableStateOf("") }
    var exported by remember(sender) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmGenerate by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun copyCode(secret: String) {
        try {
            val clip = ClipData.newPlainText("Código privado de SendUb", secret)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT <= 32) Toast.makeText(context, "Código copiado", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            error = "No se pudo copiar el código."
        }
    }

    fun importPairing(value: String) {
        if (PairingStore.importCode(context, value)) {
            code = ""
            error = null
            onChanged()
        } else {
            error = "Código inválido o fallo de almacenamiento. Revisa la identidad y vuelve a emparejar si es necesario."
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { importPairing(it) }
    }

    Section(
        title = "2 · Emparejamiento privado",
        subtitle = if (sender) "Vincula este teléfono con el receptor del auto" else "Genera o comparte la identidad del receptor"
    ) {
        // Paired state indicator
        if (fingerprint != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Emparejado · Identidad activa",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = fingerprint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                    if (!sender || advanced) {
                        IconButton(
                            onClick = { exported = PairingStore.exportCode(context) }
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCode,
                                contentDescription = "Mostrar QR y código privado",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        } else {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LinkOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                    Column {
                        Text(
                            text = "Sin emparejar",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (sender) "Prepara B primero para escanear su QR o pegar su código."
                                   else "Prepara el receptor para generar y mostrar el código QR.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                        )
                    }
                }
            }
        }

        Text(
            text = if (sender) "Prepara B primero. Escanea su QR o pega su código: buscaremos y guardaremos la conexión automáticamente."
                   else "Prepara el receptor y muestra su QR a A. Si ya estás emparejado conservaremos tu código.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!sender) {
            Button(
                onClick = { if (onPrepare()) exported = PairingStore.exportCode(context) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy
            ) {
                Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Preparar receptor")
            }
        }

        if (fingerprint != null && (!sender || advanced)) {
            OutlinedButton(
                onClick = { exported = PairingStore.exportCode(context) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Mostrar QR y código privado")
            }
        }

        if (sender) {
            Button(
                onClick = {
                    scanner.launch(
                        ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("Escanea el QR privado de SendUb B")
                            .setBeepEnabled(false)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Escanear QR de B")
            }

            OutlinedButton(
                onClick = {
                    try {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val value = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                        if (value == null) error = "Copia primero el código de B."
                        else importPairing(value.trim())
                    } catch (_: Exception) {
                        error = "No se pudo leer el portapapeles."
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pegar código y conectar")
            }
        }

        if (advanced) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = "Gestión avanzada de identidad",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            if (!sender) {
                OutlinedButton(
                    onClick = { confirmGenerate = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Generar nuevo emparejamiento")
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Código privado") },
                placeholder = { Text("Pega o escribe el código") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Button(
                onClick = { importPairing(code) },
                modifier = Modifier.fillMaxWidth(),
                enabled = code.isNotBlank() && !busy
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Importar código")
            }
            OutlinedButton(
                onClick = { confirmClear = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Borrar emparejamiento y datos pendientes")
            }
        }

        error?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    if (confirmGenerate) {
        AlertDialog(
            onDismissRequest = { confirmGenerate = false },
            title = { Text("¿Crear nueva identidad?") },
            text = { Text("El otro teléfono dejará de estar emparejado hasta que importe este nuevo código.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmGenerate = false
                    try {
                        PairingStore.generate(context)
                        error = null
                        onChanged()
                    } catch (_: Exception) {
                        error = "No se pudo guardar el emparejamiento de forma segura."
                    }
                }) {
                    Text("Generar")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmGenerate = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("¿Borrar el emparejamiento?") },
            text = { Text("Se detendrá el receptor y se borrarán el código privado y los destinos pendientes de SendUb. La configuración de rol, IP y puerto se conserva. Tendrás que emparejar los teléfonos nuevamente.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    try {
                        ReceiverService.stopService(context)
                        SenderDispatcher.cancelPending(context)
                        PairingStore.clear(context)
                        code = ""
                        exported = null
                        error = null
                        onChanged()
                    } catch (_: Exception) {
                        code = ""
                        exported = null
                        error = "No se pudo confirmar el borrado seguro. El receptor se detuvo; vuelve a intentar borrar el emparejamiento."
                    }
                }) {
                    Text("Borrar")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    exported?.let { secret ->
        val bitmap = remember(secret) {
            val size = 512
            val matrix = QRCodeWriter().encode(secret, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size)
            val black = android.graphics.Color.BLACK
            val white = android.graphics.Color.WHITE
            for (y in 0 until size) {
                val offset = y * size
                for (x in 0 until size) {
                    pixels[offset + x] = if (matrix[x, y]) black else white
                }
            }
            Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        AlertDialog(
            onDismissRequest = { exported = null },
            title = { Text("Código privado · Solo para A") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                    ) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "QR secreto de emparejamiento",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Text(
                        text = secret,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "No lo compartas ni hagas capturas. No se copia automáticamente.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { copyCode(secret) }) {
                    Text("Copiar código")
                }
            },
            dismissButton = {
                TextButton(onClick = { exported = null }) {
                    Text("Cerrar")
                }
            }
        )
    }
}
