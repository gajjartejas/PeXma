package com.example.expenses.feature.insights.recurring

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.example.expenses.core.model.ExpenseFrequency
import com.example.expenses.core.model.ExpenseStatus
import com.example.expenses.core.model.RecurringExpense
import com.example.expenses.core.model.RecurringExpenseStatus
import com.example.expenses.core.model.TransactionType
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.MoneyParser
import com.example.expenses.core.money.ParseResult
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.LedgerIcons
import com.example.expenses.core.ui.components.AmountField
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.BottomActionBar
import com.example.expenses.core.ui.components.DateField
import com.example.expenses.core.ui.components.DetailRow
import com.example.expenses.core.ui.components.EmptyState
import com.example.expenses.core.ui.components.FormScaffold
import com.example.expenses.core.ui.components.GroupDivider
import com.example.expenses.core.ui.components.IconBadge
import com.example.expenses.core.ui.components.InfoBanner
import com.example.expenses.core.ui.components.LedgerCard
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.LedgerScaffold
import com.example.expenses.core.ui.components.LedgerTextField
import com.example.expenses.core.ui.components.Loading
import com.example.expenses.core.ui.components.Option
import com.example.expenses.core.ui.components.PairedFields
import com.example.expenses.core.ui.components.PickerField
import com.example.expenses.core.ui.components.PrimaryButton
import com.example.expenses.core.ui.components.RowGroup
import com.example.expenses.core.ui.components.SecondaryButton
import com.example.expenses.core.ui.components.SectionHeader
import com.example.expenses.core.ui.components.StatusPill
import com.example.expenses.core.ui.components.SummaryCard
import com.example.expenses.core.ui.components.currencyOptions
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.LedgerSnapshot
import com.example.expenses.feature.common.rememberEngine
import com.example.expenses.feature.common.rememberSettings
import com.example.expenses.feature.common.rememberStableId
import com.example.expenses.feature.common.rememberSubmitter
import com.example.expenses.feature.common.today
import com.example.expenses.feature.insights.RecurringReminders
import com.example.expenses.feature.insights.dueLabel
import com.example.expenses.feature.insights.frequencyLabel
import com.example.expenses.feature.insights.isOverdue
import com.example.expenses.feature.insights.plural
import com.example.expenses.feature.insights.reminderLabel
import com.example.expenses.feature.insights.scheduleTiming
import com.example.expenses.ledger.RecordsWriter
import com.example.expenses.ledger.RecurrenceMath
import com.example.expenses.ledger.RecurringDraft
import com.example.expenses.ledger.TemplateExpenseDraft
import com.example.expenses.navigation.AddExpenseGraph
import com.example.expenses.navigation.EditRecurringRoute
import com.example.expenses.navigation.ExpenseDetailsRoute
import com.example.expenses.navigation.RecurringDetailsRoute
import java.time.LocalDate

private const val EXPECTATION_NOTE = "A scheduled amount is an expectation. It becomes spending only when a payment posts."

private fun templateTitle(snapshot: LedgerSnapshot, schedule: RecurringExpense) =
    snapshot.expenseById[schedule.expenseId]?.title ?: "Recurring expense"

private fun accountLabel(snapshot: LedgerSnapshot, sourceId: String?) =
    sourceId?.let { snapshot.sourceById[it]?.displayName } ?: "No account set"

private fun RecurringExpense.toDraft(status: RecurringExpenseStatus = this.status) = RecurringDraft(
    id = id, expenseId = expenseId, expectedAmountMinor = expectedAmountMinor, currency = currency, frequency = frequency,
    customIntervalDays = customIntervalDays, startDate = startDate, endDate = endDate, nextDueDate = nextDueDate,
    sourceId = sourceId, autoRenewal = autoRenewal, status = status, reminderDaysBefore = reminderDaysBefore,
)

private val ENDED = setOf(RecurringExpenseStatus.COMPLETED, RecurringExpenseStatus.CANCELLED)

