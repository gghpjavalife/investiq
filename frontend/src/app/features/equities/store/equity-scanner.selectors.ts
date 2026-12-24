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
export const selectEquityReadSource = createSelector(
  selectEquityScannerState,
  (state) => state.readSource,
);
export const selectInvestiqSummaryTotal = createSelector(
  selectEquityScannerState,
  (state) => state.investiqSummary?.total ?? 0,
);
export const selectInvestiqSummaryLoading = createSelector(
  selectEquityScannerState,
  (state) => state.investiqSummaryLoading,
);
export const selectInvestiqSummary = createSelector(
  selectEquityScannerState,
  (state) => state.investiqSummary,
);
export const selectInvestiqDetails = createSelector(
  selectEquityScannerState,
  (state) => state.investiqDetails,
);
export const selectInvestiqDetailsLoading = createSelector(
  selectEquityScannerState,
  (state) => state.investiqDetailsLoading,
);
export const selectInvestiqDetailErrors = createSelector(
  selectEquityScannerState,
  (state) => state.investiqDetailErrors,
);
export const selectInvestiqCsvExport = createSelector(
  selectEquityScannerState,
  (state) => state.investiqCsvExport,
);
export const selectInvestiqCsvExportError = createSelector(
  selectEquityScannerState,
  (state) => state.investiqCsvExportError,
);
export const selectInvestiqCsvExportLoading = createSelector(
  selectEquityScannerState,
  (state) => state.investiqCsvExportLoading,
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
export const selectPublishedRowsRequestedInstrumentKeys = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsRequestedInstrumentKeys,
);
export const selectPublishedRowsRequestedBatchId = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsRequestedBatchId,
);
export const selectPublishedRowsRequestedJevSettings = createSelector(
  selectEquityScannerState,
  (state) => state.publishedRowsRequestedJevSettings,
);
export const selectJevSettings = createSelector(
  selectEquityScannerState,
  (state) => state.jevSettings,
);
export const selectSnapshotLoading = createSelector(
  selectEquityScannerState,
  (state) => state.snapshotLoading || state.catalogLoading || state.investiqSummaryLoading,
);
export const selectSnapshotError = createSelector(
  selectEquityScannerState,
  (state) => state.investiqSummaryError ?? state.catalogError ?? state.snapshotError,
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
