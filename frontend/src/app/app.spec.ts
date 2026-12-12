import { Component, OnDestroy, inject, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { provideStore } from '@ngrx/store';
import { App } from './app';
import { AUTHENTICATION, AuthenticationState } from './core/auth/authentication';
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
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([{ path: 'settings', component: AccountScopedRouteProbe }]),
        provideStore({
          portfolio: portfolioReducer,
          mutualFunds: mutualFundsReducer
        }),
        {
          provide: AUTHENTICATION,
          useValue: { state: authenticationState }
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
    expect(compiled.querySelector('h1')?.textContent).toContain('InvestIQ');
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

  it('provides primary navigation for every implemented feature route', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();

    const links = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('nav a')
    ).map(link => link.getAttribute('href'));

    expect(links).toEqual([
      '/dashboard',
      '/portfolio',
      '/equities',
      '/risk',
      '/trading',
      '/brokers',
      '/intelligence',
      '/mutual-funds',
      '/watchlists-cart',
      '/settings',
      '/notifications',
      '/market-data'
    ]);
  });
});
