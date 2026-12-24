export interface HoldingResearchDetails {
  instrument?: Record<string, unknown> | null;
  quote?: Record<string, unknown> | null;
  features?: Record<string, unknown> | null;
  fundamentals?: Record<string, unknown> | null;
  decision?: Record<string, unknown> | null;
  macro?: Record<string, unknown> | null;
  stage3Enrichment?: Record<string, unknown> | null;
}

export interface Holding {
  symbol: string;
  exchange?: string | null;
  assetType?: 'Equity' | 'Trading' | 'Mutual fund';
  quantity: number;
  averageCost: number;
  marketPrice: number;
  action?: string | null;
  dailyChangePercentage?: number | null;
  oneMonthChangePercentage?: number | null;
  threeMonthChangePercentage?: number | null;
  horizon?: string | null;
  positiveChecks?: number | null;
  gateReason?: string | null;
  aiReview?: string | null;
  fno?: boolean | null;
  instrumentKey?: string | null;
  researchStatus?: string | null;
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
}

export interface CalculatedHolding extends Holding {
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
  instrumentKey?: string | null;
  researchStatus?: string | null;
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
}

export interface PortfolioResponse {
  grossExposure: number;
  netMarketValue: number;
  investedValue: number;
  profitLoss: number;
  returnPercentage: number;
  holdings: CalculatedHolding[];
}
