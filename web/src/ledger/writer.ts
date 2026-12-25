import * as M from '../db/model.js';
import { allocate, compare, exchangeRate, formatMoney, lineTotal, MAX_SAFE_MINOR, type Share } from '../money.js';
import type { Instant, LocalDate } from '../time.js';
import { type Classification, clean, flag, type ItemDraft, type NewAttachment, newId, type Posting } from './core.js';
import { RecordsWriter } from './records.js';

export { LedgerError, newId } from './core.js';

export interface PurchaseLine {
  readonly itemId: string;
  /** Set for an item created together with the purchase. */
  readonly newItem: ItemDraft | null;
  readonly quantity: number;
  readonly unitPrice: number | null;
  readonly discount: number | null;
  readonly notes: string | null;
}
export interface PurchaseDraft {
  readonly expenseId: string;
  readonly transactionId: string;
  readonly title: string;
  readonly date: LocalDate;
  readonly amount: number;
  readonly currency: string;
  readonly posting: Posting;
  readonly sourceId: string;
  readonly methodId: string | null;
  /** Needed when the account's currency differs from the purchase's. */
  readonly billed: number | null;
  readonly platformId: string | null;
  readonly newPlatform: { readonly id: string; readonly name: string } | null;
  readonly description: string | null;
  readonly categoryIds: readonly string[];
  readonly split: readonly Share[] | null;
  readonly classification: Classification | null;
  readonly isSubscription: boolean | null;
  readonly lines: readonly PurchaseLine[];
  readonly attachments: readonly NewAttachment[];
}
/** An event on one account that relates to an existing one. */
interface LinkedDraft {
  readonly id: string;
  readonly amount: number;
  readonly posting: Posting;
  readonly description: string | null;
}
export interface CashbackDraft extends LinkedDraft {
  readonly sourceId: string;
  readonly purchaseId: string | null;
}
export interface ReversalDraft extends LinkedDraft {
  readonly cashbackId: string;
  readonly sourceId: string | null;
}
export interface RefundDraft extends LinkedDraft {
  /** Null while the purchase is not known, as for a line of a bank statement. */
  readonly purchaseId: string | null;
  readonly sourceId: string;
  /** Where the money came back to when there is no purchase to take that from. */
  readonly categoryId?: string | null;
}
export interface CorrectionDraft {
  readonly id: string;
  readonly purchaseId: string;
  readonly corrected: number;
  readonly reason: string;
  readonly at: Instant;
}
export interface TransferDraft {
  readonly id: string;
  readonly fromId: string;
  readonly toId: string;
  readonly sent: number;
  readonly received: number;
  readonly posting: Posting;
  readonly methodId: string | null;
  readonly description: string | null;
  readonly fee: number | null;
}
export interface CardPaymentDraft {
  readonly id: string;
  readonly bankId: string;
  readonly cardId: string;
  readonly amount: number;
  readonly posting: Posting;
  readonly methodId: string | null;
  readonly description: string | null;
}
export interface StandaloneDraft {
  readonly id: string;
  readonly type: M.TxType;
  readonly sourceId: string;
  readonly direction: M.Direction;
  readonly amount: number;
  readonly posting: Posting;
  readonly methodId: string | null;
  readonly categoryId: string | null;
  readonly description: string | null;
  readonly notes: string | null;
}

interface EventRow {
  readonly id: string;
  readonly type: M.TxType;
  readonly amount: number;
  readonly currency: string;
  readonly posting: Posting;
  readonly expenseId?: string;
  readonly description: string | null;
  readonly notes?: string | null;
}

export const SPENDING_TYPES: ReadonlySet<M.TxType> = new Set([
  'PURCHASE',
  'CASHBACK',
  'TAX',
  'BANK_FEE',
  'FOREX_FEE',
  'REFUND',
  'REVERSAL',
  'INTEREST',
  'ADJUSTMENT',
]);
export const STANDALONE_TYPES = [
  'INTEREST',
  'BANK_FEE',
  'FOREX_FEE',
  'TAX',
  'DEPOSIT',
  'WITHDRAWAL',
  'ADJUSTMENT',
  'INVESTMENT',
  'OTHER',
] as const satisfies readonly M.TxType[];

const isLive = (event: M.TxRow): boolean => event.status === 'POSTED' || event.status === 'PENDING';
const note = (posting: Posting): string => (posting.posted ? 'Posted' : 'Pending');

/**
 * The only writer of financial events, mirroring LedgerWriter.kt. Each method is one write transaction that saves the
 * rows, checks the whole event and writes the audit record, or changes nothing. Repeating a call with the same ID finds
 * the event already there and does not apply the movement again, so a form sent twice posts once.
 */
export class LedgerWriter extends RecordsWriter {
  // Purchases ----------------------------------------------------------------------------------------------------------

