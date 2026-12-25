package com.gajjartejas.expenses.feature.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.gajjartejas.expenses.AppContainer
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.theme.Dimens
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.RecordBadge
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.navigation.AccountDetailsRoute
import com.gajjartejas.expenses.navigation.CatalogItemRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.ReceiptPreviewRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute
import com.gajjartejas.expenses.reporting.SpendingEngine
import kotlinx.coroutines.CancellationException

/** One file in the list, with the record it is linked to and how it relates to the screen's owner. */
private data class AttachmentEntry(val record: AttachmentRecord, val owner: AttachmentOwner, val label: String) {
    val removable get() = owner.kind == AttachmentOwner.Kind.EXPENSE || owner.kind == AttachmentOwner.Kind.ITEM
}

private data class AttachmentSection(val title: String?, val entries: List<AttachmentEntry>)

internal fun ownerName(snapshot: LedgerSnapshot, owner: AttachmentOwner): String? = when (owner.kind) {
    AttachmentOwner.Kind.EXPENSE -> snapshot.expenseById[owner.id]?.title
    AttachmentOwner.Kind.ITEM -> snapshot.itemById[owner.id]?.name
    AttachmentOwner.Kind.TRANSACTION -> snapshot.eventById[owner.id]?.let { it.description ?: it.type.label }
    AttachmentOwner.Kind.SOURCE -> snapshot.sourceById[owner.id]?.displayName
}

private fun ownerKindLabel(kind: AttachmentOwner.Kind) = when (kind) {
    AttachmentOwner.Kind.EXPENSE -> "expense"
    AttachmentOwner.Kind.ITEM -> "item"
    AttachmentOwner.Kind.TRANSACTION -> "transaction"
    AttachmentOwner.Kind.SOURCE -> "account"
}

private fun sections(snapshot: LedgerSnapshot, owner: AttachmentOwner): List<AttachmentSection> {
    val seen = mutableSetOf<String>()
    fun entries(o: AttachmentOwner, label: (AttachmentRecord) -> String) =
        snapshot.attachmentsFor(o).sortedBy { it.createdAt }.filter { seen.add(it.id) }.map { AttachmentEntry(it, o, label(it)) }

    val direct = entries(owner) { it.label }
    if (owner.kind != AttachmentOwner.Kind.EXPENSE) return listOf(AttachmentSection(null, direct))
    val expense = snapshot.expenseById[owner.id] ?: return listOf(AttachmentSection(null, direct))
    val itemFiles = expense.lines.map { it.itemId }.distinct().flatMap { itemId ->
        val name = snapshot.itemById[itemId]?.name
        entries(AttachmentOwner(AttachmentOwner.Kind.ITEM, itemId)) { listOfNotNull(it.tag?.label ?: "Item photo", name).joinToString(" · ") }
    }
    val receipts = snapshot.eventsByExpense[expense.id].orEmpty().flatMap { event ->
        entries(AttachmentOwner(AttachmentOwner.Kind.TRANSACTION, event.id)) { "${it.tag?.label ?: "Receipt"} · ${event.type.label}" }
    }
    return listOf(
        AttachmentSection("On this expense", direct),
        AttachmentSection("Item photos", itemFiles),
        AttachmentSection("Receipts on payments", receipts),
    ).filter { it.entries.isNotEmpty() }
}

/** Copies a picked file into app storage. It belongs to no record yet. */
internal suspend fun AppContainer.importFile(uri: Uri): Result<DraftAttachment> = try {
    Result.success(files.import(uri))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(IllegalStateException("That file could not be read"))
}

/** Copies the picked file into app storage, then links it. The copy is deleted if the write fails. */
private suspend fun AppContainer.addAttachment(owner: AttachmentOwner, uri: Uri): Result<DraftAttachment> {
    val file = importFile(uri).getOrElse { return Result.failure(it) }
    val draft = if (owner.kind == AttachmentOwner.Kind.ITEM && file.type == AttachmentType.IMAGE && file.tag == null) file.copy(tag = DocumentTag.PRODUCT) else file
    val result = ledger.records { attach(owner, draft) }
    if (result.isFailure) files.discard(listOf(draft))
    return result.map { draft }
}

