package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class DestinationCapturePolicyTest {
    private val maps = "com.google.android.apps.maps"
    @Test fun originAndUnknownEditableNeverCapture() {
        assertNull(DestinationCapturePolicy.extract(maps, listOf(
            DestinationField("origin", "-16,-68"), DestinationField("search_box", "Casa"))))
    }
    @Test fun destinationIsSelectedNotOrigin() {
        assertEquals("Calle Destino 123", DestinationCapturePolicy.extract(maps, listOf(
            DestinationField("origin", "Partida"), DestinationField("destination", "Calle Destino 123")))?.query)
    }
    @Test fun conflictingDestinationsAbstain() {
        assertNull(DestinationCapturePolicy.extract(maps, listOf(
            DestinationField("destination", "Casa"), DestinationField("destination_text", "Trabajo"))))
    }
    @Test fun pendingBlockedButFailureImmediatelyReleases() {
        val policy = DestinationCapturePolicy()
        val payload = NavigationPayload(query = "Casa")
        assertTrue(policy.begin(payload, 1000))
        assertFalse(policy.begin(payload, 1001))
        policy.complete(payload, false, 1002)
        assertTrue(policy.begin(payload, 1003))
        policy.complete(payload, true, 1004)
        assertFalse(policy.begin(payload, 1005))
    }
    @Test fun roleAndUnrelatedEventsDisarmAndStabilityRequired() {
        val p = DestinationCapturePolicy()
        p.onPackage("com.ubercab.driver", true, true, 1000)
        assertTrue(p.isArmed(maps, 1200))
        p.onPackage("com.android.launcher", true, true, 1300)
        assertFalse(p.isArmed(maps, 1400))
        p.onPackage("com.ubercab.driver", false, true, 1500)
        assertFalse(p.isArmed(maps, 1600))
        val payload = NavigationPayload(query = "Casa")
        assertFalse(p.stable(payload, 2000))
        assertFalse(p.stable(payload, 2300))
        assertTrue(p.stable(payload, 2600))
    }
}