  postPurchase(draft: PurchaseDraft): string {
    return this.write(() => {
      const existing = this.find<M.TxRow>('financial_transaction', draft.transactionId);
      if (existing) {
        if (existing.expense_id === draft.expenseId && existing.type === 'PURCHASE') return draft.expenseId;
        this.fail('This purchase was already saved differently');
      }
      const title = clean(draft.title) ?? this.fail('Enter a title');
      this.checkAmount(draft.amount);
      this.checkCurrency(draft.currency);
      const source = this.usableSource(draft.sourceId);
      const billed =
        source.currency === draft.currency
          ? draft.amount
          : (draft.billed ?? this.fail(`Enter the amount billed in ${source.currency}`));
      this.checkAmount(billed);
      const methodId = this.resolveMethod(source, draft.methodId);
      this.checkLines(draft);
      this.checkCategories(draft.categoryIds);
      const categories = [...new Set(draft.categoryIds)];
      const shares = this.initialShares(categories, draft.split, draft.amount);

      const at = this.clock();
      const platformId = draft.newPlatform ? this.insertPlatform(draft.newPlatform, at) : draft.platformId;
      for (const line of draft.lines) if (line.newItem) this.insertItem(line.newItem, at);
      const c = draft.classification;
      this.sql.insert('expense', {
        id: draft.expenseId,
        title,
        date: draft.date,
        platform_id: platformId,
        frequency: c?.frequency ?? null,
        predictability: c?.predictability ?? null,
        necessity: c?.necessity ?? null,
        description: clean(draft.description),
        status: draft.posting.posted ? 'COMPLETED' : 'ACTIVE',
        is_subscription: flag(draft.isSubscription),
        created_at: at,
        updated_at: at,
        archived_at: null,
      });
      for (const line of draft.lines) {
        if (!this.find('item', line.itemId)) this.fail('An item in this purchase no longer exists');
        this.sql.insert('expense_item', {
          expense_id: draft.expenseId,
          item_id: line.itemId,
          quantity: line.quantity,
          unit_price_minor: line.unitPrice,
          currency: draft.currency,
          discount_minor: line.discount || null,
          notes: clean(line.notes),
        });
      }
      for (const category_id of categories) this.sql.insert('expense_category', { expense_id: draft.expenseId, category_id });
      for (const file of draft.attachments) {
        this.insertAttachment(file, at);
        this.join({ kind: 'EXPENSE', id: draft.expenseId }, file.id, at);
      }
      this.insertEvent(
        {
          id: draft.transactionId,
          type: 'PURCHASE',
          amount: draft.amount,
          currency: draft.currency,
          posting: draft.posting,
          expenseId: draft.expenseId,
          description: title,
        },
        at,
      );
      this.insertEntry(draft.transactionId, source, 'DEBIT', billed, methodId, at);
      if (source.currency !== draft.currency) {
        this.insertConversion(
          draft.transactionId,
          draft.amount,
          draft.currency,
          billed,
          source.currency,
          draft.posting.at,
          'Billed amount',
        );
      }
      for (const category_id of categories)
        this.sql.insert('transaction_category', { transaction_id: draft.transactionId, category_id });
      this.setAllocations(draft.transactionId, draft.currency, shares, at);
      this.addPendingValuations(draft.transactionId);
      this.audit(M.ENTITY.expense, draft.expenseId, 'CREATED', {
        next: { title, amountMinor: draft.amount, currency: draft.currency, items: draft.lines.length },
        note: 'Purchase saved',
      });
      this.auditEvent(draft.transactionId, draft.posting);
      return draft.expenseId;
    });
  }

  protected checkLines(draft: PurchaseDraft): void {
    if (draft.lines.length === 0) return;
    if (new Set(draft.lines.map((line) => line.itemId)).size !== draft.lines.length)
      this.fail('Each item can appear once per purchase');
    let sum = 0;
    for (const line of draft.lines) {
      if (!(line.quantity > 0)) this.fail('Quantities must be above zero');
      if (line.unitPrice === null) this.fail('Enter a unit price for every item');
      if (line.unitPrice < 0) this.fail('Unit prices cannot be negative');
      if ((line.discount ?? 0) < 0) this.fail('Discounts cannot be negative');
      const total = lineTotal(line.quantity, line.unitPrice, line.discount) ?? 0;
      if (total < 0) this.fail('A discount is larger than its line');
      sum += total;
    }
    if (sum !== draft.amount) {
      const money = (minor: number): string => formatMoney(minor, draft.currency);
      this.fail(`Items total ${money(sum)} but the amount paid is ${money(draft.amount)}. Reconcile before saving.`);
    }
  }

