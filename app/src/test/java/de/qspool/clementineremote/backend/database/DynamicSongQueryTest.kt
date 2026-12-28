package de.qspool.clementineremote.backend.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The library lists names in order for the phone's language, whatever their case or accents. */
@RunWith(RobolectricTestRunner::class)
class DynamicSongQueryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val database = File(context.cacheDir, "sorting-test.db")

    /** ASC or DESC. Read by the query's constructor, so not a constructor argument of its own. */
    private var order = "ASC"

    private inner class Query : DynamicSongQuery(context) {
        override fun getSelectedFields() = arrayOf("artist", "album", "title")
        override fun getSorting(): String = order
        override fun getTable() = "songs"
        override fun getReadableDatabase(): SQLiteDatabase =
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY)
    }

    @Before
    fun setUp() {
        database.delete()
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL("CREATE TABLE songs (artist TEXT, album TEXT, title TEXT, filename TEXT, disc INTEGER, track INTEGER)")
            for ((artist, album) in listOf(
                "ZZ Top" to "Eliminator", "abba" to "arrival", "Érik Satie" to "Gymnopédies", "Blondie" to "Parallel Lines",
            )) {
                db.execSQL("INSERT INTO songs VALUES (?, ?, 'Song', 'file:///song', 1, 1)", arrayOf(artist, album))
            }
            db.execSQL("INSERT INTO songs VALUES ('Various', 'zebra', 'Song', 'file:///song', 1, 1)")
            // Names differing only in case, the lower-case one first, so their order doesn't come
            // from the rows'.
            db.execSQL("INSERT INTO songs VALUES ('Various', 'apple', 'Song', 'file:///song', 1, 1)")
            db.execSQL("INSERT INTO songs VALUES ('Various', 'Été', 'Song', 'file:///song', 1, 3)")
            db.execSQL("INSERT INTO songs VALUES ('Various', 'Apple', 'Song', 'file:///song', 1, 1)")
            // An album's songs, in disc and track order whatever their names.
            db.execSQL("INSERT INTO songs VALUES ('Various', 'Été', 'b second', 'file:///song', 1, 2)")
            db.execSQL("INSERT INTO songs VALUES ('Various', 'Été', 'A first', 'file:///song', 1, 1)")
        }
    }

    @After
    fun tearDown() {
        database.delete()
    }

    /** The names at the query's current level, in the order it lists them. */
    private fun names(query: DynamicSongQuery): List<String> {
        query.openDatabase()
        try {
            return query.selectData().map { it.listTitle }
        } finally {
            query.closeDatabase()
        }
    }

    @Test
    fun sortsIgnoringCaseAndAccents() {
        assertEquals(listOf("abba", "Blondie", "Érik Satie", "Various", "ZZ Top"), names(Query()))
    }

    @Test
    fun sortsAnArtistsAlbumsIgnoringCaseAndAccents() {
        val query = Query().apply {
            level = 1
            selection = arrayOf("Various")
        }
        assertEquals(listOf("Apple", "apple", "Été", "zebra"), names(query))
    }

    @Test
    fun keepsAnAlbumsSongsInTrackOrder() {
        val query = Query().apply {
            level = 2
            selection = arrayOf("Various", "Été")
        }
        assertEquals(listOf("A first", "b second", "Song"), names(query))
    }

    @Test
    fun sortsBackwardsIgnoringCase() {
        order = "DESC"
        assertEquals(listOf("ZZ Top", "Various", "Érik Satie", "Blondie", "abba"), names(Query()))
        val albums = Query().apply {
            level = 1
            selection = arrayOf("Various")
        }
        assertEquals(listOf("zebra", "Été", "apple", "Apple"), names(albums))
    }

    /** Replaces the songs with [songs]: artist, album, title, URL, disc and track. */
    private fun setSongs(vararg songs: List<Any?>) {
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("DELETE FROM songs")
            for (song in songs) {
                db.execSQL("INSERT INTO songs VALUES (?, ?, ?, ?, ?, ?)", song.toTypedArray())
            }
        }
    }

    @Test
    fun listsNamesInClementinesOrder() {
        val names = listOf(
            "10cc", "Air", "? and the Mysterians", "Beach House", "The Beatles", "Beck", "Thelonious Monk",
            "A Tribe Called Quest", "\"Weird Al\" Yankovic", "The Zombies",
        )
        val shuffled = names.sorted() + listOf(DynamicSongQuery.VARIOUS_ARTISTS, "", "!!!")
        setSongs(*shuffled.map { listOf(it, it, "Song", "file:///song", 1, 1) }.toTypedArray())
        val various = context.getString(R.string.various_artists)
        val unknown = context.getString(R.string.unknown)
        assertEquals(listOf("!!!", unknown, various) + names, names(Query()))
        order = "DESC"
        assertEquals(listOf(various) + names.reversed() + unknown + "!!!", names(Query()))
    }

    @Test
    fun listsSongsByAlbumThenNumber() {
        setSongs(
            listOf("A", "Second", "s1", "file:///1", 1, 1),
            listOf("A", "The First", "f2", "file:///2", 1, 2),
            listOf("A", "The First", "f1", "file:///5", 1, 1),
            listOf("A", "The First", "disc 2", "file:///0", 2, 1),
            // None has a number.
            listOf("A", "The First", "fb", "file:///4", -1, -1),
            listOf("A", "The First", "fc", "file:///6", null, null),
            listOf("A", "The First", "fa", "file:///3", 0, 0),
        )
        val songs = listOf("fa", "fb", "fc", "f1", "f2", "disc 2", "s1")
        fun query() = Query().apply {
            level = 2
            selection = arrayOf("A")
        }
        assertEquals(songs, names(query()))
        order = "DESC"
        assertEquals(songs.reversed(), names(query()))
    }

    @Test
    fun songSelectItemPreservesPercentHashAndQuestionMarksInUrl() {
        val item = SongSelectItem()
        val raw = "file:///music/100% Real #1?take=2.mp3"
        item.url = raw
        assertEquals(raw, item.url)
    }
}
