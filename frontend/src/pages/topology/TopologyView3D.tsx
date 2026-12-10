import { useEffect, useMemo, useRef, useState, type ComponentRef, type RefObject } from 'react';
import { Canvas, useFrame, useThree } from '@react-three/fiber';
import { Environment, Lightformer, Line, OrbitControls, RoundedBox } from '@react-three/drei';
import * as THREE from 'three';
import { statusLabel } from '@/components/ui';
import { useTheme } from '@/lib/theme';
import { edgeKey, flow, readToken, statusToken, type TopologyNode } from './model';
import { nodeLabel, type TopologyViewProps } from './TopologyView2D';

const TRAVEL_MS = 1400;
const MAX_PARTICLES = 240;
const KAFKA_Z = -1.25;
const HOME = new THREE.Vector3(0, 5.2, 8.4);

const at = (n: TopologyNode) => new THREE.Vector3(n.layout.x, n.layout.y, n.layout.z);

/** The signature view (docs/06): frosted capsules, tube edges, Kafka as a luminous plane, particles from real traffic. */
export default function TopologyView3D(props: TopologyViewProps) {
  const [theme] = useTheme();
  // The idle drift stops while the pointer or keyboard focus is in the scene, so labels hold still to be clicked.
  const [engaged, setEngaged] = useState(false);
  // Labels are plain DOM buttons over the canvas, positioned every frame from the 3D scene: sharp text, real focus.
  const labels = useRef(new Map<string, HTMLElement>());
  const { topology, selected, onSelect } = props;
  return (
    <div
      className="relative h-full w-full"
      onPointerEnter={() => setEngaged(true)}
      onPointerLeave={() => setEngaged(false)}
      onFocus={() => setEngaged(true)}
      onBlur={() => setEngaged(false)}
    >
      <Canvas
        camera={{ position: HOME.toArray(), fov: 38 }}
        dpr={[1, 2]}
        gl={{ antialias: true, alpha: true }}
        onPointerMissed={() => onSelect(null)}
        aria-label="Service topology, three-dimensional view"
      >
        <Scene key={theme} {...props} engaged={engaged} labels={labels} />
      </Canvas>
      <div className="pointer-events-none absolute inset-0 overflow-hidden">
        <span
          ref={(el) => void (el ? labels.current.set('KAFKA', el) : labels.current.delete('KAFKA'))}
          className="absolute top-0 left-0 text-[10px] font-semibold tracking-wider text-[var(--text-tertiary)] opacity-0"
        >
          KAFKA
        </span>
        {topology.nodes.map((node) => (
          <button
            key={node.code}
            ref={(el) => void (el ? labels.current.set(node.code, el) : labels.current.delete(node.code))}
            type="button"
            aria-label={nodeLabel(node)}
            aria-pressed={selected === node.code}
            onClick={() => onSelect(selected === node.code ? null : node.code)}
            className={
              'pointer-events-auto absolute top-0 left-0 flex flex-col items-center rounded-control px-2 py-0.5 text-center whitespace-nowrap opacity-0 outline-none ' +
              'focus-visible:ring-2 focus-visible:ring-[var(--accent)] ' +
              (selected === node.code ? 'bg-[var(--glass)]' : '')
            }
          >
            <span className="text-[12px] font-medium text-[var(--text-primary)]">{node.name.replace(' Service', '')}</span>
            <span className="text-[10px] text-[var(--text-tertiary)]">
              {statusLabel(node.status)}
              {node.circuitState !== 'CLOSED' ? ` · ${statusLabel(node.circuitState).toLowerCase()}` : ''}
              {node.simulated ? ' · simulated' : ''}
            </span>
          </button>
        ))}
      </div>
    </div>
  );
}

