import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { Holding, PortfolioResponse } from '../model/portfolio.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class PortfolioApiService {
  private readonly http = inject(HttpClient);

  calculate(holdings: Holding[]): Observable<PortfolioResponse> {
    return this.http
      .post<ApiEnvelope<PortfolioResponse>>(
        `${environment.apiUrl}/api/v1/portfolio/calculate`,
        { holdings: holdings.map(holding => ({
          ...holding,
          assetType: holding.assetType ?? 'Equity'
        })) }
      )
      .pipe(map(response => response.data));
  }
}
