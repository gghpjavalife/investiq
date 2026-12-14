import 'fake-indexeddb/auto';
import { signal } from '@angular/core';
import { Authentication, AuthenticationState, PersonalDataScope } from '../auth/authentication';
import { IndexedDbPersonalDataStore } from './indexeddb-personal-data-store';

describe('IndexedDbPersonalDataStore', () => {
  function accountScope(): PersonalDataScope {
    const suffix = crypto.randomUUID().replace(/-/g, '');
    return { kind: 'account', id: `account-${suffix}${suffix}` };
  }

  function authenticationFor(scope: PersonalDataScope): Authentication {
    const state = signal<AuthenticationState>({
      authenticated: true,
      displayName: scope.kind === 'local' ? 'Local user' : null,
      mode: scope.kind === 'local' ? 'local' : 'oidc',
      storageScope: scope,
      status: 'authenticated',
      error: null,
    });
    return {
      state,
      initialize: async () => undefined,
      login: () => undefined,
      logout: async () => undefined,
      csrfHeader: () => null,
      markSessionExpired: () => undefined,
    };
  }

  function databaseFor(scope: PersonalDataScope): string {
    return scope.kind === 'local' ? 'investiq-local' : `investiq-${scope.id}`;
  }

  async function deleteDatabase(database: string): Promise<void> {
    await new Promise<void>((resolve, reject) => {
      const request = indexedDB.deleteDatabase(database);
      request.onsuccess = () => resolve();
      request.onerror = () => reject(request.error);
      request.onblocked = () => reject(new Error('IndexedDB test cleanup was blocked.'));
    });
  }

  async function databaseVersion(database: string): Promise<number> {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open(database);
      request.onsuccess = () => {
        const db = request.result;
        const version = db.version;
        db.close();
        resolve(version);
      };
      request.onerror = () => reject(request.error);
    });
  }

  async function databaseValue<T>(
    database: string,
    store: string,
    key: IDBValidKey,
  ): Promise<T | undefined> {
    const db = await new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(database);
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    return new Promise<T | undefined>((resolve, reject) => {
      const request = db.transaction(store, 'readonly').objectStore(store).get(key);
      request.onsuccess = () => {
        db.close();
        resolve(request.result as T | undefined);
      };
      request.onerror = () => {
        db.close();
        reject(request.error);
      };
    });
  }

  async function addStoreAtNextVersion(database: string, storeName: string): Promise<void> {
    const request = indexedDB.open(database, (await databaseVersion(database)) + 1);
    await new Promise<void>((resolve, reject) => {
      request.onupgradeneeded = () => request.result.createObjectStore(storeName);
      request.onsuccess = () => {
        request.result.close();
        resolve();
      };
      request.onerror = () => reject(request.error);
    });
  }

  it('creates new object stores without losing existing store data', async () => {
    const scope = accountScope();
    const database = databaseFor(scope);
    const store = new IndexedDbPersonalDataStore(authenticationFor(scope));

    try {
      await store.put('portfolio', { symbol: 'ABC' }, 'holdings');
      await store.put('research-cart', [{ ticker: 'ABC' }], 'items');
      await store.put(
        'settings',
        {
          inAppMarketExitAlertsEnabled: true,
          emailAlertsEnabled: false,
          whatsappAlertsEnabled: false,
        },
        'application-preferences',
      );

      await expect(store.get('portfolio', 'holdings')).resolves.toEqual({ symbol: 'ABC' });
      await expect(store.get('research-cart', 'items')).resolves.toEqual([{ ticker: 'ABC' }]);
      await expect(store.get('settings', 'application-preferences')).resolves.toEqual({
        inAppMarketExitAlertsEnabled: true,
        emailAlertsEnabled: false,
        whatsappAlertsEnabled: false,
      });
    } finally {
      await deleteDatabase(database);
    }
  });

  it('serializes first-use store creation for concurrent features', async () => {
    const scope = accountScope();
    const database = databaseFor(scope);
    const store = new IndexedDbPersonalDataStore(authenticationFor(scope));

    try {
      const values = await Promise.all([
        store.get('portfolio', 'holdings'),
        store.get('settings', 'application-preferences'),
        store.get('research-cart', 'items'),
        store.get('watchlists', 'scannerSymbols'),
      ]);

      expect(values).toEqual([undefined, undefined, undefined, undefined]);
      await expect(store.put('settings', { ready: true }, 'application-preferences')).resolves.toBe(
        'application-preferences',
      );
    } finally {
      await deleteDatabase(database);
    }
  });

  it('reopens stored data after an external schema upgrade and simulated reload', async () => {
    const scope = accountScope();
    const database = databaseFor(scope);
    const authentication = authenticationFor(scope);
    const store = new IndexedDbPersonalDataStore(authentication);
    const holding = [{ symbol: 'ABC', quantity: 2 }];

    try {
      await store.put('portfolio', holding, 'holdings');
      await addStoreAtNextVersion(database, 'future-feature');

      await expect(store.get('portfolio', 'holdings')).resolves.toEqual(holding);
      const reloadedStore = new IndexedDbPersonalDataStore(authentication);
      await expect(reloadedStore.get('portfolio', 'holdings')).resolves.toEqual(holding);
      await reloadedStore.put('future-feature', { ready: true }, 'state');
      await expect(reloadedStore.get('future-feature', 'state')).resolves.toEqual({ ready: true });
    } finally {
      await deleteDatabase(database);
    }
  });

  it('keeps authenticated account records isolated and switches scopes without migration', async () => {
    const firstScope = accountScope();
    const secondScope = accountScope();
    const firstDatabase = databaseFor(firstScope);
    const secondDatabase = databaseFor(secondScope);
    const authentication = authenticationFor(firstScope);
    const store = new IndexedDbPersonalDataStore(authentication);

    try {
      await store.put('portfolio', { owner: 'A', symbol: 'ABC' }, 'holdings');
      authentication.state.set({
        ...authentication.state(),
        mode: 'oidc',
        storageScope: secondScope,
      });
      await expect(store.get('portfolio', 'holdings')).resolves.toBeUndefined();
      await store.put('portfolio', { owner: 'B', symbol: 'XYZ' }, 'holdings');

      authentication.state.set({
        ...authentication.state(),
        mode: 'oidc',
        storageScope: firstScope,
      });
      await expect(store.get('portfolio', 'holdings')).resolves.toEqual({
        owner: 'A',
        symbol: 'ABC',
      });
      authentication.state.set({
        ...authentication.state(),
        mode: 'oidc',
        storageScope: secondScope,
      });
      await expect(store.get('portfolio', 'holdings')).resolves.toEqual({
        owner: 'B',
        symbol: 'XYZ',
      });
    } finally {
      await Promise.all([deleteDatabase(firstDatabase), deleteDatabase(secondDatabase)]);
    }
  });

  it('preserves the existing local database and rejects an in-flight read after switching accounts', async () => {
    const localAuthentication = authenticationFor({ kind: 'local' });
    const localStore = new IndexedDbPersonalDataStore(localAuthentication);
    const key = `scope-test-${crypto.randomUUID()}`;
    const localValue = { symbol: 'LOCAL', quantity: 2 };
    const localDatabase = databaseFor({ kind: 'local' });
    const firstAccount = accountScope();
    const accountDatabase = databaseFor(firstAccount);

    try {
      await localStore.put('portfolio', localValue, key);
      await expect(databaseValue(localDatabase, 'portfolio', key)).resolves.toEqual(localValue);
      const reloadedLocalStore = new IndexedDbPersonalDataStore(localAuthentication);
      await expect(reloadedLocalStore.get('portfolio', key)).resolves.toEqual(localValue);

      const accountAuthentication = authenticationFor(firstAccount);
      const accountStore = new IndexedDbPersonalDataStore(accountAuthentication);
      await accountStore.put('portfolio', { symbol: 'ACCOUNT-A' }, key);
      const pendingRead = accountStore.get('portfolio', key);
      const nextScope = accountScope();
      accountAuthentication.state.set({
        ...accountAuthentication.state(),
        storageScope: nextScope,
      });

      await expect(pendingRead).rejects.toThrow('authenticated account changed');
      await expect(accountStore.get('portfolio', key)).resolves.toBeUndefined();
    } finally {
      await localStore.delete('portfolio', key);
      await deleteDatabase(accountDatabase);
    }
  });

  it('refuses personal-data access while authentication has no verified scope', async () => {
    const state = signal<AuthenticationState>({
      authenticated: false,
      displayName: null,
      mode: null,
      storageScope: null,
      status: 'unavailable',
      error: 'Backend authentication is unavailable.',
    });
    const store = new IndexedDbPersonalDataStore({
      state,
      initialize: async () => undefined,
      login: () => undefined,
      logout: async () => undefined,
      csrfHeader: () => null,
      markSessionExpired: () => undefined,
    });

    await expect(store.get('portfolio', 'holdings')).rejects.toThrow('authenticated storage scope');
  });

  it('reopens a cached connection after the database is unexpectedly closed', async () => {
    const scope = accountScope();
    const database = databaseFor(scope);
    const store = new IndexedDbPersonalDataStore(authenticationFor(scope));
    const originalTransaction = IDBDatabase.prototype.transaction;
    let connection: IDBDatabase | undefined;
    const transactionSpy = vi
      .spyOn(IDBDatabase.prototype, 'transaction')
      .mockImplementation(function (
        this: IDBDatabase,
        storeNames: string | Iterable<string>,
        mode?: IDBTransactionMode,
        options?: IDBTransactionOptions,
      ) {
        connection = this;
        return originalTransaction.call(this, storeNames, mode, options);
      });

    try {
      await store.put('portfolio', { symbol: 'ABC' }, 'holdings');
      if (!connection) {
        throw new Error('The IndexedDB connection was not captured.');
      }
      connection.close();
      transactionSpy.mockRestore();

      await expect(store.get('portfolio', 'holdings')).resolves.toEqual({ symbol: 'ABC' });
    } finally {
      transactionSpy.mockRestore();
      await deleteDatabase(database);
    }
  });

  it('rejects a write when its IndexedDB transaction aborts after request success', async () => {
    const scope = accountScope();
    const database = databaseFor(scope);
    const store = new IndexedDbPersonalDataStore(authenticationFor(scope));
    const originalPut = IDBObjectStore.prototype.put;
    const putSpy = vi.spyOn(IDBObjectStore.prototype, 'put').mockImplementation(function (
      this: IDBObjectStore,
      value: unknown,
      key?: IDBValidKey,
    ) {
      const request = originalPut.call(this, value, key);
      request.addEventListener('success', () => this.transaction.abort(), { once: true });
      return request;
    });

    try {
      await expect(store.put('portfolio', { symbol: 'ABC' }, 'holdings')).rejects.toThrow();
      await expect(store.get('portfolio', 'holdings')).resolves.toBeUndefined();
    } finally {
      putSpy.mockRestore();
      await deleteDatabase(database);
    }
  });
});
