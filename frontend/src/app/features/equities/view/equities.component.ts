import { Component, computed, effect, inject, OnInit, signal } from '@angular/core';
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
import { ResearchWorkspaceService } from '../../watchlists-cart/service/research-workspace.service';
import { SettingsStorageService } from '../../settings/service/settings-storage.service';
import { IntelligenceApiService } from '../../intelligence/service/intelligence-api.service';
import { AiProviderProfilePreference } from '../../settings/model/application-preferences.models';

type SortKey =
  | 'ticker'
  | 'exchange'
  | 'recommendation'
  | 'horizon'
  | 'technical'
  | 'fundGrade'
  | 'price'
  | 'dailyChangePct'
  | 'oneMonthChangePct'
  | 'threeMonthChangePct'
  | 'relativeVolume'
  | 'rsi14'
  | 'gateReason';

type ColumnFilterKey =
  | 'ticker'
  | 'exchange'
  | 'fno'
  | 'recommendation'
  | 'horizon'
  | 'grade'
  | 'priceMin'
  | 'priceMax'
  | 'dayChange'
  | 'oneMonthChange'
  | 'threeMonthChange'
  | 'relativeVolume'
  | 'rsi'
  | 'gate';

interface ExploreStage {
  name: string;
  count: number;
  total: number;
  status: 'ready' | 'partial' | 'idle' | 'loading' | 'unavailable';
  detail: string;
}

