package com.sendub.app

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class NavigationLinkResolverTest {
    @Test fun redirectsValidateEveryHostAndPublicAddress() = kotlinx.coroutines.runBlocking {
        var fetched = 0
        val publicDns: (String, Long) -> Array<InetAddress> = { _, _ -> arrayOf(InetAddress.getByName("8.8.8.8")) }
        val result = NavigationLinkResolver.resolveChecked("https://maps.app.goo.gl/a", publicDns) { _, _, _ ->
            fetched++; "https://www.google.com/maps/?q=-16,-68"
        }
        assertEquals(-16.0, result!!.lat!!, 0.0)
        assertEquals(1, fetched)
        fetched = 0
        assertNull(NavigationLinkResolver.resolveChecked("https://maps.app.goo.gl/a", publicDns) { _, _, _ ->
            fetched++; "https://127.0.0.1/?q=-16,-68"
        })
        assertEquals(1, fetched)
        assertNull(NavigationLinkResolver.resolveChecked("https://maps.app.goo.gl/a", { _, _ ->
            arrayOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1"))
        }) { _, _, _ -> fail("Private DNS must not connect"); null })
    }
    @Test fun redirectLoopsAndExceptionsAreHandled() = kotlinx.coroutines.runBlocking {
        val dns: (String, Long) -> Array<InetAddress> = { _, _ -> arrayOf(InetAddress.getByName("8.8.8.8")) }
        assertNull(NavigationLinkResolver.resolveChecked("https://maps.app.goo.gl/a", dns) { _, _, _ -> "/a" })
        assertNull(NavigationLinkResolver.resolveChecked("https://maps.app.goo.gl/a", { _, _ -> throw java.io.IOException("DNS failed") }) { _, _, _ -> null })
    }
    @Test fun rejectsNonHttpsPortsCredentialsAndLookalikeHosts() {
        for (url in listOf("http://maps.app.goo.gl/a", "https://maps.app.goo.gl:444/a", "https://user@maps.app.goo.gl/a", "https://maps.app.goo.gl.evil.com/a", "https://127.0.0.1/a")) {
            assertFalse(url, NavigationLinkResolver.allowedUrl(url))
        }
        assertTrue(NavigationLinkResolver.allowedUrl("https://maps.app.goo.gl/a"))
    }
    @Test fun privateReservedAndTransitionIpNeverUsed() {
        for (ip in listOf("127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "198.18.0.1", "192.0.2.1", "224.0.0.1", "::1", "fe80::1", "fc00::1", "2001:db8::1", "2002:0a00:0001::1")) {
            assertFalse(ip, NavigationLinkResolver.publicAddress(InetAddress.getByName(ip)))
        }
        assertTrue(NavigationLinkResolver.publicAddress(InetAddress.getByName("8.8.8.8")))
    }
}
