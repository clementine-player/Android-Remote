package de.qspool.clementineremote.backend.library

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The library comes from Clementine, so nothing in it may change what the app runs. */
@RunWith(RobolectricTestRunner::class)
class LibraryDatabaseHelperTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun takesColumnNamesAsTheyAre() {
        val file = folder.newFile("library.db")
        val name = "x\"); DROP TABLE songs; --"
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "CREATE TABLE songs (title, artist, album, unavailable, \"" + name.replace("\"", "\"\"") + "\")",
            )
            db.execSQL("INSERT INTO songs VALUES ('Song', 'Artist', 'Album', 0, 'y')")
            db.execSQL("INSERT INTO songs VALUES ('Gone', 'Artist', 'Album', 1, 'y')")
        }

        LibraryDatabaseHelper().optimizeTable(file)

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT * FROM songs_fts WHERE songs_fts MATCH 'title:song'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.count)
                assertEquals(name, cursor.getColumnName(4))
            }
        }
    }

    @Test
    fun refusesTriggers() {
        val file = folder.newFile("library.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE songs (title, artist, album, unavailable)")
            db.execSQL("CREATE TABLE junk (a)")
            db.execSQL("CREATE TRIGGER t DELETE ON songs BEGIN INSERT INTO junk VALUES (1); END")
        }
        assertThrows(SQLiteException::class.java) { LibraryDatabaseHelper().optimizeTable(file) }
    }
}
