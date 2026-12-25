package com.gajjartejas.expenses.feature.purchase

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gajjartejas.expenses.AppContainer
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.Item
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.MeasurementUnit
import com.gajjartejas.expenses.core.model.enumOrNull
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.money.ParseResult
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.ledger.ItemDraft
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.PurchaseDraft
import com.gajjartejas.expenses.ledger.PurchaseLine
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SavedAttachment(
    val id: String,
    val fileName: String,
    val localPath: String,
    val mimeType: String,
    val type: String,
    val sizeBytes: Long,
    val checksum: String?,
    val thumbnailPath: String?,
    val tag: String? = null,
) {
    val label: String get() = DocumentTag.of(tag)?.label ?: AttachmentType.valueOf(type).label

    fun toDraft() = DraftAttachment(
        id, fileName, localPath, mimeType, AttachmentType.valueOf(type), sizeBytes, checksum, thumbnailPath, tag = DocumentTag.of(tag),
    )

    companion object {
        fun of(d: DraftAttachment) = SavedAttachment(d.id, d.fileName, d.localPath, d.mimeType, d.type.name, d.sizeBytes, d.checksum, d.thumbnailPath, d.tag?.name)
    }
}

/** One item line in the unsaved purchase. New items are created together with the purchase. */
@Serializable
data class DraftLine(
    val itemId: String,
    val isNew: Boolean,
    val name: String = "",
    val company: String = "",
    val itemType: String = ItemCategoryType.PHYSICAL.name,
    val catalogCategoryId: String? = null,
    val frequency: String = ExpenseFrequency.ONE_TIME.name,
    val predictability: String = ExpensePredictability.PLANNED.name,
    val necessity: String = ExpenseNecessity.IMPORTANT.name,
    val weightText: String = "",
    val weightUnit: String? = null,
    val sizeText: String = "",
    val sizeUnit: String? = null,
    val description: String = "",
    val photos: List<SavedAttachment> = emptyList(),
    val quantityText: String = "1",
    val unitPriceText: String = "",
    val discountText: String = "",
    val notes: String = "",
    val icon: String? = null,
) {
    val quantity: Double? get() = quantityText.replace(",", "").toDoubleOrNull()?.takeIf { it > 0 }
    fun unitPrice(currency: String): Long? = MoneyParser.parseOrNull(unitPriceText, currency, allowZero = true)
    fun discount(currency: String): Long? = if (discountText.isBlank()) 0L else MoneyParser.parseOrNull(discountText, currency, allowZero = true)
    fun total(currency: String): Long? {
        val q = quantity ?: return null
        return LineMath.lineTotal(q, unitPrice(currency) ?: return null, discount(currency) ?: return null)
    }

    fun classification() = Classification(ExpenseFrequency.valueOf(frequency), ExpensePredictability.valueOf(predictability), ExpenseNecessity.valueOf(necessity))

    companion object {
        fun fromCatalog(item: Item) = DraftLine(
            itemId = item.id, isNew = false, name = item.name, company = item.company.orEmpty(), itemType = item.category.name,
            catalogCategoryId = item.catalogCategoryIds.firstOrNull(), frequency = item.classification.frequency.name,
            predictability = item.classification.predictability.name, necessity = item.classification.necessity.name,
            weightText = item.weight?.let(LineMath::formatQuantity).orEmpty(), weightUnit = item.weightUnit?.name,
            sizeText = item.size?.let(LineMath::formatQuantity).orEmpty(), sizeUnit = item.sizeUnit?.name,
            description = item.description.orEmpty(), icon = item.icon.name,
        )
    }
}

@Serializable
data class ExpenseDraftState(
    val expenseId: String,
    val transactionId: String,
    val entryId: String,
    val amountText: String = "",
    val currency: String = "INR",
    val date: String,
    val posted: Boolean = true,
    val title: String = "",
    val platformId: String? = null,
    val sourceId: String? = null,
    val methodId: String? = null,
    val billedAmountText: String = "",
    val description: String = "",
    val categoryId: String? = null,
    val necessity: String? = null,
    val frequency: String = ExpenseFrequency.ONE_TIME.name,
    val predictability: String = ExpensePredictability.PLANNED.name,
    val isSubscription: Boolean? = null,
    val lines: List<DraftLine> = emptyList(),
    val receipts: List<SavedAttachment> = emptyList(),
    val recurringId: String? = null,
    val saved: Boolean = false,
) {
    val localDate: LocalDate get() = Iso.parseDate(date)
    fun amount(): ParseResult = MoneyParser.parse(amountText, currency)
    fun amountMinor(): Long? = (amount() as? ParseResult.Ok)?.minor
    fun itemsTotal(): Long? = if (lines.isEmpty()) null else lines.map { it.total(currency) }.takeIf { t -> t.all { it != null } }?.sumOf { it!! }
    fun allAttachments() = receipts + lines.flatMap { it.photos }
}

