import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { environment } from '../../../environments/environment';
import { AUTHENTICATION, ApplicationAuthenticationService } from './authentication';
import { apiErrorInterceptor } from '../http/api-error.interceptor';

describe('ApplicationAuthenticationService', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        ApplicationAuthenticationService,
        provideHttpClient(withInterceptors([apiErrorInterceptor])),
        provideHttpClientTesting(),
        {
          provide: AUTHENTICATION,
          useExisting: ApplicationAuthenticationService
        }
      ]
    });
  });

  afterEach(() => {
    TestBed.inject(HttpTestingController).verify();
  });

  it('initializes local authentication without sending credentials', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const initialization = service.initialize();
    const request = TestBed.inject(HttpTestingController).expectOne(
      `${environment.apiUrl}/api/v1/auth/session`
    );

    expect(request.request.method).toBe('GET');
    expect(request.request.headers.has('Authorization')).toBe(false);
    expect(request.request.withCredentials).toBe(true);
    expect(request.request.params.keys()).toEqual([]);
    request.flush({
      success: true,
      data: { authenticated: true, mode: 'local', storageScope: 'local' }
    });
    await initialization;

    expect(service.state()).toEqual({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
  });

  it('accepts only a backend-provided opaque scope for authenticated OIDC users', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const initialization = service.initialize();
    const request = TestBed.inject(HttpTestingController).expectOne(
      `${environment.apiUrl}/api/v1/auth/session`
    );
    const accountId = `account-${'a'.repeat(64)}`;
    request.flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: accountId }
    });
    const csrfRequest = TestBed.inject(HttpTestingController).expectOne(
      `${environment.apiUrl}/api/v1/auth/csrf`
    );
    csrfRequest.flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'in-memory-test-token' }
    });
    await initialization;

    expect(service.state().storageScope).toEqual({ kind: 'account', id: accountId });
    expect(JSON.stringify(service.state())).not.toContain('in-memory-test-token');
  });

  it('clears the active scope while rechecking and switches to the verified account scope', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const http = TestBed.inject(HttpTestingController);
    const firstInitialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'a'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'first-session-token' }
    });
    await firstInitialization;

    const secondInitialization = service.initialize();
    expect(service.state().status).toBe('checking');
    expect(service.state().storageScope).toBeNull();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'b'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'second-session-token' }
    });
    await secondInitialization;

    expect(service.state().storageScope).toEqual({
      kind: 'account',
      id: `account-${'b'.repeat(64)}`
    });
  });

  it('rejects a frontend-supplied or malformed scope in the session response', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const initialization = service.initialize();
    TestBed.inject(HttpTestingController)
      .expectOne(`${environment.apiUrl}/api/v1/auth/session`)
      .flush({
        success: true,
        data: { authenticated: true, mode: 'oidc', storageScope: '../../investiq-local' }
      });
    await initialization;

    expect(service.state().authenticated).toBe(false);
    expect(service.state().storageScope).toBeNull();
  });

  it('exposes an unavailable state when the backend rejects the local request', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const initialization = service.initialize();
    TestBed.inject(HttpTestingController)
      .expectOne(`${environment.apiUrl}/api/v1/auth/session`)
      .flush(
        { message: 'Unauthorized' },
        { status: 401, statusText: 'Unauthorized' }
      );
    await initialization;

    expect(service.state().authenticated).toBe(false);
    expect(service.state().status).toBe('unavailable');
    expect(service.state().storageScope).toBeNull();
    expect(service.state().error).toBe('Backend authentication is unavailable.');
  });

  it('keeps an unauthenticated shared deployment available for login', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const initialization = service.initialize();
    TestBed.inject(HttpTestingController)
      .expectOne(`${environment.apiUrl}/api/v1/auth/session`)
      .flush({
        success: true,
        data: { authenticated: false, mode: 'oidc', storageScope: null }
      });
    await initialization;

    expect(service.state()).toEqual({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
  });

  it('uses the in-memory CSRF token for logout without exposing it in authentication state', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const http = TestBed.inject(HttpTestingController);
    const initialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'c'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'logout-csrf-token' }
    });
    await initialization;

    const logout = service.logout();
    const request = http.expectOne(`${environment.apiUrl}/api/v1/auth/logout`);
    expect(request.request.method).toBe('POST');
    expect(request.request.withCredentials).toBe(true);
    expect(request.request.headers.get('X-CSRF-TOKEN')).toBe('logout-csrf-token');
    request.flush(null, { status: 204, statusText: 'No Content' });
    await logout;

    expect(service.state().status).toBe('unauthenticated');
    expect(JSON.stringify(service.state())).not.toContain('logout-csrf-token');
  });

  it('clears the authenticated scope when a protected API reports session expiration', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const http = TestBed.inject(HttpTestingController);
    const initialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'d'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'expiry-test-token' }
    });
    await initialization;

    TestBed.inject(HttpClient).get(`${environment.apiUrl}/api/v1/protected`).subscribe({
      error: () => undefined
    });
    http.expectOne(`${environment.apiUrl}/api/v1/protected`).flush(
      { message: 'Unauthorized' },
      { status: 401, statusText: 'Unauthorized' }
    );

    expect(service.state().status).toBe('unauthenticated');
    expect(service.state().storageScope).toBeNull();
    expect(service.state().error).toContain('session has expired');
  });

  it('discards an API response started under a previous authenticated account', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const http = TestBed.inject(HttpTestingController);
    const firstInitialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'e'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'first-account-token' }
    });
    await firstInitialization;

    let responseError: unknown;
    TestBed.inject(HttpClient).get(`${environment.apiUrl}/api/v1/private-data`).subscribe({
      error: error => responseError = error
    });
    const staleRequest = http.expectOne(`${environment.apiUrl}/api/v1/private-data`);

    const secondInitialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'f'.repeat(64)}` }
    });
    http.expectOne(`${environment.apiUrl}/api/v1/auth/csrf`).flush({
      success: true,
      data: { headerName: 'X-CSRF-TOKEN', token: 'second-account-token' }
    });
    await secondInitialization;
    staleRequest.flush({ privateValue: 'account-a-data' });

    expect(responseError).toBeInstanceOf(Error);
    expect((responseError as Error).message).toContain('authenticated account changed');
  });
});
