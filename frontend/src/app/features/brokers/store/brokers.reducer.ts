import { createReducer, on } from '@ngrx/store';
import { BrokerConnectionInitiation, BrokerDescriptor, BrokerId, BrokerSyncResponse } from '../model/broker.models';
import * as actions from './brokers.actions';

export interface BrokersState {
  brokers: BrokerDescriptor[];
  initiations: Partial<Record<BrokerId, BrokerConnectionInitiation>>;
  syncResults: Partial<Record<BrokerId, BrokerSyncResponse>>;
  syncErrors: Partial<Record<BrokerId, string>>;
  loading: boolean;
  error: string | null;
}

export const initialBrokersState: BrokersState = {
  brokers: [],
  initiations: {},
  syncResults: {},
  syncErrors: {},
  loading: false,
  error: null
};

export const brokersReducer = createReducer(
  initialBrokersState,
  on(actions.loadBrokers, state => ({ ...state, loading: true, error: null })),
  on(actions.loadBrokersSuccess, (state, { brokers }) => ({
    ...state,
    brokers,
    loading: false
  })),
  on(actions.initiateBrokerConnection, state => ({
    ...state,
    loading: true,
    error: null
  })),
  on(actions.initiateBrokerConnectionSuccess, (state, { initiation }) => ({
    ...state,
    loading: false,
    initiations: { ...state.initiations, [initiation.broker]: initiation }
  })),
  on(actions.disconnectBroker, state => ({
    ...state,
    loading: true,
    error: null
  })),
  on(actions.disconnectBrokerSuccess, (state, { broker, status, message }) => ({
    ...state,
    loading: false,
    brokers: state.brokers.map(item => item.id === broker
      ? { ...item, connectionStatus: status, connectionMessage: message }
      : item)
  })),
  on(actions.syncBroker, (state, { broker }) => {
    const syncErrors = { ...state.syncErrors };
    delete syncErrors[broker];
    return { ...state, loading: true, error: null, syncErrors };
  }),
  on(actions.syncBrokerSuccess, (state, { result }) => {
    const syncErrors = { ...state.syncErrors };
    delete syncErrors[result.broker];
    return {
      ...state,
      loading: false,
      error: null,
      syncResults: { ...state.syncResults, [result.broker]: result },
      syncErrors
    };
  }),
  on(actions.syncBrokerFailure, (state, { broker, message }) => ({
    ...state,
    loading: false,
    error: message,
    syncErrors: { ...state.syncErrors, [broker]: message }
  })),
  on(actions.brokersFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message
  }))
);
