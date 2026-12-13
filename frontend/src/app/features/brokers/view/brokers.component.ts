import { Component, OnInit, effect, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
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
import { AUTHENTICATION, AuthenticationState } from '../../../core/auth/authentication';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';

@Component({
  selector: 'app-brokers',
  standalone: true,
  imports: [
    MatButtonModule,
    MatCardModule,
    RouterLink,
    ErrorMessageComponent,
    LoadingComponent
  ],
  templateUrl: './brokers.component.html',
  styleUrl: './brokers.component.scss'
})
export class BrokersComponent implements OnInit {
  private readonly store = inject(Store);
  private readonly route = inject(ActivatedRoute);
  private readonly authentication = inject(AUTHENTICATION);
  private readonly settingsStorage = inject(SettingsStorageService);

  readonly storageConsent = signal(false);
  readonly settingsError = signal<string | null>(null);
  readonly callbackMessage = signal<string | null>(null);
  readonly brokers = this.store.selectSignal(selectBrokers);
  readonly initiations = this.store.selectSignal(selectBrokerInitiations);
  readonly syncResults = this.store.selectSignal(selectBrokerSyncResults);
  readonly loading = this.store.selectSignal(selectBrokersLoading);
  readonly error = this.store.selectSignal(selectBrokersError);
  private activeScopeKey: string | null = null;
  private scopeGeneration = 0;

  constructor() {
    effect(() => {
      const scopeKey = this.scopeKey(this.authentication.state());
      if (scopeKey === this.activeScopeKey) {
        return;
      }
      this.activeScopeKey = scopeKey;
      const generation = ++this.scopeGeneration;
      this.storageConsent.set(false);
      this.settingsError.set(null);
      if (scopeKey !== null) {
        void this.loadStoredConsent(scopeKey, generation);
      }
    });
  }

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
    if (!this.storageConsent() || !this.canStartConnection(broker)) {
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

  sync(broker: BrokerDescriptor): void {
    this.store.dispatch(syncBroker({ broker: broker.id }));
  }

  canStartConnection(broker: BrokerDescriptor): boolean {
    return this.storageConsent()
      && broker.authorizationAvailable
      && broker.connectionStatus !== 'CONNECTED'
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

  private async loadStoredConsent(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    try {
      const preferences = await this.settingsStorage.getPreferences();
      if (this.isCurrentScope(scopeKey, generation)) {
        this.storageConsent.set(preferences.brokerCredentialStorageConsent);
      }
    } catch {
      if (this.isCurrentScope(scopeKey, generation)) {
        this.settingsError.set('Could not load broker consent from User Settings.');
      }
    }
  }

  private scopeKey(state: AuthenticationState): string | null {
    if (
      state.status !== 'authenticated'
      || !state.authenticated
      || state.storageScope === null
    ) {
      return null;
    }
    return state.storageScope.kind === 'local'
      ? 'local'
      : state.storageScope.id;
  }

  private isCurrentScope(scopeKey: string, generation: number): boolean {
    return this.scopeGeneration === generation
      && this.activeScopeKey === scopeKey
      && this.scopeKey(this.authentication.state()) === scopeKey;
  }
}
