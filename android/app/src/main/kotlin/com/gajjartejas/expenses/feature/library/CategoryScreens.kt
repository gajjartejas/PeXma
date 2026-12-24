package com.gajjartejas.expenses.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.Category
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.EmptyState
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
import com.gajjartejas.expenses.core.ui.components.StatusPill
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.EditCategoryRoute

private data class CategoryNode(val category: Category, val depth: Int)

private data class CategoryUse(val expenses: Int, val otherTransactions: Int, val items: Int, val children: Int)

private class CategoryModel(
    /** Each active root followed by its active descendants, depth-first. */
    val spendingTrees: List<List<CategoryNode>>,
    val otherTrees: List<List<CategoryNode>>,
    val archived: List<Category>,
    val uses: Map<String, CategoryUse>,
) {
    val activeCount get() = spendingTrees.sumOf { it.size } + otherTrees.sumOf { it.size }
}

private fun categoryModel(snapshot: LedgerSnapshot): CategoryModel {
    val active = snapshot.categories.filter { !it.isArchived }
    val activeIds = active.map { it.id }.toSet()
    val children = active.filter { it.parentId != null }.groupBy { it.parentId!! }
    fun tree(root: Category): List<CategoryNode> {
        val out = mutableListOf<CategoryNode>()
        val seen = mutableSetOf<String>()
        fun walk(c: Category, depth: Int) {
            if (!seen.add(c.id)) return
            out += CategoryNode(c, depth)
            children[c.id].orEmpty().sortedBy { it.name.lowercase() }.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return out
    }
    // A category whose parent is archived or missing shows as a root, so nothing active is hidden.
    val roots = active.filter { it.parentId == null || it.parentId !in activeIds }.sortedBy { it.name.lowercase() }
    val (spending, other) = roots.partition { it.type == CategoryType.EXPENSE }

    // An expense counts once for a category, whether the expense or one of its payments names it.
    val expenseUses = HashMap<String, Int>()
    val otherUses = HashMap<String, Int>()
    snapshot.expenses.forEach { e ->
        val payments = snapshot.eventsByExpense[e.id].orEmpty()
        val named = if (payments.all { p -> p.allocations.all { it.categoryId in e.categoryIds } }) e.categoryIds
        else e.categoryIds + payments.flatMap { p -> p.allocations.map { it.categoryId } }
        named.distinct().forEach { expenseUses.merge(it, 1, Int::plus) }
    }
    snapshot.events.forEach { ev ->
        if (ev.expenseId == null) ev.allocations.map { it.categoryId }.distinct().forEach { otherUses.merge(it, 1, Int::plus) }
    }
    val itemUses = mutableMapOf<String, Int>()
    snapshot.items.forEach { item -> item.catalogCategoryIds.distinct().forEach { itemUses[it] = (itemUses[it] ?: 0) + 1 } }
    val uses = snapshot.categories.associate { c ->
        c.id to CategoryUse(
            expenses = expenseUses[c.id] ?: 0,
            otherTransactions = otherUses[c.id] ?: 0,
            items = itemUses[c.id] ?: 0,
            children = snapshot.childrenByCategory[c.id].orEmpty().count { !it.isArchived },
        )
    }
    return CategoryModel(
        spending.map(::tree), other.map(::tree),
        snapshot.categories.filter { it.isArchived }.sortedBy { snapshot.categoryPath(it.id).lowercase() },
        uses,
    )
}

private fun useText(use: CategoryUse?): String? {
    if (use == null) return null
    return buildList {
        if (use.children > 0) add(plural(use.children, "subcategory", "subcategories"))
        if (use.expenses > 0) add(plural(use.expenses, "expense"))
        if (use.otherTransactions > 0) add(plural(use.otherTransactions, "other transaction"))
        if (use.items > 0) add(plural(use.items, "catalog item"))
    }.joinToString(" · ").ifEmpty { "Not used yet" }
}

/** 48 · Categories: spending and catalog labels as a tree, with archived categories collapsed. */
@Composable
fun CategoriesScreen(nav: NavController) {
    val engine = rememberEngine()
    var showArchived by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val model = rememberReport(snapshot.events.size, snapshot) { categoryModel(snapshot) } ?: run { Loading(); return }

    LedgerScaffold(
        title = "Categories",
        context = "${model.activeCount} active · ${model.archived.size} archived",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            AddButton("Add category", onClick = { nav.navigate(EditCategoryRoute()) })
        },
    ) {
        item(key = "about") {
            InfoBanner(
                "Spending categories carry money shares: a purchase’s amount is split across them, so they drive totals and budgets. " +
                    "Item catalog categories, such as Electronics on a mouse, label items for browsing and never change totals.",
                icon = Icons.Outlined.Info,
            )
        }
        if (model.activeCount == 0) {
            item(key = "empty") {
                EmptyState(Icons.Outlined.Category, "No categories yet", "Add a category such as Shopping, then nest Electronics under it.")
            }
        }
        if (model.spendingTrees.isNotEmpty()) {
            item(key = "h-spending") { SectionHeader("Expense categories") }
            model.spendingTrees.forEach { tree ->
                item(key = "t-${tree.first().category.id}") {
                    CategoryTree(tree, model.uses, snapshot, onOpen = { nav.navigate(EditCategoryRoute(categoryId = it)) })
                }
            }
        }
        if (model.otherTrees.isNotEmpty()) {
            item(key = "h-other") { SectionHeader("Income, transfers and other types") }
            model.otherTrees.forEach { tree ->
                item(key = "t-${tree.first().category.id}") {
                    CategoryTree(tree, model.uses, snapshot, onOpen = { nav.navigate(EditCategoryRoute(categoryId = it)) })
                }
            }
        }
        if (model.archived.isNotEmpty()) {
            item(key = "h-archived") {
                SectionHeader("Archived · ${model.archived.size}", action = {
                    TextButton(onClick = { showArchived = !showArchived }) { Text(if (showArchived) "Hide" else "Show") }
                })
            }
            if (showArchived) {
                item(key = "archived") {
                    RowGroup {
                        model.archived.forEachIndexed { i, c ->
                            if (i > 0) GroupDivider()
                            LedgerRow(
                                title = snapshot.categoryPath(c.id),
                                subtitle = "Kept on past records · hidden from pickers",
                                icon = LedgerIcons.category(c.icon),
                                trailing = { StatusPill("Archived") },
                                onClick = { nav.navigate(EditCategoryRoute(categoryId = c.id)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryTree(tree: List<CategoryNode>, uses: Map<String, CategoryUse>, snapshot: LedgerSnapshot, onOpen: (String) -> Unit) {
    RowGroup {
        tree.forEachIndexed { i, node ->
            val indent = (node.depth * 28).dp
            if (i > 0) HorizontalDivider(Modifier.padding(start = 16.dp + indent), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            val c = node.category
            val parentNote = if (node.depth == 0 && c.parentId != null) "Parent ${snapshot.categoryName(c.parentId)} is archived · " else ""
            LedgerRow(
                title = c.name,
                subtitle = parentNote + useText(uses[c.id]),
                icon = LedgerIcons.category(c.icon),
                modifier = Modifier.padding(start = indent),
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (c.type != CategoryType.EXPENSE) StatusPill(c.type.label)
                        Chevron()
                    }
                },
                onClick = { onOpen(c.id) },
                accessibilityLabel = buildString {
                    append(c.name)
                    if (node.depth > 0) append(", under ").append(snapshot.categoryName(c.parentId))
                    if (c.type != CategoryType.EXPENSE) append(", ").append(c.type.label).append(" type")
                },
            )
        }
    }
}

private fun typeHint(type: CategoryType) = when (type) {
    CategoryType.EXPENSE -> "Expense categories hold money shares of purchases and count toward spending."
    CategoryType.INCOME -> "Income categories label money received, such as salary or interest."
    CategoryType.TRANSFER -> "Transfer categories label moves between your own accounts. They add no spending."
    CategoryType.INVESTMENT -> "Investment categories label contributions and withdrawals."
    CategoryType.TAX -> "Tax categories label taxes charged on purchases or paid directly."
    CategoryType.OTHER -> "Use Other for labels that fit no type above."
}

/** 49 · Edit category: name, type, parent, icon and description, plus archive or restore. */
@Composable
fun EditCategoryScreen(nav: NavController, categoryId: String?, parentId: String?) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    val newId = rememberStableId()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val existing = categoryId?.let { snapshot.categoryById[it] }
    if (categoryId != null && existing == null) {
        LedgerScaffold(title = "Edit category", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Category, "Category not found", "It may have been removed. Go back to the category list.") }
        }
        return
    }
    val id = categoryId ?: newId
    val initialParent = existing?.parentId ?: parentId?.takeIf { snapshot.categoryById.containsKey(it) }
    var name by rememberSaveable(id) { mutableStateOf(existing?.name.orEmpty()) }
    var type by rememberSaveable(id) { mutableStateOf(existing?.type ?: initialParent?.let { snapshot.categoryById[it]?.type } ?: CategoryType.EXPENSE) }
    var parent by rememberSaveable(id) { mutableStateOf(initialParent) }
    var icon by rememberSaveable(id) { mutableStateOf(existing?.icon) }
    var description by rememberSaveable(id) { mutableStateOf(existing?.description.orEmpty()) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }

    val excluded = remember(snapshot, id) { snapshot.withDescendants(id) }
    val parentOptions = remember(snapshot, excluded, parent) {
        listOf(Option<String?>(null, "None · top level")) +
            snapshot.categories
                .filter { it.id !in excluded && (!it.isArchived || it.id == parent) }
                .map { Option<String?>(it.id, snapshot.categoryPath(it.id)) }
                .sortedBy { it.label.lowercase() }
    }
    val trimmed = name.trim()
    val duplicate = trimmed.isNotEmpty() && snapshot.categories.any { it.id != id && it.parentId == parent && it.name.equals(trimmed, ignoreCase = true) }
    val nameError = when {
        attempted && trimmed.isEmpty() -> "Enter a name"
        duplicate -> "“$trimmed” already exists ${parent?.let { "under ${snapshot.categoryName(it)}" } ?: "at the top level"}"
        else -> null
    }
    val childCount = snapshot.childrenByCategory[id].orEmpty().count { !it.isArchived }

    fun save() {
        attempted = true
        if (trimmed.isEmpty() || duplicate) return
        val draft = CategoryDraft(id, trimmed, type, parent, icon, existing?.color, description.trim().ifEmpty { null })
        submitter.run({ ledger.records { saveCategory(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = if (existing == null) "Add category" else "Edit category",
        onBack = { nav.popBackStack() },
        context = existing?.let { snapshot.categoryPath(it.id) } ?: "Example: Electronics sits under Shopping.",
        snackbar = submitter.snackbar,
        actions = {
            if (existing != null) {
                IconButton(onClick = { nav.navigate(AuditHistoryRoute(EntityType.CATEGORY, id)) }) {
                    Icon(Icons.Outlined.History, contentDescription = "Change history")
                }
            }
        },
        bottomBar = {
            BottomActionBar {
                PrimaryButton("Save category", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        if (existing?.isArchived == true) {
            InfoBanner("This category is archived. It stays on past expenses and in reports but is hidden from pickers.", icon = Icons.Outlined.Archive)
        }
        LedgerTextField(name, { name = it }, "Name", error = nameError, capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Type", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChoiceChips(CategoryType.entries, setOf(type), { it.label }, { type = it })
            Text(typeHint(type), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PickerField(
            label = "Parent category",
            options = parentOptions,
            selected = parent,
            onSelect = { parent = it },
            supporting = "Reports for a parent include its subcategories. A category cannot sit under itself or its subcategories.",
        )
        IconChooser(selected = icon, onSelect = { icon = it })
        LedgerTextField(description, { description = it }, "Description", singleLine = false, minLines = 3, supporting = "Optional. What belongs here?")
        if (existing != null) {
            SectionHeader("Manage")
            if (childCount > 0) {
                Text(
                    "${plural(childCount, "subcategory", "subcategories")} sit under ${existing.name}.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SecondaryButton("Add subcategory", onClick = { nav.navigate(EditCategoryRoute(parentId = id)) }, icon = Icons.Outlined.Add)
                if (existing.isArchived) {
                    SecondaryButton(
                        "Restore", icon = Icons.Outlined.Unarchive,
                        onClick = { submitter.run({ ledger.records { setCategoryArchived(id, false) } }) { submitter.message("${existing.name} restored") } },
                    )
                } else {
                    SecondaryButton("Archive", icon = Icons.Outlined.Archive, onClick = { confirmArchive = true })
                }
            }
        }
    }

    if (confirmArchive && existing != null) {
        ConfirmDialog(
            title = "Archive ${existing.name}?",
            body = "It stays on past expenses, items and reports but is hidden from pickers." +
                (if (childCount > 0) " Its ${plural(childCount, "subcategory", "subcategories")} stay active." else "") +
                " You can restore it later.",
            confirmText = "Archive",
            onConfirm = {
                confirmArchive = false
                submitter.run({ ledger.records { setCategoryArchived(id, true) } }) { nav.popBackStack() }
            },
            onDismiss = { confirmArchive = false },
        )
    }
}

private fun iconName(key: String) = key.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** A grid of outlined icons; the selected one carries a check mark. Tapping it again clears the choice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconChooser(selected: String?, onSelect: (String?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Icon", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LedgerIcons.categoryChoices.forEach { (key, vector) ->
                val isSelected = key == selected
                Box(
                    Modifier.size(52.dp)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            RoundedCornerShape(12.dp),
                        )
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(if (isSelected) null else key) })
                        .semantics { contentDescription = iconName(key) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        vector, contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isSelected) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(3.dp).size(16.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(12.dp))
                        }
                    }
                }
            }
        }
        Text(
            if (selected == null) "No icon chosen · the default category icon is used" else "Selected: ${iconName(selected)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
