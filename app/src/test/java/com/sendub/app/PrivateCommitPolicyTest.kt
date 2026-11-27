package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class PrivateCommitPolicyTest {
    @Test fun failedCommitMutatingMemoryIsRestoredAndNeverAcknowledged() {
        var memory = mapOf("inbox" to "old")
        var calls = 0
        val policy = PrivateCommitPolicy()
        val success = policy.commit(memory,mapOf("inbox" to "not-durable")) {
            memory = it
            ++calls != 1
        }
        assertFalse(success)
        assertEquals(mapOf("inbox" to "old"),memory)
        policy.requireReadable()
    }
    @Test fun failedRollbackLocksReadsAndWritesUntilExplicitRepair() {
        var memory = mapOf("inbox" to "old")
        val policy = PrivateCommitPolicy()
        assertFalse(policy.commit(memory,mapOf("inbox" to "not-durable")) { memory=it; false })
        assertEquals(mapOf("inbox" to "old"),memory)
        assertTrue(runCatching { policy.requireReadable() }.isFailure)
        assertFalse(policy.commit(memory,mapOf("inbox" to "new")) { fail("Must not write while faulted"); true })
        assertTrue(policy.repair { memory=emptyMap(); true })
        policy.requireReadable()
        assertTrue(memory.isEmpty())
    }
}