/** Asks what a file is. It is saved already, so closing this loses nothing. */
@Composable
internal fun DocumentTagDialog(fileName: String, current: DocumentTag?, onPick: (DocumentTag?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What is this file?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(fileName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                ChoiceChips(DocumentTag.entries, setOfNotNull(current), { it.label }, onPick)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (current == null) "Skip" else "Done") } },
    )
}

/** 52 · Attachments: files linked to a record; for an expense also its item photos and payment receipts. */
@Composable
fun AttachmentsScreen(nav: NavController, ownerKind: String, ownerId: String) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    var menuOpen by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<AttachmentEntry?>(null) }
    var added by remember { mutableStateOf<DraftAttachment?>(null) }
    val kind = AttachmentOwner.Kind.entries.firstOrNull { it.name == ownerKind }
    val owner = kind?.let { AttachmentOwner(it, ownerId) }

    fun add(uri: Uri) {
        val target = owner ?: return
        submitter.run({ addAttachment(target, uri) }) { added = it }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::add) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::add) }

    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val name = owner?.let { ownerName(snapshot, it) }
    if (owner == null || name == null) {
        LedgerScaffold(title = "Attachments", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.AttachFile, "Record not found", "The record these files belong to no longer exists.") }
        }
        return
    }
    val groups = remember(snapshot, owner) { sections(snapshot, owner) }
    val count = groups.sumOf { it.entries.size }
    val contextLine = buildList {
        add(name)
        snapshot.expenseById[owner.id]?.takeIf { owner.kind == AttachmentOwner.Kind.EXPENSE }?.let { add(LedgerDates.day(it.date)) }
        add(plural(count, "file"))
    }.joinToString(" · ")

    LedgerScaffold(
        title = "Attachments",
        context = contextLine,
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        floatingActionButton = {
            Box {
                AddButton(if (submitter.busy) "Adding…" else "Add attachment", busy = submitter.busy, onClick = { if (!submitter.busy) menuOpen = true })
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Photo") },
                        leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Any file") },
                        leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            filePicker.launch(arrayOf("*/*"))
                        },
                    )
                }
            }
        },
    ) {
        if (count == 0) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.AttachFile, "No attachments yet",
                    "Add a photo, a PDF or any other file to this ${ownerKindLabel(owner.kind)}. Files are copied into app storage on this device.",
                )
            }
        }
        groups.forEach { section ->
            if (section.title != null) item(key = "h-${section.title}") { SectionHeader(section.title) }
            item(key = "g-${section.title}") {
                RowGroup {
                    section.entries.forEachIndexed { i, entry ->
                        if (i > 0) GroupDivider()
                        val r = entry.record
                        MediaRow(
                            title = r.fileName,
                            subtitle = listOf(entry.label, if (entry.label == r.type.label) null else r.type.label, formatSize(r.sizeBytes))
                                .filterNotNull().joinToString(" · "),
                            leading = { AttachmentThumb(r) },
                            trailing = if (entry.removable) ({
                                IconButton(onClick = { pendingRemove = entry }) {
                                    Icon(Icons.Outlined.LinkOff, contentDescription = "Remove ${r.fileName}")
                                }
                            }) else null,
                            onClick = { nav.navigate(ReceiptPreviewRoute(r.id)) },
                        )
                    }
                }
            }
        }
        if (count > 0) {
            item(key = "note") {
                InfoBanner(
                    "Removing unlinks a file from its expense or item. Receipts on payments stay with the transaction. Every change is kept in audit history.",
                    Modifier.padding(top = 8.dp),
                )
            }
        }
    }

    added?.let { file ->
        DocumentTagDialog(
            file.fileName, file.tag,
            onPick = { tag ->
                added = null
                submitter.run({ ledger.records { tagAttachment(file.id, tag) } })
            },
            onDismiss = { added = null },
        )
    }

    pendingRemove?.let { entry ->
        val from = ownerName(snapshot, entry.owner) ?: "this record"
        ConfirmDialog(
            title = "Remove attachment?",
            body = "“${entry.record.fileName}” will no longer be linked to $from. The change is recorded in audit history.",
            confirmText = "Remove",
            onConfirm = {
                pendingRemove = null
                submitter.run({ ledger.records { detach(entry.owner, entry.record.id) } }) { submitter.message("Attachment removed") }
            },
            onDismiss = { pendingRemove = null },
        )
    }
}

