package io.github.hogu59.hwik.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.DeviceType
import io.github.hogu59.hwik.HwikActions
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.NetworkStatus
import io.github.hogu59.hwik.Selection
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import io.github.hogu59.hwik.resources.Res
import io.github.hogu59.hwik.resources.add_favorite
import io.github.hogu59.hwik.resources.app_name
import io.github.hogu59.hwik.resources.cancel
import io.github.hogu59.hwik.resources.clear_selection
import io.github.hogu59.hwik.resources.close
import io.github.hogu59.hwik.resources.connect_by_address
import io.github.hogu59.hwik.resources.device_name_is
import io.github.hogu59.hwik.resources.ic_close
import io.github.hogu59.hwik.resources.ic_laptop
import io.github.hogu59.hwik.resources.ic_phone
import io.github.hogu59.hwik.resources.ic_refresh
import io.github.hogu59.hwik.resources.ic_settings
import io.github.hogu59.hwik.resources.ic_star
import io.github.hogu59.hwik.resources.ic_star_outline
import io.github.hogu59.hwik.resources.many_files
import io.github.hogu59.hwik.resources.nearby_devices
import io.github.hogu59.hwik.resources.network_blocked
import io.github.hogu59.hwik.resources.network_offline
import io.github.hogu59.hwik.resources.no_devices
import io.github.hogu59.hwik.resources.pick_again
import io.github.hogu59.hwik.resources.pick_files
import io.github.hogu59.hwik.resources.pick_or_drop_prompt
import io.github.hogu59.hwik.resources.pick_prompt
import io.github.hogu59.hwik.resources.receiving_files
import io.github.hogu59.hwik.resources.refresh
import io.github.hogu59.hwik.resources.remove_favorite
import io.github.hogu59.hwik.resources.searching
import io.github.hogu59.hwik.resources.sending_files
import io.github.hogu59.hwik.resources.settings
import io.github.hogu59.hwik.resources.show_received
import io.github.hogu59.hwik.resources.status_busy
import io.github.hogu59.hwik.resources.status_cancelled
import io.github.hogu59.hwik.resources.status_failed
import io.github.hogu59.hwik.resources.status_partial
import io.github.hogu59.hwik.resources.status_pin_required
import io.github.hogu59.hwik.resources.status_preparing
import io.github.hogu59.hwik.resources.status_received
import io.github.hogu59.hwik.resources.status_rejected
import io.github.hogu59.hwik.resources.status_running
import io.github.hogu59.hwik.resources.status_sent
import io.github.hogu59.hwik.resources.status_waiting
import io.github.hogu59.hwik.resources.tap_device_to_send
import io.github.hogu59.hwik.resources.transfers
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** 플랫폼마다 구현이 다른 화면 동작. */
class PlatformUi(
    /** 파일을 고르게 한다. 기기를 넘기면 고른 즉시 그 기기로 보낸다. */
    val pickFiles: (Device?) -> Unit,
    val copyText: (String) -> Unit,
    val showReceived: (Transfer) -> Unit,
    /** 저장 폴더를 고를 수 없는 플랫폼은 null. */
    val pickSaveFolder: (() -> Unit)? = null,
    /** 앱을 닫아도 늘 받는 플랫폼은 null. */
    val setAlwaysReceive: ((Boolean) -> Unit)? = null,
    val acceptsDrop: Boolean = false,
)

@Composable
fun App(state: HwikState, actions: HwikActions, platform: PlatformUi, modifier: Modifier = Modifier) {
    var isSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var isConnectOpen by rememberSaveable { mutableStateOf(false) }

    HwikTheme {
        Surface(modifier.fillMaxSize()) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxSize(),
                    contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item { Header(state.alias, onOpenSettings = { isSettingsOpen = true }) }
                    if (state.network != NetworkStatus.Ready) item { NetworkNotice(state.network) }
                    item {
                        SelectionCard(
                            selection = state.selection,
                            acceptsDrop = platform.acceptsDrop,
                            onPick = { platform.pickFiles(null) },
                            onClear = actions::clearSelection,
                        )
                    }
                    item { DevicesHeader(state.searching, onRefresh = actions::refresh) }
                    if (state.devices.isEmpty()) {
                        item { Hint(stringResource(if (state.searching) Res.string.searching else Res.string.no_devices)) }
                    }
                    items(state.devices, key = { it.fingerprint }) { device ->
                        DeviceRow(
                            device = device,
                            onClick = { if (state.selection == null) platform.pickFiles(device) else actions.send(device) },
                            onToggleFavorite = { actions.toggleFavorite(device) },
                        )
                    }
                    item {
                        TextButton(onClick = { isConnectOpen = true }) { Text(stringResource(Res.string.connect_by_address)) }
                    }
                    if (state.transfers.isNotEmpty()) item { SectionTitle(stringResource(Res.string.transfers)) }
                    items(state.transfers, key = { it.id }) { transfer ->
                        TransferRow(
                            transfer = transfer,
                            onShow = { platform.showReceived(transfer) },
                            onClose = { if (transfer.isActive) actions.cancel(transfer) else actions.dismiss(transfer) },
                        )
                    }
                }
            }
        }

        if (isSettingsOpen) SettingsDialog(state, actions, platform, onClose = { isSettingsOpen = false })
        if (isConnectOpen) ConnectDialog(actions::connect, onClose = { isConnectOpen = false })
        state.messages.firstOrNull()?.let { MessageDialog(it, platform.copyText, onClose = { actions.dismiss(it) }) }
        state.incoming?.let { request -> IncomingDialog(request, onAnswer = { actions.answerIncoming(request.id, it) }) }
    }
}

