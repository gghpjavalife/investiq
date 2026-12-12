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
    request.flush({
      success: true,
      data: { authenticated: true, mode: 'local' }
    });
    await initialization;

    expect(service.state()).toEqual({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      status: 'authenticated',
      error: null
    });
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
    expect(service.state().error).toBe('Backend authentication is unavailable.');
  });
});
