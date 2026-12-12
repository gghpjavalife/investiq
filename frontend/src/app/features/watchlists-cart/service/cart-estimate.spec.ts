import { formatCartEstimate, formatCartTotals } from './cart-estimate';

describe('cart decimal estimates', () => {
  it('calculates decimal products and rounds half away from zero to display cents', () => {
    expect(formatCartEstimate(3, 0.1)).toBe('0.30');
    expect(formatCartEstimate(1, 1.005)).toBe('1.01');
    expect(formatCartEstimate(-1, 0.005)).toBe('0.01');
    expect(formatCartEstimate(0, 10)).toBe('0.00');
    expect(formatCartEstimate(100_000_000, 0.00000001)).toBe('1.00');
    expect(formatCartEstimate(1, 1234567.89)).toBe('1,234,567.89');
    expect(formatCartEstimate(1, Number.NaN)).toBeNull();
  });

  it('sums buy and sell estimates before rounding totals for display', () => {
    expect(formatCartTotals([
      { quantity: 1, price: 0.1 },
      { quantity: 2, price: 0.2 },
      { quantity: -1, price: 1.005 }
    ])).toEqual({
      buys: '0.50',
      sells: '1.01',
      net: '-0.51'
    });
    expect(formatCartTotals([
      { quantity: 1, price: 0.005 },
      { quantity: 1, price: 0.005 }
    ])).toEqual({
      buys: '0.01',
      sells: '0.00',
      net: '0.01'
    });
  });

  it('retains the zero-total contract and rejects missing prices', () => {
    expect(formatCartTotals([{ quantity: 0, price: 10 }])).toEqual({
      buys: '0.00',
      sells: '0.00',
      net: '0.00'
    });
    expect(formatCartTotals([{ quantity: 1, price: null }])).toBeNull();
  });
});
