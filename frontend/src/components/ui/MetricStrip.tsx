import type { ReactNode } from 'react';
import { cn } from '@/lib/cn';
import { Skeleton } from './Skeleton';

export interface Metric {
  label: string;
  /** Pre-formatted value, or null while unknown (shown as an em dash, never as a made-up zero). */
  value: ReactNode | null;
  detail?: ReactNode;
  tone?: 'default' | 'success' | 'warning' | 'danger';
}

const toneText = { default: 'text-primary', success: 'text-success', warning: 'text-warning', danger: 'text-danger' };

/** One typographic row of metrics separated by hairlines, not a row of identical cards (docs/06). */
export function MetricStrip({ metrics, loading, className }: { metrics: Metric[]; loading?: boolean; className?: string }) {
  return (
    <dl className={cn('grid grid-cols-2 gap-y-6 md:flex md:divide-x md:divide-border', className)}>
      {metrics.map((metric, index) => (
        <div key={metric.label} className={cn('flex min-w-0 flex-1 flex-col gap-1 md:px-6', index === 0 && 'md:pl-0')}>
          <dt className="text-caption text-secondary">{metric.label}</dt>
          <dd className={cn('text-metric', toneText[metric.tone ?? 'default'])}>
            {loading ? <Skeleton className="mt-1 h-5 w-16" /> : metric.value ?? <span className="text-tertiary">—</span>}
          </dd>
          {metric.detail && !loading && <dd className="text-caption text-tertiary">{metric.detail}</dd>}
        </div>
      ))}
    </dl>
  );
}
