package com.gajjartejas.expenses.reporting

import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.data.LedgerSnapshot
import kotlinx.coroutines.CancellationException

/**
 * Finds events by text: every word must appear in the event, its purchase, items, merchant or accounts. Names are looked
 * up once per word, so checking a hundred thousand events compares little text.
 */
class TextSearch(private val snapshot: LedgerSnapshot, query: String) {
    private val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map(::Word)
    val isBlank get() = words.isEmpty()

    /** Stops when its answer is no longer wanted, for example because the words changed. */
    fun matches(event: LedgerEvent): Boolean {
        if (Thread.currentThread().isInterrupted) throw CancellationException("The search was replaced")
        return words.all { it.isIn(event) }
    }

    private inner class Word(private val text: String) {
        private fun found(value: String?) = value != null && value.contains(text, ignoreCase = true)
        private val merchants = snapshot.platforms.filter { found(it.name) }.mapTo(HashSet()) { it.id }
        private val items = snapshot.items.filter { found(it.name) || found(it.company) }.mapTo(HashSet()) { it.id }
        private val accounts = snapshot.sources.filter { found(it.name) }.mapTo(HashSet()) { it.id }
        private val methods = snapshot.methods.filter { found(it.name) }.mapTo(HashSet()) { it.id }

        fun isIn(event: LedgerEvent): Boolean {
            if (found(event.description) || found(event.notes) || found(event.externalId) || found(event.type.label)) return true
            if (event.entries.any { it.sourceId in accounts || it.methodId in methods }) return true
            val expense = snapshot.effectiveExpense(event) ?: return false
            return found(expense.title) || found(expense.description) || expense.platformId in merchants || expense.lines.any { it.itemId in items }
        }
    }
}
