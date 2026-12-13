import { describe, expect, it } from 'vitest';
import {
  initiateBrokerConnectionSuccess,
  loadBrokersSuccess,
  syncBrokerFailure,
  syncBrokerSuccess
} from './brokers.actions';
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

  it('keeps synchronization failures scoped to a broker and preserves last successful data', () => {
    const result = {
      broker: 'UPSTOX' as const,
      availableCash: null,
      holdings: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      positions: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      fetchedAt: '2026-12-13T04:30:00Z'
    };
    const loaded = brokersReducer(initialBrokersState, syncBrokerSuccess({ result }));
    const failed = brokersReducer(loaded, syncBrokerFailure({
      broker: 'UPSTOX',
      message: 'Broker synchronization is unavailable'
    }));

    expect(failed.syncResults.UPSTOX).toEqual(result);
    expect(failed.syncErrors.UPSTOX).toBe('Broker synchronization is unavailable');
    expect(failed.error).toBe('Broker synchronization is unavailable');

    const recovered = brokersReducer(failed, syncBrokerSuccess({ result }));
    expect(recovered.syncErrors.UPSTOX).toBeUndefined();
    expect(recovered.error).toBeNull();
  });
});
