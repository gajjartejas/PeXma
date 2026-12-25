import type { TestServer } from './server.js';

/**
 * Every MCP tool, called in an order in which each finds what it needs. The tests run this against the real server, and the
 * API description shows the same calls and answers as its examples. All of it is made up.
 */

type Json = Record<string, unknown>;
export interface Step {
  readonly tool: string;
  /** Not shown in the API description: it only prepares something. */
  readonly quiet?: true;
  readonly args: (ids: Ids) => Json;
  /** What the answer must hold. */
  readonly expect: unknown;
  /** IDs that later steps need. */
  readonly keep?: (answer: never) => Record<string, string | undefined>;
  /** A call that must be refused, and the words of the refusal. */
  readonly refuse?: readonly [args: (ids: Ids) => Json, words: string];
}
export type Ids = Record<string, string>;

/** The day on which all of it happens, so that what is due comes out the same every time. */
export const TODAY = '2026-11-27T06:30:00.000Z';
const NOVEMBER = { from: '2026-11-01', to: '2026-11-30' };
const SHA = { bank: 'a'.repeat(64), advert: 'b'.repeat(64), card: 'c'.repeat(64) };
const wrongId = () => ({ id: 'unknown' });

export const STEPS: readonly Step[] = [
  {
    tool: 'save_account',
    args: () => ({ name: 'HDFC Bank', type: 'BANK_ACCOUNT', last_digits: '1111', opening_balance: '50000' }),
    expect: { name: 'HDFC Bank', type: 'BANK_ACCOUNT', last_digits: '1111', balance: '50000' },
    keep: (answer: { id: string }) => ({ bank: answer.id }),
    refuse: [() => ({ name: 'Card', type: 'CREDIT_CARD' }), 'final four card digits'],
  },
  {
    tool: 'save_account',
    quiet: true,
    args: () => ({ name: 'ICICI Card', type: 'CREDIT_CARD', last_digits: '4002', statement_day: 12, due_day: 2 }),
    expect: { amount_owed: '0', statement_day: 12, due_day: 2 },
  },
  {
    tool: 'save_payment_method',
    args: () => ({ name: 'PhonePe UPI', type: 'UPI' }),
    expect: { name: 'PhonePe UPI' },
    refuse: [() => ({ name: 'X', type: 'MAGIC' }), 'Invalid arguments for tool save_payment_method'],
  },
  {
    tool: 'save_category',
    args: () => ({ name: 'Skin care', parent: 'Health' }),
    expect: { path: 'Health › Skin care' },
    refuse: [() => ({ name: 'Rings', parent: 'Jewels' }), 'There is no category "Jewels"'],
  },
  {
    tool: 'save_merchant',
    args: () => ({ name: 'Blinkit', website: 'https://blinkit.com', known_as: ['grofers'] }),
    expect: { name: 'Blinkit' },
    keep: (answer: { id: string }) => ({ blinkit: answer.id }),
    refuse: [() => ({ id: 'unknown', name: 'Shop' }), 'There is no merchant unknown'],
  },
  { tool: 'get_import_guide', args: () => ({}), expect: 'text:# Importing documents' },
  {
    tool: 'get_upload_access',
    args: () => ({}),
    expect: { largest_file_mb: 100 },
    keep: (answer: { token: string }) => ({ upload: answer.token }),
  },
  {
    tool: 'import_file',
    args: () => ({
      file: {
        sha256: SHA.bank,
        name: 'hdfc-2026-11.pdf',
        kind: 'bank_statement',
        account: '1111',
        period: NOVEMBER,
        opening_balance: '50000',
        closing_balance: '40650',
      },
      rows: [
        { key: 'p1-1', type: 'purchase', date: '2026-11-03', amount: '450', text: 'UPI-GROFERS INDIA', category: 'Groceries' },
        { key: 'p1-2', type: 'purchase', date: '2026-11-05', amount: '1000', text: 'UPI-CROMA', merchant: 'Croma' },
        { key: 'p1-3', type: 'refund', date: '2026-11-09', amount: '100', text: 'CROMA REFUND' },
        { key: 'p1-4', type: 'transfer', direction: 'out', date: '2026-11-12', amount: '5000', text: 'NEFT RAHUL' },
        { key: 'p1-5', type: 'other', direction: 'out', date: '2026-11-15', amount: '3000', text: 'BILLDESK 4002' },
      ],
    }),
    // The transfer waits for the other account's statement, so the balance is off by exactly that.
    expect: { status: 'partial', saved: 4, open: [{ key: 'p1-4' }] },
    keep: (answer: { file_id: string }) => ({ file: answer.file_id }),
    refuse: [
      () => ({
        file: { name: 'x.csv', kind: 'other', account: '1111' },
        rows: ['1', '2'].map(() => ({ key: 'same', type: 'purchase', date: '2026-11-01', amount: '1' })),
      }),
      'Two lines have the same key',
    ],
  },
  {
    tool: 'import_file',
    quiet: true,
    args: () => ({
      file: { sha256: SHA.card, name: 'icici-2026-11.csv', kind: 'other', account: '4002' },
      rows: [
        { key: '1', type: 'other', direction: 'in', date: '2026-11-16', amount: '3000', text: 'PAYMENT RECEIVED' },
        {
          key: '2',
          type: 'purchase',
          date: '2026-09-15',
          amount: '649',
          text: 'NETFLIX',
          merchant: 'Netflix',
          subscription: true,
        },
        {
          key: '3',
          type: 'purchase',
          date: '2026-10-15',
          amount: '649',
          text: 'NETFLIX',
          merchant: 'Netflix',
          subscription: true,
        },
        {
          key: '4',
          type: 'purchase',
          date: '2026-11-15',
          amount: '649',
          text: 'NETFLIX',
          merchant: 'Netflix',
          subscription: true,
        },
        { key: '5', type: 'purchase', date: '2026-11-20', amount: '400', text: 'ZOMATO', merchant: 'Zomato' },
      ],
    }),
    expect: { status: 'done', saved: 5 },
    keep: (answer: { file_id: string }) => ({ card_file: answer.file_id }),
  },
  {
    tool: 'import_file',
    quiet: true,
    args: () => ({
      file: { name: 'typed twice.csv', kind: 'other', account: '4002' },
      rows: [{ key: '1', type: 'purchase', date: '2026-11-20', amount: '400', title: 'Zomato dinner', decision: 'new' }],
    }),
    expect: { saved: 1 },
  },
  {
    tool: 'list_open_lines',
    args: () => ({ limit: 10 }),
    expect: { total: 1, lines: [{ file: 'hdfc-2026-11.pdf', line: { key: 'p1-4', amount: '5000' } }] },
    refuse: [() => ({ limit: 0 }), 'Invalid arguments for tool list_open_lines'],
  },
  {
    tool: 'retry_open_lines',
    args: () => ({}),
    expect: { resolved: 0, open_total: 1 },
    refuse: [() => ({ file: 'x' }), 'Unrecognized key: "file"'],
  },
  {
    tool: 'resolve_open_lines',
    args: (ids) => ({ lines: [{ file_id: ids['file'], key: 'p1-4', change: { type: 'other', title: 'Rahul Sharma' } }] }),
    expect: { resolved: 1, open: [], open_total: 0 },
    refuse: [(ids) => ({ lines: [{ file_id: ids['file'], key: 'p1-4', drop: true }] }), 'No open line p1-4'],
  },
  {
    tool: 'get_import_status',
    args: () => ({ account: '1111' }),
    expect: {
      files: [
        { kind: 'bank_statement', status: 'done', files: 1 },
        { kind: 'other', status: 'done', files: 2 },
      ],
      open_lines: 0,
      accounts: [{}],
    },
    refuse: [() => ({ account: '9999' }), 'No single account matches "9999"'],
  },
  {
    tool: 'mark_files',
    args: () => ({ files: [{ sha256: SHA.advert, name: 'offers.pdf' }], status: 'skipped', note: 'An advertisement' }),
    expect: { marked: 1 },
    refuse: [
      () => ({ files: [{ sha256: SHA.bank, name: 'hdfc-2026-11.pdf' }], status: 'skipped', note: 'x' }),
      'hdfc-2026-11.pdf was imported. Use undo_import first.',
    ],
  },
  {
    tool: 'list_import_files',
    args: () => ({ status: 'skipped' }),
    expect: [{ name: 'offers.pdf', status: 'skipped', note: 'An advertisement', original_kept: false }],
    refuse: [() => ({ status: 'lost' }), 'Invalid arguments for tool list_import_files'],
  },
  {
    tool: 'search_transactions',
    args: () => ({ ...NOVEMBER, text: ['croma', 'grofers'], limit: 10 }),
    expect: {
      total: 3,
      net_spending: '1350',
      money_out: '1450',
      money_in: '100',
      transactions: [
        { type: 'REFUND', amount: '100' },
        { merchant: 'Croma', amount: '1000' },
        { merchant: 'Blinkit', amount: '450', category: 'Food › Groceries' },
      ],
    },
    keep: ({ transactions: [refund, croma, groceries] }: { transactions: { id: string }[] }) => ({
      refund: refund?.id,
      croma: croma?.id,
      groceries: groceries?.id,
    }),
    refuse: [() => ({ merchant: 'Nowhere' }), 'There is no merchant "Nowhere"'],
  },
  {
    tool: 'get_transaction',
    args: (ids) => ({ id: ids['groceries'] }),
    expect: { title: 'Blinkit', amount: '450', imported_from: [{ file: 'hdfc-2026-11.pdf', line: 'p1-1' }] },
    refuse: [wrongId, 'There is no transaction unknown'],
  },
  {
    tool: 'list_uncategorized',
    args: () => ({ limit: 5 }),
    expect: {
      groups: 3,
      transactions: 7,
      largest: [
        { name: 'Netflix', transactions: 3, total: '1947' },
        { name: 'Croma', transactions: 2, total: '900' },
        { name: 'Zomato', transactions: 2, total: '800' },
      ],
    },
    refuse: [() => ({ from: 'yesterday' }), 'Use YYYY-MM-DD'],
  },
  {
    tool: 'update_transactions',
    args: () => ({ filter: { merchant: 'Netflix' }, set: { category: 'OTT', necessity: 'OPTIONAL' }, expected_count: 3 }),
    expect: { changed: 3 },
    refuse: [() => ({ filter: { merchant: 'Netflix' }, set: { category: 'OTT' } }), 'Repeat with expected_count: 3'],
  },
  {
    tool: 'add_items',
    args: (ids) => ({
      id: ids['croma'],
      items: [
        { name: 'Wireless mouse', brand: 'Logitech', unit_price: '700', category: 'Electronics' },
        { name: 'Face wash', unit_price: '250', category: 'Skin care' },
      ],
      charges: [{ name: 'Delivery', amount: '50' }],
    }),
    expect: { items: [{ name: 'Wireless mouse' }, { name: 'Face wash' }, { name: 'Delivery' }], split: [{}, {}] },
    refuse: [(ids) => ({ id: ids['croma'], items: [{ name: 'Pen', unit_price: '1000' }] }), 'has items already'],
  },
  {
    tool: 'split_purchase',
    args: (ids) => ({
      id: ids['groceries'],
      shares: [
        { category: 'Groceries', amount: '400' },
        { category: 'Household', amount: '50' },
      ],
    }),
    expect: { split: [{ amount: '400' }, { amount: '50' }] },
    refuse: [(ids) => ({ id: ids['groceries'], shares: [{ category: 'Groceries', amount: '1' }] }), 'they must equal'],
  },
  {
    tool: 'correct_amount',
    args: (ids) => ({ id: ids['groceries'], paid: '430', reason: 'One item was missing' }),
    expect: { correction_id: 'any' },
    refuse: [() => ({ id: 'unknown', paid: '1', reason: 'x' }), 'There is no transaction unknown'],
  },
  {
    tool: 'link_transactions',
    args: (ids) => ({ id: ids['refund'], to: ids['croma'] }),
    expect: { type: 'REFUND', linked: [{ relation: 'Refund of' }] },
    refuse: [(ids) => ({ id: 'unknown', to: ids['croma'] }), 'There is no transaction unknown'],
  },
  {
    tool: 'suggest_matches',
    args: () => ({ ...NOVEMBER }),
    expect: { transfers: [{ out: { amount: '3000' }, in: { amount: '3000' } }], maybe_twice: [{}] },
    keep: ({ transfers: [pair] }: { transfers: { out: { id: string }; in: { id: string } }[] }) => ({
      out: pair?.out.id,
      in: pair?.in.id,
    }),
    refuse: [() => ({ limit: 1000 }), 'Invalid arguments for tool suggest_matches'],
  },
  {
    tool: 'join_transfer',
    args: (ids) => ({ out_id: ids['out'], in_id: ids['in'] }),
    expect: { type: 'PAYMENT', accounts: [{ account: 'HDFC Bank' }, { account: 'ICICI Card' }] },
    refuse: [(ids) => ({ out_id: ids['croma'], in_id: ids['groceries'] }), 'One side must leave an account and the other arrive'],
  },
  {
    tool: 'search_transactions',
    quiet: true,
    args: () => ({ from: '2026-11-20', to: '2026-11-20' }),
    expect: { total: 2 },
    keep: ({ transactions }: { transactions: { id: string; title: string }[] }) => ({
      typed: transactions.find((row) => row.title === 'Zomato dinner')?.id,
      zomato: transactions.find((row) => row.title !== 'Zomato dinner')?.id,
    }),
  },
  {
    tool: 'merge_duplicates',
    args: (ids) => ({ keep_id: ids['zomato'], cancel_id: ids['typed'] }),
    expect: { title: 'Zomato', status: 'POSTED', imported_from: [{}, {}] },
    refuse: [(ids) => ({ keep_id: ids['zomato'], cancel_id: ids['croma'] }), 'not the same payment'],
  },
  {
    tool: 'get_report',
    args: () => ({
      ...NOVEMBER,
      by: 'category',
      compare_with: { from: '2026-10-01', to: '2026-10-31' },
      exclude: { merchant: 'Zomato' },
    }),
    // 430 after the correction, 1000 less the refund of 100, and 649.
    expect: { net_spending: '1979', before: '649', change: '1330', filter_meant: { excluded: { merchants: ['Zomato'] } } },
    refuse: [() => ({ from: '2026-12-01', to: '2026-11-01' }), 'The period ends before it starts'],
  },
  {
    tool: 'get_balances',
    args: () => ({ dates: ['2026-10-31', '2026-11-30'] }),
    expect: {
      accounts: [
        { account: 'HDFC Bank', balance: { '2026-10-31': '50000', '2026-11-30': '40670' } },
        { account: 'ICICI Card', amount_owed: { '2026-10-31': '1298', '2026-11-30': '-653' } },
      ],
      together_less_what_is_owed: { '2026-10-31': '48702', '2026-11-30': '41323' },
    },
    refuse: [() => ({ dates: [] }), 'Invalid arguments for tool get_balances'],
  },
  {
    tool: 'get_upcoming',
    args: () => ({ days: 30 }),
    expect: {
      today: '2026-11-27',
      coming: [{ title: 'Netflix', due: '2026-12-15', in_days: 18, expected: '649', repeats: 'Monthly' }],
    },
    keep: (answer: { coming: { last_paid: { id: string } }[] }) => ({ netflix: answer.coming[0]?.last_paid.id ?? '' }),
    refuse: [() => ({ days: 0 }), 'Invalid arguments for tool get_upcoming'],
  },
  {
    tool: 'save_recurring',
    args: (ids) => ({ transaction_id: ids['netflix'], frequency: 'MONTHLY', reminder_days: 2 }),
    expect: { id: 'any' },
    refuse: [(ids) => ({ transaction_id: ids['refund'], frequency: 'MONTHLY' }), 'Give a purchase'],
  },
  {
    tool: 'save_budget',
    args: () => ({ name: 'Food', amount: '8000', category: 'Food', from: '2026-11-01' }),
    expect: { id: 'any' },
    keep: (answer: { id: string }) => ({ budget: answer.id }),
    refuse: [() => ({ name: 'Food', amount: 'a lot', from: '2026-11-01' }), 'a lot'],
  },
  {
    tool: 'record_balance',
    args: () => ({ account: '1111', date: '2026-11-26', balance: '40700' }),
    expect: { ledger: '40670', difference: '30' },
    refuse: [() => ({ account: '9999', date: '2026-11-26', balance: '1' }), 'No single account matches "9999"'],
  },
  {
    tool: 'list_records',
    args: () => ({ kind: 'recurring' }),
    expect: { total: 1, recurring: [{ title: 'Netflix', next_due: '2026-12-15' }] },
    refuse: [() => ({ kind: 'secrets' }), 'Invalid arguments for tool list_records'],
  },
  {
    tool: 'add_text_document',
    args: (ids) => ({
      name: 'Croma invoice.txt',
      text: 'Invoice 77: mouse 700, face wash 250, delivery 50',
      tag: 'INVOICE',
      with: { kind: 'transaction', id: ids['croma'] },
    }),
    expect: { name: 'Croma invoice.txt', tag: 'INVOICE', type: 'text/plain' },
    keep: (answer: { id: string }) => ({ document: answer.id }),
    refuse: [
      () => ({ name: 'x.txt', text: 'x', with: { kind: 'transaction', id: 'unknown' } }),
      'There is no transaction unknown',
    ],
  },
  {
    tool: 'read_document',
    args: (ids) => ({ id: ids['document'] }),
    expect: { name: 'Croma invoice.txt', characters: 49 },
    refuse: [wrongId, 'There is no document unknown'],
  },
  {
    tool: 'tag_documents',
    args: (ids) => ({ ids: [ids['document']], tag: 'WARRANTY' }),
    expect: { tagged: 1 },
    refuse: [() => ({ ids: ['unknown'], tag: 'WARRANTY' }), 'That file no longer exists'],
  },
  {
    tool: 'attach_documents',
    args: (ids) => ({ ids: [ids['document']], to: { kind: 'account', id: ids['bank'] } }),
    expect: { attached: 1 },
    refuse: [(ids) => ({ ids: ['unknown'], to: { kind: 'account', id: ids['bank'] } }), 'does not exist'],
  },
  {
    tool: 'cancel_transactions',
    args: (ids) => ({ ids: [ids['zomato']], reason: 'Entered by mistake' }),
    expect: { cancelled: 1 },
    refuse: [() => ({ ids: ['unknown'], reason: 'x' }), 'There is no transaction unknown'],
  },
  {
    tool: 'archive_record',
    args: (ids) => ({ kind: 'budget', id: ids['budget'] }),
    expect: { archived: true },
    refuse: [() => ({ kind: 'budget', id: 'unknown' }), 'no longer exists'],
  },
  {
    tool: 'undo_import',
    args: (ids) => ({ file_ids: [ids['card_file']] }),
    expect: { cancelled: 3 },
    refuse: [() => ({ file_ids: ['unknown'] }), 'That file was not imported'],
  },
  {
    tool: 'get_overview',
    args: () => ({}),
    expect: { today: '2026-11-27', reporting_currency: 'INR', may_write: true, accounts: [{}, {}], imports: { open_lines: 0 } },
    refuse: [() => ({ all: true }), 'Unrecognized key: "all"'],
  },
];

interface Answer {
  readonly status: number;
  readonly type: string;
  readonly body: {
    readonly result?: {
      readonly content: readonly { readonly type: string; readonly text: string }[];
      readonly isError?: boolean;
    };
    readonly error?: { readonly code: number; readonly message: string };
  };
}
export const request = (tool: string, args: Json) => ({
  jsonrpc: '2.0',
  id: 1,
  method: 'tools/call',
  params: { name: tool, arguments: args },
});
/** One plain HTTP request, as Swagger, Postman or curl would send it. */
export async function send(
  server: TestServer,
  token: string,
  body: unknown,
  headers: Record<string, string> = {},
): Promise<Answer> {
  const response = await fetch(`${server.origin}/mcp`, {
    method: 'POST',
    headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json', accept: 'application/json', ...headers },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
  const text = await response.text();
  return {
    status: response.status,
    type: response.headers.get('content-type')?.split(';')[0] ?? '',
    body: (text.startsWith('{') || text.startsWith('[') ? JSON.parse(text) : {}) as Answer['body'],
  };
}
