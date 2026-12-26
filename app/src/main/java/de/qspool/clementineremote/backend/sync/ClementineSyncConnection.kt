package de.qspool.clementineremote.backend.sync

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
        val connection = openHttp(url, offset, ifRange)
        val code = connection.responseCode
        if (offset > 0 && code == 416) {
            // Range Not Satisfiable (file shrunk on server): retry from byte 0.
            connection.disconnect()
            val retry = openHttp(url, offset = 0L, ifRange = null)
            val retryCode = retry.responseCode
            if (retryCode != HttpURLConnection.HTTP_OK) {
                retry.disconnect()
                throw IOException("Clementine answered $retryCode for $path")
            }
            return OpenedSyncStream(retry.inputStream, partial = false, etag = retry.getHeaderField("ETag"))
        }
        if (code == HttpURLConnection.HTTP_PARTIAL && offset > 0) {
            // Confirm the server resumed at our exact offset before appending to a .part file.
            val contentRange = connection.getHeaderField("Content-Range")
            if (contentRange != null && contentRange.startsWith("bytes $offset-")) {
                return OpenedSyncStream(
                    connection.inputStream,
                    partial = true,
                    etag = connection.getHeaderField("ETag"),
                )
            }
            // Unexpected Content-Range: retry cleanly from 0 rather than appending corrupt bytes.
            connection.disconnect()
            val retry = openHttp(url, offset = 0L, ifRange = null)
            val retryCode = retry.responseCode
            if (retryCode != HttpURLConnection.HTTP_OK) {
                retry.disconnect()
                throw IOException("Clementine answered $retryCode for $path")
            }
            return OpenedSyncStream(retry.inputStream, partial = false, etag = retry.getHeaderField("ETag"))
        }
        if (code != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            throw IOException("Clementine answered $code for $path")
        }
        return OpenedSyncStream(
            connection.inputStream,
            partial = false,
            etag = connection.getHeaderField("ETag"),
        )
    }

    private fun openHttp(url: String, offset: Long, ifRange: String?): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        // A redirect could send the download anywhere, so only Clementine's own answer counts.
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        if (offset > 0) {
            connection.setRequestProperty("Range", "bytes=$offset-")
            if (!ifRange.isNullOrBlank()) {
                connection.setRequestProperty("If-Range", ifRange)
            }
        }
        return connection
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
