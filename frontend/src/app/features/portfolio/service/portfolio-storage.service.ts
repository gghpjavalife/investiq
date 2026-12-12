import { Injectable, inject } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import { Holding } from '../model/portfolio.models';

@Injectable()
export class PortfolioStorageService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly database = 'investiq-local';
  private readonly storeName = 'portfolio';

  getHoldings(): Promise<Holding[]> {
    return this.store
      .get<Holding[]>(this.database, this.storeName, 'holdings')
      .then(holdings => holdings ?? []);
  }

  saveHoldings(holdings: Holding[]): Promise<IDBValidKey> {
    return this.store.put(this.database, this.storeName, holdings, 'holdings');
  }
}
