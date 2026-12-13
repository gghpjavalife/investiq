import { DestroyRef, Injectable, effect, inject, signal } from '@angular/core';
import {
  AUTHENTICATION,
  AuthenticationState
} from '../../../core/auth/authentication';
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

export interface SessionOnlyUserProfile {
  readonly name: string;
  readonly email: string;
  readonly phoneCountry: string;
  readonly phoneNationalNumber: string;
}

@Injectable()
export class SettingsStorageService {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly destroyRef = inject(DestroyRef);
  private readonly storeName = 'settings';
  private readonly preferencesKey = 'application-preferences';
  private readonly channel = this.createChangeChannel();
  private changeRevision = 0;
  private activeSessionScope: string | null;
  private readonly sessionProfiles = new Map<string, SessionOnlyUserProfile>();
  readonly preferenceChanges = signal<SettingsPreferenceChange | null>(null);

  constructor() {
    this.activeSessionScope = this.scopeKey(this.authentication.state());
    effect(() => {
      const currentScope = this.scopeKey(this.authentication.state());
      if (currentScope !== this.activeSessionScope) {
        this.sessionProfiles.clear();
        this.activeSessionScope = currentScope;
      }
    });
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

  setSessionOnlyProfile(
    profile: SessionOnlyUserProfile,
    scopeKey: string
  ): void {
    if (!this.isValidScopeKey(scopeKey)) {
      throw new Error('The authenticated profile scope is invalid.');
    }
    this.sessionProfiles.set(scopeKey, { ...profile });
  }

  getSessionOnlyProfile(scopeKey: string): SessionOnlyUserProfile | null {
    if (!this.isValidScopeKey(scopeKey)) {
      throw new Error('The authenticated profile scope is invalid.');
    }
    const profile = this.sessionProfiles.get(scopeKey);
    return profile === undefined ? null : { ...profile };
  }

  clearSessionOnlyProfile(scopeKey: string): void {
    if (!this.isValidScopeKey(scopeKey)) {
      throw new Error('The authenticated profile scope is invalid.');
    }
    this.sessionProfiles.delete(scopeKey);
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

  private scopeKey(state: AuthenticationState): string | null {
    if (
      state.status !== 'authenticated'
      || !state.authenticated
      || state.storageScope === null
    ) {
      return null;
    }
    return state.storageScope.kind === 'local'
      ? 'local'
      : state.storageScope.id;
  }
}
