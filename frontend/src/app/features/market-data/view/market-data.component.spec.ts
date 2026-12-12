import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import {
  MarketDataSnapshot,
  MarketDataStatus,
  MarketQuote,
  OhlcvBar,
  SchedulerStatus
} from '../model/market-data.models';
import { MarketDataApiService } from '../service/market-data-api.service';
import { MarketDataComponent } from './market-data.component';

describe('MarketDataComponent', () => {
  const status: MarketDataStatus = {
    provider: 'InvestIQ deterministic fixture',
    mode: 'MOCK',
    available: true,
    metadata: {
      provider: 'InvestIQ deterministic fixture',
      freshness: 'FRESH',
      fetchedAt: '2026-12-12T09:00:00Z',
      ageSeconds: 30,
      ttlSeconds: 180,
      marketOpen: true,
      timezone: 'Asia/Kolkata',
      message: 'Fixture data is current.'
    },
    marketHours: {
      checkedAt: '2026-12-12T09:00:00Z',
      timezone: 'Asia/Kolkata',
      marketOpenTime: '09:15:00',
      marketCloseTime: '15:30:00',
      marketOpen: true,
      holiday: false,
      holidayCalendarConfigured: false,
      holidayCalendar: 'WEEKDAYS_ONLY'
    }
  };
  const quote: MarketDataSnapshot<MarketQuote> = {
    data: {
      instrumentKey: 'NSE_EQ|TEST000001',
      symbol: 'TEST',
      lastPrice: 101.5,
      open: 99,
      high: 105,
      low: 95,
      close: 100,
      volume: 15000,
      vwap: 100.25,
      openInterest: 0,
      bestBid: 101,
      bestBidQuantity: 12,
      bestBidOrders: 2,
      bestAsk: 102,
      bestAskQuantity: 9,
      bestAskOrders: 1,
      bidAskSpreadPercentage: 0.9901,
      lowerCircuit: 90,
      upperCircuit: 120,
      circuitLocked: false,
      providerTimestamp: '2026-12-12T09:00:00Z',
      timestamp: '2026-12-12T09:00:00Z'
    },
    metadata: status.metadata
  };
  const candles: MarketDataSnapshot<OhlcvBar[]> = {
    data: [{
      tradeDate: '2026-12-11',
      open: 99,
      high: 105,
      low: 95,
      close: 101.5,
      volume: 15000
    }],
    metadata: status.metadata
  };
  const jobs: SchedulerStatus = {
    enabled: false,
    timezone: 'Asia/Kolkata',
    jobs: [{
      jobKey: 'market-data-refresh',
      description: 'Refresh cached market-data snapshots',
      state: 'DISABLED',
      enabled: false,
      scheduleDescription: 'No trigger registered',
      timezone: 'Asia/Kolkata',
      maxAttempts: 3,
      overlapPreventionEnabled: true,
      idempotencyEnabled: true,
      lastStartedAt: null,
      lastFinishedAt: null,
      lastAttempt: 0,
      lastErrorCode: null
    }],
    message: 'Java scheduling is disabled; no jobs are running.'
  };
  const api = {
    getStatus: vi.fn(),
    getQuote: vi.fn(),
    getDailyCandles: vi.fn(),
    getSchedulerStatus: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    api.getStatus.mockReturnValue(of(status));
    api.getQuote.mockReturnValue(of(quote));
    api.getDailyCandles.mockReturnValue(of(candles));
    api.getSchedulerStatus.mockReturnValue(of(jobs));
    await TestBed.configureTestingModule({
      imports: [MarketDataComponent],
      providers: [{ provide: MarketDataApiService, useValue: api }]
    }).compileComponents();
  });

  it('renders provider freshness, normalized quote/history, and disabled job status', async () => {
    const fixture = TestBed.createComponent(MarketDataComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('MOCK');
    expect(fixture.nativeElement.textContent).toContain('FRESH');
    expect(fixture.nativeElement.textContent).toContain('101.5');
    expect(fixture.nativeElement.textContent).toContain('2026-12-11');
    expect(fixture.nativeElement.textContent).toContain('Scheduler disabled');
    expect(fixture.nativeElement.textContent).toContain('DISABLED');
  });

  it('keeps stale data visible and reports a later API failure', async () => {
    const fixture = TestBed.createComponent(MarketDataComponent);
    const component = fixture.componentInstance;
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    api.getStatus.mockReturnValue(throwError(() => new Error('Status unavailable')));

    await component.load();

    expect(component.error()).toContain('Status unavailable');
    expect(component.stale()).toBe(true);
    expect(component.quote()).toEqual(quote);
  });

  it('presents unavailable state when provider data is absent', async () => {
    const unavailableStatus: MarketDataStatus = {
      ...status,
      available: false,
      metadata: { ...status.metadata, freshness: 'UNAVAILABLE', fetchedAt: null, ageSeconds: null }
    };
    api.getStatus.mockReturnValue(of(unavailableStatus));
    api.getQuote.mockReturnValue(of({
      data: null,
      metadata: unavailableStatus.metadata
    }));
    api.getDailyCandles.mockReturnValue(of({
      data: [],
      metadata: unavailableStatus.metadata
    }));
    const fixture = TestBed.createComponent(MarketDataComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('No market-data provider is connected');
    expect(fixture.nativeElement.textContent).toContain('Quote unavailable');
  });
});
