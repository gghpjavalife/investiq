import { createReducer, on } from '@ngrx/store';
import { BrokerConnectionInitiation, BrokerDescriptor, BrokerId, BrokerSyncResponse } from '../model/broker.models';
import * as actions from './brokers.actions';

export interface BrokersState {
  brokers: BrokerDescriptor[];
  initiations: Partial<Record<BrokerId, BrokerConnectionInitiation>>;
  syncResults: Partial<Record<BrokerId, BrokerSyncResponse>>;
  loading: boolean;
  error: string | null;
}

export const initialBrokersState: BrokersState = {
  brokers: [],
  initiations: {},
  syncResults: {},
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
  on(actions.syncBroker, state => ({ ...state, loading: true, error: null })),
  on(actions.syncBrokerSuccess, (state, { result }) => ({
    ...state,
    loading: false,
    syncResults: { ...state.syncResults, [result.broker]: result }
  })),
  on(actions.brokersFailure, (state, { message }) => ({
    ...state,
    loading: false,
    error: message
  }))
);
