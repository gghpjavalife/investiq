import { HttpClient } from '@angular/common/http';
import { Injectable, InjectionToken, inject, signal, WritableSignal } from '@angular/core';
import { firstValueFrom, catchError, map, of } from 'rxjs';
import { environment } from '../../../environments/environment';

export type AuthenticationMode = 'local' | 'oidc';
export type AuthenticationStatus = 'checking' | 'authenticated' | 'unavailable';

export type PersonalDataScope =
  | { readonly kind: 'local' }
  | { readonly kind: 'account'; readonly id: string };

export interface AuthenticationState {
  readonly authenticated: boolean;
  readonly displayName: string | null;
  readonly mode: AuthenticationMode | null;
  readonly storageScope: PersonalDataScope | null;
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
    storageScope: null,
    status: 'checking',
    error: null
  });

  initialize(): Promise<void> {
    this.state.set({
      authenticated: false,
      displayName: null,
      mode: null,
      storageScope: null,
      status: 'checking',
      error: null
    });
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
            const storageScope = this.storageScope(response.data);
            this.state.set({
              authenticated: true,
              displayName: response.data.mode === 'local' ? 'Local user' : null,
              mode: response.data.mode,
              storageScope,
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
              storageScope: null,
              status: 'unavailable',
              error: 'Backend authentication is unavailable.'
            });
            return of(undefined);
          })
        )
    ).then(() => undefined);
  }

  private storageScope(session: AuthenticationSession): PersonalDataScope {
    if (session.mode === 'local' && session.storageScope === 'local') {
      return { kind: 'local' };
    }
    if (
      session.mode === 'oidc'
      && typeof session.storageScope === 'string'
      && /^account-[a-f0-9]{64}$/.test(session.storageScope)
    ) {
      return { kind: 'account', id: session.storageScope };
    }
    throw new Error('The backend returned an invalid personal-data scope.');
  }
}

interface ApiEnvelope<T> {
  success: true;
  data: T;
}

interface AuthenticationSession {
  authenticated: boolean;
  mode: AuthenticationMode;
  storageScope: string | null;
}
