package com.gajjartejas.expenses.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.AuditAction
import com.gajjartejas.expenses.core.model.AuditEntry
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.IconBadge
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.ScrollingChips
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

internal fun entityLabel(type: String): String = when (type) {
    EntityType.EXPENSE -> "Expense"
    EntityType.TRANSACTION -> "Transaction"
    EntityType.PAYMENT_SOURCE -> "Account"
    EntityType.PAYMENT_METHOD -> "Payment method"
    EntityType.CATEGORY -> "Category"
    EntityType.PLATFORM -> "Merchant"
    EntityType.ITEM -> "Item"
    EntityType.BUDGET -> "Budget"
    EntityType.RECURRING -> "Recurring expense"
    EntityType.SNAPSHOT -> "Balance snapshot"
    EntityType.RELATIONSHIP -> "Link"
    EntityType.ATTACHMENT -> "Attachment"
    else -> type
}

private fun actionIcon(action: AuditAction): ImageVector = when (action) {
    AuditAction.CREATED -> Icons.Outlined.AddCircleOutline
    AuditAction.UPDATED -> Icons.Outlined.Edit
    AuditAction.ARCHIVED -> Icons.Outlined.Archive
    AuditAction.RESTORED -> Icons.Outlined.Unarchive
    AuditAction.RELATIONSHIP_CREATED -> Icons.Outlined.Link
    AuditAction.RELATIONSHIP_REMOVED -> Icons.Outlined.LinkOff
}

/** One readable change line: “Status: Pending → Posted”, or a single value when only one side exists. */
internal data class ChangeLine(val label: String, val previous: String?, val new: String?) {
    val text: String
        get() = when {
            previous != null && new != null -> "$label: $previous → $new"
            new != null -> "$label: $new"
            else -> "$label: $previous (removed)"
        }
}

/**
 * Turns audit JSON into labelled values. Keys ending in Minor become money when the JSON names a currency
 * (or the record has one); IDs resolve to names; enum names and dates read as text.
 */
internal class AuditFormatter(private val snapshot: LedgerSnapshot, private val zone: ZoneId) {
    private val json = Json { ignoreUnknownKeys = true }

    fun entityName(entry: AuditEntry): String? = entityName(entry.entityType, entry.entityId)

    fun entityName(type: String, id: String): String? = when (type) {
        EntityType.EXPENSE -> snapshot.expenseById[id]?.title
        EntityType.TRANSACTION -> snapshot.eventById[id]?.let(::eventText)
        EntityType.PAYMENT_SOURCE -> snapshot.sourceById[id]?.displayName
        EntityType.PAYMENT_METHOD -> snapshot.methodById[id]?.name
        EntityType.CATEGORY -> snapshot.categoryById[id]?.let { snapshot.categoryPath(it.id) }
        EntityType.PLATFORM -> snapshot.platformById[id]?.name
        EntityType.ITEM -> snapshot.itemById[id]?.name
        EntityType.BUDGET -> snapshot.budgets.firstOrNull { it.id == id }?.name
        EntityType.RECURRING -> snapshot.recurring.firstOrNull { it.id == id }?.let { snapshot.expenseById[it.expenseId]?.title }
        EntityType.SNAPSHOT -> snapshot.snapshots.firstOrNull { it.id == id }?.let { s ->
            "${snapshot.sourceById[s.sourceId]?.name ?: "Account"} · ${MoneyFormatter.format(s.balanceMinor, s.currency)}"
        }
        EntityType.ATTACHMENT -> snapshot.attachmentById[id]?.fileName
        else -> null
    }

    private fun eventText(e: com.gajjartejas.expenses.core.model.LedgerEvent): String =
        "${e.type.label} ${MoneyFormatter.format(e.amountMinor, e.currency)}" + (e.description?.let { " · $it" } ?: "")

