package io.github.hogu59.hwik.engine

import java.io.OutputStream
import java.text.Normalizer

/** 받은 파일을 저장하는 곳. 저장하지 못하면 [java.io.IOException]을 던진다. */
interface FileStore {
    /** 처음에 쓸 저장 폴더. 폴더를 고를 수 없는 플랫폼은 null. */
    val defaultFolder: String?

    /**
     * [path] 위치에 저장할 파일을 만든다.
     *
     * @param folder 사용자가 고른 저장 폴더. [defaultFolder]가 null인 플랫폼은 무시한다.
     */
    fun create(folder: String?, path: List<String>, modifiedAt: Long?): PendingFile
}

/** 다 받기 전이라 아직 완성된 파일로 보이지 않는 파일. */
interface PendingFile {
    val output: OutputStream

    /** 파일을 완성하고 저장한 경로를 돌려준다. 경로로 열 수 없는 플랫폼은 null. */
    fun commit(): String?
    fun discard()
}

// 파일 시스템 한도인 255바이트에서 중복 번호가 들어갈 자리를 남긴다.
private const val MAX_NAME_BYTES = 240
private const val MAX_EXTENSION_LENGTH = 16
private const val ILLEGAL_CHARACTERS = "<>:\"|?*"

/**
 * 상대가 보낸 파일 이름을 저장 폴더 밖으로 나갈 수 없는 상대 경로로 바꾼다.
 *
 * macOS는 한글을 자모로 풀어서(NFD) 보내므로 NFC로 합친다.
 */
internal fun safePath(name: String): List<String> =
    Normalizer.normalize(name.encodeToByteArray().decodeToString(), Normalizer.Form.NFC)
        .split('/', '\\')
        .map { segment ->
            segment.map { if (it.isISOControl() || it in ILLEGAL_CHARACTERS) '_' else it }.joinToString("").trim()
        }
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .map { it.limitBytes() }
        .ifEmpty { listOf("untitled") }

private fun String.limitBytes(): String {
    if (encodeToByteArray().size <= MAX_NAME_BYTES) return this
    val extension = substringAfterLast('.', "").takeIf { it.length in 1..MAX_EXTENSION_LENGTH }?.let { ".$it" }.orEmpty()
    var base = removeSuffix(extension)
    while ((base + extension).encodeToByteArray().size > MAX_NAME_BYTES) {
        base = base.dropLast(if (base.last().isLowSurrogate()) 2 else 1)
    }
    return base + extension
}
