import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { environment } from '../../../environments/environment';
import { ApplicationAuthenticationService } from './authentication';

describe('ApplicationAuthenticationService', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        ApplicationAuthenticationService,
        provideHttpClient(),
        provideHttpClientTesting()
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
    expect(request.request.withCredentials).toBe(false);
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
    await initialization;

    expect(service.state().storageScope).toEqual({ kind: 'account', id: accountId });
  });

  it('clears the active scope while rechecking and switches to the verified account scope', async () => {
    const service = TestBed.inject(ApplicationAuthenticationService);
    const http = TestBed.inject(HttpTestingController);
    const firstInitialization = service.initialize();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'a'.repeat(64)}` }
    });
    await firstInitialization;

    const secondInitialization = service.initialize();
    expect(service.state().status).toBe('checking');
    expect(service.state().storageScope).toBeNull();
    http.expectOne(`${environment.apiUrl}/api/v1/auth/session`).flush({
      success: true,
      data: { authenticated: true, mode: 'oidc', storageScope: `account-${'b'.repeat(64)}` }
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
});
