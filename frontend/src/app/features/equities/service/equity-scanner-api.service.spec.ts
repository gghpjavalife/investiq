import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { firstValueFrom } from 'rxjs';
import { EquityScannerApiService } from './equity-scanner-api.service';
import { DEFAULT_JEV_ELIGIBILITY_SETTINGS } from '../model/equity-scanner.models';
import { environment } from '../../../../environments/environment';

describe('EquityScannerApiService', () => {
  let service: EquityScannerApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        EquityScannerApiService,
        provideHttpClient(),
        provideHttpClientTesting()
      ]
    });
    service = TestBed.inject(EquityScannerApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('loads the read-only published catalog', async () => {
    const result = firstValueFrom(service.publishedCatalog());
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/equities/scanner/snapshot/catalog`
    );
    expect(request.request.method).toBe('GET');
    request.flush({
      success: true,
      data: {
        status: 'AVAILABLE',
        batchId: 'snapshot-1',
        publishedAt: '2025-01-01T10:00:00Z',
        totalSymbols: 1,
        stats: {},
        listings: [],
        message: null
      }
    });

    await expect(result).resolves.toMatchObject({
      status: 'AVAILABLE',
      batchId: 'snapshot-1'
    });
  });

  it('loads only the explicitly selected published rows', async () => {
    const result = firstValueFrom(
      service.publishedRows(['NSE_EQ|ABC'], DEFAULT_JEV_ELIGIBILITY_SETTINGS),
    );
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/equities/scanner/snapshot/rows`
    );
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      instrumentKeys: ['NSE_EQ|ABC'],
      jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS,
    });
    request.flush({
      success: true,
      data: {
        status: 'AVAILABLE',
        batchId: 'snapshot-1',
        rows: [],
        message: null
      }
    });

    await expect(result).resolves.toMatchObject({
      status: 'AVAILABLE',
      batchId: 'snapshot-1',
      rows: []
    });
  });

  it('passes the personal watchlist into Stage 0 without supplying external data', async () => {
    const result = firstValueFrom(service.pipeline(['ABC', 'XYZ']));
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/equities/scanner/pipeline`
    );

    expect(request.request.method).toBe('POST');
    expect(request.request.body.universe.map((row: { ticker: string }) => row.ticker))
      .toEqual(['ABC', 'XYZ']);
    expect(request.request.body.quotes).toEqual({});
    expect(request.request.body.features).toEqual({});
    request.flush({
      success: true,
      data: { stages: [], rankedResults: [] }
    });

    expect(await result).toEqual({ stages: [], rankedResults: [] });
  });
});
