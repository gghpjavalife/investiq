import { TestBed } from '@angular/core/testing';
import { PERSONAL_DATA_STORE, PersonalDataStore } from '../../../core/persistence/personal-data-store';
import { ScannerResult } from '../../equities/model/equity-scanner.models';
import { ResearchWorkspaceService } from './research-workspace.service';

describe('ResearchWorkspaceService', () => {
  const values = new Map<string, unknown>();
  const storage: PersonalDataStore = {
    get: vi.fn((database, store, key) =>
      Promise.resolve(values.get(`${database}:${store}:${String(key)}`) as never)
    ),
    put: vi.fn((database, store, value, key) => {
      const storageKey = `${database}:${store}:${String(key ?? 'generated')}`;
      values.set(storageKey, value);
      return Promise.resolve(key ?? storageKey);
    }),
    delete: vi.fn(() => Promise.resolve()),
    clear: vi.fn(() => Promise.resolve())
  };

  beforeEach(() => {
    values.clear();
    vi.clearAllMocks();
    TestBed.configureTestingModule({
      providers: [
        ResearchWorkspaceService,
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
});
