export interface ScannerFilters {
  minimumPrice: number;
  maximumPrice: number;
  minimumRsi: number;
  maximumRsi: number;
  minimumAverageVolume: number;
  requireAboveSma50: boolean;
  minimumRelativeVolume: number;
  minimumAtrPct: number;
}

export interface ScannerRow {
  ticker: string;
  instrumentKey: string;
  recommendation: string;
  price: number | null;
  rsi14: number | null;
  averageVolume20: number | null;
  relativeVolume: number | null;
  atrPct: number | null;
  sma50: number | null;
  positiveSignals: number | null;
  signalScore: number | null;
  passesFilters: boolean;
}

export interface ScannerResult extends ScannerRow {
  passesFilters: boolean;
  equityThesis?: EquityThesis;
}

export interface ScannerStageResult {
  stage: number;
  name: string;
  status: 'READY' | 'PARTIAL' | 'FAILED' | 'SKIPPED' | 'COMPLETED';
  itemCount: number;
  messages: string[];
}

export interface ScannerPipelineResponse {
  stages: ScannerStageResult[];
  rankedResults: ScannerResult[];
}

export interface PublishedEquityScannerListing {
  ticker: string;
  instrumentKey: string;
  exchange: string;
  sector: string | null;
  isFno: boolean | null;
}

export interface PublishedEquityScannerCatalog {
  status: 'AVAILABLE' | 'PARTIAL' | 'UNAVAILABLE' | 'NO_SNAPSHOT' | string;
  batchId: string | null;
  publishedAt: string | null;
  totalSymbols: number;
  stats: Record<string, unknown>;
  listings: PublishedEquityScannerListing[];
  message: string | null;
}

export interface PublishedEquityScannerRow {
  ticker: string;
  instrumentKey: string;
  exchange: string;
  sector: string | null;
  isFno: boolean | null;
  price: number | null;
  dailyChangePct: number | null;
  oneMonthChangePct: number | null;
  threeMonthChangePct: number | null;
  relativeVolume: number | null;
  rsi14: number | null;
  positiveChecks: number | null;
  signalScore: number | null;
  recommendation: string;
  horizon: string;
  fundGrade: string;
  piotroskiF: number | null;
  gateReason: string;
  stage2Passed: boolean | null;
  isLocked: boolean | null;
  historyBars: number | null;
  updatedAt: string | null;
  instrument: Record<string, unknown>;
  quote: Record<string, unknown>;
  features: Record<string, unknown>;
  fundamentals: Record<string, unknown>;
  decision: Record<string, unknown>;
  enrichment: Record<string, unknown>;
  macro: Record<string, unknown>;
  macroFetchedAt: string | number | null;
}

export interface PublishedEquityScannerRowsResponse {
  status: string;
  batchId: string | null;
  rows: PublishedEquityScannerRow[];
  message: string | null;
}

export type EquityReadSource = 'legacy' | 'investiq';

export interface EquitySummaryQuery {
  universe: 'all' | 'nse' | 'bse';
  page: number;
  size: number;
  sort: string;
  direction: 'asc' | 'desc';
  filters: {
    quickFilter: ExploreQuickFilter;
    instrumentKeys?: string[];
    columns: Readonly<Record<string, {
      text: string;
      min: string;
      max: string;
      selected: string;
      operator: string;
      value: string;
    }>>;
  };
}

export interface EquitySummaryPage {
  status: string;
  universe: string;
  publicationId: string;
  publishedAt: string;
  dataFreshnessAt: string;
  total: number;
  page: number;
  size: number;
  cacheStatus: string;
  rows: PublishedEquityScannerRow[];
}

export interface EquityScannerDetails {
  publicationId: string;
  dataFreshnessAt: string;
  cacheStatus: string;
  row: PublishedEquityScannerRow;
  sourceRecords: Record<string, unknown>;
}

export interface JevEligibilitySettings {
  enableMinLastPrice: boolean;
  minLastPrice: number;
  enableMaxSpreadPct: boolean;
  maxSpreadPct: number;
  enableMinDailyVolume: boolean;
  minDailyVolume: number;
  enableMinAdxTrend: boolean;
  minAdxTrend: number;
  enableMaxChoppinessIndex: boolean;
  maxChoppinessIndex: number;
  enableMinPiotroskiScore: boolean;
  minPiotroskiScore: number;
  enableMinAltmanZScore: boolean;
  minAltmanZScore: number;
  enableMaxPromoterPledgePct: boolean;
  maxPromoterPledgePct: number;
  minHistoryBars: number;
}

export type JevRuleValueKey =
  | 'minLastPrice'
  | 'maxSpreadPct'
  | 'minDailyVolume'
  | 'minAdxTrend'
  | 'maxChoppinessIndex'
  | 'minPiotroskiScore'
  | 'minAltmanZScore'
  | 'maxPromoterPledgePct';

export type JevRuleEnabledKey =
  | 'enableMinLastPrice'
  | 'enableMaxSpreadPct'
  | 'enableMinDailyVolume'
  | 'enableMinAdxTrend'
  | 'enableMaxChoppinessIndex'
  | 'enableMinPiotroskiScore'
  | 'enableMinAltmanZScore'
  | 'enableMaxPromoterPledgePct';

export type JevNumericSettingKey = JevRuleValueKey | 'minHistoryBars';

export const DEFAULT_JEV_ELIGIBILITY_SETTINGS: JevEligibilitySettings = {
  enableMinLastPrice: true,
  minLastPrice: 20,
  enableMaxSpreadPct: true,
  maxSpreadPct: 0.75,
  enableMinDailyVolume: true,
  minDailyVolume: 50_000,
  enableMinAdxTrend: true,
  minAdxTrend: 18,
  enableMaxChoppinessIndex: true,
  maxChoppinessIndex: 61.8,
  enableMinPiotroskiScore: true,
  minPiotroskiScore: 4,
  enableMinAltmanZScore: true,
  minAltmanZScore: 1.81,
  enableMaxPromoterPledgePct: true,
  maxPromoterPledgePct: 25,
  minHistoryBars: 50,
};

export type ExploreUniverse = 'portfolio' | 'all' | 'nse' | 'bse' | 'individual' | 'select';

export type ExploreQuickFilter = 'all' | 'passed' | 'ready-ai' | 'volume' | 'compounders';

export interface EquityThesis {
  symbol: string;
  stance: 'STRONG_BUY' | 'BUY' | 'HOLD' | 'AVOID' | 'SELL';
  confidence_score: number;
  time_horizon: 'INTRADAY' | 'SWING_1_5D' | 'POSITIONAL_2_6W';
  entry_price: number;
  stop_loss: number | null;
  target_price: number | null;
  risk_reward_ratio: number | null;
  executive_thesis: string;
  bull_catalysts: string[];
  bear_risks: string[];
  data_gap_warnings: string[];
}

export interface EquityThesisBatchRequest {
  instrumentKeys: string[];
  requestedInstrumentKeys: string[];
  configurationId: string;
  providerId: 'GEMINI';
  model: string;
}

export interface EquityThesisBatchResult {
  instrumentKey: string;
  cacheSource: 'CACHE' | 'LIVE_LLM';
  createdAt: string;
  cacheWarning: string | null;
  thesis: EquityThesis;
}

export interface EquityThesisBatchResponse {
  results: EquityThesisBatchResult[];
  failures: { instrumentKey: string; message: string }[];
  total: number;
  completed: number;
}
