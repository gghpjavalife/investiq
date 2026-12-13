import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  AiAnalysisRequest,
  AiCredentialSaveRequest,
  AiCredentialStatus,
  IntelligenceResponse,
  PortfolioThesisRequest,
  PortfolioThesisResponse
} from '../model/intelligence.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class IntelligenceApiService {
  private readonly http = inject(HttpClient);
  private readonly endpoint = `${environment.apiUrl}/api/v1/intelligence`;

  analyze(request: AiAnalysisRequest): Observable<IntelligenceResponse> {
    return this.http
      .post<ApiEnvelope<IntelligenceResponse>>(`${this.endpoint}/analyze`, request)
      .pipe(map(response => response.data));
  }

  credentialStatus(
    configurationId: string,
    providerId: string
  ): Observable<AiCredentialStatus> {
    return this.http.get<ApiEnvelope<AiCredentialStatus>>(
      `${this.endpoint}/credentials/${encodeURIComponent(configurationId)}`,
      { params: { providerId } }
    ).pipe(map(response => response.data));
  }

  saveCredential(request: AiCredentialSaveRequest): Observable<AiCredentialStatus> {
    return this.http.put<ApiEnvelope<AiCredentialStatus>>(
      `${this.endpoint}/credentials`,
      request
    ).pipe(map(response => response.data));
  }

  removeCredential(
    configurationId: string,
    providerId: string
  ): Observable<AiCredentialStatus> {
    return this.http.delete<ApiEnvelope<AiCredentialStatus>>(
      `${this.endpoint}/credentials/${encodeURIComponent(configurationId)}`,
      { params: { providerId } }
    ).pipe(map(response => response.data));
  }

  portfolioThesis(request: PortfolioThesisRequest): Observable<PortfolioThesisResponse> {
    return this.http.post<ApiEnvelope<PortfolioThesisResponse>>(
      `${this.endpoint}/portfolio-thesis`,
      request
    ).pipe(map(response => response.data));
  }
}
