package de.qspool.clementineremote.ui.browse

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.backend.player.MySong
import de.qspool.clementineremote.ui.theme.ClementineTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The song playing is marked in the library, whose URLs are escaped more than Clementine's. */
@RunWith(RobolectricTestRunner::class)
class PlayingSongTest {

    @get:Rule
    val compose = createComposeRule()

    private fun item(url: String, title: String) = SongSelectItem().apply {
        selection = arrayOf("Claude Debussy", "Suite bergamasque", title)
        listTitle = title
        this.url = url
    }

    private fun playing(url: String, title: String, local: Boolean = true) = PlayingSong(
        MySong().apply {
            this.url = url
            this.title = title
            isLocal = local
        },
        isPlaying = false,
    )

    private val prelude = item("file:///m/01%20Pr%C3%A9lude+1.ogg", "Prélude")

    @Test
    fun matchesHoweverTheUrlIsEscaped() {
        assertTrue(playing("file:///m/01 Prélude+1.ogg", "Prélude").matches(prelude))
        assertTrue(playing("file:///m/01%20Pr%C3%A9lude+1.ogg", "Prélude").matches(prelude))
        assertFalse(playing("file:///m/02 Menuet.ogg", "Prélude").matches(prelude))
        assertFalse(playing("", "Prélude").matches(item("", "Prélude")))
    }

    @Test
    fun tellsACueSheetsTracksApart() {
        assertFalse(playing("file:///m/01 Prélude+1.ogg", "Menuet").matches(prelude))
        // A stream's title is what's on.
        assertTrue(playing("http://radio/1", "On air", local = false).matches(item("http://radio/1", "Radio")))
    }

    @Test
    fun marksOnlyThatSong() {
        val menuet = item("file:///m/02%20Menuet.ogg", "Menuet")
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalPlayingSong provides playing("file:///m/02 Menuet.ogg", "Menuet")) {
                    BrowseItems(
                        BrowseLevel(null, ItemKind.SONG, listOf(prelude, menuet)),
                        selection = emptySet(), onClick = { _, _ -> }, onToggle = {}, onAdd = { _, _ -> },
                        canPlayNext = false, tag = "songs",
                    )
                }
            }
        }
        compose.onAllNodesWithTag("playingBars", useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(
            androidx.compose.ui.test.hasContentDescription("Playing") and androidx.compose.ui.test.hasText("Menuet"),
        ).assertExists()
    }
}
