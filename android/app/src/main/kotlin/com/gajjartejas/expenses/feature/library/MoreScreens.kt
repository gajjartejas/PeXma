package com.gajjartejas.expenses.feature.library

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.BuildConfig
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SwitchRow
import com.gajjartejas.expenses.core.ui.components.currencyOptions
import com.gajjartejas.expenses.core.ui.theme.ThemeMode
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.ledger.SharedSetting
import com.gajjartejas.expenses.navigation.ArchivedExpensesRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.BudgetsRoute
import com.gajjartejas.expenses.navigation.CategoriesRoute
import com.gajjartejas.expenses.navigation.ExportRoute
import com.gajjartejas.expenses.navigation.ItemCatalogRoute
import com.gajjartejas.expenses.navigation.MerchantsRoute
import com.gajjartejas.expenses.navigation.PaymentMethodsRoute
import com.gajjartejas.expenses.navigation.PendingConversionsRoute
import com.gajjartejas.expenses.navigation.RecurringRoute
import com.gajjartejas.expenses.navigation.SettingsRoute
import com.gajjartejas.expenses.navigation.SyncRoute
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

private data class MoreRow(val title: String, val supporting: String, val icon: ImageVector, val route: Any)

/** 55 · More: planning, library, records and app settings. A top-level tab, so it has no back affordance. */
@Composable
fun MoreScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    var confirmExample by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val exampleLoaded = remember(snapshot) { ExampleLedger.isLoaded(snapshot) }
    val sections = remember(snapshot, settings.reportingCurrency) {
        val activeBudgets = snapshot.budgets.count { it.isActive && !it.isArchived }
        val activeSchedules = snapshot.recurring.count { it.status == RecurringExpenseStatus.ACTIVE }
        val pending = snapshot.events.sumOf { event -> event.valuations.count { it.status == ValuationStatus.PENDING } }
        val items = snapshot.items.count { !it.isArchived }
        val categories = snapshot.categories.count { !it.isArchived }
        val merchants = snapshot.platforms.count { !it.isArchived }
        val archived = snapshot.expenses.count { it.isArchived }
        val methods = snapshot.methods.count { !it.isArchived }
        listOf(
            "Planning" to listOf(
                MoreRow("Budgets", "Limits by category and period · ${activeBudgets} active", Icons.Outlined.Savings, BudgetsRoute),
                MoreRow("Recurring expenses", "Subscriptions and bills on a schedule · ${activeSchedules} active", Icons.Outlined.EventRepeat, RecurringRoute),
                MoreRow(
                    "Pending conversions",
                    if (pending == 0) "All foreign postings have a value in ${settings.reportingCurrency}"
                    else "${plural(pending, "posting")} without a value in ${settings.reportingCurrency}",
                    Icons.Outlined.CurrencyExchange, PendingConversionsRoute,
                ),
            ),
            "Library" to listOf(
                MoreRow("Item catalog", "Products and services you buy · ${plural(items, "item")}", Icons.Outlined.Inventory2, ItemCatalogRoute),
                MoreRow("Categories", "Spending shares and catalog labels · $categories", Icons.Outlined.Category, CategoriesRoute),
                MoreRow("Merchants", "Sellers, websites and services · $merchants", Icons.Outlined.Storefront, MerchantsRoute),
            ),
            "Records" to listOf(
                MoreRow("Archived expenses", "Hidden from browsing, kept in totals · $archived", Icons.Outlined.Archive, ArchivedExpensesRoute),
                MoreRow("Payment methods", "How bank payments were made (Paid via) · $methods", Icons.Outlined.CreditCard, PaymentMethodsRoute),
                MoreRow("Audit history", "Every recorded change, newest first", Icons.Outlined.History, AuditHistoryRoute()),
            ),
            "App" to listOf(
                MoreRow("Export and restore", "Spreadsheets, documents and a full backup in one file", Icons.Outlined.SaveAlt, ExportRoute),
                MoreRow("Settings and appearance", "Theme, reporting currency, time zone and sync", Icons.Outlined.Settings, SettingsRoute),
            ),
        )
    }

    LedgerScaffold(
        title = "More",
        context = "Planning, library, records and settings",
        snackbar = submitter.snackbar,
    ) {
        sections.forEach { (title, rows) ->
            item(key = "h-$title") { SectionHeader(title) }
            item(key = "g-$title") {
                RowGroup {
                    rows.forEachIndexed { i, row ->
                        if (i > 0) GroupDivider()
                        LedgerRow(
                            title = row.title,
                            subtitle = row.supporting,
                            icon = row.icon,
                            trailing = { Chevron() },
                            onClick = { nav.navigate(row.route) },
                        )
                    }
                }
            }
        }
        if (BuildConfig.DEBUG) {
            item(key = "h-debug") { SectionHeader("Developer") }
            item(key = "g-debug") {
                RowGroup {
                    LedgerRow(
                        title = if (exampleLoaded) "Remove example ledger" else "Load example ledger",
                        subtitle = if (exampleLoaded) "Deletes the example records. Your own records stay." else "Test builds only · the October 2026 reference purchase and more",
                        icon = Icons.Outlined.Science,
                        trailing = { if (submitter.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Chevron() },
                        onClick = { if (!submitter.busy) confirmExample = true },
                    )
                }
            }
        }
    }

    if (confirmExample && exampleLoaded) {
        ConfirmDialog(
            title = "Remove example ledger?",
            body = "Deletes the example purchases, accounts, merchants, items, budget and schedule for good, with their history and any balances recorded for those accounts. " +
                "Your own records stay, and so does an example account, merchant or item that they use.",
            confirmText = "Remove example",
            onConfirm = {
                confirmExample = false
                submitter.run({ ExampleLedger.remove(ledger, sync.replica) }) { kept ->
                    submitter.message(if (kept.isEmpty()) "Example ledger removed" else "Example removed. Kept, because your records use them: ${kept.joinToString()}")
                }
            },
            onDismiss = { confirmExample = false },
        )
    } else if (confirmExample) {
        ConfirmDialog(
            title = "Load example ledger?",
            body = "Adds the October 2026 reference purchase: a ₹799 mouse and a ₹599 keyboard (₹1,398 paid) with a linked ₹5 cashback, " +
                "the November examples (₹700 by debit card and ₹300 by UPI from HDFC Savings), and a US$10 domain renewal whose INR value is pending. " +
                "Existing records are kept. Loading it again changes nothing.",
            confirmText = "Load example",
            onConfirm = {
                confirmExample = false
                submitter.run({ ExampleLedger.load(ledger) }) {
                    container.reporting.setRange(DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)))
                    submitter.message("Example ledger loaded · showing 01–31 Oct 2026")
                }
            },
            onDismiss = { confirmExample = false },
        )
    }
}

