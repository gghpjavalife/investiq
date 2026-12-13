import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { of } from 'rxjs';
import { PortfolioStorageService } from '../../portfolio/service/portfolio-storage.service';
import {
  brokerSnapshotLoaded
} from '../../portfolio/store/portfolio.actions';
import {
  selectCalculatedHoldings,
  selectPortfolioSummary
} from '../../portfolio/store/portfolio.selectors';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { BrokersApiService } from '../service/brokers-api.service';
import { brokersReducer } from './brokers.reducer';
import { BrokersEffects } from './brokers.effects';
import {
  selectBrokerSyncErrors,
  selectBrokerSyncResults
} from './brokers.selectors';
import { syncBroker } from './brokers.actions';

describe('BrokersEffects sync', () => {
  const holding = {
    symbol: 'ABC',
    assetType: 'Equity' as const,
    quantity: 2,
    averageCost: 10,
    marketPrice: 12,
    marketValue: 24,
    profitLoss: 4,
    returnPercentage: 20,
    allocationPercentage: 100
  };
  const result = {
    broker: 'UPSTOX' as const,
    availableCash: 50,
    holdings: {
      grossExposure: 24,
      netMarketValue: 24,
      investedValue: 20,
      profitLoss: 4,
      returnPercentage: 20,
      holdings: [holding]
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
      grossExposure: 24,
      netMarketValue: 24,
      investedValue: 20,
      profitLoss: 4,
      returnPercentage: 20,
      holdings: [holding]
    },
    fetchedAt: '2026-12-13T04:30:00Z'
  };

  let api: { list: ReturnType<typeof vi.fn>; sync: ReturnType<typeof vi.fn> };
  let storage: { saveHoldings: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    api = {
      list: vi.fn().mockReturnValue(of([])),
      sync: vi.fn().mockReturnValue(of(result))
    };
    storage = {
      saveHoldings: vi.fn().mockResolvedValue('holdings')
    };
    TestBed.configureTestingModule({
      providers: [
        provideStore({ brokers: brokersReducer, portfolio: portfolioReducer }),
        provideEffects([BrokersEffects]),
        { provide: BrokersApiService, useValue: api },
        { provide: PortfolioStorageService, useValue: storage }
      ]
    });
  });

  it('persists and publishes one broker-calculated account snapshot', async () => {
    const store = TestBed.inject(Store);
    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toEqual(result);
      expect(store.selectSignal(selectCalculatedHoldings)()).toEqual([holding]);
    });

    expect(storage.saveHoldings).toHaveBeenCalledWith([{
      symbol: 'ABC',
      assetType: 'Equity',
      quantity: 2,
      averageCost: 10,
      marketPrice: 12
    }]);
    expect(store.selectSignal(selectPortfolioSummary)().netMarketValue).toBe(24);
  });

  it('retains the last good portfolio when snapshot persistence fails', async () => {
    storage.saveHoldings.mockRejectedValue(new Error('IndexedDB write failed'));
    const store = TestBed.inject(Store);
    store.dispatch(brokerSnapshotLoaded({
      holdings: [{
        symbol: 'OLD',
        assetType: 'Equity',
        quantity: 1,
        averageCost: 5,
        marketPrice: 8
      }],
      portfolio: {
        grossExposure: 8,
        netMarketValue: 8,
        investedValue: 5,
        profitLoss: 3,
        returnPercentage: 60,
        holdings: [{
          ...holding,
          symbol: 'OLD',
          quantity: 1,
          averageCost: 5,
          marketPrice: 8,
          marketValue: 8,
          profitLoss: 3,
          returnPercentage: 60
        }]
      }
    }));

    store.dispatch(syncBroker({ broker: 'UPSTOX' }));

    await vi.waitFor(() => {
      expect(store.selectSignal(selectBrokerSyncErrors)().UPSTOX)
        .toContain('IndexedDB write failed');
    });

    expect(store.selectSignal(selectCalculatedHoldings)()[0].symbol).toBe('OLD');
    expect(store.selectSignal(selectBrokerSyncResults)().UPSTOX).toBeUndefined();
  });
});
