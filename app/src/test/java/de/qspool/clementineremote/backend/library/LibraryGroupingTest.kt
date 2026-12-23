package de.qspool.clementineremote.backend.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.ui.browse.BrowseLevel
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.SongBrowser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The library groups artists as Clementine does: by album artist (the artist where there's none),
 * with the albums Clementine finds are compilations under Various artists.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryGroupingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val database = File(context.cacheDir, "grouping-test.db")

    /** The fields grouped by. Read by the query's constructor, so not a constructor argument of its own. */
    private var fields = emptyArray<String>()

    /** The library grouped by [fields], as [LibraryQuery] groups it. */
    private inner class Query : DynamicSongQuery(context) {
        override fun getSelectedFields() = fields
        override fun getSorting() = "ASC"
        override fun getTable() = "songs"
        override fun getExpression(field: String): String = LibraryQuery.expression(field)
        override fun getReadableDatabase(): SQLiteDatabase =
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY)
    }

    @Before
    fun setUp() {
        database.delete()
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL(
                "CREATE TABLE songs (artist TEXT, albumartist TEXT, album TEXT, title TEXT, filename TEXT, " +
                    "disc INTEGER, track INTEGER, effective_compilation INTEGER, year INTEGER DEFAULT 1982, " +
                    "genre TEXT DEFAULT 'Rock')",
            )
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('Blur', '', 'Parklife', 'Girls & Boys', 'file:///1', 1, 1, 0)")
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('David Bowie', 'Queen', 'Hot Space', 'Under Pressure', 'file:///2', 1, 11, 0)")
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('Queen', 'Queen', 'Hot Space', 'Staying Power', 'file:///3', 1, 1, 0)")
            // A compilation, with an album artist, that Clementine finds is one.
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('Blur', 'Various', 'Now 30', 'Country House', 'file:///4', 1, 1, 1)")
            // Songs whose tags Clementine took from their file names ("01 - Title.mp3"), so each has
            // an artist of its own, and Clementine finds their album is a compilation.
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('01', '', 'Powerage', 'Rock n Roll Damnation', 'file:///5', 1, 1, 1)")
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('02', '', 'Powerage', 'Down Payment Blues', 'file:///6', 1, 2, 1)")
        }
    }

    @After
    fun tearDown() {
        database.delete()
    }

    private fun names(fields: Array<String>, level: Int = 0, vararg selection: String): List<String> {
        this.fields = fields
        val query = Query()
        query.level = level
        query.selection = arrayOf(*selection)
        query.openDatabase()
        try {
            return query.selectData().map { it.listTitle }
        } finally {
            query.closeDatabase()
        }
    }

    @Test
    fun groupsByAlbumArtistWithCompilationsUnderVariousArtistsFirst() {
        val fields = arrayOf("albumartist", "album", "title")
        assertEquals(listOf("Various artists", "Blur", "Queen"), names(fields))
        assertEquals(listOf("Now 30", "Powerage"), names(fields, 1, DynamicSongQuery.VARIOUS_ARTISTS))
        assertEquals(listOf("Parklife"), names(fields, 1, "Blur"))
        assertEquals(
            listOf("Rock n Roll Damnation", "Down Payment Blues"),
            names(fields, 2, DynamicSongQuery.VARIOUS_ARTISTS, "Powerage"),
        )
    }

    @Test
    fun groupsByArtistWithCompilationsUnderVariousArtists() {
        val fields = arrayOf("artist", "album", "title")
        assertEquals(listOf("Various artists", "Blur", "David Bowie", "Queen"), names(fields))
        assertEquals(listOf("Parklife"), names(fields, 1, "Blur"))
    }

    /** The artist [name] opened, with the library grouped by [fields]. */
    private fun opened(fields: Array<String>, name: String): BrowseLevel {
        this.fields = fields
        val browser = SongBrowser { Query() }
        return browser.level(browser.level(null).items.first { it.listTitle == name })
    }

    private fun BrowseLevel.headers() = sections.map { it.item.listTitle }

    /** The second lines of the items under [name] (the top level for null), by their names. */
    private fun counts(vararg fields: String, name: String? = null): Map<String, String> {
        val level = if (name != null) opened(arrayOf(*fields), name) else {
            this.fields = arrayOf(*fields)
            SongBrowser { Query() }.level(null)
        }
        return level.items.associate { it.listTitle to it.listSubtitle }
    }

    @Test
    fun countsWhatEachItemOpensTo() {
        val albumArtists = mapOf("Various artists" to "2 albums", "Blur" to "1 song", "Queen" to "2 songs")
        assertEquals(albumArtists, counts("albumartist", "album", "title"))
        assertEquals(
            mapOf("Now 30" to "1 song", "Powerage" to "2 songs"),
            counts("albumartist", "album", "title", name = "Various artists"),
        )

        val artists = mapOf("Blur" to "1 song", "David Bowie" to "1 song", "Queen" to "1 song")
        assertEquals(artists + ("Various artists" to "2 albums"), counts("artist", "album", "title"))
        assertEquals(artists + ("Various artists" to "1 year"), counts("artist", "year", "title"))
        assertEquals(artists + ("Various artists" to "3 songs"), counts("artist", "title"))

        assertEquals(mapOf("Rock" to "4 albums"), counts("genre", "album", "title"))
        assertEquals(mapOf("Rock" to "4 artists"), counts("genre", "artist", "album", "title"))
        assertEquals(
            artists + ("Various artists" to "2 albums"),
            counts("genre", "artist", "album", "title", name = "Rock"),
        )
    }

    @Test
    fun countsSongsWithTheSameTitle() {
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO songs (artist, albumartist, album, title, filename, disc, track, effective_compilation) VALUES ('Blur', '', 'Live', 'Girls & Boys', 'file:///7', 1, 1, 0)")
        }
        assertEquals("2 songs", counts("artist", "album", "title")["Blur"])
        assertEquals("2 songs", counts("artist", "title")["Blur"])
    }

    @Test
    fun anArtistOpensToTheirSongsUnderAlbums() {
        val level = opened(arrayOf("albumartist", "album", "title"), "Queen")
        assertEquals(ItemKind.SONG, level.kind)
        assertEquals(listOf("Hot Space"), level.headers())
        assertEquals(listOf("Staying Power", "Under Pressure"), level.items.map { it.listTitle })
        // Another artist's song on the album says whose it is.
        assertEquals(listOf("", "David Bowie"), level.items.map { it.listSubtitle })
        assertEquals(listOf(1, 11), level.items.map { it.track })
    }

    @Test
    fun variousArtistsOpensToItsAlbums() {
        val level = opened(arrayOf("albumartist", "album", "title"), "Various artists")
        assertEquals(ItemKind.ALBUM, level.kind)
        assertEquals(listOf("Now 30", "Powerage"), level.items.map { it.listTitle })
        assertEquals(emptyList<String>(), level.headers())
    }

    @Test
    fun anArtistOpensToTheirSongsUnderYears() {
        val level = opened(arrayOf("artist", "year", "title"), "Queen")
        assertEquals(listOf("1982"), level.headers())
        assertEquals(listOf("Hot Space"), level.items.map { it.listSubtitle })
    }

    @Test
    fun genresStillOpenToTheLevelBelow() {
        val albums = opened(arrayOf("genre", "album", "title"), "Rock")
        assertEquals(ItemKind.ALBUM, albums.kind)
        assertEquals(emptyList<String>(), albums.headers())

        val artists = opened(arrayOf("genre", "artist", "album", "title"), "Rock")
        assertEquals(ItemKind.ARTIST, artists.kind)
        val queen = SongBrowser { Query() }.level(artists.items.first { it.listTitle == "Queen" })
        assertEquals(listOf("Hot Space"), queen.headers())
        assertEquals(listOf("Staying Power"), queen.items.map { it.listTitle })
    }
}
