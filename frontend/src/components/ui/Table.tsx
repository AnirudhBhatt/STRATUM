import type { KeyboardEvent, ReactNode } from 'react';
import { ArrowDown, ArrowUp } from 'lucide-react';
import { cn } from '@/lib/cn';
import { Skeleton } from './Skeleton';

export interface Column<T> {
  key: string;
  header: string;
  cell: (row: T) => ReactNode;
  align?: 'left' | 'right';
  width?: string;
  sortable?: boolean;
}

export interface SortState {
  key: string;
  direction: 'asc' | 'desc';
}

export interface TableProps<T> {
  columns: Column<T>[];
  rows: T[];
  rowKey: (row: T) => string;
  caption: string;
  onRowClick?: (row: T) => void;
  selectedKey?: string;
  sort?: SortState;
  onSortChange?: (sort: SortState) => void;
  loading?: boolean;
  empty?: ReactNode;
  className?: string;
}

/** Data table: sticky header, row hover, rows reachable and activatable with the keyboard when clickable. */
export function Table<T>({
  columns, rows, rowKey, caption, onRowClick, selectedKey, sort, onSortChange, loading, empty, className,
}: TableProps<T>) {
  const onRowKey = (event: KeyboardEvent<HTMLTableRowElement>, row: T) => {
    if (!onRowClick) return;
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      onRowClick(row);
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const sibling = event.key === 'ArrowDown' ? event.currentTarget.nextElementSibling : event.currentTarget.previousElementSibling;
      (sibling as HTMLElement | null)?.focus();
    }
  };

  return (
    <div className={cn('overflow-auto rounded-panel border border-border bg-surface', className)}>
      <table className="w-full border-collapse text-left">
        <caption className="sr-only">{caption}</caption>
        <thead className="sticky top-0 z-10 bg-surface">
          <tr className="border-b border-border">
            {columns.map((column) => {
              const active = sort?.key === column.key;
              const ariaSort = active ? (sort.direction === 'asc' ? 'ascending' : 'descending') : undefined;
              return (
                <th
                  key={column.key}
                  scope="col"
                  aria-sort={ariaSort}
                  style={{ width: column.width }}
                  className={cn('h-9 px-4 text-micro text-tertiary', column.align === 'right' && 'text-right')}
                >
                  {column.sortable && onSortChange ? (
                    <button
                      type="button"
                      className={cn('inline-flex items-center gap-1 uppercase hover:text-primary', active && 'text-secondary')}
                      onClick={() =>
                        onSortChange({ key: column.key, direction: active && sort.direction === 'asc' ? 'desc' : 'asc' })
                      }
                    >
                      {column.header}
                      {active && (sort.direction === 'asc' ? <ArrowUp aria-hidden className="size-3" /> : <ArrowDown aria-hidden className="size-3" />)}
                    </button>
                  ) : (
                    column.header
                  )}
                </th>
              );
            })}
          </tr>
        </thead>
        <tbody>
          {loading
            ? Array.from({ length: 5 }, (_, i) => (
                <tr key={i} className="border-b border-border last:border-0">
                  {columns.map((column) => (
                    <td key={column.key} className="h-11 px-4">
                      <Skeleton className="h-3 w-3/4" />
                    </td>
                  ))}
                </tr>
              ))
            : rows.map((row) => {
                const key = rowKey(row);
                return (
                  <tr
                    key={key}
                    tabIndex={onRowClick ? 0 : undefined}
                    aria-selected={selectedKey !== undefined ? selectedKey === key : undefined}
                    onClick={onRowClick ? () => onRowClick(row) : undefined}
                    onKeyDown={(e) => onRowKey(e, row)}
                    className={cn(
                      'border-b border-border text-callout text-primary last:border-0',
                      onRowClick && 'cursor-pointer transition-colors duration-(--dur-fast) hover:bg-surface-subtle focus-visible:bg-surface-subtle focus-visible:outline-none',
                      selectedKey === key && 'bg-accent/8',
                    )}
                  >
                    {columns.map((column) => (
                      <td key={column.key} className={cn('h-11 px-4', column.align === 'right' && 'tnum text-right')}>
                        {column.cell(row)}
                      </td>
                    ))}
                  </tr>
                );
              })}
        </tbody>
      </table>
      {!loading && rows.length === 0 && empty}
    </div>
  );
}
