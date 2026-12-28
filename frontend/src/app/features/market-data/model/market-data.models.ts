export type MarketDataFreshness =
  | 'FRESH'
  | 'STALE'
  | 'UNAVAILABLE'
  | 'FUTURE_TIMESTAMP';

export interface MarketDataMetadata {
  provider: string;
  freshness: MarketDataFreshness;
  fetchedAt: string | null;
  ageSeconds: number | null;
  ttlSeconds: number;
  marketOpen: boolean;
  timezone: string;
  message: string;
}

export interface MarketHoursStatus {
  checkedAt: string;
  timezone: string;
  marketOpenTime: string;
  marketCloseTime: string;
  marketOpen: boolean;
  holiday: boolean;
  holidayCalendarConfigured: boolean;
  holidayCalendar: string;
}

export interface MarketDataStatus {
  provider: string;
  mode: string;
  available: boolean;
  metadata: MarketDataMetadata;
  marketHours: MarketHoursStatus;
}

export interface MarketDataSnapshot<T> {
  data: T;
  metadata: MarketDataMetadata;
}

export interface MarketQuote {
  instrumentKey: string;
  symbol: string | null;
  lastPrice: number | null;
  open: number | null;
  high: number | null;
  low: number | null;
  close: number | null;
  volume: number;
  vwap: number | null;
  openInterest: number;
  bestBid: number | null;
  bestBidQuantity: number;
  bestBidOrders: number;
  bestAsk: number | null;
  bestAskQuantity: number;
  bestAskOrders: number;
  bidAskSpreadPercentage: number | null;
  lowerCircuit: number | null;
  upperCircuit: number | null;
  circuitLocked: boolean;
  providerTimestamp: string | null;
  timestamp: string | null;
}

export interface OhlcvBar {
  tradeDate: string;
  open: number;
  high: number;
  low: number;
  close: number;
  volume: number;
}

export interface JobStatus {
  jobKey: string;
  description: string;
  state:
    | 'DISABLED'
    | 'IDLE'
    | 'RUNNING'
    | 'SUCCEEDED'
    | 'FAILED'
    | 'SKIPPED_OVERLAP'
    | 'SKIPPED_MARKET_CLOSED'
    | 'SKIPPED_CALENDAR_UNKNOWN'
    | 'SKIPPED_DEPENDENCY';
  enabled: boolean;
  scheduleDescription: string;
  timezone: string;
  maxAttempts: number;
  overlapPreventionEnabled: boolean;
  idempotencyEnabled: boolean;
  lastStartedAt: string | null;
  lastFinishedAt: string | null;
  lastAttempt: number;
  lastErrorCode: string | null;
}

export interface SchedulerStatus {
  enabled: boolean;
  timezone: string;
  jobs: JobStatus[];
  message: string;
}
