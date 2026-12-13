import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import {
  ApplicationPreferences,
  DEFAULT_APPLICATION_PREFERENCES,
  isApplicationPreferences
} from '../model/application-preferences.models';

export interface SettingsPreferenceChange {
  readonly scopeKey: string;
  readonly revision: number;
}

@Injectable()
export class SettingsStorageService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly destroyRef = inject(DestroyRef);
  private readonly storeName = 'settings';
  private readonly preferencesKey = 'application-preferences';
  private readonly channel = this.createChangeChannel();
  private changeRevision = 0;
  readonly preferenceChanges = signal<SettingsPreferenceChange | null>(null);

  constructor() {
    if (this.channel === null) {
      return;
    }
    this.channel.onmessage = event => this.receiveChange(event.data);
    this.destroyRef.onDestroy(() => this.channel?.close());
  }

  async getPreferences(): Promise<ApplicationPreferences> {
    const stored = await this.store.get<unknown>(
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

  savePreferences(
    value: ApplicationPreferences,
    scopeKey: string
  ): Promise<IDBValidKey> {
    if (!isApplicationPreferences(value)) {
      return Promise.reject(new Error('Application preferences are invalid.'));
    }
    if (!this.isValidScopeKey(scopeKey)) {
      return Promise.reject(new Error('The authenticated preference scope is invalid.'));
    }
    return this.store.put(
      this.storeName,
      this.copyPreferences(value),
      this.preferencesKey
    ).then(key => {
      this.channel?.postMessage({ type: 'preferences-changed', scopeKey });
      return key;
    });
  }

  private copyPreferences(value: ApplicationPreferences): ApplicationPreferences {
    return {
      inAppMarketExitAlertsEnabled: value.inAppMarketExitAlertsEnabled,
      emailAlertsEnabled: value.emailAlertsEnabled,
      whatsappAlertsEnabled: value.whatsappAlertsEnabled,
      brokerCredentialStorageConsent:
        value.brokerCredentialStorageConsent ?? false,
      brokerProfiles: (value.brokerProfiles ?? DEFAULT_APPLICATION_PREFERENCES.brokerProfiles)
        .map(profile => ({ broker: profile.broker, active: profile.active })),
      aiProviderProfiles: (value.aiProviderProfiles
        ?? DEFAULT_APPLICATION_PREFERENCES.aiProviderProfiles ?? [])
        .map(profile => ({
          id: profile.id,
          providerId: profile.providerId,
          name: profile.name,
          model: profile.model,
          baseUrl: profile.baseUrl
        })),
      activeAiProviderProfileId: value.activeAiProviderProfileId ?? null
    };
  }

  private createChangeChannel(): BroadcastChannel | null {
    return typeof BroadcastChannel === 'undefined'
      ? null
      : new BroadcastChannel('investiq-settings-preferences');
  }

  private receiveChange(value: unknown): void {
    if (
      typeof value !== 'object'
      || value === null
      || !('type' in value)
      || value.type !== 'preferences-changed'
      || !('scopeKey' in value)
      || typeof value.scopeKey !== 'string'
      || !this.isValidScopeKey(value.scopeKey)
    ) {
      return;
    }
    this.preferenceChanges.set({
      scopeKey: value.scopeKey,
      revision: ++this.changeRevision
    });
  }

  private isValidScopeKey(scopeKey: string): boolean {
    return scopeKey === 'local' || /^account-[a-f0-9]{64}$/.test(scopeKey);
  }
}
