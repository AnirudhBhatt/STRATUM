/**
 * The landing page tells one story in five chapters while a single 3D scene follows the scroll.
 * Each chapter owns a slice of the page's scroll progress (0 at the top, 1 at the bottom).
 */
export type Chapter = 'intro' | 'flow' | 'failure' | 'events' | 'measured';

export const CHAPTERS: { id: Chapter; index: string; nav: string }[] = [
  { id: 'intro', index: '00', nav: 'Intro' },
  { id: 'flow', index: '01', nav: 'Flow' },
  { id: 'failure', index: '02', nav: 'Failure' },
  { id: 'events', index: '03', nav: 'Events' },
  { id: 'measured', index: '04', nav: 'Measured' },
];

/** The five steps of an order Saga, in execution order. The services behind them are simulated in-process. */
export const SERVICES = ['Customer', 'Order', 'Payment', 'Inventory', 'Notification'] as const;
export const PAYMENT_INDEX = 2;

/**
 * Results from docs/11-performance.md and docs/08-failure-drills.md (measured 2026-12-10 on one 4 vCPU VM),
 * and the test counts from docs/00-roadmap.md. Nothing here is a projection.
 */
export const MEASURED = [
  { value: '24.9', unit: 'ms', label: 'p95 to accept an order', detail: 'at 100 requests per second' },
  { value: '170', unit: '/s', label: 'Sagas completed', detail: 'one instance, before saturation' },
  { value: '349', unit: 'ms', label: 'p95 event delivery', detail: 'outbox to consumer, through Kafka' },
  { value: '21/21', unit: '', label: 'failure drills passed', detail: 'payment, Kafka, Redis, PostgreSQL, crash' },
] as const;

export const STACK = [
  'Java 21', 'Spring Boot', 'PostgreSQL', 'Apache Kafka', 'Redis', 'Resilience4j', 'OpenTelemetry',
  'React', 'TypeScript', 'Three.js', 'Docker', 'Testcontainers', 'k6',
] as const;

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));

/** Progress (0..1) through the span [from, to] of overall scroll progress p. */
export const span = (p: number, from: number, to: number) => clamp01((p - from) / (to - from));

/** Smoothstep easing, so chapter transitions start and finish gently. */
export const ease = (t: number) => t * t * (3 - 2 * t);
