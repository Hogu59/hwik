package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.IncomingRequest
import io.github.hogu59.hwik.ReceivedMessage
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import io.github.hogu59.hwik.net.HttpError
import io.github.hogu59.hwik.net.HttpRequest
import io.github.hogu59.hwik.net.HttpResponse
import io.github.hogu59.hwik.net.forEachChunk
import io.github.hogu59.hwik.net.jsonResponse
import io.github.hogu59.hwik.net.toDevice
import io.github.hogu59.hwik.protocol.API_PATH
import io.github.hogu59.hwik.protocol.DeviceInfo
import io.github.hogu59.hwik.protocol.FileInfo
import io.github.hogu59.hwik.protocol.FileMetadata
import io.github.hogu59.hwik.protocol.PrepareUploadRequest
import io.github.hogu59.hwik.protocol.PrepareUploadResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

private const val MAX_INFO_BYTES = 64 * 1024
private const val MAX_OFFER_BYTES = 16 * 1024 * 1024
private const val MAX_ATTEMPTS = 3
private const val MAX_MESSAGE_BYTES = 100_000
private const val MAX_UNREAD_MESSAGES = 50
private val IDLE_CHECK_INTERVAL = 5.seconds
private val IDLE_LIMIT_NANOS = 60.seconds.inWholeNanoseconds

/**
 * 파일을 받는 쪽. LocalSend처럼 한 번에 한 상대하고만 전송한다.
 *
 * 상대가 요청하면 [Pending], 수락하면 [Session]이 [slot]을 차지하고, 비어 있지 않으면 다른 요청을 거절한다.
 */
