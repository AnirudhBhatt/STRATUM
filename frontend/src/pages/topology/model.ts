import { useEffect, useMemo, useRef, useState } from 'react';
import { api } from '@/lib/api';
import { useGet } from '@/lib/queries';
import type { ConsumedEvent, Page, ServiceWindow, Step, TransactionDetail } from '@/lib/types';

export interface TopologyNode {
  code: string;
  name: string;
  simulated: boolean;
  status: string;
  circuitState: string;
  layout: { x: number; y: number; z: number };
  lastWindow?: ServiceWindow;
}

export interface TopologyEdge {
  from: string;
  to: string;
  interaction: 'SYNC' | 'ASYNC' | string;
}

export interface Topology {
  nodes: TopologyNode[];
  edges: TopologyEdge[];
}

/** Five seconds: fresh enough to follow the 15 s health windows without hammering the API. */
export const useTopology = () => useGet<Topology>('/api/v1/services/topology', { refetchInterval: 5000 });

/**
 * Traffic always flows from the engine outward. A SYNC dependency (engine → service) is a gateway call; an ASYNC one
 * (consumer depends on the engine) is an event the engine published and the consumer read from Kafka.
 */
export function flow(edge: TopologyEdge): { source: string; target: string } {
  return edge.interaction === 'ASYNC' ? { source: edge.to, target: edge.from } : { source: edge.from, target: edge.to };
}

export const edgeKey = (e: TopologyEdge) => `${e.from}>${e.to}`;

/** Maps an event consumer name to the service node that consumed it. */
export const consumerNode: Record<string, string> = {
  notification: 'NOTIFICATION',
  analytics: 'ANALYTICS',
  orchestration: 'ORCHESTRATOR',
};

/** Status → token name, shared by both views so the colours are identical. */
export function statusToken(status: string, circuitState?: string): string {
  if (circuitState === 'OPEN' || status === 'DOWN') return '--danger';
  if (circuitState === 'HALF_OPEN' || status === 'DEGRADED') return '--warning';
  if (status === 'HEALTHY') return '--success';
  return '--text-tertiary';
}

/** Particles per second we will draw for a measured rate; above this the edge is shown as saturated. */
export const MAX_VISUAL_RATE = 8;

/** A request to draw one particle along an edge. */
export interface Particle {
  id: number;
  edge: string;
  /** Node the particle arrives at; a failed one pulses there. */
  target: string;
  failed: boolean;
  born: number;
}

let nextId = 1;

/**
 * Produces particles from recorded traffic only:
 *  - gateway edges replay the rate and error share measured in each service's last 15 s window;
 *  - event edges get one particle per consumed event that appeared since the previous poll (needs EVENT_READ).
 * Returns a ref the views read every frame, so React does not re-render per particle.
 */
export function useTraffic(topology: Topology | undefined, canReadEvents: boolean, paused: boolean) {
  const particles = useRef<Particle[]>([]);
  const seen = useRef<Set<string> | null>(null);
  const events = useGet<Page<ConsumedEvent>>(canReadEvents ? '/api/v1/events?size=50' : null, { refetchInterval: 3000 });

  // Event edges: diff the newest consumed events against what was already drawn.
  useEffect(() => {
    const items = events.data?.items;
    if (!items || !topology) return;
    if (seen.current === null) {
      seen.current = new Set(items.map((e) => e.id)); // history is not replayed as live traffic
      return;
    }
    const now = performance.now();
    for (const e of [...items].reverse()) {
      if (seen.current.has(e.id)) continue;
      seen.current.add(e.id);
      const target = consumerNode[e.consumer];
      const edge = topology.edges.find((x) => x.interaction === 'ASYNC' && flow(x).target === target);
      if (edge && !paused) {
        particles.current.push({ id: nextId++, edge: edgeKey(edge), target: flow(edge).target, failed: e.status === 'FAILED' || e.status === 'DEAD_LETTERED', born: now + Math.random() * 600 });
      }
    }
  }, [events.data, topology, paused]);

  // Gateway edges: a steady emitter at the measured rate.
  useEffect(() => {
    if (!topology || paused) return;
    const rates = topology.edges
      .filter((e) => e.interaction !== 'ASYNC')
      .map((e) => {
        const w = topology.nodes.find((n) => n.code === flow(e).target)?.lastWindow;
        const rate = Math.min(MAX_VISUAL_RATE, w?.throughputPerSecond ?? 0);
        const errorShare = w && w.requests > 0 ? w.errors / w.requests : 0;
        return { key: edgeKey(e), target: flow(e).target, rate, errorShare, owed: Math.random() };
      })
      .filter((r) => r.rate > 0);
    if (rates.length === 0) return;
    let last = performance.now();
    const timer = setInterval(() => {
      const now = performance.now();
      const dt = (now - last) / 1000;
      last = now;
      for (const r of rates) {
        r.owed += r.rate * dt;
        while (r.owed >= 1) {
          r.owed -= 1;
          particles.current.push({ id: nextId++, edge: r.key, target: r.target, failed: Math.random() < r.errorShare, born: now });
        }
      }
    }, 100);
    return () => clearInterval(timer);
  }, [topology, paused]);

  return { particles, eventsAvailable: canReadEvents && !events.error };
}

