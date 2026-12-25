package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AuditAction
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.Currencies
import com.gajjartejas.expenses.core.money.MAX_SAFE_MINOR
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.db.LedgerDb
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Writes reference records (accounts, methods, catalog, budgets, schedules, files) with audit history. */
class RecordsWriter internal constructor(
    private val db: LedgerDb,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val core: LedgerWriter,
) {
    private val accounts get() = db.accountsQueries
    private val catalog get() = db.catalogQueries
    private val expenses get() = db.expensesQueries
    private val planning get() = db.planningQueries
    private val library get() = db.libraryQueries
    private val ledger get() = db.ledgerQueries

    private fun fail(message: String): Nothing = throw LedgerError(message)

    // ---------------------------------------------------------------------------------------------
    // Payment sources

    fun saveSource(draft: SourceDraft): String = core.write {
        val name = draft.name.trim().ifEmpty { fail("Enter a name") }
        if (!Currencies.isValidCode(draft.currency)) fail("Use a three-letter currency code")
        if (kotlin.math.abs(draft.openingBalanceMinor) > MAX_SAFE_MINOR) fail("Opening balance is too large")
        val isCard = draft.type == PaymentSourceType.CREDIT_CARD
        val lastFour = draft.lastFour?.trim()?.ifEmpty { null }
        if (isCard) {
            if (lastFour == null || !Regex("^[0-9]{4}$").matches(lastFour)) fail("Enter the final four card digits only")
        } else if (lastFour != null && !Regex("^[0-9]{2,4}$").matches(lastFour)) {
            fail("Enter only the final digits of the account number")
        }
        listOf(draft.billDay, draft.dueDay).forEach { if (it != null && it !in 1..31) fail("Use a day from 1 to 31") }
        if (draft.creditLimitMinor != null && (draft.creditLimitMinor < 0 || draft.creditLimitMinor > MAX_SAFE_MINOR)) fail("Enter a valid credit limit")
        val ts = core.now()
        val existing = accounts.sourceById(draft.id).executeAsOneOrNull()
        val balanceKind = draft.type.defaultBalanceKind.name
        val icon = stored(draft.icon, existing?.run { RecordIcon(icon, icon_attachment_id) }, ts)
        if (existing == null) {
            accounts.insertSource(
                id = draft.id, name = name, type = draft.type.name, balanceKind = balanceKind, institution = draft.institution?.trim()?.ifEmpty { null },
                masked = lastFour, currency = draft.currency, openingBalance = draft.openingBalanceMinor, creditLimit = draft.creditLimitMinor,
                billDate = draft.billDay?.toLong(), dueDate = draft.dueDay?.toLong(), description = draft.description?.trim()?.ifEmpty { null },
                status = draft.status.name, icon = icon.name, iconAttachmentId = icon.attachmentId, createdAt = ts, updatedAt = ts,
            )
            core.audit(EntityType.PAYMENT_SOURCE, draft.id, AuditAction.CREATED, new = buildJsonObject {
                put("name", name); put("type", draft.type.name); put("currency", draft.currency); put("openingBalanceMinor", draft.openingBalanceMinor)
            })
        } else {
            val hasHistory = accounts.entryCountForSource(draft.id).executeAsOne() > 0 ||
                accounts.allSnapshots().executeAsList().any { it.payment_source_id == draft.id }
            if (hasHistory && existing.currency != draft.currency) fail("The currency is fixed once the account has entries")
            if (hasHistory && existing.balance_kind != balanceKind) fail("The account type cannot switch between funds held and amount owed once it has entries")
            if (hasHistory && existing.opening_balance_minor != draft.openingBalanceMinor) fail("The opening balance is fixed once the account has entries. Record an adjustment instead.")
            accounts.updateSource(
                name = name, type = draft.type.name, institution = draft.institution?.trim()?.ifEmpty { null }, masked = lastFour,
                currency = draft.currency, openingBalance = draft.openingBalanceMinor, creditLimit = draft.creditLimitMinor,
                billDate = draft.billDay?.toLong(), dueDate = draft.dueDay?.toLong(), description = draft.description?.trim()?.ifEmpty { null },
                status = draft.status.name, icon = icon.name, iconAttachmentId = icon.attachmentId, updatedAt = ts, id = draft.id,
            )
            core.audit(
                EntityType.PAYMENT_SOURCE, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("name", existing.name); put("status", existing.status); put("billDay", existing.bill_date); put("dueDay", existing.bill_payment_due_date) },
                new = buildJsonObject { put("name", name); put("status", draft.status.name); put("billDay", draft.billDay); put("dueDay", draft.dueDay) },
            )
        }
        draft.id
    }

    fun setSourceArchived(id: String, archived: Boolean): Unit = core.write {
        val ts = core.now()
        accounts.setSourceArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.PAYMENT_SOURCE, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    fun addSnapshot(draft: SnapshotDraft): String = core.write {
        val source = accounts.sourceById(draft.sourceId).executeAsOneOrNull() ?: fail("Choose an account")
        if (kotlin.math.abs(draft.balanceMinor) > MAX_SAFE_MINOR) fail("Balance is too large")
        val instant = Iso.instant(draft.snapshotInstant)
        if (accounts.allSnapshots().executeAsList().any { it.payment_source_id == source.id && it.snapshot_date == instant }) {
            fail("A snapshot already exists for that moment")
        }
        val ts = core.now()
        accounts.insertSnapshot(draft.id, source.id, draft.balanceMinor, source.currency, instant, draft.description?.trim()?.ifEmpty { null }, ts, ts)
        core.audit(EntityType.SNAPSHOT, draft.id, AuditAction.CREATED, new = buildJsonObject {
            put("sourceId", source.id); put("balanceMinor", draft.balanceMinor); put("snapshotDate", instant)
        }, description = "Observed balance recorded; no ledger movement")
        draft.id
    }

    // ---------------------------------------------------------------------------------------------
    // Payment methods

    fun saveMethod(draft: MethodDraft): String = core.write {
        val name = draft.name.trim().ifEmpty { fail("Enter a name") }
        val ts = core.now()
        val existing = accounts.methodById(draft.id).executeAsOneOrNull()
        val icon = stored(draft.icon, existing?.run { RecordIcon(icon, icon_attachment_id) }, ts)
        if (existing == null) {
            accounts.insertMethod(draft.id, name, draft.type.name, icon.name, icon.attachmentId, ts, ts)
            core.audit(EntityType.PAYMENT_METHOD, draft.id, AuditAction.CREATED, new = buildJsonObject { put("name", name); put("type", draft.type.name) })
        } else {
            if (draft.id == LedgerSeed.UNKNOWN_METHOD_ID && draft.type != PaymentMethodType.UNKNOWN) fail("The Unknown method keeps its type")
            accounts.updateMethod(name, draft.type.name, icon.name, icon.attachmentId, ts, draft.id)
            core.audit(
                EntityType.PAYMENT_METHOD, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("name", existing.name); put("type", existing.type) },
                new = buildJsonObject { put("name", name); put("type", draft.type.name) },
            )
        }
        draft.id
    }

    fun setMethodArchived(id: String, archived: Boolean): Unit = core.write {
        if (id == LedgerSeed.UNKNOWN_METHOD_ID && archived) fail("The Unknown method is used when a method is not recorded and cannot be archived")
        val ts = core.now()
        accounts.setMethodArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.PAYMENT_METHOD, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    // ---------------------------------------------------------------------------------------------
    // Categories and merchants

    fun saveCategory(draft: CategoryDraft): String = core.write {
        val name = draft.name.trim().ifEmpty { fail("Enter a name") }
        draft.parentId?.let { parent ->
            if (parent == draft.id) fail("A category cannot be its own parent")
            // Walk up from the new parent; reaching this category would make a loop.
            var current: String? = parent
            val seen = mutableSetOf<String>()
            while (current != null && seen.add(current)) {
                if (current == draft.id) fail("That parent sits under this category")
                current = catalog.categoryById(current).executeAsOneOrNull()?.parent_id
            }
        }
        val ts = core.now()
        val existing = catalog.categoryById(draft.id).executeAsOneOrNull()
        val icon = stored(draft.icon, existing?.run { RecordIcon(icon, icon_attachment_id) }, ts)
        if (existing == null) {
            catalog.insertCategory(draft.id, name, draft.parentId, draft.type.name, icon.name, icon.attachmentId, draft.color, draft.description?.trim()?.ifEmpty { null }, ts, ts)
            core.audit(EntityType.CATEGORY, draft.id, AuditAction.CREATED, new = buildJsonObject { put("name", name); put("parentId", draft.parentId) })
        } else {
            catalog.updateCategory(name, draft.parentId, draft.type.name, icon.name, icon.attachmentId, draft.color, draft.description?.trim()?.ifEmpty { null }, ts, draft.id)
            core.audit(
                EntityType.CATEGORY, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("name", existing.name); put("parentId", existing.parent_id) },
                new = buildJsonObject { put("name", name); put("parentId", draft.parentId) },
            )
        }
        draft.id
    }

    fun setCategoryArchived(id: String, archived: Boolean): Unit = core.write {
        val ts = core.now()
        catalog.setCategoryArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.CATEGORY, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    fun savePlatform(draft: PlatformDraft): String = core.write {
        val name = draft.name.trim().ifEmpty { fail("Enter a name") }
        val ts = core.now()
        val existing = catalog.platformById(draft.id).executeAsOneOrNull()
        val icon = stored(draft.icon, existing?.run { RecordIcon(icon, logo_attachment_id) }, ts)
        if (existing == null) {
            catalog.insertPlatform(draft.id, name, draft.website?.trim()?.ifEmpty { null }, icon.name, icon.attachmentId, draft.description?.trim()?.ifEmpty { null }, ts, ts)
            core.audit(EntityType.PLATFORM, draft.id, AuditAction.CREATED, new = buildJsonObject { put("name", name); put("website", draft.website) })
        } else {
            catalog.updatePlatform(name, draft.website?.trim()?.ifEmpty { null }, icon.name, icon.attachmentId, draft.description?.trim()?.ifEmpty { null }, ts, draft.id)
            core.audit(
                EntityType.PLATFORM, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("name", existing.name); put("website", existing.website) },
                new = buildJsonObject { put("name", name); put("website", draft.website) },
            )
        }
        draft.id
    }

    fun setPlatformArchived(id: String, archived: Boolean): Unit = core.write {
        val ts = core.now()
        catalog.setPlatformArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.PLATFORM, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    // ---------------------------------------------------------------------------------------------
    // Items

    fun saveItem(draft: ItemDraft): String = core.write {
        val ts = core.now()
        val existing = catalog.itemById(draft.id).executeAsOneOrNull()
        if (existing == null) {
            insertItem(draft, ts)
        } else {
            val name = draft.name.trim().ifEmpty { fail("Enter a name") }
            validateItem(draft)
            catalog.updateItem(
                name = name, company = draft.company?.trim()?.ifEmpty { null }, category = draft.category.name, quantity = draft.quantity,
                weight = draft.weight, weightUnit = draft.weightUnit?.name, size = draft.size, sizeUnit = draft.sizeUnit?.name,
                isVirtual = if (draft.category.isVirtual) 1L else 0L, frequency = draft.classification.frequency.name,
                predictability = draft.classification.predictability.name, necessity = draft.classification.necessity.name,
                description = draft.description?.trim()?.ifEmpty { null }, validUntil = draft.validUntil?.let(Iso::date),
                icon = if (draft.icon == null) existing.icon else draft.icon.name, updatedAt = ts, id = draft.id,
            )
            catalog.deleteItemCategories(draft.id)
            draft.catalogCategoryIds.distinct().forEach { catalog.insertItemCategory(draft.id, it) }
            draft.attachments.forEach { a ->
                insertAttachment(a, ts)
                catalog.insertItemAttachment(ids.next(), draft.id, a.id, ts, ts)
            }
            core.audit(
                EntityType.ITEM, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("name", existing.name); put("category", existing.category) },
                new = buildJsonObject { put("name", name); put("category", draft.category.name) },
            )
        }
        draft.id
    }

    internal fun insertItem(draft: ItemDraft, ts: String) {
        val name = draft.name.trim().ifEmpty { fail("Enter an item name") }
        validateItem(draft)
        catalog.insertItem(
            id = draft.id, name = name, company = draft.company?.trim()?.ifEmpty { null }, category = draft.category.name,
            quantity = draft.quantity, weight = draft.weight, weightUnit = draft.weightUnit?.name, size = draft.size,
            sizeUnit = draft.sizeUnit?.name, isVirtual = if (draft.category.isVirtual) 1L else 0L,
            frequency = draft.classification.frequency.name, predictability = draft.classification.predictability.name,
            necessity = draft.classification.necessity.name, description = draft.description?.trim()?.ifEmpty { null },
            validUntil = draft.validUntil?.let(Iso::date), icon = draft.icon?.name, createdAt = ts, updatedAt = ts,
        )
        draft.catalogCategoryIds.distinct().forEach { catalog.insertItemCategory(draft.id, it) }
        draft.attachments.forEach { a ->
            insertAttachment(a, ts)
            catalog.insertItemAttachment(ids.next(), draft.id, a.id, ts, ts)
        }
        core.audit(EntityType.ITEM, draft.id, AuditAction.CREATED, new = buildJsonObject { put("name", name); put("category", draft.category.name) })
    }

    private fun validateItem(draft: ItemDraft) {
        if (draft.quantity <= 0) fail("Quantity must be above zero")
        if (draft.weight != null && draft.weight <= 0) fail("Weight must be above zero")
        if (draft.size != null && draft.size <= 0) fail("Size must be above zero")
        if ((draft.weight == null) != (draft.weightUnit == null) && draft.weight != null) fail("Choose a unit for the weight")
        if ((draft.size == null) != (draft.sizeUnit == null) && draft.size != null) fail("Choose a unit for the size")
    }

    fun setItemArchived(id: String, archived: Boolean): Unit = core.write {
        val ts = core.now()
        catalog.setItemArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.ITEM, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    // ---------------------------------------------------------------------------------------------
    // Expenses

    /**
     * Edits the descriptive fields of an expense. Choosing a single category also moves each purchase's money
     * to it; with several categories the monetary split is left to Split categories.
     */
    fun editExpense(edit: ExpenseEdit): Unit = core.write {
        val existing = expenses.expenseById(edit.expenseId).executeAsOneOrNull() ?: fail("That expense no longer exists")
        val title = edit.title.trim().ifEmpty { fail("Enter a title") }
        val ts = core.now()
        val platformId = edit.newPlatform?.let { p ->
            catalog.insertPlatform(p.id, p.name.trim().ifEmpty { fail("Enter a merchant name") }, p.website, null, null, null, ts, ts)
            core.audit(EntityType.PLATFORM, p.id, AuditAction.CREATED, new = buildJsonObject { put("name", p.name) })
            p.id
        } ?: edit.platformId
        edit.categoryIds.forEach { catalog.categoryById(it).executeAsOneOrNull() ?: fail("A category no longer exists") }
        val c = edit.classification
        expenses.updateExpense(
            title, Iso.date(edit.date), platformId, c?.frequency?.name, c?.predictability?.name, c?.necessity?.name,
            edit.description?.trim()?.ifEmpty { null }, edit.status.name, edit.isSubscription?.let { if (it) 1L else 0L }, ts, edit.expenseId,
        )
        val previousCategories = expenses.expenseCategoriesFor(edit.expenseId).executeAsList()
        if (previousCategories.toSet() != edit.categoryIds.toSet()) {
            expenses.deleteExpenseCategories(edit.expenseId)
            edit.categoryIds.distinct().forEach { expenses.insertExpenseCategory(edit.expenseId, it) }
            ledger.transactionsForExpense(edit.expenseId).executeAsList().filter { it.type == TransactionType.PURCHASE.name }.forEach { purchase ->
                ledger.deleteTransactionCategories(purchase.id)
                edit.categoryIds.distinct().forEach { ledger.insertTransactionCategory(purchase.id, it) }
                when (edit.categoryIds.size) {
                    0 -> core.writeAllocations(purchase.id, purchase.currency, emptyList(), ts)
                    1 -> core.writeAllocations(purchase.id, purchase.currency, listOf(edit.categoryIds.first() to purchase.amount_minor), ts)
                    else -> Unit
                }
                core.reallocateDependents(purchase.id, ts)
            }
        }
        core.audit(
            EntityType.EXPENSE, edit.expenseId, AuditAction.UPDATED,
            previous = buildJsonObject {
                put("title", existing.title); put("platformId", existing.platform_id); put("necessity", existing.necessity)
                put("categories", previousCategories.joinToString(","))
            },
            new = buildJsonObject {
                put("title", title); put("platformId", platformId); put("necessity", c?.necessity?.name)
                put("categories", edit.categoryIds.joinToString(","))
            },
        )
    }

    /** Hides the expense from ordinary browsing. Posted transactions keep their effect on balances and reports. */
    fun setExpenseArchived(expenseId: String, archived: Boolean): Unit = core.write {
        expenses.expenseById(expenseId).executeAsOneOrNull() ?: fail("That expense no longer exists")
        val ts = core.now()
        expenses.setExpenseArchived(if (archived) ts else null, ts, expenseId)
        core.audit(
            EntityType.EXPENSE, expenseId, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED,
            description = if (archived) "Hidden from browsing; posted totals unchanged" else "Restored to browsing",
        )
    }

    /** Creates a template expense for a recurring schedule. It has no transaction until a payment posts. */
    fun createTemplateExpense(draft: TemplateExpenseDraft, date: LocalDate): String = core.write {
        val ts = core.now()
        val c = draft.classification
        expenses.insertExpense(
            draft.id, draft.title.trim().ifEmpty { fail("Enter a title") }, Iso.date(date), draft.platformId,
            c?.frequency?.name, c?.predictability?.name, c?.necessity?.name, null, ExpenseStatus.PLANNED.name, ts, ts,
            draft.isSubscription?.let { if (it) 1L else 0L },
        )
        draft.categoryIds.forEach { expenses.insertExpenseCategory(draft.id, it) }
        core.audit(EntityType.EXPENSE, draft.id, AuditAction.CREATED, new = buildJsonObject { put("title", draft.title) }, description = "Recurring template")
        draft.id
    }

    // ---------------------------------------------------------------------------------------------
    // Budgets and schedules

    fun saveBudget(draft: BudgetDraft): String = core.write {
        val name = draft.name.trim().ifEmpty { fail("Enter a name") }
        if (draft.amountMinor < 0 || draft.amountMinor > MAX_SAFE_MINOR) fail("Enter a valid limit")
        if (!Currencies.isValidCode(draft.currency)) fail("Use a three-letter currency code")
        runCatching { ZoneId.of(draft.timeZone) }.getOrElse { fail("Choose a valid time zone") }
        if (draft.endDate != null && draft.endDate.isBefore(draft.startDate)) fail("The end date must be on or after the start date")
        if (draft.period == com.gajjartejas.expenses.core.model.BudgetPeriod.CUSTOM && draft.endDate == null) fail("A custom period needs an end date")
        val ts = core.now()
        val existing = planning.budgetById(draft.id).executeAsOneOrNull()
        if (existing == null) {
            planning.insertBudget(
                draft.id, name, draft.amountMinor, draft.currency, draft.categoryId, draft.timeZone, draft.period.name,
                Iso.date(draft.startDate), draft.endDate?.let(Iso::date), if (draft.isActive) 1L else 0L, ts, ts,
            )
            core.audit(EntityType.BUDGET, draft.id, AuditAction.CREATED, new = buildJsonObject { put("name", name); put("amountMinor", draft.amountMinor) })
        } else {
            planning.updateBudget(
                name, draft.amountMinor, draft.currency, draft.categoryId, draft.timeZone, draft.period.name,
                Iso.date(draft.startDate), draft.endDate?.let(Iso::date), if (draft.isActive) 1L else 0L, ts, draft.id,
            )
            core.audit(
                EntityType.BUDGET, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("amountMinor", existing.amount_minor); put("period", existing.period) },
                new = buildJsonObject { put("amountMinor", draft.amountMinor); put("period", draft.period.name) },
            )
        }
        // A budget in a new currency needs pending valuations for posted spending in other currencies.
        if (draft.isActive) {
            ledger.allTransactions().executeAsList()
                .filter { it.type in SPENDING_TYPES.map { t -> t.name } && it.currency != draft.currency }
                .forEach { tx ->
                    val entryCurrencies = ledger.entriesForTransaction(tx.id).executeAsList().map { it.currency }
                    if (draft.currency !in entryCurrencies) ledger.insertValuationIfAbsent(tx.id, draft.currency)
                }
        }
        draft.id
    }

    fun setBudgetArchived(id: String, archived: Boolean): Unit = core.write {
        val ts = core.now()
        planning.setBudgetArchived(if (archived) ts else null, ts, id)
        core.audit(EntityType.BUDGET, id, if (archived) AuditAction.ARCHIVED else AuditAction.RESTORED)
    }

    fun saveRecurring(draft: RecurringDraft): String = core.write {
        core.validateAmount(draft.expectedAmountMinor)
        expenses.expenseById(draft.expenseId).executeAsOneOrNull() ?: fail("Choose the expense this schedule repeats")
        if (draft.frequency == ExpenseFrequency.CUSTOM && (draft.customIntervalDays == null || draft.customIntervalDays <= 0)) fail("Enter the interval in days")
        if (draft.endDate != null && draft.endDate.isBefore(draft.startDate)) fail("The end date must be on or after the start date")
        if (draft.reminderDaysBefore != null && draft.reminderDaysBefore < 0) fail("Reminder days cannot be negative")
        draft.sourceId?.let { accounts.sourceById(it).executeAsOneOrNull() ?: fail("Choose an account") }
        val ts = core.now()
        val existing = planning.recurringById(draft.id).executeAsOneOrNull()
        val interval = if (draft.frequency == ExpenseFrequency.CUSTOM) draft.customIntervalDays?.toLong() else null
        if (existing == null) {
            planning.insertRecurring(
                draft.id, draft.expenseId, draft.expectedAmountMinor, draft.currency, draft.frequency.name, interval,
                Iso.date(draft.startDate), draft.endDate?.let(Iso::date), Iso.date(draft.nextDueDate), draft.sourceId,
                draft.autoRenewal?.let { if (it) 1L else 0L }, draft.status.name, draft.reminderDaysBefore?.toLong(), ts, ts,
            )
            core.audit(EntityType.RECURRING, draft.id, AuditAction.CREATED, new = buildJsonObject {
                put("expenseId", draft.expenseId); put("amountMinor", draft.expectedAmountMinor); put("frequency", draft.frequency.name)
            })
        } else {
            planning.updateRecurring(
                draft.expenseId, draft.expectedAmountMinor, draft.currency, draft.frequency.name, interval,
                Iso.date(draft.startDate), draft.endDate?.let(Iso::date), Iso.date(draft.nextDueDate), draft.sourceId,
                draft.autoRenewal?.let { if (it) 1L else 0L }, draft.status.name, draft.reminderDaysBefore?.toLong(), ts, draft.id,
            )
            core.audit(
                EntityType.RECURRING, draft.id, AuditAction.UPDATED,
                previous = buildJsonObject { put("amountMinor", existing.expected_amount_minor); put("nextDueDate", existing.next_due_date); put("status", existing.status) },
                new = buildJsonObject { put("amountMinor", draft.expectedAmountMinor); put("nextDueDate", Iso.date(draft.nextDueDate)); put("status", draft.status.name) },
            )
        }
        draft.id
    }

    /** Moves a schedule to its next due date after a payment posts. Completes it when the end date passes. */
    fun advanceRecurring(id: String): Unit = core.write {
        val existing = planning.recurringById(id).executeAsOneOrNull() ?: fail("That schedule no longer exists")
        val current = Iso.parseDate(existing.next_due_date)
        val next = RecurrenceMath.next(current, ExpenseFrequency.valueOf(existing.frequency), existing.custom_interval_days?.toInt())
        val end = existing.end_date?.let(Iso::parseDate)
        val status = when {
            ExpenseFrequency.valueOf(existing.frequency) == ExpenseFrequency.ONE_TIME -> RecurringExpenseStatus.COMPLETED
            end != null && next.isAfter(end) -> RecurringExpenseStatus.COMPLETED
            else -> RecurringExpenseStatus.valueOf(existing.status)
        }
        planning.advanceRecurring(Iso.date(next), status.name, core.now(), id)
        core.audit(
            EntityType.RECURRING, id, AuditAction.UPDATED,
            previous = buildJsonObject { put("nextDueDate", existing.next_due_date) },
            new = buildJsonObject { put("nextDueDate", Iso.date(next)); put("status", status.name) },
            description = "Payment recorded",
        )
    }

    /** The icon to store, together with its picture when that is new: as the form left it, or as it was. */
    private fun stored(icon: IconDraft?, before: RecordIcon?, ts: String): RecordIcon {
        if (icon == null) return before ?: RecordIcon.NONE
        val picture = icon.picture ?: return RecordIcon(icon.name, icon.attachmentId)
        insertAttachment(picture, ts)
        return RecordIcon(null, picture.id)
    }

    // ---------------------------------------------------------------------------------------------
    // Attachments

    internal fun insertAttachment(a: DraftAttachment, ts: String) {
        if (library.attachmentById(a.id).executeAsOneOrNull() != null) return
        library.insertAttachment(a.id, a.fileName, a.localPath, a.mimeType, a.type.name, a.sizeBytes, a.checksum, a.thumbnailPath, a.description, a.tag?.name, ts, ts)
        core.audit(EntityType.ATTACHMENT, a.id, AuditAction.CREATED, new = buildJsonObject { put("fileName", a.fileName); put("mimeType", a.mimeType) })
    }

    fun attach(owner: AttachmentOwner, attachment: DraftAttachment): Unit = core.write {
        val ts = core.now()
        insertAttachment(attachment, ts)
        when (owner.kind) {
            AttachmentOwner.Kind.EXPENSE -> expenses.insertExpenseAttachment(ids.next(), owner.id, attachment.id, ts, ts)
            AttachmentOwner.Kind.ITEM -> catalog.insertItemAttachment(ids.next(), owner.id, attachment.id, ts, ts)
            AttachmentOwner.Kind.TRANSACTION -> ledger.insertTransactionAttachment(ids.next(), owner.id, attachment.id, ts, ts)
            AttachmentOwner.Kind.SOURCE -> library.insertSourceAttachment(ids.next(), owner.id, attachment.id, ts, ts)
        }
        core.audit(ownerEntity(owner), owner.id, AuditAction.UPDATED, new = buildJsonObject { put("attachmentAdded", attachment.fileName) })
    }

    fun detach(owner: AttachmentOwner, attachmentId: String): Unit = core.write {
        when (owner.kind) {
            AttachmentOwner.Kind.EXPENSE -> expenses.deleteExpenseAttachment(owner.id, attachmentId)
            AttachmentOwner.Kind.ITEM -> catalog.deleteItemAttachment(owner.id, attachmentId)
            else -> fail("Removing this attachment is not supported")
        }
        core.audit(ownerEntity(owner), owner.id, AuditAction.UPDATED, previous = buildJsonObject { put("attachmentRemoved", attachmentId) })
    }

    /** Says what a document is. */
    fun tagAttachment(attachmentId: String, tag: DocumentTag?): Unit = core.write {
        val existing = library.attachmentById(attachmentId).executeAsOneOrNull() ?: fail("That file no longer exists")
        if (existing.tag == tag?.name) return@write
        library.updateAttachmentTag(tag?.name, core.now(), attachmentId)
        core.audit(EntityType.ATTACHMENT, attachmentId, AuditAction.UPDATED,
            previous = buildJsonObject { put("tag", existing.tag) }, new = buildJsonObject { put("tag", tag?.name) })
    }

    private fun ownerEntity(owner: AttachmentOwner) = when (owner.kind) {
        AttachmentOwner.Kind.EXPENSE -> EntityType.EXPENSE
        AttachmentOwner.Kind.ITEM -> EntityType.ITEM
        AttachmentOwner.Kind.TRANSACTION -> EntityType.TRANSACTION
        AttachmentOwner.Kind.SOURCE -> EntityType.PAYMENT_SOURCE
    }

    // ---------------------------------------------------------------------------------------------

    /** Saves a setting that every synced device follows, because it changes reported totals. */
    fun saveSetting(key: String, value: String): Unit = core.write {
        when (key) {
            SharedSetting.CURRENCY -> if (!Currencies.isValidCode(value)) fail("Use a three-letter currency code")
            SharedSetting.ZONE -> runCatching { ZoneId.of(value) }.getOrElse { fail("Choose a valid time zone") }
            else -> fail("Unknown setting")
        }
        db.syncQueries.saveSetting(key, value, core.now())
    }

    fun ensureDefaults() = core.write { LedgerSeed.ensure(db, core.now()) }
}

object RecurrenceMath {
    fun next(from: LocalDate, frequency: ExpenseFrequency, customDays: Int?): LocalDate = when (frequency) {
        ExpenseFrequency.ONE_TIME -> from
        ExpenseFrequency.DAILY -> from.plusDays(1)
        ExpenseFrequency.WEEKLY -> from.plusWeeks(1)
        ExpenseFrequency.MONTHLY -> from.plusMonths(1)
        ExpenseFrequency.QUARTERLY -> from.plusMonths(3)
        ExpenseFrequency.HALF_YEARLY -> from.plusMonths(6)
        ExpenseFrequency.YEARLY -> from.plusYears(1)
        ExpenseFrequency.CUSTOM -> from.plusDays((customDays ?: 1).toLong())
    }
}
