package com.gajjartejas.expenses.feature.purchase

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseLine
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.money.ParseResult
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.currencyOptions
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.ChooseItemRoute
import com.gajjartejas.expenses.navigation.ConfirmExpenseRoute
import com.gajjartejas.expenses.navigation.DraftItemRoute
import com.gajjartejas.expenses.navigation.EditDraftItemRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.ExpenseItemsRoute
import java.time.LocalDate
import kotlinx.coroutines.launch

private const val NEW_MERCHANT = "__new__"

/** 10 · Add expense: amount, currency, date, merchant, funding account and optional description. */
@Composable
fun AddExpenseFormScreen(nav: NavController, vm: AddExpenseViewModel) {
    val engine = rememberEngine()
    val s by vm.state.collectAsStateWithLifecycle()
    var showErrors by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val errors = vm.validateForm(snapshot)
    val source = s.sourceId?.let { snapshot.sourceById[it] }
    val sources = snapshot.sources.filter { it.isUsable }
    val methods = snapshot.methods.filter { !it.isArchived }

    FormScaffold(
        title = "Add expense",
        context = "Step 1 of 3 · what you paid",
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Continue to items",
                    onClick = { showErrors = true; if (errors.isValid) nav.navigate(ExpenseItemsRoute) },
                    modifier = Modifier.weight(1f),
                    icon = Icons.AutoMirrored.Outlined.ArrowForward,
                )
            }
        },
    ) {
        if (sources.isEmpty()) {
            InfoBanner("Add an account first. Every posted payment needs the account that paid.")
        }
        PairedFields {
            AmountField(s.amountText, { t -> vm.update { it.copy(amountText = t) } }, s.currency, "Amount paid", Modifier.weight(1f), error = errors.amount.takeIf { showErrors })
            PickerField("Currency", currencyOptions(s.currency), s.currency, { c -> vm.update { it.copy(currency = c) } }, Modifier.weight(1f))
        }
        DateField("Date", s.localDate, { d -> vm.update { it.copy(date = Iso.date(d)) } })
        val merchantOptions = listOf(Option<String?>(null, "No merchant")) +
            snapshot.platforms.filter { !it.isArchived }.map { Option<String?>(it.id, it.name) } + Option<String?>(NEW_MERCHANT, "New merchant…")
        val merchantSelected = when {
            s.platformId != null -> s.platformId
            s.newMerchantMode -> NEW_MERCHANT
            else -> null
        }
        PickerField("Merchant", merchantOptions, merchantSelected, { id ->
            vm.update {
                if (id == NEW_MERCHANT) it.copy(platformId = null, newMerchantMode = true)
                else it.copy(platformId = id, newPlatformName = "", newMerchantMode = false)
            }
        })
        if (merchantSelected == NEW_MERCHANT) {
            LedgerTextField(s.newPlatformName, { t -> vm.update { it.copy(newPlatformName = t) } }, "New merchant name", capitalization = KeyboardCapitalization.Words)
        }
        LedgerTextField(
            s.title, { t -> vm.update { it.copy(title = t) } }, "Title",
            supporting = "Defaults to the merchant name", error = errors.title.takeIf { showErrors }, capitalization = KeyboardCapitalization.Sentences,
        )
        PickerField(
            "Account",
            sources.map { Option<String?>(it.id, "${it.displayName} · ${it.currency}") },
            s.sourceId,
            { id -> vm.update { d -> d.copy(sourceId = id, methodId = null, currency = if (d.amountText.isBlank()) snapshot.sourceById[id]?.currency ?: d.currency else d.currency) } },
            placeholder = "Choose the account that paid",
            supporting = source?.let { "${it.type.label} · ${it.balanceLabel} ${MoneyFormatter.format(snapshot.balanceOf(it.id), it.currency)}" },
            error = errors.source.takeIf { showErrors },
        )
        if (source != null && source.currency != s.currency) {
            AmountField(
                s.billedAmountText, { t -> vm.update { it.copy(billedAmountText = t) } }, source.currency,
                "Amount billed in ${source.currency}",
                supporting = "The account entry uses the billed amount; the purchase keeps ${MoneyFormatter.format(s.amountMinor() ?: 0, s.currency)}.",
                error = errors.billed.takeIf { showErrors },
            )
        }
        if (source != null) {
            val methodOptions = (if (source.needsPaymentMethod) emptyList() else listOf(Option<String?>(null, "Not recorded"))) +
                methods.sortedBy { it.type == PaymentMethodType.UNKNOWN }.map { Option<String?>(it.id, it.name) }
            PickerField(
                "Paid via",
                methodOptions,
                s.methodId ?: if (source.needsPaymentMethod) com.gajjartejas.expenses.ledger.LedgerSeed.UNKNOWN_METHOD_ID else null,
                { id -> vm.update { it.copy(methodId = id) } },
                supporting = if (source.needsPaymentMethod) "Bank-funded payments record how they were paid. Use Unknown if unsure." else "Optional",
            )
        }
        Text("Status", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChoiceChips(listOf(true, false), setOf(s.posted), { if (it) "Posted" else "Pending" }, { p -> vm.update { it.copy(posted = p) } })
        if (!s.posted) InfoBanner("A pending payment does not change balances or spending until it posts.")
        PickerField(
            "Spending category", categoryOptions(snapshot, includeNone = "Uncategorized"), s.categoryId,
            { id -> vm.update { it.copy(categoryId = id) } },
            supporting = "Split across several categories later from the expense.",
        )
        ClassificationPickers(
            frequency = ExpenseFrequency.valueOf(s.frequency),
            predictability = ExpensePredictability.valueOf(s.predictability),
            necessity = s.necessity?.let(ExpenseNecessity::valueOf),
            onFrequency = { f -> vm.update { it.copy(frequency = f.name) } },
            onPredictability = { p -> vm.update { it.copy(predictability = p.name) } },
            onNecessity = { n -> vm.update { it.copy(necessity = n?.name) } },
            allowUnset = true,
        )
        Text("Subscription", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChoiceChips(listOf<Boolean?>(null, true, false), setOf(s.isSubscription), { when (it) { null -> "Not set"; true -> "Yes"; false -> "No" } }, { v -> vm.update { it.copy(isSubscription = v) } })
        LedgerTextField(s.description, { t -> vm.update { it.copy(description = t) } }, "Description (optional)", singleLine = false, minLines = 2)
    }
}

/** 11 · Expense items: the draft's quantities, prices and total. Items are optional. */
@Composable
fun ExpenseItemsScreen(nav: NavController, vm: AddExpenseViewModel) {
    val engine = rememberEngine()
    val s by vm.state.collectAsStateWithLifecycle()
    var removeIndex by remember { mutableStateOf<Int?>(null) }
    if (engine == null) { Loading(); return }
    val amount = s.amountMinor()
    val itemsTotal = s.itemsTotal()

    LedgerScaffold(
        title = "Expense items",
        context = "Step 2 of 3 · optional. A purchase can be saved without item lines.",
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                SecondaryButton("Add item", onClick = { nav.navigate(ChooseItemRoute) }, modifier = Modifier.weight(1f), icon = Icons.Outlined.Add)
                PrimaryButton("Continue to review", onClick = { nav.navigate(ConfirmExpenseRoute) }, modifier = Modifier.weight(1f))
            }
        },
    ) {
        if (s.lines.isEmpty()) {
            item {
                EmptyState(Icons.Outlined.Inventory2, "No items yet", "Add items to record quantities, unit prices and discounts, or continue without them.")
            }
        } else {
            item {
                RowGroup {
                    s.lines.forEachIndexed { i, line ->
                        if (i > 0) GroupDivider()
                        val total = line.total(s.currency)
                        LedgerRow(
                            title = line.name.ifBlank { "Unnamed item" },
                            subtitle = listOfNotNull(
                                "${line.quantity?.let(LineMath::formatQuantity) ?: "?"} × ${line.unitPrice(s.currency)?.let { MoneyFormatter.format(it, s.currency) } ?: "no price"}",
                                line.discount(s.currency)?.takeIf { it > 0 }?.let { "− ${MoneyFormatter.format(it, s.currency)} discount" },
                                if (line.isNew) "New item" else null,
                            ).joinToString(" · "),
                            icon = Icons.Outlined.Inventory2,
                            amount = total?.let { MoneyFormatter.format(it, s.currency) } ?: "—",
                            amountLabel = "Line total",
                            onClick = { nav.navigate(DraftItemRoute(i)) },
                            trailing = { IconButton(onClick = { removeIndex = i }) { Icon(Icons.Outlined.Delete, contentDescription = "Remove ${line.name}") } },
                        )
                    }
                }
            }
            item { ReconciliationCard(itemsTotal, amount, s.currency, onUseItemsTotal = vm::useItemsTotal) }
        }
    }
    removeIndex?.let { i ->
        ConfirmDialog(
            title = "Remove item?",
            body = "This removes ${s.lines.getOrNull(i)?.name ?: "the item"} from this unsaved purchase only.",
            confirmText = "Remove",
            onConfirm = { vm.removeLine(i); removeIndex = null },
            onDismiss = { removeIndex = null },
        )
    }
}

