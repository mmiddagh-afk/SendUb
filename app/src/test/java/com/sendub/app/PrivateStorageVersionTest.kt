package com.sendub.app

import org.junit.Assert.*
import org.junit.Test

class PrivateStorageVersionTest {
    @Test fun writerCapturedBeforeDeletionCannotRepopulateDeletedData() {
        val version = PrivateStorageVersion()
        val beforeDeletion = version.snapshot()
        version.changed()
        assertFalse(version.isCurrent(beforeDeletion))
        assertTrue(version.isCurrent(version.snapshot()))
    }
    @Test fun reimportingTheSameKeyAfterClearDoesNotReenableAnOldWriter() {
        val version = PrivateStorageVersion()
        val oldWriter = version.snapshot()
        version.changed() // explicit clear
        version.changed() // a pairing imported again, even if fingerprint equals the old one
        assertFalse(version.isCurrent(oldWriter))
    }
}
