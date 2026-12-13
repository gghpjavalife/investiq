import { TestBed } from '@angular/core/testing';
import {
  PERSONAL_DATA_STORE,
  PersonalDataStore
} from '../../../core/persistence/personal-data-store';
import { BrokerSyncResponse } from '../../brokers/model/broker.models';
import { PortfolioStorageService } from './portfolio-storage.service';

describe('PortfolioStorageService broker sync snapshots', () => {
  let values: Map<IDBValidKey, unknown>;
  let service: PortfolioStorageService;

  beforeEach(() => {
    values = new Map();
    const dataStore: PersonalDataStore = {
      get: async <T>(_store: string, key: IDBValidKey) =>
        values.get(key) as T | undefined,
      put: async (_store: string, value: unknown, key?: IDBValidKey) => {
        const resolvedKey = key ?? crypto.randomUUID();
        values.set(resolvedKey, value);
        return resolvedKey;
      },
      delete: async (_store: string, key: IDBValidKey) => {
        values.delete(key);
      },
      clear: async (store: string) => {
        if (store === 'portfolio') {
          values.clear();
        }
      }
    };
    TestBed.configureTestingModule({
      providers: [
        PortfolioStorageService,
        { provide: PERSONAL_DATA_STORE, useValue: dataStore }
      ]
    });
    service = TestBed.inject(PortfolioStorageService);
  });

  it('persists and restores a full snapshot under the verified broker identity', async () => {
    const result = syncResult('account-a');
    await service.saveBrokerSyncSnapshot(result);

    await expect(service.loadBrokerSyncSnapshotForIdentity('UPSTOX', 'account-a'))
      .resolves.toEqual(result);
    await expect(service.loadBrokerSyncSnapshot('UPSTOX'))
      .resolves.toEqual({
        metadata: expect.objectContaining({
          broker: 'UPSTOX',
          accountIdentity: result.accountIdentity,
          lastSuccessfulSyncAt: result.lastSuccessfulSyncAt
        }),
        snapshot: result
      });
  });

  it('persists only sync metadata when the provider supplies no verified account identifier', async () => {
    const result = syncResult(null);
    await service.saveBrokerSyncSnapshot(result);

    const loaded = await service.loadBrokerSyncSnapshot('UPSTOX');
    expect(loaded?.snapshot).toBeNull();
    expect(loaded?.metadata.accountIdentity).toBeNull();
    expect([...values.keys()]).toEqual(['broker-sync-metadata:UPSTOX']);
    expect(values.get('broker-sync-metadata:UPSTOX')).not.toHaveProperty('holdings');
  });

  it('clears only the active pointer and retains account-scoped snapshots', async () => {
    const result = syncResult('account-a');
    await service.saveBrokerSyncSnapshot(result);

    await service.clearBrokerSyncPointer('UPSTOX');

    await expect(service.loadBrokerSyncSnapshot('UPSTOX')).resolves.toBeUndefined();
    await expect(service.loadBrokerSyncSnapshotForIdentity('UPSTOX', 'account-a'))
      .resolves.toEqual(result);
  });
});

function syncResult(identifier: string | null): BrokerSyncResponse {
  const accountIdentity = identifier
    ? { displayName: 'Synthetic account', identifier }
    : null;
  const summary: BrokerSyncResponse['holdings'] = {
    grossExposure: 100,
    netMarketValue: 100,
    investedValue: 90,
    profitLoss: 10,
    returnPercentage: 11.1,
    holdings: [{
      symbol: 'SYN',
      assetType: 'Equity',
      quantity: 1,
      averageCost: 90,
      marketPrice: 100,
      marketValue: 100,
      profitLoss: 10,
      returnPercentage: 11.1,
      allocationPercentage: 100
    }]
  };
  const attemptedAt = '2026-12-13T04:30:00Z';
  return {
    broker: 'UPSTOX',
    availableCash: 20,
    holdings: summary,
    positions: { ...summary, holdings: [] },
    mutualFunds: { ...summary, holdings: [] },
    portfolio: summary,
    fetchedAt: attemptedAt,
    accountIdentity,
    attemptedAt,
    lastSuccessfulSyncAt: attemptedAt,
    nextAutoRefreshAt: '2026-12-13T04:31:00Z',
    feedDiagnostics: {
      CASH: successDiagnostic(attemptedAt),
      TRADING: successDiagnostic(attemptedAt),
      EQUITY: successDiagnostic(attemptedAt),
      MUTUAL_FUNDS: successDiagnostic(attemptedAt)
    },
    syncError: null
  };
}

function successDiagnostic(timestamp: string): BrokerSyncResponse['feedDiagnostics']['CASH'] {
  return {
    status: 'SUCCESS',
    message: 'Synthetic feed refreshed.',
    attemptedAt: timestamp,
    completedAt: timestamp,
    httpStatus: 200,
    retryAt: null,
    lastSuccessfulAt: timestamp
  };
}
