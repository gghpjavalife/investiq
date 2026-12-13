import { ChangeDetectionStrategy, Component, effect, inject, signal } from '@angular/core';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators
} from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { Store } from '@ngrx/store';
import { firstValueFrom } from 'rxjs';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import {
  BrokerConfigurationStatus,
  BrokerId
} from '../../brokers/model/broker.models';
import { loadBrokers } from '../../brokers/store/brokers.actions';
import {
  ApplicationPreferences,
  DEFAULT_APPLICATION_PREFERENCES
} from '../model/application-preferences.models';
import { SettingsStorageService } from '../service/settings-storage.service';

type ConfigurableBrokerId = Exclude<BrokerId, 'CUSTOM'>;
type CredentialControls = Record<string, FormControl<string>>;

interface BrokerCredentialField {
  readonly name: string;
  readonly label: string;
  readonly help: string;
  readonly secret: boolean;
}

interface BrokerConfigurationDefinition {
  readonly id: ConfigurableBrokerId;
  readonly name: string;
  readonly guide: string;
  readonly fields: readonly BrokerCredentialField[];
}

const credentialValidators = [
  Validators.required,
  Validators.maxLength(16_384),
  Validators.pattern(/\S/),
  Validators.pattern(/^[^\u0000-\u001F\u007F]+$/)
];

@Component({
  selector: 'app-settings',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule,
    RouterLink,
    MatButtonModule,
    MatCardModule,
    MatCheckboxModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.scss'
})
export class SettingsComponent {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly storage = inject(SettingsStorageService);
  private readonly brokersApi = inject(BrokersApiService);
  private readonly store = inject(Store);

