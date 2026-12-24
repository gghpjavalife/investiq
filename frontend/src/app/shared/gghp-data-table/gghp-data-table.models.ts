import { TemplateRef } from '@angular/core';

export type GghpDataTableTone = 'positive' | 'negative' | 'neutral' | 'warning' | 'muted' | 'gold';

export interface GghpDataTableBadge {
  label: string;
  tone?: GghpDataTableTone;
}

export interface GghpDataTableMeter {
  value: number;
  max: number;
  label?: string;
}

export interface GghpDataTableFilterOption {
  label: string;
  value: string | number;
}

export type GghpDataTableNumberOperator = 'range' | 'equal' | 'greaterThan' | 'lessThan';

export type GghpDataTableFilter<T> =
  | {
      type: 'text';
      value?: (row: T) => string | number | null;
      placeholder?: string;
      options?: readonly GghpDataTableFilterOption[];
    }
  | {
      type: 'number';
      value?: (row: T) => number | null;
      placeholder?: string;
      operators?: readonly GghpDataTableNumberOperator[];
    }
  | {
      type: 'select';
      value?: (row: T) => string | number | null;
      options: readonly GghpDataTableFilterOption[];
      matches?: (row: T, value: string | number, selected: string | number) => boolean;
    };

export interface GghpDataTableCellContext<T> {
  $implicit: T;
  row: T;
  rowIndex: number;
  value: unknown;
  formattedValue: string;
}

export interface GghpDataTableColumn<T> {
  key: string;
  label: string;
  value: (row: T) => unknown;
  kind?: 'text' | 'currency' | 'percent' | 'number' | 'action' | 'badge' | 'technical-score';
  formatter?: (value: unknown, row: T) => string;
  renderer?: TemplateRef<GghpDataTableCellContext<T>>;
  sortable?: boolean;
  sortValue?: (row: T) => string | number | null;
  compare?: (left: T, right: T) => number;
  nullsLast?: boolean;
  filter?: GghpDataTableFilter<T>;
  optional?: boolean;
  defaultVisible?: boolean;
  width?: string;
  preferredWidth?: string;
  minWidth?: string;
  maxWidth?: string;
  tone?: (row: T, value: unknown) => GghpDataTableTone | null;
  badges?: (row: T) => readonly GghpDataTableBadge[];
  meter?: (row: T, value: unknown) => GghpDataTableMeter | null;
  dataAttribute?: 'action' | 'gate' | 'financial-sign';
  defaultSortDirection?: 'asc' | 'desc';
}

export interface GghpDataTableSort {
  key: string;
  direction: 'asc' | 'desc';
}

export interface GghpDataTableServerQuery {
  page: number;
  size: number;
  sort: string;
  direction: 'asc' | 'desc';
  filters: Readonly<Record<string, {
    text: string;
    min: string;
    max: string;
    selected: string;
    operator: GghpDataTableNumberOperator;
    value: string;
  }>>;
}

export interface GghpDataTableSelection<T> {
  selectedKeys: ReadonlySet<string>;
  selectAllLabel?: string;
  rowLabel?: (row: T) => string;
}

export interface GghpDataTableDetailContext<T> {
  $implicit: T;
  row: T;
  rowIndex: number;
  rowId: string;
}

export interface GghpDataTableExpandable<T> {
  template: TemplateRef<GghpDataTableDetailContext<T>>;
  expandedKeys: ReadonlySet<string>;
  rowLabel?: (row: T) => string;
  detailsId?: (row: T) => string;
}

export interface GghpDataTableActionContext<T> {
  pageRows: readonly T[];
  filteredRows: readonly T[];
  selectedRows: readonly T[];
  columns: readonly GghpDataTableColumn<T>[];
}

export interface GghpDataTableAction<T> {
  id: string;
  label: string;
  placement: 'toolbar' | 'footer';
  variant?: 'primary' | 'default' | 'danger';
  disabled?: boolean | ((context: GghpDataTableActionContext<T>) => boolean);
}

export interface GghpDataTableActionEvent<T> extends GghpDataTableActionContext<T> {
  actionId: string;
}
