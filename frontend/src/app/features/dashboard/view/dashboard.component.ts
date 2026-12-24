import {
  Component,
  HostListener,
  OnInit,
  computed,
  effect,
  inject,
  signal,
  ViewChild,
  type TemplateRef
} from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import {
  FormControl,
  FormRecord,
  ReactiveFormsModule,
  Validators
} from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { Store } from '@ngrx/store';
import { firstValueFrom } from 'rxjs';
import { BrokersApiService } from '../../brokers/service/brokers-api.service';
import {
  disconnectBroker,
  initiateBrokerConnection,
  loadBrokers,
  setSelectedBroker,
  setBrokerAutoRefreshEnabled,
  syncBroker
} from '../../brokers/store/brokers.actions';
import {
  selectBrokerAutoRefreshEnabled,
  selectBrokerInitiations,
  selectBrokers,
  selectBrokersError,
  selectBrokersLoading,
  selectBrokerSyncErrors,
  selectBrokerSyncResults,
  selectSelectedBrokerId
} from '../../brokers/store/brokers.selectors';
import {
  BROKER_CONFIGURATION_DEFINITIONS,
  BROKER_CREDENTIAL_MAX_LENGTH,
  BROKER_CREDENTIAL_NON_WHITESPACE_PATTERN,
  BROKER_CREDENTIAL_SAFE_TEXT_PATTERN,
  canInitiateBrokerConnection,
  type BrokerConfigurationDefinition,
  type BrokerDescriptor,
  type BrokerId,
  type BrokerMutualFundHolding,
  type BrokerSyncResponse,
  type ConfigurableBrokerId
} from '../../brokers/model/broker.models';
import { type CalculatedHolding } from '../../portfolio/model/portfolio.models';
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { loadPortfolio } from '../../portfolio/store/portfolio.actions';
import {
  selectCalculatedHoldings,
  selectPortfolioError,
  selectPortfolioLoading,
  selectPortfolioSummary
} from '../../portfolio/store/portfolio.selectors';
import { MetricCardComponent } from '../../../shared/metric-card/metric-card.component';
import { LoadingComponent } from '../../../shared/loading/loading.component';
import { ErrorMessageComponent } from '../../../shared/error-message/error-message.component';
import { GghpDataTableComponent } from '../../../shared/gghp-data-table/gghp-data-table.component';
import {
  type GghpDataTableAction,
  type GghpDataTableActionEvent,
  type GghpDataTableCellContext,
  type GghpDataTableColumn,
  type GghpDataTableDetailContext,
  type GghpDataTableFilter,
  type GghpDataTableSelection,
  type GghpDataTableSort
} from '../../../shared/gghp-data-table/gghp-data-table.models';
import { AUTHENTICATION } from '../../../core/auth/authentication';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import {
  type AiProviderProfilePreference,
  type ApplicationPreferences
} from '../../settings/model/application-preferences.models';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import {
  PortfolioThesisResponse
} from '../../intelligence/model/intelligence.models';
import { type PortfolioThesisCartSuggestion } from '../../watchlists-cart/model/research-workspace.models';
import {
  loadPublishedCatalog,
  loadPublishedRows
} from '../../equities/store/equity-scanner.actions';
import {
  selectJevSettings,
  selectPublishedCatalog,
  selectPublishedRows,
  selectPublishedRowsBatchId,
  selectPublishedRowsRequestedBatchId,
  selectPublishedRowsRequestedInstrumentKeys,
  selectPublishedRowsRequestedJevSettings,
  selectSnapshotError,
  selectSnapshotLoading
} from '../../equities/store/equity-scanner.selectors';
import {
  type PublishedEquityScannerRow
} from '../../equities/model/equity-scanner.models';
import {
  findPublishedResearchForHolding,
  normalizeResearchInstrumentKey,
  portfolioListingForHolding
} from '../../equities/utils/portfolio-research.utils';
import {
  EQUITY_JEV_RULE_CONTROLS,
  EquityResearchDetailService,
  type ScannerDetailGroup,
} from '../../equities/utils/equity-research-detail.service';
import { EquityResearchDetailsComponent } from '../../equities/view/equity-research-details.component';

type HoldingsTab = 'Equities' | 'Trading' | 'Mutual Funds' | 'F&O' | 'AI Thesis';
type ReturnTint =
  | 'strong-gain'
  | 'gain'
  | 'small-gain'
  | 'neutral'
  | 'small-loss'
  | 'loss'
  | 'strong-loss'
  | null;
type PortfolioPresentationState =
  | 'loading'
  | 'disconnected'
  | 'connected-empty'
  | 'connected-holdings';
type PortfolioColumnKey =
  | 'symbol'
  | 'action'
  | 'gateReason'
  | 'allocationPercentage'
  | 'profitLoss'
  | 'returnPercentage'
  | 'dailyChange'
  | 'history'
  | 'oneMonthChange'
  | 'threeMonthChange'
  | 'sixMonthChange'
  | 'oneYearChange'
  | 'threeYearChange'
  | 'fiveYearChange'
  | 'marketPrice'
  | 'averageCost'
  | 'marketValue'
  | 'quantity'
  | 'investedValue'
  | 'exchange'
  | 'isin'
  | 'horizon'
  | 'technicalScore'
  | 'aiReview'
  | 'relativeVolume'
  | 'adx'
  | 'dayChange'
  | 'rsi'
  | 'volume'
  | 'strength'
  | 'quantity'
  | 'fund'
  | 'folio'
  | 'isin'
  | 'units'
  | 'averageNav'
  | 'latestNav'
  | 'investedValue'
  | 'currentValue'
  | 'navDate'
  | 'signal';
const SIGNED_PERFORMANCE_COLUMNS: ReadonlySet<PortfolioColumnKey> = new Set([
  'profitLoss',
  'returnPercentage',
  'dailyChange',
  'dayChange',
  'oneMonthChange',
  'threeMonthChange',
  'sixMonthChange',
  'oneYearChange',
  'threeYearChange',
  'fiveYearChange'
]);
type PortfolioColumnKind = 'text' | 'currency' | 'percent' | 'number' | 'action' | 'badge';
type FilterBound = 'min' | 'max';

interface PortfolioColumn {
  key: PortfolioColumnKey;
  label: string;
  kind: PortfolioColumnKind;
  sortable?: boolean;
  filterable?: boolean;
  signed?: boolean;
  optional?: boolean;
  defaultVisible?: boolean;
}

interface HoldingDetailField {
  label: string;
  key: PortfolioColumnKey;
  kind: PortfolioColumnKind;
  signed?: boolean;
}

interface ColumnFilter {
  text: string;
  min: string;
  max: string;
}

const ACTION_SORT_RANK: Readonly<Record<string, number>> = {
  'ADD / STRONG BUY': 5,
  'STRONG BUY': 4,
  BUY: 3,
  WATCH: 2,
  HOLD: 2,
  SELL: 1,
  'STRONG SELL': 0,
  'NOT RATED': -1,
  'NOT EVALUATED': -1,
  REJECTED: -2,
  'TRIM / EXIT': -2
};

interface PortfolioThesisExecutionContext {
  payload: Record<string, unknown>;
  holdings: CalculatedHolding[];
  totalPortfolioValue: number | null;
  availableCash: number | null;
  storageScope: string;
}

const MY_HOLDING_DETAIL_FIELDS: readonly HoldingDetailField[] = [
  { label: 'Quantity', key: 'quantity', kind: 'number' },
  { label: 'Average cost', key: 'averageCost', kind: 'currency' },
  { label: 'Invested value', key: 'investedValue', kind: 'currency' },
  { label: 'Market value', key: 'marketValue', kind: 'currency' },
  { label: 'P&L', key: 'profitLoss', kind: 'currency', signed: true },
  { label: 'Return %', key: 'returnPercentage', kind: 'percent', signed: true },
  { label: 'Portfolio weight', key: 'allocationPercentage', kind: 'percent' },
];

const EQUITY_COLUMNS: readonly PortfolioColumn[] = [
  { key: 'symbol', label: 'TICKER', kind: 'text', filterable: true, defaultVisible: true },
  { key: 'action', label: 'ACTION', kind: 'action', filterable: true, defaultVisible: true },
  { key: 'gateReason', label: 'GATE WHY', kind: 'badge', filterable: true, defaultVisible: true },
  { key: 'allocationPercentage', label: 'WEIGHT %', kind: 'percent', filterable: true, defaultVisible: true },
  { key: 'profitLoss', label: 'P&L', kind: 'currency', filterable: true, signed: true, defaultVisible: true },
  { key: 'returnPercentage', label: 'RETURN %', kind: 'percent', filterable: true, signed: true, defaultVisible: true },
  { key: 'dailyChange', label: '1D %', kind: 'percent', filterable: true, signed: true, defaultVisible: true },
  { key: 'history', label: 'HISTORY', kind: 'text', filterable: true, sortable: false, defaultVisible: true },
  { key: 'technicalScore', label: 'TECH SCORE', kind: 'text', filterable: true, defaultVisible: true },
  { key: 'aiReview', label: 'AI THESIS', kind: 'text', filterable: true, defaultVisible: true },
  { key: 'quantity', label: 'QUANTITY', kind: 'number', filterable: true, optional: true },
  { key: 'averageCost', label: 'AVERAGE COST', kind: 'currency', filterable: true, optional: true },
  { key: 'investedValue', label: 'INVESTED VALUE', kind: 'currency', filterable: true, optional: true },
  { key: 'marketValue', label: 'MARKET VALUE', kind: 'currency', filterable: true, optional: true },
  { key: 'marketPrice', label: 'LTP', kind: 'currency', filterable: true, optional: true },
  { key: 'exchange', label: 'EXCHANGE', kind: 'text', filterable: true, optional: true },
  { key: 'isin', label: 'ISIN', kind: 'text', filterable: true, optional: true },
  { key: 'oneMonthChange', label: '1M %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'threeMonthChange', label: '3M %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'sixMonthChange', label: '6M %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'oneYearChange', label: '1Y %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'threeYearChange', label: '3Y %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'fiveYearChange', label: '5Y %', kind: 'percent', filterable: true, signed: true, optional: true },
  { key: 'horizon', label: 'INVESTMENT HORIZON', kind: 'text', filterable: true, optional: true },
  { key: 'relativeVolume', label: 'RELATIVE VOLUME', kind: 'number', filterable: true, optional: true },
  { key: 'adx', label: 'ADX', kind: 'number', filterable: true, optional: true }
];

const TRADING_COLUMNS: readonly PortfolioColumn[] = [
  { key: 'symbol', label: 'Stock', kind: 'text', filterable: true },
  { key: 'signal', label: 'Signal', kind: 'text' },
  { key: 'profitLoss', label: 'Open P&L', kind: 'currency', filterable: true },
  { key: 'returnPercentage', label: 'Return', kind: 'percent', filterable: true, signed: true },
  { key: 'marketPrice', label: 'Price', kind: 'currency', filterable: true },
  { key: 'dayChange', label: 'Day change', kind: 'percent', sortable: false, signed: true },
  { key: 'oneMonthChange', label: '1 month', kind: 'percent', sortable: false, signed: true },
  { key: 'rsi', label: 'RSI 14', kind: 'number', sortable: false },
  { key: 'volume', label: 'Volume', kind: 'number', sortable: false },
  { key: 'strength', label: 'Strength', kind: 'text', sortable: false },
  { key: 'quantity', label: 'Open quantity', kind: 'number', filterable: true },
  { key: 'averageCost', label: 'Average price', kind: 'currency', filterable: true },
  { key: 'marketValue', label: 'Gross exposure', kind: 'currency', filterable: true }
];

const MUTUAL_FUND_COLUMNS: readonly PortfolioColumn[] = [
  { key: 'fund', label: 'Fund name', kind: 'text', filterable: true },
  { key: 'units', label: 'Quantity', kind: 'number', filterable: true },
  { key: 'averageNav', label: 'Average NAV', kind: 'currency', filterable: true },
  { key: 'latestNav', label: 'Latest NAV', kind: 'currency', filterable: true },
  { key: 'investedValue', label: 'Invested value', kind: 'currency', filterable: true },
  { key: 'currentValue', label: 'Market value', kind: 'currency', filterable: true },
  { key: 'profitLoss', label: 'P&L', kind: 'currency', filterable: true, signed: true },
  { key: 'returnPercentage', label: 'Return %', kind: 'percent', filterable: true, signed: true },
  { key: 'allocationPercentage', label: 'Allocation %', kind: 'percent', filterable: true }
];

@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [
    MatButtonModule,
    ReactiveFormsModule,
    RouterLink,
    NgTemplateOutlet,
    MetricCardComponent,
    LoadingComponent,
    ErrorMessageComponent,
    GghpDataTableComponent,
    EquityResearchDetailsComponent
  ],
  templateUrl: './dashboard.component.html',
  styleUrl: './dashboard.component.scss'
})
export class DashboardComponent implements OnInit {
  private readonly store = inject(Store);
  private readonly researchDetailBuilder = inject(EquityResearchDetailService);
  private readonly researchWorkspace = inject(ResearchWorkspaceService);
  private readonly authentication = inject(AUTHENTICATION);
  private readonly settingsStorage = inject(SettingsStorageService);
  private readonly intelligenceApi = inject(IntelligenceApiService);
  private readonly brokersApi = inject(BrokersApiService);
  private readonly route = inject(ActivatedRoute);