@Composable
private fun ReconciliationCard(itemsTotal: Long?, amount: Long?, currency: String, onUseItemsTotal: () -> Unit) {
    SummaryCard {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Items total", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                FitText(itemsTotal?.let { MoneyFormatter.format(it, currency) } ?: "Incomplete", MaterialTheme.typography.headlineSmall)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("Amount paid", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                FitText(amount?.let { MoneyFormatter.format(it, currency) } ?: "Not set", MaterialTheme.typography.headlineSmall)
            }
        }
        when {
            itemsTotal == null -> Text("Every item needs a quantity and unit price.", style = MaterialTheme.typography.bodySmall)
            amount == null -> TextButton(onClick = onUseItemsTotal) { Text("Use items total as the amount paid") }
            itemsTotal == amount -> Text("Items reconcile with the amount paid.", style = MaterialTheme.typography.bodySmall)
            else -> {
                Text(
                    "Difference ${MoneyFormatter.format(amount - itemsTotal, currency)}. Reconcile before saving.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onUseItemsTotal) { Text("Use items total (${MoneyFormatter.format(itemsTotal, currency)})") }
            }
        }
    }
}

/** 12 · Choose an item: search the catalog or browse by category; select one or create a new item. */
@Composable
fun ChooseItemScreen(nav: NavController, vm: AddExpenseViewModel?, onSelect: (String) -> Unit, onCreate: () -> Unit, title: String = "Choose an item") {
    val engine = rememberEngine()
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val catalogCategories = remember(snapshot) {
        snapshot.items.flatMap { it.catalogCategoryIds }.distinct().mapNotNull { snapshot.categoryById[it] }.sortedBy { it.name }
    }
    val alreadyAdded = vm?.state?.collectAsStateWithLifecycle()?.value?.lines?.map { it.itemId }?.toSet().orEmpty()
    val items = remember(snapshot, query, category) {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        snapshot.items.filter { !it.isArchived }
            .filter { item -> category == null || item.catalogCategoryIds.any { it in snapshot.withDescendants(category!!) } }
            .filter { item -> val text = "${item.name} ${item.company.orEmpty()} ${item.description.orEmpty()}".lowercase(); words.all { it in text } }
    }
    // The items show at once; in a large ledger their last prices follow.
    val lastPrices = rememberReport(snapshot.expenses.size, snapshot) {
        val latest = HashMap<String, Pair<LocalDate, ExpenseLine>>()
        snapshot.expenses.forEach { e -> e.lines.forEach { line -> if (latest[line.itemId]?.first?.isAfter(e.date) != true) latest[line.itemId] = e.date to line } }
        latest.mapValues { it.value.second }
    }.orEmpty()
    LedgerScaffold(
        title = title,
        context = "Search the catalog by name, or browse a category.",
        onBack = { nav.popBackStack() },
        bottomBar = { BottomActionBar { PrimaryButton("Create item", onClick = onCreate, modifier = Modifier.weight(1f), icon = Icons.Outlined.Add) } },
    ) {
        item {
            LedgerTextField(
                query, { query = it }, "Search items",
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } else Icon(Icons.Outlined.Search, null) },
            )
        }
        if (catalogCategories.isNotEmpty()) {
            item {
                ChoiceChips(listOf<String?>(null) + catalogCategories.map { it.id }, setOf(category), { id -> id?.let { snapshot.categoryName(it) } ?: "All" }, { category = it })
            }
        }
        if (items.isEmpty()) {
            item { EmptyState(Icons.Outlined.Inventory2, if (snapshot.items.isEmpty()) "The catalog is empty" else "No items match", "Create an item to use it in this and future purchases.") }
        } else {
            item {
                LongGroup(items) { item ->
                        val last = lastPrices[item.id]
                        LedgerRow(
                            title = item.name,
                            subtitle = listOfNotNull(item.company, item.category.label, item.catalogCategoryIds.firstOrNull()?.let { snapshot.categoryName(it) }, if (item.id in alreadyAdded) "Already in this purchase" else null).joinToString(" · "),
                            icon = LedgerIcons.category(item.catalogCategoryIds.firstOrNull()?.let { snapshot.categoryById[it]?.icon }),
                            amount = last?.unitPriceMinor?.let { MoneyFormatter.format(it, last.currency ?: "INR") },
                            amountLabel = last?.let { "Last price" },
                            onClick = { onSelect(item.id) },
                        )
                }
            }
        }
    }
}

