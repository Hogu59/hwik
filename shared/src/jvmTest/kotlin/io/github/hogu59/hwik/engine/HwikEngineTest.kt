package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.DeviceType
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import io.github.hogu59.hwik.net.Identity
import io.github.hogu59.hwik.net.Tls
import io.github.hogu59.hwik.protocol.DeviceInfo
import io.github.hogu59.hwik.protocol.FileInfo
import io.github.hogu59.hwik.protocol.PrepareUploadRequest
import io.github.hogu59.hwik.protocol.PrepareUploadResponse
import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** 실제 TLS 소켓으로 연결한 두 기기의 전송을 확인한다. */
class HwikEngineTest {
    private val root = Files.createTempDirectory("hwik-test").toFile()
    private val engines = mutableListOf<HwikEngine>()

    @AfterTest
    fun cleanUp() {
        engines.forEach { it.stop() }
        root.deleteRecursively()
    }

    @Test
    fun `이름과 폴더 구조, 내용, 수정 시각을 그대로 받는다`() = test {
        val (phone, mac) = connectedPair()
        val photo = Random(1).nextBytes(3_000_000)
        phone.select(
            listOf(
                source(Normalizer.normalize("한글 사진.jpg", Normalizer.Form.NFD), photo, modifiedAt = 1_700_000_000_000),
                source("문서/안쪽/메모.txt", "안녕".encodeToByteArray()),
                source("빈 파일.txt", ByteArray(0)),
            ),
        )
        phone.send(phone.peer())
        mac.accept()

        assertEquals(TransferStatus.Finished, phone.finishedTransfer().status)
        assertEquals(TransferStatus.Finished, mac.finishedTransfer().status)
        assertEquals(setOf("한글 사진.jpg", "문서/안쪽/메모.txt", "빈 파일.txt"), received("mac"))
        assertContentEquals(photo, file("mac", "한글 사진.jpg").readBytes())
        assertEquals("안녕", file("mac", "문서/안쪽/메모.txt").readText())
        assertEquals(0, file("mac", "빈 파일.txt").length())
        assertEquals(1_700_000_000_000, file("mac", "한글 사진.jpg").lastModified())
    }

    @Test
    fun `같은 이름의 파일은 덮어쓰지 않고 번호를 붙인다`() = test {
        val (phone, mac) = connectedPair()
        phone.select(listOf(source("a.txt", "1".encodeToByteArray()), source("a.txt", "2".encodeToByteArray())))
        phone.send(phone.peer())
        mac.accept()
        mac.finishedTransfer()

        assertEquals(setOf("a.txt", "a (1).txt"), received("mac"))
        assertEquals(setOf("1", "2"), received("mac").map { file("mac", it).readText() }.toSet())
    }

    @Test
    fun `거절하면 아무것도 저장하지 않는다`() = test {
        val (phone, mac) = connectedPair()
        phone.select(listOf(source("a.txt", ByteArray(10))))
        phone.send(phone.peer())
        mac.answer(accept = false)

        assertEquals(TransferStatus.Rejected, phone.finishedTransfer().status)
        assertEquals(emptySet(), received("mac"))
    }

    @Test
    fun `사라진 요청에 뒤늦게 답해도 다음 요청을 받아들이지 않는다`() = test {
        val (phone, mac) = connectedPair()
        phone.select(listOf(source("a.txt", ByteArray(10))))
        phone.send(phone.peer())
        val gone = mac.await { it.incoming != null }.incoming!!
        phone.cancel(phone.state.value.transfers.first())
        mac.await { it.incoming == null }

        phone.select(listOf(source("b.txt", ByteArray(10))))
        phone.send(phone.peer())
        mac.await { it.incoming != null }
        mac.answerIncoming(gone.id, accept = true)
        mac.answer(accept = false)

        assertEquals(TransferStatus.Rejected, phone.finishedTransfer().status)
        assertEquals(emptySet(), received("mac"))
    }

