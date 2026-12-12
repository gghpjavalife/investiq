import { Component, computed, effect, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatToolbarModule } from '@angular/material/toolbar';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Store } from '@ngrx/store';
import { StoreDevtools } from '@ngrx/store-devtools';
import {
  AUTHENTICATION,
  AuthenticationStatus,
  PersonalDataScope
} from './core/auth/authentication';
import { clearAuthenticationScopedState } from './core/auth/store/authentication.actions';

@Component({
  imports: [MatButtonModule, MatToolbarModule, RouterLink, RouterLinkActive, RouterOutlet],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(Store);
  private readonly devtools = inject(StoreDevtools, { optional: true });
  readonly authenticationState = this.authentication.state;
  readonly authenticatedScopeKeys = computed(() => {
    const state = this.authentication.state();
    const scopeKey = this.scopeKey(state.storageScope, state.status);
    return scopeKey === null ? [] : [scopeKey];
  });
  private previousStorageScope = this.scopeKey(
    this.authentication.state().storageScope,
    this.authentication.state().status
  );
  protected readonly title = 'InvestIQ';
  protected readonly navigationLinks = [
    { label: 'Dashboard', path: '/dashboard' },
    { label: 'Portfolio', path: '/portfolio' },
    { label: 'Equities', path: '/equities' },
    { label: 'Risk', path: '/risk' },
    { label: 'Trading', path: '/trading' },
    { label: 'Brokers', path: '/brokers' },
    { label: 'Intelligence', path: '/intelligence' },
    { label: 'Mutual Funds', path: '/mutual-funds' },
    { label: 'Watchlists & Cart', path: '/watchlists-cart' },
    { label: 'Settings', path: '/settings' },
    { label: 'Notifications', path: '/notifications' },
    { label: 'Market Data', path: '/market-data' }
  ];

  login(): void {
    this.authentication.login();
  }

  logout(): Promise<void> {
    return this.authentication.logout();
  }

  constructor() {
    effect(() => {
      const state = this.authentication.state();
      const nextScope = this.scopeKey(state.storageScope, state.status);
      if (nextScope === this.previousStorageScope) {
        return;
      }
      this.previousStorageScope = nextScope;
      this.store.dispatch(clearAuthenticationScopedState());
      this.devtools?.reset();
    });
  }

  private scopeKey(
    scope: PersonalDataScope | null,
    status: AuthenticationStatus
  ): string | null {
    if (status !== 'authenticated' || scope === null) {
      return null;
    }
    return scope.kind === 'local' ? 'local' : scope.id;
  }
}
