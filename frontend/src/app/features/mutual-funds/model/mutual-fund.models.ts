export interface MutualFundHolding {
  fund: string;
  folio: string;
  isin: string;
  units: number;
  averageNav: number;
  latestNav: number;
  navDate: string;
}

export interface ValuedMutualFund extends MutualFundHolding {
  investedValue: number;
  currentValue: number;
  profitLoss: number;
  returnPercentage: number;
}

export interface MutualFundValuation {
  investedValue: number;
  currentValue: number;
  profitLoss: number;
  returnPercentage: number;
  holdings: ValuedMutualFund[];
}

export interface MutualFundSummary {
  investedValue: number;
  currentValue: number;
  profitLoss: number;
  returnPercentage: number;
}
