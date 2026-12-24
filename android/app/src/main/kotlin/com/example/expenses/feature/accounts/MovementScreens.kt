package com.example.expenses.feature.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SwapHoriz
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
import com.example.expenses.LocalAppContainer
import com.example.expenses.core.model.EntryDirection
import com.example.expenses.core.model.PaymentSource
import com.example.expenses.core.model.PaymentSourceType
import com.example.expenses.core.model.TransactionType
import com.example.expenses.core.money.Currencies
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.MoneyParser
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.components.AmountField
import com.example.expenses.core.ui.components.BottomActionBar
import com.example.expenses.core.ui.components.ChoiceChips
import com.example.expenses.core.ui.components.DateField
import com.example.expenses.core.ui.components.EmptyState
import com.example.expenses.core.ui.components.ErrorBanner
import com.example.expenses.core.ui.components.FormScaffold
import com.example.expenses.core.ui.components.GroupDivider
import com.example.expenses.core.ui.components.InfoBanner
import com.example.expenses.core.ui.components.LedgerScaffold
import com.example.expenses.core.ui.components.LedgerTextField
import com.example.expenses.core.ui.components.Loading
import com.example.expenses.core.ui.components.Option
import com.example.expenses.core.ui.components.PickerField
import com.example.expenses.core.ui.components.PrimaryButton
import com.example.expenses.core.ui.components.RowGroup
import com.example.expenses.core.ui.components.SectionHeader
import com.example.expenses.core.ui.components.SummaryCard
import com.example.expenses.core.ui.components.money
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.LedgerSnapshot
import com.example.expenses.feature.common.rememberEngine
import com.example.expenses.feature.common.rememberSettings
import com.example.expenses.feature.common.rememberStableId
import com.example.expenses.feature.common.rememberSubmitter
import com.example.expenses.feature.common.today
import com.example.expenses.ledger.CardPaymentDraft
import com.example.expenses.ledger.FeeDraft
import com.example.expenses.ledger.StandaloneDraft
import com.example.expenses.ledger.TransferDraft
import com.example.expenses.navigation.AddSourceRoute
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
private fun NoAccounts(nav: NavController, title: String, body: String, cardOnly: Boolean = false) {
    LedgerScaffold(title = title, onBack = { nav.popBackStack() }) {
        item {
            EmptyState(
                if (cardOnly) Icons.Outlined.CreditCard else Icons.Outlined.AccountBalanceWallet,
                if (cardOnly) "No credit cards" else "No accounts available",
                body,
            ) {
                PrimaryButton(
                    if (cardOnly) "Add credit card" else "Add source",
                    onClick = { nav.navigate(AddSourceRoute(if (cardOnly) PaymentSourceType.CREDIT_CARD.name else null)) },
                )
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 29 · Record transaction

private val STANDALONE_TYPES = listOf(
    TransactionType.INTEREST, TransactionType.BANK_FEE, TransactionType.FOREX_FEE, TransactionType.TAX,
    TransactionType.DEPOSIT, TransactionType.WITHDRAWAL, TransactionType.ADJUSTMENT, TransactionType.INVESTMENT,
    TransactionType.OTHER,
)

/** The usual direction: interest is earned on funds held and charged on a card; deposits come in; the rest go out. */
private fun defaultDirection(type: TransactionType, source: PaymentSource?): EntryDirection = when (type) {
    TransactionType.INTEREST -> if (source?.isLiability == true) EntryDirection.DEBIT else EntryDirection.CREDIT
    TransactionType.DEPOSIT -> EntryDirection.CREDIT
    else -> EntryDirection.DEBIT
}

/** 29 · Record transaction: a standalone event such as interest, a fee or a deposit on one account. */
@Composable
fun RecordTransactionScreen(nav: NavController, sourceId: String?) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val sources = remember(engine.snapshot) { engine.snapshot.usableSources() }
    if (sources.isEmpty()) {
        NoAccounts(nav, "Record transaction", "Add an account before recording interest, fees or deposits.")
        return
    }
    RecordTransactionForm(nav, engine.snapshot, sources, sourceId)
}

@Composable
private fun RecordTransactionForm(nav: NavController, snapshot: LedgerSnapshot, sources: List<PaymentSource>, initialSourceId: String?) {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val transactionId = rememberStableId()
    val entryId = rememberStableId()
    val todayDate = today()
    var type by rememberSaveable { mutableStateOf(TransactionType.INTEREST) }
    var sourceSel by rememberSaveable { mutableStateOf(initialSourceId?.takeIf { id -> sources.any { it.id == id } } ?: sources.first().id) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var directionSel by rememberSaveable { mutableStateOf<EntryDirection?>(null) }
    var date by rememberSaveable { mutableStateOf(todayDate) }
    var postingSel by rememberSaveable { mutableStateOf(PostingChoice.POSTED) }
    var methodId by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var description by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val source = sources.firstOrNull { it.id == sourceSel } ?: sources.first()
    val direction = directionSel ?: defaultDirection(type, source)
    val amount = MoneyParser.parse(amountText, source.currency)
    val categoryOptions = remember(snapshot) {
        listOf(Option<String?>(null, "None")) + snapshot.categories.filter { !it.isArchived }
            .map { Option<String?>(it.id, snapshot.categoryPath(it.id)) }.sortedBy { it.label.lowercase() }
    }

    fun save() {
        attempted = true
        val minor = amount.okMinor ?: return
        val at = LedgerDates.instantFor(date, settings.zone, container.clock.now())
        val draft = StandaloneDraft(
            transactionId = transactionId, entryId = entryId, type = type, sourceId = source.id, direction = direction,
            amountMinor = minor, posting = postingSel.posting(at), methodId = methodId, categoryId = categoryId,
            description = description.trim().ifEmpty { null }, notes = notes.trim().ifEmpty { null },
        )
        submitter.run({ ledger.write { recordStandalone(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = "Record transaction",
        onBack = { nav.popBackStack() },
        context = "A standalone event on one account, such as interest or a bank fee.",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(if (postingSel == PostingChoice.POSTED) "Post transaction" else "Save as pending", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        PickerField(
            label = "Type",
            options = STANDALONE_TYPES.map { Option(it, it.label) },
            selected = type,
            onSelect = { type = it; directionSel = null },
        )
        PickerField(
            label = "Account",
            options = sourceOptions(sources),
            selected = source.id,
            onSelect = { sourceSel = it; directionSel = null },
            supporting = source.balanceText(snapshot),
        )
        AmountField(
            value = amountText,
            onValueChange = { amountText = it },
            currency = source.currency,
            label = "Amount",
            error = if (attempted) amount.errorText else null,
            supporting = "In the account currency, ${source.currency}",
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FieldLabel("Direction")
            ChoiceChips(EntryDirection.entries, setOf(direction), { it.label }, { directionSel = it })
            SupportingText("Debit: money out of an account, or more owed on a card. Credit: money in, or less owed on a card.")
        }
        DateField("Date", date, { date = it })
        PostingChips(postingSel) { postingSel = it }
        PickerField(
            label = "Paid via (optional)",
            options = snapshot.methodOptions(),
            selected = methodId,
            onSelect = { methodId = it },
            supporting = if (source.needsPaymentMethod && direction == EntryDirection.DEBIT && methodId == null) "Saved as Unknown for a bank debit" else null,
        )
        PickerField(
            label = "Category (optional)",
            options = categoryOptions,
            selected = categoryId,
            onSelect = { categoryId = it },
        )
        LedgerTextField(description, { description = it }, "Description (optional)", supporting = "Defaults to “${type.label}”")
        LedgerTextField(notes, { notes = it }, "Notes (optional)", singleLine = false, minLines = 2)

        val minor = amount.okMinor
        if (minor != null) {
            val before = snapshot.balanceOf(source.id)
            val after = before + source.effectOf(direction, minor)
            val effect = if (postingSel == PostingChoice.PENDING) {
                "Pending: no effect on the ${source.balanceLabel.lowercase()} until posted (${money(before, source.currency)} → ${money(after, source.currency)} once posted)."
            } else {
                "${source.name}: ${source.balanceLabel.lowercase()} ${money(before, source.currency)} → ${money(after, source.currency)}."
            }
            InfoBanner(effect, icon = Icons.Outlined.Info)
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 36 · Transfer funds

/** 36 · Transfer funds between owned accounts. Each side records its own currency and amount. */
@Composable
fun TransferScreen(nav: NavController, fromId: String?) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val sources = remember(engine.snapshot) { engine.snapshot.usableSources() }
    if (sources.size < 2) {
        NoAccounts(nav, "Transfer funds", "A transfer needs two accounts. Add another source to move funds between them.")
        return
    }
    TransferForm(nav, engine.snapshot, sources, fromId)
}

/** “1 USD = ₹85” from the two sides of a transfer, for display only. */
private fun rateText(sentMinor: Long, sentCurrency: String, receivedMinor: Long, receivedCurrency: String): String {
    val sent = BigDecimal.valueOf(sentMinor, Currencies.fractionDigits(sentCurrency))
    val received = BigDecimal.valueOf(receivedMinor, Currencies.fractionDigits(receivedCurrency))
    if (received.signum() == 0) return ""
    val rate = sent.divide(received, 4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return "1 $receivedCurrency = ${Currencies.symbol(sentCurrency)}$rate"
}

@Composable
private fun TransferForm(nav: NavController, snapshot: LedgerSnapshot, sources: List<PaymentSource>, initialFrom: String?) {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val transactionId = rememberStableId()
    val debitEntryId = rememberStableId()
    val creditEntryId = rememberStableId()
    val feeTransactionId = rememberStableId()
    val feeEntryId = rememberStableId()
    val feeLinkId = rememberStableId()
    val todayDate = today()
    val defaultMethod = remember(snapshot) { snapshot.defaultBankTransferMethod() }

    var fromSel by rememberSaveable {
        mutableStateOf(initialFrom?.takeIf { id -> sources.any { it.id == id } } ?: (sources.firstOrNull { !it.isLiability } ?: sources.first()).id)
    }
    var toSel by rememberSaveable { mutableStateOf<String?>(null) }
    var sentText by rememberSaveable { mutableStateOf("") }
    var receivedText by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(todayDate) }
    var postingSel by rememberSaveable { mutableStateOf(PostingChoice.POSTED) }
    var methodId by rememberSaveable { mutableStateOf(defaultMethod) }
    var description by rememberSaveable { mutableStateOf("") }
    var feeText by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val from = sources.firstOrNull { it.id == fromSel } ?: sources.first()
    val toChoices = sources.filter { it.id != from.id }
    val to = toChoices.firstOrNull { it.id == toSel }
    val sameCurrency = to != null && to.currency == from.currency
    val sent = MoneyParser.parse(sentText, from.currency)
    val received = when {
        to == null -> null
        sameCurrency -> sent
        else -> MoneyParser.parse(receivedText, to.currency)
    }
    val fee = if (feeText.isBlank()) null else MoneyParser.parse(feeText, from.currency)

    fun save() {
        attempted = true
        val target = to ?: return
        val sentMinor = sent.okMinor ?: return
        val receivedMinor = received?.okMinor ?: return
        if (fee != null && fee.okMinor == null) return
        val at = LedgerDates.instantFor(date, settings.zone, container.clock.now())
        val draft = TransferDraft(
            transactionId = transactionId, debitEntryId = debitEntryId, creditEntryId = creditEntryId,
            fromSourceId = from.id, toSourceId = target.id, sentAmountMinor = sentMinor, receivedAmountMinor = receivedMinor,
            posting = postingSel.posting(at), methodId = if (from.needsPaymentMethod) methodId else null,
            description = description.trim().ifEmpty { null },
            fee = fee?.okMinor?.let { FeeDraft(feeTransactionId, feeEntryId, feeLinkId, it) },
        )
        submitter.run({ ledger.write { transfer(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = "Transfer funds",
        onBack = { nav.popBackStack() },
        context = "Move funds between your own accounts. Transfer principal adds no spending.",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(if (postingSel == PostingChoice.POSTED) "Record transfer" else "Save as pending", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        PickerField(
            label = "From",
            options = sourceOptions(sources),
            selected = from.id,
            onSelect = { id ->
                fromSel = id
                if (toSel == id) toSel = null
            },
            supporting = from.balanceText(snapshot),
        )
        PickerField(
            label = "To",
            options = sourceOptions(toChoices),
            selected = to?.id,
            onSelect = { toSel = it },
            placeholder = "Choose an account",
            supporting = to?.balanceText(snapshot),
            error = if (attempted && to == null) "Choose the receiving account" else null,
        )
        AmountField(
            value = sentText,
            onValueChange = { sentText = it },
            currency = from.currency,
            label = "Amount sent",
            error = if (attempted) sent.errorText else null,
            supporting = "Debited from ${from.name} in ${from.currency}",
        )
        if (to != null) {
            AmountField(
                value = if (sameCurrency) sentText else receivedText,
                onValueChange = { receivedText = it },
                currency = to.currency,
                label = "Amount received",
                enabled = !sameCurrency,
                error = if (attempted && !sameCurrency) received?.errorText else null,
                supporting = if (sameCurrency) "Same currency: matches the amount sent" else {
                    val s = sent.okMinor
                    val r = received?.okMinor
                    if (s != null && r != null) "Credited to ${to.name} in ${to.currency} · ${rateText(s, from.currency, r, to.currency)}"
                    else "The actual amount credited to ${to.name} in ${to.currency}"
                },
            )
        }
        DateField("Date", date, { date = it })
        PostingChips(postingSel) { postingSel = it }
        if (from.needsPaymentMethod) {
            PickerField(
                label = "Paid via",
                options = snapshot.methodOptions(),
                selected = methodId,
                onSelect = { methodId = it },
                supporting = if (methodId == null) "Saved as Unknown when not recorded" else "How the money left ${from.name}",
            )
        }
        LedgerTextField(description, { description = it }, "Description (optional)", supporting = to?.let { "Defaults to “Transfer to ${it.name}”" })
        AmountField(
            value = feeText,
            onValueChange = { feeText = it },
            currency = from.currency,
            label = "Fee (optional)",
            error = if (attempted) fee?.errorText else null,
            supporting = "Recorded as a separate bank fee linked to this transfer. The fee counts as spending.",
        )

        val sentMinor = sent.okMinor
        val receivedMinor = received?.okMinor
        if (to != null && sentMinor != null && receivedMinor != null) {
            val feeMinor = fee?.okMinor ?: 0L
            val fromBefore = snapshot.balanceOf(from.id)
            val fromAfter = fromBefore + from.effectOf(EntryDirection.DEBIT, sentMinor + feeMinor)
            val toBefore = snapshot.balanceOf(to.id)
            val toAfter = toBefore + to.effectOf(EntryDirection.CREDIT, receivedMinor)
            SectionHeader(if (postingSel == PostingChoice.POSTED) "Resulting balances" else "Balances once posted")
            RowGroup {
                BalanceChangeLine(from.name, "${from.balanceLabel} · sends ${money(sentMinor, from.currency)}${if (feeMinor > 0) " + ${money(feeMinor, from.currency)} fee" else ""}", money(fromBefore, from.currency), money(fromAfter, from.currency))
                GroupDivider()
                BalanceChangeLine(to.name, "${to.balanceLabel} · receives ${money(receivedMinor, to.currency)}", money(toBefore, to.currency), money(toAfter, to.currency))
            }
            InfoBanner(
                buildString {
                    append("Transfer principal adds no spending.")
                    if (feeMinor > 0) append(" The ${money(feeMinor, from.currency)} fee counts as spending.")
                    if (postingSel == PostingChoice.PENDING) append(" Pending: balances stay the same until posted.")
                },
                icon = Icons.Outlined.SwapHoriz,
            )
        }
        if (attempted && submitter.error == null && (to == null || sent.okMinor == null || received?.okMinor == null)) {
            ErrorBanner("Check the highlighted fields.")
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 37 · Pay credit card

/** 37 · Pay credit card: a bank payment against a card liability. Adds no new spending. */
@Composable
fun PayCardScreen(nav: NavController, cardId: String?) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val sources = remember(engine.snapshot) { engine.snapshot.usableSources() }
    val cards = sources.filter { it.isLiability }
    if (cards.isEmpty()) {
        NoAccounts(nav, "Pay credit card", "Add a credit card to record repayments against its amount owed.", cardOnly = true)
        return
    }
    PayCardForm(nav, engine.snapshot, sources, cards, cardId)
}

@Composable
private fun PayCardForm(nav: NavController, snapshot: LedgerSnapshot, sources: List<PaymentSource>, cards: List<PaymentSource>, initialCard: String?) {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val transactionId = rememberStableId()
    val bankEntryId = rememberStableId()
    val cardEntryId = rememberStableId()
    val todayDate = today()
    val defaultMethod = remember(snapshot) { snapshot.defaultBankTransferMethod() }
    val colors = LedgerTheme.colors

    var cardSel by rememberSaveable { mutableStateOf(initialCard?.takeIf { id -> cards.any { it.id == id } } ?: cards.first().id) }
    var bankSel by rememberSaveable { mutableStateOf<String?>(null) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(todayDate) }
    var postingSel by rememberSaveable { mutableStateOf(PostingChoice.POSTED) }
    var methodId by rememberSaveable { mutableStateOf(defaultMethod) }
    var description by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val card = cards.firstOrNull { it.id == cardSel } ?: cards.first()
    val banks = sources.filter { !it.isLiability && it.currency == card.currency }
    // Default to the bank account holding the most, rather than whichever account sorts first.
    val bank = banks.firstOrNull { it.id == bankSel }
        ?: banks.sortedWith(compareByDescending<PaymentSource> { it.type == PaymentSourceType.BANK_ACCOUNT }.thenByDescending { snapshot.balanceOf(it.id) }).firstOrNull()
    val owed = snapshot.balanceOf(card.id)
    val amount = MoneyParser.parse(amountText, card.currency)

    fun save() {
        attempted = true
        val from = bank ?: return
        val minor = amount.okMinor ?: return
        val at = LedgerDates.instantFor(date, settings.zone, container.clock.now())
        val draft = CardPaymentDraft(
            transactionId = transactionId, bankEntryId = bankEntryId, cardEntryId = cardEntryId,
            bankSourceId = from.id, cardSourceId = card.id, amountMinor = minor, posting = postingSel.posting(at),
            methodId = if (from.needsPaymentMethod) methodId else null, description = description.trim().ifEmpty { null },
        )
        submitter.run({ ledger.write { payCreditCard(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = "Pay credit card",
        onBack = { nav.popBackStack() },
        context = "Apply a payment from an account to a card's amount owed.",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(if (postingSel == PostingChoice.POSTED) "Record payment" else "Save as pending", onClick = ::save, busy = submitter.busy, enabled = bank != null, modifier = Modifier.weight(1f))
            }
        },
    ) {
        PickerField(
            label = "Card",
            options = sourceOptions(cards),
            selected = card.id,
            onSelect = { cardSel = it },
            supporting = card.balanceText(snapshot),
        )
        if (banks.isEmpty()) {
            ErrorBanner("No account holds funds in ${card.currency}. Add one to pay this card.")
        } else {
            PickerField(
                label = "From account",
                options = sourceOptions(banks),
                selected = bank?.id,
                onSelect = { bankSel = it },
                supporting = bank?.balanceText(snapshot),
            )
        }
        AmountField(
            value = amountText,
            onValueChange = { amountText = it },
            currency = card.currency,
            label = "Amount",
            error = if (attempted) amount.errorText else null,
        )
        if (owed > 0) {
            ChoiceChips(
                options = listOf(owed),
                selected = if (amount.okMinor == owed) setOf(owed) else emptySet(),
                label = { "Full amount owed · ${money(it, card.currency)}" },
                onToggle = { amountText = MoneyFormatter.toInput(it, card.currency) },
            )
        }
        DateField("Date", date, { date = it })
        PostingChips(postingSel) { postingSel = it }
        if (bank?.needsPaymentMethod == true) {
            PickerField(
                label = "Paid via",
                options = snapshot.methodOptions(),
                selected = methodId,
                onSelect = { methodId = it },
                supporting = if (methodId == null) "Saved as Unknown when not recorded" else null,
            )
        }
        LedgerTextField(description, { description = it }, "Description (optional)", supporting = "Defaults to “Payment to ${card.name}”")

        val minor = amount.okMinor
        SectionHeader("Review")
        SummaryCard {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Amount owed now", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                    Text(money(owed, card.currency), style = MaterialTheme.typography.headlineSmall)
                }
                Column(Modifier.weight(1f)) {
                    Text(if (postingSel == PostingChoice.POSTED) "After payment" else "After posting", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                    Text(
                        if (minor != null) money(owed + card.effectOf(EntryDirection.CREDIT, minor), card.currency) else "—",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
            }
            if (bank != null && minor != null) {
                val before = snapshot.balanceOf(bank.id)
                Text(
                    "${bank.name}: ${money(before, bank.currency)} → ${money(before + bank.effectOf(EntryDirection.DEBIT, minor), bank.currency)}",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                "Repayment adds no new spending.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (minor != null && minor > owed) {
            InfoBanner(
                "This pays ${money(minor - owed, card.currency)} more than is owed. The card will show a credit balance.",
                icon = Icons.Outlined.Info,
            )
        }
        if (postingSel == PostingChoice.PENDING) {
            InfoBanner("Pending: the amount owed stays the same until the payment is posted.", icon = Icons.Outlined.Info)
        }
    }
}
