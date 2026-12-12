import { createFeatureSelector, createSelector } from '@ngrx/store';
import { EquityScannerState } from './equity-scanner.reducer';

export const selectEquityScannerState =
  createFeatureSelector<EquityScannerState>('equityScanner');

export const selectScannerResults =
  createSelector(selectEquityScannerState, state => state.results);
export const selectScannerLoading =
  createSelector(selectEquityScannerState, state => state.loading);
export const selectScannerError =
  createSelector(selectEquityScannerState, state => state.error);
export const selectScannerStale =
  createSelector(selectEquityScannerState, state => state.stale);
export const selectScannerPipeline =
  createSelector(selectEquityScannerState, state => state.pipeline);
