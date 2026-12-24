package com.gajjartejas.expenses.feature.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.Expense
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.Allocation
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.SummaryFigure
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.today
import com.gajjartejas.expenses.ledger.CorrectionDraft
import com.gajjartejas.expenses.ledger.ExpenseEdit
import com.gajjartejas.expenses.ledger.NewPlatform
import com.gajjartejas.expenses.navigation.ArchiveExpenseRoute
import com.gajjartejas.expenses.navigation.CorrectPaymentRoute
import com.gajjartejas.expenses.navigation.SplitCategoriesRoute
import com.gajjartejas.expenses.reporting.SpendingEngine
import kotlin.math.abs

private const val NO_MERCHANT = "__none__"
private const val NEW_MERCHANT = "__new__"

/** Expense categories offered in pickers, plus any already chosen even if archived since. */
private fun LedgerSnapshot.expenseCategoryIds(keep: Collection<String>): List<String> =
    categories.filter { (it.type == CategoryType.EXPENSE && !it.isArchived) || it.id in keep }
        .map { it.id }.sortedBy { categoryPath(it).lowercase() }

private fun LedgerSnapshot.purchaseOf(expense: Expense): LedgerEvent? =
    eventsByExpense[expense.id].orEmpty().filter { it.type == TransactionType.PURCHASE }
        .sortedByDescending { it.isLive }.firstOrNull()

// -------------------------------------------------------------------------------------------------
// 17 · Edit expense

/** 17 · Edit expense: descriptive fields; amount changes go through Correct payment, shares through Split categories. */
@Composable
fun EditExpenseScreen(nav: NavController, expenseId: String) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val expense = engine.snapshot.expenseById[expenseId]
    if (expense == null) { MissingRecord(nav, "Edit expense", "This expense no longer exists."); return }
    EditExpenseForm(nav, engine, expense)
}

