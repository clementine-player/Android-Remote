package de.qspool.clementineremote.backend.sync

import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.ClementineSimpleConnection
import de.qspool.clementineremote.backend.pairing.PairedConnections
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineMessage.ErrorMessage
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import kotlin.concurrent.thread

/**
 * A connection of a background sync's own to a Clementine, while the app isn't connected: it
 * asks for manifests over it, and takes the changes Clementine makes to what's kept, and leaves the app's connection, its player and
 * its notifications alone. [info] is what Clementine said it is when it connected.
 */
internal class BackgroundConnection private constructor(
    private val connection: Connection,
    val info: ResponseClementineInfo,
    private val manifests: MutableSharedFlow<ResponseSyncManifest>,
    private val edits: Channel<List<SyncEdit>>,
    private val disconnected: MutableStateFlow<Boolean>,
) : Closeable {

    /** Whether it's encrypted, as with a paired Clementine. */
    val isEncrypted: Boolean get() = connection.isEncrypted

    /** Sends [message], or drops it once disconnected. */
    fun send(message: ClementineMessage) {
        connection.sendRequest(message)
    }

    /** For [SyncEngine]: songs come from Clementine's HTTP server, on the same address. */
    fun syncConnection(): SyncConnection = ClementineSyncConnection(
        info.serverId,
        ::send,
        manifests,
        connection::getServerAddress,
        isConnected = { !disconnected.value && connection.isConnected },
        disconnected = disconnected,
        reportsState = { ServerFeature.SERVER_FEATURE_SYNC_STATE in info.featuresList },
        takesEdits = { ServerFeature.SERVER_FEATURE_SYNC_EDITS in info.featuresList },
        incomingEdits = edits,
        isEncrypted = connection::isEncrypted,
        psk = { PairedConnections.pskFor(App.getApp(), info.serverId) },
    )

    override fun close() {
        disconnected.value = true
        connection.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT))
        connection.close()
    }

    /** A connection that can be closed from here, even when saying goodbye fails. */
    private class Connection : ClementineSimpleConnection() {
        @Synchronized
        fun close() {
            // Unconditionally close even if mOut is still null: createConnection() may have opened
            // mSocket before failing or timing out.
            closeSocket()
        }
    }

    companion object {
        /** How long a read waits before checking the connection is still open. */
        private const val READ_TIMEOUT_MS = 3000

        /**
         * Connects to Clementine at [host] and [port] with [authCode], and waits up to
         * [timeoutMs] for it to say what it is. Null when it isn't there, refuses the code or
         * doesn't answer.
         */
        fun open(host: String, port: Int, authCode: Int, timeoutMs: Long = 15_000): BackgroundConnection? {
            val connection = Connection()
            // Not a downloader: Clementine tells only other remotes what it is.
            val connect = ClementineMessageFactory.buildConnectMessage(host, port, authCode, false, false)
            if (!connection.createConnection(connect)) {
                connection.close()
                return null
            }
            val manifests = MutableSharedFlow<ResponseSyncManifest>(
                extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
            val edits = Channel<List<SyncEdit>>(Channel.UNLIMITED)
            val info = CompletableDeferred<ResponseClementineInfo?>()
            // Shared with ClementineSyncConnection so manifest waits fail at once if the socket drops.
            val disconnected = MutableStateFlow(false)
            thread(name = "BackgroundConnection", isDaemon = true) {
                while (connection.isConnected) {
                    // Use readRawProtoc so background INFO/PLAYLISTS frames never run through
                    // ClementinePbParser and clobber global App.Clementine or PlaylistManager state.
                    val message = connection.readRawProtoc(READ_TIMEOUT_MS)
                    if (message.isErrorMessage) {
                        if (message.errorMessage == ErrorMessage.TIMEOUT) continue
                        break
                    }
                    when (message.messageType) {
                        MsgType.INFO -> info.complete(message.message.responseClementineInfo)
                        MsgType.SYNC_MANIFEST -> manifests.tryEmit(message.message.responseSyncManifest)
                        MsgType.SYNC_EDITS -> edits.trySend(message.message.responseSyncEdits.editsList)
                        // Such as for a wrong code.
                        MsgType.DISCONNECT -> break
                        else -> {}
                    }
                }
                disconnected.value = true
                edits.close()
                connection.close()
                info.complete(null)
            }
            val answer = runBlocking { withTimeoutOrNull(timeoutMs) { info.await() } }
            if (answer == null) {
                disconnected.value = true
                connection.close()
                return null
            }
            return BackgroundConnection(connection, answer, manifests, edits, disconnected)
        }
    }
}
