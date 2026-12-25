package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import io.github.hogu59.hwik.net.Peer
import io.github.hogu59.hwik.net.SourceUnreadable
import io.github.hogu59.hwik.net.forEachChunk
import io.github.hogu59.hwik.protocol.DeviceInfo
import io.github.hogu59.hwik.protocol.FileInfo
import io.github.hogu59.hwik.protocol.FileMetadata
import io.github.hogu59.hwik.protocol.PrepareUploadRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val PARALLEL_UPLOADS = 3
private const val MAX_ATTEMPTS = 3
private const val MAX_CONNECTION_FAILURES = 3

/** 파일을 보내는 쪽. */
internal class Sender(
    private val scope: CoroutineScope,
    private val connect: (Device) -> Peer,
    private val self: () -> DeviceInfo,
) {
    private class Outgoing(val host: String, val tracker: TransferTracker, connect: () -> Peer) {
        lateinit var job: Job
        val peer by lazy(connect)

        /** 상대에게 전송을 제안했는지. 제안하기 전에는 취소를 알릴 필요가 없다. */
        @Volatile
        var isOffered = false

        @Volatile
        var sessionId: String? = null

        @Volatile
        var isCancelled = false
            private set

        fun markCancelled() {
            isCancelled = true
            tracker.update { it.copy(status = TransferStatus.Cancelled) }
        }
    }

    private class Offer(val source: FileSource, val info: FileInfo)

    private val outgoing = ConcurrentHashMap<String, Outgoing>()

    fun start(device: Device, sources: List<FileSource>, tracker: TransferTracker) {
        val current = Outgoing(device.host, tracker) { connect(device) }
        current.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                send(sources, current)
            } finally {
                outgoing -= tracker.id
            }
        }
        outgoing[tracker.id] = current
        current.job.start()
    }

    fun cancel(transferId: String) {
        val current = outgoing[transferId] ?: return
        current.markCancelled()
        scope.launch {
            // 연결을 먼저 끊으면 상대에게는 취소가 아니라 오류로 보인다.
            if (current.isOffered) current.peer.cancel(current.sessionId)
            current.job.cancel()
        }
    }

    fun cancelByPeer(host: String, sessionId: String) {
        val current = outgoing.values.find { it.host == host && it.sessionId == sessionId } ?: return
        current.markCancelled()
        current.job.cancel()
    }

    private suspend fun send(sources: List<FileSource>, current: Outgoing) {
        val peer = current.peer
        val tracker = current.tracker
        try {
            val offers = sources.mapNotNull { source ->
                try {
                    inspect(source)
                } catch (e: IOException) {
                    tracker.fail(source.name)
                    null
                }
            }
            if (offers.isEmpty()) return tracker.finish()

            tracker.update { it.copy(status = TransferStatus.Waiting, totalBytes = offers.sumOf { offer -> offer.info.size }) }
            current.isOffered = true
            val answer = peer.prepareUpload(PrepareUploadRequest(self(), offers.associate { it.info.id to it.info }))
            if (current.isCancelled) return
            val session = answer.session ?: return tracker.update { it.endedWith(answer.status) }

            current.sessionId = session.sessionId
            tracker.update { it.copy(status = TransferStatus.Running) }
            val gate = Semaphore(PARALLEL_UPLOADS)
            val connectionFailures = AtomicInteger()
            coroutineScope {
                for (offer in offers) {
                    val token = session.files[offer.info.id] ?: continue // 상대가 받지 않기로 한 파일
                    launch {
                        gate.withPermit { upload(peer, session.sessionId, token, offer, tracker, connectionFailures) }
                    }
                }
            }
            if (!current.isCancelled) tracker.finish()
        } catch (e: IOException) {
            if (current.isCancelled) return
            tracker.update { it.copy(status = TransferStatus.Failed) }
            // 남은 파일은 오지 않는다고 알려 상대가 계속 기다리지 않게 한다.
            if (current.isOffered) peer.cancel(current.sessionId)
        }
    }

    /** 내용을 한 번 읽어 실제 크기와 체크섬을 구한다. 파일 제공자가 알려 주는 크기는 틀릴 수 있다. */
    private suspend fun inspect(source: FileSource): Offer {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        source.open().use { input ->
            input.forEachChunk { buffer, count ->
                currentCoroutineContext().ensureActive()
                digest.update(buffer, 0, count)
                size += count
            }
        }
        val info = FileInfo(
            id = UUID.randomUUID().toString(),
            fileName = Normalizer.normalize(source.name, Normalizer.Form.NFC),
            size = size,
            fileType = source.mimeType,
            sha256 = digest.digest().toHexString(),
            preview = (source as? TextSource)?.text,
            metadata = source.modifiedAt?.let { FileMetadata(Instant.ofEpochMilli(it).toString()) },
        )
        return Offer(source, info)
    }

    private suspend fun upload(
        peer: Peer,
        sessionId: String,
        token: String,
        offer: Offer,
        tracker: TransferTracker,
        connectionFailures: AtomicInteger,
    ) {
        repeat(MAX_ATTEMPTS) {
            val status = try {
                peer.upload(sessionId, token, offer.info, offer.source, tracker::advance)
            } catch (e: SourceUnreadable) {
                return tracker.fail(offer.info.fileName)
            } catch (e: IOException) {
                // 이 파일만의 문제일 수 있으니 계속하되, 연달아 실패하면 연결이 끊긴 것으로 본다.
                if (connectionFailures.incrementAndGet() >= MAX_CONNECTION_FAILURES) throw e
                return tracker.fail(offer.info.fileName)
            }
            connectionFailures.set(0)
            when (status) {
                200 -> return tracker.succeed()
                422 -> Unit // 전송 중에 내용이 손상됐다. 다시 보낸다.
                else -> return tracker.fail(offer.info.fileName)
            }
        }
        tracker.fail(offer.info.fileName)
    }

    private fun Transfer.endedWith(status: Int) = when (status) {
        204 -> copy(status = TransferStatus.Finished, doneFiles = fileCount)
        401 -> copy(status = TransferStatus.PinRequired)
        403 -> copy(status = TransferStatus.Rejected)
        409 -> copy(status = TransferStatus.Busy)
        else -> copy(status = TransferStatus.Failed)
    }
}
