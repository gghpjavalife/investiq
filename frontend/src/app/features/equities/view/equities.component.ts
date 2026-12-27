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
import { loadBrokersForSnapshotRestore } from '../../brokers/store/brokers.actions';
import {
  selectBrokerSyncErrors,
  selectBrokerSyncResults,
  selectBrokers,
  selectBrokersError,
  selectBrokersLoading,
  selectSelectedBrokerId,
} from '../../brokers/store/brokers.selectors';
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
  EquitySummaryQuery,
} from '../model/equity-scanner.models';
import {
  clearPublishedRows,
  clearInvestiqCsvExport,
  exportInvestiqCsv as exportInvestiqCsvAction,
  loadEquityReadSource,
  loadInvestiqDetails,
  loadInvestiqSummaries,
  loadPublishedCatalog,
  loadPublishedRows,
  exportInvestiqCsv,
  runEquityThesisBatch,
  updateJevSettings,
} from '../store/equity-scanner.actions';
import {
  selectEquityThesisError,
  selectEquityThesisFailures,
  selectEquityThesisLoading,
  selectEquityThesisResults,
  selectEquityReadSource,
  selectInvestiqDetailErrors,
  selectInvestiqDetails,
  selectInvestiqDetailsLoading,
  selectInvestiqCsvExport,
  selectInvestiqCsvExportError,
  selectInvestiqCsvExportLoading,
  selectInvestiqSummaryLoading,
  selectInvestiqSummary,
  selectInvestiqSummaryTotal,
  selectJevSettings,
  selectPublishedCatalog,
  selectPublishedRows,
  selectPublishedRowsBatchId,
  selectPublishedRowsMessage,
  selectPublishedRowsStatus,
  selectSnapshotError,
  selectSnapshotLoading,
} from '../store/equity-scanner.selectors';
import {
  selectPortfolioError,
  selectPortfolioHoldings,
  selectPortfolioLoading,
  selectPortfolioSnapshotSource,
} from '../../portfolio/store/portfolio.selectors';
import { Holding } from '../../portfolio/model/portfolio.models';
import {
  findPublishedResearchForHolding,
  holdingExchange as portfolioHoldingExchange,
  normalizeResearchExchange,
  normalizeResearchInstrumentKey,
  normalizeResearchTicker,
  portfolioListingForHolding as matchPortfolioListing,
  portfolioListingFromHolding as createPortfolioListing,
} from '../utils/portfolio-research.utils';
import { friendlyResearchFieldLabel } from '../utils/equity-research-display';
import {
  EQUITY_JEV_RULE_CONTROLS,
  EquityResearchDetailService,
  TECHNICAL_CHECK_TOTAL,
  type JevRuleControl,
} from '../utils/equity-research-detail.service';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { GghpDataTableComponent } from '../../../shared/gghp-data-table/gghp-data-table.component';
import { EquityResearchDetailsComponent } from './equity-research-details.component';
import {
  type GghpDataTableAction,
  type GghpDataTableActionContext,
  type GghpDataTableActionEvent,
  type GghpDataTableColumn,
  type GghpDataTableDetailContext,
  type GghpDataTableExpandable,
  type GghpDataTableFilterOption,
  type GghpDataTableSelection,
  type GghpDataTableServerQuery,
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
    RouterLink,
    LoadingComponent,
    ErrorMessageComponent,
    GghpDataTableComponent,
    EquityResearchDetailsComponent,
  ],
  templateUrl: './equities.component.html',
  styleUrl: './equities.component.scss',
})
export class EquitiesComponent implements OnInit {
  private readonly store = inject(Store);
  private readonly researchDetailBuilder = inject(EquityResearchDetailService);
  private readonly researchWorkspace = inject(ResearchWorkspaceService);
  private readonly settingsStorage = inject(SettingsStorageService);
  private readonly intelligenceApi = inject(IntelligenceApiService);
  private lastRowsRequest = '';
  private lastRowsScope = '';
  private lastRowsSettingsKey = '';
  private lastEnrichmentLookupKey = '';
  private lastInvestiqQueryKey = '';
  private csvExportRequestId = 0;
  private lastHandledCsvExportId = 0;
  private readonly selectedInvestiqRows = new Map<string, PublishedEquityScannerRow>();

