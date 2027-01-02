package de.qspool.clementineremote.ui.connect

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.pairing.PairingLink
import de.qspool.clementineremote.ui.shell.Fold
import de.qspool.clementineremote.ui.shell.foldAcross
import de.qspool.clementineremote.ui.shell.isTablet
import de.qspool.clementineremote.ui.theme.ClementineBrand

/** What the user does on the connect screen. */
interface ConnectActions {

    /** Connect to [host], typed or picked in the "Enter the address" sheet. */
    fun onConnect(host: String)

    /** Open the "Enter the address" sheet. */
    fun onEnterAddress() {}

    /** Connect to a Clementine found on the network. */
    fun onServer(server: Server)

    /** Stop connecting or pairing. */
    fun onCancel()

    /** Look for Clementines on the network again. */
    fun onSearchAgain()

    /** Open the settings. */
    fun onSettings()

    /** Connect again, with the auth code Clementine asked for. */
    fun onAuthCode(code: Int)

    /** Ask Android for [permissions], once told why. */
    fun onRequestPermissions(permissions: List<String>)

    /** Open the app's page in Android's settings, to allow a permission refused for good. */
    fun onOpenAppSettings()

    /** Play what's on this phone, without Clementine: stops connecting, if it is. */
    fun onPlayOnPhone() {}

    /** Open the eight-word pairing sheet for [chooser]'s computer. */
    fun onTypeWords(chooser: ConnectDialog.PairChooser) {}

    /** Pair with the Clementine [dialog] is for, over [code], the words typed. */
    fun onPairWithWords(dialog: ConnectDialog.PairByWords, code: String) {}

    /** Pair with the Clementine whose code was scanned, as [link] says. */
    fun onPairWithLink(link: PairingLink) {}

    /**
     * Open the camera, to scan Clementine's pairing code. When opened from the pairing chooser
     * (or its word sheet), [returnTo] brings the user back to that chooser on cancel.
     */
    fun onScanCode(returnTo: ConnectDialog.PairChooser? = null) {}

    /**
     * The camera saw a QR code with [text]: if it's Clementine's pairing code, close the camera
     * and ask whether to pair. Returns whether it was one.
     */
    fun onCodeScanned(text: String): Boolean = false

    /** Pair again with the Clementine [name] at [host] and [port], opening the pairing chooser. */
    fun onPairAgain(host: String, port: Int, name: String) {}
}

/**
 * The connect screen: Clementine's header, the Clementines found on the network (or how to find
 * them), and quieter ways to connect when a computer isn't listed. Progress shows on the
 * computer's own row. With songs on this phone, it offers to play them instead.
 */
@Composable
fun ConnectScreen(viewModel: ConnectViewModel, actions: ConnectActions) {
    val host by viewModel.host.collectAsStateWithLifecycle()
    val knownHosts by viewModel.knownHosts.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val searching by viewModel.searching.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val dialog by viewModel.dialog.collectAsStateWithLifecycle()
    val onPhone by viewModel.onPhone.collectAsStateWithLifecycle()
    val pairingWords by viewModel.pairingWords.collectAsStateWithLifecycle()
    ConnectContent(
        servers = servers,
        searching = searching,
        progress = progress,
        actions = actions,
        onPhone = onPhone,
    )
    ConnectDialogs(
        dialog = dialog,
        host = host,
        knownHosts = knownHosts,
        actions = actions,
        pairingWords = pairingWords,
        onDismiss = viewModel::dismissDialog,
        onReplaceDialog = viewModel::replaceDialog,
    )
}

