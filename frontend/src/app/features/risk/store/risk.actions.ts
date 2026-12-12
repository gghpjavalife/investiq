import { createAction, props } from '@ngrx/store';
import { RiskAssessmentResponse, RiskCandidate } from '../model/risk.models';

export interface RiskAssessmentParams {
  now: string;
  realizedDailyLossPct: number;
  activePositionsCount: number;
  cashBalance: number;
  maxAllocationPct: number;
  enabledRules: number[];
  sectorHoldings: string[];
  candidates: RiskCandidate[];
}

export const assessRisk = createAction(
  '[Risk] Assess',
  props<{ params: RiskAssessmentParams }>()
);
export const assessRiskSuccess = createAction(
  '[Risk] Assess Success',
  props<{ assessment: RiskAssessmentResponse }>()
);
export const assessRiskFailure = createAction(
  '[Risk] Failure',
  props<{ message: string }>()
);
