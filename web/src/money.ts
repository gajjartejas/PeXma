/** Amounts are whole minor units (paise, cents). Nothing here goes through floating-point money. */

export const MAX_SAFE_MINOR = Number.MAX_SAFE_INTEGER;
const MINUS = '\u2212';

export const COMMON_CURRENCIES = ['INR', 'USD', 'EUR', 'GBP', 'AED', 'SGD', 'JPY', 'AUD', 'CAD'] as const;

const SYMBOLS: Readonly<Record<string, string>> = {
  INR: '₹',
  USD: 'US$',
  EUR: '€',
  GBP: '£',
  JPY: 'JP¥',
  AUD: 'A$',
  CAD: 'CA$',
};

const digitsCache = new Map<string, number>();

export function fractionDigits(currency: string): number {
  let digits = digitsCache.get(currency);
  if (digits === undefined) {
    try {
      digits = new Intl.NumberFormat('en', { style: 'currency', currency }).resolvedOptions().maximumFractionDigits ?? 2;
    } catch {
      digits = 2;
    }
    digitsCache.set(currency, digits);
  }
  return digits;
}

export const currencySymbol = (code: string): string => SYMBOLS[code] ?? `${code}\u00A0`;
export const isCurrencyCode = (code: string): boolean => /^[A-Z]{3}$/.test(code);

export type SignStyle = 'negative' | 'always' | 'none';

function group(digits: string, indian: boolean): string {
  if (digits.length <= 3) return digits;
  const last = digits.slice(-3);
  const rest = digits.slice(0, -3);
  return `${rest.replace(indian ? /\B(?=(\d{2})+(?!\d))/g : /\B(?=(\d{3})+(?!\d))/g, ',')},${last}`;
}

/** ₹1,398 · ₹3.50 · US$100 · −₹5 · ₹1,00,000. Whole amounts have no decimals; INR uses Indian grouping. */
export function formatMoney(minor: number, currency: string, sign: SignStyle = 'negative'): string {
  const digits = fractionDigits(currency);
  const text = Math.abs(minor)
    .toString()
    .padStart(digits + 1, '0');
  const whole = digits === 0 ? text : text.slice(0, -digits);
  const fraction = digits === 0 ? '' : text.slice(-digits);
  const body = `${currencySymbol(currency)}${group(whole, currency === 'INR')}${/[1-9]/.test(fraction) ? `.${fraction}` : ''}`;
  if (sign === 'none' || minor === 0) return body;
  if (minor < 0) return MINUS + body;
  return sign === 'always' ? `+${body}` : body;
}

/** Editable text without a symbol or grouping, e.g. 1398 or 1398.50. */
export function toInput(minor: number, currency: string): string {
  const digits = fractionDigits(currency);
  const text = Math.abs(minor)
    .toString()
    .padStart(digits + 1, '0');
  const fraction = digits === 0 ? '' : text.slice(-digits);
  const whole = digits === 0 ? text : text.slice(0, -digits);
  return `${minor < 0 ? '-' : ''}${whole}${/[1-9]/.test(fraction) ? `.${fraction}` : ''}`;
}

export type Parsed = { readonly ok: true; readonly minor: number } | { readonly ok: false; readonly error: string };

export interface ParseOptions {
  readonly allowZero?: boolean;
  readonly allowNegative?: boolean;
}

export function parseMoney(text: string, currency: string, options: ParseOptions = {}): Parsed {
  const fail = (error: string): Parsed => ({ ok: false, error });
  let cleaned = text.trim();
  if (/^[-\u2212]/.test(cleaned)) {
    if (!options.allowNegative) return fail('Enter a positive amount');
    const magnitude = parseMoney(cleaned.slice(1), currency, { allowZero: options.allowZero ?? false });
    return magnitude.ok ? { ok: true, minor: magnitude.minor === 0 ? 0 : -magnitude.minor } : magnitude;
  }
  cleaned = cleaned.replace(/[,\s\u00A0]/g, '');
  const symbol = currencySymbol(currency).trim();
  if (cleaned.startsWith(symbol)) cleaned = cleaned.slice(symbol.length);
  if (cleaned === '') return fail('Enter an amount');
  const match = /^(\d*)(?:\.(\d*))?$/.exec(cleaned);
  if (!match || cleaned === '.') return fail('Enter a number');
  const digits = fractionDigits(currency);
  const fraction = (match[2] ?? '').replace(/0+$/, '');
  if (fraction.length > digits)
    return fail(digits === 0 ? `${currency} has no decimal places` : `Use at most ${digits} decimal places`);
  const minor = BigInt(`${match[1] || '0'}${fraction.padEnd(digits, '0')}`);
  if (minor > BigInt(MAX_SAFE_MINOR)) return fail('Amount is too large');
  if (minor === 0n && !options.allowZero) return fail('Enter an amount above zero');
  return { ok: true, minor: Number(minor) };
}

/** A decimal string as an integer and its scale, so quantity × price stays exact. */
function decimal(value: number): { readonly units: bigint; readonly scale: number } {
  const text = value.toString().includes('e') ? value.toFixed(12) : value.toString();
  const [whole = '0', fraction = ''] = text.split('.');
  return { units: BigInt(whole + fraction), scale: fraction.length };
}

/** quantity × unit price, rounded half-up to a minor unit, less the discount. */
export function lineTotal(quantity: number, unitPrice: number | null, discount: number | null): number | null {
  if (unitPrice === null) return null;
  const { units, scale } = decimal(quantity);
  const divisor = 10n ** BigInt(scale);
  const gross = (units * BigInt(unitPrice) * 2n + divisor) / (divisor * 2n);
  return Number(gross) - (discount ?? 0);
}

export const formatQuantity = (quantity: number): string => quantity.toString();

export type Share = readonly [categoryId: string, minor: number];

/**
 * Splits a total across weights. Each share is rounded down; the units left over go one at a time in descending
 * order of remainder, ties broken by category ID. Keeps the order of the weights.
 */
export function allocate(total: number, weights: readonly Share[]): Share[] {
  if (total < 0 || weights.some(([, weight]) => weight < 0)) throw new RangeError('Shares cannot be negative');
  const sum = weights.reduce((acc, [, weight]) => acc + BigInt(weight), 0n);
  if (weights.length === 0) return [];
  if (sum === 0n) return weights.map(([id], index) => [id, index === 0 ? total : 0]);
  const parts = weights.map(([id, weight], index) => {
    const product = BigInt(total) * BigInt(weight);
    return { id, index, base: Number(product / sum), remainder: product % sum };
  });
  let left = total - parts.reduce((acc, part) => acc + part.base, 0);
  const order = [...parts].sort((a, b) =>
    a.remainder === b.remainder ? compare(a.id, b.id) : a.remainder > b.remainder ? -1 : 1,
  );
  for (const part of order) {
    if (left <= 0) break;
    part.base += 1;
    left -= 1;
  }
  return parts.map((part) => [part.id, part.base]);
}

export const compare = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);

/** Converted major units per original major unit, to six places, for the conversion record. */
export function exchangeRate(original: number, originalCurrency: string, converted: number, convertedCurrency: string): string {
  const numerator = BigInt(converted) * 10n ** BigInt(fractionDigits(originalCurrency));
  const denominator = BigInt(original) * 10n ** BigInt(fractionDigits(convertedCurrency));
  if (denominator === 0n) return '0';
  const scaled = (numerator * 2_000_000n + denominator) / (denominator * 2n);
  const text = scaled.toString().padStart(7, '0');
  return `${text.slice(0, -6)}.${text.slice(-6)}`.replace(/\.?0+$/, '');
}
