import { McpServer } from '@modelcontextprotocol/server';
import { z } from 'zod';
import type { Context } from '../context.js';
import * as M from '../db/model.js';
import { LedgerError, newId } from '../ledger/core.js';
import { nextDue } from '../ledger/records.js';
import { toInput } from '../money.js';
import { isLive } from '../reporting/engine.js';
import { when } from '../reporting/snapshot.js';
import { addDays, daysBetween, instantFor, localDate, now } from '../time.js';
import { type Agent, SCOPES } from './access.js';
import { type Ask, balancesAt, COUNTING, Finder, filter, full, GROUP_BY, isUncategorized, Question, report } from './ask.js';
import { Content, DocumentStore } from './documents.js';
import { FILE_KIND, FILE_STATUS } from './files.js';
import { INSTRUCTIONS, importGuide } from './guide.js';
import type { Importer } from './importer.js';
import { alike, amountOf, readable } from './names.js';
import {
  balance,
  chargeSchema,
  date,
  documentTag,
  fileSchema,
  itemSchema,
  money,
  necessity,
  recordRef,
  rowSchema,
} from './rows.js';
import { coverage } from './status.js';
import { accountView, detailView, documentView, transactionView, upcomingView } from './views.js';

const keys = <T extends string>(labels: Readonly<Record<T, string>>) => Object.keys(labels) as [T, ...T[]];
const page = {
  limit: z.number().int().min(1).max(200).default(50),
  offset: z.number().int().min(0).default(0),
};
const owner = z.object({
  kind: z.enum(['transaction', 'item', 'account']),
  id: z.string(),
});

