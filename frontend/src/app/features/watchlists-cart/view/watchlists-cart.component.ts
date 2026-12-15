import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  effect,
  inject,
  signal,
  type TemplateRef,
  viewChild,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { firstValueFrom } from 'rxjs';
import { ScannerResult } from '../../equities/model/equity-scanner.models';
import { TradingApiService } from '../../trading/service/trading-api.service';
import { GghpDataTableComponent } from '../../../shared/gghp-data-table/gghp-data-table.component';
import {
  type GghpDataTableCellContext,
  type GghpDataTableColumn,
  type GghpDataTableDetailContext,
  type GghpDataTableExpandable,
} from '../../../shared/gghp-data-table/gghp-data-table.models';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ResearchCartItem } from '../model/research-workspace.models';
import { formatCartEstimate, formatCartTotals } from '../service/cart-estimate';
import { ResearchWorkspaceService } from '../service/research-workspace.service';

interface CartTotals {
  currency: string;
  buys: string;
  sells: string;
  net: string;
}

interface CartDetailField {
  label: string;
  value: string;
}

interface CartDetailGroup {
  label: string;
  fields: CartDetailField[];
}

const REVIEW_ALL = '__all__';

@Component({
  selector: 'app-watchlists-cart',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatCardModule,
    GghpDataTableComponent,
    LoadingComponent,
    ErrorMessageComponent,
  ],
  templateUrl: './watchlists-cart.component.html',
  styleUrl: './watchlists-cart.component.scss',
})
export class WatchlistsCartComponent implements OnInit {
  private readonly workspace = inject(ResearchWorkspaceService);
  private readonly tradingApi = inject(TradingApiService);
  private operationGeneration = 0;
  private scopeInitialized = false;
  private currentScopeKey: string | null = null;
  private hasLoaded = false;

  readonly symbols = signal<string[]>([]);
  readonly cart = signal<ResearchCartItem[]>([]);
  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly reviewTarget = signal<string | null>(null);
  readonly expandedKeys = signal<ReadonlySet<string>>(new Set());
  readonly totals = computed(() => this.calculateTotals(this.cart()));
  readonly canReviewAll = computed(() => {
    const items = this.cart();
    return (
      items.some((item) => item.quantity !== 0) &&
      items.every((item) => this.quantityError(item) === null)
    );
  });
  readonly reviewRows = computed(() => {
    const target = this.reviewTarget();
    if (target === null) {
      return [];
    }
    return this.cart().filter(
      (item) => item.quantity !== 0 && (target === REVIEW_ALL || item.id === target),
    );
  });

  private readonly stockCell =
    viewChild<TemplateRef<GghpDataTableCellContext<ResearchCartItem>>>('cartStockCell');
  private readonly quantityCell =
    viewChild<TemplateRef<GghpDataTableCellContext<ResearchCartItem>>>('cartQuantityCell');
  private readonly estimateCell =
    viewChild<TemplateRef<GghpDataTableCellContext<ResearchCartItem>>>('cartEstimateCell');
  private readonly actionsCell =
    viewChild<TemplateRef<GghpDataTableCellContext<ResearchCartItem>>>('cartActionsCell');
  private readonly cartRowDetails =
    viewChild<TemplateRef<GghpDataTableDetailContext<ResearchCartItem>>>('cartRowDetails');

  readonly tableColumns = computed<readonly GghpDataTableColumn<ResearchCartItem>[]>(() => [
    {
      key: 'stock',
      label: 'Stock',
      value: (item) => item.ticker,
      sortable: false,
      preferredWidth: '14rem',
      minWidth: '10rem',
      maxWidth: '22rem',
      renderer: this.stockCell(),
    },
    {
      key: 'quantity',
      label: 'Quantity',
      kind: 'number',
      value: (item) => item.quantity,
      sortable: false,
      preferredWidth: '15rem',
      minWidth: '13rem',
      align: 'center',
      renderer: this.quantityCell(),
    },
    {
      key: 'estimate',
      label: 'Estimate',
      value: (item) => this.estimateText(item),
      sortable: false,
      preferredWidth: '19rem',
      minWidth: '16rem',
      renderer: this.estimateCell(),
    },
    {
      key: 'actions',
      label: 'Actions',
      value: () => '',
      kind: 'action',
      sortable: false,
      preferredWidth: '9rem',
      minWidth: '8rem',
      align: 'center',
      renderer: this.actionsCell(),
    },
  ]);
  readonly rowIdentity = (item: ResearchCartItem): string => item.id;
  readonly expandableConfig = computed<GghpDataTableExpandable<ResearchCartItem> | null>(() => {
    const template = this.cartRowDetails();
    return template
      ? {
          template,
          expandedKeys: this.expandedKeys(),
          rowLabel: (item) => item.ticker,
        }
      : null;
  });

