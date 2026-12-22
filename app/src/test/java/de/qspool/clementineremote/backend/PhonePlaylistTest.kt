package de.qspool.clementineremote.backend

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestInsertUrls
import de.qspool.clementineremote.backend.player.MyPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The playlist songs tapped play from: found again when it's this phone's, and never another's. */
@RunWith(RobolectricTestRunner::class)
class PhonePlaylistTest {

    private val preferences =
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("phone-playlist", Context.MODE_PRIVATE)

    private var playlists = listOf<MyPlaylist>()
    private var server = "studio"
    private var supported = true
    private var now = 0L
    private val sent = mutableListOf<RequestInsertUrls>()
    private val cleared = mutableListOf<Int>()

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
    }

    private fun phone() = PhonePlaylist(
        send = { sent += it.message.requestInsertUrls },
        playlists = { playlists },
        clearPlaylist = { cleared += it },
        supported = { supported },
        server = { server },
        preferences = { preferences },
        newName = { "Phone" },
        clock = { now },
    )

    private fun PhonePlaylist.show(vararg shown: Pair<Int, String>, closed: Boolean = false) {
        playlists = shown.map { (id, name) ->
            MyPlaylist().apply {
                this.id = id
                this.name = name
                isClosed = closed
            }
        }
        playlistsReceived()
    }

    private fun PhonePlaylist.tap(url: String) = play { addUrls(url) }

    /** A phone whose playlist is 5, "Phone", in the Clementine connected. */
    private fun created() = phone().apply {
        connected()
        show(1 to "Playlist 1")
        tap("a")
        show(1 to "Playlist 1", 5 to "Phone")
    }

    @Test
    fun theFirstTapCreatesItAndTheNextReplacesWhatsInIt() {
        val phone = created()
        assertEquals("Phone", sent.single().newPlaylistName)
        assertTrue(sent.single().playNow)
        assertTrue(cleared.isEmpty())

        phone.tap("b")
        assertEquals(listOf(5), cleared)
        assertFalse(sent.last().hasNewPlaylistName())
        assertEquals(5, sent.last().playlistId)
        assertEquals(listOf("b"), sent.last().urlsList)
        assertTrue(sent.last().playNow)
    }

    @Test
    fun onlyTheLastTapPlaysOnceItsCreated() {
        val phone = phone()
        phone.show(5 to "Phone")
        phone.tap("a")
        phone.tap("b")
        phone.tap("c")
        assertEquals(1, sent.size)
        // Another phone's playlist of the same name was there before.
        phone.show(5 to "Phone", 6 to "Phone")
        assertEquals(listOf(6), cleared)
        assertEquals(listOf(listOf("a"), listOf("c")), sent.map { it.urlsList })
        assertEquals(6, sent.last().playlistId)
    }

    @Test
    fun asksAgainWhenItWasntCreated() {
        val phone = phone()
        phone.tap("a")
        now = 5_000
        phone.tap("b")
        assertEquals(listOf("Phone", "Phone"), sent.map { it.newPlaylistName })
    }

    @Test
    fun isFoundAgainAfterTheAppRestarts() {
        created()
        val phone = phone()
        phone.connected()
        phone.show(5 to "Phone")
        assertEquals(5, phone.current()?.id)
    }

    @Test
    fun isntAnotherClementines() {
        val phone = created()
        server = "laptop"
        phone.connected()
        phone.show(5 to "Phone")
        assertNull(phone.current())
    }

    @Test
    fun followsARenameWhileConnected() {
        val phone = created()
        phone.show(5 to "My kitchen")
        phone.connected()
        phone.show(5 to "My kitchen")
        assertEquals(5, phone.current()?.id)
    }

    /** Clementine gives a closed playlist's id to the next one, which mustn't be emptied. */
    @Test
    fun isntAPlaylistThatTookItsId() {
        var phone = created()
        phone.connected()
        phone.show(5 to "Wedding")
        assertNull(phone.current())

        phone = created()
        phone.show(1 to "Playlist 1")
        phone.show(1 to "Playlist 1", 5 to "Wedding")
        phone.tap("b")
        assertTrue(cleared.isEmpty())
        assertEquals("Phone", sent.last().newPlaylistName)
    }

    @Test
    fun isntAClosedPlaylist() {
        val phone = created()
        phone.show(5 to "Phone", closed = true)
        assertNull(phone.current())
    }

    @Test
    fun anOlderClementineHasNone() {
        supported = false
        assertFalse(phone().tap("a"))
        assertTrue(sent.isEmpty())
    }
}
