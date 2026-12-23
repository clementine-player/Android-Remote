package de.qspool.clementineremote.ui.search

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.SongTap
import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.globalsearch.GlobalSearchDatabaseHelper
import de.qspool.clementineremote.backend.globalsearch.GlobalSearchManager
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.GlobalSearchStatus
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestInsertUrls
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseGlobalSearchStatus
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata
import de.qspool.clementineremote.ui.browse.ArtistImages
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.LocalArtistImages
import de.qspool.clementineremote.ui.theme.ClementineTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Search asks Clementine, then shows its results in sections by what matched. */
@RunWith(RobolectricTestRunner::class)
class SearchScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var database: File

    /** Results of search [id] opened by source, album artist, album and song, as the app opens them. */
    inner class TestQuery(private val id: Int) : DynamicSongQuery(context) {
        override fun getSelectedFields() = arrayOf("search_provider", GROUP_ARTIST, "album", "title")
        override fun getSorting() = "ASC"
        override fun getTable() = GlobalSearchDatabaseHelper.TABLE_NAME
        override fun getHiddenWhere() = " global_search_id = $id"
        override fun getReadableDatabase(): SQLiteDatabase = open()
    }

    private fun open() = SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY)

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        database = File(context.cacheDir, "search-test.db").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL("CREATE TABLE ${GlobalSearchDatabaseHelper.TABLE_NAME} (global_search_id INTEGER, search_provider TEXT, artist TEXT, albumartist TEXT, album TEXT, title TEXT, filename TEXT, is_local INTEGER, disc INTEGER, track INTEGER)")
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (7, 'Library', 'Erik Satie', '', 'Gymnopédies', 'Gymnopédie No. 1', 'satie-1', 1, 1, 1)")
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (7, 'Library', 'Erik Satie', '', 'Gymnopédies', 'Gymnopédie No. 2', 'satie-2', 1, 1, 2)")
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (7, 'Radio-Browser.info', 'Gymnopédie FM', '', '', 'Gymnopédie FM', 'http://radio', 0, 0, 0)")
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (6, 'Library', 'Old search', '', 'Old', 'Old song', 'old', 1, 1, 1)")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun viewModel(
        sent: MutableList<ClementineMessage>,
        tap: SongTap = SongTap.PLAY_FROM_HERE,
        onPhone: MutableList<List<String>> = mutableListOf(),
    ) = SearchViewModel(
        send = { sent += it },
        newQuery = { id -> TestQuery(id) },
        candidates = { id -> open().use { globalSearchCandidates(it, id) } },
        songFromUrl = { url -> SongMetadata.newBuilder().setFilename(url).setTitle(url).build() },
        icon = { null },
        io = Dispatchers.Unconfined,
        listenToClementine = false,
        songTap = { tap },
        playOnPhonePlaylist = { songs ->
            onPhone.add(RequestInsertUrls.newBuilder().apply(songs).songsList.map { it.filename })
        },
    )

    @Test
    fun searchesAndShowsTheResultsInSections() {
        val sent = mutableListOf<ClementineMessage>()
        val search = viewModel(sent)

        search.search(" Gymnopédie ")
        assertEquals(MsgType.GLOBAL_SEARCH, sent.single().messageType)
        assertEquals("Gymnopédie", sent.single().message.requestGlobalSearch.query)
        assertTrue(search.state.value.searching)

        // Results show as they come, while Clementine still searches.
        search.update(7, finished = false)
        idle()
        var sections = search.state.value.results!!.sections
        assertTrue(search.state.value.searching)
        assertEquals(listOf("Gymnopédie No. 1", "Gymnopédie No. 2"), sections.songs.map { it.name })
        assertEquals(listOf("Gymnopédies"), sections.albums.map { it.name })
        assertEquals(listOf("Gymnopédie FM"), sections.stations.map { it.name })
        assertTrue(sections.others.isEmpty())

        search.update(7, finished = true)
        idle()
        assertFalse(search.state.value.searching)
    }

    @Test
    fun opensAnAlbumAndPlaysOrAddsItsSongs() {
        val sent = mutableListOf<ClementineMessage>()
        val onPhone = mutableListOf<List<String>>()
        val search = viewModel(sent, onPhone = onPhone)
        search.search("Gymnopédies")
        search.update(7, finished = true)
        idle()

        val album = search.state.value.results!!.sections.albums.single()
        search.open(album.toSongSelectItem(context.resources, SearchSection.ALBUMS, icon = { null }))
        idle()
        val page = search.state.value.results!!.pages.single() as SearchPage.Opened
        assertEquals(ItemKind.SONG, page.level.kind)
        assertEquals(listOf("Gymnopédie No. 1", "Gymnopédie No. 2"), page.level.items.map { it.listTitle })

        // A song plays with those after it, as Clementine described them, and so does the album.
        search.open(page.level.items[1])
        search.open(page.level.items[0])
        search.playAll(page.level.opened!!)
        idle()
        assertEquals(listOf(listOf("satie-2"), listOf("satie-1", "satie-2"), listOf("satie-1", "satie-2")), onPhone)

        // All of the album can be added to the playlist too.
        search.addToPlaylist(listOf(page.level.opened!!))
        idle()
        assertEquals(MsgType.INSERT_URLS, sent.last().messageType)
        assertEquals(listOf("satie-1", "satie-2"), sent.last().message.requestInsertUrls.songsList.map { it.filename })

        assertTrue(search.back())
        assertFalse(search.back())
    }

    @Test
    fun aSongOpenedPlaysUnlessClementineIsPlaying() {
        val sent = mutableListOf<ClementineMessage>()
        val search = viewModel(sent, tap = SongTap.ADD)
        search.search("Gymnopédie")
        search.update(7, finished = true)
        idle()
        val song = search.state.value.results!!.sections.songs.first()
            .toSongSelectItem(context.resources, SearchSection.SONGS, icon = { null })
        sent.clear()

        search.open(song)
        App.Clementine.state = Clementine.State.PAUSE
        search.open(song)
        App.Clementine.state = Clementine.State.PLAY
        search.open(song)
        // Adding without opening never plays.
        App.Clementine.state = Clementine.State.STOP
        search.addToPlaylist(listOf(song))
        idle()

        assertEquals(listOf(true, true, false, false), sent.map { it.message.requestInsertUrls.playNow })
    }

    @Test
    fun seesAllOfASection() {
        val search = viewModel(mutableListOf())
        search.search("Gymnopédie")
        search.update(7, finished = true)
        idle()

        search.seeAll(SearchSection.SONGS)
        assertEquals(SearchPage.All(SearchSection.SONGS), search.state.value.results!!.pages.single())
        assertTrue(search.back())
    }

    @Test
    fun theSearchBarSearches() {
        val searched = mutableListOf<String>()
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                SearchContent(SearchState(), onSearch = { searched += it }, onOpen = {}, onSeeAll = {}, onBack = {}, onAdd = { _, _ -> })
            }
        }

        compose.onNodeWithTag("searchEmpty").assertIsDisplayed()
        compose.onNodeWithTag("searchField").performTextInput("nocturne")
        compose.onNodeWithTag("searchField").performImeAction()

        assertEquals(listOf("nocturne"), searched)
    }

    @Test
    fun showsSearchingAndThenTheResults() {
        val sent = mutableListOf<ClementineMessage>()
        val search = viewModel(sent)
        search.search("Gymnopédies")
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                SearchScreen(search)
            }
        }
        compose.onNodeWithTag("searchProgress").assertIsDisplayed()

        search.update(7, finished = true)
        compose.waitForIdle()
        // The album matched best.
        compose.onNodeWithText("Top result").assertIsDisplayed()
        compose.onNodeWithText("Album • Erik Satie").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("searchTitle").assertTextEquals("Gymnopédies")
        compose.onNodeWithText("Gymnopédie No. 2").assertIsDisplayed()
    }

    @Test
    fun showsTwoCopiesOfTheSameSong() {
        // A library can have a song twice in the same album, such as an MP3 and a FLAC of it. The
        // search matches neither field well, so there's no top result and both list as songs.
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (8, 'Library', 'Erik Satie', '', 'Pièces', 'Vexations', 'vexations.mp3', 1, 1, 1)")
            db.execSQL("INSERT INTO ${GlobalSearchDatabaseHelper.TABLE_NAME} VALUES (8, 'Library', 'Erik Satie', '', 'Pièces', 'Vexations', 'vexations.flac', 1, 1, 1)")
        }
        val search = viewModel(mutableListOf())
        search.search("satie vexations")
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                SearchScreen(search)
            }
        }

        search.update(8, finished = true)
        compose.waitForIdle()

        assertEquals(2, search.state.value.results!!.sections.songs.size)
        compose.onAllNodesWithText("Vexations").assertCountEquals(2)
    }

    @Test
    fun saysWhenNothingWasFound() {
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                SearchContent(
                    SearchState(searchedFor = "nothing", results = SearchResults()),
                    onSearch = {}, onOpen = {}, onSeeAll = {}, onBack = {}, onAdd = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("searchNoResults").assertIsDisplayed()
    }

    @Test
    fun showsArtistPhotosInSearchResultsAndOpenedArtistHeader() {
        val photo = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val artistImages = object : ArtistImages {
            override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> =
                if (artist == "Erik Satie") flowOf(photo) else emptyFlow()
        }
        val search = viewModel(mutableListOf())
        search.search("Erik Satie")
        search.update(7, finished = true)
        idle()

        compose.setContent {
            val state by search.state.collectAsState()
            CompositionLocalProvider(LocalArtistImages provides artistImages) {
                ClementineTheme(dynamicColor = false) {
                    SearchContent(
                        state,
                        onSearch = search::search,
                        onOpen = search::open,
                        onSeeAll = search::seeAll,
                        onBack = { search.back() },
                        onAdd = search::addToPlaylist,
                    )
                }
            }
        }

        // Artist appears as top result with a full-bleed 40dp circular photo.
        val artistImg = compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Artist"))),
            useUnmergedTree = true,
        )
        artistImg.assertIsDisplayed()
        artistImg.assertWidthIsEqualTo(40.dp)
        artistImg.assertHeightIsEqualTo(40.dp)

        // Opening the artist shows the artist's circular photo in the page header.
        compose.onNode(hasText("Erik Satie") and hasText("Artist")).performClick()
        idle()
        compose.waitForIdle()
        compose.onNodeWithTag("artistHeaderImage").assertIsDisplayed()
    }

    @Test
    fun supersededResultlessSearchFinishedDoesNotStopNewSearch() {
        val manager = GlobalSearchManager.getInstance()
        val search = SearchViewModel(
            send = {},
            newQuery = { id -> TestQuery(id) },
            candidates = { id -> open().use { globalSearchCandidates(it, id) } },
            songFromUrl = { url -> SongMetadata.newBuilder().setFilename(url).setTitle(url).build() },
            icon = { null },
            io = Dispatchers.Unconfined,
            listenToClementine = true,
        )
        try {
            search.search("first")
            manager.parseClementineMessage(
                ClementineMessage(
                    Message.newBuilder()
                        .setType(MsgType.GLOBAL_SEARCH_STATUS)
                        .setResponseGlobalSearchStatus(
                            ResponseGlobalSearchStatus.newBuilder()
                                .setId(1)
                                .setStatus(GlobalSearchStatus.GlobalSearchStarted),
                        )
                        .build(),
                ),
            )
            search.search("second")
            manager.parseClementineMessage(
                ClementineMessage(
                    Message.newBuilder()
                        .setType(MsgType.GLOBAL_SEARCH_STATUS)
                        .setResponseGlobalSearchStatus(
                            ResponseGlobalSearchStatus.newBuilder()
                                .setId(1)
                                .setStatus(GlobalSearchStatus.GlobalSearchFinished),
                        )
                        .build(),
                ),
            )
            idle()
            assertTrue(search.state.value.searching)
            assertEquals("second", search.state.value.searchedFor)

            // Even if "second" starts before "first"'s Started arrives, "first"'s late Started and
            // Finished (carrying query="first") must not end "second".
            manager.parseClementineMessage(
                ClementineMessage(
                    Message.newBuilder()
                        .setType(MsgType.GLOBAL_SEARCH_STATUS)
                        .setResponseGlobalSearchStatus(
                            ResponseGlobalSearchStatus.newBuilder()
                                .setId(2)
                                .setQuery("second")
                                .setStatus(GlobalSearchStatus.GlobalSearchStarted),
                        )
                        .build(),
                ),
            )
            search.search("third")
            manager.parseClementineMessage(
                ClementineMessage(
                    Message.newBuilder()
                        .setType(MsgType.GLOBAL_SEARCH_STATUS)
                        .setResponseGlobalSearchStatus(
                            ResponseGlobalSearchStatus.newBuilder()
                                .setId(3)
                                .setQuery("second")
                                .setStatus(GlobalSearchStatus.GlobalSearchStarted),
                        )
                        .build(),
                ),
            )
            manager.parseClementineMessage(
                ClementineMessage(
                    Message.newBuilder()
                        .setType(MsgType.GLOBAL_SEARCH_STATUS)
                        .setResponseGlobalSearchStatus(
                            ResponseGlobalSearchStatus.newBuilder()
                                .setId(3)
                                .setQuery("second")
                                .setStatus(GlobalSearchStatus.GlobalSearchFinished),
                        )
                        .build(),
                ),
            )
            idle()
            assertTrue(search.state.value.searching)
            assertEquals("third", search.state.value.searchedFor)
        } finally {
            // Reset the singleton so the registered test listener does not leak into other tests.
            GlobalSearchManager::class.java.getDeclaredField("mInstance").apply {
                isAccessible = true
                set(null, null)
            }
        }
    }
}
