import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { Observable, of, throwError } from 'rxjs';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { EquityScannerApiService } from '../service/equity-scanner-api.service';
import {
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  PublishedEquityScannerRowsResponse,
} from '../model/equity-scanner.models';
import { equityScannerReducer } from './equity-scanner.reducer';
import { selectEquityScannerState } from './equity-scanner.selectors';
import { EquityScannerEffects } from './equity-scanner.effects';
import { loadPublishedRows } from './equity-scanner.actions';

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
    scan: ReturnType<typeof vi.fn>;
    pipeline: ReturnType<typeof vi.fn>;
  };

  beforeEach(() => {
    api = {
      publishedRows: vi.fn().mockReturnValue(of(emptyResponse)),
      publishedCatalog: vi.fn(),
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
});
