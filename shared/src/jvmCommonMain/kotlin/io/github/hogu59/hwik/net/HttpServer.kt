package io.github.hogu59.hwik.net

import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket

private const val MAX_CONNECTIONS = 64
private const val MAX_CONNECTIONS_PER_PEER = 8
private const val MAX_LINE_BYTES = 8 * 1024
private const val MAX_HEADERS = 64
private const val READ_TIMEOUT_MS = 30_000
private const val CLOSE_POLL_MS = 250
private const val ACCEPT_RETRY_MS = 200L
private const val DRAIN_READS = 4

/** 요청을 [status]로 거절한다. */
internal class HttpError(val status: Int) : Exception("HTTP $status")

internal class HttpResponse(val status: Int, val json: String? = null)

internal inline fun <reified T> jsonResponse(value: T) = HttpResponse(200, ProtocolJson.encodeToString(value))

internal class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val body: InputStream,
    val remote: InetAddress,
    /** TLS 핸드셰이크로 확인한 상대 인증서의 지문. 인증서를 내지 않았으면 null. */
    val fingerprint: String?,
    private val awaitClose: suspend () -> Unit,
) {
    inline fun <reified T> json(limit: Int): T {
        val text = readText(limit)
        return try {
            ProtocolJson.decodeFromString<T>(text)
        } catch (e: IllegalArgumentException) {
            throw HttpError(400)
        }
    }

    fun readText(limit: Int): String {
        val bytes = ByteArrayOutputStream()
        body.forEachChunk { buffer, count ->
            if (bytes.size() + count > limit) throw HttpError(413)
            bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray().decodeToString()
    }

    /** 응답을 기다리던 상대가 연결을 끊으면 반환한다. 본문을 모두 읽은 뒤에만 부를 수 있다. */
    suspend fun awaitDisconnect() = awaitClose()
}

/**
 * LocalSend 요청만 처리하는 작은 HTTPS 서버.
 *
 * Android와 데스크톱에서 함께 쓰면서 상대의 자체 서명 인증서를 직접 확인해야 해서 JSSE 소켓 위에 만들었다.
 */
internal class HttpServer(
    port: Int,
    tls: Tls,
    private val handler: suspend (HttpRequest) -> HttpResponse,
) : Closeable {
    private val server = tls.listen(port)
    private val connections: MutableSet<SSLSocket> = ConcurrentHashMap.newKeySet()

    val port: Int get() = server.localPort

    /** [close]될 때까지 연결을 받는다. */
    suspend fun serve() = supervisorScope {
        val dispatcher = Dispatchers.IO.limitedParallelism(MAX_CONNECTIONS)
        while (true) {
            val socket = try {
                server.accept() as SSLSocket
            } catch (e: IOException) {
                if (server.isClosed) break
                delay(ACCEPT_RETRY_MS)
                continue
            }
            if (!hasRoomFor(socket.inetAddress)) {
                socket.close()
                continue
            }
            connections += socket
            launch(dispatcher) {
                try {
                    socket.use { serve(it) }
                } catch (e: IOException) {
                    // 상대가 연결을 끊었거나 TLS 협상에 실패했다. 이 연결만 끝내면 된다.
                } finally {
                    connections -= socket
                }
            }
        }
    }

    override fun close() {
        server.close()
        for (connection in connections) {
            try {
                connection.close()
            } catch (e: IOException) {
                // 이미 끊긴 연결이다.
            }
        }
    }

    private fun hasRoomFor(address: InetAddress): Boolean =
        connections.size < MAX_CONNECTIONS && connections.count { it.inetAddress == address } < MAX_CONNECTIONS_PER_PEER

    private suspend fun serve(socket: SSLSocket) {
        socket.soTimeout = READ_TIMEOUT_MS
        socket.startHandshake()
        val fingerprint = socket.session.peerFingerprint()
        val input = BufferedInputStream(socket.inputStream, BUFFER_SIZE)
        val output = socket.outputStream
        while (true) {
            val head: Head
            val request: HttpRequest
            try {
                head = input.readHead() ?: return
                request = HttpRequest(
                    method = head.method,
                    path = head.path,
                    query = head.query,
                    body = head.openBody(input),
                    remote = socket.inetAddress,
                    fingerprint = fingerprint,
                    awaitClose = { socket.awaitClose(input) },
                )
            } catch (e: HttpError) {
                output.send(HttpResponse(e.status), keepAlive = false)
                return
            }
            if (head.expectsContinue) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".encodeToByteArray())
                output.flush()
            }
            val response = respond(request)
            val keepAlive = head.keepAlive && request.body.drain()
            output.send(response, keepAlive)
            if (!keepAlive) return
        }
    }

    private suspend fun respond(request: HttpRequest): HttpResponse = try {
        handler(request)
    } catch (e: HttpError) {
        HttpResponse(e.status)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        // 원격에서 온 요청 하나 때문에 앱이 종료되면 안 되므로 이 요청만 실패시킨다.
        e.printStackTrace()
        HttpResponse(500)
    }
}

