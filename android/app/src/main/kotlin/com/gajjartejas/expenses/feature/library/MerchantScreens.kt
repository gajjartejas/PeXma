package com.gajjartejas.expenses.feature.library

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.StatusPill
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.returnAddedRecord
import com.gajjartejas.expenses.feature.purchase.SavedAttachment
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.reporting.SpendingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Purchases at one merchant: how many, and the amount paid in each purchase currency. */
internal data class MerchantStats(val purchases: Int, val paidByCurrency: Map<String, Long>) {
    fun paidText(reportingCurrency: String): String? {
        if (paidByCurrency.isEmpty()) return null
        return paidByCurrency.entries
            .sortedWith(compareBy({ it.key != reportingCurrency }, { it.key }))
            .joinToString(" + ") { MoneyFormatter.format(it.value, it.key) }
    }
}

/** Counts expenses with at least one purchase; archived expenses stay out of ordinary browsing. */
internal fun merchantStats(engine: SpendingEngine): Map<String, MerchantStats> {
    val counts = mutableMapOf<String, Int>()
    val totals = mutableMapOf<String, MutableMap<String, Long>>()
    engine.snapshot.expenses.forEach { expense ->
        val platformId = expense.platformId ?: return@forEach
        if (expense.isArchived) return@forEach
        val summary = engine.expenseSummary(expense.id) ?: return@forEach
        if (summary.purchases.isEmpty()) return@forEach
        counts[platformId] = (counts[platformId] ?: 0) + 1
        val byCurrency = totals.getOrPut(platformId) { mutableMapOf() }
        byCurrency[summary.currency] = (byCurrency[summary.currency] ?: 0L) + summary.currentPaidMinor
    }
    return counts.mapValues { (id, n) -> MerchantStats(n, totals[id].orEmpty()) }
}

/** 50 · Merchants: search by name; each row shows the website and purchases with their total. */
@Composable
fun MerchantsScreen(nav: NavController) {
    val engine = rememberEngine()
    var query by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val stats = rememberReport(snapshot.expenses.size, engine) { merchantStats(engine) } ?: run { Loading(); return }
    val archivedCount = snapshot.platforms.count { it.isArchived }
    val activeCount = snapshot.platforms.size - archivedCount
    val visible = remember(snapshot, query, showArchived) {
        val q = query.trim()
        snapshot.platforms
            .filter { (showArchived || !it.isArchived) && (q.isEmpty() || it.name.contains(q, ignoreCase = true)) }
            .sortedWith(compareBy({ it.isArchived }, { it.name.lowercase() }))
    }

    LedgerScaffold(
        title = "Merchants",
        context = "${plural(activeCount, "merchant")} · sellers, platforms and service providers",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            AddButton("Add merchant", onClick = { nav.navigate(EditMerchantRoute()) })
        },
    ) {
        item(key = "search") {
            LedgerTextField(
                value = query,
                onValueChange = { query = it },
                label = "Search merchants",
                capitalization = KeyboardCapitalization.None,
                trailingIcon = {
                    if (query.isEmpty()) Icon(Icons.Outlined.Search, contentDescription = null)
                    else IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
                },
            )
        }
        if (archivedCount > 0) {
            item(key = "archived-toggle") {
                FilterChip(
                    selected = showArchived,
                    onClick = { showArchived = !showArchived },
                    label = { Text("Show archived ($archivedCount)") },
                    leadingIcon = if (showArchived) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
                )
            }
        }
        when {
            snapshot.platforms.isEmpty() -> item(key = "empty") {
                EmptyState(Icons.Outlined.Storefront, "No merchants yet", "Add the shops, websites and services you buy from, such as Amazon or Namecheap.")
            }
            visible.isEmpty() -> item(key = "none") {
                EmptyState(
                    Icons.Outlined.SearchOff,
                    if (query.isBlank()) "Only archived merchants" else "No merchant matches “${query.trim()}”",
                    if (query.isBlank()) "Turn on Show archived to see them." else "Check the spelling, or add it as a new merchant.",
                )
            }
            else -> item(key = "list") {
                LongGroup(visible) { platform ->
                        val s = stats[platform.id]
                        MediaRow(
                            title = platform.name,
                            subtitle = listOfNotNull(
                                displayHost(platform.website),
                                if (s == null) "No purchases yet" else plural(s.purchases, "purchase"),
                            ).joinToString(" · "),
                            leading = { MerchantLogo(platform, snapshot) },
                            amount = s?.paidText(engine.context.currency),
                            amountLabel = if (s != null) "Paid" else null,
                            trailing = if (platform.isArchived) ({ StatusPill("Archived") }) else null,
                            onClick = { nav.navigate(EditMerchantRoute(platform.id)) },
                        )
                }
            }
        }
    }
}

