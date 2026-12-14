import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { firstValueFrom } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { IntelligenceApiService } from './intelligence-api.service';

describe('IntelligenceApiService', () => {
  let service: IntelligenceApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        IntelligenceApiService,
        provideHttpClient(),
        provideHttpClientTesting()
      ]
    });
    service = TestBed.inject(IntelligenceApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends equity Stage 4 configuration without exposing an API key', async () => {
    const requestBody = {
      instrumentKeys: ['NSE_EQ|ABC'],
      requestedInstrumentKeys: ['NSE_EQ|ABC'],
      configurationId: 'saved-gemini-profile',
      providerId: 'GEMINI' as const,
      model: 'gemini-model'
    };
    const result = firstValueFrom(service.equityThesisBatch(requestBody));
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/intelligence/equity-thesis/batch`
    );

    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual(requestBody);
    expect(request.request.body).not.toHaveProperty('apiKey');
    request.flush({
      success: true,
      data: { results: [], failures: [], total: 0, completed: 0 }
    });

    await expect(result).resolves.toEqual({
      results: [],
      failures: [],
      total: 0,
      completed: 0
    });
  });
});
