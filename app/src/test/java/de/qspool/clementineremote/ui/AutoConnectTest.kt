package de.qspool.clementineremote.ui

import android.Manifest
import android.content.ComponentName
import android.os.Looper
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.ClementineService
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import de.qspool.clementineremote.testing.NoAnimationsRule
import de.qspool.clementineremote.ui.connect.ConnectDialog
import de.qspool.clementineremote.ui.connect.ConnectViewModel
import de.qspool.clementineremote.ui.connect.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.time.Duration

/**
 * Auto-connect tries the saved address straight away. If a Clementine picked from the network
 * isn't there, it says nothing, to look for it by name instead; an address typed in says it
 * couldn't connect. A paired Clementine is looked for by the tag of its server id.
 */
@RunWith(RobolectricTestRunner::class)
class AutoConnectTest {

    @get:Rule
    val noAnimations = NoAnimationsRule()

    private var controller: ActivityController<ConnectActivity>? = null

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        App.ClementineConnection = null
        val application = RuntimeEnvironment.getApplication()
        // Connecting goes no further than binding the service.
        shadowOf(application).declareComponentUnbindable(ComponentName(application, ClementineService::class.java))
        // No permissions dialog.
        shadowOf(application).grantPermissions(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private fun start(name: String): ConnectViewModel {
        App.getPreferences().edit(commit = true) {
            putString(SharedPreferencesKeys.SP_KEY_IP, "10.0.0.5")
            putString(SharedPreferencesKeys.SP_KEY_PORT, "5500")
            putString(SharedPreferencesKeys.SP_KEY_NAME, name)
        }
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).setup()
        this.controller = controller
        idle()
        return ViewModelProvider(controller.get())[ConnectViewModel::class.java]
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    /** The saved address couldn't be reached. */
    private fun fail() {
        controller!!.get().run {
            connectionEnded()
            noConnection()
        }
        idle()
    }

    @Test
    fun triesTheSavedAddressOfAnAddressTypedIn() {
        val state = start(name = "")
        assertTrue(state.isConnecting)
        assertEquals("10.0.0.5", state.host.value)
    }

    @Test
    fun triesTheSavedAddressOfAClementinePickedFromTheNetwork() {
        val state = start(name = "studio-pc")
        assertTrue(state.isConnecting)
        assertEquals("10.0.0.5", state.host.value)
    }

    @Test
    fun saysAnAddressTypedInCouldNotBeReached() {
        val state = start(name = "")
        fail()
        assertTrue(state.dialog.value is ConnectDialog.Message)
    }

    @Test
    fun waitsQuietlyForAClementinePickedFromTheNetwork() {
        val state = start(name = "studio-pc")
        fail()
        assertNull(state.dialog.value)
    }

    /**
     * Auto-connect waits a moment after the screen shows. If the app has gone to the background
     * by then, it waits for it to come back: Android doesn't let an app in the background start
     * the service, and crashes it if it tries.
     */
    @Test
    fun waitsForTheAppToComeBack() {
        App.getPreferences().edit(commit = true) {
            putString(SharedPreferencesKeys.SP_KEY_IP, "10.0.0.5")
            putString(SharedPreferencesKeys.SP_KEY_NAME, "")
        }
        // Not setup(): drawing the screen moves the clock on past auto-connect's wait.
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).create().start().resume()
        this.controller = controller
        val application = shadowOf(RuntimeEnvironment.getApplication())
        application.clearStartedServices()
        val state = ViewModelProvider(controller.get())[ConnectViewModel::class.java]
        assertFalse(state.isConnecting)

        controller.pause().stop()
        idle()
        assertNull(application.nextStartedService)
        assertFalse(state.isConnecting)

        controller.restart().resume()
        idle()
        assertTrue(state.isConnecting)
    }

    /** Paired with zem at the saved address, as pairing by QR code or words leaves it: no name. */
    private fun pairZem() {
        val store = PairingStore(RuntimeEnvironment.getApplication())
        store.put(Pairing("zem-id", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519MLKEM768))
        store.rememberAddress("zem-id", "10.0.0.5", 5500)
    }

    private val zemTag = RemoteKeys.zeroconfTag("zem-id")

    private fun found(vararg servers: Server) {
        controller!!.get().serversFound(servers.toList())
        idle()
    }

    @Test
    fun findsAPairedClementineByItsTagAtANewAddress() {
        pairZem()
        val state = start(name = "")
        fail()
        assertNull(state.dialog.value)

        found(Server("marvin", "10.0.0.7", 5500, RemoteKeys.zeroconfTag("marvin-id")), Server("zem", "10.0.0.9", 5500, zemTag))
        assertTrue(state.isConnecting)
        assertEquals("10.0.0.9", state.host.value)
        // Found on the network, so known by its name from now on too.
        assertEquals("zem", App.getPreferences().getString(SharedPreferencesKeys.SP_KEY_NAME, null))
    }

    @Test
    fun doesNotTakeAnotherTagForAPairedClementineWithTheSameName() {
        pairZem()
        val state = start(name = "zem")
        fail()

        found(Server("zem", "10.0.0.9", 5500, RemoteKeys.zeroconfTag("marvin-id")))
        assertFalse(state.isConnecting)
        assertEquals("10.0.0.5", state.host.value)
    }

    /** Another computer took the saved address, and zem turned up at another. */
    @Test
    fun looksForAPairedClementineElsewhereWhenTheHandshakeFails() {
        pairZem()
        val state = start(name = "")
        controller!!.get().run {
            connectionEnded()
            identityChanged()
        }
        idle()
        assertNull(state.dialog.value)

        found(Server("zem", "10.0.0.9", 5500, zemTag))
        assertTrue(state.isConnecting)
        assertEquals("10.0.0.9", state.host.value)
    }

    /** What failed the handshake was zem's address as published: say its identity changed. */
    @Test
    fun saysTheIdentityChangedWhenItIsStillAtTheAddressThatFailed() {
        pairZem()
        val state = start(name = "")
        controller!!.get().run {
            connectionEnded()
            identityChanged()
        }
        idle()

        found(Server("zem", "10.0.0.5", 5500, zemTag))
        assertTrue(state.dialog.value is ConnectDialog.IdentityChanged)
    }

    /** Back from the player, which lost its connection to zem. */
    @Test
    fun afterLosingAPairedClementineConnectsToItAtANewAddress() {
        pairZem()
        App.getPreferences().edit(commit = true) { putBoolean(SharedPreferencesKeys.SP_KEY_AC, false) }
        val state = start(name = "zem")
        controller!!.get().watchForNewAddress()

        // Still at the address just lost: not connected to again, as it may have closed the connection.
        found(Server("zem", "10.0.0.5", 5500, zemTag))
        assertFalse(state.isConnecting)

        found(Server("zem", "10.0.0.9", 5500, zemTag))
        assertTrue(state.isConnecting)
        assertEquals("10.0.0.9", state.host.value)
    }
}
