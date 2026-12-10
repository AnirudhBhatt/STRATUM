import { useState } from 'react';
import { Link } from 'react-router';
import { Inbox, MailCheck } from 'lucide-react';
import {
  Button, Drawer, EmptyState, ErrorPanel, FilterBar, Input, KeyValueList, MetricStrip, Pagination, Panel, Select, Skeleton,
  StatusBadge, Table, Tabs, useToast, type Column,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { formatMs, formatNumber, formatRelative, formatTimestamp, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useDeadLetters, useDiscardDeadLetter, useEventDetail, useEvents, useOutboxSummary, useReplayDeadLetter } from '@/lib/queries';
import type { ConsumedEvent, DeadLetter } from '@/lib/types';

const ALL = 'all';
const consumers = ['orchestration', 'analytics', 'notification'];
const eventNames = [
  'transaction.created', 'transaction.validated', 'payment.authorized', 'inventory.reserved',
  'transaction.completed', 'transaction.failed', 'transaction.compensated',
];
const eventStatuses = ['PROCESSED', 'DUPLICATE', 'RETRYING', 'FAILED', 'DEAD_LETTERED'];

export function EventsPage() {
  const outbox = useOutboxSummary();
  const openDead = useDeadLetters({ status: 'OPEN', size: 1 });
  const o = outbox.data;
  return (
    <>
      <PageHeader title="Events" description="Kafka events as each consumer processed them, dead letters, and the transactional outbox." />
      {outbox.error ? (
        <ErrorPanel error={outbox.error} className="mb-8" onRetry={() => void outbox.refetch()} />
      ) : (
        <MetricStrip
          className="mb-8"
          loading={outbox.isPending}
          metrics={[
            { label: 'Published last hour', value: o ? formatNumber(o.publishedLastHour) : null, detail: 'from the outbox' },
            {
              label: 'Outbox pending', value: o ? formatNumber(o.pending) : null, tone: o && o.pending > 0 ? 'warning' : 'default',
              detail: o?.oldestPendingAgeMs !== undefined ? `oldest ${formatMs(o.oldestPendingAgeMs)}` : 'none waiting',
            },
            { label: 'Outbox failed', value: o ? formatNumber(o.failed) : null, tone: o && o.failed > 0 ? 'danger' : 'default', detail: o?.oldestFailureReason },
            {
              label: 'Open dead letters', value: openDead.data ? formatNumber(openDead.data.page.totalItems) : null,
              tone: openDead.data && openDead.data.page.totalItems > 0 ? 'danger' : 'default',
            },
          ]}
        />
      )}
      <Tabs
        label="Event views"
        items={[
          { value: 'consumed', label: 'Consumed events', content: <ConsumedEvents /> },
          { value: 'dead', label: 'Dead letters', count: openDead.data?.page.totalItems, content: <DeadLetters /> },
        ]}
      />
    </>
  );
}

const consumedColumns: Column<ConsumedEvent>[] = [
  { key: 'type', header: 'Event', cell: (e) => <span className="font-mono text-caption">{e.eventType}</span> },
  { key: 'consumer', header: 'Consumer', cell: (e) => <span className="text-secondary">{e.consumer}</span> },
  { key: 'status', header: 'Status', cell: (e) => <StatusBadge status={e.status} /> },
  { key: 'attempt', header: 'Attempt', align: 'right', cell: (e) => e.attempt },
  { key: 'pos', header: 'Partition · offset', align: 'right', cell: (e) => (e.partition !== undefined ? `${e.partition} · ${e.offset}` : '—') },
  { key: 'lag', header: 'Lag', align: 'right', cell: (e) => formatMs(e.lagMs) },
  { key: 'at', header: 'Recorded', align: 'right', cell: (e) => <span title={e.recordedAt}>{formatRelative(e.recordedAt)}</span> },
];

function ConsumedEvents() {
  const [consumer, setConsumer] = useState(ALL);
  const [eventName, setEventName] = useState(ALL);
  const [status, setStatus] = useState(ALL);
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<string | null>(null);
  const events = useEvents({
    consumer: consumer === ALL ? undefined : consumer,
    topic: eventName === ALL ? undefined : `stratum.${eventName}.v1`,
    status: status === ALL ? undefined : status,
    page,
    size: 25,
  });
  const reset = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setPage(0);
  };
  return (
    <>
      <FilterBar>
        <Select label="Consumer" value={consumer} onValueChange={reset(setConsumer)} options={[{ value: ALL, label: 'All consumers' }, ...consumers.map((c) => ({ value: c, label: c }))]} />
        <Select label="Event" value={eventName} onValueChange={reset(setEventName)} options={[{ value: ALL, label: 'All events' }, ...eventNames.map((n) => ({ value: n, label: n }))]} />
        <Select label="Status" value={status} onValueChange={reset(setStatus)} options={[{ value: ALL, label: 'All statuses' }, ...eventStatuses.map((s) => ({ value: s, label: humanize(s) }))]} />
      </FilterBar>
      <div className="mt-4">
        {events.error ? (
          <ErrorPanel error={events.error} onRetry={() => void events.refetch()} />
        ) : (
          <>
            <Table
              caption="Consumed events"
              columns={consumedColumns}
              rows={events.data?.items ?? []}
              loading={events.isPending}
              rowKey={(e) => e.id}
              onRowClick={(e) => setSelected(e.eventId)}
              empty={<EmptyState icon={Inbox} title="No events match" />}
            />
            {events.data && (
              <Pagination page={page} size={25} totalElements={events.data.page.totalItems} onPageChange={setPage} />
            )}
          </>
        )}
      </div>
      <EventDrawer eventId={selected} onClose={() => setSelected(null)} />
    </>
  );
}

