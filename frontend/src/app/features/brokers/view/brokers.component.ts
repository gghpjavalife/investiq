import { Component, OnInit, inject, signal } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { Store } from '@ngrx/store';
import { BrokerDescriptor, BrokerId } from '../model/broker.models';
import {
  disconnectBroker,
  initiateBrokerConnection,
  loadBrokers,
  syncBroker
} from '../store/brokers.actions';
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
  private readonly route = inject(ActivatedRoute);

  readonly storageConsent = signal(false);
  readonly callbackMessage = signal<string | null>(null);
  readonly brokers = this.store.selectSignal(selectBrokers);
  readonly initiations = this.store.selectSignal(selectBrokerInitiations);
  readonly syncResults = this.store.selectSignal(selectBrokerSyncResults);
  readonly loading = this.store.selectSignal(selectBrokersLoading);
  readonly error = this.store.selectSignal(selectBrokersError);

  ngOnInit(): void {
    const callbackStatus = this.route.snapshot.queryParamMap.get('brokerConnection');
    if (callbackStatus === 'connected') {
      this.callbackMessage.set('Broker authorization completed. Tokens remain on the backend.');
    } else if (callbackStatus === 'error') {
      this.callbackMessage.set(
        'Broker authorization did not complete. No credentials were returned to the browser.'
      );
    }
    this.store.dispatch(loadBrokers());
  }

  connect(broker: BrokerDescriptor): void {
    if (!this.storageConsent()) {
      return;
    }
    this.store.dispatch(initiateBrokerConnection({
      broker: broker.id,
      consentToStoreCredentials: true
    }));
  }

  disconnect(broker: BrokerDescriptor): void {
    this.store.dispatch(disconnectBroker({ broker: broker.id }));
  }

  updateConsent(event: Event): void {
    if (event.target instanceof HTMLInputElement) {
      this.storageConsent.set(event.target.checked);
    }
  }

  sync(broker: BrokerDescriptor): void {
    this.store.dispatch(syncBroker({ broker: broker.id }));
  }

  canStartConnection(broker: BrokerDescriptor): boolean {
    return broker.connectionStatus !== 'CONNECTED'
      && broker.authMethod !== 'ANGEL_ONE_CREDENTIAL_TOTP'
      && broker.authMethod !== 'CUSTOM_OPERATOR_CONFIG';
  }

  canDisconnect(broker: BrokerDescriptor): boolean {
    return broker.connectionStatus === 'CONNECTED' || broker.connectionStatus === 'EXPIRED';
  }

  statusLabel(broker: BrokerDescriptor): string {
    return broker.connectionStatus.replaceAll('_', ' ').toLowerCase();
  }

  brokerId(broker: BrokerDescriptor): BrokerId {
    return broker.id;
  }
}
