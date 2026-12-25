package io.github.hogu59.hwik

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import io.github.hogu59.hwik.engine.FileStore
import io.github.hogu59.hwik.engine.PendingFile
import java.io.IOException
import java.io.OutputStream

/** 받은 파일을 `다운로드/휙`에 저장한다. 사진과 동영상은 갤러리에도 나타난다. */
class MediaStoreFileStore(private val resolver: ContentResolver) : FileStore {
    override val defaultFolder: String? = null

    override fun create(folder: String?, path: List<String>, modifiedAt: Long?): PendingFile {
        val directory = listOf(Environment.DIRECTORY_DOWNLOADS, "휙") + path.dropLast(1)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, path.last())
            put(MediaStore.Downloads.MIME_TYPE, mimeTypeOf(path.last()))
            put(MediaStore.Downloads.RELATIVE_PATH, directory.joinToString("/"))
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: IllegalArgumentException) {
            throw IOException("저장할 수 없는 이름", e)
        } catch (e: IllegalStateException) {
            throw IOException("저장할 파일을 만들 수 없음", e)
        } ?: throw IOException("저장할 파일을 만들 수 없음")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("저장할 파일을 열 수 없음")
            return MediaStoreFile(resolver, uri, output)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** 상대가 알려 준 형식이 확장자와 다르면 MediaStore가 이름을 바꾸므로 확장자로 정한다. */
    private fun mimeTypeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
}

private class MediaStoreFile(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val output: OutputStream,
) : PendingFile {
    override fun commit(): String? {
        output.close()
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return null
    }

    override fun discard() {
        output.close()
        resolver.delete(uri, null, null)
    }
}