  private initialShares(categories: readonly string[], split: readonly Share[] | null, amount: number): Share[] {
    if (split) {
      if (split.some(([, share]) => share < 0)) this.fail('Shares cannot be negative');
      if (split.reduce((sum, [, share]) => sum + share, 0) !== amount)
        this.fail('Category shares must equal the purchase amount');
      this.checkCategories(split.map(([id]) => id));
      return [...split];
    }
    const [first] = categories;
    return first === undefined ? [] : [[first, amount]];
  }

  // Cashback -----------------------------------------------------------------------------------------------------------

  recordCashback(draft: CashbackDraft): string {
    return this.once(draft.id, (at) => {
      this.checkAmount(draft.amount);
      const source = this.usableSource(draft.sourceId);
      const purchase = draft.purchaseId === null ? null : this.purchase(draft.purchaseId);
      this.insertEvent(
        {
          id: draft.id,
          type: 'CASHBACK',
          amount: draft.amount,
          currency: source.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? (purchase ? `Cashback for ${purchase.description ?? 'purchase'}` : 'Cashback'),
        },
        at,
      );
      this.insertEntry(draft.id, source, 'CREDIT', draft.amount, null, at);
      this.addPendingValuations(draft.id);
      this.auditEvent(draft.id, draft.posting);
      if (purchase) {
        this.insertLink(draft.id, purchase.id, 'CASHBACK_FOR', null, at);
        this.reallocateCashback(draft.id, at);
      }
    });
  }

  /** Links or moves an existing credit. It keeps its receipt date and posts only once. */
  linkCashback(cashbackId: string, purchaseId: string): void {
    this.write(() => {
      if (this.event(cashbackId).type !== 'CASHBACK') this.fail('Only a cashback credit can be linked to a purchase');
      this.purchase(purchaseId);
      const existing = this.linkOf(cashbackId, 'CASHBACK_FOR');
      if (existing?.target_transaction_id === purchaseId) return;
      const at = this.clock();
      if (existing) this.removeLink(existing, 'Cashback moved to another purchase');
      this.insertLink(cashbackId, purchaseId, 'CASHBACK_FOR', null, at);
      this.reallocateCashback(cashbackId, at);
    });
  }

  reverseCashback(draft: ReversalDraft): string {
    return this.once(draft.id, (at) => {
      const cashback = this.event(draft.cashbackId);
      if (cashback.type !== 'CASHBACK') this.fail('Only cashback can be reversed here');
      if (cashback.status !== 'POSTED') this.fail('Cashback must be posted before it can be taken back');
      this.checkAmount(draft.amount);
      const left = cashback.amount_minor - this.linkedTotal(cashback.id, 'REVERSAL_OF');
      if (draft.amount > left) this.fail(`Only ${formatMoney(left, cashback.currency)} of this cashback can still be taken back`);
      const received = this.firstEntry(cashback.id);
      const source = this.usableSource(draft.sourceId ?? received.payment_source_id);
      if (source.currency !== cashback.currency) this.fail(`Take cashback back from an account in ${cashback.currency}`);
      this.insertEvent(
        {
          id: draft.id,
          type: 'REVERSAL',
          amount: draft.amount,
          currency: cashback.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? 'Cashback taken back',
        },
        at,
      );
      this.insertEntry(draft.id, source, 'DEBIT', draft.amount, received.payment_method_id, at);
      this.addPendingValuations(draft.id);
      this.auditEvent(draft.id, draft.posting);
      this.insertLink(draft.id, cashback.id, 'REVERSAL_OF', null, at);
      this.reallocateCashback(cashback.id, at);
    });
  }

  // Refunds, corrections and splits --------------------------------------------------------------------------------------

  recordRefund(draft: RefundDraft): string {
    return this.once(draft.id, (at) => {
      const purchase = draft.purchaseId === null ? null : this.purchase(draft.purchaseId);
      this.checkAmount(draft.amount);
      const source = this.usableSource(draft.sourceId);
      if (!purchase) {
        this.insertEvent(
          {
            id: draft.id,
            type: 'REFUND',
            amount: draft.amount,
            currency: source.currency,
            posting: draft.posting,
            description: clean(draft.description) ?? 'Refund',
          },
          at,
        );
        this.insertEntry(draft.id, source, 'CREDIT', draft.amount, null, at);
        if (draft.categoryId) {
          this.checkCategories([draft.categoryId]);
          this.setAllocations(draft.id, source.currency, [[draft.categoryId, draft.amount]], at);
        }
        this.addPendingValuations(draft.id);
        this.auditEvent(draft.id, draft.posting);
        return;
      }
      if (source.currency !== purchase.currency) this.fail(`Receive the refund in an account in ${purchase.currency}`);
      const refundable = this.netPaid(purchase) - this.linkedTotal(purchase.id, 'REFUND_OF');
      if (draft.amount > refundable) this.fail(`Only ${formatMoney(refundable, purchase.currency)} can still be refunded`);
      this.insertEvent(
        {
          id: draft.id,
          type: 'REFUND',
          amount: draft.amount,
          currency: purchase.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? `Refund for ${purchase.description ?? 'purchase'}`,
        },
        at,
      );
      this.insertEntry(draft.id, source, 'CREDIT', draft.amount, null, at);
      this.setAllocations(draft.id, purchase.currency, this.proportional(purchase, draft.amount), at);
      this.addPendingValuations(draft.id);
      this.auditEvent(draft.id, draft.posting);
      this.insertLink(draft.id, purchase.id, 'REFUND_OF', null, at);
    });
  }

