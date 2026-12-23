package de.qspool.clementineremote.backend.covers

import com.google.protobuf.ByteString
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestCovers
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseCover
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseCover.Status
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryCoversTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.Default)
    private val requests = LinkedBlockingQueue<RequestCovers>()

    @After
    fun tearDown() = scope.cancel()

    private fun libraryCovers() =
        LibraryCovers({ folder.root }, delayMillis = 50) { sent: ClementineMessage -> requests += sent.message.requestCovers }

    private fun info(covers: Boolean = true, serverId: String = "server"): Message = message(MsgType.INFO) {
        val info = ResponseClementineInfo.newBuilder().setServerId(serverId)
        if (covers) info.addFeatures(ServerFeature.SERVER_FEATURE_COVERS)
        setResponseClementineInfo(info)
    }

    private fun cover(songUrl: String, status: Status, hash: String = "", data: String = ""): Message =
        message(MsgType.COVER) {
            setResponseCover(
                ResponseCover.newBuilder().setSongUrl(songUrl).setStatus(status).setHash(hash)
                    .setData(ByteString.copyFromUtf8(data)),
            )
        }

    private fun message(type: MsgType, build: Message.Builder.() -> Unit): Message =
        ClementineMessage.getMessageBuilder(type).apply(build).build()

    /** All the images of a cover, once there won't be any more. */
    private fun LibraryCovers.collect(songUrl: String, vararg ahead: String): Deferred<List<String>> =
        scope.async { covers(songUrl, ahead.toList()).map { String(it) }.toList() }

    private fun <T> Deferred<T>.get(): T = runBlocking { withTimeout(10_000) { await() } }

    private fun nextRequest(): RequestCovers = requests.poll(10, TimeUnit.SECONDS)!!

    private fun assertNoRequest() = assertNull(requests.poll(200, TimeUnit.MILLISECONDS))

    @Test
    fun asksForAScreenOfCoversTogether() {
        val covers = libraryCovers()
        // On screen before Clementine says what it can do.
        val first = covers.collect("a", "b", "c")
        val second = covers.collect("b", "c", "d")
        assertNoRequest()
        covers.handle(info())

        val request = nextRequest()
        // Those on screen first, each once.
        assertEquals(setOf("a", "b"), request.itemsList.take(2).map { it.songUrl }.toSet())
        assertEquals(listOf("c", "d"), request.itemsList.drop(2).map { it.songUrl })
        assertFalse(request.itemsList.any { it.hasKnownHash() })
        assertEquals(192, request.maxSize)

        covers.handle(cover("b", Status.STATUS_OK, "h", "B"))
        covers.handle(cover("a", Status.STATUS_NO_COVER))
        assertEquals(listOf("B"), second.get())
        assertEquals(emptyList<String>(), first.get())
    }

    @Test
    fun showsTheCoverKeptWhileAskingIfItHasChanged() {
        val covers = libraryCovers()
        covers.handle(info())
        val first = covers.collect("a")
        nextRequest()
        covers.handle(cover("a", Status.STATUS_OK, "h1", "old"))
        assertEquals(listOf("old"), first.get())

        // It isn't asked for again on this connection.
        assertEquals(listOf("old"), covers.collect("a").get())
        assertNoRequest()

        // Another time.
        val later = libraryCovers()
        later.handle(info())
        val unchanged = later.collect("a")
        assertEquals("h1", nextRequest().getItems(0).knownHash)
        later.handle(cover("a", Status.STATUS_NOT_MODIFIED, "h1"))
        assertEquals(listOf("old"), unchanged.get())

        later.handle(info())
        val changed = later.collect("a")
        nextRequest()
        later.handle(cover("a", Status.STATUS_OK, "h2", "new"))
        assertEquals(listOf("old", "new"), changed.get())

        later.handle(info())
        val removed = later.collect("a")
        assertEquals("h2", nextRequest().getItems(0).knownHash)
        later.handle(cover("a", Status.STATUS_NO_COVER))
        assertEquals(listOf("new"), removed.get())
        assertEquals(emptyList<String>(), later.collect("a").get())
    }

    @Test
    fun dropsCoversScrolledPast() {
        val covers = libraryCovers()
        covers.handle(info())
        val gone = covers.collect("a")
        assertEquals(listOf("a"), nextRequest().itemsList.map { it.songUrl })
        val kept = covers.collect("b")
        assertEquals(listOf("a", "b"), nextRequest().itemsList.map { it.songUrl })
        gone.cancel()
        assertEquals(listOf("b"), nextRequest().itemsList.map { it.songUrl })
        kept.cancel()
        assertEquals(0, nextRequest().itemsCount)
    }

    @Test
    fun asksAgainOnANewConnection() {
        val covers = libraryCovers()
        covers.handle(info())
        val cover = covers.collect("a")
        nextRequest()
        covers.handle(info())
        assertEquals(listOf("a"), nextRequest().itemsList.map { it.songUrl })
        covers.handle(cover("a", Status.STATUS_OK, "h", "A"))
        assertEquals(listOf("A"), cover.get())
    }

    @Test
    fun doesntAskAnOlderClementine() {
        val covers = libraryCovers()
        covers.handle(info(covers = false))
        covers.collect("a")
        assertNoRequest()
    }

    @Test
    fun keepsEachClementinesCoversApart() {
        val covers = libraryCovers()
        covers.handle(info(serverId = "one"))
        val first = covers.collect("a")
        nextRequest()
        covers.handle(cover("a", Status.STATUS_OK, "h", "A"))
        assertEquals(listOf("A"), first.get())

        covers.handle(info(serverId = "two"))
        covers.collect("a")
        assertFalse(nextRequest().getItems(0).hasKnownHash())
    }

    @Test
    fun forgetsTheCoversUsedLeastRecently() {
        val cache = CoverCache({ folder.root }, limit = 5000)
        val data = ByteArray(1300) { it.toByte() }
        for (name in listOf("a", "b", "c")) {
            cache.store(CoverCache.Cover(name, data), name, "s")
            // Some file systems only keep whole seconds.
            Thread.sleep(1100)
        }
        assertArrayEquals(data, cache.cover("a", "s")!!.data)
        Thread.sleep(1100)
        cache.store(CoverCache.Cover("d", data), "d", "s")
        assertNull(cache.cover("b", "s"))
        assertNotNull(cache.cover("a", "s"))
        assertNotNull(cache.cover("d", "s"))
    }
}
