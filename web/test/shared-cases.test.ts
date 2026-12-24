import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import type * as M from '../src/db/model.js';
import { type ItemDraft, LedgerError } from '../src/ledger/core.js';
import { CATEGORY } from '../src/ledger/seed.js';
import { newId } from '../src/ledger/writer.js';
import { allocate, formatMoney, lineTotal, parseMoney, type Share, type SignStyle } from '../src/money.js';
import { NO_FILTER, type Quick } from '../src/reporting/engine.js';
import { monthOf, startOfDay } from '../src/time.js';
import { Fixture } from './fixture.js';

type CategoryKey = keyof typeof CATEGORY;
interface Step {
  do: string;
  as?: string;
  of?: string;
  on?: string;
  from?: string;
  to?: string | number;
  card?: string;
  amount?: number;
  at?: string;
  category?: CategoryKey;
  split?: [CategoryKey, number][];
  shares?: [CategoryKey, number][];
  items?: number[];
  for?: string;
  currency?: string;
  billed?: number;
  sent?: number;
  received?: number;
  fee?: number;
  via?: M.MethodType;
  necessity?: M.Necessity;
  subscription?: boolean;
  pending?: boolean;
  type?: M.TxType;
  direction?: M.Direction;
  start?: string;
  refused?: string;
}
interface Expected {
  balances?: Record<string, number>;
  netCost?: Record<string, number>;
  months?: Record<string, Record<string, number>>;
  shares?: Record<string, Record<string, number>>;
  budgets?: [string, string, number][];
  activity?: Record<string, number>;
  filters?: [string, { quick?: Quick; accounts?: string[]; methods?: string[]; categories?: CategoryKey[] }, number][];
}
interface Cases {
  zone: string;
  money: {
    format: [number, string, SignStyle, string][];
    parse: [string, string, number | null][];
    lineTotal: [number, number, number | null, number][];
    allocate: [number, Share[], Share[]][];
  };
  scenarios: {
    name: string;
    accounts: Record<string, [M.SourceType, string, number]>;
    steps: Step[];
    expect: Expected;
    then?: Step[];
    finally?: Expected;
  }[];
}

const cases = JSON.parse(readFileSync(join(import.meta.dirname, '../../shared/ledger-cases.json'), 'utf8')) as Cases;

describe('shared money rules', () => {
  it.each(cases.money.format)('formats %i %s (%s) as %s', (minor, currency, sign, text) =>
    expect(formatMoney(minor, currency, sign)).toBe(text),
  );
  it.each(cases.money.parse)('parses "%s" %s', (text, currency, minor) => {
    const parsed = parseMoney(text, currency);
    expect(parsed.ok ? parsed.minor : null).toBe(minor);
  });
  it.each(cases.money.lineTotal)('%d × %i − %s = %i', (quantity, price, discount, total) =>
    expect(lineTotal(quantity, price, discount)).toBe(total),
  );
  it.each(cases.money.allocate)('allocates %i', (total, weights, shares) => expect(allocate(total, weights)).toEqual(shares));
});

class Runner extends Fixture {
  readonly ids = new Map<string, string>();
  private readonly methods = new Map<string, string>();

  id(name: string | undefined): string {
    return this.ids.get(name ?? '') ?? expect.fail(`Unknown name ${name}`);
  }

  private create(step: Step): string {
    const id = newId();
    this.ids.set(step.as ?? expect.fail('A step needs a name'), id);
    return id;
  }

  private instant(local: string): string {
    const [date = '', time = '00:00'] = local.split('T');
    const [hours = 0, minutes = 0] = time.split(':').map(Number);
    return new Date(Date.parse(startOfDay(date, cases.zone)) + (hours * 60 + minutes) * 60_000).toISOString();
  }

  private method(type: M.MethodType): string {
    const id = this.methods.get(type) ?? this.writer.saveMethod({ id: newId(), name: type, type });
    this.methods.set(type, id);
    return id;
  }

  run(step: Step): void {
    if (step.refused === undefined) {
      this.apply(step);
      return;
    }
    expect(() => this.apply(step)).toThrow(LedgerError);
    expect(() => this.apply(step)).toThrow(step.refused);
  }

