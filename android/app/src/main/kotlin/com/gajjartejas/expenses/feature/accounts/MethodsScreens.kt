package com.gajjartejas.expenses.feature.accounts

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.PaymentMethod
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.IconChoice
import com.gajjartejas.expenses.feature.common.IconField
import com.gajjartejas.expenses.feature.common.RecordBadge
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.returnAddedRecord
import com.gajjartejas.expenses.navigation.EditMethodRoute

private const val METHOD_EXPLANATION = "A method describes how a payment moved through a funding account. Methods have no balance."

private fun LedgerSnapshot.methodUsage(): Map<String, Int> =
    HashMap<String, Int>().also { uses -> events.forEach { event -> event.entries.forEach { entry -> entry.methodId?.let { uses.merge(it, 1, Int::plus) } } } }

// -------------------------------------------------------------------------------------------------
// 27 · Payment methods

/** 27 · Payment methods: how payments move through a funding account, grouped active and archived. */
@Composable
fun PaymentMethodsScreen(nav: NavController) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val usage = rememberReport(snapshot.events.size, snapshot) { snapshot.methodUsage() } ?: run { Loading(); return }
    val active = remember(snapshot) { snapshot.methods.filter { !it.isArchived }.sortedWith(compareBy<PaymentMethod> { it.type == PaymentMethodType.UNKNOWN }.thenBy { it.name.lowercase() }) }
    val archived = remember(snapshot) { snapshot.methods.filter { it.isArchived }.sortedBy { it.name.lowercase() } }

    LedgerScaffold(
        title = "Payment methods",
        context = "${active.size} active · UPI, debit card, bank transfer and more",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            AddButton("Add method", onClick = { nav.navigate(EditMethodRoute()) })
        },
    ) {
        item(key = "explain") { InfoBanner(METHOD_EXPLANATION, icon = Icons.Outlined.Info) }
        item(key = "active-h") { SectionHeader("Active") }
        if (active.isEmpty()) {
            item(key = "active-empty") { EmptyState(Icons.Outlined.Payments, "No methods yet", "Add UPI, a debit card or bank transfer to record how payments were made.") }
        } else {
            item(key = "active") { MethodGroup(active, usage) { nav.navigate(EditMethodRoute(it.id)) } }
        }
        if (archived.isNotEmpty()) {
            item(key = "archived-h") { SectionHeader("Archived") }
            item(key = "archived") { MethodGroup(archived, usage) { nav.navigate(EditMethodRoute(it.id)) } }
        }
    }
}

@Composable
private fun MethodGroup(methods: List<PaymentMethod>, usage: Map<String, Int>, onOpen: (PaymentMethod) -> Unit) {
    RowGroup {
        methods.forEachIndexed { i, method ->
            if (i > 0) GroupDivider()
            val count = usage[method.id] ?: 0
            val uses = "Used on $count ${if (count == 1) "entry" else "entries"}"
            LedgerRow(
                title = method.name,
                subtitle = listOfNotNull(method.type.label, uses, "Archived".takeIf { method.isArchived }).joinToString(" · "),
                leading = { RecordBadge(method.icon, methodIcon(method.type), rememberEngine()?.snapshot) },
                onClick = { onOpen(method) },
                accessibilityLabel = "${method.name}, ${method.type.label}, $uses${if (method.isArchived) ", archived" else ""}",
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 28 · Edit payment method

/** 28 · Add or edit a payment method; archiving keeps it on earlier entries. */
@Composable
fun EditMethodScreen(nav: NavController, methodId: String?, suggestedName: String? = null) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val existing = methodId?.let { engine.snapshot.methodById[it] }
    if (methodId != null && existing == null) {
        LedgerScaffold(title = "Edit payment method", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Payments, "Method not found", "This payment method no longer exists.") }
        }
        return
    }
    val usage = rememberReport(engine.snapshot.events.size, engine.snapshot) { engine.snapshot.methodUsage() } ?: run { Loading(); return }
    MethodForm(nav, existing, existing?.let { usage[it.id] } ?: 0, suggestedName)
}

@Composable
private fun MethodForm(nav: NavController, existing: PaymentMethod?, usageCount: Int, suggestedName: String?) {
    val submitter = rememberSubmitter()
    val newId = rememberStableId()
    val id = existing?.id ?: newId
    val isUnknown = existing?.type == PaymentMethodType.UNKNOWN
    var name by rememberSaveable { mutableStateOf(existing?.name ?: suggestedName.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(existing?.type ?: PaymentMethodType.UPI) }
    var icon by rememberSaveable(stateSaver = IconChoice.Saver) { mutableStateOf(IconChoice(existing?.icon ?: RecordIcon.NONE)) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
    val nameError = if (attempted && name.isBlank()) "Enter a display name" else null
    val typeOptions = if (isUnknown) listOf(PaymentMethodType.UNKNOWN) else PaymentMethodType.entries.filter { it != PaymentMethodType.UNKNOWN }

    fun save() {
        attempted = true
        if (name.isBlank()) return
        val draft = com.gajjartejas.expenses.ledger.MethodDraft(id, name.trim(), type, icon.toDraft())
        submitter.run({ ledger.records { saveMethod(draft) } }) { if (existing != null || !nav.returnAddedRecord(id)) nav.popBackStack() }
    }

    FormScaffold(
        title = if (existing == null) "Add payment method" else "Edit payment method",
        onBack = { nav.popBackStack() },
        context = METHOD_EXPLANATION,
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                if (existing != null) {
                    SecondaryButton(
                        if (existing.isArchived) "Restore" else "Archive",
                        onClick = { confirmArchive = true },
                        icon = if (existing.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                        modifier = Modifier.weight(1f),
                    )
                }
                PrimaryButton(if (existing == null) "Save method" else "Save changes", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        LedgerTextField(
            value = name,
            onValueChange = { name = it },
            label = "Display name",
            supporting = "For example, Google Pay UPI or HDFC debit card",
            error = nameError,
            capitalization = KeyboardCapitalization.Words,
        )
        IconField(nav, name.ifBlank { "Payment method" }, icon, { icon = it }, methodIcon(type))
        PickerField(
            label = "Type",
            options = typeOptions.map { Option(it, it.label) },
            selected = type,
            onSelect = { type = it },
            enabled = !isUnknown,
            supporting = if (isUnknown) "Used when a bank payment's method is not recorded" else null,
        )
        if (existing != null) {
            InfoBanner(
                if (usageCount == 0) "Not used on any entry yet."
                else "Used on $usageCount ${if (usageCount == 1) "entry" else "entries"}. Archiving keeps the method on earlier entries and stops offering it for new payments.",
                icon = Icons.Outlined.Info,
            )
        }
        submitter.error?.let { ErrorBanner(it) }
    }

    if (confirmArchive && existing != null) {
        val archive = !existing.isArchived
        ConfirmDialog(
            title = if (archive) "Archive ${existing.name}?" else "Restore ${existing.name}?",
            body = if (archive) "Earlier entries keep this method. It will no longer be offered for new payments."
            else "It will be offered for new payments again.",
            confirmText = if (archive) "Archive" else "Restore",
            onConfirm = {
                confirmArchive = false
                submitter.run({ ledger.records { setMethodArchived(existing.id, archive) } }) { nav.popBackStack() }
            },
            onDismiss = { confirmArchive = false },
        )
    }
}
