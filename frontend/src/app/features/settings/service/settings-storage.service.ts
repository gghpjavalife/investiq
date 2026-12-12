import { Injectable, inject } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import {
  ApplicationPreferences,
  DEFAULT_APPLICATION_PREFERENCES,
  isApplicationPreferences
} from '../model/application-preferences.models';

@Injectable()
export class SettingsStorageService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly database = 'investiq-local';
  private readonly storeName = 'settings';
  private readonly preferencesKey = 'application-preferences';

  async getPreferences(): Promise<ApplicationPreferences> {
    const stored = await this.store.get<unknown>(
      this.database,
      this.storeName,
      this.preferencesKey
    );
    if (stored === undefined) {
      return { ...DEFAULT_APPLICATION_PREFERENCES };
    }
    if (!isApplicationPreferences(stored)) {
      throw new Error('Saved application preferences are invalid.');
    }
    return this.copyPreferences(stored);
  }

  savePreferences(value: ApplicationPreferences): Promise<IDBValidKey> {
    if (!isApplicationPreferences(value)) {
      return Promise.reject(new Error('Application preferences are invalid.'));
    }
    return this.store.put(
      this.database,
      this.storeName,
      this.copyPreferences(value),
      this.preferencesKey
    );
  }

  private copyPreferences(value: ApplicationPreferences): ApplicationPreferences {
    return {
      inAppMarketExitAlertsEnabled: value.inAppMarketExitAlertsEnabled,
      emailAlertsEnabled: value.emailAlertsEnabled,
      whatsappAlertsEnabled: value.whatsappAlertsEnabled
    };
  }
}
