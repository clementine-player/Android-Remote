package de.qspool.clementineremote.ui.connect

import android.Manifest
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.pairing.PairingLink

/** A dialog or sheet over the connect screen. */
sealed interface ConnectDialog {

    /**
     * Something to tell the user, such as why connecting failed; with [playOnPhone], it offers to
     * play what's on this phone instead.
     */
    data class Message(val title: String, val text: String, val playOnPhone: Boolean = false) : ConnectDialog

    /** Clementine wants the auth code shown in its network remote settings. */
    data object AuthCode : ConnectDialog

    /** Why the app asks for [permissions], before Android asks. */
    data class Permissions(val permissions: List<String>) : ConnectDialog

    /** Sheet for typing an address or picking one used before. */
    data object EnterAddress : ConnectDialog

    /**
     * Choose how to pair with the Clementine [name] at [host] and [port]: scan its code or type the
     * words. [again] when this device was paired with it before; [needed] when opened because
     * Clementine refused an unpaired device.
     */
    data class PairChooser(
        val host: String,
        val port: Int,
        val name: String,
        val again: Boolean = false,
        val needed: Boolean = false,
    ) : ConnectDialog

    /**
     * Pair with the Clementine at [host] and [port] by typing the words it shows; [name] is what to
     * call it. [again] when this device was paired with it before. Cancelling returns to [returnTo]
     * if opened from the pairing chooser.
     */
    data class PairByWords(
        val host: String,
        val port: Int,
        val name: String,
        val again: Boolean = false,
        val returnTo: PairChooser? = null,
    ) : ConnectDialog

    /**
     * What answered at [host] and [port] as the paired Clementine [name] couldn't prove it's that
     * Clementine, as after reinstalling it, or if it's something else pretending.
     */
    data class IdentityChanged(val host: String, val port: Int, val name: String) : ConnectDialog

    /** The Clementine [name] at [host] and [port] says this device was removed from its paired devices. */
    data class Removed(val host: String, val port: Int, val name: String) : ConnectDialog

    /**
     * A pairing code was scanned: pair with the Clementine it's from? With [replacing], the name
     * of that Clementine, this device is paired with it already, and pairing again replaces that.
     */
    data class PairFromLink(val link: PairingLink, val replacing: String? = null) : ConnectDialog

    /**
     * The camera, scanning for Clementine's pairing code. Cancelling returns to [returnTo] if
     * opened from the pairing chooser, or to the connect screen if null.
     */
    data class ScanCode(val returnTo: PairChooser? = null) : ConnectDialog
}

