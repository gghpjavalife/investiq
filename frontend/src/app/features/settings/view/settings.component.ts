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
  AiProviderId,
  AiProviderProfilePreference,
  AI_PROVIDER_IDS,
  DEFAULT_APPLICATION_PREFERENCES
} from '../model/application-preferences.models';
import { SettingsStorageService } from '../service/settings-storage.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { AiCredentialStatus } from '../../intelligence/model/intelligence.models';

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

interface AiProviderDefinition {
  readonly id: AiProviderId;
  readonly name: string;
  readonly models: readonly string[];
  readonly guide?: string;
}

const AI_PROVIDER_DEFINITIONS: readonly AiProviderDefinition[] = [
  {
    id: 'GEMINI',
    name: 'Gemini',
    models: ['gemini-3.8-flash', 'gemini-2.5-flash', 'gemini-2.5-flash-lite'],
    guide: 'https://ai.google.dev/gemini-api/docs/api-key'
  },
  {
    id: 'OPENAI',
    name: 'OpenAI',
    models: ['gpt-4o-mini', 'gpt-4o', 'gpt-4.1-mini', 'gpt-4.1'],
    guide: 'https://platform.openai.com/api-keys'
  },
  {
    id: 'ANTHROPIC',
    name: 'Anthropic',
    models: [
      'claude-3-5-haiku-latest',
      'claude-3-7-sonnet-latest',
      'claude-sonnet-4-20250514'
    ],
    guide: 'https://console.anthropic.com/settings/keys'
  },
  {
    id: 'GROQ',
    name: 'Groq',
    models: [
      'llama-3.3-70b-versatile',
      'deepseek-r1-distill-llama-70b',
      'llama-3.1-8b-instant'
    ],
    guide: 'https://console.groq.com/keys'
  },
  {
    id: 'TOGETHER_AI',
    name: 'Together AI',
    models: [
      'meta-llama/Llama-3.3-70B-Instruct-Turbo',
      'meta-llama/Llama-3.1-8B-Instruct-Turbo',
      'Qwen/Qwen2.5-72B-Instruct-Turbo'
    ],
    guide: 'https://api.together.ai/settings/api-keys'
  },
  {
    id: 'MISTRAL',
    name: 'Mistral',
    models: ['mistral-small-latest', 'mistral-large-latest', 'open-mistral-nemo'],
    guide: 'https://console.mistral.ai/api-keys'
  },
  {
    id: 'DEEPSEEK',
    name: 'DeepSeek',
    models: ['deepseek-chat', 'deepseek-reasoner'],
    guide: 'https://platform.deepseek.com/api_keys'
  },
  {
    id: 'OPENROUTER',
    name: 'OpenRouter',
    models: [
      'openai/gpt-4o-mini',
      'anthropic/claude-3.5-sonnet',
      'google/gemini-2.5-flash'
    ],
    guide: 'https://openrouter.ai/keys'
  },
  {
    id: 'XAI',
    name: 'xAI',
    models: ['grok-3-mini', 'grok-3'],
    guide: 'https://console.x.ai/'
  },
  {
    id: 'CEREBRAS',
    name: 'Cerebras',
    models: ['llama-3.3-70b', 'qwen-3-32b', 'llama3.1-8b'],
    guide: 'https://cloud.cerebras.ai/platform'
  },
  {
    id: 'CUSTOM_OPENAI_COMPATIBLE',
    name: 'Custom OpenAI-compatible',
    models: []
  }
];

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
  private readonly intelligenceApi = inject(IntelligenceApiService);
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
  readonly aiCredentialStatuses = signal<Record<string, AiCredentialStatus>>({});
  readonly aiConfigurationLoading = signal(false);
  readonly aiConfigurationError = signal<string | null>(null);
  readonly aiConfigurationMessage = signal<string | null>(null);
  readonly aiConfigurationSaving = signal(false);
  readonly aiEditorOpen = signal(false);
  readonly editingAiProfileId = signal<string | null>(null);
  readonly aiProviderDefinitions = AI_PROVIDER_DEFINITIONS;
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
  readonly aiProviderForm = new FormGroup({
    providerId: new FormControl<AiProviderId>('GEMINI', { nonNullable: true }),
    name: new FormControl('', { nonNullable: true }),
    model: new FormControl('gemini-3.8-flash', {
      nonNullable: true,
      validators: [Validators.required, Validators.maxLength(200)]
    }),
    baseUrl: new FormControl('', { nonNullable: true, validators: [Validators.maxLength(2048)] }),
    apiKey: new FormControl('', {
      nonNullable: true,
      validators: [Validators.maxLength(16_384), Validators.pattern(/^[^\u0000-\u001F\u007F]*$/)]
    })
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
      void this.loadAiCredentialStatuses(
        scopeKey,
        generation,
        preferences.aiProviderProfiles ?? []
      );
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

  private async loadAiCredentialStatuses(
    scopeKey: string,
    generation: number,
    profiles: readonly AiProviderProfilePreference[]
  ): Promise<void> {
    this.aiConfigurationLoading.set(true);
    this.aiConfigurationError.set(null);
    if (scopeKey !== 'local') {
      this.aiCredentialStatuses.set({});
      this.aiConfigurationLoading.set(false);
      return;
    }
    try {
      const entries = await Promise.all(profiles.map(async profile => {
        const status = await firstValueFrom(
          this.intelligenceApi.credentialStatus(profile.id, profile.providerId)
        );
        return [profile.id, status] as const;
      }));
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiCredentialStatuses.set(Object.fromEntries(entries));
      }
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationError.set(
          'Could not load AI provider credential status from the local backend.'
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationLoading.set(false);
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
        await this.loadAiCredentialStatuses(
          scopeKey,
          generation,
          preferences.aiProviderProfiles ?? []
        );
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
        ? 'Settings saved. Stored broker credentials, tokens, and AI provider keys were removed from this device.'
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

  aiCredentialStatus(profile: AiProviderProfilePreference): AiCredentialStatus | undefined {
    return this.aiCredentialStatuses()[profile.id];
  }

  aiProviderName(providerId: AiProviderId): string {
    return AI_PROVIDER_DEFINITIONS.find(provider => provider.id === providerId)?.name
      ?? 'AI provider';
  }

  aiModelSuggestions(providerId: AiProviderId): readonly string[] {
    return AI_PROVIDER_DEFINITIONS.find(provider => provider.id === providerId)?.models
      ?? [];
  }

  aiProviderGuide(providerId: AiProviderId): string | undefined {
    return AI_PROVIDER_DEFINITIONS.find(provider => provider.id === providerId)?.guide;
  }

  isLocalCredentialScope(): boolean {
    return this.activeScopeKey === 'local';
  }

  canPersistAiCredentials(): boolean {
    return this.activeScopeKey === 'local' && this.canPersistBrokerCredentials();
  }

  openAiProviderEditor(profile?: AiProviderProfilePreference): void {
    this.aiConfigurationError.set(null);
    this.aiConfigurationMessage.set(null);
    this.editingAiProfileId.set(profile?.id ?? null);
    this.aiProviderForm.reset({
      providerId: profile?.providerId ?? 'GEMINI',
      name: profile?.providerId === 'CUSTOM_OPENAI_COMPATIBLE'
        ? profile.name
        : '',
      model: profile?.model ?? 'gemini-3.8-flash',
      baseUrl: profile?.baseUrl ?? '',
      apiKey: ''
    });
    this.aiEditorOpen.set(true);
  }

  closeAiProviderEditor(): void {
    this.aiEditorOpen.set(false);
    this.editingAiProfileId.set(null);
    this.aiProviderForm.reset({
      providerId: 'GEMINI',
      name: '',
      model: 'gemini-3.8-flash',
      baseUrl: '',
      apiKey: ''
    });
  }

  async saveAiProviderConfiguration(): Promise<void> {
    const scopeKey = this.activeScopeKey;
    const generation = this.scopeGeneration;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.aiConfigurationError.set(
        'AI provider settings require a verified account scope.'
      );
      return;
    }

    const raw = this.aiProviderForm.getRawValue();
    const providerId = raw.providerId;
    const definition = AI_PROVIDER_DEFINITIONS.find(item => item.id === providerId);
    const name = providerId === 'CUSTOM_OPENAI_COMPATIBLE'
      ? raw.name.trim()
      : definition?.name ?? '';
    const model = raw.model.trim();
    const baseUrl = providerId === 'CUSTOM_OPENAI_COMPATIBLE'
      ? raw.baseUrl.trim()
      : '';
    const apiKey = raw.apiKey.trim();
    const editingId = this.editingAiProfileId();
    const profileId = editingId ?? this.createAiConfigurationId();
    if (!profileId) {
      this.aiConfigurationError.set(
        'Secure random identifiers are unavailable in this browser.'
      );
      return;
    }
    if (!AI_PROVIDER_IDS.includes(providerId)
      || (providerId === 'CUSTOM_OPENAI_COMPATIBLE'
        && (name.length === 0 || name.length > 80))
      || model.length === 0
      || model.length > 200
      || !this.isValidAiBaseUrl(providerId, baseUrl)) {
      this.aiProviderForm.markAllAsTouched();
      this.aiConfigurationError.set(
        'Enter a provider name, model, and valid custom API base URL.'
      );
      return;
    }

    const existingProfiles = this.preferences().aiProviderProfiles ?? [];
    const duplicate = existingProfiles.some(profile =>
      profile.id !== profileId
      && (profile.providerId === providerId
        && (providerId !== 'CUSTOM_OPENAI_COMPATIBLE'
          || profile.name.toLocaleLowerCase() === name.toLocaleLowerCase()))
    );
    if (duplicate) {
      this.aiConfigurationError.set(
        'This provider already has a configuration. Edit the existing configuration.'
      );
      return;
    }
    if (apiKey && !this.form.controls.brokerCredentialStorageConsent.value) {
      this.aiConfigurationError.set(
        'Explicit encrypted-storage consent is required to save this API key. '
        + 'Use the Portfolio AI Thesis dialog for one-request-only use.'
      );
      return;
    }
    if (apiKey && !this.canPersistAiCredentials()) {
      this.aiConfigurationError.set(
        'AI credentials can be saved only in local mode with the encrypted vault enabled.'
      );
      return;
    }

    const previousProfile = existingProfiles.find(profile => profile.id === profileId);
    this.aiConfigurationSaving.set(true);
    this.aiConfigurationError.set(null);
    this.aiConfigurationMessage.set(null);
    try {
      if (previousProfile && previousProfile.providerId !== providerId && !apiKey) {
        const status = this.aiCredentialStatuses()[profileId];
        if (status?.configured || status?.expired) {
          await firstValueFrom(
            this.intelligenceApi.removeCredential(profileId, previousProfile.providerId)
          );
        }
      }

      const profile: AiProviderProfilePreference = {
        id: profileId,
        providerId,
        name,
        model,
        baseUrl
      };
      const profiles = [
        ...existingProfiles.filter(item => item.id !== profileId),
        profile
      ];
      const preferences: ApplicationPreferences = {
        ...this.preferences(),
        aiProviderProfiles: profiles,
        activeAiProviderProfileId:
          this.preferences().activeAiProviderProfileId ?? profileId,
        brokerCredentialStorageConsent: apiKey
          ? true
          : this.preferences().brokerCredentialStorageConsent
      };
      await this.storage.savePreferences(preferences, scopeKey);
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.preferences.set(preferences);

      if (apiKey) {
        const status = await firstValueFrom(this.intelligenceApi.saveCredential({
          configurationId: profileId,
          providerId,
          apiKey,
          consentToStoreCredentials: true
        }));
        if (!this.isCurrentScope(scopeKey, generation)) {
          return;
        }
        this.aiCredentialStatuses.update(current => ({
          ...current,
          [profileId]: status
        }));
        this.form.controls.brokerCredentialStorageConsent.setValue(true);
      } else if (previousProfile && previousProfile.providerId !== providerId) {
        this.aiCredentialStatuses.update(current => {
          const next = { ...current };
          delete next[profileId];
          return next;
        });
      }
      this.closeAiProviderEditor();
      this.aiConfigurationMessage.set(
        `${name} settings were saved. API keys are never returned to the browser.`
      );
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationError.set(
          'Could not save AI provider settings or encrypted credentials.'
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationSaving.set(false);
      }
    }
  }

  async removeAiProviderConfiguration(
    profile: AiProviderProfilePreference
  ): Promise<void> {
    const scopeKey = this.activeScopeKey;
    const generation = this.scopeGeneration;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      this.aiConfigurationError.set(
        'AI provider settings require a verified account scope.'
      );
      return;
    }
    this.aiConfigurationSaving.set(true);
    this.aiConfigurationError.set(null);
    this.aiConfigurationMessage.set(null);
    try {
      const status = this.aiCredentialStatuses()[profile.id];
      if (scopeKey === 'local' && (status?.configured || status?.expired)) {
        await firstValueFrom(
          this.intelligenceApi.removeCredential(profile.id, profile.providerId)
        );
      }
      const profiles = (this.preferences().aiProviderProfiles ?? [])
        .filter(item => item.id !== profile.id);
      const nextActiveId = this.preferences().activeAiProviderProfileId === profile.id
        ? profiles[0]?.id ?? null
        : this.preferences().activeAiProviderProfileId ?? null;
      const preferences: ApplicationPreferences = {
        ...this.preferences(),
        aiProviderProfiles: profiles,
        activeAiProviderProfileId: nextActiveId
      };
      await this.storage.savePreferences(preferences, scopeKey);
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.preferences.set(preferences);
      this.aiCredentialStatuses.update(current => {
        const next = { ...current };
        delete next[profile.id];
        return next;
      });
      this.aiConfigurationMessage.set(
        `${profile.name} settings and its encrypted API key were removed.`
      );
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationError.set(
          'Could not remove AI provider settings or encrypted credentials.'
        );
      }
    } finally {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.aiConfigurationSaving.set(false);
      }
    }
  }

  setActiveAiProviderProfile(profile: AiProviderProfilePreference): void {
    const scopeKey = this.activeScopeKey;
    if (scopeKey === null || scopeKey === undefined || !this.ready()) {
      return;
    }
    const preferences = {
      ...this.preferences(),
      activeAiProviderProfileId: profile.id
    };
    void this.storage.savePreferences(preferences, scopeKey).then(() => {
      if (this.activeScopeKey === scopeKey) {
        this.preferences.set(preferences);
        this.aiConfigurationMessage.set(`${profile.name} is selected in User Settings.`);
      }
    }).catch(() => {
      if (this.activeScopeKey === scopeKey) {
        this.aiConfigurationError.set('Could not save the selected AI provider.');
      }
    });
  }

  canPersistBrokerCredentials(): boolean {
    return !this.brokerConfigurationLoading()
      && this.brokerConfigurations().some(status => status.credentialStorageAvailable);
  }

  private createAiConfigurationId(): string | null {
    return typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : null;
  }

  private isValidAiBaseUrl(providerId: AiProviderId, baseUrl: string): boolean {
    if (providerId !== 'CUSTOM_OPENAI_COMPATIBLE') {
      return true;
    }
    try {
      const url = new URL(baseUrl);
      const localHost = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
      return (url.protocol === 'https:' || url.protocol === 'http:' && localHost)
        && !url.username
        && !url.password
        && !url.search
        && !url.hash;
    } catch {
      return false;
    }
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
    this.aiCredentialStatuses.set({});
    this.aiConfigurationLoading.set(scopeKey !== null);
    this.aiConfigurationError.set(null);
    this.aiConfigurationMessage.set(null);
    this.aiConfigurationSaving.set(false);
    this.aiEditorOpen.set(false);
    this.editingAiProfileId.set(null);
    this.aiProviderForm.reset({
      providerId: 'GEMINI',
      name: '',
      model: 'gemini-3.8-flash',
      baseUrl: '',
      apiKey: ''
    }, { emitEvent: false });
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
