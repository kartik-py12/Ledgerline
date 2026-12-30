package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class FingerprintTest {
    @Test fun knownFnvVector() = assertEquals("af63dc4c8601ec8c", Fingerprint.fnv1a64("a"))
    @Test fun emptyIsOffset() = assertEquals("cbf29ce484222325", Fingerprint.fnv1a64(""))
    @Test fun partsAreSeparated() = assertNotEquals(Fingerprint.of("ab", "c"), Fingerprint.of("a", "bc"))
    @Test fun stable() = assertEquals(Fingerprint.of("x", null, "y"), Fingerprint.of("x", null, "y"))
}
