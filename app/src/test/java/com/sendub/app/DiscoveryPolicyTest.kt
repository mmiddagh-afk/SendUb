package com.sendub.app
import org.junit.Assert.*
import org.junit.Test
class DiscoveryPolicyTest {
    @Test fun advertisedPortValidatedAndPreserved() {
        assertEquals(9999, DiscoveryPolicy.advertisedPort("SENDUB_BEACON:9999"))
        assertNull(DiscoveryPolicy.advertisedPort("SENDUB_BEACON:0"))
        assertNull(DiscoveryPolicy.advertisedPort("SENDUB_RECEIVER:65536"))
        assertNull(DiscoveryPolicy.advertisedPort("other:8888"))
    }
    @Test fun scanOnlyActualSubnet() {
        val targets = DiscoveryPolicy.targets(listOf("192.168.1.4"))
        assertEquals(253, targets.size)
        assertTrue(targets.all { it.startsWith("192.168.1.") })
        assertFalse(targets.contains("192.168.1.4"))
        assertTrue(targets.contains("192.168.1.200"))
    }
}
