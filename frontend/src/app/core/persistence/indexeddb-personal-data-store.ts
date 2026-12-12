import { Injectable } from '@angular/core';
import { PersonalDataStore } from './personal-data-store';

@Injectable()
export class IndexedDbPersonalDataStore implements PersonalDataStore {
  private readonly stores = new Map<string, Promise<IDBDatabase>>();

  get<T>(database: string, store: string, key: IDBValidKey): Promise<T | undefined> {
    return this.withStore(database, store, 'readonly', transaction =>
      this.request<T | undefined>(transaction.objectStore(store).get(key))
    );
  }

  put(database: string, store: string, value: unknown, key?: IDBValidKey): Promise<IDBValidKey> {
    return this.withStore(database, store, 'readwrite', transaction =>
      this.request(
        key === undefined
          ? transaction.objectStore(store).put(value)
          : transaction.objectStore(store).put(value, key)
      )
    );
  }

  delete(database: string, store: string, key: IDBValidKey): Promise<void> {
    return this.withStore(database, store, 'readwrite', transaction =>
      this.request<undefined>(transaction.objectStore(store).delete(key))
    );
  }

  clear(database: string, store: string): Promise<void> {
    return this.withStore(database, store, 'readwrite', transaction =>
      this.request<undefined>(transaction.objectStore(store).clear())
    );
  }

  private withStore<T>(
    database: string,
    store: string,
    mode: IDBTransactionMode,
    operation: (transaction: IDBTransaction) => Promise<T>
  ): Promise<T> {
    return this.open(database, store).then(db => {
      try {
        return this.execute(db, store, mode, operation);
      } catch (error: unknown) {
        if (!(error instanceof DOMException) || error.name !== 'InvalidStateError') {
          throw error;
        }
        return this.evictConnection(database, store, db)
          .then(() => this.open(database, store))
          .then(reopened => this.execute(reopened, store, mode, operation));
      }
    });
  }

  private execute<T>(
    db: IDBDatabase,
    store: string,
    mode: IDBTransactionMode,
    operation: (transaction: IDBTransaction) => Promise<T>
  ): Promise<T> {
    const transaction = db.transaction(store, mode);
    const completion = this.waitForTransaction(transaction);
    return operation(transaction).then(result => completion.then(() => result));
  }

  private evictConnection(
    database: string,
    store: string,
    db: IDBDatabase
  ): Promise<void> {
    const cacheKey = `${database}:${store}`;
    const opening = this.stores.get(cacheKey);
    if (!opening) {
      return Promise.resolve();
    }
    return opening.then(cached => {
      if (cached === db && this.stores.get(cacheKey) === opening) {
        this.stores.delete(cacheKey);
      }
    });
  }

  private open(database: string, store: string): Promise<IDBDatabase> {
    const cacheKey = `${database}:${store}`;
    const existing = this.stores.get(cacheKey);
    if (existing) {
      return existing;
    }
    if (typeof indexedDB === 'undefined') {
      return Promise.reject(new Error('IndexedDB is unavailable'));
    }
    const opening = this.openDatabaseForStore(database, store);
    this.stores.set(cacheKey, opening);
    void opening.catch(() => {
      if (this.stores.get(cacheKey) === opening) {
        this.stores.delete(cacheKey);
      }
    });
    return opening;
  }

  private openDatabaseForStore(
    database: string,
    store: string
  ): Promise<IDBDatabase> {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open(database);
      request.onupgradeneeded = () => this.createStoreIfNeeded(request.result, store);
      request.onerror = () =>
        reject(request.error ?? new Error(`Could not open IndexedDB database "${database}".`));
      request.onsuccess = () => {
        const db = request.result;
        if (db.objectStoreNames.contains(store)) {
          this.trackConnection(database, db);
          resolve(db);
          return;
        }

        const version = db.version + 1;
        db.close();
        const upgrade = indexedDB.open(database, version);
        let blocked = false;
        upgrade.onupgradeneeded = () =>
          this.createStoreIfNeeded(upgrade.result, store);
        upgrade.onerror = () =>
          reject(upgrade.error ?? new Error(`Could not upgrade IndexedDB database "${database}".`));
        upgrade.onblocked = () => {
          blocked = true;
          reject(new Error(`IndexedDB upgrade for "${database}" is blocked by another open connection.`));
        };
        upgrade.onsuccess = () => {
          const upgradedDb = upgrade.result;
          if (blocked) {
            upgradedDb.close();
            return;
          }
          if (!upgradedDb.objectStoreNames.contains(store)) {
            upgradedDb.close();
            reject(new Error(`IndexedDB object store "${store}" was not created.`));
            return;
          }
          this.trackConnection(database, upgradedDb);
          resolve(upgradedDb);
        };
      };
    });
  }

  private createStoreIfNeeded(db: IDBDatabase, store: string): void {
    if (!db.objectStoreNames.contains(store)) {
      db.createObjectStore(store);
    }
  }

  private trackConnection(database: string, db: IDBDatabase): void {
    db.onversionchange = () => {
      db.close();
      const prefix = `${database}:`;
      for (const key of this.stores.keys()) {
        if (key.startsWith(prefix)) {
          this.stores.delete(key);
        }
      }
    };
  }

  private request<T>(request: IDBRequest<T>): Promise<T> {
    return new Promise((resolve, reject) => {
      request.onsuccess = () => resolve(request.result);
      request.onerror = () =>
        reject(request.error ?? new Error('IndexedDB request failed.'));
    });
  }

  private waitForTransaction(transaction: IDBTransaction): Promise<void> {
    const completion = new Promise<void>((resolve, reject) => {
      transaction.addEventListener('complete', () => resolve(), { once: true });
      transaction.addEventListener(
        'abort',
        () => reject(
          transaction.error ?? new Error('IndexedDB transaction was aborted.')
        ),
        { once: true }
      );
    });
    void completion.catch(() => undefined);
    return completion;
  }
}
