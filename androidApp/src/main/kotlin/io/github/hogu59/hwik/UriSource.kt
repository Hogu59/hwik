package io.github.hogu59.hwik

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.hogu59.hwik.engine.FileSource
import java.io.IOException
import java.io.InputStream

/**
 * 다른 앱이 공유했거나 파일 선택기에서 고른 항목.
 *
 * 다른 앱의 provider는 어떤 예외든 던질 수 있다. 정보를 못 읽으면 비워 두고, 내용을 못 읽으면 [IOException]으로 바꾼다.
 */
class UriSource(private val resolver: ContentResolver, private val uri: Uri) : FileSource {
    override val name: String
    override val size: Long
    override val mimeType: String
    override val modifiedAt: Long?

    init {
        var displayName: String? = null
        var bytes: Long? = null
        var modified: Long? = null
        try {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    displayName = cursor.string(OpenableColumns.DISPLAY_NAME)
                    bytes = cursor.long(OpenableColumns.SIZE)
                    modified = cursor.long(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        ?: cursor.long(MediaStore.MediaColumns.DATE_MODIFIED)?.times(1000)
                }
            }
        } catch (e: RuntimeException) {
            // 아래의 기본값을 쓴다.
        }
        mimeType = try {
            resolver.getType(uri)
        } catch (e: RuntimeException) {
            null
        } ?: "application/octet-stream"
        name = withExtension((displayName ?: uri.lastPathSegment ?: "file").substringAfterLast('/'))
        size = bytes ?: 0
        modifiedAt = modified
    }

    override fun open(): InputStream = try {
        resolver.openInputStream(uri)
    } catch (e: RuntimeException) {
        throw IOException("공유된 항목을 열 수 없음", e)
    } ?: throw IOException("공유된 항목을 열 수 없음")

    private fun withExtension(name: String): String {
        if ('.' in name) return name
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: return name
        return "$name.$extension"
    }
}

private fun Cursor.string(column: String): String? =
    getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

private fun Cursor.long(column: String): Long? =
    getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong)
