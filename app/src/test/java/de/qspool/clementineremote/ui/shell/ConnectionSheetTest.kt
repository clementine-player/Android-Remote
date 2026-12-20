package de.qspool.clementineremote.ui.shell

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import de.qspool.clementineremote.backend.RemoteRepository.Encryption
import de.qspool.clementineremote.ui.theme.ClementineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The connection sheet says whether the connection is encrypted, and offers to pair when it could be. */
@RunWith(RobolectricTestRunner::class)
class ConnectionSheetTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val done = mutableListOf<String>()

    private val actions = object : ConnectionActions {
        override fun onSwitchClementine() {
            done += "switch"
        }

        override fun onSettings() {
            done += "settings"
        }

        override fun onPair() {
            done += "pair"
        }

        override fun onDisconnect() {
            done += "disconnect"
        }
    }

    private val stats = ConnectionStats("zem", "192.168.1.20", 5500, "1.5", uptime = "00:12:41", traffic = null)

    private fun show(encryption: Encryption?, showClear: Boolean = true) = compose.setContent {
        ClementineTheme(dynamicColor = false) {
            ConnectionSheetContent(stats, encryption, actions, showClear = showClear)
        }
    }

    @Test
    fun saysWhenEncrypted() {
        show(Encryption.ENCRYPTED, showClear = false)

        compose.onNodeWithText("Encrypted").assertIsDisplayed()
        compose.onNodeWithText("Paired with zem. Nothing else on your network can read or change what's sent.").assertIsDisplayed()
        compose.onNodeWithTag("btnPair").assertDoesNotExist()
    }

    @Test
    fun offersToPairWhenClementineCanEncrypt() {
        show(Encryption.PAIRING_OFFERED)

        compose.onNodeWithText("Not encrypted").assertIsDisplayed()
        compose.onNodeWithText("Others on your network can see what's sent. Pair with zem to encrypt it.").assertIsDisplayed()
        compose.onNodeWithTag("btnPair").performScrollTo().performClick()

        assertEquals(listOf("pair"), done)
    }

    @Test
    fun saysWhenClementineCantEncrypt() {
        show(Encryption.NOT_OFFERED)

        compose.onNodeWithText("This version of Clementine can't encrypt the connection. Update Clementine on zem to encrypt it.")
            .assertIsDisplayed()
        compose.onNodeWithTag("btnPair").assertDoesNotExist()
    }

    @Test
    fun saysNothingAboutTheClearUntilPairingIsReleased() {
        show(Encryption.PAIRING_OFFERED, showClear = false)

        compose.onNodeWithTag("cnEncryption").assertDoesNotExist()
        compose.onNodeWithTag("cnHost").assertIsDisplayed()
    }
}
