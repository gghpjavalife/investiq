import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { firstValueFrom } from 'rxjs';
import { EquityScannerApiService } from './equity-scanner-api.service';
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