private fun websiteError(website: String): String? {
    val w = website.trim()
    if (w.isEmpty()) return null
    if (w.any { it.isWhitespace() } || !w.contains('.')) return "Enter a web address such as https://www.amazon.in"
    return null
}

/** 51 · Edit merchant: name, website, description and an optional logo, plus archive or restore. */
@Composable
fun EditMerchantScreen(nav: NavController, platformId: String?, suggestedName: String? = null) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    val scope = rememberCoroutineScope()
    val newId = rememberStableId()
    var savedLogo by rememberSaveable { mutableStateOf<String?>(null) }
    var logoDraft by remember { mutableStateOf(savedLogo?.let { Json.decodeFromString<SavedAttachment>(it).toDraft() }) }
    fun keepLogo(draft: DraftAttachment?) {
        logoDraft = draft
        savedLogo = draft?.let { Json.encodeToString(SavedAttachment.of(it)) }
    }
    var removeLogo by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }

    // A picked logo that was never saved is deleted when the screen closes, but not when the phone is only rotated.
    val activity = LocalActivity.current
    val pendingDraft by rememberUpdatedState(logoDraft)
    val wasSaved by rememberUpdatedState(saved)
    DisposableEffect(Unit) {
        onDispose {
            val draft = pendingDraft
            if (!wasSaved && draft != null && activity?.isChangingConfigurations != true) container.scope.launch { container.files.discard(listOf(draft)) }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val imported = try {
                container.files.import(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            importing = false
            when {
                imported == null -> submitter.message("That image could not be added")
                imported.type != AttachmentType.IMAGE -> {
                    container.files.discard(listOf(imported))
                    submitter.message("Choose an image for the logo")
                }
                else -> {
                    logoDraft?.let { container.files.discard(listOf(it)) }
                    keepLogo(imported)
                    removeLogo = false
                }
            }
        }
    }

    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val existing = platformId?.let { snapshot.platformById[it] }
    if (platformId != null && existing == null) {
        LedgerScaffold(title = "Edit merchant", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Storefront, "Merchant not found", "It may have been removed. Go back to the merchant list.") }
        }
        return
    }
    val id = platformId ?: newId
    var name by rememberSaveable(id) { mutableStateOf(existing?.name ?: suggestedName.orEmpty()) }
    var website by rememberSaveable(id) { mutableStateOf(existing?.website.orEmpty()) }
    var description by rememberSaveable(id) { mutableStateOf(existing?.description.orEmpty()) }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val trimmed = name.trim()
    val duplicate = trimmed.isNotEmpty() && snapshot.platforms.any { it.id != id && it.name.equals(trimmed, ignoreCase = true) }
    val nameError = when {
        attempted && trimmed.isEmpty() -> "Enter a name"
        duplicate -> "A merchant named “$trimmed” already exists"
        else -> null
    }
    val webError = websiteError(website)
    val allStats = rememberReport(snapshot.expenses.size, engine) { merchantStats(engine) }
    val stats = allStats?.get(id)
    val existingLogo = existing?.logoAttachmentId?.takeIf { !removeLogo }?.let { snapshot.attachmentById[it] }
    val draft = logoDraft
    val logoPath = draft?.let { it.thumbnailPath ?: it.localPath } ?: existingLogo?.let { it.thumbnailPath ?: it.localPath }

    fun save() {
        attempted = true
        if (trimmed.isEmpty() || duplicate || webError != null) return
        val logo = logoDraft
        val platform = PlatformDraft(
            id = id, name = trimmed, website = website.trim().ifEmpty { null }, description = description.trim().ifEmpty { null },
            logo = logo, logoAttachmentId = if (removeLogo) null else existing?.logoAttachmentId,
        )
        submitter.run({
            val result = ledger.records { savePlatform(platform) }
            if (result.isFailure && logo != null) {
                files.discard(listOf(logo))
                keepLogo(null)
            }
            result
        }) {
            saved = true
            if (existing != null || !nav.returnAddedRecord(id)) nav.popBackStack()
        }
    }

    FormScaffold(
        title = if (existing == null) "Add merchant" else "Edit merchant",
        onBack = { nav.popBackStack() },
        context = existing?.let { listOfNotNull(it.name, displayHost(it.website)).joinToString(" · ") } ?: "A seller, website or service provider, such as Amazon.",
        snackbar = submitter.snackbar,
        actions = {
            if (existing != null) {
                IconButton(onClick = { nav.navigate(AuditHistoryRoute(EntityType.PLATFORM, id)) }) {
                    Icon(Icons.Outlined.History, contentDescription = "Change history")
                }
            }
        },
        bottomBar = {
            BottomActionBar {
                PrimaryButton("Save merchant", onClick = ::save, busy = submitter.busy, enabled = !importing, modifier = Modifier.weight(1f))
            }
        },
    ) {
        if (existing?.isArchived == true) {
            InfoBanner("This merchant is archived. Past purchases keep it, but it is hidden when adding expenses.", icon = Icons.Outlined.Archive)
        }
        LedgerTextField(name, { name = it }, "Name", error = nameError, capitalization = KeyboardCapitalization.Words)
        LedgerTextField(
            website, { website = it }, "Website",
            keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None,
            error = webError, supporting = "Optional, e.g. https://www.amazon.in",
        )
        LedgerTextField(description, { description = it }, "Description", singleLine = false, minLines = 3, supporting = "Optional, e.g. Online marketplace")

        SectionHeader("Logo")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    importing -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                    logoPath != null -> AsyncImage(
                        model = container.files.file(logoPath), contentDescription = "Logo of ${trimmed.ifEmpty { "merchant" }}",
                        contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp),
                    )
                    else -> Icon(Icons.Outlined.Storefront, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    when {
                        draft != null -> "${draft.fileName} · ${formatSize(draft.sizeBytes)} · saved with the merchant"
                        existingLogo != null -> existingLogo.fileName
                        else -> "Optional. An image shown next to the merchant’s purchases."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        enabled = !importing,
                    ) {
                        Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(if (logoPath == null) "  Choose logo" else "  Change")
                    }
                    if (logoPath != null) {
                        TextButton(onClick = {
                            logoDraft?.let { d -> scope.launch { container.files.discard(listOf(d)) } }
                            keepLogo(null)
                            removeLogo = existing?.logoAttachmentId != null
                        }) { Text("Remove") }
                    }
                }
            }
        }

        if (existing != null) {
            SectionHeader("Manage")
            Text(
                if (allStats == null) "Counting purchases…"
                else if (stats == null) "No purchases recorded at ${existing.name} yet."
                else "${plural(stats.purchases, "purchase")} · ${stats.paidText(engine.context.currency)} paid",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (existing.isArchived) {
                SecondaryButton(
                    "Restore merchant", icon = Icons.Outlined.Unarchive, modifier = Modifier.fillMaxWidth(),
                    onClick = { submitter.run({ ledger.records { setPlatformArchived(id, false) } }) { submitter.message("${existing.name} restored") } },
                )
            } else {
                SecondaryButton("Archive merchant", icon = Icons.Outlined.Archive, onClick = { confirmArchive = true }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    if (confirmArchive && existing != null) {
        ConfirmDialog(
            title = "Archive ${existing.name}?",
            body = "Past purchases keep this merchant and totals do not change. It is hidden when adding new expenses. You can restore it later.",
            confirmText = "Archive",
            onConfirm = {
                confirmArchive = false
                submitter.run({ ledger.records { setPlatformArchived(id, true) } }) { nav.popBackStack() }
            },
            onDismiss = { confirmArchive = false },
        )
    }
}
