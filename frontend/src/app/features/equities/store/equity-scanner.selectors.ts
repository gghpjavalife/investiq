import { createFeatureSelector, createSelector } from '@ngrx/store';
import { EquityScannerState } from './equity-scanner.reducer';

export const selectEquityScannerState = createFeatureSelector<EquityScannerState>('equityScanner');

export const selectScannerResults = createSelector(
  selectEquityScannerState,
  (state) => state.results,
);
export const selectScannerLoading = createSelector(
  selectEquityScannerState,
  (state) => state.loading,
);
export const selectScannerError = createSelector(selectEquityScannerState, (state) => state.error);
export const selectScannerStale = createSelector(selectEquityScannerState, (state) => state.stale);
export const selectScannerPipeline = createSelector(
  selectEquityScannerState,
  (state) => state.pipeline,
);
export const selectPublishedCatalog = createSelector(
  selectEquityScannerState,
  (state) => state.catalog,
);
export const selectPublishedRows = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRows,
);
export const selectPublishedRowsStatus = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsStatus,
);
export const selectPublishedRowsBatchId = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsBatchId,
);
export const selectPublishedRowsMessage = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsMessage,
);
export const selectJevSettings = createSelector(
  selectEquityScannerState,
  (state) => state.jevSettings,
);
export const selectSnapshotLoading = createSelector(
  selectEquityScannerState,
  (state) => state.snapshotLoading,
);
export const selectSnapshotError = createSelector(
  selectEquityScannerState,
  (state) => state.snapshotError,
);
export const selectEquityThesisResults = createSelector(
  selectEquityScannerState,
  (state) => state.thesisResults,
);
export const selectEquityThesisFailures = createSelector(
  selectEquityScannerState,
  (state) => state.thesisFailures,
);
export const selectEquityThesisLoading = createSelector(
  selectEquityScannerState,
  (state) => state.thesisLoading,
);
export const selectEquityThesisError = createSelector(
  selectEquityScannerState,
  (state) => state.thesisError,
);
