package com.sendub.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuickSetupPolicyTest {
    private val endpoint = ValidatedConfiguration("192.168.1.7", 9999)

    @Test fun preservesExistingPairingWithoutGenerating() {
        assertEquals("existing", QuickSetupPolicy.ensurePairing({ "existing" }, { error("must not generate") }, { it == "existing" }))
    }

    @Test fun generatesOnlyWhenPairingIsAbsent() {
        var generations = 0
        assertEquals("new", QuickSetupPolicy.ensurePairing({ null }, { generations++; "new" }, { it == "new" }))
        assertEquals(1, generations)
    }

    @Test fun rejectsInvalidStoredPairingWithoutReplacingIt() {
        assertThrows(IllegalStateException::class.java) {
            QuickSetupPolicy.ensurePairing({ "broken" }, { error("must not generate") }, { false })
        }
    }

    @Test fun storageFailureNeverGeneratesReplacement() {
        val failure = IllegalStateException("storage unavailable")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            QuickSetupPolicy.ensurePairing({ throw failure }, { error("must not generate") }, { true })
        })
    }

    @Test fun rejectsInvalidGeneratedPairing() {
        assertThrows(IllegalStateException::class.java) {
            QuickSetupPolicy.ensurePairing({ null }, { "invalid" }, { false })
        }
    }

    @Test fun authenticatesBeforeSavingDiscoveredAddressAndPort() = runBlocking {
        val calls = mutableListOf<String>()
        assertTrue(QuickSetupPolicy.connect(
            discover = { calls += "discover"; endpoint },
            verify = { assertEquals(endpoint, it); calls += "verify"; true },
            current = { true },
            save = { assertEquals(endpoint, it); calls += "save"; true }
        ))
        assertEquals(listOf("discover", "verify", "save"), calls)
    }

    @Test fun staleBeforeDiscoveryHasNoSideEffects() = runBlocking {
        assertFalse(QuickSetupPolicy.connect({ error("must not discover") }, { error("must not verify") }, { false }, { error("must not save") }))
    }

    @Test fun absentDiscoveryNeverVerifiesOrSaves() = runBlocking {
        assertFalse(QuickSetupPolicy.connect({ null }, { error("must not verify") }, { true }, { error("must not save") }))
    }

    @Test fun rejectsMalformedDiscoveredEndpointsBeforeAuthentication() = runBlocking {
        listOf(
            ValidatedConfiguration("192.168.1.007", 8888),
            ValidatedConfiguration("hostname", 8888),
            ValidatedConfiguration("192.168.1.7", 0),
            ValidatedConfiguration("192.168.1.7", 65536)
        ).forEach { invalid ->
            assertFalse(QuickSetupPolicy.connect({ invalid }, { error("must not verify") }, { true }, { error("must not save") }))
        }
    }

    @Test fun staleAfterDiscoveryNeverVerifiesOrSaves() = runBlocking {
        var current = true
        assertFalse(QuickSetupPolicy.connect({ current = false; endpoint }, { error("must not verify") }, { current }, { error("must not save") }))
    }

    @Test fun authenticationFailureNeverSaves() = runBlocking {
        assertFalse(QuickSetupPolicy.connect({ endpoint }, { false }, { true }, { error("must not save") }))
    }

    @Test fun staleAfterAuthenticationNeverSaves() = runBlocking {
        var current = true
        assertFalse(QuickSetupPolicy.connect({ endpoint }, { current = false; true }, { current }, { error("must not save") }))
    }

    @Test fun persistenceFailureIsNotReportedAsConnected() = runBlocking {
        assertFalse(QuickSetupPolicy.connect({ endpoint }, { true }, { true }, { false }))
    }

    @Test fun coroutineCancellationPropagatesWithoutSaving() {
        val failure = CancellationException("cancelled")
        assertSame(failure, assertThrows(CancellationException::class.java) {
            runBlocking {
                QuickSetupPolicy.connect({ throw failure }, { error("must not verify") }, { true }, { error("must not save") })
            }
        })
    }
}