  /** Posts the difference as a linked correction. The original posting stays as it was. */
  correctPayment(draft: CorrectionDraft): string {
    return this.once(draft.id, (at) => {
      const purchase = this.purchase(draft.purchaseId);
      if (purchase.status !== 'POSTED') this.fail('Only a posted payment can be corrected');
      this.checkAmount(draft.corrected);
      const reason = clean(draft.reason) ?? this.fail('Enter a reason for the correction');
      const current = this.netPaid(purchase);
      const difference = draft.corrected - current;
      if (difference === 0) this.fail('The corrected amount matches the current amount');
      const entry = this.firstEntry(purchase.id);
      const source = this.usableSource(entry.payment_source_id);
      if (source.currency !== purchase.currency)
        this.fail('Corrections are only supported when the account currency matches the purchase');
      const amount = Math.abs(difference);
      const posting = { at: draft.at, posted: true };
      this.insertEvent(
        { id: draft.id, type: 'ADJUSTMENT', amount, currency: purchase.currency, posting, description: `Correction: ${reason}` },
        at,
      );
      this.insertEntry(draft.id, source, difference > 0 ? 'DEBIT' : 'CREDIT', amount, entry.payment_method_id, at);
      this.setAllocations(draft.id, purchase.currency, this.proportional(purchase, amount), at);
      this.addPendingValuations(draft.id);
      this.insertLink(draft.id, purchase.id, 'ADJUSTMENT_OF', reason, at);
      this.auditEvent(draft.id, posting, 'Correction posted');
      this.audit(M.ENTITY.transaction, purchase.id, 'UPDATED', {
        previous: { amountPaidMinor: current },
        next: { amountPaidMinor: draft.corrected, correctionId: draft.id },
        note: `Payment corrected: ${reason}`,
      });
      if (purchase.expense_id !== null) {
        const money = (minor: number): string => formatMoney(minor, purchase.currency);
        this.audit(M.ENTITY.expense, purchase.expense_id, 'UPDATED', {
          note: `Payment corrected from ${money(current)} to ${money(draft.corrected)}`,
        });
      }
    });
  }

  splitCategories(purchaseId: string, shares: readonly Share[]): void {
    this.write(() => {
      const purchase = this.purchase(purchaseId);
      const money = (minor: number): string => formatMoney(minor, purchase.currency);
      if (shares.length === 0) this.fail('Choose at least one category');
      if (new Set(shares.map(([id]) => id)).size !== shares.length) this.fail('Each category can appear once');
      if (shares.some(([, share]) => !(share > 0))) this.fail('Each share must be above zero');
      const sum = shares.reduce((total, [, share]) => total + share, 0);
      if (sum !== purchase.amount_minor) this.fail(`Shares total ${money(sum)}; they must equal ${money(purchase.amount_minor)}`);
      this.checkCategories(shares.map(([id]) => id));
      const at = this.clock();
      const summary = () =>
        this.allocations(purchaseId).map((row) => ({
          categoryId: row.category_id,
          amountMinor: row.amount_minor,
          currency: row.currency,
        }));
      const previous = summary();
      this.setAllocations(purchaseId, purchase.currency, shares, at);
      this.sql.run('DELETE FROM transaction_category WHERE transaction_id = ?', purchaseId);
      for (const [category_id] of shares) this.sql.insert('transaction_category', { transaction_id: purchaseId, category_id });
      if (purchase.expense_id !== null) {
        this.sql.run('DELETE FROM expense_category WHERE expense_id = ?', purchase.expense_id);
        for (const [category_id] of shares) this.sql.insert('expense_category', { expense_id: purchase.expense_id, category_id });
      }
      this.reallocateDependents(purchaseId, at);
      this.audit(M.ENTITY.transaction, purchaseId, 'UPDATED', { previous, next: summary(), note: 'Categories split' });
    });
  }

  // Transfers, repayments and standalone events --------------------------------------------------------------------------

