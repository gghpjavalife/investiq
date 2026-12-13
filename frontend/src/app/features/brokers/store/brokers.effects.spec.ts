import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { Subject, of, throwError } from 'rxjs';
import { AUTHENTICATION, Authentication, AuthenticationState } from '../../../core/auth/authentication';
import { clearAuthenticationScopedState } from '../../../core/auth/store/authentication.actions';
import { PortfolioResponse } from '../../portfolio/model/portfolio.models';
import { PortfolioApiService } from '../../portfolio/service/portfolio-api.service';
import {
  PortfolioStorageService,
  StoredBrokerSyncSnapshot
} from '../../portfolio/service/portfolio-storage.service';
import { brokerSnapshotLoaded } from '../../portfolio/store/portfolio.actions';
import {
  selectCalculatedHoldings,
  selectPortfolioSummary
} from '../../portfolio/store/portfolio.selectors';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { BrokersApiService } from '../service/brokers-api.service';
import { BrokerSyncFeed, BrokerSyncFeedDiagnostic, BrokerSyncResponse } from '../model/broker.models';
import { brokersReducer } from './brokers.reducer';
import { BrokersEffects } from './brokers.effects';
import {
  selectBrokerSyncErrors,
  selectBrokerSyncResults
} from './brokers.selectors';
import {
  disconnectBroker,
  loadBrokersSuccess,
  setBrokerAutoRefreshEnabled,
  syncBroker,
  syncBrokerSuccess
} from './brokers.actions';

const holding: BrokerSyncResponse['holdings']['holdings'][number] = {
  symbol: 'ABC',
  assetType: 'Equity',
  quantity: 2,
  averageCost: 10,
  marketPrice: 12,
  marketValue: 24,
  profitLoss: 4,
  returnPercentage: 20,
  allocationPercentage: 100
};
const tradingHolding: BrokerSyncResponse['positions']['holdings'][number] = {
  ...holding,
  symbol: 'XYZ',
  assetType: 'Trading'
};
const portfolio: PortfolioResponse = {
  grossExposure: 24,
  netMarketValue: 24,
  investedValue: 20,
  profitLoss: 4,
  returnPercentage: 20,
  holdings: [holding]
};

class TestAuthentication extends Authentication {
  readonly state = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });

  initialize(): Promise<void> { return Promise.resolve(); }
  login(): void {}
  logout(): Promise<void> { return Promise.resolve(); }
  csrfHeader(): null { return null; }
  markSessionExpired(): void {}
}

