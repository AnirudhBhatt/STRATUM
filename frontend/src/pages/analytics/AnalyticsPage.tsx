import { useState } from 'react';
import { BarList, ErrorPanel, MetricStrip, Panel, Skeleton, Table, WindowPicker, bucketFor, type TimeWindow } from '@/components/ui';
import { ChartFrame, TimeSeriesChart, seriesColors } from '@/components/ui/ChartFrame';
import { PageHeader } from '@/components/shell/PageHeader';
import { formatMs, formatNumber, formatPercent, humanize } from '@/lib/format';
import { useFailureRates, useLatency, useOverview, useRecoveryStats, useThroughput } from '@/lib/queries';
import type { LatencyPoint, ThroughputPoint } from '@/lib/types';
import { latencySeries, throughputSeries, timeLabel } from './chartFormats';

/** Every figure here is computed by the API from recorded rows for the chosen window; nothing is sampled or projected. */
export function AnalyticsPage() {
  const [window, setWindow] = useState<TimeWindow>('24h');
  const bucket = bucketFor(window);
  const overview = useOverview(window);
  const throughput = useThroughput(window, bucket);
  const latency = useLatency(window, bucket);
  const failures = useFailureRates(window);
  const recovery = useRecoveryStats(window);
  const o = overview.data;
  const f = failures.data;
  const r = recovery.data;
  const firstError = overview.error ?? failures.error ?? recovery.error;

  return (
    <>
      <PageHeader
        title="Analytics"
        description="Outcome, latency, failure and recovery trends, computed from recorded transactions, steps and recovery attempts."
        actions={<WindowPicker value={window} onValueChange={setWindow} />}
      />
      {firstError ? (
        <ErrorPanel error={firstError} className="mb-8" />
      ) : (
        <MetricStrip
          className="mb-10"
          loading={overview.isPending || failures.isPending || recovery.isPending}
          metrics={[
            { label: 'Success rate', value: formatPercent(o?.successRate), detail: o && `${formatNumber(o.finished)} finished` },
            {
              label: 'Failed or compensated', value: formatPercent(f?.failureRate),
              detail: f && `${formatNumber(f.failedOrCompensated)} of ${formatNumber(f.finished)}`,
            },
            { label: 'p95 duration', value: formatMs(o?.duration.p95Ms), detail: o && `p99 ${formatMs(o.duration.p99Ms)}` },
            {
              label: 'Recovery success', value: formatPercent(r?.successRate),
              detail: r && `${formatNumber(r.succeeded)} of ${formatNumber(r.attempts)} attempts`,
            },
            { label: 'Time to recover', value: formatMs(r?.timeToRecover.p50Ms), detail: r && `p50 · ${formatNumber(r.timeToRecover.sampleSize)} recovered` },
          ]}
        />
      )}

      <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
        <ChartFrame
          title="Transactions over time"
          description={`Per ${bucket}. Accepted by creation time; outcomes by finish time.`}
          legend={throughputSeries.map((s, i) => ({ label: s.label, color: seriesColors[i]! }))}
        >
          {throughput.error ? (
            <ErrorPanel error={throughput.error} />
          ) : throughput.isPending ? (
            <Skeleton className="h-[220px] w-full" />
          ) : (
            <TimeSeriesChart
              data={throughput.data as unknown as Record<string, number | string | null>[]}
              x="bucketStart"
              series={throughputSeries}
              valueFormat={formatNumber}
              timeFormat={(v) => timeLabel(v, window)}
            />
          )}
        </ChartFrame>
        <ChartFrame
          title="Completed transaction duration"
          description={`Percentiles per ${bucket}, started → finished. Buckets with no completed transaction are left empty.`}
          legend={latencySeries.map((s, i) => ({ label: s.label, color: seriesColors[i]! }))}
        >
          {latency.error ? (
            <ErrorPanel error={latency.error} />
          ) : latency.isPending ? (
            <Skeleton className="h-[220px] w-full" />
          ) : latency.data.series.length === 0 || !throughput.data ? (
            <p className="py-20 text-center text-callout text-tertiary">No transaction completed in this window.</p>
          ) : (
            <TimeSeriesChart
              data={durationGrid(throughput.data, latency.data.series)}
              x="bucketStart"
              series={latencySeries}
              dots
              valueFormat={formatMs}
              timeFormat={(v) => timeLabel(v, window)}
            />
          )}
        </ChartFrame>
      </div>

      <div className="mt-6 grid grid-cols-1 gap-6 xl:grid-cols-2">
        <Panel title="Step latency" description="p95 per Saga step, with p50 and sample size.">
          {latency.data ? (
            <BarList
              label="p95 latency by step"
              items={latency.data.bySteps.map((s) => ({
                key: s.stepType,
                label: `${humanize(s.stepType)} · ${s.serviceCode}`,
                value: s.p95Ms ?? 0,
                display: formatMs(s.p95Ms),
                detail: `p50 ${formatMs(s.p50Ms)} · p99 ${formatMs(s.p99Ms)} · ${formatNumber(s.sampleSize)} runs`,
              }))}
            />
          ) : (
            <Skeleton className="h-48 w-full" />
          )}
        </Panel>
        <Panel title="Failures by cause" description="Failed or compensated transactions, by the step and code that stopped them.">
          {!f ? (
            <Skeleton className="h-48 w-full" />
          ) : f.byFailure.length === 0 ? (
            <p className="py-10 text-center text-callout text-tertiary">No failures in this window.</p>
          ) : (
            <BarList
              label="Failures by cause"
              color="var(--series-3)"
              items={f.byFailure.map((x) => ({
                key: `${x.stepType}-${x.failureCode}`,
                label: x.failureCode,
                value: x.count,
                display: formatNumber(x.count),
                detail: `${humanize(x.stepType)} · ${humanize(x.failureClass).toLowerCase()}`,
              }))}
            />
          )}
        </Panel>
      </div>

      <div className="mt-6 grid grid-cols-1 gap-6 xl:grid-cols-2">
        <Panel title="Retries by step" flush>
          <Table
            className="rounded-none border-x-0 border-b-0"
            caption="Retries by step"
            loading={!f}
            rows={f?.retries ?? []}
            rowKey={(x) => x.stepType}
            columns={[
              { key: 'step', header: 'Step', cell: (x) => humanize(x.stepType) },
              { key: 'exec', header: 'Executions', align: 'right', cell: (x) => formatNumber(x.executions) },
              { key: 'retried', header: 'Retried', align: 'right', cell: (x) => formatNumber(x.retriedExecutions) },
              { key: 'extra', header: 'Extra attempts', align: 'right', cell: (x) => formatNumber(x.extraAttempts) },
            ]}
          />
        </Panel>
        <Panel title="Recovery attempts" flush>
          <Table
            className="rounded-none border-x-0 border-b-0"
            caption="Recovery attempts by trigger, action and outcome"
            loading={!r}
            rows={r?.breakdown ?? []}
            rowKey={(x) => `${x.trigger}-${x.action}-${x.outcome}`}
            empty={<p className="py-10 text-center text-callout text-tertiary">No recovery attempts in this window.</p>}
            columns={[
              { key: 'trigger', header: 'Trigger', cell: (x) => humanize(x.trigger) },
              { key: 'action', header: 'Action', cell: (x) => humanize(x.action) },
              { key: 'outcome', header: 'Outcome', cell: (x) => humanize(x.outcome) },
              { key: 'count', header: 'Count', align: 'right', cell: (x) => formatNumber(x.count) },
            ]}
          />
        </Panel>
      </div>
    </>
  );
}

/** Places latency points on the full bucket grid so empty buckets show as gaps instead of being interpolated across. */
function durationGrid(grid: ThroughputPoint[], points: LatencyPoint[]) {
  const byBucket = new Map(points.map((p) => [new Date(p.bucketStart).getTime(), p]));
  return grid.map((g) => {
    const p = byBucket.get(new Date(g.bucketStart).getTime());
    return { bucketStart: g.bucketStart, p50Ms: p?.p50Ms ?? null, p95Ms: p?.p95Ms ?? null, p99Ms: p?.p99Ms ?? null };
  });
}
