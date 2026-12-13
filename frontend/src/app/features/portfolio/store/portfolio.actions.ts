import { createAction, props } from '@ngrx/store';
import { Holding, PortfolioResponse } from '../model/portfolio.models';

export const loadPortfolio = createAction('[Portfolio] Load');
export const clearPortfolio = createAction('[Portfolio] Clear Personal State');
export const portfolioLoaded = createAction(
  '[Portfolio] Loaded',
  props<{ holdings: Holding[] }>()
);
export const calculatePortfolio = createAction(
  '[Portfolio] Calculate',
  props<{ holdings: Holding[] }>()
);
export const calculatePortfolioSuccess = createAction(
  '[Portfolio] Calculate Success',
  props<{ portfolio: PortfolioResponse }>()
);
export const brokerSnapshotLoaded = createAction(
  '[Portfolio] Broker Snapshot Loaded',
  props<{ holdings: Holding[]; portfolio: PortfolioResponse }>()
);
export const portfolioFailure = createAction(
  '[Portfolio] Failure',
  props<{ message: string }>()
);
