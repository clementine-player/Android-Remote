package de.qspool.clementineremote.backend.mdns

import de.qspool.clementineremote.backend.mdns.PairedClementineSearch.Published
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which Clementines on the network background work takes for a paired one. */
class PairedClementineSearchTest {

    @Test
    fun takesOnlyThoseThatPublishItsTag() {
        val published = listOf(
            Published("10.0.0.7", 5500, "marvin-tag"),
            Published("10.0.0.9", 5500, "zem-tag"),
            Published("10.0.0.10", 5500, null),
            // The same Clementine seen from a second network.
            Published("10.0.0.9", 5500, "zem-tag"),
            Published("fd00::9", 5500, "zem-tag"),
        )
        assertEquals(listOf("10.0.0.9" to 5500, "fd00::9" to 5500), PairedClementineSearch.withTag(published, "zem-tag"))
    }
}
