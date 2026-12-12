import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, map, throwError } from 'rxjs';
import {
  AUTHENTICATION,
  Authentication,
  PersonalDataScope
} from '../auth/authentication';
import { ApiError } from './api-error';
import { environment } from '../../../environments/environment';

export const apiErrorInterceptor: HttpInterceptorFn = (request, next) => {
  const authentication = inject(AUTHENTICATION, { optional: true });
  const state = authentication?.state();
  const apiBase = environment.apiUrl === ''
    ? '/api/'
    : `${environment.apiUrl}/api/`;
  const isApiRequest = request.url.startsWith('/api/')
    || request.url.startsWith(apiBase);
  const isAuthenticationEndpoint = request.url.includes('/api/v1/auth/');
  const expectedScope = state?.storageScope ?? null;
  const requestUrl = isApiRequest && authentication
    ? request.clone({
      withCredentials: true,
      setHeaders: csrfHeaders(request.method, request.url, authentication)
    })
    : request;

  return next(requestUrl).pipe(
    map(event => {
      if (
        event instanceof HttpResponse
        && isApiRequest
        && !isAuthenticationEndpoint
        && authentication
        && !sameScope(expectedScope, authentication.state().storageScope)
      ) {
        throw new Error(
          'The response was discarded because the authenticated account changed.'
        );
      }
      return event;
    }),
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse) {
        if (error.status === 401) {
          authentication?.markSessionExpired();
        }
        const apiError = error.error as Partial<ApiError> | null;
        if (apiError?.code && apiError.message) {
          return throwError(() => apiError as ApiError);
        }
        return throwError(() => ({
          success: false,
          code: error.status === 0 ? 'NETWORK_ERROR' : 'HTTP_ERROR',
          message: error.status === 0
            ? 'The server could not be reached'
            : 'The request could not be completed',
          correlationId: '',
          timestamp: new Date().toISOString(),
          fieldErrors: []
        } satisfies ApiError));
      }
      return throwError(() => error);
    })
  );
};

function csrfHeaders(
  method: string,
  url: string,
  authentication: Authentication
): Record<string, string> {
  if (
    url.endsWith('/api/v1/auth/csrf')
    || ['GET', 'HEAD', 'OPTIONS'].includes(method.toUpperCase())
  ) {
    return {};
  }
  const session = authentication.state();
  if (session.mode !== 'oidc') {
    return {};
  }
  const csrf = authentication.csrfHeader();
  if (csrf === null) {
    throw new Error('The request was blocked because CSRF protection is not initialized.');
  }
  return { [csrf.name]: csrf.value };
}

function sameScope(
  expected: PersonalDataScope | null,
  current: PersonalDataScope | null
): boolean {
  if (expected === null || current === null || expected.kind !== current.kind) {
    return expected === current;
  }
  return expected.kind === 'local'
    || (current.kind === 'account' && expected.id === current.id);
}
