import type { ReactNode } from 'react';
import { cn } from '@/lib/cn';
import { Segmented } from './Segmented';

/** A titled surface for one block of a page. */
export function Panel({
  title, description, actions, children, className, flush,
}: { title?: string; description?: ReactNode; actions?: ReactNode; children: ReactNode; className?: string; flush?: boolean }) {
  return (
    <section className={cn('rounded-panel border border-border bg-surface', className)} aria-label={title}>
      {(title || actions) && (
        <header className="flex flex-wrap items-start justify-between gap-3 px-5 pt-4 pb-3">
          <div className="min-w-0">
            {title && <h2 className="text-headline text-primary">{title}</h2>}
            {description && <p className="mt-0.5 text-caption text-secondary">{description}</p>}
          </div>
          {actions && <div className="flex items-center gap-2">{actions}</div>}
        </header>
      )}
      <div className={flush ? undefined : 'px-5 pb-5'}>{children}</div>
    </section>
  );
}

/** Label / value pairs in two columns. */
export function KeyValueList({ items, className }: { items: { label: string; value: ReactNode }[]; className?: string }) {
  return (
    <dl className={cn('grid grid-cols-[minmax(110px,auto)_1fr] gap-x-4 gap-y-2', className)}>
      {items.map((item) => (
        <div key={item.label} className="contents">
          <dt className="text-caption text-secondary">{item.label}</dt>
          <dd className="min-w-0 text-callout break-words text-primary">{item.value ?? <span className="text-tertiary">—</span>}</dd>
        </div>
      ))}
    </dl>
  );
}

export interface BarListItem {
  key: string;
  label: ReactNode;
  value: number;
  display?: string;
  detail?: ReactNode;
}

/**
 * Ranked horizontal bars in plain HTML: one hue, magnitude only, values as text beside each bar. Used for counts
 * by category where a chart library would add nothing.
 */
export function BarList({ items, label, color = 'var(--series-1)' }: { items: BarListItem[]; label: string; color?: string }) {
  const max = Math.max(1, ...items.map((i) => i.value));
  return (
    <ul aria-label={label} className="flex flex-col gap-3">
      {items.map((item) => (
        <li key={item.key} className="flex flex-col gap-1">
          <div className="flex items-baseline justify-between gap-3">
            <span className="min-w-0 truncate text-callout text-primary">{item.label}</span>
            <span className="tnum text-callout text-secondary">{item.display ?? item.value}</span>
          </div>
          <div className="h-1.5 rounded-pill bg-surface-subtle">
            <div className="h-full rounded-pill" style={{ width: `${(item.value / max) * 100}%`, background: color, minWidth: item.value > 0 ? 4 : 0 }} />
          </div>
          {item.detail && <span className="text-caption text-tertiary">{item.detail}</span>}
        </li>
      ))}
    </ul>
  );
}

export const timeWindows = [
  { value: '1h', label: '1H', bucket: '5m' },
  { value: '6h', label: '6H', bucket: '15m' },
  { value: '24h', label: '24H', bucket: '1h' },
  { value: '7d', label: '7D', bucket: '6h' },
] as const;
export type TimeWindow = (typeof timeWindows)[number]['value'];
export const bucketFor = (w: TimeWindow) => timeWindows.find((t) => t.value === w)!.bucket;

export function WindowPicker({
  value, onValueChange, only,
}: { value: TimeWindow; onValueChange: (w: TimeWindow) => void; only?: TimeWindow[] }) {
  return (
    <Segmented<TimeWindow>
      label="Time window"
      value={value}
      onValueChange={onValueChange}
      options={timeWindows.filter((t) => !only || only.includes(t.value)).map((t) => ({ value: t.value, label: t.label }))}
    />
  );
}
