import { Component, effect, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatToolbarModule } from '@angular/material/toolbar';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Store } from '@ngrx/store';
import {
  AUTHENTICATION,
  AuthenticationStatus,
  PersonalDataScope
} from './core/auth/authentication';
import { clearMutualFundSummary } from './features/mutual-funds/store/mutual-funds.actions';
import { clearPortfolio } from './features/portfolio/store/portfolio.actions';

@Component({
  imports: [MatButtonModule, MatToolbarModule, RouterLink, RouterLinkActive, RouterOutlet],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(Store);
  readonly authenticationState = this.authentication.state;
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

  constructor() {
    effect(() => {
      const state = this.authentication.state();
      const nextScope = this.scopeKey(state.storageScope, state.status);
      if (nextScope === this.previousStorageScope) {
        return;
      }
      this.previousStorageScope = nextScope;
      this.store.dispatch(clearPortfolio());
      this.store.dispatch(clearMutualFundSummary());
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
