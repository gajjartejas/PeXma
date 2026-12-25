package com.gajjartejas.expenses.data

import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.BalanceSnapshot
import com.gajjartejas.expenses.core.model.Budget
import com.gajjartejas.expenses.core.model.Category
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.Expense
import com.gajjartejas.expenses.core.model.Item
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.Link
import com.gajjartejas.expenses.core.model.PaymentMethod
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.Platform
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.ledger.SharedSetting
import java.time.Instant
import java.time.ZoneId

/**
 * An immutable copy of the ledger in memory, which lets reports, filters and screens share one consistent view. After a
 * write, [LedgerSnapshotLoader.update] makes the next copy from this one and the records that changed. The audit history
 * is the largest part of a ledger and rarely read, so it stays in the database: see [AuditLog].
 */
class LedgerSnapshot(
    val sources: List<PaymentSource>,
    val methods: List<PaymentMethod>,
    val categories: List<Category>,
    val platforms: List<Platform>,
    val items: List<Item>,
    val budgets: List<Budget>,
    val recurring: List<RecurringExpense>,
    val snapshots: List<BalanceSnapshot>,
    val attachments: List<AttachmentRecord>,
    val sourceAttachments: Map<String, List<String>>,
    /** Settings shared by every synced device. */
    val settings: Map<String, String>,
    val records: LedgerRecords,
    /** The last change in the journal that this copy includes. */
    val seq: Long,
) {
    val expenses: List<Expense> get() = records.expenses

    /** Newest first, by the date that decides an event's period, then by ID. */
    val events: List<LedgerEvent> get() = records.events
    val expenseById get() = records.expenseById
    val eventById get() = records.eventById
    val linksFrom get() = records.linksFrom
    val linksTo get() = records.linksTo
    val eventsByExpense get() = records.eventsByExpense

    val reportingCurrency: String get() = settings[SharedSetting.CURRENCY] ?: "INR"
    val reportingZone: ZoneId
        get() = settings[SharedSetting.ZONE]?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    val sourceById by lazy { sources.associateBy { it.id } }
    val methodById by lazy { methods.associateBy { it.id } }
    val categoryById by lazy { categories.associateBy { it.id } }
    val platformById by lazy { platforms.associateBy { it.id } }
    val itemById by lazy { items.associateBy { it.id } }
    val attachmentById by lazy { attachments.associateBy { it.id } }
    val childrenByCategory by lazy { categories.filter { it.parentId != null }.groupBy { it.parentId!! } }

    /** The opening balance plus every posted entry. */
    fun balanceOf(sourceId: String): Long {
        val source = sourceById[sourceId] ?: return 0
        val net = records.netCredits[sourceId] ?: 0
        return source.openingBalanceMinor + if (source.isLiability) -net else net
    }

    /** The category and all of its descendants. */
    fun withDescendants(categoryId: String): Set<String> {
        val result = linkedSetOf(categoryId)
        val queue = ArrayDeque(listOf(categoryId))
        while (queue.isNotEmpty()) {
            childrenByCategory[queue.removeFirst()].orEmpty().forEach { if (result.add(it.id)) queue += it.id }
        }
        return result
    }

    fun ancestors(categoryId: String): List<Category> {
        val result = mutableListOf<Category>()
        var current = categoryById[categoryId]?.parentId
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            val c = categoryById[current] ?: break
            result += c
            current = c.parentId
        }
        return result
    }

    /** “Shopping › Electronics”. */
    fun categoryPath(categoryId: String): String {
        val c = categoryById[categoryId] ?: return "Uncategorized"
        return (ancestors(categoryId).reversed().map { it.name } + c.name).joinToString(" › ")
    }

    fun categoryName(categoryId: String?): String = categoryId?.let { categoryById[it]?.name } ?: "Uncategorized"

    /**
     * The purchase that an event relates to: a cashback's purchase, a refund's purchase, a correction's original,
     * or, for a cashback reversal, the purchase behind the reversed reward.
     */
    fun relatedPurchase(event: LedgerEvent, depth: Int = 0): LedgerEvent? {
        if (event.type == TransactionType.PURCHASE) return event
        if (depth > 4) return null
        val parentLink = linksFrom[event.id]?.firstOrNull { it.type in PARENT_LINKS } ?: return null
        return eventById[parentLink.targetId]?.let { relatedPurchase(it, depth + 1) }
    }

    /** The expense an event belongs to directly, or through its related purchase. */
    fun effectiveExpense(event: LedgerEvent): Expense? =
        event.expenseId?.let { expenseById[it] } ?: relatedPurchase(event)?.expenseId?.let { expenseById[it] }

    /** What stands for an expense in lists: the icon that its merchant has, or else that of its category. */
    fun iconOf(expense: Expense?, categoryId: String? = null): RecordIcon? =
        expense?.platformId?.let { platformById[it]?.icon }?.takeUnless { it.isEmpty } ?: categoryIcon(categoryId ?: expense?.categoryIds?.firstOrNull())

    private fun categoryIcon(id: String?): RecordIcon? = id?.let { categoryById[it]?.icon }?.takeUnless { it.isEmpty }

    /** What stands for an item: its own icon, its first photo, or the icon of its category. */
    fun iconOf(item: Item): RecordIcon? =
        item.icon.takeUnless { it.isEmpty }
            ?: item.attachmentIds.firstOrNull { attachmentById[it]?.type == AttachmentType.IMAGE }?.let { RecordIcon(attachmentId = it) }
            ?: categoryIcon(item.catalogCategoryIds.firstOrNull())

    fun attachmentsFor(owner: AttachmentOwner): List<AttachmentRecord> = when (owner.kind) {
        AttachmentOwner.Kind.EXPENSE -> expenseById[owner.id]?.attachmentIds
        AttachmentOwner.Kind.ITEM -> itemById[owner.id]?.attachmentIds
        AttachmentOwner.Kind.TRANSACTION -> eventById[owner.id]?.attachmentIds
        AttachmentOwner.Kind.SOURCE -> sourceAttachments[owner.id]
    }.orEmpty().mapNotNull { attachmentById[it] }

    fun ownersOf(attachmentId: String): List<AttachmentOwner> = buildList {
        items.forEach { if (attachmentId in it.attachmentIds) add(AttachmentOwner(AttachmentOwner.Kind.ITEM, it.id)) }
        expenses.forEach { if (attachmentId in it.attachmentIds) add(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, it.id)) }
        events.forEach { if (attachmentId in it.attachmentIds) add(AttachmentOwner(AttachmentOwner.Kind.TRANSACTION, it.id)) }
        sourceAttachments.forEach { (source, files) -> if (attachmentId in files) add(AttachmentOwner(AttachmentOwner.Kind.SOURCE, source)) }
    }

    /** The events from [start] up to, but not including, [end], newest first. Finding them does not read the others. */
    fun eventsBetween(start: Instant, end: Instant): List<LedgerEvent> {
        // Newest first: the first event before a moment is also where the later ones stop.
        fun firstBefore(moment: Instant): Int {
            var low = 0
            var high = events.size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (events[middle].effectiveInstant.isBefore(moment)) high = middle else low = middle + 1
            }
            return low
        }
        val from = firstBefore(end)
        return events.subList(from, maxOf(from, firstBefore(start)))
    }

    companion object {
        /** Link types whose target is the event's parent for reporting purposes. */
        val PARENT_LINKS = setOf(
            RelationshipType.CASHBACK_FOR, RelationshipType.REFUND_OF, RelationshipType.REVERSAL_OF,
            RelationshipType.ADJUSTMENT_OF, RelationshipType.FEE_FOR, RelationshipType.TAX_ON,
        )

        val EMPTY = LedgerSnapshot(
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
            emptyMap(), emptyMap(), LedgerRecords.of(emptyList(), emptyList(), emptyList()), 0,
        )
    }
}

