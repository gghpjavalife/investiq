import { Injectable, InjectionToken, signal, WritableSignal } from '@angular/core';

export interface AuthenticationState {
  readonly authenticated: boolean;
  readonly displayName: string | null;
}

export abstract class Authentication {
  abstract readonly state: WritableSignal<AuthenticationState>;
}

export const AUTHENTICATION = new InjectionToken<Authentication>('AUTHENTICATION');

@Injectable()
export class AnonymousAuthenticationService extends Authentication {
  readonly state = signal<AuthenticationState>({
    authenticated: false,
    displayName: null
  });
}
