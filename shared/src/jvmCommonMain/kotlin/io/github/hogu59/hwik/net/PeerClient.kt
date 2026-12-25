package io.github.hogu59.hwik.net

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.DeviceType
import io.github.hogu59.hwik.engine.FileSource
import io.github.hogu59.hwik.protocol.API_PATH
import io.github.hogu59.hwik.protocol.DeviceInfo
import io.github.hogu59.hwik.protocol.FileInfo
import io.github.hogu59.hwik.protocol.PrepareUploadRequest
import io.github.hogu59.hwik.protocol.PrepareUploadResponse
import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.coroutines.executeAsync
import okio.BufferedSink
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

private val JSON = "application/json".toMediaType()
private val BINARY = "application/octet-stream".toMediaType()
private const val MAX_INFO_BYTES = 64L * 1024
private const val MAX_ANSWER_BYTES = 16L * 1024 * 1024

/** 보낼 파일을 읽지 못했다. 연결 문제와 달리 이 파일만 실패한다. */
internal class SourceUnreadable(cause: IOException?) : IOException(cause)

internal fun DeviceInfo.toDevice(fingerprint: String, host: String, port: Int = this.port): Device? {
    if (port !in 1..65535) return null
    val type = if (deviceType == "mobile") DeviceType.Mobile else DeviceType.Desktop
    return Device(fingerprint, alias, deviceModel, type, host, port)
}

/** 요청이 실제로 닿은 상대의 인증서 지문. */
private class Answerer {
    @Volatile
    var fingerprint: String? = null
}

internal class PeerClient(identity: Identity, private val self: () -> DeviceInfo) {
    private val tls = Tls(identity)

    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // 잠든 폰은 깨어나서 답하기까지 1초 넘게 걸리기도 한다.
    private val prober = tls.client(http, expected = null).newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            // Handshake.peerCertificates는 인증 기관으로 이어지지 않는 인증서를 빼 버리므로 소켓에서 읽는다.
            val session = (chain.connection()!!.socket() as SSLSocket).session
            chain.request().tag(Answerer::class.java)!!.fingerprint = session.peerFingerprint()
            chain.proceed(chain.request())
        }
        .build()

    /** 대부분 비어 있는 주소를 훑을 때 쓴다. */
    private val scanner = prober.newBuilder()
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    /** 상대와 서로 정보를 교환한다. LocalSend 기기가 없으면 null. */
    suspend fun register(host: String, port: Int, isScan: Boolean): Device? = withContext(Dispatchers.IO) {
        val answerer = Answerer()
        val request = Request.Builder()
            .url(endpoint(host, port, "register").build())
            .post(ProtocolJson.encodeToString(self()).toRequestBody(JSON))
            .tag(Answerer::class.java, answerer)
            .build()
        try {
            (if (isScan) scanner else prober).newCall(request).executeAsync().use { response ->
                // 상대가 적어 보낸 지문은 믿지 않고 실제 인증서의 지문을 쓴다.
                val fingerprint = answerer.fingerprint
                if (!response.isSuccessful || fingerprint == null) return@use null
                val info = ProtocolJson.decodeFromString<DeviceInfo>(response.peekBody(MAX_INFO_BYTES).string())
                info.toDevice(fingerprint, host, port)
            }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun connect(device: Device): Peer = Peer(tls.client(http, expected = device.fingerprint), device)
}

/** 지문을 확인한 상대 기기 하나와의 통신. */
internal class Peer(private val http: OkHttpClient, private val device: Device) {
    class Answer(val status: Int, val session: PrepareUploadResponse?)

    // 사람이 수락 버튼을 누를 때까지 응답이 오지 않는다.
    private val patient = http.newBuilder().readTimeout(5, TimeUnit.MINUTES).build()

    suspend fun prepareUpload(offer: PrepareUploadRequest): Answer = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(endpoint(device.host, device.port, "prepare-upload").build())
            .post(ProtocolJson.encodeToString(offer).toRequestBody(JSON))
            .build()
        patient.newCall(request).executeAsync().use { response ->
            if (response.code != 200) return@use Answer(response.code, null)
            try {
                Answer(200, ProtocolJson.decodeFromString(response.peekBody(MAX_ANSWER_BYTES).string()))
            } catch (e: IllegalArgumentException) {
                throw IOException("상대의 응답을 해석할 수 없음", e)
            }
        }
    }

    /**
     * 파일 하나를 보내고 HTTP 상태 코드를 돌려준다.
     *
     * [onProgress]에는 늘어난 만큼의 바이트 수를 알리고, 실패하면 이 파일로 늘렸던 만큼 되돌린다.
     */
    suspend fun upload(sessionId: String, token: String, file: FileInfo, source: FileSource, onProgress: (Long) -> Unit): Int {
        val body = SourceBody(source, file.size, onProgress)
        val url = endpoint(device.host, device.port, "upload")
            .addQueryParameter("sessionId", sessionId)
            .addQueryParameter("fileId", file.id)
            .addQueryParameter("token", token)
            .build()
        val status = try {
            http.newCall(Request.Builder().url(url).post(body).build()).executeAsync().use { it.code }
        } catch (e: IOException) {
            body.rewind()
            throw if (body.isUnreadable) SourceUnreadable(e) else e
        }
        if (status != 200) body.rewind()
        return status
    }

    /** 전송을 취소했다고 알린다. 아직 수락 전이면 [sessionId]가 없다. */
    suspend fun cancel(sessionId: String?) {
        val url = endpoint(device.host, device.port, "cancel")
            .apply { if (sessionId != null) addQueryParameter("sessionId", sessionId) }
            .build()
        val quick = http.newBuilder().callTimeout(2, TimeUnit.SECONDS).build()
        try {
            quick.newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()).executeAsync().close()
        } catch (e: IOException) {
            // 상대에게 닿지 않으면 상대도 이미 연결이 끊긴 것을 안다.
        }
    }
}

private class SourceBody(
    private val source: FileSource,
    private val size: Long,
    private val onProgress: (Long) -> Unit,
) : RequestBody() {
    @Volatile
    var isUnreadable = false
        private set

    @Volatile
    private var sent = 0L

    fun rewind() {
        onProgress(-sent)
        sent = 0
    }

    override fun contentType() = BINARY
    override fun contentLength() = size

    override fun writeTo(sink: BufferedSink) {
        rewind()
        // 헤더를 먼저 내보내야, 파일을 읽지 못해 끊더라도 상대가 이 파일의 실패를 알고 기다리지 않는다.
        sink.flush()
        reading { source.open() }.use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = reading { input.read(buffer) }
                if (count == -1) break
                if (sent + count > size) reading { throw IOException("보내는 동안 파일이 커짐") }
                sink.write(buffer, 0, count)
                sent += count
                onProgress(count.toLong())
            }
        }
        // 크기를 확인하지 않으면 잘린 파일이 정상으로 전송된 것처럼 보인다.
        if (sent != size) reading { throw IOException("보내는 동안 파일이 작아짐") }
    }

    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        isUnreadable = true
        throw e
    }
}

private fun endpoint(host: String, port: Int, name: String): HttpUrl.Builder =
    HttpUrl.Builder().scheme("https").host(host).port(port).encodedPath("$API_PATH/$name")
