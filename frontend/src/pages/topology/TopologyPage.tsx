import { Component, lazy, Suspense, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { useReducedMotion } from 'motion/react';
import { ArrowRight, Pause, Play, RotateCcw, X } from 'lucide-react';
import {
  Button, ErrorPanel, IconButton, Input, KeyValueList, Panel, Segmented, Skeleton, StatusBadge, statusLabel,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { cn } from '@/lib/cn';
import { formatMs, formatNumber, formatRelative, humanize } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useServices } from '@/lib/queries';
import { useFollow, useTopology, useTraffic, webglAvailable, type TopologyNode } from './model';
import { TopologyView2D } from './TopologyView2D';

// The 3D scene and three.js load only when that view is shown.
const TopologyView3D = lazy(() => import('./TopologyView3D'));

type View = '3d' | '2d';
const VIEW_KEY = 'stratum.topology.view';

function initialView(): View {
  if (!webglAvailable()) return '2d';
  try {
    return localStorage.getItem(VIEW_KEY) === '2d' ? '2d' : '3d';
  } catch {
    return '3d';
  }
}

export function TopologyPage() {
  const { can } = useAuth();
  const reduced = useReducedMotion() ?? false;
  const topology = useTopology();
  const [webgl] = useState(webglAvailable);
  const [view, setView] = useState<View>(initialView);
  const [fallback, setFallback] = useState(false);
  const [paused, setPaused] = useState(false);
  const [selected, setSelected] = useState<string | null>(null);
  const follow = useFollow();
  const canEvents = can(Permission.EventRead);
  const { particles } = useTraffic(topology.data, canEvents, paused || reduced);
  const shown: View = view === '3d' && webgl && !fallback ? '3d' : '2d';

  const choose = (v: View) => {
    setView(v);
    setFallback(false);
    try {
      localStorage.setItem(VIEW_KEY, v);
    } catch {
      // the choice lasts for this visit only
    }
  };

  const node = topology.data?.nodes.find((n) => n.code === selected) ?? null;
  const viewProps = topology.data && {
    topology: topology.data,
    particles,
    selected,
    onSelect: setSelected,
    highlight: follow.active?.serviceCode ?? null,
    reduced: reduced || paused,
  };

  return (
    <>
      <PageHeader
        title="Topology"
        description="The orchestration engine and the services it calls, with traffic drawn from recorded calls and events."
        actions={
          <>
            {!reduced && (
              <IconButton label={paused ? 'Resume traffic' : 'Pause traffic'} onClick={() => setPaused((p) => !p)}>
                {paused ? <Play /> : <Pause />}
              </IconButton>
            )}
            <Segmented<View>
              label="Topology view"
              value={shown}
              onValueChange={choose}
              options={[
                { value: '3d', label: '3D' },
                { value: '2d', label: '2D' },
              ]}
            />
          </>
        }
      />

      {!webgl && <p className="mb-3 text-caption text-secondary">This browser cannot draw WebGL, so the 2D view is shown.</p>}
      {fallback && <p className="mb-3 text-caption text-secondary">The 3D view could not start in this browser, so the 2D view is shown.</p>}

      <div className="relative h-[clamp(460px,62vh,660px)] overflow-hidden rounded-panel border border-border bg-surface">
        {topology.error ? (
          <ErrorPanel error={topology.error} onRetry={() => void topology.refetch()} className="m-5" />
        ) : !viewProps ? (
          <Skeleton className="h-full w-full rounded-none" />
        ) : shown === '3d' ? (
          <SceneBoundary onError={() => setFallback(true)}>
            <Suspense fallback={<Skeleton className="h-full w-full rounded-none" />}>
              <TopologyView3D {...viewProps} />
            </Suspense>
          </SceneBoundary>
        ) : (
          <TopologyView2D {...viewProps} />
        )}

        <Legend />
        {topology.data && (
          <p className="pointer-events-none absolute top-3 left-4 text-caption text-tertiary">
            Updated {formatRelative(new Date(topology.dataUpdatedAt).toISOString())}
          </p>
        )}
        {node && <Inspector node={node} onClose={() => setSelected(null)} />}
      </div>

      <div className="mt-6 grid grid-cols-1 gap-6 xl:grid-cols-2">
        <FollowPanel follow={follow} />
        <Panel title="What the traffic shows">
          <ul className="flex flex-col gap-2 text-callout text-secondary">
            <li>
              <span className="text-primary">Solid edges</span> are synchronous gateway calls. Their particles replay the call rate and error
              share each service recorded in its last 15 s window, capped at 8 a second.
            </li>
            <li>
              <span className="text-primary">Dashed edges</span> cross Kafka. Each particle is one event a consumer recorded since the page
              last checked.{!canEvents && ' Your role cannot read events, so these edges stay quiet.'}
            </li>
            <li>
              <span className="text-primary">Coral</span> particles are failed calls or events, and the receiving node pulses when one arrives.
            </li>
            <li>
              Customer, order, payment and inventory are in-process simulations; no external system is called.
              {reduced && ' Motion is reduced, so edges with traffic are highlighted instead of animated.'}
            </li>
          </ul>
        </Panel>
      </div>
    </>
  );
}

class SceneBoundary extends Component<{ children: ReactNode; onError: () => void }, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  componentDidCatch() {
    this.props.onError();
  }
  render() {
    return this.state.failed ? null : this.props.children;
  }
}