@Composable
private fun Header(alias: String, onOpenSettings: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(Res.string.device_name_is, alias),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onOpenSettings) {
            Icon(painterResource(Res.drawable.ic_settings), contentDescription = stringResource(Res.string.settings))
        }
    }
}

@Composable
private fun NetworkNotice(status: NetworkStatus) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        val text = if (status == NetworkStatus.Offline) Res.string.network_offline else Res.string.network_blocked
        Text(stringResource(text), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SelectionCard(selection: Selection?, acceptsDrop: Boolean, onPick: () -> Unit, onClear: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selection == null) {
                Text(
                    text = stringResource(if (acceptsDrop) Res.string.pick_or_drop_prompt else Res.string.pick_prompt),
                    style = MaterialTheme.typography.titleMedium,
                )
                Button(onClick = onPick) { Text(stringResource(Res.string.pick_files)) }
            } else {
                SelectionSummary(selection)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onPick) { Text(stringResource(Res.string.pick_again)) }
                    TextButton(onClick = onClear) { Text(stringResource(Res.string.clear_selection)) }
                }
            }
        }
    }
}

@Composable
private fun SelectionSummary(selection: Selection) {
    val title: String
    val bytes: Long
    when (selection) {
        is Selection.Files -> {
            title = filesTitle(selection.firstName, selection.count)
            bytes = selection.totalBytes
        }

        is Selection.Text -> {
            title = selection.text
            bytes = selection.text.encodeToByteArray().size.toLong()
        }
    }
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(Res.string.tap_device_to_send, formatBytes(bytes)), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun filesTitle(firstName: String, count: Int): String =
    if (count == 1) firstName else stringResource(Res.string.many_files, firstName, count - 1)

@Composable
private fun DevicesHeader(isSearching: Boolean, onRefresh: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(stringResource(Res.string.nearby_devices), Modifier.weight(1f))
        if (isSearching) {
            CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
        } else {
            IconButton(onClick = onRefresh) {
                Icon(painterResource(Res.drawable.ic_refresh), contentDescription = stringResource(Res.string.refresh))
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DeviceRow(device: Device, onClick: () -> Unit, onToggleFavorite: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(if (device.type == DeviceType.Mobile) Res.drawable.ic_phone else Res.drawable.ic_laptop),
                contentDescription = null,
            )
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(device.alias, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = listOfNotNull(device.model, device.host).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    painter = painterResource(if (device.isFavorite) Res.drawable.ic_star else Res.drawable.ic_star_outline),
                    contentDescription = stringResource(if (device.isFavorite) Res.string.remove_favorite else Res.string.add_favorite),
                    tint = if (device.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun TransferRow(transfer: Transfer, onShow: () -> Unit, onClose: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(transfer.peer, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = stringResource(
                            if (transfer.isIncoming) Res.string.receiving_files else Res.string.sending_files,
                            transfer.fileCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (transfer.isIncoming && transfer.status == TransferStatus.Finished) {
                    TextButton(onClick = onShow) { Text(stringResource(Res.string.show_received)) }
                }
                IconButton(onClick = onClose) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_close),
                        contentDescription = stringResource(if (transfer.isActive) Res.string.cancel else Res.string.close),
                    )
                }
            }
            Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (transfer.status == TransferStatus.Running) {
                    LinearProgressIndicator(progress = { transfer.progress }, modifier = Modifier.fillMaxWidth())
                } else if (transfer.isActive) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Text(statusText(transfer), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private val Transfer.progress: Float
    get() = if (totalBytes == 0L) 1f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)

@Composable
private fun statusText(transfer: Transfer): String = when (transfer.status) {
    TransferStatus.Preparing -> stringResource(Res.string.status_preparing)
    TransferStatus.Waiting -> stringResource(Res.string.status_waiting)
    TransferStatus.Running ->
        stringResource(Res.string.status_running, formatBytes(transfer.doneBytes), formatBytes(transfer.totalBytes))

    TransferStatus.Finished -> when {
        transfer.failedFiles.isNotEmpty() -> stringResource(
            Res.string.status_partial,
            transfer.doneFiles,
            transfer.failedFiles.size,
            transfer.failedFiles.joinToString(),
        )

        transfer.isIncoming -> stringResource(Res.string.status_received)
        else -> stringResource(Res.string.status_sent)
    }

    TransferStatus.Rejected -> stringResource(Res.string.status_rejected)
    TransferStatus.Busy -> stringResource(Res.string.status_busy)
    TransferStatus.PinRequired -> stringResource(Res.string.status_pin_required)
    TransferStatus.Cancelled -> stringResource(Res.string.status_cancelled)
    TransferStatus.Failed -> stringResource(Res.string.status_failed)
}
