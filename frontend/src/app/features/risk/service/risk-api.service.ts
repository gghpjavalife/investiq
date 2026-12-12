import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { RiskAssessmentResponse, RiskCandidate } from '../model/risk.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class RiskApiService {
  private readonly http = inject(HttpClient);

  assess(params: {
    now: string;
    realizedDailyLossPct: number;
    activePositionsCount: number;
    cashBalance: number;
    maxAllocationPct: number;
    enabledRules: number[];
    sectorHoldings: string[];
    candidates: RiskCandidate[];
  }): Observable<RiskAssessmentResponse> {
    return this.http
      .post<ApiEnvelope<RiskAssessmentResponse>>(
        `${environment.apiUrl}/api/v1/risk/assess`,
        params
      )
      .pipe(map(response => response.data));
  }
}
