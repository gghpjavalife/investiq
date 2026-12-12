import { createReducer, on } from '@ngrx/store';
import { TradeResearchResponse } from '../model/trading.models';
import * as actions from './trading.actions';

export interface TradingState {
  research: TradeResearchResponse | null;
  loading: boolean;
  error: string | null;
  stale: boolean;
}

export const initialTradingState: TradingState = {
  research: null,
  loading: false,
  error: null,
  stale: false
};

export const tradingReducer = createReducer(
  initialTradingState,
  on(actions.researchTrade, state => ({ ...state, loading: true, error: null })),
  on(actions.researchTradeSuccess, (state, { research }) => ({
    ...state,
    research,
    loading: false,
    stale: false
  })),
  on(actions.researchTradeFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message,
    stale: state.research !== null
  }))
);
