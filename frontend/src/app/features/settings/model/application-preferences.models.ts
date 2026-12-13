import { BrokerId } from '../../brokers/model/broker.models';

export interface BrokerProfilePreference {
  broker: BrokerId;
  active: boolean;
}

export interface ApplicationPreferences {
  inAppMarketExitAlertsEnabled: boolean;
  emailAlertsEnabled: boolean;
  whatsappAlertsEnabled: boolean;
  brokerCredentialStorageConsent: boolean;
  brokerProfiles: BrokerProfilePreference[];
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
  ]
};

const BROKER_IDS: readonly BrokerId[] = [
  'UPSTOX',
  'ZERODHA',
  'ANGEL_ONE',
  'DHAN',
  'CUSTOM'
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
  return typeof preferences['inAppMarketExitAlertsEnabled'] === 'boolean'
    && typeof preferences['emailAlertsEnabled'] === 'boolean'
    && typeof preferences['whatsappAlertsEnabled'] === 'boolean'
    && (consent === undefined || typeof consent === 'boolean')
    && (profiles === undefined || (
      Array.isArray(profiles)
      && profiles.every(isBrokerProfilePreference)
    ));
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
