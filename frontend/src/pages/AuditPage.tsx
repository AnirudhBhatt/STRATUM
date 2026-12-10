import { useState } from 'react';
import { Link } from 'react-router';
import { ScrollText } from 'lucide-react';
import {
  Drawer, EmptyState, ErrorPanel, FilterBar, KeyValueList, Pagination, SearchField, Select, Table, type Column,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { formatTimestamp, humanize } from '@/lib/format';
import { useAudit } from '@/lib/queries';
import type { AuditEntry } from '@/lib/types';

const ALL = 'all';
const actions = [
  'TRANSACTION_CREATED', 'TRANSACTION_STATE_CHANGED', 'TRANSACTION_RECOVERY_REQUESTED', 'FAULT_PROFILE_UPDATED',
  'RETRY_POLICY_UPDATED', 'DEAD_LETTER_REPLAYED', 'DEAD_LETTER_DISCARDED', 'ALERT_STATUS_CHANGED', 'USER_CREATED',
  'USER_UPDATED', 'LOGIN_SUCCEEDED', 'LOGIN_FAILED', 'ACCOUNT_LOCKED', 'LOGOUT', 'REFRESH_TOKEN_REUSE_DETECTED',
];
const resourceTypes = ['TRANSACTION', 'SERVICE', 'RETRY_POLICY', 'DEAD_LETTER', 'ALERT', 'USER'];

const resourceLink = (e: AuditEntry) =>
  e.resourceType === 'TRANSACTION' && e.resourceId ? `/transactions/${e.resourceId}`
    : e.resourceType === 'ALERT' && e.resourceId ? `/alerts?alert=${e.resourceId}` : null;

const columns: Column<AuditEntry>[] = [
  { key: 'at', header: 'When', cell: (e) => <span className="tnum whitespace-nowrap text-secondary">{formatTimestamp(e.occurredAt)}</span> },
  { key: 'action', header: 'Action', cell: (e) => humanize(e.action) },
  {
    key: 'actor', header: 'Actor',
    cell: (e) => (
      <span className="text-caption text-secondary">
        {humanize(e.actorType)}
        {e.actorId && <span className="ml-1 font-mono text-tertiary">{e.actorId.slice(-8)}</span>}
      </span>
    ),
  },
  {
    key: 'resource', header: 'Resource',
    cell: (e) => (
      <span className="text-caption text-secondary">
        {humanize(e.resourceType)} <span className="font-mono text-tertiary">{e.resourceId && e.resourceId.length > 20 ? e.resourceId.slice(-8) : e.resourceId}</span>
      </span>
    ),
  },
  { key: 'trace', header: 'Trace', cell: (e) => <span className="font-mono text-caption text-tertiary">{e.traceId?.slice(0, 12) ?? '—'}</span> },
];

export function AuditPage() {
  const [action, setAction] = useState(ALL);
  const [resourceType, setResourceType] = useState(ALL);
  const [resourceId, setResourceId] = useState('');
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<AuditEntry | null>(null);
  const audit = useAudit({
    action: action === ALL ? undefined : action,
    resourceType: resourceType === ALL ? undefined : resourceType,
    resourceId: resourceId.trim() || undefined,
    page,
    size: 50,
  });
  const reset = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setPage(0);
  };
  const link = selected && resourceLink(selected);

  return (
    <>
      <PageHeader title="Audit log" description="Every state change and operator action, newest first, with the correlation and trace ids that tie it to logs." />
      <FilterBar>
        <Select label="Action" value={action} onValueChange={reset(setAction)} options={[{ value: ALL, label: 'All actions' }, ...actions.map((a) => ({ value: a, label: humanize(a) }))]} />
        <Select label="Resource type" value={resourceType} onValueChange={reset(setResourceType)} options={[{ value: ALL, label: 'All resources' }, ...resourceTypes.map((r) => ({ value: r, label: humanize(r) }))]} />
        <SearchField className="w-72" label="Resource id" placeholder="Exact resource id" value={resourceId} onValueChange={reset(setResourceId)} />
      </FilterBar>
      <div className="mt-4">
        {audit.error ? (
          <ErrorPanel error={audit.error} onRetry={() => void audit.refetch()} />
        ) : (
          <>
            <Table
              caption="Audit log"
              columns={columns}
              rows={audit.data?.items ?? []}
              loading={audit.isPending}
              rowKey={(e) => e.id}
              onRowClick={setSelected}
              empty={<EmptyState icon={ScrollText} title="No entries match" />}
            />
            {audit.data && <Pagination page={page} size={50} totalElements={audit.data.page.totalItems} onPageChange={setPage} />}
          </>
        )}
      </div>
      <Drawer open={selected !== null} onOpenChange={(o) => !o && setSelected(null)} title={selected ? humanize(selected.action) : ''} description={selected && formatTimestamp(selected.occurredAt)}>
        {selected && (
          <div className="flex flex-col gap-6">
            <KeyValueList
              items={[
                { label: 'Actor', value: <>{humanize(selected.actorType)} {selected.actorId && <code className="text-caption break-all">{selected.actorId}</code>}</> },
                { label: 'Resource', value: <>{humanize(selected.resourceType)} <code className="text-caption break-all">{selected.resourceId}</code></> },
                { label: 'Correlation id', value: selected.correlationId && <code className="text-caption break-all select-all">{selected.correlationId}</code> },
                { label: 'Trace id', value: selected.traceId && <code className="text-caption break-all select-all">{selected.traceId}</code> },
                { label: 'IP address', value: selected.ipAddress },
                {
                  label: 'Open',
                  value: link && (
                    <Link to={link} onClick={() => setSelected(null)} className="text-accent hover:underline">
                      Go to {humanize(selected.resourceType).toLowerCase()}
                    </Link>
                  ),
                },
              ]}
            />
            <section>
              <h3 className="mb-2 text-micro text-tertiary">Details</h3>
              <pre className="max-h-80 overflow-auto rounded-control bg-surface-subtle p-3 font-mono text-caption text-secondary">
                {JSON.stringify(selected.details ?? {}, null, 2)}
              </pre>
            </section>
          </div>
        )}
      </Drawer>
    </>
  );
}
