import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { Observable, of, Subject, throwError } from 'rxjs';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { EquityScannerApiService } from '../service/equity-scanner-api.service';
import {
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerRow,
  PublishedEquityScannerRowsResponse,
} from '../model/equity-scanner.models';
import { equityScannerReducer } from './equity-scanner.reducer';
import { selectEquityScannerState } from './equity-scanner.selectors';
import { EquityScannerEffects } from './equity-scanner.effects';
import {
  exportInvestiqCsv,
  loadInvestiqSummaries,
  loadPublishedCatalog,
  loadPublishedRows,
} from './equity-scanner.actions';

const emptyResponse: PublishedEquityScannerRowsResponse = {
  status: 'AVAILABLE',
  batchId: 'snapshot-1',
  rows: [],
  message: null,
};

describe('EquityScannerEffects published rows', () => {
  let api: {
    publishedRows: ReturnType<typeof vi.fn>;
    publishedCatalog: ReturnType<typeof vi.fn>;
    summaries: ReturnType<typeof vi.fn>;
    allSummaries: ReturnType<typeof vi.fn>;
    scan: ReturnType<typeof vi.fn>;
    pipeline: ReturnType<typeof vi.fn>;
  };

  beforeEach(() => {
    api = {
      publishedRows: vi.fn().mockReturnValue(of(emptyResponse)),
      publishedCatalog: vi.fn(),
      summaries: vi.fn(),
      allSummaries: vi.fn().mockReturnValue(of([])),
      scan: vi.fn(),
      pipeline: vi.fn(),
    };

    TestBed.configureTestingModule({
      providers: [
        provideStore({ equityScanner: equityScannerReducer }),
        provideEffects([EquityScannerEffects]),
        { provide: EquityScannerApiService, useValue: api },
        { provide: IntelligenceApiService, useValue: { equityThesisBatch: vi.fn() } },
      ],
    });
  });

  afterEach(() => {
    TestBed.resetTestingModule();
  });

  it('cancels a superseded request and completes loading from the latest response', async () => {
    let firstRequestCancelled = false;
    api.publishedRows
      .mockReturnValueOnce(
        new Observable<PublishedEquityScannerRowsResponse>(() => () => {
          firstRequestCancelled = true;
        }),
      )
      .mockReturnValueOnce(of(emptyResponse));

    const store = TestBed.inject(Store);
    const scanner = store.selectSignal(selectEquityScannerState);
    const updatedSettings = {
      ...DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      minLastPrice: 101,
    };
    store.dispatch(
      loadPublishedRows({
        instrumentKeys: ['NSE_EQ|OLD'],
        jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      }),
    );
    expect(scanner().snapshotLoading).toBe(true);

    store.dispatch(
      loadPublishedRows({
        instrumentKeys: ['NSE_EQ|LATEST'],
        jevSettings: updatedSettings,
      }),
    );
    expect(firstRequestCancelled).toBe(true);
    await vi.waitFor(() => expect(scanner().snapshotLoading).toBe(false));

    expect(api.publishedRows).toHaveBeenNthCalledWith(
      2,
      ['NSE_EQ|LATEST'],
      updatedSettings,
    );
    expect(scanner().publishedRowsStatus).toBe('AVAILABLE');
    expect(scanner().snapshotError).toBeNull();
  });

  it('completes loading and reports a scanner provider failure', async () => {
    api.publishedRows.mockReturnValueOnce(throwError(() => new Error('Turso read failed')));

    const store = TestBed.inject(Store);
    const scanner = store.selectSignal(selectEquityScannerState);
    store.dispatch(
      loadPublishedRows({
        instrumentKeys: ['NSE_EQ|ABC'],
        jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      }),
    );
    await vi.waitFor(() => expect(scanner().snapshotLoading).toBe(false));

    expect(scanner().snapshotError).toBe('Turso read failed');
  });

  it('keeps the active CSV export and ignores duplicate export clicks', async () => {
    const pendingExport = new Subject<PublishedEquityScannerRow[]>();
    api.allSummaries.mockReturnValue(pendingExport);
    const store = TestBed.inject(Store);
    const scanner = store.selectSignal(selectEquityScannerState);
    const query = {
      universe: 'all' as const,
      page: 1,
      size: 100,
      sort: 'signal',
      direction: 'desc' as const,
      filters: { quickFilter: 'all' as const, columns: {} },
    };

    store.dispatch(exportInvestiqCsv({ query, requestId: 1 }));
    store.dispatch(exportInvestiqCsv({ query, requestId: 2 }));

    expect(api.allSummaries).toHaveBeenCalledTimes(1);
    expect(scanner().investiqCsvExportLoading).toBe(true);
    pendingExport.next([]);
    pendingExport.complete();
    await vi.waitFor(() => expect(scanner().investiqCsvExportLoading).toBe(false));

    expect(scanner().investiqCsvExport).toEqual({ rows: [], requestId: 1 });
  });

  it('does not cancel an in-flight catalog refresh when another refresh is requested', async () => {
    const pendingCatalog = new Subject<PublishedEquityScannerCatalog>();
    api.publishedCatalog.mockReturnValue(pendingCatalog);
    const store = TestBed.inject(Store);
    const scanner = store.selectSignal(selectEquityScannerState);

    store.dispatch(loadPublishedCatalog());
    store.dispatch(loadPublishedCatalog());

    expect(api.publishedCatalog).toHaveBeenCalledTimes(1);
    expect(scanner().catalogLoading).toBe(true);
    pendingCatalog.next({
      status: 'AVAILABLE',
      batchId: 'snapshot-1',
      publishedAt: '2026-01-01T10:00:00Z',
      totalSymbols: 0,
      stats: {},
      listings: [],
      message: null,
    });
    pendingCatalog.complete();
    await vi.waitFor(() => expect(scanner().catalogLoading).toBe(false));

    expect(scanner().catalog?.batchId).toBe('snapshot-1');
  });

  it('cancels a superseded summary query but completes the newest query', async () => {
    let firstRequestCancelled = false;
    const response = {
      status: 'AVAILABLE',
      universe: 'all',
      publicationId: 'pub-1',
      publishedAt: '2026-01-01T10:00:00Z',
      dataFreshnessAt: '2026-01-01T09:00:00Z',
      total: 1,
      page: 2,
      size: 10,
      cacheStatus: 'MISS',
      rows: [],
    };
    api.summaries
      .mockReturnValueOnce(new Observable(() => () => {
        firstRequestCancelled = true;
      }))
      .mockReturnValueOnce(of(response));
    const store = TestBed.inject(Store);
    const scanner = store.selectSignal(selectEquityScannerState);
    const query = {
      universe: 'all' as const,
      page: 1,
      size: 10,
      sort: 'signal',
      direction: 'desc' as const,
      filters: { quickFilter: 'all' as const, columns: {} },
    };

    store.dispatch(loadInvestiqSummaries({ query }));
    store.dispatch(loadInvestiqSummaries({ query: { ...query, page: 2 } }));

    expect(firstRequestCancelled).toBe(true);
    await vi.waitFor(() => expect(scanner().investiqSummaryLoading).toBe(false));
    expect(scanner().investiqSummary?.page).toBe(2);
    expect(api.summaries).toHaveBeenCalledTimes(2);
  });
});