/** Shows [dialog]; [onDismiss] closes it. */
@Composable
internal fun ConnectDialogs(
    dialog: ConnectDialog?,
    actions: ConnectActions,
    /** The words pairing codes are made of, in order, to suggest as they're typed. */
    pairingWords: List<String> = emptyList(),
    host: String = "",
    knownHosts: List<String> = emptyList(),
    onReplaceDialog: (ConnectDialog?) -> Unit = {},
    onDismiss: () -> Unit,
) {
    when (dialog) {
        null -> {}
        is ConnectDialog.Message -> MessageDialog(dialog, onDismiss) {
            onDismiss()
            actions.onPlayOnPhone()
        }
        ConnectDialog.EnterAddress -> EnterAddressSheet(
            initialHost = host,
            knownHosts = knownHosts,
            onDismiss = onDismiss,
            onConnect = { entered ->
                onDismiss()
                actions.onConnect(entered)
            },
        )
        is ConnectDialog.PairChooser -> PairChooserSheet(
            dialog = dialog,
            onDismiss = onDismiss,
            onScan = { actions.onScanCode(returnTo = dialog) },
            onTypeWords = { actions.onTypeWords(dialog) },
        )
        is ConnectDialog.ScanCode -> ScanCodeScreen(
            onScanned = actions::onCodeScanned,
            onOpenAppSettings = actions::onOpenAppSettings,
            onDismiss = {
                if (dialog.returnTo != null) {
                    onReplaceDialog(dialog.returnTo)
                } else {
                    onDismiss()
                }
            },
        )
        ConnectDialog.AuthCode -> AuthCodeDialog(onDismiss) {
            onDismiss()
            actions.onAuthCode(it)
        }
        is ConnectDialog.PairByWords -> PairByWordsSheet(
            dialog = dialog,
            words = pairingWords,
            onDismiss = {
                if (dialog.returnTo != null) {
                    onReplaceDialog(dialog.returnTo)
                } else {
                    onDismiss()
                }
            },
            onPair = {
                onDismiss()
                actions.onPairWithWords(dialog, it)
            },
            onScan = {
                if (dialog.returnTo == null) {
                    onDismiss()
                }
                actions.onScanCode(returnTo = dialog.returnTo)
            },
        )
        is ConnectDialog.IdentityChanged -> PairingPromptDialog(
            title = stringResource(R.string.pairing_identity_changed_title, dialog.name),
            text = stringResource(R.string.pairing_identity_changed_text, dialog.name),
            // Not pairing again is the safer answer here, so it's the one that stands out.
            pairStandsOut = false,
            onDismiss = onDismiss,
        ) {
            onDismiss()
            actions.onPairAgain(dialog.host, dialog.port, dialog.name)
        }
        is ConnectDialog.Removed -> PairingPromptDialog(
            title = stringResource(R.string.pairing_removed_title, dialog.name),
            text = stringResource(R.string.pairing_removed_text, dialog.name),
            pairStandsOut = true,
            onDismiss = onDismiss,
        ) {
            onDismiss()
            actions.onPairAgain(dialog.host, dialog.port, dialog.name)
        }
        is ConnectDialog.PairFromLink -> PairFromLinkDialog(dialog, onDismiss) {
            onDismiss()
            actions.onPairWithLink(dialog.link)
        }
        is ConnectDialog.Permissions -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.permissions_required_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).testTag("permissionsText"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.permissions_intro))
                    dialog.permissions.mapNotNull(::permissionReason).forEach { Text(stringResource(it)) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismiss()
                        actions.onRequestPermissions(dialog.permissions)
                    },
                    modifier = Modifier.testTag("btnPermissionsContinue"),
                ) { Text(stringResource(R.string.dialog_continue)) }
            },
        )
    }
}

/** Sheet for connecting by typing an address, or picking one used before. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun EnterAddressSheet(
    initialHost: String,
    knownHosts: List<String>,
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(initialHost) }
    var edited by rememberSaveable { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val trimmed = draft.trim()
    val suggestions = remember(knownHosts, draft, edited) {
        ConnectList.usedBefore(knownHosts, draft, edited)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { SheetDragHandle() },
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
        // The sheet is a window of its own: its test tags are resource IDs too, for UI Automator.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                .testTag("enterAddressSheet"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.connect_enter_address),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    edited = true
                },
                label = { Text(stringResource(R.string.connect_address)) },
                placeholder = { Text("192.168.1.20") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = {
                    if (trimmed.isNotEmpty()) {
                        onConnect(trimmed)
                    }
                }),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .focusRequester(focusRequester)
                    .testTag("etIp"),
            )
            Button(
                onClick = { if (trimmed.isNotEmpty()) onConnect(trimmed) },
                enabled = trimmed.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("btnConnect"),
            ) {
                Text(stringResource(R.string.connectdialog_connect))
            }
            if (suggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(R.string.connect_used_before, Modifier.padding(horizontal = 8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            suggestions.forEachIndexed { index, suggestion ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        thickness = Dp.Hairline,
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                    )
                                }
                                SmallActionRow(
                                    icon = R.drawable.ic_history,
                                    title = suggestion,
                                    onClick = { onConnect(suggestion.trim()) },
                                    modifier = Modifier.testTag("usedBefore$index"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Sheet for choosing how to pair with a known Clementine: scan its code or type the eight words. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun PairChooserSheet(
    dialog: ConnectDialog.PairChooser,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onTypeWords: () -> Unit,
) {
    val whereToLook = stringResource(R.string.pairing_chooser_text)
    val body = if (dialog.needed) {
        stringResource(R.string.pairing_chooser_needed, dialog.name) + " " + whereToLook
    } else {
        whereToLook
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { SheetDragHandle() },
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
        // The sheet is a window of its own: its test tags are resource IDs too, for UI Automator.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                .testTag("pairChooser"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(
                    if (dialog.again) R.string.pairing_again_title else R.string.pairing_words_title,
                    dialog.name,
                ),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    SmallActionRow(
                        icon = R.drawable.ic_qr_code,
                        title = stringResource(R.string.pairing_scan_code),
                        detail = stringResource(R.string.pairing_chooser_scan_detail),
                        onClick = onScan,
                        modifier = Modifier.testTag("btnScanCode"),
                    )
                    HorizontalDivider(
                        thickness = Dp.Hairline,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    SmallActionRow(
                        icon = R.drawable.ic_keyboard,
                        title = stringResource(R.string.pairing_type_words),
                        detail = stringResource(R.string.pairing_chooser_words_detail),
                        onClick = onTypeWords,
                        modifier = Modifier.testTag("btnTypeWords"),
                    )
                }
            }
        }
    }
}

/** Standard bottom-sheet drag handle with a full 48 dp touch target. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetDragHandle() {
    Box(
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        BottomSheetDefaults.DragHandle()
    }
}

/** What [permission] is for, in the words the app asks for it with. */
private fun permissionReason(permission: String): Int? = when (permission) {
    Manifest.permission.ACCESS_LOCAL_NETWORK -> R.string.permission_local_network
    Manifest.permission.POST_NOTIFICATIONS -> R.string.permission_notifications
    Manifest.permission.READ_PHONE_STATE -> R.string.permission_phone
    Manifest.permission.WRITE_EXTERNAL_STORAGE -> R.string.permission_storage
    else -> null
}

