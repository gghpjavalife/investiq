import { effect, Injectable, inject, signal } from '@angular/core';
import {
  AUTHENTICATION,
  type AuthenticationState
} from '../../../core/auth/authentication';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import { type ScannerResult } from '../../equities/model/equity-scanner.models';
import { type CalculatedHolding } from '../../portfolio/model/portfolio.models';
import {
  CartAddResult,
  DEFAULT_WATCHLIST_SYMBOLS,
  ResearchCartItem
} from '../model/research-workspace.models';

@Injectable()
export class ResearchWorkspaceService {
  private readonly authentication = inject(AUTHENTICATION);
  private readonly store = inject(PERSONAL_DATA_STORE);
  private readonly watchlistStore = 'watchlists';
  private readonly cartStore = 'research-cart';
  readonly cartCount = signal<number | null>(null);
  readonly cartCountError = signal<string | null>(null);
  private cartCountGeneration = 0;
  private cartRevision = 0;

  constructor() {
    effect(() => {
      const scopeKey = this.currentScopeKey();
      const generation = ++this.cartCountGeneration;
      this.cartRevision++;
      this.cartCount.set(null);
      this.cartCountError.set(null);
      if (scopeKey !== null) {
        void this.refreshCartCount(scopeKey, generation);
      }
    });
  }

  getWatchlist(): Promise<string[]> {
    return this.store
      .get<string[]>(this.watchlistStore, 'scannerSymbols')
      .then(symbols => symbols ?? [...DEFAULT_WATCHLIST_SYMBOLS]);
  }

  saveWatchlist(symbols: string[]): Promise<IDBValidKey> {
    return this.store.put(
      this.watchlistStore,
      symbols,
      'scannerSymbols'
    );
  }

  getCart(): Promise<ResearchCartItem[]> {
    const scopeKey = this.currentScopeKey();
    const revision = this.cartRevision;
    return this.store
      .get<ResearchCartItem[]>(this.cartStore, 'items')
      .then(items => {
        const normalized = this.normalizeCart(items ?? []);
        this.publishCartCount(scopeKey, normalized.length, revision);
        return normalized;
      });
  }

  saveCart(items: ResearchCartItem[]): Promise<IDBValidKey> {
    const scopeKey = this.currentScopeKey();
    return this.store.put(this.cartStore, items, 'items').then(key => {
      if (scopeKey !== null && this.currentScopeKey() === scopeKey) {
        this.cartRevision++;
        this.publishCartCount(scopeKey, items.length, this.cartRevision);
      }
      return key;
    });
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

  async addPortfolioHoldings(
    holdings: CalculatedHolding[]
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    const items = await this.getCart();
    const byId = new Map(items.map(item => [item.id, item]));
    const processed = new Set<string>();
    let added = 0;
    let skipped = 0;

    for (const holding of holdings) {
      if (holding.assetType && !['Equity', 'Trading'].includes(holding.assetType)) {
        skipped++;
        continue;
      }

      const ticker = holding.symbol.trim();
      if (!ticker) {
        skipped++;
        continue;
      }

      const id = ticker.toUpperCase();
      if (processed.has(id)) {
        skipped++;
        continue;
      }
      processed.add(id);

      const snapshot: ScannerResult = {
        ticker,
        instrumentKey: ticker,
        recommendation: 'NOT RATED',
        price: this.usablePrice(holding.marketPrice),
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: false
      };
      const holdingQuantity = Math.max(
        0,
        this.finiteNumber(Math.abs(holding.quantity), 0)
      );
      const existing = byId.get(id);
      if (existing) {
        const refreshed = {
          ...existing,
          ticker,
          name: ticker,
          holdingQuantity,
          price: snapshot.price,
          currency: this.quoteCurrency(ticker),
          snapshot
        };
        items[items.indexOf(existing)] = refreshed;
        byId.set(id, refreshed);
        skipped++;
        continue;
      }

      const item: ResearchCartItem = {
        id,
        ticker,
        name: ticker,
        signal: 'NOT RATED',
        quantity: 0,
        holdingQuantity,
        price: snapshot.price,
        currency: this.quoteCurrency(ticker),
        snapshot
      };
      items.push(item);
      byId.set(id, item);
      added++;
    }

    if (added || skipped) {
      await this.saveCart(items);
    }
    return { items, result: { added, skipped } };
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

  private async refreshCartCount(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    const revision = this.cartRevision;
    try {
      const items = await this.getCart();
      if (
        this.isCurrentScope(scopeKey, generation)
        && revision === this.cartRevision
      ) {
        this.cartCount.set(items.length);
      }
    } catch (error: unknown) {
      if (
        this.isCurrentScope(scopeKey, generation)
        && revision === this.cartRevision
      ) {
        this.cartCountError.set(
          error instanceof Error ? error.message : 'Could not load the research cart.'
        );
      }
    }
  }

  private publishCartCount(
    scopeKey: string | null,
    count: number,
    revision: number
  ): void {
    if (
      scopeKey !== null
      && this.currentScopeKey() === scopeKey
      && revision === this.cartRevision
    ) {
      this.cartCount.set(count);
      this.cartCountError.set(null);
    }
  }

  private currentScopeKey(): string | null {
    const state = this.authentication.state();
    if (
      state.status !== 'authenticated'
      || !state.authenticated
      || state.storageScope === null
    ) {
      return null;
    }
    return state.storageScope.kind === 'local'
      ? 'local'
      : `account:${state.storageScope.id}`;
  }

  private isCurrentScope(scopeKey: string, generation: number): boolean {
    return generation === this.cartCountGeneration
      && this.currentScopeKey() === scopeKey;
  }
}
