import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, EMPTY, map, switchMap } from 'rxjs';
import { EquityScannerApiService } from '../service/equity-scanner-api.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import * as actions from './equity-scanner.actions';

@Injectable()
export class EquityScannerEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(EquityScannerApiService);
  private readonly intelligenceApi = inject(IntelligenceApiService);

  readonly scan$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.scanEquities),
      switchMap(({ filters, rows }) =>
        this.api.scan(filters, rows).pipe(
          map((results) => actions.scanEquitiesSuccess({ results })),
          catchError((error) => [
            actions.equityScannerFailure({
              message: error?.message ?? 'Could not scan equities',
            }),
          ]),
        ),
      ),
    ),
  );

  readonly pipeline$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.runScannerPipeline),
      switchMap(({ symbols }) =>
        this.api.pipeline(symbols).pipe(
          map((pipeline) => actions.runScannerPipelineSuccess({ pipeline })),
          catchError((error) => [
            actions.equityScannerFailure({
              message: error?.message ?? 'Could not run scanner pipeline',
            }),
          ]),
        ),
      ),
    ),
  );

  readonly catalog$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadPublishedCatalog),
      switchMap(() =>
        this.api.publishedCatalog().pipe(
          map((catalog) => actions.loadPublishedCatalogSuccess({ catalog })),
          catchError((error) => [
            actions.publishedSnapshotFailure({
              message: error?.message ?? 'Could not load the published equity catalog',
            }),
          ]),
        ),
      ),
    ),
  );

  readonly snapshotRows$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadPublishedRows, actions.clearPublishedRows),
      switchMap((action) => {
        if (action.type === actions.clearPublishedRows.type) {
          return EMPTY;
        }
        return this.api.publishedRows(action.instrumentKeys, action.jevSettings).pipe(
          map((response) => actions.loadPublishedRowsSuccess({ response })),
          catchError((error) => [
            actions.publishedSnapshotFailure({
              message: error?.message ?? 'Could not load published equity data',
            }),
          ]),
        );
      }),
    ),
  );

  readonly equityThesisBatch$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.runEquityThesisBatch),
      switchMap(({ request }) =>
        this.intelligenceApi.equityThesisBatch(request).pipe(
          map((response) => actions.runEquityThesisBatchSuccess({ response })),
          catchError((error) => [
            actions.equityThesisBatchFailure({
              message: error?.message ?? 'Could not complete the Stage 4 equity research batch',
            }),
          ]),
        ),
      ),
    ),
  );
}
