package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class ConfigurationCommitPolicyTest {
    @Test fun failedCommitRestoresMemoryEvenWhenCommitMutatesIt() {
        var memory: Map<String, Any?> = mapOf("capture_enabled" to false, "receiver_port" to 8888)
        val original = memory
        val result = ConfigurationCommitPolicy.commit(original,
            write = { memory = mapOf("capture_enabled" to true); false },
            restore = { memory = it; true }, failClosed = { error("Should not fail closed") })
        assertEquals(ConfigurationCommitResult.ROLLED_BACK, result)
        assertEquals(original, memory)
    }
    @Test fun rollbackFailureDisablesCaptureInMemory() {
        var capture = false
        var closed = false
        val result = ConfigurationCommitPolicy.commit(emptyMap(),
            write = { capture = true; false }, restore = { false },
            failClosed = { capture = false; closed = true })
        assertEquals(ConfigurationCommitResult.FAILED_CLOSED, result)
        assertFalse(capture)
        assertTrue(closed)
    }
    @Test fun exceptionRestoresSnapshot() {
        var restored = false
        assertEquals(ConfigurationCommitResult.ROLLED_BACK,
            ConfigurationCommitPolicy.commit(mapOf("is_sender_mode" to false),
                write = { throw IllegalStateException() }, restore = { restored = true; true }, failClosed = {}))
        assertTrue(restored)
    }
    @Test fun successDoesNotRollback() {
        assertEquals(ConfigurationCommitResult.SAVED,
            ConfigurationCommitPolicy.commit(emptyMap(), write = { true },
                restore = { error("Unexpected rollback") }, failClosed = { error("Unexpected fail closed") }))
    }
    @Test fun rollbackExceptionFailsClosed() {
        var closed = false
        assertEquals(ConfigurationCommitResult.FAILED_CLOSED,
            ConfigurationCommitPolicy.commit(emptyMap(), write = { false },
                restore = { throw IllegalStateException() }, failClosed = { closed = true }))
        assertTrue(closed)
    }
}
