import { z } from 'zod';
import * as M from '../db/model.js';
import { isDate } from '../time.js';
import { FILE_KIND } from './files.js';

/** What agents send. The descriptions are what they read, so each one says only what the name does not. */

const keys = <T extends string>(labels: Readonly<Record<T, string>>) => Object.keys(labels) as [T, ...T[]];

export const date = z.string().refine(isDate, 'Use YYYY-MM-DD').describe('YYYY-MM-DD');
export const money = z
  .union([z.string().max(40), z.number()])
  .describe('Whole currency units with decimals, such as "1398.50". Always positive.');
/** A balance can be below zero. */
export const balance = z.union([z.string().max(40), z.number()]).describe('Such as "10250.75". For a card, the amount owed.');
const name = z.string().trim().min(1).max(200);
export const recordRef = z.string().trim().min(1).max(200);
export const necessity = z.enum(keys(M.NECESSITY));
export const documentTag = z.enum(keys(M.DOCUMENT_TAG));

export const itemSchema = z.object({
  name,
  brand: z.string().max(200).optional(),
  quantity: z.number().positive().default(1),
  unit_price: money.describe('Price of one, before the discount'),
  discount: money.optional().describe('For the whole line'),
  category: recordRef.optional(),
  type: z.enum(keys(M.ITEM_TYPE)).default('PHYSICAL'),
});
export const chargeSchema = z.object({ name, amount: money });

export const ROW_TYPE = {
  purchase: 'Spending with a merchant or person',
  refund: 'Money back for a purchase',
  cashback: 'Cashback or reward credit',
  income: 'Salary and other money received',
  withdrawal: 'Cash taken out, when cash is not tracked as an account',
  transfer: 'Between two own accounts, also adding money to a wallet',
  card_payment: 'Paying a credit card bill',
  interest: 'Earned or charged',
  fee: 'Bank fee or charge',
  forex_fee: 'Fee for a foreign currency',
  tax: 'Tax, such as TDS or GST on a fee',
  investment: 'Mutual funds, shares, deposits',
  adjustment: 'A difference that no document explains',
  other: 'Anything else',
} as const;
export type RowType = keyof typeof ROW_TYPE;

export const rowSchema = z.object({
  key: z
    .string()
    .trim()
    .min(1)
    .max(120)
    .describe('Unique within the file and the same every time the file is read, such as the line number or order number'),
  type: z.enum(keys(ROW_TYPE)),
  date: date.describe('The date on the document'),
  time: z
    .string()
    .regex(/^([01]\d|2[0-3]):[0-5]\d$/)
    .optional()
    .describe('HH:MM'),
  amount: money.describe('What the account was charged or credited, in the currency of the account. Always positive.'),
  account: recordRef.optional().describe('ID, name or last four digits. Needed when the file does not name one account.'),
  other_account: recordRef.optional().describe('For transfer and card_payment: the other own account'),
  direction: z
    .enum(['in', 'out'])
    .optional()
    .describe('Seen from the account. Needed for transfer, adjustment and other; the other types know it.'),
  text: z.string().max(1000).optional().describe('The line exactly as the document has it'),
  title: z.string().max(200).optional().describe('A short readable name. Left out, it comes from the merchant or the text.'),
  merchant: name.optional().describe('Found by name or created, such as "Swiggy"'),
  category: recordRef.optional().describe('ID, name or path such as "Food > Groceries". Left out, the merchant’s usual one.'),
  payment_method: recordRef.optional().describe('Such as "UPI" or "Debit card"'),
  references: z.array(z.string().trim().min(4).max(100)).max(10).optional().describe('UPI/UTR/RRN, cheque and order numbers'),
  original: z
    .object({ amount: money, currency: z.string().length(3) })
    .optional()
    .describe('For a purchase in another currency'),
  items: z.array(itemSchema).max(200).optional(),
  charges: z.array(chargeSchema).max(20).optional().describe('Delivery, packing, platform fee, tip and so on'),
  discount: money.optional().describe('On the whole order; shared among the items'),
  necessity: necessity.optional(),
  subscription: z.boolean().optional(),
  notes: z.string().max(2000).optional(),
  purchase: recordRef.optional().describe('For refund and cashback: ID of the purchase it belongs to'),
  expected: z
    .boolean()
    .optional()
    .describe('Not charged yet as far as this document knows. It counts once a statement confirms it.'),
  decision: z
    .union([z.literal('new'), z.object({ same_as: z.string() })])
    .optional()
    .describe('Answer to an open line: a payment of its own, or the same as an existing transaction'),
});
export type Row = z.infer<typeof rowSchema>;
export type Item = z.infer<typeof itemSchema>;

export const fileSchema = z.object({
  sha256: z
    .string()
    .regex(/^[0-9a-fA-F]{64}$/)
    .transform((text) => text.toLowerCase())
    .optional()
    .describe('Of the file’s content. It is how a file is known again, so always send it when you can compute it.'),
  name: z.string().trim().min(1).max(500).describe('File name or path'),
  size: z.number().int().min(0).optional(),
  kind: z.enum(keys(FILE_KIND)),
  account: recordRef.optional().describe('ID, name or last four digits of the account that the whole file is about'),
  period: z.object({ from: date, to: date }).optional().describe('For a statement: the days it covers'),
  opening_balance: balance.optional().describe('For a statement: balance before the first line'),
  closing_balance: balance.optional().describe('For a statement: balance after the last line'),
});
export type FileInput = z.infer<typeof fileSchema>;

export const importSchema = z.object({
  file: fileSchema,
  rows: z.array(rowSchema).max(5000),
  more: z.boolean().optional().describe('More lines of this file follow in another call'),
  dry_run: z.boolean().optional().describe('Only say what would happen'),
});
export type ImportInput = z.infer<typeof importSchema>;