    @Test
    fun `즐겨찾기한 기기만 묻지 않고 받는다`() = test {
        val (phone, mac) = connectedPair()
        mac.setAutoAccept(true)
        phone.select(listOf(source("a.txt", ByteArray(10))))
        phone.send(phone.peer())
        assertEquals("phone", mac.await { it.incoming != null }.incoming?.sender)
        mac.answer(accept = false)
        phone.finishedTransfer()

        mac.toggleFavorite(mac.peer())
        phone.select(listOf(source("b.txt", ByteArray(10))))
        phone.send(phone.peer())
        mac.finishedTransfer()
        assertEquals(setOf("b.txt"), received("mac"))
    }

    @Test
    fun `텍스트는 파일이 아니라 메시지로 쌓인다`() = test {
        val (phone, mac) = connectedPair()
        for (text in listOf("https://example.com/한글", "두 번째")) {
            phone.selectText(text)
            phone.send(phone.peer())
            assertEquals(TransferStatus.Finished, phone.finishedTransfer().status)
        }

        val messages = mac.await { it.messages.size == 2 }.messages
        assertEquals(listOf("https://example.com/한글", "두 번째"), messages.map { it.text })
        assertEquals(emptySet(), received("mac"))
        mac.dismiss(messages.first())
        assertEquals(listOf("두 번째"), mac.state.value.messages.map { it.text })
    }

    @Test
    fun `메시지로 보기에 너무 긴 텍스트는 파일로 받는다`() = test {
        val (phone, mac) = connectedPair()
        val text = "가".repeat(100_000)
        phone.selectText(text)
        phone.send(phone.peer())
        mac.accept()

        assertEquals(TransferStatus.Finished, phone.finishedTransfer().status)
        mac.finishedTransfer()
        assertEquals(text, file("mac", received("mac").single()).readText())
    }

    @Test
    fun `읽지 못한 파일은 실패로 알리고 나머지는 보낸다`() = test {
        val (phone, mac) = connectedPair()
        val opened = AtomicInteger()
        phone.select(
            listOf(
                source("없어짐.txt") { throw IOException("권한이 사라짐") },
                // 체크섬을 구한 뒤 보내는 사이에 잘린 파일
                source("잘림.txt") { ByteArrayInputStream(ByteArray(if (opened.getAndIncrement() == 0) 100_000 else 10)) },
                source("정상.txt", "ok".encodeToByteArray()),
            ),
        )
        phone.send(phone.peer())
        mac.accept()

        val sent = phone.finishedTransfer()
        assertEquals(TransferStatus.Finished, sent.status)
        assertEquals(setOf("없어짐.txt", "잘림.txt"), sent.failedFiles.toSet())
        mac.finishedTransfer()
        assertEquals(setOf("정상.txt"), received("mac"))
    }

    @Test
    fun `보내는 쪽이 취소하면 양쪽 모두 취소로 끝난다`() = test {
        val (phone, mac) = connectedPair()
        val stuck = StuckSource()
        phone.select(listOf(stuck))
        phone.send(phone.peer())
        mac.accept()
        mac.await { state -> state.transfers.any { it.doneBytes > 0 } }
        phone.cancel(phone.state.value.transfers.first())

        assertEquals(TransferStatus.Cancelled, mac.finishedTransfer().status)
        assertEquals(TransferStatus.Cancelled, phone.finishedTransfer().status)
        stuck.release()
        mac.awaitNoFiles("mac")
    }

    @Test
    fun `받는 쪽이 취소하면 양쪽 모두 취소로 끝나고 다음 전송을 받는다`() = test {
        val (phone, mac) = connectedPair()
        val stuck = StuckSource()
        phone.select(listOf(stuck))
        phone.send(phone.peer())
        mac.accept()
        mac.await { state -> state.transfers.any { it.doneBytes > 0 } }
        mac.cancel(mac.state.value.transfers.first())

        assertEquals(TransferStatus.Cancelled, phone.finishedTransfer().status)
        assertEquals(TransferStatus.Cancelled, mac.finishedTransfer().status)
        stuck.release()
        mac.awaitNoFiles("mac")

        phone.select(listOf(source("다음.txt", ByteArray(10))))
        phone.send(phone.peer())
        mac.accept()
        assertEquals(TransferStatus.Finished, phone.finishedTransfer().status)
        assertEquals(setOf("다음.txt"), received("mac"))
    }

