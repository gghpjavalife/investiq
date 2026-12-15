import { effect, Injectable, inject, signal } from '@angular/core';
import { AUTHENTICATION, type AuthenticationState } from '../../../core/auth/authentication';
import { PERSONAL_DATA_STORE } from '../../../core/persistence/personal-data-store';
import {
  type PublishedEquityScannerRow,
  type ScannerResult,
} from '../../equities/model/equity-scanner.models';
import { type CalculatedHolding } from '../../portfolio/model/portfolio.models';
import {
  type CartAddResult,
  DEFAULT_WATCHLIST_SYMBOLS,
  type PortfolioThesisCartAction,
  type PortfolioThesisCartSuggestion,
  type ResearchCartItem,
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

  get currentStorageScopeKey(): string | null {
    return this.currentScopeKey();
  }

  getWatchlist(): Promise<string[]> {
    return this.store
      .get<string[]>(this.watchlistStore, 'scannerSymbols')
      .then((symbols) => symbols ?? [...DEFAULT_WATCHLIST_SYMBOLS]);
  }

  saveWatchlist(symbols: string[]): Promise<IDBValidKey> {
    return this.store.put(this.watchlistStore, symbols, 'scannerSymbols');
  }

  getCart(): Promise<ResearchCartItem[]> {
    return this.getCartForScope(this.requireCurrentScope());
  }

  private async getCartForScope(scopeKey: string): Promise<ResearchCartItem[]> {
    this.assertCurrentScope(scopeKey);
    const revision = this.cartRevision;
    const items = await this.store.get<ResearchCartItem[]>(this.cartStore, 'items');
    this.assertCurrentScope(scopeKey);
    const normalized = this.normalizeCart(items ?? []);
    this.publishCartCount(scopeKey, normalized.length, revision);
    return normalized;
  }

  saveCart(items: ResearchCartItem[]): Promise<IDBValidKey> {
    return this.saveCartForScope(items, this.requireCurrentScope());
  }

  private async saveCartForScope(
    items: ResearchCartItem[],
    scopeKey: string,
  ): Promise<IDBValidKey> {
    this.assertCurrentScope(scopeKey);
    const key = await this.store.put(this.cartStore, items, 'items');
    this.assertCurrentScope(scopeKey);
    this.cartRevision++;
    this.publishCartCount(scopeKey, items.length, this.cartRevision);
    return key;
  }

  private async addSymbolsToWatchlist(
    current: string[],
    symbols: string[],
  ): Promise<{ symbols: string[]; added: number; skipped: number }> {
    const updated = [...current];
    const existing = new Set(updated.map((symbol) => symbol.toUpperCase()));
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
    rows: ScannerResult[],
  ): Promise<{ symbols: string[]; added: number; skipped: number }> {
    const symbols = rows.map((row) => row.ticker.trim()).filter(Boolean);
    return this.addSymbolsToWatchlist(await this.getWatchlist(), symbols);
  }

  async addScannerRows(
    rows: ScannerResult[],
    sourceRows?: readonly PublishedEquityScannerRow[],
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    const scopeKey = this.requireCurrentScope();
    if (sourceRows && sourceRows.length !== rows.length) {
      throw new Error('Scanner rows and research snapshots must have matching lengths.');
    }
    if (
      sourceRows?.some(
        (sourceRow, index) =>
          sourceRow.ticker.trim().toUpperCase() !== rows[index].ticker.trim().toUpperCase(),
      )
    ) {
      throw new Error('Scanner research snapshots must match their cart rows.');
    }
    const current = await this.getCartForScope(scopeKey);
    this.assertCurrentScope(scopeKey);
    return this.addScannerRowsToCart(current, rows, sourceRows, scopeKey);
  }

  async addPortfolioHoldings(
    holdings: CalculatedHolding[],
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    const scopeKey = this.requireCurrentScope();
    const items = await this.getCartForScope(scopeKey);
    this.assertCurrentScope(scopeKey);
    const byId = new Map(items.map((item) => [item.id, item]));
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
        passesFilters: false,
      };
      const holdingQuantity =
        Number.isFinite(holding.quantity) && holding.quantity !== 0
          ? Math.abs(holding.quantity)
          : null;
      const signal = holding.action === 'TRIM / EXIT' ? 'SELL' : 'BUY';
      const quantity = this.portfolioCartQuantity(holding);
      const existing = byId.get(id);
      if (existing) {
        const refreshed = {
          ...existing,
          ticker,
          name: ticker,
          signal,
          holdingQuantity: holdingQuantity ?? existing.holdingQuantity,
          price: snapshot.price,
          currency: this.quoteCurrency(ticker, holding.exchange),
          snapshot,
          researchSnapshot: { kind: 'portfolio-holding' as const, row: holding },
        };
        items[items.indexOf(existing)] = refreshed;
        byId.set(id, refreshed);
        skipped++;
        continue;
      }

      if (!Number.isFinite(holding.quantity) || holding.quantity === 0) {
        skipped++;
        continue;
      }

      const item: ResearchCartItem = {
        id,
        ticker,
        name: ticker,
        signal,
        quantity,
        holdingQuantity: holdingQuantity ?? 0,
        price: snapshot.price,
        currency: this.quoteCurrency(ticker, holding.exchange),
        snapshot,
        researchSnapshot: { kind: 'portfolio-holding', row: holding },
      };
      items.push(item);
      byId.set(id, item);
      added++;
    }

    if (added || skipped) {
      this.assertCurrentScope(scopeKey);
      await this.saveCartForScope(items, scopeKey);
    }
    return { items, result: { added, skipped } };
  }

  async previewPortfolioThesisRecommendations(
    actions: PortfolioThesisCartAction[],
    holdings: CalculatedHolding[],
    totalPortfolioValue: number | null,
    availableCash: number | null,
  ): Promise<PortfolioThesisCartSuggestion[]> {
    const scopeKey = this.requireCurrentScope();
    const items = await this.getCartForScope(scopeKey);
    this.assertCurrentScope(scopeKey);
    return this.portfolioThesisSuggestions(
      actions,
      holdings,
      totalPortfolioValue,
      availableCash,
      items,
    );
  }

  async addPortfolioThesisRecommendations(
    actions: PortfolioThesisCartAction[],
    holdings: CalculatedHolding[],
    totalPortfolioValue: number | null,
    availableCash: number | null,
  ): Promise<{
    items: ResearchCartItem[];
    result: CartAddResult;
    suggestions: PortfolioThesisCartSuggestion[];
  }> {
    const scopeKey = this.requireCurrentScope();
    const items = await this.getCartForScope(scopeKey);
    this.assertCurrentScope(scopeKey);
    const suggestions = this.portfolioThesisSuggestions(
      actions,
      holdings,
      totalPortfolioValue,
      availableCash,
      items,
    );
    const updated = [...items];
    let added = 0;
    let skipped = 0;

    for (const suggestion of suggestions) {
      if (suggestion.status === 'already-in-cart' || suggestion.status === 'no-safe-quantity') {
        skipped++;
      }
      if (
        suggestion.status !== 'ready' ||
        suggestion.ticker === null ||
        suggestion.quantity === null ||
        suggestion.holdingQuantity === null
      ) {
        continue;
      }

      const ticker = suggestion.ticker;
      const snapshot: ScannerResult = {
        ticker,
        instrumentKey: ticker,
        recommendation: suggestion.action,
        price: suggestion.price,
        rsi14: null,
        averageVolume20: null,
        relativeVolume: null,
        atrPct: null,
        sma50: null,
        positiveSignals: null,
        signalScore: null,
        passesFilters: false,
      };
      updated.push({
        id: ticker.toUpperCase(),
        ticker,
        name: ticker,
        signal: suggestion.action,
        quantity: suggestion.quantity,
        holdingQuantity: suggestion.holdingQuantity,
        price: suggestion.price,
        currency: 'INR',
        snapshot,
      });
      added++;
    }

    this.assertCurrentScope(scopeKey);
    if (added > 0) {
      await this.saveCartForScope(updated, scopeKey);
      this.assertCurrentScope(scopeKey);
    }
    return {
      items: added > 0 ? updated : items,
      result: { added, skipped },
      suggestions,
    };
  }

  private async addScannerRowsToCart(
    current: ResearchCartItem[],
    rows: ScannerResult[],
    sourceRows: readonly PublishedEquityScannerRow[] | undefined,
    scopeKey: string,
  ): Promise<{ items: ResearchCartItem[]; result: CartAddResult }> {
    const items = [...current];
    const byId = new Map(items.map((item) => [item.id, item]));
    const processed = new Set<string>();
    let added = 0;
    let skipped = 0;

    for (const [index, row] of rows.entries()) {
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
      const existing = byId.get(id);
      const sourceRow = sourceRows?.[index];
      const item: ResearchCartItem = {
        id,
        ticker,
        name: ticker,
        signal,
        quantity: /^(SELL|STRONG SELL)$/i.test(signal) ? -1 : 1,
        holdingQuantity: 0,
        price: this.usablePrice(row.price),
        currency: sourceRow
          ? this.publishedQuoteCurrency(ticker, sourceRow)
          : (existing?.currency ?? this.quoteCurrency(ticker)),
        snapshot: { ...row },
        ...(sourceRow
          ? {
              researchSnapshot: {
                kind: 'published-scanner' as const,
                row: sourceRow,
              },
            }
          : existing?.researchSnapshot
            ? { researchSnapshot: existing.researchSnapshot }
            : {}),
      };
      if (existing) {
        const refreshed = {
          ...existing,
          ticker: item.ticker,
          name: item.name,
          signal: item.signal,
          price: item.price,
          currency: item.currency,
          snapshot: item.snapshot,
          researchSnapshot: item.researchSnapshot ?? existing.researchSnapshot,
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

    this.assertCurrentScope(scopeKey);
    await this.saveCartForScope(items, scopeKey);
    this.assertCurrentScope(scopeKey);
    return { items, result: { added, skipped } };
  }

  private portfolioThesisSuggestions(
    actions: PortfolioThesisCartAction[],
    holdings: CalculatedHolding[],
    totalPortfolioValue: number | null,
    availableCash: number | null,
    items: ResearchCartItem[],
  ): PortfolioThesisCartSuggestion[] {
    const holdingsBySymbol = new Map<string, CalculatedHolding>();
    for (const holding of holdings) {
      const normalized = this.normalizePortfolioSymbol(holding.symbol);
      if (normalized && !holdingsBySymbol.has(normalized)) {
        holdingsBySymbol.set(normalized, holding);
      }
    }

    const existingIds = new Set(items.map((item) => item.id.toUpperCase()));
    const addCount = actions.filter((action) => action.action === 'ADD').length;
    const cash = Math.max(0, this.finiteNumber(availableCash, 0));
    const portfolioValue = this.finiteNumber(totalPortfolioValue, 0);
    const addBudget = Math.min(cash, portfolioValue * 0.05);
    const perAddBudget = addCount > 0 ? addBudget / addCount : 0;

    return actions.map((action) => {
      const symbol = action.symbol.trim();
      const tickerSymbol = this.normalizePortfolioSymbol(symbol);
      const holding = tickerSymbol ? holdingsBySymbol.get(tickerSymbol) : undefined;
      const ticker = holding?.symbol.trim() || null;
      if (action.action !== 'ADD' && action.action !== 'TRIM') {
        return this.emptyPortfolioThesisSuggestion(action, ticker, 'not-actionable');
      }
      if (!holding || ticker === null) {
        return this.emptyPortfolioThesisSuggestion(action, ticker, 'no-holding');
      }

      const held = Math.trunc(Math.abs(this.finiteNumber(holding.quantity, Number.NaN)));
      const price = this.usablePrice(holding.marketPrice);
      const quantity =
        action.action === 'ADD'
          ? price === null
            ? 0
            : Math.floor(perAddBudget / price)
          : this.portfolioTrimQuantity(held);
      const wrongDirection = action.action === 'ADD' ? quantity <= 0 : quantity >= 0;
      if (!Number.isSafeInteger(held) || !Number.isSafeInteger(quantity) || wrongDirection) {
        return {
          ...this.emptyPortfolioThesisSuggestion(action, ticker, 'no-safe-quantity'),
          holdingQuantity: Number.isSafeInteger(held) ? held : null,
          price,
        };
      }
      const id = ticker.toUpperCase();
      if (existingIds.has(id)) {
        return {
          symbol: action.symbol,
          action: action.action,
          ticker,
          quantity,
          holdingQuantity: held,
          price,
          status: 'already-in-cart',
        };
      }
      existingIds.add(id);
      return {
        symbol: action.symbol,
        action: action.action,
        ticker,
        quantity,
        holdingQuantity: held,
        price,
        status: 'ready',
      };
    });
  }

  private emptyPortfolioThesisSuggestion(
    action: PortfolioThesisCartAction,
    ticker: string | null,
    status: PortfolioThesisCartSuggestion['status'],
  ): PortfolioThesisCartSuggestion {
    return {
      symbol: action.symbol,
      action: action.action,
      ticker,
      quantity: null,
      holdingQuantity: null,
      price: null,
      status,
    };
  }

  private normalizePortfolioSymbol(symbol: string): string {
    return symbol
      .trim()
      .toUpperCase()
      .replace(/\.NS$/, '')
      .replace(/\.BO$/, '')
      .replace(/-EQ$/, '');
  }

  private requireCurrentScope(): string {
    const scopeKey = this.currentScopeKey();
    if (scopeKey === null) {
      throw new Error('A verified account is required to update the research cart.');
    }
    return scopeKey;
  }

  private assertCurrentScope(expectedScope: string): void {
    if (this.currentScopeKey() !== expectedScope) {
      throw new Error('The verified account changed while updating the research cart.');
    }
  }

  private normalizeCart(items: ResearchCartItem[]): ResearchCartItem[] {
    const unique: ResearchCartItem[] = [];
    const seen = new Set<string>();
    for (const item of items) {
      const id = typeof item?.id === 'string' ? item.id.trim().toUpperCase() : '';
      if (!id || seen.has(id)) {
        continue;
      }
      seen.add(id);
      unique.push({
        ...item,
        id,
        quantity: this.finiteNumber(item.quantity, 1),
        holdingQuantity: Math.max(0, this.finiteNumber(item.holdingQuantity, 0)),
      });
    }
    return unique;
  }

  private usablePrice(value: number | null): number | null {
    return value !== null && Number.isFinite(value) && value > 0 ? value : null;
  }

  private quoteCurrency(ticker: string, exchange?: string | null): string | null {
    return /\.(NS|BO)$/i.test(ticker) ||
      ['NSE', 'BSE'].includes(exchange?.trim().toUpperCase() ?? '')
      ? 'INR'
      : null;
  }

  private publishedQuoteCurrency(ticker: string, row: PublishedEquityScannerRow): string | null {
    const currency = row.quote['currency'];
    return typeof currency === 'string' && currency.trim()
      ? currency.trim().toUpperCase()
      : this.quoteCurrency(ticker, row.exchange);
  }

  private portfolioCartQuantity(holding: CalculatedHolding): number {
    const quantity = holding.quantity;
    if (holding.action !== 'TRIM / EXIT') {
      return quantity;
    }
    return this.portfolioTrimQuantity(quantity);
  }

  private portfolioTrimQuantity(quantity: number): number {
    const held = Math.abs(quantity);
    return -Math.min(held, Math.max(1, Math.trunc(held * 0.25)));
  }

  private finiteNumber(value: unknown, fallback: number): number {
    if (
      value === null ||
      value === undefined ||
      (typeof value !== 'number' && typeof value !== 'string' && typeof value !== 'boolean') ||
      (typeof value === 'string' && !value.trim())
    ) {
      return fallback;
    }
    const number = Number(value);
    return Number.isFinite(number) ? number : fallback;
  }

  private async refreshCartCount(scopeKey: string, generation: number): Promise<void> {
    const revision = this.cartRevision;
    try {
      const items = await this.getCart();
      if (this.isCurrentScope(scopeKey, generation) && revision === this.cartRevision) {
        this.cartCount.set(items.length);
      }
    } catch (error: unknown) {
      if (this.isCurrentScope(scopeKey, generation) && revision === this.cartRevision) {
        this.cartCountError.set(
          error instanceof Error ? error.message : 'Could not load the research cart.',
        );
      }
    }
  }

  private publishCartCount(scopeKey: string | null, count: number, revision: number): void {
    if (
      scopeKey !== null &&
      this.currentScopeKey() === scopeKey &&
      revision === this.cartRevision
    ) {
      this.cartCount.set(count);
      this.cartCountError.set(null);
    }
  }

  private currentScopeKey(): string | null {
    const state = this.authentication.state();
    if (state.status !== 'authenticated' || !state.authenticated || state.storageScope === null) {
      return null;
    }
    return state.storageScope.kind === 'local' ? 'local' : `account:${state.storageScope.id}`;
  }

  private isCurrentScope(scopeKey: string, generation: number): boolean {
    return generation === this.cartCountGeneration && this.currentScopeKey() === scopeKey;
  }
}
