import { Injectable, inject } from '@angular/core';
import { Actions, createEffect, ofType } from '@ngrx/effects';
import { Action, Store } from '@ngrx/store';
import {
  EMPTY,
  catchError,
  concatMap,
  finalize,
  filter,
  firstValueFrom,
  from,
  ignoreElements,
  map,
  mergeMap,
  of,
  switchMap,
  take,
  takeUntil,
  tap
} from 'rxjs';
import { AUTHENTICATION } from '../../../core/auth/authentication';
import { clearAuthenticationScopedState } from '../../../core/auth/store/authentication.actions';
import { Holding, PortfolioResponse } from '../../portfolio/model/portfolio.models';
import { PortfolioApiService } from '../../portfolio/service/portfolio-api.service';
import { PortfolioStorageService } from '../../portfolio/service/portfolio-storage.service';
import * as portfolioActions from '../../portfolio/store/portfolio.actions';
import {
  selectBrokers,
  selectBrokerSyncResults,
  selectSelectedBrokerId
} from './brokers.selectors';
import { BrokersApiService } from '../service/brokers-api.service';
import {
  BrokerId,
  BrokerPortfolioSummary,
  BrokerSyncFeed,
  BrokerSyncResponse
} from '../model/broker.models';
import * as actions from './brokers.actions';

const DATA_FEEDS: readonly BrokerSyncFeed[] = [
  'CASH',
  'TRADING',
  'EQUITY',
  'MUTUAL_FUNDS'
];

@Injectable()
export class BrokersEffects {
  private readonly actions$ = inject(Actions);
  private readonly api = inject(BrokersApiService);
  private readonly portfolioApi = inject(PortfolioApiService);
  private readonly portfolioStorage = inject(PortfolioStorageService);
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(Store);
  private readonly activeSyncs = new Set<string>();

