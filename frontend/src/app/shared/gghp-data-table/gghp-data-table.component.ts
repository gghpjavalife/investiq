import { NgTemplateOutlet } from '@angular/common';
import {
  Component,
  ElementRef,
  HostListener,
  OnChanges,
  SimpleChanges,
  computed,
  effect,
  input,
  output,
  signal,
} from '@angular/core';
import {
  type GghpDataTableAction,
  type GghpDataTableActionContext,
  type GghpDataTableActionEvent,
  type GghpDataTableColumn,
  type GghpDataTableFilter,
  type GghpDataTableMeter,
  type GghpDataTableNumberOperator,
  type GghpDataTableSelection,
  type GghpDataTableServerQuery,
  type GghpDataTableSort,
} from './gghp-data-table.models';

interface ColumnFilterState {
  text: string;
  min: string;
  max: string;
  selected: string;
  operator: GghpDataTableNumberOperator;
  value: string;
}

const EMPTY_FILTER: ColumnFilterState = {
  text: '',
  min: '',
  max: '',
  selected: '',
  operator: 'range',
  value: '',
};

@Component({
  selector: 'app-gghp-data-table',
  standalone: true,
  imports: [NgTemplateOutlet],
  templateUrl: './gghp-data-table.component.html',
  styleUrl: './gghp-data-table.component.scss',
})
export class GghpDataTableComponent<T = unknown> implements OnChanges {
  private static nextInstanceId = 0;
  private readonly instanceId = ++GghpDataTableComponent.nextInstanceId;
  private readonly inferredFilters = new Map<
    GghpDataTableColumn<T>,
    GghpDataTableFilter<T>
  >();
  private readonly inferredNumericFilters = new Map<
    GghpDataTableColumn<T>,
    Extract<GghpDataTableFilter<T>, { type: 'number' }>
  >();
  private knownColumnKeys = new Set<string>();
  private lastServerQueryKey = '';

  readonly rows = input.required<readonly T[]>();
  readonly columns = input.required<readonly GghpDataTableColumn<T>[]>();
  readonly rowIdentity = input.required<(row: T) => string>();
  readonly defaultSort = input<GghpDataTableSort | null>(null);
  readonly serverMode = input(false);
  readonly totalRows = input(0);
  readonly pageSizeOptions = input<readonly number[]>([10, 25, 50, 100]);
  readonly initialPageSize = input(10);
  readonly selectionConfig = input<GghpDataTableSelection<T> | null>(null);
  readonly expandableConfig = input<
    import('./gghp-data-table.models').GghpDataTableExpandable<T> | null
  >(null);
  readonly toolbarActions = input<readonly GghpDataTableAction<T>[]>([]);
  readonly footerActions = input<readonly GghpDataTableAction<T>[]>([]);
  readonly selectionSummary = input('');
  readonly ariaLabel = input('GGHP data table');
  readonly filterRowId = input<string | null>(null);
  readonly loading = input(false);
  readonly error = input<string | null>(null);
  readonly emptyMessage = input('No rows to display.');
  readonly filterEmptyMessage = input('No rows match the current filters.');
  readonly emptyCellText = input('—');
  readonly showColumnControls = input(true);
  readonly showFilterRow = input(true);
  readonly showPagination = input(true);
  readonly columnPreferenceKey = input<string | null>(null);

  readonly action = output<GghpDataTableActionEvent<T>>();
  readonly selectionChange = output<ReadonlySet<string>>();
  readonly expandedChange = output<ReadonlySet<string>>();
  readonly visibleColumnsChange = output<readonly string[]>();
  readonly serverQueryChange = output<GghpDataTableServerQuery>();

  readonly page = signal(1);
  readonly pageSize = signal(10);
  readonly inputsReady = signal(false);
  readonly columnFilters = signal<Readonly<Record<string, ColumnFilterState>>>({});
  readonly visibleColumnKeys = signal<ReadonlySet<string>>(new Set());
  readonly chooserOpen = signal(false);
  readonly columnSearch = signal('');
  readonly currentSort = signal<GghpDataTableSort | null>(null);
  readonly expandedFilterKeys = signal<ReadonlySet<string>>(new Set());
  readonly serverQuery = computed<GghpDataTableServerQuery>(() => ({
    page: this.displayedPage(),
    size: this.pageSize(),
    sort: this.sortState()?.key ?? '',
    direction: this.sortState()?.direction ?? 'asc',
    filters: this.columnFilters(),
  }));

