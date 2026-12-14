import { Inject, Injectable } from '@angular/core';
import { AUTHENTICATION, Authentication, PersonalDataScope } from '../auth/authentication';
import { PersonalDataStore } from './personal-data-store';

interface ResolvedPersonalDataScope {
  key: string;
  database: string;
}

@Injectable()
export class IndexedDbPersonalDataStore implements PersonalDataStore {
  private readonly stores = new Map<string, Promise<IDBDatabase>>();
  private readonly databaseOpenQueues = new Map<string, Promise<void>>();

  constructor(@Inject(AUTHENTICATION) private readonly authentication: Authentication) {}

  get<T>(store: string, key: IDBValidKey): Promise<T | undefined> {
    return this.withStore(store, 'readonly', (transaction) =>
      this.request<T | undefined>(transaction.objectStore(store).get(key)),
    );
  }

  put(store: string, value: unknown, key?: IDBValidKey): Promise<IDBValidKey> {
    return this.withStore(store, 'readwrite', (transaction) =>
      this.request(
        key === undefined
          ? transaction.objectStore(store).put(value)
          : transaction.objectStore(store).put(value, key),
      ),
    );
  }

  delete(store: string, key: IDBValidKey): Promise<void> {
    return this.withStore(store, 'readwrite', (transaction) =>
      this.request<undefined>(transaction.objectStore(store).delete(key)),
    );
  }

  clear(store: string): Promise<void> {
    return this.withStore(store, 'readwrite', (transaction) =>
      this.request<undefined>(transaction.objectStore(store).clear()),
    );
  }

  private withStore<T>(
    store: string,
    mode: IDBTransactionMode,
    operation: (transaction: IDBTransaction) => Promise<T>,
  ): Promise<T> {
    let scope: ResolvedPersonalDataScope;
    try {
      scope = this.resolveScope();
    } catch (error: unknown) {
      return Promise.reject(error);
    }

    return this.open(scope.database, store).then((db) => {
      this.assertScope(scope);
      try {
        return this.executeScoped(db, scope, store, mode, operation);
      } catch (error: unknown) {
        if (!(error instanceof DOMException) || error.name !== 'InvalidStateError') {
          throw error;
        }
        return this.evictConnection(scope.database, store, db)
          .then(() => this.open(scope.database, store))
          .then((reopened) => {
            this.assertScope(scope);
            return this.executeScoped(reopened, scope, store, mode, operation);
          });
      }
    });
  }

  private executeScoped<T>(
    db: IDBDatabase,
    scope: ResolvedPersonalDataScope,
    store: string,
    mode: IDBTransactionMode,
    operation: (transaction: IDBTransaction) => Promise<T>,
  ): Promise<T> {
    return this.execute(db, store, mode, operation).then((result) => {
      this.assertScope(scope);
      return result;
    });
  }

  private resolveScope(): ResolvedPersonalDataScope {
    const state = this.authentication.state();
    const scope = state.storageScope;
    if (state.status !== 'authenticated' || !state.authenticated || scope === null) {
      throw new Error('Personal data is unavailable without an authenticated storage scope.');
    }
    if (state.mode === 'local' && scope.kind === 'local') {
      return { key: 'local', database: 'investiq-local' };
    }
    if (
      state.mode === 'oidc' &&
      scope.kind === 'account' &&
      /^account-[a-f0-9]{64}$/.test(scope.id)
    ) {
      return { key: scope.id, database: `investiq-${scope.id}` };
    }
    throw new Error('The authenticated personal-data scope is invalid.');
  }

  private assertScope(expected: ResolvedPersonalDataScope): void {
    let current: ResolvedPersonalDataScope;
    try {
      current = this.resolveScope();
    } catch {
      throw new Error(
        'Personal data access was interrupted because the authenticated account changed.',
      );
    }
    if (current.key !== expected.key || current.database !== expected.database) {
      throw new Error(
        'Personal data access was interrupted because the authenticated account changed.',
      );
    }
  }

  private execute<T>(
    db: IDBDatabase,
    store: string,
    mode: IDBTransactionMode,
    operation: (transaction: IDBTransaction) => Promise<T>,
  ): Promise<T> {
    const transaction = db.transaction(store, mode);
    const completion = this.waitForTransaction(transaction);
    return operation(transaction).then((result) => completion.then(() => result));
  }

  private evictConnection(database: string, store: string, db: IDBDatabase): Promise<void> {
    const cacheKey = `${database}:${store}`;
    const opening = this.stores.get(cacheKey);
    if (!opening) {
      return Promise.resolve();
    }
    return opening.then((cached) => {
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
    const previousOpen = this.databaseOpenQueues.get(database) ?? Promise.resolve();
    const opening = previousOpen
      .catch(() => undefined)
      .then(() => this.openDatabaseForStore(database, store));
    const queueTail = opening.then(
      () => undefined,
      () => undefined,
    );
    this.databaseOpenQueues.set(database, queueTail);
    void queueTail.then(() => {
      if (this.databaseOpenQueues.get(database) === queueTail) {
        this.databaseOpenQueues.delete(database);
      }
    });
    this.stores.set(cacheKey, opening);
    void opening.catch(() => {
      if (this.stores.get(cacheKey) === opening) {
        this.stores.delete(cacheKey);
      }
    });
    return opening;
  }

  private openDatabaseForStore(database: string, store: string): Promise<IDBDatabase> {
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
        upgrade.onupgradeneeded = () => this.createStoreIfNeeded(upgrade.result, store);
        upgrade.onerror = () =>
          reject(upgrade.error ?? new Error(`Could not upgrade IndexedDB database "${database}".`));
        upgrade.onblocked = () => {
          blocked = true;
          reject(
            new Error(`IndexedDB upgrade for "${database}" is blocked by another open connection.`),
          );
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
      request.onerror = () => reject(request.error ?? new Error('IndexedDB request failed.'));
    });
  }

  private waitForTransaction(transaction: IDBTransaction): Promise<void> {
    const completion = new Promise<void>((resolve, reject) => {
      transaction.addEventListener('complete', () => resolve(), { once: true });
      transaction.addEventListener(
        'abort',
        () => reject(transaction.error ?? new Error('IndexedDB transaction was aborted.')),
        { once: true },
      );
    });
    void completion.catch(() => undefined);
    return completion;
  }
}
