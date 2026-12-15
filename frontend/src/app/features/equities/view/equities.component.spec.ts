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
  decision: { features: { rsi_14: 54 } },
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
    const passed = baseRow('PASSED', { decision: { passed: true } });
    const rejected = baseRow('REJECTED', { stage2Passed: false });
    const jevRejected = baseRow('JEV_REJECTED', {
      recommendation: 'REJECTED',
      horizon: 'REJECT',
      positiveChecks: 6,
    });
    const noFeatures = baseRow('NOFEATURES', { features: {}, decision: {} });
    TestBed.inject(Store).dispatch(publishRows(passed, rejected, jevRejected, noFeatures));
    component.setRowSelected(passed, true);
    component.setRowSelected(rejected, true);
    component.setRowSelected(jevRejected, true);
    component.setRowSelected(noFeatures, true);

    expect(component.eligibleSelectedRows()).toEqual([passed]);
  });

  it('dispatches the per-equity Stage 4 request using the saved Gemini profile', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const component = fixture.componentInstance;
    await vi.waitFor(() => expect(component.aiCredentialReady()).toBe(true));
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();
    const row = baseRow('ABC');
    store.dispatch(publishRows(row));
    component.setRowSelected(row, true);
    component.runStageFour();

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
        (button) => button.textContent?.trim() === 'Add to Cart',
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
      (button) => button.textContent?.trim() === 'Add to Cart',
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
      confidence_score: 0.9,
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

    await component.addHighConfidenceToCart();

    const cartRows = researchWorkspace.addScannerRows.mock.calls[0][0];
    expect(cartRows).toHaveLength(1);
    expect(cartRows[0].equityThesis).toEqual(thesis);
    expect(cartRows[0].recommendation).toBe('STRONG_BUY');
    expect(researchWorkspace.addScannerRows.mock.calls[0][1]).toEqual([row]);
  });
});
