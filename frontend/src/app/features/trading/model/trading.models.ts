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
