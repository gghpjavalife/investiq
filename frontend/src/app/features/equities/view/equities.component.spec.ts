import { of } from 'rxjs';
import { TestBed } from '@angular/core/testing';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { provideRouter } from '@angular/router';
import { EquitiesComponent } from './equities.component';
import { equityScannerReducer } from '../store/equity-scanner.reducer';
import {
  loadPublishedCatalog,
  loadPublishedCatalogSuccess,
  loadPublishedRows,
  loadPublishedRowsSuccess,
  runEquityThesisBatch,
  runEquityThesisBatchSuccess,
} from '../store/equity-scanner.actions';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { portfolioLoaded } from '../../portfolio/store/portfolio.actions';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import {
  EquityThesisBatchResult,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';

const listing = (ticker: string): PublishedEquityScannerListing => ({
  ticker,
  instrumentKey: `NSE_EQ|${ticker}`,
  exchange: 'NSE',
  sector: 'Technology',
  isFno: false,
});

const baseRow = (
  ticker: string,
  fields: Partial<PublishedEquityScannerRow> = {},
): PublishedEquityScannerRow => ({
  ...listing(ticker),
  price: 120,
  dailyChangePct: 1.2,
  oneMonthChangePct: 3.4,
  threeMonthChangePct: 5.6,
  relativeVolume: 1.4,
  rsi14: 54,
  positiveChecks: 5,
  signalScore: 0.8,
  recommendation: 'BUY',
  horizon: '3–12M',
  fundGrade: 'A',
  piotroskiF: 6,
  gateReason: 'JEV passed',
  stage2Passed: true,
  isLocked: false,
  historyBars: 120,
  updatedAt: '2025-01-01T10:00:00Z',
  instrument: { name: `${ticker} Technologies` },
  quote: { last_price: 120 },
  features: { sma50: 110 },
  fundamentals: {},
  decision: { passed: true, features: { rsi_14: 54 } },
  enrichment: { source: 'published' },
  macro: {},
  macroFetchedAt: null,
  ...fields,
});

const profile = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  providerId: 'GEMINI' as const,
  name: 'Research',
  model: 'gemini-model',
  baseUrl: '',
};

const settingsPreferences = {
  getPreferences: vi.fn().mockResolvedValue({
    inAppMarketExitAlertsEnabled: true,
    emailAlertsEnabled: false,
    whatsappAlertsEnabled: false,
    brokerCredentialStorageConsent: false,
    brokerProfiles: [],
    aiProviderProfiles: [profile],
    activeAiProviderProfileId: profile.id,
  }),
};

const intelligenceApi = {
  credentialStatus: vi.fn().mockReturnValue(
    of({
      configurationId: profile.id,
      providerId: 'GEMINI',
      configured: true,
      credentialStorageAvailable: true,
      expired: false,
      expiresAt: null,
    }),
  ),
  equityThesisBatch: vi.fn(),
};

const researchWorkspace = {
  addScannerRows: vi.fn().mockResolvedValue({
    items: [],
    result: { added: 1, skipped: 0 },
  }),
};

const catalog = (listings: PublishedEquityScannerListing[]): PublishedEquityScannerCatalog => ({
  status: 'AVAILABLE',
  batchId: 'snapshot-1',
  publishedAt: '2025-01-01T10:00:00Z',
  totalSymbols: listings.length,
  stats: {},
  listings,
  message: null,
});

const publishRows = (
  ...rows: PublishedEquityScannerRow[]
): ReturnType<typeof loadPublishedRowsSuccess> =>
  loadPublishedRowsSuccess({
    response: {
      status: 'AVAILABLE',
      batchId: 'snapshot-1',
      rows,
      message: null,
    },
  });

