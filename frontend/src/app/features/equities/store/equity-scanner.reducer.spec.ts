import { describe, expect, it } from 'vitest';
import { equityScannerReducer, initialEquityScannerState } from './equity-scanner.reducer';
import {
  clearPublishedRows,
  loadPublishedRows,
  loadPublishedRowsSuccess,
  publishedSnapshotFailure,
  runEquityThesisBatch,
  runEquityThesisBatchSuccess,
  runScannerPipelineSuccess,
  scanEquitiesSuccess,
} from './equity-scanner.actions';
import { EquityThesisBatchResult } from '../model/equity-scanner.models';

const thesisResult = (symbol: string, confidence: number): EquityThesisBatchResult => ({
  instrumentKey: `NSE_EQ|${symbol}`,
  cacheSource: 'CACHE',
  createdAt: '2026-12-15T10:00:00Z',
  cacheWarning: null,
  thesis: {
    symbol,
    stance: 'BUY',
    confidence_score: confidence,
    time_horizon: 'SWING_1_5D',
    entry_price: 100,
    stop_loss: null,
    target_price: null,
    risk_reward_ratio: null,
    executive_thesis: 'Source-derived test result',
    bull_catalysts: [],
    bear_risks: [],
    data_gap_warnings: [],
  },
});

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
    const loading = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRows({ instrumentKeys: ['NSE_EQ|ABC'] }),
    );
    const loaded = equityScannerReducer(
      loading,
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
    expect(loaded.snapshotLoading).toBe(false);

    const cleared = equityScannerReducer(loaded, clearPublishedRows());
    expect(cleared.publishedRows).toEqual([]);
    expect(cleared.publishedRowsStatus).toBeNull();
    expect(cleared.publishedRowsBatchId).toBeNull();
    expect(cleared.snapshotLoading).toBe(false);
  });

  it('completes loading and exposes the provider failure message', () => {
    const loading = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRows({ instrumentKeys: ['NSE_EQ|ABC'] }),
    );
    const failed = equityScannerReducer(
      loading,
      publishedSnapshotFailure({ message: 'Published scanner rows could not be loaded.' }),
    );

    expect(failed.snapshotLoading).toBe(false);
    expect(failed.snapshotError).toBe('Published scanner rows could not be loaded.');
  });

  it('retains valid theses when a later batch partially fails', () => {
    const first = thesisResult('ABC', 0.9);
    const second = thesisResult('XYZ', 0.75);
    const loaded = equityScannerReducer(
      initialEquityScannerState,
      runEquityThesisBatchSuccess({
        response: { results: [first], failures: [], total: 1, completed: 1 },
      }),
    );
    const running = equityScannerReducer(
      loaded,
      runEquityThesisBatch({
        request: {
          instrumentKeys: [second.instrumentKey],
          requestedInstrumentKeys: [second.instrumentKey],
          configurationId: 'configuration',
          providerId: 'GEMINI',
          model: 'gemini-model',
        },
      }),
    );

    expect(running.thesisResults).toEqual([first]);
    const completed = equityScannerReducer(
      running,
      runEquityThesisBatchSuccess({
        response: {
          results: [second],
          failures: [{ instrumentKey: 'NSE_EQ|MISS', message: 'Unavailable' }],
          total: 2,
          completed: 2,
        },
      }),
    );

    expect(completed.thesisResults.map((result) => result.instrumentKey)).toEqual([
      first.instrumentKey,
      second.instrumentKey,
    ]);
    expect(completed.thesisFailures).toEqual([
      { instrumentKey: 'NSE_EQ|MISS', message: 'Unavailable' },
    ]);
  });
});
