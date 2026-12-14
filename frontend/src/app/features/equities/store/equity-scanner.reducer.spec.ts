import { describe, expect, it } from 'vitest';
import { equityScannerReducer, initialEquityScannerState } from './equity-scanner.reducer';
import {
  clearPublishedRows,
  loadPublishedRowsSuccess,
  runScannerPipelineSuccess,
  scanEquitiesSuccess,
} from './equity-scanner.actions';

describe('equityScannerReducer', () => {
  it('stores server-ranked scanner results', () => {
    const state = equityScannerReducer(
      initialEquityScannerState,
      scanEquitiesSuccess({
        results: [
          {
            ticker: 'ABC',
            instrumentKey: 'NSE_EQ|ABC',
            recommendation: 'BUY',
            price: 100,
            rsi14: 60,
            averageVolume20: 150000,
            relativeVolume: 1.2,
            atrPct: 2,
            sma50: 90,
            positiveSignals: 12,
            signalScore: 12,
            passesFilters: true,
          },
        ],
      }),
    );

    expect(state.results).toHaveLength(1);
    expect(state.results[0].ticker).toBe('ABC');
    expect(state.loading).toBe(false);
  });

  it('stores pipeline stage status and ranked output', () => {
    const state = equityScannerReducer(
      initialEquityScannerState,
      runScannerPipelineSuccess({
        pipeline: {
          stages: [
            {
              stage: 0,
              name: 'Universe',
              status: 'FAILED',
              itemCount: 0,
              messages: ['Universe is empty'],
            },
          ],
          rankedResults: [],
        },
      }),
    );

    expect(state.pipeline?.stages[0].status).toBe('FAILED');
  });

  it('retains the published batch status and clears stale rows', () => {
    const loaded = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRowsSuccess({
        response: {
          status: 'PARTIAL',
          batchId: 'snapshot-1',
          rows: [],
          message: 'Some rows unavailable',
        },
      }),
    );

    expect(loaded.publishedRowsStatus).toBe('PARTIAL');
    expect(loaded.publishedRowsBatchId).toBe('snapshot-1');
    expect(loaded.publishedRowsMessage).toBe('Some rows unavailable');

    const cleared = equityScannerReducer(loaded, clearPublishedRows());
    expect(cleared.publishedRows).toEqual([]);
    expect(cleared.publishedRowsStatus).toBeNull();
    expect(cleared.publishedRowsBatchId).toBeNull();
  });
});
