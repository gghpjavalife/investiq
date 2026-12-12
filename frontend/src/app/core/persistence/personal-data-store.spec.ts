import { describe, expect, it } from 'vitest';
import { PersonalDataStore } from './personal-data-store';

class InMemoryPersonalDataStore implements PersonalDataStore {
  private readonly data = new Map<string, unknown>();

  get<T>(_store: string, key: IDBValidKey): Promise<T | undefined> {
    return Promise.resolve(this.data.get(String(key)) as T | undefined);
  }

  put(_store: string, value: unknown, key?: IDBValidKey): Promise<IDBValidKey> {
    const resolvedKey = key ?? crypto.randomUUID();
    this.data.set(String(resolvedKey), value);
    return Promise.resolve(resolvedKey);
  }

  delete(_store: string, key: IDBValidKey): Promise<void> {
    this.data.delete(String(key));
    return Promise.resolve();
  }

  clear(_store: string): Promise<void> {
    this.data.clear();
    return Promise.resolve();
  }
}

describe('PersonalDataStore', () => {
  it('supports testable personal-data operations', async () => {
    const store = new InMemoryPersonalDataStore();
    await store.put('personal', { name: 'Local' }, 'portfolio');
    await expect(store.get<{ name: string }>('personal', 'portfolio'))
      .resolves.toEqual({ name: 'Local' });
    await store.delete('personal', 'portfolio');
    await expect(store.get('personal', 'portfolio'))
      .resolves.toBeUndefined();
  });
});