  readonly configuredColumns = computed(() => {
    const seen = new Set<string>();
    return this.columns().filter((column) => {
      if (seen.has(column.key)) {
        return false;
      }
      seen.add(column.key);
      return true;
    });

  });

  readonly visibleColumns = computed(() => {
    const selected = this.visibleColumnKeys();
    return this.configuredColumns().filter(
      (column) => !column.optional || selected.has(column.key),
    );
  });

  readonly searchableOptionalColumns = computed(() => {
    const query = this.columnSearch().trim().toLocaleLowerCase();
    return this.configuredColumns().filter(
      (column) => column.optional && (!query || column.label.toLocaleLowerCase().includes(query)),
    );
  });
  readonly filteredRows = computed(() => {
    if (this.serverMode()) {
      return [...this.rows()];
    }
    const filters = this.columnFilters();
    const columns = this.configuredColumns();
    return this.rows().filter((row) =>
      columns.every((column) => this.matchesFilter(row, column, filters[column.key])),
    );
  });

  readonly sortState = computed(() => {
    const current = this.currentSort();
    const columns = this.visibleColumns();
    if (
      current &&
      columns.some((column) => column.key === current.key && column.sortable !== false)
    ) {
      return current;
    }
    const configured = this.defaultSort();
    if (
      configured &&
      columns.some((column) => column.key === configured.key && column.sortable !== false)
    ) {
      return configured;
    }
    const firstSortable = columns.find((column) => column.sortable !== false);
    return firstSortable ? { key: firstSortable.key, direction: 'asc' as const } : null;
  });

  readonly sortedRows = computed(() => {
    if (this.serverMode()) {
      return [...this.rows()];
    }
    const rows = [...this.filteredRows()];
    const sort = this.sortState();
    const column = sort ? this.visibleColumns().find((item) => item.key === sort.key) : null;
    if (!sort || !column || column.sortable === false) {
      return rows;
    }
    const direction = sort.direction === 'asc' ? 1 : -1;
    return rows.sort((left, right) => this.compareRows(left, right, column, direction));
  });

  readonly pageCount = computed(() => Math.max(
    1,
    Math.ceil(
      (this.serverMode() ? this.totalRows() : this.sortedRows().length) / this.pageSize(),
    ),
  ));
  readonly displayedPage = computed(() => Math.min(Math.max(1, this.page()), this.pageCount()));
  readonly pageRows = computed(() => {
    if (this.serverMode()) {
      return [...this.rows()];
    }
    const start = (this.displayedPage() - 1) * this.pageSize();
    return this.sortedRows().slice(start, start + this.pageSize());
  });
  readonly pageRangeStart = computed(() =>
    (this.serverMode() ? this.totalRows() : this.sortedRows().length) === 0
      ? 0
      : (this.displayedPage() - 1) * this.pageSize() + 1,
  );
  readonly pageRangeEnd = computed(() =>
    Math.min(
      this.displayedPage() * this.pageSize(),
      this.serverMode() ? this.totalRows() : this.sortedRows().length,
    ),
  );
  readonly allFilteredSelected = computed(() => {
    const rows = this.filteredRows();
    const selected = this.selectionConfig()?.selectedKeys;
    return (
      !!selected && rows.length > 0 && rows.every((row) => selected.has(this.rowIdentity()(row)))
    );
  });
  readonly someFilteredSelected = computed(() => {
    const rows = this.filteredRows();
    const selected = this.selectionConfig()?.selectedKeys;
    return (
      !!selected &&
      rows.some((row) => selected.has(this.rowIdentity()(row))) &&
      !this.allFilteredSelected()
    );
  });

