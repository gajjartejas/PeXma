package com.gajjartejas.expenses.feature.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.IconBadge
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.RowText
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.StatusPill
import com.gajjartejas.expenses.core.ui.components.ValueField
import com.gajjartejas.expenses.core.ui.components.color
import com.gajjartejas.expenses.core.ui.components.money
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.accounts.methodIcon
import com.gajjartejas.expenses.feature.library.categoryTrees
import com.gajjartejas.expenses.feature.library.displayHost
import com.gajjartejas.expenses.navigation.AddSourceRoute
import com.gajjartejas.expenses.navigation.ChooseRoute
import com.gajjartejas.expenses.navigation.EditCategoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.EditMethodRoute

/** The records of the ledger that a form can refer to. Each has its own form to add one. */
enum class Choice(val one: String, val many: String, val icon: ImageVector) {
    MERCHANT("merchant", "merchants", Icons.Outlined.Storefront),
    ACCOUNT("account", "accounts", Icons.Outlined.AccountBalanceWallet),
    METHOD("payment method", "payment methods", Icons.Outlined.Payments),
    CATEGORY("category", "categories", Icons.Outlined.Category),
}

/** Which accounts a field takes: any, only those that hold funds, or only cards. */
enum class Accounts { ANY, FUNDS, CARDS }

private val ChooseRoute.choice get() = Choice.valueOf(kind)
private val ChooseRoute.accountsWanted get() = Accounts.valueOf(accounts)

private fun ChooseRoute.takesAccount(liability: Boolean, currency: String) =
    (this.currency == null || this.currency == currency) && when (accountsWanted) {
        Accounts.ANY -> true
        Accounts.FUNDS -> !liability
        Accounts.CARDS -> liability
    }

// The field on a form --------------------------------------------------------------------------------------------------------

/**
 * A field whose choices have a screen of their own, with search and a way to add a new one. [none] is the choice of leaving
 * it empty, if that is allowed. [key] tells fields with the same label apart.
 */
@Composable
fun ChooseField(
    nav: NavController,
    label: String,
    choice: Choice,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    none: String? = null,
    title: String = "Choose ${label.removeSuffix(" (optional)").lowercase()}",
    placeholder: String = "",
    supporting: String? = null,
    error: String? = null,
    currency: String? = null,
    accounts: Accounts = Accounts.ANY,
    /** Leaves out this record and, for a category, everything beneath it. */
    exclude: String? = null,
    expenseOnly: Boolean = false,
    key: String = label,
) {
    val snapshot = rememberEngine()?.snapshot
    ChooseTarget(key, choice) { onSelect(it.firstOrNull()) }
    ValueField(
        label, selected?.let { snapshot?.choiceName(choice, it) } ?: none ?: placeholder, Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        open = false, supporting = supporting, error = error,
        leading = selected?.let { id -> snapshot?.choiceIcon(choice, id) }?.let { (icon, fallback) -> { RecordBadge(icon, fallback, snapshot, size = 24.dp) } },
        modifier = modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Choose", role = Role.Button) {
            nav.navigate(
                ChooseRoute(
                    kind = choice.name, key = key, title = title, selected = listOfNotNull(selected), none = none,
                    currency = currency, accounts = accounts.name, exclude = exclude, expenseOnly = expenseOnly,
                ),
            ) { launchSingleTop = true }
        },
    )
}

/** Like [ChooseField], for several categories at once. */
@Composable
fun ChooseCategoriesField(
    nav: NavController,
    label: String,
    selected: List<String>,
    onSelect: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    supporting: String? = null,
) {
    val snapshot = rememberEngine()?.snapshot
    ChooseTarget(label, Choice.CATEGORY, onSelect)
    ValueField(
        label, selected.joinToString("\n") { snapshot?.categoryPath(it).orEmpty() }.ifEmpty { placeholder }, Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        open = false, supporting = supporting,
        modifier = modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Choose", role = Role.Button) {
            nav.navigate(ChooseRoute(kind = Choice.CATEGORY.name, key = label, title = "Choose categories", selected = selected, multiple = true, expenseOnly = true)) {
                launchSingleTop = true
            }
        },
    )
}

