package de.qspool.clementineremote.ui.connect

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A Clementine found on the network, with the tag of its server id if it publishes one (the
 * Zeroconf `sid`), and whether this phone is paired with it.
 */
data class Server(
    val name: String,
    val host: String,
    val port: Int,
    val tag: String? = null,
    val paired: Boolean = false,
)

/** What's happening while connecting to or pairing with a specific Clementine. */
data class ConnectProgress(
    @StringRes val message: Int,
    val host: String,
    val port: Int,
    val name: String? = null,
)

/**
 * One row shown inside the "On your network" card: either a discovered [Server], or a temporary
 * row for a computer being connected to or paired with before (or without) discovery finding it.
 */
data class ConnectServerRow(
    val name: String,
    val host: String,
    val port: Int,
    val paired: Boolean,
    @StringRes val progressMessage: Int?,
    val temporary: Boolean,
    /** The underlying discovered [Server], or null for a temporary row. */
    val server: Server? = null,
) {
    val busy: Boolean get() = progressMessage != null
}

/** Pure helpers for the connect screen's computer list and earlier-address suggestions. */
object ConnectList {

    internal fun normalizeHost(host: String): String = host.trim().lowercase(Locale.ROOT)

    /**
     * Marks each server in [servers] with whether this device is paired with it, reading [store]
     * once rather than on every render.
     *
     * - If the server publishes a Zeroconf [Server.tag], it matches against the tags of server ids
     *   in [store]. A mismatched tag is **not** paired, even if the address matches.
     * - If the server publishes no tag (null or empty), it falls back to address and port.
     */
    fun withPairedStatus(servers: List<Server>, store: PairingStore): List<Server> {
        if (servers.isEmpty()) return emptyList()
        val pairedTags = store.serverIds().map(RemoteKeys::zeroconfTag).toHashSet()
        return servers.map { server ->
            val paired = isPaired(server, pairedTags, store)
            if (server.paired == paired) server else server.copy(paired = paired)
        }
    }

    fun isPaired(server: Server, pairedTags: Set<String>, store: PairingStore): Boolean {
        val tag = server.tag
        if (!tag.isNullOrEmpty()) {
            return tag in pairedTags
        }
        return store.pairingAt(server.host, server.port) != null
    }

    /**
     * Builds the rows for "On your network", matching [progress] to a discovered server by address
     * and port, or prepending a temporary row if the computer isn't listed.
     */
    fun rows(servers: List<Server>, progress: ConnectProgress?): List<ConnectServerRow> {
        val targetHost = progress?.let { normalizeHost(it.host) }
        val targetPort = progress?.port
        var matched = false
        val result = ArrayList<ConnectServerRow>(servers.size + 1)

        for (server in servers) {
            val isMatch = progress != null && !matched &&
                normalizeHost(server.host) == targetHost &&
                server.port == targetPort
            if (isMatch) {
                matched = true
            }
            result.add(
                ConnectServerRow(
                    name = server.name,
                    host = server.host,
                    port = server.port,
                    paired = server.paired,
                    progressMessage = if (isMatch) progress.message else null,
                    temporary = false,
                    server = server,
                ),
            )
        }

        if (progress != null && !matched) {
            val trimmedHost = progress.host.trim()
            val title = progress.name?.takeIf { it.isNotEmpty() } ?: trimmedHost
            result.add(
                0,
                ConnectServerRow(
                    name = title,
                    host = trimmedHost,
                    port = progress.port,
                    paired = false,
                    progressMessage = progress.message,
                    temporary = true,
                    server = null,
                ),
            )
        }

        return result
    }

    /**
     * Earlier addresses to show under "Used before" in the "Enter the address" sheet: up to
     * [limit] (5), filtered as the user types, leaving out an exact match only once [edited] is
     * true so a prefilled address doesn't hide itself.
     */
    fun usedBefore(
        knownHosts: List<String>,
        typed: String,
        edited: Boolean,
        limit: Int = 5,
    ): List<String> {
        val query = typed.trim()
        val matches = if (!edited) {
            knownHosts.filter { it.isNotBlank() }
        } else {
            knownHosts.filter { host ->
                host.isNotBlank() &&
                    !host.equals(query, ignoreCase = true) &&
                    (query.isEmpty() || host.contains(query, ignoreCase = true))
            }
        }
        return matches.take(limit)
    }
}

