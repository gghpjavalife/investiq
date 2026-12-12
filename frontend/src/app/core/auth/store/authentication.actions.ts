import { createAction } from '@ngrx/store';

export const clearAuthenticationScopedState = createAction(
  '[Authentication] Clear Account-Scoped State'
);
