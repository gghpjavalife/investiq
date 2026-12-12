import { createReducer, on } from '@ngrx/store';
import { ScannerPipelineResponse, ScannerResult } from '../model/equity-scanner.models';
import * as actions from './equity-scanner.actions';

export interface EquityScannerState {
  results: ScannerResult[];
  loading: boolean;
  error: string | null;
  stale: boolean;
  pipeline: ScannerPipelineResponse | null;
}

export const initialEquityScannerState: EquityScannerState = {
  results: [],
  loading: false,
  error: null,
  stale: false,
  pipeline: null
};

export const equityScannerReducer = createReducer(
  initialEquityScannerState,
  on(actions.scanEquities, state => ({ ...state, loading: true, error: null })),
  on(actions.scanEquitiesSuccess, (state, { results }) => ({
    ...state,
    results,
    loading: false,
    stale: false
  })),
  on(actions.equityScannerFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message,
    stale: state.results.length > 0
  })),
  on(actions.runScannerPipeline, state => ({ ...state, loading: true, error: null })),
  on(actions.runScannerPipelineSuccess, (state, { pipeline }) => ({
    ...state,
    pipeline,
    results: pipeline.rankedResults,
    loading: false,
    stale: false
  }))
);
