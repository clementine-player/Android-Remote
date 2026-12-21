package de.qspool.clementineremote.backend.sync

import com.sun.net.httpserver.HttpServer
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ClientSyncFeature
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditOutcome
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

/** Asking the connected Clementine for manifests, and fetching songs from it. */
@RunWith(RobolectricTestRunner::class)
class ClementineSyncConnectionTest {

    private val manifests = MutableSharedFlow<ResponseSyncManifest>(
        extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val sent = mutableListOf<ClementineMessage>()
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
    }

    private fun connection(
        answer: (RequestSyncManifest) -> List<ResponseSyncManifest>,
        address: InetSocketAddress? = null,
    ) = ClementineSyncConnection(
        "abc",
        send = { message ->
            sent += message
            // Clementine answers on the connection's thread, as soon as it's asked.
            answer(message.message.requestSyncManifest).forEach { manifests.tryEmit(it) }
        },
        manifests = manifests,
        server = { address },
        timeoutMs = 200,
    )

    @Test
    fun saysItTakesChangesOnlyWhenItDoes() {
        val state = RequestReportSyncState.getDefaultInstance()
        assertEquals(
            emptyList<ClientSyncFeature>(),
            ClementineSyncConnection.syncStateMessage(state).requestReportSyncState.featuresList,
        )
        assertEquals(
            listOf(ClientSyncFeature.CLIENT_SYNC_FEATURE_EDITS),
            ClementineSyncConnection.syncStateMessage(state, takesEdits = true)
                .requestReportSyncState.featuresList,
        )
    }

    @Test
    fun answersChanges() {
        val result = SyncEditResult.newBuilder()
            .setEditId("edit_1").setOutcome(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED).setRuleId("rule_1")
            .build()
        val message = ClementineSyncConnection.syncEditsResultMessage(listOf(result))
        assertEquals(MsgType.REPORT_SYNC_EDITS_RESULT, message.type)
        assertEquals(listOf(result), message.requestReportSyncEditsResult.resultsList)
    }

    private fun manifest(sourceId: String) = ResponseSyncManifest.newBuilder().setSourceId(sourceId).build()

    @Test
    fun asksForAManifestAndWaitsForItsAnswer() {
        val request = RequestSyncManifest.newBuilder().setSourceId("playlist/1").build()
        // Another rule's answer, from an earlier request, comes first.
        val answer = connection({ listOf(manifest("playlist/9"), manifest(it.sourceId)) }).manifest(request)

        assertEquals("playlist/1", answer.sourceId)
        assertEquals(MsgType.REQUEST_SYNC_MANIFEST, sent.single().messageType)
        assertEquals(request, sent.single().message.requestSyncManifest)
    }

    @Test
    fun givesUpWhenClementineDoesntAnswer() {
        assertThrows(IOException::class.java) {
            connection({ emptyList() }).manifest(RequestSyncManifest.newBuilder().setSourceId("playlist/1").build())
        }
    }