/**
 * The connect screen's state. [de.qspool.clementineremote.ui.ConnectActivity] still does the
 * connecting and discovery, and sets this state as they go.
 */
class ConnectViewModel : ViewModel() {

    private val _host = MutableStateFlow("")

    /** The last or currently targeted address. */
    val host: StateFlow<String> = _host.asStateFlow()

    private val _knownHosts = MutableStateFlow<List<String>>(emptyList())

    /** Addresses connected to before, to suggest. */
    val knownHosts: StateFlow<List<String>> = _knownHosts.asStateFlow()

    private val _servers = MutableStateFlow<List<Server>>(emptyList())

    /** The Clementines found on the network. */
    val servers: StateFlow<List<Server>> = _servers.asStateFlow()

    private val _searching = MutableStateFlow(true)

    /**
     * Whether the app is looking on the network. False once the local network permission is
     * refused, where there is nothing to look with.
     */
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val _progress = MutableStateFlow<ConnectProgress?>(null)

    /** While connecting or pairing, the target computer and stage; null otherwise. */
    val progress: StateFlow<ConnectProgress?> = _progress.asStateFlow()

    /** Dialogs waiting to be shown after the one showing. */
    private val queued = ArrayDeque<ConnectDialog>()

    private val _dialog = MutableStateFlow<ConnectDialog?>(null)

    /** The dialog shown over the screen, if any. */
    val dialog: StateFlow<ConnectDialog?> = _dialog.asStateFlow()

    /** Shows [dialog] once any shown or waiting are dismissed, unless it's among them already. */
    fun showDialog(dialog: ConnectDialog) {
        when {
            _dialog.value == null -> _dialog.value = dialog
            _dialog.value != dialog && dialog !in queued -> queued.addLast(dialog)
        }
    }

    /**
     * Shows [dialog], replacing [ConnectDialog.EnterAddress] immediately if that sheet is open.
     * Leaves other showing or queued dialogs (such as permissions) undisturbed.
     */
    fun showDialogReplacingEnterAddress(dialog: ConnectDialog) {
        if (_dialog.value == ConnectDialog.EnterAddress) {
            queued.remove(dialog)
            _dialog.value = dialog
        } else {
            showDialog(dialog)
        }
    }

    /** Replaces the currently shown dialog immediately (or closes it if [dialog] is null). */
    fun replaceDialog(dialog: ConnectDialog?) {
        _dialog.value = dialog ?: queued.removeFirstOrNull()
    }

    /** Closes the dialog shown, for the next one waiting. */
    fun dismissDialog() {
        _dialog.value = queued.removeFirstOrNull()
    }

    fun setHost(host: String) {
        _host.value = host
    }

    fun setKnownHosts(hosts: Collection<String>) {
        _knownHosts.value = hosts.filter { it.isNotBlank() }
    }

    fun setSearching(searching: Boolean) {
        _searching.value = searching
    }

    fun setServers(servers: List<Server>) {
        _servers.value = servers
    }

    /** Shows that connecting or pairing is under way for [host]:[port] (called [name] if known). */
    fun showProgress(@StringRes message: Int, host: String, port: Int, name: String? = null) {
        _progress.value = ConnectProgress(message, host, port, name)
    }

    /** Updates the progress stage while keeping the active target computer. */
    fun updateProgress(@StringRes message: Int) {
        val current = _progress.value ?: return
        _progress.value = current.copy(message = message)
    }

    /** Connecting or pairing has ended, one way or another. */
    fun hideProgress() {
        _progress.value = null
    }

    private val _onPhone = MutableStateFlow(0)

    /** How many songs are saved on this phone, to play without Clementine; 0 for none. */
    val onPhone: StateFlow<Int> = _onPhone.asStateFlow()

    fun setOnPhone(songs: Int) {
        _onPhone.value = songs
    }

    private val _pairingWords = MutableStateFlow<List<String>>(emptyList())

    /** The words pairing codes are made of, in order, to suggest as they're typed; empty until read. */
    val pairingWords: StateFlow<List<String>> = _pairingWords.asStateFlow()

    fun setPairingWords(words: List<String>) {
        _pairingWords.value = words
    }

    val isConnecting: Boolean
        get() = _progress.value != null
}
