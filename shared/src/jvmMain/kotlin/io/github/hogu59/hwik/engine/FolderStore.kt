package io.github.hogu59.hwik.engine

import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.util.UUID

/** 받은 파일을 일반 폴더에 저장한다. */
class FolderStore(override val defaultFolder: String) : FileStore {
    override fun create(folder: String?, path: List<String>, modifiedAt: Long?): PendingFile {
        val directory = path.dropLast(1).fold(Path.of(folder ?: defaultFolder), Path::resolve)
        Files.createDirectories(directory)
        return FolderFile(directory, path.last(), modifiedAt)
    }
}

private class FolderFile(
    private val directory: Path,
    private val name: String,
    private val modifiedAt: Long?,
) : PendingFile {
    private val temp = directory.resolve(".hwik-${UUID.randomUUID()}.part")
    override val output: OutputStream = Files.newOutputStream(temp)

    override fun commit(): String {
        output.close()
        if (modifiedAt != null) Files.setLastModifiedTime(temp, FileTime.fromMillis(modifiedAt))
        val target = reserveName()
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            Files.deleteIfExists(target)
            throw e
        }
        return target.toString()
    }

    override fun discard() {
        output.close()
        Files.deleteIfExists(temp)
    }

    /**
     * 같은 이름이 있으면 `이름 (1).확장자`처럼 번호를 붙인다.
     *
     * 동시에 받는 파일끼리 같은 이름을 고르지 않도록 빈 파일을 먼저 만들어 자리를 잡는다.
     */
    private fun reserveName(): Path {
        val base = name.substringBeforeLast('.').ifEmpty { name }
        val extension = name.removePrefix(base)
        var number = 0
        while (true) {
            val candidate = directory.resolve(if (number == 0) name else "$base ($number)$extension")
            try {
                return Files.createFile(candidate)
            } catch (e: FileAlreadyExistsException) {
                number++
            }
        }
    }
}
