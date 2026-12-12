import { Injectable, inject } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import { MutualFundHolding } from '../model/mutual-fund.models';

@Injectable()
export class MutualFundStorageService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly database = 'investiq-local';
  private readonly storeName = 'mutual-funds';

  getHoldings(): Promise<MutualFundHolding[]> {
    return this.store
      .get<MutualFundHolding[]>(this.database, this.storeName, 'holdings')
      .then(holdings => holdings ?? []);
  }

  saveHoldings(holdings: MutualFundHolding[]): Promise<IDBValidKey> {
    return this.store.put(this.database, this.storeName, holdings, 'holdings');
  }
}
