import 'fake-indexeddb/auto';
import { IndexedDbPersonalDataStore } from './indexeddb-personal-data-store';

describe('IndexedDbPersonalDataStore', () => {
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

  async function addStoreAtNextVersion(
    database: string,
    storeName: string
  ): Promise<void> {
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
    const database = `investiq-test-${crypto.randomUUID()}`;
    const store = new IndexedDbPersonalDataStore();

    try {
      await store.put(database, 'portfolio', { symbol: 'ABC' }, 'holdings');
      await store.put(database, 'research-cart', [{ ticker: 'ABC' }], 'items');
      await store.put(database, 'settings', {
        inAppMarketExitAlertsEnabled: true,
        emailAlertsEnabled: false,
        whatsappAlertsEnabled: false
      }, 'application-preferences');

      await expect(
        store.get(database, 'portfolio', 'holdings')
      ).resolves.toEqual({ symbol: 'ABC' });
      await expect(
        store.get(database, 'research-cart', 'items')
      ).resolves.toEqual([{ ticker: 'ABC' }]);
      await expect(
        store.get(database, 'settings', 'application-preferences')
      ).resolves.toEqual({
        inAppMarketExitAlertsEnabled: true,
        emailAlertsEnabled: false,
        whatsappAlertsEnabled: false
      });
    } finally {
      await deleteDatabase(database);
    }
  });

  it('reopens stored data after an external schema upgrade and simulated reload', async () => {
    const database = `investiq-test-${crypto.randomUUID()}`;
    const store = new IndexedDbPersonalDataStore();
    const holding = [{ symbol: 'ABC', quantity: 2 }];

    try {
      await store.put(database, 'portfolio', holding, 'holdings');
      await addStoreAtNextVersion(database, 'future-feature');

      await expect(store.get(database, 'portfolio', 'holdings')).resolves.toEqual(holding);
      const reloadedStore = new IndexedDbPersonalDataStore();
      await expect(
        reloadedStore.get(database, 'portfolio', 'holdings')
      ).resolves.toEqual(holding);
      await reloadedStore.put(database, 'future-feature', { ready: true }, 'state');
      await expect(
        reloadedStore.get(database, 'future-feature', 'state')
      ).resolves.toEqual({ ready: true });
    } finally {
      await deleteDatabase(database);
    }
  });

  it('keeps records isolated between local database namespaces', async () => {
    const firstDatabase = `investiq-test-${crypto.randomUUID()}`;
    const secondDatabase = `investiq-test-${crypto.randomUUID()}`;
    const store = new IndexedDbPersonalDataStore();

    try {
      await store.put(firstDatabase, 'portfolio', { symbol: 'ABC' }, 'holdings');
      await store.put(secondDatabase, 'portfolio', { symbol: 'XYZ' }, 'holdings');

      await expect(
        store.get(firstDatabase, 'portfolio', 'holdings')
      ).resolves.toEqual({ symbol: 'ABC' });
      await expect(
        store.get(secondDatabase, 'portfolio', 'holdings')
      ).resolves.toEqual({ symbol: 'XYZ' });
    } finally {
      await Promise.all([
        deleteDatabase(firstDatabase),
        deleteDatabase(secondDatabase)
      ]);
    }
  });

  it('reopens a cached connection after the database is unexpectedly closed', async () => {
    const database = `investiq-test-${crypto.randomUUID()}`;
    const store = new IndexedDbPersonalDataStore();
    const originalTransaction = IDBDatabase.prototype.transaction;
    let connection: IDBDatabase | undefined;
    const transactionSpy = vi.spyOn(
      IDBDatabase.prototype,
      'transaction'
    ).mockImplementation(function (
      this: IDBDatabase,
      storeNames: string | Iterable<string>,
      mode?: IDBTransactionMode,
      options?: IDBTransactionOptions
    ) {
      connection = this;
      return originalTransaction.call(this, storeNames, mode, options);
    });

    try {
      await store.put(database, 'portfolio', { symbol: 'ABC' }, 'holdings');
      if (!connection) {
        throw new Error('The IndexedDB connection was not captured.');
      }
      connection.close();
      transactionSpy.mockRestore();

      await expect(
        store.get(database, 'portfolio', 'holdings')
      ).resolves.toEqual({ symbol: 'ABC' });
    } finally {
      transactionSpy.mockRestore();
      await deleteDatabase(database);
    }
  });

  it('rejects a write when its IndexedDB transaction aborts after request success', async () => {
    const database = `investiq-test-${crypto.randomUUID()}`;
    const store = new IndexedDbPersonalDataStore();
    const originalPut = IDBObjectStore.prototype.put;
    const putSpy = vi.spyOn(IDBObjectStore.prototype, 'put').mockImplementation(
      function (this: IDBObjectStore, value: unknown, key?: IDBValidKey) {
        const request = originalPut.call(this, value, key);
        request.addEventListener(
          'success',
          () => this.transaction.abort(),
          { once: true }
        );
        return request;
      }
    );

    try {
      await expect(
        store.put(database, 'portfolio', { symbol: 'ABC' }, 'holdings')
      ).rejects.toThrow();
      await expect(
        store.get(database, 'portfolio', 'holdings')
      ).resolves.toBeUndefined();
    } finally {
      putSpy.mockRestore();
      await deleteDatabase(database);
    }
  });
});