    @Test
    fun `수락을 기다리다 취소하면 상대 화면의 요청도 사라진다`() = test {
        val (phone, mac) = connectedPair()
        phone.select(listOf(source("a.txt", ByteArray(10))))
        phone.send(phone.peer())
        mac.await { it.incoming != null }
        phone.cancel(phone.state.value.transfers.first())

        mac.await { it.incoming == null }
        assertEquals(TransferStatus.Cancelled, phone.finishedTransfer().status)
    }

    @Test
    fun `인증서가 바뀐 기기에는 아무것도 보내지 않는다`() = test {
        val (phone, mac) = connectedPair()
        phone.select(listOf(source("a.txt", ByteArray(10))))
        phone.send(phone.peer().copy(fingerprint = "0".repeat(64)))

        assertEquals(TransferStatus.Failed, phone.finishedTransfer().status)
        assertNull(mac.state.value.incoming)
    }

    @Test
    fun `다시 켜도 기기 ID와 설정이 유지된다`() = test {
        val (phone, mac) = connectedPair()
        mac.toggleFavorite(mac.peer())
        mac.setAlias("새 이름")
        mac.setAlwaysReceive(true)
        mac.stop()

        val restarted = engine("mac")
        assertTrue(phone.connect("127.0.0.1:${restarted.awaitPort()}"))
        assertEquals("새 이름", phone.peer().alias)
        assertTrue(restarted.await { it.devices.isNotEmpty() }.devices.single().isFavorite)
        assertTrue(restarted.state.value.alwaysReceive)
    }

    @Test
    fun `다시 켠 뒤에도 전에 본 기기는 알림을 기다리지 않고 찾아간다`() = test {
        val (phone, mac) = connectedPair()
        mac.stop()

        val restarted = engine("mac")
        restarted.awaitPort()
        assertEquals(emptyList(), restarted.state.value.devices)
        restarted.refresh()
        val found = restarted.await { it.devices.isNotEmpty() }.devices.single()
        assertEquals(phone.state.value.alias, found.alias)
        assertEquals(phone.awaitPort(), found.port)
    }

    @Test
    fun `저장 폴더 밖을 가리키는 이름도 폴더 안에 저장한다`() = test {
        val mac = engine("mac")
        val peer = RawPeer(mac.awaitPort())
        val content = "x".encodeToByteArray()
        val session = peer.openSession(mac, "../../../탈출.txt" to content)

        assertEquals(200, peer.upload(session, content))
        assertEquals(setOf("탈출.txt"), received("mac"))
    }

    @Test
    fun `도중에 끊긴 파일은 남기지 않고 다음 요청을 받는다`() = test {
        val mac = engine("mac")
        val peer = RawPeer(mac.awaitPort())
        val session = peer.openSession(mac, "a.bin" to ByteArray(1000))
        peer.uploadAndDisconnect(session, declared = 1000, actual = 10)

        assertEquals(TransferStatus.Failed, mac.finishedTransfer().status)
        assertEquals(emptySet(), received("mac"))
        peer.openSession(mac, "b.bin" to ByteArray(10))
    }

    @Test
    fun `체크섬이 다르면 저장하지 않고 다시 보낼 기회를 준다`() = test {
        val mac = engine("mac")
        val peer = RawPeer(mac.awaitPort())
        val content = "올바른 내용".encodeToByteArray()
        val damaged = content.copyOf().also { it[0] = 0 }
        val session = peer.openSession(mac, "a.txt" to content)

        assertEquals(422, peer.upload(session, damaged))
        assertEquals(emptySet(), received("mac"))
        assertEquals(200, peer.upload(session, content))
        assertContentEquals(content, file("mac", "a.txt").readBytes())
    }

