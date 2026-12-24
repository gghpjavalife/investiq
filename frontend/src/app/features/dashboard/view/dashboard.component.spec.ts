import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideEffects } from '@ngrx/effects';
import { Store, provideStore } from '@ngrx/store';
import { of, throwError } from 'rxjs';
import {
  brokersFailure,
  loadBrokersSuccess,
  setBrokerAutoRefreshEnabled,
  syncBroker,
  syncBrokerFailure,
  syncBrokerSuccess
} from '../../brokers/store/brokers.actions';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import {
  selectBrokerSyncResults,
  selectBrokersLoading
} from '../../brokers/store/brokers.selectors';
import { BrokerDescriptor, BrokerSyncResponse } from '../../brokers/model/broker.models';
import { brokersReducer } from '../../brokers/store/brokers.reducer';
import { calculatePortfolioSuccess } from '../../portfolio/store/portfolio.actions';
import { portfolioReducer } from '../../portfolio/store/portfolio.reducer';
import { CalculatedHolding } from '../../portfolio/model/portfolio.models';
import { equityScannerReducer } from '../../equities/store/equity-scanner.reducer';
import {
  loadPublishedCatalog,
  loadPublishedCatalogSuccess,
  loadPublishedRows,
  loadPublishedRowsSuccess
} from '../../equities/store/equity-scanner.actions';
import {
  DEFAULT_JEV_ELIGIBILITY_SETTINGS,
  PublishedEquityScannerCatalog,
  PublishedEquityScannerListing,
  PublishedEquityScannerRow
} from '../../equities/model/equity-scanner.models';
import {
  EQUITY_JEV_RULE_CONTROLS,
  EquityResearchDetailService
} from '../../equities/utils/equity-research-detail.service';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { DEFAULT_APPLICATION_PREFERENCES } from '../../settings/model/application-preferences.models';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { DashboardComponent } from './dashboard.component';

