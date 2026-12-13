export type BrokerId = 'UPSTOX' | 'ZERODHA' | 'ANGEL_ONE' | 'DHAN' | 'CUSTOM';
export type BrokerCapability = 'ACCOUNT' | 'HOLDINGS' | 'POSITIONS';
export type BrokerAuthMethod =
  | 'UPSTOX_OAUTH2'
  | 'ZERODHA_REQUEST_TOKEN'
  | 'DHAN_CONSENT'
  | 'ANGEL_ONE_CREDENTIAL_TOTP'
  | 'CUSTOM_OPERATOR_CONFIG';
export type BrokerConnectionStatus =
  | 'DISCONNECTED'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'EXPIRED'
  | 'LOADING'
  | 'ERROR'
  | 'NOT_CONFIGURED';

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

export interface BrokerConfigurationStatus {
  broker: BrokerId;
  configured: boolean;
  credentialStorageAvailable: boolean;
  message: string;
}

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
    assetType?: 'Equity' | 'Trading' | 'Mutual fund';
    quantity: number;
    averageCost: number;
    marketPrice: number;
    marketValue: number;
    profitLoss: number;
    returnPercentage: number;
    allocationPercentage: number;
  }>;
}

export interface BrokerSyncResponse {
  broker: BrokerId;
  availableCash: number | null;
  holdings: BrokerPortfolioSummary;
  positions: BrokerPortfolioSummary;
  portfolio: BrokerPortfolioSummary;
  fetchedAt: string;
}
