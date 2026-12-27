import { of } from 'rxjs';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { provideRouter } from '@angular/router';
import { EquitiesComponent } from './equities.component';
import { equityScannerReducer } from '../store/equity-scanner.reducer';
import {
  loadEquityReadSourceSuccess,
  loadInvestiqDetails,
  loadInvestiqSummaries,
  loadInvestiqSummariesSuccess,
  exportInvestiqCsv,
  clearPublishedRows,
  loadPublishedCatalog,
  loadPublishedCatalogSuccess,
  loadPublishedRows,
  loadPublishedRowsSuccess,
  publishedSnapshotFailure,
  runEquityThesisBatch,
  runEquityThesisBatchSuccess,
  updateJevSettings,
} from '../store/equity-scanner.actions';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { brokerSnapshotLoaded, portfolioLoaded } from '../../portfolio/store/portfolio.actions';
import { type Holding, type PortfolioResponse } from '../../portfolio/model/portfolio.models';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { brokersReducer } from '../../brokers/store/brokers.reducer';
import {
  loadBrokersForSnapshotRestore,
  loadBrokersSuccess,
  setSelectedBroker,
  syncBrokerSuccess,
} from '../../brokers/store/brokers.actions';
import { type BrokerSyncResponse } from '../../brokers/model/broker.models';
import {
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  EquityThesisBatchResult,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
} from '../model/equity-scanner.models';
import { GghpDataTableComponent } from '../../../shared/gghp-data-table/gghp-data-table.component';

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

const portfolioResponse = (holdings: Holding[]): PortfolioResponse => ({
  grossExposure: 0,
  netMarketValue: 0,
  investedValue: 0,
  profitLoss: 0,
  returnPercentage: 0,
  holdings: holdings.map((holding) => ({
    ...holding,
    marketValue: holding.quantity * holding.marketPrice,
    profitLoss: 0,
    returnPercentage: 0,
    allocationPercentage: 0,
  })),
});

