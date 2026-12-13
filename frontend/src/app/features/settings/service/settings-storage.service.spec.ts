import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import {
  AUTHENTICATION,
  AuthenticationState
} from '../../../core/auth/authentication';
import {
  PERSONAL_DATA_STORE,
  PersonalDataStore
} from '../../../core/persistence/personal-data-store';
import { DEFAULT_APPLICATION_PREFERENCES } from '../model/application-preferences.models';
import { SettingsStorageService } from './settings-storage.service';

class InMemoryDataStore implements PersonalDataStore {
  readonly values = new Map<string, unknown>();

  get<T>(store: string, key: IDBValidKey): Promise<T | undefined> {
    return Promise.resolve(this.values.get(`${store}:${String(key)}`) as T | undefined);
  }

  put(
    store: string,
    value: unknown,
    key?: IDBValidKey
  ): Promise<IDBValidKey> {
    const resolvedKey = key ?? 'generated';
    this.values.set(`${store}:${String(resolvedKey)}`, value);
    return Promise.resolve(resolvedKey);
  }

  delete(store: string, key: IDBValidKey): Promise<void> {
    this.values.delete(`${store}:${String(key)}`);
    return Promise.resolve();
  }

  clear(store: string): Promise<void> {
    for (const key of this.values.keys()) {
      if (key.startsWith(`${store}:`)) {
        this.values.delete(key);
      }
    }
    return Promise.resolve();
  }
}

describe('SettingsStorageService', () => {
  const authenticationState = signal<AuthenticationState>({
    authenticated: true,
    displayName: 'Local user',
    mode: 'local',
    storageScope: { kind: 'local' },
    status: 'authenticated',
    error: null
  });
  let service: SettingsStorageService;
  let store: InMemoryDataStore;

  beforeEach(() => {
    authenticationState.set({
      authenticated: true,
      displayName: 'Local user',
      mode: 'local',
      storageScope: { kind: 'local' },
      status: 'authenticated',
      error: null
    });
    store = new InMemoryDataStore();
    TestBed.configureTestingModule({
      providers: [
        SettingsStorageService,
        { provide: AUTHENTICATION, useValue: { state: authenticationState } },
        { provide: PERSONAL_DATA_STORE, useValue: store }
      ]
    });
    service = TestBed.inject(SettingsStorageService);
  });

  it('returns local defaults when no preferences have been saved', async () => {
    await expect(service.getPreferences()).resolves.toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: [
        { broker: 'UPSTOX', active: true },
        { broker: 'ZERODHA', active: true },
        { broker: 'ANGEL_ONE', active: true },
        { broker: 'DHAN', active: true }
      ],
      aiProviderProfiles: [],
      activeAiProviderProfileId: null
    });
  });

  it('persists only the supported non-sensitive preference fields', async () => {
    const preferences = {
      ...DEFAULT_APPLICATION_PREFERENCES,
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false,
      emailAddress: 'not-stored@example.invalid',
      apiToken: 'not-stored'
    };

    await service.savePreferences(preferences, 'local');

    expect(store.values.get('settings:application-preferences')).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: [
        { broker: 'UPSTOX', active: true },
        { broker: 'ZERODHA', active: true },
        { broker: 'ANGEL_ONE', active: true },
        { broker: 'DHAN', active: true }
      ],
      aiProviderProfiles: [],
      activeAiProviderProfileId: null
    });
  });

  it('keeps session-only contact details in memory and clears them on account switch', async () => {
    const profile = {
      name: 'Session User',
      email: 'session@example.com',
      phoneCountry: 'India',
      phoneNationalNumber: '9876543210'
    };

    service.setSessionOnlyProfile(profile, 'local');

    expect(service.getSessionOnlyProfile('local')).toEqual(profile);
    expect(store.values).toEqual(new Map());

    authenticationState.set({
      authenticated: true,
      displayName: null,
      mode: 'oidc',
      storageScope: { kind: 'account', id: `account-${'a'.repeat(64)}` },
      status: 'authenticated',
      error: null
    });
    await new Promise(resolve => setTimeout(resolve, 0));

    expect(service.getSessionOnlyProfile('local')).toBeNull();
  });

  it('persists consent and broker profile choices without credential values', async () => {
    const preferences = {
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerCredentialStorageConsent: true,
      brokerProfiles: [
        { broker: 'UPSTOX' as const, active: false },
        { broker: 'ZERODHA' as const, active: true }
      ],
      brokerCredentials: {
        UPSTOX: { api_key: 'never-index-this', api_secret: 'never-index-this-either' }
      }
    };

    await service.savePreferences(preferences, 'local');

    await expect(service.getPreferences()).resolves.toMatchObject({
      brokerCredentialStorageConsent: true,
      brokerProfiles: [
        { broker: 'UPSTOX', active: false },
        { broker: 'ZERODHA', active: true }
      ]
    });
    expect(store.values.get('settings:application-preferences')).not.toHaveProperty(
      'brokerCredentials'
    );
    expect(JSON.stringify(store.values.get('settings:application-preferences')))
      .not.toContain('never-index-this');
  });

  it('keeps AI provider metadata but strips API keys from IndexedDB preferences', async () => {
    const preferences = {
      ...DEFAULT_APPLICATION_PREFERENCES,
      aiProviderProfiles: [{
        id: '00000000-0000-4000-8000-000000000001',
        providerId: 'GEMINI' as const,
        name: 'Gemini',
        model: 'gemini-3.8-flash',
        baseUrl: ''
      }],
      aiApiKeys: {
        GEMINI: 'never-index-this-ai-key'
      }
    };

    await service.savePreferences(preferences, 'local');

    const stored = store.values.get('settings:application-preferences');
    expect(stored).toMatchObject({
      aiProviderProfiles: [{
        id: '00000000-0000-4000-8000-000000000001',
        providerId: 'GEMINI',
        model: 'gemini-3.8-flash'
      }],
      activeAiProviderProfileId: null
    });
    expect(JSON.stringify(stored)).not.toContain('never-index-this-ai-key');
  });

  it('rejects malformed saved data rather than silently replacing it with defaults', async () => {
    store.values.set('settings:application-preferences', {
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: 'yes',
      whatsappAlertsEnabled: false,
      brokerCredentialStorageConsent: false,
      brokerProfiles: []
    });

    await expect(service.getPreferences()).rejects.toThrow('Saved application preferences are invalid.');
  });
});
