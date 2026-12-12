import { TestBed } from '@angular/core/testing';
import { PERSONAL_DATA_STORE, PersonalDataStore } from '../../../core/persistence/personal-data-store';
import { MutualFundHolding } from '../model/mutual-fund.models';
import { MutualFundStorageService } from './mutual-fund-storage.service';

class InMemoryDataStore implements PersonalDataStore {
  private readonly data = new Map<string, unknown>();

  get<T>(_database: string, store: string, key: IDBValidKey): Promise<T | undefined> {
    return Promise.resolve(this.data.get(`${store}:${String(key)}`) as T | undefined);
  }

  put(
    _database: string,
    store: string,
    value: unknown,
    key?: IDBValidKey
  ): Promise<IDBValidKey> {
    const resolvedKey = key ?? 'generated';
    this.data.set(`${store}:${String(resolvedKey)}`, value);
    return Promise.resolve(resolvedKey);
  }

  delete(_database: string, store: string, key: IDBValidKey): Promise<void> {
    this.data.delete(`${store}:${String(key)}`);
    return Promise.resolve();
  }

  clear(_database: string, store: string): Promise<void> {
    for (const key of this.data.keys()) {
      if (key.startsWith(`${store}:`)) {
        this.data.delete(key);
      }
    }
    return Promise.resolve();
  }
}

describe('MutualFundStorageService', () => {
  let service: MutualFundStorageService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        MutualFundStorageService,
        { provide: PERSONAL_DATA_STORE, useClass: InMemoryDataStore }
      ]
    });
    service = TestBed.inject(MutualFundStorageService);
  });

  it('stores personal holdings in its local IndexedDB store', async () => {
    const holding: MutualFundHolding = {
      fund: 'Index fund',
      folio: '',
      isin: '',
      units: 2,
      averageNav: 100,
      latestNav: 110,
      navDate: ''
    };
    await service.saveHoldings([holding]);

    await expect(service.getHoldings()).resolves.toEqual([holding]);
  });

  it('returns an empty list when no local holdings have been saved', async () => {
    await expect(service.getHoldings()).resolves.toEqual([]);
  });
});
