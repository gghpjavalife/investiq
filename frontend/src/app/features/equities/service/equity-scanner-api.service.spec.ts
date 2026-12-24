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

  it('reads the configured source and requests a single filtered summary page', async () => {
    const source = firstValueFrom(service.readSource());
    const sourceRequest = http.expectOne(
      `${environment.apiUrl}/api/v1/equities/scanner/read-source`,
    );
    sourceRequest.flush({ success: true, data: { source: 'investiq' } });
    await expect(source).resolves.toBe('investiq');

    const result = firstValueFrom(
      service.summaries({
        universe: 'nse',
        page: 2,
        size: 25,
        sort: 'signal',
        direction: 'desc',
        filters: {
          quickFilter: 'passed',
          columns: {
            symbol: {
              text: 'SYN',
              min: '',
              max: '',
              selected: '',
              operator: 'range',
              value: '',
            },
          },
        },
      }),
    );
    const request = http.expectOne((candidate) =>
      candidate.url === `${environment.apiUrl}/api/v1/equities/scanner/summaries`,
    );
    expect(request.request.method).toBe('GET');
    expect(request.request.params.get('page')).toBe('2');
    expect(request.request.params.get('size')).toBe('25');
    expect(JSON.parse(request.request.params.get('filters') ?? '{}')).toMatchObject({
      quickFilter: 'passed',
      columns: { symbol: { text: 'SYN' } },
    });
    request.flush({
      success: true,
      data: {
        status: 'AVAILABLE',
        universe: 'nse',
        publicationId: 'pub-1',
        publishedAt: '2026-01-01T10:00:00Z',
        dataFreshnessAt: '2026-01-01T09:00:00Z',
        total: 26,
        page: 2,
        size: 25,
        cacheStatus: 'MISS',
        rows: [],
      },
    });
    await expect(result).resolves.toMatchObject({ total: 26, page: 2, size: 25 });
  });

  it('requests details by an encoded instrument key', async () => {
    const result = firstValueFrom(service.details('XNSE|ISIN:INE000SYN0001'));
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/equities/scanner/details/XNSE%7CISIN%3AINE000SYN0001`,
    );
    expect(request.request.method).toBe('GET');
    request.flush({
      success: true,
      data: {
        publicationId: 'pub-1',
        dataFreshnessAt: '2026-01-01T09:00:00Z',
        cacheStatus: 'MISS',
        row: { instrumentKey: 'XNSE|ISIN:INE000SYN0001' },
        sourceRecords: {},
      },
    });
    await expect(result).resolves.toMatchObject({
      publicationId: 'pub-1',
      row: { instrumentKey: 'XNSE|ISIN:INE000SYN0001' },
    });
  });

  it('downloads all filtered pages from one active publication', async () => {
    const expectedRows = Array.from({ length: 2827 }, (_, index) => ({
      instrumentKey: `XNSE|ISIN:INE${String(index).padStart(9, '0')}`,
    }));
    const result = firstValueFrom(
      service.allSummaries({
        universe: 'all',
        page: 1,
        size: 10,
        sort: 'signal',
        direction: 'desc',
        filters: { quickFilter: 'all', columns: {} },
      }),
    );
    for (let page = 1; page <= 29; page += 1) {
      const request = http.expectOne((candidate) =>
        candidate.url === `${environment.apiUrl}/api/v1/equities/scanner/summaries` &&
        candidate.params.get('page') === String(page),
      );
      expect(request.request.params.get('size')).toBe('100');
      request.flush({
        success: true,
        data: {
          status: 'AVAILABLE',
          universe: 'all',
          publicationId: 'pub-1',
          publishedAt: '2026-01-01T10:00:00Z',
          dataFreshnessAt: '2026-01-01T09:00:00Z',
          total: 2827,
          page,
          size: 100,
          cacheStatus: 'MISS',
          rows: expectedRows.slice((page - 1) * 100, page * 100),
        },
      });
    }

    await expect(result).resolves.toHaveLength(2827);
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