@Composable
private fun MessageDialog(message: ConnectDialog.Message, onDismiss: () -> Unit, onPlayOnPhone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(message.title) },
        text = {
            Text(
                message.text,
                modifier = Modifier.verticalScroll(rememberScrollState()).testTag("messageText"),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("btnMessageClose")) {
                Text(stringResource(R.string.dialog_close))
            }
        },
        dismissButton = if (message.playOnPhone) {
            {
                TextButton(onClick = onPlayOnPhone, modifier = Modifier.testTag("btnMessagePlayOnPhone")) {
                    Text(stringResource(R.string.sync_play_on_phone))
                }
            }
        } else {
            null
        },
    )
}

/** Asks for the auth code; OK only once it's a number. */
@Composable
private fun AuthCodeDialog(onDismiss: () -> Unit, onCode: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val code = text.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.input_auth_code)) },
        text = {
            OutlinedTextField(
                text,
                onValueChange = { text = it.filter(Char::isDigit).take(MAX_CODE_DIGITS) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.testTag("authCodeField"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { code?.let(onCode) },
                enabled = code != null,
                modifier = Modifier.testTag("btnAuthCodeOk"),
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
        },
    )
}

/** As many digits as always fit an Int, which the protocol sends the code as. */
private const val MAX_CODE_DIGITS = 9

/**
 * Asks before pairing from a scanned code, naming the address it would pair with, as anything
 * can show a code. Pairing again with a Clementine this device is paired with already asks more
 * warily, with Cancel the button that stands out.
 */
@Composable
private fun PairFromLinkDialog(dialog: ConnectDialog.PairFromLink, onDismiss: () -> Unit, onPair: () -> Unit) {
    val replacing = dialog.replacing
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_qr_code), contentDescription = null) },
        title = {
            Text(
                if (replacing == null) {
                    stringResource(R.string.pairing_link_title, dialog.link.hosts.first())
                } else {
                    stringResource(R.string.pairing_replace_title, replacing)
                },
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()).testTag("pairFromLinkText"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (replacing == null) {
                    Text(stringResource(R.string.pairing_link_text))
                } else {
                    Text(stringResource(R.string.pairing_replace_text, replacing))
                    Text(stringResource(R.string.pairing_replace_only_if, replacing))
                }
            }
        },
        confirmButton = {
            if (replacing == null) {
                Button(onClick = onPair, modifier = Modifier.testTag("btnPairFromLink")) {
                    Text(stringResource(R.string.pairing_pair))
                }
            } else {
                Button(onClick = onDismiss, modifier = Modifier.testTag("btnPairFromLinkCancel")) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            }
        },
        dismissButton = {
            if (replacing == null) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("btnPairFromLinkCancel")) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            } else {
                TextButton(onClick = onPair, modifier = Modifier.testTag("btnPairFromLink")) {
                    Text(stringResource(R.string.pairing_replace))
                }
            }
        },
    )
}

