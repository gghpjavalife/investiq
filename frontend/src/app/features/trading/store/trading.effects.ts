import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, map, switchMap } from 'rxjs';
import { TradingApiService } from '../service/trading-api.service';
import * as actions from './trading.actions';

@Injectable()
export class TradingEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(TradingApiService);

  readonly research$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.researchTrade),
      switchMap(({ params }) =>
        this.api.research(params).pipe(
          map(research => actions.researchTradeSuccess({ research })),
          catchError(error =>
            [actions.researchTradeFailure({
              message: error?.message ?? 'Could not research trade'
            })]
          )
        )
      )
    )
  );
}
