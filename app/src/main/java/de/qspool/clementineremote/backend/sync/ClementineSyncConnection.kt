package de.qspool.clementineremote.backend.sync

import de.qspool.clementineremote.backend.pairing.EncryptedHttp
import de.qspool.clementineremote.backend.pairing.Psk
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ClientSyncFeature
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncEditsResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditResult
import de.qspool.clementineremote.backend.streaming.Renderer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/**
 * The connected Clementine, for [SyncEngine]: manifests are asked for over the remote's
 * connection ([send], answered on [manifests]), and songs are fetched from its HTTP server, on
 * the same address and port ([server]).
 */
class ClementineSyncConnection(
    override val serverId: String,
    private val send: (ClementineMessage) -> Unit,
    private val manifests: Flow<ResponseSyncManifest>,
    private val server: () -> InetSocketAddress?,
    private val timeoutMs: Long = MANIFEST_TIMEOUT_MS,
    private val isConnected: () -> Boolean = { true },
    private val disconnected: Flow<Boolean> = emptyFlow(),
    /** Whether Clementine takes REPORT_SYNC_STATE (SERVER_FEATURE_SYNC_STATE). */
    private val reportsState: () -> Boolean = { false },
    /**
     * Whether to tell Clementine the phone takes changes to its rules (SERVER_FEATURE_SYNC_EDITS).
     */
    private val takesEdits: () -> Boolean = { false },
    /** Those changes as they arrive, or null when [Syncer] hears them itself, on the app's own connection. */
    private val incomingEdits: ReceiveChannel<List<SyncEdit>>? = null,
    /**
     * Whether the connection is inside TLS. Songs are then fetched inside TLS too, with [psk]:
     * Clementine refuses them in the clear.
     */
    private val isEncrypted: () -> Boolean = { false },
    private val psk: () -> Psk? = { null },
) : SyncConnection {

    override fun reportState(state: RequestReportSyncState) {
        if (!reportsState() || !isConnected()) return
        send(ClementineMessage(syncStateMessage(state, takesEdits())))
    }

    override val bringsEdits: Boolean get() = incomingEdits != null && reportsState() && takesEdits()

    override suspend fun edits(timeoutMs: Long): List<SyncEdit> {
        val incoming = incomingEdits ?: return emptyList()
        return incoming.tryReceive().getOrNull()
            // Closed when the connection is, which ends the wait.
            ?: withTimeoutOrNull(timeoutMs) { incoming.receiveCatching().getOrNull() }
            ?: emptyList()
    }

    override fun answerEdits(results: List<SyncEditResult>) = send(ClementineMessage(syncEditsResultMessage(results)))

    override fun manifest(request: RequestSyncManifest): ResponseSyncManifest = runBlocking {
        // Fail fast when already offline instead of blocking MANIFEST_TIMEOUT_MS per rule.
        if (!isConnected()) {
            throw IOException("Not connected")
        }
        // Listening before asking, so the answer can't come first.
        val answer = async(start = CoroutineStart.UNDISPATCHED) {
            manifests.first { it.sourceId == request.sourceId }
        }
        // UNDISPATCHED subscribes before send(); awaitCancellation() keeps an empty/completed
        // disconnect flow (such as the default emptyFlow()) from winning select().
        val disconnect = async(start = CoroutineStart.UNDISPATCHED) {
            if (disconnected.firstOrNull { it } != true) awaitCancellation()
        }
        send(
            ClementineMessage(
                ClementineMessage.getMessageBuilder(MsgType.REQUEST_SYNC_MANIFEST)
                    .setRequestSyncManifest(request)
            )
        )
        try {
            withTimeout(timeoutMs) {
                // Race manifest arrival against connection loss so disconnects abort immediately.
                select {
                    answer.onAwait {
                        disconnect.cancel()
                        it
                    }
                    disconnect.onAwait {
                        answer.cancel()
                        throw IOException("Disconnected waiting for ${request.sourceId}")
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            answer.cancel()
            disconnect.cancel()
            throw IOException("Clementine didn't answer for ${request.sourceId}")
        }
    }

    override fun open(path: String): InputStream = open(path, offset = 0L, ifRange = null).stream

    override fun open(path: String, offset: Long, ifRange: String?): OpenedSyncStream {
        val url = resolveOnServer(path, server())
            ?: throw IOException("Not a download from the connected Clementine: $path")
        val answer = get(url, offset, ifRange)
        if (offset > 0 && answer.status == 416) {
            // Range Not Satisfiable (file shrunk on server): retry from byte 0.
            answer.close()
            return whole(get(url, offset = 0L, ifRange = null), path)
        }
        if (answer.status == HttpURLConnection.HTTP_PARTIAL && offset > 0) {
            // Confirm the server resumed at our exact offset before appending to a .part file.
            if (answer.header("Content-Range")?.startsWith("bytes $offset-") == true) {
                return OpenedSyncStream(answer.body(), partial = true, etag = answer.header("ETag"))
            }
            // Unexpected Content-Range: retry cleanly from 0 rather than appending corrupt bytes.
            answer.close()
            return whole(get(url, offset = 0L, ifRange = null), path)
        }
        return whole(answer, path)
    }

    /** The song in [answer], which has to be all of it. */
    private fun whole(answer: Answer, path: String): OpenedSyncStream {
        if (answer.status != HttpURLConnection.HTTP_OK) {
            answer.close()
            throw IOException("Clementine answered ${answer.status} for $path")
        }
        return OpenedSyncStream(answer.body(), partial = false, etag = answer.header("ETag"))
    }

    /** Clementine's answer over HTTP, in the clear or inside TLS. */
    private class Answer(
        val status: Int,
        val header: (String) -> String?,
        val body: () -> InputStream,
        val close: () -> Unit,
    )

    private fun get(url: String, offset: Long, ifRange: String?): Answer {
        val headers = buildMap<String, String> {
            if (offset > 0) {
                put("Range", "bytes=$offset-")
                if (!ifRange.isNullOrBlank()) put("If-Range", ifRange)
            }
        }
        return if (isEncrypted()) getEncrypted(URI(url), headers) else getInTheClear(url, headers)
    }

    private fun getEncrypted(url: URI, headers: Map<String, String>): Answer {
        val address = server() ?: throw IOException("Not connected")
        // Never in the clear instead: a paired Clementine isn't talked to that way.
        val key = psk() ?: throw IOException("Not paired with this Clementine")
        val port = if (url.port >= 0) url.port else 80
        val answer = EncryptedHttp.get(
            url,
            // The same address as the connection, which the URL's host is known to be.
            address.address?.let { InetSocketAddress(it, port) } ?: InetSocketAddress(address.hostString, port),
            key,
            headers,
            CONNECT_TIMEOUT_MS,
            READ_TIMEOUT_MS,
        )
        return Answer(answer.status, answer::header, { answer.body }, answer::close)
    }

    private fun getInTheClear(url: String, headers: Map<String, String>): Answer {
        val connection = URL(url).openConnection() as HttpURLConnection
        // A redirect could send the download anywhere, so only Clementine's own answer counts.
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return Answer(
            connection.responseCode, connection::getHeaderField, { connection.inputStream }, connection::disconnect,
        )
    }

    companion object {
        /**
         * Where to fetch [path] from: the computer Clementine is on, or nowhere. Sync only ever
         * downloads from the Clementine it's connected to, so an absolute URL counts only when it
         * is http on that same host. Another port there reaches nothing the connection itself
         * couldn't, so it's allowed. Another host, another scheme or a user name is refused rather
         * than fetched.
         */
        fun resolveOnServer(path: String, server: InetSocketAddress?): String? {
            val url = Renderer.resolve(path, server) ?: return null
            val base = Renderer.resolve("/", server) ?: return null
            return try {
                val target = URI(url)
                val own = URI(base)
                val sameServer = target.scheme.equals("http", ignoreCase = true) &&
                    target.rawUserInfo == null &&
                    target.host.equals(own.host, ignoreCase = true)
                if (sameServer) url else null
            } catch (e: URISyntaxException) {
                null
            }
        }

        /**
         * REPORT_SYNC_STATE, telling Clementine [state], and, with [takesEdits], that the phone
         * takes changes to its rules.
         */
        fun syncStateMessage(state: RequestReportSyncState, takesEdits: Boolean = false): Message.Builder =
            ClementineMessage.getMessageBuilder(MsgType.REPORT_SYNC_STATE)
                .setRequestReportSyncState(
                    if (takesEdits) {
                        state.toBuilder().addFeatures(ClientSyncFeature.CLIENT_SYNC_FEATURE_EDITS).build()
                    } else {
                        state
                    }
                )

        /** REPORT_SYNC_EDITS_RESULT, answering changes from Clementine with [results]. */
        fun syncEditsResultMessage(results: List<SyncEditResult>): Message.Builder =
            ClementineMessage.getMessageBuilder(MsgType.REPORT_SYNC_EDITS_RESULT)
                .setRequestReportSyncEditsResult(
                    RequestReportSyncEditsResult.newBuilder().addAllResults(results)
                )

        /** Resolving a big artist or playlist takes Clementine a moment. */
        private const val MANIFEST_TIMEOUT_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 30_000
    }
}