  transfer(draft: TransferDraft): string {
    return this.once(draft.id, (at) => {
      if (draft.fromId === draft.toId) this.fail('Choose two different accounts');
      const from = this.usableSource(draft.fromId);
      const to = this.usableSource(draft.toId);
      this.checkAmount(draft.sent);
      this.checkAmount(draft.received);
      if (from.currency === to.currency && draft.sent !== draft.received) {
        this.fail('Both sides of a same-currency transfer must match. Record any fee separately.');
      }
      const methodId = this.resolveMethod(from, draft.methodId);
      this.insertEvent(
        {
          id: draft.id,
          type: 'TRANSFER',
          amount: draft.sent,
          currency: from.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? `Transfer to ${to.name}`,
        },
        at,
      );
      this.insertEntry(draft.id, from, 'DEBIT', draft.sent, methodId, at);
      this.insertEntry(draft.id, to, 'CREDIT', draft.received, null, at);
      if (from.currency !== to.currency) {
        this.insertConversion(draft.id, draft.sent, from.currency, draft.received, to.currency, draft.posting.at, 'Transfer');
      }
      this.auditEvent(draft.id, draft.posting);
      if (draft.fee !== null) {
        this.checkAmount(draft.fee);
        const feeId = newId();
        this.insertEvent(
          {
            id: feeId,
            type: 'BANK_FEE',
            amount: draft.fee,
            currency: from.currency,
            posting: draft.posting,
            description: 'Bank fee for transfer',
          },
          at,
        );
        this.insertEntry(feeId, from, 'DEBIT', draft.fee, methodId, at);
        this.addPendingValuations(feeId);
        this.insertLink(feeId, draft.id, 'FEE_FOR', null, at);
        this.auditEvent(feeId, draft.posting);
      }
    });
  }

  /** Debits the bank and credits the card once. Repaying a card is not spending. */
  payCreditCard(draft: CardPaymentDraft): string {
    return this.once(draft.id, (at) => {
      const bank = this.usableSource(draft.bankId);
      const card = this.usableSource(draft.cardId);
      if (card.balance_kind !== 'LIABILITY') this.fail('Choose a credit card to pay');
      if (bank.balance_kind !== 'ASSET') this.fail('Pay from an account that holds funds');
      if (bank.currency !== card.currency) this.fail('The bank account and card must use the same currency');
      this.checkAmount(draft.amount);
      this.insertEvent(
        {
          id: draft.id,
          type: 'PAYMENT',
          amount: draft.amount,
          currency: bank.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? `Payment to ${card.name}`,
        },
        at,
      );
      this.insertEntry(draft.id, bank, 'DEBIT', draft.amount, this.resolveMethod(bank, draft.methodId), at);
      this.insertEntry(draft.id, card, 'CREDIT', draft.amount, null, at);
      this.auditEvent(draft.id, draft.posting);
    });
  }

  recordStandalone(draft: StandaloneDraft): string {
    return this.once(draft.id, (at) => {
      if (!(STANDALONE_TYPES as readonly M.TxType[]).includes(draft.type)) {
        this.fail(`Use the dedicated page for a ${M.TX_TYPE[draft.type].toLowerCase()}`);
      }
      this.checkAmount(draft.amount);
      const source = this.usableSource(draft.sourceId);
      const methodId =
        draft.methodId === null && draft.direction === 'CREDIT' ? null : this.resolveMethod(source, draft.methodId);
      this.insertEvent(
        {
          id: draft.id,
          type: draft.type,
          amount: draft.amount,
          currency: source.currency,
          posting: draft.posting,
          description: clean(draft.description) ?? M.TX_TYPE[draft.type],
          notes: clean(draft.notes),
        },
        at,
      );
      this.insertEntry(draft.id, source, draft.direction, draft.amount, methodId, at);
      if (draft.categoryId !== null) {
        this.checkCategories([draft.categoryId]);
        this.sql.insert('transaction_category', { transaction_id: draft.id, category_id: draft.categoryId });
        this.setAllocations(draft.id, source.currency, [[draft.categoryId, draft.amount]], at);
      }
      if (SPENDING_TYPES.has(draft.type)) this.addPendingValuations(draft.id);
      this.auditEvent(draft.id, draft.posting);
    });
  }

  markPosted(id: string, postedAt: Instant): void {
    this.write(() => {
      const event = this.event(id);
      if (event.status === 'POSTED') return;
      if (event.status !== 'PENDING') this.fail('Only a pending transaction can be posted');
      if (this.entries(id).length === 0) this.fail('A posted event needs its account entries');
      const at = this.clock();
      this.sql.update('financial_transaction', id, { status: 'POSTED', posted_date: postedAt, updated_at: at });
      this.audit(M.ENTITY.transaction, id, 'UPDATED', {
        previous: { status: event.status },
        next: { status: 'POSTED', postedDate: postedAt },
        note: 'Posted',
      });
      if (event.expense_id !== null) {
        this.sql.run(
          "UPDATE expense SET status = 'COMPLETED', updated_at = ? WHERE id = ? AND status = 'ACTIVE'",
          at,
          event.expense_id,
        );
      }
    });
  }

