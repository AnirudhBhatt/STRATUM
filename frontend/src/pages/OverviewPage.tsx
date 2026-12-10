import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { ArrowRight, BellOff, CheckCircle2 } from 'lucide-react';
import {
  EmptyState, ErrorPanel, MetricStrip, Panel, Skeleton, StatusBadge, Table, WindowPicker, bucketFor, type TimeWindow,
} from '@/components/ui';
import { ChartFrame, TimeSeriesChart, seriesColors } from '@/components/ui/ChartFrame';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { Permission } from '@/lib/permissions';
import { useAlerts, useOverview, useServices, useThroughput, useTransactions } from '@/lib/queries';
import { formatMs, formatRate, formatNumber, formatPercent, formatRelative } from '@/lib/format';
import type { TransactionSummary } from '@/lib/types';
import { SeverityBadge } from './alerts/AlertBits';
import { timeLabel, throughputSeries } from './analytics/chartFormats';

export function OverviewPage() {
  const { can } = useAuth();
  const [window, setWindow] = useState<TimeWindow>('24h');
  const analytics = can(Permission.AnalyticsRead);
  const overview = useOverview(window, analytics);
  const throughput = useThroughput(window, bucketFor(window), analytics);
  const o = overview.data;

  return (
    <>
      <PageHeader
        title="Overview"
        description="Outcomes, throughput and service health, computed from recorded transactions."
        actions={<WindowPicker value={window} onValueChange={setWindow} />}
      />

      {analytics && overview.error ? (
        <ErrorPanel error={overview.error} onRetry={() => void overview.refetch()} className="mb-8" />
      ) : analytics ? (
        <section aria-label="Headline" className="mb-10 flex flex-col gap-8">
          <div>
            <p className="text-caption text-secondary">Success rate · last {window}</p>
            {overview.isPending ? (
              <Skeleton className="mt-2 h-11 w-40" />
            ) : (
              <p className="text-metric-xl text-primary">{formatPercent(o?.successRate)}</p>
            )}
            {o && (
              <p className="mt-1 text-callout text-secondary">
                {o.finished === 0
                  ? 'No transaction finished in this window.'
                  : `${formatNumber(o.byStatus.COMPLETED ?? 0)} of ${formatNumber(o.finished)} finished transactions completed.`}
              </p>
            )}
          </div>
          <MetricStrip
            loading={overview.isPending}
            metrics={[
              { label: 'Accepted', value: o ? formatNumber(o.accepted) : null, detail: o ? `${formatRate(o.throughputPerMinute)} per minute` : undefined },
              { label: 'p95 duration', value: o ? formatMs(o.duration.p95Ms) : null, detail: o ? `p50 ${formatMs(o.duration.p50Ms)} · ${formatNumber(o.duration.sampleSize)} completed` : undefined },
              { label: 'In flight', value: o ? formatNumber(o.inFlightNow) : null, detail: 'now' },
              {
                label: 'Pending recovery',
                value: o ? formatNumber(o.pendingRecoveryNow) : null,
                tone: o && o.pendingRecoveryNow > 0 ? 'warning' : 'default',
                detail: 'now',
              },
              {
                label: 'Open alerts',
                value: o ? formatNumber(o.openAlerts) : null,
                tone: o && (o.alertsBySeverity.CRITICAL ?? 0) > 0 ? 'danger' : o && o.openAlerts > 0 ? 'warning' : 'default',
                detail: o && o.openAlerts > 0 ? Object.entries(o.alertsBySeverity).map(([s, n]) => `${n} ${s.toLowerCase()}`).join(' · ') : 'now',
              },
            ]}
          />
        </section>
      ) : null}

      <div className="grid grid-cols-1 items-start gap-6 xl:grid-cols-3">
        {analytics && (
          <ChartFrame
            className="xl:col-span-2"
            title="Transactions over time"
            description={`Per ${bucketFor(window)} bucket. Accepted counts by creation time; outcomes by finish time.`}
            legend={throughputSeries.map((s, i) => ({ label: s.label, color: seriesColors[i % seriesColors.length]! }))}
            table={
              throughput.data && (
                <ThroughputTable rows={throughput.data} window={window} />
              )
            }
          >
            {throughput.error ? (
              <ErrorPanel error={throughput.error} onRetry={() => void throughput.refetch()} />
            ) : throughput.isPending ? (
              <Skeleton className="h-[220px] w-full" />
            ) : (
              <TimeSeriesChart
                data={throughput.data as unknown as Record<string, number | string | null>[]}
                x="bucketStart"
                series={throughputSeries}
                valueFormat={(v) => formatNumber(v)}
                timeFormat={(v) => timeLabel(v, window)}
              />
            )}
          </ChartFrame>
        )}
        {can(Permission.ServiceRead) && <ServiceHealthPanel />}
      </div>

      <div className="mt-6 grid grid-cols-1 gap-6 xl:grid-cols-2">
        {can(Permission.AlertRead) && <OpenAlertsPanel />}
        <AttentionPanel />
      </div>
    </>
  );
}

