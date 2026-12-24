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
  selectPortfolioError,
  selectPortfolioHoldings,
  selectPortfolioSnapshotSource,
  selectPortfolioSummary
} from '../../portfolio/store/portfolio.selectors';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { BrokersApiService } from '../service/brokers-api.service';
import {
  BrokerDescriptor,
  BrokerId,
  BrokerSyncFeed,
  BrokerSyncFeedDiagnostic,
  BrokerSyncResponse
} from '../model/broker.models';
import { brokersReducer } from './brokers.reducer';
import { BrokersEffects } from './brokers.effects';
import {
  selectSelectedBrokerId,
  selectBrokerSyncErrors,
  selectBrokerSyncResults
} from './brokers.selectors';
import {
  disconnectBroker,
  loadBrokersForSnapshotRestore,
  loadBrokersSuccess,
  setBrokerAutoRefreshEnabled,
  setSelectedBroker,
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
const mutualFundHolding: NonNullable<BrokerSyncResponse['mutualFundHoldings']>[number] = {
  instrumentKey: 'INF200K01T51',
  folio: 'FOLIO-A',
  fund: 'Fund A',
  quantity: 2,
  averagePrice: 10,
  lastPrice: 12,
  lastPriceDate: '2026-03-06',
  pnl: 4,
  pledgedQuantity: 0,
  investedValue: 20,
  marketValue: 24,
  returnPercentage: 20,
  allocationPercentage: 100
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
    loadLastSelectedBroker: ReturnType<typeof vi.fn>;
    saveLastSelectedBroker: ReturnType<typeof vi.fn>;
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
      loadLastSelectedBroker: vi.fn().mockResolvedValue(null),
      saveLastSelectedBroker: vi.fn().mockResolvedValue(undefined),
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
    store.dispatch(setSelectedBroker({ broker: 'UPSTOX' }));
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

  it('restores a fresh snapshot for the last selected connected broker without syncing', async () => {
    const result = syncResult({
      broker: 'ZERODHA',
      nextAutoRefreshAt: new Date(Date.now() + 60_000).toISOString()
    });
    storage.loadLastSelectedBroker.mockResolvedValue('ZERODHA');
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(result),
      snapshot: result
    });
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [
        brokerDescriptor('UPSTOX'),
        brokerDescriptor('ZERODHA'),
        brokerDescriptor('DHAN', 'DISCONNECTED')
      ]
    }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectSelectedBrokerId)()).toBe('ZERODHA');
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });

    expect(api.sync).not.toHaveBeenCalled();
    expect(storage.saveLastSelectedBroker).toHaveBeenCalledWith('ZERODHA');
  });

  it('restores a stale snapshot for Explore without starting broker synchronization', async () => {
    const stale = syncResult({
      mutualFundHoldings: [mutualFundHolding],
      nextAutoRefreshAt: '2020-01-01T00:00:00.000Z'
    });
    api.list.mockReturnValue(of([brokerDescriptor('UPSTOX')]));
    storage.loadLastSelectedBroker.mockResolvedValue('UPSTOX');
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(stale),
      snapshot: stale
    });
    const store = TestBed.inject(Store);

    store.dispatch(loadBrokersForSnapshotRestore());

    await vi.waitFor(() => {
      expect(store.selectSignal(selectSelectedBrokerId)()).toBe('UPSTOX');
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.mutualFundHoldings)
        .toEqual([mutualFundHolding]);
    });

    expect(store.selectSignal(selectPortfolioSnapshotSource)()).toEqual({
      broker: 'UPSTOX',
      accountIdentifier: 'synthetic-account'
    });
    expect(api.sync).not.toHaveBeenCalled();
  });

  it('marks a legacy snapshot without a verified MF array as unavailable', async () => {
    const legacy = syncResult({ mutualFundHoldings: undefined });
    api.list.mockReturnValue(of([brokerDescriptor('UPSTOX')]));
    storage.loadLastSelectedBroker.mockResolvedValue('UPSTOX');
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(legacy),
      snapshot: legacy
    });
    const store = TestBed.inject(Store);

    store.dispatch(loadBrokersForSnapshotRestore());

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX
        ?.feedDiagnostics.MUTUAL_FUNDS?.status).toBe('UNAVAILABLE');
    });
    expect(api.sync).not.toHaveBeenCalled();
  });

  it('preserves loaded holdings when the snapshot-only restore fails', async () => {
    api.list.mockReturnValue(of([brokerDescriptor('UPSTOX')]));
    storage.loadLastSelectedBroker.mockResolvedValue('UPSTOX');
    storage.loadBrokerSyncSnapshot.mockRejectedValue(new Error('Local snapshot read failed.'));
    const store = TestBed.inject(Store);
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio: { ...portfolio, holdings: [holding] }
    }));

    store.dispatch(loadBrokersForSnapshotRestore());

    await vi.waitFor(() => {
      expect(store.selectSignal(selectPortfolioError)()).toBe(
        'The saved portfolio snapshot could not be restored.'
      );
    });

    expect(store.selectSignal(selectPortfolioHoldings)()).toEqual([holding]);
    expect(api.sync).not.toHaveBeenCalled();
  });

  it('does not restore a saved disconnected broker when connected brokers exist', async () => {
    storage.loadLastSelectedBroker.mockResolvedValue('DHAN');
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [
        brokerDescriptor('UPSTOX'),
        brokerDescriptor('ZERODHA'),
        brokerDescriptor('DHAN', 'DISCONNECTED')
      ]
    }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectSelectedBrokerId)()).toBe('UPSTOX');
    });
    expect(storage.saveLastSelectedBroker).toHaveBeenCalledWith('UPSTOX');
  });

  it('restores stale data immediately and starts one refresh', async () => {
    const stale = syncResult({
      nextAutoRefreshAt: '2020-01-01T00:00:00.000Z'
    });
    const response = new Subject<BrokerSyncResponse>();
    api.sync.mockReturnValue(response);
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(stale),
      snapshot: stale
    });
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [brokerDescriptor('UPSTOX')]
    }));

    await vi.waitFor(() => {
      expect(api.sync).toHaveBeenCalledTimes(1);
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });

    response.next(syncResult());
    response.complete();
    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeDefined();
    });
  });

  it('deduplicates requests per broker without blocking other brokers', async () => {
    const upstoxResponse = new Subject<BrokerSyncResponse>();
    const zerodhaResponse = new Subject<BrokerSyncResponse>();
    api.sync.mockImplementation((broker: BrokerId) =>
      broker === 'UPSTOX' ? upstoxResponse : zerodhaResponse
    );
    const store = TestBed.inject(Store);

    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    store.dispatch(syncBroker({ broker: 'ZERODHA' }));
    store.dispatch(syncBroker({ broker: 'ZERODHA' }));
    expect(api.sync).toHaveBeenCalledTimes(2);
    expect(api.sync).toHaveBeenNthCalledWith(1, 'UPSTOX');
    expect(api.sync).toHaveBeenNthCalledWith(2, 'ZERODHA');

    zerodhaResponse.next(syncResult({ broker: 'ZERODHA' }));
    zerodhaResponse.complete();
    upstoxResponse.next(syncResult());
    upstoxResponse.complete();
    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeDefined();
      expect(store.selectSignal(selectBrokerSyncResults)().ZERODHA).toBeDefined();
    });
  });

  it('merges a successful feed with the last-good failed feed and recalculates through Java API', async () => {
    const verifiedHolding = {
      ...holding,
      action: 'BUY',
      horizon: '3–12M • 3Y+',
      positiveChecks: 14,
      researchStatus: 'VERIFIED',
      researchBatchId: '20261211_153211_997231',
      researchUpdatedAt: '2026-12-11T15:32:12.015+05:30'
    };
    const previous = syncResult({
      holdings: summary([verifiedHolding]),
      positions: summary([tradingHolding]),
      portfolio: {
        ...portfolio,
        holdings: [verifiedHolding, tradingHolding]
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
        {
          ...verifiedHolding,
          marketPrice: 15,
          action: 'BUY',
          positiveChecks: 14,
          gateReason: 'All Gates Passed',
          horizon: '3–12M • 3Y+',
          researchStatus: 'VERIFIED',
          researchBatchId: '20261211_153211_997231',
          researchUpdatedAt: '2026-12-11T15:32:12.015+05:30'
        },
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
    expect(saved.cashState).toBe('VERIFIED');
    expect(saved.staleCash).toBeNull();
    expect(saved.portfolio.holdings).toHaveLength(2);
    expect(saved.portfolio.holdings[0]).toMatchObject({
      action: 'BUY',
      positiveChecks: 14,
      gateReason: 'All Gates Passed',
      horizon: '3–12M • 3Y+'
    });
    expect(portfolioApi.calculate).toHaveBeenCalledWith([
      expect.objectContaining({
        symbol: 'ABC',
        marketPrice: 15,
        action: 'BUY',
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      }),
      expect.objectContaining({ symbol: 'XYZ', assetType: 'Trading' })
    ]);
  });

  it('preserves last-good equity holdings when the holdings feed returns HTTP 400', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      portfolio: { ...portfolio, holdings: [holding] }
    });
    const failed = syncResult({
      holdings: summary([]),
      portfolio: summary([]),
      feedDiagnostics: diagnostics({
        EQUITY: {
          ...diagnostic('ERROR', 'Upstox holdings failed with HTTP 400.'),
          httpStatus: 400
        }
      }),
      syncError: 'Upstox holdings failed with HTTP 400.'
    });
    api.sync.mockReturnValue(of(failed));
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.feedDiagnostics.EQUITY?.httpStatus)
        .toBe(400);
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });

    const saved = storage.saveBrokerSyncSnapshot.mock.calls.at(-1)?.[0] as BrokerSyncResponse;
    expect(saved.holdings.holdings).toEqual([holding]);
    expect(saved.syncError).toContain('HTTP 400');
    expect(portfolioApi.calculate).toHaveBeenCalled();
  });

  it('accepts a successful empty equity feed instead of retaining stale holdings', async () => {
    const previous = syncResult({
      holdings: summary([holding]),
      portfolio: { ...portfolio, holdings: [holding] }
    });
    const emptySuccess = syncResult({
      holdings: summary([]),
      portfolio: summary([]),
      feedDiagnostics: diagnostics()
    });
    api.sync.mockReturnValue(of(emptySuccess));
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.feedDiagnostics.EQUITY?.status)
        .toBe('SUCCESS');
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });
  });

  it('preserves saved mutual-fund rows when that feed fails', async () => {
    const previous = syncResult({ mutualFundHoldings: [mutualFundHolding] });
    const failed = syncResult({
      mutualFundHoldings: [],
      feedDiagnostics: diagnostics({
        MUTUAL_FUNDS: diagnostic('ERROR', 'Mutual-fund holdings failed with HTTP 403.')
      }),
      lastSuccessfulSyncAt: null
    });
    api.sync.mockReturnValue(of(failed));
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.feedDiagnostics.MUTUAL_FUNDS?.status)
        .toBe('ERROR');
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.mutualFundHoldings)
        .toEqual([mutualFundHolding]);
    });

    expect(storage.saveBrokerSyncSnapshot).toHaveBeenCalledWith(
      expect.objectContaining({ mutualFundHoldings: [mutualFundHolding] })
    );
  });

  it('does not report an empty feed when a successful response omits the rows array', async () => {
    const previous = syncResult({ mutualFundHoldings: [mutualFundHolding] });
    const incompleteSuccess = syncResult({
      mutualFundHoldings: undefined,
      feedDiagnostics: diagnostics()
    });
    api.sync.mockReturnValue(of(incompleteSuccess));
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      const result = store.selectSignal(selectBrokerSyncResults)().UPSTOX;
      expect(result?.feedDiagnostics.MUTUAL_FUNDS?.status).toBe('UNAVAILABLE');
      expect(result?.mutualFundHoldings).toEqual([mutualFundHolding]);
    });
  });

  it('clears saved mutual-fund rows only for a verified successful empty array', async () => {
    const previous = syncResult({ mutualFundHoldings: [mutualFundHolding] });
    const emptySuccess = syncResult({
      mutualFundHoldings: [],
      mutualFunds: summary([]),
      feedDiagnostics: diagnostics()
    });
    api.sync.mockReturnValue(of(emptySuccess));
    storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      const result = store.selectSignal(selectBrokerSyncResults)().UPSTOX;
      expect(result?.feedDiagnostics.MUTUAL_FUNDS?.status).toBe('SUCCESS');
      expect(result?.mutualFundHoldings).toEqual([]);
    });
  });

  it('does not reuse mutual-fund rows from a different Upstox account', async () => {
    const firstAccount = syncResult({
      accountIdentity: { displayName: 'First account', identifier: 'account-a' },
      mutualFundHoldings: [mutualFundHolding]
    });
    const secondAccountFailure = syncResult({
      accountIdentity: { displayName: 'Second account', identifier: 'account-b' },
      mutualFundHoldings: [],
      feedDiagnostics: diagnostics({
        MUTUAL_FUNDS: diagnostic('ERROR', 'Mutual-fund holdings failed with HTTP 403.')
      }),
      lastSuccessfulSyncAt: null
    });
    api.sync.mockReturnValue(of(secondAccountFailure));
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: firstAccount }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.accountIdentity?.identifier)
        .toBe('account-b');
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.mutualFundHoldings)
        .toEqual([]);
    });

    expect(storage.loadBrokerSyncSnapshotForIdentity)
      .toHaveBeenCalledWith('UPSTOX', 'account-b');
  });

  it.each(['NO_RECORD', 'LOOKUP_FAILED'] as const)(
    'preserves VERIFIED research when a partial refresh returns %s',
    async researchStatus => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const verifiedHolding = {
        ...holding,
        symbol: 'BSE',
        exchange: 'NSE',
        instrumentKey: 'NSE_EQ|INE118H01025',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        positiveChecks: 14,
        gateReason: 'All Gates Passed',
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231',
        researchPublishedAt: '2026-12-11T15:32:12.015+05:30',
        researchUpdatedAt: '2026-12-11T15:32:12.015+05:30'
      };
      const previous = syncResult({
        holdings: summary([verifiedHolding]),
        portfolio: { ...portfolio, holdings: [verifiedHolding] }
      });
      const partial = syncResult({
        holdings: summary([{
          ...holding,
          symbol: 'BSE',
          exchange: 'NSE',
          researchStatus
        }]),
        portfolio: { ...portfolio, holdings: [{ ...holding, symbol: 'BSE' }] }
        }
      );
      api.sync.mockReturnValue(of(partial));
      storage.loadBrokerSyncSnapshot.mockResolvedValue({
        metadata: metadata(previous),
        snapshot: previous
      });
      storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);

      const store = TestBed.inject(Store);
      store.dispatch(syncBrokerSuccess({ result: previous }));
      store.dispatch(brokerSnapshotLoaded({
        holdings: [verifiedHolding],
        portfolio: previous.portfolio
      }));
      store.dispatch(syncBroker({ broker: 'UPSTOX' }));

      await vi.waitFor(() => {
        const saved = (
          storage.saveBrokerSyncSnapshot.mock.calls.at(-1)?.[0]
        ) as BrokerSyncResponse;
        expect(saved.holdings.holdings[0]).toMatchObject({
          symbol: 'BSE',
          action: 'BUY',
          horizon: '3–12M • 3Y+',
          positiveChecks: 14,
          researchStatus: 'VERIFIED'
        });
        expect(saved.portfolio.holdings[0]).toMatchObject({
          symbol: 'BSE',
          action: 'BUY',
          horizon: '3–12M • 3Y+',
          positiveChecks: 14,
          researchStatus: 'VERIFIED',
          researchBatchId: '20261211_153211_997231'
        });
      });
      expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
        symbol: 'BSE',
        action: 'BUY',
        researchStatus: 'VERIFIED'
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('restores verified research fields from the account-scoped snapshot after reload', async () => {
    const verifiedHolding = {
      ...holding,
      symbol: 'BSE',
      exchange: 'NSE',
      instrumentKey: 'NSE_EQ|INE118H01025',
      action: 'BUY',
      horizon: '3–12M • 3Y+',
      positiveChecks: 14,
      gateReason: 'All Gates Passed',
      researchStatus: 'VERIFIED',
      researchBatchId: '20261211_153211_997231',
      researchUpdatedAt: '2026-12-11T15:32:12.015+05:30'
    };
    const result = syncResult({
      holdings: summary([verifiedHolding]),
      portfolio: { ...portfolio, holdings: [verifiedHolding] },
      accountIdentity: { displayName: 'Upstox account', identifier: 'account-a' }
    });
    storage.loadBrokerSyncSnapshot.mockResolvedValue({
      metadata: metadata(result),
      snapshot: result
    });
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
      expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
        symbol: 'BSE',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        positiveChecks: 14,
        gateReason: 'All Gates Passed',
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      });
    });
  });

  it('replaces VERIFIED research only with a newer VERIFIED snapshot', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const oldHolding = {
        ...holding,
        symbol: 'COFORGE',
        action: 'ADD / STRONG BUY',
        positiveChecks: 14,
        researchStatus: 'VERIFIED',
        researchUpdatedAt: '2026-12-11T15:32:12.015+05:30'
      };
      const newHolding = {
        ...holding,
        symbol: 'COFORGE',
        action: 'TRIM / EXIT',
        positiveChecks: 13,
        horizon: 'SHORT-TERM',
        gateReason: 'Jev Gate Rejected',
        researchStatus: 'VERIFIED',
        researchUpdatedAt: '2026-12-12T15:32:12.015+05:30'
      };
      const previous = syncResult({
        holdings: summary([oldHolding]),
        portfolio: { ...portfolio, holdings: [oldHolding] }
      });
      const incoming = syncResult({
        holdings: summary([newHolding]),
        portfolio: { ...portfolio, holdings: [newHolding] }
      });
      api.sync.mockReturnValue(of(incoming));
      storage.loadBrokerSyncSnapshot.mockResolvedValue({
        metadata: metadata(previous),
        snapshot: previous
      });
      storage.loadBrokerSyncSnapshotForIdentity.mockResolvedValue(previous);

      const store = TestBed.inject(Store);
      store.dispatch(syncBrokerSuccess({ result: previous }));
      store.dispatch(syncBroker({ broker: 'UPSTOX' }));

      await vi.waitFor(() => {
        expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
          symbol: 'COFORGE',
          action: 'TRIM / EXIT',
          positiveChecks: 13,
          horizon: 'SHORT-TERM'
        });
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('preserves the whole last-good snapshot when every broker feed fails', async () => {
    const verifiedHolding = {
      ...holding,
      action: 'BUY',
      researchStatus: 'VERIFIED',
      researchBatchId: '20261211_153211_997231'
    };
    const previous = syncResult({
      holdings: summary([verifiedHolding]),
      positions: summary([tradingHolding]),
      portfolio: { ...portfolio, holdings: [verifiedHolding, tradingHolding] },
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
    portfolioApi.calculate.mockReturnValue(of({
      ...portfolio,
      holdings: [{
        ...verifiedHolding,
        marketValue: 24,
        profitLoss: 4,
        returnPercentage: 20,
        allocationPercentage: 100
      }]
    }));
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: previous }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [verifiedHolding, tradingHolding],
      portfolio: previous.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX)
        .toContain('Cash request failed');
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.availableCash).toBe(50);
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.cashState).toBe('STALE');
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.staleCash).toBe(50);
    });

    expect(store.selectSignal(selectPortfolioSummary)().netMarketValue).toBe(24);
    expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
      symbol: 'ABC',
      action: 'BUY',
      researchStatus: 'VERIFIED',
      researchBatchId: '20261211_153211_997231'
    });
    expect(storage.saveBrokerSyncSnapshot).toHaveBeenCalledWith(
      expect.objectContaining({
        availableCash: 50,
        portfolio: expect.objectContaining({ holdings: expect.any(Array) })
      })
    );
  });

  it('does not reuse another verified account holdings after an equity-feed failure', async () => {
    const verifiedHolding = {
      ...holding,
      action: 'BUY',
      researchStatus: 'VERIFIED',
      researchBatchId: '20261211_153211_997231'
    };
    const firstAccount = syncResult({
      holdings: summary([verifiedHolding]),
      portfolio: { ...portfolio, holdings: [verifiedHolding] },
      accountIdentity: { displayName: 'First account', identifier: 'account-a' }
    });
    const secondAccountFailure = syncResult({
      holdings: summary([]),
      portfolio: summary([]),
      accountIdentity: { displayName: 'Second account', identifier: 'account-b' },
      feedDiagnostics: diagnostics({
        EQUITY: diagnostic('ERROR', 'Holdings request failed.')
      })
    });
    api.sync.mockReturnValue(of(secondAccountFailure));
    const store = TestBed.inject(Store);
    store.dispatch(syncBrokerSuccess({ result: firstAccount }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [verifiedHolding],
      portfolio: firstAccount.portfolio
    }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.accountIdentity?.identifier)
        .toBe('account-b');
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });

    expect(storage.loadBrokerSyncSnapshotForIdentity)
      .toHaveBeenCalledWith('UPSTOX', 'account-b');
    expect(portfolioApi.calculate).not.toHaveBeenCalled();
  });

  it('preserves an authoritative NO_RECORD when no verified research exists', async () => {
    const noRecordHolding = {
      ...holding,
      symbol: 'BSE',
      exchange: 'NSE',
      researchStatus: 'NO_RECORD'
    };
    const result = syncResult({
      holdings: summary([noRecordHolding]),
      portfolio: { ...portfolio, holdings: [noRecordHolding] }
    });
    api.sync.mockReturnValue(of(result));
    const store = TestBed.inject(Store);
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
        symbol: 'BSE',
        researchStatus: 'NO_RECORD'
      });
    });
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

  it('does not publish a broker response into the portfolio after switching selection', async () => {
    const response = new Subject<BrokerSyncResponse>();
    api.sync.mockReturnValue(response);
    const store = TestBed.inject(Store);
    store.dispatch(setSelectedBroker({ broker: 'UPSTOX' }));
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    store.dispatch(setSelectedBroker({ broker: 'ZERODHA' }));
    await vi.waitFor(() => {
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });
    response.next(syncResult());
    response.complete();
    await Promise.resolve();
    await Promise.resolve();

    expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
  });

  it('ignores a late refresh response after its broker is disconnected', async () => {
    const response = new Subject<BrokerSyncResponse>();
    api.sync.mockReturnValue(response);
    api.disconnect.mockReturnValue(of({
      broker: 'UPSTOX',
      status: 'DISCONNECTED',
      message: 'Disconnected.'
    }));
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [brokerDescriptor('UPSTOX')]
    }));
    await vi.waitFor(() => {
      expect(store.selectSignal(selectSelectedBrokerId)()).toBe('UPSTOX');
    });
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));
    store.dispatch(disconnectBroker({
      broker: 'UPSTOX',
      previousStatus: 'CONNECTED'
    }));
    response.next(syncResult());
    response.complete();

    await vi.waitFor(() => {
      expect(store.selectSignal(selectSelectedBrokerId)()).not.toBe('UPSTOX');
    });
    expect(storage.saveBrokerSyncSnapshot).not.toHaveBeenCalled();
    expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeUndefined();
  });

  it('records a request-level 423 backoff while preserving last-good data', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const verifiedHolding = {
        ...holding,
        symbol: 'BSE',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        positiveChecks: 14,
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      };
      const previous = syncResult({
        holdings: summary([verifiedHolding]),
        portfolio: { ...portfolio, holdings: [verifiedHolding] }
      });
      api.sync.mockReturnValue(throwError(() => ({ status: 423 })));
      storage.loadBrokerSyncSnapshot.mockResolvedValue({
        metadata: metadata(previous),
        snapshot: previous
      });
      const store = TestBed.inject(Store);
      store.dispatch(syncBrokerSuccess({ result: previous }));
      store.dispatch(brokerSnapshotLoaded({
        holdings: [verifiedHolding],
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
      expect(failed?.cashState).toBe('STALE');
      expect(failed?.staleCash).toBe(50);
      expect(Date.parse(failed!.nextAutoRefreshAt) - Date.parse(failed!.attemptedAt))
        .toBe(600_000);
      expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
        symbol: 'BSE',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('clears stale cash and stale errors after successful cash recovery', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const verifiedHolding = {
        ...holding,
        symbol: 'BSE',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        positiveChecks: 14,
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      };
      const previous = syncResult({
        holdings: summary([verifiedHolding]),
        availableCash: 50
      });
      const recovered = syncResult({
        holdings: summary([verifiedHolding]),
        availableCash: 75,
        portfolio: { ...portfolio, holdings: [verifiedHolding] }
      });
      api.sync
        .mockReturnValueOnce(throwError(() => ({ status: 423 })))
        .mockReturnValueOnce(of(recovered));
      storage.loadBrokerSyncSnapshot.mockResolvedValue({
        metadata: metadata(previous),
        snapshot: previous
      });
      const store = TestBed.inject(Store);
      store.dispatch(syncBrokerSuccess({ result: previous }));
      store.dispatch(brokerSnapshotLoaded({
        holdings: [verifiedHolding],
        portfolio: previous.portfolio
      }));
      store.dispatch(syncBroker({ broker: 'UPSTOX' }));
      await vi.waitFor(() => {
        expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX?.cashState)
          .toBe('STALE');
      });

      store.dispatch(syncBroker({ broker: 'UPSTOX' }));
      await vi.waitFor(() => {
        const result = store.selectSignal(selectBrokerSyncResults)().UPSTOX;
        expect(result?.availableCash).toBe(75);
        expect(result?.cashState).toBe('VERIFIED');
        expect(result?.staleCash).toBeNull();
        expect(result?.syncError).toBeNull();
      });
      expect(store.selectSignal(selectCalculatedHoldings)()[0]).toMatchObject({
        symbol: 'BSE',
        action: 'BUY',
        horizon: '3–12M • 3Y+',
        researchStatus: 'VERIFIED',
        researchBatchId: '20261211_153211_997231'
      });
    } finally {
      vi.useRealTimers();
    }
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

  it('clears in-memory holdings after disconnect while preserving the saved snapshot pointer', async () => {
    api.disconnect.mockReturnValue(of({
      broker: 'UPSTOX',
      status: 'DISCONNECTED',
      message: 'Disconnected.'
    }));
    const store = TestBed.inject(Store);
    store.dispatch(setSelectedBroker({ broker: 'UPSTOX' }));
    store.dispatch(brokerSnapshotLoaded({
      holdings: [holding],
      portfolio
    }));
    store.dispatch(disconnectBroker({
      broker: 'UPSTOX',
      previousStatus: 'CONNECTED'
    }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([]);
    });

    expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeUndefined();
    expect(storage.clearBrokerSyncPointer).not.toHaveBeenCalled();
  });

  it('restores persisted per-account holdings and sync metadata when connected', async () => {
    const result = syncResult({
      nextAutoRefreshAt: new Date(Date.now() + 60_000).toISOString()
    });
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
    mutualFundHoldings: [],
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

function brokerDescriptor(
  id: BrokerId,
  connectionStatus: BrokerDescriptor['connectionStatus'] = 'CONNECTED'
): BrokerDescriptor {
  const details: Record<BrokerId, {
    displayName: string;
    authMethod: BrokerDescriptor['authMethod'];
  }> = {
    UPSTOX: { displayName: 'Upstox', authMethod: 'UPSTOX_OAUTH2' },
    ZERODHA: { displayName: 'Zerodha', authMethod: 'ZERODHA_REQUEST_TOKEN' },
    ANGEL_ONE: { displayName: 'Angel One', authMethod: 'ANGEL_ONE_CREDENTIAL_TOTP' },
    DHAN: { displayName: 'Dhan', authMethod: 'DHAN_CONSENT' }
  };
  return {
    id,
    ...details[id],
    capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
    connectionStatus,
    connectionMessage: connectionStatus === 'CONNECTED'
      ? 'Broker is connected.'
      : 'Broker is disconnected.',
    configurationSaved: true,
    credentialStorageAvailable: true,
    authorizationAvailable: true
  };
}
