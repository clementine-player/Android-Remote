package de.qspool.clementineremote.ui.downloads

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import de.qspool.clementineremote.ui.theme.ClementineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The songs on this phone are grouped into albums and artists to browse. */
@RunWith(RobolectricTestRunner::class)
class PhoneBrowseTest {

    @get:Rule
    val compose = createComposeRule()

    private fun song(title: String, artist: String, album: String = "", track: Int = 0) =
        DownloadedSong(title, artist, Uri.parse("content://media/$title"), album, track)

    private val passepied = song("Passepied", "Claude Debussy", "Suite bergamasque", 4)
    private val clair = song("Clair de lune", "Claude Debussy", "Suite bergamasque", 3)
    private val prelude = song("Prélude", "Claude Debussy", "Suite bergamasque")
    private val soWhat = song("So What", "Miles Davis", "Kind of Blue", 1)
    private val loose = song("Gymnopédie No. 1", "Erik Satie")

    @Test
    fun groupsAlbumsByTitleAndArtistInTrackOrder() {
        assertEquals(
            listOf(
                PhoneAlbum("Kind of Blue", "Miles Davis", listOf(soWhat)),
                // Without a track number, a song keeps its place before the numbered ones.
                PhoneAlbum("Suite bergamasque", "Claude Debussy", listOf(prelude, clair, passepied)),
            ),
            albums(listOf(passepied, clair, prelude, soWhat, loose)),
        )
    }

    @Test
    fun listsEachArtistOnceByName() {
        assertEquals(
            listOf("Claude Debussy", "Erik Satie", "Miles Davis"),
            artists(listOf(soWhat, passepied, loose, clair, song("Untitled", ""))),
        )
    }

    @Test
    fun anArtistsSongsAreUnderTheirAlbumsThenThoseOnNone() {
        val songs = listOf(
            song("Loose", "Chopin"),
            song("Waltz", "Chopin", "Waltzes", 1),
            song("Second", "Chopin", "Nocturnes", 2),
            song("First", "Chopin", "Nocturnes", 1),
            song("Gymnopédie", "Satie", "Gymnopédies", 1),
        )
        val done = mutableListOf<String>()
        fun names(songs: List<DownloadedSong>) = songs.joinToString { it.title }
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                PhoneBrowseContent(
                    BrowsePage.Artist("Chopin"),
                    songs,
                    playing = null,
                    onBack = {},
                    onPlay = { playing, index -> done += "play ${names(playing)} from $index" },
                    onShuffle = { done += "shuffle ${names(it)}" },
                )
            }
        }

        compose.onNodeWithTag("phoneBrowseTitle").assertTextEquals("Chopin")
        compose.onNodeWithText("Gymnopédie").assertDoesNotExist()
        // A song plays on into the albums after its own.
        compose.onNodeWithText("Waltz").performClick()
        compose.onNodeWithTag("phoneBrowse").performScrollToNode(hasText("Loose"))
        compose.onNodeWithText("Unknown").assertIsDisplayed()
        compose.onNodeWithText("Loose").performClick()
        compose.onNodeWithTag("phoneBrowse").performScrollToIndex(0)
        // An album's menu plays only it.
        val menu = hasTestTag("sectionMenu") and hasAnySibling(hasText("Nocturnes"))
        compose.onNode(menu).performClick()
        compose.onNodeWithTag("sectionPlay").performClick()
        compose.onNode(menu).performClick()
        compose.onNodeWithTag("sectionShuffle").performClick()

        assertEquals(
            listOf(
                "play First, Second, Waltz, Loose from 2",
                "play First, Second, Waltz, Loose from 3",
                "play First, Second from 0",
                "shuffle First, Second",
            ),
            done)
    }
}
