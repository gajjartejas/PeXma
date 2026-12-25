package com.gajjartejas.expenses.feature.purchase

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.MeasurementUnit
import com.gajjartejas.expenses.core.model.enumOrNull
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.ledger.ItemDraft
import com.gajjartejas.expenses.navigation.CatalogItemRoute
import com.gajjartejas.expenses.navigation.EditCatalogItemRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute

/** The item catalog from More, reusing 12 for browsing. */
@Composable
fun ItemCatalogScreen(nav: NavController) {
    ChooseItemScreen(
        nav = nav, vm = null, title = "Item catalog",
        onSelect = { nav.navigate(CatalogItemRoute(it)) },
        onCreate = { nav.navigate(EditCatalogItemRoute()) },
    )
}

/** 13 in catalog mode: an item's details and where it was bought. */
@Composable
fun CatalogItemScreen(nav: NavController, itemId: String) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    var confirmArchive by remember { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val item = snapshot.itemById[itemId]
    if (item == null) {
        LedgerScaffold("Item", onBack = { nav.popBackStack() }) { item { EmptyState(Icons.Outlined.Inventory2, "Item not found", "It may have been removed.") } }
        return
    }
    val purchases = rememberReport(snapshot.expenses.size, snapshot, itemId) {
        snapshot.expenses.flatMap { e -> e.lines.filter { it.itemId == itemId }.map { e to it } }.sortedByDescending { it.first.date }
    } ?: run { Loading(); return }
    LedgerScaffold(
        title = item.name,
        context = listOfNotNull(item.company, item.category.label).joinToString(" · "),
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        actions = { IconButton(onClick = { nav.navigate(EditCatalogItemRoute(itemId)) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit item") } },
    ) {
        if (item.isArchived) item { InfoBanner("Archived: hidden when choosing items. Past purchases keep it.") }
        purchases.firstOrNull()?.let { (expense, line) ->
            item {
                SummaryCard {
                    Text("Last unit price", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                    FitText(line.unitPriceMinor?.let { MoneyFormatter.format(it, line.currency ?: "INR") } ?: "—", MaterialTheme.typography.displaySmall)
                    Text("Bought ${purchases.size} time${if (purchases.size == 1) "" else "s"} · last on ${LedgerDates.day(expense.date)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item {
            RowGroup {
                DetailRow("Catalog category", item.catalogCategoryIds.joinToString { snapshot.categoryPath(it) }.ifEmpty { "None" })
                GroupDivider()
                DetailRow("Item type", item.category.label + if (item.isVirtual) " (virtual)" else "")
                GroupDivider()
                DetailRow("Default quantity", LineMath.formatQuantity(item.quantity))
                GroupDivider()
                DetailRow("Necessity", item.classification.necessity.label)
                GroupDivider()
                DetailRow("Frequency", item.classification.frequency.label)
                GroupDivider()
                DetailRow("Predictability", item.classification.predictability.label)
                item.weight?.let { GroupDivider(); DetailRow("Weight", "${LineMath.formatQuantity(it)} ${item.weightUnit?.symbol.orEmpty()}") }
                item.size?.let { GroupDivider(); DetailRow("Size", "${LineMath.formatQuantity(it)} ${item.sizeUnit?.symbol.orEmpty()}") }
                item.validUntil?.let { GroupDivider(); DetailRow("Valid until", LedgerDates.day(it)) }
                if (!item.description.isNullOrBlank()) { GroupDivider(); DetailRow("Notes", item.description) }
            }
        }
        item { SectionHeader("Photos") }
        item {
            val photos = item.attachmentIds.mapNotNull { snapshot.attachmentById[it] }.map {
                SavedAttachment(it.id, it.fileName, it.localPath, it.mimeType, it.type.name, it.sizeBytes, it.checksum, it.thumbnailPath)
            }
            PhotoStrip(photos, onRemove = null)
        }
        item { SectionHeader("Purchases") }
        if (purchases.isEmpty()) item { InfoBanner("Not bought yet.") }
        else item {
            LongGroup(purchases) { (expense, line) ->
                LedgerRow(
                    title = expense.title,
                    subtitle = "${LedgerDates.day(expense.date)} · ${LineMath.formatQuantity(line.quantity)} × ${line.unitPriceMinor?.let { MoneyFormatter.format(it, line.currency ?: "INR") } ?: "—"}",
                    amount = line.lineTotalMinor?.let { MoneyFormatter.format(it, line.currency ?: "INR") },
                    onClick = { nav.navigate(ExpenseDetailsRoute(expense.id)) },
                )
            }
        }
        item {
            com.gajjartejas.expenses.core.ui.components.SecondaryButton(
                if (item.isArchived) "Restore item" else "Archive item",
                onClick = { if (item.isArchived) submitter.run({ ledger.records { setItemArchived(itemId, false) } }) else confirmArchive = true },
                icon = if (item.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
            )
        }
    }
    if (confirmArchive) {
        ConfirmDialog("Archive item?", "It stays on past purchases but is hidden when choosing items.", "Archive", onConfirm = {
            confirmArchive = false
            submitter.run({ ledger.records { setItemArchived(itemId, true) } })
        }, onDismiss = { confirmArchive = false })
    }
}

/** 14 in catalog mode: create or edit an item outside a purchase. */
@Composable
fun EditCatalogItemScreen(nav: NavController, itemId: String?) {
    val engine = rememberEngine()
    val container = LocalAppContainer.current
    val submitter = rememberSubmitter()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val existing = itemId?.let { snapshot.itemById[it] }
    val initial = remember(itemId) { existing?.let(DraftLine::fromCatalog)?.copy(isNew = true) ?: DraftLine(itemId = container.newId(), isNew = true) }
    var line by rememberSaveable(stateSaver = draftLineSaver) { mutableStateOf(initial) }
    var showErrors by rememberSaveable { mutableStateOf(false) }
    val nameError = if (line.name.isBlank()) "Enter an item name" else null
    FormScaffold(
        title = if (existing == null) "New item" else "Edit item",
        context = "Items are reused across purchases. Prices are set on each purchase.",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton("Save item", busy = submitter.busy, modifier = Modifier.weight(1f), onClick = {
                    showErrors = true
                    if (nameError == null) {
                        val draft = ItemDraft(
                            id = line.itemId, name = line.name, company = line.company.ifBlank { null },
                            category = ItemCategoryType.valueOf(line.itemType), catalogCategoryIds = listOfNotNull(line.catalogCategoryId),
                            classification = line.classification(), quantity = existing?.quantity ?: 1.0,
                            weight = line.weightText.toDoubleOrNull(), weightUnit = enumOrNull<MeasurementUnit>(line.weightUnit).takeIf { line.weightText.isNotBlank() },
                            size = line.sizeText.toDoubleOrNull(), sizeUnit = enumOrNull<MeasurementUnit>(line.sizeUnit).takeIf { line.sizeText.isNotBlank() },
                            description = line.description.ifBlank { null }, validUntil = existing?.validUntil,
                            attachments = line.photos.filter { p -> existing?.attachmentIds?.contains(p.id) != true }.map { it.toDraft() },
                            icon = IconDraft(line.icon),
                        )
                        submitter.run({ ledger.records { saveItem(draft) } }) { nav.popBackStack() }
                    }
                })
            }
        },
    ) {
        ItemFields(nav, line, { line = it }, nameError = nameError.takeIf { showErrors })
    }
}