/** The records that grow with every purchase, with the lookups the reports need. */
class LedgerRecords private constructor(
    val expenses: List<Expense>,
    val events: List<LedgerEvent>,
    val expenseById: Index<Expense>,
    val eventById: Index<LedgerEvent>,
    private val linkById: Index<Link>,
    val linksFrom: Index<List<Link>>,
    val linksTo: Index<List<Link>>,
    val eventsByExpense: Index<List<LedgerEvent>>,
    /** Posted credits minus posted debits, by account. */
    val netCredits: Map<String, Long>,
) {
    /** The same records after some changed. A null value means that the record was deleted. */
    fun with(changedExpenses: Map<String, Expense?>, changedEvents: Map<String, LedgerEvent?>, changedLinks: Map<String, Link?>): LedgerRecords {
        val oldEvents = changedEvents.keys.mapNotNull { eventById[it] }
        val newEvents = changedEvents.values.filterNotNull()
        val oldLinks = changedLinks.keys.mapNotNull { linkById[it] }
        val newLinks = changedLinks.values.filterNotNull()
        val net = HashMap(netCredits)
        oldEvents.forEach { it.addTo(net, -1) }
        newEvents.forEach { it.addTo(net, 1) }
        return LedgerRecords(
            if (changedExpenses.isEmpty()) expenses else expenses.filter { it.id !in changedExpenses } + changedExpenses.values.filterNotNull(),
            if (changedEvents.isEmpty()) events else merge(events.filter { it.id !in changedEvents }, newEvents.sortedWith(NEWEST_FIRST)),
            expenseById.with(changedExpenses), eventById.with(changedEvents), linkById.with(changedLinks),
            linksFrom.regrouped(oldLinks, newLinks, { it.sourceId }, { it.id }), linksTo.regrouped(oldLinks, newLinks, { it.targetId }, { it.id }),
            eventsByExpense.regrouped(oldEvents, newEvents, { it.expenseId }, { it.id }, NEWEST_FIRST), net,
        )
    }

    companion object {
        val NEWEST_FIRST: Comparator<LedgerEvent> = compareByDescending<LedgerEvent> { it.effectiveInstant }.thenBy { it.id }

        fun of(expenses: List<Expense>, events: List<LedgerEvent>, links: List<Link>): LedgerRecords {
            val sorted = events.sortedWith(NEWEST_FIRST)
            val net = HashMap<String, Long>()
            sorted.forEach { it.addTo(net, 1) }
            return LedgerRecords(
                expenses, sorted, Index.of(expenses) { it.id }, Index.of(sorted) { it.id }, Index.of(links) { it.id },
                Index.grouped(links) { it.sourceId }, Index.grouped(links) { it.targetId }, Index.grouped(sorted) { it.expenseId }, net,
            )
        }

        private fun LedgerEvent.addTo(net: MutableMap<String, Long>, times: Int) {
            if (!isPosted) return
            entries.forEach { net[it.sourceId] = (net[it.sourceId] ?: 0) + it.amountMinor * times * if (it.direction == EntryDirection.CREDIT) 1 else -1 }
        }

        private fun merge(old: List<LedgerEvent>, new: List<LedgerEvent>): List<LedgerEvent> {
            val merged = ArrayList<LedgerEvent>(old.size + new.size)
            var next = 0
            for (event in old) {
                while (next < new.size && NEWEST_FIRST.compare(new[next], event) < 0) merged += new[next++]
                merged += event
            }
            while (next < new.size) merged += new[next++]
            return merged
        }
    }
}

