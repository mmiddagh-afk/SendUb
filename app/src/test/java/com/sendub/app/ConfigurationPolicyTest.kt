package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class ConfigurationPolicyTest {
    @Test fun rejectsInvalidPortsWithoutFallback() {
        listOf("", "abc", "0", "65536", "-1", "8888x").forEach {
            assertNull(ConfigurationPolicy.validate(true, "192.168.1.2", it))
        }
    }
    @Test fun validatesNumericIpv4Only() {
        listOf("example.com", "256.1.1.1", "1.2.3", "1.2.3.4:80", "127.0.0.1 ", "01.2.3.4").forEach {
            assertNull(ConfigurationPolicy.validate(true, it, "8888"))
        }
        assertNotNull(ConfigurationPolicy.validate(true, "192.168.1.2", "65535"))
        assertNotNull(ConfigurationPolicy.validate(false, "", "1"))
    }
    @Test fun senderTransitionAlwaysStopsReceiver() {
        assertEquals(ReceiverAction.STOP, ConfigurationPolicy.receiverAction(true, true, false))
    }
    @Test fun activeReceiverRestartsOnlyForRelevantChanges() {
        assertEquals(ReceiverAction.RESTART, ConfigurationPolicy.receiverAction(false, true, true))
        assertEquals(ReceiverAction.NONE, ConfigurationPolicy.receiverAction(false, false, true))
        assertEquals(ReceiverAction.NONE, ConfigurationPolicy.receiverAction(false, true, false))
    }
}