function Scene({
  topology, particles, selected, onSelect, highlight, reduced, engaged, labels,
}: TopologyViewProps & { engaged: boolean; labels: RefObject<Map<string, HTMLElement>> }) {
  // Colours come from the same tokens as the 2D view and the rest of the console; re-read when the theme changes.
  const colors = useMemo(
    () => ({
      success: readToken('--success'), warning: readToken('--warning'), danger: readToken('--danger'),
      neutral: readToken('--text-tertiary'), accent: readToken('--accent'), violet: readToken('--accent-violet'),
      edge: readToken('--text-tertiary'),
      shell: document.documentElement.dataset.theme === 'light' ? '#ffffff' : '#363c4a',
    }),
    [],
  );
  const nodes = useMemo(() => new Map(topology.nodes.map((n) => [n.code, n])), [topology.nodes]);
  const curves = useMemo(
    () =>
      topology.edges.map((e) => {
        const { source, target } = flow(e);
        const a = at(nodes.get(source)!);
        const b = at(nodes.get(target)!);
        const async = e.interaction === 'ASYNC';
        const mid = async ? new THREE.Vector3((a.x + b.x) / 2, 0.05, KAFKA_Z) : a.clone().lerp(b, 0.5).add(new THREE.Vector3(0, 0.35, 0));
        const curve = new THREE.CatmullRomCurve3([a, mid, b]);
        const w = nodes.get(target)?.lastWindow;
        return { key: edgeKey(e), curve, async, target, active: (w?.requests ?? 0) > 0 };
      }),
    [topology.edges, nodes],
  );
  const pulses = useRef(new Map<string, number>());

  return (
    <>
      <ambientLight intensity={0.35} />
      <directionalLight position={[2, 6, 4]} intensity={1.4} />
      <pointLight position={[-6, 2, 2]} intensity={14} color="#6f9cff" />
      <pointLight position={[0, 2, -6]} intensity={8} color={colors.violet} />
      {/* Local lightformers instead of a downloaded HDR: no network request, reflections for the glass. */}
      <Environment resolution={128}>
        <Lightformer intensity={2} position={[0, 4, 4]} scale={[8, 2, 1]} />
        <Lightformer intensity={0.8} color="#6f9cff" position={[-5, 1, 0]} rotation-y={Math.PI / 2} scale={[6, 2, 1]} />
        <Lightformer intensity={0.6} color="#9887ef" position={[0, 1, -6]} scale={[8, 2, 1]} />
      </Environment>

      <mesh position={[0, -0.04, KAFKA_Z]} rotation-x={-Math.PI / 2}>
        <planeGeometry args={[6.6, 0.7]} />
        <meshBasicMaterial color={colors.accent} transparent opacity={0.16} depthWrite={false} blending={THREE.AdditiveBlending} />
      </mesh>

      {curves.map((c) => {
        const lit = highlight !== null && c.target === highlight;
        const opacity = lit ? 1 : reduced && c.active ? 0.9 : 0.6;
        return c.async ? (
          <Line key={c.key} points={c.curve.getPoints(48)} color={lit ? colors.accent : colors.edge} lineWidth={lit ? 2.5 : 1.5} dashed dashSize={0.12} gapSize={0.1} transparent opacity={opacity} />
        ) : (
          <mesh key={c.key}>
            <tubeGeometry args={[c.curve, 48, lit ? 0.026 : reduced && c.active ? 0.022 : 0.014, 8, false]} />
            <meshBasicMaterial color={lit ? colors.accent : colors.edge} transparent opacity={opacity} />
          </mesh>
        );
      })}

      {topology.nodes.map((n) => (
        <Node
          key={n.code}
          node={n}
          colors={colors}
          selected={selected === n.code}
          highlighted={highlight === n.code}
          pulses={pulses}
          onSelect={() => onSelect(selected === n.code ? null : n.code)}
        />
      ))}

      {!reduced && <Particles curves={curves} particles={particles} pulses={pulses} colors={colors} />}
      <LabelProjector topology={topology} labels={labels} />
      <CameraRig selected={selected ? nodes.get(selected) ?? null : null} reduced={reduced} drift={!engaged} />
    </>
  );
}

function Node({
  node, colors, selected, highlighted, pulses, onSelect,
}: {
  node: TopologyNode;
  colors: Record<string, string>;
  selected: boolean;
  highlighted: boolean;
  pulses: RefObject<Map<string, number>>;
  onSelect: () => void;
}) {
  const ring = useRef<THREE.MeshBasicMaterial>(null);
  const engine = node.code === 'ORCHESTRATOR';
  const token = statusToken(node.status, node.circuitState).replace('--', '');
  const base = new THREE.Color(token === 'text-tertiary' ? colors.neutral : colors[token]);
  const danger = new THREE.Color(colors.danger);

  useFrame(() => {
    if (!ring.current) return;
    const since = performance.now() - (pulses.current?.get(node.code) ?? -1e9);
    const k = since < 700 ? 1 - since / 700 : 0;
    ring.current.color.copy(base).lerp(danger, k);
    ring.current.opacity = 0.85 + 0.15 * k;
  });

  const size: [number, number, number] = engine ? [1.7, 0.5, 0.8] : [1.25, 0.4, 0.6];
  return (
    <group position={at(node)}>
      <RoundedBox
        args={size}
        radius={0.19}
        smoothness={6}
        onClick={(e) => {
          e.stopPropagation();
          onSelect();
        }}
        onPointerOver={() => (document.body.style.cursor = 'pointer')}
        onPointerOut={() => (document.body.style.cursor = '')}
      >
        {/* Frosted, clear-coated shell. A transmission material showed only the empty, transparent canvas behind it and rendered black. */}
        <meshPhysicalMaterial color={colors.shell} roughness={0.38} metalness={0.05} clearcoat={1} clearcoatRoughness={0.25} sheen={0.15} sheenColor={colors.accent} />
      </RoundedBox>
      {/* Health ring under the capsule: its hue is the service status, coral for a moment after a failed call. */}
      <mesh rotation-x={-Math.PI / 2} position={[0, -size[1] / 2 - 0.02, 0]}>
        <ringGeometry args={[size[0] * 0.44, size[0] * 0.44 + (selected || highlighted ? 0.06 : 0.035), 64]} />
        <meshBasicMaterial ref={ring} transparent opacity={0.85} />
      </mesh>
      {(selected || highlighted) && (
        <mesh rotation-x={-Math.PI / 2} position={[0, -size[1] / 2 - 0.03, 0]}>
          <ringGeometry args={[size[0] * 0.54, size[0] * 0.54 + 0.02, 64]} />
          <meshBasicMaterial color={colors.accent} transparent opacity={0.9} />
        </mesh>
      )}
    </group>
  );
}

