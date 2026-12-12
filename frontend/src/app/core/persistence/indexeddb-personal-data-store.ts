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
      const transaction = db.transaction(store, mode);
      return operation(transaction);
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
    const opening = new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(database, 1);
      request.onupgradeneeded = () => {
        if (!request.result.objectStoreNames.contains(store)) {
          request.result.createObjectStore(store);
        }
      };
      request.onerror = () => reject(request.error);
      request.onsuccess = () => resolve(request.result);
    });
    this.stores.set(cacheKey, opening);
    return opening;
  }

  private request<T>(request: IDBRequest<T>): Promise<T> {
    return new Promise((resolve, reject) => {
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  }
}