@Composable
private fun StatusChip(schedule: RecurringExpense, today: LocalDate) {
    val text = scheduleTiming(schedule, today)
    if (isOverdue(schedule, today)) {
        StatusPill(text, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer)
    } else {
        StatusPill(text)
    }
}

// -------------------------------------------------------------------------------------------------
// 45 · Recurring expenses

/** 45 · Recurring expenses: upcoming expected payments ordered by next due date. */
@Composable
fun RecurringScreen(nav: NavController) {
    val engine = rememberEngine()
    val today = today()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val (current, ended) = remember(snapshot) {
        snapshot.recurring.sortedWith(compareBy<RecurringExpense> { it.nextDueDate }.thenBy { templateTitle(snapshot, it).lowercase() })
            .partition { it.status !in ENDED }
    }

    LedgerScaffold(
        title = "Recurring expenses",
        context = if (current.isEmpty()) "Expected payments and their due dates" else "${plural(current.size, "schedule")} · next due first",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate(EditRecurringRoute()) },
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("Add recurrence") },
            )
        },
    ) {
        item(key = "info") { InfoBanner(EXPECTATION_NOTE, icon = Icons.Outlined.Info) }
        if (current.isEmpty() && ended.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.EventRepeat, "No recurring expenses",
                    "Add a subscription, rent or another regular payment to see when it is due.",
                )
            }
        }
        current.forEach { schedule -> item(key = schedule.id) { ScheduleCard(schedule, snapshot, today) { nav.navigate(RecurringDetailsRoute(schedule.id)) } } }
        if (ended.isNotEmpty()) {
            item(key = "ended-h") { SectionHeader("Ended") }
            ended.forEach { schedule -> item(key = schedule.id) { ScheduleCard(schedule, snapshot, today) { nav.navigate(RecurringDetailsRoute(schedule.id)) } } }
        }
    }
}

