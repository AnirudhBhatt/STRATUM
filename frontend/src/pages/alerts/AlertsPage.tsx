import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { BellOff } from 'lucide-react';
import {
  Button, Drawer, EmptyState, ErrorPanel, FilterBar, Input, KeyValueList, Pagination, Segmented, Select, Skeleton, Table,
  Timeline, useToast, type Column,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { formatNumber, formatRelative, formatTimestamp, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useAlert, useAlerts, useChangeAlertStatus } from '@/lib/queries';
import { alertSeverities, type Alert, type AlertDetail } from '@/lib/types';
import { AlertStatusBadge, SeverityBadge } from './AlertBits';

const ALL = 'all';
const categories = ['TRANSACTIONS', 'LATENCY', 'RETRIES', 'EVENTS', 'SERVICE_HEALTH', 'RECOVERY'];
type View = 'active' | 'resolved' | 'all';
const statusesFor: Record<View, string[] | undefined> = {
  active: ['OPEN', 'ACKNOWLEDGED', 'INVESTIGATING'],
  resolved: ['RESOLVED'],
  all: undefined,
};

const columns: Column<Alert>[] = [
  { key: 'severity', header: 'Severity', cell: (a) => <SeverityBadge severity={a.severity} /> },
  {
    key: 'title', header: 'Alert',
    cell: (a) => (
      <span className="flex flex-col">
        <span className="text-primary">{a.title}</span>
        <span className="text-caption text-tertiary">
          {humanize(a.category)}
          {a.serviceCode && ` · ${a.serviceCode}`}
        </span>
      </span>
    ),
  },
  { key: 'status', header: 'Status', cell: (a) => <AlertStatusBadge status={a.status} /> },
  { key: 'assignee', header: 'Assignee', cell: (a) => <span className="text-secondary">{a.assigneeName ?? '—'}</span> },
  { key: 'seen', header: 'Seen', align: 'right', cell: (a) => (a.occurrences > 1 ? `${formatNumber(a.occurrences)}×` : 'once') },
  { key: 'last', header: 'Last seen', align: 'right', cell: (a) => <span title={a.lastSeenAt}>{formatRelative(a.lastSeenAt)}</span> },
];

export function AlertsPage() {
  const [params, setParams] = useSearchParams();
  const [view, setView] = useState<View>('active');
  const [severity, setSeverity] = useState(ALL);
  const [category, setCategory] = useState(ALL);
  const [page, setPage] = useState(0);
  const selected = params.get('alert');
  const select = (id: string | null) => {
    const next = new URLSearchParams(params);
    if (id) next.set('alert', id);
    else next.delete('alert');
    setParams(next, { replace: true });
  };
  const alerts = useAlerts({
    status: statusesFor[view],
    severity: severity === ALL ? undefined : severity,
    category: category === ALL ? undefined : category,
    page,
    size: 25,
  });
  const reset = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setPage(0);
  };

  return (
    <>
      <PageHeader
        title="Alerts"
        description="Raised by the rule engine every 30 s from recorded transactions, services and events. An alert resolves itself when its condition clears."
      />
      <FilterBar>
        <Segmented<View>
          label="Alert status"
          value={view}
          onValueChange={reset(setView)}
          options={[
            { value: 'active', label: 'Active' },
            { value: 'resolved', label: 'Resolved' },
            { value: 'all', label: 'All' },
          ]}
        />
        <Select label="Severity" value={severity} onValueChange={reset(setSeverity)} options={[{ value: ALL, label: 'All severities' }, ...alertSeverities.map((s) => ({ value: s, label: humanize(s) }))]} />
        <Select label="Category" value={category} onValueChange={reset(setCategory)} options={[{ value: ALL, label: 'All categories' }, ...categories.map((c) => ({ value: c, label: humanize(c) }))]} />
      </FilterBar>
      <div className="mt-4">
        {alerts.error ? (
          <ErrorPanel error={alerts.error} onRetry={() => void alerts.refetch()} />
        ) : (
          <>
            <Table
              caption="Alerts"
              columns={columns}
              rows={alerts.data?.items ?? []}
              loading={alerts.isPending}
              rowKey={(a) => a.id}
              selectedKey={selected ?? undefined}
              onRowClick={(a) => select(a.id)}
              empty={<EmptyState icon={BellOff} title={view === 'active' ? 'No active alerts' : 'No alerts match'} />}
            />
            {alerts.data && <Pagination page={page} size={25} totalElements={alerts.data.page.totalItems} onPageChange={setPage} />}
          </>
        )}
      </div>
      <AlertDrawer id={selected} onClose={() => select(null)} />
    </>
  );
}