  readonly catalog = this.store.selectSignal(selectPublishedCatalog);
  readonly readSource = this.store.selectSignal(selectEquityReadSource);
  readonly investiqDetails = this.store.selectSignal(selectInvestiqDetails);
  readonly investiqDetailsLoading = this.store.selectSignal(selectInvestiqDetailsLoading);
  readonly investiqDetailErrors = this.store.selectSignal(selectInvestiqDetailErrors);
  readonly investiqCsvExport = this.store.selectSignal(selectInvestiqCsvExport);
  readonly investiqCsvExportError = this.store.selectSignal(selectInvestiqCsvExportError);
  readonly investiqCsvExportLoading = this.store.selectSignal(selectInvestiqCsvExportLoading);
  readonly investiqSummaryLoading = this.store.selectSignal(selectInvestiqSummaryLoading);
  readonly summaryTotal = this.store.selectSignal(selectInvestiqSummaryTotal);
  readonly investiqSummary = this.store.selectSignal(selectInvestiqSummary);
  readonly isInvestiqReadSource = computed(() => this.readSource() === 'investiq');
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
  readonly portfolioSnapshotSource = this.store.selectSignal(selectPortfolioSnapshotSource);
  readonly portfolioLoading = this.store.selectSignal(selectPortfolioLoading);
  readonly portfolioError = this.store.selectSignal(selectPortfolioError);
  readonly brokers = this.store.selectSignal(selectBrokers);
  readonly selectedBrokerId = this.store.selectSignal(selectSelectedBrokerId);
  readonly brokersLoading = this.store.selectSignal(selectBrokersLoading);
  readonly brokersError = this.store.selectSignal(selectBrokersError);
  readonly brokerSyncResults = this.store.selectSignal(selectBrokerSyncResults);
  readonly brokerSyncErrors = this.store.selectSignal(selectBrokerSyncErrors);
  readonly portfolioEquityHoldings = computed(() =>
    this.portfolioHoldings().filter(
      (holding) =>
        !holding.assetType || holding.assetType === 'Equity' || holding.assetType === 'Trading',
    ),
  );
  readonly portfolioSourceStatus = computed<
    'loading' | 'no-connection' | 'unavailable' | 'loaded' | 'stale' | 'empty'
  >(() => {
    const hasHoldings = this.portfolioEquityHoldings().length > 0;
    if (this.brokersLoading() || this.portfolioLoading()) {
      return 'loading';
    }
    if (this.brokersError()) {
      return this.portfolioRowsAvailable() && hasHoldings ? 'stale' : 'unavailable';
    }
    const connectedBrokers = this.brokers().filter(
      (broker) => broker.connectionStatus === 'CONNECTED',
    );
    if (connectedBrokers.length === 0) {
      return 'no-connection';
    }
    const selectedBroker = connectedBrokers.find(
      (broker) => broker.id === this.selectedBrokerId(),
    );
    if (!selectedBroker) {
      return 'loading';
    }
    if (this.portfolioError()) {
      return this.portfolioRowsAvailable() && hasHoldings ? 'stale' : 'unavailable';
    }
    const result = this.brokerSyncResults()[selectedBroker.id];
    if (!result) {
      return 'unavailable';
    }
    const syncError = this.brokerSyncErrors()[selectedBroker.id] ?? result.syncError;
    if (syncError) {
      return this.portfolioRowsAvailable() && hasHoldings ? 'stale' : 'unavailable';
    }
    if (!this.portfolioRowsAvailable()) {
      return 'unavailable';
    }
    return hasHoldings ? 'loaded' : 'empty';
  });
  readonly portfolioRowsAvailable = computed(() => {
    const brokerId = this.selectedBrokerId();
    return (
      brokerId !== null &&
      this.brokers().some(
        (broker) => broker.id === brokerId && broker.connectionStatus === 'CONNECTED',
      ) &&
      this.brokerSyncResults()[brokerId] !== undefined &&
      this.portfolioSnapshotSource().broker === brokerId &&
      this.portfolioSnapshotSource().accountIdentifier ===
        (this.brokerSyncResults()[brokerId]?.accountIdentity?.identifier ?? null)
    );
  });
  readonly portfolioSourceMessage = computed(() => {
    const brokerId = this.selectedBrokerId();
    return (
      this.brokersError() ??
      this.portfolioError() ??
      (brokerId
        ? this.brokerSyncErrors()[brokerId] ?? this.brokerSyncResults()[brokerId]?.syncError
        : null) ??
      'Broker portfolio data is unavailable.'
    );
  });
  readonly jevSettings = this.store.selectSignal(selectJevSettings);
  readonly jevRuleControls: readonly JevRuleControl[] = EQUITY_JEV_RULE_CONTROLS;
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
        return this.portfolioListings(listings, this.portfolioEquityHoldings());
      case 'individual':
        return listings;
      case 'select':
        return [];
    }
  });
  readonly researchInstrumentKeys = computed(() => {
    if (this.universe() !== 'portfolio') {
      return this.activeInstrumentKeys();
    }
    const catalogKeys = new Set(
      (this.catalog()?.listings ?? []).map((listing) =>
        this.normalizeInstrumentKey(listing.instrumentKey),
      ),
    );
    return [
      ...new Set(
        this.universeListings()
          .filter((listing) => catalogKeys.has(this.normalizeInstrumentKey(listing.instrumentKey)))
          .map((listing) => listing.instrumentKey),
      ),
    ];
  });
  readonly portfolioJoin = computed(() => {
    const holdings = this.portfolioEquityHoldings();
    const listings = this.portfolioListings(this.catalog()?.listings ?? [], holdings);
    const publishedRows = this.publishedRows();
    const joined = holdings.map((holding, index) => {
      const listing = listings[index];
      const researchRow = this.publishedResearchForHolding(holding, listing, publishedRows);
      const hasCachedResearch = this.hasCachedPortfolioResearch(holding);
      return {
        row: researchRow
          ? this.mergePortfolioResearchRow(holding, listing, researchRow)
          : this.portfolioHoldingRow(holding, listing),
        researchAvailable: !!researchRow || hasCachedResearch,
      };
    });
    const researchMatched = joined.filter((item) => item.researchAvailable).length;
    return {
      rows: joined.map((item) => item.row),
      researchMatched,
      researchUnavailable: joined.length - researchMatched,
    };
  });
  readonly portfolioResearchCounts = computed(() => ({
    total: this.portfolioEquityHoldings().length,
    matched: this.portfolioJoin().researchMatched,
    unavailable: this.portfolioJoin().researchUnavailable,
  }));
  readonly scannerSourceRows = computed(() =>
    this.isInvestiqReadSource()
      ? this.publishedRows().map((row) => {
          const publicationId = this.investiqSummary()?.publicationId ?? '';
          return this.investiqDetails()[`${publicationId}:${row.instrumentKey}`]?.row ?? row;
        })
      : this.universe() === 'portfolio'
      ? this.portfolioRowsAvailable()
        ? this.portfolioJoin().rows
        : []
      : this.publishedRows(),
  );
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
    this.scannerSourceRows().filter((row) => this.matchesQuickFilter(row)),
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
      disabled: () => this.snapshotLoading(),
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
      disabled: (context) =>
        this.investiqCsvExportLoading() || context.filteredRows.length === 0,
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
      const result = this.investiqCsvExport();
      if (!result || result.requestId === this.lastHandledCsvExportId) {
        return;
      }
      this.lastHandledCsvExportId = result.requestId;
      const columns =
        this.scannerTable()?.configuredColumns().filter((column) => !column.optional) ?? [];
      this.downloadCsv(result.rows, columns);
      this.store.dispatch(clearInvestiqCsvExport());
    });
    effect(() => {
      const catalog = this.catalog();
      const readSource = this.readSource();
      if (!readSource) {
        return;
      }
      if (readSource === 'investiq') {
        const scopeKey =
          `${this.investiqSummary()?.publicationId ?? catalog?.batchId ?? ''}:` +
          this.universe();
        if (scopeKey !== this.lastRowsScope) {
          this.lastRowsScope = scopeKey;
          this.lastRowsRequest = '';
          this.selectedRowKeys.set([]);
          this.selectedInvestiqRows.clear();
        }
        return;
      }
      const keys = this.activeInstrumentKeys();
      const researchKeys = this.researchInstrumentKeys();
      const settings = this.jevSettings();
      const catalogAvailable =
        !!catalog && ['AVAILABLE', 'PARTIAL'].includes(catalog.status);
      const scopeKey =
        `${catalog?.status ?? ''}:${catalog?.batchId ?? ''}:` +
        `${keys.join(',')}:${researchKeys.join(',')}`;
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
      if (catalogAvailable && researchKeys.length > 0) {
        this.store.dispatch(
          loadPublishedRows({ instrumentKeys: researchKeys, jevSettings: settings }),
        );
      } else {
        this.store.dispatch(clearPublishedRows());
      }
    });
  }

  ngOnInit(): void {
    if (
      (!this.portfolioRowsAvailable() || this.portfolioError()) &&
      !this.brokersLoading() &&
      !this.portfolioLoading()
    ) {
      this.store.dispatch(loadBrokersForSnapshotRestore());
    }
    this.store.dispatch(loadEquityReadSource());
    void this.loadAiConfiguration();
  }

  reloadCatalog(): void {
    this.lastRowsRequest = '';
    this.lastEnrichmentLookupKey = '';
    this.store.dispatch(loadPublishedCatalog());
    if (this.isInvestiqReadSource() && !this.investiqSummaryLoading()) {
      this.lastInvestiqQueryKey = '';
      this.scannerTable()?.refreshServerQuery();
    }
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
      this.quickFilter.set(
        value === 'portfolio' || (value !== 'select' && this.isInvestiqReadSource())
          ? 'all'
          : 'passed',
      );
      this.lastInvestiqQueryKey = '';
      this.scannerTable()?.refreshServerQuery();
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
      this.researchInstrumentKeys().length === 0 ||
      (this.publishedRows().length > 0 &&
        this.eligibleRows().length === 0 &&
        !lookupCanRetry)
    ) {
      return;
    }
    const lookupKey = JSON.stringify([
      this.catalog()?.batchId,
      this.researchInstrumentKeys(),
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
    this.store.dispatch(
      loadPublishedRows({
        instrumentKeys: this.researchInstrumentKeys(),
        jevSettings: settings,
      }),
    );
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
    this.lastInvestiqQueryKey = '';
    this.scannerTable()?.refreshServerQuery();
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
    if (this.isInvestiqReadSource()) {
      const selected = new Set(keys);
      for (const [instrumentKey, row] of this.selectedInvestiqRows) {
        if (!selected.has(instrumentKey)) {
          this.selectedInvestiqRows.delete(instrumentKey);
        }
      }
      for (const row of this.scannerSourceRows()) {
        if (selected.has(row.instrumentKey)) {
          this.selectedInvestiqRows.set(row.instrumentKey, row);
        }
      }
    }
    this.selectedRowKeys.set([...keys]);
  }

  updateExpandedRows(keys: ReadonlySet<string>): void {
    if (this.isInvestiqReadSource()) {
      const publicationId = this.investiqSummary()?.publicationId;
      if (publicationId) {
        for (const key of keys) {
          if (this.expandedRowKeys().has(key)) {
            continue;
          }
          const detailCacheKey = `${publicationId}:${key}`;
          if (
            !this.investiqDetails()[detailCacheKey] &&
            !this.investiqDetailsLoading()[detailCacheKey]
          ) {
            this.store.dispatch(loadInvestiqDetails({ instrumentKey: key, publicationId }));
          }
        }
      }
    }
    this.expandedRowKeys.set(keys);
  }

  investiqDetailKey(row: PublishedEquityScannerRow): string {
    return `${this.investiqSummary()?.publicationId ?? ''}:${row.instrumentKey}`;
  }

  requestInvestiqSummary(query: GghpDataTableServerQuery): void {
    const request = this.investiqSummaryQuery(query);
    if (!request) {
      return;
    }
    const key = JSON.stringify(request);
    if (key === this.lastInvestiqQueryKey) {
      return;
    }
    this.lastInvestiqQueryKey = key;
    this.store.dispatch(loadInvestiqSummaries({ query: request }));
  }

  private investiqSummaryQuery(
    query: GghpDataTableServerQuery,
    page = query.page,
    size = query.size,
  ): EquitySummaryQuery | null {
    if (!this.isInvestiqReadSource() || this.universe() === 'select') {
      return null;
    }
    const marketUniverse: 'all' | 'nse' | 'bse' =
      this.universe() === 'nse' ? 'nse' : this.universe() === 'bse' ? 'bse' : 'all';
    const instrumentKeys =
      this.universe() === 'individual'
        ? this.selectedInstrumentKeys()
        : this.universe() === 'portfolio'
          ? this.researchInstrumentKeys()
          : undefined;
    if (instrumentKeys && instrumentKeys.length === 0) {
      this.store.dispatch(clearPublishedRows());
      return null;
    }
    return {
      universe: marketUniverse,
      page,
      size,
      sort: query.sort,
      direction: query.direction,
      filters: {
        quickFilter: this.quickFilter(),
        ...(instrumentKeys ? { instrumentKeys } : {}),
        columns: query.filters,
      },
    };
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
      value === 'all' ||
      value === 'passed' ||
      value === 'ready-ai' ||
      value === 'volume' ||
      value === 'compounders'
    ) {
      this.quickFilter.set(value);
      this.lastInvestiqQueryKey = '';
      this.scannerTable()?.refreshServerQuery();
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
        if (this.isInvestiqReadSource()) {
          this.exportInvestiqCsv();
        } else {
          this.downloadCsv(event.filteredRows, event.columns);
        }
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
    if (this.isInvestiqReadSource()) {
      const selectedKeys = new Set(this.selectedRowKeys());
      return [...this.selectedInvestiqRows.values()].filter((row) =>
        selectedKeys.has(row.instrumentKey),
      );
    }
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

  private exportInvestiqCsv(): void {
    const table = this.scannerTable();
    if (!table) {
      return;
    }
    const query = this.investiqSummaryQuery(table.serverQuery(), 1, 100);
    if (!query) {
      return;
    }
    this.store.dispatch(
      exportInvestiqCsvAction({ query, requestId: ++this.csvExportRequestId }),
    );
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
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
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

  scannerDetailGroups(row: PublishedEquityScannerRow) {
    return this.researchDetailBuilder.scannerDetailGroups(
      row,
      this.jevSettings(),
      this.jevRuleControls,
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
    if (row.recommendation === 'NOT RATED') {
      return this.scannerGateReason(row);
    }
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























  private buildScannerTableColumns(): GghpDataTableColumn<PublishedEquityScannerRow>[] {
    const signals = this.filterOptions(
      this.isInvestiqReadSource()
        ? [
            'ADD / STRONG BUY',
            'STRONG BUY',
            'BUY',
            'WATCH',
            'HOLD',
            'SELL',
            'STRONG SELL',
            'NOT RATED',
            'REJECTED',
            'TRIM / EXIT',
          ]
        : this.scannerSourceRows().map((row) => row.recommendation),
      true,
    );
    const horizons = this.filterOptions(
      this.isInvestiqReadSource()
        ? ['INTRADAY', 'SWING', 'POSITIONAL', 'SHORT', 'LONG', 'SHORT + LONG', '3Y+', 'REJECT']
        : this.scannerSourceRows().map((row) => row.horizon),
    );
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
    return friendlyResearchFieldLabel(value);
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
    const rows = this.scannerSourceRows();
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
        status: this.universe() === 'portfolio'
          ? selectedCount > 0
            ? 'ready'
            : 'idle'
          : catalogStatus === 'AVAILABLE' || catalogStatus === 'PARTIAL'
            ? selectedCount > 0
              ? 'ready'
              : 'idle'
            : this.snapshotLoading()
              ? 'loading'
              : 'unavailable',
        detail:
          this.universe() === 'portfolio'
            ? `${selectedCount} broker equity holdings`
            : `${selectedCount} selected from published listings`,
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
    return holdings.map(
      (holding) =>
        this.portfolioListingForHolding(holding, listings) ??
        this.portfolioListingFromHolding(holding),
    );
  }

  private portfolioListingForHolding(
    holding: Holding,
    listings: PublishedEquityScannerListing[],
  ): PublishedEquityScannerListing | null {
    return matchPortfolioListing(holding, listings);
  }

  private portfolioListingFromHolding(holding: Holding): PublishedEquityScannerListing {
    return createPortfolioListing(holding);
  }

  private publishedResearchForHolding(
    holding: Holding,
    listing: PublishedEquityScannerListing,
    rows: PublishedEquityScannerRow[],
  ): PublishedEquityScannerRow | null {
    return findPublishedResearchForHolding(holding, listing, rows);
  }

  private mergePortfolioResearchRow(
    holding: Holding,
    listing: PublishedEquityScannerListing,
    row: PublishedEquityScannerRow,
  ): PublishedEquityScannerRow {
    return {
      ...row,
      ticker: listing.ticker,
      exchange: listing.exchange,
      isFno: row.isFno ?? holding.fno ?? listing.isFno,
      price: this.finiteNumber(holding.marketPrice) ? holding.marketPrice : row.price,
      dailyChangePct: holding.dailyChangePercentage ?? row.dailyChangePct,
      oneMonthChangePct: holding.oneMonthChangePercentage ?? row.oneMonthChangePct,
      threeMonthChangePct: holding.threeMonthChangePercentage ?? row.threeMonthChangePct,
      relativeVolume: holding.relativeVolume ?? row.relativeVolume,
    };
  }

  private portfolioHoldingRow(
    holding: Holding,
    listing: PublishedEquityScannerListing,
  ): PublishedEquityScannerRow {
    const enrichment = holding.enrichment;
    const details = enrichment?.details;
    const features = details?.features ?? {};
    const fundamentals = details?.fundamentals ?? {};
    const hasResearch = this.hasCachedPortfolioResearch(holding);
    const action = enrichment?.action ?? holding.action;
    const gateReason = enrichment?.gateReason ?? holding.gateReason;
    const quote: Record<string, unknown> = {};
    if (this.finiteNumber(holding.marketPrice)) {
      quote['last_price'] = holding.marketPrice;
    }
    if (holding.dailyChangePercentage !== null && holding.dailyChangePercentage !== undefined) {
      quote['change_pct'] = holding.dailyChangePercentage;
    }
    return {
      ticker: listing.ticker,
      instrumentKey: listing.instrumentKey,
      exchange: listing.exchange,
      sector: listing.sector,
      isFno: listing.isFno ?? holding.fno ?? null,
      price: this.finiteNumber(holding.marketPrice) ? holding.marketPrice : null,
      dailyChangePct: holding.dailyChangePercentage ?? enrichment?.dailyChangePercentage ?? null,
      oneMonthChangePct:
        holding.oneMonthChangePercentage ?? enrichment?.oneMonthChangePercentage ?? null,
      threeMonthChangePct:
        holding.threeMonthChangePercentage ?? enrichment?.threeMonthChangePercentage ?? null,
      relativeVolume: holding.relativeVolume ?? enrichment?.relativeVolume ?? null,
      rsi14: this.numberFrom(features, 'rsi_14'),
      positiveChecks: hasResearch
        ? enrichment?.positiveChecks ?? holding.positiveChecks ?? null
        : null,
      signalScore: null,
      recommendation: hasResearch && action?.trim() ? action : 'NOT EVALUATED',
      horizon: hasResearch
        ? enrichment?.horizon ?? holding.horizon ?? 'Not evaluated'
        : 'Not evaluated',
      fundGrade:
        this.text(fundamentals['fund_grade']) ||
        this.text(fundamentals['grade']) ||
        '—',
      piotroskiF:
        this.numberFrom(fundamentals, 'piotroski_f_score') ??
        this.numberFrom(fundamentals, 'piotroski_f'),
      gateReason: hasResearch && gateReason?.trim() ? gateReason : 'Research unavailable',
      stage2Passed: null,
      isLocked: null,
      historyBars: null,
      updatedAt: holding.researchUpdatedAt ?? enrichment?.researchUpdatedAt ?? null,
      instrument: { instrument_key: listing.instrumentKey, symbol: listing.ticker },
      quote,
      features,
      fundamentals,
      decision: {},
      enrichment: details?.stage3Enrichment ?? {},
      macro: {},
      macroFetchedAt: null,
    };
  }

  private hasCachedPortfolioResearch(holding: Holding): boolean {
    const status = holding.enrichment?.researchStatus ?? holding.researchStatus;
    if (status) {
      return status.toUpperCase() === 'VERIFIED';
    }
    const textValues = [
      holding.enrichment?.action,
      holding.action,
      holding.enrichment?.gateReason,
      holding.gateReason,
      holding.enrichment?.horizon,
      holding.horizon,
    ];
    return (
      textValues.some((value) => typeof value === 'string' && value.trim().length > 0) ||
      (holding.enrichment?.positiveChecks !== null &&
        holding.enrichment?.positiveChecks !== undefined) ||
      (holding.positiveChecks !== null && holding.positiveChecks !== undefined)
    );
  }

  private holdingExchange(holding: Holding): string {
    return portfolioHoldingExchange(holding);
  }

  private normalizeExchange(value: string): string {
    return normalizeResearchExchange(value);
  }

  private matchesQuickFilter(row: PublishedEquityScannerRow): boolean {
    const passed = row.stage2Passed === true && row.recommendation !== 'REJECTED';
    switch (this.quickFilter()) {
      case 'all':
        return true;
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
    return normalizeResearchInstrumentKey(value);
  }

  private normalizeTicker(ticker: string): string {
    return normalizeResearchTicker(ticker);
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
