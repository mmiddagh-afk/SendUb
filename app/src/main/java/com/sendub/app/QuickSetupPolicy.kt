package com.sendub.app

/** Keeps guided setup independent of Android UI and persistence implementations. */
object QuickSetupPolicy {
    fun ensurePairing(
        read: () -> String?,
        generate: () -> String,
        valid: (String) -> Boolean
    ): String {
        // Do not reinterpret a failed read or invalid existing key as an absent key.
        val pairing = read() ?: generate()
        check(valid(pairing)) { "Invalid pairing code" }
        return pairing
    }

    suspend fun connect(
        discover: suspend () -> ValidatedConfiguration?,
        verify: suspend (ValidatedConfiguration) -> Boolean,
        current: () -> Boolean,
        save: (ValidatedConfiguration) -> Boolean
    ): Boolean {
        if (!current()) return false
        val discovered = discover() ?: return false
        if (!current()) return false
        val endpoint = ConfigurationPolicy.validate(true, discovered.ip, discovered.port.toString())
            ?: return false
        if (!verify(endpoint)) return false
        if (!current()) return false
        return save(endpoint)
    }
}
