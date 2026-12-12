import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideStore } from '@ngrx/store';
import { App } from './app';
import { AUTHENTICATION, AuthenticationState } from './core/auth/authentication';
import { mutualFundsReducer } from './features/mutual-funds/store/mutual-funds.reducer';
import { portfolioReducer } from './features/portfolio/store/portfolio.reducer';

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
        provideRouter([]),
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