    /** The currency of the record itself, used when its JSON carries amounts without a currency key. */
    private fun entityCurrency(type: String, id: String): String? = when (type) {
        EntityType.TRANSACTION -> snapshot.eventById[id]?.currency
        EntityType.PAYMENT_SOURCE -> snapshot.sourceById[id]?.currency
        EntityType.SNAPSHOT -> snapshot.snapshots.firstOrNull { it.id == id }?.currency
        EntityType.BUDGET -> snapshot.budgets.firstOrNull { it.id == id }?.currency
        EntityType.RECURRING -> snapshot.recurring.firstOrNull { it.id == id }?.currency
        EntityType.EXPENSE -> snapshot.eventsByExpense[id]?.firstOrNull { it.type == TransactionType.PURCHASE }?.currency
        else -> null
    }

    fun changes(entry: AuditEntry): List<ChangeLine> {
        val previous = parse(entry.previousData)
        val new = parse(entry.newData)
        if (previous == null && new == null) return emptyList()
        val fallbackCurrency = entityCurrency(entry.entityType, entry.entityId)
        val isLink = (new as? JsonObject)?.containsKey("linkId") == true || (previous as? JsonObject)?.containsKey("linkId") == true
        val ctx = Ctx(entry.entityType, isLink)

        if (previous !is JsonObject && new !is JsonObject) {
            // A bare array or value, such as a category split.
            val label = if (entry.description?.contains("split", ignoreCase = true) == true) "Split" else "Value"
            return listOf(
                ChangeLine(label, previous?.let { value("value", it, fallbackCurrency, ctx) }, new?.let { value("value", it, fallbackCurrency, ctx) }),
            )
        }
        val prevObj = previous as? JsonObject ?: JsonObject(emptyMap())
        val newObj = new as? JsonObject ?: JsonObject(emptyMap())
        val prevCurrency = prevObj.string("currency") ?: newObj.string("currency") ?: fallbackCurrency
        val newCurrency = newObj.string("currency") ?: prevObj.string("currency") ?: fallbackCurrency
        val keys = (newObj.keys + prevObj.keys).distinct().filter { it !in HIDDEN_KEYS }
        val bothSides = previous is JsonObject && new is JsonObject
        // Money already shows its currency symbol, so a currency key only matters when it changes.
        val hasMoney = (prevObj.keys + newObj.keys).any { it.endsWith("Minor") }
        return keys.mapNotNull { key ->
            val p = prevObj[key]?.let { value(key, it, prevCurrency, ctx) }
            val n = newObj[key]?.let { value(key, it, newCurrency, ctx) }
            when {
                key == "currency" && hasMoney && !(p != null && n != null && p != n) -> null
                bothSides && p == n -> null
                p == null && n == null -> null
                else -> ChangeLine(keyLabel(key), p, n)
            }
        }
    }

    private data class Ctx(val entityType: String, val isLink: Boolean)

