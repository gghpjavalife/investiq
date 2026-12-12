import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { TradingApiService } from './trading-api.service';

describe('TradingApiService', () => {
  let service: TradingApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        TradingApiService,
        provideHttpClient(),
        provideHttpClientTesting()
      ]
    });
    service = TestBed.inject(TradingApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('uses the existing read-only quantity validation contract', async () => {
    const result = firstValueFrom(service.validateQuantity(10, -2));
    const request = http.expectOne(
      `${environment.apiUrl}/api/v1/trading/quantity-validation`
    );

    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ holdingQuantity: 10, quantity: -2 });
    request.flush({ success: true, data: { valid: true } });
    await expect(result).resolves.toBe(true);
  });
});
