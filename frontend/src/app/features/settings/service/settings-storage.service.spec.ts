import { TestBed } from '@angular/core/testing';
import {
  PERSONAL_DATA_STORE,
  PersonalDataStore
} from '../../../core/persistence/personal-data-store';
import { SettingsStorageService } from './settings-storage.service';

class InMemoryDataStore implements PersonalDataStore {
  readonly values = new Map<string, unknown>();

  get<T>(_database: string, store: string, key: IDBValidKey): Promise<T | undefined> {
    return Promise.resolve(this.values.get(`${store}:${String(key)}`) as T | undefined);
  }

  put(
    _database: string,
    store: string,
    value: unknown,
    key?: IDBValidKey
  ): Promise<IDBValidKey> {
    const resolvedKey = key ?? 'generated';
    this.values.set(`${store}:${String(resolvedKey)}`, value);
    return Promise.resolve(resolvedKey);
  }

  delete(_database: string, store: string, key: IDBValidKey): Promise<void> {
    this.values.delete(`${store}:${String(key)}`);
    return Promise.resolve();
  }

  clear(_database: string, store: string): Promise<void> {
    for (const key of this.values.keys()) {
      if (key.startsWith(`${store}:`)) {
        this.values.delete(key);
      }
    }
    return Promise.resolve();
  }
}

describe('SettingsStorageService', () => {
  let service: SettingsStorageService;
  let store: InMemoryDataStore;

  beforeEach(() => {
    store = new InMemoryDataStore();
    TestBed.configureTestingModule({
      providers: [
        SettingsStorageService,
        { provide: PERSONAL_DATA_STORE, useValue: store }
      ]
    });
    service = TestBed.inject(SettingsStorageService);
  });

  it('returns local defaults when no preferences have been saved', async () => {
    await expect(service.getPreferences()).resolves.toEqual({
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: false,
      whatsappAlertsEnabled: false
    });
  });

  it('persists only the supported non-sensitive preference fields', async () => {
    const preferences = {
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false,
      emailAddress: 'not-stored@example.invalid',
      apiToken: 'not-stored'
    };

    await service.savePreferences(preferences);

    expect(store.values.get('settings:application-preferences')).toEqual({
      inAppMarketExitAlertsEnabled: false,
      emailAlertsEnabled: true,
      whatsappAlertsEnabled: false
    });
  });

  it('rejects malformed saved data rather than silently replacing it with defaults', async () => {
    store.values.set('settings:application-preferences', {
      inAppMarketExitAlertsEnabled: true,
      emailAlertsEnabled: 'yes',
      whatsappAlertsEnabled: false
    });

    await expect(service.getPreferences()).rejects.toThrow('Saved application preferences are invalid.');
  });
});
