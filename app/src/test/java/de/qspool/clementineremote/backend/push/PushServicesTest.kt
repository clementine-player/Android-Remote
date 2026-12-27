package de.qspool.clementineremote.backend.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushServicesTest {

    private fun choose(
        vararg available: String, chosen: String? = null, inUse: String? = null, default: String? = null,
    ) = PushServices.choose(available.toList(), chosen, inUse, default, OWN)

    @Test
    fun usesTheOneChosenWhileItsThere() {
        assertEquals(OWN, choose(NTFY, OTHER, OWN, chosen = OWN, inUse = NTFY, default = OTHER))
        assertEquals(NTFY, choose(NTFY, OTHER, OWN, chosen = "gone", inUse = NTFY, default = OTHER))
    }

    @Test
    fun withNoneChosenKeepsTheOneInUseThenTheDefault() {
        assertEquals(NTFY, choose(NTFY, OTHER, OWN, inUse = NTFY, default = OTHER))
        assertEquals(OTHER, choose(NTFY, OTHER, OWN, default = OTHER))
    }

    @Test
    fun anAppForItGoesBeforeGooglesService() {
        assertEquals(NTFY, choose(OWN, OTHER, NTFY))
        assertEquals(OWN, choose(OWN))
        assertNull(choose())
    }

    @Test
    fun isShownWhenTheresSomethingToChooseOrToKnow() {
        val google = PushServiceChoice(OWN, "Google")
        val ntfy = PushServiceChoice(NTFY, "ntfy")
        assertFalse(PushServiceState(emptyList(), null, insecure = false).worthShowing)
        assertFalse(PushServiceState(listOf(google), OWN, insecure = false).worthShowing)
        assertTrue(PushServiceState(listOf(google, ntfy), NTFY, insecure = false).worthShowing)
        assertTrue(PushServiceState(listOf(ntfy), NTFY, insecure = true).worthShowing)
    }

    private companion object {
        const val OWN = "de.qspool.clementineremote"
        const val NTFY = "io.heckel.ntfy"
        const val OTHER = "org.example.push"
    }
}