private fun LedgerSnapshot.choiceName(choice: Choice, id: String): String? = when (choice) {
    Choice.MERCHANT -> platformById[id]?.name
    Choice.ACCOUNT -> sourceById[id]?.let { "${it.displayName} · ${it.currency}" }
    Choice.METHOD -> methodById[id]?.name
    Choice.CATEGORY -> categoryById[id]?.let { categoryPath(id) }
}

/** The icon of a record and what is shown when it has none. */
private fun LedgerSnapshot.choiceIcon(choice: Choice, id: String): Pair<RecordIcon, ImageVector>? = when (choice) {
    Choice.MERCHANT -> platformById[id]?.let { it.icon to choice.icon }
    Choice.ACCOUNT -> sourceById[id]?.let { it.icon to LedgerIcons.source(it.type) }
    Choice.METHOD -> methodById[id]?.let { it.icon to methodIcon(it.type) }
    Choice.CATEGORY -> categoryById[id]?.let { it.icon to choice.icon }
}

// The answer travels in the saved state of the form's place in the navigation, so it arrives even after Android stopped the app.

private const val ANSWER = "choice:"

@Composable
private fun ChooseTarget(key: String, choice: Choice, onChosen: (List<String>) -> Unit) {
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return
    val snapshot = rememberEngine()?.snapshot
    val answer by remember(entry, key) { entry.savedStateHandle.getStateFlow<String?>(ANSWER + key, null) }.collectAsStateWithLifecycle()
    val latest by rememberUpdatedState(onChosen)
    val ids = answer?.split(',')?.filter(String::isNotEmpty) ?: return
    // A record that was only just added may take a moment to reach the reports.
    if (snapshot == null || ids.any { snapshot.choiceName(choice, it) == null }) return
    LaunchedEffect(answer) {
        entry.savedStateHandle[ANSWER + key] = null as String?
        latest(ids)
    }
}

/** Closes the list of choices and gives the form its answer. */
private fun NavController.answer(ids: List<String>) {
    val route = currentBackStackEntry?.takeIf { it.destination.hasRoute<ChooseRoute>() }?.toRoute<ChooseRoute>() ?: return
    popBackStack()
    currentBackStackEntry?.savedStateHandle?.set(ANSWER + route.key, ids.joinToString(","))
}

private const val ADDED = "added"

/**
 * Call this after a form has added a record. If it was opened from a list of choices, the new record becomes the answer there and
 * this returns true. A record that the field cannot take, such as an account in another currency, only joins the list.
 */
private fun NavController.returnAdded(id: String, fits: (ChooseRoute) -> Boolean): Boolean {
    val list = previousBackStackEntry?.takeIf { it.destination.hasRoute<ChooseRoute>() } ?: return false
    val route = list.toRoute<ChooseRoute>()
    popBackStack()
    if (!fits(route)) return true
    if (route.multiple) list.savedStateHandle[ADDED] = id else answer(listOf(id))
    return true
}

fun NavController.returnAddedAccount(id: String, type: PaymentSourceType, currency: String, usable: Boolean): Boolean =
    returnAdded(id) { it.choice == Choice.ACCOUNT && usable && it.takesAccount(type == PaymentSourceType.CREDIT_CARD, currency) }

fun NavController.returnAddedCategory(id: String, type: CategoryType): Boolean =
    returnAdded(id) { it.choice == Choice.CATEGORY && (!it.expenseOnly || type == CategoryType.EXPENSE) }

fun NavController.returnAddedRecord(id: String): Boolean = returnAdded(id) { true }

// The screen -----------------------------------------------------------------------------------------------------------------

private class ChoiceRow(
    val id: String,
    val title: String,
    val subtitle: String?,
    /** What a search looks through. */
    val words: String,
    /** What the record has for an icon, and what is shown without one. */
    val icon: RecordIcon,
    val fallback: ImageVector,
    val account: PaymentSource? = null,
    val depth: Int = 0,
    /** The categories above this one. */
    val parents: String = "",
    val note: String? = null,
)

