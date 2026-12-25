package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.net.writePrivately
import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
internal data class Settings(
    val alias: String,
    val autoAccept: Boolean = false,
    val saveFolder: String? = null,
    /** 즐겨찾기한 기기의 인증서 지문. */
    val favorites: Set<String> = emptySet(),
)

internal class SettingsFile(private val file: File, defaults: Settings) {
    @Volatile
    var current: Settings = if (file.exists()) ProtocolJson.decodeFromString(file.readText()) else defaults
        private set

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        current = change(current)
        file.writePrivately(ProtocolJson.encodeToString(current))
    }
}
