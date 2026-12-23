package de.qspool.clementineremote.backend.covers

import com.google.protobuf.ByteString
import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestArtistImages
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseArtistImage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseArtistImage.Status
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryArtistImagesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.Default)
    private val requests = LinkedBlockingQueue<RequestArtistImages>()

    @After
    fun tearDown() = scope.cancel()

    private fun artistImages(
        delayMillis: Long = 50,
        backgroundDelayMillis: Long = 100,
        backgroundBatchSize: Int = 4,
        inFlightTimeoutMillis: Long = 30_000,
    ) = LibraryArtistImages(
        folder = { folder.root },
        delayMillis = delayMillis,
        backgroundDelayMillis = backgroundDelayMillis,
        backgroundBatchSize = backgroundBatchSize,
        inFlightTimeoutMillis = inFlightTimeoutMillis,
    ) { sent: ClementineMessage -> requests += sent.message.requestArtistImages }

    private fun info(artistImages: Boolean = true, serverId: String = "server"): Message = message(MsgType.INFO) {
        val info = ResponseClementineInfo.newBuilder().setServerId(serverId)
        if (artistImages) info.addFeatures(ServerFeature.SERVER_FEATURE_ARTIST_IMAGES)
        setResponseClementineInfo(info)
    }

    private fun artistImage(
        artist: String,
        status: Status,
        hash: String = "",
        data: String = "",
    ): Message = message(MsgType.ARTIST_IMAGE) {
        setResponseArtistImage(
            ResponseArtistImage.newBuilder()
                .setArtist(artist)
                .setStatus(status)
                .setHash(hash)
                .setData(ByteString.copyFromUtf8(data)),
        )
    }

    private fun message(type: MsgType, build: Message.Builder.() -> Unit): Message =
        ClementineMessage.getMessageBuilder(type).apply(build).build()

    /** All emissions for [artist], decoded as UTF-8 strings (or null when cleared). */
    private fun LibraryArtistImages.collect(artist: String, vararg ahead: String): Deferred<List<String?>> =
        scope.async { images(artist, ahead.toList()).map { it?.let(::String) }.toList() }

    private fun <T> Deferred<T>.get(): T = runBlocking { withTimeout(10_000) { await() } }

    private fun nextRequest(): RequestArtistImages = requests.poll(10, TimeUnit.SECONDS)!!

    private fun assertNoRequest() = assertNull(requests.poll(250, TimeUnit.MILLISECONDS))

    @Test
    fun asksForVisibleArtistsAndLookaheadTogether() {
        val images = artistImages()
        // On screen before Clementine says what it can do.
        val first = images.collect("Chopin", "Satie", "Debussy")
        val second = images.collect("Satie", "Debussy", "Ravel")
        assertNoRequest()
        images.handle(info())

        val request = nextRequest()
        // Visible rows first, then lookahead, each once.
        assertEquals(setOf("Chopin", "Satie"), request.itemsList.take(2).map { it.artist }.toSet())
        assertEquals(listOf("Debussy", "Ravel"), request.itemsList.drop(2).map { it.artist })
        assertFalse(request.itemsList.any { it.hasKnownHash() })
        assertEquals(LibraryArtistImages.MAX_SIZE, request.maxSize)

        images.handle(artistImage("Satie", Status.STATUS_OK, "h", "SATIE"))
        images.handle(artistImage("Chopin", Status.STATUS_NO_IMAGE))
        assertEquals(listOf("SATIE"), second.get())
        assertEquals(emptyList<String?>(), first.get())
    }

    @Test
    fun dropsArtistsScrolledPast() {
        val images = artistImages()
        images.handle(info())
        val gone = images.collect("Chopin")
        assertEquals(listOf("Chopin"), nextRequest().itemsList.map { it.artist })
        val kept = images.collect("Satie")
        assertEquals(listOf("Chopin", "Satie"), nextRequest().itemsList.map { it.artist })
        gone.cancel()
        assertEquals(listOf("Satie"), nextRequest().itemsList.map { it.artist })
        kept.cancel()
        assertEquals(0, nextRequest().itemsCount)
    }

    @Test
    fun revalidatesCachedImageOncePerConnectionAndClearsStaleOnNoImage() {
        val images = artistImages()
        images.handle(info())
        val first = images.collect("Chopin")
        nextRequest()
        images.handle(artistImage("Chopin", Status.STATUS_OK, "h1", "old"))
        assertEquals(listOf("old"), first.get())

        // Not asked for again on the same connection.
        assertEquals(listOf("old"), images.collect("Chopin").get())
        assertNoRequest()

        // New instance / connection: revalidates with known_hash; STATUS_NOT_MODIFIED keeps cached image.
        val later = artistImages()
        later.handle(info())
        val unchanged = later.collect("Chopin")
        assertEquals("h1", nextRequest().getItems(0).knownHash)
        later.handle(artistImage("Chopin", Status.STATUS_NOT_MODIFIED, "h1"))
        assertEquals(listOf("old"), unchanged.get())

        // New connection: image updated -> emits cached then new.
        later.handle(info())
        val changed = later.collect("Chopin")
        assertEquals("h1", nextRequest().getItems(0).knownHash)
        later.handle(artistImage("Chopin", Status.STATUS_OK, "h2", "new"))
        assertEquals(listOf("old", "new"), changed.get())

        // New connection: STATUS_NO_IMAGE clears stale cache and emits null so UI falls back to ic_person.
        later.handle(info())
        val removed = later.collect("Chopin")
        assertEquals("h2", nextRequest().getItems(0).knownHash)
        later.handle(artistImage("Chopin", Status.STATUS_NO_IMAGE))
        assertEquals(listOf("new", null), removed.get())
        assertEquals(emptyList<String?>(), later.collect("Chopin").get())
    }

    @Test
    fun tricklesBackgroundFillInSmallBatchesWhenVisibleRequestsAreIdle() {
        // Pre-populate disk cache with "Cached" from an earlier connection.
        val seed = artistImages()
        seed.handle(info())
        val seeded = seed.collect("Cached")
        nextRequest()
        seed.handle(artistImage("Cached", Status.STATUS_OK, "hc", "CACHED"))
        assertEquals(listOf("CACHED"), seeded.get())

        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80, backgroundBatchSize = 4)
        images.handle(info())
        val visible = images.collect("Visible")
        images.setBackgroundArtists(listOf("Visible", "Cached", "B1", "B2", "B3", "B4", "B5", "B6"))

        // High priority visible request goes first; background does not burst while visible is in flight.
        val visibleReq = nextRequest()
        assertEquals(listOf("Visible"), visibleReq.itemsList.map { it.artist })
        assertNoRequest()

        // Finish visible request -> background trickle starts with batch of 4, skipping Visible and Cached.
        images.handle(artistImage("Visible", Status.STATUS_OK, "hv", "VIS"))
        assertEquals(listOf("VIS"), visible.get())

        val batch1 = nextRequest()
        assertEquals(listOf("B1", "B2", "B3", "B4"), batch1.itemsList.map { it.artist })
        assertFalse(batch1.itemsList.any { it.hasKnownHash() })

        images.handle(artistImage("B1", Status.STATUS_OK, "h1", "IMG1"))
        images.handle(artistImage("B2", Status.STATUS_NO_IMAGE))
        images.handle(artistImage("B3", Status.STATUS_OK, "h3", "IMG3"))
        images.handle(artistImage("B4", Status.STATUS_OK, "h4", "IMG4"))

        // Next trickle batch asks for the remaining 2 uncached artists.
        val batch2 = nextRequest()
        assertEquals(listOf("B5", "B6"), batch2.itemsList.map { it.artist })
        images.handle(artistImage("B5", Status.STATUS_OK, "h5", "IMG5"))
        images.handle(artistImage("B6", Status.STATUS_NO_IMAGE))

        // All done: no further requests.
        assertNoRequest()

        // Background-fetched image is now immediately served from disk cache.
        assertEquals(listOf("IMG1"), images.collect("B1").get())
        assertNoRequest()
    }

    @Test
    fun visibleScrollInterruptsBackgroundFillAndResumesUnansweredRemainder() {
        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80, backgroundBatchSize = 4)
        images.handle(info())
        images.setBackgroundArtists(listOf("B1", "B2", "B3", "B4", "B5"))

        val batch1 = nextRequest()
        assertEquals(listOf("B1", "B2", "B3", "B4"), batch1.itemsList.map { it.artist })

        // Server answers only B1 before user scrolls to V1.
        images.handle(artistImage("B1", Status.STATUS_OK, "h1", "IMG1"))
        val scrolled = images.collect("V1")

        // High priority visible request immediately replaces the background batch on the server.
        val visibleReq = nextRequest()
        assertEquals(listOf("V1"), visibleReq.itemsList.map { it.artist })

        images.handle(artistImage("V1", Status.STATUS_OK, "hv", "VIS1"))
        assertEquals(listOf("VIS1"), scrolled.get())

        // Once visible is idle again, background resumes and includes the unanswered B2..B4 + B5.
        val resumed = nextRequest()
        assertEquals(listOf("B2", "B3", "B4", "B5"), resumed.itemsList.map { it.artist })
    }

    @Test
    fun stopsBackgroundFillWhenLeavingArtistListOrDisconnecting() {
        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80, backgroundBatchSize = 4)
        images.handle(info())
        images.setBackgroundArtists(listOf("B1", "B2", "B3", "B4", "B5"))

        assertEquals(listOf("B1", "B2", "B3", "B4"), nextRequest().itemsList.map { it.artist })

        // Leaving the library artists list cancels the in-flight background batch.
        images.setBackgroundArtists(emptyList())
        assertEquals(0, nextRequest().itemsCount)
        assertNoRequest()

        // Start again and store one image, then disconnect: background stops, cached image stays readable.
        images.setBackgroundArtists(listOf("B1", "B2"))
        assertEquals(listOf("B1", "B2"), nextRequest().itemsList.map { it.artist })
        images.handle(artistImage("B1", Status.STATUS_OK, "h1", "IMG1"))
        images.disconnect()
        assertNoRequest()

        // Cached image still emits while offline without sending any network request.
        val offline = scope.async {
            var first: String? = null
            images.images("B1").collect {
                first = it?.let(::String)
                throw kotlinx.coroutines.CancellationException()
            }
            first
        }
        runBlocking {
            try {
                withTimeout(5_000) { offline.await() }
            } catch (_: kotlinx.coroutines.CancellationException) {
            }
        }
        assertNoRequest()
    }

    @Test
    fun skipsEmptyBlankAndVariousArtists() {
        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80)
        images.handle(info())

        assertEquals(emptyList<String?>(), images.collect("").get())
        assertEquals(emptyList<String?>(), images.collect("   ").get())
        assertEquals(emptyList<String?>(), images.collect(DynamicSongQuery.VARIOUS_ARTISTS).get())
        assertNoRequest()

        val valid = images.collect("Chopin", "", "  ", DynamicSongQuery.VARIOUS_ARTISTS, "Satie")
        val req = nextRequest()
        assertEquals(listOf("Chopin", "Satie"), req.itemsList.map { it.artist })
        images.handle(artistImage("Chopin", Status.STATUS_NO_IMAGE))
        images.handle(artistImage("Satie", Status.STATUS_NO_IMAGE))
        assertEquals(emptyList<String?>(), valid.get())

        images.setBackgroundArtists(listOf("", "   ", DynamicSongQuery.VARIOUS_ARTISTS, "Debussy"))
        assertEquals(listOf("Debussy"), nextRequest().itemsList.map { it.artist })
    }

    @Test
    fun doesntAskAnOlderClementine() {
        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80)
        images.handle(info(artistImages = false))
        images.collect("Chopin")
        images.setBackgroundArtists(listOf("Chopin", "Satie"))
        assertNoRequest()
    }

    @Test
    fun keepsEachServersCacheApartAndNormalizesArtistName() {
        val images = artistImages()
        images.handle(info(serverId = "one"))
        val first = images.collect("Erik Satie")
        nextRequest()
        images.handle(artistImage("Erik Satie", Status.STATUS_OK, "h1", "SATIE"))
        assertEquals(listOf("SATIE"), first.get())

        // Reconnect to same server with different casing/whitespace: reuses normalized disk cache entry.
        images.handle(info(serverId = "one"))
        val normalized = images.collect("  erik satie  ")
        val normalizedReq = nextRequest()
        assertEquals("  erik satie  ", normalizedReq.getItems(0).artist)
        assertEquals("h1", normalizedReq.getItems(0).knownHash)
        images.handle(artistImage("  erik satie  ", Status.STATUS_NOT_MODIFIED, "h1"))
        assertEquals(listOf("SATIE"), normalized.get())

        // Different server does not see server "one"'s cache.
        images.handle(info(serverId = "two"))
        images.collect("Erik Satie")
        assertFalse(nextRequest().getItems(0).hasKnownHash())
    }

    @Test
    fun emptyStatusOkDataTreatedAsNoImage() {
        val images = artistImages()
        images.handle(info())
        val first = images.collect("Chopin")
        nextRequest()
        images.handle(artistImage("Chopin", Status.STATUS_OK, "h1", "old"))
        assertEquals(listOf("old"), first.get())

        images.handle(info())
        val emptyOk = images.collect("Chopin")
        nextRequest()
        images.handle(artistImage("Chopin", Status.STATUS_OK, "h2", ""))
        assertEquals(listOf("old", null), emptyOk.get())
        assertEquals(emptyList<String?>(), images.collect("Chopin").get())
    }

    @Test
    fun incrementsConnectionIdOnEveryInfoUpdate() {
        val images = artistImages()
        assertEquals(0, images.connectionId.value)

        images.handle(info(artistImages = true, serverId = "one"))
        runBlocking {
            withTimeout(5_000) {
                while (images.connectionId.value < 1) kotlinx.coroutines.delay(10)
            }
        }
        assertEquals("one", images.cacheServerId)

        // Switching to an older Clementine clears cacheServerId and increments connectionId.
        images.handle(info(artistImages = false, serverId = "old"))
        runBlocking {
            withTimeout(5_000) {
                while (images.connectionId.value < 2) kotlinx.coroutines.delay(10)
            }
        }
        assertNull(images.cacheServerId)
    }

    @Test
    fun oversizedStatusOkDataTreatedAsNoImage() {
        val images = artistImages()
        images.handle(info())
        val first = images.collect("Chopin")
        nextRequest()
        images.handle(artistImage("Chopin", Status.STATUS_OK, "h1", "old"))
        assertEquals(listOf("old"), first.get())

        images.handle(info())
        val oversized = images.collect("Chopin")
        nextRequest()
        val bigPayload = ByteString.copyFrom(ByteArray(LibraryArtistImages.MAX_IMAGE_BYTES + 1) { 1 })
        images.handle(
            message(MsgType.ARTIST_IMAGE) {
                setResponseArtistImage(
                    ResponseArtistImage.newBuilder()
                        .setArtist("Chopin")
                        .setStatus(Status.STATUS_OK)
                        .setHash("h2")
                        .setData(bigPayload),
                )
            },
        )
        assertEquals(listOf("old", null), oversized.get())
        assertEquals(emptyList<String?>(), images.collect("Chopin").get())
    }

    @Test
    fun scrollingOverAlreadyAnsweredRowsDoesNotCancelInFlightBackgroundBatch() {
        val images = artistImages(delayMillis = 30, backgroundDelayMillis = 80, backgroundBatchSize = 2)
        images.handle(info())
        val visible = images.collect("V1")
        assertEquals(listOf("V1"), nextRequest().itemsList.map { it.artist })
        images.handle(artistImage("V1", Status.STATUS_OK, "hv", "VIS"))
        assertEquals(listOf("VIS"), visible.get())

        images.setBackgroundArtists(listOf("V1", "B1", "B2", "B3"))
        assertEquals(listOf("B1", "B2"), nextRequest().itemsList.map { it.artist })

        // Re-subscribing to already-answered "V1" (scrolling over loaded rows) must NOT cancel B1/B2.
        assertEquals(listOf("VIS"), images.collect("V1").get())
        assertNoRequest()

        images.handle(artistImage("B1", Status.STATUS_OK, "h1", "IMG1"))
        images.handle(artistImage("B2", Status.STATUS_OK, "h2", "IMG2"))
        assertEquals(listOf("B3"), nextRequest().itemsList.map { it.artist })
    }

    @Test
    fun backgroundFillRecoversWhenServerDropsAnItem() {
        val images = artistImages(
            delayMillis = 30,
            backgroundDelayMillis = 50,
            backgroundBatchSize = 2,
            inFlightTimeoutMillis = 150,
        )
        images.handle(info())
        images.setBackgroundArtists(listOf("B1", "B2", "B3", "B4"))

        assertEquals(listOf("B1", "B2"), nextRequest().itemsList.map { it.artist })
        // Server answers B1 and silently drops B2.
        images.handle(artistImage("B1", Status.STATUS_OK, "h1", "IMG1"))

        // After the watchdog timeout, B2 is skipped and background fill advances to B3, B4.
        assertEquals(listOf("B3", "B4"), nextRequest().itemsList.map { it.artist })
    }
}
