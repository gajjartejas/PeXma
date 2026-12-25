import * as M from '../db/model.js';
import type { Sql } from '../db/sql.js';
import { LedgerError } from '../ledger/core.js';
import { compare, parseMoney } from '../money.js';
import type { ImportFiles } from './files.js';

/** Finding records by what a document calls them. */

export const amountOf = (
  value: string | number,
  currency: string,
  options: { allowZero?: boolean; allowNegative?: boolean } = {},
): number => {
  const text = typeof value === 'number' ? Number(value.toFixed(4)).toString() : value;
  const parsed = parseMoney(text, currency, options);
  if (!parsed.ok) throw new LedgerError(`${parsed.error}: ${text}`);
  return parsed.minor;
};

/** Words that say nothing about who was paid. */
const EMPTY = new Set(
  `upi upiar imps neft rtgs pos ecom ach nach ecs atm emi inb mob txn trf tfr ref utr rrn www com net org http https pvt ltd limited private
   india indian pay paid payment payments paytm phonepe gpay google bhim razorpay billdesk payu cashfree ccavenue juspay
   bank hdfc icici sbi axis kotak yes idfc indusind ybl okaxis okhdfcbank okicici oksbi ptys ptaxis axl ibl
   the and for from via with order orders invoice bill receipt purchase debit credit card visa mastercard rupay
   bangalore bengaluru mumbai delhi pune chennai hyderabad kolkata ahmedabad surat gurgaon noida ind inr private services service`.split(
    /\s+/,
  ),
);
export const compact = (text: string): string =>
  text
    .toLowerCase()
    .normalize('NFKD')
    .replace(/[^\p{L}\p{N}]+/gu, '');
export const words = (text: string): string[] =>
  text
    .toLowerCase()
    .normalize('NFKD')
    .split(/[^\p{L}\p{N}]+/u)
    .filter((word) => word.length >= 3 && !/^\d+$/.test(word) && !EMPTY.has(word));

/** Whether two descriptions name the same payee. Null when one of them does not say. */
export function alike(a: readonly string[], b: readonly string[]): boolean | null {
  const [left, right] = [a.flatMap(words), b.flatMap(words)];
  if (left.length === 0 || right.length === 0) return null;
  const whole = [compact(a.join(' ')), compact(b.join(' '))] as const;
  const within = (mine: readonly string[], other: string): boolean =>
    mine.some((word) => word.length >= 4 && other.includes(word.length > 6 ? word.slice(0, 6) : word));
  return left.some((word) => right.includes(word)) || within(left, whole[1]) || within(right, whole[0]);
}

/** Numbers that identify one payment: UPI and card references have twelve digits. */
export const referencesIn = (text: string): string[] => [...new Set(text.match(/(?<!\d)\d{12}(?!\d)/g) ?? [])];
export const normalReference = (text: string): string => text.trim().toUpperCase().replace(/\s+/g, '');
export const isUpiReference = (text: string): boolean => /^\d{12}$/.test(text);

