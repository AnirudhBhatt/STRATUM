import { useEffect, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { Plus, SearchX } from 'lucide-react';
import {
  Button, EmptyState, ErrorPanel, FilterBar, Pagination, SearchField, Select, StatusBadge, Table, type Column, type SortState,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { formatMoney, formatMs, formatRelative, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useTransactions } from '@/lib/queries';
import { transactionStatuses, type TransactionSummary } from '@/lib/types';
import { NewTransactionDialog } from './NewTransactionDialog';

const PAGE_SIZE = 25;
const ALL = 'all';

const columns: Column<TransactionSummary>[] = [
  { key: 'reference', header: 'Reference', sortable: true, cell: (t) => <span className="font-mono text-caption">{t.reference}</span> },
  { key: 'status', header: 'Status', sortable: true, cell: (t) => <StatusBadge status={t.status} /> },
  { key: 'type', header: 'Type', cell: (t) => <span className="text-secondary">{humanize(t.type)}</span> },
  { key: 'customer', header: 'Customer', cell: (t) => <span className="font-mono text-caption text-secondary">{t.customerRef}</span> },
  {
    key: 'failure', header: 'Failure',
    cell: (t) => (t.failure ? <span className="text-caption text-secondary">{t.failure.code}</span> : <span className="text-tertiary">—</span>),
  },
  { key: 'amount', header: 'Amount', align: 'right', sortable: true, cell: (t) => formatMoney(t.amount, t.currency) },
  { key: 'duration', header: 'Duration', align: 'right', cell: (t) => formatMs(t.durationMs) },
  { key: 'createdAt', header: 'Created', align: 'right', sortable: true, cell: (t) => <span title={t.createdAt}>{formatRelative(t.createdAt)}</span> },
];

/** Filters live in the URL so a filtered view can be shared and survives reload. */
export function TransactionsPage() {
  const { can } = useAuth();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const [creating, setCreating] = useState(false);

  const status = params.get('status') ?? ALL;
  const type = params.get('type') ?? ALL;
  const failure = params.get('failure') ?? ALL;
  const q = params.get('q') ?? '';
  const page = Number(params.get('page') ?? 0);
  const [sortKey, sortDir] = (params.get('sort') ?? 'createdAt,desc').split(',');
  const sort: SortState = { key: sortKey ?? 'createdAt', direction: sortDir === 'asc' ? 'asc' : 'desc' };

  const update = (patch: Record<string, string | null>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(patch)) {
      if (v === null || v === '' || v === ALL) next.delete(k);
      else next.set(k, v);
    }
    if (!('page' in patch)) next.delete('page');
    setParams(next, { replace: true });
  };

  // Typing updates a local value; the URL (and the request) follow after a short pause.
  const [search, setSearch] = useState(q);
  // When the URL changes from outside (a chip removed, Clear all), the field follows it.
  const [syncedQ, setSyncedQ] = useState(q);
  if (syncedQ !== q) {
    setSyncedQ(q);
    setSearch(q);
  }
  useEffect(() => {
    if (search === q) return;
    const t = setTimeout(() => update({ q: search }), 300);
    return () => clearTimeout(t);
  });

  const query = useTransactions({
    status: status === ALL ? undefined : [status],
    type: type === ALL ? undefined : type,
    hasFailure: failure === ALL ? undefined : failure === 'yes',
    q: q.trim() || undefined,
    page,
    size: PAGE_SIZE,
    sort: `${sort.key},${sort.direction}`,
  });

  const chips = [
    status !== ALL && { key: 'status', label: 'Status', value: humanize(status) },
    type !== ALL && { key: 'type', label: 'Type', value: humanize(type) },
    failure !== ALL && { key: 'failure', label: 'Failure', value: failure === 'yes' ? 'Has a failure' : 'No failure' },
    q && { key: 'q', label: 'Search', value: q },
  ].filter(Boolean) as { key: string; label: string; value: string }[];

  return (
    <>
      <PageHeader
        title="Transactions"
        description="Every Saga, its steps, compensations and recovery history."
        actions={
          can(Permission.TransactionCreate) && (
            <Button variant="primary" icon={<Plus />} onClick={() => setCreating(true)}>
              New transaction
            </Button>
          )
        }
      />

      <FilterBar chips={chips} onRemove={(k) => update({ [k]: null })} onClear={() => setParams({}, { replace: true })}>
        <SearchField
          className="w-64"
          value={search}
          onValueChange={setSearch}
          placeholder="Reference, customer or correlation id"
          label="Search transactions"
        />
        <Select
          label="Status"
          value={status}
          onValueChange={(v) => update({ status: v })}
          options={[{ value: ALL, label: 'All statuses' }, ...transactionStatuses.map((s) => ({ value: s, label: humanize(s) }))]}
        />
        <Select
          label="Type"
          value={type}
          onValueChange={(v) => update({ type: v })}
          options={[
            { value: ALL, label: 'All types' },
            { value: 'ORDER_FULFILLMENT', label: 'Order fulfilment' },
            { value: 'DIGITAL_ORDER', label: 'Digital order' },
          ]}
        />
        <Select
          label="Failure"
          value={failure}
          onValueChange={(v) => update({ failure: v })}
          options={[
            { value: ALL, label: 'Any outcome' },
            { value: 'yes', label: 'Has a failure' },
            { value: 'no', label: 'No failure' },
          ]}
        />
      </FilterBar>

      <div className="mt-4">
        {query.error ? (
          <ErrorPanel error={query.error} onRetry={() => void query.refetch()} />
        ) : !query.isPending && query.data.items.length === 0 ? (
          <div className="rounded-panel border border-border bg-surface">
            <EmptyState
              icon={SearchX}
              title={chips.length > 0 ? 'No transaction matches these filters' : 'No transactions yet'}
              description={chips.length > 0 ? 'Remove a filter to widen the search.' : 'Start one with New transaction.'}
            />
          </div>
        ) : (
          <>
            <Table
              caption="Transactions"
              columns={columns}
              rows={query.data?.items ?? []}
              loading={query.isPending}
              rowKey={(t) => t.id}
              onRowClick={(t) => navigate(`/transactions/${t.id}`)}
              sort={sort}
              onSortChange={(s) => update({ sort: `${s.key},${s.direction}` })}
            />
            {query.data && (
              <Pagination
                page={query.data.page.number}
                size={query.data.page.size}
                totalElements={query.data.page.totalItems}
                onPageChange={(p) => update({ page: String(p) })}
              />
            )}
          </>
        )}
      </div>

      <NewTransactionDialog open={creating} onOpenChange={setCreating} />
    </>
  );
}
