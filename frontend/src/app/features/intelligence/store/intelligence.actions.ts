import { createAction, props } from '@ngrx/store';
import { AiAnalysisRequest, IntelligenceResponse } from '../model/intelligence.models';

export const analyzeIntelligence = createAction(
  '[Intelligence] Analyze',
  props<{ request: AiAnalysisRequest }>()
);
export const analyzeIntelligenceSuccess = createAction(
  '[Intelligence] Analyze Success',
  props<{ response: IntelligenceResponse }>()
);
export const analyzeIntelligenceFailure = createAction(
  '[Intelligence] Analyze Failure',
  props<{ message: string }>()
);
