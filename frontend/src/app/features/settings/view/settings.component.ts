import {
  ChangeDetectionStrategy,
  Component,
  effect,
  inject,
  signal
} from '@angular/core';
import {
  AbstractControl,
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  ValidationErrors,
  ValidatorFn,
  Validators
} from '@angular/forms';
import { Router } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { firstValueFrom } from 'rxjs';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import {
  BROKER_CONFIGURATION_DEFINITIONS,
  BROKER_CREDENTIAL_MAX_LENGTH,
  BROKER_CREDENTIAL_NON_WHITESPACE_PATTERN,
  BROKER_CREDENTIAL_SAFE_TEXT_PATTERN,
  BrokerConfigurationStatus,
  BrokerCallbackStatus,
  BrokerId,
  BrokerConfigurationDefinition,
  ConfigurableBrokerId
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
import { UserProfileSettingsApiService } from '../service/user-profile-settings-api.service';
import {
  DEFAULT_USER_PROFILE_SETTINGS,
  UserProfileSettings,
  UserProfileSettingsResponse
} from '../model/user-profile-settings.models';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { AiCredentialStatus } from '../../intelligence/model/intelligence.models';

type CredentialControls = Record<string, FormControl<string>>;

interface AiProviderDefinition {
  readonly id: AiProviderId;
  readonly name: string;
  readonly models: readonly string[];
  readonly guide?: string;
}

interface PhoneCountry {
  readonly name: string;
  readonly callingCode: string;
  readonly flag: string;
  readonly label: string;
}

const PHONE_COUNTRIES: readonly PhoneCountry[] = [
  ['India', '+91', '🇮🇳'],
  ['United States', '+1', '🇺🇸'],
  ['Canada', '+1', '🇨🇦'],
  ['United Kingdom', '+44', '🇬🇧'],
  ['Australia', '+61', '🇦🇺'],
  ['New Zealand', '+64', '🇳🇿'],
  ['Singapore', '+65', '🇸🇬'],
  ['United Arab Emirates', '+971', '🇦🇪'],
  ['Saudi Arabia', '+966', '🇸🇦'],
  ['Qatar', '+974', '🇶🇦'],
  ['Kuwait', '+965', '🇰🇼'],
  ['Oman', '+968', '🇴🇲'],
  ['Bahrain', '+973', '🇧🇭'],
  ['South Africa', '+27', '🇿🇦'],
  ['Nigeria', '+234', '🇳🇬'],
  ['Kenya', '+254', '🇰🇪'],
  ['Pakistan', '+92', '🇵🇰'],
  ['Bangladesh', '+880', '🇧🇩'],
  ['Sri Lanka', '+94', '🇱🇰'],
  ['Nepal', '+977', '🇳🇵'],
  ['Philippines', '+63', '🇵🇭'],
  ['Malaysia', '+60', '🇲🇾'],
  ['Indonesia', '+62', '🇮🇩'],
  ['Thailand', '+66', '🇹🇭'],
  ['Vietnam', '+84', '🇻🇳'],
  ['Japan', '+81', '🇯🇵'],
  ['South Korea', '+82', '🇰🇷'],
  ['China', '+86', '🇨🇳'],
  ['Hong Kong', '+852', '🇭🇰'],
  ['Taiwan', '+886', '🇹🇼'],
  ['Germany', '+49', '🇩🇪'],
  ['France', '+33', '🇫🇷'],
  ['Italy', '+39', '🇮🇹'],
  ['Spain', '+34', '🇪🇸'],
  ['Netherlands', '+31', '🇳🇱'],
  ['Belgium', '+32', '🇧🇪'],
  ['Switzerland', '+41', '🇨🇭'],
  ['Sweden', '+46', '🇸🇪'],
  ['Norway', '+47', '🇳🇴'],
  ['Denmark', '+45', '🇩🇰'],
  ['Finland', '+358', '🇫🇮'],
  ['Ireland', '+353', '🇮🇪'],
  ['Poland', '+48', '🇵🇱'],
  ['Portugal', '+351', '🇵🇹'],
  ['Greece', '+30', '🇬🇷'],
  ['Turkey', '+90', '🇹🇷'],
  ['Ukraine', '+380', '🇺🇦'],
  ['Brazil', '+55', '🇧🇷'],
  ['Mexico', '+52', '🇲🇽'],
  ['Argentina', '+54', '🇦🇷'],
  ['Chile', '+56', '🇨🇱'],
  ['Colombia', '+57', '🇨🇴'],
  ['Peru', '+51', '🇵🇪']
].map(([name, callingCode, flag]) => ({
  name,
  callingCode,
  flag,
  label: `${flag} ${name} (${callingCode})`
}));

const optionalEmailValidator: ValidatorFn = (
  control: AbstractControl<string>
): ValidationErrors | null => {
  const email = control.value.trim();
  if (!email) {
    return null;
  }
  const match = email.match(
    /^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)(?:\.(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?))+$/u
  );
  const localPart = email.split('@', 1)[0] ?? '';
  return email.length <= 254
    && match !== null
    && localPart.length <= 64
    && !localPart.startsWith('.')
    && !localPart.endsWith('.')
    && !localPart.includes('..')
    ? null
    : { email: true };
};