  cancelPending(id: string): void {
    this.write(() => {
      const event = this.event(id);
      if (event.status !== 'PENDING') this.fail('Only a pending transaction can be cancelled');
      const at = this.clock();
      this.sql.update('financial_transaction', id, { status: 'CANCELLED', posted_date: null, updated_at: at });
      this.audit(M.ENTITY.transaction, id, 'UPDATED', {
        previous: { status: event.status },
        next: { status: 'CANCELLED' },
        note: 'Cancelled',
      });
      const root = this.cashbackRoot(id);
      if (root) this.reallocateCashback(root, at);
    });
  }

  // Links ---------------------------------------------------------------------------------------------------------------

  link(sourceId: string, targetId: string, type: M.LinkType, description: string | null): void {
    this.write(() => {
      if (sourceId === targetId) this.fail('A transaction cannot be linked to itself');
      const source = this.event(sourceId);
      this.event(targetId);
      if (type === 'CASHBACK_FOR') this.fail('Use Link cashback to link a reward to its purchase');
      if (type === 'REVERSAL_OF' && source.type !== 'REVERSAL') this.fail('Only a reversal can use that link');
      const existing = this.sql.all<M.LinkRow>(
        'SELECT * FROM transaction_relationship WHERE source_transaction_id = ?',
        sourceId,
      );
      if (existing.some((row) => row.target_transaction_id === targetId && row.type === type))
        this.fail('These transactions are already linked this way');
      if (type === 'REVERSAL_OF' && existing.some((row) => row.type === type))
        this.fail('A reversal can reverse only one transaction');
      const at = this.clock();
      this.insertLink(sourceId, targetId, type, clean(description), at);
      const root = this.cashbackRoot(sourceId);
      if (root) this.reallocateCashback(root, at);
    });
  }

  /** Removes a link. Neither transaction is deleted. */
  unlink(linkId: string): void {
    this.write(() => {
      const row = this.find<M.LinkRow>('transaction_relationship', linkId);
      if (!row) return;
      this.removeLink(row, 'Link removed');
      const root = this.cashbackRoot(row.source_transaction_id);
      if (root) this.reallocateCashback(root, this.clock());
    });
  }

  /** Saves what a posting is worth in another currency. Moves no money. */
  saveEquivalent(id: string, currency: string, equivalent: number): void {
    this.write(() => {
      const event = this.event(id);
      this.checkCurrency(currency);
      if (event.currency === currency) this.fail(`This transaction is already in ${currency}`);
      if (!(equivalent >= 0 && equivalent <= MAX_SAFE_MINOR)) this.fail('Enter a valid amount');
      const previous = this.sql.one<M.ValuationRow>(
        'SELECT * FROM budget_valuation WHERE transaction_id = ? AND budget_currency = ?',
        id,
        currency,
      );
      this.sql.insert(
        'budget_valuation',
        { transaction_id: id, budget_currency: currency, status: 'SAVED', equivalent_minor: equivalent },
        'OR REPLACE',
      );
      this.audit(M.ENTITY.transaction, id, 'UPDATED', {
        previous: { valuationStatus: previous?.status ?? 'PENDING', equivalentMinor: previous?.equivalent_minor ?? null },
        next: { valuationStatus: 'SAVED', equivalentMinor: equivalent, currency },
        note: `Saved ${currency} equivalent ${formatMoney(equivalent, currency)}`,
      });
    });
  }

  // Internals -----------------------------------------------------------------------------------------------------------

  /** Runs a write for a new event, or does nothing if the event is already there. */
  private once(id: string, action: (at: Instant) => void): string {
    return this.write(() => {
      if (!this.find('financial_transaction', id)) action(this.clock());
      return id;
    });
  }

  protected event(id: string): M.TxRow {
    return this.find<M.TxRow>('financial_transaction', id) ?? this.fail('That transaction no longer exists');
  }

  private purchase(id: string): M.TxRow {
    const event = this.event(id);
    return event.type === 'PURCHASE' ? event : this.fail('Choose a purchase');
  }

  protected entries(id: string): M.EntryRow[] {
    return this.sql.all('SELECT * FROM account_entry WHERE transaction_id = ? ORDER BY rowid', id);
  }

  private firstEntry(id: string): M.EntryRow {
    return this.entries(id)[0] ?? this.fail('That transaction has no account entry');
  }

  protected allocations(id: string): M.AllocationRow[] {
    return this.sql.all('SELECT * FROM category_allocation WHERE transaction_id = ? ORDER BY category_id', id);
  }

