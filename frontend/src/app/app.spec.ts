import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { App } from './app';
import { AUTHENTICATION, AuthenticationState } from './core/auth/authentication';

describe('App', () => {
  const authenticationState = signal<AuthenticationState>({
    authenticated: false,
    displayName: null,
    mode: null,
    status: 'checking',
    error: null
  });

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([]),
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