    @Test
    fun `토큰이 틀린 업로드는 거절한다`() = test {
        val mac = engine("mac")
        val peer = RawPeer(mac.awaitPort())
        val session = peer.openSession(mac, "a.txt" to ByteArray(1))
        val forged = session.copy(files = session.files.mapValues { "forged" })

        assertEquals(403, peer.upload(forged, ByteArray(1)))
        assertEquals(emptySet(), received("mac"))
    }

    @Test
    fun `한 요청에 답하기 전에는 다른 요청을 받지 않는다`() = test {
        val mac = engine("mac")
        val first = RawPeer(mac.awaitPort()).prepare("a.txt" to ByteArray(1))
        val waiting = async(Dispatchers.IO) { runCatching { first.execute().close() } }
        mac.await { it.incoming != null }

        val second = RawPeer(mac.awaitPort()).prepare("b.txt" to ByteArray(1))
        assertEquals(409, second.execute().use { it.code })

        // 기다리던 쪽이 말없이 연결을 끊으면 요청이 사라지고 다음 요청을 받을 수 있다.
        first.cancel()
        waiting.await()
        mac.await { it.incoming == null }
        RawPeer(mac.awaitPort()).openSession(mac, "c.txt" to ByteArray(1))
    }

    @Test
    fun `다른 기기의 지문을 적어 보낸 요청은 거절한다`() = test {
        val (phone, mac) = connectedPair()
        mac.setAutoAccept(true)
        mac.toggleFavorite(mac.peer())
        val trusted = mac.peer().fingerprint

        val impostor = RawPeer(mac.awaitPort()).prepare("a.txt" to ByteArray(1), claimed = trusted)
        assertEquals(403, impostor.execute().use { it.code })
        assertNull(mac.state.value.incoming)
        assertEquals(phone.state.value.alias, mac.peer().alias)
    }

    @Test
    fun `잘못된 요청을 받아도 서버는 계속 동작한다`() = test {
        val mac = engine("mac")
        val peer = RawPeer(mac.awaitPort())
        assertEquals(400, peer.post("register", "{깨진 JSON").execute().use { it.code })
        assertEquals(400, peer.post("prepare-upload", "{}").execute().use { it.code })
        assertEquals(404, peer.post("없는-경로", "").execute().use { it.code })
        assertTrue("400" in peer.sendRaw("쓰레기\r\n\r\n"))
        peer.openSession(mac, "a.txt" to ByteArray(1))
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(30.seconds, block) }

    private fun engine(name: String) = HwikEngine(
        dataDir = File(root, "$name-data"),
        store = FolderStore(File(root, name).path),
        deviceName = name,
        deviceModel = "test",
        deviceType = DeviceType.Desktop,
        preferredPort = 0,
        lanDiscovery = false,
    ).also {
        engines += it
        it.start()
    }

    private suspend fun connectedPair(): Pair<HwikEngine, HwikEngine> {
        val phone = engine("phone")
        val mac = engine("mac")
        phone.awaitPort()
        assertTrue(phone.connect("127.0.0.1:${mac.awaitPort()}"))
        mac.await { it.devices.isNotEmpty() }
        return phone to mac
    }

    private fun HwikEngine.peer(): Device = state.value.devices.single()

    private suspend fun HwikEngine.await(condition: (HwikState) -> Boolean): HwikState = state.first(condition)

    private suspend fun HwikEngine.accept() = answer(accept = true)

    private suspend fun HwikEngine.answer(accept: Boolean) =
        answerIncoming(await { it.incoming != null }.incoming!!.id, accept)

    private suspend fun HwikEngine.finishedTransfer(): Transfer =
        await { state -> state.transfers.isNotEmpty() && !state.hasActiveTransfer }.transfers.first()

    /** 취소한 뒤 쓰던 임시 파일까지 지워지기를 기다린다. */
    private suspend fun HwikEngine.awaitNoFiles(name: String) {
        while (received(name).isNotEmpty()) delay(10)
        await { !it.hasActiveTransfer }
    }

