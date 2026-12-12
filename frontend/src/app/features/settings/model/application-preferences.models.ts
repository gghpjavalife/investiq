export interface ApplicationPreferences {
  inAppMarketExitAlertsEnabled: boolean;
  emailAlertsEnabled: boolean;
  whatsappAlertsEnabled: boolean;
}

export const DEFAULT_APPLICATION_PREFERENCES: ApplicationPreferences = {
  inAppMarketExitAlertsEnabled: true,
  emailAlertsEnabled: false,
  whatsappAlertsEnabled: false
};

export function isApplicationPreferences(
  value: unknown
): value is ApplicationPreferences {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const preferences = value as Record<string, unknown>;
  return typeof preferences['inAppMarketExitAlertsEnabled'] === 'boolean'
    && typeof preferences['emailAlertsEnabled'] === 'boolean'
    && typeof preferences['whatsappAlertsEnabled'] === 'boolean';
}
