import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, from, map, switchMap, takeUntil } from 'rxjs';
import { PortfolioApiService } from '../service/portfolio-api.service';
import { PortfolioStorageService } from '../service/portfolio-storage.service';
import * as actions from './portfolio.actions';

@Injectable()
export class PortfolioEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(PortfolioApiService);
  private readonly storage = inject(PortfolioStorageService);

  readonly load$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadPortfolio),
      switchMap(() =>
        from(this.storage.getHoldings()).pipe(
          map(holdings => actions.portfolioLoaded({ holdings })),
          takeUntil(this.actions$.pipe(ofType(actions.clearPortfolio)))
        )
      ),
      catchError(error =>
        [actions.portfolioFailure({
          message: error instanceof Error ? error.message : 'Could not load portfolio'
        })]
      )
    )
  );

  readonly calculate$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.calculatePortfolio),
      switchMap(({ holdings }) =>
        from(this.storage.saveHoldings(holdings)).pipe(
          switchMap(() =>
            this.api.calculate(holdings).pipe(
              map(portfolio => actions.calculatePortfolioSuccess({ portfolio }))
            )
          ),
          takeUntil(this.actions$.pipe(ofType(actions.clearPortfolio))),
          catchError(error =>
            [actions.portfolioFailure({
              message: error?.message ?? 'Could not calculate portfolio'
            })]
          )
        )
      )
    )
  );

  readonly calculateLoaded$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.portfolioLoaded),
      switchMap(({ holdings }) =>
        holdings.length === 0
          ? [actions.calculatePortfolioSuccess({
              portfolio: {
                grossExposure: 0,
                netMarketValue: 0,
                investedValue: 0,
                profitLoss: 0,
                returnPercentage: 0,
                holdings: []
              }
            })]
          : [actions.calculatePortfolio({ holdings })]
      )
    )
  );
}
