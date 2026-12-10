import { useState } from 'react';
import { useSearchParams } from 'react-router';
import {
  Button, Drawer, ErrorPanel, Input, KeyValueList, Segmented, Skeleton, StatusBadge, Table, useToast, WindowPicker,
  type Column, type TimeWindow,
} from '@/components/ui';
import { ChartFrame, TimeSeriesChart, seriesColors } from '@/components/ui/ChartFrame';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { formatDuration, formatMs, formatNumber, formatPercent, formatRelative, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useRetryPolicies, useServiceHealth, useServiceMetrics, useServices, useSetFaultProfile } from '@/lib/queries';
import type { FaultProfile, Service } from '@/lib/types';
import { latencySeries, timeLabel } from './analytics/chartFormats';

const columns: Column<Service>[] = [
  {
    key: 'name', header: 'Service',
    cell: (s) => (
      <span className="flex flex-col">
        <span className="text-primary">{s.name}</span>
        <span className="text-caption text-tertiary">{s.simulated ? 'Simulated in process' : 'STRATUM component'}</span>
      </span>
    ),
  },
  { key: 'status', header: 'Status', cell: (s) => <StatusBadge status={s.status} /> },
  { key: 'circuit', header: 'Circuit', cell: (s) => <StatusBadge status={s.circuitState} /> },
  { key: 'fault', header: 'Fault profile', cell: (s) => <FaultSummary profile={s.faultProfile} simulated={s.simulated} /> },
  { key: 'requests', header: 'Calls (15 s)', align: 'right', cell: (s) => (s.lastWindow ? formatNumber(s.lastWindow.requests) : '—') },
  { key: 'errors', header: 'Errors', align: 'right', cell: (s) => (s.lastWindow ? formatNumber(s.lastWindow.errors) : '—') },
  { key: 'p95', header: 'p95', align: 'right', cell: (s) => formatMs(s.lastWindow?.p95Ms) },
];

function FaultSummary({ profile, simulated }: { profile: FaultProfile; simulated: boolean }) {
  if (!simulated) return <span className="text-tertiary">Not injectable</span>;
  if (profile.mode === 'NORMAL') return <span className="text-secondary">Normal</span>;
  if (profile.mode === 'DOWN') return <StatusBadge status="DOWN" label="Down (injected)" />;
  return (
    <span className="text-caption text-warning">
      Degraded · {formatPercent(profile.errorRate)} errors · {profile.latencyMs ?? 0} ms
    </span>
  );
}

export function ServicesPage() {
  const services = useServices();
  // ?service=CODE opens a service directly (linked from the topology inspector).
  const [params, setParams] = useSearchParams();
  const selected = params.get('service');
  const setSelected = (code: string | null) => setParams(code ? { service: code } : {}, { replace: true });
  const service = services.data?.find((s) => s.code === selected) ?? null;
  return (
    <>
      <PageHeader
        title="Services"
        description="Health and circuit breakers per service. Status is derived from recorded calls every 15 s; with no calls in a window the last known status is kept."
      />
      {services.error ? (
        <ErrorPanel error={services.error} onRetry={() => void services.refetch()} />
      ) : (
        <Table
          caption="Services"
          columns={columns}
          rows={services.data ?? []}
          loading={services.isPending}
          rowKey={(s) => s.code}
          selectedKey={selected ?? undefined}
          onRowClick={(s) => setSelected(s.code)}
        />
      )}
      <ServiceDrawer service={service} onClose={() => setSelected(null)} />
    </>
  );
}

