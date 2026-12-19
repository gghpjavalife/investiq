import { createAction, props } from '@ngrx/store';
import {
  EquityThesisBatchRequest,
  EquityThesisBatchResponse,
  JevEligibilitySettings,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerRowsResponse,
  ScannerFilters,
  ScannerPipelineResponse,
  ScannerResult,
  ScannerRow,
} from '../model/equity-scanner.models';

export const scanEquities = createAction(
  '[Equity Scanner] Scan',
  props<{ filters: ScannerFilters; rows: ScannerRow[] }>(),
);
export const scanEquitiesSuccess = createAction(
  '[Equity Scanner] Scan Success',
  props<{ results: ScannerResult[] }>(),
);
export const equityScannerFailure = createAction(
  '[Equity Scanner] Failure',
  props<{ message: string }>(),
);

export const runScannerPipeline = createAction(
  '[Equity Scanner] Run Pipeline',
  props<{ symbols: string[] }>(),
);
export const runScannerPipelineSuccess = createAction(
  '[Equity Scanner] Pipeline Success',
  props<{ pipeline: ScannerPipelineResponse }>(),
);

export const loadPublishedCatalog = createAction('[Equity Scanner] Load Published Catalog');
export const loadPublishedCatalogSuccess = createAction(
  '[Equity Scanner] Published Catalog Success',
  props<{ catalog: PublishedEquityScannerCatalog }>(),
);
export const loadPublishedRows = createAction(
  '[Equity Scanner] Load Published Rows',
  props<{ instrumentKeys: string[]; jevSettings: JevEligibilitySettings }>(),
);
export const updateJevSettings = createAction(
  '[Equity Scanner] Update JEV Settings',
  props<{ settings: JevEligibilitySettings }>(),
);
export const clearPublishedRows = createAction('[Equity Scanner] Clear Published Rows');
export const loadPublishedRowsSuccess = createAction(
  '[Equity Scanner] Published Rows Success',
  props<{ response: PublishedEquityScannerRowsResponse }>(),
);
export const publishedSnapshotFailure = createAction(
  '[Equity Scanner] Published Snapshot Failure',
  props<{ message: string }>(),
);
export const runEquityThesisBatch = createAction(
  '[Equity Scanner] Run Equity Thesis Batch',
  props<{ request: EquityThesisBatchRequest }>(),
);
export const runEquityThesisBatchSuccess = createAction(
  '[Equity Scanner] Equity Thesis Batch Success',
  props<{ response: EquityThesisBatchResponse }>(),
);
export const equityThesisBatchFailure = createAction(
  '[Equity Scanner] Equity Thesis Batch Failure',
  props<{ message: string }>(),
);
