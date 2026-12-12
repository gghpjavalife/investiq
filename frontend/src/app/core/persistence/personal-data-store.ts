import { InjectionToken } from '@angular/core';

export interface PersonalDataStore {
  get<T>(database: string, store: string, key: IDBValidKey): Promise<T | undefined>;
  put(database: string, store: string, value: unknown, key?: IDBValidKey): Promise<IDBValidKey>;
  delete(database: string, store: string, key: IDBValidKey): Promise<void>;
  clear(database: string, store: string): Promise<void>;
}

export const PERSONAL_DATA_STORE = new InjectionToken<PersonalDataStore>(
  'PERSONAL_DATA_STORE'
);