  constructor(private readonly elementRef: ElementRef<HTMLElement>) {
    effect(() => {
      if (this.serverMode() && this.inputsReady()) {
        const query = this.serverQuery();
        const key = JSON.stringify(query);
        if (key !== this.lastServerQueryKey) {
          this.lastServerQueryKey = key;
          this.serverQueryChange.emit(query);
        }
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['rows'] || changes['columns']) {
      this.inferredFilters.clear();
      this.inferredNumericFilters.clear();
    }
    if (changes['rows']) {
      if (!this.serverMode()) {
        this.page.set(1);
      }
    }
    if (changes['columns']) {
      const columns = this.configuredColumns();
      const current = this.visibleColumnKeys();
      const next = new Set<string>();
      let persistedOptionalKeys: ReadonlySet<string> | null = null;
      const preferenceKey = this.columnPreferenceKey();
      if (preferenceKey) {
        try {
          const raw = localStorage.getItem(preferenceKey);
          if (raw) {
            const parsed = JSON.parse(raw);
            if (Array.isArray(parsed)) {
              persistedOptionalKeys = new Set(
                parsed.filter((key): key is string => typeof key === 'string'),
              );
            }
          }
        } catch {
          persistedOptionalKeys = null;
        }
      }
      for (const column of columns) {
        const visible = !column.optional
          || (persistedOptionalKeys
            ? persistedOptionalKeys.has(column.key)
            : this.knownColumnKeys.has(column.key)
              ? current.has(column.key)
              : column.defaultVisible === true);
        if (visible) {
          next.add(column.key);
        }
      }
      this.knownColumnKeys = new Set(columns.map((column) => column.key));
      this.visibleColumnKeys.set(next);
      this.expandedFilterKeys.update(
        (expanded) =>
          new Set([...expanded].filter((key) => this.knownColumnKeys.has(key))),
      );
    }
    if (changes['initialPageSize']) {
      const initialSize = this.initialPageSize();
      if (this.pageSizeOptions().includes(initialSize)) {
        this.pageSize.set(initialSize);
      }
    }
    this.inputsReady.set(true);
  }

  filtersId(): string {
    return this.filterRowId() ?? `gghp-data-table-filters-${this.instanceId}`;
  }

  chooserId(): string {
    return `gghp-data-table-columns-${this.instanceId}`;
  }

  filterEditorId(column: GghpDataTableColumn<T>): string {
    return `${this.filtersId()}-${encodeURIComponent(column.key)}-editor`;
  }

  filterState(key: string): ColumnFilterState {
    return this.columnFilters()[key] ?? EMPTY_FILTER;
  }

  hasSelectedRecords(): boolean {
    return (this.selectionConfig()?.selectedKeys.size ?? 0) > 0;
  }

  isFilterExpanded(column: GghpDataTableColumn<T>): boolean {
    return this.expandedFilterKeys().has(column.key);
  }

  toggleFilterEditor(column: GghpDataTableColumn<T>): void {
    this.expandedFilterKeys.update((expanded) => {
      const next = new Set(expanded);
      if (next.has(column.key)) {
        next.delete(column.key);
      } else {
        next.add(column.key);
      }
      return next;
    });
  }

  sortIndicator(column: GghpDataTableColumn<T>): string | null {
    const sort = this.sortState();
    if (!sort || sort.key !== column.key) {
      return null;
    }
    return sort.direction === 'asc' ? 'ascending' : 'descending';
  }

  sortBy(column: GghpDataTableColumn<T>): void {
    if (column.sortable === false) {
      return;
    }
    const current = this.sortState();
    const direction =
      current?.key === column.key
        ? current.direction === 'asc'
          ? 'desc'
          : 'asc'
        : (column.defaultSortDirection ?? 'asc');
    this.currentSort.set({ key: column.key, direction });
    this.page.set(1);
  }

  displayValue(row: T, column: GghpDataTableColumn<T>): string {
    const value = column.value(row);
    if (column.formatter) {
      return column.formatter(value, row);
    }
    return value === null || value === undefined || value === ''
      ? this.emptyCellText()
      : String(value);
  }

  cellContext(row: T, column: GghpDataTableColumn<T>, rowIndex: number) {
    const value = column.value(row);
    return {
      $implicit: row,
      row,
      rowIndex,
      value,
      formattedValue: this.displayValue(row, column),
    };
  }

  cellTone(row: T, column: GghpDataTableColumn<T>): string | null {
    const value = column.value(row);
    return column.tone?.(row, value) ?? null;
  }

  badges(row: T, column: GghpDataTableColumn<T>) {
    return column.badges?.(row) ?? [];
  }

  meter(row: T, column: GghpDataTableColumn<T>): GghpDataTableMeter | null {
    const value = column.value(row);
    return column.meter?.(row, value) ?? null;
  }

  meterWidth(meter: GghpDataTableMeter): number {
    if (!Number.isFinite(meter.value) || !Number.isFinite(meter.max) || meter.max <= 0) {
      return 0;
    }
    return Math.max(0, Math.min(100, (meter.value / meter.max) * 100));
  }

  sortByEvent(column: GghpDataTableColumn<T>): void {
    this.sortBy(column);
  }

  setTextFilter(column: GghpDataTableColumn<T>, event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    this.updateFilter(column.key, { text: target.value });
  }

  setNumericFilter(
    column: GghpDataTableColumn<T>,
    bound: 'min' | 'max' | 'value',
    event: Event,
  ): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    this.updateFilter(column.key, { [bound]: target.value });
  }

  setNumericOperator(column: GghpDataTableColumn<T>, event: Event): void {
    const target = event.target;
    const filter = this.numericFilterFor(column);
    if (!(target instanceof HTMLSelectElement) || !filter) {
      return;
    }
    const operator = target.value as GghpDataTableNumberOperator;
    if (!filter.operators?.includes(operator)) {
      return;
    }
    this.updateFilter(column.key, {
      operator,
      min: '',
      max: '',
      value: '',
    });
  }

  numericOperator(column: GghpDataTableColumn<T>): GghpDataTableNumberOperator {
    const filter = this.numericFilterFor(column);
    if (!filter) {
      return 'range';
    }
    const operator = this.filterState(column.key).operator;
    return filter.operators?.includes(operator) ? operator : (filter.operators?.[0] ?? 'range');
  }

  numericOperatorLabel(operator: GghpDataTableNumberOperator): string {
    switch (operator) {
      case 'equal':
        return 'Equal to';
      case 'greaterThan':
        return 'Greater than';
      case 'lessThan':
        return 'Less than';
      default:
        return 'Between';
    }
  }

  setSelectFilter(column: GghpDataTableColumn<T>, event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) {
      return;
    }
    this.updateFilter(column.key, { selected: target.value });
  }

