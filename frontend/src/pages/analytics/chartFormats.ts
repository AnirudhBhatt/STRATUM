import type { TimeWindow } from '@/components/ui';

/** Hours and minutes for short windows; day and hour for 7 days, so ticks stay unambiguous. */
export function timeLabel(v: unknown, window: TimeWindow): string {
  const d = new Date(v as string);
  return window === '7d'
    ? d.toLocaleString(undefined, { weekday: 'short', hour: '2-digit' })
    : d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
}

/** Fixed order: the same outcome keeps the same colour on every chart. */
export const throughputSeries = [
  { key: 'accepted', label: 'Accepted' },
  { key: 'completed', label: 'Completed' },
  { key: 'failed', label: 'Failed' },
  { key: 'compensated', label: 'Compensated' },
];

export const latencySeries = [
  { key: 'p50Ms', label: 'p50' },
  { key: 'p95Ms', label: 'p95' },
  { key: 'p99Ms', label: 'p99' },
];
