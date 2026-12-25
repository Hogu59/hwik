package io.github.hogu59.hwik.engine

import java.io.ByteArrayInputStream
import java.io.InputStream

/** 보낼 항목 하나. 체크섬을 구할 때와 보낼 때 [open]을 따로 호출한다. */
interface FileSource {
    /** 폴더에서 고른 파일은 `폴더/파일`처럼 상대 경로를 담는다. */
    val name: String

    /** 화면에 보여 줄 크기. 실제로 보낼 크기는 내용을 읽어서 정한다. */
    val size: Long
    val mimeType: String

    /** 마지막으로 고친 시각(밀리초). 알 수 없으면 null. */
    val modifiedAt: Long?

    /** 읽을 수 없으면 [java.io.IOException]을 던진다. */
    fun open(): InputStream
}

internal class TextSource(val text: String) : FileSource {
    private val bytes = text.encodeToByteArray()
    override val name = "message.txt"
    override val size = bytes.size.toLong()
    override val mimeType = "text/plain"
    override val modifiedAt: Long? = null
    override fun open() = ByteArrayInputStream(bytes)
}
