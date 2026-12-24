package com.gajjartejas.expenses.data.export

import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.Entry
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.Currencies
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.math.BigDecimal

/**
 * The spreadsheets of an export, as CSV that Excel and Google Sheets open directly. Rows run from oldest to newest.
 * Matches web/src/export/spreadsheets.ts: a test compares what both apps write.
 */
class Spreadsheets(private val engine: SpendingEngine, private val contents: ExportContents, documents: Map<AttachmentRecord, String>) {
    private val snapshot = engine.snapshot
    private val currency = engine.context.currency
    private val zone = engine.context.zone
    private val paths = documents.entries.associate { it.key.id to it.value }
    private val live = contents.events.filter { it.isLive }

    val files: Map<String, (Appendable) -> Unit> = linkedMapOf(
        "Transactions.csv" to ::transactions, "Items.csv" to ::items, "Spending by category.csv" to ::categories, "Accounts.csv" to ::accounts,
    )

    private fun date(event: LedgerEvent) = LedgerDates.localDate(event.effectiveInstant, zone).toString()
    private fun merchant(event: LedgerEvent) = snapshot.effectiveExpense(event)?.platformId?.let { snapshot.platformById[it]?.name }

    /** One row for each account a transaction touches, so that a transfer shows on both sides. */
    private fun transactions(out: Appendable) {
        out.row(
            "Date", "Type", "Title", "Merchant", "Account", "Paid via", "Category", "Money out", "Money in", "Currency", "Original amount", "Original currency",
            "Effect on spending ($currency)", "Status", "Linked to", "Notes", "Documents",
        )
        for (event in live) {
            val row = engine.row(event)
            val impact = engine.impact(event)
            val expense = event.expenseId?.let { snapshot.expenseById[it] }
            val origin = snapshot.relatedPurchase(event)?.takeIf { it.id != event.id }
            val attached = (if (event.type == TransactionType.PURCHASE) expense?.attachmentIds.orEmpty() else emptyList()) + event.attachmentIds
            val category = when (event.allocations.size) {
                0 -> ""
                1 -> snapshot.categoryPath(event.allocations.single().categoryId)
                else -> event.allocations.joinToString("; ") { "${snapshot.categoryPath(it.categoryId)} ${amount(it.amountMinor, it.currency)}" }
            }
            val status = event.status.label + when {
                impact?.isIncomplete == true -> ", no $currency value yet"
                event.isArchived || expense?.isArchived == true -> ", archived"
                else -> ""
            }
            event.entries.ifEmpty { listOf<Entry?>(null) }.forEachIndexed { index, entry ->
                val foreign = entry == null || entry.currency != event.currency
                out.row(
                    Plain(date(event)), event.type.label, row.title, merchant(event), entry?.let { snapshot.sourceById[it.sourceId]?.name },
                    entry?.methodId?.let { snapshot.methodById[it] }?.takeIf { it.type != PaymentMethodType.UNKNOWN }?.name, category,
                    entry?.takeIf { it.direction == EntryDirection.DEBIT }?.let { Plain(amount(it.amountMinor, it.currency)) },
                    entry?.takeIf { it.direction == EntryDirection.CREDIT }?.let { Plain(amount(it.amountMinor, it.currency)) },
                    entry?.currency, if (foreign) Plain(amount(event.amountMinor, event.currency)) else null, if (foreign) event.currency else null,
                    if (index == 0) impact?.signedMinor?.let { Plain(amount(it, currency)) } else null, status,
                    origin?.let { "${engine.row(it).title}, ${date(it)}" },
                    listOfNotNull(event.notes, expense?.description?.takeIf { event.type == TransactionType.PURCHASE }).joinToString(" · "),
                    attached.mapNotNull(paths::get).distinct().sorted().joinToString("; "),
                )
            }
        }
    }

