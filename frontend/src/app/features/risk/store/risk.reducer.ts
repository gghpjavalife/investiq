import { createReducer, on } from '@ngrx/store';
import { RiskAssessmentResponse } from '../model/risk.models';
import * as actions from './risk.actions';

export interface RiskState {
  assessment: RiskAssessmentResponse | null;
  loading: boolean;
  error: string | null;
  stale: boolean;
}

export const initialRiskState: RiskState = {
  assessment: null,
  loading: false,
  error: null,
  stale: false
};

export const riskReducer = createReducer(
  initialRiskState,
  on(actions.assessRisk, state => ({ ...state, loading: true, error: null })),
  on(actions.assessRiskSuccess, (state, { assessment }) => ({
    ...state,
    assessment,
    loading: false,
    stale: false
  })),
  on(actions.assessRiskFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message,
    stale: state.assessment !== null
  }))
);
