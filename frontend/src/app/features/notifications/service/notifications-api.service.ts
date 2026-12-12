import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  MarketExitEvaluation,
  MarketExitEvaluationRequest,
  NotificationConfiguration
} from '../model/notification.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class NotificationsApiService {
  private readonly http = inject(HttpClient);

  configuration(): Observable<NotificationConfiguration> {
    return this.http
      .get<ApiEnvelope<NotificationConfiguration>>(
        `${environment.apiUrl}/api/v1/notifications/configuration`
      )
      .pipe(map(response => response.data));
  }

  evaluateMarketExit(
    request: MarketExitEvaluationRequest
  ): Observable<MarketExitEvaluation> {
    return this.http
      .post<ApiEnvelope<MarketExitEvaluation>>(
        `${environment.apiUrl}/api/v1/notifications/market-exit/evaluate`,
        request
      )
      .pipe(map(response => response.data));
  }
}
