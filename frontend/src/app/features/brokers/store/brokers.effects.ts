import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, map, switchMap, tap } from 'rxjs';
import { BrokersApiService } from '../service/brokers-api.service';
import * as actions from './brokers.actions';

@Injectable()
export class BrokersEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(BrokersApiService);

  readonly load$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadBrokers),
      switchMap(() => this.api.list().pipe(
        map(brokers => actions.loadBrokersSuccess({ brokers })),
        catchError(error => [actions.brokersFailure({
          message: error?.message ?? 'Could not load broker capabilities'
        })])
      ))
    )
  );

  readonly connect$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.initiateBrokerConnection),
      switchMap(({ broker, consentToStoreCredentials }) => this.api
        .initiateConnection(broker, consentToStoreCredentials).pipe(
        tap(response => {
          if (response.authorizationUrl) {
            window.location.assign(response.authorizationUrl);
          }
        }),
        map(({ authorizationUrl, ...initiation }) =>
          actions.initiateBrokerConnectionSuccess({ initiation })
        ),
        catchError(error => [actions.brokersFailure({
          message: error?.message ?? 'Could not prepare broker authorization'
        })])
      ))
    )
  );

  readonly disconnect$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.disconnectBroker),
      switchMap(({ broker }) => this.api.disconnect(broker).pipe(
        map(result => actions.disconnectBrokerSuccess({
          broker: result.broker,
          status: result.status,
          message: result.message
        })),
        catchError(error => [actions.brokersFailure({
          message: error?.message ?? 'Could not disconnect broker'
        })])
      ))
    )
  );

  readonly sync$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.syncBroker),
      switchMap(({ broker }) => this.api.sync(broker).pipe(
        map(result => actions.syncBrokerSuccess({ result })),
        catchError(error => [actions.syncBrokerFailure({
          broker,
          message: error?.message ?? 'Broker synchronization is unavailable'
        })])
      ))
    )
  );
}