internal class Receiver(
    private val scope: CoroutineScope,
    private val store: FileStore,
    private val state: MutableStateFlow<HwikState>,
    private val self: () -> DeviceInfo,
    private val isFavorite: (fingerprint: String) -> Boolean,
    private val onDevice: (Device) -> Unit,
    private val onCancelledByPeer: (host: String, sessionId: String) -> Unit,
    private val notifyCancel: suspend (sender: Device, sessionId: String) -> Unit,
) {
    private sealed interface Slot {
        val address: InetAddress
    }

    private class Pending(override val address: InetAddress) : Slot {
        val id = UUID.randomUUID().toString()
        val decision = CompletableDeferred<Boolean>()
    }

    private class Session(
        override val address: InetAddress,
        val sender: Device?,
        val entries: Map<String, Entry>,
        val tracker: TransferTracker,
    ) : Slot {
        val id = UUID.randomUUID().toString()

        @Volatile
        var isClosed = false

        @Volatile
        var lastActivity = System.nanoTime()

        @Synchronized
        fun begin(fileId: String?, token: String?): Entry? {
            val entry = entries[fileId] ?: return null
            if (entry.token != token || entry.status != EntryStatus.Ready) return null
            entry.status = EntryStatus.Receiving
            entry.attempts++
            return entry
        }

        /** [entry]의 결과를 적고, 모든 파일이 끝났으면 true를 돌려준다. */
        @Synchronized
        fun end(entry: Entry, status: EntryStatus): Boolean {
            entry.status = status
            return entries.values.all { it.status == EntryStatus.Done || it.status == EntryStatus.Failed }
        }
    }

    private class Entry(val info: FileInfo) {
        val token = UUID.randomUUID().toString()
        var status = EntryStatus.Ready
        var attempts = 0
    }

    private enum class EntryStatus { Ready, Receiving, Done, Failed }

    private class ChecksumMismatch : IOException("체크섬이 다름")

    private val slot = AtomicReference<Slot?>()

    suspend fun handle(request: HttpRequest): HttpResponse = when ("${request.method} ${request.path}") {
        "GET $API_PATH/info" -> jsonResponse(self())
        "POST $API_PATH/register" -> register(request)
        "POST $API_PATH/prepare-upload" -> prepareUpload(request)
        "POST $API_PATH/upload" -> upload(request)
        "POST $API_PATH/cancel" -> cancel(request)
        else -> HttpResponse(404)
    }

    /** 답을 기다리는 요청이 [requestId]일 때만 답한다. */
    fun answer(requestId: String, accept: Boolean) {
        (slot.get() as? Pending)?.takeIf { it.id == requestId }?.decision?.complete(accept)
    }

    /** 받는 중인 전송을 이쪽에서 취소한다. */
    fun cancel(transferId: String) {
        val session = slot.get() as? Session ?: return
        if (session.tracker.id != transferId) return
        session.tracker.update { it.copy(status = TransferStatus.Cancelled) }
        scope.launch {
            // 연결을 먼저 끊으면 상대에게는 취소가 아니라 오류로 보인다.
            if (session.sender != null) notifyCancel(session.sender, session.id)
            close(session, TransferStatus.Cancelled)
        }
    }

    private fun register(request: HttpRequest): HttpResponse {
        val info = request.json<DeviceInfo>(MAX_INFO_BYTES)
        // 인증서로 증명한 기기만 목록에 올린다.
        if (request.fingerprint != null && info.isProvenBy(request.fingerprint) && info.protocol == "https") {
            info.toDevice(request.fingerprint, request.remote.hostAddress.orEmpty())?.let(onDevice)
        }
        return jsonResponse(self())
    }

    private suspend fun prepareUpload(request: HttpRequest): HttpResponse {
        val offer = request.json<PrepareUploadRequest>(MAX_OFFER_BYTES)
        if (offer.files.isEmpty() || offer.files.values.any { it.size < 0 }) throw HttpError(400)
        // 다른 기기의 지문을 적어 보내 그 기기인 척하는 요청을 막는다.
        if (request.fingerprint != null && !offer.info.isProvenBy(request.fingerprint)) throw HttpError(403)

        offer.message()?.let { text ->
            val message = ReceivedMessage(UUID.randomUUID().toString(), offer.info.alias, text)
            state.update { it.copy(messages = (it.messages + message).takeLast(MAX_UNREAD_MESSAGES)) }
            return HttpResponse(204)
        }

        val pending = Pending(request.remote)
        if (!slot.compareAndSet(null, pending)) throw HttpError(409)
        try {
            val sender = request.fingerprint?.let { offer.info.toDevice(it, request.remote.hostAddress.orEmpty()) }
            val isTrusted = sender != null && state.value.autoAccept && isFavorite(sender.fingerprint)
            if (!isTrusted && !askUser(pending, offer, request)) throw HttpError(403)
            val session = Session(
                address = request.remote,
                sender = sender,
                entries = offer.files.mapValues { Entry(it.value) },
                tracker = TransferTracker(state, offer.toTransfer()),
            )
            slot.set(session)
            scope.launch { closeWhenIdle(session) }
            return jsonResponse(PrepareUploadResponse(session.id, session.entries.mapValues { it.value.token }))
        } finally {
            slot.compareAndSet(pending, null)
        }
    }

    private suspend fun askUser(pending: Pending, offer: PrepareUploadRequest, request: HttpRequest): Boolean = coroutineScope {
        val files = offer.files.values
        state.update {
            it.copy(
                incoming = IncomingRequest(
                    id = pending.id,
                    sender = offer.info.alias,
                    firstName = safePath(files.first().fileName).last(),
                    fileCount = files.size,
                    totalBytes = files.sumOf { file -> file.size },
                ),
            )
        }
        val watcher = launch {
            request.awaitDisconnect()
            pending.decision.complete(false)
        }
        try {
            pending.decision.await()
        } finally {
            watcher.cancel()
            state.update { it.copy(incoming = null) }
        }
    }

    private fun upload(request: HttpRequest): HttpResponse {
        val session = slot.get() as? Session ?: throw HttpError(403)
        if (session.id != request.query["sessionId"] || session.address != request.remote) throw HttpError(403)
        val entry = session.begin(request.query["fileId"], request.query["token"]) ?: throw HttpError(403)
        return try {
            val savedPath = save(session, entry.info, request.body)
            session.tracker.succeed(savedPath)
            end(session, entry, EntryStatus.Done)
            HttpResponse(200)
        } catch (e: ChecksumMismatch) {
            // 상대가 같은 토큰으로 다시 보낼 수 있게 몇 번은 열어 둔다.
            end(session, entry, if (entry.attempts < MAX_ATTEMPTS) EntryStatus.Ready else EntryStatus.Failed)
            HttpResponse(422)
        } catch (e: IOException) {
            end(session, entry, EntryStatus.Failed)
            HttpResponse(500)
        }
    }

    /** 크기와 체크섬이 모두 맞을 때만 파일을 완성한다. */
    private fun save(session: Session, info: FileInfo, body: InputStream): String? {
        val file = store.create(state.value.saveFolder, safePath(info.fileName), info.metadata?.modifiedAt())
        var received = 0L
        try {
            val digest = info.sha256?.let { MessageDigest.getInstance("SHA-256") }
            body.forEachChunk { buffer, count ->
                if (session.isClosed) throw IOException("전송이 취소됨")
                if (received + count > info.size) throw IOException("약속한 크기보다 큼")
                file.output.write(buffer, 0, count)
                digest?.update(buffer, 0, count)
                received += count
                session.lastActivity = System.nanoTime()
                session.tracker.advance(count.toLong())
            }
            if (received != info.size) throw IOException("약속한 크기보다 작음")
            if (digest != null && !digest.digest().toHexString().equals(info.sha256, ignoreCase = true)) throw ChecksumMismatch()
            return file.commit()
        } catch (e: IOException) {
            file.discard()
            session.tracker.advance(-received)
            throw e
        }
    }

    private fun end(session: Session, entry: Entry, status: EntryStatus) {
        val isComplete = session.end(entry, status)
        if (session.isClosed) return
        if (status == EntryStatus.Failed) session.tracker.fail(safePath(entry.info.fileName).last())
        if (isComplete && slot.compareAndSet(session, null)) session.tracker.finish()
    }

    private fun cancel(request: HttpRequest): HttpResponse {
        val sessionId = request.query["sessionId"]
        val current = slot.get()
        when {
            current is Pending && current.address == request.remote && sessionId == null -> current.decision.complete(false)
            current is Session && current.address == request.remote && current.id == sessionId ->
                close(current, TransferStatus.Cancelled)
            sessionId != null -> onCancelledByPeer(request.remote.hostAddress.orEmpty(), sessionId)
        }
        return HttpResponse(200)
    }

    private fun close(session: Session, status: TransferStatus): Boolean {
        if (!slot.compareAndSet(session, null)) return false
        session.isClosed = true
        session.tracker.update { it.copy(status = status) }
        return true
    }

    /** 상대가 말없이 사라져도 다음 전송을 받을 수 있게 한다. */
    private suspend fun closeWhenIdle(session: Session) {
        while (slot.get() === session) {
            if (System.nanoTime() - session.lastActivity > IDLE_LIMIT_NANOS) close(session, TransferStatus.Failed)
            delay(IDLE_CHECK_INTERVAL)
        }
    }

    private fun DeviceInfo.isProvenBy(certificateFingerprint: String) =
        fingerprint.equals(certificateFingerprint, ignoreCase = true)

    private fun PrepareUploadRequest.toTransfer() = Transfer(
        id = UUID.randomUUID().toString(),
        peer = info.alias,
        isIncoming = true,
        fileCount = files.size,
        totalBytes = files.values.sumOf { it.size },
        status = TransferStatus.Running,
    )

    /**
     * 텍스트 한 건을 보낸 요청이면 그 내용. 미리보기가 내용 전체일 때만 메시지로 본다.
     *
     * 메시지는 묻지 않고 받아서 메모리에 쌓아 두므로, 너무 길면 파일처럼 수락을 거치게 한다.
     */
    private fun PrepareUploadRequest.message(): String? {
        val file = files.values.singleOrNull()?.takeIf { it.fileType.startsWith("text/") && it.size <= MAX_MESSAGE_BYTES }
        return file?.preview?.takeIf { it.encodeToByteArray().size.toLong() == file.size }
    }

    private fun FileMetadata.modifiedAt(): Long? = try {
        modified?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (e: DateTimeParseException) {
        null
    }
}
