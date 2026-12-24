package com.example.expenses

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.expenses.core.time.DateRange
import com.example.expenses.core.ui.theme.ExpensesTheme
import com.example.expenses.data.ExampleLedger
import com.example.expenses.navigation.ExpensesNavigation
import kotlinx.coroutines.launch
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as ExpensesApp).container
        if (savedInstanceState == null) handleDebugExtras(intent, container)
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalAppContainer provides container) {
                ExpensesTheme(themeMode = settings.themeMode, dynamicColor = settings.dynamicColor) {
                    ExpensesNavigation()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as ExpensesApp).container.sync.onAppOpened()
    }

    /**
     * Debug builds only: `adb shell am start -n com.example.expenses/.MainActivity --ez load_example true`
     * loads the AGENTS.md reference ledger and shows October 2026, for checking screens against the designs.
     */
    private fun handleDebugExtras(intent: Intent?, container: AppContainer) {
        if (!BuildConfig.DEBUG || intent == null) return
        if (intent.getBooleanExtra("load_example", false)) {
            container.scope.launch { ExampleLedger.load(container.ledger) }
        }
        intent.getStringExtra("range")?.let { value ->
            runCatching {
                val (from, to) = value.split("..").map(LocalDate::parse)
                container.reporting.setRange(DateRange(from, to))
            }
        }
    }
}
