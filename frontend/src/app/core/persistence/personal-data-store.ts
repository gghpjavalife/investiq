import { InjectionToken } from '@angular/core';

export interface PersonalDataStore {
  get<T>(store: string, key: IDBValidKey): Promise<T | undefined>;
  put(store: string, value: unknown, key?: IDBValidKey): Promise<IDBValidKey>;
  delete(store: string, key: IDBValidKey): Promise<void>;
  clear(store: string): Promise<void>;
}

export const PERSONAL_DATA_STORE = new InjectionToken<PersonalDataStore>(
  'PERSONAL_DATA_STORE'
);
