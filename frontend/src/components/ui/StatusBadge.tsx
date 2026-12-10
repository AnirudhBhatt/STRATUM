import { cn } from '@/lib/cn';

export type Tone = 'neutral' | 'info' | 'success' | 'warning' | 'danger' | 'violet';

/**
 * Every status the API returns, mapped to a tone. Colour carries state only (docs/06): neutral by default,
 * colour where something failed, is recovering or needs attention.
 */
const statusTones: Record<string, Tone> = {
  // transactions
  CREATED: 'neutral', VALIDATING: 'info', PROCESSING: 'info', COMPLETED: 'success', FAILED: 'danger',
  COMPENSATING: 'warning', COMPENSATED: 'violet', PENDING_RECOVERY: 'warning',
  // saga steps
  PENDING: 'neutral', RUNNING: 'info', SUCCEEDED: 'success', SKIPPED: 'neutral', COMPENSATION_FAILED: 'danger',
  // services and health
  HEALTHY: 'success', DEGRADED: 'warning', DOWN: 'danger', UNKNOWN: 'neutral', NORMAL: 'success',
  CLOSED: 'success', HALF_OPEN: 'warning', OPEN: 'danger',
  // events
  PUBLISHED: 'success', PROCESSED: 'success', DUPLICATE: 'neutral', RETRYING: 'warning', DEAD_LETTERED: 'danger',
  REPLAYED: 'violet', DISCARDED: 'neutral',
};

const toneClasses: Record<Tone, { dot: string; tint: string }> = {
  neutral: { dot: 'bg-tertiary', tint: 'bg-surface-subtle text-secondary' },
  info: { dot: 'bg-accent', tint: 'bg-accent/10 text-accent' },
  success: { dot: 'bg-success', tint: 'bg-success/10 text-success' },
  warning: { dot: 'bg-warning', tint: 'bg-warning/10 text-warning' },
  danger: { dot: 'bg-danger', tint: 'bg-danger/10 text-danger' },
  violet: { dot: 'bg-violet', tint: 'bg-violet/10 text-violet' },
};

const pulsing = new Set(['VALIDATING', 'PROCESSING', 'COMPENSATING', 'RUNNING', 'RETRYING']);

export function toneFor(status: string): Tone {
  return statusTones[status] ?? 'neutral';
}

export function statusLabel(status: string): string {
  const text = status.replace(/_/g, ' ').toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

export interface StatusBadgeProps {
  status: string;
  /** "dot" (default) is a 6 px dot with text; "tint" adds a 10 % tinted pill for denser tables. */
  appearance?: 'dot' | 'tint';
  tone?: Tone;
  label?: string;
  className?: string;
}

export function StatusBadge({ status, appearance = 'dot', tone, label, className }: StatusBadgeProps) {
  const t = toneClasses[tone ?? toneFor(status)];
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1.5 text-caption whitespace-nowrap',
        appearance === 'tint' ? cn('h-5 rounded-pill px-2', t.tint) : 'text-secondary',
        className,
      )}
    >
      <span aria-hidden className={cn('size-1.5 shrink-0 rounded-full', t.dot, pulsing.has(status) && 'animate-pulse')} />
      {label ?? statusLabel(status)}
    </span>
  );
}
