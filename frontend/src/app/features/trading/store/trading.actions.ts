import { createAction, props } from '@ngrx/store';
import { TradeResearchRequest, TradeResearchResponse } from '../model/trading.models';

export const researchTrade = createAction(
  '[Trading] Research',
  props<{ params: TradeResearchRequest }>()
);
export const researchTradeSuccess = createAction(
  '[Trading] Research Success',
  props<{ research: TradeResearchResponse }>()
);
export const researchTradeFailure = createAction(
  '[Trading] Failure',
  props<{ message: string }>()
);