  readonly load$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadBrokers, actions.loadBrokersForSnapshotRestore),
      switchMap(action => this.api.list().pipe(
        map(brokers => actions.loadBrokersSuccess({
          brokers,
          restoreSnapshotOnly:
            action.type === actions.loadBrokersForSnapshotRestore.type
        })),
        catchError(() => [actions.brokersFailure({
          message: 'Could not load broker connection status.'
        })])
      ))
    )
  );

  readonly connect$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.initiateBrokerConnection),
      switchMap(({ broker, consentToStoreCredentials }) => from(
        this.portfolioStorage.clearBrokerSyncPointer(broker)
      ).pipe(
        switchMap(() => this.api.initiateConnection(
          broker,
          consentToStoreCredentials
        )),
        tap(response => {
          if (response.authorizationUrl) {
            window.location.assign(response.authorizationUrl);
          }
        }),
        map(({ authorizationUrl, ...initiation }) =>
          actions.initiateBrokerConnectionSuccess({ initiation })
        ),
        catchError(() => [actions.brokersFailure({
          message: 'Could not safely prepare broker authorization.'
        })])
      ))
    )
  );

  readonly clearPortfolioOnConnect$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.initiateBrokerConnection),
      map(() => portfolioActions.clearPortfolio())
    )
  );

  readonly disconnect$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.disconnectBroker),
      mergeMap(({ broker, previousStatus }) => this.api.disconnect(broker).pipe(
        map(result => actions.disconnectBrokerSuccess({
          broker: result.broker,
          status: result.status,
          message: result.message
        })),
        catchError(() => of(actions.disconnectBrokerFailure({
          broker,
          status: previousStatus,
          message: 'Could not disconnect the broker.'
        })))
      ))
    )
  );

  readonly clearDisconnectedPortfolio$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.disconnectBrokerSuccess),
      concatMap(({ broker }) => this.store.select(selectSelectedBrokerId).pipe(
        take(1),
        switchMap(selectedBrokerId => selectedBrokerId === broker
          ? of(portfolioActions.clearPortfolio())
          : EMPTY)
      ))
    )
  );

  readonly persistSelectedBroker$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.setSelectedBroker),
      concatMap(({ broker }) => from(
        this.portfolioStorage.saveLastSelectedBroker(broker)
      ).pipe(
        ignoreElements(),
        catchError(() => of(actions.brokersFailure({
          message: 'The selected broker could not be saved for next time.'
        })))
      ))
    )
  );

  readonly resolveSelectedBroker$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.loadBrokersSuccess, actions.disconnectBrokerSuccess),
      concatMap(action => {
        const restoreSnapshotOnly =
          action.type === actions.loadBrokersSuccess.type
          && 'restoreSnapshotOnly' in action
          && action.restoreSnapshotOnly === true;
        const brokers = this.store.selectSignal(selectBrokers)();
        const currentSelection = this.store.selectSignal(selectSelectedBrokerId)();
        return from(this.portfolioStorage.loadLastSelectedBroker()).pipe(
          map(savedSelection => {
            const connected = brokers.filter(broker =>
              broker.connectionStatus === 'CONNECTED'
            );
            const selected = connected.find(broker =>
              broker.id === currentSelection
            ) ?? connected.find(broker => broker.id === savedSelection)
              ?? connected[0]
              ?? brokers.find(broker => broker.id === currentSelection)
              ?? brokers.find(broker => broker.id === savedSelection)
              ?? brokers[0]
              ?? null;
            const broker = selected?.id ?? null;
            return restoreSnapshotOnly
              ? actions.setSelectedBroker({
                  broker,
                  restoreSnapshotOnly: true,
                  preservePortfolio: broker === currentSelection
                })
              : actions.setSelectedBroker({ broker });
          }),
          catchError(() => of(actions.brokersFailure({
            message: 'Saved broker selection could not be restored.'
          })))
        );
      })
    )
  );

  readonly sync$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.syncBroker),
      mergeMap(({ broker }) => {
        const scopeKey = this.currentScopeKey();
        const attemptedAt = new Date().toISOString();
        if (scopeKey === null) {
          return of(actions.syncBrokerFailure({
            broker,
            message: 'Broker synchronization requires a verified account scope.',
            attemptedAt,
            nextAutoRefreshAt: this.afterSeconds(attemptedAt, 60)
          }));
        }
        const operationKey = `${scopeKey}:${broker}`;
        if (this.activeSyncs.has(operationKey)) {
          return EMPTY;
        }
        this.activeSyncs.add(operationKey);

        return this.api.sync(broker).pipe(
          switchMap(result => from(this.mergeResult(result, scopeKey)).pipe(
            switchMap(merged => {
              if (!this.isCurrentScope(scopeKey) || result.broker !== broker) {
                return EMPTY;
              }
              const savePromise = this.portfolioStorage
                .saveBrokerSyncSnapshot(merged.result)
                .then(async () => {
                  if (this.isCurrentScope(scopeKey) && this.isBrokerDisconnected(broker)) {
                    await this.portfolioStorage.clearBrokerSyncPointer(broker);
                    return false;
                  }
                  return this.isCurrentScope(scopeKey);
                });
              return from(savePromise).pipe(
                switchMap(saved => {
                  if (!saved) {
                    return EMPTY;
                  }
                  const outputs: Action[] = [
                    actions.syncBrokerSuccess({ result: merged.result })
                  ];
                  if (this.isSelectedBroker(broker)) {
                    outputs.push(portfolioActions.brokerSnapshotLoaded({
                      holdings: merged.holdings,
                      portfolio: merged.result.portfolio,
                      broker,
                      accountIdentifier: merged.result.accountIdentity?.identifier ?? null
                    }));
                  }
                  return from(outputs);
                })
              );
            })
          )),
          catchError(error => {
            if (!this.isCurrentScope(scopeKey)) {
              return EMPTY;
            }
            return from(this.recordRequestFailure(
              broker,
              attemptedAt,
              scopeKey,
              error?.status
            )).pipe(
              map(result => actions.syncBrokerFailure({
                broker,
                message: result.syncError
                  ?? 'Broker synchronization failed; the last successful data remains available.',
                attemptedAt: result.attemptedAt,
                nextAutoRefreshAt: result.nextAutoRefreshAt,
                result
              })),
              catchError(() => of(actions.syncBrokerFailure({
                broker,
                message: 'Broker synchronization failed and its local status could not be saved.',
                attemptedAt,
                nextAutoRefreshAt: this.afterSeconds(attemptedAt, 60)
              })))
            );
          }),
          takeUntil(this.cancelSyncForScopeOrConnection(broker)),
          finalize(() => this.activeSyncs.delete(operationKey))
        );
      })
    )
  );

  readonly startSnapshotRestore$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.setSelectedBroker),
      filter(({ broker, restoreSnapshotOnly }) => Boolean(broker) && restoreSnapshotOnly === true),
      map(() => portfolioActions.brokerSnapshotRestoreStarted())
    )
  );

  readonly restoreSyncSnapshot$ = createEffect(() =>
    this.actions$.pipe(
      ofType(actions.setSelectedBroker),
      switchMap(({ broker, restoreSnapshotOnly, preservePortfolio }) => {
        const scopeKey = this.currentScopeKey();
        if (!broker || scopeKey === null) {
          return of(portfolioActions.clearPortfolio());
        }
        return from(Promise.all([
          this.portfolioStorage.loadBrokerSyncSnapshot(broker),
          firstValueFrom(this.store.select(selectBrokerSyncResults).pipe(take(1))),
          firstValueFrom(this.store.select(selectBrokers).pipe(take(1))),
          firstValueFrom(this.store.select(selectSelectedBrokerId).pipe(take(1)))
        ])).pipe(
          switchMap(([stored, currentResults, brokers, selectedBrokerId]) => {
            if (!this.isCurrentScope(scopeKey) || selectedBrokerId !== broker) {
              return EMPTY;
            }
            if (brokers.find(item => item.id === broker)?.connectionStatus !== 'CONNECTED') {
              return of(portfolioActions.clearPortfolio());
            }

            const currentResult = currentResults[broker] ?? null;
            const storedIdentifier = stored?.metadata.accountIdentity?.identifier;
            const hasMatchingStoredSnapshot = Boolean(stored?.snapshot)
              && (!storedIdentifier
                || stored?.snapshot?.accountIdentity?.identifier === storedIdentifier);
            const currentIdentifier = currentResult?.accountIdentity?.identifier;
            const storedIdentityMatchesCurrent = !storedIdentifier
              || !currentIdentifier
              || storedIdentifier === currentIdentifier;
            const storedResult = stored && hasMatchingStoredSnapshot && storedIdentityMatchesCurrent
              ? this.restoreResult(stored.snapshot, stored.metadata)
              : null;
            const result = storedResult
              ?? (storedIdentifier && currentIdentifier && storedIdentifier !== currentIdentifier
                ? null
                : currentResult ?? null);
            const refreshAt = result ? Date.parse(result.nextAutoRefreshAt) : Number.NaN;
            const needsRefresh = !result
              || !Number.isFinite(refreshAt)
              || refreshAt <= Date.now();
            const outputs: Action[] = restoreSnapshotOnly && preservePortfolio
              ? []
              : [portfolioActions.clearPortfolio()];
            if (result) {
              if (storedResult) {
                outputs.push(actions.restoreBrokerSyncSnapshot({ result }));
              }
              outputs.push(portfolioActions.brokerSnapshotLoaded({
                holdings: this.toHoldings(result.portfolio),
                portfolio: result.portfolio,
                broker,
                accountIdentifier: result.accountIdentity?.identifier ?? null
              }));
            } else {
              outputs.push(portfolioActions.portfolioFailure({
                message: 'No saved portfolio snapshot is available for the selected broker account.'
              }));
            }
            if (needsRefresh && !restoreSnapshotOnly) {
              outputs.push(actions.syncBroker({ broker }));
            }
            return from(outputs);
          }),
          catchError(() => of(
            actions.brokersFailure({
              message: 'Saved broker sync status could not be restored.'
            }),
            portfolioActions.portfolioFailure({
              message: 'The saved portfolio snapshot could not be restored.'
            })
          )),
          takeUntil(this.actions$.pipe(
            ofType(clearAuthenticationScopedState, actions.setSelectedBroker)
          ))
        );
      })
    )
  );

  private async mergeResult(
    incoming: BrokerSyncResponse,
    scopeKey: string
  ): Promise<{ result: BrokerSyncResponse; holdings: Holding[] }> {
    if (!this.isCurrentScope(scopeKey)) {
      throw new Error('Authenticated account changed during broker synchronization.');
    }

    const [stored, currentResults] = await Promise.all([
      this.portfolioStorage.loadBrokerSyncSnapshot(incoming.broker),
      firstValueFrom(this.store.select(selectBrokerSyncResults).pipe(take(1)))
    ]);
    const memoryResult = currentResults[incoming.broker];
    const incomingIdentifier = incoming.accountIdentity?.identifier;
    const identitySnapshot = incomingIdentifier
      ? await this.portfolioStorage.loadBrokerSyncSnapshotForIdentity(
          incoming.broker,
          incomingIdentifier
        )
      : undefined;
    const storedSnapshot = identitySnapshot ?? stored?.snapshot ?? null;
    const previous = incomingIdentifier
      ? [memoryResult, storedSnapshot].find(snapshot =>
          snapshot?.accountIdentity?.identifier === incomingIdentifier
        ) ?? null
      : memoryResult
        ? memoryResult.accountIdentity?.identifier ? null : memoryResult
        : storedSnapshot?.accountIdentity?.identifier ? null : storedSnapshot;

    const feedDiagnostics = { ...incoming.feedDiagnostics };
    for (const feed of DATA_FEEDS) {
      const current = feedDiagnostics[feed];
      const prior = previous?.feedDiagnostics[feed];
      if (current && !current.lastSuccessfulAt && prior?.lastSuccessfulAt) {
        feedDiagnostics[feed] = {
          ...current,
          lastSuccessfulAt: prior.lastSuccessfulAt
        };
      }
    }

    const cashSucceeded = feedSucceeded(incoming, 'CASH');
    const equitySucceeded = feedSucceeded(incoming, 'EQUITY');
    const tradingSucceeded = feedSucceeded(incoming, 'TRADING');
    const mutualFundsReportedSuccess = feedSucceeded(incoming, 'MUTUAL_FUNDS');
    const hasMutualFundRows = Array.isArray(incoming.mutualFundHoldings);
    const hasMutualFundSummaryRows = (incoming.mutualFunds?.holdings?.length ?? 0) > 0;
    const mutualFundsSucceeded = mutualFundsReportedSuccess
      && (hasMutualFundRows || hasMutualFundSummaryRows);
    if (mutualFundsReportedSuccess && !hasMutualFundRows && !hasMutualFundSummaryRows) {
      const diagnostic = feedDiagnostics.MUTUAL_FUNDS;
      if (diagnostic) {
        feedDiagnostics.MUTUAL_FUNDS = {
          ...diagnostic,
          status: 'UNAVAILABLE',
          message: 'Mutual-fund response did not include a holdings array.'
        };
      }
    }
    const hasRetainedFeed = Boolean(previous && (
      (!cashSucceeded && previous.availableCash !== null)
      || (!equitySucceeded && previous.holdings.holdings.length > 0)
      || (!tradingSucceeded && previous.positions.holdings.length > 0)
      || (!mutualFundsSucceeded && previous.mutualFunds.holdings.length > 0)
      || (!mutualFundsSucceeded && (previous.mutualFundHoldings?.length ?? 0) > 0)
    ));
    const holdings = equitySucceeded
      ? this.mergeVerifiedResearch(
          incoming.holdings,
          previous?.holdings ?? null
        )
      : previous?.holdings ?? incoming.holdings;
    const positions = tradingSucceeded
      ? incoming.positions
      : previous?.positions ?? incoming.positions;
    const mutualFunds = mutualFundsSucceeded
      ? incoming.mutualFunds
      : previous?.mutualFunds ?? incoming.mutualFunds;
    const mutualFundHoldings = mutualFundsSucceeded
      ? incoming.mutualFundHoldings
      : previous?.mutualFundHoldings
        ?? incoming.mutualFundHoldings
        ?? [];
    const availableCash = cashSucceeded
      ? incoming.availableCash
      : previous?.availableCash ?? incoming.availableCash;
    const cashState = cashSucceeded
      ? (incoming.availableCash == null ? 'UNAVAILABLE' : 'VERIFIED')
      : previous?.availableCash != null
        ? 'STALE'
        : 'UNAVAILABLE';
    const allHoldings = [
      ...holdings.holdings.map(holding => ({
        ...holding,
        assetType: 'Equity' as const
      })),
      ...positions.holdings.map(holding => ({
        ...holding,
        assetType: 'Trading' as const
      })),
      ...mutualFunds.holdings.map(holding => ({
        ...holding,
        assetType: 'Mutual fund' as const
      }))
    ];

    let portfolio = this.mergeVerifiedResearch(
      incoming.portfolio,
      previous?.portfolio ?? null
    );
    if (hasRetainedFeed) {
      portfolio = await firstValueFrom(this.portfolioApi.calculate(
        this.toRawHoldings(allHoldings)
      ));
    }
    const successfulTimes = [
      incoming.lastSuccessfulSyncAt,
      previous?.lastSuccessfulSyncAt
    ].filter((value): value is string => value !== null && value !== undefined);
    const lastSuccessfulSyncAt = latestIso(successfulTimes);
    const issue = Object.entries(feedDiagnostics).find(([feed, diagnostic]) =>
      feed !== 'ACCOUNT_PROFILE'
      && (diagnostic?.status === 'ERROR' || diagnostic?.status === 'UNAVAILABLE')
    );
    const syncError = issue?.[1]?.message ?? null;
    const result: BrokerSyncResponse = {
      ...incoming,
      accountIdentity: incoming.accountIdentity ?? previous?.accountIdentity ?? null,
      availableCash,
      holdings,
      positions,
      mutualFunds,
      mutualFundHoldings,
      portfolio,
      fetchedAt: lastSuccessfulSyncAt ?? incoming.fetchedAt,
      attemptedAt: incoming.attemptedAt,
      lastSuccessfulSyncAt,
      feedDiagnostics,
      syncError,
      cashState,
      staleCash: cashState === 'STALE' ? availableCash : null
    };
    if (!this.isCurrentScope(scopeKey)) {
      throw new Error('Authenticated account changed during broker synchronization.');
    }
    return { result, holdings: this.toHoldings(portfolio) };
  }

  private async recordRequestFailure(
    broker: BrokerId,
    attemptedAt: string,
    scopeKey: string,
    httpStatus: number | undefined
  ): Promise<BrokerSyncResponse> {
    const [stored, currentResults] = await Promise.all([
      this.portfolioStorage.loadBrokerSyncSnapshot(broker),
      firstValueFrom(this.store.select(selectBrokerSyncResults).pipe(take(1)))
    ]);
    const previous = currentResults[broker]
      ?? stored?.snapshot
      ?? (stored ? this.restoreResult(null, stored.metadata) : null);
    const message = 'Broker synchronization failed; the last successful data remains available.';
    const nextAutoRefreshAt = this.nextAutoRefreshAt(attemptedAt, httpStatus);
    const feedDiagnostics = { ...(previous?.feedDiagnostics ?? {}) };
    for (const feed of DATA_FEEDS) {
      const lastSuccessfulAt = feedDiagnostics[feed]?.lastSuccessfulAt ?? null;
      feedDiagnostics[feed] = {
        status: 'ERROR',
        message,
        attemptedAt,
        completedAt: attemptedAt,
        httpStatus: httpStatus ?? null,
        retryAt: nextAutoRefreshAt,
        lastSuccessfulAt
      };
    }
    const result = {
      ...(previous ?? emptyResult(broker, attemptedAt)),
      attemptedAt,
      nextAutoRefreshAt,
      syncError: message,
      feedDiagnostics,
      cashState: previous?.availableCash != null ? 'STALE' as const : 'UNAVAILABLE' as const,
      staleCash: previous?.availableCash ?? null
    };
    if (!this.isCurrentScope(scopeKey)) {
      throw new Error('Authenticated account changed during broker synchronization.');
    }
    await this.portfolioStorage.saveBrokerSyncSnapshot(result);
    return result;
  }

  private restoreResult(
    snapshot: BrokerSyncResponse | null,
    metadata: {
      broker: BrokerId;
      accountIdentity: BrokerSyncResponse['accountIdentity'];
      fetchedAt: string;
      attemptedAt: string;
      lastSuccessfulSyncAt: string | null;
      nextAutoRefreshAt: string;
      feedDiagnostics: BrokerSyncResponse['feedDiagnostics'];
      syncError?: string | null;
    }
  ): BrokerSyncResponse {
    const feedDiagnostics = { ...metadata.feedDiagnostics };
    const hasMutualFundRows = Array.isArray(snapshot?.mutualFundHoldings);
    const hasMutualFundSummaryRows = (snapshot?.mutualFunds?.holdings?.length ?? 0) > 0;
    const mutualFundDiagnostic = feedDiagnostics.MUTUAL_FUNDS;
    if (mutualFundDiagnostic?.status === 'SUCCESS'
      && !hasMutualFundRows
      && !hasMutualFundSummaryRows) {
      feedDiagnostics.MUTUAL_FUNDS = {
        ...mutualFundDiagnostic,
        status: 'UNAVAILABLE',
        message: 'Saved mutual-fund snapshot does not contain a holdings array.'
      };
    }
    return {
      ...(snapshot ?? emptyResult(metadata.broker, metadata.attemptedAt)),
      broker: metadata.broker,
      accountIdentity: metadata.accountIdentity,
      fetchedAt: metadata.fetchedAt,
      attemptedAt: metadata.attemptedAt,
      lastSuccessfulSyncAt: metadata.lastSuccessfulSyncAt,
      nextAutoRefreshAt: metadata.nextAutoRefreshAt,
      feedDiagnostics,
      mutualFundHoldings: snapshot?.mutualFundHoldings,
      syncError: metadata.syncError ?? null
    };
  }

  private mergeVerifiedResearch(
    incoming: BrokerPortfolioSummary,
    previous: BrokerPortfolioSummary | null
  ): BrokerPortfolioSummary {
    if (!previous) {
      return incoming;
    }
    const holdings = incoming.holdings.map(holding => {
      const prior = this.findMatchingResearchHolding(holding, previous.holdings);
      if (!prior) {
        return holding;
      }
      const incomingStatus = holding.researchStatus
        ?? holding.enrichment?.researchStatus;
      const priorStatus = prior.researchStatus
        ?? prior.enrichment?.researchStatus;
      if (incomingStatus === 'VERIFIED' && priorStatus === 'VERIFIED') {
        return this.researchIsNewer(holding, prior) ? holding : prior;
      }
      if (priorStatus === 'VERIFIED'
        && incomingStatus !== 'VERIFIED') {
        return {
          ...holding,
          action: prior.action,
          dailyChangePercentage: prior.dailyChangePercentage,
          oneMonthChangePercentage: prior.oneMonthChangePercentage,
          threeMonthChangePercentage: prior.threeMonthChangePercentage,
          horizon: prior.horizon,
          positiveChecks: prior.positiveChecks,
          gateReason: prior.gateReason,
          aiReview: prior.aiReview,
          fno: prior.fno,
          instrumentKey: prior.instrumentKey,
          researchStatus: prior.researchStatus,
          researchBatchId: prior.researchBatchId,
          researchPublishedAt: prior.researchPublishedAt,
          researchUpdatedAt: prior.researchUpdatedAt,
          relativeVolume: prior.relativeVolume,
          enrichment: prior.enrichment ?? {
            instrumentKey: prior.instrumentKey,
            action: prior.action,
            dailyChangePercentage: prior.dailyChangePercentage,
            oneMonthChangePercentage: prior.oneMonthChangePercentage,
            threeMonthChangePercentage: prior.threeMonthChangePercentage,
            horizon: prior.horizon,
            positiveChecks: prior.positiveChecks,
            gateReason: prior.gateReason,
            aiReview: prior.aiReview,
            fno: prior.fno,
            researchStatus: prior.researchStatus
          }
        };
      }
      return holding;
    });
    return { ...incoming, holdings };
  }

  private findMatchingResearchHolding(
    incoming: BrokerPortfolioSummary['holdings'][number],
    previous: BrokerPortfolioSummary['holdings']
  ): BrokerPortfolioSummary['holdings'][number] | undefined {
    const incomingIdentity = this.researchIdentity(incoming);
    const exactMatch = previous.find(
      holding => this.researchIdentity(holding) === incomingIdentity
    );
    if (exactMatch) {
      return exactMatch;
    }

    const incomingInstrumentKey = incoming.instrumentKey?.trim().toUpperCase();
    const candidates = previous.filter(holding => {
      const previousInstrumentKey = holding.instrumentKey?.trim().toUpperCase();
      const incomingExchange = incoming.exchange?.trim().toUpperCase();
      const previousExchange = holding.exchange?.trim().toUpperCase();
      return holding.symbol.trim().toUpperCase() === incoming.symbol.trim().toUpperCase()
        && (!incomingExchange || !previousExchange || incomingExchange === previousExchange)
        && (!incomingInstrumentKey || !previousInstrumentKey);
    });
    return candidates.length === 1 ? candidates[0] : undefined;
  }

  private researchIdentity(
    holding: BrokerPortfolioSummary['holdings'][number]
  ): string {
    return [
      holding.exchange?.trim().toUpperCase() ?? '',
      holding.symbol.trim().toUpperCase(),
      holding.instrumentKey?.trim().toUpperCase() ?? ''
    ].join(':');
  }

  private researchIsNewer(
    incoming: BrokerPortfolioSummary['holdings'][number],
    prior: BrokerPortfolioSummary['holdings'][number]
  ): boolean {
    const incomingUpdated = incoming.researchUpdatedAt
      ?? incoming.researchPublishedAt
      ?? '';
    const priorUpdated = prior.researchUpdatedAt
      ?? prior.researchPublishedAt
      ?? '';
    if (!incomingUpdated || !priorUpdated) {
      return true;
    }
    const incomingTime = Date.parse(incomingUpdated);
    const priorTime = Date.parse(priorUpdated);
    if (Number.isFinite(incomingTime) && Number.isFinite(priorTime)) {
      return incomingTime >= priorTime;
    }
    return incomingUpdated >= priorUpdated;
  }

  private toHoldings(portfolio: PortfolioResponse): Holding[] {
    return portfolio.holdings.map(holding => ({
      symbol: holding.symbol,
      exchange: holding.exchange,
      assetType: holding.assetType,
      quantity: holding.quantity,
      averageCost: holding.averageCost,
      marketPrice: holding.marketPrice,
      action: holding.action,
      dailyChangePercentage: holding.dailyChangePercentage,
      oneMonthChangePercentage: holding.oneMonthChangePercentage,
      threeMonthChangePercentage: holding.threeMonthChangePercentage,
      horizon: holding.horizon,
      positiveChecks: holding.positiveChecks,
      gateReason: holding.gateReason,
      aiReview: holding.aiReview,
      fno: holding.fno,
      instrumentKey: holding.instrumentKey,
      researchStatus: holding.researchStatus,
      researchBatchId: holding.researchBatchId,
      researchPublishedAt: holding.researchPublishedAt,
      researchUpdatedAt: holding.researchUpdatedAt,
      relativeVolume: holding.relativeVolume,
      enrichment: holding.enrichment
    }));
  }

  private toRawHoldings(
    holdings: BrokerPortfolioSummary['holdings']
  ): Holding[] {
    return holdings.map(holding => ({
      symbol: holding.symbol,
      exchange: holding.exchange,
      assetType: holding.assetType,
      quantity: holding.quantity,
      averageCost: holding.averageCost,
      marketPrice: holding.marketPrice,
      action: holding.action,
      dailyChangePercentage: holding.dailyChangePercentage,
      oneMonthChangePercentage: holding.oneMonthChangePercentage,
      threeMonthChangePercentage: holding.threeMonthChangePercentage,
      horizon: holding.horizon,
      positiveChecks: holding.positiveChecks,
      gateReason: holding.gateReason,
      aiReview: holding.aiReview,
      fno: holding.fno,
      instrumentKey: holding.instrumentKey,
      researchStatus: holding.researchStatus,
      researchBatchId: holding.researchBatchId,
      researchPublishedAt: holding.researchPublishedAt,
      researchUpdatedAt: holding.researchUpdatedAt,
      relativeVolume: holding.relativeVolume,
      enrichment: holding.enrichment ?? {
        instrumentKey: holding.instrumentKey,
        action: holding.action,
        dailyChangePercentage: holding.dailyChangePercentage,
        oneMonthChangePercentage: holding.oneMonthChangePercentage,
        threeMonthChangePercentage: holding.threeMonthChangePercentage,
        horizon: holding.horizon,
        positiveChecks: holding.positiveChecks,
        gateReason: holding.gateReason,
        aiReview: holding.aiReview,
        fno: holding.fno,
        researchStatus: holding.researchStatus
      }
    }));
  }

  private currentScopeKey(): string | null {
    const state = this.authentication.state();
    const scope = state.storageScope;
    if (state.status !== 'authenticated' || !state.authenticated || scope === null) {
      return null;
    }
    return scope.kind === 'local' ? 'local' : scope.id;
  }

  private isCurrentScope(expected: string): boolean {
    return this.currentScopeKey() === expected;
  }

  private isSelectedBroker(broker: BrokerId): boolean {
    const selected = this.store.selectSignal(selectSelectedBrokerId)();
    return selected === null || selected === broker;
  }

  private isBrokerDisconnected(broker: BrokerId): boolean {
    const descriptor = this.store.selectSignal(selectBrokers)().find(
      item => item.id === broker
    );
    return descriptor !== undefined && descriptor.connectionStatus !== 'CONNECTED';
  }

  private cancelSyncForScopeOrConnection(broker: BrokerId) {
    return this.actions$.pipe(
      ofType(
        clearAuthenticationScopedState,
        actions.disconnectBroker,
        actions.initiateBrokerConnection
      ),
      filter(action =>
        action.type === clearAuthenticationScopedState.type
        || action.broker === broker
      )
    );
  }

  private afterSeconds(timestamp: string, seconds: number): string {
    const parsed = Date.parse(timestamp);
    return new Date((Number.isNaN(parsed) ? Date.now() : parsed) + seconds * 1000)
      .toISOString();
  }

  private nextAutoRefreshAt(
    attemptedAt: string,
    httpStatus: number | undefined
  ): string {
    const retryAt = Date.parse(this.afterSeconds(
      attemptedAt,
      httpStatus === 423 ? 600 : 60
    ));
    if (httpStatus !== 423) {
      return new Date(retryAt).toISOString();
    }

    const local = new Date(Date.parse(attemptedAt) + 330 * 60_000);
    const localMinutes = local.getUTCHours() * 60 + local.getUTCMinutes();
    if (localMinutes < 90 || localMinutes >= 23 * 60 + 55) {
      const nextDay = localMinutes >= 23 * 60 + 55 ? 1 : 0;
      const settlementDate = Date.UTC(
        local.getUTCFullYear(),
        local.getUTCMonth(),
        local.getUTCDate() + nextDay,
        1,
        30
      ) - 330 * 60_000;
      return new Date(Math.max(retryAt, settlementDate)).toISOString();
    }
    return new Date(retryAt).toISOString();
  }
}

