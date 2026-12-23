package de.qspool.clementineremote.ui.browse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.covers.LibraryCovers
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.sync.Syncer
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Finds the covers of albums, for their headers. */
fun interface AlbumCovers {
    /** The cover on the phone of the album [title] by any of [artists], or null if there's none. */
    suspend fun cover(title: String, artists: List<String>): ImageBitmap?

    /**
     * The cover of the album of [songUrl] in Clementine's library, as it comes. The covers of the
     * songs [ahead] are likely to be wanted next.
     */
    fun libraryCover(songUrl: String, ahead: List<String>): Flow<ImageBitmap> = emptyFlow()
}

/** The covers the headers show; none unless a screen provides them. */
val LocalAlbumCovers = staticCompositionLocalOf { AlbumCovers { _, _ -> null } }

/**
 * Gives the lists of [content], which show Clementine's library or search results, its albums'
 * covers, and marks the song it's playing.
 */
@Composable
internal fun LibraryLists(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val covers = remember { PhoneAlbumCovers(context, RemoteRepository.covers) }
    val artistImages = remember { PhoneArtistImages(RemoteRepository.artistImages) }
    CompositionLocalProvider(
        LocalAlbumCovers provides covers,
        LocalArtistImages provides artistImages,
    ) { MarkPlayingSong(content) }
}

/**
 * The covers of albums with songs on this phone, downloaded or kept, and with [library], of those
 * in Clementine's library.
 */
class PhoneAlbumCovers(private val context: Context, private val library: LibraryCovers? = null) : AlbumCovers {
    /** An album's song on this phone: its file, and the cover Clementine sent with it, if it did. */
    private class Song(val file: Uri, val art: Uri?)

    private val mutex = Mutex()
    private var songs: Map<Pair<String, String>, Song> = emptyMap()
    private var listedAt: Long? = null

    override suspend fun cover(title: String, artists: List<String>): ImageBitmap? {
        if (title.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val songs = mutex.withLock {
                // An artist's headers all ask at once. Songs downloaded since show up soon enough.
                val now = SystemClock.elapsedRealtime()
                if (listedAt?.let { now - it < LISTED_FOR_MILLIS } != true) {
                    songs = list()
                    listedAt = now
                }
                songs
            }
            artists.firstNotNullOfOrNull { songs[title to it] }?.let(::read)?.asImageBitmap()
        }
    }

    override fun libraryCover(songUrl: String, ahead: List<String>): Flow<ImageBitmap> =
        library?.covers(songUrl, ahead)?.mapNotNull { decode(it)?.asImageBitmap() }?.flowOn(Dispatchers.IO) ?: emptyFlow()

    @WorkerThread
    private fun list(): Map<Pair<String, String>, Song> = buildMap {
        for (song in DownloadManager.getInstance(context).storedSongs) {
            // Without tags, they're in the folders "Artist/Album/", as Downloads shows them.
            val folders = song.relativeDir.split('/').filter { it.isNotEmpty() }
            val album = song.album ?: folders.getOrNull(1).orEmpty()
            getOrPut(album to (song.artist ?: folders.firstOrNull().orEmpty())) { Song(song.uri, art = null) }
        }
        for (song in Syncer.allSongs()) {
            getOrPut(song.album to song.artist) { Song(song.uri, song.art) }
        }
    }

    @WorkerThread
    private fun read(song: Song): Bitmap? = (song.art?.let(::bytes) ?: embedded(song.file))?.let(::decode)

    @WorkerThread
    private fun decode(data: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        // Covers can be thousands of pixels wide, and a header shows them small.
        val options = BitmapFactory.Options().apply {
            inSampleSize = (minOf(size.outWidth, size.outHeight) / COVER_PIXELS).coerceAtLeast(1)
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    private fun bytes(uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (e: IOException) {
        Log.w(TAG, "Couldn't read the cover $uri", e)
        null
    }

    /** The cover in a song's own file. */
    private fun embedded(file: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, file)
            retriever.embeddedPicture
        } catch (e: RuntimeException) {
            // How it says that it can't open or understand a file.
            Log.w(TAG, "Couldn't read the cover in $file", e)
            null
        } finally {
            retriever.release()
        }
    }

    private companion object {
        const val TAG = "PhoneAlbumCovers"
        const val LISTED_FOR_MILLIS = 30_000L

        /** Enough for 48dp on the densest screens. */
        const val COVER_PIXELS = 192
    }
}
