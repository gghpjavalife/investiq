import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { Store } from '@ngrx/store';
import { of, throwError } from 'rxjs';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import {
  SettingsPreferenceChange,
  SettingsStorageService
} from '../service/settings-storage.service';
import { UserProfileSettingsApiService } from '../service/user-profile-settings-api.service';
import {
  DEFAULT_USER_PROFILE_SETTINGS,
  UserProfileSettings
} from '../model/user-profile-settings.models';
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
  const sessionProfiles = new Map<string, UserProfileSettings>();
  const storage = {
    preferenceChanges,
    getPreferences: vi.fn(),
    savePreferences: vi.fn(),
    setSessionOnlyProfile: vi.fn((profile: UserProfileSettings, scopeKey: string) => {
      sessionProfiles.set(scopeKey, { ...profile });
    }),
    getSessionOnlyProfile: vi.fn((scopeKey: string) =>
      sessionProfiles.get(scopeKey) ?? null
    ),
    clearSessionOnlyProfile: vi.fn((scopeKey: string) => {
      sessionProfiles.delete(scopeKey);
    })
  };
  const defaultBrokerStatuses = [
    {
      broker: 'UPSTOX' as const,
      configured: false,
      credentialStorageAvailable: true,
      message: 'not configured',
      callbackStatus: 'AVAILABLE' as const,
      callbackUrl: 'https://callbacks.example/api/v1/brokers/UPSTOX/oauth/callback'
    },
    {
      broker: 'ZERODHA' as const,
      configured: false,
      credentialStorageAvailable: true,
      message: 'not configured',
      callbackStatus: 'AVAILABLE' as const,
      callbackUrl: 'https://callbacks.example/api/v1/brokers/ZERODHA/oauth/callback'
    },
    {
      broker: 'ANGEL_ONE' as const,
      configured: false,
      credentialStorageAvailable: true,
      message: 'not configured',
      callbackStatus: 'NOT_APPLICABLE' as const,
      callbackUrl: null
    },
    {
      broker: 'DHAN' as const,
      configured: false,
      credentialStorageAvailable: true,
      message: 'not configured',
      callbackStatus: 'MISSING' as const,
      callbackUrl: null
    }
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
  const profileApi = {
    load: vi.fn(),
    save: vi.fn()
  };
  const applicationStore = { dispatch: vi.fn() };

  beforeEach(async () => {
    vi.clearAllMocks();
    sessionProfiles.clear();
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
    profileApi.load.mockReturnValue(of({
      ...DEFAULT_USER_PROFILE_SETTINGS,
      credentialStorageAvailable: true,
      stored: false
    }));
    profileApi.save.mockReturnValue(of({
      credentialStorageAvailable: true,
      stored: false
    }));
    await TestBed.configureTestingModule({
      imports: [SettingsComponent],
      providers: [
        provideRouter([]),
        { provide: BrokersApiService, useValue: brokerApi },
        { provide: IntelligenceApiService, useValue: intelligenceApi },
        { provide: UserProfileSettingsApiService, useValue: profileApi },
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

    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.settings-page')).not.toBeNull();
    expect(page.querySelector('.settings-backdrop')).toBeNull();
    expect(page.querySelector('[role="dialog"]')).toBeNull();
    expect(page.querySelector('.settings-header')).toBeNull();
    expect(page.querySelector('.settings-content > .settings-tabs')).not.toBeNull();
    expect(page.querySelector('.settings-footer')?.parentElement)
      .toBe(page.querySelector('.settings-content'));
    expect(page.querySelectorAll('.settings-actions button')).toHaveLength(2);
    expect(page.querySelector('.settings-actions')?.textContent)
      .toContain('Discard changes');
    expect(Array.from(page.querySelectorAll('button'))
      .some(button => button.textContent?.includes('Save user settings'))).toBe(true);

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
    expect(page.querySelector('[role="dialog"]')).toBeNull();
    expect(page.textContent).toContain('Profile');
    expect(page.textContent).not.toContain('Notification preferences');
  });

  it('discards unsaved edits without navigating or persisting them', async () => {
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    component.profileForm.controls.name.setValue('Unsaved name');
    component.form.controls.emailAlertsEnabled.setValue(true);
    component.form.controls.brokerCredentialStorageConsent.setValue(true);
    component.openBrokerConfigurationEditor(component.configurationDefinitions[0]);
    component.credentialForms.UPSTOX.setValue({
      api_key: 'unsaved-key',
      api_secret: 'unsaved-secret'
    });
    component.openAiProviderEditor();
    component.aiProviderForm.controls.apiKey.setValue('unsaved-ai-key');
    fixture.detectChanges();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.settings-actions button')?.click();
    fixture.detectChanges();

    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(storage.savePreferences).not.toHaveBeenCalled();
    expect(component.profileForm.getRawValue()).toEqual(DEFAULT_USER_PROFILE_SETTINGS);
    expect(component.form.controls.emailAlertsEnabled.value).toBe(false);
    expect(component.form.controls.brokerCredentialStorageConsent.value).toBe(false);
    expect(component.credentialForms.UPSTOX.getRawValue())
      .toEqual({ api_key: '', api_secret: '' });
    expect(component.isBrokerConfigurationEditing('UPSTOX')).toBe(false);
    expect(component.aiEditorOpen()).toBe(false);
    expect(component.aiProviderForm.controls.apiKey.value).toBe('');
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

  it('switches between the GGHP Profile, Brokers, and AI providers tabs', async () => {
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    const profileTab = fixture.nativeElement.querySelector(
      '#profile-tab'
    ) as HTMLButtonElement;
    const brokerTab = fixture.nativeElement.querySelector(
      '#brokers-tab'
    ) as HTMLButtonElement;
    expect(profileTab.tabIndex).toBe(0);
    expect(brokerTab.tabIndex).toBe(-1);
    profileTab.dispatchEvent(new KeyboardEvent('keydown', {
      key: 'ArrowRight',
      bubbles: true,
      cancelable: true
    }));
    fixture.detectChanges();
    expect(fixture.componentInstance.activeTab()).toBe('brokers');
    expect(document.activeElement).toBe(brokerTab);

    brokerTab.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.activeTab()).toBe('brokers');
    expect(fixture.nativeElement.querySelector('#brokers-panel')).not.toBeNull();

    const aiTab = fixture.nativeElement.querySelector('#ai-tab') as HTMLButtonElement;
    aiTab.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.activeTab()).toBe('ai');
    expect(fixture.nativeElement.querySelector('#ai-panel')).not.toBeNull();
  });

  it('hides saved broker credentials until Replace and lets Cancel discard entered values', async () => {
    brokerApi.listConfigurations.mockReturnValue(of(
      defaultBrokerStatuses.map(status => status.broker === 'UPSTOX'
        ? { ...status, configured: true, message: 'Credentials are configured.' }
        : status)
    ));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('#brokers-tab') as HTMLButtonElement).click();
    fixture.detectChanges();
    const panels = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('details.broker-expander')
    );
    const upstox = panels.find(panel =>
      panel.textContent?.includes('Upstox credentials')
    ) as HTMLDetailsElement;
    const zerodha = panels.find(panel =>
      panel.textContent?.includes('Zerodha credentials')
    ) as HTMLDetailsElement;
    upstox.querySelector('summary')?.click();
    fixture.detectChanges();

    expect(upstox.textContent).toContain('Configured · Saved securely');
    expect(upstox.querySelector('form')).toBeNull();
    expect(upstox.querySelector('input')).toBeNull();
    (Array.from(upstox.querySelectorAll('button')).find(button =>
      button.textContent?.includes('Replace credentials')
    ) as HTMLButtonElement).click();
    fixture.detectChanges();

    const brokerInputs = Array.from(upstox.querySelectorAll('input'));
    expect(brokerInputs.length).toBeGreaterThan(0);
    expect(brokerInputs.every(input => input.value === '')).toBe(true);
    brokerInputs[0].value = 'unsaved-replacement';
    brokerInputs[0].dispatchEvent(new Event('input', { bubbles: true }));
    (Array.from(upstox.querySelectorAll('button')).find(button =>
      button.textContent?.trim() === 'Cancel'
    ) as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(upstox.querySelector('form')).toBeNull();
    expect(fixture.componentInstance.credentialForms.UPSTOX.getRawValue())
      .toEqual({ api_key: '', api_secret: '' });

    zerodha.querySelector('summary')?.click();
    fixture.detectChanges();
    expect(zerodha.textContent).toContain('Not configured');
    expect(zerodha.querySelector('input')).toBeNull();
    (Array.from(zerodha.querySelectorAll('button')).find(button =>
      button.textContent?.includes('Add credentials')
    ) as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(zerodha.querySelectorAll('input').length).toBeGreaterThan(0);
  });

  it('shows AI key status without rendering the stored key and opens a blank Replace form', async () => {
    const profile = {
      id: '00000000-0000-4000-8000-000000000001',
      providerId: 'GEMINI' as const,
      name: 'Gemini',
      model: 'gemini-3.8-flash',
      baseUrl: ''
    };
    storage.getPreferences.mockResolvedValue({
      ...DEFAULT_APPLICATION_PREFERENCES,
      aiProviderProfiles: [profile],
      activeAiProviderProfileId: profile.id
    });
    intelligenceApi.credentialStatus.mockReturnValue(of({
      configurationId: profile.id,
      providerId: profile.providerId,
      configured: true,
      credentialStorageAvailable: true,
      expired: false,
      expiresAt: null
    }));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('#ai-tab') as HTMLButtonElement).click();
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    expect(page.textContent).toContain('Configured · Saved securely');
    expect(page.querySelector('input[formControlName="apiKey"]')).toBeNull();
    expect(page.textContent).not.toContain('synthetic-stored-key');
    (Array.from(page.querySelectorAll('.ai-provider-actions button')).find(button =>
      button.textContent?.includes('Replace API key')
    ) as HTMLButtonElement).click();
    fixture.detectChanges();
    expect((page.querySelector(
      'input[formControlName="apiKey"]'
    ) as HTMLInputElement).value).toBe('');
    fixture.componentInstance.closeAiProviderEditor();
    fixture.componentInstance.aiCredentialStatuses.set({
      [profile.id]: {
        configurationId: profile.id,
        providerId: profile.providerId,
        configured: false,
        credentialStorageAvailable: true,
        expired: false,
        expiresAt: null
      }
    });
    fixture.detectChanges();
    expect(page.textContent).toContain('Not configured');
    expect(Array.from(page.querySelectorAll('.ai-provider-actions button'))
      .some(button => button.textContent?.includes('Add API key'))).toBe(true);
  });

  it('renders all four supported broker configurations including Dhan', async () => {
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('#brokers-tab') as HTMLButtonElement).click();
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const brokerNames = Array.from(
      page.querySelectorAll('.broker-expander > summary')
    ).map(summary => summary.textContent?.trim());
    expect(brokerNames).toHaveLength(4);
    expect(brokerNames.join(' ')).toContain('Upstox credentials');
    expect(brokerNames.join(' ')).toContain('Zerodha credentials');
    expect(brokerNames.join(' ')).toContain('Angel One credentials');
    expect(brokerNames.join(' ')).toContain('Dhan credentials');
  });

  it('shows callback instructions inside applicable brokers and reports missing or inapplicable status', async () => {
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    (fixture.nativeElement.querySelector('#brokers-tab') as HTMLButtonElement).click();
    fixture.detectChanges();

    const page = fixture.nativeElement as HTMLElement;
    const panels = Array.from(page.querySelectorAll('details.broker-expander'));
    const panelFor = (id: string) =>
      panels.find(panel => panel.textContent?.includes(`${id} credentials`));
    const upstox = panelFor('Upstox');
    const zerodha = panelFor('Zerodha');
    const angelOne = panelFor('Angel One');
    const dhan = panelFor('Dhan');

    expect(page.querySelector('.callback-expander')).toBeNull();
    expect(upstox?.textContent).toContain('OAuth callback configuration');
    expect(upstox?.textContent).toContain('Available');
    expect(upstox?.textContent).toContain('Upstox Developer App');
    expect(upstox?.querySelector('code')?.textContent).toBe(
      defaultBrokerStatuses[0].callbackUrl
    );
    expect(zerodha?.textContent).toContain('Zerodha Kite Connect app');
    expect(zerodha?.querySelector('code')?.textContent).toBe(
      defaultBrokerStatuses[1].callbackUrl
    );
    expect(angelOne?.textContent).toContain('Not applicable');
    expect(angelOne?.querySelector('.callback-guidance')).toBeNull();
    expect(dhan?.textContent).toContain('Missing');
    expect(dhan?.textContent).toContain('No callback URL is configured');
    expect(dhan?.querySelector('.copy-callback-url')).toBeNull();
  });

  it('copies the callback URL returned by the backend', async () => {
    const originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText }
    });

    try {
      const fixture = TestBed.createComponent(SettingsComponent);
      fixture.detectChanges();
      await fixture.whenStable();
      await new Promise(resolve => setTimeout(resolve, 0));
      (fixture.nativeElement.querySelector('#brokers-tab') as HTMLButtonElement).click();
      fixture.detectChanges();

      const upstoxPanel = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('details.broker-expander')
      ).find(panel => panel.textContent?.includes('Upstox credentials'));
      (upstoxPanel?.querySelector('.copy-callback-url') as HTMLButtonElement).click();
      await fixture.whenStable();
      fixture.detectChanges();

      expect(writeText).toHaveBeenCalledWith(defaultBrokerStatuses[0].callbackUrl);
      expect(upstoxPanel?.textContent).toContain('Callback URL copied.');
    } finally {
      if (originalClipboard) {
        Object.defineProperty(navigator, 'clipboard', originalClipboard);
      } else {
        Reflect.deleteProperty(navigator, 'clipboard');
      }
    }
  });

  it('reports invalid callback configuration without displaying its URL or copy action', async () => {
    brokerApi.listConfigurations.mockReturnValue(of(
      defaultBrokerStatuses.map(status => status.broker === 'UPSTOX'
        ? { ...status, callbackStatus: 'INVALID' as const, callbackUrl: null }
        : status)
    ));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    (fixture.nativeElement.querySelector('#brokers-tab') as HTMLButtonElement).click();
    fixture.detectChanges();

    const upstoxPanel = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('details.broker-expander')
    ).find(panel => panel.textContent?.includes('Upstox credentials'));

    expect(upstoxPanel?.textContent).toContain('Invalid');
    expect(upstoxPanel?.textContent).toContain('callback is invalid');
    expect(upstoxPanel?.querySelector('code')).toBeNull();
    expect(upstoxPanel?.querySelector('.copy-callback-url')).toBeNull();
  });

  it('validates optional contact fields and saves approved profiles only through the vault API', async () => {
    storage.savePreferences.mockResolvedValue('application-preferences');
    profileApi.save.mockReturnValue(of({
      credentialStorageAvailable: true,
      stored: true
    }));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    component.profileForm.controls.email.setValue('not-an-email');
    component.profileForm.controls.phoneNationalNumber.setValue('12345');

    await component.save();

    expect(storage.savePreferences).not.toHaveBeenCalled();
    expect(profileApi.save).not.toHaveBeenCalled();
    expect(component.error()).toContain('highlighted profile fields');

    component.profileForm.setValue({
      name: 'Local User',
      email: 'person@example.com',
      phoneCountry: 'India',
      phoneNationalNumber: '9876543210'
    });
    component.form.controls.brokerCredentialStorageConsent.setValue(true);
    await component.save();

    expect(profileApi.save).toHaveBeenCalledWith({
      name: 'Local User',
      email: 'person@example.com',
      phoneCountry: 'India',
      phoneNationalNumber: '9876543210'
    }, true, 'local');
    const savedPreferences = storage.savePreferences.mock.calls.at(-1)?.[0];
    expect(JSON.stringify(savedPreferences)).not.toContain('person@example.com');
    expect(JSON.stringify(savedPreferences)).not.toContain('9876543210');
    expect(storage.setSessionOnlyProfile).not.toHaveBeenCalled();
    expect(component.savedSuccessfully()).toBe(true);
  });

  it('accepts a profile name longer than the former Java limit', async () => {
    profileApi.save.mockReturnValue(of({
      credentialStorageAvailable: true,
      stored: true
    }));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    const name = 'N'.repeat(201);
    component.profileForm.controls.name.setValue(name);
    component.profileForm.controls.email.setValue('');
    component.profileForm.controls.phoneCountry.setValue('India');
    component.profileForm.controls.phoneNationalNumber.setValue('');

    await component.save();

    expect(component.profileForm.controls.name.valid).toBe(true);
    expect(profileApi.save).toHaveBeenCalledWith({
      name,
      email: '',
      phoneCountry: 'India',
      phoneNationalNumber: ''
    }, false, 'local');
  });

  it('keeps unconsented profile values in session memory and clears them on account switch', async () => {
    storage.savePreferences.mockResolvedValue('application-preferences');
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    const component = fixture.componentInstance;
    component.profileForm.setValue({
      name: 'Session User',
      email: 'session@example.com',
      phoneCountry: 'India',
      phoneNationalNumber: ''
    });

    await component.save();

    expect(profileApi.save).toHaveBeenCalledWith({
      name: 'Session User',
      email: 'session@example.com',
      phoneCountry: 'India',
      phoneNationalNumber: ''
    }, false, 'local');
    expect(storage.setSessionOnlyProfile).toHaveBeenCalledWith(
      expect.objectContaining({ email: 'session@example.com' }),
      'local'
    );
    expect(JSON.stringify(storage.savePreferences.mock.calls[0]?.[0]))
      .not.toContain('session@example.com');

    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: `account-${'a'.repeat(64)}` },
      status: 'authenticated',
      error: null
    });
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(storage.clearSessionOnlyProfile).toHaveBeenCalledWith('local');
    expect(component.profileForm.controls.email.value).toBe('');
  });

  it('restores a consented profile from the backend after reload', async () => {
    profileApi.load.mockReturnValue(of({
      name: 'Persisted User',
      email: 'persisted@example.com',
      phoneCountry: 'Canada',
      phoneNationalNumber: '2345678901',
      credentialStorageAvailable: true,
      stored: true
    }));
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));

    expect(fixture.componentInstance.profileForm.getRawValue()).toEqual({
      name: 'Persisted User',
      email: 'persisted@example.com',
      phoneCountry: 'Canada',
      phoneNationalNumber: '2345678901'
    });
  });

  it('surfaces encrypted profile load errors', async () => {
    profileApi.load.mockReturnValue(
      throwError(() => new Error('Vault unavailable'))
    );
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    await new Promise(resolve => setTimeout(resolve, 0));

    expect(fixture.componentInstance.error()).toContain('Vault unavailable');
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
    await new Promise(resolve => setTimeout(resolve, 0));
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
    await new Promise(resolve => setTimeout(resolve, 0));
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