function feedSucceeded(
  result: BrokerSyncResponse,
  feed: BrokerSyncFeed
): boolean {
  return result.feedDiagnostics[feed]?.status === 'SUCCESS';
}

function latestIso(values: readonly string[]): string | null {
  return values.length === 0
    ? null
    : values.reduce((latest, current) =>
        Date.parse(current) > Date.parse(latest) ? current : latest
      );
}

function emptySummary(): BrokerPortfolioSummary {
  return {
    grossExposure: 0,
    netMarketValue: 0,
    investedValue: 0,
    profitLoss: 0,
    returnPercentage: 0,
    holdings: []
  };
}

function emptyResult(broker: BrokerId, attemptedAt: string): BrokerSyncResponse {
  const nextAutoRefreshAt = new Date(Date.parse(attemptedAt) + 60_000).toISOString();
  const feedDiagnostics = Object.fromEntries(DATA_FEEDS.map(feed => [
    feed,
    {
      status: 'ERROR' as const,
      message: 'No synchronization result is available yet.',
      attemptedAt,
      completedAt: null,
      httpStatus: null,
      retryAt: nextAutoRefreshAt,
      lastSuccessfulAt: null
    }
  ]));
  return {
    broker,
    availableCash: null,
    holdings: emptySummary(),
    positions: emptySummary(),
    mutualFunds: emptySummary(),
    mutualFundHoldings: [],
    portfolio: emptySummary(),
    fetchedAt: attemptedAt,
    accountIdentity: null,
    attemptedAt,
    lastSuccessfulSyncAt: null,
    nextAutoRefreshAt,
    feedDiagnostics,
    syncError: null
  };
}
