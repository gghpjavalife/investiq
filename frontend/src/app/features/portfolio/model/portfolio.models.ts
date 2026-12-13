export interface Holding {
  symbol: string;
  exchange?: string | null;
  assetType?: 'Equity' | 'Trading' | 'Mutual fund';
  quantity: number;
  averageCost: number;
  marketPrice: number;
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