describe('BrokersEffects sync', () => {
  let api: {
    list: ReturnType<typeof vi.fn>;
    sync: ReturnType<typeof vi.fn>;
    disconnect: ReturnType<typeof vi.fn>;
  };
  let storage: {
    loadBrokerSyncSnapshot: ReturnType<typeof vi.fn>;
    loadBrokerSyncSnapshotForIdentity: ReturnType<typeof vi.fn>;
    saveBrokerSyncSnapshot: ReturnType<typeof vi.fn>;
    clearBrokerSyncPointer: ReturnType<typeof vi.fn>;
  };
  let portfolioApi: { calculate: ReturnType<typeof vi.fn> };
  let authentication: TestAuthentication;

  beforeEach(() => {
    api = {
      list: vi.fn().mockReturnValue(of([])),
      sync: vi.fn(),
      disconnect: vi.fn()
    };
    storage = {
      loadBrokerSyncSnapshot: vi.fn().mockResolvedValue(undefined),
      loadBrokerSyncSnapshotForIdentity: vi.fn().mockResolvedValue(undefined),
      saveBrokerSyncSnapshot: vi.fn().mockResolvedValue(undefined),
      clearBrokerSyncPointer: vi.fn().mockResolvedValue(undefined)
    };
    portfolioApi = {
      calculate: vi.fn().mockReturnValue(of(portfolio))
    };
    authentication = new TestAuthentication();
    TestBed.configureTestingModule({
      providers: [
        provideStore({ brokers: brokersReducer, portfolio: portfolioReducer }),
        provideEffects([BrokersEffects]),
        { provide: AUTHENTICATION, useValue: authentication },
        { provide: BrokersApiService, useValue: api },
        { provide: PortfolioApiService, useValue: portfolioApi },
        { provide: PortfolioStorageService, useValue: storage }
      ]
    });
  });

  it('persists and publishes one broker-calculated account snapshot', async () => {
    const result = syncResult({
      feedDiagnostics: diagnostics({
        MUTUAL_FUNDS: diagnostic('UNSUPPORTED', 'Mutual-fund feed is not supported.')
      })
    });
    api.sync.mockReturnValue(of(result));
    const store = TestBed.inject(Store);
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.accountIdentity?.identifier)
        .toBe('synthetic-account');
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });

    expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX).toBeUndefined();
    expect(storage.saveBrokerSyncSnapshot).toHaveBeenCalledWith(
      expect.objectContaining({ broker: 'UPSTOX', accountIdentity: result.accountIdentity })
    );
    expect(store.selectSignal(selectPortfolioSummary)().netMarketValue).toBe(24);
  });

  it('starts one initial sync for a connected local broker with no saved snapshot', async () => {
    api.sync.mockReturnValue(of(syncResult()));
    const store = TestBed.inject(Store);
    store.dispatch(setBrokerAutoRefreshEnabled({ enabled: false }));
    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Broker is connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));

    await vi.waitFor(() => {
      expect(api.sync).toHaveBeenCalledTimes(1);
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeDefined();
    });
  });

  it('does not overlap manual and automatic sync requests', async () => {
    const response = new Subject<BrokerSyncResponse>();
    api.sync.mockReturnValue(response);
    const store = TestBed.inject(Store);

    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    expect(api.sync).toHaveBeenCalledTimes(1);

    response.next(syncResult());
    response.complete();
    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeDefined();
    });
  });

  it('merges a successful feed with the last-good failed feed and recalculates through Java API', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      positions: summary([tradingHolding]),
      portfolio: {
        ...portfolio,
        holdings: [holding, tradingHolding]
      },
      lastSuccessfulSyncAt: '2026-12-13T04:30:00Z'
    });
    const partial = syncResult({
      availableCash: 75,
      holdings: summary([{ ...holding, marketPrice: 15 }]),
      positions: summary([]),
      portfolio: summary([{ ...holding, marketPrice: 15 }]),
      feedDiagnostics: diagnostics({
        TRADING: diagnostic('ERROR', 'Trading positions timed out.')
      }),
      attemptedAt: '2026-12-13T04:31:00Z',
      lastSuccessfulSyncAt: '2026-12-13T04:31:00Z'
    });
    api.sync.mockReturnValue(of(partial));
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(previous),
      snapshot: previous
    } satisfies StoredBrokerSyncSnapshot);
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    portfolioApi.calculate.mockReturnValue(of({
      ...portfolio,
      holdings: [
        { ...holding, marketPrice: 15 },
        tradingHolding
      ],
      netMarketValue: 39
    }));

    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding, tradingHolding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.feedDiagnostics.TRADING?.status)
        .toBe('ERROR');
      expect(store.selectSignal(selectPortfolioSummary)().netMarketValue).toBe(39);
    });

    const saved = storage.saveBrokerSyncSnapshot.mock.calls.at(-1)?.[0] as BrokerSyncResponse;
    expect(saved.availableCash).toBe(75);
    expect(saved.positions.holdings).toEqual([tradingHolding]);
    expect(saved.portfolio.holdings).toHaveLength(2);
    expect(portfolioApi.calculate).toHaveBeenCalledWith([
      expect.objectContaining({ symbol: 'ABC', marketPrice: 15 }),
      expect.objectContaining({ symbol: 'XYZ', assetType: 'Trading' })
    ]);
  });

  it('preserves the whole last-good snapshot when every broker feed fails', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      positions: summary([tradingHolding]),
      portfolio: { ...portfolio, holdings: [holding, tradingHolding] },
      availableCash: 50
    });
    const failed = syncResult({
      availableCash: null,
      holdings: summary([]),
      positions: summary([]),
      mutualFunds: summary([]),
      portfolio: summary([]),
      feedDiagnostics: diagnostics({
        CASH: diagnostic('ERROR', 'Cash request failed.'),
        TRADING: diagnostic('ERROR', 'Positions request failed.'),
        EQUITY: diagnostic('ERROR', 'Holdings request failed.'),
        MUTUAL_FUNDS: diagnostic('ERROR', 'Mutual-fund request failed.')
      }),
      lastSuccessfulSyncAt: null
    });
    api.sync.mockReturnValue(of(failed));
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding, tradingHolding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX)
        .toContain('Cash request failed');
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.availableCash).toBe(50);
    });

    expect(store.selectSignal(selectPortfolioSummary)().netMarketValue).toBe(24);
    expect(store.selectSignal(selectCalculatedHoldings)()).toHaveLength(1);
    expect(storage.saveBrokerSyncSnapshot).toHaveBeenCalledWith(
      expect.objectContaining({
        availableCash: 50,
        portfolio: expect.objectContaining({ holdings: expect.any(Array) })
      })
    );
  });

  it('does not reuse another identified account snapshot when the current identity is unavailable', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      portfolio: { ...portfolio, holdings: [holding] }
    });
    const unknownAccount = syncResult({
      accountIdentity: null,
      availableCash: null,
      holdings: summary([]),
      positions: summary([]),
      mutualFunds: summary([]),
      portfolio: summary([]),
      feedDiagnostics: diagnostics({
        CASH: diagnostic('ERROR', 'Cash request failed.'),
        TRADING: diagnostic('ERROR', 'Positions request failed.'),
        EQUITY: diagnostic('ERROR', 'Holdings request failed.'),
        MUTUAL_FUNDS: diagnostic('ERROR', 'Mutual-fund request failed.'),
        ACCOUNT_PROFILE: diagnostic('ERROR', 'Account profile unavailable.')
      }),
      lastSuccessfulSyncAt: null
    });
    api.sync.mockReturnValue(of(unknownAccount));
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.accountIdentity)
        .toBeNull();
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });

    expect(portfolioApi.calculate).not.toHaveBeenCalled();
    expect(storage.saveBrokerSyncSnapshot).toHaveBeenCalledWith(
      expect.objectContaining({
        accountIdentity: null,
        portfolio: expect.objectContaining({ holdings: [] })
      })
    );
  });

  it('does not publish an in-flight response after the verified owner scope changes', async () => {
    const response = new Subject<BrokerSyncResponse>();
    api.sync.mockReturnValue(response);
    const store = TestBed.inject(Store);
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    authentication.state.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: `account-${'b'.repeat(64)}` },
      status: 'authenticated',
      error: null
    });
    store.dispatch(clearAuthenticationScopedState());
    response.next(syncResult());
    response.complete();

    await Promise.resolve();
    expect(storage.saveBrokerSyncSnapshot).not.toHaveBeenCalled();
    expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeUndefined();
  });

  it('records a request-level 423 backoff while preserving last-good data', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      portfolio: { ...portfolio, holdings: [holding] }
    });
    api.sync.mockReturnValue(throwError(() => ({ status: 423 })));
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(previous),
      snapshot: previous
    });
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX).toContain(
        'last successful data remains available'
      );
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.attemptedAt)
        .not.toBe(previous.attemptedAt);
    });

    const failed = store.selectSignal(selectBrokerSyncResults)().UPSTOX;
    expect(Date.parse(failed!.nextAutoRefreshAt) - Date.parse(failed!.attemptedAt))
      .toBe(600_000);
    expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
  });

  it('extends a request-level 423 cooldown through the settlement window', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T19:00:00Z'));
    try {
      api.sync.mockReturnValue(throwError(() => ({ status: 423 })));
      const store = TestBed.inject(Store);
      store.dispatch(syncBroker({ broker: 'UPSTOX' }));
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();

      const result = store.selectSignal(selectBrokerSyncResults)().UPSTOX;
      expect(result?.attemptedAt).toBe('2026-12-14T19:00:00.000Z');
      expect(result?.nextAutoRefreshAt).toBe('2026-12-14T20:00:00.000Z');
      expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX).toContain(
        'last successful data remains available'
      );
    } finally {
      vi.useRealTimers();
    }
  });

  it('clears in-memory holdings on disconnect even if deleting the stored pointer fails', async () => {
    api.disconnect.mockReturnValue(of({
      broker: 'UPSTOX',
      status: 'DISCONNECTED',
      message: 'Disconnected.'
    }));
    storage.clearBrokerSyncPointer.mockRejectedValue(new Error('IndexedDB unavailable.'));
    const store = TestBed.inject(Store);
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio
    }));
    store.dispatch(disconnectBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });

    expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeUndefined();
  });

  it('restores persisted per-account holdings and sync metadata when connected', async () => {
    const result = syncResult();
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(result),
      snapshot: result
    } satisfies StoredBrokerSyncSnapshot);
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Broker is connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.lastSuccessfulSyncAt)
        .toBe(result.lastSuccessfulSyncAt);
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });
  });
});