@Composable
internal fun ConnectContent(
    servers: List<Server>,
    searching: Boolean,
    progress: ConnectProgress?,
    actions: ConnectActions,
    modifier: Modifier = Modifier,
    /** How many songs are saved on this phone, to play without Clementine; 0 for none. */
    onPhone: Int = 0,
) {
    val body = @Composable { bodyModifier: Modifier ->
        Body(servers, searching, progress, actions, onPhone, bodyModifier)
    }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    BoxWithConstraints(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .onGloballyPositioned { bounds = it.boundsInWindow() },
    ) {
        val fold = foldAcross(bounds)
        if (fold is Fold.Vertical) {
            // Half-open like a book: the header on one side of the fold, the rest on the other.
            // Bound icon size by both pane width and height so the wrapped title doesn't clip.
            val iconSize = minOf(fold.before - 48.dp, maxHeight - SPACE_AROUND_LANDSCAPE_ICON).coerceIn(48.dp, 168.dp)
            Row(Modifier.fillMaxSize()) {
                Header(actions::onSettings, fill = true, iconSize = iconSize, Modifier.width(fold.before).fillMaxHeight())
                Spacer(Modifier.width(fold.width))
                body(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).statusBarsPadding())
            }
        } else if (fold is Fold.Horizontal) {
            // Set down like a laptop: the header above the fold, the rest below it. Clementine is as
            // large as the space above leaves room for, under the settings button and over the name.
            val iconSize = (fold.before - SPACE_AROUND_ICON).coerceIn(48.dp, 168.dp)
            Column(Modifier.fillMaxSize()) {
                Header(actions::onSettings, fill = true, iconSize, Modifier.height(fold.before).fillMaxWidth())
                Spacer(Modifier.height(fold.width))
                body(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))
            }
        } else if (maxWidth > maxHeight) {
            // Landscape: the header down the left, the rest beside it.
            // Scale down on short screens or narrow split panes so the header fits vertically.
            val iconSize = minOf(maxWidth / 2 - 48.dp, maxHeight - SPACE_AROUND_LANDSCAPE_ICON).coerceIn(48.dp, 168.dp)
            Row(Modifier.fillMaxSize()) {
                Header(actions::onSettings, fill = true, iconSize = iconSize, Modifier.weight(1f).fillMaxHeight())
                body(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).statusBarsPadding())
            }
        } else {
            // Portrait: cap the mark at 120 dp so the "On your network" list sits higher, scaling
            // down on short screens so the page still fits cleanly.
            val iconSize = (maxHeight - SPACE_BELOW_ICON).coerceIn(96.dp, 120.dp)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Header(actions::onSettings, fill = false, iconSize, Modifier.fillMaxWidth())
                body(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Header(onSettings: () -> Unit, fill: Boolean, iconSize: Dp, modifier: Modifier) {
    Column(
        modifier
            .background(ClementineBrand.gradient)
            .statusBarsPadding()
            .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = onSettings, modifier = Modifier.testTag("btnSettings")) {
                Icon(
                    painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.menu_settings),
                    tint = ClementineBrand.OnBrand,
                )
            }
        }
        if (fill) {
            // Filling the height, as in landscape: Clementine in the middle of it.
            Spacer(Modifier.weight(1f))
        }
        Image(
            painterResource(R.drawable.icon_large),
            contentDescription = null,
            modifier = Modifier.size(iconSize),
        )
        Text(
            stringResource(R.string.app_name),
            color = ClementineBrand.OnBrand,
            fontSize = 36.sp,
            lineHeight = 44.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp).semantics { heading() },
        )
        if (fill) {
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Body(
    servers: List<Server>,
    searching: Boolean,
    progress: ConnectProgress?,
    actions: ConnectActions,
    onPhone: Int,
    modifier: Modifier,
) {
    val busy = progress != null
    val rows = remember(servers, progress) { ConnectList.rows(servers, progress) }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val mainCardColor = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

    Column(
        modifier
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // Section 1: On your network
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.connect_on_network),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(
                    onClick = actions::onSearchAgain,
                    enabled = !busy,
                    modifier = Modifier
                        .alpha(if (busy) 0.45f else 1f)
                        .testTag("btnSearchAgain"),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_refresh),
                        contentDescription = stringResource(R.string.connect_search_again),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(
                color = mainCardColor,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (rows.isNotEmpty()) {
                    Column {
                        rows.forEachIndexed { index, row ->
                            if (index > 0) {
                                HorizontalDivider(
                                    thickness = Dp.Hairline,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                            ServerRow(
                                row = row,
                                dimmed = busy && !row.busy,
                                onSelect = {
                                    row.server?.let(actions::onServer)
                                },
                                onCancel = actions::onCancel,
                                index = index,
                            )
                        }
                    }
                } else if (searching) {
                    Searching()
                } else {
                    NotSearching(actions::onOpenAppSettings)
                }
            }
        }

        // Section 2: Not listed?
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(R.string.connect_not_listed, Modifier.padding(horizontal = 8.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    SmallActionRow(
                        icon = R.drawable.ic_qr_code,
                        title = stringResource(R.string.pairing_scan_code),
                        detail = stringResource(R.string.connect_scan_detail),
                        enabled = !busy,
                        onClick = { actions.onScanCode(returnTo = null) },
                        modifier = Modifier.testTag("btnScanCode"),
                    )
                    HorizontalDivider(
                        thickness = Dp.Hairline,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    SmallActionRow(
                        icon = R.drawable.ic_public,
                        title = stringResource(R.string.connect_enter_address),
                        detail = stringResource(R.string.connect_enter_address_detail),
                        enabled = !busy,
                        onClick = actions::onEnterAddress,
                        modifier = Modifier.testTag("btnEnterAddress"),
                    )
                }
            }
        }

        // Optional Section 3: Or play what's on this phone
        if (onPhone > 0) {
            val tablet = isTablet()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle(R.string.sync_connect_or_play, Modifier.padding(horizontal = 8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SmallActionRow(
                        icon = if (tablet) R.drawable.ic_tablet else R.drawable.ic_smartphone,
                        title = stringResource(if (tablet) R.string.sync_on_this_tablet else R.string.sync_on_this_phone),
                        detail = pluralStringResource(
                            if (busy) R.plurals.sync_connect_stops else R.plurals.sync_connect_songs,
                            onPhone,
                            onPhone,
                        ),
                        enabled = true,
                        onClick = actions::onPlayOnPhone,
                        modifier = Modifier.testTag("playOnPhone"),
                    )
                }
            }
        }

        // Footer
        Text(
            stringResource(R.string.connect_requirements, stringResource(R.string.clementine_version)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
internal fun SectionTitle(@StringRes text: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { heading() },
    )
}

/** A large row in "On your network": shows a computer, its paired status, or live progress with Cancel. */
@Composable
private fun ServerRow(
    row: ConnectServerRow,
    dimmed: Boolean,
    onSelect: () -> Unit,
    onCancel: () -> Unit,
    index: Int,
) {
    val addressDetail = if (row.port == Clementine.DefaultPort) {
        row.host
    } else {
        stringResource(R.string.connect_server_address, row.host, row.port)
    }

    if (row.busy) {
        val statusText = stringResource(row.progressMessage!!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 80.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {}
                    .testTag("server$index"),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LargeServerIcon()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        row.name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("btnCancel"),
                ) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 80.dp)
                .alpha(if (dimmed) 0.45f else 1f)
                .clickable(enabled = !dimmed, onClick = onSelect)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("server$index"),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LargeServerIcon()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    row.name,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.paired) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            stringResource(R.string.connect_server_paired, addressDetail),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        addressDetail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun LargeServerIcon() {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_computer),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * A quieter row used in "Not listed?", "Or play what's on this phone", "Used before" and the
 * pairing sheet.
 */
@Composable
internal fun SmallActionRow(
    @DrawableRes icon: Int,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!detail.isNullOrEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun NotSearching(onOpenSettings: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp)
            .testTag("notSearching"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_wifi_off),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.connect_nearby_devices_off),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.connect_nearby_devices_off_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.padding(top = 8.dp).testTag("openSettings"),
            ) {
                Text(stringResource(R.string.open_settings))
            }
        }
    }
}

@Composable
private fun Searching() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp)
            .semantics(mergeDescendants = true) {}
            .testTag("searching"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.connect_searching),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.connect_searching_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** About what the rest of the screen needs in portrait, with the system bars. */
private val SPACE_BELOW_ICON = 560.dp

/** About what the header needs besides Clementine: the status bar, settings button and name. */
private val SPACE_AROUND_ICON = 170.dp

/** Extra vertical allowance in side-by-side landscape where the title can wrap onto two lines. */
private val SPACE_AROUND_LANDSCAPE_ICON = 220.dp