private fun choices(snapshot: LedgerSnapshot, route: ChooseRoute): List<ChoiceRow> {
    val keep = route.selected.toSet()
    val archived = "Archived"
    return when (route.choice) {
        Choice.MERCHANT -> snapshot.platforms.filter { !it.isArchived || it.id in keep }.sortedBy { it.name.lowercase() }.map {
            ChoiceRow(it.id, it.name, displayHost(it.website), "${it.name} ${it.website.orEmpty()}", it.icon, Choice.MERCHANT.icon, note = archived.takeIf { _ -> it.isArchived })
        }
        Choice.ACCOUNT -> snapshot.sources
            .filter { it.id != route.exclude && (it.id in keep || it.isUsable && route.takesAccount(it.isLiability, it.currency)) }
            .map {
                val about = listOfNotNull(it.type.label, it.institution).joinToString(" · ")
                ChoiceRow(it.id, it.displayName, about, "${it.name} ${it.maskedNumber.orEmpty()} $about ${it.currency}", it.icon, LedgerIcons.source(it.type), account = it, note = archived.takeIf { _ -> it.isArchived })
            }
        // Without a choice to leave it empty, a payment that must have a method can still be marked as unknown.
        Choice.METHOD -> snapshot.methods
            .filter { it.id in keep || !it.isArchived && (route.none == null || it.type != PaymentMethodType.UNKNOWN) }
            .sortedWith(compareBy({ it.type == PaymentMethodType.UNKNOWN }, { it.name.lowercase() }))
            .map { ChoiceRow(it.id, it.name, it.type.label.takeIf { label -> label != it.name }, "${it.name} ${it.type.label}", it.icon, methodIcon(it.type), note = archived.takeIf { _ -> it.isArchived }) }
        Choice.CATEGORY -> {
            val excluded = route.exclude?.let(snapshot::withDescendants).orEmpty()
            val offered = snapshot.categories.filter { it.id in keep || !it.isArchived && it.id !in excluded && (!route.expenseOnly || it.type == CategoryType.EXPENSE) }
            categoryTrees(offered).flatten().map { (category, depth) ->
                ChoiceRow(
                    category.id, category.name, null, snapshot.categoryPath(category.id), category.icon, Choice.CATEGORY.icon, depth = depth,
                    parents = snapshot.ancestors(category.id).reversed().joinToString(" › ") { it.name },
                    note = if (category.isArchived) archived else category.type.label.takeIf { category.type != CategoryType.EXPENSE },
                )
            }
        }
    }
}

