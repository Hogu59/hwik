package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.net.writePrivately
import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

private const val MAX_RECENT_PEERS = 10

@Serializable
internal data class Settings(
    val alias: String,
    val autoAccept: Boolean = false,
    val alwaysReceive: Boolean = false,
    val saveFolder: String? = null,
    /** 즐겨찾기한 기기의 인증서 지문. */
    val favorites: Set<String> = emptySet(),
    /** 최근에 본 기기의 주소. 나중에 본 것이 앞에 있다. */
    val recentPeers: List<PeerAddress> = emptyList(),
)

@Serializable
internal data class PeerAddress(val fingerprint: String, val host: String, val port: Int)

internal class SettingsFile(private val file: File, defaults: Settings) {
    @Volatile
    var current: Settings = if (file.exists()) ProtocolJson.decodeFromString(file.readText()) else defaults
        private set

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        current = change(current)
        file.writePrivately(ProtocolJson.encodeToString(current))
    }

    /** 다음에 바로 찾아갈 수 있게 [peer]의 주소를 기억한다. */
    @Synchronized
    fun remember(peer: PeerAddress) {
        if (current.recentPeers.firstOrNull() == peer) return
        try {
            update { settings ->
                val others = settings.recentPeers.filter { it.fingerprint != peer.fingerprint }
                settings.copy(recentPeers = (listOf(peer) + others).take(MAX_RECENT_PEERS))
            }
        } catch (e: IOException) {
            // 파일에 적지 못해도 이번 실행 동안은 기억한다.
        }
    }
}
