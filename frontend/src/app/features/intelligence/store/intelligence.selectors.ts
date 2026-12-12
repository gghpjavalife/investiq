import { createFeatureSelector, createSelector } from '@ngrx/store';
import { IntelligenceState } from './intelligence.reducer';

export const selectIntelligenceState =
  createFeatureSelector<IntelligenceState>('intelligence');

export const selectIntelligenceResponse = createSelector(
  selectIntelligenceState,
  state => state.response
);
export const selectIntelligenceLoading = createSelector(
  selectIntelligenceState,
  state => state.loading
);
export const selectIntelligenceError = createSelector(
  selectIntelligenceState,
  state => state.error
);
export const selectIntelligenceStale = createSelector(
  selectIntelligenceState,
  state => state.stale
);
