import { describe, expect, it } from 'vitest';
import { calculatePortfolioSuccess, clearPortfolio } from './portfolio.actions';
import { initialPortfolioState, portfolioReducer } from './portfolio.reducer';

describe('portfolioReducer', () => {
  it('stores calculated portfolio summary and holdings', () => {
    const state = portfolioReducer(initialPortfolioState, calculatePortfolioSuccess({
      portfolio: {
        grossExposure: 1200,
        netMarketValue: 1200,
        investedValue: 1000,
        profitLoss: 200,
        returnPercentage: 20,
        holdings: [{
          symbol: 'AAA',
          quantity: 10,
          averageCost: 100,
          marketPrice: 120,
          marketValue: 1200,
          profitLoss: 200,
          returnPercentage: 20,
          allocationPercentage: 100
        }]
      }
    }));

    expect(state.grossExposure).toBe(1200);
    expect(state.calculatedHoldings).toHaveLength(1);
  });

  it('clears personal holdings and calculations when the storage scope changes', () => {
    const state = portfolioReducer(
      {
        ...initialPortfolioState,
        holdings: [{
          symbol: 'AAA',
          quantity: 1,
          averageCost: 100,
          marketPrice: 100
        }],
        grossExposure: 100,
        error: 'stale'
      },
      clearPortfolio()
    );

    expect(state).toEqual(initialPortfolioState);
  });
});
