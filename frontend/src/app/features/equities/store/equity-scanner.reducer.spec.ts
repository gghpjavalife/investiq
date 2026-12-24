import { describe, expect, it } from 'vitest';
import { equityScannerReducer, initialEquityScannerState } from './equity-scanner.reducer';
import {
  clearPublishedRows,
  loadEquityReadSourceSuccess,
  loadInvestiqDetails,
  loadInvestiqDetailsSuccess,
  loadInvestiqSummaries,
  loadInvestiqSummariesFailure,
  loadInvestiqSummariesSuccess,
  loadPublishedCatalog,
  loadPublishedCatalogFailure,
  loadPublishedCatalogSuccess,
  loadPublishedRows,
  loadPublishedRowsSuccess,
  publishedSnapshotFailure,
  runEquityThesisBatch,
  runEquityThesisBatchSuccess,
  runScannerPipelineSuccess,
  scanEquitiesSuccess,
  updateJevSettings,
} from './equity-scanner.actions';
import {
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  EquityThesisBatchResult,
  JevEligibilitySettings,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';
import { selectSnapshotError, selectSnapshotLoading } from './equity-scanner.selectors';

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

const publishedRow = (
  ticker: string,
  fields: Partial<PublishedEquityScannerRow> = {},
): PublishedEquityScannerRow => ({
  ticker,
  instrumentKey: `NSE_EQ|${ticker}`,
  exchange: 'NSE',
  sector: null,
  isFno: false,
  price: 100,
  dailyChangePct: 1,
  oneMonthChangePct: 2,
  threeMonthChangePct: 3,
  relativeVolume: 1,
  rsi14: 50,
  positiveChecks: 10,
  signalScore: 0.8,
  recommendation: 'BUY',
  horizon: '3Y+',
  fundGrade: 'A',
  piotroskiF: 6,
  gateReason: 'All Gates Passed',
  stage2Passed: true,
  isLocked: false,
  historyBars: 120,
  updatedAt: '2026-12-14T04:15:00Z',
  instrument: {},
  quote: {},
  features: {},
  fundamentals: {},
  decision: {},
  enrichment: {},
  macro: {},
  macroFetchedAt: null,
  ...fields,
});

describe('equityScannerReducer', () => {
  const defaultSettings = DEFAULT_JEV_ELIGIBILITY_SETTINGS;
  const settings = (overrides: Partial<JevEligibilitySettings> = {}): JevEligibilitySettings => ({
    ...defaultSettings,
    ...overrides,
  });

  it('restores session-only JEV settings to defaults when reset', () => {
    const changed = equityScannerReducer(
      initialEquityScannerState,
      updateJevSettings({
        settings: settings({ minLastPrice: 3000, minHistoryBars: 60 }),
      }),
    );
    const reset = equityScannerReducer(
      changed,
      updateJevSettings({ settings: defaultSettings }),
    );

    expect(changed.jevSettings.minLastPrice).toBe(3000);
    expect(changed.jevSettings.minHistoryBars).toBe(60);
    expect(reset.jevSettings).toEqual(defaultSettings);
    expect(reset.jevSettings).toEqual(DEFAULT_JEV_ELIGIBILITY_SETTINGS);
  });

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
      loadPublishedRows({ instrumentKeys: ['NSE_EQ|ABC'], jevSettings: defaultSettings }),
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

  it('stores the active read source and replaces legacy rows with one server page', () => {
    const investiq = equityScannerReducer(
      initialEquityScannerState,
      loadEquityReadSourceSuccess({ source: 'investiq' }),
    );
    const query = {
      universe: 'nse' as const,
      page: 2,
      size: 10,
      sort: 'signal',
      direction: 'desc' as const,
      filters: { quickFilter: 'passed' as const, columns: {} },
    };
    const loading = equityScannerReducer(investiq, loadInvestiqSummaries({ query }));
    const row = publishedRow('PAGE_TWO');
    const loaded = equityScannerReducer(
      loading,
      loadInvestiqSummariesSuccess({
        response: {
          status: 'AVAILABLE',
          universe: 'nse',
          publicationId: 'pub-1',
          publishedAt: '2026-12-24T00:00:00Z',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          total: 26,
          page: 2,
          size: 10,
          cacheStatus: 'MISS',
          rows: [row],
        },
      }),
    );

    expect(loaded.readSource).toBe('investiq');
    expect(loaded.publishedRows).toEqual([row]);
    expect(loaded.investiqSummary?.total).toBe(26);
    expect(loaded.snapshotLoading).toBe(false);
  });

  it('keeps catalog and summary loading and errors independent during refresh', () => {
    const query = {
      universe: 'all' as const,
      page: 2,
      size: 25,
      sort: 'signal',
      direction: 'desc' as const,
      filters: { quickFilter: 'all' as const, columns: {} },
    };
    const bothLoading = equityScannerReducer(
      equityScannerReducer(initialEquityScannerState, loadPublishedCatalog()),
      loadInvestiqSummaries({ query }),
    );
    const catalogLoaded = equityScannerReducer(
      bothLoading,
      loadPublishedCatalogSuccess({
        catalog: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          publishedAt: '2026-12-24T00:00:00Z',
          totalSymbols: 1,
          stats: {},
          listings: [],
          message: null,
        },
      }),
    );

    expect(selectSnapshotLoading.projector(catalogLoaded)).toBe(true);
    const summaryFailed = equityScannerReducer(
      catalogLoaded,
      loadInvestiqSummariesFailure({ message: 'Summary refresh failed.' }),
    );
    expect(selectSnapshotLoading.projector(summaryFailed)).toBe(false);
    expect(selectSnapshotError.projector(summaryFailed)).toBe('Summary refresh failed.');

    const catalogFailed = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedCatalogFailure({ message: 'Catalog refresh failed.' }),
    );
    const summaryLoaded = equityScannerReducer(
      equityScannerReducer(catalogFailed, loadInvestiqSummaries({ query })),
      loadInvestiqSummariesSuccess({
        response: {
          status: 'AVAILABLE',
          universe: 'all',
          publicationId: 'pub-1',
          publishedAt: '2026-12-24T00:00:00Z',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          total: 0,
          page: 2,
          size: 25,
          cacheStatus: 'MISS',
          rows: [],
        },
      }),
    );
    expect(selectSnapshotError.projector(summaryLoaded)).toBe('Catalog refresh failed.');
  });

  it('scopes detail cache entries by active publication version', () => {
    const row = publishedRow('DETAIL');
    const loading = equityScannerReducer(
      initialEquityScannerState,
      loadInvestiqDetails({ instrumentKey: row.instrumentKey, publicationId: 'pub-1' }),
    );
    const loaded = equityScannerReducer(
      loading,
      loadInvestiqDetailsSuccess({
        response: {
          publicationId: 'pub-1',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          cacheStatus: 'MISS',
          row,
          sourceRecords: {},
        },
      }),
    );

    expect(loaded.investiqDetails[`pub-1:${row.instrumentKey}`]?.row).toEqual(row);
    expect(loaded.investiqDetails[`pub-2:${row.instrumentKey}`]).toBeUndefined();
  });

  it('completes loading and exposes the provider failure message', () => {
    const loading = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRows({ instrumentKeys: ['NSE_EQ|ABC'], jevSettings: defaultSettings }),
    );
    const failed = equityScannerReducer(
      loading,
      publishedSnapshotFailure({ message: 'Published scanner rows could not be loaded.' }),
    );

    expect(failed.snapshotLoading).toBe(false);
    expect(failed.snapshotError).toBe('Published scanner rows could not be loaded.');
  });

  it('retains same-batch rows on partial responses and provider failures', () => {
    const existing = publishedRow('ABC');
    const loaded = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [existing],
          message: null,
        },
      }),
    );
    const loading = equityScannerReducer(
      loaded,
      loadPublishedRows({
        instrumentKeys: [existing.instrumentKey],
        jevSettings: defaultSettings,
      }),
    );
    const partial = equityScannerReducer(
      loading,
      loadPublishedRowsSuccess({
        response: {
          status: 'PARTIAL',
          batchId: 'snapshot-1',
          rows: [publishedRow('XYZ'), publishedRow('ABC', { price: 110 })],
          message: 'Some rows unavailable',
        },
      }),
    );

    expect(loading.publishedRows).toEqual([existing]);
    expect(partial.publishedRows.map((row) => row.instrumentKey)).toEqual([
      existing.instrumentKey,
      'NSE_EQ|XYZ',
    ]);
    expect(partial.publishedRows[0].price).toBe(110);

    const newBatch = equityScannerReducer(
      partial,
      loadPublishedRowsSuccess({
        response: {
          status: 'PARTIAL',
          batchId: 'snapshot-2',
          rows: [publishedRow('LMN')],
          message: 'A new batch is incomplete',
        },
      }),
    );
    expect(newBatch.publishedRows.map((row) => row.instrumentKey)).toEqual(['NSE_EQ|LMN']);

    const refreshing = equityScannerReducer(
      partial,
      loadPublishedRows({
        instrumentKeys: [existing.instrumentKey],
        jevSettings: defaultSettings,
      }),
    );
    const failed = equityScannerReducer(
      refreshing,
      publishedSnapshotFailure({ message: 'Published scanner rows could not be loaded.' }),
    );
    expect(failed.publishedRows).toEqual(partial.publishedRows);
    expect(failed.snapshotError).toBe('Published scanner rows could not be loaded.');
  });

  it('merges same-batch refreshes without duplicates and preserves rows when the source is unavailable', () => {
    const original = publishedRow('ABC');
    const loaded = equityScannerReducer(
      initialEquityScannerState,
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [original],
          message: null,
        },
      }),
    );
    const refreshed = equityScannerReducer(
      loaded,
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [publishedRow('ABC', { price: 125 })],
          message: null,
        },
      }),
    );

    expect(refreshed.publishedRows).toHaveLength(1);
    expect(refreshed.publishedRows[0].price).toBe(125);

    const unavailable = equityScannerReducer(
      refreshed,
      loadPublishedRowsSuccess({
        response: {
          status: 'UNAVAILABLE',
          batchId: null,
          rows: [],
          message: 'Research store is unavailable.',
        },
      }),
    );
    expect(unavailable.publishedRows).toEqual(refreshed.publishedRows);
    expect(unavailable.publishedRowsBatchId).toBe('snapshot-1');
    expect(unavailable.publishedRowsStatus).toBe('UNAVAILABLE');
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

  it('starts with Python defaults and clears stale results when settings change', () => {
    const populated: PublishedEquityScannerRow = publishedRow('ABC');
    const loaded = equityScannerReducer(
      {
        ...initialEquityScannerState,
        publishedRows: [populated],
        publishedRowsStatus: 'AVAILABLE',
        publishedRowsBatchId: 'snapshot-1',
        thesisResults: [thesisResult('ABC', 0.9)],
      },
      updateJevSettings({ settings: settings({ minLastPrice: 101 }) }),
    );

    expect(initialEquityScannerState.jevSettings).toEqual(defaultSettings);
    expect(loaded.jevSettings.minLastPrice).toBe(101);
    expect(loaded.publishedRows).toEqual([]);
    expect(loaded.publishedRowsStatus).toBeNull();
    expect(loaded.thesisResults).toEqual([]);
  });
});
