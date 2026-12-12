import { describe, expect, it } from 'vitest';
import { researchTradeSuccess } from './trading.actions';
import { initialTradingState, tradingReducer } from './trading.reducer';

describe('tradingReducer', () => {
  it('stores trade research and quantity', () => {
    const state = tradingReducer(initialTradingState, researchTradeSuccess({
      research: {
        ticker: 'RELIANCE',
        currentPrice: 110,
        entryPrice: 100,
        targetPrice: 120,
        stopLoss: 90,
        riskRewardRatio: 2,
        confidenceScore: 80,
        holdingPeriod: '2-6 weeks',
        quantity: 2,
        valid: true
      }
    }));

    expect(state.research?.riskRewardRatio).toBe(2);
    expect(state.research?.quantity).toBe(2);
  });
});