describe('EquitiesComponent', () => {
  beforeEach(async () => {
    settingsPreferences.getPreferences.mockReset().mockResolvedValue({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: [],
      aiProviderProfiles: [profile],
      activeAiProviderProfileId: profile.id,
    });
    intelligenceApi.credentialStatus.mockReset().mockReturnValue(
      of({
        configurationId: profile.id,
        providerId: 'GEMINI',
        configured: true,
        credentialStorageAvailable: true,
        expired: false,
        expiresAt: null,
      }),
    );
    intelligenceApi.equityThesisBatch.mockReset();
    researchWorkspace.addScannerRows.mockReset().mockResolvedValue({
      items: [],
      result: { added: 1, skipped: 0 },
    });

    await TestBed.configureTestingModule({
      imports: [EquitiesComponent],
      providers: [
        provideStore({
          equityScanner: equityScannerReducer,
          portfolio: portfolioReducer,
        }),
        provideEffects([]),
        provideRouter([]),
        { provide: ResearchWorkspaceService, useValue: researchWorkspace },
        { provide: SettingsStorageService, useValue: settingsPreferences },
        { provide: IntelligenceApiService, useValue: intelligenceApi },
      ],
    }).compileComponents();
  });

  it('defaults to portfolio holdings and loads only the nine matched listings', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();
    const nineListings = Array.from({ length: 9 }, (_, index) => listing(`STOCK${index + 1}`));

    store.dispatch(
      portfolioLoaded({
        holdings: nineListings.map((item) => ({
          symbol: item.ticker,
          exchange: item.exchange,
          instrumentKey: item.instrumentKey,
          quantity: 1,
          averageCost: 100,
          marketPrice: 110,
        })),
      }),
    );
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(nineListings) }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.universe()).toBe('portfolio');
    expect(component.activeInstrumentKeys()).toEqual(
      nineListings.map((item) => item.instrumentKey),
    );
    expect(component.activeInstrumentKeys()).toHaveLength(9);
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: nineListings.map((item) => item.instrumentKey),
      }),
    );
  });

  it('loads all published listings while deriving Stage 4 eligibility from returned rows', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();
    const listings = Array.from({ length: 2813 }, (_, index) =>
      listing(`STOCK${String(index + 1).padStart(4, '0')}`),
    );

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(listings) }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.activeInstrumentKeys()).toHaveLength(2813);
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: listings.map((item) => item.instrumentKey),
      }),
    );

    store.dispatch(publishRows(baseRow(listings[0].ticker)));
    fixture.detectChanges();
    expect(component.publishedRows()).toHaveLength(1);
    expect(component.eligibleRows()).toHaveLength(1);
    expect(component.stageSummary()[4].total).toBe(1);
    fixture.destroy();
  });

  it('completes loading with an accurate empty state after an empty successful response', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const oneListing = listing('EMPTY');

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([oneListing]) }));
    fixture.detectChanges();
    expect(component.snapshotLoading()).toBe(true);

    store.dispatch(
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [],
          message: null,
        },
      }),
    );
    fixture.detectChanges();

    expect(component.snapshotLoading()).toBe(false);
    expect(component.snapshotError()).toBeNull();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'No published scanner rows',
    );
    fixture.destroy();
  });

  it('filters published listings whose sector is missing without throwing', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const unclassified = { ...listing('RELIANCE'), sector: null };
    TestBed.inject(Store).dispatch(
      loadPublishedCatalogSuccess({
        catalog: catalog([unclassified]),
      }),
    );
    component.selectUniverse('individual');
    component.searchText.set('REL');

    expect(component.filteredListings()).toEqual([unclassified]);
    component.searchText.set('unknown sector');
    expect(component.filteredListings()).toEqual([]);
  });

  it('renders the five source-derived stages without automatically running AI', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const rows = [baseRow('READY'), baseRow('REJECTED', { stage2Passed: false, decision: {} })];
    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(rows) }));
    fixture.detectChanges();
    store.dispatch(publishRows(...rows));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.stageSummary().map((stage) => stage.name)).toEqual([
      'Universe',
      'Live Pulse',
      'Technical Screen',
      'Enrichment',
      'AI Thesis',
    ]);
    expect(component.stageSummary()[1].count).toBe(2);
    expect(component.stageSummary()[2].count).toBe(1);
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('High-Volume Breakouts');
  });

  it('uses the Python Explore control and table labels and formats the snapshot time in IST', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.selectUniverse('all');
    const store = TestBed.inject(Store);
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([listing('ABC')]) }));
    fixture.detectChanges();
    store.dispatch(publishRows(baseRow('ABC')));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const nativeElement = fixture.nativeElement as HTMLElement;
    expect(nativeElement.textContent).toContain('Choose which stocks to scan');
    expect(nativeElement.textContent).toContain('Published 1 Jan 2025, 15:30 IST');
    expect(
      Array.from(nativeElement.querySelectorAll('button')).some(
        (button) => button.textContent?.trim() === 'Add to cart',
      ),
    ).toBe(true);
    expect(
      Array.from(nativeElement.querySelectorAll('button')).some(
        (button) => button.textContent?.trim() === 'Download CSV',
      ),
    ).toBe(true);
    fixture.destroy();
  });

  it('routes the shared-table Refresh action to the published catalog loader', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(publishRows(baseRow('ABC')));
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();

    const refresh = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).find((button) => button.textContent?.trim() === 'Refresh') as HTMLButtonElement;
    refresh.click();

    expect(dispatch).toHaveBeenCalledWith(loadPublishedCatalog());
    fixture.destroy();
  });

  it('applies the source-equivalent quick-filter predicates', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const rows = [
      baseRow('STRONG', { recommendation: 'STRONG BUY' }),
      baseRow('BUY', { recommendation: 'BUY', relativeVolume: 1.5 }),
      baseRow('REJECTED', { stage2Passed: false, recommendation: 'BUY', relativeVolume: 2 }),
      baseRow('JEV_REJECTED', {
        stage2Passed: true,
        recommendation: 'REJECTED',
        horizon: 'REJECT',
        positiveChecks: 6,
        relativeVolume: 2,
      }),
      baseRow('COMPOUNDER', { horizon: '3Y+', piotroskiF: 7, recommendation: 'WATCH' }),
    ];
    store.dispatch(publishRows(...rows));

    expect(component.quickFilteredRows().map((row) => row.ticker)).toEqual([
      'STRONG',
      'BUY',
      'COMPOUNDER',
    ]);
    component.setQuickFilter('ready-ai');
    expect(component.quickFilteredRows().map((row) => row.ticker)).toEqual(['STRONG', 'BUY']);
    component.setQuickFilter('volume');
    expect(component.quickFilteredRows().map((row) => row.ticker)).toEqual(['BUY']);
    component.setQuickFilter('compounders');
    expect(component.quickFilteredRows().map((row) => row.ticker)).toEqual(['COMPOUNDER']);
  });

  it('renders source-ordered columns and delegates sorting and filtering to the shared table', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const rows = [
      baseRow('BUY', { recommendation: 'BUY', price: 200 }),
      baseRow('STRONG', { recommendation: 'STRONG BUY', price: 100 }),
      baseRow('WATCH', { recommendation: 'WATCH', price: 150 }),
    ];
    TestBed.inject(Store).dispatch(publishRows(...rows));
    fixture.detectChanges();

    expect(
      component
        .scannerTableColumns()
        .slice(0, 13)
        .map((column) => column.label),
    ).toEqual([
      'STOCK',
      'VERDICT',
      'HORIZON',
      'TECH SCORE',
      'FUND. GRADE',
      'PRICE',
      '1D %',
      '1M %',
      '3M %',
      'REL VOL',
      'RSI 14',
      'GATE WHY',
      'AI THESIS',
    ]);

    const nativeElement = fixture.nativeElement as HTMLElement;
    const displayedTickers = (): string[] =>
      Array.from(
        nativeElement.querySelectorAll('.holdings-table tbody tr:not(.holding-details-row)'),
      ).map((row) => row.querySelector('.ticker-cell')?.textContent?.trim().split(/\s+/)[0] ?? '');
    expect(displayedTickers()).toEqual(['STRONG', 'BUY', 'WATCH']);

    (nativeElement.querySelector('[aria-label="Sort by PRICE"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(displayedTickers()).toEqual(['BUY', 'WATCH', 'STRONG']);

    (nativeElement.querySelector('summary[aria-label="Filter STOCK"]') as HTMLElement).click();
    const stockFilter = nativeElement.querySelector(
      'input[aria-label="Filter STOCK"]',
    ) as HTMLInputElement;
    stockFilter.value = 'watch';
    stockFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(displayedTickers()).toEqual(['WATCH']);

    (
      nativeElement.querySelector('button[aria-label="Clear filters"]') as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    (nativeElement.querySelector('summary[aria-label="Filter PRICE"]') as HTMLElement).click();
    const maximumPrice = nativeElement.querySelector(
      'input[aria-label="Maximum PRICE"]',
    ) as HTMLInputElement;
    maximumPrice.value = '140';
    maximumPrice.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(displayedTickers()).toEqual(['STRONG']);
    fixture.destroy();
  });

  it('uses published feature values and GGHP-formatted non-AI scanner details', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const row = baseRow('ZENSARTECH', {
      price: 583.45,
      dailyChangePct: 0,
      oneMonthChangePct: null,
      threeMonthChangePct: null,
      relativeVolume: 0.14,
      rsi14: 60.37,
      positiveChecks: 15,
      recommendation: 'STRONG BUY',
      horizon: '3Y+',
      gateReason: 'Research unavailable',
      stage2Passed: true,
      instrument: {
        name: 'ZENSAR TECHNOLOGIES LTD',
        segment: 'NSE_EQ',
        isin: 'INE520A01027',
      },
      quote: {
        last_price: 583.45,
        change_pct: 0,
        open: 587.8,
        high: 588.75,
        low: 575.8,
        close: 583.5,
        volume: 102446,
        vwap: 580.99,
        is_circuit_locked: false,
        timestamp: '2026-12-14T04:15:00Z',
      },
      features: {},
      decision: {
        passed: true,
        signal_tier: 'STRONG_BUY',
        score: 93,
        reject_reasons: [],
        investment_classification: {
          investment_tag: 'LONG-TERM',
          pass_long: true,
          pass_short: false,
          missing_metrics: [],
          failed_short: [],
          failed_long: ['quarterly_sales_growth'],
        },
        features: {
          last_price: 583.45,
          return_1d_pct: -0.89,
          return_1m_pct: 5.42,
          return_3m_pct: 33.53,
          sma_20: 551.5,
          sma_50: 525.4,
          sma_200: 507.6,
          ema_21: 559.2,
          rsi_14: 60.37,
        },
      },
      fundamentals: {},
      enrichment: {},
      macro: {},
    });
    TestBed.inject(Store).dispatch(publishRows(row));
    fixture.detectChanges();

    expect(component.scannerDailyChange(row)).toBe(-0.89);
    const columns = component.scannerTableColumns();
    expect(columns.find((column) => column.key === 'm1')?.value(row)).toBe(5.42);
    expect(columns.find((column) => column.key === 'm3')?.value(row)).toBe(33.53);
    expect(columns.find((column) => column.key === 'gate_why')?.value(row)).toBe(
      'All Gates Passed',
    );
    expect(component.scannerDecisionSummary(row)).toBe('Signal based on 15 of 22 positive checks.');

    const groups = component.scannerDetailGroups(row);
    const liveQuote = groups.find((group) => group.label === 'Live market data')?.panels[0];
    expect(liveQuote?.fields.find((field) => field.key === 'quote.last_price')?.value).toBe(
      '583.5',
    );
    expect(liveQuote?.fields.find((field) => field.key === 'quote.volume')?.value).toBe(
      '1.024e+05',
    );
    expect(liveQuote?.fields.find((field) => field.key === 'quote.timestamp')?.value).toBe(
      '14 Dec 2026, 09:45 AM IST',
    );
    const indicators = groups
      .find((group) => group.label === 'Trend & momentum')
      ?.panels.find((panel) => panel.label === 'Technical indicators');
    expect(indicators?.summary).toBe('15 positive of 22 assessed');
    expect(indicators?.fields).toHaveLength(22);
    expect(
      groups.find((group) => group.label === 'Fundamentals & outlook')?.panels[0].fields[0].value,
    ).toBe('No cached fundamentals available');

    const techMahindra = baseRow('TECHM', { quote: { last_price: 959.25 } });
    expect(
      component
        .scannerDetailGroups(techMahindra)
        .find((group) => group.label === 'Live market data')
        ?.panels[0].fields.find((field) => field.key === 'quote.last_price')?.value,
    ).toBe('959.2');

    const lowVolumeBuy = baseRow('LOWVOL', {
      recommendation: 'BUY',
      positiveChecks: 15,
      relativeVolume: 0.4,
      horizon: '3–12M • 3Y+',
      gateReason: 'Research unavailable',
      stage2Passed: true,
      decision: {
        passed: true,
        investment_classification: { investment_tag: 'SHORT + LONG' },
        features: {},
      },
    });
    expect(component.scannerGateReason(lowVolumeBuy)).toBe('Low Rel Vol (0.40x)');
    fixture.destroy();
  });

  it('keeps selection while applying a searched optional scanner column', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const row = baseRow('ABC', { features: { sma_50: 110 } });
    TestBed.inject(Store).dispatch(publishRows(row));
    fixture.detectChanges();
    const nativeElement = fixture.nativeElement as HTMLElement;

    (nativeElement.querySelector('input[aria-label="Select ABC"]') as HTMLInputElement).click();
    fixture.detectChanges();
    (nativeElement.querySelector('button[aria-label="Add filters"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const search = nativeElement.querySelector(
      'input[aria-label="Search fields"]',
    ) as HTMLInputElement;
    search.value = 'Sma 50';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();

    const option = Array.from(nativeElement.querySelectorAll('.column-options label')).find(
      (label) => label.textContent?.includes('Features · Sma 50'),
    );
    expect(option).toBeDefined();
    (option?.querySelector('input') as HTMLInputElement).click();
    fixture.detectChanges();
    (
      Array.from(nativeElement.querySelectorAll('button')).find((button) =>
        button.textContent?.includes('Apply selected columns'),
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();

    expect(nativeElement.querySelector('thead')?.textContent).toContain('Features · Sma 50');
    expect(
      (nativeElement.querySelector('input[aria-label="Select ABC"]') as HTMLInputElement).checked,
    ).toBe(true);
    fixture.destroy();
  });

  it('allows Stage 4 only for selected Stage 2 rows with technical features', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const passed = baseRow('PASSED');
    const rejected = baseRow('REJECTED', { stage2Passed: false });
    const jevRejected = baseRow('JEV_REJECTED', {
      recommendation: 'REJECTED',
      horizon: 'REJECT',
      positiveChecks: 6,
      decision: { passed: false, features: { rsi_14: 54 } },
    });
    const noFeatures = baseRow('NOFEATURES', { features: {}, decision: {} });
    const topLevelFeaturesOnly = baseRow('TOPLEVELONLY', {
      features: { rsi_14: 54 },
      decision: { passed: true },
    });
    const invalidInstrumentKey = baseRow('INVALIDKEY', {
      instrumentKey: 'BSE_EQ|INVALIDKEY',
    });
    TestBed.inject(Store).dispatch(
      publishRows(
        passed,
        rejected,
        jevRejected,
        noFeatures,
        topLevelFeaturesOnly,
        invalidInstrumentKey,
      ),
    );
    component.setRowSelected(passed, true);
    component.setRowSelected(rejected, true);
    component.setRowSelected(jevRejected, true);
    component.setRowSelected(noFeatures, true);
    component.setRowSelected(topLevelFeaturesOnly, true);
    component.setRowSelected(invalidInstrumentKey, true);

    expect(component.eligibleRows()).toEqual([passed, topLevelFeaturesOnly]);
  });

  it('matches the verified nine-holding Stage 2 and Stage 4 counts', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const snapshotRow = (
      ticker: string,
      stage2Passed: boolean,
      recommendation: string,
    ): PublishedEquityScannerRow =>
      baseRow(ticker, {
        stage2Passed,
        recommendation,
        features: { adx_14: 22, choppiness_14: 48, rsi_14: 54 },
        decision: { passed: stage2Passed, score: 85, gate_why_reason: 'JEV result' },
      });
    const rows = [
      snapshotRow('BSE', true, 'BUY'),
      snapshotRow('GRSE', true, 'BUY'),
      snapshotRow('COFORGE', false, 'REJECTED'),
      snapshotRow('FORCEMOT', true, 'BUY'),
      snapshotRow('UJJIVANSFB', true, 'REJECTED'),
      snapshotRow('SUZLON', true, 'REJECTED'),
      snapshotRow('SMLMAH', false, 'REJECTED'),
      snapshotRow('SBC', true, 'REJECTED'),
      snapshotRow('POLYCAB', false, 'REJECTED'),
    ];

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(rows) }));
    fixture.detectChanges();
    await fixture.whenStable();
    store.dispatch(publishRows(...rows));
    fixture.detectChanges();

    expect(component.stageSummary()[2].count).toBe(6);
    expect(component.stageSummary()[2].total).toBe(9);
    expect(component.quickFilteredRows().map((row) => row.ticker)).toEqual([
      'BSE',
      'GRSE',
      'FORCEMOT',
    ]);
    expect(component.stageSummary()[4].total).toBe(3);
    fixture.destroy();
  });

  it('runs Stage 4 on every eligible row in the active table filter', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    await fixture.whenStable();
    await vi.waitFor(() => expect(component.aiCredentialReady()).toBe(true));
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();
    const first = baseRow('ABC');
    const second = baseRow('XYZ');
    const rejected = baseRow('NOFEATURES', { stage2Passed: false, decision: {} });
    store.dispatch(publishRows(first, second, rejected));
    component.setRowSelected(first, true);

    component.handleScannerTableAction({
      actionId: 'stage-four-filtered',
      pageRows: [first],
      filteredRows: [first, second, rejected],
      selectedRows: [first],
      columns: [],
    });

    expect(dispatch).toHaveBeenCalledWith(
      runEquityThesisBatch({
        request: {
          instrumentKeys: [first.instrumentKey, second.instrumentKey],
          requestedInstrumentKeys: [first.instrumentKey, second.instrumentKey],
          configurationId: profile.id,
          providerId: 'GEMINI',
          model: profile.model,
        },
      }),
    );
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('routes shared-table selection and Cart actions to the existing parent workflow', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const row = baseRow('ABC');
    TestBed.inject(Store).dispatch(publishRows(row));
    fixture.detectChanges();
    const nativeElement = fixture.nativeElement as HTMLElement;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();

    (nativeElement.querySelector('input[aria-label="Select ABC"]') as HTMLInputElement).click();
    fixture.detectChanges();
    (
      Array.from(nativeElement.querySelectorAll('button')).find(
        (button) => button.textContent?.trim() === 'Add to cart',
      ) as HTMLButtonElement
    ).click();
    await fixture.whenStable();

    expect(researchWorkspace.addScannerRows).toHaveBeenCalledOnce();
    expect(researchWorkspace.addScannerRows.mock.calls[0][0]).toHaveLength(1);
    expect(researchWorkspace.addScannerRows.mock.calls[0][0][0].ticker).toBe('ABC');
    expect(researchWorkspace.addScannerRows.mock.calls[0][1]).toEqual([row]);

    await fixture.whenStable();
    fixture.detectChanges();
    const stageFourButton = Array.from(nativeElement.querySelectorAll('button')).find(
      (button) => button.textContent?.trim() === 'AI Thesis',
    ) as HTMLButtonElement;
    expect(stageFourButton.disabled).toBe(false);
    stageFourButton.click();
    expect(dispatch).toHaveBeenCalledWith(
      runEquityThesisBatch({
        request: {
          instrumentKeys: [row.instrumentKey],
          requestedInstrumentKeys: [row.instrumentKey],
          configurationId: profile.id,
          providerId: 'GEMINI',
          model: profile.model,
        },
      }),
    );
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('surfaces an actionable message when Cart is requested without a selection', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(publishRows(baseRow('ABC')));
    fixture.detectChanges();
    const nativeElement = fixture.nativeElement as HTMLElement;
    const addToCart = Array.from(nativeElement.querySelectorAll('button')).find(
      (button) => button.textContent?.trim() === 'Add to cart',
    ) as HTMLButtonElement;
    expect(addToCart.disabled).toBe(false);
    addToCart.click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(nativeElement.querySelector('[role="alert"]')?.textContent).toContain(
      'Select one or more visible research rows',
    );
    expect(researchWorkspace.addScannerRows).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('adds only high-confidence buy theses with their result context to Cart', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const row = baseRow('ABC');
    const thesis = {
      symbol: 'ABC',
      stance: 'STRONG_BUY' as const,
      confidence_score: 0.805,
      time_horizon: 'SWING_1_5D' as const,
      entry_price: 120,
      stop_loss: 115,
      target_price: 135,
      risk_reward_ratio: 3,
      executive_thesis: 'Source-aligned thesis',
      bull_catalysts: [],
      bear_risks: [],
      data_gap_warnings: [],
    };
    const response: EquityThesisBatchResult = {
      instrumentKey: row.instrumentKey,
      cacheSource: 'LIVE_LLM',
      createdAt: '2025-01-01T10:00:00Z',
      cacheWarning: null,
      thesis,
    };
    TestBed.inject(Store).dispatch(publishRows(row));
    TestBed.inject(Store).dispatch(
      runEquityThesisBatchSuccess({
        response: { results: [response], failures: [], total: 1, completed: 1 },
      }),
    );
    fixture.detectChanges();

    expect(component.stage4ShortlistRows().map((item) => item.ticker)).toEqual(['ABC']);
    expect(component.stage4TableColumns().map((column) => column.label)).toEqual([
      'TICKER',
      'HORIZON',
      'CONFIDENCE',
      'SIGNAL',
      'ENTRY',
      'STOP',
      'TARGET',
      'THESIS',
    ]);
    expect(
      component
        .scannerTableColumns()
        .find((column) => column.key === 'ai_confidence')
        ?.formatter?.(0, row),
    ).toBe('HIGH (80.5%)');
    expect(
      component
        .stage4TableColumns()
        .find((column) => column.key === 'confidence')
        ?.formatter?.(0, component.stage4ShortlistRows()[0]),
    ).toBe('HIGH · 80%');
    expect(
      (fixture.nativeElement as HTMLElement).querySelectorAll('app-gghp-data-table'),
    ).toHaveLength(2);
    expect((fixture.nativeElement as HTMLElement).querySelector('.thesis-table')).toBeNull();

    await component.addHighConfidenceToCart();

    const cartRows = researchWorkspace.addScannerRows.mock.calls[0][0];
    expect(cartRows).toHaveLength(1);
    expect(cartRows[0].equityThesis).toEqual(thesis);
    expect(cartRows[0].recommendation).toBe('STRONG_BUY');
    expect(researchWorkspace.addScannerRows.mock.calls[0][1]).toEqual([row]);
  });

  it('restricts the shortlist to rows matching the shared scanner table filters', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const rows = [baseRow('ABC'), baseRow('XYZ')];
    const results: EquityThesisBatchResult[] = rows.map((row) => ({
      instrumentKey: row.instrumentKey,
      cacheSource: 'CACHE',
      createdAt: '2026-12-15T10:00:00Z',
      cacheWarning: null,
      thesis: {
        symbol: row.ticker,
        stance: 'BUY',
        confidence_score: 0.75,
        time_horizon: 'SWING_1_5D',
        entry_price: 120,
        stop_loss: null,
        target_price: null,
        risk_reward_ratio: null,
        executive_thesis: 'Source-derived test result',
        bull_catalysts: [],
        bear_risks: [],
        data_gap_warnings: [],
      },
    }));
    const store = TestBed.inject(Store);
    store.dispatch(publishRows(...rows));
    store.dispatch(
      runEquityThesisBatchSuccess({
        response: { results, failures: [], total: results.length, completed: results.length },
      }),
    );
    fixture.detectChanges();

    const nativeElement = fixture.nativeElement as HTMLElement;
    (
      nativeElement.querySelector('summary[aria-label="Filter STOCK"]') as HTMLElement | null
    )?.click();
    fixture.detectChanges();
    const tickerFilter = nativeElement.querySelector(
      'input[aria-label="Filter STOCK"]',
    ) as HTMLInputElement;
    tickerFilter.value = 'ABC';
    tickerFilter.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    expect(fixture.componentInstance.stage4ShortlistRows().map((row) => row.ticker)).toEqual([
      'ABC',
    ]);
    fixture.destroy();
  });

  it('adds selected shortlist rows and their published metadata to Cart', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const row = baseRow('ABC');
    const result: EquityThesisBatchResult = {
      instrumentKey: row.instrumentKey,
      cacheSource: 'CACHE',
      createdAt: '2026-12-15T10:00:00Z',
      cacheWarning: null,
      thesis: {
        symbol: 'ABC',
        stance: 'HOLD',
        confidence_score: 0.6,
        time_horizon: 'POSITIONAL_2_6W',
        entry_price: 120,
        stop_loss: null,
        target_price: null,
        risk_reward_ratio: null,
        executive_thesis: 'Source-derived shortlist result',
        bull_catalysts: [],
        bear_risks: [],
        data_gap_warnings: [],
      },
    };
    const store = TestBed.inject(Store);
    store.dispatch(publishRows(row));
    store.dispatch(
      runEquityThesisBatchSuccess({
        response: { results: [result], failures: [], total: 1, completed: 1 },
      }),
    );
    fixture.detectChanges();
    const shortlistRow = fixture.componentInstance.stage4ShortlistRows()[0];

    fixture.componentInstance.handleStage4TableAction({
      actionId: 'add-selected-picks',
      pageRows: [shortlistRow],
      filteredRows: [shortlistRow],
      selectedRows: [shortlistRow],
      columns: [],
    });
    await fixture.whenStable();

    expect(researchWorkspace.addScannerRows).toHaveBeenCalledOnce();
    expect(researchWorkspace.addScannerRows.mock.calls[0][0][0].equityThesis).toEqual(
      result.thesis,
    );
    expect(researchWorkspace.addScannerRows.mock.calls[0][1]).toEqual([row]);
    fixture.destroy();
  });
});
