package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.DeviceType
import io.github.hogu59.hwik.HwikActions
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.ReceivedMessage
import io.github.hogu59.hwik.Selection
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import io.github.hogu59.hwik.net.HttpServer
import io.github.hogu59.hwik.net.Identity
import io.github.hogu59.hwik.net.Multicast
import io.github.hogu59.hwik.net.PeerClient
import io.github.hogu59.hwik.net.Tls
import io.github.hogu59.hwik.protocol.DEFAULT_PORT
import io.github.hogu59.hwik.protocol.DeviceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.net.BindException
import java.util.UUID

/**
 * 앱의 본체. 화면은 [state]를 그리고 [HwikActions]로 동작을 요청한다.
 *
 * @param dataDir 기기 인증서의 개인 키를 저장하므로 백업되지 않는 비공개 폴더여야 한다.
 */
class HwikEngine(
    private val dataDir: File,
    private val store: FileStore,
    deviceName: String,
    private val deviceModel: String,
    private val deviceType: DeviceType,
    private val preferredPort: Int = DEFAULT_PORT,
    private val lanDiscovery: Boolean = true,
) : HwikActions {
    private class Online(
        val scope: CoroutineScope,
        val server: HttpServer,
        val multicast: Multicast?,
        val discovery: Discovery,
    )

    private val settings = SettingsFile(
        file = File(dataDir, "settings.json"),
        defaults = Settings(alias = deviceName, saveFolder = store.defaultFolder),
    )
    private val _state = settings.current.let {
        MutableStateFlow(HwikState(it.alias, it.autoAccept, it.alwaysReceive, it.saveFolder))
    }
    val state: StateFlow<HwikState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // start와 stop이 부른 순서대로 하나씩 실행되게 한다.
    private val lifecycle = Dispatchers.IO.limitedParallelism(1)

    private val online = MutableStateFlow<Online?>(null)

    private val identity by lazy { Identity.loadOrCreate(File(dataDir, "identity.pem")) }
    private val client by lazy { PeerClient(identity, ::self) }
    private val sender = Sender(scope, connect = { client.connect(it) }, self = ::self)
    private val receiver = Receiver(
        scope = scope,
        store = store,
        state = _state,
        self = ::self,
        isFavorite = ::isFavorite,
        onDevice = { online.value?.discovery?.found(it) },
        onCancelledByPeer = sender::cancelByPeer,
        notifyCancel = { device, sessionId -> client.connect(device).cancel(sessionId) },
    )

    @Volatile
    private var selected: List<FileSource> = emptyList()

    @Volatile
    private var isVisible = false

    /** 다른 기기에 보이기 시작한다. */
    fun start() {
        scope.launch(lifecycle) {
            if (online.value != null) return@launch
            val current = goOnline()
            online.value = current // 여기서부터 self()가 실제 포트를 담는다.
            current.scope.launch { current.server.serve() }
            if (lanDiscovery) current.discovery.start()
        }
    }

    /** 다른 기기에 보이지 않게 한다. 보내던 전송은 계속된다. */
    fun stop() {
        scope.launch(lifecycle) {
            val current = online.value ?: return@launch
            online.value = null
            current.server.close()
            current.multicast?.close()
            current.scope.cancel()
            _state.update { it.copy(searching = false, devices = emptyList()) }
        }
    }

    /** 화면이 보이는지 알린다. 보이기 시작하면 기기를 다시 찾는다. */
    fun setVisible(visible: Boolean) {
        isVisible = visible
        if (visible) refresh()
    }

    fun select(sources: List<FileSource>) {
        selected = sources
        val selection = sources.firstOrNull()?.let { first ->
            Selection.Files(first.name.substringAfterLast('/'), sources.size, sources.sumOf { it.size })
        }
        _state.update { it.copy(selection = selection) }
    }

    fun selectText(text: String) {
        selected = listOf(TextSource(text))
        _state.update { it.copy(selection = Selection.Text(text)) }
    }

    fun setSaveFolder(folder: String) {
        settings.update { it.copy(saveFolder = folder) }
        _state.update { it.copy(saveFolder = folder) }
    }

    fun setAlwaysReceive(enabled: Boolean) {
        settings.update { it.copy(alwaysReceive = enabled) }
        _state.update { it.copy(alwaysReceive = enabled) }
    }

    override fun refresh() {
        online.value?.discovery?.refresh()
    }

    override suspend fun connect(address: String): Boolean {
        val url = "https://${address.trim()}".toHttpUrlOrNull() ?: return false
        val port = if (url.port == HTTPS_PORT) DEFAULT_PORT else url.port
        return online.value?.discovery?.probe(url.host, port) != null
    }

    override fun send(device: Device) {
        val sources = selected.ifEmpty { return }
        clearSelection()
        val transfer = Transfer(
            id = UUID.randomUUID().toString(),
            peer = device.alias,
            isIncoming = false,
            fileCount = sources.size,
            totalBytes = sources.sumOf { it.size },
            status = TransferStatus.Preparing,
        )
        sender.start(device, sources, TransferTracker(_state, transfer))
    }

    override fun clearSelection() = select(emptyList())

    override fun answerIncoming(requestId: String, accept: Boolean) = receiver.answer(requestId, accept)

    override fun dismiss(message: ReceivedMessage) = _state.update { it.copy(messages = it.messages - message) }

    override fun cancel(transfer: Transfer) =
        if (transfer.isIncoming) receiver.cancel(transfer.id) else sender.cancel(transfer.id)

    override fun dismiss(transfer: Transfer) =
        _state.update { now -> now.copy(transfers = now.transfers.filter { it.id != transfer.id }) }

    override fun toggleFavorite(device: Device) {
        settings.update {
            val isFavorite = device.fingerprint in it.favorites
            it.copy(favorites = if (isFavorite) it.favorites - device.fingerprint else it.favorites + device.fingerprint)
        }
        _state.update { now ->
            now.copy(devices = now.devices.map { it.copy(isFavorite = isFavorite(it.fingerprint)) }.sortedWith(deviceOrder))
        }
    }

    override fun setAlias(alias: String) {
        settings.update { it.copy(alias = alias) }
        _state.update { it.copy(alias = alias) }
        refresh()
    }

    override fun setAutoAccept(enabled: Boolean) {
        settings.update { it.copy(autoAccept = enabled) }
        _state.update { it.copy(autoAccept = enabled) }
    }

    /** 서버가 열린 포트. */
    internal suspend fun awaitPort(): Int = online.filterNotNull().first().server.port

    private fun goOnline(): Online {
        val tls = Tls(identity)
        // 같은 기기에서 공식 LocalSend가 기본 포트를 쓰고 있으면 빈 포트를 쓴다. 실제 포트는 알림에 담긴다.
        val server = try {
            HttpServer(preferredPort, tls, receiver::handle)
        } catch (e: BindException) {
            HttpServer(0, tls, receiver::handle)
        }
        val multicast = if (lanDiscovery) openMulticast() else null
        val onlineScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        val discovery = Discovery(onlineScope, client, multicast, ::self, _state, settings, mayScan = { isVisible })
        return Online(onlineScope, server, multicast, discovery)
    }

    /** 다른 앱이 포트를 독점하고 있으면 null. 이때는 주소를 하나씩 확인해서 기기를 찾는다. */
    private fun openMulticast(): Multicast? = try {
        Multicast()
    } catch (e: IOException) {
        null
    }

    private fun isFavorite(fingerprint: String) = fingerprint in settings.current.favorites

    private fun self() = DeviceInfo(
        alias = settings.current.alias,
        deviceModel = deviceModel,
        deviceType = if (deviceType == DeviceType.Mobile) "mobile" else "desktop",
        fingerprint = identity.fingerprint,
        port = online.value?.server?.port ?: 0,
    )

    private companion object {
        const val HTTPS_PORT = 443
    }
}
