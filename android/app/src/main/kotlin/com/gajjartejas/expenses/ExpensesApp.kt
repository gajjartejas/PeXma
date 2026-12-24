package com.gajjartejas.expenses

import android.app.Application
import com.gajjartejas.expenses.feature.insights.RecurringReminders
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ExpensesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        RecurringReminders.schedule(this)
        container.scope.launch {
            // Remove files left behind by an interrupted save.
            val attachments = container.ledger.snapshot.filterNotNull().first().attachments
            container.files.sweep(attachments.flatMap { listOfNotNull(it.localPath, it.thumbnailPath) }.toSet())
        }
    }
}
