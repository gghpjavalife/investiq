import { createFeatureSelector, createSelector } from '@ngrx/store';
import { TradingState } from './trading.reducer';

export const selectTradingState = createFeatureSelector<TradingState>('trading');
export const selectTradeResearch =
  createSelector(selectTradingState, state => state.research);
export const selectTradingLoading =
  createSelector(selectTradingState, state => state.loading);
export const selectTradingError =
  createSelector(selectTradingState, state => state.error);
export const selectTradingStale =
  createSelector(selectTradingState, state => state.stale);