private val TAGS = listOf(Option<DocumentTag?>(null, "Not set")) + DocumentTag.entries.map { Option<DocumentTag?>(it, it.label) }

/** 53 · Receipt preview: the image or the PDF's first page, its file details and the linked records. */
@Composable
fun ReceiptPreviewScreen(nav: NavController, attachmentId: String) {
    val container = LocalAppContainer.current
    val submitter = rememberSubmitter()
    val engine = rememberEngine()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val record = snapshot.attachmentById[attachmentId]
    if (record == null) {
        LedgerScaffold(title = "Receipt preview", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.BrokenImage, "File not found", "This attachment no longer exists.") }
        }
        return
    }
    val file = remember(record.localPath) { container.files.file(record.localPath) }
    val exists = remember(file) { file.exists() }
    var unreadable by remember(file) { mutableStateOf(false) }
    val owners = remember(snapshot, attachmentId) { snapshot.ownersOf(attachmentId) }
    val logoFor = snapshot.platforms.filter { it.icon.attachmentId == attachmentId }

    LedgerScaffold(
        title = "Receipt preview",
        snackbar = submitter.snackbar,
        context = "${record.fileName} · ${record.label}",
        onBack = { nav.popBackStack() },
    ) {
        item(key = "preview") {
            when {
                !exists -> PreviewUnavailable(Icons.Outlined.BrokenImage, "The file is missing from app storage. Its details are kept below.")
                unreadable -> PreviewUnavailable(Icons.Outlined.BrokenImage, "This picture could not be opened. The file may be damaged or of a type this phone cannot show.")
                record.type == AttachmentType.IMAGE -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = RoundedCornerShape(Dimens.cardRadius), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Zoomable {
                            AsyncImage(
                                model = file,
                                contentDescription = "Receipt image ${record.fileName}",
                                onError = { unreadable = true },
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                            )
                        }
                    }
                    Text("Pinch or double-tap to zoom", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                record.type == AttachmentType.PDF -> PdfFirstPage(file, record.fileName)
                else -> PreviewUnavailable(attachmentIcon(record.type), "No preview here for ${record.type.label.lowercase()} files. Open it in another app.")
            }
        }
        if (exists) {
            item(key = "open") {
                val context = LocalContext.current
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Open", icon = Icons.AutoMirrored.Outlined.OpenInNew, onClick = {
                        if (!container.files.open(context, record)) submitter.message("No app on this phone opens this type of file. Try Share.")
                    })
                    SecondaryButton("Share", icon = Icons.Outlined.Share, onClick = { container.files.share(context, record) })
                }
            }
        }
        item(key = "h-file") { SectionHeader("File") }
        item(key = "tag") {
            PickerField(
                "What it is", TAGS, record.tag, { tag -> submitter.run({ ledger.records { tagAttachment(record.id, tag) } }) },
                enabled = !submitter.busy,
            )
        }
        item(key = "file") {
            RowGroup {
                DetailRow("File name", record.fileName)
                GroupDivider()
                DetailRow("Type", "${record.type.label} · ${record.mimeType}")
                GroupDivider()
                DetailRow("Size", formatSize(record.sizeBytes))
                GroupDivider()
                DetailRow("Added", LedgerDates.dateTime(record.createdAt, settings.zone))
                if (!record.description.isNullOrBlank()) {
                    GroupDivider()
                    DetailRow("Description", record.description)
                }
            }
        }
        item(key = "h-linked") { SectionHeader("Linked to") }
        item(key = "linked") {
            if (owners.isEmpty() && logoFor.isEmpty()) {
                InfoBanner("This file is not linked to any record. It stays in audit history.")
            } else {
                RowGroup {
                    var first = true
                    owners.forEach { owner ->
                        if (!first) GroupDivider()
                        first = false
                        LinkedOwner(owner, engine, nav)
                    }
                    logoFor.forEach { platform ->
                        if (!first) GroupDivider()
                        first = false
                        LedgerRow(
                            title = platform.name,
                            subtitle = "Merchant icon",
                            icon = Icons.Outlined.Storefront,
                            trailing = { Chevron() },
                            onClick = { nav.navigate(EditMerchantRoute(platform.id)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkedOwner(owner: AttachmentOwner, engine: SpendingEngine, nav: NavController) {
    val snapshot = engine.snapshot
    when (owner.kind) {
        AttachmentOwner.Kind.EXPENSE -> {
            val expense = snapshot.expenseById[owner.id] ?: return
            val summary = remember(engine, owner.id) { engine.expenseSummary(owner.id) }
            val lines = expense.lines
            Column {
                LedgerRow(
                    title = expense.title,
                    subtitle = listOfNotNull(
                        "Expense",
                        LedgerDates.day(expense.date),
                        if (lines.isEmpty()) null else plural(lines.size, "item"),
                    ).joinToString(" · "),
                    icon = LedgerIcons.transaction(TransactionType.PURCHASE),
                    amount = summary?.takeIf { it.purchases.isNotEmpty() }?.let { MoneyFormatter.format(it.currentPaidMinor, it.currency) },
                    amountLabel = summary?.takeIf { it.purchases.isNotEmpty() }?.let { "Paid" },
                    trailing = { Chevron() },
                    onClick = { nav.navigate(ExpenseDetailsRoute(expense.id)) },
                )
                // The receipt's line items, so a ₹1,398 receipt reads as ₹799 + ₹599.
                lines.forEach { line ->
                    val item = snapshot.itemById[line.itemId]
                    val currency = line.currency ?: summary?.currency
                    val total = line.lineTotalMinor
                    val qty = if (line.quantity == 1.0) "" else " × ${LineMath.formatQuantity(line.quantity)}"
                    Row(
                        Modifier.fillMaxWidth().padding(start = 70.dp, end = 52.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            (item?.name ?: "Item") + qty, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        if (total != null && currency != null) {
                            Text(MoneyFormatter.format(total, currency), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
                        }
                    }
                }
                if (lines.isNotEmpty()) Spacer(Modifier.height(6.dp))
            }
        }
        AttachmentOwner.Kind.ITEM -> {
            val item = snapshot.itemById[owner.id] ?: return
            LedgerRow(
                title = item.name,
                subtitle = listOfNotNull("Item photo", item.category.label, item.company).joinToString(" · "),
                icon = Icons.Outlined.Image,
                trailing = { Chevron() },
                onClick = { nav.navigate(CatalogItemRoute(item.id)) },
            )
        }
        AttachmentOwner.Kind.TRANSACTION -> {
            val event = snapshot.eventById[owner.id] ?: return
            val zone = rememberSettings().zone
            LedgerRow(
                title = event.description ?: event.type.label,
                subtitle = "${event.type.label} · ${LedgerDates.day(LedgerDates.localDate(event.effectiveInstant, zone))} · ${event.status.label}",
                icon = LedgerIcons.transaction(event.type),
                amount = MoneyFormatter.format(event.amountMinor, event.currency),
                trailing = { Chevron() },
                onClick = { nav.navigate(TransactionDetailsRoute(event.id)) },
            )
        }
        AttachmentOwner.Kind.SOURCE -> {
            val source = snapshot.sourceById[owner.id] ?: return
            LedgerRow(
                title = source.displayName,
                subtitle = "Account · ${source.type.label}",
                leading = { RecordBadge(source.icon, LedgerIcons.source(source.type), snapshot) },
                trailing = { Chevron() },
                onClick = { nav.navigate(AccountDetailsRoute(source.id)) },
            )
        }
    }
}
