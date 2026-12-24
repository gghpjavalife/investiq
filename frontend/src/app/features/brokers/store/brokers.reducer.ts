import { createReducer, on } from '@ngrx/store';
import { BrokerConnectionInitiation, BrokerDescriptor, BrokerId, BrokerSyncResponse } from '../model/broker.models';
import * as actions from './brokers.actions';

export interface BrokersState {
  brokers: BrokerDescriptor[];
  selectedBrokerId: BrokerId | null;
  initiations: Partial<Record<BrokerId, BrokerConnectionInitiation>>;
  syncResults: Partial<Record<BrokerId, BrokerSyncResponse>>;
  syncErrors: Partial<Record<BrokerId, string>>;
  autoRefreshEnabled: boolean;
  loading: boolean;
  error: string | null;
}

export const initialBrokersState: BrokersState = {
  brokers: [],
  selectedBrokerId: null,
  initiations: {},
  syncResults: {},
  syncErrors: {},
  autoRefreshEnabled: true,
  loading: false,
  error: null
};

export const brokersReducer = createReducer(
  initialBrokersState,
  on(actions.loadBrokers, state => ({ ...state, loading: true, error: null })),
  on(actions.loadBrokersForSnapshotRestore, state => ({
    ...state,
    loading: true,
    error: null
  })),
  on(actions.loadBrokersSuccess, (state, { brokers }) => ({
    ...state,
    brokers,
    autoRefreshEnabled: state.brokers.some(broker =>
      broker.connectionStatus === 'CONNECTED'
    ) && !brokers.some(broker => broker.connectionStatus === 'CONNECTED')
      ? false
      : state.autoRefreshEnabled,
    loading: false
  })),
  on(actions.setSelectedBroker, (state, { broker }) => ({
    ...state,
    selectedBrokerId: broker
  })),
  on(actions.setBrokerAutoRefreshEnabled, (state, { enabled }) => ({
    ...state,
    autoRefreshEnabled: enabled
  })),
  on(actions.initiateBrokerConnection, (state, { broker }) => ({
    ...state,
    loading: true,
    error: null,
    syncResults: withoutBroker(state.syncResults, broker),
    syncErrors: withoutBroker(state.syncErrors, broker)
  })),
  on(actions.initiateBrokerConnectionSuccess, (state, { initiation }) => ({
    ...state,
    loading: false,
    initiations: { ...state.initiations, [initiation.broker]: initiation }
  })),
  on(actions.disconnectBroker, (state, { broker }) => ({
    ...state,
    loading: true,
    error: null,
    autoRefreshEnabled: false,
    brokers: state.brokers.map(item => item.id === broker
      ? {
          ...item,
          connectionStatus: 'DISCONNECTING',
          connectionMessage: 'Disconnecting.'
        }
      : item),
    syncResults: withoutBroker(state.syncResults, broker),
    syncErrors: withoutBroker(state.syncErrors, broker)
  })),
  on(actions.disconnectBrokerSuccess, (state, { broker, status, message }) => {
    const brokers = state.brokers.map(item => item.id === broker
      ? { ...item, connectionStatus: status, connectionMessage: message }
      : item);
    const selectedBrokerId = state.selectedBrokerId === broker
      ? brokers.find(item => item.connectionStatus === 'CONNECTED')?.id
        ?? (status === 'CONNECTED' ? broker : null)
      : state.selectedBrokerId;
    return {
      ...state,
      loading: false,
      brokers,
      selectedBrokerId,
      syncResults: withoutBroker(state.syncResults, broker),
      syncErrors: withoutBroker(state.syncErrors, broker)
    };
  }),
  on(actions.disconnectBrokerFailure, (state, { broker, status, message }) => ({
    ...state,
    loading: false,
    error: message,
    brokers: state.brokers.map(item => item.id === broker
      ? { ...item, connectionStatus: status, connectionMessage: message }
      : item)
  })),
  on(actions.syncBroker, (state, { broker, manual, requestedAt }) => {
    const syncErrors = { ...state.syncErrors };
    delete syncErrors[broker];
    const previous = state.syncResults[broker];
    return {
      ...state,
      loading: true,
      error: null,
      syncErrors,
      syncResults: manual && requestedAt && previous
        ? {
            ...state.syncResults,
            [broker]: {
              ...previous,
              nextAutoRefreshAt: requestedAt
            }
          }
        : state.syncResults
    };
  }),
  on(actions.syncBrokerSuccess, (state, { result }) => {
    const syncErrors = { ...state.syncErrors };
    const dataFeedIssue = Object.entries(result.feedDiagnostics ?? {})
      .find(([feed, diagnostic]) =>
        feed !== 'ACCOUNT_PROFILE'
        && (diagnostic?.status === 'ERROR' || diagnostic?.status === 'UNAVAILABLE')
      );
    const message = result.syncError
      ?? dataFeedIssue?.[1]?.message
      ?? null;
    if (message) {
      syncErrors[result.broker] = message;
    } else {
      delete syncErrors[result.broker];
    }
    return {
      ...state,
      loading: false,
      error: message,
      syncResults: { ...state.syncResults, [result.broker]: result },
      syncErrors
    };
  }),
  on(actions.syncBrokerFailure, (
    state,
    { broker, message, attemptedAt, nextAutoRefreshAt, result }
  ) => {
    const previous = state.syncResults[broker];
    const updated = result ?? (previous && attemptedAt && nextAutoRefreshAt
      ? {
          ...previous,
          attemptedAt,
          nextAutoRefreshAt,
          syncError: message
        }
      : previous);
    return {
      ...state,
      loading: false,
      error: message,
      syncResults: updated
        ? { ...state.syncResults, [broker]: updated }
        : state.syncResults,
      syncErrors: { ...state.syncErrors, [broker]: message }
    };
  }),
  on(actions.restoreBrokerSyncSnapshot, (state, { result }) => {
    const syncErrors = { ...state.syncErrors };
    if (result.syncError) {
      syncErrors[result.broker] = result.syncError;
    } else {
      delete syncErrors[result.broker];
    }
    return {
      ...state,
      syncResults: { ...state.syncResults, [result.broker]: result },
      syncErrors
    };
  }),
  on(actions.brokersFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message
  }))
);

function withoutBroker<T>(
  values: Partial<Record<BrokerId, T>>,
  broker: BrokerId
): Partial<Record<BrokerId, T>> {
  const updated = { ...values };
  delete updated[broker];
  return updated;
}
