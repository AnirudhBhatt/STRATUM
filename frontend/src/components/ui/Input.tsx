import { forwardRef, useId, type InputHTMLAttributes, type ReactNode } from 'react';
import { Search, X } from 'lucide-react';
import { cn } from '@/lib/cn';

const field =
  'h-9 w-full rounded-control border border-border-strong bg-surface px-3 text-callout text-primary placeholder:text-tertiary ' +
  'transition-[border-color,box-shadow] duration-(--dur-fast) ease-standard ' +
  'focus:border-accent focus:outline-none focus:ring-3 focus:ring-accent/20 disabled:opacity-50 ' +
  'aria-invalid:border-danger aria-invalid:focus:ring-danger/20';

export interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  label?: string;
  hint?: ReactNode;
  error?: string;
}

export const Input = forwardRef<HTMLInputElement, InputProps>(function Input(
  { label, hint, error, className, id, ...rest },
  ref,
) {
  const generated = useId();
  const inputId = id ?? generated;
  const describedBy = error ? `${inputId}-error` : hint ? `${inputId}-hint` : undefined;
  return (
    <div className="flex flex-col gap-1.5">
      {label && (
        <label htmlFor={inputId} className="text-caption text-secondary">
          {label}
        </label>
      )}
      <input
        ref={ref}
        id={inputId}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy}
        className={cn(field, className)}
        {...rest}
      />
      {error ? (
        <p id={`${inputId}-error`} className="text-caption text-danger">
          {error}
        </p>
      ) : hint ? (
        <p id={`${inputId}-hint`} className="text-caption text-tertiary">
          {hint}
        </p>
      ) : null}
    </div>
  );
});

export interface SearchFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'onChange' | 'value'> {
  value: string;
  onValueChange: (value: string) => void;
  label?: string;
}

export function SearchField({ value, onValueChange, label = 'Search', placeholder = 'Search', className, ...rest }: SearchFieldProps) {
  return (
    <div className={cn('relative', className)}>
      <Search aria-hidden className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-tertiary" />
      <input
        type="search"
        aria-label={label}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onValueChange(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Escape' && value) {
            e.stopPropagation();
            onValueChange('');
          }
        }}
        className={cn(field, 'pr-8 pl-9 [&::-webkit-search-cancel-button]:hidden')}
        {...rest}
      />
      {value && (
        <button
          type="button"
          aria-label="Clear search"
          onClick={() => onValueChange('')}
          className="absolute top-1/2 right-2 -translate-y-1/2 rounded-control p-1 text-tertiary hover:text-primary"
        >
          <X aria-hidden className="size-3.5" />
        </button>
      )}
    </div>
  );
}
