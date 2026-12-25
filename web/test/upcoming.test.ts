import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { Report } from '../src/agent/importer.js';
import { Engine } from '../src/reporting/engine.js';
import { type Due, upcoming } from '../src/reporting/upcoming.js';
import { addDays, addMonths, localDate, now } from '../src/time.js';
import { type Call, connect, mcp } from './agent.js';
import { TestServer } from './server.js';

describe('what is due', () => {
  let server: TestServer;
  let call: Call;
  let files = 0;

  beforeEach(async () => {
    server = await TestServer.start();
    ({ call } = await mcp(server, (await connect(server, await server.signedIn())).tokens.access_token));
    await call('save_account', { name: 'Bank', type: 'BANK_ACCOUNT', last_digits: '1111', opening_balance: '900000' });
    await call('save_account', { name: 'Old bank', type: 'BANK_ACCOUNT', last_digits: '3333', opening_balance: '9000' });
  });
  afterEach(() => server.stop());

  const enter = async (rows: Record<string, unknown>[], account = 'Bank') => {
    const report = await call<Report>('import_file', {
      file: { name: `${++files}.csv`, kind: 'other', account },
      rows: rows.map((row, index) => ({ key: `${index + 1}`, type: 'purchase', ...row })),
    });
    expect(report.open).toEqual([]);
  };
  const bills = (dates: string[], amounts: (string | number)[], more: Record<string, unknown>) =>
    dates.map((date, index) => ({ date, amount: `${amounts[index % amounts.length]}`, ...more }));
  const at = (today: string) => {
    const { data } = server.context.engine();
    return upcoming(new Engine(data), today);
  };
  const short = (row: Due) => [row.title, row.due, row.state, row.expected / 100];

  /** Fixed days in 2026, so every due day below can be checked on a calendar. */
  const household = async () => {
    await enter([
      ...bills(['2026-08-10', '2026-09-07', '2026-10-05', '2026-11-02'], [349], {
        text: 'JIO PREPAID RECHARGE',
        merchant: 'Jio',
        title: 'Mobile recharge',
      }),
      ...bills(['2026-07-18', '2026-08-19', '2026-09-17', '2026-10-18', '2026-11-18'], [2140, 2610, 1890, 1320, 980], {
        text: 'TORRENT POWER',
        merchant: 'Torrent Power',
        category: 'Bills & utilities',
      }),
      ...bills(['2026-06-21', '2026-08-22', '2026-10-21'], [610, 655, 590], { text: 'GUJARAT GAS LTD', merchant: 'Gujarat Gas' }),
      ...bills(['2024-12-20', '2025-12-19'], [11800, 12450], { text: 'HDFC ERGO', title: 'Car insurance' }),
      ...bills(['2026-09-15', '2026-10-15', '2026-11-15'], ['943.82'], { text: 'AIRTEL', merchant: 'Airtel' }),
      ...bills(['2026-09-20', '2026-10-18', '2026-11-15'], [299], { text: 'AIRTEL', merchant: 'Airtel', time: '18:00' }),
      // Eating out once a month is a habit and no bill. The price differs each time.
      ...bills(['2026-08-01', '2026-09-01', '2026-10-01', '2026-11-01'], [840, 1290, 610, 1530], {
        text: 'BARBEQUE',
        merchant: 'Barbeque',
      }),
      { date: '2026-11-28', amount: '120', text: 'TEA' },
    ]);
  };

  it('finds a recharge, electricity, gas, insurance and two bills of one company', async () => {
    await household();
    const { dues, stopped } = at('2026-11-27');
    expect(dues.map(short)).toEqual([
      ['Mobile recharge', '2026-11-30', 'upcoming', 349],
      ['Airtel', '2026-12-13', 'upcoming', 299],
      ['Airtel', '2026-12-15', 'upcoming', 943.82],
      ['Torrent Power', '2026-12-18', 'upcoming', 1890], // The middle one of 980, 1320, 1890, 2140 and 2610.
      ['Car insurance', '2026-12-19', 'upcoming', 12450],
      ['Gujarat Gas', '2026-12-21', 'upcoming', 610],
    ]);
    expect(dues.find((row) => row.title === 'Mobile recharge')?.rhythm).toEqual({ frequency: 'CUSTOM', days: 28 });
    expect(dues.find((row) => row.title === 'Torrent Power')).toMatchObject({ between: [98000, 261000], payments: 5 });
    expect(stopped).toEqual([]);
  });

  it('tells a bill that is open from one whose statement is missing', async () => {
    await household();
    await enter(bills(['2026-08-03', '2026-09-03', '2026-10-03'], [499], { text: 'DTH RECHARGE', title: 'DTH' }), 'Old bank');
    // The bank is known until 28 November, and the old bank until 3 October.
    await enter([{ date: '2026-12-04', amount: '90', text: 'TEA' }]);
    const { dues } = at('2026-12-05');
    expect(dues.slice(0, 2).map(short)).toEqual([
      ['DTH', '2026-11-03', 'unknown', 499],
      ['Mobile recharge', '2026-11-30', 'overdue', 349],
    ]);
    // Long after, it was given up and is not due any more.
    await enter([{ date: '2027-03-04', amount: '90', text: 'TEA' }]);
    const later = at('2027-03-05');
    expect(later.dues.map((row) => row.title)).not.toContain('Mobile recharge');
    expect(later.stopped.map((row) => row.title)).toContain('Mobile recharge');
  });

  it('moves a schedule on when the payment comes in a statement', async () => {
    await enter(
      bills(['2026-09-15', '2026-10-15', '2026-11-15'], [649], { text: 'NETFLIX', merchant: 'Netflix', subscription: true }),
    );
    const { transactions } = await call<{ transactions: { id: string }[] }>('search_transactions', { merchant: 'Netflix' });
    await call('save_recurring', { transaction_id: transactions[0]?.id, frequency: 'MONTHLY' });
    expect(at('2026-12-10').dues.map(short)).toEqual([['Netflix', '2026-12-15', 'upcoming', 649]]);
    const next = async () =>
      (await call<{ recurring: { next_due: string }[] }>('list_records', { kind: 'recurring' })).recurring[0]?.next_due;
    expect(await next()).toBe('2026-12-15');
    await enter(bills(['2026-12-16'], [649], { text: 'NETFLIX', merchant: 'Netflix' }));
    expect(await next()).toBe('2027-01-15'); // Saved, so the phone does not remind of a bill that is paid.
    await enter(bills(['2026-12-17'], [120], { text: 'TEA' }));
    expect(await next()).toBe('2027-01-15');
  });

  it('knows what is left of a card bill', async () => {
    await call('save_account', {
      name: 'Card',
      type: 'CREDIT_CARD',
      last_digits: '2222',
      statement_day: 12,
      due_day: 2,
      opening_balance: '0',
    });
    await enter(
      [
        { date: '2026-11-05', amount: '4000', text: 'CROMA' },
        { date: '2026-11-20', amount: '700', text: 'SWIGGY' }, // On the next statement.
      ],
      'Card',
    );
    expect(at('2026-11-25').cards).toMatchObject([{ due: '2026-12-02', left: 400000, statement: '2026-11-12' }]);
    const pay = (amount: string, date: string) =>
      Promise.all([
        call('import_file', {
          file: { name: `out ${date}`, kind: 'other', account: 'Bank' },
          rows: [{ key: '1', type: 'card_payment', other_account: 'Card', date, amount, text: 'CARD BILL' }],
        }),
      ]).then(() =>
        call('import_file', {
          file: { name: `in ${date}`, kind: 'other', account: 'Card' },
          rows: [{ key: '1', type: 'card_payment', other_account: 'Bank', date, amount, text: 'PAYMENT RECEIVED' }],
        }),
      );
    await pay('1500', '2026-11-26');
    expect(at('2026-11-27').cards).toMatchObject([{ left: 250000 }]);
    await pay('2500', '2026-11-28');
    expect(at('2026-11-29').cards).toEqual([]);
  });

  it('answers an agent, and a found bill becomes a schedule', async () => {
    const today = localDate(now(), server.context.engine().zone);
    const back = (days: number) => addDays(today, -days);
    const month = (count: number) => addMonths(addDays(today, 4), -count);
    await enter([
      ...bills([back(87), back(59), back(31)], [349], {
        text: 'JIO PREPAID RECHARGE',
        merchant: 'Jio',
        title: 'Mobile recharge',
      }),
      ...bills([month(4), month(3), month(2), month(1)], [2140, 2610, 1890, 1320], {
        text: 'TORRENT POWER',
        merchant: 'Torrent Power',
      }),
      { date: back(1), amount: '120', text: 'TEA' },
      { date: back(1), amount: '655', text: 'GAS BILL', title: 'Gas bill', expected: true },
    ]);
    const answer = await call('get_upcoming', { days: 10 });
    expect(answer).toMatchObject({
      expected_in_all: '2239',
      overdue: [
        { title: 'Mobile recharge', in_days: -3, expected: '349', repeats: 'Every 28 days', known_from: 'earlier payments' },
      ],
      coming: [{ title: 'Torrent Power', in_days: 4, expected: '1890', usually_between: ['1320', '2610'], account: 'Bank' }],
      entered_as_pending: [{ title: 'Gas bill', amount: '655', status: 'PENDING' }],
    });

    const { overdue } = await call<{ overdue: { last_paid: { id: string } }[] }>('get_upcoming');
    await call('save_recurring', { transaction_id: overdue[0]?.last_paid.id, frequency: 'CUSTOM', every_days: 28 });
    expect(await call('get_upcoming', { days: 10 })).toMatchObject({
      overdue: [{ title: 'Mobile recharge', in_days: -3, known_from: 'schedule' }],
      coming: [{ title: 'Torrent Power', known_from: 'earlier payments' }],
    });
    expect((await call<{ total: number }>('list_records', { kind: 'recurring' })).total).toBe(1);
  });
});