const brokerResult = (
  holdings: Holding[],
  broker: BrokerSyncResponse['broker'] = 'UPSTOX',
  accountIdentifier = 'upstox-test',
): BrokerSyncResponse => {
  const portfolio = portfolioResponse(holdings);
  return {
    broker,
    availableCash: 0,
    holdings: portfolio,
    positions: { ...portfolio, holdings: [] },
    mutualFunds: { ...portfolio, holdings: [] },
    portfolio,
    fetchedAt: '2026-12-20T10:00:00Z',
    accountIdentity: { displayName: `Test ${broker} account`, identifier: accountIdentifier },
    attemptedAt: '2026-12-20T10:00:00Z',
    lastSuccessfulSyncAt: '2026-12-20T10:00:00Z',
    nextAutoRefreshAt: '2026-12-21T10:00:00Z',
    feedDiagnostics: {},
  };
};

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
          brokers: brokersReducer,
        }),
        provideEffects([]),
        provideRouter([]),
        { provide: ResearchWorkspaceService, useValue: researchWorkspace },
        { provide: SettingsStorageService, useValue: settingsPreferences },
        { provide: IntelligenceApiService, useValue: intelligenceApi },
      ],
    }).compileComponents();
  });

  it('renders the stale-source metadata returned by the publication API', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    const store = TestBed.inject(Store);
    store.dispatch(loadPublishedCatalogSuccess({
      catalog: {
        ...catalog([listing('STALE')]),
        stats: { stale_sources: ['catalog'] },
      },
    }));

    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.stale-publication-warning')?.textContent)
      .toContain('Stale sources: catalog');
    fixture.destroy();
  });

  it('shows changed source versions separately from source age', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    const store = TestBed.inject(Store);
    store.dispatch(loadPublishedCatalogSuccess({
      catalog: {
        ...catalog([listing('CHANGED')]),
        stats: {
          stale_sources: ['quotes'],
          source_version_mismatches: ['quotes'],
        },
      },
    }));

    fixture.detectChanges();

    expect(fixture.nativeElement.textContent)
      .toContain('Source version changed since publication: quotes');
    fixture.destroy();
  });

  it('restores the broker snapshot without loading the generic portfolio cache', () => {
    const dispatch = vi.spyOn(TestBed.inject(Store), 'dispatch');
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();

    expect(dispatch).toHaveBeenCalledWith(loadBrokersForSnapshotRestore());
    expect(dispatch).not.toHaveBeenCalledWith(expect.objectContaining({
      type: '[Portfolio] Load',
    }));
    fixture.destroy();
  });

  it('uses one server-page request in InvestIQ mode and fetches details only on expansion', () => {
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.selectUniverse('all');
    expect(component.quickFilter()).toBe('passed');
    store.dispatch(loadEquityReadSourceSuccess({ source: 'investiq' }));
    dispatch.mockClear();

    const query = {
      page: 1,
      size: 10,
      sort: 'signal',
      direction: 'desc' as const,
      filters: {},
    };
    component.selectUniverse('all');
    component.requestInvestiqSummary(query);
    component.requestInvestiqSummary(query);
    expect(dispatch).toHaveBeenCalledTimes(1);
    expect(dispatch).toHaveBeenLastCalledWith(
      loadInvestiqSummaries({
        query: {
          universe: 'all',
          page: 1,
          size: 10,
          sort: 'signal',
          direction: 'desc',
          filters: { quickFilter: 'all', columns: {} },
        },
      }),
    );

    const row = baseRow('DETAIL');
    store.dispatch(loadInvestiqSummariesSuccess({
      response: {
        status: 'AVAILABLE',
        universe: 'all',
        publicationId: 'pub-1',
        publishedAt: '2026-12-24T00:00:00Z',
        dataFreshnessAt: '2026-12-24T00:00:00Z',
        total: 1,
        page: 1,
        size: 10,
        cacheStatus: 'MISS',
        rows: [row],
      },
    }));
    component.updateExpandedRows(new Set([row.instrumentKey]));
    expect(dispatch).toHaveBeenLastCalledWith(
      loadInvestiqDetails({
        instrumentKey: row.instrumentKey,
        publicationId: 'pub-1',
      }),
    );
    const callsAfterDetailLoad = dispatch.mock.calls.length;
    component.updateExpandedRows(new Set());
    component.updateExpandedRows(new Set([row.instrumentKey]));
    expect(dispatch).toHaveBeenCalledTimes(callsAfterDetailLoad);
    fixture.destroy();
  });

  it('keeps the InvestIQ export to 13 standard columns and disables duplicate clicks', () => {
    const store = TestBed.inject(Store);
    const fixture = TestBed.createComponent(EquitiesComponent);
    const component = fixture.componentInstance;
    store.dispatch(loadEquityReadSourceSuccess({ source: 'investiq' }));
    component.selectUniverse('all');
    fixture.detectChanges();

    store.dispatch(
      loadInvestiqSummariesSuccess({
        response: {
          status: 'AVAILABLE',
          universe: 'all',
          publicationId: 'pub-1',
          publishedAt: '2026-12-24T00:00:00Z',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          total: 1,
          page: 1,
          size: 10,
          cacheStatus: 'MISS',
          rows: [baseRow('CSV')],
        },
      }),
    );
    fixture.detectChanges();
    expect(component.scannerTableColumns().filter((column) => !column.optional)).toHaveLength(13);

    store.dispatch(
      exportInvestiqCsv({
        query: {
          universe: 'all',
          page: 1,
          size: 100,
          sort: 'signal',
          direction: 'desc',
          filters: { quickFilter: 'all', columns: {} },
        },
        requestId: 1,
      }),
    );
    fixture.detectChanges();

    const download = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).find((button) => button.textContent?.trim() === 'Download CSV') as HTMLButtonElement;
    expect(component.investiqCsvExportLoading()).toBe(true);
    expect(download.disabled).toBe(true);
    fixture.destroy();
  });

  it('refreshes the current InvestIQ page, sort, and column filters', () => {
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const fixture = TestBed.createComponent(EquitiesComponent);
    const component = fixture.componentInstance;
    store.dispatch(loadEquityReadSourceSuccess({ source: 'investiq' }));
    component.selectUniverse('all');
    fixture.detectChanges();
    store.dispatch(
      loadInvestiqSummariesSuccess({
        response: {
          status: 'AVAILABLE',
          universe: 'all',
          publicationId: 'pub-1',
          publishedAt: '2026-12-24T00:00:00Z',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          total: 100,
          page: 1,
          size: 10,
          cacheStatus: 'MISS',
          rows: [baseRow('REFRESH')],
        },
      }),
    );
    fixture.detectChanges();

    const table = fixture.debugElement.query(By.directive(GghpDataTableComponent))
      .componentInstance as GghpDataTableComponent<PublishedEquityScannerRow>;
    table.page.set(3);
    table.pageSize.set(25);
    table.currentSort.set({ key: 'price', direction: 'desc' });
    table.columnFilters.set({
      symbol: { text: 'REFRESH', min: '', max: '', selected: '', operator: 'range', value: '' },
    });
    fixture.detectChanges();
    const currentQuery = {
      universe: 'all' as const,
      page: 3,
      size: 25,
      sort: 'price',
      direction: 'desc' as const,
      filters: {
        quickFilter: 'all' as const,
        columns: {
          symbol: {
            text: 'REFRESH',
            min: '',
            max: '',
            selected: '',
            operator: 'range' as const,
            value: '',
          },
        },
      },
    };
    store.dispatch(
      loadInvestiqSummariesSuccess({
        response: {
          status: 'AVAILABLE',
          universe: 'all',
          publicationId: 'pub-1',
          publishedAt: '2026-12-24T00:00:00Z',
          dataFreshnessAt: '2026-12-24T00:00:00Z',
          total: 100,
          page: 3,
          size: 25,
          cacheStatus: 'MISS',
          rows: [baseRow('REFRESH')],
        },
      }),
    );
    fixture.detectChanges();
    dispatch.mockClear();

    component.reloadCatalog();

    expect(dispatch).toHaveBeenCalledWith(loadPublishedCatalog());
    expect(dispatch).toHaveBeenCalledWith(loadInvestiqSummaries({ query: currentQuery }));
    expect(table.page()).toBe(3);
    expect(table.pageSize()).toBe(25);
    expect(table.columnFilters()['symbol']?.text).toBe('REFRESH');
    fixture.destroy();
  });

  it('distinguishes no broker connection from an unavailable selected-account snapshot', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);

    store.dispatch(loadBrokersSuccess({ brokers: [] }));
    expect(component.portfolioSourceStatus()).toBe('no-connection');

    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true,
      }],
    }));
    store.dispatch(setSelectedBroker({ broker: 'UPSTOX' }));
    store.dispatch(portfolioLoaded({ holdings: [] }));

    expect(component.portfolioSourceStatus()).toBe('unavailable');
    fixture.destroy();
  });

  it('waits for a universe selection before loading published scanner rows', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();
    const nseListings = Array.from({ length: 9 }, (_, index) => listing(`STOCK${index + 1}`));
    const bseListing = {
      ...listing('BSE1'),
      instrumentKey: 'BSE_EQ|BSE1',
      exchange: 'BSE',
    };

    store.dispatch(
      portfolioLoaded({
        holdings: [
          {
            symbol: bseListing.ticker,
            exchange: bseListing.exchange,
            instrumentKey: bseListing.instrumentKey,
            quantity: 1,
            averageCost: 100,
            marketPrice: 110,
          },
        ],
      }),
    );
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([...nseListings, bseListing]) }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.universe()).toBe('select');
    expect(component.activeInstrumentKeys()).toEqual([]);
    const universeSelect = (fixture.nativeElement as HTMLElement).querySelector(
      'select',
    ) as HTMLSelectElement;
    expect(universeSelect.value).toBe('select');
    expect(Array.from(universeSelect.options).map((option) => option.textContent?.trim())).toEqual([
      'Select stocks to scan',
      'All listed stocks (NSE + BSE)',
      'NSE-listed stocks',
      'BSE-listed stocks',
      'Portfolio holdings',
      'Pick individual stocks',
    ]);
    expect(dispatch).not.toHaveBeenCalledWith(
      expect.objectContaining({ type: '[Equity Scanner] Load Published Rows' }),
    );

    const callsBeforeNseSelection = dispatch.mock.calls.length;
    universeSelect.value = 'nse';
    universeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.universe()).toBe('nse');
    expect(dispatch).toHaveBeenCalledTimes(callsBeforeNseSelection + 2);
    expect(component.activeInstrumentKeys()).toEqual(nseListings.map((item) => item.instrumentKey));
    expect(component.activeInstrumentKeys()).toHaveLength(9);
    expect(universeSelect.value).toBe('nse');
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: nseListings.map((item) => item.instrumentKey),
      }),
    );
    const callsAfterNseSelection = dispatch.mock.calls.length;
    universeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(dispatch).toHaveBeenCalledTimes(callsAfterNseSelection);
    store.dispatch(publishRows(...nseListings.map((item) => baseRow(item.ticker))));
    fixture.detectChanges();
    expect(
      component
        .stageSummary()
        .slice(0, 4)
        .map(({ count, total }) => [count, total]),
    ).toEqual([
      [9, 9],
      [9, 9],
      [9, 9],
      [9, 9],
    ]);
    expect(component.stageSummary()[4].total).toBe(9);
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();

    dispatch.mockClear();
    component.selectUniverse('all');
    fixture.detectChanges();
    expect(component.publishedRows()).toEqual([]);
    expect(dispatch).toHaveBeenNthCalledWith(1, clearPublishedRows());
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: [...nseListings, bseListing].map((item) => item.instrumentKey),
      }),
    );
    expect(dispatch).toHaveBeenCalledTimes(2);
    expect(component.activeInstrumentKeys()).toHaveLength(10);
    fixture.destroy();
  });

  it('keeps every selected broker equity visible and left-joins optional research', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    dispatch.mockClear();

    const tickers = [
      'GRSE',
      'FORCEMOT',
      'BSE',
      'UJJIVANSFB',
      'SUZLON',
      'SMLMAH',
      'SBC',
      'POLYCAB',
      'COFORGE',
    ];
    const holdings: Holding[] = tickers.map((symbol) => ({
      symbol,
      exchange: 'NSE',
      instrumentKey: `NSE|BROKER-${symbol}`,
      quantity: 1,
      averageCost: 100,
      marketPrice: 110,
    }));
    const catalogListings = ['GRSE', 'BSE', 'COFORGE'].map((ticker) => ({
      ...listing(ticker),
      instrumentKey: `NSE_EQ|CATALOG-${ticker}`,
    }));

    component.selectUniverse('portfolio');
    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'CONNECTED',
        connectionMessage: 'Connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true,
      }],
    }));
    store.dispatch(setSelectedBroker({ broker: 'UPSTOX' }));
    const selectedAccountResult = brokerResult(holdings);
    store.dispatch(syncBrokerSuccess({ result: selectedAccountResult }));
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(catalogListings) }));
    store.dispatch(brokerSnapshotLoaded({
      holdings,
      portfolio: selectedAccountResult.portfolio,
      broker: 'UPSTOX',
      accountIdentifier: selectedAccountResult.accountIdentity?.identifier,
    }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.quickFilter()).toBe('all');
    expect(component.activeInstrumentKeys()).toHaveLength(9);
    for (const ticker of tickers) {
      expect(fixture.nativeElement.textContent).toContain(ticker);
    }
    expect(component.researchInstrumentKeys()).toEqual(
      catalogListings.map((item) => item.instrumentKey),
    );
    expect(component.scannerRows().map((row) => row.ticker)).toEqual(tickers);
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: catalogListings.map((item) => item.instrumentKey),
      }),
    );

    store.dispatch(
      publishRows(
        baseRow('GRSE', {
          instrumentKey: 'NSE_EQ|CATALOG-GRSE',
          stage2Passed: false,
          recommendation: 'REJECTED',
          gateReason: 'ADX < 18',
        }),
        baseRow('BSE', { instrumentKey: 'NSE_EQ|CATALOG-BSE' }),
      ),
    );
    fixture.detectChanges();

    expect(component.scannerRows()).toHaveLength(9);
    const failedGateRow = component.scannerRows().find((row) => row.ticker === 'GRSE');
    expect(failedGateRow?.recommendation).toBe('REJECTED');
    expect(failedGateRow?.stage2Passed).toBe(false);
    expect(failedGateRow?.gateReason).toBe('ADX < 18');
    expect(component.scannerRows().find((row) => row.ticker === 'FORCEMOT')?.recommendation)
      .toBe('NOT EVALUATED');
    expect(component.portfolioResearchCounts()).toEqual({
      total: 9,
      matched: 2,
      unavailable: 7,
    });

    const replacement: Holding[] = [{
      symbol: 'NEWSTOCK',
      exchange: 'BSE',
      instrumentKey: 'BSE|BROKER-NEWSTOCK',
      quantity: 2,
      averageCost: 50,
      marketPrice: 55,
    }];
    store.dispatch(
      brokerSnapshotLoaded({
        holdings: replacement,
        portfolio: portfolioResponse(replacement),
        broker: 'UPSTOX',
        accountIdentifier: selectedAccountResult.accountIdentity?.identifier,
      }),
    );
    fixture.detectChanges();

    expect(component.scannerRows().map((row) => row.ticker)).toEqual(['NEWSTOCK']);
    expect(component.portfolioResearchCounts()).toEqual({
      total: 1,
      matched: 0,
      unavailable: 1,
    });

    store.dispatch(loadBrokersSuccess({
      brokers: ['UPSTOX', 'ZERODHA'].map((id) => ({
        id: id as 'UPSTOX' | 'ZERODHA',
        displayName: id,
        authMethod: id === 'UPSTOX' ? 'UPSTOX_OAUTH2' as const : 'ZERODHA_REQUEST_TOKEN' as const,
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'] as const,
        connectionStatus: 'CONNECTED' as const,
        connectionMessage: 'Connected.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: true,
      })),
    }));
    store.dispatch(setSelectedBroker({ broker: 'ZERODHA' }));
    store.dispatch(syncBrokerSuccess({
      result: brokerResult([], 'ZERODHA', 'zerodha-test'),
    }));

    expect(component.portfolioRowsAvailable()).toBe(false);
    expect(component.scannerRows()).toEqual([]);
    expect(component.portfolioSourceStatus()).toBe('unavailable');
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    fixture.destroy();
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

  it('recalculates the same published universe after a valid JEV settings edit', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const rowListing = listing('ABC');
    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([rowListing]) }));
    fixture.detectChanges();
    await fixture.whenStable();
    dispatch.mockClear();

    store.dispatch(publishRows(baseRow('ABC')));
    component.selectedRowKeys.set([rowListing.instrumentKey]);
    fixture.detectChanges();

    const trigger = (fixture.nativeElement as HTMLElement).querySelector(
      '.jev-settings-trigger',
    ) as HTMLElement;
    trigger.click();
    fixture.detectChanges();
    const minPrice = (fixture.nativeElement as HTMLElement).querySelector(
      '#jev-minLastPrice',
    ) as HTMLInputElement;

    minPrice.value = '-1';
    minPrice.dispatchEvent(new Event('input', { bubbles: true }));
    minPrice.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(component.jevSettings().minLastPrice).toBe(DEFAULT_JEV_ELIGIBILITY_SETTINGS.minLastPrice);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Value must be at least 0.',
    );

    minPrice.value = '101';
    minPrice.dispatchEvent(new Event('input', { bubbles: true }));
    minPrice.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    await fixture.whenStable();

    expect(component.jevSettings().minLastPrice).toBe(101);
    expect(component.selectedRowKeys()).toEqual([rowListing.instrumentKey]);
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: [rowListing.instrumentKey],
        jevSettings: { ...DEFAULT_JEV_ELIGIBILITY_SETTINGS, minLastPrice: 101 },
      }),
    );

    store.dispatch(
      publishRows(baseRow('ABC', { stage2Passed: false, recommendation: 'REJECTED' })),
    );
    fixture.detectChanges();
    expect(component.stageSummary()[2].count).toBe(0);
    expect(component.selectedRowKeys()).toEqual([rowListing.instrumentKey]);
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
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
    expect(component.stageSummary()[3].count).toBe(1);
    expect(component.stageSummary()[3].total).toBe(1);
    expect(component.stageSummary()[4].count).toBe(1);
    expect(component.stageSummary()[4].total).toBe(1);
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    const nativeElement = fixture.nativeElement as HTMLElement;
    expect(nativeElement.textContent).toContain('High-Volume Breakouts');
    expect(nativeElement.querySelectorAll('.stage-count')[4].textContent?.trim()).toBe('1');
  });

  it('shows published Stage 3 records when selected without starting an enrichment or AI run', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const listings = [listing('CACHED'), listing('MISSING')];
    const rows = [
      baseRow('CACHED', {
        enrichment: {
          cache_source: 'TURSO_CACHE',
          cache_lookup_status: 'FOUND',
          cache_fresh: true,
          derivatives: { status: 'OK' },
        },
      }),
      baseRow('MISSING', { enrichment: { cache_lookup_status: 'MISSING' } }),
    ];

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog(listings) }));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(component.snapshotLoading()).toBe(true);

    const nativeElement = fixture.nativeElement as HTMLElement;
    const enrichmentButton = nativeElement.querySelectorAll<HTMLButtonElement>(
      '.pipeline-stage .stage-step',
    )[3];
    dispatch.mockClear();
    enrichmentButton.click();
    fixture.detectChanges();
    expect(component.selectedPipelineStage()).toBe('Enrichment');
    expect(component.stage3EmptyMessage()).toBe('Loading published Stage 3 data...');
    expect(dispatch).not.toHaveBeenCalled();

    store.dispatch(publishRows(...rows));
    fixture.detectChanges();
    expect(component.scannerRows().map((row) => row.ticker)).toEqual(['CACHED']);
    expect(component.enrichmentRows().map((row) => row.ticker)).toEqual(['CACHED']);
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Published Stage 3 enrichment records',
    );

    enrichmentButton.click();
    fixture.detectChanges();
    expect(component.selectedPipelineStage()).toBeNull();
    expect(component.scannerRows().map((row) => row.ticker)).toEqual(['CACHED', 'MISSING']);
    fixture.destroy();
  });

  it('reloads saved Stage 3 data on selection and does not repeat completed lookups', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const selected = listing('LOOKUP');
    const missing = baseRow('LOOKUP', {
      enrichment: { cache_lookup_status: 'MISSING' },
    });

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([selected]) }));
    fixture.detectChanges();
    store.dispatch(
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [missing],
          message: null,
        },
      }),
    );
    fixture.detectChanges();
    dispatch.mockClear();

    component.selectEnrichmentStage();

    expect(dispatch).toHaveBeenCalledWith(
      loadPublishedRows({
        instrumentKeys: [selected.instrumentKey],
        jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      }),
    );
    expect(component.stage3LookupCounts()).toEqual({
      eligible: 1,
      retrieved: 0,
      missing: 0,
      unavailable: 0,
      loading: 1,
    });
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();

    store.dispatch(
      loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: 'snapshot-1',
          rows: [missing],
          message: null,
        },
      }),
    );
    fixture.detectChanges();
    expect(component.stage3LookupCounts()).toEqual({
      eligible: 1,
      retrieved: 0,
      missing: 1,
      unavailable: 0,
      loading: 0,
    });

    dispatch.mockClear();
    component.selectEnrichmentStage();
    component.selectEnrichmentStage();
    expect(dispatch).not.toHaveBeenCalledWith(
      expect.objectContaining({ type: '[Equity Scanner] Load Published Rows' }),
    );
    expect(component.publishedRows()).toHaveLength(1);
    fixture.destroy();
  });

  it('counts mixed found, missing, and unavailable Stage 3 lookup outcomes', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    component.selectUniverse('all');
    const rows = [
      baseRow('FOUND', {
        enrichment: {
          cache_source: 'TURSO_CACHE',
          cache_fresh: true,
          cache_lookup_status: 'FOUND',
          derivatives: { status: 'OK' },
        },
      }),
      baseRow('STALE', {
        enrichment: {
          cache_source: 'TURSO_CACHE',
          cache_fresh: false,
          cache_lookup_status: 'STALE',
          derivatives: { status: 'OK' },
        },
      }),
      baseRow('PUBLISHED', { enrichment: { sector: 'Technology' } }),
      baseRow('MISSING', { enrichment: { cache_lookup_status: 'MISSING' } }),
      baseRow('UNAVAILABLE', { enrichment: { cache_lookup_status: 'UNAVAILABLE' } }),
      baseRow('INVALID', { enrichment: { cache_lookup_status: 'INVALID_TIMESTAMP' } }),
    ];
    store.dispatch(publishRows(...rows));
    component.selectEnrichmentStage();
    store.dispatch(
      loadPublishedRowsSuccess({
        response: {
          status: 'PARTIAL',
          batchId: 'snapshot-1',
          rows,
          message: 'Stage 3 lookup partially unavailable.',
        },
      }),
    );
    fixture.detectChanges();

    expect(component.stage3LookupCounts()).toEqual({
      eligible: 6,
      retrieved: 3,
      missing: 1,
      unavailable: 2,
      loading: 0,
    });
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Retrieved (FOUND/STALE/published): 3',
    );
    fixture.destroy();
  });

  it('distinguishes an empty Stage 3 result from an unavailable lookup or request error', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);

    component.selectUniverse('all');
    store.dispatch(
      publishRows(baseRow('MISSING', { enrichment: { cache_lookup_status: 'MISSING' } })),
    );
    component.selectEnrichmentStage();
    fixture.detectChanges();
    expect(component.stage3EmptyMessage()).toBe(
      'No published Stage 3 enrichment records are available. No enrichment run was started.',
    );

    store.dispatch(
      publishRows(baseRow('UNAVAILABLE', { enrichment: { cache_lookup_status: 'UNAVAILABLE' } })),
    );
    fixture.detectChanges();
    expect(component.stage3EmptyMessage()).toContain('cache lookup is unavailable');

    store.dispatch(publishedSnapshotFailure({ message: 'Published rows could not be loaded.' }));
    fixture.detectChanges();
    expect(component.stage3EmptyMessage()).toBe('Published Stage 3 data could not be loaded.');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Published rows could not be loaded.',
    );
    fixture.destroy();
  });

  it('retries unavailable published Stage 3 rows through the existing snapshot action', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const oneListing = listing('RETRY');

    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([oneListing]) }));
    fixture.detectChanges();
    store.dispatch(
      loadPublishedRowsSuccess({
        response: {
          status: 'UNAVAILABLE',
          batchId: null,
          rows: [],
          message: 'Published rows unavailable.',
        },
      }),
    );
    fixture.detectChanges();
    dispatch.mockClear();

    component.selectEnrichmentStage();

    expect(dispatch).toHaveBeenCalledWith(
      loadPublishedRows({
        instrumentKeys: [oneListing.instrumentKey],
        jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      }),
    );
    expect(component.snapshotLoading()).toBe(true);
    fixture.destroy();
  });

  it('counts cached Stage 3 data and displays its stale state and source timestamp', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.selectUniverse('all');
    const store = TestBed.inject(Store);
    const stale = baseRow('STALE', {
      enrichment: {
        cache_source: 'TURSO_CACHE',
        cache_fresh: false,
        cache_lookup_status: 'STALE',
        fetched_at: 1_700_000_000,
        derivatives: { status: 'OK' },
        news_and_consensus: { status: 'OK' },
      },
    });
    const missing = baseRow('MISSING', {
      enrichment: { cache_lookup_status: 'MISSING' },
    });
    const unavailable = baseRow('UNAVAILABLE', {
      enrichment: { cache_lookup_status: 'UNAVAILABLE' },
    });
    const invalidTimestamp = baseRow('INVALID-TIMESTAMP', {
      enrichment: { cache_lookup_status: 'INVALID_TIMESTAMP' },
    });
    store.dispatch(publishRows(stale, missing, unavailable, invalidTimestamp));
    fixture.detectChanges();

    expect(component.stageSummary()[3].count).toBe(1);
    const fundamentalsGroup = component.scannerDetailGroups(stale).find(
      (group) => group.label === 'Fundamentals & outlook',
    );
    const cacheFields = fundamentalsGroup?.panels.flatMap((panel) => panel.fields) ?? [];
    expect(cacheFields).toContainEqual(
      expect.objectContaining({ label: 'Stage 3 cache', value: 'Stale cached data' }),
    );
    expect(
      cacheFields.find((field) => field.label === 'Cache fetched at')?.value,
    ).not.toBe('1700000000');
    const missingCache = component
      .scannerDetailGroups(missing)
      .find((group) => group.label === 'Fundamentals & outlook')
      ?.panels.flatMap((panel) => panel.fields);
    expect(missingCache).toContainEqual(
      expect.objectContaining({ label: 'Stage 3 cache', value: 'No cached record' }),
    );
    expect(missingCache).toContainEqual(
      expect.objectContaining({ label: 'News/analyst status', value: 'Not enriched in DB yet.' }),
    );
    for (const [row, expected] of [
      [unavailable, 'Cache lookup unavailable'],
      [invalidTimestamp, 'Cached timestamp invalid or in the future'],
    ] as const) {
      const fields = component
        .scannerDetailGroups(row)
        .find((group) => group.label === 'Fundamentals & outlook')
        ?.panels.flatMap((panel) => panel.fields);
      expect(fields).toContainEqual(
        expect.objectContaining({ label: 'Stage 3 cache', value: expected }),
      );
    }
    fixture.destroy();
  });

  it('uses the Python Explore control and table labels and formats the snapshot time in IST', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.selectUniverse('all');
    const store = TestBed.inject(Store);
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([listing('ABC')]) }));
    fixture.detectChanges();
    store.dispatch(
      publishRows(
        baseRow('ABC', {
          updatedAt: '2025-01-01 10:00:00.123+05:30',
          quote: { last_price: 120, timestamp: '2025-01-01T10:00:01.456+05:30' },
        }),
      ),
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const nativeElement = fixture.nativeElement as HTMLElement;
    expect(nativeElement.textContent).toContain('Choose which stocks to scan');
    expect(nativeElement.textContent).toContain('Scanner snapshot: 01 Jan 2025, 15:30 IST');
    expect(nativeElement.textContent).toContain('Quote · 2025-01-01T10:00:01.456+05:30');
    expect(nativeElement.textContent).toContain('DB · 2025-01-01 10:00:00.123+05:30');
    expect(
      nativeElement.querySelectorAll('.pipeline-stage')[2]?.querySelector('.stage-count')
        ?.textContent?.replace(/\s+/g, ' ')
        .trim(),
    ).toBe('P1 / 1');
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

  it('renders the five pipeline icons and Python-default editable JEV controls', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();

    const nativeElement = fixture.nativeElement as HTMLElement;
    expect(nativeElement.querySelectorAll('.pipeline-stage')).toHaveLength(5);
    expect(nativeElement.querySelectorAll('.stage-icon')).toHaveLength(5);
    expect(fixture.componentInstance.stageSummary()[4].status).toBe('idle');

    const settings = nativeElement.querySelector(
      '.jev-settings-popover',
    ) as HTMLDetailsElement;
    settings.querySelector('summary')?.click();
    fixture.detectChanges();

    expect(settings.open).toBe(true);
    expect(settings.querySelector('[role="dialog"]')?.textContent).toContain(
      'Changes recalculate published features; market data is not refreshed.',
    );
    expect(settings.querySelectorAll('input[type="checkbox"]')).toHaveLength(8);
    expect(settings.querySelectorAll('input[type="number"]')).toHaveLength(9);
    expect(
      (settings.querySelector('#jev-minLastPrice') as HTMLInputElement).value,
    ).toBe('20');
    expect(
      (settings.querySelector('#jev-minHistoryBars') as HTMLInputElement).value,
    ).toBe('50');
    expect(
      (settings.querySelector('#jev-minHistoryBars') as HTMLInputElement).min,
    ).toBe('50');
    expect(
      (settings.querySelector('#jev-minHistoryBars') as HTMLInputElement).step,
    ).toBe('10');
    expect(
      Array.from(settings.querySelectorAll('input[type="checkbox"]')).every(
        (toggle) => (toggle as HTMLInputElement).checked,
      ),
    ).toBe(true);
    fixture.destroy();
  });

  it('rejects invalid history bars and recalculates the selected universe', async () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const rowListing = listing('ABC');
    component.selectUniverse('all');
    store.dispatch(loadPublishedCatalogSuccess({ catalog: catalog([rowListing]) }));
    fixture.detectChanges();
    await fixture.whenStable();
    store.dispatch(publishRows(baseRow('ABC')));
    component.selectedRowKeys.set([rowListing.instrumentKey]);
    fixture.detectChanges();
    dispatch.mockClear();

    const settings = (fixture.nativeElement as HTMLElement).querySelector(
      '.jev-settings-popover',
    ) as HTMLDetailsElement;
    settings.querySelector('summary')?.click();
    fixture.detectChanges();
    const historyBars = settings.querySelector(
      '#jev-minHistoryBars',
    ) as HTMLInputElement;

    historyBars.value = '49';
    historyBars.dispatchEvent(new Event('input', { bubbles: true }));
    historyBars.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(component.jevSettings().minHistoryBars).toBe(50);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Value must be at least 50.',
    );
    expect(dispatch).not.toHaveBeenCalledWith(
      expect.objectContaining({ type: '[Equity Scanner] Update JEV Settings' }),
    );

    historyBars.value = '60';
    historyBars.dispatchEvent(new Event('input', { bubbles: true }));
    historyBars.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    await fixture.whenStable();
    expect(component.jevSettings().minHistoryBars).toBe(60);
    expect(dispatch).toHaveBeenCalledWith(
      expect.objectContaining({
        type: '[Equity Scanner] Load Published Rows',
        instrumentKeys: [rowListing.instrumentKey],
        jevSettings: { ...DEFAULT_JEV_ELIGIBILITY_SETTINGS, minHistoryBars: 60 },
      }),
    );

    store.dispatch(
      publishRows(baseRow('ABC', { stage2Passed: false, recommendation: 'REJECTED' })),
    );
    fixture.detectChanges();
    expect(component.stageSummary()[2].count).toBe(0);

    historyBars.value = '50';
    historyBars.dispatchEvent(new Event('input', { bubbles: true }));
    historyBars.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(component.jevSettings().minHistoryBars).toBe(50);
    fixture.destroy();
  });

  it('updates each JEV rule toggle independently', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const settings = (fixture.nativeElement as HTMLElement).querySelector(
      '.jev-settings-popover',
    ) as HTMLDetailsElement;
    settings.querySelector('summary')?.click();
    fixture.detectChanges();

    for (const control of component.jevRuleControls) {
      const toggle = settings.querySelector(
        `[aria-label="Enable ${control.label}"]`,
      ) as HTMLInputElement;
      toggle.checked = false;
      toggle.dispatchEvent(new Event('change', { bubbles: true }));
      fixture.detectChanges();
      expect(component.jevSettings()[control.enabledKey]).toBe(false);

      toggle.checked = true;
      toggle.dispatchEvent(new Event('change', { bubbles: true }));
      fixture.detectChanges();
      expect(component.jevSettings()[control.enabledKey]).toBe(true);
    }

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

    (nativeElement.querySelector('button[aria-label="Filter STOCK"]') as HTMLElement).click();
    fixture.detectChanges();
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
    (nativeElement.querySelector('button[aria-label="Filter PRICE"]') as HTMLElement).click();
    fixture.detectChanges();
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
    const mappedSnapshotRow = baseRow('TCS', {
      dailyChangePct: -0.88,
      oneMonthChangePct: 6.33,
      threeMonthChangePct: 19.05,
      quote: { change_pct: 0 },
      features: {},
    });
    expect(component.scannerDailyChange(mappedSnapshotRow)).toBe(-0.88);
    expect(columns.find((column) => column.key === 'm1')?.value(mappedSnapshotRow)).toBe(6.33);
    expect(columns.find((column) => column.key === 'm3')?.value(mappedSnapshotRow)).toBe(19.05);
    expect(component.scannerDecisionSummary(row)).toBe('Signal based on 15 of 22 positive checks.');

    const groups = component.scannerDetailGroups(row);
    expect(groups.map((group) => group.label)).toEqual([
      'Company & ownership',
      'Live market data',
      'Trend & momentum',
      'Jev screening',
      'Investment classification',
      'Fundamentals & outlook',
      'News & events',
      'Market context',
      'Derivatives',
      'AI research',
    ]);
    const jevFields = groups.find((group) => group.label === 'Jev screening')?.panels[0].fields;
    expect(jevFields?.map((field) => field.label)).toEqual([
      'Decision',
      'Minimum price',
      'Maximum bid/ask spread',
      'Minimum daily volume',
      'Minimum ADX',
      'Maximum choppiness',
      'Minimum Piotroski score',
      'Minimum Altman Z-score',
      'Maximum promoter pledge',
      'Rejection reasons',
    ]);
    expect(jevFields?.map((field) => field.value)).toEqual([
      'STRONG_BUY · 93.0/100',
      'On · ₹20.00',
      'On · 0.75%',
      'On · 50,000 shares',
      'On · 18.0',
      'On · 61.8',
      'On · 4',
      'On · 1.81',
      'On · 25.00%',
      'None',
    ]);
    expect(jevFields?.slice(1, 9).every((field) =>
      field.help === 'Configured deterministic gatekeeper threshold.'
        && field.tone === 'neutral')).toBe(true);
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
    expect(indicators?.summary).toBe(
      '15 positive of 22 checks; unavailable indicators are not counted as positive.',
    );
    expect(indicators?.summaryTone).toBe('positive');
    expect(indicators?.fields).toHaveLength(22);
    const fundamentals = groups.find((group) => group.label === 'Fundamentals & outlook');
    expect(fundamentals?.panels.map((panel) => panel.label)).toEqual([
      'Fundamentals',
      'Analyst outlook',
    ]);
    expect(fundamentals?.panels[0].fields[0].value).toBe('No cached fundamentals available');
    expect(fundamentals?.panels[1].fields[0].value).toBe('Cache status not reported');
    const news = groups.find((group) => group.label === 'News & events');
    expect(news?.panels.map((panel) => panel.label)).toEqual(['Recent news']);
    expect(news?.panels[0].fields[0].value).toBe('No recent headlines available');
    expect(
      groups.find((group) => group.label === 'Market context')?.panels[0].fields[0].value,
    ).toBe('Macro context not available');
    const cachedMacroRow = baseRow('MACRO', {
      macro: {
        'BZ=F': { close: 95.44, observed_at: '2026-11-27T00:00:00+05:30' },
        'GC=F': { close: 3640, observed_at: '2026-11-27T00:00:00+05:30' },
        'INR=X': { close: 92.99, observed_at: '2026-11-28T00:00:00+05:30' },
        '^INDIAVIX': { close: 16.55, observed_at: '2026-11-27T00:00:00+05:30' },
        '^NSEI': {
          close: 25611.35,
          dma_200: 24110.25,
          observed_at: '2026-11-27T00:00:00+05:30',
        },
      },
      macroFetchedAt: 1_800_000_000,
    });
    const macroFields = component
      .scannerDetailGroups(cachedMacroRow)
      .find((group) => group.label === 'Market context')?.panels[0].fields;
    expect(macroFields?.find((field) => field.label === 'Bz=F · Close')?.value).toBe('95.44');
    expect(macroFields?.find((field) => field.label === 'Gc=F · Close')?.value).toBe('3,640');
    expect(macroFields?.find((field) => field.label === 'Inr=X · Close')?.value).toBe('92.99');
    expect(macroFields?.find((field) => field.label === '^Indiavix · Close')?.value).toBe('16.55');
    expect(macroFields?.find((field) => field.label === '^Nsei · Dma 200')?.value).toBe(
      '2.411e+04',
    );
    expect(macroFields?.find((field) => field.label === 'Bz=F · Observed At')?.value).toBe(
      '27 Nov 2026, 12:00 AM IST',
    );
    expect(
      groups.find((group) => group.label === 'AI research')?.panels[0].fields[0].value,
    ).toBe('Run AI thesis to generate a governed view');

    const nativeElement = fixture.nativeElement as HTMLElement;
    (
      nativeElement.querySelector(
        'button[aria-label="Expand details for ZENSARTECH"]',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    const renderedSections = Array.from(
      nativeElement.querySelectorAll('.scanner-detail-group-label'),
    );
    expect(renderedSections.map((section) => section.textContent?.trim())).toEqual(
      groups.map((group) => group.label),
    );
    expect(nativeElement.querySelectorAll('.scanner-detail-group details')).toHaveLength(0);
    expect(nativeElement.querySelector('.scanner-detail-fields dt')?.textContent).toContain(
      'Company',
    );
    const jevGroup = nativeElement.querySelector(
      '.scanner-detail-group[data-detail-group="Jev screening"]',
    ) as HTMLDetailsElement;
    jevGroup.querySelector('summary')?.dispatchEvent(
      new MouseEvent('click', { bubbles: true }),
    );
    fixture.detectChanges();
    const minimumPriceInfo = Array.from(
      nativeElement.querySelectorAll<HTMLElement>('.scanner-detail-info'),
    ).find((icon) =>
      icon.parentElement?.textContent?.includes('Minimum price'),
    );
    expect(minimumPriceInfo?.getAttribute('title'))
      .toBe('Configured deterministic gatekeeper threshold.');
    expect(jevGroup.textContent).toContain('On · ₹20.00');
    expect(jevGroup.textContent).toContain('On · 50,000 shares');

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

  it('shows partial-history limitations without presenting an unsupported verdict', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    const component = fixture.componentInstance;
    const row = baseRow('SHORT', {
      recommendation: 'NOT RATED',
      positiveChecks: 0,
      signalScore: 0,
      stage2Passed: false,
      historyBars: 31,
      gateReason: 'Technical verdict not rated: 31/50 history bars available.',
      features: {
        sma_20: 100,
        history_readiness: {
          status: 'INSUFFICIENT_HISTORY',
          bars_available: 31,
          technical_screen_minimum_bars: 50,
          message: 'Technical verdict not rated: 31/50 history bars available.',
          unavailable_indicators: { sma_50: 50, sma_200: 200 },
        },
      },
      decision: { passed: false, features: {}, signal_tier: 'NOT_RATED' },
    });

    expect(component.scannerDecisionSummary(row)).toBe(
      'Technical verdict not rated: 31/50 history bars available.',
    );
    const groups = component.scannerDetailGroups(row);
    const technical = groups
      .find((group) => group.label === 'Trend & momentum')
      ?.panels.find((panel) => panel.label === 'Technical indicators');
    expect(technical?.summaryTone).toBe('warning');
    expect(technical?.summary).toContain('not rated: 31/50');
    const readinessValue = technical?.fields
      .find((field) => field.label === 'History readiness')?.value;
    expect(readinessValue).toContain('31/50');
    expect(readinessValue).toContain('needs 50 bars');
    expect(technical?.fields.find((field) => field.label === 'SMA 20')?.value).toBe('100');
    expect(technical?.fields.find((field) => field.label === 'SMA 50')?.value).toBe(
      'Unavailable',
    );
    fixture.destroy();
  });

  it('reflects edited JEV thresholds and enabled states in expanded screening details', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const row = baseRow('EDITED', {
      decision: {
        passed: false,
        signal_tier: 'REJECTED',
        score: 42.55,
        reject_reasons: ['LOW_VOLUME<25000'],
      },
    });
    const editedSettings = {
      ...DEFAULT_JEV_ELIGIBILITY_SETTINGS,
      enableMinLastPrice: false,
      minLastPrice: 1234.5,
      enableMaxSpreadPct: false,
      maxSpreadPct: 0.25,
    };
    TestBed.inject(Store).dispatch(updateJevSettings({ settings: editedSettings }));

    const jevFields = component
      .scannerDetailGroups(row)
      .find((group) => group.label === 'Jev screening')?.panels[0].fields;
    expect(jevFields?.[0]).toMatchObject({
      value: 'REJECTED · 42.5/100',
      tone: 'negative',
    });
    expect(jevFields?.[1].value).toBe('Off · ₹1,234.50');
    expect(jevFields?.[2].value).toBe('Off · 0.25%');
    expect(jevFields?.[9]).toMatchObject({
      value: 'LOW_VOLUME<25000',
      tone: 'negative',
    });

    const noDecision = baseRow('MISSING_DECISION', { decision: {} });
    const missingDecisionFields = component
      .scannerDetailGroups(noDecision)
      .find((group) => group.label === 'Jev screening')?.panels[0].fields;
    expect(missingDecisionFields?.[0]).toMatchObject({
      value: 'Not available',
      tone: 'neutral',
    });
    expect(missingDecisionFields?.[9]).toMatchObject({
      value: 'None',
      tone: 'positive',
    });
    fixture.destroy();
  });

  it('formats available fundamental values and long details like Python GGHP', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const row = baseRow('ZENSARTECH', {
      fundamentals: {
        financialData: {
          currentPrice: 586,
          targetMeanPrice: 600.5,
          totalRevenue: 59_750_000_000,
          profitMargins: 0.1313,
          returnOnEquity: 0.1715,
          debtToEquity: 1.325,
        },
        defaultKeyStatistics: {
          mostRecentQuarter: '2026-09-30 00:00:00',
        },
        summaryProfile: {
          longBusinessSummary: 'Business description '.repeat(12),
        },
      },
    });

    const groups = component.scannerDetailGroups(row);
    const fundamentals = groups.find((group) => group.label === 'Fundamentals & outlook');
    const fields = fundamentals?.panels[0].fields ?? [];
    expect(fields.find((field) => field.label.endsWith('Current Price'))?.value).toBe('₹586.00');
    expect(fields.find((field) => field.label.endsWith('Target Mean Price'))?.value).toBe('600.5');
    const totalRevenue = fields.find((field) => field.label.endsWith('Total Revenue'));
    expect(totalRevenue?.value).toBe('₹5,975.00Cr');
    expect(totalRevenue?.title).toBe('59750000000');
    expect(fields.find((field) => field.label.endsWith('Profit Margins'))?.value).toBe('₹0.13');
    expect(fields.find((field) => field.label.endsWith('Return On Equity'))?.value).toBe('0.1715');
    expect(fields.find((field) => field.label.endsWith('Debt To Equity'))?.value).toBe('1.33x');
    expect(fields.find((field) => field.label.endsWith('Most Recent Quarter'))?.value).toBe(
      '30 Sept 2026, 12:00 AM IST',
    );

    TestBed.inject(Store).dispatch(publishRows(row));
    fixture.detectChanges();
    const nativeElement = fixture.nativeElement as HTMLElement;
    (
      nativeElement.querySelector(
        'button[aria-label="Expand details for ZENSARTECH"]',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    expect(
      nativeElement.querySelector('.scanner-detail-value-details > summary')?.textContent?.trim(),
    ).toBe('View full details');

    const unknownCurrency = baseRow('ABC', {
      exchange: 'NASDAQ',
      instrumentKey: 'NASDAQ|ABC',
      fundamentals: { financialData: { totalRevenue: 59_750_000_000 } },
    });
    expect(
      component
        .scannerDetailGroups(unknownCurrency)
        .find((group) => group.label === 'Fundamentals & outlook')
        ?.panels[0].fields[0].value,
    ).toBe('5.975e+10');
    fixture.destroy();
  });

  it('keeps selection while enabling a searched optional scanner column', () => {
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

  it('displays an unavailable AI thesis as LOW without storing a confidence value', () => {
    const fixture = TestBed.createComponent(EquitiesComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const row = baseRow('NOAI');
    const store = TestBed.inject(Store);
    store.dispatch(publishRows(row));
    fixture.detectChanges();

    const column = component.scannerTableColumns().find((item) => item.key === 'ai_confidence');
    expect(column?.value?.(row)).toBeNull();
    expect(column?.formatter?.(null, row)).toBe('LOW (0.0%)');
    expect(column?.tone?.(row, null)).toBe('negative');
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();

    const actualLowResult: EquityThesisBatchResult = {
      instrumentKey: row.instrumentKey,
      cacheSource: 'CACHE',
      createdAt: '2025-01-01T10:00:00Z',
      cacheWarning: null,
      thesis: {
        symbol: row.ticker,
        stance: 'HOLD',
        confidence_score: 0,
        time_horizon: 'INTRADAY',
        entry_price: row.price ?? 0,
        stop_loss: null,
        target_price: null,
        risk_reward_ratio: null,
        executive_thesis: 'Cached test result',
        bull_catalysts: [],
        bear_risks: [],
        data_gap_warnings: [],
      },
    };
    store.dispatch(
      runEquityThesisBatchSuccess({
        response: { results: [actualLowResult], failures: [], total: 1, completed: 1 },
      }),
    );
    fixture.detectChanges();

    expect(column?.value?.(row)).toBe(0);
    expect(column?.formatter?.(0, row)).toBe('LOW (0.0%)');
    expect(intelligenceApi.equityThesisBatch).not.toHaveBeenCalled();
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
      nativeElement.querySelector('button[aria-label="Filter STOCK"]') as HTMLElement | null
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
