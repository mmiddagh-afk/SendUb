package com.sendub.app

data class DestinationField(val viewId: String?, val text: String?, val hint: Boolean = false)

/** Conservative heuristics: IDs are destination-specific; no arbitrary editable/source/coordinate fallback.
 * Real Uber/Yango/InDrive/map accessibility trees have not been verified on a device.
 */
class DestinationCapturePolicy {
    companion object {
        val MAP_PACKAGES = setOf("com.google.android.apps.maps", "com.waze", "ru.yandex.yandexnavi", "ru.yandex.yandexmaps", "ru.dublgis.dgismobile", "com.huawei.maps.app")
        val DRIVER_PACKAGES = setOf("com.ubercab.driver", "ru.yandex.taximeter", "com.yandex.taximeter", "sinet.startup.inDriver")
        private val destinationIds = setOf("destination", "destination_text", "destination_input", "destination_address", "destination_edit_text", "route_destination", "route_destination_text", "end_point", "finish_address")
        fun extract(packageName: String, fields: List<DestinationField>): NavigationPayload? {
            if (packageName !in MAP_PACKAGES) return null
            val candidates = fields.filter { !it.hint && it.viewId?.substringAfterLast('/') in destinationIds }
                .mapNotNull { it.text?.trim()?.takeIf { s -> s.length in 3..NavigationPayload.MAX_QUERY_LENGTH } }
                .distinct()
            if (candidates.size != 1) return null
            val text = candidates.single()
            if (text.lowercase() in setOf("destination", "destino", "your location", "tu ubicación", "search", "buscar")) return null
            val payload = IntentParserHelper.parseRawString(text)
                ?: NavigationPayload(query = text).takeUnless { Regex("^-?[\\d.]+\\s*,").containsMatchIn(text) }
            return payload?.takeIf { it.isValid() }
        }
    }
    private var armedAt: Long? = null
    private var candidate: NavigationPayload? = null
    private var candidateAt = 0L
    private val pending = mutableSetOf<NavigationPayload>()
    private val success = linkedMapOf<NavigationPayload, Long>()
    private fun key(payload: NavigationPayload) = payload.copy(rawUri = null, targetApp = NavigationPayload.normalizeTarget(payload.targetApp))
    fun onPackage(pkg: String, sender: Boolean, enabled: Boolean, now: Long) {
        if (!sender || !enabled || pkg !in MAP_PACKAGES && pkg !in DRIVER_PACKAGES) resetWindow()
        else if (pkg in DRIVER_PACKAGES) { armedAt = now; candidate = null }
    }
    fun isArmed(pkg: String, now: Long) = pkg in MAP_PACKAGES && armedAt?.let { now - it in 0..15000 } == true
    fun resetWindow() { armedAt = null; candidate = null }
    fun clearCandidate() { candidate = null }
    fun stable(payload: NavigationPayload, now: Long): Boolean {
        val value = key(payload)
        if (candidate != value) { candidate = value; candidateAt = now; return false }
        return now - candidateAt >= 500
    }
    @Synchronized fun begin(payload: NavigationPayload, now: Long): Boolean {
        val value = key(payload)
        success.entries.removeAll { now - it.value >= 60000 }
        if (value in pending || value in success || pending.size >= 8) return false
        pending.add(value); return true
    }
    @Synchronized fun complete(payload: NavigationPayload, delivered: Boolean, now: Long) {
        val value = key(payload)
        pending.remove(value)
        if (delivered) {
            success[value] = now
            while (success.size > 64) success.remove(success.keys.first())
        }
    }
}
