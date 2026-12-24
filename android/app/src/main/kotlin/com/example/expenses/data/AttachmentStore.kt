package com.example.expenses.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.expenses.core.model.AttachmentType
import com.example.expenses.ledger.DraftAttachment
import com.example.expenses.ledger.IdGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Stores receipts and photos as files in app-private storage. The database keeps only metadata and the
 * relative path. Files are copied before the database write; if that write fails they are deleted again.
 */
class AttachmentStore(private val context: Context, private val ids: IdGenerator) {
    private val root get() = context.filesDir

    fun file(relativePath: String): File = File(root, relativePath)

    suspend fun import(uri: Uri): DraftAttachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
        // Some providers report no type; the file extension is the next best evidence.
        val mime = resolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(displayName.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: displayName.substringAfterLast('.', "").ifEmpty { "bin" }
        val id = ids.next()
        val relative = "attachments/$id.$extension"
        val target = file(relative).apply { parentFile?.mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        resolver.openInputStream(uri)!!.use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    size += read
                }
            }
        }
        val type = AttachmentType.fromMime(mime)
        val thumbnail = if (type == AttachmentType.IMAGE) makeThumbnail(target, id) else null
        DraftAttachment(
            id = id, fileName = displayName, localPath = relative, mimeType = mime, type = type, sizeBytes = size,
            checksum = digest.digest().joinToString("") { "%02x".format(it) }, thumbnailPath = thumbnail,
        )
    }

    private fun makeThumbnail(source: File, id: String): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        val bitmap = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val relative = "thumbnails/$id.jpg"
        file(relative).apply { parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
        relative
    }.getOrNull()

    /** Removes files for drafts that were never saved. */
    suspend fun discard(drafts: List<DraftAttachment>) = withContext(Dispatchers.IO) {
        drafts.forEach { d ->
            file(d.localPath).delete()
            d.thumbnailPath?.let { file(it).delete() }
        }
    }

    /** Deletes stored files that no attachment row references, e.g. after an interrupted save. */
    suspend fun sweep(referenced: Set<String>) = withContext(Dispatchers.IO) {
        listOf("attachments", "thumbnails").forEach { dir ->
            File(root, dir).listFiles()?.forEach { f ->
                val relative = "$dir/${f.name}"
                if (relative !in referenced && System.currentTimeMillis() - f.lastModified() > 60 * 60 * 1000) f.delete()
            }
        }
    }
}