/** Something changed about a pairing: offers to pair again, or not now. */
@Composable
private fun PairingPromptDialog(
    title: String,
    text: String,
    pairStandsOut: Boolean,
    onDismiss: () -> Unit,
    @StringRes pairLabel: Int = R.string.pairing_pair_again,
    onPair: () -> Unit,
) {
    val pair = @Composable {
        val label = @Composable { Text(stringResource(pairLabel)) }
        if (pairStandsOut) {
            Button(onClick = onPair, modifier = Modifier.testTag("btnPairAgain"), content = { label() })
        } else {
            TextButton(onClick = onPair, modifier = Modifier.testTag("btnPairAgain"), content = { label() })
        }
    }
    val notNow = @Composable {
        val label = @Composable { Text(stringResource(R.string.pairing_not_now)) }
        if (pairStandsOut) {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("btnNotNow"), content = { label() })
        } else {
            Button(onClick = onDismiss, modifier = Modifier.testTag("btnNotNow"), content = { label() })
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState()).testTag("pairAgainText")) },
        // The button that stands out goes last, where Material puts the confirming one.
        confirmButton = if (pairStandsOut) pair else notNow,
        dismissButton = if (pairStandsOut) notNow else pair,
    )
}

/**
 * Pairing by hand: eight numbered boxes for the eight words Clementine shows, each ticked once it
 * holds one of them, with words to pick from for the box being typed in.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun PairByWordsSheet(
    dialog: ConnectDialog.PairByWords,
    words: List<String>,
    onDismiss: () -> Unit,
    onPair: (String) -> Unit,
    onScan: () -> Unit,
) {
    val wordSet = remember(words) { words.toHashSet() }
    var entry by remember { mutableStateOf(WordEntry.Empty) }
    val boxes = remember { List(entry.slots.size) { FocusRequester() } }
    LaunchedEffect(entry.focus) { boxes[entry.focus].requestFocus() }
    val code = entry.code(wordSet)
    val pair = { code?.let(onPair) ?: Unit }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { SheetDragHandle() },
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
        // The sheet is a window of its own: its test tags are resource IDs too, for UI Automator.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp).testTag("pairByWords"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(if (dialog.again) R.string.pairing_again_title else R.string.pairing_words_title, dialog.name),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(if (dialog.again) R.string.pairing_again_text else R.string.pairing_words_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pairing_code_label), style = MaterialTheme.typography.titleSmall)
                // Two to a row, numbered across, as Clementine lists them.
                entry.slots.indices.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { index ->
                            WordBox(
                                index = index,
                                word = entry.slots[index],
                                valid = entry.slots[index] in wordSet,
                                last = index == entry.slots.lastIndex,
                                focusRequester = boxes[index],
                                onValueChange = { entry = entry.typed(index, it) },
                                onFocused = { if (entry.focus != index) entry = entry.copy(focus = index) },
                                onDone = pair,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                val suggestions = WordEntry.suggestions(entry.slots[entry.focus], words)
                if (suggestions.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).testTag("pairingSuggestions"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestions.forEach { word ->
                            SuggestionChip(
                                onClick = { entry = entry.picked(entry.focus, word) },
                                label = { Text(word) },
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.pairing_words_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = pair, enabled = code != null, modifier = Modifier.fillMaxWidth().testTag("btnPairWords")) {
                    Text(stringResource(R.string.pairing_pair))
                }
                TextButton(onClick = onScan, modifier = Modifier.fillMaxWidth().testTag("btnScanInstead")) {
                    Text(stringResource(R.string.pairing_scan_instead))
                }
            }
        }
    }
}

/** One word of the pairing code, numbered; ticked once it's one of the words codes are made of. */
@Composable
private fun WordBox(
    index: Int,
    word: String,
    valid: Boolean,
    last: Boolean,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onFocused: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.pairing_word_box, index + 1)
    OutlinedTextField(
        word,
        onValueChange = onValueChange,
        singleLine = true,
        prefix = { Text("${index + 1}", color = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingIcon = if (valid) {
            { Icon(painterResource(R.drawable.ic_check_circle), contentDescription = null, tint = Color(0xFF2E7D32)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .semantics { contentDescription = description }
            .testTag("pairingWord$index"),
    )
}
