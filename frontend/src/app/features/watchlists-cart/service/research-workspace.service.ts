import { Injectable, inject } from '@angular/core';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import { ScannerResult } from '../../equities/model/equity-scanner.models';
import {
  CartAddResult,
  DEFAULT_WATCHLIST_SYMBOLS,
  ResearchCartItem
} from '../model/research-workspace.models';

@Injectable()
export class ResearchWorkspaceService {
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly database = 'investiq-local';
  private readonly watchlistStore = 'watchlists';
  private readonly cartStore = 'research-cart';

  getWatchlist(): Promise<string[]> {
    return this.store
      .get<string[]>(this.database, this.watchlistStore, 'scannerSymbols')
      .then(symbols => symbols ?? [...DEFAULT_WATCHLIST_SYMBOLS]);
  }

  saveWatchlist(symbols: string[]): Promise<IDBValidKey> {
    return this.store.put(
      this.database,
      this.watchlistStore,
      symbols,
      'scannerSymbols'
    );
  }

  getCart(): Promise<ResearchCartItem[]> {
    return this.store
      .get<ResearchCartItem[]>(this.database, this.cartStore, 'items')
      .then(items => this.normalizeCart(items ?? []));
  }

  saveCart(items: ResearchCartItem[]): Promise<IDBValidKey> {
    return this.store.put(this.database, this.cartStore, items, 'items');
  }

  private async addSymbolsToWatchlist(
    current: string[],
    symbols: string[]
  ): Promise<{ symbols: string[]; added: number; skipped: number }> {
    const updated = [...current];
    const existing = new Set(updated.map(symbol => symbol.toUpperCase()));
    let added = 0;
    let skipped = 0;

    for (const rawSymbol of symbols) {
      const symbol = rawSymbol.trim().toUpperCase();
      if (!symbol) {
        skipped++;
      } else if (existing.has(symbol)) {
        skipped++;
      } else {
        existing.add(symbol);
        updated.push(symbol);
        added++;
      }
    }

    await this.saveWatchlist(updated);
    return { symbols: updated, added, skipped };
  }

  async addScannerSymbols(
    rows: ScannerResult[]
  ): Promise<{ symbols: string[]; added: number; skipped: number }> {
    const symbols = rows
      .map(row => row.ticker.trim())
      .filter(Boolean);
    return this.addSymbolsToWatchlist(await this.getWatchlist(), symbols);
  }

  async addScannerRows(
    rows: ScannerResult[]
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    return this.addScannerRowsToCart(await this.getCart(), rows);
  }

  private async addScannerRowsToCart(
    current: ResearchCartItem[],
    rows: ScannerResult[]
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    const items = [...current];
    const byId = new Map(items.map(item => [item.id, item]));
    const processed = new Set<string>();
    let added = 0;
    let skipped = 0;

    for (const row of rows) {
      const ticker = row.ticker.trim();
      if (!ticker) {
        continue;
      }

      const id = ticker.toUpperCase();
      if (processed.has(id)) {
        skipped++;
        continue;
      }
      processed.add(id);

      const signal = row.recommendation || 'NOT RATED';
      const item: ResearchCartItem = {
        id,
        ticker,
        name: ticker,
        signal,
        quantity: /^(SELL|STRONG SELL)$/i.test(signal) ? -1 : 1,
        holdingQuantity: 0,
        price: this.usablePrice(row.price),
        currency: this.quoteCurrency(ticker),
        snapshot: { ...row }
      };
      const existing = byId.get(id);
      if (existing) {
        const refreshed = {
          ...existing,
          ticker: item.ticker,
          name: item.name,
          signal: item.signal,
          price: item.price,
          currency: item.currency,
          snapshot: item.snapshot
        };
        items[items.indexOf(existing)] = refreshed;
        byId.set(id, refreshed);
        skipped++;
        continue;
      }

      items.push(item);
      byId.set(id, item);
      added++;
    }

    await this.saveCart(items);
    return { items, result: { added, skipped } };
  }

  private normalizeCart(items: ResearchCartItem[]): ResearchCartItem[] {
    const unique: ResearchCartItem[] = [];
    const seen = new Set<string>();
    for (const item of items) {
      if (seen.has(item.id)) {
        continue;
      }
      seen.add(item.id);
      unique.push({
        ...item,
        quantity: this.finiteNumber(item.quantity, 1),
        holdingQuantity: Math.max(0, this.finiteNumber(item.holdingQuantity, 0))
      });
    }
    return unique;
  }

  private usablePrice(value: number | null): number | null {
    return value !== null && Number.isFinite(value) && value > 0 ? value : null;
  }

  private quoteCurrency(ticker: string): string | null {
    return /\.(NS|BO)$/i.test(ticker) ? 'INR' : null;
  }

  private finiteNumber(value: unknown, fallback: number): number {
    if (
      value === null ||
      value === undefined ||
      (typeof value !== 'number' &&
        typeof value !== 'string' &&
        typeof value !== 'boolean') ||
      (typeof value === 'string' && !value.trim())
    ) {
      return fallback;
    }
    const number = Number(value);
    return Number.isFinite(number) ? number : fallback;
  }
}
