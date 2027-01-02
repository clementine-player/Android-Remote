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
import de.qspool.clementineremote.backend.pairing.PairedConnections
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ReasonDisconnect
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseDisconnect
import de.qspool.clementineremote.testing.NoAnimationsRule
import de.qspool.clementineremote.ui.connect.ConnectDialog
import de.qspool.clementineremote.ui.connect.ConnectViewModel
import org.bouncycastle.tls.AlertDescription
import org.bouncycastle.tls.TlsFatalAlert
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.time.Duration

/** Connections to a paired Clementine go inside TLS, and what they say about the pairing is shown. */
@RunWith(RobolectricTestRunner::class)
class PairedConnectionTest {

    @get:Rule
    val noAnimations = NoAnimationsRule()

    private var controller: ActivityController<ConnectActivity>? = null
    private val application get() = RuntimeEnvironment.getApplication()
    private val store get() = PairingStore(application)

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        App.ClementineConnection = null
        shadowOf(application).declareComponentUnbindable(ComponentName(application, ClementineService::class.java))
        shadowOf(application).grantPermissions(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        App.getPreferences().edit {
            putBoolean(SharedPreferencesKeys.SP_KEY_AC, false)
            putString(SharedPreferencesKeys.SP_KEY_IP, "192.168.1.20")
            putString(SharedPreferencesKeys.SP_KEY_PORT, "5500")
            putString(SharedPreferencesKeys.SP_KEY_NAME, "zem")
        }
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private fun pairZem() {
        store.put(Pairing("zem-id", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519MLKEM768))
        store.rememberAddress("zem-id", "192.168.1.20", 5500)
    }

    private fun activity(): ActivityController<ConnectActivity> =
        Robolectric.buildActivity(ConnectActivity::class.java).setup().also { controller = it }

    private fun dialog(controller: ActivityController<ConnectActivity>): ConnectDialog? {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return ViewModelProvider(controller.get())[ConnectViewModel::class.java].dialog.value
    }

    private fun disconnect(controller: ActivityController<ConnectActivity>, reason: ReasonDisconnect) {
        val builder = ClementineMessage.getMessageBuilder(MsgType.DISCONNECT)
            .setResponseDisconnect(ResponseDisconnect.newBuilder().setReasonDisconnect(reason))
        controller.get().disconnected(ClementineMessage(builder))
    }

    @Test
    fun aPairedAddressGetsATlsSocket() {
        pairZem()
        assertTrue(PairedConnections.socketFor(application, "192.168.1.20", 5500) is PskSocket)
        assertFalse(PairedConnections.socketFor(application, "192.168.1.21", 5500) is PskSocket)
        assertFalse(PairedConnections.socketFor(null, "192.168.1.20", 5500) is PskSocket)
    }

    @Test
    fun aPairedClementineAnsweringInTheClearElsewhereIsNotedThere() {
        pairZem()
        assertTrue(PairedConnections.pairedButInTheClear(application, "zem-id", "192.168.1.37", 5500))
        assertTrue(PairedConnections.socketFor(application, "192.168.1.37", 5500) is PskSocket)

        // One this phone isn't paired with stays in the clear, and so does one that gives no id.
        assertFalse(PairedConnections.pairedButInTheClear(application, "marvin-id", "192.168.1.40", 5500))
        assertFalse(PairedConnections.pairedButInTheClear(application, "", "192.168.1.41", 5500))
        assertFalse(PairedConnections.socketFor(application, "192.168.1.40", 5500) is PskSocket)
        assertFalse(PairedConnections.socketFor(application, "192.168.1.41", 5500) is PskSocket)
    }

    @Test
    fun aPairedClementineFoundOnTheNetworkIsReachedInsideTls() {
        pairZem()
        PairedConnections.foundOnNetwork(application, RemoteKeys.zeroconfTag("zem-id"), "192.168.1.37", 5500)
        assertTrue(PairedConnections.socketFor(application, "192.168.1.37", 5500) is PskSocket)

        // Another Clementine's tag, or none, changes nothing.
        PairedConnections.foundOnNetwork(application, RemoteKeys.zeroconfTag("marvin-id"), "192.168.1.40", 5500)
        PairedConnections.foundOnNetwork(application, null, "192.168.1.41", 5500)
        assertFalse(PairedConnections.socketFor(application, "192.168.1.40", 5500) is PskSocket)
        assertFalse(PairedConnections.socketFor(application, "192.168.1.41", 5500) is PskSocket)
    }

    @Test
    fun onlyAFailedHandshakeIsAChangedIdentity() {
        assertTrue(PairedConnections.isHandshakeFailure(TlsFatalAlert(AlertDescription.decrypt_error)))
        assertFalse(PairedConnections.isHandshakeFailure(ConnectException()))
        assertFalse(PairedConnections.isHandshakeFailure(SocketTimeoutException()))
    }

    @Test
    fun aChangedIdentityOffersToPairAgainAndForgetsNothing() {
        pairZem()
        val controller = activity()
        controller.get().identityChanged()
        assertEquals(ConnectDialog.IdentityChanged("192.168.1.20", 5500, "zem"), dialog(controller))
        assertNotNull(store.get("zem-id"))
    }

    @Test
    fun beingRemovedForgetsThePairing() {
        pairZem()
        val controller = activity()
        disconnect(controller, ReasonDisconnect.Device_Forgotten)
        assertEquals(ConnectDialog.Removed("192.168.1.20", 5500, "zem"), dialog(controller))
        assertNull(store.get("zem-id"))
    }

    @Test
    fun aClementineOnlyForPairedDevicesOpensThePairingSheetDirectly() {
        val controller = activity()
        disconnect(controller, ReasonDisconnect.Not_Authenticated)
        assertEquals(ConnectDialog.PairChooser("192.168.1.20", 5500, "zem", again = false, needed = true), dialog(controller))
    }

    @Test
    fun pairAgainOpensThePairingSheetWithAgainFlag() {
        val controller = activity()
        controller.get().onPairAgain("192.168.1.20", 5501, "zem")
        assertEquals(ConnectDialog.PairChooser("192.168.1.20", 5501, "zem", again = true, needed = false), dialog(controller))
    }

    @Test
    fun returningFromPlayerWithExtraPairOpensThePairingSheet() {
        val controller = activity()
        val data = android.content.Intent().putExtra(ConnectActivity.EXTRA_PAIR, true)
        controller.get().onPlayerResult(ConnectActivity.RESULT_DISCONNECT, data)
        assertEquals(ConnectDialog.PairChooser("192.168.1.20", 5500, "zem", again = false, needed = false), dialog(controller))
    }

    @Test
    fun serversFoundMarksPairedUnpairedAndMismatchedTag() {
        pairZem()
        val controller = activity()
        val servers = listOf(
            de.qspool.clementineremote.ui.connect.Server("zem", "192.168.1.37", 5500, RemoteKeys.zeroconfTag("zem-id")),
            de.qspool.clementineremote.ui.connect.Server("marvin", "192.168.1.40", 5500, RemoteKeys.zeroconfTag("marvin-id")),
            de.qspool.clementineremote.ui.connect.Server("impostor", "192.168.1.20", 5500, RemoteKeys.zeroconfTag("other-id")),
        )
        controller.get().serversFound(servers)
        val marked = ViewModelProvider(controller.get())[ConnectViewModel::class.java].servers.value
        assertTrue(marked[0].paired)
        assertFalse(marked[1].paired)
        assertFalse(marked[2].paired)
    }

    @Test
    fun aWrongAuthCodeStillAsksForTheCode() {
        val controller = activity()
        disconnect(controller, ReasonDisconnect.Wrong_Auth_Code)
        assertEquals(ConnectDialog.AuthCode, dialog(controller))
    }

    @Test
    fun removedMeansNothingWithoutAPairing() {
        val controller = activity()
        disconnect(controller, ReasonDisconnect.Device_Forgotten)
        assertNull(dialog(controller))
    }
}