/** One step of a followed transaction, in the order it ran, with the real time it took. */
export interface FollowStep {
  label: string;
  serviceCode: string;
  status: string;
  durationMs: number | null;
  phase: 'forward' | 'compensation';
}

export function followSteps(tx: TransactionDetail): FollowStep[] {
  const ran = tx.steps.filter((s) => s.startedAt);
  const forward: FollowStep[] = ran.map((s: Step) => ({
    label: s.stepType,
    serviceCode: s.serviceCode,
    // A step can only be undone after it succeeded, so its forward run is shown as succeeded.
    status: s.status === 'COMPENSATED' || s.status === 'COMPENSATION_FAILED' ? 'SUCCEEDED' : s.status,
    durationMs: s.durationMs ?? null,
    phase: 'forward',
  }));
  const undone = tx.steps
    .filter((s) => s.compensatedAt || s.status === 'COMPENSATION_FAILED')
    .sort((a, b) => b.sequence - a.sequence); // compensation runs in reverse order
  const compensation: FollowStep[] = undone.map((s) => ({
    label: `Undo ${s.stepType}`,
    serviceCode: s.serviceCode,
    status: s.status === 'COMPENSATION_FAILED' ? 'FAILED' : 'COMPENSATED',
    durationMs: null,
    phase: 'compensation',
  }));
  return [...forward, ...compensation];
}

/** Steps shorter than this are stretched so they stay visible; the panel shows the real duration. */
export const MIN_STEP_MS = 450;

export function useFollow() {
  const [tx, setTx] = useState<TransactionDetail | null>(null);
  const [index, setIndex] = useState(-1);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const steps = useMemo(() => (tx ? followSteps(tx) : []), [tx]);

  useEffect(() => {
    if (index < 0 || index >= steps.length) return;
    const real = steps[index]!.durationMs ?? 0;
    const t = setTimeout(() => setIndex((i) => i + 1), Math.max(MIN_STEP_MS, Math.min(real, 4000)));
    return () => clearTimeout(t);
  }, [index, steps]);

  const start = async (reference: string) => {
    setError(null);
    setLoading(true);
    try {
      const page = await api<Page<{ id: string; reference: string }>>(`/api/v1/transactions?q=${encodeURIComponent(reference.trim())}&size=1`);
      const hit = page.items[0];
      if (!hit) {
        setError(`No transaction matches ${reference.trim()}.`);
        return;
      }
      const detail = await api<TransactionDetail>(`/api/v1/transactions/${hit.id}`);
      setTx(detail);
      setIndex(0);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the transaction.');
    } finally {
      setLoading(false);
    }
  };

  const active = index >= 0 && index < steps.length ? steps[index]! : null;
  return {
    tx, steps, index, active, error, loading, start,
    replay: () => setIndex(0),
    stop: () => {
      setTx(null);
      setIndex(-1);
    },
  };
}

/** True when the browser can create a WebGL context. */
export function webglAvailable(): boolean {
  try {
    const canvas = document.createElement('canvas');
    return !!(canvas.getContext('webgl2') ?? canvas.getContext('webgl'));
  } catch {
    return false;
  }
}

export function readToken(name: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim() || '#888888';
}