  readonly loading = signal(true);
  readonly ready = signal(false);
  readonly saving = signal(false);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly brokerConfigurationError = signal<string | null>(null);
  readonly brokerConfigurationMessage = signal<string | null>(null);
  readonly brokerConfigurations = signal<BrokerConfigurationStatus[]>([]);
  readonly brokerConfigurationLoading = signal(true);
  readonly configurationSaving = signal<ConfigurableBrokerId | null>(null);
  readonly preferences = signal<ApplicationPreferences>({
    ...DEFAULT_APPLICATION_PREFERENCES,
    brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
      profile => ({ ...profile })
    )
  });
  readonly configurationDefinitions: readonly BrokerConfigurationDefinition[] = [
    {
      id: 'UPSTOX',
      name: 'Upstox',
      guide: 'https://upstox.com/developer/api-documentation/authentication/',
      fields: [
        {
          name: 'api_key',
          label: 'API key',
          help: 'Identifies your Upstox developer app during OAuth sign-in.',
          secret: true
        },
        {
          name: 'api_secret',
          label: 'API secret',
          help: 'Proves your app identity during authorization-code exchange.',
          secret: true
        }
      ]
    },
    {
      id: 'ZERODHA',
      name: 'Zerodha',
      guide: 'https://kite.trade/docs/connect/v3/user/',
      fields: [
        {
          name: 'api_key',
          label: 'API key',
          help: 'Identifies your Kite Connect app on the Zerodha login page.',
          secret: true
        },
        {
          name: 'api_secret',
          label: 'API secret',
          help: 'Verifies your app when Zerodha exchanges the request token.',
          secret: true
        }
      ]
    },
    {
      id: 'ANGEL_ONE',
      name: 'Angel One',
      guide: 'https://smartapi.angelone.in/',
      fields: [
        {
          name: 'api_key',
          label: 'API key',
          help: 'Identifies the SmartAPI application used to request broker data.',
          secret: true
        },
        {
          name: 'client_id',
          label: 'Client ID',
          help: 'Your Angel One trading account client ID.',
          secret: false
        },
        {
          name: 'password',
          label: 'Password',
          help: 'Your Angel One account password.',
          secret: true
        },
        {
          name: 'totp_secret',
          label: 'TOTP secret',
          help: 'Used to generate the time-based one-time password during sign-in.',
          secret: true
        }
      ]
    },
    {
      id: 'DHAN',
      name: 'Dhan',
      guide: 'https://dhanhq.co/docs/v2/authentication/',
      fields: [
        {
          name: 'client_id',
          label: 'Client ID',
          help: 'Your Dhan trading account client ID.',
          secret: false
        },
        {
          name: 'api_key',
          label: 'API key',
          help: 'Identifies the Dhan API application linked to your account.',
          secret: true
        },
        {
          name: 'api_secret',
          label: 'API secret',
          help: 'The secret paired with your Dhan API key to create an authorization session.',
          secret: true
        }
      ]
    }
  ];
  readonly credentialForms: Record<
    ConfigurableBrokerId,
    FormGroup<CredentialControls>
  > = {
    UPSTOX: this.createCredentialForm('api_key', 'api_secret'),
    ZERODHA: this.createCredentialForm('api_key', 'api_secret'),
    ANGEL_ONE: this.createCredentialForm(
      'api_key',
      'client_id',
      'password',
      'totp_secret'
    ),
    DHAN: this.createCredentialForm('client_id', 'api_key', 'api_secret')
  };
  readonly form = new FormGroup({
    inAppMarketExitAlertsEnabled: new FormControl(true, { nonNullable: true }),
    emailAlertsEnabled: new FormControl(false, { nonNullable: true }),
    whatsappAlertsEnabled: new FormControl(false, { nonNullable: true }),
    brokerCredentialStorageConsent: new FormControl(false, { nonNullable: true })
  });

  private activeScopeKey: string | null | undefined;
  private scopeGeneration = 0;
  private observedPreferenceRevision = 0;

  constructor() {
    effect(() => {
      const scopeKey = this.scopeKey(this.authentication.state());
      const preferenceChange = this.storage.preferenceChanges();
      if (scopeKey === this.activeScopeKey) {
        if (
          scopeKey !== null
          && preferenceChange?.scopeKey === scopeKey
          && preferenceChange.revision !== this.observedPreferenceRevision
        ) {
          this.observedPreferenceRevision = preferenceChange.revision;
          const generation = ++this.scopeGeneration;
          this.resetForScope(scopeKey);
          void this.loadForScope(scopeKey, generation);
        }
        return;
      }

      this.activeScopeKey = scopeKey;
      this.observedPreferenceRevision =
        preferenceChange?.scopeKey === scopeKey
          ? preferenceChange.revision
          : 0;
      const generation = ++this.scopeGeneration;
      this.resetForScope(scopeKey);
      if (scopeKey !== null) {
        void this.loadForScope(scopeKey, generation);
      }
    });
  }

  private async loadForScope(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    try {
      const preferences = await this.storage.getPreferences();
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.preferences.set(preferences);
      this.form.setValue({
        inAppMarketExitAlertsEnabled: preferences.inAppMarketExitAlertsEnabled,
        emailAlertsEnabled: preferences.emailAlertsEnabled,
        whatsappAlertsEnabled: preferences.whatsappAlertsEnabled,
        brokerCredentialStorageConsent:
          preferences.brokerCredentialStorageConsent
      });
      this.ready.set(true);
      void this.loadBrokerConfigurations(scopeKey, generation);
    } catch (error: unknown) {
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.error.set(
        error instanceof Error ? error.message : 'Could not load local settings.'
      );
      this.brokerConfigurationLoading.set(false);
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.loading.set(false);
      }
    }
  }

  private async loadBrokerConfigurations(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    this.brokerConfigurationLoading.set(true);
    this.brokerConfigurationError.set(null);
    try {
      const statuses = await firstValueFrom(this.brokersApi.listConfigurations());
      if (this.isCurrentScope(scopeKey, generation)) {
        this.brokerConfigurations.set(statuses);
      }
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.brokerConfigurationError.set(
          'Could not load broker configuration status from the backend.'
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.brokerConfigurationLoading.set(false);
      }
    }
  }

  async save(): Promise<void> {
    const scopeKey = this.activeScopeKey;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.error.set('Settings are unavailable without a verified storage scope.');
      return;
    }

    const generation = this.scopeGeneration;
    const preferences: ApplicationPreferences = {
      ...this.preferences(),
      ...this.form.getRawValue()
    };
    const consentWithdrawalRequested = !preferences.brokerCredentialStorageConsent
      && (
        this.preferences().brokerCredentialStorageConsent
        || this.brokerConfigurations().some(status => status.configured)
      );
    if (
      consentWithdrawalRequested
      && (this.brokerConfigurationLoading() || this.brokerConfigurationError())
    ) {
      this.error.set(
        'Broker configuration status could not be verified; consent was not withdrawn.'
      );
      return;
    }
    const withdrawingConsent = consentWithdrawalRequested
      && this.brokerConfigurations().some(status => status.credentialStorageAvailable);
    this.saving.set(true);
    this.error.set(null);
    this.message.set(null);
    try {
      if (withdrawingConsent) {
        await this.storage.savePreferences(preferences, scopeKey);
        if (!this.isCurrentScope(scopeKey, generation)) {
          return;
        }
        this.preferences.set(preferences);
        const statuses = await firstValueFrom(
          this.brokersApi.withdrawConfigurationConsent()
        );
        if (!this.isCurrentScope(scopeKey, generation)) {
          return;
        }
        this.brokerConfigurations.set(statuses);
        this.clearCredentialForms();
        this.store.dispatch(loadBrokers());
      }
      if (!withdrawingConsent) {
        await this.storage.savePreferences(preferences, scopeKey);
        if (!this.isCurrentScope(scopeKey, generation)) {
          return;
        }
        this.preferences.set(preferences);
      }
      this.ready.set(true);
      this.stale.set(false);
      this.message.set(withdrawingConsent
        ? 'Settings saved. Stored broker credentials and tokens were removed from this device.'
        : 'Settings saved in this browser.');
    } catch (error: unknown) {
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.error.set(
        withdrawingConsent
          ? 'Consent is off, but stored broker credentials could not be removed. Retry to finish withdrawal.'
          : error instanceof Error ? error.message : 'Could not save settings.'
      );
      this.stale.set(false);
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.saving.set(false);
      }
    }
  }

  async saveBrokerConfiguration(
    broker: BrokerConfigurationDefinition
  ): Promise<void> {
    const scopeKey = this.activeScopeKey;
    const generation = this.scopeGeneration;
    const form = this.credentialForms[broker.id];
    const status = this.configurationStatus(broker.id);
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.brokerConfigurationError.set(
        'Broker configuration requires a verified account scope.'
      );
      return;
    }
    if (!this.form.controls.brokerCredentialStorageConsent.value) {
      this.brokerConfigurationError.set(
        'Save explicit encrypted-storage consent before storing credentials.'
      );
      return;
    }
    if (!status?.credentialStorageAvailable) {
      this.brokerConfigurationError.set(
        'The encrypted broker vault is available only in local mode and must be enabled.'
      );
      return;
    }
    if (form.invalid) {
      form.markAllAsTouched();
      this.brokerConfigurationError.set(
        'Enter every required broker field using valid values.'
      );
      return;
    }

    this.configurationSaving.set(broker.id);
    this.brokerConfigurationError.set(null);
    this.brokerConfigurationMessage.set(null);
    const preferences: ApplicationPreferences = {
      ...this.preferences(),
      brokerCredentialStorageConsent: true
    };
    try {
      await this.storage.savePreferences(preferences, scopeKey);
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.preferences.set(preferences);
      this.form.controls.brokerCredentialStorageConsent.setValue(true);
      const saved = await firstValueFrom(this.brokersApi.saveConfiguration(
        broker.id,
        form.getRawValue(),
        true
      ));
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.updateBrokerConfiguration(saved);
      form.reset();
      this.store.dispatch(loadBrokers());
      this.brokerConfigurationMessage.set(
        `${broker.name} configuration was saved in the encrypted local vault.`
      );
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.brokerConfigurationError.set(
          'Could not save broker configuration. Verify the fields and encrypted local vault.'
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.configurationSaving.set(null);
      }
    }
  }

  async removeBrokerConfiguration(
    broker: BrokerConfigurationDefinition
  ): Promise<void> {
    const scopeKey = this.activeScopeKey;
    const generation = this.scopeGeneration;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.brokerConfigurationError.set(
        'Broker configuration requires a verified account scope.'
      );
      return;
    }
    this.configurationSaving.set(broker.id);
    this.brokerConfigurationError.set(null);
    this.brokerConfigurationMessage.set(null);
    try {
      const removed = await firstValueFrom(
        this.brokersApi.removeConfiguration(broker.id)
      );
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.updateBrokerConfiguration(removed);
      this.credentialForms[broker.id].reset();
      this.store.dispatch(loadBrokers());
      this.brokerConfigurationMessage.set(
        `${broker.name} configuration and local authorization tokens were removed.`
      );
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.brokerConfigurationError.set(
          `Could not remove ${broker.name} configuration from the encrypted local vault.`
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.configurationSaving.set(null);
      }
    }
  }

  configurationStatus(broker: BrokerId): BrokerConfigurationStatus | undefined {
    return this.brokerConfigurations().find(status => status.broker === broker);
  }

  canPersistBrokerCredentials(): boolean {
    return !this.brokerConfigurationLoading()
      && this.brokerConfigurations().some(status => status.credentialStorageAvailable);
  }

  private updateBrokerConfiguration(status: BrokerConfigurationStatus): void {
    this.brokerConfigurations.update(current => [
      ...current.filter(item => item.broker !== status.broker),
      status
    ]);
  }

  private clearCredentialForms(): void {
    Object.values(this.credentialForms).forEach(form => form.reset());
  }

  private createCredentialForm(...fields: string[]): FormGroup<CredentialControls> {
    const controls: CredentialControls = {};
    for (const field of fields) {
      controls[field] = new FormControl('', {
        nonNullable: true,
        validators: credentialValidators
      });
    }
    return new FormGroup(controls);
  }

  private resetForScope(scopeKey: string | null): void {
    this.form.reset({
      inAppMarketExitAlertsEnabled:
        DEFAULT_APPLICATION_PREFERENCES.inAppMarketExitAlertsEnabled,
      emailAlertsEnabled: DEFAULT_APPLICATION_PREFERENCES.emailAlertsEnabled,
      whatsappAlertsEnabled: DEFAULT_APPLICATION_PREFERENCES.whatsappAlertsEnabled,
      brokerCredentialStorageConsent:
        DEFAULT_APPLICATION_PREFERENCES.brokerCredentialStorageConsent
    }, { emitEvent: false });
    this.preferences.set({
      ...DEFAULT_APPLICATION_PREFERENCES,
      brokerProfiles: DEFAULT_APPLICATION_PREFERENCES.brokerProfiles.map(
        profile => ({ ...profile })
      )
    });
    this.clearCredentialForms();
    this.brokerConfigurations.set([]);
    this.brokerConfigurationLoading.set(scopeKey !== null);
    this.brokerConfigurationError.set(null);
    this.brokerConfigurationMessage.set(null);
    this.loading.set(scopeKey !== null);
    this.ready.set(false);
    this.saving.set(false);
    this.error.set(null);
    this.stale.set(false);
    this.message.set(null);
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

  private isCurrentScope(scopeKey: string, generation: number): boolean {
    return this.scopeGeneration === generation
      && this.activeScopeKey === scopeKey
      && this.scopeKey(this.authentication.state()) === scopeKey;
  }
}