  clearFilters(): void {
    this.columnFilters.set({});
    this.page.set(1);
  }

  refreshServerQuery(): void {
    if (this.serverMode()) {
      this.serverQueryChange.emit(this.serverQuery());
    }
  }

  @HostListener('document:click', ['$event'])
  closeChooserOnOutsideClick(event: Event): void {
    if (!this.chooserOpen() || !(event.target instanceof Node)) {
      return;
    }
    const target = event.target;
    const popup = this.elementRef.nativeElement.querySelector('.column-chooser');
    const toggle = this.elementRef.nativeElement.querySelector(
      'button[aria-label="Add filters"], button[aria-label="Close column chooser"]',
    );
    if (popup?.contains(target) || toggle?.contains(target)) {
      return;
    }
    this.closeColumnChooser();
  }

  @HostListener('document:keydown.escape')
  closeChooserOnEscape(): void {
    this.closeColumnChooser();
  }

  openColumnChooser(): void {
    this.columnSearch.set('');
    this.chooserOpen.set(true);
  }

  closeColumnChooser(): void {
    this.chooserOpen.set(false);
  }

  searchColumns(event: Event): void {
    const target = event.target;
    if (target instanceof HTMLInputElement) {
      this.columnSearch.set(target.value);
    }
  }

  setOptionalColumnVisible(key: string, event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const column = this.configuredColumns().find((item) => item.key === key);
    if (!column?.optional) {
      return;
    }
    const next = new Set(this.visibleColumnKeys());
    if (target.checked) {
      next.add(key);
    } else {
      next.delete(key);
    }
    this.commitVisibleOptionalColumns(next);
  }

  resetColumnsToDefaults(): void {
    const defaultOptionalKeys = new Set(
      this.configuredColumns()
        .filter((column) => column.optional && column.defaultVisible === true)
        .map((column) => column.key),
    );
    this.commitVisibleOptionalColumns(defaultOptionalKeys);
  }

