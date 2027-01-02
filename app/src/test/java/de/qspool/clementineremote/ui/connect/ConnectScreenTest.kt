package de.qspool.clementineremote.ui.connect

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.R
import de.qspool.clementineremote.ui.theme.ClementineTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The connect screen lists Clementines on the network, offers quieter alternatives, and shows sheets. */
@RunWith(RobolectricTestRunner::class)
class ConnectScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val done = mutableListOf<String>()

    private fun show(
        servers: List<Server> = emptyList(),
        searching: Boolean = true,
        progress: ConnectProgress? = null,
        onPhone: Int = 0,
    ) {
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                ConnectContent(
                    servers = servers,
                    searching = searching,
                    progress = progress,
                    actions = actions(),
                    onPhone = onPhone,
                )
            }
        }
    }

    private fun actions() = object : ConnectActions {
        override fun onConnect(host: String) {
            done += "connect $host"
        }

        override fun onEnterAddress() {
            done += "enter address"
        }

        override fun onServer(server: Server) {
            done += "server ${server.host}:${server.port}"
        }

        override fun onCancel() {
            done += "cancel"
        }

        override fun onSearchAgain() {
            done += "search again"
        }

        override fun onSettings() {
            done += "settings"
        }

        override fun onAuthCode(code: Int) {
            done += "auth $code"
        }

        override fun onRequestPermissions(permissions: List<String>) {
            done += "permissions $permissions"
        }

        override fun onOpenAppSettings() {
            done += "app settings"
        }

        override fun onPlayOnPhone() {
            done += "play on phone"
        }

        override fun onScanCode(returnTo: ConnectDialog.PairChooser?) {
            done += if (returnTo != null) "scan from ${returnTo.name}" else "scan"
        }

        override fun onTypeWords(chooser: ConnectDialog.PairChooser) {
            done += "words ${chooser.host}:${chooser.port} ${chooser.name} again=${chooser.again}"
        }
    }

    /** Shows [viewModel]'s dialogs, as the connect screen does. */
    private fun showDialogs(
        viewModel: ConnectViewModel,
        host: String = "",
        knownHosts: List<String> = emptyList(),
    ) {
        compose.setContent {
            val dialog by viewModel.dialog.collectAsState()
            ClementineTheme(dynamicColor = false) {
                ConnectDialogs(
                    dialog = dialog,
                    actions = actions(),
                    onDismiss = viewModel::dismissDialog,
                    host = host,
                    knownHosts = knownHosts,
                    onReplaceDialog = viewModel::replaceDialog,
                )
            }
        }
    }

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun asksForTheAuthCodeAndConnectsWithIt() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(ConnectDialog.AuthCode)
        showDialogs(viewModel)

        compose.onNodeWithTag("btnAuthCodeOk").assertIsNotEnabled()
        compose.onNodeWithTag("authCodeField").performTextReplacement("12a34")
        compose.onNodeWithTag("btnAuthCodeOk").assertIsEnabled().performClick()

        assertEquals(listOf("auth 1234"), done)
        assertNull(viewModel.dialog.value)
    }

    @Test
    fun dialogsQueueAndAreShownOnce() {
        val viewModel = ConnectViewModel()
        val first = ConnectDialog.Message("Could not reach host", "Check the address.")
        val permissions = ConnectDialog.Permissions(listOf("android.permission.READ_PHONE_STATE"))
        viewModel.showDialog(first)
        viewModel.showDialog(permissions)
        // Asked again on each resume, it waits only once.
        viewModel.showDialog(permissions)
        showDialogs(viewModel)

        compose.onNodeWithTag("messageText").assertTextEquals("Check the address.")
        compose.onNodeWithTag("btnMessageClose").performClick()
        compose.onNodeWithTag("btnPermissionsContinue").performClick()

        assertEquals(listOf("permissions [android.permission.READ_PHONE_STATE]"), done)
        assertNull(viewModel.dialog.value)
    }

    @Test
    fun permissionsDialogSaysWhatEachPermissionIsFor() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(
            ConnectDialog.Permissions(
                listOf("android.permission.ACCESS_LOCAL_NETWORK", "android.permission.READ_PHONE_STATE"),
            ),
        )
        showDialogs(viewModel)

        compose.onNodeWithText(string(R.string.permission_local_network)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.permission_phone)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.permission_notifications)).assertDoesNotExist()
        compose.onNodeWithTag("btnPermissionsContinue").performClick()

        assertEquals(
            listOf("permissions [android.permission.ACCESS_LOCAL_NETWORK, android.permission.READ_PHONE_STATE]"),
            done,
        )
    }

    @Test
    fun notSearchingSaysNearbyDevicesIsOffAndKeepsNotListedUsable() {
        show(searching = false)

        compose.onNodeWithTag("notSearching").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Nearby devices is off").assertIsDisplayed()
        compose.onNodeWithTag("openSettings").performScrollTo().performClick()
        compose.onNodeWithTag("btnScanCode").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("btnEnterAddress").performScrollTo().assertIsEnabled().performClick()

        assertEquals(listOf("app settings", "scan", "enter address"), done)
    }

    @Test
    fun withNothingFoundShowsSearchingAndNotListedRows() {
        show()

        compose.onNodeWithTag("searching").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Looking for Clementine…").assertIsDisplayed()
        compose.onNodeWithText("same Wi-Fi", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("btnScanCode").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("btnEnterAddress").performScrollTo().assertIsEnabled()
    }

    @Test
    fun showsPairedUnpairedAndNonDefaultPortComputers() {
        show(
            servers = listOf(
                Server("Living room", "192.168.1.20", 5500, paired = true),
                Server("Study", "192.168.1.21", 5501, paired = false),
                Server("Studio", "192.168.1.22", 5501, paired = true),
                Server("Kitchen", "192.168.1.23", 5500, paired = false),
            ),
        )

        compose.onNodeWithTag("searching").assertDoesNotExist()
        compose.onNodeWithText("Paired · 192.168.1.20").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("192.168.1.21 · port 5501").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Paired · 192.168.1.22 · port 5501").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("192.168.1.23").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Not paired", substring = true).assertDoesNotExist()

        compose.onNodeWithTag("server1").performScrollTo().performClick()
        assertEquals(listOf("server 192.168.1.21:5501"), done)
    }

    @Test
    fun progressShowsOnListedRowAndDisablesOthers() {
        show(
            servers = listOf(
                Server("Living room", "192.168.1.20", 5500, paired = true),
                Server("Study", "192.168.1.21", 5500, paired = false),
            ),
            progress = ConnectProgress(R.string.connectdialog_download_data, "192.168.1.20", 5500, "Living room"),
            onPhone = 2,
        )

        compose.onNodeWithText("Downloading data").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("server1").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("btnSearchAgain").assertIsNotEnabled()
        compose.onNodeWithTag("btnScanCode").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("btnEnterAddress").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("btnSettings").assertIsEnabled()
        compose.onNodeWithTag("playOnPhone").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Stops connecting · 2 songs").assertIsDisplayed()

        compose.onNodeWithTag("btnCancel").performScrollTo().performClick()
        assertEquals(listOf("cancel"), done)
    }

    @Test
    fun progressOnUnlistedComputerShowsTemporaryRowAndCanCancelDuringPairing() {
        show(
            servers = emptyList(),
            searching = true,
            progress = ConnectProgress(R.string.connect_pairing, "10.0.2.2", 5500, null),
        )

        compose.onNodeWithTag("searching").assertDoesNotExist()
        compose.onNodeWithText("10.0.2.2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pairing…").assertIsDisplayed()
        compose.onNodeWithTag("btnCancel").performClick()

        assertEquals(listOf("cancel"), done)
    }

    @Test
    fun addressSheetConnectsByButtonGoKeyAndEarlierAddress() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(ConnectDialog.EnterAddress)
        showDialogs(
            viewModel,
            host = "192.168.1.20",
            knownHosts = listOf("192.168.1.20", "10.0.2.2"),
        )

        // Prefilled address does not hide itself before editing.
        compose.onNodeWithText("Used before").assertIsDisplayed()
        compose.onNodeWithTag("usedBefore0").assertIsDisplayed()
        compose.onNodeWithTag("usedBefore1").assertIsDisplayed()

        // Tapping an earlier address closes the sheet and connects straight away.
        compose.onNodeWithTag("usedBefore1").performClick()
        assertEquals(listOf("connect 10.0.2.2"), done)
        assertNull(viewModel.dialog.value)

        // Typing filters suggestions, hides exact matches, trims whitespace, and connects on button.
        viewModel.showDialog(ConnectDialog.EnterAddress)
        compose.waitForIdle()
        compose.onNodeWithTag("etIp").performTextReplacement("   ")
        compose.onNodeWithTag("btnConnect").assertIsNotEnabled()
        compose.onNodeWithTag("etIp").performTextReplacement("192.168.1.20")
        compose.onNodeWithTag("usedBefore0").assertDoesNotExist()
        compose.onNodeWithTag("etIp").performTextReplacement(" 10.0.0.9 ")
        compose.onNodeWithTag("btnConnect").assertIsEnabled().performClick()
        assertEquals(listOf("connect 10.0.2.2", "connect 10.0.0.9"), done)

        // Pressing Go connects too.
        viewModel.showDialog(ConnectDialog.EnterAddress)
        compose.waitForIdle()
        compose.onNodeWithTag("etIp").performTextReplacement("10.0.0.10")
        compose.onNodeWithTag("etIp").performImeAction()
        assertEquals(listOf("connect 10.0.2.2", "connect 10.0.0.9", "connect 10.0.0.10"), done)
    }

    @Test
    fun pairChooserShowsNeededSentenceAndBothRows() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(ConnectDialog.PairChooser("192.168.1.20", 5500, "Clementine on Hoover", again = false, needed = true))
        showDialogs(viewModel)

        compose.onNodeWithTag("pairChooser").assertIsDisplayed()
        compose.onNodeWithText("Pair with Clementine on Hoover").assertIsDisplayed()
        compose.onNodeWithText("Clementine on Hoover only connects to paired devices.", substring = true)
            .assertIsDisplayed()
        compose.onNodeWithText("Open Tools → Preferences → Network Remote on that computer, and look under Pair a device.", substring = true)
            .assertIsDisplayed()

        compose.onNodeWithTag("btnScanCode").performClick()
        compose.onNodeWithTag("btnTypeWords").performClick()
        assertEquals(
            listOf("scan from Clementine on Hoover", "words 192.168.1.20:5500 Clementine on Hoover again=false"),
            done,
        )
    }

    @Test
    fun pairChooserAgainShowsAgainTitleWithoutNeededSentence() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(ConnectDialog.PairChooser("192.168.1.20", 5501, "living-room", again = true, needed = false))
        showDialogs(viewModel)

        compose.onNodeWithText("Pair with living-room again").assertIsDisplayed()
        compose.onNodeWithText("only connects to paired devices", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("btnTypeWords").performClick()
        assertEquals(listOf("words 192.168.1.20:5501 living-room again=true"), done)
    }

    @Test
    fun withNothingOnThisPhoneDoesNotOfferIt() {
        show(onPhone = 0)

        compose.onNodeWithTag("playOnPhone").assertDoesNotExist()
    }

    @Test
    fun offersWhatsOnThisPhone() {
        show(onPhone = 3)
        compose.onNodeWithText("Or play what's on this phone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("3 songs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("playOnPhone").performClick()

        assertEquals(listOf("play on phone"), done)
    }

    @Test
    fun aFailureOffersToPlayWhatsOnThisPhone() {
        val viewModel = ConnectViewModel()
        viewModel.showDialog(ConnectDialog.Message("Could not reach host", "Check the address.", playOnPhone = true))
        showDialogs(viewModel)

        compose.onNodeWithTag("btnMessagePlayOnPhone").assertTextEquals("Play on this phone").performClick()

        assertEquals(listOf("play on phone"), done)
        assertNull(viewModel.dialog.value)
    }

    @Test
    fun opensSettingsAndSearchesAgain() {
        show()

        compose.onNodeWithTag("btnSettings").performClick()
        compose.onNodeWithTag("btnSearchAgain").performClick()

        assertEquals(listOf("settings", "search again"), done)
    }

    @Test
    fun viewModelKeepsTheActivitysState() {
        val state = ConnectViewModel()

        state.setKnownHosts(listOf("", "10.0.2.2"))
        state.showProgress(R.string.connect_connecting, "10.0.2.2", 5500, "studio")
        assertEquals(ConnectProgress(R.string.connect_connecting, "10.0.2.2", 5500, "studio"), state.progress.value)

        state.updateProgress(R.string.connectdialog_download_data)
        assertEquals(ConnectProgress(R.string.connectdialog_download_data, "10.0.2.2", 5500, "studio"), state.progress.value)

        assertEquals(listOf("10.0.2.2"), state.knownHosts.value)
        assertEquals(true, state.isConnecting)
        state.hideProgress()
        assertEquals(false, state.isConnecting)
    }
}
