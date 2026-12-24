import { createFeatureSelector, createSelector } from '@ngrx/store';
import { PortfolioState } from './portfolio.reducer';

export const selectPortfolioState =
  createFeatureSelector<PortfolioState>('portfolio');

export const selectPortfolioHoldings =
  createSelector(selectPortfolioState, state => state.holdings);
export const selectPortfolioSnapshotSource = createSelector(
  selectPortfolioState,
  state => ({
    broker: state.sourceBroker,
    accountIdentifier: state.sourceAccountIdentifier
  })
);
export const selectCalculatedHoldings =
  createSelector(selectPortfolioState, state => state.calculatedHoldings);
export const selectPortfolioLoading =
  createSelector(selectPortfolioState, state => state.loading);
export const selectPortfolioError =
  createSelector(selectPortfolioState, state => state.error);
export const selectPortfolioSummary =
  createSelector(selectPortfolioState, state => ({
    grossExposure: state.grossExposure,
    netMarketValue: state.netMarketValue,
    investedValue: state.investedValue,
    profitLoss: state.profitLoss,
    returnPercentage: state.returnPercentage
  }));