  readonly brokers = this.store.selectSignal(selectBrokers);
  readonly brokerInitiations = this.store.selectSignal(selectBrokerInitiations);
  readonly brokersLoading = this.store.selectSignal(selectBrokersLoading);
  readonly brokersError = this.store.selectSignal(selectBrokersError);
  readonly brokerSyncResults = this.store.selectSignal(selectBrokerSyncResults);
  readonly brokerSyncErrors = this.store.selectSignal(selectBrokerSyncErrors);
  readonly autoRefreshEnabled = this.store.selectSignal(selectBrokerAutoRefreshEnabled);
  readonly connectedBrokers = computed(() => this.brokers().filter(
    broker => broker.connectionStatus === 'CONNECTED'
  ));
  readonly summary = this.store.selectSignal(selectPortfolioSummary);
  readonly holdings = this.store.selectSignal(selectCalculatedHoldings);
  readonly portfolioEquityHoldings = computed(() =>
    this.holdings().filter(holding => (holding.assetType ?? 'Equity') === 'Equity')
  );
  readonly publishedCatalog = this.store.selectSignal(selectPublishedCatalog);
  readonly publishedRows = this.store.selectSignal(selectPublishedRows);
  readonly publishedRowsBatchId = this.store.selectSignal(selectPublishedRowsBatchId);
  readonly publishedRowsRequestedBatchId =
    this.store.selectSignal(selectPublishedRowsRequestedBatchId);
  readonly publishedRowsRequestedInstrumentKeys =
    this.store.selectSignal(selectPublishedRowsRequestedInstrumentKeys);
  readonly publishedRowsRequestedJevSettings =
    this.store.selectSignal(selectPublishedRowsRequestedJevSettings);
  readonly jevSettings = this.store.selectSignal(selectJevSettings);
  readonly publishedSnapshotLoading = this.store.selectSignal(selectSnapshotLoading);
  readonly publishedSnapshotError = this.store.selectSignal(selectSnapshotError);
  readonly currentPublishedRows = computed(() => {
    const catalogBatchId = this.publishedCatalog()?.batchId;
    const rowsBatchId = this.publishedRowsBatchId();
    return catalogBatchId && rowsBatchId && catalogBatchId !== rowsBatchId
      ? []
      : this.publishedRows();
  });
  readonly portfolioResearchPublishedAt = computed(() => {
    const timestamps = this.holdings()
      .map(holding =>
        holding.researchPublishedAt
        ?? holding.enrichment?.researchPublishedAt
        ?? null
      )
      .filter((value): value is string => !!value && value.trim().length > 0);
    if (timestamps.length === 0) {
      return null;
    }
    return timestamps.sort((left, right) => right.localeCompare(left))[0];
  });
  readonly portfolioTotalValue = computed(() => {
    const sync = this.selectedBrokerSync();
    return sync?.availableCash == null
      ? null
      : sync.portfolio.grossExposure + sync.availableCash;
  });
  readonly loading = this.store.selectSignal(selectPortfolioLoading);
  readonly error = this.store.selectSignal(selectPortfolioError);
  readonly selectedBrokerId = this.store.selectSignal(selectSelectedBrokerId);
  readonly brokerStorageConsent = signal(false);
  readonly brokerConsentLoading = signal(false);
  readonly brokerConsentError = signal<string | null>(null);
  readonly brokerAuthorizationChecking = signal(false);
  readonly brokerCallbackStatus = signal<'connected' | 'error' | null>(null);
  readonly brokerCallbackMessage = signal<string | null>(null);
  readonly brokerCredentialSaving = signal<ConfigurableBrokerId | null>(null);
  readonly brokerCredentialError = signal<string | null>(null);
  readonly brokerCredentialMessage = signal<string | null>(null);
  readonly brokerCredentialMaximumLength = BROKER_CREDENTIAL_MAX_LENGTH;
  readonly visibleBrokerCredentialFields = signal<ReadonlySet<string>>(new Set());
  readonly brokerCredentialForms: Record<
    ConfigurableBrokerId,
    FormRecord<FormControl<string>>
  > = {
    UPSTOX: this.createBrokerCredentialForm(BROKER_CONFIGURATION_DEFINITIONS.UPSTOX),
    ZERODHA: this.createBrokerCredentialForm(BROKER_CONFIGURATION_DEFINITIONS.ZERODHA),
    ANGEL_ONE: this.createBrokerCredentialForm(BROKER_CONFIGURATION_DEFINITIONS.ANGEL_ONE),
    DHAN: this.createBrokerCredentialForm(BROKER_CONFIGURATION_DEFINITIONS.DHAN)
  };
  private activeBrokerConsentScope: string | null = null;
  private publishedCatalogRequested = false;
  private lastPortfolioResearchRequest = '';
  private brokerConsentGeneration = 0;
  readonly selectedHoldingsTab = signal<HoldingsTab>('Equities');
  readonly holdingsTabs: readonly HoldingsTab[] = [
    'Equities',
    'Trading',
    'Mutual Funds',
    'F&O',
    'AI Thesis'
  ];
  readonly selectedBroker = computed(() => {
    const brokers = this.brokers();
    const selected = brokers.find(broker => broker.id === this.selectedBrokerId());
    if (selected?.connectionStatus === 'DISCONNECTING') {
      return selected;
    }
    return (selected?.connectionStatus === 'CONNECTED' ? selected : null)
      ?? brokers.find(broker => broker.connectionStatus === 'CONNECTED')
      ?? selected
      ?? brokers[0]
      ?? null;
  });
  readonly canConnectSelectedBroker = computed(() => {
    const broker = this.selectedBroker();
    return broker !== null
      && !this.brokerConsentLoading()
      && !this.brokerAuthorizationChecking()
      && !this.brokersLoading()
      && canInitiateBrokerConnection(broker, this.brokerStorageConsent());
  });
  readonly presentationState = computed<PortfolioPresentationState>(() => {
    const broker = this.selectedBroker();
    if (!broker) {
      return this.brokersLoading() ? 'loading' : 'disconnected';
    }
    if (broker.connectionStatus !== 'CONNECTED') {
      return this.brokersLoading() && this.brokers().length === 0
        ? 'loading'
        : 'disconnected';
    }
    return this.holdings().length > 0
      ? 'connected-holdings'
      : 'connected-empty';
  });
  readonly visibleBrokerCallbackMessage = computed(() => {
    if (
      this.brokerCallbackStatus() === 'connected'
      && (this.presentationState() === 'connected-empty'
        || this.presentationState() === 'connected-holdings')
    ) {
      return null;
    }
    return this.brokerCallbackMessage();
  });
  readonly selectedHoldings = computed(() => {
    const tab = this.selectedHoldingsTab();
    const assetType = this.assetTypeForTab(tab);
    return assetType === null
      ? []
      : this.holdings().filter(
          holding => (holding.assetType ?? 'Equity') === assetType
        );
  });
  readonly emptyHoldingsMessage = computed(() => {
    switch (this.selectedHoldingsTab()) {
      case 'Equities': {
        const status = this.selectedBrokerSync()?.feedDiagnostics.EQUITY?.status;
        if (status === 'ERROR' || status === 'UNAVAILABLE') {
          return 'Equity holdings could not be refreshed; check Refresh diagnostics.';
        }
        return 'No equity holdings were returned by the connected broker.';
      }
      case 'Trading':
        return 'The broker returned no open trading positions.';
      case 'Mutual Funds':
        return this.mutualFundStatusMessage()
          ?? 'Mutual-fund holdings have not been synchronized yet.';
      case 'F&O':
        return 'Options and futures are not separately classified by the connected broker yet.';
      case 'AI Thesis':
        return 'AI Thesis is paused.';
    }
  });
  readonly tableColumns = computed(() =>
    this.columnsForTab(this.selectedHoldingsTab())
  );
  private readonly historyCellRenderer =
    signal<TemplateRef<GghpDataTableCellContext<CalculatedHolding>> | null>(null);
  private readonly mutualFundDetailsRenderer =
    signal<TemplateRef<GghpDataTableDetailContext<BrokerMutualFundHolding>> | null>(null);
  @ViewChild('historyCellTemplate')
  set historyCellTemplate(
    template: TemplateRef<GghpDataTableCellContext<CalculatedHolding>> | undefined
  ) {
    this.historyCellRenderer.set(template ?? null);
  }
  @ViewChild('mutualFundDetailsTemplate')
  set mutualFundDetailsTemplate(
    template: TemplateRef<GghpDataTableDetailContext<BrokerMutualFundHolding>> | undefined
  ) {
    this.mutualFundDetailsRenderer.set(template ?? null);
  }
  readonly equityTableColumns = computed<readonly GghpDataTableColumn<CalculatedHolding>[]>(() => {
    const historyCellTemplate = this.historyCellRenderer();
    return EQUITY_COLUMNS.map(column => ({
      key: column.key,
      label: column.label,
      kind: column.kind,
      optional: column.optional,
      defaultVisible: column.defaultVisible ?? (column.optional ? false : true),
      value: holding => this.valueFor(holding, column.key),
      formatter: (_value, holding) => this.formatEquityPortfolioValue(holding, column),
      renderer: column.key === 'history' ? historyCellTemplate ?? undefined : undefined,
      sortable: column.sortable,
      sortValue: column.key === 'technicalScore'
        ? holding => {
            const score = this.holdingPositiveChecks(holding);
            return score === null ? null : score / 22;
          }
        : column.key === 'horizon'
          ? holding => this.horizonSortValue(holding)
          : holding => this.sortableValue(this.valueFor(holding, column.key)),
      compare: column.key === 'action'
        ? (left, right) => this.compareEquityActionRank(left, right)
        : undefined,
      defaultSortDirection: column.key === 'symbol' ? 'asc' : 'desc',
      filter: this.equityColumnFilter(column),
      preferredWidth: this.equityColumnWidth(column.key),
      minWidth: this.equityColumnMinWidth(column.key),
      maxWidth: this.equityColumnMaxWidth(column.key),
      dataAttribute: column.key === 'action'
        ? 'action'
        : column.key === 'gateReason'
          ? 'gate'
          : SIGNED_PERFORMANCE_COLUMNS.has(column.key)
            ? 'financial-sign'
            : undefined,
      tone: column.key === 'action'
        ? holding => this.actionTone(holding)
        : column.key === 'allocationPercentage'
          ? holding => this.portfolioWeightPercentage(holding) > 20
            ? 'warning'
            : 'muted'
        : column.key === 'gateReason'
          ? holding => this.gateTone(holding)
          : column.key === 'horizon'
            ? holding => this.actionTone(holding)
            : column.key === 'aiReview'
              ? holding => this.aiReviewTone(holding)
          : SIGNED_PERFORMANCE_COLUMNS.has(column.key)
            ? holding => this.financialSign(holding, column.key)
            : undefined,
      badges: column.key === 'symbol'
        ? holding => [
            ...(holding.exchange
              ? [{ label: holding.exchange, tone: 'muted' as const }]
              : []),
            ...(holding.fno ?? holding.enrichment?.fno
              ? [{ label: 'F&O', tone: 'gold' as const }]
              : [])
          ]
        : undefined,
      meter: column.key === 'technicalScore'
        ? holding => {
            const score = this.holdingPositiveChecks(holding);
            return score === null
              ? null
              : { value: score, max: 22, label: 'Technical score' };
          }
        : undefined
    }));
  });
  readonly equityDefaultSort: GghpDataTableSort = {
    key: 'action',
    direction: 'desc'
  };
  readonly mutualFundDefaultSort: GghpDataTableSort = {
    key: 'fund',
    direction: 'asc'
  };
  readonly mutualFundPageSizeOptions = [10, 25, 50, 100] as const;
  readonly expandedMutualFundKeys = signal<ReadonlySet<string>>(new Set());
  readonly equityPageSizeOptions = [10, 25, 50, 100] as const;
  readonly equityToolbarActions = computed<readonly GghpDataTableAction<CalculatedHolding>[]>(() => [
    {
      id: 'add-to-cart',
      label: this.addingToCart() ? 'Adding…' : 'Add to cart',
      placement: 'toolbar',
      variant: 'primary',
      disabled: this.addingToCart()
    }
  ]);
  readonly equityFooterActions: readonly GghpDataTableAction<CalculatedHolding>[] = [
    {
      id: 'copy-page',
      label: 'Copy page',
      placement: 'footer',
      disabled: context => context.pageRows.length === 0
    },
    {
      id: 'download-csv',
      label: 'Download CSV',
      placement: 'footer',
      disabled: context => context.filteredRows.length === 0
    }
  ];
  readonly holdingRowIdentity = (holding: CalculatedHolding): string =>
    this.holdingKey(holding);
  readonly holdingRowLabel = (holding: CalculatedHolding): string => holding.symbol;
  readonly holdingDetailsIdentity = (holding: CalculatedHolding): string =>
    this.holdingDetailsId(holding);
  readonly equitySelectionConfig = computed<GghpDataTableSelection<CalculatedHolding>>(() => ({
    selectedKeys: this.selectedHoldingKeys(),
    selectAllLabel: 'Select all filtered holdings',
    rowLabel: this.holdingRowLabel
  }));
  readonly page = signal(1);
  readonly pageSize = signal(10);
  readonly filtersExpanded = signal(false);
  readonly sort = signal<{ key: PortfolioColumnKey; direction: 1 | -1 }>({
    key: 'action',
    direction: -1
  });
  readonly columnFilters = signal<Partial<Record<PortfolioColumnKey, ColumnFilter>>>({});
  readonly selectedHoldingKeys = signal<ReadonlySet<string>>(new Set());
  readonly expandedHoldingKeys = signal<ReadonlySet<string>>(new Set());
  readonly openHistoryKey = signal<string | null>(null);
  readonly myHoldingDetailFields = MY_HOLDING_DETAIL_FIELDS;
  readonly cartMessage = signal<string | null>(null);
  readonly cartError = signal<string | null>(null);
  readonly emptyCartSelectionNotice = signal(false);
  readonly addingToCart = signal(false);
  readonly filteredHoldings = computed(() => {
    const columns = this.tableColumns();
    const filters = this.columnFilters();
    const rows = this.selectedHoldings().filter(holding =>
      columns.every(column => this.matchesColumnFilter(
        holding,
        column,
        filters[column.key]
      ))
    );
    const order = this.sort();
    return rows.sort((left, right) => this.compareHoldings(left, right, order));
  });
  readonly pageCount = computed(() =>
    Math.max(1, Math.ceil(this.filteredHoldings().length / this.pageSize()))
  );
  readonly displayedPage = computed(() => Math.min(this.page(), this.pageCount()));
  readonly pageHoldings = computed(() => {
    const start = (this.displayedPage() - 1) * this.pageSize();
    return this.filteredHoldings().slice(start, start + this.pageSize());
  });
  readonly selectedOnTab = computed(() => {
    const selected = this.selectedHoldingKeys();
    return this.selectedHoldings().filter(holding =>
      selected.has(this.holdingKey(holding))
    );
  });
  readonly selectedCount = computed(() => this.selectedOnTab().length);
  readonly allFilteredSelected = computed(() => {
    const rows = this.filteredHoldings();
    const selected = this.selectedHoldingKeys();
    return rows.length > 0 && rows.every(row => selected.has(this.holdingKey(row)));
  });
  readonly someFilteredSelected = computed(() => {
    const selected = this.selectedHoldingKeys();
    return this.filteredHoldings().some(row => selected.has(this.holdingKey(row)))
      && !this.allFilteredSelected();
  });
  readonly canAddSelectedToCart = computed(() =>
    ['Equities', 'Trading'].includes(this.selectedHoldingsTab())
      && this.selectedCount() > 0
      && !this.addingToCart()
  );
  readonly selectedBrokerSync = computed(() => {
    const broker = this.selectedBroker();
    return broker ? this.brokerSyncResults()[broker.id] ?? null : null;
  });
  readonly mutualFundHoldings = computed<BrokerMutualFundHolding[]>(() => {
    const sync = this.selectedBrokerSync();
    const holdings = sync?.mutualFundHoldings;
    const summaryHoldings = sync?.mutualFunds.holdings ?? [];
    if (holdings?.length
      || (holdings !== undefined
        && sync?.feedDiagnostics.MUTUAL_FUNDS?.status === 'SUCCESS'
        && summaryHoldings.length === 0)) {
      return holdings ?? [];
    }
    return summaryHoldings.map(holding => ({
      instrumentKey: holding.instrumentKey ?? holding.enrichment?.instrumentKey ?? null,
      folio: null,
      fund: holding.symbol,
      quantity: holding.quantity,
      averagePrice: holding.averageCost,
      lastPrice: holding.marketPrice,
      lastPriceDate: null,
      pnl: holding.profitLoss,
      pledgedQuantity: null,
      investedValue: Math.abs(holding.quantity * holding.averageCost),
      marketValue: holding.marketValue,
      returnPercentage: holding.returnPercentage,
      allocationPercentage: holding.allocationPercentage
    }));
  });
  readonly mutualFundStatusMessage = computed(() => {
    const sync = this.selectedBrokerSync();
    const status = sync?.feedDiagnostics.MUTUAL_FUNDS?.status;
    const hasSavedRows = this.mutualFundHoldings().length > 0;
    if (status === 'SUCCESS') {
      if (!Array.isArray(sync?.mutualFundHoldings) && !hasSavedRows) {
        return 'Mutual-fund holdings temporarily unavailable.';
      }
      return hasSavedRows
        ? 'Mutual-fund holdings refreshed.'
        : sync?.broker === 'UPSTOX'
          ? 'No mutual-fund holdings in this Upstox account.'
          : 'No mutual-fund holdings in this account.';
    }
    if (status === 'ERROR' || status === 'UNAVAILABLE') {
      return hasSavedRows
        ? 'Showing previously saved mutual-fund holdings.'
        : 'Mutual-fund holdings temporarily unavailable.';
    }
    if (status === 'UNSUPPORTED') {
      return 'Mutual-fund holdings are unsupported by this broker.';
    }
    return null;
  });
  readonly mutualFundStatusRole = computed(() => {
    const status = this.selectedBrokerSync()?.feedDiagnostics.MUTUAL_FUNDS?.status;
    return (status === 'ERROR' || status === 'UNAVAILABLE')
      && this.mutualFundHoldings().length === 0
      ? 'alert'
      : 'status';
  });
  readonly mutualFundTableColumns =
    computed<readonly GghpDataTableColumn<BrokerMutualFundHolding>[]>(() =>
      MUTUAL_FUND_COLUMNS.map(column => {
        const value = (holding: BrokerMutualFundHolding) =>
          this.mutualFundValue(holding, column.key);
        const isText = column.kind === 'text';
        return {
          key: column.key,
          label: column.label,
          kind: column.kind,
          value,
          formatter: cell => this.formatMutualFundValue(cell, column.kind),
          sortValue: holding => this.sortableValue(value(holding)),
          filter: column.filterable
            ? isText
              ? { type: 'text' as const, value: holding => value(holding) as string | null }
              : {
                  type: 'number' as const,
                  value: holding => this.numericValue(value(holding))
                }
            : undefined,
          dataAttribute: column.signed ? 'financial-sign' as const : undefined,
          tone: column.signed
            ? holding => this.mutualFundTone(this.mutualFundValue(holding, column.key))
            : undefined
        };
      })
    );
  readonly mutualFundExpandableConfig = computed(() => {
    const template = this.mutualFundDetailsRenderer();
    return template
      ? {
          template,
          expandedKeys: this.expandedMutualFundKeys(),
          rowLabel: (holding: BrokerMutualFundHolding) =>
            holding.fund ?? holding.instrumentKey ?? 'Mutual fund',
          detailsId: (holding: BrokerMutualFundHolding) =>
            `mutual-fund-details-${encodeURIComponent(this.mutualFundRowIdentity(holding))}`
        }
      : null;
  });
  readonly mutualFundRowIdentity = (holding: BrokerMutualFundHolding): string =>
    [holding.instrumentKey, holding.folio, holding.fund]
      .filter((value): value is string => !!value)
      .join('|')
      || JSON.stringify(holding);
  readonly selectedBrokerSyncError = computed(() => {
    const broker = this.selectedBroker();
    return broker ? this.brokerSyncErrors()[broker.id] ?? null : null;
  });
  readonly selectedBrokerHasLastGoodData = computed(() =>
    this.selectedBrokerSync()?.lastSuccessfulSyncAt !== null
      && this.selectedBrokerSync()?.lastSuccessfulSyncAt !== undefined
  );
  readonly canAutoRefresh = computed(() =>
    this.selectedBroker()?.connectionStatus === 'CONNECTED'
      && this.localStorageScopeKey() === 'local'
  );
  readonly autoRefreshStatus = computed(() => {
    if (!this.autoRefreshEnabled() || !this.canAutoRefresh()) {
      return null;
    }
    const result = this.selectedBrokerSync();
    this.autoRefreshClock();
    if (result && this.hasActiveRateLimitBackoff(result)) {
      if (this.isNightlySettlementWindow()) {
        return `Broker ledger locked (HTTP 423) — auto-refresh paused until ${
          this.formatClockAt(result.nextAutoRefreshAt)
        } IST`;
      }
      return 'Broker ledger locked (HTTP 423) — auto-refresh paused for 10m';
    }
    return this.isNightlySettlementWindow()
      ? 'Broker auto-refresh paused during nightly settlement (23:55–01:30 IST)'
      : null;
  });
  readonly canRequestPortfolioThesis = computed(() => {
    const sync = this.selectedBrokerSync();
    return this.holdings().length > 0
      || (sync?.availableCash != null && sync.availableCash > 0);
  });
  readonly portfolioThesisFeedback = signal<string | null>(null);
  readonly portfolioThesisError = signal<string | null>(null);
  readonly portfolioThesisLoading = signal(false);
  readonly portfolioThesisResponse = signal<PortfolioThesisResponse | null>(null);
  readonly portfolioThesisCartSuggestions = signal<PortfolioThesisCartSuggestion[]>([]);
  readonly portfolioThesisCartLoading = signal(false);
  readonly portfolioThesisCartAdding = signal(false);
  readonly portfolioThesisCartMessage = signal<string | null>(null);
  readonly portfolioThesisCartError = signal<string | null>(null);
  readonly hasReadyPortfolioThesisSuggestions = computed(() =>
    this.portfolioThesisCartSuggestions().some(
      suggestion => suggestion.status === 'ready'
    )
  );
  readonly canAddPortfolioThesisToCart = computed(() =>
    !this.portfolioThesisCartLoading()
      && !this.portfolioThesisCartAdding()
      && this.hasReadyPortfolioThesisSuggestions()
  );
  readonly portfolioThesisDialogOpen = signal(false);
  readonly portfolioThesisDialogReason = signal<string | null>(null);
  readonly portfolioThesisConfigurationId = signal<string | null>(null);
  readonly portfolioThesisSaveConsent = signal(false);
  readonly portfolioThesisApiKey = new FormControl('', {
    nonNullable: true,
    validators: [Validators.maxLength(16_384), Validators.pattern(/^[^\u0000-\u001F\u007F]*$/)]
  });
  readonly portfolioThesisModel = new FormControl('gemini-3.8-flash', {
    nonNullable: true,
    validators: [Validators.required, Validators.maxLength(200)]
  });
  private readonly autoRefreshClock = signal(Date.now());
  private readonly portfolioThesisCache = new Map<string, PortfolioThesisResponse>();
  private readonly portfolioThesisCartContext =
    signal<PortfolioThesisExecutionContext | null>(null);
  private portfolioThesisCartPreviewGeneration = 0;

