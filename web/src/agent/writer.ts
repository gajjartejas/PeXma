import * as M from '../db/model.js';
import { clean, type NewAttachment, newId, type Posting } from '../ledger/core.js';
import { type AttachmentOwner, OWNER } from '../ledger/records.js';
import { LedgerWriter, type PurchaseDraft, type PurchaseLine } from '../ledger/writer.js';
import { formatMoney } from '../money.js';
import type { Instant } from '../time.js';

/** What a document adds to a payment that is in the ledger already. Null leaves something as it is. */
export interface Details {
  readonly title: string | null;
  readonly platformId: string | null;
  readonly description: string | null;
  readonly notes: string | null;
  readonly categoryId: string | null;
}

/**
 * What importing needs beyond the pages: confirming a payment that an order announced, filling in details from another
 * document, and taking back what was entered by mistake. Money that was posted is never deleted. It is cancelled, stays
 * in the history and counts nowhere.
 */
export class ImportWriter extends LedgerWriter {
  /** The day on which the bank says that the money moved. A payment that was expected becomes a real one. */
  confirm(id: string, at: Instant): void {
    this.write(() => {
      const event = this.event(id);
      if (event.status === 'PENDING') this.markPosted(id, at);
      else if (event.status === 'POSTED' && event.posted_date !== at) {
        this.sql.update('financial_transaction', id, { posted_date: at, updated_at: this.clock() });
        this.audit(M.ENTITY.transaction, id, 'UPDATED', {
          previous: { postedDate: event.posted_date },
          next: { postedDate: at },
          note: 'Date taken from the statement',
        });
      }
    });
  }

  setReference(id: string, reference: string): void {
    this.write(() => {
      const event = this.event(id);
      if (event.external_transaction_id === reference) return;
      this.sql.update('financial_transaction', id, { external_transaction_id: reference, updated_at: this.clock() });
    });
  }

  /** Fills in what a payment says about itself. The caller decides what may be replaced. */
  describe(id: string, details: Details): void {
    this.write(() => {
      const event = this.event(id);
      const at = this.clock();
      const expense = event.expense_id === null ? undefined : this.find<M.ExpenseRow>('expense', event.expense_id);
      const text = {
        ...((details.title ?? details.description) !== null && !expense && { description: details.title ?? details.description }),
        ...(details.title !== null && expense && { description: details.title }),
        ...(details.notes !== null && { notes: details.notes }),
      };
      if (Object.keys(text).length > 0) this.sql.update('financial_transaction', id, { ...text, updated_at: at });
      if (expense) {
        const patch = {
          ...(details.title !== null && { title: details.title }),
          ...(details.platformId !== null && { platform_id: details.platformId }),
          ...(details.description !== null && { description: details.description }),
        };
        if (Object.keys(patch).length > 0) {
          this.sql.update('expense', expense.id, { ...patch, updated_at: at });
          this.audit(M.ENTITY.expense, expense.id, 'UPDATED', {
            previous: { title: expense.title, platformId: expense.platform_id },
            next: { title: details.title ?? expense.title, platformId: details.platformId ?? expense.platform_id },
            note: 'Filled in from a document',
          });
        }
      }
      if (details.categoryId !== null) this.categorize(id, details.categoryId);
    });
  }

  /** Whether it was needed, and whether it is a subscription. Null leaves each as it is. */
  classify(expenseId: string, necessity: M.Necessity | null, subscription: boolean | null): void {
    this.write(() => {
      const expense = this.find<M.ExpenseRow>('expense', expenseId) ?? this.fail('That expense no longer exists');
      this.sql.update('expense', expenseId, {
        ...(necessity !== null && {
          necessity,
          predictability: expense.predictability ?? 'PLANNED',
          frequency: expense.frequency ?? 'ONE_TIME',
        }),
        ...(subscription !== null && { is_subscription: subscription ? 1 : 0 }),
        updated_at: this.clock(),
      });
      this.audit(M.ENTITY.expense, expenseId, 'UPDATED', { next: { necessity, subscription } });
    });
  }

