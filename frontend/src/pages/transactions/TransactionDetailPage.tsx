import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { AlertTriangle, ChevronLeft, FlaskConical, History, RotateCcw } from 'lucide-react';
import {
  Button, Dialog, EmptyState, ErrorPanel, Input, KeyValueList, MetricStrip, Panel, Skeleton, StatusBadge, Table, Tabs,
  Timeline, useToast, type Column,
} from '@/components/ui';
import { useAuth } from '@/lib/auth';
import { formatMoney, formatMs, formatNumber, formatTimestamp, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import {
  useRecoverTransaction, useRecoveryAttempts, useRetryTransaction, useTimeline, useTransaction, useTransactionEvents,
} from '@/lib/queries';
import { finalStatuses, scenarios, type ConsumedEvent, type RecoveryAttempt, type Step, type TransactionDetail } from '@/lib/types';

/** The step after which an order is paid and reserved; only NOTIFICATION runs after it (docs/03). */
const PIVOT = 'INVENTORY_RESERVATION';
const UNDO_STATES = new Set(['COMPENSATING', 'COMPENSATED', 'COMPENSATION_FAILED']);

/** Mirrors the API's recovery rules so the console only offers actions it would accept. The API stays the authority. */
export function recoveryOptions(tx: TransactionDetail) {
  const undoBegun = tx.steps.some((s) => UNDO_STATES.has(s.status)) || tx.failure?.code === 'COMPENSATION_FAILED';
  const pivotIndex = tx.steps.findIndex((s) => s.stepType === PIVOT);
  const upToPivot = pivotIndex >= 0 ? tx.steps.slice(0, pivotIndex + 1) : tx.steps;
  const pastPivot = upToPivot.every((s) => s.status === 'SUCCEEDED' || s.status === 'SKIPPED');
  return { resume: !undoBegun, compensate: !pastPivot };
}

export function TransactionDetailPage() {
  const { id = '' } = useParams();
  const tx = useTransaction(id);
  // The history panels poll alongside the transaction and stop once it is final.
  const live = !tx.data || !finalStatuses.has(tx.data.status);
  const timeline = useTimeline(id, live);
  const attempts = useRecoveryAttempts(id, live);

  if (tx.error) {
    return (
      <>
        <BackLink />
        <ErrorPanel error={tx.error} onRetry={() => void tx.refetch()} />
      </>
    );
  }
  if (tx.isPending) {
    return (
      <>
        <BackLink />
        <Skeleton className="mb-3 h-10 w-72" />
        <Skeleton className="mb-8 h-4 w-96" />
        <Skeleton className="h-64 w-full" />
      </>
    );
  }

  const t = tx.data;
  const circuitOpen = t.steps.some((s) => s.failure?.code === 'CIRCUIT_OPEN') || t.failure?.message.includes('circuit is open');
  const scenario = scenarios.find((s) => s.value === t.scenario);

  return (
    <>
      <BackLink />
      <header className="mb-8 flex flex-wrap items-end justify-between gap-4">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-3">
            <h1 className="font-mono text-title text-primary">{t.reference}</h1>
            <StatusBadge status={t.status} appearance="tint" />
            {live && <span className="text-caption text-tertiary">Updating live</span>}
          </div>
          <p className="mt-2 text-body text-secondary">
            {humanize(t.type)} for {t.customerName ?? t.customerRef} · {formatMoney(t.amount, t.currency)} · created {formatTimestamp(t.createdAt)}
          </p>
        </div>
        <RecoveryActions tx={t} />
      </header>

      {t.failure && (
        <div role="status" className="mb-6 flex gap-3 rounded-panel border border-warning/30 bg-warning/6 p-4">
          <AlertTriangle aria-hidden className="mt-0.5 size-4 shrink-0 text-warning" />
          <div>
            <p className="text-callout text-primary">
              {t.failure.code} <span className="text-secondary">· {humanize(t.failure.failureClass)}</span>
            </p>
            <p className="mt-0.5 text-callout text-secondary">{t.failure.message}</p>
            {finalStatuses.has(t.status) && (
              <p className="mt-1 text-caption text-tertiary">Last failure recorded before the transaction reached its final state.</p>
            )}
            {t.status === 'PENDING_RECOVERY' && circuitOpen && (
              <p className="mt-1 text-caption text-tertiary">
                A circuit breaker refused the last call. It lets a trial call through after a short wait (10 s in the default configuration), so a retry before then fails
                the same way. Automatic recovery also retries on its own.
              </p>
            )}
          </div>
        </div>
      )}

      <MetricStrip
        className="mb-8"
        metrics={[
          { label: 'Duration', value: formatMs(t.durationMs), detail: t.completedAt ? 'started → finished' : 'not finished' },
          { label: 'Steps', value: `${t.steps.filter((s) => s.status === 'SUCCEEDED').length} / ${t.steps.length}`, detail: 'succeeded' },
          { label: 'Step attempts', value: formatNumber(t.steps.reduce((n, s) => n + s.attempts, 0)) },
          { label: 'Recovery attempts', value: formatNumber(t.recoveryAttempts), tone: t.recoveryAttempts > 0 ? 'warning' : 'default' },
        ]}
      />

      <div className="grid grid-cols-1 gap-6 xl:grid-cols-3">
        <div className="flex flex-col gap-6 xl:col-span-2">
          <Panel title="Saga steps" description="Forward execution in order. Compensation undoes completed steps in reverse.">
            <Timeline label="Saga steps" items={t.steps.map(stepItem)} />
          </Panel>

          <Tabs
            label="Transaction history"
            items={[
              {
                value: 'timeline',
                label: 'Timeline',
                count: timeline.data?.length,
                content: timeline.error ? (
                  <ErrorPanel error={timeline.error} onRetry={() => void timeline.refetch()} />
                ) : timeline.isPending ? (
                  <Skeleton className="h-40 w-full" />
                ) : (
                  <Timeline
                    label="Merged timeline"
                    items={timeline.data.map((e, i) => ({
                      id: `${e.at}-${i}`,
                      title: e.title,
                      status: e.status ?? 'UNKNOWN',
                      meta: formatTimestamp(e.at),
                      detail: e.detail,
                    }))}
                  />
                ),
              },
              { value: 'events', label: 'Events', content: <TransactionEvents id={t.id} live={live} /> },
              {
                value: 'recovery',
                label: 'Recovery',
                count: attempts.data?.length,
                content: attempts.error ? (
                  <ErrorPanel error={attempts.error} onRetry={() => void attempts.refetch()} />
                ) : attempts.isPending ? (
                  <Skeleton className="h-24 w-full" />
                ) : attempts.data.length === 0 ? (
                  <EmptyState icon={History} title="No recovery attempts" description="Recovery runs only when a transaction is parked." />
                ) : (
                  <Timeline label="Recovery attempts" items={attempts.data.map(attemptItem)} />
                ),
              },
            ]}
          />
        </div>

        <div className="flex flex-col gap-6">
          <Panel title="Details">
            <KeyValueList
              items={[
                { label: 'Customer', value: <>{t.customerName} <span className="font-mono text-caption text-tertiary">{t.customerRef}</span></> },
                { label: 'Correlation id', value: <code className="text-caption break-all select-all">{t.correlationId}</code> },
                { label: 'Payment token', value: <code className="text-caption">{t.request.payment.tokenRef}</code> },
                { label: 'Created', value: formatTimestamp(t.createdAt) },
                { label: 'Started', value: t.startedAt && formatTimestamp(t.startedAt) },
                { label: 'Finished', value: t.completedAt && formatTimestamp(t.completedAt) },
              ]}
            />
          </Panel>
          <Panel title="Items">
            <ul className="flex flex-col gap-2">
              {t.request.items.map((item) => (
                <li key={item.sku} className="flex items-baseline justify-between gap-3">
                  <span className="min-w-0 text-callout text-primary">
                    {item.name ?? item.sku} <span className="text-caption text-tertiary">× {item.quantity}</span>
                  </span>
                  {item.unitPrice !== undefined && (
                    <span className="tnum text-callout text-secondary">{formatMoney(item.unitPrice * item.quantity, t.currency)}</span>
                  )}
                </li>
              ))}
            </ul>
          </Panel>
          {scenario && (
            <Panel title="Simulated scenario">
              <p className="flex gap-2 text-callout text-secondary">
                <FlaskConical aria-hidden className="mt-0.5 size-4 shrink-0 text-violet" />
                <span>
                  <span className="text-primary">{scenario.label}.</span> {scenario.detail}
                </span>
              </p>
            </Panel>
          )}
        </div>
      </div>
    </>
  );
}

function BackLink() {
  return (
    <Link to="/transactions" className="mb-4 inline-flex items-center gap-1 text-caption text-secondary hover:text-primary">
      <ChevronLeft aria-hidden className="size-3.5" /> Transactions
    </Link>
  );
}

function stepItem(s: Step) {
  const parts = [
    s.serviceCode,
    s.attempts > 0 && `${s.attempts} attempt${s.attempts === 1 ? '' : 's'}`,
    s.compensationAttempts > 0 && `${s.compensationAttempts} undo attempt${s.compensationAttempts === 1 ? '' : 's'}`,
    !s.compensable && 'not compensable',
  ].filter(Boolean);
  return {
    id: String(s.sequence),
    title: (
      <span className="flex items-center gap-2">
        {humanize(s.stepType)} <StatusBadge status={s.status} />
      </span>
    ),
    status: s.status,
    meta: s.durationMs !== undefined ? formatMs(s.durationMs) : undefined,
    detail: (
      <>
        {parts.join(' · ')}
        {s.failure && (
          <span className="mt-1 block text-danger">
            {s.failure.code}: {s.failure.message}
          </span>
        )}
      </>
    ),
  };
}

function attemptItem(a: RecoveryAttempt) {
  return {
    id: a.id,
    title: `${humanize(a.trigger)} ${humanize(a.action).toLowerCase()}`,
    status: a.outcome ?? 'RUNNING',
    meta: formatTimestamp(a.startedAt),
    detail: (
      <>
        From {humanize(a.fromStatus).toLowerCase()} · {a.outcome ? humanize(a.outcome).toLowerCase() : 'in progress'}
        {a.reason && <span className="mt-0.5 block text-tertiary">{a.reason}</span>}
      </>
    ),
  };
}

const eventColumns: Column<ConsumedEvent>[] = [
  { key: 'type', header: 'Event', cell: (e) => <span className="font-mono text-caption">{e.eventType}</span> },
  { key: 'consumer', header: 'Consumer', cell: (e) => <span className="text-secondary">{e.consumer}</span> },
  { key: 'status', header: 'Status', cell: (e) => <StatusBadge status={e.status} /> },
  { key: 'lag', header: 'Lag', align: 'right', cell: (e) => formatMs(e.lagMs) },
  { key: 'at', header: 'Recorded', align: 'right', cell: (e) => formatTimestamp(e.recordedAt) },
];

function TransactionEvents({ id, live }: { id: string; live: boolean }) {
  const events = useTransactionEvents(id, live);
  if (events.error) return <ErrorPanel error={events.error} onRetry={() => void events.refetch()} />;
  return (
    <Table
      caption="Events consumed for this transaction"
      columns={eventColumns}
      rows={events.data?.items ?? []}
      loading={events.isPending}
      rowKey={(e) => e.id}
      empty={<EmptyState title="No events consumed yet" />}
    />
  );
}

type Action = 'RESUME' | 'COMPENSATE';

function RecoveryActions({ tx }: { tx: TransactionDetail }) {
  const { can } = useAuth();
  const toast = useToast();
  const retry = useRetryTransaction();
  const recover = useRecoverTransaction();
  const [action, setAction] = useState<Action | null>(null);
  const [reason, setReason] = useState('');

  if (tx.status !== 'PENDING_RECOVERY' || !can(Permission.TransactionRecover)) return null;
  const options = recoveryOptions(tx);
  const fail = (e: Error) => toast({ title: 'Recovery refused', description: e.message, tone: 'danger' });

  return (
    <div className="flex items-center gap-2">
      <Button
        variant="primary"
        icon={<RotateCcw />}
        loading={retry.isPending}
        onClick={() =>
          retry.mutate(tx.id, {
            onSuccess: (r) => toast({ title: `Retry started (${humanize(r.action).toLowerCase()})`, tone: 'success' }),
            onError: fail,
          })
        }
      >
        Retry
      </Button>
      {options.resume && <Button onClick={() => setAction('RESUME')}>Resume</Button>}
      {options.compensate && (
        <Button variant="danger" onClick={() => setAction('COMPENSATE')}>
          Compensate
        </Button>
      )}
      <Dialog
        open={action !== null}
        onOpenChange={(o) => !o && setAction(null)}
        title={action === 'RESUME' ? 'Resume forward' : 'Compensate'}
        description={
          action === 'RESUME'
            ? 'Continues from the first step that did not succeed.'
            : 'Undoes every completed step in reverse order. The transaction ends compensated.'
        }
        footer={
          <>
            <Button variant="ghost" onClick={() => setAction(null)}>
              Cancel
            </Button>
            <Button
              variant={action === 'COMPENSATE' ? 'danger' : 'primary'}
              disabled={reason.trim().length === 0}
              loading={recover.isPending}
              onClick={() =>
                action &&
                recover.mutate(
                  { id: tx.id, action, reason: reason.trim() },
                  {
                    onSuccess: () => {
                      toast({ title: `${humanize(action)} started`, tone: 'success' });
                      setAction(null);
                      setReason('');
                    },
                    onError: fail,
                  },
                )
              }
            >
              {action === 'RESUME' ? 'Resume' : 'Compensate'}
            </Button>
          </>
        }
      >
        <Input
          label="Reason"
          hint="Recorded in the audit log with your name. Up to 500 characters."
          maxLength={500}
          value={reason}
          onChange={(e) => setReason(e.target.value)}
          autoFocus
        />
      </Dialog>
    </div>
  );
}
