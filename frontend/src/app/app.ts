import { Component, computed, effect, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import {
  Router,
  RouterLink,
  RouterLinkActive,
  RouterOutlet
} from '@angular/router';
import { Store } from '@ngrx/store';
import { StoreDevtools } from '@ngrx/store-devtools';
import {
  AUTHENTICATION,
  AuthenticationStatus,
  PersonalDataScope
} from './core/auth/authentication';
import { clearAuthenticationScopedState } from './core/auth/store/authentication.actions';
import { ResearchWorkspaceService } from './features/watchlists-cart/service/research-workspace.service';

@Component({
  imports: [MatButtonModule, RouterLink, RouterLinkActive, RouterOutlet],
  selector: 'app-root',
  styleUrls: ['./app.scss', './app-header-details.scss', './app-navigation.scss'],
  templateUrl: './app.html',
})
export class App {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly router = inject(Router);
  private readonly store = inject(Store);
  private readonly devtools = inject(StoreDevtools, { optional: true });
  private readonly researchWorkspace = inject(ResearchWorkspaceService);
  readonly authenticationState = this.authentication.state;
  readonly cartCount = this.researchWorkspace.cartCount;
  readonly cartCountError = this.researchWorkspace.cartCountError;
  readonly authenticatedScopeKeys = computed(() => {
    const state = this.authentication.state();
    const scopeKey = this.scopeKey(state.storageScope, state.status);
    return scopeKey === null ? [] : [scopeKey];
  });
  private previousStorageScope = this.scopeKey(
    this.authentication.state().storageScope,
    this.authentication.state().status
  );
  protected readonly title = 'GGHP';
  protected readonly primaryNavigationLinks = [
    { label: 'Portfolio', path: '/dashboard', icon: 'home' },
    { label: 'Positions', path: '/positions', icon: 'swap' },
    { label: 'Explore', path: '/equities', icon: 'explore' },
    { label: 'Cart', path: '/watchlists-cart', icon: 'cart' }
  ];
  protected readonly exploreNavigationLinks = [
    { label: 'Equities', path: '/equities', icon: 'chart' },
    { label: 'Debts', path: '/debts', icon: 'bank' },
    { label: 'F&O', path: '/derivatives', icon: 'query' },
    { label: 'Mutual Funds', path: '/mutual-funds', icon: 'savings' }
  ];
  protected readonly additionalNavigationLinks = [
    { label: 'Portfolio detail', path: '/portfolio' },
    { label: 'Trading Research', path: '/trading' },
    { label: 'Risk', path: '/risk' },
    { label: 'Brokers', path: '/brokers' },
    { label: 'Intelligence', path: '/intelligence' },
    { label: 'Settings', path: '/settings' },
    { label: 'Notifications', path: '/notifications' },
    { label: 'Market Data', path: '/market-data' }
  ];

  protected isExploreRoute(): boolean {
    const path = this.router.url.split(/[?#]/)[0] ?? '';
    return this.exploreNavigationLinks.some(
      link => path === link.path || path.startsWith(`${link.path}/`)
    );
  }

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