describe('DashboardComponent', () => {
  let addPortfolioHoldings: ReturnType<typeof vi.fn>;
  let previewPortfolioThesisRecommendations: ReturnType<typeof vi.fn>;
  let addPortfolioThesisRecommendations: ReturnType<typeof vi.fn>;
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });
  const settingsStorage = {
    getPreferences: vi.fn(),
    preferenceChanges: signal(null),
    savePreferences: vi.fn()
  };
  const intelligenceApi = {
    credentialStatus: vi.fn(),
    saveCredential: vi.fn(),
    portfolioThesis: vi.fn(),
    removeCredential: vi.fn()
  };
  const brokersApi = {
    saveConfiguration: vi.fn()
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    addPortfolioHoldings = vi.fn().mockResolvedValue({
      items: [],
      result: { added: 1, skipped: 0 }
    });
    previewPortfolioThesisRecommendations = vi.fn().mockResolvedValue([]);
    addPortfolioThesisRecommendations = vi.fn().mockResolvedValue({
      items: [],
      result: { added: 0, skipped: 0 },
      suggestions: []
    });
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      aiProviderProfiles: []
    });
    brokersApi.saveConfiguration.mockReturnValue(of({
      broker: 'UPSTOX',
      configurationSaved: true,
      credentialStorageAvailable: true
    }));
    await TestBed.configureTestingModule({
      imports: [DashboardComponent],
      providers: [
        provideRouter([]),
        provideStore({
          brokers: brokersReducer,
          portfolio: portfolioReducer,
          equityScanner: equityScannerReducer
        }),
        provideEffects([]),
        {
          provide: ResearchWorkspaceService,
          useValue: {
            addPortfolioHoldings,
            previewPortfolioThesisRecommendations,
            addPortfolioThesisRecommendations
          }
        },
        { provide: AUTHENTICATION, useValue: { state: authenticationState } },
        { provide: SettingsStorageService, useValue: settingsStorage },
        { provide: BrokersApiService, useValue: brokersApi },
        { provide: IntelligenceApiService, useValue: intelligenceApi }
      ]
    }).compileComponents();
  });

  function holding(symbol: string, quantity = 1): CalculatedHolding {
    return {
      symbol,
      assetType: 'Equity',
      quantity,
      averageCost: 100,
      marketPrice: 110,
      marketValue: quantity * 110,
      profitLoss: quantity * 10,
      returnPercentage: 10,
      allocationPercentage: quantity
    };
  }

  function loadHoldings(holdings: CalculatedHolding[]): void {
    TestBed.inject(Store).dispatch(calculatePortfolioSuccess({
      portfolio: {
        grossExposure: holdings.reduce((sum, item) => sum + item.marketValue, 0),
        netMarketValue: holdings.reduce((sum, item) => sum + item.marketValue, 0),
        investedValue: holdings.reduce((sum, item) => sum + item.averageCost * item.quantity, 0),
        profitLoss: holdings.reduce((sum, item) => sum + item.profitLoss, 0),
        returnPercentage: 10,
        holdings
      }
    }));
  }

  function syntheticBroker(
    connectionStatus: BrokerDescriptor['connectionStatus'] = 'CONNECTED'
  ): BrokerDescriptor {
    return {
      id: 'UPSTOX',
      displayName: 'Upstox',
      authMethod: 'UPSTOX_OAUTH2',
      capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
      connectionStatus,
      connectionMessage: 'Synthetic broker status.',
      configurationSaved: true,
      credentialStorageAvailable: true,
      authorizationAvailable: true
    };
  }

  function loadSyntheticBroker(
    connectionStatus: BrokerDescriptor['connectionStatus'] = 'CONNECTED'
  ): void {
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [syntheticBroker(connectionStatus)]
    }));
  }

  function publishedRowForListing(
    listing: PublishedEquityScannerListing
  ): PublishedEquityScannerRow {
    const isin = `INE${listing.ticker.padEnd(7, '0').slice(0, 7)}1`;
    return {
      ...listing,
      price: 123,
      dailyChangePct: 0.5,
      oneMonthChangePct: 2,
      threeMonthChangePct: 4,
      relativeVolume: 1.2,
      rsi14: 55,
      positiveChecks: 12,
      signalScore: 75,
      recommendation: 'BUY',
      horizon: '3–12M',
      fundGrade: 'A',
      piotroskiF: 7,
      gateReason: 'All Gates Passed',
      stage2Passed: true,
      isLocked: false,
      historyBars: 120,
      updatedAt: '2026-12-20T10:00:00+05:30',
      instrument: {
        name: `${listing.ticker} Limited`,
        ticker: listing.ticker,
        exchange: listing.exchange,
        isin,
        instrument_key: listing.instrumentKey
      },
      quote: { last_price: 123 },
      features: { sma_20: 120 },
      fundamentals: { roe: 15 },
      decision: {
        passed: true,
        score: 75,
        reject_reasons: [],
        investment_classification: { investment_tag: 'SHORT' }
      },
      enrichment: {},
      macro: {},
      macroFetchedAt: null
    };
  }

  it('renders disconnected broker credential fields and keeps authorization disabled until configuration and consent exist', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'UPSTOX',
        displayName: 'Upstox',
        authMethod: 'UPSTOX_OAUTH2',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'DISCONNECTED',
        connectionMessage: 'No broker credentials are stored.',
        configurationSaved: false,
        credentialStorageAvailable: true,
        authorizationAvailable: true
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const brokerSelect = page.querySelector('select') as HTMLSelectElement;
    expect(brokerSelect.value).toBe('UPSTOX');
    expect(page.textContent).not.toContain('Connect a broker to view your portfolio.');
    expect(page.textContent).toContain('Configure broker credentials to connect.');
    expect(page.textContent).toContain('Not configured');
    expect(page.querySelector('.portfolio-guidance')).toBeNull();
    expect(page.querySelector('details.credential-security-help')?.hasAttribute('open'))
      .toBe(false);
    expect(page.querySelectorAll('.broker-credential-field')).toHaveLength(2);
    expect(page.querySelector('input#portfolio-upstox-api_key')?.getAttribute('type')).toBe('password');
    expect(page.querySelector('input#portfolio-upstox-api_secret')?.getAttribute('type')).toBe('password');
    expect(fixture.componentInstance.brokerStorageConsent()).toBe(true);
    expect(page.textContent).toContain('Encrypted local credential storage is available.');
    expect(page.querySelector('a[href="https://upstox.com/developer/api-documentation/authentication/"]'))
      .not.toBeNull();

    const connectButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Connect with Upstox'));
    expect(connectButton?.disabled).toBe(true);
    expect(connectButton?.textContent?.trim()).toBe('Connect with Upstox');
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Not configured');
    expect(page.querySelector('main.dashboard')?.getAttribute('data-presentation-state')).toBe('disconnected');
    expect(page.querySelector('.metric-grid')).toBeNull();
    expect(page.querySelector('.holdings-tabs')).toBeNull();
  });

  it('renders Angel One credential fields but keeps unsupported credential sign-in disabled', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'ANGEL_ONE',
        displayName: 'Angel One',
        authMethod: 'ANGEL_ONE_CREDENTIAL_TOTP',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'NOT_CONFIGURED',
        connectionMessage: 'Angel One is not configured.',
        configurationSaved: false,
        credentialStorageAvailable: true,
        authorizationAvailable: false
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.textContent).toContain('Angel One sign-in is not supported.');
    expect(page.textContent).toContain('Not configured');
    expect(page.textContent).toContain(
      'Angel One sign-in is not supported.'
    );
    expect(page.querySelectorAll('.broker-credential-field')).toHaveLength(4);
    expect(page.querySelector('#portfolio-angel_one-client_id')?.getAttribute('type')).toBe('text');
    expect(page.querySelector('#portfolio-angel_one-password')?.getAttribute('type')).toBe('password');
    expect(page.querySelector('#portfolio-angel_one-totp_secret')?.getAttribute('type')).toBe('password');
    expect(page.querySelector('a[href="https://smartapi.angelone.in/"]')).not.toBeNull();

    const connectButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Connect with Angel One'));
    expect(connectButton).toBeUndefined();
    expect(page.querySelector('.credential-status a[href="/settings"]')?.textContent)
      .toBe('Configure');

    store.dispatch(loadBrokersSuccess({
      brokers: [{
        id: 'ANGEL_ONE',
        displayName: 'Angel One',
        authMethod: 'ANGEL_ONE_CREDENTIAL_TOTP',
        capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
        connectionStatus: 'DISCONNECTED',
        connectionMessage: 'Angel One is configured.',
        configurationSaved: true,
        credentialStorageAvailable: true,
        authorizationAvailable: false
      }]
    }));
    fixture.detectChanges();

    expect(page.querySelector('.broker-credential-setup')).toBeNull();
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Sign-in unavailable');
    expect(page.querySelector('.credential-status')?.textContent)
      .toContain('Angel One sign-in is not supported.');
    expect(page.querySelector('.broker-connect-button')).toBeNull();
  });

  it('renders the existing Zerodha and Dhan inline credential forms', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    const configurations: Array<Pick<
      BrokerDescriptor,
      'id' | 'displayName' | 'authMethod'
    > & { fieldCount: number }> = [
      {
        id: 'ZERODHA',
        displayName: 'Zerodha',
        authMethod: 'ZERODHA_REQUEST_TOKEN',
        fieldCount: 2
      },
      {
        id: 'DHAN',
        displayName: 'Dhan',
        authMethod: 'DHAN_CONSENT',
        fieldCount: 3
      }
    ];

    for (const configuration of configurations) {
      store.dispatch(loadBrokersSuccess({
        brokers: [{
          ...syntheticBroker('NOT_CONFIGURED'),
          id: configuration.id,
          displayName: configuration.displayName,
          authMethod: configuration.authMethod,
          configurationSaved: false
        }]
      }));
      fixture.detectChanges();

      const page = fixture.nativeElement as HTMLElement;
      expect(page.querySelectorAll('.broker-credential-field'))
        .toHaveLength(configuration.fieldCount);
      expect(page.querySelector('h2')?.textContent)
        .toContain(`Configure ${configuration.displayName}`);
      expect(page.querySelector('.broker-connect-button')?.hasAttribute('disabled'))
        .toBe(true);
    }
  });

  it('reuses saved credentials for an expired broker without rendering inline fields', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('EXPIRED'),
        configurationSaved: true,
        authorizationAvailable: true
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.broker-credential-setup')).toBeNull();
    expect(page.querySelector('.connection-status')?.textContent).toContain('Expired');
    const reconnectButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Reconnect with Upstox'));
    expect(reconnectButton).toBeDefined();
    expect((reconnectButton as HTMLButtonElement).disabled).toBe(false);
  });

  it('distinguishes saved OAuth credentials from an unavailable callback for supported brokers', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    const callbackCases: Array<Pick<
      BrokerDescriptor,
      'id' | 'displayName' | 'authMethod'
    >> = [
      { id: 'UPSTOX', displayName: 'Upstox', authMethod: 'UPSTOX_OAUTH2' },
      { id: 'ZERODHA', displayName: 'Zerodha', authMethod: 'ZERODHA_REQUEST_TOKEN' },
      { id: 'DHAN', displayName: 'Dhan', authMethod: 'DHAN_CONSENT' }
    ];

    for (const brokerCase of callbackCases) {
      store.dispatch(loadBrokersSuccess({
        brokers: [{
          ...syntheticBroker('NOT_CONFIGURED'),
          ...brokerCase,
          connectionMessage: 'Broker app credentials or callback configuration are not configured.',
          authorizationAvailable: false
        }]
      }));
      fixture.detectChanges();

      const page = fixture.nativeElement as HTMLElement;
      expect(page.querySelector('.connection-status')?.textContent)
        .toContain('Callback unavailable');
      expect(page.querySelector('.credential-status')?.textContent)
        .toContain('Broker sign-in is unavailable. Check User Settings.');
      expect(page.textContent)
        .not.toContain('Broker app credentials or callback configuration are not configured');
      expect(page.querySelector('.broker-credential-setup')).toBeNull();
      expect(page.querySelector('button.broker-connect-button')).toBeNull();
      expect(page.textContent)
        .not.toContain('backend OAuth callback');
    }
  });

  it('shows authorization required and enables Connect only for complete backend configuration', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [syntheticBroker('DISCONNECTED')]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Authorization required');
    expect(page.querySelector('.credential-status')?.textContent)
      .toContain('Authorization required. Connect to continue.');
    expect(page.querySelector('.broker-credential-setup')).toBeNull();
    expect(page.querySelector('button.broker-connect-button')?.hasAttribute('disabled'))
      .toBe(false);
  });

  it('does not claim configuration is missing when the backend cannot verify vault availability', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('NOT_CONFIGURED'),
        configurationSaved: false,
        credentialStorageAvailable: false,
        authorizationAvailable: false
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Configuration unavailable');
    expect(page.querySelector('.credential-status')?.textContent)
      .toContain('Broker setup is unavailable. Check User Settings.');
    expect(page.querySelector('.credential-status')?.textContent)
      .not.toContain('No broker credentials are saved');
    expect(page.querySelector('button.broker-connect-button')).toBeNull();
  });

  it('allows a verified retry after connection failure but prevents duplicate Connect while connecting', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [syntheticBroker('ERROR')]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Connection failed');
    expect(page.querySelector('button.broker-connect-button')?.textContent)
      .toContain('Reconnect with Upstox');
    expect(page.querySelector('button.broker-connect-button')?.hasAttribute('disabled'))
      .toBe(false);

    store.dispatch(loadBrokersSuccess({
      brokers: [syntheticBroker('CONNECTING')]
    }));
    fixture.detectChanges();
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Connecting');
    expect(page.querySelector('button.broker-connect-button')?.hasAttribute('disabled'))
      .toBe(true);

    store.dispatch(loadBrokersSuccess({
      brokers: [syntheticBroker('LOADING')]
    }));
    fixture.detectChanges();
    expect(page.querySelector('.connection-status')?.textContent)
      .toContain('Checking connection');
    expect(page.querySelector('button.broker-connect-button')?.hasAttribute('disabled'))
      .toBe(true);
  });

  it('sends inline credentials only to the secure API after verifying saved consent', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: false,
        authorizationAvailable: true
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const syntheticCredentials = {
      api_key: 'SYNTHETIC-UPSTOX-KEY',
      api_secret: 'SYNTHETIC-UPSTOX-SECRET'
    };
    for (const [field, value] of Object.entries(syntheticCredentials)) {
      const input = page.querySelector(
        `#portfolio-upstox-${field}`
      ) as HTMLInputElement;
      input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    fixture.detectChanges();

    const form = page.querySelector('.broker-credential-setup form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await fixture.whenStable();
    fixture.detectChanges();

    expect(brokersApi.saveConfiguration).toHaveBeenCalledOnce();
    expect(brokersApi.saveConfiguration).toHaveBeenCalledWith(
      'UPSTOX',
      syntheticCredentials,
      true
    );
    expect((page.querySelector('#portfolio-upstox-api_key') as HTMLInputElement).value)
      .toBe('');
    expect((page.querySelector('#portfolio-upstox-api_secret') as HTMLInputElement).value)
      .toBe('');
    expect(page.textContent).toContain(
      'Upstox credentials were saved to the encrypted local vault.'
    );
    expect(localStorage.getItem('SYNTHETIC-UPSTOX-KEY')).toBeNull();
    expect(sessionStorage.getItem('SYNTHETIC-UPSTOX-SECRET')).toBeNull();
  });

  it('surfaces vault save failures without echoing credential values', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    brokersApi.saveConfiguration.mockReturnValue(
      throwError(() => new Error('Synthetic vault failure'))
    );
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: false
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    for (const [field, value] of Object.entries({
      api_key: 'SYNTHETIC-FAILURE-KEY',
      api_secret: 'SYNTHETIC-FAILURE-SECRET'
    })) {
      const input = page.querySelector(
        `#portfolio-upstox-${field}`
      ) as HTMLInputElement;
      input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    fixture.detectChanges();
    (page.querySelector('.broker-credential-setup form') as HTMLFormElement)
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await fixture.whenStable();
    fixture.detectChanges();

    expect(page.textContent).toContain(
      'Broker credentials could not be saved to the encrypted vault.'
    );
    expect(page.textContent).not.toContain('SYNTHETIC-FAILURE-KEY');
    expect(page.textContent).not.toContain('SYNTHETIC-FAILURE-SECRET');
    expect(page.textContent).not.toContain('Synthetic vault failure');
  });

  it('does not send credentials when explicit consent is missing', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: false,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: false
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    for (const field of ['api_key', 'api_secret']) {
      const input = page.querySelector(
        `#portfolio-upstox-${field}`
      ) as HTMLInputElement;
      input.value = `SYNTHETIC-${field}`;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    fixture.detectChanges();
    const saveButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Save in encrypted vault'));
    expect(saveButton?.disabled).toBe(true);

    (page.querySelector('.broker-credential-setup form') as HTMLFormElement)
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    fixture.detectChanges();

    expect(brokersApi.saveConfiguration).not.toHaveBeenCalled();
    expect(page.textContent).toContain('Grant and save explicit broker credential-storage consent');
  });

  it('rejects blank, control-character, and overlong inline broker credentials', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: false
      }]
    }));

    const form = fixture.componentInstance.brokerCredentialForms.UPSTOX;
    form.controls['api_key'].setValue('SYNTHETIC-KEY');
    form.controls['api_secret'].setValue('SYNTHETIC-SECRET');
    expect(form.valid).toBe(true);

    form.controls['api_key'].setValue('   ');
    expect(form.controls['api_key'].valid).toBe(false);
    form.controls['api_key'].setValue('SYNTHETIC\u0000KEY');
    expect(form.controls['api_key'].valid).toBe(false);
    form.controls['api_key'].setValue('x'.repeat(16_385));
    expect(form.controls['api_key'].valid).toBe(false);
    expect(brokersApi.saveConfiguration).not.toHaveBeenCalled();
  });

  it('clears unsaved credential fields when the authenticated storage scope changes', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: false
      }]
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const input = page.querySelector(
      '#portfolio-upstox-api_key'
    ) as HTMLInputElement;
    input.value = 'SYNTHETIC-SCOPE-CHANGE-KEY';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();

    authenticationState.set({
      authenticated: true,
      displayName: 'Shared user',
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'synthetic-account' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(input.value).toBe('');
    expect(brokersApi.saveConfiguration).not.toHaveBeenCalled();
  });

  it('starts the existing OAuth action from Portfolio only with stored consent', async () => {
    settingsStorage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      aiProviderProfiles: []
    });
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: true,
        authorizationAvailable: true
      }]
    }));
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    const button = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button')
    ).find(candidate => candidate.textContent?.includes('Connect with Upstox')) as HTMLButtonElement;
    expect(button.disabled).toBe(false);
    button.click();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));

    expect(TestBed.inject(Store).selectSignal(selectBrokersLoading)()).toBe(true);
  });

  it('does not expose broker authorization when consent has not been granted', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    TestBed.inject(Store).dispatch(loadBrokersSuccess({
      brokers: [{
        ...syntheticBroker('DISCONNECTED'),
        configurationSaved: true,
        authorizationAvailable: true
      }]
    }));
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    const button = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button')
    ).find(candidate => candidate.textContent?.includes('Connect with Upstox'));
    expect(button?.disabled).toBe(true);
    expect(fixture.nativeElement.textContent).toContain(
      'Grant broker credential-storage consent in User Settings.'
    );
  });

  it('renders the connected-empty fixture with metrics and manual read-only controls', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('main.dashboard')?.getAttribute('data-presentation-state')).toBe('connected-empty');
    expect(page.querySelector('.connected-broker-name')?.textContent).toBe('Upstox');
    expect(page.querySelector('.connection-status[data-status="connected"]')?.textContent)
      .toContain('Connected');
    expect(page.textContent).not.toContain('Synthetic broker status.');
    expect(page.querySelectorAll('app-metric-card')).toHaveLength(4);
    expect(page.querySelectorAll('.metric-card-icon')).toHaveLength(4);
    expect(Array.from(page.querySelectorAll('.metric-card-help')).map(icon => ({
      text: icon.textContent?.trim(),
      title: icon.getAttribute('title'),
      tabindex: icon.getAttribute('tabindex')
    }))).toEqual([
      {
        text: 'i',
        title: 'Total cost basis across supported asset classes.',
        tabindex: '0'
      },
      {
        text: 'i',
        title: 'Current asset value plus available broker cash.',
        tabindex: '0'
      }
    ]);
    expect(page.textContent.match(/Not synced/g)).toHaveLength(2);
    expect(page.textContent).toContain('No equity holdings were returned by the connected broker.');
    expect(page.querySelector('.oauth-guidance')).toBeNull();
    expect(page.querySelector('#portfolio-broker')).toBeNull();
    expect(page.querySelector('button[aria-label="Disconnect this broker and connect another account"]')?.hasAttribute('disabled')).toBe(false);
    expect(Array.from(page.querySelectorAll('button')).find(button =>
      button.textContent?.includes('Refresh')
    )?.disabled).toBe(false);
    expect(page.querySelector('.broker-status-grid input[role="switch"][disabled]')).toBeNull();
    expect((page.querySelector('.broker-status-grid input[role="switch"]') as HTMLInputElement).checked).toBe(true);
    expect(page.querySelector('button[aria-describedby="broker-auth-guidance"]')).toBeNull();
    const thesisTab = Array.from(page.querySelectorAll<HTMLButtonElement>('[role="tab"]'))
      .find(button => button.textContent?.includes('AI Thesis'))!;
    expect(thesisTab.disabled).toBe(false);
    thesisTab.click();
    fixture.detectChanges();
    expect(page.textContent).toContain('AI Thesis is paused.');
    expect(intelligenceApi.portfolioThesis).not.toHaveBeenCalled();
    expect(page.querySelector('.holdings-table')).toBeNull();
    const fnoTab = Array.from(page.querySelectorAll('[role="tab"]'))
      .find(button => button.textContent?.includes('F&O')) as HTMLButtonElement;
    fnoTab.click();
    fixture.detectChanges();
    expect(page.textContent)
      .toContain('Options and futures are not separately classified by the connected broker yet.');
    expect(fnoTab.textContent).toContain('F&O · 0.0%');
  });

  it('defaults to a connected broker and allows switching between connected brokers', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    store.dispatch(loadBrokersSuccess({
      brokers: [
        {
          ...syntheticBroker('DISCONNECTED'),
          id: 'DHAN',
          displayName: 'Dhan',
          authMethod: 'DHAN_CONSENT'
        },
        syntheticBroker('CONNECTED'),
        {
          ...syntheticBroker('CONNECTED'),
          id: 'ZERODHA',
          displayName: 'Zerodha',
          authMethod: 'ZERODHA_REQUEST_TOKEN'
        }
      ]
    }));
    fixture.detectChanges();

    expect(fixture.componentInstance.selectedBroker()?.id).toBe('UPSTOX');
    const switcher = (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLSelectElement>('[aria-label="Select connected broker"]');
    expect(switcher).not.toBeNull();
    switcher!.value = 'ZERODHA';
    switcher!.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    expect(fixture.componentInstance.selectedBroker()?.id).toBe('ZERODHA');
  });

  it('defaults auto refresh on and dispatches immediately when enabled, then every 60 seconds', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      fixture.detectChanges();

      const page = fixture.nativeElement as HTMLElement;
      const autoRefresh = page.querySelector<HTMLInputElement>(
        '.broker-status-grid input[role="switch"]'
      );
      expect(autoRefresh).not.toBeNull();
      expect(autoRefresh?.checked).toBe(true);

      const store = TestBed.inject(Store);
      store.dispatch(setBrokerAutoRefreshEnabled({ enabled: false }));
      fixture.detectChanges();
      expect(autoRefresh?.checked).toBe(false);
      vi.advanceTimersByTime(60_000);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(false);

      autoRefresh?.click();
      fixture.detectChanges();
      expect(autoRefresh?.checked).toBe(true);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);
      store.dispatch(syncBrokerFailure({
        broker: 'UPSTOX',
        message: 'Synthetic refresh completed.'
      }));
      vi.advanceTimersByTime(59_999);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(false);
      vi.advanceTimersByTime(1);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);
      vi.advanceTimersByTime(60_000);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);
      fixture.destroy();
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not auto-refresh outside NSE market hours unless the user enables it', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T11:00:00Z'));
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      fixture.detectChanges();

      const page = fixture.nativeElement as HTMLElement;
      vi.advanceTimersByTime(60_000);

      expect(TestBed.inject(Store).selectSignal(selectBrokersLoading)()).toBe(false);
      fixture.destroy();
    } finally {
      vi.useRealTimers();
    }
  });

  it('uses the fixed 10-minute 423 cooldown, then returns to the 60-second cadence', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      const store = TestBed.inject(Store);
      const emptySummary = {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      };
      const attemptedAt = new Date().toISOString();
      const nextAutoRefreshAt = new Date(Date.now() + 600_000).toISOString();
      const failedResult: BrokerSyncResponse = {
        broker: 'UPSTOX',
        availableCash: null,
        holdings: emptySummary,
        positions: emptySummary,
        portfolio: emptySummary,
        ...syncMetadataFields(),
        fetchedAt: attemptedAt,
        attemptedAt,
        nextAutoRefreshAt,
        feedDiagnostics: {
          CASH: {
            status: 'ERROR',
            message: 'Broker ledger locked.',
            attemptedAt,
            completedAt: attemptedAt,
            httpStatus: 423,
            retryAt: nextAutoRefreshAt,
            lastSuccessfulAt: null
          }
        },
        syncError: 'Broker ledger locked.'
      };
      store.dispatch(syncBrokerSuccess({ result: failedResult }));

      vi.advanceTimersByTime(9 * 60_000);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(false);
      vi.advanceTimersByTime(60_000);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);

      const recoveredAt = new Date().toISOString();
      store.dispatch(syncBrokerSuccess({
        result: {
          ...failedResult,
          attemptedAt: recoveredAt,
          lastSuccessfulSyncAt: recoveredAt,
          nextAutoRefreshAt: new Date(Date.now() + 60_000).toISOString(),
          feedDiagnostics: {
            CASH: {
              status: 'SUCCESS',
              message: 'Cash refreshed.',
              attemptedAt: recoveredAt,
              completedAt: recoveredAt,
              httpStatus: null,
              retryAt: null,
              lastSuccessfulAt: recoveredAt
            }
          },
          syncError: null
        }
      }));
      vi.advanceTimersByTime(59_999);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(false);
      vi.advanceTimersByTime(1);
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);
      fixture.destroy();
    } finally {
      vi.useRealTimers();
    }
  });

  it('cleans up the existing auto-refresh timer when the Dashboard is destroyed', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-14T05:00:00Z'));
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      fixture.detectChanges();
      const store = TestBed.inject(Store);
      const dispatch = vi.spyOn(store, 'dispatch');

      fixture.destroy();
      vi.advanceTimersByTime(60_000);

      expect(dispatch).not.toHaveBeenCalledWith(
        expect.objectContaining({ type: syncBroker.type })
      );
    } finally {
      vi.useRealTimers();
    }
  });

  it('dispatches a broker sync from the existing Refresh control', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    fixture.detectChanges();

    const refresh = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button')
    ).find(button => button.textContent?.includes('Refresh'));
    refresh?.click();
    fixture.detectChanges();

    expect(TestBed.inject(Store).selectSignal(selectBrokersLoading)()).toBe(true);
  });

  it('shows broker-specific sync diagnostics and only calls data stale when a prior sync exists', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-13T05:00:00Z'));
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      const page = fixture.nativeElement as HTMLElement;
      const result = {
      broker: 'UPSTOX' as const,
      availableCash: null,
      holdings: {
        grossExposure: 0,
        netMarketValue: 0,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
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
        grossExposure: 0,
        netMarketValue: 123.45,
        investedValue: 0,
        profitLoss: 0,
        returnPercentage: 0,
        holdings: []
      },
      ...syncMetadataFields(),
      fetchedAt: '2026-12-13T04:30:00Z'
    };
    const store = TestBed.inject(Store);

    store.dispatch(brokersFailure({ message: 'Broker catalogue unavailable' }));
    fixture.detectChanges();
    expect(page.querySelector('.refresh-diagnostics')).toBeNull();

    store.dispatch(syncBrokerFailure({
      broker: 'UPSTOX',
      message: 'HTTP 503: temporary synchronization failure'
    }));
    fixture.detectChanges();
    expect(page.textContent).toContain('Refresh failed. Reconnect or check technical details.');
    expect(page.querySelector('.refresh-diagnostics')).not.toBeNull();
    expect(page.textContent).toContain('HTTP 503: temporary synchronization failure');
    expect(page.textContent).not.toContain('showing the last successful data');

    store.dispatch(syncBrokerSuccess({ result }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioValueLabel()).toBe('Not synced');
    expect(page.querySelector('.sync-status')?.textContent).toContain(
      '13 Dec 2026, 10:00 IST'
    );
    store.dispatch(syncBrokerFailure({
      broker: 'UPSTOX',
      message: 'HTTP 503: temporary synchronization failure'
    }));
    fixture.detectChanges();
    expect(page.textContent).toContain('Refresh failed. Showing last saved data.');
    expect(fixture.componentInstance.selectedBrokerSync()?.fetchedAt)
      .toBe('2026-12-13T04:30:00Z');
    expect(fixture.componentInstance.autoRefreshStatus()).toBeNull();
    } finally {
      vi.useRealTimers();
    }
  });

  it('adds known cash to gross holdings value and keeps unknown cash unavailable', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    const sampleHolding: CalculatedHolding = {
      symbol: 'SAMPLE',
      assetType: 'Equity',
      quantity: 1,
      averageCost: 771152.04,
      marketPrice: 1033310,
      marketValue: 1033310,
      profitLoss: 262157.96,
      returnPercentage: 34,
      allocationPercentage: 100
    };
    loadHoldings([sampleHolding]);
    const summary: BrokerSyncResponse['portfolio'] = {
      grossExposure: 1033310,
      netMarketValue: 1033310,
      investedValue: 771152.04,
      profitLoss: 262157.96,
      returnPercentage: 34,
      holdings: [sampleHolding]
    };
    const emptySummary: BrokerSyncResponse['portfolio'] = {
      grossExposure: 0,
      netMarketValue: 0,
      investedValue: 0,
      profitLoss: 0,
      returnPercentage: 0,
      holdings: []
    };
    const result: BrokerSyncResponse = {
      broker: 'UPSTOX',
      availableCash: 797.76,
      holdings: summary,
      positions: emptySummary,
      portfolio: summary,
      ...syncMetadataFields(),
      fetchedAt: '2026-12-13T04:30:00Z'
    };
    const store = TestBed.inject(Store);

    store.dispatch(syncBrokerSuccess({ result }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioTotalValue()).toBe(1034107.76);
    expect(fixture.componentInstance.portfolioValueLabel()).toContain('1,034,107.76');
    expect(fixture.componentInstance.portfolioInvestedLabel()).toContain('771,152.04');
    expect(fixture.componentInstance.portfolioCashLabel()).toContain('797.76');
    expect(fixture.componentInstance.portfolioProfitLossLabel()).toContain('262,157.96');
    const page = fixture.nativeElement as HTMLElement;
    const weightHeader = Array.from(page.querySelectorAll('.holdings-table thead th'))
      .find(header => header.textContent?.includes('WEIGHT %'));
    const weightColumnIndex = Array.from(weightHeader?.parentElement?.children ?? [])
      .indexOf(weightHeader as HTMLTableCellElement);
    const firstHoldingRow = page.querySelector('.holdings-table tbody tr');
    expect(firstHoldingRow?.children[weightColumnIndex]?.textContent?.trim())
      .toBe('99.9%');

    store.dispatch(syncBrokerSuccess({
      result: { ...result, availableCash: null }
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioTotalValue()).toBeNull();
    expect(fixture.componentInstance.portfolioValueLabel()).toBe('Not synced');
    expect(fixture.componentInstance.portfolioCashLabel()).toBe('Not synced');

    store.dispatch(syncBrokerSuccess({
      result: {
        ...result,
        availableCash: 797.76,
        cashState: 'STALE',
        staleCash: 797.76
      }
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioCashLabel()).toContain('797.76');
    expect(fixture.componentInstance.portfolioCashLabel()).not.toContain('Stale');
    expect(fixture.componentInstance.portfolioValueLabel()).toContain('1,034,107.76');
    expect(fixture.componentInstance.portfolioValueLabel()).not.toContain('(stale)');
    expect(fixture.componentInstance.portfolioMetricStatus()).toBe('Stale');
    expect(fixture.componentInstance.portfolioTotalValue()).toBe(1034107.76);
    expect((fixture.nativeElement as HTMLElement)
      .querySelectorAll('.metric-card-status[data-status="stale"]')).toHaveLength(2);

    store.dispatch(syncBrokerSuccess({
      result: {
        ...result,
        availableCash: 797.76,
        cashState: 'VERIFIED',
        staleCash: null,
        syncError: null
      }
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioCashLabel()).not.toContain('Stale');
    expect(fixture.componentInstance.portfolioValueLabel()).not.toContain('(stale)');
    expect(fixture.componentInstance.portfolioMetricStatus()).toBeNull();

    loadHoldings([]);
    store.dispatch(syncBrokerSuccess({
      result: { ...result, availableCash: 797.76, portfolio: emptySummary, holdings: emptySummary }
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioValueLabel()).toContain('797.76');

    store.dispatch(syncBrokerSuccess({
      result: { ...result, availableCash: 0, portfolio: emptySummary, holdings: emptySummary }
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioValueLabel()).toContain('0.00');
  });

  it('left-aligns Portfolio equity headings, filters, and values to shared column widths', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      symbol: 'SAMPLE',
      exchange: 'NSE',
      assetType: 'Equity',
      quantity: 1,
      averageCost: 100,
      marketPrice: 110,
      marketValue: 110,
      profitLoss: 10,
      returnPercentage: 10,
      allocationPercentage: 100,
      fno: true,
    }]);
    fixture.detectChanges();

    const table = fixture.nativeElement.querySelector(
      'app-gghp-data-table .holdings-table',
    ) as HTMLTableElement;
    const headers = table.tHead?.rows[0];
    const filterRow = table.tHead?.rows[1];
    const dataRow = table.tBodies[0]?.rows[0];
    const widths = Array.from(
      table.querySelectorAll('colgroup col'),
    ) as HTMLTableColElement[];
    const expectedColumns = [
      'TICKER',
      'ACTION',
      'GATE WHY',
      'WEIGHT %',
      'P&L',
      'RETURN %',
      '1D %',
      'HISTORY',
      'TECH SCORE',
      'AI THESIS',
    ] as const;
    const expectedWidths: Record<(typeof expectedColumns)[number], string> = {
      TICKER: '12rem',
      ACTION: '8.5rem',
      'GATE WHY': '12rem',
      'WEIGHT %': '6rem',
      'P&L': '8rem',
      'RETURN %': '7rem',
      '1D %': '6rem',
      HISTORY: '4.5rem',
      'TECH SCORE': '7.5rem',
      'AI THESIS': '8rem',
    };

    expect(widths[0].style.width).toBe('2.5rem');
    expect(widths[1].style.width).toBe('2.5rem');
    for (const column of expectedColumns) {
      const index = Array.from(headers?.cells ?? []).findIndex((cell) =>
        cell.textContent?.trim().startsWith(column),
      );
      expect(index).toBeGreaterThanOrEqual(2);
      expect(widths[index].style.width).toBe(expectedWidths[column]);
      expect(headers?.cells[index].classList.contains('column-align-left')).toBe(true);
      expect(filterRow?.cells[index].classList.contains('column-align-left')).toBe(true);
      expect(dataRow?.cells[index].classList.contains('column-align-left')).toBe(true);
      expect(headers?.cells[index].style.width).toBe('');
      expect(filterRow?.cells[index].style.width).toBe('');
      expect(dataRow?.cells[index].style.width).toBe('');
    }

    for (const column of [
      { label: 'GATE WHY', minWidth: '8rem' },
      { label: 'AI THESIS', minWidth: '8rem' },
    ]) {
      const index = Array.from(headers?.cells ?? []).findIndex((cell) =>
        cell.textContent?.trim().startsWith(column.label),
      );
      expect(widths[index].style.minWidth).toBe(column.minWidth);
    }

    const tickerIndex = Array.from(headers?.cells ?? []).findIndex((cell) =>
      cell.textContent?.trim().startsWith('TICKER'),
    );
    expect(dataRow?.cells[tickerIndex].querySelectorAll('.data-table-badge')).toHaveLength(2);
    expect(dataRow?.cells[0].querySelector('.expansion-toggle')).not.toBeNull();
    expect(dataRow?.cells[1].querySelector('input[type="checkbox"]')).not.toBeNull();
    fixture.destroy();
  });

  it('omits redundant connected configuration messaging and pending-sync filler', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    fixture.componentInstance.brokerCallbackStatus.set('connected');
    fixture.componentInstance.brokerCallbackMessage.set(
      'Broker authorization completed. Checking the current connection status with the backend.'
    );
    fixture.detectChanges();
    expect(page.querySelector('.broker-connection-message')).toBeNull();
    expect(page.querySelector('.connected-account-context .credential-status')).toBeNull();
    expect(page.textContent).not.toContain('Configuration saved in the encrypted local vault');
    expect(page.textContent).not.toContain('Broker data sync pending');
    expect(page.textContent).not.toContain('Broker authorization completed.');

    fixture.componentInstance.brokerCallbackStatus.set('error');
    fixture.componentInstance.brokerCallbackMessage.set(
      'Broker authorization did not complete. Review the backend status and diagnostics below.'
    );
    fixture.detectChanges();
    expect(page.textContent).toContain('Broker authorization did not complete.');
  });

  it('does not present a failed equity refresh as a successful empty portfolio', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([]);
    const emptySummary: BrokerSyncResponse['holdings'] = {
      grossExposure: 0,
      netMarketValue: 0,
      investedValue: 0,
      profitLoss: 0,
      returnPercentage: 0,
      holdings: []
    };
    const message = 'Upstox holdings request failed with HTTP 400.';
    const result: BrokerSyncResponse = {
      broker: 'UPSTOX',
      availableCash: null,
      holdings: emptySummary,
      positions: emptySummary,
      mutualFunds: emptySummary,
      portfolio: emptySummary,
      fetchedAt: '2026-12-13T04:30:00Z',
      accountIdentity: null,
      attemptedAt: '2026-12-13T04:30:00Z',
      lastSuccessfulSyncAt: null,
      nextAutoRefreshAt: '2026-12-13T04:31:00Z',
      feedDiagnostics: {
        EQUITY: {
          status: 'ERROR',
          message,
          attemptedAt: '2026-12-13T04:30:00Z',
          completedAt: '2026-12-13T04:30:00Z',
          httpStatus: 400,
          retryAt: null,
          lastSuccessfulAt: null
        }
      },
      syncError: message
    };
    TestBed.inject(Store).dispatch(syncBrokerSuccess({ result }));
    fixture.detectChanges();

    expect(fixture.componentInstance.emptyHoldingsMessage())
      .toBe('Equity holdings could not be refreshed; check Refresh diagnostics.');
    expect((fixture.nativeElement as HTMLElement).textContent)
      .not.toContain('No equity holdings were returned by the connected broker.');
    expect((fixture.nativeElement as HTMLElement).textContent)
      .toContain('Refresh failed. Reconnect or check technical details.');
  });

  it('shows the fixed 423 pause and nightly settlement messages without exponential backoff', () => {
    vi.useFakeTimers();
    try {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      const store = TestBed.inject(Store);
      const initialRateLimitedResult: BrokerSyncResponse = {
        broker: 'UPSTOX',
        availableCash: null,
        holdings: {
          grossExposure: 0,
          netMarketValue: 0,
          investedValue: 0,
          profitLoss: 0,
          returnPercentage: 0,
          holdings: []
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
          grossExposure: 0,
          netMarketValue: 0,
          investedValue: 0,
          profitLoss: 0,
          returnPercentage: 0,
          holdings: []
        },
        ...syncMetadataFields(),
        fetchedAt: '2026-12-14T05:00:00Z',
        nextAutoRefreshAt: '2026-12-14T05:10:00Z',
        feedDiagnostics: {
          CASH: {
            status: 'ERROR',
            message: 'Broker ledger locked.',
            attemptedAt: '2026-12-14T05:00:00Z',
            completedAt: '2026-12-14T05:00:00Z',
            httpStatus: 423,
            retryAt: '2026-12-14T05:10:00Z',
            lastSuccessfulAt: null
          }
        },
        syncError: 'Broker ledger locked.'
      };
      store.dispatch(syncBrokerSuccess({ result: initialRateLimitedResult }));
      vi.setSystemTime(new Date('2026-12-14T05:01:00Z'));
      expect(fixture.componentInstance.autoRefreshStatus()).toBe(
        'Broker ledger locked (HTTP 423) — auto-refresh paused for 10m'
      );

      fixture.componentInstance.refreshBroker();
      expect(store.selectSignal(selectBrokersLoading)()).toBe(true);
      expect(fixture.componentInstance.autoRefreshStatus()).toBeNull();
      store.dispatch(syncBrokerSuccess({ result: initialRateLimitedResult }));

      store.dispatch(syncBrokerSuccess({
        result: {
          ...store.selectSignal(selectBrokerSyncResults)().UPSTOX!,
          attemptedAt: '2026-12-14T19:30:00Z',
          nextAutoRefreshAt: '2026-12-14T20:00:00Z',
          feedDiagnostics: {
            CASH: {
              status: 'ERROR',
              message: 'Broker ledger locked.',
              attemptedAt: '2026-12-14T19:30:00Z',
              completedAt: '2026-12-14T19:30:00Z',
              httpStatus: 423,
              retryAt: '2026-12-14T20:00:00Z',
              lastSuccessfulAt: null
            }
          }
        }
      }));
      vi.setSystemTime(new Date('2026-12-14T19:45:00Z'));
      expect(fixture.componentInstance.autoRefreshStatus()).toBe(
        'Broker ledger locked (HTTP 423) — auto-refresh paused until 01:30 IST'
      );

      store.dispatch(syncBrokerSuccess({
        result: {
          ...store.selectSignal(selectBrokerSyncResults)().UPSTOX!,
          nextAutoRefreshAt: '2026-12-14T19:40:00Z',
          feedDiagnostics: {}
        }
      }));
      expect(fixture.componentInstance.autoRefreshStatus()).toBe(
        'Broker auto-refresh paused during nightly settlement (23:55–01:30 IST)'
      );
      fixture.destroy();
    } finally {
      vi.useRealTimers();
    }
  });

  it('shows a paused AI Thesis tab without making AI requests', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{ ...holding('SYNTH-TRADE'), assetType: 'Trading' }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const tabs = Array.from(page.querySelectorAll<HTMLButtonElement>('[role="tab"]'));
    const thesisTab = tabs.find(button => button.textContent?.includes('AI Thesis'))!;
    expect(page.querySelector('.holdings-panel')?.textContent)
      .not.toContain('AI Thesis is paused.');
    tabs[0].dispatchEvent(new KeyboardEvent('keydown', {
      key: 'End',
      bubbles: true
    }));
    fixture.detectChanges();

    expect(tabs.at(-1)).toBe(document.activeElement);
    expect(thesisTab.getAttribute('aria-selected')).toBe('true');
    expect(fixture.componentInstance.selectedHoldingsTab()).toBe('AI Thesis');
    expect(page.querySelector('.holdings-panel')?.textContent)
      .toContain('AI Thesis is paused.');
    expect(intelligenceApi.credentialStatus).not.toHaveBeenCalled();
    expect(intelligenceApi.portfolioThesis).not.toHaveBeenCalled();
  });

  it('shows server-calculated metrics and preserves table data across tabs', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    loadSyntheticBroker();
    store.dispatch(calculatePortfolioSuccess({
      portfolio: {
        grossExposure: 1000,
        netMarketValue: 1000,
        investedValue: 900,
        profitLoss: 100,
        returnPercentage: 11.11,
        holdings: [
          {
            symbol: 'ABC',
            assetType: 'Equity',
            quantity: 5,
            averageCost: 100,
            marketPrice: 120,
            marketValue: 600,
            profitLoss: 100,
            returnPercentage: 20,
            allocationPercentage: 60
          },
          {
            symbol: 'FUND-A',
            assetType: 'Mutual fund',
            quantity: 4,
            averageCost: 75,
            marketPrice: 100,
            marketValue: 400,
            profitLoss: 100,
            returnPercentage: 33.33,
            allocationPercentage: 40
          }
        ]
      }
    }));
    const emptySummary: BrokerSyncResponse['mutualFunds'] = {
      grossExposure: 0,
      netMarketValue: 0,
      investedValue: 0,
      profitLoss: 0,
      returnPercentage: 0,
      holdings: []
    };
    store.dispatch(syncBrokerSuccess({
      result: {
        ...syncMetadataFields(),
        broker: 'UPSTOX',
        availableCash: null,
        holdings: emptySummary,
        positions: emptySummary,
        mutualFunds: emptySummary,
        portfolio: emptySummary,
        fetchedAt: '2026-12-13T04:30:00Z',
        mutualFundHoldings: Array.from({ length: 12 }, (_, index) => {
          const suffix = String.fromCharCode(65 + index);
          return {
            instrumentKey: `INF200K01T${suffix}`,
            folio: `FOLIO-${suffix}`,
            fund: `FUND-${suffix}`,
            quantity: 4,
            averagePrice: 75,
            lastPrice: 100,
            lastPriceDate: '2026-12-12',
            pnl: 100 + index,
            pledgedQuantity: 0,
            investedValue: 300,
            marketValue: 400,
            returnPercentage: 33.33333333,
            allocationPercentage: 40 / 12
          };
        }),
        feedDiagnostics: {
          MUTUAL_FUNDS: {
            status: 'SUCCESS',
            message: 'Mutual-fund holdings refreshed.',
            attemptedAt: '2026-12-13T04:30:00Z',
            completedAt: '2026-12-13T04:30:00Z',
            httpStatus: null,
            retryAt: null,
            lastSuccessfulAt: '2026-12-13T04:30:00Z'
          }
        }
      }
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const tabs = Array.from(page.querySelectorAll('[role="tab"]'));
    expect(tabs.map(tab => tab.textContent?.trim())).toEqual([
      'Equities · 60.0%',
      'Trading · 0.0%',
      'Mutual Funds · 40.0%',
      'F&O · 0.0%',
      'AI Thesis'
    ]);
    expect(page.textContent).toContain('₹900.00');
    expect(page.textContent).toContain('₹100.00');
    expect(page.textContent).toContain('ABC');

    (tabs[2] as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(page.textContent).toContain('FUND-A');
    expect(page.textContent).not.toContain('ABC');
    const fundTable = page.querySelector<HTMLTableElement>('.gghp-data-table .holdings-table');
    const fundHeaders = Array.from(
      fundTable?.querySelectorAll('thead tr:first-child th') ?? []
    )
      .map(header => (header.textContent?.trim() ?? '').replace(/\s+/g, ' '))
      .filter(Boolean);
    expect(fundHeaders).toEqual([
      'Fund name ▲',
      'Quantity',
      'Average NAV',
      'Latest NAV',
      'Invested value',
      'Market value',
      'P&L',
      'Return %',
      'Allocation %'
    ]);
    expect(fundHeaders.join(' ')).not.toContain('ACTION');
    expect(fundHeaders.join(' ')).not.toContain('TECH');
    const fundRow = fundTable?.querySelector<HTMLTableRowElement>('tbody tr.expandable-row');
    expect(fundRow?.textContent).toContain('FUND-A');
    expect(fundRow?.textContent).toContain('₹100.00');
    expect(page.querySelector('.pagination-range')?.textContent).toContain('of 12');

    page.querySelector<HTMLButtonElement>('button[aria-label="Sort by Fund name"]')?.click();
    fixture.detectChanges();
    expect(fundTable?.querySelector('tbody tr.expandable-row')?.textContent)
      .toContain('FUND-L');

    page.querySelector<HTMLButtonElement>('button[aria-label="Filter Fund name"]')?.click();
    fixture.detectChanges();
    const fundFilter = page.querySelector<HTMLInputElement>('input[aria-label="Filter Fund name"]');
    expect(fundFilter).not.toBeNull();
    fundFilter!.value = 'FUND-K';
    fundFilter!.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    const filteredFundRow = fundTable?.querySelector<HTMLTableRowElement>('tbody tr.expandable-row');
    expect(filteredFundRow?.textContent).toContain('FUND-K');
    expect(page.querySelector('.pagination-range')?.textContent).toContain('of 1');
    filteredFundRow
      ?.querySelector<HTMLButtonElement>('button[aria-label^="Expand details"]')
      ?.click();
    fixture.detectChanges();
    expect(page.textContent).toContain('FOLIO-K');
    expect(page.textContent).toContain('Pledged quantity');
    expect(page.textContent).toContain('2026-12-12');
    expect(page.textContent).toContain('Mutual-fund holdings refreshed.');
    page.querySelector<HTMLButtonElement>('button[aria-label="Clear filters"]')?.click();
    fixture.detectChanges();
    page.querySelector<HTMLButtonElement>('button[aria-label="Next page"]')?.click();
    fixture.detectChanges();
    expect(page.querySelector('.pagination-range')?.textContent).toContain('Showing 11–12 of 12');
    expect(page.querySelector('main.dashboard')?.getAttribute('data-presentation-state')).toBe('connected-holdings');
  });

  it('uses saved portfolio rows when the specialized MF array is missing its records', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    loadSyntheticBroker();
    const emptySummary: BrokerSyncResponse['mutualFunds'] = {
      grossExposure: 0,
      netMarketValue: 0,
      investedValue: 0,
      profitLoss: 0,
      returnPercentage: 0,
      holdings: []
    };
    const mutualFundSummary: BrokerSyncResponse['mutualFunds'] = {
      grossExposure: 110,
      netMarketValue: 110,
      investedValue: 100,
      profitLoss: 10,
      returnPercentage: 10,
      holdings: [{
        symbol: 'SAVED-FUND',
        assetType: 'Mutual fund',
        quantity: 1,
        averageCost: 100,
        marketPrice: 110,
        marketValue: 110,
        profitLoss: 10,
        returnPercentage: 10,
        allocationPercentage: 100
      }]
    };
    store.dispatch(syncBrokerSuccess({
      result: {
        ...syncMetadataFields(),
        broker: 'UPSTOX',
        availableCash: null,
        holdings: emptySummary,
        positions: emptySummary,
        mutualFunds: mutualFundSummary,
        portfolio: mutualFundSummary,
        fetchedAt: '2026-12-13T04:30:00Z',
        mutualFundHoldings: [],
        feedDiagnostics: {
          MUTUAL_FUNDS: {
            status: 'SUCCESS',
            message: 'Mutual-fund holdings refreshed.',
            attemptedAt: '2026-12-13T04:30:00Z',
            completedAt: '2026-12-13T04:30:00Z',
            httpStatus: null,
            retryAt: null,
            lastSuccessfulAt: '2026-12-13T04:30:00Z'
          }
        }
      }
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const mutualFundsTab = Array.from(
      page.querySelectorAll<HTMLButtonElement>('[role="tab"]')
    ).find(tab => tab.textContent?.includes('Mutual Funds'));
    mutualFundsTab?.click();
    fixture.detectChanges();

    expect(page.querySelector('.gghp-data-table .holdings-table tbody tr.expandable-row')
      ?.textContent).toContain('SAVED-FUND');
    expect(page.querySelector('.pagination-range')?.textContent).toContain('of 1');
  });

  it('does not label a successful response without a verified MF array as empty', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    loadSyntheticBroker();
    const emptySummary: BrokerSyncResponse['mutualFunds'] = {
      grossExposure: 0,
      netMarketValue: 0,
      investedValue: 0,
      profitLoss: 0,
      returnPercentage: 0,
      holdings: []
    };
    store.dispatch(syncBrokerSuccess({
      result: {
        ...syncMetadataFields(),
        broker: 'UPSTOX',
        availableCash: null,
        holdings: emptySummary,
        positions: emptySummary,
        portfolio: emptySummary,
        fetchedAt: '2026-12-13T04:30:00Z',
        mutualFundHoldings: undefined,
        feedDiagnostics: {
          MUTUAL_FUNDS: {
            status: 'SUCCESS',
            message: 'Mutual-fund holdings refreshed.',
            attemptedAt: '2026-12-13T04:30:00Z',
            completedAt: '2026-12-13T04:30:00Z',
            httpStatus: null,
            retryAt: null,
            lastSuccessfulAt: '2026-12-13T04:30:00Z'
          }
        }
      }
    }));
    fixture.detectChanges();

    expect(fixture.componentInstance.mutualFundStatusMessage())
      .toBe('Mutual-fund holdings temporarily unavailable.');
  });

  it('renders saved technical indicators and strength in the Trading tab', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('TRADE-A'),
      assetType: 'Trading',
      positiveChecks: 15,
      relativeVolume: 1.45,
      enrichment: {
        relativeVolume: 1.45,
        details: {
          features: {
            rsi_14: 63.256
          }
        }
      }
    }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const tradingTab = Array.from(page.querySelectorAll<HTMLButtonElement>('[role="tab"]'))
      .find(tab => tab.textContent?.includes('Trading'))!;
    tradingTab.click();
    fixture.detectChanges();

    const row = Array.from(page.querySelectorAll<HTMLTableRowElement>('.holdings-table tbody tr'))
      .find(candidate => candidate.textContent?.includes('TRADE-A'));
    expect(row?.textContent).toContain('63.26');
    expect(row?.textContent).toContain('1.45x');
    expect(row?.textContent).toContain('15/22');
    expect(row?.querySelector('.technical-score-meter')).not.toBeNull();
    expect(row?.cells.item(9)?.getAttribute('data-financial-sign')).toBe('positive');
    const rsiHolding = (rsi: number): CalculatedHolding => ({
      ...holding('RSI'),
      assetType: 'Trading',
      enrichment: { details: { features: { rsi_14: rsi } } }
    });
    expect(fixture.componentInstance.financialSign(rsiHolding(75), 'rsi')).toBe('warning');
    expect(fixture.componentInstance.financialSign(rsiHolding(76), 'rsi')).toBe('negative');
    fixture.destroy();
  });

  it('renders GGHP equity columns and filters, sorts, and paginates saved holdings', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings(Array.from({ length: 12 }, (_, index) =>
      holding(`STOCK-${String(index + 1).padStart(2, '0')}`, index + 1)
    ));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.textContent).toContain('TICKER');
    expect(page.textContent).toContain('WEIGHT %');
    expect(page.textContent).toContain('HISTORY');
    expect(page.textContent).toContain('TECH SCORE');
    expect(page.textContent).toContain('GATE WHY');
    expect(page.textContent).toContain('AI THESIS');
    expect(page.querySelectorAll('.holdings-table thead tr:first-child th')).toHaveLength(12);
    expect(page.querySelectorAll('.holdings-table tbody tr')).toHaveLength(10);
    const filterRow = page.querySelector('.holdings-table thead .column-filter-row');
    expect(filterRow).not.toBeNull();
    expect(page.querySelector('.table-toolbar .table-toolbar-actions')).not.toBeNull();
    expect(page.querySelector('button[aria-label="Clear filters"]')).not.toBeNull();

    const filterToggle = page.querySelector('button[aria-label="Add filters"]') as HTMLButtonElement;
    filterToggle.click();
    fixture.detectChanges();
    expect(filterToggle.getAttribute('aria-expanded')).toBe('true');
    expect(page.querySelector('[role="dialog"][aria-label="Choose columns"]')).not.toBeNull();
    (page.querySelector(
      'button[aria-label="Close column chooser"]'
    ) as HTMLButtonElement).click();
    fixture.detectChanges();

    (page.querySelector('button[aria-label="Sort by TICKER"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(page.querySelector('.holdings-table tbody tr')?.textContent).toContain('STOCK-01');
    (page.querySelector('button[aria-label="Next page"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(page.querySelector('.holdings-table tbody tr')?.textContent).toContain('STOCK-11');

    (page.querySelector('.column-filter-trigger[aria-label="Filter TICKER"]') as HTMLButtonElement)
      .click();
    fixture.detectChanges();
    const tickerFilter = page.querySelector('input[aria-label="Filter TICKER"]') as HTMLInputElement;
    tickerFilter.value = 'stock-1';
    tickerFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(page.textContent).toContain('STOCK-10');
    expect(page.textContent).toContain('STOCK-11');
    expect(page.textContent).not.toContain('STOCK-02');
    expect(page.textContent).toContain('Showing 1–3 of 3');

    (page.querySelector('button[aria-label="Clear filters"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect((page.querySelector('input[aria-label="Filter TICKER"]') as HTMLInputElement).value).toBe('');
    expect(page.textContent).toContain('Showing 1–10 of 12');

    const refreshedTickerFilter = page.querySelector('input[aria-label="Filter TICKER"]') as HTMLInputElement;
    refreshedTickerFilter.value = 'no-matching-holding';
    refreshedTickerFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(page.textContent).toContain('No holdings match the current filters.');
    expect(page.querySelector('.table-toolbar button[aria-label="Clear filters"]')).not.toBeNull();
    (page.querySelector('button[aria-label="Clear filters"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(page.textContent).toContain('Showing 1–10 of 12');

  });

  it('keeps every Home Equities column sortable and sorts financial values as numbers', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([
      {
        ...holding('NEGATIVE'),
        allocationPercentage: 2.48,
        profitLoss: -1592.04,
        marketValue: 120,
        action: 'BUY',
        positiveChecks: 5
      },
      {
        ...holding('MIDDLE'),
        allocationPercentage: 5.05,
        profitLoss: 2048,
        marketValue: 450,
        action: 'WATCH',
        positiveChecks: 12
      },
      {
        ...holding('LARGE'),
        allocationPercentage: 50.01,
        profitLoss: 29895,
        marketValue: 900,
        action: 'ADD / STRONG BUY',
        positiveChecks: 20
      }
    ]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    for (const column of fixture.componentInstance.equityTableColumns().filter(
      item => !item.optional && item.sortable !== false
    )) {
      expect(page.querySelector(
        `button[aria-label="Sort by ${column.label}"]`
      )).not.toBeNull();
    }

    const profitLossSort = page.querySelector(
      'button[aria-label="Sort by P&L"]'
    ) as HTMLButtonElement;
    profitLossSort.click();
    fixture.detectChanges();
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['LARGE', 'MIDDLE', 'NEGATIVE']);
    profitLossSort.click();
    fixture.detectChanges();
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['NEGATIVE', 'MIDDLE', 'LARGE']);

    const technicalSort = page.querySelector(
      'button[aria-label="Sort by TECH SCORE"]'
    ) as HTMLButtonElement;
    technicalSort.click();
    fixture.detectChanges();
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['LARGE', 'MIDDLE', 'NEGATIVE']);
    technicalSort.click();
    fixture.detectChanges();
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['NEGATIVE', 'MIDDLE', 'LARGE']);

    const weightSort = page.querySelector(
      'button[aria-label="Sort by WEIGHT %"]'
    ) as HTMLButtonElement;
    weightSort.click();
    fixture.detectChanges();
    weightSort.click();
    fixture.detectChanges();
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['NEGATIVE', 'MIDDLE', 'LARGE']);
  });

  it('uses available action filter choices and signed-change filter predicates', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([
      {
        ...holding('FLAT'),
        action: 'BUY',
        dailyChangePercentage: 0,
        oneMonthChangePercentage: 0,
        positiveChecks: 6
      },
      {
        ...holding('GAINER'),
        action: 'WATCH',
        dailyChangePercentage: 1,
        oneMonthChangePercentage: 12,
        positiveChecks: 20
      },
      {
        ...holding('LOSER'),
        action: 'NOT RATED',
        dailyChangePercentage: -1,
        oneMonthChangePercentage: -2,
        positiveChecks: 12
      }
    ]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    (page.querySelector('.column-filter-trigger[aria-label="Filter ACTION"]') as HTMLButtonElement)
      .click();
    fixture.detectChanges();
    const actionOptions = Array.from(page.querySelectorAll(
      'select[aria-label="Filter ACTION"] option'
    )).map(option => (option as HTMLOptionElement).value);
    expect(actionOptions).toEqual([
      '',
      'BUY',
      'NOT EVALUATED',
      'WATCH'
    ]);
    for (const label of ['1D %', 'TECH SCORE', 'GATE WHY', 'WEIGHT %']) {
      (page.querySelector(
        `.column-filter-trigger[aria-label="Filter ${label}"]`
      ) as HTMLButtonElement).click();
    }
    fixture.detectChanges();
    expect(page.querySelector('select[aria-label="Filter 1D %"]')).not.toBeNull();
    expect(page.querySelector('select[aria-label="Filter TECH SCORE"]')).not.toBeNull();
    expect(page.querySelector('input[aria-label="Filter GATE WHY"]')).not.toBeNull();
    expect(page.querySelector('details:has(summary[aria-label="Filter AI REVIEW"])')).toBeNull();
    expect(page.querySelector('select[aria-label="Comparison for WEIGHT %"]')).not.toBeNull();

    const dayFilter = page.querySelector(
      'select[aria-label="Filter 1D %"]'
    ) as HTMLSelectElement;
    dayFilter.value = 'up';
    dayFilter.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(page.querySelector('.holdings-table tbody')?.textContent).toContain('FLAT');
    expect(page.querySelector('.holdings-table tbody')?.textContent).toContain('GAINER');
    expect(page.querySelector('.holdings-table tbody')?.textContent).not.toContain('LOSER');


    page.querySelector<HTMLButtonElement>('button[aria-label="Clear filters"]')!.click();
    fixture.detectChanges();
    const scoreFilter = page.querySelector(
      'select[aria-label="Filter TECH SCORE"]'
    ) as HTMLSelectElement;
    scoreFilter.value = '75';
    scoreFilter.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(page.querySelector('.holdings-table tbody')?.textContent).toContain('GAINER');
    expect(page.querySelector('.holdings-table tbody')?.textContent).not.toContain('FLAT');
    fixture.destroy();
  });

  it('orders holdings by GGHP action priority and colors numeric P&L and returns by sign', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([
      {
        ...holding('EXIT'),
        action: 'TRIM / EXIT',
        positiveChecks: 20,
        profitLoss: -10,
        returnPercentage: -5,
        dailyChangePercentage: -1,
        oneMonthChangePercentage: 2,
        threeMonthChangePercentage: -3
      },
      {
        ...holding('WATCH'),
        action: 'WATCH',
        positiveChecks: 9,
        profitLoss: 0,
        returnPercentage: 0
      },
      {
        ...holding('BUY-LOW'),
        action: 'BUY',
        positiveChecks: 12,
        profitLoss: 15,
        returnPercentage: 7.5,
        dailyChangePercentage: 1,
        oneMonthChangePercentage: 2,
        threeMonthChangePercentage: 3
      },
      {
        ...holding('BUY-HIGH'),
        action: 'BUY',
        positiveChecks: 18,
        profitLoss: -5,
        returnPercentage: -2,
        dailyChangePercentage: null,
        oneMonthChangePercentage: -1,
        threeMonthChangePercentage: 1
      }
    ]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const actionHeader = page.querySelector('th[aria-sort="descending"]');
    expect(actionHeader?.textContent).toContain('ACTION');
    const rows = Array.from(page.querySelectorAll('.holdings-table tbody tr'));
    expect(rows.map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['BUY-LOW', 'BUY-HIGH', 'WATCH', 'EXIT']);
    expect(Array.from(rows[0].querySelectorAll('[data-financial-sign]'))
      .map(cell => cell.getAttribute('data-financial-sign')))
      .toEqual(['positive', 'positive', 'positive']);
    expect(Array.from(rows[1].querySelectorAll('[data-financial-sign]'))
      .map(cell => cell.getAttribute('data-financial-sign')))
      .toEqual(['negative', 'negative', 'neutral']);
    expect(Array.from(rows[2].querySelectorAll('[data-financial-sign]'))
      .map(cell => cell.getAttribute('data-financial-sign')))
      .toEqual(['neutral', 'neutral', 'neutral']);
  });

  it('uses the Python Home Equities ticker order when action priorities tie', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([
      {
        ...holding('ALPHA'),
        action: 'BUY',
        positiveChecks: 20
      },
      {
        ...holding('ZULU'),
        action: 'BUY',
        positiveChecks: 5
      }
    ]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(Array.from(page.querySelectorAll('.holdings-table tbody tr'))
      .map(row => row.querySelector('.ticker-cell')?.textContent?.trim()))
      .toEqual(['ZULU', 'ALPHA']);
    fixture.destroy();
  });

  it('renders verified Turso-style enrichment and keeps missing fields unavailable', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('ABC'),
      exchange: 'NSE',
      action: 'ADD / STRONG BUY',
      dailyChangePercentage: 1.25,
      oneMonthChangePercentage: 2.5,
      threeMonthChangePercentage: 7.5,
      horizon: '3–12M • 3Y+',
      positiveChecks: 15,
      gateReason: 'All Gates Passed',
      aiReview: '—'
    }, {
      ...holding('NORESEARCH')
    }]);
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.textContent).toContain('ADD / STRONG BUY');
    expect(page.textContent).toContain('15/22');
    expect(page.textContent).toContain('All Gates Passed');
    expect(page.querySelector('.data-table-tag')?.textContent)
      .toContain('All Gates Passed');
    expect(page.textContent).toContain('NOT EVALUATED');
  });

  it('renders an accessible history icon with only available cached periods', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('HISTORY'),
      enrichment: {
        details: {
          features: {
            return_1w_pct: 2.25,
            return_3m_pct: -4.5
          }
        }
      }
    }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const trigger = page.querySelector<HTMLButtonElement>('.history-trigger')!;
    expect(trigger.querySelector('svg')).not.toBeNull();
    expect(trigger.textContent?.trim()).toBe('');
    expect(trigger.getAttribute('aria-label')).toBe('Show historical returns for HISTORY');
    trigger.click();
    fixture.detectChanges();

    const popover = page.querySelector('.history-popover')!;
    expect(popover.textContent).toContain('1W');
    expect(popover.textContent).toContain('+2.25%');
    expect(popover.textContent).toContain('3M');
    expect(popover.textContent).toContain('-4.50%');
    expect(popover.textContent).not.toContain('1M');
    expect(popover.textContent).not.toContain('N/A');
    trigger.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    expect(page.querySelector('.history-popover')).toBeNull();
    fixture.destroy();
  });

  it('renders GGHP action colors, exchange badges, F&O badges, and technical score meters', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('BSE'),
      exchange: 'NSE',
      fno: true,
      action: 'BUY',
      positiveChecks: 14,
      gateReason: 'All Gates Passed'
    }, {
      ...holding('COFORGE'),
      exchange: 'NSE',
      fno: true,
      action: 'TRIM / EXIT',
      positiveChecks: 13,
      gateReason: 'Horizon REJECT'
    }]);
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.exchange-badge')?.textContent).toContain('NSE');
    expect(page.querySelector('.ticker-cell .ticker-content')?.textContent)
      .toContain('NSE');
    expect(page.querySelector('.ticker-content .exchange-badge')).not.toBeNull();
    expect(page.querySelector('.ticker-content .fno-badge')).not.toBeNull();
    expect(page.querySelectorAll('.fno-badge')).toHaveLength(2);
    expect(page.querySelector('[data-action="BUY"]')).not.toBeNull();
    expect(page.querySelector('[data-action="TRIM / EXIT"]')).not.toBeNull();
    expect(page.querySelector('.data-table-signal[data-action="BUY"]')).not.toBeNull();
    expect(page.querySelectorAll('.technical-score-meter')).toHaveLength(2);
    expect(page.querySelectorAll('.technical-score-track')).toHaveLength(2);
    expect(page.querySelectorAll('.technical-score-fill')).toHaveLength(2);
    expect(page.querySelector('.holdings-table-footer')).not.toBeNull();
    expect(page.textContent).toContain('Records per page');
    expect(page.textContent).toContain('Copy page');
    expect(page.textContent).toContain('Download CSV');
  });

  it('formats equity weights and signed P&L like the Python Home Equities table', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('FORMATTED'),
      allocationPercentage: 2.48,
      profitLoss: 2048,
      returnPercentage: 13.75
    }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const cells = Array.from(page.querySelectorAll('.holdings-table tbody tr td'));
    expect(cells.find(cell => cell.textContent?.includes('2.5%'))?.textContent?.trim())
      .toBe('2.5%');
    expect(cells.find(cell => cell.textContent?.includes('₹2,048.00'))?.textContent?.trim())
      .toBe('+₹2,048.00');
    expect(cells.find(cell => cell.textContent?.includes('13.75%'))?.textContent?.trim())
      .toBe('+13.75%');
    fixture.destroy();
  });

  it('renders exchange badges only when the holding contract provides an exchange', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([
      { ...holding('ABC'), exchange: 'NSE' },
      holding('NOEXCHANGE')
    ]);
    fixture.detectChanges();

    const tickerCells = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.holdings-table .ticker-cell')
    );
    const exchangeTickerCell = tickerCells.find(cell => cell.textContent?.includes('ABC'));
    const plainTickerCell = tickerCells.find(cell => cell.textContent?.includes('NOEXCHANGE'));
    expect(exchangeTickerCell?.querySelector('.exchange-badge')?.textContent?.trim()).toBe('NSE');
    expect(plainTickerCell?.querySelector('.exchange-badge')).toBeNull();
  });

  it('shows only My Holding plus unavailable status without a published research row', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([holding('ABC', 5)]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const expand = page.querySelector<HTMLButtonElement>(
      'button[aria-label="Expand details for ABC"]'
    )!;
    expand.click();
    fixture.detectChanges();

    expect(expand.getAttribute('aria-expanded')).toBe('true');
    expect(page.querySelector('[role="region"][aria-label="Details for ABC"]')).not.toBeNull();
    expect(page.querySelector('.holding-decision-summary')).toBeNull();
    expect(page.querySelector<HTMLInputElement>('input[aria-label="Select ABC"]')?.checked)
      .toBe(false);
    const sections = Array.from(
      page.querySelectorAll<HTMLDetailsElement>('.holding-detail-section')
    );
    expect(sections.map(section => section.getAttribute('data-section'))).toEqual(['My Holding']);
    expect(sections.every(section => !section.open)).toBe(true);
    expect(page.querySelector('.holding-detail-section summary')?.textContent?.trim())
      .toBe('My Holding');
    expect(page.textContent).toContain('ACTION');
    expect(page.textContent).toContain('GATE WHY');
    expect(page.textContent).toContain('Published research unavailable');
    expect(page.querySelector('app-equity-research-details')).toBeNull();

    const myHolding = sections[0];
    myHolding.open = true;
    fixture.detectChanges();
    for (const label of [
      'Quantity', 'Average cost', 'Invested value', 'Market value', 'P&L',
      'Return %', 'Portfolio weight'
    ]) {
      expect(myHolding.textContent).toContain(label);
    }
    expect(myHolding.textContent).not.toContain('Last Traded Price');

    page.querySelector<HTMLButtonElement>(
      'button[aria-label="Collapse details for ABC"]'
    )!.click();
    fixture.detectChanges();
    expect(page.querySelector('[role="region"][aria-label="Details for ABC"]')).toBeNull();
    fixture.destroy();
  });

  it('does not use broker enrichment as a substitute for published research details', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('ABC', 5),
      averageCost: 120,
      profitLoss: -50,
      returnPercentage: -8.33,
      allocationPercentage: 2.5,
      enrichment: {
        details: {
          features: { sma_20: 100 },
          fundamentals: { values: { piotroski_f_score: 8 } },
          stage3Enrichment: {
            news_and_consensus: { recent_headlines: [{ title: 'Saved headline' }] }
          }
        }
      }
    }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    page.querySelector<HTMLButtonElement>(
      'button[aria-label="Expand details for ABC"]'
    )!.click();
    fixture.detectChanges();
    const component = fixture.componentInstance;
    expect(component.holdingResearchDetailGroups(component.holdings()[0])).toBeNull();
    expect(page.textContent).toContain('Published research unavailable');
    expect(page.querySelectorAll('.holding-detail-section')).toHaveLength(1);
    expect(page.textContent).not.toContain('SMA 20');
    expect(page.textContent).not.toContain('Piotroski F-Score');
    expect(page.textContent).not.toContain('Saved headline');
    fixture.destroy();
  });



  it('loads one published-row batch and joins research without changing broker holdings', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const store = TestBed.inject(Store);
    const dispatch = vi.spyOn(store, 'dispatch');
    const researchListing: PublishedEquityScannerListing = {
      ticker: 'UJJIVANSFB',
      instrumentKey: 'NSE_EQ|INE551W01018',
      exchange: 'NSE',
      sector: 'Financial Services',
      isFno: true
    };
    const catalog: PublishedEquityScannerCatalog = {
      status: 'AVAILABLE',
      batchId: 'published-batch',
      publishedAt: '2026-12-20T16:10:00+05:30',
      totalSymbols: 1,
      stats: {},
      listings: [researchListing],
      message: null
    };
    loadSyntheticBroker();
    const portfolioSymbols = [
      'GRSE',
      'FORCEMOT',
      'BSE',
      'UJJIVANSFB',
      'SUZLON',
      'SMLMAH',
      'SBC',
      'POLYCAB',
      'COFORGE'
    ];
    loadHoldings(portfolioSymbols.map(symbol => symbol === 'UJJIVANSFB'
      ? {
          ...holding(symbol),
          exchange: 'NSE',
          instrumentKey: 'NSE_EQ:INE551W01018',
          action: 'BUY',
          gateReason: 'Saved portfolio gate',
          positiveChecks: 5
        }
      : holding(symbol)
    ));
    fixture.detectChanges();
    expect(dispatch).toHaveBeenCalledWith(loadPublishedCatalog());

    dispatch.mockClear();
    store.dispatch(loadPublishedCatalogSuccess({ catalog }));
    fixture.detectChanges();
    expect(dispatch).toHaveBeenCalledWith(loadPublishedRows({
      instrumentKeys: ['NSE_EQ|INE551W01018'],
      jevSettings: DEFAULT_JEV_ELIGIBILITY_SETTINGS
    }));

    const researchRow: PublishedEquityScannerRow = {
      ...researchListing,
      price: 51.91,
      dailyChangePct: -0.35,
      oneMonthChangePct: -15.25,
      threeMonthChangePct: -18.85,
      relativeVolume: 0.44,
      rsi14: 38,
      positiveChecks: 5,
      signalScore: null,
      recommendation: 'REJECTED',
      horizon: '3–12M • 3Y+',
      fundGrade: '—',
      piotroskiF: null,
      gateReason: 'Published gate reason',
      stage2Passed: false,
      isLocked: null,
      historyBars: null,
      updatedAt: '2026-12-20T16:10:00+05:30',
      instrument: {
        name: 'UJJIVAN SMALL FINANCE BANK',
        ticker: 'UJJIVANSFB',
        exchange: 'NSE',
        isin: 'INE551W01018',
        instrument_key: 'NSE_EQ|INE551W01018'
      },
      quote: { last_price: 51.91, volume: 125000 },
      features: { sma_20: 52.1, rvol_20: 0.44, adx_14: 14.2 },
      fundamentals: { roe: 16.25 },
      decision: {
        passed: false,
        score: 42,
        reject_reasons: ['Positive checks below minimum'],
        investment_classification: { investment_tag: 'REJECT' }
      },
      enrichment: {
        news_and_consensus: {
          analyst_consensus: 'Hold',
          recent_headlines: [{ title: 'Published company update' }]
        },
        derivatives: { pcr_oi: 0.88 }
      },
      macro: { market_regime: 'Neutral' },
      macroFetchedAt: null
    };
    store.dispatch(loadPublishedRowsSuccess({
      response: {
        status: 'AVAILABLE',
        batchId: catalog.batchId,
        rows: [researchRow],
        message: null
      }
    }));
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelectorAll('.holdings-table tbody tr.expandable-row')).toHaveLength(9);
    for (const symbol of portfolioSymbols) {
      expect(page.textContent).toContain(symbol);
    }
    const holdingRow = Array.from(
      page.querySelectorAll<HTMLElement>('.holdings-table tbody tr.expandable-row')
    ).find(row => row.textContent?.includes('UJJIVANSFB'))!;
    expect(holdingRow.textContent).toContain(researchRow.recommendation);
    expect(holdingRow.textContent).toContain(researchRow.gateReason);
    expect(holdingRow.textContent).not.toContain('Saved portfolio gate');
    expect(holdingRow.textContent).toContain('1.0%');
    expect(holdingRow.textContent).toContain('+₹10.00');
    expect(holdingRow.textContent).toContain('+10.00%');

    holdingRow.querySelector<HTMLButtonElement>(
      'button[aria-label="Expand details for UJJIVANSFB"]'
    )!.click();
    fixture.detectChanges();
    const myHolding = page.querySelector<HTMLDetailsElement>(
      '.holding-detail-section[data-section="My Holding"]'
    )!;
    myHolding.open = true;
    fixture.detectChanges();
    expect(myHolding.textContent).toContain('Quantity');
    expect(myHolding.textContent).toContain('Portfolio weight');
    expect(myHolding.textContent).not.toContain('ISIN');
    expect(Array.from(myHolding.querySelectorAll('dt')).map(label => label.textContent?.trim()))
      .toEqual([
        'Quantity',
        'Average cost',
        'Invested value',
        'Market value',
        'P&L',
        'Return %',
        'Portfolio weight'
      ]);
    expect(page.querySelectorAll('.holding-detail-section')).toHaveLength(1);

    const expectedGroups = TestBed.inject(EquityResearchDetailService)
      .scannerDetailGroups(
        researchRow,
        DEFAULT_JEV_ELIGIBILITY_SETTINGS,
        EQUITY_JEV_RULE_CONTROLS
      );
    const renderedGroups = Array.from(
      page.querySelectorAll<HTMLDetailsElement>(
        'app-equity-research-details .scanner-detail-group'
      )
    );
    expect(renderedGroups.map(group =>
      group.querySelector('.scanner-detail-group-label')?.textContent?.trim()
    )).toEqual(expectedGroups.map(group => group.label));
    for (const [index, renderedGroup] of renderedGroups.entries()) {
      const expectedFields = expectedGroups[index].panels.flatMap(panel => panel.fields);
      const renderedFields = Array.from(renderedGroup.querySelectorAll('dl > div')).map(entry => {
        const label = entry.querySelector('dt')!;
        const info = label.querySelector('.scanner-detail-info');
        const help = info?.getAttribute('title') ?? undefined;
        info?.remove();
        const value = entry.querySelector('dd')!;
        const tone = ['positive', 'negative', 'warning', 'muted']
          .find(name => value.classList.contains(`detail-${name}`));
        return {
          label: label.textContent?.trim(),
          value: value.textContent?.trim(),
          tone,
          help
        };
      });
      expect(renderedFields).toEqual(expectedFields.map(field => ({
        label: field.label,
        value: field.value,
        tone: field.tone === 'neutral' ? undefined : field.tone,
        help: field.help
          ?? `${field.label}: reported information; no directional assessment is implied.`
      })));
    }

    expect(dispatch.mock.calls.filter(([action]) =>
      (action as { type?: string }).type === loadPublishedRows.type
    ))
      .toHaveLength(1);
    expect(dispatch).not.toHaveBeenCalledWith(syncBroker({ broker: 'UPSTOX' }));
    fixture.destroy();
  });

  it('uses the same published research detail groups for BSE and FORCEMOT', () => {
    const store = TestBed.inject(Store);
    const detailService = TestBed.inject(EquityResearchDetailService);
    for (const ticker of ['BSE', 'FORCEMOT']) {
      const fixture = TestBed.createComponent(DashboardComponent);
      fixture.detectChanges();
      loadSyntheticBroker();
      const isin = ticker === 'BSE' ? 'INE118H01025' : 'INE451N01019';
      const listing: PublishedEquityScannerListing = {
        ticker,
        instrumentKey: `NSE_EQ|${isin}`,
        exchange: 'NSE',
        sector: 'Industrials',
        isFno: false
      };
      const catalog: PublishedEquityScannerCatalog = {
        status: 'AVAILABLE',
        batchId: `published-${ticker}`,
        publishedAt: '2026-12-20T10:00:00+05:30',
        totalSymbols: 1,
        stats: {},
        listings: [listing],
        message: null
      };
      const brokerHolding = {
        ...holding(ticker),
        exchange: 'NSE',
        instrumentKey: listing.instrumentKey
      };
      loadHoldings([brokerHolding]);
      fixture.detectChanges();
      store.dispatch(loadPublishedCatalogSuccess({ catalog }));
      fixture.detectChanges();
      const row = publishedRowForListing(listing);
      store.dispatch(loadPublishedRowsSuccess({
        response: {
          status: 'AVAILABLE',
          batchId: catalog.batchId,
          rows: [row],
          message: null
        }
      }));
      fixture.detectChanges();

      const portfolioGroups = fixture.componentInstance
        .holdingResearchDetailGroups(fixture.componentInstance.holdings()[0]);
      const exploreGroups = detailService.scannerDetailGroups(
        row,
        DEFAULT_JEV_ELIGIBILITY_SETTINGS,
        EQUITY_JEV_RULE_CONTROLS
      );
      expect(portfolioGroups).toEqual(exploreGroups);
      expect(portfolioGroups?.[0].panels[0].fields[0].value).toBe(`${ticker} Limited`);
      expect(portfolioGroups?.map(group => group.label)).toEqual(exploreGroups.map(group => group.label));
      fixture.destroy();
    }
  });

  it('preserves Python field-specific grouping and em-dash missing values', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    const largeHolding: CalculatedHolding = {
      ...holding('LARGE'),
      quantity: 1234,
      averageCost: 100,
      marketPrice: 100,
      marketValue: 123400,
      profitLoss: 0,
      returnPercentage: 0,
      allocationPercentage: 0
    };
    expect(component.formatPortfolioValue(
      { ...largeHolding, marketPrice: 123456.78 },
      { key: 'marketPrice', label: 'Price', kind: 'currency' }
    )).toBe('₹1,23,456.78');
    expect(component.formatPortfolioValue(
      { ...holding('MISSING'), dailyChangePercentage: null },
      { key: 'dailyChange', label: 'Day change', kind: 'percent', signed: true }
    )).toBe('—');
    fixture.destroy();
  });

  it('formats the published research timestamp above the portfolio table', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([{
      ...holding('BSE'),
      researchStatus: 'VERIFIED',
      researchBatchId: 'batch-123',
      researchUpdatedAt: '2026-12-20T10:40:00.000Z',
      researchPublishedAt: '2026-12-20T10:40:00.000Z'
    }]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.textContent).toContain('Research published: 20 Dec 2026, 16:10 IST');
  });

  it('adds selected equity holdings to Cart and reports research-only feedback', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    const selected = holding('ABC', 5);
    loadHoldings([selected]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    (page.querySelector('input[aria-label="Select ABC"]') as HTMLInputElement).click();
    fixture.detectChanges();
    const addButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Add to cart')) as HTMLButtonElement;
    expect(addButton.disabled).toBe(false);
    addButton.click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(addPortfolioHoldings).toHaveBeenCalledWith([selected]);
    expect(page.textContent).toContain('1 holding added to Cart as research-only rows.');
  });

  it('notifies the user when Add to Cart is activated with no selected equities', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([holding('ABC')]);
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const addButton = Array.from(page.querySelectorAll('button'))
      .find(button => button.textContent?.includes('Add to cart')) as HTMLButtonElement;
    expect(addButton.disabled).toBe(false);
    addButton.click();
    fixture.detectChanges();

    expect(page.querySelector('[role="alertdialog"]')?.textContent)
      .toContain('Select at least one stock to add to your cart.');
    expect(addPortfolioHoldings).not.toHaveBeenCalled();
    (page.querySelector('.cart-empty-notice button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(page.querySelector('[role="alertdialog"]')).toBeNull();
  });

  it('exports filtered table values with CSV quoting and leaves unavailable metrics blank', () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([holding('ABC,"DEF')]);
    fixture.detectChanges();

    const csv = fixture.componentInstance.portfolioCsv();
    expect(csv).toContain('"ABC,""DEF"');
    expect(csv.split('\r\n')[0]).toContain('"TICKER"');
    expect(csv).toContain('"NOT EVALUATED"');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('AI Thesis');
    expect(Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('[role="tab"]')
    ).some(tab => tab.textContent?.includes('AI Thesis'))).toBe(true);

    loadHoldings([holding('=1+1')]);
    fixture.detectChanges();
    expect(fixture.componentInstance.portfolioCsv()).toContain(`"'=1+1"`);
  });

  it('falls back to document copy when clipboard access is denied', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([holding('ABC')]);
    fixture.detectChanges();

    const originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const originalExecCommand = Object.getOwnPropertyDescriptor(document, 'execCommand');
    const writeText = vi.fn().mockRejectedValue(new Error('Clipboard permission denied.'));
    const execCommand = vi.fn().mockReturnValue(true);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText }
    });
    Object.defineProperty(document, 'execCommand', {
      configurable: true,
      value: execCommand
    });

    try {
      await fixture.componentInstance.copyPortfolioPage();
      fixture.detectChanges();

      expect(writeText).toHaveBeenCalledWith(expect.stringContaining('ABC'));
      expect(execCommand).toHaveBeenCalledWith('copy');
      expect((fixture.nativeElement as HTMLElement).textContent)
        .toContain('Current portfolio page copied.');
      expect(document.querySelector('textarea')).toBeNull();
    } finally {
      if (originalClipboard) {
        Object.defineProperty(navigator, 'clipboard', originalClipboard);
      } else {
        Reflect.deleteProperty(navigator, 'clipboard');
      }
      if (originalExecCommand) {
        Object.defineProperty(document, 'execCommand', originalExecCommand);
      } else {
        Reflect.deleteProperty(document, 'execCommand');
      }
    }
  });

  it('downloads the filtered portfolio CSV with a UTF-8 BOM', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    loadSyntheticBroker();
    loadHoldings([holding('ABC')]);
    fixture.detectChanges();

    const originalCreateObjectUrl = Object.getOwnPropertyDescriptor(URL, 'createObjectURL');
    const originalRevokeObjectUrl = Object.getOwnPropertyDescriptor(URL, 'revokeObjectURL');
    const originalAnchorClick = Object.getOwnPropertyDescriptor(
      HTMLAnchorElement.prototype,
      'click'
    );
    const exportedBlobs: Blob[] = [];
    const createObjectUrl = vi.fn((blob: Blob) => {
      exportedBlobs.push(blob);
      return 'blob:portfolio';
    });
    const revokeObjectUrl = vi.fn();
    const click = vi.fn();
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      value: createObjectUrl
    });
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      value: revokeObjectUrl
    });
    Object.defineProperty(HTMLAnchorElement.prototype, 'click', {
      configurable: true,
      value: click
    });

    try {
      fixture.componentInstance.downloadPortfolioCsv();

      expect(createObjectUrl).toHaveBeenCalledOnce();
      expect(click).toHaveBeenCalledOnce();
      expect(revokeObjectUrl).toHaveBeenCalledWith('blob:portfolio');
      const exportedBlob = exportedBlobs[0];
      if (!exportedBlob) {
        throw new Error('The portfolio CSV blob was not created.');
      }
      const bytes = new Uint8Array(await exportedBlob.arrayBuffer());
      expect(Array.from(bytes.slice(0, 3))).toEqual([0xef, 0xbb, 0xbf]);
      expect(new TextDecoder().decode(bytes.slice(3))).toContain('"ABC"');
    } finally {
      if (originalCreateObjectUrl) {
        Object.defineProperty(URL, 'createObjectURL', originalCreateObjectUrl);
      } else {
        Reflect.deleteProperty(URL, 'createObjectURL');
      }
      if (originalRevokeObjectUrl) {
        Object.defineProperty(URL, 'revokeObjectURL', originalRevokeObjectUrl);
      } else {
        Reflect.deleteProperty(URL, 'revokeObjectURL');
      }
      if (originalAnchorClick) {
        Object.defineProperty(
          HTMLAnchorElement.prototype,
          'click',
          originalAnchorClick
        );
      } else {
        Reflect.deleteProperty(HTMLAnchorElement.prototype, 'click');
      }
    }
  });
});

function syncMetadataFields(): Pick<
  BrokerSyncResponse,
  | 'mutualFunds'
  | 'accountIdentity'
  | 'attemptedAt'
  | 'lastSuccessfulSyncAt'
  | 'nextAutoRefreshAt'
  | 'feedDiagnostics'
> {
  const emptySummary: BrokerSyncResponse['mutualFunds'] = {
    grossExposure: 0,
    netMarketValue: 0,
    investedValue: 0,
    profitLoss: 0,
    returnPercentage: 0,
    holdings: []
  };
  return {
    mutualFunds: emptySummary,
    accountIdentity: null,
    attemptedAt: '2026-12-13T04:30:00Z',
    lastSuccessfulSyncAt: '2026-12-13T04:30:00Z',
    nextAutoRefreshAt: '2026-12-13T04:31:00Z',
    feedDiagnostics: {}
  };
}