/** A lookup by ID that takes a few changes without copying: they sit in a small layer on top of a shared base. */
class Index<V : Any> private constructor(private val base: Map<String, V>, private val changes: Map<String, V?>) {
    operator fun get(id: String): V? = if (changes.isNotEmpty() && changes.containsKey(id)) changes[id] else base[id]

    operator fun contains(id: String): Boolean = get(id) != null

    fun getValue(id: String): V = checkNotNull(get(id)) { "No record $id" }

    fun with(new: Map<String, V?>): Index<V> {
        if (new.isEmpty()) return this
        val merged = changes + new
        if (merged.size < MAX_CHANGES) return Index(base, merged)
        val rebuilt = HashMap(base)
        merged.forEach { (id, value) -> if (value == null) rebuilt.remove(id) else rebuilt[id] = value }
        return Index(rebuilt, emptyMap())
    }

    companion object {
        private const val MAX_CHANGES = 1_000

        private fun <V> table(size: Int) = HashMap<String, V>(size * 4 / 3 + 1)

        fun <V : Any> of(values: List<V>, id: (V) -> String): Index<V> = Index(values.associateByTo(table(values.size), id), emptyMap())

        /** Most groups hold one record, so those get a list of exactly one. */
        fun <V : Any> grouped(values: List<V>, key: (V) -> String?): Index<List<V>> {
            val groups = table<List<V>>(values.size)
            for (value in values) {
                val k = key(value) ?: continue
                val group = groups[k]
                groups[k] = if (group == null) listOf(value) else group + value
            }
            return Index(groups, emptyMap())
        }
    }
}

/** Moves records between groups after they changed from [old] to [new]. */
private fun <V : Any> Index<List<V>>.regrouped(
    old: List<V>, new: List<V>, key: (V) -> String?, id: (V) -> String, order: Comparator<V>? = null,
): Index<List<V>> {
    val gone = old.mapTo(HashSet(), id)
    val added = new.groupBy(key)
    return with((old + new).mapNotNull(key).distinct().associateWith { k ->
        val group = get(k).orEmpty().filter { id(it) !in gone } + added[k].orEmpty()
        (if (order == null) group else group.sortedWith(order)).ifEmpty { null }
    })
}