    private fun file(engine: String, path: String) = File(File(root, engine), path)

    private fun received(engine: String): Set<String> {
        val folder = File(root, engine)
        return folder.walkTopDown().filter { it.isFile }.map { it.toRelativeString(folder) }.toSet()
    }

    private fun source(name: String, content: ByteArray, modifiedAt: Long? = null) =
        source(name, modifiedAt) { ByteArrayInputStream(content) }

    private fun source(name: String, modifiedAt: Long? = null, open: () -> InputStream) = object : FileSource {
        override val name = name
        override val size = 0L
        override val mimeType = "application/octet-stream"
        override val modifiedAt = modifiedAt
        override fun open() = open()
    }

    /** 체크섬을 구할 때는 끝까지 읽히지만, 보낼 때는 [release]할 때까지 중간에서 멈춘다. */
    private class StuckSource : FileSource {
        private val opened = AtomicInteger()
        private val latch = CountDownLatch(1)
        override val name = "큰 파일.bin"
        override val size = 2_000_000L
        override val mimeType = "application/octet-stream"
        override val modifiedAt: Long? = null

        fun release() = latch.countDown()

        override fun open(): InputStream {
            val content = ByteArrayInputStream(ByteArray(size.toInt()))
            if (opened.getAndIncrement() == 0) return content
            return object : InputStream() {
                private var sent = 0
                override fun read() = throw UnsupportedOperationException()
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (sent >= size / 2) latch.await()
                    return content.read(buffer, offset, length).also { sent += it }
                }
            }
        }
    }

    /** 규칙을 어길 수도 있는 상대 기기. */
    private inner class RawPeer(private val port: Int) {
        private val identity = Identity.loadOrCreate(Files.createTempDirectory(root.toPath(), "peer").resolve("id.pem").toFile())
        private val http = Tls(identity).client(OkHttpClient(), expected = null)

        fun post(path: String, body: String): Call = http.newCall(request(path, body.encodeToByteArray()))

        fun prepare(file: Pair<String, ByteArray>, claimed: String = identity.fingerprint): Call {
            val (name, content) = file
            val sha256 = MessageDigest.getInstance("SHA-256").digest(content).toHexString()
            val info = FileInfo("id", name, content.size.toLong(), "application/octet-stream", sha256)
            val offer = PrepareUploadRequest(DeviceInfo("raw", fingerprint = claimed), mapOf("id" to info))
            return post("prepare-upload", ProtocolJson.encodeToString(offer))
        }

        suspend fun openSession(receiver: HwikEngine, file: Pair<String, ByteArray>): PrepareUploadResponse {
            val answer = CoroutineScope(Dispatchers.IO).async { prepare(file).execute().use { it.body.string() } }
            receiver.accept()
            return ProtocolJson.decodeFromString(answer.await())
        }

        fun upload(session: PrepareUploadResponse, content: ByteArray): Int =
            http.newCall(request(uploadPath(session), content)).execute().use { it.code }

        fun uploadAndDisconnect(session: PrepareUploadResponse, declared: Int, actual: Int) = connect { output, _ ->
            output.write("POST /api/localsend/v2/${uploadPath(session)} HTTP/1.1\r\nContent-Length: $declared\r\n\r\n".encodeToByteArray())
            output.write(ByteArray(actual))
            output.flush()
        }

        fun sendRaw(text: String): String = connect { output, input ->
            output.write(text.encodeToByteArray())
            output.flush()
            input.bufferedReader().readLine()
        }

        private fun <T> connect(block: (OutputStream, InputStream) -> T): T =
            http.sslSocketFactory.createSocket("127.0.0.1", port).use { block(it.getOutputStream(), it.getInputStream()) }

        private fun uploadPath(session: PrepareUploadResponse): String =
            "upload?sessionId=${session.sessionId}&fileId=id&token=${session.files["id"]}"

        private fun request(path: String, body: ByteArray) =
            Request.Builder().url("https://127.0.0.1:$port/api/localsend/v2/$path").post(body.toRequestBody()).build()
    }
}