    @Test
    fun fetchesPathsFromClementinesAddress() {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        http.createContext("/d/") { exchange ->
            val body = exchange.requestURI.path.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.createContext("/gone") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        http.start()
        server = http
        val conn = connection({ emptyList() }, InetSocketAddress(InetAddress.getLoopbackAddress(), http.address.port))

        assertEquals("/d/token/1", conn.open("/d/token/1").use { String(it.readBytes()) })
        assertThrows(IOException::class.java) { conn.open("/gone") }
    }

    @Test
    fun fetchesOnlyFromTheConnectedClementine() {
        val server = InetSocketAddress(InetAddress.getByName("192.168.1.20"), 5500)
        fun resolve(path: String) = ClementineSyncConnection.resolveOnServer(path, server)

        assertEquals("http://192.168.1.20:5500/d/t/1", resolve("/d/t/1"))
        assertEquals("http://192.168.1.20:5500/d/t/1", resolve("http://192.168.1.20:5500/d/t/1"))
        assertEquals("http://192.168.1.20:8080/d/t/1", resolve("http://192.168.1.20:8080/d/t/1"))
        // Another host or scheme, or a user name, isn't Clementine's computer.
        assertNull(resolve("http://192.168.1.21:5500/d/t/1"))
        assertNull(resolve("http://clementine.example.org:5500/d/t/1"))
        assertNull(resolve("https://192.168.1.20:5500/d/t/1"))
        assertNull(resolve("file:///sdcard/Music/a.mp3"))
        assertNull(resolve("http://me@192.168.1.20:5500/d/t/1"))
        // A path that climbs out of its host doesn't get past it either.
        assertNull(resolve("//192.168.1.21:5500/d/t/1"))
        assertNull(ClementineSyncConnection.resolveOnServer("/d/t/1", null))
    }

    @Test
    fun refusesAnotherHostsUrlWithoutFetchingIt() {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        var asked = false
        http.createContext("/") { exchange ->
            asked = true
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        http.start()
        server = http
        // Clementine is somewhere else; the manifest points at this other server.
        val conn = connection({ emptyList() }, InetSocketAddress(InetAddress.getByName("192.0.2.1"), 5500))

        assertThrows(IOException::class.java) {
            conn.open("http://127.0.0.1:${http.address.port}/d/token/1")
        }
        assertFalse(asked)
    }

    @Test
    fun doesntFollowRedirects() {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        var followed = false
        http.createContext("/d/") { exchange ->
            exchange.responseHeaders.add("Location", "/elsewhere")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        http.createContext("/elsewhere") { exchange ->
            followed = true
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        http.start()
        server = http
        val conn = connection({ emptyList() }, InetSocketAddress(InetAddress.getLoopbackAddress(), http.address.port))

        assertThrows(IOException::class.java) { conn.open("/d/token/1") }
        assertFalse(followed)
    }

    @Test
    fun cantFetchWhileDisconnected() {
        assertThrows(IOException::class.java) { connection({ emptyList() }).open("/d/token/1") }
    }

    @Test
    fun resumesWithRangeAndIfRangeHeadersAndFallsBackOn416() {
        val payload = "0123456789".toByteArray()
        val seenRanges = mutableListOf<Pair<String?, String?>>()
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        http.createContext("/d/song") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            val ifRange = exchange.requestHeaders.getFirst("If-Range")
            seenRanges += range to ifRange
            when (range) {
                "bytes=4-" -> {
                    val tail = payload.copyOfRange(4, payload.size)
                    exchange.responseHeaders.add("Content-Range", "bytes 4-9/10")
                    exchange.responseHeaders.add("ETag", "\"v1\"")
                    exchange.sendResponseHeaders(206, tail.size.toLong())
                    exchange.responseBody.use { it.write(tail) }
                }
                "bytes=99-" -> {
                    exchange.sendResponseHeaders(416, -1)
                    exchange.close()
                }
                else -> {
                    exchange.responseHeaders.add("ETag", "\"v2\"")
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
            }
        }
        http.start()
        server = http
        val conn = connection({ emptyList() }, InetSocketAddress(InetAddress.getLoopbackAddress(), http.address.port))

        val resumed = conn.open("/d/song", offset = 4L, ifRange = "\"v1\"")
        assertEquals(true, resumed.partial)
        assertEquals("\"v1\"", resumed.etag)
        assertEquals("456789", resumed.stream.use { String(it.readBytes()) })

        val retried = conn.open("/d/song", offset = 99L, ifRange = "\"v1\"")
        assertEquals(false, retried.partial)
        assertEquals("\"v2\"", retried.etag)
        assertEquals("0123456789", retried.stream.use { String(it.readBytes()) })
        assertEquals(
            listOf("bytes=4-" to "\"v1\"", "bytes=99-" to "\"v1\"", null to null),
            seenRanges,
        )
    }
}
