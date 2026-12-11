import { useMemo, useRef, type RefObject } from 'react';
import { Canvas, useFrame, useThree } from '@react-three/fiber';
import { Environment, Lightformer, RoundedBox } from '@react-three/drei';
import * as THREE from 'three';
import { ease, PAYMENT_INDEX, SERVICES, span } from './story';

const ACCENT = new THREE.Color('#4d8dff');
const SUCCESS = new THREE.Color('#3bb287');
const DANGER = new THREE.Color('#e5766a');
const WARNING = new THREE.Color('#e2a64b');
const IDLE = new THREE.Color('#2a3140');
const PARTICLES = 90;
const PLANE_Y = -1.35;
const GAP = 1.6;
const LINE_SCALE = 0.82;

export interface LandingSceneProps {
  /** Story position from the page: chapter i spans [i, i + 1]. Read every frame, never re-rendered. */
  story: RefObject<number>;
  /** DOM labels keyed by service name (and "Kafka"), positioned from the scene every frame. */
  labels: RefObject<Map<string, HTMLElement>>;
  /** The hero's free band (below its buttons, above its footer line) as fractions of the viewport height. */
  stage: RefObject<{ top: number; bottom: number }>;
  reduced: boolean;
}

/** One scene for the whole page: the order Saga as five glass strata that the scroll arranges, runs, breaks and repairs. */
export default function LandingScene(props: LandingSceneProps) {
  return (
    <Canvas
      camera={{ position: [0, 1.2, 8.5], fov: 34 }}
      dpr={[1, 1.75]}
      gl={{ antialias: true, alpha: true, powerPreference: 'high-performance' }}
      aria-hidden="true"
    >
      <Scene {...props} />
    </Canvas>
  );
}

/** Camera poses at the middle of each chapter; the rig blends between neighbours as the story moves. */
type Vec = [number, number, number];
const POSES: { at: number; pos: Vec; look: Vec }[] = [
  { at: 0.5, pos: [0, 2.6, 12.4], look: [0, 2.75, 0] }, // replaced at run time by introPose

  { at: 1.5, pos: [-2.4, 3.7, 13.6], look: [-2.4, 0.1, 0] },
  { at: 2.5, pos: [-2.9, 2.5, 12.4], look: [-3, 0.1, 0] },
  { at: 3.5, pos: [-2.5, 5.4, 12.8], look: [-2.5, -0.5, 0] },
  { at: 4.5, pos: [-3.2, 1.6, 14], look: [-6, -1.7, 0] },
];

/** Half the width of the five-service line (outer centre plus half a block), with a margin, in world units. */
const LINE_HALF_WIDTH = 2 * GAP + 0.7 * LINE_SCALE + 0.45;
const tmpOffset = new THREE.Vector3();
const tmpLook = new THREE.Vector3();
const tmpPos = new THREE.Vector3();
/** Wide screens: where the five-service line sits, in screen units (-1 left edge, 1 right edge), clear of the copy on the left. */
const WIDE_CENTRE = 0.44;
const WIDE_HALF = 0.5;

/** The intro stack: half its height, and how far its corners reach towards or away from the camera (twist included). */
const STACK_HALF_HEIGHT = 2 * 0.46 + 0.17;
const STACK_HALF_DEPTH = 1.5;
const introPos = new THREE.Vector3();
const introLook = new THREE.Vector3();

/**
 * The intro pose: the camera looks straight ahead and backs off until the whole stack fits in the hero's free band
 * (between the buttons and the footer line) and across the screen, so no text ever sits on the strata.
 */
function introPose(band: { top: number; bottom: number }, aspect: number, fov: number) {
  const t = Math.tan(THREE.MathUtils.degToRad(fov / 2));
  // Screen units, 1 at the top edge and -1 at the bottom. Very short screens get a minimum band rather than none.
  const bottom = 1 - 2 * Math.min(0.97, band.bottom);
  const top = Math.max(bottom + 0.25, 1 - 2 * band.top);
  const centre = (top + bottom) / 2;
  let d = 8;
  for (; d < 80; d += 0.25) {
    const cy = -centre * d * t;
    const high = (STACK_HALF_HEIGHT - cy) / ((d + STACK_HALF_DEPTH) * t);
    const low = (-STACK_HALF_HEIGHT - cy) / ((d - STACK_HALF_DEPTH) * t);
    const wide = STACK_HALF_WIDTH / ((d - STACK_HALF_DEPTH) * t * aspect);
    if (high <= top && low >= bottom && wide <= 0.9) break;
  }
  const cy = -centre * d * t;
  introPos.set(0, cy, d);
  introLook.set(0, cy, 0);
}