private class Head(val method: String, target: String, private val headers: Map<String, String>) {
    val path: String = target.substringBefore('?')
    val query: Map<String, String> = parseQuery(target.substringAfter('?', ""))
    val keepAlive: Boolean = !headers["connection"].equals("close", ignoreCase = true)
    val expectsContinue: Boolean = headers["expect"].equals("100-continue", ignoreCase = true)

    fun openBody(input: InputStream): InputStream {
        if (headers["transfer-encoding"].equals("chunked", ignoreCase = true)) return ChunkedInputStream(input)
        val length = headers["content-length"] ?: return FixedLengthInputStream(input, 0)
        return FixedLengthInputStream(input, length.toLongOrNull()?.takeIf { it >= 0 } ?: throw HttpError(400))
    }
}

private fun parseQuery(query: String): Map<String, String> = try {
    query.split('&').filter { it.isNotEmpty() }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
    }
} catch (e: IllegalArgumentException) {
    throw HttpError(400)
}

/** 요청 줄과 헤더를 읽는다. 다음 요청 없이 연결이 끝나면 null. */
private fun InputStream.readHead(): Head? {
    val requestLine = readHttpLine() ?: return null
    val parts = requestLine.split(' ')
    if (parts.size != 3) throw HttpError(400)
    val headers = HashMap<String, String>()
    while (true) {
        val line = readHttpLine() ?: throw EOFException()
        if (line.isEmpty()) return Head(parts[0], parts[1], headers)
        if (headers.size == MAX_HEADERS || ':' !in line) throw HttpError(400)
        headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
    }
}

/** CRLF로 끝나는 한 줄을 읽는다. 한 글자도 읽기 전에 연결이 끝나면 null. */
private fun InputStream.readHttpLine(): String? {
    val line = ByteArrayOutputStream(64)
    while (true) {
        val byte = read()
        if (byte == -1) return if (line.size() == 0) null else throw EOFException()
        if (byte == '\n'.code) return String(line.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r")
        if (line.size() == MAX_LINE_BYTES) throw HttpError(400)
        line.write(byte)
    }
}

/** 약속한 길이보다 먼저 연결이 끝나면 [EOFException]을 던져, 잘린 본문을 끝까지 온 것으로 보지 않는다. */
private abstract class BodyInputStream(private val source: InputStream) : InputStream() {
    protected var remaining = 0L

    /** 더 읽을 내용이 있으면 [remaining]을 채우고 true를 돌려준다. */
    protected abstract fun advance(): Boolean

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L && !advance()) return -1
        val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count == -1) throw EOFException()
        remaining -= count
        return count
    }
}

private class FixedLengthInputStream(source: InputStream, length: Long) : BodyInputStream(source) {
    init {
        remaining = length
    }

    override fun advance() = false
}

private class ChunkedInputStream(private val source: InputStream) : BodyInputStream(source) {
    private var started = false
    private var finished = false

    override fun advance(): Boolean {
        if (finished) return false
        if (started) line() // 앞 조각 끝의 CRLF
        started = true
        remaining = line().substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 }
            ?: throw IOException("잘못된 chunk 크기")
        if (remaining > 0) return true
        do {
            val trailer = line()
        } while (trailer.isNotEmpty())
        finished = true
        return false
    }

    private fun line(): String = source.readHttpLine() ?: throw EOFException()
}

/** 남은 본문을 버린다. 많이 남아서 연결을 끊는 편이 나으면 false. */
private fun InputStream.drain(): Boolean {
    val buffer = ByteArray(BUFFER_SIZE)
    repeat(DRAIN_READS) {
        if (read(buffer) == -1) return true
    }
    return false
}

private fun OutputStream.send(response: HttpResponse, keepAlive: Boolean) {
    val body = response.json?.encodeToByteArray() ?: ByteArray(0)
    val head = buildString {
        append("HTTP/1.1 ${response.status} \r\n")
        if (response.status != 204) append("Content-Length: ${body.size}\r\n")
        if (body.isNotEmpty()) append("Content-Type: application/json\r\n")
        append("Connection: ${if (keepAlive) "keep-alive" else "close"}\r\n\r\n")
    }
    write(head.encodeToByteArray() + body)
    flush()
}

private suspend fun SSLSocket.awaitClose(input: BufferedInputStream) {
    soTimeout = CLOSE_POLL_MS
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            input.mark(1)
            try {
                if (input.read() == -1) return
                input.reset()
                awaitCancellation() // 다음 요청이 벌써 와 있다. 연결은 살아 있다.
            } catch (e: SocketTimeoutException) {
                // 아직 연결되어 있다.
            }
        }
    } catch (e: IOException) {
        return
    } finally {
        soTimeout = READ_TIMEOUT_MS
    }
}
