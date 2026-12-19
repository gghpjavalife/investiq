import { createSelector } from '@ngrx/store';
import { BrokersState } from './brokers.reducer';

export interface BrokersRootState {
  brokers: BrokersState;
}

export const selectBrokersState = (state: BrokersRootState) => state.brokers;
export const selectBrokers = createSelector(
  selectBrokersState,
  state => state.brokers
);
export const selectSelectedBrokerId = createSelector(
  selectBrokersState,
  state => state.selectedBrokerId
);
export const selectBrokerInitiations = createSelector(
  selectBrokersState,
  state => state.initiations
);
export const selectBrokerSyncResults = createSelector(
  selectBrokersState,
  state => state.syncResults
);
export const selectBrokerSyncErrors = createSelector(
  selectBrokersState,
  state => state.syncErrors
);
export const selectBrokerAutoRefreshEnabled = createSelector(
  selectBrokersState,
  state => state.autoRefreshEnabled
);
export const selectBrokersLoading = createSelector(
  selectBrokersState,
  state => state.loading
);
export const selectBrokersError = createSelector(
  selectBrokersState,
  state => state.error
);