function pose(s: number, pos: THREE.Vector3, look: THREE.Vector3, width: number, height: number, fov: number, band: { top: number; bottom: number }) {
  introPose(band, width / Math.max(1, height), fov);
  blend(s, pos, look);
  // Narrow screens: the copy sits above the scene instead of beside it, so centre the scene and lower it.
  if (width < 1280 && s > 0.8) {
    const shift = look.x;
    look.x -= shift;
    pos.x -= shift;
    look.y += width < 640 ? 3 : 2.2;
    pos.z += 3;
    // Pull the camera back until all five services fit across the screen, however narrow it is.
    const halfH = Math.tan(THREE.MathUtils.degToRad(fov / 2));
    const fit = LINE_HALF_WIDTH / (halfH * (width / Math.max(1, height)));
    tmpOffset.subVectors(pos, look);
    const d = tmpOffset.length();
    if (d < fit) pos.copy(look).addScaledVector(tmpOffset, fit / d);
  } else if (width >= 1280) {
    // Wide screens: the copy holds the left of the screen, so frame the scene in the right half whatever the
    // aspect ratio. The line of services (chapters 01 to 03) and the closing stack (04) each get their own frame;
    // the intro keeps its hand-placed pose.
    const halfW = Math.tan(THREE.MathUtils.degToRad(fov / 2)) * (width / Math.max(1, height));
    const line = ease(span(s, 0.55, 1.2)) * (1 - ease(span(s, 3.95, 4.55)));
    frameRight(pos, look, halfW, LINE_HALF_WIDTH, WIDE_CENTRE, WIDE_HALF, line);
    frameRight(pos, look, halfW, STACK_HALF_WIDTH, STACK_CENTRE, STACK_HALF, ease(span(s, 3.95, 4.55)));
  }
}

/** The closing stack: half its width (the widest layer, turned), and where it sits on screen (-1 to 1). */
const STACK_HALF_WIDTH = 1.75;
const STACK_CENTRE = 0.62;
const STACK_HALF = 0.3;

/**
 * Moves the camera, by weight w, so a scene element centred on x = 0 and halfWidth wide fills [centre - half, centre + half]
 * of the screen width. The camera keeps its height and angle; it only moves sideways and, if needed, back.
 */
function frameRight(pos: THREE.Vector3, look: THREE.Vector3, halfW: number, halfWidth: number, centre: number, half: number, w: number) {
  if (w <= 0) return;
  tmpOffset.subVectors(pos, look);
  tmpOffset.x = 0;
  tmpOffset.setLength(Math.max(tmpOffset.length(), halfWidth / (half * halfW)));
  tmpLook.set(-centre * tmpOffset.length() * halfW, look.y, look.z);
  tmpPos.copy(tmpLook).add(tmpOffset);
  look.lerp(tmpLook, w);
  pos.lerp(tmpPos, w);
}

function blend(s: number, pos: THREE.Vector3, look: THREE.Vector3) {
  const first = POSES[0]!;
  const last = POSES[POSES.length - 1]!;
  if (s <= first.at) return void (pos.copy(introPos), look.copy(introLook));
  if (s >= last.at) return void (pos.set(...last.pos), look.set(...last.look));
  const i = POSES.findIndex((p) => p.at > s) - 1;
  const a = POSES[i]!;
  const b = POSES[i + 1]!;
  const k = ease((s - a.at) / (b.at - a.at));
  // The first pose is fitted to the screen (introPose); the others are hand-placed.
  if (i === 0) {
    pos.copy(introPos);
    look.copy(introLook);
  } else {
    pos.set(...a.pos);
    look.set(...a.look);
  }
  pos.lerp(new THREE.Vector3(...b.pos), k);
  look.lerp(new THREE.Vector3(...b.look), k);
}

