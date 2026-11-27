package com.sendub.app

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class PairingCodeTest {
    private val canonical = "SENDUB2:" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
    @Test fun canonicalCodeDecodesToExactly256Bits() {
        assertArrayEquals(ByteArray(32), PairingStore.decodeCode(canonical))
    }
    @Test fun alternateBase64SpellingCannotResetHistoryOfTheSameKey() {
        // A decoder would discard B's nonzero pad bits and produce the SAME key as A.
        val alias = canonical.dropLast(1) + "B"
        assertArrayEquals(ByteArray(32), Base64.getUrlDecoder().decode(alias.substring(8)))
        assertNull(PairingStore.decodeCode(alias))
    }
    @Test fun shortCodesAndDifferentVersionsAreRejected() {
        assertNull(PairingStore.decodeCode("SENDUB2:123456"))
        assertNull(PairingStore.decodeCode(canonical.replace("SENDUB2", "SENDUB1")))
    }
}