function ThroughputTable({ rows, window }: { rows: { bucketStart: string; accepted: number; completed: number; failed: number; compensated: number }[]; window: TimeWindow }) {
  return (
    <table className="w-full text-left text-caption">
      <thead className="text-tertiary">
        <tr>
          <th className="py-1 font-medium">Bucket</th>
          {throughputSeries.map((s) => (
            <th key={s.key} className="py-1 text-right font-medium">{s.label}</th>
          ))}
        </tr>
      </thead>
      <tbody className="tnum text-secondary">
        {rows.map((r) => (
          <tr key={r.bucketStart}>
            <td className="py-0.5">{timeLabel(r.bucketStart, window)}</td>
            <td className="text-right">{r.accepted}</td>
            <td className="text-right">{r.completed}</td>
            <td className="text-right">{r.failed}</td>
            <td className="text-right">{r.compensated}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function ServiceHealthPanel() {
  const services = useServices();
  return (
    <Panel
      title="Services"
      description="Last recorded status of each service."
      actions={
        <Link to="/services" className="inline-flex items-center gap-1 text-caption text-accent hover:underline">
          Details <ArrowRight aria-hidden className="size-3" />
        </Link>
      }
    >
      {services.error ? (
        <ErrorPanel error={services.error} onRetry={() => void services.refetch()} />
      ) : services.isPending ? (
        <div className="flex flex-col gap-3">{Array.from({ length: 6 }, (_, i) => <Skeleton key={i} className="h-5 w-full" />)}</div>
      ) : (
        <ul className="flex flex-col divide-y divide-border">
          {services.data.map((s) => (
            <li key={s.code} className="flex items-center justify-between gap-3 py-2.5">
              <div className="min-w-0">
                <p className="truncate text-callout text-primary">{s.name}</p>
                <p className="text-caption text-tertiary">
                  {s.simulated ? 'Simulated' : 'STRATUM'}
                  {s.circuitState !== 'CLOSED' && ` · circuit ${s.circuitState.toLowerCase().replace('_', '-')}`}
                  {s.faultProfile.mode !== 'NORMAL' && ` · fault ${s.faultProfile.mode.toLowerCase()}`}
                </p>
              </div>
              <StatusBadge status={s.status} />
            </li>
          ))}
        </ul>
      )}
    </Panel>
  );
}

function OpenAlertsPanel() {
  const navigate = useNavigate();
  const alerts = useAlerts({ status: ['OPEN', 'ACKNOWLEDGED', 'INVESTIGATING'], size: 5 });
  return (
    <Panel
      title="Open alerts"
      flush
      actions={
        <Link to="/alerts" className="inline-flex items-center gap-1 text-caption text-accent hover:underline">
          All alerts <ArrowRight aria-hidden className="size-3" />
        </Link>
      }
    >
      {alerts.error ? (
        <ErrorPanel error={alerts.error} className="mx-5 mb-5" onRetry={() => void alerts.refetch()} />
      ) : !alerts.isPending && alerts.data.items.length === 0 ? (
        <EmptyState icon={BellOff} title="No open alerts" description="The rule engine found nothing that needs attention." />
      ) : (
        <ul className="divide-y divide-border border-t border-border">
          {(alerts.data?.items ?? []).map((a) => (
            <li key={a.id}>
              <button
                type="button"
                onClick={() => navigate(`/alerts?alert=${a.id}`)}
                className="flex w-full flex-wrap items-center gap-x-3 gap-y-1 px-5 py-3 text-left hover:bg-surface-subtle sm:flex-nowrap"
              >
                <SeverityBadge severity={a.severity} />
                <span className="ml-auto text-caption whitespace-nowrap text-tertiary sm:order-last">{formatRelative(a.lastSeenAt)}</span>
                <span className="min-w-0 basis-full text-callout text-primary sm:flex-1 sm:basis-auto sm:truncate">{a.title}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </Panel>
  );
}

function AttentionPanel() {
  const navigate = useNavigate();
  const parked = useTransactions({ status: ['PENDING_RECOVERY'], size: 5, sort: 'updatedAt,desc' });
  const columns = [
    { key: 'ref', header: 'Reference', cell: (t: TransactionSummary) => <span className="font-mono text-caption whitespace-nowrap">{t.reference}</span> },
    { key: 'failure', header: 'Failure', cell: (t: TransactionSummary) => <span className="text-secondary">{t.failure?.code ?? '—'}</span> },
    { key: 'updated', header: 'Updated', align: 'right' as const, cell: (t: TransactionSummary) => formatRelative(t.updatedAt) },
  ];
  return (
    <Panel
      title="Waiting for recovery"
      description="Transactions parked for an operator decision or automatic recovery."
      flush
      actions={
        <Link to="/transactions?status=PENDING_RECOVERY" className="inline-flex items-center gap-1 text-caption text-accent hover:underline">
          View all <ArrowRight aria-hidden className="size-3" />
        </Link>
      }
    >
      {parked.error ? (
        <ErrorPanel error={parked.error} className="mx-5 mb-5" onRetry={() => void parked.refetch()} />
      ) : !parked.isPending && parked.data.items.length === 0 ? (
        <EmptyState icon={CheckCircle2} title="Nothing is parked" description="Every transaction finished or is still running." />
      ) : (
        <Table
          className="rounded-none border-x-0 border-b-0"
          caption="Transactions pending recovery"
          columns={columns}
          rows={parked.data?.items ?? []}
          loading={parked.isPending}
          rowKey={(t) => t.id}
          onRowClick={(t) => navigate(`/transactions/${t.id}`)}
        />
      )}
    </Panel>
  );
}
