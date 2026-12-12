import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, map, switchMap } from 'rxjs';
import { EquityScannerApiService } from '../service/equity-scanner-api.service';
import * as actions from './equity-scanner.actions';

@Injectable()
export class EquityScannerEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(EquityScannerApiService);

  readonly scan$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.scanEquities),
      switchMap(({ filters, rows }) =>
        this.api.scan(filters, rows).pipe(
          map(results => actions.scanEquitiesSuccess({ results })),
          catchError(error =>
            [actions.equityScannerFailure({
              message: error?.message ?? 'Could not scan equities'
            })]
          )
        )
      )
    )
  );

  readonly pipeline$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.runScannerPipeline),
      switchMap(({ symbols }) =>
        this.api.pipeline(symbols).pipe(
          map(pipeline => actions.runScannerPipelineSuccess({ pipeline })),
          catchError(error =>
            [actions.equityScannerFailure({
              message: error?.message ?? 'Could not run scanner pipeline'
            })]
          )
        )
      )
    )
  );
}
