import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import {
  PERSONAL_DATA_STORE,
  PersonalDataStore,
} from '../../../core/persistence/personal-data-store';
import {
  PublishedEquityScannerRow,
  ScannerResult,
} from '../../equities/model/equity-scanner.models';
import { CalculatedHolding } from '../../portfolio/model/portfolio.models';
import { type PortfolioThesisCartAction } from '../model/research-workspace.models';
import { ResearchWorkspaceService } from './research-workspace.service';

describe('ResearchWorkspaceService', () => {
  const values = new Map<string, unknown>();
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null,
  });
  const scopedStorageKey = (store: string, key: IDBValidKey | undefined) => {
    const scope = authenticationState().storageScope;
    const scopeKey = scope?.kind === 'account' ? `account:${scope.id}` : (scope?.kind ?? 'none');
    return `${scopeKey}:${store}:${String(key ?? 'generated')}`;
  };
  const storage: PersonalDataStore = {
    get: vi.fn((store, key) => Promise.resolve(values.get(scopedStorageKey(store, key)) as never)),
    put: vi.fn((store, value, key) => {
      const storageKey = scopedStorageKey(store, key);
      values.set(storageKey, value);
      return Promise.resolve(key ?? storageKey);
    }),
    delete: vi.fn(() => Promise.resolve()),
    clear: vi.fn(() => Promise.resolve()),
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
      error: null,
    });
    TestBed.configureTestingModule({
      providers: [
        ResearchWorkspaceService,
        { provide: AUTHENTICATION, useValue: { state: authenticationState } },
        { provide: PERSONAL_DATA_STORE, useValue: storage },
      ],
    });
  });

  function scannerRow(ticker: string, recommendation: string, price: number | null): ScannerResult {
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
      passesFilters: true,
    };
  }

  function portfolioHolding(
    symbol: string,
    quantity: number,
    marketPrice: number,
    assetType: CalculatedHolding['assetType'] = 'Equity',
    action: string | null = null,
  ): CalculatedHolding {
    return {
      symbol,
      assetType,
      action,
      quantity,
      averageCost: 100,
      marketPrice,
      marketValue: Math.abs(quantity * marketPrice),
      profitLoss: quantity * (marketPrice - 100),
      returnPercentage: marketPrice - 100,
      allocationPercentage: 100,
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
      'ITC',
    ]);

    const result = await service.addScannerSymbols([
      scannerRow('abc', 'BUY', 10),
      scannerRow('ABC', 'BUY', 10),
      scannerRow(' XYZ ', 'BUY', 10),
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
      'XYZ',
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
      scannerRow('XYZ.BO', 'STRONG SELL', null),
    ]);

    expect(first.result).toEqual({ added: 2, skipped: 1 });
    expect(first.items.map((item) => item.quantity)).toEqual([1, -1]);
    expect(first.items[0].currency).toBe('INR');
    expect(first.items[1].price).toBeNull();

    const edited = first.items.map((item) =>
      item.id === 'ABC.NS' ? { ...item, quantity: -4 } : item,
    );
    await service.saveCart(edited);
    const refreshed = await service.addScannerRows([scannerRow('abc.ns', 'STRONG BUY', 15)]);

    expect(refreshed.result).toEqual({ added: 0, skipped: 1 });
    expect(refreshed.items[0].quantity).toBe(-4);
    expect(refreshed.items[0].signal).toBe('STRONG BUY');
    expect(refreshed.items[0].price).toBe(15);
    await expect(service.getCart()).resolves.toEqual(refreshed.items);
  });

  it('stages source-defined portfolio quantities and preserves cart edits on refresh', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const first = await service.addPortfolioHoldings([
      portfolioHolding('abc.ns', 5, 110),
      portfolioHolding('FUND-A', 4, 12, 'Mutual fund'),
    ]);

    expect(first.result).toEqual({ added: 1, skipped: 1 });
    expect(first.items).toHaveLength(1);
    expect(first.items[0].id).toBe('ABC.NS');
    expect(first.items[0].signal).toBe('BUY');
    expect(first.items[0].quantity).toBe(5);
    expect(first.items[0].holdingQuantity).toBe(5);
    expect(first.items[0].price).toBe(110);
    expect(first.items[0].currency).toBe('INR');
    expect(first.items[0].snapshot).toMatchObject({
      recommendation: 'NOT RATED',
      passesFilters: false,
    });
    expect(first.items[0].researchSnapshot?.kind).toBe('portfolio-holding');
    expect(
      first.items[0].researchSnapshot?.kind === 'portfolio-holding'
        ? first.items[0].researchSnapshot.row.symbol
        : null,
    ).toBe('abc.ns');
    expect(service.cartCount()).toBe(1);

    await service.saveCart([{ ...first.items[0], quantity: -2 }]);
    const refreshed = await service.addPortfolioHoldings([portfolioHolding('ABC.NS', 6, 120)]);

    expect(refreshed.result).toEqual({ added: 0, skipped: 1 });
    expect(refreshed.items[0].quantity).toBe(-2);
    expect(refreshed.items[0].holdingQuantity).toBe(6);
    expect(refreshed.items[0].price).toBe(120);
  });

  it('uses the Python 25-percent TRIM quantity and keeps the holding snapshot', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const result = await service.addPortfolioHoldings([
      portfolioHolding('TRIM.NS', 12, 40, 'Equity', 'TRIM / EXIT'),
    ]);

    expect(result.items[0]).toMatchObject({
      signal: 'SELL',
      quantity: -3,
      holdingQuantity: 12,
      price: 40,
      currency: 'INR',
      researchSnapshot: {
        kind: 'portfolio-holding',
        row: { action: 'TRIM / EXIT', quantity: 12 },
      },
    });
  });

  it('retains published scanner details and derives quote currency from its exchange', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const sourceRow: PublishedEquityScannerRow = {
      ticker: 'ABC',
      instrumentKey: 'ABC',
      exchange: 'NSE',
      sector: 'Industrials',
      isFno: false,
      price: 25,
      dailyChangePct: 1.2,
      oneMonthChangePct: 3.4,
      threeMonthChangePct: 5.6,
      relativeVolume: 1.5,
      rsi14: 52,
      positiveChecks: 13,
      signalScore: 0.72,
      recommendation: 'BUY',
      horizon: '3Y+',
      fundGrade: 'A',
      piotroskiF: 8,
      gateReason: 'Passed',
      stage2Passed: true,
      isLocked: false,
      historyBars: 120,
      updatedAt: '2025-01-01T10:00:00Z',
      instrument: {},
      quote: { currency: 'INR' },
      features: { relative_volume: 1.5 },
      fundamentals: {},
      decision: {},
      enrichment: {},
      macro: {},
      macroFetchedAt: null,
    };
    const result = await service.addScannerRows([scannerRow('ABC', 'BUY', 25)], [sourceRow]);

    expect(result.items[0]).toMatchObject({
      currency: 'INR',
      researchSnapshot: { kind: 'published-scanner', row: sourceRow },
    });
  });

  it('updates the shell cart count after scoped cart reads and writes', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const rows = [scannerRow('ABC', 'BUY', 10), scannerRow('XYZ', 'SELL', 12)];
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
      error: null,
    });
    TestBed.flushEffects();
    expect(service.cartCount()).toBeNull();
  });

  it('reloads cart counts for the verified account without deleting either account data', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const localRows = [scannerRow('LOCAL-A', 'BUY', 10), scannerRow('LOCAL-B', 'BUY', 12)];
    await service.addScannerRows(localRows);
    expect(service.cartCount()).toBe(2);

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account A',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-a' },
      status: 'authenticated',
      error: null,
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
      error: null,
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
      error: null,
    });
    TestBed.flushEffects();
    await expect(service.getCart()).resolves.toEqual(accountAItems.items);
    expect(service.cartCount()).toBe(1);
    expect(storage.delete).not.toHaveBeenCalled();
    expect(storage.clear).not.toHaveBeenCalled();
  });

  it('rejects scanner staging when the account changes during its cart read', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const pending = service.addScannerRows([scannerRow('ABC', 'BUY', 10)]);

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-account' },
      status: 'authenticated',
      error: null,
    });
    TestBed.flushEffects();

    await expect(pending).rejects.toThrow(/account changed/i);
    expect(storage.put).not.toHaveBeenCalled();
  });

  it('previews GGHP ADD and TRIM whole-share quantities without changing the cart', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const actions = [
      { symbol: 'ABC', action: 'ADD' },
      { symbol: 'DEF', action: 'ADD' },
      { symbol: 'XYZ', action: 'TRIM' },
      { symbol: 'HOLDING', action: 'HOLD' },
    ] satisfies PortfolioThesisCartAction[];

    const suggestions = await service.previewPortfolioThesisRecommendations(
      actions,
      [
        portfolioHolding('ABC.NS', 5, 100),
        portfolioHolding('DEF.BO', 10, 200),
        portfolioHolding('XYZ-EQ', 7, 50),
        portfolioHolding('HOLDING', 3, 10),
      ],
      10_000,
      1_000,
    );

    expect(
      suggestions.map(({ symbol, quantity, status }) => ({ symbol, quantity, status })),
    ).toEqual([
      { symbol: 'ABC', quantity: 2, status: 'ready' },
      { symbol: 'DEF', quantity: 1, status: 'ready' },
      { symbol: 'XYZ', quantity: -1, status: 'ready' },
      { symbol: 'HOLDING', quantity: null, status: 'not-actionable' },
    ]);
    expect(await service.getCart()).toEqual([]);
    expect(storage.put).not.toHaveBeenCalled();
  });

  it('adds thesis suggestions while preserving existing rows and updating persisted cart count', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const existing = await service.addScannerRows([scannerRow('EXISTING', 'BUY', 25)]);

    const result = await service.addPortfolioThesisRecommendations(
      [
        { symbol: 'ABC', action: 'ADD' },
        { symbol: 'XYZ', action: 'TRIM' },
      ],
      [portfolioHolding('ABC.NS', 5, 100), portfolioHolding('XYZ.BO', 8, 50)],
      10_000,
      1_000,
    );

    expect(result.result).toEqual({ added: 2, skipped: 0 });
    expect(result.suggestions.map((suggestion) => suggestion.quantity)).toEqual([5, -2]);
    expect(result.items.map((item) => item.id)).toEqual(['EXISTING', 'ABC.NS', 'XYZ.BO']);
    expect(result.items.map((item) => item.quantity)).toEqual([1, 5, -2]);
    expect(result.items[0]).toEqual(existing.items[0]);
    expect(result.items[1]).toMatchObject({
      id: 'ABC.NS',
      ticker: 'ABC.NS',
      signal: 'ADD',
      quantity: 5,
      holdingQuantity: 5,
      price: 100,
      currency: 'INR',
    });
    expect(service.cartCount()).toBe(3);
    await expect(service.getCart()).resolves.toEqual(result.items);
  });

  it('skips duplicates and unsafe quantities without replacing existing cart edits', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const initial = await service.addPortfolioHoldings([portfolioHolding('ABC.NS', 5, 100)]);
    await service.saveCart([{ ...initial.items[0], quantity: -4 }]);

    const result = await service.addPortfolioThesisRecommendations(
      [
        { symbol: 'ABC', action: 'ADD' },
        { symbol: 'BADPRICE', action: 'ADD' },
        { symbol: 'MISSING', action: 'ADD' },
        { symbol: 'INVALID', action: 'TRIM' },
        { symbol: 'IGNORED', action: 'HOLD' },
      ],
      [
        portfolioHolding('ABC.NS', 5, 100),
        portfolioHolding('BADPRICE', 5, Number.NaN),
        portfolioHolding('INVALID', Number.NaN, 20),
      ],
      10_000,
      500,
    );

    expect(result.result).toEqual({ added: 0, skipped: 3 });
    expect(result.suggestions.map(({ status }) => status)).toEqual([
      'already-in-cart',
      'no-safe-quantity',
      'no-holding',
      'no-safe-quantity',
      'not-actionable',
    ]);
    expect(result.items).toEqual([{ ...initial.items[0], quantity: -4 }]);
    expect(storage.put).toHaveBeenCalledTimes(2);
  });

  it('stages only one item when the AI action plan repeats a ticker', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const result = await service.addPortfolioThesisRecommendations(
      [
        { symbol: 'ABC', action: 'ADD' },
        { symbol: 'ABC.NS', action: 'ADD' },
      ],
      [portfolioHolding('ABC.NS', 5, 100)],
      10_000,
      1_000,
    );

    expect(result.result).toEqual({ added: 1, skipped: 1 });
    expect(result.suggestions.map((suggestion) => suggestion.status)).toEqual([
      'ready',
      'already-in-cart',
    ]);
    expect(result.items.map((item) => item.id)).toEqual(['ABC.NS']);
    expect(result.items[0].quantity).toBe(2);
  });

  it('rejects thesis cart updates if the verified storage account changes mid-operation', async () => {
    const service = TestBed.inject(ResearchWorkspaceService);
    const pending = service.addPortfolioThesisRecommendations(
      [{ symbol: 'ABC', action: 'ADD' }],
      [portfolioHolding('ABC', 5, 100)],
      10_000,
      1_000,
    );

    authenticationState.set({
      authenticated: true,
      displayName: 'Synthetic account',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-account' },
      status: 'authenticated',
      error: null,
    });
    TestBed.flushEffects();

    await expect(pending).rejects.toThrow(/account changed/i);
    expect(storage.put).not.toHaveBeenCalled();
  });
});
