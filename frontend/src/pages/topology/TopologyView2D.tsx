import { useEffect, useMemo, useRef, type KeyboardEvent, type RefObject } from 'react';
import { statusLabel } from '@/components/ui';
import { formatNumber } from '@/lib/format';
import { edgeKey, flow, statusToken, type Particle, type Topology, type TopologyNode } from './model';

export interface TopologyViewProps {
  topology: Topology;
  particles: RefObject<Particle[]>;
  selected: string | null;
  onSelect: (code: string | null) => void;
  /** Node the followed transaction is on right now. */
  highlight: string | null;
  reduced: boolean;
}

const W = 960;
const H = 560;
const NODE_W = 168;
const NODE_H = 56;
const TRAVEL_MS = 1400;
/** The Kafka band sits between the engine and the asynchronous consumers, as in the 3D scene. */
const KAFKA_Z = -1.25;

/** Top-down projection of the shared layout: x across, z towards the viewer (front row at the bottom). */
const project = (x: number, z: number) => ({ x: W / 2 + x * 128, y: H / 2 - 12 + (z + 0.1) * 88 });

export function nodeLabel(n: TopologyNode): string {
  const parts = [n.name, statusLabel(n.status)];
  if (n.circuitState !== 'CLOSED') parts.push(`circuit ${statusLabel(n.circuitState).toLowerCase()}`);
  if (n.lastWindow) parts.push(`${formatNumber(n.lastWindow.requests)} calls in the last window`);
  parts.push(n.simulated ? 'simulated' : 'STRATUM component');
  return parts.join(', ');
}