function Legend() {
  const items = [
    { label: 'Healthy', token: '--success' },
    { label: 'Degraded or half-open', token: '--warning' },
    { label: 'Down or open circuit', token: '--danger' },
    { label: 'No recent calls', token: '--text-tertiary' },
  ];
  return (
    <ul aria-label="Legend" className="glass pointer-events-none absolute bottom-3 left-3 flex flex-wrap gap-x-4 gap-y-1 rounded-control border border-border px-3 py-2">
      {items.map((i) => (
        <li key={i.label} className="flex items-center gap-1.5 text-caption text-secondary">
          <span aria-hidden className="size-2 rounded-full" style={{ background: `var(${i.token})` }} />
          {i.label}
        </li>
      ))}
      <li className="flex items-center gap-1.5 text-caption text-secondary">
        <span aria-hidden className="h-0 w-4 border-t border-dashed border-[var(--text-tertiary)]" />
        Via Kafka
      </li>
    </ul>
  );
}

function Inspector({ node, onClose }: { node: TopologyNode; onClose: () => void }) {
  const services = useServices();
  const service = services.data?.find((s) => s.code === node.code);
  const w = node.lastWindow;
  return (
    <aside
      aria-label={`${node.name} details`}
      className="glass absolute top-3 right-3 bottom-3 flex w-[min(320px,calc(100%-24px))] flex-col overflow-y-auto rounded-overlay border border-border-strong p-5 shadow-raised"
    >
      <div className="mb-4 flex items-start justify-between gap-3">
        <div>
          <h2 className="text-headline text-primary">{node.name}</h2>
          <p className="mt-0.5 text-caption text-secondary">{service?.description ?? (node.simulated ? 'Simulated service' : 'STRATUM component')}</p>
        </div>
        <IconButton label="Close details" onClick={onClose}>
          <X />
        </IconButton>
      </div>
      <KeyValueList
        items={[
          { label: 'Status', value: <StatusBadge status={node.status} /> },
          { label: 'Circuit', value: <StatusBadge status={node.circuitState} /> },
          { label: 'Kind', value: node.simulated ? 'Simulated in process' : 'STRATUM component' },
          {
            label: 'Fault profile',
            value: service && (node.simulated ? statusLabel(service.faultProfile.mode) : 'Not injectable'),
          },
        ]}
      />
      <h3 className="mt-5 mb-2 text-micro text-tertiary">Last 15 s window</h3>
      {w ? (
        <KeyValueList
          items={[
            { label: 'Calls', value: `${formatNumber(w.requests)} (${formatNumber(w.errors)} failed)` },
            { label: 'Rate', value: `${w.throughputPerSecond.toFixed(2)} / s` },
            { label: 'p95 latency', value: formatMs(w.p95Ms) },
          ]}
        />
      ) : (
        <p className="text-callout text-tertiary">No calls are routed through the gateway for this component.</p>
      )}
      <Link to={`/services?service=${node.code}`} className="mt-auto inline-flex items-center gap-1 pt-5 text-callout text-accent hover:underline">
        Open in Services <ArrowRight aria-hidden className="size-3.5" />
      </Link>
    </aside>
  );
}

function FollowPanel({ follow }: { follow: ReturnType<typeof useFollow> }) {
  const [reference, setReference] = useState('');
  const done = follow.tx !== null && follow.index >= follow.steps.length;
  return (
    <Panel
      title="Follow a transaction"
      description="Replays a transaction's real path step by step. Each step lasts its recorded time, stretched to at least 0.45 s so short steps stay visible."
    >
      <form
        className="flex items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          if (reference.trim()) void follow.start(reference);
        }}
      >
        <div className="flex-1">
          <Input label="Reference" placeholder="STR-…" value={reference} onChange={(e) => setReference(e.target.value)} />
        </div>
        <Button type="submit" variant="primary" loading={follow.loading} disabled={!reference.trim()}>
          Follow
        </Button>
      </form>
      {follow.error && <p className="mt-3 text-callout text-danger">{follow.error}</p>}
      {follow.tx && (
        <div className="mt-4">
          <div className="mb-3 flex items-center justify-between gap-3">
            <Link to={`/transactions/${follow.tx.id}`} className="font-mono text-callout text-accent hover:underline">
              {follow.tx.reference}
            </Link>
            <div className="flex items-center gap-2">
              <StatusBadge status={follow.tx.status} />
              {done && (
                <IconButton label="Replay" onClick={follow.replay}>
                  <RotateCcw />
                </IconButton>
              )}
              <IconButton label="Stop following" onClick={follow.stop}>
                <X />
              </IconButton>
            </div>
          </div>
          <ol className="flex flex-col gap-1" aria-label="Steps">
            {follow.steps.map((s, i) => (
              <li
                key={`${s.phase}-${s.label}`}
                aria-current={i === follow.index ? 'step' : undefined}
                className={cn(
                  'flex items-center justify-between gap-3 rounded-control px-2 py-1.5 text-callout transition-colors',
                  i === follow.index ? 'bg-accent/10 text-primary' : i < follow.index ? 'text-secondary' : 'text-tertiary',
                )}
              >
                <span className="flex items-center gap-2">
                  <StatusBadge status={i <= follow.index ? s.status : 'PENDING'} label={humanize(s.label)} />
                </span>
                <span className="tnum text-caption">{s.durationMs !== null ? formatMs(s.durationMs) : 'not timed'}</span>
              </li>
            ))}
          </ol>
          {follow.steps.length === 0 && <p className="text-callout text-tertiary">No step of this transaction has run yet.</p>}
        </div>
      )}
    </Panel>
  );
}
