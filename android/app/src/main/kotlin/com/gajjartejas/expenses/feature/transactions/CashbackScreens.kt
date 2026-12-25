package com.gajjartejas.expenses.feature.transactions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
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
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.SummaryFigure
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.accounts.usableSources
import com.gajjartejas.expenses.feature.common.Choice
import com.gajjartejas.expenses.feature.common.ChooseField
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.today
import com.gajjartejas.expenses.ledger.CashbackDraft
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.ReversalDraft
import com.gajjartejas.expenses.navigation.RecordCashbackRoute
import com.gajjartejas.expenses.reporting.SpendingEngine

/** 32 · Link cashback: match an existing reward to a purchase, from either side. */
@Composable
fun LinkCashbackScreen(nav: NavController, cashbackId: String?, purchaseId: String?) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    when {
        cashbackId != null -> LinkFromCashback(nav, engine, cashbackId)
        purchaseId != null -> LinkFromPurchase(nav, engine, purchaseId)
        else -> MissingRecord(nav, "Link cashback", "Open Link cashback from a cashback credit or from a purchase.")
    }
}

@Composable
private fun CashbackSummaryCard(engine: SpendingEngine, cashback: LedgerEvent, label: String = "Cashback credit") {
    val colors = LedgerTheme.colors
    val snapshot = engine.snapshot
    SummaryCard {
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
        FitText(MoneyFormatter.format(cashback.money, SignStyle.ALWAYS), MaterialTheme.typography.displaySmall, color = colors.credit)
        SummaryPair(
            "Received" to LedgerDates.day(localDay(cashback, engine.context.zone)),
            "Account" to snapshot.accountText(cashback),
        )
        SummaryFigure("Status", cashback.status.label, Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun LinkFromCashback(nav: NavController, engine: SpendingEngine, cashbackId: String) {
    val submitter = rememberSubmitter()
    val linkId = rememberStableId("link")
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val snapshot = engine.snapshot
    val cashback = snapshot.eventById[cashbackId]?.takeIf { it.type == TransactionType.CASHBACK }
    if (cashback == null) { MissingRecord(nav, "Link cashback", "This cashback credit no longer exists."); return }
    val zone = engine.context.zone
    val current = snapshot.linkedPurchaseOf(cashback)
    val purchases = rememberReport(snapshot.events.size, engine, query) { snapshot.searchPurchases(query) } ?: run { Loading(); return }

    LedgerScaffold(
        title = "Link cashback",
        context = "Match the reward to the purchase that earned it",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    if (current == null) "Link cashback" else "Move cashback",
                    enabled = selectedId != null && selectedId != current?.id,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val purchaseId = selectedId ?: return@PrimaryButton
                        submitter.run({ ledger.write { linkCashback(cashbackId, purchaseId, linkId) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        item(key = "credit") { CashbackSummaryCard(engine, cashback) }
        if (current != null) {
            item(key = "current") {
                InfoBanner(
                    "Linked now to “${snapshot.purchaseTitle(current)}” (${LedgerDates.day(localDay(current, zone))}, " +
                        "${MoneyFormatter.format(current.money)}). Confirming moves the credit to the purchase you choose.",
                    Modifier.padding(top = 8.dp),
                    icon = Icons.Outlined.Info,
                )
            }
        }
        item(key = "once") { InfoBanner("The credit keeps its receipt date and posts only once.", Modifier.padding(top = 8.dp)) }
        item(key = "purchase-h") { SectionHeader("Purchase") }
        item(key = "search") {
            LedgerTextField(
                query, { query = it }, "Search purchases",
                supporting = "Title, merchant or item",
                trailingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            )
        }
        if (purchases.isEmpty()) {
            item(key = "none") { EmptyState(Icons.Outlined.SearchOff, "No purchases found", "Check the spelling or try fewer words.") }
        } else {
            item(key = "list") {
                RowGroup {
                    purchases.forEachIndexed { i, p ->
                        if (i > 0) GroupDivider()
                        SelectableEventRow(
                            engine, p, zone,
                            selected = p.id == selectedId,
                            onSelect = { selectedId = p.id },
                            subtitlePrefix = snapshot.merchantName(p),
                            amountLabel = if (p.id == current?.id) "Linked now" else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkFromPurchase(nav: NavController, engine: SpendingEngine, purchaseId: String) {
    val submitter = rememberSubmitter()
    val linkId = rememberStableId("link")
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val snapshot = engine.snapshot
    val purchase = snapshot.eventById[purchaseId]?.takeIf { it.type == TransactionType.PURCHASE }
    if (purchase == null) { MissingRecord(nav, "Link cashback", "This purchase no longer exists."); return }
    val zone = engine.context.zone
    val credits = remember(engine) { snapshot.events.filter { it.type == TransactionType.CASHBACK && it.isPosted && snapshot.linkedPurchaseOf(it) == null } }

    LedgerScaffold(
        title = "Link cashback",
        context = "Choose a posted reward that is not linked yet",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = if (credits.isEmpty()) null else {
            {
                BottomActionBar {
                    PrimaryButton(
                        "Link cashback",
                        enabled = selectedId != null,
                        busy = submitter.busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val cashbackId = selectedId ?: return@PrimaryButton
                            submitter.run({ ledger.write { linkCashback(cashbackId, purchaseId, linkId) } }) { nav.popBackStack() }
                        },
                    )
                }
            }
        },
    ) {
        item(key = "purchase") { PurchaseSummaryCard(engine, purchase) }
        item(key = "once") { InfoBanner("The credit keeps its receipt date and posts only once.", Modifier.padding(top = 8.dp)) }
        item(key = "credits-h") { SectionHeader("Unlinked cashback") }
        if (credits.isEmpty()) {
            item(key = "none") {
                EmptyState(Icons.Outlined.Redeem, "No unlinked cashback", "Every posted cashback credit is already linked to a purchase. Record the reward if it is new.") {
                    PrimaryButton("Record cashback", onClick = { nav.navigate(RecordCashbackRoute(purchaseId)) })
                }
            }
        } else {
            item(key = "list") {
                LongGroup(credits) { c -> SelectableEventRow(engine, c, zone, selected = c.id == selectedId, onSelect = { selectedId = c.id }) }
            }
        }
    }
}

/** 33 · Record cashback: a new reward credited to an account, optionally linked to its purchase. */
@Composable
fun RecordCashbackScreen(nav: NavController, purchaseId: String?) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val today = today()
    val txId = rememberStableId()
    val entryId = rememberStableId("entry")
    val linkId = rememberStableId("link")
    var chosenPurchase by rememberSaveable { mutableStateOf(purchaseId) }
    var query by rememberSaveable { mutableStateOf("") }
    var sourceChoice by rememberSaveable { mutableStateOf<String?>(null) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var posted by rememberSaveable { mutableStateOf(true) }
    var date by rememberSaveable { mutableStateOf(today) }
    var description by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val zone = engine.context.zone
    val purchase = chosenPurchase?.let { snapshot.eventById[it] }?.takeIf { it.type == TransactionType.PURCHASE }
    val sources = snapshot.usableSources()
    val purchaseSource = purchase?.let { snapshot.primarySourceId(it) }?.takeIf { id -> sources.any { it.id == id } }
    val sourceId = sourceChoice?.takeIf { id -> sources.any { it.id == id } } ?: purchaseSource ?: sources.firstOrNull()?.id
    val currency = sourceId?.let { snapshot.sourceById[it]?.currency } ?: engine.context.currency
    val (amount, amountError) = parseAmount(amountText, currency)
    val candidates = rememberReport(snapshot.events.size, engine, query) { snapshot.searchPurchases(query, limit = 6) }.orEmpty()

    FormScaffold(
        title = "Record cashback",
        onBack = { nav.popBackStack() },
        context = "A reward credited to one of your accounts",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Save cashback",
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        if (amount == null || sourceId == null) return@PrimaryButton
                        val instant = LedgerDates.instantFor(date, settings.zone, container.clock.now())
                        val draft = CashbackDraft(
                            transactionId = txId, entryId = entryId, linkId = linkId, amountMinor = amount, sourceId = sourceId,
                            posting = if (posted) Posting.posted(instant) else Posting.pending(instant),
                            purchaseId = purchase?.id, description = description.trim().ifEmpty { null },
                        )
                        submitter.run({ ledger.write { recordCashback(draft) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        SectionHeader("Original purchase")
        if (purchase != null) {
            RowGroup {
                EventRow(
                    engine, purchase, zone,
                    subtitlePrefix = snapshot.merchantName(purchase),
                    trailing = {
                        IconButton(onClick = { chosenPurchase = null; sourceChoice = null }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Remove purchase")
                        }
                    },
                )
            }
        } else {
            LedgerTextField(
                query, { query = it }, "Search purchases",
                supporting = "Optional. Without a purchase the credit reduces overall spending only; link it later.",
                trailingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            )
            if (candidates.isNotEmpty()) {
                RowGroup {
                    candidates.forEachIndexed { i, p ->
                        if (i > 0) GroupDivider()
                        SelectableEventRow(
                            engine, p, zone, selected = false,
                            onSelect = { chosenPurchase = p.id; sourceChoice = null },
                            subtitlePrefix = snapshot.merchantName(p),
                        )
                    }
                }
            }
        }

        SectionHeader("Credit")
        ChooseField(
            nav, "Receiving account", Choice.ACCOUNT, sourceId, { sourceChoice = it },
            placeholder = "Choose an account",
            supporting = when {
                sources.isEmpty() -> null
                purchase != null && sourceId == purchaseSource -> "Same account as the purchase"
                else -> "Any of your accounts can receive the reward"
            },
            error = if (sources.isEmpty()) "Add an account first" else null,
        )
        PairedFields {
            AmountField(amountText, { amountText = it }, currency, "Amount", Modifier.weight(1f), error = if (attempted) amountError else null)
            DateField("Receipt date", date, { date = it }, Modifier.weight(1f))
        }
        PostingStatusChips(posted, { posted = it })
        LedgerTextField(
            description, { description = it }, "Description (optional)",
            supporting = purchase?.let { "Default: Cashback for ${it.description ?: snapshot.purchaseTitle(it)}" },
        )
        if (purchase != null && purchase.currency != currency) {
            InfoBanner("The credit is in $currency and the purchase in ${purchase.currency}. It still counts once in spending but takes no category shares.")
        }
        InfoBanner(
            if (posted) "A posted credit reduces spending in the receipt month (${LedgerDates.month(date)})."
            else "A posted credit reduces spending in the receipt month. A pending credit changes nothing until it posts.",
            icon = Icons.Outlined.Info,
        )
    }
}

/** 34 · Reverse cashback: the provider takes back some or all of a reward. */
@Composable
fun ReverseCashbackScreen(nav: NavController, cashbackId: String) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val today = today()
    val txId = rememberStableId()
    val entryId = rememberStableId("entry")
    val linkId = rememberStableId("link")
    var amountText by rememberSaveable { mutableStateOf<String?>(null) }
    var date by rememberSaveable { mutableStateOf(today) }
    var sourceChoice by rememberSaveable { mutableStateOf<String?>(null) }
    var description by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val cashback = snapshot.eventById[cashbackId]?.takeIf { it.type == TransactionType.CASHBACK }
    if (cashback == null) { MissingRecord(nav, "Reverse cashback", "This cashback credit no longer exists."); return }
    val zone = engine.context.zone
    val currency = cashback.currency
    val reversals = remember(engine, cashback) { snapshot.reversalsOf(cashback) }
    val taken = reversals.sumOf { it.amountMinor }
    val remaining = (cashback.amountMinor - taken).coerceAtLeast(0)
    val purchase = snapshot.linkedPurchaseOf(cashback)
    val sources = snapshot.usableSources(currency = currency)
    val receivedOn = snapshot.primarySourceId(cashback)?.takeIf { id -> sources.any { it.id == id } }
    val sourceId = sourceChoice?.takeIf { id -> sources.any { it.id == id } } ?: receivedOn ?: sources.firstOrNull()?.id
    val text = amountText ?: if (remaining > 0) MoneyFormatter.toInput(remaining, currency) else ""
    val (parsed, parseError) = parseAmount(text, currency)
    val amountError = parseError ?: parsed?.takeIf { it > remaining }?.let { "Only ${MoneyFormatter.format(remaining, currency)} can still be taken back" }
    val amount = parsed?.takeIf { amountError == null }
    val canReverse = cashback.isPosted && remaining > 0
    val shownAmount = amount ?: remaining
    val month = LedgerDates.month(date)

    FormScaffold(
        title = "Reverse cashback",
        onBack = { nav.popBackStack() },
        context = "Record a provider taking back a reward",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Take back cashback",
                    enabled = canReverse,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        if (amount == null || sourceId == null) return@PrimaryButton
                        val instant = LedgerDates.instantFor(date, settings.zone, container.clock.now())
                        val draft = ReversalDraft(
                            transactionId = txId, entryId = entryId, linkId = linkId, cashbackId = cashbackId,
                            amountMinor = amount, posting = Posting.posted(instant), sourceId = sourceId,
                            description = description.trim().ifEmpty { null },
                        )
                        submitter.run({ ledger.write { reverseCashback(draft) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        val colors = LedgerTheme.colors
        SummaryCard {
            Text("Original reward", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
            FitText(MoneyFormatter.format(cashback.money, SignStyle.ALWAYS), MaterialTheme.typography.displaySmall, color = colors.credit)
            SummaryPair(
                "Received" to LedgerDates.day(localDay(cashback, zone)),
                "Account" to snapshot.accountText(cashback),
            )
            SummaryPair(
                "Already taken back" to MoneyFormatter.format(taken, currency),
                "Still reversible" to MoneyFormatter.format(remaining, currency),
            )
            purchase?.let { SummaryFigure("For purchase", "${snapshot.purchaseTitle(it)} · ${MoneyFormatter.format(it.money)}", Modifier.padding(top = 4.dp)) }
        }
        when {
            !cashback.isPosted -> ErrorBanner("Cashback must be posted before it can be taken back.")
            remaining == 0L -> InfoBanner("All of this cashback has already been taken back.")
        }
        if (reversals.isNotEmpty()) {
            Column {
                SectionHeader("Earlier reversals")
                RowGroup {
                    reversals.forEachIndexed { i, r ->
                        if (i > 0) GroupDivider()
                        EventRow(engine, r, zone)
                    }
                }
            }
        }
        if (canReverse) {
            SectionHeader("Reversal")
            PairedFields {
                AmountField(
                    text, { amountText = it }, currency, "Amount taken back", Modifier.weight(1f),
                    error = if (attempted || parsed != null) amountError else null,
                    supporting = "Up to ${MoneyFormatter.format(remaining, currency)}",
                )
                DateField("Date taken", date, { date = it }, Modifier.weight(1f))
            }
            ChooseField(
                nav, "Account", Choice.ACCOUNT, sourceId, { sourceChoice = it }, currency = currency,
                placeholder = "Choose an account",
                supporting = if (sourceId == receivedOn) "The account that received the reward" else "An account in $currency",
                error = if (sources.isEmpty()) "No usable account in $currency" else null,
            )
            LedgerTextField(description, { description = it }, "Reason (optional)")
            InfoBanner(
                "Taking back cashback raises spending in the month it is taken. A ${MoneyFormatter.format(shownAmount, currency)} " +
                    "$month reversal restores ${MoneyFormatter.format(shownAmount, currency)} to $month spending.",
                icon = Icons.Outlined.Info,
            )
        }
    }
}