    private fun parse(text: String?): JsonElement? {
        if (text.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull()?.takeIf { it !is JsonNull }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun value(key: String, element: JsonElement, currency: String?, ctx: Ctx): String? = when (element) {
        is JsonNull -> "None"
        is JsonPrimitive -> primitive(key, element, currency, ctx)
        is JsonArray -> array(key, element, currency, ctx)
        is JsonObject -> element.entries.filter { it.key !in HIDDEN_KEYS }.mapNotNull { (k, v) ->
            value(k, v, (element.string("currency") ?: currency), ctx)?.let { "${keyLabel(k)} $it" }
        }.joinToString(", ")
    }

    private fun primitive(key: String, p: JsonPrimitive, currency: String?, ctx: Ctx): String {
        val content = p.content
        if (!p.isString) {
            p.booleanOrNull?.let { return if (it) "Yes" else "No" }
            val number = p.longOrNull
            if (number != null && key.endsWith("Minor")) return if (currency != null) MoneyFormatter.format(number, currency) else number.toString()
            return content
        }
        if (key.endsWith("Minor")) content.toLongOrNull()?.let { n -> return if (currency != null) MoneyFormatter.format(n, currency) else content }
        when (key) {
            "parentId", "categoryId" -> return snapshot.categoryById[content]?.let { snapshot.categoryPath(it.id) } ?: "Deleted category"
            "sourceId" -> return snapshot.sourceById[content]?.displayName ?: "Deleted account"
            "methodId" -> return snapshot.methodById[content]?.name ?: "Deleted method"
            "platformId" -> return snapshot.platformById[content]?.name ?: "Deleted merchant"
            "source", "target", "correctionId" -> return snapshot.eventById[content]?.let(::eventText) ?: "Deleted transaction"
            "attachmentRemoved" -> return snapshot.attachmentById[content]?.fileName ?: content
            "categories" -> return content.split(',').filter { it.isNotBlank() }
                .joinToString(", ") { id -> snapshot.categoryById[id]?.name ?: "Deleted category" }.ifEmpty { "None" }
        }
        enumLabel(key, content, ctx)?.let { return it }
        if (key.endsWith("Date") || key.endsWith("At")) {
            runCatching { Instant.parse(content) }.getOrNull()?.let { return LedgerDates.dateTime(it, zone) }
            runCatching { LocalDate.parse(content) }.getOrNull()?.let { return LedgerDates.day(it) }
        }
        return content
    }

    private fun array(key: String, a: JsonArray, currency: String?, ctx: Ctx): String {
        if (a.isEmpty()) return "None"
        val objects = a.filterIsInstance<JsonObject>()
        if (objects.size == a.size) {
            return objects.joinToString("; ") { o ->
                val c = o.string("currency") ?: currency
                val amount = (o["amountMinor"] as? JsonPrimitive)?.longOrNull?.let { if (c != null) MoneyFormatter.format(it, c) else it.toString() }
                when {
                    o.containsKey("direction") -> listOfNotNull(
                        o.string("direction")?.let { d -> EntryDirection.entries.firstOrNull { it.name == d }?.label ?: d },
                        amount,
                        o.string("sourceId")?.let { snapshot.sourceById[it]?.displayName },
                        o.string("methodId")?.let { snapshot.methodById[it]?.name }?.let { "via $it" },
                    ).joinToString(" ")
                    o.containsKey("categoryId") -> listOfNotNull(o.string("categoryId")?.let { snapshot.categoryName(it) }, amount).joinToString(" ")
                    else -> value(key, o, c, ctx).orEmpty()
                }
            }
        }
        return a.joinToString(", ") { value(key, it, currency, ctx).orEmpty() }
    }

    private fun enumLabel(key: String, value: String, ctx: Ctx): String? {
        fun <E : Enum<E>> find(entries: List<E>, label: (E) -> String) = entries.firstOrNull { it.name == value }?.let(label)
        val specific = when (key) {
            "type" -> when {
                ctx.isLink -> find(RelationshipType.entries) { it.label }
                ctx.entityType == EntityType.TRANSACTION -> find(TransactionType.entries) { it.label }
                ctx.entityType == EntityType.PAYMENT_SOURCE -> find(PaymentSourceType.entries) { it.label }
                ctx.entityType == EntityType.PAYMENT_METHOD -> find(PaymentMethodType.entries) { it.label }
                ctx.entityType == EntityType.CATEGORY -> find(CategoryType.entries) { it.label }
                else -> null
            }
            "status" -> when (ctx.entityType) {
                EntityType.TRANSACTION -> find(TransactionStatus.entries) { it.label }
                EntityType.EXPENSE -> find(ExpenseStatus.entries) { it.label }
                EntityType.PAYMENT_SOURCE -> find(PaymentSourceStatus.entries) { it.label }
                EntityType.RECURRING -> find(RecurringExpenseStatus.entries) { it.label }
                else -> null
            }
            "category" -> find(ItemCategoryType.entries) { it.label }
            "direction" -> find(EntryDirection.entries) { it.label }
            "frequency" -> find(ExpenseFrequency.entries) { it.label }
            "necessity" -> find(ExpenseNecessity.entries) { it.label }
            "predictability" -> find(ExpensePredictability.entries) { it.label }
            "period" -> find(BudgetPeriod.entries) { it.label }
            else -> null
        }
        if (specific != null) return specific
        // Other enum-valued keys read as a phrase: SAVED → Saved. Free text such as names is left alone.
        val enumKey = key == "type" || key == "status" || key.endsWith("Status") || key.endsWith("Type")
        return if (enumKey && value.isNotEmpty() && value.all { it.isUpperCase() || it == '_' || it.isDigit() } && value.any { it.isLetter() }) {
            value.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
        } else null
    }

    companion object {
        private val HIDDEN_KEYS = setOf("linkId")

        private val KEY_LABELS = mapOf(
            "amountMinor" to "Amount", "amountPaidMinor" to "Amount paid", "openingBalanceMinor" to "Opening balance",
            "balanceMinor" to "Balance", "equivalentMinor" to "Saved equivalent", "parentId" to "Parent",
            "platformId" to "Merchant", "sourceId" to "Account", "methodId" to "Paid via", "categoryId" to "Category",
            "source" to "From", "target" to "To", "correctionId" to "Correction", "items" to "Items",
            "billDay" to "Statement day", "dueDay" to "Due day", "category" to "Item type", "valuationStatus" to "Value",
            "attachmentAdded" to "Attachment added", "attachmentRemoved" to "Attachment removed", "entries" to "Entries",
        )

        fun keyLabel(key: String): String = KEY_LABELS[key] ?: key
            .removeSuffix("Minor").removeSuffix("Id")
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .lowercase()
            .replaceFirstChar { it.uppercase() }
    }
}

/**
 * The records whose audit makes up one record's story. An expense also gathers its transactions and the events linked to
 * them, so creation, posting and a later cashback link read as one story.
 */
private fun recordsInStory(snapshot: LedgerSnapshot, entityType: String, entityId: String): Set<Pair<String, String>> {
    val keys = mutableSetOf(entityType to entityId)
    if (entityType == EntityType.EXPENSE) {
        val queue = ArrayDeque(snapshot.eventsByExpense[entityId].orEmpty().map { it.id to 0 })
        val seen = mutableSetOf<String>()
        while (queue.isNotEmpty()) {
            val (eventId, depth) = queue.removeFirst()
            if (!seen.add(eventId)) continue
            keys += EntityType.TRANSACTION to eventId
            if (depth < 2) snapshot.linksTo[eventId].orEmpty().forEach { link ->
                keys += EntityType.RELATIONSHIP to link.id
                queue += link.sourceId to depth + 1
            }
        }
        snapshot.expenseById[entityId]?.attachmentIds?.forEach { keys += EntityType.ATTACHMENT to it }
    }
    return keys
}

/** In time order, with each link shown once. */
private fun List<AuditEntry>.asStory(): List<AuditEntry> {
    val entityOrder = listOf(EntityType.EXPENSE, EntityType.TRANSACTION)
    return sortedWith(
        compareBy<AuditEntry> { it.createdAt }
            .thenBy { it.action.ordinal }
            .thenBy { entityOrder.indexOf(it.entityType).let { i -> if (i < 0) entityOrder.size else i } },
    ).dedupeLinks()
}

/** A link is audited on both of its transactions; keep one copy. */
private fun List<AuditEntry>.dedupeLinks(): List<AuditEntry> {
    val seen = mutableSetOf<String>()
    return filter { e ->
        if (e.action != AuditAction.RELATIONSHIP_CREATED && e.action != AuditAction.RELATIONSHIP_REMOVED) true
        else seen.add("${e.action}|${e.newData}|${e.previousData}|${e.createdAt}")
    }
}

private class Audit(val entries: List<AuditEntry>, val counts: Map<String, Int>)

private const val AUDIT_STEP = 50

/** 54 · Audit history: one record's changes oldest first, or every change newest first. */
@Composable
fun AuditHistoryScreen(nav: NavController, entityType: String?, entityId: String?) {
    val log = LocalAppContainer.current.ledger.audit
    val engine = rememberEngine()
    val settings = rememberSettings()
    var typeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var limit by rememberSaveable { mutableIntStateOf(AUDIT_STEP) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val single = entityType != null && entityId != null
    val formatter = remember(snapshot, settings.zone) { AuditFormatter(snapshot, settings.zone) }
    val audit = produceState<Audit?>(null, snapshot, entityType, entityId, typeFilter, limit) {
        value = if (entityType != null && entityId != null) Audit(log.about(recordsInStory(snapshot, entityType, entityId)).asStory(), emptyMap())
        else Audit(log.newest(typeFilter, limit), log.counts())
    }.value ?: run { Loading(); return }
    val types = remember(audit) { audit.counts.keys.sortedBy(::entityLabel) }
    val visible = audit.entries
    val total = if (single) visible.size else typeFilter?.let { audit.counts[it] ?: 0 } ?: audit.counts.values.sum()
    val grouped = remember(visible, settings.zone) { visible.groupBy { LedgerDates.localDate(it.createdAt, settings.zone) } }
    val recordName = if (single) formatter.entityName(entityType, entityId) else null

    LedgerScaffold(
        title = "Audit history",
        context = if (single) {
            listOfNotNull(entityLabel(entityType), recordName).joinToString(" · ") + " · oldest first"
        } else {
            "${plural(audit.counts.values.sum(), "recorded change")} · newest first · ${settings.zone.id}"
        },
        onBack = { nav.popBackStack() },
    ) {
        if (single && entityType == EntityType.EXPENSE) {
            item(key = "scope") {
                InfoBanner("Includes the expense’s payments and the credits linked to them, such as cashback.", icon = Icons.Outlined.History)
            }
        }
        if (!single && types.size > 1) {
            item(key = "filter") {
                ScrollingChips(
                    options = listOf<String?>(null) + types,
                    selected = setOf(typeFilter),
                    label = { it?.let(::entityLabel) ?: "All records" },
                    onToggle = { typeFilter = if (typeFilter == it) null else it; limit = AUDIT_STEP },
                )
            }
        }
        if (visible.isEmpty()) {
            item(key = "empty") {
                EmptyState(Icons.Outlined.History, "No recorded changes", if (single) "Changes to this record will appear here." else "Changes appear here as you add and edit records.")
            }
        }
        grouped.forEach { (date, dayEntries) ->
            item(key = "d-$date") { SectionHeader(LedgerDates.dayWithWeekday(date)) }
            item(key = "g-$date") {
                RowGroup {
                    dayEntries.forEachIndexed { i, entry ->
                        if (i > 0) GroupDivider()
                        AuditRow(
                            entry = entry,
                            formatter = formatter,
                            zone = settings.zone,
                            showEntity = !single || entry.entityType != entityType || entry.entityId != entityId,
                            onClick = if (single) null else ({ nav.navigate(AuditHistoryRoute(entry.entityType, entry.entityId)) }),
                        )
                    }
                }
            }
        }
        if (visible.size < total) {
            item(key = "more") {
                TextButton(onClick = { limit += AUDIT_STEP }, modifier = Modifier.fillMaxWidth()) { Text("Show more · ${visible.size} of $total") }
            }
        }
    }
}

@Composable
private fun AuditRow(entry: AuditEntry, formatter: AuditFormatter, zone: ZoneId, showEntity: Boolean, onClick: (() -> Unit)?) {
    val changes = remember(entry, formatter) { formatter.changes(entry) }
    val entity = remember(entry, formatter) {
        listOfNotNull(entityLabel(entry.entityType), formatter.entityName(entry) ?: "Removed record").joinToString(" · ")
    }
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        IconBadge(actionIcon(entry.action), container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.action.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(LedgerDates.time(entry.createdAt, zone), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!entry.description.isNullOrBlank()) {
                Text(entry.description, style = MaterialTheme.typography.bodyMedium)
            }
            if (showEntity) {
                Text(entity, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            changes.forEach { change ->
                Text(change.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
