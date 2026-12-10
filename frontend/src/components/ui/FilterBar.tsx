import type { ReactNode } from 'react';
import { X } from 'lucide-react';

export interface FilterChip {
  key: string;
  label: string;
  value: string;
}

/** One row of controls above a table or chart, with the active filters shown as removable chips. */
export function FilterBar({
  children, chips = [], onRemove, onClear,
}: { children: ReactNode; chips?: FilterChip[]; onRemove?: (key: string) => void; onClear?: () => void }) {
  return (
    <div className="flex flex-col gap-3">
      <div role="toolbar" aria-label="Filters" className="flex flex-wrap items-center gap-2">
        {children}
      </div>
      {chips.length > 0 && (
        <ul aria-label="Active filters" className="flex flex-wrap items-center gap-2">
          {chips.map((chip) => (
            <li key={chip.key} className="inline-flex h-6 items-center gap-1 rounded-pill bg-accent/10 pr-1 pl-2.5 text-caption text-accent">
              <span className="text-secondary">{chip.label}:</span> {chip.value}
              {onRemove && (
                <button
                  type="button"
                  aria-label={`Remove ${chip.label} filter`}
                  onClick={() => onRemove(chip.key)}
                  className="grid size-4 place-items-center rounded-full hover:bg-accent/20"
                >
                  <X aria-hidden className="size-3" />
                </button>
              )}
            </li>
          ))}
          {onClear && chips.length > 1 && (
            <li>
              <button type="button" onClick={onClear} className="text-caption text-secondary hover:text-primary">
                Clear all
              </button>
            </li>
          )}
        </ul>
      )}
    </div>
  );
}
