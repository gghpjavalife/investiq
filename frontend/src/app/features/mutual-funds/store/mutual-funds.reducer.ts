import { createReducer, on } from '@ngrx/store';
import { MutualFundSummary } from '../model/mutual-fund.models';
import * as actions from './mutual-funds.actions';

export interface MutualFundsState {
  summary: MutualFundSummary | null;
}

export const initialMutualFundsState: MutualFundsState = {
  summary: null
};

export const mutualFundsReducer = createReducer(
  initialMutualFundsState,
  on(actions.setMutualFundSummary, (state, { summary }) => ({
    ...state,
    summary
  })),
  on(actions.clearMutualFundSummary, () => initialMutualFundsState)
);
