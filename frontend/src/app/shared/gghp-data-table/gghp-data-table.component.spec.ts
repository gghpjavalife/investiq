import { Component, OnInit, TemplateRef, ViewChild } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { vi } from 'vitest';
import { GghpDataTableComponent } from './gghp-data-table.component';
import {
  type GghpDataTableActionEvent,
  type GghpDataTableCellContext,
  type GghpDataTableColumn,
  type GghpDataTableDetailContext,
  type GghpDataTableExpandable,
} from './gghp-data-table.models';

interface TestRow {
  id: string;
  name: string;
  score: number | null;
  action: string;
}

@Component({
  standalone: true,
  imports: [GghpDataTableComponent],
  template: `
    <ng-template #cell let-row="row" let-value="value">
      <span class="custom-renderer">{{ row.name }}:{{ value }}</span>
    </ng-template>
    <app-gghp-data-table [rows]="rows" [columns]="columns" [rowIdentity]="rowIdentity" />
  `,
})
class RendererHostComponent implements OnInit {
  @ViewChild('cell', { static: true })
  private cell!: TemplateRef<GghpDataTableCellContext<TestRow>>;

  readonly rows: readonly TestRow[] = [
    { id: 'rendered', name: 'Rendered', score: 1, action: 'BUY' },
  ];
  readonly rowIdentity = (row: TestRow): string => row.id;
  columns: readonly GghpDataTableColumn<TestRow>[] = [];

  ngOnInit(): void {
    this.columns = [
      {
        key: 'name',
        label: 'Name',
        value: (row) => row.name,
        renderer: this.cell,
      },
    ];
  }
}

@Component({
  standalone: true,
  imports: [GghpDataTableComponent],
  template: `
    <ng-template #details let-row="row">
      <span class="row-detail">{{ row.name }}</span>
    </ng-template>
    <app-gghp-data-table
      [rows]="rows"
      [columns]="columns"
      [rowIdentity]="rowIdentity"
      [selectionConfig]="selectionConfig"
      [expandableConfig]="expandableConfig"
      (expandedChange)="updateExpanded($event)"
    />
  `,
})
class ExpandableHostComponent implements OnInit {
  @ViewChild('details', { static: true })
  private details!: TemplateRef<GghpDataTableDetailContext<TestRow>>;

  readonly rows: readonly TestRow[] = [{ id: 'alpha', name: 'Alpha', score: 2, action: 'BUY' }];
  readonly columns: readonly GghpDataTableColumn<TestRow>[] = [
    { key: 'symbol', label: 'TICKER', value: (row) => row.name },
  ];
  readonly rowIdentity = (row: TestRow): string => row.id;
  readonly selectionConfig = {
    selectedKeys: new Set<string>(),
    rowLabel: (row: TestRow) => row.name,
  };
  expandableConfig: GghpDataTableExpandable<TestRow> | null = null;

  ngOnInit(): void {
    this.expandableConfig = { template: this.details, expandedKeys: new Set<string>() };
  }

  updateExpanded(expandedKeys: ReadonlySet<string>): void {
    if (this.expandableConfig) {
      this.expandableConfig = { ...this.expandableConfig, expandedKeys };
    }
  }
}

