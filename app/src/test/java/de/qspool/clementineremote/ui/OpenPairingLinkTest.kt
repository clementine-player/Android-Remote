package de.qspool.clementineremote.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.ClementinePlayerConnection
import de.qspool.clementineremote.backend.ClementineService
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingResult
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.testing.NoAnimationsRule
import de.qspool.clementineremote.ui.connect.ConnectDialog
import de.qspool.clementineremote.ui.connect.ConnectViewModel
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

/** A pairing code scanned with the camera opens the app, which asks before pairing. */
@RunWith(RobolectricTestRunner::class)
class OpenPairingLinkTest {

    @get:Rule
    val noAnimations = NoAnimationsRule()

    private var controller: ActivityController<ConnectActivity>? = null

    private val link = "clementine-remote://pair?v=1&host=192.168.1.20&host=zem.local&port=5500" +
        "&id=0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13&secret=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        App.ClementineConnection = null
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application).declareComponentUnbindable(ComponentName(application, ClementineService::class.java))
        shadowOf(application).grantPermissions(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        App.ClementineConnection = null
    }

    private fun open(uri: String): ConnectDialog? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri), RuntimeEnvironment.getApplication(), ConnectActivity::class.java)
        val controller = Robolectric.buildActivity(ConnectActivity::class.java, intent).setup()
        this.controller = controller
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return ViewModelProvider(controller.get())[ConnectViewModel::class.java].dialog.value
    }

    @Test
    fun asksBeforePairingNamingTheAddress() {
        val dialog = open(link) as ConnectDialog.PairFromLink
        assertEquals(listOf("192.168.1.20", "zem.local"), dialog.link.hosts)
        assertNull(dialog.replacing)
    }

    @Test
    fun asksMoreWarilyWhenAlreadyPaired() {
        PairingStore(RuntimeEnvironment.getApplication()).put(
            Pairing("0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519MLKEM768),
        )
        val dialog = open(link) as ConnectDialog.PairFromLink
        assertEquals("192.168.1.20", dialog.replacing)
    }

    @Test
    fun saysSoWhenTheLinkCantBeUsed() {
        val application = RuntimeEnvironment.getApplication()
        assertEquals(
            ConnectDialog.Message(application.getString(R.string.pairing_failed_title), application.getString(R.string.pairing_bad_link)),
            open(link.replace("v=1", "v=2")),
        )
    }

    @Test
    fun asksEvenWhenConnected() {
        App.ClementineConnection = object : ClementinePlayerConnection() {
            override fun isConnected() = true
        }
        assertTrue(open(link) is ConnectDialog.PairFromLink)
        assertNull(shadowOf(controller!!.get()).nextStartedActivityForResult)
    }

    @Test
    fun scanningACodeClosesTheCameraToAsk() {
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).setup().also { this.controller = it }
        val state = ViewModelProvider(controller.get())[ConnectViewModel::class.java]
        while (state.dialog.value != null) state.dismissDialog()
        state.showDialog(ConnectDialog.ScanCode())

        assertFalse(controller.get().onCodeScanned("https://example.com/"))
        assertEquals(ConnectDialog.ScanCode(), state.dialog.value)

        assertTrue(controller.get().onCodeScanned(link))
        assertTrue(state.dialog.value is ConnectDialog.PairFromLink)
    }

    @Test
    fun openingLinkWhileEnterAddressIsOpenReplacesIt() {
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).setup().also { this.controller = it }
        val state = ViewModelProvider(controller.get())[ConnectViewModel::class.java]
        while (state.dialog.value != null) state.dismissDialog()
        state.showDialog(ConnectDialog.EnterAddress)
        assertEquals(ConnectDialog.EnterAddress, state.dialog.value)

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link), RuntimeEnvironment.getApplication(), ConnectActivity::class.java)
        controller.newIntent(intent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(state.dialog.value is ConnectDialog.PairFromLink)
        state.dismissDialog()
        assertNull(state.dialog.value)
    }

    @Test
    fun openingInvalidLinkWhileEnterAddressIsOpenReplacesIt() {
        val application = RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).setup().also { this.controller = it }
        val state = ViewModelProvider(controller.get())[ConnectViewModel::class.java]
        while (state.dialog.value != null) state.dismissDialog()
        state.showDialog(ConnectDialog.EnterAddress)

        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(link.replace("v=1", "v=2")),
            application,
            ConnectActivity::class.java,
        )
        controller.newIntent(intent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(
            ConnectDialog.Message(application.getString(R.string.pairing_failed_title), application.getString(R.string.pairing_bad_link)),
            state.dialog.value,
        )
        state.dismissDialog()
        assertNull(state.dialog.value)
    }

    @Test
    fun openingLinkDoesNotDropOtherDialogsLikePermissions() {
        val controller = Robolectric.buildActivity(ConnectActivity::class.java).setup().also { this.controller = it }
        val state = ViewModelProvider(controller.get())[ConnectViewModel::class.java]
        while (state.dialog.value != null) state.dismissDialog()
        val permissions = ConnectDialog.Permissions(listOf(Manifest.permission.POST_NOTIFICATIONS))
        state.showDialog(permissions)

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link), RuntimeEnvironment.getApplication(), ConnectActivity::class.java)
        controller.newIntent(intent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(permissions, state.dialog.value)
        state.dismissDialog()
        assertTrue(state.dialog.value is ConnectDialog.PairFromLink)
    }

    @Test
    fun triesEachAddressUntilOneAnswers() {
        val tried = mutableListOf<String>()
        val paired = PairingResult.Refused
        val (host, result) = ConnectActivity.pairAtFirst(listOf("a", "b", "c")) {
            tried += it
            if (it == "b") paired else PairingResult.CantConnect
        }
        assertEquals(listOf("a", "b"), tried)
        assertEquals("b" to paired, host to result)
    }

    @Test
    fun aFailedHandshakeSaysMoreThanNothingAnswering() {
        val results = mapOf("a" to PairingResult.CantConnect, "b" to PairingResult.CodeNotTaken, "c" to PairingResult.CantConnect)
        assertEquals("b" to PairingResult.CodeNotTaken, ConnectActivity.pairAtFirst(listOf("a", "b", "c")) { results.getValue(it) })
        val (host, result) = ConnectActivity.pairAtFirst(listOf("a", "c")) { results.getValue(it) }
        assertEquals("a", host)
        assertTrue(result === PairingResult.CantConnect)
    }
}