  private commitVisibleOptionalColumns(visible: ReadonlySet<string>): void {
    const optionalKeys = new Set(
      this.configuredColumns()
        .filter((column) => column.optional && visible.has(column.key))
        .map((column) => column.key),
    );
    const nextVisible = new Set(
      this.configuredColumns()
        .filter((column) => !column.optional || optionalKeys.has(column.key))
        .map((column) => column.key),
    );
    const preferenceKey = this.columnPreferenceKey();
    if (preferenceKey) {
      try {
        localStorage.setItem(preferenceKey, JSON.stringify([...optionalKeys]));
      } catch {
        // Column preferences remain usable for the current session.
      }
    }
    this.visibleColumnKeys.set(nextVisible);
    this.visibleColumnsChange.emit(this.visibleColumns().map((column) => column.key));
    this.page.set(1);
  }

  isOptionalColumnVisible(key: string): boolean {
    return this.visibleColumnKeys().has(key);
  }

  isRowSelected(row: T): boolean {
    return this.selectionConfig()?.selectedKeys.has(this.rowIdentity()(row)) ?? false;
  }

  toggleRowSelection(row: T, event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const next = new Set(this.selectionConfig()?.selectedKeys ?? []);
    const key = this.rowIdentity()(row);
    if (target.checked) {
      next.add(key);
    } else {
      next.delete(key);
    }
    this.selectionChange.emit(next);
  }

  toggleAllFiltered(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const next = new Set(this.selectionConfig()?.selectedKeys ?? []);
    for (const row of this.filteredRows()) {
      const key = this.rowIdentity()(row);
      if (target.checked) {
        next.add(key);
      } else {
        next.delete(key);
      }
    }
    this.selectionChange.emit(next);
  }

  isRowExpanded(row: T): boolean {
    return this.expandableConfig()?.expandedKeys.has(this.rowIdentity()(row)) ?? false;
  }

  toggleRowExpansion(row: T): void {
    const config = this.expandableConfig();
    if (!config) {
      return;
    }
    const key = this.rowIdentity()(row);
    const next = new Set(config.expandedKeys);
    if (next.has(key)) {
      next.delete(key);
    } else {
      next.add(key);
    }
    this.expandedChange.emit(next);
  }

  handleRowClick(row: T, event: MouseEvent): void {
    if (!this.expandableConfig()) {
      return;
    }
    const target = event.target;
    if (
      !(target instanceof Element) ||
      target.closest('button, input, select, textarea, a, label, [role="button"]')
    ) {
      return;
    }
    this.toggleRowExpansion(row);
  }

  detailsId(row: T): string {
    return (
      this.expandableConfig()?.detailsId?.(row) ??
      `gghp-data-table-detail-${this.instanceId}-${encodeURIComponent(this.rowIdentity()(row))}`
    );
  }

  rowLabel(row: T): string {
    return (
      this.expandableConfig()?.rowLabel?.(row) ??
      this.selectionConfig()?.rowLabel?.(row) ??
      this.rowIdentity()(row)
    );
  }

  isActionDisabled(action: GghpDataTableAction<T>): boolean {
    const disabled = action.disabled;
    return typeof disabled === 'function' ? disabled(this.actionContext()) : (disabled ?? false);
  }

  emitAction(action: GghpDataTableAction<T>): void {
    if (this.isActionDisabled(action)) {
      return;
    }
    this.action.emit({
      actionId: action.id,
      ...this.actionContext(),
    });
  }

