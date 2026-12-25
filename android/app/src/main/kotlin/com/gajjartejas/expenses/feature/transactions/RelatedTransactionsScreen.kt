package com.gajjartejas.expenses.feature.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.Link
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.ui.ReportBackGestures
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.theme.Dimens
import com.gajjartejas.expenses.feature.common.Submitter
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.ledger.LinkDraft
import com.gajjartejas.expenses.navigation.LinkCashbackRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute
import com.gajjartejas.expenses.reporting.SpendingEngine

/** How a link reads from the target's side: a purchase was “Refunded by” its refund. */
private fun RelationshipType.incomingLabel(): String = when (this) {
    RelationshipType.RELATED_TO -> "Related to"
    RelationshipType.TAX_ON -> "Tax charged"
    RelationshipType.FEE_FOR -> "Fee charged"
    RelationshipType.REFUND_OF -> "Refunded by"
    RelationshipType.CASHBACK_FOR -> "Cashback received"
    RelationshipType.REVERSAL_OF -> "Reversed by"
    RelationshipType.INSTALLMENT_OF -> "Installment"
    RelationshipType.SETTLEMENT_OF -> "Settled by"
    RelationshipType.ADJUSTMENT_OF -> "Corrected by"
}

/** 31 · Related transactions: links out of and into one event, with link and unlink. */
@Composable
fun RelatedTransactionsScreen(nav: NavController, transactionId: String) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    var showPicker by rememberSaveable { mutableStateOf(false) }
    var unlinkId by rememberSaveable { mutableStateOf<String?>(null) }
    var linkSeq by rememberSaveable { mutableIntStateOf(0) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val event = snapshot.eventById[transactionId]
    if (event == null) { MissingRecord(nav, "Related transactions", "This transaction no longer exists."); return }
    val zone = engine.context.zone
    val outgoing = remember(engine, event) {
        snapshot.linksFrom[event.id].orEmpty().mapNotNull { l -> snapshot.eventById[l.targetId]?.let { l to it } }
    }
    val incoming = remember(engine, event) {
        snapshot.linksTo[event.id].orEmpty().mapNotNull { l -> snapshot.eventById[l.sourceId]?.let { l to it } }
            .sortedBy { it.second.effectiveInstant }
    }
    // A purchase's rewards can be taken back; those reversals link to the reward, not the purchase.
    val indirect = remember(engine, event) {
        incoming.filter { it.first.type == RelationshipType.CASHBACK_FOR }.flatMap { (_, reward) ->
            snapshot.linksTo[reward.id].orEmpty().filter { it.type == RelationshipType.REVERSAL_OF }
                .mapNotNull { l -> snapshot.eventById[l.sourceId]?.let { Triple(l, it, reward) } }
        }
    }
    val summary = remember(engine, event) {
        event.expenseId?.takeIf { event.type == TransactionType.PURCHASE }?.let { engine.expenseSummary(it) }
    }
    val total = outgoing.size + incoming.size
    val title = engine.row(event).title.let { if (event.type == TransactionType.PURCHASE) snapshot.purchaseTitle(event) else it }

    fun open(other: LedgerEvent) = nav.navigate(TransactionDetailsRoute(other.id))

    LedgerScaffold(
        title = "Related transactions",
        context = "$title · ${if (total == 0) "no links" else "$total link${if (total == 1) "" else "s"}"}",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Link transaction",
                    onClick = { submitter.error = null; showPicker = true },
                    icon = Icons.Outlined.AddLink,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        item(key = "this-h") { SectionHeader("This transaction") }
        item(key = "this") { RowGroup { EventRow(engine, event, zone) } }
        if (summary != null && summary.linked.isNotEmpty()) {
            item(key = "net") {
                InfoBanner(
                    "Net cost after linked activity: ${MoneyFormatter.format(summary.netCostMinor, summary.currency)} " +
                        "(${MoneyFormatter.format(summary.currentPaidMinor, summary.currency)} paid).",
                    Modifier.padding(top = 8.dp),
                )
            }
        }
        if (total == 0) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.AccountTree,
                    "No related transactions",
                    "Link a reward, refund, fee, tax or correction to trace how this purchase’s cost changed.",
                )
            }
        }
        if (outgoing.isNotEmpty()) {
            item(key = "out-h") { SectionHeader("Links from this transaction") }
            item(key = "out") {
                RowGroup {
                    outgoing.forEachIndexed { i, (link, other) ->
                        if (i > 0) GroupDivider()
                        LinkRow(engine, link, other, link.type.label, onOpen = { open(other) }, onUnlink = { unlinkId = link.id })
                    }
                }
            }
        }
        if (incoming.isNotEmpty()) {
            item(key = "in-h") { SectionHeader("Linked to this transaction") }
            item(key = "in") {
                RowGroup {
                    incoming.forEachIndexed { i, (link, other) ->
                        if (i > 0) GroupDivider()
                        LinkRow(engine, link, other, link.type.incomingLabel(), onOpen = { open(other) }, onUnlink = { unlinkId = link.id })
                    }
                }
            }
        }
        if (indirect.isNotEmpty()) {
            item(key = "ind-h") { SectionHeader("Through linked rewards") }
            item(key = "ind") {
                RowGroup {
                    indirect.forEachIndexed { i, (_, reversal, reward) ->
                        if (i > 0) GroupDivider()
                        EventRow(
                            engine, reversal, zone,
                            subtitlePrefix = "Takes back ${MoneyFormatter.format(reward.money)} cashback",
                            amountLabel = effectLabel(engine, reversal),
                            onClick = { open(reversal) },
                        )
                    }
                }
            }
        }
        if (total > 0) {
            item(key = "note") { InfoBanner("Removing a link deletes neither transaction. Each change is kept in audit history.", Modifier.padding(top = 12.dp)) }
        }
    }

    val unlinking = unlinkId?.let { id -> (outgoing.map { it.first } + incoming.map { it.first } + indirect.map { it.first }).firstOrNull { it.id == id } }
    if (unlinking != null) {
        val id = unlinking.id
        val cashback = unlinking.type == RelationshipType.CASHBACK_FOR
        ConfirmDialog(
            title = "Remove this link?",
            body = buildString {
                append("Removing the link deletes neither transaction.")
                if (cashback) append(" The cashback stays posted and keeps reducing overall spending, but it no longer lowers this purchase’s net cost or category shares.")
            },
            confirmText = "Unlink",
            onConfirm = {
                unlinkId = null
                submitter.run({ ledger.write { unlink(id) } }) { submitter.message("Link removed") }
            },
            onDismiss = { unlinkId = null },
        )
    }

    if (showPicker) {
        LinkTransactionSheet(
            engine = engine,
            event = event,
            submitter = submitter,
            linkSeq = linkSeq,
            onOpenCashback = {
                showPicker = false
                if (event.type == TransactionType.CASHBACK) nav.navigate(LinkCashbackRoute(cashbackId = event.id))
                else nav.navigate(LinkCashbackRoute(purchaseId = event.id))
            },
            onDismiss = { showPicker = false },
            onLinked = { showPicker = false; linkSeq++; submitter.message("Linked") },
        )
    }
}

