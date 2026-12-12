import { createFeatureSelector, createSelector } from '@ngrx/store';
import { RiskState } from './risk.reducer';

export const selectRiskState = createFeatureSelector<RiskState>('risk');
export const selectRiskAssessment =
  createSelector(selectRiskState, state => state.assessment);
export const selectRiskLoading =
  createSelector(selectRiskState, state => state.loading);
export const selectRiskError =
  createSelector(selectRiskState, state => state.error);
export const selectRiskStale =
  createSelector(selectRiskState, state => state.stale);