/** Validation messages for the first step of the flow. */
data class FormErrors(val amount: String? = null, val title: String? = null, val source: String? = null, val billed: String? = null) {
    val isValid get() = amount == null && title == null && source == null && billed == null
}

/**
 * Holds the unsaved purchase across the add-expense screens (10–15). The draft survives process death in
 * [SavedStateHandle]. Nothing reaches the database until Save expense, which writes the expense, items,
 * attachment metadata, allocations, purchase and entry in one transaction.
 */
class AddExpenseViewModel(
    private val container: AppContainer,
    private val handle: SavedStateHandle,
    recurringId: String?,
) : ViewModel() {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(restore() ?: fresh(recurringId))
    val state: StateFlow<ExpenseDraftState> = _state.asStateFlow()

    init {
        persist()
        if (recurringId != null && handle.get<Boolean>("prefilled") != true) {
            viewModelScope.launch {
                val snapshot = container.ledger.snapshot.filterNotNull().first()
                prefillFromSchedule(snapshot, recurringId)
                handle["prefilled"] = true
            }
        } else if (_state.value.sourceId == null) {
            viewModelScope.launch {
                val snapshot = container.ledger.snapshot.filterNotNull().first()
                // Default to the most recently used account.
                val recent = snapshot.events.maxByOrNull { it.createdAt }?.entries?.firstOrNull()?.sourceId
                    ?: snapshot.sources.firstOrNull { it.isUsable }?.id
                if (_state.value.sourceId == null && recent != null) update { it.copy(sourceId = recent, currency = snapshot.sourceById[recent]?.currency ?: it.currency) }
            }
        }
    }

    private fun restore(): ExpenseDraftState? = handle.get<String>("draft")?.let { runCatching { json.decodeFromString<ExpenseDraftState>(it) }.getOrNull() }

    private fun fresh(recurringId: String?): ExpenseDraftState {
        val settings = container.settings.settings.value
        val today = LedgerDates.localDate(container.clock.now(), settings.zone)
        return ExpenseDraftState(
            expenseId = container.newId(), transactionId = container.newId(), entryId = container.newId(),
            currency = settings.reportingCurrency, date = Iso.date(today), recurringId = recurringId,
        )
    }

    private fun prefillFromSchedule(snapshot: LedgerSnapshot, recurringId: String) {
        val schedule = snapshot.recurring.firstOrNull { it.id == recurringId } ?: return
        val template = snapshot.expenseById[schedule.expenseId]
        update {
            it.copy(
                amountText = com.gajjartejas.expenses.core.money.MoneyFormatter.toInput(schedule.expectedAmountMinor, schedule.currency),
                currency = schedule.currency,
                date = Iso.date(schedule.nextDueDate),
                title = template?.title ?: it.title,
                platformId = template?.platformId,
                sourceId = schedule.sourceId ?: it.sourceId,
                categoryId = template?.categoryIds?.firstOrNull(),
                necessity = template?.classification?.necessity?.name,
                frequency = template?.classification?.frequency?.name ?: schedule.frequency.name,
                predictability = template?.classification?.predictability?.name ?: ExpensePredictability.PLANNED.name,
                isSubscription = template?.isSubscription,
            )
        }
    }

    private fun persist() { handle["draft"] = json.encodeToString(ExpenseDraftState.serializer(), _state.value) }

    fun update(transform: (ExpenseDraftState) -> ExpenseDraftState) {
        _state.value = transform(_state.value)
        persist()
    }

    fun validateForm(snapshot: LedgerSnapshot): FormErrors {
        val s = _state.value
        val amountError = (s.amount() as? ParseResult.Error)?.message
        val source = s.sourceId?.let { snapshot.sourceById[it] }
        val title = s.title.ifBlank { merchantName(snapshot) }
        val billedError = if (source != null && source.currency != s.currency) {
            (MoneyParser.parse(s.billedAmountText, source.currency) as? ParseResult.Error)?.message?.let { "Amount billed: $it" }
        } else null
        return FormErrors(
            amount = amountError,
            title = if (title.isNullOrBlank()) "Enter a title or choose a merchant" else null,
            source = if (source == null) "Choose the account that paid" else null,
            billed = billedError,
        )
    }

    fun merchantName(snapshot: LedgerSnapshot): String? {
        return _state.value.platformId?.let { snapshot.platformById[it]?.name }
    }

    fun upsertLine(index: Int, line: DraftLine): Int {
        var result = index
        update { s ->
            val lines = s.lines.toMutableList()
            if (index in lines.indices) lines[index] = line else { lines += line; result = lines.lastIndex }
            s.copy(lines = lines)
        }
        return result
    }

    /** Removing an item edits only the unsaved draft. */
    fun removeLine(index: Int) {
        val removed = _state.value.lines.getOrNull(index) ?: return
        update { s -> s.copy(lines = s.lines.filterIndexed { i, _ -> i != index }) }
        if (removed.photos.isNotEmpty()) discard(removed.photos)
    }

    fun useItemsTotal() {
        val total = _state.value.itemsTotal() ?: return
        update { it.copy(amountText = com.gajjartejas.expenses.core.money.MoneyFormatter.toInput(total, it.currency)) }
    }

    fun addReceipt(attachment: DraftAttachment) = update { it.copy(receipts = it.receipts + SavedAttachment.of(attachment)) }

    fun tagReceipt(id: String, tag: DocumentTag?) =
        update { s -> s.copy(receipts = s.receipts.map { if (it.id == id) it.copy(tag = tag?.name) else it }) }

    fun removeReceipt(id: String) {
        val removed = _state.value.receipts.filter { it.id == id }
        update { s -> s.copy(receipts = s.receipts.filterNot { it.id == id }) }
        discard(removed)
    }

    private fun discard(files: List<SavedAttachment>) {
        container.scope.launch { container.files.discard(files.map { it.toDraft() }) }
    }

    fun buildDraft(snapshot: LedgerSnapshot): PurchaseDraft {
        val s = _state.value
        val zone = container.settings.settings.value.zone
        val instant = LedgerDates.instantFor(s.localDate, zone, container.clock.now())
        val source = snapshot.sourceById[s.sourceId] ?: throw com.gajjartejas.expenses.ledger.LedgerError("Choose the account that paid")
        val amount = s.amountMinor() ?: throw com.gajjartejas.expenses.ledger.LedgerError("Enter the amount paid")
        val title = s.title.trim().ifEmpty { merchantName(snapshot) ?: "" }
        val classification = s.necessity?.let {
            Classification(ExpenseFrequency.valueOf(s.frequency), ExpensePredictability.valueOf(s.predictability), ExpenseNecessity.valueOf(it))
        }
        return PurchaseDraft(
            expenseId = s.expenseId, transactionId = s.transactionId, entryId = s.entryId, title = title, date = s.localDate,
            amountMinor = amount, currency = s.currency,
            posting = if (s.posted) Posting.posted(instant) else Posting.pending(instant),
            sourceId = source.id, methodId = s.methodId,
            billedAmountMinor = if (source.currency != s.currency) MoneyParser.parseOrNull(s.billedAmountText, source.currency) else null,
            platformId = s.platformId, description = s.description,
            categoryIds = listOfNotNull(s.categoryId), classification = classification, isSubscription = s.isSubscription,
            lines = s.lines.map { line ->
                PurchaseLine(
                    itemId = line.itemId,
                    newItem = if (line.isNew) ItemDraft(
                        id = line.itemId, name = line.name, company = line.company.ifBlank { null },
                        category = ItemCategoryType.valueOf(line.itemType), catalogCategoryIds = listOfNotNull(line.catalogCategoryId),
                        classification = line.classification(),
                        weight = line.weightText.toDoubleOrNull(), weightUnit = enumOrNull<MeasurementUnit>(line.weightUnit).takeIf { line.weightText.isNotBlank() },
                        size = line.sizeText.toDoubleOrNull(), sizeUnit = enumOrNull<MeasurementUnit>(line.sizeUnit).takeIf { line.sizeText.isNotBlank() },
                        description = line.description.ifBlank { null }, attachments = line.photos.map { it.toDraft() }, icon = IconDraft(line.icon),
                    ) else null,
                    quantity = line.quantity ?: 0.0,
                    unitPriceMinor = line.unitPrice(s.currency),
                    discountMinor = line.discount(s.currency)?.takeIf { it > 0 },
                    notes = line.notes.ifBlank { null },
                )
            },
            attachments = s.receipts.map { it.toDraft() },
        )
    }

    /** Commits everything at once. Calls [onSaved] with the expense ID. */
    fun save(snapshot: LedgerSnapshot, run: (suspend AppContainer.() -> Result<String>, (String) -> Unit) -> Unit, onSaved: (String) -> Unit) {
        val draft = runCatching { buildDraft(snapshot) }
        val recurringId = _state.value.recurringId
        run({
            draft.fold(
                onSuccess = { d ->
                    ledger.write {
                        atomically {
                            // A retried save finds the purchase already posted and must not advance the schedule again.
                            val isNew = !eventExists(d.transactionId)
                            val id = postPurchase(d)
                            if (isNew && recurringId != null) records.advanceRecurring(recurringId)
                            id
                        }
                    }
                },
                onFailure = { Result.failure(it) },
            )
        }) { id ->
            update { it.copy(saved = true) }
            onSaved(id)
        }
    }

    override fun onCleared() {
        // Leaving without saving: delete copied files so no partial purchase remains.
        val s = _state.value
        if (!s.saved) {
            val files = s.allAttachments().map { it.toDraft() }
            if (files.isNotEmpty()) container.scope.launch { container.files.discard(files) }
        }
    }
}