private fun effectLabel(engine: SpendingEngine, event: LedgerEvent): String {
    val signed = engine.impact(event)?.signedMinor ?: return movementLabel(event)
    return "${MoneyFormatter.format(signed, engine.context.currency, SignStyle.ALWAYS)} spending"
}

@Composable
private fun LinkRow(engine: SpendingEngine, link: Link, other: LedgerEvent, relation: String, onOpen: () -> Unit, onUnlink: () -> Unit) {
    val prefix = listOfNotNull(relation, link.description?.takeIf { it.isNotBlank() }).joinToString(" · ")
    EventRow(
        engine, other, engine.context.zone,
        subtitlePrefix = prefix,
        amountLabel = effectLabel(engine, other),
        onClick = onOpen,
        trailing = {
            IconButton(onClick = onUnlink) {
                Icon(Icons.Outlined.LinkOff, contentDescription = "Unlink $relation ${engine.row(other).title}")
            }
        },
    )
}

/** Chooses a relationship type, its direction and another transaction, then links them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkTransactionSheet(
    engine: SpendingEngine,
    event: LedgerEvent,
    submitter: Submitter,
    linkSeq: Int,
    onOpenCashback: () -> Unit,
    onDismiss: () -> Unit,
    onLinked: () -> Unit,
) {
    val snapshot = engine.snapshot
    val zone = engine.context.zone
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val linkId = rememberStableId("link", event.id, linkSeq)
    var type by rememberSaveable { mutableStateOf(if (event.type == TransactionType.PURCHASE) RelationshipType.REFUND_OF else RelationshipType.RELATED_TO) }
    // A purchase is usually the target (a refund is “Refund of” the purchase); other events usually point at it.
    var thisIsSource by rememberSaveable { mutableStateOf(event.type != TransactionType.PURCHASE) }
    var query by rememberSaveable { mutableStateOf("") }
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    val candidates = rememberReport(snapshot.events.size, engine, query, event.id) {
        if (query.isBlank()) snapshot.events.asSequence().filter { it.id != event.id && it.isLive }.take(30).toList()
        else engine.search(query, includeHidden = true).filter { it.id != event.id }
    }.orEmpty()
    val target = targetId?.let { snapshot.eventById[it] }
    val thisTitle = engine.row(event).title
    val types = RelationshipType.entries.filter { it != RelationshipType.CASHBACK_FOR }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        ReportBackGestures()
        // The fields scroll and the Link button stays pinned, so it is reachable with the keyboard open or large text.
        Column(Modifier.fillMaxWidth().padding(horizontal = Dimens.sideInset).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Link transaction", style = MaterialTheme.typography.titleLarge)
                PickerField("Relationship", types.map { Option(it, it.label) }, type, { type = it })
                ChoiceChips(
                    options = listOf(true, false),
                    selected = setOf(thisIsSource),
                    label = { if (it) "This → other" else "Other → this" },
                    onToggle = { thisIsSource = it },
                )
                if (type == RelationshipType.REVERSAL_OF) {
                    InfoBanner("Only a reversal can be “Reversal of” another transaction, and it can reverse just one.")
                }
                if (event.type == TransactionType.CASHBACK || event.type == TransactionType.PURCHASE) {
                    TextButton(onClick = onOpenCashback) { Text("Linking cashback? Use Link cashback") }
                }
                LedgerTextField(
                    query, { query = it }, "Search transactions",
                    trailingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    supporting = if (query.isBlank()) "Recent activity, newest first" else "${candidates.size} found",
                )
                RowGroup {
                    if (candidates.isEmpty()) {
                        Text(
                            "No transactions match “$query”.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(candidates, key = { it.id }) { other ->
                                SelectableEventRow(engine, other, zone, selected = other.id == targetId, onSelect = { targetId = other.id })
                                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
                LedgerTextField(note, { note = it }, "Note (optional)")
                if (target != null) {
                    val targetTitle = engine.row(target).title
                    val (from, to) = if (thisIsSource) thisTitle to targetTitle else targetTitle to thisTitle
                    Text(
                        "$from → ${type.label} → $to",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                submitter.error?.let { ErrorBanner(it) }
            }
            Spacer(Modifier.height(12.dp))
            PrimaryButton(
                "Link",
                enabled = target != null,
                busy = submitter.busy,
                icon = Icons.Outlined.AddLink,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val other = target ?: return@PrimaryButton
                    val draft = LinkDraft(
                        linkId = linkId,
                        sourceId = if (thisIsSource) event.id else other.id,
                        targetId = if (thisIsSource) other.id else event.id,
                        type = type,
                        description = note.trim().ifEmpty { null },
                    )
                    submitter.run({ ledger.write { link(draft) } }) { onLinked() }
                },
            )
        }
    }
}
