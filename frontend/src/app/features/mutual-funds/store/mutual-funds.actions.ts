import { createAction, props } from '@ngrx/store';
import { MutualFundSummary } from '../model/mutual-fund.models';

export const setMutualFundSummary = createAction(
  '[Mutual Funds] Set Shared Summary',
  props<{ summary: MutualFundSummary }>()
);
export const clearMutualFundSummary = createAction(
  '[Mutual Funds] Clear Shared Summary'
);
