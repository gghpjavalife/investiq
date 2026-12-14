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

export interface AiCredentialStatus {
  configurationId: string;
  providerId: string;
  configured: boolean;
  credentialStorageAvailable: boolean;
  expired: boolean;
  expiresAt: string | null;
}

export interface AiCredentialSaveRequest {
  configurationId: string;
  providerId: string;
  apiKey: string;
  consentToStoreCredentials: boolean;
}

export interface PortfolioThesisRequest {
  configurationId?: string;
  providerId: 'GEMINI';
  model: string;
  apiKey?: string;
  portfolioPayload: Record<string, unknown>;
}

export interface PortfolioThesisResponse {
  portfolio_health_summary: string;
  top3_concentration_pct: number;
  sector_exposure: { sector: string; weight_pct: number }[];
  cash_deployment_guidance: string;
  action_plan: {
    symbol: string;
    action: 'ADD' | 'HOLD' | 'TRIM';
    confidence_pct: number;
    target_price: number | null;
    trailing_stop: number | null;
    rationale: string;
  }[];
}

export type {
  EquityThesis,
  EquityThesisBatchRequest,
  EquityThesisBatchResponse,
  EquityThesisBatchResult
} from '../../equities/model/equity-scanner.models';