  /** One category for the whole amount, of a purchase or of any other event that has categories. */
  categorize(id: string, categoryId: string): void {
    this.write(() => {
      const event = this.event(id);
      if (event.type === 'PURCHASE') {
        this.splitCategories(id, [[categoryId, event.amount_minor]]);
        return;
      }
      this.checkCategories([categoryId]);
      const at = this.clock();
      this.sql.run('DELETE FROM transaction_category WHERE transaction_id = ?', id);
      this.sql.insert('transaction_category', { transaction_id: id, category_id: categoryId });
      this.setAllocations(id, event.currency, [[categoryId, event.amount_minor]], at);
      this.audit(M.ENTITY.transaction, id, 'UPDATED', { next: { categoryId }, note: 'Category set' });
    });
  }

  /** The items of a purchase that was saved without any. They must add up to what was paid, as on the page. */
  addLines(id: string, lines: readonly PurchaseLine[]): void {
    this.write(() => {
      const event = this.event(id);
      const expenseId = event.type === 'PURCHASE' ? event.expense_id : null;
      if (expenseId === null) this.fail('Only a purchase has items');
      if (this.sql.one('SELECT 1 FROM expense_item WHERE expense_id = ?', expenseId))
        this.fail('This purchase has items already');
      this.checkLines({ lines, amount: event.amount_minor, currency: event.currency } as PurchaseDraft);
      const at = this.clock();
      for (const line of lines) {
        if (line.newItem) this.insertItem(line.newItem, at);
        this.sql.insert('expense_item', {
          expense_id: expenseId,
          item_id: line.itemId,
          quantity: line.quantity,
          unit_price_minor: line.unitPrice,
          currency: event.currency,
          discount_minor: line.discount || null,
          notes: clean(line.notes),
        });
      }
      this.sql.update('expense', expenseId, { updated_at: at });
      this.audit(M.ENTITY.expense, expenseId, 'UPDATED', { next: { items: lines.length }, note: 'Items added from a document' });
    });
  }

  /** Takes the items off again when they turn out to be those of another purchase. */
  removeLines(id: string): void {
    this.write(() => {
      const { expense_id: expenseId } = this.event(id);
      if (expenseId === null || this.sql.run('DELETE FROM expense_item WHERE expense_id = ?', expenseId) === 0) return;
      this.sql.update('expense', expenseId, { updated_at: this.clock() });
      this.audit(M.ENTITY.expense, expenseId, 'UPDATED', { note: 'Items moved to another purchase' });
    });
  }

  /** The purchase that a refund or a reward belongs to. */
  assign(id: string, purchaseId: string): void {
    this.write(() => {
      const event = this.event(id);
      const purchase = this.event(purchaseId);
      if (event.type === 'CASHBACK') {
        this.linkCashback(id, purchaseId);
        return;
      }
      if (event.type !== 'REFUND' || purchase.type !== 'PURCHASE') this.fail('Link a refund or cashback to a purchase');
      if (event.currency !== purchase.currency) this.fail('The refund and the purchase have different currencies');
      if (this.sql.one("SELECT 1 FROM transaction_relationship WHERE source_transaction_id = ? AND type = 'REFUND_OF'", id))
        this.fail('This refund is linked to a purchase already');
      const refunded = this.dependents(purchaseId, 'REFUND_OF').reduce((sum, row) => sum + row.amount_minor, 0);
      if (refunded + event.amount_minor > purchase.amount_minor)
        this.fail(
          `Only ${formatMoney(purchase.amount_minor - refunded, purchase.currency)} of that purchase can still be refunded`,
        );
      this.link(id, purchaseId, 'REFUND_OF', null);
      this.setAllocations(id, event.currency, this.proportional(purchase, event.amount_minor), this.clock());
    });
  }

  /** Stores a document before anything refers to it. */
  keep(file: NewAttachment): void {
    this.write(() => this.insertAttachment(file, this.clock()));
  }

  /** Puts a stored document with a record. Doing it twice changes nothing. */
  put(owner: AttachmentOwner, attachmentId: string): void {
    this.write(() => {
      const file = this.find<M.AttachmentRow>('attachment', attachmentId) ?? this.fail('That document does not exist');
      const { table, column } = OWNER[owner.kind];
      if (this.sql.one(`SELECT 1 FROM ${table} WHERE ${column} = ? AND attachment_id = ?`, owner.id, attachmentId)) return;
      this.join(owner, attachmentId, this.clock());
      this.audit(OWNER[owner.kind].entity, owner.id, 'UPDATED', { next: { attachmentAdded: file.file_name } });
    });
  }