/** One MCP server for one request. An agent that may only read does not see the tools that write. */
export function mcpServer(context: Context, importer: Importer, agent: Agent): McpServer {
  const server = new McpServer({ name: 'my-expenses', title: 'My Expenses', version: '1.0.0' }, { instructions: INSTRUCTIONS });
  const mayWrite = agent.scope.split(' ').includes(SCOPES.write);
  const { writer } = importer;
  const documents = new DocumentStore(context, importer);
  const engine = () => context.engine();
  const names = () => importer.lookup();

  const add = <Input extends z.ZodObject>(
    name: string,
    kind: 'read' | 'write' | 'undo',
    title: string,
    description: string,
    input: Input,
    run: (args: z.output<Input>) => unknown,
  ): void => {
    if (kind !== 'read' && !mayWrite) return;
    server.registerTool(
      name,
      {
        title,
        description,
        // Strict, so that a filter with a wrong name is refused and not left out without a word.
        inputSchema: input.strict() as z.ZodObject,
        annotations: {
          title,
          readOnlyHint: kind === 'read',
          destructiveHint: kind === 'undo',
          idempotentHint: kind === 'read',
          openWorldHint: false,
        },
      },
      async (args: unknown) => {
        try {
          const result = await run(args as z.output<Input>);
          if (kind !== 'read') importer.forgetNames(); // It may have added a merchant or changed a category.
          if (result instanceof Content) return { content: [...result.parts] };
          return { content: [{ type: 'text' as const, text: typeof result === 'string' ? result : JSON.stringify(result) }] };
        } catch (error) {
          if (!(error instanceof LedgerError)) throw error;
          return { content: [{ type: 'text' as const, text: error.message }], isError: true };
        }
      },
    );
  };
  const find = (ask: Ask): M.Tx[] => new Question(engine(), ask).matches().map((match) => match.event);
  const event = (id: string): M.Tx => engine().data.event.get(id) ?? fail(`There is no transaction ${id}`);

  // Reading ------------------------------------------------------------------------------------------------------------------

  add(
    'get_overview',
    'read',
    'Overview',
    'Accounts, categories, payment methods, how much the ledger holds and what is being imported. Call this first.',
    z.object({}),
    () => {
      const current = engine();
      const { data } = current;
      const last = data.events[0];
      const first = data.events.at(-1);
      return {
        today: localDate(now(), current.zone),
        time_zone: current.zone,
        reporting_currency: current.currency,
        may_write: mayWrite,
        accounts: data.sources.filter((row) => row.archived_at === null).map(accountView),
        payment_methods: data.methods.filter((row) => row.archived_at === null).map((row) => ({ id: row.id, name: row.name })),
        categories: data.categories
          .filter((row) => row.archived_at === null)
          .map((row) => ({ id: row.id, path: data.categoryPath(row.id), ...(row.type !== 'EXPENSE' && { type: row.type }) })),
        counts: {
          transactions: data.events.length,
          merchants: data.platforms.length,
          items: data.items.length,
          documents: data.attachments.length,
          uncategorized: data.events.filter(isUncategorized).length,
        },
        ...(first && last && { from: localDate(when(first), current.zone), to: localDate(when(last), current.zone) }),
        imports: { files: context.imports.counts(), open_lines: context.imports.openCount() },
      };
    },
  );

  add(
    'get_import_guide',
    'read',
    'Import guide',
    'How to import statements, orders, payment apps and e-mails, also thousands of files by script. Read this before importing.',
    z.object({}),
    () => importGuide(context.config.origin),
  );

  add(
    'search_transactions',
    'read',
    'Search transactions',
    'Finds transactions, newest first. The sums are of all that match, not only of those listed. See get_report for groups.',
    filter.extend(page),
    ({ limit, offset, ...ask }) => {
      const current = engine();
      const question = new Question(current, ask);
      const found = question.matches();
      const text = (minor: number): string => toInput(minor, current.currency);
      const spending = question.sum(found, 'spending');
      const about = full({
        total: found.length,
        filter_meant: question.meant(),
        net_spending: text(spending.net),
        money_out: text(question.sum(found, 'money_out').net),
        money_in: text(question.sum(found, 'money_in').net),
        pending_not_counted: question.pending(found),
        without_value_in_this_currency: spending.unknown || null,
      });
      return {
        ...about,
        transactions: found
          .slice(offset, offset + limit)
          .map((match) => transactionView(current, match.event, question.part(match))),
      };
    },
  );

  add(
    'get_transaction',
    'read',
    'One transaction',
    'A transaction with its items, documents, links, changes and the files it came from.',
    z.object({ id: z.string() }),
    ({ id }) => detailView(context, engine(), event(id)),
  );

  add(
    'get_report',
    'read',
    'Report',
    'Totals of a period in groups, with any filter. Spending takes off refunds and cashback and leaves out own transfers and card payments. money_out and money_in count everything that left or reached the accounts, also transfers, investments and payments to people. compare_with puts the largest increase first.',
    filter.extend({
      by: z.enum(GROUP_BY).default('category').describe('payee is the merchant, person or other account'),
      across: z.enum(GROUP_BY).optional().describe('A second grouping as columns, such as year'),
      compare_with: z.strictObject({ from: date, to: date }).optional().describe('An earlier period of the same length'),
      counting: z.enum(COUNTING).default('spending'),
      limit: page.limit,
    }),
    ({ by, across, compare_with, counting, limit, ...ask }) =>
      report(engine(), { ask, by, across, compare: compare_with, counting, limit }),
  );

  add(
    'get_upcoming',
    'read',
    'Upcoming and overdue payments',
    'Bills, recharges, subscriptions, rent and card bills that are due or overdue: from schedules, and from payments that have been regular, such as an electricity bill that differs each month. Also payments entered as pending. Expected amounts are not spending.',
    z.object({ days: z.number().int().min(1).max(400).default(30) }),
    ({ days }) => upcomingView(engine(), days),
  );

  add(
    'get_balances',
    'read',
    'Balances over time',
    'What each account held, or was owed on a card, at the end of given days, and all of them together.',
    z.object({ dates: z.array(date).min(1).max(60), account: recordRef.optional() }),
    ({ dates, account }) => balancesAt(engine(), dates, account === undefined ? null : new Finder(engine()).accounts([account])),
  );

  add(
    'read_document',
    'read',
    'Read a document',
    'The content of a stored document: text as text, a picture as a picture, and a PDF or other file as the file. IDs come from get_transaction and list_records.',
    z.object({ id: z.string(), from_character: z.number().int().min(0).default(0) }),
    ({ id, from_character }) => documents.read(id, from_character),
  );

  add(
    'list_records',
    'read',
    'List records',
    'Merchants, items, documents, budgets, recurring payments, all accounts with the closed ones, or balances noted from statements.',
    z.object({
      kind: z.enum(['merchants', 'items', 'documents', 'budgets', 'recurring', 'accounts', 'noted_balances']),
      text: z.string().max(200).optional(),
      ...page,
    }),
    ({ kind, text, limit, offset }) => {
      const current = engine();
      const { data } = current;
      const has = (...parts: (string | null | undefined)[]): boolean =>
        !text || parts.some((part) => part?.toLowerCase().includes(text.toLowerCase()));
      const today = localDate(now(), current.zone);
      const rows = {
        merchants: () =>
          data.platforms
            .filter((row) => has(row.name))
            .map((row) => ({ id: row.id, name: row.name, website: row.website ?? undefined })),
        items: () =>
          data.items
            .filter((row) => has(row.name, row.company))
            .map((row) => ({
              id: row.id,
              name: row.name,
              brand: row.company ?? undefined,
              categories: row.categoryIds.map((id) => data.categoryPath(id)),
            })),
        documents: () => data.attachments.filter((row) => has(row.file_name, row.tag)).map(documentView),
        accounts: () => data.sources.filter((row) => has(row.name, row.masked_number)).map(accountView),
        budgets: () =>
          data.budgets
            .filter((row) => row.archived_at === null && has(row.name))
            .map((row) => {
              const status = current.budgetStatus(row, today);
              return {
                id: row.id,
                name: row.name,
                limit: toInput(row.amount_minor, row.currency),
                spent: toInput(status.spent, row.currency),
                currency: row.currency,
                category: row.category_id === null ? undefined : data.categoryPath(row.category_id),
                ...status.period,
              };
            }),
        noted_balances: () =>
          data.snapshots
            .filter((row) => has(data.source.get(row.payment_source_id)?.name))
            .map((row) => ({
              account: data.source.get(row.payment_source_id)?.name,
              date: localDate(row.snapshot_date, current.zone),
              balance: toInput(row.balance_minor, row.currency),
              note: row.description ?? undefined,
            })),
        recurring: () =>
          data.recurring
            .filter((row) => has(data.expense.get(row.expense_id)?.title))
            .map((row) => ({
              id: row.id,
              title: data.expense.get(row.expense_id)?.title,
              amount: toInput(row.expected_amount_minor, row.currency),
              currency: row.currency,
              frequency: row.frequency,
              next_due: row.next_due_date,
              status: row.status,
            })),
      }[kind]();
      return { total: rows.length, [kind]: rows.slice(offset, offset + limit) };
    },
  );

  // Importing ----------------------------------------------------------------------------------------------------------------

  add(
    'get_upload_access',
    'write',
    'Access for scripts',
    'A token for sending many files from a script, valid for 12 hours. See get_import_guide for the addresses.',
    z.object({}),
    () => {
      const { token, expiresAt } = context.auth.agents.uploadToken(agent.id);
      const base = `${context.config.origin}/mcp`;
      return {
        base,
        token,
        expires_at: expiresAt,
        largest_file_mb: context.config.maxUploadBytes / 1024 / 1024,
        example: `curl -sS -X PUT -H "Authorization: Bearer ${token}" --data-binary @statement.pdf "${base}/documents?name=statement.pdf&tag=STATEMENT"`,
      };
    },
  );

  add(
    'import_file',
    'write',
    'Import a file',
    'Enters the lines of one document. Each payment is counted once, however many documents show it. For more than a few files, use a script: see get_import_guide.',
    z.object({
      file: fileSchema,
      rows: z.array(rowSchema).max(500),
      more: z.boolean().optional().describe('More lines of this file follow in another call'),
      dry_run: z.boolean().optional().describe('Only say what would happen'),
    }),
    (input) => importer.import(input, agent.name),
  );

  add(
    'get_import_status',
    'read',
    'Import status',
    'Files by state, open lines, and for each account the months without a statement and the first statement that the ledger does not reach.',
    z.object({ account: recordRef.optional() }),
    ({ account }) => {
      const { data, zone } = engine();
      const wanted = account === undefined ? null : names().account(account).id;
      return {
        files: context.imports.counts(),
        open_lines: context.imports.openCount(),
        accounts: data.sources
          .filter((row) => wanted === null || row.id === wanted)
          .flatMap((row) => coverage(context, row, zone) ?? []),
      };
    },
  );

  add(
    'list_import_files',
    'read',
    'Imported files',
    'The files that were read, latest first, with their state and what is wrong with them.',
    z.object({ status: z.enum(keys(FILE_STATUS)).optional(), account: recordRef.optional(), ...page }),
    ({ status, account, limit, offset }) =>
      context.imports
        .files({ status, accountId: account === undefined ? undefined : names().account(account).id }, limit, offset)
        .map(({ id, name, kind, status: state, note, period_from, period_to, document_id }) => ({
          id,
          name,
          kind,
          status: state,
          ...(note && { note }),
          ...(period_from && { from: period_from, to: period_to }),
          original_kept: document_id !== null,
        })),
  );

  add(
    'mark_files',
    'write',
    'Mark files',
    'Skips files that hold no payments, such as a duplicate or an advertisement, or marks those that could not be read, with the reason.',
    z.object({
      files: z
        .array(z.object({ sha256: z.string().regex(/^[0-9a-f]{64}$/), name: z.string().max(500) }))
        .min(1)
        .max(1000),
      kind: z.enum(keys(FILE_KIND)).optional(),
      status: z.enum(['skipped', 'failed', 'new']),
      note: z.string().max(500),
    }),
    ({ files, kind, status, note }) => {
      for (const file of files) {
        const known = context.imports.bySha(file.sha256);
        if (known && ['done', 'partial'].includes(known.status)) fail(`${known.name} was imported. Use undo_import first.`);
      }
      for (const file of files)
        context.imports.setStatus(
          context.imports.remember(file.sha256, { name: file.name, kind: kind ?? null, agent: agent.name }).id,
          status,
          note,
        );
      return { marked: files.length };
    },
  );

  add(
    'list_open_lines',
    'read',
    'Open lines',
    'Lines that wait for a decision or for another file, oldest first.',
    z.object({ file_id: z.string().optional(), ...page }),
    ({ file_id, limit, offset }) => ({
      total: file_id === undefined ? context.imports.openCount() : context.imports.sums(file_id).open,
      lines: context.imports.openRows(file_id ?? null, limit, offset).map((row) => ({
        file_id: row.file_id,
        file: context.imports.file(row.file_id)?.name,
        reason: row.reason,
        line: JSON.parse(row.row) as unknown,
      })),
    }),
  );

  const { key: _key, ...changeable } = rowSchema.shape;
  add(
    'resolve_open_lines',
    'write',
    'Decide open lines',
    'Answers open lines: with a decision, with corrected fields such as type or other_account, or by dropping a line that is no payment.',
    z.object({
      lines: z
        .array(
          z.object({
            file_id: z.string(),
            key: z.string(),
            drop: z.boolean().optional(),
            change: z.object(changeable).partial().optional(),
          }),
        )
        .min(1)
        .max(200),
    }),
    ({ lines }) =>
      importer.resolve(
        null,
        lines.map((line) => ({ file_id: line.file_id, key: line.key, change: line.drop ? 'drop' : defined(line.change ?? {}) })),
      ),
  );

  add(
    'retry_open_lines',
    'write',
    'Retry open lines',
    'Tries every open line again. Call this after importing more files, because many lines wait only for the other statement.',
    z.object({ file_id: z.string().optional() }),
    ({ file_id }) => importer.resolve(file_id ?? null, []),
  );

  add(
    'undo_import',
    'undo',
    'Undo an import',
    'Cancels what only these files brought. Payments that another file or the owner also entered stay. The files can be imported again.',
    z.object({ file_ids: z.array(z.string()).min(1).max(200) }),
    async ({ file_ids }) => {
      const totals = { cancelled: 0, kept: 0 };
      for (const id of file_ids) {
        const { cancelled, kept } = await importer.undo(id);
        totals.cancelled += cancelled;
        totals.kept += kept;
      }
      return totals;
    },
  );

  // Tidying up ---------------------------------------------------------------------------------------------------------------

  add(
    'list_uncategorized',
    'read',
    'Uncategorized groups',
    'Purchases without a category, grouped by merchant or by what their titles have in common, largest group first.',
    z.object({ from: date.optional(), to: date.optional(), limit: page.limit }),
    ({ from, to, limit }) => {
      const current = engine();
      const { data } = current;
      const groups = new Map<string, { merchant: string | null; count: number; total: number; ids: string[]; example: string }>();
      for (const row of find({ from, to, uncategorized: true })) {
        const expense = data.expense.get(row.expense_id ?? '');
        const merchant = data.platform.get(expense?.platform_id ?? '')?.name ?? null;
        const title = expense?.title ?? row.description ?? '';
        const name = merchant ?? readable(title).split(' ').slice(0, 2).join(' ');
        const group = groups.get(name) ?? { merchant, count: 0, total: 0, ids: [], example: row.notes ?? title };
        group.merchant ??= merchant; // A refund does not name it, and the purchase does.
        group.count++;
        group.total += (current.amountIn(row) ?? 0) * (row.type === 'REFUND' ? -1 : 1);
        if (group.ids.length < 3) group.ids.push(row.id);
        groups.set(name, group);
      }
      const sorted = [...groups].sort(([, a], [, b]) => b.count - a.count || b.total - a.total);
      return {
        groups: sorted.length,
        transactions: sorted.reduce((sum, [, group]) => sum + group.count, 0),
        largest: sorted.slice(0, limit).map(([name, group]) => ({
          name,
          ...(group.merchant === null && { no_merchant: true }),
          transactions: group.count,
          total: toInput(group.total, current.currency),
          example: group.example,
          some_ids: group.ids,
        })),
      };
    },
  );

  add(
    'update_transactions',
    'write',
    'Change many transactions',
    'Sets the category, merchant, title or notes of transactions, by ID or for all that a filter finds. The answer says how many changed.',
    z.object({
      ids: z.array(z.string()).max(500).optional(),
      filter: filter.optional().describe('Used when ids is left out. Look at it with search_transactions first.'),
      expected_count: z
        .number()
        .int()
        .optional()
        .describe('With filter: the total that search_transactions gave. Nothing changes if it differs.'),
      set: z.object({
        category: recordRef.optional(),
        merchant: z.string().trim().min(1).max(200).optional().describe('Created if it is new. Only for purchases.'),
        title: z.string().trim().min(1).max(200).optional(),
        notes: z.string().max(2000).optional(),
        necessity: necessity.optional(),
        subscription: z.boolean().optional(),
      }),
    }),
    ({ ids, filter: ask, expected_count, set }) => {
      if (!ids && !ask) fail('Give ids or a filter');
      const rows = ids ? ids.map(event) : find(ask ?? {});
      if (!ids && expected_count === undefined)
        fail(`This filter finds ${rows.length} transactions. Repeat with expected_count: ${rows.length} to change them.`);
      if (expected_count !== undefined && rows.length !== expected_count)
        fail(`This filter finds ${rows.length} transactions, not ${expected_count}. Nothing was changed.`);
      const categoryId = set.category === undefined ? null : names().category(set.category);
      const known = names();
      let changed = 0;
      const refused: string[] = [];
      const platformId =
        set.merchant === undefined
          ? null
          : (known.platformByName(set.merchant)?.id ??
            writer.savePlatform({ id: newId(), name: set.merchant, website: null, description: null }));
      context.sql.write(() => {
        for (const row of rows) {
          const purchase = row.type === 'PURCHASE';
          if (!isLive(row)) {
            refused.push(`${row.id}: cancelled`);
            continue;
          }
          if (categoryId !== null && ['TRANSFER', 'PAYMENT', 'CASHBACK', 'REVERSAL'].includes(row.type)) {
            refused.push(`${row.id}: a ${M.TX_TYPE[row.type].toLowerCase()} has no category of its own`);
            continue;
          }
          writer.describe(row.id, {
            title: set.title ?? null,
            platformId: purchase ? platformId : null,
            description: null,
            notes: set.notes ?? null,
            categoryId,
          });
          if (purchase && row.expense_id !== null && (set.necessity || set.subscription !== undefined))
            writer.classify(row.expense_id, set.necessity ?? null, set.subscription ?? null);
          changed++;
        }
      });
      return { changed, ...(refused.length > 0 && { not_changed: refused.slice(0, 20) }) };
    },
  );

  add(
    'split_purchase',
    'write',
    'Split a purchase',
    'Divides one purchase among several categories. The shares must come to its amount.',
    z.object({
      id: z.string(),
      shares: z
        .array(z.object({ category: recordRef, amount: money }))
        .min(1)
        .max(20),
    }),
    ({ id, shares }) => {
      const { currency } = event(id);
      writer.splitCategories(
        id,
        shares.map((share) => [names().category(share.category), amountOf(share.amount, currency)] as const),
      );
      return detailView(context, engine(), event(id));
    },
  );

  add(
    'add_items',
    'write',
    'Add items',
    'Adds the items of an order to a purchase that has none. With charges and discount they must come to what was paid. Items with categories split the purchase among them.',
    z.object({
      id: z.string(),
      items: z.array(itemSchema).min(1).max(200),
      charges: z.array(chargeSchema).max(20).optional(),
      discount: money.optional(),
    }),
    ({ id, items, charges, discount }) => {
      importer.addItems(id, items, charges ?? [], discount);
      return detailView(context, engine(), event(id));
    },
  );

  add(
    'correct_amount',
    'write',
    'Correct what was paid',
    'Posts the difference as a linked correction. The original stays. For an entry that should not exist, use cancel_transactions.',
    z.object({ id: z.string(), paid: money, reason: z.string().min(1).max(200) }),
    ({ id, paid, reason }) => {
      const row = event(id);
      const correction = writer.correctPayment({
        id: newId(),
        purchaseId: id,
        corrected: amountOf(paid, row.currency),
        reason,
        at: when(row),
      });
      return { correction_id: correction };
    },
  );

  add(
    'link_transactions',
    'write',
    'Link transactions',
    'Says which purchase a refund or cashback belongs to, or relates two transactions in another way.',
    z.object({
      id: z.string().describe('The refund, cashback, fee, tax or other transaction'),
      to: z.string().describe('The purchase or transaction that it belongs to'),
      relation: z.enum(['belongs_to', ...keys(M.LINK_TYPE)]).default('belongs_to'),
    }),
    ({ id, to, relation }) => {
      const row = event(id);
      if (
        relation === 'belongs_to' ||
        ((relation === 'REFUND_OF' || relation === 'CASHBACK_FOR') && ['REFUND', 'CASHBACK'].includes(row.type))
      )
        writer.assign(id, to);
      else writer.link(id, to, relation, null);
      return detailView(context, engine(), event(id));
    },
  );

  add(
    'suggest_matches',
    'read',
    'Suggest matches',
    'Finds transfers that were entered as two payments, refunds without a purchase, and payments that may be there twice.',
    z.object({ from: date.optional(), to: date.optional(), limit: z.number().int().min(1).max(100).default(30) }),
    ({ from, to, limit }) => {
      const current = engine();
      const rows = find({ from, to });
      const day = (row: M.Tx): string => localDate(when(row), current.zone);
      const single = rows.filter((row) => row.entries.length === 1);
      const byAmount = new Map<string, M.Tx[]>();
      for (const row of single) {
        const key = `${row.currency} ${row.entries[0]?.amount_minor}`;
        const list = byAmount.get(key);
        if (list) list.push(row);
        else byAmount.set(key, [row]);
      }
      const show = (row: M.Tx) => transactionView(current, row);
      const transfers: unknown[] = [];
      const twice: unknown[] = [];
      const vague = new Set<M.TxType>(['OTHER', 'WITHDRAWAL', 'DEPOSIT']);
      for (const list of byAmount.values()) {
        if (transfers.length >= limit && twice.length >= limit) break;
        for (const [index, a] of list.entries()) {
          for (let next = index + 1; next < list.length; next++) {
            const b = list[next];
            const [mine, theirs] = [a.entries[0], b?.entries[0]];
            if (!b || !mine || !theirs) continue;
            const apart = Math.abs(daysBetween(day(a), day(b)));
            if (apart > 5) break; // Newest first, so the rest is even further away.
            const sameAccount = mine.payment_source_id === theirs.payment_source_id;
            if (
              !sameAccount &&
              mine.direction !== theirs.direction &&
              vague.has(a.type) &&
              vague.has(b.type) &&
              apart <= 3 &&
              transfers.length < limit
            )
              transfers.push(mine.direction === 'DEBIT' ? { out: show(a), in: show(b) } : { out: show(b), in: show(a) });
            if (sameAccount && mine.direction === theirs.direction && apart <= 1 && twice.length < limit) {
              const files = (row: M.Tx) => context.imports.evidenceOf(row.id).map((e) => e.file_id);
              const together = files(a).some((id) => files(b).includes(id));
              if (!together && alike([current.row(a).title, a.notes ?? ''], [current.row(b).title, b.notes ?? '']) !== false)
                twice.push([show(a), show(b)]);
            }
          }
        }
      }
      const refunds = rows
        .filter(
          (row) => row.type === 'REFUND' && !(current.data.linksFrom.get(row.id) ?? []).some((link) => link.type === 'REFUND_OF'),
        )
        .slice(0, limit)
        .map((row) => {
          const candidates = find({
            type: 'PURCHASE',
            from: addDays(day(row), -120),
            to: day(row),
            account: row.entries[0]?.payment_source_id,
            min_amount: toInput(current.amountIn(row) ?? 0, current.currency),
          })
            .filter(
              (purchase) =>
                alike([row.description ?? '', row.notes ?? ''], [current.row(purchase).title, purchase.notes ?? '']) === true,
            )
            .slice(0, 3);
          return { refund: show(row), purchases: candidates.map(show) };
        });
      return { transfers, refunds_without_purchase: refunds, maybe_twice: twice };
    },
  );

  add(
    'join_transfer',
    'write',
    'Join into a transfer',
    'Makes one transfer, or one card payment, of money that left one own account and arrived in another.',
    z.object({ out_id: z.string(), in_id: z.string() }),
    ({ out_id, in_id }) => {
      const id = writer.joinHalves(out_id, in_id, { at: when(event(out_id)), posted: event(out_id).status === 'POSTED' });
      for (const old of [out_id, in_id]) context.imports.move(old, id);
      return detailView(context, engine(), event(id));
    },
  );

  add(
    'merge_duplicates',
    'undo',
    'Merge duplicates',
    'Two entries for the same payment: keeps one with the documents, links and references of both, and cancels the other.',
    z.object({ keep_id: z.string(), cancel_id: z.string() }),
    ({ keep_id, cancel_id }) => {
      const [keep, gone] = [event(keep_id), event(cancel_id)];
      const side = (row: M.Tx): string =>
        row.entries.map((e) => `${e.payment_source_id} ${e.direction} ${e.amount_minor}`).join();
      if (keep_id === cancel_id) fail('Give two different transactions');
      if (side(keep) !== side(gone))
        fail('These have different accounts, directions or amounts, so they are not the same payment');
      context.sql.write(() => {
        writer.moveLinks(cancel_id, keep_id);
        const { data } = engine();
        const files = [...gone.attachmentIds, ...(data.expense.get(gone.expense_id ?? '')?.attachmentIds ?? [])];
        for (const id of files)
          writer.put(keep.expense_id ? { kind: 'EXPENSE', id: keep.expense_id } : { kind: 'TRANSACTION', id: keep_id }, id);
        writer.cancel(cancel_id, 'The same payment was entered twice');
      });
      context.imports.move(cancel_id, keep_id);
      return detailView(context, engine(), event(keep_id));
    },
  );

  add(
    'cancel_transactions',
    'undo',
    'Cancel transactions',
    'Takes back entries that should not exist. They stay in the history and count nowhere.',
    z.object({ ids: z.array(z.string()).min(1).max(200), reason: z.string().min(1).max(200) }),
    ({ ids, reason }) => {
      context.sql.write(() => {
        for (const id of ids) {
          event(id);
          writer.cancel(id, reason);
        }
      });
      return { cancelled: ids.length };
    },
  );

  // Records --------------------------------------------------------------------------------------------------------------------

  add(
    'save_account',
    'write',
    'Save an account',
    'Creates or changes a bank account, card, wallet, cash or investment account. Give id to change one; what is left out stays.',
    z.object({
      id: z.string().optional(),
      name: z.string().trim().min(1).max(100).optional(),
      type: z.enum(keys(M.SOURCE_TYPE)).optional(),
      currency: z.string().length(3).optional().describe('The reporting currency when left out'),
      last_digits: z
        .string()
        .regex(/^\d{2,4}$/)
        .optional()
        .describe('Never the full number'),
      institution: z.string().max(100).optional(),
      opening_balance: balance.optional().describe('Leave it out when statements follow: it comes from the oldest one'),
      credit_limit: money.optional(),
      statement_day: z.number().int().min(1).max(31).optional(),
      due_day: z.number().int().min(1).max(31).optional(),
      status: z.enum(keys(M.SOURCE_STATUS)).optional(),
    }),
    (input) => {
      const current = engine();
      const before =
        input.id === undefined ? undefined : (current.data.source.get(input.id) ?? fail(`There is no account ${input.id}`));
      const type = input.type ?? before?.type ?? fail('Give the type of the account');
      const currency = input.currency?.toUpperCase() ?? before?.currency ?? current.currency;
      const id = writer.saveSource({
        id: before?.id ?? newId(),
        name: input.name ?? before?.name ?? fail('Give the account a name'),
        type,
        currency,
        openingBalance:
          input.opening_balance === undefined
            ? (before?.opening_balance_minor ?? 0)
            : amountOf(input.opening_balance, currency, { allowZero: true, allowNegative: true }),
        institution: input.institution ?? before?.institution_name ?? null,
        lastFour: input.last_digits ?? before?.masked_number ?? null,
        creditLimit:
          input.credit_limit === undefined ? (before?.credit_limit_minor ?? null) : amountOf(input.credit_limit, currency),
        billDay: input.statement_day ?? before?.bill_date ?? null,
        dueDay: input.due_day ?? before?.bill_payment_due_date ?? null,
        description: before?.description ?? null,
        status: input.status ?? before?.status ?? 'ACTIVE',
      });
      return accountView(engine().data.source.get(id) ?? fail('The account was not saved'));
    },
  );

  add(
    'save_category',
    'write',
    'Save a category',
    'Creates a category, or renames or moves one.',
    z.object({
      id: z.string().optional(),
      name: z.string().trim().min(1).max(100),
      parent: recordRef.optional(),
      type: z.enum(keys(M.CATEGORY_TYPE)).default('EXPENSE'),
    }),
    ({ id, name, parent, type }) => {
      const before = id === undefined ? undefined : (engine().data.category.get(id) ?? fail(`There is no category ${id}`));
      const parentId = parent === undefined ? (before?.parent_id ?? null) : names().category(parent);
      const same = engine().data.categories.find(
        (row) =>
          row.id !== id &&
          row.archived_at === null &&
          row.parent_id === parentId &&
          row.name.toLowerCase() === name.toLowerCase(),
      );
      if (same) return { id: same.id, path: engine().data.categoryPath(same.id), note: 'It was there already' };
      const saved = writer.saveCategory({
        id: before?.id ?? newId(),
        name,
        type: before?.type ?? type,
        parentId,
        description: before?.description ?? null,
      });
      return { id: saved, path: engine().data.categoryPath(saved) };
    },
  );

  add(
    'save_merchant',
    'write',
    'Save a merchant',
    'Creates a merchant or changes one. known_as teaches the words by which statements call it, such as "grofers" for Blinkit.',
    z.object({
      id: z.string().optional(),
      name: z.string().trim().min(1).max(200),
      website: z.string().max(300).optional(),
      known_as: z.array(z.string().trim().min(4).max(40)).max(20).optional(),
    }),
    ({ id, name, website, known_as }) => {
      const before =
        id === undefined
          ? engine().data.platform.get(names().platformByName(name)?.id ?? '')
          : (engine().data.platform.get(id) ?? fail(`There is no merchant ${id}`));
      const saved =
        before && before.name === name && website === undefined
          ? before.id
          : writer.savePlatform({
              id: before?.id ?? newId(),
              name,
              website: website ?? before?.website ?? null,
              description: before?.description ?? null,
            });
      for (const word of known_as ?? []) context.imports.addAlias(word.toLowerCase(), saved);
      importer.forgetNames();
      return { id: saved, name };
    },
  );

  add(
    'save_payment_method',
    'write',
    'Save a payment method',
    'Creates a way of paying, such as "PhonePe UPI", or renames one.',
    z.object({ id: z.string().optional(), name: z.string().trim().min(1).max(100), type: z.enum(keys(M.METHOD_TYPE)) }),
    ({ id, name, type }) => ({
      id: writer.saveMethod({
        id: id ?? engine().data.methods.find((row) => row.name.toLowerCase() === name.toLowerCase())?.id ?? newId(),
        name,
        type,
      }),
      name,
    }),
  );

  add(
    'save_budget',
    'write',
    'Save a budget',
    'A limit for spending in a period, on everything or on one category.',
    z.object({
      id: z.string().optional(),
      name: z.string().trim().min(1).max(100),
      amount: money,
      category: recordRef.optional(),
      period: z.enum(keys(M.BUDGET_PERIOD)).default('MONTHLY'),
      from: date,
      to: date.optional(),
      active: z.boolean().default(true),
    }),
    (input) => {
      const current = engine();
      const id = writer.saveBudget({
        id: input.id ?? newId(),
        name: input.name,
        amount: amountOf(input.amount, current.currency),
        currency: current.currency,
        categoryId: input.category === undefined ? null : names().category(input.category),
        timeZone: current.zone,
        period: input.period,
        startDate: input.from,
        endDate: input.to ?? null,
        isActive: input.active,
      });
      return { id };
    },
  );

  add(
    'save_recurring',
    'write',
    'Save a recurring payment',
    'A schedule for rent, subscriptions and the like, made from a purchase that repeats. It enters nothing by itself.',
    z.object({
      transaction_id: z.string().describe('The latest purchase of this kind'),
      frequency: z.enum(keys(M.FREQUENCY)),
      every_days: z.number().int().positive().optional().describe('For CUSTOM'),
      next_due: date.optional(),
      reminder_days: z.number().int().min(0).max(60).optional(),
    }),
    ({ transaction_id, frequency, every_days, next_due, reminder_days }) => {
      const row = event(transaction_id);
      const expense = row.type === 'PURCHASE' ? engine().data.expense.get(row.expense_id ?? '') : undefined;
      if (!expense) fail('Give a purchase');
      const id = newId();
      writer.saveRecurring({
        id,
        expenseId: expense.id,
        amount: row.amount_minor,
        currency: row.currency,
        frequency,
        customDays: every_days ?? null,
        startDate: expense.date,
        endDate: null,
        nextDueDate: next_due ?? nextDue(expense.date, frequency, every_days ?? null),
        sourceId: row.entries[0]?.payment_source_id ?? null,
        autoRenewal: null,
        status: 'ACTIVE',
        reminderDays: reminder_days ?? null,
      });
      return { id };
    },
  );

  add(
    'record_balance',
    'write',
    'Record a balance',
    'Notes the balance that a bank or app shows on a day, and says how far the ledger is from it. It moves no money.',
    z.object({ account: recordRef, date, balance }),
    ({ account, date: day, balance: seen }) => {
      const source = names().account(account);
      const current = engine();
      const observed = amountOf(seen, source.currency, { allowZero: true, allowNegative: true });
      const at = instantFor(day, current.zone);
      writer.addSnapshot({ id: newId(), sourceId: source.id, balance: observed, at, note: `Recorded by ${agent.name}` });
      const known = engine().data.source.get(source.id);
      const ledger = known ? engine().balanceAt(known, at) : 0;
      return { ledger: toInput(ledger, source.currency), difference: toInput(observed - ledger, source.currency) };
    },
  );

  add(
    'archive_record',
    'undo',
    'Archive a record',
    'Hides a record from lists and choices, or brings it back. Totals stay the same.',
    z.object({
      kind: z.enum(['account', 'payment_method', 'category', 'merchant', 'item', 'budget', 'expense']),
      id: z.string(),
      archived: z.boolean().default(true),
    }),
    ({ kind, id, archived }) => {
      const table = {
        account: 'payment_source',
        payment_method: 'payment_method',
        category: 'category',
        merchant: 'platform',
        item: 'item',
        budget: 'budget',
        expense: 'expense',
      } as const;
      writer.setArchived(table[kind], id, archived);
      return { id, archived };
    },
  );

  // Documents --------------------------------------------------------------------------------------------------------------------

  add(
    'add_text_document',
    'write',
    'Add a text document',
    'Stores text as a document, such as the body of an e-mail, and puts it with a record. For files, use get_upload_access.',
    z.object({
      name: z.string().trim().min(1).max(120).describe('With its ending, such as "Order 402-1.eml"'),
      text: z.string().min(1).max(200_000),
      tag: documentTag.optional(),
      with: owner.optional(),
    }),
    async ({ name, text, tag, with: record }) => documentView(await documents.addText(name, text, tag ?? null, record ?? null)),
  );

  add(
    'tag_documents',
    'write',
    'Tag documents',
    'Says what documents are: a photo of the product, bill, invoice, product page and so on.',
    z.object({ ids: z.array(z.string()).min(1).max(500), tag: documentTag }),
    ({ ids, tag }) => {
      context.sql.write(() => {
        for (const id of ids) writer.tagAttachment(id, tag);
      });
      return { tagged: ids.length };
    },
  );

  add(
    'attach_documents',
    'write',
    'Attach documents',
    'Puts stored documents with a transaction, an item or an account.',
    z.object({ ids: z.array(z.string()).min(1).max(100), to: owner }),
    ({ ids, to }) => {
      const target = documents.owner(to);
      context.sql.write(() => {
        for (const id of ids) writer.put(target, id);
      });
      return { attached: ids.length };
    },
  );

  return server;
}

const defined = <T extends object>(row: T): Partial<T> =>
  Object.fromEntries(Object.entries(row).filter(([, value]) => value !== undefined)) as Partial<T>;

function fail(message: string): never {
  throw new LedgerError(message);
}