  constructor() {
    effect(() => {
      const scopeKey = this.workspace.currentStorageScopeKey;
      if (!this.scopeInitialized) {
        this.scopeInitialized = true;
        this.currentScopeKey = scopeKey;
        return;
      }
      if (scopeKey === this.currentScopeKey) {
        return;
      }

      this.currentScopeKey = scopeKey;
      this.operationGeneration++;
      this.hasLoaded = false;
      this.cart.set([]);
      this.symbols.set([]);
      this.expandedKeys.set(new Set());
      this.reviewTarget.set(null);
      this.message.set(null);
      this.stale.set(false);
      this.error.set(null);
      if (scopeKey === null) {
        this.loading.set(false);
      } else {
        void this.load();
      }
    });
  }

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    const operation = ++this.operationGeneration;
    const scopeKey = this.workspace.currentStorageScopeKey;
    this.loading.set(true);
    this.error.set(null);
    if (scopeKey === null) {
      this.error.set('A verified account is required to load personal research data.');
      this.loading.set(false);
      return;
    }

    try {
      const [symbols, cart] = await Promise.all([
        this.workspace.getWatchlist(),
        this.workspace.getCart(),
      ]);
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.symbols.set(symbols);
      this.cart.set(cart);
      this.expandedKeys.set(new Set());
      this.reviewTarget.set(null);
      this.hasLoaded = true;
      this.stale.set(false);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not load local research data.'));
      this.stale.set(this.hasLoaded);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  async removeSymbol(symbol: string): Promise<void> {
    const operation = ++this.operationGeneration;
    const scopeKey = this.workspace.currentStorageScopeKey;
    const symbols = this.symbols().filter((item) => item !== symbol);
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      await this.workspace.saveWatchlist(symbols);
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.symbols.set(symbols);
      this.stale.set(false);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not save the watchlist.'));
      this.stale.set(this.hasLoaded);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  async addScannerRows(rows: ScannerResult[]): Promise<void> {
    const operation = ++this.operationGeneration;
    const scopeKey = this.workspace.currentStorageScopeKey;
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      const result = await this.workspace.addScannerRows(rows);
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.cart.set(result.items);
      this.reviewTarget.set(null);
      this.message.set(
        `Added ${result.result.added}; skipped ${result.result.skipped} duplicate row(s).`,
      );
      this.stale.set(false);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not save the research cart.'));
      this.stale.set(this.hasLoaded);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  async changeQuantity(item: ResearchCartItem, event: Event): Promise<void> {
    const input = event.target;
    if (!(input instanceof HTMLInputElement) || input.value.trim() === '') {
      this.error.set('Enter a whole number of shares.');
      return;
    }
    const quantity = Number(input.value);
    if (!Number.isFinite(quantity)) {
      input.value = String(item.quantity);
      this.error.set('Enter a whole number of shares.');
      return;
    }
    await this.persistQuantity(item, quantity, input);
  }

  async stepQuantity(item: ResearchCartItem, direction: 'up' | 'down'): Promise<void> {
    const quantity =
      direction === 'up' ? Math.floor(item.quantity) + 1 : Math.ceil(item.quantity) - 1;
    await this.persistQuantity(item, quantity);
  }

  async stepSellQuantity(item: ResearchCartItem, direction: 'up' | 'down'): Promise<void> {
    const quantity = direction === 'up' ? item.quantity - 1 : Math.min(0, item.quantity + 1);
    await this.persistQuantity(item, quantity);
  }

  async removeCartItem(item: ResearchCartItem): Promise<void> {
    const operation = ++this.operationGeneration;
    const scopeKey = this.workspace.currentStorageScopeKey;
    const items = this.cart().filter((existing) => existing.id !== item.id);
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      await this.workspace.saveCart(items);
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.cart.set(items);
      this.expandedKeys.update((keys) => {
        const expanded = new Set(keys);
        expanded.delete(item.id);
        return expanded;
      });
      if (this.reviewTarget() === item.id || this.reviewTarget() === REVIEW_ALL) {
        this.reviewTarget.set(null);
      }
      this.stale.set(false);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not save the research cart.'));
      this.stale.set(this.hasLoaded);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  async reviewCart(item?: ResearchCartItem): Promise<void> {
    const scopeKey = this.workspace.currentStorageScopeKey;
    if (scopeKey === null) {
      this.error.set('A verified account is required to review the research cart.');
      this.reviewTarget.set(null);
      return;
    }
    const active = item
      ? this.cart().filter((existing) => existing.id === item.id && existing.quantity !== 0)
      : this.cart().filter((existing) => existing.quantity !== 0);
    if (
      active.length === 0 ||
      (item
        ? this.quantityError(active[0]) !== null
        : this.cart().some((existing) => this.quantityError(existing) !== null))
    ) {
      this.error.set(
        item
          ? 'Choose a valid, nonzero quantity before review.'
          : 'Adjust invalid quantities before reviewing the cart.',
      );
      this.reviewTarget.set(null);
      return;
    }

    const operation = ++this.operationGeneration;
    this.error.set(null);
    this.loading.set(true);
    try {
      const results = await Promise.all(
        active.map((entry) =>
          firstValueFrom(this.tradingApi.validateQuantity(entry.holdingQuantity, entry.quantity)),
        ),
      );
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      if (results.some((valid) => !valid)) {
        this.error.set(
          item
            ? 'Adjust this quantity before reviewing the stock.'
            : 'Adjust invalid quantities before reviewing the cart.',
        );
        this.reviewTarget.set(null);
        return;
      }
      this.reviewTarget.set(item?.id ?? REVIEW_ALL);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not validate the research cart.'));
      this.reviewTarget.set(null);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  estimate(item: ResearchCartItem): string | null {
    return formatCartEstimate(item.quantity, item.price);
  }

  estimateText(item: ResearchCartItem): string {
    const amount = this.estimate(item);
    if (amount === null || item.price === null) {
      return 'LTP or estimated amount unavailable';
    }
    const prefix = this.currencyPrefix(item.currency);
    const suffix = item.currency === null ? ' (currency unknown)' : '';
    const quantity = String(Math.abs(item.quantity));
    const price = item.price.toLocaleString('en-US', {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    });
    return `Estimated: ${quantity} × LTP ${prefix}${price} = ${prefix}${amount}${suffix}`;
  }

  currencyPrefix(currency: string | null): string {
    return currency === 'INR' ? '₹' : currency ? `${currency} ` : '';
  }

  holdingPercentage(item: ResearchCartItem): string | null {
    if (item.quantity >= 0 || item.holdingQuantity <= 0) {
      return null;
    }
    return `${((Math.abs(item.quantity) / item.holdingQuantity) * 100).toFixed(2)}%`;
  }

  minimumSellQuantity(item: ResearchCartItem): number | null {
    return item.holdingQuantity > 0 ? -Math.floor(item.holdingQuantity) : null;
  }

  quantityStepDisabled(item: ResearchCartItem, direction: 'up' | 'down'): boolean {
    const minimum = this.minimumSellQuantity(item);
    if (direction === 'up' || minimum === null) {
      return false;
    }
    return Math.ceil(item.quantity) - 1 < minimum;
  }

  quantityError(item: ResearchCartItem): string | null {
    if (!Number.isSafeInteger(item.quantity)) {
      return 'Enter a whole number of shares.';
    }
    if (item.holdingQuantity > 0 && item.quantity < -Math.floor(item.holdingQuantity)) {
      return 'Cannot sell more than the held whole shares.';
    }
    return null;
  }

  reviewText(item: ResearchCartItem): string {
    const action = item.quantity > 0 ? 'Buy' : 'Sell';
    const percentage = this.holdingPercentage(item);
    return (
      `${item.ticker} · ${action} ${Math.abs(item.quantity)} · Signal: ${item.signal}` +
      `${percentage ? ` · ${percentage} of holding` : ''} · ${this.estimateText(item)}`
    );
  }

  detailGroups(item: ResearchCartItem): CartDetailGroup[] {
    const snapshot = item.researchSnapshot;
    if (!snapshot) {
      return [];
    }
    if (snapshot.kind === 'published-scanner') {
      const row = snapshot.row;
      const groups: CartDetailGroup[] = [
        {
          label: 'Published scanner',
          fields: this.toDetailFields([
            ['Ticker', row.ticker],
            ['Exchange', row.exchange],
            ['Sector', row.sector],
            ['Price', row.price],
            ['1D return', row.dailyChangePct],
            ['1M return', row.oneMonthChangePct],
            ['3M return', row.threeMonthChangePct],
            ['Relative volume', row.relativeVolume],
            ['RSI 14', row.rsi14],
            ['Positive checks', row.positiveChecks],
            ['Technical score', row.signalScore],
            ['Recommendation', row.recommendation],
            ['Horizon', row.horizon],
            ['Fundamental grade', row.fundGrade],
            ['Piotroski F', row.piotroskiF],
            ['JEV gate', row.gateReason],
            ['Stage 2 passed', row.stage2Passed],
            ['History bars', row.historyBars],
            ['Updated at', row.updatedAt],
          ]),
        },
        ...this.recordGroups([
          ['Instrument', row.instrument],
          ['Quote', row.quote],
          ['Features', row.features],
          ['Fundamentals', row.fundamentals],
          ['Decision', row.decision],
          ['Enrichment', row.enrichment],
          ['Macro', row.macro],
        ]),
      ];
      const thesis = item.snapshot.equityThesis;
      if (thesis) {
        groups.push({
          label: 'Stage 4 thesis',
          fields: this.toDetailFields([
            ['Stance', thesis.stance],
            ['Confidence', thesis.confidence_score],
            ['Time horizon', thesis.time_horizon],
            ['Entry price', thesis.entry_price],
            ['Stop loss', thesis.stop_loss],
            ['Target price', thesis.target_price],
            ['Risk / reward', thesis.risk_reward_ratio],
            ['Executive thesis', thesis.executive_thesis],
            ['Bull catalysts', thesis.bull_catalysts],
            ['Bear risks', thesis.bear_risks],
            ['Data-gap warnings', thesis.data_gap_warnings],
          ]),
        });
      }
      return groups.filter((group) => group.fields.length > 0);
    }

    const holding = snapshot.row;
    const groups: CartDetailGroup[] = [
      {
        label: 'Portfolio holding snapshot',
        fields: this.toDetailFields([
          ['Symbol', holding.symbol],
          ['Exchange', holding.exchange],
          ['Asset type', holding.assetType],
          ['Quantity', holding.quantity],
          ['Average cost', holding.averageCost],
          ['Market price', holding.marketPrice],
          ['Market value', holding.marketValue],
          ['Profit / loss', holding.profitLoss],
          ['Return', holding.returnPercentage],
          ['Allocation', holding.allocationPercentage],
          ['Action', holding.action],
          ['Daily change', holding.dailyChangePercentage],
          ['1M change', holding.oneMonthChangePercentage],
          ['3M change', holding.threeMonthChangePercentage],
          ['Horizon', holding.horizon],
          ['Positive checks', holding.positiveChecks],
          ['JEV gate', holding.gateReason],
          ['AI review', holding.aiReview],
          ['F&O', holding.fno],
          ['Research status', holding.researchStatus],
          ['Research batch', holding.researchBatchId],
          ['Research published at', holding.researchPublishedAt],
          ['Research updated at', holding.researchUpdatedAt],
          ['Relative volume', holding.relativeVolume],
        ]),
      },
    ];
    if (holding.enrichment) {
      groups.push({
        label: 'Research enrichment',
        fields: this.recordFields(holding.enrichment),
      });
    }
    return groups.filter((group) => group.fields.length > 0);
  }

  updateExpandedRows(keys: ReadonlySet<string>): void {
    this.expandedKeys.set(keys);
  }

  private async persistQuantity(
    item: ResearchCartItem,
    quantity: number,
    input?: HTMLInputElement,
  ): Promise<void> {
    const currentItem = this.cart().find((existing) => existing.id === item.id);
    if (!currentItem) {
      return;
    }
    const candidate = { ...currentItem, quantity };
    const localError = this.quantityError(candidate);
    if (localError) {
      this.reviewTarget.set(null);
      this.error.set(localError);
      if (input) {
        input.value = String(currentItem.quantity);
      }
      return;
    }

    const operation = ++this.operationGeneration;
    const scopeKey = this.workspace.currentStorageScopeKey;
    if (scopeKey === null) {
      this.error.set('A verified account is required to update the research cart.');
      return;
    }
    this.reviewTarget.set(null);
    this.error.set(null);
    this.message.set(null);
    this.loading.set(true);
    try {
      const valid = await firstValueFrom(
        this.tradingApi.validateQuantity(currentItem.holdingQuantity, quantity),
      );
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      if (!valid) {
        this.error.set('Enter whole shares and do not sell more than the holding.');
        if (input) {
          input.value = String(currentItem.quantity);
        }
        return;
      }

      const items = this.cart().map((existing) =>
        existing.id === currentItem.id ? candidate : existing,
      );
      await this.workspace.saveCart(items);
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.cart.set(items);
      this.stale.set(false);
    } catch (error: unknown) {
      if (!this.isCurrentOperation(operation, scopeKey)) {
        return;
      }
      this.error.set(this.errorMessage(error, 'Could not validate or save the quantity.'));
      this.stale.set(this.hasLoaded);
    } finally {
      if (this.isCurrentOperation(operation, scopeKey)) {
        this.loading.set(false);
      }
    }
  }

  private calculateTotals(items: ResearchCartItem[]): CartTotals | null {
    const active = items.filter((item) => item.quantity !== 0);
    if (!active.length || active.some((item) => this.estimate(item) === null)) {
      return null;
    }
    const currencies = new Set(active.map((item) => item.currency));
    if (currencies.size !== 1 || currencies.has(null)) {
      return null;
    }
    const currency = [...currencies][0];
    if (!currency) {
      return null;
    }
    const amounts = formatCartTotals(active);
    return amounts === null ? null : { currency, ...amounts };
  }

  private recordGroups(
    groups: readonly (readonly [string, Record<string, unknown>])[],
  ): CartDetailGroup[] {
    return groups.map(([label, record]) => ({
      label,
      fields: this.recordFields(record),
    }));
  }

  private recordFields(record: object): CartDetailField[] {
    return Object.entries(record)
      .filter(([key]) => !this.isSensitiveField(key))
      .map(([key, value]) => ({
        label: this.labelForField(key),
        value: this.formatDetailValue(value),
      }));
  }

  private toDetailFields(entries: readonly (readonly [string, unknown])[]): CartDetailField[] {
    return entries.map(([label, value]) => ({
      label,
      value: this.formatDetailValue(value),
    }));
  }

  private formatDetailValue(value: unknown, depth = 0): string {
    if (value === null || value === undefined || value === '') {
      return 'Unavailable';
    }
    if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') {
      return String(value);
    }
    if (Array.isArray(value)) {
      return value.map((entry) => this.formatDetailValue(entry, depth + 1)).join(', ');
    }
    if (typeof value === 'object') {
      if (depth >= 2) {
        return '[nested data]';
      }
      return Object.entries(value as Record<string, unknown>)
        .filter(([key]) => !this.isSensitiveField(key))
        .map(
          ([key, entry]) =>
            `${this.labelForField(key)}: ${this.formatDetailValue(entry, depth + 1)}`,
        )
        .join('; ');
    }
    return 'Unavailable';
  }

  private labelForField(key: string): string {
    return key
      .replaceAll(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replaceAll(/[_-]+/g, ' ')
      .replaceAll(/\b\w/g, (character) => character.toUpperCase());
  }

  private isSensitiveField(key: string): boolean {
    return /(credential|secret|token|password|authorization|api.?key)/i.test(key);
  }

  private isCurrentOperation(operation: number, scopeKey: string | null): boolean {
    return (
      operation === this.operationGeneration && scopeKey === this.workspace.currentStorageScopeKey
    );
  }

  private errorMessage(error: unknown, fallback: string): string {
    return error instanceof Error ? error.message : fallback;
  }
}
