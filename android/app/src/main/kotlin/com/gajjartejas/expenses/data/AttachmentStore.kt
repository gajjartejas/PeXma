package com.gajjartejas.expenses.data

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.IdGenerator
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
        try {
            resolver.openInputStream(uri)!!.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        size += read
                    }
                }
            }
        } catch (failure: Exception) {
            target.delete() // Part of a large file is no use and takes up space.
            throw failure
        }
        val type = AttachmentType.fromMime(mime)
        val thumbnail = if (type == AttachmentType.IMAGE) makeThumbnail(target, id) else null
        DraftAttachment(
            id = id, fileName = displayName, localPath = relative, mimeType = mime, type = type, sizeBytes = size,
            checksum = digest.digest().joinToString("") { "%02x".format(it) }, thumbnailPath = thumbnail,
        )
    }

    /**
     * Makes a small icon of a picture, or returns null when it is not one. Nothing important is cut off: a picture that is much
     * wider than high, such as a word mark, stays whole with empty space around it.
     */
    suspend fun importIcon(uri: Uri): DraftAttachment? = withContext(Dispatchers.IO) {
        val copy = File.createTempFile("icon", null, context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use(input::copyTo) }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(copy.path, bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ICON) sample *= 2
            val decoded = BitmapFactory.decodeFile(copy.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@withContext null
            val picture = upright(decoded, copy)
            val short = minOf(picture.width, picture.height)
            val long = maxOf(picture.width, picture.height)
            val shown = if (long > short * MOSTLY_SQUARE) long else short
            val side = minOf(shown, ICON)
            val scale = side.toFloat() / shown
            val place = Matrix().apply { setScale(scale, scale); postTranslate((side - picture.width * scale) / 2, (side - picture.height * scale) / 2) }
            val icon = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            Canvas(icon).drawBitmap(picture, place, Paint(Paint.FILTER_BITMAP_FLAG))
            val bytes = ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            val id = ids.next()
            val relative = "attachments/$id.png"
            file(relative).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            DraftAttachment(
                id = id, fileName = "icon.png", localPath = relative, mimeType = "image/png", type = AttachmentType.IMAGE, sizeBytes = bytes.size.toLong(),
                checksum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, thumbnailPath = null,
            )
        } finally {
            copy.delete()
        }
    }

    /** Hands other apps one file, read-only and only while they use it. The rest of the app's storage stays closed to them. */
    private fun sharedUri(context: Context, record: AttachmentRecord): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file(record.localPath), record.fileName)

    /** Opens a file in another app. Returns false when no app on the phone can show this type. */
    fun open(context: Context, record: AttachmentRecord): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(sharedUri(context, record), record.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    fun share(context: Context, record: AttachmentRecord) {
        val uri = sharedUri(context, record)
        val intent = Intent(Intent.ACTION_SEND).setType(record.mimeType).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(record.fileName, uri) // Extends the permission to the app picked from the chooser.
        context.startActivity(Intent.createChooser(intent, record.fileName))
    }

    /** A small copy for lists, or null when the file is not a picture this phone can read. */
    fun makeThumbnail(source: File, id: String): String? = "thumbnails/$id.jpg".takeIf { makeThumbnail(source, file(it)) }

    /** A picture of any size is read in small. */
    fun makeThumbnail(source: File, target: File): Boolean = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        // By the shorter side, so that a long screenshot or a panorama does not shrink to a thread.
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMBNAIL) sample *= 2
        val decoded = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        val bitmap = upright(decoded, source)
        target.apply { parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
        true
    }.getOrDefault(false)

    /** Cameras store a picture as the sensor saw it and note which way is up. */
    private fun upright(bitmap: Bitmap, source: File): Bitmap {
        val turn = Matrix().apply {
            when (ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            }
        }
        if (turn.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true).also { if (it !== bitmap) bitmap.recycle() }
    }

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

    private companion object {
        /** The shorter side of a thumbnail is at least this many pixels, and less than twice as many. */
        const val THUMBNAIL = 160

        /** The sides of an icon in pixels. */
        const val ICON = 256
        const val MOSTLY_SQUARE = 1.5f
    }
}
