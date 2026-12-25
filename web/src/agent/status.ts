import type { Context } from '../context.js';
import type * as M from '../db/model.js';
import { formatMoney } from '../money.js';
import { balanceEffect } from '../reporting/engine.js';
import { addDays, type LocalDate, localDate } from '../time.js';

/** How complete an account is: which days its statements cover, what is missing between them, and whether the money agrees. */
export interface Coverage {
  readonly account: string;
  readonly account_id: string;
  readonly statements: number;
  readonly from: LocalDate;
  readonly to: LocalDate;
  readonly missing: readonly { readonly from: LocalDate; readonly to: LocalDate; readonly balance_changed_by?: string }[];
  /** The first statement whose closing balance the ledger does not reach. Later ones usually differ for the same reason. */
  readonly first_difference: {
    readonly file: string;
    readonly date: LocalDate;
    readonly statement: string;
    readonly ledger: string;
    readonly difference: string;
  } | null;
}

export function coverage(context: Context, account: M.SourceRow, zone: string): Coverage | null {
  const statements = context.imports.statements(account.id);
  const [first] = statements;
  if (!first?.period_from || !first.period_to) return null;
  const show = (minor: number): string => formatMoney(minor, account.currency);

  const missing: { from: LocalDate; to: LocalDate; balance_changed_by?: string }[] = [];
  let end = first.period_to;
  let closing = first.closing;
  for (const next of statements.slice(1)) {
    if (next.period_from === null || next.period_to === null) continue;
    if (next.period_from > addDays(end, 1)) {
      const known = closing !== null && next.opening !== null;
      missing.push({
        from: addDays(end, 1),
        to: addDays(next.period_from, -1),
        ...(known && { balance_changed_by: show((next.opening ?? 0) - (closing ?? 0)) }),
      });
    }
    if (next.period_to >= end) {
      end = next.period_to;
      closing = next.closing;
    }
  }

  // Each side of a transfer has the date of its own statement, which can differ from the other side's.
  const dates = new Map(
    context.imports.sql
      .all<{ id: string; date: string }>(
        `SELECT e.event_id AS id, min(e.date) AS date FROM evidence e JOIN file f ON f.id = e.file_id
         WHERE e.account_id = ? AND f.kind IN ('bank_statement', 'card_statement') GROUP BY e.event_id`,
        account.id,
      )
      .map((row) => [row.id, row.date]),
  );
  const moves = new Map<LocalDate, number>();
  for (const row of context.sql.all<{ id: string; at: string; direction: M.Direction; amount: number }>(
    `SELECT t.id, t.posted_date AS at, e.direction, e.amount_minor AS amount FROM account_entry e
     JOIN financial_transaction t ON t.id = e.transaction_id WHERE e.payment_source_id = ? AND t.status = 'POSTED'`,
    account.id,
  )) {
    const date = dates.get(row.id) ?? localDate(row.at, zone);
    moves.set(date, (moves.get(date) ?? 0) + balanceEffect(account, row.direction, row.amount));
  }
  const days = [...moves].sort(([a], [b]) => (a < b ? -1 : 1));
  let balance = account.opening_balance_minor;
  let at = 0;
  let difference: Coverage['first_difference'] = null;
  for (const file of [...statements].sort((a, b) => ((a.period_to ?? '') < (b.period_to ?? '') ? -1 : 1))) {
    if (file.closing === null || file.period_to === null) continue;
    for (let day = days[at]; day && day[0] <= file.period_to; day = days[++at]) balance += day[1];
    if (balance !== file.closing) {
      difference = {
        file: file.name,
        date: file.period_to,
        statement: show(file.closing),
        ledger: show(balance),
        difference: show(file.closing - balance),
      };
      break;
    }
  }
  return {
    account: account.name,
    account_id: account.id,
    statements: statements.length,
    from: first.period_from,
    to: end,
    missing,
    first_difference: difference,
  };
}