/** 13 · Item details within the draft: catalog category, type, quantity, price, discount, measurements, photos. */
@Composable
fun DraftItemScreen(nav: NavController, vm: AddExpenseViewModel, index: Int) {
    val engine = rememberEngine()
    val s by vm.state.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf(false) }
    val line = s.lines.getOrNull(index)
    if (engine == null) { Loading(); return }
    if (line == null) { nav.popBackStack(); return }
    val snapshot = engine.snapshot
    LedgerScaffold(
        title = line.name.ifBlank { "Item details" },
        context = listOfNotNull(line.company.ifBlank { null }, if (line.isNew) "New item" else "From the catalog").joinToString(" · "),
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                SecondaryButton("Remove", onClick = { confirmRemove = true }, modifier = Modifier.weight(1f), icon = Icons.Outlined.Delete)
                PrimaryButton("Edit item", onClick = { nav.navigate(EditDraftItemRoute(index)) }, modifier = Modifier.weight(1f), icon = Icons.Outlined.Edit)
            }
        },
    ) {
        item {
            SummaryCard {
                Text("Line total", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                FitText(line.total(s.currency)?.let { MoneyFormatter.format(it, s.currency) } ?: "—", MaterialTheme.typography.displaySmall)
                Text(
                    "${line.quantity?.let(LineMath::formatQuantity) ?: "?"} × ${line.unitPrice(s.currency)?.let { MoneyFormatter.format(it, s.currency) } ?: "no price"}" +
                        (line.discount(s.currency)?.takeIf { it > 0 }?.let { " − ${MoneyFormatter.format(it, s.currency)} discount" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item {
            RowGroup {
                DetailRow("Catalog category", line.catalogCategoryId?.let(snapshot::categoryPath) ?: "None")
                GroupDivider()
                DetailRow("Item type", ItemCategoryType.valueOf(line.itemType).label)
                GroupDivider()
                DetailRow("Necessity", ExpenseNecessity.valueOf(line.necessity).label)
                GroupDivider()
                DetailRow("Frequency", ExpenseFrequency.valueOf(line.frequency).label)
                if (line.weightText.isNotBlank()) { GroupDivider(); DetailRow("Weight", "${line.weightText} ${line.weightUnit?.let { com.gajjartejas.expenses.core.model.MeasurementUnit.valueOf(it).symbol }.orEmpty()}") }
                if (line.sizeText.isNotBlank()) { GroupDivider(); DetailRow("Size", "${line.sizeText} ${line.sizeUnit?.let { com.gajjartejas.expenses.core.model.MeasurementUnit.valueOf(it).symbol }.orEmpty()}") }
                if (line.notes.isNotBlank()) { GroupDivider(); DetailRow("Purchase note", line.notes) }
            }
        }
        item { SectionHeader("Photos") }
        item { PhotoStrip(line.photos, onRemove = null) }
    }
    if (confirmRemove) {
        ConfirmDialog("Remove item?", "This removes ${line.name} from this unsaved purchase only.", "Remove", onConfirm = {
            confirmRemove = false
            vm.removeLine(index)
            nav.popBackStack()
        }, onDismiss = { confirmRemove = false })
    }
}

/** 14 · Edit item within the draft: item fields for a new item plus purchase details for this line. */
@Composable
fun EditDraftItemScreen(nav: NavController, vm: AddExpenseViewModel, index: Int, catalogItemId: String?) {
    val engine = rememberEngine()
    val container = LocalAppContainer.current
    val s by vm.state.collectAsStateWithLifecycle()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val initial = remember(index, catalogItemId) {
        s.lines.getOrNull(index)
            ?: catalogItemId?.let { snapshot.itemById[it] }?.let(DraftLine::fromCatalog)
            ?: DraftLine(itemId = container.newId(), isNew = true)
    }
    var line by rememberSaveable(stateSaver = draftLineSaver) { mutableStateOf(initial) }
    var showErrors by rememberSaveable { mutableStateOf(false) }
    val qtyError = if (line.quantity == null) "Enter a quantity above zero" else null
    val priceError = (MoneyParser.parse(line.unitPriceText, s.currency, allowZero = true) as? ParseResult.Error)?.message
    val discountError = if (line.discountText.isNotBlank() && line.discount(s.currency) == null) "Enter a valid discount" else null
    val total = line.total(s.currency)
    val nameError = if (line.isNew && line.name.isBlank()) "Enter an item name" else null
    val valid = qtyError == null && priceError == null && discountError == null && nameError == null && (total ?: 0) >= 0

    FormScaffold(
        title = if (line.isNew) (if (index >= 0) "Edit item" else "New item") else "Item in this purchase",
        context = if (line.isNew) "Saved to the catalog when the expense is saved." else "Catalog details are edited from the item catalog.",
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                PrimaryButton("Save item", onClick = {
                    showErrors = true
                    if (valid) {
                        vm.upsertLine(index, line)
                        if (!nav.popBackStack(ExpenseItemsRoute, inclusive = false)) nav.popBackStack()
                    }
                }, modifier = Modifier.weight(1f))
            }
        },
    ) {
        SectionHeader("Purchase details")
        PairedFields {
            LedgerTextField(line.quantityText, { line = line.copy(quantityText = it.filter { c -> c.isDigit() || c == '.' }) }, "Quantity", Modifier.weight(1f), keyboardType = KeyboardType.Decimal, error = qtyError.takeIf { showErrors })
            AmountField(line.unitPriceText, { line = line.copy(unitPriceText = it) }, s.currency, "Unit price", Modifier.weight(1f), error = priceError.takeIf { showErrors })
        }
        PairedFields {
            AmountField(line.discountText, { line = line.copy(discountText = it) }, s.currency, "Discount", Modifier.weight(1f), error = discountError.takeIf { showErrors })
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text("Line total", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(total?.let { MoneyFormatter.format(it, s.currency) } ?: "—", style = MaterialTheme.typography.titleMedium)
            }
        }
        if (total != null && total < 0) ErrorBanner("The discount is larger than the line.")
        LedgerTextField(line.notes, { line = line.copy(notes = it) }, "Note for this purchase (optional)")
        SectionHeader("Item")
        if (line.isNew) {
            ItemFields(line, { line = it }, snapshot, nameError = nameError.takeIf { showErrors })
        } else {
            RowGroup {
                DetailRow("Name", line.name)
                GroupDivider()
                DetailRow("Brand", line.company.ifBlank { "—" })
                GroupDivider()
                DetailRow("Item type", ItemCategoryType.valueOf(line.itemType).label)
                GroupDivider()
                DetailRow("Catalog category", line.catalogCategoryId?.let(snapshot::categoryPath) ?: "None")
            }
        }
    }
}

/** 15 · Confirm expense: merchant, account and itemized total. Save commits everything together. */
@Composable
fun ConfirmExpenseScreen(nav: NavController, vm: AddExpenseViewModel) {
    val engine = rememberEngine()
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val s by vm.state.collectAsStateWithLifecycle()
    val submitter = rememberSubmitter()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { runCatching { container.files.import(uri) }.onSuccess(vm::addReceipt).onFailure { submitter.message("That file could not be added") } }
    }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val source = s.sourceId?.let { snapshot.sourceById[it] }
    val amount = s.amountMinor()
    val itemsTotal = s.itemsTotal()
    val reconciles = s.lines.isEmpty() || (itemsTotal != null && itemsTotal == amount)
    val errors = vm.validateForm(snapshot)
    val method = (s.methodId ?: if (source?.needsPaymentMethod == true) com.gajjartejas.expenses.ledger.LedgerSeed.UNKNOWN_METHOD_ID else null)?.let { snapshot.methodById[it] }

    LedgerScaffold(
        title = "Confirm expense",
        context = "Step 3 of 3 · nothing is saved until you confirm.",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Save expense",
                    enabled = reconciles && errors.isValid,
                    busy = submitter.busy,
                    onClick = {
                        vm.save(snapshot, { block, onSuccess -> submitter.run(block, onSuccess) }) { expenseId ->
                            nav.navigate(ExpenseDetailsRoute(expenseId)) { popUpTo<AddExpenseGraph> { inclusive = true } }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        item {
            SummaryCard {
                Text(s.title.ifBlank { vm.merchantName(snapshot) ?: "Expense" }, style = MaterialTheme.typography.titleMedium)
                Text("Amount paid", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                FitText(amount?.let { MoneyFormatter.format(it, s.currency) } ?: "—", MaterialTheme.typography.displaySmall)
                if (source != null && source.currency != s.currency) {
                    Text("Billed ${MoneyParser.parseOrNull(s.billedAmountText, source.currency)?.let { MoneyFormatter.format(it, source.currency) } ?: "—"} to ${source.name}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (!errors.isValid) item { ErrorBanner(listOfNotNull(errors.amount, errors.title, errors.source, errors.billed).joinToString(". ")) }
        item {
            RowGroup {
                DetailRow("Merchant", vm.merchantName(snapshot) ?: "None")
                GroupDivider()
                DetailRow("Account", source?.displayName ?: "Not chosen")
                GroupDivider()
                DetailRow("Paid via", method?.name ?: "Not recorded")
                GroupDivider()
                DetailRow("Date", LedgerDates.day(s.localDate))
                GroupDivider()
                DetailRow("Status", if (s.posted) "Posted" else "Pending")
                GroupDivider()
                DetailRow("Category", s.categoryId?.let(snapshot::categoryPath) ?: "Uncategorized")
                GroupDivider()
                DetailRow("Necessity", s.necessity?.let { ExpenseNecessity.valueOf(it).label } ?: "Not set")
                GroupDivider()
                DetailRow("Subscription", when (s.isSubscription) { null -> "Not set"; true -> "Yes"; false -> "No" })
            }
        }
        item { SectionHeader("Items", action = { TextButton(onClick = { nav.popBackStack(ExpenseItemsRoute, inclusive = false) }) { Text("Edit") } }) }
        if (s.lines.isEmpty()) {
            item { InfoBanner("No item lines. The purchase is saved with its amount only.") }
        } else {
            item {
                RowGroup {
                    s.lines.forEachIndexed { i, line ->
                        if (i > 0) GroupDivider()
                        LedgerRow(
                            title = line.name,
                            subtitle = "${line.quantity?.let(LineMath::formatQuantity)} × ${line.unitPrice(s.currency)?.let { MoneyFormatter.format(it, s.currency) }}" +
                                (line.discount(s.currency)?.takeIf { it > 0 }?.let { " − ${MoneyFormatter.format(it, s.currency)}" } ?: ""),
                            amount = line.total(s.currency)?.let { MoneyFormatter.format(it, s.currency) } ?: "—",
                        )
                    }
                }
            }
            item { ReconciliationCard(itemsTotal, amount, s.currency, onUseItemsTotal = vm::useItemsTotal) }
        }
        item { SectionHeader("Receipts") }
        if (s.receipts.isNotEmpty()) {
            item {
                RowGroup {
                    s.receipts.forEachIndexed { i, r ->
                        if (i > 0) GroupDivider()
                        LedgerRow(
                            title = r.fileName, subtitle = "${com.gajjartejas.expenses.core.model.AttachmentType.valueOf(r.type).label} · ${r.sizeBytes / 1024} KB",
                            icon = Icons.Outlined.AttachFile,
                            trailing = { IconButton(onClick = { vm.removeReceipt(r.id) }) { Icon(Icons.Outlined.Close, "Remove ${r.fileName}") } },
                        )
                    }
                }
            }
        }
        item {
            SecondaryButton("Add receipt", onClick = { picker.launch(arrayOf("image/*", "application/pdf")) }, icon = Icons.Outlined.AttachFile)
        }
    }
}

private val draftLineJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

val draftLineSaver = androidx.compose.runtime.saveable.Saver<DraftLine, String>(
    save = { draftLineJson.encodeToString(DraftLine.serializer(), it) },
    restore = { draftLineJson.decodeFromString(DraftLine.serializer(), it) },
)
