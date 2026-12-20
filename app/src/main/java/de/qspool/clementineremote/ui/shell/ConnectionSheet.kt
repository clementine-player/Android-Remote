package de.qspool.clementineremote.ui.shell

import android.content.Context
import android.net.TrafficStats
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.utils.Utilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The Clementine connected to, and how the connection is doing. */
internal data class ConnectionStats(
    /** Clementine's computer, named as at the top of the screen. */
    val host: String,
    val ip: String,
    val port: Int,
    val version: String,
    /** How long the connection has been open, as hours, minutes and seconds. */
    val uptime: String,
    /**
     * Sent and received since connecting, and the rate over the last few seconds; null where
     * Android can't say.
     */
    val traffic: String?,
)

/** What the connection sheet's items do. */
interface ConnectionActions {
    /** Disconnects, to connect to another Clementine. */
    fun onSwitchClementine()

    fun onSettings()

    /** Disconnects, to pair with this Clementine, so that the connection is encrypted. */
    fun onPair()

    /** Disconnects and leaves the app. */
    fun onDisconnect()
}

/**
 * The connection, in a sheet the connection chip opens: the Clementine connected to, its
 * address and version, how long and how much has been sent, and switching to another
 * Clementine, the settings and disconnecting.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ConnectionSheet(actions: ConnectionActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // The uptime and traffic change by themselves, so they're sampled off the composition pass.
    // Seed non-IPC fields synchronously, then sample TrafficStats/TrafficRate on Default.
    val rate = remember { TrafficRate() }
    val stats by produceState(remember(context) { initialConnectionStats(context) }) {
        while (true) {
            value = withContext(Dispatchers.Default) { readConnectionStats(context, rate) }
            delay(STATS_INTERVAL_MILLIS)
        }
    }
    val encryption by RemoteRepository.encryption.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The sheet is a window of its own: its test tags are resource IDs too, for UI Automator.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        ConnectionSheetContent(stats, encryption, actions = object : ConnectionActions {
            override fun onSwitchClementine() {
                onDismiss()
                actions.onSwitchClementine()
            }

            override fun onSettings() {
                onDismiss()
                actions.onSettings()
            }

            override fun onPair() {
                onDismiss()
                actions.onPair()
            }

            override fun onDisconnect() {
                onDismiss()
                actions.onDisconnect()
            }
        })
    }
}

@Composable
internal fun ConnectionSheetContent(
    stats: ConnectionStats,
    encryption: RemoteRepository.Encryption?,
    actions: ConnectionActions,
    modifier: Modifier = Modifier,
    /** Whether to say when the connection isn't encrypted: only with testing features, until pairing is released. */
    showClear: Boolean = BuildConfig.TESTING_FEATURES,
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(
            Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_computer), null, Modifier.size(28.dp))
            }
            Column {
                Text(
                    stringResource(R.string.navigation_drawer_clementine_on, stats.host),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() }.testTag("cnHost"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_check_circle),
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        stringResource(R.string.connection_connected),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        encryption?.takeIf { it == RemoteRepository.Encryption.ENCRYPTED || showClear }?.let {
            EncryptionRow(it, stats.host, actions::onPair)
        }

        Column(Modifier.padding(horizontal = 24.dp)) {
            Fact(R.string.connect_address, stringResource(R.string.connect_server_address, stats.ip, stats.port), "cnAddress")
            if (stats.version.isNotBlank()) {
                Fact(R.string.connection_version, stats.version, "cnVersion")
            }
            if (stats.uptime.isNotBlank()) {
                Fact(R.string.connection_uptime, stats.uptime, "cnTime")
            }
            Fact(
                R.string.connection_traffic,
                stats.traffic ?: stringResource(R.string.connection_traffic_unsupported),
                "cnTraffic",
            )
        }

        HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Item(R.drawable.ic_computer, R.string.connection_switch, R.string.connection_switch_summary, "btnSwitch", actions::onSwitchClementine)
        Item(R.drawable.ic_settings, R.string.menu_settings, null, "btnSettings", actions::onSettings)
        Item(R.drawable.ic_logout, R.string.tasker_disconnect, null, "btnDisconnect", actions::onDisconnect)
    }
}

