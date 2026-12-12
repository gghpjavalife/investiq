export interface RiskCandidate {
  ticker: string;
  entryPrice: number;
  targetPrice: number;
  confidenceScore: number;
  sector?: string;
}

export interface RiskAssessmentResponse {
  approved: boolean;
  guardrailStatus: 'APPROVED' | 'BLOCKED';
  approvedTrades: Array<RiskCandidate & { quantity: number }>;
  auditTrail: string[];
  warnings: string[];
}
