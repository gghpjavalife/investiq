import { createReducer, on } from '@ngrx/store';
import { CalculatedHolding, Holding } from '../model/portfolio.models';
import * as actions from './portfolio.actions';

export interface PortfolioState {
  holdings: Holding[];
  calculatedHoldings: CalculatedHolding[];
  grossExposure: number;
  netMarketValue: number;
  investedValue: number;
  profitLoss: number;
  returnPercentage: number;
  loading: boolean;
  error: string | null;
}

export const initialPortfolioState: PortfolioState = {
  holdings: [],
  calculatedHoldings: [],
  grossExposure: 0,
  netMarketValue: 0,
  investedValue: 0,
  profitLoss: 0,
  returnPercentage: 0,
  loading: false,
  error: null
};

export const portfolioReducer = createReducer(
  initialPortfolioState,
  on(actions.clearPortfolio, () => initialPortfolioState),
  on(actions.loadPortfolio, state => ({ ...state, loading: true, error: null })),
  on(actions.portfolioLoaded, (state, { holdings }) => ({
    ...state,
    holdings,
    loading: false
  })),
  on(actions.calculatePortfolio, state => ({ ...state, loading: true, error: null })),
  on(actions.calculatePortfolioSuccess, (state, { portfolio }) => ({
    ...state,
    calculatedHoldings: portfolio.holdings,
    grossExposure: portfolio.grossExposure,
    netMarketValue: portfolio.netMarketValue,
    investedValue: portfolio.investedValue,
    profitLoss: portfolio.profitLoss,
    returnPercentage: portfolio.returnPercentage,
    loading: false
  })),
  on(actions.brokerSnapshotLoaded, (state, { holdings, portfolio }) => ({
    ...state,
    holdings,
    calculatedHoldings: portfolio.holdings,
    grossExposure: portfolio.grossExposure,
    netMarketValue: portfolio.netMarketValue,
    investedValue: portfolio.investedValue,
    profitLoss: portfolio.profitLoss,
    returnPercentage: portfolio.returnPercentage,
    loading: false,
    error: null
  })),
  on(actions.portfolioFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message
  }))
);
