import { ActionReducer } from '@ngrx/store';
import { clearAuthenticationScopedState } from './authentication.actions';
import { clearAuthenticationScopedStateMetaReducer } from './authentication.meta-reducer';

describe('clearAuthenticationScopedStateMetaReducer', () => {
  it('resets every in-memory feature slice when the authenticated scope changes', () => {
    const reducer: ActionReducer<{ portfolio: string[]; risk: string[] }> = (
      state = { portfolio: [], risk: [] }
    ) => state;
    const scopedReducer = clearAuthenticationScopedStateMetaReducer(reducer);

    expect(scopedReducer(
      { portfolio: ['account-a'], risk: ['account-a'] },
      clearAuthenticationScopedState()
    )).toEqual({ portfolio: [], risk: [] });
  });
});