private val COMMON_ZONES = listOf(
    "Asia/Kolkata", "UTC", "Europe/London", "Europe/Berlin", "America/New_York", "America/Los_Angeles",
    "Asia/Dubai", "Asia/Singapore", "Asia/Tokyo", "Australia/Sydney",
)

private fun zoneLabel(id: String, now: java.time.Instant): String {
    val zone = runCatching { ZoneId.of(id) }.getOrNull() ?: return id
    if (id == "UTC") return "UTC"
    val offset = zone.rules.getOffset(now).id.let { if (it == "Z") "+00:00" else it }
    return "$id (UTC$offset)"
}

private fun zoneOptions(current: String, now: java.time.Instant): List<Option<String>> {
    val device = ZoneId.systemDefault().id
    val options = mutableListOf(Option(device, "Device · ${zoneLabel(device, now)}"))
    (COMMON_ZONES + current).distinct().filter { it != device }.forEach { options += Option(it, zoneLabel(it, now)) }
    return options
}

/** Settings and appearance: theme, dynamic color, reporting currency and time zone, and the privacy note. */
@Composable
fun SettingsScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    val scope = rememberCoroutineScope()
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val now = remember { container.clock.now() }
    val zones = remember(settings.reportingZone, now) { zoneOptions(settings.reportingZone, now) }
    val currencies = remember(settings.reportingCurrency) { currencyOptions(settings.reportingCurrency) }
    val connection by container.sync.connection.collectAsStateWithLifecycle()
    val connected = !connection?.server.isNullOrEmpty()

    LedgerScaffold(
        title = "Settings and appearance",
        context = "Theme stays on this device. Currency and time zone sync.",
        onBack = { nav.popBackStack() },
    ) {
        item(key = "h-appearance") { SectionHeader("Appearance") }
        item(key = "theme") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Theme", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoiceChips(
                    options = ThemeMode.entries,
                    selected = setOf(settings.themeMode),
                    label = { it.label },
                    onToggle = { mode -> scope.launch { container.settings.setTheme(mode) } },
                )
            }
        }
        item(key = "dynamic") {
            RowGroup {
                SwitchRow(
                    title = "Dynamic color",
                    subtitle = if (dynamicSupported) "Use colors from your wallpaper. Off keeps the app palette."
                    else "Needs Android 12 or later. The app palette is used.",
                    icon = Icons.Outlined.Wallpaper,
                    checked = dynamicSupported && settings.dynamicColor,
                    enabled = dynamicSupported,
                    onCheckedChange = { enabled -> scope.launch { container.settings.setDynamicColor(enabled) } },
                )
            }
        }
        item(key = "h-reporting") { SectionHeader("Reporting") }
        item(key = "currency") {
            PickerField(
                label = "Reporting currency",
                options = currencies,
                selected = settings.reportingCurrency,
                onSelect = { code -> scope.launch { container.ledger.records { saveSetting(SharedSetting.CURRENCY, code) } } },
                supporting = "Totals, budgets and analytics use this currency. Foreign postings need a saved equivalent.",
            )
        }
        item(key = "zone") {
            PickerField(
                label = "Reporting time zone",
                options = zones,
                selected = settings.reportingZone,
                onSelect = { id -> scope.launch { container.ledger.records { saveSetting(SharedSetting.ZONE, id) } } },
                supporting = "Days, From/To ranges and budget periods start at midnight in this zone. " +
                    "Now: ${settings.zone.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}.",
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        item(key = "h-sync") { SectionHeader("Sync") }
        item(key = "sync") {
            RowGroup {
                LedgerRow(
                    title = when {
                        !connected -> "Sync with your web app"
                        connection?.signedOut == true -> "Sync has stopped"
                        else -> "Synced with ${syncHost(connection?.server.orEmpty())}"
                    },
                    subtitle = if (connected) connection?.problem ?: lastSyncText(connection?.lastSync, settings.zone) else "Not connected. The ledger is only on this device.",
                    icon = Icons.Outlined.Sync,
                    onClick = { nav.navigate(SyncRoute) },
                )
            }
        }
        item(key = "h-privacy") { SectionHeader("Privacy") }
        item(key = "privacy") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoBanner("Cards store only the final four digits. CVVs and full numbers are never stored.", icon = Icons.Outlined.Lock)
                InfoBanner("Receipts and photos are copied into app storage on this device" + (if (connected) " and your server" else "") + ". The ledger keeps only their details.", icon = Icons.Outlined.PhotoLibrary)
            }
        }
        item(key = "h-about") { SectionHeader("About") }
        item(key = "about") {
            RowGroup {
                DetailRow("Version", BuildConfig.VERSION_NAME + if (BuildConfig.DEBUG) " · debug" else "")
                GroupDivider()
                DetailRow("Ledger", if (connected) "On this device and your server" else "Stored on this device")
            }
        }
    }
}
