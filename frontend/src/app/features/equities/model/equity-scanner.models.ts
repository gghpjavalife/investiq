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