const AI_PROVIDER_DEFINITIONS: readonly AiProviderDefinition[] = [
  {
    id: 'GEMINI',
    name: 'Gemini',
    models: ['gemini-3.8-flash', 'gemini-2.5-flash', 'gemini-2.5-flash-lite'],
    guide: 'https://aistudio.google.com/app/apikey'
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
    guide: 'https://api.together.xyz/settings/api-keys'
  },
  {
    id: 'MISTRAL',
    name: 'Mistral',
    models: ['mistral-small-latest', 'mistral-large-latest', 'open-mistral-nemo'],
    guide: 'https://console.mistral.ai/api-keys/'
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
    guide: 'https://openrouter.ai/settings/keys'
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
    guide: 'https://cloud.cerebras.ai/'
  },
  {
    id: 'CUSTOM_OPENAI_COMPATIBLE',
    name: 'Custom OpenAI-compatible',
    models: []
  }
];

const credentialValidators = [
  Validators.required,
  Validators.maxLength(BROKER_CREDENTIAL_MAX_LENGTH),
  Validators.pattern(BROKER_CREDENTIAL_NON_WHITESPACE_PATTERN),
  Validators.pattern(BROKER_CREDENTIAL_SAFE_TEXT_PATTERN)
];

@Component({
  selector: 'app-settings',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.scss'
})
export class SettingsComponent {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly router = inject(Router);
  private readonly returnUrl =
    this.router.getCurrentNavigation()?.previousNavigation?.finalUrl?.toString()
      ?? '/dashboard';
  private readonly storage = inject(SettingsStorageService);
  private readonly brokersApi = inject(BrokersApiService);
  private readonly profileApi = inject(UserProfileSettingsApiService);
  private readonly intelligenceApi = inject(IntelligenceApiService);
  private readonly store = inject(Store);

