import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { EMPTY, expand, map, Observable, reduce } from 'rxjs';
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
  EquityReadSource,
  EquitySummaryQuery,
  EquitySummaryPage,
  EquityScannerDetails,
} from '../model/equity-scanner.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class EquityScannerApiService {
  private readonly http = inject(HttpClient);

  readSource(): Observable<EquityReadSource> {
    return this.http
      .get<ApiEnvelope<{ source: EquityReadSource }>>(
        `${environment.apiUrl}/api/v1/equities/scanner/read-source`,
      )
      .pipe(map((response) => response.data.source));
  }

  summaries(query: EquitySummaryQuery): Observable<EquitySummaryPage> {
    const params = {
      universe: query.universe,
      page: String(query.page),
      size: String(query.size),
      sort: query.sort,
      direction: query.direction,
      filters: JSON.stringify(query.filters),
    };
    return this.http
      .get<ApiEnvelope<EquitySummaryPage>>(
        `${environment.apiUrl}/api/v1/equities/scanner/summaries`,
        { params },
      )
      .pipe(map((response) => response.data));
  }

  allSummaries(query: EquitySummaryQuery): Observable<PublishedEquityScannerRow[]> {
    const exportPageSize = 100;
    let exportPublicationId = '';
    let exportTotal: number | null = null;
    let expectedPage = 1;
    return this.summaries({ ...query, page: 1, size: exportPageSize }).pipe(
      expand((page) => {
        if (!exportPublicationId) {
          exportPublicationId = page.publicationId;
        }
        if (page.publicationId !== exportPublicationId) {
          throw new Error('The active equity publication changed during CSV export.');
        }
        if (exportTotal === null) {
          exportTotal = page.total;
        } else if (page.total !== exportTotal) {
          throw new Error('The equity summary total changed during CSV export.');
        }
        if (page.page !== expectedPage || page.size <= 0) {
          throw new Error('The equity summary page sequence changed during CSV export.');
        }
        expectedPage += 1;
        return page.page * page.size < page.total
          ? this.summaries({ ...query, page: expectedPage, size: exportPageSize })
          : EMPTY;
      }, 1),
      reduce((rows, page) => {
        rows.push(...page.rows);
        return rows;
      }, [] as PublishedEquityScannerRow[]),
      map((rows) => {
        if (exportTotal !== null && rows.length !== exportTotal) {
          throw new Error(
            `CSV export returned ${rows.length} of ${exportTotal} published equity summaries.`,
          );
        }
        return rows;
      }),
    );
  }

  details(instrumentKey: string): Observable<EquityScannerDetails> {
    return this.http
      .get<ApiEnvelope<EquityScannerDetails>>(
        `${environment.apiUrl}/api/v1/equities/scanner/details/${encodeURIComponent(instrumentKey)}`,
      )
      .pipe(map((response) => response.data));
  }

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
