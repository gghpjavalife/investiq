import {
  Component,
  computed,
  effect,
  inject,
  OnInit,
  signal,
  type TemplateRef,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { firstValueFrom } from 'rxjs';
import {
  ExploreQuickFilter,
  ExploreUniverse,
  EquityThesisBatchResult,
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
  ScannerResult,
} from '../model/equity-scanner.models';
import {
  clearPublishedRows,
  loadPublishedCatalog,
  loadPublishedRows,
  runEquityThesisBatch,
} from '../store/equity-scanner.actions';
import {
  selectEquityThesisError,
  selectEquityThesisFailures,
  selectEquityThesisLoading,
  selectEquityThesisResults,
  selectPublishedCatalog,
  selectPublishedRows,
  selectPublishedRowsBatchId,
  selectPublishedRowsMessage,
  selectPublishedRowsStatus,
  selectSnapshotError,
  selectSnapshotLoading,
} from '../store/equity-scanner.selectors';
import { loadPortfolio } from '../../portfolio/store/portfolio.actions';
import { selectPortfolioHoldings } from '../../portfolio/store/portfolio.selectors';
import { Holding } from '../../portfolio/model/portfolio.models';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { GghpDataTableComponent } from '../../../shared/gghp-data-table/gghp-data-table.component';
import {
  type GghpDataTableAction,
  type GghpDataTableActionContext,
  type GghpDataTableActionEvent,
  type GghpDataTableColumn,
  type GghpDataTableDetailContext,
  type GghpDataTableExpandable,
  type GghpDataTableFilterOption,
  type GghpDataTableSelection,
  type GghpDataTableSort,
  type GghpDataTableTone,
} from '../../../shared/gghp-data-table/gghp-data-table.models';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { AiProviderProfilePreference } from '../../settings/model/application-preferences.models';

interface ExploreStage {
  name: string;
  count: number;
  total: number;
  status: 'ready' | 'partial' | 'idle' | 'loading' | 'unavailable';
  detail: string;
}

type ScannerRecordKey =
  'instrument' | 'quote' | 'features' | 'fundamentals' | 'decision' | 'enrichment' | 'macro';

interface ScannerOptionalField {
  key: string;
  sourceKey: ScannerRecordKey;
  source: string;
  path: readonly string[];
  label: string;
  numeric: boolean;
}

interface ScannerDetailGroup {
  label: string;
  fields: { key: string; label: string; value: string }[];
}

const SIGNAL_RANK: Readonly<Record<string, number>> = {
  'ADD / STRONG BUY': 5,
  'STRONG BUY': 4,
  BUY: 3,
  WATCH: 2,
  HOLD: 2,
  SELL: 1,
  'STRONG SELL': 0,
  'NOT RATED': -1,
  REJECTED: -2,
  'TRIM / EXIT': -2,
};

const TECHNICAL_CHECK_TOTAL = 22;
const SCANNER_RECORDS: readonly (readonly [ScannerRecordKey, string])[] = [
  ['instrument', 'Instrument'],
  ['quote', 'Quote'],
  ['features', 'Features'],
  ['fundamentals', 'Fundamentals'],
  ['decision', 'Decision'],
  ['enrichment', 'Enrichment'],
  ['macro', 'Macro'],
] as const;

@Component({
  selector: 'app-equities',
  standalone: true,
  imports: [
    MatCardModule,
    MatButtonModule,
    RouterLink,
    LoadingComponent,
    ErrorMessageComponent,
    GghpDataTableComponent,
  ],
  templateUrl: './equities.component.html',
  styleUrl: './equities.component.scss',
})
export class EquitiesComponent implements OnInit {
  private readonly store = inject(Store);
  private readonly researchWorkspace = inject(ResearchWorkspaceService);
  private readonly settingsStorage = inject(SettingsStorageService);
  private readonly intelligenceApi = inject(IntelligenceApiService);
  private lastRowsRequest = '';

  readonly catalog = this.store.selectSignal(selectPublishedCatalog);
  readonly publishedRows = this.store.selectSignal(selectPublishedRows);
  readonly publishedRowsBatchId = this.store.selectSignal(selectPublishedRowsBatchId);
  readonly publishedRowsStatus = this.store.selectSignal(selectPublishedRowsStatus);
  readonly publishedRowsMessage = this.store.selectSignal(selectPublishedRowsMessage);
  readonly snapshotLoading = this.store.selectSignal(selectSnapshotLoading);
  readonly snapshotError = this.store.selectSignal(selectSnapshotError);
  readonly thesisResults = this.store.selectSignal(selectEquityThesisResults);
  readonly thesisFailures = this.store.selectSignal(selectEquityThesisFailures);
  readonly thesisLoading = this.store.selectSignal(selectEquityThesisLoading);
  readonly thesisError = this.store.selectSignal(selectEquityThesisError);
  readonly portfolioHoldings = this.store.selectSignal(selectPortfolioHoldings);
  readonly workspaceMessage = signal<string | null>(null);
  readonly workspaceError = signal<string | null>(null);
  readonly searchText = signal('');
  readonly universe = signal<ExploreUniverse>('portfolio');
  readonly selectedInstrumentKeys = signal<string[]>([]);
  readonly selectedRowKeys = signal<string[]>([]);
  readonly expandedRowKeys = signal<ReadonlySet<string>>(new Set());
  readonly quickFilter = signal<ExploreQuickFilter>('passed');
  readonly aiProfile = signal<AiProviderProfilePreference | null>(null);
  readonly aiCredentialReady = signal<boolean | null>(null);

  private readonly scannerRowDetails =
    viewChild<TemplateRef<GghpDataTableDetailContext<PublishedEquityScannerRow>>>(
      'scannerRowDetails',
    );

  readonly universeListings = computed(() => {
    const listings = this.catalog()?.listings ?? [];
    switch (this.universe()) {
      case 'all':
        return listings;
      case 'nse':
        return listings.filter((item) => item.exchange.toUpperCase() === 'NSE');
      case 'bse':
        return listings.filter((item) => item.exchange.toUpperCase() === 'BSE');
      case 'portfolio':
        return this.portfolioListings(listings, this.portfolioHoldings());
      case 'individual':
        return listings;
      case 'select':
        return [];
    }
  });
  readonly filteredListings = computed(() => {
    const query = this.searchText().trim().toUpperCase();
    return this.universeListings().filter(
      (item) =>
        !query ||
        item.ticker.toUpperCase().includes(query) ||
        (item.sector ?? '').toUpperCase().includes(query),
    );
  });
  readonly activeInstrumentKeys = computed(() =>
    this.universe() === 'individual'
      ? this.universeListings()
          .filter((item) => this.selectedInstrumentKeys().includes(item.instrumentKey))
          .map((item) => item.instrumentKey)
      : this.universeListings().map((item) => item.instrumentKey),
  );
  readonly stageSummary = computed(() => this.buildStageSummary());
  readonly eligibleRows = computed(() =>
    this.publishedRows().filter(
      (row) =>
        row.stage2Passed === true &&
        row.recommendation !== 'REJECTED' &&
        this.hasTechnicalFeatures(row),
    ),
  );
  readonly eligibleSelectedRows = computed(() => {
    const selected = new Set(this.selectedRowKeys());
    return this.eligibleRows().filter((row) => selected.has(row.instrumentKey));
  });
  readonly quickFilteredRows = computed(() =>
    this.publishedRows().filter((row) => this.matchesQuickFilter(row)),
  );
  readonly scannerTableColumns = computed(() => this.buildScannerTableColumns());
  readonly scannerDefaultSort: GghpDataTableSort = { key: 'signal', direction: 'desc' };
  readonly scannerPageSizeOptions = [10, 25, 50, 100] as const;
  readonly scannerRowIdentity = (row: PublishedEquityScannerRow): string => row.instrumentKey;
  readonly scannerSelectionConfig = computed<GghpDataTableSelection<PublishedEquityScannerRow>>(
    () => ({
      selectedKeys: new Set(this.selectedRowKeys()),
      selectAllLabel: 'Select all filtered scanner rows',
      rowLabel: (row) => row.ticker,
    }),
  );
  readonly scannerExpandableConfig =
    computed<GghpDataTableExpandable<PublishedEquityScannerRow> | null>(() => {
      const template = this.scannerRowDetails();
      return template
        ? {
            template,
            expandedKeys: this.expandedRowKeys(),
            rowLabel: (row) => row.ticker,
          }
        : null;
    });
  readonly scannerToolbarActions = computed<
    readonly GghpDataTableAction<PublishedEquityScannerRow>[]
  >(() => [
    {
      id: 'select-page',
      label: 'Select page',
      placement: 'toolbar',
      disabled: (context) => context.pageRows.length === 0,
    },
    {
      id: 'clear-selection',
      label: 'Clear selection',
      placement: 'toolbar',
      disabled: () => this.selectedRowKeys().length === 0,
    },
    {
      id: 'add-to-cart',
      label: 'Add to Cart',
      placement: 'toolbar',
      variant: 'primary',
    },
    {
      id: 'stage-four',
      label: this.thesisLoading() ? 'Researching…' : 'AI Thesis',
      placement: 'toolbar',
      variant: 'primary',
      disabled:
        this.thesisLoading() ||
        this.eligibleSelectedRows().length === 0 ||
        !this.aiCredentialReady(),
    },
    {
      id: 'refresh',
      label: 'Refresh',
      placement: 'toolbar',
    },
  ]);
  readonly scannerFooterActions: readonly GghpDataTableAction<PublishedEquityScannerRow>[] = [
    {
      id: 'copy-page',
      label: 'Copy page',
      placement: 'footer',
      disabled: (context) => context.pageRows.length === 0,
    },
    {
      id: 'download-csv',
      label: 'Export CSV',
      placement: 'footer',
      disabled: (context) => context.filteredRows.length === 0,
    },
  ];
  readonly scannerSelectionSummary = computed(
    () =>
      `${
        this.quickFilteredRows().filter((row) => this.selectedRowKeys().includes(row.instrumentKey))
          .length
      } selected`,
  );
  readonly rankedThesisResults = computed(() =>
    [...this.thesisResults()].sort(
      (left, right) =>
        right.thesis.confidence_score - left.thesis.confidence_score ||
        left.thesis.symbol.localeCompare(right.thesis.symbol),
    ),
  );
  readonly highConfidenceBuyResults = computed(() =>
    this.thesisResults().filter(
      (result) =>
        result.thesis.confidence_score >= 0.8 &&
        ['BUY', 'STRONG_BUY'].includes(result.thesis.stance),
    ),
  );

  constructor() {
    effect(() => {
      const catalog = this.catalog();
      const keys = this.activeInstrumentKeys();
      if (!catalog || !['AVAILABLE', 'PARTIAL'].includes(catalog.status)) {
        return;
      }
      const requestKey = `${catalog.batchId ?? ''}:${keys.join(',')}`;
      if (requestKey === this.lastRowsRequest) {
        return;
      }
      this.lastRowsRequest = requestKey;
      this.selectedRowKeys.set([]);
      if (keys.length > 0) {
        this.store.dispatch(loadPublishedRows({ instrumentKeys: keys }));
      } else {
        this.store.dispatch(clearPublishedRows());
      }
    });
  }

  ngOnInit(): void {
    this.store.dispatch(loadPortfolio());
    this.store.dispatch(loadPublishedCatalog());
    void this.loadAiConfiguration();
  }

  reloadCatalog(): void {
    this.lastRowsRequest = '';
    this.store.dispatch(loadPublishedCatalog());
  }

  selectUniverse(value: string): void {
    if (
      value === 'portfolio' ||
      value === 'all' ||
      value === 'nse' ||
      value === 'bse' ||
      value === 'individual' ||
      value === 'select'
    ) {
      this.universe.set(value);
      this.searchText.set('');
      this.selectedInstrumentKeys.set([]);
      this.selectedRowKeys.set([]);
    }
  }

  setIndividualSelected(listing: PublishedEquityScannerListing, checked: boolean): void {
    this.selectedInstrumentKeys.update((current) => {
      const next = new Set(current);
      if (checked) {
        next.add(listing.instrumentKey);
      } else {
        next.delete(listing.instrumentKey);
      }
      return [...next];
    });
  }

  isIndividualSelected(instrumentKey: string): boolean {
    return this.selectedInstrumentKeys().includes(instrumentKey);
  }

  updateSearch(event: Event): void {
    this.searchText.set((event.target as HTMLInputElement).value);
  }

  handleIndividualSelectionChange(listing: PublishedEquityScannerListing, event: Event): void {
    this.setIndividualSelected(listing, (event.target as HTMLInputElement).checked);
  }

  clearRowSelection(): void {
    this.selectedRowKeys.set([]);
  }

  updateTableSelection(keys: ReadonlySet<string>): void {
    this.selectedRowKeys.set([...keys]);
  }

  updateExpandedRows(keys: ReadonlySet<string>): void {
    this.expandedRowKeys.set(keys);
  }

  setRowSelected(row: PublishedEquityScannerRow, checked: boolean): void {
    this.selectedRowKeys.update((current) => {
      const next = new Set(current);
      checked ? next.add(row.instrumentKey) : next.delete(row.instrumentKey);
      return [...next];
    });
  }

  isRowSelected(instrumentKey: string): boolean {
    return this.selectedRowKeys().includes(instrumentKey);
  }

  setQuickFilter(value: string): void {
    if (
      value === 'passed' ||
      value === 'ready-ai' ||
      value === 'volume' ||
      value === 'compounders'
    ) {
      this.quickFilter.set(value);
    }
  }

  handleScannerTableAction(event: GghpDataTableActionEvent<PublishedEquityScannerRow>): void {
    switch (event.actionId) {
      case 'select-page':
        this.selectedRowKeys.update((current) => [
          ...new Set([...current, ...event.pageRows.map((row) => row.instrumentKey)]),
        ]);
        break;
      case 'clear-selection':
        this.clearRowSelection();
        break;
      case 'add-to-cart':
        void this.addSelectedToCart(this.selectedRowsInContext(event));
        break;
      case 'stage-four':
        this.runStageFour();
        break;
      case 'refresh':
        this.reloadCatalog();
        break;
      case 'copy-page':
        void this.copyPage(event.pageRows, event.columns);
        break;
      case 'download-csv':
        this.downloadCsv(event.filteredRows, event.columns);
        break;
    }
  }

  private selectedRowsInContext(
    context: GghpDataTableActionContext<PublishedEquityScannerRow>,
  ): PublishedEquityScannerRow[] {
    const filteredKeys = new Set(context.filteredRows.map((row) => row.instrumentKey));
    return context.selectedRows.filter((row) => filteredKeys.has(row.instrumentKey));
  }

  private async copyPage(
    rows: readonly PublishedEquityScannerRow[],
    columns: readonly GghpDataTableColumn<PublishedEquityScannerRow>[],
  ): Promise<void> {
    const text = [
      columns.map((column) => column.label),
      ...rows.map((row) => columns.map((column) => this.copyCellValue(row, column))),
    ]
      .map((values) => values.join('\t'))
      .join('\n');
    try {
      await navigator.clipboard.writeText(text);
      this.workspaceMessage.set(`Copied ${rows.length} rows from this page.`);
      this.workspaceError.set(null);
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not copy the current page.',
      );
    }
  }

  private downloadCsv(
    rows: readonly PublishedEquityScannerRow[],
    columns: readonly GghpDataTableColumn<PublishedEquityScannerRow>[],
  ): void {
    const csv = [
      columns.map((column) => this.csvCell(column.label)).join(','),
      ...rows.map((row) =>
        columns.map((column) => this.csvCell(this.csvValue(row, column))).join(','),
      ),
    ].join('\r\n');
    const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = 'gghp-equity-research.csv';
    anchor.click();
    URL.revokeObjectURL(url);
  }

  private copyCellValue(
    row: PublishedEquityScannerRow,
    column: GghpDataTableColumn<PublishedEquityScannerRow>,
  ): string {
    const value = column.value(row);
    if (value === null || value === undefined || value === '') {
      return '';
    }
    const formatted = column.formatter ? column.formatter(value, row) : String(value);
    const badges = column.badges?.(row).map((badge) => badge.label) ?? [];
    return [formatted, ...badges].join(' ');
  }

  private csvValue(
    row: PublishedEquityScannerRow,
    column: GghpDataTableColumn<PublishedEquityScannerRow>,
  ): string {
    const value = column.value(row);
    if (value === null || value === undefined || value === '') {
      return '';
    }
    const badges = column.badges?.(row).map((badge) => badge.label) ?? [];
    return [String(value), ...badges].join(' ');
  }

  private async addSelectedToCart(rows: readonly PublishedEquityScannerRow[]): Promise<void> {
    this.workspaceError.set(null);
    this.workspaceMessage.set(null);
    if (rows.length === 0) {
      this.workspaceError.set('Select one or more visible research rows before adding to Cart.');
      return;
    }
    try {
      const result = await this.researchWorkspace.addScannerRows(
        rows.map((row) => this.toScannerResult(row)),
        rows,
      );
      this.workspaceMessage.set(
        `${result.result.added} stock(s) added to Cart; ${result.result.skipped} already in Cart.`,
      );
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not add selected stocks to Cart.',
      );
    }
  }

  runStageFour(): void {
    const profile = this.aiProfile();
    const keys = this.eligibleSelectedRows().map((row) => row.instrumentKey);
    if (!profile || !this.aiCredentialReady()) {
      this.workspaceError.set('Configure and verify a saved Gemini credential in Settings first.');
      return;
    }
    if (keys.length === 0) {
      this.workspaceError.set(
        'Stage 4 requires selected rows that passed Stage 2 JEV with technical features.',
      );
      return;
    }
    this.workspaceError.set(null);
    this.store.dispatch(
      runEquityThesisBatch({
        request: {
          instrumentKeys: keys,
          requestedInstrumentKeys: keys,
          configurationId: profile.id,
          providerId: 'GEMINI',
          model: profile.model,
        },
      }),
    );
  }

  async addHighConfidenceToCart(): Promise<void> {
    this.workspaceError.set(null);
    this.workspaceMessage.set(null);
    try {
      const recommendations = this.highConfidenceBuyResults();
      const rows = recommendations.map((result) => this.toScannerResultForThesis(result));
      if (rows.length === 0) {
        this.workspaceError.set('No HIGH-confidence BUY recommendations are available to add.');
        return;
      }
      const sourceRows = recommendations.map((result) => {
        const row = this.rowForResult(result);
        if (!row) {
          throw new Error(`Published scanner row for ${result.thesis.symbol} is unavailable.`);
        }
        return row;
      });
      const response = await this.researchWorkspace.addScannerRows(rows, sourceRows);
      this.workspaceMessage.set(
        `${response.result.added} high-confidence recommendation(s) added; ${response.result.skipped} already in Cart.`,
      );
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not add Stage 4 recommendations to Cart.',
      );
    }
  }

  rowForResult(result: EquityThesisBatchResult): PublishedEquityScannerRow | undefined {
    return this.publishedRows().find((row) => row.instrumentKey === result.instrumentKey);
  }

  confidenceTier(score: number): 'HIGH' | 'MEDIUM' | 'LOW' {
    if (score >= 0.8) {
      return 'HIGH';
    }
    return score >= 0.55 ? 'MEDIUM' : 'LOW';
  }

  percent(value: number | null): string {
    return value === null || !Number.isFinite(value)
      ? '—'
      : `${value > 0 ? '+' : ''}${value.toFixed(2)}%`;
  }

  price(value: number | null): string {
    return value === null || !Number.isFinite(value)
      ? '—'
      : `₹${value.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
  }

  scannerDetailGroups(row: PublishedEquityScannerRow): ScannerDetailGroup[] {
    return SCANNER_RECORDS.map(([source, label]) => ({
      label,
      fields: this.scalarFields(row[source]).map((field) => ({
        key: `${source}.${field.path.join('.')}`,
        label: field.path.map((part) => this.friendlyFieldLabel(part)).join(' · '),
        value: this.displayScalar(field.value),
      })),
    })).filter((group) => group.fields.length > 0);
  }

  private buildScannerTableColumns(): GghpDataTableColumn<PublishedEquityScannerRow>[] {
    const signals = this.filterOptions(
      this.publishedRows().map((row) => row.recommendation),
      true,
    );
    const horizons = this.filterOptions(this.publishedRows().map((row) => row.horizon));
    const optionalFields = this.scannerOptionalFields();
    return [
      {
        key: 'symbol',
        label: 'STOCK',
        kind: 'text',
        value: (row) => this.normalizeTicker(row.ticker),
        sortValue: (row) => this.stockSortValue(row),
        defaultSortDirection: 'asc',
        minWidth: '10rem',
        preferredWidth: '12rem',
        filter: {
          type: 'text',
          placeholder: 'Search symbol or company',
          value: (row) =>
            `${row.ticker} ${this.text(row.instrument['name'])} ${row.exchange}`.trim(),
        },
        badges: (row) => [
          ...(row.exchange ? [{ label: row.exchange, tone: 'muted' as const }] : []),
          ...(row.isFno === true ? [{ label: 'F&O', tone: 'gold' as const }] : []),
        ],
      },
      {
        key: 'signal',
        label: 'VERDICT',
        kind: 'action',
        value: (row) => row.recommendation,
        compare: (left, right) =>
          this.signalSortValue(left) - this.signalSortValue(right) ||
          left.ticker.localeCompare(right.ticker),
        defaultSortDirection: 'desc',
        dataAttribute: 'action',
        filter: { type: 'select', value: (row) => row.recommendation, options: signals },
      },
      {
        key: 'investment_tag',
        label: 'HORIZON',
        kind: 'text',
        value: (row) => row.horizon,
        sortValue: (row) => row.horizon || null,
        defaultSortDirection: 'desc',
        nullsLast: true,
        minWidth: '8rem',
        tone: (row) =>
          row.horizon === 'REJECT'
            ? 'negative'
            : ['STRONG BUY', 'BUY'].includes(row.recommendation)
              ? 'positive'
              : 'neutral',
        filter: { type: 'select', value: (row) => row.horizon, options: horizons },
      },
      {
        key: 'strength',
        label: 'TECH SCORE',
        kind: 'technical-score',
        value: (row) => row.positiveChecks,
        formatter: (value) =>
          typeof value === 'number' ? `${value}/${TECHNICAL_CHECK_TOTAL}` : '—',
        sortValue: (row) => this.technicalStrength(row),
        defaultSortDirection: 'desc',
        nullsLast: true,
        minWidth: '7rem',
        meter: (row) =>
          row.positiveChecks === null
            ? null
            : {
                value: row.positiveChecks,
                max: TECHNICAL_CHECK_TOTAL,
                label: 'Technical score',
              },
        filter: {
          type: 'select',
          value: (row) => this.technicalStrength(row),
          options: [
            { label: '25%+', value: 25 },
            { label: '50%+', value: 50 },
            { label: '75%+', value: 75 },
          ],
          matches: (_row, value, selected) =>
            typeof value === 'number' && value * 100 >= Number(selected),
        },
      },
      {
        key: 'fund_grade',
        label: 'FUND. GRADE',
        kind: 'text',
        value: (row) => row.fundGrade,
        sortValue: (row) => this.fundamentalSortValue(row),
        defaultSortDirection: 'desc',
        tone: (row) => this.fundamentalTone(row),
        filter: {
          type: 'select',
          value: (row) => this.fundamentalTone(row),
          options: [
            { label: 'Strong', value: 'positive' },
            { label: 'Moderate', value: 'warning' },
            { label: 'Weak', value: 'negative' },
            { label: 'Unavailable', value: 'neutral' },
          ],
        },
      },
      {
        key: 'price',
        label: 'PRICE',
        kind: 'currency',
        value: (row) => row.price,
        formatter: (_value, row) => this.price(row.price),
        sortValue: (row) => row.price,
        defaultSortDirection: 'desc',
        nullsLast: true,
        filter: {
          type: 'number',
          value: (row) => row.price,
          operators: ['range'],
        },
      },
      {
        key: 'chg',
        label: '1D %',
        kind: 'percent',
        value: (row) => row.dailyChangePct,
        formatter: (_value, row) => this.percent(row.dailyChangePct),
        sortValue: (row) => row.dailyChangePct,
        defaultSortDirection: 'desc',
        nullsLast: true,
        dataAttribute: 'financial-sign',
        tone: (_row, value) => this.financialTone(value),
        filter: {
          type: 'select',
          value: (row) => row.dailyChangePct,
          options: [
            { label: 'Gainers', value: 'up' },
            { label: 'Losers', value: 'down' },
          ],
          matches: (_row, value, selected) =>
            typeof value === 'number' && (selected === 'up' ? value >= 0 : value < 0),
        },
      },
      {
        key: 'm1',
        label: '1M %',
        kind: 'percent',
        value: (row) => row.oneMonthChangePct,
        formatter: (_value, row) => this.percent(row.oneMonthChangePct),
        sortValue: (row) => row.oneMonthChangePct,
        defaultSortDirection: 'desc',
        nullsLast: true,
        dataAttribute: 'financial-sign',
        tone: (_row, value) => this.financialTone(value),
        filter: {
          type: 'select',
          value: (row) => row.oneMonthChangePct,
          options: [
            { label: 'Positive', value: 0 },
            { label: '10%+', value: 10 },
          ],
          matches: (_row, value, selected) =>
            typeof value === 'number' && value >= Number(selected),
        },
      },
      {
        key: 'm3',
        label: '3M %',
        kind: 'percent',
        value: (row) => row.threeMonthChangePct,
        formatter: (_value, row) => this.percent(row.threeMonthChangePct),
        sortValue: (row) => row.threeMonthChangePct,
        defaultSortDirection: 'desc',
        nullsLast: true,
        dataAttribute: 'financial-sign',
        tone: (_row, value) => this.financialTone(value),
      },
      {
        key: 'vol',
        label: 'REL VOL',
        kind: 'number',
        value: (row) => row.relativeVolume,
        formatter: (_value, row) =>
          row.relativeVolume === null ? '—' : `${row.relativeVolume.toFixed(2)}x`,
        sortValue: (row) => row.relativeVolume,
        defaultSortDirection: 'desc',
        nullsLast: true,
        filter: {
          type: 'select',
          value: (row) => row.relativeVolume,
          options: [
            { label: '1x+', value: 1 },
            { label: '2x+', value: 2 },
          ],
          matches: (_row, value, selected) =>
            typeof value === 'number' && value >= Number(selected),
        },
      },
      {
        key: 'rsi',
        label: 'RSI 14',
        kind: 'number',
        value: (row) => row.rsi14,
        formatter: (_value, row) => row.rsi14?.toFixed(2) ?? '—',
        sortValue: (row) => row.rsi14,
        defaultSortDirection: 'desc',
        nullsLast: true,
        tone: (_row, value) => this.rsiTone(value),
        filter: { type: 'number', value: (row) => row.rsi14, operators: ['range'] },
      },
      {
        key: 'gate_why',
        label: 'GATE WHY',
        kind: 'badge',
        value: (row) => row.gateReason,
        sortValue: (row) => row.gateReason,
        defaultSortDirection: 'desc',
        minWidth: '10rem',
        maxWidth: '18rem',
        dataAttribute: 'gate',
        tone: (row) => this.gateTone(row),
        filter: {
          type: 'text',
          placeholder: 'Search gate reason',
          value: (row) => row.gateReason,
        },
      },
      {
        key: 'ai_confidence',
        label: 'AI THESIS',
        kind: 'text',
        value: (row) => this.aiConfidence(row),
        formatter: (_value, row) => this.formatAiConfidence(row),
        sortValue: (row) => this.aiConfidence(row),
        defaultSortDirection: 'desc',
        nullsLast: true,
        tone: (row) => this.aiConfidenceTone(row),
      },
      ...optionalFields.map((field) => this.optionalScannerColumn(field)),
    ];
  }

  private optionalScannerColumn(
    field: ScannerOptionalField,
  ): GghpDataTableColumn<PublishedEquityScannerRow> {
    return {
      key: field.key,
      label: field.label,
      kind: field.numeric ? 'number' : 'text',
      value: (row) => this.optionalFieldValue(row, field),
      sortValue: (row) => this.optionalFieldValue(row, field),
      defaultSortDirection: 'desc',
      nullsLast: true,
      optional: true,
      defaultVisible: false,
      preferredWidth: '11rem',
      minWidth: '8rem',
      maxWidth: '18rem',
      align: field.numeric ? 'right' : 'left',
      filter: field.numeric
        ? {
            type: 'number',
            value: (row) => {
              const value = this.optionalFieldValue(row, field);
              return typeof value === 'number' ? value : null;
            },
            operators: ['range'],
          }
        : {
            type: 'text',
            value: (row) => this.optionalFieldValue(row, field),
          },
    };
  }

  private scannerOptionalFields(): ScannerOptionalField[] {
    const valuesByKey = new Map<
      string,
      {
        sourceKey: ScannerRecordKey;
        source: string;
        path: readonly string[];
        values: (string | number | boolean)[];
      }
    >();
    for (const row of this.publishedRows()) {
      for (const [source, label] of SCANNER_RECORDS) {
        for (const field of this.scalarFields(row[source])) {
          const key = `${source}:${field.path.join('.')}`;
          const current = valuesByKey.get(key) ?? {
            sourceKey: source,
            source: label,
            path: field.path,
            values: [],
          };
          current.values.push(field.value);
          valuesByKey.set(key, current);
        }
      }
    }
    return [...valuesByKey.entries()]
      .map(([key, field]) => ({
        key: `raw:${key}`,
        sourceKey: field.sourceKey,
        source: field.source,
        path: field.path,
        label: `${field.source} · ${field.path.map((part) => this.friendlyFieldLabel(part)).join(' · ')}`,
        numeric: field.values.every((value) => typeof value === 'number'),
      }))
      .sort(
        (left, right) =>
          this.optionalFieldPriority(left.label) - this.optionalFieldPriority(right.label) ||
          left.label.localeCompare(right.label),
      );
  }

  private scalarFields(
    value: unknown,
    path: readonly string[] = [],
    depth = 0,
  ): { path: readonly string[]; value: string | number | boolean }[] {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      return [];
    }
    return Object.entries(value).flatMap(([key, fieldValue]) => {
      const fieldPath = [...path, key];
      if (
        typeof fieldValue === 'string' ||
        typeof fieldValue === 'number' ||
        typeof fieldValue === 'boolean'
      ) {
        return [{ path: fieldPath, value: fieldValue }];
      }
      return depth < 1 ? this.scalarFields(fieldValue, fieldPath, depth + 1) : [];
    });
  }

  private optionalFieldValue(
    row: PublishedEquityScannerRow,
    field: ScannerOptionalField,
  ): string | number | null {
    let value: unknown = row[field.sourceKey];
    for (const part of field.path) {
      if (typeof value !== 'object' || value === null || Array.isArray(value)) {
        return null;
      }
      value = (value as Record<string, unknown>)[part];
    }
    if (field.numeric) {
      return typeof value === 'number' && Number.isFinite(value) ? value : null;
    }
    return typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean'
      ? String(value)
      : null;
  }

  private filterOptions(
    values: readonly string[],
    mapHoldToWatch = false,
  ): GghpDataTableFilterOption[] {
    const unique = [...new Set(values.filter((value) => value.trim() !== ''))];
    return unique
      .sort((left, right) => {
        if (mapHoldToWatch) {
          const leftRank = SIGNAL_RANK[left] ?? -99;
          const rightRank = SIGNAL_RANK[right] ?? -99;
          return rightRank - leftRank || left.localeCompare(right);
        }
        return left.localeCompare(right);
      })
      .map((value) => ({
        label: mapHoldToWatch && value === 'HOLD' ? 'WATCH' : value,
        value,
      }));
  }

  private stockSortValue(row: PublishedEquityScannerRow): string {
    return `${this.normalizeTicker(row.ticker)} ${this.text(row.instrument['name'])} (${row.exchange})`.toLocaleLowerCase();
  }

  private signalSortValue(row: PublishedEquityScannerRow): number {
    return (SIGNAL_RANK[row.recommendation] ?? -1) * 1000 + (row.signalScore ?? 0);
  }

  private technicalStrength(row: PublishedEquityScannerRow): number | null {
    return row.positiveChecks === null ? null : row.positiveChecks / TECHNICAL_CHECK_TOTAL;
  }

  private fundamentalTone(row: PublishedEquityScannerRow): GghpDataTableTone {
    const fScore = row.piotroskiF;
    const zScore = this.namedNumber(row, ['altman_z', 'altman_z_score']);
    if (fScore === null && zScore === null) {
      return 'neutral';
    }
    if ((fScore !== null && fScore < 4) || (zScore !== null && zScore < 1.81)) {
      return 'negative';
    }
    if (fScore !== null && zScore !== null && fScore >= 6 && zScore >= 2.6) {
      return 'positive';
    }
    return 'warning';
  }

  private fundamentalSortValue(row: PublishedEquityScannerRow): number {
    switch (this.fundamentalTone(row)) {
      case 'positive':
        return 3;
      case 'warning':
        return 2;
      case 'negative':
        return 1;
      default:
        return 0;
    }
  }

  private namedNumber(row: PublishedEquityScannerRow, names: readonly string[]): number | null {
    const normalizedNames = new Set(
      names.map((name) => name.replace(/[^a-z0-9]/gi, '').toLowerCase()),
    );
    for (const [source] of SCANNER_RECORDS) {
      for (const field of this.scalarFields(row[source])) {
        if (
          normalizedNames.has(
            field.path[field.path.length - 1].replace(/[^a-z0-9]/gi, '').toLowerCase(),
          ) &&
          typeof field.value === 'number' &&
          Number.isFinite(field.value)
        ) {
          return field.value;
        }
      }
    }
    return null;
  }

  private aiConfidence(row: PublishedEquityScannerRow): number | null {
    return this.namedNumber(row, ['ai_confidence']);
  }

  private formatAiConfidence(row: PublishedEquityScannerRow): string {
    const value = this.aiConfidence(row);
    if (value === null) {
      return '—';
    }
    const tier = value >= 80 ? 'HIGH' : value >= 55 ? 'MOD' : 'LOW';
    return `${tier} (${value.toFixed(1)}%)`;
  }

  private aiConfidenceTone(row: PublishedEquityScannerRow): GghpDataTableTone | null {
    const value = this.aiConfidence(row);
    return value === null ? null : value >= 80 ? 'positive' : value >= 55 ? 'warning' : 'negative';
  }

  private financialTone(value: unknown): GghpDataTableTone | null {
    return typeof value !== 'number'
      ? null
      : value > 0
        ? 'positive'
        : value < 0
          ? 'negative'
          : 'neutral';
  }

  private rsiTone(value: unknown): GghpDataTableTone | null {
    if (typeof value !== 'number') {
      return null;
    }
    return value >= 50 && value <= 70
      ? 'positive'
      : value > 75 || value < 35
        ? 'negative'
        : 'warning';
  }

  private gateTone(row: PublishedEquityScannerRow): GghpDataTableTone {
    if (['REJECTED', 'TRIM / EXIT'].includes(row.recommendation)) {
      return 'negative';
    }
    if (row.gateReason === 'All Gates Passed') {
      return 'positive';
    }
    return row.gateReason.includes('Low Rel Vol') ? 'warning' : 'neutral';
  }

  private friendlyFieldLabel(value: string): string {
    return value
      .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/[_-]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .replace(/^./, (letter) => letter.toLocaleUpperCase());
  }

  private optionalFieldPriority(label: string): number {
    const value = label.toLocaleLowerCase();
    if (/\b(signal|score|rating|eligibility)\b/.test(value)) {
      return 0;
    }
    if (/\b(price|return|change|p.?l|profit|quantity|value)\b/.test(value)) {
      return 1;
    }
    if (/\b(sector|industry|event|news)\b/.test(value)) {
      return 2;
    }
    if (/\b(rsi|volume|momentum|trend|technical)\b/.test(value)) {
      return 3;
    }
    if (/\b(valuation|fundamentals|earnings|revenue|debt)\b/.test(value)) {
      return 4;
    }
    return 5;
  }

  private displayScalar(value: string | number | boolean): string {
    return String(value);
  }

  private buildStageSummary(): ExploreStage[] {
    const rows = this.publishedRows();
    const selectedCount = this.activeInstrumentKeys().length;
    const quoteCount = rows.filter((row) => this.hasValues(row.quote)).length;
    const passedCount = rows.filter(
      (row) => row.stage2Passed === true && this.hasTechnicalFeatures(row),
    ).length;
    const enrichmentCount = rows.filter((row) => this.hasValues(row.enrichment)).length;
    const thesisCount = this.thesisResults().length;
    const snapshotLoaded =
      this.publishedRowsStatus() === 'AVAILABLE' || this.publishedRowsStatus() === 'PARTIAL';
    const rowTotal = snapshotLoaded ? rows.length : selectedCount;
    const stageStatus = (count: number, total: number): ExploreStage['status'] => {
      if (!snapshotLoaded) {
        return this.snapshotLoading() ? 'loading' : total === 0 ? 'idle' : 'unavailable';
      }
      if (total === 0 || count === 0) {
        return total === 0 ? 'idle' : 'partial';
      }
      return count === total ? 'ready' : 'partial';
    };
    const catalogStatus = this.catalog()?.status;
    return [
      {
        name: 'Universe',
        count: selectedCount,
        total: selectedCount,
        status:
          catalogStatus === 'AVAILABLE' || catalogStatus === 'PARTIAL'
            ? selectedCount > 0
              ? 'ready'
              : 'idle'
            : this.snapshotLoading()
              ? 'loading'
              : 'unavailable',
        detail: `${selectedCount} selected from published listings`,
      },
      {
        name: 'Live Pulse',
        count: quoteCount,
        total: rowTotal,
        status: stageStatus(quoteCount, rowTotal),
        detail: `${quoteCount} of ${rowTotal} rows have published quote data`,
      },
      {
        name: 'Technical Screen',
        count: passedCount,
        total: rowTotal,
        status: stageStatus(passedCount, rowTotal),
        detail: `${passedCount} passed JEV with technical features`,
      },
      {
        name: 'Enrichment',
        count: enrichmentCount,
        total: passedCount,
        status: stageStatus(enrichmentCount, passedCount),
        detail: `${enrichmentCount} of ${passedCount} passed rows have enrichment`,
      },
      {
        name: 'AI Thesis',
        count: thesisCount,
        total: this.eligibleRows().length,
        status: this.thesisLoading()
          ? 'loading'
          : this.thesisError() !== null
            ? 'partial'
            : thesisCount > 0
              ? thesisCount === this.eligibleRows().length
                ? 'ready'
                : 'partial'
              : this.eligibleRows().length > 0
                ? 'idle'
                : 'unavailable',
        detail:
          thesisCount > 0
            ? `${thesisCount} AI thesis result(s)`
            : `${this.eligibleRows().length} candidates eligible; run explicitly`,
      },
    ];
  }

  private portfolioListings(
    listings: PublishedEquityScannerListing[],
    holdings: Holding[],
  ): PublishedEquityScannerListing[] {
    const equityHoldings = holdings.filter(
      (holding) =>
        !holding.assetType || holding.assetType === 'Equity' || holding.assetType === 'Trading',
    );
    return listings.filter((listing) =>
      equityHoldings.some((holding) => {
        const holdingKey = this.normalizeInstrumentKey(
          holding.instrumentKey ?? holding.enrichment?.instrumentKey,
        );
        const listingKey = this.normalizeInstrumentKey(listing.instrumentKey);
        if (holdingKey) {
          return holdingKey === listingKey;
        }
        const symbolMatches =
          this.normalizeTicker(holding.symbol) === this.normalizeTicker(listing.ticker);
        return (
          symbolMatches &&
          (!holding.exchange || holding.exchange.toUpperCase() === listing.exchange.toUpperCase())
        );
      }),
    );
  }

  private matchesQuickFilter(row: PublishedEquityScannerRow): boolean {
    const passed = row.stage2Passed === true && row.recommendation !== 'REJECTED';
    switch (this.quickFilter()) {
      case 'passed':
        return passed;
      case 'ready-ai':
        return passed && ['STRONG BUY', 'BUY'].includes(row.recommendation);
      case 'volume':
        return passed && row.relativeVolume !== null && row.relativeVolume >= 1.5;
      case 'compounders':
        return (
          passed &&
          ['3Y+', '3–12M • 3Y+'].includes(row.horizon) &&
          row.piotroskiF !== null &&
          row.piotroskiF >= 7
        );
    }
    return false;
  }

  private hasTechnicalFeatures(row: PublishedEquityScannerRow): boolean {
    return this.hasValues(row.features) || this.hasValues(row.decision['features']);
  }

  private hasValues(value: unknown): boolean {
    return (
      typeof value === 'object' &&
      value !== null &&
      !Array.isArray(value) &&
      Object.keys(value).length > 0
    );
  }

  private csvCell(value: unknown): string {
    const text = value === null || value === undefined ? '' : String(value);
    return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
  }

  private text(value: unknown): string {
    return typeof value === 'string' ? value : '';
  }

  private toScannerResult(row: PublishedEquityScannerRow): ScannerResult {
    return {
      ticker: row.ticker,
      instrumentKey: row.instrumentKey,
      recommendation: row.recommendation,
      price: row.price,
      rsi14: row.rsi14,
      averageVolume20: this.numberFrom(row.features, 'average_volume_20'),
      relativeVolume: row.relativeVolume,
      atrPct: this.numberFrom(row.features, 'atr_percentile'),
      sma50: this.numberFrom(row.features, 'sma_50'),
      positiveSignals: row.positiveChecks,
      signalScore: row.signalScore,
      passesFilters: row.stage2Passed === true,
    };
  }

  private toScannerResultForThesis(result: EquityThesisBatchResult): ScannerResult {
    const row = this.rowForResult(result);
    if (!row) {
      throw new Error(`Published scanner row for ${result.thesis.symbol} is unavailable.`);
    }
    return {
      ...this.toScannerResult(row),
      recommendation: result.thesis.stance,
      equityThesis: result.thesis,
    };
  }

  private numberFrom(values: Record<string, unknown>, key: string): number | null {
    const value = values[key];
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
  }

  private normalizeInstrumentKey(value: string | null | undefined): string {
    return value?.trim().toUpperCase().replace(/:/g, '|') ?? '';
  }

  private normalizeTicker(ticker: string): string {
    return ticker
      .trim()
      .toUpperCase()
      .replace(/\.(NS|BO)$/i, '')
      .replace(/-EQ$/i, '');
  }

  private async loadAiConfiguration(): Promise<void> {
    try {
      const preferences = await this.settingsStorage.getPreferences();
      const profiles = preferences.aiProviderProfiles ?? [];
      const profile =
        profiles.find(
          (candidate) =>
            candidate.id === preferences.activeAiProviderProfileId &&
            candidate.providerId === 'GEMINI',
        ) ?? null;
      this.aiProfile.set(profile);
      if (!profile) {
        this.aiCredentialReady.set(false);
        return;
      }
      const status = await firstValueFrom(
        this.intelligenceApi.credentialStatus(profile.id, profile.providerId),
      );
      this.aiCredentialReady.set(status.configured);
    } catch (error: unknown) {
      this.aiCredentialReady.set(false);
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not verify the saved Gemini credential.',
      );
    }
  }
}