function Scene({ story, labels, stage, reduced }: LandingSceneProps) {
  const { camera, size } = useThree();
  const smooth = useRef(story.current ?? 0);
  const strata = useRef<(THREE.Group | null)[]>([]);
  const rings = useRef<(THREE.MeshBasicMaterial | null)[]>([]);
  const packet = useRef<THREE.Group>(null);
  const packetCore = useRef<THREE.MeshBasicMaterial>(null);
  const packetLight = useRef<THREE.PointLight>(null);
  const plane = useRef<THREE.MeshBasicMaterial>(null);
  const planeEdge = useRef<THREE.MeshBasicMaterial>(null);
  const motes = useRef<THREE.InstancedMesh>(null);
  const root = useRef<THREE.Group>(null);

  const tmp = useMemo(() => ({ pos: new THREE.Vector3(), look: new THREE.Vector3(), v: new THREE.Vector3(), o: new THREE.Object3D(), c: new THREE.Color() }), []);
  const seeds = useMemo(() => Array.from({ length: PARTICLES }, (_, i) => ({ node: i % SERVICES.length, phase: (i * 0.6180339) % 1, jitter: ((i * 7919) % 100) / 100 - 0.5 })), []);
  const look = useRef(new THREE.Vector3());
  const glow = useMemo(() => {
    // A soft band texture drawn once: no image to download.
    const canvas = document.createElement('canvas');
    canvas.width = 256;
    canvas.height = 64;
    const ctx = canvas.getContext('2d');
    if (ctx) {
      const v = ctx.createLinearGradient(0, 0, 0, 64);
      v.addColorStop(0, 'rgba(255,255,255,0)');
      v.addColorStop(0.5, 'rgba(255,255,255,1)');
      v.addColorStop(1, 'rgba(255,255,255,0)');
      ctx.fillStyle = v;
      ctx.fillRect(0, 0, 256, 64);
      ctx.globalCompositeOperation = 'destination-in';
      const h = ctx.createLinearGradient(0, 0, 256, 0);
      h.addColorStop(0, 'rgba(255,255,255,0)');
      h.addColorStop(0.18, 'rgba(255,255,255,1)');
      h.addColorStop(0.82, 'rgba(255,255,255,1)');
      h.addColorStop(1, 'rgba(255,255,255,0)');
      ctx.fillStyle = h;
      ctx.fillRect(0, 0, 256, 64);
    }
    return new THREE.CanvasTexture(canvas);
  }, []);

  useFrame((state, delta) => {
    const target = story.current ?? 0;
    // Damped scroll: the scene glides to where the reader is, like inertia, without a scroll library.
    smooth.current = reduced ? target : THREE.MathUtils.damp(smooth.current, target, 4.2, delta);
    const s = smooth.current;
    const time = state.clock.elapsedTime;

    const line = ease(span(s, 0.55, 1.2)) * (1 - ease(span(s, 3.95, 4.55)));
    const rise = ease(span(s, 2.9, 3.4)) * (1 - ease(span(s, 3.95, 4.4)));
    const flowT = span(s, 1.05, 1.9);
    const failT = span(s, 2.0, 2.95);

    // Arrange the strata: stacked layers (intro, measured) ⇄ a line of five services (the story chapters).
    SERVICES.forEach((_, i) => {
      const g = strata.current[i];
      if (!g) return;
      const stackY = (2 - i) * 0.46;
      const lineX = (i - 2) * GAP;
      const twist = reduced ? 0 : Math.sin(time * 0.35 + i * 0.7) * 0.18 * (1 - line);
      g.position.set(THREE.MathUtils.lerp(0, lineX, line), THREE.MathUtils.lerp(stackY, 0.35 * rise, line), 0);
      g.rotation.set(0, (1 - line) * (0.55 + i * 0.09) + twist, 0);
      const k = THREE.MathUtils.lerp(1, LINE_SCALE, line);
      g.scale.set(THREE.MathUtils.lerp(2.1, 1, line) * k, k, THREE.MathUtils.lerp(1.9, 1, line) * k);
    });

    // The packet: one order walking the Saga, then (chapter 02) failing at payment and unwinding backwards.
    let px = -2 * GAP;
    let packetOn = 0;
    let packetColor = ACCENT;
    if (s >= 1 && s < 2) {
      px = THREE.MathUtils.lerp(-2, 2, ease(flowT)) * GAP;
      packetOn = Math.min(1, span(s, 1.0, 1.12) * (1 - span(s, 1.9, 2.0)));
    } else if (s >= 2 && s < 3) {
      const toPay = ease(span(failT, 0, 0.35));
      const back = ease(span(failT, 0.5, 0.92));
      px = THREE.MathUtils.lerp(-2, PAYMENT_INDEX - 2, toPay) * GAP;
      if (failT > 0.5) px = THREE.MathUtils.lerp(PAYMENT_INDEX - 2, -2, back) * GAP;
      packetOn = Math.min(1, span(s, 2.0, 2.08) * (1 - span(s, 2.92, 3.0)));
      packetColor = failT < 0.35 ? ACCENT : failT < 0.5 ? DANGER : WARNING;
    }
    if (packet.current) {
      const bob = reduced ? 0 : Math.sin(time * 3) * 0.03;
      packet.current.position.set(px, 0.55 + bob, 0);
      packet.current.scale.setScalar(Math.max(0.001, packetOn));
    }
    packetCore.current?.color.copy(packetColor);
    if (packetLight.current) {
      packetLight.current.intensity = 9 * packetOn;
      packetLight.current.color.copy(packetColor);
    }

    // Status rings: lit as the order passes, coral where it fails, amber where the undo has run.
    SERVICES.forEach((_, i) => {
      const m = rings.current[i];
      if (!m) return;
      const nodeX = (i - 2) * GAP;
      let c = IDLE;
      if (s >= 1 && s < 2 && flowT > 0 && px >= nodeX - 0.05) c = SUCCESS;
      if (s >= 2 && s < 3) {
        if (i < PAYMENT_INDEX && failT < 0.5) c = SUCCESS;
        if (i === PAYMENT_INDEX && failT >= 0.33) c = DANGER;
        if (i < PAYMENT_INDEX && failT >= 0.5 && px <= nodeX + 0.05) c = WARNING;
      }
      if (s >= 3) c = ACCENT;
      tmp.c.copy(c);
      m.color.lerp(tmp.c, reduced ? 1 : 1 - Math.exp(-delta * 8));
      m.opacity = 0.35 + 0.65 * line;
    });

    // Chapter 03: every state change goes through the outbox to Kafka. Motes fall from the services into the log.
    if (plane.current) plane.current.opacity = 0.55 * rise;
    if (planeEdge.current) planeEdge.current.opacity = 0.9 * rise;
    const m = motes.current;
    if (m) {
      seeds.forEach((seed, i) => {
        const t = reduced ? seed.phase : (time * 0.45 + seed.phase) % 1;
        const x = (seed.node - 2) * GAP + seed.jitter * 0.4;
        const top = 0.35 * rise - 0.25;
        tmp.o.position.set(x, THREE.MathUtils.lerp(top, PLANE_Y + 0.02, t), seed.jitter * 0.4);
        tmp.o.scale.setScalar(rise * (1 - t * 0.6) + 0.0001);
        tmp.o.updateMatrix();
        m.setMatrixAt(i, tmp.o.matrix);
      });
      m.instanceMatrix.needsUpdate = true;
    }

    if (root.current && !reduced) root.current.rotation.y = Math.sin(time * 0.12) * 0.04;

    pose(s, tmp.pos, tmp.look, size.width, size.height, (camera as THREE.PerspectiveCamera).fov, stage.current ?? { top: 0.7, bottom: 0.9 });
    if (reduced) {
      camera.position.copy(tmp.pos);
      look.current.copy(tmp.look);
    } else {
      camera.position.lerp(tmp.pos, 1 - Math.exp(-delta * 3));
      look.current.lerp(tmp.look, 1 - Math.exp(-delta * 3));
    }
    camera.lookAt(look.current);
    // When the camera pulls back on narrow screens, push the fog back with it so the strata stay crisp.
    const fog = state.scene.fog;
    if (fog instanceof THREE.Fog) {
      const extra = Math.max(0, camera.position.distanceTo(look.current) - 13.5);
      fog.near = 12 + extra;
      fog.far = 26 + extra;
    }

    // DOM labels: service names in the story chapters, "Kafka" under the log in chapter 03.
    // Service labels sit above the packet's path (it rides at y 0.55), so the moving order never covers a name.
    const labelOn = line * (1 - span(s, 3.8, 4.0)) * (size.width < 640 ? 0 : 1);
    SERVICES.forEach((name, i) => {
      const el = labels.current?.get(name);
      const g = strata.current[i];
      if (!el || !g) return;
      tmp.v.copy(g.position).add(new THREE.Vector3(0, 0.85, 0)).project(camera);
      el.style.transform = `translate(${((tmp.v.x + 1) / 2) * size.width}px, ${((1 - tmp.v.y) / 2) * size.height}px) translate(-50%, -150%)`;
      el.style.opacity = String(labelOn);
    });
    const kafka = labels.current?.get('Kafka');
    if (kafka) {
      tmp.v.set(0, PLANE_Y, 1.05).project(camera);
      kafka.style.transform = `translate(${((tmp.v.x + 1) / 2) * size.width}px, ${((1 - tmp.v.y) / 2) * size.height}px) translate(-50%, 60%)`;
      kafka.style.opacity = String(rise);
    }
  });

  return (
    <>
      <fog attach="fog" args={['#000000', 12, 26]} />
      <ambientLight intensity={0.25} />
      <directionalLight position={[3, 6, 5]} intensity={1.6} />
      <pointLight position={[-7, 2, 3]} intensity={9} color="#4d8dff" />
      <pointLight position={[6, -1, -4]} intensity={8} color="#8e80f5" />
      {/* Local lightformers instead of a downloaded HDR: no network request, soft studio reflections. */}
      <Environment resolution={128}>
        <Lightformer intensity={2.2} position={[0, 5, 3]} scale={[10, 2, 1]} />
        <Lightformer intensity={1.1} color="#6f9cff" position={[-6, 1, 0]} rotation-y={Math.PI / 2} scale={[8, 3, 1]} />
        <Lightformer intensity={0.9} color="#9887ef" position={[6, 1, -2]} rotation-y={-Math.PI / 2} scale={[8, 3, 1]} />
      </Environment>

      <group ref={root}>
        {SERVICES.map((name, i) => (
          <group key={name} ref={(g) => void (strata.current[i] = g)}>
            <RoundedBox args={[1.4, 0.34, 0.8]} radius={0.14} smoothness={6}>
              {/* Graphite with a clear coat: the studio lights draw the edges, the status ring carries the colour. */}
              <meshPhysicalMaterial color="#454b57" roughness={0.3} metalness={0.55} clearcoat={1} clearcoatRoughness={0.08} sheen={0.2} sheenColor="#8fb4ff" />
            </RoundedBox>
            <mesh rotation-x={-Math.PI / 2} position={[0, -0.19, 0]}>
              <ringGeometry args={[0.6, 0.64, 72]} />
              <meshBasicMaterial ref={(m) => void (rings.current[i] = m)} color={IDLE} transparent opacity={0.35} toneMapped={false} />
            </mesh>
          </group>
        ))}

        <group ref={packet} scale={0.001}>
          <mesh>
            <sphereGeometry args={[0.11, 32, 32]} />
            <meshBasicMaterial ref={packetCore} color={ACCENT} toneMapped={false} />
          </mesh>
          <pointLight ref={packetLight} distance={4} intensity={0} />
        </group>

        {/* Kafka as a band of light: brightest along its centre line, fading to nothing at the edges. */}
        <mesh rotation-x={-Math.PI / 2} position={[0, PLANE_Y, 0]}>
          <planeGeometry args={[8.8, 1.8]} />
          <meshBasicMaterial ref={plane} map={glow} color="#4d8dff" transparent opacity={0} depthWrite={false} blending={THREE.AdditiveBlending} toneMapped={false} />
        </mesh>
        <mesh rotation-x={-Math.PI / 2} position={[0, PLANE_Y + 0.005, 0]}>
          <planeGeometry args={[8.8, 0.012]} />
          <meshBasicMaterial ref={planeEdge} color="#8fb4ff" transparent opacity={0} depthWrite={false} toneMapped={false} />
        </mesh>

        <instancedMesh ref={motes} args={[undefined, undefined, PARTICLES]} frustumCulled={false}>
          <sphereGeometry args={[0.035, 10, 10]} />
          <meshBasicMaterial color="#8fb4ff" toneMapped={false} />
        </instancedMesh>
      </group>
    </>
  );
}
