export interface TradeResearchRequest {
  ticker: string;
  currentPrice: number;
  entryPrice: number;
  targetPrice: number;
  stopLoss: number;
  suppliedRiskRewardRatio: number;
  confidenceScore: number;
  holdingPeriod: string;
  allocatableCash: number;
}

export interface TradeResearchResponse {
  ticker: string;
  currentPrice: number | null;
  entryPrice: number | null;
  targetPrice: number | null;
  stopLoss: number | null;
  riskRewardRatio: number;
  confidenceScore: number | null;
  holdingPeriod: string | null;
  quantity: number;
  valid: boolean;
}

export interface QuantityValidationResponse {
  valid: boolean;
}
