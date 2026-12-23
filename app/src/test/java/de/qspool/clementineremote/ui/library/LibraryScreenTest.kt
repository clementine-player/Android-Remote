package de.qspool.clementineremote.ui.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.AddAction
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.SongTap
import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.backend.elements.DownloaderResult
import de.qspool.clementineremote.backend.listener.OnLibraryDownloadListener
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.BrowseAddAction
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.BrowseAddResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestInsertUrls
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSmartPlaylistAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SmartPlaylist
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncSourceKind
import de.qspool.clementineremote.backend.sync.RefreshPolicy
import de.qspool.clementineremote.backend.sync.SyncRule
import de.qspool.clementineremote.backend.sync.SyncSources
import de.qspool.clementineremote.ui.browse.AlbumCovers
import de.qspool.clementineremote.ui.browse.ArtistImages
import de.qspool.clementineremote.ui.browse.BrowseLevel
import de.qspool.clementineremote.ui.browse.BrowseSection
import de.qspool.clementineremote.ui.browse.BrowseTile
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.LocalAlbumCovers
import de.qspool.clementineremote.ui.browse.LocalArtistImages
import de.qspool.clementineremote.ui.search.GROUP_ARTIST
import de.qspool.clementineremote.ui.search.SearchCandidate
import de.qspool.clementineremote.ui.search.SearchItem
import de.qspool.clementineremote.ui.search.SearchPage
import de.qspool.clementineremote.ui.search.SearchResults
import de.qspool.clementineremote.ui.search.SearchSection
import de.qspool.clementineremote.ui.search.SearchSections
import de.qspool.clementineremote.ui.search.librarySearchCandidates
import de.qspool.clementineremote.ui.search.toSongSelectItem
import de.qspool.clementineremote.ui.theme.ClementineTheme
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The library browses Clementine's library level by level and acts on what's picked. */
@RunWith(RobolectricTestRunner::class)
class LibraryScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var database: File

    /** A library grouped by artist, then album, over a database of three songs. */
    inner class TestQuery : DynamicSongQuery(context) {
        override fun getSelectedFields() = arrayOf("artist", "album", "title")
        override fun getSorting() = "ASC"
        override fun getTable() = "songs"
        override fun getReadableDatabase(): SQLiteDatabase = open()
    }

    /** The library as its search results open: by album artist, album and song. */
    inner class TestSearchQuery : DynamicSongQuery(context) {
        override fun getSelectedFields() = arrayOf(GROUP_ARTIST, "album", "title")
        override fun getSorting() = "ASC"
        override fun getTable() = "songs"
        override fun getReadableDatabase(): SQLiteDatabase = open()
    }

    private fun open() = SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY)

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        database = File(context.cacheDir, "library-test.db").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL("CREATE TABLE songs (artist TEXT, albumartist TEXT, album TEXT, title TEXT, filename TEXT, disc INTEGER, track INTEGER)")
            db.execSQL("INSERT INTO songs VALUES ('Frédéric Chopin', '', 'Nocturnes, Op. 9', 'Nocturne in B-flat minor', 'file:///chopin/1.ogg', 1, 1)")
            db.execSQL("INSERT INTO songs VALUES ('Frédéric Chopin', '', 'Nocturnes, Op. 9', 'Nocturne in E-flat major', 'file:///chopin/2.ogg', 1, 2)")
            db.execSQL("INSERT INTO songs VALUES ('Erik Satie', '', 'Gymnopédies', 'Gymnopédie No. 1', 'file:///satie/1.ogg', 1, 1)")
            // Indexed for searching, as the library is once it's synced.
            db.execSQL("CREATE VIRTUAL TABLE songs_fts USING fts3(artist, albumartist, album, title, filename, disc, track)")
            db.execSQL("INSERT INTO songs_fts SELECT * FROM songs")
            db.execSQL("ALTER TABLE songs ADD COLUMN effective_compilation INTEGER NOT NULL DEFAULT 0")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun viewModel(
        sent: MutableList<ClementineMessage>,
        exists: Boolean = true,
        cleared: MutableList<Int> = mutableListOf(),
        syncFrom: StateFlow<RemoteRepository.Syncing> = MutableStateFlow(RemoteRepository.Syncing()),
        kept: MutableList<SyncRule> = mutableListOf(),
        tap: SongTap = SongTap.PLAY_FROM_HERE,
        onPhone: MutableList<List<String>>? = null,
    ) = LibraryViewModel(
        send = { sent += it },
        newQuery = { TestQuery() },
        io = Dispatchers.Unconfined,
        libraryExists = { exists },
        newSearchQuery = { TestSearchQuery() },
        searchLibrary = { text -> open().use { librarySearchCandidates(it, text) } },
        searchDelay = 0,
        clearPlaylist = { cleared += it },
        syncFrom = syncFrom,
        keepRules = { kept += it },
        albumsOf = { fields, values -> open().use { SyncSources.albums(it, fields, values) } },
        songTap = { tap },
        // Without [onPhone], as a Clementine that can't have a playlist for the phone.
        playOnPhonePlaylist = { songs ->
            onPhone?.add(RequestInsertUrls.newBuilder().apply(songs).urlsList.toList()) ?: false
        },
    ).also { idle() }

    @Test
    fun browsesArtistsAndTheirSongsUnderAlbums() {
        val sent = mutableListOf<ClementineMessage>()
        val library = viewModel(sent)

        var shown = library.state.value.shown!!
        assertEquals(LibraryStatus.Ready, library.state.value.status)
        assertEquals(ItemKind.ARTIST, shown.kind)
        assertEquals(listOf("Erik Satie", "Frédéric Chopin"), shown.items.map { it.listTitle })

        library.open(shown.items[1])
        idle()
        shown = library.state.value.shown!!
        assertEquals(ItemKind.SONG, shown.kind)
        assertEquals(2, shown.items.size)
        assertEquals(listOf("Nocturnes, Op. 9"), shown.sections.map { it.item.listTitle })
        assertEquals(listOf(0..1), shown.sections.map { it.range })
        assertEquals(listOf(1, 2), shown.items.map { it.track })
        // The headers say whose they are, and on what album.
        assertEquals(listOf("", ""), shown.items.map { it.listSubtitle })

        // Opening a song puts it, and those after it, on the playlist.
        library.open(shown.items[0])
        idle()
        assertEquals(listOf(MsgType.INSERT_URLS), sent.map { it.messageType })
        assertEquals(listOf("file:///chopin/1.ogg", "file:///chopin/2.ogg"), sent[0].message.requestInsertUrls.urlsList)

        // The album can still be added on its own.
        library.addToPlaylist(listOf(shown.sections[0].item))
        idle()
        assertEquals(listOf("file:///chopin/1.ogg", "file:///chopin/2.ogg"), sent[1].message.requestInsertUrls.urlsList)

        assertTrue(library.back())
        assertFalse(library.back())
    }

    @Test
    fun aSongTappedPlaysWithThoseAfterItOnThePhonesPlaylist() {
        val sent = mutableListOf<ClementineMessage>()
        val onPhone = mutableListOf<List<String>>()
        val library = viewModel(sent, onPhone = onPhone)
        val chopin = library.state.value.shown!!.items.first { it.listTitle == "Frédéric Chopin" }
        library.open(chopin)
        idle()
        val songs = library.state.value.shown!!.items

        library.open(songs[0])
        library.open(songs[1])
        library.playAll(chopin)
        // A song found by searching has nothing after it, unless its album is opened.
        library.setFilter("nocturne b")
        idle()
        val sections = library.state.value.search!!.sections
        library.openResult(sections.songs.single().toSongSelectItem(context.resources, SearchSection.SONGS, icon = { null }))
        idle()

        val first = "file:///chopin/1.ogg"
        val second = "file:///chopin/2.ogg"
        assertEquals(listOf(listOf(first, second), listOf(second), listOf(first, second), listOf(first)), onPhone)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aSongTappedPlaysWithThoseAfterItOnTheCurrentPlaylist() {
        val sent = mutableListOf<ClementineMessage>()
        val cleared = mutableListOf<Int>()
        val onPhone = mutableListOf<List<String>>()
        val library = viewModel(sent, cleared = cleared, tap = SongTap.PLAY_FROM_HERE_IN_PLAYLIST, onPhone = onPhone)
        App.Clementine.state = Clementine.State.PLAY
        library.setFilter("chopin")
        idle()
        val album = library.state.value.search!!.sections.albums.single()
        library.openResult(album.toSongSelectItem(context.resources, SearchSection.ALBUMS, icon = { null }))
        idle()
        val page = library.state.value.search!!.pages.single() as SearchPage.Opened
        library.openResult(page.level.items[1])
        library.playAllResults(page.level.opened!!)
        idle()

        assertEquals(
            listOf(listOf("file:///chopin/2.ogg"), listOf("file:///chopin/1.ogg", "file:///chopin/2.ogg")),
            sent.map { it.message.requestInsertUrls.urlsList })
        assertTrue(sent.all { it.message.requestInsertUrls.playNow })
        assertTrue(cleared.isEmpty() && onPhone.isEmpty())
    }

    @Test
    fun aSongOpenedPlaysUnlessClementineIsPlaying() {
        val sent = mutableListOf<ClementineMessage>()
        val library = viewModel(sent, tap = SongTap.ADD)
        library.open(library.state.value.shown!!.items.first { it.listTitle == "Frédéric Chopin" })
        idle()
        val song = library.state.value.shown!!.items[0]

        library.open(song)
        App.Clementine.state = Clementine.State.PAUSE
        library.open(song)
        App.Clementine.state = Clementine.State.PLAY
        library.open(song)
        // Adding without opening never plays.
        App.Clementine.state = Clementine.State.STOP
        library.addToPlaylist(listOf(song))
        idle()

        assertEquals(listOf(true, true, false, false), sent.map { it.message.requestInsertUrls.playNow })
        assertTrue(sent.all { it.message.requestInsertUrls.urlsList == listOf("file:///chopin/1.ogg") })
    }

    @Test
    fun addsSongsAsEachActionSays() {
        val sent = mutableListOf<ClementineMessage>()
        val cleared = mutableListOf<Int>()
        val library = viewModel(sent, cleared = cleared)
        val chopin = library.state.value.shown!!.items.first { it.listTitle == "Frédéric Chopin" }
        App.Clementine.state = Clementine.State.PLAY

        for (action in AddAction.entries) {
            library.addToPlaylist(listOf(chopin), action)
        }
        idle()

        val requests = sent.map { it.message.requestInsertUrls }
        // Playing already, so PLAY_IF_STOPPED doesn't play.
        assertEquals(listOf(false, false, true, false, false, true, false), requests.map { it.playNow })
        assertEquals(listOf(false, false, false, true, false, false, false), requests.map { it.enqueue })
        assertEquals(listOf(false, false, false, false, true, false, false), requests.map { it.enqueueNext })
        assertEquals(listOf("", "", "", "", "", "", "Frédéric Chopin"), requests.map { it.newPlaylistName })
        // Only REPLACE empties the playlist first.
        assertEquals(listOf(App.Clementine.playlistManager.activePlaylistId), cleared)
    }

    @Test
    fun aLongPressOffersTheWaysToAddAnItem() {
        val artist = item("Frédéric Chopin", 0)
        val done = mutableListOf<String>()
        var canPlayNext by mutableStateOf(false)
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(
                    LibraryState(LibraryStatus.Ready, listOf(BrowseLevel(null, ItemKind.ARTIST, listOf(artist)))),
                    onOpen = {},
                    onBack = {},
                    onSyncLibrary = {},
                    onAdd = { items, action -> done += items.joinToString { it.listTitle } + " " + action },
                    onDownload = {},
                    canPlayNext = canPlayNext,
                )
            }
        }

        compose.onNodeWithText("Frédéric Chopin").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_PLAY_NEXT").assertDoesNotExist()
        compose.onNodeWithTag("addMenu_PLAY_NOW").performClick()
        canPlayNext = true
        compose.onNodeWithText("Frédéric Chopin").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_PLAY_NEXT").performClick()
        compose.onNodeWithText("Frédéric Chopin").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_NEW_PLAYLIST").performClick()

        assertEquals(
            listOf("Frédéric Chopin PLAY_NOW", "Frédéric Chopin PLAY_NEXT", "Frédéric Chopin NEW_PLAYLIST"),
            done)
    }

    @Test
    fun keepsArtistsAndAlbumsOnThisPhone() {
        val syncFrom = MutableStateFlow(RemoteRepository.Syncing(supported = true, serverId = "studio", downloadsAllowed = true))
        val kept = mutableListOf<SyncRule>()
        val library = viewModel(mutableListOf(), syncFrom = syncFrom, kept = kept)

        val chopin = library.state.value.shown!!.items.first { it.listTitle == "Frédéric Chopin" }
        assertTrue(library.canKeep(chopin))
        library.keep(chopin)
        idle()
        library.open(chopin)
        idle()
        val album = library.state.value.shown!!.sections.single().item
        assertTrue(library.canKeep(album))
        library.keep(album)
        idle()
        // Songs come later: the library on the phone doesn't have Clementine's ids for them.
        assertFalse(library.canKeep(library.state.value.shown!!.items[0]))

        assertEquals(
            listOf(
                "library/artist/Fr%C3%A9d%C3%A9ric%20Chopin",
                "library/album/Fr%C3%A9d%C3%A9ric%20Chopin/Nocturnes%2C%20Op.%209",
            ),
            kept.map { it.sourceId })
        assertEquals(listOf("Frédéric Chopin", "Nocturnes, Op. 9"), kept.map { it.title })
        assertEquals(listOf("studio", "studio"), kept.map { it.serverId })
        assertEquals(listOf(RefreshPolicy.NEVER, RefreshPolicy.NEVER), kept.map { it.refreshPolicy })

        // Not while Clementine doesn't let the phone download.
        syncFrom.value = syncFrom.value.copy(downloadsAllowed = false)
        library.keep(album)
        idle()
        assertEquals(2, kept.size)
    }

    @Test
    fun keepsSmartPlaylistsOnThisPhone() {
        val syncFrom = MutableStateFlow(RemoteRepository.Syncing(supported = true, serverId = "studio", downloadsAllowed = true))
        val kept = mutableListOf<SyncRule>()
        val library = viewModel(mutableListOf(), syncFrom = syncFrom, kept = kept)

        library.keep(SmartPlaylist.newBuilder().setId("smart/library/0b6e").setName("Newest tracks").build())
        val rule = kept.single()
        assertEquals("smart/library/0b6e", rule.sourceId)
        assertEquals("Newest tracks", rule.title)
        assertEquals(SyncSourceKind.SYNC_SOURCE_KIND_SMART_PLAYLIST, rule.kind)
        // Made again each time, so it follows what it picks.
        assertEquals(RefreshPolicy.ON_CONNECT, rule.refreshPolicy)
    }

    @Test
    fun listsSmartPlaylistsInAFolderAtTheTop() {
        val artist = item("Frédéric Chopin", 0)
        val kept = mutableListOf<String>()
        val played = mutableListOf<String>()
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(
                    LibraryState(LibraryStatus.Ready, listOf(BrowseLevel(null, ItemKind.ARTIST, listOf(artist)))),
                    onOpen = {},
                    onBack = {},
                    onSyncLibrary = {},
                    onAdd = { _, _ -> },
                    onDownload = {},
                    smartPlaylists = listOf(
                        SmartPlaylist.newBuilder().setId("smart/library/0b6e").setName("Newest tracks").build(),
                    ),
                    onPlaySmartPlaylist = { smartPlaylist, action -> played += "${smartPlaylist.name} $action" },
                    onKeepSmartPlaylist = { kept += it.name },
                )
            }
        }

        compose.onNodeWithText("Newest tracks").assertDoesNotExist()
        compose.onNodeWithTag("librarySmartPlaylists").performClick()
        // Tapping one plays it, as tapping a song does.
        compose.onNodeWithText("Newest tracks").performClick()
        // A long press offers the rest: what Clementine can do with a smart playlist.
        compose.onNodeWithText("Newest tracks").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_QUEUE").assertDoesNotExist()
        compose.onNodeWithTag("addMenu_NEW_PLAYLIST").assertDoesNotExist()
        compose.onNodeWithTag("addMenu_REPLACE").performClick()
        compose.onNodeWithText("Newest tracks").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_KEEP").performClick()

        assertEquals(listOf("Newest tracks PLAY_IF_STOPPED", "Newest tracks REPLACE"), played)
        assertEquals(listOf("Newest tracks"), kept)
    }

    @Test
    fun playsASmartPlaylistAndSaysHowItWent() {
        val sent = mutableListOf<ClementineMessage>()
        val results = MutableSharedFlow<ResponseSmartPlaylistAdd>(extraBufferCapacity = 4)
        val library = LibraryViewModel(
            send = { sent += it },
            newQuery = { TestQuery() },
            io = Dispatchers.Unconfined,
            libraryExists = { true },
            smartPlaylistAddResults = results,
            playing = { true },
        )
        idle()
        val said = mutableListOf<LibraryViewModel.Message>()
        val collecting = library.viewModelScope.launch { library.messages.collect { said += it } }
        val newest = SmartPlaylist.newBuilder().setId("smart/library/0b6e").setName("Newest tracks").build()

        // Clementine is playing, so tapping it adds it.
        library.play(newest, AddAction.PLAY_IF_STOPPED)
        val request = sent.single().message
        assertEquals(MsgType.REQUEST_SMART_PLAYLIST_ADD, request.type)
        assertEquals("smart/library/0b6e", request.requestSmartPlaylistAdd.smartPlaylistId)
        assertEquals(BrowseAddAction.BROWSE_ADD_ACTION_APPEND, request.requestSmartPlaylistAdd.action)
        results.tryEmit(
            ResponseSmartPlaylistAdd.newBuilder().setSmartPlaylistId("smart/library/0b6e")
                .setResult(BrowseAddResult.BROWSE_ADD_RESULT_ADDED).build()
        )
        idle()

        library.play(newest, AddAction.REPLACE)
        assertEquals(BrowseAddAction.BROWSE_ADD_ACTION_REPLACE, sent.last().message.requestSmartPlaylistAdd.action)
        results.tryEmit(
            ResponseSmartPlaylistAdd.newBuilder().setSmartPlaylistId("smart/library/0b6e")
                .setResult(BrowseAddResult.BROWSE_ADD_RESULT_GONE).build()
        )
        idle()
        collecting.cancel()

        assertEquals(
            listOf(
                LibraryViewModel.Message.SmartPlaylistAdded(R.string.internet_added),
                LibraryViewModel.Message.SmartPlaylistAdded(R.string.internet_gone),
            ),
            said,
        )
    }

    @Test
    fun aLongPressOffersKeepingWhatCanBeKept() {
        val artist = item("Frédéric Chopin", 0)
        val kept = mutableListOf<String>()
        var canKeep by mutableStateOf(false)
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(
                    LibraryState(LibraryStatus.Ready, listOf(BrowseLevel(null, ItemKind.ARTIST, listOf(artist)))),
                    onOpen = {},
                    onBack = {},
                    onSyncLibrary = {},
                    onAdd = { _, _ -> },
                    onDownload = {},
                    canKeep = { canKeep },
                    onKeep = { kept += it.listTitle },
                )
            }
        }

        compose.onNodeWithText("Frédéric Chopin").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_KEEP").assertDoesNotExist()
        compose.onNodeWithTag("addMenu_PLAY_NOW").performClick()
        canKeep = true
        compose.onNodeWithText("Frédéric Chopin").performTouchInput { longClick() }
        compose.onNodeWithText("Keep on this phone").performClick()

        assertEquals(listOf("Frédéric Chopin"), kept)
    }

    @Test
    fun addsEverySongOfAnArtist() {
        val sent = mutableListOf<ClementineMessage>()
        val library = viewModel(sent)

        val chopin = library.state.value.shown!!.items.first { it.listTitle == "Frédéric Chopin" }
        library.addToPlaylist(listOf(chopin))
        idle()

        assertEquals(
            listOf("file:///chopin/1.ogg", "file:///chopin/2.ogg"),
            sent.single().message.requestInsertUrls.urlsList)
    }

    @Test
    fun searchesTheWholeLibraryInSections() {
        val sent = mutableListOf<ClementineMessage>()
        val library = viewModel(sent)
        // Searching from inside an artist still searches everything.
        library.open(library.state.value.shown!!.items.first { it.listTitle == "Erik Satie" })
        idle()

        library.setFilter("chopin")
        idle()
        val sections = library.state.value.search!!.sections
        assertEquals(listOf("Frédéric Chopin"), sections.artists.map { it.name })
        assertEquals(listOf("Nocturnes, Op. 9"), sections.albums.map { it.name })
        assertTrue(sections.songs.isEmpty())
        assertEquals(ItemKind.ARTIST, sections.top?.kind)

        // The artist opens to their songs, under their albums, and adds them all.
        val chopin = sections.artists.single().toSongSelectItem(context.resources, SearchSection.ARTISTS, icon = { null })
        library.openResult(chopin)
        idle()
        val page = library.state.value.search!!.pages.single() as SearchPage.Opened
        assertEquals(ItemKind.SONG, page.level.kind)
        assertEquals(2, page.level.items.size)
        assertEquals(listOf("Nocturnes, Op. 9"), page.level.sections.map { it.item.listTitle })
        library.addResults(listOf(chopin))
        idle()
        assertEquals(listOf("file:///chopin/1.ogg", "file:///chopin/2.ogg"), sent.single().message.requestInsertUrls.urlsList)

        assertTrue(library.backInResults())
        assertFalse(library.backInResults())

        // Clearing the search shows the library where it was.
        library.setFilter("")
        idle()
        assertNull(library.state.value.search)
        assertEquals("Erik Satie", library.state.value.shown!!.opened?.listTitle)
    }

    @Test
    fun aSearchedSongOpenedPlaysUnlessClementineIsPlaying() {
        val sent = mutableListOf<ClementineMessage>()
        val library = viewModel(sent, tap = SongTap.ADD)
        library.setFilter("nocturne b")
        idle()
        val song = library.state.value.search!!.sections.songs.single()
            .toSongSelectItem(context.resources, SearchSection.SONGS, icon = { null })

        App.Clementine.state = Clementine.State.STOP
        library.openResult(song)
        App.Clementine.state = Clementine.State.PLAY
        library.openResult(song)
        // Adding without opening never plays.
        App.Clementine.state = Clementine.State.STOP
        library.addResults(listOf(song))
        idle()

        assertEquals(listOf(true, false, false), sent.map { it.message.requestInsertUrls.playNow })
        assertEquals(listOf("file:///chopin/1.ogg"), sent.first().message.requestInsertUrls.urlsList)
    }

    @Test
    fun everyWordOfASearchIsAPrefix() {
        val library = viewModel(mutableListOf())

        library.setFilter("noct b-fl")
        idle()

        assertEquals(listOf("Nocturne in B-flat minor"), library.state.value.search!!.sections.songs.map { it.name })
    }

    @Test
    fun showsTheSearchResultsAndWhenThereAreNone() {
        var state by mutableStateOf(LibraryState(status = LibraryStatus.Ready, filter = "chopin", search = SearchResults(
            SearchSections.of("chopin", listOf(SearchCandidate(SearchItem(
                ItemKind.SONG, listOf("Frédéric Chopin", "Nocturnes, Op. 9", "Nocturne in B-flat minor"),
                "file:///chopin/1.ogg", "Frédéric Chopin", "Nocturnes, Op. 9",
            )))),
        )))
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(state, onOpen = {}, onBack = {}, onSyncLibrary = {}, onAdd = { _, _ -> }, onDownload = {})
            }
        }
        compose.onNodeWithTag("librarySections").assertIsDisplayed()
        compose.onNodeWithText("Artist").assertIsDisplayed()

        state = state.copy(filter = "nothing", search = SearchResults())
        compose.onNodeWithTag("libraryNoResults").assertIsDisplayed()
    }

    @Test
    fun aLibraryThatCouldntBeDownloadedSaysWhy() {
        val reason = DownloaderResult(0, DownloaderResult.DownloadResult.NETWORK_NOT_ALLOWED)
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(LibraryState(LibraryStatus.Failed(reason)), {}, {}, {}, { _, _ -> }, {})
            }
        }

        compose.onNodeWithText(context.getString(R.string.library_download_failed)).assertIsDisplayed()
        compose.onNodeWithText(reason.getMessage(context)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.library_pull_to_retry)).assertIsDisplayed()
    }

    private fun item(title: String, level: Int) = SongSelectItem().apply {
        listTitle = title
        listSubtitle = "1 item"
        this.level = level
        selection = arrayOf(title)
    }

    @Test
    fun anOpenedItemOffersToAddOrDownloadAllOfIt() {
        val album = item("Nocturnes, Op. 9", 1)
        val songs = listOf(item("Nocturne in B-flat minor", 2), item("Nocturne in E-flat major", 2))
        val done = mutableListOf<String>()
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(
                    LibraryState(LibraryStatus.Ready, listOf(BrowseLevel(album, ItemKind.SONG, songs))),
                    onOpen = { done += "open ${it.listTitle}" },
                    onBack = { done += "back" },
                    onSyncLibrary = {},
                    onAdd = { items, action -> done += "add " + items.joinToString { it.listTitle } + " " + action },
                    onDownload = { items -> done += "download " + items.joinToString { it.listTitle } },
                )
            }
        }

        compose.onNodeWithTag("libraryTitle").assertTextEquals("Nocturnes, Op. 9")
        compose.onNodeWithTag("libraryAddAll").performClick()
        compose.onNodeWithText("Nocturne in E-flat major").performClick()
        compose.onNodeWithText("Nocturne in B-flat minor").performTouchInput { longClick() }
        compose.onNodeWithTag("addMenu_SELECT").performClick()
        compose.onNodeWithTag("librarySelection").assertIsDisplayed()
        compose.onNodeWithTag("libraryDownload").performClick()
        compose.onNodeWithTag("libraryBack").performClick()

        assertEquals(
            listOf(
                "add Nocturnes, Op. 9 APPEND",
                "open Nocturne in E-flat major",
                "download Nocturne in B-flat minor",
                "back",
            ),
            done)
    }

    @Test
    fun anAlbumsHeaderOffersWhatTheAlbumDid() {
        val songs = (1..4).map { item("Song $it", 2) }
        val level = BrowseLevel(
            item("Frédéric Chopin", 0), ItemKind.SONG, songs,
            listOf(
                BrowseSection(item("Nocturnes", 1), ItemKind.ALBUM, 0..1),
                BrowseSection(item("Préludes", 1), ItemKind.ALBUM, 2..3),
            ),
        )
        val done = mutableListOf<String>()
        fun inHeader(album: String, tag: String) = hasTestTag(tag) and hasAnySibling(hasText(album))
        fun names(items: List<SongSelectItem>) = items.joinToString { it.listTitle }
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(
                    LibraryState(LibraryStatus.Ready, listOf(level)),
                    onOpen = { done += "open ${it.listTitle}" },
                    onBack = {},
                    onSyncLibrary = {},
                    onAdd = { items, action -> done += "add ${names(items)} $action" },
                    onDownload = { done += "download ${names(it)}" },
                    canKeep = { it.level == 1 },
                    onKeep = { done += "keep ${it.listTitle}" },
                )
            }
        }

        compose.onNodeWithText("Song 3").performClick()
        for (choice in listOf("PLAY_NOW", "DOWNLOAD", "KEEP")) {
            compose.onNode(inHeader("Préludes", "sectionMenu")).performClick()
            compose.onNodeWithTag("addMenu_$choice").performClick()
        }
        // Selecting an album selects its songs; more can be selected, by song or by album.
        compose.onNode(inHeader("Préludes", "sectionMenu")).performClick()
        compose.onNodeWithTag("addMenu_SELECT").performClick()
        compose.onNode(inHeader("Préludes", "sectionSelect")).assertIsOn()
        compose.onNodeWithText("Song 1").performClick()
        compose.onNode(inHeader("Nocturnes", "sectionSelect")).assertIsOff().performClick()
        compose.onNode(inHeader("Nocturnes", "sectionSelect")).assertIsOn()
        compose.onNode(inHeader("Préludes", "sectionSelect")).performClick()
        compose.onNodeWithTag("libraryAdd").performClick()

        assertEquals(
            listOf(
                "open Song 3",
                "add Préludes PLAY_NOW",
                "download Préludes",
                "keep Préludes",
                "add Song 1, Song 2 APPEND",
            ),
            done)
    }

    @Test
    fun anAlbumsHeaderHasItsCoverWhenThePhoneHasIt() {
        fun album(name: String) = item(name, 1).apply { album = name }
        val level = BrowseLevel(
            item("Frédéric Chopin", 0), ItemKind.SONG, (1..2).map { item("Song $it", 2).apply { listSubtitle = "" } },
            listOf(
                BrowseSection(album("Nocturnes"), ItemKind.ALBUM, 0..0),
                BrowseSection(album("Préludes"), ItemKind.ALBUM, 1..1),
            ),
        )
        val cover = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val covers = AlbumCovers { title, artists ->
            cover.takeIf { title == "Préludes" && "Frédéric Chopin" in artists }
        }
        compose.setContent {
            CompositionLocalProvider(LocalAlbumCovers provides covers) {
                ClementineTheme(dynamicColor = false) {
                    LibraryContent(
                        LibraryState(LibraryStatus.Ready, listOf(level)),
                        onOpen = {}, onBack = {}, onSyncLibrary = {}, onAdd = { _, _ -> }, onDownload = {},
                    )
                }
            }
        }

        compose.onNode(hasTestTag("sectionCover") and hasAnySibling(hasText("Préludes"))).assertIsDisplayed()
        compose.onNode(hasTestTag("sectionCover") and hasAnySibling(hasText("Nocturnes"))).assertDoesNotExist()
        // Small, so a long album fits on the screen.
        compose.onNodeWithText("Song 1").assertHeightIsEqualTo(40.dp)
    }

    @Test
    fun anAlbumsHeaderHasItsCoverFromClementine() {
        val level = BrowseLevel(
            item("Frédéric Chopin", 0), ItemKind.SONG,
            (0..5).map { item("Song $it", 2).apply { url = "file:///$it.ogg" } },
            (0..5).map { BrowseSection(item("Album $it", 1).apply { album = "Album $it" }, ItemKind.ALBUM, it..it) },
        )
        val cover = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val asked = mutableMapOf<String, List<String>>()
        val covers = object : AlbumCovers {
            override suspend fun cover(title: String, artists: List<String>) = null

            override fun libraryCover(songUrl: String, ahead: List<String>): Flow<ImageBitmap> {
                asked[songUrl] = ahead
                return if (songUrl == "file:///1.ogg") flowOf(cover) else emptyFlow()
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalAlbumCovers provides covers) {
                ClementineTheme(dynamicColor = false) {
                    LibraryContent(
                        LibraryState(LibraryStatus.Ready, listOf(level)),
                        onOpen = {}, onBack = {}, onSyncLibrary = {}, onAdd = { _, _ -> }, onDownload = {},
                    )
                }
            }
        }

        compose.onNode(hasTestTag("sectionCover") and hasAnySibling(hasText("Album 1"))).assertIsDisplayed()
        compose.onNode(hasTestTag("sectionCover") and hasAnySibling(hasText("Album 0"))).assertDoesNotExist()
        // The next few are asked for before they're scrolled to.
        assertEquals(listOf("file:///1.ogg", "file:///2.ogg", "file:///3.ogg"), asked["file:///0.ogg"])
    }

    /** A library that syncs, as [onSync] is told, from a Clementine that's [connected]. */
    private fun syncingViewModel(
        exists: () -> Boolean,
        connected: () -> Boolean = { true },
        io: CoroutineDispatcher = Dispatchers.Unconfined,
        onSync: (OnLibraryDownloadListener) -> Unit,
    ) = LibraryViewModel(
        send = {},
        newQuery = { TestQuery() },
        io = io,
        startSync = { onSync(it); null },
        connected = connected,
        libraryExists = exists,
    )

    private fun result(result: DownloaderResult.DownloadResult) = DownloaderResult(0, result)

    @Test
    fun artistRowsShowFullBleedCircularPhotosAndBackgroundFillTracksList() {
        val various = item("Various artists", 0).apply { selection = arrayOf(DynamicSongQuery.VARIOUS_ARTISTS) }
        val artists = listOf(various) + (0..12).map { item("Artist $it", 0) }
        val photo = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val asked = mutableMapOf<String, List<String>>()
        val backgroundHistory = mutableListOf<List<String>>()
        val artistImages = object : ArtistImages {
            override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> {
                asked[artist] = ahead
                return if (artist == "Artist 0") flowOf(photo) else emptyFlow()
            }

            override fun setBackgroundArtists(artists: List<String>) {
                backgroundHistory += artists
            }
        }
        var level by mutableStateOf(BrowseLevel(null, ItemKind.ARTIST, artists))
        compose.setContent {
            CompositionLocalProvider(LocalArtistImages provides artistImages) {
                ClementineTheme(dynamicColor = false) {
                    LibraryContent(
                        LibraryState(LibraryStatus.Ready, listOf(level)),
                        onOpen = {}, onBack = {}, onSyncLibrary = {}, onAdd = { _, _ -> }, onDownload = {},
                    )
                }
            }
        }

        // Artist 0 shows a full-bleed 40dp circular photo; Artist 1 and Various artists fall back to ic_person.
        val artist0Image = compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Artist 0"))),
            useUnmergedTree = true,
        )
        artist0Image.assertIsDisplayed()
        artist0Image.assertWidthIsEqualTo(40.dp)
        artist0Image.assertHeightIsEqualTo(40.dp)
        compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Artist 1"))),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Various artists"))),
            useUnmergedTree = true,
        ).assertDoesNotExist()

        // Various artists is skipped from requests and background fill; lookahead asks for the next 10 artists.
        assertFalse(DynamicSongQuery.VARIOUS_ARTISTS in asked)
        assertEquals((1..10).map { "Artist $it" }, asked["Artist 0"])
        assertEquals(listOf((0..12).map { "Artist $it" }), backgroundHistory)

        // Opening an artist clears background fill and shows the artist's photo in the header.
        level = BrowseLevel(
            item("Artist 0", 0),
            ItemKind.SONG,
            listOf(item("Song 1", 2)),
            openedKind = ItemKind.ARTIST,
        )
        compose.waitForIdle()
        compose.onNodeWithTag("artistHeaderImage").assertIsDisplayed()
        assertEquals(emptyList<String>(), backgroundHistory.last())
    }

    @Test
    fun searchProviderIconStays24DpWhileArtistPhotoFillsTile() {
        val image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                androidx.compose.foundation.layout.Column {
                    BrowseTile(R.drawable.ic_music_note, playable = false, image = image, imageTag = "providerIcon")
                    BrowseTile(R.drawable.ic_person, playable = false, image = image, fillImage = true, imageTag = "artistPhoto")
                }
            }
        }
        compose.onNodeWithTag("providerIcon").assertWidthIsEqualTo(24.dp)
        compose.onNodeWithTag("providerIcon").assertHeightIsEqualTo(24.dp)
        compose.onNodeWithTag("artistPhoto").assertWidthIsEqualTo(40.dp)
        compose.onNodeWithTag("artistPhoto").assertHeightIsEqualTo(40.dp)
    }

    @Test
    fun visibleArtistTilesRevalidateOnReconnectAndClearOnOlderServer() {
        val photo = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val connectionId = MutableStateFlow(1)
        var currentPhoto: ImageBitmap? = photo
        var imageCalls = 0
        val artistImages = object : ArtistImages {
            override val connectionId: StateFlow<Int> = connectionId

            override fun cached(artist: String): ImageBitmap? = currentPhoto

            override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> {
                imageCalls++
                return currentPhoto?.let { flowOf(it) } ?: emptyFlow()
            }
        }
        val level = BrowseLevel(null, ItemKind.ARTIST, listOf(item("Artist 0", 0)))
        compose.setContent {
            CompositionLocalProvider(LocalArtistImages provides artistImages) {
                ClementineTheme(dynamicColor = false) {
                    LibraryContent(
                        LibraryState(LibraryStatus.Ready, listOf(level)),
                        onOpen = {}, onBack = {}, onSyncLibrary = {}, onAdd = { _, _ -> }, onDownload = {},
                    )
                }
            }
        }

        val tile = compose.onNode(
            hasTestTag("artistImage") and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Artist 0"))),
            useUnmergedTree = true,
        )
        tile.assertIsDisplayed()
        assertEquals(1, imageCalls)

        // Reconnecting to the same server bumps connectionId and re-triggers collection for revalidation.
        connectionId.value = 2
        compose.waitForIdle()
        tile.assertIsDisplayed()
        assertEquals(2, imageCalls)

        // Switching to an older Clementine without artist images clears the tile back to ic_person.
        currentPhoto = null
        connectionId.value = 3
        compose.waitForIdle()
        tile.assertDoesNotExist()
        assertEquals(3, imageCalls)
    }

    @Test
    fun syncsTheLibraryWhenShownKeepingTheOldOneMeanwhile() {
        val syncs = mutableListOf<OnLibraryDownloadListener>()
        val library = syncingViewModel(exists = { true }) { syncs += it }
        idle()
        // Not until the library is shown.
        assertTrue(syncs.isEmpty())
        library.onShown()
        idle()

        // Syncing straight away, with the library on the phone still there to browse.
        assertTrue(library.state.value.status is LibraryStatus.Syncing)
        assertEquals(listOf("Erik Satie", "Frédéric Chopin"), library.state.value.shown!!.items.map { it.listTitle })

        syncs.single().OnLibraryDownloadFinished(result(DownloaderResult.DownloadResult.SUCCESSFUL))
        idle()
        assertEquals(LibraryStatus.Ready, library.state.value.status)
        assertEquals(2, library.state.value.shown!!.items.size)

        // Up to date: showing it again doesn't sync again.
        library.onShown()
        idle()
        assertEquals(1, syncs.size)
    }

    @Test
    fun whatsOpenedWhileASyncFinishesStaysOpen() {
        var listener: OnLibraryDownloadListener? = null
        // Reads of the library run when this says, to interleave them as they can on a phone.
        val io = QueuedDispatcher()
        val library = syncingViewModel(exists = { true }, io = io) { listener = it }
        fun settle() {
            repeat(3) {
                io.runAll()
                idle()
            }
        }
        library.onShown()
        settle()

        // Chopin is tapped just as the sync finishes: the refresh starts reading before Chopin's
        // songs are shown, and finishes after.
        library.open(library.state.value.shown!!.items.single { it.listTitle == "Frédéric Chopin" })
        listener!!.OnLibraryDownloadFinished(result(DownloaderResult.DownloadResult.SUCCESSFUL))
        settle()

        assertEquals(LibraryStatus.Ready, library.state.value.status)
        assertEquals("Frédéric Chopin", library.state.value.shown!!.opened?.listTitle)
    }

    @Test
    fun aFailedFirstSyncSaysWhyAndIsTriedAgainWhenShownAgain() {
        val syncs = mutableListOf<OnLibraryDownloadListener>()
        val library = syncingViewModel(exists = { false }) { syncs += it }
        library.onShown()
        idle()
        assertTrue(library.state.value.status is LibraryStatus.Syncing)

        val failure = result(DownloaderResult.DownloadResult.CONNECTION_ERROR)
        syncs.single().OnLibraryDownloadFinished(failure)
        idle()
        assertEquals(LibraryStatus.Failed(failure), library.state.value.status)

        library.onShown()
        idle()
        assertTrue(library.state.value.status is LibraryStatus.Syncing)
        assertEquals(2, syncs.size)
    }

    @Test
    fun aFailedUpdateKeepsTheLibraryAndSaysWhy() {
        var listener: OnLibraryDownloadListener? = null
        val library = syncingViewModel(exists = { true }) { listener = it }
        val said = mutableListOf<LibraryViewModel.Message>()
        library.viewModelScope.launch { library.messages.collect { said += it } }
        library.onShown()
        idle()

        val failure = result(DownloaderResult.DownloadResult.CONNECTION_ERROR)
        listener!!.OnLibraryDownloadFinished(failure)
        idle()
        assertEquals(LibraryStatus.Ready, library.state.value.status)
        assertEquals(listOf<LibraryViewModel.Message>(LibraryViewModel.Message.SyncFailed(failure)), said)
    }

    @Test
    fun syncsOnceConnected() {
        var connected = false
        var syncs = 0
        val library = syncingViewModel(exists = { false }, connected = { connected }) { syncs++ }
        library.onShown()
        idle()
        assertEquals(0, syncs)
        assertEquals(LibraryStatus.Missing, library.state.value.status)

        connected = true
        library.onShown()
        idle()
        assertEquals(1, syncs)
    }

    @Test
    fun goingBackShowsTheListWhereItWasLeft() {
        val artists = (1..60).map { item("Artist $it", 0) }
        val albums = listOf(item("Album", 1))
        var state by mutableStateOf(LibraryState(LibraryStatus.Ready, listOf(BrowseLevel(null, ItemKind.ARTIST, artists))))
        compose.setContent {
            ClementineTheme(dynamicColor = false) {
                LibraryContent(state, {}, {}, {}, { _, _ -> }, {})
            }
        }
        compose.onNodeWithTag("library").performScrollToIndex(45)
        compose.onNodeWithText("Artist 46").assertIsDisplayed()

        // An artist opened starts at the top of its albums...
        state = state.copy(levels = state.levels + BrowseLevel(artists[45], ItemKind.ALBUM, albums))
        compose.onNodeWithText("Album").assertIsDisplayed()

        // ...and going back returns to the artists where they were left.
        state = state.copy(levels = state.levels.dropLast(1))
        compose.onNodeWithText("Artist 46").assertIsDisplayed()
        compose.onNodeWithText("Artist 1").assertDoesNotExist()
    }
}

/** Runs what's dispatched to it only when told, in order. */
private class QueuedDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue += block
    }

    fun runAll() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }
}
