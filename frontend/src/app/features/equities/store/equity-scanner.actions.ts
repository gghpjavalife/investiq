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
  EquityReadSource,
  EquitySummaryQuery,
  EquitySummaryPage,
  EquityScannerDetails,
  PublishedEquityScannerRow,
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
export const loadEquityReadSource = createAction('[Equity Scanner] Load Read Source');
export const loadEquityReadSourceSuccess = createAction(
  '[Equity Scanner] Load Read Source Success',
  props<{ source: EquityReadSource }>(),
);
export const loadInvestiqSummaries = createAction(
  '[Equity Scanner] Load InvestIQ Summaries',
  props<{ query: EquitySummaryQuery }>(),
);
export const loadInvestiqSummariesSuccess = createAction(
  '[Equity Scanner] Load InvestIQ Summaries Success',
  props<{ response: EquitySummaryPage }>(),
);
export const loadInvestiqSummariesFailure = createAction(
  '[Equity Scanner] Load InvestIQ Summaries Failure',
  props<{ message: string }>(),
);
export const loadInvestiqDetails = createAction(
  '[Equity Scanner] Load InvestIQ Details',
  props<{ instrumentKey: string; publicationId: string }>(),
);
export const loadInvestiqDetailsSuccess = createAction(
  '[Equity Scanner] Load InvestIQ Details Success',
  props<{ response: EquityScannerDetails }>(),
);
export const loadInvestiqDetailsFailure = createAction(
  '[Equity Scanner] Load InvestIQ Details Failure',
  props<{ instrumentKey: string; publicationId: string; message: string }>(),
);
export const exportInvestiqCsv = createAction(
  '[Equity Scanner] Export InvestIQ CSV',
  props<{ query: EquitySummaryQuery; requestId: number }>(),
);
export const exportInvestiqCsvSuccess = createAction(
  '[Equity Scanner] Export InvestIQ CSV Success',
  props<{ rows: PublishedEquityScannerRow[]; requestId: number }>(),
);
export const exportInvestiqCsvFailure = createAction(
  '[Equity Scanner] Export InvestIQ CSV Failure',
  props<{ message: string; requestId: number }>(),
);
export const clearInvestiqCsvExport = createAction('[Equity Scanner] Clear InvestIQ CSV Export');
export const loadPublishedCatalogSuccess = createAction(
  '[Equity Scanner] Published Catalog Success',
  props<{ catalog: PublishedEquityScannerCatalog }>(),
);
export const loadPublishedCatalogFailure = createAction(
  '[Equity Scanner] Published Catalog Failure',
  props<{ message: string }>(),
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