  /** Takes back something entered by mistake. */
  cancel(id: string, reason: string): void {
    this.write(() => {
      const event = this.event(id);
      if (event.status === 'CANCELLED') return;
      for (const type of ['REFUND_OF', 'CASHBACK_FOR', 'ADJUSTMENT_OF', 'REVERSAL_OF'] as const)
        if (this.dependents(id, type).length > 0)
          this.fail(
            `Unlink or cancel the ${M.LINK_TYPE[type].toLowerCase().replace(/ (of|for)$/, '')} of this transaction first`,
          );
      const root = this.cashbackRoot(id);
      const at = this.clock();
      this.sql.update('financial_transaction', id, { status: 'CANCELLED', posted_date: null, updated_at: at });
      this.audit(M.ENTITY.transaction, id, 'UPDATED', {
        previous: { status: event.status, postedDate: event.posted_date },
        next: { status: 'CANCELLED' },
        note: reason,
      });
      if (root !== undefined && root !== id) this.reallocateCashback(root, at);
      if (event.expense_id !== null && !this.hasLiveEvent(event.expense_id)) {
        this.sql.update('expense', event.expense_id, { status: 'CANCELLED', updated_at: at });
        this.setArchived('expense', event.expense_id, true);
      }
    });
  }

  private hasLiveEvent(expenseId: string): boolean {
    return (
      this.sql.one("SELECT 1 FROM financial_transaction WHERE expense_id = ? AND status IN ('PENDING', 'POSTED')", expenseId) !==
      undefined
    );
  }

  /** Points what belonged to one event at the one that takes its place. */
  moveLinks(fromId: string, toId: string): void {
    this.write(() => {
      const links = this.sql.all<M.LinkRow>('SELECT * FROM transaction_relationship WHERE target_transaction_id = ?', fromId);
      for (const link of links) {
        this.unlink(link.id);
        if (link.type === 'CASHBACK_FOR' || link.type === 'REFUND_OF') this.assign(link.source_transaction_id, toId);
        else this.link(link.source_transaction_id, toId, link.type, link.description);
      }
    });
  }

  /**
   * What an account held before the first thing that the ledger knows about it. Older statements move that moment back,
   * so unlike on the pages it can change while the account has entries.
   */
  setOpeningBalance(sourceId: string, balance: number, reason: string): void {
    this.write(() => {
      const source = this.find<M.SourceRow>('payment_source', sourceId) ?? this.fail('Choose an account');
      if (source.opening_balance_minor === balance) return;
      this.sql.update('payment_source', sourceId, { opening_balance_minor: balance, updated_at: this.clock() });
      this.audit(M.ENTITY.source, sourceId, 'UPDATED', {
        previous: { openingBalanceMinor: source.opening_balance_minor },
        next: { openingBalanceMinor: balance },
        note: reason,
      });
    });
  }

  /** A transfer between own accounts that takes the place of its two halves, each found on one statement. */
  joinHalves(outId: string, inId: string, posting: Posting): string {
    return this.write(() => {
      const [out] = this.entries(outId);
      const [into] = this.entries(inId);
      if (!out || !into || out.direction !== 'DEBIT' || into.direction !== 'CREDIT')
        this.fail('One side must leave an account and the other arrive');
      if (this.entries(outId).length > 1 || this.entries(inId).length > 1) this.fail('One of these has two sides already');
      if (out.payment_source_id === into.payment_source_id) this.fail('Both sides are in the same account');
      const to = this.find<M.SourceRow>('payment_source', into.payment_source_id) ?? this.fail('Choose an account');
      const from = this.find<M.SourceRow>('payment_source', out.payment_source_id) ?? this.fail('Choose an account');
      const id = newId();
      const description = this.event(outId).description;
      for (const old of [outId, inId]) this.cancel(old, 'Joined into one transfer');
      const common = { id, posting, methodId: out.payment_method_id, description };
      if (to.balance_kind === 'LIABILITY' && from.balance_kind === 'ASSET' && out.amount_minor === into.amount_minor)
        return this.payCreditCard({ ...common, bankId: from.id, cardId: to.id, amount: out.amount_minor });
      return this.transfer({
        ...common,
        fromId: from.id,
        toId: to.id,
        sent: out.amount_minor,
        received: into.amount_minor,
        fee: null,
      });
    });
  }
}
