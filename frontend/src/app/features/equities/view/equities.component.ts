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
import { Store } from '@ngrx/store';
import { firstValueFrom } from 'rxjs';
import {
  ExploreQuickFilter,
  ExploreUniverse,
  EquityThesisBatchResult,
  JevNumericSettingKey,
  JevRuleEnabledKey,
  JevRuleValueKey,
  PublishedEquityScannerListing,
  PublishedEquityScannerRow,
  ScannerResult,
} from '../model/equity-scanner.models';
import {
  clearPublishedRows,
  loadPublishedCatalog,
  loadPublishedRows,
  runEquityThesisBatch,
  updateJevSettings,
} from '../store/equity-scanner.actions';
import {
  selectEquityThesisError,
  selectEquityThesisFailures,
  selectEquityThesisLoading,
  selectEquityThesisResults,
  selectJevSettings,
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
  timestamp: string | null;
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
  panels: ScannerDetailPanel[];
}

interface ScannerDetailPanel {
  label: string;
  summary?: string;
  summaryTone?: GghpDataTableTone;
  fields: ScannerDetailField[];
}

interface ScannerDetailField {
  key: string;
  label: string;
  value: string;
  tone?: GghpDataTableTone;
  help?: string;
  title?: string;
}

interface Stage4ShortlistRow {
  instrumentKey: string;
  ticker: string;
  horizon: string;
  confidenceScore: number;
  confidenceTier: 'HIGH' | 'MEDIUM' | 'LOW';
  stance: EquityThesisBatchResult['thesis']['stance'];
  entryPrice: number;
  stopLoss: number | null;
  targetPrice: number | null;
  summary: string;
  result: EquityThesisBatchResult;
  sourceRow: PublishedEquityScannerRow;
}