function AlertDrawer({ id, onClose }: { id: string | null; onClose: () => void }) {
  const detail = useAlert(id);
  const d = detail.data;
  return (
    <Drawer open={id !== null} onOpenChange={(o) => !o && onClose()} title={d?.alert.title ?? 'Alert'} description={d && humanize(d.alert.ruleCode)}>
      {detail.error ? (
        <ErrorPanel error={detail.error} onRetry={() => void detail.refetch()} />
      ) : !d ? (
        <Skeleton className="h-64 w-full" />
      ) : (
        <AlertBody detail={d} onClose={onClose} />
      )}
    </Drawer>
  );
}

function AlertBody({ detail, onClose }: { detail: AlertDetail; onClose: () => void }) {
  const a = detail.alert;
  return (
    <div className="flex flex-col gap-6">
      <div className="flex items-center gap-3">
        <SeverityBadge severity={a.severity} />
        <AlertStatusBadge status={a.status} />
      </div>
      <p className="text-body text-primary">{a.description}</p>
      <KeyValueList
        items={[
          { label: 'Category', value: humanize(a.category) },
          { label: 'Service', value: a.serviceCode },
          {
            label: 'Transaction',
            value: a.transactionId && (
              <Link to={`/transactions/${a.transactionId}`} onClick={onClose} className="font-mono text-caption text-accent hover:underline">
                {a.transactionReference ?? a.transactionId}
              </Link>
            ),
          },
          { label: 'First seen', value: formatTimestamp(a.firstSeenAt) },
          { label: 'Last seen', value: `${formatTimestamp(a.lastSeenAt)} · ${formatNumber(a.occurrences)} evaluation${a.occurrences === 1 ? '' : 's'}` },
          { label: 'Assignee', value: a.assigneeName },
          { label: 'Resolved', value: a.resolvedAt && formatTimestamp(a.resolvedAt) },
        ]}
      />
      {a.investigation && (
        <section>
          <h3 className="mb-2 text-micro text-tertiary">How to investigate</h3>
          <ol className="flex flex-col gap-1.5 text-callout text-secondary">
            {a.investigation.split('\n').map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ol>
        </section>
      )}
      {a.evidence && Object.keys(a.evidence).length > 0 && (
        <section>
          <h3 className="mb-2 text-micro text-tertiary">Evidence</h3>
          <KeyValueList
            items={Object.entries(a.evidence).map(([k, v]) => ({
              label: humanize(k.replace(/([a-z])([A-Z])/g, '$1_$2')),
              value: typeof v === 'object' ? <code className="text-caption break-all">{JSON.stringify(v)}</code> : String(v),
            }))}
          />
        </section>
      )}
      <StatusWorkflow detail={detail} />
      <section>
        <h3 className="mb-3 text-micro text-tertiary">History</h3>
        <Timeline
          label="Alert history"
          items={detail.history.map((h, i) => ({
            id: `${h.at}-${i}`,
            title: h.fromStatus ? `${humanize(h.fromStatus)} → ${humanize(h.toStatus).toLowerCase()}` : `Raised as ${humanize(h.toStatus).toLowerCase()}`,
            status: h.toStatus === 'RESOLVED' ? 'SUCCEEDED' : h.toStatus === 'OPEN' ? 'FAILED' : 'RETRYING',
            meta: formatTimestamp(h.at),
            detail: [h.actorName ?? 'Rule engine', h.note].filter(Boolean).join(' · '),
          }))}
        />
      </section>
    </div>
  );
}

const actionLabel: Record<string, string> = { ACKNOWLEDGED: 'Acknowledge', INVESTIGATING: 'Start investigating', RESOLVED: 'Resolve' };

function StatusWorkflow({ detail }: { detail: AlertDetail }) {
  const { can } = useAuth();
  const toast = useToast();
  const change = useChangeAlertStatus();
  const [note, setNote] = useState('');
  if (!can(Permission.AlertManage) || detail.allowedTransitions.length === 0) return null;
  const order = ['ACKNOWLEDGED', 'INVESTIGATING', 'RESOLVED'];
  const targets = [...detail.allowedTransitions].sort((x, y) => order.indexOf(x) - order.indexOf(y));
  return (
    <section className="rounded-panel border border-dashed border-border-strong p-4">
      <h3 className="mb-3 text-headline text-primary">Update status</h3>
      <Input label="Note (optional)" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} hint="Recorded in the alert history and the audit log." />
      <div className="mt-3 flex flex-wrap justify-end gap-2">
        {targets.map((target) => (
          <Button
            key={target}
            variant={target === 'RESOLVED' ? 'primary' : 'secondary'}
            loading={change.isPending && change.variables?.status === target}
            disabled={change.isPending}
            onClick={() =>
              change.mutate(
                { id: detail.alert.id, status: target, note: note.trim() || undefined, version: detail.alert.version },
                {
                  onSuccess: () => {
                    toast({ title: `Alert ${humanize(target).toLowerCase()}`, tone: 'success' });
                    setNote('');
                  },
                  onError: (e) => toast({ title: 'Status not changed', description: e.message, tone: 'danger' }),
                },
              )
            }
          >
            {actionLabel[target] ?? humanize(target)}
          </Button>
        ))}
      </div>
    </section>
  );
}
