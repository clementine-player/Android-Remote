package de.qspool.clementineremote.ui.connect

import android.Manifest
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.pairing.PairingLink

/** A dialog over the connect screen. */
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

    /**
     * Pair with the Clementine at [host] and [port] by typing the words it shows; [name] is what to
     * call it. [again] when this device was paired with it before.
     */
    data class PairByWords(val host: String, val port: Int, val name: String, val again: Boolean = false) : ConnectDialog

    /**
     * What answered at [host] and [port] as the paired Clementine [name] couldn't prove it's that
     * Clementine, as after reinstalling it, or if it's something else pretending.
     */
    data class IdentityChanged(val host: String, val port: Int, val name: String) : ConnectDialog

    /** The Clementine [name] at [host] and [port] says this device was removed from its paired devices. */
    data class Removed(val host: String, val port: Int, val name: String) : ConnectDialog

    /** The Clementine [name] at [host] and [port] only allows paired devices, and this one isn't. */
    data class PairingNeeded(val host: String, val port: Int, val name: String) : ConnectDialog

    /**
     * A pairing code was scanned: pair with the Clementine it's from? With [replacing], the name
     * of that Clementine, this device is paired with it already, and pairing again replaces that.
     */
    data class PairFromLink(val link: PairingLink, val replacing: String? = null) : ConnectDialog

    /** The camera, scanning for Clementine's pairing code. */
    data object ScanCode : ConnectDialog
}

/** Shows [dialog]; [onDismiss] closes it. */
@Composable
internal fun ConnectDialogs(
    dialog: ConnectDialog?,
    actions: ConnectActions,
    /** The words pairing codes are made of, in order, to suggest as they're typed. */
    pairingWords: List<String> = emptyList(),
    onDismiss: () -> Unit,
) {
    when (dialog) {
        null -> {}
        is ConnectDialog.Message -> MessageDialog(dialog, onDismiss) {
            onDismiss()
            actions.onPlayOnPhone()
        }
        ConnectDialog.ScanCode -> ScanCodeScreen(
            onScanned = actions::onCodeScanned,
            onOpenAppSettings = actions::onOpenAppSettings,
            onDismiss = onDismiss,
        )
        ConnectDialog.AuthCode -> AuthCodeDialog(onDismiss) {
            onDismiss()
            actions.onAuthCode(it)
        }
        is ConnectDialog.PairByWords -> PairByWordsSheet(
            dialog,
            pairingWords,
            onDismiss,
            onPair = {
                onDismiss()
                actions.onPairWithWords(dialog, it)
            },
            onScan = {
                onDismiss()
                actions.onScanCode()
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
        is ConnectDialog.PairingNeeded -> PairingPromptDialog(
            title = stringResource(R.string.pairing_needed_title, dialog.name),
            text = stringResource(R.string.pairing_needed_text, dialog.name),
            pairLabel = R.string.pairing_pair,
            pairStandsOut = true,
            onDismiss = onDismiss,
        ) {
            onDismiss()
            actions.onPair(dialog.host, dialog.port, dialog.name)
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

/** Something changed about a pairing, or Clementine needs one: offers to pair, or not now. */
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
@OptIn(ExperimentalMaterial3Api::class)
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

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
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
