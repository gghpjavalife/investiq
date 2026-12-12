import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  MarketDataSnapshot,
  MarketDataStatus,
  MarketQuote,
  OhlcvBar,
  SchedulerStatus
} from '../model/market-data.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class MarketDataApiService {
  private readonly http = inject(HttpClient);
  private readonly apiBase = `${environment.apiUrl}/api/v1`;

  getStatus(): Observable<MarketDataStatus> {
    return this.http
      .get<ApiEnvelope<MarketDataStatus>>(`${this.apiBase}/market-data/status`)
      .pipe(map(response => response.data));
  }

  getQuote(instrumentKey: string): Observable<MarketDataSnapshot<MarketQuote | null>> {
    const params = new HttpParams().set('instrumentKey', instrumentKey);
    return this.http
      .get<ApiEnvelope<MarketDataSnapshot<MarketQuote | null>>>(
        `${this.apiBase}/market-data/quotes`,
        { params }
      )
      .pipe(map(response => response.data));
  }

  getDailyCandles(
    instrumentKey: string
  ): Observable<MarketDataSnapshot<OhlcvBar[]>> {
    const params = new HttpParams().set('instrumentKey', instrumentKey);
    return this.http
      .get<ApiEnvelope<MarketDataSnapshot<OhlcvBar[]>>>(
        `${this.apiBase}/market-data/candles`,
        { params }
      )
      .pipe(map(response => response.data));
  }

  getSchedulerStatus(): Observable<SchedulerStatus> {
    return this.http
      .get<ApiEnvelope<SchedulerStatus>>(`${this.apiBase}/scheduling/jobs`)
      .pipe(map(response => response.data));
  }
}
