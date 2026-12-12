import { DecimalPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  signal
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { firstValueFrom } from 'rxjs';
import { ScannerResult } from '../../equities/model/equity-scanner.models';
import { TradingApiService } from '../../trading/service/trading-api.service';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ResearchCartItem } from '../model/research-workspace.models';
import { ResearchWorkspaceService } from '../service/research-workspace.service';

interface CartTotals {
  currency: string;
  buys: number;
  sells: number;
  net: number;
}

@Component({
  selector: 'app-watchlists-cart',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DecimalPipe,
    MatButtonModule,
    MatCardModule,
    LoadingComponent,
    ErrorMessageComponent
  ],
  templateUrl: './watchlists-cart.component.html',
  styleUrl: './watchlists-cart.component.scss'
})
export class WatchlistsCartComponent implements OnInit {
  private readonly workspace = inject(ResearchWorkspaceService);
  private readonly tradingApi = inject(TradingApiService);

  readonly symbols = signal<string[]>([]);
  readonly cart = signal<ResearchCartItem[]>([]);
  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly reviewed = signal(false);
  readonly totals = computed(() => this.calculateTotals(this.cart()));

  private hasLoaded = false;

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set(null);
    try {
      const [symbols, cart] = await Promise.all([
        this.workspace.getWatchlist(),
        this.workspace.getCart()
      ]);
      this.symbols.set(symbols);
      this.cart.set(cart);
      this.hasLoaded = true;
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not load local research data.'));
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async removeSymbol(symbol: string): Promise<void> {
    const symbols = this.symbols().filter(item => item !== symbol);
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      await this.workspace.saveWatchlist(symbols);
      this.symbols.set(symbols);
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not save the watchlist.'));
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async addScannerRows(rows: ScannerResult[]): Promise<void> {
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      const result = await this.workspace.addScannerRows(rows);
      this.cart.set(result.items);
      this.reviewed.set(false);
      this.message.set(
        `Added ${result.result.added}; skipped ${result.result.skipped} duplicate row(s).`
      );
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not save the research cart.'));
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async changeQuantity(item: ResearchCartItem, event: Event): Promise<void> {
    this.reviewed.set(false);
    const input = event.target;
    if (!(input instanceof HTMLInputElement) || input.value.trim() === '') {
      this.error.set('Enter a whole-share quantity.');
      return;
    }
    const quantity = Number(input.value);
    if (!Number.isFinite(quantity)) {
      this.error.set('Enter a whole-share quantity.');
      return;
    }

    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      const valid = await firstValueFrom(
        this.tradingApi.validateQuantity(item.holdingQuantity, quantity)
      );
      if (!valid) {
        this.error.set('Enter whole shares and do not sell more than the holding.');
        return;
      }

      const items = this.cart().map(existing =>
        existing.id === item.id ? { ...existing, quantity } : existing
      );
      await this.workspace.saveCart(items);
      this.cart.set(items);
      this.reviewed.set(false);
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not validate or save the quantity.'));
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async removeCartItem(item: ResearchCartItem): Promise<void> {
    const items = this.cart().filter(existing => existing.id !== item.id);
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      await this.workspace.saveCart(items);
      this.cart.set(items);
      this.reviewed.set(false);
      this.stale.set(false);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not save the research cart.'));
      this.stale.set(this.hasLoaded);
    } finally {
      this.loading.set(false);
    }
  }

  async reviewCart(): Promise<void> {
    const active = this.cart().filter(item => item.quantity !== 0);
    this.error.set(null);
    if (!active.length) {
      this.error.set('Choose a valid, nonzero quantity before review.');
      this.reviewed.set(false);
      return;
    }

    this.loading.set(true);
    try {
      const results = await Promise.all(
        active.map(item =>
          firstValueFrom(
            this.tradingApi.validateQuantity(item.holdingQuantity, item.quantity)
          )
        )
      );
      if (results.some(valid => !valid)) {
        this.error.set('Adjust invalid quantities before reviewing the cart.');
        this.reviewed.set(false);
        return;
      }
      this.reviewed.set(true);
    } catch (error: unknown) {
      this.error.set(this.errorMessage(error, 'Could not validate the research cart.'));
      this.reviewed.set(false);
    } finally {
      this.loading.set(false);
    }
  }

  estimate(item: ResearchCartItem): number | null {
    if (item.price === null || item.price <= 0) {
      return null;
    }
    const estimate = Math.abs(item.quantity) * item.price;
    return Number.isFinite(estimate) ? estimate : null;
  }

  private calculateTotals(items: ResearchCartItem[]): CartTotals | null {
    const active = items.filter(item => item.quantity !== 0);
    if (!active.length || active.some(item => this.estimate(item) === null)) {
      return null;
    }
    const currencies = new Set(active.map(item => item.currency));
    if (currencies.size !== 1 || currencies.has(null)) {
      return null;
    }
    const currency = [...currencies][0];
    if (!currency) {
      return null;
    }
    const buys = active
      .filter(item => item.quantity > 0)
      .reduce((sum, item) => sum + (this.estimate(item) ?? 0), 0);
    const sells = active
      .filter(item => item.quantity < 0)
      .reduce((sum, item) => sum + (this.estimate(item) ?? 0), 0);
    return { currency, buys, sells, net: buys - sells };
  }

  private errorMessage(error: unknown, fallback: string): string {
    return error instanceof Error ? error.message : fallback;
  }
}
