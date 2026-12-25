package io.github.hogu59.hwik.engine

import java.io.File
import java.io.InputStream
import java.nio.file.Files

class LocalFileSource(private val file: File, override val name: String) : FileSource {
    override val size: Long = file.length()
    override val mimeType: String = Files.probeContentType(file.toPath()) ?: "application/octet-stream"
    override val modifiedAt: Long = file.lastModified()
    override fun open(): InputStream = file.inputStream()
}

/** 폴더는 안에 든 파일을 모두 펼치고, 구조가 유지되도록 이름에 상대 경로를 담는다. */
fun sourcesIn(files: List<File>): List<FileSource> = files.flatMap { picked ->
    if (!picked.isDirectory) return@flatMap listOf(LocalFileSource(picked, picked.name))
    val root = picked.absoluteFile
    root.walkTopDown()
        .onEnter { it == root || !Files.isSymbolicLink(it.toPath()) } // 순환 링크에 빠지지 않게 한다.
        .filter { it.isFile && it.name != ".DS_Store" }
        .map { LocalFileSource(it, it.toRelativeString(root.parentFile)) }
        .toList()
}
