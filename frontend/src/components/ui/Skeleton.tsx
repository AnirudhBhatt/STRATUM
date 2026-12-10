import { cn } from '@/lib/cn';

export function Skeleton({ className }: { className?: string }) {
  return (
    <div
      aria-hidden
      className={cn(
        'rounded-control bg-[linear-gradient(90deg,var(--surface-subtle)_0%,var(--border-strong)_50%,var(--surface-subtle)_100%)]',
        'animate-[shimmer_1.6s_linear_infinite] bg-size-[200%_100%]',
        className,
      )}
    />
  );
}