function EventDrawer({ eventId, onClose }: { eventId: string | null; onClose: () => void }) {
  const detail = useEventDetail(eventId);
  const d = detail.data;
  const transactionId = typeof d?.envelope?.transactionId === 'string' ? d.envelope.transactionId : undefined;
  return (
    <Drawer open={eventId !== null} onOpenChange={(o) => !o && onClose()} title={d?.eventType ?? 'Event'} description={d?.topic}>
      {detail.error ? (
        <ErrorPanel error={detail.error} />
      ) : !d ? (
        <Skeleton className="h-48 w-full" />
      ) : (
        <div className="flex flex-col gap-6">
          <KeyValueList
            items={[
              { label: 'Event id', value: <code className="text-caption break-all">{d.eventId}</code> },
              { label: 'Published', value: d.publishStatus && <StatusBadge status={d.publishStatus} /> },
              { label: 'Publish attempts', value: d.publishAttempts },
              { label: 'Created', value: d.createdAt && formatTimestamp(d.createdAt) },
              { label: 'Published at', value: d.publishedAt && formatTimestamp(d.publishedAt) },
              {
                label: 'Transaction',
                value: transactionId && (
                  <Link className="text-accent hover:underline" to={`/transactions/${transactionId}`} onClick={onClose}>
                    Open transaction
                  </Link>
                ),
              },
            ]}
          />
          <section>
            <h3 className="mb-2 text-micro text-tertiary">Processing by consumer</h3>
            <ul className="flex flex-col divide-y divide-border">
              {d.processing.map((p) => (
                <li key={p.id} className="flex items-center justify-between gap-3 py-2">
                  <span className="text-callout text-primary">{p.consumer}</span>
                  <span className="flex items-center gap-3 text-caption text-tertiary">
                    attempt {p.attempt} · {formatMs(p.lagMs)} lag <StatusBadge status={p.status} />
                  </span>
                </li>
              ))}
            </ul>
          </section>
          <section>
            <h3 className="mb-2 text-micro text-tertiary">Envelope</h3>
            <pre className="max-h-80 overflow-auto rounded-control bg-surface-subtle p-3 font-mono text-caption text-secondary">
              {JSON.stringify(d.envelope, null, 2)}
            </pre>
          </section>
        </div>
      )}
    </Drawer>
  );
}

const deadColumns: Column<DeadLetter>[] = [
  { key: 'topic', header: 'Original topic', cell: (d) => <span className="font-mono text-caption">{d.originalTopic}</span> },
  { key: 'consumer', header: 'Consumer', cell: (d) => <span className="text-secondary">{d.consumer}</span> },
  { key: 'error', header: 'Error', cell: (d) => <span className="line-clamp-1 text-caption text-secondary">{d.errorMessage ?? d.errorClass}</span> },
  { key: 'status', header: 'Status', cell: (d) => <StatusBadge status={d.status} tone={d.status === 'OPEN' ? 'danger' : undefined} /> },
  { key: 'at', header: 'Dead-lettered', align: 'right', cell: (d) => <span title={d.deadLetteredAt}>{formatRelative(d.deadLetteredAt)}</span> },
];

