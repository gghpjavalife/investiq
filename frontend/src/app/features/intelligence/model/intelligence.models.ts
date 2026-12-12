export interface AiAnalysisRequest {
  analysisType: string;
  livePrices: Record<string, number>;
  candidateTickers: string[] | null;
}

export interface AnalysisAssessment {
  sentiment: 'positive' | 'cautious' | 'negative';
  summary: string;
  strengths: string[];
  warnings: string[];
  suggestions: string[];
}

export interface TradeTarget {
  Ticker: string;
  Current_Price: number;
  Entry_Price: number;
  Target_Price: number;
  Stop_Loss: number;
  Risk_Reward_Ratio: number;
  Holding_Period: string;
  Entry_Rationale: string;
  Risk_Rationale: string;
  Confidence_Score: number;
  Reasoning: string;
  Sector: string;
}

export interface IntelligenceAnalysis {
  analysis: string;
  assessment: AnalysisAssessment;
  cash_deployment_list: TradeTarget[];
}

export interface IntelligenceResponse {
  result: IntelligenceAnalysis;
  provider: string;
  model: string;
  analyzedAt: string;
  validationWarnings: string[];
}
