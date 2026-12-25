package com.gajjartejas.expenses.data.export

import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.Expense
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.data.LedgerSnapshot
import java.time.ZoneId

/**
 * What an export of a period holds, or of everything when [period] is null. These are the records that
 * database/export-period.sql keeps. Matches web/src/export/contents.ts, so both apps make the same files.
 */
class ExportContents(val snapshot: LedgerSnapshot, val period: DateRange?, val zone: ZoneId) {
    /** The events dated in the period, oldest first. */
    val events: List<LedgerEvent> = (
        if (period == null) snapshot.events else snapshot.eventsBetween(period.startInstant(zone), period.endExclusiveInstant(zone))
        ).asReversed()

    /** Those, and the earlier purchases that cashback, refunds and corrections among them refer to. */
    private val withOrigins: List<LedgerEvent> = if (period == null) events else {
        val seen = LinkedHashMap<String, LedgerEvent>()
        val queue = ArrayDeque(events)
        while (queue.isNotEmpty()) {
            val event = queue.removeFirst()
            if (seen.put(event.id, event) != null) continue
            snapshot.linksFrom[event.id].orEmpty().filter { it.type in LedgerSnapshot.PARENT_LINKS }.forEach { link -> snapshot.eventById[link.targetId]?.let(queue::add) }
        }
        seen.values.toList()
    }

    private val expenses: List<Expense> =
        if (period == null) snapshot.expenses else withOrigins.mapNotNull { it.expenseId }.distinct().mapNotNull { snapshot.expenseById[it] }

    /** Every document in the export with its path in the ZIP, such as “Documents/2026-10-22 Amazon order - Invoice - scan.pdf”. */
    val documents: Map<AttachmentRecord, String> by lazy {
        val items = if (period == null) snapshot.items else expenses.flatMap { it.lines }.map { it.itemId }.distinct().mapNotNull { snapshot.itemById[it] }
        val merchants = if (period == null) snapshot.platforms else expenses.mapNotNull { it.platformId }.distinct().mapNotNull { snapshot.platformById[it] }

        // A document used in several places is named after the first of these.
        val names = HashMap<String, Pair<String, String>>()
        fun name(attachment: String, rank: Int, name: String, folder: String = "") {
            val candidate = "$rank $name" to if (name.isEmpty()) folder else "$folder$name - "
            val known = names[attachment]
            if (known == null || candidate.first < known.first) names[attachment] = candidate
        }
        expenses.forEach { e -> e.attachmentIds.forEach { name(it, 0, "${e.date} ${clean(e.title, TITLE)}") } }
        withOrigins.forEach { t ->
            val title = snapshot.effectiveExpense(t)?.title ?: t.description ?: t.type.label
            t.attachmentIds.forEach { name(it, 1, "${LedgerDates.localDate(t.effectiveInstant, zone)} ${clean(title, TITLE)}") }
        }
        items.forEach { i -> i.attachmentIds.forEach { name(it, 2, clean(i.name, TITLE), "Items/") } }
        merchants.forEach { m -> m.icon.attachmentId?.let { name(it, 3, clean(m.name, TITLE), "Merchants/") } }
        // Every account and category is in the database of a period too, but only the payment methods that it needs.
        val methods = if (period == null) emptySet() else withOrigins.flatMapTo(HashSet()) { t -> t.entries.mapNotNull { it.methodId } }
        snapshot.sources.forEach { s -> s.icon.attachmentId?.let { name(it, 4, clean(s.name, TITLE), "Accounts/") } }
        snapshot.methods.filter { period == null || it.id in methods || it.type == PaymentMethodType.UNKNOWN }
            .forEach { m -> m.icon.attachmentId?.let { name(it, 5, clean(m.name, TITLE), "Payment methods/") } }
        snapshot.categories.forEach { c -> c.icon.attachmentId?.let { name(it, 6, clean(c.name, TITLE), "Categories/") } }
        if (period == null) {
            snapshot.sources.forEach { s -> snapshot.sourceAttachments[s.id].orEmpty().forEach { name(it, 4, clean(s.name, TITLE), "Accounts/") } }
            // Taking a document off a record leaves it in the ledger, whose history still refers to it.
            snapshot.attachments.forEach { name(it.id, 7, "", "Removed/") }
        }

        val used = HashSet<String>()
        names.keys.mapNotNull { snapshot.attachmentById[it] }
            .map { it to "Documents/${names.getValue(it.id).second}${it.tag?.let { tag -> "${tag.label} - " }.orEmpty()}${clean(it.fileName, FILE_NAME, keepEnd = true)}" }
            .sortedWith(compareBy({ it.second }, { it.first.id }))
            .associateTo(LinkedHashMap()) { (record, path) ->
                val dot = path.lastIndexOf('.').takeIf { it > path.lastIndexOf('/') } ?: path.length
                var unique = path
                var copy = 2
                while (!used.add(unique.lowercase())) unique = "${path.substring(0, dot)} (${copy++})${path.substring(dot)}"
                record to unique
            }
    }

    private companion object {
        const val TITLE = 60
        const val FILE_NAME = 80
        val UNSAFE = Regex("[\\\\/:*?\"<>|\\p{Cc}]")

        /** Text that can be part of a file name on every system. Some programs cannot unpack names with emoji. */
        fun clean(text: String, limit: Int, keepEnd: Boolean = false): String {
            val name = text.filterNot(Char::isSurrogate).replace(UNSAFE, " ").replace(Regex(" +"), " ").trim(' ', '.')
            return (if (keepEnd) name.takeLast(limit) else name.take(limit)).trim(' ', '.').ifEmpty { "Untitled" }
        }
    }
}
