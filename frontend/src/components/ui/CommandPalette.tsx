import { Command } from 'cmdk';
import * as RadixDialog from '@radix-ui/react-dialog';
import { useEffect, type ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';

export interface CommandItem {
  id: string;
  label: string;
  group: string;
  icon?: LucideIcon;
  keywords?: string[];
  hint?: ReactNode;
  run: () => void;
}

/** ⌘K / Ctrl+K palette. Commands are supplied by the shell, so only what the user may do is offered. */
export function CommandPalette({ open, onOpenChange, items }: { open: boolean; onOpenChange: (open: boolean) => void; items: CommandItem[] }) {
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key.toLowerCase() === 'k' && (event.metaKey || event.ctrlKey)) {
        event.preventDefault();
        onOpenChange(!open);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onOpenChange]);

  const groups = [...new Set(items.map((i) => i.group))];

  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay className="fixed inset-0 z-40 bg-black/45" />
        <RadixDialog.Content
          aria-describedby={undefined}
          className="glass fixed top-[18vh] left-1/2 z-50 w-[min(600px,calc(100vw-32px))] -translate-x-1/2 overflow-hidden rounded-overlay border border-border-strong shadow-raised focus:outline-none"
        >
          <RadixDialog.Title className="sr-only">Command palette</RadixDialog.Title>
          <Command label="Command palette" loop>
            <Command.Input
              autoFocus
              placeholder="Search pages and actions…"
              className="h-12 w-full border-b border-border bg-transparent px-4 text-body text-primary placeholder:text-tertiary focus:outline-none"
            />
            <Command.List className="max-h-80 overflow-y-auto p-1.5">
              <Command.Empty className="px-3 py-6 text-center text-callout text-secondary">No matching commands.</Command.Empty>
              {groups.map((group) => (
                <Command.Group
                  key={group}
                  heading={group}
                  className="[&_[cmdk-group-heading]]:px-2.5 [&_[cmdk-group-heading]]:pt-2 [&_[cmdk-group-heading]]:pb-1 [&_[cmdk-group-heading]]:text-micro [&_[cmdk-group-heading]]:text-tertiary"
                >
                  {items
                    .filter((i) => i.group === group)
                    .map((item) => {
                      const Icon = item.icon;
                      return (
                        <Command.Item
                          key={item.id}
                          value={`${item.group} ${item.label}`}
                          keywords={item.keywords}
                          onSelect={() => {
                            onOpenChange(false);
                            item.run();
                          }}
                          className="flex h-9 cursor-default items-center gap-2.5 rounded-control px-2.5 text-callout text-primary data-[selected=true]:bg-accent/15"
                        >
                          {Icon && <Icon aria-hidden className="size-4 text-secondary" strokeWidth={1.5} />}
                          <span className="flex-1">{item.label}</span>
                          {item.hint && <span className="text-caption text-tertiary">{item.hint}</span>}
                        </Command.Item>
                      );
                    })}
                </Command.Group>
              ))}
            </Command.List>
          </Command>
        </RadixDialog.Content>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  );
}
