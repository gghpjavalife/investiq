import { createReducer, on } from '@ngrx/store';
import {
  EquityThesisBatchResult,
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  JevEligibilitySettings,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerRow,
  ScannerPipelineResponse,
  ScannerResult,
} from '../model/equity-scanner.models';
import * as actions from './equity-scanner.actions';

const mergeThesisResults = (
  current: readonly EquityThesisBatchResult[],
  incoming: readonly EquityThesisBatchResult[],
): EquityThesisBatchResult[] => {
  const results = new Map(
    current.map((result) => [
      result.instrumentKey.trim().toUpperCase().replace(/:/g, '|'),
      result,
    ]),
  );
  incoming.forEach((result) =>
    results.set(result.instrumentKey.trim().toUpperCase().replace(/:/g, '|'), result),
  );
  return [...results.values()];
};

const mergePublishedRows = (
  current: readonly PublishedEquityScannerRow[],
  incoming: readonly PublishedEquityScannerRow[],
): PublishedEquityScannerRow[] => {
  const rows = new Map(
    current.map((row) => [row.instrumentKey.trim().toUpperCase().replace(/:/g, '|'), row]),
  );
  incoming.forEach((row) =>
    rows.set(row.instrumentKey.trim().toUpperCase().replace(/:/g, '|'), row),
  );
  return [...rows.values()];
};

export interface EquityScannerState {
  results: ScannerResult[];
  loading: boolean;
  error: string | null;
  stale: boolean;
  pipeline: ScannerPipelineResponse | null;
  catalog: PublishedEquityScannerCatalog | null;
  publishedRows: PublishedEquityScannerRow[];
  publishedRowsStatus: string | null;
  publishedRowsBatchId: string | null;
  publishedRowsMessage: string | null;
  snapshotLoading: boolean;
  snapshotError: string | null;
  jevSettings: JevEligibilitySettings;
  thesisResults: EquityThesisBatchResult[];
  thesisFailures: { instrumentKey: string; message: string }[];
  thesisLoading: boolean;
  thesisError: string | null;
}

export const initialEquityScannerState: EquityScannerState = {
  results: [],
  loading: false,
  error: null,
  stale: false,
  pipeline: null,
  catalog: null,
  publishedRows: [],
  publishedRowsStatus: null,
  publishedRowsBatchId: null,
  publishedRowsMessage: null,
  snapshotLoading: false,
  snapshotError: null,
  jevSettings: { ...DEFAULT_JEV_ELIGIBILITY_SETTINGS },
  thesisResults: [],
  thesisFailures: [],
  thesisLoading: false,
  thesisError: null,
};

export const equityScannerReducer = createReducer(
  initialEquityScannerState,
  on(actions.scanEquities, (state) => ({ ...state, loading: true, error: null })),
  on(actions.scanEquitiesSuccess, (state, { results }) => ({
    ...state,
    results,
    loading: false,
    stale: false,
  })),
  on(actions.equityScannerFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message,
    stale: state.results.length > 0,
  })),
  on(actions.runScannerPipeline, (state) => ({ ...state, loading: true, error: null })),
  on(actions.runScannerPipelineSuccess, (state, { pipeline }) => ({
    ...state,
    pipeline,
    results: pipeline.rankedResults,
    loading: false,
    stale: false,
  })),
  on(actions.loadPublishedCatalog, (state) => ({
    ...state,
    snapshotLoading: true,
    snapshotError: null,
  })),
  on(actions.loadPublishedRows, (state) => ({
    ...state,
    snapshotLoading: true,
    snapshotError: null,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
  })),
  on(actions.updateJevSettings, (state, { settings }) => {
    if (JSON.stringify(state.jevSettings) === JSON.stringify(settings)) {
      return state;
    }
    return {
      ...state,
      jevSettings: { ...settings },
      publishedRows: [],
      publishedRowsStatus: null,
      publishedRowsBatchId: null,
      publishedRowsMessage: null,
      snapshotError: null,
      thesisResults: [],
      thesisFailures: [],
      thesisError: null,
    };
  }),
  on(actions.clearPublishedRows, (state) => ({
    ...state,
    publishedRows: [],
    publishedRowsStatus: null,
    publishedRowsBatchId: null,
    publishedRowsMessage: null,
    snapshotLoading: false,
    snapshotError: null,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
  })),
  on(actions.loadPublishedCatalogSuccess, (state, { catalog }) => ({
    ...state,
    catalog,
    snapshotLoading: false,
  })),
  on(actions.loadPublishedRowsSuccess, (state, { response }) => {
    const sameBatch =
      response.batchId !== null && state.publishedRowsBatchId === response.batchId;
    const unavailableWithoutBatch =
      response.batchId === null &&
      ['UNAVAILABLE', 'NO_SNAPSHOT'].includes(response.status) &&
      state.publishedRows.length > 0;
    const preserveRows = sameBatch || unavailableWithoutBatch;
    return {
      ...state,
      publishedRows: preserveRows
        ? mergePublishedRows(state.publishedRows, response.rows)
        : response.rows,
      publishedRowsStatus: response.status,
      publishedRowsBatchId: response.batchId ?? (preserveRows ? state.publishedRowsBatchId : null),
      publishedRowsMessage: response.message,
      snapshotLoading: false,
      thesisResults: [],
      thesisFailures: [],
      thesisError: null,
    };
  }),
  on(actions.publishedSnapshotFailure, (state, { message }) => ({
    ...state,
    snapshotLoading: false,
    snapshotError: message,
  })),
  on(actions.runEquityThesisBatch, (state) => ({
    ...state,
    thesisLoading: true,
    thesisError: null,
    thesisFailures: [],
  })),
  on(actions.runEquityThesisBatchSuccess, (state, { response }) => ({
    ...state,
    thesisLoading: false,
    thesisResults: mergeThesisResults(state.thesisResults, response.results),
    thesisFailures: response.failures,
  })),
  on(actions.equityThesisBatchFailure, (state, { message }) => ({
    ...state,
    thesisLoading: false,
    thesisError: message,
  })),
);
