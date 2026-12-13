import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import {
  AUTHENTICATION,
  AuthenticationState
} from '../../../core/auth/authentication';
import { PERSONAL_DATA_STORE, PersonalDataStore } from '../../../core/persistence/personal-data-store';
import { ScannerResult } from '../../equities/model/equity-scanner.models';
import { CalculatedHolding } from '../../portfolio/model/portfolio.models';
import { ResearchWorkspaceService } from './research-workspace.service';

describe('ResearchWorkspaceService', () => {
  const values = new Map<string, unknown>();
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });
  const scopedStorageKey = (store: string, key: IDBValidKey | undefined) => {
    const scope = authenticationState().storageScope;
    const scopeKey = scope?.kind === 'account'
      ? `account:${scope.id}`
      : scope?.kind ?? 'none';
    return `${scopeKey}:${store}:${String(key ?? 'generated')}`;
  };
  const storage: PersonalDataStore = {
    get: vi.fn((store, key) =>
      Promise.resolve(values.get(scopedStorageKey(store, key)) as never)
    ),
    put: vi.fn((store, value, key) => {
      const storageKey = scopedStorageKey(store, key);
      values.set(storageKey, value);
      return Promise.resolve(key ?? storageKey);
    }),
    delete: vi.fn(() => Promise.resolve()),
    clear: vi.fn(() => Promise.resolve())
  };

  beforeEach(() => {
    values.clear();
    vi.clearAllMocks();
    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    TestBed.configureTestingModule({
      providers: [
        ResearchWorkspaceService,
        { provide: AUTHENTICATION, useValue: { state: authenticationState } },
        { provide: PERSONAL_DATA_STORE, useValue: storage }
      ]
    });
  });

  function scannerRow(
    ticker: string,
    recommendation: string,
    price: number | null
  ): ScannerResult {
    return {
      ticker,
      instrumentKey: ticker,
      recommendation,
      price,
      rsi14: null,
      averageVolume20: null,
      relativeVolume: null,
      atrPct: null,
      sma50: null,
      positiveSignals: null,
      signalScore: null,
      passesFilters: true
    };
  }

  function portfolioHolding(
    symbol: string,
    quantity: number,
    marketPrice: number,
    assetType: CalculatedHolding['assetType'] = 'Equity'
  ): CalculatedHolding {
    return {
      symbol,
      assetType,
      quantity,
      averageCost: 100,
      marketPrice,
      marketValue: Math.abs(quantity * marketPrice),
      profitLoss: quantity * (marketPrice - 100),
      returnPercentage: marketPrice - 100,
      allocationPercentage: 100
    };
  }

  it('uses the verified scanner defaults and preserves normalized watchlist order', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    expect(await service.getWatchlist()).toEqual([
      'RELIANCE',
      'HDFCBANK',
      'ICICIBANK',
      'SBIN',
      'TCS',
      'INFY',
      'BHARTIARTL',
      'ITC'
    ]);

    const result = await service.addScannerSymbols([
      scannerRow('abc', 'BUY', 10),
      scannerRow('ABC', 'BUY', 10),
      scannerRow(' XYZ ', 'BUY', 10)
    ]);
    expect(result.symbols).toEqual([
      'RELIANCE',
      'HDFCBANK',
      'ICICIBANK',
      'SBIN',
      'TCS',
      'INFY',
      'BHARTIARTL',
      'ITC',
      'ABC',
      'XYZ'
    ]);
    expect(result.added).toBe(2);
    expect(result.skipped).toBe(1);
    expect(await service.getWatchlist()).toEqual(result.symbols);
  });

  it('deduplicates cart rows, signs sell suggestions, and preserves edited quantity on refresh', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const first = await service.addScannerRows([
      scannerRow('abc.ns', 'BUY', 10),
      scannerRow('ABC.NS', 'SELL', 12),
      scannerRow('XYZ.BO', 'STRONG SELL', null)
    ]);

    expect(first.result).toEqual({ added: 2, skipped: 1 });
    expect(first.items.map(item => item.quantity)).toEqual([1, -1]);
    expect(first.items[0].currency).toBe('INR');
    expect(first.items[1].price).toBeNull();

    const edited = first.items.map(item =>
      item.id === 'ABC.NS' ? { ...item, quantity: -4 } : item
    );
    await service.saveCart(edited);
    const refreshed = await service.addScannerRows([
      scannerRow('abc.ns', 'STRONG BUY', 15)
    ]);

    expect(refreshed.result).toEqual({ added: 0, skipped: 1 });
    expect(refreshed.items[0].quantity).toBe(-4);
    expect(refreshed.items[0].signal).toBe('STRONG BUY');
    expect(refreshed.items[0].price).toBe(15);
    await expect(service.getCart()).resolves.toEqual(refreshed.items);
  });

  it('adds portfolio holdings as zero-quantity snapshots and preserves cart edits on refresh', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const first = await service.addPortfolioHoldings([
      portfolioHolding('abc.ns', 5, 110),
      portfolioHolding('FUND-A', 4, 12, 'Mutual fund')
    ]);

    expect(first.result).toEqual({ added: 1, skipped: 1 });
    expect(first.items).toHaveLength(1);
    expect(first.items[0]).toMatchObject({
      id: 'ABC.NS',
      signal: 'NOT RATED',
      quantity: 0,
      holdingQuantity: 5,
      price: 110,
      currency: 'INR',
      snapshot: {
        recommendation: 'NOT RATED',
        passesFilters: false
      }
    });
    expect(service.cartCount()).toBe(1);

    await service.saveCart([{ ...first.items[0], quantity: -2 }]);
    const refreshed = await service.addPortfolioHoldings([
      portfolioHolding('ABC.NS', 6, 120)
    ]);

    expect(refreshed.result).toEqual({ added: 0, skipped: 1 });
    expect(refreshed.items[0].quantity).toBe(-2);
    expect(refreshed.items[0].holdingQuantity).toBe(6);
    expect(refreshed.items[0].price).toBe(120);
  });

  it('updates the shell cart count after scoped cart reads and writes', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const rows = [
      scannerRow('ABC', 'BUY', 10),
      scannerRow('XYZ', 'SELL', 12)
    ];
    const added = await service.addScannerRows(rows);

    expect(service.cartCount()).toBe(2);
    await service.saveCart(added.items.slice(0, 1));
    expect(service.cartCount()).toBe(1);

    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
    TestBed.flushEffects();
    expect(service.cartCount()).toBeNull();
  });

  it('reloads cart counts for the verified account without deleting either account data', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const localRows = [
      scannerRow('LOCAL-A', 'BUY', 10),
      scannerRow('LOCAL-B', 'BUY', 12)
    ];
    await service.addScannerRows(localRows);
    expect(service.cartCount()).toBe(2);

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account A',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-a' },
      status: 'authenticated',
      error: null
    });
    TestBed.flushEffects();
    expect(service.cartCount()).toBeNull();
    await expect(service.getCart()).resolves.toEqual([]);
    expect(service.cartCount()).toBe(0);

    const accountARow = scannerRow('ACCOUNT-A', 'BUY', 20);
    const accountAItems = await service.addScannerRows([accountARow]);
    expect(service.cartCount()).toBe(1);

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account B',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-b' },
      status: 'authenticated',
      error: null
    });
    TestBed.flushEffects();
    expect(service.cartCount()).toBeNull();
    await expect(service.getCart()).resolves.toEqual([]);
    expect(service.cartCount()).toBe(0);

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account A',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-a' },
      status: 'authenticated',
      error: null
    });
    TestBed.flushEffects();
    await expect(service.getCart()).resolves.toEqual(accountAItems.items);
    expect(service.cartCount()).toBe(1);
    expect(storage.delete).not.toHaveBeenCalled();
    expect(storage.clear).not.toHaveBeenCalled();
  });
});
