package io.github.hogu59.hwik.net

import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val BUFFER_SIZE = 64 * 1024

internal val IPV4_ANY: InetAddress = InetAddress.getByAddress(ByteArray(4))

internal inline fun InputStream.forEachChunk(action: (buffer: ByteArray, count: Int) -> Unit) {
    val buffer = ByteArray(BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count == -1) return
        action(buffer, count)
    }
}

internal fun ByteArray.toUpperHex(): String = toHexString(HexFormat.UpperCase)

/** 이 사용자만 읽을 수 있는 파일로 저장한다. 도중에 멈춰도 기존 파일은 그대로 남는다. */
internal fun File.writePrivately(text: String) {
    val folder = checkNotNull(parentFile)
    folder.mkdirs()
    val temp = File(folder, "$name.tmp")
    temp.delete()
    temp.createNewFile()
    temp.setReadable(false, false)
    temp.setReadable(true, true)
    temp.writeText(text)
    Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
