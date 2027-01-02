package de.qspool.clementineremote.ui.connect

import de.qspool.clementineremote.backend.pairing.RemoteKeys
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which Clementine on the network auto-connect takes for the one it's looking for. */
class AutoConnectTargetTest {

    private val zemTag = RemoteKeys.zeroconfTag("zem-id")

    @Test
    fun aPairedClementineIsKnownByItsTagWhateverItsCalled() {
        val target = AutoConnectTarget(name = null, serverId = "zem-id")
        assertTrue(target.matches(Server("zem.local", "10.0.0.9", 5500, zemTag)))
        assertTrue(AutoConnectTarget("zem", "zem-id").matches(Server("renamed", "10.0.0.9", 5500, zemTag)))
    }

    @Test
    fun anotherTagIsAnotherClementineEvenWithTheSameName() {
        val target = AutoConnectTarget(name = "zem", serverId = "zem-id")
        assertFalse(target.matches(Server("zem", "10.0.0.9", 5500, RemoteKeys.zeroconfTag("marvin-id"))))
    }

    @Test
    fun aClementineWithoutATagIsKnownByItsName() {
        val target = AutoConnectTarget(name = "zem", serverId = "zem-id")
        assertTrue(target.matches(Server("zem", "10.0.0.9", 5500)))
        assertFalse(target.matches(Server("marvin", "10.0.0.9", 5500)))
        assertFalse(AutoConnectTarget(name = null, serverId = "zem-id").matches(Server("zem", "10.0.0.9", 5500)))
    }

    @Test
    fun anUnpairedClementineIsKnownByItsName() {
        val target = AutoConnectTarget(name = "zem", serverId = null)
        assertTrue(target.matches(Server("zem", "10.0.0.9", 5500, zemTag)))
        assertFalse(target.matches(Server("marvin", "10.0.0.9", 5500, zemTag)))
    }

    @Test
    fun notAtTheAddressItWasLostAt() {
        val target = AutoConnectTarget(name = null, serverId = "zem-id", notAt = "10.0.0.5" to 5500)
        assertFalse(target.matches(Server("zem", "10.0.0.5", 5500, zemTag)))
        assertTrue(target.matches(Server("zem", "10.0.0.5", 5501, zemTag)))
        assertTrue(target.matches(Server("zem", "10.0.0.9", 5500, zemTag)))
    }
}