@Composable
private fun ScheduleCard(schedule: RecurringExpense, snapshot: LedgerSnapshot, today: LocalDate, onClick: () -> Unit) {
    val expense = snapshot.expenseById[schedule.expenseId]
    val title = templateTitle(snapshot, schedule)
    val icon = expense?.categoryIds?.firstOrNull()?.let { snapshot.categoryById[it] }?.let { LedgerIcons.category(it.icon) } ?: Icons.Outlined.EventRepeat
    val timing = scheduleTiming(schedule, today)
    val description = "$title, expected ${MoneyFormatter.format(schedule.expected)}, " +
        "${frequencyLabel(schedule.frequency, schedule.customIntervalDays)}, next due ${LedgerDates.day(schedule.nextDueDate)}, $timing, " +
        accountLabel(snapshot, schedule.sourceId)
    LedgerCard {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = description }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconBadge(icon)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${frequencyLabel(schedule.frequency, schedule.customIntervalDays)} · ${accountLabel(snapshot, schedule.sourceId)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(MoneyFormatter.format(schedule.expected), style = MaterialTheme.typography.bodyLarge)
                    Text("Expected", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.padding(start = 54.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(schedule, today)
                if (schedule.status !in ENDED) {
                    Text(
                        "Next ${LedgerDates.day(schedule.nextDueDate)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 46 · Recurring details

/** 46 · Recurring details: the schedule's expectation, timing, funding account and reminder. */
@Composable
fun RecurringDetailsScreen(nav: NavController, recurringId: String) {
    val engine = rememberEngine()
    val today = today()
    val submitter = rememberSubmitter()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val schedule = snapshot.recurring.firstOrNull { it.id == recurringId }
    if (schedule == null) {
        LedgerScaffold(title = "Recurring expense", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.EventRepeat, "Schedule not found", "It may have been removed.") }
        }
        return
    }
    val expense = snapshot.expenseById[schedule.expenseId]
    val title = templateTitle(snapshot, schedule)
    val colors = LedgerTheme.colors
    val payments = remember(snapshot, schedule.expenseId) {
        snapshot.eventsByExpense[schedule.expenseId].orEmpty()
            .filter { it.type == TransactionType.PURCHASE && it.isPosted }
            .sortedByDescending { it.effectiveInstant }
    }
    val canRecord = schedule.status !in ENDED

    LedgerScaffold(
        title = title,
        context = "${frequencyLabel(schedule.frequency, schedule.customIntervalDays)} · ${schedule.status.label}",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        actions = {
            IconButton(onClick = { nav.navigate(EditRecurringRoute(schedule.id)) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit schedule") }
        },
        bottomBar = {
            BottomActionBar {
                when (schedule.status) {
                    RecurringExpenseStatus.ACTIVE -> SecondaryButton("Pause", modifier = Modifier.weight(1f), onClick = {
                        submitter.run({ ledger.records { saveRecurring(schedule.toDraft(RecurringExpenseStatus.PAUSED)) } }) { submitter.message("Schedule paused") }
                    })
                    RecurringExpenseStatus.PAUSED -> SecondaryButton("Resume", modifier = Modifier.weight(1f), onClick = {
                        submitter.run({ ledger.records { saveRecurring(schedule.toDraft(RecurringExpenseStatus.ACTIVE)) } }) { submitter.message("Schedule resumed") }
                    })
                    else -> SecondaryButton("Edit schedule", modifier = Modifier.weight(1f), onClick = { nav.navigate(EditRecurringRoute(schedule.id)) })
                }
                PrimaryButton(
                    "Record payment", enabled = canRecord && !submitter.busy, modifier = Modifier.weight(1f),
                    onClick = { nav.navigate(AddExpenseGraph(recurringId = schedule.id)) },
                )
            }
        },
    ) {
        item(key = "summary") {
            SummaryCard {
                Text("Expected amount", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
                Text(MoneyFormatter.format(schedule.expected), style = MaterialTheme.typography.displaySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (schedule.status in ENDED) "Last due ${LedgerDates.day(schedule.nextDueDate)}" else "Next due ${LedgerDates.day(schedule.nextDueDate)}",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSummarySurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    StatusChip(schedule, today)
                }
            }
        }
        item(key = "info") { InfoBanner(EXPECTATION_NOTE, icon = Icons.Outlined.Info) }
        item(key = "schedule-h") { SectionHeader("Schedule") }
        item(key = "schedule") {
            RowGroup {
                DetailRow("Frequency", frequencyLabel(schedule.frequency, schedule.customIntervalDays))
                GroupDivider()
                DetailRow("Next due", "${LedgerDates.day(schedule.nextDueDate)} · ${dueLabel(schedule.nextDueDate, today)}")
                GroupDivider()
                DetailRow("Starts", LedgerDates.day(schedule.startDate))
                GroupDivider()
                DetailRow("Ends", schedule.endDate?.let(LedgerDates::day) ?: "No end date")
                GroupDivider()
                DetailRow("Funding account", accountLabel(snapshot, schedule.sourceId))
                GroupDivider()
                DetailRow("Reminder", reminderLabel(schedule.reminderDaysBefore))
                GroupDivider()
                DetailRow("Auto-renewal", when (schedule.autoRenewal) { true -> "On"; false -> "Off"; null -> "Not set" })
                GroupDivider()
                DetailRow("Status", schedule.status.label)
            }
        }
        item(key = "template-h") { SectionHeader("Expense template") }
        item(key = "template") {
            RowGroup {
                val merchant = expense?.platformId?.let { snapshot.platformById[it]?.name }
                val categories = expense?.categoryIds.orEmpty().joinToString(", ") { snapshot.categoryPath(it) }
                LedgerRow(
                    title = title,
                    subtitle = listOfNotNull(
                        merchant,
                        categories.ifBlank { null },
                        if (expense?.isSubscription == true) "Subscription" else null,
                    ).joinToString(" · ").ifBlank { "No merchant or category" },
                    icon = expense?.categoryIds?.firstOrNull()?.let { snapshot.categoryById[it] }?.let { LedgerIcons.category(it.icon) } ?: Icons.Outlined.EventRepeat,
                    onClick = expense?.let { e -> { nav.navigate(ExpenseDetailsRoute(e.id)) } },
                )
            }
        }
        item(key = "payments-h") { SectionHeader("Payments recorded") }
        if (payments.isEmpty()) {
            item(key = "payments-empty") {
                Text(
                    "No payment has posted for this schedule yet. Record payment adds one when you pay.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            item(key = "payments") {
                RowGroup {
                    payments.take(12).forEachIndexed { i, event ->
                        if (i > 0) GroupDivider()
                        val row = engine.row(event)
                        LedgerRow(
                            title = LedgerDates.day(row.date),
                            subtitle = row.subtitle,
                            icon = LedgerIcons.transaction(event.type),
                            amount = MoneyFormatter.format(event.money),
                            amountTone = AmountTone.NEUTRAL,
                            amountLabel = "Paid",
                            onClick = { nav.navigate(ExpenseDetailsRoute(schedule.expenseId)) },
                        )
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 47 · Edit recurrence

private const val NEW_TEMPLATE = "__new_template__"

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** Creates the template when needed and saves the schedule in one write transaction. */
private fun RecordsWriter.saveScheduleWithTemplate(template: TemplateExpenseDraft?, draft: RecurringDraft): String {
    val expenseId = template?.let { createTemplateExpense(it, draft.startDate) } ?: draft.expenseId
    return saveRecurring(draft.copy(expenseId = expenseId))
}

/** 47 · Edit recurrence: template, amount, interval, dates, account, reminder and status. */
@Composable
fun EditRecurringScreen(nav: NavController, recurringId: String?) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    val today = today()
    val submitter = rememberSubmitter()
    val context = LocalContext.current
    val newId = rememberStableId()
    val templateId = rememberStableId("template")
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val existing = recurringId?.let { id -> snapshot.recurring.firstOrNull { it.id == id } }
    if (recurringId != null && existing == null) {
        LedgerScaffold(title = "Edit recurrence", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.EventRepeat, "Schedule not found", "It may have been removed.") }
        }
        return
    }

    val expenses = remember(snapshot) {
        snapshot.expenses.filter { !it.isArchived || it.id == existing?.expenseId }
            .sortedWith(compareBy<com.example.expenses.core.model.Expense> { if (it.status == ExpenseStatus.PLANNED) 0 else 1 }.thenByDescending { it.date })
    }
    var expenseChoice by rememberSaveable { mutableStateOf(existing?.expenseId ?: NEW_TEMPLATE) }
    var templateTitle by rememberSaveable { mutableStateOf("") }
    var merchantId by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var isSubscription by rememberSaveable { mutableStateOf(true) }
    var currency by rememberSaveable { mutableStateOf(existing?.currency ?: settings.reportingCurrency) }
    var amountText by rememberSaveable { mutableStateOf(existing?.let { MoneyFormatter.toInput(it.expectedAmountMinor, it.currency) } ?: "") }
    var frequency by rememberSaveable { mutableStateOf(existing?.frequency ?: ExpenseFrequency.MONTHLY) }
    var intervalText by rememberSaveable { mutableStateOf(existing?.customIntervalDays?.toString() ?: "") }
    var startDate by rememberSaveable { mutableStateOf(existing?.startDate ?: today) }
    var endDate by rememberSaveable { mutableStateOf<LocalDate?>(existing?.endDate) }
    var nextDue by rememberSaveable { mutableStateOf(existing?.nextDueDate ?: today) }
    var nextDueEdited by rememberSaveable { mutableStateOf(existing != null) }
    var sourceId by rememberSaveable { mutableStateOf(existing?.sourceId) }
    var reminder by rememberSaveable { mutableStateOf(if (existing == null) 3 else existing.reminderDaysBefore) }
    var autoRenewal by rememberSaveable { mutableStateOf(existing?.autoRenewal ?: false) }
    var status by rememberSaveable { mutableStateOf(existing?.status ?: RecurringExpenseStatus.ACTIVE) }
    var attempted by rememberSaveable { mutableStateOf(false) }

    var notificationsAllowed by remember { mutableStateOf(hasNotificationPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> notificationsAllowed = granted }
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsAllowed) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val newTemplate = expenseChoice == NEW_TEMPLATE
    val parsed = MoneyParser.parse(amountText, currency)
    val amountError = (parsed as? ParseResult.Error)?.message
    val interval = intervalText.toIntOrNull()
    val intervalError = if (frequency == ExpenseFrequency.CUSTOM && (interval == null || interval <= 0)) "Enter the number of days" else null
    val titleError = if (newTemplate && templateTitle.isBlank()) "Enter a title" else null
    val endError = if (endDate != null && endDate!!.isBefore(startDate)) "Must be on or after the start date" else null
    val nextError = if (nextDue.isBefore(startDate)) "Must be on or after the start date" else null
    val valid = amountError == null && intervalError == null && titleError == null && endError == null && nextError == null

    val expenseOptions = remember(expenses) {
        listOf(Option(NEW_TEMPLATE, "New template")) + expenses.map { e ->
            Option(e.id, if (e.status == ExpenseStatus.PLANNED) "${e.title} · planned" else "${e.title} · ${LedgerDates.day(e.date)}")
        }
    }
    val sourceOptions = remember(snapshot) {
        listOf(Option<String?>(null, "Not set")) + snapshot.sources.filter { it.isUsable || it.id == existing?.sourceId }
            .map { Option<String?>(it.id, it.displayName) }
    }
    val merchantOptions = remember(snapshot) {
        listOf(Option<String?>(null, "None")) + snapshot.platforms.filter { !it.isArchived }.sortedBy { it.name.lowercase() }.map { Option<String?>(it.id, it.name) }
    }
    val categoryOptions = remember(snapshot) {
        listOf(Option<String?>(null, "None")) + snapshot.categories.filter { !it.isArchived }
            .map { Option<String?>(it.id, snapshot.categoryPath(it.id)) }.sortedBy { it.label.lowercase() }
    }
    val reminderOptions = listOf<Option<Int?>>(Option(null, "Off"), Option(0, "On the due date")) +
        listOf(1, 2, 3, 5, 7, 14).map { Option<Int?>(it, reminderLabel(it)) } +
        listOfNotNull(reminder?.takeIf { it !in setOf(0, 1, 2, 3, 5, 7, 14) }?.let { Option<Int?>(it, reminderLabel(it)) })

    fun save() {
        attempted = true
        val minor = (parsed as? ParseResult.Ok)?.minor ?: return
        if (!valid) return
        val template = if (newTemplate) TemplateExpenseDraft(
            id = templateId, title = templateTitle.trim(), platformId = merchantId, categoryIds = listOfNotNull(categoryId),
            classification = null, isSubscription = isSubscription,
        ) else null
        val draft = RecurringDraft(
            id = existing?.id ?: newId,
            expenseId = if (newTemplate) templateId else expenseChoice,
            expectedAmountMinor = minor, currency = currency, frequency = frequency,
            customIntervalDays = if (frequency == ExpenseFrequency.CUSTOM) interval else null,
            startDate = startDate, endDate = endDate, nextDueDate = nextDue, sourceId = sourceId,
            autoRenewal = autoRenewal, status = status, reminderDaysBefore = reminder,
        )
        val hasReminder = reminder != null
        submitter.run({ ledger.write { write { records.saveScheduleWithTemplate(template, draft) } } }) {
            if (hasReminder) RecurringReminders.schedule(context)
            nav.popBackStack()
        }
    }

    FormScaffold(
        title = if (existing == null) "Add recurrence" else "Edit recurrence",
        onBack = { nav.popBackStack() },
        context = EXPECTATION_NOTE,
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    if (existing == null) "Save schedule" else "Save changes",
                    onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        SectionHeader("Expense template")
        PickerField(
            "Template", expenseOptions, expenseChoice,
            onSelect = { choice ->
                expenseChoice = choice
                // Prefill the expectation from the chosen expense's latest purchase.
                if (choice != NEW_TEMPLATE && amountText.isBlank()) {
                    snapshot.eventsByExpense[choice].orEmpty().filter { it.type == TransactionType.PURCHASE }
                        .maxByOrNull { it.effectiveInstant }?.let {
                            currency = it.currency
                            amountText = MoneyFormatter.toInput(it.amountMinor, it.currency)
                        }
                }
            },
            supporting = if (newTemplate) "Creates a planned expense with no payment until one posts" else null,
        )
        if (newTemplate) {
            LedgerTextField(templateTitle, { templateTitle = it }, "Title", error = if (attempted) titleError else null)
            PickerField("Merchant", merchantOptions, merchantId, { merchantId = it })
            PickerField("Category", categoryOptions, categoryId, { categoryId = it })
            SwitchRow("Subscription", "Counts under the Subscriptions quick filter once paid", isSubscription) { isSubscription = it }
        }

        SectionHeader("Amount and timing")
        PairedFields {
            AmountField(
                amountText, { amountText = it }, currency, "Expected amount", modifier = Modifier.weight(1f),
                error = if (attempted) amountError else null,
            )
            PickerField("Currency", currencyOptions(currency), currency, { currency = it }, modifier = Modifier.weight(1f))
        }
        PickerField(
            "Frequency", ExpenseFrequency.entries.map { Option(it, it.label) }, frequency, { frequency = it },
        )
        if (frequency == ExpenseFrequency.CUSTOM) {
            LedgerTextField(
                intervalText, { text -> intervalText = text.filter { it.isDigit() }.take(4) }, "Interval",
                suffix = "days", keyboardType = KeyboardType.Number,
                error = if (attempted) intervalError else null,
            )
        }
        PairedFields {
            DateField("Start date", startDate, { date ->
                startDate = date
                if (!nextDueEdited) nextDue = date
            }, modifier = Modifier.weight(1f))
            DateField(
                "End date", endDate, { endDate = it }, modifier = Modifier.weight(1f),
                error = endError, supporting = "Optional",
            )
        }
        if (endDate != null) TextButton(onClick = { endDate = null }) { Text("Remove end date") }
        DateField(
            "Next due date", nextDue, { nextDue = it; nextDueEdited = true },
            error = if (attempted || nextDueEdited) nextError else null,
            supporting = if (frequency != ExpenseFrequency.ONE_TIME && (frequency != ExpenseFrequency.CUSTOM || interval != null)) {
                "Then ${LedgerDates.day(RecurrenceMath.next(nextDue, frequency, interval))}"
            } else null,
        )

        SectionHeader("Payment and reminder")
        PickerField("Funding account", sourceOptions, sourceId, { sourceId = it }, supporting = "The account expected to pay; the payment itself records the actual one")
        PickerField(
            "Reminder", reminderOptions, reminder,
            onSelect = { days ->
                reminder = days
                if (days != null) askForNotifications()
            },
        )
        if (reminder != null && !notificationsAllowed) {
            InfoBanner(
                "Notifications are off for this app, so reminders cannot appear. Allow notifications to get them.",
                icon = Icons.Outlined.NotificationsOff,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                TextButton(onClick = { askForNotifications() }) { Text("Allow notifications") }
            }
        } else if (reminder != null && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            InfoBanner("Notifications are turned off in system settings, so reminders cannot appear.", icon = Icons.Outlined.NotificationsOff)
        }
        SwitchRow("Auto-renewal", "The provider renews this automatically", autoRenewal) { autoRenewal = it }
        PickerField("Status", RecurringExpenseStatus.entries.map { Option(it, it.label) }, status, { status = it })
    }
}

@Composable
private fun SwitchRow(title: String, supporting: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