/** A statement line as a title: without numbers, addresses and the words of the payment system. */
export function readable(text: string): string {
  const parts = text
    .replace(/[\w.]+@[\w.]+/g, ' ')
    .split(/[^\p{L}\p{N}&'.]+/u)
    .filter(
      (word) =>
        word.length > 1 &&
        !/\d{3,}/.test(word) &&
        !/^(upi|imps|neft|rtgs|pos|ecom|ach|nach|inb|txn|ref|utr|www|cr|dr)$/i.test(word),
    );
  const title = parts
    .join(' ')
    .slice(0, 80)
    .replace(/(?<=\S{3,} )(pay|payment|(private|pvt)?\s*(limited|ltd))[\s.]*$/i, '')
    .replace(/(?<=\S{3,} )(private|pvt)?\s*(limited|ltd)[\s.]*$/i, '')
    .trim();
  const plain =
    title === title.toUpperCase() ? title.toLowerCase().replace(/(^|\s)\p{L}/gu, (letter) => letter.toUpperCase()) : title;
  return plain || text.trim().slice(0, 80) || 'Payment';
}

export class Names {
  private readonly platforms = new Map<string, M.PlatformRow>();
  private readonly byCompact: { readonly text: string; readonly id: string }[] = [];
  private readonly usual = new Map<string, string | null>();
  private readonly aliases: Map<string, string>;

  constructor(
    private readonly sql: Sql,
    imports: ImportFiles,
  ) {
    for (const row of sql.all<M.PlatformRow>('SELECT * FROM platform WHERE archived_at IS NULL')) this.addPlatform(row);
    this.aliases = new Map(imports.aliases().map(({ word, platform_id }) => [word, platform_id]));
  }

  private addPlatform(row: M.PlatformRow): void {
    this.platforms.set(row.name.trim().toLowerCase(), row);
    const text = compact(row.name);
    if (text.length >= 4) this.byCompact.push({ text, id: row.id });
    this.byCompact.sort((a, b) => b.text.length - a.text.length);
  }

  platformByName(name: string): M.PlatformRow | undefined {
    return this.platforms.get(name.trim().toLowerCase());
  }
  created(row: { readonly id: string; readonly name: string }): void {
    this.addPlatform({ ...row, website: null, icon: null, logo_attachment_id: null, description: null } as M.PlatformRow);
  }
  /** The merchant that a statement line names, by its own name or by one that it was known by before. */
  platformIn(text: string): string | null {
    for (const word of words(text)) {
      const id = this.aliases.get(word);
      if (id) return id;
    }
    const line = compact(text);
    return this.byCompact.find((row) => line.includes(row.text))?.id ?? null;
  }

  account(ref: string): M.SourceRow {
    const all = this.sql.all<M.SourceRow>('SELECT * FROM payment_source WHERE archived_at IS NULL');
    const text = ref.toLowerCase();
    const digits = /(\d{4})\D*$/.exec(ref)?.[1];
    const found =
      all.find((row) => row.id === ref) ??
      only(all.filter((row) => row.name.toLowerCase() === text)) ??
      (digits && only(all.filter((row) => row.masked_number?.endsWith(digits)))) ??
      only(all.filter((row) => compact(row.name).includes(compact(ref))));
    if (!found) throw new LedgerError(`No single account matches "${ref}". Use its ID, or create it with save_account.`);
    return found;
  }

  method(ref: string): M.MethodRow {
    const all = this.sql.all<M.MethodRow>('SELECT * FROM payment_method WHERE archived_at IS NULL');
    const text = compact(ref);
    const found =
      all.find((row) => row.id === ref) ??
      only(all.filter((row) => compact(row.name) === text)) ??
      only(all.filter((row) => compact(row.name).includes(text) || compact(M.METHOD_TYPE[row.type]) === text));
    if (!found)
      throw new LedgerError(`No single payment method matches "${ref}". Use its ID, or create it with save_payment_method.`);
    return found;
  }

  category(ref: string): string {
    const all = this.sql.all<M.CategoryRow>('SELECT * FROM category WHERE archived_at IS NULL');
    const byId = new Map(all.map((row) => [row.id, row]));
    if (byId.has(ref)) return ref;
    const path = ref
      .split(/\s*[>›/]\s*/)
      .map((part) => part.trim().toLowerCase())
      .filter(Boolean);
    const matches = all.filter((row) => {
      let at: M.CategoryRow | undefined = row;
      for (const part of [...path].reverse()) {
        if (at?.name.toLowerCase() !== part) return false;
        at = byId.get(at.parent_id ?? '');
      }
      return true;
    });
    const found = only(matches);
    if (found) return found.id;
    const some = all
      .map((row) => row.name)
      .sort(compare)
      .join(', ')
      .slice(0, 600);
    throw new LedgerError(
      matches.length > 1
        ? `Several categories are called "${ref}". Use a path such as "Food > Snacks", or the ID.`
        : `There is no category "${ref}". Create it with save_category, or use one of: ${some}`,
    );
  }

  /** The category of the merchant's latest purchase. An order of several kinds of things says nothing about the next one. */
  usualCategory(platformId: string): string | null {
    let id = this.usual.get(platformId);
    if (id === undefined) {
      id =
        this.sql.one<{ id: string }>(
          `SELECT c.category_id AS id FROM expense x JOIN expense_category c ON c.expense_id = x.id
           WHERE x.platform_id = ? AND x.status <> 'CANCELLED'
             AND (SELECT count(*) FROM expense_category o WHERE o.expense_id = x.id) = 1
           ORDER BY x.updated_at DESC, x.date DESC, x.id LIMIT 1`,
          platformId,
        )?.id ?? null;
      this.usual.set(platformId, id);
    }
    return id;
  }
  learn(platformId: string, categoryId: string): void {
    this.usual.set(platformId, categoryId);
  }
  learnAlias(word: string, platformId: string): void {
    this.aliases.set(word, platformId);
  }
}

const only = <T>(rows: readonly T[]): T | undefined => (rows.length === 1 ? rows[0] : undefined);
