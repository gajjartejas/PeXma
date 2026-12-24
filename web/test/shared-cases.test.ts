import { describe, expect, it } from 'vitest';
import { allocate, formatMoney, lineTotal, parseMoney } from '../src/money.js';
import { cases, Runner } from './scenarios.js';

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

describe('shared ledger scenarios', () => {
  it.each(cases.scenarios)('$name', (scenario) => {
    Runner.play(scenario, true);
  });
});