  private linkOf(sourceId: string, type: M.LinkType): M.LinkRow | undefined {
    return this.sql.one('SELECT * FROM transaction_relationship WHERE source_transaction_id = ? AND type = ?', sourceId, type);
  }

  /** Pending and posted events that point at a target with this link. */
  protected dependents(targetId: string, type: M.LinkType): M.TxRow[] {
    return this.sql
      .all<M.TxRow>(
        `SELECT t.* FROM financial_transaction t JOIN transaction_relationship r ON r.source_transaction_id = t.id
       WHERE r.target_transaction_id = ? AND r.type = ?`,
        targetId,
        type,
      )
      .filter(isLive);
  }

  private linkedTotal(targetId: string, type: M.LinkType): number {
    return this.dependents(targetId, type).reduce((sum, event) => sum + event.amount_minor, 0);
  }

  /** The purchase amount after posted corrections. */
  private netPaid(purchase: M.TxRow): number {
    return this.dependents(purchase.id, 'ADJUSTMENT_OF')
      .filter((event) => event.status === 'POSTED')
      .reduce(
        (sum, event) => sum + (this.firstEntry(event.id).direction === 'DEBIT' ? 1 : -1) * event.amount_minor,
        purchase.amount_minor,
      );
  }

  protected insertEvent(event: EventRow, at: Instant): void {
    this.sql.insert('financial_transaction', {
      id: event.id,
      external_transaction_id: null,
      type: event.type,
      status: event.posting.posted ? 'POSTED' : 'PENDING',
      amount_minor: event.amount,
      currency: event.currency,
      transaction_date: event.posting.at,
      posted_date: event.posting.posted ? event.posting.at : null,
      expense_id: event.expenseId ?? null,
      description: event.description,
      notes: event.notes ?? null,
      created_at: at,
      updated_at: at,
      archived_at: null,
    });
  }

  private insertEntry(
    transactionId: string,
    source: M.SourceRow,
    direction: M.Direction,
    amount: number,
    methodId: string | null,
    at: Instant,
  ): void {
    this.sql.insert('account_entry', {
      id: newId(),
      transaction_id: transactionId,
      payment_source_id: source.id,
      direction,
      amount_minor: amount,
      currency: source.currency,
      payment_method_id: methodId,
      created_at: at,
      updated_at: at,
    });
  }

  private insertConversion(
    id: string,
    original: number,
    originalCurrency: string,
    converted: number,
    convertedCurrency: string,
    date: Instant,
    origin: string,
  ): void {
    this.sql.insert('account_conversion', {
      transaction_id: id,
      original_amount_minor: original,
      original_currency: originalCurrency,
      converted_amount_minor: converted,
      converted_currency: convertedCurrency,
      exchange_rate: exchangeRate(original, originalCurrency, converted, convertedCurrency),
      conversion_date: date,
      conversion_source: origin,
    });
  }

  private auditEvent(id: string, posting: Posting, text = note(posting)): void {
    const event = this.event(id);
    this.audit(M.ENTITY.transaction, id, 'CREATED', {
      next: {
        type: event.type,
        status: event.status,
        amountMinor: event.amount_minor,
        currency: event.currency,
        transactionDate: event.transaction_date,
        postedDate: event.posted_date,
        entries: this.entries(id).map((entry) => ({
          sourceId: entry.payment_source_id,
          direction: entry.direction,
          amountMinor: entry.amount_minor,
          currency: entry.currency,
          methodId: entry.payment_method_id,
        })),
      },
      note: text,
    });
  }

  private insertLink(sourceId: string, targetId: string, type: M.LinkType, description: string | null, at: Instant): void {
    if (type !== 'RELATED_TO' && this.reaches(targetId, sourceId)) this.fail('That link would create a loop');
    const id = newId();
    this.sql.insert('transaction_relationship', {
      id,
      source_transaction_id: sourceId,
      target_transaction_id: targetId,
      type,
      description,
      created_at: at,
      updated_at: at,
    });
    const next = { linkId: id, type, source: sourceId, target: targetId };
    for (const end of [sourceId, targetId])
      this.audit(M.ENTITY.transaction, end, 'RELATIONSHIP_CREATED', { next, note: `${M.LINK_TYPE[type]} linked` });
  }

  private removeLink(row: M.LinkRow, text: string): void {
    this.sql.run('DELETE FROM transaction_relationship WHERE id = ?', row.id);
    const previous = { linkId: row.id, type: row.type, source: row.source_transaction_id, target: row.target_transaction_id };
    for (const end of [row.source_transaction_id, row.target_transaction_id]) {
      this.audit(M.ENTITY.transaction, end, 'RELATIONSHIP_REMOVED', { previous, note: text });
    }
  }