interface JevRuleControl {
  key: JevRuleValueKey;
  enabledKey: JevRuleEnabledKey;
  label: string;
  help: string;
  step: number;
  integer: boolean;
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
const JEV_SCREENING_LABELS: Readonly<Record<JevRuleValueKey, string>> = {
  minLastPrice: 'Minimum price',
  maxSpreadPct: 'Maximum bid/ask spread',
  minDailyVolume: 'Minimum daily volume',
  minAdxTrend: 'Minimum ADX',
  maxChoppinessIndex: 'Maximum choppiness',
  minPiotroskiScore: 'Minimum Piotroski score',
  minAltmanZScore: 'Minimum Altman Z-score',
  maxPromoterPledgePct: 'Maximum promoter pledge',
};
const SCANNER_RECORDS: readonly (readonly [ScannerRecordKey, string])[] = [
  ['instrument', 'Instrument'],
  ['quote', 'Quote'],
  ['features', 'Features'],
  ['fundamentals', 'Fundamentals'],
  ['decision', 'Decision'],
  ['enrichment', 'Enrichment'],
  ['macro', 'Macro'],
] as const;

const TECHNICAL_DETAIL_FIELDS = [
  ['sma_20', 'SMA 20', 'Current price above average is a positive short-term trend.'],
  ['sma_50', 'SMA 50', 'Current price above average is a positive medium-term trend.'],
  ['sma_200', 'SMA 200', 'Current price above average is a positive long-term trend.'],
  ['ema_21', 'EMA 21', 'Current price above average is a positive recent trend.'],
  ['macd_line', 'MACD line', 'MACD above its signal line indicates positive momentum.'],
  ['macd_signal', 'MACD signal', 'A positive signal-line value supports upward momentum.'],
  ['macd_hist', 'MACD histogram', 'A positive histogram means MACD is above its signal.'],
  ['rsi_14', 'RSI 14', '50–70 is constructive; above 70 or below 40 is weak or extended.'],
  ['bb_upper', 'Bollinger upper', 'Upper 20-day band; context only, not a directional pass.'],
  [
    'bb_lower',
    'Bollinger lower',
    'Price above the lower band indicates it is not below the lower range.',
  ],
  ['bb_width_pct', 'Bollinger width %', 'Band width describes volatility; it is not directional.'],
  ['atr_14', 'ATR 14', 'Average daily price range; risk context, not directional.'],
  ['atr_percentile', 'ATR percentile', 'Relative volatility rank; risk context, not directional.'],
  [
    'squeeze_alert',
    'Bollinger/Keltner squeeze',
    'A squeeze flags volatility compression, not direction.',
  ],
  ['adx_14', 'ADX 14', 'ADX at or above the configured trend threshold indicates trend strength.'],
  [
    'choppiness_14',
    'Choppiness 14',
    'A lower value indicates a more directional rather than choppy regime.',
  ],
  ['mfi_14', 'MFI 14', 'MFI at or above 50 indicates positive volume-weighted momentum.'],
  ['vpt', 'Volume-price trend', 'Positive cumulative volume-price trend is treated as supportive.'],
  [
    'rvol_20',
    'Relative volume 20',
    'At or above 1.0 means volume is at or above its 20-day average.',
  ],
  ['stoch_k', 'Stochastic %K', '20–80 is treated as a constructive, non-extreme range.'],
  ['roc_10', 'Rate of change 10', 'Positive 10-session rate of change indicates upward momentum.'],
  [
    'dist_52w_high_pct',
    'Distance from 52-week high %',
    'Within 10% of the 52-week high indicates relative strength.',
  ],
] as const;

@Component({
  selector: 'app-equities',
  standalone: true,
  imports: [
    MatCardModule,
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
  private lastRowsScope = '';
  private lastRowsSettingsKey = '';
  private lastEnrichmentLookupKey = '';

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
  readonly jevSettings = this.store.selectSignal(selectJevSettings);
  readonly jevRuleControls: readonly JevRuleControl[] = [
    {
      key: 'minLastPrice',
      enabledKey: 'enableMinLastPrice',
      label: 'Min price (₹)',
      help: 'Reject stocks priced below this value.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxSpreadPct',
      enabledKey: 'enableMaxSpreadPct',
      label: 'Max spread (%)',
      help: 'Reject stocks whose bid/ask spread exceeds this percentage.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'minDailyVolume',
      enabledKey: 'enableMinDailyVolume',
      label: 'Min daily volume',
      help: 'Reject stocks with lower daily trading volume.',
      step: 1,
      integer: true,
    },
    {
      key: 'minAdxTrend',
      enabledKey: 'enableMinAdxTrend',
      label: 'Min ADX trend',
      help: 'Require at least this ADX value for trend strength.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxChoppinessIndex',
      enabledKey: 'enableMaxChoppinessIndex',
      label: 'Max choppiness',
      help: 'Reject stocks with a choppiness index above this value.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'minPiotroskiScore',
      enabledKey: 'enableMinPiotroskiScore',
      label: 'Min Piotroski score',
      help: 'Require this minimum Piotroski F-score (0–9).',
      step: 1,
      integer: true,
    },
    {
      key: 'minAltmanZScore',
      enabledKey: 'enableMinAltmanZScore',
      label: 'Min Altman Z-score',
      help: 'Require this minimum Altman Z-score.',
      step: 0.1,
      integer: false,
    },
    {
      key: 'maxPromoterPledgePct',
      enabledKey: 'enableMaxPromoterPledgePct',
      label: 'Max pledge (%)',
      help: 'Reject stocks with promoter pledge above this percentage.',
      step: 0.1,
      integer: false,
    },
  ];
  readonly jevInputErrors = signal<Partial<Record<JevNumericSettingKey, string>>>({});
  readonly jevSettingsDisabled = computed(() => this.thesisLoading());
  private readonly jevDraftValues = signal<Partial<Record<JevNumericSettingKey, string>>>({});
  readonly thesisByInstrumentKey = computed(
    () =>
      new Map(
        this.thesisResults().map((result) => [
          this.normalizeInstrumentKey(result.instrumentKey),
          result,
        ]),
      ),
  );
  readonly workspaceMessage = signal<string | null>(null);
  readonly workspaceError = signal<string | null>(null);
  readonly searchText = signal('');
  readonly universe = signal<ExploreUniverse>('select');
  readonly selectedInstrumentKeys = signal<string[]>([]);
  readonly selectedRowKeys = signal<string[]>([]);
  readonly expandedRowKeys = signal<ReadonlySet<string>>(new Set());
  readonly stage4SelectedKeys = signal<ReadonlySet<string>>(new Set());
  readonly stage4ExpandedKeys = signal<ReadonlySet<string>>(new Set());
  readonly selectedPipelineStage = signal<'Enrichment' | null>(null);
  readonly quickFilter = signal<ExploreQuickFilter>('passed');
  readonly aiProfile = signal<AiProviderProfilePreference | null>(null);
  readonly aiCredentialReady = signal<boolean | null>(null);

  private readonly scannerRowDetails =
    viewChild<TemplateRef<GghpDataTableDetailContext<PublishedEquityScannerRow>>>(
      'scannerRowDetails',
    );

  private readonly stage4RowDetails =
    viewChild<TemplateRef<GghpDataTableDetailContext<Stage4ShortlistRow>>>('stage4RowDetails');
  private readonly scannerTable =
    viewChild<GghpDataTableComponent<PublishedEquityScannerRow>>('scannerResultsTable');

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
    this.publishedRows().filter((row) => this.isStage4Eligible(row)),
  );
  readonly activeFilteredEligibleRows = computed(() => {
    const table = this.scannerTable();
    const rows =
      this.selectedPipelineStage() === 'Enrichment'
        ? this.quickFilteredRows()
        : table?.inputsReady()
          ? table.filteredRows()
          : this.quickFilteredRows();
    return rows.filter((row) => this.isStage4Eligible(row));
  });
  readonly quickFilteredRows = computed(() =>
    this.publishedRows().filter((row) => this.matchesQuickFilter(row)),
  );
  readonly enrichmentRows = computed(() =>
    this.quickFilteredRows().filter(
      (row) => this.isStage4Eligible(row) && this.hasStage3Enrichment(row),
    ),
  );
  readonly scannerRows = computed(() =>
    this.selectedPipelineStage() === 'Enrichment'
      ? this.enrichmentRows()
      : this.quickFilteredRows(),
  );
  readonly stage3CacheLookupUnavailable = computed(() =>
    this.eligibleRows().some(
      (row) =>
        this.isStage4Eligible(row) && row.enrichment['cache_lookup_status'] === 'UNAVAILABLE',
    ),
  );
  readonly stage3LookupCounts = computed(() => {
    const rows = this.eligibleRows();
    const counts = {
      eligible: rows.length,
      retrieved: 0,
      missing: 0,
      unavailable: 0,
      loading: 0,
    };
    if (this.selectedPipelineStage() === 'Enrichment' && this.snapshotLoading()) {
      counts.loading = counts.eligible;
      return counts;
    }

    const lookupUnavailable =
      this.snapshotError() !== null ||
      ['UNAVAILABLE', 'NO_SNAPSHOT'].includes(this.publishedRowsStatus() ?? '');
    for (const row of rows) {
      const status = row.enrichment['cache_lookup_status'];
      if (
        status === 'FOUND' ||
        status === 'STALE' ||
        (status === undefined && this.hasStage3Enrichment(row))
      ) {
        counts.retrieved += 1;
      } else if (status === 'MISSING' && !lookupUnavailable) {
        counts.missing += 1;
      } else {
        counts.unavailable += 1;
      }
    }
    return counts;
  });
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
      id: 'add-to-cart',
      label: 'Add to cart',
      placement: 'toolbar',
      variant: 'primary',
    },
    {
      id: 'stage-four-filtered',
      label: this.thesisLoading() ? 'Researching…' : 'AI Thesis',
      placement: 'toolbar',
      variant: 'primary',
      disabled: (context) =>
        this.thesisLoading() ||
        !this.aiCredentialReady() ||
        !context.filteredRows.some((row) => this.isStage4Eligible(row)),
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
      label: 'Download CSV',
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
  readonly stage4ShortlistRows = computed(() => {
    const results = this.thesisResults();
    if (results.length === 0) {
      return [];
    }
    const sourceRows = new Map<string, PublishedEquityScannerRow>();
    for (const row of this.activeFilteredEligibleRows()) {
      sourceRows.set(this.normalizeInstrumentKey(row.instrumentKey), row);
    }
    return results
      .flatMap((result) => {
        const instrumentKey = this.normalizeInstrumentKey(result.instrumentKey);
        const sourceRow = sourceRows.get(instrumentKey);
        const confidenceScore = result.thesis.confidence_score;
        if (!sourceRow || !Number.isFinite(confidenceScore)) {
          return [];
        }
        return [
          {
            instrumentKey,
            ticker: sourceRow.ticker || result.thesis.symbol,
            horizon: result.thesis.time_horizon,
            confidenceScore,
            confidenceTier: this.confidenceTier(confidenceScore),
            stance: result.thesis.stance,
            entryPrice: result.thesis.entry_price,
            stopLoss: result.thesis.stop_loss,
            targetPrice: result.thesis.target_price,
            summary: result.thesis.executive_thesis,
            result,
            sourceRow,
          },
        ];
      })
      .sort(
        (left, right) =>
          right.confidenceScore - left.confidenceScore ||
          this.compareTicker(left.ticker, right.ticker),
      );
  });
  readonly rankedThesisResults = computed(() =>
    this.stage4ShortlistRows().map((row) => row.result),
  );
  readonly highConfidenceBuyResults = computed(() =>
    this.stage4ShortlistRows()
      .filter((row) => this.isHighConfidenceBuy(row))
      .map((row) => row.result),
  );
  readonly stage4TableColumns = computed(() => this.buildStage4TableColumns());
  readonly stage4DefaultSort: GghpDataTableSort = {
    key: 'confidence',
    direction: 'desc',
  };
  readonly stage4RowIdentity = (row: Stage4ShortlistRow): string => row.instrumentKey;
  readonly stage4SelectionConfig = computed<GghpDataTableSelection<Stage4ShortlistRow>>(() => ({
    selectedKeys: this.stage4SelectedKeys(),
    selectAllLabel: 'Select all filtered AI recommendations',
    rowLabel: (row) => row.ticker,
  }));
  readonly stage4ExpandableConfig = computed<GghpDataTableExpandable<Stage4ShortlistRow> | null>(
    () => {
      const template = this.stage4RowDetails();
      return template
        ? {
            template,
            expandedKeys: this.stage4ExpandedKeys(),
            rowLabel: (row) => row.ticker,
          }
        : null;
    },
  );
  readonly stage4ToolbarActions = computed<readonly GghpDataTableAction<Stage4ShortlistRow>[]>(
    () => [
      {
        id: 'add-selected-picks',
        label: 'Add Selected Picks to Cart',
        placement: 'toolbar',
        variant: 'primary',
        disabled: (context) => this.stage4RowsInContext(context, true).length === 0,
      },
      {
        id: 'add-high-confidence-picks',
        label: `Add High-Confidence Picks to Cart (${this.highConfidenceBuyResults().length})`,
        placement: 'toolbar',
        disabled: (context) => !context.filteredRows.some((row) => this.isHighConfidenceBuy(row)),
      },
    ],
  );
  readonly stage4SelectionSummary = computed(
    () =>
      `${this.stage4ShortlistRows().filter((row) => this.stage4SelectedKeys().has(row.instrumentKey)).length} selected`,
  );

  constructor() {
    effect(() => {
      const catalog = this.catalog();
      const keys = this.activeInstrumentKeys();
      const settings = this.jevSettings();
      if (!catalog || !['AVAILABLE', 'PARTIAL'].includes(catalog.status)) {
        return;
      }
      const scopeKey = `${catalog.batchId ?? ''}:${keys.join(',')}`;
      const settingsKey = JSON.stringify(settings);
      const requestKey = `${scopeKey}:${settingsKey}`;
      if (requestKey === this.lastRowsRequest) {
        return;
      }
      const scopeChanged = scopeKey !== this.lastRowsScope;
      const settingsOnlyChanged =
        !scopeChanged &&
        this.lastRowsSettingsKey !== '' &&
        settingsKey !== this.lastRowsSettingsKey;
      if (scopeChanged) {
        if (this.lastRowsScope || this.publishedRows().length > 0) {
          this.store.dispatch(clearPublishedRows());
        }
        this.lastRowsScope = scopeKey;
        this.selectedRowKeys.set([]);
      } else if (!settingsOnlyChanged) {
        this.selectedRowKeys.set([]);
      }
      this.lastRowsRequest = requestKey;
      this.lastRowsSettingsKey = settingsKey;
      if (keys.length > 0) {
        this.store.dispatch(loadPublishedRows({ instrumentKeys: keys, jevSettings: settings }));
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
    this.lastEnrichmentLookupKey = '';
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
      this.selectedPipelineStage.set(null);
      this.searchText.set('');
      this.selectedInstrumentKeys.set([]);
      this.selectedRowKeys.set([]);
    }
  }

  selectEnrichmentStage(): void {
    if (this.selectedPipelineStage() === 'Enrichment') {
      this.selectedPipelineStage.set(null);
      return;
    }

    this.selectedPipelineStage.set('Enrichment');
    const instrumentKeys = this.activeInstrumentKeys();
    const settings = this.jevSettings();
    const lookupCanRetry =
      this.snapshotError() !== null ||
      ['UNAVAILABLE', 'NO_SNAPSHOT'].includes(this.publishedRowsStatus() ?? '') ||
      this.stage3CacheLookupUnavailable();
    if (
      instrumentKeys.length === 0 ||
      (this.publishedRows().length > 0 &&
        this.eligibleRows().length === 0 &&
        !lookupCanRetry)
    ) {
      return;
    }
    const lookupKey = JSON.stringify([
      this.catalog()?.batchId,
      instrumentKeys,
      settings,
    ]);
    if (this.snapshotLoading()) {
      this.lastEnrichmentLookupKey = lookupKey;
      return;
    }
    if (this.lastEnrichmentLookupKey === lookupKey && !lookupCanRetry) {
      return;
    }
    this.lastEnrichmentLookupKey = lookupKey;
    this.store.dispatch(loadPublishedRows({ instrumentKeys, jevSettings: settings }));
  }

  stage3EmptyMessage(): string {
    if (this.snapshotLoading()) {
      return 'Loading published Stage 3 data...';
    }
    if (this.snapshotError()) {
      return 'Published Stage 3 data could not be loaded.';
    }
    if (this.publishedRowsStatus() === 'UNAVAILABLE' || this.publishedRowsStatus() === 'NO_SNAPSHOT') {
      return this.publishedRowsMessage() || 'Published Stage 3 data is unavailable.';
    }
    if (this.publishedRows().length === 0) {
      return 'No published scanner rows are available for this universe.';
    }
    if (this.activeFilteredEligibleRows().length === 0) {
      return 'No Stage 2 eligible rows match the active quick filter.';
    }
    if (this.stage3CacheLookupUnavailable()) {
      return 'Stage 3 cache lookup is unavailable; cached records cannot be confirmed. No enrichment run was started.';
    }
    return 'No published Stage 3 enrichment records are available. No enrichment run was started.';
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

  jevRuleEnabled(control: JevRuleControl): boolean {
    return this.jevSettings()[control.enabledKey];
  }

  jevRuleValue(control: JevRuleControl): string {
    return this.jevDraftValues()[control.key] ?? String(this.jevSettings()[control.key]);
  }

  jevHistoryValue(): string {
    return this.jevDraftValues().minHistoryBars ?? String(this.jevSettings().minHistoryBars);
  }

  onJevRuleToggle(control: JevRuleControl, event: Event): void {
    const enabled = (event.target as HTMLInputElement).checked;
    const settings = { ...this.jevSettings() };
    settings[control.enabledKey] = enabled;
    this.store.dispatch(updateJevSettings({ settings }));
  }

  onJevSettingsTrigger(event: MouseEvent): void {
    if (this.jevSettingsDisabled()) {
      event.preventDefault();
    }
  }

  closeJevSettings(popover: HTMLDetailsElement): void {
    popover.open = false;
  }

  onJevValueInput(key: JevNumericSettingKey, event: Event): void {
    const value = (event.target as HTMLInputElement).value;
    this.jevDraftValues.update((draft) => ({ ...draft, [key]: value }));
    this.jevInputErrors.update((errors) => {
      const { [key]: _removed, ...remaining } = errors;
      return remaining;
    });
  }

  onJevValueChange(
    key: JevNumericSettingKey,
    event: Event,
    integer = key === 'minDailyVolume' || key === 'minPiotroskiScore' || key === 'minHistoryBars',
  ): void {
    const input = event.target as HTMLInputElement;
    const value = input.valueAsNumber;
    const minimum = key === 'minHistoryBars' ? 50 : 0;
    const error = !input.value.trim() || !Number.isFinite(value)
      ? 'Enter a valid number.'
      : value < minimum
        ? `Value must be at least ${minimum}.`
        : integer && !Number.isInteger(value)
          ? 'Enter a whole number.'
          : null;
    if (error) {
      this.jevInputErrors.update((errors) => ({ ...errors, [key]: error }));
      return;
    }

    this.jevDraftValues.update((draft) => {
      const { [key]: _removed, ...remaining } = draft;
      return remaining;
    });
    this.jevInputErrors.update((errors) => {
      const { [key]: _removed, ...remaining } = errors;
      return remaining;
    });
    const settings = { ...this.jevSettings() };
    settings[key] = value;
    this.store.dispatch(updateJevSettings({ settings }));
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

  updateStage4Selection(keys: ReadonlySet<string>): void {
    this.stage4SelectedKeys.set(keys);
  }

  updateStage4ExpandedRows(keys: ReadonlySet<string>): void {
    this.stage4ExpandedKeys.set(keys);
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
      case 'stage-four-filtered':
        this.runStageFourForRows(event.filteredRows);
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

  handleStage4TableAction(event: GghpDataTableActionEvent<Stage4ShortlistRow>): void {
    switch (event.actionId) {
      case 'add-selected-picks':
        void this.addShortlistRowsToCart(this.stage4RowsInContext(event, true), false);
        break;
      case 'add-high-confidence-picks':
        void this.addShortlistRowsToCart(
          event.filteredRows.filter((row) => this.isHighConfidenceBuy(row)),
          true,
        );
        break;
    }
  }

  private selectedRowsInContext(
    context: GghpDataTableActionContext<PublishedEquityScannerRow>,
  ): PublishedEquityScannerRow[] {
    const filteredKeys = new Set(context.filteredRows.map((row) => row.instrumentKey));
    return context.selectedRows.filter((row) => filteredKeys.has(row.instrumentKey));
  }

  private stage4RowsInContext(
    context: GghpDataTableActionContext<Stage4ShortlistRow>,
    selectedOnly: boolean,
  ): Stage4ShortlistRow[] {
    const filteredKeys = new Set(context.filteredRows.map((row) => row.instrumentKey));
    const candidates = selectedOnly ? context.selectedRows : context.filteredRows;
    return candidates.filter((row) => filteredKeys.has(row.instrumentKey));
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

  private buildStage4TableColumns(): GghpDataTableColumn<Stage4ShortlistRow>[] {
    const rows = this.stage4ShortlistRows();
    const horizons = this.filterOptions(rows.map((row) => row.horizon));
    const stances = this.filterOptions(rows.map((row) => row.stance));
    return [
      {
        key: 'ticker',
        label: 'TICKER',
        kind: 'text',
        value: (row) => row.ticker,
        sortValue: (row) => row.ticker.toLowerCase(),
        minWidth: '9rem',
        filter: { type: 'text', value: (row) => row.ticker, placeholder: 'Search ticker' },
      },
      {
        key: 'horizon',
        label: 'HORIZON',
        kind: 'text',
        value: (row) => row.horizon,
        minWidth: '9rem',
        filter: { type: 'select', value: (row) => row.horizon, options: horizons },
      },
      {
        key: 'confidence',
        label: 'CONFIDENCE',
        kind: 'badge',
        value: (row) => row.confidenceScore,
        formatter: (_value, row) =>
          `${row.confidenceTier} · ${this.confidencePercent(row.confidenceScore)}`,
        sortValue: (row) => row.confidenceScore,
        compare: (left, right) =>
          left.confidenceScore - right.confidenceScore ||
          this.compareTicker(right.ticker, left.ticker),
        defaultSortDirection: 'desc',
        minWidth: '9rem',
        tone: (row) =>
          row.confidenceTier === 'HIGH'
            ? 'positive'
            : row.confidenceTier === 'MEDIUM'
              ? 'warning'
              : 'negative',
        filter: {
          type: 'number',
          value: (row) => row.confidenceScore * 100,
          operators: ['range'],
          placeholder: 'Percent',
        },
      },
      {
        key: 'stance',
        label: 'SIGNAL',
        kind: 'action',
        value: (row) => row.stance,
        dataAttribute: 'action',
        minWidth: '8rem',
        tone: (row) =>
          ['STRONG_BUY', 'BUY'].includes(row.stance)
            ? 'positive'
            : row.stance === 'SELL'
              ? 'negative'
              : row.stance === 'AVOID'
                ? 'warning'
                : 'neutral',
        filter: { type: 'select', value: (row) => row.stance, options: stances },
      },
      {
        key: 'entry',
        label: 'ENTRY',
        kind: 'currency',
        value: (row) => row.entryPrice,
        formatter: (_value, row) => this.price(row.entryPrice),
        sortValue: (row) => row.entryPrice,
        filter: { type: 'number', value: (row) => row.entryPrice, operators: ['range'] },
      },
      {
        key: 'stop',
        label: 'STOP',
        kind: 'currency',
        value: (row) => row.stopLoss,
        formatter: (_value, row) => this.price(row.stopLoss),
        sortValue: (row) => row.stopLoss,
        nullsLast: true,
        filter: { type: 'number', value: (row) => row.stopLoss, operators: ['range'] },
      },
      {
        key: 'target',
        label: 'TARGET',
        kind: 'currency',
        value: (row) => row.targetPrice,
        formatter: (_value, row) => this.price(row.targetPrice),
        sortValue: (row) => row.targetPrice,
        nullsLast: true,
        filter: { type: 'number', value: (row) => row.targetPrice, operators: ['range'] },
      },
      {
        key: 'thesis',
        label: 'THESIS',
        kind: 'text',
        value: (row) => row.summary,
        minWidth: '18rem',
        filter: { type: 'text', value: (row) => row.summary, placeholder: 'Search thesis' },
      },
    ];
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

  private runStageFourForRows(rows: readonly PublishedEquityScannerRow[]): void {
    const profile = this.aiProfile();
    const keys = [
      ...new Set(
        rows
          .filter((row) => this.isStage4Eligible(row))
          .map((row) => this.normalizeInstrumentKey(row.instrumentKey)),
      ),
    ];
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

  private hasStage3Enrichment(row: PublishedEquityScannerRow): boolean {
    return this.hasValues(row.enrichment) && this.hasStage3Payload(row.enrichment);
  }

  private stage3CacheStatus(enrichment: Record<string, unknown>): string {
    if (enrichment['cache_source'] === 'TURSO_CACHE') {
      if (enrichment['cache_fresh'] === true) {
        return 'Fresh cached data';
      }
      if (enrichment['cache_fresh'] === false) {
        return 'Stale cached data';
      }
      return 'Cached data; freshness unavailable';
    }
    switch (enrichment['cache_lookup_status']) {
      case 'UNAVAILABLE':
        return 'Cache lookup unavailable';
      case 'MISSING':
        return 'No cached record';
      case 'INVALID_TIMESTAMP':
        return 'Cached timestamp invalid or in the future';
      case 'INVALID_RECORD':
        return 'Cached record is invalid';
    }
    return this.hasStage3Payload(enrichment)
      ? 'Published enrichment; cache status not reported'
      : 'Cache status not reported';
  }

  private stage3EnrichmentFallback(enrichment: Record<string, unknown>): string {
    if (enrichment['cache_source'] === 'TURSO_CACHE') {
      return 'Not present in cached record';
    }
    switch (enrichment['cache_lookup_status']) {
      case 'UNAVAILABLE':
        return 'Cache lookup unavailable';
      case 'MISSING':
        return 'Not enriched in DB yet.';
      case 'INVALID_TIMESTAMP':
        return 'Cached timestamp invalid or in the future';
      case 'INVALID_RECORD':
        return 'Cached record is invalid';
    }
    return 'Cache status not reported';
  }

  private hasStage3Payload(enrichment: Record<string, unknown>): boolean {
    const metadata = new Set([
      'cache_fresh',
      'cache_lookup_status',
      'cache_source',
      'fetched_at',
    ]);
    return Object.keys(enrichment).some((key) => !metadata.has(key));
  }

  async addHighConfidenceToCart(): Promise<void> {
    await this.addShortlistRowsToCart(
      this.stage4ShortlistRows().filter((row) => this.isHighConfidenceBuy(row)),
      true,
    );
  }

  private async addShortlistRowsToCart(
    recommendations: readonly Stage4ShortlistRow[],
    highConfidenceOnly: boolean,
  ): Promise<void> {
    this.workspaceError.set(null);
    this.workspaceMessage.set(null);
    try {
      if (recommendations.length === 0) {
        this.workspaceError.set(
          highConfidenceOnly
            ? 'No HIGH-confidence BUY recommendations are available to add.'
            : 'Select one or more AI recommendations before adding to Cart.',
        );
        return;
      }
      const response = await this.researchWorkspace.addScannerRows(
        recommendations.map((row) => this.toScannerResultForThesis(row.result)),
        recommendations.map((row) => row.sourceRow),
      );
      this.workspaceMessage.set(
        highConfidenceOnly
          ? `${response.result.added} high-confidence recommendation(s) added; ${response.result.skipped} already in Cart.`
          : `${response.result.added} selected pick(s) added; ${response.result.skipped} already in Cart.`,
      );
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not add Stage 4 recommendations to Cart.',
      );
    }
  }

  rowForResult(result: EquityThesisBatchResult): PublishedEquityScannerRow | undefined {
    const key = this.normalizeInstrumentKey(result.instrumentKey);
    return this.publishedRows().find(
      (row) => this.normalizeInstrumentKey(row.instrumentKey) === key,
    );
  }

  confidenceTier(score: number): 'HIGH' | 'MEDIUM' | 'LOW' {
    if (score >= 0.8) {
      return 'HIGH';
    }
    return score >= 0.55 ? 'MEDIUM' : 'LOW';
  }

  private confidencePercent(score: number): string {
    const percent = score * 100;
    const lower = Math.floor(percent);
    const fraction = percent - lower;
    const rounded = fraction === 0.5 ? (lower % 2 === 0 ? lower : lower + 1) : Math.round(percent);
    return `${rounded}%`;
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
    const groups: ScannerDetailGroup[] = [];
    const instrument = row.instrument;
    const quote = row.quote;
    const features = this.scannerFeatures(row);
    const decision = row.decision;
    const classification = this.record(decision['investment_classification']);
    const enrichment = row.enrichment;
    const derivatives = this.record(enrichment['derivatives']);
    const analyst = this.record(enrichment['news_and_consensus']);
    const analystFields = [
      this.detailField(
        'enrichment.news.status',
        'News/analyst status',
        this.firstValue(analyst, ['status']) ?? this.stage3EnrichmentFallback(enrichment),
      ),
      this.detailField('enrichment.news.sector', 'Sector', analyst['sector']),
      this.detailField('enrichment.news.industry', 'Industry', analyst['industry']),
      this.detailField(
        'enrichment.news.recommendation',
        'Recommendation',
        analyst['recommendation_key'],
      ),
      this.detailField('enrichment.news.analyst_count', 'Analyst count', analyst['analyst_count']),
      this.detailField(
        'enrichment.news.target_mean',
        'Average analyst target',
        analyst['target_mean_price'],
      ),
      this.detailField(
        'enrichment.news.target_low',
        'Low analyst target',
        analyst['target_low_price'],
      ),
      this.detailField(
        'enrichment.news.target_high',
        'High analyst target',
        analyst['target_high_price'],
      ),
      this.detailField('enrichment.news.summary', 'Business overview', analyst['business_summary']),
      this.detailField(
        'enrichment.cache.status',
        'Stage 3 cache',
        this.stage3CacheStatus(enrichment),
      ),
      this.detailField(
        'enrichment.cache.fetched_at',
        'Cache fetched at',
        enrichment['fetched_at'],
      ),
    ];
    const company = this.firstValue(instrument, ['name', 'company_name']) ?? row.ticker;
    const segment = this.text(instrument['segment']).toUpperCase();
    const exchange =
      this.text(instrument['exchange']) || row.exchange || (segment === 'BSE_EQ' ? 'BSE' : 'NSE');

    this.addDetailGroup(groups, 'Company & ownership', [
      this.detailPanel('Company and listing', [
        this.detailField('instrument.company', 'Company', company),
        this.detailField('instrument.ticker', 'Ticker', row.ticker),
        this.detailField('instrument.exchange', 'Exchange', exchange),
        this.detailField('instrument.isin', 'ISIN', this.firstValue(instrument, ['isin', 'ISIN'])),
        this.detailField('instrument.key', 'Instrument key', row.instrumentKey),
      ]),
    ]);

    const quoteFields = [
      this.detailField('quote.last_price', 'Last traded price', quote['last_price']),
      this.detailField('quote.open', 'Open', quote['open']),
      this.detailField('quote.high', 'Day high', quote['high']),
      this.detailField('quote.low', 'Day low', quote['low']),
      this.detailField('quote.close', 'Previous close', quote['close']),
      this.detailField('quote.volume', 'Traded volume', quote['volume']),
      this.detailField('quote.vwap', 'VWAP', quote['vwap']),
      this.detailField('quote.spread', 'Bid/ask spread %', quote['bid_ask_spread_pct']),
      this.detailField('quote.locked', 'Circuit locked', quote['is_circuit_locked']),
      this.detailField('quote.lower_circuit', 'Lower circuit limit', quote['lower_circuit_limit']),
      this.detailField('quote.upper_circuit', 'Upper circuit limit', quote['upper_circuit_limit']),
      this.detailField('quote.timestamp', 'Quote time', quote['timestamp']),
    ];
    this.addDetailGroup(groups, 'Live market data', [
      this.detailPanel(
        'Live quote',
        quoteFields.some((field) => field !== null)
          ? quoteFields
          : [this.detailField('quote.status', 'Status', 'Quote not available')],
      ),
    ]);

    const technicalSummary =
      row.positiveChecks === null
        ? undefined
        : `${row.positiveChecks} positive of ${TECHNICAL_CHECK_TOTAL} assessed`;
    const technicalSummaryTone =
      row.positiveChecks === null
        ? undefined
        : row.positiveChecks * 2 > TECHNICAL_CHECK_TOTAL
          ? 'positive'
          : row.positiveChecks * 2 < TECHNICAL_CHECK_TOTAL
            ? 'negative'
            : 'neutral';
    const technicalFields = TECHNICAL_DETAIL_FIELDS.map(([key, label, help]) => {
      const value = features[key];
      return this.detailField(
        `features.${key}`,
        label,
        value === null || value === undefined ? 'Unavailable' : value,
        value === null || value === undefined
          ? 'muted'
          : this.technicalDetailTone(key, value, features),
        help,
      );
    });
    this.addDetailGroup(groups, 'Trend & momentum', [
      this.detailPanel(
        'Technical indicators',
        technicalFields,
        technicalSummary,
        technicalSummaryTone,
      ),
    ]);

    const decisionAvailable = Object.keys(decision).length > 0;
    const signalTier =
      this.text(decision['signal_tier']) ||
      (decisionAvailable ? row.recommendation : 'Not available');
    const decisionScore = this.finiteNumber(decision['score']);
    const rejectReasons = this.stringList(decision['reject_reasons']);
    const jevSettings = this.jevSettings();
    const jevRuleFields = this.jevRuleControls.map((control) => {
      const threshold = jevSettings[control.key];
      const enabled = jevSettings[control.enabledKey];
      const formattedThreshold = this.formatJevThreshold(control.key, threshold);
      return this.detailField(
        `jev.${control.key}`,
        JEV_SCREENING_LABELS[control.key],
        `${enabled ? 'On' : 'Off'} · ${formattedThreshold}`,
        'neutral',
        'Configured deterministic gatekeeper threshold.',
      );
    });
    this.addDetailGroup(groups, 'Jev screening', [
      this.detailPanel('Jev screening', [
        this.detailField(
          'decision.signal',
          'Decision',
          decisionAvailable
            ? decisionScore === null
              ? signalTier
              : `${signalTier} · ${decisionScore.toFixed(1)}/100`
            : 'Not available',
          decision['passed'] === true
            ? 'positive'
            : decision['passed'] === false
              ? 'negative'
              : 'neutral',
        ),
        ...jevRuleFields,
        this.detailField(
          'decision.reject_reasons',
          'Rejection reasons',
          rejectReasons.length > 0 ? rejectReasons.join('; ') : 'None',
          rejectReasons.length > 0 ? 'negative' : 'positive',
        ),
      ]),
    ]);

    const marketRegimeWarning = classification['market_regime_warning'] === true;
    const niftyPrice = this.firstValue(classification, ['nifty_price']);
    const niftyDma = this.firstValue(classification, ['nifty_dma_200']);
    const broadMarket = marketRegimeWarning
      ? 'Bear Market Regime: Stagger Entries'
      : niftyPrice !== null &&
          niftyPrice !== undefined &&
          niftyDma !== null &&
          niftyDma !== undefined
        ? 'Above Nifty 50 200-DMA'
        : 'Unavailable';
    const missingMetrics = this.stringList(classification['missing_metrics']);
    const failedShort = this.stringList(classification['failed_short']);
    const failedLong = this.stringList(classification['failed_long']);
    this.addDetailGroup(groups, 'Investment classification', [
      this.detailPanel('Investment classification', [
        this.detailField(
          'classification.investment_tag',
          'Automatic investment tag',
          this.firstValue(classification, ['investment_tag']) ?? 'REJECT',
        ),
        this.detailField(
          'classification.pass_short',
          'Short-term gate (3–12 months)',
          classification['pass_short'],
        ),
        this.detailField(
          'classification.pass_long',
          'Long-term gate (3+ years)',
          classification['pass_long'],
        ),
        this.detailField(
          'classification.market_regime',
          'Broad market regime',
          broadMarket,
          marketRegimeWarning ? 'warning' : 'positive',
        ),
        this.detailField('classification.is_lender', 'Lender rules', classification['is_lender']),
        this.detailField(
          'classification.partial_data_warning',
          'Partial data warning',
          classification['partial_data_warning'],
          classification['partial_data_warning'] === true ? 'warning' : 'positive',
        ),
        this.detailField(
          'classification.missing_metrics',
          'Missing expected metrics',
          missingMetrics.length > 0 ? missingMetrics.join(', ') : 'None',
          missingMetrics.length > 0 ? 'warning' : 'positive',
        ),
        this.detailField(
          'classification.failed_short',
          'Short-term failed rules',
          failedShort.length > 0 ? failedShort.join(', ') : 'None',
          failedShort.length > 0 ? 'negative' : 'positive',
        ),
        this.detailField(
          'classification.failed_long',
          'Long-term failed rules',
          failedLong.length > 0 ? failedLong.join(', ') : 'None',
          failedLong.length > 0 ? 'negative' : 'positive',
        ),
      ]),
    ]);

    const analystPanel = this.detailPanel('Analyst outlook', analystFields);
    const fundamentalFields = this.flattenDetailFields(
      row.fundamentals,
      100,
      this.scannerCurrency(row),
    );
    this.addDetailGroup(groups, 'Fundamentals & outlook', [
      this.detailPanel(
        'Fundamentals',
        fundamentalFields.length > 0
          ? fundamentalFields
          : [this.detailField('fundamentals.status', 'Status', 'No cached fundamentals available')],
      ),
      analystPanel,
    ]);

    const headlines = this.recordList(analyst['recent_headlines']);
    const newsPanels: (ScannerDetailPanel | null)[] = [];
    if (headlines.length > 0) {
      newsPanels.push(
        this.detailPanel(
          'Recent news',
          headlines.flatMap((headline, index) => {
            const title = this.firstValue(headline, ['title']);
            if (title === null || title === undefined) {
              return [];
            }
            return [
              this.detailField(`news.${index}.title`, `Headline ${index + 1}`, title),
              this.detailField(
                `news.${index}.publisher`,
                'Publisher',
                headline['publisher'] ?? 'Unknown publisher',
              ),
              this.detailField(
                `news.${index}.published`,
                'Published',
                headline['published_at'] ?? 'Date unavailable',
              ),
            ];
          }),
        ),
      );
    } else {
      newsPanels.push(
        this.detailPanel('Recent news', [
          this.detailField('news.status', 'Status', 'No recent headlines available', 'muted'),
        ]),
      );
    }
    this.addDetailGroup(groups, 'News & events', newsPanels);

    const macroFields = this.flattenDetailFields(row.macro, 20);
    this.addDetailGroup(groups, 'Market context', [
      this.detailPanel(
        'Market context',
        macroFields.length > 0
          ? macroFields
          : [this.detailField('macro.status', 'Status', 'Macro context not available')],
      ),
    ]);

    const optionFields = [
      this.detailField(
        'enrichment.derivatives.status',
        'Options status',
        this.firstValue(derivatives, ['status']) ??
        (row.isFno === false ? 'NOT_FNO' : this.stage3EnrichmentFallback(enrichment)),
      ),
      this.detailField(
        'enrichment.derivatives.is_fno_eligible',
        'F&O eligible',
        derivatives['is_fno_eligible'],
      ),
      this.detailField('enrichment.derivatives.expiry', 'Expiry', derivatives['expiry']),
      this.detailField('enrichment.derivatives.pcr_oi', 'Open-interest PCR', derivatives['pcr_oi']),
      this.detailField(
        'enrichment.derivatives.pcr_volume',
        'Volume PCR',
        derivatives['pcr_volume'],
      ),
      this.detailField(
        'enrichment.derivatives.max_pain',
        'Max pain strike',
        derivatives['max_pain_strike'],
      ),
      this.detailField(
        'enrichment.derivatives.call_oi',
        'Total call open interest',
        derivatives['total_call_oi'],
      ),
      this.detailField(
        'enrichment.derivatives.put_oi',
        'Total put open interest',
        derivatives['total_put_oi'],
      ),
    ];
    const greeks = this.record(derivatives['atm_greeks']);
    optionFields.push(
      ...Object.entries(greeks).map(([name, value]) =>
        this.detailField(
          `enrichment.derivatives.atm_greeks.${name}`,
          `ATM ${this.friendlyFieldLabel(name)}`,
          value,
        ),
      ),
    );
    this.addDetailGroup(groups, 'Derivatives', [
      this.detailPanel('Derivatives and options', optionFields),
    ]);
    this.addDetailGroup(groups, 'AI research', [
      this.detailPanel('AI thesis', [
        this.detailField(
          'ai.status',
          'Status',
          'Run AI thesis to generate a governed view',
        ),
      ]),
    ]);
    return groups;
  }

  private formatJevThreshold(key: JevRuleValueKey, value: number): string {
    if (!Number.isFinite(value)) {
      return 'Unavailable';
    }
    switch (key) {
      case 'minLastPrice':
        return new Intl.NumberFormat('en-IN', {
          style: 'currency',
          currency: 'INR',
          minimumFractionDigits: 2,
          maximumFractionDigits: 2,
        }).format(value);
      case 'maxSpreadPct':
      case 'maxPromoterPledgePct':
        return `${value.toFixed(2)}%`;
      case 'minDailyVolume':
        return `${new Intl.NumberFormat('en-IN', {
          maximumFractionDigits: 0,
        }).format(value)} shares`;
      case 'minAdxTrend':
      case 'maxChoppinessIndex':
        return value.toFixed(1);
      case 'minPiotroskiScore':
        return new Intl.NumberFormat('en-IN', {
          maximumFractionDigits: 0,
        }).format(value);
      case 'minAltmanZScore':
        return value.toFixed(2);
    }
  }

  scannerDetailHelp(field: ScannerDetailField): string {
    return (
      field.help ??
      `${field.label}: reported information; no directional assessment is implied.`
    );
  }

  scannerGateReason(row: PublishedEquityScannerRow): string {
    const storedReason = row.gateReason.trim();
    if (storedReason && storedReason !== 'Research unavailable') {
      return storedReason;
    }

    const classification = this.record(row.decision['investment_classification']);
    const investmentTag =
      this.text(classification['investment_tag']) ||
      this.text(row.decision['investment_tag']) ||
      (row.horizon === '3–12M • 3Y+' ? 'SHORT + LONG' : row.horizon);
    if (investmentTag.trim().toUpperCase() === 'REJECT') {
      return 'Horizon REJECT';
    }
    if (row.positiveChecks !== null && row.positiveChecks < 8) {
      return `Tech < ${Math.trunc(row.positiveChecks)}/22`;
    }
    if (row.stage2Passed === true) {
      const relativeVolume = row.relativeVolume;
      if (
        row.recommendation === 'BUY' &&
        row.positiveChecks !== null &&
        row.positiveChecks >= 14 &&
        investmentTag.trim().toUpperCase() === 'SHORT + LONG' &&
        (relativeVolume === null || relativeVolume < 1.2)
      ) {
        return relativeVolume === null
          ? 'Low Rel Vol (—)'
          : `Low Rel Vol (${relativeVolume.toFixed(2)}x)`;
      }
      return 'All Gates Passed';
    }
    return storedReason || 'Research unavailable';
  }

  scannerDecisionSummary(row: PublishedEquityScannerRow): string {
    const positiveChecks = row.positiveChecks;
    if (positiveChecks === null) {
      return this.scannerGateReason(row);
    }
    const classification = this.record(row.decision['investment_classification']);
    const investmentTag =
      this.text(classification['investment_tag']) ||
      this.text(row.decision['investment_tag']) ||
      (row.horizon === '3–12M • 3Y+' ? 'SHORT + LONG' : row.horizon);
    const relativeVolume = row.relativeVolume;
    if (
      row.recommendation === 'BUY' &&
      positiveChecks >= 14 &&
      investmentTag.trim().toUpperCase() === 'SHORT + LONG' &&
      (relativeVolume === null || relativeVolume < 1.2)
    ) {
      const shownVolume = relativeVolume === null ? 'unavailable' : `${relativeVolume.toFixed(2)}x`;
      return `Downgraded to BUY: relative volume ${shownVolume} is below 1.20x for STRONG BUY.`;
    }
    if (positiveChecks >= 12) {
      return `Signal based on ${positiveChecks} of ${TECHNICAL_CHECK_TOTAL} positive checks.`;
    }
    if (positiveChecks >= 8) {
      return `Hold: 8–11 of ${TECHNICAL_CHECK_TOTAL} technical checks are positive.`;
    }
    return `Positive checks ${positiveChecks}/${TECHNICAL_CHECK_TOTAL} below the minimum of 8.`;
  }

  scannerDecisionTone(row: PublishedEquityScannerRow): GghpDataTableTone {
    if (['REJECTED', 'TRIM / EXIT', 'SELL', 'STRONG SELL'].includes(row.recommendation)) {
      return 'negative';
    }
    if (['STRONG BUY', 'BUY'].includes(row.recommendation)) {
      return 'positive';
    }
    return ['WATCH', 'HOLD'].includes(row.recommendation) ? 'warning' : 'neutral';
  }

  scannerDailyChange(row: PublishedEquityScannerRow): number | null {
    const quoteChange = this.numberFrom(row.quote, 'change_pct');
    if (quoteChange !== null && quoteChange !== 0) {
      return quoteChange;
    }
    return this.scannerReturn(row, 'return_1d_pct', row.dailyChangePct);
  }

  private scannerReturn(
    row: PublishedEquityScannerRow,
    field: string,
    fallback: number | null,
  ): number | null {
    const featureValue = this.numberFrom(this.scannerFeatures(row), field);
    return featureValue ?? fallback;
  }

  private scannerFeatures(row: PublishedEquityScannerRow): Record<string, unknown> {
    return {
      ...this.record(row.decision['features']),
      ...row.features,
    };
  }

  private detailField(
    key: string,
    label: string,
    value: unknown,
    tone?: GghpDataTableTone,
    help?: string,
    title?: string,
  ): ScannerDetailField | null {
    const formatted =
      (label === 'Quote time' || label === 'Published') && typeof value === 'string'
        ? this.formatDetailTime(value)
        : label === 'Cache fetched at' &&
            typeof value === 'number' &&
            Number.isFinite(value)
          ? this.formatEpochDetailTime(value)
        : this.detailScalar(value);
    return formatted === null ? null : { key, label, value: formatted, tone, help, title };
  }

  private detailPanel(
    label: string,
    fields: readonly (ScannerDetailField | null)[],
    summary?: string,
    summaryTone?: GghpDataTableTone,
  ): ScannerDetailPanel | null {
    const availableFields = fields.filter((field): field is ScannerDetailField => field !== null);
    return availableFields.length > 0
      ? { label, summary, summaryTone, fields: availableFields }
      : null;
  }

  private addDetailGroup(
    groups: ScannerDetailGroup[],
    label: string,
    panels: readonly (ScannerDetailPanel | null)[],
  ): void {
    const availablePanels = panels.filter((panel): panel is ScannerDetailPanel => panel !== null);
    if (availablePanels.length > 0) {
      groups.push({ label, panels: availablePanels });
    }
  }

  private record(value: unknown): Record<string, unknown> {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      return {};
    }
    return Object.fromEntries(Object.entries(value));
  }

  private firstValue(record: Record<string, unknown>, keys: readonly string[]): unknown {
    for (const key of keys) {
      if (record[key] !== null && record[key] !== undefined) {
        return record[key];
      }
    }
    return null;
  }

  private finiteNumber(value: unknown): number | null {
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
  }

  private stringList(value: unknown): string[] {
    return Array.isArray(value)
      ? value.filter((item): item is string => typeof item === 'string')
      : [];
  }

  private recordList(value: unknown): Record<string, unknown>[] {
    return Array.isArray(value)
      ? value
          .filter(
            (item): item is Record<string, unknown> =>
              typeof item === 'object' && item !== null && !Array.isArray(item),
          )
          .map((item) => this.record(item))
      : [];
  }

  private flattenDetailFields(
    value: Record<string, unknown>,
    limit: number,
    currency: string | null = null,
  ): ScannerDetailField[] {
    const fields: ScannerDetailField[] = [];
    const visit = (item: unknown, path: readonly string[], depth: number): void => {
      if (fields.length >= limit || item === null || item === undefined) {
        return;
      }
      if (typeof item === 'object' && !Array.isArray(item)) {
        if (depth < 2) {
          for (const [key, nested] of Object.entries(item)) {
            visit(nested, [...path, key], depth + 1);
            if (fields.length >= limit) {
              return;
            }
          }
        }
        return;
      }
      if (Array.isArray(item)) {
        return;
      }
      const label = path.map((part) => this.detailLabel(part)).join(' · ');
      const key = path.join('.');
      const dateValue = this.formatSourceDetailDateTime(item, key);
      const compactValue =
        dateValue === null ? this.compactFundamentalValue(key, label, item, currency) : null;
      const field = this.detailField(
        `raw.${key}`,
        label,
        dateValue ?? compactValue ?? item,
        undefined,
        undefined,
        compactValue !== null && String(item) !== compactValue ? String(item) : undefined,
      );
      if (field) {
        fields.push(field);
      }
    };
    for (const [key, item] of Object.entries(value)) {
      visit(item, [key], 0);
      if (fields.length >= limit) {
        break;
      }
    }
    return fields;
  }

  private detailLabel(value: string): string {
    return value
      .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/[_-]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .toLocaleLowerCase()
      .replace(/\b[a-z]/g, (letter) => letter.toLocaleUpperCase());
  }

  private scannerCurrency(row: PublishedEquityScannerRow): string | null {
    const currency = this.text(row.instrument['currency']).trim().toUpperCase();
    if (currency) {
      return currency;
    }

    const exchange = (this.text(row.instrument['exchange']) || row.exchange).toUpperCase();
    if (
      ['NSE', 'BSE'].includes(exchange) ||
      row.instrumentKey.toUpperCase().startsWith('NSE_EQ|') ||
      row.instrumentKey.toUpperCase().startsWith('BSE_EQ|')
    ) {
      return 'INR';
    }
    return null;
  }

  private compactFundamentalValue(
    key: string,
    label: string,
    value: unknown,
    currency: string | null,
  ): string | null {
    const numeric =
      typeof value === 'number'
        ? value
        : typeof value === 'string' && value.trim()
          ? Number(value.trim())
          : Number.NaN;
    if (!Number.isFinite(numeric)) {
      return null;
    }

    if (/debt\s*\/?\s*equity|debt.?to.?equity/i.test(`${key} ${label}`)) {
      const ratio = numeric > 20 ? numeric / 100 : numeric;
      return `${new Intl.NumberFormat('en-IN', {
        minimumFractionDigits: 2,
        maximumFractionDigits: 2,
      }).format(ratio)}x`;
    }

    if (
      !currency ||
      !/(?:market.?cap|market capitalization|enterprise.?value|total.?revenue|revenue|sales|turnover|total.?debt|debt|ebitda|cash|cash.?flow|operating.?cash|investing.?cash|financing.?cash|free.?cash|balance|balances|total.?assets|current.?assets|total.?liabilities|current.?liabilities|net.?income|profit|income|cost|expense|capital|valuation|price.?target|current.?price|shares outstanding|book.?value)/i.test(
        `${key} ${label}`,
      )
    ) {
      return null;
    }

    const absolute = Math.abs(numeric);
    let divisor = 1;
    let suffix = '';
    if (currency === 'INR') {
      if (absolute >= 10_000_000) {
        divisor = 10_000_000;
        suffix = 'Cr';
      } else if (absolute >= 100_000) {
        divisor = 100_000;
        suffix = 'L';
      }
    } else if (['USD', 'EUR', 'GBP'].includes(currency)) {
      if (absolute >= 1_000_000_000) {
        divisor = 1_000_000_000;
        suffix = 'B';
      } else if (absolute >= 1_000_000) {
        divisor = 1_000_000;
        suffix = 'M';
      } else if (absolute >= 1_000) {
        divisor = 1_000;
        suffix = 'K';
      }
    }

    const symbols: Record<string, string> = {
      INR: '₹',
      USD: '$',
      EUR: '€',
      GBP: '£',
      JPY: '¥',
    };
    const symbol = symbols[currency] ?? `${currency} `;
    const formatted = new Intl.NumberFormat('en-IN', {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(numeric / divisor);
    return `${symbol}${formatted}${suffix}`;
  }

  private formatSourceDetailDateTime(value: unknown, key: string): string | null {
    const isTimestampField =
      /(?:timestamp|fetched.?at|updated.?at|created.?at|last.?updated|as.?of|date|time)/i.test(
        key,
      );
    if (typeof value === 'number' && Number.isFinite(value) && isTimestampField) {
      const milliseconds = Math.abs(value) >= 1e12 ? value : value * 1000;
      const date = new Date(milliseconds);
      return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
    }
    if (typeof value !== 'string') {
      return null;
    }

    const clean = value.trim();
    if (isTimestampField && /^\d{10}(?:\.\d+)?$|^\d{13}$/.test(clean)) {
      const numeric = Number(clean);
      const milliseconds = Math.abs(numeric) >= 1e12 ? numeric : numeric * 1000;
      const date = new Date(milliseconds);
      return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
    }

    const match = clean.match(/^(\d{4})-(\d{2})-(\d{2})(?:[T\s](.+))?$/);
    if (!match) {
      return null;
    }
    const [, year, month, day, time] = match;
    const dateOnly = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day), 12));
    if (
      dateOnly.getUTCFullYear() !== Number(year) ||
      dateOnly.getUTCMonth() !== Number(month) - 1 ||
      dateOnly.getUTCDate() !== Number(day)
    ) {
      return null;
    }
    if (!time) {
      return new Intl.DateTimeFormat('en-IN', {
        day: '2-digit',
        month: 'short',
        year: 'numeric',
        timeZone: 'UTC',
      }).format(dateOnly);
    }

    const timestampText = time.trim();
    const zonedTime =
      /(?:Z|[+-]\d{2}:?\d{2})$/i.test(timestampText)
        ? timestampText
        : `${timestampText}+05:30`;
    const date = new Date(`${year}-${month}-${day}T${zonedTime}`);
    return Number.isFinite(date.getTime()) ? this.formatDetailTime(date.toISOString()) : null;
  }

  private detailScalar(value: unknown): string | null {
    if (value === null || value === undefined) {
      return null;
    }
    if (typeof value === 'boolean') {
      return value ? 'Yes' : 'No';
    }
    if (typeof value === 'number') {
      return Number.isFinite(value) ? this.pythonNumber(value) : 'Unavailable';
    }
    if (typeof value === 'string') {
      const clean = value.trim();
      return clean ? clean.slice(0, 600) : null;
    }
    return null;
  }

  private pythonNumber(value: number): string {
    if (value === 0) {
      return '0';
    }

    const absolute = Math.abs(value);
    const exponent = Math.floor(Math.log10(absolute));
    const decimalExponent = 3 - exponent;
    const roundedValue =
      this.exactHalfwayRoundedValue(value, decimalExponent) ?? Number(value.toPrecision(4));
    const roundedAbsolute = Math.abs(roundedValue);

    if (roundedAbsolute >= 10_000 || (roundedAbsolute > 0 && roundedAbsolute < 0.0001)) {
      const [mantissa = '', exponentText = '0'] = roundedValue.toExponential(3).split('e');
      const compactMantissa = mantissa.replace(/(\.\d*?[1-9])0+$/, '$1').replace(/\.0+$/, '');
      const exponentValue = Number(exponentText);
      const sign = exponentValue >= 0 ? '+' : '-';
      return `${compactMantissa}e${sign}${String(Math.abs(exponentValue)).padStart(2, '0')}`;
    }
    return new Intl.NumberFormat('en-IN', {
      useGrouping: true,
      maximumSignificantDigits: 4,
    }).format(roundedValue);
  }

  private exactHalfwayRoundedValue(value: number, decimalExponent: number): number | null {
    if (Math.abs(decimalExponent) > 308) {
      return null;
    }

    const view = new DataView(new ArrayBuffer(8));
    view.setFloat64(0, Math.abs(value));
    const bits = view.getBigUint64(0);
    const exponentBits = Number((bits >> 52n) & 0x7ffn);
    const fractionBits = bits & ((1n << 52n) - 1n);
    const significand = exponentBits === 0 ? fractionBits : (1n << 52n) | fractionBits;
    let binaryExponent = (exponentBits === 0 ? 1 : exponentBits) - 1023 - 52;
    let numerator = significand;
    let denominator = 1n;

    if (decimalExponent >= 0) {
      numerator *= 5n ** BigInt(decimalExponent);
      binaryExponent += decimalExponent;
    } else {
      denominator *= 5n ** BigInt(-decimalExponent);
      binaryExponent += decimalExponent;
    }
    if (binaryExponent >= 0) {
      numerator <<= BigInt(binaryExponent);
    } else {
      denominator <<= BigInt(-binaryExponent);
    }

    const lower = numerator / denominator;
    if ((numerator % denominator) * 2n !== denominator) {
      return null;
    }

    const rounded = lower + (lower % 2n === 0n ? 0n : 1n);
    return Math.sign(value) * (Number(rounded) * 10 ** -decimalExponent);
  }

  private formatDetailTime(value: string): string {
    const date = new Date(value);
    if (!Number.isFinite(date.getTime())) {
      return value.trim().slice(0, 600);
    }
    const parts = new Intl.DateTimeFormat('en-IN', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hour12: true,
    }).formatToParts(date);
    const part = (type: Intl.DateTimeFormatPartTypes): string =>
      parts.find((item) => item.type === type)?.value ?? '';
    return `${part('day')} ${part('month')} ${part('year')}, ${part('hour')}:${part('minute')} ${part('dayPeriod').toUpperCase()} IST`;
  }

  private formatEpochDetailTime(value: number): string {
    const date = new Date(value * 1000);
    return Number.isFinite(date.getTime())
      ? this.formatDetailTime(date.toISOString())
      : this.detailScalar(value) ?? 'Unavailable';
  }

  private technicalDetailTone(
    key: string,
    value: unknown,
    features: Record<string, unknown>,
  ): GghpDataTableTone {
    const currentValue = this.finiteNumber(value);
    if (currentValue === null) {
      return 'muted';
    }
    const price = this.finiteNumber(features['last_price']);
    const macdSignal = this.finiteNumber(features['macd_signal']);
    if (['sma_20', 'sma_50', 'sma_200', 'ema_21'].includes(key)) {
      return price !== null && price > currentValue ? 'positive' : 'negative';
    }
    if (key === 'macd_line') {
      const line = this.finiteNumber(features['macd_line']);
      return macdSignal === null || line === null
        ? 'neutral'
        : line > macdSignal
          ? 'positive'
          : 'negative';
    }
    if (['macd_signal', 'macd_hist', 'vpt', 'roc_10'].includes(key)) {
      return currentValue > 0 ? 'positive' : 'negative';
    }
    if (key === 'rsi_14') {
      return currentValue >= 50 && currentValue <= 70
        ? 'positive'
        : currentValue > 70 || currentValue < 40
          ? 'negative'
          : 'neutral';
    }
    if (key === 'bb_lower') {
      return price !== null && price >= currentValue ? 'positive' : 'negative';
    }
    if (key === 'mfi_14') {
      return currentValue >= 50 ? 'positive' : 'negative';
    }
    if (key === 'rvol_20') {
      return currentValue >= 1 ? 'positive' : 'negative';
    }
    if (key === 'stoch_k') {
      return currentValue >= 20 && currentValue <= 80 ? 'positive' : 'neutral';
    }
    if (key === 'dist_52w_high_pct') {
      return currentValue >= -10 ? 'positive' : 'negative';
    }
    return 'neutral';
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
        minWidth: '9.25rem',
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
        value: (row) => this.scannerDailyChange(row),
        formatter: (_value, row) => this.percent(this.scannerDailyChange(row)),
        sortValue: (row) => this.scannerDailyChange(row),
        defaultSortDirection: 'desc',
        nullsLast: true,
        dataAttribute: 'financial-sign',
        tone: (_row, value) => this.financialTone(value),
        filter: {
          type: 'select',
          value: (row) => this.scannerDailyChange(row),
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
        value: (row) => this.scannerReturn(row, 'return_1m_pct', row.oneMonthChangePct),
        formatter: (_value, row) =>
          this.percent(this.scannerReturn(row, 'return_1m_pct', row.oneMonthChangePct)),
        sortValue: (row) => this.scannerReturn(row, 'return_1m_pct', row.oneMonthChangePct),
        defaultSortDirection: 'desc',
        nullsLast: true,
        dataAttribute: 'financial-sign',
        tone: (_row, value) => this.financialTone(value),
        filter: {
          type: 'select',
          value: (row) => this.scannerReturn(row, 'return_1m_pct', row.oneMonthChangePct),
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
        value: (row) => this.scannerReturn(row, 'return_3m_pct', row.threeMonthChangePct),
        formatter: (_value, row) =>
          this.percent(this.scannerReturn(row, 'return_3m_pct', row.threeMonthChangePct)),
        sortValue: (row) => this.scannerReturn(row, 'return_3m_pct', row.threeMonthChangePct),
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
        value: (row) => this.scannerGateReason(row),
        sortValue: (row) => this.scannerGateReason(row),
        defaultSortDirection: 'desc',
        minWidth: '8rem',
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
        minWidth: '6.5rem',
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
      minWidth: '8rem',
      maxWidth: '18rem',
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
            options: [
              ...new Set(
                this.publishedRows()
                  .map((row) => this.optionalFieldValue(row, field))
                  .filter((value): value is string | number => value !== null)
                  .map(String),
              ),
            ]
              .sort((left, right) => left.localeCompare(right))
              .map((value) => ({ label: value, value })),
            placeholder: 'Search text',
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
    const score = this.thesisByInstrumentKey().get(this.normalizeInstrumentKey(row.instrumentKey))
      ?.thesis.confidence_score;
    return typeof score === 'number' && Number.isFinite(score) ? score * 100 : null;
  }

  private formatAiConfidence(row: PublishedEquityScannerRow): string {
    const value = this.aiConfidence(row);
    if (value === null) {
      return 'LOW (0.0%)';
    }
    const tier = value >= 80 ? 'HIGH' : value >= 55 ? 'MOD' : 'LOW';
    return `${tier} (${value.toFixed(1)}%)`;
  }

  private aiConfidenceTone(row: PublishedEquityScannerRow): GghpDataTableTone | null {
    const value = this.aiConfidence(row);
    if (value === null || value < 55) {
      return 'negative';
    }
    return value >= 80 ? 'positive' : 'warning';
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
    const gateReason = this.scannerGateReason(row);
    if (gateReason === 'All Gates Passed') {
      return 'positive';
    }
    return gateReason.includes('Low Rel Vol') ? 'warning' : 'neutral';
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

  private buildStageSummary(): ExploreStage[] {
    const rows = this.publishedRows();
    const selectedCount = this.activeInstrumentKeys().length;
    const quoteCount = rows.filter((row) => this.hasValues(row.quote)).length;
    const passedCount = rows.filter(
      (row) => row.stage2Passed === true && this.hasTechnicalFeatures(row),
    ).length;
    const filteredEligibleRows = this.activeFilteredEligibleRows();
    const enrichmentCount = filteredEligibleRows.filter((row) =>
      this.hasStage3Enrichment(row),
    ).length;
    const thesisCount = this.stage4ShortlistRows().length;
    const stage4CandidateCount = filteredEligibleRows.length;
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
        timestamp: null,
      },
      {
        name: 'Live Pulse',
        count: quoteCount,
        total: rowTotal,
        status: stageStatus(quoteCount, rowTotal),
        detail: `${quoteCount} of ${rowTotal} rows have published quote data`,
        timestamp: this.latestStageTimestamp(
          rows.map((row) => row.quote['timestamp']),
        ),
      },
      {
        name: 'Technical Screen',
        count: passedCount,
        total: rowTotal,
        status: stageStatus(passedCount, rowTotal),
        detail: `${passedCount} passed JEV with technical features`,
        timestamp: this.latestStageTimestamp(rows.map((row) => row.updatedAt)),
      },
      {
        name: 'Enrichment',
        count: enrichmentCount,
        total: stage4CandidateCount,
        status: stageStatus(enrichmentCount, stage4CandidateCount),
        detail: `${enrichmentCount} of ${stage4CandidateCount} filtered Stage 2 passes have published enrichment`,
        timestamp: this.latestStageTimestamp(
          rows.map((row) => row.enrichment['fetched_at']),
        ),
      },
      {
        name: 'AI Thesis',
        count: stage4CandidateCount,
        total: stage4CandidateCount,
        status: this.thesisLoading()
          ? 'loading'
          : this.thesisError() !== null
            ? 'unavailable'
            : thesisCount > 0
              ? thesisCount === stage4CandidateCount
                ? 'ready'
                : 'partial'
              : 'idle',
        detail:
          thesisCount > 0
            ? `${thesisCount} AI thesis result(s)`
            : `${stage4CandidateCount} candidates eligible; run explicitly`,
        timestamp: null,
      },
    ];
  }

  formatPublishedAt(value: string): string {
    const timestamp = new Date(value);
    if (!Number.isFinite(timestamp.getTime())) {
      return value;
    }
    const parts = new Intl.DateTimeFormat('en-GB', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).formatToParts(timestamp);
    const part = (type: Intl.DateTimeFormatPartTypes): string =>
      parts.find((item) => item.type === type)?.value ?? '';
    return `${part('day')} ${part('month')} ${part('year')}, ${part('hour')}:${part('minute')} IST`;
  }

  private latestStageTimestamp(values: unknown[]): string | null {
    const timestamps = values
      .map((value) => this.stageTimestamp(value))
      .filter((value): value is string => value !== null)
      .map((value) => ({ value, time: Date.parse(value) }))
      .filter((entry) => Number.isFinite(entry.time))
      .sort((left, right) => right.time - left.time);
    return timestamps[0]?.value ?? null;
  }

  private stageTimestamp(value: unknown): string | null {
    if (typeof value === 'string') {
      const timestamp = value.trim();
      return timestamp && Number.isFinite(Date.parse(timestamp)) ? timestamp : null;
    }
    if (typeof value !== 'number' || !Number.isFinite(value)) {
      return null;
    }
    const milliseconds = Math.abs(value) >= 1e12 ? value : value * 1000;
    const date = new Date(milliseconds);
    if (!Number.isFinite(date.getTime())) {
      return null;
    }
    const parts = new Intl.DateTimeFormat('en-CA', {
      timeZone: 'Asia/Kolkata',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23',
    }).formatToParts(date);
    const part = (type: Intl.DateTimeFormatPartTypes): string =>
      parts.find((item) => item.type === type)?.value ?? '';
    return `${part('year')}-${part('month')}-${part('day')} ${part('hour')}:${part('minute')}:${part('second')}.${String(date.getUTCMilliseconds()).padStart(3, '0')}+05:30`;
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
    return this.hasValues(row.decision['features']) || this.hasValues(row.features);
  }

  private isStage4Eligible(row: PublishedEquityScannerRow): boolean {
    const prefix = `${row.exchange.trim().toUpperCase()}_EQ|`;
    const key = this.normalizeInstrumentKey(row.instrumentKey);
    return (
      row.stage2Passed === true &&
      row.decision['passed'] === true &&
      key.startsWith(prefix) &&
      key.length > prefix.length &&
      this.hasTechnicalFeatures(row)
    );
  }

  private isHighConfidenceBuy(row: Stage4ShortlistRow): boolean {
    return row.confidenceTier === 'HIGH' && ['BUY', 'STRONG_BUY'].includes(row.stance);
  }

  private compareTicker(left: string, right: string): number {
    const normalizedLeft = left.toLowerCase();
    const normalizedRight = right.toLowerCase();
    return normalizedLeft < normalizedRight ? -1 : normalizedLeft > normalizedRight ? 1 : 0;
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
