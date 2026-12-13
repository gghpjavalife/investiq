import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { map, Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import {
  UserProfileSettings,
  UserProfileSettingsResponse,
  UserProfileSettingsStatus
} from '../model/user-profile-settings.models';

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

@Injectable()
export class UserProfileSettingsApiService {
  private readonly http = inject(HttpClient);
  private readonly endpoint = `${environment.apiUrl}/api/v1/settings/profile`;

  load(): Observable<UserProfileSettingsResponse> {
    return this.http
      .get<ApiEnvelope<UserProfileSettingsResponse>>(this.endpoint)
      .pipe(map(response => response.data));
  }

  save(
    profile: UserProfileSettings,
    consentToStoreSensitiveSettings: boolean,
    expectedStorageScope: string
  ): Observable<UserProfileSettingsStatus> {
    return this.http
      .put<ApiEnvelope<UserProfileSettingsStatus>>(this.endpoint, {
        ...profile,
        consentToStoreSensitiveSettings,
        expectedStorageScope
      })
      .pipe(map(response => response.data));
  }
}
