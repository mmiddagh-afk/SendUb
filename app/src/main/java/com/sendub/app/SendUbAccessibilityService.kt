package com.sendub.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.regex.Pattern

/**
 * Accessibility Service to automatically intercept explicit navigation launches from Yango Pro & Uber.
 * When Yango launches Google Maps or Waze explicitly on Device A, this service captures the destination,
 * transmits it via TCP socket to Device B (Android Auto), and executes BACK to return immediately to Yango.
 */
class SendUbAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SendUbAccessibility"
        private const val DEBOUNCE_MS = 2500L
        private val COORD_PATTERN = Pattern.compile("(-?\\d{1,3}\\.\\d{4,})[,\\s]+(-?\\d{1,3}\\.\\d{4,})")

        private val TARGET_PACKAGES = setOf(
            "com.google.android.apps.maps",
            "com.waze",
            "ru.yandex.yandexnavi",
            "ru.yandex.yandexmaps",
            "ru.dublgis.dgismobile",
            "com.huawei.maps.app"
        )

        private val _isServiceActiveFlow = MutableStateFlow(false)
        val isServiceActiveFlow: StateFlow<Boolean> = _isServiceActiveFlow.asStateFlow()

        fun isAccessibilityEnabled(context: Context): Boolean {
            val expectedServiceName = "${context.packageName}/${SendUbAccessibilityService::class.java.canonicalName}"
            val expectedSimpleName = "${context.packageName}/${SendUbAccessibilityService::class.java.name}"
            val enabledServicesSetting = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val colonSplitter = TextUtils.SimpleStringSplitter(':')
            colonSplitter.setString(enabledServicesSetting)

            while (colonSplitter.hasNext()) {
                val component = colonSplitter.next()
                if (component.equals(expectedServiceName, ignoreCase = true) ||
                    component.equals(expectedSimpleName, ignoreCase = true) ||
                    component.contains(SendUbAccessibilityService::class.java.simpleName)) {
                    return true
                }
            }
            return false
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var lastInterceptTime = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isServiceActiveFlow.value = true
        Log.d(TAG, "SendUbAccessibilityService conectado y activo")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isServiceActiveFlow.value = false
        Log.d(TAG, "SendUbAccessibilityService desconectado")
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return

        if (packageName !in TARGET_PACKAGES) {
            return
        }

        val currentTime = System.currentTimeMillis()
        if (currentTime - lastInterceptTime < DEBOUNCE_MS) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        val extractedDestination = findDestinationInHierarchy(rootNode)
        rootNode.recycle()

        if (extractedDestination.isNullOrBlank()) {
            return
        }

        lastInterceptTime = currentTime
        Log.d(TAG, "Destino capturado de $packageName: $extractedDestination")

        val prefs = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        var receiverIp = prefs.getString("receiver_ip", "")?.trim() ?: ""
        if (receiverIp.isBlank()) {
            receiverIp = NetworkUtils.getGatewayIp(this) ?: "192.168.43.1"
        }
        val receiverPort = prefs.getInt("receiver_port", 8888)
        val showToasts = prefs.getBoolean("show_toasts", true)

        // Parse extracted string
        val payload = IntentParserHelper.parseRawString(extractedDestination)
            ?: NavigationPayload(query = extractedDestination)

        serviceScope.launch {
            val client = TcpClient(connectTimeoutMs = 1200, readTimeoutMs = 1200)
            val res = client.sendPayloadWithRetry(receiverIp, receiverPort, payload, maxRetries = 2)

            if (res.isSuccess) {
                if (showToasts) {
                    Toast.makeText(
                        applicationContext,
                        "🚀 Ruta enviada al Auto ($extractedDestination)",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                // Verify active window is still the navigation app before pressing back
                delay(400)
                val currentRoot = rootInActiveWindow
                val currentPkg = currentRoot?.packageName?.toString()
                currentRoot?.recycle()

                if (currentPkg in TARGET_PACKAGES) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            } else {
                if (showToasts) {
                    Toast.makeText(
                        applicationContext,
                        "❌ Error enviando ruta al Auto: ${res.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun findDestinationInHierarchy(node: AccessibilityNodeInfo, depth: Int = 0): String? {
        if (depth > 14) return null

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()

        // 1. Check coordinates in text or description
        if (!text.isNullOrBlank()) {
            val matcher = COORD_PATTERN.matcher(text)
            if (matcher.find()) return text
        }
        if (!desc.isNullOrBlank()) {
            val matcher = COORD_PATTERN.matcher(desc)
            if (matcher.find()) return desc
        }

        // 2. Check search box / destination edit texts
        if (node.isEditable && !text.isNullOrBlank() && isValidCandidate(text)) {
            return text
        }

        // 3. Recurse children
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findDestinationInHierarchy(child, depth + 1)
            child.recycle()
            if (found != null) return found
        }

        return null
    }

    private fun isValidCandidate(s: String): Boolean {
        if (s.length < 3) return false
        val lower = s.lowercase()
        if (lower in listOf("iniciar", "start", "pasos", "steps", "buscar", "search", "guardar", "compartir", "share", "cancelar", "cerrar", "navegar")) {
            return false
        }
        return true
    }

    override fun onInterrupt() { }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceActiveFlow.value = false
        serviceScope.cancel()
    }
}