  setPageSize(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) {
      return;
    }
    const value = Number(target.value);
    if (this.pageSizeOptions().includes(value)) {
      this.pageSize.set(value);
      this.page.set(1);
    }
  }

  setPage(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) {
      return;
    }
    const value = Number(target.value);
    if (Number.isInteger(value) && value >= 1 && value <= this.pageCount()) {
      this.page.set(value);
    }
  }

  firstPage(): void {
    this.page.set(1);
  }

  previousPage(): void {
    this.page.update((current) => Math.max(1, current - 1));
  }

  nextPage(): void {
    this.page.update((current) => Math.min(this.pageCount(), current + 1));
  }

  lastPage(): void {
    this.page.set(this.pageCount());
  }

  private updateFilter(key: string, value: Partial<ColumnFilterState>): void {
    this.columnFilters.update((filters) => ({
      ...filters,
      [key]: {
        ...EMPTY_FILTER,
        ...filters[key],
        ...value,
      },
    }));
    this.page.set(1);
  }

  private matchesFilter(
    row: T,
    column: GghpDataTableColumn<T>,
    state: ColumnFilterState | undefined,
  ): boolean {
    if (!state) {
      return true;
    }
    const filter = this.filterFor(column);
    if (filter.type === 'text') {
      const value = filter.value ? filter.value(row) : column.value(row);
      if (state.selected !== '' && String(value) !== state.selected) {
        return false;
      }
      if (state.text.trim()) {
        return (
          value !== null &&
          value !== undefined &&
          String(value).toLocaleLowerCase().includes(state.text.trim().toLocaleLowerCase())
        );
      }
    }
    if (filter.type === 'select' && state.selected !== '') {
      const value = filter.value ? filter.value(row) : column.value(row);
      const option = filter.options.find((item) => String(item.value) === state.selected);
      if ((typeof value !== 'string' && typeof value !== 'number') || !option) {
        return false;
      }
      return filter.matches
        ? filter.matches(row, value, option.value)
        : String(value) === state.selected;
    }
    const numericFilter = this.numericFilterFor(column);
    if (numericFilter && !this.matchesNumericFilter(row, column, numericFilter, state)) {
      return false;
    }
    return true;
  }

  private matchesNumericFilter(
    row: T,
    column: GghpDataTableColumn<T>,
    filter: Extract<GghpDataTableFilter<T>, { type: 'number' }>,
    state: ColumnFilterState,
  ): boolean {
    const operator = this.numericOperator(column);
    if (
      operator === 'range' &&
      !state.min.trim() &&
      !state.max.trim()
    ) {
      return true;
    }
    const value = filter.value ? filter.value(row) : column.value(row);
    if (typeof value !== 'number' || !Number.isFinite(value)) {
      return false;
    }
    if (operator === 'range') {
      const minimum = this.parseFilterNumber(state.min);
      const maximum = this.parseFilterNumber(state.max);
      if (
        (minimum !== null && !Number.isFinite(minimum)) ||
        (maximum !== null && !Number.isFinite(maximum))
      ) {
        return false;
      }
      return (minimum === null || value >= minimum) && (maximum === null || value <= maximum);
    }
    if (!state.value.trim()) {
      return true;
    }
    const selected = this.parseFilterNumber(state.value);
    if (selected === null || !Number.isFinite(selected)) {
      return false;
    }
    if (operator === 'equal') {
      return value === selected;
    }
    if (operator === 'greaterThan') {
      return value > selected;
    }
    return value < selected;
  }

  filterFor(column: GghpDataTableColumn<T>): GghpDataTableFilter<T> {
    if (
      column.kind === 'action' &&
      column.filter?.type === 'select' &&
      !column.filter.matches
    ) {
      const cached = this.inferredFilters.get(column);
      if (cached) {
        return cached;
      }
      const filter = {
        ...column.filter,
        options: this.distinctValues(column, column.filter.value).map((value) => ({
          label: String(value),
          value,
        })),
      };
      this.inferredFilters.set(column, filter);
      return filter;
    }
    if (
      column.filter &&
      !(this.isTickerColumn(column) && column.filter.type !== 'text') &&
      !(column.kind === 'action' && column.filter.type !== 'select')
    ) {
      return column.filter;
    }
    const cached = this.inferredFilters.get(column);
    if (cached) {
      return cached;
    }
    const filter = this.inferFilter(column);
    this.inferredFilters.set(column, filter);
    return filter;
  }

  numericFilterFor(
    column: GghpDataTableColumn<T>,
  ): Extract<GghpDataTableFilter<T>, { type: 'number' }> | null {
    const filter = this.filterFor(column);
    if (filter.type === 'number') {
      return filter;
    }
    if (!['currency', 'percent', 'number', 'technical-score'].includes(column.kind ?? '')) {
      return null;
    }
    const cached = this.inferredNumericFilters.get(column);
    if (cached) {
      return cached;
    }
    const numericFilter = {
      type: 'number' as const,
      value: (row: T) => {
        const value = column.value(row);
        return typeof value === 'number' && Number.isFinite(value) ? value : null;
      },
      operators: ['range', 'equal', 'greaterThan', 'lessThan'] as const,
    };
    this.inferredNumericFilters.set(column, numericFilter);
    return numericFilter;
  }

  private inferFilter(column: GghpDataTableColumn<T>): GghpDataTableFilter<T> {
    if (['currency', 'percent', 'number', 'technical-score'].includes(column.kind ?? '')) {
      return {
        type: 'number',
        value: (row) => {
          const value = column.value(row);
          return typeof value === 'number' && Number.isFinite(value) ? value : null;
        },
        operators: ['range', 'equal', 'greaterThan', 'lessThan'],
      };
    }
    const options = this.distinctValues(column);
    if (
      column.kind === 'action' ||
      column.kind === 'badge' ||
      (!this.isTickerColumn(column) &&
        this.rows().length > 1 &&
        options.length < this.rows().length &&
        options.length <= Math.min(12, Math.max(3, Math.ceil(this.rows().length / 3))))
    ) {
      return {
        type: 'select',
        value: (row) => this.textFilterValue(row, column),
        options: options.map((value) => ({ label: String(value), value })),
      };
    }
    return {
      type: 'text',
      value: (row) => this.textFilterValue(row, column),
      placeholder: this.isTickerColumn(column) ? 'Search ticker' : 'Search',
    };
  }

  private isTickerColumn(column: GghpDataTableColumn<T>): boolean {
    return /\b(ticker|symbol|stock)\b/i.test(`${column.key} ${column.label}`);
  }

  private textFilterValue(row: T, column: GghpDataTableColumn<T>): string | number | null {
    const value = column.value(row);
    if (typeof value === 'string' || typeof value === 'number') {
      return value;
    }
    return value === null || value === undefined ? null : this.displayValue(row, column);
  }

  private distinctValues(
    column: GghpDataTableColumn<T>,
    valueForRow?: (row: T) => string | number | null,
  ): (string | number)[] {
    const values = new Map<string, string | number>();
    for (const row of this.rows()) {
      const value = valueForRow ? valueForRow(row) : this.textFilterValue(row, column);
      if (value !== null && value !== '') {
        values.set(`${typeof value}:${String(value)}`, value);
      }
    }
    return Array.from(values.values()).sort((left, right) =>
      String(left).localeCompare(String(right), undefined, {
        numeric: true,
        sensitivity: 'base',
      }),
    );
  }

  private compareRows(
    left: T,
    right: T,
    column: GghpDataTableColumn<T>,
    direction: number,
  ): number {
    if (column.compare) {
      const compared = column.compare(left, right);
      if (compared !== 0) {
        return compared * direction;
      }
    }
    if (!column.compare) {
      const leftValue = column.sortValue ? column.sortValue(left) : column.value(left);
      const rightValue = column.sortValue ? column.sortValue(right) : column.value(right);
      const leftMissing = leftValue === null || leftValue === undefined;
      const rightMissing = rightValue === null || rightValue === undefined;
      if (leftMissing || rightMissing) {
        if (leftMissing !== rightMissing) {
          return column.nullsLast ? (leftMissing ? 1 : -1) : (leftMissing ? -1 : 1) * direction;
        }
      } else if (typeof leftValue === 'number' && typeof rightValue === 'number') {
        const compared = leftValue - rightValue;
        if (compared !== 0) {
          return compared * direction;
        }
      } else {
        const compared = String(leftValue).localeCompare(String(rightValue), undefined, {
          numeric: true,
          sensitivity: 'base',
        });
        if (compared !== 0) {
          return compared * direction;
        }
      }
    }
    return (
      this.rowIdentity()(left).localeCompare(this.rowIdentity()(right), undefined, {
        numeric: true,
        sensitivity: 'base',
      }) * direction
    );
  }

  private parseFilterNumber(value: string): number | null {
    if (!value.trim()) {
      return null;
    }
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : Number.NaN;
  }

  private actionContext(): GghpDataTableActionContext<T> {
    const selected = this.selectionConfig()?.selectedKeys ?? new Set<string>();
    return {
      pageRows: this.pageRows(),
      filteredRows: this.sortedRows(),
      selectedRows: this.rows().filter((row) => selected.has(this.rowIdentity()(row))),
      columns: this.visibleColumns(),
    };
  }
}
