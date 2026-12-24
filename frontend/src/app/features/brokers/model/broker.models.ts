import type { HoldingResearchDetails } from '../../portfolio/model/portfolio.models';

export type BrokerId = 'UPSTOX' | 'ZERODHA' | 'ANGEL_ONE' | 'DHAN';
export type ConfigurableBrokerId = BrokerId;
export type BrokerCapability = 'ACCOUNT' | 'HOLDINGS' | 'POSITIONS';
export type BrokerAuthMethod =
  | 'UPSTOX_OAUTH2'
  | 'ZERODHA_REQUEST_TOKEN'
  | 'DHAN_CONSENT'
  | 'ANGEL_ONE_CREDENTIAL_TOTP';
export type BrokerConnectionStatus =
  | 'DISCONNECTED'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'DISCONNECTING'
  | 'EXPIRED'
  | 'LOADING'
  | 'ERROR'
  | 'NOT_CONFIGURED';

export interface BrokerCredentialField {
  readonly name: string;
  readonly label: string;
  readonly help: string;
  readonly secret: boolean;
}

export interface BrokerConfigurationDefinition {
  readonly id: ConfigurableBrokerId;
  readonly name: string;
  readonly guide: string;
  readonly fields: readonly BrokerCredentialField[];
}

export const BROKER_CREDENTIAL_MAX_LENGTH = 16_384;
export const BROKER_CREDENTIAL_NON_WHITESPACE_PATTERN = /\S/;
export const BROKER_CREDENTIAL_SAFE_TEXT_PATTERN = /^[^\u0000-\u001F\u007F]+$/;

export const BROKER_CONFIGURATION_DEFINITIONS = {
  UPSTOX: {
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
  ZERODHA: {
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
  ANGEL_ONE: {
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
  DHAN: {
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
} as const satisfies Record<ConfigurableBrokerId, BrokerConfigurationDefinition>;

export interface BrokerDescriptor {
  id: BrokerId;
  displayName: string;
  authMethod: BrokerAuthMethod;
  capabilities: BrokerCapability[];
  connectionStatus: BrokerConnectionStatus;
  connectionMessage: string;
  configurationSaved: boolean;
  credentialStorageAvailable: boolean;
  authorizationAvailable: boolean;
}

export function canInitiateBrokerConnection(
  broker: BrokerDescriptor,
  consentGranted: boolean
): boolean {
  const canRetryConnection = [
    'DISCONNECTED',
    'EXPIRED',
    'ERROR'
  ].includes(broker.connectionStatus);
  return consentGranted
    && broker.configurationSaved
    && broker.credentialStorageAvailable
    && broker.authorizationAvailable
    && canRetryConnection
    && broker.authMethod !== 'ANGEL_ONE_CREDENTIAL_TOTP';
}

export interface BrokerConfigurationStatus {
  broker: BrokerId;
  configured: boolean;
  credentialStorageAvailable: boolean;
  message: string;
  callbackStatus: BrokerCallbackStatus;
  callbackUrl: string | null;
}

export type BrokerCallbackStatus =
  | 'AVAILABLE'
  | 'MISSING'
  | 'INVALID'
  | 'NOT_APPLICABLE';

export interface BrokerConnectionInitiation {
  broker: BrokerId;
  status: BrokerConnectionStatus;
  authMethod: BrokerAuthMethod;
  message: string;
}

export interface BrokerConnectionStatusInfo {
  broker: BrokerId;
  status: BrokerConnectionStatus;
  message: string;
}

export interface BrokerPortfolioSummary {
  grossExposure: number;
  netMarketValue: number;
  investedValue: number;
  profitLoss: number;
  returnPercentage: number;
  holdings: Array<{
    symbol: string;
    exchange?: string | null;
    assetType?: 'Equity' | 'Trading' | 'Mutual fund';
    quantity: number;
    averageCost: number;
    marketPrice: number;
    marketValue: number;
    profitLoss: number;
    returnPercentage: number;
    allocationPercentage: number;
    action?: string | null;
    dailyChangePercentage?: number | null;
    oneMonthChangePercentage?: number | null;
    threeMonthChangePercentage?: number | null;
    horizon?: string | null;
    positiveChecks?: number | null;
    gateReason?: string | null;
    aiReview?: string | null;
    fno?: boolean | null;
    researchStatus?: string | null;
    instrumentKey?: string | null;
    researchBatchId?: string | null;
    researchPublishedAt?: string | null;
    researchUpdatedAt?: string | null;
    relativeVolume?: number | null;
    enrichment?: {
      instrumentKey?: string | null;
      action?: string | null;
      dailyChangePercentage?: number | null;
      oneMonthChangePercentage?: number | null;
      threeMonthChangePercentage?: number | null;
      horizon?: string | null;
      positiveChecks?: number | null;
      gateReason?: string | null;
      aiReview?: string | null;
      fno?: boolean | null;
      researchStatus?: string | null;
      researchBatchId?: string | null;
      researchPublishedAt?: string | null;
      researchUpdatedAt?: string | null;
      relativeVolume?: number | null;
      details?: HoldingResearchDetails | null;
    } | null;
  }>;
}

export type BrokerSyncFeed =
  | 'CASH'
  | 'TRADING'
  | 'EQUITY'
  | 'MUTUAL_FUNDS'
  | 'ACCOUNT_PROFILE';

export type BrokerSyncFeedStatus =
  | 'SUCCESS'
  | 'ERROR'
  | 'UNSUPPORTED'
  | 'UNAVAILABLE';

export interface BrokerSyncFeedDiagnostic {
  status: BrokerSyncFeedStatus;
  message: string;
  attemptedAt: string;
  completedAt: string | null;
  httpStatus: number | null;
  retryAt: string | null;
  lastSuccessfulAt: string | null;
}

export interface BrokerAccountIdentity {
  displayName: string | null;
  identifier: string | null;
}

export interface BrokerMutualFundHolding {
  instrumentKey: string | null;
  folio: string | null;
  fund: string | null;
  quantity: number | null;
  averagePrice: number | null;
  lastPrice: number | null;
  lastPriceDate: string | null;
  pnl: number | null;
  pledgedQuantity: number | null;
  investedValue: number | null;
  marketValue: number | null;
  returnPercentage: number | null;
  allocationPercentage: number | null;
}

export interface BrokerSyncResponse {
  broker: BrokerId;
  availableCash: number | null;
  holdings: BrokerPortfolioSummary;
  positions: BrokerPortfolioSummary;
  mutualFunds: BrokerPortfolioSummary;
  portfolio: BrokerPortfolioSummary;
  fetchedAt: string;
  accountIdentity: BrokerAccountIdentity | null;
  attemptedAt: string;
  lastSuccessfulSyncAt: string | null;
  nextAutoRefreshAt: string;
  feedDiagnostics: Partial<Record<BrokerSyncFeed, BrokerSyncFeedDiagnostic>>;
  mutualFundHoldings?: BrokerMutualFundHolding[];
  syncError?: string | null;
  cashState?: 'VERIFIED' | 'STALE' | 'UNAVAILABLE';
  staleCash?: number | null;
}
