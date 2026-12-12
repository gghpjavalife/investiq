import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';
import { ApiError } from './api-error';

export const apiErrorInterceptor: HttpInterceptorFn = (request, next) =>
  next(request).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse) {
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