/**
 * Whether the connection is encrypted: a padlock and what it means, and, while Clementine would
 * encrypt once this device pairs with it, the way to pair.
 */
@Composable
private fun EncryptionRow(encryption: RemoteRepository.Encryption, host: String, onPair: () -> Unit) {
    val encrypted = encryption == RemoteRepository.Encryption.ENCRYPTED
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (encrypted) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp).testTag("cnEncryption"),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                painterResource(if (encrypted) R.drawable.ic_lock else R.drawable.ic_lock_open),
                contentDescription = null,
                tint = if (encrypted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (encrypted) R.string.encryption_encrypted else R.string.encryption_not_encrypted),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(
                        when (encryption) {
                            RemoteRepository.Encryption.ENCRYPTED -> R.string.encryption_encrypted_text
                            RemoteRepository.Encryption.PAIRING_OFFERED -> R.string.encryption_pairing_offered
                            RemoteRepository.Encryption.NOT_OFFERED -> R.string.encryption_not_offered
                        },
                        host,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (encryption == RemoteRepository.Encryption.PAIRING_OFFERED) {
                    Button(onClick = onPair, modifier = Modifier.padding(top = 8.dp).testTag("btnPair")) {
                        Text(stringResource(R.string.pairing_pair))
                    }
                }
            }
        }
    }
}

@Composable
private fun Fact(label: Int, value: String, tag: String) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                stringResource(label),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(136.dp),
            )
            Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).testTag(tag))
        }
    }
}

@Composable
private fun Item(icon: Int, title: Int, summary: Int?, tag: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = summary?.let { { Text(stringResource(it)) } },
        leadingContent = { Icon(painterResource(icon), null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick).testTag(tag),
    )
}

/** Initial stats safe to read synchronously before the first background sample completes. */
private fun initialConnectionStats(context: Context): ConnectionStats {
    val preferences = App.getPreferences()
    val ip = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, "").orEmpty()
    // Fall back to DefaultPort when unset or out of range instead of displaying port 0.
    val port = preferences.getString(SharedPreferencesKeys.SP_KEY_PORT, "")
        ?.toIntOrNull()?.takeIf { it in 1..65535 } ?: Clementine.DefaultPort
    val host = RemoteRepository.outputs.value.computerName
        ?: App.Clementine.hostname?.takeIf { it.isNotBlank() }
        ?: ip.ifBlank { context.getString(R.string.fragment_title_connection) }
    val version = App.Clementine.version ?: ""
    return ConnectionStats(host, ip, port, version, uptime = "", traffic = null)
}

/** The connection now; [rate] keeps the traffic read lately, for how fast it's moving. */
internal fun readConnectionStats(context: Context, rate: TrafficRate): ConnectionStats {
    val base = initialConnectionStats(context)
    val connection = App.ClementineConnection ?: return base

    val millis = System.currentTimeMillis() - connection.startTime
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis)
    val uptime = String.format(
        Locale.US, "%02d:%02d:%02d",
        TimeUnit.MILLISECONDS.toHours(millis),
        TimeUnit.MILLISECONDS.toMinutes(millis) % 60,
        seconds % 60,
    )

    val uid = context.applicationInfo.uid
    val received = TrafficStats.getUidRxBytes(uid)
    val traffic = if (received == TrafficStats.UNSUPPORTED.toLong()) {
        null
    } else {
        val tx = TrafficStats.getUidTxBytes(uid) - connection.startTx
        val rx = received - connection.startRx
        val totals = Utilities.humanReadableBytes(tx, true) + " / " + Utilities.humanReadableBytes(rx, true)
        // Over the last few seconds, so it settles soon after streaming stops.
        val perSecond = rate.add(SystemClock.elapsedRealtime(), tx + rx)
        if (perSecond == null) totals else totals + " (" + Utilities.humanReadableBytes(perSecond, true) + "/s)"
    }
    return base.copy(uptime = uptime, traffic = traffic)
}

private const val STATS_INTERVAL_MILLIS = 500L