  private reaches(from: string, to: string): boolean {
    const seen = new Set([from]);
    for (const id of seen) {
      if (id === to) return true;
      const next = this.sql.all<{ id: string }>(
        "SELECT target_transaction_id AS id FROM transaction_relationship WHERE source_transaction_id = ? AND type <> 'RELATED_TO'",
        id,
      );
      for (const row of next) seen.add(row.id);
    }
    return false;
  }

  protected override setAllocations(transactionId: string, currency: string, shares: readonly Share[], at: Instant): void {
    this.sql.run('DELETE FROM category_allocation WHERE transaction_id = ?', transactionId);
    for (const [category_id, amount_minor] of shares) {
      if (amount_minor <= 0) continue;
      this.sql.insert('category_allocation', {
        id: newId(),
        transaction_id: transactionId,
        category_id,
        currency,
        amount_minor,
        created_at: at,
        updated_at: at,
      });
    }
  }

  /** Divides an amount by the category shares of a purchase. */
  protected proportional(purchase: M.TxRow, amount: number, currency = purchase.currency): Share[] {
    const base = this.allocations(purchase.id)
      .filter((row) => row.currency === currency)
      .map((row): Share => [row.category_id, row.amount_minor]);
    return base.length === 0 ? [] : allocate(amount, base);
  }

  protected override reallocateDependents(purchaseId: string, at: Instant): void {
    const purchase = this.event(purchaseId);
    for (const cashback of this.linkedEvents(purchaseId, 'CASHBACK_FOR')) this.reallocateCashback(cashback.id, at);
    for (const type of ['REFUND_OF', 'ADJUSTMENT_OF'] as const) {
      for (const event of this.linkedEvents(purchaseId, type)) {
        if (event.currency === purchase.currency)
          this.setAllocations(event.id, event.currency, this.proportional(purchase, event.amount_minor), at);
      }
    }
  }

  private linkedEvents(targetId: string, type: M.LinkType): M.TxRow[] {
    return this.sql.all(
      `SELECT t.* FROM financial_transaction t JOIN transaction_relationship r ON r.source_transaction_id = t.id
       WHERE r.target_transaction_id = ? AND r.type = ?`,
      targetId,
      type,
    );
  }

  /**
   * Shares a reward by its purchase's categories, then takes each reversal from what remains, in posting order. A
   * reversal of everything left takes those exact shares. An unlinked reward has no category shares.
   */
  protected reallocateCashback(cashbackId: string, at: Instant): void {
    const cashback = this.event(cashbackId);
    const purchaseId = this.linkOf(cashbackId, 'CASHBACK_FOR')?.target_transaction_id;
    const shares =
      purchaseId === undefined ? [] : this.proportional(this.event(purchaseId), cashback.amount_minor, cashback.currency);
    this.setAllocations(cashbackId, cashback.currency, shares, at);
    const when = (event: M.TxRow): string => event.posted_date ?? event.transaction_date;
    const reversals = this.dependents(cashbackId, 'REVERSAL_OF').sort((a, b) => compare(when(a), when(b)) || compare(a.id, b.id));
    let remaining: readonly Share[] = shares;
    for (const reversal of reversals) {
      const left = remaining.reduce((sum, [, share]) => sum + share, 0);
      const taken = left === 0 ? [] : reversal.amount_minor >= left ? remaining : allocate(reversal.amount_minor, remaining);
      this.setAllocations(reversal.id, reversal.currency, taken, at);
      const by = new Map(taken);
      remaining = remaining.map(([id, share]): Share => [id, share - (by.get(id) ?? 0)]);
    }
  }

  protected cashbackRoot(id: string): string | undefined {
    const event = this.event(id);
    if (event.type === 'CASHBACK') return id;
    if (event.type !== 'REVERSAL') return undefined;
    const target = this.linkOf(id, 'REVERSAL_OF')?.target_transaction_id;
    return target !== undefined && this.event(target).type === 'CASHBACK' ? target : undefined;
  }

  /** Marks the currencies, of reports and active budgets, that this event has no value in yet. */
  private addPendingValuations(id: string): void {
    this.sql.run(
      `INSERT OR IGNORE INTO budget_valuation(transaction_id, budget_currency, status, equivalent_minor)
       SELECT t.id, c.currency, 'PENDING', NULL FROM financial_transaction t,
         (SELECT value AS currency FROM app_setting WHERE key = 'reporting_currency'
          UNION SELECT currency FROM budget WHERE is_active = 1 AND archived_at IS NULL) c
       WHERE t.id = ? AND c.currency <> t.currency
         AND NOT EXISTS (SELECT 1 FROM account_entry e WHERE e.transaction_id = t.id AND e.currency = c.currency)`,
      id,
    );
  }
}
