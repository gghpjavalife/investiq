import 'fake-indexeddb/auto';
import { IndexedDbPersonalDataStore } from './indexeddb-personal-data-store';

describe('IndexedDbPersonalDataStore', () => {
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
      await new Promise<void>((resolve, reject) => {
        const request = indexedDB.deleteDatabase(database);
        request.onsuccess = () => resolve();
        request.onerror = () => reject(request.error);
        request.onblocked = () => reject(new Error('IndexedDB test cleanup was blocked.'));
      });
    }
  });
});
