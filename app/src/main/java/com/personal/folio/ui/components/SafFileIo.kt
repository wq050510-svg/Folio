package com.personal.folio.ui.components

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

const val MAX_BACKUP_FILE_BYTES = 20 * 1024 * 1024 // 20 MB
const val MAX_OPML_FILE_BYTES = 5 * 1024 * 1024    // 5 MB

suspend fun readTextFromUriBounded(
    contentResolver: ContentResolver,
    uri: Uri,
    maxBytes: Int
): String = withContext(Dispatchers.IO) {
    val input = contentResolver.openInputStream(uri)
        ?: throw IOException("无法打开所选文件")
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IOException("文件过大，超过上限 ${maxBytes / (1024 * 1024)} MB")
            }
            out.write(buffer, 0, read)
        }
        out.toString(Charsets.UTF_8.name())
    }
}

suspend fun writeTextToUri(
    contentResolver: ContentResolver,
    uri: Uri,
    content: String
) = withContext(Dispatchers.IO) {
    val output = contentResolver.openOutputStream(uri)
        ?: throw IOException("无法写入目标文件")
    output.bufferedWriter(Charsets.UTF_8).use { writer ->
        writer.write(content)
    }
}
