import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, map, switchMap } from 'rxjs';
import { RiskApiService } from '../service/risk-api.service';
import * as actions from './risk.actions';

@Injectable()
export class RiskEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(RiskApiService);

  readonly assess$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.assessRisk),
      switchMap(({ params }) =>
        this.api.assess(params).pipe(
          map(assessment => actions.assessRiskSuccess({ assessment })),
          catchError(error =>
            [actions.assessRiskFailure({
              message: error?.message ?? 'Could not assess risk'
            })]
          )
        )
      )
    )
  );
}
