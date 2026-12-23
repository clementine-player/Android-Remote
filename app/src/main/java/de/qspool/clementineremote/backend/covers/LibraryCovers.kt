package de.qspool.clementineremote.backend.covers

import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestCovers
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseCover
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/**
 * The covers of albums in Clementine's library, asked for as they come on screen.
 *
 * Each request to Clementine replaces the one before, so it always has all the covers still
 * wanted, and those scrolled past are never sent. Covers are kept in [folder], and shown while
 * Clementine says whether they've changed, once per connection.
 *
 * It asks with [send], [delayMillis] after covers are wanted, so that those of a whole screen are
 * asked for together. Everything runs on [dispatcher], which runs one thing at a time.
 */
class LibraryCovers(
    folder: () -> File,
    private val delayMillis: Long = 150,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val send: (ClementineMessage) -> Unit,
) {
    private class Wanted(
        val songUrl: String,
        /** Songs whose covers are likely to be wanted next. */
        val ahead: List<String>,
        val covers: SendChannel<ByteArray>,
        var isShown: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cache = CoverCache(folder)

    /** The server id of the Clementine connected, if it sends covers. */
    private var serverId: String? = null

    /** The first asked for first. */
    private val wanted = mutableListOf<Wanted>()

    /** The songs in the last request that Clementine hasn't answered for. */
    private var requested = setOf<String>()

    /** The songs it has answered for on this connection. */
    private val answered = mutableSetOf<String>()
    private var requesting: Job? = null

    /**
     * The cover of the library's song [songUrl] while it's on screen: the one kept, if any, then
     * Clementine's if that's different. There are none if it has no cover, or this Clementine
     * can't send them. The covers of the songs [ahead] are fetched too, to be there when they're
     * scrolled to.
     */
    fun covers(songUrl: String, ahead: List<String> = emptyList()): Flow<ByteArray> = callbackFlow {
        val cover = Wanted(songUrl, ahead, channel)
        scope.launch {
            wanted += cover
            showKept(cover)
            if (songUrl in answered) channel.close()
            request()
        }
        awaitClose {
            scope.launch {
                wanted -= cover
                request()
            }
        }
    }

    /** Takes Clementine's messages, in the order they came. */
    fun handle(message: Message) {
        when (message.type) {
            MsgType.INFO -> {
                val info = message.responseClementineInfo
                val sends = ServerFeature.SERVER_FEATURE_COVERS in info.featuresList
                scope.launch {
                    // A new connection: what the last one was asked for won't come.
                    serverId = info.serverId.takeIf { sends && it.isNotEmpty() }
                    requested = emptySet()
                    answered.clear()
                    request()
                }
            }
            MsgType.COVER -> scope.launch { take(message.responseCover) }
            else -> {}
        }
    }

    private fun take(response: ResponseCover) {
        val serverId = serverId ?: return
        requested = requested - response.songUrl
        answered += response.songUrl
        val shown = wanted.filter { it.songUrl == response.songUrl }
        when (response.status) {
            ResponseCover.Status.STATUS_OK -> {
                val data = response.data.toByteArray()
                shown.forEach { show(data, it) }
                cache.store(CoverCache.Cover(response.hash, data), response.songUrl, serverId)
            }
            ResponseCover.Status.STATUS_NOT_MODIFIED -> shown.forEach(::showKept)
            else -> cache.remove(response.songUrl, serverId)
        }
        shown.forEach { it.covers.close() }
    }

    private fun show(data: ByteArray, cover: Wanted) {
        cover.isShown = true
        cover.covers.trySend(data)
    }

    /** Shows the cover kept for [cover], unless it has one. */
    private fun showKept(cover: Wanted) {
        val serverId = serverId ?: return
        if (cover.isShown) return
        cache.cover(cover.songUrl, serverId)?.let { show(it.data, cover) }
    }

    /** Asks Clementine for what's wanted, soon. */
    private fun request() {
        if (requesting != null) return
        requesting = scope.launch {
            delay(delayMillis)
            requesting = null
            sendRequest()
        }
    }

    private fun sendRequest() {
        val serverId = serverId ?: return
        val songUrls = (wanted.map { it.songUrl } + wanted.flatMap { it.ahead })
            .distinct()
            .filter { it !in answered }
            .take(MAX_ITEMS)
        // Nothing new, and nothing to drop.
        if (songUrls.toSet() == requested) return
        requested = songUrls.toSet()

        val request = RequestCovers.newBuilder().setMaxSize(MAX_SIZE)
        for (songUrl in songUrls) {
            val item = RequestCovers.Item.newBuilder().setSongUrl(songUrl)
            cache.cover(songUrl, serverId)?.let { item.setKnownHash(it.hash) }
            request.addItems(item)
        }
        send(ClementineMessage(ClementineMessage.getMessageBuilder(MsgType.REQUEST_COVERS).setRequestCovers(request)))
    }

    companion object {
        /** The longest edge asked for, in pixels: enough for a header's 48dp on the densest screens. */
        const val MAX_SIZE = 192

        /** The most covers Clementine takes in one request. */
        private const val MAX_ITEMS = 100
    }
}