function summary(holdings: BrokerSyncResponse['holdings']['holdings']) {
  return {
    grossExposure: holdings.reduce((sum, item) => sum + item.marketValue, 0),
    netMarketValue: holdings.reduce((sum, item) => sum + item.marketValue, 0),
    investedValue: holdings.reduce((sum, item) => sum + item.quantity * item.averageCost, 0),
    profitLoss: holdings.reduce((sum, item) => sum + item.profitLoss, 0),
    returnPercentage: 0,
    holdings
  };
}

function diagnostic(
  status: BrokerSyncFeedDiagnostic['status'],
  message: string
): BrokerSyncFeedDiagnostic {
  return {
    status,
    message,
    attemptedAt: '2026-12-13T04:31:00Z',
    completedAt: '2026-12-13T04:31:00Z',
    httpStatus: null,
    retryAt: null,
    lastSuccessfulAt: null
  };
}

function diagnostics(
  overrides: Partial<Record<BrokerSyncFeed, BrokerSyncFeedDiagnostic>> = {}
): BrokerSyncResponse['feedDiagnostics'] {
  return {
    CASH: diagnostic('SUCCESS', 'Cash refreshed.'),
    TRADING: diagnostic('SUCCESS', 'Positions refreshed.'),
    EQUITY: diagnostic('SUCCESS', 'Holdings refreshed.'),
    MUTUAL_FUNDS: diagnostic('SUCCESS', 'Mutual funds refreshed.'),
    ACCOUNT_PROFILE: diagnostic('SUCCESS', 'Account identity refreshed.'),
    ...overrides
  };
}

