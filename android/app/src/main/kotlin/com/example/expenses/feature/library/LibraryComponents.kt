package com.example.expenses.feature.library

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.example.expenses.LocalAppContainer
import com.example.expenses.core.model.AttachmentRecord
import com.example.expenses.core.model.AttachmentType
import com.example.expenses.core.model.Platform
import com.example.expenses.core.ui.components.IconBadge
import com.example.expenses.core.ui.theme.Dimens
import com.example.expenses.data.LedgerSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** “812 B”, “245 KB”, “1.4 MB”. */
internal fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
    else -> String.format(Locale.ENGLISH, "%.1f MB", bytes / (1024.0 * 1024.0))
}

internal fun attachmentIcon(type: AttachmentType): ImageVector = when (type) {
    AttachmentType.IMAGE -> Icons.Outlined.Image
    AttachmentType.PDF -> Icons.Outlined.PictureAsPdf
    AttachmentType.DOCUMENT -> Icons.Outlined.Description
    AttachmentType.SPREADSHEET -> Icons.Outlined.TableChart
    AttachmentType.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

internal fun plural(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"

/** “https://www.amazon.in/” → “amazon.in”. */
internal fun displayHost(website: String?): String? {
    if (website.isNullOrBlank()) return null
    return website.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/').ifEmpty { null }
}

/**
 * A ledger row whose leading slot takes any content (a thumbnail or logo), with the amount right-aligned.
 * Matches [com.example.expenses.core.ui.components.LedgerRow] spacing.
 */
@Composable
internal fun MediaRow(
    title: String,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    amount: String? = null,
    amountLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (amount != null || amountLabel != null) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (amount != null) Text(amount, style = MaterialTheme.typography.bodyLarge, maxLines = 1, textAlign = TextAlign.End)
                if (amountLabel != null) Text(amountLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        trailing?.invoke()
    }
}

/** A row with a switch; the whole row toggles and reads as a switch to screen readers. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) IconBadge(icon, container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Chevron() = Icon(
    Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** An image thumbnail when one exists, otherwise the file-type icon on a tonal square. */
@Composable
internal fun AttachmentThumb(record: AttachmentRecord, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val files = LocalAppContainer.current.files
    val path = record.thumbnailPath ?: record.localPath.takeIf { record.type == AttachmentType.IMAGE }
    val shape = RoundedCornerShape(8.dp)
    if (path != null) {
        val file = remember(path) { files.file(path) }
        AsyncImage(
            model = file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    } else {
        Box(
            modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(attachmentIcon(record.type), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The merchant logo in a circle, or a storefront badge. */
@Composable
internal fun MerchantLogo(platform: Platform, snapshot: LedgerSnapshot, size: Dp = 40.dp) {
    val files = LocalAppContainer.current.files
    val record = platform.logoAttachmentId?.let { snapshot.attachmentById[it] }
    if (record != null) {
        val file = remember(record.id) { files.file(record.thumbnailPath ?: record.localPath) }
        AsyncImage(
            model = file, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    } else {
        IconBadge(Icons.Outlined.Storefront, Modifier.size(size), container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Pinch to zoom, drag to pan while zoomed, double-tap to toggle zoom. Single-finger drags scroll the page at 1×. */
@Composable
internal fun Zoomable(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(o: Offset, s: Float): Offset {
        val maxX = size.width * (s - 1f) / 2f
        val maxY = size.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }
    val state = rememberTransformableState { centroid, zoom, pan, _ ->
        val newScale = (scale * zoom).coerceIn(1f, 5f)
        val applied = newScale / scale
        // Keep the content under the fingers in place while zooming around the centroid.
        val center = Offset(size.width / 2f, size.height / 2f)
        val next = (centroid - center) * (1f - applied) + offset * applied + pan
        scale = newScale
        offset = if (newScale <= 1f) Offset.Zero else clamp(next, newScale)
    }
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                })
            }
            .transformable(state, canPan = { scale > 1f })
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    ) { content() }
}

internal data class PdfPage(val bitmap: ImageBitmap, val pageCount: Int)

/** Renders the first page of a PDF on a background thread, sized to the available width. */
@Composable
internal fun PdfFirstPage(file: File, fileName: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val result by produceState<Result<PdfPage>?>(null, file.path, widthPx) {
            value = withContext(Dispatchers.IO) { runCatching { renderFirstPage(file, widthPx) } }
        }
        val page = result
        when {
            page == null -> Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            page.isFailure -> PreviewUnavailable(Icons.Outlined.BrokenImage, "This PDF could not be opened.")
            else -> {
                val pdf = page.getOrThrow()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = RoundedCornerShape(Dimens.rowRadius), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Zoomable {
                            Image(
                                bitmap = pdf.bitmap,
                                contentDescription = "First page of $fileName",
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth().aspectRatio(pdf.bitmap.width.toFloat() / pdf.bitmap.height.coerceAtLeast(1)),
                            )
                        }
                    }
                    Text(
                        "Page 1 of ${pdf.pageCount} · pinch or double-tap to zoom",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun renderFirstPage(file: File, targetWidth: Int): PdfPage {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    // The renderer owns the descriptor from here and closes it.
    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
    try {
        require(renderer.pageCount > 0) { "Empty PDF" }
        val page = renderer.openPage(0)
        try {
            // Fit the available width, but cap the bitmap at 4096 px tall while keeping the page's aspect ratio.
            val pageW = page.width.coerceAtLeast(1).toLong()
            val pageH = page.height.coerceAtLeast(1).toLong()
            var width = targetWidth.coerceIn(480, 2048)
            var height = (width * pageH / pageW).toInt()
            if (height > 4096) {
                height = 4096
                width = (height * pageW / pageH).toInt().coerceAtLeast(1)
            }
            height = height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return PdfPage(bitmap.asImageBitmap(), renderer.pageCount)
        } finally {
            page.close()
        }
    } finally {
        renderer.close()
    }
}

@Composable
internal fun PreviewUnavailable(icon: ImageVector, message: String) {
    Surface(
        shape = RoundedCornerShape(Dimens.cardRadius),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(vertical = 40.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}
