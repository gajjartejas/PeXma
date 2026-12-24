package com.gajjartejas.expenses.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.data.sync.SyncConnection
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.launch

internal fun syncHost(server: String): String = server.substringAfter("://")
internal fun lastSyncText(at: Instant?, zone: ZoneId): String = if (at == null) "Not synced yet" else "Last synced ${LedgerDates.dateTime(at, zone)}"

/** Connects this phone to the web app and shows how syncing is going. */
@Composable
fun SyncScreen(nav: NavController) {
    val connection by LocalAppContainer.current.sync.connection.collectAsStateWithLifecycle()
    val current = connection ?: return
    if (current.server.isEmpty() || current.signedOut) ConnectForm(nav, current) else SyncStatus(nav, current)
}

@Composable
private fun ConnectForm(nav: NavController, connection: SyncConnection) {
    val submitter = rememberSubmitter()
    var address by rememberSaveable(connection.server) { mutableStateOf(syncHost(connection.server)) }
    // Kept only in memory: a password must not end up in the saved state on disk.
    var password by remember { mutableStateOf("") }
    FormScaffold(
        title = "Sync with your web app",
        context = "Keep this phone and your own server the same.",
        longTitle = true,
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    if (connection.signedOut) "Sign in again" else "Connect",
                    onClick = { submitter.run({ sync.connect(address, password) }) { password = "" } },
                    modifier = Modifier.weight(1f), enabled = address.isNotBlank() && password.isNotEmpty(), busy = submitter.busy,
                )
            }
        },
    ) {
        (submitter.error ?: connection.problem)?.let { ErrorBanner(it) }
        LedgerTextField(
            address, { address = it }, "Server address", supporting = "The domain of your web app, for example expenses.example.com",
            keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None,
        )
        LedgerTextField(
            password, { password = it }, "Password", supporting = "The password of the web app",
            keyboardType = KeyboardType.Password, capitalization = KeyboardCapitalization.None, visualTransformation = PasswordVisualTransformation(),
        )
        InfoBanner(
            "The password is used once and is not kept. This phone gets its own access, which you can remove in the web app.", icon = Icons.Outlined.Lock,
        )
        InfoBanner("If a record was changed on both sides, the latest change replaces the earlier one.", icon = Icons.Outlined.Sync)
    }
}

@Composable
private fun SyncStatus(nav: NavController, connection: SyncConnection) {
    val container = LocalAppContainer.current
    val running by container.sync.running.collectAsStateWithLifecycle()
    val progress by container.sync.progress.collectAsStateWithLifecycle()
    val zone = rememberSettings().zone
    val scope = rememberCoroutineScope()
    var confirming by rememberSaveable { mutableStateOf(false) }
    FormScaffold(
        title = "Sync", context = "This phone and your server hold the same ledger.", onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(androidx.compose.ui.unit.Dp(12f))) {
                    SecondaryButton("Disconnect", { confirming = true }, Modifier.weight(1f), enabled = !running)
                    PrimaryButton("Sync now", { container.scope.launch { container.sync.sync() } }, Modifier.weight(1f), busy = running, icon = Icons.Outlined.Sync)
                }
            }
        },
    ) {
        connection.problem?.let { ErrorBanner(it) }
        RowGroup {
            DetailRow("Server", syncHost(connection.server))
            GroupDivider()
            DetailRow("Last synced", connection.lastSync?.let { LedgerDates.dateTime(it, zone) } ?: if (running) "Syncing now" else "Not yet")
            progress?.let {
                GroupDivider()
                DetailRow("Syncing now", it)
            }
        }
        InfoBanner(
            "Syncs when you open the app, a few seconds after you save, and every hour while online. Everything also works offline.", icon = Icons.Outlined.Sync,
        )
    }
    if (confirming) {
        ConfirmDialog(
            title = "Stop syncing?", body = "The ledger stays on this phone and on the server. Changes will no longer travel between them.",
            confirmText = "Disconnect", onConfirm = { confirming = false; scope.launch { container.sync.disconnect() } }, onDismiss = { confirming = false },
        )
    }
}
