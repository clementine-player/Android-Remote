package de.qspool.clementineremote.backend.covers

import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestArtistImages
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseArtistImage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/**
 * The photos of artists in Clementine's library, asked for with two priorities:
 *
 * 1. High priority: visible artist rows (and those just ahead), replacing any previous request on
 *    scroll so scrolled-past artists are never sent.
 * 2. Low priority: once the library artists list is shown and visible requests are idle, gently
 *    trickle-fetching remaining uncached artists in small batches, pausing immediately whenever
 *    visible rows change.
 *
 * Images are kept in [folder] (20 MB LRU, keyed by server, normalized artist name and size), and
 * shown while Clementine says whether they've changed, once per connection. Everything runs on
 * [dispatcher], which runs one thing at a time.
 */
class LibraryArtistImages(
    folder: () -> File,
    private val delayMillis: Long = 150,
    private val backgroundDelayMillis: Long = 500,
    private val backgroundBatchSize: Int = BACKGROUND_BATCH_SIZE,
    private val inFlightTimeoutMillis: Long = IN_FLIGHT_TIMEOUT_MILLIS,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val send: (ClementineMessage) -> Unit,
) {
    private enum class Mode { IDLE, VISIBLE, BACKGROUND }

    private class Wanted(
        val artist: String,
        /** Artists whose images are likely to be wanted next. */
        val ahead: List<String>,
        val images: SendChannel<ByteArray?>,
        var isShown: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cache = CoverCache(folder, limit = CACHE_LIMIT_BYTES)

    /** The server id of the Clementine connected, if it sends artist images. */
    private var serverId: String? = null

    /** The server id whose disk cache may still be shown (preserved across disconnects until next INFO). */
    @Volatile
    internal var cacheServerId: String? = null
        private set

    private val _connectionId = MutableStateFlow(0)

    /** Increments on each server INFO after connection state is updated, so visible tiles revalidate or clear. */
    val connectionId: StateFlow<Int> = _connectionId.asStateFlow()

    /** Whether we currently have an active connection to a server that supports artist images. */
    private var connected: Boolean = false

    /** The first asked for first. */
    private val wanted = mutableListOf<Wanted>()

    /** The artists in the last request that Clementine hasn't answered for. */
    private var requested = setOf<String>()

    /** What kind of request [requested] came from. */
    private var inFlightMode = Mode.IDLE

    /** The artists Clementine has answered for on this connection. */
    private val answered = mutableSetOf<String>()

    /** Background artists that timed out without a server response on this connection. */
    private val backgroundSkipped = mutableSetOf<String>()

    /** All library artists eligible for low-priority background fill while the artists list is shown. */
    private var backgroundArtists = emptyList<String>()

    /** Index into [backgroundArtists] up to which every artist is already answered, skipped, or cached. */
    private var backgroundCursor = 0

    private var requesting: Job? = null
    private var backgroundJob: Job? = null
    private var inFlightWatchdog: Job? = null

    /**
     * The image of [artist] while it's on screen: the one kept, if any, then Clementine's if
     * that's different, or null if Clementine says a cached image is no longer available. Empty
     * names and synthetic Various Artists items emit nothing and are never requested. The images
     * of [ahead] are fetched too, to be there when they're scrolled to.
     */
    fun images(artist: String, ahead: List<String> = emptyList()): Flow<ByteArray?> {
        if (!isRequestableArtist(artist)) return emptyFlow()
        val validAhead = ahead.filter(::isRequestableArtist)
        return callbackFlow {
            val entry = Wanted(artist, validAhead, channel)
            scope.launch {
                wanted += entry
                showKept(entry)
                if (connected && artist in answered) channel.close()
                onVisibleChanged()
            }
            awaitClose {
                scope.launch {
                    wanted -= entry
                    onVisibleChanged()
                }
            }
        }
    }

    /**
     * Sets the library artists to trickle-fetch in the background once visible requests are idle.
     * Pass an empty list when the library artists list is no longer shown.
     */
    fun setBackgroundArtists(artists: List<String>) {
        val valid = artists.filter(::isRequestableArtist).distinct()
        scope.launch {
            backgroundArtists = valid
            backgroundCursor = 0
            cancelBackground()
            if (valid.isEmpty()) {
                if (inFlightMode == Mode.BACKGROUND && requested.isNotEmpty() && connected && serverId != null) {
                    sendItems(emptyList(), Mode.IDLE)
                }
            } else if (connected && serverId != null && requesting == null && requested.isEmpty()) {
                scheduleBackgroundFill()
            }
        }
    }

    /** Takes Clementine's messages, in the order they came. */
    fun handle(message: Message) {
        when (message.type) {
            MsgType.INFO -> {
                val info = message.responseClementineInfo
                val sends = ServerFeature.SERVER_FEATURE_ARTIST_IMAGES in info.featuresList
                val nextServerId = info.serverId.takeIf { sends && it.isNotEmpty() }
                scope.launch {
                    // A new connection: what the last one was asked for won't come.
                    serverId = nextServerId
                    cacheServerId = nextServerId
                    connected = nextServerId != null
                    requested = emptySet()
                    inFlightMode = Mode.IDLE
                    answered.clear()
                    backgroundSkipped.clear()
                    backgroundCursor = 0
                    requesting?.cancel()
                    requesting = null
                    cancelBackground()
                    cancelInFlightWatchdog()
                    _connectionId.value++
                    if (nextServerId != null) {
                        wanted.forEach(::showKept)
                        if (wanted.isNotEmpty()) {
                            requestVisible()
                        } else if (backgroundArtists.isNotEmpty()) {
                            scheduleBackgroundFill()
                        }
                    } else {
                        // Older Clementine without artist images: clear any stale image shown from a prior server.
                        for (entry in wanted) {
                            if (entry.isShown) {
                                entry.isShown = false
                                entry.images.trySend(null)
                            }
                        }
                    }
                }
            }
            MsgType.ARTIST_IMAGE -> scope.launch { take(message.responseArtistImage) }
            else -> {}
        }
    }

    /** Stops in-flight and background requests when the connection drops, keeping cached images readable. */
    fun disconnect() {
        scope.launch {
            connected = false
            requested = emptySet()
            inFlightMode = Mode.IDLE
            requesting?.cancel()
            requesting = null
            cancelBackground()
            cancelInFlightWatchdog()
        }
    }

    private fun take(response: ResponseArtistImage) {
        val serverId = serverId ?: return
        if (!connected) return
        val artist = response.artist
        if (artist.isEmpty()) return

        val wasRequested = artist in requested
        requested = requested - artist
        answered += artist
        val shown = wanted.filter { it.artist == artist }
        val key = cacheKey(artist)
        when {
            response.status == ResponseArtistImage.Status.STATUS_OK &&
                !response.data.isEmpty &&
                response.data.size() <= MAX_IMAGE_BYTES -> {
                val data = response.data.toByteArray()
                shown.forEach { show(data, it) }
                cache.store(CoverCache.Cover(response.hash, data), key, serverId)
            }
            response.status == ResponseArtistImage.Status.STATUS_NOT_MODIFIED -> shown.forEach(::showKept)
            else -> {
                cache.remove(key, serverId)
                // Clear stale cached image already rendered on screen so the UI falls back to ic_person.
                shown.forEach { entry ->
                    if (entry.isShown) {
                        entry.isShown = false
                        entry.images.trySend(null)
                    }
                }
            }
        }
        shown.forEach { it.images.close() }

        if (wasRequested) {
            if (requested.isEmpty()) {
                cancelInFlightWatchdog()
                inFlightMode = Mode.IDLE
                if (requesting == null && backgroundArtists.isNotEmpty()) {
                    scheduleBackgroundFill()
                }
            } else {
                // Server is actively responding; extend the watchdog for remaining items in this batch.
                resetInFlightWatchdog()
            }
        }
    }

    private fun show(data: ByteArray, entry: Wanted) {
        entry.isShown = true
        entry.images.trySend(data)
    }

    /** Shows the image kept on disk for [entry], unless it already has one. */
    private fun showKept(entry: Wanted) {
        val serverId = cacheServerId ?: return
        if (entry.isShown) return
        cache.cover(cacheKey(entry.artist), serverId)?.let { show(it.data, entry) }
    }

    private fun onVisibleChanged() {
        cancelBackground()
        requestVisible()
    }

    /** Asks Clementine for what's visible, soon. */
    private fun requestVisible() {
        if (!connected || serverId == null) return
        if (requesting != null) return
        requesting = scope.launch {
            delay(delayMillis)
            requesting = null
            sendVisibleRequest()
        }
    }

    private fun sendVisibleRequest() {
        val serverId = serverId ?: return
        if (!connected) return
        val artists = visibleArtists()
        if (artists.isNotEmpty()) {
            cancelBackground()
            if (inFlightMode == Mode.VISIBLE && artists.toSet() == requested) return
            sendItems(artists, Mode.VISIBLE, serverId)
            return
        }
        // Visible rows are all answered (or gone): cancel any stale visible request,
        // without interrupting an already in-flight background batch.
        if (inFlightMode == Mode.VISIBLE && requested.isNotEmpty()) {
            sendItems(emptyList(), Mode.IDLE, serverId)
        }
        if (requested.isEmpty() && backgroundArtists.isNotEmpty()) {
            scheduleBackgroundFill()
        }
    }

    private fun visibleArtists(): List<String> = (wanted.map { it.artist } + wanted.flatMap { it.ahead })
        .distinct()
        .filter { it !in answered }
        .take(MAX_ITEMS)

    private fun scheduleBackgroundFill() {
        if (!connected || serverId == null || backgroundArtists.isEmpty()) return
        if (backgroundJob != null) return
        backgroundJob = scope.launch {
            delay(backgroundDelayMillis)
            backgroundJob = null
            sendBackgroundBatch()
        }
    }

    private fun sendBackgroundBatch() {
        val serverId = serverId ?: return
        if (!connected || requesting != null || requested.isNotEmpty() || backgroundArtists.isEmpty()) return
        if (visibleArtists().isNotEmpty()) {
            sendVisibleRequest()
            return
        }
        while (backgroundCursor < backgroundArtists.size) {
            val candidate = backgroundArtists[backgroundCursor]
            if (candidate in answered || candidate in backgroundSkipped || cache.contains(cacheKey(candidate), serverId)) {
                backgroundCursor++
            } else {
                break
            }
        }
        val batch = mutableListOf<String>()
        var index = backgroundCursor
        while (index < backgroundArtists.size && batch.size < backgroundBatchSize) {
            val candidate = backgroundArtists[index++]
            if (candidate !in answered && candidate !in backgroundSkipped && !cache.contains(cacheKey(candidate), serverId)) {
                batch += candidate
            }
        }
        if (batch.isEmpty()) return
        sendItems(batch, Mode.BACKGROUND, serverId)
    }

    private fun sendItems(artists: List<String>, mode: Mode, serverId: String? = this.serverId) {
        inFlightMode = if (artists.isEmpty()) Mode.IDLE else mode
        requested = artists.toSet()
        if (artists.isEmpty()) {
            cancelInFlightWatchdog()
        } else {
            resetInFlightWatchdog()
        }
        val request = RequestArtistImages.newBuilder().setMaxSize(MAX_SIZE)
        for (artist in artists) {
            val item = RequestArtistImages.Item.newBuilder().setArtist(artist)
            if (serverId != null) {
                cache.cover(cacheKey(artist), serverId)?.let { item.setKnownHash(it.hash) }
            }
            request.addItems(item)
        }
        send(
            ClementineMessage(
                ClementineMessage.getMessageBuilder(MsgType.REQUEST_ARTIST_IMAGES).setRequestArtistImages(request),
            ),
        )
    }

    private fun resetInFlightWatchdog() {
        cancelInFlightWatchdog()
        inFlightWatchdog = scope.launch {
            delay(inFlightTimeoutMillis)
            inFlightWatchdog = null
            if (!connected || requested.isEmpty()) return@launch
            if (inFlightMode == Mode.BACKGROUND) {
                backgroundSkipped += requested
            }
            requested = emptySet()
            inFlightMode = Mode.IDLE
            if (requesting == null && backgroundArtists.isNotEmpty()) {
                scheduleBackgroundFill()
            }
        }
    }

    private fun cancelInFlightWatchdog() {
        inFlightWatchdog?.cancel()
        inFlightWatchdog = null
    }

    private fun cancelBackground() {
        backgroundJob?.cancel()
        backgroundJob = null
    }

    companion object {
        /** The longest edge asked for, in pixels: enough for a header's 48dp on the densest screens. */
        const val MAX_SIZE = 192

        /** The most artists Clementine takes in one request. */
        private const val MAX_ITEMS = 100

        /** How many uncached artists each low-priority background batch asks for at once. */
        const val BACKGROUND_BATCH_SIZE = 4

        /** Maximum size of a single accepted artist image payload (1 MiB). */
        const val MAX_IMAGE_BYTES = 1_048_576

        /** Disk cache size cap (20 MB LRU). */
        private const val CACHE_LIMIT_BYTES = 20_000_000L

        /** Time without a response before stale in-flight items are cleared so background fill can't stall. */
        private const val IN_FLIGHT_TIMEOUT_MILLIS = 30_000L

        internal fun isRequestableArtist(artist: String): Boolean =
            artist.isNotBlank() && artist != DynamicSongQuery.VARIOUS_ARTISTS

        internal fun normalizeArtist(artist: String): String = artist.trim().lowercase(Locale.ROOT)

        internal fun cacheKey(artist: String): String = "$MAX_SIZE\n${normalizeArtist(artist)}"
    }
}
