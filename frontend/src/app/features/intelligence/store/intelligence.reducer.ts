import { createReducer, on } from '@ngrx/store';
import { IntelligenceResponse } from '../model/intelligence.models';
import * as actions from './intelligence.actions';

export interface IntelligenceState {
  response: IntelligenceResponse | null;
  loading: boolean;
  error: string | null;
  stale: boolean;
}

export const initialIntelligenceState: IntelligenceState = {
  response: null,
  loading: false,
  error: null,
  stale: false
};

export const intelligenceReducer = createReducer(
  initialIntelligenceState,
  on(actions.analyzeIntelligence, state => ({
    ...state,
    loading: true,
    error: null
  })),
  on(actions.analyzeIntelligenceSuccess, (state, { response }) => ({
    ...state,
    response,
    loading: false,
    error: null,
    stale: false
  })),
  on(actions.analyzeIntelligenceFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message,
    stale: state.response !== null
  }))
);