  private apply(step: Step): void {
    const w = this.writer;
    const at = step.at === undefined ? '' : this.instant(step.at);
    const posting = { at, posted: step.pending !== true };
    const amount = step.amount ?? 0;
    const common = { amount, posting, description: null };
    const share = ([key, minor]: [CategoryKey, number]): Share => [CATEGORY[key], minor];
    switch (step.do) {
      case 'purchase': {
        const classification = {
          frequency: 'ONE_TIME',
          predictability: 'PLANNED',
          necessity: step.necessity ?? 'IMPORTANT',
        } as const;
        const item = (id: string): ItemDraft => ({
          id,
          name: 'Item',
          company: null,
          category: 'PHYSICAL',
          catalogCategoryIds: [CATEGORY.ELECTRONICS],
          classification,
          weight: null,
          weightUnit: null,
          size: null,
          sizeUnit: null,
          description: null,
          validUntil: null,
          attachments: [],
        });
        const split = step.split?.map(share) ?? null;
        w.postPurchase({
          expenseId: newId(),
          transactionId: this.create(step),
          title: step.as ?? '',
          date: step.at?.slice(0, 10) ?? '',
          amount,
          currency: step.currency ?? 'INR',
          posting,
          sourceId: this.id(step.on),
          methodId: step.via ? this.method(step.via) : null,
          billed: step.billed ?? null,
          platformId: null,
          newPlatform: null,
          description: null,
          categoryIds: split?.map(([id]) => id) ?? (step.category ? [CATEGORY[step.category]] : []),
          split,
          classification,
          isSubscription: step.subscription ?? null,
          attachments: [],
          lines: (step.items ?? []).map((unitPrice) => {
            const id = newId();
            return { itemId: id, newItem: item(id), quantity: 1, unitPrice, discount: null, notes: null };
          }),
        });
        return;
      }
      case 'cashback':
        w.recordCashback({
          ...common,
          id: this.create(step),
          sourceId: this.id(step.on),
          purchaseId: step.for ? this.id(step.for) : null,
        });
        return;
      case 'reverse':
        w.reverseCashback({ ...common, id: this.create(step), cashbackId: this.id(step.of), sourceId: null });
        return;
      case 'refund':
        w.recordRefund({ ...common, id: this.create(step), purchaseId: this.id(step.of), sourceId: this.id(step.on) });
        return;
      case 'correct':
        w.correctPayment({ id: this.create(step), purchaseId: this.id(step.of), corrected: Number(step.to), reason: 'Test', at });
        return;
      case 'split':
        w.splitCategories(this.id(step.of), (step.shares ?? []).map(share));
        return;
      case 'transfer':
        w.transfer({
          id: this.create(step),
          fromId: this.id(step.from),
          toId: this.id(String(step.to)),
          sent: step.sent ?? 0,
          received: step.received ?? 0,
          posting,
          methodId: null,
          description: null,
          fee: step.fee ?? null,
        });
        return;
      case 'pay':
        w.payCreditCard({
          ...common,
          id: this.create(step),
          bankId: this.id(step.from),
          cardId: this.id(step.card),
          methodId: null,
        });
        return;
      case 'standalone':
        w.recordStandalone({
          ...common,
          id: this.create(step),
          type: step.type ?? 'OTHER',
          sourceId: this.id(step.on),
          direction: step.direction ?? 'DEBIT',
          methodId: null,
          categoryId: null,
          notes: null,
        });
        return;
      case 'equivalent':
        w.saveEquivalent(this.id(step.of), step.currency ?? '', amount);
        return;
      case 'post':
        w.markPosted(this.id(step.of), at);
        return;
      case 'archive':
        w.setArchived('expense', this.expenseOf(step.of), true);
        return;
      case 'budget':
        w.saveBudget({
          id: this.create(step),
          name: step.as ?? '',
          amount,
          currency: step.currency ?? 'INR',
          categoryId: step.category ? CATEGORY[step.category] : null,
          timeZone: cases.zone,
          period: 'MONTHLY',
          startDate: step.start ?? '',
          endDate: null,
          isActive: true,
        });
        return;
      default:
        expect.fail(`Unknown step ${step.do}`);
    }
  }

  private expenseOf(name: string | undefined): string {
    return this.engine().data.event.get(this.id(name))?.expense_id ?? expect.fail('No expense');
  }

  check(expected: Expected): void {
    const engine = this.engine();
    const month = (text: string) => monthOf(`${text}-01`);
    for (const [name, balance] of Object.entries(expected.balances ?? {})) {
      expect(engine.data.source.get(this.id(name))?.balance, `balance of ${name}`).toBe(balance);
    }
    for (const [name, cost] of Object.entries(expected.netCost ?? {})) {
      expect(engine.expenseSummary(this.expenseOf(name))?.netCost, `net cost of ${name}`).toBe(cost);
    }
    for (const [text, total] of Object.entries(expected.months ?? {}))
      expect(engine.total(month(text)), text).toMatchObject(total);
    for (const [text, count] of Object.entries(expected.activity ?? {}))
      expect(engine.activity(month(text)), text).toHaveLength(count);
    for (const [name, shares] of Object.entries(expected.shares ?? {})) {
      const rows = engine.data.event.get(this.id(name))?.allocations ?? [];
      expect(Object.fromEntries(rows.map((row) => [row.category_id, row.amount_minor])), `shares of ${name}`).toEqual(
        Object.fromEntries(Object.entries(shares).map(([key, minor]) => [CATEGORY[key as CategoryKey], minor])),
      );
    }
    for (const [name, date, spent] of expected.budgets ?? []) {
      const budget = engine.data.budgets.find((row) => row.id === this.id(name)) ?? expect.fail('No budget');
      expect(engine.budgetStatus(budget, date).spent, `budget ${name}`).toBe(spent);
    }
    for (const [text, filter, net] of expected.filters ?? []) {
      const total = engine.total(month(text), {
        quick: filter.quick ?? NO_FILTER.quick,
        accounts: new Set(filter.accounts?.map((name) => this.id(name))),
        methods: new Set(filter.methods?.map((type) => this.method(type as M.MethodType))),
        categories: new Set(filter.categories?.map((key) => CATEGORY[key])),
      });
      expect(total.net, `${text} ${JSON.stringify(filter)}`).toBe(net);
    }
  }
}

describe('shared ledger scenarios', () => {
  it.each(cases.scenarios)('$name', (scenario) => {
    const runner = new Runner(cases.zone);
    for (const [name, [type, currency, opening]] of Object.entries(scenario.accounts))
      runner.ids.set(name, runner.account(name, type, currency, opening));
    for (const step of scenario.steps) runner.run(step);
    runner.check(scenario.expect);
    for (const step of scenario.then ?? []) runner.run(step);
    if (scenario.finally) runner.check(scenario.finally);
  });
});
