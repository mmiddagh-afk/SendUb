package com.sendub.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class ManifestPolicyTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private fun document() = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))

    @Test fun unrestrictedMapHostsNeverShareAPathRestriction() {
        val doc = document()
        val filters = doc.getElementsByTagName("intent-filter")
        val unrestricted = setOf("maps.app.goo.gl", "maps.google.com", "waze.com", "www.waze.com", "ul.waze.com")
        val found = mutableSetOf<String>()
        for (i in 0 until filters.length) {
            val data = (filters.item(i) as Element).getElementsByTagName("data")
            val hosts = (0 until data.length).map { (data.item(it) as Element).getAttributeNS(androidNs, "host") }
            if (hosts.any { it in unrestricted }) {
                found.addAll(hosts.filter { it in unrestricted })
                for (j in 0 until data.length) assertFalse((data.item(j) as Element).hasAttributeNS(androidNs, "pathPrefix"))
            }
        }
        assertEquals(unrestricted, found)
    }

    @Test fun receiverLaunchEntryPointIsNotExportedAndSensitiveBackupDisabled() {
        val doc = document()
        val app = doc.getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttributeNS(androidNs, "allowBackup"))
        assertEquals("false", app.getAttributeNS(androidNs, "usesCleartextTraffic"))
        val activities = doc.getElementsByTagName("activity")
        val launcher = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".NavigationLaunchActivity" }
        assertEquals("false", launcher.getAttributeNS(androidNs, "exported"))
        val services = doc.getElementsByTagName("service")
        val receiver = (0 until services.length).map { services.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".ReceiverService" }
        assertEquals("connectedDevice", receiver.getAttributeNS(androidNs, "foregroundServiceType"))
    }
}
