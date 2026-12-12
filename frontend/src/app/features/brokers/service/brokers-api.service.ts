import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  BrokerConnectionInitiation,
  BrokerDescriptor,
  BrokerId,
  BrokerSyncResponse
} from '../model/broker.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

interface ConnectionInitiationResponse extends BrokerConnectionInitiation {
  state: string | null;
}

@Injectable()
export class BrokersApiService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = `${environment.apiUrl}/api/v1/brokers`;

  list(): Observable<BrokerDescriptor[]> {
    return this.http
      .get<ApiEnvelope<BrokerDescriptor[]>>(this.baseUrl)
      .pipe(map(response => response.data));
  }

  initiateConnection(broker: BrokerId): Observable<BrokerConnectionInitiation> {
    return this.http
      .post<ApiEnvelope<ConnectionInitiationResponse>>(
        `${this.baseUrl}/${broker}/connect`,
        {}
      )
      .pipe(map(response => ({
        broker: response.data.broker,
        status: response.data.status,
        authMethod: response.data.authMethod,
        callbackPath: response.data.callbackPath,
        message: response.data.message
      })));
  }

  sync(broker: BrokerId): Observable<BrokerSyncResponse> {
    return this.http
      .post<ApiEnvelope<BrokerSyncResponse>>(`${this.baseUrl}/${broker}/sync`, {})
      .pipe(map(response => response.data));
  }
}
