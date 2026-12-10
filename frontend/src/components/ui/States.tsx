import type { ReactNode } from 'react';
import { AlertCircle, type LucideIcon } from 'lucide-react';
import { cn } from '@/lib/cn';
import { ApiError } from '@/lib/api';
import { Button } from './Button';

export function EmptyState({
  icon: Icon, title, description, action, className,
}: { icon?: LucideIcon; title: string; description?: ReactNode; action?: ReactNode; className?: string }) {
  return (
    <div className={cn('flex flex-col items-center justify-center px-6 py-14 text-center', className)}>
      {Icon && (
        <span className="mb-4 grid size-10 place-items-center rounded-panel bg-surface-subtle text-tertiary">
          <Icon aria-hidden className="size-5" strokeWidth={1.5} />
        </span>
      )}
      <p className="text-headline text-primary">{title}</p>
      {description && <p className="mt-1 max-w-sm text-body text-secondary">{description}</p>}
      {action && <div className="mt-5">{action}</div>}
    </div>
  );
}

/** Shows an API failure honestly: title, detail, and the correlation id to quote when reporting it. */
export function ErrorPanel({ error, onRetry, className }: { error: unknown; onRetry?: () => void; className?: string }) {
  const api = error instanceof ApiError ? error : null;
  const title = api?.title ?? 'Something went wrong';
  const detail = api?.message ?? (error instanceof Error ? error.message : 'An unexpected error occurred.');
  return (
    <div role="alert" className={cn('flex gap-3 rounded-panel border border-danger/25 bg-danger/6 p-4', className)}>
      <AlertCircle aria-hidden className="mt-0.5 size-4 shrink-0 text-danger" />
      <div className="min-w-0 flex-1">
        <p className="text-callout text-primary">{title}</p>
        <p className="mt-0.5 text-callout text-secondary">{detail}</p>
        {api?.correlationId && (
          <p className="mt-2 text-caption text-tertiary">
            Correlation id <code className="text-secondary select-all">{api.correlationId}</code>
          </p>
        )}
      </div>
      {onRetry && (
        <Button size="sm" variant="secondary" onClick={onRetry}>
          Retry
        </Button>
      )}
    </div>
  );
}
