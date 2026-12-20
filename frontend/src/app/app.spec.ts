import { Component, OnDestroy, inject, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { provideStore } from '@ngrx/store';
import { App } from './app';
import { AUTHENTICATION, AuthenticationState } from './core/auth/authentication';
import { ResearchWorkspaceService } from './features/watchlists-cart/service/research-workspace.service';
import { mutualFundsReducer } from './features/mutual-funds/store/mutual-funds.reducer';
import { portfolioReducer } from './features/portfolio/store/portfolio.reducer';

let routeActivations = 0;
let routeDestructions = 0;

@Component({
  standalone: true,
  template: '<p data-testid="scope-at-activation">{{ scopeAtActivation }}</p>'
})
class AccountScopedRouteProbe implements OnDestroy {
  private readonly authentication = inject(AUTHENTICATION);
  readonly scopeAtActivation = this.getScopeAtActivation();

  constructor() {
    routeActivations++;
  }

  ngOnDestroy(): void {
    routeDestructions++;
  }

  private getScopeAtActivation(): string {
    const scope = this.authentication.state().storageScope;
    return scope?.kind === 'account' ? scope.id : scope?.kind ?? 'none';
  }
}

describe('App', () => {
  const cartCount = signal<number | null>(null);
  const cartCountError = signal<string | null>(null);
  const authenticationState = signal<AuthenticationState>({
    authenticated: false,
    displayName: null,
    mode: null,
    storageScope: null,
    status: 'checking',
    error: null
  });

  beforeEach(async () => {
    routeActivations = 0;
    routeDestructions = 0;
    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: null,
      storageScope: null,
      status: 'checking',
      error: null
    });
    cartCount.set(null);
    cartCountError.set(null);
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([
          { path: 'settings', component: AccountScopedRouteProbe },
          { path: 'equities', component: AccountScopedRouteProbe },
          { path: 'debts', component: AccountScopedRouteProbe },
          { path: 'derivatives', component: AccountScopedRouteProbe },
          { path: 'mutual-funds', component: AccountScopedRouteProbe },
          {
            path: 'explore',
            children: [
              { path: 'mutual-funds', component: AccountScopedRouteProbe }
            ]
          }
        ]),
        provideStore({
          portfolio: portfolioReducer,
          mutualFunds: mutualFundsReducer
        }),
        {
          provide: AUTHENTICATION,
          useValue: { state: authenticationState }
        },
        {
          provide: ResearchWorkspaceService,
          useValue: { cartCount, cartCountError }
        }
      ],
    })
      .compileComponents();
  });

  it('should create the app', () => {
    const fixture = TestBed.createComponent(App);
    const app = fixture.componentInstance;
    expect(app).toBeTruthy();
  });

  it('should render title', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const compiled = fixture.nativeElement as HTMLElement;
    expect(compiled.querySelector('h1')?.textContent).toContain('GGHP');
  });

  it('hides feature routes until the backend confirms a storage scope', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('router-outlet')
    ).toBeNull();

    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('router-outlet')
    ).not.toBeNull();
  });

  it('recreates mounted feature routes when the verified scope changes or expires', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'account-a' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await router.navigateByUrl('/settings');
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('[data-testid="scope-at-activation"]')?.textContent
    ).toContain('account-a');

    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'account-b' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('[data-testid="scope-at-activation"]')?.textContent
    ).toContain('account-b');
    expect(routeActivations).toBe(2);
    expect(routeDestructions).toBe(1);

    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('[data-testid="scope-at-activation"]')
    ).toBeNull();
    expect(routeDestructions).toBe(2);
  });

  it('shows only the reference shell navigation and omits the technical auth badge', async () => {
    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();

    const compiled = fixture.nativeElement as HTMLElement;
    const primaryLinks = Array.from(
      compiled.querySelectorAll(
        'nav[aria-label="Primary navigation"] a'
      )
    ).map(link => link.getAttribute('href'));

    expect(primaryLinks).toEqual([
      '/dashboard',
      '/positions',
      '/equities',
      '/watchlists-cart',
      '/settings'
    ]);

    expect(compiled.querySelector('.additional-navigation')).toBeNull();
    expect(compiled.querySelector('.auth-status')).toBeNull();
    expect(compiled.querySelector(
      'nav[aria-label="Primary navigation"] a[href="/settings"]'
    )?.textContent).toContain('User Settings');
    expect(compiled.querySelector('button')?.textContent).toContain('Sign in');
  });

  it('shows the scoped cart count in the primary navigation', async () => {
    cartCount.set(4);
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();

    const cartLink = (fixture.nativeElement as HTMLElement)
      .querySelector('nav[aria-label="Primary navigation"] a[href="/watchlists-cart"]');
    expect(cartLink?.textContent).toContain('Cart');
    expect(cartLink?.textContent).toContain('(4)');

    cartCount.set(5);
    fixture.detectChanges();
    expect(cartLink?.textContent).toContain('(5)');
  });

  it('omits the cart count when the scoped cart is empty', async () => {
    cartCount.set(0);
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();

    const cartLink = (fixture.nativeElement as HTMLElement)
      .querySelector('nav[aria-label="Primary navigation"] a[href="/watchlists-cart"]');
    expect(cartLink?.textContent?.trim()).toBe('Cart');
  });

  it('shows the reference Explore tabs on Explore routes', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    await router.navigateByUrl('/equities');
    fixture.detectChanges();

    const exploreLinks = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll(
        'nav[aria-label="Explore navigation"] a'
      )
    ).map(link => link.getAttribute('href'));
    expect(exploreLinks).toEqual([
      '/equities',
      '/debts',
      '/derivatives',
      '/explore/mutual-funds'
    ]);
  });
});