function Particles({
  curves, particles, pulses, colors,
}: {
  curves: { key: string; curve: THREE.CatmullRomCurve3; target: string }[];
  particles: TopologyViewProps['particles'];
  pulses: RefObject<Map<string, number>>;
  colors: Record<string, string>;
}) {
  const mesh = useRef<THREE.InstancedMesh>(null);
  const byKey = useMemo(() => new Map(curves.map((c) => [c.key, c])), [curves]);
  const tmp = useMemo(() => new THREE.Object3D(), []);
  const ok = useMemo(() => new THREE.Color(colors.accent), [colors.accent]);
  const bad = useMemo(() => new THREE.Color(colors.danger), [colors.danger]);

  useFrame(() => {
    const m = mesh.current;
    const list = particles.current;
    if (!m || !list) return;
    const now = performance.now();
    let i = 0;
    const keep = [];
    for (const p of list) {
      const c = byKey.get(p.edge);
      const t = (now - p.born) / TRAVEL_MS;
      if (!c || t >= 1) {
        if (c && p.failed) pulses.current?.set(p.target, now);
        continue;
      }
      keep.push(p);
      if (t < 0 || i >= MAX_PARTICLES) continue;
      tmp.position.copy(c.curve.getPointAt(t < 0.5 ? 2 * t * t : 1 - (-2 * t + 2) ** 2 / 2));
      tmp.scale.setScalar(1);
      tmp.updateMatrix();
      m.setMatrixAt(i, tmp.matrix);
      m.setColorAt(i, p.failed ? bad : ok);
      i++;
    }
    list.splice(0, list.length, ...keep);
    m.count = i;
    m.instanceMatrix.needsUpdate = true;
    if (m.instanceColor) m.instanceColor.needsUpdate = true;
  });

  return (
    <instancedMesh ref={mesh} args={[undefined, undefined, MAX_PARTICLES]} frustumCulled={false}>
      <sphereGeometry args={[0.045, 12, 12]} />
      <meshBasicMaterial toneMapped={false} />
    </instancedMesh>
  );
}

/** Orbit within a clamped elevation; ease towards a selected node over about 0.8 s; slow idle drift unless motion is reduced. */
function CameraRig({ selected, reduced, drift }: { selected: TopologyNode | null; reduced: boolean; drift: boolean }) {
  const controls = useRef<ComponentRef<typeof OrbitControls>>(null);
  const { camera } = useThree();
  const goal = useRef<{ target: THREE.Vector3; position: THREE.Vector3; until: number } | null>(null);

  useEffect(() => {
    const target = selected ? at(selected) : new THREE.Vector3(0, 0, 0);
    // Ease in, but keep the neighbours in view: the inspector covers the right of the stage.
    const position = selected ? target.clone().add(new THREE.Vector3(1.6, 4.4, 6.4)) : HOME.clone();
    goal.current = { target, position, until: performance.now() + (reduced ? 0 : 850) };
  }, [selected, reduced]);

  useFrame((_, delta) => {
    const g = goal.current;
    const c = controls.current;
    if (!g || !c) return;
    if (reduced || performance.now() >= g.until) {
      c.target.copy(g.target);
      camera.position.copy(g.position);
      goal.current = null;
    } else {
      const k = 1 - Math.exp(-delta * 6);
      c.target.lerp(g.target, k);
      camera.position.lerp(g.position, k);
    }
    c.update();
  });

  return (
    <OrbitControls
      ref={controls}
      enablePan={false}
      enableDamping
      minPolarAngle={0.45}
      maxPolarAngle={1.25}
      minDistance={4}
      maxDistance={14}
      autoRotate={drift && !reduced && !selected}
      autoRotateSpeed={0.25}
    />
  );
}

/** Moves the DOM labels to their nodes' screen positions every frame, without React re-rendering. */
function LabelProjector({ topology, labels }: { topology: TopologyViewProps['topology']; labels: RefObject<Map<string, HTMLElement>> }) {
  const { camera, size } = useThree();
  const anchors = useMemo(() => {
    const list = topology.nodes.map((n) => {
      const lift = n.code === 'ORCHESTRATOR' ? 0.62 : 0.55;
      return { code: n.code, at: at(n).add(new THREE.Vector3(0, lift, 0)) };
    });
    list.push({ code: 'KAFKA', at: new THREE.Vector3(3.55, 0, KAFKA_Z) });
    return list;
  }, [topology.nodes]);
  const v = useMemo(() => new THREE.Vector3(), []);
  useFrame(() => {
    for (const a of anchors) {
      const el = labels.current?.get(a.code);
      if (!el) continue;
      v.copy(a.at).project(camera);
      const x = ((v.x + 1) / 2) * size.width;
      const y = ((1 - v.y) / 2) * size.height;
      el.style.transform = `translate(${x}px, ${y}px) translate(-50%, -100%)`;
      el.style.opacity = v.z < 1 ? '1' : '0';
    }
  });
  return null;
}
