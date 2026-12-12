import { Component, OnInit, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { Store } from '@ngrx/store';
import { BrokerDescriptor, BrokerId } from '../model/broker.models';
import { initiateBrokerConnection, loadBrokers, syncBroker } from '../store/brokers.actions';
import {
  selectBrokerInitiations,
  selectBrokerSyncResults,
  selectBrokers,
  selectBrokersError,
  selectBrokersLoading
} from '../store/brokers.selectors';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';

@Component({
  selector: 'app-brokers',
  standalone: true,
  imports: [MatButtonModule, MatCardModule, ErrorMessageComponent, LoadingComponent],
  templateUrl: './brokers.component.html',
  styleUrl: './brokers.component.scss'
})
export class BrokersComponent implements OnInit {
  private readonly store = inject(Store);

  readonly brokers = this.store.selectSignal(selectBrokers);
  readonly initiations = this.store.selectSignal(selectBrokerInitiations);
  readonly syncResults = this.store.selectSignal(selectBrokerSyncResults);
  readonly loading = this.store.selectSignal(selectBrokersLoading);
  readonly error = this.store.selectSignal(selectBrokersError);

  ngOnInit(): void {
    this.store.dispatch(loadBrokers());
  }

  connect(broker: BrokerDescriptor): void {
    this.store.dispatch(initiateBrokerConnection({ broker: broker.id }));
  }

  sync(broker: BrokerDescriptor): void {
    this.store.dispatch(syncBroker({ broker: broker.id }));
  }

  canStartConnection(broker: BrokerDescriptor): boolean {
    return broker.connectionStatus !== 'CONNECTED'
      && broker.authMethod !== 'ANGEL_ONE_CREDENTIAL_TOTP'
      && broker.authMethod !== 'CUSTOM_OPERATOR_CONFIG';
  }

  statusLabel(broker: BrokerDescriptor): string {
    return broker.connectionStatus.replaceAll('_', ' ').toLowerCase();
  }

  brokerId(broker: BrokerDescriptor): BrokerId {
    return broker.id;
  }
}