@Component({
  selector: 'app-equities',
  standalone: true,
  imports: [MatCardModule, MatButtonModule, RouterLink, LoadingComponent, ErrorMessageComponent],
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
  readonly quickFilter = signal<ExploreQuickFilter>('passed');
  readonly aiProfile = signal<AiProviderProfilePreference | null>(null);
  readonly aiCredentialReady = signal<boolean | null>(null);
  readonly sortKey = signal<SortKey>('recommendation');
  readonly sortDirection = signal<-1 | 1>(-1);
  readonly page = signal(1);
  readonly pageSize = signal(10);
  readonly columnFilters = signal({
    ticker: '',
    exchange: '',
    fno: '',
    recommendation: '',
    horizon: '',
    grade: '',
    priceMin: '',
    priceMax: '',
    dayChange: '',
    oneMonthChange: '',
    threeMonthChange: '',
    relativeVolume: '',
    rsi: '',
    gate: '',
  });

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
  readonly filteredRows = computed(() => {
    const filters = this.columnFilters();
    const rows = this.quickFilteredRows().filter((row) => {
      const tickerSearch = filters.ticker.trim().toUpperCase();
      const companyName = this.text(row.instrument['name']).toUpperCase();
      return (
        (!tickerSearch ||
          row.ticker.toUpperCase().includes(tickerSearch) ||
          companyName.includes(tickerSearch)) &&
        (!filters.exchange || row.exchange === filters.exchange) &&
        (!filters.fno || String(row.isFno) === filters.fno) &&
        (!filters.recommendation || row.recommendation === filters.recommendation) &&
        (!filters.horizon || row.horizon === filters.horizon) &&
        (!filters.grade || this.gradeTone(row) === filters.grade) &&
        this.withinNumericRange(row.price, filters.priceMin, filters.priceMax) &&
        this.matchesThreshold(row.dailyChangePct, filters.dayChange) &&
        this.matchesThreshold(row.oneMonthChangePct, filters.oneMonthChange) &&
        this.matchesThreshold(row.threeMonthChangePct, filters.threeMonthChange) &&
        this.matchesThreshold(row.relativeVolume, filters.relativeVolume) &&
        this.withinNumericRange(row.rsi14, '', filters.rsi) &&
        (!filters.gate || row.gateReason.toLowerCase().includes(filters.gate.toLowerCase()))
      );
    });
    const direction = this.sortDirection();
    const key = this.sortKey();
    return [...rows].sort(
      (left, right) =>
        direction * this.compareRows(left, right, key) || left.ticker.localeCompare(right.ticker),
    );
  });
  readonly pageCount = computed(() =>
    Math.max(1, Math.ceil(this.filteredRows().length / this.pageSize())),
  );
  readonly pageRows = computed(() => {
    const start = (this.page() - 1) * this.pageSize();
    return this.filteredRows().slice(start, start + this.pageSize());
  });
  readonly selectedVisibleRows = computed(() => {
    const selected = new Set(this.selectedRowKeys());
    return this.filteredRows().filter((row) => selected.has(row.instrumentKey));
  });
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
      this.page.set(1);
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

  selectAllVisible(): void {
    const visibleKeys = this.pageRows().map((row) => row.instrumentKey);
    this.selectedRowKeys.update((current) => [...new Set([...current, ...visibleKeys])]);
  }

  clearRowSelection(): void {
    this.selectedRowKeys.set([]);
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
      this.page.set(1);
    }
  }

  clearFilters(): void {
    this.quickFilter.set('passed');
    this.columnFilters.set({
      ticker: '',
      exchange: '',
      fno: '',
      recommendation: '',
      horizon: '',
      grade: '',
      priceMin: '',
      priceMax: '',
      dayChange: '',
      oneMonthChange: '',
      threeMonthChange: '',
      relativeVolume: '',
      rsi: '',
      gate: '',
    });
    this.page.set(1);
  }

  setColumnFilter(field: ColumnFilterKey, value: string): void {
    this.columnFilters.update((filters) => ({ ...filters, [field]: value }));
    this.page.set(1);
  }

  updateColumnFilter(event: Event, field: ColumnFilterKey): void {
    this.setColumnFilter(field, (event.target as HTMLInputElement | HTMLSelectElement).value);
  }

  toggleSort(key: SortKey): void {
    if (this.sortKey() === key) {
      this.sortDirection.set(this.sortDirection() === 1 ? -1 : 1);
    } else {
      this.sortKey.set(key);
      this.sortDirection.set(key === 'ticker' || key === 'exchange' ? 1 : -1);
    }
    this.page.set(1);
  }

  setPage(page: number): void {
    this.page.set(Math.min(Math.max(1, Math.trunc(page)), this.pageCount()));
  }

  setPageSize(value: string): void {
    const size = Number(value);
    if ([10, 25, 50, 100].includes(size)) {
      this.pageSize.set(size);
      this.page.set(1);
    }
  }

  async copyPage(): Promise<void> {
    const header = [
      'Stock / ticker',
      'Exchange',
      'F&O',
      'Verdict',
      'Horizon',
      'Technical score',
      'Fundamental grade',
      'Price',
      '1D %',
      '1M %',
      '3M %',
      'Relative volume',
      'RSI 14',
      'JEV gate',
    ];
    const rows = this.pageRows().map((row) => [
      this.text(row.instrument['name']) || row.ticker,
      row.exchange,
      row.isFno ? 'Yes' : 'No',
      row.recommendation,
      row.horizon,
      `${row.positiveChecks ?? ''}/22`,
      row.fundGrade,
      row.price ?? '',
      row.dailyChangePct ?? '',
      row.oneMonthChangePct ?? '',
      row.threeMonthChangePct ?? '',
      row.relativeVolume ?? '',
      row.rsi14 ?? '',
      row.gateReason,
    ]);
    const text = [header, ...rows].map((values) => values.join('\t')).join('\n');
    try {
      await navigator.clipboard.writeText(text);
      this.workspaceMessage.set(`Copied ${this.pageRows().length} rows from this page.`);
      this.workspaceError.set(null);
    } catch (error: unknown) {
      this.workspaceError.set(
        error instanceof Error ? error.message : 'Could not copy the current page.',
      );
    }
  }

  downloadCsv(): void {
    const headers = [
      'Stock',
      'Ticker',
      'Exchange',
      'F&O',
      'Verdict',
      'Horizon',
      'Technical score',
      'Fundamental grade',
      'Price',
      '1D %',
      '1M %',
      '3M %',
      'Relative volume',
      'RSI 14',
      'JEV gate',
    ];
    const rows = this.pageRows().map((row) => [
      this.text(row.instrument['name']) || row.ticker,
      row.ticker,
      row.exchange,
      row.isFno ? 'Yes' : 'No',
      row.recommendation,
      row.horizon,
      `${row.positiveChecks ?? ''}/22`,
      row.fundGrade,
      row.price,
      row.dailyChangePct,
      row.oneMonthChangePct,
      row.threeMonthChangePct,
      row.relativeVolume,
      row.rsi14,
      row.gateReason,
    ]);
    const csv = [headers, ...rows]
      .map((values) => values.map((value) => this.csvCell(value)).join(','))
      .join('\r\n');
    const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = 'gghp-equity-research.csv';
    anchor.click();
    URL.revokeObjectURL(url);
  }

  async addSelectedToCart(): Promise<void> {
    this.workspaceError.set(null);
    this.workspaceMessage.set(null);
    const rows = this.selectedVisibleRows().map((row) => this.toScannerResult(row));
    if (rows.length === 0) {
      this.workspaceError.set('Select one or more visible research rows before adding to Cart.');
      return;
    }
    try {
      const result = await this.researchWorkspace.addScannerRows(rows);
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
      const rows = this.highConfidenceBuyResults().map((result) =>
        this.toScannerResultForThesis(result),
      );
      if (rows.length === 0) {
        this.workspaceError.set('No HIGH-confidence BUY recommendations are available to add.');
        return;
      }
      const response = await this.researchWorkspace.addScannerRows(rows);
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

  isPageFullySelected(): boolean {
    return (
      this.pageRows().length > 0 &&
      this.pageRows().every((row) => this.isRowSelected(row.instrumentKey))
    );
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

  signalClass(row: PublishedEquityScannerRow): string {
    const signal = row.recommendation.toUpperCase();
    return signal.includes('BUY') || signal.startsWith('ADD')
      ? 'positive'
      : signal.includes('SELL') || signal.includes('EXIT') || signal === 'REJECTED'
        ? 'negative'
        : 'neutral';
  }

  technicalWidth(row: PublishedEquityScannerRow): number {
    return row.positiveChecks === null
      ? 0
      : Math.min(100, Math.max(0, (row.positiveChecks / 22) * 100));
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

  private compareRows(
    left: PublishedEquityScannerRow,
    right: PublishedEquityScannerRow,
    key: SortKey,
  ): number {
    if (key === 'recommendation') {
      return (
        this.signalRank(left.recommendation) - this.signalRank(right.recommendation) ||
        this.numeric(left.signalScore) - this.numeric(right.signalScore)
      );
    }
    if (
      key === 'ticker' ||
      key === 'exchange' ||
      key === 'horizon' ||
      key === 'fundGrade' ||
      key === 'gateReason'
    ) {
      const leftValue =
        key === 'ticker'
          ? left.ticker
          : key === 'exchange'
            ? left.exchange
            : key === 'horizon'
              ? left.horizon
              : key === 'fundGrade'
                ? left.fundGrade
                : left.gateReason;
      const rightValue =
        key === 'ticker'
          ? right.ticker
          : key === 'exchange'
            ? right.exchange
            : key === 'horizon'
              ? right.horizon
              : key === 'fundGrade'
                ? right.fundGrade
                : right.gateReason;
      return leftValue.localeCompare(rightValue);
    }
    if (key === 'technical') {
      return this.numeric(left.positiveChecks) - this.numeric(right.positiveChecks);
    }
    return this.numeric(left[key]) - this.numeric(right[key]);
  }

  private signalRank(signal: string): number {
    const ranks: Record<string, number> = {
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
    return ranks[signal] ?? -1;
  }

  private withinNumericRange(value: number | null, minimum: string, maximum: string): boolean {
    if (minimum && (value === null || value < Number(minimum))) {
      return false;
    }
    return !maximum || (value !== null && value <= Number(maximum));
  }

  private matchesThreshold(value: number | null, threshold: string): boolean {
    if (!threshold) {
      return true;
    }
    if (value === null) {
      return false;
    }
    const minimum = Number(threshold);
    return threshold === 'positive' ? value > 0 : value >= minimum;
  }

  private gradeTone(row: PublishedEquityScannerRow): string {
    return row.fundGrade || '—';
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

  private numeric(value: number | null): number {
    return value !== null && Number.isFinite(value) ? value : Number.NEGATIVE_INFINITY;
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
