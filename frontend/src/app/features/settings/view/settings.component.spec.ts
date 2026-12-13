import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Store } from '@ngrx/store';
import { of, throwError } from 'rxjs';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import {
  SettingsPreferenceChange,
  SettingsStorageService
} from '../service/settings-storage.service';
import { DEFAULT_APPLICATION_PREFERENCES } from '../model/application-preferences.models';
import { SettingsComponent } from './settings.component';

describe('SettingsComponent', () => {
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });
  const preferenceChanges = signal<SettingsPreferenceChange | null>(null);
  const storage = {
    preferenceChanges,
    getPreferences: vi.fn(),
    savePreferences: vi.fn()
  };
  const defaultBrokerStatuses = [
    { broker: 'UPSTOX' as const, configured: false, credentialStorageAvailable: true, message: 'not configured' },
    { broker: 'ZERODHA' as const, configured: false, credentialStorageAvailable: true, message: 'not configured' },
    { broker: 'ANGEL_ONE' as const, configured: false, credentialStorageAvailable: true, message: 'not configured' },
    { broker: 'DHAN' as const, configured: false, credentialStorageAvailable: true, message: 'not configured' }
  ];
  const brokerApi = {
    listConfigurations: vi.fn(),
    saveConfiguration: vi.fn(),
    removeConfiguration: vi.fn(),
    withdrawConfigurationConsent: vi.fn()
  };
  const intelligenceApi = {
    credentialStatus: vi.fn(),
    saveCredential: vi.fn(),
    removeCredential: vi.fn()
  };
  const applicationStore = { dispatch: vi.fn() };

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
    preferenceChanges.set(null);
    storage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
        profile => ({ ...profile })
      )
    });
    brokerApi.listConfigurations.mockReturnValue(of(defaultBrokerStatuses));
    brokerApi.saveConfiguration.mockReturnValue(of({
      ...defaultBrokerStatuses[0],
      configured: true,
      message: 'Saved.'
    }));
    brokerApi.removeConfiguration.mockReturnValue(of(defaultBrokerStatuses[0]));
    brokerApi.withdrawConfigurationConsent.mockReturnValue(of(defaultBrokerStatuses));
    intelligenceApi.credentialStatus.mockReturnValue(of({
      configurationId: '00000000-0000-4000-8000-000000000001',
      providerId: 'GEMINI',
      configured: false,
      credentialStorageAvailable: true,
      expired: false,
      expiresAt: null
    }));
    intelligenceApi.saveCredential.mockReturnValue(of({
      configurationId: '00000000-0000-4000-8000-000000000001',
      providerId: 'GEMINI',
      configured: true,
      credentialStorageAvailable: true,
      expired: false,
      expiresAt: null
    }));
    intelligenceApi.removeCredential.mockReturnValue(of({
      configurationId: '00000000-0000-4000-8000-000000000001',
      providerId: 'GEMINI',
      configured: false,
      credentialStorageAvailable: true,
      expired: false,
      expiresAt: null
    }));
    await TestBed.configureTestingModule({
      imports: [SettingsComponent],
      providers: [
        provideRouter([]),
        { provide: BrokersApiService, useValue: brokerApi },
        { provide: IntelligenceApiService, useValue: intelligenceApi },
        { provide: Store, useValue: applicationStore },
        {
          provide: AUTHENTICATION,
          useValue: { state: authenticationState }
        },
        { provide: SettingsStorageService, useValue: storage }
      ]
    }).compileComponents();
  });

  it('loads and saves non-sensitive preferences locally', async () => {
    storage.savePreferences.mockResolvedValue('application-preferences');
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));

    fixture.componentInstance.form.setValue({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false
    });
    await fixture.componentInstance.save();

    expect(storage.savePreferences).toHaveBeenCalledWith(
      {
        inAppMarketExitAlertsEnabled: false,
        emailAlertsEnabled: true,
        whatsappAlertsEnabled: false,
        brokerCredentialStorageConsent: false,
        brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles,
        aiProviderProfiles: [],
        activeAiProviderProfileId: null
      },
      'local'
    );
    expect(fixture.nativeElement.textContent).toContain('delivery are disabled');
  });

  it('shows local storage errors without substituting defaults', async () => {
    storage.getPreferences.mockRejectedValue(new Error('IndexedDB unavailable'));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('IndexedDB unavailable');
    expect(fixture.componentInstance.error()).toContain('IndexedDB unavailable');
  });

  it('requires explicit consent and keeps AI API keys out of stored preferences', async () => {
    const profile = {
      id: '00000000-0000-4000-8000-000000000001',
      providerId: 'GEMINI' as const,
      name: 'Gemini',
      model: 'gemini-3.8-flash',
      baseUrl: ''
    };
    storage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      aiProviderProfiles: [profile]
    });
    storage.savePreferences.mockResolvedValue('application-preferences');
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await new Promise(resolve => setTimeout(resolve, 0));

    fixture.componentInstance.openAiProviderEditor(profile);
    fixture.componentInstance.aiProviderForm.controls.apiKey.setValue(
      'synthetic-gemini-api-key'
    );
    await fixture.componentInstance.saveAiProviderConfiguration();

    expect(fixture.componentInstance.aiConfigurationError())
      .toContain('Explicit encrypted-storage consent is required');
    expect(intelligenceApi.saveCredential).not.toHaveBeenCalled();

    fixture.componentInstance.form.controls.brokerCredentialStorageConsent.setValue(true);
    await fixture.componentInstance.saveAiProviderConfiguration();

    expect(intelligenceApi.saveCredential).toHaveBeenCalledWith({
      configurationId: profile.id,
      providerId: 'GEMINI',
      apiKey: 'synthetic-gemini-api-key',
      consentToStoreCredentials: true
    });
    const storedPreferences = storage.savePreferences.mock.calls.at(-1)?.[0];
    expect(JSON.stringify(storedPreferences)).not.toContain('synthetic-gemini-api-key');
  });

  it('requires consent, saves credentials only to the backend vault, and clears the form', async () => {
    storage.savePreferences.mockResolvedValue('application-preferences');
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    const broker = component.configurationDefinitions[0];
    const credentialForm = component.credentialForms.UPSTOX;
    credentialForm.setValue({
      api_key: 'synthetic-upstox-key',
      api_secret: 'synthetic-upstox-secret'
    });

    await component.saveBrokerConfiguration(broker);
    expect(brokerApi.saveConfiguration).not.toHaveBeenCalled();
    expect(component.brokerConfigurationError()).toContain('explicit');

    component.form.controls.brokerCredentialStorageConsent.setValue(true);
    await component.saveBrokerConfiguration(broker);

    expect(brokerApi.saveConfiguration).toHaveBeenCalledWith(
      'UPSTOX',
      {
        api_key: 'synthetic-upstox-key',
        api_secret: 'synthetic-upstox-secret'
      },
      true
    );
    const savedPreferences = storage.savePreferences.mock.calls.at(-1)?.[0];
    expect(savedPreferences).toMatchObject({
      brokerCredentialStorageConsent: true
    });
    expect(JSON.stringify(savedPreferences)).not.toContain('synthetic-upstox');
    expect(credentialForm.getRawValue()).toEqual({
      api_key: '',
      api_secret: ''
    });
    expect(component.configurationStatus('UPSTOX')?.configured).toBe(true);
  });

  it('removes stored broker configuration when consent is withdrawn', async () => {
    storage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
        profile => ({ ...profile })
      )
    });
    const configuredStatuses = defaultBrokerStatuses.map(status => ({
      ...status,
      configured: status.broker === 'UPSTOX'
    }));
    brokerApi.listConfigurations.mockReturnValue(of(configuredStatuses));
    brokerApi.withdrawConfigurationConsent.mockReturnValue(of(defaultBrokerStatuses));
    storage.savePreferences.mockResolvedValue('application-preferences');

    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    expect(component.ready()).toBe(true);
    expect(component.preferences().brokerCredentialStorageConsent).toBe(true);
    expect(component.brokerConfigurationError()).toBeNull();
    expect(component.brokerConfigurations()).toHaveLength(4);
    component.form.controls.brokerCredentialStorageConsent.setValue(false);

    await component.save();

    expect(brokerApi.withdrawConfigurationConsent).toHaveBeenCalledOnce();
    expect(storage.savePreferences).toHaveBeenCalledWith(
      expect.objectContaining({ brokerCredentialStorageConsent: false }),
      'local'
    );
    expect(component.configurationStatus('UPSTOX')?.configured).toBe(false);
  });

  it('keeps consent withdrawn and permits retry when vault cleanup fails', async () => {
    storage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
        profile => ({ ...profile })
      )
    });
    brokerApi.listConfigurations.mockReturnValue(of(
      defaultBrokerStatuses.map(status => ({
        ...status,
        configured: status.broker === 'UPSTOX'
      }))
    ));
    brokerApi.withdrawConfigurationConsent
      .mockReturnValueOnce(throwError(() => new Error('Vault unavailable')))
      .mockReturnValueOnce(of(defaultBrokerStatuses));
    storage.savePreferences.mockResolvedValue('application-preferences');

    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    component.form.controls.brokerCredentialStorageConsent.setValue(false);

    await component.save();

    expect(component.preferences().brokerCredentialStorageConsent).toBe(false);
    expect(component.error()).toContain('Consent is off');
    expect(storage.savePreferences).toHaveBeenCalledWith(
      expect.objectContaining({ brokerCredentialStorageConsent: false }),
      'local'
    );

    await component.save();

    expect(brokerApi.withdrawConfigurationConsent).toHaveBeenCalledTimes(2);
    expect(component.configurationStatus('UPSTOX')?.configured).toBe(false);
  });

  it('clears the previous account form and ignores its late read after a scope switch', async () => {
    let resolveAccountA!: (value: {
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
      brokerCredentialStorageConsent: boolean;
      brokerProfiles: typeof DEFAULT_APPLICATION_PREFERENCES.brokerProfiles;
    }) => void;
    let resolveAccountB!: (value: {
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
      brokerCredentialStorageConsent: boolean;
      brokerProfiles: typeof DEFAULT_APPLICATION_PREFERENCES.brokerProfiles;
    }) => void;
    const accountARead = new Promise<{
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
      brokerCredentialStorageConsent: boolean;
      brokerProfiles: typeof DEFAULT_APPLICATION_PREFERENCES.brokerProfiles;
    }>(resolve => {
      resolveAccountA = resolve;
    });
    const accountBRead = new Promise<{
      inAppMarketExitAlertsEnabled: boolean;
      emailAlertsEnabled: boolean;
      whatsappAlertsEnabled: boolean;
      brokerCredentialStorageConsent: boolean;
      brokerProfiles: typeof DEFAULT_APPLICATION_PREFERENCES.brokerProfiles;
    }>(resolve => {
      resolveAccountB = resolve;
    });
    storage.getPreferences
      .mockReturnValueOnce(accountARead)
      .mockReturnValueOnce(accountBRead)
      .mockResolvedValueOnce({
        inAppMarketExitAlertsEnabled: false,
        emailAlertsEnabled: false,
        whatsappAlertsEnabled: true,
        brokerCredentialStorageConsent: false,
        brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles
      });

    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    expect(storage.getPreferences).toHaveBeenCalledTimes(1);

    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: 'account-b' },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(storage.getPreferences).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.ready()).toBe(false);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false
    });

    resolveAccountB({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles
    });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false
    });

    preferenceChanges.set({
      scopeKey: 'account-b',
      revision: 1
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(storage.getPreferences).toHaveBeenCalledTimes(3);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: true,
      brokerCredentialStorageConsent: false
    });

    resolveAccountA({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles
    });
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: true,
      brokerCredentialStorageConsent: false
    });

    authenticationState.set({
      authenticated: false,
      displayName: null,
      mode: 'oidc',
      storageScope: null,
      status: 'unauthenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.componentInstance.ready()).toBe(false);
    expect(fixture.componentInstance.form.getRawValue()).toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false
    });
  });
});
