import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  QuantityValidationResponse,
  TradeResearchRequest,
  TradeResearchResponse
} from '../model/trading.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class TradingApiService {
  private readonly http = inject(HttpClient);

  research(request: TradeResearchRequest): Observable<TradeResearchResponse> {
    return this.http
      .post<ApiEnvelope<TradeResearchResponse>>(
        `${environment.apiUrl}/api/v1/trading/research`,
        request
      )
      .pipe(map(response => response.data));
  }

  validateQuantity(
    holdingQuantity: number,
    quantity: number
  ): Observable<boolean> {
    return this.http
      .post<ApiEnvelope<QuantityValidationResponse>>(
        `${environment.apiUrl}/api/v1/trading/quantity-validation`,
        { holdingQuantity, quantity }
      )
      .pipe(map(response => response.data.valid));
  }
}