  constructor() {
    effect(() => {
      const holdings = this.portfolioEquityHoldings();
      if (this.loading() || holdings.length === 0) {
        return;
      }

      const rows = this.currentPublishedRows();
      if (holdings.every(holding => this.findHoldingResearchRow(holding, rows))) {
        return;
      }

      const catalog = this.publishedCatalog();
      if (!catalog) {
        if (!this.publishedCatalogRequested && !this.publishedSnapshotLoading()) {
          this.publishedCatalogRequested = true;
          this.store.dispatch(loadPublishedCatalog());
        }
        return;
      }
      if (!['AVAILABLE', 'PARTIAL'].includes(catalog.status)) {
        return;
      }

      const instrumentKeys = [
        ...new Set(
          holdings
            .map(holding =>
              portfolioListingForHolding(holding, catalog.listings)?.instrumentKey ?? ''
            )
            .filter(Boolean)
            .map(normalizeResearchInstrumentKey)
        )
      ].sort();
      if (instrumentKeys.length === 0) {
        return;
      }
      const settings = this.jevSettings();
      const requestMatchesCachedState =
        this.publishedRowsRequestedBatchId() === catalog.batchId &&
        JSON.stringify(this.publishedRowsRequestedInstrumentKeys()) ===
          JSON.stringify(instrumentKeys) &&
        JSON.stringify(this.publishedRowsRequestedJevSettings()) === JSON.stringify(settings);
      if (requestMatchesCachedState || this.publishedSnapshotLoading()) {
        return;
      }

      const requestKey = JSON.stringify([catalog.batchId, instrumentKeys, settings]);
      if (requestKey === this.lastPortfolioResearchRequest) {
        return;
      }
      this.lastPortfolioResearchRequest = requestKey;
      this.store.dispatch(loadPublishedRows({ instrumentKeys, jevSettings: settings }));
    });
    effect(() => {
      const scopeKey = this.authenticatedStorageScopeKey();
      if (scopeKey === this.activeBrokerConsentScope) {
        return;
      }
      const previousScope = this.activeBrokerConsentScope;
      this.activeBrokerConsentScope = scopeKey;
      const generation = ++this.brokerConsentGeneration;
      if (previousScope !== null) {
        this.store.dispatch(setBrokerAutoRefreshEnabled({ enabled: false }));
      }
      this.brokerStorageConsent.set(false);
      this.brokerConsentError.set(null);
      this.brokerConsentLoading.set(scopeKey !== null);
      this.clearBrokerCredentialForms();
      this.brokerCredentialSaving.set(null);
      this.brokerCredentialError.set(null);
      this.brokerCredentialMessage.set(null);
      if (scopeKey !== null) {
        void this.loadBrokerConsent(scopeKey, generation);
      }
    });
    effect(onCleanup => {
      const broker = this.selectedBroker();
      if (!broker || broker.connectionStatus !== 'CONNECTED'
        || !this.canAutoRefresh()) {
        return;
      }
      if (!this.autoRefreshEnabled()) {
        return;
      }

      const brokerId = broker.id;
      const timer = window.setInterval(() => {
        this.autoRefreshClock.set(Date.now());
        const currentBroker = this.selectedBroker();
        if (
          currentBroker?.id !== brokerId
          || currentBroker.connectionStatus !== 'CONNECTED'
          || !this.canAutoRefresh()
          || this.brokersLoading()
          || !this.isNseMarketHours()
          || this.isNightlySettlementWindow()
          || !this.canStartAutomaticRefreshNow()
        ) {
          return;
        }
        this.store.dispatch(syncBroker({ broker: brokerId }));
      }, 60_000);
      onCleanup(() => window.clearInterval(timer));
    });
  }

  ngOnInit(): void {
    const callbackStatus = this.route.snapshot.queryParamMap.get('brokerConnection');
    const callbackBroker = this.route.snapshot.queryParamMap.get('broker');
    if (
      callbackBroker
      && ['UPSTOX', 'ZERODHA', 'ANGEL_ONE', 'DHAN'].includes(callbackBroker)
    ) {
      this.store.dispatch(setSelectedBroker({ broker: callbackBroker as BrokerId }));
    }
    if (callbackStatus === 'connected') {
      this.brokerCallbackStatus.set('connected');
      this.brokerCallbackMessage.set(
        'Broker authorization completed. Checking the current connection status with the backend.'
      );
    } else if (callbackStatus === 'error') {
      this.brokerCallbackStatus.set('error');
      this.brokerCallbackMessage.set(
        'Broker authorization did not complete. Review the backend status and diagnostics below.'
      );
    }
    this.store.dispatch(loadPortfolio());
    this.store.dispatch(loadBrokers());
  }

