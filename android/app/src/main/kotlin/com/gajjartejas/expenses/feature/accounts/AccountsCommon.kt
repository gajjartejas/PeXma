package com.gajjartejas.expenses.feature.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gajjartejas.expenses.core.model.BalanceKind
import com.gajjartejas.expenses.core.model.Entry
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.PaymentMethod
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.money.ParseResult
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.money
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.time.Instant
import java.time.ZoneId

// -------------------------------------------------------------------------------------------------
// Balance rules (same signs as the account_balance view)

/** Signed effect of one entry on this source's balance: asset credit +, debit −; liability debit +, credit −. */
internal fun PaymentSource.effectOf(direction: EntryDirection, amountMinor: Long): Long {
    val adds = (balanceKind == BalanceKind.ASSET && direction == EntryDirection.CREDIT) ||
        (balanceKind == BalanceKind.LIABILITY && direction == EntryDirection.DEBIT)
    return if (adds) amountMinor else -amountMinor
}

/** Opening balance plus POSTED entries whose posting date is on or before [instant]. Archived events keep their effect. */
internal fun LedgerSnapshot.postedBalanceAsOf(source: PaymentSource, instant: Instant): Long =
    source.openingBalanceMinor + events.asSequence()
        .filter { it.status == TransactionStatus.POSTED }
        .filter { !(it.postedDate ?: it.transactionDate).isAfter(instant) }
        .flatMap { it.entries.asSequence() }
        .filter { it.sourceId == source.id }
        .sumOf { source.effectOf(it.direction, it.amountMinor) }

internal data class SourceEntry(val event: LedgerEvent, val entry: Entry)

/** Every entry on the source, newest first. */
internal fun LedgerSnapshot.entriesFor(sourceId: String): List<SourceEntry> =
    events.flatMap { ev -> ev.entries.filter { it.sourceId == sourceId }.map { SourceEntry(ev, it) } }
        .sortedWith(compareByDescending<SourceEntry> { it.event.effectiveInstant }.thenBy { it.event.id }.thenBy { it.entry.id })

/** Pending entries that will change the balance once posted. */
internal fun LedgerSnapshot.pendingEffect(source: PaymentSource): Long =
    entriesFor(source.id).filter { it.event.status == TransactionStatus.PENDING }
        .sumOf { source.effectOf(it.entry.direction, it.entry.amountMinor) }

/** Entries or snapshots fix the currency and opening balance. */
internal fun LedgerSnapshot.hasHistory(sourceId: String): Boolean =
    events.any { ev -> ev.entries.any { it.sourceId == sourceId } } || snapshots.any { it.sourceId == sourceId }

internal fun LedgerSnapshot.usableSources(): List<PaymentSource> = sources.filter { it.isUsable }

internal fun LedgerSnapshot.activeMethods(): List<PaymentMethod> =
    methods.filter { !it.isArchived && it.type != PaymentMethodType.UNKNOWN }

internal fun LedgerSnapshot.defaultBankTransferMethod(): String? =
    activeMethods().firstOrNull { it.type == PaymentMethodType.BANK_TRANSFER }?.id

/** “Not recorded” plus every active method. A bank debit without a method is saved with the Unknown method. */
internal fun LedgerSnapshot.methodOptions(): List<Option<String?>> =
    listOf(Option<String?>(null, "Not recorded")) + activeMethods().map { Option<String?>(it.id, "${it.name} · ${it.type.label}") }

internal fun sourceOptions(sources: List<PaymentSource>): List<Option<String>> =
    sources.map { Option(it.id, "${it.displayName} · ${it.currency}") }

internal fun PaymentSource.balanceText(snapshot: LedgerSnapshot): String =
    "$balanceLabel ${money(snapshot.balanceOf(id), currency)}"

internal fun PaymentSource.openingLabel(): String = if (isLiability) "Opening amount owed" else "Opening balance"

// -------------------------------------------------------------------------------------------------
// Parsing

internal val ParseResult.okMinor: Long? get() = (this as? ParseResult.Ok)?.minor
internal val ParseResult.errorText: String? get() = (this as? ParseResult.Error)?.message

