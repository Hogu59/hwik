package io.github.hogu59.hwik.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * LocalSend 프로토콜 v2.2의 메시지.
 * 명세: https://github.com/localsend/protocol
 */

const val PROTOCOL_VERSION = "2.2"
const val DEFAULT_PORT = 53317
const val MULTICAST_GROUP = "224.0.0.167"
const val API_PATH = "/api/localsend/v2"

val ProtocolJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class DeviceInfo(
    val alias: String,
    val version: String = PROTOCOL_VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = null,
    val fingerprint: String = "",
    val port: Int = DEFAULT_PORT,
    val protocol: String = "https",
    val download: Boolean = false,
    /** 멀티캐스트 알림에만 들어간다. */
    val announce: Boolean? = null,
)

@Serializable
data class FileInfo(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null,
    val preview: String? = null,
    val metadata: FileMetadata? = null,
)

@Serializable
data class FileMetadata(val modified: String? = null)

@Serializable
data class PrepareUploadRequest(val info: DeviceInfo, val files: Map<String, FileInfo>)

@Serializable
data class PrepareUploadResponse(val sessionId: String, val files: Map<String, String>)