  selectBroker(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) {
      return;
    }
    const selected = this.brokers().find(
      broker => broker.id === target.value
    );
    if (selected?.id !== this.selectedBrokerId()) {
      this.clearBrokerCredentialForms();
      this.brokerCredentialError.set(null);
      this.brokerCredentialMessage.set(null);
    }
    if (selected) {
      this.store.dispatch(setSelectedBroker({ broker: selected.id }));
    }
  }

  async saveSelectedBrokerConfiguration(broker: BrokerDescriptor): Promise<void> {
    if (broker.configurationSaved) {
      return;
    }

    const scopeKey = this.authenticatedStorageScopeKey();
    const generation = this.brokerConsentGeneration;
    const form = this.brokerCredentialForms[broker.id];
    this.brokerCredentialError.set(null);
    this.brokerCredentialMessage.set(null);

    if (scopeKey !== 'local') {
      this.brokerCredentialError.set(
        'Broker credentials can only be saved in the loopback-only local application.'
      );
      return;
    }
    if (!this.brokerStorageConsent() || this.brokerConsentLoading()) {
      this.brokerCredentialError.set(
        'Grant and save explicit broker credential-storage consent in User Settings before saving credentials.'
      );
      return;
    }
    if (!broker.credentialStorageAvailable) {
      this.brokerCredentialError.set(
        'Encrypted credential storage is unavailable. Credentials were not sent.'
      );
      return;
    }

    form.markAllAsTouched();
    if (form.invalid) {
      this.brokerCredentialError.set(
        'Enter each required broker credential. Values cannot be blank or contain control characters.'
      );
      return;
    }

    this.brokerCredentialSaving.set(broker.id);
    try {
      let preferences: ApplicationPreferences;
      try {
        preferences = await this.settingsStorage.getPreferences();
      } catch {
        if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
          this.brokerCredentialError.set(
            'Could not verify broker consent in User Settings. Credentials were not sent.'
          );
        }
        return;
      }

      if (!this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        return;
      }
      if (!preferences.brokerCredentialStorageConsent) {
        this.brokerStorageConsent.set(false);
        this.brokerCredentialError.set(
          'Explicit broker credential-storage consent is required in User Settings. Credentials were not sent.'
        );
        return;
      }
      if (this.selectedBroker()?.id !== broker.id || form.invalid) {
        this.brokerCredentialError.set(
          'Broker selection or credential fields changed. Credentials were not sent.'
        );
        return;
      }

      try {
        await firstValueFrom(
          this.brokersApi.saveConfiguration(
            broker.id,
            form.getRawValue(),
            true
          )
        );
      } catch {
        if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
          this.brokerCredentialError.set(
            'Broker credentials could not be saved to the encrypted vault.'
          );
        }
        return;
      }

      if (!this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        return;
      }
      this.clearBrokerCredentialForms();
      this.brokerCredentialMessage.set(
        `${broker.displayName} credentials were saved to the encrypted local vault.`
      );
      this.store.dispatch(loadBrokers());
    } finally {
      if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        this.brokerCredentialSaving.set(null);
      }
    }
  }

  async connectSelectedBroker(): Promise<void> {
    const broker = this.selectedBroker();
    const scopeKey = this.authenticatedStorageScopeKey();
    const generation = this.brokerConsentGeneration;
    if (
      broker === null
      || scopeKey === null
      || this.brokerAuthorizationChecking()
      || !canInitiateBrokerConnection(broker, this.brokerStorageConsent())
    ) {
      return;
    }

    this.brokerAuthorizationChecking.set(true);
    this.brokerConsentError.set(null);
    try {
      const preferences = await this.settingsStorage.getPreferences();
      if (!this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        return;
      }
      if (!preferences.brokerCredentialStorageConsent) {
        this.brokerStorageConsent.set(false);
        this.brokerConsentError.set(
          'Explicit broker credential-storage consent is required in User Settings.'
        );
        return;
      }
      this.store.dispatch(initiateBrokerConnection({
        broker: broker.id,
        consentToStoreCredentials: true
      }));
    } catch {
      if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        this.brokerConsentError.set(
          'Could not verify broker consent in User Settings. No authorization was started.'
        );
      }
    } finally {
      this.brokerAuthorizationChecking.set(false);
    }
  }

  refreshBroker(manual = true): void {
    const broker = this.selectedBroker();
    if (broker?.connectionStatus === 'CONNECTED' && !this.brokersLoading()) {
      this.store.dispatch(syncBroker({
        broker: broker.id,
        manual,
        requestedAt: manual ? new Date().toISOString() : undefined
      }));
    }
  }

  setAutoRefresh(event: Event): void {
    const target = event.target;
    if (target instanceof HTMLInputElement) {
      const enabled = target.checked && this.canAutoRefresh();
      this.store.dispatch(setBrokerAutoRefreshEnabled({ enabled }));
      if (
        enabled
        && !this.brokersLoading()
        && !this.isNightlySettlementWindow()
        && !this.hasActiveRateLimitBackoff(this.selectedBrokerSync())
      ) {
        this.refreshBroker(false);
      }
    }
  }

  disconnectSelectedBroker(): void {
    const broker = this.selectedBroker();
    if (
      broker
      && ['CONNECTED', 'EXPIRED'].includes(broker.connectionStatus)
      && !this.brokersLoading()
    ) {
      this.store.dispatch(disconnectBroker({
        broker: broker.id,
        previousStatus: broker.connectionStatus
      }));
    }
  }

  selectHoldingsTab(tab: HoldingsTab): void {
    this.selectedHoldingsTab.set(tab);
    this.page.set(1);
  }

  toggleColumnFilters(): void {
    this.filtersExpanded.update(expanded => !expanded);
  }

  clearColumnFilters(): void {
    this.columnFilters.set({});
    this.page.set(1);
  }

  sortBy(column: PortfolioColumn): void {
    if (column.sortable === false) {
      return;
    }
    this.sort.update(current => ({
      key: column.key,
      direction: current.key === column.key
        ? current.direction === 1 ? -1 : 1
        : column.key === 'symbol' ? 1 : -1
    }));
  }

  financialSign(
    holding: CalculatedHolding,
    key: PortfolioColumnKey
  ): 'positive' | 'negative' | 'neutral' | 'warning' | null {
    if (key === 'rsi') {
      const value = this.valueFor(holding, key);
      if (typeof value !== 'number' || !Number.isFinite(value)) {
        return null;
      }
      return value >= 50 && value <= 70
        ? 'positive'
        : value > 75 || value < 35 ? 'negative' : 'warning';
    }
    if (key === 'volume') {
      return this.valueFor(holding, key) === null ? null : 'neutral';
    }
    if (!SIGNED_PERFORMANCE_COLUMNS.has(key)) {
      return null;
    }
    const value = this.valueFor(holding, key);
    if (typeof value !== 'number' || !Number.isFinite(value)) {
      return 'neutral';
    }
    return value > 0 ? 'positive' : value < 0 ? 'negative' : 'neutral';
  }

  isSortedBy(column: PortfolioColumn): boolean {
    return this.sort().key === column.key;
  }

  sortIndicator(column: PortfolioColumn): string {
    if (!this.isSortedBy(column)) {
      return '';
    }
    return this.sort().direction === 1 ? 'ascending' : 'descending';
  }

  filterText(column: PortfolioColumn, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLInputElement) {
      this.updateColumnFilter(column.key, 'text', target.value);
    }
  }

  filterBound(column: PortfolioColumn, bound: FilterBound, event: Event): void {
    const target = event.target;
    if (target instanceof HTMLInputElement) {
      this.updateColumnFilter(column.key, bound, target.value);
    }
  }

  setPageSize(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) {
      return;
    }
    const value = Number(target.value);
    if ([10, 25, 50, 100].includes(value)) {
      this.pageSize.set(value);
      this.page.set(1);
    }
  }

  changePage(delta: number): void {
    this.page.update(current =>
      Math.max(1, Math.min(this.pageCount(), current + delta))
    );
  }

  pageRangeStart(): number {
    return this.filteredHoldings().length === 0
      ? 0
      : (this.displayedPage() - 1) * this.pageSize() + 1;
  }

  pageRangeEnd(): number {
    return Math.min(
      this.displayedPage() * this.pageSize(),
      this.filteredHoldings().length
    );
  }

  toggleFilteredSelection(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const keys = this.filteredHoldings().map(holding => this.holdingKey(holding));
    this.selectedHoldingKeys.update(current => {
      const next = new Set(current);
      for (const key of keys) {
        if (target.checked) {
          next.add(key);
        } else {
          next.delete(key);
        }
      }
      return next;
    });
  }

  toggleHoldingSelection(holding: CalculatedHolding, event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const key = this.holdingKey(holding);
    this.selectedHoldingKeys.update(current => {
      const next = new Set(current);
      if (target.checked) {
        next.add(key);
      } else {
        next.delete(key);
      }
      return next;
    });
  }

  isHoldingSelected(holding: CalculatedHolding): boolean {
    return this.selectedHoldingKeys().has(this.holdingKey(holding));
  }

  isHoldingExpanded(holding: CalculatedHolding): boolean {
    return this.expandedHoldingKeys().has(this.holdingKey(holding));
  }

  toggleHoldingExpansion(holding: CalculatedHolding): void {
    const key = this.holdingKey(holding);
    this.expandedHoldingKeys.update(current => {
      const next = new Set(current);
      if (next.has(key)) {
        next.delete(key);
      } else {
        next.add(key);
      }
      return next;
    });
  }

  holdingResearchDetailGroups(holding: CalculatedHolding): readonly ScannerDetailGroup[] | null {
    const publishedRow = this.holdingPublishedResearch(holding);
    return publishedRow
      ? this.researchDetailBuilder.scannerDetailGroups(
          publishedRow,
          this.jevSettings(),
          EQUITY_JEV_RULE_CONTROLS,
        )
      : null;
  }

  holdingDetailTone(
    holding: CalculatedHolding,
    field: HoldingDetailField
  ): string | null {
    if (field.key === 'action') {
      return this.actionTone(holding);
    }
    if (field.key === 'gateReason') {
      return this.gateTone(holding);
    }
    if (field.key === 'allocationPercentage') {
      return this.portfolioWeightPercentage(holding) > 20 ? 'warning' : 'muted';
    }
    if (field.key === 'profitLoss' || field.key === 'returnPercentage') {
      return this.financialSign(holding, field.key);
    }
    return null;
  }



  holdingResearchStatus(holding: CalculatedHolding): string | null {
    return holding.researchStatus ?? holding.enrichment?.researchStatus ?? null;
  }

  formatPortfolioTimestamp(value: string): string {
    return this.formatSyncAt(value);
  }

  formatHoldingDetailValue(holding: CalculatedHolding, field: HoldingDetailField): string {
    return this.valueFor(holding, field.key) === null
      ? '—'
      : this.formatPortfolioValue(holding, field);
  }









  private holdingPublishedResearch(
    holding: CalculatedHolding
  ): PublishedEquityScannerRow | null {
    const listing = portfolioListingForHolding(
      holding,
      this.publishedCatalog()?.listings ?? []
    );
    return findPublishedResearchForHolding(
      holding,
      listing,
      this.currentPublishedRows()
    );
  }

  private findHoldingResearchRow(
    holding: CalculatedHolding,
    rows: readonly PublishedEquityScannerRow[]
  ): PublishedEquityScannerRow | null {
    const listing = portfolioListingForHolding(
      holding,
      this.publishedCatalog()?.listings ?? []
    );
    return findPublishedResearchForHolding(holding, listing, rows);
  }









  private researchList(
    value: Record<string, unknown>,
    ...keys: string[]
  ): unknown[] {
    for (const key of keys) {
      const items = value[key];
      if (Array.isArray(items)) {
        return items;
      }
    }
    return [];
  }

  private researchValue(
    value: Record<string, unknown> | unknown,
    aliases: readonly string[]
  ): unknown {
    if (value === null || typeof value !== 'object' || Array.isArray(value)) {
      return null;
    }
    const record = value as Record<string, unknown>;
    const values = record['values'];
    const nested = values !== null && typeof values === 'object' && !Array.isArray(values)
      ? values as Record<string, unknown>
      : null;
    for (const source of [nested, record]) {
      for (const alias of aliases) {
        const candidate = source?.[alias];
        if (candidate !== null && candidate !== undefined) {
          return candidate;
        }
      }
    }
    if (aliases[0] === 'recent_headlines' || aliases[0] === 'headlines') {
      const headlines = this.researchList(record, ...aliases);
      return headlines.length > 0 ? headlines : null;
    }
    return null;
  }

  private researchNumber(
    value: Record<string, unknown> | null | undefined,
    aliases: readonly string[]
  ): number | null {
    const candidate = this.researchValue(value, aliases);
    if (typeof candidate !== 'number' || !Number.isFinite(candidate)) {
      return null;
    }
    return candidate;
  }



  private formatDetailCurrency(value: number): string {
    const formatted = new Intl.NumberFormat('en-US', {
      style: 'currency',
      currency: 'INR',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2
    }).format(Math.abs(value));
    return value < 0 ? formatted.replace('₹', '₹-') : formatted;
  }

  holdingDetailsId(holding: CalculatedHolding): string {
    return `portfolio-holding-details-${encodeURIComponent(this.holdingKey(holding))}`;
  }

  async addSelectedToCart(): Promise<void> {
    const selected = this.selectedOnTab();
    if (!['Equities', 'Trading'].includes(this.selectedHoldingsTab())) {
      return;
    }
    if (selected.length === 0) {
      this.emptyCartSelectionNotice.set(true);
      return;
    }
    this.emptyCartSelectionNotice.set(false);
    this.addingToCart.set(true);
    this.cartMessage.set(null);
    this.cartError.set(null);
    try {
      const result = await this.researchWorkspace.addPortfolioHoldings(selected);
      this.cartMessage.set(
        result.result.added > 0
          ? `${result.result.added} holding${result.result.added === 1 ? '' : 's'} added to Cart as research-only rows. Existing Cart quantities were preserved.`
          : 'No new holdings were added. Matching Cart rows were already present.'
      );
    } catch (error) {
      this.cartError.set(
        error instanceof Error
          ? `Could not add portfolio holdings to Cart: ${error.message}`
          : 'Could not add portfolio holdings to Cart.'
      );
    } finally {
      this.addingToCart.set(false);
    }
  }

  updateTableSelection(keys: ReadonlySet<string>): void {
    this.selectedHoldingKeys.set(keys);
  }

  dismissEmptyCartSelectionNotice(): void {
    this.emptyCartSelectionNotice.set(false);
  }

  updateExpandedHoldings(keys: ReadonlySet<string>): void {
    this.expandedHoldingKeys.set(keys);
  }

  updateExpandedMutualFunds(keys: ReadonlySet<string>): void {
    this.expandedMutualFundKeys.set(keys);
  }

  hasAvailableHistory(holding: CalculatedHolding): boolean {
    return this.historicalPeriodValues(holding).some(period => period.value !== null);
  }

  historicalPeriodValues(
    holding: CalculatedHolding
  ): readonly { label: string; value: number | null }[] {
    const features = holding.enrichment?.details?.features;
    const period = (aliases: readonly string[]) =>
      this.researchNumber(features, aliases);
    return [
      { label: '1W', value: period(['return_1w_pct', 'one_week_return_pct', 'return_7d_pct']) },
      { label: '1M', value: holding.oneMonthChangePercentage
        ?? holding.enrichment?.oneMonthChangePercentage
        ?? period(['return_1m_pct', 'one_month_return_pct']) },
      { label: '3M', value: holding.threeMonthChangePercentage
        ?? holding.enrichment?.threeMonthChangePercentage
        ?? period(['return_3m_pct', 'three_month_return_pct']) },
      { label: '6M', value: period(['return_6m_pct', 'six_month_return_pct', 'return_6month_pct']) },
      { label: '1Y', value: period(['return_1y_pct', 'one_year_return_pct', 'return_12m_pct']) },
      { label: '3Y', value: period(['return_3y_pct', 'three_year_return_pct', 'return_36m_pct']) },
      { label: '5Y', value: period(['return_5y_pct', 'five_year_return_pct', 'return_60m_pct']) }
    ];
  }

  formatHistoryValue(value: number): string {
    if (!Number.isFinite(value)) {
      return 'N/A';
    }
    const formatted = `${Math.abs(value).toFixed(2)}%`;
    return value > 0 ? `+${formatted}` : value < 0 ? `-${formatted}` : '0.00%';
  }

  toggleHistory(holding: CalculatedHolding, event: Event): void {
    event.stopPropagation();
    const key = this.holdingKey(holding);
    this.openHistoryKey.set(this.openHistoryKey() === key ? null : key);
  }

  openHistory(holding: CalculatedHolding): void {
    this.openHistoryKey.set(this.holdingKey(holding));
  }

  closeHistory(): void {
    this.openHistoryKey.set(null);
  }

  @HostListener('document:keydown.escape')
  onHistoryEscape(): void {
    this.closeHistory();
  }

  @HostListener('document:pointerdown', ['$event'])
  onHistoryOutsidePointer(event: PointerEvent): void {
    const target = event.target;
    if (target instanceof Element && !target.closest('.history-popover-shell')) {
      this.closeHistory();
    }
  }

  handleEquityTableAction(event: GghpDataTableActionEvent<CalculatedHolding>): void {
    const columns = this.equityColumnsForTable(event.columns);
    switch (event.actionId) {
      case 'add-to-cart':
        void this.addSelectedToCart();
        break;
      case 'copy-page':
        void this.copyPortfolioRows(event.pageRows, columns);
        break;
      case 'download-csv':
        this.downloadPortfolioRows(event.filteredRows, columns);
        break;
    }
  }

  portfolioCsv(): string {
    const columns = this.selectedHoldingsTab() === 'Equities'
      ? EQUITY_COLUMNS.filter(column => !column.optional)
      : this.tableColumns();
    return this.portfolioCsvFor(this.filteredHoldings(), columns);
  }

  private portfolioCsvFor(
    rows: readonly CalculatedHolding[],
    columns: readonly PortfolioColumn[]
  ): string {
    const csvRows = [
      columns.map(column => this.csvCell(column.label)).join(','),
      ...rows.map(holding =>
        columns.map(column =>
          this.csvCell(this.csvValue(this.valueFor(holding, column.key)))
        ).join(',')
      )
    ];
    return csvRows.join('\r\n');
  }

  downloadPortfolioCsv(): void {
    this.downloadPortfolioRows(this.filteredHoldings(), this.tableColumns());
  }

  private downloadPortfolioRows(
    rows: readonly CalculatedHolding[],
    columns: readonly PortfolioColumn[]
  ): void {
    const anchor = document.createElement('a');
    let url: string | null = null;
    this.cartError.set(null);
    try {
      const csv = this.portfolioCsvFor(rows, columns);
      const blob = new Blob([`\ufeff${csv}`], { type: 'text/csv;charset=utf-8' });
      url = URL.createObjectURL(blob);
      anchor.href = url;
      anchor.download = `investiq-portfolio-${this.selectedHoldingsTab().toLowerCase().replaceAll(' ', '-')}.csv`;
      document.body.appendChild(anchor);
      anchor.click();
    } catch (error) {
      this.cartError.set(
        error instanceof Error
          ? `Could not download the portfolio CSV: ${error.message}`
          : 'Could not download the portfolio CSV.'
      );
    } finally {
      anchor.remove();
      if (url !== null) {
        URL.revokeObjectURL(url);
      }
    }
  }

  async copyPortfolioPage(): Promise<void> {
    await this.copyPortfolioRows(this.pageHoldings(), this.tableColumns());
  }

  private async copyPortfolioRows(
    rows: readonly CalculatedHolding[],
    columns: readonly PortfolioColumn[]
  ): Promise<void> {
    const content = [
      columns.map(column => column.label).join('\t'),
      ...rows.map(holding =>
        columns.map(column => this.csvValue(this.valueFor(holding, column.key))).join('\t')
      )
    ].join('\n');
    try {
      if (typeof navigator.clipboard?.writeText === 'function') {
        try {
          await navigator.clipboard.writeText(content);
        } catch {
          this.copyUsingDocument(content);
        }
      } else {
        this.copyUsingDocument(content);
      }
      this.cartMessage.set('Current portfolio page copied.');
      this.cartError.set(null);
    } catch (error) {
      this.cartError.set(
        error instanceof Error
          ? `Could not copy the current portfolio page: ${error.message}`
          : 'Could not copy the current portfolio page.'
      );
    }
  }

  formatPortfolioValue(holding: CalculatedHolding, column: PortfolioColumn): string {
    const value = this.valueFor(holding, column.key);
    if (value === null) {
      return column.key === 'technicalScore'
        ? 'Unavailable'
        : column.key === 'strength' ? '—/22' : '—';
    }
    if (column.kind === 'currency' && typeof value === 'number') {
      return new Intl.NumberFormat('en-IN', {
        style: 'currency',
        currency: 'INR',
        minimumFractionDigits: 2,
        maximumFractionDigits: 2
      }).format(value);
    }
    if (column.kind === 'percent' && typeof value === 'number') {
      if (!column.signed) {
        return `${value.toFixed(2)}%`;
      }
      const formatted = `${Math.abs(value).toFixed(2)}%`;
      return value > 0 ? `+${formatted}` : value < 0 ? `-${formatted}` : formatted;
    }
    if (column.key === 'rsi' && typeof value === 'number') {
      return value.toFixed(2);
    }
    if (column.key === 'volume' && typeof value === 'number') {
      return `${value.toFixed(2)}x`;
    }
    if (column.kind === 'number' && typeof value === 'number') {
      return new Intl.NumberFormat('en-IN', { maximumFractionDigits: 4 }).format(value);
    }
    return String(value);
  }

  returnTint(holding: CalculatedHolding): ReturnTint {
    if (this.selectedHoldingsTab() !== 'Mutual Funds') {
      return null;
    }
    const value = holding.returnPercentage;
    if (!Number.isFinite(value) || value === 0) {
      return 'neutral';
    }
    if (value >= 20) {
      return 'strong-gain';
    }
    if (value > 5) {
      return 'gain';
    }
    if (value > 0) {
      return 'small-gain';
    }
    if (value <= -20) {
      return 'strong-loss';
    }
    return value < -5 ? 'loss' : 'small-loss';
  }

  private formatEquityPortfolioValue(
    holding: CalculatedHolding,
    column: PortfolioColumn
  ): string {
    const value = this.valueFor(holding, column.key);
    if (value === null) {
      return '—';
    }
    if (column.key === 'allocationPercentage' && typeof value === 'number') {
      return `${value.toFixed(1)}%`;
    }
    const formatted = this.formatPortfolioValue(holding, column);
    return column.key === 'profitLoss' && typeof value === 'number' && value > 0
      ? `+${formatted}`
      : formatted;
  }

  brokerSyncDiagnostics(): string | null {
    const result = this.selectedBrokerSync();
    if (!result) {
      return null;
    }
    if (result.lastSuccessfulSyncAt) {
      return `Last synced: ${this.formatSyncAt(result.lastSuccessfulSyncAt)}`;
    }
    return result.attemptedAt
      ? `Last attempt: ${this.formatSyncAt(result.attemptedAt)}`
      : null;
  }

  private formatSyncAt(value: string): string {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) {
      return value;
    }
    return `${date.toLocaleString('en-IN', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false
    })} IST`;
  }

  private formatClockAt(value: string): string {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) {
      return value;
    }
    return new Intl.DateTimeFormat('en-IN', {
      timeZone: 'Asia/Kolkata',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false
    }).format(date);
  }

  private hasActiveRateLimitBackoff(
    result: BrokerSyncResponse | null
  ): boolean {
    const retryAt = result ? Date.parse(result.nextAutoRefreshAt) : Number.NaN;
    return Number.isFinite(retryAt)
      && Date.now() < retryAt
      && Object.values(result?.feedDiagnostics ?? {}).some(diagnostic =>
        diagnostic?.httpStatus === 423
        && (diagnostic.status === 'ERROR' || diagnostic.status === 'UNAVAILABLE')
      );
  }

  private canStartAutomaticRefreshNow(): boolean {
    if (this.hasActiveRateLimitBackoff(this.selectedBrokerSync())) {
      return false;
    }
    const attemptedAt = this.selectedBrokerSync()?.attemptedAt;
    const attemptedTime = attemptedAt ? Date.parse(attemptedAt) : Number.NaN;
    return !Number.isFinite(attemptedTime)
      || Date.now() - attemptedTime >= 60_000;
  }

  brokerAccountLabel(): string | null {
    const identity = this.selectedBrokerSync()?.accountIdentity;
    if (!identity) {
      return null;
    }
    const accountName = identity.displayName?.trim();
    const identifier = identity.identifier?.trim();
    const maskedIdentifier = identifier
      ? `Account ****${identifier.slice(-4)}`
      : null;
    return [accountName, maskedIdentifier].filter(Boolean).join(' · ') || null;
  }

  brokerFeedDiagnostics(): Array<{
    label: string;
    status: string;
    message: string;
    lastSuccessfulAt: string | null;
  }> {
    const diagnostics = this.selectedBrokerSync()?.feedDiagnostics;
    if (!diagnostics) {
      return [];
    }
    const labels: Readonly<Record<string, string>> = {
      CASH: 'Cash',
      TRADING: 'Trading positions',
      EQUITY: 'Equity holdings',
      MUTUAL_FUNDS: 'Mutual-fund holdings',
      ACCOUNT_PROFILE: 'Account identity'
    };
    return Object.entries(diagnostics).map(([feed, diagnostic]) => ({
      label: labels[feed] ?? feed,
      status: diagnostic?.status ?? 'UNAVAILABLE',
      message: diagnostic?.message ?? 'No feed diagnostic is available.',
      lastSuccessfulAt: diagnostic?.lastSuccessfulAt ?? null
    }));
  }

  requestPortfolioThesis(): void {
    this.selectHoldingsTab('AI Thesis');
  }

  useGeminiOnce(): void {
    const apiKey = this.portfolioThesisApiKey.value.trim();
    const model = this.portfolioThesisModel.value.trim();
    if (!apiKey || this.portfolioThesisApiKey.invalid || this.portfolioThesisModel.invalid) {
      this.portfolioThesisApiKey.markAsTouched();
      this.portfolioThesisModel.markAsTouched();
      this.portfolioThesisError.set('Enter a valid Gemini API key and model.');
      return;
    }
    const configurationId = this.portfolioThesisConfigurationId() ?? 'one-time';
    this.closePortfolioThesisDialog();
    void this.runPortfolioThesis(
      this.buildPortfolioThesisContext(),
      model,
      configurationId,
      apiKey
    );
  }

  async saveGeminiKeyAndRun(): Promise<void> {
    const apiKey = this.portfolioThesisApiKey.value.trim();
    const model = this.portfolioThesisModel.value.trim();
    if (!apiKey || this.portfolioThesisApiKey.invalid || this.portfolioThesisModel.invalid) {
      this.portfolioThesisApiKey.markAsTouched();
      this.portfolioThesisModel.markAsTouched();
      this.portfolioThesisError.set('Enter a valid Gemini API key and model.');
      return;
    }
    if (!this.portfolioThesisSaveConsent()) {
      this.portfolioThesisError.set(
        'Explicit consent is required before saving this key in the encrypted local vault.'
      );
      return;
    }
    if (!this.canPersistAiCredentials()) {
      this.portfolioThesisError.set(
        'Encrypted AI credential storage is available only in local mode with the vault enabled.'
      );
      return;
    }
    const scopeKey = this.localStorageScopeKey();
    if (scopeKey !== 'local') {
      this.portfolioThesisError.set(
        'AI credentials can be saved only in the verified local storage scope.'
      );
      return;
    }
    this.portfolioThesisLoading.set(true);
    this.portfolioThesisError.set(null);
    try {
      const preferences = await this.settingsStorage.getPreferences();
      const existing = (preferences.aiProviderProfiles ?? [])
        .find(profile => profile.providerId === 'GEMINI');
      const profileId = existing?.id ?? this.createAiConfigurationId();
      if (!profileId) {
        this.portfolioThesisError.set(
          'Secure random identifiers are unavailable in this browser.'
        );
        return;
      }
      const profile: AiProviderProfilePreference = {
        id: profileId,
        providerId: 'GEMINI',
        name: 'Gemini',
        model,
        baseUrl: ''
      };
      const profiles = [
        ...(preferences.aiProviderProfiles ?? []).filter(item => item.id !== profileId),
        profile
      ];
      const nextPreferences = {
        ...preferences,
        brokerCredentialStorageConsent: true,
        aiProviderProfiles: profiles,
        activeAiProviderProfileId: preferences.activeAiProviderProfileId ?? profileId
      };
      await this.settingsStorage.savePreferences(nextPreferences, scopeKey);
      await firstValueFrom(this.intelligenceApi.saveCredential({
        configurationId: profileId,
        providerId: 'GEMINI',
        apiKey,
        consentToStoreCredentials: true
      }));
      this.closePortfolioThesisDialog();
      await this.runPortfolioThesis(
        this.buildPortfolioThesisContext(),
        model,
        profileId
      );
    } catch {
      this.portfolioThesisError.set(
        'Could not save the Gemini key or run the Portfolio AI Thesis.'
      );
    } finally {
      this.portfolioThesisApiKey.reset('');
      this.portfolioThesisLoading.set(false);
    }
  }

  closePortfolioThesisDialog(): void {
    this.portfolioThesisDialogOpen.set(false);
    this.portfolioThesisApiKey.reset('');
    this.portfolioThesisSaveConsent.set(false);
    this.portfolioThesisDialogReason.set(null);
    this.portfolioThesisConfigurationId.set(null);
  }

  setPortfolioThesisSaveConsent(event: Event): void {
    if (event.target instanceof HTMLInputElement) {
      this.portfolioThesisSaveConsent.set(event.target.checked);
    }
  }

  canPersistAiCredentials(): boolean {
    return this.localStorageScopeKey() === 'local'
      && this.brokers().some(broker => broker.credentialStorageAvailable);
  }

  private openPortfolioThesisDialog(
    reason: string,
    profile?: AiProviderProfilePreference
  ): void {
    this.portfolioThesisDialogReason.set(reason);
    this.portfolioThesisConfigurationId.set(profile?.id ?? null);
    this.portfolioThesisModel.setValue(profile?.model ?? 'gemini-3.8-flash');
    this.portfolioThesisApiKey.reset('');
    this.portfolioThesisSaveConsent.set(false);
    this.portfolioThesisDialogOpen.set(true);
  }

  private async runPortfolioThesis(
    context: PortfolioThesisExecutionContext,
    model: string,
    configurationId: string,
    apiKey?: string
  ): Promise<void> {
    this.portfolioThesisLoading.set(true);
    this.portfolioThesisError.set(null);
    this.portfolioThesisFeedback.set(null);
    this.portfolioThesisResponse.set(null);
    this.portfolioThesisCartContext.set(null);
    this.portfolioThesisCartSuggestions.set([]);
    this.portfolioThesisCartPreviewGeneration++;
    this.portfolioThesisCartLoading.set(false);
    this.portfolioThesisCartMessage.set(null);
    this.portfolioThesisCartError.set(null);
    try {
      const cacheKey = await this.portfolioThesisCacheKey(
        context.payload,
        model,
        configurationId,
        apiKey
      );
      if (context.storageScope !== this.localStorageScopeKey()) {
        this.portfolioThesisError.set(
          'The verified account changed. Run Portfolio AI Thesis again in the active local session.'
        );
        return;
      }
      const cached = cacheKey === null
        ? undefined
        : this.portfolioThesisCache.get(cacheKey);
      if (cached) {
        this.portfolioThesisResponse.set(cached);
        this.portfolioThesisCartContext.set(context);
        await this.refreshPortfolioThesisCartSuggestions(context, cached);
        this.portfolioThesisFeedback.set('Portfolio AI Thesis loaded from this session cache.');
        return;
      }
      const response = await firstValueFrom(this.intelligenceApi.portfolioThesis({
        ...(configurationId === 'one-time' ? {} : { configurationId }),
        providerId: 'GEMINI',
        model,
        ...(apiKey ? { apiKey } : {}),
        portfolioPayload: context.payload
      }));
      if (context.storageScope !== this.localStorageScopeKey()) {
        this.portfolioThesisError.set(
          'The verified account changed. Run Portfolio AI Thesis again in the active local session.'
        );
        return;
      }
      if (cacheKey !== null) {
        this.portfolioThesisCache.set(cacheKey, response);
      }
      this.portfolioThesisResponse.set(response);
      this.portfolioThesisCartContext.set(context);
      await this.refreshPortfolioThesisCartSuggestions(context, response);
      this.portfolioThesisFeedback.set('Portfolio AI Thesis completed.');
    } catch {
      this.portfolioThesisError.set(
        'Portfolio AI Thesis could not be completed. Check the key, model, and provider status.'
      );
    } finally {
      if (apiKey) {
        this.portfolioThesisApiKey.reset('');
      }
      this.portfolioThesisLoading.set(false);
    }
  }

  private buildPortfolioThesisContext(): PortfolioThesisExecutionContext {
    const allHoldings = this.holdings();
    const equityHoldings = allHoldings.filter(holding =>
      holding.assetType === undefined || holding.assetType === 'Equity'
    );
    const tradingPositions = allHoldings.filter(
      holding => holding.assetType === 'Trading'
    );
    const mutualFunds = allHoldings.filter(
      holding => holding.assetType === 'Mutual fund'
    );
    const summary = this.summary();
    const sync = this.selectedBrokerSync();
    const availableCash = sync?.availableCash ?? null;
    const totalPortfolioValue = availableCash === null
      ? null
      : summary.grossExposure + availableCash;
    const gaps = [
      'Sector classification and scanner research are unavailable in the Java portfolio snapshot.',
      'Derivatives holdings and provider-specific research are unavailable unless included in a synchronized snapshot.'
    ];
    if (sync === null) {
      gaps.push('No broker snapshot is available for this review.');
    }
    const payload = {
      holdings: equityHoldings.map(holding => this.thesisHolding(holding)),
      trading_positions: tradingPositions.map(holding => this.thesisHolding(holding)),
      mutual_funds: mutualFunds.map(holding => this.thesisHolding(holding)),
      available_cash: availableCash,
      total_portfolio_value: totalPortfolioValue,
      portfolio_totals: {
        gross_exposure: summary.grossExposure,
        net_market_value: summary.netMarketValue,
        invested_value: summary.investedValue,
        profit_loss: summary.profitLoss,
        return_percentage: summary.returnPercentage
      },
      portfolio_metrics: {},
      broker_snapshot: sync === null
        ? null
        : {
            broker: this.selectedBroker()?.id ?? null,
            fetched_at: sync.fetchedAt
          },
      data_gap_warnings: gaps
    };
    return {
      payload,
      holdings: equityHoldings,
      totalPortfolioValue,
      availableCash,
      storageScope: this.localStorageScopeKey() ?? ''
    };
  }

  private thesisHolding(holding: CalculatedHolding): Record<string, unknown> {
    const symbol = this.normalizeThesisSymbol(holding.symbol);
    return {
      symbol,
      quantity: holding.quantity,
      average_cost: holding.averageCost,
      market_price: holding.marketPrice,
      broker_position: {
        ticker: symbol,
        qty: holding.quantity,
        ltp: holding.marketPrice
      },
      market_value: holding.marketValue,
      profit_loss: holding.profitLoss,
      return_percentage: holding.returnPercentage,
      allocation_percentage: holding.allocationPercentage,
      asset_type: holding.assetType ?? 'Equity'
    };
  }

  async addPortfolioThesisToCart(): Promise<void> {
    const context = this.portfolioThesisCartContext();
    const thesis = this.portfolioThesisResponse();
    if (!context || !thesis) {
      this.portfolioThesisCartError.set('Run Portfolio AI Thesis before adding suggestions to Cart.');
      return;
    }
    if (
      context.storageScope !== this.localStorageScopeKey()
      || JSON.stringify(context.payload)
        !== JSON.stringify(this.buildPortfolioThesisContext().payload)
    ) {
      this.portfolioThesisCartError.set(
        'The account or portfolio snapshot changed. Run Portfolio AI Thesis again before adding suggestions.'
      );
      return;
    }
    this.portfolioThesisCartAdding.set(true);
    this.portfolioThesisCartMessage.set(null);
    this.portfolioThesisCartError.set(null);
    try {
      const result = await this.researchWorkspace.addPortfolioThesisRecommendations(
        thesis.action_plan.map(({ symbol, action }) => ({ symbol, action })),
        context.holdings,
        context.totalPortfolioValue,
        context.availableCash
      );
      const messages: string[] = [];
      if (result.result.added > 0) {
        messages.push(
          `${result.result.added} suggested rebalance order${result.result.added === 1 ? '' : 's'} added to Cart.`
        );
      }
      if (result.result.skipped > 0) {
        messages.push(
          `Skipped ${result.result.skipped} suggestion(s) with no safe whole-share quantity or an existing Cart entry.`
        );
      }
      if (result.result.added === 0 && result.result.skipped === 0) {
        messages.push('No valid suggested rebalance orders were available.');
      }
      messages.push('No orders were submitted.');
      this.portfolioThesisCartMessage.set(messages.join(' '));
      await this.refreshPortfolioThesisCartSuggestions(context, thesis);
    } catch (error) {
      this.portfolioThesisCartError.set(
        error instanceof Error
          ? `Could not add suggestions to Cart: ${error.message}`
          : 'Could not add suggestions to Cart.'
      );
    } finally {
      this.portfolioThesisCartAdding.set(false);
    }
  }

  private async refreshPortfolioThesisCartSuggestions(
    context: PortfolioThesisExecutionContext,
    thesis: PortfolioThesisResponse
  ): Promise<void> {
    const generation = ++this.portfolioThesisCartPreviewGeneration;
    if (context.storageScope !== this.localStorageScopeKey()) {
      this.portfolioThesisCartSuggestions.set([]);
      this.portfolioThesisCartLoading.set(false);
      this.portfolioThesisCartError.set(
        'The verified account changed. Run Portfolio AI Thesis again in the active local session.'
      );
      return;
    }
    this.portfolioThesisCartLoading.set(true);
    this.portfolioThesisCartError.set(null);
    try {
      const suggestions = await this.researchWorkspace.previewPortfolioThesisRecommendations(
        thesis.action_plan.map(({ symbol, action }) => ({ symbol, action })),
        context.holdings,
        context.totalPortfolioValue,
        context.availableCash
      );
      if (generation === this.portfolioThesisCartPreviewGeneration) {
        this.portfolioThesisCartSuggestions.set(suggestions);
      }
    } catch (error) {
      if (generation === this.portfolioThesisCartPreviewGeneration) {
        this.portfolioThesisCartSuggestions.set([]);
        this.portfolioThesisCartError.set(
          error instanceof Error
            ? `Could not load Cart suggestions: ${error.message}`
            : 'Could not load Cart suggestions.'
        );
      }
    } finally {
      if (generation === this.portfolioThesisCartPreviewGeneration) {
        this.portfolioThesisCartLoading.set(false);
      }
    }
  }

  private normalizeThesisSymbol(symbol: string): string {
    return symbol
      .trim()
      .toUpperCase()
      .replace(/\.NS$/, '')
      .replace(/\.BO$/, '')
      .replace(/-EQ$/, '');
  }

  private async portfolioThesisCacheKey(
    payload: Record<string, unknown>,
    model: string,
    configurationId: string,
    apiKey?: string
  ): Promise<string | null> {
    let credentialScope = configurationId;
    if (apiKey) {
      if (typeof crypto === 'undefined' || !crypto.subtle) {
        return null;
      }
      const encoded = new TextEncoder().encode(apiKey);
      try {
        const digest = new Uint8Array(
          await crypto.subtle.digest('SHA-256', encoded)
        );
        credentialScope = Array.from(digest, byte =>
          byte.toString(16).padStart(2, '0')
        ).join('');
        digest.fill(0);
      } catch {
        return null;
      } finally {
        encoded.fill(0);
      }
    }
    return JSON.stringify([payload, model, credentialScope]);
  }

  private localStorageScopeKey(): string | null {
    const state = this.authentication.state();
    return state.status === 'authenticated'
      && state.mode === 'local'
      && state.storageScope?.kind === 'local'
      ? 'local'
      : null;
  }

  private authenticatedStorageScopeKey(): string | null {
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
      : state.storageScope.id;
  }

  private async loadBrokerConsent(
    scopeKey: string,
    generation: number
  ): Promise<void> {
    try {
      const preferences = await this.settingsStorage.getPreferences();
      if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        this.brokerStorageConsent.set(preferences.brokerCredentialStorageConsent);
        this.brokerConsentLoading.set(false);
      }
    } catch {
      if (this.isCurrentBrokerConsentScope(scopeKey, generation)) {
        this.brokerConsentError.set('Could not load broker consent from User Settings.');
        this.brokerConsentLoading.set(false);
      }
    }
  }

  private isCurrentBrokerConsentScope(
    scopeKey: string,
    generation: number
  ): boolean {
    return this.brokerConsentGeneration === generation
      && this.activeBrokerConsentScope === scopeKey
      && this.authenticatedStorageScopeKey() === scopeKey;
  }

  private createBrokerCredentialForm(
    definition: BrokerConfigurationDefinition
  ): FormRecord<FormControl<string>> {
    const controls: Record<string, FormControl<string>> = {};
    for (const field of definition.fields) {
      controls[field.name] = new FormControl('', {
        nonNullable: true,
        validators: [
          Validators.required,
          Validators.maxLength(BROKER_CREDENTIAL_MAX_LENGTH),
          Validators.pattern(BROKER_CREDENTIAL_NON_WHITESPACE_PATTERN),
          Validators.pattern(BROKER_CREDENTIAL_SAFE_TEXT_PATTERN)
        ]
      });
    }
    return new FormRecord(controls);
  }

  private clearBrokerCredentialForms(): void {
    for (const form of Object.values(this.brokerCredentialForms)) {
      form.reset();
    }
    this.visibleBrokerCredentialFields.set(new Set());
  }

  private createAiConfigurationId(): string | null {
    return typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : null;
  }

  portfolioCashLabel(): string {
    const sync = this.selectedBrokerSync();
    const cash = sync?.availableCash;
    if (cash === null || cash === undefined) {
      return 'Not synced';
    }
    return this.formatInr(cash);
  }

  portfolioValueLabel(): string {
    const value = this.portfolioTotalValue();
    if (value === null) {
      return 'Not synced';
    }
    return this.formatInr(value);
  }

  portfolioMetricStatus(): string | null {
    const sync = this.selectedBrokerSync();
    if (!sync) {
      return null;
    }
    if (sync.cashState === 'STALE') {
      return 'Stale';
    }
    return sync.cashState === 'UNAVAILABLE' || sync.availableCash == null
      ? 'Unavailable'
      : null;
  }

  portfolioInvestedLabel(): string {
    return this.formatInr(this.summary().investedValue);
  }

  portfolioProfitLossLabel(): string {
    return this.formatInr(this.summary().profitLoss);
  }

  shouldShowBrokerCredentialFields(broker: BrokerDescriptor): boolean {
    return this.brokerCredentialSetup(broker) !== null;
  }

  brokerCredentialSetup(broker: BrokerDescriptor): {
    definition: BrokerConfigurationDefinition;
    form: FormRecord<FormControl<string>>;
  } | null {
    if (broker.configurationSaved) {
      return null;
    }

    return {
      definition: BROKER_CONFIGURATION_DEFINITIONS[broker.id],
      form: this.brokerCredentialForms[broker.id]
    };
  }

  canSaveBrokerCredentials(broker: BrokerDescriptor): boolean {
    if (broker.configurationSaved) {
      return false;
    }
    return this.authenticatedStorageScopeKey() === 'local'
      && this.brokerStorageConsent()
      && !this.brokerConsentLoading()
      && broker.credentialStorageAvailable
      && this.brokerCredentialForms[broker.id].valid
      && this.brokerCredentialSaving() === null;
  }

  isBrokerCredentialVisible(brokerId: BrokerId, fieldName: string): boolean {
    return this.visibleBrokerCredentialFields().has(
      `${brokerId}.${fieldName}`
    );
  }

  toggleBrokerCredentialVisibility(brokerId: BrokerId, fieldName: string): void {
    const key = `${brokerId}.${fieldName}`;
    const visibleFields = new Set(this.visibleBrokerCredentialFields());
    if (visibleFields.has(key)) {
      visibleFields.delete(key);
    } else {
      visibleFields.add(key);
    }
    this.visibleBrokerCredentialFields.set(visibleFields);
  }

  onTabKeydown(event: KeyboardEvent): void {
    const currentTarget = event.currentTarget;
    if (!(currentTarget instanceof HTMLButtonElement)) {
      return;
    }

    const buttons = Array.from(
      currentTarget.parentElement?.querySelectorAll<HTMLButtonElement>(
        '[role="tab"]'
      ) ?? []
    );
    const currentIndex = buttons.indexOf(currentTarget);
    if (currentIndex < 0 || buttons.length === 0) {
      return;
    }

    let nextIndex: number | null = null;
    if (event.key === 'ArrowRight') {
      nextIndex = (currentIndex + 1) % buttons.length;
    } else if (event.key === 'ArrowLeft') {
      nextIndex = (currentIndex - 1 + buttons.length) % buttons.length;
    } else if (event.key === 'Home') {
      nextIndex = 0;
    } else if (event.key === 'End') {
      nextIndex = buttons.length - 1;
    }

    if (nextIndex !== null) {
      event.preventDefault();
      buttons[nextIndex].focus();
      buttons[nextIndex].click();
    }
  }

  holdingsTabLabel(tab: HoldingsTab): string {
    if (tab === 'AI Thesis') {
      return tab;
    }
    const assetType = this.assetTypeForTab(tab);
    if (assetType === null) {
      return `${tab} · 0.0%`;
    }
    const allocation = this.holdings()
      .filter(holding => (holding.assetType ?? 'Equity') === assetType)
      .reduce((total, holding) => total + holding.allocationPercentage, 0);
    return `${tab} · ${allocation.toFixed(1)}%`;
  }

  brokerStatusLabel(broker: BrokerDescriptor): string {
    switch (broker.connectionStatus) {
      case 'CONNECTED':
        return 'Connected';
      case 'CONNECTING':
        return 'Connecting';
      case 'DISCONNECTING':
        return 'Disconnecting';
      case 'EXPIRED':
        return 'Expired';
      case 'ERROR':
        return 'Connection failed';
      case 'LOADING':
        return 'Checking connection';
      default:
        break;
    }

    if (!broker.credentialStorageAvailable) {
      return 'Configuration unavailable';
    }
    if (!broker.configurationSaved) {
      return 'Not configured';
    }
    if (this.requiresOAuthCallback(broker) && !broker.authorizationAvailable) {
      return 'Callback unavailable';
    }
    if (broker.authMethod === 'ANGEL_ONE_CREDENTIAL_TOTP') {
      return 'Sign-in unavailable';
    }
    if (broker.authorizationAvailable) {
      return 'Authorization required';
    }
    return 'Configuration incomplete';
  }

  brokerStatusMessage(broker: BrokerDescriptor): string {
    if (broker.connectionStatus === 'DISCONNECTING') {
      return 'Disconnecting.';
    }
    if (!this.brokerSignInSupported(broker)) {
      return 'Angel One sign-in is not supported.';
    }
    if (broker.connectionStatus === 'EXPIRED') {
      return 'Session expired. Reconnect to continue.';
    }
    if (broker.connectionStatus === 'ERROR') {
      return 'Connection failed. Reconnect to continue.';
    }
    if (broker.connectionStatus === 'CONNECTING' || broker.connectionStatus === 'LOADING') {
      return 'Checking broker connection.';
    }
    if (!broker.credentialStorageAvailable) {
      return 'Broker setup is unavailable. Check User Settings.';
    }
    if (!broker.configurationSaved) {
      return 'Configure broker credentials to connect.';
    }
    if (this.requiresOAuthCallback(broker) && !broker.authorizationAvailable) {
      return 'Broker sign-in is unavailable. Check User Settings.';
    }
    return 'Authorization required. Connect to continue.';
  }

  brokerConnectionGuidance(broker: BrokerDescriptor): string {
    if (!this.brokerSignInSupported(broker)) {
      return this.brokerStatusMessage(broker);
    }
    if (!broker.configurationSaved) {
      if (!broker.credentialStorageAvailable) {
        return 'Credential storage is unavailable. Review User Settings.';
      }
      if (!this.brokerStorageConsent()) {
        return 'Grant broker credential-storage consent in User Settings.';
      }
      return `Configure ${broker.displayName} credentials below, then connect.`;
    }
    if (!broker.authorizationAvailable) {
      return 'Broker sign-in is unavailable. Check User Settings.';
    }
    if (!this.brokerStorageConsent()) {
      return 'Grant broker credential-storage consent in User Settings.';
    }
    if (broker.connectionStatus === 'EXPIRED' || broker.connectionStatus === 'ERROR') {
      return 'Session expired. Reconnect to continue.';
    }
    return `Connect securely with ${broker.displayName}.`;
  }

  brokerConnectButtonLabel(broker: BrokerDescriptor): string {
    const action = ['EXPIRED', 'ERROR'].includes(broker.connectionStatus)
      ? 'Reconnect'
      : 'Connect';
    return `${action} with ${broker.displayName}`;
  }

  brokerSignInSupported(broker: BrokerDescriptor): boolean {
    return broker.authMethod !== 'ANGEL_ONE_CREDENTIAL_TOTP';
  }

  private requiresOAuthCallback(broker: BrokerDescriptor): boolean {
    return [
      'UPSTOX_OAUTH2',
      'ZERODHA_REQUEST_TOKEN',
      'DHAN_CONSENT'
    ].includes(broker.authMethod);
  }

  private updateColumnFilter(
    key: PortfolioColumnKey,
    field: keyof ColumnFilter,
    value: string
  ): void {
    this.columnFilters.update(filters => ({
      ...filters,
      [key]: {
        text: filters[key]?.text ?? '',
        min: filters[key]?.min ?? '',
        max: filters[key]?.max ?? '',
        [field]: value
      }
    }));
    this.page.set(1);
  }

  private formatInr(value: number): string {
    return new Intl.NumberFormat('en-US', {
      style: 'currency',
      currency: 'INR',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2
    }).format(value);
  }

  private isNseMarketHours(): boolean {
    const { weekday, minutes } = this.istClock();
    return ['Mon', 'Tue', 'Wed', 'Thu', 'Fri'].includes(weekday)
      && minutes >= 9 * 60 + 15
      && minutes <= 15 * 60 + 30;
  }

  private isNightlySettlementWindow(): boolean {
    const { minutes } = this.istClock();
    return minutes >= 23 * 60 + 55 || minutes < 1 * 60 + 30;
  }

  private istClock(): { weekday: string; minutes: number } {
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone: 'Asia/Kolkata',
      weekday: 'short',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23'
    }).formatToParts(new Date());
    const part = (type: Intl.DateTimeFormatPartTypes): string =>
      parts.find(item => item.type === type)?.value ?? '';
    return {
      weekday: part('weekday'),
      minutes: Number(part('hour')) * 60 + Number(part('minute'))
    };
  }

  private columnsForTab(tab: HoldingsTab): readonly PortfolioColumn[] {
    switch (tab) {
      case 'Equities':
        return EQUITY_COLUMNS;
      case 'Trading':
        return TRADING_COLUMNS;
      case 'Mutual Funds':
        return MUTUAL_FUND_COLUMNS;
      case 'F&O':
      case 'AI Thesis':
        return [];
    }
  }

  private equityColumnsForTable(
    columns: readonly GghpDataTableColumn<CalculatedHolding>[]
  ): readonly PortfolioColumn[] {
    const visibleKeys = new Set(columns.map(column => column.key));
    return EQUITY_COLUMNS.filter(column => visibleKeys.has(column.key));
  }

  private equityColumnFilter(
    column: PortfolioColumn
  ): GghpDataTableFilter<CalculatedHolding> | undefined {
    if (!column.filterable) {
      return undefined;
    }

    const numberFilter = (
      value: (holding: CalculatedHolding) => number | null
    ): GghpDataTableFilter<CalculatedHolding> => ({
      type: 'number',
      value,
      operators: ['range', 'equal', 'greaterThan', 'lessThan']
    });

    switch (column.key) {
      case 'symbol':
        return {
          type: 'text',
          value: holding => holding.symbol
        };
      case 'action':
        return {
          type: 'select',
          value: holding => {
            const value = this.valueFor(holding, 'action');
            return typeof value === 'string' || typeof value === 'number'
              ? value
              : null;
          },
          options: [
            'ADD / STRONG BUY',
            'BUY',
            'WATCH',
            'TRIM / EXIT',
            'NOT EVALUATED'
          ].map(action => ({ label: action, value: action }))
        };
      case 'dailyChange':
        return {
          type: 'select',
          value: holding => this.numericValue(this.valueFor(holding, 'dailyChange')),
          options: [
            { label: 'Gainers', value: 'up' },
            { label: 'Losers', value: 'down' }
          ],
          matches: (_holding, value, selected) =>
            typeof value === 'number'
            && (selected === 'up' ? value >= 0 : selected === 'down' && value < 0)
        };
      case 'oneMonthChange':
        return {
          type: 'select',
          value: holding => this.numericValue(this.valueFor(holding, 'oneMonthChange')),
          options: [
            { label: 'Positive', value: '0' },
            { label: '10%+', value: '10' }
          ],
          matches: (_holding, value, selected) =>
            typeof value === 'number' && value >= Number(selected)
        };
      case 'horizon':
        return {
          type: 'select',
          value: holding => this.horizonSortValue(holding),
          options: [
            { label: '3–12M', value: 'SHORT-TERM' },
            { label: '3Y+', value: 'LONG-TERM' },
            { label: '3–12M • 3Y+', value: 'SHORT + LONG' },
            { label: 'REJECT', value: 'REJECT' }
          ]
        };
      case 'technicalScore':
        return {
          type: 'select',
          value: holding => {
            const score = this.holdingPositiveChecks(holding);
            return score === null ? null : score / 22 * 100;
          },
          options: [
            { label: '25%+', value: '25' },
            { label: '50%+', value: '50' },
            { label: '75%+', value: '75' }
          ],
          matches: (_holding, value, selected) =>
            typeof value === 'number' && value >= Number(selected)
        };
      case 'gateReason':
        return {
          type: 'text',
          value: holding => this.sortableValue(this.valueFor(holding, 'gateReason')),
          placeholder: 'Search gate reason'
        };
      case 'aiReview':
        return {
          type: 'select',
          value: holding => this.aiThesisStatus(holding),
          options: [
            { label: 'Available', value: 'Available' },
            { label: 'Pending', value: 'Pending' },
            { label: 'Not available', value: 'Not available' }
          ]
        };
      case 'history':
        return {
          type: 'select',
          value: holding => this.hasAvailableHistory(holding) ? 'Available' : 'Not available',
          options: [
            { label: 'Available', value: 'Available' },
            { label: 'Not available', value: 'Not available' }
          ]
        };
      case 'exchange':
      case 'isin':
        return {
          type: 'text',
          value: holding => this.valueFor(holding, column.key),
          placeholder: `Search ${column.label.toLocaleLowerCase()}`
        };
      case 'allocationPercentage':
      case 'profitLoss':
      case 'returnPercentage':
      case 'threeMonthChange':
      case 'sixMonthChange':
      case 'oneYearChange':
      case 'threeYearChange':
      case 'fiveYearChange':
      case 'marketPrice':
      case 'averageCost':
      case 'marketValue':
      case 'quantity':
      case 'investedValue':
      case 'relativeVolume':
      case 'adx':
        return numberFilter(holding =>
          this.numericValue(this.valueFor(holding, column.key))
        );
      default:
        return undefined;
    }
  }

  private numericValue(value: unknown): number | null {
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
  }

  private mutualFundValue(
    holding: BrokerMutualFundHolding,
    key: PortfolioColumnKey
  ): string | number | null {
    switch (key) {
      case 'fund':
        return holding.fund;
      case 'units':
        return holding.quantity;
      case 'averageNav':
        return holding.averagePrice;
      case 'latestNav':
        return holding.lastPrice;
      case 'investedValue':
        return holding.investedValue;
      case 'currentValue':
        return holding.marketValue;
      case 'profitLoss':
        return holding.pnl;
      case 'returnPercentage':
        return holding.returnPercentage;
      case 'allocationPercentage':
        return holding.allocationPercentage;
      default:
        return null;
    }
  }

  private formatMutualFundValue(value: unknown, kind: PortfolioColumnKind): string {
    if (value === null || value === undefined || value === '') {
      return '—';
    }
    if (typeof value !== 'number' || !Number.isFinite(value)) {
      return String(value);
    }
    if (kind === 'currency') {
      return this.formatInr(value);
    }
    if (kind === 'percent') {
      return `${new Intl.NumberFormat('en-US', {
        minimumFractionDigits: 2,
        maximumFractionDigits: 2
      }).format(value)}%`;
    }
    if (kind === 'number') {
      return new Intl.NumberFormat('en-US', {
        maximumFractionDigits: 8
      }).format(value);
    }
    return String(value);
  }

  private mutualFundTone(value: unknown): 'positive' | 'negative' | 'neutral' | 'muted' {
    const number = this.numericValue(value);
    if (number === null) {
      return 'muted';
    }
    return number > 0 ? 'positive' : number < 0 ? 'negative' : 'neutral';
  }

  private sortableValue(value: unknown): string | number | null {
    return typeof value === 'string' || typeof value === 'number' ? value : null;
  }

  private horizonSortValue(holding: CalculatedHolding): string | null {
    const horizon = this.valueFor(holding, 'horizon');
    if (typeof horizon !== 'string') {
      return null;
    }
    switch (horizon) {
      case '3–12M': return 'SHORT-TERM';
      case '3Y+': return 'LONG-TERM';
      case '3–12M • 3Y+': return 'SHORT + LONG';
      default: return horizon;
    }
  }

  private equityColumnWidth(key: PortfolioColumnKey): string | undefined {
    switch (key) {
      case 'symbol': return '12rem';
      case 'action': return '8.5rem';
      case 'gateReason': return '12rem';
      case 'allocationPercentage': return '6rem';
      case 'profitLoss': return '8rem';
      case 'returnPercentage': return '7rem';
      case 'dailyChange': return '6rem';
      case 'history': return '4.5rem';
      case 'technicalScore': return '7.5rem';
      case 'aiReview': return '8rem';
      case 'horizon':
        return '9.25rem';
      default:
        return undefined;
    }
  }

  private equityColumnMinWidth(key: PortfolioColumnKey): string | undefined {
    switch (key) {
      case 'symbol': return '12rem';
      case 'action': return '8.5rem';
      case 'gateReason': return '8rem';
      case 'allocationPercentage': return '6rem';
      case 'profitLoss': return '8rem';
      case 'returnPercentage': return '7rem';
      case 'dailyChange': return '6rem';
      case 'history': return '4.5rem';
      case 'technicalScore': return '7.5rem';
      case 'aiReview': return '8rem';
      case 'horizon': return '9.25rem';
      default:
        return undefined;
    }
  }

  private equityColumnMaxWidth(key: PortfolioColumnKey): string | undefined {
    switch (key) {
      case 'symbol': return '14rem';
      case 'gateReason': return '14rem';
      case 'aiReview': return '10rem';
      default: return undefined;
    }
  }

  private actionTone(
    holding: CalculatedHolding
  ): 'positive' | 'negative' | 'neutral' | 'warning' {
    const action = String(this.valueFor(holding, 'action') ?? '').toUpperCase();
    if (['ADD / STRONG BUY', 'STRONG BUY', 'BUY'].includes(action)) {
      return 'positive';
    }
    if (['TRIM / EXIT', 'REJECTED', 'SELL', 'STRONG SELL'].includes(action)) {
      return 'negative';
    }
    if (action === 'WATCH') {
      return 'warning';
    }
    return 'neutral';
  }

  private compareEquityActionRank(
    left: CalculatedHolding,
    right: CalculatedHolding
  ): number {
    const leftAction = String(this.valueFor(left, 'action') ?? 'NOT RATED').toUpperCase();
    const rightAction = String(this.valueFor(right, 'action') ?? 'NOT RATED').toUpperCase();
    const rankDifference = (ACTION_SORT_RANK[leftAction] ?? -1)
      - (ACTION_SORT_RANK[rightAction] ?? -1);
    return rankDifference || this.homeEquityTicker(left).localeCompare(
      this.homeEquityTicker(right)
    );
  }

  private homeEquityTicker(holding: CalculatedHolding): string {
    const symbol = holding.symbol.trim().toUpperCase()
      .replace(/\.(NS|BO)$/i, '')
      .replace(/-EQ$/i, '');
    const isBse = holding.exchange?.toUpperCase() === 'BSE'
      || holding.symbol.toUpperCase().endsWith('.BO');
    return `${symbol}${isBse ? '.BO' : '.NS'}`;
  }

  private aiReviewTone(
    holding: CalculatedHolding
  ): 'positive' | 'negative' | 'neutral' | 'warning' | 'muted' {
    const status = this.aiThesisStatus(holding);
    if (status === 'Available') {
      return 'positive';
    }
    if (status === 'Pending') {
      return 'warning';
    }
    return 'muted';
  }

  private aiThesisStatus(holding: CalculatedHolding): 'Available' | 'Pending' | 'Not available' {
    const review = String(
      holding.aiReview
      ?? holding.enrichment?.aiReview
      ?? ''
    ).trim();
    if (review && review !== '—' && review.toUpperCase() !== 'NOT AVAILABLE') {
      return 'Available';
    }
    if (this.portfolioThesisLoading()) {
      return 'Pending';
    }
    return 'Not available';
  }

  private gateTone(
    holding: CalculatedHolding
  ): 'positive' | 'negative' | 'warning' | 'muted' {
    const reason = String(this.valueFor(holding, 'gateReason') ?? '');
    if (reason === 'All Gates Passed') {
      return 'positive';
    }
    if (
      reason === 'Horizon REJECT'
      || reason.includes('Below minimum')
      || reason.includes('Jev Gate')
    ) {
      return 'negative';
    }
    return reason ? 'warning' : 'muted';
  }

  private matchesColumnFilter(
    holding: CalculatedHolding,
    column: PortfolioColumn,
    filter: ColumnFilter | undefined
  ): boolean {
    if (!filter) {
      return true;
    }
    const value = this.valueFor(holding, column.key);
    if (
      filter.text.trim()
      && (value === null || !String(value).toLocaleLowerCase().includes(filter.text.trim().toLocaleLowerCase()))
    ) {
      return false;
    }
    const minimum = filter.min.trim() ? Number(filter.min) : null;
    const maximum = filter.max.trim() ? Number(filter.max) : null;
    if (minimum === null && maximum === null) {
      return true;
    }
    if (value === null || typeof value !== 'number') {
      return false;
    }
    return (minimum === null || !Number.isFinite(minimum) || value >= minimum)
      && (maximum === null || !Number.isFinite(maximum) || value <= maximum);
  }

  private valueFor(
    holding: CalculatedHolding,
    key: PortfolioColumnKey
  ): string | number | null {
    switch (key) {
      case 'symbol':
      case 'fund':
        return holding.symbol;
      case 'signal':
        if (this.selectedHoldingsTab() === 'Mutual Funds') {
          return 'Not rated';
        }
        return this.holdingSignal(holding);
      case 'action':
        return this.holdingSignal(holding);
      case 'allocationPercentage':
        return this.selectedHoldingsTab() === 'Mutual Funds'
          ? holding.allocationPercentage
          : this.portfolioWeightPercentage(holding);
      case 'profitLoss':
        return holding.profitLoss;
      case 'returnPercentage':
        return holding.returnPercentage;
      case 'marketPrice':
      case 'latestNav':
        return holding.marketPrice;
      case 'averageCost':
      case 'averageNav':
        return holding.averageCost;
      case 'marketValue':
      case 'currentValue':
        return holding.marketValue;
      case 'quantity':
      case 'units':
        return holding.quantity;
      case 'investedValue': {
        const investedValue = Math.abs(holding.quantity * holding.averageCost);
        return Number.isFinite(investedValue) ? investedValue : null;
      }
      case 'dailyChange':
        return holding.dailyChangePercentage
          ?? holding.enrichment?.dailyChangePercentage
          ?? null;
      case 'oneMonthChange':
        return holding.oneMonthChangePercentage
          ?? holding.enrichment?.oneMonthChangePercentage
          ?? null;
      case 'threeMonthChange':
        return holding.threeMonthChangePercentage
          ?? holding.enrichment?.threeMonthChangePercentage
          ?? null;
      case 'sixMonthChange':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['return_6m_pct', 'six_month_return_pct', 'return_6month_pct']
        );
      case 'oneYearChange':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['return_1y_pct', 'one_year_return_pct', 'return_12m_pct']
        );
      case 'threeYearChange':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['return_3y_pct', 'three_year_return_pct', 'return_36m_pct']
        );
      case 'fiveYearChange':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['return_5y_pct', 'five_year_return_pct', 'return_60m_pct']
        );
      case 'history':
        return 'View';
      case 'exchange':
        return holding.exchange ?? null;
      case 'isin':
        return this.researchValue(
          holding.enrichment?.details?.features,
          ['isin']
        ) as string | null;
      case 'dayChange':
        return holding.dailyChangePercentage
          ?? holding.enrichment?.dailyChangePercentage
          ?? null;
      case 'horizon':
        return this.holdingPublishedResearch(holding)?.horizon
          || holding.horizon
          || holding.enrichment?.horizon
          || null;
      case 'technicalScore': {
        const score = this.holdingPublishedResearch(holding)?.positiveChecks
          ?? this.holdingPositiveChecks(holding);
        return score === null ? null : `${score}/22`;
      }
      case 'gateReason':
        return this.holdingPublishedResearch(holding)?.gateReason.trim()
          || holding.gateReason
          || holding.enrichment?.gateReason
          || null;
      case 'aiReview':
        return this.aiThesisStatus(holding);
      case 'relativeVolume':
        return this.holdingPublishedResearch(holding)?.relativeVolume
          ?? holding.relativeVolume
          ?? holding.enrichment?.relativeVolume
          ?? this.researchNumber(
            holding.enrichment?.details?.features,
            ['rvol_20', 'relative_volume']
          )
          ?? null;
      case 'adx':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['adx_14', 'adx']
        );
      case 'rsi':
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['rsi_14']
        );
      case 'volume': {
        const relativeVolume = holding.enrichment?.relativeVolume ?? holding.relativeVolume;
        if (typeof relativeVolume === 'number' && Number.isFinite(relativeVolume)) {
          return relativeVolume;
        }
        return this.researchNumber(
          holding.enrichment?.details?.features,
          ['rvol_20', 'relative_volume']
        );
      }
      case 'strength': {
        const positiveChecks = this.holdingPositiveChecks(holding);
        return typeof positiveChecks === 'number' && Number.isFinite(positiveChecks)
          ? `${positiveChecks}/22`
          : null;
      }
      case 'folio':
      case 'navDate':
        return null;
    }
  }

  private holdingSignal(holding: CalculatedHolding): string {
    const publishedRecommendation = this.selectedHoldingsTab() === 'Equities'
      ? this.holdingPublishedResearch(holding)?.recommendation.trim()
      : null;
    if (publishedRecommendation) {
      return publishedRecommendation;
    }
    const rawAction = holding.action ?? holding.enrichment?.action;
    if (rawAction) {
      const action = String(rawAction).trim().toUpperCase();
      return ['NOT RATED', 'RESEARCH UNAVAILABLE', 'NO RESEARCH RECORD'].includes(action)
        ? 'NOT EVALUATED'
        : rawAction;
    }
    return 'NOT EVALUATED';
  }

  private holdingPositiveChecks(holding: CalculatedHolding): number | null {
    return holding.positiveChecks ?? holding.enrichment?.positiveChecks ?? null;
  }

  private portfolioWeightPercentage(holding: CalculatedHolding): number {
    const totalPortfolioValue = this.portfolioTotalValue();
    return totalPortfolioValue === null
      ? holding.allocationPercentage
      : totalPortfolioValue > 0
        ? Math.abs(holding.marketValue) / totalPortfolioValue * 100
        : 0;
  }

  private compareValues(left: string | number, right: string | number): number {
    if (typeof left === 'number' && typeof right === 'number') {
      return left - right;
    }
    return String(left).localeCompare(String(right), undefined, {
      numeric: true,
      sensitivity: 'base'
    });
  }

  private compareHoldings(
    left: CalculatedHolding,
    right: CalculatedHolding,
    order: { key: PortfolioColumnKey; direction: 1 | -1 }
  ): number {
    if (order.key === 'action' || order.key === 'signal') {
      const leftAction = String(this.valueFor(left, order.key) ?? 'NOT RATED').toUpperCase();
      const rightAction = String(this.valueFor(right, order.key) ?? 'NOT RATED').toUpperCase();
      const rankDifference = (
        (ACTION_SORT_RANK[leftAction] ?? -1)
        - (ACTION_SORT_RANK[rightAction] ?? -1)
      ) * order.direction;
      if (rankDifference !== 0) {
        return rankDifference;
      }

      const leftScore = this.holdingPositiveChecks(left) ?? 0;
      const rightScore = this.holdingPositiveChecks(right) ?? 0;
      const scoreDifference = (leftScore - rightScore) * order.direction;
      return scoreDifference
        || this.compareValues(left.symbol, right.symbol) * order.direction;
    }

    const leftValue = this.valueFor(left, order.key);
    const rightValue = this.valueFor(right, order.key);
    if (leftValue === null) return rightValue === null ? 0 : 1;
    if (rightValue === null) return -1;
    return this.compareValues(leftValue, rightValue) * order.direction;
  }

  private csvValue(value: string | number | null): string {
    if (value === null) {
      return '';
    }
    const text = String(value);
    return typeof value === 'string' && /^[=+\-@\t\r]/.test(text)
      ? `'${text}`
      : text;
  }

  private csvCell(value: string): string {
    return `"${value.replaceAll('"', '""')}"`;
  }

  private copyUsingDocument(content: string): void {
    const textarea = document.createElement('textarea');
    textarea.value = content;
    textarea.setAttribute('readonly', '');
    textarea.style.position = 'fixed';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    try {
      textarea.select();
      if (!document.execCommand('copy')) {
        throw new Error('The browser denied clipboard access.');
      }
    } finally {
      textarea.remove();
    }
  }

  private holdingKey(holding: CalculatedHolding): string {
    return `${holding.assetType ?? 'Equity'}:${holding.symbol.toLocaleUpperCase()}`;
  }

  private assetTypeForTab(
    tab: HoldingsTab
  ): CalculatedHolding['assetType'] | null {
    switch (tab) {
      case 'Equities':
        return 'Equity';
      case 'Trading':
        return 'Trading';
      case 'Mutual Funds':
        return 'Mutual fund';
      case 'F&O':
      case 'AI Thesis':
        return null;
    }
  }
}
