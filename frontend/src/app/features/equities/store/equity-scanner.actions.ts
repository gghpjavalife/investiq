import { createAction, props } from '@ngrx/store';
import { ScannerFilters, ScannerResult, ScannerRow, ScannerPipelineResponse } from '../model/equity-scanner.models';

export const scanEquities = createAction(
  '[Equity Scanner] Scan',
  props<{ filters: ScannerFilters; rows: ScannerRow[] }>()
);
export const scanEquitiesSuccess = createAction(
  '[Equity Scanner] Scan Success',
  props<{ results: ScannerResult[] }>()
);
export const equityScannerFailure = createAction(
  '[Equity Scanner] Failure',
  props<{ message: string }>()
);

export const runScannerPipeline = createAction(
  '[Equity Scanner] Run Pipeline',
  props<{ symbols: string[] }>()
);
export const runScannerPipelineSuccess = createAction(
  '[Equity Scanner] Pipeline Success',
  props<{ pipeline: ScannerPipelineResponse }>()
);
