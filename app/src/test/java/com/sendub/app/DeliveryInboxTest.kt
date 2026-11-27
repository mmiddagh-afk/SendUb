package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class DeliveryInboxTest {
    private val destination = NavigationPayload(lat = -16.5, lng = -68.15)

    @Test fun acceptedMessageSurvivesNewInboxInstance() {
        var stored: String? = null
        val first = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertTrue(first.accept("message-1", destination))
        val restored = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertEquals(destination, restored.pending().single().payload)
    }

    @Test fun duplicateAcceptedIdDoesNotCreateAnotherDelivery() {
        var stored: String? = null
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertTrue(inbox.accept("message-1", destination))
        assertTrue(inbox.accept("message-1", destination))
        assertEquals(1, inbox.pending().size)
        assertEquals(destination, inbox.claim("message-1"))
        assertTrue(inbox.accept("message-1", destination))
        assertTrue(inbox.pending().isEmpty())
        assertNull(inbox.claim("message-1"))
    }

    @Test fun reusedIdWithAnotherDestinationIsRejected() {
        var stored: String? = null
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertTrue(inbox.accept("same-id", destination))
        assertFalse(inbox.accept("same-id", NavigationPayload(query = "Otro destino")))
        assertEquals(destination, inbox.pending().single().payload)
    }

    @Test fun failedPersistenceCannotBeAcknowledgedOrClaimed() {
        var stored: String? = null
        var canWrite = false
        val inbox = DeliveryInbox({ stored }, { if (canWrite) { stored = it; true } else false }, { 1000L })
        assertFalse(inbox.accept("message-1", destination))
        assertTrue(inbox.pending().isEmpty())
        canWrite = true
        assertTrue(inbox.accept("message-1", destination))
        canWrite = false
        assertNull(inbox.claim("message-1"))
        assertEquals(1, inbox.pending().size)
    }

    @Test fun queueIsBoundedWithoutEvictingUnprocessedMessages() {
        var stored: String? = null
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { 1000L }, maxPending = 2)
        assertTrue(inbox.accept("one", destination))
        assertTrue(inbox.accept("two", destination))
        assertFalse(inbox.accept("three", destination))
        assertEquals(listOf("one", "two"), inbox.pending().map { it.id })
    }

    @Test fun claimedMessageNeverAutomaticallyReopensAfterRestart() {
        var stored: String? = null
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertTrue(inbox.accept("message-1", destination))
        assertNotNull(inbox.claim("message-1"))
        val restored = DeliveryInbox({ stored }, { stored = it; true }, { 1000L })
        assertTrue(restored.pending().isEmpty())
        assertEquals(destination, restored.find("message-1")?.payload)
    }

    @Test fun expiredDestinationsAreNotAvailableToLaunch() {
        var stored: String? = null
        var now = 1000L
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { now })
        assertTrue(inbox.accept("message-1", destination))
        now += DeliveryInbox.RETENTION_MS + 1
        assertTrue(inbox.pending().isEmpty())
        assertNull(inbox.find("message-1"))
        assertFalse(stored!!.contains("message-1"))
    }

    @Test(expected = IllegalStateException::class)
    fun corruptedStorageDoesNotSilentlyForgetDeduplicationHistory() {
        DeliveryInbox({ "broken" }, { true }, { 1000L }).pending()
    }

    @Test fun clockRollbackPreservesClaimedDeduplicationHistory() {
        var stored: String? = null
        var now = 1000L
        val inbox = DeliveryInbox({ stored }, { stored = it; true }, { now })
        assertTrue(inbox.accept("message-1", destination))
        assertNotNull(inbox.claim("message-1"))
        now = 0L
        assertTrue(inbox.accept("message-1", destination))
        assertTrue(inbox.pending().isEmpty())
    }

    @Test fun manualOpeningIsAtomicAndFailsClosedOnWriteError() {
        var stored: String? = null
        var canWrite = true
        val inbox = DeliveryInbox({ stored }, { if (canWrite) { stored = it; true } else false }, { 1000L })
        assertTrue(inbox.accept("message-1", destination))
        canWrite = false
        assertNull(inbox.manualOpen("message-1"))
        assertEquals(1, inbox.pending().size)
        canWrite = true
        assertEquals(destination, inbox.manualOpen("message-1"))
        assertNull(inbox.claim("message-1"))
        canWrite = false
        assertEquals(destination, inbox.manualOpen("message-1"))
    }
}
