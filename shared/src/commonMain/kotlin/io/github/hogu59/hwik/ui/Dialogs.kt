package io.github.hogu59.hwik.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.hogu59.hwik.HwikActions
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.IncomingRequest
import io.github.hogu59.hwik.ReceivedMessage
import io.github.hogu59.hwik.resources.Res
import io.github.hogu59.hwik.resources.accept
import io.github.hogu59.hwik.resources.address_example
import io.github.hogu59.hwik.resources.cancel
import io.github.hogu59.hwik.resources.change
import io.github.hogu59.hwik.resources.close
import io.github.hogu59.hwik.resources.connect
import io.github.hogu59.hwik.resources.connect_by_address
import io.github.hogu59.hwik.resources.connect_failed
import io.github.hogu59.hwik.resources.copy
import io.github.hogu59.hwik.resources.decline
import io.github.hogu59.hwik.resources.incoming_detail
import io.github.hogu59.hwik.resources.incoming_title
import io.github.hogu59.hwik.resources.message_title
import io.github.hogu59.hwik.resources.open
import io.github.hogu59.hwik.resources.save
import io.github.hogu59.hwik.resources.setting_always_receive
import io.github.hogu59.hwik.resources.setting_always_receive_detail
import io.github.hogu59.hwik.resources.setting_auto_accept
import io.github.hogu59.hwik.resources.setting_folder
import io.github.hogu59.hwik.resources.setting_name
import io.github.hogu59.hwik.resources.settings
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun IncomingDialog(request: IncomingRequest, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = {}, // 바깥을 잘못 눌러 거절되지 않게 한다.
        title = { Text(stringResource(Res.string.incoming_title, request.sender)) },
        text = {
            val files = filesTitle(request.firstName, request.fileCount)
            Text(stringResource(Res.string.incoming_detail, files, formatBytes(request.totalBytes)))
        },
        confirmButton = { Button(onClick = { onAnswer(true) }) { Text(stringResource(Res.string.accept)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(Res.string.decline)) } },
    )
}

@Composable
internal fun MessageDialog(message: ReceivedMessage, copyText: (String) -> Unit, onClose: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val link = message.text.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }

    fun finish(action: () -> Unit) {
        action()
        onClose()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.message_title, message.sender)) },
        text = {
            SelectionContainer(Modifier.verticalScroll(rememberScrollState())) { Text(message.text) }
        },
        confirmButton = {
            Row {
                if (link != null) {
                    TextButton(onClick = { finish { uriHandler.openUri(link) } }) { Text(stringResource(Res.string.open)) }
                }
                TextButton(onClick = { finish { copyText(message.text) } }) { Text(stringResource(Res.string.copy)) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(Res.string.close)) } },
    )
}

@Composable
internal fun ConnectDialog(connect: suspend (String) -> Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var isConnecting by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.connect_by_address)) },
        text = {
            OutlinedTextField(
                value = address,
                onValueChange = {
                    address = it
                    hasFailed = false
                },
                singleLine = true,
                isError = hasFailed,
                supportingText = {
                    Text(stringResource(if (hasFailed) Res.string.connect_failed else Res.string.address_example))
                },
            )
        },
        confirmButton = {
            Button(
                enabled = address.isNotBlank() && !isConnecting,
                onClick = {
                    scope.launch {
                        isConnecting = true
                        if (connect(address)) onClose() else hasFailed = true
                        isConnecting = false
                    }
                },
            ) { Text(stringResource(Res.string.connect)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(Res.string.cancel)) } },
    )
}

@Composable
internal fun SettingsDialog(state: HwikState, actions: HwikActions, platform: PlatformUi, onClose: () -> Unit) {
    var alias by remember { mutableStateOf(state.alias) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.settings)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(Res.string.setting_name)) },
                )
                if (platform.setAlwaysReceive != null) {
                    SwitchRow(
                        text = stringResource(Res.string.setting_always_receive),
                        checked = state.alwaysReceive,
                        onChange = platform.setAlwaysReceive,
                        detail = stringResource(Res.string.setting_always_receive_detail),
                    )
                }
                SwitchRow(stringResource(Res.string.setting_auto_accept), state.autoAccept, actions::setAutoAccept)
                if (platform.pickSaveFolder != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(Res.string.setting_folder))
                            Text(state.saveFolder.orEmpty(), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = platform.pickSaveFolder) { Text(stringResource(Res.string.change)) }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = alias.isNotBlank(),
                onClick = {
                    if (alias.trim() != state.alias) actions.setAlias(alias.trim())
                    onClose()
                },
            ) { Text(stringResource(Res.string.save)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(Res.string.close)) } },
    )
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) {
    Row(
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(text)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
