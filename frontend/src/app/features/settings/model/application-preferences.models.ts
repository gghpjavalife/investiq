import { BrokerId } from '../../brokers/model/broker.models';

export interface BrokerProfilePreference {
  broker: BrokerId;
  active: boolean;
}

export type AiProviderId =
  | 'GEMINI'
  | 'OPENAI'
  | 'ANTHROPIC'
  | 'GROQ'
  | 'TOGETHER_AI'
  | 'MISTRAL'
  | 'DEEPSEEK'
  | 'OPENROUTER'
  | 'XAI'
  | 'CEREBRAS'
  | 'CUSTOM_OPENAI_COMPATIBLE';

export interface AiProviderProfilePreference {
  id: string;
  providerId: AiProviderId;
  name: string;
  model: string;
  baseUrl: string;
}

export interface ApplicationPreferences {
  inAppMarketExitAlertsEnabled: boolean;
  emailAlertsEnabled: boolean;
  whatsappAlertsEnabled: boolean;
  brokerCredentialStorageConsent: boolean;
  brokerProfiles: BrokerProfilePreference[];
  aiProviderProfiles?: AiProviderProfilePreference[];
  activeAiProviderProfileId?: string | null;
}

export const DEFAULT_APPLICATION_PREFERENCES: ApplicationPreferences = {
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
};

const BROKER_IDS: readonly BrokerId[] = [
  'UPSTOX',
  'ZERODHA',
  'ANGEL_ONE',
  'DHAN',
  'CUSTOM'
];

export const AI_PROVIDER_IDS: readonly AiProviderId[] = [
  'GEMINI',
  'OPENAI',
  'ANTHROPIC',
  'GROQ',
  'TOGETHER_AI',
  'MISTRAL',
  'DEEPSEEK',
  'OPENROUTER',
  'XAI',
  'CEREBRAS',
  'CUSTOM_OPENAI_COMPATIBLE'
];

export function isApplicationPreferences(
  value: unknown
): value is ApplicationPreferences {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const preferences = value as Record<string, unknown>;
  const consent = preferences['brokerCredentialStorageConsent'];
  const profiles = preferences['brokerProfiles'];
  const aiProfiles = preferences['aiProviderProfiles'];
  const activeAiProfileId = preferences['activeAiProviderProfileId'];
  return typeof preferences['inAppMarketExitAlertsEnabled'] === 'boolean'
    && typeof preferences['emailAlertsEnabled'] === 'boolean'
    && typeof preferences['whatsappAlertsEnabled'] === 'boolean'
    && (consent === undefined || typeof consent === 'boolean')
    && (profiles === undefined || (
      Array.isArray(profiles)
      && profiles.every(isBrokerProfilePreference)
    ))
    && (aiProfiles === undefined || (
      Array.isArray(aiProfiles)
      && aiProfiles.every(isAiProviderProfilePreference)
    ))
    && (activeAiProfileId === undefined
      || activeAiProfileId === null
      || typeof activeAiProfileId === 'string');
}

function isBrokerProfilePreference(value: unknown): value is BrokerProfilePreference {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const profile = value as Record<string, unknown>;
  return typeof profile['broker'] === 'string'
    && BROKER_IDS.includes(profile['broker'] as BrokerId)
    && typeof profile['active'] === 'boolean';
}

function isAiProviderProfilePreference(
  value: unknown
): value is AiProviderProfilePreference {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const profile = value as Record<string, unknown>;
  return typeof profile['id'] === 'string'
    && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i
      .test(profile['id'])
    && typeof profile['providerId'] === 'string'
    && AI_PROVIDER_IDS.includes(profile['providerId'] as AiProviderId)
    && typeof profile['name'] === 'string'
    && profile['name'].length <= 80
    && typeof profile['model'] === 'string'
    && profile['model'].length <= 200
    && typeof profile['baseUrl'] === 'string'
    && profile['baseUrl'].length <= 2048;
}
