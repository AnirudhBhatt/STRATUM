import type { ReactNode } from 'react';
import { cn } from '@/lib/cn';
import { toneFor, type Tone } from './StatusBadge';

export interface TimelineItem {
  id: string;
  title: ReactNode;
  status: string;
  meta?: ReactNode;
  detail?: ReactNode;
}

const dot: Record<Tone, string> = {
  neutral: 'border-border-strong bg-surface',
  info: 'border-accent bg-accent/20',
  success: 'border-success bg-success',
  warning: 'border-warning bg-warning/30',
  danger: 'border-danger bg-danger',
  violet: 'border-violet bg-violet/30',
};

/** Vertical sequence of steps (saga steps, recovery attempts) with a status-coloured node per step. */
export function Timeline({ items, label }: { items: TimelineItem[]; label: string }) {
  return (
    <ol aria-label={label} className="relative">
      {items.map((item, index) => (
        <li key={item.id} className="relative flex gap-3 pb-5 last:pb-0">
          {index < items.length - 1 && <span aria-hidden className="absolute top-4 bottom-0 left-[5px] w-px bg-border-strong" />}
          <span aria-hidden className={cn('relative mt-1 size-[11px] shrink-0 rounded-full border-2', dot[toneFor(item.status)])} />
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-baseline justify-between gap-x-3">
              <span className="text-callout text-primary">{item.title}</span>
              {item.meta && <span className="tnum text-caption text-tertiary">{item.meta}</span>}
            </div>
            {item.detail && <div className="mt-1 text-caption text-secondary">{item.detail}</div>}
          </div>
        </li>
      ))}
    </ol>
  );
}
