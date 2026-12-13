import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { catchError, from, map, mergeMap, switchMap, tap } from 'rxjs';
import { BrokersApiService } from '../service/brokers-api.service';
import { PortfolioStorageService } from '../../portfolio/service/portfolio-storage.service';
import * as portfolioActions from '../../portfolio/store/portfolio.actions';
import * as actions from './brokers.actions';

@Injectable()
export class BrokersEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(BrokersApiService);
  private readonly portfolioStorage = inject(PortfolioStorageService);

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
        switchMap(result => {
          const holdings = result.portfolio.holdings.map(holding => ({
            symbol: holding.symbol,
            assetType: holding.assetType,
            quantity: holding.quantity,
            averageCost: holding.averageCost,
            marketPrice: holding.marketPrice
          }));
          return from(this.portfolioStorage.saveHoldings(holdings)).pipe(
            map(() => ({ result, holdings }))
          );
        }),
        mergeMap(({ result, holdings }) => [
          actions.syncBrokerSuccess({ result }),
          portfolioActions.brokerSnapshotLoaded({
            holdings,
            portfolio: result.portfolio
          })
        ]),
        catchError(error => [actions.syncBrokerFailure({
          broker,
          message: error?.message ?? 'Broker synchronization is unavailable'
        })])
      ))
    )
  );
}
