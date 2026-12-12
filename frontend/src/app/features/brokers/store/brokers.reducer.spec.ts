import { describe, expect, it } from 'vitest';
import { initiateBrokerConnectionSuccess, loadBrokersSuccess } from './brokers.actions';
import { brokersReducer, initialBrokersState } from './brokers.reducer';

describe('brokersReducer', () => {
  it('stores safe capability and connection data without state or credentials', () => {
    const listed = brokersReducer(initialBrokersState, loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'DISCONNECTED'
      }]
    }));
    const connected = brokersReducer(listed, initiateBrokerConnectionSuccess({
      initiation: {
        broker: 'UPSTOX',
        status: 'CONNECTING',
        authMethod: 'UPSTOX_OAUTH2',
        callbackPath: '/api/v1/brokers/UPSTOX/oauth/callback',
        message: 'Provider exchange deferred'
      }
    }));

    expect(connected.brokers[0].connectionStatus).toBe('DISCONNECTED');
    expect(connected.initiations.UPSTOX?.status).toBe('CONNECTING');
    expect(JSON.stringify(connected)).not.toContain('state');
    expect(JSON.stringify(connected)).not.toContain('token');
  });
});
