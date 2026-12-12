import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  MutualFundHolding,
  MutualFundValuation
} from '../model/mutual-fund.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class MutualFundApiService {
  private readonly http = inject(HttpClient);
  private readonly endpoint = `${environment.apiUrl}/api/v1/mutual-funds/valuation`;

  value(holdings: MutualFundHolding[]): Observable<MutualFundValuation> {
    return this.http
      .post<ApiEnvelope<MutualFundValuation>>(this.endpoint, { holdings })
      .pipe(map(response => response.data));
  }
}
