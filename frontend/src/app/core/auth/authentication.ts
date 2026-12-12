import { HttpClient } from '@angular/common/http';
import {
  DestroyRef,
  Injectable,
  InjectionToken,
  inject,
  signal,
  WritableSignal
} from '@angular/core';
import { firstValueFrom, catchError, map, of } from 'rxjs';
import { environment } from '../../../environments/environment';

export type AuthenticationMode = 'local' | 'oidc';
export type AuthenticationStatus =
  | 'checking'
  | 'authenticated'
  | 'unauthenticated'
  | 'unavailable';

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
  abstract login(): void;
  abstract logout(): Promise<void>;
  abstract csrfHeader(): { readonly name: string; readonly value: string } | null;
  abstract markSessionExpired(): void;
}

export const AUTHENTICATION = new InjectionToken<Authentication>('AUTHENTICATION');

@Injectable()
export class ApplicationAuthenticationService extends Authentication {
  private readonly http = inject(HttpClient);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sessionUrl = `${environment.apiUrl}/api/v1/auth/session`;
  private readonly csrfUrl = `${environment.apiUrl}/api/v1/auth/csrf`;
  private readonly logoutUrl = `${environment.apiUrl}/api/v1/auth/logout`;
  private readonly authorizationUrl =
    `${environment.apiUrl}/oauth2/authorization/investiq`;
  private generation = 0;
  private csrf: { readonly name: string; readonly value: string } | null = null;
  private readonly channel = this.createSessionChannel();
  readonly state = signal<AuthenticationState>({
    authenticated: false,
    displayName: null,
    mode: null,
    storageScope: null,
    status: 'checking',
    error: null
  });

  constructor() {
    super();
    this.destroyRef.onDestroy(() => this.channel?.close());
  }

  initialize(): Promise<void> {
    const generation = ++this.generation;
    const previousSession = this.sessionKey(this.state());
    this.csrf = null;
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
        .get<ApiEnvelope<AuthenticationSession>>(this.sessionUrl)
        .pipe(
          map(response => {
            if (generation !== this.generation) {
              return undefined;
            }
            if (response.data.mode !== 'local' && response.data.mode !== 'oidc') {
              throw new Error('The backend returned an invalid authentication mode.');
            }
            if (!response.data.authenticated) {
              if (response.data.mode === 'local') {
                throw new Error('The backend did not confirm local authentication.');
              }
              this.state.set({
                authenticated: false,
                displayName: null,
                mode: 'oidc',
                storageScope: null,
                status: 'unauthenticated',
                error: this.signInFailureMessage()
              });
              this.publishSessionChangeIfChanged(previousSession);
              return undefined;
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
            if (response.data.mode === 'oidc') {
              return this.loadCsrfToken(generation).then(() => {
                this.publishSessionChangeIfChanged(previousSession);
                return undefined;
              });
            }
            this.publishSessionChangeIfChanged(previousSession);
            return undefined;
          }),
          catchError(() => {
            if (generation !== this.generation) {
              return of(undefined);
            }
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

  login(): void {
    if (this.state().mode !== 'oidc') {
      throw new Error('OIDC login is available only in shared authentication mode.');
    }
    window.location.assign(this.authorizationUrl);
  }

  async logout(): Promise<void> {
    if (this.state().mode !== 'oidc') {
      throw new Error('OIDC logout is available only in shared authentication mode.');
    }
    try {
      await firstValueFrom(
        this.http.post<void>(this.logoutUrl, null)
      );
      this.csrf = null;
      this.generation++;
      this.state.set({
        authenticated: false,
        displayName: null,
        mode: 'oidc',
        storageScope: null,
        status: 'unauthenticated',
        error: null
      });
      this.publishSessionChange();
    } catch (error: unknown) {
      const current = this.state();
      this.state.set({ ...current, error: 'Logout could not be completed.' });
      throw error;
    }
  }

  csrfHeader(): { readonly name: string; readonly value: string } | null {
    return this.csrf;
  }

  markSessionExpired(): void {
    if (this.state().mode !== 'oidc' || this.state().status !== 'authenticated') {
      return;
    }
    this.generation++;
    this.csrf = null;
    this.state.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: 'Your session has expired. Sign in again to continue.'
    });
    this.publishSessionChange();
  }

  private async loadCsrfToken(generation: number): Promise<void> {
    try {
      const response = await firstValueFrom(
        this.http.get<ApiEnvelope<CsrfTokenResponse>>(this.csrfUrl)
      );
      if (generation !== this.generation || this.state().status !== 'authenticated') {
        return;
      }
      if (
        response.data.headerName !== 'X-CSRF-TOKEN'
        || typeof response.data.token !== 'string'
        || response.data.token.length === 0
      ) {
        throw new Error('The backend returned an invalid CSRF token response.');
      }
      this.csrf = {
        name: response.data.headerName,
        value: response.data.token
      };
    } catch {
      if (generation === this.generation && this.state().status === 'authenticated') {
        this.state.set({
          ...this.state(),
          error: 'CSRF protection could not be initialized.'
        });
      }
    }
  }

  private createSessionChannel(): BroadcastChannel | null {
    if (typeof BroadcastChannel === 'undefined') {
      return null;
    }
    const channel = new BroadcastChannel('investiq-auth-session');
    channel.onmessage = event => {
      if (event.data === 'session-changed') {
        void this.initialize();
      }
    };
    return channel;
  }

  private publishSessionChange(): void {
    this.channel?.postMessage('session-changed');
  }

  private publishSessionChangeIfChanged(previousSession: string): void {
    if (previousSession !== this.sessionKey(this.state())) {
      this.publishSessionChange();
    }
  }

  private sessionKey(state: AuthenticationState): string {
    const scope = state.storageScope;
    const scopeKey = scope === null ? '' : scope.kind === 'local' ? 'local' : scope.id;
    return `${state.authenticated}:${state.mode ?? ''}:${scopeKey}`;
  }

  private signInFailureMessage(): string | null {
    return typeof window !== 'undefined'
      && new URLSearchParams(window.location.search).get('auth') === 'failed'
      ? 'Sign-in could not be completed. Check your identity-provider configuration and try again.'
      : null;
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

interface CsrfTokenResponse {
  headerName: string;
  token: string;
}
