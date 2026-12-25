package io.github.hogu59.hwik

/** 화면이 그리는 앱 전체 상태. */
data class HwikState(
    val alias: String,
    val autoAccept: Boolean,
    /** 앱을 닫아도 계속 받을지. */
    val alwaysReceive: Boolean,
    /** 받은 파일을 저장할 폴더. 폴더를 고를 수 없는 플랫폼에서는 null. */
    val saveFolder: String?,
    val network: NetworkStatus = NetworkStatus.Ready,
    val searching: Boolean = false,
    val devices: List<Device> = emptyList(),
    val selection: Selection? = null,
    val incoming: IncomingRequest? = null,
    /** 아직 확인하지 않은 메시지. 먼저 온 것이 앞에 있다. */
    val messages: List<ReceivedMessage> = emptyList(),
    val transfers: List<Transfer> = emptyList(),
) {
    val hasActiveTransfer: Boolean get() = transfers.any { it.isActive }
}

enum class NetworkStatus {
    Ready,

    /** 연결된 로컬 네트워크가 없다. */
    Offline,

    /** 네트워크는 있지만 운영체제가 로컬 네트워크 접근을 막고 있다. */
    Blocked,
}

enum class DeviceType { Mobile, Desktop }

data class Device(
    /** 기기 인증서의 지문. 이름이나 주소가 바뀌어도 같은 기기인지 구별한다. */
    val fingerprint: String,
    val alias: String,
    val model: String?,
    val type: DeviceType,
    val host: String,
    val port: Int,
    val isFavorite: Boolean = false,
)

sealed interface Selection {
    data class Files(val firstName: String, val count: Int, val totalBytes: Long) : Selection
    data class Text(val text: String) : Selection
}

data class IncomingRequest(
    val id: String,
    val sender: String,
    val firstName: String,
    val fileCount: Int,
    val totalBytes: Long,
)

data class ReceivedMessage(val id: String, val sender: String, val text: String)

data class Transfer(
    val id: String,
    val peer: String,
    val isIncoming: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val status: TransferStatus,
    val doneBytes: Long = 0,
    val doneFiles: Int = 0,
    val failedFiles: List<String> = emptyList(),
    val savedPath: String? = null,
) {
    val isActive: Boolean
        get() = status == TransferStatus.Preparing || status == TransferStatus.Waiting || status == TransferStatus.Running
}

enum class TransferStatus {
    Preparing,
    Waiting,
    Running,
    Finished,
    Rejected,
    Busy,
    PinRequired,
    Cancelled,
    Failed,
}

/** 화면에서 할 수 있는 동작. */
interface HwikActions {
    fun refresh()

    /** `주소` 또는 `주소:포트`의 기기를 찾는다. 응답이 없으면 false. */
    suspend fun connect(address: String): Boolean

    /** 고른 항목을 [device]로 보낸다. */
    fun send(device: Device)
    fun clearSelection()

    /** [requestId]의 요청에 답한다. 이미 사라진 요청이면 아무 일도 하지 않는다. */
    fun answerIncoming(requestId: String, accept: Boolean)
    fun dismiss(message: ReceivedMessage)
    fun cancel(transfer: Transfer)
    fun dismiss(transfer: Transfer)
    fun toggleFavorite(device: Device)
    fun setAlias(alias: String)
    fun setAutoAccept(enabled: Boolean)
}