  readonly activeTab = signal<'profile' | 'brokers' | 'ai'>('profile');
  readonly loading = signal(true);
  readonly ready = signal(false);
  readonly saving = signal(false);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly savedSuccessfully = signal(false);
  readonly savedMessage = signal<string | null>(null);
  readonly profileStorageStatus = signal<UserProfileSettingsResponse | null>(null);
  readonly phoneCountries = PHONE_COUNTRIES;
  readonly aiModelIsCustom = signal(false);
  readonly aiApiKeyVisible = signal(false);
  readonly visibleBrokerCredentialFields = signal<Record<string, boolean>>({});
  readonly editingBrokerConfigurations = signal<
    Partial<Record<ConfigurableBrokerId, boolean>>
  >({});
  readonly copiedCallbackFor = signal<ConfigurableBrokerId | null>(null);
  readonly callbackCopyErrorFor = signal<ConfigurableBrokerId | null>(null);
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
    BROKER_CONFIGURATION_DEFINITIONS.UPSTOX,
    BROKER_CONFIGURATION_DEFINITIONS.ZERODHA,
    BROKER_CONFIGURATION_DEFINITIONS.ANGEL_ONE,
    BROKER_CONFIGURATION_DEFINITIONS.DHAN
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
  readonly profileForm = new FormGroup({
    name: new FormControl('', {
      nonNullable: true
    }),
    email: new FormControl('', {
      nonNullable: true,
      validators: [Validators.maxLength(254), optionalEmailValidator]
    }),
    phoneCountry: new FormControl('India', {
      nonNullable: true,
      validators: [Validators.required]
    }),
    phoneNationalNumber: new FormControl('', {
      nonNullable: true,
      validators: [Validators.maxLength(10), Validators.pattern(/^\d{10}$/)]
    })
  });
  readonly aiProviderForm = new FormGroup({
    providerId: new FormControl<AiProviderId>('GEMINI', { nonNullable: true }),
    name: new FormControl('', {
      nonNullable: true,
      validators: [Validators.maxLength(80)]
    }),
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

      const previousScope = this.activeScopeKey;
      if (previousScope && previousScope !== scopeKey) {
        this.storage.clearSessionOnlyProfile(previousScope);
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
      const [preferences, profileStatus] = await Promise.all([
        this.storage.getPreferences(),
        firstValueFrom(this.profileApi.load())
      ]);
      if (!this.isCurrentScope(scopeKey, generation)) {
        return;
      }
      this.profileStorageStatus.set(profileStatus);
      this.profileForm.setValue(this.profileValues(profileStatus, scopeKey));
      this.preferences.set(preferences);
      this.setPreferenceFormValues(preferences);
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
    if (this.profileForm.invalid) {
      this.profileForm.markAllAsTouched();
      this.error.set('Correct the highlighted profile fields before saving.');
      return;
    }

    const generation = this.scopeGeneration;
    const preferences: ApplicationPreferences = {
      ...this.preferences(),
      ...this.form.getRawValue()
    };
    const profile: UserProfileSettings = this.profileForm.getRawValue();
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
        this.storage.setSessionOnlyProfile(profile, scopeKey);
        this.profileStorageStatus.update(current => ({
          ...(current ?? {
            ...DEFAULT_USER_PROFILE_SETTINGS,
            credentialStorageAvailable: true,
            stored: false
          }),
          ...profile,
          stored: false
        }));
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
        const profileStatus = await firstValueFrom(this.profileApi.save(
          profile,
          preferences.brokerCredentialStorageConsent,
          scopeKey
        ));
        if (!this.isCurrentScope(scopeKey, generation)) {
          return;
        }
        this.profileStorageStatus.update(current => ({
          ...(current ?? {
            ...DEFAULT_USER_PROFILE_SETTINGS,
            credentialStorageAvailable: profileStatus.credentialStorageAvailable,
            stored: false
          }),
          ...profile,
          credentialStorageAvailable: profileStatus.credentialStorageAvailable,
          stored: profileStatus.stored
        }));
        if (preferences.brokerCredentialStorageConsent && profileStatus.stored) {
          this.storage.clearSessionOnlyProfile(scopeKey);
        } else {
          this.storage.setSessionOnlyProfile(profile, scopeKey);
        }
      }
      this.ready.set(true);
      this.stale.set(false);
      this.savedMessage.set(
        'Settings saved successfully. Your profile, broker preferences, and AI provider settings are up to date. '
        + (
          preferences.brokerCredentialStorageConsent
            ? 'Confidential fields are encrypted for future sessions.'
            : 'Confidential fields remain session-only and will need to be entered again in a future session.'
        )
      );
      this.savedSuccessfully.set(true);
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
      this.closeBrokerConfigurationEditor(broker.id);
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
      this.closeBrokerConfigurationEditor(broker.id);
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

  brokerConfigurationDetailMessage(
    status: BrokerConfigurationStatus
  ): string | null {
    const message = status.message.trim();
    return ['not configured', 'configuration saved', 'saved']
      .includes(message.toLocaleLowerCase())
      ? null
      : message || null;
  }

  isBrokerConfigurationEditing(broker: ConfigurableBrokerId): boolean {
    return this.editingBrokerConfigurations()[broker] ?? false;
  }

  openBrokerConfigurationEditor(broker: BrokerConfigurationDefinition): void {
    this.credentialForms[broker.id].reset();
    this.clearBrokerCredentialVisibility(broker.id);
    this.editingBrokerConfigurations.update(current => ({
      ...current,
      [broker.id]: true
    }));
    this.brokerConfigurationError.set(null);
    this.brokerConfigurationMessage.set(null);
  }

  cancelBrokerConfigurationEdit(broker: BrokerConfigurationDefinition): void {
    this.credentialForms[broker.id].reset();
    this.closeBrokerConfigurationEditor(broker.id);
  }

  private closeBrokerConfigurationEditor(broker: ConfigurableBrokerId): void {
    this.editingBrokerConfigurations.update(current => ({
      ...current,
      [broker]: false
    }));
    this.clearBrokerCredentialVisibility(broker);
  }

  private clearBrokerCredentialVisibility(broker: ConfigurableBrokerId): void {
    const prefix = `${broker}.`;
    this.visibleBrokerCredentialFields.update(current =>
      Object.fromEntries(
        Object.entries(current).filter(([field]) => !field.startsWith(prefix))
      )
    );
  }

  callbackStatusLabel(status: BrokerCallbackStatus): string {
    return {
      AVAILABLE: 'Available',
      MISSING: 'Missing',
      INVALID: 'Invalid',
      NOT_APPLICABLE: 'Not applicable'
    }[status];
  }

  callbackRegistrationTarget(broker: BrokerId): string {
    switch (broker) {
      case 'UPSTOX':
        return 'Upstox Developer App';
      case 'ZERODHA':
        return 'Zerodha Kite Connect app';
      case 'DHAN':
        return 'Dhan developer app';
      case 'ANGEL_ONE':
        return 'broker app';
    }
  }

  async copyCallbackUrl(broker: BrokerConfigurationDefinition): Promise<void> {
    this.copiedCallbackFor.set(null);
    this.callbackCopyErrorFor.set(null);
    const status = this.configurationStatus(broker.id);
    if (status?.callbackStatus !== 'AVAILABLE' || !status.callbackUrl) {
      this.callbackCopyErrorFor.set(broker.id);
      return;
    }

    try {
      if (typeof navigator.clipboard?.writeText !== 'function') {
        throw new Error('Clipboard access is unavailable.');
      }
      await navigator.clipboard.writeText(status.callbackUrl);
      this.copiedCallbackFor.set(broker.id);
    } catch {
      this.callbackCopyErrorFor.set(broker.id);
    }
  }

  aiCredentialStatus(profile: AiProviderProfilePreference): AiCredentialStatus | undefined {
    return this.aiCredentialStatuses()[profile.id];
  }

  aiCredentialStatusLabel(profile: AiProviderProfilePreference): string {
    const status = this.aiCredentialStatus(profile);
    if (status?.expired) {
      return 'Saved API key expired';
    }
    if (status?.configured) {
      return status.credentialStorageAvailable
        ? 'Configured · Saved securely'
        : 'Configured · Secure storage unavailable';
    }
    return status
      ? 'Not configured'
      : this.isLocalCredentialScope()
        ? 'Credential status has not been verified.'
        : 'Encrypted credentials are disabled for this account mode.';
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
    const models = this.aiModelSuggestions(profile?.providerId ?? 'GEMINI');
    this.aiModelIsCustom.set(
      profile !== undefined && !models.includes(profile.model)
    );
    this.aiApiKeyVisible.set(false);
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
    this.aiModelIsCustom.set(false);
    this.aiApiKeyVisible.set(false);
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
        + 'Portfolio AI Thesis is currently paused.'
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

  closeSettings(): void {
    const destination = this.returnUrl === '/settings' ? '/dashboard' : this.returnUrl;
    void this.router.navigateByUrl(destination);
  }

  discardChanges(): void {
    const scopeKey = this.activeScopeKey;
    if (scopeKey === null || scopeKey === undefined || !this.ready() || this.saving()) {
      return;
    }

    this.profileForm.reset(
      this.profileValues(this.profileStorageStatus(), scopeKey),
      { emitEvent: false }
    );
    this.setPreferenceFormValues(this.preferences());
    this.clearCredentialForms();
    this.closeAiProviderEditor();
    this.error.set(null);
    this.stale.set(false);
    this.message.set(null);
    this.savedSuccessfully.set(false);
    this.savedMessage.set(null);
    this.brokerConfigurationError.set(null);
    this.brokerConfigurationMessage.set(null);
    this.aiConfigurationError.set(null);
    this.aiConfigurationMessage.set(null);
  }

  private profileValues(
    profileStatus: UserProfileSettingsResponse | null,
    scopeKey: string
  ): UserProfileSettings {
    return profileStatus?.stored
      ? {
        name: profileStatus.name,
        email: profileStatus.email,
        phoneCountry: profileStatus.phoneCountry,
        phoneNationalNumber: profileStatus.phoneNationalNumber
      }
      : this.storage.getSessionOnlyProfile(scopeKey) ?? DEFAULT_USER_PROFILE_SETTINGS;
  }

  private setPreferenceFormValues(preferences: ApplicationPreferences): void {
    this.form.reset({
      inAppMarketExitAlertsEnabled: preferences.inAppMarketExitAlertsEnabled,
      emailAlertsEnabled: preferences.emailAlertsEnabled,
      whatsappAlertsEnabled: preferences.whatsappAlertsEnabled,
      brokerCredentialStorageConsent: preferences.brokerCredentialStorageConsent
    }, { emitEvent: false });
  }

  isBrokerCredentialVisible(broker: BrokerId, field: string): boolean {
    return this.visibleBrokerCredentialFields()[`${broker}.${field}`] ?? false;
  }

  toggleBrokerCredentialVisibility(broker: BrokerId, field: string): void {
    const key = `${broker}.${field}`;
    this.visibleBrokerCredentialFields.update(current => ({
      ...current,
      [key]: !current[key]
    }));
  }

  setAiModelSelection(event: Event): void {
    const selection = (event.target as HTMLSelectElement).value;
    const custom = selection === 'Other';
    this.aiModelIsCustom.set(custom);
    if (!custom) {
      this.aiProviderForm.controls.model.setValue(selection);
    } else if (this.aiModelSuggestions(
      this.aiProviderForm.controls.providerId.value
    ).includes(this.aiProviderForm.controls.model.value)) {
      this.aiProviderForm.controls.model.setValue('');
    }
  }

  onSettingsTabKeydown(
    event: KeyboardEvent,
    currentTab: 'profile' | 'brokers' | 'ai'
  ): void {
    const tabs = ['profile', 'brokers', 'ai'] as const;
    const currentIndex = tabs.indexOf(currentTab);
    let nextIndex: number;
    switch (event.key) {
      case 'ArrowRight':
        nextIndex = (currentIndex + 1) % tabs.length;
        break;
      case 'ArrowLeft':
        nextIndex = (currentIndex + tabs.length - 1) % tabs.length;
        break;
      case 'Home':
        nextIndex = 0;
        break;
      case 'End':
        nextIndex = tabs.length - 1;
        break;
      default:
        return;
    }

    event.preventDefault();
    const nextTab = tabs[nextIndex];
    this.activeTab.set(nextTab);
    (event.currentTarget as HTMLElement).parentElement
      ?.querySelector<HTMLButtonElement>(`#${nextTab}-tab`)
      ?.focus();
  }

  onAiProviderChange(): void {
    const models = this.aiModelSuggestions(
      this.aiProviderForm.controls.providerId.value
    );
    this.aiProviderForm.controls.model.setValue(models[0] ?? '');
    this.aiModelIsCustom.set(models.length === 0);
    this.aiProviderForm.controls.baseUrl.setValue('');
    this.aiProviderForm.controls.name.setValue('');
    this.aiApiKeyVisible.set(false);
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
    this.editingBrokerConfigurations.set({});
    this.visibleBrokerCredentialFields.set({});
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
    this.activeTab.set('profile');
    this.savedSuccessfully.set(false);
    this.savedMessage.set(null);
    this.profileStorageStatus.set(null);
    this.profileForm.reset(DEFAULT_USER_PROFILE_SETTINGS, { emitEvent: false });
    this.visibleBrokerCredentialFields.set({});
    this.editingBrokerConfigurations.set({});
    this.copiedCallbackFor.set(null);
    this.callbackCopyErrorFor.set(null);
    this.aiApiKeyVisible.set(false);
    this.aiModelIsCustom.set(false);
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
