import { createFeatureSelector, createSelector } from '@ngrx/store';
import { MutualFundsState } from './mutual-funds.reducer';

export const selectMutualFundsState =
  createFeatureSelector<MutualFundsState>('mutualFunds');
export const selectMutualFundSummary = createSelector(
  selectMutualFundsState,
  state => state.summary
);