function syncResult(
  overrides: Partial<BrokerSyncResponse> = {}
): BrokerSyncResponse {
  const fetchedAt = overrides.fetchedAt ?? '2026-12-13T04:30:00Z';
  return {
    broker: 'UPSTOX',
    availableCash: 50,
    holdings: summary([holding]),
    positions: summary([]),
    mutualFunds: summary([]),
    portfolio,
    fetchedAt,
    accountIdentity: { displayName: 'Synthetic account', identifier: 'synthetic-account' },
    attemptedAt: '2026-12-13T04:30:00Z',
    lastSuccessfulSyncAt: fetchedAt,
    nextAutoRefreshAt: '2026-12-13T04:31:00Z',
    feedDiagnostics: diagnostics(),
    ...overrides
  };
}

function metadata(result: BrokerSyncResponse): StoredBrokerSyncSnapshot['metadata'] {
  return {
    broker: result.broker,
    accountIdentity: result.accountIdentity,
    fetchedAt: result.fetchedAt,
    attemptedAt: result.attemptedAt,
    lastSuccessfulSyncAt: result.lastSuccessfulSyncAt,
    nextAutoRefreshAt: result.nextAutoRefreshAt,
    feedDiagnostics: result.feedDiagnostics,
    syncError: result.syncError
  };
}
