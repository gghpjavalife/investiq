import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ResearchCartItem } from '../model/research-workspace.models';
import { TradingApiService } from '../../trading/service/trading-api.service';
import { ResearchWorkspaceService } from '../service/research-workspace.service';
import { WatchlistsCartComponent } from './watchlists-cart.component';

describe('WatchlistsCartComponent', () => {
  const scopeKey = signal<string | null>('local');
  const workspace = {
    get currentStorageScopeKey() {
      return scopeKey();
    },
    getWatchlist: vi.fn(() => Promise.resolve([])),
    getCart: vi.fn(() => Promise.resolve([])),
    saveWatchlist: vi.fn(() => Promise.resolve('scannerSymbols')),
    addScannerRows: vi.fn(() => Promise.resolve({ items: [], result: { added: 0, skipped: 0 } })),
    saveCart: vi.fn(() => Promise.resolve('items')),
  };
  const tradingApi = {
    validateQuantity: vi.fn(() => of(false)),
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    scopeKey.set('local');
    workspace.getWatchlist.mockResolvedValue([]);
    workspace.getCart.mockResolvedValue([]);
    await TestBed.configureTestingModule({
      imports: [WatchlistsCartComponent],
      providers: [
        { provide: ResearchWorkspaceService, useValue: workspace },
        { provide: TradingApiService, useValue: tradingApi },
      ],
    }).compileComponents();
  });

  it('shows empty watchlist and cart states', async () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('No symbols in the watchlist');
    expect(fixture.nativeElement.textContent).toContain('Your cart is empty');
    expect(
      (fixture.nativeElement.querySelector('button[disabled]') as HTMLButtonElement).textContent,
    ).toContain('Check out');
    expect(fixture.nativeElement.textContent).toContain('Review does not place orders');
  });

  it('rejects fractional quantities before validation or persistence', async () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    const component = fixture.componentInstance;
    const item: ResearchCartItem = {
      id: 'ABC',
      ticker: 'ABC',
      name: 'ABC',
      signal: 'BUY',
      quantity: 1,
      holdingQuantity: 0,
      price: 10,
      currency: null,
      snapshot: {
        ticker: 'ABC',
        instrumentKey: 'ABC',
        recommendation: 'BUY',
        price: 10,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: true,
      },
    };
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));
    component.cart.set([item]);
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector(
      'input[aria-label="Quantity for ABC"]',
    ) as HTMLInputElement;
    input.value = '1.5';
    const change = new Event('change');
    Object.defineProperty(change, 'target', { value: input });
    await component.changeQuantity(item, change);

    expect(tradingApi.validateQuantity).not.toHaveBeenCalled();
    expect(component.error()).toContain('whole number');
    expect(component.cart()[0].quantity).toBe(1);
    expect(workspace.saveCart).not.toHaveBeenCalled();
  });

  it('matches the Python cart total fixture without currency conversion', () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    const component = fixture.componentInstance;
    const scannerSnapshot = (ticker: string) => ({
      ticker,
      instrumentKey: ticker,
      recommendation: 'BUY',
      price: 125.5,
      rsi14: null,
      averageVolume20: null,
      relativeVolume: null,
      atrPct: null,
      sma50: null,
      positiveSignals: null,
      signalScore: null,
      passesFilters: true,
    });

    component.cart.set([
      {
        id: 'PGIL',
        ticker: 'PGIL',
        name: 'PGIL · Pearl Global Industries Limited (NSE)',
        signal: 'BUY',
        quantity: 3,
        holdingQuantity: 0,
        price: 125.5,
        currency: 'INR',
        snapshot: scannerSnapshot('PGIL'),
      },
      {
        id: 'BBB.BO',
        ticker: 'BBB.BO',
        name: 'BBB.BO',
        signal: 'SELL',
        quantity: -2,
        holdingQuantity: 10,
        price: 50,
        currency: 'INR',
        snapshot: { ...scannerSnapshot('BBB.BO'), price: 50 },
      },
    ]);

    expect(component.totals()).toEqual({
      currency: 'INR',
      buys: '376.50',
      sells: '100.00',
      net: '276.50',
    });
  });

  it('uses decimal-safe estimate and total formatting at display boundaries', () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    const component = fixture.componentInstance;
    const makeItem = (id: string, quantity: number, price: number | null) => ({
      id,
      ticker: id,
      name: id,
      signal: quantity < 0 ? 'SELL' : 'BUY',
      quantity,
      holdingQuantity: 0,
      price,
      currency: 'INR',
      snapshot: {
        ticker: id,
        instrumentKey: id,
        recommendation: 'BUY',
        price,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: true,
      },
    });

    const buy = makeItem('BUY', 3, 0.1);
    const sell = makeItem('SELL', -1, 1.005);
    component.cart.set([buy, sell]);

    expect(component.estimate(buy)).toBe('0.30');
    expect(component.estimate(sell)).toBe('1.01');
    expect(component.totals()).toEqual({
      currency: 'INR',
      buys: '0.30',
      sells: '1.01',
      net: '-0.71',
    });

    const zeroQuantity = makeItem('ZERO', 0, 10);
    component.cart.set([zeroQuantity]);
    expect(component.estimate(zeroQuantity)).toBe('0.00');
    expect(component.totals()).toBeNull();

    const unavailablePrice = makeItem('MISSING', 1, null);
    component.cart.set([unavailablePrice]);
    expect(component.estimate(unavailablePrice)).toBeNull();
    expect(component.totals()).toBeNull();
  });

  it('renders the Python Cart row controls without unsupported table tools', async () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    const component = fixture.componentInstance;
    const item: ResearchCartItem = {
      id: 'ABC',
      ticker: 'ABC',
      name: 'ABC Company',
      signal: 'SELL',
      quantity: -2,
      holdingQuantity: 8,
      price: 25,
      currency: 'INR',
      snapshot: {
        ticker: 'ABC',
        instrumentKey: 'ABC',
        recommendation: 'SELL',
        price: 25,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: false,
      },
    };

    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));
    component.cart.set([item]);
    fixture.detectChanges();

    const rendered = fixture.nativeElement as HTMLElement;
    expect(rendered.querySelector('[aria-label="Research cart"]')).not.toBeNull();
    expect(rendered.querySelector('input[aria-label="Quantity for ABC"]')).not.toBeNull();
    expect(
      rendered.querySelector('input[aria-label="Percentage of holding for ABC"]'),
    ).not.toBeNull();
    expect(
      rendered.querySelector('button[aria-label="Review ABC (no order is placed)"]'),
    ).not.toBeNull();
    expect(rendered.querySelector('button[aria-label="Remove ABC from cart"]')).not.toBeNull();
    expect(rendered.querySelector('button[aria-label="Add filters"]')).toBeNull();
    expect(rendered.querySelector('.column-filter-row')).toBeNull();
    expect(rendered.querySelector('.pagination')).toBeNull();
    expect(
      (
        rendered.querySelector(
          'input[aria-label="Percentage of holding for ABC"]',
        ) as HTMLInputElement
      ).value,
    ).toBe('25.00%');
    expect(rendered.textContent).toContain('Estimated: 2 × LTP ₹25.00 = ₹50.00');
    fixture.destroy();
  });

  it('reviews a single row without placing an order', async () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    const component = fixture.componentInstance;
    const item: ResearchCartItem = {
      id: 'ABC',
      ticker: 'ABC',
      name: 'ABC',
      signal: 'SELL',
      quantity: -2,
      holdingQuantity: 8,
      price: 25,
      currency: 'INR',
      snapshot: {
        ticker: 'ABC',
        instrumentKey: 'ABC',
        recommendation: 'SELL',
        price: 25,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: false,
      },
    };
    tradingApi.validateQuantity.mockReturnValue(of(true));
    component.cart.set([item]);

    await component.reviewCart(item);

    expect(tradingApi.validateQuantity).toHaveBeenCalledWith(8, -2);
    expect(component.reviewTarget()).toBe('ABC');
    expect(component.reviewRows()).toEqual([item]);
    expect(component.reviewText(item)).toContain('25.00% of holding');
    expect(component.reviewText(item)).toContain('Estimated: 2 × LTP ₹25.00 = ₹50.00');
  });

  it('does not publish an in-flight cart write after the account changes', async () => {
    const fixture = TestBed.createComponent(WatchlistsCartComponent);
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    const item: ResearchCartItem = {
      id: 'ABC',
      ticker: 'ABC',
      name: 'ABC',
      signal: 'BUY',
      quantity: 1,
      holdingQuantity: 0,
      price: 10,
      currency: null,
      snapshot: {
        ticker: 'ABC',
        instrumentKey: 'ABC',
        recommendation: 'BUY',
        price: 10,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: true,
      },
    };
    component.cart.set([item]);
    let finishWrite: (() => void) | undefined;
    workspace.saveCart.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishWrite = () => resolve('items');
        }),
    );

    const pending = component.removeCartItem(item);
    scopeKey.set('account:another-account');
    fixture.detectChanges();
    finishWrite?.();
    await pending;

    expect(component.cart()).toEqual([]);
    expect(component.loading()).toBe(false);
    fixture.destroy();
  });
});
