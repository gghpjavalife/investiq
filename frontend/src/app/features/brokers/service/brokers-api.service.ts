import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  BrokerConnectionInitiation,
  BrokerConnectionStatusInfo,
  BrokerConfigurationStatus,
  BrokerDescriptor,
  BrokerId,
  BrokerSyncResponse
} from '../model/broker.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

export interface ConnectionInitiationResponse extends BrokerConnectionInitiation {
  authorizationUrl: string | null;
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

  listConfigurations(): Observable<BrokerConfigurationStatus[]> {
    return this.http
      .get<ApiEnvelope<BrokerConfigurationStatus[]>>(`${this.baseUrl}/configuration`)
      .pipe(map(response => response.data));
  }

  saveConfiguration(
    broker: BrokerId,
    credentials: Record<string, string>,
    consentToStoreCredentials: boolean
  ): Observable<BrokerConfigurationStatus> {
    return this.http
      .put<ApiEnvelope<BrokerConfigurationStatus>>(
        `${this.baseUrl}/${broker}/configuration`,
        { credentials, consentToStoreCredentials }
      )
      .pipe(map(response => response.data));
  }

  removeConfiguration(broker: BrokerId): Observable<BrokerConfigurationStatus> {
    return this.http
      .delete<ApiEnvelope<BrokerConfigurationStatus>>(
        `${this.baseUrl}/${broker}/configuration`
      )
      .pipe(map(response => response.data));
  }

  withdrawConfigurationConsent(): Observable<BrokerConfigurationStatus[]> {
    return this.http
      .delete<ApiEnvelope<BrokerConfigurationStatus[]>>(`${this.baseUrl}/configuration`)
      .pipe(map(response => response.data));
  }

  initiateConnection(
    broker: BrokerId,
    consentToStoreCredentials: boolean
  ): Observable<ConnectionInitiationResponse> {
    return this.http
      .post<ApiEnvelope<ConnectionInitiationResponse>>(
        `${this.baseUrl}/${broker}/connect`,
        { consentToStoreCredentials }
      )
      .pipe(map(response => response.data));
  }

  disconnect(broker: BrokerId): Observable<BrokerConnectionStatusInfo> {
    return this.http
      .delete<ApiEnvelope<BrokerConnectionStatusInfo>>(`${this.baseUrl}/${broker}`)
      .pipe(map(response => response.data));
  }

  sync(broker: BrokerId): Observable<BrokerSyncResponse> {
    return this.http
      .post<ApiEnvelope<BrokerSyncResponse>>(`${this.baseUrl}/${broker}/sync`, {})
      .pipe(map(response => response.data));
  }
}
