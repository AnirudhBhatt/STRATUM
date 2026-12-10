import * as RadixTabs from '@radix-ui/react-tabs';
import type { ReactNode } from 'react';
import { cn } from '@/lib/cn';

export interface TabItem {
  value: string;
  label: string;
  content: ReactNode;
  count?: number;
}

export function Tabs({ items, defaultValue, label, className }: { items: TabItem[]; defaultValue?: string; label: string; className?: string }) {
  return (
    <RadixTabs.Root defaultValue={defaultValue ?? items[0]?.value} className={className}>
      <RadixTabs.List aria-label={label} className="flex gap-6 border-b border-border">
        {items.map((item) => (
          <RadixTabs.Trigger
            key={item.value}
            value={item.value}
            className={cn(
              '-mb-px flex h-10 items-center gap-2 border-b-2 border-transparent text-callout text-secondary',
              'transition-colors duration-(--dur-fast) hover:text-primary data-[state=active]:border-accent data-[state=active]:text-primary',
            )}
          >
            {item.label}
            {item.count !== undefined && <span className="tnum text-caption text-tertiary">{item.count}</span>}
          </RadixTabs.Trigger>
        ))}
      </RadixTabs.List>
      {items.map((item) => (
        <RadixTabs.Content key={item.value} value={item.value} className="pt-5 focus:outline-none">
          {item.content}
        </RadixTabs.Content>
      ))}
    </RadixTabs.Root>
  );
}