function DeadLetters() {
  const [status, setStatus] = useState('OPEN');
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<DeadLetter | null>(null);
  const dead = useDeadLetters({ status: status === ALL ? undefined : status, page, size: 25 });
  return (
    <>
      <FilterBar>
        <Select
          label="Dead-letter status"
          value={status}
          onValueChange={(v) => {
            setStatus(v);
            setPage(0);
          }}
          options={[{ value: ALL, label: 'All' }, { value: 'OPEN', label: 'Open' }, { value: 'REPLAYED', label: 'Replayed' }, { value: 'DISCARDED', label: 'Discarded' }]}
        />
      </FilterBar>
      <div className="mt-4">
        {dead.error ? (
          <ErrorPanel error={dead.error} onRetry={() => void dead.refetch()} />
        ) : (
          <>
            <Table
              caption="Dead letters"
              columns={deadColumns}
              rows={dead.data?.items ?? []}
              loading={dead.isPending}
              rowKey={(d) => d.id}
              onRowClick={setSelected}
              empty={
                <EmptyState
                  icon={MailCheck}
                  title={status === 'OPEN' ? 'No open dead letters' : 'Nothing here'}
                  description="Events land here when a consumer cannot process them after its retries."
                />
              }
            />
            {dead.data && <Pagination page={page} size={25} totalElements={dead.data.page.totalItems} onPageChange={setPage} />}
          </>
        )}
      </div>
      <DeadLetterDrawer letter={selected} onClose={() => setSelected(null)} />
    </>
  );
}

function DeadLetterDrawer({ letter, onClose }: { letter: DeadLetter | null; onClose: () => void }) {
  const { can } = useAuth();
  const toast = useToast();
  const replay = useReplayDeadLetter();
  const discard = useDiscardDeadLetter();
  const [reason, setReason] = useState('');
  const actionable = letter?.status === 'OPEN' && can(Permission.EventReplay);
  const done = (title: string) => () => {
    toast({ title, tone: 'success' });
    setReason('');
    onClose();
  };
  const fail = (e: Error) => toast({ title: 'Action refused', description: e.message, tone: 'danger' });

  return (
    <Drawer
      open={letter !== null}
      onOpenChange={(o) => !o && onClose()}
      title="Dead letter"
      description={letter?.originalTopic}
      footer={
        actionable && letter ? (
          <>
            <Button
              variant="danger"
              disabled={reason.trim().length === 0}
              loading={discard.isPending}
              onClick={() => discard.mutate({ id: letter.id, reason: reason.trim() }, { onSuccess: done('Dead letter discarded'), onError: fail })}
            >
              Discard
            </Button>
            <Button variant="primary" loading={replay.isPending} onClick={() => replay.mutate(letter.id, { onSuccess: done('Event replayed to its topic'), onError: fail })}>
              Replay
            </Button>
          </>
        ) : undefined
      }
    >
      {letter && (
        <div className="flex flex-col gap-6">
          <KeyValueList
            items={[
              { label: 'Status', value: <StatusBadge status={letter.status} /> },
              { label: 'Consumer', value: letter.consumer },
              { label: 'Attempts', value: letter.attempts },
              { label: 'Error', value: letter.errorMessage },
              { label: 'Error class', value: letter.errorClass && <code className="text-caption break-all">{letter.errorClass}</code> },
              { label: 'Event id', value: letter.eventId && <code className="text-caption break-all">{letter.eventId}</code> },
              { label: 'Dead-lettered', value: formatTimestamp(letter.deadLetteredAt) },
              { label: 'Resolved', value: letter.resolvedAt && formatTimestamp(letter.resolvedAt) },
            ]}
          />
          <section>
            <h3 className="mb-2 text-micro text-tertiary">Payload</h3>
            <pre className="max-h-72 overflow-auto rounded-control bg-surface-subtle p-3 font-mono text-caption whitespace-pre-wrap text-secondary">
              {typeof letter.payload === 'string' ? letter.payload : JSON.stringify(letter.payload, null, 2)}
            </pre>
          </section>
          {actionable && (
            <Panel className="border-dashed" title="Resolve">
              <p className="mb-3 text-caption text-secondary">
                Replay publishes the original payload to its topic again. Discard closes it without processing and needs a reason.
              </p>
              <Input label="Reason for discarding" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
            </Panel>
          )}
        </div>
      )}
    </Drawer>
  );
}
