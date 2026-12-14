import { createReducer, on } from '@ngrx/store';
import {
  EquityThesisBatchResult,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerRow,
  ScannerPipelineResponse,
  ScannerResult,
} from '../model/equity-scanner.models';
import * as actions from './equity-scanner.actions';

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
    publishedRows: [],
    publishedRowsStatus: null,
    publishedRowsBatchId: null,
    publishedRowsMessage: null,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
  })),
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
  on(actions.loadPublishedRowsSuccess, (state, { response }) => ({
    ...state,
    publishedRows: response.rows,
    publishedRowsStatus: response.status,
    publishedRowsBatchId: response.batchId,
    publishedRowsMessage: response.message,
    snapshotLoading: false,
    thesisResults: [],
    thesisFailures: [],
    thesisError: null,
  })),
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
    thesisResults: [],
  })),
  on(actions.runEquityThesisBatchSuccess, (state, { response }) => ({
    ...state,
    thesisLoading: false,
    thesisResults: response.results,
    thesisFailures: response.failures,
  })),
  on(actions.equityThesisBatchFailure, (state, { message }) => ({
    ...state,
    thesisLoading: false,
    thesisError: message,
  })),
);