/** The choices of a field: search them, pick one or several, or add a new one, which is then picked. */
@Composable
fun ChooseScreen(nav: NavController, entry: NavBackStackEntry) {
    val route = remember(entry) { entry.toRoute<ChooseRoute>() }
    val choice = route.choice
    val engine = rememberEngine()
    var query by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(route.selected) }
    val added by remember(entry) { entry.savedStateHandle.getStateFlow<String?>(ADDED, null) }.collectAsStateWithLifecycle()
    LaunchedEffect(added) {
        val id = added ?: return@LaunchedEffect
        entry.savedStateHandle[ADDED] = null as String?
        picked = picked - id + id
        query = ""
    }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val rows = remember(snapshot, route) { choices(snapshot, route) }
    val searched = query.trim()
    val found = remember(rows, searched) {
        val words = searched.lowercase().split(Regex("\\s+")).filter(String::isNotEmpty)
        // The name itself comes first, then names that start with it.
        if (words.isEmpty()) rows else rows.filter { row -> row.words.lowercase().let { text -> words.all { it in text } } }.sortedBy {
            when { it.title.equals(searched, ignoreCase = true) -> 0; it.title.startsWith(searched, ignoreCase = true) -> 1; else -> 2 }
        }
    }

    fun add() {
        // What was typed becomes the name, unless it already is one.
        val name = searched.takeIf { typed -> typed.isNotEmpty() && rows.none { it.title.equals(typed, ignoreCase = true) } }
        nav.navigate(
            when (choice) {
                Choice.MERCHANT -> EditMerchantRoute(name = name)
                Choice.ACCOUNT -> AddSourceRoute(type = PaymentSourceType.CREDIT_CARD.name.takeIf { route.accountsWanted == Accounts.CARDS }, name = name, currency = route.currency)
                Choice.METHOD -> EditMethodRoute(name = name)
                Choice.CATEGORY -> EditCategoryRoute(name = name)
            },
        ) { launchSingleTop = true }
    }

    LedgerScaffold(
        title = route.title,
        context = listOfNotNull(
            "Search, pick or add ${if (choice == Choice.ACCOUNT) "an" else "a"} ${choice.one}.",
            route.currency?.let { "Only accounts in $it fit here." },
        ).joinToString(" "),
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                val text = if (found.isEmpty() && searched.length in 1..LONGEST_NAME) "Add “$searched”" else "Add ${choice.one}"
                if (route.multiple) {
                    SecondaryButton(text, ::add, Modifier.weight(1f), icon = Icons.Outlined.Add)
                    PrimaryButton("Done", { nav.answer(picked) }, Modifier.weight(1f))
                } else PrimaryButton(text, ::add, Modifier.weight(1f), icon = Icons.Outlined.Add)
            }
        },
    ) {
        item(key = "search") {
            LedgerTextField(
                query, { query = it }, "Search ${choice.many}",
                trailingIcon = {
                    if (query.isEmpty()) Icon(Icons.Outlined.Search, contentDescription = null)
                    else IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
                },
            )
        }
        if (route.none != null && searched.isEmpty()) {
            item(key = "none") {
                RowGroup {
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = route.selected.isEmpty(), role = Role.RadioButton) { nav.answer(emptyList()) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ChoiceBadge(Icons.Outlined.RemoveCircleOutline)
                        RowText(route.none, null, null, AmountTone.NEUTRAL.color(), null, Modifier.weight(1f))
                        if (route.selected.isEmpty()) SelectedMark()
                    }
                }
            }
        }
        if (found.isEmpty()) {
            item(key = "empty") {
                if (rows.isEmpty()) EmptyState(choice.icon, "No ${choice.many} yet", "Add one here. It is then chosen for you.")
                else EmptyState(Icons.Outlined.Search, "No ${choice.many} match “$searched”", "Try part of the name, or add it as a new one.")
            }
        } else {
            item(key = "found-$searched") {
                LongGroup(found) { row ->
                    val isPicked = row.id in picked
                    val press = if (route.multiple) {
                        Modifier.toggleable(value = isPicked, role = Role.Checkbox) { picked = if (it) picked + row.id else picked - row.id }
                    } else Modifier.selectable(selected = isPicked, role = Role.RadioButton) { nav.answer(listOf(row.id)) }
                    ChoiceLine(row, isPicked, route.multiple, snapshot, searching = searched.isNotEmpty(), press)
                }
            }
        }
    }
}

private const val LONGEST_NAME = 24

@Composable
private fun ChoiceLine(row: ChoiceRow, picked: Boolean, multiple: Boolean, snapshot: LedgerSnapshot, searching: Boolean, press: Modifier) {
    // A search result stands alone, so it says where it belongs instead of standing under it.
    val parents = if (row.parents.isNotEmpty() && (searching || row.depth == 0)) "In ${row.parents}" else null
    Row(
        Modifier.fillMaxWidth().then(press).padding(start = 16.dp + if (searching) 0.dp else 28.dp * row.depth, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RecordBadge(row.icon, row.fallback, snapshot)
        RowText(
            row.title, row.subtitle ?: parents, row.account?.let { money(snapshot.balanceOf(it.id), it.currency) }, AmountTone.NEUTRAL.color(),
            row.account?.balanceLabel, Modifier.weight(1f),
        )
        if (row.note != null) StatusPill(row.note)
        if (multiple) Checkbox(picked, onCheckedChange = null) else if (picked) SelectedMark()
    }
}

@Composable
private fun ChoiceBadge(icon: ImageVector) =
    IconBadge(icon, container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun SelectedMark() = Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
