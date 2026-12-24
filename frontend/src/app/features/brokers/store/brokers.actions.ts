import { createAction, props } from '@ngrx/store';
import {
  BrokerConnectionInitiation,
  BrokerConnectionStatus,
  BrokerDescriptor,
  BrokerId,
  BrokerSyncResponse
} from '../model/broker.models';

export const loadBrokers = createAction('[Brokers] Load');
export const loadBrokersForSnapshotRestore = createAction(
  '[Brokers] Load For Snapshot Restore'
);
export const loadBrokersSuccess = createAction(
  '[Brokers] Load Success',
  props<{ brokers: BrokerDescriptor[]; restoreSnapshotOnly?: boolean }>()
);
export const setSelectedBroker = createAction(
  '[Brokers] Select Broker',
  props<{
    broker: BrokerId | null;
    restoreSnapshotOnly?: boolean;
    preservePortfolio?: boolean;
  }>()
);
export const initiateBrokerConnection = createAction(
  '[Brokers] Initiate Connection',
  props<{ broker: BrokerId; consentToStoreCredentials: boolean }>()
);
export const initiateBrokerConnectionSuccess = createAction(
  '[Brokers] Initiate Connection Success',
  props<{ initiation: BrokerConnectionInitiation }>()
);
export const syncBroker = createAction(
  '[Brokers] Sync',
  props<{ broker: BrokerId; manual?: boolean; requestedAt?: string }>()
);
export const setBrokerAutoRefreshEnabled = createAction(
  '[Brokers] Set Auto Refresh',
  props<{ enabled: boolean }>()
);
export const disconnectBroker = createAction(
  '[Brokers] Disconnect',
  props<{ broker: BrokerId; previousStatus: BrokerConnectionStatus }>()
);
export const disconnectBrokerSuccess = createAction(
  '[Brokers] Disconnect Success',
  props<{ broker: BrokerId; status: BrokerDescriptor['connectionStatus']; message: string }>()
);
export const disconnectBrokerFailure = createAction(
  '[Brokers] Disconnect Failure',
  props<{
    broker: BrokerId;
    status: BrokerConnectionStatus;
    message: string;
  }>()
);
export const syncBrokerSuccess = createAction(
  '[Brokers] Sync Success',
  props<{ result: BrokerSyncResponse }>()
);
export const syncBrokerFailure = createAction(
  '[Brokers] Sync Failure',
  props<{
    broker: BrokerId;
    message: string;
    attemptedAt?: string;
    nextAutoRefreshAt?: string;
    result?: BrokerSyncResponse;
  }>()
);
export const restoreBrokerSyncSnapshot = createAction(
  '[Brokers] Restore Sync Snapshot',
  props<{ result: BrokerSyncResponse }>()
);
export const brokersFailure = createAction(
  '[Brokers] Failure',
  props<{ message: string }>()
);