/** SVG rendering of the topology: same graph, colours and interactions as the 3D scene, fully keyboard operable. */
export function TopologyView2D({ topology, particles, selected, onSelect, highlight, reduced }: TopologyViewProps) {
  const pathRefs = useRef(new Map<string, SVGPathElement>());
  const layer = useRef<SVGGElement>(null);
  const nodeRefs = useRef(new Map<string, SVGGElement>());

  const pos = useMemo(() => new Map(topology.nodes.map((n) => [n.code, project(n.layout.x, n.layout.z)])), [topology.nodes]);
  const edges = useMemo(
    () =>
      topology.edges.map((e) => {
        const { source, target } = flow(e);
        const a = pos.get(source)!;
        const b = pos.get(target)!;
        const async = e.interaction === 'ASYNC';
        // Async edges bend through the Kafka band; sync edges are a gentle curve.
        const kafkaY = project(0, KAFKA_Z).y;
        const d = async
          ? `M ${a.x} ${a.y} C ${a.x} ${kafkaY}, ${b.x} ${kafkaY}, ${b.x} ${b.y}`
          : `M ${a.x} ${a.y} Q ${(a.x + b.x) / 2} ${(a.y + b.y) / 2 - 10}, ${b.x} ${b.y}`;
        const w = topology.nodes.find((n) => n.code === target)?.lastWindow;
        return { key: edgeKey(e), d, async, source, target, active: (w?.requests ?? 0) > 0 };
      }),
    [topology, pos],
  );

  // Particles: drawn imperatively in one animation loop, so React renders only when the topology changes.
  useEffect(() => {
    if (reduced) return;
    const g = layer.current;
    if (!g) return;
    const live = new Map<number, SVGCircleElement>();
    let frame = 0;
    const tick = () => {
      const now = performance.now();
      const list = particles.current ?? [];
      const keep: Particle[] = [];
      for (const p of list) {
        const path = pathRefs.current.get(p.edge);
        const t = (now - p.born) / TRAVEL_MS;
        if (!path || t >= 1) {
          live.get(p.id)?.remove();
          live.delete(p.id);
          if (path && t >= 1 && p.failed) pulse(nodeRefs.current.get(p.target));
          continue;
        }
        keep.push(p);
        if (t < 0) continue;
        let dot = live.get(p.id);
        if (!dot) {
          dot = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
          dot.setAttribute('r', '3.5');
          dot.setAttribute('class', 'particle');
          dot.setAttribute('fill', `var(${p.failed ? '--danger' : '--accent'})`);
          g.appendChild(dot);
          live.set(p.id, dot);
        }
        const pt = path.getPointAtLength(ease(t) * path.getTotalLength());
        dot.setAttribute('cx', String(pt.x));
        dot.setAttribute('cy', String(pt.y));
      }
      if (particles.current) particles.current.splice(0, particles.current.length, ...keep);
      frame = requestAnimationFrame(tick);
    };
    frame = requestAnimationFrame(tick);
    return () => {
      cancelAnimationFrame(frame);
      live.forEach((c) => c.remove());
    };
  }, [particles, reduced]);

  const onKey = (e: KeyboardEvent, code: string) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      onSelect(code === selected ? null : code);
    } else if (e.key === 'Escape') {
      onSelect(null);
    }
  };

  const kafka = project(0, KAFKA_Z);
  const highlightEdge = highlight ? edges.find((e) => e.target === highlight) : undefined;

  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      className="h-full w-full select-none"
      role="group"
      aria-label="Service topology, two-dimensional view"
      onClick={(e) => e.target === e.currentTarget && onSelect(null)}
    >
      {/* Kafka is a transport, drawn as a band rather than a node. */}
      <g aria-hidden>
        <rect x={kafka.x - 330} y={kafka.y - 16} width={660} height={32} rx={16} fill="var(--accent)" opacity={0.07} />
        <text x={kafka.x + 318} y={kafka.y + 4} textAnchor="end" className="fill-[var(--text-tertiary)] text-[11px] font-semibold tracking-wide">
          KAFKA
        </text>
      </g>

      <g aria-hidden fill="none">
        {edges.map((e) => {
          const lit = highlightEdge?.key === e.key;
          return (
            <path
              key={e.key}
              ref={(el) => {
                if (el) pathRefs.current.set(e.key, el);
                else pathRefs.current.delete(e.key);
              }}
              d={e.d}
              stroke={lit ? 'var(--accent)' : 'var(--text-tertiary)'}
              strokeWidth={lit ? 2.5 : reduced && e.active ? 2 : 1.25}
              strokeOpacity={lit ? 1 : reduced && e.active ? 0.9 : 0.6}
              strokeDasharray={e.async ? '5 5' : undefined}
              strokeLinecap="round"
            />
          );
        })}
      </g>
      <g ref={layer} aria-hidden />

      {topology.nodes.map((n) => {
        const p = pos.get(n.code)!;
        const isSel = selected === n.code;
        const isHi = highlight === n.code;
        const w = n.code === 'ORCHESTRATOR' ? NODE_W + 24 : NODE_W;
        return (
          <g
            key={n.code}
            ref={(el) => {
              if (el) nodeRefs.current.set(n.code, el);
            }}
            transform={`translate(${p.x - w / 2} ${p.y - NODE_H / 2})`}
            role="button"
            tabIndex={0}
            aria-pressed={isSel}
            aria-label={nodeLabel(n)}
            onClick={() => onSelect(isSel ? null : n.code)}
            onKeyDown={(e) => onKey(e, n.code)}
            className="group cursor-pointer outline-none"
          >
            <rect
              width={w}
              height={NODE_H}
              rx={NODE_H / 2}
              fill="var(--surface)"
              stroke={isSel || isHi ? 'var(--accent)' : 'var(--border-strong)'}
              strokeWidth={isSel || isHi ? 2 : 1}
              className="transition-[stroke] group-focus-visible:stroke-[var(--accent)] group-focus-visible:[stroke-width:3]"
            />
            <circle cx={24} cy={NODE_H / 2} r={9} fill="none" stroke={`var(${statusToken(n.status, n.circuitState)})`} strokeWidth={2.5} />
            <circle cx={24} cy={NODE_H / 2} r={9} fill="none" stroke="var(--danger)" strokeWidth={2.5} opacity={0} className="pulse-ring" />
            <circle cx={24} cy={NODE_H / 2} r={3.5} fill={`var(${statusToken(n.status, n.circuitState)})`} />
            <text x={42} y={24} className="fill-[var(--text-primary)] text-[13px] font-medium">
              {n.name.replace(' Service', '')}
            </text>
            <text x={42} y={41} className="fill-[var(--text-tertiary)] text-[11px]">
              {statusLabel(n.status)}
              {n.circuitState !== 'CLOSED' ? ` · ${statusLabel(n.circuitState).toLowerCase()}` : ''}
              {n.simulated ? ' · simulated' : ''}
            </text>
          </g>
        );
      })}
    </svg>
  );
}

const ease = (t: number) => (t < 0.5 ? 2 * t * t : 1 - (-2 * t + 2) ** 2 / 2);

/** Brief coral ring at a node that received a failed call. */
function pulse(node: SVGGElement | undefined) {
  const ring = node?.querySelector<SVGCircleElement>('.pulse-ring');
  ring?.animate([{ opacity: 0.9, r: '9px' }, { opacity: 0, r: '22px' }], { duration: 700, easing: 'ease-out' });
}
