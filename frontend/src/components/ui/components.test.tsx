import { describe, expect, it, vi } from 'vitest';
import { useState } from 'react';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Button, IconButton } from './Button';
import { StatusBadge, statusLabel, toneFor } from './StatusBadge';
import { Segmented } from './Segmented';
import { Table, type Column, type SortState } from './Table';
import { MetricStrip } from './MetricStrip';
import { Pagination } from './Pagination';
import { Sparkline } from './Sparkline';
import { ErrorPanel } from './States';
import { SearchField } from './Input';
import { ApiError } from '@/lib/api';

describe('Button', () => {
  it('is disabled and busy while loading', () => {
    render(<Button loading>Save</Button>);
    const button = screen.getByRole('button', { name: 'Save' });
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute('aria-busy', 'true');
  });

  it('gives icon-only buttons an accessible name', () => {
    render(<IconButton label="Close">x</IconButton>);
    expect(screen.getByRole('button', { name: 'Close' })).toBeInTheDocument();
  });
});

describe('StatusBadge', () => {
  it('maps API statuses to state tones and readable labels', () => {
    expect(toneFor('COMPLETED')).toBe('success');
    expect(toneFor('PENDING_RECOVERY')).toBe('warning');
    expect(toneFor('DOWN')).toBe('danger');
    expect(toneFor('SOMETHING_NEW')).toBe('neutral');
    expect(statusLabel('PENDING_RECOVERY')).toBe('Pending recovery');
    render(<StatusBadge status="DEAD_LETTERED" />);
    expect(screen.getByText('Dead lettered')).toBeInTheDocument();
  });
});

describe('Segmented', () => {
  function Harness() {
    const [value, setValue] = useState<'1h' | '24h' | '7d'>('1h');
    return (
      <Segmented label="Range" value={value} onValueChange={setValue} options={[{ value: '1h', label: '1h' }, { value: '24h', label: '24h' }, { value: '7d', label: '7d' }]} />
    );
  }

  it('moves the selection with arrow keys and wraps around', async () => {
    const user = userEvent.setup();
    render(<Harness />);
    const first = screen.getByRole('radio', { name: '1h' });
    expect(first).toHaveAttribute('aria-checked', 'true');
    first.focus();
    await user.keyboard('{ArrowLeft}');
    expect(screen.getByRole('radio', { name: '7d' })).toHaveAttribute('aria-checked', 'true');
    await user.keyboard('{ArrowRight}');
    expect(screen.getByRole('radio', { name: '1h' })).toHaveAttribute('aria-checked', 'true');
  });
});

describe('Table', () => {
  type Row = { id: string; n: number };
  const rows: Row[] = [{ id: 'a', n: 2 }, { id: 'b', n: 1 }];
  const columns: Column<Row>[] = [
    { key: 'id', header: 'Id', cell: (r) => r.id },
    { key: 'n', header: 'Count', cell: (r) => r.n, sortable: true, align: 'right' },
  ];

  it('opens rows with the keyboard and reports sort changes', async () => {
    const user = userEvent.setup();
    const onRowClick = vi.fn();
    const onSortChange = vi.fn<(s: SortState) => void>();
    render(<Table caption="Rows" columns={columns} rows={rows} rowKey={(r) => r.id} onRowClick={onRowClick} sort={{ key: 'n', direction: 'asc' }} onSortChange={onSortChange} />);

    const table = screen.getByRole('table', { name: 'Rows' });
    expect(within(table).getByRole('columnheader', { name: /Count/ })).toHaveAttribute('aria-sort', 'ascending');

    const bodyRows = within(table).getAllByRole('row').slice(1);
    bodyRows[0]!.focus();
    await user.keyboard('{ArrowDown}{Enter}');
    expect(onRowClick).toHaveBeenCalledWith(rows[1]);

    await user.click(screen.getByRole('button', { name: /Count/ }));
    expect(onSortChange).toHaveBeenCalledWith({ key: 'n', direction: 'desc' });
  });

  it('shows the empty state only when not loading', () => {
    const { rerender } = render(<Table caption="Rows" columns={columns} rows={[]} rowKey={(r) => r.id} loading empty={<p>Nothing</p>} />);
    expect(screen.queryByText('Nothing')).not.toBeInTheDocument();
    rerender(<Table caption="Rows" columns={columns} rows={[]} rowKey={(r) => r.id} empty={<p>Nothing</p>} />);
    expect(screen.getByText('Nothing')).toBeInTheDocument();
  });
});

describe('MetricStrip', () => {
  it('shows an unknown value as an em dash rather than a zero', () => {
    render(<MetricStrip metrics={[{ label: 'Accepted', value: '12' }, { label: 'Awaiting recovery', value: null }]} />);
    expect(screen.getByText('12')).toBeInTheDocument();
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(screen.queryByText('0')).not.toBeInTheDocument();
  });
});

describe('Pagination', () => {
  it('describes the visible range and disables impossible moves', async () => {
    const user = userEvent.setup();
    const onPageChange = vi.fn();
    render(<Pagination page={0} size={20} totalElements={45} onPageChange={onPageChange} />);
    expect(screen.getByText('1–20 of 45')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous page' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Next page' }));
    expect(onPageChange).toHaveBeenCalledWith(1);
  });
});

describe('Sparkline', () => {
  it('describes its trend and handles too little data', () => {
    const { rerender } = render(<Sparkline label="p95" values={[3, 5, 4]} />);
    expect(screen.getByRole('img', { name: 'p95: from 3 to 4' })).toBeInTheDocument();
    rerender(<Sparkline label="p95" values={[3]} />);
    expect(screen.getByRole('img', { name: 'p95: not enough data' })).toBeInTheDocument();
  });
});

describe('ErrorPanel', () => {
  it('shows the API detail and the correlation id to quote', () => {
    render(<ErrorPanel error={new ApiError(409, 'RECOVERY_NOT_ALLOWED', 'Recovery not allowed', 'Past the pivot', 'corr-9')} />);
    expect(screen.getByRole('alert')).toHaveTextContent('Recovery not allowed');
    expect(screen.getByText('corr-9')).toBeInTheDocument();
  });
});

describe('SearchField', () => {
  it('clears with Escape', async () => {
    const user = userEvent.setup();
    function Harness() {
      const [v, setV] = useState('');
      return <SearchField value={v} onValueChange={setV} label="Find" />;
    }
    render(<Harness />);
    const input = screen.getByRole('searchbox', { name: 'Find' });
    await user.type(input, 'abc');
    expect(input).toHaveValue('abc');
    await user.keyboard('{Escape}');
    expect(input).toHaveValue('');
  });
});
