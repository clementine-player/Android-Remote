package de.qspool.clementineremote.ui.browse

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.WorkerThread
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import de.qspool.clementineremote.backend.covers.LibraryArtistImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform

/** Finds the photos of artists in Clementine's library, for artist rows and headers. */
interface ArtistImages {
    /** Changes whenever the server connection resets (new INFO), so visible tiles revalidate or clear. */
    val connectionId: StateFlow<Int> get() = NO_CONNECTION

    /** An already-decoded photo for [artist] in memory, if any, to show without a placeholder flash. */
    fun cached(artist: String): ImageBitmap? = null

    /**
     * The photo of [artist] from Clementine as it comes, or null if Clementine says a previously
     * cached image is gone. The photos of [ahead] are likely to be wanted next.
     */
    fun image(artist: String, ahead: List<String> = emptyList()): Flow<ImageBitmap?>

    /**
     * All artists in the library list currently shown, to trickle-fetch in the background once
     * visible requests are idle. Pass an empty list when the list leaves the screen.
     */
    fun setBackgroundArtists(artists: List<String>) {}
}

private val NO_CONNECTION = MutableStateFlow(0)

/** The artist photos shown in rows and headers; none unless a screen provides them. */
val LocalArtistImages = staticCompositionLocalOf<ArtistImages> {
    object : ArtistImages {
        override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> = emptyFlow()
    }
}

/**
 * Decodes and caches in memory the artist photos fetched by [library] from Clementine.
 */
class PhoneArtistImages(private val library: LibraryArtistImages? = null) : ArtistImages {
    private val memory = LruCache<String, ImageBitmap>(MEMORY_CACHE_ENTRIES)

    override val connectionId: StateFlow<Int>
        get() = library?.connectionId ?: super.connectionId

    override fun cached(artist: String): ImageBitmap? {
        val key = memoryKey(artist) ?: return null
        return memory.get(key)
    }

    override fun image(artist: String, ahead: List<String>): Flow<ImageBitmap?> {
        val lib = library ?: return emptyFlow()
        if (!LibraryArtistImages.isRequestableArtist(artist)) return emptyFlow()
        return lib.images(artist, ahead)
            .transform { bytes ->
                val key = memoryKey(artist)
                if (bytes == null) {
                    if (key != null) memory.remove(key)
                    emit(null)
                } else {
                    val bitmap = decode(bytes)?.asImageBitmap()
                    if (bitmap != null) {
                        if (key != null) memory.put(key, bitmap)
                        emit(bitmap)
                    }
                }
            }
            .flowOn(Dispatchers.IO)
    }

    override fun setBackgroundArtists(artists: List<String>) {
        library?.setBackgroundArtists(artists)
    }

    private fun memoryKey(artist: String): String? {
        val serverId = library?.cacheServerId ?: return null
        if (!LibraryArtistImages.isRequestableArtist(artist)) return null
        return "$serverId\n${LibraryArtistImages.normalizeArtist(artist)}"
    }

    @WorkerThread
    private fun decode(data: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = (minOf(size.outWidth, size.outHeight) / IMAGE_PIXELS).coerceAtLeast(1)
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    private companion object {
        /** Enough for 48dp headers on the densest screens. */
        const val IMAGE_PIXELS = LibraryArtistImages.MAX_SIZE

        /** Decoded thumbnails kept in memory for smooth scrolling. */
        const val MEMORY_CACHE_ENTRIES = 128
    }
}
