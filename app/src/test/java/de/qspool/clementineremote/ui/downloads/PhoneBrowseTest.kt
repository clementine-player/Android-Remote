package de.qspool.clementineremote.ui.downloads

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import de.qspool.clementineremote.ui.browse.ArtistImages
import de.qspool.clementineremote.ui.browse.LocalArtistImages
import de.qspool.clementineremote.ui.theme.ClementineTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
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

    @Test
    fun showsArtistImagesInDownloadsArtistsListAndHeader() {
        val songs = listOf(
            song("Waltz", "Chopin", "Waltzes", 1),
            song("Gymnopédie", "Satie", "Gymnopédies", 1),
        )
        val photo = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val artistImages = object : ArtistImages {
            override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> =
                if (artist == "Chopin") flowOf(photo) else emptyFlow()
        }
        compose.setContent {
            CompositionLocalProvider(LocalArtistImages provides artistImages) {
                ClementineTheme(dynamicColor = false) {
                    DownloadsContent(
                        DownloadsState(loaded = true, onPhone = songs),
                        onCancel = {},
                        onPlay = { _, _ -> },
                        onChangeSettings = {},
                        onBrowse = {},
                    )
                }
            }
        }

        val chopinImage = compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Chopin"))),
            useUnmergedTree = true,
        )
        chopinImage.assertIsDisplayed()
        chopinImage.assertWidthIsEqualTo(40.dp)
        chopinImage.assertHeightIsEqualTo(40.dp)
        compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Satie"))),
            useUnmergedTree = true,
        ).assertDoesNotExist()
    }

    @Test
    fun showsArtistImageInPhoneBrowseHeader() {
        val songs = listOf(song("Waltz", "Chopin", "Waltzes", 1))
        val photo = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val artistImages = object : ArtistImages {
            override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> =
                if (artist == "Chopin") flowOf(photo) else emptyFlow()
        }
        compose.setContent {
            CompositionLocalProvider(LocalArtistImages provides artistImages) {
                ClementineTheme(dynamicColor = false) {
                    PhoneBrowseContent(
                        BrowsePage.Artist("Chopin"),
                        songs,
                        playing = null,
                        onBack = {},
                        onPlay = { _, _ -> },
                        onShuffle = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("artistHeaderImage").assertIsDisplayed()
    }
}
