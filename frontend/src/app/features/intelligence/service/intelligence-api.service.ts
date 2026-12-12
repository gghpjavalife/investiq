import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { AiAnalysisRequest, IntelligenceResponse } from '../model/intelligence.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class IntelligenceApiService {
  private readonly http = inject(HttpClient);
  private readonly endpoint = `${environment.apiUrl}/api/v1/intelligence/analyze`;

  analyze(request: AiAnalysisRequest): Observable<IntelligenceResponse> {
    return this.http
      .post<ApiEnvelope<IntelligenceResponse>>(this.endpoint, request)
      .pipe(map(response => response.data));
  }
}
