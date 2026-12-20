import { describe, expect, it } from 'vitest';
import {
  initiateBrokerConnectionSuccess,
  disconnectBroker,
  disconnectBrokerFailure,
  disconnectBrokerSuccess,
  loadBrokersSuccess,
  setBrokerAutoRefreshEnabled,
  syncBroker,
  syncBrokerFailure,
  syncBrokerSuccess
} from './brokers.actions';
import { brokersReducer, initialBrokersState } from './brokers.reducer';

describe('brokersReducer', () => {
  it('defaults auto-refresh on and pauses it immediately when disabled or disconnected', () => {
    expect(initialBrokersState.autoRefreshEnabled).toBe(true);

    const disabled = brokersReducer(initialBrokersState, setBrokerAutoRefreshEnabled({
      enabled: false
    }));
    expect(disabled.autoRefreshEnabled).toBe(false);

    const listed = brokersReducer(disabled, loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Broker is connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));
    const disconnecting = brokersReducer(listed, disconnectBroker({
      broker: 'UPSTOX',
      previousStatus: 'CONNECTED'
    }));
    expect(disconnecting.autoRefreshEnabled).toBe(false);
    expect(disconnecting.brokers[0].connectionStatus).toBe('DISCONNECTING');
  });

  it('stores safe capability and connection data without state or credentials', () => {
    const listed = brokersReducer(initialBrokersState, loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'DISCONNECTED',
        connectionMessage: 'No broker credentials are stored.',
        configurationSaved: false,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));
    const connected = brokersReducer(listed, initiateBrokerConnectionSuccess({
      initiation: {
        broker: 'UPSTOX',
        status: 'CONNECTING',
        authMethod: 'UPSTOX_OAUTH2',
        message: 'Continue at the broker to authorize this connection.'
      }
    }));

    expect(connected.brokers[0].connectionStatus).toBe('DISCONNECTED');
    expect(connected.initiations.UPSTOX?.status).toBe('CONNECTING');
    expect(JSON.stringify(connected)).not.toContain('state');
    expect(JSON.stringify(connected)).not.toContain('token');
  });

  it('updates only safe connection status when a broker is disconnected', () => {
    const listed = brokersReducer(initialBrokersState, loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Broker is connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));
    const disconnected = brokersReducer(listed, disconnectBrokerSuccess({
      broker: 'UPSTOX',
      status: 'DISCONNECTED',
      message: 'Local credentials were removed.'
    }));

    expect(disconnected.brokers[0].connectionStatus).toBe('DISCONNECTED');
    expect(disconnected.brokers[0].connectionMessage).toBe('Local credentials were removed.');
    expect(JSON.stringify(disconnected)).not.toContain('access_token');
  });

  it('marks only the target broker as disconnecting and restores it after failure', () => {
    const listed = brokersReducer(initialBrokersState, loadBrokersSuccess({
      brokers: [
        {
          id: 'UPSTOX',
          displayName: 'Upstox',
          authMethod: 'UPSTOX_OAUTH2',
          capabilities: ['ACCOUNT'],
          connectionStatus: 'CONNECTED',
          connectionMessage: 'Broker is connected.',
          configurationSaved: true,
          credentialStorageAvailable: true,
          authorizationAvailable: true
        },
        {
          id: 'ZERODHA',
          displayName: 'Zerodha',
          authMethod: 'ZERODHA_REQUEST_TOKEN',
          capabilities: ['ACCOUNT'],
          connectionStatus: 'CONNECTED',
          connectionMessage: 'Broker is connected.',
          configurationSaved: true,
          credentialStorageAvailable: true,
          authorizationAvailable: true
        }
      ]
    }));
    const disconnecting = brokersReducer(listed, disconnectBroker({
      broker: 'UPSTOX',
      previousStatus: 'CONNECTED'
    }));
    expect(disconnecting.brokers.map(broker => broker.connectionStatus))
      .toEqual(['DISCONNECTING', 'CONNECTED']);

    const restored = brokersReducer(disconnecting, disconnectBrokerFailure({
      broker: 'UPSTOX',
      status: 'CONNECTED',
      message: 'Could not disconnect the broker.'
    }));
    expect(restored.brokers.map(broker => broker.connectionStatus))
      .toEqual(['CONNECTED', 'CONNECTED']);
    expect(restored.error).toBe('Could not disconnect the broker.');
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
      portfolio: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      mutualFunds: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      fetchedAt: '2026-12-13T04:30:00Z',
      accountIdentity: null,
      attemptedAt: '2026-12-13T04:30:00Z',
      lastSuccessfulSyncAt: '2026-12-13T04:30:00Z',
      nextAutoRefreshAt: '2026-12-13T04:31:00Z',
      feedDiagnostics: {}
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

  it('clears only the automatic cooldown when a manual refresh starts', () => {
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
      portfolio: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      mutualFunds: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      fetchedAt: '2026-12-13T04:30:00Z',
      accountIdentity: null,
      attemptedAt: '2026-12-13T04:30:00Z',
      lastSuccessfulSyncAt: '2026-12-13T04:30:00Z',
      nextAutoRefreshAt: '2026-12-13T04:40:00Z',
      feedDiagnostics: {
        CASH: {
          status: 'ERROR' as const,
          message: 'Broker ledger locked.',
          attemptedAt: '2026-12-13T04:30:00Z',
          completedAt: '2026-12-13T04:30:00Z',
          httpStatus: 423,
          retryAt: '2026-12-13T04:40:00Z',
          lastSuccessfulAt: null
        }
      }
    };
    const loaded = brokersReducer(initialBrokersState, syncBrokerSuccess({ result }));
    const manual = brokersReducer(loaded, syncBroker({
      broker: 'UPSTOX',
      manual: true,
      requestedAt: '2026-12-13T04:31:00Z'
    }));

    expect(manual.syncResults.UPSTOX?.nextAutoRefreshAt).toBe('2026-12-13T04:31:00Z');
    expect(manual.syncResults.UPSTOX?.lastSuccessfulSyncAt)
      .toBe('2026-12-13T04:30:00Z');
    expect(manual.syncResults.UPSTOX?.feedDiagnostics.CASH?.httpStatus).toBe(423);
    expect(manual.loading).toBe(true);
  });
});
