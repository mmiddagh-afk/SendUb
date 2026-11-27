package com.sendub.app

import org.json.JSONArray
import org.json.JSONObject

data class IncomingDelivery(
    val id: String,
    val payload: NavigationPayload,
    val acceptedAt: Long,
    val claimed: Boolean = false
)

/** Durable bounded inbox. write must commit atomically before returning true. */
class DeliveryInbox(
    private val read: () -> String?,
    private val write: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxPending: Int = 10,
    private val maxHistory: Int = 512
) {
    companion object {
        const val RETENTION_MS = 24 * 60 * 60 * 1000L
        // All instances share this lock: notification Activity and Service access the same store.
        private val storageLock = Any()
    }

    fun accept(id: String, payload: NavigationPayload): Boolean = synchronized(storageLock) {
        if (id.isBlank() || id.length > 128 || !payload.isValid()) return@synchronized false
        val clean = payload.copy(rawUri = null)
        val entries = load()
        entries.firstOrNull { it.id == id }?.let { return@synchronized it.payload == clean }
        if (entries.count { !it.claimed } >= maxPending || entries.size >= maxHistory) return@synchronized false
        save(entries + IncomingDelivery(id, clean, clock()))
    }

    fun pending(): List<IncomingDelivery> = synchronized(storageLock) { load().filter { !it.claimed } }
    fun find(id: String): IncomingDelivery? = synchronized(storageLock) { load().firstOrNull { it.id == id } }
    fun latest(): IncomingDelivery? = synchronized(storageLock) { load().lastOrNull() }

    /** User gestures may reopen an already claimed record; failed persistence is never opening. */
    fun manualOpen(id: String): NavigationPayload? = synchronized(storageLock) {
        val entries = load()
        val item = entries.firstOrNull { it.id == id } ?: return@synchronized null
        if (item.claimed || save(entries.map { if (it.id == id) it.copy(claimed = true) else it })) item.payload else null
    }

    fun pruneExpired() { synchronized(storageLock) { load() } }

    /** Claim BEFORE the side effect; recovery offers a user action, never another automatic launch. */
    fun claim(id: String): NavigationPayload? = synchronized(storageLock) {
        val entries = load()
        val item = entries.firstOrNull { it.id == id && !it.claimed } ?: return@synchronized null
        if (!save(entries.map { if (it.id == id) it.copy(claimed = true) else it })) return@synchronized null
        item.payload
    }

    private fun load(): List<IncomingDelivery> {
        val raw = read() ?: return emptyList()
        try {
            val array = JSONObject(raw).getJSONArray("entries")
            require(array.length() <= maxHistory)
            val now = clock()
            val entries = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val payload = NavigationPayload.fromJson(item.getJSONObject("payload").toString())
                    ?: throw IllegalArgumentException("Invalid stored payload")
                require(payload.isValid())
                IncomingDelivery(item.getString("id"), payload.copy(rawUri = null),
                    item.getLong("acceptedAt"), item.getBoolean("claimed"))
            // Clock rollback must not erase dedup history and re-enable old deliveries.
            }
            val retained = entries.filter { it.acceptedAt >= now || now - it.acceptedAt <= RETENTION_MS }
            if (retained.size != entries.size) check(save(retained)) { "No se pudo purgar destinos vencidos" }
            return retained
        } catch (e: Exception) {
            throw IllegalStateException("No se puede leer la cola de recepción", e)
        }
    }

    private fun save(entries: List<IncomingDelivery>): Boolean {
        val array = JSONArray()
        entries.forEach {
            array.put(JSONObject().put("id", it.id).put("payload", JSONObject(it.payload.toJson()))
                .put("acceptedAt", it.acceptedAt).put("claimed", it.claimed))
        }
        return write(JSONObject().put("entries", array).toString())
    }
}
