package com.sendub.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.regex.Pattern

/**
 * Accessibility Service to automatically intercept explicit navigation launches from Yango Pro & Uber.
 * When Yango launches Google Maps or Waze explicitly on Device A, this service captures the destination,
 * transmits it via TCP socket to Device B (Android Auto), and executes BACK to return immediately to Yango.
 *
 * It only acts when the map app appears shortly after a driver app (armed window), so manual
 * Maps usage on Device A is never hijacked. After one dispatch it disarms until the driver app is seen again.
 */
class SendUbAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SendUbAccessibility"

        /** Max time between the last driver-app event and a map-app event to treat it as driver-launched. */
        private const val ARM_WINDOW_MS = 15_000L

        /** The same destination is not re-sent within this window. */
        private const val DUPLICATE_WINDOW_MS = 60_000L

        private val COORD_PATTERN = Pattern.compile("(-?\\d{1,3}\\.\\d{4,})[,\\s]+(-?\\d{1,3}\\.\\d{4,})")

        private val TARGET_PACKAGES = setOf(
            "com.google.android.apps.maps",
            "com.waze",
            "ru.yandex.yandexnavi",
            "ru.yandex.yandexmaps",
            "ru.dublgis.dgismobile",
            "com.huawei.maps.app"
        )

        /** Driver apps that launch navigation explicitly. Must also be listed in accessibility_service_config.xml. */
        private val DRIVER_PACKAGES = setOf(
            "com.ubercab.driver",
            "ru.yandex.taximeter",
            "com.yandex.taximeter",
            "sinet.startup.inDriver"
        )

        private val BLOCKED_WORDS = setOf(
            "iniciar", "start", "pasos", "steps", "buscar", "search", "guardar", "compartir", "share",
            "cancelar", "cerrar", "navegar", "buscar aquí", "buscar aqui", "search here",
            "tu ubicación", "tu ubicacion", "your location"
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

    /** elapsedRealtime of the last event from a driver app; 0 = disarmed. */
    private var lastDriverAppSeenAt = 0L
    private var lastSentDestination: String? = null
    private var lastSentAt = 0L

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
        val now = SystemClock.elapsedRealtime()

        // 1. Driver app activity arms the capture window
        if (packageName in DRIVER_PACKAGES) {
            lastDriverAppSeenAt = now
            return
        }

        if (packageName !in TARGET_PACKAGES) {
            return
        }

        // 2. Only act if the map app was opened right after a driver app (never hijack manual Maps usage)
        if (lastDriverAppSeenAt == 0L || now - lastDriverAppSeenAt > ARM_WINDOW_MS) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        val extractedDestination = findDestinationInHierarchy(rootNode)
        rootNode.recycle()

        if (extractedDestination.isNullOrBlank()) {
            return
        }

        // 3. De-duplicate the same destination
        if (extractedDestination == lastSentDestination && now - lastSentAt < DUPLICATE_WINDOW_MS) {
            return
        }

        // 4. Disarm until the driver app is seen again
        lastDriverAppSeenAt = 0L
        lastSentDestination = extractedDestination
        lastSentAt = now
        Log.d(TAG, "Destino capturado de $packageName: $extractedDestination")

        val payload = IntentParserHelper.parseRawString(extractedDestination)
            ?: NavigationPayload(query = extractedDestination)

        SenderDispatcher.dispatch(this, payload) { result ->
            if (result.isSuccess) {
                serviceScope.launch {
                    // Verify active window is still the navigation app before pressing back
                    delay(400)
                    val currentRoot = rootInActiveWindow
                    val currentPkg = currentRoot?.packageName?.toString()
                    currentRoot?.recycle()

                    if (currentPkg in TARGET_PACKAGES) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }
            }
        }
    }

    private fun findDestinationInHierarchy(node: AccessibilityNodeInfo, depth: Int = 0): String? {
        if (depth > 14) return null

        // When an editable field is empty, node.text returns the HINT ("Buscar aquí") on API 26+
        val isHint = node.isShowingHintText
        val text = if (isHint) null else node.text?.toString()?.trim()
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
        if (s.lowercase().trim() in BLOCKED_WORDS) return false
        return true
    }

    override fun onInterrupt() { }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceActiveFlow.value = false
        serviceScope.cancel()
    }
}
