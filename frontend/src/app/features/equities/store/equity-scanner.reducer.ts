import { createReducer, on } from '@ngrx/store';
import {
  EquityThesisBatchResult,
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  EquityReadSource,
  EquityScannerDetails,
  EquitySummaryPage,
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
  catalogLoading: boolean;
  catalogError: string | null;
  readSource: EquityReadSource | null;
  investiqSummary: EquitySummaryPage | null;
  investiqSummaryLoading: boolean;
  investiqSummaryError: string | null;
  investiqDetails: Record<string, EquityScannerDetails>;
  investiqDetailsLoading: Readonly<Record<string, boolean>>;
  investiqDetailErrors: Record<string, string>;
  investiqCsvExportLoading: boolean;
  investiqCsvExport: { rows: PublishedEquityScannerRow[]; requestId: number } | null;
  investiqCsvExportError: string | null;
  publishedRows: PublishedEquityScannerRow[];
  publishedRowsStatus: string | null;
  publishedRowsBatchId: string | null;
  publishedRowsMessage: string | null;
  publishedRowsRequestedInstrumentKeys: string[];
  publishedRowsRequestedBatchId: string | null;
  publishedRowsRequestedJevSettings: JevEligibilitySettings | null;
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
  catalogLoading: false,
  catalogError: null,
  readSource: 'legacy',
  investiqSummary: null,
  investiqSummaryLoading: false,
  investiqSummaryError: null,
  investiqDetails: {},
  investiqDetailsLoading: {},
  investiqDetailErrors: {},
  investiqCsvExportLoading: false,
  investiqCsvExport: null,
  investiqCsvExportError: null,
  publishedRows: [],
  publishedRowsStatus: null,
  publishedRowsBatchId: null,
  publishedRowsMessage: null,
  publishedRowsRequestedInstrumentKeys: [],
  publishedRowsRequestedBatchId: null,
  publishedRowsRequestedJevSettings: null,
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
    catalogLoading: true,
    catalogError: null,
    snapshotError: null,
  })),
  on(actions.loadEquityReadSourceSuccess, (state, { source }) => ({
    ...state,
    readSource: source,
    snapshotError: null,
  })),
  on(actions.loadInvestiqSummaries, (state) => ({
    ...state,
    publishedRows: [],
    publishedRowsStatus: null,
    investiqSummaryLoading: true,
    investiqSummaryError: null,
    snapshotError: null,
  })),
  on(actions.loadInvestiqSummariesSuccess, (state, { response }) => ({
    ...state,
    investiqSummary: response,
    publishedRows: response.rows,
    publishedRowsStatus: response.status,
    publishedRowsBatchId: response.publicationId,
    publishedRowsMessage: null,
    investiqSummaryLoading: false,
    investiqSummaryError: null,
  })),
  on(actions.loadInvestiqSummariesFailure, (state, { message }) => ({
    ...state,
    investiqSummaryLoading: false,
    investiqSummaryError: message,
  })),
  on(actions.loadInvestiqDetails, (state, { instrumentKey, publicationId }) => {
    const key = `${publicationId}:${instrumentKey}`;
    return {
      ...state,
      investiqDetailsLoading: { ...state.investiqDetailsLoading, [key]: true },
      investiqDetailErrors: Object.fromEntries(
        Object.entries(state.investiqDetailErrors).filter(([entry]) => entry !== key),
      ),
    };
  }),
  on(actions.loadInvestiqDetailsSuccess, (state, { response }) => {
    const key = `${response.publicationId}:${response.row.instrumentKey}`;
    const loading = { ...state.investiqDetailsLoading };
    delete loading[key];
    return {
      ...state,
      investiqDetails: { ...state.investiqDetails, [key]: response },
      investiqDetailsLoading: loading,
    };
  }),
  on(actions.loadInvestiqDetailsFailure, (state, { instrumentKey, publicationId, message }) => {
    const key = `${publicationId}:${instrumentKey}`;
    const loading = { ...state.investiqDetailsLoading };
    delete loading[key];
    return {
      ...state,
      investiqDetailsLoading: loading,
      investiqDetailErrors: { ...state.investiqDetailErrors, [key]: message },
    };
  }),
  on(actions.exportInvestiqCsv, (state) => ({
    ...state,
    investiqCsvExportLoading: true,
    investiqCsvExport: null,
    investiqCsvExportError: null,
  })),
  on(actions.exportInvestiqCsvSuccess, (state, { rows, requestId }) => ({
    ...state,
    investiqCsvExportLoading: false,
    investiqCsvExport: { rows, requestId },
    investiqCsvExportError: null,
  })),
  on(actions.exportInvestiqCsvFailure, (state, { message }) => ({
    ...state,
    investiqCsvExportLoading: false,
    investiqCsvExport: null,
    investiqCsvExportError: message,
  })),
  on(actions.clearInvestiqCsvExport, (state) => ({
    ...state,
    investiqCsvExportLoading: false,
    investiqCsvExport: null,
    investiqCsvExportError: null,
  })),
  on(actions.loadPublishedRows, (state, { instrumentKeys, jevSettings }) => ({
    ...state,
    snapshotLoading: true,
    snapshotError: null,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
    publishedRowsRequestedInstrumentKeys: [
      ...new Set(
        instrumentKeys.map((key) => key.trim().toUpperCase().replace(/:/g, '|')),
      ),
    ].sort(),
    publishedRowsRequestedBatchId: state.catalog?.batchId ?? null,
    publishedRowsRequestedJevSettings: { ...jevSettings },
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
      publishedRowsRequestedInstrumentKeys: [],
      publishedRowsRequestedBatchId: null,
      publishedRowsRequestedJevSettings: null,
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
    publishedRowsRequestedInstrumentKeys: [],
    publishedRowsRequestedBatchId: null,
    publishedRowsRequestedJevSettings: null,
    snapshotLoading: false,
    snapshotError: null,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
  })),
  on(actions.loadPublishedCatalogSuccess, (state, { catalog }) => ({
    ...state,
    catalog,
    catalogLoading: false,
    catalogError: null,
  })),
  on(actions.loadPublishedCatalogFailure, (state, { message }) => ({
    ...state,
    catalogLoading: false,
    catalogError: message,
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