function ServiceDrawer({ service, onClose }: { service: Service | null; onClose: () => void }) {
  const [window, setWindow] = useState<TimeWindow>('1h');
  const code = service?.code ?? null;
  const metrics = useServiceMetrics(code, window);
  const health = useServiceHealth(code, window);
  const { can } = useAuth();
  const policies = useRetryPolicies();
  const policy = policies.data?.find((p) => p.serviceCode === code);
  const latencyData = (metrics.data ?? []).map((m) => ({ at: m.at, p50Ms: m.p50Ms ?? null, p95Ms: m.p95Ms ?? null, p99Ms: m.p99Ms ?? null }));
  const throughputData = (metrics.data ?? []).map((m) => ({ at: m.at, throughput: m.throughputPerSecond }));
  const calls = (health.data ?? []).reduce((n, h) => n + h.requests, 0);
  const errors = (health.data ?? []).reduce((n, h) => n + h.errors, 0);

  return (
    <Drawer open={service !== null} onOpenChange={(o) => !o && onClose()} title={service?.name ?? ''} description={service?.description}>
      {service && (
        <div className="flex flex-col gap-6">
          <KeyValueList
            items={[
              { label: 'Status', value: <StatusBadge status={service.status} /> },
              { label: 'Circuit breaker', value: <StatusBadge status={service.circuitState} /> },
              { label: 'Kind', value: service.simulated ? 'Simulated in process (no external system)' : 'STRATUM component' },
              { label: `Calls · ${window}`, value: health.data ? `${formatNumber(calls)} (${formatNumber(errors)} errors)` : undefined },
              {
                label: 'Retry policy',
                value: policy && `${policy.maxAttempts} attempts · ${formatDuration(policy.initialBackoffMs)} backoff ×${policy.backoffMultiplier} · timeout ${formatDuration(policy.timeoutMs)}`,
              },
              { label: 'Updated', value: formatRelative(service.updatedAt) },
            ]}
          />
          <div className="flex justify-end">
            {/* Raw 15 s snapshots: longer windows would send thousands of points. */}
            <WindowPicker value={window} onValueChange={setWindow} only={['1h', '6h']} />
          </div>
          <ChartFrame
            title="Call latency"
            description="Percentiles per 15 s window. Gaps are windows with no calls."
            legend={latencySeries.map((s, i) => ({ label: s.label, color: seriesColors[i]! }))}
          >
            {metrics.error ? (
              <ErrorPanel error={metrics.error} />
            ) : metrics.isPending ? (
              <Skeleton className="h-[180px] w-full" />
            ) : (
              <TimeSeriesChart data={latencyData} x="at" series={latencySeries} height={180} valueFormat={formatMs} timeFormat={(v) => timeLabel(v, window)} />
            )}
          </ChartFrame>
          <ChartFrame title="Throughput" description="Calls per second per window.">
            {metrics.isPending ? (
              <Skeleton className="h-[140px] w-full" />
            ) : (
              <TimeSeriesChart
                data={throughputData}
                x="at"
                series={[{ key: 'throughput', label: 'Calls / s' }]}
                height={140}
                valueFormat={(v) => v.toFixed(2)}
                timeFormat={(v) => timeLabel(v, window)}
              />
            )}
          </ChartFrame>
          {service.simulated && can(Permission.ServiceConfigure) && <FaultEditor key={service.code} service={service} />}
        </div>
      )}
    </Drawer>
  );
}

function FaultEditor({ service }: { service: Service }) {
  const toast = useToast();
  const save = useSetFaultProfile();
  const [mode, setMode] = useState<FaultProfile['mode']>(service.faultProfile.mode);
  const [errorPct, setErrorPct] = useState(String(Math.round((service.faultProfile.errorRate ?? 0.3) * 100)));
  const [latency, setLatency] = useState(String(service.faultProfile.latencyMs ?? 400));
  const [jitter, setJitter] = useState(String(service.faultProfile.latencyJitterMs ?? 100));
  const pct = Number(errorPct);
  const valid = mode !== 'DEGRADED' || (pct >= 0 && pct <= 100 && Number(latency) >= 0 && Number(latency) <= 30000 && Number(jitter) >= 0 && Number(jitter) <= 10000);

  return (
    <section className="rounded-panel border border-dashed border-border-strong p-4">
      <h3 className="text-headline text-primary">Fault injection</h3>
      <p className="mt-1 mb-4 text-caption text-secondary">
        Changes how this simulated service answers, to exercise retries, breakers and compensation. Audited.
      </p>
      <Segmented<FaultProfile['mode']>
        label="Fault mode"
        value={mode}
        onValueChange={setMode}
        options={[
          { value: 'NORMAL', label: 'Normal' },
          { value: 'DEGRADED', label: 'Degraded' },
          { value: 'DOWN', label: 'Down' },
        ]}
      />
      {mode === 'DEGRADED' && (
        <div className="mt-4 grid grid-cols-3 gap-3">
          <Input label="Error rate %" type="number" min={0} max={100} value={errorPct} onChange={(e) => setErrorPct(e.target.value)} />
          <Input label="Latency ms" type="number" min={0} max={30000} value={latency} onChange={(e) => setLatency(e.target.value)} />
          <Input label="Jitter ms" type="number" min={0} max={10000} value={jitter} onChange={(e) => setJitter(e.target.value)} />
        </div>
      )}
      <p className="mt-3 text-caption text-tertiary">
        {mode === 'NORMAL' && 'Calls behave as implemented.'}
        {mode === 'DEGRADED' && 'Each call is delayed by latency ± jitter and fails with the error rate, as if it answered 503.'}
        {mode === 'DOWN' && 'Every call fails as unavailable.'}
      </p>
      <div className="mt-4 flex justify-end">
        <Button
          variant="primary"
          disabled={!valid}
          loading={save.isPending}
          onClick={() =>
            save.mutate(
              {
                code: service.code,
                profile: mode === 'DEGRADED'
                  ? { mode, errorRate: pct / 100, latencyMs: Number(latency), latencyJitterMs: Number(jitter) }
                  : { mode },
              },
              {
                onSuccess: () => toast({ title: `${service.name}: ${humanize(mode).toLowerCase()}`, tone: 'success' }),
                onError: (e) => toast({ title: 'Fault profile refused', description: e.message, tone: 'danger' }),
              },
            )
          }
        >
          Apply
        </Button>
      </div>
    </section>
  );
}
