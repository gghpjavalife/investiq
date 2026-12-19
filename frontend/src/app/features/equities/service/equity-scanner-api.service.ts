import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  PublishedEquityScannerCatalog,
  PublishedEquityScannerRow,
  PublishedEquityScannerRowsResponse,
  JevEligibilitySettings,
  ScannerFilters,
  ScannerPipelineResponse,
  ScannerResult,
  ScannerRow,
} from '../model/equity-scanner.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class EquityScannerApiService {
  private readonly http = inject(HttpClient);

  publishedCatalog(): Observable<PublishedEquityScannerCatalog> {
    return this.http
      .get<ApiEnvelope<PublishedEquityScannerCatalog>>(
        `${environment.apiUrl}/api/v1/equities/scanner/snapshot/catalog`,
      )
      .pipe(map((response) => response.data));
  }

  publishedRows(
    instrumentKeys: string[],
    jevSettings: JevEligibilitySettings,
  ): Observable<PublishedEquityScannerRowsResponse> {
    return this.http
      .post<ApiEnvelope<PublishedEquityScannerRowsResponse>>(
        `${environment.apiUrl}/api/v1/equities/scanner/snapshot/rows`,
        { instrumentKeys, jevSettings },
      )
      .pipe(map((response) => response.data));
  }

  scan(filters: ScannerFilters, rows: ScannerRow[]): Observable<ScannerResult[]> {
    return this.http
      .post<ApiEnvelope<{ results: ScannerResult[] }>>(
        `${environment.apiUrl}/api/v1/equities/scanner/results`,
        { filters, rows },
      )
      .pipe(map((response) => response.data.results));
  }

  pipeline(symbols: string[]): Observable<ScannerPipelineResponse> {
    return this.http
      .post<ApiEnvelope<ScannerPipelineResponse>>(
        `${environment.apiUrl}/api/v1/equities/scanner/pipeline`,
        {
          universe: symbols.map((ticker) => ({
            ticker,
            instrumentKey: ticker,
            recommendation: 'NOT RATED',
            price: null,
            rsi14: null,
            averageVolume20: null,
            relativeVolume: null,
            atrPct: null,
            sma50: null,
            positiveSignals: null,
            signalScore: null,
            passesFilters: true,
          })),
          quotes: {},
          features: {},
          fundamentals: {},
          enrichment: {},
          theses: {},
        },
      )
      .pipe(map((response) => response.data));
  }
}
