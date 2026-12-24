import { LedgerError } from '../ledger/core.js';
import { type ParseOptions, parseMoney } from '../money.js';
import { isDate, type LocalDate } from '../time.js';
import type { Values } from '../views/ui.js';

/** A field the user must fix. The form is shown again with what was typed and this message beside the field. */
export class FieldError extends LedgerError {
  constructor(
    readonly field: string,
    message: string,
  ) {
    super(message);
  }
}

export type Initial = Readonly<Record<string, string | number | boolean | null | undefined | readonly string[]>>;

/** Typed access to submitted form fields. Everything arrives as text and is checked here. */
export class Fields implements Values {
  readonly error: Values['error'];

  private constructor(
    private readonly values: ReadonlyMap<string, readonly string[]>,
    error: Values['error'] = null,
  ) {
    this.error = error;
  }

  static fromBody(body: unknown): Fields {
    const values = new Map<string, string[]>();
    if (typeof body === 'object' && body !== null) {
      for (const [name, value] of Object.entries(body)) {
        values.set(
          name,
          (Array.isArray(value) ? value : [value]).filter((item): item is string => typeof item === 'string'),
        );
      }
    }
    return new Fields(values);
  }

  static from(initial: Initial): Fields {
    return new Fields(
      new Map(
        Object.entries(initial).map(([name, value]) => {
          if (Array.isArray(value)) return [name, value];
          return [name, value === null || value === undefined || value === false ? [] : [value === true ? '1' : String(value)]];
        }),
      ),
    );
  }

  withError(error: LedgerError): Fields {
    return new Fields(this.values, { field: error instanceof FieldError ? error.field : null, message: error.message });
  }

  /** The same form with some values replaced, for redrawing it. */
  with(changes: Initial): Fields {
    return new Fields(new Map([...this.values, ...Fields.from(changes).values]), this.error);
  }

  has(name: string, value: string): boolean {
    return this.values.get(name)?.includes(value) ?? false;
  }
  text(name: string): string {
    return (this.values.get(name)?.[0] ?? '').trim();
  }
  all(name: string): readonly string[] {
    return this.values.get(name) ?? [];
  }
  optional(name: string): string | null {
    return this.text(name) || null;
  }
  flag(name: string): boolean {
    return this.has(name, '1');
  }
  required(name: string, message: string): string {
    return this.optional(name) ?? this.fail(name, message);
  }

  money(name: string, currency: string, options?: ParseOptions): number {
    const parsed = parseMoney(this.text(name), currency, options);
    return parsed.ok ? parsed.minor : this.fail(name, parsed.error);
  }
  optionalMoney(name: string, currency: string): number | null {
    return this.text(name) === '' ? null : this.money(name, currency);
  }

  date(name: string): LocalDate {
    const text = this.text(name);
    return isDate(text) ? text : this.fail(name, 'Choose a date');
  }
  optionalDate(name: string): LocalDate | null {
    return this.text(name) === '' ? null : this.date(name);
  }

  /** One of the keys of a label table, such as a stored status. */
  choice<T extends string>(name: string, options: Readonly<Record<T, string>>): T {
    const text = this.text(name);
    return Object.hasOwn(options, text) ? (text as T) : this.fail(name, 'Choose an option');
  }
  optionalChoice<T extends string>(name: string, options: Readonly<Record<T, string>>): T | null {
    return this.text(name) === '' ? null : this.choice(name, options);
  }

  positive(name: string, message: string): number {
    const text = this.text(name).replace(/,/g, '');
    const value = Number(text);
    return /^\d+(\.\d+)?$/.test(text) && value > 0 ? value : this.fail(name, message);
  }
  optionalPositive(name: string, message: string): number | null {
    return this.text(name) === '' ? null : this.positive(name, message);
  }

  /** An ID generated with the form, so sending it twice saves it once. */
  id(name = 'id'): string {
    const text = this.text(name);
    return /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(text)
      ? text
      : this.fail(name, 'This form is out of date. Reload the page.');
  }

  fail(field: string, message: string): never {
    throw new FieldError(field, message);
  }
}
