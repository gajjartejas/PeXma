import { randomUUID } from 'node:crypto';
import type * as M from '../db/model.js';
import type { Sql } from '../db/sql.js';
import { isCurrencyCode, MAX_SAFE_MINOR } from '../money.js';
import { type Instant, now } from '../time.js';
import { UNKNOWN_METHOD_ID } from './seed.js';

/** A broken ledger rule. The write rolls back and the message is shown to the user. */
export class LedgerError extends Error {}

export const newId = (): string => randomUUID();

/** When an event happened and, once posted, when the institution posted it. */
export interface Posting {
  readonly at: Instant;
  readonly posted: boolean;
}

type Json = string | number | boolean | null | readonly Json[] | { readonly [key: string]: Json };

/** What both writers share: one write transaction per call, audit rows, and the common checks. */
export abstract class WriterBase {
  constructor(
    protected readonly sql: Sql,
    protected readonly clock: () => Instant = now,
  ) {}

  protected fail(message: string): never {
    throw new LedgerError(message);
  }

  protected write<T>(action: () => T): T {
    return this.sql.write(action);
  }

  protected audit(
    entity: string,
    id: string,
    action: M.AuditAction,
    detail: { readonly previous?: Json; readonly next?: Json; readonly note?: string } = {},
  ): void {
    const at = this.clock();
    this.sql.insert('audit_log', {
      id: newId(),
      entity_type: entity,
      entity_id: id,
      action,
      previous_data: detail.previous === undefined ? null : JSON.stringify(detail.previous),
      new_data: detail.next === undefined ? null : JSON.stringify(detail.next),
      description: detail.note ?? null,
      created_at: at,
      updated_at: at,
    });
  }

  protected checkAmount(amount: number): void {
    if (!Number.isInteger(amount) || amount <= 0) this.fail('Enter an amount above zero');
    if (amount > MAX_SAFE_MINOR) this.fail('Amount is too large');
  }

  protected checkCurrency(code: string): void {
    if (!isCurrencyCode(code)) this.fail('Use a three-letter currency code');
  }

  protected find<T>(table: string, id: string): T | undefined {
    return this.sql.one<T>(`SELECT * FROM ${table} WHERE id = ?`, id);
  }

  protected usableSource(id: string): M.SourceRow {
    const source = this.find<M.SourceRow>('payment_source', id) ?? this.fail('Choose an account');
    if (source.archived_at !== null) this.fail(`${source.name} is archived`);
    if (source.status === 'CLOSED') this.fail(`${source.name} is closed`);
    return source;
  }

  /** Bank-funded payments always name a method; Unknown stands in when it was not recorded. */
  protected resolveMethod(source: M.SourceRow, methodId: string | null): string | null {
    if (methodId === null) return source.type === 'BANK_ACCOUNT' ? UNKNOWN_METHOD_ID : null;
    const method = this.find<M.MethodRow>('payment_method', methodId) ?? this.fail('That payment method no longer exists');
    if (method.archived_at !== null) this.fail(`${method.name} is archived`);
    return methodId;
  }

  protected checkCategories(ids: readonly string[]): void {
    for (const id of ids) if (!this.find('category', id)) this.fail('A category no longer exists');
  }
}

export const clean = (text: string | null | undefined): string | null => text?.trim() || null;
export const flag = (value: boolean | null): number | null => (value === null ? null : value ? 1 : 0);

export interface Classification {
  readonly frequency: M.Frequency;
  readonly predictability: M.Predictability;
  readonly necessity: M.Necessity;
}

export interface NewAttachment {
  readonly id: string;
  readonly fileName: string;
  readonly localPath: string;
  readonly mimeType: string;
  readonly type: M.AttachmentType;
  readonly sizeBytes: number;
  readonly checksum: string;
  readonly tag: M.DocumentTag | null;
}

/** An icon as a form leaves it: a name or emoji, a picture that is stored already, or a new one. */
export interface IconDraft {
  readonly name: string | null;
  readonly attachmentId: string | null;
  readonly picture?: NewAttachment;
}

export interface ItemDraft {
  readonly id: string;
  readonly name: string;
  readonly company: string | null;
  readonly category: M.ItemType;
  readonly catalogCategoryIds: readonly string[];
  readonly classification: Classification;
  readonly weight: number | null;
  readonly weightUnit: M.Unit | null;
  readonly size: number | null;
  readonly sizeUnit: M.Unit | null;
  readonly description: string | null;
  readonly validUntil: string | null;
  readonly attachments: readonly NewAttachment[];
  /** Without one, the record keeps the icon that it has. */
  readonly icon?: IconDraft;
}
