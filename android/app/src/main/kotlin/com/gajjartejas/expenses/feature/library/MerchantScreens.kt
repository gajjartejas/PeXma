package com.gajjartejas.expenses.feature.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.RecordIcon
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
import com.gajjartejas.expenses.feature.common.IconChoice
import com.gajjartejas.expenses.feature.common.IconField
import com.gajjartejas.expenses.feature.common.RecordBadge
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.returnAddedRecord
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.reporting.SpendingEngine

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
                            leading = { RecordBadge(platform.icon, Icons.Outlined.Storefront, snapshot) },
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

/** 51 · Edit merchant: name, icon, website and description, plus archive or restore. */
@Composable
fun EditMerchantScreen(nav: NavController, platformId: String?, suggestedName: String? = null) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    val newId = rememberStableId()
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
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
    var icon by rememberSaveable(id, stateSaver = IconChoice.Saver) { mutableStateOf(IconChoice(existing?.icon ?: RecordIcon.NONE)) }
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

    fun save() {
        attempted = true
        if (trimmed.isEmpty() || duplicate || webError != null) return
        val platform = PlatformDraft(
            id = id, name = trimmed, website = website.trim().ifEmpty { null }, description = description.trim().ifEmpty { null }, icon = icon.toDraft(),
        )
        submitter.run({ ledger.records { savePlatform(platform) } }) { if (existing != null || !nav.returnAddedRecord(id)) nav.popBackStack() }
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
                PrimaryButton("Save merchant", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        if (existing?.isArchived == true) {
            InfoBanner("This merchant is archived. Past purchases keep it, but it is hidden when adding expenses.", icon = Icons.Outlined.Archive)
        }
        LedgerTextField(name, { name = it }, "Name", error = nameError, capitalization = KeyboardCapitalization.Words)
        IconField(nav, trimmed.ifEmpty { "Merchant" }, icon, { icon = it }, Icons.Outlined.Storefront)
        LedgerTextField(
            website, { website = it }, "Website",
            keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None,
            error = webError, supporting = "Optional, e.g. https://www.amazon.in",
        )
        LedgerTextField(description, { description = it }, "Description", singleLine = false, minLines = 3, supporting = "Optional, e.g. Online marketplace")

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
