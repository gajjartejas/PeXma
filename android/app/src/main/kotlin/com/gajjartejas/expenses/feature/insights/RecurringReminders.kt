package com.gajjartejas.expenses.feature.insights

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gajjartejas.expenses.ExpensesApp
import com.gajjartejas.expenses.MainActivity
import com.gajjartejas.expenses.R
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.data.LedgerSnapshot
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Daily reminders for recurring expenses. A schedule's reminder is an expectation only: the notification never
 * records a payment.
 */
object RecurringReminders {
    const val CHANNEL_ID = "reminders"
    private const val WORK_NAME = "recurring-expense-reminders"

    /** Enqueues the daily check once; later calls keep the existing work. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<RecurringReminderWorker>(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** ACTIVE schedules whose next due date is between today and their reminder lead time, inclusive. */
    fun dueForReminder(snapshot: LedgerSnapshot, today: LocalDate): List<RecurringExpense> =
        snapshot.recurring.filter { schedule ->
            val lead = schedule.reminderDaysBefore ?: return@filter false
            if (schedule.status != RecurringExpenseStatus.ACTIVE) return@filter false
            val days = ChronoUnit.DAYS.between(today, schedule.nextDueDate)
            days in 0..lead.toLong()
        }

    internal fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Payment reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Reminders before a recurring expense is due"
        }
        manager.createNotificationChannel(channel)
    }

    internal fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
}

/** Posts one notification per schedule that falls inside its reminder window. */
class RecurringReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? ExpensesApp ?: return Result.success()
        val container = app.container
        val snapshot = container.ledger.snapshot.filterNotNull().first()
        val zone = container.settings.settings.value.zone
        val today = LedgerDates.localDate(container.clock.now(), zone)
        val due = RecurringReminders.dueForReminder(snapshot, today)
        if (due.isEmpty()) return Result.success()

        RecurringReminders.ensureChannel(applicationContext)
        if (!RecurringReminders.canNotify(applicationContext)) return Result.success()

        val openApp = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val manager = NotificationManagerCompat.from(applicationContext)
        due.forEach { schedule ->
            val title = snapshot.expenseById[schedule.expenseId]?.title ?: "Recurring expense"
            val days = ChronoUnit.DAYS.between(today, schedule.nextDueDate)
            val whenText = when (days) {
                0L -> "due today"
                1L -> "due tomorrow"
                else -> "due in $days days"
            }
            val account = schedule.sourceId?.let { snapshot.sourceById[it]?.name }
            val body = buildString {
                append("Expected ").append(MoneyFormatter.format(schedule.expected))
                append(" on ").append(LedgerDates.day(schedule.nextDueDate))
                if (account != null) append(" from ").append(account)
                append(". It becomes spending when the payment posts.")
            }
            val notification = NotificationCompat.Builder(applicationContext, RecurringReminders.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("$title $whenText")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            try {
                manager.notify(schedule.id, schedule.id.hashCode(), notification)
            } catch (_: SecurityException) {
                // Permission was revoked between the check and the post; try again tomorrow.
            }
        }
        return Result.success()
    }
}