    private fun items(out: Appendable) {
        out.row("Date", "Purchase", "Merchant", "Item", "Brand", "Item type", "Catalog category", "Quantity", "Unit price", "Discount", "Total", "Currency", "Notes")
        val seen = HashSet<String>()
        for (event in live) {
            if (event.type != TransactionType.PURCHASE || event.expenseId == null || !seen.add(event.expenseId)) continue
            for (line in snapshot.expenseById[event.expenseId]?.lines.orEmpty()) {
                val item = snapshot.itemById[line.itemId]
                val unit = line.currency ?: event.currency
                fun money(minor: Long?) = minor?.let { Plain(amount(it, unit)) }
                out.row(
                    Plain(date(event)), engine.row(event).title, merchant(event), item?.name, item?.company, item?.category?.label,
                    item?.catalogCategoryIds.orEmpty().map(snapshot::categoryPath).sorted().joinToString("; "), Plain(LineMath.formatQuantity(line.quantity)),
                    money(line.unitPriceMinor), money(line.discountMinor), money(line.lineTotalMinor), unit, line.notes,
                )
            }
        }
    }

    /** One row for each category share. Added up, they are the net spending of the period. */
    private fun categories(out: Appendable) {
        out.row("Date", "Type", "Title", "Merchant", "Category", "Subcategory", "Amount ($currency)")
        for (event in live) {
            val impact = engine.impact(event) ?: continue
            for ((category, share) in engine.shares(impact)) {
                val path = category?.let { (snapshot.ancestors(it).reversed().map { c -> c.name } + snapshot.categoryName(it)) } ?: listOf("Uncategorized")
                out.row(Plain(date(event)), event.type.label, engine.row(event).title, merchant(event), path.first(), path.drop(1).joinToString(" › "), Plain(amount(share, currency)))
            }
        }
    }

    private fun accounts(out: Appendable) {
        out.row("Account", "Type", "Institution", "Last digits", "Currency", "Shows", "Balance at start", "Money out", "Money in", "Balance at end")
        val start = contents.period?.startInstant(zone)
        val before = HashMap<String, Long>()
        val spent = HashMap<String, Long>()
        val received = HashMap<String, Long>()
        if (start != null) for (event in snapshot.events) {
            if (event.isPosted && event.effectiveInstant < start) event.entries.forEach { before.merge(it.sourceId, if (it.direction == EntryDirection.CREDIT) it.amountMinor else -it.amountMinor, Long::plus) }
        }
        for (event in live) if (event.isPosted) event.entries.forEach { (if (it.direction == EntryDirection.DEBIT) spent else received).merge(it.sourceId, it.amountMinor, Long::plus) }
        for (source in snapshot.sources) {
            val sign = if (source.isLiability) -1 else 1
            val opening = source.openingBalanceMinor + sign * (before[source.id] ?: 0)
            val paid = spent[source.id] ?: 0
            val got = received[source.id] ?: 0
            fun money(minor: Long) = Plain(amount(minor, source.currency))
            out.row(
                source.name, source.type.label, source.institution, source.maskedNumber, source.currency, source.balanceLabel,
                money(opening), money(paid), money(got), money(opening + sign * (got - paid)),
            )
        }
    }

    private companion object {
        /** A number or date, written as it is. */
        class Plain(val text: String)

        /** 139850 paise as 1398.50, without symbols, so that a spreadsheet can calculate with it. */
        fun amount(minor: Long, currency: String): String = BigDecimal.valueOf(minor, Currencies.fractionDigits(currency)).toPlainString()

        fun Appendable.row(vararg cells: Any?) {
            cells.forEachIndexed { index, cell ->
                if (index > 0) append(',')
                append(if (cell is Plain) cell.text else text(cell?.toString().orEmpty()))
            }
            append("\r\n")
        }

        /** Quoted where CSV needs it. Text that a spreadsheet would run as a formula gets an apostrophe in front. */
        fun text(value: String): String {
            val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value
            return if (safe.any { it in ",\"\r\n" } || safe != safe.trim(' ')) "\"${safe.replace("\"", "\"\"")}\"" else safe
        }
    }
}
