package io.github.hogu59.hwik

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import io.github.hogu59.hwik.engine.HwikEngine
import io.github.hogu59.hwik.engine.FolderStore
import io.github.hogu59.hwik.engine.sourcesIn
import io.github.hogu59.hwik.resources.Res
import io.github.hogu59.hwik.resources.app_name
import io.github.hogu59.hwik.resources.ic_logo
import io.github.hogu59.hwik.resources.open
import io.github.hogu59.hwik.resources.quit
import io.github.hogu59.hwik.resources.received_files
import io.github.hogu59.hwik.ui.App
import io.github.hogu59.hwik.ui.PlatformUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.desktop.AppReopenedListener
import java.io.File
import java.net.InetAddress

fun main() {
    // 메뉴 막대 아이콘과 창 제목 막대가 시스템의 밝은 모드와 어두운 모드를 따르게 한다.
    System.setProperty("apple.awt.enableTemplateImages", "true")
    System.setProperty("apple.awt.application.appearance", "system")
    val engine = createEngine()
    engine.start()

    application {
        val state by engine.state.collectAsState()
        var isOpen by remember { mutableStateOf(true) }
        val tray = rememberTrayState()

        DisposableEffect(Unit) {
            val onReopened = AppReopenedListener { isOpen = true }
            Desktop.getDesktop().addAppEventListener(onReopened)
            onDispose { Desktop.getDesktop().removeAppEventListener(onReopened) }
        }

        LaunchedEffect(isOpen) { engine.setVisible(isOpen) }

        // 창이 닫혀 있을 때 자동으로 받은 파일을 알린다.
        LaunchedEffect(Unit) {
            val announced = HashSet<String>()
            engine.state.collect { current ->
                for (transfer in current.transfers) {
                    if (!transfer.isIncoming || transfer.status != TransferStatus.Finished) continue
                    if (!announced.add(transfer.id) || isOpen) continue
                    tray.sendNotification(Notification(transfer.peer, getString(Res.string.received_files, transfer.doneFiles)))
                }
            }
        }

        Tray(
            icon = painterResource(Res.drawable.ic_logo),
            state = tray,
            tooltip = stringResource(Res.string.app_name),
            onAction = { isOpen = true },
        ) {
            Item(stringResource(Res.string.open), onClick = { isOpen = true })
            Item(stringResource(Res.string.quit), onClick = ::exitApplication)
        }

        // 창을 닫아도 메뉴 막대에 남아 계속 파일을 받는다.
        Window(
            onCloseRequest = { isOpen = false },
            visible = isOpen,
            title = stringResource(Res.string.app_name),
            state = rememberWindowState(width = 440.dp, height = 680.dp),
        ) {
            val scope = rememberCoroutineScope()

            fun select(files: List<File>, device: Device? = null) {
                if (files.isEmpty()) return
                scope.launch(Dispatchers.IO) {
                    engine.select(sourcesIn(files))
                    if (device != null) engine.send(device)
                }
            }

            LaunchedEffect(state.incoming, state.messages.lastOrNull()) {
                if (state.incoming == null && state.messages.isEmpty()) return@LaunchedEffect
                isOpen = true
                window.toFront()
                Desktop.getDesktop().requestForeground(true)
            }

            App(
                state = state,
                actions = engine,
                platform = PlatformUi(
                    pickFiles = { device -> select(window.pickFiles(), device) },
                    copyText = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) },
                    showReceived = { transfer -> transfer.savedPath?.let { Desktop.getDesktop().browseFileDirectory(File(it)) } },
                    pickSaveFolder = { window.pickFolder()?.let { engine.setSaveFolder(it.path) } },
                    acceptsDrop = true,
                ),
                modifier = Modifier.dragAndDropTarget(
                    shouldStartDragAndDrop = { true },
                    target = remember { FileDropTarget(onDrop = { select(it) }) },
                ),
            )
        }
    }
}

private fun createEngine(): HwikEngine {
    val home = File(System.getProperty("user.home"))
    return HwikEngine(
        dataDir = File(home, "Library/Application Support/Hwik"),
        store = FolderStore(File(home, "Downloads").path),
        deviceName = computerName(),
        deviceModel = "Mac",
        deviceType = DeviceType.Desktop,
    )
}

/** 시스템 설정의 컴퓨터 이름. AirDrop에 보이는 이름과 같다. */
private fun computerName(): String =
    ProcessBuilder("scutil", "--get", "ComputerName").start().inputStream.bufferedReader().readText().trim()
        .ifEmpty { InetAddress.getLocalHost().hostName }

private fun Frame.pickFiles(): List<File> =
    FileDialog(this, "", FileDialog.LOAD).apply {
        isMultipleMode = true
        isVisible = true
    }.files.toList()

private fun Frame.pickFolder(): File? {
    System.setProperty(FOLDER_DIALOG_PROPERTY, "true")
    try {
        return FileDialog(this, "", FileDialog.LOAD).apply { isVisible = true }.files.firstOrNull()
    } finally {
        System.clearProperty(FOLDER_DIALOG_PROPERTY)
    }
}

private const val FOLDER_DIALOG_PROPERTY = "apple.awt.fileDialogForDirectories"

@OptIn(ExperimentalComposeUiApi::class)
private class FileDropTarget(private val onDrop: (List<File>) -> Unit) : DragAndDropTarget {
    override fun onDrop(event: DragAndDropEvent): Boolean {
        val dropped = event.awtTransferable
        if (!dropped.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
        onDrop((dropped.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>())
        return true
    }
}
