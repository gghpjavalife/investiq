import { HttpClient } from '@angular/common/http';
import { Injectable, InjectionToken, inject, signal, WritableSignal } from '@angular/core';
import { firstValueFrom, catchError, map, of } from 'rxjs';
import { environment } from '../../../environments/environment';

export type AuthenticationMode = 'local' | 'oidc';
export type AuthenticationStatus = 'checking' | 'authenticated' | 'unavailable';

export interface AuthenticationState {
  readonly authenticated: boolean;
  readonly displayName: string | null;
  readonly mode: AuthenticationMode | null;
  readonly status: AuthenticationStatus;
  readonly error: string | null;
}

export abstract class Authentication {
  abstract readonly state: WritableSignal<AuthenticationState>;
  abstract initialize(): Promise<void>;
}

export const AUTHENTICATION = new InjectionToken<Authentication>('AUTHENTICATION');

@Injectable()
export class ApplicationAuthenticationService extends Authentication {
  private readonly http = inject(HttpClient);
  readonly state = signal<AuthenticationState>({
    authenticated: false,
    displayName: null,
    mode: null,
    status: 'checking',
    error: null
  });

  initialize(): Promise<void> {
    return firstValueFrom(
      this.http
        .get<ApiEnvelope<AuthenticationSession>>(
          `${environment.apiUrl}/api/v1/auth/session`
        )
        .pipe(
          map(response => {
            if (
              !response.data.authenticated ||
              (response.data.mode !== 'local' && response.data.mode !== 'oidc')
            ) {
              throw new Error('The backend did not confirm an authenticated session.');
            }
            this.state.set({
              authenticated: true,
              displayName: response.data.mode === 'local' ? 'Local user' : null,
              mode: response.data.mode,
              status: 'authenticated',
              error: null
            });
            return undefined;
          }),
          catchError(() => {
            this.state.set({
              authenticated: false,
              displayName: null,
              mode: null,
              status: 'unavailable',
              error: 'Backend authentication is unavailable.'
            });
            return of(undefined);
          })
        )
    ).then(() => undefined);
  }
}

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

interface AuthenticationSession {
  authenticated: boolean;
  mode: AuthenticationMode;
}
