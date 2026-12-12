import { createAction, props } from '@ngrx/store';
import { TradeResearchResponse } from '../model/trading.models';

export interface TradeResearchParams {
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

export const researchTrade = createAction(
  '[Trading] Research',
  props<{ params: TradeResearchParams }>()
);
export const researchTradeSuccess = createAction(
  '[Trading] Research Success',
  props<{ research: TradeResearchResponse }>()
);
export const researchTradeFailure = createAction(
  '[Trading] Failure',
  props<{ message: string }>()
);
