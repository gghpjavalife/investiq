import { MetaReducer } from '@ngrx/store';
import { clearAuthenticationScopedState } from './authentication.actions';

export const clearAuthenticationScopedStateMetaReducer: MetaReducer = reducer =>
  (state, action) => action.type === clearAuthenticationScopedState.type
    ? reducer(undefined, action)
    : reducer(state, action);
