import { Injectable, inject } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import { BrokerId, BrokerSyncResponse } from '../../brokers/model/broker.models';
import { Holding } from '../model/portfolio.models';

export interface StoredBrokerSyncSnapshot {
  metadata: BrokerSyncMetadata;
  snapshot: BrokerSyncResponse | null;
}

export interface BrokerSyncMetadata {
  broker: BrokerId;
  accountIdentity: BrokerSyncResponse['accountIdentity'];
  fetchedAt: string;
  attemptedAt: string;
  lastSuccessfulSyncAt: string | null;
  nextAutoRefreshAt: string;
  feedDiagnostics: BrokerSyncResponse['feedDiagnostics'];
  syncError?: string | null;
}

@Injectable()
export class PortfolioStorageService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly storeName = 'portfolio';

  getHoldings(): Promise<Holding[]> {
    return this.store
      .get<Holding[]>(this.storeName, 'holdings')
      .then(holdings => holdings ?? []);
  }

  saveHoldings(holdings: Holding[]): Promise<IDBValidKey> {
    return this.store.put(this.storeName, holdings, 'holdings');
  }

  async loadBrokerSyncSnapshot(
    broker: BrokerId
  ): Promise<StoredBrokerSyncSnapshot | undefined> {
    const stored = await this.store.get<{
      metadata: BrokerSyncMetadata;
      snapshotKey: string | null;
    }>(this.storeName, this.metadataKey(broker));
    if (!stored) {
      return undefined;
    }
    if (!stored.snapshotKey) {
      return { metadata: stored.metadata, snapshot: null };
    }
    const snapshot = await this.store.get<BrokerSyncResponse>(
      this.storeName,
      stored.snapshotKey
    );
    return { metadata: stored.metadata, snapshot: snapshot ?? null };
  }

  loadBrokerSyncSnapshotForIdentity(
    broker: BrokerId,
    accountIdentifier: string
  ): Promise<BrokerSyncResponse | undefined> {
    return this.store.get<BrokerSyncResponse>(
      this.storeName,
      this.snapshotKey(broker, accountIdentifier)
    );
  }

  loadLastSelectedBroker(): Promise<BrokerId | null> {
    return this.store.get<BrokerId>(this.storeName, 'broker-selection:last')
      .then(broker => broker ?? null);
  }

  async saveLastSelectedBroker(broker: BrokerId | null): Promise<void> {
    const key = 'broker-selection:last';
    if (broker === null) {
      await this.store.delete(this.storeName, key);
      return;
    }
    await this.store.put(this.storeName, broker, key);
  }

  async saveBrokerSyncSnapshot(result: BrokerSyncResponse): Promise<void> {
    const accountIdentifier = result.accountIdentity?.identifier?.trim();
    const snapshotKey = accountIdentifier
      ? this.snapshotKey(result.broker, accountIdentifier)
      : null;
    if (snapshotKey) {
      const previous = await this.store.get<BrokerSyncResponse>(
        this.storeName,
        snapshotKey
      );
      if (!previous || !sameBrokerData(previous, result)) {
        await this.store.put(this.storeName, result, snapshotKey);
      }
    }
    const {
      broker,
      accountIdentity,
      fetchedAt,
      attemptedAt,
      lastSuccessfulSyncAt,
      nextAutoRefreshAt,
      feedDiagnostics,
      syncError
    } = result;
    await this.store.put(
      this.storeName,
      {
        metadata: {
          broker,
          accountIdentity,
          fetchedAt,
          attemptedAt,
          lastSuccessfulSyncAt,
          nextAutoRefreshAt,
          feedDiagnostics,
          syncError
        },
        snapshotKey
      },
      this.metadataKey(result.broker)
    );
  }

  clearBrokerSyncPointer(broker: BrokerId): Promise<void> {
    return this.store.delete(this.storeName, this.metadataKey(broker));
  }

  private metadataKey(broker: BrokerId): string {
    return `broker-sync-metadata:${broker}`;
  }

  private snapshotKey(broker: BrokerId, accountIdentifier: string): string {
    return `broker-sync:${broker}:${encodeURIComponent(accountIdentifier)}`;
  }
}

function sameBrokerData(
  left: BrokerSyncResponse,
  right: BrokerSyncResponse
): boolean {
  return JSON.stringify([
    left.accountIdentity,
    left.availableCash,
    left.holdings,
    left.positions,
    left.mutualFunds,
    left.mutualFundHoldings,
    left.portfolio
  ]) === JSON.stringify([
    right.accountIdentity,
    right.availableCash,
    right.holdings,
    right.positions,
    right.mutualFunds,
    right.mutualFundHoldings,
    right.portfolio
  ]);
}