// -------------------------------------------------------------------------------------------------
// Posting

internal enum class PostingChoice(val label: String) { POSTED("Posted"), PENDING("Pending") }

internal fun PostingChoice.posting(at: Instant): Posting = if (this == PostingChoice.POSTED) Posting.posted(at) else Posting.pending(at)

@Composable
internal fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
internal fun SupportingText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** Posted / Pending chips with a check mark on the selection. */
@Composable
internal fun PostingChips(selected: PostingChoice, onSelect: (PostingChoice) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FieldLabel("Status")
        ChoiceChips(PostingChoice.entries, setOf(selected), { it.label }, onSelect)
        SupportingText(
            if (selected == PostingChoice.PENDING) "Pending events have no effect on balances or spending until posted."
            else "Posted events change the balance from the chosen date.",
        )
    }
}

// -------------------------------------------------------------------------------------------------
// Quick actions

internal data class ChipAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionChips(actions: List<ChipAction>, modifier: Modifier = Modifier) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { action ->
            AssistChip(
                onClick = action.onClick,
                label = { Text(action.label) },
                leadingIcon = { Icon(action.icon, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// Rows and review lines

internal fun methodIcon(type: PaymentMethodType): ImageVector = when (type) {
    PaymentMethodType.DEBIT_CARD -> Icons.Outlined.CreditCard
    PaymentMethodType.UPI -> Icons.Outlined.QrCode2
    PaymentMethodType.BANK_TRANSFER -> Icons.Outlined.SwapHoriz
    PaymentMethodType.DIRECT_DEBIT -> Icons.Outlined.Autorenew
    PaymentMethodType.OTHER -> Icons.Outlined.Payments
    PaymentMethodType.UNKNOWN -> Icons.AutoMirrored.Outlined.HelpOutline
}

/** One entry on an account: debits plain, credits “+” in the credit color, pending marked as having no effect yet. */
@Composable
internal fun EntryRow(engine: SpendingEngine, item: SourceEntry, zone: ZoneId, onClick: () -> Unit) {
    val colors = LedgerTheme.colors
    val event = item.event
    val entry = item.entry
    val credit = entry.direction == EntryDirection.CREDIT
    val pending = event.status == TransactionStatus.PENDING
    val void = event.status == TransactionStatus.FAILED || event.status == TransactionStatus.CANCELLED
    val title = engine.row(event).title
    val date = LedgerDates.day(LedgerDates.localDate(event.effectiveInstant, zone))
    val method = entry.methodId?.let { engine.snapshot.methodById[it] }?.takeIf { it.type != PaymentMethodType.UNKNOWN }?.name
    val subtitle = listOfNotNull(date, event.type.label, method).joinToString(" · ")
    val amountText = if (credit) money(entry.amountMinor, entry.currency, SignStyle.ALWAYS) else money(entry.amountMinor, entry.currency)
    val label = when {
        pending -> "Pending — no effect yet"
        void -> "${event.status.label} — no effect"
        credit -> "Credit"
        else -> "Debit"
    }
    LedgerRow(
        title = title,
        subtitle = subtitle,
        icon = LedgerIcons.transaction(event.type),
        iconContainer = if (credit && !pending && !void) colors.creditContainer else null,
        iconTint = if (credit && !pending && !void) colors.credit else null,
        amount = amountText,
        amountTone = when {
            pending || void -> AmountTone.MUTED
            credit -> AmountTone.CREDIT
            else -> AmountTone.NEUTRAL
        },
        amountLabel = label,
        onClick = onClick,
        accessibilityLabel = buildString {
            append(title).append(", ")
            append(if (credit) "credit " else "debit ")
            append(money(entry.amountMinor, entry.currency, SignStyle.NONE)).append(", ")
            append(date).append(", ").append(label)
        },
    )
}

/** “Before → after” review line for one account. */
@Composable
internal fun BalanceChangeLine(title: String, label: String, before: String, after: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
            Text(after, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End)
            Text("now $before", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
        }
    }
}
