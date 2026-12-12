import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, map, switchMap } from 'rxjs';
import { IntelligenceApiService } from '../service/intelligence-api.service';
import * as actions from './intelligence.actions';

@Injectable()
export class IntelligenceEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(IntelligenceApiService);

  readonly analyze$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.analyzeIntelligence),
      switchMap(({ request }) =>
        this.api.analyze(request).pipe(
          map(response => actions.analyzeIntelligenceSuccess({ response })),
          catchError(error =>
            [actions.analyzeIntelligenceFailure({
              message: error?.message ?? 'Could not load intelligence analysis'
            })]
          )
        )
      )
    )
  );
}