describe('GghpDataTableComponent', () => {
  const rows: readonly TestRow[] = [
    { id: 'one', name: 'Alpha', score: 2, action: 'BUY' },
    { id: 'two', name: 'Beta', score: 10, action: 'WATCH' },
    { id: 'three', name: 'Gamma', score: 3, action: 'BUY' },
  ];

  const columns: readonly GghpDataTableColumn<TestRow>[] = [
    {
      key: 'name',
      label: 'Name',
      value: (row) => row.name,
      filter: { type: 'text' },
    },
    {
      key: 'score',
      label: 'Score',
      value: (row) => row.score,
      sortValue: (row) => row.score,
      kind: 'number',
      filter: {
        type: 'number',
        operators: ['range', 'equal', 'greaterThan', 'lessThan'],
      },
    },
    {
      key: 'action',
      label: 'Action',
      value: (row) => row.action,
      filter: {
        type: 'select',
        options: [
          { label: 'Buy', value: 'BUY' },
          { label: 'Watch', value: 'WATCH' },
        ],
      },
    },
    {
      key: 'id',
      label: 'Identifier',
      value: (row) => row.id,
      optional: true,
      defaultVisible: false,
    },
  ];

  async function createTable(columnPreferenceKey?: string) {
    await TestBed.configureTestingModule({
      imports: [GghpDataTableComponent],
    }).compileComponents();
    const fixture = TestBed.createComponent(GghpDataTableComponent<TestRow>);
    fixture.componentRef.setInput('rows', rows);
    fixture.componentRef.setInput('columns', columns);
    fixture.componentRef.setInput('rowIdentity', (row: TestRow) => row.id);
    fixture.componentRef.setInput('defaultSort', { key: 'score', direction: 'asc' });
    fixture.componentRef.setInput('pageSizeOptions', [2, 3]);
    fixture.componentRef.setInput('initialPageSize', 2);
    if (columnPreferenceKey) {
      fixture.componentRef.setInput('columnPreferenceKey', columnPreferenceKey);
    }
    fixture.detectChanges();
    return fixture;
  }

  it('sorts raw numeric values and changes direction when a sortable header is clicked', async () => {
    const fixture = await createTable();
    const body = fixture.nativeElement.querySelector('tbody') as HTMLTableSectionElement;

    expect(body.textContent).toContain('Alpha');
    expect(body.textContent?.indexOf('Alpha')).toBeLessThan(
      body.textContent?.indexOf('Gamma') ?? 0,
    );

    (
      fixture.nativeElement.querySelector('[aria-label="Sort by Score"]') as HTMLButtonElement
    ).click();
    fixture.detectChanges();

    expect(body.textContent?.indexOf('Beta')).toBeLessThan(body.textContent?.indexOf('Gamma') ?? 0);
    fixture.destroy();
  });

  it('uses direction-aware null placement and deterministic identity tie-breaking', async () => {
    const fixture = await createTable();
    fixture.componentRef.setInput('rows', [
      { id: 'two', name: 'Two', score: 4, action: 'BUY' },
      { id: 'missing', name: 'Missing', score: null, action: 'WATCH' },
      { id: 'low', name: 'Low', score: 1, action: 'BUY' },
      { id: 'one', name: 'One', score: 4, action: 'BUY' },
    ]);
    fixture.componentRef.setInput('pageSizeOptions', [10]);
    fixture.componentRef.setInput('initialPageSize', 10);
    fixture.detectChanges();

    const names = (): string[] =>
      Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr')).map(
        (row) => row.querySelector('td')?.textContent?.trim() ?? '',
      );
    expect(names()).toEqual(['Missing', 'Low', 'One', 'Two']);
      const missingScore = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr'),
      )
        .find((row) => row.textContent?.includes('Missing'))
        ?.querySelectorAll('td')[1] as HTMLTableCellElement | undefined;
      expect(missingScore?.textContent?.trim()).toBe('—');
      expect(missingScore?.classList.contains('column-align-left')).toBe(true);

    (
      fixture.nativeElement.querySelector('[aria-label="Sort by Score"]') as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    expect(names()).toEqual(['Two', 'One', 'Low', 'Missing']);
    fixture.destroy();
  });

  it('uses shared widths and left-aligns headers, filters, and values', async () => {
    const fixture = await createTable();
    fixture.componentRef.setInput('columns', [
      {
        ...columns[0],
        preferredWidth: '10rem',
        minWidth: '9rem',
      },
      {
        ...columns[1],
        preferredWidth: '7.5rem',
        minWidth: '6.5rem',
      },
    ]);
    fixture.componentRef.setInput('selectionConfig', { selectedKeys: new Set<string>() });
    fixture.detectChanges();

    const table = fixture.nativeElement.querySelector('table') as HTMLTableElement;
    const configuredWidths = Array.from(
      table.querySelectorAll('colgroup col'),
    ) as HTMLTableColElement[];
    expect(configuredWidths.map((column) => column.style.width)).toEqual([
      '2.5rem',
      '10rem',
      '7.5rem',
    ]);
    expect(configuredWidths[0].classList.contains('selection-column')).toBe(true);

    const scoreHeader = table.querySelector(
      'button[aria-label="Sort by Score"]',
    )?.closest('th') as HTMLTableCellElement;
    const scoreIndex = Array.from(scoreHeader.parentElement?.children ?? []).indexOf(scoreHeader);
    const filterCell = table.querySelector('.column-filter-row')?.children[
      scoreIndex
    ] as HTMLTableCellElement;
    const valueCell = table.querySelector('tbody tr')?.children[
      scoreIndex
    ] as HTMLTableCellElement;

    expect(scoreHeader.classList.contains('column-align-left')).toBe(true);
    expect(scoreHeader.classList.contains('column-align-right')).toBe(false);
    expect(filterCell.classList.contains('column-align-left')).toBe(true);
    expect(filterCell.querySelector('.column-filter-trigger')).not.toBeNull();
    expect(valueCell.classList.contains('column-align-left')).toBe(true);
    expect(scoreHeader.style.width).toBe('');
    expect(filterCell.style.width).toBe('');
    expect(valueCell.style.width).toBe('');
    fixture.destroy();
  });

  it('keeps missing values last in either direction when configured', async () => {
    const fixture = await createTable();
    fixture.componentRef.setInput('rows', [
      { id: 'missing', name: 'Missing', score: null, action: 'WATCH' },
      { id: 'high', name: 'High', score: 10, action: 'BUY' },
      { id: 'low', name: 'Low', score: 1, action: 'BUY' },
    ]);
    fixture.componentRef.setInput('pageSizeOptions', [10]);
    fixture.componentRef.setInput('initialPageSize', 10);
    fixture.componentRef.setInput(
      'columns',
      columns.map((column) => (column.key === 'score' ? { ...column, nullsLast: true } : column)),
    );
    fixture.detectChanges();

    const names = (): string[] =>
      Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr')).map(
        (row) => row.querySelector('td')?.textContent?.trim() ?? '',
      );
    expect(names()).toEqual(['Low', 'High', 'Missing']);

    (
      fixture.nativeElement.querySelector('[aria-label="Sort by Score"]') as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    expect(names()).toEqual(['High', 'Low', 'Missing']);
    fixture.destroy();
  });

  it('applies text, numeric, and select filters through inline editors', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;

    const nameTrigger = nativeElement.querySelector(
      '[aria-label="Filter Name"]',
    ) as HTMLButtonElement;
    nameTrigger.click();
    fixture.detectChanges();
    const nameFilter = nativeElement.querySelector(
      'input[aria-label="Filter Name"]',
    ) as HTMLInputElement;
    expect(nameFilter.closest('th')).toBe(nameTrigger.closest('th'));
    nameFilter.value = 'alpha';
    nameFilter.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Beta');

    nameFilter.value = '';
    nameFilter.dispatchEvent(new Event('input', { bubbles: true }));
    (nativeElement.querySelector('[aria-label="Filter Score"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    let minimumScore = nativeElement.querySelector(
      '[aria-label="Minimum Score"]',
    ) as HTMLInputElement;
    minimumScore.value = '3';
    minimumScore.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');

    (nativeElement.querySelector('[aria-label="Filter Action"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const actionFilter = nativeElement.querySelector(
      'select[aria-label="Filter Action"]',
    ) as HTMLSelectElement;
    actionFilter.value = 'WATCH';
    actionFilter.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Beta');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Gamma');

    actionFilter.value = '';
    actionFilter.dispatchEvent(new Event('change', { bubbles: true }));
    minimumScore = nativeElement.querySelector('[aria-label="Minimum Score"]') as HTMLInputElement;
    minimumScore.value = '';
    minimumScore.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    fixture.destroy();
  });

  it('combines exact-value and text search for optional text fields', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput(
      'columns',
      columns.map((column) =>
        column.key === 'name'
          ? {
              ...column,
              filter: {
                type: 'text' as const,
                value: (row: TestRow) => row.name,
                options: [
                  { label: 'Alpha', value: 'Alpha' },
                  { label: 'Beta', value: 'Beta' },
                  { label: 'Gamma', value: 'Gamma' },
                ],
              },
            }
          : column,
      ),
    );
    fixture.detectChanges();

    (nativeElement.querySelector('[aria-label="Filter Name"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const exactValue = nativeElement.querySelector(
      'select[aria-label="Exact value Name"]',
    ) as HTMLSelectElement;
    exactValue.value = 'Beta';
    exactValue.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Beta');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');

    const search = nativeElement.querySelector(
      'input[aria-label="Filter Name"]',
    ) as HTMLInputElement;
    search.value = 'alp';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Beta');

    exactValue.value = '';
    exactValue.dispatchEvent(new Event('change', { bubbles: true }));
    search.value = '';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    fixture.destroy();
  });

  it('provides default text and numeric filters for every displayed data column', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('columns', [
      { key: 'ticker', label: 'TICKER', value: (row: TestRow) => row.name, kind: 'text' },
      {
        key: 'score',
        label: 'Score',
        value: (row: TestRow) => row.score,
        kind: 'percent',
      },
      { key: 'cash', label: 'Cash', value: (row: TestRow) => row.score, kind: 'currency' },
      { key: 'count', label: 'Count', value: (row: TestRow) => row.score, kind: 'number' },
      {
        key: 'rating',
        label: 'Rating',
        value: (row: TestRow) => row.score,
        kind: 'technical-score',
      },
      { key: 'action', label: 'Action', value: (row: TestRow) => row.action, kind: 'action' },
      {
        key: 'status',
        label: 'Status',
        value: (row: TestRow) => row.action,
        kind: 'badge',
        sortable: false,
      },
    ]);
    fixture.detectChanges();

    expect(nativeElement.querySelectorAll('.column-filter-trigger')).toHaveLength(7);
    expect(nativeElement.querySelectorAll('[aria-label="Clear filters"]')).toHaveLength(1);
    expect(nativeElement.querySelector('.clear-column-filter')).toBeNull();
    expect(nativeElement.querySelector('.column-filter')).toBeNull();
    expect(nativeElement.querySelector('[aria-label="Sort by Status"]')).toBeNull();
    expect(nativeElement.querySelector('[aria-label="Sort by Score"]')).not.toBeNull();
    expect(
      Array.from(nativeElement.querySelectorAll('.column-filter-trigger')).every(
        (trigger) => trigger.textContent?.trim() === '▶ Filter',
      ),
    ).toBe(true);

    (nativeElement.querySelector('[aria-label="Filter TICKER"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const nameFilter = nativeElement.querySelector(
      'input[aria-label="Filter TICKER"]',
    ) as HTMLInputElement;
    expect(nameFilter.type).toBe('text');
    expect(nameFilter.closest('th')).toBe(
      nativeElement.querySelector('[aria-label="Filter TICKER"]')?.closest('th'),
    );
    nameFilter.value = 'gam';
    nameFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');

    nameFilter.value = '';
    nameFilter.dispatchEvent(new Event('input', { bubbles: true }));
    (nativeElement.querySelector('[aria-label="Filter Action"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const actionFilter = nativeElement.querySelector(
      'select[aria-label="Filter Action"]',
    ) as HTMLSelectElement;
    expect(Array.from(actionFilter.options).map((option) => option.value)).toEqual([
      '',
      'BUY',
      'WATCH',
    ]);
    actionFilter.value = 'WATCH';
    actionFilter.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelectorAll('.column-filter')).toHaveLength(2);
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Beta');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Gamma');

    actionFilter.value = '';
    actionFilter.dispatchEvent(new Event('change', { bubbles: true }));
    (nativeElement.querySelector('[aria-label="Filter Score"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelectorAll('.column-filter')).toHaveLength(3);
    const minimumScore = nativeElement.querySelector(
      '[aria-label="Minimum Score"]',
    ) as HTMLInputElement;
    minimumScore.value = '3';
    minimumScore.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Beta');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');
    fixture.destroy();
  });

  it('keeps simultaneously expanded editors inside their filter cells', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    const nameTrigger = nativeElement.querySelector(
      '[aria-label="Filter Name"]',
    ) as HTMLButtonElement;
    const actionTrigger = nativeElement.querySelector(
      '[aria-label="Filter Action"]',
    ) as HTMLButtonElement;
    nameTrigger.click();
    actionTrigger.click();
    fixture.detectChanges();

    expect(nameTrigger.getAttribute('aria-expanded')).toBe('true');
    expect(actionTrigger.getAttribute('aria-expanded')).toBe('true');
    expect(nameTrigger.closest('th')?.querySelector('.column-filter')).not.toBeNull();
    expect(actionTrigger.closest('th')?.querySelector('.column-filter')).not.toBeNull();
    expect(nativeElement.querySelectorAll('.column-filter')).toHaveLength(2);
    expect(nativeElement.querySelector('.column-filter-popover')).toBeNull();
    fixture.destroy();
  });

  it('combines column filters and clears them together while resetting pagination', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('pageSizeOptions', [1, 2]);
    fixture.componentRef.setInput('initialPageSize', 1);
    fixture.detectChanges();

    (nativeElement.querySelector('[aria-label="Filter Name"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const nameFilter = nativeElement.querySelector(
      'input[aria-label="Filter Name"]',
    ) as HTMLInputElement;
    nameFilter.value = 'a';
    nameFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();

    (nativeElement.querySelector('[aria-label="Filter Action"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const actionFilter = nativeElement.querySelector(
      'select[aria-label="Filter Action"]',
    ) as HTMLSelectElement;
    actionFilter.value = 'BUY';
    actionFilter.dispatchEvent(new Event('change', { bubbles: true }));
    fixture.detectChanges();

    (nativeElement.querySelector('[aria-label="Filter Score"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const minimumScore = nativeElement.querySelector(
      '[aria-label="Minimum Score"]',
    ) as HTMLInputElement;
    minimumScore.value = '2';
    minimumScore.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();

    expect(fixture.componentInstance.filteredRows().map((row) => row.name)).toEqual([
      'Alpha',
      'Gamma',
    ]);
    fixture.componentInstance.nextPage();
    fixture.detectChanges();
    expect(fixture.componentInstance.page()).toBe(2);
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');

    (nativeElement.querySelector('[aria-label="Clear filters"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.componentInstance.columnFilters()).toEqual({});
    expect(fixture.componentInstance.page()).toBe(1);
    expect(fixture.componentInstance.filteredRows()).toHaveLength(3);
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelectorAll('.column-filter')).toHaveLength(3);
    expect(
      (nativeElement.querySelector('input[aria-label="Filter Name"]') as HTMLInputElement).value,
    ).toBe('');
    expect(
      (nativeElement.querySelector('select[aria-label="Filter Action"]') as HTMLSelectElement)
        .value,
    ).toBe('');
    fixture.destroy();
  });

  it('hides an empty selection summary while keeping the toolbar action', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('selectionConfig', { selectedKeys: new Set<string>() });
    fixture.componentRef.setInput('selectionSummary', '0 selected');
    fixture.componentRef.setInput('toolbarActions', [
      { id: 'add-to-cart', label: 'Add to cart', placement: 'toolbar' },
    ]);
    fixture.detectChanges();

    expect(nativeElement.querySelector('.selection-count')).toBeNull();
    expect(nativeElement.textContent).toContain('Add to cart');

    fixture.componentRef.setInput('selectionConfig', { selectedKeys: new Set(['one']) });
    fixture.componentRef.setInput('selectionSummary', '1 selected');
    fixture.detectChanges();
    expect(nativeElement.querySelector('.selection-count')?.textContent).toBe('1 selected');
    fixture.destroy();
  });

  it('supports equal, greater-than, less-than, and inclusive numeric-range filters', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    (nativeElement.querySelector('[aria-label="Filter Score"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const operator = nativeElement.querySelector(
      'select[aria-label="Comparison for Score"]',
    ) as HTMLSelectElement;
    const setOperator = (value: string): void => {
      operator.value = value;
      operator.dispatchEvent(new Event('change', { bubbles: true }));
      fixture.detectChanges();
    };
    const setValue = (label: string, value: string): void => {
      const input = nativeElement.querySelector(
        `input[aria-label="${label} Score"]`,
      ) as HTMLInputElement;
      input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      fixture.detectChanges();
    };

    setOperator('equal');
    setValue('Equal to', '3');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Alpha');

    setOperator('greaterThan');
    setValue('Greater than', '3');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Beta');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Gamma');

    setOperator('lessThan');
    setValue('Less than', '3');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Gamma');

    setOperator('range');
    const minimum = nativeElement.querySelector(
      'input[aria-label="Minimum Score"]',
    ) as HTMLInputElement;
    const maximum = nativeElement.querySelector(
      'input[aria-label="Maximum Score"]',
    ) as HTMLInputElement;
    minimum.value = '2';
    maximum.value = '3';
    minimum.dispatchEvent(new Event('input', { bubbles: true }));
    maximum.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Gamma');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Beta');
    fixture.destroy();
  });

  it('shows and hides optional columns immediately and restores saved visibility', async () => {
    const preferenceKey = 'gghp-data-table-test-columns';
    localStorage.removeItem(preferenceKey);
    const fixture = await createTable(preferenceKey);
    const nativeElement = fixture.nativeElement as HTMLElement;

    expect(nativeElement.querySelector('th')?.textContent).not.toContain('Identifier');
    (
      nativeElement.querySelector(
        'button[aria-controls^="gghp-data-table-columns"]',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    expect(
      nativeElement.querySelector('[role="dialog"][aria-label="Choose columns"]'),
    ).not.toBeNull();
    expect(nativeElement.textContent).not.toContain('Advanced filters');
    expect(nativeElement.textContent).toContain('Reset columns');
    expect(nativeElement.textContent).not.toContain('Done');

    const search = nativeElement.querySelector('[aria-label="Search fields"]') as HTMLInputElement;
    search.value = 'identifier';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    (nativeElement.querySelector('.column-options input') as HTMLInputElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('thead')?.textContent).toContain('Identifier');
    expect(localStorage.getItem(preferenceKey)).toContain('id');

    (nativeElement.querySelector('.column-options label') as HTMLLabelElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('thead')?.textContent).not.toContain('Identifier');
    (nativeElement.querySelector('.column-options input') as HTMLInputElement).click();
    fixture.detectChanges();
    fixture.destroy();

    TestBed.resetTestingModule();
    const restoredFixture = await createTable(preferenceKey);
    expect(restoredFixture.nativeElement.querySelector('thead')?.textContent).toContain(
      'Identifier',
    );
    restoredFixture.destroy();
    localStorage.removeItem(preferenceKey);
  });

  it('closes the column chooser on outside click and Escape', async () => {
    const fixture = await createTable();
    const nativeElement = fixture.nativeElement as HTMLElement;
    const toggle = nativeElement.querySelector(
      'button[aria-controls^="gghp-data-table-columns"]',
    ) as HTMLButtonElement;

    toggle.click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('.column-chooser')).not.toBeNull();
    expect(getComputedStyle(nativeElement.querySelector('.column-chooser')!).overflowY)
      .toBe('auto');
    expect(Number.parseFloat(
      getComputedStyle(nativeElement.querySelector('.column-chooser')!).maxHeight,
    )).toBeLessThanOrEqual(520);

    toggle.click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('.column-chooser')).toBeNull();

    toggle.click();
    fixture.detectChanges();
    document.body.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('.column-chooser')).toBeNull();

    toggle.click();
    fixture.detectChanges();
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    expect(nativeElement.querySelector('.column-chooser')).toBeNull();
    fixture.destroy();
  });

  it('deduplicates configured column keys without changing selected rows or active filters', async () => {
    const fixture = await createTable();
    const component = fixture.componentInstance;
    const nativeElement = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('columns', [...columns, columns[0]]);
    fixture.componentRef.setInput('selectionConfig', {
      selectedKeys: new Set(['one']),
      rowLabel: (row: TestRow) => row.name,
    });
    fixture.detectChanges();

    (nativeElement.querySelector('[aria-label="Filter Name"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    const nameFilter = nativeElement.querySelector(
      'input[aria-label="Filter Name"]',
    ) as HTMLInputElement;
    nameFilter.value = 'alpha';
    nameFilter.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    (
      nativeElement.querySelector(
        'button[aria-controls^="gghp-data-table-columns"]',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    const search = nativeElement.querySelector(
      'input[aria-label="Search fields"]',
    ) as HTMLInputElement;
    search.value = 'identifier';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    (nativeElement.querySelector('.column-options input') as HTMLInputElement).click();
    fixture.detectChanges();

    expect(nativeElement.querySelectorAll('thead th[scope="col"]')).toHaveLength(5);
    expect(nativeElement.querySelector('tbody')?.textContent).toContain('Alpha');
    expect(nativeElement.querySelector('tbody')?.textContent).not.toContain('Beta');
    expect(
      (nativeElement.querySelector('input[aria-label="Select Alpha"]') as HTMLInputElement).checked,
    ).toBe(true);
    expect(component.filterState('name').text).toBe('alpha');
    fixture.destroy();
  });

  it('renders cells through the configured typed template renderer', async () => {
    await TestBed.configureTestingModule({
      imports: [RendererHostComponent],
    }).compileComponents();
    const fixture = TestBed.createComponent(RendererHostComponent);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.custom-renderer')?.textContent).toBe(
      'Rendered:Rendered',
    );
    fixture.destroy();
  });

  it('expands from a row click without treating selection as an expansion click', async () => {
    await TestBed.configureTestingModule({
      imports: [ExpandableHostComponent],
    }).compileComponents();
    const fixture = TestBed.createComponent(ExpandableHostComponent);
    fixture.detectChanges();
    const nativeElement = fixture.nativeElement as HTMLElement;
    const row = nativeElement.querySelector('tbody tr') as HTMLTableRowElement;
    const utilityColumns = Array.from(
      nativeElement.querySelectorAll('colgroup col'),
    ) as HTMLTableColElement[];

    expect(utilityColumns.map((column) => column.style.width)).toEqual([
      '2.5rem',
      '2.5rem',
      '',
    ]);
    expect(utilityColumns[0].classList.contains('expansion-column')).toBe(true);
    expect(utilityColumns[1].classList.contains('selection-column')).toBe(true);
    const table = nativeElement.querySelector('.holdings-table') as HTMLTableElement;
    expect(table.style.getPropertyValue('--expansion-sticky-offset')).toBe('2.5rem');
    expect(table.style.getPropertyValue('--selection-sticky-offset')).toBe('2.5rem');
    expect(nativeElement.querySelector('thead .ticker-cell')).not.toBeNull();
    expect(nativeElement.querySelector('.column-filter-row .ticker-cell')).not.toBeNull();
    expect(row.querySelector('.ticker-cell')).not.toBeNull();
    expect(row.getAttribute('data-expanded')).toBeNull();
    (row.querySelector('input[type="checkbox"]') as HTMLInputElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('.holding-details-row')).toBeNull();
    expect(row.getAttribute('data-expanded')).toBeNull();

    (row.querySelectorAll('td')[2] as HTMLTableCellElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('.row-detail')?.textContent).toContain('Alpha');
    expect(row.getAttribute('data-expanded')).toBe('true');

    (row.querySelectorAll('td')[2] as HTMLTableCellElement).click();
    fixture.detectChanges();
    expect(nativeElement.querySelector('.holding-details-row')).toBeNull();
    expect(row.getAttribute('data-expanded')).toBeNull();
    fixture.destroy();
  });

  it('emits selection and visible-page action context and supports page-size changes', async () => {
    const fixture = await createTable();
    const component = fixture.componentInstance;
    const selection = vi.fn();
    const actions: GghpDataTableActionEvent<TestRow>[] = [];
    component.selectionChange.subscribe(selection);
    component.action.subscribe((event) => actions.push(event));
    fixture.componentRef.setInput('selectionConfig', {
      selectedKeys: new Set<string>(),
      selectAllLabel: 'Select all rows',
    });
    fixture.componentRef.setInput('footerActions', [
      { id: 'copy-page', label: 'Copy page', placement: 'footer' },
      { id: 'download-csv', label: 'Download CSV', placement: 'footer' },
    ]);
    fixture.detectChanges();

    (
      fixture.nativeElement.querySelector('[aria-label="Select all rows"]') as HTMLInputElement
    ).click();
    expect(selection).toHaveBeenCalledWith(new Set(['one', 'two', 'three']));

    (fixture.nativeElement.querySelector('[aria-label="Next page"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('tbody')?.textContent).toContain('Beta');

    const pageSize = fixture.nativeElement.querySelector('.page-size select') as HTMLSelectElement;
    pageSize.value = '3';
    pageSize.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    (
      Array.from(
        fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>,
      ).find((button) => button.textContent?.includes('Copy page')) as HTMLButtonElement
    ).click();
    (
      Array.from(
        fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>,
      ).find((button) => button.textContent?.includes('Download CSV')) as HTMLButtonElement
    ).click();
    expect(actions[0].pageRows.map((row) => row.id)).toEqual(['one', 'three', 'two']);
    expect(actions[1].filteredRows.map((row) => row.id)).toEqual(['one', 'three', 'two']);
    expect(actions.map((event) => event.actionId)).toEqual(['copy-page', 'download-csv']);
    expect(actions[0].columns.map((column) => column.key)).toEqual(['name', 'score', 'action']);
    fixture.destroy();
  });

  it('can omit optional table controls for screens whose source workflow has none', async () => {
    const fixture = await createTable();
    fixture.componentRef.setInput('showColumnControls', false);
    fixture.componentRef.setInput('showFilterRow', false);
    fixture.componentRef.setInput('showPagination', false);
    fixture.detectChanges();

    const nativeElement = fixture.nativeElement as HTMLElement;
    expect(nativeElement.querySelector('[aria-label="Add filters"]')).toBeNull();
    expect(nativeElement.querySelector('.column-filter-row')).toBeNull();
    expect(nativeElement.querySelector('.pagination')).toBeNull();
    expect(nativeElement.textContent).toContain('Alpha');
    fixture.destroy();
  });

  it('emits server-side pagination state without slicing the loaded page', async () => {
    const fixture = await createTable();
    const querySpy = vi.fn();
    fixture.componentRef.setInput('serverMode', true);
    fixture.componentRef.setInput('totalRows', 31);
    fixture.componentInstance.serverQueryChange.subscribe(querySpy);
    fixture.detectChanges();

    expect(fixture.componentInstance.pageRows()).toHaveLength(3);
    expect(fixture.componentInstance.pageCount()).toBe(16);
    expect(querySpy).toHaveBeenLastCalledWith({
      page: 1,
      size: 2,
      sort: 'score',
      direction: 'asc',
      filters: {},
    });

    fixture.componentInstance.nextPage();
    fixture.detectChanges();
    expect(querySpy).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }));
    fixture.destroy();
  });

  it('shows loading, empty, and error states without inventing rows', async () => {
    const fixture = await createTable();
    fixture.componentRef.setInput('rows', []);
    fixture.componentRef.setInput('loading', true);
    fixture.componentRef.setInput('error', 'Table data failed to load.');
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[role="status"]')?.textContent).toContain(
      'Loading',
    );
    expect(fixture.nativeElement.querySelector('[role="alert"]')?.textContent).toContain(
      'failed to load',
    );
    expect(fixture.nativeElement.querySelector('tbody')).toBeNull();
    fixture.destroy();
  });
});
