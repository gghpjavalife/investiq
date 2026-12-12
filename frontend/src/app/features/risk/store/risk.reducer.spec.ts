import { describe, expect, it } from 'vitest';
import { assessRiskSuccess } from './risk.actions';
import { initialRiskState, riskReducer } from './risk.reducer';

describe('riskReducer', () => {
  it('stores a blocked guardrail assessment', () => {
    const state = riskReducer(initialRiskState, assessRiskSuccess({
      assessment: {
        approved: false,
        guardrailStatus: 'BLOCKED',
        approvedTrades: [],
        auditTrail: ['Portfolio circuit breaker blocked new buys.'],
        warnings: ['24-hour buy lock']
      }
    }));

    expect(state.assessment?.guardrailStatus).toBe('BLOCKED');
    expect(state.loading).toBe(false);
  });
});