@Composable
private fun EditExpenseForm(nav: NavController, engine: SpendingEngine, expense: Expense) {
    val submitter = rememberSubmitter()
    val snapshot = engine.snapshot
    val newPlatformId = rememberStableId("platform")
    var title by rememberSaveable { mutableStateOf(expense.title) }
    var merchant by rememberSaveable { mutableStateOf(expense.platformId ?: NO_MERCHANT) }
    var newMerchant by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(expense.date) }
    var categories by rememberSaveable { mutableStateOf(expense.categoryIds) }
    var classified by rememberSaveable { mutableStateOf(expense.classification != null) }
    var frequency by rememberSaveable { mutableStateOf(expense.classification?.frequency ?: ExpenseFrequency.ONE_TIME) }
    var predictability by rememberSaveable { mutableStateOf(expense.classification?.predictability ?: ExpensePredictability.PLANNED) }
    var necessity by rememberSaveable { mutableStateOf(expense.classification?.necessity ?: ExpenseNecessity.IMPORTANT) }
    var subscription by rememberSaveable { mutableStateOf(expense.isSubscription) }
    var notes by rememberSaveable { mutableStateOf(expense.description ?: "") }
    var status by rememberSaveable { mutableStateOf(expense.status) }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val purchase = remember(engine, expense.id) { snapshot.purchaseOf(expense) }
    val merchantOptions = remember(snapshot) {
        listOf(Option(NO_MERCHANT, "No merchant")) +
            snapshot.platforms.filter { !it.isArchived || it.id == expense.platformId }.sortedBy { it.name.lowercase() }.map { Option(it.id, it.name) } +
            Option(NEW_MERCHANT, "New merchant…")
    }
    val categoryIds = remember(snapshot, expense.id) { snapshot.expenseCategoryIds(expense.categoryIds) }
    val titleError = if (attempted && title.isBlank()) "Enter a title" else null
    val merchantError = if (attempted && merchant == NEW_MERCHANT && newMerchant.isBlank()) "Enter a merchant name" else null
    val categoriesChanged = categories.toSet() != expense.categoryIds.toSet()

    FormScaffold(
        title = "Edit expense",
        onBack = { nav.popBackStack() },
        context = "Amounts change through Correct payment",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Save changes",
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        if (title.isBlank() || (merchant == NEW_MERCHANT && newMerchant.isBlank())) return@PrimaryButton
                        val edit = ExpenseEdit(
                            expenseId = expense.id,
                            title = title.trim(),
                            date = date,
                            platformId = merchant.takeIf { it != NO_MERCHANT && it != NEW_MERCHANT },
                            newPlatform = if (merchant == NEW_MERCHANT) NewPlatform(newPlatformId, newMerchant.trim()) else null,
                            categoryIds = categories,
                            classification = if (classified) Classification(frequency, predictability, necessity) else null,
                            isSubscription = subscription,
                            description = notes.trim().ifEmpty { null },
                            status = status,
                        )
                        submitter.run({ ledger.records { editExpense(edit) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        LedgerTextField(title, { title = it }, "Title", error = titleError)
        PickerField("Merchant", merchantOptions, merchant, { merchant = it })
        if (merchant == NEW_MERCHANT) {
            LedgerTextField(newMerchant, { newMerchant = it }, "New merchant name", error = merchantError, supporting = "Saved to your merchants")
        }
        PairedFields {
            DateField("Date", date, { date = it }, Modifier.weight(1f))
            PickerField("Status", ExpenseStatus.entries.map { Option(it, it.label) }, status, { status = it }, Modifier.weight(1f))
        }

        SectionHeader("Categories")
        ChoiceChips(
            options = categoryIds,
            selected = categories.toSet(),
            label = { snapshot.categoryPath(it) },
            onToggle = { id -> categories = if (id in categories) categories - id else categories + id },
        )
        Text(
            when {
                categories.isEmpty() -> "Uncategorized. The purchase still counts once in overall spending."
                categories.size == 1 -> "The whole purchase amount moves to ${snapshot.categoryName(categories.first())}."
                categoriesChanged -> "With several categories the money keeps its current split. Use Split categories to set each share."
                else -> "Split across ${categories.size} categories. Use Split categories to change the shares."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionHeader("Classification")
        ChoiceChips(listOf(true, false), setOf(classified), { if (it) "Classified" else "Unclassified" }, { classified = it })
        if (classified) {
            PairedFields {
                PickerField("Frequency", ExpenseFrequency.entries.map { Option(it, it.label) }, frequency, { frequency = it }, Modifier.weight(1f))
                PickerField("Predictability", ExpensePredictability.entries.map { Option(it, it.label) }, predictability, { predictability = it }, Modifier.weight(1f))
            }
            PickerField(
                "Necessity", ExpenseNecessity.entries.map { Option(it, it.label) }, necessity, { necessity = it },
                supporting = if (necessity.isNeed) "Shows under Needs" else "Shows under Wants",
            )
        } else {
            Text(
                "Unclassified expenses show under All only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionHeader("Subscription")
        ChoiceChips(
            options = listOf<Boolean?>(true, false, null),
            selected = setOf(subscription),
            label = { when (it) { true -> "Yes"; false -> "No"; null -> "Not set" } },
            onToggle = { subscription = it },
        )
        LedgerTextField(notes, { notes = it }, "Notes", singleLine = false, minLines = 3)

        SectionHeader("Payment and record")
        if (purchase == null) {
            InfoBanner("This expense has no payment yet, so its amount and category shares cannot be changed here.", icon = Icons.Outlined.Info)
        }
        ActionGroup(
            buildList {
                if (purchase != null && purchase.isPosted) {
                    add(ScreenAction("Correct payment", Icons.Outlined.EditNote, "Records a linked, audited correction") { nav.navigate(CorrectPaymentRoute(purchase.id)) })
                }
                if (purchase != null) {
                    add(ScreenAction("Split categories", Icons.AutoMirrored.Outlined.CallSplit, "Give each category a monetary share") { nav.navigate(SplitCategoriesRoute(purchase.id)) })
                }
                if (!expense.isArchived) {
                    add(ScreenAction("Archive expense", Icons.Outlined.Archive, "Hide from browsing; totals stay the same") { nav.navigate(ArchiveExpenseRoute(expense.id)) })
                }
            },
        )
    }
}

// -------------------------------------------------------------------------------------------------
// 18 · Split categories

private data class ShareRow(val key: Int, val categoryId: String?, val amount: String)

private val ShareRowsSaver = listSaver<List<ShareRow>, String>(
    save = { rows -> rows.flatMap { listOf(it.key.toString(), it.categoryId.orEmpty(), it.amount) } },
    restore = { flat -> flat.chunked(3).map { ShareRow(it[0].toInt(), it[1].ifEmpty { null }, it[2]) } },
)

/** 18 · Split categories: a monetary share per category that must equal the purchase amount. */
@Composable
fun SplitCategoriesScreen(nav: NavController, transactionId: String) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val purchase = engine.snapshot.eventById[transactionId]?.takeIf { it.type == TransactionType.PURCHASE }
    if (purchase == null) { MissingRecord(nav, "Split categories", "This purchase no longer exists."); return }
    SplitCategoriesForm(nav, engine, purchase)
}

@Composable
private fun SplitCategoriesForm(nav: NavController, engine: SpendingEngine, purchase: LedgerEvent) {
    val submitter = rememberSubmitter()
    val snapshot = engine.snapshot
    val currency = purchase.currency
    val zone = engine.context.zone
    var rows by rememberSaveable(stateSaver = ShareRowsSaver) {
        val base = purchase.allocations.filter { it.currency == currency }
        mutableStateOf(
            if (base.isNotEmpty()) base.mapIndexed { i, s -> ShareRow(i, s.categoryId, MoneyFormatter.toInput(s.amountMinor, currency)) }
            else listOf(
                ShareRow(
                    0,
                    snapshot.effectiveExpense(purchase)?.categoryIds?.firstOrNull() ?: purchase.categoryLabels.firstOrNull(),
                    MoneyFormatter.toInput(purchase.amountMinor, currency),
                ),
            ),
        )
    }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val categoryIds = remember(snapshot) { snapshot.expenseCategoryIds(rows.mapNotNull { it.categoryId }) }
    val parsed = rows.map { parseAmount(it.amount, currency) }
    val sum = parsed.sumOf { it.first ?: 0L }
    val remaining = purchase.amountMinor - sum
    val duplicates = rows.mapNotNull { it.categoryId }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    val shares: List<Pair<String, Long>>? = rows.zip(parsed).map { (row, p) ->
        val amount = p.first
        if (row.categoryId == null || amount == null || amount <= 0) return@map null
        row.categoryId to amount
    }.let { list -> if (list.any { it == null }) null else list.filterNotNull() }
    val valid = shares != null && duplicates.isEmpty() && remaining == 0L
    val cashbacks = remember(engine, purchase) {
        snapshot.linksTo[purchase.id].orEmpty().filter { it.type == RelationshipType.CASHBACK_FOR }
            .mapNotNull { snapshot.eventById[it.sourceId] }.filter { it.isPosted }.sortedBy { it.effectiveInstant }
    }

    fun update(index: Int, transform: (ShareRow) -> ShareRow) { rows = rows.mapIndexed { i, r -> if (i == index) transform(r) else r } }

    FormScaffold(
        title = "Split categories",
        onBack = { nav.popBackStack() },
        context = "${snapshot.purchaseTitle(purchase)} · ${LedgerDates.day(localDay(purchase, zone))}",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Save split",
                    enabled = valid,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        val split = shares?.takeIf { valid } ?: return@PrimaryButton
                        submitter.run({ ledger.write { splitCategories(purchase.id, split) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        val colors = LedgerTheme.colors
        SummaryCard {
            Text("Purchase amount", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
            FitText(MoneyFormatter.format(purchase.amountMinor, currency), MaterialTheme.typography.displaySmall)
            SummaryPair(
                "Shares total" to MoneyFormatter.format(sum, currency),
                (if (remaining >= 0) "Remaining" else "Over by") to MoneyFormatter.format(abs(remaining), currency),
            )
        }

        SectionHeader("Shares")
        rows.forEachIndexed { index, row ->
            val error = parsed[index].second?.takeIf { attempted || row.amount.isNotBlank() }
            // The category has the whole width, so a long name such as "Household shopping › Electronics" stays readable.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PickerField(
                    "Category",
                    categoryIds.map { Option(it, snapshot.categoryPath(it)) },
                    row.categoryId,
                    { id -> update(index) { it.copy(categoryId = id) } },
                    placeholder = "Choose",
                    error = when {
                        row.categoryId != null && row.categoryId in duplicates -> "Used twice"
                        row.categoryId == null && attempted -> "Choose a category"
                        else -> null
                    },
                )
                Row(verticalAlignment = Alignment.Top) {
                    AmountField(
                        row.amount, { text -> update(index) { it.copy(amount = text) } }, currency, "Amount",
                        Modifier.weight(1f), error = error,
                    )
                    IconButton(onClick = { rows = rows.filterIndexed { i, _ -> i != index } }, enabled = rows.size > 1, modifier = Modifier.padding(start = 4.dp, top = 12.dp)) {
                        Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = "Remove share ${index + 1}")
                    }
                }
            }
        }
        TextButton(
            onClick = {
                val key = (rows.maxOfOrNull { it.key } ?: -1) + 1
                val left = purchase.amountMinor - sum
                rows = rows + ShareRow(key, null, if (left > 0) MoneyFormatter.toInput(left, currency) else "")
            },
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Add category")
        }
        if (remaining != 0L && shares != null) {
            ErrorBanner(
                if (remaining > 0) "Assign ${MoneyFormatter.format(remaining, currency)} more. Shares must equal the purchase amount."
                else "Shares are ${MoneyFormatter.format(-remaining, currency)} over the purchase amount.",
            )
        }

        if (cashbacks.isNotEmpty()) {
            SectionHeader("Linked cashback")
            RowGroup {
                cashbacks.forEachIndexed { i, cashback ->
                    if (i > 0) GroupDivider()
                    val split = when {
                        cashback.currency != currency -> "In ${cashback.currency}: takes no category shares"
                        shares == null || !valid -> "Enter shares that total the purchase amount to preview"
                        else -> Allocation.largestRemainder(cashback.amountMinor, shares.sortedBy { it.first })
                            .filter { it.second > 0 }
                            .joinToString(" · ") { (category, amount) ->
                                "${snapshot.categoryName(category)} ${MoneyFormatter.format(-amount, cashback.currency)}"
                            }
                    }
                    LedgerRow(
                        title = "Cashback ${MoneyFormatter.format(cashback.money, SignStyle.ALWAYS)}",
                        subtitle = "${LedgerDates.day(localDay(cashback, zone))} · $split",
                        icon = Icons.Outlined.Redeem,
                        iconContainer = LedgerTheme.colors.creditContainer,
                        iconTint = LedgerTheme.colors.credit,
                    )
                }
            }
        }
        InfoBanner("Saving also re-divides linked cashback, refunds and corrections in the same proportions.", icon = Icons.Outlined.Info)
    }
}

// -------------------------------------------------------------------------------------------------
// 19 · Correct payment

/** 19 · Correct payment: a linked correction for the difference, keeping the original posting. */
@Composable
fun CorrectPaymentScreen(nav: NavController, transactionId: String) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val today = today()
    val txId = rememberStableId()
    val entryId = rememberStableId("entry")
    val linkId = rememberStableId("link")
    var amountText by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(today) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val purchase = snapshot.eventById[transactionId]?.takeIf { it.type == TransactionType.PURCHASE }
    if (purchase == null) { MissingRecord(nav, "Correct payment", "This purchase no longer exists."); return }
    val zone = engine.context.zone
    val currency = purchase.currency
    val current = snapshot.currentPaid(purchase)
    val corrections = snapshot.corrections(purchase)
    val entry = purchase.entries.firstOrNull()
    val blocked = when {
        !purchase.isPosted -> "Only a posted payment can be corrected. A pending payment can be cancelled or posted from its transaction details."
        entry == null -> "This purchase has no account entry to correct."
        entry.currency != currency -> "Corrections are only supported when the account currency matches the purchase."
        else -> null
    }
    val (corrected, parseError) = parseAmount(amountText, currency)
    val amountError = parseError ?: if (corrected == current) "Matches the current amount" else null
    val reasonError = if (attempted && reason.isBlank()) "Enter a reason" else null

    FormScaffold(
        title = "Correct payment",
        onBack = { nav.popBackStack() },
        context = "${snapshot.purchaseTitle(purchase)} · posted ${LedgerDates.day(localDay(purchase, zone))}",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Record correction",
                    enabled = blocked == null,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        if (blocked != null || corrected == null || amountError != null || reason.isBlank()) return@PrimaryButton
                        val draft = CorrectionDraft(
                            transactionId = txId, entryId = entryId, linkId = linkId, purchaseId = purchase.id,
                            correctedAmountMinor = corrected, reason = reason.trim(),
                            postedInstant = LedgerDates.instantFor(date, settings.zone, container.clock.now()),
                        )
                        submitter.run({ ledger.write { correctPayment(draft) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        PurchaseSummaryCard(engine, purchase, label = "Current amount paid", amountMinor = current) {
            if (current != purchase.amountMinor) {
                SummaryFigure("Original posting", MoneyFormatter.format(purchase.money), Modifier.padding(top = 4.dp))
            }
        }
        blocked?.let { ErrorBanner(it) }
        if (corrections.isNotEmpty()) {
            Column {
                SectionHeader("Earlier corrections")
                RowGroup {
                    corrections.forEachIndexed { i, c ->
                        if (i > 0) GroupDivider()
                        val note = snapshot.linksFrom[c.id].orEmpty().firstOrNull { it.type == RelationshipType.ADJUSTMENT_OF }?.description
                        EventRow(engine, c, zone, subtitlePrefix = note)
                    }
                }
            }
        }
        if (blocked == null) {
            SectionHeader("Correction")
            AmountField(
                amountText, { amountText = it }, currency, "Corrected amount",
                supporting = "Currently ${MoneyFormatter.format(current, currency)}",
                error = amountError?.takeIf { attempted || amountText.isNotBlank() },
            )
            LedgerTextField(reason, { reason = it }, "Reason", error = reasonError, supporting = "Kept with the correction and in audit history")
            DateField("Correction date", date, { date = it })
            if (corrected != null && corrected != current) {
                val delta = corrected - current
                val magnitude = MoneyFormatter.format(abs(delta), currency)
                val kind = if (delta < 0) "credit" else "debit"
                SectionHeader("Review")
                RowGroup {
                    DetailRow("Current amount paid", MoneyFormatter.format(current, currency))
                    GroupDivider()
                    DetailRow("Corrected amount", MoneyFormatter.format(corrected, currency))
                    GroupDivider()
                    DetailRow("Difference", MoneyFormatter.format(delta, currency, SignStyle.ALWAYS))
                    GroupDivider()
                    DetailRow("Correction entry", "${if (delta < 0) EntryDirection.CREDIT.label else EntryDirection.DEBIT.label} of $magnitude")
                }
                InfoBanner(
                    "Creates a linked $magnitude $kind correction; the original ${MoneyFormatter.format(purchase.money)} posting is kept and the change is audited. " +
                        "Spending in ${LedgerDates.month(date)} changes by ${MoneyFormatter.format(delta, currency, SignStyle.ALWAYS)}.",
                    icon = Icons.Outlined.Info,
                )
            }
        }
    }
}
