export interface Holding {
  symbol: string;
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
}

export interface PortfolioResponse {
  grossExposure: number;
  netMarketValue: number;
  investedValue: number;
  profitLoss: number;
  returnPercentage: number;
  holdings: CalculatedHolding[];
}
